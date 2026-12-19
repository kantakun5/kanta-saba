# B-272: Fugu TV 実機ビジュアルショーケース（B-234b 補遺）の KantaLab 反映

- **状態**: 検証完了（独立パトロール 4 体・Visual QA PASS、ローカル／公開 API・11 メディア・AI 検索・実 Chromium E2E PASS。`main` は他セッション未コミット 5 件で dirty のため統合保留）
- **作成日**: 2026-12-19
- **関連**: [B-234b-TV-VISUAL-SHOWCASE.md](./B-234b-TV-VISUAL-SHOWCASE.md) / [B-234b-FUGU-TV-PAPER-PLUGIN.md](./B-234b-FUGU-TV-PAPER-PLUGIN.md) / [B-234b-2-FUGU-TV-WAVE2B-GENERAL-SALE.md](./B-234b-2-FUGU-TV-WAVE2B-GENERAL-SALE.md) / [B-263-KANTALAB-COOKING-GATHERING.md](./B-263-KANTALAB-COOKING-GATHERING.md) / [B-268-KANTALAB-VOICE-CHAT.md](./B-268-KANTALAB-VOICE-CHAT.md)
- **担当モジュール**: `docs`（計画・検証・監査記録）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab。git 管理外のため直接反映）
- **作業ブランチ / worktree**: `feat/b234b-tv-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b234b-tv-showcase`
- **保護境界**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲーム本体コード・既存リソースパック・`distribution/scripts` は変更しない。

---

## 1. ゴール / 非ゴール

### ゴール
1. B-234b 補遺で撮影・生成した **Fugu TV 実機ビジュアルショーケース**（`docs/audits/2026-12-19-B-234b-tv-showcase/` の静止画 6 枚＋派生拡大 1 枚＋Animated WebP 4 本）を、KantaLab（`Platform/services/mc-live-hub`・公開 `https://knt5.com/progress/`・ローカル `127.0.0.1:8002`）の公開カタログ先頭へ curated feature `feat-fugutv-three-size-showcase` として追加する。
2. `/tv` コマンドの公開説明・usage をプレイヤー向け日本語へ整理し、TV 3 サイズの価格・設置上限とショーケースの正直な注記（リックロールは製品の動画再生機能ではない）を rate カード 2 件として追加する。
3. AI 検索（`ai_search.py`）で TV 固有クエリ（Fugu TV / テレビ / リックロール / 1x1・3x2・4x3 / THEATER・WIDE・SMALL / シアター / ひらがな入力 等）が新機能へ一致し、既存検索（料理・ボイスメッセージ・Fugu Map・ジュークボックス等）を壊さないようシノニムグループとひらがな正規化を追加する。
4. テスト（`test_collector.py` / `test_ai_search.py`）を更新・追加し、`pytest` 全件 PASS・`node --check lab.js` PASS・独立パトロール 4 体（P0=0/P1=0）・実 Chromium E2E・公開 URL 検証・独立 Visual QA を PASS させる。

### 非ゴール
- ゲーム内コード・数値・設定・本番・`pins.json` の変更。
- 新しい画像・アニメーションの生成（既存の B-234b 補遺成果物をそのまま使う。コンタクトシート `.jpg` は KantaLab の許可拡張子外かつ派生資料のため公開メディアに含めない）。
- 既存他バッチ（B-261 / B-242 / B-239 / B-262 / B-253 等）の KantaLab 反映内容の削除・上書き。
- Platform の他サービス（cloudflared・site-hub・workspace-api 等）の起動・停止・変更。
- Wave 3 の動画再生機能の主張（本ショーケースは検証専用テクスチャによる描画）。

---

## 2. 実装設計（対象: `Platform/services/mc-live-hub`・git 管理外）

> 並行 KantaLab レーン（B-264 / B-267 / B-268）が同じ Platform ファイルを更新済み。編集前に必ず最新内容を読み、既存エントリ（B-261・B-242・B-253 等）を保持したまま最小差分を追加する。編集前バックアップは `%LOCALAPPDATA%\Temp\opencode\b272-kantalab-backup\` へ 5 ファイル退避する。

### 2-1. `src/mc_live_hub/catalog/collector.py`
- `_CURATED_BATCH_FEATURES` 先頭に `"B-234b"` を追加:
  - `id="feat-fugutv-three-size-showcase"`, `play="social"`, `stage="テスト公開中"`, `stage_class="is-blue"`。
  - タイトル・要約・詳細・specs は公開安全な日本語で、3 サイズ（1x1 SMALL 卓上ミニ 5,000C / 3x2 WIDE リビングワイド 15,000C / 4x3 THEATER WALL 壁掛け大画面 30,000C・1人合計3台）、実クライアント実画面 6 枚＋派生拡大 1 枚、自動ループアニメーション 4 本、`/tv`・`/menu`・`/shop` 導線、リックロールがショーケース専用テクスチャによるビジュアル確認用で製品の動画再生機能ではない旨を明記。
  - 内部語（`B-234b`・`fugu-tv`・`fugu_tv`・`Companion`・`ItemDisplay`・`RCON`・`Mixin`・`PDC`・`SQLite`・`ffmpeg`・`manifest`・`sha256` 等）を含めない。
- `_CURATED_BATCH_DATES["B-234b"] = "2026-12-19"`。
- `_CURATED_BATCH_COMMANDS["B-234b"] = ("/tv", "/menu", "/shop")`。
- `_CURATED_BATCH_SHOT_SPECS["B-234b"]`: 11 メディア（表示順を固定）
  1. `docs/audits/2026-12-19-B-234b-tv-showcase/01-showroom-rickroll.png`（ショールーム全景）
  2. `docs/audits/2026-12-19-B-234b-tv-showcase/02-theater-rickroll.png`（4x3 THEATER WALL 接写）
  3. `docs/audits/2026-12-19-B-234b-tv-showcase/03-wide-rickroll.png`（3x2 WIDE 接写）
  4. `docs/audits/2026-12-19-B-234b-tv-showcase/04-small-rickroll.png`（1x1 SMALL 接写）
  5. `docs/audits/2026-12-19-B-234b-tv-showcase/anim/01-rickroll-showroom.webp`（960×638・8fps・4.000秒・ループ）
  6. `docs/audits/2026-12-19-B-234b-tv-showcase/anim/02-rickroll-theater.webp`（同・3.625秒）
  7. `docs/audits/2026-12-19-B-234b-tv-showcase/anim/03-rickroll-wide.webp`（同・3.000秒）
  8. `docs/audits/2026-12-19-B-234b-tv-showcase/anim/04-rickroll-small.webp`（同・3.000秒）
  9. `docs/audits/2026-12-19-B-234b-tv-showcase/05-inventory-tv-items.png`（インベントリ＋TVアイテム3種）
  10. `docs/audits/2026-12-19-B-234b-tv-showcase/05b-inventory-tv-items-zoom.png`（派生 4 倍拡大・実機撮影ではない旨を明記）
  11. `docs/audits/2026-12-19-B-234b-tv-showcase/06-tv-command.png`（`/tv` ヘルプ応答＋HUD）
- `_COMMAND_JA_GLOSSARY["/tv"]`: `("social", "<近くのTVや指定TVの視聴・再生・シーク・速度・モード・キュー操作の説明>", "/tv <watch|unwatch|list|info|play|pause|resume|stop|seek|skip|rate|mode|queue|pickup>", [...])` を追加（desc 200 文字以内、`verify`/`admin` は player usage に含めない）。
- `_collect_rates`: `has_fugutv = _has_batch("B-234b*.md")` を追加して early-return 条件へ反映し、`rate-fugutv-three-sizes`（3 サイズ価格・1人合計3台）と `rate-fugutv-showcase`（静止画 7 枚＋アニメ 4 本・正直な注記）を追加。

### 2-2. `src/mc_live_hub/services/ai_search.py`
- `_FUGU_TV_SYNONYMS` グループを新設し `_SYNONYM_GROUPS` へ追加（`Fugu TV` / `ふぐTV` / `fugutv` / `テレビ` / `TV` / `リックロール` / `rickroll` / `ショールーム` / `1x1` / `3x2` / `4x3` / `シアター` / `テレビ台` / `テレビ家具` の 14 語。`SMALL` / `WIDE` / `THEATER` / `壁掛け` / `大画面` / `/tv` は汎用語誤爆防止のためグループから除外し、単独クエリは primary 一致で 1 位維持）。
- `_HIRAGANA_TO_CANONICAL` へ TV 用のひらがな正規化（`てれび` / `てれびだい` / `しあたー` / `りっくろーる` / `しょーるーむ` / `ふぐてぃーびー`）を追加。
- 他グループへの抑制フックは原則不要（TV 固有語は他グループに存在しない）が、既存検索の誤爆がないことをテストで確認する。負例（`/tvfoo` / `small shop` / `壁掛け絵文字` / `大画面の地図`）で TV が 1 位にならず TV グループ非展開であることも検証する。

### 2-3. `src/mc_live_hub/web/lab.js`
- 変更不要見込み（`animation` kind の WebP は自動的に「その他のモーション・動画」と feature ドロワーへ表示される）。`feature-thumb` は先頭の静止画 01 が使われ、`全11件` バッジが付く。`node --check` で構文確認する。必要が判明した場合のみ最小差分で対応。

### 2-4. テスト
- `tests/test_collector.py`:
  - `len(_CURATED_BATCH_FEATURES) == 66` → `67`、全 curated テストの件数・先頭順期待値を 67 と新 feature 先頭へ更新。
  - 新規 `test_collector_b234b_tv_showcase_curated_and_media`: 一時リポジトリ（B-234b 計画書＋`/tv`・`/menu`・`/shop` を宣言する plugin.yml＋11 ダミーメディア〔PNG / VP8X ANIM 付き WebP〕）で、feature 先頭・各フィールド・11 キャプション完全一致・kinds（image×4, animation×4, image×3）・関連コマンド・`/tv` glossary（desc 200 文字以内・verify/admin 非露出）・2 rate カード・11 メディア HTTP 200 / Content-Type / nosniff / バイト一致・公開安全（禁止語なし）を検証。
- `tests/test_ai_search.py`:
  - 新規 `test_ai_search_fugu_tv_synonyms_match_and_stay_public_safe`: 競合フィーチャを同居させたカタログで TV 正例 29 クエリが `feat-fugutv-three-size-showcase` に 1 位、禁止語 22 語・公開安全、既存回帰（ボイスメッセージ・ミニマップの完全一致、料理は TV 非先頭＋料理系上位）、汎用クエリ 9 件で TV グループ非展開、負例 4 件（`/tvfoo` は TV 非一致、`small shop`→traders・`壁掛け絵文字`→絵文字・`大画面の地図`→Fugu Map が 1 位）を検証。

---

## 3. 検証・公開反映ゲート

1. 実装は実装係（`meta/muse-ember-1.1#max`）へ委譲し、指揮官は検証・統合・報告を担当。
2. `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -B -m pytest -q -p no:cacheprovider`（`PYTHONDONTWRITEBYTECODE=1`）全件 PASS、`node --check src/mc_live_hub/web/lab.js` PASS。
3. `mc-live-hub`（`127.0.0.1:8002`）のみ単独再起動（`stop-platform.ps1 -Service mc-live-hub` → クライアント再起動。cloudflared PID 16700・他 Platform サービスは不変、`.env` 不変）。`main` 未統合のため検証中はプロセス環境の `MC_REPO_PATH` を本 worktree へ一時上書きし、終了後は通常 `.env`（main 参照）へ戻す（統合後は通常 `.env` で最終再確認する。main dirty 継続時は保留として記録）。
4. ローカル／公開 `https://knt5.com/progress/` の `/api/lab/catalog` で `feat-fugutv-three-size-showcase`（並行レーン B-257/B-230/B-269 合流後は 3 番目表示）・`screenshots=11`（image×7, animation×4）・`related_commands`・`/tv` 説明・2 rate カードを確認。11 メディア URL が HTTP 200・`image/png` / `image/webp`・`nosniff`・リポジトリ実体とバイト一致。`POST /api/lab/ai-search` で TV 固有クエリが 1 位。実 Chromium E2E（Desktop 1440×900 / Mobile 390×844）で TV カード・ドロワー 11 メディア・アニメーション再生要素・ライトボックス・横溢れ 0・壊れ画像 0・コンソールエラー 0 を確認（並行レーン追加により先頭順は変動するため feature は ID で探索し、TV カードの表示位置を記録）。
5. 独立 Read-Only パトロール 4 体（Muse Ember 1.1 Max ×3 ＋ SubQ Savant 1.4 ×1）で **P0=0 / P1=0**（指摘は修正・再確認）。独立 Visual QA（画像入力対応モデル）で E2E スクショ・TV メディアを目視し PASS。
6. 検証記録・パトロール記録・Visual QA 記録を作成し、計画書を `CLOSED` 化。`main` 統合後に `STATUS.md` / `NEXT-CONTEXT.md` 追記・通常 `.env` 最終再確認・worktree 片付けを行う（main が他セッションの未コミットファイルで dirty の間は保留として記録）。

---

## 4. 完了条件
- [x] Platform 5 ファイル（必要なら lab.js 含む）更新・バックアップ取得・他レーン変更保持
- [x] `pytest` 全件 PASS（最終合流状態 252 passed）・`node --check lab.js` PASS
- [x] `mc-live-hub` 単独再起動でローカル／公開 API・11 メディア・AI 検索・実 Chromium E2E PASS
- [x] 独立パトロール 4 体 PASS（P0=0 / P1=0）・独立 Visual QA PASS
- [x] 検証記録・パトロール記録・Visual QA 記録作成・計画書 検証完了化・コミット
- [ ] `main` 統合・`STATUS.md` / `NEXT-CONTEXT.md` 更新・通常 `.env` 最終確認（main dirty 5 件解消後）

---

## 5. 実績サマリ（2026-12-19・最終合流スナップショット）

- 実装: Platform 4 ファイル（`collector.py` / `ai_search.py` / `test_collector.py` / `test_ai_search.py`）更新。`lab.js` は並行 B-269 の 1 ID 追加のみ、`lab.css` 不変。編集前バックアップ `%LOCALAPPDATA%\Temp\opencode\b272-kantalab-backup\`。
- 並行レーン合流後の Platform 状態: curated **70 キー**（先頭 `B-257, B-230, B-269, B-234b, B-261, B-242, B-239, B-262, B-253…`）。B-267/B-269/B-257/B-230 の変更を保持。
- テスト: `pytest` 全件 **252 passed**（73.17 秒・UTF-8 ログ）・`node --check lab.js` exit 0。
- 公開／ローカル確認（`MC_REPO_PATH` を本 worktree へ一時上書き・`.env` 不変）: 点時 `catalog_version=v-9df349267a77702d`・`features=67`（curated 70 キー中、本 worktree に計画書が無い B-269/B-138/B-137 を除く）・TV feature は 3 番目（`featureIndex=2`）・`screenshots=11`（image×4, animation×4, image×3）・11 メディア HTTP 200/nosniff/バイト一致・AI 検索ローカル 5＋公開 3 クエリ全 1 位・E2E `ok=true`（全 subChecks true・エラー 0・アニメーション一覧 174 カード中 TV 4 本・横溢れ 0・壊れ画像 0）。
- 独立パトロール 4 体（Muse Ember 1.1 Max ×3＋SubQ Savant 1.4 Max ×1）: 初回指摘（検証陳腐化・汎用語誤爆・記録不整合）を修正し、最終再確認 **4 体すべて PASS（P0=0 / P1=0）**。独立 Visual QA（`gemini-4-neon-high`）: **PASS（P0=0 / P1=0 / P2=2 / P3=4）**（初回・最終再確認とも同一カウント・劣化なし）。
- `main` は他セッション未コミット 5 件で dirty のため統合保留。詳細 [検証記録](../audits/2026-12-19-B-272-kantalab-tv-showcase-verification.md) / [パトロール記録](../audits/2026-12-19-B-272-kantalab-patrols.md) / [Visual QA 記録](../audits/2026-12-19-B-272-kantalab-visual-qa.md)。
