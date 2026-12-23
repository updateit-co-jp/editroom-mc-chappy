param(
    [Parameter(Mandatory = $false)]
    [string]$EclipsePath
)
$ErrorActionPreference = "Stop"
if ([string]::IsNullOrWhiteSpace($EclipsePath)) {
    $EclipsePath = Read-Host "Enter the Eclipse installation directory or eclipse.exe path"
}
$inputPath = [System.IO.Path]::GetFullPath($EclipsePath.Trim('"'))
if (Test-Path -LiteralPath $inputPath -PathType Leaf) {
    $root = Split-Path -Parent $inputPath
} else {
    $root = $inputPath.TrimEnd('\')
}
if (-not (Test-Path -LiteralPath (Join-Path $root "plugins") -PathType Container)) {
    throw "Eclipse installation not found: $root"
}
$scriptRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$payload = Join-Path $scriptRoot 'payload\mc-chappy'
$hashes = Join-Path $scriptRoot 'checksums'
$dropins = Join-Path $root 'dropins'
$destination = Join-Path $dropins 'mc-chappy'
$transaction = Join-Path $root '.mc-chappy-install'
$stage = Join-Path $transaction 'new'
$backup = Join-Path $transaction 'previous'
foreach ($dir in @($payload, $hashes)) {
    if (-not [IO.Directory]::Exists($dir)) { throw "Incomplete installer: missing $dir" }
}
foreach ($path in @($dropins, $destination)) {
    if (Test-Path -LiteralPath $path) {
        $item = Get-Item -Force -LiteralPath $path
        if (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Unsupported installation destination: $path"
        }
    }
}
[IO.Directory]::CreateDirectory($dropins) | Out-Null
# New-Item without -Force fails for an existing transaction. Never clean up
# another installer's work (or the backup from an interrupted install).
New-Item -Path $transaction -ItemType Directory -ErrorAction Stop | Out-Null
$switched = $false
$keepBackup = $false
try {
    foreach ($sub in @('eclipse\plugins', 'eclipse\features', 'LICENSES')) {
        [IO.Directory]::CreateDirectory((Join-Path $stage $sub)) | Out-Null
    }
    $required = @('LICENSE','NOTICE','THIRD_PARTY_NOTICES.md','THIRD_PARTY_NOTICES_ja.md','LICENSES\Apache-2.0.txt')
    $version = $null
    foreach ($short in @('core','ui','fonts','svn.cli','tools.eclipse','feature','fonts.feature')) {
        $folder = if ($short -eq 'feature' -or $short -eq 'fonts.feature') { 'features' } else { 'plugins' }
        $sub = "eclipse\$folder"
        $prefix = "jp.updateit.editroom.mcchappy.${short}_"
        $files = @(Get-ChildItem -LiteralPath (Join-Path $payload $sub) -File -Filter "${prefix}*.jar")
        if ($files.Count -ne 1) { throw "Expected exactly one ${prefix}*.jar" }
        $name = $files[0].Name
        $v = $name.Substring($prefix.Length, $name.Length - $prefix.Length - 4)
        if ($v -cnotmatch '^[0-9A-Za-z_.-]+$' -or ($version -and $version -cne $v)) { throw "Mixed or invalid payload version: $name" }
        $version = $v
        $required += (Join-Path $sub $name)
    }
    foreach ($rel in $required) {
        $src = Join-Path $payload $rel
        $sumFile = Join-Path $hashes "$rel.sha256"
        $target = Join-Path $stage $rel
        foreach ($part in @($src, $sumFile)) {
            $item = Get-Item -Force -LiteralPath $part
            if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
                throw "Not a regular file: $part"
            }
        }
        $expected = [IO.File]::ReadAllText($sumFile).Trim()
        if ($expected -notmatch '^[0-9a-fA-F]{64}$') { throw "Invalid checksum: $rel" }
        [IO.File]::Copy($src,$target)
        if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -ne $expected) { throw "Checksum mismatch: $rel" }
    }
    if ([IO.Directory]::Exists($destination)) { [IO.Directory]::Move($destination,$backup) }
    [IO.Directory]::Move($stage,$destination)
    $switched = $true
}
finally {
    if (-not $switched -and [IO.Directory]::Exists($backup)) {
        $keepBackup = $true
        try { [IO.Directory]::Move($backup,$destination); $keepBackup = $false }
        catch { throw "Installation stopped. Old installation preserved at ${backup}; restore it before starting Eclipse. $_" }
    }
    if (-not $keepBackup) { Remove-Item -LiteralPath $transaction -Recurse -Force }
}
Write-Host "Installed to $destination. No update site was contacted."
