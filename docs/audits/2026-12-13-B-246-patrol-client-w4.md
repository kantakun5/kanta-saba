# B-246 Wave 4 独立コードパトロール（`fugu-companion-client` 限定）

- 日時: 2026-12-13
- 対象:
  1. `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishVoxelSpec.java`
  2. `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishVoxelMeshBuilder.java`
  3. `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishPreviewRasterizer.java`
  4. `fugu-companion-client/src/test/java/dev/fugu/companion/client/cooking/DishVoxelMeshBuilderTest.java`
  5. `fugu-companion-client/src/test/java/dev/fugu/companion/client/cooking/DishPreviewRasterizerTest.java`
  6. `docs/audits/2026-12-13-B-246-unit-tests.txt`

## 総合判定: **FAIL**

`DishVoxelSpec`・`DishVoxelMeshBuilder`・単体テスト 906/906 PASS 整合および `DishPreviewRasterizer` の SSAA・ブレンディング・シェーディング・オートフィット自体はすべて高品質に実装されているが、重点観点 3 の **`DishPreviewRasterizer.render` における大きな `width`/`height` での整数オーバーフロー＆メモリ割り当て安全性防御が未実装** のため `FAIL` とする。

---

## 指摘事項

### [High / Blocker] `DishPreviewRasterizer.render` に大きな `width`/`height` の整数オーバーフロー・上限防御がない
- **箇所**: `DishPreviewRasterizer.java:36-70`
  - L41: `return new int[width * height];`
  - L52-54: `int ssW = width * 2; int ssH = height * 2; int[] ssPixels = new int[ssW * ssH];`
  - L64, L69: `new float[ssW * ssH]`, `new int[ssW * ssH]`
- **問題**:
  - `width <= 0 || height <= 0` のみ検査しており、大きな正の値に対するオーバーフロー／上限ガードが存在しない。
  - 例:
    - `width = 25_000, height = 25_000` → `ssW * ssH` が負にオーバーフローし `NegativeArraySizeException`。
    - `width = 32_768, height = 32_768` → `ssW = 65_536, ssH = 65_536`、`ssW * ssH == 0` にラップアラウンドし、`new int[0]` 確保後に `drawGroundShadow` / `downsample2x2` で `ArrayIndexOutOfBoundsException`。
    - `width = Integer.MAX_VALUE / 2 + 1` → `ssW = width * 2` 自体が負にオーバーフロー。
    - `mesh == null || mesh.isEmpty()` 経路でも `width * height` がオーバーフローする（例: `50_000 * 50_000` で `NegativeArraySizeException`、`65_536 * 65_536` で長さ `0`）。
    - オーバーフローしない巨大な値（例: `16_384 x 16_384`）でも `ssPixels` / `zBuffer` / `quadStamp` / `out` の 4 配列で約 13GB 確保しようとし `OutOfMemoryError` を招く。
- **修正案**:
  - `DishPreviewRasterizer` に安全な最大寸法定数（例: `MAX_RENDER_DIM = 2048` または `MAX_SS_PIXELS`）を定義し、`render()` 入口で `width <= 0 || height <= 0 || width > MAX_RENDER_DIM || height > MAX_RENDER_DIM`（または `(long) width * 2L * height * 2L > MAX_SS_PIXELS`）を拒否して `new int[0]`（または安全なフォールバック）を返す。
  - `DishPreviewRasterizerTest` にオーバーフロー誘発寸法（`32_768 x 32_768`, `50_000 x 50_000`, `Integer.MAX_VALUE x 2` 等）の回帰テストを追加する。

### [Low / Advisory] `DishPreviewRasterizer.downsample2x2` で `sumA == 1` のとき非ゼロ RGB 付き透明ピクセルが書かれる
- **箇所**: `DishPreviewRasterizer.java:330, 347`
- **内容**: `sumA == 1` のとき `outA = (1 + 2) >>> 2 = 0` となるが、`out[outRow + x]` に `0x00RRGGBB` が書き込まれる。描画上は透明だが `if (outA == 0) { continue; }` を入れると完全透明 `0` に正規化でき、テストやキャッシュ比較も綺麗になる。

---

## 観点別チェック結果

### 1. `DishVoxelSpec.java` — **PASS**
- `MAX_PARTS = 96`（L22, L188, L295）: サーバー上限と一致。
- 最小サイズ `0.008f`（`VoxelPart` L113-116, `toPart` L326-329）: サーバー下限と一致、`rTop` は `[0.0, 0.85]`。
- 10 引数互換コンストラクタ（L102-106）維持。
- 旧 JSON 互換（空・裸配列・`{"parts":...}`・フル AI オブジェクト、`r_top`/`rTop`・`rx`/`rxDeg`/`rotX` 等の別名・`shape` エイリアス）維持。
- 非有限リジェクト（L312-320）: 全数値キーに対して `!Double.isFinite` で要素全体を棄却。回転角の `float` オーバーフローも `readRotation`（L359）で防御済み。

### 2. `DishVoxelMeshBuilder.java` — **PASS**
- 16 角円形（`SEGMENTS = 16`, `RING_OFFSET = PI / 16`）。
- 5 段ドーム（`phis = {0, 18, 36, 54, 72}` + apex 90° + 底面ファン = 96 quads）および 6 段球（`phis = {-60, -30, 0, 30, 60}` + 両極ファン = 96 quads）: 幾何計算上すべて厳密外向き CCW。
- 楕円 `(w/maxWD, d/maxWD)`（L633-636）: `disc` / `cone`（底面・`rTop` 両方）/ `dome` / `sphere` すべてに適用、最小 `0.004f` 保護。
- 全 7 器の内壁（`addInnerWall`）＆縁リング（`addRing` 上下両向き）: 頂点順および法線方向からすべて厳密外向き CCW を確認（テスト `allUpgradedSixteenSidedVesselsMaintainInvariantsAndStrictCcw` でも検証済み）。
- `vesselTopY` / `foodFloorY` / `vesselMaxTopY`（L246-289）および `resolveRenderParts` の冪等性・高さ圧縮を確認。
- 既存器契約（`cauldron` 4 脚、`donabe` 脚なし＋耳ハンドル、`parfait` 半透明ガラス 160/175/195＋不透明内側層、`ramen`/`skillet` 無減光 `topCap`）すべて維持。

### 3. `DishPreviewRasterizer.java` — **FAIL**（上記 High 指摘 1 件）
- **メモリ割り当て安全性（大きな `width`/`height` の整数オーバーフロー防御）**: **FAIL**（未実装）。
- **2× SSAA プリマルチプライドダウンサンプル**（L310-351）: `long` 累積・`sumA >>> 1` 丸め・`clamp8` でオーバーフローなく黒フリンジなしの正確な復元（`sumA == 1` の軽微所見のみ）。
- **整数 `blendOver` 精度**（L432-459）: Porter-Duff Source-Over を `255` スケール整数演算＋四捨五入で厳密計算。最大中間値 `16,613,887` で `int` オーバーフローなし。
- **`studioShade` クランプ安全性**（L300-307）: `Math.round(double)` → `clamp8(long)` で NaN/Inf 含め安全に `[0, 255]` クランプ。
- **`computeFraming`**（L89-163）: 4% マージン内に収まる場合は `(baseCenterX, baseCenterY, baseScale)` を 100% 不変返却。はみ出し時は `MIN_AUTO_FIT_SCALE = 0.62` 下限で縮小・最小シフトし、スキレット右端非クリップをテスト確認済み。

### 4. 単体テスト 906/906 PASS 整合 — **PASS**
- `docs/audits/2026-12-13-B-246-unit-tests.txt`:
  - `GRADLE_EXIT=0` / `BUILD SUCCESSFUL`
  - `fugu-cooking`: 20 suites / 215 tests / 0 fail / 0 err / 0 skip
  - `fugu-companion-client`: 92 suites / 460 tests / 0 fail / 0 err / 0 skip
  - `fugu-companion-fabric`: 44 suites / 231 tests / 0 fail / 0 err / 0 skip
  - 合計: 156 suites / 906 tests / 0 fail / 0 err / 0 skip（合算一致）。
