# Spikes & LIVE 証拠

手順の詳細より先に、進捗は **[docs/STATUS.md](../../docs/STATUS.md)** を見ること。  
元ルートとの対応: **[docs/progress/ROUTE-VS-NOW.md](../../docs/progress/ROUTE-VS-NOW.md)**  
S0〜S3 仕上げ / 片付けは完了記録: [FINISH](../../docs/progress/S0-S3-SERVER-FINISH.md) / [CLEANUP](../../docs/progress/S0-S3-SERVER-CLEANUP.md)

## ホーム

| | パス |
|--|------|
| 本番 | `C:\Users\12100f\Desktop\26.2 - コピー` |
| 検証（stage 既定） | `C:\Users\12100f\Desktop\26.2` |

再配置: `../scripts/stage-prod-26.2.ps1`  
起動: 各フォルダの `start.bat`

## スクリプト

| スクリプト | 用途 |
|------------|------|
| `../scripts/stage-prod-26.2.ps1` | ビルド成果を Desktop\26.2 へ（preflight 含む）。S0〜S3 再検証は `-SkipDiscord` |
| `../scripts/controller-set-desired.ps1` | desired-state.json（UTF-8 no BOM） |
| `../scripts/run-preflight-local.ps1` | Paper/Vault/FuguCore SHA |
| `../scripts/verify-phase-a-claim-path.ps1` | claim path + evidence |
| `../scripts/capture-s03-polish-evidence.ps1` | config/log スナップショット |
| `../scripts/smoke-companion-required.ps1` | CLEANUP B1: companion-required true/false 切替 |
| `../scripts/pin-discordsrv.ps1` | DiscordSRV 1.30.5 pin（S4 用） |

## 証拠ディレクトリ

`evidence/<id>/` にログ・JSON を置く。

| id | 内容 |
|----|------|
| `s0-s3-cleanup/` | 書類・証拠索引（CLEANUP A） |
| `s3-economy/` | claim LIVE closeout、orchestration、boot |
| `s0-preflight/` | preflight 結果 |
| `s0-s3-polish/` | polish スナップショット |
| `s0-s3-finish/` | finish バッチ pointer |
| `s4-discord/` | S4 LIVE 到達後 PAUSED（本線ではない） |
| `handshake/` / `playerdata/` | 初期 spike（履歴） |

## 再確認コマンド（S0〜S3）

```text
/fugu status
/fugu vault
/fugu reward → /fugu claim          # CLAIMED / saveObserved=true
/fugu claim nosave                  # QUARANTINED
```

Fabric: `B-200` 以降 `companion-required: true` が既定（configuration-phase hello 実装済み。検証は `live-test.ps1 -Scenario b200-companion-required` ＋ `real-client-test.ps1 -RequireCompanion`）。  
DiscordSRV / FuguDiscordHub はサーバーに残ってよいが **本線作業にしない**（S4 再プランまで）。
