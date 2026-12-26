<#
.SYNOPSIS
    Updates /version.json and CHANGELOG.md for a new PolyDock release.

.DESCRIPTION
    Sets versionName and codename, increments versionCode, and moves the notes
    under "## [Unreleased]" in CHANGELOG.md into a new release section.
    Works with Windows PowerShell 5.1 and PowerShell 7+.
    Keep this file ASCII-only: Windows PowerShell 5.1 misreads BOM-less UTF-8.

.EXAMPLE
    .\scripts\bump-version.ps1 -Version "0.2.0-beta" -Codename "Harbor"

.EXAMPLE
    .\scripts\bump-version.ps1 -Version "0.3.0" -ProtocolVersion 2 -WhatIf
#>
[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [Parameter(Mandatory = $true)]
    [string]$Version,

    # Keeps the current codename when omitted.
    [string]$Codename,

    # Change only when the wire format changes. Keeps the current value when omitted.
    [ValidateRange(1, 255)]
    [int]$ProtocolVersion,

    # Allows a version or protocol number lower than the current one.
    [switch]$Force
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'

$semVer = '\A(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-((?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*)(?:\.(?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*))*))?\z'

function ConvertTo-SemVer([string]$Text) {
    $m = [regex]::Match($Text, $semVer)
    if (-not $m.Success) {
        throw "'$Text' is not a valid version. Expected MAJOR.MINOR.PATCH[-prerelease], e.g. 0.2.0-beta."
    }
    $core = @()
    foreach ($i in 1..3) {
        $n = [long]0
        # .NET assembly version parts are limited to 65534.
        if (-not [long]::TryParse($m.Groups[$i].Value, [ref]$n) -or $n -gt 65534) {
            throw "Version part '$($m.Groups[$i].Value)' is too large (maximum 65534)."
        }
        $core += $n
    }
    [pscustomobject]@{ Core = $core; Pre = $m.Groups[4].Value }
}

# Semantic Versioning 2.0.0 precedence. Returns -1, 0 or 1.
function Compare-SemVer($Left, $Right) {
    foreach ($i in 0..2) {
        if ($Left.Core[$i] -ne $Right.Core[$i]) {
            return [math]::Sign($Left.Core[$i] - $Right.Core[$i])
        }
    }
    if ($Left.Pre -ceq $Right.Pre) { return 0 }
    if (-not $Left.Pre) { return 1 }
    if (-not $Right.Pre) { return -1 }

    $a = $Left.Pre.Split('.')
    $b = $Right.Pre.Split('.')
    for ($i = 0; $i -lt [math]::Min($a.Length, $b.Length); $i++) {
        if ($a[$i] -ceq $b[$i]) { continue }
        $aIsNumber = $a[$i] -match '\A\d+\z'
        $bIsNumber = $b[$i] -match '\A\d+\z'
        if ($aIsNumber -and $bIsNumber) {
            return [math]::Sign(([decimal]$a[$i]) - ([decimal]$b[$i]))
        }
        if ($aIsNumber) { return -1 }
        if ($bIsNumber) { return 1 }
        return [math]::Sign([string]::CompareOrdinal($a[$i], $b[$i]))
    }
    return [math]::Sign($a.Length - $b.Length)
}

$root = Split-Path -Parent $PSScriptRoot
$versionPath = Join-Path $root 'version.json'
$changelogPath = Join-Path $root 'CHANGELOG.md'
$utf8 = New-Object System.Text.UTF8Encoding($false)

foreach ($path in @($versionPath, $changelogPath)) {
    if (-not (Test-Path -LiteralPath $path)) { throw "Required file not found: $path" }
}

$current = [System.IO.File]::ReadAllText($versionPath, $utf8) | ConvertFrom-Json

if (-not $PSBoundParameters.ContainsKey('Codename')) { $Codename = [string]$current.codename }
if (-not $PSBoundParameters.ContainsKey('ProtocolVersion')) { $ProtocolVersion = [int]$current.protocolVersion }

# The codename is compiled into both apps, so keep it to safe characters.
if ($Codename -cnotmatch '\A[A-Za-z0-9](?:[A-Za-z0-9 -]{0,30}[A-Za-z0-9])?\z') {
    throw "Codename '$Codename' is invalid. Use 1-32 letters, digits, spaces or hyphens."
}

$newVer = ConvertTo-SemVer $Version
$oldVer = ConvertTo-SemVer ([string]$current.versionName)

if (-not $Force) {
    if ((Compare-SemVer $newVer $oldVer) -le 0) {
        throw "Version $Version is not newer than $($current.versionName). Use -Force to override."
    }
    if ($ProtocolVersion -lt [int]$current.protocolVersion) {
        throw "protocolVersion cannot go from $($current.protocolVersion) down to $ProtocolVersion without -Force."
    }
}

# versionCode always increases, even with -Force: Android rejects downgrades.
$versionCode = [long]$current.versionCode + 1
if ($versionCode -gt 2100000000) { throw 'versionCode exceeds the Google Play maximum (2100000000).' }

# Build both new file contents before writing either one.
$json = @(
    '{'
    "  `"versionName`": `"$Version`","
    "  `"versionCode`": $versionCode,"
    "  `"codename`": `"$Codename`","
    "  `"protocolVersion`": $ProtocolVersion"
    '}'
) -join "`n"
$json += "`n"

$changelog = [System.IO.File]::ReadAllText($changelogPath, $utf8)
$eol = if ($changelog.Contains("`r`n")) { "`r`n" } else { "`n" }
$lines = New-Object 'System.Collections.Generic.List[string]'
$lines.AddRange([string[]]($changelog -split "\r?\n"))

$heading = '## [' + $Version + ']'
$unreleased = -1
for ($i = 0; $i -lt $lines.Count; $i++) {
    if ($lines[$i].StartsWith($heading)) { throw "CHANGELOG.md already has a section for $Version." }
    if ($unreleased -lt 0 -and $lines[$i] -match '\A## \[Unreleased\]\s*\z') { $unreleased = $i }
}
if ($unreleased -lt 0) { throw "CHANGELOG.md has no '## [Unreleased]' heading." }

$next = $unreleased + 1
while ($next -lt $lines.Count -and -not $lines[$next].StartsWith('## ')) { $next++ }

$notes = ''
if ($next - $unreleased -gt 1) {
    $notes = ($lines.GetRange($unreleased + 1, $next - $unreleased - 1) -join "`n").Trim()
}
if (-not $notes) { $notes = '- No changes recorded.' }

$date = (Get-Date).ToString('yyyy-MM-dd', [System.Globalization.CultureInfo]::InvariantCulture)
$section = @(
    ''
    "$heading - $date - `"$Codename`""
    ''
    "Version code $versionCode, protocol version $ProtocolVersion."
    ''
) + ($notes -split "`n") + @('')

$output = New-Object 'System.Collections.Generic.List[string]'
$output.AddRange([string[]]$lines.GetRange(0, $unreleased + 1))
$output.AddRange([string[]]$section)
if ($next -lt $lines.Count) {
    $output.AddRange([string[]]$lines.GetRange($next, $lines.Count - $next))
}
$newChangelog = ($output -join $eol).TrimEnd() + $eol

$summary = "$($current.versionName) (code $($current.versionCode)) -> $Version (code $versionCode, `"$Codename`", protocol $ProtocolVersion)"

if ($PSCmdlet.ShouldProcess("version.json and CHANGELOG.md", "Bump $summary")) {
    [System.IO.File]::WriteAllText($versionPath, $json, $utf8)
    [System.IO.File]::WriteAllText($changelogPath, $newChangelog, $utf8)
    Write-Host "PolyDock $summary"
}
