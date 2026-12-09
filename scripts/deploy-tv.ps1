<#
.SYNOPSIS
  Builds the TV app and installs it on one or more TVs over the network (ADB).

.EXAMPLE
  .\deploy-tv.cmd 192.168.1.50
  Installs on the TV at that address (port 5555 is assumed) and remembers the address.

.EXAMPLE
  .\deploy-tv.cmd 192.168.1.50,192.168.1.51
  Installs on two TVs.

.EXAMPLE
  .\deploy-tv.cmd
  Reuses the addresses from last time.

.EXAMPLE
  .\deploy-tv.cmd 192.168.1.50:41235 -PairAddress 192.168.1.50:37099 -PairCode 123456
  For a TV with "Wireless debugging" (Android 11+): pair once with the code it shows,
  then connect to the address and port shown on the same screen.
#>
param(
    [Parameter(Position = 0)][string[]]$Address,
    [string]$PairAddress,
    [string]$PairCode,
    [switch]$NoBuild,
    [switch]$Open
)

. (Join-Path $PSScriptRoot 'common.ps1')

try {
    if (-not $Address) {
        $saved = (Read-Settings)['tv.addresses']
        if ($saved) { $Address = @($saved) }
    }
    $Address = @($Address | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    if ($Address.Count -eq 0) {
        throw "No TV address given. Usage: .\deploy-tv.cmd 192.168.1.50  (the TV's IP, from its network settings)"
    }

    if (-not $NoBuild) { Invoke-GradleBuild ':tv:assembleDebug' }
    $apk = Join-Path $Script:Root 'tv\build\outputs\apk\debug\tv-debug.apk'
    Copy-ToDist $apk 'familytv-tv.apk'

    if ($PairAddress) { Invoke-Pair $PairAddress $PairCode }

    foreach ($a in $Address) {
        $serial = Connect-NetworkDevice $a
        Install-Apk $serial $apk
        # Not opened by default: opening it takes over the screen and interrupts whatever is playing.
        if ($Open) {
            Start-App $serial 'com.familytv.tv/.MainActivity'
            Write-Ok "TV app installed and opened on $serial"
        } else {
            Write-Ok "TV app installed on $serial (not opened; add -Open to open it)"
        }
    }
    Save-Setting 'tv.addresses' ($Address -join ',')
}
catch {
    Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
