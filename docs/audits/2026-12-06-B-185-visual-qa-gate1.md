# B-185 (`fugu-cooking`) Wave 1A 3D リソースパック 独立パトロール＆Visual QA Gate #1 監査報告

- **監査日**: 2026-12-06
- **監査担当**: 独立パトロール＆Visual QA（Gemini 4 Neon）
- **対象**: `distribution/resourcepack/fugu-cooking/`、`distribution/resourcepack/FuguCooking3D.zip`、`distribution/spikes/cooking-models/generate_cooking_models.py`、3D プレビュー画像 3 枚
- **契約正本**: `docs/audits/2026-12-06-B-185-design.md` §2

---

## 総合判定

- **最終判定（Round 2）**: **`PASS`**（Gate #1 合格・Wave 1A 完了承認）
- **最新指摘件数（Round 2）**: **P0: 0 件 / P1: 0 件 / P2: 3 件**
- **履歴**:
  - Round 1: `FAIL`（P0: 0 / P1: 7 / P2: 9）— 設置用 `iron_skillet` 木柄逆回転（`min_y = -1.42`）と外観・識別性・減量視認性の P1 計 7 件を指摘。
  - **Round 2**: **`PASS`（P0: 0 / P1: 0 / P2: 3）** — P1 全 7 件＋主要 P2 の解消を目視＆機械検証の両面で確認、新規退行 0 件・全 106 モデル回転後 `min_y >= 0.0`・最新 `FuguCooking3D.zip` 整合確認済み（詳細は §5）。

> **目視監査エビデンス注記**: OpenCode テキストブリッジの `read` が画像非対応を返したため、ネイティブ画像読込対応の `gemini-4-neon-high`（`read_only` モード）により 3 枚の PNG を直接目視検査し、さらに全所見を実 JSON ジオメトリ・体積・生成スクリプトと突き合わせて裏取りした。

---

## 1. Minecraft 26.2 規格＆機械検証結果（全 106 モデル）

| チェック項目 | 結果 | 実測値・詳細 |
|---|---|---|
| `pack.mcmeta` | **PASS** | `min_format: 88, max_format: 88`、UTF-8（BOM なし、102 bytes） |
| 必須 106 モデル網羅 | **PASS** | `items/*.json` 106 / `models/item/*.json` 106 / `textures/item/*.png` 106（欠落 0・余剰 0） |
| `items/<id>.json` 契約形式 | **PASS** | 106/106 件が `{"model":{"type":"minecraft:model","model":"fugu_cooking:item/<id>"}}` に完全一致 |
| テクスチャ実在・PNG 規格 | **PASS** | 106/106 件すべて有効な `128x128`（2 の冪・正方形）PNG、参照切れ・未定義変数 0 件 |
| Element `from`/`to` 範囲 | **PASS** | 全要素が `[-16, 32]` 範囲内（範囲外 0・反転 `from > to` 0・退化平面 `from == to` 0・完全重複 Box 0） |
| 回転制約（単一軸＆角度） | **PASS** | 全回転要素が単一軸 `{x, y, z}` かつ `{-45, -22.5, 0, 22.5, 45}` のみ（違反 0 件） |
| UV / Face 範囲 | **PASS** | 全 UV が `[0, 16]` 内、Face 名・参照変数エラー 0 件 |
| `FuguCooking3D.zip` 整合 | **PASS** | 562,336 bytes / 319 エントリ / バックスラッシュ `\` **0 件** / ディスクとの差分 0 bytes |
| `display` 変換キー網羅 | **PASS** | 全 106 モデルに `gui`, `ground`, `firstperson_righthand`, `thirdperson_righthand`, `fixed` の 5 種を設定済み、translation/scale 範囲違反 0 件 |
| GUI 16×16 スロット収まり | **PASS** | MC 実変換（`translate * Rx * Ry * Rz * scale`）での最大投影範囲 `[-7.47, 7.47]`（`feast_fugu_nabe_party_full`）、スロット見切れリスク 0 件 |
| 設置モデル底面 `y=0`・中心 `(8,0,8)` | **FAIL (P1)** | 作物 24 種・大皿 18 種・器 11 種はすべて回転後 `min_y = 0.0`・中心 `(8,0,8)` 準拠。**ただし `iron_skillet` は木柄回転符号ミスにより回転後 `min_y = -1.42`（床下埋まり）**。`iron_skillet_toss` も柄先が `min_y = -0.27`（軽微）、食材 `ing_truffle` は切片が `min_y = -0.38` |

### 段階変化の定量確認（参考実測）
- **作物 6 種（`stage 0 → 1 → 2 → 3`）**: 高さは全種とも `4.34 → 6.37 → 8.11〜10.5 → 12.2〜14.5` と段階成長。ただし 6 種すべて `stage_0`（11 要素 / vol 162.0）と `stage_1`（14 要素 / vol 189.0）が同一形状、`crop_chili_stage_3` は 10 要素と少なめ。
- **ごちそう大皿 6 種（`full → mid → low` 総体積比）**:
  - `celebration_cake`: `689.0 → 393.9 (-43%) → 255.3 (-63%)`
  - `roast_beef_platter`: `380.7 → 241.3 (-37%) → 161.2 (-58%)`
  - `demon_king_feast`: `448.1 → 337.7 (-25%) → 269.0 (-40%)`
  - `fugu_nabe_party`: `628.9 → 523.7 (-17%) → 432.2 (-31%)`（取り皿 3→1→0）
  - `seafood_funamori`: `471.2 → 387.3 (-18%) → 346.7 (-26%)`（舟上の刺身が明確減少）
  - **`starlight_tea_set`**: `347.7 → 312.4 (-10%) → 290.6 (-16%)` ← **減少幅が他 5 種比で突出して小さく、目視所見と一致**
- **AI 大皿器（`vessel_platter → mid → low`）**: `357.5 → 254.9 (-29%) → 203.1 (-43%)`（肉塊 4→2→1・ソース跡 0→2→3 で良好）

---

## 2. 3 枚の 3D プレビュー画像 目視所見

### 画像 1: `docs/audits/assets/b185/preview_utensils_crops.png`（1420×1394 / 器具・作物・種・食材・調味料 49 セル）
- **良かった点**:
  - `iron_skillet` / `iron_skillet_toss` は鋳鉄パン＋木柄の識別性が高く、`toss` の宙に舞う具材・焼き色粒の演出も明快。
  - 作物では `rice`（水田表現→黄金稲穂）、`onion`（白球根→黄土色玉ねぎ＋太い緑葉）、`tea_leaf`（濃緑ドーム＋黄緑新芽）、`herb`（青緑葉＋紫花穂）の成長差と種別差別化が非常に優秀。
  - 食材の `wagyu_sirloin`（まな板＋霜降り）、`tonkotsu_bacon`（赤白縞）、`chili`（曲がった赤実＋緑ヘタ）、`rock_salt`（ピンク結晶）、`aged_cheese`（穴あきカット）、調味料の `secret_dashi` / `special_spice` は出来が良い。
  - モデル切れ・文字被り・空白欠損・テクスチャ抜けなし。
- **気になる点**:
  - **[P1] `iron_skillet` の木柄が下向きに傾き床下へ潜る**（幾何監査で `min_y = -1.42` 確認）。側面図での通常 vs あおり本体の傾き差も控えめに見える一因になっている。
  - **[P1] `seed_tomato` と `seed_chili` がほぼ同一に見える**（同じ茶紙袋＋同系色の赤帯）。
  - **[P1] `ing_truffle` が黒潰れ気味**で輪郭・断面マーブルが読み取りにくい。
  - **[P1] `ing_dashi_kombu` が「緑の皿に乗った豆腐・餅・バター」に見える**（濃緑シート上の真っ白な四角塊）。
  - **[P1] `crop_chili_stage_3` の実が小さな赤点に留まり、`crop_tomato_stage_3` と紛らわしい**。
  - [P2] 黒系素材（`iron_skillet` / `seasoning_gold_leaf` の黒漆箱）の輪郭が暗背景に沈みやすい、`seed_rice`/`seed_onion` の色帯対比が弱め、作物 S0〜S1 が 4 種ほぼ同一形状。

### 画像 2: `docs/audits/assets/b185/preview_dishes_showcase.png`（1200×1094 / 定番料理 30 種）
- **良かった点**:
  - 全 30 種が破綻・見切れ・文字被りなく描画されている。
  - 立体造形系が非常に高水準: `#9 dish_cheeseburger`（胡麻バンズ・層・添えポテト）、`#22 dish_matcha_parfait`（脚付きグラス多層＋チェリー＋菓子棒）、`#14 dish_lumberjack_pancake`、`#15 dish_honey_toast`、`#21`/`#23`/`#24` ドリンク 3 種の差別化、`#5 dish_grilled_salmon_set`、`#16 dish_adventurer_bento`、`#8 dish_lava_steak`、`#11 dish_secret_curry`、`#19 dish_rich_pudding`、`#27`〜`#29` は食欲をそそり一目で料理名が連想できる。
- **気になる点**:
  - **[P1] `#10 dish_katsudon` がカツ丼に見えない**: 黄色い平らな卵板（`y=4.9..5.4`）がカツ 4 切れ（`y=3.7..5.1`）を蓋のように覆い隠しており、「厚焼き玉子／揚げ出し豆腐」に誤認される。
  - [P2] 和食・丼・プレート系に四角い浅鉢/角皿が集中（`#2 kaisendon` / `#4 miso_soup` / `#7 fugu_ramen` の黒赤角鉢被り、`#1 fugu_sashimi` / `#18 mushroom_cream` の白皿×白具材で低コントラスト）。
  - [P2] `#25 dish_demon_king_feast` が肉 1 塊で `#8 lava_steak` と印象被り（画像 3 の大皿版ほどの豪華さがない）、`#13 dish_miners_stew` 右下の薄茶パーツの役割が曖昧、`#17 apple_pie` / `#20 berry_tart` がやや平たい。

### 画像 3: `docs/audits/assets/b185/preview_feasts_progressive.png`（1200×1094 / ごちそう大皿 6 種×3 ＋ AI 創作器 11 種）
- **良かった点**:
  - 大皿 6 種のうち 5 種（`demon_king_feast` 骨付き肉 6→4→2＋ソース跡、`fugu_nabe_party` 具材減＋取り皿 3→1→0＋LOW お玉、`roast_beef_platter` 山盛り肉→半減→数切れ＋肉汁跡、`seafood_funamori` 刺身ぎっしり→氷面露出→1〜2 切れ、`celebration_cake` 2 段ホール→断面露出→残り 1 カット＋苺クズ）はいずれも**食べ進み演出が抜群**。
  - AI 創作器 9 種は `vessel_donabe` / `vessel_funamori` / `vessel_dessert` / `vessel_drink` / `vessel_skillet_plate` の識別性が明快で、`vessel_platter → mid → low` も肉塊 4→2→1＆ソース跡 0→2→3 で分かりやすい。
  - **`vessel_bizarre` の珍味感・ゲテモノ感が非常に良好**: 濃紫縁の器＋毒々しい蛍光黄緑の液体＋紫斑点＋中央から突き出す怪しい白キノコ/突起により、他の「美味しそうな器」と一線を画す不気味コミカルさが一目で伝わる。
- **気になる点**:
  - **[P1] `feast_starlight_tea_set` の `full → mid → low` 変化量が明らかに弱い**: 3 段スタンドと大型ティーポットが全段階で大きく残るうえ、`mid`/`low` で残る菓子が下段（`y=2.6`）中心のため中段皿に隠れ、特に `mid → low` の差が微細（体積比でも `-10%` / `-16%` 止まり）。
  - [P2] 5 行目で `vessel_platter` と `vessel_platter_mid`/`low` の間に `vessel_bizarre` が挟まり比較しづらい、`vessel_bowl`/`vessel_ramen` の浅い正方形ベース被り。

---

## 3. P0 / P1 指摘事項と具体的修正指示

### P0（0 件）
- なし

### P1（7 件 — Gate #1 合格のため全件修正必須）

1. **[P1-1 / 幾何＆設置バグ] `iron_skillet` 木柄の下向き逆回転による床下埋まり（`min_y = -1.42`）**
   - **原因**: `generate_cooking_models.py` L526 `h_rot = ((8.0, y_off + 1.7, 13.4), "x", 22.5)`。MC 右手系 X 軸回転では `+z` 方向（`z = 13.4..20.6`）の柄に対し `+22.5°` が**下向き（`-y`）**になり、先端が `y = -1.42` まで床／焚き火ブロックへめり込む。`iron_skillet_toss` も柄先が `y = -0.27` まで微沈下している。
   - **修正指示**:
     - `build_skillet(False)` の木柄・吊り環回転を **`angle = -22.5`** に反転させ、柄が自然に上向き（`min_y = 0.0`, 柄先 `y ≈ 4.1`）になるよう修正する。
     - `build_skillet(True)` は `y_off` を `1.6 → 2.0`（回転原点 `y` も `2.0 → 2.4`）へ上げて全頂点 `y >= 0.0` を保証し、通常 vs あおりの角度差を側面から一目で分かるようにする。

2. **[P1-2 / 画像 1] `seed_tomato` と `seed_chili` の識別困難**
   - **原因**: `build_seed`（L662–682）で両者とも同じ茶袋・緑紋章に近似赤色帯（`#E03128` vs `#D91E2A`）のみのため判別不能。
   - **修正指示**: 帯色の差別化（例: `seed_chili` は炎オレンジ赤 `#F26419` 帯＋袋前面に細長い唐辛子モチーフ、`seed_tomato` は丸い赤実＋明るい緑ヘタ紋章、または袋の折り返し/紐色差）を入れ、インベントリ内で即座に見分けられるようにする。

3. **[P1-3 / 画像 1] `ing_truffle` の黒潰れ・低コントラスト（＋切片 `min_y = -0.38`）**
   - **原因**: `build_ingredient("truffle")`（L778–786）の本体色 `#241F21` が暗すぎて輪郭と質感が沈み、切り口マーブルも目立たない。また回転切片が `y = -0.38` に沈む。
   - **修正指示**: 外皮の明度差・ゴツゴツしたハイライト（`#3A3034` / `#6E5E64` 程度）を引き上げ、クリーム色の大理石模様断面（`#E5D7C8` 筋）を正面・上面から大きく見える配置へ調整（かつ切片を `y >= 0.0` へ引き上げ）。必要なら淡色の紙敷き/木片に乗せて暗背景での輪郭を確保する。

4. **[P1-4 / 画像 1] `ing_dashi_kombu` が豆腐・餅・バターに見える**
   - **原因**: `build_ingredient("dashi_kombu")`（L772–777）が緑シート 2 枚の上に厚みのある真っ白な四角塊（`#E8EDE1`）を乗せた 3 要素構成で、昆布の白粉ではなく別食材に見える。
   - **修正指示**: 真っ白な四角塊を廃止し、細長く折りたたんだ／束ねた濃緑〜暗オリーブの乾燥昆布リボン複数枚＋細い縛り紐で構成し、旨味の白粉はテクスチャ上の控えめな点描・薄霜として表現する。

5. **[P1-5 / 画像 1] `crop_chili_stage_3` の実の視認性不足＆`crop_tomato_stage_3` との類似**
   - **原因**: `build_crop("chili", 3)`（L627–636）は葉ブロック 2 つが大きく、細い実（`1.0×2.6×1.0`）の大半が葉に埋もれて「緑の茂み＋赤い点」に見え、トマト S3 と紛らわしい。
   - **修正指示**: 葉の塊を少し細身・開帳型に整理し、外側へはっきり垂れ下がる細長・やや反った赤＆橙赤の唐辛子（2 段折れシルエット等）を複数本見せることで、丸い実のトマト S3 と一目で区別できるようにする。

6. **[P1-6 / 画像 2] `#10 dish_katsudon` が厚焼き玉子／揚げ出し豆腐に見える**
   - **原因**: `build_dish("katsudon")`（L953–960）で `b.box(5.2, 4.9, 5.4, 10.8, 5.4, 10.6, egg)` の一枚板が下のカツ 4 切れ（`y=3.7..5.1`）を上面から丸ごと覆っている。
   - **修正指示**: カツの切り身（濃い狐色衣＋断面）を卵とじ面より高く突出させて切り目を見せ、卵とじはカツの隙間・周囲へ不規則に絡むパーツとして配置し、丼器も和風黒赤/藍系にしてカツ丼らしさを明確化する。

7. **[P1-7 / 画像 3] `feast_starlight_tea_set` の `full → mid → low` 減少変化量不足**
   - **原因**: `build_feast("starlight_tea_set", stage)`（L1273–1302）で 3 段スタンド＋大型ポットが全段階不変で、菓子配列 `pastries[:keep]`（7→3→1）が下段中心に残るため中段皿に隠れ、体積減少が `-10% / -16%` に留まる。
   - **修正指示**: `full` で上段・中段・下段すべてに華やかな菓子（最上段に星形/金装飾ケーキ等）＋ティーカップ 2 客を満載し、`mid` で上段菓子とカップ 1 客を減らして明確に半分感、`low` で上段を完全に空（食べかすのみ）・中段もほぼ空・カップ 0 客・ポット蓋をずらす等、他 5 種と同等（総体積 `-30%` 以上または可食部 `-70%` 以上）の視覚的減少差を作る。

---

## 4. P2 改善提案（9 件・任意／余力対応）

1. **黒系モデルの輪郭・ハイライト補強**: `iron_skillet` 系、`seasoning_gold_leaf`（黒漆箱＋金箔面積拡大）、`#12 dish_yakitori_platter`、`#13 dish_miners_stew`、`vessel_skillet_plate` の明度・縁ハイライトを微増。
2. **種袋の追加差別化**: `seed_rice`（黄帯）と `seed_onion`（薄ベージュ帯）の袋地色とのコントラスト改善。
3. **和食・丼器のシルエット多様化**: `#2 kaisendon` / `#4 miso_soup` / `#7 fugu_ramen` / `vessel_bowl` / `vessel_ramen` の浅い角鉢被りを緩和（汁椀の丸み・ラーメン丼の深さ表現）。
4. **白皿×白具材の対比改善**: `#1 dish_fugu_sashimi`（濃色皿＋放射状のてっさ盛り強化）、`#18 dish_mushroom_cream`、`#6 dish_taimeshi`。
5. **`#25 dish_demon_king_feast` アイコンの豪華さ補強**: 画像 3 の骨付き肉大皿と印象を揃え、`#8 lava_steak` との差を明確化。
6. **`#13 dish_miners_stew` 右下薄茶パーツの整理**: パンなら明確に分離、持ち手なら左右対称化。
7. **作物 S0〜S1 の微細な種別差**: `tomato` / `onion` / `chili` / `herb` の初期芽の色味や配置にわずかな個体差を付与。
8. **`#17 apple_pie` / `#20 berry_tart` / `#30 starlight_tea_set` の立体感強化**: パイ・タルトの縁厚み補強、ティーセット小物の整理。
9. **画像 3 のプレビュー並び順整理**: 5 行目で `vessel_platter` / `mid` / `low` を連続配置する（`vessel_bizarre` はそのまま優秀、任意で泡・目玉パーツ追加可）。

---

## 5. Round 2 再監査結果（最終判定: `PASS`）

- **再監査日**: 2026-12-06
- **最終判定**: **`PASS`（P0: 0 件 / P1: 0 件 / P2: 3 件）**
- **対象成果物**:
  - `distribution/resourcepack/FuguCooking3D.zip`（567,928 bytes / 319 エントリ / バックスラッシュ `0` 件 / ディスク差分 `0` bytes / SHA-1: `5c92e2a5e2f9a4b233cf980d583d0eac814163f6`）
  - 再生成プレビュー 3 枚（`preview_utensils_crops.png` 286,282 B / `preview_dishes_showcase.png` 246,930 B / `preview_feasts_progressive.png` 174,844 B）— ネイティブ画像読込対応の `gemini-4-neon-high`（`read_only`）による新規セッション直接目視＋全 106 モデル機械検証

### 5.1 Minecraft 26.2 規格＆幾何検証（再確認）
- `pack.mcmeta`: `min_format: 88, max_format: 88`（UTF-8 BOM なし）— **PASS**
- 必須 106 種網羅（`items/*.json` 106 / `models/item/*.json` 106 / `128x128` PNG 106、欠落・余剰 0）— **PASS**
- JSON スキーマ・Bounds `[-16,32]`・反転/退化/重複 Box・回転制約（単一軸＆`{-45,-22.5,0,22.5,45}`）・UV `[0,16]`・テクスチャ参照・`display` 5 キー: **全エラー 0 件** — **PASS**
- 回転後頂点 `min_y < 0` モデル: **`0` 件**（全 106 モデルが `y >= 0.0` を厳守）— **PASS**
- GUI 16×16 スロット投影最大範囲: **`[-7.81, 7.81]`**（`dish_demon_king_feast`、見切れリスク `0` 件）— **PASS**

### 5.2 Round 1 P1 7 件の解消確認

| # | 対象 | Round 2 実測・目視確認結果 | 判定 |
|---|---|---|---|
| P1-1 | `iron_skillet` / `iron_skillet_toss` | `iron_skillet` は `rot=('x', -22.5)` へ修正され `y = 0.00..4.82`（木柄が自然に上向き）、`iron_skillet_toss` は `y = 1.03..12.95`（全体仰角＋具材跳ね上がり）。側面図でも姿勢差が一目瞭然 | **解消 (PASS)** |
| P1-2 | `seed_tomato` vs `seed_chili` | `seed_tomato`（生成り地＋赤帯＋緑アクセント）vs `seed_chili`（濃い橙茶地＋鮮橙赤帯）で即座に識別可能。他 4 種（`rice` / `onion` / `tea_leaf` / `herb`）も袋地×帯色で全 6 種混同なし | **解消 (PASS)** |
| P1-3 | `ing_truffle` | `n=9`, `y = 0.00..5.60`。木製台座上に凹凸ある外皮とクリーム〜暗褐色の断面マーブル模様が明瞭に視認でき、黒潰れ・床沈みともに解消 | **解消 (PASS)** |
| P1-4 | `ing_dashi_kombu` | `n=5`, `y = 0.00..2.25`。折り重ねた深緑〜黒緑の昆布束をクリーム帯紐で結束した造形＋微細な白点表現となり、豆腐・バター誤認は完全解消 | **解消 (PASS)** |
| P1-5 | `crop_chili_stage_3` | `n=19`（`10 → 19`）, `y = 0.00..12.60`。緑葉の外側・下側へ細長い赤〜橙赤の唐辛子が垂れ下がり、丸実の `crop_tomato_stage_3` と明確に区別可能 | **解消 (PASS)** |
| P1-6 | `#10 dish_katsudon` | `n=20`, `y = 0.00..6.50`。黒×赤縁丼の上に狐色の衣＋4〜5 本の切れ目入りトンカツ切り身が突出し、周囲の卵とじ・中央の緑薬味と合わせてカツ丼と明確に認識可能 | **解消 (PASS)** |
| P1-7 | `feast_starlight_tea_set` | `full`（65 要素 / vol `461.1` / `y=12.8`）→ `mid`（45 要素 / vol `359.8` `-22%` / `y=10.6`）→ `low`（32 要素 / vol `307.1` `-33%` / `y=9.0`）。最上段主菓子・中段菓子・手前カップ/小菓子が段階的に消えて空皿面が露出し、視認性十分 | **解消 (PASS)** |

### 5.3 主要 P2 改善＆退行チェック
- **改善確認**: `#1 dish_fugu_sashimi`（青白菊文様皿＋花びら状の白身＋中央薬味＆小鉢）、`#13 dish_miners_stew`（石ボウル＋具材＋右横の添えパン）、`#18 dish_mushroom_cream`（キノコスパイス模様＋パセリでコントラスト向上）、`#25 dish_demon_king_feast`（黒×金縁プレート＋骨付き肉 3 本で迫力増）、画像 3 の 5 行目配置（`vessel_drink → vessel_bizarre → vessel_platter → vessel_platter_mid → vessel_platter_low` へ整列）がいずれも改善を確認。
- **退行チェック**: 3 枚すべてでモデル切れ・欠損・文字被り・テクスチャ抜け・既存良モデル（ごちそう大皿 5 種、`vessel_bizarre`、定番立体料理等）の品質低下は **0 件**。

### 5.4 残存 P2（3 件・Wave 1A 非ブロッカー）
1. `[画像 1] iron_skillet`: 暗背景上では空パン状態の黒鋳鉄輪郭がやや沈み気味（縁ハイライトを微増するとさらに見やすい）。
2. `[画像 1] crop_onion_stage_1 / stage_2`: S1→S2 の成長差分がやや控えめ（S0→S1・S2→S3 は明瞭）。
3. `[画像 2] #30 dish_starlight_tea_set`: 大皿設置版（3 段スタンド）に対し単体料理版は平置きトレイ型でシルエット差がやや大きい（破綻ではなく意匠差）。
