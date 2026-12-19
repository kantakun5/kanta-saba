# B-272 検証記録: Fugu TV 実機ビジュアルショーケース（B-234b 補遺）の KantaLab 反映

- **実施日**: 2026-12-19
- **状態**: **検証完了**（独立パトロール 4 体・独立 Visual QA PASS、ローカル／公開 API・11 メディア・AI 検索・実 Chromium E2E PASS。`main` は他セッションの未コミットファイル 5 件で dirty のため統合保留）
- **計画書**: [B-272-KANTALAB-TV-SHOWCASE.md](../batches/B-272-KANTALAB-TV-SHOWCASE.md)
- **関連**: [B-234b-TV-VISUAL-SHOWCASE.md](../batches/B-234b-TV-VISUAL-SHOWCASE.md) / [2026-12-19-B-234b-tv-showcase.md](2026-12-19-B-234b-tv-showcase.md) / [B-263-KANTALAB-COOKING-GATHERING.md](../batches/B-263-KANTALAB-COOKING-GATHERING.md) / [B-268-KANTALAB-VOICE-CHAT.md](../batches/B-268-KANTALAB-VOICE-CHAT.md) / [B-264-KANTALAB-FUGU-MAP-SHOWCASE.md](../batches/B-264-KANTALAB-FUGU-MAP-SHOWCASE.md) / [B-267-KANTALAB-CROPS-AND-COOKING-ANIMATIONS.md](../batches/B-267-KANTALAB-CROPS-AND-COOKING-ANIMATIONS.md) / [パトロール記録](2026-12-19-B-272-kantalab-patrols.md) / [Visual QA 記録](2026-12-19-B-272-kantalab-visual-qa.md)
- **ブランチ / worktree**: `feat/b234b-tv-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b234b-tv-showcase`（最新 `main` 取り込み済み `a67bbb49`）
- **外部反映先**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（git 管理外・直接反映）／公開 URL `https://knt5.com/progress/`（ローカル `127.0.0.1:8002`）
- **証跡**: [docs/audits/2026-12-19-B-272-kantalab-shots/](2026-12-19-B-272-kantalab-shots/)

---

## 1. KantaLab 変更内容（Platform 4 ファイル＋バックアップ）

- 編集前バックアップ: `%LOCALAPPDATA%\Temp\opencode\b272-kantalab-backup\`（`collector.py` / `ai_search.py` / `lab.js` / `lab.css` / `test_collector.py` / `test_ai_search.py`）。
- 並行 KantaLab レーン（B-264 / B-267 / B-268 / B-269 / B-257 / B-230）の既存変更を保持したまま最小差分を追加。最終検証スナップショット時点の curated キーは **70 件**（先頭 `B-257, B-230, B-269, B-234b, B-261, B-242, B-239, B-262, B-253…`）。B-272 は `B-234b` 追加・`/tv` glossary・TV rate 2 件を担当し、並行レーンの B-267（B-253 文言・調理アニメ追加）・B-269（`feat-fugumap-web3d-realtime-motion`）・B-257/B-230 の変更を削除・破壊していない。`lab.js` は B-269 が 1 ID 追加したのみで B-272 変更なし、`lab.css` はバックアップと SHA-256 一致で未変更。

### 1-1. `src/mc_live_hub/catalog/collector.py`
- `_CURATED_BATCH_FEATURES` へ `"B-234b"`（`id="feat-fugutv-three-size-showcase"`, `play="social"`, `stage="テスト公開中"`, `stage_class="is-blue"`）を追加（時点により先頭、並行レーン合流後は B-257/B-230/B-269 の次）。タイトル・要約・詳細・specs に 3 サイズ（1x1 SMALL 5,000C / 3x2 WIDE 15,000C / 4x3 THEATER WALL 30,000C・1人合計3台）、実クライアント実画面 6 枚＋派生拡大 1 枚、自動ループアニメーション 4 本、リックロールがショーケース専用テクスチャによるビジュアル確認用で製品の動画再生機能ではない旨を記述。
- `_CURATED_BATCH_DATES["B-234b"]="2026-12-19"`、`_CURATED_BATCH_COMMANDS["B-234b"]=("/tv","/menu","/shop")`。
- `_CURATED_BATCH_SHOT_SPECS["B-234b"]`: 11 メディア（静止画 01〜04 → Animated WebP 4 本 → 05 / 05b / 06 の順、キャプション完全定義）。
- `_COMMAND_JA_GLOSSARY["/tv"]`: 近くの TV（12m 以内）・指定 TV の視聴登録／再生・一時停止・シーク・スキップ・再生速度・視聴モード・キュー操作の説明（desc 93 文字）と player usage `/tv <watch|unwatch|list|info|play|pause|resume|stop|seek|skip|rate|mode|queue|pickup>`（`verify`/`admin` は非露出）。
- `_collect_rates`: `has_fugutv = _has_batch("B-234b*.md")` と early-return 条件、`rate-fugutv-three-sizes`（3 サイズ価格・1人合計3台）／`rate-fugutv-showcase`（静止画7枚＋アニメ4本・正直な注記）の 2 カードを追加。

### 1-2. `src/mc_live_hub/services/ai_search.py`
- `_FUGU_TV_SYNONYMS`（TV 固有 14 語: `Fugu TV` / `ふぐTV` / `fugutv` / `テレビ` / `TV` / `リックロール` / `rickroll` / `ショールーム` / `1x1` / `3x2` / `4x3` / `シアター` / `テレビ台` / `テレビ家具`）を新設し `_SYNONYM_GROUPS` へ追加。初回パトロールの汎用語誤爆指摘を受け、`SMALL` / `WIDE` / `THEATER` / `壁掛け` / `大画面` / `/tv` はグループから除外（単独クエリ `SMALL` / `WIDE` / `THEATER` / `大画面` / `/tv` は primary 語または TV 語一致で引き続き 1 位、`/tvfoo`・`small shop`・`壁掛け絵文字`・`大画面の地図` は TV が 1 位にならず誤爆解消）。
- `_HIRAGANA_TO_CANONICAL` へ `てれび` / `てれびだい` / `しあたー` / `りっくろーる` / `しょーるーむ` / `ふぐてぃーびー` を追加。既存グループへの抑制ロジックは未変更。並行 B-269 の `_FUGU_WEB3D_SYNONYMS` 等は保持。

### 1-3. `tests/test_collector.py` / `tests/test_ai_search.py`
- `tests/test_collector.py`: B-272 で curated 件数 66→67 と先頭順を更新し新規 `test_collector_b234b_tv_showcase_curated_and_media` を追加。並行 B-269/B-257/B-230 合流後に件数 70・先頭順は並行レーン側で更新済み。新規テストは一時リポジトリで feature 先頭・各フィールド・11 キャプション完全一致・kinds（image×4, animation×4, image×3）・関連コマンド・`/tv` glossary（usage 完全一致・`verify`/`admin` 非露出・desc 200 文字以内）・2 rate カード・11 メディア HTTP 200 / Content-Type / nosniff / バイト一致・公開安全（禁止語 25 語・ポート検査）を検証。
- `tests/test_ai_search.py`: 新規 `test_ai_search_fugu_tv_synonyms_match_and_stay_public_safe` を追加。TV 正例 29 クエリ（`Fugu TV` / `TV` / `テレビ` / `テレビ台` / `テレビ家具` / `リックロール` / `ショールーム` / `1x1` / `3x2` / `4x3` / `SMALL` / `WIDE` / `THEATER` / `大画面` / `シアター` / ひらがな 6 種 / `fugutv` / `rickroll` / `tv` / `small` / `wide` / `theater` / `/tv` 等）で TV feature が 1 位、禁止語 22 語と公開安全、既存回帰（ボイスメッセージ→B-261・ミニマップ→B-242 の完全一致、料理は TV 非先頭＋料理系上位）、汎用クエリ 9 件で TV グループ非展開、負例 4 件（`/tvfoo` は TV 非一致、`small shop`→traders・`壁掛け絵文字`→絵文字・`大画面の地図`→Fugu Map が 1 位）を検証。並行 B-267 の B-253 文言更新に伴い B-269 側テストの `料理` 期待先頭を `feat-cooking-expanded-ingredients-and-crops` へ追随（B-269 の他の検証は無変更）。

## 2. 単体テスト・静的検証（最終スナップショット）

| 種別 | コマンド | 結果 | 証跡 |
|---|---|---|---|
| pytest 全件（B-267/B-269/B-257/B-230 合流後・70 キー） | `Platform\.venv\Scripts\python.exe -B -m pytest -q -p no:cacheprovider`（`PYTHONDONTWRITEBYTECODE=1`） | **252 passed**（failures/errors/skipped 0・73.17 秒） | [pytest-final.log](2026-12-19-B-272-kantalab-shots/pytest-final.log)（UTF-8） |
| JS 構文 | `node --check src\mc_live_hub\web\lab.js` | **exit 0** | [node-check.log](2026-12-19-B-272-kantalab-shots/node-check.log) |

## 3. サービス・API・メディア・AI 検索（検証時: worktree 参照・最終合流スナップショット）

- サービス切替: `stop-platform.ps1 -Service mc-live-hub` で `mc-live-hub` のみ停止し、検証用起動スクリプト（プロセス環境のみ `MC_REPO_PATH` を本 worktree へ上書き。`.env` ファイルは不変）で単独再起動。`cloudflared` PID 16700・他 Platform サービスは不変。
- 参照: [verify-api.json](2026-12-19-B-272-kantalab-shots/verify-api.json)（ポイントインタイム取得。ローカル・公開とも `catalog_version=v-9df349267a77702d`、`features=67`、TV feature は 3 番目〔0-based index 2〕、`features` 上位は `feat-raid-boundary-protection`, `feat-raid-foundation-repair`, `feat-fugutv-three-size-showcase`, `feat-chat-voice-messages`, `feat-fugumap-minimap-and-realtime-web`、TV の `implemented_date=2026-12-19`、`screenshots=11`、`related_commands=["/tv","/menu","/shop"]`）。`catalog_version` は取得時点のリポジトリ内容に基づく点時値。
  - curated 70 キーと公開カタログ 67 件の差 3 件は、本 worktree に計画書が無い `B-269`（並行レーン計画書が main 未合流）・`B-138`・`B-137`（既存の旧バッチ）による対象外キー。
- 公開／ローカル 11 メディア: 全件 **HTTP 200**・`Content-Type`（PNG 7 件は `image/png`、WebP 4 件は `image/webp`）・`X-Content-Type-Options: nosniff`・リポジトリ実体とバイト一致。
  - 01-showroom-rickroll.png 522,073 B / 02-theater-rickroll.png 299,970 B / 03-wide-rickroll.png 219,267 B / 04-small-rickroll.png 112,118 B
  - anim/01-rickroll-showroom.webp 235,722 B / 02-rickroll-theater.webp 410,730 B / 03-rickroll-wide.webp 250,658 B / 04-rickroll-small.webp 245,262 B
  - 05-inventory-tv-items.png 237,053 B / 05b-inventory-tv-items-zoom.png 3,344 B / 06-tv-command.png 512,299 B
- 公開／ローカル `/api/lab/catalog`: `/tv` コマンド説明・usage（`verify`/`admin` 非含有）、`rate-fugutv-three-sizes` / `rate-fugutv-showcase` を確認。公開安全ゲート（`find_violations_in_text`）違反 0。
- `POST /api/lab/ai-search`: ローカル 5 クエリ（`Fugu TV` / `テレビ` / `リックロール` / `1x1` / `てれび`）・公開 3 クエリ（`Fugu TV` / `テレビ` / `リックロール`）すべて HTTP 200・`no_match=false`・`source=ai`・`feat-fugutv-three-size-showcase` が 1 位・公開安全。

## 4. 実 Chromium E2E（公開 `https://knt5.com/progress/`・Desktop 1440×900 / Mobile 390×844）

- 証跡: [e2e-result.json](2026-12-19-B-272-kantalab-shots/e2e-result.json)（`repoMode="worktree-override-b257-b230-b269-b267-combined"`） / [e2e-console.log](2026-12-19-B-272-kantalab-shots/e2e-console.log) / スクリーンショット 8 枚（`kantalab-*.png`）。
- **結果: `ok=true`（全 subChecks true）**。コンソールエラー 0・ページエラー 0・失敗リクエスト 0・HTTP エラー 0（Desktop/Mobile とも）。
- Desktop:
  - カタログ全 67 カード中、TV カードは 3 番目（`tvCardIndex=2`）に表示。タイトル `Fugu TV 実機ビジュアルショーケース！…`、バッジ `全11件`、先頭画像 1084×720 読込、横溢れ 0px。
  - ドロワー: 11 サムネイル・壊れ画像 0、`1x1 SMALL` / `3x2 WIDE` / `4x3 THEATER WALL`・価格 3 種・正直な注記（`製品の動画再生機能ではありません`）を確認。
  - ドロワー内 5 番目のアニメーション（`anim/01-rickroll-showroom.webp`）: 960×638 表示。
  - ライトボックス: 「アニメ 5 / 11」→ 次へで「アニメ 6 / 11」（4x3 THEATER WALL 接写）を表示・各画像読込。
  - アニメーション一覧「その他のモーション・動画」: 全 174 カード中、TV のアニメーション 4 本（ショールーム全景・THEATER WALL 接写・3x2 WIDE 接写・1x1 SMALL 接写）が存在することを確認（この確認中のみ 174 画像の一斉読込を避けるためローカル fulfill で表示確認、`brokenImgs=0`）。
  - 料率ビュー（`Fugu TV` フィルタ）: 2 行（`Fugu TV 3サイズの価格・設置上限 (/tv・/shop)` / `Fugu TV 実機ビジュアルショーケース（静止画7枚＋アニメ4本）`）。
  - ページ内 API 再確認: `feat-fugutv-three-size-showcase`（index 2）・11 件・kinds・2 rate・`/tv` usage に `verify|admin` なし。
- Mobile: TV カード表示・横溢れ 0px・壊れ画像 0、ドロワー 11 サムネイル・壊れ画像 0、5 番目アニメーション 960×638 表示。

## 5. 独立パトロール・Visual QA

詳細: [2026-12-19-B-272-kantalab-patrols.md](2026-12-19-B-272-kantalab-patrols.md) / [2026-12-19-B-272-kantalab-visual-qa.md](2026-12-19-B-272-kantalab-visual-qa.md)

### 5-1. 独立パトロール（Muse Ember 1.1 Max ×3＋SubQ Savant 1.4 Max ×1・Read-Only）

- **初回ラウンド**:
  - パトロール A（collector/tests）: **PASS（P0=0 / P1=0）**。P2: 並行 B-269 合流による検証記録の数値陳腐化（68 キー・先頭 B-269→B-234b）→ 記録を最新合流状態へ更新。P3: summary 表現・テストの完全一致余地。
  - パトロール B（ai_search/証跡）: **FAIL（P0=0 / P1=1 / P2=1 / P3=1）**。P1: B-269 合流により検証証跡が旧 Platform 状態を対象としていた → 合流状態で pytest・`node --check`・サービス再起動・API/11 メディア/AI 検索/E2E を再取得。P2: TV シノニムの汎用語誤爆（`/tvfoo`・`small shop`・`壁掛け絵文字`）→ シノニムを 14 語へ縮小し負例テスト追加。P3: 正例クエリ・禁止語の追加 → 対応済み。
  - パトロール C（docs/安全境界）: **FAIL（P0=0 / P1=1 / P2=2 / P3=3）**。P1: 計画書が「実装中」・完了条件未チェック／検証記録 §5 空欄 → 本更新で計画書・検証記録を整合化。P2: 並行レーン合流の記述・B-268 リンク切れ（main 取り込み `a67bbb49` で解消済み）。P3: curated 件数と catalog 件数の差の説明を §3 へ追記、pytest ログ UTF-8 化。
  - パトロール D（SubQ Savant 1.4 Max・横断検算）: 初回ブリッジ呼び出しはタイムアウトしたため subagent で再実行。
- **最終再確認ラウンド（最新合流スナップショット・修正反映後）**:
  - パトロール A 再確認（Muse Ember 1.1 Max）: **PASS（P0=0 / P1=0）**。P2: アニメーション一覧カード数 165→実測 170（最新スナップショットでは 174、§4 へ反映済み）。collector/11 メディア/価格/`/tv` glossary/rate/並行レーン保持/件数 70・先頭順/250→252 passed へ追随を確認。
  - パトロール B 再確認（Muse Ember 1.1 Max）: **PASS（P0=0 / P1=0）**。P2: 巡回中の並行 B-257/B-230 合流で 68→70 キー化 → 最終スナップショット（70 キー・pytest 252 passed・features 67・`v-9df349267a77702d`・E2E 再取得）で反映済み。11 メディアのバイト数・SHA-256 を独立再計算して一致確認、負例誤爆解消・正例 29・禁止語 22 を確認。
  - パトロール C 再確認（Muse Ember 1.1 Max）: **PASS（P0=0 / P1=0）**。P2: 並行 B-257/B-230 追加による件数ドリフト → 最終スナップショットで反映済み。P3: カード数 165→170（→174 へ反映）、計画書の設計時点件数は任意注記、手続き上の最終更新は本記録で実施。安全境界・変更範囲・Platform 保持を再確認。
  - パトロール D（SubQ Savant 1.4 Max・異種横断検算）: **PASS（P0=0 / P1=0）**。P2: 証跡の並行合流による陳腐化（最終スナップショットで再取得・反映済み）、先頭順ゲートの脆さ（TV カードを ID で探索する検証へ変更・3 番目表示を記録）、既知 Visual QA P2 2 件、`catalog_version` が点時値である旨を §3 に明記。P3: 禁止語数（collector テストは実測 25 語・§1-3 修正）、キャプションの `8fps` はエンコード入力 fps、計画書設計時点件数は任意注記。11 メディアの独立ハッシュ・Animated WebP の ANMF 25/29/24/24 と合計 4000/3625/3000/3000 ms を独立解析して一致確認。

### 5-2. 独立 Visual QA（`gemini-4-neon-high`・Read-Only）
- **初回判定: PASS（P0=0 / P1=0 / P2=2 / P3=4）**。KantaLab E2E スクショ 8 枚（Desktop 1440×900 / Mobile 390×844）と元メディア（静止画 7 枚・コンタクトシート 4 枚・Animated WebP 4 本）を目視。先頭カード・詳細ドロワー（11 サムネイル）・ドロワー内アニメーション・ライトボックス「アニメ 5 / 11」→「アニメ 6 / 11」・料率ビュー 2 行（価格 3 サイズ・1人合計3台・正直な注記）・モバイル表示に壊れ画像・プレースホルダー・文字切れ・重なり・横溢れ・コントラスト不足なし。TV 3 サイズの実画面・リックロール 4 本（フレーム遷移・破綻なし）を確認。既知の B-234b 非ブロッキング P2（05 常駐オーバーレイ・ショールーム装飾バランス）は分離。
- **最終再確認（並行レーン合流後の最新 8 スクショ・TV カード 3 番目表示）: PASS（P0=0 / P1=0 / P2=2 / P3=4）**。劣化なし。壊れ画像・文字切れ・重なり・横溢れなし。TV カードのサムネイル・`全11件` バッジ・ドロワー 11 サムネイル・アニメーションバッジ・ライトボックス 5/11→6/11・料率 2 行・モバイル 3 列グリッドを確認。
- P2（非ブロッキング）: ①要約文「実画面6枚＋連続アニメーション4本」が派生拡大 1 枚を含まないためバッジ `全11件` と初見で 1 件差に見える（料率ビューは「静止画7枚＋アニメ4本」と正確）→ 次回文言調整候補。②`06-tv-command.png` の実機チャット応答末尾に `...|pickup|admin|verify` が映る（B-234b 元成果物に由来する既知の制約。機密・OP 名の漏えいではなく非ブロッキング）。
- P3（提案）: `05b` 切り出しに右隣スロットの一部が含まれモバイルサムネで左 TV アイコンが僅かに見切れる／ドロワー下部の正直な注記はスクロール下（E2E `hasHonestNote: true`・料率ビューで目視確認済み）／タイトルがやや長くカタカナ語の行中改行が発生／料率ビュー 2 行目の共通テンプレート表示（現状維持で問題なし）。

## 6. main 統合状況・残課題

- `main`（`C:\Users\12100f\Desktop\じさく`）は他セッション由来の未コミットファイル 5 件（B-260 計画書変更・`distribution/spikes/cooking-models/__pycache__/`・B-260 調査記録・commander-repo-analysis-design-memo・jinarashi-recheck）で `check-main-clean` が `clean=false` のため、並列ルールに従い `main` 統合は保留（強制マージせず、他セッションのファイルは未接触）。
- 検証中はプロセス環境の `MC_REPO_PATH` を worktree へ一時上書きしてローカル・公開確認を実施。`.env` ファイルは未変更。`main` 統合後は通常 `.env` で `mc-live-hub` を再起動し、公開 `https://knt5.com/progress/` で 11 メディアの最終確認・`STATUS.md` / `NEXT-CONTEXT.md` 追記・worktree 片付けを行う。
- 補足: `main` 未統合のまま通常 `.env`（main 参照）で起動すると、curated feature 自体は既存 `B-234b` 親計画書の存在により表示されるが、TV メディア実体は worktree 側のみのため 0 枚になる（並行レーンのサービス再起動で通常参照へ戻る場合がある）。統合までの暫定状態として記録。
- 並行レーンの B-269（Web3D モーション）は worktree 計画書 `docs/batches/B-269-KANTALAB-WEB3D-MOTION-SHOWCASE.md` が main 未合流のため、本 worktree 参照の公開カタログでは対象外（curated 70 キー中 67 件表示）。B-269 が main 合流すると先頭順は B-269 → B-234b となる（Platform の curated 定義順どおり。さらに並行 B-257/B-230 が先頭にいる場合は TV は 3 番目）。B-272 の TV カード・11 メディア・`/tv` 説明・rate 2 件は並行レーン追加後も保持されていることを最終スナップショットで確認済み。

## 7. 未検証・非主張

- ゲーム内の Wave 3 動画再生機能（リックロールは B-234b 補遺のショーケース専用テクスチャ描画であり、製品の動画再生機能ではない。KantaLab 公開文・キャプションにも明記）。
- TV の購入・設置フローそのもの（B-234b-2 側の検証済み事項を参照。本バッチは既存ショーケース成果物の KantaLab 反映）。
- 本番サーバー（`26.2 - コピー`）・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値には未接触。
- 実クライアントでのゲーム内手触り・最終目視合格はユーザー担当。
