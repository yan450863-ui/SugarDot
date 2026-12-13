param(
    [string]$ReleaseDir = "$PSScriptRoot/../../发布",
    [string]$Destination = 'D:/工作间/网站/jian/incoming/sugardot',
    [string]$BuildTools = 'T:/sdk/build-tools/37.0.0',
    [switch]$VerifyWebsite
)
$ErrorActionPreference = 'Stop'
$index = Join-Path $ReleaseDir 'sugardot-update-arm64.json'
$manifest = Get-Content -LiteralPath $index -Raw | ConvertFrom-Json
$version = $manifest.versionName
$repo = 'https://github.com/yan450863-ui/SugarDot/releases'
$name = "DSH-Android-Linux-$version-standalone-arm64-v8a-release.apk"
$apk = Join-Path $ReleaseDir $name
$sha = $manifest.apk.sha256
$instructions = Join-Path $ReleaseDir '安装说明.md'
if ($version -notmatch '^\d+\.\d+\.\d+$' -or $manifest.format -ne 1 -or
    $manifest.packageName -cne 'io.github.jackwener.dsh.linux.standalone' -or
    $manifest.apk.name -cne $name -or $manifest.apk.urls.Count -ne 1 -or
    $manifest.apk.urls[0] -cne "$repo/download/v$version/$name" -or
    !$manifest.notes.zh -or !(Select-String -LiteralPath $instructions -SimpleMatch $version)) { throw '版本或发行文件不匹配' }
function Assert-PublicAsset([string]$Url, [string]$ExpectedHash) {
    $temp = New-TemporaryFile
    try {
        & curl.exe --proto '=https' --proto-redir '=https' -fsSL --max-time 300 --retry 2 -o $temp.FullName $Url
        if ($LASTEXITCODE -ne 0 -or (Get-FileHash $temp.FullName).Hash -ne $ExpectedHash) { throw "线上文件核验失败 $Url" }
    } finally { Remove-Item -LiteralPath $temp.FullName }
}
if ((Get-Item $apk).Length -ne $manifest.apk.size -or (Get-FileHash $apk).Hash -ne $sha) { throw 'APK 摘要或长度错误' }
$cert = & "$BuildTools/apksigner.bat" verify --print-certs $apk
if ($LASTEXITCODE -ne 0 -or !($cert -like "* certificate SHA-256 digest: $($manifest.signerSha256)")) { throw '签名不匹配' }
Push-Location $ReleaseDir
try { $info = & "$BuildTools/aapt.exe" dump badging $name } finally { Pop-Location }
if ($LASTEXITCODE -ne 0 -or !$info[0].StartsWith("package: name='$($manifest.packageName)' versionCode='$($manifest.versionCode)' versionName='$version'")) { throw 'APK 包名或版本错误' }
$indexHash = (Get-FileHash $index).Hash
Assert-PublicAsset "$repo/latest/download/sugardot-update-arm64.json" $indexHash
if ($VerifyWebsite) {
    Assert-PublicAsset 'https://jian.sugardot.top/updates/sugardot.json' $indexHash
    Assert-PublicAsset 'https://jian.sugardot.top/download/sugardot' $sha
    Write-Output "官网核验通过 $version"
    return
}
New-Item -ItemType Directory -Force -Path $Destination | Out-Null
Copy-Item -LiteralPath $apk -Destination $Destination
if ((Get-FileHash (Join-Path $Destination $name)).Hash -ne $sha) { throw '交付副本摘要错误' }
Copy-Item -LiteralPath $instructions -Destination $Destination
"$sha  $name" | Set-Content "$Destination/SHA256.txt" -Encoding utf8
$manifest.notes.zh | Set-Content "$Destination/更新说明.md" -Encoding utf8
@"
# SugarDot $version 正式版

ARM64 · versionCode $($manifest.versionCode) · $($manifest.apk.size) 字节

[安装包]($name) · [GitHub 发行页]($repo/tag/v$version) · [更新说明](更新说明.md) · [安装说明](安装说明.md) · [更新清单](sugardot.json)

SHA-256 为 $sha
"@ | Set-Content "$Destination/README.md" -Encoding utf8
Copy-Item -LiteralPath $index -Destination "$Destination/sugardot.json"
Write-Output "已交付 $version 到 $Destination"
