# B-253 独立パトロール 1 — カタログ・作物・ドロップ・テスト

- **実施日**: 2026-12-18
- **担当モデル**: `meta/muse-ember-1.1#max`（Read-Only / 静的レビュー、Gradle 未実行）
- **対象**: commit `e2b9e755`（`IngredientId`, `CropType`, `CookingItems`, `CropLogic`, `IngredientDropListener`, 関連テスト）
- **判定**: **PASS（P0: 0 / P1: 0 / P2: 0 / P3: 4）**

## 指摘一覧（すべて P3・テスト網羅性）

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | `B253CookingIngredientsExpansionTest.java:114-150` | 新食材36種の表示名検証は作物2種のみ、FoodGroup は代表9種のみ（実装は全件一致） | 表駆動で全48食材/12作物を検証 |
| P3 | `B253...Test.java:180-262` / `CropLogic.java:26-30,139-140` | `MOOSHROOM/HOGLIN`・一部葉ブロック・複数 Looting/Fortune 境界の決定論テスト不足 | `StubRng(0.0)` 等で全 EntityType/Material 行の決定論検証を追加 |
| P3 | `IngredientDropListener.java:36-41,102-127` | 設置直後ガードの新葉ブロック回帰テストなし | 設置直後葉ブロックで `allowBlockIngredientDrop=false` を検証 |
| P3 | `CropLogicTest.java:66-86` / `B253...Test.java:154-175` | 種ドロップ草8%率の帯検証なし（成熟15%側はあり） | 草抽選の率帯 assert 追加 |

## 確認した具体的事実

- `IngredientId` 全48種（既存12＋新作物6＋新非作物30）、`CropType` 全12種。id・表示名・FoodGroup・作物対応は計画書 §1 と完全一致、重複なし。既存12食材・6作物は不変。
- ドロップは全12エンティティロール＋全12ブロックロールが §1-2 と一致（率・Looting/Fortune 加算・上限・シルクタッチ除外・設置直後ガード・既存抽選を先に行う独立併存）。Bukkit の EntityType/Material 名は全て有効。
- 種ドロップは `CropType.values()` 12種に自動対応（草8%/成熟バニラ作物15%、シルク除外・未成熟除外は不変）。
- `CookingItems.createIngredient` の既存素材ケース不変、新規は意味の近いバニラ素材＋未指定は PAPER 既定（外見は `item_model` で担保）。
- 期待値ミスなし。不足は上記の網羅性のみ。
