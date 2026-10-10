# knt5.com ワンタップ起動

状態: **CLOSED**（2026-09-05）

## ゴール

- 全部落としたあと、サイトをワンタップで起動してブラウザで開ける
- 再起動の手順をそのバッチに載せる

## 非ゴール

- Minecraft 本体 / playit
- トンネル設定の作り直し
- FastAPI の機能追加

## ロックした判断

- 起動するものは 8780（ハブ）・8000（アプリ）・cloudflared の3つ
- FastAPI 側の cloudflared は起動しない
- デスクトップに `knt5.comを開く.bat` を置く
- 中身の正本は `distribution/patchnotes-site/scripts/start-knt5.ps1`

## 手順

1. `start-knt5.ps1` を書く（既に動いていればスキップ）
2. デスクトップとサイトフォルダに `.bat` を置く
3. STATUS を更新する

## 完了条件

- [x] デスクトップの bat をダブルクリックすると、サービスが起きてブラウザが開く

cloudflared の窓は最小化されていて見つかりにくい。探す必要はない。

- 全部起こす: デスクトップの `knt5-open.bat`（中身は英数字だけ。`knt5.comを開く.bat` からも呼ぶ）
- トンネルだけ: デスクトップの `トンネルを再起動.bat`

## 実装チャットへの依頼文

SITE-KNT5-LAUNCH は CLOSED。起動はデスクトップの `knt5.comを開く.bat`。
