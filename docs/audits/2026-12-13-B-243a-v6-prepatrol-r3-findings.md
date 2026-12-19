# B-243a V6 事前パトロール Round 3 指摘保全ログ（Ember 1.1-max 並列 3 体）

- 作成日時: 2026-12-13
- 対象文書: `docs/batches/B-243A-ENCHANT-AND-QOL-REBUILD.md`（SHA-256: `182A76E92DE80FFC45CC9D0C5D90A888E8E94A9968C76883B2E7C12AEC71271B`）
- パトロール体制: `meta/muse-ember-1.1#max` 並列 3 体（完全読取専用）

---

## 総合集計

- **Ember R3 Patrol 3（`R09`〜`R13` / `P2-1` / `P2-2` / 基線）**: **`PASS`（`P0 = 0 / P1 = 0 / P2 = 0`）**
- **Ember R3 Patrol 2（`R06` / `R07a` / `R07b` / `R7c` / `R08`）**: `HOLD`（`P0 = 0 / P1 = 0 / P2 = 3`）
- **Ember R3 Patrol 1（`N1` / `新N3` / `R3` / `R4` / `R5` / `P2-3`）**: `HOLD`（`P0 = 0 / P1 = 1 / P2 = 4`）
- **合計**: `P0 = 0 / P1 = 1 / P2 = 7`（全 8 件）

---

## 全 8 件 指摘明細

### 担当 1（`P1×1 / P2×4`）

1. **R3-1-P1-1 [R4] `MeleeDerivedReach` の `sweepingSoft`/`piercingSoft` 派生源未固定（§1.4 L117, §3.1 L251）**
   - 実コード `CombatEnchantListener.java:138-139,172`・`PiercingReachListener.java:152-155`・`EnchantHands.java:20-22,45-58` と一致する `EnchantHands.mainOffProduct(player, SWEEPING_EDGE, config.softCap(SWEEPING_EDGE))` / `EnchantHands.mainOffProduct(player, PIERCING, config.softCap(PIERCING))`（主手＋副手＋消費分加算）を明記し、§5.3 へ副手・消費分込み境界ケースを追加。
2. **R3-1-P2-1 [R3] `DeployedPluginInventory` 照合時の名前小文字正規化未固定（§1.6 L148）**
   - 規則②・④で照合側 `name` も `name.toLowerCase(Locale.ROOT)` 正規化必須（`isDeployed(String)` 内部で正規化）と明記。
3. **R3-1-P2-2 [N1] `BindingDeaths.remainingReadOnly` の戻り値仕様未固定（§0 L44, §1.4 L118, §2.1 L185）**
   - PDC 非書換のまま、`stack==null || plugin==null || softLevel<=0` は `0`、PDC 欠落・`<=0`・`>required` 時は `deathsRequired(softLevel)` を返し、それ以外は生 PDC 整数値を返す仕様を明記。
4. **R3-1-P2-3 [R5] `Q-17` 足セル探索の危険素材集合・斜め 4 隣接順・`sy = hy` 未固定（§3.1 L263(6)）**
   - `sy = hy`、斜め順 `NORTH_EAST, NORTH_WEST, SOUTH_EAST, SOUTH_WEST`、足/頭 2 マス危険素材および足元支持除外素材を完全列挙。
5. **R3-1-P2-4 [R3] `PlayerCombatStore` 数値フィールドの生型受理範囲未固定（§1.4 L113(c)）**
   - SnakeYAML 再読込時の `Integer`/`Long` 混在に適合するよう整数型 `Number`（`Byte`/`Short`/`Integer`/`Long`、`Double`/`Float`/`Boolean`/`String` 拒否）と `int`/`long` 変換＆非負/下限範囲を明記。

### 担当 2（`P0=0 / P1=0 / P2×3`）

6. **R3-2-P2-1 [R7c] `BAG` 述語が「実在＋mtime」のみで袋内コンクリート `delta` 内容未照合（§3.1 L256, §4.1 L304, §4.5 L450, §5.3 L553）**
   - 実コード `BagItems.java:20` の PDC キーは `fugu:bag_instance`（併せて誤記訂正）、`BagStore.java:204` の `item-bytes` は `Base64(ItemStack#serializeAsBytes())`（単一 GZIP NBT）。`EntityPickupItemEvent` の `NORMAL`（`BagPickupListener` `HIGH` 前）と `MONITOR`（後）で遅延隔離アダプター経由の `BagQueryService#contentsPreview(bag, Integer.MAX_VALUE)` により `bag_deltas_json`（対象 `bag_instance_uuid` ごとの `before_count`/`after_count`/`delta`、`sum(delta)==delta_count` 必須）を記録し、Stage A 静止 `plugins/FuguBags/bags.yml` を純 Java GZIP NBT パーサでデコードして全バッグの `result_material` 合計 `>= after_count` を実照合（`after_count` 未満・記録不能・破損/未更新は即 `REVIEW_REQUIRED`）。
7. **R3-2-P2-2 [R07a] `4=LZ4` 1B `token` の上下位ニブル記述が反転（§4.1 L297）**
   - 正しくは上位ニブル `token & 0xF0` が圧縮方式（`0x10=RAW` / `0x20=LZ4`）、下位ニブル `token & 0x0F` がブロック長指数（基準 `10`、`1 << (10 + (token & 0x0F))`）。
8. **R3-2-P2-3 [R07a] `xPos/zPos`/`Status` 照合の `region` 限定と `entities/*.mca` 用 `Position(TAG_Int_Array[2])` 照合未分離（§4.1 L297）**
   - ①②③を `region/*.mca` 限定と明記し、④`entities/*.mca` はルート `DataVersion(TAG_Int)`・`Position(TAG_Int_Array[2]) == [cx, cz]`・`Entities(TAG_List)` を検証する仕様へ分離。
