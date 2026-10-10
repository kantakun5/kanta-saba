# 死んだ入口とミニゲームを落とす

状態: **CLOSED**（2026-09-07）

## ゴール

- 入口が死んでいる機能を消す（監視ゲージとローカル GPU 以外）
- Discord ミニゲームと独り言を消す
- 分析・バックアップのボタンを消す。バックアップ処理自体は自動のまま残す

## 非ゴール

- コイン残高・`!balance`（マイクラ連携用に残す）
- 5回ごとの記憶学習、`!analyze_profile`（Discord コマンド）
- 監視タスク / `/api/ai/local-status`
- かんたクラウドの upload / download
- ゲージやローカル GPU を本格化すること（将来）

## ロックした判断

- Discord コマンドはサイトに出さない。サイトから消すのは死んだ UI と手動バックアップ API
- `User.coins` は残す。スロット・コイントス・ダイスだけ消す
- `maybe_backup_session` と `run_session_backup_task` は残す。`POST .../backup` はボタン用なので消す
- クラウドのファイル解析 UI と `analyze_file_with_ai` は入口が死んでいるので消す。結果を出す info API は作らない

## 手順

1. `speech_to_text.py`、`portal.html`、`portal_sites.json`、portal API を削除
2. クラウド画面の解析・文字起こしブロックとポーリングを削除
3. ミニゲーム・`!awake`/`!sleep`・`idle_mumble_task` を Bot から削除
4. 手動バックアップ API を削除
5. MAP を更新

## 完了条件

- [x] ポータルと文字起こしファイルが無い
- [x] `!slots` / `!coinflip` / `!dice` / `!awake` が無い
- [x] `POST /api/sessions/{t}/backup` が無い
- [x] 自動バックアップ呼び出しが残っている
- [x] MAP / STATUS を更新

2026-09-07: 死んだ入口（portal、Whisper パイプライン、クラウド解析 UI、手動 backup API）と Discord ミニゲーム・独り言を削除。ゲージ計測・ローカル GPU・`User.coins`・自動 Drive バックアップは残した。

## 実装チャットへの依頼文

死んだ入口を消せ。ゲージとローカル GPU は残す。ミニゲームと独り言は消す。バックアップは自動だけ残す。
