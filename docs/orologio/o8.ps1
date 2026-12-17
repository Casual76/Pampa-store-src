#requires -Version 5.1
# O8 (consegna telefono -> orologio) e O6 (prima installazione dal telefono). Si carica con:  . .\o8.ps1 -Telefono <seriale> -Orologio <ip:porta>
# Non disinstalla e non modifica niente fuori dai tre pacchetti di prova e dall'APK delle prove strumentali. Non spegne il debug senza fili.
# Legge e tocca lo schermo solo quando davanti c'è una nostra app: il controllo si fa sul dispositivo, prima di leggere.
# Notifiche, Bluetooth, rete e log si filtrano sul dispositivo: del resto qui non arriva niente. Non cattura immagini.
param(
    [Parameter(Mandatory = $true)][string]$Telefono,
    [Parameter(Mandatory = $true)][string]$Orologio,
    [string]$Cartella,
    [string]$Verbale,
    [string]$Sdk = "$env:LOCALAPPDATA\Android\Sdk",
    [string]$Java = 'java'
)

$ErrorActionPreference = 'Stop'
# In Windows PowerShell 5.1 $PSScriptRoot è vuoto nei valori predefiniti dei parametri.
if (!$Cartella) { $Cartella = $PSScriptRoot }
if (!$Verbale) { $Verbale = Join-Path $Cartella 'verbale' }
$script:o8 = @{ telefono = $Telefono; orologio = $Orologio }
$script:o8Dir = $Cartella
$script:o8Verbale = $Verbale
$script:o8Adb = Join-Path $Sdk 'platform-tools\adb.exe'
$script:o8Aapt = Join-Path $Sdk 'build-tools\37.0.0\aapt2.exe'
$script:o8Jar = Join-Path $Sdk 'build-tools\37.0.0\lib\apksigner.jar'
$script:o8Java = $Java
$script:o8Firma = 'd7a409a3686ee645449d08741e8015af3f2fef436058167b0b86b6003e12497e'
$script:o8Store = 'com.pampa.store.debug'
$script:o8Nomi = @{ a = 'dev.pampa.fluidweather.dev'; b = 'dev.antigravity.classevivaexpressive.dev'; store = 'com.pampa.store.debug' }
$script:o8File = "/sdcard/Android/data/$o8Store/files"
# Nome del file, pacchetto e versionCode attesi. Tutto il resto si legge dall'APK.
# «qa» è la release minificata col nome di prova: quella con cui si controlla R8 sul vero.
$script:o8Apk = [ordered]@{ 'store-telefono.apk' = @($o8Store, 35); 'store-telefono-qa.apk' = @($o8Store, 35); 'store-qa.apk' = @($o8Store, 2) }
foreach ($n in 2, 3) { $o8Apk["store-$n.apk"] = @($o8Store, $n) }
foreach ($app in 'a', 'b') { foreach ($n in 1..5) { $o8Apk["$app-$n.apk"] = @($o8Nomi[$app], $n) } }
# Espressioni regolari: il catalogo pubblicato scrive «Classeviva», il resto «ClasseViva».
$script:o8Titoli = @{ a = 'FluidWeather'; b = 'Classe[Vv]iva Expressive'; store = 'Pampa Store' }
$script:o8Ammessi = @{}
$script:o8Visti = @{ telefono = [ordered]@{}; orologio = [ordered]@{} }
[void][IO.Directory]::CreateDirectory($o8Verbale)

function Invoke-O8([string]$Programma, [string[]]$Argomenti, [switch]$Tollera) {
    $info = New-Object Diagnostics.ProcessStartInfo
    $info.FileName = $Programma
    $info.UseShellExecute = $false
    $info.Arguments = (@($Argomenti) | ForEach-Object {
        if ($_ -eq '' -or $_ -match '[\s"]') { '"' + (($_ -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"' } else { $_ }
    }) -join ' '
    $info.RedirectStandardInput = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $info.StandardOutputEncoding = [Text.Encoding]::UTF8
    $info.StandardErrorEncoding = [Text.Encoding]::UTF8
    $processo = [Diagnostics.Process]::Start($info)
    try {
        $processo.StandardInput.Close()
        $testo = $processo.StandardOutput.ReadToEndAsync()
        $errori = $processo.StandardError.ReadToEndAsync()
        $processo.WaitForExit()
        $script:o8Uscita = $processo.ExitCode
        $script:o8Errore = $errori.Result
        if ($processo.ExitCode -ne 0 -and !$Tollera) {
            throw "$([IO.Path]::GetFileName($Programma)) $($Argomenti -join ' ') -> $($processo.ExitCode). $($testo.Result) $($errori.Result)"
        }
        $testo.Result.TrimEnd()
    } finally { $processo.Dispose() }
}

function Invoke-Adb8([ValidateSet('telefono', 'orologio')][string]$Dove, [string[]]$Comando, [switch]$Tollera) {
    $fine = (Get-Date).AddSeconds(60)
    while ($true) {
        $testo = Invoke-O8 $o8Adb (@('-s', $o8[$Dove]) + $Comando) -Tollera
        if ($o8Uscita -eq 0) { return $testo }
        # A schermo spento il Wi-Fi dell'orologio si addormenta e adb cade. Si ricollega e si ripete solo se il comando non è
        # mai arrivato al dispositivo: un tocco o un'installazione a metà non si ripetono.
        if ($o8Errore -notmatch "device ('[^']*' )?(not found|offline)") { break }
        if ($Dove -ne 'orologio' -or (Get-Date) -gt $fine) { throw "adb non trova il dispositivo ($Dove). Se è l'orologio chiedere ad Alessio di accenderne lo schermo." }
        Write-O8 'Orologio scollegato da adb: lo ricollego'
        [void](Invoke-O8 $o8Adb @('connect', $o8.orologio) -Tollera)
        Start-Sleep -Seconds 2
    }
    if ($Tollera) { return $testo }
    throw "adb ($Dove) $(("$Comando" -split '\s')[0..2] -join ' ') -> $o8Uscita. $testo $o8Errore"
}

# Toglie indirizzi IPv4, IPv6 e Bluetooth, porte e identificativi di adb da un testo. Gira sul dispositivo, in coda al comando: le
# eccezioni di rete di Java portano l'indirizzo nel messaggio. Gli orari dei log restano, perché hanno solo due «:».
$script:o8Pulisci = "sed -E -e 's/([0-9]{1,3}[.]){3}[0-9]{1,3}(:[0-9]+)?/<ip>/g' -e 's/([0-9A-Fa-f]{1,4}:){4,7}[0-9A-Fa-f]{1,4}(%[A-Za-z0-9]+)?(]:[0-9]+)?/<ip>/g'" +
    " -e 's/([0-9A-Fa-f]{2}-){5}[0-9A-Fa-f]{2}/<ip>/g' -e 's/[0-9A-Fa-f:]*::[0-9A-Fa-f:]*[0-9A-Fa-f](%[A-Za-z0-9]+)?(]:[0-9]+)?/<ip>/g' -e 's/([Pp]ort[a]?[ =:]+)[0-9]+/\1<n>/g' -e 's/adb-[A-Za-z0-9]+(-[A-Za-z0-9]+)?/adb-<id>/g'"

function Invoke-Shell8([string]$Dove, [string]$Comando, [switch]$Tollera) { Invoke-Adb8 $Dove @('shell', $Comando) -Tollera:$Tollera }

function Write-O8([string]$Testo) {
    $riga = '{0:HH:mm:ss.fff}  {1}' -f (Get-Date), $Testo
    Write-Host $riga
    [IO.File]::AppendAllText((Join-Path $o8Verbale 'verbale.txt'), $riga + "`r`n")
}

# --- APK -----------------------------------------------------------------------------------------

# Copia gli APK costruiti con i nomi brevi del copione. Lo Store 3 si costruisce a parte: prima copiare il 2.
function Copy-O8Apk([string]$Worktree, [ValidateSet('2', '3', 'qa')][string]$Store) {
    $copie = if ($Store -eq 'qa') { @{
        'store-qa.apk' = 'wear/build/outputs/apk/release/wear-release.apk'
        'store-telefono-qa.apk' = 'app/build/outputs/apk/release/app-release.apk'
        'prova-qa.apk' = 'app/build/outputs/apk/androidTest/release/app-release-androidTest.apk'
    } } else { @{ "store-$Store.apk" = 'wear/build/outputs/apk/debug/wear-debug.apk' } }
    if ($Store -eq '2') {
        $copie['prova-debug.apk'] = 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'
        $copie['store-telefono.apk'] = 'app/build/outputs/apk/debug/app-debug.apk'
        foreach ($app in 'a', 'b') { foreach ($n in 1..5) {
            $copie["$app-$n.apk"] = "wear-probe/build/outputs/apk/$($app)V$n/debug/wear-probe-$app-v$n-debug.apk"
        } }
    }
    foreach ($nome in $copie.Keys) { Copy-Item -LiteralPath (Join-Path $Worktree $copie[$nome]) -Destination (Join-Path $o8Dir $nome) -Force }
}

# Pacchetto, versione, marcatori, firma e impronta di ogni APK. Scrive SHA256SUMS la prima volta, poi lo controlla.
function Test-O8Apk {
    $somme = Join-Path $o8Dir 'SHA256SUMS'
    $attese = @{}
    if (Test-Path -LiteralPath $somme) {
        foreach ($riga in [IO.File]::ReadAllLines($somme)) { if ($riga -match '^([0-9a-f]{64})  (\S+)$') { $attese[$Matches[2]] = $Matches[1] } }
    }
    $script:o8Dati = @{}
    foreach ($nome in $o8Apk.Keys) {
        $file = Join-Path $o8Dir $nome
        $pacchetto, $codice = $o8Apk[$nome]
        $badging = Invoke-O8 $o8Aapt @('dump', 'badging', $file)
        if ($badging -notmatch "(?m)^package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'") { throw "$nome illeggibile" }
        $letto = $Matches[1], [int]$Matches[2], $Matches[3]
        if ($letto[0] -cne $pacchetto -or $letto[1] -ne $codice) { throw "$nome contiene $($letto[0]) $($letto[1])" }
        $polso = $badging -match "uses-feature: name='android\.hardware\.type\.watch'"
        if ($polso -eq ($nome -like 'store-telefono*')) { throw "${nome}: dispositivo sbagliato" }
        $minimo = [int][regex]::Match($badging, "(?m)^(?:minSdkVersion|sdkVersion):'(\d+)'").Groups[1].Value
        $obiettivo = [int][regex]::Match($badging, "(?m)^targetSdkVersion:'(\d+)'").Groups[1].Value
        $abi = @([regex]::Match($badging, "(?m)^native-code: (.+)$").Groups[1].Value -split '\s+' | ForEach-Object { $_.Trim("'") } | Where-Object { $_ })
        $firme = @([regex]::Matches((Invoke-O8 $o8Java @('-jar', $o8Jar, 'verify', '--print-certs', $file)),
            'certificate SHA-256 digest:\s*([0-9a-f]{64})') | ForEach-Object { $_.Groups[1].Value } | Select-Object -Unique)
        if ($firme.Count -ne 1 -or $firme[0] -cne $o8Firma) { throw "$nome non ha la chiave debug del PC: $($firme -join ', ')" }
        $hash = (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($attese.Count -and $attese[$nome] -cne $hash) { throw "${nome}: SHA-256 diverso da SHA256SUMS" }
        $o8Dati[$nome] = @{ versione = $letto[2]; codice = $codice; minimo = $minimo; obiettivo = $obiettivo; abi = $abi
            byte = (Get-Item -LiteralPath $file).Length; sha = $hash }
        [pscustomobject]@{ File = $nome; Pacchetto = $pacchetto; Codice = $codice; Byte = $o8Dati[$nome].byte; SHA256 = $hash }
    }
    if (!$attese.Count) { [IO.File]::WriteAllText($somme, (($o8Apk.Keys | ForEach-Object { "$($o8Dati[$_].sha)  $_`n" }) -join '')) }
}

# --- Stato dei dispositivi -----------------------------------------------------------------------

# Fotografia in sola lettura: versioni, date e proprietari delle app, e le impostazioni che il copione tocca.
function Save-O8Foto([string]$Nome) {
    foreach ($dove in 'telefono', 'orologio') {
        $polso = [bool]((Invoke-Shell8 $dove 'pm list features') -match 'android\.hardware\.type\.watch')
        if ($polso -ne ($dove -eq 'orologio')) { throw "$dove non è il dispositivo atteso" }
        $righe = @(foreach ($voce in 'global bluetooth_on', 'global adb_enabled', 'global adb_wifi_enabled', 'global stay_on_while_plugged_in',
            'system screen_off_timeout', 'global zen_mode') { "$voce = $(Invoke-Shell8 $dove "settings get $voce")" })
        $pacchetti = (Invoke-Shell8 $dove "pm list packages --user 0 | grep -E 'pampa|fluid|antigravity|kazzen'" -Tollera) -split '\r?\n' |
            ForEach-Object { ($_ -replace '^package:', '').Trim() } | Where-Object { $_ } | Sort-Object
        foreach ($pacchetto in $pacchetti) {
            $info = Invoke-Shell8 $dove "dumpsys package $pacchetto | grep -E 'versionCode=|InstallTime=|lastUpdateTime=|PackageName='"
            $campi = foreach ($campo in 'versionCode', 'firstInstallTime', 'lastUpdateTime', 'installerPackageName', 'updateOwnerPackageName') {
                "$campo=$([regex]::Match($info, "(?m)\b$campo=([^\r\n]*?)(?: minSdk.*)?\r?$").Groups[1].Value.Trim())"
            }
            $righe += "$pacchetto $($campi -join ' ')"
        }
        [IO.File]::WriteAllLines((Join-Path $o8Verbale "$Nome-$dove.txt"), [string[]]$righe)
        [IO.File]::WriteAllText((Join-Path $o8Verbale "$Nome-$dove-altro.txt"), "$(Get-O8Bluetooth $dove)`r`n$(Get-O8Notifiche $dove)`r`n")
        Write-O8 "Foto $Nome, $dove ($(@($pacchetti).Count) pacchetti)"
    }
}

# Acceso, quanti associati, quali attivi. Sul dispositivo degli indirizzi resta solo la fine: nessun nome, nessun indirizzo intero.
function Get-O8Bluetooth([string]$Dove) {
    $indirizzo = '([0-9A-FXx]{2}:){5}[0-9A-Fa-f]{2}'
    $comando = ("echo acceso=`$(settings get global bluetooth_on);" +
        " echo associati=`$(dumpsys bluetooth_manager | sed -n '/Bonded devices:/,/^ *`$/p' | grep -cE '$indirizzo');" +
        " echo collegamenti=`$(dumpsys bluetooth_manager | grep -cE 'curState=Connected|STATE_CONNECTED');" +
        " dumpsys bluetooth_manager | grep -oE '[A-Za-z0-9]*Active[A-Za-z]*Device[:=] *$indirizzo' | sed -E 's/(([0-9A-FXx]{2}:){4})/..:/' | sort -u")
    Invoke-Shell8 $Dove $comando -Tollera
}

# Solo le notifiche dei pacchetti di prova. Sull'orologio anche quelle inoltrate dal telefono, che portano il nostro nome nella riga.
function Get-O8Notifiche([string]$Dove) {
    $nomi = (@($o8Nomi.Values) | Sort-Object | ForEach-Object { [regex]::Escape($_) }) -join '|'
    $filtro = if ($Dove -eq 'telefono') { " pkg=($nomi) " } else { "($nomi)" }
    Invoke-Shell8 $Dove "dumpsys notification | grep -F 'NotificationRecord(' | grep -E '$filtro' | cut -c1-260" -Tollera
}

# La rete di serie e il suo tipo, senza nomi di reti né indirizzi.
function Get-O8Rete([string]$Dove) {
    Invoke-Shell8 $Dove ("n=`$(dumpsys connectivity | grep -m1 'Active default network' | grep -oE '[0-9]+' | head -n1);" +
        " echo rete=`$n; dumpsys connectivity | grep -F `"network{`$n}`" | grep -m1 -oE 'Transports: [A-Z_|]+'") -Tollera
}

# Che cosa è cambiato fra due foto. Con -VereSole guarda solo le app, e salta quelle di prova.
function Compare-O8Foto([string]$Prima, [string]$Dopo, [switch]$VereSole) {
    $uguali = $true
    foreach ($dove in 'telefono', 'orologio') {
        $due = foreach ($nome in $Prima, $Dopo) { , @([IO.File]::ReadAllLines((Join-Path $o8Verbale "$nome-$dove.txt")) |
            Where-Object { !$VereSole -or ($_ -notmatch '^(global|system) ' -and ($_ -split ' ')[0] -cnotin $o8Nomi.Values) }) }
        foreach ($riga in @(Compare-Object $due[0] $due[1])) {
            $uguali = $false
            Write-O8 "$dove $($riga.SideIndicator) $($riga.InputObject)"
        }
    }
    if ($uguali) { Write-O8 "Nessuna differenza fra $Prima e $Dopo" }
    $uguali
}

function Get-O8Codice([string]$Dove, [string]$Pacchetto) {
    $riga = [regex]::Match((Invoke-Shell8 $Dove "pm list packages --user 0 --show-versioncode $Pacchetto"),
        "(?m)^package:$([regex]::Escape($Pacchetto)) versionCode:(\d+)")
    if ($riga.Success) { [int]$riga.Groups[1].Value } else { 0 }
}

function Get-O8Testo([string]$Dove) {
    $nome = if ($Dove -eq 'telefono') { 'watch-queue-v1.json' } else { 'watch-store.json' }
    Invoke-Shell8 $Dove "run-as $o8Store cat no_backup/$nome" -Tollera
}

function Read-O8Registro([string]$Dove) {
    $testo = Get-O8Testo $Dove
    if ($testo -notmatch '^\s*\{') { return $null }
    $testo | ConvertFrom-Json
}

# Nei registri dei due Store di prova ci devono essere solo i pacchetti di prova.
function Test-O8SoloProva {
    $bene = $true
    foreach ($dove in 'telefono', 'orologio') {
        $nomi = @([regex]::Matches((Get-O8Testo $dove), '"(?:pkg|packageName)"\s*:\s*"([^"]+)"') | ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)
        $altri = @($nomi | Where-Object { $_ -cnotin $o8Nomi.Values })
        Write-O8 "Registro, $($dove): $($nomi.Count) pacchetti di prova$(if ($altri) { ", ESTRANEI: $($altri -join ', ')" })"
        if ($altri) { $bene = $false }
    }
    $bene
}

# --- Installazione e catalogo --------------------------------------------------------------------

function Install-O8 {
    if (!(Test-Path -LiteralPath (Join-Path $o8Verbale 'prima-telefono.txt'))) { throw 'Prima serve Save-O8Foto prima' }
    foreach ($app in 'a', 'b', 'store') { if (Get-O8Codice 'orologio' $o8Nomi[$app]) { throw "Già sull'orologio: $($o8Nomi[$app]). Non disinstallare, chiedere." } }
    if (Get-O8Codice 'telefono' $o8Store) { throw 'Store di prova già sul telefono. Non disinstallare, chiedere.' }
    [void](Test-O8Apk)
    Write-O8 (Invoke-Adb8 'telefono' @('install', '--user', '0', (Join-Path $o8Dir 'store-telefono.apk')))
    Write-O8 (Invoke-Adb8 'orologio' @('install', '--user', '0', (Join-Path $o8Dir 'store-2.apk')))
    foreach ($dove in 'telefono', 'orologio') { [void](Invoke-Shell8 $dove "pm grant --user 0 $o8Store android.permission.POST_NOTIFICATIONS") }
    [void](Invoke-Shell8 'orologio' "appops set --user 0 $o8Store REQUEST_INSTALL_PACKAGES allow")
    Open-O8 'orologio'
    Open-O8 'telefono'
}

# Sempre il componente esatto: sull'S25 c'è anche lo Store vero, con lo stesso nome e lo stesso tipo di link.
# Sul telefono 'orologio' apre la pagina Orologio dall'alto e ricontrolla l'orologio, come «Cerca di nuovo»; 'a' e 'b' la sola app.
function Open-O8([ValidateSet('telefono', 'orologio')][string]$Dove, [ValidateSet('', 'orologio', 'a', 'b')][string]$Pagina) {
    if ($Dove -eq 'orologio') { $cosa = "-n $o8Store/com.pampa.store.wear.MainActivity" }
    elseif ($Pagina) {
        $link = if ($Pagina -eq 'orologio') { 'pampastore://watch' } else { "pampastore://watch/$($o8Nomi[$Pagina])" }
        $cosa = "-a android.intent.action.VIEW -d $link -n $o8Store/com.pampa.store.MainActivity"
    }
    else { $cosa = "-n $o8Store/com.pampa.store.MainActivity" }
    Start-O8 $Dove $cosa
}

# Apre sull'orologio la prova A o B, che mostra versione e «Aperture: N».
function Open-O8Prova([ValidateSet('a', 'b')][string]$App) { Start-O8 'orologio' "-n $($o8Nomi[$App])/com.pampa.store.wearprobe.ProbeActivity" }

function Start-O8([string]$Dove, [string]$Cosa) {
    $o8Visti[$Dove].Clear()
    if ($Dove -eq 'orologio') { [void](Invoke-Shell8 $Dove 'input keyevent KEYCODE_WAKEUP') }
    [void](Invoke-Shell8 $Dove "am start --user 0 $Cosa")
    $fine = (Get-Date).AddSeconds(15)
    while ($true) {
        Start-Sleep -Milliseconds 700
        try { [void](Invoke-O8Davanti $Dove ':'); return } catch { if ((Get-Date) -gt $fine) { throw } }
    }
}

# Manda in sottofondo lo Store e ne chiude il processo, come fa Android quando gli serve memoria.
function Hide-O8([ValidateSet('telefono', 'orologio')][string]$Dove = 'telefono') {
    [void](Invoke-O8Davanti $Dove 'input keyevent KEYCODE_HOME')
    Start-Sleep -Seconds 2
    $vivo = Invoke-Shell8 $Dove "am kill --user 0 $o8Store; sleep 1; pidof $o8Store" -Tollera
    Write-O8 "Store, $($Dove): $(if ($vivo.Trim()) { 'ANCORA VIVO in sottofondo' } else { 'chiuso' })"
}

# Il processo dello Store di prova muore mentre davanti c'è la finestra di Android: «am kill» lì non basta, perché l'attività sotto è
# ancora visibile. Solo debug, e solo il nostro processo: il comando gira con la sua identità.
function Close-O8Processo([ValidateSet('telefono', 'orologio')][string]$Dove) {
    $resta = Invoke-Shell8 $Dove "p=`$(pidof $o8Store); run-as $o8Store kill -9 `$p; sleep 1; pidof $o8Store" -Tollera
    Write-O8 "Processo dello Store, $($Dove): $(if ($resta.Trim()) { 'ANCORA VIVO o ripartito' } else { 'morto' })"
}

# Come «Termina»: serve a ripartire da un'apertura vera.
function Stop-O8 { [void](Invoke-Shell8 'telefono' "am force-stop --user 0 $o8Store"); Write-O8 'Store del telefono terminato' }

# Il catalogo di prova con i file indicati. Non usa dispositivi.
function New-O8Catalogo([string[]]$File) {
    if (!$o8Dati) { [void](Test-O8Apk) }
    $voci = @(foreach ($nome in $File) {
        $dati = $o8Dati[$nome]
        @{ packageName = $o8Apk[$nome][0]; signers = @($o8Firma); stable = @{
            version = $dati.versione; versionCode = $dati.codice; minSdk = $dati.minimo; targetSdk = $dati.obiettivo; abis = @($dati.abi)
            releaseTag = 'o8'; apkAsset = $nome; sizeBytes = $dati.byte; sha256 = $dati.sha; changelog = "Prova O8, versione $($dati.codice)"
            releaseDate = '2026-12-17' } }
    })
    $manifest = Join-Path $o8Verbale 'watch-catalog.json'
    [IO.File]::WriteAllText($manifest, (ConvertTo-Json -InputObject $voci -Depth 6))
    $manifest
}

# Le versioni offerte. Esempio: Set-O8Catalogo -A 2 -B 1. Con -Polso le riceve anche l'orologio, per il gesto senza telefono.
function Set-O8Catalogo([int]$A, [int]$B, [ValidateSet('', '2', '3', 'qa')][string]$Store, [switch]$Polso) {
    $file = @()
    if ($A) { $file += "a-$A.apk" }
    if ($B) { $file += "b-$B.apk" }
    if ($Store) { $file += "store-$Store.apk" }
    $manifest = New-O8Catalogo $file
    foreach ($dove in @('telefono') + @(if ($Polso) { 'orologio' })) {
        # La cartella deve averla creata l'app: se la crea adb, l'app non la legge.
        $fine = (Get-Date).AddSeconds(15)
        while ((Invoke-Shell8 $dove "ls -d $o8File" -Tollera) -notmatch 'files') {
            if ((Get-Date) -gt $fine) { throw "Aprire prima lo Store di prova ($dove)" }
            Start-Sleep -Milliseconds 500
        }
        foreach ($nome in $file) {
            $presente = Invoke-Shell8 $dove "sha256sum $o8File/$nome" -Tollera
            if (!$presente.StartsWith($o8Dati[$nome].sha)) { [void](Invoke-Adb8 $dove @('push', (Join-Path $o8Dir $nome), "$o8File/$nome")) }
        }
        [void](Invoke-Adb8 $dove @('push', $manifest, "$o8File/watch-catalog.json"))
    }
    Write-O8 "Catalogo A=$A B=$B Store=$Store$(if ($Polso) { ', anche sul polso' })"
}

# --- Seguire un'operazione ------------------------------------------------------------------------

function Get-O8Riga([string]$Pacchetto) {
    $telefono = Read-O8Registro 'telefono'
    $polso = Read-O8Registro 'orologio'
    $testo = "installata=$(Get-O8Codice 'orologio' $Pacchetto)"
    foreach ($op in @($telefono.operations | Where-Object { $_ -and $_.pkg -ceq $Pacchetto })) {
        $testo += " | telefono v$($op.release.versionCode) $(if ($op.manual) { 'gesto' } else { 'automatico' }) $(if ($op.step) { $op.step } else { 'QUEUED' }) $($op.phase) $($op.reason) tentativi=$($op.retries)"
    }
    if ($polso.transfer -and $polso.transfer.offer.packageName -ceq $Pacchetto) {
        # I registri salvano solo i cambi di fase: la quota vera è il file che cresce sull'orologio.
        $quota = ''
        if ($polso.transfer.status.phase -eq 'receiving') {
            $byte = Invoke-Shell8 'orologio' "run-as $o8Store stat -c %s no_backup/$($polso.transfer.offer.operationId)-part.apk" -Tollera
            if ($byte -match '^\d+') { $quota = " $([int][Math]::Floor(20 * [long]$Matches[0] / $polso.transfer.offer.sizeBytes) * 5)%" }
        }
        $testo += " | polso $(if ($polso.transfer.own) { 'da solo' } else { 'dal telefono' }) $($polso.transfer.status.phase)$quota"
    }
    if ($polso.request -and $polso.request.packageName -ceq $Pacchetto) { $testo += " | richiesta $(if ($polso.request.own) { 'da solo' } else { 'al telefono' })" }
    $lavori = Invoke-Shell8 'orologio' "dumpsys jobscheduler $o8Store | grep -E '^ *JOB #.*$([regex]::Escape($o8Store))/|Unsatisfied constraints:'" -Tollera
    foreach ($lavoro in [regex]::Matches($lavori, '(?m)^ *JOB #\S+/2: [^\r\n]*\r?\n\s*Unsatisfied constraints:([^\r\n]*)')) {
        $testo += " | lavoro 2 manca=$($lavoro.Groups[1].Value.Trim())"
    }
    $testo
}

# Aspetta tenendo acceso lo schermo dell'orologio: spento, il suo Wi-Fi si addormenta e adb cade.
function Wait-O8([int]$Secondi) {
    $fine = (Get-Date).AddSeconds($Secondi)
    while ((Get-Date) -lt $fine) {
        [void](Invoke-Shell8 'orologio' 'input keyevent KEYCODE_WAKEUP' -Tollera)
        Start-Sleep -Seconds ([Math]::Max(1, [Math]::Min(8, ($fine - (Get-Date)).TotalSeconds)))
    }
}

# Scrive nel verbale ogni cambiamento di un'app, col tempo, finché arriva alla versione attesa.
# Con -Percento si ferma prima, quando sull'orologio è arrivata quella quota del file.
function Trace-O8([ValidateSet('a', 'b', 'store')][string]$App, [int]$Fino, [int]$Secondi = 300, [int]$Percento = 0) {
    $cronometro = [Diagnostics.Stopwatch]::StartNew()
    $prima = ''
    $sveglia = 0
    while ($cronometro.Elapsed.TotalSeconds -lt $Secondi) {
        # Un collegamento adb che cade per un momento non chiude la traccia.
        try {
            if ($cronometro.Elapsed.TotalSeconds -ge $sveglia) { [void](Invoke-Shell8 'orologio' 'input keyevent KEYCODE_WAKEUP' -Tollera); $sveglia = $cronometro.Elapsed.TotalSeconds + 8 }
            $riga = Get-O8Riga $o8Nomi[$App]
        } catch { $riga = 'adb non risponde' }
        if ($riga -cne $prima) { Write-O8 ("$App +{0:n1}s  {1}" -f $cronometro.Elapsed.TotalSeconds, $riga); $prima = $riga }
        if ($riga -match "^installata=$Fino(?!\d)") { return $true }
        if ($Percento -and $riga -match 'polso [^|]* receiving (\d+)%' -and [int]$Matches[1] -ge $Percento) { return $true }
        Start-Sleep -Milliseconds 300
    }
    Write-O8 "$App TEMPO SCADUTO: attesa la versione $Fino in $Secondi s"
    $false
}

# Il Bluetooth del telefono. Senza l'orologio vicino il telefono può bloccarsi: lo si dice, non si prova a sbloccarlo.
function Set-O8Bluetooth([bool]$Acceso) {
    [void](Invoke-Shell8 'telefono' "svc bluetooth $(if ($Acceso) { 'enable' } else { 'disable' })")
    $fine = (Get-Date).AddSeconds(15)
    do {
        Start-Sleep -Milliseconds 300
        $letto = (Invoke-Shell8 'telefono' 'settings get global bluetooth_on').Trim() -ne '0'
    } while ($letto -ne $Acceso -and (Get-Date) -lt $fine)
    if ($letto -ne $Acceso) { throw 'Il Bluetooth del telefono non ha cambiato stato' }
    Write-O8 "Bluetooth del telefono $(if ($Acceso) { 'acceso' } else { 'spento' })"
    if (Test-O8Bloccato) { Write-O8 'TELEFONO BLOCCATO: fermarsi e chiedere ad Alessio di sbloccarlo.' }
}

function Test-O8Bloccato([string]$Dove = 'telefono') {
    (Invoke-Shell8 $Dove "dumpsys activity activities | grep -c 'KeyguardShowing=true'" -Tollera).Trim() -notin '', '0'
}

# --- Schermo ---------------------------------------------------------------------------------------

# Le app che si possono leggere e toccare: le nostre e, sull'orologio, il programma di installazione di Android.
function Get-O8Ammessi([string]$Dove) {
    if (!$o8Ammessi[$Dove]) {
        $nomi = @($o8Nomi.Values)
        if ($Dove -eq 'orologio') {
            $sistema = (Invoke-Shell8 $Dove "pm list packages -s --user 0 | grep -E '[.]packageinstaller`$'" -Tollera) -split '\r?\n' |
                ForEach-Object { ($_ -replace '^package:', '').Trim() } | Where-Object { $_ }
            if (!$sistema) { Write-O8 'Programma di installazione non trovato: la conferma di Android la tocca Alessio.' }
            $nomi += @($sistema)
        }
        $o8Ammessi[$Dove] = $nomi
    }
    $o8Ammessi[$Dove]
}

# Il controllo e l'azione in un comando solo, sul dispositivo: l'azione parte se schermo acceso, niente blocco, e sia l'attività
# in primo piano sia la finestra col fuoco sono nostre. Con la tendina o il blocco l'app resta in primo piano ma il fuoco è di sistema.
$script:o8Controllo = @'
ok=" @NOMI@ ";
sveglio() { dumpsys power | grep -q 'mWakefulness=Awake'; };
sveglio || { @SVEGLIA@; };
sveglio || { echo O8:SPENTO; exit 0; };
a=$(dumpsys activity activities | grep -E 'topResumedActivity=|KeyguardShowing=');
case "$a" in *KeyguardShowing=true*) echo O8:BLOCCATO; exit 0;; esac;
p=$(echo "$a" | grep -m1 'topResumedActivity=' | sed -nE 's/.* u0 ([^ /}]+)[/].*/\1/p');
case "$ok" in *" $p "*) ;; *) echo O8:ALTRO; exit 0;; esac;
n=0;
for f in $(dumpsys window | grep -oE 'mCurrentFocus=Window[{][0-9a-f]+' | sed 's/.*{//' | sort -u); do
n=1;
p=$(dumpsys window windows | grep -A8 "Window #[0-9]* Window{$f " | grep -m1 -oE ' package=[^ ]+');
case "$ok" in *" ${p# package=} "*) ;; *) echo O8:ALTRO; exit 0;; esac;
done;
[ $n = 1 ] || { echo O8:ALTRO; exit 0; };
echo O8:SI;
@AZIONE@
'@

# Esegue l'azione solo se davanti c'è una nostra app. Se c'è altro si ferma, e non dice che cosa ha visto.
function Invoke-O8Davanti([ValidateSet('telefono', 'orologio')][string]$Dove, [string]$Azione) {
    $sveglia = if ($Dove -eq 'orologio') { 'input keyevent KEYCODE_WAKEUP; sleep 1' } else { ':' }
    $comando = $o8Controllo.Replace('@NOMI@', (Get-O8Ammessi $Dove) -join ' ').Replace('@SVEGLIA@', $sveglia).Replace('@AZIONE@', $Azione) -replace '\r?\n', ' '
    $esito = [regex]::Match((Invoke-Shell8 $Dove $comando -Tollera), '(?s)^(?:O8:SI\s+)?O8:(\w+)\s*(.*)$')
    switch ($esito.Groups[1].Value) {
        'SI' { return $esito.Groups[2].Value }
        'OCCUPATO' { return $null }
        'BLOCCATO' { throw "$Dove BLOCCATO: fermarsi e chiedere ad Alessio di sbloccarlo." }
        'SPENTO' { throw "Schermo spento ($Dove): chiedere ad Alessio di accenderlo e sbloccarlo." }
        'ALTRO' { throw "Davanti non c'è una nostra app ($Dove): non leggo e non tocco. Riaprire con Open-O8." }
        default { throw "Controllo dello schermo non riuscito ($Dove): non leggo e non tocco." }
    }
}

# Testi e posizioni della nostra app. Il contenuto si guarda prima sul dispositivo: se una sola voce non è nostra il file si
# cancella lì. Mentre lo schermo si muove uiautomator non riesce: niente risultato, dopo tre tentativi.
function Get-O8Schermo([string]$Dove, [int]$Tentativi = 3) {
    $nomi = (Get-O8Ammessi $Dove | ForEach-Object { [regex]::Escape($_) }) -join '|'
    $azione = 'x=/data/local/tmp/o8-ui.xml; rm -f $x; uiautomator dump $x >/dev/null 2>&1; ' +
        'if [ ! -s $x ]; then echo O8:OCCUPATO; ' +
        "elif grep -oE 'package=`"[^`"]+`"' `$x | sort -u | grep -qvE '^package=`"($nomi)`"`$'; then echo O8:ALTRO; " +
        'else cat $x; fi; rm -f $x'
    for ($i = 0; $i -lt $Tentativi; $i++) {
        $testo = Invoke-O8Davanti $Dove $azione
        if ($testo) { break }
    }
    if (!$testo) { Write-O8 "Schermo non leggibile mentre si muove ($Dove)"; return }
    $o8Visti[$Dove].Clear()
    foreach ($nodo in ([xml]$testo).SelectNodes('//node')) {
        $voci = @($nodo.GetAttribute('text'), $nodo.GetAttribute('content-desc') | Where-Object { $_ })
        if ($voci -and $nodo.GetAttribute('bounds') -match '\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]') {
            $punto = [pscustomobject]@{ Testo = $nodo.GetAttribute('text'); Descrizione = $nodo.GetAttribute('content-desc')
                X = [int](([int]$Matches[1] + [int]$Matches[3]) / 2); Y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2) }
            foreach ($voce in $voci) { if (!$o8Visti[$Dove][$voce]) { $o8Visti[$Dove][$voce] = $punto } }
            $punto
        }
    }
}

# Tocca il primo testo che comincia così, maiuscole comprese: «Installa» non prende «App installate» né «Installazioni».
# Se serve scorre fino in fondo, e sull'orologio poi risale; sul telefono si riparte dall'alto con Open-O8. Se lo schermo si
# muove troppo per leggerlo usa la posizione dell'ultima lettura, se c'è.
function Push-O8Tocco([ValidateSet('telefono', 'orologio')][string]$Dove, [string]$Testo, [int]$Scorrimenti = 16) {
    $misure = [regex]::Match((Invoke-Shell8 $Dove 'wm size'), '(\d+)x(\d+)\s*$')
    $largo = [int]$misure.Groups[1].Value; $alto = [int]$misure.Groups[2].Value
    $da = .7; $a = .35; $prima = ''
    # Sul telefono in basso c'è la barra delle schede, che sta sopra la pagina: lì non si tocca.
    $limite = if ($Dove -eq 'telefono') { $alto * .87 } else { $alto }
    for ($i = 0; $i -le $Scorrimenti; $i++) {
        $letto = @(Get-O8Schermo $Dove)
        foreach ($voce in @($o8Visti[$Dove].Keys)) {
            $punto = $o8Visti[$Dove][$voce]
            if ($voce -cnotmatch "^(?:$Testo)(?!\w)" -or $punto.Y -le 0 -or $punto.Y -ge $limite) { continue }
            # Sul telefono «Installa» e «Aggiorna» esistono anche per le app vere: si toccano solo quelli della pagina Orologio.
            if ($Dove -eq 'telefono' -and $voce -cmatch '^(Installa|Aggiorna|Install|Update|Apri|Open)(?!\w)' -and
                $punto.Descrizione -cnotmatch "^(Installa|Aggiorna|Install|Update), ($($o8Titoli.Values -join '|')), ." -and
                $punto.Descrizione -cnotmatch '^(Aggiorna tutto|Update all), .+, ') { continue }
            [void](Invoke-O8Davanti $Dove "input tap $($punto.X) $($punto.Y)")
            Write-O8 "Tocco su $($Dove): $Testo$(if (!$letto) { ' (posizione ricordata)' })"
            return
        }
        if (!$letto) { throw "Schermo non leggibile e «$Testo» mai visto ($Dove)" }
        $ora = ($letto | ForEach-Object { "$($_.Testo)|$($_.Descrizione)|$($_.Y)" }) -join '#'
        if ($ora -ceq $prima) {
            if ($Dove -eq 'telefono' -or $da -lt $a) { break }
            $da, $a = $a, $da
        }
        $prima = $ora
        $meta = [int]($largo / 2)
        [void](Invoke-O8Davanti $Dove "input swipe $meta $([int]($alto * $da)) $meta $([int]($alto * $a)) 300")
        $o8Visti[$Dove].Clear()
        Start-Sleep -Milliseconds 600
    }
    throw "Non trovo «$Testo» su $Dove"
}

# --- Fine --------------------------------------------------------------------------------------------

# Dall'inizio della finestra: le righe dello Store di prova, i suoi arresti e i suoi blocchi, senza indirizzi. Non svuota niente.
function Save-O8Log([string]$Nome, [datetime]$Da) {
    $nostro = [regex]::Escape($o8Store)
    $comando = (@'
l() { logcat "$@" -d -v threadtime -T '@DA@'; };
{ l PampaStore:V '*:S';
for p in $(l -b crash | grep -oE 'Process: @NOSTRO@, PID: [0-9]+' | grep -oE '[0-9]+$' | sort -u); do l -b crash | grep -E "^[0-9-]+ [0-9:.]+ +$p "; done;
l -b system | grep -E 'ANR in @NOSTRO@( |$)'; } | @PULISCI@
'@).Replace('@DA@', $Da.ToString('MM-dd HH:mm:ss.fff', [Globalization.CultureInfo]::InvariantCulture)).Replace('@NOSTRO@', $nostro).Replace('@PULISCI@', $o8Pulisci) -replace '\r?\n', ' '
    foreach ($dove in 'telefono', 'orologio') {
        $log = Invoke-Shell8 $dove $comando -Tollera
        [IO.File]::WriteAllText((Join-Path $o8Verbale "$Nome-$dove-log.txt"), $log)
        Write-O8 "Log $Nome, $($dove): $([regex]::Matches($log, "Process: $nostro,|ANR in $nostro").Count) arresti o blocchi dello Store di prova"
    }
}

# --- O6, prima installazione dal telefono ----------------------------------------------------------------

# Lo Store di prova sul solo telefono, a dati puliti. L'orologio deve esserne privo: è la prima installazione.
function Install-O6([ValidateSet('qa', 'debug')][string]$Variante) {
    if (!(Test-Path -LiteralPath (Join-Path $o8Verbale 'prima-telefono.txt'))) { throw 'Prima serve Save-O8Foto prima' }
    foreach ($dove in 'telefono', 'orologio') { if (Get-O8Codice $dove $o8Store) { throw "Store di prova già installato ($dove). Usare Reset-O6." } }
    if (!$o8Dati) { [void](Test-O8Apk) }
    $file = if ($Variante -eq 'qa') { 'store-telefono-qa.apk' } else { 'store-telefono.apk' }
    Write-O8 "Telefono, $($file): $(Invoke-Adb8 'telefono' @('install', '--user', '0', (Join-Path $o8Dir $file)))"
    [void](Invoke-Shell8 'telefono' "pm grant --user 0 $o8Store android.permission.POST_NOTIFICATIONS")
    Open-O8 'telefono'
}

# Le prove strumentali che servono, nel processo dello Store di prova. Installa il loro APK e lo toglie sempre.
# Non toccano né l'orologio né la rete: chiave, TLS e SPAKE2 su loopback, e il rifiuto di un APK per orologio.
function Test-O6Strumentale([ValidateSet('qa', 'debug')][string]$Variante) {
    $apk = Join-Path $o8Dir "prova-$Variante.apk"
    $badging = Invoke-O8 $o8Aapt @('dump', 'badging', $apk)
    if ($badging -notmatch "(?m)^package: name='$([regex]::Escape($o8Store))\.test'") { throw "prova-$Variante.apk non è l'APK delle prove" }
    if ((Invoke-O8 $o8Java @('-jar', $o8Jar, 'verify', '--print-certs', $apk)) -notmatch "certificate SHA-256 digest:\s*$o8Firma") { throw "prova-$Variante.apk non ha la chiave debug del PC" }
    $classi = @('io.github.muntashirakon.adb.WatchAdbTlsTest') + @(if ($Variante -eq 'debug') { 'com.pampa.store.platform.WatchArchiveTest' })
    $bene = $true
    [void](Invoke-Adb8 'telefono' @('install', '--user', '0', '-t', $apk))
    try {
        foreach ($classe in $classi) {
            $esito = Invoke-Shell8 'telefono' "am instrument --user 0 -w -e class $classe $o8Store.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | $o8Pulisci" -Tollera
            $passa = $esito -match '(?m)^OK \([1-9]\d* tests?\)'
            if (!$passa) { $bene = $false }
            Write-O8 "$Variante $($classe.Split('.')[-1]): $(if ($passa) { 'PASSA' } else { "FALLISCE`r`n$esito" })"
        }
    } finally { [void](Invoke-Adb8 'telefono' @('uninstall', '--user', '0', "$o8Store.test") -Tollera) }
    $bene
}

# Che cosa ha lasciato la prima installazione sull'orologio. Dell'identificativo di adb dice solo se si legge, non qual è.
function Get-O6Polso {
    $info = Invoke-Shell8 'orologio' "dumpsys package $o8Store | grep -E 'versionCode=|versionName=|PackageName='" -Tollera
    foreach ($campo in 'versionName', 'versionCode', 'installerPackageName', 'updateOwnerPackageName', 'initiatingPackageName') {
        $valore = [regex]::Match($info, "(?m)\b$campo=([^\s]*)")
        Write-O8 "Orologio, $campo = $(if ($valore.Success) { $valore.Groups[1].Value } else { '(assente)' })"
    }
    Write-O8 "Orologio, permesso di installare = $((Invoke-Shell8 'orologio' "appops get --user 0 $o8Store REQUEST_INSTALL_PACKAGES" -Tollera).Trim())"
    Write-O8 "Orologio, debug senza fili = $((Invoke-Shell8 'orologio' 'settings get global adb_wifi_enabled').Trim())"
    Write-O8 "Orologio, identificativo di adb $(if ((Invoke-Shell8 'orologio' 'getprop persist.adb.wifi.guid | wc -c').Trim() -in '', '0', '1') { 'NON leggibile dalla shell' } else { 'leggibile dalla shell' })"
}

# Toglie lo Store di prova dai due dispositivi, per ripartire puliti. Solo quel nome.
function Reset-O6 {
    foreach ($dove in 'orologio', 'telefono') {
        if (Get-O8Codice $dove $o8Store) { Write-O8 "Tolto, $($dove): $(Invoke-Adb8 $dove @('uninstall', '--user', '0', $o8Store))" }
    }
}

# --- Ripristino ------------------------------------------------------------------------------------------

# Riaccende il Bluetooth se era acceso, toglie solo i pacchetti di prova e verifica che il resto sia come prima.
function Remove-O8 {
    if ((Invoke-Shell8 'telefono' "pm list packages --user 0 $o8Store.test" -Tollera) -match '\.test') {
        Write-O8 "telefono, $o8Store.test: $(Invoke-Adb8 'telefono' @('uninstall', '--user', '0', "$o8Store.test") -Tollera)"
    }
    $prima = [IO.File]::ReadAllText((Join-Path $o8Verbale 'prima-telefono.txt'))
    if ($prima -match '(?m)^global bluetooth_on = [^0]' -and (Invoke-Shell8 'telefono' 'settings get global bluetooth_on').Trim() -eq '0') { Set-O8Bluetooth $true }
    foreach ($dove in 'orologio', 'telefono') {
        foreach ($nome in $o8Nomi.Values) {
            if ($dove -eq 'telefono' -and $nome -cne $o8Store) { continue }
            if (Get-O8Codice $dove $nome) { Write-O8 "$dove, $($nome): $(Invoke-Adb8 $dove @('uninstall', '--user', '0', $nome) -Tollera)" }
            if ((Invoke-Shell8 $dove "dumpsys package $nome | grep -cF 'Package [$nome]'" -Tollera).Trim() -notin '', '0') { Write-O8 "$dove, $nome RESTA SUL DISPOSITIVO" }
        }
    }
    Save-O8Foto 'dopo'
    Compare-O8Foto 'prima' 'dopo'
}
