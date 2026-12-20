# B-243a Wave 1b-2 監査・単体テスト記録（2026-12-15）

- **対象ブランチ**: `feat/b243-legacy-plugins`
- **対象スコープ**: `fugu-enchant-bridge`（E-01 BetterMending・`mending-ops.db`・3 SPI・診断 2 本・厳格 YAML）・`fugu-qol`（`CoreSpiBridge` 6 層検証・22 件マトリクス・`QolOwnProtectionSpi`・`CoreDragonPort`・Profile S 隔離実結線）・既存 11 提供者（`sign-shop`/`market`/`gacha`/`raid`/`fishing`/`jukebox`/`potions`/`combat`/`lounge`/`cooking`/`rpg`）SPI Bridge＆厳格 YAML ストア
- **最終総合判定**: **PASS（全 4 体独立パトロール `P0=0 / P1=0`・全 14 モジュール Gradle テスト 100% PASS）**

## 1. Gradle 一括ビルド＆単体テスト結果

- コマンド: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`
- 対象 14 モジュール: `:fugu-core-api:test`, `:fugu-enchant-bridge:test`, `:fugu-qol:test`, `:fugu-sign-shop:test`, `:fugu-market:test`, `:fugu-gacha:test`, `:fugu-raid:test`, `:fugu-fishing:test`, `:fugu-jukebox:test`, `:fugu-potions:test`, `:fugu-combat:test`, `:fugu-lounge:test`, `:fugu-cooking:test`, `:fugu-rpg:test`, `:fugu-enchant-bridge:jar`, `:fugu-qol:jar`
- 結果: **全 14 モジュール `BUILD SUCCESSFUL`（失敗 0・エラー 0）**

## 2. 独立パトロール（4 体編成・完全読取専用）

### 初回パトロール（HOLD → 是正）
| 担当 | モデル | 初回判定 | 主な検出 P1 |
|---|---|---|---|
| Patrol 1 (`fugu-enchant-bridge`) | `Muse Ember 1.1` | HOLD (`P0=0 / P1=4 / P2=8`) | ライブ⇔`.dat` エンチャントキー不一致・Step③復元成功遷移・`EnchantInputClaimAdapter` 照会 fail-open・`EnchantActionGuardHelper` 起動時無防備生成 |
| Patrol 2 (`fugu-qol`) | `Muse Ember 1.1` | HOLD (`P0=0 / P1=1 / P2=7`) | `QolOwnProtectionSpi` Stage B priming が `PAUSED_*` のみで `OUT_OF_FUEL`/`REVIEW_REQUIRED` が欠落 |
| Patrol 3 (既存 11 提供者) | `Muse Ember 1.1` | HOLD (`P0=0 / P1=1 / P2=6`) | `fugu-potions` `AlchemyCauldronStore` 破損時に `AlchemyCauldronManager.start()` が無条件 ready 化（fail-open） |
| Patrol 4 (横断レッドチーム) | `SubQ Savant 1.4` | HOLD (`P0=0 / P1=3 / P2=14`) | `E-01` `.dat` `Inventory[].Slot` が `TAG_Int` 扱い（実 Paper `.dat` は `TAG_Byte` 必須）・エンチャント名前空間不一致・`potions` 破損 fail-open |

### 是正内容（4 体並列・完全モジュール非重複）
- **`fugu-enchant-bridge`**: `.dat` `Slot` を `TAG_Byte` 厳格必須化＋実構造 GZIP NBT 同値テスト（`BetterMendingDatReaderTest`）追加、`recordOf` を全名前空間キー統一、Step③復元成功→`FAILED_ROLLED_BACK` 直行、`EnchantInputClaimAdapter` 照会 fail-closed、`GuardHelperHolder` 起動隔離、`applyingByPlayer` Quit/期限/try-finally 終端保証、Step② claim 再照会＆`REVIEW_REQUIRED` 遮断、`MendingOpsStore` 非ブロッキング offer＆実 TX 計上、`EnchantQolQueryBridge.isExplicitlyDisabled`、`EnchantDiagCommand` 起動時凍結 `server_dir_hash`＆8 キー統一、設定移行 `.tmp`＋SHA 再読確認
- **`fugu-qol`**: `primeAllNonRemovedLoaders()` 新設で非 `REMOVED` 全 8 状態を priming 完了後に own SPI ready 化、`QolStandaloneInventoryScanner` argv/キャッシュ統一、`CoreSpiBridge` `static final` パーサ＆UNKNOWN provider 保持＆再結線旧解除/ready 伝播、`CoreDragonPort` 登録元 `FuguCore` 検証＆blank 拒否、`diag identity` `spi_matrix` オブジェクト配列統一、`VanillaLevelDatChecker` nether/end 両表記対応＆テスト追加
- **既存提供者**: `fugu-potions` `AlchemyCauldronStore` 破損時 `loadedSuccessfully=false, loadGeneration=0`＋書込抑止＋マネージャ/ブリッジ伝播、`fugu-combat`/`fugu-rpg`/`fugu-gacha` 根 `{}` 拒否・初期 false・UUID 大小重複拒否・保存失敗ロールバック、`fugu-combat` 明示無効短絡、`fugu-rpg` 復帰未解決 `UNKNOWN`、`fugu-market` 再読込失敗時降格

### 最終確認パトロール（全 4 体 PASS）
| 担当 | モデル | 最終判定 | 件数 |
|---|---|---|---|
| Final Patrol 1 (`fugu-enchant-bridge`) | `Muse Ember 1.1` | **PASS** | `P0=0 / P1=0 / P2=6` |
| Final Patrol 2 (`fugu-qol`) | `Muse Ember 1.1` | **PASS** | `P0=0 / P1=0 / P2=3` |
| Final Patrol 3 (既存 11 提供者) | `Muse Ember 1.1` | **PASS** | `P0=0 / P1=0 / P2=1` |
| Final Patrol 4 (横断レッドチーム) | `SubQ Savant 1.4` | **PASS** | `P0=0 / P1=0 / P2=5` |

### 残存非ブロッキング P2（Gate 2B ハーネス設計時の留意事項）
- `diag identity` の `spi_matrix` 要素形式は両プラグイン同一オブジェクト配列で統一済み。トップレベルは QoL が補助キー（`plugin`/`jvm_pid`/`db_health`/`standalone_safe`）を含む superset のため、ハーネスは共通 8 キー一致＋`spi_matrix` state 別件数（F-OFF: ready 21 + `FuguQoL` `NOT_INSTALLED` 1 = 22 行、F-ON: ready 22 行）で照合すること。
- メトリクスキー実名: `/qol diag metrics` は `tx_count` / `mending_tx_count` を出力。
- 実 Paper 26.2 採取 `.dat` バイト列に対する E-01 / Q-10 検証および `level.dat` preset 確認は Gate 2B/3 の実機検証で最終裏付けする。
