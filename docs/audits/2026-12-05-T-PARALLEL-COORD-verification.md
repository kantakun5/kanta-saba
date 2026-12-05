# T-PARALLEL-COORD 検証結果: 複数セッション完全並列開発＆予約キュー調整基盤

- **検証日**: 2026-12-05
- **対象ブランチ**: `main`（統合済み・`feat/parallel-coord` マージ完了）
- **総合判定**: **CLOSED PASS**（隔離 18 テスト・既存回帰 15 テスト・全 41 モジュール Gradle テスト・独立パトロール R1〜R3＋マージ監査＋追補監査・**実 Paper 26.2 2 台同時稼働検証すべて PASS**）
- **安全確認**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー` 未変更 / UAC 昇格要求ゼロ / 終了後残留プロセス・残留リース 0

---

## 1. 自動単体・競合・回帰テスト（すべて PASS）

1. **隔離並列テストスイート (`test-parallel-coord.ps1 -RequireLane1`)**: **18/18 PASS（`PASS=18 / SKIP=0 / FAIL=0`）**
   - ログ: [2026-12-05-T-PARALLEL-COORD-coord-test.log](2026-12-05-T-PARALLEL-COORD-coord-test.log)
   - 6 プロセス同時競合（重複占有 0・デッドロック 0）、Gradle↔PS ビルドキー完全一致、事前予約割り込み防止＆隙間クランプ、連続予約チェックイン、未来予約 `-Wait` 非ブロック、死亡 PID・ノーショー自動回収、ユーザー優先ブロック、本番パス拒否、`FuguGacha`/`FuguRpg`/`FuguSoundboard` 9 ポート非重複化を検証。
2. **Gradle 全 41 モジュールビルド＆既存単体テスト一式 (`gradlew.bat printBuildRoot test --no-daemon`)**: **`BUILD SUCCESSFUL`（`GRADLE_TEST_EXIT=0`）**
   - ログ: [2026-12-05-T-PARALLEL-COORD-gradle-test.log](2026-12-05-T-PARALLEL-COORD-gradle-test.log)
3. **ステージ／ロールバック回帰テスト (`node distribution/scripts/test-stage-epoch-rollback.mjs`)**: **15/15 PASS（`ALL 15 TESTS PASSED`）**
4. **独立パトロール監査（Gemini 4 Neon）**:
   - Round 1〜Round 3（本体＋ビルド分離＋追補 `FuguRpg` ポート分離）: 最終 **`PASS`（P0: 0 / P1: 0）** → [2026-12-05-T-PARALLEL-COORD-patrol-r3.md](2026-12-05-T-PARALLEL-COORD-patrol-r3.md)
   - マージ＆`real-client-test.ps1` 統合監査（Round 2）: 最終 **`PASS`（P0: 0 / P1: 0）** → [2026-12-05-T-PARALLEL-COORD-patrol-merge.md](2026-12-05-T-PARALLEL-COORD-patrol-merge.md)

---

## 2. 実 Paper 26.2 2 台同時稼働検証（実機検証済み・証拠あり）

### 2-1. 実スロット初期化 (`verify-slots-init.ps1`)
- `C:\Users\12100f\Desktop\26.2`（`slot-1`）から以下 2 スロットを UAC 不要・全 ASCII パスへ複製：
  - `slot-2`: `C:\Users\12100f\AppData\Local\fugu-verify\slot-2`（Paper `1124` / RCON `25576` / Gacha `8265` / RpgHunt `8266` / Soundboard `8267`）
  - `slot-3`: `C:\Users\12100f\AppData\Local\fugu-verify\slot-3`（Paper `1125` / RCON `25577` / Gacha `8365` / RpgHunt `8366` / Soundboard `8367`）

### 2-2. 実機検証で発見＆修正した不具合
- **Run 1**: 2 台同時起動自体は成功したものの、`slot-3` 側で `FuguRpg`（`HuntModelPack`）が `config.yml` 未記載の既定ポート `8166` を開いて `java.net.BindException`（`fuguVia=1`）となる競合を実機検出。
- **修正**: `verify-slots-init.ps1` に `FuguRpg` `hunt.model-pack-port` の自動分離（`slot-2=8266` / `slot-3=8366`）を追加し、独立パトロール PASS 後に `verify-slots-init.ps1 -Refresh` で再同期。

### 2-3. Run 2（2026-12-05 18:01:01〜18:02:12 JST）結果：**2/2 完全 PASS**
- **条件**: `slot-1` を `block -Owner user -Slot slot-1 -Minutes 15` でユーザー占有ブロックした状態で、`live-test.ps1 -Scenario tax -Owner dual-live-A` と `live-test.ps1 -Scenario money-top -Owner dual-live-B` を **両方 `-Target auto`（スロット自動割当）で同時起動**。
- **結果サマリー**:
  - `EXIT_A=0`（`slot-3` 自動割当 / `tax` **8/8 PASS** / `fuguVia=0` / `properties match=True` / `ops match=True` / `via removed=True`）
  - `EXIT_B=0`（`slot-2` 自動割当 / `money-top` **4/4 PASS** / `fuguVia=0` / `properties match=True` / `ops match=True` / `via removed=True`）
  - **`DUAL_LEASES=True` / `DUAL_PORTS=True` / `DUAL_10PORTS=True` / `DUAL_PAPER=True`**（`slot-2` PID 33176 の 5 ポート `1124/25576/8265/8266/8267` と `slot-3` PID 14504 の 5 ポート `1125/25577/8365/8366/8367` が **全 10 ポート同時に LISTENING**、`slot-1` はユーザーブロック維持）
  - **終了後クリーン確認**: `AFTER_LEFT_PAPER=0`, `PORT1123=0`, `PORT1124=0`, `PORT1125=0`, 調整台帳の全スロット・全シングルトン `FREE`。
- **証拠ファイル一式**（`docs/audits/2026-12-05-T-PARALLEL-COORD-dual-live/`）:
  - 同時 2 リース＋`slot-1` ユーザーブロック証拠: [run2-coord-status-dual-active.txt](2026-12-05-T-PARALLEL-COORD-dual-live/run2-coord-status-dual-active.txt)
  - 全 10 ポート同時 LISTENING 証拠: [run2-netstat-dual-10ports.txt](2026-12-05-T-PARALLEL-COORD-dual-live/run2-netstat-dual-10ports.txt)
  - 2 台同時 Paper プロセス証拠: [run2-paper-dual-procs.txt](2026-12-05-T-PARALLEL-COORD-dual-live/run2-paper-dual-procs.txt)
  - 3 秒間隔リアルタイム監視ログ: [run2-simultaneous-monitor.log](2026-12-05-T-PARALLEL-COORD-dual-live/run2-simultaneous-monitor.log)
  - 終了後クリーン状態: [run2-coord-status-after.txt](2026-12-05-T-PARALLEL-COORD-dual-live/run2-coord-status-after.txt)
  - 証跡 JSON: [run2-slot3-tax.json](2026-12-05-T-PARALLEL-COORD-dual-live/run2-slot3-tax.json) / [run2-slot2-money-top.json](2026-12-05-T-PARALLEL-COORD-dual-live/run2-slot2-money-top.json)
  - スクリーンショット（Playwright 撮影・計 4 枚）:
    - `slot-3` (`tax`): `shots-slot3-tax/01-ジョブズ税.png`, `02-看板店.png`, `03-取引結果.png`
    - `slot-2` (`money-top`): `shots-slot2-money-top/01-所持金トップ.png`

---

## 3. 未検証範囲（明記）

- **`real-client-test.ps1` の実 Minecraft 26.2 クライアント起動（`slot-2`/`slot-3` 経由の画面撮影）**: 予約キュー統合・動的ポート化・本番拒否・隔離プローブ T1〜T7・独立パトロールは PASS 済みだが、実クライアント画面起動自体は今回未実施（次回実クライアント検証時に動作確認）。
