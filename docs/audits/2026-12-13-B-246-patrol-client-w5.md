# B-246 Wave 5 独立コードパトロール監査レポート（`fugu-companion-client` 限定）

- **監査日**: 2026-12-13
- **対象バッチ**: `B-246`（[B-246-COOKING-AI-3D-VOXEL-QUALITY.md](../batches/B-246-COOKING-AI-3D-VOXEL-QUALITY.md) セクション 6）
- **監査範囲**: `fugu-companion-client/` 配下の Wave 5 差分（3 ファイル）およびテスト証跡 `docs/audits/2026-12-13-B-246-unit-tests.txt`
- **判定**: **`PASS`**
- **指摘件数**: **P0: 0 / P1: 0 / P2: 0**

---

## 1. 監査対象ファイル一覧

| ファイル | 最終更新時刻 | 変更概要 |
|---|---|---|
| `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishVoxelMeshBuilder.java` | `2026/12/13 18:02:09` | `SEGMENTS=8`（`RING_OFFSET=π/8`）、`addDome` 3 段 / `addSphere` 4 段、`directionalShade`（1.00 / 0.84 / 0.72 / 0.58）＆器底面 `0.58f` 統一 |
| `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishPreviewRasterizer.java` | `2026/12/13 18:01:23` | `factor = 0.82 + 0.22 * diffuse`、`spec = (h8 * h8 * h2) * 0.045` へ調整 |
| `fugu-companion-client/src/test/java/dev/fugu/companion/client/cooking/DishVoxelMeshBuilderTest.java` | `2026/12/13 18:01:39` | 8 角・3 段/4 段に応じた期待クワッド数および 8 角器テスト名更新 |
| `docs/audits/2026-12-13-B-246-unit-tests.txt` | `2026/12/13 18:04:00` | 全 3 モジュール単体テスト証跡（鮮度 OK） |

---

## 2. 厳密監査結果（数式・境界値・契約）

### 2.1. `DishVoxelMeshBuilder` — ジオメトリ・外向き CCW・非退化性・楕円・7 器造形

1. **8 角面取り配置（`SEGMENTS = 8`, `RING_OFFSET = π/8 = 22.5°`）**:
   - `ringPoints` の頂点角は `a_i = 22.5° + 45°·i`（`i = 0..7`）。
   - 各辺 `(i, (i+1)%8)` の外向き法線方位角は `45°, 90°, 135°, 180°, 225°, 270°, 315°, 0°` となり、前後左右 4 面が X/Z 軸に完全平行、四隅 4 面が厳密に 45° 面取りを形成。
2. **`addDome`（3 段: `phis = {0.0, 30.0, 60.0}` + apex `90°`）**:
   - クワッド数: 中間 2 バンド（`2×8 = 16`）+ 頂点キャップ（`8`）+ 底蓋（`8`）= **32 quads**。
   - 外向き CCW: 緯度 `0°→30°→60°` は半径単調減少・Y 単調増加で通常切頭円錐側面と同型、頂点キャップ（`60°→90°`）は尖り円錐側面と同型、底蓋は `disc` 底蓋と同型。`Rot3` は `det(R) = +1` の特殊直交変換のため全 3 軸回転で厳密外向き CCW を保存。
   - 最小境界（`rx = rz = 0.004f`, `h = 0.008f`）の非退化性: 最小面の頂点キャップでも `r_topRing = 0.002f`, `|(AB × BC)_y| = r_topRing² · sin(45°) ≈ 2.83e-6 >> 1e-8`（`emitRotatedQuad` 閾値および `isDegenerate()` 閾値 `1e-7f` に対し十分安全）。
3. **`addSphere`（4 段: `phis = {-45.0, 0.0, 45.0}` + 両極 `-90°, +90°`）**:
   - クワッド数: 下極キャップ（`8`）+ 中間 2 バンド（`2×8 = 16`）+ 上極キャップ（`8`）= **32 quads**。
   - 外向き CCW: 下極キャップ `((0,-hh,0), ring[0][i], ring[0][j])` のクロス積は水平外向き・Y 負方向、`-45°→0°` バンドは逆テーパー切頭円錐と同型、`0°→+45°` は通常切頭円錐と同型、上極キャップは尖り円錐と同型。すべて厳密外向き CCW。
   - 最小境界（`rx = rz = 0.004f`, `hh = 0.004f`）の非退化性: 極キャップの Y 成分大きさ `(0.7071 · 0.004)² · sin(45°) ≈ 5.66e-6 >> 1e-8`。
4. **楕円 `w != d` 比率維持（`addPart` L631-668）**:
   - `scaleX = w / max(w, d)`, `scaleZ = d / max(w, d)` を `disc`/`cone`/`dome`/`sphere` 全 4 形状へ適用。
   - 8 角配置でも `max|cos(a_i)| = max|sin(a_i)| = cos(22.5°) ≈ 0.9239` と X/Z 対称であり、`spanX / spanZ = rx / rz = w / d` を正確に維持。
   - 楕円時にも各面法線と中心→面重心ベクトルの内積は `rx·rz > 0` より厳密正（外向き CCW 保存）。
5. **全 7 器の立体造形＆定数・安全網維持**:
   - `BOARD`（フレームトリム・木目・`usesSushiGeta()` 下駄脚）、`PLATE`（内壁窪み・縁リング・アクセント帯）、`RAMEN`（2 段高台・アクセント帯・厚縁・内壁・無減光スープ）、`SKILLET`（厚縁・内壁・無減光ソース・3 パーツ取っ手）、`DONABE`（脚なし底蓋・厚縁・内壁・2 段耳取っ手）、`CAULDRON`（4 脚・中段補強鉄バンド・厚縁・内壁・取っ手）、`PARFAIT`（2 段ガラス脚・ステム・2 段不透明内層・ガラスカップ・`alpha=195` ハイライト縁リング・内壁）のすべてが 8 角面取りで完全維持。
   - `DONABE` 8 角化による脚誤検出境界確認: 底蓋（`r=0.28, y=0.04`）各三角の重心は `|centerX|, |centerZ| <= 0.1562 < 0.18f`、外壁は `centerY = 0.15 >= 0.12f` のため `hasLegLikeQuad(donabe) == false` を厳密維持。
   - `foodFloorY` / `vesselTopY` / `vesselMaxTopY` / `resolveRenderParts` / `DishVoxelSpec.MAX_PARTS = 96` / 最小サイズ `0.008f` はすべて無変更・完全維持。

### 2.2. `directionalShade` ＆器底面 `0.58f` 統一の数学的安全性・副作用確認

- 実装（L702-709）:
  - 上 `(0,+1,0)` → `1.00f`、南北 `(0,0,±1)` → `0.84f`、東西 `(±1,0,0)` → `0.72f`、底 `(0,-1,0)` → `0.58f`、45° 面取り面 `(±1/√2,0,±1/√2)` → `0.78f`（E-W/N-S 厳密中点）。
- 連続性・0 除算回避・NaN 防御:
  - `h2 = wnx² + wnz² > 1e-6f` ガードにより 0 除算なし。
  - 赤道 `wny = 0` で左右一致、極 `wny → ±1` で `horiz` 係数 `(1 - |wny|) → 0` により全方向連続（`h2 = 1e-6f` 切替時の段差は最大 `6e-8` で 8bit 誤差ゼロ）。
  - 値域は単位法線上で `[0.58f, 1.00f]` に収束。下流 `shade(argb, factor)`（L1117）でも `Float.isFinite` + `[0f, 1.4f]` クランプ + `clamp8` を実施し NaN/オーバーフロー不可。
- 器底面 `0.58f` 統一の網羅性と既存契約:
  - `PLATE`/`RAMEN`(×2)/`SKILLET`/`DONABE`/`CAULDRON`/`PARFAIT`(×3)/`addFrustumOffset`(`caps=true`)/`addRing`(`up=false`) の計 11 箇所を漏れなく `0.58f` へ統一（`0.66f` 残存 0 件を grep 確認済み）。
  - `RAMEN`/`SKILLET` の無減光 `fillColor`、`DONABE` 脚なし/`CAULDRON` 4 脚、`PARFAIT` 半透明（`160/175/195`）＆不透明内層の既存契約に副作用なし。

### 2.3. `DishPreviewRasterizer` — 照明変更・クランプ安全性・既存防御維持

- 差分（L255, L260）:
  - `factor = 0.82 + 0.22 * diffuse` → 値域 `[0.82, 1.04]`。
  - `spec = (h8 * h8 * h2) * 0.045 = ndoth^18 * 0.045` → 値域 `[0.0, 0.045]`、`highlight = 255.0 * spec ∈ [0.0, 11.475]`。
  - `studioShade`（L306-313）の最大入力（チャンネル `255`, `factor = 1.04`, `spec = 0.045`）でも `r ≈ 280.65` が `clamp8` により `[0, 255]` へ安全クランプされ、α チャンネルも原値維持。
- 既存防御の完全維持確認（すべて無変更）:
  - 2× SSAA（`ssW = width * 2`, `ssH = height * 2`, `downsample2x2`）
  - 自動フィット（`computeFraming`, `AUTO_FIT_MARGIN = 0.04`, `MIN_AUTO_FIT_SCALE = 0.62`）
  - `MAX_RENDER_DIM = 2048` / `MAX_RENDER_PIXELS = 2_097_152L` による `int` オーバーフロー＆OOM 防御（最大 `ssW * ssH <= 8_388_608`）
  - `downsample2x2` の `if (outA == 0) { continue; }` による透明ピクセル完全ゼロ化

### 2.4. `DishVoxelMeshBuilderTest` とテスト証跡の整合性

- クワッド数更新（L431-437, L639）:
  - `box=6`, `disc=24`, `cone-pointed=16`, `cone-frustum=24`, `cone-reverse-taper=24`, `dome=32`, `sphere=32`、および micro 薬味テスト（`sphere 32 + box 6` = `38`）がすべて数式導出と厳密一致。
  - `allUpgradedEightSidedVesselsMaintainInvariantsAndStrictCcw`（L676-690）で全 7 器の有限性・厳密 CCW・`PARFAIT` `alpha=195` を検証。
- `docs/audits/2026-12-13-B-246-unit-tests.txt` 検証:
  - タイムスタンプ: `2026/12/13 18:04:00`（最終ソース変更 `DishVoxelMeshBuilder.java` `18:02:09` より後で鮮度 OK）。
  - 結果: `GRADLE_EXIT=0`、`TOTAL suites=156 tests=907 fail=0 err=0 skip=0`（`fugu-cooking` 215 / `fugu-companion-client` 461 / `fugu-companion-fabric` 231、`27 actionable tasks: 27 executed`）。

---

## 3. 結論

`fugu-companion-client` 配下の B-246 Wave 5 変更は設計（セクション 6）と数式・境界値・既存契約・テスト証跡のすべてで完全に整合しており、不具合・退行・取り残しは認められない。**判定: `PASS`（P0: 0 / P1: 0 / P2: 0）**。
