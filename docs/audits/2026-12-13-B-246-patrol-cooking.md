# B-246 独立コードパトロール監査レポート（`fugu-cooking` モジュール限定）

- **監査日**: 2026-12-13
- **対象バッチ**: `B-246`（[docs/batches/B-246-COOKING-AI-3D-VOXEL-QUALITY.md](../batches/B-246-COOKING-AI-3D-VOXEL-QUALITY.md)）
- **対象モジュール**: `fugu-cooking`（変更 6 ファイル＋単体テスト証跡）
- **総合判定**: **`PASS`**（P0: 0 件 / P1: 0 件 / P2: 2 件）

---

## 1. 監査対象ファイル

1. `fugu-cooking/src/main/java/dev/fugu/cooking/visual/VesselPreset.java`
2. `fugu-cooking/src/main/java/dev/fugu/cooking/visual/CookingVisualAiClient.java`
3. `fugu-cooking/src/main/java/dev/fugu/cooking/db/CookingDatabase.java`
4. `fugu-cooking/src/main/java/dev/fugu/cooking/visual/CookingVisualService.java`
5. `fugu-cooking/src/test/java/dev/fugu/cooking/visual/CookingVisualAiClientTest.java`
6. `fugu-cooking/src/test/java/dev/fugu/cooking/visual/CookingVisualServiceTest.java`
- 参照: `docs/batches/B-246-COOKING-AI-3D-VOXEL-QUALITY.md`、`docs/audits/2026-12-13-B-246-unit-tests.txt`、`fugu-companion-client/.../DishVoxelMeshBuilder.java`（定数同期突合のみ）

---

## 2. 重点チェック結果

### 2.1. `VesselPreset` 全 8 器定数の単一真実ソース同期 — **PASS**
- `BOARD`, `PLATE`, `RAMEN`, `SKILLET`, `DONABE`, `CAULDRON`, `PARFAIT`, `NONE` 全 8 器の `foodFloorY`, `rimTopY`, `innerRadius`, `maxTopY` が、設計書 §2.1 および `DishVoxelMeshBuilder`（`foodFloorY` / `vesselMaxTopY` / 各器メッシュ幾何）と **100% 一致** していることを確認。
- `BOARD`（`0.093` = 上板 `0.087 + 0.012/2`）および `PARFAIT`（`foodFloorY=0.360`, `rimTopY=0.450`, `maxTopY=0.92`）の仕様通り。

### 2.2. `CookingVisualAiClient` パース・クランプ・互換性・シリアライズ — **PASS**
- `MAX_PARTS = 64` 定義および `parseParts` での上限打ち切りを確認。
- 5 プリミティブ（`box`/`disc`/`cone`/`dome`/`sphere`）＋設計書 §2.2 の全エイリアス＋未知値 `box` フォールバックが完全一致。
- `r_top`/`rTop`（`[0.0, 0.85]`）、`rx`/`rxDeg`/`rotX`・`ry`/`ryDeg`/`rotY`・`rz`/`rzDeg`/`rotZ`（`[-360.0, 360.0]`）を `firstDouble` + `clampFinite` で有限数チェック＆クランプしており、非有限文字列・数値でも安全にフォールバックされる。
- 旧 11 引数 `VoxelPart` コンストラクタがオーバーロードで維持されている（`rTop=0, rx=0, rz=0`）。
- `partsToJson` は `MiniJson.stringify`（制御文字・引用符・バックスラッシュを RFC 8259 準拠エスケープ）と `round4`（非有限→`0.0`、`-0.0` 正規化）を使用し、ゼロ `rx`/`rz` と非 `cone` の `r_top` を省略するコンパクト形式。64 パーツ最悪ケースでも約 12.5 KiB 未満で `MAX_S2C_BYTES = 131,072` に対し十分な余裕がある。

### 2.3. `groundParts` / `partHalfExtentY` の数学的正当性 — **PASS**
- **回転後縦半幅**: `R = Ry(ry) * Rz(rz) * Rx(rx)` の第 2 行 `(sin(rz), cos(rx)cos(rz), -sin(rx)cos(rz))` より、`|sin(rz)|*hx + |cos(rx)*cos(rz)|*hy + |sin(rx)*cos(rz)|*hz` は数学的に厳密であり、`DishVoxelMeshBuilder.partHalfExtentY` とも一致。
- **埋没リフト＆相対順序保持**: `minBottom < floorY - 0.005` で一括 `+(floorY - minBottom)` シフトし相対段差を保持。
- **宙浮き着地**: `v != NONE && minBottom > floorY + 0.08` で一括 `-(minBottom - floorY)` 着地。
- **`PARFAIT` 内層保護**: 不感帯 `[0.355, 0.440]` により内層（`0.360..0.425`）および口縁直上トッピング（`0.425`）のいずれも無用に圧縮・移動されない。
- **天井圧縮・エッジケース**: `maxTop > ceilingY && maxTop > floorY + 0.04` によりゼロ除算不可。`hs[i]` は `[0.02, 0.85]` クランプ。傾斜パーツやクランプ後に床割れしたパーツも最終ループ（`ys[i] - halfY < floorY - 0.005 || ys[i] + halfY <= floorY + 0.005`）で `Math.min(0.95, floorY + halfY)` へ個別救済される。
- **冪等性**: 通常ケースおよび JSON ラウンドトリップ（`round4` 精度 `0.0001` ≪ 許容幅 `0.005`）で冪等（極端な天井圧縮＋`h=0.02` クランプ境界のみ P2-2 参照）。

### 2.4. `regroundVoxelJson`・`setVessel`・`updateDishVisualVessel` 整合性 — **PASS**
- `regroundVoxelJson` は配列形式 `[...]`・オブジェクト形式 `{"parts":[...]}` の双方を受け付け、空文字・不正 JSON・空パーツは安全に `Optional.empty()` を返す。
- `CookingVisualService.setVessel` は `row.voxelJson()` が空の PNG 専用カスタムアートでは 6 引数版 `updateDishVisualVessel` を呼び出し、`voxel_json` 列を一切変更しない。
- `CookingDatabase.updateDishVisualVessel`（6 引数 / 7 引数）はいずれも `synchronized`、`PreparedStatement` バインドパラメータ使用（SQL インジェクション耐性あり）、`WHERE visual_key = ? AND deleted = 0` 条件により削除済みトゥームストーンを更新不能。パラメータ順序（6 個 / 7 個）も SQL と完全一致。

### 2.5. セキュリティ・保護ルール・単体テスト証跡 — **PASS**
- 外部 API へのユーザー画像グリッド非送信ポリシー（`CookingVisualService.doVoxelize` および `CookingVisualAiClient.tryEndpoint` の `isLoopbackUrl` 検査）は無傷で維持。
- API キー・秘密情報のログ出力・コミットなし。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の未編集を `git status` で確認。
- 単体テスト証跡（`docs/audits/2026-12-13-B-246-unit-tests.txt`）は `GRADLE_EXIT=0`、`fugu-cooking: suites=20 tests=212 fail=0 err=0 skip=0`、`TOTAL: 898/898 PASS` で整合。新規テスト 6 件も具体的な契約を検証している。

---

## 3. 指摘事項一覧

- **P0（致命的）**: 0 件
- **P1（要修正）**: 0 件
- **P2（軽微・改善提案）**: 2 件

| ID | 重大度 | 対象 | 内容 |
|---|---|---|---|
| P2-1 | P2 | `CookingVisualService.java` (`setVessel`, L365-402) | `setVessel` は `findDishVisual` → `regroundVoxelJson` → `updateDishVisualVessel` の間に `inFlightKeys` チェックや `revision` 楽観ロックを持たない。同一キーで所有者が非同期生成（リロール/3D化）の完了直前に器変更を実行した場合、旧 `voxel_json` の再接地結果で新結果を上書きし得る（実運用上は極めて稀な自己競合）。 |
| P2-2 | P2 | `CookingVisualAiClient.java` (`groundParts`, L633-649) | 天井圧縮で `hs[i]` が最小値 `0.02` にクランプされたパーツが最上部にある場合や、傾斜パーツが最終救済ループで引き上げられた場合、`maxTop` が `ceilingY` をわずかに超えることがあり、その出力へ再度 `groundParts` を適用すると微小な再圧縮が生じる（数回で収束し、実用上の破綻はない）。 |

---

## 4. 結論

`fugu-cooking` モジュールの B-246 変更は設計書およびセキュリティ・保護ルールをすべて満たしており、P0/P1 指摘ゼロのため **`PASS`** と判定する。
