# B-246 Wave 5 独立コードパトロール（`fugu-cooking` 限定）

- **判定**: **PASS**
- **指摘件数**: `P0: 0 / P1: 0 / P2: 1`
- **日時**: 2026-12-13
- **対象ファイル（`fugu-cooking/` 差分および関連証跡）**:
  1. `fugu-cooking/src/main/java/dev/fugu/cooking/visual/CookingVisualAiClient.java`（L389–L425 のみ変更）
  2. `fugu-cooking/src/test/java/dev/fugu/cooking/visual/CookingVisualAiClientTest.java`（L263–L268 のみ追記）
  3. `docs/batches/B-246-COOKING-AI-3D-VOXEL-QUALITY.md`（セクション 6 照合）
  4. `docs/audits/2026-12-13-B-246-unit-tests.txt`（鮮度・結果確認）

---

## 1. Wave 5 仕様の実装整合性（`CookingVisualAiClient.buildGeometryAndSculptPrompt`）

| 要件（計画書セクション 6） | 実装箇所（`CookingVisualAiClient.java`） | 判定 |
|---|---|---|
| 8 角面取り統一（旧 `16角` / `16 角` 完全除去） | L391, L400, L402–L405, L411, L419, L420 に 8 角面取りを記載。`fugu-cooking/` 本番コード内の旧 `16角` / `16 角` 残存は 0 件（grep 確認済み） | **OK** |
| `box` 40〜65% 基本軸 | L401（基本軸）、L411（主役具材の軸）、L419（`box を全体の約 40〜65% の基本軸`）、L420（使い分け例）。旧文言のシャリ楕円/ドーム記載も L400/L404 から除去され矛盾なし | **OK** |
| ブロック感指針 | L391（`ブロック感`）、L418（`精細 × ほどよいブロック感`）、L419（Blockbench 風・`ちょっとブロック感のある美味しそうな料理`）、L416（不要な「滑らかに」除去） | **OK** |
| `0.008〜0.015` の `box` ミクロ薬味＆親具材表面密着 | L421（`0.008〜0.015 の小さな box ボクセル粒にし、必ず親具材の表面に接するよう配置して宙に浮かせないこと（0.02 以上の岩粒は禁止）`） | **OK** |
| スープ面の `fill_color` フラット化 | L422（`ラーメン・鍋・大釜のスープ本体は器の fill_color に任せ、上に不要な多重同心円スープ板を重ねて階段状の段差を作らないこと`） | **OK** |
| PNG→3D の `box` 層構造 | L391（`isVoxelGrid == true`：`box の層構造を軸に要所の 8角 dome/cone/disc と前後奥行き（26〜46パーツ、最大96）`） | **OK** |

---

## 2. Wave 1〜4.5 既存安全・品質契約の退行チェック

変更は `buildGeometryAndSculptPrompt(boolean)` 内のプロンプト文言のみであり、パース・クランプ・接地・通信・サービス層の実行コードへの副作用は一切ない。

- **8 器寸法**: `VesselPreset.java` 未変更、`buildVesselSpecTable()`（L381–L387）維持。
- **`MAX_PARTS = 96`**: L38 定数および `parseParts`（L603）・`countGuide`（L391–L392）維持。
- **推奨パーツ数**: ペア `32〜54パーツ`（L392）・PNG→3D `26〜46パーツ`（L391）維持。
- **度数法厳守**: L407 維持。
- **`cone` 絶対 `r_top` 救済**: プロンプト L403 およびパーサ L620–L623（`rTop > r * 1.5` 救済）維持。
- **`normalizeIcon24Row`**: L495–L505 / L538–L580 維持。
- **`groundParts` / `regroundVoxelJson` / 最小 `0.008` クランプ**: L529 / L615–L619 / L635–L746 維持。
- **`CookingVisualService.setVessel` 競合ガード**: `CookingVisualService.java` 未変更、`inFlightKeys` 保護（L65, L372, L511–L538）維持。
- **視覚品質契約**: 反湯気球（L415）・連続シルエット＆コブ突出禁止（L416）・上端余白 `0.86`（L417）・器内径 `75〜92%`（L424）・楕円 `w != d`（L400, L420）をすべて維持。
- **外部 API 非送信／秘匿ポリシー**: `tryEndpoint` の `isLoopbackUrl` 強制（L203–L207, L291–L361）、API キー非ログ出力、`HttpClient.Redirect.NEVER`、`readCappedUtf8` 上限すべて未変更で維持。

---

## 3. テスト整合性・証跡鮮度・許可外編集チェック

1. **`CookingVisualAiClientTest.java`（L263–L268）**: **OK（軽微 P2 1 件）**
   - 追加アサーション（`8角`, `40〜65%`, `ブロック感`, `fill_color`, `!16角`, `!16 角`）は実装文言と完全一致。
2. **単体テスト証跡（`docs/audits/2026-12-13-B-246-unit-tests.txt`）**: **OK**
   - タイムスタンプ（UTC）:
     - `CookingVisualAiClient.java`: `2026/12/13 09:01:11`
     - `CookingVisualAiClientTest.java`: `2026/12/13 09:01:11`
     - `docs/audits/2026-12-13-B-246-unit-tests.txt`: `2026/12/13 09:04:00`（変更ファイルより 2 分 49 秒新しく、最新コードに対して実行済み）
   - 結果: `GRADLE_EXIT=0`、`BUILD SUCCESSFUL in 55s`、`TOTAL suites=156 tests=907 fail=0 err=0 skip=0`（`fugu-cooking` 20 suites / 215/215 PASS）。
3. **許可外ファイル編集の有無**: **OK**
   - `git status --short` および `git diff main..HEAD --name-status` を確認。`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・保護ファイル（`pins.json` / `secrets/` 等）・他レーン担当モジュールへの編集なし。

---

## 4. 指摘事項

- **P0（ブロッカー）**: 0 件
- **P1（要修正）**: 0 件
- **P2（軽微・任意改善）**: 1 件
  1. **`CookingVisualAiClientTest.java:266`**: `assertTrue(prompt.contains("fill_color"), "missing fill_color flat soup guidance")` は JSON スキーマ出力例（`CookingVisualAiClient.java:433, 447` の `"fill_color":"#RRGGBB"`）にも一致するため、将来 L422 のスープ面フラット化ルールのみが誤削除されても検知できない。次回テスト手入れ時に `"fill_color に任せ"` または `"多重同心円"` 等の一意語句へ絞ると回帰検知精度が上がる（Wave 5 完了の阻害要因ではない）。
