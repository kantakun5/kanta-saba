# B-243a V6 提出前レッドチーム事前パトロール Round 3 解消ログ（全 8 件＋実コードキー訂正）

- **実施日時**: 2026-12-13 22:45〜23:00 JST
- **パトロール体制**: `meta/muse-ember-1.1#max` 並列 3 体（完全読取専用・自己検証禁止）
- **Round 3 検出合計**: `P0 = 0 / P1 = 1 / P2 = 7`（全 8 件；担当 3 は R3 で **`PASS` (`P0=0/P1=0/P2=0`)** 確定；保全ログ: [2026-12-13-B-243a-v6-prepatrol-r3-findings.md](2026-12-13-B-243a-v6-prepatrol-r3-findings.md)）
- **改訂後 V6 計画書**: [B-243A-ENCHANT-AND-QOL-REBUILD.md](../batches/B-243A-ENCHANT-AND-QOL-REBUILD.md)
- **改訂後 SHA-256**: `6EA4FF23627386A89F76B6F937FD3252A71E19823EBE51FAA9B7D9454E670835`

---

## 全 8 件＋実コードキー訂正 解消トレース表

| ID | 種別 | 指摘要点 | 実コード照合＆V6 改訂解消内容 |
|---|---|---|---| 
| **R3-1-P1-1** | P1 | `MeleeDerivedReach` の `sweepingSoft`/`piercingSoft` 派生源未固定 | `CombatEnchantListener.java:138-139,172`・`PiercingReachListener.java:152-155`・`EnchantHands.java:20-22,45-58` と完全一致させ、`sweepingSoft = EnchantHands.mainOffProduct(player, SWEEPING_EDGE, config.softCap(SWEEPING_EDGE))`・`piercingSoft = EnchantHands.mainOffProduct(player, PIERCING, config.softCap(PIERCING))`（主手＋副手＋消費エンチャント加算）を §1.4#1/#2・§3.1 `Q-05`・§6 へ明記し、§5.3 へ副手＆消費分込み＋設定拡張境界ケースを追加。 |
| **R3-1-P2-1** | P2 | `DeployedPluginInventory` 照合側名前の小文字正規化未固定 | §1.4#1・§1.6 層 1・§6 へ照合側も `String norm = name.toLowerCase(Locale.ROOT)`（ヘルパー `isDeployed(name)` 内部強制正規化）必須と明記。 |
| **R3-1-P2-2** | P2 | `BindingDeaths.remainingReadOnly` 戻り値仕様未固定 | `BindingDeaths.java:46-66` と一致する戻り値仕様（PDC 非書換で `stack==null || plugin==null || softLevel<=0` は `0`、欠落/`<=0`/`>deathsRequired(softLevel)` は `deathsRequired(softLevel)`、その他は生 PDC 整数値）を §1.4#2・§2.1・§6 へ固定。 |
| **R3-1-P2-3** | P2 | `Q-17` 足セル探索の危険素材・斜め順・`sy = hy` 未固定 | §3.1 `Q-17`・§5.3・§6 へ `sy = hy`、11 候補固定順（`HEAD` 水平 4→`FOOT` 残 3→`HEAD` 斜め 4 `NORTH_EAST, NORTH_WEST, SOUTH_EAST, SOUTH_WEST`）、危険素材 16 種および危険床 5 種除外を完全列挙固定。 |
| **R3-1-P2-4** | P2 | `PlayerCombatStore`（および `SlotMachineStore`）数値フィールドの生型受理範囲未固定 | `PlayerCombatStore.java:101-106,165-175,245-301` 照合のうえ、SnakeYAML 保存→再読込時の `Integer`/`Long` 混在に適合する整数型 `Number`（`Byte`/`Short`/`Integer`/`Long`、`Double`/`Float`/`Boolean`/`String` 拒否）と `int`/`long` 変換・非負/`level>=1` 範囲を §1.4 共通契約へ明記。 |
| **R3-2-P2-1** | P2 | `Q-10 BAG` 述語が実在＋mtime のみで袋内コンクリート `delta` 内容未照合（併せて実コード PDC キー `fugu:bag_instance` 訂正） | `BagItems.java:20`（実キー `fugu:bag_instance`）・`BagService.java:256,318-348`（`BagQueryService#contentsPreview`）・`BagStore.java:200-205`（`Base64(ItemStack#serializeAsBytes())`＝単一 GZIP NBT）を照合。`fugu-bags` 無改変・`fugu-qol` 非依存のまま遅延隔離アダプターで `EntityPickupItemEvent` の `NORMAL`（前）と `MONITOR`（後）に所持全バッグ（`fugu:bag_instance`）の `contentsPreview(bag, Integer.MAX_VALUE)` を純読取して `bag_deltas_json`（`sum(delta)==delta_count` 必須、不一致/不能は `ENTITY_REMOVED_UNKNOWN` 隔離）を `concrete_mix_drop_events` へ記録し、Stage A 静止 `plugins/FuguBags/bags.yml` を純 Java GZIP NBT パーサ（`Bukkit.getUnsafe()` 非依存）でデコードして全対象バッグの `result_material` 合計 `>= after_count` を実照合（§2.1 L178 除外 PDC へも `fugu:bag_instance`/`bag_rarity`/`bag_generation` を併記）。 |
| **R3-2-P2-2** | P2 | `4=LZ4` 1B `token` 上下位ニブル記述反転 | §4.1 L297・§5.3 `Q-22`・§6 へ正仕様「上位ニブル `token & 0xF0` が圧縮方式（`0x10=RAW` / `0x20=LZ4`）、下位ニブル `token & 0x0F` がブロック長指数（基準 `10`、`1 << (10 + (token & 0x0F))`）」を明記訂正。 |
| **R3-2-P2-3** | P2 | `region` の `xPos/zPos`/`Status` 照合と `entities/*.mca` の `Position(TAG_Int_Array[2])` 照合未分離 | §4.1 L297・§5.3 `Q-22`・§6 へ【`region/*.mca` 専用（①`xPos/zPos`②`Status=full` 省略全 AIR 区分③`sections`＆`ChunkBukkitValues`）】と【`entities/*.mca` 専用（④`DataVersion`＋`Position(TAG_Int_Array[2]) == [cx, cz]`＋`Entities`）】を厳密分離明記。 |
