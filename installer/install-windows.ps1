param(
    [Parameter(Mandatory = $false)]
    [string]$EclipsePath
)
$ErrorActionPreference = "Stop"
if ([string]::IsNullOrWhiteSpace($EclipsePath)) {
    $EclipsePath = Read-Host "Enter the Eclipse installation directory or eclipse.exe path"
}
$inputPath = [System.IO.Path]::GetFullPath($EclipsePath.Trim('"'))
if (Test-Path $inputPath -PathType Leaf) {
    $root = Split-Path -Parent $inputPath
} else {
    $root = $inputPath.TrimEnd('\')
}
if (-not (Test-Path (Join-Path $root "plugins") -PathType Container)) {
    throw "Eclipse installation not found: $root"
}
$scriptRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$payload = Join-Path $scriptRoot "payload\mc-chappy"
if (-not (Test-Path (Join-Path $payload "eclipse\plugins") -PathType Container)) {
    throw "Installer payload is incomplete"
}
$dropins = Join-Path $root "dropins"
$destination = Join-Path $dropins "mc-chappy"
if (Test-Path $destination) { Remove-Item -Recurse -Force $destination }
New-Item -ItemType Directory -Force $dropins | Out-Null
Copy-Item -Recurse -Force $payload $destination
Write-Host "Installed to $destination. No update site was contacted."
