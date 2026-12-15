# B-234b ゲート 2（専用自己完結ハーネス）実施計画

- **作成日**: 2026-12-15
- **親計画**: [B-234b-FUGU-TV-PAPER-PLUGIN.md](B-234b-FUGU-TV-PAPER-PLUGIN.md) v11 §3.3 ゲート 2
- **詳細設計**: [../audits/2026-12-13-B-234b-design.md](../audits/2026-12-13-B-234b-design.md) §6.3
- **承認**: 承認③ 受領済み（2026-12-15 ユーザー「1A」＝選択肢 1・**方式 A**）
- **状態**: 実施中（実 Paper 起動 0・試験資金給付 0・共有スクリプト/共有スロット接触 0）

## 1. 目的と境界

ゲート 3（実機 5 起動）で使う専用自己完結ハーネス 3 ファイルを作成し、ダミー依存のみの `-SelfTest` 全 PASS と、ゲート 2 末尾の最終 clean HEAD 固定（`build/fugu-tv-artifacts.json`）までを完了する。

- **編集対象（新規 3 ファイルのみ）**
  1. `distribution/scripts/stage-tv-verify.ps1`
  2. `distribution/live-test/scenarios/b234b-fugu-tv.mjs`
  3. `distribution/live-test/overlays/b234b-tv-verify-purchase.yml`
- **禁止**: 既存共有スクリプト（`live-test.ps1` / `run.mjs` / `config-swap.mjs` / `fugu-coord.ps1` / `stage-prod-26.2.ps1` / `build-unified-resourcepack.ps1`）の改変、ハーネスからのそれら呼出（0 呼出）、共有スロット `slot-1..3` 書込、実 Paper 起動、資金給付、`main` 変更、本番接触。
- **端末外遮断方式**: **方式 A（隔離合格モード）**。UAC は実機実行時にユーザーへ事前確認する。ゲート 2 の `-SelfTest` は FW 変更をダミー化（実 FW 非接触）。

## 2. 成果物の内部契約

### 2.1 `stage-tv-verify.ps1` のモード

| モード | 用途 | 実 Paper |
|---|---|---|
| `-SelfTest` | ダミー依存のみの全異常経路立証（`%TEMP%\fugu-tv-selftest-<guid>` のみ） | 0 |
| `-FinalizeManifest` | ゲート 2 末尾の clean HEAD 単一来歴 `build/fugu-tv-artifacts.json` 固定 | 0 |
| `-Run`（ゲート 3 用・本計画では実走しない） | 4 環境 5 起動の通し実行 | ゲート 3 承認後のみ |

### 2.2 PowerShell ⇄ Node の受け渡し契約

`stage-tv-verify.ps1` は各起動で以下を環境変数＋`launch-context.json` で `b234b-fugu-tv.mjs` へ渡す。

- `B234B_STAGE_REAL_PATH`, `B234B_OUTER_RUN_ID`, `B234B_STAGE`, `B234B_BOOT_LABEL_OR_PHASE`, `B234B_LAUNCH_NONCE`
- `B234B_EXPECTED_BOOT_INSTANCE_ID`, `B234B_DEPLOYMENT_ID`, `B234B_PAPER_PID`
- `B234B_RCON_HOST=127.0.0.1`, `B234B_RCON_PORT=25578`, `B234B_GAME_PORT=1126`
- `B234B_EVIDENCE_DIR`, `B234B_SCENARIO_BUDGET_MS`, `B234B_ISOLATION_MODE=A|B`
- `B234B_BOT1=fugubot1`, `B234B_BOT2=fugubot2`
- 出力: `<evidence>/scenario-result-<label>-<launchNonce>.json`（`writeReport` 使用）

`assertTargetOwnershipBeforeConnect` は PowerShell 側（`Get-NetTCPConnection` + `Get-CimInstance Win32_Process`）で実装し、Node 側は起動直前に `stage-tv-verify.ps1 -VerifySocketOwnership -Json` を子プロセスとして 1 回だけ呼ぶ（共有スクリプト 0 呼出）。

### 2.3 `-SelfTest` 立証マトリクス（設計 §6.3 行617 の全項目）

1. 禁止経路（共有スクリプト名の呼出検出・共有スロットパス書込検出で即失敗）
2. 3 層排他ロック（`runner.lock` / `port-1126-25578.lock` / `<stage>\.verify-stage.lock` の二重取得失敗）
3. `gitWorktreeDirty` 不一致・最終 clean HEAD／4 JAR／検査 A/B 対象 2 JAR／依存構成／ハーネス 3 ファイル SHA-256 不一致
4. JDK/Node 実パス不一致
5. 2 系統起動意図混在＆`boot-identity` 非循環検証失敗
6. 全ソケット直前 OS 所有不一致／鮮度 > 2,000ms／開設瞬間監視途切れ／予期せぬ切断の再接続拒否／計画再接続の再ゲート
7. `FuguCore` 報酬 8 キー実効値不一致
8. 起動別原状復元（元ファイル不在含む）不一致
9. 4 点同時成立停止証跡欠落または `unresolvedCoreCalls > 0` 時の再利用・削除停止
10. 名前付きパイプ HMAC 異常
11. 退避読み戻し失敗時の非削除
12. `-CleanupStale` 不明時非削除
13. 方式 A/B 判定分離（方式 B は `OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION` で隔離合格に昇格しない）

## 3. 分担（ファイル非重複）

| レーン | 担当 | 対象 |
|---|---|---|
| H1 | `meta/muse-ember-1.1#max` | `stage-tv-verify.ps1`（モード骨格・ロック・マニフェスト照合・復元・証拠 A/B・`-SelfTest`・`-FinalizeManifest`） |
| H2 | `meta/muse-ember-1.1#max` | `b234b-fugu-tv.mjs`（自己完結 RCON・ソケット開設瞬間監視・4 環境シナリオ・期待表） |
| H3 | `meta/muse-ember-1.1#max` | `b234b-tv-verify-purchase.yml`（物理封止 7 キー反転 overlay）＋ H1/H2 のレビュー補助（書込なし） |

H1 と H2 は §2.2 の契約にのみ依存し、相互ファイルを編集しない。

## 4. 受入基準

1. `-SelfTest` 全 PASS（`%TEMP%` 完全隔離・実 Paper 0・実ポート 0・共有スロット 0）。
2. ハーネス領域 独立パトロール（新規セッション Read-Only・異種モデル混成）で `P0=0 / P1=0`。
3. ゲート 2 末尾: パトロール追記コミット後の clean HEAD で
   `:fugu-tv-core:test :fugu-tv:test :fugu-tv:check :fugu-core-plugin:jar :fugu-villager-bridge:jar :fugu-tv:jar :fugu-tv:verifyJar --rerun-tasks --no-daemon` を実行し、
   `build/fugu-tv-artifacts.json`（4 JAR・検査 A/B 対象 2 JAR・`verifyIsolationRuntimeDeps`・ハーネス 3 ファイル SHA-256・`finalCleanHeadSha`）を固定。
4. 実 Paper 起動 0・資金給付 0・共有スクリプト改変 0 を証跡で明示。

## 5. 非対象（ゲート 3 以降）

- 実 Paper 5 起動、非 MOD 2-Bot 実測、試験資金給付、方式 A の実 FW 適用、4 点同時成立停止証跡の実測、`本作業枝 → main` 統合。
