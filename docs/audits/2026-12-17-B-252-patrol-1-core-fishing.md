# B-252 独立パトロール 1 — `fugu-fishing-core` / `fugu-fishing` 同期

- **実施日**: 2026-12-17
- **担当モデル**: `meta/muse-ember-1.1#max`（`ember-patrol`, Read-Only）
- **対象**: commit `707e3d44`（`fugu-fishing-core/`, `fugu-fishing/build.gradle.kts`, `FishCoreCatalogSyncTest.java`, `settings.gradle.kts`）
- **判定**: **PASS（P0: 0 / P1: 0 / P2: 0 / P3: 1）**
- **注記**: 静的レビューのみ（Gradle 未実行）。単体テスト実行結果は指揮官側の品質ゲートで別途確認。

## 指摘一覧

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | `fugu-fishing/src/test/java/dev/fugu/fishing/FishCoreCatalogSyncTest.java:75` | `classifyHabitats` の `default -> OVERWORLD` のため、将来 `FishHabitat` に新値を追加すると自動で OVERWORLD 分類され同期テストで検出できない（現行全 10 値は誤分類なし） | オーバーワールド 8 値を明示列挙し、未知値では失敗させる（次回改善候補） |

## 確認した具体的事実

- 全 56 件突合（サンプリングなし）: id / jaName / rarity / 生息地タグの不一致 0 件。内訳 18/15/11/9/3 一致。
- 複数スポーンルール種: `starlight_whale`・`gold_kanta_fish` とも `{OVERWORLD, END}` で一致。`magma_medaka` / `magma_kasago` / `magma_maguro` / `lava_utsubo_king` = `{NETHER_LAVA}`、`ender_ray` / `chorus_coelacanth` = `{END}`。
- 同期テストは総数 56・サイズ一致・ID 集合完全一致＋全種ループで名前・レア度名・全 spawn rule 合算生息地タグを完全一致検証しており、現行範囲に穴なし。
- `fugu-fishing-core` は `java.util` のみの純 Java（Paper/Bukkit 参照 0 件）。依存は `fugu-fishing`（test）→ core の一方向で循環なし。
- `fugu-fishing` 本体は `testImplementation` 1 行＋新規テストのみで main コード・JAR 内容・挙動は不変。バランス数値・`fugu-core-*`・`fugu-contracts`・`distribution` 未接触。
