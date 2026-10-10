# knt5.com 統合と Notion 作り直し

状態: **CLOSED**（2026-09-05）

## ゴール

- 要塞サイトの内容欠陥を、ユーザーが選んだ方針で直す
- `DESIGN (1).md`（Notion）で公開面とアプリ面の見た目を1から組み直す
- いまあるサイトを **knt5.com** に載せる

## 非ゴール

- Minecraft コマンド名・数値・確率の変更
- Paper / プラグイン
- Notion ロゴ・キャラクターマーク・英語コピーの移植
- かんたクラウドの字幕翻訳 API 実装
- プレイヤー DB

## ロックした判断（ユーザー選択 2026-09-05）

1. **呼称:** 画面上は **knt5.com**。要塞 / 最強もりもり(仮) / Kanta Portal / 影武者 / 深淵 は外す。ゲーム内コマンド `/fugu` はそのまま。
2. **かんたクラウド:** 翻訳 UI を外す。アップロードとダウンロードは残す。ポータルから開ける。
3. **監視画面:** ポータル（`/app`）に1本化。`/dashboard` と `/control-panel` は閉じる。
4. **URL:** `/` = 公開ハブ、`/fugu` = Minecraft 案内、`/app` = 旧要塞アプリ。`/client` と `/downloads` は現状維持。
5. **見た目:** 一次参照は Downloads の Notion DESIGN.md。キャンバス `#f6f5f4`、カード白・12px・影なし、主ボタン `#0075de` のみ。日本語は IBM Plex Sans JP。
6. **公開ハブに自宅の CPU/VRAM は出さない**（計測は `/app` のみ）。

## 手順

1. 公開静的サイト: ハブ新設、案内を `/fugu` へ、スロットも同じ。旧 `#install` はハブから `/fugu#install` へ。
2. Cloudflare ingress: `/app` `/api` `/auth` `/ws` `/static` `/board` `/session` `/kanta-cloud` を FastAPI (8000)、それ以外を静的 (8780)。
3. FastAPI: `/app` `/app/board` `/app/cloud`。旧パスはリダイレクト。翻訳 UI 削除。
4. インストーラー `pageUrl` を `https://www.knt5.com/fugu#install` に更新。
5. ブラウザでハブ・案内・スロット・狭い幅を確認。

## 完了条件

- [x] `/` が knt5.com ハブ（Notion）
- [x] `/fugu` が案内。数字・コマンドは元のまま
- [x] `/app` が旧要塞。ダッシュボード2つは閉じている（コード。公開反映は FastAPI 8000 + cloudflared 再起動）
- [x] かんたクラウドに翻訳 UI がない
- [x] `/client/latest.json` と `/downloads` が従来どおり届く

## 公開時にやること

デスクトップの **`knt5.comを開く.bat`** をダブルクリックする。詳細は [SITE-KNT5-LAUNCH.md](SITE-KNT5-LAUNCH.md)。

## 実装チャットへの依頼文

SITE-KNT5-UNIFY は CLOSED。数値と `/fugu` コマンドは変えない。
