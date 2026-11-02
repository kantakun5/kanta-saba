# S5-1 — Jobs / CMILib / AxMinions 互換 spike 手順

> **履歴（2026-10-24）:** `fugu-spike-jobs` のコードは [B-104](../batches/B-104-SPIKE-CLEANUP.md) で削除済み。この文書は当時の手順・結果。

親: [S5-JOBS-AXMINIONS.md](../progress/S5-JOBS-AXMINIONS.md)  
対象ランタイム: `C:\Users\12100f\Desktop\26.2`  
方針: 詳細パラメーターは触らない。同時 load・event 観測・SHA 固定・seller 非到達だけ。

## 候補（plans 確定版）

| 製品 | 候補 version | 配布 | 備考 |
|------|--------------|------|------|
| Jobs Reborn | **5.2.6.6** | Spigot / 正規配布 | D-020 採用確定。CMILib 必須 |
| CMILib | Jobs 同梱依存に合わせる | Jobs 配布元指示 | Q-057 |
| AxMinions | **1.0.20** | Hangar | D-021。seller 無効運用。jar 内 `plugin.yml` は 1.0.19 のまま（upstream の bump 漏れ） |
| LuckPerms | **5.5.65** | download.luckperms.net | Vault permission provider。Jobs が要求、TAB の GROUPS ソートも依存 |

いずれも `artifacts.lock.json` が `UNVERIFIED_PLACEHOLDER` のままなら **本番 BOM に載せない**。spike 後に SHA pin。

## 手順（概要）

1. **隔離** — 本番ワールドを壊さないなら Desktop\26.2 で可。不安ならコピー環境  
2. **pin スクリプト作成** — `pin-jobs.ps1` / `pin-axminions.ps1`（Discord と同型）  
3. **stage** — jar を `plugins/` へ。Hub/Discord は `-SkipDiscord` 可  
4. **起動 smoke** — Paper + Vault + FuguCore + CMILib + Jobs + AxMinions 同時 enable  
5. **観測**  
   - Jobs: 何らかの job action → `JobsPaymentEvent` が飛ぶか（Bridge 前は Vault 経路でも可）  
   - AxMinions: 配置・基本作業。seller UI / 自動売却が無効または非到達  
6. **state パス記録** — Jobs DB、AxMinions H2/data の実パスを evidence へ  
7. **停止手順** — `/stop`、残ファイル、再起動後の状態  
8. **証拠** — `distribution/spikes/evidence/s5-jobs-axminions/s5-1-*.json`

## まだやらない（S5-2 以降）

- MONEY→0 + Core SOURCE 投稿（FuguJobsBridge）
- 非同期 Core API 実装
- seller Bridge 化

## いまやること（LIVE）

```powershell
# サーバ停止後:
powershell -File C:\fugu-work\distribution\scripts\stage-prod-26.2.ps1 -StageS5
# start.bat
```

1. 起動ログで `CMILib` / `Jobs` / `AxMinions` / `LuckPerms` / `FuguSpikeJobs` enable  
2. `[Jobs] Vault detected but Permission plugin still missing!` と TAB の警告 2 件が消えていること  
3. `/jobs browse` → job に join → 木を切る等  
4. `/fuguspikejobs` で `JobsPayment money=…` が出る  
5. `/fugu balance` が増えていないこと（F2 の実測確定。D-017 で Vault deposit が落ちるため）  
6. AxMinions を配置（seller / 自動売却は触らない・無効確認）  
7. `plugins/Jobs/` と `plugins/AxMinions/data/` の存在をメモ  

結果を教えてくれれば evidence を埋めて S5-1 を閉じる。

### コマンド早見

| 目的 | コマンド |
|------|----------|
| Job 一覧 / 参加 | `/jobs browse` → `/jobs join woodcutter` |
| 支払い trace | `/fuguspikejobs` |
| Core 残高 | `/fugu balance` |
| Vault 経路の自己診断 | `/fugu vault selftest` |
| ミニオン配布 | `/axminions give <player> <type> [amount] [level]` |
| 権限確認 | `/lp user <player> info` |

`type` は `plugins/AxMinions/minions/` の 8 種: `collector` `crafter` `farmer` `fisher` `lumber` `miner` `seller` `slayer`。MVP は seller を使わない。

AxMinions は `plugin.yml` に commands を持たず Lamp/Brigadier で登録するため、root は `axminions`（別名 `minion` / `minions`）でサブコマンド必須。単体で叩くと "Unknown or incomplete command" になる。

## 完了条件（S5-1）

- 同時起動・停止 smoke PASS  
- JobsPaymentEvent 実測 trace（ログ or 一時 listener）  
- artifact SHA-256 を lock に記入（UNVERIFIED 解消）  
- AxMinions seller 非到達・Jobs 非二重化の初期メモ
