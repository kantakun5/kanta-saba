# B-247 独立コードパトロール再監査レポート（clientBot / r2）

- **対象日**: 2026-12-13
- **対象バッチ**: B-247（実機ショーケース撮影モード）
- **前回レポート**: `docs/audits/2026-12-13-B-247-patrol-clientbot.md`（FAIL: `P0: 1 / P1: 0 / P2: 2`）
- **監査対象ファイル（2 ファイル限定）**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CookingUiBotScenario.java`
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CookingShowcaseHelper.java`
- **判定**: **PASS**
- **検出件数**: `P0: 0` / `P1: 0` / `P2: 0`

---

## 1. 再確認チェック結果

| # | チェック項目 | 判定 | 確認内容・根拠 |
|---|---|---|---|
| 1 | 旧 P0: `distance=` 完全撤去＆固有タグ＋共通クリーンアップタグ統一 | **PASS** | 対象 2 ファイルで `distance=` の残存は 0 件。召喚時に `fugu_b247_showcase`＋固有タグ（`fugu_b247_disp_<idx>` / `fugu_b247_frame_<idx>` / `fugu_b247_drop`）を付与し、`CookingShowcaseHelper`（L15-29）の `data modify entity` が各固有タグ＋`limit=1` で対象を一意指定（NBT パスも `item` / `Item` / `Item` で正当）。`cleanupShowcaseStage`（L1698）で `kill @e[tag=fugu_b247_showcase]` により一括撤去可能。 |
| 2 | `CookingUiFabricContractTest.java:880` 整合・通常モード無改変・本番コード無変更 | **PASS** | `CookingUiBotScenario.java` 内の `set from entity @s SelectedItem` は L904 / L910 / L916 のちょうど 3 回で `CookingUiFabricContractTest.java:880-883` に整合（他アサーション L870-915 も不変）。`showcaseMode == false` の通常経路・タイムアウト・出力名・クリーンアップは無改変。`git status` 上もコード変更は `src/clientBot` 配下 2 ファイルのみで、`src/main` / `src/client` は無変更。 |
| 3 | 旧 P2-1: `(10297, 149, 10302)` の床復元 | **PASS** | `tickShowcaseKitchenShot`（`CookingUiBotScenario.java:1183`）で `setblock 10297 149 10302 minecraft:oak_planks` を実行し、大鍋下の `campfire` を床ブロックへ復元済み。 |
| 4 | 旧 P2-2: 5 品 `/give` の到着確認ポーリング | **PASS** | `tickShowcaseBanquetSetup`（`CookingUiBotScenario.java:1231-1260`）で `banquetStage == 2` にて slots `0..4` 全件の非空および `visualKeyOf(stack)` と `SHOWCASE_DISHES.get(i).visualKey()` の一致をポーリング（上限 80 tick、超過時は不足一覧付き `IllegalStateException`）。全 5 品揃った後に `setSelectedSlot(banquetDishIndex)`→3 tick 待機→`SelectedItem` コピーへ進む。 |

---

## 2. 指摘事項

なし（`P0: 0` / `P1: 0` / `P2: 0`）。前回パトロール B の全 3 件（P0 1 件・P2 2 件）の解消と新規リグレッション無しを確認しました。
