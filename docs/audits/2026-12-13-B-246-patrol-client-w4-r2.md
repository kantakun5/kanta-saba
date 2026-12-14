# B-246 Wave 4 独立コードパトロール再検査（r2）

- 日時: 2026-12-13
- 対象: `DishPreviewRasterizer` 2 点修正の再検査限定
- 判定: **PASS**

## 確認対象ファイル（3 件限定）

1. `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishPreviewRasterizer.java`（更新: `2026/12/13 17:33:53`）
2. `fugu-companion-client/src/test/java/dev/fugu/companion/client/cooking/DishPreviewRasterizerTest.java`（更新: `2026/12/13 17:33:53`）
3. `docs/audits/2026-12-13-B-246-unit-tests.txt`（更新: `2026/12/13 17:36:39`）

## 再検査結果

### 1. [High] 過大 `width`/`height` による整数オーバーフロー・OOM 防御 — 解消済み
- `MAX_RENDER_DIM = 2048`（L17）、`MAX_RENDER_PIXELS = 2_097_152L`（L18）を定義。
- `render(DishMesh, int, int, float, float)` 冒頭（L39-45）で `width <= 0 || height <= 0 || width > MAX_RENDER_DIM || height > MAX_RENDER_DIM || (long) width * (long) height > MAX_RENDER_PIXELS` を検査し、`new int[0]` を即返却。
- 2x2 スーパーサンプリング後の配列サイズ `ssW * ssH` は最大 `4 * 2_097_152 = 8_388_608` 要素に厳密制限され、`int` オーバーフローおよび過大メモリ確保（OOM）を確実に防止している。
- `DishPreviewRasterizerTest.oversizedDimensionsAreRejectedSafely`（L254-261）にて `32_768x32_768`、`50_000x50_000`、`Integer.MAX_VALUE x 2`、`MAX_RENDER_DIM + 1 x 64`、`MAX_RENDER_DIM x MAX_RENDER_DIM` の 5 ケースがすべて安全に空配列を返すことを検証済み。

### 2. [Low] `downsample2x2` の `outA == 0` クリーンゼロ化 — 解消済み
- `downsample2x2`（L336-339）で `int outA = (sumA + 2) >>> 2;` の直後に `if (outA == 0) { continue; }` を追加。
- `sumA == 1` 等で丸め後アルファが `0` になるピクセルについて、ゼロ初期化済みの `out[outRow + x]`（`0x00000000`）をそのまま維持し、非ゼロ RGB 成分の残留を防止している。

### 3. 単体テスト証跡・タイムスタンプ整合 — 問題なし
- `docs/audits/2026-12-13-B-246-unit-tests.txt` にて `GRADLE_EXIT=0`、`TOTAL suites=156 tests=907 fail=0 err=0 skip=0`（`fugu-cooking` 215 / `fugu-companion-client` 461 / `fugu-companion-fabric` 231、`29 actionable tasks: 29 executed`）を確認。
- テストログのタイムスタンプ（`17:36:39`）は両 Java ファイルの最終更新（`17:33:53`）より後であり、修正後の全テスト通過と整合している。
