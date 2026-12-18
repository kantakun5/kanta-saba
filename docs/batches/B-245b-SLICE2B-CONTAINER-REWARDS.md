# B-245b Slice 2B: 精錬・醸造の報酬導線接続＋CLAIMED 即時反映 計画書

- **作成日**: 2026-12-19
- **状態**: **`CLOSED PASS`**（2026-12-19 完了。単体テスト 353 件 PASS・`verifyLifeArtifacts` PASS・`:fugu-companion-fabric:test` PASS・2-Bot ライブ 2 回連続 PASS・実クライアント即時反映 PASS＋Visual QA PASS・独立パトロール全 PASS・検証スロット完全復元）
- **監査ログ**: [2026-12-19-B-245b-slice2b-verification.md](../audits/2026-12-19-B-245b-slice2b-verification.md)
- **親計画（凍結・未改変）**: [B-245-FUGU-LIFE-REBORN.md](B-245-FUGU-LIFE-REBORN.md) §3.2.2・§3.2.3・§3.4・§3.10・§4.3 Wave 2（`B-245b`）
- **前段**: [B-245b-SLICE2A-HARDENING.md](B-245b-SLICE2A-HARDENING.md)（`CLOSED PASS`・`main` 統合 `f60201e4`）
- **ユーザー許可（2026-12-19）**: Slice 2A 完了後の推奨次スライス「精錬・醸造の報酬導線接続と CLAIMED の即時反映」を「それやろう」で承認。追加確認: **精錬・醸造の `RUNE_XP` 枝（職 XP の 30% を生活ルーン XP へ還元）を含める**で確定
- **ブランチ / Worktree**: `feat/b245b-life-slice2b` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245b-life-slice2b`（起点 `main` `22185609`）
- **レーン**: `ses_d920bc793ffeK2V1KxBu0yclXv`（modules=`fugu-life,fugu-companion-fabric,distribution,docs`）

---

## 1. 目的

Slice 2A で先行実装した炉・醸造ロット追跡（実移動数のみ消込・自動化除外・在庫管理）に、凍結設計 §3.2.2 の報酬値と職 XP・依頼進捗・生活ルーン XP 還元を実接続し、`LIFE_QUEST` 支払確定時の `CLAIMED` 遷移をクライアントへ即時プッシュする。Slice 2A の残置 P2 のうち「精錬・醸造の報酬導線未接続」と「CLAIMED 確定後の state page 自動プッシュ未実装」を閉じる。

## 2. スコープ

### 2.1 精錬・醸造の報酬導線（`fugu-life`）
1. **価格テーブル・活動キー（凍結設計 §3.2.2 の確定値）**
   - 新規 `LifeContainerPricing`（純 Java）:
     - `miner_smelt`: `unitBaseMinor=600`（6 C） / `unitBaseXp=8` / `maxCount=64` / `pricingVersion=1` / `taxPolicyVersion="v1"` / `eligibleBranches={COIN_PAYOUT, JOB_XP, QUEST_PROGRESS, RUNE_XP}` / `BYPRODUCT` なし / `firstDiscovery=false`。対象入力は `LifeContainerLotModel.DEFAULT_FURNACE_INPUTS`（原鉱・鉱石・古代の残骸 22 種）のみ。
     - `alch_brew`: `unitBaseMinor=1800`（18 C） / `unitBaseXp=24` / `maxCount=3` / `pricingVersion=1` / `taxPolicyVersion="v1"` / `eligibleBranches={COIN_PAYOUT, JOB_XP, QUEST_PROGRESS, RUNE_XP}` / `BYPRODUCT` なし / `firstDiscovery=false`。
   - `LifeCompanionUiService` の本番 `ActionPricingTable` に上記 2 キーを登録（既存採掘 7 キーは不変）。`LifeMiningPricing.productionTable()` 自体の既存契約は壊さず、`LifeContainerPricing.registerInto(table)` 等で合成する。
   - `RegisteredSourceRegistry`: `("fugu_life", "smelt_batch", 3)` と `("fugu_life", "brew_batch", 3)` を追加登録。
2. **受理メソッド（`LifeCompanionUiService`）**
   - `recordSmeltingActivity(UUID playerId, String inputMaterialName, String worldId, int x, int y, int z, int count, Instant completedAt)`:
     - `inputMaterialName` は `DEFAULT_FURNACE_INPUTS` のみ許可（不正は `IllegalArgumentException`）、`count` は 1..64、通常の `recordMiningActivity` と同じく fresh nonce/canonical parent（`domain=fugu_life`, `entityKind=smelt_batch`, components=[worldId, `x_y_z`, nonce]）、`operationId="smelt:"+playerId+":"+nonce`、`job=MINER`、`actionKey="miner_smelt"`、`evidenceDigest=sha256("smelt_batch:v1:"+playerId+":"+actionKey+":"+inputMaterialName+":"+worldId+":"+x+":"+y+":"+z+":"+count+":"+nonce+":"+completedAt)`。
     - 要求枝は価格テーブルの eligible 4 枝（COIN/JOB/QUEST/RUNE）。`ACCEPTED` 時に `onOutboxChanged.run()`（payout トリガー）。
     - `ACCEPTED` かつ `RUNE_XP` 枝が `COMPLETED` のとき、同一 DB から `reserved_rune_xp` を読み（30% 既定値: `gainedXp * 30 / 100` 切捨て）、`runeXpSpi.grantLifeRuneXp(playerId, amount, "life_smelt", operationId)` を呼ぶ（`DynamicLifeRuneXpSpi` が主スレッド移送）。二重呼び出しなし（fresh parent のため）。
   - `recordBrewingActivity(UUID playerId, String worldId, int x, int y, int z, int count, Instant completedAt)`:
     - `count` は 1..3、canonical parent（`domain=fugu_life`, `entityKind=brew_batch`, components=[worldId, `x_y_z`, nonce]）、`operationId="brew:"+playerId+":"+nonce`、`job=ALCHEMIST`、`actionKey="alch_brew"`、`evidenceDigest=sha256("brew_batch:v1:"+playerId+":"+actionKey+":"+worldId+":"+x+":"+y+":"+z+":"+count+":"+nonce+":"+completedAt)`。
     - `ACCEPTED` 時に `onOutboxChanged.run()`、`RUNE_XP` 完了時に `runeXpSpi.grantLifeRuneXp(playerId, amount, "life_brew", operationId)`。
   - 既存 `miner_stone` 等の採掘 7 キー（`RUNE_XP` なし）は不変。
3. **炉・醸造リスナーの報酬接続（`LifeFurnaceLotListener` / `LifeBrewingLotListener`）**
   - コンストラクタに `(JavaPlugin plugin, LifeCompanionUiService service, LifePluginRuntime runtime, Logger logger)` を追加（既存 `(JavaPlugin)` は reward sink なしの互換/test 用として残す）。`FuguLifePlugin` で新コンストラクタを使用。
   - **かまど**: 手動回収 `handleClickDiff` で `model.claimFurnace(...)` の戻り値 `claimed > 0` のとき、台帳保存後に runtime の DB タスクへ `service.recordSmeltingActivity(playerId, lot.inputKey(), worldUID, x, y, z, claimed, Instant.now())` を投入（queue saturated は FINE ログで握り潰し＝fail-closed、台帳 claimed は保存済みのため再請求不可）。`claimFurnace` 後に `findFurnaceLot(lotId)` で `inputKey()` を取得。`claimed<=0`・自動化タッチ・競合スキップ時は記録しない。
   - **醸造**: 手動回収ループで各ボトルスロットの `claimBrew` が `claimed > 0` のとき、1 回のクリック差分（同 tick 統合バッチ）で合計 claimed を集計し、1..3 の範囲で `recordBrewingActivity` を DB タスクへ投入（万一合計 >3 の場合は 3 以下に分割して複数イベント。通常は 1 イベント）。**手動回収した実瓶に `fugu_life:brew_rewarded`（BYTE=1）PDC を付与**する（player inventory と cursor のうち同一 `brew_lot` ID かつ未 `brew_rewarded` の実在スタックを claimed 数までスタンプ。台帳保存後に実行）。`brew_rewarded` 既付与の瓶はクレーム対象から除外（pre スナップショットで検出したら skip）。生成瓶のスタンプ時も `brew_rewarded` 付与済みの瓶は新規生産/再スタンプ対象外（fail-closed）。
   - 報酬イベントは **実移動数（claimed）のみ**を対象とし、未印・自動化・非所有者・取出イベント単独・競合/automation touch スキップでは 0。TP/ホッパー等での自動取出では `InventoryClickEvent` が発生しないため記録されない。
   - 既存の契約テスト `LifeContainerLotListenerContractTest` を Slice 2B の接続（`LifeCompanionUiService` 参照・`brew_rewarded`・`recordSmeltingActivity`/`recordBrewingActivity`）に合わせ更新。旧「報酬参照なし」禁止リストは撤去し、代わりに「実移動数/claimed>0 のみ記録」「`FurnaceExtractEvent` 不使用」等を検証。`FuguLifePluginConnectionProofTest` も新コンストラクタ・`brew_rewarded`・`recordSmeltingActivity` 等の参照に合わせ更新。
4. **プラグイン配線・説明**
   - `FuguLifePlugin`: `LifeFurnaceLotListener(this, service, runtime, getLogger())` / `LifeBrewingLotListener(this, service, runtime, getLogger())` へ変更。
   - `plugin.yml` の説明を Slice 2B（採掘師の採掘＋精錬、錬金術師の醸造、依頼受取、コイン/国庫支給、生活ルーン XP 還元、設置/炉/醸造ロット追跡、CLAIMED 即時反映）に更新。`config.yml` の設定キーは変更なし（コメントのみ更新可）。

### 2.2 CLAIMED 即時反映（state page push）
1. **`LifePayoutDispatcher`**
   - 既存コンストラクタ互換を維持し、`Consumer<UUID> questSettledNotifier` を受け取るコンストラクタ（または setter）を追加（既定は no-op）。タイムアウト値注入コンストラクタも維持。
   - `applyLifeQuestSlotTransition` が実際にスロットを `CLAIMING→CLAIMED`（または `QUARANTINED`）へ 1 行更新したとき、更新した `player_uuid` を返す。`applyStatus` は同一 Tx（UPDATE outbox + slot 遷移 + `QuestBonusReconciler.reconcileAllWaitingInTx`）が **COMMIT 成功した後に** notifier を 1 回呼ぶ（Tx 内では呼ばない）。notifier の例外はログして握り潰し、dispatcher の状態適用を妨げない。
   - slot 遷移が 0 行（既に CLAIMED/QUARANTINED・acceptance なし・LIFE_PAY 等）や UNKNOWN_PENDING・CAS 敗北・Tx 失敗時は notifier を呼ばない。
2. **`LifeCompanionBridge.pushStateToPlayer(UUID playerId)`**
   - 新設。既存セッションがあるオンラインプレイヤーに対し、DB エグゼキュータ上で最新 `STATE_PAGE` 群（`service.encodeStatePages(playerId)`）と `HUD_SNAPSHOT`（`service.encodeHudSnapshot(playerId)`）を構築し、`runtime.runOnMain(() -> deliverOutbound(frames))` で送信する。フレームは `OutboundFrame(playerId, bytes)` とし、`deliverOutbound` のオンライン・session/world 世代検証を通す。セッションなし・プレイヤーオフライン・state unavailable・キュー飽和・例外は FINE ログで握り潰し（既存挙動を壊さない）。
   - `FuguLifePlugin` で `LifePayoutDispatcher` に `playerId -> { LifeCompanionBridge b = bridge; if (b != null) b.pushStateToPlayer(playerId); }` を渡す。`onDisable` 時は dispatcher を先に null 化し、notifier 発火時も bridge null チェックで安全。
   - 単体テスト: dispatcher notifier が CLAIMED/QUARANTINED の成功 Tx 後 1 回呼ばれる／再送・UNKNOWN・非 LIFE_QUEST・CAS 敗北・Tx 失敗では呼ばれない。`LifeCompanionBridgeTest` に `pushStateToPlayer` が session ありオンラインで STATE_PAGE+HUD を送信し、session なし/オフライン/世代不一致では送信しないテストを追加（`DirectLifePluginRuntime`＋FakePlayers 利用）。
3. **実クライアント UI シナリオ（`LifeSlice1UiBotScenario`）**
   - Slice 2B では受取後 `/life` 再オープン不要で `CLAIMED(3)` の STATE_PAGE が届くことを検証する。`CLAIM_VERIFY` は push 待ちのみ行い、再オープン経路を撤去（または `reopen` せずにタイムアウト FAIL）。`reopenCount` は削除または常に 0。受取完了・受取済み表示・所収入反映・2 枚目スクリーンショットは維持。report/summary の証跡で「再オープンなしで受取済み表示」を確認。

### 2.3 ライブ検証シナリオ（`distribution`）
- 新規 `distribution/live-test/scenarios/b245b-life-slice2b.mjs`＋`overlays/b245b-life-slice2b.yml`（Slice 2A overlay と同一内容）。`b245b-life-slice2a.mjs` は不変。
  - **Step 1〜7**: Slice 2A フロー（実依頼生成→採掘→受取→rune XP→`/life`→反ファーム→`treasury_minor=0`）を回帰確認（回帰 1〜7 を維持したため新規コンテナ検証は Step 8/9）。
  - **Step 8（新規・精錬）**: アリーナ付近に RCON `setblock` でかまど設置（例: 50000 151 49998）→ bot がかまどを開き、原鉄 `minecraft:raw_iron` を入力スロット・石炭 `minecraft:coal` を燃料スロットへ **手動クリック（shift-click 等）**で投入 → 精錬完了（約 10 秒）を待ち、結果スロットの鉄インゴットを手動で取り出す（`InventoryClickEvent` rawSlot=2）→ `life_activity_parents` に `action_key='miner_smelt'`, `job_id=0`, `count=1` が記録され、`life_payout_outbox` に `LIFE_PAY` `gross_minor=600`（非メイン Lv1 なら net=600）が `CONFIRMED`、MINER `life_job_progress.total_xp` が +8、`life_activity_branch_claims` に `COIN_PAYOUT/JOB_XP/RUNE_XP` 完了、必要なら依頼進捗も増加、を DB で確認。FuguCombat `players.yml` の `life-xp` が 30% 還元分（8 XP の 30% = 2）増えることも確認（`FuguCombat/players.yml` flush 待ち）。
  - **Step 9（新規・醸造）**: RCON `setblock` で醸造台設置 → bot が醸造台を開き、水入り瓶 `minecraft:potion[minecraft:potion_contents={potion:"minecraft:water"}]`×1（または複数）とネザーウォート `minecraft:nether_wart`、ブレイズパウダー `minecraft:blaze_powder` を手動クリックで該当スロット（瓶 0..2 / 材料 3 / 燃料 4）へ投入 → 醸造完了（約 20 秒）を待ち、生成瓶（`awkward` ポーション等）を手動で取り出す → `action_key='alch_brew'`, `job_id=4`, `count=claimed`（1..3）が記録され、`LIFE_PAY` `gross_minor=1800*count`（非メイン Lv1）が CONFIRMED、ALCHEMIST `total_xp` +24*count、branch claims `COIN_PAYOUT/JOB_XP/RUNE_XP` 完了、FuguCombat `life-xp` +7*count を確認。手動取出した瓶の `brew_rewarded` PDC は単体テストで担保（ライブでは必要なら所持品検査を追加可）。
  - 既存 Slice 2A の反ファーム確認・`treasury_minor=0` 通常回チェックも維持（または回帰 Step で確認）。
  - `budgetMs` は余裕を見て 10 分。Mineflayer 操作は手動クリック経路（`clickWindow` 等）を使い、ホッパー/コマンド投入で代用しないこと（所有者・自動化除外の検証にならないため）。かまど/醸造台への手動投入・取出が成立したことをサーバー状態（結果スロット/醸造スロット）で確認してから待機する。
- `real-client-test.ps1` は変更不要（UI シナリオの再オープン撤去のみ clientBot 側）。ただし `b245b-slice1-ui` の名前は既存どおり利用。

## 3. 確定仕様・内部固定値
- 精錬: action key `miner_smelt`、6 C（600 minor）/ 8 XP / maxCount 64 / job `MINER(0)` / 枝 `{COIN_PAYOUT, JOB_XP, QUEST_PROGRESS, RUNE_XP}` / 入力 `DEFAULT_FURNACE_INPUTS` 22 種 / taxPolicyVersion `v1` / pricingVersion 1。
- 醸造: action key `alch_brew`、18 C（1,800 minor）/ 24 XP / maxCount 3 / job `ALCHEMIST(4)` / 枝 `{COIN_PAYOUT, JOB_XP, QUEST_PROGRESS, RUNE_XP}` / taxPolicyVersion `v1` / pricingVersion 1。
- `RUNE_XP`: 凍結既定 30%（`reserved_rune_xp = gainedXp * 30 / 100` 切捨て、`LifeActivityService` 既存計算）を `LifeRuneXpSpi` へ `sourceKey="life_smelt"` / `"life_brew"`、operationId は活動 event の operationId（`smelt:<player>:<nonce>` / `brew:<player>:<nonce>`）で還元。通知は既存 `LifeRuneXpProvider` の SP 上昇時のみ。
- 活動記録は実移動数（claimed）のみ。`brew_rewarded` = `fugu_life:brew_rewarded`（BYTE=1）。`brew_lot` 既存仕様維持。
- `LIFE_QUEST` 支払確定（CONFIRMED）／隔離（UNPROVABLE_QUARANTINED）でスロット遷移が成功した Tx の COMMIT 後に、対象プレイヤーへ現在の STATE_PAGE＋HUD_SNAPSHOT を push。再オープン不要で UI が `CLAIMED` に更新されること。

## 4. 非ゴール（本スライスでやらない）
- 他職（農林料理師・漁師・鍛冶職人・建築士・探検家）の活動・報酬接続、実スキル 14 技、同意実作用、ワンド実施工、修理、リロード、マイルストーン受取、有料メイン切替、Jobs/RPG 切替、国庫ブースト `TreasuryBoostSpi`、Wave 2 の各専用 SPI（FuguCooking/FuguPotions 3D/錬金炉等）。
- 炉/醸造の自動化（ホッパー）への報酬付与、`InventoryDragEvent` 等の網羅拡張、`ORIGIN_UNKNOWN` 管理リセットコマンド。
- `fugu-life-core`・`fugu-core-api`・`fugu-combat` の変更、本番配備、`pins.json`、本番プレイヤーデータ。

## 5. 検証・完了条件（結果）
- 単体テスト: `fugu-life` **353 テスト全 PASS**（failures=0/errors=0/skipped=0）、`:fugu-life:verifyLifeArtifacts` PASS、`:fugu-companion-fabric:compileClientBotJava`／`:fugu-companion-fabric:test` PASS。
- 独立パトロール 4 班（ember×3＋subq-savant×1）: A（価格/活動/ルーン）PASS・B（リスナー報酬/`brew_rewarded`）PASS・C（push/配線/UI）PASS・D（ライブシナリオ/横断）は P1 1 件（ALCHEMIST ACTIVE 依頼の日次前提）と P2 を指摘→修正→再パトロール合格。最終 P0=0 / P1=0。
- 2-Bot ライブ `b245b-life-slice2b` **2 回連続 PASS**（`20261219-021839-custom-p14012` / `20261219-022033-custom-p22628`、9/9 ステップ、`fuguOrViaErrorCount=0`、変更モジュールエラー 0）。実測: 精錬 `miner_smelt` count1・LIFE_PAY 600 CONFIRMED treasury=0・MINER +8 XP・life-xp +2、醸造 `alch_brew` count1・LIFE_PAY 1800 CONFIRMED treasury=0・ALCHEMIST +24 XP・ACTIVE 依頼 progress 0→1・life-xp +7。回帰（採掘・依頼受取・反ファーム・国庫非発火）も PASS。
- 実クライアント `b245b-slice1-ui -RequireCompanion` PASS（`20261219-022227-slot-3-p15832`、`reportPass=true`、スクリーンショット 2 枚、`fuguErrors=0`、Companion ゲート検証済み）。`quest_claim_ui_click`: `statePush=immediate`・`statusWireAfter=3(CLAIMED)`・stateVersion 11→13・`reopen` なし。独立 Visual QA（`gemini-4-neon-high`）PASS（熟練・採掘師 完了→受取済み、受取/リロール無効、所持金 ¥530.24→¥4,530.24 +4,000.00、異常なし）。
- 検証スロット `slot-3` 完全復元（2,280 ファイル SHA-256 一致 ok=2280/diff=0/missing=0/extra=0）、lease `lease-cf1a24f1a683` 解放、一時バックアップ・一時台帳削除。
- `main` 統合、`STATUS.md`/`NEXT-CONTEXT.md` 更新（main 側）、本計画書 CLOSED 化、監査ログ [2026-12-19-B-245b-slice2b-verification.md](../audits/2026-12-19-B-245b-slice2b-verification.md) 作成、証跡 [2026-12-19-B-245b-slice2b-evidence](../audits/2026-12-19-B-245b-slice2b-evidence/)。
