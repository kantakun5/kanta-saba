@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0"
title Fugu Beta クライアント導入
echo Fugu Beta クライアント導入
echo 専用プロファイル「Fugu Beta」（メモリ 6GB）だけに β版 MOD と設定を入れます。
echo バニラ環境・本番「Fugu」・既存の個人 Fabric 環境は変更しません。
echo 起動中の Minecraft / ランチャーは、内容を確認してから終了します。
echo 追加 MOD は残し、βパック管理対象の古い jar のみ退避します。
echo.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Install-FuguBetaClient.ps1"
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
