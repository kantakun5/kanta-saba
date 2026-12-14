# B-246 Wave 4 独立コードパトロール（`fugu-cooking` 限定）

- **判定**: **PASS**
- **日時**: 2026-12-13
- **対象ファイル**:
  1. `fugu-cooking/src/main/java/dev/fugu/cooking/visual/CookingVisualAiClient.java`
  2. `fugu-cooking/src/test/java/dev/fugu/cooking/visual/CookingVisualAiClientTest.java`
  3. `docs/audits/2026-12-13-B-246-unit-tests.txt`

## 監査結果

1. **`MAX_PARTS = 96` 時の最大 JSON サイズと `CookingProtocolCodec.MAX_S2C_BYTES = 131_072` 安全性**: **OK**
   - `parseParts`（L601）で `MAX_PARTS = 96` 上限を厳密に打ち切り。
   - `partsToJson`（L774-803）の 1 パーツ最悪サイズ（全フィールド最大桁・`#RRGGBBAA`・`r_top`・`rx/ry/rz` 込み）は約 196 bytes（ASCII/UTF-8）。96 パーツでも最大約 18,818 bytes（約 18.4 KiB）となり、`MAX_S2C_BYTES = 131_072`（128 KiB）の約 14.4% に収まる。
   - `CookingVisualAiClientTest.parseVisualJsonAllowsUpTo96PartsAndTruncates110To96`（L91-100）で 110→96 切り詰めと `< 20_000` bytes を検証済み。

2. **最小サイズ `0.008` における数値安全性（`parseParts` / `groundParts` / `cone` 比率誤出力救済）**: **OK**
   - `parseParts`（L613-621）: `w`, `h`, `d`, `r` はすべて `clampFinite(..., 0.008, 0.85, fallback)` で有限値かつ `[0.008, 0.85]` に収まる。`w = d = 0.008` 時の `defaultR = Math.max(w, d) / 2.0 = 0.004` も `0.008` に安全クランプ。
   - `cone` 比率誤出力救済（L619-621）: `if ("cone".equals(shape) && rTop > r * 1.5)` で `clampFinite(r * rTop, 0.0, r, 0.0)` の乗算のみを使用。除算なし・NaN なし。最小 `r = 0.008` でも `[0.0, 0.008]` へ正常収束。
   - `groundParts`（L698-714）: 天井圧縮の分母 `maxTop - floorY` は条件 `maxTop > floorY + 0.04` により `> 0.04` が保証されゼロ除算なし。圧縮後の `hs[i]` 下限も `0.008` に整合。

3. **`w == d` 省略時真円互換と `w != d` 楕円保持の両立**: **OK**
   - `w`, `d` 省略時は双方 `0.4`（`w == d`）となり真円互換を維持。
   - `w != d` 指定時は `VoxelPart` および `partsToJson` で `w`, `d`, `r` が独立保持され、`regroundVoxelJson` ラウンドトリップ後も劣化しないことを `parsesMicroSizes0008Clamps0001AndPreservesEllipticalWD`（L355-399）で確認済み。

4. **単体テスト証跡の鮮度・整合性**: **OK**
   - ファイル更新時刻: `CookingVisualAiClient.java` / `CookingVisualAiClientTest.java` = `2026/12/13 17:26:55`、`docs/audits/2026-12-13-B-246-unit-tests.txt` = `2026/12/13 17:31:14`（編集後に実行）。
   - `GRADLE_EXIT=0`、`BUILD SUCCESSFUL in 52s`（29 actionable tasks: 29 executed）。
   - `TOTAL suites=156 tests=906 fail=0 err=0 skip=0`（内 `fugu-cooking` 215/215 PASS）。

## 指摘事項
- なし（ブロッカー・警告ともに 0 件）。
