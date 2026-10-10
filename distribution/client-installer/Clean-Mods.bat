@echo off
setlocal
cd /d "%~dp0"
title Fugu mods cleanup
echo Fugu mods cleanup
echo Extra / old jars in the Fugu folder are moved to mods\_removed
echo Default .minecraft extras (Sodium etc.) are left alone
echo.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Install-FuguClient.ps1" -CleanOnly -SkipDesktopShortcut -SkipLauncherOpen
set ERR=%ERRORLEVEL%
echo.
if not "%ERR%"=="0" (
  echo Cleanup failed.
  echo If Minecraft or the launcher would not close, quit both in Task Manager and retry.
)
pause
exit /b %ERR%
