# B-246 独立コードパトロール（Round 2・Wave 2 差分限定）

- 実施日: 2026-12-13
- 判定: **PASS**
- 対象: Wave 2 追加変更 3 ファイル＋単体テスト証跡 1 ファイル

## 監査対象と結果

| 対象 | 観点 | 結果 |
|---|---|---|
| `fugu-cooking/src/main/java/dev/fugu/cooking/visual/CookingVisualAiClient.java` | `normalizeIcon24Row` 境界値・安全停止・厳格拒否維持・プロンプト追記 | **PASS** |
| `fugu-cooking/src/main/java/dev/fugu/cooking/visual/CookingVisualService.java` | `setVessel` の `inFlightKeys` ガードと正常系非阻害 | **PASS** |
| `fugu-cooking/src/test/java/dev/fugu/cooking/visual/CookingVisualAiClientTest.java` | Wave 2 追加テストの網羅性 | **PASS** |
| `docs/audits/2026-12-13-B-246-unit-tests.txt` | タイムスタンプ鮮度・899/899 PASS 整合 | **PASS** |

## 詳細所見

### 1. `CookingVisualAiClient.java`（`normalizeIcon24Row` / プロンプト追記）
- **境界値 (`22..26`)**: `len < 22 || len > 26` で即 `null` 返却し、`21`・`27` 文字を厳格拒否。`22`（左右1文字ずつ`.`補完）、`23`（右1文字`.`補完）、`24`（そのまま）、`25`/`26`（`.`優先トリム後に超過分を中央24文字切り出し）はいずれも長さ24を返す。
- **無限ループ・インデックス例外の有無**: `while (endIdx - startIdx > 24)` は毎回 `startIdx++` または `endIdx--` で差を厳密に1減らすか、両端が非`.`なら即 `break` するため最大2回で停止。`startIdx` は `0..2`、`endIdx - 1` は `23..25` の範囲内に収まり `IndexOutOfBoundsException` は発生しない。
- **厳格拒否の維持**: `rows.size() != 24`（L480）、非文字列行（L484）、パレット未定義文字（L491-496・トリム前の元 `row` 全文字を検査）、正規化後の可視ピクセル `< 16`（L499-514）がいずれも維持されている。
- **プロンプト追記**: `buildGeometryAndSculptPrompt`（L413-416）に視覚品質ルール（湯気・煙の球禁止、連続シルエット、上端余白ガイド 0.86 以下）が追記され、pair/voxel 両プロンプトへ反映済み。

### 2. `CookingVisualService.java`（`setVessel` の `inFlightKeys` ガード）
- L372-374 にて `inFlightKeys.contains(key)` で生成中キーを弾き、生成完了後の器変更を促す失敗結果を返す。
- `inFlightKeys` は `ConcurrentHashMap.newKeySet()` であり、`runGuarded`（L507-543）の `finally` および `RejectedExecutionException` ハンドラで確実に `remove` されるため、リークにより正常系の器変更が永続阻害されることはない。
- `setVessel` 自体はキーを登録しないため、生成中でない正常系の器変更はそのまま通過する。

### 3. `CookingVisualAiClientTest.java`
- `promptsContainAll8VesselFloors5ShapesAndDegreeRule`（L254-257）で視覚品質ルール追記および旧「艶・湯気」表現の除去を検証済み。
- `parseVisualJsonRescuesMinorIcon24RowLengthDriftAndRejectsInvalid`（L283-318）で `22`/`23`/`25`/`26` の救済と `21`/`27`/未定義文字/`23`行の拒否を検証済み。

### 4. 単体テスト証跡（`docs/audits/2026-12-13-B-246-unit-tests.txt`）
- **タイムスタンプ整合**:
  - `CookingVisualAiClient.java`: `2026/12/13 17:07:03`
  - `CookingVisualService.java`: `2026/12/13 17:07:10`
  - `CookingVisualAiClientTest.java`: `2026/12/13 17:07:03`
  - `2026-12-13-B-246-unit-tests.txt`: `2026/12/13 17:08:48`（全変更ファイルより新しい）
- **テスト結果**: `GRADLE_EXIT=0`、`TOTAL suites=156 tests=899 fail=0 err=0 skip=0`（`fugu-cooking` 213 / `fugu-companion-client` 455 / `fugu-companion-fabric` 231）、`BUILD SUCCESSFUL`。

## 指摘事項
- ブロッカー / 重大 / 軽微いずれも **0 件**。
