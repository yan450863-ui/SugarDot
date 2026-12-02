param()

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$toolchain = Join-Path $project '.toolchain'
$env:CARGO_HOME = Join-Path $toolchain 'cargo'
$env:RUSTUP_HOME = Join-Path $toolchain 'rustup'
$cargoBin = Join-Path $env:CARGO_HOME 'bin'
$env:Path = "$cargoBin;$env:Path"

if (Test-Path -LiteralPath (Join-Path $cargoBin 'rustup.exe')) {
    & (Join-Path $cargoBin 'rustup.exe') toolchain install 1.92.0 --profile minimal --component rustfmt --component clippy
    if ($LASTEXITCODE -ne 0) { throw 'Rust toolchain setup failed.' }
    return
}

[void](New-Item -ItemType Directory -Path $toolchain -Force)
$uri = 'https://static.rust-lang.org/rustup/dist/x86_64-pc-windows-msvc/rustup-init.exe'
$installer = Join-Path $toolchain 'rustup-init.exe'
curl.exe --fail --silent --show-error --location --retry 2 --output $installer $uri
if ($LASTEXITCODE -ne 0) { throw 'Unable to download rustup-init.exe.' }
$checksum = curl.exe --fail --silent --show-error --location "$uri.sha256"
if ($LASTEXITCODE -ne 0) { throw 'Unable to download the Rust installer checksum.' }
$expectedHash = ([string]$checksum).Trim().Split(' ')[0]
if ((Get-FileHash -LiteralPath $installer -Algorithm SHA256).Hash -ne $expectedHash) {
    throw 'Rust installer SHA-256 verification failed.'
}

& $installer -y --no-modify-path --default-host x86_64-pc-windows-msvc --default-toolchain 1.92.0 --profile minimal --component rustfmt --component clippy
if ($LASTEXITCODE -ne 0) { throw 'Rust toolchain setup failed.' }
