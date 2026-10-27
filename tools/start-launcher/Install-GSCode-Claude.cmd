@echo off
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0windows\Install-GSCode.ps1" -Client claude
if errorlevel 1 pause
