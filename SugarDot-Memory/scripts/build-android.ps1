param(
    [ValidateSet('arm64', 'x64')][string]$Architecture = 'arm64',
    [string]$MemoryRoot = 'M:\',
    [string]$Toolchains = 'T:\'
)

$ErrorActionPreference = 'Stop'
$memoryRoot = [IO.Path]::GetFullPath($MemoryRoot)
$tools = [IO.Path]::GetFullPath($Toolchains)
$rust = Join-Path $memoryRoot '.toolchain'
$ndk = Join-Path $tools 'ndk/android-ndk-r28c/toolchains/llvm/prebuilt/windows-x86_64'
$target = if ($Architecture -eq 'arm64') { 'aarch64-linux-android' } else { 'x86_64-linux-android' }
$abi = if ($Architecture -eq 'arm64') { 'arm64-v8a' } else { 'x86_64' }
$unwind = Join-Path $ndk "lib/clang/19/lib/linux/$($target.Split('-')[0])"
$rustName = '1.92.0-x86_64-pc-windows-msvc'
$sysroot = (Join-Path $rust "rustup/toolchains/$rustName").Replace('\', '/')
$cargo = Join-Path $rust 'cargo/bin/cargo.exe'
$llvm = $ndk.Replace('\', '/')
$tmpDir = Join-Path $tools 'tmp'
$out = Join-Path $tools 'out/sugardot-memory'
$targetKey = $target.Replace('-', '_')
$prefix = 'CARGO_TARGET_' + $targetKey.ToUpperInvariant()
$vars = @{
    RUSTUP_HOME = (Join-Path $rust 'rustup'); CARGO_HOME = (Join-Path $rust 'cargo'); CARGO_TARGET_DIR = $out
    TEMP = $tmpDir; TMP = $tmpDir
    "CC_$targetKey" = "$llvm/bin/clang.exe"; "CFLAGS_$targetKey" = "--target=${target}29"; "AR_$targetKey" = "$llvm/bin/llvm-ar.exe"
    "${prefix}_LINKER" = "$llvm/bin/clang.exe"
    "${prefix}_RUSTFLAGS" = "--sysroot=$sysroot -C link-arg=--target=${target}29 -C link-arg=--sysroot=$llvm/sysroot -C link-arg=-L$($unwind.Replace('\', '/')) -C link-arg=-Wl,-z,max-page-size=16384"
}
if (!(Test-Path -LiteralPath $cargo) -or !(Test-Path -LiteralPath (Join-Path $unwind 'libunwind.a'))) {
    throw 'Map the Memory and Android toolchain directories to ASCII drive paths; run setup-rust.ps1 first.'
}
New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null
$saved = @{}
Push-Location -LiteralPath $memoryRoot
try {
    foreach ($k in $vars.Keys) { $saved[$k] = [Environment]::GetEnvironmentVariable($k); [Environment]::SetEnvironmentVariable($k, $vars[$k]) }
    & $cargo "+$rustName" build --locked --release --target $target
    if ($LASTEXITCODE -ne 0) { throw 'SugarDot Memory Android build failed.' }
    $dest = Join-Path $tools "out/memory-native/$abi"
    New-Item -ItemType Directory -Path $dest -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $out "$target/release/sugardot-memory") -Destination (Join-Path $dest 'libsugardot_memory.so') -Force
} finally {
    foreach ($k in $saved.Keys) { [Environment]::SetEnvironmentVariable($k, $saved[$k]) }
    Pop-Location
}
