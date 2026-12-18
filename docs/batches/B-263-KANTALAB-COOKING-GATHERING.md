# Batch B-263: 料理材料集め導線（B-262）の KantaLab ショーケース反映

- **状態**: `IN_PROGRESS`
- **作成日**: 2026-12-19
- **関連**: [B-262](./B-262-COOKING-GATHERING-FLOW.md) / [B-247](./B-247-KANTALAB-COOKING-SHOWCASE.md) / [B-249h](./B-249h-MOCAP-REAL-CLIENT-KANTALAB.md)
- **担当モジュール**: `docs`（計画・監査・証跡）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab。git 管理外のため直接反映）
- **作業ブランチ / worktree**: `feat/b263-kantalab-cooking-gathering` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b263-kantalab-cooking-gathering`
- **保護境界**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲーム本体コードは変更済み B-262 のまま触らない。

---

## 1. ゴール / 非ゴール

### ゴール
1. B-262 で追加した **料理材料集め導線**（全12作物の種ショップ 100C・マロン解放後／マロンのデイリー食材依頼 1日1件・02:00 JST更新・非作物36種から日替わり・3個納品で250C＋おまかせ種1個／食材ガイド48件・`/cook guide [1-3]`・`/cook daily`／既存6タブ内の入手先表示・サブビュー）を KantaLab の公開カタログへ **最上位のプレイヤー向けショーケース**として追加する。
2. 実機検証済みの B-262 ライブテスト証跡（`20261219-015026-slot-2-p33440-b260-cooking-gathering-shots` の2枚）を `docs/audits/2026-12-19-B-262-evidence-shots/` に保存し、KantaLab のスクリーンショットとして配信する。
3. `mc-live-hub` のカタログ／検索／コマンド／確率カード／テストを更新し、`pytest` 全件・`node --check lab.js`・独立パトロール・実ブラウザ E2E・公開 URL 検証を PASS させる。

### 非ゴール
- ゲーム側の数値・機能・コード・リソースパック・本番サーバー・`pins.json` の変更。
- B-262 以外の未反映バッチ（B-255 等）の KantaLab 反映。
- 新しいアニメーション WebP の生成（今回の証跡は静止画2枚のため `web/lab.js` のアニメーション一覧用 `SHOWCASE_MEDIA_FEATURE_IDS` は変更しない）。

---

## 2. 実装設計（外部 `Platform/services/mc-live-hub`）

### 2-1. 証跡メディア（じさくリポジトリ）
- `docs/audits/2026-12-19-B-262-evidence-shots/` を新設し、実機ライブ検証の最新成功ランから次の2枚をコピー（内容は実ログと照合）:
  - `01-b262-daily-request-guide.png`（本日のマロン依頼案内ログ）
  - `02-b262-seed-purchase-and-daily-complete.png`（種100C購入＋依頼納品250C・おまかせ種1個の完了ログ）
- 出典は `distribution/spikes/evidence/live-test/20261219-015026-slot-2-p33440-b260-cooking-gathering-shots/`。改変・合成はせずバイト一致で保存し、SHA-256 を検証記録へ残す。

### 2-2. `src/mc_live_hub/catalog/collector.py`
- `_CURATED_BATCH_FEATURES` 先頭に `"B-262"`（`id="feat-cooking-ingredient-gathering-flow"`, `play="life"`, `stage="テスト公開中"`, `stage_class="is-blue"`）を追加。タイトル・要約・詳細・specs は一般プレイヤー向け日本語で、内部語（バッチID・モジュール名・`Companion`・`PDC`・DB・パス・ポート・モデル名等）を書かない。
- `_CURATED_BATCH_DATES["B-262"] = "2026-12-19"`。
- `_CURATED_BATCH_COMMANDS["B-262"] = ("/cook", "/shop", "/kasegi", "/menu")`。
- `_CURATED_BATCH_SHOT_SPECS["B-262"]` に上記2枚＋正確なキャプションを登録。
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

1. 実装はサブエージェントへ委譲し、指揮官は検証・統合・報告を担当。
2. 独立 Read-Only パトロール 4 体（Muse Ember 1.1 Max ×3 ＋ SubQ Savant 1.4 ×1、観点分割）で **P0=0 / P1=0**。
3. `mc-live-hub`（`127.0.0.1:8002`）を他サービス・cloudflared を止めずに起動／再起動し、ローカル API と公開 `https://knt5.com/progress/` を検証:
   - `/api/lab/catalog`: `features[0].id == "feat-cooking-ingredient-gathering-flow"`、2スクリーンショット、`/cook` usage/desc、2確率カード。
   - 2メディア URL が HTTP 200・`image/png`・`nosniff`。
   - `/api/lab/ai-search`（または既存検索 API）で「種ショップ」「デイリー食材依頼」等が一致。
   - 実 Chromium E2E（Desktop/Mobile）: コンソールエラー0・壊れ画像0・横溢れ0、カード／詳細／ライトボックス表示確認。
4. 証跡スクリーンショット2枚と KantaLab 実画面の独立 Visual QA（画像入力対応モデル）で P0=0 / P1=0。ゲーム内 GUI の最終目視・手触りは従来どおりユーザー確認事項として残す。
5. 計画書を `CLOSED` 化し、検証記録（`docs/audits/2026-12-19-B-263-*.md`）を作成。`main` へ安全にマージし、worktree／ブランチ／レーンを片付ける。

---

## 4. 完了条件
- [ ] KantaLab コード・テスト更新、`pytest` 全件 PASS、`node --check lab.js` PASS
- [ ] 独立パトロール 4 体 PASS（P0=0 / P1=0）
- [ ] ローカル／公開 API・メディア・実ブラウザ E2E PASS、中央サービス無停止確認
- [ ] Visual QA PASS（P0=0 / P1=0）、ユーザー実機確認は残事項として明記
- [ ] 検証記録・計画書 CLOSED・`main` 統合・worktree 片付け
