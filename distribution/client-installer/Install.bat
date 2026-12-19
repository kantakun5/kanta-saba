@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
title Fugu クライアント導入
echo Fugu クライアント導入
echo 起動中の Minecraft / ランチャーは、内容を確認してから終了します。
echo 追加 MOD は残し、古い Fugu / Fabric API の jar のみ退避します。
echo.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Install-FuguClient.ps1"
set ERR=%ERRORLEVEL%
echo.
if not "%ERR%"=="0" (
  echo 導入に失敗しました。
  echo 画面に表示された理由とログの場所を確認してください。
  echo Minecraft / ランチャーが起動中なら完全に終了してから再実行してください。
  echo それでも直らない場合は、この画面の内容とログをホストへ送ってください。
)
pause
exit /b %ERR%
