#requires -Version 7.0
# Regressioni del copione. Solo file temporanei, nessun accesso ad ADB.
$ErrorActionPreference = 'Stop'
$tmp = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
[void][IO.Directory]::CreateDirectory($tmp)
try {
    . "$PSScriptRoot/o1.ps1" -Stato "$tmp/o1-stato.json"
    $comandi = [Collections.Generic.List[string]]::new()
    $watch = @{ seriale = 'UNO'; boot = 5; pacchetti = @($o1Store); connect = 'connected to 192.0.2.1:1234' }
    function Invoke-O1Native($Programma, $Argomenti, [switch]$Ultimo) {
        if ($Programma -ne 'adb') { throw "Programma inatteso $Programma" }
        $cmd = $Argomenti -join ' '
        $comandi.Add($cmd)
        switch -Wildcard ($cmd) {
            '* getprop ro.serialno' { $watch.seriale }
            '* getprop ro.build.version.sdk' { '34' }
            '* pm list features' { 'feature:android.hardware.type.watch' }
            '* get global boot_count' { $watch.boot }
            'connect *' { $watch.connect }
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

    # N1: adb pair esce con 0 anche quando fallisce; conta il testo, e il codice non resta su disco.
    function Invoke-O1Pair($Indirizzo, $Codice) {
        if ($Codice -cne '123456') { throw 'Codice non passato su stdin' }
        $watch.pair
    }
    $codice = Join-Path $tmp 'codice.txt'
    Set-Content -LiteralPath $codice -Value '123456' -NoNewline
    $watch.pair = 'Enter pairing code: Failed: Wrong password or connection was dropped.'
    Assert-O1Error { Pair-O1 '192.0.2.1:37123' $codice } 'abbinamento fallito'
    if ((Test-Path -LiteralPath $codice) -or (Test-Path -LiteralPath $o1Stato)) { throw 'Codice o stato rimasti dopo un abbinamento fallito' }
    Test-O1Pair '192.0.2.1:37123' | Out-Null
    Set-Content -LiteralPath $codice -Value '123456' -NoNewline
    $watch.pair = 'Enter pairing code: Successfully paired to 192.0.2.1:37123 [guid=adb-PROVA]'
    Pair-O1 '192.0.2.1:37123' $codice
    if ((Test-Path -LiteralPath $codice) -or !(Test-Path -LiteralPath $o1Stato)) { throw 'Abbinamento riuscito non registrato' }
    Test-O1Pair '192.0.2.1:37123' | Out-Null

    Save-O1State @{ esiti = $tmp; prova = $false }
    $watch.connect = 'failed to connect to 192.0.2.1:1234'
    Assert-O1Error { Connect-O1 '192.0.2.1:1234' } 'CONNESSIONE'
    $watch.connect = 'connected to 192.0.2.1:1234'
    Connect-O1 '192.0.2.1:1234' | Out-Null
    $s = Get-O1State
    if ($s.seriale -cne 'UNO') { throw 'Seriale iniziale non salvato' }
    Assert-O1Error { Test-O1Pair '192.0.2.1:37123' } 'già iniziata'
    # N2: senza boot_count i casi 1–3 restano possibili.
    $watch.boot = 'null'
    Connect-O1 '192.0.2.1:1234' 3>$null | Out-Null
    if ((Get-O1State).bootCount -ne -1) { throw 'boot_count assente non tollerato' }
    $watch.boot = 5
    Connect-O1 '192.0.2.1:1234' | Out-Null
    $s = Get-O1State
    $s.prova = $true
    Save-O1State $s
    $watch.seriale = 'DUE'
    Assert-O1Error { Connect-O1 '192.0.2.1:4321' } 'Seriale'
    Assert-O1Error { Remove-WatchTestPackages } 'Seriale'
    if ($comandi -match 'uninstall|settings put') { throw 'Scrittura su seriale errato' }

    $watch.seriale = 'UNO'
    function Save-WatchCase { $watch.eventi }
    # N4: una conferma già toccata non vale come «prima del tocco».
    $watch.eventi = @(
        @{ sessionId = 9; step = 'tocco conferma' }
        @{ sessionId = 9; bootCount = 5; targetVersion = 1; phase = 'CONFIRM'; status = -1 }
    )
    Assert-O1Error { Invoke-O1Caso4 Prima } 'toccata'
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

    # N3: il caso 3 guarda solo l'aggiornamento v2 sopra v1 nato dopo Inizio.
    $watch.eventi = @(@{ sessionId = 20; step = 'creazione'; targetVersion = 2; userActionNotRequired = $false; installedVersion = $null })
    $s = Get-O1State; $s.Remove('inizioEventi'); Save-O1State $s
    Assert-O1Error { Invoke-O1Caso3 Esito } 'Inizio'
    Invoke-O1Caso3 Inizio | Out-Null
    Assert-O1Error { Invoke-O1Caso3 Esito } 'sopra v1'
    $watch.eventi += @(
        @{ sessionId = 21; step = 'creazione'; targetVersion = 2; userActionNotRequired = $true; installedVersion = 1 }
        @{ sessionId = 21; phase = 'INSTALLED'; status = 0; installedVersion = 2 }
    )
    if (!(@(Invoke-O1Caso3 Esito) -match 'RIUSCITO')) { throw 'Aggiornamento senza consenso non riconosciuto' }
    $watch.eventi += @(@{ sessionId = 21; phase = 'CONFIRM'; status = -1 })
    if (@(Invoke-O1Caso3 Esito 3>$null) -match 'RIUSCITO') { throw 'Un -1 non deve dare RIUSCITO' }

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
