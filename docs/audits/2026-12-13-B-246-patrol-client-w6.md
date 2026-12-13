# B-246 Wave 6 独立コードパトロール監査レポート（`fugu-companion-client` 限定）

- **監査日**: 2026-12-13
- **対象バッチ**: `B-246` Wave 6（`docs/batches/B-246-COOKING-AI-3D-VOXEL-QUALITY.md` §7）
- **対象モジュール・差分**: `fugu-companion-client` のみ（`git diff -- fugu-companion-client/`：`DishVoxelMeshBuilder.java` / `DishPreviewRasterizer.java` / `DishVoxelMeshBuilderTest.java` の 3 ファイル、`+211 / -421`）
- **判定**: **`FAIL`**
- **指摘件数**: **P0 = 0 / P1 = 2 / P2 = 2**

---

## 1. 総合判定サマリ

Wave 6 の基本構造（斜め多面体・`addFrustum`・`spec` 光沢の完全撤廃、3 ボックス／5 ボックスの単体非重複分割、8 ボックス円環壁の単体密着・非重複、全クワッド厳密外向き CCW・有限値、`DishPreviewRasterizer` の 2× SSAA・自動フィット・`outA == 0` ゼロ化、および 907/907 単体テスト鮮度）は良好である。

一方で、IEEE-754 `float` 境界値・3D AABB 交差の厳密検算により、**P1（修正必須）2 件**を検出したため **`FAIL`** とする：

1. **[P1-1] `PARFAIT` の不透明デザート層と半透明ガラス壁の 4 隅貫通交差＋`y=0.310` 同一平面重複**
2. **[P1-2] `addLocalBox` の半幅下限 `0.001f` クランプによる最小サイズ `0.008f`・楕円時のボックス重複（Z ファイティング）および `dome` 上端突出**

---

## 2. 指摘事項詳細

### [P1-1] `PARFAIT` 不透明デザート層（`inner2`/`inner3`）と半透明ガラス壁（`wall1`/`wall2`）の 4 隅交差＋同一平面重複

- **箇所**: `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishVoxelMeshBuilder.java` L468-474
- **原因**: `addVesselWallRing(rIn, rOut)` の 4 隅ブロックは内側に `z ∈ [±m, ±rIn]`、`x ∈ [±(m - 0.55t), ±(rIn + 0.55t)]` へ張り出す（`m = min(0.62*rOut, 0.80*rIn)`）。一方、`addVesselDisc5(r)` の中帯 `mN`/`mS` は `x ∈ [-0.82r, +0.82r], z ∈ [±0.56r, ±0.82r]` まで広がるため、`0.82r > m` となる半径では内層が壁の 4 隅へ貫通する。
- **実測検算（float32）**:
  - `inner3`（`y∈[0.310, 0.360]`, `r=0.235`, 不透明）vs `wall2`（`y∈[0.310, 0.425]`, `rIn=0.25, rOut=0.295`, 半透明 `alpha=160`）：
    - `inner3:mN/mS`：`x∈[-0.1927, +0.1927]`, `z∈[±0.1316, ±0.1927]`
    - `wall2:C(±±)`：`m=0.1829`, `cornerXMin=0.15815`, `cornerXMax=0.27475`, `z∈[±0.1829, ±0.2500]`
    - **交差量（4 隅）**: `Δx = 0.03455`, `Δy = 0.0500`, `Δz = 0.0098`（さらに `y = 0.310` の `-Y` 面が同一平面重複）
  - `inner2`（`y∈[0.280, 0.310]`, `r=0.175`, 不透明）vs `wall1`（`y∈[0.190, 0.310]`, `rIn=0.19, rOut=0.23`, 半透明 `alpha=160`）：
    - `inner2:mN/mS`：`x∈[-0.1435, +0.1435]`, `z∈[±0.0980, ±0.1435]`
    - `wall1:C(±±)`：`m=0.1426`, `cornerXMin=0.1206`, `cornerXMax=0.2120`, `z∈[±0.1426, ±0.1900]`
    - **交差量（4 隅）**: `Δx = 0.0229`, `Δy = 0.0300`, `Δz = 0.0009`（さらに `y = 0.310` の `+Y` 面が同一平面重複）
  - なお `inner1`（`r=0.165`）は `0.82*r = 0.1353 < m = 0.1426` かつ `0.56*r = 0.0924 < 0.1206` で非交差。
- **影響**: 半透明ガラス壁（`alpha=160`）の内側へ不透明デザート層が食い込み、角部の深度クリッピングおよび `y=0.310` 境界の同一平面 Z ファイティングを引き起こす（計画書 §7・監査項目 3 の非交差要件に違反）。
- **修正案**: `inner2` の半径を `0.175f → 0.168f`（`z2=0.13776 < 0.1426`, `z1=0.09408 < 0.1206`）、`inner3` の半径を `0.235f → 0.218f`（`z2=0.17876 < 0.1829`, `z1=0.12208 < 0.15815`）へ縮小する（全 3 層でクリアランス `>= 0.0041` を確保し厳密非交差）。あわせて `DishVoxelMeshBuilderTest` へ `PARFAIT` 不透明×半透明の非交差テストを追加すること。

---

### [P1-2] `addLocalBox` 半幅下限 `0.001f` クランプによる最小サイズ `0.008f`・楕円時のボックス重複（Z ファイティング）および `dome` 上端突出

- **箇所**: `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishVoxelMeshBuilder.java` L708-710, L753-762, L812-818
- **原因**: `addLocalBox` が `hw/hh/hd = Math.max(0.001f, dim / 2f)`（全幅下限 `0.002f`）でボックス寸法を強制膨張させるのに対し、呼び出し元の `addVoxelDiscLayer` と `addDome` は未クランプ寸法を前提に各ボックスの中心座標を配置している。
- **実測検算（float32）**:
  1. **`addVoxelDiscLayer` Z 帯重複（同一平面 `+Y`/`-Y` Z ファイティング）**: `wingZ = radZ * (1 - 0.667) = 0.333 * radZ < 0.002f` すなわち **`radZ < 0.006006f`** で前後キャップの `hd` が `0.001f` へ膨張し、中央ボックス `[-mZ, +mZ]` へ貫通＋同一 `ly`/`height` の天面・底面が共面重複する。
     - **真円 `cone`（尖り・最小 `r=0.008f`）**: 2 段目 `radZ = 0.008 * 0.65 = 0.0052f` → `wingZ = 0.001732f` → 中央と前後キャップが `Δz = 0.000134f` 重複（共面 4 ペア）。
     - **真円 `cone`（切頭・`rTop=0.006f`）**: 3 段目 `radZ = 0.006f` → `wingZ = 0.001998f` → `Δz = 0.000001f` 重複（共面 4 ペア）。
     - **楕円 `disc`/`dome`/`sphere`/`cone`（例: `r=0.008f, w=0.016f, d=0.008f` → `rz=0.004f`、または `r=0.20f, w=0.40f, d=0.01f` → `rz=0.005f`）**: `wingZ = 0.001332f` → `Δz = 0.000334f`（`wingZ` の 25%）重複（各層共面 4 ペア）。
  2. **`addDome` Y 層重複＋上端突出**: `h < 0.009091f`（正規最小値 `h = 0.008f` を含む）のとき、3 段目 `h2 = 0.22 * h = 0.00176f < 0.002f` が `hh = 0.001f` へ膨張する。
     - 2 段目 `L1`：`y ∈ [-0.00040f, +0.00224f]`
     - 3 段目 `L2`：`y ∈ [+0.00212f, +0.00412f]`
     - **`L1` と `L2` が `Δy = 0.00012f` 貫通重複**し、さらに `+h/2 = +0.00400f`（`partHalfExtentY` の上限）を `+0.00012f` 超過する。
- **影響**: 最小サイズ `0.008f` および楕円 `w != d` は `DishVoxelSpec` の正規許可範囲内であり、計画書 §7「100% 重なりゼロ」「Z ファイティング 0」および監査項目 2 に違反する。
- **修正案**: `addLocalBox` の下限を `Math.max(0.0002f, ...)`（`2e-4f`）へ緩和する。全 5 プリミティブの最小寸法（`wingZ/2 = 0.000666f`, `dome h2/2 = 0.00088f`, `cone L2 w/2 = 0.0012f`）を一切クランプせず重複ゼロを保証でき、かつ最小クワッド面積も `(4e-4)^2 = 1.6e-7 >> 1e-9` で非退化・CCW 判定も完全に安全。

---

### [P2-1] `RAMEN`/`SKILLET`/`DONABE`/`CAULDRON` 液面ディスクと円環壁 4 隅の内部 3D 交差

- **箇所**: `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishVoxelMeshBuilder.java` L417-418, L423-424, L435-436, L454-455
- **事実（float32 検算）**:
  - `RAMEN`: `rim(rIn=0.38, rOut=0.45)` 4 隅 × `soup(r=0.38)` 中帯 `mN/mS` → `Δx=0.0711, Δy=0.005, Δz=0.0326`（`-Y` 面 `y=0.320` 共面）
  - `SKILLET`: `rim(rIn=0.36, rOut=0.425)` 4 隅 × `sauce(r=0.36)` 中帯 → `Δx=0.06745, Δy=0.005, Δz=0.0317`（`-Y` 面 `y=0.130` 共面）
  - `DONABE`: `rim(rIn=0.37, rOut=0.44)` 4 隅 × `broth(r=0.37)` 中帯 → `Δx=0.0691, Δy=0.005, Δz=0.0306`（`-Y` 面 `y=0.270` 共面）
  - `CAULDRON`: `rim(rIn=0.39, rOut=0.46)` 4 隅 × `stew(r=0.39)` 中帯 → `Δx=0.0731, Δy=0.005, Δz=0.0346`（`-Y` 面 `y=0.390` 共面）
- **評価**: いずれも不透明であり、共面となる `-Y` 面は直下の広い器本体（`r = 0.41〜0.44`）により外部から完全遮蔽され、可視の `+Y` 液面は `rim` 天面より `0.020〜0.030` 低いため可視の Z ファイティングは生じない。一方、厳密なボックス非交差（`PARFAIT` と同根の `0.82*rIn > m` 構造）は満たしていないため P2 として記録する（液面をリム壁内形へ合わせるか、液面直上 `yBottom + 0.005` からリム壁を立ち上げる等は将来改善候補）。

---

### [P2-2] `addPart` と `addCone` の `rTop` 閾値不整合による極端な楕円切頭円錐の尖り縮退

- **箇所**: `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishVoxelMeshBuilder.java` L622-623, L783
- **事実**: `addPart` は `part.rTop() <= 0.005f ? 0f : Math.max(0.004f, part.rTop() * scaleX/Z)` を渡すが、`addCone` 側が `if (rTopX <= 0.004f || rTopZ <= 0.004f)` と判定している。そのため `rTop > 0.005f`（切頭円錐指定）であっても楕円比により `rTop * scaleX/Z <= 0.004f`（例: `w=0.40, d=0.01, rTop=0.10` → `rTopZ=0.004f`、または `w=0.016, d=0.008, rTop=0.006`）となると、切頭円錐（54 quads）ではなく尖り円錐（42 quads）へ縮退する。
- **修正案**: `addCone` L783 を `if (rTopX <= 0f || rTopZ <= 0f)` とすれば `addPart` の `0.005f` 判定と完全一致する。

---

## 3. 項目別監査チェック結果

### 監査項目 1: `git diff` と計画書 §7 照合
- 変更ファイルは `DishVoxelMeshBuilder.java` / `DishPreviewRasterizer.java` / `DishVoxelMeshBuilderTest.java` の 3 本のみでスコープ厳守。
- `SEGMENTS`/`addFrustum`/`addInnerWall`/`addRing`/`addCapFan`/`emitRotatedQuad`/`emitRotatedTri` は完全削除され、全ジオメトリが `addLocalBox` 経由の直方体ボクセルへ統一済み。
- **不整合**: §7「100% 重なりゼロ」「Z ファイティング 0」「中空半透明ガラス壁越しに不透明デザート層が透ける構造」に対し P1-1 / P1-2 が残存。

### 監査項目 2: 全 5 食材プリミティブ検算
| プリミティブ | クワッド数 | 通常サイズ（楕円・逆テーパー・3軸回転含む） | 最小 `0.008f` / 極小楕円境界 | 厳密外向き CCW・有限値・ゼロ除算 |
|---|---:|---|---|---|
| `box` | 6 | 重複 0・隙間 0・非退化 OK | OK | OK |
| `disc` | 18 | 重複 0・隙間 0・非退化 OK | **NG (P1-2)**: `rz < 0.006006f` で Z 帯重複・共面 Z ファイティング | OK |
| `dome` | 42 | 重複 0・隙間 0・非退化 OK | **NG (P1-2)**: `h < 0.009091f` で L1/L2 重複＋上端突出、楕円 `rz < 0.006006f` で Z 重複 | OK |
| `sphere` | 30 | 重複 0・隙間 0・非退化 OK | **NG (P1-2)**: 楕円 `rz < 0.006006f` で中段 Z 重複 | OK |
| `cone` (尖り) | 42 | 重複 0・隙間 0・非退化 OK | **NG (P1-2)**: 真円 `r=0.008f` の L1 (`0.0052f`) および楕円で Z 重複 | OK |
| `cone` (切頭/逆テーパー) | 54 | 重複 0・隙間 0・非退化 OK | **NG (P1-2 / P2-2)**: `rTop=0.006f` / 楕円で Z 重複、極端楕円で尖り縮退 | OK |

- **CCW・回転・有限値**: `addLocalBox` の 6 面すべてで `(B-A)×(C-B) · N = +4*h1*h2 > 0` を代数確認済み。`Rot3 = Ry * Rz * Rx` は `det(R) = +1` の特殊直交変換で回転後も CCW 保存。ゼロ除算なし。

### 監査項目 3: 全 7 器・`addVesselDisc5` / `addVesselDisc3` / `addVesselWallRing`・`directionalShade`
- **`addVesselDisc5` 単体（全 19 呼び出し `r ∈ [0.15, 0.45]`）**: 5 帯分割（`0.56r / 0.82r / 1.00r`）の `midD ∈ [0.039, 0.117]`, `outerD ∈ [0.027, 0.081]`。全件負幅なし・クランプなし・単体内重複 0・隙間 0。
- **`addVesselWallRing` 単体（全 8 呼び出し）**:

| 呼び出し | `rIn` | `rOut` | `t` | `m` | `cornerW` | `cornerD` | N/S・E/W 密着幅 | 単体内重複 / 隙間 / 負幅 |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| `PLATE` | 0.380 | 0.470 | 0.090 | 0.2914 | 0.1876 | 0.0886 | 0.0495 / 0.0495 | 0 / 0 / 0 |
| `RAMEN` | 0.380 | 0.450 | 0.070 | 0.2790 | 0.1780 | 0.1010 | 0.0385 / 0.0385 | 0 / 0 / 0 |
| `SKILLET` | 0.360 | 0.425 | 0.065 | 0.2635 | 0.1680 | 0.0965 | 0.03575 / 0.03575 | 0 / 0 / 0 |
| `DONABE` | 0.370 | 0.440 | 0.070 | 0.2728 | 0.1742 | 0.0972 | 0.0385 / 0.0385 | 0 / 0 / 0 |
| `CAULDRON` | 0.390 | 0.460 | 0.070 | 0.2852 | 0.1818 | 0.1048 | 0.0385 / 0.0385 | 0 / 0 / 0 |
| `PARFAIT-1` | 0.190 | 0.230 | 0.040 | 0.1426 | 0.0914 | 0.0474 | 0.0220 / 0.0220 | 0 / 0 / 0 |
| `PARFAIT-2` | 0.250 | 0.295 | 0.045 | 0.1829 | 0.1166 | 0.0671 | 0.02475 / 0.02475 | 0 / 0 / 0 |
| `PARFAIT-3` | 0.265 | 0.315 | 0.050 | 0.1953 | 0.1247 | 0.0697 | 0.0275 / 0.0275 | 0 / 0 / 0 |

- **器間組み合わせ**:
  - `PLATE`: 全 18 ボックス重複 0・共面 0（OK）。
  - `PARFAIT`: **NG (P1-1)**（`inner2×wall1:C`, `inner3×wall2:C` 交差）。`alpha=195` ハイライト縁は維持 OK。
  - `RAMEN`/`SKILLET`/`DONABE`/`CAULDRON`: 液面×リム 4 隅に内部交差あり（P2-1）。
  - `BOARD`: Wave 6 差分なし（下駄・木目・`foodFloorY=0.093f` 維持 OK）。
- **器ジオメトリ契約**: `foodFloorY` / `vesselTopY` / `vesselMaxTopY` は全 8 器で計画書 §2.1 と 100% 一致。
- **`DONABE` 脚なし保証**: 底段 `addVesselDisc3(0.04, 0.12, 0.25)` の最大 `|centerX|`（`|centerZ| > 0.18` 時）は `0.16675f <= 0.18f`、次段 `body1` の底面は `centerX = 0` のため `hasLegLikeQuad == false` を数学的に保証。
- **`RAMEN`/`SKILLET` 無減光 `fillColor`**: 液面 `+Y` 法線 `(0, 1, 0)` で `directionalShade = 1.00f`、`shade(fillColor, 1.00f) == fillColor` でビット完全一致。
- **`directionalShade`（L677-684）**:
  - 軸上値：上 `1.00f` / 南北 `0.82f` / 東西 `0.68f` / 底 `0.55f`（仕様一致）。
  - ゼロ除算回避：`h2 > 1e-6f` で完全防御。
  - 連続性：`wny = 0` で左右極限一致、極 `wny → ±1`（`h2 → 0`）の段差は `<= 7e-8` で実質連続。
  - NaN 防御：仮に NaN が渡っても下流 `shade()` L899 `Float.isFinite(factor) ? ... : 1f` で安全中和。

### 監査項目 4: `DishPreviewRasterizer`
- **`spec` 完全撤廃**: ハーフベクトル (`hLen/hx/hy/hz`)、`ndoth`/`spec`/`highlight` は完全削除済み。
- **`factor = 0.88 + 0.16 * diffuse` とクランプ安全性**: 単位法線×単位光ベクトルより `diffuse ∈ [0, 1]`、`factor ∈ [0.88, 1.04]`。`studioShade` の最大生値は `R=269 / G=267 / B=261` だが全チャネル `clamp8` で `[0, 255]` へ安全クランプされ、αバイトも無改変保存。
- **維持項目**: 2×2 SSAA（`ssW = width * 2`, `downsample2x2` プリマルチプライド平均）、自動フィット（`computeFraming`, `AUTO_FIT_MARGIN=0.04`, `MIN_AUTO_FIT_SCALE=0.62`）、`MAX_RENDER_DIM=2048` / `MAX_RENDER_PIXELS=2_097_152L`（`long` 乗算オーバーフロー防御）、`outA == 0` ゼロ化（L322-328）はすべて無傷で維持。

### 監査項目 5: `DishVoxelMeshBuilderTest` と `docs/audits/2026-12-13-B-246-unit-tests.txt` 整合性
- **タイムスタンプ鮮度**:
  - コード 3 ファイル更新時刻: `2026/12/13 18:36:43`
  - JUnit XML 生成時刻: `fugu-cooking` `18:38:18` / `fugu-companion-client` `18:38:30` / `fugu-companion-fabric` `18:38:49`
  - `docs/audits/2026-12-13-B-246-unit-tests.txt` 更新時刻: `2026/12/13 18:38:53`
  - 全テスト結果が最新コード編集後（約 2 分後）の再実行証跡であることを確認済み。
- **実 XML 突合結果**:
  - `GRADLE_EXIT=0`、`BUILD SUCCESSFUL in 58s`
  - `fugu-cooking`: 20 suites / 215 tests / fail=0 / err=0 / skip=0
  - `fugu-companion-client`: 92 suites / 461 tests / fail=0 / err=0 / skip=0
  - `fugu-companion-fabric`: 44 suites / 231 tests / fail=0 / err=0 / skip=0
  - 合計: **156 suites / 907/907 PASS**（`unit-tests.txt` と完全一致）。
- **テスト網羅メモ**: `DishVoxelMeshBuilderTest` は全 5 プリミティブ新クワッド数・非退化・CCW・器不変条件へ更新済みだが、P1-1（`PARFAIT` 層×壁非交差）および P1-2（`0.008f`/楕円時のボックス非重複）を検出するアサーションは未実装。修正時に回帰テストを追加することを推奨。
