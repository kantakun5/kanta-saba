# B-246 グルメ料理 AI 3D ボクセル品質の抜本改善（案 A）

- **状態**: `CLOSED`（2026-12-13 完了 — 単体 911/911 PASS・全コードパトロール `P0=0/P1=0/P2=0 PASS`・実ローカル LLM 7/7＆視覚パトロール 42 枚 `P0=0/P1=0 PASS`・`b185-cooking` ライブテスト 2 回連続 PASS・実 26.2 クライアント `cooking-ui` 11/11 PASS＆OpenGL 10 枚 `P0=0/P1=0/P2=0 PASS`）
- **作成日**: 2026-12-13
- **前提バッチ**: [B-240](B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md)（`CLOSED PASS`・`main` 統合 `b3c1fcc4`）
- **担当モジュール**: `fugu-cooking` / `fugu-companion-client`（`dev.fugu.companion.client.cooking` 配下のみ・他並列レーンの `rpg`/`lounge` とファイル非重複）
- **作業ブランチ / worktree**: `feat/b246-cooking-ai-3d` / `wt-b246-cooking-ai-3d`

---

## 1. 背景と Before 実測ベンチマーク（2026-12-13 診断）

実ローカル LLM（`gemini-4-hydrogen-high` @ `127.0.0.1:28895`）を用いた 3D 実測診断（`distribution/spikes/evidence/3d-diag/gallery.html`）により、AI 3D 生成（ペア生成 5 料理・自作 PNG→3D 化 2 料理）の品質を下げている構造的欠陥を特定した：

| ケース | 希望器 (`vesselTopY`) | Before パーツ数 | Before 埋没 | Before めり込み | 主因 |
|---|---|---:|---:|---:|---|
| 特製濃厚豚骨チャーシューメン | `ramen` (`0.325`) | 17 | **15** | 2 | プロンプトに器の高さ仕様がなく麺・具材がスープ下に全滅 |
| 苺たっぷり豪華フルーツパフェ | `parfait` (`0.425`) | 20 | **3** | 1 | グラス高さ・内層仕様欠落、丸み/円錐プリミティブ不足 |
| 特選ふぐ刺しと握り寿司 | `board` (`0.085` / 上面 `0.093`) | 24 | 0 | 0 | 32 パーツ上限＆`rx`/`rz`傾き不可、`ry`ラジアン誤出力 |
| 鉄板じゅうじゅう目玉焼きハンバーグ | `skillet` (`0.135`) | 11 | **1** | **4** | スキレット床面高さ不明、丸いハンバーグ表現不可 |
| とろけるチーズのマルゲリータピザ | `plate` (`0.105`) | 17 | **1** | 1 | 皿上面にめり込み、立体感不足 |
| 苺ショートケーキ (PNG→3D) | `plate` (`0.105`) | 21 | **1** | 0 | 底層が皿へ埋没、苺・クリームの丸み/円錐なし |
| サーモン＆マグロ握り寿司 (PNG→3D) | `board` (`0.085`) | 14 | 0 | 0 | パーツ上限・形状不足 |

---

## 2. スコープ（案 A：AI 3D 抜本改善）

本バッチは **AI 3D 生成・PNG→3D 化・ボクセル仕様およびメッシュ生成** の抜本改善に集中する（定番 40 品の B-185 実モデル読み込みや器メッシュ刷新・SSAA は別バッチ対象）。経済数値・生成枠・クールダウン・権限・外部通信ポリシーは一切変更しない。

### 2.1. 8 器ジオメトリ定数の単一真実ソース同期

`VesselPreset`（`fugu-cooking`）と `DishVoxelMeshBuilder.foodFloorY`（`fugu-companion-client`）で以下を 100% 同期する（既存の `DishVoxelMeshBuilder.vesselTopY` は後方互換のため維持）：

| Vessel | `vesselTopY` (既存互換) | `foodFloorY` (食品接地床) | `rimTopY` (縁上端) | `innerRadius` (有効内径) | `maxTopY` (推奨上限) |
|---|---:|---:|---:|---:|---:|
| `board` | `0.085` | `0.093` | `0.093` | `0.36` (`x∈[-0.36,0.36], z∈[-0.21,0.21]`) | `0.85` |
| `plate` | `0.105` | `0.105` | `0.105` | `0.38` | `0.85` |
| `ramen` | `0.325` | `0.325` | `0.340` | `0.36` | `0.88` |
| `skillet` | `0.135` | `0.135` | `0.145` | `0.33` | `0.85` |
| `donabe` | `0.275` | `0.275` | `0.300` | `0.34` | `0.88` |
| `cauldron` | `0.395` | `0.395` | `0.420` | `0.36` | `0.88` |
| `parfait` | `0.425` | `0.360` | `0.450` | `0.24` | `0.92` |
| `none` | `0.000` | `0.000` | `0.000` | `0.42` | `0.88` |

- `board`: 上板 `cy=0.087, h=0.012` の天面 `0.093` を接地床とする。
- `parfait`: 半透明ガラス内の不透明デザート層上端 `0.360` を接地床とし、グラス内部層（`0.360..0.425`）と口縁上トッピング（`0.425..0.92`）の両方を活かしつつ不透明内層への埋没を防ぐ。

### 2.2. パーツ上限拡張（32 → 64）＆ 5 プリミティブ ＋ 3 軸回転

- **上限**: `MAX_PARTS = 64`（`CookingVisualAiClient`・`DishVoxelSpec` 双方）。64 パーツのコンパクト JSON は約 6〜9 KiB で、`CookingProtocolCodec.MAX_S2C_BYTES = 131,072` に対して十分な余裕を保つ。
- **5 プリミティブ**（＋言い揺れエイリアス正規化、未知形状は `box` へフォールバック）：
  1. `box`（`cube`, `rect`, `slab`）: 直方体（`w, h, d`・6 quads）
  2. `disc`（`cylinder`, `cyl`, `disk`, `ring`）: 八角円柱（`r, h`・24 quads）
  3. `cone`（`taper`, `frustum`, `pyramid`, `spike`）: 八角円錐 / 切頭円錐（`r`=底半径, `r_top`/`rTop`=上半径 `[0.0, 0.85]` 既定 `0.0`, `h`・尖り 16 quads / 切頭 24 quads）
  4. `dome`（`hemisphere`, `mound`, `half_sphere`, `cap`）: 底面平らな八角半球ドーム（`r, h`・3 段＋底蓋 = 32 quads）
  5. `sphere`（`ball`, `ellipsoid`, `orb`, `egg`）: 八角球 / 楕円球（`r, h`・4 段 = 32 quads）
- **3 軸回転（度数法）**:
  - JSON キー: `rx`/`rxDeg`/`rotX`, `ry`/`ryDeg`/`rotY`, `rz`/`rzDeg`/`rotZ`（有限数チェック、非有限要素は既存契約通りスキップ、範囲 `[-360, 360]`・クライアント側 `[0, 360)` 正規化）。
  - 回転順序は右手系特殊直交行列 `R = Ry(ry) * Rz(rz) * Rx(rx)`（`det(R) = +1`）。`rx = rz = 0` のとき既存 `ry` 回転と完全一致し、ローカル空間での外向き CCW（`dot((B-A)×(C-B), N) > 0`）を回転後も数学的に 100% 保存する。
  - 回転後ワールド法線 `(nx, ny, nz)` から連続 Minecraft 風ディレクショナル明暗（上 `1.00` / 底 `0.55` / 南北 `0.80` / 東西 `0.65` と軸上で完全一致）を算出する。
- **後方互換**:
  - 旧 JSON（`r_top`/`rx`/`rz` なし、32 パーツ以下）はそのまま `rTop=0, rx=0, rz=0` で完全互換パース。
  - `CookingVisualAiClient.VoxelPart`（11 引数）および `DishVoxelSpec.VoxelPart`（10 引数）の旧コンストラクタをオーバーロードで維持し既存呼び出し・テストを壊さない。

### 2.3. 自動接地リフト補正（埋没ゼロ保証）

1. **回転後縦半幅の厳密算出**: `R = Ry * Rz * Rx` の Y 行より `halfExtentY = |sin(rz)| * hx + |cos(rx)*cos(rz)| * hy + |sin(rx)*cos(rz)| * hz`（`box`: `w/2, h/2, d/2`、`cone`: `max(r, rTop), h/2, max(r, rTop)`、`disc`/`dome`/`sphere`: `r, h/2, r`）。
2. **グループ一括接地シフト（相対構造の保持）**:
   - `minBottom = min(y_i - halfY_i)` が `floorY - 0.005` 未満なら全パーツへ `+(floorY - minBottom)` を加算し、具材の重なり構造を潰さず丸ごと器の座面へリフトする。
   - サーバー正規化時は `vessel != NONE` かつ `minBottom > floorY + 0.08`（明らかな宙浮き）なら `-(minBottom - floorY)` で器へ着地させる。
3. **天井オーバー時の均等圧縮**: シフト後の最大上端 `maxTop > maxTopY` の場合のみ、`floorY` を不動点として高さと中心 Y を比例圧縮し画面枠内（`y <= 0.95`）へ収める。
4. **個別埋没ゼロ最終保証**: 万一なお `y_i - halfY_i < floorY - 0.005` または `y_i + halfY_i <= floorY + 0.005` のパーツが残る場合、そのパーツの `y_i` を `floorY + halfY_i`（上限 `0.95`）へ引き上げる。
5. **多層適用**:
   - **サーバー正本**: `CookingVisualAiClient.parseVisualJson` 内で自動適用し DB 保存。さらに `CookingVisualService.setVessel` で器を変更した際、既存 `voxelJson` があれば新しい器に合わせて再接地し DB へ保存する。
   - **クライアント多層防御**: `DishVoxelMeshBuilder.buildFromVoxel` でも、既存の旧 DB データ等に埋没パーツ（`minBottom < floorY - 0.015` または任意パーツ `top <= floorY + 0.005`）がある場合のみ冪等にリフト補正を適用する（既に接地済みのパーツ群は無変更）。

### 2.4. プロンプトの抜本改善（ペア生成＆PNG→3D 化）

- `buildPairSystemPrompt()`・`buildVoxelSystemPrompt()` に、全 8 器の座面 Y・縁高さ・内径テーブル、5 プリミティブの使い分け、`rx`/`ry`/`rz` が **必ず度数法（ラジアン禁止）** であること、**24〜56 パーツ（最大 64）の 4 レイヤー構成**（ベース → 主役具材 → 副菜/艶ソース → 薬味/アクセント）を明記。
- ユーザープロンプトへも希望器（`vesselHint`）の実寸仕様 1 行を動的付与し、座標誤認を防止する。
- PNG→3D 化では「2D ドット絵の配色・シルエットを維持しつつ、`dome`/`sphere`/`cone` と 3 軸回転で立体的な厚み・奥行き・層構造へ再構成する」指針を明記。

---

## 3. 検証計画・完了基準

1. **単体テスト（全件 `--rerun-tasks` PASS）**: `fugu-cooking`, `fugu-companion-client`, `fugu-companion-fabric` 全スイート合格（`docs/audits/2026-12-13-B-246-unit-tests.txt` へ記録）。
   - 64 パーツ上限、5 プリミティブ＋エイリアス、3 軸回転（`rx`/`ry`/`rz`）、`r_top`/`rTop` 切頭円錐＆尖り円錐の全クワッド厳密外向き CCW ＆有限値、旧 JSON 後方互換、埋没ラーメン自動リフト＆相対構造保持、宙浮き着地、天井圧縮、`setVessel` 器変更時の再接地、8 器 `foodFloorY` サーバー/クライアント同期契約。
2. **実ローカル LLM Before vs After 実測比較（証拠必須）**:
   - Before（`3d-diag`）と同一の 5 料理＋自作 PNG 2 種を改善後コードで生成し、埋没数・めり込み数・パーツ数・形状多様性・3 角度レンダリングを **Before/After 横並び比較ギャラリー**（`distribution/spikes/evidence/3d-diag-after/compare.html`）へ保存して実画像確認。
3. **独立パトロール（モジュール分割並列＋After 視覚監査）**:
   - 実装係（`Gemini 4 Hydrogen / high`）とは別の独立パトロール担当によるコード差分監査（`fugu-cooking` / `fugu-companion-client` 分割並列）および After 実測画像の目視視覚監査を全 PASS（`P0=0, P1=0`）。
4. **実機検証（`main` 統合前に実施）**: `live-test.ps1 -Scenario b185-cooking`（2 連 PASS）および必要に応じて `real-client-test.ps1 -Scenario cooking-ui`。

---

## 4. 実装結果・Wave 2〜3 仕上げ・実測証拠（2026-12-13）

### 4.1. 実測フィードバックに基づく追加仕上げ（Wave 2〜3）
- **`icon_24` 行長ズレ（±2 文字）の自動救済**: LLM の 1〜2 文字数え間違い（22〜26 文字）を `.` 優先トリム／左右バランスパディングで 24 文字へ正規化し、正常な 3D 出力が 1 文字ズレで破棄される現象を根治（`21` 以下 / `27` 以上 / 未知文字 / `rows != 24` / 可視 `< 16` は厳格拒否を維持）。
- **`cone` `r_top` 比率誤出力の二重防御**: プロンプトへ「`r_top` は比率ではなく絶対半径（すぼめる場合は必ず `r_top < r`）」を明記したうえで、AI パース層で `cone` かつ `r_top > r * 1.5` の異常出力を `r * r_top` へ自動救済（通常切頭円錐および緩やかな逆テーパーは保持、冪等）。
- **視覚品質プロンプト強化**: 空中浮遊の白い湯気球を禁止、ピザ耳の数珠状／寿司ネタ上の球突出を禁止し連続シルエット造形へ誘導、上端余白ガイド（パフェ 0.86 以下）を追記。
- **`CookingVisualService.setVessel` 非同期生成中ガード**: `inFlightKeys` 検査で非同期生成完了直前との自己競合を防止。

### 4.2. After 実測ベンチマーク（Wave 3・実ローカル LLM 7/7 全件成功）

| ケース | Before（パーツ / 埋没・めり込み） | After（パーツ / 埋没・めり込み / 形状・傾斜） | 視覚パトロール R3 |
|---|---|---|---|
| 豚骨チャーシューメン (`ramen`) | 17 / 埋没 15・めり込み 2 | **55** / **埋没 0・めり込み 0**（4 形状・傾斜 43・1194 quads・7.4 KB） | **PASS** |
| 豪華フルーツパフェ (`parfait`) | 20 / 埋没 3・めり込み 1 | **48** / **埋没 0・めり込み 0**（全 5 形状・傾斜 25・1174 quads・6.3 KB） | **PASS** |
| 特選ふぐ刺し＆握り寿司 (`board`) | 24（box/disc のみ） | **52** / **埋没 0・めり込み 0**（4 形状・傾斜 20・612 quads・6.6 KB） | **PASS** |
| 鉄板目玉焼きハンバーグ (`skillet`) | 11 / 埋没 1・めり込み 4 | **50** / **埋没 0・めり込み 0**（全 5 形状・傾斜 16・1058 quads・6.3 KB） | **PASS** |
| マルゲリータピザ (`plate`) | 17 / 埋没 1・めり込み 1 | **56** / **埋没 0・めり込み 0**（3 形状・傾斜 8・1122 quads・6.8 KB） | **PASS** |
| 苺ショートケーキ (PNG→3D) | 21 / 埋没 1 | **42** / **埋没 0・めり込み 0**（全 5 形状・傾斜 6・746 quads・5.1 KB） | **PASS** |
| 握り寿司 (PNG→3D) | 14 | **38** / **埋没 0・めり込み 0**（2 形状・傾斜 12・408 quads・4.7 KB） | **PASS** |

### 4.3. 品質ゲート証跡
- **単体テスト＆ビルド（`--rerun-tasks`）**: 156 スイート・**900/900 PASS**（`fugu-cooking` 214 / `fugu-companion-client` 455 / `fugu-companion-fabric` 231）— [2026-12-13-B-246-unit-tests.txt](../audits/2026-12-13-B-246-unit-tests.txt)
- **独立コードパトロール（全件 `PASS`・`P0=0 / P1=0`）**: [client](../audits/2026-12-13-B-246-patrol-client.md) / [cooking R1](../audits/2026-12-13-B-246-patrol-cooking.md) / [cooking R2](../audits/2026-12-13-B-246-patrol-cooking-r2.md) / [cooking R3](../audits/2026-12-13-B-246-patrol-cooking-r3.md)
- **独立視覚パトロール R3（Vision 32 枚目視）**: **`PASS`（`P0=0`・7/7 全品 PASS）** — [visual-audit-r3.md](../audits/2026-12-13-B-246-visual-audit-r3.md)（R1: [r1](../audits/2026-12-13-B-246-visual-audit.md) / R2: [r2](../audits/2026-12-13-B-246-visual-audit-r2.md)）
- **Before vs After 比較ギャラリー**: `distribution/spikes/evidence/3d-diag-after/compare.html`（`.gitignore` 対象・ローカル保全済み）

---

## 5. Wave 4 細部精細化＆描画クオリティ刷新設計（2026-12-13 ユーザーフィードバック対応）

ユーザー確認より「かなり良いが、細かいところが荒っぽいのでもう一段良くしたい」を受け、以下 5 点を追加実装する：

1. **全円形プリミティブの 16 角高精細化＋楕円対応（`DishVoxelMeshBuilder`）**:
   - `disc` / `cone` / `dome` / `sphere` を 8 角 → **16 角（22.5° 刻み）**、`dome` を緯度 3 段 → **5 段**、`sphere` を緯度 4 段 → **6 段** へ高精細化。
   - `w != d` 指定時は長半径 `r` を保ちつつ比率 `(w/max(w,d), d/max(w,d))` で楕円断面を生成（`w == d` は真円完全互換、`partHalfExtentY` の保守上限も不変）。
2. **全 7 器の 16 角立体造形アップグレード（`foodFloorY` / `vesselTopY` 完全維持）**:
   - `PLATE` / `RAMEN` / `SKILLET` / `DONABE` / `CAULDRON` / `PARFAIT` を 16 角化＋内壁の窪み＆縁の立体リング厚み＋アクセント帯を追加。`BOARD` へ縁フレーム・控えめ木目ディテールを追加。
3. **最小パーツサイズ緩和（`0.02 → 0.008`）＆ パーツ上限拡張（`64 → 96`）**:
   - 黒胡椒・ごま・苺の種・刻みネギ等のミクロ薬味を岩粒にせず繊細に表現（`CookingVisualAiClient`・`DishVoxelSpec` 同期、96 パーツ JSON 約 10〜11 KiB ≪ 128 KiB）。
4. **プロンプトのマイクロディテール指針強化（`CookingVisualAiClient`）**:
   - 有機形状への楕円 `dome`/`sphere` 活用、小粒薬味の `0.008〜0.015` 指定、焼き色・照りハイライト重ね、器内径 75〜92% の堂々とした盛り付けバランスを追記。
5. **プレビュー描画の 2× SSAA・スタジオ照明・艶スペキュラ・はみ出し防止自動フレーミング（`DishPreviewRasterizer` + `directionalShade` 適正化）**:
   - 内部 2×2 スーパーサンプリング（プリマルチプライド平均）でジャギー完全撲滅。
   - `directionalShade`（上 1.00 / 南北 0.86 / 東西 0.78 / 底 0.66）＋スタジオ光（`0.80 + 0.24 * diffuse`・中立白バランス＋穏やかなスペキュラハイライト）で二重減光＆黄ばみ解消。
   - 投影頂点が画面端マージンを超えるメッシュ（スキレット取っ手等）のみ自動縮小＆微センタリングし、通常メッシュは既存フレーミングを維持（スキレット右端切れ P1 完全解消）。

### 5.1. Wave 4 最終実測結果（本番 2 並列・90 秒タイムアウト 0・7/7 完走）

| 料理 | 時間 | パーツ / Quads | 埋没・めり込み | 視覚パトロール W4 Final |
|---|---:|---:|---:|---|
| 豚骨チャーシューメン (`ramen`) | 50.3s | 53 / 2,548 | 0 / 0 | **PASS**（P0:0 P1:0 P2:0） |
| 豪華フルーツパフェ (`parfait`) | 53.8s | 54 / 2,354 | 0 / 0 | **PASS**（P0:0 P1:0 P2:1） |
| 特選ふぐ刺し＆握り寿司 (`board`) | 78.4s | 49 / 2,634 | 0 / 0 | **PASS**（P0:0 P1:0 P2:0） |
| 鉄板目玉焼きハンバーグ (`skillet`) | 50.1s | 51 / 2,790 | 0 / 0 | **PASS**（P0:0 P1:0 P2:0） |
| マルゲリータピザ (`plate`) | 82.2s | 54 / 3,934 | 0 / 0 | **PASS**（P0:0 P1:0 P2:0） |
| 苺ショートケーキ (PNG→3D) | 86.5s | 46 / 3,214 | 0 / 0 | **PASS**（P0:0 P1:0 P2:1） |
| 握り寿司 (PNG→3D) | 87.5s | 42 / 3,996 | 0 / 0 | **PASS**（P0:0 P1:0 P2:1） |

### 5.2. Wave 4 品質ゲート証跡
- **単体テスト＆ビルド（`--rerun-tasks`）**: 156 スイート・**907/907 PASS**（`fugu-cooking` 215 / `fugu-companion-client` 461 / `fugu-companion-fabric` 231）— [2026-12-13-B-246-unit-tests.txt](../audits/2026-12-13-B-246-unit-tests.txt)
- **独立コードパトロール（全件 `PASS`・指摘 0 件）**: [cooking W4](../audits/2026-12-13-B-246-patrol-cooking-w4.md) / [cooking W4.5](../audits/2026-12-13-B-246-patrol-cooking-w45.md) / [client W4](../audits/2026-12-13-B-246-patrol-client-w4.md) / [client W4 R2](../audits/2026-12-13-B-246-patrol-client-w4-r2.md)
- **独立視覚パトロール W4 Final（Vision 33 枚目視）**: **`PASS`（`P0=0 / P1=0 / P2=3`）** — [visual-audit-w4-final.md](../audits/2026-12-13-B-246-visual-audit-w4-final.md)

---

## 6. Wave 5「精細 × ちょっとブロック感（Minecraft ボクセル調和）」チューニング設計（2026-12-13 ユーザーフィードバック対応）

Wave 4 実測確認にてユーザーより「いいね。これをちょっとブロック感を残す感じで」との評価・方針指示を受領。
Wave 4 の強み（2× SSAA のクリーンな輪郭、明るいスタジオ発色、立体器の内壁/縁厚み/アクセント帯、楕円対応、最小 `0.008` ミクロ薬味、自動はみ出し防止フィット、埋没/めり込みゼロ）を 100% 維持しつつ、以下 4 点で Minecraft らしい「ほどよいブロック感（Blockbench 調ファセット＆ボクセル構造）」を調和させる：

1. **8 角面取りファセット造形（`DishVoxelMeshBuilder`）**:
   - `SEGMENTS` を `16` → **`8`**（`RING_OFFSET = 22.5°` で前後左右の 4 面が Minecraft ブロック軸 X/Z に平行＋四隅 45° 面取り）へ戻し、`dome` を **3 段**（`0°, 30°, 60°` + 頂点 = 32 quads）、`sphere` を **4 段**（`-45°, 0°, 45°` + 両極 = 32 quads）へ調整。
   - 楕円断面（`w != d`）、全 7 器の立体造形（内壁窪み・縁厚みリング・アクセント帯・`BOARD` フレーム/木目・`SKILLET` 3 パーツ取っ手・`PARFAIT` 2 段脚＆ハイライト縁）、`foodFloorY` / `vesselTopY` / 厳密外向き CCW は完全維持。
   - 副次効果として 1 料理のクワッド数を約 1/3 へ軽量化し、ワールド複数設置・プレビュー回転の負荷も低減。
2. **クリスプな Minecraft 風フラット陰影＆プラスチック光沢の抑制（`DishVoxelMeshBuilder` / `DishPreviewRasterizer`）**:
   - `directionalShade` を `top 1.00 / N-S 0.84 / E-W 0.72 / bottom 0.58` へ調整し、くすみを出さずに面の境界・エッジの立ち上がり（ブロック感）を明瞭化。
   - `DishPreviewRasterizer` の鏡面スペキュラを `0.14` → **`0.045`** へ抑え（diffuse は `0.82 + 0.22 * diffuse`）、樹脂・プラスチック風の過度なテカリを排除してマット寄りの Minecraft ブロック質感を再現。2× SSAA・自動フィット・過大サイズ防御は完全維持。
3. **`box` 主軸＋要所 8 角面取りプロンプト（`CookingVisualAiClient`）**:
   - Wave 4 で丸系プリミティブ偏重（握り寿司 `box=0`・ショートケーキ `box=5`・ピザ `box=5`）になっていたプロンプトを改訂。
   - **「Minecraft 高品質 3D モデル（Blockbench 風）として、直方体 `box` を全体の約 40〜65% の基本軸に据え、丸みが必要な具材（ハンバーグ・ピザ生地・卵黄・苺・ベリー・ホイップ・輪切り）だけ 8 角面取り `disc`/`dome`/`cone`/`sphere` を組み合わせる」** 方針を明記。
   - ミクロ薬味（`0.008〜0.015`）は小さな `box` ボクセル粒で親具材表面に密着配置、ラーメンスープ面は器の `fill_color` に任せて余計な多重円盤を重ねない指針も追記。
   - `MAX_PARTS = 96`、推奨パーツ数（ペア `32〜54` / PNG `26〜46`）、最小サイズ `0.008`、楕円 `w != d`、反湯気球、`cone` 絶対 `r_top`、上端余白 `0.86`、器内径 `75〜92%` ガイドはすべて維持。
4. **Before / Wave 4（滑らか版） / Wave 5（ブロック感残し版）3 列比較ギャラリー＆独立パトロール**:
   - Wave 4 画像を `distribution/spikes/evidence/3d-diag-w4/` へ保全したうえで同一 7 料理を再実測し、3 列横並び比較ギャラリーを生成・独立コード＆視覚パトロールで `P0=0 / P1=0 PASS` を確認する。
5. **Wave 5.1 速度最適化（90s タイムアウト根治）**:
   - 初回 Wave 5 で「40〜65%」の厳密パーセント指定が LLM の比率検算思考を長引かせたため、「約半分前後」の自然表現＋推奨パーツ数（ペア `28〜48` / PNG `24〜42`・上限 `96` 維持）へ最適化し、全 7 料理が 57.8〜72.1s で安定完走することを確認。

### 6.1. Wave 5 最終実測結果（本番 2 並列・90 秒タイムアウト 0・7/7 完走）

| 料理 | 時間 | パーツ（`box` 比率） | Quads（W4比） | 埋没・めり込み | 視覚パトロール W5 Final |
|---|---:|---|---:|---:|---|
| 豚骨チャーシューメン (`ramen`) | 69.8s | 47（`box=29` / 62%） | 734（2,548→1/3.5） | 0 / 0 | **PASS**（P0:0 P1:0 P2:2） |
| 豪華フルーツパフェ (`parfait`) | 63.9s | 48（`box=28` / 58%） | 816（2,354→1/2.9） | 0 / 0 | **PASS**（P0:0 P1:0 P2:0） |
| 特選ふぐ刺し＆握り寿司 (`board`) | 72.1s | 45（`box=35` / 78%） | 502（2,634→1/5.2） | 0 / 0 | **PASS**（P0:0 P1:0 P2:0） |
| 鉄板目玉焼きハンバーグ (`skillet`) | 66.5s | 47（`box=33` / 70%） | 648（2,790→1/4.3） | 0 / 0 | **PASS**（P0:0 P1:0 P2:1） |
| マルゲリータピザ (`plate`) | 57.8s | 44（`box=31` / 70%） | 562（3,934→1/7.0） | 0 / 0 | **PASS**（P0:0 P1:0 P2:0） |
| 苺ショートケーキ (PNG→3D) | 60.3s | 40（`box=24` / 60%） | 624（3,214→1/5.2） | 0 / 0 | **PASS**（P0:0 P1:0 P2:1） |
| 握り寿司 (PNG→3D) | 68.6s | 39（`box=33` / 85%） | 450（3,996→1/8.9） | 0 / 0 | **PASS**（P0:0 P1:0 P2:1） |

### 6.2. Wave 5 品質ゲート証跡
- **単体テスト＆ビルド（`--rerun-tasks`）**: 156 スイート・**907/907 PASS**（`fugu-cooking` 215 / `fugu-companion-client` 461 / `fugu-companion-fabric` 231）— [2026-12-13-B-246-unit-tests.txt](../audits/2026-12-13-B-246-unit-tests.txt)
- **独立コードパトロール（全件 `PASS`・最終 `P0=0 / P1=0 / P2=0`）**: [cooking W5](../audits/2026-12-13-B-246-patrol-cooking-w5.md) / [cooking W5.1](../audits/2026-12-13-B-246-patrol-cooking-w51.md) / [client W5](../audits/2026-12-13-B-246-patrol-client-w5.md)
- **独立視覚パトロール W5 Final（Vision 40 枚目視）**: **`PASS`（`P0=0 / P1=0 / P2=5`）** — [visual-audit-w5-final.md](../audits/2026-12-13-B-246-visual-audit-w5-final.md)（Part 1: [w5-part1](../audits/2026-12-13-B-246-visual-audit-w5-part1.md)）

---

## 7. Wave 6「真・Minecraft ボクセル化（Before のマイクラ感 × 今のリッチ品質）」設計（2026-12-13 ユーザーフィードバック対応）

Wave 5 確認にてユーザーより「今のやつと Before を足したぐらいのクオリティが良い。マイクラ感が変に薄れてる」とのフィードバックを受領。
マイクラ感が薄れていた原因（8 角斜めテーパー器・斜め三角多面体の `cone`/`dome`/`sphere`・プラスチック鏡面光沢 `spec`・1/128 ブロック相当の極小砂粒・自由角度の多用）を解消しつつ、現在の強み（埋没/めり込みゼロ、一目で判別できる豊かな構成、清潔な発色、自動はみ出し防止フィット、2× SSAA）を融合させる：

1. **全 5 プリミティブを 100% 重なりゼロの直方体ボクセル段積み化（`DishVoxelMeshBuilder`）**:
   - `box`（1 ボックス = 6 quads）に加え、`disc` を 3 ボックスの非重複ドット円（18 quads・楕円 `w!=d` 対応・Z ファイティング 0）、`dome` を 3 段ステップド・ボクセルドーム（7 ボックス = 42 quads）、`sphere` を 3 段ボクセル球（5 ボックス = 30 quads）、`cone` を 3 段ステップド・ボクセル円錐（尖り 7 ボックス = 42 quads / 切頭 9 ボックス = 54 quads）へ刷新。
   - すべての面が `addBox` 経由の厳密外向き CCW・非退化・有限値となり、斜め三角ポリゴンを一切使わず B-185 定番モデルと同一の Minecraft ブロック造形言語に統一。
2. **全 7 器をステップド・ブロック器（非重複ドット円段積み＋8 ボックス完全密着ピクセル円環壁）へ刷新（`DishVoxelMeshBuilder`）**:
   - 斜めスロープ（`addFrustum`）を廃止し、`PLATE` / `RAMEN` / `SKILLET` / `DONABE` / `CAULDRON` / `PARFAIT` を水平・垂直のブロック段積み＋中空ピクセル円環リム壁で構成（`PARFAIT` は中空半透明ガラス壁越しに不透明デザート層が透ける構造）。
   - `foodFloorY` / `vesselTopY` / `vesselMaxTopY`、`DONABE` 脚なし（`y < 0.12` 底段 `r=0.25` で `hasLegLikeQuad == false` 保証）、`CAULDRON` 4 脚、`RAMEN`/`SKILLET` 無減光 `fillColor`、`PARFAIT` `alpha=195` ハイライト縁、`BOARD` 下駄・木目をすべて維持。
3. **プラスチック光沢の撤廃（`spec = 0`）＆ Minecraft 標準パキッと陰影（`DishVoxelMeshBuilder` / `DishPreviewRasterizer`）**:
   - `directionalShade` を上 `1.00f` / 南北 `0.82f` / 東西 `0.68f` / 底 `0.55f` へ調整し、面の角コントラストを明瞭化。
   - `DishPreviewRasterizer` の鏡面光沢 `spec` を完全撤廃（`0.0`）し、`factor = 0.88 + 0.16 * diffuse` で二重減光を防ぎつつマットな Minecraft ブロック質感を実現（2× SSAA・自動フィット・過大サイズ防御・`outA == 0` ゼロ化は完全維持）。
4. **Blockbench 基準プロンプト（`CookingVisualAiClient`）**:
   - 推奨パーツ数をペア生成 `24〜42パーツ` / PNG→3D `20〜36パーツ`（上限 `96`・最小クランプ `0.008` は後方互換維持）へ調整し、1 つひとつの具材にマイクラらしい塊感を持たせる。
   - 薬味・種・胡椒・ネギは極小砂粒ではなくマイクラのドット粒サイズ（`0.018〜0.032` の小 `box`）で親具材表面に密着、傾き（`rx`/`rz`）は基本 `0°`・アクセントのみ `±22.5°`/`±45°` 中心を推奨。
5. **Wave 6.1〜6.2 精密仕上げ（パトロール全指摘ゼロ化）**:
   - `addVesselWallRing` を `addVesselDisc5(rIn)`（5 帯 `0.56 / 0.82 / 1.00`）と隙間 0・交差 0 で厳密一致する **7 帯 Z 分割・非重複 12 ボックス壁リング** へ刷新し、全丸器の俯瞰四隅スリット／黒四角と液面内部交差を一括ゼロ化。
   - `PARFAIT` 内部デザート層（`r=0.165 / 0.168 / 0.218`）の半透明ガラス壁との全周非交差クリアランス（`>= 0.012f`）、`addLocalBox` 下限 `0.0002f`（最小 `0.008f` 時の帯重複ゼロ）、`addCone` 尖り閾値統一（`<= 0f`）、およびピザ耳等の軸平行 `disc` 重ね＆Y 段差プロンプト強化を反映し回帰テスト 4 件を追加。

### 7.1. Wave 6 最終実測結果（本番 2 並列・90 秒タイムアウト 0・7/7 一発完走）

| 料理 | 時間 | パーツ（`box` 比率） | Quads | 埋没・めり込み | 視覚パトロール W6 Final |
|---|---:|---|---:|---:|---|
| 豚骨チャーシューメン (`ramen`) | 71.9s | 41（`box=34` / 83%） | 726 | 0 / 0 | **PASS**（P0:0 P1:0 P2:1・四隅黒四角消滅） |
| 豪華フルーツパフェ (`parfait`) | 62.4s | 37（`box=24` / 65%） | 978 | 0 / 0 | **PASS**（P0:0 P1:0 P2:0） |
| 特選ふぐ刺し＆握り寿司 (`board`) | 80.2s | 42（`box=28` / 67%） | 600 | 0 / 0 | **PASS**（P0:0 P1:0 P2:0） |
| 鉄板目玉焼きハンバーグ (`skillet`) | 76.4s | 40（`box=32` / 80%） | 576 | 0 / 0 | **PASS**（P0:0 P1:0 P2:0・四隅暗四角消滅） |
| マルゲリータピザ (`plate`) | 74.2s | 39（`box=30` / 77%, `disc=7`） | 522 | 0 / 0 | **PASS**（P0:0 P1:0 P2:0・100% 軸平行刷新） |
| 苺ショートケーキ (PNG→3D) | 53.7s | 43（`box=37` / 86%） | 594 | 0 / 0 | **PASS**（P0:0 P1:0 P2:1・白皿四隅完全密着） |
| 握り寿司 (PNG→3D) | 83.7s | 30（`box=30` / 100%） | 240 | 0 / 0 | **PASS**（P0:0 P1:0 P2:1） |

### 7.2. Wave 6 品質ゲート証跡
- **単体テスト＆ビルド（`--rerun-tasks`）**: 156 スイート・**911/911 PASS**（`fugu-cooking` 215 / `fugu-companion-client` 465 / `fugu-companion-fabric` 231）— [2026-12-13-B-246-unit-tests.txt](../audits/2026-12-13-B-246-unit-tests.txt)
- **独立コードパトロール（最終全件 `PASS`・`P0=0 / P1=0 / P2=0`）**: [cooking W6](../audits/2026-12-13-B-246-patrol-cooking-w6.md) / [cooking W6.2](../audits/2026-12-13-B-246-patrol-cooking-w62.md) / [client W6 R1](../audits/2026-12-13-B-246-patrol-client-w6.md) / [client W6 R2](../audits/2026-12-13-B-246-patrol-client-w6-r2.md)
- **独立視覚パトロール W6 Final（Vision 42 枚目視）**: **`PASS`（`P0=0 / P1=0 / P2=3`）** — [visual-audit-w6-final.md](../audits/2026-12-13-B-246-visual-audit-w6-final.md)（R1: [part1](../audits/2026-12-13-B-246-visual-audit-w6-part1.md) / [pizza](../audits/2026-12-13-B-246-visual-audit-w6-pizza.md)）

---

## 8. 実機検証・クローズ証跡（2026-12-13 `slot-3`）

- **2-Bot ライブテスト（`live-test.ps1 -Scenario b185-cooking`・2 回連続 PASS）**:
  - 1 回目: `distribution/spikes/evidence/live-test/20261213-192357-slot-3-p36832-b185-cooking.json`（`pass=true`, `steps=10`, `fuguVia=0`, 復元 SHA-256 一致）
  - 2 回目: `distribution/spikes/evidence/live-test/20261213-192645-slot-3-p35060-b185-cooking.json`（`pass=true`, `steps=10`, `fuguVia=0`, 復元 SHA-256 一致）
- **実 26.2 Fabric クライアントテスト（`real-client-test.ps1 -Scenario cooking-ui`・PASS）**:
  - 証跡: `distribution/spikes/evidence/real-client/20261213-193610-slot-3-p28312-cooking-ui/report.json`（`pass=true`, 11/11 ステップ PASS, `fuguErrors=0`, OpenGL スクショ 10 枚, 復元 SHA-256 一致）
  - 独立視覚パトロール（OpenGL 10 枚直接目視）: **`PASS`（`P0=0 / P1=0 / P2=0`）** — [2026-12-13-B-246-real-client-visual-audit.md](../audits/2026-12-13-B-246-real-client-visual-audit.md)
- **クローズ判定**: 全単体テスト・独立コード＆視覚パトロール・実ローカル LLM 7 料理ベンチマーク・2-Bot ライブテスト 2 連 PASS・実 26.2 クライアント OpenGL 実機監査のすべてを合格したため **`CLOSED`** とする。
