# B-245b Slice 2A: 支給・ルーン・反ファーム堅牢化（＋炉/醸造ロット追跡）計画書

- **作成日**: 2026-12-18
- **状態**: **`CLOSED PASS`**（2026-12-19 完了。単体テスト 335 件 PASS・`verifyLifeArtifacts` PASS・2-Bot ライブ 2 回連続 PASS・実クライアント UI PASS＋Visual QA PASS・独立パトロール全 PASS・検証スロット完全復元）
- **監査ログ**: [2026-12-19-B-245b-slice2a-verification.md](../audits/2026-12-19-B-245b-slice2a-verification.md)
- **親計画（凍結・未改変）**: [B-245-FUGU-LIFE-REBORN.md](B-245-FUGU-LIFE-REBORN.md) §4.3 Wave 2（`B-245b`）・§3.10
- **前段**: [B-245b-LIFE-WAVE2-SLICE1.md](B-245b-LIFE-WAVE2-SLICE1.md)（`CLOSED PASS`・`main` 統合 `b6a4782b`）
- **ユーザー許可（2026-12-18）**: Slice 2A の実施を承認。確認結果: **国庫脚 = 既存 outbox 配送に 2 脚目を追加**、**反ファーム = 炉・醸造ロットも今回含める**（PlacedBlockTracker 同等網羅＋高価値/一般バケット上限＋炉/醸造ロット追跡を先行実装）
- **ブランチ / Worktree**: `feat/b245b-life-slice2a` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245b-life-slice2a`（起点 `main` `a10a0302`）
- **レーン**: `ses_d920bc793ffeK2V1KxBu0yclXv`（modules=`fugu-life,fugu-companion-fabric,distribution,docs`）

---

## 1. 目的

Slice 1 の残置 P2 と反ファーム最小範囲を閉じ、1 職実動ラインを安心して拡張できる状態にする。実スキル・他職の報酬導線・Jobs/RPG 切替は次スライスに回す。

## 2. スコープ

### 2.1 `fugu-life`（本バッチの中心）
1. **ルーン XP 還元のメインスレッド移送**
   - `DynamicLifeRuneXpSpi` が非メインスレッド（DB エグゼキュータ）から呼ばれた場合、`Bukkit.getScheduler().runTask(plugin, ...)` でサーバー主スレッドへ移送してから登録済み `LifeRuneXpSpi` を呼ぶ。メインスレッドから呼ばれた場合は即時委譲。スケジューラ投入失敗時のみ従来どおり直接呼び出し（XP 取りこぼしより旧挙動を優先）＋ログ。テスト用にスケジューラ差し替え縫い目を追加。
   - 対象: `fugu-life/.../plugin/DynamicLifeRuneXpSpi.java`＋テスト。`LifeRuneXpProvider`（`fugu-combat`）は変更しない。
2. **LifePayoutDispatcher 堅牢化＋国庫 2 脚目**
   - `PayoutGateway.sendReward` 契約に `treasuryMinor` を追加（dispatcher が outbox の `treasury_minor` を渡す）。
   - `BukkitLifeCurrencyGateway`: プレイヤー `net_minor`（冪等キー `fugu-life:<outbox idempotency_key>`、reason `fugu_life_payout:<payout_kind>`）に加え、`treasury_minor > 0` のとき国庫口座 `PlayerId("00000000-0000-0000-0000-000000000001")`（Jobs `JobsTaxSettings.DEFAULT_TREASURY` と同一）へ **別冪等キー `fugu-life:<idempotency_key>:treasury`**・reason **`fugu_life_tax_treasury`** で `postSourceRewardAsync` を発行。両脚の結果を合成（両方 COMMITTED→COMMITTED、どちらか PERMANENT_REJECTED→PERMANENT_REJECTED、それ以外の不明/例外→RETRYABLE_UNKNOWN）。`treasury_minor == 0` は国庫呼び出しなし。
   - **起動時復旧**: `LifePayoutDispatcher.recoverInFlight()` を新設。`FuguLifePlugin` の `triggerPayoutDispatch()` DB タスク内で `inFlightRecoveryDone.compareAndSet(false, true)` が成功した初回のみ実行し（`IN_FLIGHT` 行を同一 attempt/fence のまま `UNKNOWN_PENDING` へ戻しログ出力。次回配送で同一キー再照会により Core 冪等性で安全に確定）、キュー飽和等で初回投入が落ちた場合は周期リトライで 1 回だけ再試行する。
   - **将来タイムアウト**: gateway の `CompletableFuture` に既定 **10 秒**のタイムアウトを適用し、タイムアウト時は `UNKNOWN_PENDING`（同一 attempt/fence CAS）。テスト用にタイムアウト値コンストラクタ注入可。
   - **完走ボーナス再評価＋クエスト確定遷移**: `CONFIRMED` / `UNPROVABLE_QUARANTINED` への遷移を同一 DB トランザクション内で行った後、`QuestBonusReconciler.reconcileAllWaitingInTx(conn, true, diagMs)` を呼ぶ。新規 `LIFE_QUEST_BONUS` outbox が生成された場合は次回周期（または次 dispatch 呼び出し）で配送される（テストで 2 回 dispatch により確認）。さらに設計 §3.2.4 に従い、`payout_kind='LIFE_QUEST'` の確定時は同一 Tx 内で `life_quest_claim_acceptances.payout_business_id` からスロットを引き、`CLAIMING(2)→CLAIMED(3)`（`UNPROVABLE_QUARANTINED` 時は `QUARANTINED(5)`）へ CAS 遷移し `quest_slot_version+1`、profile `state_version+1`・`updated_at_ms=nowMs` を更新する（冪等・失敗時ロールバック）。※確定後の state page 自動プッシュは本スライス非対応（残置 P2、UI は `/life` 再オープンで最新 `CLAIMED` を取得）。
3. **反ファーム完全化: `LifePlacedBlockStore` 拡張＋`LifePlacedBlockListener`（`fugu-enchant-bridge` の `PlacedBlockTracker` 同等＋バケット分離）**
     - 既存 `LifePlacedBlockStore` を拡張し、Bukkit 非依存の純ロジックを静的ヘルパーへ分離、`LifePlacedBlockListener` を新設してプラグイン登録する。`dev.fugu.life.placed.LifePlacedBlockTracker`（B-245a sandbox 純モデル）は後方互換のため未変更で残す。チャンク PDC（プラグイン名由来の `fugulife` namespace）で以下を扱う:
     - バケット 2 種: **高価値**（鉱石・古代の残骸・原木・怪しい砂/砂利）と **一般**（その他全ブロック）。各チャンク **2,048 件**上限。バケット判定は `LifeBlockBucketRules`（Material 名文字列の純関数）で行う。
     - 満杯時は FIFO 押し出しせず、当該チャンク＋バケットを **`ORIGIN_UNKNOWN`** として永続マーカーし、以後そのバケット対象の破壊は報酬・XP・依頼進捗すべて 0（フェイルクローズ）。解除コマンドは本スライスでは設けない（手動/次スライス）。
     - イベント網羅: `BlockPlaceEvent`、ピストン 2 パス（`BlockPistonExtendEvent`/`RetractEvent`: 元の痕跡を消費し移動先へ元バケット明示で引継ぎ、`ORIGIN_UNKNOWN` 移動先は不明化）、`BlockFormEvent`（葉/水/溶岩生成で `EntityBlockFormEvent` は対象外、既存 `PlacedBlockTracker` の生成判定に準拠）、`FallingBlock`（`EntitySpawnEvent` で `FallingBlock#getBlockData().getMaterial()` 由来バケットを判定し元マーカー/unknown を PDC 引継ぎ、`EntityChangeBlockEvent` 着地で設置マーカー化/unknown 伝播）、`BlockExplodeEvent`/`EntityExplodeEvent`・`BlockBurnEvent`・`LeavesDecayEvent`・`BlockFadeEvent` でマーカー消去、`Bisected`/`Bed` ペアの両半マーカー、`recentBrokenPlaced` 1-tick 遅延メモリ。
     - クエリ結果 `NATURAL` / `PLAYER_PLACED` / `ORIGIN_UNKNOWN` を `LifeMiningListener` で判定し、`NATURAL` のみ `recordMiningActivity`。既存 `setblock` コマンド設置は自然扱い（BlockPlaceEvent 非発火）。旧キー `placed_mining_blocks` は Slice 1 開発期のみのデータのため移行せず新キー（`placed_high_value_blocks` / `placed_general_blocks` / 各 unknown マーカー）へ切替。
   - 単体テスト: バケット分類・pack/unpack・2,048 上限と `ORIGIN_UNKNOWN` フェイルクローズ・ペア半・ピストン移動子（モデル）・1-tick 記憶・既存テスト回帰。Bukkit 依存イベント部は純モデル＋ソース/クラス検証（型チェック・契約テスト）。
4. **炉・醸造ロット追跡（報酬導線はまだ接続しない／次スライス接続用の先行実装）**
   - 設計 §3.10 に従い、素材消費・変換完了・所有者・生成数・手動引取実移動数・自動化除外・未印/再利用/分割/合流の上限を追跡するモデル＋リスナー＋問い合わせ API を追加（報酬・XP・依頼への加算は本スライスでは行わない）。
   - 実装構成: 純モデル `dev.fugu.life.placed.LifeContainerLotModel`（炉/醸造共通のロット台帳・上限・実移動数消込・未印/不一致/自動化拒否、`availableInput` / 現在瓶数管理、最新→旧フォールバック、エンコード・不正行スキップ）、Bukkit リスナー `LifeFurnaceLotListener` / `LifeBrewingLotListener`。ロット台帳はチャンク PDC（`fugulife` namespace）に永続化し、生成物 ItemStack に PDC `fugu_life:furnace_lot` / `fugu_life:brew_lot`（ロット UUID、明示 `fugu_life` namespace）を付与。再起動・チャンク再読込後も ItemStack の印と台帳で追跡可能にする。同一 tick の複数クリックはコンテナ単位でベースライン統合し、別プレイヤー競合/ホッパー等自動化タッチ時は帰属せず未生産容量を無効化（fail-closed）。
   - **かまど**:
     - 所有者: かまどへ素材を手動投入したプレイヤー（`InventoryClickEvent`、かまど UI スロット 0（入力）のみ、shift-click 含む実移動数を次 tick 差分で捕捉）。燃料スロット 1 は対象外。ホッパー等の非プレイヤー投入は所有者なし（lot を作らず、`availableInput` を増やさない）。
     - 炉位置・所有者・素材種・入力消費数・`availableInput`・生成数（`FurnaceSmeltEvent` 完了）・生成物種・残数・手動引取済み数をロットとして記録。かまど破壊・爆発時に台帳を掃除。
     - 手動引取: `InventoryClickEvent` で結果スロットから実際に移動した個数だけ `claimedCount` を加算（未印/不一致/自動取出（`InventoryMoveItemEvent`）は 0、生成的 `FurnaceExtractEvent` 単独では消し込まない）。生成数を上限に部分回収・再入・分割・合流でも二重/超過しない。
     - 対象素材は `LifeMiningRules` の鉱石系 19 種＋`RAW_IRON` / `RAW_COPPER` / `RAW_GOLD` を `LifeContainerLotModel.DEFAULT_FURNACE_INPUTS` として確定（合計 22 種、ロットあたり最大 64、台帳 256 ロット上限）。
   - **醸造台**:
     - 所有者: 醸造台へ手動で素材/瓶を投入したプレイヤー（`InventoryClickEvent`）。ホッパー等は対象外。Paper 26.2 の実インベントリ型は `BrewerInventory`（旧称 `BrewingStandInventory`）。
     - ロット: 醸造台位置・所有者・材料種・投入瓶数（未印瓶のみ、0..3）・生成数（`BrewEvent` 完了）・残数・手動引取済み数。生成瓶には PDC `fugu_life:brew_lot`（ロットID）を付与（将来の `fugu_life:brew_rewarded` は付与しない）。未印瓶の手動取外しは `recordManualBrewBottleRemoval` で残容量へ反映。
     - 手動引取: `InventoryClickEvent` で醸造台固有スロットから実際に移動した個数だけ消込（未印瓶・自動取出・取出イベント単独・部分回収・再投入・分割・合流で二重/超過しない）。材料消費は `BrewEvent` 前に確定。投入瓶数上限は 3。
   - 単体テストは `LifeContainerLotModel` 中心＋イベント配線のソース/クラス検証。
   - **注記**: 精錬（`6 C`/`8 XP`）・醸造（`18 C`/`24 XP`）の報酬・XP 付与は本スライスでは接続しない（次スライス）。
5. **プラグイン配線**
   - `FuguLifePlugin`: `triggerPayoutDispatch()` 内で初回 1 回のみ `recoverInFlight()`（キュー飽和時は周期リトライで再試行）、`DynamicLifeRuneXpSpi(this)` のメインスレッド移送、`LifePlacedBlockStore`＋`LifePlacedBlockListener` 登録、`LifeMiningListener`/`LifeFurnaceLotListener`/`LifeBrewingLotListener` 登録、onDisable で `placedBlockStore.stop()`。`config.yml`/`plugin.yml` の説明更新（新規設定値なし。gateway timeout は定数/テスト縫い目）。
   - `FuguLifePluginConnectionProofTest` 更新（炉/醸造・新クラスの参照追加、禁止参照維持）。

### 2.2 `fugu-companion-fabric`（検証専用 clientBot）＋`distribution`（実クライアント UI 確認）
- 実クライアント OpenGL で「依頼進捗 → 受取 UI クリック」を目視確認する新 clientBot シナリオ `b245b-slice1-ui` を追加（製品コード `src/client`・`src/main` 非変更。clientBot のみ）。
  - 内容: `fugubot1` 実クライアント参加 → `/life` を開き 3 依頼表示確認 → クライアント側でアリーナの石を 10 個採掘（`gameMode` 破壊パケットを tick 送り）→ `/life` ギルド依頼タブを開き対象依頼が COMPLETED（受取可能）→ `受取` ボタンをクリック → `ACTION_RESULT CONFIRMED`・受取済み表示・本日の収入反映を確認しスクリーンショット保存（少なくとも依頼タブ前後）。
  - `real-client-test.ps1` に `b245b-slice1-ui` 用アリーナ準備（50000 石床/air・和平・resistance・diamond pickaxe・clean arena）を追加（他シナリオ非変更）。`LifeSlice1UiBotScenario` 新規クラスと `FuguClientBotMod` 選択分岐を追加。`real-client-test.ps1` の変更は `b245b-slice1-ui` 限定 4 箇所（timeout 420s・ARENA・joinTp・joinCmds）。
  - 実装上の補足: 採掘は足元を除く安全な床石 10 個で `MINE_REQUIRED=10` 達成即完了。受取後は設計 §3.2.4 の `CLAIMED(3)` 遷移を Dispatcher が行うが state page 自動プッシュは本スライス非対応のため、シナリオは `/life` を再オープン（最大 2 回）して最新状態（`status=3`・受取済み表示・収入反映）を取得してから 2 枚目を撮影する。
- `live-test` シナリオは新規 `b245b-life-slice2a.mjs`＋`overlays/b245b-life-slice2a.yml` を追加（`b245b-life-slice1.mjs` は不変）。
  - Slice 1 の全フロー（fixture=false 実依頼→採掘 10 ストーン→outbox 3,000 net CONFIRMED→FLK1 受取 100,000 net CONFIRMED→ルーン XP +75）を回帰確認。
  - 追加: プレイヤー設置→破壊の反ファーム確認（設置石は parent 行・LIFE_PAY 行・job XP が増えないこと、直後の自然石は引き続き記録されること）、および `treasury_minor=0` の通常回で全行 CONFIRMED（国庫脚の余分な呼び出しなし）。`budgetMs=8分`。起動時 `IN_FLIGHT` 復旧は単体テスト主体。
- 単体テスト対象: `fugu-life` 全テスト（**335 件 PASS**）、`fugu-companion-fabric` の `compileClientBotJava`＋`test`（PASS）、`:fugu-life:verifyLifeArtifacts`（PASS）。
- ライブ検証: `b245b-life-slice2a`（2-Bot、`slot-2`）2 回連続 PASS、実クライアント `b245b-slice1-ui`（`-RequireCompanion`・単独 main）PASS＋独立 Visual QA（`gemini-4-neon-high` 画像入力）PASS。
  - 証跡: [live-test-run1.json](../audits/2026-12-19-B-245b-slice2a-evidence/live-test-run1.json) / [live-test-run2.json](../audits/2026-12-19-B-245b-slice2a-evidence/live-test-run2.json) / [real-client-report.json](../audits/2026-12-19-B-245b-slice2a-evidence/real-client-report.json) / [real-client-summary.json](../audits/2026-12-19-B-245b-slice2a-evidence/real-client-summary.json) / スクリーンショット 2 枚（同ディレクトリ）。
- 独立パトロール 4 班（ember×3＋subq-savant×1）＋修正後再パトロール全 PASS、検証スロット `slot-2` 完全復元（3,442 ファイル SHA-256 一致）、計画書 CLOSED、監査ログ作成、`main` 統合、`main` 側で `STATUS.md`/`NEXT-CONTEXT.md` 更新。

## 3. 確定仕様・内部固定値
- 国庫口座: `00000000-0000-0000-0000-000000000001`（Jobs 既定国庫・`CurrencyCore.SYSTEM_TREASURY_PLAYER_ID` と同一）。
- 国庫冪等キー: `fugu-life:<outbox idempotency_key>:treasury`、reason: `fugu_life_tax_treasury`。プレイヤー脚は Slice 1 互換の `fugu-life:<outbox idempotency_key>` / `fugu_life_payout:<payout_kind>` を維持。
- Gateway タイムアウト: 10 秒（内部定数、テスト用注入可）。
- バケット上限: 高価値・一般 各 2,048 件/チャンク。満杯時 `ORIGIN_UNKNOWN` 永続化（フェイルクローズ）。
- 炉/醸造ロット: 生成数上限・実移動数のみ消込・非プレイヤー/自動化/未印/取出イベント単独は対象外。報酬数値は本スライス未使用（凍結設計値: 精錬 6 C/8 XP、醸造 18 C/24 XP は次スライス）。

## 4. 非ゴール（本スライスでやらない）
- 精錬・醸造の実報酬・XP・依頼進捗接続（次スライス）。
- 他 6 職の活動接続、実スキル 14 技、同意実作用、ワンド実施工、修理、リロード、マイルストーン受取、有料メイン切替、Jobs/RPG 切替、国庫ブースト `TreasuryBoostSpi`。
- `fugu-life-core`・`fugu-core-api`・`fugu-combat` の変更、本番配備、`pins.json`、本番プレイヤーデータ。
- 設置 `ORIGIN_UNKNOWN` の管理リセットコマンド（将来スライス）。

## 5. 検証・残件
- 検証結果・独立パトロール・実機証跡・残置 P2 は監査ログ [2026-12-19-B-245b-slice2a-verification.md](../audits/2026-12-19-B-245b-slice2a-verification.md) に記録。
- 次スライス: 精錬/醸造ロットと報酬導線接続、他職接続（農林料理師・漁師等）、国庫ブースト、Slice 2B、CLAIMED 確定時の state page プッシュ、設置 `ORIGIN_UNKNOWN` の管理リセット。
