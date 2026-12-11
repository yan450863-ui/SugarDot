param([switch]$PackageOnly)

$ErrorActionPreference = 'Stop'
$project = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../..'))
$work = Join-Path $project 'work/local-model-acceleration'
$material = Join-Path $project '构建资料/本地推理-Qwen3.5-4B/llama.cpp'
$toolRoot = Join-Path $project 'toolchains'
$cmake = Join-Path $toolRoot 'local-model-native/cmake/cmake/data/bin/cmake.exe'
$ninja = Join-Path $toolRoot 'local-model-native/ninja/ninja-1.13.2.data/scripts/ninja.exe'
$ndk = Join-Path $toolRoot 'ndk/android-ndk-r28c'
$llvm = Join-Path $ndk 'toolchains/llvm/prebuilt/windows-x86_64'
$python = Join-Path $toolRoot 'python/python.exe'
$source = Join-Path $work 'llama.cpp'
$build = Join-Path $work 'android-build'
$deps = Join-Path $work 'deps'
$delivery = Join-Path $material 'acceleration'
$inputs = [ordered]@{
    'llama.cpp-v1.1.1-1579b025-source.tar.gz' = '4dbb399c78926173db017bf6305c2293193d6701def327ecb886790ec8016862'
    'acceleration/deps/kleidiai.tar.gz' = 'a48d373e7c5d721a0aecbf5ddaf0bdf245bc8064e6b84086f13db0e102b553a6'
    'acceleration/deps/vulkan-headers.tar.gz' = '33e943c7899689f9638e0b76f615c42aa9b73b4344c0bc816f60837ed08b8da5'
    'acceleration/deps/spirv-headers.tar.gz' = '2dd16e7254169359b10e7336883b6ec84018aadcab8b54bc6729842796b9d719'
    'acceleration/deps/shaderc-20261203.zip' = '775c5720259fe4614dc15c6048e282dc56a37f5046d742331a1ad6ec5430055e'
}
foreach ($entry in $inputs.GetEnumerator()) {
    if ((Get-FileHash -LiteralPath (Join-Path $material $entry.Key) -Algorithm SHA256).Hash.ToLowerInvariant() -ne $entry.Value) {
        throw "Native input digest mismatch: $($entry.Key)"
    }
}

$configure = @(
    '-S', $source, '-B', $build, '-G', 'Ninja', "-DCMAKE_MAKE_PROGRAM=$ninja",
    "-DCMAKE_TOOLCHAIN_FILE=$ndk/build/cmake/android.toolchain.cmake",
    '-DANDROID_ABI=arm64-v8a', '-DANDROID_PLATFORM=android-29', '-DANDROID_STL=c++_static',
    '-DCMAKE_BUILD_TYPE=Release', '-DCMAKE_INSTALL_RPATH=$ORIGIN', '-DCMAKE_BUILD_WITH_INSTALL_RPATH=ON',
    '-DGGML_NATIVE=OFF', '-DGGML_BACKEND_DL=ON', '-DGGML_CPU_ALL_VARIANTS=ON', '-DGGML_OPENMP=OFF',
    '-DGGML_CPU_KLEIDIAI=ON', "-DFETCHCONTENT_SOURCE_DIR_KLEIDIAI=$deps/kleidiai",
    '-DCMAKE_POLICY_VERSION_MINIMUM=3.10', '-DCMAKE_POLICY_DEFAULT_CMP0169=OLD', '-DGGML_VULKAN=ON',
    "-DVulkan_GLSLC_EXECUTABLE=$deps/shaderc/glslc.exe", "-DVulkan_INCLUDE_DIR=$deps/vulkan-headers/include",
    "-DVulkan_LIBRARY=$llvm/sysroot/usr/lib/aarch64-linux-android/29/libvulkan.so",
    "-DSPIRV-Headers_DIR=$deps/spirv-install/share/cmake/SPIRV-Headers",
    '-DLLAMA_OPENSSL=OFF', '-DLLAMA_BUILD_TESTS=OFF', '-DLLAMA_BUILD_EXAMPLES=OFF',
    '-DLLAMA_BUILD_SERVER=ON', '-DLLAMA_BUILD_TOOLS=ON', '-DLLAMA_BUILD_MTMD=OFF',
    '-DLLAMA_BUILD_UI=OFF', '-DLLAMA_USE_PREBUILT_UI=OFF', '-DLLAMA_FATAL_WARNINGS=OFF',
    '-DLLAMA_BUILD_NUMBER=12977', '-DLLAMA_BUILD_COMMIT=1579b02545274244eb159d204218d8dfab37baf0',
    '-DLLAMA_BUILD_IS_DEV=OFF'
)
if (!$PackageOnly) {
    # Verified archives remain the inputs when rebuilding on another Windows host.
    foreach ($item in @(
        @('llama.cpp-v1.1.1-1579b025-source.tar.gz', $source),
        @('acceleration/deps/kleidiai.tar.gz', "$deps/kleidiai"),
        @('acceleration/deps/vulkan-headers.tar.gz', "$deps/vulkan-headers"),
        @('acceleration/deps/spirv-headers.tar.gz', "$deps/spirv-headers")
    )) {
        if (!(Test-Path -LiteralPath $item[1])) {
            New-Item -ItemType Directory -Path $item[1] -Force | Out-Null
            & tar.exe -xf (Join-Path $material $item[0]) -C $item[1] --strip-components=1
            if ($LASTEXITCODE -ne 0) { throw 'Native input extraction failed.' }
        }
    }
    if (!(Test-Path -LiteralPath "$deps/shaderc/glslc.exe")) {
        & $python -c 'import pathlib,sys,zipfile; z=zipfile.ZipFile(sys.argv[1]); p=pathlib.Path(sys.argv[2]); p.mkdir(parents=True,exist_ok=True); [(p/pathlib.PurePosixPath(n).name).write_bytes(z.read(n)) for n in z.namelist() if n.endswith(("glslc.exe",".dll"))]' (Join-Path $delivery 'deps/shaderc-20261203.zip') "$deps/shaderc"
        if ($LASTEXITCODE -ne 0) { throw 'Shader compiler extraction failed.' }
    }
    $nativeEnvironment = & $env:ComSpec /d /c 'call "C:\Program Files\Microsoft Visual Studio\18\Community\VC\Auxiliary\Build\vcvars64.bat" >nul && set'
    if ($LASTEXITCODE -ne 0) { throw 'Visual Studio x64 build tools are required.' }
    foreach ($line in $nativeEnvironment) {
        if ($line -match '^([^=]+)=(.*)$') { [Environment]::SetEnvironmentVariable($matches[1], $matches[2], 'Process') }
    }
    $env:PATH = "$(Split-Path $cmake);$(Split-Path $ninja);$env:PATH"
    & $cmake -S "$deps/spirv-headers" -B "$work/spirv-build" -G Ninja "-DCMAKE_INSTALL_PREFIX=$deps/spirv-install"
    if ($LASTEXITCODE -ne 0) { throw 'SPIRV headers configuration failed.' }
    & $cmake --install "$work/spirv-build"
    if ($LASTEXITCODE -ne 0) { throw 'SPIRV headers installation failed.' }
    & $cmake @configure
    if ($LASTEXITCODE -ne 0) { throw 'Android native configuration failed.' }
    & $cmake --build $build --target vulkan-shaders-gen -j 6
    if ($LASTEXITCODE -ne 0) { throw 'Shader generator build failed.' }
    # Regenerate declarations when the shader compiler gains matrix extensions.
    & "$build/Release/vulkan-shaders-gen.exe" --output-dir "$build/ggml/src/ggml-vulkan/vulkan-shaders.spv" --target-hpp "$build/ggml/src/ggml-vulkan/ggml-vulkan-shaders.hpp"
    if ($LASTEXITCODE -ne 0) { throw 'Shader declarations generation failed.' }
    & $cmake --build $build --target llama-server llama-bench -j 6
    if ($LASTEXITCODE -ne 0) { throw 'Android native build failed.' }
}

$staged = Join-Path $work 'device-bin'
New-Item -ItemType Directory -Path $staged -Force | Out-Null
foreach ($file in Get-ChildItem -LiteralPath "$build/bin" -File) {
    if ($file.Name -in @('llama-server', 'llama-bench') -or $file.Extension -eq '.so') {
        $target = Join-Path $staged $file.Name
        Copy-Item -LiteralPath $file.FullName -Destination $target
        & "$llvm/bin/llvm-strip.exe" --strip-unneeded $target
        if ($LASTEXITCODE -ne 0) { throw "Native strip failed: $($file.Name)" }
    }
}
[ordered]@{
    sourceCommit = '1579b02545274244eb159d204218d8dfab37baf0'
    ndk = 'r28c / Clang 19.0.1'
    cmake = '4.5.1'
    ninja = '1.13.2'
    shaderc = 'v2026.6-dev / 20261203-131542'
    kleidiai = '1.32.0'
    inputs = $inputs
    configureArguments = $configure
} | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath "$delivery/native-build-inputs.json" -Encoding UTF8
$env:PYTHONUTF8 = '1'
& $python (Join-Path $PSScriptRoot 'native-assets.py') pack --project $project --out $staged --record "$delivery/native-build-inputs.json"
if ($LASTEXITCODE -ne 0) { throw 'Native archive packaging failed.' }
