param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Toolchains = (Join-Path $PSScriptRoot '../../toolchains')
)

$ErrorActionPreference = 'Stop'
$keystore = [IO.Path]::GetFullPath((Join-Path $Toolchains 'android-user/debug.keystore'))
$keyAlias = 'androiddebugkey'
$password = 'android'
$expected = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'signing-certificate.sha256')).Trim().ToLowerInvariant()
if ($expected -notmatch '^[a-f0-9]{64}$') { throw 'Invalid fixed signing certificate fingerprint.' }
if (!(Test-Path -LiteralPath $keystore -PathType Leaf)) {
    throw 'Restore the existing SugarDot 2.7 signing material before building.'
}
$keytool = Join-Path $JavaHome 'bin/keytool.exe'
if (!(Test-Path -LiteralPath $keytool -PathType Leaf)) { throw 'Pass -JavaHome pointing to a JDK installation.' }
$previousPassword = $env:JIAN_ECOSYSTEM_STORE_PASSWORD
try {
    $env:JIAN_ECOSYSTEM_STORE_PASSWORD = $password
    $pem = & $keytool -exportcert -rfc -keystore $keystore -alias $keyAlias '-storepass:env' JIAN_ECOSYSTEM_STORE_PASSWORD
    if ($LASTEXITCODE -ne 0) { throw 'Could not read the existing SugarDot 2.7 signing certificate.' }
    $encoded = ($pem -join '') -replace '-----BEGIN CERTIFICATE-----|-----END CERTIFICATE-----|\s', ''
    $sha256 = [Security.Cryptography.SHA256]::Create()
    try {
        $actual = [BitConverter]::ToString($sha256.ComputeHash([Convert]::FromBase64String($encoded))).Replace('-', '').ToLowerInvariant()
    } finally { $sha256.Dispose() }
    if ($actual -ne $expected) { throw 'Signing certificate differs from the SugarDot 2.7 baseline.' }
} finally {
    $env:JIAN_ECOSYSTEM_STORE_PASSWORD = $previousPassword
}
$env:JIAN_ECOSYSTEM_KEYSTORE = $keystore
$env:JIAN_ECOSYSTEM_STORE_PASSWORD = $password
$env:JIAN_ECOSYSTEM_KEY_ALIAS = $keyAlias
$env:JIAN_ECOSYSTEM_KEY_PASSWORD = $password
