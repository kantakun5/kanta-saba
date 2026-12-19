# B-274 検証記録: 生活職・戦闘職・ボス最新版 実機アニメーション＆実機スクショ KantaLab 統合ショーケース

- **実施日**: 2026-12-19
- **状態**: `CLOSED PASS`（ローカル実装・テスト・専用 `:8014` 検証・E2E・メディア／実画面 Visual QA・独立パトロール 4 体 P0/P1=0・`main` 統合・共有 `:8002` 再起動・公開最終確認まで完了）
- **対象バッチ**: [B-274](../batches/B-274-KANTALAB-LIFE-COMBAT-BOSS-SHOWCASE.md)
- **ブランチ / worktree**: `feat/b274-kantalab-life-combat-boss-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b274-kantalab-life-combat-boss-showcase`（起点 `main` `b58228c0`、ブランチコミット `efa15405`、`main` 統合 `b022e781`）
- **外部反映先**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（公開 URL: `https://knt5.com/progress/`）
- **ユーザー依頼（2026-12-19）**: 「生活職、戦闘職、ボス周りの最新版を実機アニメーションと実機スクショを組み合わせてカンタラボに反映。メイン統合が可能ならしよう。かなりたくさんあると思うけどしっかり見れるようにしておいてほしい」

---

## 1. 結果サマリ

| ゲート | 結果 | 内容 |
|---|---|---|
| 実装（KantaLab 外部 4 ファイル） | **完了** | `collector.py` に 3 ショーケース（計 52 メディア）、`lab.js` の `SHOWCASE_MEDIA_FEATURE_IDS` 追加、`tests/test_collector.py` 新規1・更新、`tests/test_ai_search.py` 新規1。既存機能・既存メディア・他レーン変更は保持 |
| `pytest -q -p no:cacheprovider` | **PASS** | **254 passed**（failures=0 / errors=0 / skipped=0、最終修正後に再実行） |
| `node --check src/mc_live_hub/web/lab.js` | **PASS** | exit 0 |
| 専用ローカル `:8014`（worktree 参照） | **PASS** | 作業ブランチ起点でカタログ **70 件**、新 3 件が先頭 index 0/1/2、52/52 メディア HTTP 200・SHA ローカル一致・Content-Type/nosniff 一致、禁止語 0、AI 検索 14/14 top4（9/14 1位） |
| 実ブラウザ E2E（Chrome 159 / Desktop・Mobile） | **PASS** | ローカル `:8014`（`e2e-result-local-8014.json`）・公開最終（`e2e-result.json`）とも `ok:true`。3カード「全17件/全15件/全20件」、ドロワー全 17/15/20 サムネイル、ライトボックス 1/N→N/N 全件（distinctSrc N/N）、アニメーション一覧 18/18 本、モバイル1列・3ドロワー（17/15/20）・横溢れ 0、壊れ画像 0、コンソール/ページ/HTTP/失敗リクエスト 0。公開最終は featureCount=71 |
| メディア事前 Visual QA（`gemini-4-neon-high`） | **PASS** | 全 52 点のコンタクトシート目視。**P0=0 / P1=0 / P2=7**。P2（灰の柱→灰の落雷、パリィ→体勢崩し等）は公開文面・キャプションへ反映済み |
| 実画面 Visual QA（`gemini-4-neon-high`） | **PASS** | 初回はホームスクショの証跡不足で P1=1 → カード領域スクショ追加・再撮影のうえ再判定。**P0=0 / P1=0 / P2=0**（P3=5 は既知非ブロッキング。詳細: [Visual QA 記録](./2026-12-19-B-274-kantalab-visual-qa.md)） |
| 独立パトロール 4 体（ember×3＋subq-savant×1） | **P0=0 / P1=0** | A: 初回 FAIL（P1=2）→修正→再確認 PASS（P0=0/P1=0/P2=1）。B: PASS（P0=0/P1=0/P2=3）。C: 初回 FAIL（P1=1）→帰属確認・記録→再確認 PASS（P0=0/P1=0/P2=3）。D: PASS（P0=0/P1=0/P2=8）。詳細は §5 |
| `main` 統合・公開最終確認 | **PASS** | `main` 統合 `b022e781`、共有 `:8002` 再起動、公開 `https://knt5.com` カタログ **71 件**（main 側の既存分＋新 3）、新3 index 0/1/2、52/52 メディア HTTP 200/SHA一致、禁止語 0、AI 14/14 top4（9/14 1位）、公開 E2E `ok:true`（`startedAt=2026-12-19T03:49:15Z`）。詳細 §6 |
| 保護対象 | **未接触** | 本番・`pins.json`・本番 DB・秘密情報・人 OP 名・ゲーム本体/リソースパック未変更。`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は作業ブランチでは未編集（main 統合後に更新） |

---

## 2. KantaLab 実装内容（外部 Platform 4 ファイル）

### 2.1 追加した 3 ショーケース（フィード最上位）

| キー | feature id | play | 件数（アニメ＋画像） | 実装日 | 関連コマンド |
|---|---|---|---:|---|---|
| `B-245c` | `feat-life-jobs-real-showcase` | `life` | 17（3＋14） | 2026-12-19 | `/life`, `/life1`, `/life2`, `/menu`, `/hud` |
| `B-274` | `feat-six-job-real-showcase` | `combat` | 15（6＋9） | 2026-12-19 | `/class`, `/js1`, `/js2`, `/jobskill`, `/menu` |
| `B-209` | `feat-boss-latest-real-showcase` | `combat` | 20（9＋11） | 2026-12-19 | `/hunt`, `/raid`, `/menu` |

- 公開文面（プレイヤー向け日本語、内部語・バッチID・パス・ポートなし）:
  - 生活職: 全 7 職（採掘師・農林料理師・漁師・鍛冶職人・錬金術師・建築士・探検家）、5 タブ（生活職一覧・スキル・依頼・経済・マイルストーン）、依頼達成・受取（受取済み表示と所持金への即時反映）、生活 HUD/VFX、HUD 配置エディタ、ペア同意フロー、`/menu` 戻り導線、最新報酬拡充（進行中）。実画面 HUD 表記に合わせ、内部状態名ではなく「受取済み」と記載。
  - 戦闘職: 全 6 職（戦士・メイジ・プリースト・アサシン・ネクロマンサー・ハンター）の 3 連コンボ／職構え/オーラ／照準 HUD／3 連コンボ弧／地面攻撃範囲表示／ターゲット HP バー／戦闘メニュー設定／HUD 配置、`/class`・`/js1`・`/js2`・`/jobskill`・`/menu`。
  - ボス: 覇王アシュヴァルドの 9 アニメ（歩行・突進斬り・第2形態覚醒・体勢崩し・灰の落雷（1.4 秒後に二次爆発）・縦斬り・踏み込み突き・炎の旋風・十字斬り）、ハント 5 ボス選択〜第2形態モルテン、広い赤い地面攻撃範囲（220°）、4 ボス赤い地面攻撃範囲、最新レイドのボス体力バーと退避警告、`/hunt`・`/raid`・`/menu`。
- メディアはすべて既存の実機 OpenGL 検証済み証跡を参照（バイト不変・再エンコードなし）。最新版の選定根拠: 生活職は B-245c（2026-12-17〜18 実機検証済み）＋ B-245b Slice 2B（2026-12-19 実機クライアント検証 2 枚）、戦闘職は全 6 職を揃える B-241（2026-12-13）＋ B-249h（2026-12-15）、ボスは B-209 V3.42（2026-12-14、`animExpectedClips=9`/`animWebpGenerated=9`）＋ B-197 赤範囲 4 枚＋ B-230（2026-12-19）レイド実機 HUD 1 枚。これらを置き換える新規の外観変更・再撮影は本バッチ時点でなく、既存後続作業は数値・処理・運用手（例: 釣り SPI 接続）で画面外観を変更しない。
- 既存の 6 点上限を回避: `_CURATED_BATCH_SHOT_SPECS` に 17/15/20 件を明示登録し、`curated_cap = max(6, len(curated_specs))` により全件を登録。3 カードは「全17件 / 全15件 / 全20件」バッジ、詳細ドロワーは全サムネイル、ライトボックスは 1/N→N/N、アニメーション一覧は新規 18 本を表示。
- `web/lab.js`: `SHOWCASE_MEDIA_FEATURE_IDS` に新 3 ID を追加（既存 UI ロジック変更なし）。
- AI 検索: `services/ai_search.py` は未変更。自然文クエリ 14 種（生活職/生活画面/生活HUD/生活職の最新版/依頼受取/戦闘職/全6職/実機アニメーション/3連コンボ/ボス/覇王アシュヴァルド/アシュヴァルド/赤い地面攻撃範囲/実機スクショ）で新 3 件が **top4 内 14/14**（うち **1 位 9/14**）に入ることを確認。

### 2.2 テスト（`tests/test_collector.py` / `tests/test_ai_search.py`）

- `tests/test_collector.py`: curated 全件数固定 3 箇所を `70 → 73`、`test_collector_b200_b196_b176_...` の先頭期待を新 3 件＋既存上位 9 件（`[:12]`）へ更新。新規 `test_collector_b274_life_combat_boss_showcase_curated_and_media` を追加（先頭 3 件順・play/stage/実装日/関連コマンド・件数 17/15/20・kind 配列・キャプション完全一致・全 52 メディア HTTP 200/Content-Type/nosniff/バイト一致・公開安全・禁止語・内部ポート非混入を検証。生活職必須フレーズは「受取済み」、新 3 feature に内部状態名「CLAIMED」と誤った通知引用が含まれないことも検証）。
- `tests/test_ai_search.py`: 新規 `test_ai_search_b274_life_combat_boss_showcase_queries_match` を追加（オフライン LLM フォールバックで 14 クエリが各新 feature に一致、公開安全、`no_match=false`）。
- 実行: `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider`（`PYTHONDONTWRITEBYTECODE=1`）→ **254 passed**（0 fail / 0 error / 0 skip）。`node --check src/mc_live_hub/web/lab.js` exit 0。
- 実カタログ件数: curated 定義は 73 件で、テストは全 curated キーを一時 repo に配置して 73 件を検証。実リポジトリでは一部バッチ計画書未配置のため、作業ブランチ起点の専用 `:8014` で **70 件**、`main` 統合後の公開では main 側の後続統合分を含み **71 件**（いずれも新 3 件を含み先頭 index 0/1/2）。

### 2.3 メディア事前 Visual QA と反映（`gemini-4-neon-high`）

- 追加 52 点のコンタクトシート（`docs/audits/2026-12-19-B-274-kantalab-shots/contacts/contact-*.jpg`）を独立目視: **PASS（P0=0 / P1=0 / P2=7）**。破損・空白・文字化け・別物メディアなし。
- P2 指摘を公開文面・キャプションに反映:
  1. B05 の画面 HUD 表記に合わせ「灰の柱」→「灰の落雷（1.4 秒後に二次爆発する攻撃）」。
  2. B04「パリィ演出」→「体勢を崩して膝をつく演出」、B12「扇形」→「広い赤い地面攻撃範囲（220°）」、B20 はボス体力バーと退避警告中心の文へ。
  3. L05「所持金の即時反映」→ 画面に見える事実「『受取済み』表示への切替と依頼受取の完了通知」へ修正。旧引用「依頼報酬を受信しました」は実画面通知「依頼受取を送信しました」と不一致だったため引用を除去した（独立パトロール A の P1-2 対応）。feature 本文・specs の「CLAIMED 表示」も実画面表記「受取済み表示」へ統一（P1-1 対応）。
  4. L01「メイン職 2 枠を切り替える流れ」→「メイン職の切替操作」、L12 の説明を生活 HUD 表示と依頼完了 VFX の自然な表現へ微調整。
  5. B-209 feature 本文の detail/specs からミニマップの見やすさを匂わせる表現を除去。生活職 detail 末尾を報酬拡充の実態に即した表現へ調整。
- 修正後に `pytest` 254 passed・`node --check` PASS を再確認。詳細は [Visual QA 記録](./2026-12-19-B-274-kantalab-visual-qa.md) を参照。

### 2.4 他レーン変更との帰属（外部 Platform は共有・非 git）

- B-274 が編集したのは `src/mc_live_hub/catalog/collector.py`、`src/mc_live_hub/web/lab.js`、`tests/test_collector.py`、`tests/test_ai_search.py` の 4 ファイルのみ。各行は既存を削除しない追加・置換（3 feature/3 dates/3 commands/52 shot specs、`SHOWCASE_MEDIA_FEATURE_IDS` 3 ID、テスト新設・件数追随）。バックアップとの差分で B-274 に帰属しない削除行はない。
- 同じ共有 Platform には他レーンの変更が共存し、現行ファイルにすべて保持されている（全体復元なし）:
  - `B-278`（並び替え「更新順／プロジェクトわけ」）: 別レーンで **CLOSED PASS** 報告済み。`index.html`・`lab.js` の sort/group・`lab.css` が変更対象で、B-274 は `index.html`/`lab.css` を未編集。公開 `/progress/` に `sortTabs` が存在することを確認。
  - `B-275`（TV URL 貼付・13 メディア）: 別レーンが自 worktree で作業中。`collector.py` の TV ショーケース/`/tv` 文言・`tests/test_collector.py` の TV テスト・`tests/test_ai_search.py` の TV シノニム追加は保持。
  - `B-269` 等の Web3D 文言・既存 TV/Web 更新も保持。
- 共有 `:8002` は B-275 レーンが自 worktree 参照で再起動・検証していたが、B-274 の公開最終確認では `main` リポジトリ参照で再起動した（§6）。B-274 は他レーン変更を削除・巻き戻ししていない。最終の公開確認は統合後に実施済み（§6）。

---

## 3. 専用ローカル `:8014` 検証（worktree 参照）

- 他レーンと共有の `:8002` は検証用には触らず、`start-mc-live-hub-private.ps1 -Port 8014 -RepoPath <worktree>` で専用インスタンスを起動し、終了後に停止・PID ファイル削除。`.env` は未変更。
- **API／メディア**（`b274_verify.py --base http://127.0.0.1:8014 --mode worktree-8014`、結果 `%LOCALAPPDATA%\Temp\opencode\b274-private-verify.json`）:
  - `/api/lab/catalog` HTTP 200、feature_count **70**、先頭 3 件 = `feat-life-jobs-real-showcase` / `feat-six-job-real-showcase` / `feat-boss-latest-real-showcase`（index 0/1/2）。
  - 3 件の screenshots = **17 / 15 / 20**、kind 配列 = 各 `animation` 3/6/9 ＋ `image` 14/9/11、キャプションは `_CURATED_BATCH_SHOT_SPECS` と完全一致。
  - 52 メディアすべて HTTP 200・`X-Content-Type-Options: nosniff`・Content-Type（WebP/PNG）一致・ローカル main 相当の元ファイルとバイト/SHA-256 一致。全 animation は VP8X ANIM ビット確認済み。
  - 公開安全スキャン（禁止語 30 種）ヒット **0**。
  - カタログ version（`v-...`）は出典ファイル指紋由来のため実行ごとに変化するが、件数・先頭順・内容は同一。`b274-private-media-verify.json` は `--skip-ai` のメディア専用証跡のため AI 検索の根拠には引用しない（AI は `b274-private-verify.json`）。
- **AI 検索**（ローカル `:8014`、14 クエリ）: 全件 HTTP 200・`no_match=false`、**14/14 が対象 feature を top4 に含む**（**1 位 9/14**）。1 位以外は既存の類似 feature（`feat-combat-job-identity-and-feel`・`feat-six-job-mocap-motion-reel`・`feat-boss-3d-models-and-hunt-overhaul`・`feat-boss-aaa-motions-vfx-red-aoe`）が先頭で、新 feature も同結果内に併記。
- **実 Chromium CDP E2E（ローカル `:8014`、Chrome 159.0.8154.59、Desktop 1440×900 / Mobile 390×844）**: **`ok:true`**（`repoMode="worktree-override-private-8014"`、`startedAt=2026-12-19T03:26:59.640Z` / `finishedAt=2026-12-19T03:27:33.516Z`）。ローカル実行の結果 JSON は `docs/audits/2026-12-19-B-274-kantalab-shots/e2e-result-local-8014.json` に保存（`e2e-result.json` と各 PNG は §6 の公開最終実行で更新済み）。
  - コンソールエラー 0・ページエラー 0・HTTP≥400 エラー 0・失敗リクエスト 0（`/favicon.ico` 404 のみ `ignoredFaviconErrors` に分離）。
  - Desktop: 最上位 3 カードが index 0/1/2、バッジ「全17件 / 全15件 / 全20件」、タイトル・説明文・日付表示正常、壊れ画像 0、横溢れ 0px。カード領域へスクロールした `kantalab-desktop-home-cards.png` を撮影。
  - ドロワー: 生活職 17 サムネイル、戦闘職 15、ボス 20。全サムネイルを順にクリックし、前画像の `complete` 残留を誤認しないよう src 変化を待って全件ステージ画像ロード成功（`loaded = 17/15/20`、distinctCaption = 17/15/20、distinctSrc = 17/15/20、失敗 0）。ライトボックスは先頭「アニメ 1 / N」→「次へ」で N 件すべてロード（`distinctSrcCount=N`）し最終「画像 N / N」まで到達（失敗 0）。
  - アニメーション一覧「その他のモーション・動画（ペット・ボス・演出）」: 総カード数 196（ローカル実行時）、新規アニメ 18 本すべて存在・スクロール後ロード成功（`loadedMatches=18`）、壊れ画像 0、横溢れ 0。生活職/戦闘職先頭とボス新規カードを `kantalab-desktop-animations-top.png`・`kantalab-desktop-animations.png` に保存。画像 34 点は各ドロワー・ライトボックスで全件ロードを別途検証済み。
  - Mobile 390×844: 最上位 3 カード index 0/1/2、**グリッド1列**（`gridColumns=1`）、横溢れ 0、壊れ画像 0、カード領域スクショ `kantalab-mobile-home-cards.png`、モバイル3ドロワーすべて全サムネイル（生活17 / 戦闘15 / ボス20）。生活職ドロワーは `kantalab-mobile-drawer-life.png`。
  - 証跡: `docs/audits/2026-12-19-B-274-kantalab-shots/` に最終 PNG 16 枚＋`e2e-result.json`＋`e2e-result-local-8014.json`（18 ファイル）、`contacts/` にメディア7枚＋QA コンタクトシート3枚（10 ファイル）。

---

## 4. 実画面 Visual QA（`gemini-4-neon-high`）

- 詳細記録: [2026-12-19-B-274-kantalab-visual-qa.md](./2026-12-19-B-274-kantalab-visual-qa.md)
- **メディア事前 QA**: PASS（P0=0 / P1=0 / P2=7）。
- **実画面 QA（最終）**: 初回はホーム画面スクショがファーストビュー上端のみで最上位3カードが画角外だったため **FAIL（P1=1・証跡不足）**。E2E にカード領域スクロール撮影とモバイル3ドロワー計測を追加して再撮影し、コンタクトシート3枚＋原寸 PNG を `gemini-4-neon-high` で再目視 → **PASS（P0=0 / P1=0 / P2=0）**。独立サブエージェント経由の再目視でも **PASS（P0=0 / P1=0 / P2=0 / P3=5 既知非ブロッキング）**。
  - D1 最上位3カード「全17件/全15件/全20件」・D2-D4 全ドロワー（17/15/20）・D5-D6 アニメーション一覧・D7-D8 ライトボックス最終（画像 15/15、20/20）、M1 モバイル1列カード、M2 モバイル生活職ドロワーに崩れ・重なり・切れ・文字化け・横溢れなし。
  - 既知の非ブロッキング P3（モバイルのサムネイル縦長・カタカナ語の途中改行・ゲーム内実機スクショ右上の HUD 重なり・コンタクトシート合成ラベルの微小被り等）は受容。

---

## 5. 独立パトロール（Read-Only 4 体）

| 班 | モデル | 観点 | 初回結果 | 指摘対応と最終状態 |
|---|---|---|---|---|
| A | Muse Ember 1.1 Max | collector・公開文面・メディア・UX | **FAIL**（P0=0 / P1=2 / P2=2） | P1-1 生活職の feature detail/specs と計画書・テストに残った内部語「CLAIMED」→ 実画面表記「受取済み」へ修正し、新3 feature に CLAIMED 不在の assert 追加。P1-2 L05 の誤った通知引用「依頼報酬を受信しました」→ 引用を除去し「依頼受取の完了通知」へ修正。P2-1 モバイルは3ドロワー計測を E2E に追加。P2-2 計画書 CLOSED は統合・公開後に対応。→ **再確認 PASS（P0=0 / P1=0 / P2=1・残P2は記録表現の推奨のみ）** |
| B | Muse Ember 1.1 Max | テスト・既存回帰・AI検索・並列整合 | **PASS**（P0=0 / P1=0 / P2=3） | P2 はテスト強化提案（キャプション期待値のゴールデン固定、競合混在カタログでの AI 順位固定）と並列レーン混在の明記。既存テストの緩和・B-274 起因の削除はなし、`pytest` 254 passed、AI 14/14 top4 を確認。P2 は非ブロッキングとして受容し、帰属は §2.4 に記録 |
| C | Muse Ember 1.1 Max | E2E・証跡・計画・安全境界 | **FAIL**（P0=0 / P1=1 / P2=4） | P1-1「外部 Platform の変更境界を4ファイルと証明できない」→ §2.4 に帰属を明記。B-278 は別レーン CLOSED PASS、B-275 は別レーンが現行変更を保持、B-274 は4ファイルのみの追加で他レーン変更を削除せず、全体復元なし。公開最終確認時に B-275/B-278 の最新状態も再確認（§6）。→ **再確認 PASS（P0=0 / P1=0 / P2=3）** |
| D | SubQ Savant 1.4 Max | 敵対的横断 | **PASS**（P0=0 / P1=0 / P2=8） | ブランチ未作成 → `feat/b274-kantalab-life-combat-boss-showcase` 作成済み。欠落参照の Visual QA 記録を作成。帰属・AI top4 定義・最新版根拠を検証記録へ追記。モバイルライトボックス巡回とアニメ一覧の画像34点個別検査は非ブロッキング（全52点はドロワー/ライトボックスで検証済み） |

- C の P2 対応: favicon 404 を除外した旨を明記（§1/§3）、モバイルカード証跡と1列 assert を追加（§3/§4）、AI 検索は「top4 14/14・1位 9/14」と明記、E2E は src 変化待ち・`distinctSrcCount` 検証を追加。
- A/C の再確認・B/D の初回はいずれも Read-Only で、編集・テスト実行・サーバー起動は行っていない。最終状態は全 4 班 **P0=0 / P1=0**。

---

## 6. `main` 統合・公開環境最終確認

- **main 統合**: merge lease `lease-0afff2707cea` 取得。`main` の他レーン dirty 5 件（B-260 docs、commander memo、jinarashi dir、cooking-models `__pycache__` 等）は未接触のまま、B-274 ブランチ（コミット `efa15405`）を `--no-ff` で統合 → **統合コミット `b022e781`**。統合後も他レーン dirty 5 件は変更なし。
- **共有 mc-live-hub `:8002` 再起動**: `start-mc-live-hub-only.ps1 -Restart -RepoPath <main>` で `:8002` のみ再起動（`.env` の `MC_REPO_PATH` と同一の main リポジトリを明示指定）。旧 8002 プロセスを停止し新 8002 プロセス（PID 21060/10044）が起動、他 Platform サービス（site_hub `:8780` PID 25384/19088）は PID・起動時刻とも不変。`.env`・他サービス・cloudflared は未変更。
- **公開 API／メディア**（`b274_verify.py --base https://knt5.com --repo <main> --mode public-after-merge` → `%LOCALAPPDATA%\Temp\opencode\b274-public-verify.json`）: `ok=true`。`/api/lab/catalog` feature_count **71**（main 側の既存分＋新 3）、新 3 件が先頭 index 0/1/2、shots 17/15/20、52/52 メディア HTTP 200/Content-Type/nosniff/SHA一致・Animated WebP確認、禁止語ヒット 0。AI 検索 14/14 が top4 内（1位 9/14）。
- **公開最終 E2E**（`kantalab-e2e-b274.mjs --baseUrl=https://knt5.com --outDir=<main shots> --repoMode=main-env-after-merge`）: **`ok:true`**、`startedAt=2026-12-19T03:49:15.805Z` / `finishedAt=2026-12-19T03:49:51.415Z`、Chrome 159、apiCatalog featureCount=71。
  - Desktop: 先頭3カード index 0/1/2（生活職 全17件 / 戦闘職 全15件 / ボス 全20件）、横溢れ 0、壊れ画像 0。
  - ドロワー: 全サムネイル 17/15/20、distinctCaption/distinctSrc 17/15/20、失敗 0。ライトボックス: 1/N→N/N（distinctSrcCount 17/15/20、failures=0）。
  - アニメーション一覧: 総カード数 199、新規アニメ 18/18 ロード、壊れ画像 0、横溢れ 0。
  - Mobile: 先頭3カード index 0/1/2、1列（`gridColumns=1`）、横溢れ 0、壊れ画像 0、3ドロワー全サムネイル 17/15/20。
  - コンソールエラー 0・ページエラー 0・HTTP≥400 0・失敗リクエスト 0・ignoredFaviconErrors 0。
  - `docs/audits/2026-12-19-B-274-kantalab-shots/e2e-result.json` と PNG 16 枚を公開最終実行結果で更新し、ローカル `:8014` 実行は `e2e-result-local-8014.json` として保存。
- **他レーン併存の最終確認**: B-278 は CLOSED PASS のまま、公開 `/progress/` に `sortTabs` が存在。B-275 は別レーンが実装中（Platform 変更は保持・未変更）。公開最終確認時点で main に B-275/B-234b 証跡が未統合のため、main 参照の共有 `:8002` では TV ショーケースの shots が 0 となる（B-275 レーンが自 worktree 参照で検証していた間は 13 表示。同レーンの統合・再起動で 13 表示へ戻る過渡状態であり、B-274 は他レーン変更を削除・改変していない）。B-274 の公開検証・E2E はこの併存状態の上で PASS。
- **保護対象**: 本番・`pins.json`・本番 DB・`secrets/`・`.env` 値・ゲーム本体/リソースパック・検証スロットは未変更。`STATUS.md`/`NEXT-CONTEXT.md` は main 側で本統合後に更新。
- **片付け**: 専用 `:8014` は停止済み。merge lease 解放、`lane-done`、worktree/ブランチ削除を実施（完了）。

---

## 7. 安全境界・残課題

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）、`distribution/client-installer/pins.json`、本番 DB/playerdata、`secrets/`、`ai-worker/`、`.env` の値、ゲーム本体コード・リソースパック・検証スロットは未変更・非出力。人 OP 名は使用・記録していない。
- 外部 Platform は git 管理外・他レーン共有。変更前バックアップを `%LOCALAPPDATA%\Temp\opencode\b274-kantalab-backup\` に保存し、既存行・他レーン変更を保持した外科的編集のみ実施（全体復元は禁止）。B-278/B-275 等の他レーン変更は現行保持を確認済み（§2.4・§6）。
- 追加メディアは既存の実機検証済み証跡の参照（再撮影・再エンコードなし）。既知の軽微な UI 省略（B-245c の一部 `…` 省略、HUD 重なり等）は既存メディア由来の非ブロッキング P2/P3。
- 非ブロッキング残課題: テスト強化提案（ゴールデンキャプション固定・競合混在 AI 順位テスト）、モバイルライトボックス前後移動の E2E 追加、アニメーション一覧の画像 34 点個別ロード検査、パトロール C の残 P2（共有 Platform の帰属は計画書・差分記録への依拠）。いずれも全 52 点の閲覧・公開安全・統合ゲートは別途検証済みのため本バッチの完了はブロックしない。
- 他レーン過渡状態: B-275 は実装中で main 未統合のため、共有 `:8002` の TV ショーケース shots 0 は同レーンの統合・再起動で解消される（§6）。
