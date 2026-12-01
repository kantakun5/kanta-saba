# B-130 P3 設計メモ — 2〜4階層・水平分離（X+256）・部屋ごとサイズ可変（8〜25）

作成: 2026-11-29（改訂 v2: Kimiパトロール P1-01〜03 / P2-01〜07 反映）  
親計画書: [B-130-MODULAR-RAID.md](B-130-MODULAR-RAID.md)  
前提: [B-130-P2-DESIGN.md](B-130-P2-DESIGN.md)（P2 CLOSED、並列合成・バッチ配置・隔離基盤を継承）  
状態: **CLOSED（2026-11-29、パトロール Round 2 P0/P1=0、Gradle 128/128 PASS、実機ライブ 2 回連続 PASS・スクショ 5 枚証拠取得済み）**

---

## 1. ユーザー確定事項（2026-11-29）

- **階層数**: 既定 **3 階層**（config で **2〜4** に変更可）。**1F に入口、最上階（例: 3F）に出口**、各階を日照センサーで上下接続。
- **階層分離**: **水平分離（各階 X + 256 ブロック隔離）**。
  - **保証対象（空間的分離）**: 隣接階モジュール間のボイド距離を `minGap = max(128, serverViewDistance * 16 + 16)` 以上（既定 view-distance=10 で 176 ブロック以上、既定 3×4 では 181 ブロック）に保ち、隣接階同士の視界・名札・通常音・直接エンティティ接触を空間的に遮断する。
  - **既知制限（非対象）**: Bukkit のチャンク読み込み・配信単位の完全隔離（全階チャンクは事前ロード対象。将来クロスフロア音や広域スキルを追加する際は floor/距離フィルタを別途実装する）。
- **サイズ可変**: **部屋ごとに 8〜25 で可変**（通路 8〜12、昇降室 10〜14、戦利品 10〜15、入口/出口 14〜18、分岐/大部屋 16〜25）。隣接セル間は 3×3 接続廊下でシームレス連結。
- **内法高さ**: **内法 4 で確定**（床 `Y=63`、内法 `Y=64..67`、天井 `Y=68` の計 6 ブロック。`RaidConfig.interiorHeight()` は P3 では常に `4` を返す）。

### 非ゴール（P3では触らない）

- レイドループ・抽出タイマー・死亡ロスト・支給装備・Bags / Auction / DeathKeep 接続（P4）
- 30+種の見た目テンプレート・戦利品表の本格調整・文言表作成（P5 / デザイン領域）
- サーバー完全再起動を跨ぐ `dirtyRegions` 永続化（`fugu_raid` は `autoSave=false` 運用。再起動を跨ぐ旧階消去は P3 既知制限として非対象）
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、playit、秘密ファイル、プレイヤーDB

---

## 2. 座標系・水平分離・ワールドボーダー設計（P1-02 / P1-03 / P2-06）

### 2.1 単一座標変換口（`RaidCoordinates` 純 Java ユーティリティ）

合成・テレポート・ワールドスポーン・エレベーター・マップ出力・テストのすべてが `RaidCoordinates` を共通利用する:

- `cellStride = effectiveMaxRoomSize`（既定 `25`）
- `floorSpanX = width * cellStride`（既定 `3 * 25 = 75`）、`floorSpanZ = depth * cellStride`（既定 `4 * 25 = 100`）
- 実効水平分離ピッチ `effectiveFloorSeparationX(configuredSepX, floorSpanX, viewDistanceChunks)`:
  - `minGap = Math.max(128, Math.max(2, viewDistanceChunks) * 16 + 16)`
  - `minSep = floorSpanX + minGap`（既定 3×4・viewDistance=10 なら `75 + 176 = 251 <= 256` のため既定 256 を維持、`width=8, maxSize=25` なら `200 + 176 = 376` へ自動引き上げしてログ出力）
  - 上限 `maxSep = Math.max(1024, minSep + 64)`
- `slotOriginX(floor, cellX, cellStride, floorSeparationX) = floor * floorSeparationX + cellX * cellStride`
- `slotOriginZ(cellZ, cellStride) = cellZ * cellStride`
- `cellCenterX(cell, cellStride, floorSeparationX) = slotOriginX(...) + cellStride / 2 + 0.5`
- `cellCenterZ(cell, cellStride) = slotOriginZ(...) + cellStride / 2 + 0.5`
- `playerFeetY(floorY) = floorY + 2.0`
- `detectorX/Y/Z`: `(slotOriginX + cellStride / 2, floorY + 1, slotOriginZ + cellStride / 2)`（エレベーター着地 feet Y は常に `detectorY + 1.0` の一箇所で変換）
- `RaidWorldService` は成功した `BuildHandle` の `builtCellStride` / `builtFloorSeparationX` / `builtFloorY` を保存し、完了後の入口・出口・スポーン・マップ座標はすべて成功世代のスナップショット値を用いる。

### 2.2 動的ワールドボーダー（inclusive 厳密計算・P2-06）

- `RaidCoordinates.worldBorderFor(List<RaidBuildBounds> regions)`:
  - 全領域の最小/最大 `(minX..maxX, minZ..maxZ)` から、ブロック外縁ベースで算出:
    - `spanX = maxX - minX + 1`、`spanZ = maxZ - minZ + 1`
    - `centerX = (minX + maxX + 1) / 2.0`、`centerZ = (minZ + maxZ + 1) / 2.0`
    - `size = Math.max(512.0, Math.max(spanX, spanZ) + 128.0)`
- 新規・既存ワールド双方で、退避成功・在場ゼロ確認後の最初のブロック書込前、および完了確定時に `world.getWorldBorder()` へ適用する。

### 2.3 階層別スパースクリア領域と履歴不変条件（P1-01 / P2-01 / P2-02）

- `RaidBuildPlan` はすべて `List.copyOf` 済みの不変リストとして以下を保持:
  - `moduleRegions`: 今回生成する各階のモジュール領域（`floorCount` 件）
  - `floorClearRegions`: 今回生成する各階の P1 等価クリア領域（外周±4・上下 `-4/+5`、ワールド高さクランプ、`floorCount` 件）
  - `clearRegions`: `floorClearRegions` と `previousRegions` を重複排除して結合した今回走査対象領域リスト
- **P1-01 解消（旧階マージン残存防止）**:
  - `dirtyRegions` は `volatile List<RaidBuildBounds>` の不変リストとしてのみ置換する（スレッド安全・`ConcurrentModificationException` 不可）。
  - `PLACING` 開始時に `dirtyRegions = plan.clearRegions()` へ拡張（失敗・キャンセル時は縮小せず維持）。
  - **成功完了時は `dirtyRegions = plan.floorClearRegions()` を保持**する（`moduleRegions` だけへ縮めない）。これにより、4階層→2階層へ縮小した次回生成でも旧 3F/4F のモジュール本体＋外周±4・上下マージンがすべて `previousRegions` 経由で完全クリアされ、縮小完了後は新 2 階層分の `floorClearRegions` へクリーンに収束する。
- チャンク事前ロード（`world.getChunkAtAsync`）は `clearRegions` 内の重複排除済みチャンクキーのみを対象とし、階間ボイドチャンクはロードしない。全個別 `chunkFutures` を `BuildHandle` が所有しキャンセル時にすべて `cancel(true)` する。

---

## 3. 部屋ごとサイズ可変（8〜25）とシームレス連結ジオメトリ

### 3.1 部屋サイズ決定（`RaidRoomSize` record `(int width, int depth)`）

- `RaidLayoutGenerator` がシードから各セルの `RaidRoomSize(roomW, roomD)` を決定論的に算出（`[minRoomSize, maxRoomSize]` クランプ）:
  - `CORRIDOR`: `8..12`
  - `ELEVATOR`: `10..14`（全箇所で統一）
  - `LOOT`: `10..15`
  - `ENTRANCE` / `EXIT`: `14..18`
  - `JUNCTION`: `16..25`
- `RaidConfig` の設定正規化順（P2-05）:
  - `raid.module.min-size` / `raid.module.max-size` が両方未設定時のみ旧 `raid.module.size` を両者のデフォルトへフォールバック。それ以外は `min-size`（既定 8）と `max-size`（既定 25）をそれぞれ `8..25` にクランプし、`min > max` なら `max = min` へ正規化。
  - `interior-height` は P3 で `4` 固定（`top-floor-y` は水平分離では未使用のレガシーキー）。

### 3.2 スロット内配置と 3×3 接続廊下スタブ

- 各セルのスロット `cellStride × cellStride` 内に中央配置（`rx0=(cellStride-roomW)/2`, `rz0=(cellStride-roomD)/2`, `mid=cellStride/2`）。
- 部屋本体 + 接続方向ごとの幅 5（内法 3×3 AIR、両側壁・まぐさ STONE_BRICKS、床 DEEPSLATE_TILES、天井 POLISHED_DEEPSLATE）廊下スタブ + 照明（四隅＋`roomW>=16 || roomD>=16` で中央天井）+ ギミック（`EXIT`: LODESTONE+SEA_LANTERN、`ELEVATOR`: 床周囲4マス SEA_LANTERN + 中央 DAYLIGHT_DETECTOR、`LOOT`: 部屋内部 `(rx0+2,1,rz0+2)` と `(rx1-2,1,rz1-2)` の 2 チェスト、`lootSeed` に `floor` を混合）。
- **座標一意性定義（P2-07）**: `List<RaidBlockEdit>` 内でワールド座標 `(x, y, z)` は重複ゼロ。`List<RaidChestSpec>` は Phase 2 専用リストであり、Phase 1 の `Material.AIR` プレースホルダ座標と意図的に対応する。

---

## 4. マルチフロアレイアウトと方向付きエレベーター（P2-03）

- `RaidCell(int floor, int x, int z)`（2引数互換 `RaidCell(x, z)` -> `floor=0`）と `RaidModuleType.ELEVATOR`。
- 各階独立の全域木＋ループ（`LOOP_CHANCE=0.18`）。`floorCount >= 2` では `(0,0)` と `(width-1, depth-1)` 以外から決定論的に 1 昇降シャフト `(ex, ez)` を選び全階に配置。`ENTRANCE=(0,0,0)`、`EXIT=(floorCount-1, width-1, depth-1)`。全階合計で `LOOT` 0 件を禁止（必要時 1 セル昇格）。
- 純 Java `RaidElevatorGraph`: `FloorTarget(int x, int y, int z, int targetFloor)` は **detector のブロック座標**を保持。プレイヤー feet への変換は `RaidElevatorService` 側の `target.y() + 1.0` の一箇所のみ。
- メインスレッド確定順: `退避成功・在場ゼロ確認 → elevator.clear() → ワールドボーダー適用 → PLACING → バッチ配置 → elevatorLinks 全登録 → ワールドボーダー再適用 → READY → 自動転送`。
- `RaidElevatorService` は `PLACING` 中を拒否し、転送直前に着地先の detector と頭上 2 マス通行可能性を確認した上で、`RaidWorldService` 共通の内部テレポート（`internalTeleportAllow` + `fallDistance=0`）経由で移動する。

---

## 5. バッチ配置の停止条件（スキャン vs 実書込分離・P2-04）

- `scansThisTick`: すべての `applyBlock` 呼び出し（変更・スキップ問わず）ごとに `+1`。
- `writesThisTick`: `applyBlock == true` のとき `+1`、および `applyChest` 成功ごとに `+1`。
- 続行条件: `scansThisTick < maxScansPerTick && writesThisTick < maxBlocksPerTick`（`maxScansPerTick = maxBlocksPerTick * 8`、オーバーフロー安全）。tick 開始時（`scansThisTick == 0 && writesThisTick == 0`）は必ず最低 1 操作前進する。
- 時間予算（既定 `3.0ms/tick`）は 2 操作目以降、ブロック・チェストともに毎操作前に `nanoClock` で判定し、単一操作による超過は `overBudgetTicks` と `maxTickMs` に記録する。
- 完了時は `blocksChanged + blocksSkipped == plan.edits().size()` かつ `chestsPlaced == plan.chests().size()` を満たす（1〜3 秒は性能目標であり、正しさの合否条件にはしない）。

---

## 6. コマンド・ログ契約（P2-07 明確化）

- サーバー完了ログ（1行）:

    Raid P3 built gen=<id> seed=<seed> floors=<f> modules=<m> workers=<w> worldPrepareMs=<ms> layoutMs=<ms> synthMs=<ms> batchMs=<ms> totalMs=<ms> ticks=<t> maxTickMs=<0.00> avgTickMs=<0.00> budgetMs=<0.00> overBudgetTicks=<o> edits=<e> changed=<c> skipped=<s> chests=<ch> elevators=<el>

  ※ `elevators=<el>` は登録済みエレベーター**センサーパッド数**（3階層1シャフトなら `3`）。
- `/raid test [seed]`: 待機通知 → 完了時 `§aレイドP3へ移動しました。seed=<seed> floors=<f> modules=<m>`
- `/raid rebuild [seed]`: 開始 `§eレイドP3の再生成を開始しました。seed=<seed>` → 完了 `§aレイドP3の再生成が完了しました。seed=<seed> floors=<f> ticks=<t> maxTickMs=<0.00>`
- `/raid status`: `world=... loaded=... built=... state=... buildingSeed=... seed=... floors=... modules=... chests=... elevators=... players=... entrance=0:0,0 exit=<top>:<w-1>,<d-1> sizeRange=<min>-<max> floorSepX=<sep> ticks=... synthMs=... batchMs=... maxTickMs=... budgetMs=... overBudgetTicks=... workers=...`
- `/raid map [floor]`: 引数省略時は全階。指定時は **1-based 階数（`1..floorCount`）** を受け付け、非数値または範囲外は `§e階層は 1〜<floorCount> の数字で指定` を返して拒否。ヘッダ `seed=<seed> floors=<f> modules=<m> floorSepX=<sep> sizeRange=<min>-<max>`、セル `floor=<f> cell=<x>,<z> type=<TYPE> size=<w>x<d> links=<...>`、昇降 `elevator=<x>,<y>,<z> floor=<f> up=<true|false> down=<true|false>`、チェスト `chest=<x>,<y>,<z> floor=<f>`。
- `/raid metrics`: 生成中は `metrics=building gen=<id> seed=<seed>`、完了後は `RaidBuildMetrics.toLogLine()`。

---

## 7. 受け入れ条件

1. Kimi パトロール再監査で **P0/P1 が 0 件**。
2. `:fugu-raid:test` 全 PASS（2〜4階層到達性・`RaidCoordinates` 座標変換＆WorldBorder全包含・広幅時の実効分離距離・部屋サイズ8〜25と廊下境界両側一致・`edits`座標重複ゼロ・方向付きエレベーター全経路・4→2階層縮小時の旧階外周/上下クリア・キャンセル/失敗時のdirty保持・スキャン/書込分離バッチ予算・P2退避隔離）。
3. 検証サーバー `C:\Users\12100f\Desktop\26.2` へ `FuguRaid.jar` を反映し、`raidmap-p3-multifloor` が **2回連続 PASS**。
4. スクリーンショット 5 枚（1F入口・1F昇降室・2F部屋・3F出口・戦利品チェスト）が `docs/audits/b130-p3-shots/` に保存され、`docs/audits/B-130-P3-VERIFICATION.md` に対応づけられている。
5. 本番・playit・秘密ファイル・プレイヤーDB 未変更、UAC 操作ゼロ。
