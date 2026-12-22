[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param(
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Serial,
    [switch]$RemoveModule
)

$ErrorActionPreference = 'Stop'
$package = 'local.statusbar.lite'
$installed = @(adb -s $Serial shell pm list packages $package)
if ($LASTEXITCODE -ne 0) { throw "Failed to query device $Serial" }

if (-not ($installed -contains "package:$package")) {
    Write-Output "$package is not installed; no device changes."
    return
}

if (-not $RemoveModule) {
    Write-Output "Read-only check: $package is installed."
    Write-Output 'Keep the app: reset its settings or disable it in LSPosed, then restart SystemUI.'
    Write-Output 'Remove the app: rerun with -RemoveModule, confirm, then restart SystemUI.'
    return
}

if ($PSCmdlet.ShouldProcess("$Serial / $package", 'Uninstall StatusBar Lite')) {
    adb -s $Serial uninstall $package
    if ($LASTEXITCODE -ne 0) { throw "Failed to uninstall $package" }
    $after = @(adb -s $Serial shell pm list packages $package)
    if ($LASTEXITCODE -ne 0 -or ($after -contains "package:$package")) { throw 'Uninstall verification failed.' }
    Write-Output 'Verified the app was removed. Restart SystemUI or reboot the phone manually.'
}
