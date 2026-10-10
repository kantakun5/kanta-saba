# knt5.com に進捗を載せる

状態: **CLOSED**（2026-09-05）

## ゴール

- `Desktop/sintyoku` を knt5.com のハブから開ける
- ハブの「確率 / スロット」カードを外し、進捗に差し替える

## 非ゴール

- スロット本文 `/fugu/slot.html` の削除（案内からのリンクは残す）
- Minecraft のガチャ数値の変更
- 進捗ボードの中身の作り直し
- 認証の追加

## ロックした判断

- URL は `/progress`。FastAPI の `/api` とぶつからない
- 待ち受けはこれまでどおり `127.0.0.1:3847`。トンネル経由で公開する
- ハブの見た目は既存の Notion ゲートカードのまま
- ワンタップ起動に進捗サーバを足す

## 手順

1. sintyoku を `/progress` で返す
2. Cloudflare で `/progress` を 3847 へ
3. ハブカードを差し替え、ナビに進捗を足す
4. `start-knt5.ps1` で 3847 を起こす

## 完了条件

- [x] ハブにスロットカードがない
- [x] ハブに進捗カードがある
- [x] `/progress` が sintyoku を出す

## 実装チャットへの依頼文

SITE-KNT5-PROGRESS は CLOSED。スロットの数字は変えない。公開には cloudflared の再起動がいる。
