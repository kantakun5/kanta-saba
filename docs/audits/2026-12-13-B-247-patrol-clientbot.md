# B-247 独立コードパトロール監査レポート（clientBot）

- **対象日**: 2026-12-13
- **対象バッチ**: B-247（実機ショーケース撮影モード）
- **監査対象ファイル**: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CookingUiBotScenario.java`（`git diff` のみ）
- **判定**: **FAIL**
- **検出件数**: `P0: 1` / `P1: 0` / `P2: 2`

---

## 1. チェック項目別サマリ

| # | チェック項目 | 判定 | 概要 |
|---|---|---|---|
| 1 | 通常 `cooking-ui` モードの 100% 非破壊 | **PASS** | `showcaseMode == false` 時は既存フェーズ・出力ファイル名・アサーション・タイムアウト（`220_000L`）・クリーンアップが一切不変 |
| 2 | 本番 JAR 非混入 | **PASS** | 変更は `fugu-companion-fabric/src/clientBot/...` の 1 ファイルのみ。`src/main` / `src/client` は無変更 |
| 3a | 5 試作品ビジュアルキーの待機・タイムアウト | **PASS** | 5 キー全てを `hasVisual && resolve3dMesh != null` で判定、15 tick 毎に不足分を再要求、200 tick 超過で例外終了 |
| 3b | 6 器具＋魔王フルコース大皿の設置・スニーク制御 | **PASS** | `useItemOn` の引数・座標（上面中央・`Direction.UP`）は妥当。大皿時のみスニーク ON→2 tick 待機→設置→解除、異常時も `bestEffortCleanup` で解除 |
| 3c | 5 品の `item_display`・`glow_item_frame`・ドロップ `item` 召喚＆`SelectedItem` コピー | **FAIL (P0)** | `data modify entity` のターゲットセレクタが `distance=0.6` / `distance=0.75`（完全一致）になっておりコピーが全件失敗する。さらに `glow_item_frame` は実座標と原点の距離が約 `1.09` で `0.75` を超過 |
| 3d | 36 枚連写 `frames/rot_00.png`〜`rot_35.png` | **PASS** | `onEndTick` の `screenshotInFlight` 完了待ち・`%02d` 0 埋め・`Files.createDirectories` 完備 |
| 3e | クリーンアップ漏れなし | **PASS** | 通常終了・失敗時ともに `kill @e[tag=fugu_b247_showcase]`・`clearstations`/`clearfeasts`/`clearskillets`・ステージ全範囲 `fill ... air`・`clear @s`・スニーク解除・画面クローズを実施 |
| 3f | 人の OP 名・本番パス等の禁止事項なし | **PASS** | 該当文字列の混入なし（`this.user` 動的参照のみ） |

---

## 2. 指摘事項詳細

### [P0-1] `data modify entity` の `distance=` 指定が範囲記法（`..`）欠落かつ `glow_item_frame` の距離が半径超過

- **該当箇所**:
  - `CookingUiBotScenario.java:1254`（`tickShowcaseBanquetSetup` / `item_display`）
  - `CookingUiBotScenario.java:1265`（`tickShowcaseBanquetSetup` / `glow_item_frame`）
  - `CookingUiBotScenario.java:1317`（`tickShowcaseCloseupSetup` / `item`）
- **現象・原因**:
  1. Minecraft のターゲットセレクタにおいて `distance=0.6` / `distance=0.75` は「**ちょうど** 0.6 / 0.75 ブロック」の完全一致を意味する（以下を表すには `distance=..0.6` のように `..` が必須）。召喚直後の `item_display` や `item` は基準点からの距離が `0.0` のためセレクタに一切一致せず、`data modify entity` が全件不発となる。その結果、5 品の `item_display` とクローズアップのドロップ `item` は `visual_id` 無しの通常 `cooked_beef` のまま表示され、5 枚の `glow_item_frame` は空のままになる。
  2. さらに `summon minecraft:glow_item_frame <xBlock> 151 10302 {Facing:2b,...}` は壁面（北向き）へ吸着し、エンティティ実座標が `(xBlock + 0.5, 151.5, 10302.96875)` となる。セレクタ基準点 `(xBlock + 0.5, 151, 10302)` からの距離は `sqrt(0.5^2 + 0.96875^2) ≈ 1.09` ブロックとなり、`distance=..0.75` へ直しただけでは依然として範囲外で不一致となる。
- **修正案**:
  - `item_display`（L1254）・ドロップ `item`（L1317）: `distance=..0.6,sort=nearest,limit=1` へ変更。
  - `glow_item_frame`（L1265）: 基準点を実座標に合わせて `x=%.3f,y=151.5,z=10302.97,distance=..0.75,sort=nearest,limit=1`（または `y=151.5,z=10302.5,distance=..0.8,sort=nearest,limit=1`）へ変更するか、品目ごとの一意タグ（例: `fugu_b247_frame_0`〜`4`）で対象を一意指定する。

---

### [P2-1] キッチン撤去時に床ブロック `(10297, 149, 10302)` が `air` になり宴席撮影で床に 1 マス穴が残る

- **該当箇所**: `CookingUiBotScenario.java:1196`（`tickShowcaseKitchenShot`）
- **現象・原因**: `buildShowcaseCookingStage` で `y=149` を `minecraft:oak_planks` の床として敷設し、`buildShowcaseKitchen` で大鍋下の `(10297, 149, 10302)` のみ `campfire` へ置き換えている。その後 `tickShowcaseKitchenShot` で `setblock 10297 149 10302 minecraft:air` を実行するため、直後の宴席ショット（`02-world-ai-prototypes-banquet.png`）でテーブル左端の真横の床に 1 マス穴が開き、`y=148` の石が露出する。
- **修正案**: `setblock 10297 149 10302 minecraft:oak_planks` で床を復元する。

---

### [P2-2] 宴席 5 品の `/give` 到着確認なしに固定 `tickWait = 6` で `SelectedItem` コピーへ進む

- **該当箇所**: `CookingUiBotScenario.java:1221-1244`（`tickShowcaseBanquetSetup` `banquetStage == 1..2`）
- **現象・原因**: `tickShowcaseKitchenSetup` では `findFirstNonEmptySlot`＋40 tick タイムアウトでアイテム到着を検証しているが、`tickShowcaseBanquetSetup` では 5 連続 `give @s` 後に固定 `tickWait = 6` のみでスロット `0..4` を選択している。高負荷時に `/give` 同期が遅れると空スロットや別アイテムをコピーする恐れがある。
- **修正案**: `banquetStage == 2` で `visualKeyOf(player.getInventory().getItem(banquetDishIndex))` が `SHOWCASE_DISHES.get(banquetDishIndex).visualKey()` と一致するまで上限付き待機（例: 40 tick）を入れてから `setSelectedSlot` を行うとより堅牢。
