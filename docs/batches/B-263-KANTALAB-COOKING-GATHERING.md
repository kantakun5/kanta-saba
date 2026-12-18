# Batch B-263: 料理材料集め導線（B-262）の KantaLab ショーケース反映

- **状態**: `CLOSED`（PASS・2026-12-19）
- **作成日**: 2026-12-19
- **関連**: [B-262](./B-262-COOKING-GATHERING-FLOW.md) / [B-247](./B-247-KANTALAB-COOKING-SHOWCASE.md) / [B-249h](./B-249h-MOCAP-REAL-CLIENT-KANTALAB.md)
- **担当モジュール**: `docs`（計画・監査・証跡）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab。git 管理外のため直接反映）
- **作業ブランチ / worktree**: `feat/b263-kantalab-cooking-gathering` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b263-kantalab-cooking-gathering`
- **保護境界**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲーム本体コードは変更済み B-262 のまま触らない。

---

## 1. ゴール / 非ゴール

### ゴール
1. B-262 で追加した **料理材料集め導線**（全12作物の種ショップ 100C・マロン解放後／マロンのデイリー食材依頼 1日1件・02:00 JST更新・非作物36種から日替わり・3個納品で250C＋おまかせ種1個／食材ガイド48件・`/cook guide [1-3]`・`/cook daily`／既存6タブ内の入手先表示・サブビュー）を KantaLab の公開カタログへ **最上位のプレイヤー向けショーケース**として追加する。
2. 実機検証済みの B-262 ライブテスト証跡（`20261219-015026-slot-2-p33440-b260-cooking-gathering-shots` の2枚）を `docs/audits/2026-12-19-B-262-evidence-shots/` に監査証跡として保存する。生ログ画像はボット名・デバッグ行・未描画背景を含み公開ショーケースに不適切なため、KantaLab の公開メディアには既存のクリーンな実クライアント料理 UI 画像（B-247 撮影の `09-ui-cooking-shop.png` / `08-ui-classic-40-dex.png`）を使い、「既存画面＋今回の追加点」と正確にキャプション付けする。
3. `mc-live-hub` のカタログ／検索／コマンド／確率カード／テストを更新し、`pytest` 全件・`node --check lab.js`・独立パトロール・実ブラウザ E2E・公開 URL 検証を PASS させる。

### 非ゴール
- ゲーム側の数値・機能・コード・リソースパック・本番サーバー・`pins.json` の変更。
- B-262 以外の未反映バッチ（B-255 等）の KantaLab 反映。
- 新しいアニメーション WebP の生成（今回の証跡は静止画2枚のため `web/lab.js` のアニメーション一覧用 `SHOWCASE_MEDIA_FEATURE_IDS` は変更しない）。

---

## 2. 実装設計（外部 `Platform/services/mc-live-hub`）

### 2-1. 監査証跡メディア（じさくリポジトリ）
- `docs/audits/2026-12-19-B-262-evidence-shots/` を新設し、実機ライブ検証の最新成功ランから次の2枚をコピー（内容は実ログと照合）:
  - `01-b262-daily-request-guide.png`（本日のマロン依頼案内ログ）
  - `02-b262-seed-purchase-and-daily-complete.png`（種100C購入＋依頼納品250C・おまかせ種1個の完了ログ）
- 出典は `distribution/spikes/evidence/live-test/20261219-015026-slot-2-p33440-b260-cooking-gathering-shots/`。改変・合成はせずバイト一致で保存し、出典・SHA-256 を同フォルダの `README.md` と検証記録へ残す。
- 生ログ画像はボット名・残高デバッグ行・未描画背景（水色ボイド）・生hex色コードを含むため、独立 Visual QA の P1 指摘を受け **KantaLab 公開メディアからは外す**（監査証跡としてのみ保持）。
- 注: KantaLab の `MC_REPO_PATH` は main チェックアウトを指すため、証跡画像を KantaLab が解決するのは `main` 統合後。公開メディアは既存リポジトリ内の実クライアント撮影 `docs/audits/2026-12-13-B-247-evidence-shots/09-ui-cooking-shop.png` と `08-ui-classic-40-dex.png` を、既存画面であることを明記したキャプションで使用する（統合前は feature 本体・コマンド・確率カードを先に確認し、統合後にメディア URL・ブラウザ E2E を最終確認する）。
- 実装前の Platform 4ファイル（`collector.py` / `ai_search.py` / `test_collector.py` / `test_ai_search.py`）は `%LOCALAPPDATA%\Temp\opencode\b263-kantalab-backup\` へ退避済み（ロールバックは同バックアップで復元）。

### 2-2. `src/mc_live_hub/catalog/collector.py`
- `_CURATED_BATCH_FEATURES` 先頭に `"B-262"`（`id="feat-cooking-ingredient-gathering-flow"`, `play="life"`, `stage="テスト公開中"`, `stage_class="is-blue"`）を追加。タイトル・要約・詳細・specs は一般プレイヤー向け日本語で、内部語（バッチID・モジュール名・`Companion`・`PDC`・DB・パス・ポート・モデル名等）を書かない。
- `_CURATED_BATCH_DATES["B-262"] = "2026-12-19"`。
- `_CURATED_BATCH_COMMANDS["B-262"] = ("/cook", "/shop", "/kasegi", "/menu")`。
- `_CURATED_BATCH_SHOT_SPECS["B-262"]` にクリーンな実クライアント既存 UI 画像2枚（`docs/audits/2026-12-13-B-247-evidence-shots/09-ui-cooking-shop.png` と `08-ui-classic-40-dex.png`）＋「既存画面。今回のアップデートで…」と追加点を正確に示すキャプションを登録（生ログ画像は監査証跡のみ）。
- `_COMMAND_JA_GLOSSARY["/cook"]` の説明へ種ショップ100C・マロン解放後・デイリー依頼250C＋おまかせ種・`/cook guide 1〜3` を追記し、usage に `guide`・`daily` を追加（200文字上限内）。
- `_collect_rates` に `has_cooking_gathering = _has_batch("B-262*.md")` を追加（early-return 条件にも反映）し、以下2カードを追加:
  - `rate-cooking-seed-shop`: 全12作物種 100C/個・マロン解放後・購入上限なし・種のみ販売・既存ドロップ不変。
  - `rate-cooking-daily-request`: 1日1件・02:00 JST更新・非作物36種から日替わり・3個納品で250C＋おまかせ種1個・同日再納品不可。

### 2-3. `src/mc_live_hub/services/ai_search.py`
- 料理シノニムグループへ `種ショップ` / `作物の種` / `種` / `デイリー食材依頼` / `デイリー` / `おまかせ種` / `食材ガイド` / `入手先` / `/cook guide` / `/cook daily` 等を追加。
- ひらがな正規化へ `たね`（種・種ショップ）、`でいりー`（デイリー・デイリー食材依頼）、`しょくざいがいど`（食材ガイド）、`にゅうしゅさき`（入手先）等を追加。
- 既存の禁止語・公開安全テストを維持。

### 2-4. `web/lab.js`
- 変更なし（最上位表示は API の features 順で反映）。`node --check lab.js` は回帰確認として実行。

### 2-5. テスト
- `tests/test_collector.py`:
  - `len(_CURATED_BATCH_FEATURES) == 62` へ更新。
  - 既存 B-246 の `/cook` usage 期待値を新 usage（`guide`・`daily` 入り）へ更新。
  - 新規 `test_collector_b262_cooking_gathering_curated_and_shots`: B-262 バッチのみの一時リポジトリで `features[0]`、日付、キー文言、関連コマンド、2枚の画像配信（HTTP 200・`image/png`・`nosniff`）、2確率カード、公開安全（禁止語・内部語・ポート）を検証。
- `tests/test_ai_search.py`:
  - 新規 `test_ai_search_cooking_gathering_synonyms_match_and_stay_public_safe`: B-262 カタログで「種ショップ」「デイリー食材依頼」「食材ガイド」「おまかせ種」「たね」「でいりー」「しょくざいがいど」「/cook daily」等が `feat-cooking-ingredient-gathering-flow` に一致し、公開安全違反ゼロを検証。
- 実行: `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q`（全件）／`node --check lab.js`。

---

## 3. 検証・公開反映ゲート

1. 実装はサブエージェントへ委譲し、指揮官は検証・統合・報告を担当。Platform 変更前のバックアップを temp に取得済み。
2. 独立 Read-Only パトロール 4 体（Muse Ember 1.1 Max ×3 ＋ SubQ Savant 1.4 ×1、観点分割）で **P0=0 / P1=0**（指摘は修正して再確認）。
3. `mc-live-hub`（`127.0.0.1:8002`）を他サービス・cloudflared を止めずに単独起動／再起動（PID とコマンドラインを確認して mc-live-hub のみ操作）し、検証:
   - 統合前（検証中は `MC_REPO_PATH` を B-263 worktree へ一時上書き）: ローカル／公開 `/api/lab/catalog` で `features[0].id == "feat-cooking-ingredient-gathering-flow"`、`/cook` usage/desc、2確率カード、公開安全、AI 検索API、2メディア URL（HTTP 200・`image/png`・`nosniff`・SHA-256 一致）、実 Chromium E2E（Desktop 1440×900 / Mobile 390×844、コンソールエラー0・壊れ画像0・横溢れ0、カード／詳細／ライトボックス1/2・2/2）を確認。
   - `main` 統合後: 上書きを解除して通常 `.env`（main 参照）で再起動し、公開カタログの2メディア・HTTP 200・E2E を最終再確認する。`.env` ファイル自体は変更しておらず、プロセス環境のみの上書き。統合を中止した場合も必ず上書きなしで再起動して元の状態へ戻す。
4. 証跡・KantaLab 実画面の独立 Visual QA（画像入力対応モデル）。初回は生ログ画像の品質で P1=2 → 公開メディアを既存の実クライアント料理UI画像（既存画面とキャプション明記）へ差し替え、再判定 **PASS（P0=0 / P1=0 / P2=1 / P3=2）**。新サブビュー画面そのものの実写差し替えはユーザー実機確認時の改善候補（P2）として残す。ゲーム内 GUI の最終目視・手触りは従来どおりユーザー確認事項として残す。
5. 計画書を `CLOSED` 化し、検証記録（`docs/audits/2026-12-19-B-263-*.md`）を作成。`main` へ安全にマージし、worktree／ブランチ／レーンを片付ける。

---

## 4. 完了条件
- [x] KantaLab コード・テスト更新、`pytest` 全件 PASS（234件）、`node --check lab.js` PASS
- [x] 独立パトロール 4 体 PASS（P0=0 / P1=0、初回指摘修正後の再確認・最終再確認とも）
- [x] ローカル／公開 API・メディア・実ブラウザ E2E PASS、cloudflared・他 Platform サービス無変更確認（main統合後の通常環境再確認を検証記録へ追記）
- [x] Visual QA PASS（P0=0 / P1=0、初回 P1 を受け公開メディア差し替え後再判定）、ユーザー実機確認は残事項として明記
- [x] 検証記録・計画書 CLOSED・`main` 統合・worktree 片付け
