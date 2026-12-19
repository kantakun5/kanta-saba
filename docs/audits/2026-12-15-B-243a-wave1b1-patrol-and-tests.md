# B-243a Wave 1b-1 監査・テスト記録（2026-12-15）

## 対象範囲
- モジュール: `fugu-core-api`（新規純 Java パッケージ `dev.fugu.api.qol.*` 19 クラス＋単体テスト 3 クラス）
- 制約確認: 既存ファイル・`build.gradle.kts`・`gradle/libs.versions.toml` 無改変、Bukkit/Paper/YAML 外部型参照 0

## 単体テスト実行結果
- コマンド: `.\gradlew.bat :fugu-core-api:test :fugu-core-api:jar --no-daemon`
- 結果: **BUILD SUCCESSFUL**（全 103 件／うち QoL 42 件 PASS、失敗 0、エラー 0、スキップ 0）
  - `DeployedPluginInventoryTest`: 19 件 PASS
  - `InteractInputClaimServiceTest`: 10 件 PASS
  - `QolSpiContractTypesTest`: 13 件 PASS

## 独立パトロール履歴（完全読取専用）
1. **初回パトロール（2 体並列）**:
   - Patrol A (`Muse Ember 1.1`): `HOLD`（`P0=0 / P1=1 / P2=7`）— `DeployedPluginInventory` キャッシュキーのパーサ非分離等を検出
   - Patrol B (`SubQ Savant 1.4`): `HOLD`（`P0=0 / P1=2 / P2=13`）— `RespawnContext.respawnWorldId` 欠落、`MendingMetricsSnapshot.txCount` 欠落、引数/YAML エッジ等を検出
2. **一括是正（Wave 1b-1 Fix / `Muse Ember 1.1`）**:
   - `DeployedPluginInventory` パーサ次元キャッシュキー・失敗非キャッシュ・上限 1024・`pluginsDir==null` Fail-Closed・256KiB 上限・起動引数/厳密 YAML エッジ硬化
   - `RespawnContext.respawnWorldId`（nullable）・`MendingMetricsSnapshot.txCount` 追加
   - `InteractInputClaimService` 3 引数 `claimEntityInteract`＋tick 逆行掃除、`BlockOwnershipQueryResult.owned(null)` Fail-Closed、`EnchantDurabilityQuerySpi.isExplicitlyDisabled()` 対称化、`QolKnownProtectedPlugins` 決定論順序化
3. **最終確認パトロール（`SubQ Savant 1.4`）**:
   - **判定: `PASS`（`P0=0 / P1=0 / P2=0`）**
   - 前回 P1×3＋重要 P2 全件のコード・テスト解消を確認、新規回帰なし。
