#requires -Version 7.0
# Regressioni del copione. Solo file temporanei, nessun accesso ad ADB.
$ErrorActionPreference = 'Stop'
$tmp = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
[void][IO.Directory]::CreateDirectory($tmp)
try {
    . "$PSScriptRoot/o1.ps1" -Stato "$tmp/o1-stato.json"
    $comandi = [Collections.Generic.List[string]]::new()
    $watch = @{ seriale = 'UNO'; boot = 5; pacchetti = @($o1Store) }
    function Invoke-O1Native($Programma, $Argomenti, [switch]$Ultimo) {
        if ($Programma -ne 'adb') { throw "Programma inatteso $Programma" }
        $cmd = $Argomenti -join ' '
        $comandi.Add($cmd)
        switch -Wildcard ($cmd) {
            '* getprop ro.serialno' { $watch.seriale }
            '* getprop ro.build.version.sdk' { '34' }
            '* pm list features' { 'feature:android.hardware.type.watch' }
            '* get global boot_count' { $watch.boot }
            '* pm list packages *' { foreach ($pkg in $watch.pacchetti) { "package:$pkg" } }
            '* uninstall *' {
                if ($Argomenti[-1] -eq $o1Sonda) { throw 'Rimozione sonda fallita' }
                $watch.pacchetti = @($watch.pacchetti | Where-Object { $_ -ne $Argomenti[-1] })
            }
        }
    }
    function Assert-O1Error([scriptblock]$Azione, [string]$Motivo) {
        try { & $Azione | Out-Null }
        catch {
            if ($_.Exception.Message -like "*$Motivo*") { return }
            throw
        }
        throw "Atteso errore per $Motivo"
    }
    function Assert-O1LastCommand {
        if ($comandi[-1] -notlike '* settings put global adb_wifi_enabled 0' -or
            $comandi[-2] -notlike '* getprop ro.serialno') { throw 'Spegnimento assente o senza guardia' }
    }

    Save-O1State @{ esiti = $tmp; prova = $false }
    Connect-O1 '192.0.2.1:1234' | Out-Null
    $s = Get-O1State
    if ($s.seriale -cne 'UNO') { throw 'Seriale iniziale non salvato' }
    $s.prova = $true
    Save-O1State $s
    $watch.seriale = 'DUE'
    Assert-O1Error { Connect-O1 '192.0.2.1:4321' } 'Seriale'
    Assert-O1Error { Remove-WatchTestPackages } 'Seriale'
    if ($comandi -match 'uninstall|settings put') { throw 'Scrittura su seriale errato' }

    $watch.seriale = 'UNO'
    function Save-WatchCase { $watch.eventi }
    $watch.eventi = @(@{ sessionId = 9; bootCount = 5; targetVersion = 1; phase = 'CONFIRM'; status = -1 })
    Invoke-O1Caso4 Prima | Out-Null
    Assert-O1Error { Invoke-O1Caso4 Dopo '192.0.2.1:4321' } 'invariato'
    $watch.boot = 'null'
    Assert-O1Error { Invoke-O1Caso4 Dopo '192.0.2.1:4321' } 'boot_count'
    $watch.boot = 6
    Invoke-O1Caso4 Dopo '192.0.2.1:4321' | Out-Null
    $watch.eventi += @(
        @{ sessionId = 9; bootCount = 6; targetVersion = 1; phase = 'RESUMABLE' }
        @{ sessionId = 9; bootCount = 6; targetVersion = 1; step = 'ripresa' }
        @{ sessionId = 8; bootCount = 6; targetVersion = 1; phase = 'CONFIRM'; status = -1 }
        @{ sessionId = 9; bootCount = 6; targetVersion = 1; phase = 'INSTALLED'; status = 0; installedVersion = 1 }
    )
    Assert-O1Error { Invoke-O1Caso4 Esito } 'non recuperata'
    $watch.eventi[3].sessionId = 9
    Invoke-O1Caso4 Esito | Out-Null
    $watch.eventi[2].step = 'altro'
    Assert-O1Error { Invoke-O1Caso4 Esito } 'non recuperata'

    $watch.pacchetti = @($o1Sonda, $o1Store)
    Assert-O1Error { Remove-WatchTestPackages } 'Rimozione sonda fallita'
    if ($o1Store -in $watch.pacchetti) { throw 'Store non rimosso dopo errore' }
    Assert-O1LastCommand
    $comandi.Clear()
    $watch.pacchetti = @($o1Store)
    function Save-WatchCase { throw 'Rapporto assente' }
    Assert-O1Error { Stop-O1 } 'Rapporto assente'
    if ($watch.pacchetti -or $comandi -like "* uninstall $o1Sonda") { throw 'Pulizia condizionale fallita' }
    Assert-O1LastCommand
    'O1 OK'
} finally {
    Remove-Item -LiteralPath $tmp -Recurse -Force
}
