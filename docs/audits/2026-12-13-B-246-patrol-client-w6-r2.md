# B-246 Wave 6 R2 独立コードパトロール監査レポート（`fugu-companion-client` 限定）

- **監査日**: 2026-12-13
- **対象バッチ**: `B-246` Wave 6 R2（前回監査 `docs/audits/2026-12-13-B-246-patrol-client-w6.md` の全指摘解消確認）
- **対象モジュール・差分**: `fugu-companion-client` のみ（`git diff --stat -- fugu-companion-client/`：`DishPreviewRasterizer.java` / `DishVoxelMeshBuilder.java` / `DishVoxelMeshBuilderTest.java` の 3 ファイル、`+414 / -423`）
- **判定**: **`PASS`**
- **残存指摘件数**: **P0 = 0 / P1 = 0 / P2 = 0**

---

## 1. 総合判定サマリ

前回監査（Wave 6 R1：`FAIL`, P0=0 / P1=2 / P2=2）の全 4 件の指摘（**P1-1, P1-2, P2-1, P2-2**）について、最新コード（`DishVoxelMeshBuilder.java` / `DishVoxelMeshBuilderTest.java`）を IEEE-754 `float32` 数式レベルで再検算した結果、**全件の完全解消**および**新規回帰テスト 4 件・単体テスト証跡（911/911 PASS）の鮮度・整合性**を確認した。よって本監査を **`PASS`**（P0=0 / P1=0 / P2=0）と判定する。

| 前回指摘 ID | 内容 | R2 判定 | 根拠サマリ |
|---|---|---|---|
| **P1-1** | `PARFAIT` 不透明デザート層 × 半透明ガラス壁の 4 隅交差＋共面重複 | **解消済み (OK)** | `inner2` `0.175→0.168`, `inner3` `0.235→0.218` と 12 ボックス壁リングにより全周最小クリアランス `0.01232`（`>= 0.004`）、3D 交差 0・同方向法線共面重複 0 |
| **P1-2** | `addLocalBox` 下限 `0.001f` による最小 `0.008f`/楕円/dome の重複・上端突出 | **解消済み (OK)** | 下限 `0.0002f` 緩和により最小 `0.008f`・楕円 `rz=0.004f`・`dome`/`cone`/`sphere` 全境界でクランプ 0・帯/Y 層重複 0・上端突出 `0.0`・最小クワッド面積 `3.52e-6 >> 1e-9` |
| **P2-1** | 液面ディスク × 壁リング 4 隅の内部交差 / `PLATE` リム整合 | **解消済み (OK)** | 7 帯 Z 分割・12 ボックス壁リングが `addVesselDisc5(rIn)` の `0.56/0.82/1.00` 境界と厳密一致（隙間 `<= 2.98e-8`・交差 0・自己重複 0）。`PLATE` も底面マージン `>= 0.0364` で四隅スリット 0 |
| **P2-2** | `addPart` × `addCone` の `rTop` 閾値不整合による極端楕円切頭円錐の縮退 | **解消済み (OK)** | `addPart` が `rTop <= 0.005f ? 0f : max(0.002f, rTop * scale)`、`addCone` が `rTopX <= 0f || rTopZ <= 0f` で完全整合。極端楕円（`w=0.85, d=0.008, rTop=0.0051` 含む）でも 54 quads 維持 |

---

## 2. 数式・float32 厳密再検査結果

### 2.1 [P1-1 解消確認] `PARFAIT` 不透明デザート層 × 半透明 12 ボックス壁リング

- **対象箇所**: `DishVoxelMeshBuilder.java` L464-475
  - `inner1`: `y∈[0.190, 0.280]`, `r=0.165` vs `wall1`: `y∈[0.190, 0.310]`, `rIn=0.190, rOut=0.230`
  - `inner2`: `y∈[0.280, 0.310]`, `r=0.168` vs `wall1`: `y∈[0.190, 0.310]`, `rIn=0.190, rOut=0.230`
  - `inner3`: `y∈[0.310, 0.360]`, `r=0.218` vs `wall2`: `y∈[0.310, 0.425]`, `rIn=0.250, rOut=0.295`
  - `rim`: `y∈[0.425, 0.455]`, `rIn=0.265, rOut=0.315`（`alpha=195` ハイライト縁維持）
- **float32 全ペア検算**:
  - `PARFAIT` 全ボックス（不透明 15 + 半透明 47 = 62 ボックス / 372 クワッド）の 3D 交差ペア数: **0**
  - `PARFAIT` 全クワッド（372 面）の同方向法線・共面重複ペア数: **0**（なお `y=0.190` の `inner1(-Y)`×`cupbot(+Y)` および `y=0.310` の `inner3(-Y)`×`wall1(+Y)` は法線反対向きの積載接触であり、3D 交差も同方向 Z ファイティングも生じない）
  - 各層の X/Z 最小クリアランス（全周）：
    - `inner1` vs `wall1`: `minSep = 0.014000`（`inner1:C` vs `wall1:mid`、`0.190*0.56 - 0.165*0.56`）
    - `inner2` vs `wall1`: `minSep = 0.012320`（`inner2:C` vs `wall1:mid`、`0.190*0.56 - 0.168*0.56`）
    - `inner3` vs `wall2`: `minSep = 0.017920`（`inner3:C` vs `wall2:mid`、`0.250*0.56 - 0.218*0.56`）
  - いずれもテスト閾値 `0.004f` の 3 倍以上の余裕をもって全周非交差。

### 2.2 [P1-2 解消確認] `addLocalBox` 下限 `0.0002f` と最小サイズ・楕円・`dome`/`cone` 境界

- **対象箇所**: `DishVoxelMeshBuilder.java` L708-710, L753-836
- **`addLocalBox` 半幅下限**: `0.0002f`（全幅下限 `0.0004f`）。
- **全 5 プリミティブ最厳格境界（`DishVoxelSpec` 下限 `0.008f`・最大楕円比 `w=0.85, d=0.008` → `rz=0.004f`）の float32 検算**:

| 検証ケース | クワッド数 | `addLocalBox` クランプ発生 | 重複ペア数 | Y 突出量 | 最小辺長 | 最小クワッド面積 | 判定 |
|---|---:|---|---:|---:|---:|---:|---|
| `min-box (0.008)` | 6 | なし | 0 | `0.00e+0` | `0.008000` | `6.40e-5` | OK |
| `min-disc (0.008)` | 18 | なし | 0 | `0.00e+0` | `0.002664` | `2.13e-5` | OK |
| `ellip-disc (rz=0.004)` | 18 | なし | 0 | `0.00e+0` | `0.001332` | `1.07e-5` | OK |
| `min-dome (0.008)` | 42 | なし | 0 | `0.00e+0` | `0.001760` | `5.49e-6` | OK |
| `ellip-dome (rz=0.004, h=0.008)` | 42 | なし | 0 | `0.00e+0` | `0.001332` | `3.52e-6` | OK |
| `min-sphere (0.008)` | 30 | なし | 0 | `0.00e+0` | `0.002000` | `1.07e-5` | OK |
| `ellip-sphere (rz=0.004, h=0.008)` | 30 | なし | 0 | `0.00e+0` | `0.001332` | `5.33e-6` | OK |
| `min-cone-pointed (0.008)` | 42 | なし | 0 | `0.00e+0` | `0.001732` | `4.71e-6` | OK |
| `ellip-cone-pointed (rz=0.004, h=0.008)` | 42 | なし | 0 | `0.00e+0` | `0.001332` | `3.62e-6` | OK |
| `min-cone-frustum (rTop=0.0051)` | 54 | なし | 0 | `0.00e+0` | `0.001698` | `4.48e-6` | OK |
| `extreme-ellip-cone-frustum (w=0.85,d=0.008,rTop=0.0051)` | 54 | なし | 0 | `0.00e+0` | `0.001332` | `3.52e-6` | OK |
| `cone-reverse-taper-min (r=0.008,rTop=0.85)` | 54 | なし | 0 | `0.00e+0` | `0.001332` | `3.62e-6` | OK |

- `addVoxelDiscLayer` の `height = Math.max(0.002f, h)` についても、`h = 0.008f` 時の各層高さは `dome: h0=0.00360, h1=0.00264`（`h2=0.00176` は `addLocalBox` 直接呼び出し）、`cone-pointed: h0=0.00288, h1=0.00272`、`cone-frustum: h0=0.00272, h1=0.00264, h2=0.00264`、`sphere: hMid=0.00400` であり、すべて `>= 0.002f` を満たしクランプ・層重複・上端突出ともに完全 0。
- 全ケースで最小クワッド面積 `>= 3.52e-6 >> 1e-9`、非退化・外向き CCW 完全保証。

### 2.3 [P2-1 解消確認] 新 12 ボックス壁リング `addVesselWallRing`・液面密着・`PLATE` 整合

- **対象箇所**: `DishVoxelMeshBuilder.java` L406-409, L417-418, L423-424, L435-436, L454-455, L870-925
- **代数構造（7 帯 Z 分割 × 12 ボックス）**:
  - Z 区間: `[-rOut, -rIn]`, `[-rIn, -i82]`, `[-i82, -i56]`, `[-i56, +i56]`, `[+i56, +i82]`, `[+i82, +rIn]`, `[+rIn, +rOut]`（`i56 = 0.56*rIn`, `i82 = 0.82*rIn`）。7 帯は厳密に互いに素。
  - 内側開口境界が `addVesselDisc5(rIn)` の 5 帯（`±rIn × ±i56`, `±i82 × [±i56, ±i82]`, `±i56 × [±i82, ±rIn]`）と恒等一致。
  - 隣接 Z 帯間の X 接触幅（壁の連続性・スリット 0 条件）:
    - `cap ↔ out`: `0.56 * (rOut - rIn) > 0`
    - `out ↔ mid`: `0.82 * (rOut - rIn) > 0`
    - `mid ↔ side`: `rOut - rIn > 0`
  - 最小クランプ入力（`rOut = 0.02f, rIn = 0.01f`）でも全 12 ボックスの最小辺長 `0.001800 > 0.0004f` でクランプ 0・負幅 0。
- **全呼び出し float32 実測表**:

| 呼び出し | `rIn` | `rOut` | 自己重複 | `disc5(rIn)` との交差 | 内周最大誤差（隙間） | `cap↔out` / `out↔mid` / `mid↔side` 接触幅 | 最小辺長 |
|---|---:|---:|---:|---:|---:|---|---:|
| `PLATE` | 0.385 | 0.460 | 0 | 0 | `1.49e-8` | `0.0420 / 0.0615 / 0.0750` | `0.0170` |
| `RAMEN` | 0.380 | 0.450 | 0 | 0 | `2.98e-8` | `0.0392 / 0.0574 / 0.0700` | `0.0280` |
| `SKILLET` | 0.360 | 0.425 | 0 | 0 | `2.98e-8` | `0.0364 / 0.0533 / 0.0650` | `0.0250` |
| `DONABE` | 0.370 | 0.440 | 0 | 0 | `2.98e-8` | `0.0392 / 0.0574 / 0.0700` | `0.0350` |
| `CAULDRON` | 0.390 | 0.460 | 0 | 0 | `1.49e-8` | `0.0392 / 0.0574 / 0.0700` | `0.0350` |
| `PARFAIT-1` | 0.190 | 0.230 | 0 | 0 | `7.45e-9` | `0.0224 / 0.0328 / 0.0400` | `0.0342` |
| `PARFAIT-2` | 0.250 | 0.295 | 0 | 0 | `1.49e-8` | `0.0252 / 0.0369 / 0.0450` | `0.0450` |
| `PARFAIT-3` | 0.265 | 0.315 | 0 | 0 | `1.49e-8` | `0.0280 / 0.0410 / 0.0500` | `0.0300` |
| `TINY` (test) | 0.020 | 0.035 | 0 | 0 | `1.86e-9` | `0.0084 / 0.0123 / 0.0150` | `0.0036` |

- **全 5 器（`PLATE`/`RAMEN`/`SKILLET`/`DONABE`/`CAULDRON`）の器全体・底面スリット検算**:
  - 器本体の全ボックス間 3D 重複: **全 5 器で 0**（同方向法線の共面クワッド重複も **全 5 器で 0**）。
  - 液面 4 器（`RAMEN`/`SKILLET`/`DONABE`/`CAULDRON`）の液面 ∪ 壁リング内周隙間セル数: **0**、交差セル数: **0**。
  - `PLATE`（`body r=0.45` 直上に `rim rIn=0.385, rOut=0.460`）:
    - 内穴 `disc5(0.385)` は直下本体 `disc5(0.450)` と相似かつ `0.385 < 0.450` のため、全周で最小底面マージン `0.56 * (0.450 - 0.385) = 0.0364` を確保し**底面スリット 0**。
    - 12 ボックス壁同士も `0.0420 / 0.0615 / 0.0750` の X 接触幅で途切れず、**四隅スリット 0**。外周は全周で滑らかなリップ（`+0.010`）を形成し綺麗に整合。

### 2.4 [P2-2 解消確認] `addPart` × `addCone` の `rTop` 閾値整合

- **対象箇所**: `DishVoxelMeshBuilder.java` L622-623, L783, L793-794
- `addPart`: `part.rTop() <= 0.005f ? 0f : Math.max(0.002f, part.rTop() * scaleX/Z)`
- `addCone`: `if (rTopX <= 0f || rTopZ <= 0f)` → 尖り円錐（42 quads）、それ以外は `upperX/Z = Math.max(0.004f, rTopX/Z)` → 切頭円錐（54 quads）。
- 境界検算:
  - `part.rTop() <= 0.005f`: `rTopX = rTopZ = 0f` → 42 quads（尖り円錐）
  - `part.rTop() > 0.005f`: どれほど極端な楕円比（`w=0.85, d=0.008, rTop=0.0051f`）でも `rTopX/Z >= 0.002f > 0f` となり、切頭円錐 **54 quads を厳密維持**（さらに `addCone` 内で `Math.max(0.004f, ...)` により最小半径保証）。

---

## 3. 回帰テスト 4 件および単体テスト証跡の鮮度・整合性確認

### 3.1 新規回帰テスト 4 件の内容精査（`DishVoxelMeshBuilderTest.java` L711-881）

1. **`parfaitOpaqueDessertAndTranslucentGlassDoNotIntersect`**（L748-767）
   - `buildFromRgbaPixels(..., null, 0, 0)` で純粋な `PARFAIT` 器のみを生成し、不透明デザート層と半透明ガラス層の全クワッドペアで Y 重複時に X/Z クリアランス `>= 0.004f` を検証。P1-1 再発を確実に検出可能。
2. **`minimumSizeAndExtremeEllipsesRemainNonDegenerateNonOverlappingAndOutwardCcw`**（L770-801）
   - `min-dome`, `min-cone-pointed`, `min-cone-frustum`, `extreme-ellip-disc`, `extreme-ellip-disc-rz004` (`rz=0.004f`), `extreme-ellip-cone-frustum` (`rTopZ=0.004f`, 54 quads) の 6 ケースで、クワッド数・有限性・非退化・法線長・CCW・`assertBoxesNonOverlapping`・`dome` Y 境界（`±1e-6f`）を検証。P1-2 および P2-2 の双方を確実に検出可能。
3. **`liquidSurfaceAndVesselWallRingDoNotIntersectForAllLiquidVessels`**（L804-855）
   - `RAMEN`/`SKILLET`/`DONABE`/`CAULDRON` 全 4 器で原色 RGB 分離により `fillQuads`（30 quads）と `rimQuads` を厳密抽出し、全ペア非交差と 12 ボックス壁リング（72 quads）＋液面（30 quads）の計 17 ボックス非重複を検証。ハンドル除外条件（`minY >= fillMinY - 1e-5f && |centerX| <= 0.465f`）も 4 器すべてで正確に 72 quads を捕捉していることを確認済み。
4. **`vesselWallRingTwelveBoxesNeverOverlap`**（L858-881）
   - 全 8 器呼び出しパラメータ＋極小 `tiny (0.020, 0.035)` の 9 ケースを `buildVesselWallRingForTest` で直接検証（72 quads・有限・非退化・CCW・12 ボックス非重複）。

### 3.2 タイムスタンプ鮮度・実 JUnit XML 突合

- **ソース／テスト更新時刻**:
  - `DishPreviewRasterizer.java`: `2026/12/13 18:36:43`（Wave 6 R1 から無変更）
  - `DishVoxelMeshBuilder.java`: `2026/12/13 18:53:49`
  - `DishVoxelMeshBuilderTest.java`: `2026/12/13 18:55:33`
- **実 JUnit XML（`%LOCALAPPDATA%\Temp\fugu-build\wt-b246-cooking-ai-3d-29d1fd6c`）直接集計**:
  - `fugu-cooking`: **20 suites / 215 tests / fail=0 / err=0 / skip=0**（更新時刻 `18:56:31`）
  - `fugu-companion-client`: **92 suites / 465 tests / fail=0 / err=0 / skip=0**（更新時刻 `18:56:43`、`DishVoxelMeshBuilderTest` = 26 tests、新規 4 件すべて実行 PASS を XML `<testcase>` で確認済み）
  - `fugu-companion-fabric`: **44 suites / 231 tests / fail=0 / err=0 / skip=0**（更新時刻 `18:57:02`）
  - **合計**: **156 suites / 911 tests / fail=0 / err=0 / skip=0**
- **`docs/audits/2026-12-13-B-246-unit-tests.txt`**（更新時刻 `2026/12/13 18:57:05`）:
  - `GRADLE_EXIT=0`、`BUILD SUCCESSFUL in 54s`、`TOTAL suites=156 tests=911 fail=0 err=0 skip=0` が最新編集後の実 JUnit XML と 100% 一致。

---

## 4. 最終結論

- **判定**: **`PASS`**
- **残存指摘**: **P0 = 0 / P1 = 0 / P2 = 0**
- `fugu-companion-client` の Wave 6 R2 実装・テスト・証跡はすべて品質基準を満たしている。
