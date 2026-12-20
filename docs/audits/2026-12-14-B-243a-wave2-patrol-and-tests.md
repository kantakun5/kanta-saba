# B-243a Wave 2 監査・単体テスト証拠記録

- 対象バッチ: `B-243a`（[docs/batches/B-243A-ENCHANT-AND-QOL-REBUILD.md](../batches/B-243A-ENCHANT-AND-QOL-REBUILD.md)）
- 対象範囲: `fugu-qol/**`（全 23 機能・永続化ストア・Stage A 復旧・Step 2c 収束・コマンド `/qol` `/chunkloader` `/beds`・`FuguQolPlugin` 結線・`QolDatabase` 業務/インフラ例外分離＆単一 5,000ms 停止期限＆Step 3 `CLAIMING` バリア）
- 作業ブランチ: `feat/b243-legacy-plugins`（他レーン占有中の `fugu-core-api`・`fugu-enchant-bridge` 等は一切無改変）

## 1. Gradle 単体テスト＆JAR ビルド結果

実行コマンド:
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-qol:test :fugu-qol:jar --no-daemon
```

- 結果: **`BUILD SUCCESSFUL`（24s）**
- 総テスト件数: **368 件**（**失敗 0 / エラー 0** / スキップ 1［既存環境依存 `PlayerDatVerifierTest.symlinkDatIsRejectedByEverySnapshotRoute`］）
- 生成物: `FuguQoL-0.1.0-B243A.jar`（775,207 bytes）

## 2. 独立パトロール最終結果（4 体編成・完全読取専用・自己検証禁止）

| 担当 | モデル | 監査範囲 | 初回判定 | 再パトロール判定 | 最終判定 |
|---|---|---|---|---|---|
| **担当 1** | `Muse Ember 1.1` | `store/**` ＋ `feature/light/**`（軽量・戦闘系 18 機能） | `HOLD` (`P0=0/P1=7/P2=11`) | **`PASS`** (`P0=0/P1=0/P2=8`) | **`PASS`** (`P0=0/P1=0`) |
| **担当 2** | `Muse Ember 1.1` | `feature/concrete/**`（`Q-10`/`Q-11`）・`feature/creeper/**`（`Q-12`）・`AnvilRepairFeature` | `HOLD` (`P0=1/P1=15/P2=12`) | `HOLD` (`P0=0/P1=4/P2=8`) | **`PASS`** (`P0=0/P1=0/P2=1`) |
| **担当 3** | `Muse Ember 1.1` | `feature/dragon/**`・`feature/loader/**`・`recovery/**`・`command/**`・`FuguQolPlugin`・`QolDatabase` | `HOLD` (`P0=0/P1=13/P2=7`) | `HOLD` (`P0=0/P1=3/P2=7`) | **`PASS`** (`P0=0/P1=0/P2=1`) |
| **担当 4** | `SubQ Savant 1.4` | **横断レッドチーム**（スレッド境界・複製/消失/二重支給・`ApplyStartedRegistry`・ライフサイクル・保護境界） | `HOLD` (`P0=0/P1=9/P2=18`) | `HOLD` (`P0=0/P1=5/P2=10`) | **`PASS`** (`P0=0/P1=0/P2=1`) |

### 主な是正済み事項（P0×1・P1 全件解消）
- **P0-1 解消**: `Q-10` offhand 二重計上によるコンクリート複製経路を根絶（`getStorageContents()`＋offhand 単一計上、`actualRemoved == consumed` 検証）。
- **スレッド境界完全分離**: `Q-10` ライター callback 上の `getUniqueId()` 排除、`Q-22` Paper API / `.dat` / チケット操作の `mainThreadExecutor` 集約、`CommandSupport.runOnMain` の非メインスレッド時インライン実行禁止、`Q-16` `safeStatus()`/`CoreSqliteVerifier` の専用検証 executor 移譲。
- **`ApplyStartedRegistry` 実効結線**: 単一インスタンスを全 6 機能（`Q-03`・`Q-10`・`Q-11`・`Q-12`・`Q-22`・`/chunkloader claim`）へ注入し、物理変異直前 `markApplyStarted`・耐久遷移成功時のみ `clearApplyStarted` を徹底。
- **永続化・復旧・停止収束**: `Q-10` 投げ込み `.dat` 非対象化＋右クリ/拾得の絶対個数 `.dat` 照合＋実ログイン session UUID 束縛＋停止時 Step 2c ① 解禁＆起動時 DB 照合解禁、`Q-12` 起動時 DB `world_provenance_epoch` プリロード、`Q-16` 遡及結晶帰属の DB UPDATE ＆ finalize 全件一致検証、`Q-22` 最終退室 `pauseLoader` 失敗時のチケット保持＋再試行キュー、`FuguQolPlugin.onDisable` → `QolDatabase.onDisable(boolean, long deadlineNanos)` 単一 5,000ms 期限共有、Step 3 `CLAIMING` 0 件バリア、worlds-loaded バイパス時の `dragon_payouts` 同時隔離。

## 3. 残存非ブロッキング P2・次 Wave（Wave 1b）引き継ぎ事項
- `FuguQolPlugin` の保護・耐久・戦闘・Core ポートは現在 Fail-Closed 既定で安全に無動作化されており、他レーン解放後の **Wave 1b**（`fugu-core-api` `dev.fugu.api.qol.*` SPI 新設＋各社アダプタ実装＋`fugu-enchant-bridge` `B-243a` 改修）にて実結線する。
- 非ブロッキング P2 3 件（`EntitiesLoadEvent` での遅延チャンク Q-10 DB 照合、Q-12 プリロード完了前 0 フォールバック窓のゲート化、Q-22 最終退室 pause 実行中の復帰レース）は Wave 1b 結線時に併せて硬化可能。
