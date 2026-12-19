@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
title Fugu mods 掃除
echo Fugu mods 掃除（古い jar の退避）
echo 対象は Fugu 専用プロファイル／専用フォルダだけです。他の Fabric プロファイルは選びません。
echo 追加 MOD は残します。古い Fugu / Fabric API の jar は削除せず mods\_removed へ退避します。
echo バニラの .minecraft\mods や install.properties は変更しません。
echo.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Install-FuguClient.ps1" -CleanOnly -SkipDesktopShortcut -SkipLauncherOpen
set ERR=%ERRORLEVEL%
echo.
if not "%ERR%"=="0" (
  echo 掃除に失敗しました。
  echo 画面に表示された理由とログの場所を確認してください。
  echo Minecraft / ランチャーが起動中なら完全に終了してから再実行してください。
  echo それでも直らない場合は、この画面の内容とログをホストへ送ってください。
)
pause
exit /b %ERR%
