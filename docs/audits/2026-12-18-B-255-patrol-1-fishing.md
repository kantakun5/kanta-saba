# B-255 独立パトロール 1 — 釣り本体・報酬・チェスト GUI（Muse Ember 1.1）

- **実施日**: 2026-12-18
- **担当モデル**: `meta/muse-ember-1.1#max`（Read-Only / 静的レビュー、Gradle・Python 実行なし）
- **対象**: commit `04336195` + 修正 `0878e73c` / `fugu-fishing`（`FishCatalog`, `FishSpecies`, `FishingConfig`, `FishingChestGui`, `FishingHubPanelProvider`, `config.yml`, `plugin.yml`, テスト）
- **判定**: **PASS — P0: 0 / P1: 0 / P2: 0 / P3: 4**

## 指摘一覧（すべて P3・ブロッキングなし）

| # | 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|---|
| 1 | P3 | `FishingChestGuiTest.java:24-31` | スロット範囲・重複のみで正確な `MILESTONE_SLOTS` と件数対応を固定していなかった（P1 修正時に `{38..44}`・対応表 assert を追加済み） | 正確な配列 `{38,39,40,41,42,43,44}` と 10→38…67→44 を assert（修正済み） |
| 2 | P3 | `FishCatalogTest.java` | classpath の `config.yml` を読むテストがなく `dex-milestones` と `defaultMilestones()` の整合が目視のみだった | `YamlConfiguration` で読み完全一致を検証（修正で追加済み `classpathConfigDexMilestonesMatchDefaultMilestones`） |
| 3 | P3 | `FishCatalogTest.java:88-133,207-221` | `black_bass` 以外の既存56種は全フィールドを固定しておらず回帰検知が差分レビュー頼み（実差分は `black_bass` の customTexture のみで不変確認済み） | 任意: 既存種の主要フィールド表を追加固定（今回は未実施・P3） |
| 4 | P3 | `FishingHubPanelProviderTest.java:79-80` | StubRuntime が総数リテラル67で、実 runtime の `TOTAL_SPECIES` 配線は未検証（副題文言は固定済み） | 任意: Stub で `FishCatalog.TOTAL_SPECIES` を使用（P3） |

## 確認した具体的事実

- `FishCatalog.TOTAL_SPECIES=67`。内訳は Common 20（`ika`:84, `tanago`:85 追加）/ Uncommon 19（`kinsyake,tako,kame,pinkkurage`:103-106）/ Rare 14（`akaika,tatunootoshigo,ushigaeru`:120-122）/ Epic 11（`manbo,kurione`:134-135）/ Legendary 3 不変。テスト `FishCatalogTest:37-41` が 20/19/14/11/3 を固定。
- 新11種は計画書 §1-2 と全項目一致（id・魚名・レア度・Material・生息地・時間/天候・min-max・density・価格・deepSea・フレーバー・`customTexture=true`）。`FishSpecies.itemModelKey` が `fugu_fishing:fish_<id>` を導出。
- 既存56種は `black_bass`（:93）の `customTexture` のみ `false→true`。他フィールドは不変（COD/RIVER, SWAMP/DAY/30-72/1.00/190/false/フレーバー不変）。
- `FishingConfig.defaultMilestones()` に `67: 100_000L` を追加（:206）、既存 `10:2k/20:5k/30:12k/35:30k/45:40k/56:60k` 維持（:200-205）。`fromConfig` は `defaultMilestones()` をマージ（:158）し、旧56までの config でも 67=100,000 が有効。`legacyConfigUpTo56...` テストで 56 カスタム値 65,000 維持＋67=100,000 を確認。
- `milestoneTitle` は `>=TOTAL_SPECIES(67)` で `COMPLETE_TITLE_JA="海神の釣り師"`、56 では空文字。テスト固定済み。矛盾していた `assertNotNull(config.milestoneTitle(56))` は修正 `0878e73c` で削除。
- `config.yml:36-42` と `defaultMilestones()` は完全一致、コメントも67へ更新。`plugin.yml:4` は 67-species、`FishSpecies` Javadoc も67種へ更新。
- `FishingChestGui` は修正後 `MILESTONE_COUNTS={10,20,30,35,45,56,67}`、`MILESTONE_SLOTS={38,39,40,41,42,43,44}`。既存6枠 10→38…56→43 を維持し新67種チップを空き 44 へ追加。slot 37 は filler、絞り込み 36、下部バー 45 以降と非競合。チップ処理はスロット位置でなく PDC（`MILESTONE`/count）ベースのためレガシー/slot index の影響なし。
- `FishingHubPanelProvider` 副題・総数は 67 参照へ更新、テスト `FishingHubPanelProviderTest:126-128` が固定。
- 旧56前提の残存なし。計画書の「既存56種確率不変」表現は「レア度抽選重みは不変・同レア度内で個別種確率は再配分」へ修正済み。
