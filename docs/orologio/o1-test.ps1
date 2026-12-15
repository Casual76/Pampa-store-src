#requires -Version 5.1
# Regressioni del copione. Solo file temporanei, nessun accesso ad ADB.
$ErrorActionPreference = 'Stop'
$tmp = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
[void][IO.Directory]::CreateDirectory($tmp)
try {
    $lotto = Join-Path $tmp 'Lotto di prova à'
    [void][IO.Directory]::CreateDirectory($lotto)
    $adbSimulato = Join-Path $tmp 'strumenti di prova.exe'
    $javaSimulato = Join-Path $tmp 'java di prova.exe'
    $jarSimulato = Join-Path $tmp 'firma di prova.jar'
    . (Join-Path $PSScriptRoot 'o1.ps1') -Stato (Join-Path $tmp 'o1-stato.json') `
        -ApkDir $lotto -Adb $adbSimulato -Java $javaSimulato -ApksignerJar $jarSimulato

    function Assert-O1Error([scriptblock]$Azione, [string]$Motivo) {
        try { & $Azione | Out-Null }
        catch {
            if ($_.Exception.Message -like "*$Motivo*") { return }
            throw
        }
        throw "Atteso errore per $Motivo"
    }

    # Creazione e sostituzione atomica. Anche array vuoti o di un elemento devono restare array.
    Save-O1State @{ prova = $false }
    Save-O1State @{ esiti = $lotto; eventi = @(@{ dati = @($null, 2); vuoto = @() }) }
    $statoLetto = Get-O1State
    if ($statoLetto -isnot [hashtable] -or $statoLetto.esiti -cne $lotto -or
        $statoLetto.eventi -isnot [array] -or $statoLetto.eventi.Count -ne 1 -or
        $statoLetto.eventi[0] -isnot [hashtable] -or $statoLetto.eventi[0].vuoto -isnot [array] -or
        $statoLetto.eventi[0].dati.Count -ne 2 -or $null -ne $statoLetto.eventi[0].dati[0] -or
        $statoLetto.eventi[0].dati[1] -ne 2) { throw 'Stato JSON alterato' }
    Remove-Item -LiteralPath $o1Stato

    # Un processo PowerShell locale prova la redirezione vera, senza strumenti Android.
    $eseguibile = (Get-Process -Id $PID).Path
    $figlio = Join-Path $lotto 'processo di prova.ps1'
    @'
[Console]::Error.WriteLine('diagnostica')
[Console]::WriteLine($args[0])
[Console]::WriteLine($args[1])
if ($args[2] -eq 'stdin') {
    $bytes = [IO.MemoryStream]::new()
    [Console]::OpenStandardInput().CopyTo($bytes)
    [Console]::WriteLine([BitConverter]::ToString($bytes.ToArray()))
}
exit [int]$args[3]
'@ | Set-Content -LiteralPath $figlio -Encoding UTF8
    $parametri = @('-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', $figlio, 'con spazi', 'C:\fine\')
    $righe = @(Invoke-O1Native $eseguibile ($parametri + @('test', '0')))
    if ($righe.Count -ne 2 -or $righe[0] -cne 'con spazi' -or $righe[1] -cne 'C:\fine\') {
        throw 'Argomenti o stdout alterati'
    }
    Assert-O1Error { Invoke-O1Native $eseguibile ($parametri + @('test', '7')) } 'restituito 7*con spazi*diagnostica'
    $processo = Invoke-O1Process $eseguibile ($parametri + @('stdin', '0')) -Codice '123456'
    if ($processo.ExitCode -ne 0 -or ($processo.Stdout.Trim() -split '\r?\n')[-1] -cne '31-32-33-34-35-36-0A') {
        throw 'Attese sei cifre e un solo LF su stdin'
    }

    $comandi = [Collections.Generic.List[string]]::new()
    $watch = @{ seriale = 'UNO'; boot = 5; pacchetti = @($o1Store); connect = 'connected to 192.0.2.1:1234' }
    $firmaVM = 'f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe'
    $watch.firme = @($firmaVM)
    $watch.prefisso = 'V2 Signer:'
    $verificati = [Collections.Generic.List[string]]::new()
    function Invoke-O1Native($Programma, $Argomenti, [switch]$Ultimo) {
        if ($Programma -eq $javaSimulato) {
            if ($Argomenti.Count -ne 5 -or $Argomenti[0] -cne '-jar' -or $Argomenti[1] -cne $jarSimulato -or
                $Argomenti[2] -cne 'verify' -or $Argomenti[3] -cne '--print-certs') { throw 'Comando di firma errato' }
            $verificati.Add($Argomenti[4])
            foreach ($firma in $watch.firme) { "$($watch.prefisso) certificate SHA-256 digest: $firma" }
            return
        }
        if ($Programma -ne $adbSimulato) { throw "Programma inatteso $Programma" }
        $cmd = $Argomenti -join ' '
        if ($Argomenti[0] -eq '-s' -and $cmd -notlike '* getprop ro.serialno' -and
            $comandi[-1] -cne "-s $($Argomenti[1]) shell getprop ro.serialno") {
            throw "Comando senza verifica del seriale sulla stessa destinazione: $cmd"
        }
        $comandi.Add($cmd)
        switch -Wildcard ($cmd) {
            '* getprop ro.serialno' { $watch.seriale }
            '* getprop ro.build.version.sdk' { '34' }
            '* pm list features' { 'feature:android.hardware.type.watch' }
            '* get global boot_count' { $watch.boot }
            'connect *' { $watch.connect }
            '* pull *' {
                [IO.File]::WriteAllText($Argomenti[-1], '{"events":[{"step":"attività","sessionInfo":{"packageSource":2}}]}')
            }
            '* logcat *' { 'Attività' }
            '* dumpsys package *' { 'Pacchetto di prova' }
            '* pm list packages *' { foreach ($pkg in $watch.pacchetti) { "package:$pkg" } }
            '* uninstall *' {
                if ($Argomenti[-1] -eq $o1Sonda) { throw 'Rimozione sonda fallita' }
                $watch.pacchetti = @($watch.pacchetti | Where-Object { $_ -ne $Argomenti[-1] })
            }
        }
    }
    function Assert-O1LastCommand {
        if ($comandi[-1] -notlike '* settings put global adb_wifi_enabled 0' -or
            $comandi[-2] -notlike '* getprop ro.serialno') { throw 'Spegnimento assente o senza guardia' }
    }

    $nomi = @('wear-debug.apk', 'wear-probe-v1-debug.apk', 'wear-probe-v2-debug.apk')
    foreach ($nome in $nomi) { Set-Content -LiteralPath (Join-Path $lotto $nome) -Value $nome -Encoding UTF8 }
    $apkLetti = @(Test-O1Apk)
    if ($apkLetti.Count -ne 3 -or $verificati.Count -ne 3) { throw 'Lotto incompleto' }
    foreach ($i in 0..2) {
        $path = Join-Path $lotto $nomi[$i]
        if ($verificati[$i] -cne $path -or $apkLetti[$i].Firmatario -cne $firmaVM -or
            $apkLetti[$i].SHA256 -ne (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash) {
            throw 'Controllo APK errato'
        }
    }
    $watch.firme = @('a' * 64)
    Assert-O1Error { Test-O1Apk } 'Firma diversa'
    $watch.prefisso = 'Signer #1'
    Test-O1Apk -Firmatario $watch.firme[0] | Out-Null
    $watch.prefisso = 'V2 Signer:'
    $watch.firme = @($firmaVM, $firmaVM)
    Assert-O1Error { Test-O1Apk } 'multiplo'
    $watch.firme = @($firmaVM)

    # R3: con SHA256SUMS gli hash devono coincidere e coprire tutti e tre gli APK.
    $sums = Join-Path $lotto 'SHA256SUMS'
    $righe = @(foreach ($nome in $nomi) {
        "$((Get-FileHash -LiteralPath (Join-Path $lotto $nome) -Algorithm SHA256).Hash.ToLowerInvariant())  $nome"
    })
    Set-Content -LiteralPath $sums -Value $righe -Encoding UTF8
    Test-O1Apk | Out-Null
    Set-Content -LiteralPath $sums -Value $righe[0..1] -Encoding UTF8
    Assert-O1Error { Test-O1Apk } 'SHA256SUMS senza'
    Set-Content -LiteralPath $sums -Value @($righe[0], $righe[1], (('0' * 64) + '  ' + $nomi[2])) -Encoding UTF8
    Assert-O1Error { Test-O1Apk } 'diverso da SHA256SUMS'
    Remove-Item -LiteralPath $sums

    # N1: adb pair esce con 0 anche quando fallisce; conta il testo, e il codice non resta su disco.
    function Invoke-O1Process($Programma, $Argomenti, $Codice) {
        if ($Programma -cne $adbSimulato -or $Argomenti.Count -ne 2 -or
            $Argomenti[0] -cne 'pair' -or $Argomenti[1] -cne '192.0.2.1:37123' -or $Codice -cne '123456') {
            throw 'Argomenti o stdin di abbinamento non validi'
        }
        @{ ExitCode = $watch.exitPair; Stdout = $watch.pair; Stderr = '' }
    }
    $watch.exitPair = 7
    $watch.pair = 'connessione interrotta'
    Assert-O1Error { Invoke-O1Pair '192.0.2.1:37123' '123456' } 'restituito 7*connessione interrotta'
    $watch.exitPair = 0
    $watch.pair = '123456'
    if ((Invoke-O1Pair '192.0.2.1:37123' '123456') -match '123456') { throw 'Codice visibile in uscita' }
    $codice = Join-Path $tmp 'codice.txt'
    Set-Content -LiteralPath $codice -Value '123456' -Encoding UTF8 -NoNewline
    $watch.pair = 'Enter pairing code: Failed: Wrong password or connection was dropped.'
    Assert-O1Error { Pair-O1 '192.0.2.1:37123' $codice } 'abbinamento fallito'
    if ((Test-Path -LiteralPath $codice) -or (Test-Path -LiteralPath $o1Stato)) { throw 'Codice o stato rimasti dopo un abbinamento fallito' }
    Test-O1Pair '192.0.2.1:37123' | Out-Null
    Set-Content -LiteralPath $codice -Value '123456' -Encoding UTF8 -NoNewline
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
    Assert-O1Error { Install-O1Store } 'già presente'
    $watch.pacchetti = @()
    $verificati.Clear()
    Install-O1Store | Out-Null
    if ((Get-O1State).firmatario -ne $firmaVM -or $verificati.Count -ne 3) { throw 'Firma non salvata' }
    $watch.firme = @('b' * 64)
    Assert-O1Error { Send-O1Sonde } 'Firma diversa'
    if ($comandi -match ' push ') { throw 'Sonde inviate dopo un cambio di firma' }
    $watch.firme = @($firmaVM)
    Send-O1Sonde | Out-Null
    if (@($comandi -match ' push ').Count -ne 2) { throw 'Invio delle due sonde mancante' }
    $rapporto = @(Save-WatchCase 'prova' 6>$null)
    if ($rapporto.Count -ne 1 -or $rapporto[0].step -cne 'attività' -or
        $rapporto[0].sessionInfo -isnot [hashtable] -or $rapporto[0].sessionInfo.packageSource -ne 2) {
        throw 'Rapporto JSON alterato'
    }
    $comandi.Clear()
    $watch.seriale = 'DUE'
    Assert-O1Error { Connect-O1 '192.0.2.1:4321' } 'Seriale'
    Assert-O1Error { Send-O1Sonde } 'Seriale'
    Assert-O1Error { Remove-WatchTestPackages } 'Seriale'
    if ($comandi -match 'push|uninstall|settings put') { throw 'Scrittura su seriale errato' }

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
