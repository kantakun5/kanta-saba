# ルート直下の隔離

状態: **CLOSED**（2026-09-10）

根拠: `castle_project/docs/MAP.md` §4.6 / §5.5、分類は `docs/NEXT_ACTIONS.md` §4

## ゴール

- ルートの `tmp_*` `migrate_*` `add_*` `fix_*` `patch_*` `test_*` と JSON / メモ / 補助 HTML を、削除せず `scripts/` と `archive/` へ移す
- 実行前に現行コードからの参照を検索する
- アップロード済み `static/kanta_cloud` は触らない

## 非ゴール

- Alembic、DB の ALTER 実行、ファイル削除
- 認証・Bot・HTTP・フロントの変更
- 起動中プロセスの再起動

## ロックした判断

- 分類は NEXT_ACTIONS §4 に従う
  - `scripts/migrations/` — `migrate*` `add_*` `fix_*`
  - `scripts/checks/` — `check_db_state.py` `test_risk_fixes.py` `test_sessions_api.py`
  - `archive/manual-tests/` — `test_blood.py` `test_relation.py` `test_kimi.py` `test_groq.py`
  - `archive/tmp/` — `tmp_*`、JSON ダンプ、メモ、補助 HTML、`patch_discord_bot.py`、`cookies.txt`
- ルートに残す: `main.py`、`requirements.txt`、`.env*`、`credentials.json`、`token.json`、`crawl_state.json`（Bot が読む）、既存 `scripts/*.ps1`
- `db` を import するスクリプトだけ、リポジトリルートを `sys.path` / cwd にする。中身の ALTER は変えない
- 史料 June/July 文書は消さない。正本は MAP

## 手順

1. ルート候補を列挙し、現行コードの参照を検索する
2. 上の分類へ移す
3. `python scripts/checks/test_risk_fixes.py` がルートから通ることを確認する
4. MAP §2.5 / §4.6 を更新する

## 完了条件

- [x] ルート直下に `tmp_*` `add_*.py` `migrate_*.py` `test_*.py` とセッション JSON ダンプが無い
- [x] `crawl_state.json` と Drive 認証ファイルがルートに残る
- [x] `static/kanta_cloud` を動かしていない
- [x] `test_risk_fixes` が新しい置き場から通る
- [x] MAP / STATUS を更新

2026-09-10: 現行コードからの参照は無し。`scripts/_chdir_repo.py` でルートに戻してから checks / migrations を実行する。空の `board_page.html` も `archive/tmp` へ。`test_castle.db` と `crawl_state.json` はルートのまま。

## 実装チャットへの依頼文

MAP のルート直下の隔離をやれ。削除するな。`scripts/` と `archive/` へ移せ。参照を先に検索しろ。`static/kanta_cloud` と `crawl_state.json` は触るな。
