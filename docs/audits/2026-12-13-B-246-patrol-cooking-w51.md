# B-246 Wave 5.1 独立コードパトロール（`fugu-cooking` 限定）

- **判定**: **PASS**
- **指摘件数**: `P0: 0 / P1: 0 / P2: 0`
- **日時**: 2026-12-13
- **対象ファイル（`fugu-cooking/` 差分および関連証跡）**:
  1. `fugu-cooking/src/main/java/dev/fugu/cooking/visual/CookingVisualAiClient.java`（L389–L424 のみ変更）
  2. `fugu-cooking/src/test/java/dev/fugu/cooking/visual/CookingVisualAiClientTest.java`（L260–L272 のみ変更）
  3. `docs/audits/2026-12-13-B-246-unit-tests.txt`（鮮度・結果確認）
  4. `docs/audits/2026-12-13-B-246-patrol-cooking-w5.md`（前回 P2 指摘の解消確認）

---

## 1. Wave 5.1 プロンプト変更＆既存品質・安全契約チェック（`CookingVisualAiClient.java`）

`git diff -- fugu-cooking/` により、本番コードの差分は `CookingVisualAiClient.buildGeometryAndSculptPrompt(boolean isVoxelGrid)`（L389–L424）のプロンプト文言のみに厳格に限定されていることを確認した。

### 1.1. Wave 5.1 調整内容の確認

| 調整項目 | 実装箇所（`CookingVisualAiClient.java`） | 判定 |
|---|---|---|
| ペア生成パーツ数目安（`28〜48パーツ`） | L392：`28〜48パーツ（最大` + `MAX_PARTS` + `）を目安に、重複を避けて立体的に作り込む。` | **OK** |
| PNG→3D パーツ数目安（`24〜42パーツ`） | L391：`box の層構造を軸に要所の 8角 dome/cone/disc と前後奥行き（24〜42パーツ、最大` + `MAX_PARTS` + `）で立体料理として再構成する。` | **OK** |
| `box` 比率の表現調整（`約半分前後`）＆重複整理 | L419：`角と面が立つ直方体 box を約半分前後の基本軸に据え` へ表現を軟化し、Wave 5 の 2 項目（造形方針・丸みと角の使い分け）の重複を 1 項目へ簡潔に整理（情報欠落なし） | **OK** |

### 1.2. 既存品質・安全契約の維持チェック

| 契約項目 | 確認結果・実装箇所 | 判定 |
|---|---|---|
| 8 器寸法テーブル | `buildVesselSpecTable()`（L381–L387, L394）および `VesselPreset.java` 未変更 | **OK** |
| 度数法厳守 | L406–L407（`rx, ry, rz は必ず度数法（degrees: -180〜180...）。ラジアン（0.52 等）は絶対禁止。`） | **OK** |
| `MAX_PARTS = 96` | L38 定数・L391–L392 `countGuide`・L602 `parseParts` 上限すべて維持 | **OK** |
| 楕円指定（`w != d`） | L400（`w と d に異なる値を指定すると楕円`）・L419（`必要に応じ楕円 w!=d`）維持 | **OK** |
| ミクロ薬味サイズ `0.008` | L420（`0.008〜0.015 の小さな box ボクセル粒`、`0.02 以上の岩粒は禁止`）・L614–L618/L703 下限 `0.008` 維持 | **OK** |
| 親具材表面密着 | L420（`必ず親具材の表面に接するよう配置して宙に浮かせないこと`）維持 | **OK** |
| 器バランス `75〜92%` | L423（`器の有効内径（innerRadius / board 範囲）の 75〜92% をバランス良く満たす`）維持 | **OK** |
| 反湯気球 | L415（`空中に浮く白い湯気・煙の球（sphere 等）は置かないこと`）維持、旧 `艶・湯気` なし | **OK** |
| 連続シルエット | L416（`小玉を離して数珠状に並べず、ベース disc＋内側層や隙間なく重なる扁平パーツで繋ぐこと`）維持 | **OK** |
| 上端余白 `0.86` | L417（`パフェなら 0.86 以下`）維持 | **OK** |
| `cone` 絶対半径 `r_top` | L403（`r_top=上端の絶対半径[比率ではない！...]`）および L620–L622 比率誤出力救済を維持 | **OK** |
| 8 角面取り | L391, L400, L402–L405, L411, L419 すべて 8 角面取りで統一 | **OK** |
| ブロック感 | L391（`ブロック感`）・L418（`精細 × ほどよいブロック感`）・L419（`ちょっとブロック感のある美味しそうな料理`）維持 | **OK** |
| スープ面 `fill_color に任せ` | L421（`ラーメン・鍋・大釜のスープ本体は器の fill_color に任せ、上に不要な多重同心円スープ板を重ねて階段状の段差を作らないこと`）維持 | **OK** |
| 旧 `16角` / `16 角` 表記ゼロ | `fugu-cooking/src/main` 全域に対し `16\s*角` を grep し 0 件を確認 | **OK** |
| パーサ / `groundParts` / `setVessel` 無変更 | `parseVisualJson`・`parseParts`・`normalizeIcon24Row`・`partHalfExtentY`・`groundParts`・`regroundVoxelJson`・`CookingVisualService.setVessel` はいずれも差分なし | **OK** |

---

## 2. テスト整合性＆前回 W5 パトロール P2 指摘の解消確認（`CookingVisualAiClientTest.java`）

- `promptsContainAll8VesselFloors5ShapesAndDegreeRule`（L240–L285）を確認：
  - L263 `8角`、L264 `約半分前後`、L265 `ブロック感`、L266 `fill_color に任せ`、L267 `!16角`、L268 `!16 角`、L271 `28〜48パーツ`（pair）、L272 `24〜42パーツ`（voxel）がすべて `CookingVisualAiClient.java` の実装文言と完全一致。
  - **前回 W5 パトロール P2 指摘の解消**: L266 が旧 `"fill_color"`（JSON スキーマ出力例にも一致）から一意句 `"fill_color に任せ"` へ更新されており、L421 のスープ面フラット化ルール削除を確実に検知できる状態へ改善済み。
  - 既存アサーション（8 器 `id`/`foodFloorY`、5 形状、度数法、`96`、楕円、`0.008`、`親具材の表面に接する`、`75〜92%`、`湯気・煙の球`、`数珠状に並べず`、`0.86`、`比率ではない`、`!艶・湯気`、ユーザープロンプト `0.325`）もすべて維持。

---

## 3. 単体テスト証跡の鮮度・結果確認（`docs/audits/2026-12-13-B-246-unit-tests.txt`）

- **タイムスタンプ比較（UTC / ローカル）**:
  - `CookingVisualAiClient.java`: `2026-12-13T09:15:03.203Z`（`18:15:03.203`）
  - `CookingVisualAiClientTest.java`: `2026-12-13T09:15:03.189Z`（`18:15:03.189`）
  - `docs/audits/2026-12-13-B-246-unit-tests.txt`: `2026-12-13T09:17:03.298Z`（`18:17:03.298`）
  - 変更ファイルより **2 分 00 秒新しい** ため、Wave 5.1 変更後の最新コードに対して実行された証跡であることを確認。
- **テスト結果**:
  - `GRADLE_EXIT=0` / `BUILD SUCCESSFUL in 46s`（`27 actionable tasks: 27 executed`）
  - `XML fugu-cooking ... suites=20 tests=215 fail=0 err=0 skip=0`（**215/215 PASS**）
  - `TOTAL suites=156 tests=907 fail=0 err=0 skip=0`（`fugu-companion-client` 461、`fugu-companion-fabric` 231 含む全件 PASS）

---

## 4. 指摘事項

- **P0（ブロッカー）**: 0 件
- **P1（要修正）**: 0 件
- **P2（軽微・任意改善）**: 0 件

> 参考（本モジュール外の運用メモ）：`docs/batches/B-246-COOKING-AI-3D-VOXEL-QUALITY.md` セクション 6（L177, L179）には Wave 5 時点の表現（`40〜65%` / `ペア 32〜54 / PNG 26〜46`）が残っているため、Wave 5.1 結果記録またはバッチ `CLOSED` 化時に同期すると計画書との整合性が完全になる。
