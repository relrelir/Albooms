# Shared helpers for deploy-tv.ps1 and deploy-phone.ps1.
# Keep this file ASCII: Windows PowerShell 5.1 reads scripts without a BOM as ANSI.

$Script:Root = Split-Path -Parent $PSScriptRoot
$Script:SettingsFile = Join-Path $Script:Root 'deploy.local.properties'

function Write-Step([string]$Text) { Write-Host "==> $Text" -ForegroundColor Cyan }
function Write-Ok([string]$Text) { Write-Host "OK  $Text" -ForegroundColor Green }

function Get-SdkDir {
    $lp = Join-Path $Script:Root 'local.properties'
    if (Test-Path $lp) {
        $line = Get-Content $lp | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
        if ($line) { return (($line -replace '^sdk\.dir=', '') -replace '\\:', ':' -replace '\\\\', '\') }
    }
    if ($env:ANDROID_HOME) { return $env:ANDROID_HOME }
    return Join-Path $env:LOCALAPPDATA 'Android\Sdk'
}

function Get-Adb {
    $adb = Join-Path (Get-SdkDir) 'platform-tools\adb.exe'
    if (-not (Test-Path $adb)) {
        throw "adb not found at $adb. In Android Studio open SDK Manager and install 'Android SDK Platform-Tools'."
    }
    return $adb
}

# Runs adb and returns its output (stdout and stderr) as strings.
function Invoke-Adb([string[]]$AdbArgs) {
    $adb = Get-Adb
    $ErrorActionPreference = 'Continue'
    $out = & $adb @AdbArgs 2>&1 | ForEach-Object { "$_" }
    return $out
}

function Initialize-Java {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) { return }
    $jbr = 'C:\Program Files\Android\Android Studio\jbr'
    if (Test-Path (Join-Path $jbr 'bin\java.exe')) { $env:JAVA_HOME = $jbr; return }
    throw 'Java not found. Install Android Studio or set JAVA_HOME.'
}

function Invoke-GradleBuild([string]$Task) {
    Initialize-Java
    Write-Step "Building ($Task). The first build can take a few minutes..."
    # Run from the project folder instead of passing -p: the folder name is Hebrew and
    # some tools mangle non-ASCII command-line arguments.
    Push-Location $Script:Root
    try {
        & (Join-Path $Script:Root 'gradlew.bat') $Task --console=plain -q
        if ($LASTEXITCODE -ne 0) { throw "Build failed ($Task)." }
    } finally {
        Pop-Location
    }
}

function Copy-ToDist([string]$Apk, [string]$Name) {
    if (-not (Test-Path $Apk)) { throw "APK not found: $Apk. Run without -NoBuild." }
    $dist = Join-Path $Script:Root 'dist'
    New-Item -ItemType Directory -Force $dist | Out-Null
    Copy-Item $Apk (Join-Path $dist $Name) -Force
    Write-Ok "APK for installing by file: dist\$Name"
}

function Read-Settings {
    $h = @{}
    if (Test-Path $Script:SettingsFile) {
        Get-Content $Script:SettingsFile | ForEach-Object {
            if ($_ -match '^\s*([^#=]+?)\s*=\s*(.*)$') { $h[$Matches[1]] = $Matches[2] }
        }
    }
    return $h
}

function Save-Setting([string]$Key, [string]$Value) {
    $h = Read-Settings
    $h[$Key] = $Value
    $lines = @('# Machine-specific deploy settings. Not in git.')
    $lines += $h.GetEnumerator() | Sort-Object Name | ForEach-Object { "$($_.Name)=$($_.Value)" }
    Set-Content -Path $Script:SettingsFile -Value $lines -Encoding ascii
}

# Android 11+ "Wireless debugging": pair once with the code shown on the device.
function Invoke-Pair([string]$PairAddress, [string]$PairCode) {
    if (-not $PairCode) { throw 'Pairing needs -PairCode (the 6-digit code shown on the device).' }
    Write-Step "Pairing with $PairAddress..."
    $out = (Invoke-Adb @('pair', $PairAddress, $PairCode)) -join "`n"
    if ($out -notmatch 'Successfully paired') { throw "Pairing failed: $out" }
    Write-Ok "Paired with $PairAddress"
}

# Connects to a device over the network and waits until debugging is allowed on it.
function Connect-NetworkDevice([string]$Address) {
    if ($Address -notmatch ':\d+$') { $Address = "${Address}:5555" }
    Write-Step "Connecting to $Address..."
    # The first connection from this PC shows an "Allow debugging?" prompt on the device.
    # Until it is approved, adb reports "failed to authenticate" or the state "unauthorized",
    # so keep trying for up to 2 minutes instead of giving up.
    $shown = $false
    $state = ''
    for ($i = 0; $i -lt 60; $i++) {
        $out = (Invoke-Adb @('connect', $Address)) -join ' '
        if ($out -match 'connected to|already connected') {
            $state = ((Invoke-Adb @('-s', $Address, 'get-state')) -join ' ').Trim()
            if ($state -eq 'device') { return $Address }
        }
        elseif ($out -match 'failed to authenticate|unauthorized') {
            $state = 'unauthorized'
        }
        else {
            throw "Could not connect to $Address. $out`nCheck that the device is on, on the same Wi-Fi as this PC, and that debugging is on in Developer options."
        }
        if (-not $shown) {
            Write-Host "     Waiting for approval: on the screen choose 'Always allow from this computer' and OK." -ForegroundColor Yellow
            $shown = $true
        }
        Start-Sleep -Seconds 2
    }
    throw "Device $Address did not allow debugging (state: $state). Approve the prompt on screen and run again."
}

# Serial numbers of devices that are connected and allow debugging.
function Get-ConnectedDevices {
    $lines = Invoke-Adb @('devices')
    $ready = @()
    foreach ($l in $lines) {
        if ($l -match '^(\S+)\s+device$') { $ready += $Matches[1] }
        elseif ($l -match '^(\S+)\s+unauthorized$') {
            Write-Host "     $($Matches[1]) is waiting for approval: on the phone choose 'Always allow' and run again." -ForegroundColor Yellow
        }
    }
    return $ready
}

function Test-IsTv([string]$Serial) {
    $features = (Invoke-Adb @('-s', $Serial, 'shell', 'pm', 'list', 'features')) -join "`n"
    return ($features -match 'android\.software\.leanback')
}

function Install-Apk([string]$Serial, [string]$Apk) {
    Write-Step "Installing on $Serial..."
    $out = (Invoke-Adb @('-s', $Serial, 'install', '-r', $Apk)) -join "`n"
    if ($out -notmatch 'Success') {
        if ($out -match 'INSTALL_FAILED_UPDATE_INCOMPATIBLE') {
            throw "Install on $Serial failed: a copy signed on another computer is installed. Uninstall the app on the device and run again."
        }
        throw "Install on $Serial failed: $out"
    }
}

function Start-App([string]$Serial, [string]$Component) {
    Invoke-Adb @('-s', $Serial, 'shell', 'am', 'start', '-n', $Component) | Out-Null
}
