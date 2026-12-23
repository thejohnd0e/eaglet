<#
.SYNOPSIS
Builds a signed Eaglet release APK on a trusted local machine and verifies it.

.DESCRIPTION
The keystore password is read from a local text file (a line "Password : <value>", used for
both the store and the key) into process environment variables only, never printed, and
cleared afterwards. The build fails unless the signer's SHA-256 equals -ExpectedSha256 and
the package is com.thejohnd0e.eaglet.
#>
param(
    [Parameter(Mandatory)] [string] $KeystoreFile,
    [Parameter(Mandatory)] [string] $KeyAlias,
    [Parameter(Mandatory)] [string] $PasswordFile,
    [Parameter(Mandatory)] [string] $ExpectedSha256,
    [string] $BuildTools = "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.0.0"
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$appId = 'com.thejohnd0e.eaglet'
$names = 'EAGLET_KEYSTORE_FILE', 'EAGLET_KEYSTORE_PASSWORD', 'EAGLET_KEY_ALIAS', 'EAGLET_KEY_PASSWORD'
try {
    $match = [regex]::Match([IO.File]::ReadAllText($PasswordFile), '(?im)^Password\s*:\s*(\S+)')
    if (!$match.Success) { throw "No 'Password :' line in the password file" }
    $env:EAGLET_KEYSTORE_FILE = (Resolve-Path $KeystoreFile).Path
    $env:EAGLET_KEY_ALIAS = $KeyAlias
    $env:EAGLET_KEYSTORE_PASSWORD = $match.Groups[1].Value
    $env:EAGLET_KEY_PASSWORD = $match.Groups[1].Value
    $match = $null

    & "$root\gradlew.bat" -p $root --no-configuration-cache :app:assembleRelease
    if ($LASTEXITCODE -ne 0) { throw "assembleRelease failed" }
} finally {
    foreach ($n in $names) { Remove-Item "env:$n" -ErrorAction SilentlyContinue }
}

$apk = Join-Path $root 'app\build\outputs\apk\release\app-release.apk'
$certs = & "$BuildTools\apksigner.bat" verify --print-certs $apk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }
$sha = ($certs | Select-String 'certificate SHA-256 digest:\s*([0-9a-f]+)').Matches | ForEach-Object { $_.Groups[1].Value.ToUpper() }
if (@($sha).Count -ne 1 -or $sha -ne $ExpectedSha256.ToUpper()) { throw "Unexpected signer: $sha" }

$apkanalyzer = "$env:LOCALAPPDATA\Android\Sdk\cmdline-tools\latest\bin\apkanalyzer.bat"
$id = (& $apkanalyzer manifest application-id $apk).Trim()
$code = (& $apkanalyzer manifest version-code $apk).Trim()
$name = (& $apkanalyzer manifest version-name $apk).Trim()
if ($id -ne $appId) { throw "Unexpected application ID: $id" }
"APK: $apk"
"Package: $id  versionCode: $code  versionName: $name"
"Signer SHA-256: $sha"
