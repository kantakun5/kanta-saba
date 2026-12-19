# B-245b Fugu Life Wave 2 Slice 2B 検証記録

- **作成日**: 2026-12-19
- **状態**: **`CLOSED PASS`**（単体テスト・2-Bot ライブ 2 回連続・実クライアント即時反映＋Visual QA・独立パトロール・検証スロット完全復元まで完了）
- **計画書**: [B-245b-SLICE2B-CONTAINER-REWARDS.md](../batches/B-245b-SLICE2B-CONTAINER-REWARDS.md)
- **親計画（凍結・未改変）**: [B-245-FUGU-LIFE-REBORN.md](../batches/B-245-FUGU-LIFE-REBORN.md) §3.2.2・§3.2.3・§3.4・§3.10・§4.3 Wave 2
- **前段**: [B-245b-SLICE2A-HARDENING.md](../batches/B-245b-SLICE2A-HARDENING.md)（`CLOSED PASS`・`main` 統合 `f60201e4`）
- **ブランチ / Worktree**: `feat/b245b-life-slice2b` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245b-life-slice2b`（起点 `main` `22185609`）
- **ユーザー確認（2026-12-19）**: Slice 2A 完了後の推奨次スライス「精錬・醸造の報酬導線接続と CLAIMED の即時反映」を「それやろう」で承認。追加確認: 精錬・醸造の **`RUNE_XP` 枝（職 XP の 30% を生活ルーン XP へ還元）を含める**で確定。

---

## 1. 結果サマリ

| ゲート | 結果 | 内容 |
|---|---|---|
| `:fugu-life:test` | **PASS** | **353 テスト / failures=0 / errors=0 / skipped=0**（38 クラス。Slice 2A の 335 件＋新規 18 件） |
| `:fugu-life:verifyLifeArtifacts` | **PASS** | `verdict: PASS failures=0` |
| `:fugu-companion-fabric:compileClientBotJava` / `:test` | **PASS** | UI シナリオ更新後もコンパイル・テスト成功 |
| 2-Bot ライブテスト（`b245b-life-slice2b`・`slot-3`） | **PASS（2 回連続）** | Run1 `20261219-021839-custom-p14012` / Run2 `20261219-022033-custom-p22628`。各 `pass=true`・9/9 ステップ・`fuguOrViaErrorCount=0` |
| 実クライアント UI（`b245b-slice1-ui`・`-RequireCompanion`） | **PASS** | `20261219-022227-slot-3-p15832`。`reportPass=true`・スクリーンショット 2 枚・Companion ゲート検証・`serverFuguErrorCount=0`・`statePush=immediate` |
| 独立 Visual QA（`gemini-4-neon-high`） | **PASS** | 熟練・採掘師「完了（受取可能）」→「受取済み」・受取/リロール無効・所持金 ¥530.24→¥4,530.24（+4,000.00）。異常なし |
| 独立パトロール（ember×3＋subq-savant×1＋修正後再パトロール） | **PASS** | A/B/C PASS、D の P1 1 件（日次依頼前提）＋P2 を修正後、再パトロール PASS。最終 P0=0 / P1=0 |
| 検証スロット復元（`slot-3`） | **PASS** | 2,280 ファイル SHA-256 一致（ok=2280 / diff=0 / missing=0 / extra=0）。lease `lease-cf1a24f1a683` 解放、一時バックアップ・台帳削除 |
| 保護対象 | **未接触** | 本番、`pins.json`、本番 Gateway/playit、本番プレイヤーデータ、凍結 3 文書、秘密情報、人 OP 名。検証ボットは `fugubot1`/`fugubot2` のみ、`slot-1` 未使用 |

### ビルド成果物（検証時ステージ JAR）

| JAR | Size | SHA-256 |
|---|---:|---|
| `FuguLife-0.1.0-LIFE.jar`（Slice 2B 新規ビルド） | 578,121 B | `BB5C17E34A79B2CC90F1AB2F81294DF748AE6EF25777259E6CB9A87A4A4AF7F8` |
| `FuguCombat-0.1.0-COMBAT.jar`（Slice 2A ビルド・未変更） | 842,091 B | `FAFF8FEDB6DE8FF36747E7A2778A3FEC1981B33C7C3E8A3E7315FB6A975A3805` |
| `FuguEnchantBridge-0.1.0-S10.jar`（Slice 2A ビルド・未変更） | 399,798 B | `480DE878222DC00504A9910A65E84A19FD4023697AB9C774F689BFEB4C364880` |
| `FuguRpg-0.1.0-S8.jar`（Slice 2A ビルド・未変更） | 464,909 B | `DF7C7205B866247469CC08D0C1A726A1494247F623A246B80AEA125DF494C8EB` |

※ `slot-3` ベースラインの `FuguCore` は B-215R 前の旧世代のため、Slice 2B で未変更の `fugu-combat`/`fugu-rpg` を最新 main ビルドで再ステージすると `TabDataSource` 依存で起動しない。検証では Slice 2A で実証済みの同一 JAR（未変更モジュール）をステージし、`FuguLife.jar` のみ Slice 2B 新規ビルドを配備した。本番・`pins.json` は未接触。

---

## 2. 実装内容

### 2.1 精錬・醸造の報酬導線（`fugu-life`）

**価格テーブル・活動キー（凍結設計 §3.2.2 の確定値）**
- `LifeContainerPricing`（新規）:
  - `miner_smelt`: `unitBaseMinor=600`（6 C） / `unitBaseXp=8` / `maxCount=64` / `pricingVersion=1` / `taxPolicyVersion="v1"` / `eligibleBranches={COIN_PAYOUT, JOB_XP, QUEST_PROGRESS, RUNE_XP}` / `byproduct=null` / `firstDiscovery=false`。入力は `LifeContainerLotModel.DEFAULT_FURNACE_INPUTS`（原鉱・鉱石・古代の残骸 22 種）。
  - `alch_brew`: `unitBaseMinor=1800`（18 C） / `unitBaseXp=24` / `maxCount=3` / 同枝 4 種 / `byproduct=null` 等。
  - `registerInto(ActionPricingTable)` で既存採掘 7 キー（`LifeMiningPricing.productionTable()` 不変）へ追加合成。採掘の `RUNE_XP` 除外・値は不変。
- `LifeCompanionUiService`:
  - `productionPricing = LifeMiningPricing.productionTable() + LifeContainerPricing.registerInto(...)`、`RegisteredSourceRegistry` に `("fugu_life", "smelt_batch", 3)` / `("fugu_life", "brew_batch", 3)` を追加。
  - `recordSmeltingActivity(UUID playerId, String inputMaterialName, String worldId, int x, int y, int z, int count, Instant completedAt)`: 素材検証（trim/upper 後 22 種、null/対象外は IAE）、count 1..64、fresh nonce の canonical parent `fugu_life:smelt_batch:v1:...`、operationId `smelt:<player>:<nonce>`、job `MINER`、4 枝。`ACCEPTED` 時のみ outbox 通知→`RUNE_XP` COMPLETED なら `reserved_rune_xp`（`gainedXp * 30 / 100` 切捨て）を `sourceKey="life_smelt"` で `LifeRuneXpSpi` へ還元（`DynamicLifeRuneXpSpi` が主スレッド移送）。
  - `recordBrewingActivity(UUID playerId, String worldId, int x, int y, int z, int count, Instant completedAt)`: count 1..3（外は IAE）、parent `fugu_life:brew_batch:v1:...`、operationId `brew:<player>:<nonce>`、job `ALCHEMIST`、4 枝、`sourceKey="life_brew"` で 30% ルーン XP 還元。
  - 採掘記録・依頼受取の既存挙動は不変。`QUEST_PROGRESS` は対象職の ACTIVE 依頼へ count 分進捗（既存 `LifeActivityService` の職一致ロジック）。

### 2.2 リスナー報酬接続＋`fugu_life:brew_rewarded`（`fugu-life`）

- `LifeFurnaceLotListener` / `LifeBrewingLotListener` に `(JavaPlugin, LifeCompanionUiService, LifePluginRuntime, Logger)` コンストラクタ追加（旧 `(JavaPlugin)` は sink なし互換）。
- **かまど**: 手動回収で `model.claimFurnace(...)` の戻り値 `claimed > 0` のときのみ、台帳保存後に `lot.inputKey()`・worldId・座標・`claimed`・`Instant.now()` を保持し、`runtime.submitDbTask` で `recordSmeltingActivity` を呼ぶ。自動化/競合/未印/非所有者/取出イベント単独/queue 飽和は記録なし（fail-closed）。
- **醸造**: pre スナップショットに `brew_rewarded`（`fugu_life:brew_rewarded` BYTE=1）を記録し、付与済み瓶はクレーム除外。実減少から `model.claimBrew(...)` の `claimed > 0` を収集し、台帳保存→実瓶（inventory＋cursor の同一 `brew_lot` 未 rewarded スタック）へ `brew_rewarded` を best-effort 付与→合計 claimed を最大 3 ずつに分割して `runtime.submitDbTask` で `recordBrewingActivity` を呼ぶ。`handleBrewComplete` でも `brew_rewarded` 付き瓶は新規生産対象外（再醸造・再利用の二重付与防止）。
- 契約テスト `LifeContainerLotListenerContractTest` を Slice 2B 配線（新コンストラクタ、`LifeCompanionUiService` 参照、`recordSmeltingActivity`/`recordBrewingActivity`、`brew_rewarded`、Currency/RuneXp/QuestClaim 直接参照なし、`FurnaceExtractEvent` 不使用等）へ更新。

### 2.3 CLAIMED 即時反映（`fugu-life` + clientBot）

- `LifePayoutDispatcher`: `Consumer<UUID> questSettledNotifier` 付きコンストラクタ追加（旧 4/5 引数互換）。`applyLifeQuestSlotTransition` がスロットを実際に 1 行更新（`CLAIMING→CLAIMED` / `QUARANTINED`）した場合のみ `player_uuid` を返し、`applyStatus` は Tx **COMMIT 成功後**に notifier を 1 回呼ぶ（Tx 内では呼ばない）。UNKNOWN_PENDING・CAS 敗北・非 LIFE_QUEST・acceptance 不在・再送・Tx 例外では呼ばない。notifier 例外はログして握り潰す。
- `LifeCompanionBridge.pushStateToPlayer(UUID)`: セッションがあるプレイヤーに対し DB エグゼキュータで最新 `STATE_PAGE` 群＋`HUD_SNAPSHOT` を構築し `runOnMain → deliverOutbound`。`deliverOutbound` に Bukkit world UID 一致ガード追加（既存 `canDeliverTo` と同一意味論）。オフライン・世代不一致・world 不一致は配送しない。
- `FuguLifePlugin`: dispatcher の notifier から `bridge.pushStateToPlayer(playerId)` を呼び、リスナーを新コンストラクタで配線。起動ログ・`plugin.yml`/`config.yml` コメントを Slice 2B へ更新（設定キー不変）。`FuguLifePluginConnectionProofTest` を新配線へ更新（禁止参照維持）。
- `LifeSlice1UiBotScenario`: `/life` 再オープン経路を撤去。受取クリック後 400 tick 待ちで即時 push により `CLAIMED(3)`・`claimable=false`・stateVersion 増加・gross/net 反映を確認し、失敗時は `statePush=immediate` 付き詳細で FAIL。2 枚目スクリーンショットは CLAIMED 確認後に撮影。

### 2.4 ライブ検証シナリオ（`distribution`）

- 新規 `b245b-life-slice2b.mjs`＋`overlays/b245b-life-slice2b.yml`（Slice 2A overlay と同一）。
- Step 1〜7 は Slice 2A 回帰（実依頼・採掘・受取・rune XP・反ファーム・`treasury_minor=0`）。
- Step 8（精錬）: RCON でかまど設置、`raw_iron`/`coal` 付与、Mineflayer の実 window click（shift-click）で手動投入（燃料は最後、即消費を許容）→ `iron_ingot` を手動回収（window を閉じて inventory 増加を確認）→ DB 検証。
- Step 9（醸造）: 醸造台設置、水入り瓶・ネザーウォート・ブレイズパウダー付与、手動投入→完成瓶（awkward）を手動回収→ DB 検証。ALCHEMIST の ACTIVE 依頼がある日のみ QUEST_PROGRESS/進捗 +1 を厳密検証し、ない日は note を残してスキップ（他項目は常時検証）。
- `budgetMs=10分`。コマンドによるスロット直接投入は行わない。

---

## 3. 検証詳細

### 3.1 2-Bot ライブテスト（`live-test.ps1 -Scenario b245b-life-slice2b -Target slot-3 -NoCoord`）

- 証跡: [live-test-run1.json](2026-12-19-B-245b-slice2b-evidence/live-test-run1.json) / [live-test-run2.json](2026-12-19-B-245b-slice2b-evidence/live-test-run2.json)（元ファイル `20261219-021839-custom-p14012` / `20261219-022033-custom-p22628`、gitignore 対象）。
- 両 Run とも `pass=true`・9/9 ステップ・`fuguOrViaErrorCount=0`・`newErrorCount=1`（`FuguProposalBridge` DEVELOPMENT secret 警告のみ）・server.properties/ops.json/FuguCore config バイト一致復元。
- 実測（Run1/Run2 共通）:
  - Step 2: day=2026-12-19 / def=1 / MINER slot=2 `e_miner_diamond` goal=3（新日抽選どおり）。
  - Step 3: 石 3 個採掘 → jobXp=12・依頼 COMPLETED・LIFE_PAY 3 行 CONFIRMED gross=net=900 treasury=0。
  - Step 4: QUEST_CLAIM → LIFE_QUEST gross=net=400,000 CONFIRMED・questStatus=3(CLAIMED)・ルーン XP +360（1200 の 30%）。
  - Step 6: 設置石破壊で parents 3→3・LIFE_PAY 3→3・jobXp 12→12、直後 natural 石で parents=4・jobXp=16・LIFE_PAY CONFIRMED。
  - Step 7: outbox 5 行すべて CONFIRMED・`treasury_minor=0`。
  - **Step 8**: 手動精錬 → parent `miner_smelt` job=0 count=1、`main_bps=10000` lv=1、claims `COIN_PAYOUT,JOB_XP,RUNE_XP` COMPLETED、`LIFE_PAY` gross=net=600 CONFIRMED treasury=0、MINER total_xp 16→24（+8）、FuguCombat `life-xp` +2 以上、`iron_ingot` 所持確認。
  - **Step 9**: 手動醸造 → parent `alch_brew` job=4 count=1、claims `COIN_PAYOUT,JOB_XP,QUEST_PROGRESS,RUNE_XP` COMPLETED、`LIFE_PAY` gross=net=1800 CONFIRMED treasury=0、ALCHEMIST total_xp 0→24（+24）、quest slot=1 progress 0→1（status=0、`i_alch_elixir`）、`life-xp` +7 以上、ポーション所持確認。
- 途中のハーネス修正（製品コード起因ではない）: ①石炭/ブレイズパウダーは投入直後に燃料として即消費されスロットが空になるため `acceptConsumedFuel` で許容。②コンテナ window 表示中の `bot.inventory.items()` は同期されないため、回収は window ミラーで空確認→window close→inventory ミラーで実数増加を厳密確認する方式に変更。③日次抽選で ALCHEMIST ACTIVE 依頼がない日は QUEST_PROGRESS 検証を条件付きスキップ。

### 3.2 実クライアント UI 検証＋Visual QA

- 証跡: [real-client-report.json](2026-12-19-B-245b-slice2b-evidence/real-client-report.json) / [real-client-summary.json](2026-12-19-B-245b-slice2b-evidence/real-client-summary.json) / [slice1-01-quests-completed.png](2026-12-19-B-245b-slice2b-evidence/slice1-01-quests-completed.png) / [slice1-02-quests-claimed.png](2026-12-19-B-245b-slice2b-evidence/slice1-02-quests-claimed.png)（元 `20261219-022227-slot-3-p15832-b245b-slice1-ui`）。
- `reportPass=true`・`clientExitCode=0`・`companionGateVerified=true`・`serverErrorCount=0`・`serverFuguErrorCount=0`・`config/properties/ops` バイト一致復元。
- ステップ: `join_life_mode` / `mine_pickaxe_ready` / `mine_blocks`（mined=10） / `life_screen_open` / `quests_claimable_visible`（questsCount=3、slot2 熟練・採掘師 3/3 COMPLETED） / `quest_claim_ui_click`（outcome=1、reasonCode=OK、stateVersion 11→13、statusWireAfter=3(CLAIMED)、rewardMinor=400000、gross 3000→403000、net 3000→403000、`statePush=immediate`、clickAttempts=1） / `cleanup`。
- **Visual QA（`gemini-4-neon-high`）PASS**: 画像1 熟練・採掘師「完了（受取可能）」・受取有効、画像2「受取済み」・受取/リロール無効・所持金 ¥530.24→¥4,530.24（+4,000.00）、3 依頼表示・文字化け/重なり/別画面/トースト被りなし。軽微な残課題は UI の省略記号（左パネル見出し「生…」等）と依頼タブに「本日の収入」表示自体がない点（HUD と経済タブで確認）。

### 3.3 独立パトロール

- **A（価格・活動記録・RUNE_XP 還元）PASS**（P2=3）: 価格値・枝・版・入力検証・parent/operationId/evidenceDigest・ルーン DB 読取/SourceKey/30%・スレッド/例外安全を確認。P2: ルーン配送失敗の無ログ、境界テスト追加余地、正規化入力の digest 注記。
- **B（リスナー報酬・brew_rewarded）PASS**（P2=5）: claimed>0 のみ記録、台帳保存→投入順序、主スレッド/DB executor 分離、brew_rewarded の pre/生成側ゲート、悪用経路（再投入・分割・合流・カーソル）で二重付与なしを確認。P2: スタック > remaining の丸ごと skip、DB 分割ループ単一 try、未印瓶カウントに rewarded 未考慮、旧コンストラクタでもスタンプ、契約テストの振る舞い検証不足。
- **C（CLAIMED 通知・Bridge push・配線・UI 即時検証）PASS**（P2=4）: COMMIT 後通知条件・Tx 内非呼び出し・notifier 例外安全、pushStateToPlayer のセッション/オンライン/世代/ワールド検証、Plugin 配線/onDisable 順序、再オープン撤去と 400 tick 検証を確認。P2: HUD RuntimeException が state frames を巻き添えにし得る、notifier Error の catch 範囲、負系テスト不足、`bridge` 非 volatile。
- **D（ライブシナリオ・横断）**: 初回 FAIL（P1=1: Step 9 が当日 ALCHEMIST ACTIVE 依頼必須）＋P2 6 件（outbox 一次結合、cursor プロパティ、life-xp 判定、brew parent count、計画 Step 番号、test 申告）。→ シナリオ・計画書を修正し、実サーバー 2 連 PASS で実証。さらに実機で判明した燃料即時消費・window ミラー同期の修正後に再パトロールを実施し **PASS**（P0=0 / P1=0 / P2=6）。前回 P1/P2 の全件反映、`acceptConsumedFuel` の誤成功防止、window close 後の inventory 実数確認、Step9 potion ベースライン、実機証跡との全項目一致を確認。

---

## 4. 残置 P2（非ブロッキング）

1. **ルーン還元の配送失敗可観測性**: `recordSmeltingActivity`/`recordBrewingActivity` の RUNE_XP 枝は受理済み後に DB 読取/SPI 呼出しが失敗しても FINE ログなしでスキップ（既存依頼受取と同型）。次スライスで FINE ログ追加を推奨。
2. **`brew_rewarded` スタンプの細部**: claimed 残数より大きいスタックは丸ごと skip（通常ポーションは amount=1 で実害なし）。DB 分割ループは途中例外で残りチャンクを放棄（過小方向・二重付与なし）。未印瓶数カウントに `brew_rewarded` 単独瓶は未考慮（容量のみ・二重付与なし）。旧 `(JavaPlugin)` コンストラクタでも `brew_rewarded` 付与は走る（本番は新コンストラクタ）。
3. **テスト追加余地**: 精錬64/醸造3境界、正規化入力/trim、2 回連続呼び出しの一意性、非 ACCEPTED 時の抑制等（`LifeContainerActivityTest`）。リスナー契約テストはソース文字列/反射中心で、保存→スタンプ→投入の順序・count 源・3 分割を直接検証しない。Dispatcher の非 LIFE_QUEST/CAS 敗北/Tx 失敗の不通知テスト未追加。
4. **Bridge/Dispatcher 防御**: `pushStateToPlayer` で HUD 取得の非 `UiStateUnavailable` RuntimeException が構築済み STATE_PAGE を巻き添えにし得る。notifier の `Error` は外側 catch で「status apply failed」と記録され得るが状態は壊れない。`FuguLifePlugin.bridge` は非 volatile（shutdown フラグで実害は吸収）。`deliverOutbound` の world UID ガードは既存 `canDeliverTo` と同一意味論で実機検証済み。
5. **ライブ検証ハーネス前提**: 日次抽選で MINER ACTIVE 依頼がない日は Step 2/3 が成立しない（Slice 1 からの既知運用前提）。ALCHEMIST は条件付き検証。`brew_rewarded` PDC はライブでは確認せず単体テスト担保。かまど/醸造台の `setblock` 座標・燃料即時消費・window close 後の inventory 同期に依存。`acceptConsumedFuel` は非許容トップスロット誤投入でも一時的に成功扱いになり得るが後続 assert で FAIL（誤 PASS なし）。`slotEmptied` は診断用。outbox 主 join 不成立時のフォールバックあり。life-xp baseline は max 値依存。
6. **既知残置（Slice 2A から継続）**: `ORIGIN_UNKNOWN` 解除コマンド、`InventoryDragEvent`/COLLECT_TO_CURSOR 等の操作網羅（過小方向）、`reconcileAllWaitingInTx` 例外時の `IN_FLIGHT` 残留、`slot-1` 不使用。他職（農林料理師・漁師・鍛冶職人・建築士・探検家）・実スキル・Wave 2 SPI 接続は未着手（次スライス）。

---

## 5. 検証環境の復元・保護対象

- **検証スロット**: `slot-3`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-3`、Paper 26.2 / port 1125 / RCON 25577）。`slot-1`・`slot-2`・本番は未使用。coord lease `lease-cf1a24f1a683`（verify-server + gui-client）を取得し、終了時に解放。
- **バックアップ/復元**: 使用直前の `slot-3` を `%LOCALAPPDATA%\Temp\opencode\b245b-slice2b-slot3-backup-20261219` へ robocopy `/MIR /COPY:DAT`＋SHA-256 マニフェスト（2,280 ファイル）。終了後 `robocopy /MIR` で復元し、**ok=2280 / total=2280 / diff=0 / missing=0 / extra=0** を確認。一時バックアップ・マニフェスト・一時台帳 `%LOCALAPPDATA%\fugu-verify\b245b-life-claim-ledger.jsonl` を削除。`slot-3` を参照する java プロセスなし。
- **一時変更（検証スロットのみ）**: `FuguLife.jar`（Slice 2B 新ビルド）と未変更の `FuguCombat`/`FuguEnchantBridge`/`FuguRpg`（Slice 2A ビルド）配置、live-test overlay（`companion-required: false` / claim-proof external ledger path）と claim-proof 一時削除/台帳クリーン化、`FuguLife` データフォルダ・`FuguCombat/players.yml` の一時変更、real-client の `companion-required: true` 一時適用（ハーネスがバイト一致復元）。すべて復元で解消。
- **保護対象**: 本番、`pins.json`、本番 Gateway/playit、本番プレイヤーデータ、凍結 3 文書、秘密情報、人 OP 名への接触なし。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは未編集（`main` 統合後に `main` 側で更新）。

---

## 6. コミット・統合

- 最終再パトロール（ライブシナリオ修正後）**PASS**（P0=0 / P1=0 / P2=6、上記 §3.3）。前回 P1/P2 の全件反映、`acceptConsumedFuel` の誤成功防止、window close 後の inventory 実数確認、Step9 potion ベースライン、実機証跡との全項目一致を確認。
- 作業ブランチ `feat/b245b-life-slice2b`: `8478e81c feat(B-245b): Fugu Life Wave 2 Slice 2B — 精錬・醸造の報酬導線接続＋CLAIMED 即時反映`。
- `main` 統合: `daa3526a merge(B-245b): Fugu Life Wave 2 Slice 2B — 精錬・醸造の報酬導線接続＋CLAIMED 即時反映`（統合時の `main` 先端は `12324875`。並行レーンの docs 1 コミット後へ競合なくマージ）。
- `main` 側 docs 更新: `docs/STATUS.md`「いまここ」・`docs/NEXT-CONTEXT.md` §1 先頭へ Slice 2B 完了・検証結果を追記（本コミット）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは未編集。
- 検証スロット `slot-3` は復元済み（2,280 ファイル SHA-256 一致）、lease `lease-cf1a24f1a683` 解放済み、一時バックアップ・台帳削除済み。本番・`pins.json` 等の保護対象は未接触。
