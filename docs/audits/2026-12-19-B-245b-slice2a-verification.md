# B-245b Fugu Life Wave 2 Slice 2A 検証記録

- **作成日**: 2026-12-19
- **状態**: **`CLOSED PASS`**（単体テスト・2-Bot ライブ 2 回連続・実クライアント UI＋Visual QA・独立パトロール・検証スロット完全復元まで完了）
- **計画書**: [B-245b-SLICE2A-HARDENING.md](../batches/B-245b-SLICE2A-HARDENING.md)
- **親計画（凍結・未改変）**: [B-245-FUGU-LIFE-REBORN.md](../batches/B-245-FUGU-LIFE-REBORN.md) §4.3 Wave 2（`B-245b`）・§3.10・§3.2.4
- **前段**: [B-245b-LIFE-WAVE2-SLICE1.md](../batches/B-245b-LIFE-WAVE2-SLICE1.md)（`CLOSED PASS`・`main` 統合 `b6a4782b`）
- **ブランチ / Worktree**: `feat/b245b-life-slice2a` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245b-life-slice2a`（起点 `main` `a10a0302`）
- **ユーザー確認（2026-12-18）**: Slice 2A 実施承認。**国庫脚 = 既存 outbox 配送に 2 脚目を追加**、**反ファーム = 炉・醸造ロットも今回含める**。

---

## 1. 結果サマリ

| ゲート | 結果 | 内容 |
|---|---|---|
| `:fugu-life:test` | **PASS** | **335 テスト / failures=0 / errors=0 / skipped=0**（36 クラス）。Slice 1 の 261 件＋新規・更新 74 件 |
| `:fugu-life:verifyLifeArtifacts` | **PASS** | `verdict: PASS failures=0`（`lifeEntries=283 coreEntries=2182`） |
| `:fugu-companion-fabric:compileClientBotJava` / `:test` | **PASS** | 最終 `LifeSlice1UiBotScenario` 編集（00:50）後に `compileClientBotJava` PASS、`real-client-test` 実行内でもコンパイル成功、`:fugu-companion-fabric:test` 再実行 `BUILD SUCCESSFUL`（UP-TO-DATE） |
| 2-Bot ライブテスト（`b245b-life-slice2a`・`slot-2`） | **PASS（2 回連続）** | Run1 `20261219-004634-custom-p27264` / Run2 `20261219-004734-custom-p30244`。各 `pass=true`・7/7 ステップ・`fuguOrViaErrorCount=0` |
| 実クライアント UI（`b245b-slice1-ui`・`-RequireCompanion`） | **PASS** | `20261219-005110-slot-2-p33600`。`reportPass=true`・スクリーンショット 2 枚・Companion ゲート検証・`serverFuguErrorCount=0` |
| 独立 Visual QA（`gemini-4-neon-high`） | **PASS** | 画像1「完了（受取可能）・受取有効」→ 画像2「受取済み・受取/リロール無効・所持金 ¥37.34→¥1,037.34（+1,000.00）」 |
| 独立パトロール（ember×3＋subq-savant×1、修正後再パトロール含む） | **全 PASS** | 初回で B/C/D に P1 指摘 → 修正→再パトロール合格。最終 P0=0 / P1=0。詳細は §4 |
| 検証スロット復元（`slot-2`） | **PASS** | バックアップからの復元後 3,442 ファイル SHA-256 一致（ok=3442 / diff=0 / missing=0 / extra=0）。テンポラリ台帳・lease 解放済み |
| 保護対象 | **未接触** | 本番 `26.2 - コピー`、`pins.json`、本番 Gateway/playit、本番プレイヤーデータ、凍結 3 文書、秘密情報、人 OP 名。検証ボットは `fugubot1` / `fugubot2` のみ、`slot-1` 未使用 |

### ビルド成果物（検証時ステージ JAR）

| JAR | Size | SHA-256 |
|---|---:|---|
| `FuguLife-0.1.0-LIFE.jar` | 570,227 B | `A2662796AEE877558A7B646EAC85A4684C3ED7CC1B06085529F4B9A712DCB932` |
| `FuguCombat-0.1.0-COMBAT.jar` | 842,091 B | `FAFF8FEDB6DE8FF36747E7A2778A3FEC1981B33C7C3E8A3E7315FB6A975A3805` |
| `FuguEnchantBridge-0.1.0-S10.jar` | 399,798 B | `480DE878222DC00504A9910A65E84A19FD4023697AB9C774F689BFEB4C364880` |
| `FuguRpg-0.1.0-S8.jar` | 464,909 B | `DF7C7205B866247469CC08D0C1A726A1494247F623A246B80AEA125DF494C8EB` |

---

## 2. 実装内容

### 2.1 `fugu-life`

**ルーン XP 還元のメインスレッド移送（`DynamicLifeRuneXpSpi`）**
- 非メインスレッド（DB エグゼキュータ）から呼ばれた場合は `Bukkit.getScheduler().runTask(plugin, ...)` で主スレッドへ移送してから登録済み `LifeRuneXpSpi` を実行時に再解決して委譲。メインスレッドは即時。スケジューラ投入失敗時のみ FINE ログ＋直接委譲（XP 取りこぼし優先回避）。テスト用に primary-thread/実行関数の縫い目を追加。`fugu-combat` は未変更。

**支給・国庫 2 脚目・復旧・タイムアウト・ボーナス再評価・クエスト確定遷移**
- `BukkitLifeCurrencyGateway`: プレイヤー脚 `fugu-life:<idempotency_key>` / reason `fugu_life_payout:<kind>` を維持し、`treasury_minor > 0` のとき国庫口座 `00000000-0000-0000-0000-000000000001` へ別冪等キー `fugu-life:<idempotency_key>:treasury`・reason `fugu_life_tax_treasury` で `postSourceRewardAsync`。`treasury_minor=0` は国庫脚を発行しない。両脚合成は「PERMANENT_REJECTED 優先 → 全 COMMITTED で COMMITTED（プレイヤー脚 opId 優先）→ その他 RETRYABLE_UNKNOWN」。`sendReward` は throw しない。
- `LifePayoutDispatcher`: `PayoutGateway.sendReward` に `treasuryMinor` 追加。両金額 0 以下は gateway なしで CONFIRMED。future に既定 **10 秒**の `orTimeout`（注入可）を適用しタイムアウトは同一 attempt/fence CAS で `UNKNOWN_PENDING`。`recoverInFlight()` が `IN_FLIGHT → UNKNOWN_PENDING`（カウンタ・in_flight 時刻不変）を 1 Tx で実施。`FuguLifePlugin.triggerPayoutDispatch()` の DB タスク内で `inFlightRecoveryDone.compareAndSet(false, true)` 成功時のみ初回実行し、キュー飽和時は周期リトライで再試行。
- `applyStatus`: 更新成功（`updated==1`）かつ `CONFIRMED` / `UNPROVABLE_QUARANTINED` の同一 Tx 内で (a) `payout_kind='LIFE_QUEST'` なら claim acceptance からスロットを引き `CLAIMING(2)→CLAIMED(3)`（隔離時 `QUARANTINED(5)`）＋`quest_slot_version+1`＋profile `state_version+1`/`updated_at_ms` 更新（CAS・冪等）、(b) `QuestBonusReconciler.reconcileAllWaitingInTx(conn, true, nowMs)` を呼ぶ。失敗時は Tx 全体ロールバック。

**反ファーム完全化**
- `LifeBlockBucketRules`（純関数）: 高価値（`*_ORE`・`ANCIENT_DEBRIS`・原木系 `*_LOG/*_WOOD/*_STEM/*_HYPHAE/MUSHROOM_STEM`・`SUSPICIOUS_SAND/GRAVEL`）／一般（その他）、空気・Ageable 農作物は設置追跡対象外、生成ブロック 6 種。
- `LifePlacedBlockStore`（チャンク PDC `fugulife` namespace）: キー `placed_high_value_blocks` / `placed_general_blocks` / `placed_high_value_unknown` / `placed_general_unknown`。`MAX_PER_CHUNK=2048`、満杯時は FIFO 押し出しせず当該チャンク＋バケットを `ORIGIN_UNKNOWN` として永続化（フェイルクローズ）。明示バケット版 `mark(Block, Bucket)`、`originOf`（unknown 優先→recent/marker→NATURAL）、`markChunkUnknown`、`rememberBrokenForTick`（投入失敗時は保持）、`stop()`。ペア半（Bisected 非 Stairs/TrapDoor・Bed）対応。
- `LifePlacedBlockListener`: 12 ハンドラ（Place / Break / Piston Extend・Retract 2 パス・BlockForm・Fade・Falling Spawn・EntityChangeBlock・BlockExplode・EntityExplode・Burn・LeavesDecay）。ピストン移動先は移動元バケットを明示保持し unknown を伝播。FallingBlock は `FallingBlock#getBlockData().getMaterial()` 由来バケットで unknown 判定（不明時は `"BOTH"` 両バケット fail-closed 伝播）、placed フラグは元座標 consume 成功時のみ。`LifeMiningListener` は `originOf(block)==NATURAL` のみ `recordMiningActivity`（設置・unknown は報酬/XP/進捗 0）。

**炉・醸造ロット追跡（報酬導線は未接続）**
- `LifeContainerLotModel`（純モデル）: かまどロット（`lotId/owner/furnaceId/inputKey/outputKey/inputCount/availableInput/producedCount/claimedCount`、対象素材 22 種、1 ロット最大 64、最新→旧フォールバック）、醸造ロット（`lotId/owner/standId/ingredientKey/bottleCount(0..3)/producedCount/claimedCount`）。`recordManualFurnaceRemoval` / `recordManualBrewBottleRemoval` / `invalidateFurnaceAvailable` / `invalidateBrewAvailable` でホッパー補充への付け替えを防止。`claim*` は所有者・容器一致・`produced-claimed` クランプのみ。encode/decode は fail-closed（不正・旧形式スキップ、区切り文字拒否、`MAX_LOTS_PER_MODEL=256`）。
- `LifeFurnaceLotListener` / `LifeBrewingLotListener`: アイテム印 PDC は明示 `fugu_life:furnace_lot` / `fugu_life:brew_lot`（STRING=UUID）、台帳はチャンク PDC `fugulife` namespace `furnace_lots` / `brew_lots`。手動（プレイヤー・SURVIVAL）の `InventoryClickEvent` をコンテナ単位で同 tick ベースライン統合し次 tick 差分で実移動数を判定（別プレイヤー競合・`InventoryMoveItemEvent` 自動化タッチ時は帰属せず容量無効化）。`FurnaceSmeltEvent` / `BrewEvent` 完走後に印付け可能な場合のみ台帳へ生産加算（未印既存スタック・別ロット印は fail-closed）。`FurnaceExtractEvent` 不使用、爆発・破壊で台帳掃除。報酬・XP・依頼導線参照なし（`brew_rewarded` 不付与）。
- `FuguLifePlugin`: `LifePlacedBlockStore`＋`LifePlacedBlockListener`、`LifeMiningListener`、`LifeFurnaceLotListener`、`LifeBrewingLotListener` 登録。onDisable で `placedBlockStore.stop()`。起動時復旧は §2.1 の通り。`config.yml` 既存 4 設定維持、`plugin.yml` 説明更新。

### 2.2 `fugu-companion-fabric`（clientBot のみ）＋`distribution`

- `LifeSlice1UiBotScenario`（`b245b-slice1-ui`・`FuguClientBotMod` 分岐追加）: `/combat mode life` → アリーナ床石 10 個を `MultiPlayerGameMode` で実採掘 → `/life` ギルド依頼タブで 3 依頼表示・対象依頼 COMPLETED（受取可能）確認 → 受取ボタンクリック → `ACTION_RESULT outcome=1/OK`・収入反映・`status=3(CLAIMED)` 確認 → `/life` 再オープン（最大2回）で最新状態を取得して受取済み表示を確認 → スクリーンショット 2 枚。受取前後で `rewardMinor`/gross/net/version を検証。report.json は厳密 JSON。
- `real-client-test.ps1`: `b245b-slice1-ui` 限定 4 箇所（timeout 420s、50000 アリーナ y=149 床、tp 50000.5 150、diamond_pickaxe 付与）。他シナリオ不変。
- `b245b-life-slice2a.mjs`＋`overlays/b245b-life-slice2a.yml`: Slice 1 全フロー回帰＋Step6 反ファーム（`give stone`→手動設置→RCON サーバー確認→破壊→parent/LIFE_PAY/job XP 不変→直後の自然石 +1 で過剰遮断なし）＋Step7 全 outbox `status=CONFIRMED` かつ `treasury_minor=0`。`budgetMs=8分`。

---

## 3. 検証詳細

### 3.1 2-Bot ライブテスト（`live-test.ps1 -Scenario b245b-life-slice2a -Target slot-2 -NoCoord`）

- 証跡: [live-test-run1.json](2026-12-19-B-245b-slice2a-evidence/live-test-run1.json) / [live-test-run2.json](2026-12-19-B-245b-slice2a-evidence/live-test-run2.json)（元ファイルは `distribution/spikes/evidence/live-test/20261219-004634-custom-p27264-b245b-life-slice2a.json` / `20261219-004734-custom-p30244-b245b-life-slice2a.json`、gitignore 対象）。
- 両 Run とも `pass=true`、7/7 ステップ PASS、`fuguOrViaErrorCount=0`、`newErrorCount=1`（`FuguProposalBridge` の DEVELOPMENT secret 警告のみ・外部/非変更モジュール）、config/server.properties/ops.json バイト一致復元。

| ステップ | 結果（Run1 / Run2 同一） |
|---|---|
| 1 プラグイン有効・参加・アリーナ | FuguLife / FuguCombat / FuguEnchantBridge / FuguRpg 有効、`fugubot1`/`fugubot2` 参加、起動エラーなし |
| 2 fixture=false 実依頼 | `verification-fixture: false`、quests=3、MINER slot=0 `b_miner_stone` goal=10 |
| 3 採掘→XP・進捗・支給 | 石 10 個→jobXp=40、依頼 COMPLETED、`LIFE_PAY` 10 行 CONFIRMED gross=3,000 / net=3,000 / treasury=0 |
| 4 依頼受取＋ルーン XP | `QuestClaim` CONFIRMED/OK、`LIFE_QUEST` CONFIRMED gross=100,000 / net=100,000、`questStatus=3(CLAIMED)`、ルーン XP +75（250 の 30%）を `FuguCombat/players.yml` に確認 |
| 5 受取後 `/life` | 応答正常・FuguLife エラー 0 |
| 6 反ファーム | プレイヤー設置石 (50000,151,49999) 設置→破壊: parents 10→10、LIFE_PAY 10→10、jobXp 40→40。直後の自然石 (50000,152,49999) は記録（parents=11、jobXp=44、LIFE_PAY CONFIRMED） |
| 7 国庫脚非発火確認 | outbox 12 行すべて CONFIRMED、`treasury_minor=0` 全行（通常回は国庫脚呼び出しなし。国庫脚 2 脚目は単体テスト 22 件で検証） |

- 補足: 途中 Run（`20261219-004517`）で 7/7 ステップ PASS ながら `FuguDiscordHub` の Discord 外部接続失敗（`Permission denied: getsockopt`）が `fuguOrViaErrorCount=1` となり環境要因で不合格。スロットをベースライン復元して再実行し、上記 2 連続 PASS を確認した。

### 3.2 実クライアント UI 検証＋Visual QA

- 証跡: [real-client-report.json](2026-12-19-B-245b-slice2a-evidence/real-client-report.json) / [real-client-summary.json](2026-12-19-B-245b-slice2a-evidence/real-client-summary.json) / [slice1-01-quests-completed.png](2026-12-19-B-245b-slice2a-evidence/slice1-01-quests-completed.png) / [slice1-02-quests-claimed.png](2026-12-19-B-245b-slice2a-evidence/slice1-02-quests-claimed.png)（元 `20261219-005110-slot-2-p33600-b245b-slice1-ui`）。
- `reportPass=true`、`screenshots=2`、`clientExitCode=0`、`companionGateVerified=true`（`gateEnabled=True / configureAccepted=True / legacyFailOpen=False`）、`serverErrorCount=0`、`serverFuguErrorCount=0`、`config/properties/ops` バイト一致復元。
- ステップ: `join_life_mode` / `mine_pickaxe_ready` / `mine_blocks`（mined=10） / `life_screen_open` / `quests_claimable_visible`（questsCount=3、slot0 COMPLETED 受取可能） / `quest_claim_ui_click`（outcome=1、reasonCode=OK、stateVersion 11→13、statusWireAfter=3 CLAIMED、reward=100000、gross 3000→103000、net 3000→103000、reopenCount=1） / `cleanup`。
- **修正履歴（検証で発見）**:
  1. 初回実クライアント実行で `report.json` の `"status": "PASS,` 閉じ引用符欠落 → 修正（シナリオ本体は全 PASS だった）。
  2. Visual QA 1 回目 FAIL: 受取後も画面が `CLAIMING(2)（受取中）` のまま。原因は (a) 受取時にスロットが `CLAIMING` のまま確定遷移していなかったこと、(b) クライアント state page が受取直後状態のままだったこと。→ `LifePayoutDispatcher` に `LIFE_QUEST` 確定時 `CLAIMED(3)` 遷移を追加し、UI シナリオは `/life` 再オープンで最新状態を取得して `CLAIMED` を確認してから 2 枚目を撮影するよう修正。
  3. Visual QA 2 回目 **PASS**: 画像1 `初級・採掘師 完了（受取可能） / 10/10 報酬 1,000 C + 250 XP / 受取有効`、画像2 `初級・採掘師 受取済み / 受取・リロール無効 / 所持金 ¥37.34→¥1,037.34（+1,000.00）`、3 依頼表示・文字化け/重なり/別画面/トースト被りなし。軽微な残課題は UI の省略記号（左パネル見出し「生…」等）と受取後ステータスが `OK` のみの点（非ブロッキング）。

### 3.3 独立パトロールと修正履歴

- **初回 4 班**（ember×3＋subq-savant×1）: A PASS（P2=6）、B FAIL（P1=2）、C FAIL（P1=3）、D FAIL（P1=1）。すべて P0=0。
  - B P1: ピストン移動先のバケット誤判定（移動元バケット破棄）、FallingBlock の `ORIGIN_UNKNOWN` 非伝播。→ 明示バケット `mark(Block, Bucket)`、ピストン元バケット保持、Falling PDC unknown 伝播（さらに再パトロールで `getBlockData().getMaterial()` 由来・`"BOTH"` fail-closed へ修正）。再パトロール PASS。
  - C P1: 変換完了の最新ロット固定（旧ロットへフォールバックしない）、手動投入在庫が減らずホッパー付け替え可能、同 tick 複数クリックの多重計上。→ 最新→旧フォールバック、`availableInput`/現在瓶数管理・手動取戻し・容量無効化、コンテナ単位 pending ベースライン統合。再パトロールで conflict/automation スキップ時の容量陳腐化を指摘され追加修正。再々パトロール PASS。
  - D P1: UI シナリオが必須 10 個達成後も足元ブロックを掘って落下・失敗。→ 足元除外・10 個即完了・quests==3・収入反映検証追加。再パトロール PASS。
- **追加変更後の最終パトロール**: Payout CLAIMED 遷移 PASS（P2=5）、UI 再オープン＋実機証跡 PASS（P2=2）、横断ドキュメント/保護境界 PASS（P2=9）。**最終 P0=0 / P1=0**。
- 全パトロールは新規セッション・Read-Only（編集・コミット・gradlew 禁止）。

---

## 4. 残置 P2（次スライス以降の改善候補・非ブロッキング）

1. **CLAIMED 確定時の state page 自動プッシュ未実装**: Dispatcher は DB を正しく更新するがクライアントへ即時送信しない。`/life` 再オープンで最新表示を取得（実機確認済み）。次スライスで確定コールバックから主スレッド移送し SYNC 相当を送る。
2. **炉・醸造ロット**: 本スライスは報酬・XP・依頼未接続（計画どおり）。リスナー実挙動はモデル＋契約テスト中心で実サーバー E2E は未実施。`InventoryDragEvent`／`COLLECT_TO_CURSOR`／ホットバー入れ替え等の操作網羅漏れ（過小方向）、共有コンテナの所有者割当が最新順総量（過大計上なし・報酬接続前に確定要）、醸造の再醸造瓶が既印のため未計上（過小方向）、同一 tick 精錬とクリック差分の二重減算の可能性（過小方向）、印付け失敗時の安全側未計上、ContractTest が文字列/クラス検証中心。
3. **設置追跡**: ピストン/落下/ペア半/満杯 unknown の実挙動テストは純モデル＋契約テスト中心（実サーバー E2E はライブ Step6 の基本設置破壊のみ）。`ORIGIN_UNKNOWN` 解除コマンドなし（計画どおり）。`MELON_STEM`/`PUMPKIN_STEM` が `*_STEM` 判定で高価値バケットに入る（過剰側）。`originOf` はチャンク/PDC が null の場合 `NATURAL` を返し得る（例外時は不明化）。Falling の placed フラグ読み取りは PDC 型不一致時 `has(key, BYTE)` が false になり得る（防衛的課題）。`setblock`・クリエイティブ設置汚染は計画受容済み。
4. **Payout / Rune**: `reconcileAllWaitingInTx` の例外や `recoverInFlight` 内部 DB 失敗時に `IN_FLIGHT` が次回起動まで残る可能性（資金は冪等再照会で安全、起動復旧で回復）。`reconcileAllWaitingInTx` 全件 sweep を同一 Tx に含むため他プレイヤー要因の例外で当該確定 Tx もロールバック（fail-closed）、`healthy=true` 固定。profile `updated_at_ms` に claim 時 `nowMs` を流用（gateway 遅延時に古くなり得る）。ルーン hop の FINE ログ可観測性・disable 直前キュー消失可能性。テスト追加余地（gateway 脚逆パターン、throw/null future、IN_FLIGHT 中 dispatch、reconcile 例外ロールバック、既 CLAIMED 再確定 CAS 等）。
5. **検証ハーネス**: UI 再オープン待ちが旧モデル保持でも `roster>=1` で通過し得る（stateVersion 待ちが望ましい）。再オープン＋verify の 650 tick 計数は `tickWait` を除外した近似（実経過最大 ~694 tick、360s 上限内）。ライブ Step6 の反ファーム判定は破壊後 3 秒待機＋直後の自然石ガード（DB 遅延時の誤 PASS 余地は小さい）。UI シナリオは当日 MINER slot0 `b_miner_stone` 前提（02:00 跨ぎ運用注意・監査ログ既知残件）。UI 省略記号・feedback 文言 `OK` の表示改善は余力対応。
6. **運用注意**: 設置 `ORIGIN_UNKNOWN` は解除手段がないため、検証・本番で満杯化させないこと。`FuguLifePlugin` の lifecycle 直接単体テストは引き続きなく文字列/クラス契約＋パトロール検証。

---

## 5. 検証環境の復元・保護対象

- **検証スロット**: `slot-2`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-2`、Paper 26.2 / port 1124 / RCON 25576）。`slot-1`・`slot-3`・本番は未使用。coord lease `lease-6d7060802cf2`（verify-server + gui-client）を外部取得して検証期間中保持し、live-test は `-NoCoord` で実行（証跡 JSON の `coordLeaseId` は空）、終了時に lease を解放済み。
- **バックアップ/復元**: 使用直前の `slot-2` を `%LOCALAPPDATA%\Temp\opencode\b245b-slice2a-slot2-backup-20261219` へ robocopy `/MIR /COPY:DAT`＋SHA-256 マニフェスト（3,442 ファイル）。検証終了後に復元し、**ok=3442 / total=3442 / diff=0 / missing=0 / extra=0** を確認後、一時バックアップ＋マニフェスト＋一時台帳 `%LOCALAPPDATA%\fugu-verify\b245b-life-claim-ledger.jsonl` を削除。`slot-2` を参照する java プロセスなし。
- **一時変更（検証スロットのみ）**: 4 JAR 配置、live-test overlay（`companion-required: false` / `claim-proofs.external-ledger-path: ../b245b-life-claim-ledger.jsonl`）と claim-proof 台帳クリーン化、`FuguLife` データフォルダ・`FuguCombat/players.yml` の一時変更。すべて復元で解消。real-client は `-RequireCompanion` で `companion-required: true` を一時適用し、ハーネスがバイト一致復元したことを確認。
- **保護対象**: 本番サーバー・`pins.json`・本番 Gateway/playit・本番プレイヤーデータ・凍結 3 文書・秘密情報・人 OP 名への接触なし。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは未編集（`main` 統合後に `main` 側で更新）。

---

## 6. コミット・統合

- 作業ブランチ `feat/b245b-life-slice2a`: `8f624439`（`feat(B-245b): Fugu Life Wave 2 Slice 2A — 国庫2脚目・Payout堅牢化・反ファーム完全化・炉/醸造ロット追跡・実クライアントUI検証`）。
- `main` 統合: `f60201e4`（`merge(B-245b): ...`、親 `92fcfc79` と `8f624439`、競合なし）。
- `main` 側で `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` へ本バッチの完了を追記し別コミットで記録（作業ブランチでは両ファイル未編集）。`main` の既存未追跡ドキュメント（他レーン作業物）は未接触のまま保持。
