# B-150: 2048LV エンチャント基盤改修 Wave 1（P0 緊急止血・金床 >255 継承・2×2 修理修正）

- **作成日**: 2026-12-05
- **状態**: **CLOSED PASS**（2026-12-05 完了・単体 345/345 PASS・独立パトロール A/B PASS・`slot-2` 実機 2 連続 PASS）
- **シリーズ**: **B-150（Wave 1: P0 緊急止血＆金床修復）** → B-151（Wave 2: Lv2048 実効果修復・エンチャント本・新エンチャ `lunge`・村人転売封鎖）→ B-152（Wave 3: 共通 PDC 化・Lore/HUD/UI/横断整合）
- **対象ブランチ / worktree**: `feat/b150-enchant-2048-wave1`（並列稼働中の `ses-b149-raid-reborn` と担当モジュール完全非重複）
- **対象モジュール（7 モジュール）**: `fugu-enchant-bridge`, `fugu-mob-bridge`, `fugu-crafting`, `fugu-player-ux`, `fugu-minion-bridge`, `fugu-auction`, `fugu-sign-shop`
- **対象環境**: 検証スロット（`slot-2` / `slot-3` 優先・予約キュー経由）。**本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・秘密情報・プレイヤー DB は一切触らない**。
- **編成**: 指揮官＝Gemini 4 Neon ／ 爆速実装係＝Gemini 4 Hydrogen（5 レーン並列）／ 独立パトロール＝Gemini 4 Neon（実装者の自己検証禁止）

---

## 1. ゴール / 非ゴール

### ゴール
1. **サーバー停止・クラッシュ直結バグの完全遮断**
   - 両手合算を `main × off` 乗算から **`main + off` 合算** へ全面統一し、`softCap = Integer.MAX_VALUE`（無制限 4 種）での `int` オーバーフローも解消。
   - 移動・吹き飛ばし系の攻め上限導入：氷渡り `r<=24`（ロード済チャンク限定）、激流 `<=8.0 b/t`、KB/パンチ `<=15.0`、ウィンドバースト上 `<=8.0` / 前 `<=4.0`、ソウル速度 `<=+500%`。
   - ドロップ・チケット系の報酬多め上限＋束ね生成：幸運/ドロップ増加ロール上限 `128`（64 個束ねドロップ）、虹モブ追加チケット上限 `+15枚`（計 16 枚・`CREATIVE`/`SPECTATOR` 除外）、シルク宝箱確率上限 `0.5%`（主ブロックのみ・AoE 副次ブロック除外）。
   - 再入ガード 3 箇所（`CombatEnchantListener.splashSweep` / `ArmorEnchantListener.onThorns` / `TridentEnchantBridgeListener.onChanneling`）で無限再帰 `StackOverflowError` を根絶。
   - `Sweeping Edge`（最大 8m/360°）と `Piercing`（最大 16m）の `softCap` クランプ追加。
   - 水中トンネル（最大 48 ブロック上限）× 効率 AoE の二重連鎖を共通再入ガードで遮断。
   - 岩盤破壊はネザー天井（`Environment.NETHER && Y >= 123`）の単体左クリックのみ許可（OW 底・エンド・AoE 破壊禁止）。シルクタッチは適正ツール判定＋特殊ブロック（`BUDDING_AMETHYST`/`REINFORCED_DEEPSLATE`/`FARMLAND`/`DIRT_PATH`/`INFESTED_*`/二重ハーフ等）除外。
   - `CrazyMobSpawnListener` / `ServerDayAccess` の防具エンチャント上限＆255 クランプ＆`long` 演算オーバーフロー修正。
2. **増殖・消失・呪いバイパス・詐欺の完全遮断**
   - **金床（`PrepareAnvilEvent`）>255 継承＆コスト緩和**: `InventoryOpenEvent(HIGHEST)` で `AnvilView#setMaximumRepairCost(Integer.MAX_VALUE)` を事前設定し（`bypassesEnchantmentLevelRestriction(true)` はバニラ Lv6..255 漏れ防止のため不使用）、左右スロットの `fugu:enchant_true_*`（通常エンチャ＋格納本双方）をマージ継承・コスト `<=39` 緩和（純バニラ品は 40Lv 上限維持）。鍛冶台（ダイヤ→ネザライト強化）での `unbreaking_base_max` 追従も実装。
   - **既存サーバー v1 `config.yml` 自動マイグレーション**: `EnchantConfigMigration`（`config-version: 2`）により、既存 v1 ファイルに残る `0` 上限 5 種（`knockback-cap`, `frost-walker-radius-cap`, `soul-speed-scalar-cap`, `looting-rolls-cap`, `fortune-rolls-cap`）を B-150 既定値へ自動昇格し、不足キー 5 種も補完。
   - **2×2 クラフト修理のカオス合体維持＋3 大バグ修正**: 通常クラフト継承＆2×2 修理のエンチャ合体は維持しつつ、(1) `Unbreaking` 耐久爆増の修正（実残耐久の合算へ）、(2) 束縛残り死数＆無限消費回数の引き継ぎ、(3) `UnbreakingDurability` の `remaining <= base` 永久不壊バグ修正＆砥石解除時の `maxDamage` 復元。
   - **設置エンチャントブロックの無限増殖 3 系統遮断**: `PlacedEnchantSnapshotListener` のピストン追従（2 パス）、コンテナ破壊時のインベントリ事前クリア（27 枠二重ドロップ防止）、爆発時 `HIGHEST` 化＋`blockList` 除去、`pairedHalf` の階段/トラップドア除外、クリエイティブ破壊時のスナップショット削除。
   - **Infinity ブロック増殖＆スタック食料バグ修正**: ホットバースロット番号固定返還、スタック食料の個数維持。
   - **`fugu-crafting` 遅延シフトクラフト複製遮断**: `SlotSnap` でメタ/PDC 含む `isSimilar` 比較＋`new ItemStack(type)` メタ剥落フォールバック廃止。
   - **`BlockArmorEquipListener` 残スタック消失＆束縛バイパス修正**: 残スタック上書き消滅防止・左クリック 1 個化・束縛アイテム脱着禁止。
   - **束縛・消滅の呪い最終死解除バグ＆バイパス遮断**: `BindingCurseListener` 全インベントリ走査＋最終死時にドロップ実体から呪い剥離＋`NUMBER_KEY`/`SWAP_OFFHAND` 検査、`VanishingCurseListener` の `event.getDrops()`・コンテナ内包・格納本検査、`PetGearListener` の `ignoreCancelled=true`＋束縛拒否＋ペット死亡時消滅処理、`DeathKeepListener` の格納本・コンテナ内消滅検査。
   - **経済・取引の P0 修正**: `MinionStackRules` の新形式 `fugu:enchant_true_<name>` 走査＋型ガード＋実エンチャ存在検証、`fugu-auction` のホバープレビュー（真 >255・素材名・耐久・`[ガチャ景品]`）、`fugu-sign-shop` の実アイテム返還（`template.clone()` すり替え廃止）・`stat_lore_sig` 耐性在庫照合・プレビュー表示＆エンチャ/改名/`gacha_prize` 品の 2 クリック確認。

### 非ゴール（後続 Wave へ分離）
- `fugu-villager-bridge`（村人購入アービトラージ封鎖・`/fugu claim` `"count":1` 修正・Shop UI V2 SELL）→ 稼働中 `ses-b149-raid-reborn` とモジュール重複するため、統合完了後に **B-151（Wave 2）** で即時着手。
- `Quick Charge` / `Depth Strider` / `Swift Sneak` / `Respiration` / `Looting(剣)` / `Mending` / `Flame` / `Infinity(バケツ)` / `Fire Protection` / `ENCHANTED_BOOK` 全面対応 / 新エンチャ `lunge` / ガチャ個別 PDC＆釣り → **B-151（Wave 2）**。
- `enchant_true_*` 共通ライブラリ化、Lore 非破壊マージ、`CombatStats` / `EquipEnchantSummary` / Companion / `DeathKeepGui` / `TradeGui` / `PetGear` 整備、YAML 非同期保存 → **B-152（Wave 3）**。
- `fugu-combat` スキルダメージへの Bridge 上乗せ火力はユーザー決定どおり維持（無限再帰クラッシュのみ防止）。

---

## 2. ロックした判断（ユーザー承認済み 2026-12-05）

| 項目 | 確定仕様 |
|---|---|
| 進行順 | Wave 1 (`B-150`) → Wave 2 (`B-151`) → Wave 3 (`B-152`) |
| 両手合算 | 全系統 **`main + off` 合算**（各手 `softCap` 適用後加算・最大 4096 帯、安全上限系は各キャップで頭打ち） |
| 移動・KB 上限 | 氷渡り `r<=24`（ロード済限定）、激流 `<=8.0 b/t`、KB/パンチ `<=15.0`、WB 上 `<=8.0`/前 `<=4.0`、ソウル速度 `<=+500%` |
| ドロップ・チケット上限 | 幸運/ドロップ増加ロール上限 `128`（64 個束ね生成）、虹モブ追加上限 `+15枚`（計 16 枚）、シルク宝箱上限 `0.5%`（主ブロックのみ） |
| 岩盤・シルク | ネザー天井（`NETHER && Y>=123`）単体左クリックのみ岩盤破壊可（AoE 不可）、シルクは適正ツール＆特殊ブロック除外 |
| 金床＆2×2 修理 | 金床で左右 >255 完全継承＋コスト最大 39Lv 緩和。2×2 修理のカオス合体は維持しつつ耐久爆増・束縛/無限リセットを修正 |
| スキル連携 | スキルへの Bridge 上乗せ火力は維持（再入ガードで無限再帰クラッシュのみ遮断） |

---

## 3. 設計メモ＆並列レーン分担（ファイル完全非重複）

### レーン 1A（`fugu-enchant-bridge`：戦闘・移動・ツール・上限・再入ガード）
- **担当ファイル**: `config.yml`, `EnchantBridgeConfig.java`, `EnchantHands.java`, `EnchantStatLore.java`, `EnchantLoadoutCatalog.java`, `CombatEnchantListener.java`, `ArmorEnchantListener.java`, `RangedEnchantListener.java`, `TridentEnchantBridgeListener.java`, `PiercingReachListener.java`, `PiercingBridge.java`, `MovementEnchantListener.java`, `ToolEnchantListener.java`, `EfficiencyMining.java`, `SilkMining.java`, `LootingEnchantListener.java`, 新規 `MiningReentryGuard.java`、および対応テスト
- **設計要点**:
  - `EnchantHands.mainOffProduct` を `mainOffSum` 相当の安全合算（`long` 加算→`Integer.MAX_VALUE` クランプ）へ統一し、`gearPower` も乗算を廃し安全加算へ変更（`softCap = Integer.MAX_VALUE` の `int` オーバーフロー解消）。
  - `MiningReentryGuard`（package-private static `Set<UUID>`）を新設し、`ToolEnchantListener.onEfficiencyAoe` と `MovementEnchantListener.onAquaTunnel` で共有して二重連鎖を遮断。`onSilkChestProc` も `MiningReentryGuard.isActive(uuid)` 時は即 return（主ブロックのみ抽選）。
  - `CombatEnchantListener`（`sweeping`）・`ArmorEnchantListener`（`thornsActive`）・`TridentEnchantBridgeListener`（`channelingActive`）それぞれに `try/finally` 再入ガードを追加。
  - `EnchantBridgeConfig`: `frost-walker-radius-cap: 24`, `riptide-strength-cap: 8.0`, `knockback-cap: 15.0`, `wind-burst-up-cap: 8.0`, `wind-burst-forward-cap: 4.0`, `soul-speed-scalar-cap: 5.0`, `looting-rolls-cap: 128`, `fortune-rolls-cap: 128`, `silk-chest-proc-chance-cap: 0.005`, `aqua-tunnel-max-breaks: 48` を既定化。
  - `sweepingRadius` / `sweepingAngleDegrees` / `PiercingBridge.meters` は `Math.min(soft, cap)` クランプ必須。
  - `ToolEnchantListener.onDropFortune` は追加ドロップをテンプレートごとに個数集計し `maxStackSize`（64）単位で束ねて `dropItemNaturally`。
  - `ToolEnchantListener.onBedrockClick` は `world.getEnvironment() == Environment.NETHER && block.getY() >= 123` のみ許可。`EfficiencyMining.canAoeBreak` は `BEDROCK` を常に `false`。
  - `ToolEnchantListener.onBreakSilk` は `SilkMining.isAllowedSilkBridgeBlock(block, mainHand)` で特殊ブロック・二重ハーフ・非適正ツールを除外。

### レーン 1B（`fugu-enchant-bridge`：金床・2×2 修理・耐久・砥石・設置スナップショット・Infinity・ブロック防具・呪い）
- **担当ファイル**: `FuguEnchantBridgePlugin.java`, `EnchantTrueLevels.java`, `EnchantLoreService.java`, `GachaPrizeAnvilListener.java`（＋新規 `AnvilEnchantListener.java` / `AnvilEnchantMath.java`）, `CraftEnchantListener.java`, `CraftEnchantMath.java`, `GrindstoneEnchantListener.java`, `UnbreakingDurability.java`, `PlacedEnchantSnapshotListener.java`, `InfinityItemListener.java`, `BlockArmorEquipListener.java`, `BindingCurseListener.java`, `BindingDeaths.java`, `VanishingCurseListener.java`、および対応テスト
- **設計要点**:
  - `AnvilEnchantListener`（`PrepareAnvilEvent` `HIGHEST` ＋ `PrepareSmithingEvent` `HIGHEST`）を新設し `FuguEnchantBridgePlugin` で登録：
    - 左右スロットの通常エンチャント＋`EnchantmentStorageMeta#getStoredEnchants()`＋`fugu:enchant_true_*`（個別＆レガシー）を読み取り、結果アイテムのエンチャント（および本の格納エンチャント）へ真レベルを継承（`Math.max(vanillaResultLv, Math.max(firstLv, secondLv))`）。
    - `event.getView().bypassesEnchantmentLevelRestriction(true)`、`setMaximumRepairCost(Integer.MAX_VALUE)`、`setRepairCost(Math.min(39, Math.max(1, cost)))` で「高すぎます！」を解消。
    - `fugu:gacha_prize` 伝播（`GachaPrizeAnvilListener` と協調）、`UnbreakingDurability` 比例維持（鍛冶台ネザライト強化時は新素材の既定耐久へ `unbreaking_base_max` 更新）、`BindingDeaths` 残死数保持（`max`）、`InfinityUses` 消費済み回数保持（`max`）、`loreService.refresh(result)`。
  - `CraftEnchantListener`: `event.isRepair()` 時に実残耐久を合算（`rem1 + rem2 + floor(targetMax * 0.05)` ではなく、`rem1 + rem2 + floor(baseMax * 0.05)` を上限 `targetMax` でクランプ）し、束縛残死数・無限消費回数も引き継ぐ。
  - `UnbreakingDurability.damageAfterResize`: `oldMax > base && oldMax == target && remaining <= base` の誤全回復分岐を削除し単純割合維持に修正。
  - `GrindstoneEnchantListener` / `EnchantLoreService`: `unbreaking` 喪失時に `UnbreakingDurability.resetToBase(stack, plugin)` で `maxDamage` を `unbreaking_base_max` へ比例復元して PDC を削除、`infinity` 喪失時に `infinity_uses_used` も削除。
  - `PlacedEnchantSnapshotListener`: `BlockPistonExtendEvent` / `BlockPistonRetractEvent` の 2 パス移動、コンテナ復元時の `container.getInventory().clear()`（＋`Lectern`/`DecoratedPot` クリア）、`onExplode` を `HIGHEST` 化して対象ブロックを `blockList` から除去し `AIR` 化、`pairedHalf` で `Stairs`/`TrapDoor` 除外、クリエイティブ破壊時もスナップショット削除。
  - `InfinityItemListener`: `onPlace` で `heldSlot` を捕捉し同一スロットのみ返還、`onConsume` でスタック数 > 1 時に元個数を維持したまま 1 回消費。
  - `BlockArmorEquipListener`: 複数スタックと装備済み防具枠の入替で残スタックが消える場合は入替拒否（または空き枠へ戻す）、左クリックも 1 個装着、`BindingCurseListener.hasBinding(inSlot)` 時は脱着拒否。
  - `BindingCurseListener`: `onDeath` で全インベントリ（0..40）走査＋`left <= 0` 時に `event.getDrops()` 実体へ呪い剥離済みアイテムを書き戻し、`onClick` で `NUMBER_KEY` ホットバー元と `SWAP_OFFHAND` オフハンドを検査。
  - `VanishingCurseListener`: `PlayerInventory`＋`event.getDrops()`＋コンテナ内包（`ShulkerBox`/`BundleMeta`/`DataComponentTypes.CONTAINER`）＋`EnchantmentStorageMeta` を検査。

### レーン 1C（`fugu-mob-bridge`, `fugu-crafting`, `fugu-player-ux`）
- **担当ファイル**:
  - `fugu-mob-bridge`: `RainbowMobDrop.java`, `RainbowMobLoot.java`, `RainbowMobListener.java`, `CrazyMobSpawnListener.java`, `ServerDayAccess.java`, `config.yml`
  - `fugu-crafting`: `CraftListener.java`
  - `fugu-player-ux`: `PetGearListener.java`, `DeathKeepListener.java`
- **設計要点**:
  - `RainbowMobDrop`: `EnchantHands.mainOffSum` 使用＋追加チケット上限 `rainbow-max-extra-tickets: 15`（合計最大 16 枚）。`RainbowMobListener` で `CREATIVE`/`SPECTATOR` 除外。
  - `ServerDayAccess.scaleEnchant`: `long` 演算化。`CrazyMobSpawnListener` 防具エンチャントに上限・`MobDayCap`・255 クランプ適用。
  - `CraftListener`: `SlotSnap` に `ItemStack` クローン（`isSimilar`＋個数比較）を保持し、1 tick 内すり替えを完全検知して中断。メタ剥落する `new ItemStack(type)` フォールバック廃止。
  - `PetGearListener`: `onClick`/`onDrag` に `ignoreCancelled = true`＋束縛アイテム投入拒否＋`onDeath` で消滅の呪い装備を破棄。
  - `DeathKeepListener.hasVanishing`: `EnchantmentStorageMeta`＋シュルカー/バンドル内包を検査。

### レーン 1D（`fugu-minion-bridge`）
- **担当ファイル**: `MinionStackRules.java`, `MinionStackRulesTest.java`
- **設計要点**:
  - `fugu:enchant_true_<name>` 全走査＋レガシー `TRUE_LEVEL`/`TRUE_KEY` フォールバック＋全 `pdc.get` 前の `pdc.has(key, type)` ガード＋実エンチャント（通常・格納本）存在検証＋`Registry.ENCHANTMENT` 移行。

### レーン 1E（`fugu-auction`, `fugu-sign-shop`）
- **担当ファイル**:
  - `fugu-auction`: `AuctionTexts.java`, `AuctionService.java`, `AuctionCommand.java`
  - `fugu-sign-shop`: `ChestStock.java`, `ShopPurchaseService.java`, `ShopVisuals.java`, `ShopListener.java`, `ItemNames.java`, `SignShopPlugin.java`
- **設計要点**:
  - `fugu-auction`: `AuctionTexts` に実素材名併記（改名時）＋`HoverEvent.showText`（真 >255 エンチャント・耐久・`[ガチャ景品・査定ボーナス対象外]`）を実装し全告知・`/auction info` へ適用。
  - `fugu-sign-shop`: `ShopPurchaseService.reserveItem` が実抜き取りアイテムを返すよう修正、`ChestStock` の類似判定で `fuguenchantbridge:stat_lore_sig` / 統計ロー差異を吸収、右クリック＆`/fugushop info` で真 >255・実素材・耐久・`[ガチャ景品]` を表示し、エンチャント付き／改名済み／`gacha_prize` 品は 5 秒以内の 2 回目左クリックで購入確定（通常無印品は 1 クリック維持で既存回帰互換）。

---

## 4. 完了条件

1. 全 7 対象モジュールの単体テスト全 PASS（新規追加テスト含む・ログを `docs/audits/2026-12-05-B-150-gradle-test.log` へ保存）
2. 独立パトロール（Gemini 4 Neon サブエージェント）による全レーン監査 PASS（P0/P1 = 0、レポートを `docs/audits/2026-12-05-B-150-patrol.md` へ保存）
3. 検証スロット（`slot-2` / `slot-3` 予約キュー経由）へステージ配備し、ライブテスト 2 回連続 PASS（回帰含む）＋証拠を `docs/audits/2026-12-05-B-150-verification.md` へ記録
4. `merge` リース取得→`check-main-clean`→`main` 統合→本計画書を `CLOSED` 化＋`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新→リース解放＆レーン完了＆worktree 片付け
