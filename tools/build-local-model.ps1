param(
    [ValidateSet('Release', 'Debug')][string]$BuildType = 'Release',
    [string]$Toolchains = (Join-Path $PSScriptRoot '../../toolchains'),
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$OutputDirectory
)

$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$projectRoot = Split-Path $repo -Parent
$toolRoot = [IO.Path]::GetFullPath($Toolchains)
if (!$JavaHome) { $JavaHome = Join-Path $projectRoot 'work/jdk21' }
if (!(Test-Path -LiteralPath (Join-Path $JavaHome 'bin/java.exe'))) { throw 'JDK 21 is required.' }
if (!$OutputDirectory) { $OutputDirectory = Join-Path $projectRoot '候选版本/SugarDot-Local-0.1.5' }
$delivery = [IO.Path]::GetFullPath($OutputDirectory)
$variant = $BuildType.ToLowerInvariant()
$target = Join-Path $delivery "SugarDot-Local-0.1.5-arm64-$variant.apk"
if (Test-Path -LiteralPath ([IO.Path]::ChangeExtension($target, '.build.json'))) { throw 'This candidate already exists. Choose a new output directory.' }
$recordDirectory = Join-Path $projectRoot '构建资料/SugarDot-Local-0.1.5'
New-Item -ItemType Directory -Path $delivery, $recordDirectory, (Join-Path $repo '.gradle') -Force | Out-Null
$lockPath = Join-Path $repo '.gradle/linux-build.lock'
try {
    $buildLock = [IO.File]::Open($lockPath, [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
} catch [IO.IOException] { throw 'Another build is using this source tree.' }

$locationPushed = $false
try {
    & (Join-Path $PSScriptRoot 'enable-release-signing.ps1') -JavaHome $JavaHome -Toolchains $toolRoot
    $env:JAVA_HOME = $JavaHome
    $env:ANDROID_HOME = Join-Path $toolRoot 'sdk'
    $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
    $env:ANDROID_USER_HOME = Join-Path $toolRoot 'android-user'
    $env:GRADLE_USER_HOME = Join-Path $toolRoot 'gradle'
    $env:PYTHONUTF8 = '1'
    $python = Join-Path $toolRoot 'python/python.exe'
    $assetTool = Join-Path $repo 'local-model/tools/native-assets.py'
    $nativeOut = Join-Path $toolRoot 'out/local-model/jniLibs'
    & $python $assetTool prepare --project $projectRoot --out $nativeOut
    if ($LASTEXITCODE -ne 0) { throw 'Local native asset preparation failed.' }
    $clang = Join-Path $toolRoot 'ndk/android-ndk-r28c/toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe'
    & $clang '--target=aarch64-linux-android29' -O2 -fPIE -pie '-Wl,-z,max-page-size=16384' '-Wl,-z,common-page-size=16384' (Join-Path $repo 'local-model/native/launcher.c') -o (Join-Path $nativeOut 'arm64-v8a/liblocal-launcher.so')
    if ($LASTEXITCODE -ne 0) { throw 'Local process launcher compilation failed.' }
    $sourceBefore = & $python $assetTool source-state --project $projectRoot | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw 'Could not fingerprint the local-model source.' }
    Push-Location -LiteralPath $repo
    $locationPushed = $true
    $gradleArgs = @(
        ":local-model:assemble$BuildType", ":local-model:lint$BuildType", ':local-model:testDebugUnitTest',
        '-Pandroid.overridePathCheck=true', '-Pkotlin.compiler.execution.strategy=in-process',
        "-PlocalModel.nativeOut=$nativeOut", '--offline', '--console=plain'
    )
    & (Join-Path $repo 'gradlew.bat') @gradleArgs 2>&1 | Tee-Object -FilePath (Join-Path $recordDirectory 'gradle.log') | Out-Host
    if ($LASTEXITCODE -ne 0) { throw 'Local model APK build or checks failed.' }
    $apk = Join-Path $repo "local-model/build/outputs/apk/$variant/local-model-$variant.apk"
    $buildTools = Join-Path $toolRoot 'sdk/build-tools/37.0.0'
    $signature = & (Join-Path $buildTools 'apksigner.bat') verify --verbose --print-certs $apk
    if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
    $signature | Set-Content -LiteralPath (Join-Path $recordDirectory 'signature.txt') -Encoding UTF8
    $expected = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'signing-certificate.sha256')).Trim().ToLowerInvariant()
    if ($BuildType -eq 'Release' -and (($signature -join "`n") -notmatch [Regex]::Escape($expected))) { throw 'APK certificate differs from the fixed baseline.' }
    & (Join-Path $buildTools 'zipalign.exe') -c -P 16 4 $apk
    if ($LASTEXITCODE -ne 0) { throw 'APK alignment verification failed.' }
    & $python $assetTool verify --project $projectRoot --out $nativeOut --apk $apk --record (Join-Path $recordDirectory 'native-verification.json')
    if ($LASTEXITCODE -ne 0) { throw 'APK native dependency verification failed.' }
    $sourceAfter = & $python $assetTool source-state --project $projectRoot | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or $sourceBefore.sha256 -ne $sourceAfter.sha256) { throw 'Local-model source changed during this build. Build again after editing.' }
    $aaptOutput = & (Join-Path $buildTools 'aapt.exe') dump badging "local-model/build/outputs/apk/$variant/local-model-$variant.apk"
    if ($LASTEXITCODE -ne 0) { throw 'APK metadata verification failed.' }
    $aaptOutput | Set-Content -LiteralPath (Join-Path $recordDirectory 'apk-badging.txt') -Encoding UTF8
    $hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
    if (Test-Path -LiteralPath $target) {
        if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant() -ne $hash) { throw 'The existing candidate has different bytes. Choose a new output directory.' }
    } else {
        Copy-Item -LiteralPath $apk -Destination $target
    }
    [ordered]@{
        applicationId = 'io.github.jackwener.dsh.localmodel'
        version = '0.1.5'
        versionCode = 6
        apk = [IO.Path]::GetFileName($target)
        bytes = (Get-Item -LiteralPath $target).Length
        sha256 = $hash
        certificateSha256 = $expected
        source = $sourceAfter
        contextTokensConfigured = 262144
        backend = 'llama.cpp v1.1.1/b12977 Android ARM64 Vulkan + KleidiAI 1.32.0'
        defaultBackend = 'CPU'
        generationThreadsMaximum = 4
        promptThreadsMaximum = 8
        nativeArchiveSha256 = 'a9c65dab3c90e33bc23c18f7495168f34e9576498e4c704b98b45c248aad242d'
        modelSha256 = 'b252c5610a42ca82d20fe2a12813e9d069eed89292907e26c783eeb0bc961bc7'
        arm64DeviceInferenceVerified = $false
        context200KDeviceVerified = $false
    } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath ([IO.Path]::ChangeExtension($target, '.build.json')) -Encoding UTF8
    "$hash  $([IO.Path]::GetFileName($target))" | Set-Content -LiteralPath (Join-Path $delivery 'SHA256SUMS.txt') -Encoding ASCII
    Write-Host "APK ready: $target"
} finally {
    if ($locationPushed) { Pop-Location }
    $buildLock.Dispose()
}
