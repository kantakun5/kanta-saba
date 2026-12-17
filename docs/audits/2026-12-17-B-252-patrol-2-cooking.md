# B-252 独立パトロール 2 — `fugu-cooking` カタログ同期・テスト

- **実施日**: 2026-12-17
- **担当モデル**: `meta/muse-ember-1.1#max`（`ember-patrol`, Read-Only）
- **対象**: commit `707e3d44`（`fugu-cooking/build.gradle.kts`, `FishBonusLogic.java`, `DishCatalog.java`, `FishBonusLogicTest.java`, `CookingMinigameEngineTest.java` と呼び出し元互換性）
- **判定**: **PASS（P0: 0 / P1: 0 / P2: 0 / P3: 2）**

## 指摘一覧

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | `fugu-cooking/src/test/java/dev/fugu/cooking/catalog/FishBonusLogicTest.java:98-121` | 生息地の個別 assert が `lava_utsubo_king` / `chorus_coelacanth` / `gold_kanta_fish` / `starlight_whale` / `magma_maguro` のみ。`ender_ray` / `magma_kasago` / `magma_medaka` の個別 assert なし（同期テストで全 56 種担保済みのため実害小） | 期待生息地マップのループ検証を追加（任意） |
| P3 | `fugu-cooking/src/test/java/dev/fugu/cooking/catalog/FishBonusLogicTest.java:9-136` | `null` / 空白 / 大文字小文字 / 不明 ID の入力テストがない（実装は静的に安全） | 代表ケースの回帰テスト追加（任意） |

## 確認した具体的事実

- `FishBonusLogic` 静的初期化は `FishCoreCatalog.all()` をループし `valueOf(rarity.name())` で不変 Map を構築。旧ハードコード 35 種＋死んだ ID は `fugu-cooking/src/main` から消滅。
- 生息地優先順位（NETHER_LAVA > END > OVERWORLD）と新魚の分類一致を確認: `starlight_whale`/`gold_kanta_fish`→END、`ender_ray`/`chorus_coelacanth`→END、`lava_utsubo_king`/`magma_maguro`/`magma_kasago`/`magma_medaka`→NETHER_LAVA。
- `DishCatalog` の `shrimp_doria` は `suzuki` に修正済み。distinct preferredFishIds 9 種すべて実在し、テストが全 dish 走査で強制。
- 公開シグネチャの変更なし。呼び出し元 `CookingGui` / `CookingCommand` / `FishingPdcReader` / `IngredientToken` 等は互換。`CookingMinigameEngineTest` は `ryugu_oarfish`→`ryugu_no_tsukai` の 2 箇所のみ。
- `fugu-cooking/build.gradle.kts` は `fugu-life` 方式（`evaluationDependsOn`＋`dependsOn jar`＋`zipTree`＋`DuplicatesStrategy.EXCLUDE`）。パッケージ非重複で `plugin.yml` 単一供給。
