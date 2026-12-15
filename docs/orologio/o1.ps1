#requires -Version 5.1
# Caricare con . .\o1.ps1 in ogni processo, anche dalla sola cartella di consegna.
param(
    [string]$Stato = (Join-Path $HOME 'Pampa-O1/o1-stato.json'),
    [string]$Adb = 'C:\Users\casua\AppData\Local\Android\Sdk\platform-tools\adb.exe',
    [string]$Java = 'java',
    [string]$ApksignerJar = 'C:\Users\casua\AppData\Local\Android\Sdk\build-tools\37.0.0\lib\apksigner.jar',
    [string]$ApkDir = $PSScriptRoot
)

$ErrorActionPreference = 'Stop'
$script:o1Stato = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Stato)
$script:o1Adb = $Adb
$script:o1Java = $Java
$script:o1Jar = $ApksignerJar
$script:o1Store = 'com.pampa.store.debug'
$script:o1Sonda = 'com.pampa.store.wearprobe'
$script:o1Dir = "/sdcard/Android/data/$o1Store/files/prova"
$script:o1Apk = @(
    Join-Path $ApkDir 'wear-debug.apk'
    Join-Path $ApkDir 'wear-probe-v1-debug.apk'
    Join-Path $ApkDir 'wear-probe-v2-debug.apk'
)

# In 5.1 ConvertFrom-Json restituisce oggetti anche ai livelli interni.
function ConvertTo-O1Hashtable($Valore) {
    if ($Valore -is [array]) {
        $elementi = [object[]]::new($Valore.Length)
        for ($i = 0; $i -lt $Valore.Length; $i++) {
            $elementi[$i] = ConvertTo-O1Hashtable $Valore[$i]
        }
        return ,$elementi
    }
    if ($Valore -is [System.Management.Automation.PSCustomObject]) {
        $tabella = @{}
        foreach ($campo in $Valore.PSObject.Properties) {
            $tabella[$campo.Name] = ConvertTo-O1Hashtable $campo.Value
        }
        return $tabella
    }
    return $Valore
}

function Read-O1Json([string]$Percorso) {
    ConvertTo-O1Hashtable (Get-Content -LiteralPath $Percorso -Raw -Encoding UTF8 | ConvertFrom-Json)
}

function Get-O1State {
    Read-O1Json $o1Stato
}

function Save-O1State($s) {
    $json = ConvertTo-Json -InputObject $s -Depth 5
    $temp = "$o1Stato.tmp"
    [IO.File]::WriteAllText($temp, $json)
    if ([IO.File]::Exists($o1Stato)) {
        # Senza backup. PowerShell convertirebbe $null in un nome di file vuoto.
        [IO.File]::Replace($temp, $o1Stato, [NullString]::Value)
    } else {
        [IO.File]::Move($temp, $o1Stato)
    }
}

function Assert-O1Address([string]$Indirizzo) {
    if ($Indirizzo -cnotmatch '\A([0-9]{1,3}(?:\.[0-9]{1,3}){3}):([0-9]{1,5})\z' -or
        [int]$Matches[2] -lt 1 -or [int]$Matches[2] -gt 65535 -or
        ($Matches[1].Split('.') | Where-Object { [int]$_ -gt 255 })) {
        throw 'Serve IPv4:porta letto sul Watch'
    }
}

# Leggere entrambe le pipe in parallelo. In Windows PowerShell 5.1 la redirezione
# nativa di stderr con Stop può interrompere anche un comando riuscito.
function Invoke-O1Process([string]$Programma, [string[]]$Argomenti, [string]$Codice) {
    if ($Programma -match '[\\/]') {
        $Programma = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Programma)
    }
    $info = [Diagnostics.ProcessStartInfo]::new($Programma)
    $info.UseShellExecute = $false
    $info.WorkingDirectory = $PWD.ProviderPath
    # Regole Windows per Arguments. Raddoppiare le barre inverse prima di ogni
    # virgoletta, inclusa quella di chiusura. Proteggere anche le virgolette interne.
    $info.Arguments = ($Argomenti | ForEach-Object {
        '"' + ($_ -replace '(\\*)"', '$1$1\"' -replace '(\\+)\z', '$1$1') + '"'
    }) -join ' '
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $info.StandardOutputEncoding = [Text.Encoding]::UTF8
    $info.StandardErrorEncoding = [Text.Encoding]::UTF8
    $info.RedirectStandardInput = [bool]$Codice
    # .NET Framework scrive subito il preambolo di Console.InputEncoding sullo stdin rediretto:
    # con la console in UTF-8 (65001) adb riceverebbe un BOM prima del codice.
    $vecchia = $null
    if ($Codice -and [Console]::InputEncoding.GetPreamble().Length) {
        $vecchia = [Console]::InputEncoding
        [Console]::InputEncoding = [Text.UTF8Encoding]::new($false)
    }
    try { $proc = [Diagnostics.Process]::Start($info) }
    finally { if ($vecchia) { [Console]::InputEncoding = $vecchia } }
    try {
        $out = $proc.StandardOutput.ReadToEndAsync()
        $err = $proc.StandardError.ReadToEndAsync()
        if ($Codice) {
            $bytes = [Text.Encoding]::UTF8.GetBytes($Codice + [char]10)
            $stdin = $proc.StandardInput.BaseStream
            $stdin.Write($bytes, 0, $bytes.Length)
            $stdin.Close()
            if (!$proc.WaitForExit(60000)) {
                $proc.Kill()
                throw 'RIPETERE: adb pair non ha risposto in 60 s. Controllare rete e porta di abbinamento.'
            }
        } else {
            $proc.WaitForExit()
        }
        @{ ExitCode = $proc.ExitCode; Stdout = $out.Result; Stderr = $err.Result }
    } finally { $proc.Dispose() }
}

function Invoke-O1Native([string]$Programma, [string[]]$Argomenti, [switch]$Ultimo) {
    $risultato = Invoke-O1Process $Programma $Argomenti
    $code = $risultato.ExitCode
    $output = $risultato.Stdout
    $stderr = $risultato.Stderr
    if ($Ultimo) {
        Write-Host "Spegnimento ADB senza fili, exit $code. Verificare dal polso anche se cade il collegamento."
    } elseif ($code -ne 0) {
        throw "RIPETERE il passo se è un errore di rete, altrimenti FERMARSI (Stop-O1): $Programma $($Argomenti[0]) ha restituito $code. $output $stderr"
    }
    if ($output) { $output.TrimEnd([char[]]"`r`n") -split '\r?\n' }
}

function Get-O1Sums {
    # SHA256SUMS di consegna: «<sha256>  <nome>», una riga per APK. Se c'è, deve coprire tutti e tre.
    $attesi = @{}
    $file = Join-Path (Split-Path $o1Apk[0]) 'SHA256SUMS'
    if (Test-Path -LiteralPath $file) {
        foreach ($riga in (Get-Content -LiteralPath $file -Encoding UTF8)) {
            if ($riga -match '^([0-9a-fA-F]{64})\s+\*?(\S+)\s*$') { $attesi[$Matches[2]] = $Matches[1].ToLowerInvariant() }
        }
        foreach ($apk in $o1Apk) {
            if (!$attesi.ContainsKey((Split-Path $apk -Leaf))) { throw "NON INSTALLARE: SHA256SUMS senza $(Split-Path $apk -Leaf)" }
        }
    }
    $attesi
}

function Test-O1Apk([string]$Firmatario = 'f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe') {
    $attesi = Get-O1Sums
    foreach ($apk in $o1Apk) {
        $lines = Invoke-O1Native $o1Java @('-jar', $o1Jar, 'verify', '--print-certs', $apk)
        # Build Tools 37 scrive «V2 Signer:» per gli APK della VM, le versioni precedenti «Signer #1».
        $certs = @($lines | Where-Object { $_ -match ' certificate SHA-256 digest:' })
        if ($certs.Count -ne 1 -or
            $certs[0] -notmatch '^(?:Signer #\d+|V\d+(?:\.\d+)? Signer:) certificate SHA-256 digest:\s*([0-9a-f]{64})\s*$') {
            throw "Firmatario assente o multiplo per $apk"
        }
        if ($Matches[1] -ne $Firmatario) { throw "Firma diversa per $apk" }
        $item = Get-Item -LiteralPath $apk
        $hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($attesi.Count -and $attesi[$item.Name] -cne $hash) {
            throw "NON INSTALLARE: SHA-256 di $($item.Name) diverso da SHA256SUMS. Avvisare l'orchestratore."
        }
        [pscustomobject]@{
            Nome = $item.Name
            Byte = $item.Length
            SHA256 = $hash
            Firmatario = $Firmatario
        }
    }
}

function Assert-O1PairAllowed {
    # Un abbinamento fallito non lascia stato; uno stato senza seriale né prova si può rifare.
    if (Test-Path -LiteralPath $o1Stato) {
        $s = Get-O1State
        if ($s.seriale -or $s.prova -or $s.chiusa) {
            throw 'NON ABBINARE: prova già iniziata. Usare Connect-O1, oppure un altro file di stato per una prova nuova.'
        }
    }
}

# Da lanciare PRIMA di chiedere il codice ad Alessio: controlla indirizzo, stato e server adb.
function Test-O1Pair([string]$Indirizzo) {
    Assert-O1Address $Indirizzo
    Assert-O1PairAllowed
    Invoke-O1Native $o1Adb @('start-server') | Out-Null
    "Pronto per l'abbinamento con $Indirizzo. Ora chiedere il codice con request_secret."
}

# Il codice passa solo dallo stdin. adb pair esce con 0 anche quando fallisce: conta il testo.
function Invoke-O1Pair([string]$Indirizzo, [string]$Codice) {
    Assert-O1Address $Indirizzo
    $esito = Invoke-O1Process $o1Adb @('pair', $Indirizzo) -Codice $Codice
    $testo = "$($esito.Stdout)$($esito.Stderr)".Replace($Codice, '******')
    if ($esito.ExitCode -ne 0) { throw "RIPETERE: adb pair ha restituito $($esito.ExitCode). $testo" }
    $testo
}

function Pair-O1([string]$Indirizzo, [string]$File) {
    try {
        Assert-O1Address $Indirizzo
        Assert-O1PairAllowed
        $codice = (Get-Content -LiteralPath $File -Raw -Encoding UTF8).Trim()
        if ($codice -cnotmatch '\A[0-9]{6}\z') { throw 'RIPETERE con un nuovo codice: codice di abbinamento non valido' }
        Invoke-O1Native $o1Adb @('start-server') | Out-Null
        $esito = [string](Invoke-O1Pair $Indirizzo $codice)
        $codice = $null
        Write-Host ($esito.Trim())
        if ($esito -notmatch 'Successfully paired to' -or $esito -match '(?i)\bFailed\b') {
            throw 'RIPETERE con un nuovo codice e la porta di abbinamento aggiornata: abbinamento fallito.'
        }
    } finally {
        if ($File) { Remove-Item -LiteralPath $File -Force -ErrorAction SilentlyContinue }
    }
    $esiti = Join-Path (Split-Path $o1Stato) (Get-Date -Format 'yyyyMMdd-HHmmss-fff')
    [void][IO.Directory]::CreateDirectory($esiti)
    Save-O1State @{ abbinamento = $Indirizzo; esiti = $esiti; prova = $false }
}

function Get-O1Serial([string]$Indirizzo) {
    Assert-O1Address $Indirizzo
    foreach ($prop in 'ro.serialno', 'ro.boot.serialno') {
        $serial = [string](Invoke-O1Native $o1Adb @('-s', $Indirizzo, 'shell', 'getprop', $prop))
        if ($serial.Trim() -notmatch '^(|unknown|null|0+)$') { return $serial.Trim() }
    }
    throw 'Seriale del Watch non leggibile'
}

function Test-WatchIdentity($s) {
    if (!$s.seriale -or (Get-O1Serial $s.indirizzo) -cne $s.seriale) {
        throw 'Seriale assente o diverso. Nessuna scrittura consentita.'
    }
}

function Invoke-WatchAdb($s, [string[]]$Comando) {
    Test-WatchIdentity $s
    Invoke-O1Native $o1Adb (@('-s', $s.indirizzo) + $Comando)
}

function Get-O1Boot($s) {
    $count = [string](Invoke-WatchAdb $s @('shell', 'settings', 'get', 'global', 'boot_count'))
    if ($count -notmatch '^\d+$') {
        throw 'boot_count non disponibile o non valido: caso 4 non dimostrabile. Annotare e passare alla pulizia (Stop-O1).'
    }
    [int]$count
}

function Connect-O1([string]$Indirizzo) {
    $s = Get-O1State
    Assert-O1Address $Indirizzo
    if (!$s.seriale -and ($s.indirizzo -or $s.prova)) { throw 'Stato incompleto. Manca il seriale salvato.' }
    $connesso = [string](Invoke-O1Native $o1Adb @('connect', $Indirizzo))
    if ($connesso -notmatch '(?i)\b(connected to|already connected)\b' -or $connesso -match '(?i)fail|cannot|unable') {
        throw "RIPETERE con la porta di CONNESSIONE letta ora sul Watch: $connesso"
    }
    $s.indirizzo = $Indirizzo
    if (!$s.seriale) { $s.seriale = Get-O1Serial $Indirizzo }
    Test-WatchIdentity $s
    $sdk = Invoke-WatchAdb $s @('shell', 'getprop', 'ro.build.version.sdk')
    $features = Invoke-WatchAdb $s @('shell', 'pm', 'list', 'features')
    if ([int]$sdk -lt 33 -or !($features -match '^feature:android\.hardware\.type\.watch(=|$)')) {
        throw 'Serve un Watch con SDK 33 o superiore'
    }
    # Anche se manca boot_count, resta possibile pulire su questa destinazione verificata.
    $s.bootCount = $null
    Save-O1State $s
    try { $s.bootCount = Get-O1Boot $s }
    catch {
        $s.bootCount = -1
        Write-Warning 'boot_count non disponibile: i casi 1–3 restano possibili, il caso 4 no.'
    }
    Save-O1State $s
    "Seriale $($s.seriale), SDK $sdk, boot_count $($s.bootCount), esiti in $($s.esiti)"
    foreach ($prop in 'ro.product.model', 'ro.build.version.release', 'ro.build.fingerprint') {
        Invoke-WatchAdb $s @('shell', 'getprop', $prop)
    }
}

function Get-O1Trial {
    $s = Get-O1State
    if ($s.prova -ne $true) { throw 'Questa prova non ha preparato lo Store' }
    $s
}

function Get-O1Packages($s) {
    Invoke-WatchAdb $s @('shell', 'pm', 'list', 'packages', 'com.pampa.store')
}

function Open-O1Store {
    Invoke-WatchAdb (Get-O1Trial) @('shell', 'am', 'start', '-W', '-n', "$o1Store/com.pampa.store.wear.MainActivity")
}

function Install-O1Store {
    $s = Get-O1State
    if ($s.prova -or $s.chiusa) { throw 'Prova già iniziata o chiusa' }
    if ($null -eq $s.bootCount) { throw 'Prima completare Connect-O1' }
    $apk = Test-O1Apk
    $presenti = Get-O1Packages $s
    if ("package:$o1Store" -in $presenti -or "package:$o1Sonda" -in $presenti) {
        throw 'Pacchetto già presente. Non installare né disinstallare.'
    }
    # Se si interrompe ADB durante install, sappiamo comunque che entrambi erano assenti.
    $s.prova = $true
    $s.firmatario = $apk[0].Firmatario
    Save-O1State $s
    Invoke-WatchAdb $s @('install', $o1Apk[0])
    Invoke-WatchAdb $s @('shell', 'appops', 'set', $o1Store, 'REQUEST_INSTALL_PACKAGES', 'allow')
    Invoke-WatchAdb $s @('shell', 'appops', 'get', $o1Store, 'REQUEST_INSTALL_PACKAGES')
    Open-O1Store
}

function Send-O1Sonde {
    $s = Get-O1Trial
    Test-O1Apk -Firmatario $s.firmatario
    foreach ($n in 1, 2) { Invoke-WatchAdb $s @('push', $o1Apk[$n], "$o1Dir/v$n.apk") }
}

function Save-WatchCase([ValidatePattern('^[a-z0-9-]+$')][string]$Nome) {
    $s = Get-O1Trial
    $base = Join-Path $s.esiti ("$Nome-" + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
    Invoke-WatchAdb $s @('pull', "$o1Dir/esito.json", "$base.json") | Out-Host
    $events = (Read-O1Json "$base.json").events
    Invoke-WatchAdb $s @('logcat', '-d', '-v', 'threadtime', '-s', 'PampaStoreWearO1:I') |
        Set-Content -LiteralPath "$base.log" -Encoding UTF8
    Invoke-WatchAdb $s @('shell', 'dumpsys', 'package', $o1Sonda) | Set-Content -LiteralPath "$base-package.txt" -Encoding UTF8
    Select-String -LiteralPath "$base-package.txt" -Encoding UTF8 -Pattern 'versionCode=|initiatingPackageName|installingPackageName|installerPackageName|updateOwnerPackageName|packageSource' | Out-Host
    Write-Host "Rapporto in $base.json"
    if (!$events) { throw 'Rapporto senza eventi' }
    $events
}

function Disable-WatchWifiAdb($s) {
    Test-WatchIdentity $s
    Invoke-O1Native $o1Adb @('-s', $s.indirizzo, 'shell', 'settings', 'put', 'global', 'adb_wifi_enabled', '0') -Ultimo
}

function Remove-WatchTestPackages {
    $s = Get-O1State
    $errori = @()
    try {
        if ($s.prova -eq $true) {
            $presenti = Get-O1Packages $s
            foreach ($pkg in $o1Sonda, $o1Store) {
                if ("package:$pkg" -notin $presenti) { continue }
                try { Invoke-WatchAdb $s @('uninstall', $pkg) }
                catch { $errori += "$pkg — $_" }
            }
            $residui = Get-O1Packages $s
            if ("package:$o1Store" -in $residui -or "package:$o1Sonda" -in $residui) {
                $errori += "Controllare i pacchetti rimasti. $residui"
            }
        }
        if ($errori) { throw ($errori -join [Environment]::NewLine) }
        $s.prova = $false
        $s.chiusa = $true
        Save-O1State $s
    } finally {
        Disable-WatchWifiAdb $s
    }
}

function Stop-O1 {
    try {
        if ((Get-O1State).prova) { Save-WatchCase 'ultimo' | Select-Object -Last 5 }
    } finally {
        Remove-WatchTestPackages
    }
}

function Invoke-O1Caso1 {
    Save-WatchCase 'rifiuto' | Select-Object -Last 8
}

function Invoke-O1Caso2 {
    Save-WatchCase 'prima' | Select-Object -Last 8
}

function Save-O1Dialogo {
    $s = Get-O1Trial
    $path = Join-Path $s.esiti (Get-Date -Format "'dialogo-'yyyyMMdd-HHmmss-fff'.txt'")
    $righe = Invoke-WatchAdb $s @('shell', 'dumpsys', 'activity', 'activities') |
        Select-String 'mResumedActivity|topResumedActivity'
    $righe | Set-Content -LiteralPath $path -Encoding UTF8
    $righe
}

function Invoke-O1Caso3([ValidateSet('Inizio', 'Consenso', 'Esito', 'Ripeti')][string]$Passo = 'Esito') {
    $s = Get-O1Trial
    if ($Passo -in 'Inizio', 'Ripeti') {
        if ($Passo -eq 'Inizio' -and $s.inizioV2) { throw 'Tentativo già avviato. Usare Ripeti solo per diagnosi.' }
        if ($Passo -eq 'Ripeti') {
            # Attendere dal termine del tentativo precedente, anche in una shell nuova.
            Write-Host 'Solo diagnosi. Attesa di 60 s prima di riprovare.'
            Start-Sleep -Seconds 60
        }
        $s.inizioEventi = @(Save-WatchCase "v2-$($Passo.ToLower())").Count
        Open-O1Store
        $s.inizioV2 = (Get-Date).ToString('o')
        Add-Content -LiteralPath (Join-Path $s.esiti 'tentativi-v2.txt') -Encoding UTF8 -Value "$Passo $($s.inizioV2)"
        Save-O1State $s
        "Ora $($s.inizioV2). Alessio può toccare Aggiorna a v2."
        return
    }
    if ($null -eq $s.inizioEventi) { throw 'RIPETERE dopo Invoke-O1Caso3 -Passo Inizio' }
    $events = @(Save-WatchCase "v2-$($Passo.ToLower())")
    $primo = $events | Select-Object -Skip $s.inizioEventi | Where-Object {
        $_.step -eq 'creazione' -and $_.targetVersion -eq 2 -and
        $_.userActionNotRequired -eq $true -and $_.installedVersion -eq 1
    } | Select-Object -First 1
    if (!$primo) { throw 'ANNOTARE «aggiornamento senza consenso non avviato»: nessun aggiornamento v2 sopra v1 dopo Inizio. Controllare che v1 fosse installata, poi passare al caso 4.' }
    $sessione = @($events | Where-Object { $_.sessionId -eq $primo.sessionId })
    $sessione
    $consenso = @($sessione | Where-Object { $_.status -eq -1 })
    $fine = $sessione | Where-Object { $null -ne $_.status } | Select-Object -Last 1
    if ($consenso) {
        Write-Warning "Aggiornamento senza consenso: NON riuscito, la sessione $($primo.sessionId) ha ricevuto -1. Valutare SessionInfo, extra e dialogo."
    } elseif ($fine.status -eq 0 -and $fine.installedVersion -eq 2) {
        "Aggiornamento senza consenso: RIUSCITO (sessione $($primo.sessionId), esito 0, versione 2, nessun -1)."
    } else {
        Write-Warning "Esito non concluso per la sessione $($primo.sessionId): ultimo stato $($fine.status). Salvare di nuovo più tardi."
    }
}

function Invoke-O1Caso4(
    [ValidateSet('Prepara', 'Prima', 'Dopo', 'Ripresa', 'Esito')][string]$Passo = 'Esito',
    [string]$Indirizzo
) {
    $s = Get-O1Trial
    switch ($Passo) {
        'Prepara' {
            if ("package:$o1Sonda" -in (Get-O1Packages $s)) {
                Invoke-WatchAdb $s @('uninstall', $o1Sonda)
            }
            Open-O1Store
        }
        'Prima' {
            $events = @(Save-WatchCase 'prima-riavvio')
            $pending = $events | Where-Object { $_.phase } | Select-Object -Last 1
            $boot = Get-O1Boot $s
            if ($pending.phase -ne 'CONFIRM' -or $pending.targetVersion -ne 1 -or
                $null -eq $pending.sessionId -or $pending.bootCount -ne $boot -or
                $pending.step -in 'tocco conferma', 'apertura conferma') {
                throw 'RIPETERE dopo «Installa» v1, senza toccare «Conferma»: manca la v1 in CONFIRM prima del tocco'
            }
            if ($events | Where-Object { $_.sessionId -eq $pending.sessionId -and $_.step -in 'tocco conferma', 'apertura conferma' }) {
                throw 'RIPETERE da Invoke-O1Caso4 -Passo Prepara: la conferma di questa sessione è già stata toccata.'
            }
            $s.prima = @{ id = $pending.sessionId; boot = $boot; eventi = $events.Count }
            $s.dopo = $null
            Save-O1State $s
            $s.prima
        }
        'Dopo' {
            if (!$s.prima) { throw 'Manca il salvataggio prima del riavvio' }
            Connect-O1 -Indirizzo $Indirizzo
            $s = Get-O1Trial
            if ($s.bootCount -lt 0) { throw 'FERMARSI (Stop-O1): boot_count non disponibile dopo il riavvio. Riavvio non dimostrabile.' }
            if ($s.bootCount -eq $s.prima.boot) { throw 'RIPETERE dopo un vero riavvio: boot_count invariato. Riavvio non dimostrato.' }
            $s.dopo = $s.bootCount
            Save-O1State $s
            Invoke-WatchAdb $s @('shell', 'appops', 'get', $o1Store, 'REQUEST_INSTALL_PACKAGES')
            Save-WatchCase 'dopo-riavvio' | Select-Object -Last 8
        }
        'Ripresa' { Save-WatchCase 'ripresa' | Select-Object -Last 8 }
        'Esito' {
            $events = @(Save-WatchCase 'fine-riavvio')
            if (!$s.prima -or $null -eq $s.dopo -or $s.prima.boot -eq $s.dopo -or (Get-O1Boot $s) -ne $s.dopo) {
                throw 'Riavvio non verificato'
            }
            $fase = 0
            foreach ($e in ($events | Select-Object -Skip $s.prima.eventi)) {
                if ($e.sessionId -ne $s.prima.id -or $e.bootCount -ne $s.dopo -or $e.targetVersion -ne 1) { continue }
                $e
                if ($fase -eq 0 -and $e.phase -eq 'RESUMABLE') { $fase = 1 }
                elseif ($fase -eq 1 -and $e.step -eq 'ripresa') { $fase = 2 }
                elseif ($fase -eq 2 -and $e.status -eq -1 -and $e.phase -eq 'CONFIRM') { $fase = 3 }
                elseif ($fase -eq 3 -and $e.status -eq 0 -and $e.phase -eq 'INSTALLED' -and $e.installedVersion -eq 1) {
                    "Conferma ritrovata per la sessione $($s.prima.id). Verificare anche il gesto e la v1 sul polso."
                    return
                }
            }
            throw 'Conferma non recuperata o evidenza incompleta. Annotare il ramo osservato.'
        }
    }
}
