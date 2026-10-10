@echo off
setlocal
set "PS=%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe"
"%PS%" -NoProfile -ExecutionPolicy Bypass -NoLogo -File "%~dp0scripts\start-knt5.ps1"
if errorlevel 1 (
  echo Failed.
  pause
)