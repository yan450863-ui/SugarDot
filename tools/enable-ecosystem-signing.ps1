param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Toolchains = (Join-Path $PSScriptRoot '../../toolchains')
)

# Retain the existing entry point for companion build scripts.
& (Join-Path $PSScriptRoot 'enable-release-signing.ps1') -JavaHome $JavaHome -Toolchains $Toolchains
