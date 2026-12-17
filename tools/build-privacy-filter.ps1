param([string]$ToolRoot, [string]$NdkHome, [string]$Output, [string]$Notices, [string]$BuildDirectory)
$ErrorActionPreference = 'Stop'
$folder = Join-Path $ToolRoot 'out/sugar-privacy'
# Ship the pinned CPU classifier and its license for offline Android use.
$revision = '7216b6a3b897ef903d4b1ba367ae6fb95b0fa5e4'
$cache = Join-Path $folder "guard-$($revision.Substring(0,12))"
$assets = Join-Path $Notices 'astrlink-guard'
New-Item -ItemType Directory -Force -Path $cache,$assets | Out-Null
$guardFiles = @{
    'int8/model_int8.onnx' = '0a070d3113615e33ba3b84d6bd486f663a377c04c4b056e7381732179f51832a'
    'int8/model_int8.onnx_data' = '0ba34216ceead01e0ae2dfd8e46d52b67e7aee80b04f722d9b758613a91c0067'
    'int8/tokenizer.json' = '0cf3b235ef125658015a6c8026a5fe6f28088bf825101a990ec18a10200feef4'
    'LICENSE' = 'c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4'
}
foreach ($item in $guardFiles.GetEnumerator()) {
    $file = Join-Path $cache ([IO.Path]::GetFileName($item.Key))
    if (!(Test-Path -LiteralPath $file) -or (Get-FileHash -LiteralPath $file).Hash -ne $item.Value) {
        Invoke-WebRequest -Uri "https://huggingface.co/QuantumNous/astrlink-guard/resolve/$revision/$($item.Key)" -OutFile $file
        if ((Get-FileHash -LiteralPath $file).Hash -ne $item.Value) { throw "Invalid AstrLink file $file" }
    }
    Copy-Item -LiteralPath $file -Destination $assets -Force
}
$native = Join-Path $PSScriptRoot '../third_party/magpie/native/privacy-filter'
$cmake = Join-Path $ToolRoot 'local-model-native/cmake/cmake/data/bin/cmake.exe'
$ninja = Join-Path $ToolRoot 'local-model-native/ninja/ninja-1.13.2.data/scripts/ninja.exe'
if (!(Test-Path $cmake)) { $cmake = (Get-Command cmake).Source }
if (!(Test-Path $ninja)) { $ninja = (Get-Command ninja).Source }
$tar = Join-Path $env:SystemRoot 'System32/tar.exe'
if (!(Test-Path $tar)) { $tar = (Get-Command tar -ErrorAction Stop).Source }
New-Item -ItemType Directory -Force -Path $folder,$Output,$Notices | Out-Null
function Expand-PrivacySource($Name, $Repo, $Revision, $Digest, $Destination) {
    $archive = Join-Path $folder "$Name.tar.gz"
    if (!(Test-Path $archive) -or (Get-FileHash $archive).Hash -ne $Digest) {
        Invoke-WebRequest "https://codeload.github.com/$Repo/tar.gz/$Revision" -OutFile $archive -UseBasicParsing
    }
    if ((Get-FileHash $archive).Hash -ne $Digest) { throw "Invalid source archive for $Name" }
    $destinationPath = [IO.Path]::GetFullPath($Destination)
    $folderPrefix = [IO.Path]::GetFullPath($folder).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
    if (!$destinationPath.StartsWith($folderPrefix, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Privacy source destination is outside the build cache: $Name"
    }
    if (Test-Path -LiteralPath $destinationPath) { Remove-Item -LiteralPath $destinationPath -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $destinationPath | Out-Null
    & $tar -xzf $archive --strip-components=1 -C $Destination
    if ($LASTEXITCODE) { throw "Could not extract $Name" }
    Copy-Item (Join-Path $Destination 'LICENSE') (Join-Path $Notices "LICENSE-$Name") -Force
}
$source = Join-Path $folder 'source'
$build = if ($BuildDirectory) { [IO.Path]::GetFullPath($BuildDirectory) } else { Join-Path $folder 'build' }
New-Item -ItemType Directory -Force -Path $build | Out-Null
Expand-PrivacySource pf localai-org/privacy-filter.cpp 735a6c28607ee82afc3a670383f41b55266a3b9a 4CA047D1C826F906EAF2A7FA71396059004389146255F29C1E64D497BE243801 $source
Expand-PrivacySource ggml ggml-org/ggml 3af5f5760e19a96427f5f7a93b79cbdf3d4b265b 8FA6C36ABF1456E412906C72EF82267D749E6741E39554932FFAC5A6F901AD4F (Join-Path $source 'ggml')
foreach ($patch in Get-ChildItem (Join-Path $native 'patches/*.patch') | Sort-Object Name) {
    git -C $source apply --ignore-space-change $patch.FullName
    if ($LASTEXITCODE) { throw "Privacy filter patch failed: $patch" }
}
& $cmake -S $native -B $build -G Ninja "-DCMAKE_MAKE_PROGRAM=$ninja" "-DPF_SRC=$source" `
    "-DCMAKE_TOOLCHAIN_FILE=$NdkHome/build/cmake/android.toolchain.cmake" '-DANDROID_ABI=arm64-v8a' `
    '-DANDROID_PLATFORM=android-29' '-DANDROID_STL=c++_static' '-DCMAKE_BUILD_TYPE=Release' `
    '-DBUILD_SHARED_LIBS=OFF' '-DGGML_NATIVE=OFF' '-DGGML_OPENMP=OFF' '-DGGML_BLAS=OFF' `
    '-DCMAKE_EXE_LINKER_FLAGS=-Wl,-z,max-page-size=16384 -s' | Out-Host
if ($LASTEXITCODE) { throw 'Privacy filter configure failed' }
& $cmake --build $build --target pf-serve --parallel 4 | Out-Host
if ($LASTEXITCODE) { throw 'Privacy filter build failed' }
Copy-Item (Join-Path $build 'pf-serve') (Join-Path $Output 'libprivacyfilter.so') -Force
