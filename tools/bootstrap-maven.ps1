#Requires -Version 5.1
# Maven bootstrap used by mvnw.cmd. Keep quoting and filesystem operations
# in PowerShell rather than in a multi-line CMD -Command expression.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$MavenVersion = '3.9.11'
$ProjectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$WrapperRoot = Join-Path $ProjectRoot '.mvn\wrapper'
$MavenHome = Join-Path $WrapperRoot ("apache-maven-$MavenVersion")
$MavenCommand = Join-Path $MavenHome 'bin\mvn.cmd'
$DistDirectory = Join-Path $WrapperRoot 'dists'
$Archive = Join-Path $DistDirectory ("apache-maven-$MavenVersion-bin.zip")
$Checksum = "$Archive.sha512"
$DefaultUrl = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$MavenVersion/apache-maven-$MavenVersion-bin.zip"
$DistributionUrl = if ([string]::IsNullOrWhiteSpace($env:MAVEN_DISTRIBUTION_URL)) {
    $DefaultUrl
} else {
    $env:MAVEN_DISTRIBUTION_URL
}

function Assert-Java21 {
    if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
        $java = Join-Path ($env:JAVA_HOME.Trim('"')) 'bin\java.exe'
        if (-not (Test-Path -LiteralPath $java -PathType Leaf)) {
            throw "JAVA_HOME does not point to a JDK with java.exe: $env:JAVA_HOME"
        }
    } else {
        $javaCommand = Get-Command java.exe -CommandType Application -ErrorAction SilentlyContinue
        if ($null -eq $javaCommand) {
            throw 'Java was not found. Install JDK 21 and set JAVA_HOME or PATH.'
        }
        $java = $javaCommand.Source
    }

    # Java 21 writes --version to stdout. Avoid redirecting java -version's
    # stderr: Windows PowerShell 5.1 can turn it into NativeCommandError.
    $versionOutput = (& $java --version) -join "`n"
    if ($LASTEXITCODE -ne 0) {
        throw 'Unable to query Java version. JDK 21 or newer is required.'
    }
    $match = [regex]::Match($versionOutput, '(?m)^(?:openjdk|java)\s+(\d+)(?:\.|\s|$)')
    if (-not $match.Success) {
        throw "Unable to determine Java version from: $versionOutput"
    }
    $javaMajor = [int]$match.Groups[1].Value
    if ($javaMajor -lt 21) {
        throw "JDK 21 or newer is required; detected Java $javaMajor."
    }
}

function Install-Maven {
    New-Item -ItemType Directory -Path $DistDirectory -Force | Out-Null
    $tempDirectory = Join-Path $WrapperRoot ('.install-' + [guid]::NewGuid().ToString('N'))
    try {
        # Older Windows PowerShell/.NET installations may default to TLS 1.0.
        [Net.ServicePointManager]::SecurityProtocol = (
            [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
        )
        [Console]::Error.WriteLine("Downloading Apache Maven $MavenVersion from $DistributionUrl")
        Invoke-WebRequest -UseBasicParsing -Uri $DistributionUrl -OutFile $Archive
        Invoke-WebRequest -UseBasicParsing -Uri "$DistributionUrl.sha512" -OutFile $Checksum

        $checksumText = Get-Content -LiteralPath $Checksum -Raw
        $expectedMatch = [regex]::Match($checksumText, '(?i)(?<![a-f0-9])[a-f0-9]{128}(?![a-f0-9])')
        if (-not $expectedMatch.Success) {
            throw "Invalid SHA-512 checksum file: $DistributionUrl.sha512"
        }
        $expectedHash = $expectedMatch.Value
        $actualHash = (Get-FileHash -Algorithm SHA512 -LiteralPath $Archive).Hash
        if (-not $expectedHash.Equals($actualHash, [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Downloaded Maven archive failed SHA-512 verification.'
        }

        New-Item -ItemType Directory -Path $tempDirectory -Force | Out-Null
        Expand-Archive -LiteralPath $Archive -DestinationPath $tempDirectory -Force
        $unpackedHome = Join-Path $tempDirectory ("apache-maven-$MavenVersion")
        if (-not (Test-Path -LiteralPath (Join-Path $unpackedHome 'bin\mvn.cmd') -PathType Leaf)) {
            throw 'Downloaded Maven archive has an unexpected directory structure.'
        }
        if (Test-Path -LiteralPath $MavenHome) {
            Remove-Item -LiteralPath $MavenHome -Recurse -Force
        }
        Move-Item -LiteralPath $unpackedHome -Destination $MavenHome
    } finally {
        if (Test-Path -LiteralPath $tempDirectory) {
            Remove-Item -LiteralPath $tempDirectory -Recurse -Force
        }
    }
}

try {
    Assert-Java21
    if (-not (Test-Path -LiteralPath $MavenCommand -PathType Leaf)) {
        Install-Maven
    }
    if (-not (Test-Path -LiteralPath $MavenCommand -PathType Leaf)) {
        throw "Maven executable not found after bootstrap: $MavenCommand"
    }
} catch {
    [Console]::Error.WriteLine("ERROR: $($_.Exception.Message)")
    exit 1
}
