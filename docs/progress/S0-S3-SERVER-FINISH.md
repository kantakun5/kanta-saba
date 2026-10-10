# S0〜S3 サーバー側仕上げ — クローズ記録

更新: 2026-08-02  
バッチ名: S0–S3 Server Finish（Fabric は対象外）  
配備: `C:\Users\12100f\Desktop\26.2`

## 1. 結論

**サーバー側仕上げバッチは完了。**  
フル製品 D-022（Fabric 必須・dual approval・完全 FSM・HUD）は別物で未着手のまま。

## 2. 受入条件と結果

| Slice | 合格条件 | 結果 | 根拠 |
|-------|----------|------|------|
| S0 | manifest + preflight が Paper/Vault/FuguCore SHA を照合 | PASS | `stage-prod-26.2.ps1` → `run-preflight-local.ps1` / `evidence/s0-preflight/` |
| S1 | snapshot 無し・不正で ACTIVE にならない。正しい snapshot で ACTIVE | PASS | BOM 事故で MAINTENANCE → 修正後 ACTIVE LIVE |
| S2 | Core に configure ゲート。`companion-required=false` でプレイ可 | PASS | default false / LIVE 参加可。`true` 実機は後回し |
| S3 | save barrier / nosave / Vault / login reward / payload / `/fugu vault` | PASS | claim LIVE + nosave LIVE（下記） |

## 3. LIVE 検証ログ（重要）

### 3.1 Claim happy path（2026-08-02）

```
claim claimStatus=CLAIMED entitlementStatus=FULFILLED
saveObserved=true physicalDelivered=true
```

根因と修正履歴:

1. UTF-8 BOM で controller JSON が読めず MAINTENANCE → no-BOM 書込 + BOM strip  
2. 旧パス `world/playerdata` → MC 26.2 は `world/players/data`  
3. `World.getWorldFolder()` が `world/dimensions/minecraft/overworld/` を返す → **level root へ walk-up**（最終修正）

実装: `PlayerdataPaths.resolveLevelRoot` / `PlayerdataSaveBarrier`

### 3.2 Claim nosave（故障注入）

```
claim claimStatus=QUARANTINED entitlementStatus=AVAILABLE
saveObserved=false physicalDelivered=false
```

設計どおり（物理付与なし）。

### 3.3 Vault

- provider=`FuguCore`
- `depositSyncSuccess=false` / D-017 sync refuse → **意図的**

## 4. 実装した主な成果物

| 領域 | パス |
|------|------|
| Core プラグイン | `fugu-core-plugin/` |
| Controller snapshot | `fugu-controller/.../DesiredStateSnapshot.java` |
| Platform manifest | `distribution/manifests/platform-s0-s3.json` |
| Stage | `distribution/scripts/stage-prod-26.2.ps1` |
| Controller 操作 | `distribution/scripts/controller-set-desired.ps1` |
| Phase A verify | `distribution/scripts/verify-phase-a-claim-path.ps1` |
| Preflight | `distribution/scripts/run-preflight-local.ps1` |
| DiscordSRV pin | `distribution/scripts/pin-discordsrv.ps1` + artifacts（S4 用・本線停止中） |
| S4 Hub | `fugu-discord-hub/`（LIVE 到達後 PAUSED） |

## 5. 明示的にやらなかったこと

- Fabric Companion / packwiz 実クライアント / HUD  
- D-019 dual approval / D-016 完全 maintenance FSM  
- Vault 非同期 write  
- Discord bot token / 必須リンク本番（S4 — 一時停止、LIVE 到達済）  
- Jobs / AxMinions / QuickShop（S5+）

## 6. 運用コマンド（再確認用）

```text
/fugu status
/fugu vault
/fugu reward
/fugu mailbox
/fugu claim
/fugu claim nosave
/fugu selftest
```

MAINTENANCE 時は `/fugu status`（と selftest）のみ。

## 7. 関連ドキュメント

- 生きている進捗正本: [../STATUS.md](../STATUS.md)
- 片付けチェックリスト: [S0-S3-SERVER-CLEANUP.md](S0-S3-SERVER-CLEANUP.md)
- 書類マップ: [../README.md](../README.md)
- 設計台帳: [../../plans/INDEX.md](../../plans/INDEX.md)（設計。実装進捗は STATUS を見ること）
- S4 以降ゲート: [../ROADMAP-S4-S10.md](../ROADMAP-S4-S10.md)
- 証拠索引: `distribution/spikes/evidence/s0-s3-cleanup/`
