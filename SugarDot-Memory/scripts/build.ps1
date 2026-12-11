param([string]$Name = 'SugarDot-Memory-0.1.0-windows-x64', [switch]$SkipBuild)

$ErrorActionPreference = 'Stop'
if ($Name -notmatch '^[A-Za-z0-9_.-]+$' -or $Name -in @('.', '..')) { throw 'Invalid release name.' }
$project = Split-Path -Parent $PSScriptRoot
$release = Join-Path $project 'release'
$target = Join-Path $release $Name
$zip = "$target.zip"
if ((Test-Path -LiteralPath $target) -or (Test-Path -LiteralPath $zip)) { throw 'The release name already exists.' }
$triple = 'x86_64-pc-windows-msvc'
if (-not $SkipBuild) {
    & (Join-Path $PSScriptRoot 'cargo.ps1') build --release --locked --target $triple --bin sugardot-memory
    if ($LASTEXITCODE -ne 0) { throw 'Windows release build failed.' }
}
$rawMetadata = & (Join-Path $PSScriptRoot 'cargo.ps1') metadata --format-version 1 --locked --offline --filter-platform $triple
if ($LASTEXITCODE -ne 0) { throw 'Could not enumerate build dependencies.' }
$metadata = $rawMetadata | ConvertFrom-Json
$binaries = Join-Path $project "target\$triple\release"
[void](New-Item -ItemType Directory -Path $target)
foreach ($file in @('LICENSE','NOTICE','README.md','启动.cmd','example.config.json')) {
    Copy-Item -LiteralPath (Join-Path $project $file) -Destination $target
}
foreach ($folder in @('rules','docs')) {
    Copy-Item -LiteralPath (Join-Path $project $folder) -Destination $target -Recurse
}
Copy-Item -LiteralPath (Join-Path $binaries 'sugardot-memory.exe') -Destination $target

$licenseRoot = Join-Path $target 'third-party'
[void](New-Item -ItemType Directory -Path $licenseRoot)
$list = [Collections.Generic.List[string]]::new()
foreach ($package in ($metadata.packages | Where-Object { $_.source } | Sort-Object name, version)) {
    $list.Add("$($package.name) $($package.version) | $($package.license) | $($package.repository)")
    $directory = Split-Path -Parent $package.manifest_path
    $licenseFiles = @(Get-ChildItem -LiteralPath $directory -File | Where-Object {
        $_.Name -match '^(LICEN[CS]E|COPYING|COPYRIGHT|NOTICE)([._-].+)?$'
    })
    if ($package.license_file) {
        $explicit = Get-Item -LiteralPath (Join-Path $directory $package.license_file)
        if ($explicit.FullName -notin $licenseFiles.FullName) { $licenseFiles += $explicit }
    }
    if ($licenseFiles.Count -gt 0) {
        $destination = Join-Path $licenseRoot "$($package.name)-$($package.version)"
        [void](New-Item -ItemType Directory -Path $destination)
        foreach ($file in $licenseFiles) { Copy-Item -LiteralPath $file.FullName -Destination $destination }
    }
}
$list | Set-Content -LiteralPath (Join-Path $licenseRoot 'dependencies.txt') -Encoding utf8
$bytes = (Get-ChildItem -LiteralPath $target -File -Recurse | Measure-Object Length -Sum).Sum
if ($bytes -gt 100000000) { throw "Release exceeds 100,000,000 bytes ($bytes)." }
Compress-Archive -LiteralPath $target -DestinationPath $zip
$hash = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  $Name.zip" | Set-Content -LiteralPath "$zip.sha256" -Encoding ascii
[pscustomobject]@{ Directory = $target; Archive = $zip; UnpackedBytes = [int64]$bytes; SHA256 = $hash }
