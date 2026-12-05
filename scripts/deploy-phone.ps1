<#
.SYNOPSIS
  Builds the phone app and installs it on every phone connected to this PC.

.EXAMPLE
  .\deploy-phone.cmd
  Installs on every phone connected by USB cable (TVs are skipped).

.EXAMPLE
  .\deploy-phone.cmd 192.168.1.60:41235 -PairAddress 192.168.1.60:37099 -PairCode 123456
  Over Wi-Fi with "Wireless debugging" (Android 11+): pair once with the code the phone shows,
  then connect to the address and port shown on the same screen.

.EXAMPLE
  .\deploy-phone.cmd -NoBuild
  Installs the last build without building again.
#>
param(
    [Parameter(Position = 0)][string[]]$Address,
    [string]$PairAddress,
    [string]$PairCode,
    [switch]$NoBuild
)

. (Join-Path $PSScriptRoot 'common.ps1')

try {
    if (-not $NoBuild) { Invoke-GradleBuild ':phone:assembleDebug' }
    $apk = Join-Path $Script:Root 'phone\build\outputs\apk\debug\phone-debug.apk'
    Copy-ToDist $apk 'familytv-phone.apk'

    if ($PairAddress) { Invoke-Pair $PairAddress $PairCode }

    $targets = @()
    $Address = @($Address | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    if ($Address.Count -gt 0) {
        foreach ($a in $Address) { $targets += Connect-NetworkDevice $a }
    }
    else {
        $targets = @(Get-ConnectedDevices | Where-Object { -not (Test-IsTv $_) })
    }
    if ($targets.Count -eq 0) {
        throw "No phone found. Connect the phone by USB cable with 'USB debugging' on, or give its wireless debugging address."
    }

    foreach ($serial in $targets) {
        Install-Apk $serial $apk
        Start-App $serial 'com.familytv.phone/.MainActivity'
        Write-Ok "Phone app installed and opened on $serial"
    }
}
catch {
    Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
