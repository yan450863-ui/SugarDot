@echo off
setlocal
if exist "%~dp0sugardot-memory.exe" (
    "%~dp0sugardot-memory.exe" --open %*
) else if exist "%~dp0target\x86_64-pc-windows-msvc\release\sugardot-memory.exe" (
    "%~dp0target\x86_64-pc-windows-msvc\release\sugardot-memory.exe" --open %*
) else (
    echo Build SugarDot Memory with scripts\build.ps1 first.
    pause
    exit /b 1
)
if errorlevel 1 pause
