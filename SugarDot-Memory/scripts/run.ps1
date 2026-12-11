param([int]$Port = 8765, [string]$DataDir, [string]$Config, [switch]$Open)

$project = Split-Path -Parent $PSScriptRoot
$exe = Join-Path $project 'target\x86_64-pc-windows-msvc\release\sugardot-memory.exe'
if (-not (Test-Path -LiteralPath $exe)) { throw 'Build the Windows release with scripts\build.ps1 first.' }
$options = @('--port', $Port)
if ($DataDir) { $options += @('--data-dir', $DataDir) }
if ($Config) { $options += @('--config', $Config) }
if ($Open) { $options += '--open' }
& $exe @options
exit $LASTEXITCODE
