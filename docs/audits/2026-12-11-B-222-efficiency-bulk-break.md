# B-222 専任詳細監査レポート — エンチャント効率強化（Efficiency）一括破壊がバグり散らかしている全原因と改修設計

- **監査日**: 2026-12-11
- **対象バッチ / ブランチ**: [B-222-FULL-MODULE-AUDIT.md](../batches/B-222-FULL-MODULE-AUDIT.md) / `feat/b222-full-module-audit`（基準 `main` = `63736a63`）
- **関連マスター台帳 / グループ監査書**:
  - マスター欠陥台帳: [2026-12-11-B-222-MASTER-DEFECT-LEDGER.md](2026-12-11-B-222-MASTER-DEFECT-LEDGER.md)
  - Group 6 監査書（`#20 fugu-enchant-bridge` `[G6-M20-01]`）: [2026-12-11-B-222-group6.md](2026-12-11-B-222-group6.md)
  - Group 5 監査書（`#22 fugu-rpg` `[G5-M22-06]`）: [2026-12-11-B-222-group5.md](2026-12-11-B-222-group5.md)
- **直接精査ソースファイル**:
  - `fugu-enchant-bridge`: `ToolEnchantListener.java`（全 561 行）, `EfficiencyMining.java`（全 104 行）, `MiningReentryGuard.java`（全 36 行）, `AquaMining.java`（全 162 行）, `MovementEnchantListener.java`（全 537 行）, `EnchantHands.java`（全 162 行）, `ConsumedEnchantStore.java`（全 197 行）, `SilkMining.java`（全 180 行）, `FortuneRules.java`（全 72 行）, `DurabilityEnchantListener.java`（全 65 行）, `PlacedBlockTracker.java`, `PlacedEnchantSnapshotListener.java`, `EnchantBridgeConfig.java`（全 806 行）, `FuguEnchantBridgePlugin.java`（全 266 行）, `src/main/resources/config.yml`（全 180 行）, `src/test/java/dev/fugu/enchant/*`（全 24 ファイル）
  - `fugu-rpg`: `JobSkillVeinListener.java`（全 143 行）, `CatchUpListener.java`
  - 各保護・連動リスナー: `ShopListener.java`（`fugu-sign-shop`）, `SlotMachineListener.java`（`fugu-gacha`）, `MarketBoardManager.java`（`fugu-market`）, `FishDisplayManager.java`（`fugu-fishing`）, `LoungeProtectionListener.java`（`fugu-lounge`）, `BackpackProtectionListener.java`（`fugu-jukebox`）, `AlchemyCauldronListener.java`（`fugu-potions`）, `RaidBuildGuardListener.java` / `RaidProtectionListener.java` / `RaidGimmickService.java`（`fugu-raid`）, `HuntGuardListener.java`（`fugu-rpg`）, `DailyChallengeListener.java`（`fugu-core-plugin`）
- **検出欠陥総数**: **`P0`: 6 件 ／ `P1`: 8 件 ／ `P2`: 5 件（合計 19 件）**

---

## 1. 全体構造俯瞰：なぜ一括破壊が「バグり散らかしている」のか

現行の効率強化（Efficiency）および水中採掘（Aqua Affinity）の一括破壊は、単一のバグではなく **① イベント優先度のねじれ（`HIGH` vs `HIGHEST` vs `MONITOR`）、② プラグイン間再入ガードの分断、③ 掘削平面・走査順序・段階スケーリング算術の破綻、④ 破壊対象フィルタ（`canAoeBreak`）の欠落** という 4 層の構造欠陥が **1 回の左クリック（同一 1 tick）内で直列・乗算的に連鎖** している。

### 1.1 単一ブロック破壊時の実コード発火タイムライン

1. **左クリック開始時（`PlayerInteractEvent`）**:
   - 実際に叩いたブロック面（`event.getBlockFace()`）を記録していない（→ `[EFF-P1-01]` 視線軸推定による足元ぶち抜き転落）。
   - ネザー天井（`Y >= 123`）の岩盤は `ToolEnchantListener.onBedrockClick(HIGH)`（`ToolEnchantListener.java:168-199`）が捕捉し `forceBreak`（`L280-307`）を呼ぶが、`CREATIVE` 時は保護キャンセルを無視して `Material.AIR` へ強制置換する（→ `[EFF-P0-06]`）。
2. **主破壊イベント `HIGH` 段（保護確定前）**:
   - `ToolEnchantListener.onBreakSilk(HIGH)`（`ToolEnchantListener.java:309-345`）が、後続の `HIGH` / `HIGHEST` 保護リスナーのキャンセル判定前に `world.dropItemNaturally(..., new ItemStack(type, 1))` を即実行する（→ `[EFF-P0-02]` 保護領域での無限シルクタッチ増殖）。
   - 同時に `fugu-rpg` の `JobSkillVeinListener.onBreak(HIGH)`（`JobSkillVeinListener.java:40-75`）が独自の `private final Set<UUID> breaking`（`L33`）のみを立てて最大 95 回 `player.breakBlock(extra)`（`L70`）を呼び出す。`MiningReentryGuard` が非共有のため、95 個すべての子イベントで後述の `onEfficiencyAoe`（最大 +48 個）が全開発火し、最大 **4,704 ブロック** の連鎖破壊が起きる（→ `[EFF-P0-01]`）。
3. **主破壊イベント `HIGHEST` 段（領域・施設保護）**:
   - `fugu-raid` や WorldGuard 等がここで `setCancelled(true)` しても、`HIGH` 段で既にドロップしたシルクタッチアイテムは回収されない（→ `[EFF-P0-02]`）。
   - 看板店 `ShopListener(HIGH)`（`ShopListener.java:359-386`）やスロット台 `SlotMachineListener(HIGH)`（`SlotMachineListener.java:145-155`）は「店主本人」または「Admin 権限保持者」からの `BlockBreakEvent` を正規撤去とみなすため、AoE の合成 `player.breakBlock(next)` が当たった瞬間に店舗データを自動削除・筐体を破壊する（→ `[EFF-P0-04]`）。
4. **主破壊イベント `MONITOR` 段（本来は観測専用の優先度での盤面大量改変）**:
   - `ToolEnchantListener.onEfficiencyAoe(MONITOR)`（`ToolEnchantListener.java:205-260`）が走る。`range-scale: 0.25` の丸め潰れで Lv128〜383 は面 AoE が `0` になり、奥行きだけは `aqua-tunnel-level-step: 50` 流用で Lv150 から勝手に裏側を抜く（→ `[EFF-P1-03]`）。
   - 走査ループ（`L240-256`）が端 `a = -half` からの単純辞書順ネストループのため、`maxExtra = 48` 打ち切りでクリック位置の遥か左下隅だけが L 字にえぐれる（→ `[EFF-P1-02]`）。
   - `EfficiencyMining.canAoeBreak`（`EfficiencyMining.java:89-103`）に `TileState` / `Container` 除外がなく `hardness == 0.0f` を無条件許可するため、チェスト・樽・かまど・回路・松明・作物を一掃する（→ `[EFF-P0-03]`）。
   - 各候補の `player.breakBlock(next)` 戻り値 `boolean` を捨てて無条件 `broken++` し（→ `[EFF-P1-05]`）、保護ブロック接触で最大 48 行の警告スパムを出し（→ `[EFF-P2-03]`）、ツール耐久が途中で `0` になっても止まらず（→ `[EFF-P1-06]`）、49 ブロック分の幸運 128 ロールで最大数千個の `Item` エンティティを爆散させ（→ `[EFF-P0-05]`）、`finally` で `MiningReentryGuard.exit` した直後に同一主イベント上の `MovementEnchantListener.onAquaTunnel(MONITOR)`（`MovementEnchantListener.java:209-259`）が二重発火する（→ `[EFF-P1-08]`）。

### 1.2 全 19 件 欠陥一覧マトリクス

| ID | 重大度 | 分類 | 欠陥タイトル | 主な該当箇所 |
|---|---|---|---|---|
| `EFF-P0-01` | **`P0`** | 横断再入爆発 | `JobSkillVeinListener` 再入ガード非共有による最大 4,704 ブロック連鎖破壊 | `MiningReentryGuard.java:11-36`, `JobSkillVeinListener.java:27-33, 40-75`, `ToolEnchantListener.java:205-260` |
| `EFF-P0-02` | **`P0`** | 無限アイテム増殖 | `onBreakSilk(HIGH)` の先行ドロップによる保護キャンセル時の無限アイテム増殖（Dupe） | `ToolEnchantListener.java:309-345` |
| `EFF-P0-03` | **`P0`** | 拠点・資産全損 | `canAoeBreak` / `canAquaTunnelBreak` のコンテナ・チェスト・回路・松明・作物・ツール適性フィルタ欠落 | `EfficiencyMining.java:89-103`, `MovementEnchantListener.java:277-290` |
| `EFF-P0-04` | **`P0`** | 店舗・施設消失 | 店主/Admin 本人名義の合成 `breakBlock` による看板ショップ・スロット台・登録 Jukebox 巻き込み自動削除 | `ToolEnchantListener.java:268`, `ShopListener.java:359-386`, `SlotMachineListener.java:145-155` |
| `EFF-P0-05` | **`P0`** | エンティティ爆散 | 幸運 128 ロール × 49 ブロック（＋バニラ幸運二重乗算）の個別 `dropItemNaturally` 爆散による TPS/FPS 撃墜 | `ToolEnchantListener.java:239-256, 387-454`, `EnchantBridgeConfig.java:368-382`, `config.yml:44, 55` |
| `EFF-P0-06` | **`P0`** | 保護貫通・液体暴発 | `forceBreak` の `CREATIVE` 保護キャンセル無視＆`canAoeBreak` の `CREATIVE` 水・溶岩 48 マス巻き込み暴発 | `ToolEnchantListener.java:168-199, 280-307`, `EfficiencyMining.java:98-100`, `MovementEnchantListener.java:285-287` |
| `EFF-P1-01` | **`P1`** | 足元転落事故 | `digFace` / `digDirection` の目線ベクトル推定による「正面壁の下段掘り時の足元ぶち抜き落下」 | `EfficiencyMining.java:69-83`, `MovementEnchantListener.java:261-275`, `ToolEnchantListener.java:233, 272-278` |
| `EFF-P1-02` | **`P1`** | 掘削形状破綻 | `maxExtra=48` 単純辞書順ネストループ打ち切りによる「左下 L 字欠け穴」と空洞飛び越し壁裏破壊 | `ToolEnchantListener.java:239-256, 272-278`, `config.yml:55` |
| `EFF-P1-03` | **`P1`** | 段階曲線破綻 | `range-scale: 0.25` 丸め潰れ（Lv128〜383 面 AoE 完全不発）と `aqua-tunnel-level-step` 流用（Lv150 唐突奥抜け） | `EfficiencyMining.java:16-46`, `EnchantBridgeConfig.java:111-118, 455-473`, `config.yml:31, 53-59` |
| `EFF-P1-04` | **`P1`** | 瞬時破壊誤判定 | `AquaMining.wouldInstantBreak` のツール適性・硬さ比較・デバフ・26.2 銅ツール/クワ/ハサミ無視 | `AquaMining.java:33-161`, `ToolEnchantListener.java:225-229` |
| `EFF-P1-05` | **`P1`** | 破壊枠空消費 | `player.breakBlock(next)` の戻り値 `boolean` 無視によるキャンセル済み保護ブロックでの `broken++` 消費 | `ToolEnchantListener.java:251-253, 263-270`, `MovementEnchantListener.java:254` |
| `EFF-P1-06` | **`P1`** | 耐久・合算破綻 | ループ中のツール破損（耐久 0）未チェック・オフハンド/食事発動・`mainOffSum` 最大 6,144 膨張 | `EnchantHands.java:20-22, 45-67`, `ConsumedEnchantStore.java:65-73`, `ToolEnchantListener.java:188, 218, 239-270` |
| `EFF-P1-07` | **`P1`** | チャンク境界負荷 | Y 高度範囲外アクセス＆チャンク境界での未ロードチャンク同期強制ロード | `ToolEnchantListener.java:240-255, 272-278`, `MovementEnchantListener.java:249-255` |
| `EFF-P1-08` | **`P1`** | モード/競合バグ | `GameMode.ADVENTURE` 未除外＆同一主イベント上での `onEfficiencyAoe` / `onAquaTunnel` 二重発火競合 | `ToolEnchantListener.java:184, 205-216, 258`, `MovementEnchantListener.java:209-220, 257` |
| `EFF-P2-01` | **`P2`** | 操作 UX・同期 | スニーク（Shift）一時無効化トグル・個人 ON/OFF・クールダウン欠如（1 マス微調整不能＆ゴーストブロック多発） | `ToolEnchantListener.java:206-260`, `MovementEnchantListener.java:210-259` |
| `EFF-P2-02` | **`P2`** | 属性同期ズレ | `MINING_EFFICIENCY` の 1-tick 遅延更新＆10-tick ポーリングによるホットバー切替・ツール破損時の属性残留 | `ToolEnchantListener.java:71-76, 97-163` |
| `EFF-P2-03` | **`P2`** | チャット汚染 | 保護ブロック接触時の警告メッセージ最大 48 連打スパム | `ToolEnchantListener.java:268`, 各保護リスナー `BlockBreakEvent` ハンドラ |
| `EFF-P2-04` | **`P2`** | メインスレッド負荷 | 最大 49 回個別イベント発火による Jobs / DailyChallenge / Chunk PDC / 修繕 Lore 更新の直列高負荷 | `ToolEnchantListener.java:268, 472-546`, `PlacedBlockTracker.java:110-127`, `DailyChallengeListener.java:38-41` |
| `EFF-P2-05` | **`P2`** | テスト網羅性 | イベント統合テスト欠落と「Lv128→範囲 0 の丸め潰れバグ」を期待値として固定化している単体テスト | `AquaMiningTest.java:126-151`, `B150Lane1ACapsAndReentryTest.java:150-163` |

---

## 2. `P0`（致命的破壊・無限増殖・サーバー凍結ブロッカー：全 6 件）

### 2.1 `[EFF-P0-01]` `[P0]` `JobSkillVeinListener` 再入ガード非共有による最大 4,704 ブロック連鎖破壊

- **該当コード**:
  - `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/MiningReentryGuard.java:11-36`
  - `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/ToolEnchantListener.java:205-260`
  - `fugu-rpg/src/main/java/dev/fugu/rpg/jobskill/JobSkillVeinListener.java:27-33, 40-75`
- **実コード引用とメカニズム**:
  `fugu-enchant-bridge` 側の再入ガード `MiningReentryGuard`（`L11-12`）は `dev.fugu.enchant` パッケージプライベートの `final class` であり、`fugu-rpg` からは一切参照されていない。一方、`fugu-rpg` の職業アクティブスキル（木こり `WOODCUTTER` 上限 `TREE_CAP = 96`、鉱夫 `MINER` 上限 `ORE_CAP = 24`、掘削師 `DIGGER` 上限 `DIRT_CAP = 16`）を担う `JobSkillVeinListener`（`L27-33, 40-75`）は独自の `private final Set<UUID> breaking = new HashSet<>();` のみで再入を制御している。
  ```java
  // JobSkillVeinListener.java:27-33, 40-45, 64-74
  static final int TREE_CAP = 96;
  private final Set<UUID> breaking = new HashSet<>();

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onBreak(BlockBreakEvent event) {
      Player player = event.getPlayer();
      if (breaking.contains(player.getUniqueId())) { return; }
      ...
      breaking.add(player.getUniqueId());
      try {
          for (Block extra : extras) {
              if (extra.equals(origin) || extra.getType().isAir()) { continue; }
              player.breakBlock(extra); // 各呼び出しで MONITOR の onEfficiencyAoe が発火！
          }
      } finally {
          breaking.remove(player.getUniqueId());
      }
  }
  ```
  プレイヤーが `WOODCUTTER` 有効かつ効率強化ツールで巨木の原木を **1 マス** 掘ると、① 主イベント `E0` の `HIGH` 段で最大 95 本の原木に `player.breakBlock(extra)` が発火し、② 各子イベント `E1..E95` の `MONITOR` 段では `MiningReentryGuard.isActive(uuid)`（`ToolEnchantListener.java:211`）が `false` のため **95 本すべてで `maxExtra = 48` の範囲破壊が発火** し、③ `breaking.remove(uuid)` 直後に主イベント `E0` 自身の `MONITOR` 段で 96 回目の `onEfficiencyAoe`（+48 マス）が走り、その AoE が別樹木・鉱石に触れると `HIGH` 段で再び `JobSkillVeinListener` が再点火する（2 次連鎖）。
- **本番実害**:
  1 次連鎖だけでも `(1 + 95) × (1 + 48) = 96 × 49 = 最大 4,704 ブロック`（`MINER` でも `24 × 49 = 1,176 ブロック`）が **1 クリック・単一 tick 内に同期破壊** され、数秒間のメインスレッド凍結と森林・木造拠点の壊滅を引き起こす。

---

### 2.2 `[EFF-P0-02]` `[P0]` `onBreakSilk(HIGH)` による保護キャンセル時の無限アイテム増殖（Dupe）

- **該当コード**: `ToolEnchantListener.java:309-345`（後続保護: `RaidBuildGuardListener.java:33-39`, `RaidGimmickService.java:850-855`, `RaidProtectionListener.java:25-30`, WorldGuard 等 `HIGHEST`、および同 `HIGH` 後発登録の `ShopListener.java:359`, `MarketBoardManager.java:1198`, `FishDisplayManager.java:502`, `LoungeProtectionListener.java:136`, `AlchemyCauldronListener.java:87`）
- **実コード引用とメカニズム**:
  ```java
  // ToolEnchantListener.java:309-345
  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onBreakSilk(BlockBreakEvent event) {
      ...
      event.setDropItems(false);
      event.setExpToDrop(0);
      block.getWorld()
              .dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), new ItemStack(type, 1));
  }
  ```
  キャンセル成否が確定する前の **`EventPriority.HIGH`** で直接 `dropItemNaturally(..., new ItemStack(type, 1))` を実行しているため、後続の `HIGHEST`（または同 `HIGH` 後発順）の保護リスナーが `event.setCancelled(true)` を実行しても、**元のブロックは無傷で残ったまま地面に実アイテムだけが無限に湧き出し続ける（1 クリック最大 49 個の Dupe）**。

---

### 2.3 `[EFF-P0-03]` `[P0]` `canAoeBreak`（および `canAquaTunnelBreak`）のコンテナ/チェスト/回路/松明/作物/ツール適性フィルタ欠落

- **該当コード**: `EfficiencyMining.java:89-103`, `MovementEnchantListener.java:277-290`（対比: `SilkMining.java:125-157`）
- **実コード引用とメカニズム**:
  ```java
  // EfficiencyMining.java:89-103
  if (FortuneRules.isAir(type) || type == Material.BARRIER || type == Material.BEDROCK) { return false; }
  if (type.getHardness() < 0.0f) { return false; }
  if (player.getGameMode() == org.bukkit.GameMode.CREATIVE) { return true; }
  return !candidate.getDrops(player.getInventory().getItemInMainHand()).isEmpty()
          || type.getHardness() == 0.0f;
  ```
  ① `TileState` / `InventoryHolder` 除外が一切ないため、チェスト・樽・シュルカー・かまど・ホッパー・醸造台・看板・書見台・ジュークボックス・飾り壺は `!getDrops(tool).isEmpty() == true` となり一括粉砕される。② `type.getHardness() == 0.0f`（`L102`, `L289`）無条件許可により松明・レッドストーン回路・リピーター・未熟作物・苗木を一掃する。③ ツール適性・硬さ・`Bisected`・`Waterlogged` も見ないため、石や松明起点で木製建材や黒曜石（`50.0`）まで破壊し、帯水建材破壊で最大 48 個の水源が氾濫する。

---

### 2.4 `[EFF-P0-04]` `[P0]` 店主/Admin による看板ショップ・スロット台・登録ジュークボックス巻き込み自動削除

- **該当コード**: `ToolEnchantListener.java:263-270`, `ShopListener.java:359-400`, `SlotMachineListener.java:145-155`, `BackpackProtectionListener.java:184-240`
- **実コード引用とメカニズム**:
  `player.breakBlock(next)`（`ToolEnchantListener.java:268`）は本人名義の通常 `BlockBreakEvent` を発火するため、所有者・管理者の直接撤去を許可する保護ロジックをそのまま通過する。
  - **看板ショップ（`ShopListener.java:366-385`）**: 破壊者が `shop.ownerId()` 本人または `fugu.signshop.admin` 保持者の場合、キャンセルせず **`plugin.destroyShop(shop)`（`L378`）を即実行して店舗データ・3D Display を完全削除** しチェスト在庫をぶちまける。
  - **スロット台（`SlotMachineListener.java:150-152`）**: `if (event.getPlayer().hasPermission("fugu.casino.admin")) return;` により OP/管理者の AoE を無条件スルーし、15 体の Display を孤立させたまま筐体ブロックを破壊する（`[G4-M19-07]` 連動）。
  - **設置ジュークボックス（`BackpackProtectionListener.java:198-235`）**: 所有者本人または `fugujukebox.admin` の AoE で `consumeInstance` され撤去される。

---

### 2.5 `[EFF-P0-05]` `[P0]` 幸運 128 ロール × 49 ブロックのアイテムエンティティ爆散

- **該当コード**: `ToolEnchantListener.java:239-256, 387-469`, `EnchantBridgeConfig.java:102, 368-382`, `config.yml:43-44, 55`
- **実コード引用とメカニズム**:
  起点 1 ＋ AoE 追加 48 ＝ **最大 49 ブロック** すべてで個別にバニラドロップ＋`onDropFortune`（`L388-454`）が発火する。実エンチャント `FORTUNE`（最大 Lv255）によるバニラ増量ドロップを控除しないまま、さらに `fortune-rolls-cap: 128`（当選率最大 `0.95` → 期待値 `+121.6` 個/ブロック）を抽選し、`stackChunkSizes`（`L448-452`）で **49 個の個別座標へランダム初速付き `world.dropItemNaturally` を連射** する。複数ドロップ鉱石・グロウストーン・ネザーウォート等を 1 クリック掘るだけで **数百〜数千個の独立 `Item` エンティティ** が同時スポーンし、TPS とクライアント FPS を撃墜する。

---

### 2.6 `[EFF-P0-06]` `[P0]` `forceBreak` の CREATIVE キャンセル無視＆48 ブロック水・溶岩巻き込み暴発

- **該当コード**: `ToolEnchantListener.java:168-199, 280-307`, `EfficiencyMining.java:98-100`, `MovementEnchantListener.java:285-287`
- **実コード引用とメカニズム**:
  1. **`forceBreak` の `CREATIVE` 保護キャンセル無視**:
     ```java
     // ToolEnchantListener.java:289-297
     BlockBreakEvent breakEvent = new BlockBreakEvent(block, player);
     plugin.getServer().getPluginManager().callEvent(breakEvent);
     if (breakEvent.isCancelled() && player.getGameMode() != GameMode.CREATIVE) {
         return;
     }
     ```
     `L291` の `&& player.getGameMode() != GameMode.CREATIVE` により、`CREATIVE` プレイヤーがネザー天井（`Y >= 123`）で岩盤を左クリックすると、保護プラグインが `setCancelled(true)` しても無視して `block.setType(Material.AIR, false)`（`L296`）で強制消去する（`L188` は `mainOffSum` のためオフハンド/食事合算の素手クリックでも発動）。
  2. **`CREATIVE` 時の水・溶岩 48 ブロック巻き込み＆サバイバル液体決壊**:
     `canAoeBreak`（`EfficiencyMining.java:98-100`）と `canAquaTunnelBreak`（`MovementEnchantListener.java:285-287`）は `CREATIVE` 時に無条件 `return true;` を返す。`Material.WATER` / `LAVA` の `hardness` は `100.0f`（`>= 0`）のため、`CREATIVE` で水辺や溶岩近くを 1 マス壊すと液体ブロック 48 マスやスポナー・Vault 等に無差別 `breakBlock` が飛び流体更新嵐を起こす。またサバイバルでも隣接溶岩検査がないため、壁 1 枚裏のネザー溶岩海・海底水源を 48 マス一斉決壊させて採掘者を即死させる。

---


## 3. `P1`（掘削形状破綻・足元転落・設定死蔵・境界/競合バグ：全 8 件）

### 3.1 `[EFF-P1-01]` `[P1]` `digFace` の目線ベクトル推定による「壁掘り時の足元ぶち抜き落下」

- **該当コード**: `EfficiencyMining.java:69-83`, `MovementEnchantListener.java:261-275`, `ToolEnchantListener.java:233, 272-278`
- **実コード引用とメカニズム**:
  ```java
  // EfficiencyMining.java:69-83（MovementEnchantListener.java:261-275 の digDirection も同一重複コード）
  var eye = player.getEyeLocation().toVector();
  var center = origin.getLocation().add(0.5, 0.5, 0.5).toVector();
  var delta = center.subtract(eye);
  double ax = Math.abs(delta.getX()), ay = Math.abs(delta.getY()), az = Math.abs(delta.getZ());
  if (ax >= ay && ax >= az) { return delta.getX() >= 0 ? BlockFace.EAST : BlockFace.WEST; }
  if (ay >= ax && ay >= az) { return delta.getY() >= 0 ? BlockFace.UP : BlockFace.DOWN; }
  return delta.getZ() >= 0 ? BlockFace.SOUTH : BlockFace.NORTH;
  ```
  実際のクリック面（`BlockFace`）を記録せず、目の高さ（足元 `+1.62m`）からブロック中心（`+0.5m`）へのベクトル最大軸で掘削面を推定している。プレイヤーが **1 マス前方の壁の下段ブロック（足元と同じ高さ `Y`）** を正面から掘ると、水平距離 `ax = 1.0` に対し垂直距離 `ay = |0.5 - 1.62| = 1.12` で **`ay > ax` となり、正面の壁を掘っているのに `BlockFace.DOWN`（真下床掘り）と誤判定される**。すると `offsetOnFace(..., DOWN, a, b)`（`ToolEnchantListener.java:275`）が水平 XZ 平面（プレイヤーが立っている床＋`depth` 下層）を展開する。
- **本番実害**:
  横穴を掘り進めて壁の下半分を叩いた瞬間、**自分が立っている足元の床 48 マスが一瞬で吹き飛び、地下渓谷・溶岩湖・ネザーの奈落へ真っ逆さまに転落死する**。

---

### 3.2 `[EFF-P1-02]` `[P1]` `maxExtra=48` 単純ネストループ打ち切りによる「左下 L 字欠け穴」と壁裏貫通

- **該当コード**: `ToolEnchantListener.java:239-256, 272-278`, `config.yml:55`
- **実コード引用とメカニズム**:
  ```java
  // ToolEnchantListener.java:240-255
  for (int d = 0; d <= depth; d++) {
      Block planeOrigin = d == 0 ? origin : origin.getRelative(face, d);
      for (int a = -half; a <= half; a++) {
          for (int b = -half; b <= half; b++) {
              if (d == 0 && a == 0 && b == 0) { continue; }
              if (maxExtra > 0 && broken >= maxExtra) { break outer; }
  ```
  `soft = 2048` では `half = 7`（`15×15 = 225` マス/面）、`depth = 10` だが上限は `maxExtra = 48`。走査が起点 `(0, 0)` 中心の同心円順ではなく端 `a = -7` からの辞書順であるため、`d = 0` の `a = -7`（15 個）→ `a = -6`（15 個）→ `a = -5`（15 個）→ `a = -4` 先頭 3 個（`15×3 + 3 = 48` 個）で即 `break outer;` となる。空間連結性（BFS）も見ていない。
- **本番実害**:
  クリックした中心 `(0, 0)` だけ 1 マス穴が開き、**中心周囲（`a = -3..+7`）は全く掘れないのに 4〜7 マス離れた左下（南西）隅だけが `15×3 + 3` の不気味な L 字帯状に削られ、`d >= 1` の奥行きには永久に到達しない**。途中に空洞や岩盤壁があっても飛び越えて別部屋の床下を破壊する。

---

### 3.3 `[EFF-P1-03]` `[P1]` `range-scale: 0.25` 丸め潰れ（Lv128〜383 面不発）と `aqua-tunnel-level-step` 流用（Lv150 唐突奥抜け）

- **該当コード**: `EfficiencyMining.java:16-46`, `EnchantBridgeConfig.java:111-118, 455-473`, `config.yml:31, 53-59`
- **実コード引用と数理検証**:
  `scaledAoeHalfExtent`（`EfficiencyMining.java:28-38`）は `scaledSide = Math.round((1 + 2 * base) * 0.25)` から `(scaledSide - 1) / 2` を計算する。既定 `start-level: 128`, `level-step: 64`, `range-scale: 0.25` では:
  - `Lv128..191`（`base=1, side=3`）: `round(0.75) = 1` → **`half = 0`（不発）**
  - `Lv192..255`（`base=2, side=5`）: `round(1.25) = 1` → **`half = 0`（不発）**
  - `Lv256..319`（`base=3, side=7`）: `round(1.75) = 2` → `(2 - 1) / 2 = 0` → **`half = 0`（不発）**
  - `Lv320..383`（`base=4, side=9`）: `round(2.25) = 2` → `(2 - 1) / 2 = 0` → **`half = 0`（不発）**
  - `Lv384`（`base=5, side=11`）: `round(2.75) = 3` → ここで初めて **`half = 1`（3×3）** が発動する。
  一方、`efficiencyAoeTunnelDepth`（`EnchantBridgeConfig.java:467-473`）は `efficiencyAoeStartLevel (128)` を無視して水中採掘用の `aquaTunnelLevelStep (50)` を流用し `floor((1 + soft / 50) * 0.25)` を返すため、**`Lv150`（`raw = 4, floor(1.0) = 1`）になった瞬間に面 AoE は 1×1 のまま裏側 1 マスだけが唐突に貫通破壊される**。
- **本番実害**:
  `start-level: 128` 設定が Lv384 まで 256 レベル分にわたり完全死蔵され、Lv150〜383 帯では誰も意図しない「横 1×1 のまま裏壁だけ貫通」が先行発生する。

---

### 3.4 `[EFF-P1-04]` `[P1]` `wouldInstantBreak` のツール適性無視・硬さ非比較・26.2 ツール欠落

- **該当コード**: `AquaMining.java:33-161`, `ToolEnchantListener.java:225-229`, `MovementEnchantListener.java:231-234`
- **実コード引用とメカニズム**:
  1. **`isLikelyPreferredTool` 末尾 `return true;`（`AquaMining.java:160`）**: `_PICKAXE` / `_AXE` / `_SHOVEL` 以外の全アイテム（**素手・剣・食料・松明・ブロック**）で `true` を返し、かつ非適正でも無条件に `+250.0f` ボーナスを加算して `speed >= hardness * 30.0f`（`L50-53`）で判定するため、オフハンドや食事に効率強化があると素手で石（閾値 `45.0 <= 251.0`）を殴っても `instant = true` と誤判定する。
  2. **起点のみ判定＆非瞬時でも面 AoE 発火**: `ToolEnchantListener.java:226-229` は起点 `origin` にしか `wouldInstantBreak` を呼ばず、`half > 0` なら `instant == false` でも面 AoE を走らせるため、松明やネザーラック起点で隣接黒曜石 48 個を瞬時破壊でき、黒曜石 1 個破壊時にも残り 48 個が一瞬で割れる。
  3. **26.2 銅ツール・クワ・ハサミ欠落**: `switch`（`L65-99`）に `COPPER_*` がなく `2.0f`（木扱い）に落ち、`*_HOE`・`SHEARS` は `1.0f`（素手扱い）となる。また `contains("STONE")` / `contains("GOLD")` 等の部分一致誤爆と Mining Fatigue / 水中 / 空中ペナルティ無視が存在する。
- **本番実害**:
  非ツール保持時のトンネル暴発、軟ブロック経由の黒曜石瞬間破壊エクスプロイト、銅ツール・クワ・ハサミの速度破綻を引き起こす。

---

### 3.5 `[EFF-P1-05]` `[P1]` `player.breakBlock(next)` 戻り値無視による保護ブロック `broken++` 消費

- **該当コード**: `ToolEnchantListener.java:251-253, 263-270`, `MovementEnchantListener.java:254`
- **実コード引用とメカニズム**:
  `breakEfficiencyExtra`（`L268-269`）が `player.breakBlock(next); return true;` と戻り値 `boolean` を破棄しているため、保護リスナーにキャンセルされて実際には壊れていないブロックでも `broken++` が進み、`maxExtra = 48` の破壊枠を空消費する。

---

### 3.6 `[EFF-P1-06]` `[P1]` ループ中のツール破損（耐久 0）未チェック・オフハンド発動・`mainOffSum` 6,144 膨張

- **該当コード**: `EnchantHands.java:20-22, 45-67`, `ConsumedEnchantStore.java:65-73`, `ToolEnchantListener.java:188, 217-220, 239-270`, `MovementEnchantListener.java:224-255`
- **実コード引用とメカニズム**:
  1. **耐久 0 突破**: ループ中にメインハンドの破損消滅を確認しないため、残耐久 `1` のツルハシが 1 個目で壊れた後も残り 47 マスを素手判定のまま破壊し続ける。
  2. **オフハンド・食事発動**: `EnchantHands.mainOffProduct`（`L20-22` → `mainOffSum` `L45-58`）がオフハンドと `ConsumedEnchantStore`（食事エンチャント）を合算するため、メインハンドが素手・松明・パン・剣でも範囲破壊が暴発する。
  3. **`soft = 6,144` 膨張**: `sumWithConsumed`（`L64-67`）が合算後に `softCap (2048)` で再クランプしないため、メイン 2048 ＋ オフ 2048 ＋ 食事 2048 で **`soft = 6,144`** に達し、`half = 23`（47×47 面）、`depth = 30`、および片手 Lv1024×2 での岩盤破壊閾値（2048）突破を引き起こす。

---

### 3.7 `[EFF-P1-07]` `[P1]` Y 高度範囲外＆未ロードチャンク同期ロード

- **該当コード**: `ToolEnchantListener.java:240-255, 272-278`, `MovementEnchantListener.java:249-255`（対比: `MovementEnchantListener.java:440`）
- **実コード引用とメカニズム**:
  `applyFrostWalker`（`L440`）にある `world.isChunkLoaded` チェックが `onEfficiencyAoe` と `onAquaTunnel` には欠落しており、Y 高度境界（`minHeight..maxHeight-1`）チェックもない。チャンク境界での一括破壊・48 マス水中トンネルが隣接未ロードチャンクをメインスレッドで同期ロードさせ、TPS スパイクを起こす。

---

### 3.8 `[EFF-P1-08]` `[P1]` `ADVENTURE` 未除外＆`onEfficiencyAoe` / `onAquaTunnel` 競合

- **該当コード**: `ToolEnchantListener.java:184, 205-216, 258`, `MovementEnchantListener.java:209-220, 257`
- **実コード引用とメカニズム**:
  1. `GameMode.SPECTATOR` しか除外しておらず、`GameMode.ADVENTURE` で `CanDestroy` 制限を無視した周囲 48 マス破壊およびネザー天井岩盤クリック破壊が可能になっている。
  2. `onEfficiencyAoe` と `onAquaTunnel` が共に `EventPriority.MONITOR` で登録されており、先に走る `onEfficiencyAoe` が `finally`（`L258`）で `MiningReentryGuard.exit` してロックを手放すため、直後の同一主イベント上で `onAquaTunnel` も再突入ガードを通過して二重発火（最大 `1 + 48 + 48 = 97` ブロック破壊、または `onEfficiencyAoe` が正面裏 1 マス目を `AIR` 化したせいで `onAquaTunnel` 側が `i = 1` で即 `break` 不発終了）する。

---

## 4. `P2`（操作 UX・属性同期ズレ・スパム・イベント負荷・テスト欠落：全 5 件）

### 4.1 `[EFF-P2-01]` `[P2]` スニーク無効化トグル・クールダウン欠如（ゴーストブロック多発）

- **該当コード**: `ToolEnchantListener.java:206-260`, `MovementEnchantListener.java:210-259`, `FuguEnchantCommand.java`
- **現象と実害**:
  `player.isSneaking()` による一時単発掘り切り替えも、プレイヤー別 ON/OFF トグルも、発火クールダウンも存在しない。高レベルツルハシ保持者は拠点で 1 マスだけ削る微調整が一切できず、また `MINING_EFFICIENCY = +250.0` で走りながら毎 tick 49 マス破壊を連発すると毎秒最大 980 ブロック更新が走りクライアント予測との食い違い（ゴーストブロック）が多発する。

### 4.2 `[EFF-P2-02]` `[P2]` `MINING_EFFICIENCY` 1-tick 遅延・10-tick ポーリングのホットバー切替ズレ

- **該当コード**: `ToolEnchantListener.java:71-76, 97-163`
- **現象と実害**:
  `onHeld`（`L109-111`）・`onSwap`（`L114-116`）が `runTask` で 1 tick 遅延更新しており、さらに `InventoryClickEvent`・`PlayerDropItemEvent`・`PlayerItemBreakEvent` を購読せず 10-tick（0.5 秒）周期の `tickEfficiency`（`L75`）任せになっている。そのためホットバー切替直後の初撃に旧属性が適用され、ツール破損・ドロップ後の最大 0.5 秒間は素手に `+250.0` の採掘速度が残留する。

### 4.3 `[EFF-P2-03]` `[P2]` 保護ブロック接触時の警告メッセージ最大 48 連打スパム

- **該当コード**: `ToolEnchantListener.java:268`, `ShopListener.java:369`, `SlotMachineListener.java:154`, `MarketBoardManager.java:1204`, `FishDisplayManager.java:506`, `LoungeProtectionListener.java:140`, `BackpackProtectionListener.java:203`, `AlchemyCauldronListener.java:96`
- **現象と実害**:
  保護座標を事前除外せず最大 48 回 `player.breakBlock(next)` をぶつけるため、保護された店舗・株価ボード・水槽・ラウンジ床の隣を 1 マス掘っただけで同一フレーム内に最大 **48 行の赤文字警告メッセージ** がチャットを埋め尽くす。

### 4.4 `[EFF-P2-04]` `[P2]` 49 回個別イベント発火による Jobs / DailyChallenge / PDC 更新負荷

- **該当コード**: `ToolEnchantListener.java:268, 472-546`, `EnchantBridgeConfig.java:428`, `PlacedBlockTracker.java:110-127`, `DailyChallengeListener.java:38-41`, `CatchUpListener.java:122-125`
- **現象と実害**:
  1 クリック最大 49 回（`JobSkillVeinListener` 連鎖時は最大 4,704 回）の個別イベント発火ごとに、外部 Jobs / CMILib の Chunk PDC 更新、`PlacedBlockTracker.onBreak` の Chunk PDC `long[]` デコード＆再書込、`DailyChallengeListener`（`"break_blocks", 1` × 49 回）、経験値オーブ毎の `ToolEnchantListener.onExp` → `loreService.refresh(stack)` が直列実行され、複数人同時掘削時の MSPT スパイク要因となる。

### 4.5 `[EFF-P2-05]` `[P2]` 単体テストの欠落箇所とバグ期待値の固定化

- **該当コード**: `fugu-enchant-bridge/src/test/java/dev/fugu/enchant/AquaMiningTest.java:126-151`, `B150Lane1ACapsAndReentryTest.java:150-163`
- **現象と実害**:
  `AquaMiningTest.java:128, 148` が `assertEquals(0, cfg.efficiencyAoeHalfExtent(128))` と `[EFF-P1-03]` の丸め潰れバグを正解として固定化しており、さらに `ToolEnchantListener` / `MovementEnchantListener` / `JobSkillVeinListener` を跨ぐイベント優先度・保護キャンセル時 Silk 非増殖・コンテナ/店舗非巻き込み・クリック面記録・同心円走査・耐久 0 停止のテストが 0 件となっている。

---

## 5. 一括破壊の統合リライト設計青写真（Unified Bulk Mining Blueprint）

上記全 19 件（`P0×6 / P1×8 / P2×5`）を一挙に根絶するため、修正バッチ `B-224`（および `fugu-core-api` 共通 SPI `B-223`）において以下の **5 本柱の統合リライト設計** を実装する。

### 5.1 共有再入ガード＆イベント優先度適正化（`EFF-P0-01`, `EFF-P0-02`, `EFF-P0-06`, `EFF-P1-08` 解消）

1. **`fugu-core-api` への共通 `BulkMiningGuard` 昇格**:
   - 全プラグインが共有する `fugu-core-api` に `BulkMiningGuard`（`tryEnter(UUID, long tick)` / `exit(UUID)` / `isInBulkBreak(UUID)` / `markPrimaryHandled(UUID, long tick, BlockPos)`）を配置し、`ToolEnchantListener`・`MovementEnchantListener`・`fugu-rpg` `JobSkillVeinListener` のすべてが単一ガードを共有する。これにより 4,704 ブロック連鎖（`EFF-P0-01`）と同一主イベント上の `onEfficiencyAoe` / `onAquaTunnel` 二重発火（`EFF-P1-08`）を構造的に封鎖する。
2. **優先度適正化と Silk Touch Dupe 根絶**:
   - `MONITOR` での盤面改変を廃止し、統合一括破壊サービスを `EventPriority.HIGHEST, ignoreCancelled = true` へ移行する（水中では効率強化トンネルと水中採掘トンネルを `max(effDepth, aquaDepth)` に一本化）。
   - `onBreakSilk` の `dropItemNaturally` を `BlockBreakEvent(HIGH)` から破壊確定後の `BlockDropItemEvent(HIGH, ignoreCancelled = true)` へ移し、保護キャンセル時の無限増殖（`EFF-P0-02`）を 100% 不能にする。
   - `forceBreak`（`ToolEnchantListener.java:291`）から `&& player.getGameMode() != GameMode.CREATIVE` を撤廃し、キャンセル時は全ゲームモードで即時 `return` する。また `GameMode.ADVENTURE` / `SPECTATOR` を入口で一律除外する。

### 5.2 `PlayerInteractEvent` クリック面記録による平面決定（`EFF-P1-01` 解消）

- `PlayerInteractEvent(Action.LEFT_CLICK_BLOCK, priority = LOWEST, ignoreCancelled = false)` および `BlockDamageEvent` で `(BlockPos pos, BlockFace clickedFace, long tick)` をプレイヤー別に記録し（`PlayerQuitEvent` で解放）、`BlockBreakEvent` 時に座標一致すれば `digDir = clickedFace.getOppositeFace()` を採用する。これにより正面壁の下段ブロックを叩いた際に `BlockFace.DOWN` と誤認して足元の床をぶち抜く転落事故を完全に根絶する。

### 5.3 同心円対称走査＋面隣接 BFS 連結検証＋段階式の直感化（`EFF-P1-02`, `EFF-P1-03`, `EFF-P1-07` 解消）

- 辞書順ループを廃止し、各深さスライスを中心 `(0, 0)` からチェビシェフ距離 `ring = max(|u|, |v|)` → ユークリッド距離 `u² + v²` 昇順で事前ソートした同心円オフセットかつ **起点から 6 方向面隣接 BFS で連結したセルのみ** 走査する。`maxExtra = 48` 打ち切り時も常に中心対称な `7×7` 正方形（`48 + 1 = 49` マス）になり、空洞・壁越しの別部屋破壊が消滅する。
- `ny < minHeight || ny >= maxHeight` および `!world.isChunkLoaded(nx >> 4, nz >> 4)` を `Block` 取得前にスキップし、未ロードチャンクの同期ロードを遮断する。
- レベル式は `soft >= startLevel (128)` で即座に `half = 1`（`3×3`）が解禁される整数ステップ式に改め、トンネル奥行き設定（`efficiency-aoe-tunnel-start-level` / `level-step`）を `aqua-tunnel-level-step` から完全分離する。

### 5.4 ホワイトリスト／コンテナ・施設事前保護／メインハンド残耐久・スニーク制御（`EFF-P0-03`, `EFF-P0-04`, `EFF-P1-04`〜`06`, `EFF-P2-01`〜`03` 解消）

- **スニーク一時 OFF**: `player.isSneaking()` 中（または個人トグル OFF 時）は単発 1 マス掘りに切り替え、1-tick 内の過剰連続発火にも最小インターバルを設ける。
- **メインハンド単体基準＆残耐久停止**: AoE はメインハンドの採掘ツール単体（`softCap` クランプ厳守）でのみ発動させ、各反復でメインハンド同一性と残耐久（残り耐久 `<= 1` で停止）を検証する。`PlayerItemHeldEvent`（`getNewSlot()`）・`InventoryClickEvent`・`PlayerDropItemEvent`・`PlayerItemBreakEvent` で属性を即時同期する。
- **コンテナ・施設レジストリ事前除外**: `CREATIVE` 無条件許可を廃止し、`candidate.getState(false) instanceof TileState` / `InventoryHolder`、全 Fugu 設置施設座標（共通 `ProtectedBlockQuery` SPI：看板店・スロット台・株価ボード・水槽・ラウンジ家具・設置 Jukebox・禁断の錬金炉・鍛造ステージ）、`hardness <= 0.0f`（松明・回路・作物・苗木）、液体、`Waterlogged`、`Bisected` / `Bed`、露出 `LAVA` 隣接セルを **合成 `breakBlock` 呼び出し前に除外** する。これにより店主/Admin の店舗自動削除も 48 行警告スパムも一挙にゼロになる。
- **個別ツール適性と戻り値検証**: Paper 標準 `candidate.isPreferredTool(tool)`（銅ツール・クワ・ハサミ対応）が `true` かつ `candidateHardness <= originHardness` かつ実効速度で瞬時破壊可能なブロックのみに限定し、`if (player.breakBlock(next)) broken++;` で実破壊数のみ計上する。

### 5.5 ドロップ集約＆バッチ PDC 更新＋回帰テスト（`EFF-P0-05`, `EFF-P2-04`, `EFF-P2-05` 解消）

- **ドロップ集約**: `BulkMiningGuard` 中は `DropAccumulator` で最大 49 マス分のドロップ（バニラ幸運実エンチャント分との二重乗算を解消した正規数量）を `ItemStack` 種別ごとに合算し、ループ終了時に `maxStackSize`（64 個）単位へ圧縮して起点座標（または採掘者足元）へ一括スポーンする（生成 `Item` エンティティ数を 95% 以上削減）。
- **バッチ PDC 更新**: `PlacedBlockTracker` の Chunk PDC 更新をチャンク単位で 1 回の書き戻しに集約する。
- **必須回帰テスト**: `AquaMiningTest` の `Lv128 -> half=1` 是正に加え、① `JobSkillVeinListener` 非連鎖、② 保護キャンセル時 Silk ドロップ 0、③ コンテナ/店主看板店/Admin スロット台/回路/作物非破壊、④ 正面壁下段クリック時の `DOWN` 非誤爆、⑤ 同心円 `7×7` 対称打ち切り、⑥ 残耐久 1 停止、⑦ ドロップ集約エンティティ上限の JUnit テストを完備する。
