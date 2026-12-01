# B-130 P5 実装直結カタログ — 36種テーマ部屋・換金戦利品・階層別モブ

作成: 2026-11-30  
対象: Fugu (Paper 26.2-87) / `fugu-raid` / B-130 MODULAR RAID Phase 5  
状態: **Hydrogen 実装用・確定 v1**  
前提: `B-130-P5-DESIGN.md`。本書の数値と ID を実装の正とし、曖昧な自由裁量を残さない。

> 本書はマルチフロー経路専用である。既存の legacy single-floor overload、P2/P3/P4 の座標・抽選・保護仕様は変更しない。部屋は必ず中央の 3×3 ハブから四方向へ視線が開け、隅に向かうほどテーマ固有の展示物と戦利品が現れる構成にする。

---

## 1. 全テンプレート共通の幾何・合成アルゴリズム

### 1.1 座標系（既存コードとの完全一致）

- `S = cellStride = maxRoomSize`、`roomW=W`、`roomD=D`（それぞれ **8..25**）、`interiorHeight=4`。
- 既存 `RaidModuleSynthesizer` と同じく、slot ローカル座標を次で定める。
  - `rx0=(S-W)/2`、`rx1=rx0+W-1`
  - `rz0=(S-D)/2`、`rz1=rz0+D-1`
  - `M=S/2`（整数除算。部屋中心ではなく **slot 中心**。ドアと検出器の一致を優先）
  - `ox= RaidCoordinates.slotOriginX(floor,cellX,S,floorSeparationX)`、`oz=RaidCoordinates.slotOriginZ(cellZ,S)`
  - `(lx,ly,lz)` の world 座標は `(ox+lx,floorY+ly,oz+lz)`。
- 床は `ly=0`、室内は `ly=1..4`、天井は `ly=5`。チェストとモブの記述上の基準高さは `ly=1`。
- 部屋本体と接続 stub を含む slot 全体に対し、各 `(x,y,z)` を最終グリッドへ **1 回だけ書く**。BlockData 追加によって edit 件数を増やしてはならない。

### 1.2 保護十字 `P0` とドア

装飾可否を接続本数に依存させないため、**接続の有無にかかわらず**次の `P0` 全体を予約する。

```text
H  = { (x,z) | x,z ∈ [M-1..M+1] }
NS = { (x,z) | x ∈ [M-1..M+1], z ∈ [0..S-1] }
EW = { (x,z) | x ∈ [0..S-1],   z ∈ [M-1..M+1] }
P0 = H ∪ NS ∪ EW
```

- `P0` の室内部分は `ly=1..3` が AIR。例外は `EXIT`/`SECONDARY_EXIT` の `(M,1,M)=LODESTONE`、`ELEVATOR` の `(M,1,M)=DAYLIGHT_DETECTOR` だけ。その直上 `ly=2..3` は必ず AIR。
- 接続方向だけ、既存と同じ幅 5・内法 3×3・`ly=4` 梁の stub を作る。非接続方向の外周は閉じた壁。個別装飾が stub の床・側壁・天井座標を上書きしてはならない。
- `P0` の床 `ly=0` はテーマの通路材へ変更してよい。`ly=4` の照明も許すが、`ly=3` の鎖・ランタン・梁を置かない。
- ドア側 `|t-M|<=2` の 5 マスは wall 装飾の対象外。外周の非接続面だけ `wallSlots` を使う。

### 1.3 四隅象限と、最小 8×8 でも成立するチェスト／モブ座標

```text
XL=[rx0+1 .. M-2], XR=[M+2 .. rx1-1]
ZN=[rz0+1 .. M-2], ZS=[M+2 .. rz1-1]
NW=XL×ZN, NE=XR×ZN, SW=XL×ZS, SE=XR×ZS
```

`W,D>=8` なので各区間は少なくとも 1 マス。主要配置は NW→NE→SW の順に固定し、SE は大型展示に使う。`loX/hiX`、`loZ/hiZ` は選択象限の両端とする。

| 用途 | NW / NE / SW の座標式 | 中央ハブへの通路（`ly=2..3` は常に AIR） |
|---|---|---|
| チェスト `C`（外側角） | NW `(loX,loZ)`、NE `(hiX,loZ)`、SW `(loX,hiZ)` | `z=C.z` を保ち、x を M 方向へ `x=M-2` または `M+2` まで直線接続 |
| モブ `I`（内側角） | NW `(hiX,hiZ)`、NE `(loX,hiZ)`、SW `(hiX,loZ)` | `x=I.x` を保ち、z を M 方向へ `z=M-2` または `M+2` まで直線接続 |
| チェスト本体 | `(C.x,1,C.z)` | `C` 自身を除く通路は `ly=1..3` AIR。全チェストの `ly=2` は AIR |
| モブ足元 | world `(I.x+0.5,floorY+1,I.z+0.5)` | `I` の `ly=0` 固体、`ly=1..3` AIR（Wither Skeleton も収まる） |

上記 C/I と通路は使用スロット数にかかわらず予約する。8×8 の NW は C=`(rx0+1,rz0+1)`、I=`(M-2,M-2)` のように別マスとなり、3 チェスト＋3 モブでも重ならない。SE にチェスト・初期モブを置かないため、展示物による通路断絶も防ぐ。

- チェストは template 内 index `0..chestCount-1` を NW→NE→SW に割り当て、`slot=index` 固定。斜め・大箱結合はしない。
- モブも index `0..mobSlots-1` を NW→NE→SW に割り当てる。Elite を含む部屋は **index 0 が Elite**、残り 1/2 は表の通常 Archetype。
- 同じ象限の棚・炉・ランタン等は C/I ・上記通路・`P0` を占有できない。候補がない場合は装飾を縮小／省略する。AIR を削ってまで全装飾を置かない。
- Safety assertions は合成末尾で実施し、不合格なら **fallback AIR にせず cell 合成を失敗**させる。仕様違反のまま build しない。

### 1.4 壁・床・天井パターンと編集数

- **床**: 部屋外周 1 マスは `EDGE`。象限内は `BASE`。`((x+z) mod 6)==0` のみ `PATTERN`（最大約 1/6）。`P0` は `PATH`。チェスト／モブの直下を AIR にしない。
- **壁**: `ly=1,4` は `TRIM`、`ly=2..3` は `WALL`。非ドア壁の `((t-r0) mod 4)==0` を `PILLAR`。ドア 5 マスの内法は一律 AIR。
- **天井**: `CEILING`。象限ごとに、C/I/通路以外の装飾可能セルがあれば `D=(その象限の装飾可能セルの先頭)` に `ly=4: chain[axis=y]`、`ly=3: lantern[hanging=true]`。候補が無ければ天井そのものをライトへ置換し、`ly=3..4` は AIR。
- **階層 stub**: `BASE/PATH/WALL/CEILING` を使い、テーマが変わっても寸法は既存 P3 と一致。独自柱や装飾品を stub に置かない。
- `SE` の大型展示は、SE 内に完全に収まる 3×3 空間がある時だけ実体化。無ければ本書指定の単一ブロック fallback。大型展示も C/I/通路を占有しない。
- 合成順は `床・天井・内外隔離 AIR → 壁 → stub/door → 装飾（予約域を拒否）→ chest/mob spec → 中央検出器 → assertions → グリッドを走査して 1 座標 1 edit 出力`。
- 最悪 edit 数は従来と同じ `S*S*6`（内装は Material/spec の置換）、チェスト・モブは別 spec。3.0ms/tick 予算を守るため、ブロック増量型の二次構造物や Entity 展示物は禁止。

### 1.5 使用する BlockData プロップ（完全な配置辞書）

`N/S/W/E wall` は非接続面だけ。`t` は壁に沿う座標とし、`t=r0+2, +6, +10...`（端から 2、以後 4 間隔）、`|t-M|<=2` は除外。向きは N→south、S→north、W→east、E→west。全て Minecraft 26.2 / Bukkit の既存 Material・state のみ。

| code | 実体（material / blockDataSpec）と配置 |
|---|---|
| `LIGHT_L` / `LIGHT_S` | `ly=4: minecraft:chain[axis=y]`、`ly=3: minecraft:lantern[hanging=true]` / `minecraft:soul_lantern[hanging=true]` |
| `SEA_L` | 上記候補がない天井 `ly=5: SEA_LANTERN`、上部の自由落下・光源 Entity は使わない |
| `BENCH` | 装飾可能な `D,ly=1` に `minecraft:deepslate_brick_stairs[facing=<hubを向く向き>,half=top]`。Hub 側を向き、C/I/通路では不可 |
| `BLACK_BENCH` | 同位置に `minecraft:polished_blackstone_brick_stairs[facing=<hub向き>,half=top]` |
| `SLAB_CAP` | 壁プロップ直上 `ly=2: minecraft:polished_blackstone_brick_slab[type=top]` |
| `BOOK_WALL` | 非ドア壁の `ly=1..2: minecraft:bookshelf`。隣が LECTERN/CHISELED_BOOKSHELF になる配置は禁止 |
| `BARREL_WALL` | 壁内側装飾として `ly=1: minecraft:barrel[facing=<室内向き>,open=false]`、`ly=2: minecraft:barrel[facing=up,open=false]`。Guard で右クリックを完全遮断し、初期 inventory は空 |
| `POWER_POST` | 単一の自由装飾セル `ly=1: COPPER_BLOCK`、`ly=2: minecraft:redstone_lamp[lit=true]`。床下埋込か天井ライトへ縮小可 |
| `FURNACE_WALL` | 非ドア壁 `ly=1: minecraft:blast_furnace[facing=<室内向き>,lit=true]`、`ly=2: SLAB_CAP`。Guard で使用不可・再 build 前に中身 0 を確認 |
| `SMOKER_WALL` | 同位置に `minecraft:smoker[facing=<室内向き>,lit=true]`。`FURNACE_WALL` と同じ安全条件 |
| `IRON_SCREEN` | 壁 `ly=2..3: minecraft:iron_bars`。視覚用で、背後に液体を置かない |
| `GILDED_POST` | 単一の自由装飾セル `ly=1..3` が `GILDED_BLACKSTONE` / `GOLD_BLOCK` / `GILDED_BLACKSTONE`。各列は C/I/通路外 |
| `ROYAL_DAIS` | SE 3×3 展示の中心 `ly=1: GOLD_BLOCK`、N/S/E/W の 4 辺が `BLACK_BENCH`、直上中心 `ly=2: minecraft:lantern[hanging=false]`。3×3 非確保時は単一 `GILDED_BLACKSTONE,ly=1` |
| `SEALED_LAVA` | SE 中心 `LAVA,ly=1`、その N/S/E/W を `GLASS,ly=1`、中心の上下を `OBSIDIAN,ly=0`・`GLASS,ly=2`。六面を完全封鎖し、溶岩とプレイヤー／Mob／Item の接触経路を作らない。縮小時は **LAVA を置かず** `REDSTONE_LAMP[lit=true],ly=1` |
| `SEALED_MAGMA` | SE 中心 `MAGMA_BLOCK,ly=1`、N/S/E/W と中心直上を `GLASS`。床は `OBSIDIAN`六面封鎖。縮小時は `GILDED_BLACKSTONE,ly=1`。床面に露出 MAGMA_BLOCK を置かない |
| `WATER_MEMORY` | 実水を使わず、非ドア壁 `ly=2` を `CYAN_STAINED_GLASS`、`ly=1` を `PRISMARINE`。外への流体流出・泳ぐ経路は作らない |

禁止: SAND/GRAVEL/ANVIL 系、TNT/RESPAWN_ANCHOR、実水、露出 LAVA/MAGMA_BLOCK、展示 Entity。装飾 BARREL/FURNACE 系は開けないことを保証できない場合、実装時に `SMOOTH_STONE`/`BLACKSTONE` へ置き換えるよりも、先に Patrol の相互作用遮断を完了させる。

### 1.6 確定パレット

床は `BASE / EDGE / PATTERN / PATH`、壁は `WALL / TRIM / PILLAR`、天井は `CEILING / LAMP`。`mod` 配置は §1.4 固定。

| style | 床 BASE / EDGE / PATTERN / PATH | 壁 WALL / TRIM / PILLAR | 天井 CEILING / LAMP |
|---|---|---|---|
| `F_DOCK` | SMOOTH_STONE / DEEPSLATE_TILES / POLISHED_ANDESITE / IRON_BLOCK | STONE_BRICKS / IRON_BLOCK / POLISHED_ANDESITE | POLISHED_DEEPSLATE / SEA_LANTERN |
| `F_STORE` | POLISHED_ANDESITE / SMOOTH_STONE / STONE_BRICKS / DEEPSLATE_TILES | STONE_BRICKS / BRICKS / POLISHED_ANDESITE | SMOOTH_STONE / LANTERN |
| `F_POWER` | DEEPSLATE_TILES / COPPER_BLOCK / POLISHED_DEEPSLATE / SMOOTH_STONE | POLISHED_DEEPSLATE / COPPER_BLOCK / IRON_BLOCK | POLISHED_BLACKSTONE / REDSTONE_LAMP(`lit=true`) |
| `F_SECURITY` | POLISHED_BLACKSTONE / SMOOTH_STONE / DEEPSLATE_TILES / IRON_BLOCK | DEEPSLATE_BRICKS / IRON_BLOCK / POLISHED_BLACKSTONE | POLISHED_DEEPSLATE / SEA_LANTERN |
| `A_RUIN` | STONE_BRICKS / MOSSY_STONE_BRICKS / CHISELED_STONE_BRICKS / COBBLED_DEEPSLATE | STONE_BRICKS / MOSSY_STONE_BRICKS / COBBLESTONE | DEEPSLATE_BRICKS / SOUL_LANTERN |
| `A_LIBRARY` | DEEPSLATE_TILES / POLISHED_BLACKSTONE / STONE_BRICKS / CHISELED_STONE_BRICKS | STONE_BRICKS / BOOKSHELF / CHISELED_STONE_BRICKS | POLISHED_BLACKSTONE / LANTERN |
| `A_WATER` | PRISMARINE / DARK_PRISMARINE / MOSSY_STONE_BRICKS / PRISMARINE_BRICKS | PRISMARINE_BRICKS / DARK_PRISMARINE / MOSSY_STONE_BRICKS | DARK_PRISMARINE / SEA_LANTERN |
| `A_CHAPEL` | POLISHED_BLACKSTONE / QUARTZ_BLOCK / STONE_BRICKS / CHISELED_QUARTZ_BLOCK | STONE_BRICKS / CHISELED_QUARTZ_BLOCK / MOSSY_STONE_BRICKS | DEEPSLATE_TILES / SOUL_LANTERN |
| `V_OBSIDIAN` | POLISHED_BLACKSTONE_BRICKS / OBSIDIAN / GILDED_BLACKSTONE / BLACKSTONE | BLACKSTONE / OBSIDIAN / POLISHED_BLACKSTONE_BRICKS | BLACKSTONE / GLOWSTONE |
| `V_FORGE` | POLISHED_BLACKSTONE_BRICKS / BASALT / BLACKSTONE / GILDED_BLACKSTONE | BLACKSTONE / BASALT / POLISHED_BLACKSTONE_BRICKS | BASALT / SHROOMLIGHT |
| `V_ROYAL` | POLISHED_BLACKSTONE / GOLD_BLOCK / GILDED_BLACKSTONE / OBSIDIAN | POLISHED_BLACKSTONE_BRICKS / GOLD_BLOCK / CRYING_OBSIDIAN | BLACKSTONE / GLOWSTONE |
| `V_ALCHEMY` | DEEPSLATE_TILES / AMETHYST_BLOCK / CALCITE / POLISHED_BLACKSTONE | POLISHED_DEEPSLATE / AMETHYST_BLOCK / CALCITE | QUARTZ_BLOCK / SEA_LANTERN |

---

## 2. 全 36 種テンプレート一覧

`lootTier=NONE` では `chestCount=0`。安全地帯は全て `mobSlots=0`。weight は **同じ theme・同じ moduleType 内の重み付き選択**とし、合計へ正規化する。template 選択乱数は room seed 以外の共有状態を持たない。

### FACILITY — 12 種

| # | ID | 日本語名 | moduleType | lootTier | chest | mob | elite | weight | style |
|---:|---|---|---|---|---:|---:|---|---:|---|
| 1 | `FACILITY_ENTRANCE_DOCK` | 搬入エントランス | ENTRANCE | NONE | 0 | 0 | false | 1 | F_DOCK |
| 2 | `FACILITY_ELEVATOR_CONTROL` | 制御エレベーター | ELEVATOR | NONE | 0 | 0 | false | 1 | F_SECURITY |
| 3 | `FACILITY_SECONDARY_EXIT` | 保守用第二搬出口 | SECONDARY_EXIT | NONE | 0 | 0 | false | 1 | F_DOCK |
| 4 | `FACILITY_CORRIDOR_CONDUIT` | 電線導管通路 | CORRIDOR | NONE | 0 | 1 | false | 6 | F_POWER |
| 5 | `FACILITY_CORRIDOR_FREIGHT` | 貨物連絡通路 | CORRIDOR | NONE | 0 | 1 | false | 4 | F_STORE |
| 6 | `FACILITY_CORRIDOR_SURVEILLANCE` | 監視網通路 | CORRIDOR | NONE | 0 | 1 | false | 3 | F_SECURITY |
| 7 | `FACILITY_JUNCTION_SWITCHBOARD` | 中央配電盤室 | JUNCTION | NONE | 0 | 3 | false | 4 | F_POWER |
| 8 | `FACILITY_JUNCTION_LOADING_BAY` | 立体搬入ベイ | JUNCTION | NONE | 0 | 3 | false | 3 | F_STORE |
| 9 | `FACILITY_JUNCTION_SECURITY` | 保安検問交差点 | JUNCTION | NONE | 0 | 2 | false | 3 | F_SECURITY |
| 10 | `FACILITY_LOOT_STORAGE` | 備品大型倉庫 | LOOT | TIER_1_FACILITY | 2 | 1 | false | 5 | F_STORE |
| 11 | `FACILITY_LOOT_PARTS_CAGE` | 資材金網庫 | LOOT | TIER_1_FACILITY | 3 | 2 | false | 3 | F_SECURITY |
| 12 | `FACILITY_LOOT_OFFICE_CACHE` | 監督官隠し資金庫 | LOOT | TIER_1_FACILITY | 1 | 1 | false | 2 | F_DOCK |

| ID | 固有内装の実装指定 |
|---|---|
| `FACILITY_ENTRANCE_DOCK` | `BENCH` を対向する 2 象限、`LIGHT_L` を 4 象限。床 PATH の IRON_BLOCK が搬入レール。SE は 3×3 時 `ROYAL_DAIS` ではなく `POWER_POST` に置換。装飾・Mob なしの安全空間。 |
| `FACILITY_ELEVATOR_CONTROL` | 非ドア壁へ `IRON_SCREEN`、2 象限に `POWER_POST`。中央 `DAYLIGHT_DETECTOR` を上書き禁止、`ly=2..3` は AIR。検出器の隣接床は `SEA_LANTERN`（従来の十字 4 箇所）。 |
| `FACILITY_SECONDARY_EXIT` | 四隅に `LIGHT_L` またはフォールバック `SEA_L`、非ドア壁に `BENCH` ではなく `IRON_SCREEN`。中央 `LODESTONE`、隣接床 4 箇所は `EMERALD_BLOCK`。 |
| `FACILITY_CORRIDOR_CONDUIT` | 非ドア壁へ `POWER_POST` を 4 間隔、全象限に `LIGHT_L`。露出 REDSTONE 粉は置かず、床の COPPER_BLOCK 経路で配電を表現。 |
| `FACILITY_CORRIDOR_FREIGHT` | 非ドア壁へ `BARREL_WALL` を最大 2 面、対向象限に `BENCH`。8×8 では 2 個を超えて積まず、通路を優先。 |
| `FACILITY_CORRIDOR_SURVEILLANCE` | 非ドア壁へ `IRON_SCREEN`、天井ライトは SEA_LANTERN。監視カメラの Entity は作らず、`POWER_POST` のランプだけで構成。 |
| `FACILITY_JUNCTION_SWITCHBOARD` | 3 象限に `POWER_POST`、SE に 3×3 以上があれば `SEALED_MAGMA`。溶岩は使わない。中央柱は置かず P0 全体を開放。 |
| `FACILITY_JUNCTION_LOADING_BAY` | 最大 3 面へ `BARREL_WALL`、空き象限へ `BENCH`、SE は単一 `POWER_POST`。棚は箱の視認を妨げる中央寄り位置に置かない。 |
| `FACILITY_JUNCTION_SECURITY` | 最少 1 面へ `IRON_SCREEN`、対角 2 象限へ `BENCH`、全象限に `LIGHT_L`。検問所は十字をまたがない。 |
| `FACILITY_LOOT_STORAGE` | `BARREL_WALL` を 2 面、残り象限へ `BENCH`。C0=NW、C1=NE のチェストを主役に床模様を向かわせる。 |
| `FACILITY_LOOT_PARTS_CAGE` | `IRON_SCREEN` を全ての非ドア壁、`LIGHT_L` を全象限。C0..C2=NW/NE/SW。C と同じ象限の I0/I1 に通常 Mob を配置。 |
| `FACILITY_LOOT_OFFICE_CACHE` | `BOOK_WALL` 1 面＋`BENCH` 2 基。C0=NW にだけチェストを置き、SE には単一 `POWER_POST`。書斎でも CHISELED_BOOKSHELF/LECTERN は使わない。 |

### ARCHIVE — 12 種

| # | ID | 日本語名 | moduleType | lootTier | chest | mob | elite | weight | style |
|---:|---|---|---|---|---:|---:|---|---:|---|
| 13 | `ARCHIVE_ELEVATOR_VESTIBULE` | 遺跡昇降前室 | ELEVATOR | NONE | 0 | 0 | false | 1 | A_RUIN |
| 14 | `ARCHIVE_SECONDARY_EXIT` | 地下水路第二出口 | SECONDARY_EXIT | NONE | 0 | 0 | false | 1 | A_WATER |
| 15 | `ARCHIVE_CORRIDOR_MOSS` | 苔生す埋葬回廊 | CORRIDOR | NONE | 0 | 1 | false | 5 | A_RUIN |
| 16 | `ARCHIVE_CORRIDOR_AQUEDUCT` | 封じられた地下水路 | CORRIDOR | NONE | 0 | 1 | false | 4 | A_WATER |
| 17 | `ARCHIVE_CORRIDOR_COLONNADE` | 石彫石柱回廊 | CORRIDOR | NONE | 0 | 1 | false | 4 | A_CHAPEL |
| 18 | `ARCHIVE_JUNCTION_READING_ROOM` | 円環閲覧室 | JUNCTION | NONE | 0 | 3 | false | 4 | A_LIBRARY |
| 19 | `ARCHIVE_JUNCTION_CHAPEL` | 礼拝堂十字廊 | JUNCTION | NONE | 0 | 3 | false | 3 | A_CHAPEL |
| 20 | `ARCHIVE_JUNCTION_CISTERN` | 地下貯水槽広間 | JUNCTION | NONE | 0 | 2 | false | 3 | A_WATER |
| 21 | `ARCHIVE_LOOT_SCRIPTORIUM` | 写本室の収蔵庫 | LOOT | TIER_2_ARCHIVE | 2 | 1 | false | 4 | A_LIBRARY |
| 22 | `ARCHIVE_LOOT_RELIC_CABINET` | 聖遺物陳列室 | LOOT | TIER_2_ARCHIVE | 2 | 2 | false | 3 | A_CHAPEL |
| 23 | `ARCHIVE_LOOT_FLOODED_VAULT` | 沈黙した水蔵 | LOOT | TIER_2_ARCHIVE | 3 | 2 | false | 3 | A_WATER |
| 24 | `ARCHIVE_LOOT_CHOIR_TREASURY` | 聖歌隊の宝物庫 | LOOT | TIER_2_ARCHIVE | 1 | 1 | false | 2 | A_RUIN |

| ID | 固有内装の実装指定 |
|---|---|
| `ARCHIVE_ELEVATOR_VESTIBULE` | 非ドア壁 `BOOK_WALL`、四隅 `LIGHT_S`。中央 DAYLIGHT_DETECTOR と直上 AIR は厳守。非ドア外周を CHISELED_STONE_BRICKS で飾り、中央検出器の隣接床 4 箇所は従来どおり SEA_LANTERN。 |
| `ARCHIVE_SECONDARY_EXIT` | 非ドア壁 `WATER_MEMORY`、四隅 `LIGHT_L`。実水なし。中央 LODESTONE＋隣接床 4 箇所 EMERALD_BLOCK。 |
| `ARCHIVE_CORRIDOR_MOSS` | `BENCH` 2 基、`LIGHT_S`、残る自由セルの床だけを MOSSY_STONE_BRICKS に変更。MOSS_CARPET はモブ頭上・チェスト直上に置かない。 |
| `ARCHIVE_CORRIDOR_AQUEDUCT` | 全ての非ドア壁を `WATER_MEMORY`、2 象限に `IRON_SCREEN`。流体を使わず青緑の奥行きを出す。 |
| `ARCHIVE_CORRIDOR_COLONNADE` | 各象限の自由セル `ly=1..3` に CHISELED_QUARTZ_BLOCK 柱。可能位置が無い象限は柱を省く。柱は C/I とその水平／垂直通路より優先しない。 |
| `ARCHIVE_JUNCTION_READING_ROOM` | 全非ドア壁 `BOOK_WALL`、対向 2 象限 `BENCH`、四隅 `LIGHT_L`。本を取り出せる block は使わない。 |
| `ARCHIVE_JUNCTION_CHAPEL` | 2 象限 `BENCH`、四隅 `LIGHT_S`、SE に `ROYAL_DAIS` を設ける場合は GOLD_BLOCK を CHISELED_QUARTZ_BLOCK へ読み替える。中央を祭壇で塞がない。 |
| `ARCHIVE_JUNCTION_CISTERN` | 非ドア壁 `WATER_MEMORY`、SE 3×3 には `SEALED_MAGMA` ではなく中心 PRISMARINE・上下 GLASS の無害な水槽模型を配置。実水/LAVA/MAGMA なし。 |
| `ARCHIVE_LOOT_SCRIPTORIUM` | `BOOK_WALL` 2 面、`BENCH` 2 基。C0=NW/C1=NE。本棚は壁厚内で完結させ、チェスト正面を塞がない。 |
| `ARCHIVE_LOOT_RELIC_CABINET` | 非ドア壁に `IRON_SCREEN`、SE に CHISELED_QUARTZ_BLOCK 版 `ROYAL_DAIS`、四隅 `LIGHT_S`。C0/C1 の直上 AIR。 |
| `ARCHIVE_LOOT_FLOODED_VAULT` | 全非ドア壁 `WATER_MEMORY`、床 PATTERN を DARK_PRISMARINE。C0..C2=NW/NE/SW。濡れた表現は Material のみで行う。 |
| `ARCHIVE_LOOT_CHOIR_TREASURY` | 対向 2 面 `BOOK_WALL`、対向 2 象限 `BENCH`、四隅 `LIGHT_S`。C0=NW、SE に CHISELED_STONE_BRICKS の単一祭壇。 |

### VAULT_FORGE — 12 種

| # | ID | 日本語名 | moduleType | lootTier | chest | mob | elite | weight | style |
|---:|---|---|---|---|---:|---:|---|---:|---|
| 25 | `VAULT_FORGE_ELEVATOR_AIRLOCK` | 深層金庫昇降閘 | ELEVATOR | NONE | 0 | 0 | false | 1 | V_OBSIDIAN |
| 26 | `VAULT_FORGE_EXIT` | 王冠の最終抽出室 | EXIT | NONE | 0 | 0 | false | 1 | V_ROYAL |
| 27 | `VAULT_FORGE_CORRIDOR_OBSIDIAN` | 黒曜石封印回廊 | CORRIDOR | NONE | 0 | 1 | false | 5 | V_OBSIDIAN |
| 28 | `VAULT_FORGE_CORRIDOR_FURNACE` | 炉心熱風回廊 | CORRIDOR | NONE | 0 | 1 | false | 4 | V_FORGE |
| 29 | `VAULT_FORGE_CORRIDOR_ROYAL` | 金飾りの王翼廊 | CORRIDOR | NONE | 0 | 1 | false | 4 | V_ROYAL |
| 30 | `VAULT_FORGE_JUNCTION_CRUCIBLE` | 封鎖るつぼ広場 | JUNCTION | NONE | 0 | 3 | false | 4 | V_FORGE |
| 31 | `VAULT_FORGE_JUNCTION_GOLD_GALLERY` | 王室金塊ギャラリー | JUNCTION | NONE | 0 | 3 | false | 3 | V_ROYAL |
| 32 | `VAULT_FORGE_JUNCTION_DEEPCORE` | 深層コア交差室 | JUNCTION | NONE | 0 | 2 | false | 3 | V_OBSIDIAN |
| 33 | `VAULT_FORGE_LOOT_BULLION` | 深層地金保管庫 | LOOT | TIER_3_VAULT | 2 | 2 | false | 4 | V_ROYAL |
| 34 | `VAULT_FORGE_LOOT_ALCHEMIST` | 錬金炉の秘宝室 | LOOT | TIER_3_VAULT | 2 | 2 | false | 3 | V_ALCHEMY |
| 35 | `VAULT_FORGE_LOOT_ROYAL_GUARD` | 近衛騎士の王室宝物庫 | LOOT | TIER_4_ELITE_VAULT | 2 | 3 | true | 2 | V_ROYAL |
| 36 | `VAULT_FORGE_LOOT_DEEPCORE_GUARD` | 巨兵護衛の炉心大宝庫 | LOOT | TIER_4_ELITE_VAULT | 2 | 3 | true | 1 | V_FORGE |

| ID | 固有内装の実装指定 |
|---|---|
| `VAULT_FORGE_ELEVATOR_AIRLOCK` | 非ドア壁 `IRON_SCREEN`、2 象限 `GILDED_POST`、四隅 `LIGHT_L`。DAYLIGHT_DETECTOR とその AIR は安全状態から逸脱しない。 |
| `VAULT_FORGE_EXIT` | SE に `ROYAL_DAIS`、四隅 `LIGHT_L`、非ドア壁 `GILDED_POST`。中央 LODESTONE を塞がず、直上・十字の視線を完全に開ける。 |
| `VAULT_FORGE_CORRIDOR_OBSIDIAN` | 対角 2 象限 `GILDED_POST`、非ドア壁 `IRON_SCREEN`。床露出 LAVA/MAGMA はなし。 |
| `VAULT_FORGE_CORRIDOR_FURNACE` | 非ドア壁 `FURNACE_WALL` と `SMOKER_WALL` を交互配置、四隅 `LIGHT_L`。炉内は空、向きは必ず室内向き。 |
| `VAULT_FORGE_CORRIDOR_ROYAL` | `GILDED_POST` 2 基、`BLACK_BENCH` 2 基、SE には余裕がある時だけ `ROYAL_DAIS`。 |
| `VAULT_FORGE_JUNCTION_CRUCIBLE` | 非ドア壁 `FURNACE_WALL`、SE には `SEALED_LAVA`。縮小 fallback では LAVA を使わない。耐火も六面 GLASS/OBSIDIAN の物理封鎖に依存する。 |
| `VAULT_FORGE_JUNCTION_GOLD_GALLERY` | SE `ROYAL_DAIS`、残る自由象限 `GILDED_POST`、四隅 `LIGHT_L`。W,D が小さい時は DAIS を単一 GILDED_BLACKSTONE に縮小。 |
| `VAULT_FORGE_JUNCTION_DEEPCORE` | SE `SEALED_MAGMA`、対向 2 象限 `GILDED_POST`、非ドア壁 `IRON_SCREEN`。 |
| `VAULT_FORGE_LOOT_BULLION` | SE `ROYAL_DAIS`、非ドア壁 `GILDED_POST`、C0/C1=NW/NE。I0/I1=`VAULT_WITHER_SKELETON`/`VAULT_VINDICATOR`。 |
| `VAULT_FORGE_LOOT_ALCHEMIST` | 非ドア壁 `SMOKER_WALL`、SE `SEALED_LAVA`、C0/C1=NW/NE。I0/I1=`VAULT_PIGLIN_BRUTE`/`VAULT_WITHER_SKELETON`。 |
| `VAULT_FORGE_LOOT_ROYAL_GUARD` | SE `ROYAL_DAIS`、2 面 `IRON_SCREEN`。I0=`ELITE_VAULT_KNIGHT`、I1=`VAULT_WITHER_SKELETON`、I2=`VAULT_VINDICATOR`。 |
| `VAULT_FORGE_LOOT_DEEPCORE_GUARD` | SE `SEALED_MAGMA`、非ドア壁 `FURNACE_WALL`。I0=`ELITE_FORGE_CHAMPION`、I1=`VAULT_PIGLIN_BRUTE`、I2=`VAULT_VINDICATOR`。 |

### 選択テーマと spawn group

```text
floorCount >= 2 について:
floor == 0              -> FACILITY    (1F)
floor == floorCount - 1 -> VAULT_FORGE (2F/3F/4F の最上階)
otherwise               -> ARCHIVE     (2F または 2F/3F)
```

- FACILITY の通常 mob group は `GUARD_ZOMBIE,MINER_SKELETON,CAVE_SPIDER`。slot index での実体は §5.2 の配置表。
- ARCHIVE の通常 mob group は `HUSK,STRAY,PILLAGER`。
- VAULT_FORGE の通常 mob group は `WITHER_SKELETON,VINDICATOR,PIGLIN_BRUTE`。
- `floorCount=1` の legacy 経路は 36 種を使わず従来通り。P5 で不用意に入口／出口を Vault 化しない。

---

## 3. 換金お宝特化・4 ティア戦利品表

### 3.1 共通ロール規則

- 単価は設計書 §2.3 に列挙された **oracle-base.csv 転記値**。ゲーム内アイテムに価格・名前・Lore・耐久・エンチャント・カスタムモデルを付加しない。
- `rolls = minRolls + Random.nextInt(maxRolls-minRolls+1)`。各 roll は独立に整数累積 weight で 1 アイテムを選び、`amount = minAmount + nextInt(maxAmount-minAmount+1)`。
- 実装の再現性は `lootSeed(seed,cell,chestIndex)` を SplitMix64 等で混合した **chest 専用 Random** と、厳密な下表の行順で保証する。HashMap/並列完了順で Random を進めない。
- 個数は uniform、金額期待値は下式。個数だけ切り上げ／切り捨てしない。
  - `E(amount)=(min+max)/2`
  - `E(roll)=Σ(weight*unitPrice*E(amount))/Σweight`
  - `E(chest)=E(roll)*(minRolls+maxRolls)/2`
- checkout 時は `Material` と `amount` のみを保持し、chest の決定論的 slot へ配置。LootTable は使わない。全行とも最大個数が vanilla stack 上限内。
- 単価表と実装値の不一致は単体テストで fail にする。`rolls-multiplier` は乗算後に `Math.round(totalRoll)`、ティアごと最低 1、回数 32 上限などの別仕様を勝手に追加しない（設定 1.0 が標準）。

### 3.2 TIER_1_FACILITY（5..7 rolls、weight 合計 129）

| Material | weight | amount | oracle 単価 | 1 個当たり期待単価に対する個数期待 |
|---|---:|---:|---:|---:|
| COPPER_INGOT | 18 | 24..48 | 3 | 36 |
| REDSTONE | 18 | 32..64 | 3 | 48 |
| LAPIS_LAZULI | 16 | 24..48 | 4 | 36 |
| GLOWSTONE_DUST | 14 | 16..32 | 4 | 24 |
| QUARTZ | 12 | 16..32 | 6 | 24 |
| RAW_IRON | 10 | 12..24 | 8 | 18 |
| IRON_INGOT | 10 | 8..16 | 10 | 12 |
| AMETHYST_SHARD | 8 | 8..16 | 10 | 12 |
| RAW_GOLD | 6 | 6..12 | 20 | 9 |
| GOLD_INGOT | 5 | 4..8 | 25 | 6 |
| REDSTONE_BLOCK | 4 | 4..8 | 32.4 | 6 |
| AMETHYST_BLOCK | 4 | 3..6 | 40 | 4.5 |
| PRISMARINE_CRYSTALS | 4 | 4..8 | 40 | 6 |

- 重み付き金額の分子 `Σ(w*unit*Eamount)=17,799.6`
- **E(roll)=137.981395、E(chest)=827.888372**（平均 6 rolls）

### 3.3 TIER_2_ARCHIVE（5..7 rolls、weight 合計 107）

| Material | weight | amount | oracle 単価 | E(amount) |
|---|---:|---:|---:|---:|
| GOLD_INGOT | 14 | 8..16 | 25 | 12 |
| AMETHYST_BLOCK | 12 | 4..8 | 40 | 6 |
| PRISMARINE_CRYSTALS | 12 | 4..8 | 40 | 6 |
| EMERALD | 10 | 3..6 | 80 | 4.5 |
| RAW_IRON_BLOCK | 8 | 1..3 | 86.4 | 2 |
| ANGLER_POTTERY_SHERD | 7 | 1..2 | 100 | 1.5 |
| IRON_BLOCK | 8 | 1..3 | 108 | 2 |
| ENDER_PEARL | 8 | 1..3 | 125 | 2 |
| RAW_GOLD_BLOCK | 6 | 1..2 | 216 | 1.5 |
| NAUTILUS_SHELL | 4 | 1..2 | 250 | 1.5 |
| BLAZE_ROD | 6 | 1..2 | 250 | 1.5 |
| GOLDEN_APPLE | 4 | 1..2 | 250 | 1.5 |
| GOLD_BLOCK | 5 | 1..2 | 270 | 1.5 |
| DIAMOND | 3 | 1..2 | 375 | 1.5 |

- 重み付き金額の分子 `30,626.9`
- **E(roll)=286.232710、E(chest)=1,717.396262**（平均 6 rolls）

### 3.4 TIER_3_VAULT（4..6 rolls、weight 合計 87）

| Material | weight | amount | oracle 単価 | E(amount) |
|---|---:|---:|---:|---:|
| EMERALD | 12 | 4..8 | 80 | 6 |
| IRON_BLOCK | 10 | 2..4 | 108 | 3 |
| NAUTILUS_SHELL | 8 | 1..3 | 250 | 2 |
| GOLDEN_APPLE | 8 | 1..3 | 250 | 2 |
| GOLD_BLOCK | 10 | 1..3 | 270 | 2 |
| DIAMOND | 10 | 1..3 | 375 | 2 |
| ECHO_SHARD | 7 | 1..2 | 625 | 1.5 |
| GHAST_TEAR | 7 | 1..2 | 625 | 1.5 |
| EMERALD_BLOCK | 6 | 1..2 | 864 | 1.5 |
| HEART_OF_THE_SEA | 4 | 1..1 | 1,250 | 1 |
| ANCIENT_DEBRIS | 3 | 1..1 | 2,400 | 1 |
| NETHERITE_SCRAP | 2 | 1..1 | 2,500 | 1 |

- 重み付き金額の分子 `68,001.0`
- **E(roll)=781.620690、E(chest)=3,908.103448**（平均 5 rolls）

### 3.5 TIER_4_ELITE_VAULT（4..6 rolls、weight 合計 76）

| Material | weight | amount | oracle 単価 | E(amount) |
|---|---:|---:|---:|---:|
| DIAMOND | 14 | 2..4 | 375 | 3 |
| ECHO_SHARD | 12 | 1..3 | 625 | 2 |
| TOTEM_OF_UNDYING | 8 | 1..1 | 625 | 1 |
| EMERALD_BLOCK | 10 | 1..3 | 864 | 2 |
| HEART_OF_THE_SEA | 8 | 1..2 | 1,250 | 1.5 |
| ANCIENT_DEBRIS | 6 | 1..2 | 2,400 | 1.5 |
| NETHERITE_SCRAP | 6 | 1..2 | 2,500 | 1.5 |
| DIAMOND_BLOCK | 5 | 1..1 | 4,050 | 1 |
| ENCHANTED_GOLDEN_APPLE | 4 | 1..1 | 5,000 | 1 |
| NETHER_STAR | 2 | 1..1 | 6,250 | 1 |
| NETHERITE_INGOT | 1 | 1..1 | 10,000 | 1（jackpot、1/76 weighted roll） |

- 重み付き金額の分子 `174,880.0`
- **E(roll)=2,301.052632、E(chest)=11,505.263158**（平均 5 rolls）

### 3.6 3 階層リファレンスラン期待総額

実ランは maze の LOOT 数と template 選択でチェスト数が変わるため、実計算は **常に**次式とする。

```text
runExpected = 827.888372*N_T1 + 1,717.396262*N_T2
            + 3,908.103448*N_T3 + 11,505.263158*N_T4
```

比較可能な基準として、各階 4 LOOT 室を次の固定構成としたリファレンスランを定義する（全 seed の保証値・平均値と誤表示しない）。

| floor / 構成 | チェスト数 | 期待金額 |
|---|---:|---:|
| 1F: FACILITY_LOOT_STORAGE×2＋PARTS_CAGE×1＋OFFICE_CACHE×1 | T1×8 | 6,623.11 |
| 2F: ARCHIVE の LOOT 4 template を各 1 | T2×8 | 13,739.17 |
| 3F 通常: BULLION×1＋ALCHEMIST×1 | T3×4 | 15,632.41 |
| 3F Elite: ROYAL_GUARD×1＋DEEPCORE_GUARD×1 | T4×4 | 46,021.05 |
| **合計: 12 LOOT 室・24 chest** | **T1×8/T2×8/T3×4/T4×4** | **82,015.74** |

---

## 4. Mob 討伐ドロップ（全て現行 runId の `raid_loot` タグ付き）

死亡時の vanilla drops と経験値を 0 にしてから、下表だけを独立ロールする。「100%」は **確定 1 エントリ**、「n..m%」ではなく確率をそのままパーセントで指定する。各エントリの amount は本節でも一様整数。独立乱数の行順は表順固定。

| Archetype | 確定ドロップ | 追加独立ドロップ |
|---|---|---|
| `FACILITY_GUARD_ZOMBIE` | RAW_IRON×1（100%） | IRON_INGOT×1（25%） |
| `FACILITY_MINER_SKELETON` | REDSTONE×2（100%） | QUARTZ×1（35%） |
| `FACILITY_CAVE_SPIDER` | GLOWSTONE_DUST×1（100%） | PRISMARINE_CRYSTALS×1（10%） |
| `ARCHIVE_HUSK` | GOLD_INGOT×1（100%） | EMERALD×1（20%） |
| `ARCHIVE_STRAY` | LAPIS_LAZULI×2（100%） | ENDER_PEARL×1（20%） |
| `ARCHIVE_PILLAGER` | EMERALD×1（100%） | GOLD_BLOCK×1（10%） |
| `VAULT_WITHER_SKELETON` | GOLD_BLOCK×1（100%） | DIAMOND×1（20%） |
| `VAULT_VINDICATOR` | GOLD_INGOT×2（100%） | EMERALD×1（30%） |
| `VAULT_PIGLIN_BRUTE` | RAW_GOLD_BLOCK×1（100%） | NETHERITE_SCRAP×1（2%） |
| `ELITE_VAULT_KNIGHT` | DIAMOND×2（100%） | ECHO_SHARD×1（50%）、NETHER_STAR×1（3%） |
| `ELITE_FORGE_CHAMPION` | ANCIENT_DEBRIS×1（100%） | NETHERITE_SCRAP×1（25%）、NETHERITE_INGOT×1（0.5%） |

- 0.5% は `nextInt(10_000)<50`、3%/2% 等も百分率では精度を失わない `nextInt(10_000)` で判定。
- 装備・矢・Ominous Bottle 等の vanilla 追加物、経験値オーブは出さない。
- 死亡エンティティの PDC runId が `runService.activeRunId()` に一致する時だけ換金品を生成。古いモブ／`/raid test`／終了後は払い出し 0。
- ドロップ生成直前に `RaidLootTag.mark(stack,activeRunId)`。地面へ出た瞬間にも現行 run を再検査する。runId=null/blank を `orphan` で誤換金可能にしない。

---

## 5. 階層別 Mob archetype 11 種と配置上限

### 5.1 確定 archetype 表

`MaxHP` は `Attribute.MAX_HEALTH` と現在 HP、`AttackDamage` は `Attribute.ATTACK_DAMAGE` の base 値。弓・弩の弾丸と Mob 効果は EntityType の通常挙動を使い、base を近接武器で二重加算しない。武器の Attribute modifier は raid 専用 ItemMeta で除いて表の base を再現し、武器防具の全 dropChance を `0.0f` にする。

| ID | 日本語名 | EntityType | MaxHP | AttackDamage | 防具 / 武器 | 固有設定 |
|---|---|---|---:|---:|---|---|
| `FACILITY_GUARD_ZOMBIE` | 警備ゾンビ | ZOMBIE | 20 | 4 | CHAINMAIL_HELMET、LEATHER_CHESTPLATE、LEATHER_BOOTS / IRON_SWORD | 非 baby、日光燃焼防止 |
| `FACILITY_MINER_SKELETON` | 坑道スケルトン | SKELETON | 18 | 3 | CHAINMAIL_HELMET、LEATHER_LEGGINGS / BOW | 日光燃焼防止、友好射撃の保護は §5.2 |
| `FACILITY_CAVE_SPIDER` | 施設ケーブスパイダー | CAVE_SPIDER | 14 | 3 | なし | 毒は通常、蜘蛛の巣は生成させない |
| `ARCHIVE_HUSK` | 書庫ハスク | HUSK | 32 | 6 | IRON_HELMET、CHAINMAIL_CHESTPLATE / IRON_SWORD | 非 baby、通常の空腹効果のみ |
| `ARCHIVE_STRAY` | 地下墓所ストレイ | STRAY | 28 | 4 | CHAINMAIL_HELMET、IRON_CHESTPLATE / BOW | 鈍化矢は許すが矢を地面に残さない、燃焼防止 |
| `ARCHIVE_PILLAGER` | 巡回ピリジャー | PILLAGER | 30 | 5 | IRON_HELMET、CHAINMAIL_LEGGINGS / CROSSBOW | patrol leader=false、raid 参加=false |
| `VAULT_WITHER_SKELETON` | 金庫ウィザースケルトン | WITHER_SKELETON | 50 | 9 | IRON_HELMET、NETHERITE_CHESTPLATE / NETHERITE_SWORD | Wither 効果は通常、地形破壊なし |
| `VAULT_VINDICATOR` | 溶岩鍛冶ヴィンディケーター | VINDICATOR | 46 | 10 | IRON_HELMET、DIAMOND_CHESTPLATE / IRON_AXE | Johnny 設定禁止、patrol leader=false、raid 参加=false |
| `VAULT_PIGLIN_BRUTE` | 深層ピグリンブルート | PIGLIN_BRUTE | 60 | 11 | GOLDEN_HELMET、NETHERITE_CHESTPLATE / GOLDEN_AXE | `setImmuneToZombification(true)`、金装備への誘導はさせない |
| `ELITE_VAULT_KNIGHT` | 金庫守護騎士 | WITHER_SKELETON | 100 | 14 | NETHERITE 全装備 / NETHERITE_SWORD | エリート専用 tag、撃破 drop は §4 |
| `ELITE_FORGE_CHAMPION` | 炉心巨兵チャンピオン | PIGLIN_BRUTE | 120 | 16 | NETHERITE 全装備 / NETHERITE_AXE | `setImmuneToZombification(true)`、エリート専用 tag |

全 11 種の必須設定（例外なし）:

1. `world.spawn(..., CreatureSpawnEvent.SpawnReason.CUSTOM)` をメインスレッドで実行。
2. `setCanPickupItems(false)`（Mob API）、`setPersistent(false)`、`setRemoveWhenFarAway(false)`、頭/胸/脚/靴/主手/副手の dropChance 全て `0.0f`。
3. scoreboard tag `fugu_raid_mob`、PDC `fugu_raid:raid_mob_run_id=<runId>`、`fugu_raid:raid_mob_archetype=<ID>`。PDC 無しの Mob は自分の戦利品・掃除対象へ推測で昇格させない。
4. Undead は日光防止 helmet に加え `EntityCombustEvent` で lava/fire を理由としない日光燃焼を遮断。Piglin 系は spawn 直後から zombification 無効。
5. Raider は `setPatrolLeader(false)`、`setCanJoinRaid(false)`。patrol/spawn 用 effect と vanilla drop を切り、Bad Omen の源を作らない。
6. Creeper/Ghast/Enderman/Wither/分裂 Slime・MagmaCube は使わない。TNT、召喚、ブロック採取、爆発能力を追加しない。
7. 投射物は発射元 runId を PDC に保持。自分のレイド Mob 同士の矢・弩ダメージは cancel して infight を防ぐ。ブロック着弾・hit 後の Arrow/AbstractArrow と、終了時の Projectile/AreaEffectCloud/ExperienceOrb を除去する。

### 5.2 部屋別配置と `max-per-floor:12`

| theme | CORRIDOR slot 0 | JUNCTION slot 0..2 | 通常 LOOT | Elite LOOT |
|---|---|---|---|---|
| FACILITY | GUARD_ZOMBIE / MINER_SKELETON / GUARD_ZOMBIE（template #4/#5/#6） | index 0=GUARD_ZOMBIE、1=MINER_SKELETON、2=CAVE_SPIDER | index 0=GUARD_ZOMBIE、1=MINER_SKELETON | なし |
| ARCHIVE | HUSK / STRAY / HUSK（#15/#16/#17） | index 0=HUSK、1=STRAY、2=PILLAGER | index 0=HUSK、1=STRAY | なし |
| VAULT_FORGE | WITHER_SKELETON / VINDICATOR / PIGLIN_BRUTE（#27/#28/#29） | index 0=WITHER_SKELETON、1=VINDICATOR、2=PIGLIN_BRUTE | 各 template の §2 固定行 | §2 固定、slot 0 のみ ELITE |

- 1 部屋 0..3 体。安全地帯は厳密に 0 体。Elite は 1 部屋最大 1、2 種の elite LOOT が同階にあっても最大 2。
- フロア上限は二段階で適用する。まず選択済み TIER_4 部屋の **必須 elite slot 0 だけ**を `(cell.z,cell.x)` 順に確保（最大 2）。次に、その他の planned specs を `(cell.floor,cell.z,cell.x,mobSlotIndex)` にソートし、確保済みを除いて空きへ順に入れ、合計 **12 体だけ** spawn。13 体目以降は spec も残さず deterministic に切り詰める。通常枠だけが落ちることはあっても、TIER_4 部屋の必須 elite が枠不足で消えることはない。
- 実際の走行中に補充・再抽選しない。`alive` が減っても cap 内で追スポーンしない。
- `/raid start` のみ spawn。`/raid test` は `spawn-in-test:false` なら planned のみで 0。ログ `/raid status` は planned と alive を分ける。
- 安全 room の内部・stub を含む安全体積へは敵対 Mob を侵入させない。AI target が安全室内のプレイヤーを選ばない／誤って入った raid Mob は主スレッドで最寄りの自室 I へ戻すか除去する。初期配置は全て §1.3 の I のみ。
- build 開始、READY、run 開始、run 終了、shutdown で自分の raid tag を持つ Mob を除去。死亡・切断・タイムアウト経路でも同じ終了処理を必ず 1 回以上呼び、二重払い出しは起こさない。プレイヤー自前の self-drop は recovery 完了まで削除しない。

---

## 6. Hydrogen 実装完了チェック

1. template ID が **ちょうど 36**、重複 0、theme/type/tier/chest/mob/elite の内訳が §2 と完全一致。
2. **全 36 × W,D=8..25 の全組 × 接続 16 通り**で、P0 通行・ドア stub、C 直上 AIR、C/I 連結、I の ly=0 固体/ly=1..3 AIR、安全地帯 0 mob、座標重複 0 を検査。
3. worker=1/4、同 seed で BlockData spec・順序・chest/mob spec が byte 等価。別 seed の template 選択が共有 Random 状態に依存しない。
4. 全 blockDataSpec を Paper 26.2 のメインスレッドで preflight parse。階段の向き/half、slab type、lantern hanging、furnace facing/lit、barrel facing/open、chain axis を個別検証。
5. 4 tier の roll 回数・weight 行順・amount・seed 再現と、抽出 clear 後の全 Material が `isSimilar(new ItemStack(material))`。`/shop sell`、trader、FuguBags への post-extract live 互換を確認。
6. `max-per-floor=12`、安全室 0、test 0、装備 pickup/drop 無し、Piglin/Pillager 安全、friendly fire 無し、終了後の Mob・Projectile・経験値・raid loot 0 を確認。
7. 編集数は cell あたり従来の `S*S*6` を超えず、既存 257 単体テストと P2/P3/P4 ライブ試験を非退行で通す。
