$project = Split-Path -Parent $PSScriptRoot
$toolchain = Join-Path $project '.toolchain'
$cargoHome = Join-Path $toolchain 'cargo'
$cargo = Join-Path $cargoHome 'bin\cargo.exe'
if (-not (Test-Path -LiteralPath $cargo)) {
    throw 'Run scripts\setup-rust.ps1 before building.'
}
$buildTemp = Join-Path $toolchain 'temp'
[void](New-Item -ItemType Directory -Path $buildTemp -Force)
$environment = @{
    CARGO_HOME = $env:CARGO_HOME
    RUSTUP_HOME = $env:RUSTUP_HOME
    TEMP = $env:TEMP
    TMP = $env:TMP
}
$env:CARGO_HOME = $cargoHome
$env:RUSTUP_HOME = Join-Path $toolchain 'rustup'
$env:TEMP = $buildTemp
$env:TMP = $buildTemp
Push-Location -LiteralPath $project
try {
    & $cargo @args
    $result = $LASTEXITCODE
} finally {
    Pop-Location
    foreach ($entry in $environment.GetEnumerator()) {
        [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, 'Process')
    }
}
exit $result
