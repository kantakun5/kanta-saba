@echo off
setlocal
cd /d "%~dp0"
title Fugu client setup
echo Fugu client setup
echo.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Install-FuguClient.ps1"
set ERR=%ERRORLEVEL%
echo.
if not "%ERR%"=="0" (
  echo Install failed.
  echo If Minecraft or the launcher would not close, quit both in Task Manager and retry.
  echo Otherwise send this window text to the server host.
)
pause
exit /b %ERR%
