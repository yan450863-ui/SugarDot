param([Parameter(Mandatory)][string]$Cache,[Parameter(Mandatory)][string]$Output,[Parameter(Mandatory)][string]$NpmCli,[string]$GoExe='go')
$ErrorActionPreference='Stop'
$source=Split-Path $PSScriptRoot
$node=Join-Path $Cache 'node.exe'
$archive=Join-Path $Cache 'node.zip'
$dist='node-v24.24.0-win-x64'
[void][IO.Directory]::CreateDirectory($Cache)
[void][IO.Directory]::CreateDirectory($Output)
if(!(Test-Path $archive)){Invoke-WebRequest "https://nodejs.org/dist/v24.24.0/$dist.zip" -OutFile $archive}
if((Get-FileHash $archive).Hash -ne '97cde0e6f2bfc44422cdb37ea507ca06f257b8bd70852ee532d44684e46561fc'){throw 'Node archive checksum mismatch'}
tar.exe -xf $archive -C $Cache --strip-components 1 "$dist/node.exe" "$dist/LICENSE"
if($LASTEXITCODE){throw 'Node extraction failed'}
$stage=Join-Path $Cache ([Guid]::NewGuid().ToString('N'))
$plugin=Join-Path $stage 'plugin'
[void][IO.Directory]::CreateDirectory($plugin)
Copy-Item $node,$Cache/LICENSE,$PSScriptRoot/codex.png,$PSScriptRoot/dsh-next.png,$PSScriptRoot/plugin-manager.cjs $stage
Push-Location $source
try{
  $pack=& $node $NpmCli pack --silent --pack-destination $Output
  if($LASTEXITCODE){throw 'npm pack failed'}
  tar.exe -xf (Join-Path $Output $pack) -C $plugin --strip-components 1
  if($LASTEXITCODE){throw 'Plugin extraction failed'}
  foreach($file in 'node_modules/ssh2/package.json','node_modules/qrcode-generator/package.json','codex-host.js','relay.js','official-cloud.js','model-code.cjs','lan-files.js','lan-jobs.js','lan-recipes.js','collaboration.js','peer-channel.js','client-config.js','protect.ps1','.codex-plugin/plugin.json'){
    if(!(Test-Path (Join-Path $plugin $file))){throw "Missing $file"}
  }
  & $node --input-type=module -e "import { pathToFileURL } from 'node:url';await import(pathToFileURL(process.argv[2]))" check "$plugin/codex-host.js"
  if($LASTEXITCODE){throw 'Plugin import failed'}
}finally{Pop-Location}
Add-Type -AssemblyName System.Drawing,System.IO.Compression.FileSystem
$img=[Drawing.Bitmap]::new("$plugin/icon.png")
$sizes=16,20,24,32,40,48,64,96,128,256
$writer=[IO.BinaryWriter]::new([IO.File]::Create("$Cache/bridge.ico"))
try {
  # Embed the original artwork as full-color PNG frames for Windows shell and tray sizes.
  $writer.Write([uint16]0);$writer.Write([uint16]1);$writer.Write([uint16]$sizes.Count)
  $offset=6+16*$sizes.Count
  foreach($size in $sizes){
    $thumb=[Drawing.Bitmap]::new($img,$size,$size)
    $data=[IO.MemoryStream]::new()
    try {
      $thumb.Save($data,[Drawing.Imaging.ImageFormat]::Png)
      $writer.Write([byte]($size % 256));$writer.Write([byte]($size % 256));$writer.Write([uint16]0)
      $writer.Write([uint16]1);$writer.Write([uint16]32);$writer.Write([int]$data.Length);$writer.Write([int]$offset)
      $entry=$writer.BaseStream.Position
      $writer.BaseStream.Position=$offset;$data.WriteTo($writer.BaseStream);$offset+=$data.Length
      $writer.BaseStream.Position=$entry
    } finally {$data.Dispose();$thumb.Dispose()}
  }
} finally {$writer.Dispose();$img.Dispose()}
$csc="$env:WINDIR/Microsoft.NET/Framework64/v4.0.30319/csc.exe"
& $csc /nologo /target:exe /platform:x64 /optimize+ /codepage:65001 "/out:$stage/SugarDotDesktopTransport.exe" (Join-Path $PSScriptRoot 'DesktopTransport.cs')
if($LASTEXITCODE){throw 'Desktop transport compile failed'}
$magpie=(Resolve-Path "$source/../../../third_party/magpie").Path
Push-Location $magpie
try {
  & $GoExe build -trimpath -ldflags '-s -w' -o "$stage/SugarDotModels.exe" ./cmd/sugardot-share
  if($LASTEXITCODE){throw 'Magpie model sharing compile failed'}
  Copy-Item LICENSE "$stage/Magpie-LICENSE.txt"
} finally {Pop-Location}
$zip="$stage.zip"
[IO.Compression.ZipFile]::CreateFromDirectory($stage,$zip,[IO.Compression.CompressionLevel]::Optimal,$false)
$csc="$env:WINDIR/Microsoft.NET/Framework64/v4.0.30319/csc.exe"
& $csc /nologo /target:winexe /r:System.Management.dll /r:System.Web.Extensions.dll /r:System.Security.dll /platform:x64 /optimize+ /codepage:65001 /r:System.IO.Compression.dll /r:System.IO.Compression.FileSystem.dll "/win32icon:$Cache/bridge.ico" "/resource:$zip,runtime.zip" "/out:$Output/SugarDotBridge.exe" (Join-Path $PSScriptRoot 'Bridge.cs') (Join-Path $PSScriptRoot 'Dashboard.cs') (Join-Path $PSScriptRoot 'Home.cs') (Join-Path $PSScriptRoot 'Collaboration.cs') (Join-Path $PSScriptRoot 'ModelShare.cs') (Join-Path $PSScriptRoot 'ModelProfiles.cs') (Join-Path $PSScriptRoot 'ModelCatalog.cs') (Join-Path $PSScriptRoot 'ModelSources.cs')
if($LASTEXITCODE){throw 'Compile failed'}
Get-FileHash "$Output/SugarDotBridge.exe",(Join-Path $Output $pack)|Format-Table Hash
