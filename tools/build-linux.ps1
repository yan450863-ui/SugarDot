param(
    [ValidateSet('arm64', 'x64')][string]$Architecture = 'arm64',
    [ValidateSet('Release', 'Debug')][string]$BuildType = 'Release',
    [string]$Toolchains = (Join-Path $PSScriptRoot '../../toolchains'),
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$NdkHome,
    [string]$NpmCli,
    [string]$GoExe,
    [string]$OutputDirectory,
    [string]$BetaRelayUrl,
    [string]$BetaModel,
    [string]$BetaModelName,
    [switch]$SkipEngine,
    [switch]$SkipRuntime,
    [switch]$PrepareEngineOnly,
    [switch]$IsolatedTest,
    [switch]$Publish,
    [switch]$Integration,
    [switch]$UnshrunkCandidate,
    [switch]$IncludeDependencies
)

$ErrorActionPreference = 'Stop'
# Windows PowerShell 5.1 doesn't load the zip assembly on its own.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$env:PYTHONUTF8 = '1'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$toolRoot = [IO.Path]::GetFullPath($Toolchains)
$bash = Join-Path $toolRoot 'git-for-windows/bin/bash.exe'
$python = Join-Path $toolRoot 'python/python.exe'
$node = (Get-Command node -ErrorAction Stop).Source
$abi = if ($Architecture -eq 'arm64') { 'arm64-v8a' } else { 'x86_64' }
$variant = $BuildType.ToLowerInvariant()
# Keep the published profile unchanged while exercising R8 on release candidates.
$shrink = $BuildType -eq 'Release' -and !$Publish -and !$UnshrunkCandidate
if ($Architecture -ne 'arm64') { throw 'SugarDot 4.0 requires the Android ARM64 Node runtime.' }
if ($Publish -and ($IsolatedTest -or $PrepareEngineOnly)) { throw 'Test builds cannot be published.' }
if ($Publish -or $Integration) {
    & "$PSScriptRoot/check-integration.ps1" -Target HEAD -Publish
} elseif (!$PrepareEngineOnly) {
    try { & "$PSScriptRoot/check-integration.ps1" -Target HEAD }
    catch { Write-Warning $_.Exception.Message }
    Write-Warning 'Local task build only. Use -Integration for a verified combined candidate.'
}
$engineOut = Join-Path $toolRoot "out/engine-native-$Architecture"
$nativeOut = Join-Path $toolRoot 'out/jniLibs'
$runtimeOut = Join-Path $toolRoot 'out/runtime-packages'
$pythonOut = Join-Path $toolRoot 'out/python-v2'
$dependencyOut = Join-Path $toolRoot 'out/dependencies'
$wrappers = Join-Path $toolRoot 'wrappers'
$releasePath = Join-Path $PSScriptRoot 'release.properties'
$releaseContent = [IO.File]::ReadAllText($releasePath)
$release = ConvertFrom-StringData $releaseContent
if ($IsolatedTest) { $release.applicationId += '.enginecheck' }
foreach ($field in @('applicationId', 'versionName', 'versionCode', 'releaseName', 'dependencyVersion')) {
    if (!$release[$field]) { throw "Missing $field in tools/release.properties." }
}
if ($release.releaseName -notmatch '^[A-Za-z0-9][A-Za-z0-9._-]*$' -or
    $release.versionName -notmatch '^[A-Za-z0-9][A-Za-z0-9._-]*$' -or
    $release.applicationId -notmatch '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$' -or
    $release.versionCode -notmatch '^[1-9][0-9]*$' -or $release.dependencyVersion -notmatch '^v[1-9][0-9]*$') {
    throw 'Invalid release configuration.'
}
if (!$JavaHome -or !(Test-Path -LiteralPath (Join-Path $JavaHome 'bin/java.exe'))) {
    throw 'Pass -JavaHome pointing to a JDK 21 installation.'
}
& (Join-Path $PSScriptRoot 'enable-release-signing.ps1') -JavaHome $JavaHome -Toolchains $toolRoot
$signingCertificate = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'signing-certificate.sha256')).Trim().ToLowerInvariant()
if (!$SkipEngine -and (!$NpmCli -or !(Test-Path -LiteralPath $NpmCli))) {
    throw 'Pass -NpmCli pointing to npm/bin/npm-cli.js.'
}
if (!$GoExe) { $GoExe = (Get-Command go -ErrorAction SilentlyContinue).Source }
if (!$GoExe -or !(Test-Path -LiteralPath $GoExe -PathType Leaf)) { throw 'Install Go 1.26.8 or pass -GoExe.' }
$GoExe = (Resolve-Path -LiteralPath $GoExe).ProviderPath
$MagpieAssets = Join-Path $toolRoot "out/magpie-native-assets-$Architecture"
$magpieLicenses = @{
    'qoder-LICENSE.txt' = 'internal/qoder/LICENSE'
    'yaml-LICENSE.txt' = 'third_party/yaml.v3/LICENSE'
    'yaml-NOTICE.txt' = 'third_party/yaml.v3/NOTICE'
    'jsonschema-LICENSE.txt' = 'third_party/jsonschema/LICENSE'
}

function Build-Magpie {
    $module = Join-Path $repo 'third_party/magpie'
    $magpieDir = Join-Path $MagpieAssets 'magpie'
    $magpieCore = Join-Path $nativeAbiOut 'libmagpie.so'
    New-Item -ItemType Directory -Path $magpieDir -Force | Out-Null
    # CMake records absolute source paths, even when two worktrees share a version.
    $privacyBuild = Join-Path $repo ".gradle/standalone-privacy/$abi"
    & (Join-Path $PSScriptRoot 'build-privacy-filter.ps1') -ToolRoot $toolRoot -NdkHome $NdkHome -Output $nativeAbiOut -Notices $magpieDir -BuildDirectory $privacyBuild
    $goEnvironment = @{
        GOTOOLCHAIN = 'local'; GOWORK = 'off'; CGO_ENABLED = '1'; GOOS = 'android'; GOARM64 = 'v8.0'
        CC = Join-Path (Split-Path $clang) 'aarch64-linux-android29-clang.cmd'
        CXX = Join-Path (Split-Path $clang) 'aarch64-linux-android29-clang++.cmd'
        GOARCH = $(if ($Architecture -eq 'arm64') { 'arm64' } else { 'amd64' })
    }
    $previousEnvironment = @{}
    Push-Location -LiteralPath $module
    try {
        foreach ($key in $goEnvironment.Keys) {
            $previousEnvironment[$key] = [Environment]::GetEnvironmentVariable($key)
            [Environment]::SetEnvironmentVariable($key, $goEnvironment[$key])
        }
        # Go issue 83279, CL 866343. Android translation can supply an unversioned vDSO.
        # Use a compile-time overlay only for the affected runtime, leaving GOROOT intact.
        $goRoot = & $GoExe env GOROOT
        if ($LASTEXITCODE -ne 0) { throw 'Could not locate the Go runtime.' }
        $vdso = Join-Path $goRoot 'src/runtime/vdso_linux.go'
        $source = [IO.File]::ReadAllText($vdso)
        $guard = [regex]'(func vdsoFindVersion\(info \*vdsoInfo, ver \*vdsoVersionKey\) int32 \{\s+if !info\.valid) \{'
        $overlayArgs = @()
        if ($guard.IsMatch($source)) {
            $overlayDir = Join-Path $toolRoot 'out/magpie-go-overlay'
            New-Item -ItemType Directory -Force -Path $overlayDir | Out-Null
            $copy = Join-Path $overlayDir 'vdso_linux.go'
            $config = Join-Path $overlayDir 'overlay.json'
            $utf8 = [Text.UTF8Encoding]::new($false)
            [IO.File]::WriteAllText($copy, $guard.Replace($source, '${1} || info.verdef == nil {', 1), $utf8)
            $mapping = @{ Replace = @{ $vdso = $copy } } | ConvertTo-Json -Depth 3
            [IO.File]::WriteAllText($config, $mapping, $utf8)
            $overlayArgs = @("-overlay=$config")
            Write-Host 'Magpie: applying Go vDSO guard (CL 866343)'
        }
        & $GoExe build @overlayArgs -buildmode=pie -mod=readonly '-buildvcs=false' -trimpath -tags 'nogui grpcnotrace' '-ldflags=-s -w -extldflags=-Wl,-z,max-page-size=16384' -o $magpieCore ./cmd/tangdian-magpie | Out-Host
        if ($LASTEXITCODE -ne 0) { throw 'Embedded Magpie build failed.' }
    } finally {
        foreach ($key in $previousEnvironment.Keys) { [Environment]::SetEnvironmentVariable($key, $previousEnvironment[$key]) }
        Pop-Location
    }
    foreach ($notice in @('LICENSE', 'THIRD_PARTY_NOTICES')) {
        Copy-Item -LiteralPath (Join-Path $module $notice) -Destination (Join-Path $magpieDir $notice) -Force
    }
    $licenseDir = Join-Path $magpieDir 'licenses'
    New-Item -ItemType Directory -Path $licenseDir -Force | Out-Null
    foreach ($file in $magpieLicenses.Keys) {
        Copy-Item -LiteralPath (Join-Path $module $magpieLicenses[$file]) -Destination (Join-Path $licenseDir $file) -Force
    }
    $magpieHash = (Get-FileHash -LiteralPath $magpieCore -Algorithm SHA256).Hash
    $elf = [byte[]]::new(20)
    $stream = [IO.File]::OpenRead($magpieCore)
    try {
        # Windows PowerShell 5.1 has no FileStream.ReadExactly; read the
        # header in a loop so the check runs on both editions.
        $read = 0
        while ($read -lt $elf.Length) {
            $count = $stream.Read($elf, $read, $elf.Length - $read)
            if ($count -le 0) { throw 'Embedded Magpie binary is truncated.' }
            $read += $count
        }
    } finally { $stream.Dispose() }
    $machine = if ($Architecture -eq 'arm64') { 183 } else { 62 }
    if ($elf[0] -ne 127 -or $elf[1] -ne 69 -or $elf[2] -ne 76 -or $elf[3] -ne 70 -or
        $elf[4] -ne 2 -or $elf[5] -ne 1 -or $elf[18] -ne $machine -or $elf[19] -ne 0) {
        throw "Magpie core is not a 64-bit $Architecture ELF."
    }
    [IO.File]::WriteAllText((Join-Path $magpieDir 'sha256.txt'), $magpieHash.ToLowerInvariant() + "`n")
    return $magpieHash
}
$physicalRepo = & $python -c 'import pathlib,sys; print(pathlib.Path(sys.argv[1]).resolve())' $repo
if ($LASTEXITCODE -ne 0) { throw 'Could not resolve the source directory.' }
$projectRoot = Split-Path $physicalRepo -Parent
if ((Split-Path $projectRoot -Leaf) -eq 'work') { $projectRoot = Split-Path $projectRoot -Parent }
$publishRoot = Join-Path $projectRoot '发布'
if (!$OutputDirectory) {
    $OutputDirectory = if ($Publish) { $publishRoot } else {
        Join-Path $projectRoot "候选版本/builds/$($release.releaseName)/$abi/$variant/$(Get-Date -Format 'yyyyMMdd-HHmmss-fff')"
    }
}
$delivery = [IO.Path]::GetFullPath($OutputDirectory)
$physicalDelivery = & $python -c 'import pathlib,sys; print(pathlib.Path(sys.argv[1]).resolve())' $delivery
if ($LASTEXITCODE -ne 0) { throw 'Could not resolve the output directory.' }
$isReleaseDirectory = $physicalDelivery.Equals($publishRoot, [StringComparison]::OrdinalIgnoreCase) -or
    $physicalDelivery.StartsWith($publishRoot + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)
if ($isReleaseDirectory -and !$Publish) {
    throw 'The release directory requires -Publish. Use a task directory for local test builds.'
}
if (!$NdkHome) { $NdkHome = Join-Path $toolRoot 'ndk/android-ndk-r28c' }
$clang = Join-Path $NdkHome 'toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe'
$lockDirectory = Join-Path $repo '.gradle'
New-Item -ItemType Directory -Path $lockDirectory -Force | Out-Null
$lockPath = Join-Path $lockDirectory 'linux-build.lock'
try {
    $buildLock = [IO.File]::Open($lockPath, [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
} catch [IO.IOException] {
    throw 'Another Linux build is using this source tree. Wait for it to finish before retrying.'
}

function Read-SourceState {
    $result = & $python (Join-Path $PSScriptRoot 'build-source-state.py') $repo
    if ($LASTEXITCODE -ne 0) { throw 'Could not fingerprint the source tree.' }
    return $result | ConvertFrom-Json
}

$locationPushed = $false
try {
    $sourceBefore = Read-SourceState
    if ([IO.File]::ReadAllText($releasePath) -ne $releaseContent) {
        throw 'The release configuration changed while preparing the build. Retry with the current version.'
    }
    $target = Join-Path $delivery "DSH-Android-Linux-$($release.releaseName)-$abi-$variant.apk"
    $manifestPath = [IO.Path]::ChangeExtension($target, '.build.json')
    if ($Publish -and ((Test-Path -LiteralPath $target) -or (Test-Path -LiteralPath $manifestPath))) {
        throw 'This release version already exists. Set a new version in tools/release.properties before publishing again.'
    }
    New-Item -ItemType Directory -Path $wrappers, $engineOut, $nativeOut, $dependencyOut -Force | Out-Null
    $env:JAVA_HOME = $JavaHome
    $env:ANDROID_HOME = Join-Path $toolRoot 'sdk'
    $env:ANDROID_USER_HOME = Join-Path $toolRoot 'android-user'
    $env:GRADLE_USER_HOME = Join-Path $toolRoot 'gradle'
    $env:TEMP = Join-Path $toolRoot 'tmp'
    $env:TMP = $env:TEMP
    $env:npm_config_cache = Join-Path $toolRoot 'npm-cache'
    $env:JAVA_TOOL_OPTIONS = "-Djava.io.tmpdir=$($env:TEMP)"
    $env:LINUX_ARCH = $Architecture
    $env:OUT_DIR = $engineOut.Replace('\', '/')
    $env:WORK_DIR = (Join-Path $toolRoot "out/engine-native-build-$Architecture").Replace('\', '/')
    $env:TMPDIR_OVERRIDE = $env:TEMP.Replace('\', '/')
    $env:PATH = "$wrappers;$(Split-Path $node);$(Join-Path $toolRoot 'git-for-windows/usr/bin');$env:PATH"
    Push-Location $repo
    $locationPushed = $true
    $nativeAbiOut = Join-Path $nativeOut $abi
    New-Item -ItemType Directory -Path $nativeAbiOut -Force | Out-Null
    & $python (Join-Path $PSScriptRoot 'android-node.py') $toolRoot $nativeAbiOut
    if ($LASTEXITCODE -ne 0) { throw 'Android Node verification failed.' }
    $magpieHash = Build-Magpie
    $triple = if ($Architecture -eq 'arm64') { 'aarch64-linux-android29' } else { 'x86_64-linux-android29' }
    # The prebuilt Node archive predates the explicit runtime environment handoff.
    $jni = Join-Path $nativeAbiOut 'libdshengine.so'
    $clangxx = Join-Path (Split-Path $clang) 'clang++.exe'
    & $clangxx "--target=$triple" -std=c++17 -O2 -fPIC -shared -fvisibility=hidden '-Wl,-z,max-page-size=16384' '-Wl,-z,defs' '-Wl,-soname,libdshengine.so' `
        (Join-Path $repo 'native/engine-jni/dshengine.cc') "-L$nativeAbiOut" -lnode -llog -o $jni
    if ($LASTEXITCODE -ne 0) { throw 'Android Node JNI build failed.' }
    & $clang "--target=$triple" -O2 -fPIE -pie '-Wl,-z,max-page-size=16384' '-Wl,-z,common-page-size=16384' (Join-Path $repo 'native/linux-launcher/main.c') -o (Join-Path $nativeAbiOut 'libdshlinux.so')
    if ($LASTEXITCODE -ne 0) { throw 'Linux process launcher build failed.' }
    if (!$SkipRuntime) {
        & $python (Join-Path $PSScriptRoot 'fetch-linux-runtime.py') --runtime-out $runtimeOut --native-out $nativeOut --source-out (Join-Path $toolRoot 'out/linux-runtime-sources') --abi $abi
        if ($LASTEXITCODE -ne 0) { throw 'Runtime download failed.' }
    }
    $engineStamp = Join-Path $toolRoot "out/engine-native-source-$Architecture.sha256"
    if ($SkipEngine) {
        if (!(Test-Path -LiteralPath $engineStamp) -or
            [IO.File]::ReadAllText($engineStamp).Trim() -ne $sourceBefore.engineSourceSha256) {
            throw 'The cached engine does not match the current JavaScript sources. Run once without -SkipEngine.'
        }
    } else {
        $nodePosix = $node.Replace('\', '/')
        $npmPosix = $NpmCli.Replace('\', '/')
        $pythonPosix = $python.Replace('\', '/')
        [IO.File]::WriteAllText((Join-Path $wrappers 'npm'), "#!/usr/bin/env bash`nexec `"$nodePosix`" `"$npmPosix`" `"`$@`"`n", [Text.UTF8Encoding]::new($false))
        [IO.File]::WriteAllText((Join-Path $wrappers 'python3'), "#!/usr/bin/env bash`nexec `"$pythonPosix`" `"`$@`"`n", [Text.UTF8Encoding]::new($false))
        & $bash (Join-Path $repo 'js/build-engine.sh')
        if ($LASTEXITCODE -ne 0) { throw 'Engine bundle build failed.' }
        if ((Read-SourceState).engineSourceSha256 -ne $sourceBefore.engineSourceSha256) { throw 'Engine sources changed during packaging.' }
        [IO.File]::WriteAllText($engineStamp, $sourceBefore.engineSourceSha256, [Text.UTF8Encoding]::new($false))
    }
    if ($PrepareEngineOnly) { return }
    & $python (Join-Path $PSScriptRoot 'package-linux-dependencies.py') --abi $abi --version $release.dependencyVersion --runtime $runtimeOut --python $pythonOut --engine-out $engineOut --out $dependencyOut
    if ($LASTEXITCODE -ne 0) { throw 'Dependency package preparation failed.' }
    $gradleArgs = @(
        ":app:assemble$BuildType", '-Pandroid.overridePathCheck=true', '-Pkotlin.compiler.execution.strategy=in-process',
        "-Pdsh.applicationId=$($release.applicationId)", "-Pdsh.versionName=$($release.versionName)", "-Pdsh.versionCode=$($release.versionCode)",
        "-Pdsh.abi=$abi", "-Pdsh.bash=$bash", "-Pdsh.engineOut=$engineOut", "-Pdsh.nativeOut=$nativeOut", '--console=plain', '--max-workers=4'
    )
    $gradleArgs += "-Pdsh.magpieAssets=$MagpieAssets"
    $gradleArgs += "-Pdsh.shrinkCandidate=$($shrink.ToString().ToLowerInvariant())"
    $gradleArgs += '--no-configuration-cache'
    if ($BetaRelayUrl) { $gradleArgs += "-Pdsh.betaRelayUrl=$BetaRelayUrl" }
    if ($BetaModel) { $gradleArgs += "-Pdsh.betaModel=$BetaModel" }
    if ($BetaModelName) { $gradleArgs += "-Pdsh.betaModelName=$BetaModelName" }
    & (Join-Path $repo 'gradlew.bat') @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw 'APK build failed.' }
    $sourceAfter = Read-SourceState
    if ($sourceBefore.sourceSha256 -ne $sourceAfter.sourceSha256 -or $sourceBefore.commit -ne $sourceAfter.commit) {
        throw 'Sources changed during the build. The package was not delivered. Build again after the active edits finish.'
    }
    $apk = Join-Path $repo "app/build/outputs/apk/$variant/app-$variant.apk"
    $canvasCheck = & $python (Join-Path $PSScriptRoot 'verify-canvas-bundle.py') --apk $apk --source-root $repo --staged-engine (Join-Path $engineOut 'engine.zip')
    if ($LASTEXITCODE -ne 0) { throw 'Embedded engine or canvas source verification failed. Rebuild the engine without -SkipEngine.' }
    $canvasProvenance = $canvasCheck | ConvertFrom-Json
    & $python (Join-Path $PSScriptRoot 'verify-phone-prompts.py') --apk $apk --node $node
    if ($LASTEXITCODE -ne 0) { throw 'Packaged phone prompts failed to load. Check js/packages/prompts/package.json and rebuild the engine.' }
    if ($BuildType -eq 'Release') {
        $apksigner = Get-ChildItem -Path (Join-Path $toolRoot 'sdk/build-tools/*/apksigner.bat') |
            Sort-Object FullName -Descending | Select-Object -First 1
        if (!$apksigner) { throw 'Android SDK apksigner is required to verify the release.' }
        $verified = & $apksigner.FullName verify --verbose --print-certs $apk
        if ($LASTEXITCODE -ne 0) { throw 'Release APK signature verification failed.' }
        $certificates = @($verified | Select-String 'certificate SHA-256 digest: ([a-f0-9]{64})' |
            ForEach-Object { $_.Matches[0].Groups[1].Value } | Sort-Object -Unique)
        if ($certificates.Count -ne 1 -or $certificates[0] -ne $signingCertificate) {
            throw 'Release APK certificate does not match the fixed three-app certificate.'
        }
    }
    if ($magpieHash) {
        $zip = [IO.Compression.ZipFile]::OpenRead($apk)
        try {
            foreach ($file in $magpieLicenses.Keys) {
                if (!$zip.GetEntry("assets/magpie/licenses/$file").Length) { throw "Missing Magpie license: $file" }
            }
            $entry = $zip.GetEntry("lib/$abi/libmagpie.so")
            if (!$entry) { throw 'APK does not contain the Magpie core.' }
            $stream = $entry.Open()
            try {
                if ((Get-FileHash -InputStream $stream -Algorithm SHA256).Hash -ne $magpieHash) { throw 'Embedded Magpie core checksum mismatch.' }
            } finally { $stream.Dispose() }
        } finally { $zip.Dispose() }
    }
    $dependency = Join-Path $dependencyOut "DSH-Linux-Dependencies-$($release.dependencyVersion)-$abi.zip"
    New-Item -ItemType Directory -Path $delivery -Force | Out-Null
    $dependencyHash = (Get-FileHash -LiteralPath $dependency -Algorithm SHA256).Hash
    $linuxIndex = Join-Path $dependencyOut 'linux-v2.json'
    $linuxIndexHash = (Get-FileHash -LiteralPath $linuxIndex -Algorithm SHA256).Hash
    if ($IncludeDependencies) {
        $indexTarget = Join-Path $delivery 'linux-v2.json'
        if (Test-Path -LiteralPath $indexTarget) {
            if ((Get-FileHash -LiteralPath $indexTarget -Algorithm SHA256).Hash -ne $linuxIndexHash) {
                throw 'A different Linux update index already exists in the output directory.'
            }
        } else { Copy-Item -LiteralPath $linuxIndex -Destination $indexTarget }
        $dependencyTarget = Join-Path $delivery ([IO.Path]::GetFileName($dependency))
        if (Test-Path -LiteralPath $dependencyTarget) {
            if ((Get-FileHash -LiteralPath $dependencyTarget -Algorithm SHA256).Hash -ne $dependencyHash) {
                throw 'A different dependency package already uses this version name. Choose a new dependency version.'
            }
        } else { Copy-Item -LiteralPath $dependency -Destination $dependencyTarget }
    }
    $apkHash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
    if ($Publish -or $Integration) {
        & "$PSScriptRoot/check-integration.ps1" -Target $sourceAfter.commit -Publish
    }
    $record = [ordered]@{
        schemaVersion = 1
        builtAt = [DateTimeOffset]::Now.ToString('o')
        applicationId = $release.applicationId
        versionName = $release.versionName
        versionCode = [int]$release.versionCode
        releaseName = $release.releaseName
        abi = $abi
        buildType = $variant
        published = [bool]$Publish
        integrationVerified = [bool]($Publish -or $Integration)
        shrinkCodeAndResources = $shrink
        source = $sourceAfter
        engineRuntime = 'android-node24-v1'
        engineSha256 = $canvasProvenance.engineSha256.ToUpperInvariant()
        canvasBundle = $canvasProvenance.canvasBundle
        apk = @{ file = [IO.Path]::GetFileName($target); sha256 = $apkHash; bytes = (Get-Item -LiteralPath $apk).Length }
        dependencies = @{ version = $release.dependencyVersion; file = [IO.Path]::GetFileName($dependency); sha256 = $dependencyHash; indexSha256 = $linuxIndexHash }
    }
    $temporaryId = [Guid]::NewGuid().ToString('N')
    if ($BuildType -eq 'Release') {
        $record.signingProfile = 'sugardot-2.7'
        $record.signingCertificateSha256 = $signingCertificate
    }
    if ($magpieHash) { $record.magpie = @{ sha256 = $magpieHash } }
    if ($shrink) {
        $mapping = Join-Path $repo "app/build/outputs/mapping/$variant/mapping.txt"
        if (!(Test-Path -LiteralPath $mapping -PathType Leaf) -or (Get-Item $mapping).Length -eq 0) {
            throw 'R8 did not produce a retrace mapping.'
        }
        $mappingPath = [IO.Path]::ChangeExtension($target, '.mapping.txt')
        $record.r8Mapping = @{ file = [IO.Path]::GetFileName($mappingPath); sha256 = (Get-FileHash $mapping).Hash }
    }
    $stagedApk = Join-Path $delivery ".$([IO.Path]::GetFileName($target)).$temporaryId.tmp"
    $stagedManifest = Join-Path $delivery ".$([IO.Path]::GetFileName($manifestPath)).$temporaryId.tmp"
    $deliveryPrefix = [IO.Path]::GetFullPath($delivery).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
    foreach ($artifactPath in @($target, $manifestPath, $stagedApk, $stagedManifest)) {
        if (![IO.Path]::GetFullPath($artifactPath).StartsWith($deliveryPrefix, [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Artifact staging path is outside the selected output directory.'
        }
    }
    $createdMapping = $false
    $createdManifest = $false
    try {
        Copy-Item -LiteralPath $apk -Destination $stagedApk
        [IO.File]::WriteAllText($stagedManifest, ($record | ConvertTo-Json -Depth 6) + "`n", [Text.UTF8Encoding]::new($false))
        if ((Get-FileHash -LiteralPath $stagedApk -Algorithm SHA256).Hash -ne $apkHash) {
            throw 'The staged APK failed its checksum verification.'
        }
        if ((Test-Path -LiteralPath $target) -or (Test-Path -LiteralPath $manifestPath)) {
            throw 'An output artifact with this name already exists. Use a fresh test directory or a new release version.'
        }
        if ($shrink) {
            [IO.File]::Copy($mapping, $mappingPath, $false)
            $createdMapping = $true
            if ((Get-FileHash $mappingPath).Hash -ne $record.r8Mapping.sha256) { throw 'R8 mapping checksum mismatch.' }
        }
        [IO.File]::Move($stagedManifest, $manifestPath)
        $createdManifest = $true
        [IO.File]::Move($stagedApk, $target)
    } catch {
        if ($createdMapping) { [IO.File]::Delete($mappingPath) }
        if ($createdManifest -and !(Test-Path -LiteralPath $target)) { [IO.File]::Delete($manifestPath) }
        throw
    } finally {
        [IO.File]::Delete($stagedApk)
        [IO.File]::Delete($stagedManifest)
    }
    Get-FileHash -LiteralPath $target -Algorithm SHA256
    Write-Output "Build record: $manifestPath"
} finally {
    if ($locationPushed) { Pop-Location }
    $buildLock.Dispose()
}
