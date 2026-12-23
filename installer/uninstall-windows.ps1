param(
    [Parameter(Mandatory = $false)]
    [string]$EclipsePath
)
$ErrorActionPreference = "Stop"
if ([string]::IsNullOrWhiteSpace($EclipsePath)) {
    $EclipsePath = Read-Host "Enter the Eclipse installation directory or eclipse.exe path"
}
$inputPath = [System.IO.Path]::GetFullPath($EclipsePath.Trim('"'))
if (Test-Path $inputPath -PathType Leaf) { $root = Split-Path -Parent $inputPath } else { $root = $inputPath.TrimEnd('\') }
$destination = Join-Path $root "dropins\mc-chappy"
if (Test-Path $destination) { Remove-Item -Recurse -Force $destination }
Write-Host "Removed $destination"
