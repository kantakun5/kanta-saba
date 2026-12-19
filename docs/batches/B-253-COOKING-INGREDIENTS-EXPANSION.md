# Batch B-253: ごはん食材 大幅追加（新作物 6 種＋新食材 36 種・採取/ドロップ・大釜クラフト）

- **状態**: `CLOSED`
- **作業日**: 2026-12-18（完了 2026-12-18）
- **対象モジュール**: `fugu-cooking`, `distribution`（`resourcepack/fugu-cooking`, `resourcepack/FuguCooking3D.zip`, `scripts/build-cooking-resourcepack.ps1`, `spikes/cooking-models/generate_cooking_models.py`, `live-test/scenarios/`）, `docs`
- **ブランチ / worktree**: `feat/b253-cooking-ingredients` / `wt-b253-cooking-ingredients-2`
- **関連**: [B-185](B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md), [B-240](B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md), [B-246](B-246-COOKING-AI-3D-VOXEL-QUALITY.md), [B-252](B-252-FISH-COOKING-CATALOG-SYNC-AND-DOCS.md)

---

## 1. ユーザー確定仕様（2026-12-18）

ユーザー確認済み:
- **新作物 6 種・新食材 36 種**（うち 6 種は新作物由来、残り 30 種は非作物食材）を追加。既存カスタム食材 12 種 → **48 種**、既存作物 6 種 → **12 種**。
- **今回はレシピ（料理）追加なし**の「食材のみ」追加。
- 入手方法は **既存踏襲＋大釜クラフト**:
  - 新作物は既存と同じ種ドロップ（草 8% / 成熟バニラ作物 15% の抽選プールに追加）＋畑栽培（既存の成長・骨粉・収穫ロジックをそのまま利用）。
  - 非作物食材は討伐・採取ドロップ（既存と同水準の確率）＋大釜クラフト 9 種。
  - 既存の熟成チーズ（牛乳＋岩塩）と既存 12 食材の入手確率・挙動は変更しない。

### 1-1. 新作物 6 種（すべて作物由来食材を兼ねる）

| id | 表示名 | 種の表示名 | 作物表示名 | FoodGroup |
|---|---|---|---|---|
| `negi` | ねぎ | ねぎの種 | ねぎ | VEGGIE |
| `daikon` | だいこん | だいこんの種 | だいこん | VEGGIE |
| `cabbage` | キャベツ | キャベツの種 | キャベツ | VEGGIE |
| `sweet_potato` | さつまいも | さつまいもの種 | さつまいも | GRAIN |
| `soybean` | 大豆 | 大豆の種 | 大豆 | GRAIN |
| `garlic` | にんにく | にんにくの種 | にんにく | VEGGIE |

### 1-2. 新食材 30 種（非作物）

| 分類 | id | 表示名 | FoodGroup | 入手 |
|---|---|---|---|---|
| 肉 | `chicken_thigh` | 鶏もも肉 | MEAT | 鶏(CHICKEN)討伐 12%＋Looting 2%/Lv |
| 肉 | `pork_belly` | 豚バラ肉 | MEAT | 豚(PIG/HOGLIN)討伐 8%＋Looting 2%/Lv（既存豚骨ベーコン 10% は別枠維持） |
| 肉 | `beef_tenderloin` | 牛ヒレ肉 | MEAT | 牛(COW/MOOSHROOM)討伐 6%＋Looting 1.5%/Lv（既存和牛 8% は別枠維持） |
| 肉 | `lamb_chop` | ラム肉 | MEAT | 羊(SHEEP)討伐 12%＋Looting 2%/Lv |
| 魚介 | `squid_meat` | いか | SEAFOOD | イカ(SQUID)討伐 20%＋Looting 2%/Lv |
| 魚介 | `octopus` | たこ | SEAFOOD | ヒカリイカ(GLOW_SQUID) 15%＋Looting 2%/Lv、ドラウンド 6%＋Looting 1%/Lv |
| 魚介 | `shrimp` | えび | SEAFOOD | ドラウンド 10%＋Looting 1.5%/Lv、ガーディアン 8%＋1%/Lv |
| 魚介 | `scallop` | ほたて | SEAFOOD | ガーディアン 15%＋1%/Lv、エルダーガーディアン 50% |
| 魚介 | `clam` | あさり | SEAFOOD | 砂/砂利(SAND/GRAVEL)採取 5%＋Fortune 1%/Lv（上限 9%、シルクタッチ除外） |
| 魚介 | `crab` | カニ | SEAFOOD | ドラウンド 8%＋Looting 1.5%/Lv |
| 野菜 | `spinach` | ほうれん草 | VEGGIE | 草(SHORT_GRASS/TALL_GRASS/FERN/LARGE_FERN) 5% |
| 野菜 | `burdock` | ごぼう | VEGGIE | 土/草ブロック(DIRT/GRASS_BLOCK) 4% |
| 野菜 | `lotus_root` | れんこん | VEGGIE | 泥/粘土(MUD/CLAY) 8%＋Fortune 1%/Lv（上限 12%） |
| 野菜 | `bamboo_shoot` | たけのこ | VEGGIE | 竹(BAMBOO/BAMBOO_SAPLING) 4%＋Fortune 1%/Lv（上限 8%） |
| きのこ | `shiitake` | しいたけ | MUSHROOM | 茶色キノコ(BROWN_MUSHROOM) 8%（既存トリュフ 12% は別枠維持） |
| きのこ | `enoki` | えのきたけ | MUSHROOM | ポドゾル(PODZOL) 6%（既存トリュフ 6% は別枠維持） |
| きのこ | `matsutake` | まつたけ | MUSHROOM | 赤キノコ(RED_MUSHROOM) 4%（既存トリュフ 12% は別枠維持） |
| 果物 | `strawberry` | いちご | FRUIT | スイートベリーの茂み(SWEET_BERRY_BUSH) 10% |
| 果物 | `mikan` | みかん | FRUIT | 広葉樹の葉(OAK/BIRCH/SPRUCE/DARK_OAK/MANGROVE/AZALEA/FLOWERING_AZALEA_LEAVES) 4% |
| 果物 | `peach` | もも | FRUIT | ジャングル/アカシア/サクラの葉(JUNGLE/ACACIA/CHERRY_LEAVES) 4% |
| 乳製品 | `fresh_cream` | 生クリーム | DAIRY | 大釜: 牛乳＋砂糖 → 2 個 |
| 乳製品 | `butter` | バター | DAIRY | 大釜: 生クリーム＋岩塩 → 1 個 |
| 乳製品 | `yogurt` | ヨーグルト | DAIRY | 大釜: 牛乳＋スイートベリー → 2 個 |
| 調味料 | `soy_sauce` | しょうゆ | SPICE | 大釜: 大豆＋小麦＋岩塩 → 1 個 |
| 調味料 | `miso` | みそ | SPICE | 大釜: 大豆＋米＋岩塩 → 1 個 |
| 調味料 | `mirin` | みりん | SPICE | 大釜: 米＋砂糖 → 1 個 |
| 大豆製品 | `tofu` | とうふ | GRAIN | 大釜: 大豆＋岩塩 → 2 個 |
| 主食 | `flour` | 小麦粉 | GRAIN | 大釜: 小麦×2 → 2 個 |
| 主食 | `panko` | パン粉 | GRAIN | 大釜: パン → 2 個 |
| 種実 | `sesame` | ごま | SPICE | 草(SHORT_GRASS/TALL_GRASS/FERN/LARGE_FERN) 4% |

- FoodGroup に `FRUIT` を追加（未使用参照のみで他機能への影響なし）。
- ドロップは既存ドロップと独立抽選（1 討伐/1 ブロック破壊で既存ドロップと併存しうる）。既存ドロップの確率・条件は不変。
- シルクタッチ時は既存同様、ブロック由来ドロップ（あさり/れんこん/たけのこ/しいたけ/まつたけ/えのきたけ/みかん/もも/ごぼう等）は出さない（草・ほうれん草/ごまは既存 grass 系扱いで既存仕様に合わせる）。
- 葉ブロックはプレイヤー設置直後ブロック（`PLACED_BLOCK_TTL_MS`）ではドロップしない既存ガードを維持。

### 1-3. 大釜クラフト（既存 aged_cheese を一般化）

| レシピ id | 材料（順不同） | 産出 | 煮込み時間 |
|---|---|---|---|
| `aged_cheese`（既存・不変） | `mat:MILK_BUCKET` + `ing:rock_salt` | `aged_cheese` ×2 | 1.6 秒 |
| `fresh_cream` | `mat:MILK_BUCKET` + `mat:SUGAR` | `fresh_cream` ×2 | 1.6 秒 |
| `butter` | `ing:fresh_cream` + `ing:rock_salt` | `butter` ×1 | 1.6 秒 |
| `yogurt` | `mat:MILK_BUCKET` + `mat:SWEET_BERRIES` | `yogurt` ×2 | 1.6 秒 |
| `soy_sauce` | `ing:soybean` + `mat:WHEAT` + `ing:rock_salt` | `soy_sauce` ×1 | 2.4 秒 |
| `miso` | `ing:soybean` + `ing:rice` + `ing:rock_salt` | `miso` ×1 | 2.4 秒 |
| `mirin` | `ing:rice` + `mat:SUGAR` | `mirin` ×1 | 1.6 秒 |
| `tofu` | `ing:soybean` + `ing:rock_salt` | `tofu` ×2 | 1.6 秒 |
| `flour` | `mat:WHEAT` ×2 | `flour` ×2 | 1.6 秒 |
| `panko` | `mat:BREAD` | `panko` ×2 | 1.6 秒 |

- 既存 `RecipeMatcher.MatchKind.AGED_CHEESE_SUB_RECIPE` / `isAgedCheeseSubRecipe()` は後方互換のため残すか、`CAULDRON_SUB_RECIPE` への一般化＋既存 API エイリアス維持（既存テストを壊さない）。
- 発見済み既存料理と入力が衝突しないことを単体テストで全件検証（例: `mat:WHEAT`×2、`mat:BREAD` 単品、`ing:soybean`+`ing:rock_salt` 等が標準料理に誤一致しない）。
- 大釜の完成通知・音・経験値・図鑑登録は既存 aged_cheese と同様に新食材では「食材獲得」として処理（料理図鑑には登録しない）。

---

## 2. 実装変更ファイル

### 2-1. `fugu-cooking` Java
- `catalog/IngredientId.java`: 36 新規 enum 追加（`FoodGroup.FRUIT` 追加）。`fromCrop` true は新作物 6 種と既存 6 作物。
- `catalog/CropType.java`: 新作物 6 種追加（既存 `MAX_STAGE=3` 不変、`seedModelId`/`stageModelId` 既存命名規則）。
- `items/CookingItems.java`: `createIngredient` の素材 switch に新 ID 追加（既存に合わせ紙/小麦等の基底、必要なら `createIngredient` 既定 PAPER で可、見た目は `item_model` で担保）。
- `farming/CropLogic.java`: 種ドロップ抽選は `CropType.values()` 12 種対応済み（既存のまま）。`rollEntityDrop` / `rollBlockIngredientDrop` を新規ドロップ対応に拡張（既存シグネチャ維持 or 複数ドロップ対応の新メソッド追加、既存テスト互換）。
- `farming/IngredientDropListener.java`: 複数ドロップ対応・新ブロック/モブ追加。
- `catalog/RecipeMatcher.java` / `station/CauldronCookingManager.java`: 大釜サブレシピ 10 種テーブル化、煮込み時間・産出数・通知対応。
- `station/CookCompletionCallback.java` / `FuguCookingPlugin.java`: 新 `CAULDRON_SUB_RECIPE` 完了種別の追加（食材獲得通知・XP10・図鑑非登録、既存 aged_cheese 経路は不変）。
- `gui/CookingGui.java`: 自給自足ガイドを複数ページ化し、12 作物＋36 非作物食材を全件表示（`/cook classic` 54 枠内、ページ送り）。文言の「作物6種/採取6種」を実数へ更新。既存 `FuguCookingScreen`（Companion）に固定 6 種表示があれば同様に動的化。
- `CookingCommand.java`: `/cook admin giveing` / `giveseed` は enum 走査のため自動対応。必要に応じてガイド出力を更新。
- テスト: `IngredientId`/`CropType` 件数・一意性、新ドロップ抽選・既存率不変、大釜サブレシピ全 10 種の材料一致/産出/既存料理非衝突、`CookingGui` ガイドページ計算、既存 227 テスト全 PASS 維持。

### 2-2. リソースパック / モデル生成
- `distribution/spikes/cooking-models/generate_cooking_models.py`:
  - `CROPS` に 6 種追加、`EXTRA_INGS` に 30 種追加。
  - 新作物 6 種の `CROP_PALETTES`・`SEED_STYLES`・`build_crop`（stage 0..3 の 3D 作物モデル）・`build_seed` エンブレム、新食材 36 種の `build_ingredient`（既存 MaterialTile/ModelBuilder 利用で 128×128 テクスチャ＋3D モデル）を実装。
  - 全モデル ID 数を 124 → **190**（+66: 新作物 6×4 ステージ=24、種 6、作物食材 6、非作物食材 30）へ更新し assert を 190 に変更。
  - プレビュー生成・検証を新 ID 対応。既存モデル/テクスチャは再生成で同一または向上（既存 ID 欠落 0）。
- `distribution/scripts/build-cooking-resourcepack.ps1`: `$Crops`/`$ExtraIngs` 追加、RequiredIds 数 190 へ更新、`FuguCooking3D.zip` 再生成（全 190 モデル＋テクスチャ＋items 確認）。
- `distribution/resourcepack/fugu-cooking/`: 新規 `items/`, `models/item/`, `textures/item/` を生成物として追加。
- `distribution/resourcepack/FuguCooking3D.zip`: 再生成して更新（統一パック `FuguUnifiedPack.zip` はステージ時にソースから自動再生成）。
- プレビュー更新: `docs/audits/assets/b185/preview_utensils_crops.png` / `docs/audits/2026-12-12-B-185-v2-previews/preview_utensils_crops.png`（Sheet1 に新作物・食材を追加）。

### 2-3. ライブテスト
- 新規シナリオ `distribution/live-test/scenarios/b253-cooking-ingredients.mjs` を追加（2-Bot 可能、slot-2/3 優先）:
  - `/cook admin giveing` で新食材 36 種の付与＋PDC/名前確認、`/cook admin giveseed` で新作物 6 種の付与確認。
  - 新作物 1〜2 種を実際に耕地へ植え・骨粉成長・収穫して新食材が得られること（既存 b185-cooking の作物手順を踏襲）。
  - 大釜クラフトを代表 2〜3 種（例: 生クリーム=牛乳+砂糖、みそ=大豆+米+岩塩、パン粉=パン）実機で実行し産出物の PDC/個数を確認。既存 `aged_cheese` 回帰も確認。
  - `/cook classic` の自給自足ガイドに新作物/新食材が表示されること（ページ送り確認できれば尚可）。
  - 既存 `b185-cooking` 回帰（新規要素追加後も既存 40 料理・大釜・4 新器具 E2E が通ること）を 2 回連続 PASS。

---

## 3. 非ゴール・互換性
- 料理レシピ（DishCatalog 40 種）の追加・変更はしない（食材のみ）。
- 既存食材 ID・既存作物 ID・既存ドロップ率・既存 aged_cheese レシピ・既存料理バフ/価格は不変。
- 食材のショップ販売価格は新設しない（ドロップ＋大釜クラフトのみ）。
- `fugu-fishing` の 56 種や料理互換 PDC は変更なし。
- 本番 `26.2 - コピー`・`pins.json`・本番 DB は未接触。

---

## 4. 検証計画（品質ゲート）
1. `:fugu-cooking:test` 全実行（`--rerun-tasks`、既知環境依存除外なし・全 PASS）。
2. Python モデル生成＋`build-cooking-resourcepack.ps1` 実行成功、`FuguCooking3D.zip` に全 190 モデル収録・欠落 0・バックスラッシュ 0。可能ならプレビュー/生成テクスチャの独立 Visual QA。
3. ライブテスト（予約キュー経由・slot-2/3 優先）:
   - 新規 `b253-cooking-ingredients` **2 回連続 PASS**
   - 回帰 `b185-cooking` **2 回連続 PASS**
4. 独立パトロール 4 並列（`meta/muse-ember-1.1#max`×3 ＋ `opencode-go/subq-savant-1.4-free#max`×1、Read-Only）全員 `P0=0 / P1=0`。
5. 監査ログ `docs/audits/2026-12-18-B-253-verification.md` とパトロール 4 レポート。
6. merge 統合時に main 側で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新（作業ブランチでは触らない）。

## 5. 完了条件（Acceptance Criteria）
- [x] 新作物 6 種・新食材 36 種（計 48 カスタム食材・12 作物）が Java カタログへ追加され、`/cook admin giveing`/`giveseed` で全件付与可能
- [x] 新作物の種ドロップ・畑栽培・収穫、新食材の討伐/採取ドロップが実装される（既存確率・既存ドロップ不変）
- [x] 大釜クラフト 9 新規＋既存 aged_cheese 1 種が動作し、標準料理と非衝突（ライブで新規3種＋aged回帰、単体で全10種テーブル・非衝突・互換を確認）
- [x] `CookingGui` 自給自足ガイドで全 12 作物＋36 食材を確認可能（3ページ・ライブで found=36/36 確認）
- [x] リソースパック全 190 モデル・テクスチャ生成、`FuguCooking3D.zip` 更新・欠落 0（571エントリ・既存124不変）
- [x] `:fugu-cooking:test` 全 PASS（237 tests / 22 classes、failures=0/errors=0/skipped=0）
- [x] `b253-cooking-ingredients` 2 回連続 PASS、`b185-cooking` 回帰 2 回連続 PASS（slot-2・`fuguVia=0`）
- [x] 独立パトロール 4 体 全員 `P0=0 / P1=0`（異種混成 `ember`×3＋`subq-savant`×1）
- [x] 監査ログ記録・計画書 `CLOSED` 化・`main` 統合＋STATUS/NEXT-CONTEXT 反映

### 完了証跡
- 実装コミット: `e2b9e755`（ブランチ `feat/b253-cooking-ingredients`）
- 検証レポート: [2026-12-18-B-253-verification.md](../audits/2026-12-18-B-253-verification.md)
- パトロール: [1](../audits/2026-12-18-B-253-patrol-1-catalog-drops.md) / [2](../audits/2026-12-18-B-253-patrol-2-cauldron-gui.md) / [3](../audits/2026-12-18-B-253-patrol-3-resourcepack-scenario.md) / [4](../audits/2026-12-18-B-253-patrol-4-subq.md)
- ライブテスト:
  - `b253-cooking-ingredients`: `20261218-185848-slot-2-p14864-b253-cooking-ingredients.json` / `20261218-190042-slot-2-p1304-b253-cooking-ingredients.json`
  - `b185-cooking`: `20261218-190234-slot-2-p12552-b185-cooking.json` / `20261218-190602-slot-2-p11064-b185-cooking.json`
- パトロール指摘の扱い: P0/P1 = 0。P2 4件（マネージャー分岐・GUIクリックの単体テスト不足、シナリオの個数/カバレッジ判定の堅牢化提案）・P3 23件（テスト網羅性、AI創作バフの新食材分類、クリエイティブ時のバケツ返却、シナリオ細部、コメント等）は次回改善候補として監査ログに記録し、本バッチのスコープ外とした。
