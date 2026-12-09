# B-215 最終統合ビルド・全単体テスト・成果物安全検査レポート

- **実施日時**: 2026-12-09 20:35〜20:37 JST
- **担当**: B-215 統合ビルド・単体テスト・成果物検証係
- **対象ワークツリー**: `fugu-wt/wt-b215-tab-overhaul-pay`
- **Git ブランチ / コミット**: `feat/b215-tab-overhaul-pay` (`322d9101` + 作業ツリー変更あり)
- **JDK / Gradle**: `JAVA_HOME=C:\fugu-work\tools\jdk-25` / `GRADLE_USER_HOME=C:\gradle-home-fugu` / Gradle 9.5.1 / Fabric Loom 1.17.19
- **ビルド出力先 (`build.gradle.kts` 規定の worktree 分離パス)**: `%LOCALAPPDATA%\Temp\fugu-build\wt-b215-tab-overhaul-pay-5348c866`

---

## 総合サマリ

| 検証項目 | 結果 | 概要 |
|---|---|---|
| 統合ビルド・全単体テスト (`gradlew.bat`) | **PASS** | `BUILD SUCCESSFUL in 1m 32s`（64 tasks executed, exit code 0） |
| JUnit XML 全モジュール集計 | **PASS** | 9モジュール / 321スイート / 1,744テスト（成功 1,743 / 失敗 0 / エラー 0 / スキップ 1） |
| 本番配布 JAR 安全検査 (`FuguCompanion-0.1.6-S9.jar`) | **PASS** | 総エントリ 477 件中、`clientBot` / `BotScenario` / `ClientBot` 混入なし（**`BOT_HITS=0`**） |
| `distribution/scripts/test-tab-seed.ps1` | **FAIL (1)** | 34 PASS / 1 FAIL（`stage-prod-26.2.ps1:624` の旧ログ文言残存、exit code 1） |

---

## 1. 統合ビルド・単体テスト実行コマンドと結果

### 実行コマンド
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-core-api:test :fugu-core-paper:test :fugu-core-plugin:test :fugu-discord-hub:test :fugu-combat:test :fugu-trade:test :fugu-rpg:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon
```

### 実行結果
- **ステータス**: `BUILD SUCCESSFUL in 1m 32s`（exit code `0`）
- **実行タスク数**: `64 actionable tasks: 64 executed`（`--rerun-tasks` により全タスク再実行）
- `:fugu-companion-fabric:compileClientBotJava` / `:fugu-companion-fabric:jar` ともに成功

---

## 2. モジュール別 JUnit XML 集計 (`test-results/test/TEST-*.xml`)

集計元: `%LOCALAPPDATA%\Temp\fugu-build\wt-b215-tab-overhaul-pay-5348c866\<module>\test-results\test\TEST-*.xml`

| モジュール | スイート数 | テスト数 | 成功 | 失敗 | エラー | スキップ | 実行時間 |
|---|---:|---:|---:|---:|---:|---:|---:|
| `fugu-core-api` | 10 | 73 | 73 | 0 | 0 | 0 | 0.078s |
| `fugu-core-paper` | 24 | 137 | 137 | 0 | 0 | 0 | 8.810s |
| `fugu-core-plugin` | 46 | 284 | 283 | 0 | 0 | 1 | 7.289s |
| `fugu-discord-hub` | 31 | 193 | 193 | 0 | 0 | 0 | 3.166s |
| `fugu-combat` | 38 | 179 | 179 | 0 | 0 | 0 | 2.737s |
| `fugu-trade` | 3 | 32 | 32 | 0 | 0 | 0 | 0.489s |
| `fugu-rpg` | 45 | 215 | 215 | 0 | 0 | 0 | 1.074s |
| `fugu-companion-client` | 83 | 447 | 447 | 0 | 0 | 0 | 1.358s |
| `fugu-companion-fabric` | 41 | 184 | 184 | 0 | 0 | 0 | 5.173s |
| **合計** | **321** | **1,744** | **1,743** | **0** | **0** | **1** | **30.174s** |

### 失敗・エラー・スキップ詳細
- **失敗 (Failures)**: 0件
- **エラー (Errors)**: 0件
- **スキップ (Skipped)**: 1件
  - モジュール: `fugu-core-plugin`
  - テスト: `dev.fugu.paper.claim.PlayerdataPathsTest#liveWorldFolderUsesModernLayoutWhenPresent()`
  - 理由: `org.opentest4j.TestAbortedException: Assumption failed: live player dat is absent: [home]\Desktop\26.2\world\players\data\7f6ea1ec-386e-3cbd-a126-cc5c3d13273f.dat`（ローカル実ワールドのプレイヤー `.dat` 不在による前提条件スキップ）

---

## 3. 本番配布 JAR 安全検査 (`FuguCompanion-*.jar`)

- **検査ディレクトリ**: `%LOCALAPPDATA%\Temp\fugu-build\wt-b215-tab-overhaul-pay-5348c866\fugu-companion-fabric\libs`
- **検出 JAR**: `FuguCompanion-0.1.6-S9.jar`（3,801,450 bytes / 更新日時 `2026-12-09 20:36:38`、`sources`/`dev` JAR なし）
- **検査パターン**: `(?i)(clientBot|BotScenario|ClientBot)`（ZIP エントリ全件対象）
- **検査結果**:
  - 総エントリ数: `477`
  - 一致エントリ数: **`BOT_HITS=0`**（PASS — Bot 用テストクラス混入なし）

---

## 4. `distribution/scripts/test-tab-seed.ps1` 実行結果

### 実行コマンド
```powershell
.\distribution\scripts\test-tab-seed.ps1
```

### 結果
- **判定**: **FAIL (`RESULT FAIL (1)`, exit code `1`)**
- **内訳**: 34 PASS / 1 FAIL
- **失敗項目**:
  - `FAIL stage log no longer claims the old presence seed`
- **原因（参照確認のみ・本タスクでは未編集）**:
  - `distribution/scripts/stage-prod-26.2.ps1:624`: `Write-Host "Seeded TAB groups.yml with %fugudiscord_presence%"` が旧ログ文言のまま残っているため、スクリプトの正規表現チェック `-not [regex]::IsMatch($stageText, "Seeded TAB groups\.yml with %fugudiscord_presence%")` に引っかかっている。

<details>
<summary>test-tab-seed.ps1 全出力ログ</summary>

```text
PASS seed exists: distribution/configs/tab/groups.yml
PASS seed has no UTF-8 BOM
PASS seed has no tab characters
PASS line endings are consistent CRLF (crlf=24 loneLf=0 loneCr=0)
PASS seed does not use sync placeholders
PASS seed does not use viewer-scoped fugucoords placeholders
PASS seed does not use a bare jobs identifier
PASS seed does not inline the raw jobsr placeholder
PASS seed does not spell the Jobs 0-job value as a literal
PASS seed has no pipe separator or YAML block scalar marker
PASS seed defines _DEFAULT_ exactly once
PASS seed has no unexpected top-level keys:
PASS seed keys are exactly customtabname/tabprefix/tagprefix: customtabname,tabprefix,tagprefix
PASS tabprefix is the target presence column
PASS tagprefix keeps the existing Discord presence nametag
PASS tagprefix is not emptied
PASS customtabname carries name, class, Jobs summary and coordinates
PASS tabprefix has balanced % delimiters
PASS tagprefix has balanced % delimiters
PASS customtabname has balanced % delimiters
PASS seed contains placeholders
PASS FuguTabExpansion exposes row_presence (row,row_presence,row_status,row_name_fixed,row_class_fixed,row_jobs_fixed,row_vc,row_afk,row_coords,row_class,row_jobs,name)
PASS FuguTabExpansion exposes fixed-width row_status
PASS FuguTabExpansion exposes row_class/row_jobs/row_coords
PASS FuguDiscordExpansion exposes fugudiscord_presence
PASS fugudiscord_presence masks opt-out instead of exposing status
PASS every placeholder is implemented or an allowed built-in:
PASS tabprefix uses only the fixed row_status: fugutab_row_status
PASS tagprefix uses only the existing fugudiscord presence: fugudiscord_presence
PASS customtabname fields are name/class/jobs/coords: fugutab_row_name_fixed,fugutab_row_class_fixed,fugutab_row_jobs_fixed,fugutab_row_coords
PASS customtabname has no co-op/VC/AFK/duplicate-presence field:
PASS cash and lifetime XP are not row placeholders:
PASS Jobs column uses the fugutab representative summary, not raw jobsr
PASS stage copies the seed only when groups.yml is missing
FAIL stage log no longer claims the old presence seed
RESULT FAIL (1)
```

</details>
