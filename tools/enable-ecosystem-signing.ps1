param(
    [switch]$Initialize,
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$StagingDirectory = [IO.Path]::GetTempPath()
)

$ErrorActionPreference = 'Stop'
$privateRoot = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'JianEcosystem/signing'
$keystore = Join-Path $privateRoot 'jian-ecosystem.jks'
$protectedPassword = Join-Path $privateRoot 'password.dpapi'
$keyAlias = 'jian-ecosystem'

if ($Initialize) {
    if (!$JavaHome) { throw 'Pass -JavaHome to initialize ecosystem signing.' }
    $keytool = Join-Path $JavaHome 'bin/keytool.exe'
    if (!(Test-Path -LiteralPath $keytool -PathType Leaf)) { throw 'The selected JDK does not contain keytool.' }
    New-Item -ItemType Directory -Path $privateRoot -Force | Out-Null
    $lock = [IO.File]::Open((Join-Path $privateRoot 'initialize.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
    try {
        if (Test-Path -LiteralPath $keystore -PathType Leaf) {
            if (!(Test-Path -LiteralPath $protectedPassword -PathType Leaf)) { throw 'The existing keystore has no local credential.' }
        } else {
            if (!(Test-Path -LiteralPath $protectedPassword -PathType Leaf)) {
                $password = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
                $encrypted = ConvertFrom-SecureString (ConvertTo-SecureString $password -AsPlainText -Force)
                [IO.File]::WriteAllText($protectedPassword, $encrypted)
            }
            $password = [Net.NetworkCredential]::new('', (Get-Content -Raw -LiteralPath $protectedPassword | ConvertTo-SecureString)).Password
            $staged = Join-Path $StagingDirectory ('jian-ecosystem-' + [Guid]::NewGuid().ToString('N') + '.jks')
            $previousPassword = $env:JIAN_ECOSYSTEM_STORE_PASSWORD
            try {
                $env:JIAN_ECOSYSTEM_STORE_PASSWORD = $password
                & $keytool -genkeypair -keystore $staged -storetype JKS -alias $keyAlias `
                    -keyalg RSA -keysize 4096 -sigalg SHA256withRSA -validity 10958 `
                    -dname 'CN=Jian Ecosystem Android, O=Jian Ecosystem' `
                    '-storepass:env' JIAN_ECOSYSTEM_STORE_PASSWORD '-keypass:env' JIAN_ECOSYSTEM_STORE_PASSWORD
                if ($LASTEXITCODE -ne 0) { throw 'Ecosystem keystore initialization failed.' }
                [IO.File]::Move($staged, $keystore)
            } finally {
                $env:JIAN_ECOSYSTEM_STORE_PASSWORD = $previousPassword
                [IO.File]::Delete($staged)
            }
        }
    } finally {
        $lock.Dispose()
    }
}

if (!(Test-Path -LiteralPath $keystore -PathType Leaf) -or !(Test-Path -LiteralPath $protectedPassword -PathType Leaf)) {
    throw 'Ecosystem signing has not been initialized for this Windows account.'
}
$password = [Net.NetworkCredential]::new('', (Get-Content -Raw -LiteralPath $protectedPassword | ConvertTo-SecureString)).Password
$env:JIAN_ECOSYSTEM_KEYSTORE = $keystore
$env:JIAN_ECOSYSTEM_STORE_PASSWORD = $password
$env:JIAN_ECOSYSTEM_KEY_ALIAS = $keyAlias
$env:JIAN_ECOSYSTEM_KEY_PASSWORD = $password
