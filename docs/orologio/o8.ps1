#requires -Version 5.1
# O8, consegna telefono -> orologio. Si carica con:  . .\o8.ps1 -Telefono <seriale> -Orologio <ip:porta>
# Non disinstalla e non modifica niente fuori dai quattro pacchetti di prova. Non spegne il debug senza fili.
param(
    [Parameter(Mandatory = $true)][string]$Telefono,
    [Parameter(Mandatory = $true)][string]$Orologio,
    [string]$Cartella = $PSScriptRoot,
    [string]$Verbale = (Join-Path $Cartella 'verbale'),
    [string]$Sdk = 'C:\Users\casua\AppData\Local\Android\Sdk',
    [string]$Java = 'java'
)

$ErrorActionPreference = 'Stop'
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
$script:o8Apk = [ordered]@{ 'store-telefono.apk' = @($o8Store, 35) }
foreach ($n in 2, 3) { $o8Apk["store-$n.apk"] = @($o8Store, $n) }
foreach ($app in 'a', 'b') { foreach ($n in 1..5) { $o8Apk["$app-$n.apk"] = @($o8Nomi[$app], $n) } }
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
        if ($processo.ExitCode -ne 0 -and !$Tollera) {
            throw "$([IO.Path]::GetFileName($Programma)) $($Argomenti -join ' ') -> $($processo.ExitCode). $($testo.Result) $($errori.Result)"
        }
        $testo.Result.TrimEnd()
    } finally { $processo.Dispose() }
}

function Invoke-Adb8([ValidateSet('telefono', 'orologio')][string]$Dove, [string[]]$Comando, [switch]$Tollera) {
    Invoke-O8 $o8Adb (@('-s', $o8[$Dove]) + $Comando) -Tollera:$Tollera
}

function Invoke-Shell8([string]$Dove, [string]$Comando, [switch]$Tollera) { Invoke-Adb8 $Dove @('shell', $Comando) -Tollera:$Tollera }

function Write-O8([string]$Testo) {
    $riga = '{0:HH:mm:ss.fff}  {1}' -f (Get-Date), $Testo
    Write-Host $riga
    [IO.File]::AppendAllText((Join-Path $o8Verbale 'verbale.txt'), $riga + "`r`n")
}

# --- APK -----------------------------------------------------------------------------------------

# Copia gli APK costruiti con i nomi brevi del copione. Lo Store 3 si costruisce a parte: prima copiare il 2.
function Copy-O8Apk([string]$Worktree, [ValidateSet(2, 3)][int]$Store) {
    $copie = @{ "store-$Store.apk" = 'wear/build/outputs/apk/debug/wear-debug.apk' }
    if ($Store -eq 2) {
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
        if ($polso -eq ($nome -eq 'store-telefono.apk')) { throw "${nome}: dispositivo sbagliato" }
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
        $pacchetti = (Invoke-Shell8 $dove 'pm list packages') -split '\r?\n' | ForEach-Object { $_ -replace '^package:', '' } |
            Where-Object { $_ -match 'pampa|fluid|antigravity|kazzen' } | Sort-Object
        foreach ($pacchetto in $pacchetti) {
            $info = Invoke-Shell8 $dove "dumpsys package $pacchetto"
            $campi = foreach ($campo in 'versionCode', 'firstInstallTime', 'lastUpdateTime', 'installerPackageName', 'updateOwnerPackageName') {
                "$campo=$([regex]::Match($info, "(?m)\b$campo=([^\r\n]*?)(?: minSdk.*)?$").Groups[1].Value.Trim())"
            }
            $righe += "$pacchetto $($campi -join ' ')"
        }
        [IO.File]::WriteAllLines((Join-Path $o8Verbale "$Nome-$dove.txt"), [string[]]$righe)
        [IO.File]::WriteAllText((Join-Path $o8Verbale "$Nome-$dove-bluetooth.txt"), (Invoke-Shell8 $dove 'dumpsys bluetooth_manager' -Tollera))
        [IO.File]::WriteAllText((Join-Path $o8Verbale "$Nome-$dove-notifiche.txt"), (Invoke-Shell8 $dove 'dumpsys notification' -Tollera))
        Write-O8 "Foto $Nome, $dove ($($pacchetti.Count) pacchetti)"
    }
}

# Che cosa è cambiato fra due foto. Con -VereSole ignora i pacchetti di prova.
function Compare-O8Foto([string]$Prima, [string]$Dopo, [switch]$VereSole) {
    $uguali = $true
    foreach ($dove in 'telefono', 'orologio') {
        $due = foreach ($nome in $Prima, $Dopo) { , @([IO.File]::ReadAllLines((Join-Path $o8Verbale "$nome-$dove.txt")) |
            Where-Object { !$VereSole -or ($_ -split ' ')[0] -cnotin $o8Nomi.Values }) }
        foreach ($riga in @(Compare-Object $due[0] $due[1])) {
            $uguali = $false
            Write-O8 "$dove $($riga.SideIndicator) $($riga.InputObject)"
        }
    }
    if ($uguali) { Write-O8 "Nessuna differenza fra $Prima e $Dopo" }
    $uguali
}

function Get-O8Codice([string]$Dove, [string]$Pacchetto) {
    $riga = [regex]::Match((Invoke-Shell8 $Dove "pm list packages --show-versioncode $Pacchetto" -Tollera),
        "(?m)^package:$([regex]::Escape($Pacchetto)) versionCode:(\d+)")
    if ($riga.Success) { [int]$riga.Groups[1].Value } else { 0 }
}

function Read-O8Registro([string]$Dove) {
    $nome = if ($Dove -eq 'telefono') { 'watch-queue-v1.json' } else { 'watch-store.json' }
    $testo = Invoke-Shell8 $Dove "run-as $o8Store cat no_backup/$nome" -Tollera
    if ($testo -notmatch '^\s*\{') { return $null }
    $testo | ConvertFrom-Json
}

# --- Installazione e catalogo --------------------------------------------------------------------

function Install-O8 {
    foreach ($app in 'a', 'b', 'store') { if (Get-O8Codice 'orologio' $o8Nomi[$app]) { throw "Già sull'orologio: $($o8Nomi[$app]). Non disinstallare, chiedere." } }
    if (Get-O8Codice 'telefono' $o8Store) { throw 'Store di prova già sul telefono. Non disinstallare, chiedere.' }
    [void](Test-O8Apk)
    Write-O8 (Invoke-Adb8 'telefono' @('install', (Join-Path $o8Dir 'store-telefono.apk')))
    Write-O8 (Invoke-Adb8 'orologio' @('install', (Join-Path $o8Dir 'store-2.apk')))
    foreach ($dove in 'telefono', 'orologio') { [void](Invoke-Shell8 $dove "pm grant $o8Store android.permission.POST_NOTIFICATIONS") }
    [void](Invoke-Shell8 'orologio' "appops set $o8Store REQUEST_INSTALL_PACKAGES allow")
    Open-O8 'orologio'
    Open-O8 'telefono'
}

# Sempre il componente esatto: sull'S25 c'è anche lo Store vero, con lo stesso nome e lo stesso tipo di link.
function Open-O8([string]$Dove, [string]$App) {
    if ($Dove -eq 'orologio') { $comando = "am start -n $o8Store/com.pampa.store.wear.MainActivity" }
    elseif ($App) { $comando = "am start -a android.intent.action.VIEW -d pampastore://watch/$($o8Nomi[$App]) -n $o8Store/com.pampa.store.MainActivity" }
    else { $comando = "am start -n $o8Store/com.pampa.store.MainActivity" }
    [void](Invoke-Shell8 $Dove $comando)
}

# Le versioni offerte. Esempio: Set-O8Catalogo -A 2 -B 1. Con -Polso le riceve anche l'orologio, per il gesto senza telefono.
function Set-O8Catalogo([int]$A, [int]$B, [int]$Store, [switch]$Polso) {
    if (!$o8Dati) { [void](Test-O8Apk) }
    $file = @()
    if ($A) { $file += "a-$A.apk" }
    if ($B) { $file += "b-$B.apk" }
    if ($Store) { $file += "store-$Store.apk" }
    $voci = @(foreach ($nome in $file) {
        $dati = $o8Dati[$nome]
        @{ packageName = $o8Apk[$nome][0]; signers = @($o8Firma); stable = @{
            version = $dati.versione; versionCode = $dati.codice; minSdk = $dati.minimo; targetSdk = $dati.obiettivo; abis = @($dati.abi)
            releaseTag = 'o8'; apkAsset = $nome; sizeBytes = $dati.byte; sha256 = $dati.sha; changelog = "Prova O8, versione $($dati.codice)"
            releaseDate = '2026-12-17' } }
    })
    $manifest = Join-Path $o8Verbale 'watch-catalog.json'
    [IO.File]::WriteAllText($manifest, (ConvertTo-Json -InputObject $voci -Depth 6))
    foreach ($dove in @('telefono') + @(if ($Polso) { 'orologio' })) {
        # La cartella deve averla creata l'app: se la crea adb, l'app non la legge.
        if ((Invoke-Shell8 $dove "ls -d $o8File" -Tollera) -notmatch 'files') { throw "Aprire prima lo Store di prova ($dove)" }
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
        $testo += " | telefono v$($op.release.versionCode) $(if ($op.manual) { 'gesto' } else { 'automatico' }) $(if ($op.step) { $op.step } else { 'QUEUED' }) $($op.phase) $($op.reason)" +
            " $([int](20 * $op.progress) * 5)% tentativi=$($op.retries)"
    }
    if ($polso.transfer -and $polso.transfer.offer.packageName -ceq $Pacchetto) {
        $testo += " | polso $(if ($polso.transfer.own) { 'da solo' } else { 'dal telefono' }) $($polso.transfer.status.phase) $([int](20 * $polso.transfer.status.progress) * 5)%"
    }
    if ($polso.request -and $polso.request.packageName -ceq $Pacchetto) { $testo += " | richiesta $(if ($polso.request.own) { 'da solo' } else { 'al telefono' })" }
    $lavori = Invoke-Shell8 'orologio' "dumpsys jobscheduler $o8Store" -Tollera
    foreach ($blocco in [regex]::Matches($lavori, '(?ms)^  JOB #\S+/2: .*?(?=^  JOB #|^\S|\z)')) {
        $testo += " | lavoro 2 manca=$([regex]::Match($blocco.Value, '(?m)Unsatisfied constraints:([^\r\n]*)').Groups[1].Value.Trim())"
    }
    $testo
}

# Scrive nel verbale ogni cambiamento di un'app, col tempo, finché arriva alla versione attesa.
function Trace-O8([ValidateSet('a', 'b', 'store')][string]$App, [int]$Fino, [int]$Secondi = 300) {
    $cronometro = [Diagnostics.Stopwatch]::StartNew()
    $prima = ''
    while ($cronometro.Elapsed.TotalSeconds -lt $Secondi) {
        $riga = Get-O8Riga $o8Nomi[$App]
        if ($riga -cne $prima) { Write-O8 ("$App +{0:n1}s  {1}" -f $cronometro.Elapsed.TotalSeconds, $riga); $prima = $riga }
        if ($riga -match "^installata=$Fino(?!\d)") { return $true }
        Start-Sleep -Milliseconds 500
    }
    Write-O8 "$App TEMPO SCADUTO: attesa la versione $Fino in $Secondi s"
    $false
}

function Set-O8Bluetooth([bool]$Acceso) {
    [void](Invoke-Shell8 'telefono' "svc bluetooth $(if ($Acceso) { 'enable' } else { 'disable' })")
    $fine = (Get-Date).AddSeconds(15)
    do {
        Start-Sleep -Milliseconds 300
        $letto = (Invoke-Shell8 'telefono' 'settings get global bluetooth_on').Trim() -ne '0'
    } while ($letto -ne $Acceso -and (Get-Date) -lt $fine)
    if ($letto -ne $Acceso) { throw 'Il Bluetooth del telefono non ha cambiato stato' }
    Write-O8 "Bluetooth del telefono $(if ($Acceso) { 'acceso' } else { 'spento' })"
}

# --- Schermo ---------------------------------------------------------------------------------------

function Get-O8Schermo([string]$Dove) {
    [void](Invoke-Shell8 $Dove 'uiautomator dump /sdcard/o8-ui.xml')
    $xml = [xml](Invoke-Shell8 $Dove 'cat /sdcard/o8-ui.xml; rm /sdcard/o8-ui.xml')
    foreach ($nodo in $xml.SelectNodes('//node')) {
        $testo = @($nodo.GetAttribute('text'), $nodo.GetAttribute('content-desc') | Where-Object { $_ }) -join ' / '
        if ($testo -and $nodo.GetAttribute('bounds') -match '\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]') {
            [pscustomobject]@{ App = $nodo.GetAttribute('package'); Testo = $testo
                X = [int](([int]$Matches[1] + [int]$Matches[3]) / 2); Y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2) }
        }
    }
}

# Tocca il primo testo che corrisponde, scorrendo in basso se serve. Rifiuta di toccare lo Store vero.
function Push-O8Tocco([string]$Dove, [string]$Testo, [int]$Scorrimenti = 8) {
    $misure = [regex]::Match((Invoke-Shell8 $Dove 'wm size'), '(\d+)x(\d+)\s*$')
    $largo = [int]$misure.Groups[1].Value; $alto = [int]$misure.Groups[2].Value
    for ($i = 0; $i -le $Scorrimenti; $i++) {
        $nodo = Get-O8Schermo $Dove | Where-Object { $_.Testo -match $Testo -and $_.Y -gt 0 -and $_.Y -lt $alto } | Select-Object -First 1
        if ($nodo) {
            if ($nodo.App -ceq 'com.pampa.store') { throw 'Davanti c''è lo Store vero: non tocco.' }
            [void](Invoke-Shell8 $Dove "input tap $($nodo.X) $($nodo.Y)")
            Write-O8 "Tocco su $($Dove): $($nodo.Testo)"
            return
        }
        $meta = [int]($largo / 2)
        [void](Invoke-Shell8 $Dove "input swipe $meta $([int]($alto * .7)) $meta $([int]($alto * .35)) 300")
        Start-Sleep -Milliseconds 600
    }
    throw "Non trovo «$Testo» su $Dove"
}

# --- Fine --------------------------------------------------------------------------------------------

# Registri di sistema dei soli Store di prova dall'inizio della finestra. Non svuota niente.
function Save-O8Log([string]$Nome, [datetime]$Da) {
    foreach ($dove in 'telefono', 'orologio') {
        $log = Invoke-Shell8 $dove "logcat -d -v threadtime -T '$($Da.ToString('MM-dd HH:mm:ss.fff'))' PampaStore:V AndroidRuntime:E ActivityManager:W PackageInstaller:I JobScheduler:W *:S" -Tollera
        [IO.File]::WriteAllText((Join-Path $o8Verbale "$Nome-$dove-log.txt"), $log)
        $guasti = [regex]::Matches($log, "Process: $([regex]::Escape($o8Store))|ANR in $([regex]::Escape($o8Store))").Count
        Write-O8 "Log $Nome, $($dove): $guasti arresti o blocchi dello Store di prova"
    }
}

# Toglie solo i pacchetti di prova e verifica che il resto sia come prima.
function Remove-O8 {
    foreach ($nome in $o8Nomi.Values) { if (Get-O8Codice 'orologio' $nome) { Write-O8 "orologio, $($nome): $(Invoke-Adb8 'orologio' @('uninstall', $nome))" } }
    if (Get-O8Codice 'telefono' $o8Store) { Write-O8 "telefono, $($o8Store): $(Invoke-Adb8 'telefono' @('uninstall', $o8Store))" }
    Save-O8Foto 'dopo'
    Compare-O8Foto 'prima' 'dopo'
}
