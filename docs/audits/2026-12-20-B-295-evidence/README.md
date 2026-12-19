# B-295 検証証跡インデックス（2026-12-20）

すべて 2026-12-20 JST の検証で取得。秘密値・API キー・shared-secret の実値は含まない。

## ライブテスト `ai-price`（slot-2・2 回連続 PASS）

| ファイル | 内容 |
|---|---|
| `ai-price-run1.json` / `ai-price-run2.json` | live-test 証跡 JSON（`pass=true`, steps 6/6, `fuguVia=0`, 設定復元一致） |
| `ai-price-run1-paper.log` / `ai-price-run2-paper.log` | 各実行の Paper ログ |
| `ai-price-run1-paper.err.log` / `ai-price-run2-paper.err.log` | 各実行の Paper stderr |
| `ai-price-run1-node.log` / `ai-price-run2-node.log` | シナリオ node ログ |
| `live-ai-price-run1.log` / `live-ai-price-run2.log` | live-test.ps1 実行ログ（成功 2 回） |
| `debug/live-ai-price-run1b.log` | デバッグ途中の失敗ログ（overlay 追加後・PullGate 対応前） |
| `debug/live-debug-pull.log` | デバッグ用一時シナリオ実行ログ（原因特定用・シナリオは削除済み） |

## 共有ワーカー（8798）プロビジョン・常駐・自動再起動（main 統合前）

| ファイル | 内容 |
|---|---|
| `provision-dryrun.json` | DryRun 出力（infra 前後 `MANAGED`・世代再計算 OK・秘密一致） |
| `provision-apply.json` | `-Apply` 出力（6 ファイル変更・Bridge `worker-base-url` 更新・前後分類 `MANAGED`） |
| `b295-provision-leases.json` | プロビジョン時に取得した slot-2/slot-3 有効リース ID（検証後 release 済み） |
| `supervisor-direct-pid.txt` | main 統合前に直接起動したスーパーバイザ PID（11152） |
| `shared-worker-propose.json` | `/v1/propose` 検証結果（HTTP 200・`deploymentIdMatch=true`・`warnings=[jev-1.13.0]`） |
| `shared-worker-restart.json` | worker kill→自動再起動（30636→32940・generation 2・health 200） |

## COLD_STOP 非干渉

| ファイル | 内容 |
|---|---|
| `coldstop-noninterference-running.json` | 稼働中: 全ターゲット起動ポートに 8798 なし／CIM 走査で worker・supervisor のコマンドラインに全ターゲットパスなし／予約停止 slot-2・一時 Fixture の `Assert-FuguTargetServerStopped` が `stopped=true` |
| `coldstop-noninterference-stopped.json` | 停止後: 同じ 2 ターゲットで `stopped=true`、稼働有無で `identical=true` |

## 環境メモ

- slot-2 の claim-proof 台帳不整合は、検証前に `%LOCALAPPDATA%\Temp\opencode\b295-claim-proof-backup-slot-2\` へ退避（`pre-hashes.txt` に SHA-256 記録）し、FuguCore に再初期化させた。
- 検証後: slot-2/slot-3 の Bridge 設定は `worker-base-url: "http://127.0.0.1:8798"` へ更新済み（成果物）、共有ルートは `%LOCALAPPDATA%\fugu-verify\shared-proposal-worker\` に配置済み。slot-2/slot-3 の coord リースは解放済み（後続の main 統合後タスク登録は `docs/audits/2026-12-20-B-295-verification.md` §5 参照）。
