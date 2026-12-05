@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0distribution\scripts\start-all.ps1" %*
set "RC=%ERRORLEVEL%"

echo.
pause
exit /b %RC%
