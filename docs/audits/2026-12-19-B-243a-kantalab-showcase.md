# B-243a KantaLab QoL ショーケース検証記録（2026-12-19）

- **状態**: `CLOSED PASS`（2026-12-20 00:28 JST：最終メディア／独立パトロール4体・Visual QA／`main` 統合／共有 `:8002` 再起動／公開 `https://knt5.com/progress/` 最終確認まで完了）
- **計画書**: [B-243A-KANTALAB-QOL-SHOWCASE](../batches/B-243A-KANTALAB-QOL-SHOWCASE.md)
- **ブランチ / worktree**: `feat/b243a-kantalab-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243a-kantalab-showcase`（起点 `main` `a6d7721d`）
- **外部反映先**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / `https://knt5.com/progress/`）
- **メディア保存先**: `docs/audits/2026-12-19-B-243a-qol-showcase/`（最終 **25メディア**＋コンタクトシート＋manifest＋capture-report＋`tools/`＋E2E成果物）

---

## 1. 実装内容

### 1.1 実機クライアント撮影（`fugu-companion-fabric` / `distribution`）
- 新規 `B243aQolShowcaseBotScenario.java`：実機 Fabric Companion ClientBot の OP ボット `fugubot1` で E-01/E-02・Q-01〜Q-23 を実際に発火させ、`Screenshot.takeScreenshot` で静止画と連番フレームを取得するシナリオ。`FuguClientBotMod.java` に `b243a-qol-showcase` 登録、`real-client-test.ps1` に既定 `TimeoutSec=600` 分岐を追加。
- 撮影モード:
  - 通常: カード1→5を撮影（run5 取得時は静止画14・クリップ12、c5-05 除外後の最終公開は静止画13・アニメ12）。フォーカス実行は `FUGU_BOT_B243A_FOCUS=creeper`（Q-12 補完）、`polish`（Q-12 含む補完）、`dragon`・`fire`（補完専用）。
  - 補完（`FUGU_BOT_B243A_FOCUS=dragon|fire`）はドラゴン静止画・Q-20 炎上クリップ専用。
  - `polish`/`creeper` の Q-12 は `FUGU_BOT_B243A_Q12_ORIGIN`・`FUGU_BOT_B243A_Q12_BIOME` で探索原点・バイオームを指定できる。
- 検証スロット設定（撮影中のみ一時変更、終了後に復元）:
  - `slot-2` / `slot-3` に最新ビルドの対象 JAR をステージし、QoL 保護 SPI が旧プロバイダ JAR・未統合プラグインでフェイルクローズにならないよう、撮影中のみ既存 `Fugu*.jar` を退避して最小構成にした（最終の Q-12 フォーカスは FuguQoL 単体の standalone safe=true 構成）。
  - Q-18 用 `periodic-announcements.interval-minutes: 1` の検証用設定、`spigot.yml` `thunder-chance: 500`（Q-19 天候雷用）、FuguCore Companion HUD 一時無効化、`slot-2` の `view-distance=3`/`simulation-distance=3`・`paper-world-defaults.yml` `delay-chunk-unloads-by: 0s`（Q-12 撮影時のみ）、クライアント `install.properties` `updateCheck=false` を一時適用。退避ファイル・設定は SHA-256 記録のうえ復元した。

### 1.2 KantaLab（外部 `Platform/services/mc-live-hub`）
- `collector.py`: `_CURATED_BATCH_FEATURES` 先頭に5カード、`_DATES`・`_COMMANDS`・`_SHOT_SPECS`（最終25メディア、各カード アニメ→静止画順）を追加。`B-243A-1`〜`5` は shot_specs パス（`b-243a-1/`〜`b-243a-5/`）の一致フォールバックで実リポジトリでも先頭5件として採用される。公開文面はプレイヤー向け日本語のみ。
- 公開コマンド日本語化: `/qol`「QoL設定と個人設定の確認」、`/beds`「登録済みベッドの履歴管理」、`/chunkloader`「燃料チャンクローダーの管理」（`play=life`、OP 専用 `diag`/`ops resolve`/`inspectstick` の生 usage を非公開化）。実 `plugin.yml` 回帰テストを追加。
- `lab.js`: `SHOWCASE_MEDIA_FEATURE_IDS` に新5 feature id を追加。
- `ai_search.py`: 5カード向け検索シノニム群を追加。
- `tests/test_collector.py` / `tests/test_ai_search.py`: curated 件数 73→78、先頭一覧更新、新規テスト（5カード登録順・件数 3/5/6/7/4・kind・キャプション完全一致・メディア HTTP 200/Content-Type/nosniff/バイト一致・公開安全・禁止語・コマンド日本語回帰）と AI 検索テストを追加。
- 外部 Platform は共有・非 git のため、変更前バックアップ（`b243a-kantalab-backup*`）との差分確認のうえ外科的編集のみ実施。他レーン変更を保持。

### 1.3 5カード / 最終25メディア（実測は `media-manifest.json`）
- `B-243A-1` `feat-qol-enchant-anvil-showcase`（play=life）: E-01 手持ち修繕 / E-02 金床の上限超え — 3点（anim 2 / img 1）
- `B-243A-2` `feat-qol-player-assist-showcase`（life）: Q-01 耐久警告 / Q-02 予備トーテム自動補充 / Q-03 金床修復 / Q-04 道具への自動切替 / Q-05 攻撃貫通 — 5点（2 / 3）
- `B-243A-3` `feat-qol-world-build-showcase`（life）: Q-06 耕地保護 / Q-07 両開きドア / Q-08 ドアノック / Q-09 日照センサーエレベーター / Q-10 コンクリートミックス / Q-11 透明額縁 — 6点（4 / 2）
- `B-243A-4` `feat-qol-survival-fun-showcase`（combat）: Q-12 クリーパー復元 / Q-13 野良猫 / Q-14 ウーパールーパー永続化 / Q-15 雪合戦 / Q-19 雷雨時の落雷 / Q-20 転がり消火 / Q-21 エンダーマン対策 — 7点（3 / 4）
- `B-243A-5` `feat-qol-server-utility-showcase`（life）: Q-16 ドラゴン討伐報酬 / Q-17 複数ベッド履歴 / Q-18 定期アナウンス / Q-22 燃料チャンクローダー / Q-23 調査ログ棒 — **4点（1 / 3）**。Q-23 は検証スロットに履歴管理プラグインが無く、発行ガイダンス/エラー文に内部プラグイン名が露出するため**メディアを公開せず本文で説明**する（Q-23 の説明と「メディア未収録」注記を本文・specs に記載）。
- 合計: **25点（Animated WebP 12・PNG 13）**、実測仕様は `media-manifest.json`。Animated WebP はすべて 960×638・複数フレーム・VP8X ANIM・2 MiB 未満。PNG は実機 1084×720 のまま（縮小なし）。コンタクトシートは `contacts/contact-b-243a-{1..5}.jpg` と `contacts/contact-animations-{1,2}.jpg`。

### 1.4 検証中に修正した Q-12 実装不具合（`fugu-qol`）
- `ChunkSealTracker.MAX_CELLS_PER_CHUNK` を 2048 → **4096**、`CreeperRestorePlanner.scanDeadlineExceeded` の走査期限を 4ms → **25ms**、SQLite DDL の `creeper_chunk_provenance.cell_count` CHECK を 2048 → **4096** に修正（通常の平地チャンクは natural-24 スナップショットが上限 2048 を超え、Q-12 が通常地表で封印不能だったため）。`CreeperStore` の上限コメント・エラーメッセージも `4096` へ統一。
- 既存 `user_version=1` DB 向け migration を `QolDatabase` に追加：単一トランザクションで旧 `creeper_chunk_provenance` をリネーム→CHECK 4096 の新 DDL 作成→既存行を保持コピー→旧テーブル削除→canonical schema 検証＋`foreign_key_check`→コミット（失敗時はロールバック）。旧 CHECK 2048 の既存 DB でも再起動後に封印を保存できる。
- テストは **3ファイル** を更新：`CreeperRestorePlannerTest`（走査期限 25ms）、`CreeperStoreTest`（2049件受理・4097件拒否・上限メッセージ）、`QolDatabaseTest`（既存行保持・3000件受理・4097件拒否・FK復元を検証する migration テスト1件を追加）。
- `:fugu-qol:test` **420件 / 失敗0 / エラー0 / スキップ1**（`PlayerDatVerifierTest` の symlink 環境依存 skip）、`:fugu-qol:jar` BUILD SUCCESSFUL。

---

## 2. 実機撮影の実行経過と最終素材の出所（正直な記録）

検証スロットの状態やシナリオの不具合を段階的に修正し、最終素材を実機実行から構成した。**合成・推測・他素材流用はなく、すべて実クライアント（Fabric Companion ClientBot）の OpenGL フレームバッファ取得**である。

| 実行 | スロット | 結果 | 主な内容 |
|---|---|---|---|
| run1 | slot-3 | FAIL（c2-03で停止） | 旧プロバイダ/未統合プラグインで QoL SPI が UNKNOWN フェイルクローズ。原因を特定し最小構成へ |
| run2 | slot-3 | FAIL（c2-05で停止） | SPI 正常化で E-01/Q-03 等 PASS。クライアントにスコアボードタグ未同期で `findEntity` 失敗 |
| run3 | slot-3 | FAIL（c4-06で停止） | カード1〜3と c4-01〜c4-04 PASS。Q-19 天候雷未検出、Q-20 着火タイムアウト等 |
| run4 | slot-3 | FAIL（c4-06で停止） | 天候雷検知、c4-01 再訪チャンク非復元、Q-20 で死亡。修正継続 |
| run5 | slot-3 | 26/26ファイル取得・主要PASS、softFail 2件 | カード1〜5の全ファイル取得。c4-01 水域対象で復元未確認、c5-01 ドラゴン未ロード |
| 補完A | slot-2 | 補完PASS | `dragon` フォーカスでエンド島 `/summon minecraft:ender_dragon` の実体を撮影（ボスバー/討伐報酬受領画面は未収録・本文明記） |
| 補完B | slot-2 | 補完PASS | `fire` フォーカスで Q-20 三人称撮影。ネザーラック上の火→火ブロック除去→3回スニーク消火＋煙 |
| 再撮影1 | slot-2 | 4点PASS | `polish` で c1-03（金床投入済みGUI→XP60→12、**コストが高すぎます！表示から取り出し**）、c3-01（きれいな耕地）、c3-02（閉扉→開扉）、c3-03（ダークオーク扉＋1tick煙）を再撮影 |
| c4-01 検証 | slot-2 | 原因特定 | `[q12-debug]` ログで、Q-12 の封印スナップショット上限（2048）・走査期限（4ms）・対象チャンクと全爆発候補が封印済みであること等を実測特定。最終的に上記 1.4 の実装不具合修正＋開けた平原での再撮影へ |
| 最終 c4-01 | slot-2 | **PASS** | 開けた平原をテスト用に再生成し、クリーン JAR（上限4096・期限25ms・SQLite移行込み）で `clip:c4-01-creeper-recover` PASS：対象 grass_block `(3007996,77,3008028)` が破壊→約10秒後に復元、78フレーム・5fps・15.6秒。上段見下ろしカメラでクレーター→全セル復元を目視確認（`20261219-235942-slot-2-p45248-b243a-qol-showcase`） |

### 2.1 最終素材の対応
- 最終25点の各メディアの出所は `capture-report.json` の `finalMediaSources`（run5 / polish / 最終 c4-01 / dragon / fire）に記録。run5 の未復元クリップ・未映り静止画・弱クリップは各証跡ディレクトリに退避名で残置。
- VQA／パトロール指摘への修正:
  - **c1-03**: 金床投入済み2スロット＋出力剣＋XPレベル60（クライアント表示は赤「コストが高すぎます！」）→後半 QUICK_MOVE で取り出し XPレベル12（48レベル消費）が連続で映るクリップへ差し替え。公開文面は「通常は『コストが高すぎます！』と表示される40超の組み合わせでも成果物を取り出せる」旨を明記。
  - **c3-01**: 水穴・白煙のない広い耕地 `farmland[moisture=7]` 中央での静止画へ差し替え。
  - **c3-02**: 閉じた両開き扉を先に映し、途中で開くクリップへ差し替え。
  - **c3-03**: ダークオーク扉＋背景暗色ブロック、左クリック1tick後撮影へ差し替え（煙の可視性は演出・目視のみ）。
  - **c2-03**: キャプションを「損傷した金床と鉄インゴットを手にした実機スクリーンショット。金床を右クリックして修復する場面です。」へ実画面に即して修正（「修復前後の状態」表現を撤回）。
  - **c2-02**: オフハンド枠の変化はクライアント観測不可（`emptyOffhandObserved=false`）のため、キャプション/仕様を「蘇生後の吸収ハート・体力と所持トーテム数の変化」へ修正。
  - **c5-04**: キャプションに実測仕様（`960×638・10fps・2.000秒・ループ`）を追記し、当時の一覧が `PAUSED_EMPTY` 観測だったことに合わせ「読み込みを続けさせられます」表現を「設置済みローダーへの給油と燃料追加後の一覧表示」へ弱めた。
  - **c5-05**: CoreProtect 未導入環境のエラー文に内部プラグイン名が写ったため公開メディアから削除。カード5は4点（anim1＋img3）とし、Q-23 は本文・specs の説明と「メディア未収録」注記のみとした。
  - **Q-19**: 公開文面の「通常の落雷に加えて追加の落雷が走る」断定を「雷雨時に落雷が起こりやすくなる仕組み」へ弱め、detail に「追加分の落雷を個別に判定した比較映像は収録していません」と明記。c4-05 キャプションは「雷雨の中、石床へ落ちる落雷」。
  - **c5-01**: 暗いエンドの空を飛ぶドラゴンのみ収録（ボスバー・討伐報酬受領画面なし）を本文・キャプションで明記。

### 2.2 実測された主張と限界（正直な注記）
- E-01: damage 600→440（スニーク＋使用パルス、XP30レベル）、E-02: 金床出力 diamond_sword @xpLevel=60 → 取得で 60→12。
- Q-01: 残耐久警告 ActionBar を撮影。Q-02: 致死的ダメージで蘇生、`totalTotems 2→1`（1消費・予備補充）、absorption 確認（オフハンド空の瞬間はサーバー次tick補充のためクライアント不可視）。
- Q-03: damaged_anvil→chipped_anvil 修復、Q-04: 石掘削後に diamond_pickaxe 自動切替、Q-05: 攻撃貫通でダメージ増加。
- Q-06: farmland 維持、Q-07: 閉扉→両開き、Q-08: 左クリック直後1tickの煙（**煙の可視性は目視のみ**）、Q-09: +4.0 上昇、Q-10: white_concrete/水位減少、Q-11: 非表示⇔再表示。
- Q-12: 最新キャプションメディアの復元 PASS（出所は `capture-report.json`）。Q-13: 猫 dist 2.00m（4.5秒観察）、Q-14: ウーパールーパー観察（**永続化のクライアント再読取は未実施**）、Q-15: 雪玉4投・ダメージなし、**Q-19: 雷雨中の落雷を撮影（追加落雷の発生自体を個別判定した証跡は未取得）**、Q-20: 炎上→3回スニーク消火、Q-21: 草ブロック残存＋通常AIエンダーマン（5.5秒観察）。
- Q-16: ドラゴン実体撮影のみ（討伐報酬受領画面・ボスバーは未収録）、Q-17: `slept1=true slept2=true`・`/beds list` 2件、Q-18: 定期アナウンス文面、Q-22: coal 16→15、`/chunkloader list` の状態表示（燃料反映直後のため状態名は更新前 `PAUSED_EMPTY`）、Q-23: メディア未収録（本文のみ）。
- カタログ実件数は **76件**（curated 定義は 78 だが、既存 B-137/B-138 が docs/batches 未配置のため採用されない。B-243A 起因の退行ではない）。

### 2.3 スロット保護・復元
- `slot-3` / `slot-2` の撮影時に退避した JAR・ディレクトリ・設定（`server.properties` SHA `6dd5476b…`、`config/paper-world-defaults.yml` SHA `9d69eab8…`、`spigot.yml`）は SHA-256 一致で復元（`RESTORE_VERIFY_OK`、`slot-2` 41 JAR、`slot-3` 44 JAR）。最終テスト後に `slot-2` はベースライン（FuguCore `b0d4b293…` / EnchantBridge `9ccfd583…` / FuguQoL `cb994a36…`・各ディレクトリ）へ復元し、`lease-bd5f6ad5c87b` を解放、`slot-3` も復元・リース解放済み。検証スロットのワールドはテスト撮影で生成・変更されたテストデータのみで、本番データには未接触。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業枝で未編集。
- 保護対象（本番 `26.2 - コピー`、`pins.json`、本番 DB/`playerdata`/`bags.yml`、本番 Gateway/playit、`secrets/`、`ai-worker/`、`.env` の値、人間 OP 名5名）は未接触・非出力。

---

## 3. 単体テスト・ローカル検証・E2E

| ゲート | 結果 | 内容 |
|---|---|---|
| `:fugu-companion-fabric:compileClientBotJava` | **PASS** | BUILD SUCCESSFUL（ClientBot シナリオ登録） |
| `:fugu-qol:test` / `:fugu-qol:jar` | **PASS** | 420 tests / failures 0 / errors 0 / skipped 1（環境依存 symlink）、JAR ビルド成功（Q-12 上限・期限・SQLite移行修正込み） |
| KantaLab `pytest -q -p no:cacheprovider` | **PASS** | **257 passed**（最終キャプション更新後、生ログ `pytest-local-final.txt`） |
| `node --check src/mc_live_hub/web/lab.js` | **PASS** | exit 0 |
| 専用ローカル `:8013` API/AI検証 | **PASS** | `ok=true`。カタログ76件・先頭5カード index0〜4（3/5/6/7/4点）・25/25メディア HTTP200・SHA一致・VP8X ANIM・禁止語0・AI検索14/14 top4・14/14 1位。結果: `api-ai-verify-local-8013.json` |
| 実ブラウザ E2E（Desktop/Mobile、`kantalab-e2e-b243a.mjs`） | **PASS** | `e2e/e2e-result.json` の `ok=true`。先頭5カード index0〜4、件数 3/5/6/7/4、全ドロワー・ライトボックス移動、アニメ12/12読込、Mobile1列、横溢れ0、壊れ画像0、コンソール/ページ/HTTP/失敗リクエスト0。スクリーンショット22枚を `e2e/` に保存 |
| 公開 `https://knt5.com` API/AI検証 | **PASS** | `api-ai-verify-public.json` の `ok=true`（2026-12-20 00:25 JST、catalog `v-e536dd454bfa73aa`）。カタログ76件・先頭5カード index0〜4（3/5/6/7/4点）・25/25メディア HTTP200/SHA一致/VP8X ANIM・禁止語0・AI検索14/14 top4・14/14 1位（全14件 status 200） |
| 公開 実ブラウザ E2E（Desktop/Mobile） | **PASS** | `e2e-public-result.json` の `ok=true`（`baseUrl=https://knt5.com`、2026-12-20 00:27〜00:28 JST、catalog `v-e536dd454bfa73aa`）。先頭5カード index0〜4・件数 3/5/6/7/4・ドロワー/ライトボックス/アニメ12/12・Mobile1列・横溢れ0・壊れ画像0・コンソール/ページ/HTTP/失敗リクエスト0 |

再現用スクリプトは `docs/audits/2026-12-19-B-243a-qol-showcase/tools/` に保存（`b243a_process_media.py`、`b243a_anim_contacts.py`、`b243a_build_capture_report.py`、`b243a_verify.py`、`kantalab-e2e-b243a.mjs`、ステージング/復元スクリプト）。

---

## 4. 独立パトロール・Visual QA

### 4.1 初回ラウンド
- 独立パトロール（Read-Only 新規・Ember 1.1 Max×3＋SubQ Savant 1.4 Max×1）:
  - A（ClientBot シナリオ・保護境界）: **PASS**（P0=0 / P1=0、P2=5）
  - C（KantaLab テスト・AI検索・既存回帰）: **PASS**（P0=0 / P1=0、P2=5）
  - B（KantaLab 公開文面・キャプション・件数・公開安全）: **FAIL**（P0=0 / P1=4 / P2=4）— c5-05 エラー文/削除、c1-03 金床GUI、c4-01 未復元、`/qol`・`/beds`・`/chunkloader` 公開コマンド内部露出
  - D（メディア・計画・証跡の敵対的横断）: **FAIL**（P0=0 / P1=3 / P2=10）— Q-19 追加落雷断定、26/5 vs 25/4 分裂、E2E/API 旧文面、計画差等
- Visual QA（`gemini-4-neon-high`）: 初回 **FAIL**（P0=3 / P1=4 / P2=6）— c1-03 空GUI・c4-01 対象非表示・c3-02 全フレーム開扉（P0）、c3-01 水穴/白煙・c3-03 煙不可視・c5-05 内部エラー文・旧キャッシュ c5-01 文面（P1）。
- 上記指摘は 1.2 / 1.3 / 1.4 / 2.1 のとおり修正し、c1-03・c3-01・c3-02・c3-03・c4-01・c5-05・コマンド・文言・E2E 再実行対象を更新した。

### 4.2 最終再確認
- 独立パトロール4体（最終状態・Read-Only 新規、Ember 1.1 Max×3＋SubQ Savant 1.4 Max×1）:
  - **A**（ClientBot シナリオ・Q-12 修正・保護境界）: **PASS**（P0=0 / P1=0 / P2=3）— 旧上限コメント等の非ブロッキング指摘のみ。
  - **B**（KantaLab 公開文面・キャプション・件数・公開安全）: **PASS**（P0=0 / P1=0 / P2=4）— 最終25点・カード5 4点・c1-03/c2-02/c2-03/c3-01〜03/c4-01/c5-04/Q-19/Q-23・公開コマンド日本語・内部語0を確認。
  - **C**（テスト・AI検索・メディア証跡）: **PASS**（P0=0 / P1=0 / P2=3）— 25点の実在/SHA/寸法/フレーム/fps/尺と manifest・capture-report・E2E・API の一致を確認。指摘に合わせ capture-report の平原表記統一・§1.1の件数限定・pytest生ログ `pytest-local-final.txt` 保存を反映。
  - **D**（敵対的横断）: 初回 **FAIL**（P0=0 / P1=1 / P2=0：計画・監査記録の migration・3テストファイル記述不足）→ §1.4・計画§1を明記 → **再確認 PASS**（P0=0 / P1=0 / P2=0）。
  - 最終判定: **A/B/C/D 全4体 PASS（P0=0 / P1=0）**。非ブロッキング P2 は妥当性を確認し、記録または反映済み。
- 最終 Visual QA（`gemini-4-neon-high`、Read-Only）: **PASS**（P0=0 / P1=0 / P2=4）。最終コンタクトシート7枚（カード5＋アニメ2）と E2E スクリーンショット22枚を目視確認。c4-01 はサンプル4フレームでクレーター→復元が判別可能、c1-03（投入済みGUI・XP60→12）、c2-02、c3-01〜03、c5-04、Q-23 非掲載とカード5 4点、Desktop/Mobile のカード件数 3/5/6/7/4・ドロワー・ライトボックス・アニメ表示・崩れ/内部語露出なしを確認。P2 はいずれも非ブロッキング。

---

## 5. main 統合・公開反映

- **merge リース**: `fugu-coord acquire -Resources merge` → `lease-bb94168839cd` 取得、`check-main-clean` で `main` クリーン（`clean=true`）を確認。
- **作業ブランチのコミット**: `7424373c`（feat(B-243a) 実機メディア25点・シナリオ・Q-12修正・検証記録）。最新 `main` `6c6be975` を作業ブランチへマージして `1d860d74`（`real-client-test.ps1` は B-288 の `chat-input-ui` 分岐と本件 `b243a-qol-showcase` 分岐が両立）。マージ後に `:fugu-qol:test :fugu-companion-fabric:compileClientBotJava` を再実行し **BUILD SUCCESSFUL**。
- **`main` 統合コミット**: `5bb16ba6` `merge(B-243a): KantaLab QoL 5カード実機メディア・検証・Q-12修正を統合`（`git -C C:\Users\12100f\Desktop\じさく merge --no-ff`、競合なし）。
- **共有 `mc-live-hub`（`:8002`）再起動**: 旧 PID `48532` / `50688` を停止し、新 PID `37828`（子 `13388`、2026-12-20 00:25:06 JST 起動・`mc-live-hub.json` 更新）へ切り替え。`site_hub`（PID `25384` / `19088`）ほか他 Platform サービス PID は不変。`http://127.0.0.1:8002/api/lab/catalog` は 76件・先頭5カード 3/5/6/7/4 点。共有設定・`.env` の値は非表示・未変更。
- **公開最終確認（`https://knt5.com/progress/`、最終再起動後の 2026-12-20 00:25〜00:28 JST）**:
  - API/AI検証 `api-ai-verify-public.json`: **`ok=true`**。catalog `v-e536dd454bfa73aa`・76件、先頭5カード index0〜4、**25/25メディア HTTP 200・Content-Type/nosniff・SHA一致・VP8X ANIM**、禁止語ヒット0、**AI検索 14/14 が上位4件・14/14 が1位**。
  - 公開実ブラウザ E2E `e2e-public-result.json`: **`ok=true`**（`baseUrl=https://knt5.com`）。先頭5カード 3/5/6/7/4、ドロワー・ライトボックス・アニメ12/12・Mobile1列・横溢れ0・壊れ画像0、コンソール/ページ/HTTP/失敗リクエスト 0。
  - 公開安全: 公開 `/progress/` HTML と API カタログ・キャプションに内部語・プラグイン名・ボット名・パス・ポート・人間 OP 名の混入なし（禁止語スキャン0件）。Q-23 はメディア非掲載＋本文注記、Q-19 は追加落雷断定なしを維持。
- **計画・監査記録**: 本追記と `docs/batches/B-243A-KANTALAB-QOL-SHOWCASE.md` の `CLOSED PASS` 化を `main` の統合記録コミットとして反映。
- **片付け**: 検証用ローカル `:8013` は停止済み（8002とは別）。`slot-2` / `slot-3` は SHA-256 復元・VERIFY 済みでリース解放済み。`merge` リース `lease-bb94168839cd` を解放し、レーン `ses_d92b786a3ffeCPSlwN7ML2eMN5` を `lane-done`、作業 worktree を削除（統合済みブランチを保持したままクリーンアップ）。保護対象（本番・`pins.json`・本番 DB/`playerdata`/`bags.yml`・本番 Gateway/playit・`secrets/`・`ai-worker/`・`.env` の値）は未接触・非出力。
