# B-246 独立コードパトロール報告書（`fugu-companion-client`）

- **監査日**: 2026-12-13
- **対象バッチ**: B-246（[B-246-COOKING-AI-3D-VOXEL-QUALITY.md](../batches/B-246-COOKING-AI-3D-VOXEL-QUALITY.md)）
- **対象モジュール**: `fugu-companion-client`（`dev.fugu.companion.client.cooking` 配下 3 ファイル限定・Read-Only 監査）
- **総合判定**: **PASS**（P0: 0 件 / P1: 0 件 / P2: 1 件）

---

## 1. 監査対象と変更範囲確認

`git status --short -- fugu-companion-client/` および `git diff HEAD --stat -- fugu-companion-client/` により、変更は以下の許可 3 ファイルのみであることを確認（他パッケージ `rpg` / `lounge` 等への非編集を確認）：

1. `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishVoxelSpec.java`（+96 / -?）
2. `fugu-companion-client/src/main/java/dev/fugu/companion/client/cooking/DishVoxelMeshBuilder.java`（+467 / -?）
3. `fugu-companion-client/src/test/java/dev/fugu/companion/client/cooking/DishVoxelMeshBuilderTest.java`（+208 / -?）

---

## 2. 重点チェック項目別 監査結果

### 2.1. `DishVoxelSpec` 契約・後方互換・サーバー同期 — **PASS**
- **上限**: `MAX_PARTS = 64`（コンストラクタおよび `parse` 双方で 64 上限適用、`CookingVisualAiClient.MAX_PARTS = 64` と一致）。
- **5 プリミティブ＋エイリアス**: `normalizeShape` が `box`(`cube`,`rect`,`slab`), `disc`(`cylinder`,`cyl`,`disk`,`ring`), `cone`(`taper`,`frustum`,`pyramid`,`spike`), `dome`(`hemisphere`,`mound`,`half_sphere`,`cap`), `sphere`(`ball`,`ellipsoid`,`orb`,`egg`) の全 20 エイリアスおよび未知/空→`box` フォールバックを設計書 §2.2 と 100% 一致実装。
- **10 引数コンストラクタ後方互換**: `VoxelPart(shape, x, y, z, w, h, d, r, ryDeg, argb)` オーバーロードを維持し `rTop=0f, rxDeg=0f, rzDeg=0f` へ委譲。
- **旧 JSON 完全互換**: `r_top`/`rTop`/`rx`/`rz` 欠落時に `0f` へフォールバック。
- **非有限数リジェクト契約**: `toPart` で `x,y,z,w,h,d,r,r_top,rTop,rx,rxDeg,rotX,ry,ryDeg,rotY,rz,rzDeg,rotZ,alpha` の全キーに `isFiniteNumber` を適用し、`1e999` 等の非有限数を含む要素全体をスキップ。さらに `readRotation` で `Float.isFinite((float) raw)` ガードも備え、float 溢れ時も `0f` へ安全フォールバック。
- **サーバー側クランプ範囲一致**: `CookingVisualAiClient` と比較し、`x/z ∈ [-0.55, 0.55]`、`y ∈ [0.0, 0.95]`、`w/h/d/r ∈ [0.02, 0.85]`、`rTop ∈ [0.0, 0.85]`、`alpha ∈ [32, 255]` がすべて完全一致。クライアント側の回転角度は既存テスト互換のため `wrapDeg` で `[0, 360)` 正規化。

### 2.2. 回転行列 `R = Ry * Rz * Rx` と全 5 プリミティブの外向き CCW — **PASS**
- **回転行列 `Rot3.rotate`**:
  - $R_x(\alpha) \to R_z(\gamma) \to R_y(\beta)$ の右手系特殊直交行列 $R = R_y(\beta) R_z(\gamma) R_x(\alpha)$ であり $\det(R) = +1$。
  - `rx = rz = 0` のとき $(x \cos\beta + z \sin\beta,\ y,\ -x \sin\beta + z \cos\beta)$ となり、旧 `addBox` の `ry` 回転式と完全一致。
  - $R$ の Y 行展開より `partHalfExtentY` の $|\sin(rz)| h_x + |\cos(rx)\cos(rz)| h_y + |\sin(rx)\cos(rz)| h_z$ も厳密一致。
- **全 5 プリミティブの外向き CCW 数式検証**（`octPoints` は $i \to j$ で $+a$ 方向、よって $U \times T = +R$、$P_j \times P_i = +Y$、$P_i \times P_j = -Y$）：
  - `box`（6 quads）: 6 面すべて `(B-A)×(C-B)` が外向き法線と一致。
  - `disc`（24 quads）: 側面 `(bottom[i], top[i], top[j], bottom[j])` は $+R$、上蓋 `(center, top[j], top[i])` は $+Y$、底蓋 `(center, bottom[i], bottom[j])` は $-Y$。
  - `cone` 尖り（16 quads）: 側面 `(bottom[i], apex, bottom[j])` は外向き斜め上、底蓋は $-Y$。
  - `cone` 切頭 / 逆テーパー（24 quads）: 側面は常に外向き水平成分を持ち、切頭時は斜め上・逆テーパー時は斜め下の厳密外向き法線。上蓋 $+Y$・底蓋 $-Y$。
  - `dome`（32 quads）: 帯 0-1 / 1-2・上極三角は外向き斜め上、底蓋は $-Y$。
  - `sphere`（32 quads）: 下極三角 `(bottomApex, ring1[i], ring1[j])` は $P_i \times P_j + \Delta y (U \times T)$ で外向き斜め下、帯 1-2 は外向き斜め下、帯 2-3・上極三角は外向き斜め上。
- **有限値保証**: `Rot3.ofDeg`・`emitRotatedQuad`（`len > 1e-8` ガード）・`BakedQuad` コンストラクタの三層で NaN/Infinity を排除。

### 2.3. `directionalShade` — **PASS**
- 6 軸一致検証：
  - 上 `(0, +1, 0)` → `1.00`
  - 下 `(0, -1, 0)` → `0.55`
  - 南北 `(0, 0, ±1)` → `0.80`
  - 東西 `(±1, 0, 0)` → `0.65`
- `h2 > 1e-6f` で 0 除算回避、`shade()` 側でも `Float.isFinite` ガードと `clamp8` (`[0, 255]`) を適用しており、NaN / 0 除算 / 色溢れなし。

### 2.4. 器ジオメトリ定数および `resolveRenderParts` — **PASS**
- `vesselTopY`: 既存 8 器および `null` の返却値を変更せず後方互換維持。
- `foodFloorY` / `vesselMaxTopY`: 8 器すべて設計書 §2.1 およびサーバー側 `VesselPreset` と 100% 一致（`board=0.093/0.85`, `plate=0.105/0.85`, `ramen=0.325/0.88`, `skillet=0.135/0.85`, `donabe=0.275/0.88`, `cauldron=0.395/0.88`, `parfait=0.360/0.92`, `none=0.000/0.88`）。
- `resolveRenderParts`:
  - `VesselType.NONE` 非干渉（呼び出し側・関数冒頭の二重ガード）。
  - 既に接地済みのパーツ群は `needsLift == false` で無変更返却、救済後の再適用も冪等。
  - 天井圧縮は `maxTop > maxTopY && maxTop > floorY + 1e-4f` でゼロ除算を回避。
  - 最終ループで `partHalfExtentY` を再計算し底面埋没を防止。

### 2.5. 単体テスト証跡整合 — **PASS**
- `docs/audits/2026-12-13-B-246-unit-tests.txt` 確認：
  - `GRADLE_EXIT=0` / `BUILD SUCCESSFUL`
  - `fugu-companion-client`: 92 suites / **455/455 PASS**（fail=0, err=0, skip=0）
  - `fugu-companion-fabric`: 44 suites / **231/231 PASS**（fail=0, err=0, skip=0）
  - `fugu-cooking`: 20 suites / 212/212 PASS（合計 898/898 PASS）

---

## 3. 指摘事項一覧

- **P0（ブロッカー）**: 0 件
- **P1（要修正）**: 0 件
- **P2（軽微・観察事項、修正不要）**: 1 件
  - **P2-1 (`DishVoxelMeshBuilder.java:334-337`)**: `resolveRenderParts` の天井圧縮時、`newH[i]` のみを比例圧縮し `w`/`d`/`r`/`rTop` は維持するため、`rx`/`rz` が大きく傾いた巨大パーツでは圧縮後に `maxTopY` をわずかに上回る場合がある。ただし直後の個別ガードで `partHalfExtentY` を再計算し底面非埋没と `y <= 0.95f` を保証しており、サーバー側正規化とも挙動一致のため実害なし。
