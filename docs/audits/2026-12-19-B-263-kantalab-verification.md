# B-263 検証記録: B-262 料理材料集め導線の KantaLab ショーケース反映

- **実施日**: 2026-12-19
- **状態**: **PASS**（CLOSED）
- **対象バッチ**: [B-263](../batches/B-263-KANTALAB-COOKING-GATHERING.md)（対象機能: [B-262](../batches/B-262-COOKING-GATHERING-FLOW.md)）
- **ブランチ**: `feat/b263-kantalab-cooking-gathering` → `main` 統合 **`710301d1`**（`b4b1e045` で最新 main 取り込み）
- **外部反映先**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（公開 URL: `https://knt5.com/progress/` / ローカル `127.0.0.1:8002`）

---

## 1. KantaLab 変更内容（Platform 4ファイル、git 管理外）

- `src/mc_live_hub/catalog/collector.py`
  - `_CURATED_BATCH_FEATURES` 先頭に `"B-262"`（`id="feat-cooking-ingredient-gathering-flow"`, `play="life"`, `stage="テスト公開中"`, `stage_class="is-blue"`）を追加。タイトル・要約・詳細・specs で種ショップ（全12作物の種100C/個・マロン解放後・上限なし・種のみ販売・既存ドロップ不変）、マロンのデイリー食材依頼（1日1件・02:00 JST更新・非作物36種から日替わり1種・前日回避・全プレイヤー共通・3個納品で250C＋おまかせ種1個・同日再納品不可・失敗時消費なし）、食材ガイド48件・`/cook guide [1-3]`・`/cook daily`・既存6タブ維持・サブビュー導線を公開安全な日本語で記述。
  - `_CURATED_BATCH_DATES["B-262"]="2026-12-19"`、`_CURATED_BATCH_COMMANDS["B-262"]=("/cook","/shop","/kasegi","/menu")`。
  - `_CURATED_BATCH_SHOT_SPECS["B-262"]` は既存の実クライアント撮影画像2枚（`docs/audits/2026-12-13-B-247-evidence-shots/09-ui-cooking-shop.png`・`08-ui-classic-40-dex.png`）と「（既存画面）。今回のアップデートで…」キャプションを登録。生ライブ検証チャット画像2枚は監査証跡（`docs/audits/2026-12-19-B-262-evidence-shots/`）として非公開保持。
  - `_COMMAND_JA_GLOSSARY["/cook"]`: desc（183文字、200文字上限内）へ種ショップ100C・マロン解放後・デイリー依頼250C＋おまかせ種・`/cook guide 1〜3` を追記。usage を `/cook [dex|ai|chef|studio|shop|rank|feast|recipes|guide [1-3]|daily|toggle|art|classic|help]` に更新。
  - `_collect_rates`: `has_cooking_gathering = _has_batch("B-262*.md")` を追加し early-return 条件へ反映。`rate-cooking-seed-shop`（全12種100C/個・上限なし）と `rate-cooking-daily-request`（1日1件・02:00 JST・3個で250C＋おまかせ種1個）を追加。
- `src/mc_live_hub/services/ai_search.py`
  - グルメ料理グループを `_GOURMET_COOKING_SYNONYMS`、経済/ショップグループを `_SHOP_ECONOMY_SYNONYMS`、B-262固有語のみの `_B262_COOKING_GATHERING_SYNONYMS` に分離。
  - 汎用語（デイリー/食材/入手先/材料集め等）はグループから排除。B-262固有語一致時は旧グルメ料理・経済/ショップグループの展開をスキップし、固有語検索で新機能が1位になるよう調整。
  - ひらがな正規化: たね→作物の種・種ショップ、でいりー→デイリー、でいりーいらい→デイリー食材依頼、しょくざい→食材、しょくざいがいど→食材ガイド・入手先、にゅうしゅさき→入手先、まろんいらい→マロン依頼等。
- `tests/test_collector.py`
  - `len(_CURATED_BATCH_FEATURES)==62` 連動更新、B-246 `/cook` usage 期待値更新。
  - 新規 `test_collector_b262_cooking_gathering_curated_and_shots`: 期待パス・キャプションをハードコードして `_CURATED_BATCH_SHOT_SPECS["B-262"]` と完全一致検証。機能本文・コマンド・2レートカード・2メディア配信（HTTP 200 / `image/png` / `nosniff` / バイト一致）・公開安全を検証。
- `tests/test_ai_search.py`
  - `from pathlib import Path` 追加。
  - 新規 `test_ai_search_cooking_gathering_synonyms_match_and_stay_public_safe`: B-262/B-246 両機能在席カタログで13クエリ中11の固有クエリが1位、公開安全・禁止語なしを検証。
  - 新規 `test_ai_search_generic_queries_do_not_expand_cooking_group`: 汎用クエリ（デイリーお題/金床の入手先/ポーションの材料集め/デイリー/でいりー/食材/種/入手先）で料理グループ非展開、固有クエリでB-262グループ展開、種ショップ/マロン依頼で経済グループ非展開を検証。
- `web/lab.js`: 変更なし（features API 順表示、静止画のためアニメーション一覧用 `SHOWCASE_MEDIA_FEATURE_IDS` 対象外）。`node --check lab.js` PASS。
- 編集前バックアップ: `%LOCALAPPDATA%\Temp\opencode\b263-kantalab-backup\` に Platform 4ファイルを退避（ロールバック可能）。

## 2. 単体テスト・静的検証

- `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider`（`PYTHONDONTWRITEBYTECODE=1`）: **234 passed**（failures/errors/skipped 0）
  - 内訳確認: `tests/test_collector.py` **51 passed**、`tests/test_ai_search.py` **64 passed**
- `node --check src/mc_live_hub/web/lab.js`: exit 0
- 実カタログ検索プローブ（13固有クエリ）: 全13件で `feat-cooking-ingredient-gathering-flow` が1位。汎用クエリ（デイリーお題/金床の入手先/ポーションの材料集め/デイリー/食材/種）は料理グループ非展開を確認。

## 3. ライブ API・メディア・ブラウザ E2E（統合前・worktree 参照）

- **単独サービス起動**: `mc-live-hub`（`127.0.0.1:8002`）のみを起動／再起動。cloudflared 既存プロセス（PID 16700）は不変。他 Platform サービス（`:8000`/`:8001`/`:8003`/`:8780`/discord）は元々停止中で未操作。`.env` は変更せず、検証中のみプロセス環境の `MC_REPO_PATH` を B-263 worktree へ一時上書き（`e2e-result.json` に `repoMode: "worktree-override"` を記録）。
- **公開／ローカル `/api/lab/catalog`**: HTTP 200、`features[0].id=="feat-cooking-ingredient-gathering-flow"`、`features[0].implemented_date=="2026-12-19"`、`screenshots=2`（`kind=image`×2）、`related_commands=["/cook","/shop","/kasegi","/menu"]`。`/cook` desc/usage・2レートカード確認。
- **公開メディア2枚**: 全件 HTTP 200、`content-type: image/png`、`x-content-type-options: nosniff`。
  - `09-ui-cooking-shop.png`: 227,655 B / SHA-256 `D2E55CF0FA2EC1AF212490D5B8B59D77616C6E56F20E43C8498E6A8EA23D6744`
  - `08-ui-classic-40-dex.png`: 226,629 B / SHA-256 `3B1F3D6150286062894E4DD7647121E018E44A2953715A8D239CFC024F6C5878`
- **`POST /api/lab/ai-search`**（ローカル／公開、8クエリ）: 全件 HTTP 200・`no_match=false`、B-262固有語（種ショップ/デイリー食材依頼/食材ガイド/おまかせ種/たね/でいりーいらい/しょくざいがいど）で `feat-cooking-ingredient-gathering-flow` が1位。デイリーお題は `/daily` が回答コマンド先頭で正答。
- **実 Chromium CDP E2E**（Chrome 159.0.8154.59、Desktop 1440×900 / Mobile 390×844）: **PASS（`ok:true`）**
  - コンソールエラー0・ページエラー0・HTTP≥400エラー0・失敗リクエスト0（うち `/favicon.ico` の502は停止中の site-hub 起因で KantaLab 対象外として `ignoredFaviconErrors` に分離記録）。
  - 先頭カード表示（60件表示・先頭）・2画像 1280×720 読込・詳細ドロワー（画像3要素・壊れ画像0）・ライトボックス1/2・2/2（各1280×720）・モバイル1列表示・横溢れ0px・APIスポットチェック一致。
  - 証跡: `docs/audits/2026-12-19-B-263-kantalab-shots/`（`kantalab-desktop-home.png` / `-feed.png` / `-drawer.png` / `-lightbox.png` / `-lightbox-2.png`、`kantalab-mobile-home.png` / `-feed.png`、`e2e-result.json`）。

## 4. 独立 Visual QA

- 初回（`gemini-4-neon-high`）: **FAIL** `P0=0/P1=2/P2=2/P3=2`。生ライブ検証チャット画像の未描画水色背景・ボット名・`fugu_coin` デバッグ行・生 hex `D4961C`・`入手先: 入手:` 二重表記を P1 指摘。
- 対応: 生ログ画像は監査証跡のみへ。公開メディアをクリーンな実クライアント既存料理UI画像2枚へ差し替え、「既存画面。今回のアップデートで…」キャプションで誤認防止。
- 再判定: **PASS** `P0=0/P1=0/P2=1/P3=2`（[Visual QA 記録](./2026-12-19-B-263-kantalab-visual-qa.md)）。
  - 残 P2: 公開画像は既存画面の流用で、新サブビュー／入手先表示そのものの実写ではない（ユーザー実機確認時の差し替え推奨・キャプションで既存画面明記済み）。
  - 残 P3: `¥` と `100C` の表記差、撮影スクロール位置。

## 5. 独立パトロール（Read-Only 4体＋再確認）

- 初回: Ember×3＋SubQ×1。P1=1（AI検索の汎用語による料理グループ過剰展開）・P2複数（テスト自己参照・検証順序・バックアップ等）を検出 → 修正。
- 再パトロール: 4体すべて **PASS（P0=0/P1=0）**。AI検索は汎用語非展開・固有13クエリ1位・経済グループ抑止を確認、collector テストはパス・キャプションのハードコード化を確認。
- 公開画像差し替え後の最終再確認: 4体すべて **PASS（P0=0/P1=0）**（詳細は [パトロール記録](./2026-12-19-B-263-kantalab-patrols.md)）。

## 6. 安全境界・残課題

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）、`distribution/client-installer/pins.json`、本番 DB/playerdata、`secrets/`、`ai-worker/`、`.env` の値・ゲーム本体コード（B-262 実装済みのまま）は未接触・非出力。
- ゲーム内 GUI の最終目視・手触り確認はユーザー担当（B-262 から継続）。新サブビュー画面のクリーンな実写が得られたら KantaLab 公開メディアを差し替えると訴求力向上（P2）。
- 生ライブ検証画像の `D4961C` は Mineflayer 側の色コード表示、`入手先: 入手:` は B-262 チャット文言の軽微な重複（公開メディアには不使用）。ゲーム本体は本バッチで変更していない。

## 7. `main` 統合後の最終再確認（通常 `.env`・main 参照）

- **統合**: `main` へ `710301d1`（`merge(B-263)`）で統合。最新 main（`e77bbf55` 時点）をブランチへ取り込み済み（`b4b1e045`）。
- **サービス**: worktree 上書きを解除し、通常 `.env`（`MC_REPO_PATH=C:\Users\12100f\Desktop\じさく`）で `mc-live-hub`（`127.0.0.1:8002`）を単独再起動。cloudflared 既存プロセス（PID 16700）・他 Platform サービスは不変。`.env` ファイルは未変更。
- **公開／ローカル API**:
  - `/api/lab/catalog`: HTTP 200、`catalog_version=v-6ba401c76a51a9d2`、`features[0].id=="feat-cooking-ingredient-gathering-flow"`、`screenshots=2`、`/cook` usage 更新・`rate-cooking-seed-shop` / `rate-cooking-daily-request` あり。
  - 公開メディア2枚: 各 HTTP 200・`image/png`・`nosniff`、SHA-256 `D2E55CF0…23D6744`（227,655 B）/ `3B1F3D61…4F6C5878`（226,629 B）でリポジトリ実体と一致。
  - `POST /api/lab/ai-search`（ローカル・公開、8クエリ）: 全件 HTTP 200・`no_match=false`、対象 feature が先頭（8/8）。「デイリーお題」は `/daily` が回答コマンド先頭で正答。
- **最終 E2E**: `docs/audits/2026-12-19-B-263-kantalab-shots/e2e-result.json` を `repoMode="main-env-after-merge"` で再取得し **`ok:true`**（Chrome 159.0.8154.59、Desktop 1440×900・Mobile 390×844、先頭カード、ドロワー、ライトボックス1/2・2/2、壊れ画像0、横溢れ0、コンソール／ページエラー0、`/favicon.ico` 502 のみ `ignoredFaviconErrors` に分離）。実画面スクリーンショットも最終状態へ更新。
- **片付け**: merge リース解放・レーン完了登録のうえ、worktree とローカルブランチを削除。サービスは通常設定で稼働継続（`mc-live-hub` のみ）。
