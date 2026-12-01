# B-130 P4 設計メモ — レイドループ・2箇所抽出・死亡/時間切れ精算・Bags/Auction/DeathKeep 接続

作成: 2026-11-29（改訂 v5: Round 4 再監査 R4-P0-01〜02 / R4-P1-01 / R4-P2-01 解消反映）  
親計画書: [B-130-MODULAR-RAID.md](B-130-MODULAR-RAID.md)  
前提: [B-130-P3-DESIGN.md](B-130-P3-DESIGN.md)（P0〜P3 CLOSED）  
パトロール: [B-130-P4-PATROL.md](../audits/B-130-P4-PATROL.md)  
状態: **CLOSED（2026-11-30。パトロール Round 6＋追補 P0/P1=0、単体 257/257 PASS、`raidmap-p4-loop` 2 回連続 PASS。検証台帳: [B-130-P4-VERIFICATION.md](../audits/B-130-P4-VERIFICATION.md)）**

---

## 1. ユーザー確定事項（2026-11-29）

- **装備方式**: **自前装備のまま持ち込み**（自分の所持品のまま突入し、レイド内で獲得した戦利品のみに PDC タグ `fugu_raid:raid_loot` + `fugu_raid:raid_run_id` を付与して自前装備と厳密分離。自前装備は死亡・時間切れ・途中退出・切断のいずれでも一切ロストしない）。
- **死亡・時間切れルール**:
  - **死亡**: レイド戦利品のみ **全ロスト**、自前装備（消滅/バインド呪い付き含む）・経験値は **100% 保護**。`DeathKeep` エスクローはレイド内死亡では発動させない。
  - **時間切れ**: レイド戦利品の **半分（`floor(totalUnits * 0.5)`）を個数単位でランダム持ち帰り**、残りは消滅。持ち帰り分は ItemMeta/耐久/エンチャントを維持したまま PDC タグを除去して通常アイテム化。
- **抽出ポイントと制限時間**:
  - 制限時間: 既定 **20 分（1200 秒）**（config で 30〜7200 秒に変更可、単調時計 `System.nanoTime()` 基準）。
  - 抽出ポイント: **2 箇所**（最上階 `primary` 出口＋予備階 `secondary` 予備出口）。どちらかの抽出点付近（半径 3.0m・`|dy| <= 2.5`）に **5 秒間留まると抽出成功**（ActionBar にカウントダウン表示、エリア外移動・ダメージ・死亡等で即時中断）。
- **Bags / Auction / 外部コマンド接続**:
  - **レイド中は使用禁止**: コマンドは厳格な許可リスト（Allowlist）方式で遮断し、バッグ開封・エンダーチェスト・シュルカー/バンドル収納・外部コンテナ/エンティティ格納・戦利品クラフト/加工を全遮断。
  - **抽出後は自由**: 抽出成功（および時間切れ持ち帰り分）の戦利品は PDC タグを除去して通常アイテム化し、通常ワールドへ戻った直後から `FuguBags` 収納や `/auction sell` 出品が可能。満杯時オーバーフローは FuguCore 郵便（`/fugu claim`）へ原子的・冪等に安全配送。

### 非ゴールと境界ポリシー（P1-02 / P0-05 明確化）

- `fugu-bags` / `fugu-auction` / `fugu-player-ux` / `fugu-enchant-bridge` / `fugu-combat` / `fugu-core` 本体のコード変更は行わない（`fugu-raid` 側のイベント優先度・キャンセル契約・softdepend のみで安全接続）。
- `FuguRaid` は `BagStore`・`bags.yml`・`lockEscrow`・`unlockEscrow`・バッグ内容変更 API を一切呼び出さない（突入時に既存オープン中だったバッグを通常 close する際のみ、FuguBags 自身の標準 close 挙動に委ねる。レイド中の開封拒否時は `InventoryOpenEvent` キャンセル後に `closeOpenView` でロック解除するだけのため、FuguBags の `onClose` / `saveAsync` すら発火しない）。
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、playit、秘密ファイル、プレイヤー DB（オフライン `playerdata` 直接読み書き含む）、`docs/design/` には一切触れない。

---

## 2. 2 箇所の抽出ポイント・ジオメトリ・ワールド設定（P1-05 / P1-07 / P2-04 / P2-07）

### 2.1 レイアウト拡張（`RaidModuleType.SECONDARY_EXIT` / `RaidExtractPoint`）

- `RaidModuleType` に `SECONDARY_EXIT`（表示名: 予備出口）を追加。
- **Primary 抽出ポイント**: 最上階（`floor = floorCount - 1`）の `EXIT` セル `(width - 1, depth - 1)`。
- **Secondary 抽出ポイント**（`raid.run.secondary-extract: true`、既定 true）:
  - 対象階: `secFloor = Math.max(0, floorCount - 2)`（2F→1F(0)、3F→2F(1)、4F→3F(2)）。
  - 選出ルール: `secFloor` 内で `ENTRANCE`・`EXIT`・全 `ELEVATOR`・既存抽出点を除外し、さらに「そのセルを `SECONDARY_EXIT` に変換しても全階合計で `LOOT` が 1 室以上残る」候補のみから決定論的（seed 固定順）に 1 セルを選出。候補が 0 件なら明示的に `IllegalStateException` で生成失敗とする。
  - 部屋サイズ決定（**P2-04 解消**）: `RaidLayoutGenerator.determineRoomSize()` は推奨範囲 `[prefMin, prefMax]` を config の `[minRoomSize, maxRoomSize]` へクランプする際、`lo > hi` を swap せず `if (prefMax < minRoomSize) { lo = hi = minRoomSize; } else if (prefMin > maxRoomSize) { lo = hi = maxRoomSize; } else { lo = Math.max(prefMin, minRoomSize); hi = Math.min(prefMax, maxRoomSize); }` とし、全戻り値が必ず `minRoomSize <= w,d <= maxRoomSize` を満たす不変条件を保証（既定 `8..25` の決定論は P3 と完全一致）。`SECONDARY_EXIT` の推奨サイズは `12..16`。
- **通行安全なマーカージオメトリ（P1-05 #4 解消＋P3 互換維持）**:
  - Primary (`EXIT`): 中央 `(mid, floorY+1, mid)` に `LODESTONE`（P3 ライブ検証と互換）、周囲床 `(mid±1, floorY, mid)` / `(mid, floorY, mid±1)` と天井 `(mid, floorY+interiorHeight+1, mid)` に `SEA_LANTERN`。**`floorY+2` と `floorY+3` は必ず AIR** とし、プレイヤーがロードストーン上（feet=`floorY+2`, head=`floorY+3`）または隣接床に安全に立てることを保証。
  - Secondary (`SECONDARY_EXIT`): 中央 `(mid, floorY+1, mid)` に `LODESTONE`、周囲床 `(mid±1, floorY, mid)` / `(mid, floorY, mid±1)` と天井 `(mid, floorY+interiorHeight+1, mid)` に `EMERALD_BLOCK`（緑の目印で Primary と区別）。同じく **`floorY+2` と `floorY+3` は必ず AIR** とし、中央灯・チェスト・昇降センサー・廊下 carve と一切重ならない。
- **`RaidExtractPoint`（純 Java 不変 record）**: `(String id, int floor, int x, int y, int z, RaidCell cell)`。座標 `(x, y, z)` は必ず成功世代の `cellStride / floorY / floorSeparationX` を使って `RaidCoordinates` 経由で計算（`x = detectorX`, `y = floorY + 1`, `z = detectorZ`）し、`RaidBuildPlan.extractPoints()` に不変保持。`/raid map` の `extract=`、合成、抽出セッション判定がすべて同一インスタンスを参照する。

### 2.2 ワールド難易度・設定の毎回適用（P1-07）と `Chest.update()` 検査（P2-07）

- `RaidWorldService.ensureWorld()` は新規作成・既存ワールド取得の **両方** で共通の `configureWorld(World)` を必ず実行し、以下を毎回適用する（既存 `WorldBorder` は上書きしない）:
  - `Difficulty.NORMAL`、`DO_MOB_SPAWNING=false`、`KEEP_INVENTORY=true`、`DO_DAYLIGHT_CYCLE=false`、`DO_WEATHER_CYCLE=false`、`autoSave=false`、固定時刻・晴天。
- `PaperRaidBlockApplier.applyChest`: `if (!chest.update(true, false)) throw new IllegalStateException("Failed to update raid chest state");` を実装し、P3 残件 `P2-R2-01` を完全解消する。

---

## 3. 戦利品ライフサイクル・PDC タグ・持ち逃げ／増殖防止（P0-01 / P0-02 / P2-01 / P2-06）

### 3.1 単一 PDC 定数定義（P2-01 / P2-06）

`RaidLootTag` の定数 1 箇所だけでキーを定義し、`NamespacedKey.fromString(...)` で名前空間を `fugu_raid` に完全固定する:

- `fugu_raid:raid_loot` (`BYTE = 1`) — レイド戦利品印
- `fugu_raid:raid_run_id` (`STRING = runId`) — 獲得したランの識別子
- `fugu_raid:raid_drop_owner` (`STRING = playerUuid`) — レイド内で自前未タグ品を落とした所有者の `Item` エンティティ印
- `fugu_raid:raid_drop_run_id` (`STRING = runId`) — 上記ドロップが発生したランの識別子

**基本不変条件**: どこにあってもレイド由来のアイテムには `raid_loot=1` と現行 `raid_run_id` が付与され、通常アイテムへ戻せるのは **正当な抽出（`EXTRACTED`）または時間切れ保持確定（`TIMED_OUT`）の瞬間だけ**。別 run / 不明 run の `raid_run_id` を持つアイテムは絶対に正規化せず、fail-closed で除去する。

### 3.2 全出口のタグ付与と外部退避・増殖の全面遮断（P0-01 / P1-02）

1. **チェスト・インベントリ操作の網羅**:
   - `InventoryOpenEvent`（`fugu_raid` 内 `Chest`）: トップインベントリ全非空気スタックへ現行 `runId` タグを付与。
   - `InventoryClickEvent` (`EventPriority.LOWEST`) / `InventoryDragEvent` (`EventPriority.LOWEST`)（`fugu_raid` 内または参加者）:
     - トップがレイド内 `Chest` ならクリック/ドラッグ解決前にトップ全非空気スタックへタグを付与（通常クリック、Shift、数字キー 1..9、F オフハンド入替、ダブルクリック、Q/Ctrl+Q、ドラッグをすべて網羅）。
     - レイド中の `ClickType.CREATIVE`（中クリック複製等）はキャンセル。
     - `raid_loot` を含む操作（`currentItem`, `cursor`, `hotbarButton` 対象, `oldCursor`, `newItems` のいずれかが `raid_loot`）で、対象先が `BUNDLE`・`SHULKER_BOX`・`FuguBag`・またはプレイヤーインベントリ/レイドチェスト以外のトップコンテナ（かまど・金床・砥石・鍛冶台・醸造台・エンダーチェスト・ホッパー・ドロッパー・ディスペンサー・樽・トロッコ等）へ入る操作はすべてキャンセル。
2. **非プレイヤーコンテナ・エンティティ・破壊・加工の全面遮断**:
   - `InventoryOpenEvent` (`EventPriority.HIGHEST`): `fugu_raid` 内またはアクティブ参加者が `Chest`（レイド内戦利品チェスト）と `Player`/`CRAFTING` 以外の外部 GUI（`ENDER_CHEST`, `SHULKER_BOX`, `ANVIL`, `GRINDSTONE`, `SMITHING`, `FURNACE`, `BLAST_FURNACE`, `SMOKER`, `BREWING`, `HOPPER`, `DROPPER`, `DISPENSER`, `BARREL`, `CHEST_MINECART` 等）および `FuguBags` GUI（`holder.getClass().getName().equals("dev.fugu.bags.BagGui$Holder")`）を開くのをキャンセル。
   - `InventoryMoveItemEvent` / `InventoryPickupItemEvent` (`EventPriority.LOWEST`): 発生元または先が `fugu_raid` なら無条件キャンセル（未開封チェスト含むホッパー/ドロッパー/ホッパートロッコ搬出を完全封鎖）。
   - `CraftItemEvent` / `PrepareItemCraftEvent` / `PrepareAnvilEvent` / `PrepareGrindstoneEvent` / `PrepareSmithingEvent`: 材料のいずれかに `raid_loot` が含まれる場合は結果クリア＆キャンセル。
   - `BlockBreakEvent` / `BlockPlaceEvent` (`EventPriority.LOWEST`): ラン中（`STARTING`/`ACTIVE`/`FINISHING`）の `fugu_raid` 内では **GameMode に関係なく** 全プレイヤーの破壊・設置をキャンセル。
   - `PlayerInteractEntityEvent` / `PlayerArmorStandManipulateEvent`: `fugu_raid` 内での `ItemFrame` / `GlowItemFrame` / `ArmorStand` / 貨物・ホッパートロッコ操作をキャンセル。
3. **地面ドロップ・拾得・自動収納遮断（P0-01 / P1-02 / P2-06）**:
   - `PlayerDropItemEvent` (`EventPriority.LOWEST`, `fugu_raid` 内):
     - ドロップ対象が `raid_loot` なら **キャンセル**（地面へ逃がして死亡/時間切れ回避する抜け道を封鎖）。
     - 自前未タグ品なら、`Item` エンティティの PDC に `raid_drop_owner=<uuid>` と `raid_drop_run_id=<runId>` を付与。
   - `ItemSpawnEvent` / `BlockDropItemEvent` (`EventPriority.LOWEST`, `fugu_raid` 内): 有効な現行ランの `raid_drop_owner` + `raid_drop_run_id` を持たない `Item` が生成された場合は即座に `ItemStack` へ `raid_loot=1` + `raid_run_id=<currentRunId|orphan>` を付与。
   - `EntityPickupItemEvent` (`EventPriority.LOWEST`, `BagPickupListener` HIGH より前!):
     - `fugu_raid` 内で、`Item` が現行ランの自前ドロップ印を持ち、かつ `owner == picker` かつ `ItemStack` が未タグであれば、未タグのまま拾得を許可（部分拾得でも残余エンティティの印を維持）。他人が他者の自前ドロップを拾おうとした場合はキャンセル。
     - それ以外の `fugu_raid` 内拾得は **LOWEST 時点で即座に `raid_loot=1` + `raid_run_id=<runId>` を `ItemStack` へ付与して `item.setItemStack(tagged)`** する。これにより後続の `BagPickupListener`（HIGH）で `BagSlot.prototype.isSimilar(probe)` が確実に `false` となり、同種素材入りバッグへの自動収納が `0` 個になることを構造上保証する。
   - ラン開始時・終了時・マップ再生成時に `fugu_raid` 内の全 `Item` エンティティを掃除し、次ランへ地面アイテムを一切残さない。

### 3.3 FuguBags 遮断とロックリークゼロ保証（P1-01 / P1-02）

- `RaidBagSoftDep` は `BagGui.Holder`（package-private）を直接参照せず、クラス名 `"dev.fugu.bags.BagGui$Holder"` と公開 `BagQueryService`（`isBag`, `instanceId`, `closeOpenView`）のみで実装（FuguBags 未導入でもクラスロード例外を出さない）。
- **4 重防御**:
  1. ラン突入時: すでにバッグ GUI を開いていれば `player.closeInventory()` で通常クローズ。
  2. `InventoryClickEvent` (`LOWEST`): インベントリ内のバッグ右クリックをキャンセル（`BagInteractListener.onInventoryClick` は `HIGH, ignoreCancelled=true` のため `BagService.open()` 自体を未実行で阻止）。
  3. `PlayerInteractEvent` (`LOWEST`): 手持ちバッグ操作時にレイド中禁止メッセージを出しキャンセル（ただし `BagInteractListener.onUse` は `HIGH, ignoreCancelled=false` のため `open()` が続行する前提で 4 番目を必須とする）。
  4. `InventoryOpenEvent` (`HIGHEST`): `holder` が `BagGui$Holder` なら **キャンセル** し、`try / finally` で **当該プレイヤー自身の所持品/オフハンド/カーソルにあるバッグ `instanceId` のみ** を対象に `BagQueryService.closeOpenView(id)` を呼んで `Lock.OPEN` を即時解放する（`InventoryOpenEvent` キャンセル時点ではプレイヤーはまだ `BagGui` を開いていないため `BagService.closeOpenView` 内の `player.closeInventory()` は走らず、`BagGuiListener.onClose` / `saveAsync()` も発火しない。また他人のバッグ instance には一切触れない）。

### 3.4 コマンド遮断（厳格 Allowlist 方式・P1-06）

- 純 Java `RaidCommandGuard.isAllowed(String rawCommand, Set<String> allowedRoots)`: 
  - 先頭の `/` を除去、連続空白を正規化、root の先頭 `plugin:` 名前空間のみを剥がして小文字化し、root と第 1 引数を分離。
  - 既定の許可 root のみ通過: `raid`, `msg`, `tell`, `w`, `r`, `reply`, `list`（`raid.run.allowed-commands` で設定可）。
  - これにより `/bag`, `/fugubags:bag`, `/backpack`, `/bp`, `/auction`, `/fuguauction:auction`, `/ah`, `/fugu claim`, `/fugu`, `/menu`, `/trade`, `/shop`, `/deathkeep`, `/enderchest`, `/ec`, `/home`, `/tpa`, `/spawn`, `/warp`, `/back`, `/tp` 等の全エイリアス・全外部 GUI コマンドを漏れなく遮断（RCON コンソールコマンドは `PlayerCommandPreprocessEvent` を通らないためライブテストの RCON 操作には影響しない）。
  - `raid.run.block-commands-for-op: true`（既定）では権限判定より先に OP を含めて遮断。`/raid` 自体は許可リストに含まれるため、OP の `/raid end` および一般プレイヤーの `/raid leave/status/map` はラン状態に応じて正常動作する。

---

## 4. 一回きり精算状態機械・42 スロット統一走査・死亡/抽出/時間切れ/回復（P0-02〜05 / P1-03〜04 / P1-08）

### 4.1 統一スロット列挙（P0-02）

インベントリ走査・カウント・タグ除去・削除・50% 分割はすべて **一意の 42 スロット番号**（`RaidInventorySlots`）で行う（`getContents()` と防具/オフハンドの二重走査を禁止）:

- `0..35`: `inv.getStorageContents()`
- `36..39`: `inv.getArmorContents()`（36=boots, 37=leggings, 38=chestplate, 39=helmet）
- `40`: `inv.getItemInOffHand()`
- `41`: `player.getItemOnCursor()`

全精算で `player.closeInventory()` を呼ぶ **前** にスロット 41（カーソル）を確定処理し（削除・タグ解除移動・郵便配送のいずれか完了後に `player.setItemOnCursor(null)`）、`closeInventory()` 後もカーソルが空であることを再検証する。

### 4.2 ラン状態機械・参加者状態機械・P2/P3 ビルド統合（P0-03 / P1-03）

- **ラン状態 (`RaidRunState`)**: `IDLE -> STARTING -> ACTIVE -> FINISHING -> ENDED (-> IDLE)`。
- **参加者状態 (`RaidParticipantState`)**: `ACTIVE -> SETTLING -> EXTRACTED | DEAD | TIMED_OUT | LEFT | QUIT`。
- **相互排他と二重精算ゼロ**:
  - 全精算入口（抽出完了・死亡・時間切れ・`/raid leave`・`/raid end`・`PlayerQuitEvent`・`onDisable`）はメインスレッド直列実行とし、入口で `runId` 一致と `participant.state == ACTIVE` を検証して即座に `SETTLING` へ遷移する。既に `SETTLING` または終端状態なら完全 no-op。
  - ラン全体終了（時間切れ・`/raid end`）は `ACTIVE -> FINISHING` へ遷移してから残存 `ACTIVE` 参加者を 1 人ずつ `SETTLING -> TIMED_OUT` へ精算するため、同 tick の抽出完了や `/raid end` 連打と絶対に競合しない。
- **P2/P3 ビルドとの一本化（P1-03）**:
  - `STARTING` / `ACTIVE` / `FINISHING` の間は、二重 `/raid start`、`/raid test`、`/raid rebuild` を明示的に拒否する（進行中ランを P3 supersede で暗黙破壊しない）。
  - `/raid start [seed]` は毎回新 `runId` を採番し、必ず新 generation のマップビルド（チェスト完全再初期化＋地面 Item 全掃除）を実行。P4 待機キュー（`runWaitQueue`）は P2/P3 の `pendingVisitors` と分離し、転送成功後にのみ `ACTIVE` 参加者へ登録する。ビルド失敗・キャンセル時はラン状態を `IDLE` へ巻き戻す。

### 4.3 抽出チャンネルと原子的郵便フォールバック（P0-03 / P1-04）

- `RaidExtractionTracker`（純 Java）は `System.nanoTime()` 単調時計ベースで `deadlineNanos = startedNanos + extractSeconds * 1_000_000_000L` を管理（ラグ下でも 5 秒未満成功しない）。ActionBar の残り秒数表示（`ceil(remainingNanos / 1e9)`）と実成功タイミングを完全一致させる。
- 即時キャンセル経路: `PlayerMoveEvent`（半径 `> extractRadius` または `|dy| > 2.5` または階/ワールド変化）、`PlayerTeleportEvent`、未キャンセル `EntityDamageEvent`（`finalDamage > 0`）、`PlayerDeathEvent`、`PlayerQuitEvent`、`PlayerChangedWorldEvent`、`/raid leave`、`/raid end`、タイムアウト、`onDisable`。
- 5 秒到達時は `online && !dead && inRaidWorld && participant.state == ACTIVE` を再検査してから `settleExtract` へ進む:
  - 0..40 スロットの現行 `runId` 戦利品はタグ除去（別/不明 `runId` の汚染品は除去）。
  - スロット 41（カーソル）が現行 `runId` 戦利品なら: (a) 0..35 に空き/スタック可能枠があればクローンをタグ除去して格納しカーソルをクリア、(b) 完全満杯なら **`RaidMailboxFallback`（原子的・冪等郵便）** へ送る。
  - **`RaidMailboxFallback` 契約（P0-03）**:
    - 冪等キーは `raid:p4:<runId>:<playerUuid>:<settlementType>:slot<slotIndex>` で固定（再試行でも変えない）。
    - クローンをタグ除去し、実 `amount` のまま `serializeAsBytes()` → Base64 で `RewardGrantService` へ送る。
    - **`RewardGrantService` が登録済みかつ `OK`（または既付与重複）を返した場合にのみ元スロットを消去**する。Core 未導入・非 ACTIVE・例外・失敗時は元スロットのタグ付き品をそのまま保持し、**地面ドロップや無断通常化・無断喪失は絶対にしない**。

### 4.4 死亡精算 — `PlayerDeathEvent` LOW キャンセルによる 100% 自前装備保護（P0-02 / P0-05 / P2-03）

- `RaidDeathListener.onDeath(PlayerDeathEvent)` は **`EventPriority.LOW`**（`BagInteractListener.onDeath` LOWEST の直後、`BindingCurseListener` HIGH・`DeathKeepListener` MONITOR・`VanishingCurseListener` MONITOR の前）で、`fugu_raid` 在場者またはアクティブラン参加者の死亡を捕捉:
  1. `event.setCancelled(true);` および `event.setReviveHealth(maxHealth);`（`Attribute.MAX_HEALTH` 基準、最小 1.0）。
  2. 防御的二重化として `event.setKeepInventory(true); event.getDrops().clear(); event.getItemsToKeep().clear(); event.setKeepLevel(true); event.setDroppedExp(0);` も設定。
  3. これにより `ignoreCancelled = true` を持つ `VanishingCurseListener`（消滅呪い自前品保護）、`BindingCurseListener`（バインド呪い保護＆`itemsToKeep` 汚染ゼロ）、`DeathKeepListener`（新規エスクロー 0・Bag `Lock.ESCROW` 0・既存エスクロー GUI 誤発火 0）がすべてスキップされる（他モジュール無改造で **P0-05 / P2-03** を完全解消）。
  4. 同期的に `settleDeath(player)`（`ACTIVE -> SETTLING -> DEAD`）を実行し、42 スロット全走査で全 `raid_loot`（現行・不明問わず）を即座に削除して `closeInventory()`、火・落下距離・満腹度を安全リセット、BossBar/抽出進捗を解放、帰還予約（`PendingRecovery`）を記録して次 tick で通常ワールド `returnLocation` へ転送する。
  5. 万一別要因で非キャンセル死亡が通過した場合の保険として `PlayerRespawnEvent` (`HIGHEST`) でも `PendingRecovery` 帰還と `raid_loot` ゼロ検査を維持する。

### 4.5 時間切れ 50% ランダム精算（P1-08 / P2-02）

- 純 Java `RaidLootSettlement.splitForTimeout(List<LootSlot> slots, double keepRatio, Random random)`:
  - `keepRatio` は finite かつ `0.0..1.0` にクランプ。`long totalUnits = sum(amount)`、`long keepUnits = (long) Math.floor(totalUnits * keepRatio)`。
  - 全個体が等確率となる無復元ランダム選択（各ユニット添字のシャッフルまたは同等の均等選択）で `keepUnits` 個を選び、元 `slotIndex` 単位で保持個数を集計。`keptTotal + lostTotal == totalUnits` を常に保証。
- Paper 適用:
  - 現行 `runId` の戦利品のみ 42 スロットから収集（別/不明 `runId` の汚染品は即時削除）。
  - 保持個数 `> 0` のスロットは **既存 `ItemStack` を `clone()` して `setAmount(kept)` し `raid_loot`/`raid_run_id` を除去** して元スロットへ書き戻す（ItemMeta・耐久・エンチャント・カスタムモデル・他 PDC を 100% 保持、新規 `ItemStack(Material)` 生成禁止）。保持個数 `0` は `null`。
  - 0..40 スロットは元スロット内で減算するだけなので新たな溢れを生まない。スロット 41（カーソル）に保持分が残った場合のみ、空きスロットへ移し満杯なら原子的郵便（P0-03）へ渡す。

### 4.6 切断・強制停止・再ログイン・`onDisable` 回復契約（P0-04）

- `PendingRecovery(Location returnLocation, String settledRunId)` を参加者一覧から独立したマップに保持し、帰還テレポートが実際に成功するまで削除しない。
- `PlayerQuitEvent`: アクティブ参加中なら `settleQuit(player)`（`ACTIVE -> SETTLING -> QUIT`）で 42 スロットの `raid_loot` 削除・`closeInventory()`・BossBar 解放を行い、`PendingRecovery` を残す。既に `DEAD`/`EXTRACTED` 等なら二重精算しない。
- `PlayerJoinEvent`（次 tick 実行）:
  - 有効な現行 `ACTIVE` 参加者でないプレイヤーの 42 スロットから、あらゆる `fugu_raid:raid_loot` タグ付き品を fail-closed で削除（強制停止 `kill -9` やサーバー再起動後の復帰でも古い戦利品を一切残さない。オフライン `playerdata` は直接読み書きしない）。
  - `PendingRecovery` を持つか、非参加状態で `fugu_raid` 内に居る場合は `returnLocation`（または通常ワールド spawn）へ 1 回だけ安全帰還させる。
- `onDisable()`: 全オンライン参加者スナップショットに対し 1 人ずつ `try / finally` で戦利品削除・`closeInventory()`・BossBar/抽出進捗解放・元位置帰還を行い（1 人の失敗で残りを止めない）、タイマータスク停止後に既存 `world.shutdown()` を呼ぶ。

---

## 5. 設定キー（`config.yml` 追加分・`RaidConfig` バリデーション済み・P2-02）

    raid:
      run:
        duration-seconds: 1200     # 30..7200
        extract-seconds: 5         # 1..60
        extract-radius: 3.0        # 1.0..10.0 (finite)
        timeout-keep-ratio: 0.5    # 0.0..1.0 (finite)
        secondary-extract: true
        block-commands-for-op: true
        allowed-commands:
          - raid
          - msg
          - tell
          - w
          - r
          - reply
          - list

---

## 6. ログ・出力契約（`lootItems` / `keptItems` / `lostItems` は個数合計）

- 完了マップログ: `Raid P4 built gen=<id> seed=<seed> floors=<f> modules=<m> workers=<w> worldPrepareMs=<ms> layoutMs=<ms> synthMs=<ms> batchMs=<ms> totalMs=<ms> ticks=<t> maxTickMs=<0.00> avgTickMs=<0.00> budgetMs=<0.00> overBudgetTicks=<o> edits=<e> changed=<c> skipped=<s> chests=<ch> elevators=<el> extracts=<ex>`
- ラン開始ログ: `Raid P4 run started runId=<id> seed=<seed> durationSec=<sec> extracts=<n>`
- 抽出ログ: `Raid P4 extract player=<name> runId=<id> point=<primary|secondary> lootItems=<units> remainingSec=<r>`
- 死亡ログ: `Raid P4 death player=<name> runId=<id> lostItems=<units>`
- 時間切れログ: `Raid P4 timeout player=<name> runId=<id> keptItems=<units> lostItems=<units>`
- `/raid status`: 既存 P3 キーを維持し末尾に `extracts=<n> run=<IDLE|STARTING|ACTIVE|FINISHING> runId=<id|none> remainingSec=<sec> participants=<p>` を追加（`remainingSec` は単調時計から `ceil(remainingNanos / 1e9)`、非アクティブ時は `0`）。
- `/raid map [floor]`: 既存行に加え `extract=<x>,<y>,<z> floor=<f> id=<primary|secondary>` 行を出力。

---

### 4.7 Round 2 パトロール補強契約（R2-P0-01〜03）

1. **同一ランへの終端後再参加禁止（R2-P0-01）**:
   - `RaidRunSession.addParticipant(uuid)` は `participants.containsKey(uuid)` である限り、状態が `ACTIVE`/`SETTLING` だけでなく `EXTRACTED`/`DEAD`/`TIMED_OUT`/`LEFT`/`QUIT` のいずれであっても再登録を拒否する（1 ラン 1 プレイヤー 1 回限り精算を厳密保証）。`RaidRunService.joinRun()` も事前に終端状態を検査し明確な拒否メッセージを返す。
2. **満杯インベントリ＋自前品カーソル／クラフト欄の無損失退避（R2-P0-02）**:
   - 死亡・途中退出・切断・時間切れ・抽出・`onDisable` の全経路で、`closeInventory()` を呼ぶ **前** に (a) 対象 `raid_loot` を除去/減算して空きを作り、(b) カーソル（スロット 41）およびプレイヤー 2×2 クラフト欄（`CRAFTING` / `WORKBENCH` 入力枠）に残る未タグ自前品をまず `addItem()` で収納し、なお溢れた自前品はカーソル/クラフト欄から **先に抜き出して `null` 化**（`closeInventory()` による `fugu_raid` 地面ドロップを完全にゼロ化）した上で、原子郵便（`raid:p4:<runId>:<playerUuid>:<type>:ow_<idx>`）または `PendingRecovery.overworldOverflow` へ安全退避する。
   - オンライン帰還後に通常ワールド（`!isRaidWorld`）へ到達済みの場合は `addItem` → 郵便 → Core 不在時のみ通常ワールド帰還先足元へドロップし、オフライン/切断時は `PendingRecovery.overworldOverflow` に保持して次回ログイン時に通常ワールドで `addItem` / 郵便配送する。`fugu_raid` 地面への自前品ドロップ・タグ汚染・purge 喪失を構造上ゼロにする。
3. **郵便失敗時の単一精算トランザクション契約（R2-P0-03）**:
   - 抽出（`settleExtract`）: カーソル＋クラフト欄の戦利品溢れを `0..35` へ収められる分を事前計算し、真に溢れる全スロット（カーソル＋クラフト欄）の郵便配送を単一トランザクションとして実行する。**1 スロットでも郵便失敗した場合**は、成功済みスロットのみクリアし失敗スロットはタグ付きのまま元スロットへ残して `closeInventory()` も帰還テレポートもせず、参加者状態を `SETTLING -> ACTIVE` へロールバックしてレイド内で再試行可能にする（未正規化戦利品の通常世界持出し・地面ドロップ・喪失をすべて防止）。
   - 時間切れ（`settleTimeout`）: まず未選択（ロスト）分を全スロット（カーソル＋クラフト欄含む）から即座に削除して保持上限 `floor(total * ratio)` を確定させてから、保持分カーソル/クラフト溢れを `0..35` 収納 → 原子郵便の順に処理する。郵便失敗時はカーソル/クラフト欄をクリアして `closeInventory()` の地面ドロップをゼロにした上で、承認済み保持分（タグ除去済み）のみを同一冪等キーごと `PendingRecovery.pendingMailboxRetries` へ安全保持し、通常ワールド帰還後・次回ログイン時に `addItem` または同一冪等キー郵便で無損失回収する（規定超過持出しゼロ、喪失ゼロ、未正規化品持出しゼロ）。

---

### 4.8 Round 3 パトロール補強契約（R3-P0-01〜02: 永続回復ストア＆結果不明時の二重付与ゼロ）

1. **クラッシュ安全な永続回復ストア（`RaidRecoveryStore` — R3-P0-01）**:
   - `PendingRecovery`（帰還先、`settledRunId`、`overworldOverflow`、`pendingMailboxRetries`）を `plugins/FuguRaid/pending-recoveries.yml` へ原子保存（`.tmp` 書き出し → `Files.move(..., REPLACE_EXISTING)`）し、`onEnable()` で自動ロードする（他プラグインの DB・`playerdata`・`bags.yml` には一切触れない）。
   - **Write-Ahead 順序**: カーソル/クラフト欄から自前溢れ品または承認済み時間切れ保持品を抜き出して `null` クリアする **前** に、必ず `RaidRecoveryStore` へ同期永続化する。`shutdown()` でも全 `pendingRecoveries` を永続化してから終了するため、「quit → サーバー再起動 → 再ログイン」や強制停止を挟んでも自前品・承認済み保持品を 1 個も喪失しない。
2. **郵便結果の 4 値分類と照合優先リカバリ（`DeliveryOutcome` / `RaidRecoveryReconciler` — R3-P0-02）**:
   - `RaidMailboxFallback` は戻り値を `DeliveryOutcome`（`DELIVERED` / `CORE_UNAVAILABLE` / `EXPLICIT_REJECTED` / `OUTCOME_UNKNOWN`）の 4 値へ分離する。`executeReward` 呼び出し後の例外のみ `OUTCOME_UNKNOWN`（commit 済み可能性あり）とし、Core 未導入/非 ACTIVE/シリアライズ失敗は `CORE_UNAVAILABLE`、Core の明示的非 OK 応答は `EXPLICIT_REJECTED` と区別する。
   - 永続化される各 `PendingRecoveryItem` は `(idempotencyKey, itemB64, outcomeUnknown, isOverworld)` をそのまま保持する。
   - 回復時（`RaidRecoveryReconciler`）は **必ず `addItem()` より先に** 同一 `idempotencyKey`・同一 payload で郵便再照合（`deliverByKey`）を実行する:
     - `DELIVERED`（初回成功または既 commit 済み冪等応答）: **インベントリへ戻さず** 回復キューから除去（二重付与ゼロ）。
     - `OUTCOME_UNKNOWN` または `outcomeUnknown == true` のまま `CORE_UNAVAILABLE`: **`addItem()` を絶対に実行せず**、同一 key・同一 payload・`outcomeUnknown = true` のまま永続保持する。
     - `outcomeUnknown == true` でアクティブな Core が `EXPLICIT_REJECTED` を返した場合のみ `outcomeUnknown = false` へ遷移。
     - `outcomeUnknown == false` かつ `CORE_UNAVAILABLE` / `EXPLICIT_REJECTED` のときのみ、通常ワールド側で `addItem()` を試みる。部分収納で残余が生じた場合、残余は **新しいキー（`:rem<n>`）** を採番して別 payload による同一キー衝突を完全に防止する（自前品かつオンライン通常ワールドかつ `CORE_UNAVAILABLE` のみ安全に足元返却可）。

---

### 4.9 Round 4 パトロール補強契約（R4-P0-01〜02 / R4-P1-01: Crash-Atomic 回復＆Fail-Closed 永続化）

1. **Fail-Closed 永続化と破損原本隔離（`RaidRecoveryStore` — R4-P0-01）**:
   - `RaidRecoveryStore.save(...)` は I/O 例外（write / move / delete）を絶対に握り潰さず `boolean`（またはチェック例外）で成否を返す。`mergeAndPersistPendingRecovery` が `false`（保存失敗）を返した場合、呼出側は未永続アイテムの元スロット（カーソル/クラフト欄）を **一切 `null` クリアしない**（抽出は即ロールバック、死亡/退出/時間切れ/shutdown でも未永続自前品・承認済み保持品を消さない）。
   - `load()` で読取・YAML 構文・スキーマ破損を検知した場合は、空データとして受理せず **原本を `pending-recoveries.yml.corrupt-<epochMs>` へ隔離保存** し、隔離すら失敗した場合は `readOnlyDegraded = true` として以後の `save()` / `delete` による原本上書き・削除を拒否する。
2. **Player PDC 台帳＋`player.saveData()` による Crash-Atomic ちょうど 1 回回復（`RaidRecoveryReconciler` — R4-P0-02）**:
   - 非原子な地面ドロップ（`dropItemNaturally`）を完全廃止する（空き枠が無ければ安全に `pending-recoveries.yml` へ保留し、空き枠ができた次回ログイン等で再回復）。
   - `player.getInventory()` と同一 `playerdata/<uuid>.dat` へ原子保存される `player.getPersistentDataContainer()`（キー `fugu_raid:claimed_recovery_keys`、直近の `idempotencyKey -> claimedAmount` 台帳）を使い、Core 不在時の `addItem()` を以下の 4 ステップで Crash-Atomic 化する:
     1. 先にプレイヤー PDC 台帳で `item.idempotencyKey()` を照会。既に `claimedAmount > 0` が記録済みなら、クラッシュ前に `playerdata` へ原子保存済みと確定できるため **`addItem()` を絶対に再実行せず**、残余（`count - claimedAmount`、0 なら完了、>0 なら新キー `:rem<n>`）のみへ進む。
     2. 未記録なら `addItem()` で実収納量 `addedAmount` を格納し、即座にプレイヤー PDC 台帳へ `(idempotencyKey -> addedAmount)` を記録する。
     3. `player.saveData()` でインベントリと PDC 台帳を同一 `playerdata/<uuid>.dat` へ同期フラッシュする。
     4. フラッシュ成功後、初めて `pending-recoveries.yml` から完了アイテムを削除（または部分収納残余を新キー `:rem<n>` で置換）して `recoveryStore.save(...)` する。
   - これにより「`addItem` 前」「`saveData` 前」「`saveData` 後・YAML 保存前」「最終 YAML 保存失敗」の **全 4 クラッシュ点**（全量収納・部分収納の両方）で `inventory + mailbox + pendingYAML == totalBefore`（喪失 0・複製 0）を数学的に保証する。
3. **Deserialize 失敗の安全保留（R4-P1-01）**:
   - `InventoryPutResult` に `PutStatus`（`ADDED_ALL`, `PARTIAL`, `NO_SPACE`, `CORRUPT_PAYLOAD`）を導入し、`deserializeCleanItem` が失敗したアイテムを絶対に `ADDED_ALL` 扱いしない。`CORRUPT_PAYLOAD` 時は `SEVERE` ログを出力して元エントリをそのまま `pending-recoveries.yml` に保持（隔離）し、無断削除しない。

---

## 7. 受け入れ条件（v5）

1. Kimi パトロール Round 2 再監査で **P0 = 0 / P1 = 0**（§2〜§4 全契約と P2/P3 非劣化チェックリスト全 10 項目、P3 `P2-R2-01` 解消を確認）。
2. `:fugu-raid:test` 全 PASS（P1〜P3 既存 128 件の回帰＋P4 単体テスト: 2/3/4F 2 抽出点配置と `floorY+2/+3` 通行安全、`determineRoomSize` 全範囲クランプ、`RaidLootSettlement` 個数保存/境界値、`RaidExtractionTracker` 単調時計 5 秒と即時キャンセル、`RaidCommandGuard` Allowlist/名前空間正規化、`RaidRunSession` 一回きり状態機械と再入 no-op、郵便失敗時安全保留、`PaperRaidBlockApplier` `Chest.update() == false` 例外）。
3. 検証サーバー `26.2` へ `FuguRaid.jar` を反映し、`raidmap-p4-loop` が **2 回連続 PASS**（自前装備＋FuguBag 持ち込み → `/bag`・`/fugubags:bag`・`/auction sell` 遮断 → 2F 予備抽出 5 秒成功＋タグ剥離＋抽出後バッグ/オークション利用可能確認 → レイド内死亡で戦利品全ロスト＆自前装備・バッグ 100% 保護＆DeathKeep エスクロー 0 確認 → `/raid end` 時間切れで `floor(total*0.5)` 個数ランダム持帰り＆タグ剥離＆自前装備保護確認）。
4. スクリーンショット（戦利品チェスト・2F 予備抽出・死亡前・3F 本抽出）が `docs/audits/b130-p4-shots/` に保存され、`docs/audits/B-130-P4-VERIFICATION.md` に対応づけられている。
5. 本番・playit・秘密ファイル・プレイヤー DB・`bags.yml` 直接編集なし、UAC 操作ゼロ。
