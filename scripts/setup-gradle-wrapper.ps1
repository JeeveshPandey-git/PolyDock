<#
.SYNOPSIS
    Creates android-client\gradlew, gradlew.bat and gradle-wrapper.jar.

.DESCRIPTION
    Downloads the Gradle version named in gradle-wrapper.properties from
    services.gradle.org, checks its SHA-256, and runs the "wrapper" task in an
    empty temporary project. Run once after cloning if the files are missing,
    and again after changing the pinned version.
    Needs JDK 17 or newer (JAVA_HOME or java on PATH).
    Works with Windows PowerShell 5.1 and PowerShell 7+. Keep this file ASCII-only.

.EXAMPLE
    .\scripts\setup-gradle-wrapper.ps1
#>
[CmdletBinding()]
param()

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # Invoke-WebRequest is very slow with the progress bar.
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12

$android = Join-Path (Split-Path -Parent $PSScriptRoot) 'android-client'
$properties = Join-Path $android 'gradle\wrapper\gradle-wrapper.properties'
if (-not (Test-Path -LiteralPath $properties)) { throw "Not found: $properties" }

$match = [regex]::Match((Get-Content -LiteralPath $properties -Raw), 'gradle-(\d+(?:\.\d+)+)-bin\.zip')
if (-not $match.Success) { throw "No Gradle version found in $properties" }
$version = $match.Groups[1].Value
$url = "https://services.gradle.org/distributions/gradle-$version-bin.zip"

if (-not $env:JAVA_HOME -and -not (Get-Command java -ErrorAction SilentlyContinue)) {
    throw 'Java not found. Set JAVA_HOME to a JDK 17 or newer.'
}

$work = Join-Path ([System.IO.Path]::GetTempPath()) ('polydock-gradle-' + [guid]::NewGuid().ToString('N'))
$seed = Join-Path $work 'seed'
New-Item -ItemType Directory -Path $seed -Force | Out-Null
try {
    Write-Host "Downloading Gradle $version ..."
    $zip = Join-Path $work 'gradle.zip'
    Invoke-WebRequest -Uri $url -OutFile $zip -UseBasicParsing
    Invoke-WebRequest -Uri "$url.sha256" -OutFile "$zip.sha256" -UseBasicParsing

    $expected = (Get-Content -LiteralPath "$zip.sha256" -Raw).Trim()
    $actual = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash
    if ($actual -ne $expected) { throw "Checksum mismatch for Gradle $version. Expected $expected, got $actual." }

    Expand-Archive -LiteralPath $zip -DestinationPath $work
    $gradle = Join-Path $work "gradle-$version\bin\gradle.bat"

    # An empty project, so this does not need the Android SDK or any plugin.
    Set-Content -LiteralPath (Join-Path $seed 'settings.gradle.kts') -Value 'rootProject.name = "seed"' -Encoding Ascii
    & $gradle --project-dir $seed --no-daemon wrapper --gradle-version $version --distribution-type bin --gradle-distribution-sha256-sum $expected
    if ($LASTEXITCODE -ne 0) { throw "gradle wrapper failed with exit code $LASTEXITCODE." }

    foreach ($file in @('gradlew', 'gradlew.bat', 'gradle\wrapper\gradle-wrapper.jar', 'gradle\wrapper\gradle-wrapper.properties')) {
        Copy-Item -LiteralPath (Join-Path $seed $file) -Destination (Join-Path $android $file) -Force
    }
    Write-Host "Gradle $version wrapper created in $android"
}
finally {
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
}
