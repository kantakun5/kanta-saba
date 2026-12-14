# B-246 Wave 6 独立コードパトロール（`fugu-cooking` 限定）

- **判定**: **PASS**
- **指摘件数**: `P0: 0 / P1: 0 / P2: 0`
- **日時**: 2026-12-13
- **対象ファイル（`fugu-cooking/` 差分および関連証跡）**:
  1. `fugu-cooking/src/main/java/dev/fugu/cooking/visual/CookingVisualAiClient.java`（L389–L424 のみ変更）
  2. `fugu-cooking/src/test/java/dev/fugu/cooking/visual/CookingVisualAiClientTest.java`（L251–L278 のみ変更）
  3. `docs/batches/B-246-COOKING-AI-3D-VOXEL-QUALITY.md`（セクション 7 照合）
  4. `docs/audits/2026-12-13-B-246-unit-tests.txt`（鮮度・実行結果確認）

---

## 1. 計画書セクション 7 との差分照合および Wave 6 方針チェック（`CookingVisualAiClient.java`）

`git status --short -- fugu-cooking/`・`git diff -- fugu-cooking/`・`git diff --cached -- fugu-cooking/` により、本番コードの変更は `CookingVisualAiClient.buildGeometryAndSculptPrompt(boolean isVoxelGrid)`（L389–L424）のプロンプト文言のみに限定されており、ステージ済み未記録差分もないことを確認した。

| Wave 6 方針項目（設計書セクション 7） | 実装箇所（`CookingVisualAiClient.java`） | 判定 |
|---|---|---|
| 推奨パーツ数：ペア `24〜42パーツ` / PNG `20〜36パーツ` | L392（ペア：`24〜42パーツ（最大` + `MAX_PARTS` + `）を目安に...1つひとつの具材にマイクラらしい塊感を持たせて`）、L391（PNG：`20〜36パーツ、最大` + `MAX_PARTS` + `）で、1つひとつの具材に塊感のある立体料理として再構成する`） | **OK** |
| 全プリミティブの直方体 / 段積みボクセル表現 | L399–L405（`真・Minecraft ボクセル表現`：`box` 直方体ブロック、`disc` ドット円ブロック、`cone`/`dome`/`sphere` 3段ボクセル段積み）、L391・L411・L419 でも段積みボクセル表現へ統一 | **OK** |
| `box` 基本軸 | L391（`box の層構造を軸に`）、L401（`box: 直方体ブロック ...（基本軸）`）、L411（`box の層・段差を軸に`）、L419（`角と面が立つ直方体 box を基本軸（約半分以上）に据え`） | **OK** |
| `±22.5` / `±45` 角度指針 | L407（`基本は 0（水平・垂直にピシッと積む）とし、海苔・ポッキー・飾り等の斜めアクセントのみ Minecraft/Blockbench 基準の ±22.5 や ±45 を中心に使う`）、L413（`±22.5 や ±45 の rx/rz で傾斜配置`） | **OK** |
| `0.018〜0.032` ドット粒薬味＆親具材表面密着 | L420（`細かすぎる砂粒（0.01 未満）にせず、マイクラのドット粒サイズ（0.018〜0.032 の小 box）で必ず親具材の表面に接するよう配置する（宙に浮かせない）`） | **OK** |
| スープ面 `fill_color に任せ` | L421（`ラーメン・鍋・大釜のスープ本体は器の fill_color に任せ、上に多重同心円スープ板を重ねないこと`） | **OK** |
| `8角` / `16角` 表記ゼロ | `CookingVisualAiClient.java` 全文および `fugu-cooking/src/main` 全域に対し `8\s*角` / `16\s*角` を grep し 0 件を確認（注：`VesselPreset.PLATE` の既存日本語表示名「八角平皿」は未変更・UI 既存器名として契約維持） | **OK** |

---

## 2. 既存契約の退行・副作用チェック

| 既存契約項目 | 確認結果・実装箇所 | 判定 |
|---|---|---|
| 8 器寸法テーブル | `buildVesselSpecTable()`（L381–L387, L394）および `VesselPreset.java` 未変更（8 器 `foodFloorY`/`rimTopY`/`innerRadius`/`maxTopY` 完全維持） | **OK** |
| `MAX_PARTS = 96` | L38 定数・L391–L392 プロンプト・L602 `parseParts` 上限すべて維持 | **OK** |
| 最小クランプ `0.008` 後方互換 | L614–L618（`w`/`h`/`d`/`defaultR`/`r` 下限 `0.008`）・L703（`groundParts` 圧縮時下限 `0.008`）未変更 | **OK** |
| 度数法厳守 | L406–L407（`degrees: -180〜180、ラジアン絶対禁止`）・L623–L625（`[-360.0, 360.0]`）・L656–L657（`Math.toRadians`）維持 | **OK** |
| `cone` 絶対 `r_top` 救済 | L403 プロンプト明記（`r_top=上端の絶対半径[比率ではない！...]`）および L620–L622（`rTop > r * 1.5` 自動救済）未変更 | **OK** |
| `normalizeIcon24Row` | L494–L505, L537–L579（22〜26 文字救済、21 以下/27 以上/未知文字/行数不一致/可視 `< 16` 拒否）未変更 | **OK** |
| `groundParts` / `regroundVoxelJson` | L528, L667–L745 未変更 | **OK** |
| `setVessel` 競合ガード | `CookingVisualService.java` 未変更（L65 `inFlightKeys`・L372–L374 競合拒否・L389 再接地維持） | **OK** |
| 反湯気球 | L415（`空中に浮く白い湯気・煙の球（sphere 等）は置かないこと`）維持、旧 `艶・湯気` なし | **OK** |
| 連続シルエット | L416（`小玉を離して数珠状に並べず...`・`寿司ネタや薄い切身の上面に球を突き出さず`）維持 | **OK** |
| 上端余白 `0.86` | L417（`パフェなら 0.86 以下`）維持 | **OK** |
| 器内径 `75〜92%` | L423（`器の有効内径（innerRadius / board 範囲）の 75〜92% をバランス良く満たす`）維持 | **OK** |
| 楕円 `w != d` | L400（`w と d に異なる値を指定すると楕円ブロック造形可能`）・L419（`必要に応じ楕円 w!=d`）維持 | **OK** |
| 外部 API 非送信 / 秘匿ポリシー | L110（`Redirect.NEVER`）・L203–L207（非ループバックへのユーザー画像グリッド送信拒否）・L244–L278（API キー解決・非ログ出力）・L291–L361（`isLoopbackUrl`）未変更 | **OK** |

---

## 3. テスト整合性および単体テスト証跡の確認

### 3.1. `CookingVisualAiClientTest.java` アサーション整合性

- `promptsContainAll8VesselFloors5ShapesAndDegreeRule`（L241–L291）を確認：
  - Wave 6 追加・更新アサーション（`±22.5`、`±45`、`0.018〜0.032`、`段積み`、`ドット円`、`ボクセル`、`約半分以上`、`!8角`、`!8 角`、`!16角`、`!16 角`、ペア `24〜42パーツ`、PNG `20〜36パーツ`）がすべて `CookingVisualAiClient.java` の実装文言と 1 対 1 で一致し、固有フレーズによる検知精度も適切。
  - 既存の契約テスト（8 器 `id`/`foodFloorY`、5 形状、度数法、`96`、楕円、`親具材の表面に接する`、`75〜92%`、`湯気・煙の球`、`数珠状に並べず`、`0.86`、`比率ではない`、`ブロック感`、`fill_color に任せ`、`!艶・湯気`、ユーザープロンプト `0.325`、および別メソッドの `0.008` 後方互換クランプ・楕円 `w!=d`・`cone` `r_top` 救済・`icon_24` 救済・接地リフト）がすべて無傷で維持されている。

### 3.2. `docs/audits/2026-12-13-B-246-unit-tests.txt` 鮮度・結果確認

- **タイムスタンプ鮮度比較**:
  - `CookingVisualAiClient.java`: `2026-12-13 18:35:05.423`（UTC `2026-12-13T09:35:05.423Z`）
  - `CookingVisualAiClientTest.java`: `2026-12-13 18:35:05.422`（UTC `2026-12-13T09:35:05.422Z`）
  - `docs/audits/2026-12-13-B-246-unit-tests.txt`: `2026-12-13 18:38:53.111`（UTC `2026-12-13T09:38:53.111Z`）
  - 証跡は変更ファイルより **3 分 47 秒新しい** ため、Wave 6 編集後の最新コードに対するテスト実行結果であることを確認。
- **テスト結果**:
  - `GRADLE_EXIT=0` / `BUILD SUCCESSFUL in 58s`（`27 actionable tasks: 27 executed`）
  - `XML fugu-cooking dir=wt-b246-cooking-ai-3d-29d1fd6c suites=20 tests=215 fail=0 err=0 skip=0`（**215/215 PASS**）
  - `TOTAL suites=156 tests=907 fail=0 err=0 skip=0`（`fugu-companion-client` 461、`fugu-companion-fabric` 231 を含め全件 PASS）

---

## 4. 指摘事項

- **P0（ブロッカー）**: 0 件
- **P1（要修正）**: 0 件
- **P2（軽微・任意改善）**: 0 件
