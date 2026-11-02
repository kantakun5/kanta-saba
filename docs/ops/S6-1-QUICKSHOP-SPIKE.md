# S6-1 — QuickShop-Hikari 互換 spike

> **履歴（2026-10-24）:** `fugu-spike-quickshop` のコードは [B-104](../batches/B-104-SPIKE-CLEANUP.md) で削除済み。この文書は当時の手順・結果。

親: [S6-MARKET.md](../progress/S6-MARKET.md)  
対象ランタイム: `C:\Users\12100f\Desktop\26.2`  
方針: Bridge は作らない。決済前 hook・shop ID・在庫・二重決済の可否だけ実測。

## 候補

| 製品 | version | 配布 | 備考 |
|------|---------|------|------|
| QuickShop-Hikari | **6.2.0.11** | Modrinth `ijC5dDkD` | game_versions は 26.1.2 まで明記。**26.2 は G1 boot 実測** |
| packetevents | **2.13.0** (spigot) | Modrinth | 仮想 display + **per-player UI/locale**。無いとパネルが空になる |
| FuguSpikeQuickShop | 0.1.0-S6 | monorepo | `ShopPurchaseEvent` 観測 + 任意 cancel |

License: AGPL-3.0-only。SHA は `artifacts.lock.json` 参照。

## Gate

| # | 条件 | 判定 |
|---|------|------|
| G1 | Paper 26.2 で enable | 起動ログ |
| G2 | 決済前 cancel 可能 | `ShopPurchaseEvent` + `/fuguqs cancel on` |
| G3 | restart 後 shop ID 安定 | 店舗作成 → stop → start |
| G4 | shop / item / 数量が取れる | `/fuguqs` trace |
| G5 | cancel 後残高不変 | `/fugu balance` |
| G6 | stateful パス記録 | `plugins/QuickShop*` |

G1–G5 全部 PASS → **Adopt**（S6-2 Bridge）。どれか FAIL → **Fallback**（自作看板 shop）。

## 手順

```powershell
# サーバ停止後:
powershell -File C:\fugu-work\distribution\scripts\pin-quickshop.ps1
powershell -File C:\fugu-work\distribution\scripts\pin-packetevents.ps1
powershell -File C:\fugu-work\distribution\scripts\stage-prod-26.2.ps1 -StageS5 -StageS6
# start.bat
```

1. 起動ログで `packetevents` / `QuickShop-Hikari` / `FuguSpikeQuickShop` enable  
2. `Invalid display provider` 警告が消えていること  
3. `/qs help` 等で店舗作成（看板+チェスト）— コントロールパネルに価格・ボタンが見えること  
4. 友達が購入試行 → `/fuguqs` に event  
5. `/fuguqs cancel on` → 再購入 → 残高不変  
6. `/stop` → `start.bat` → 同一店舗が残るか  
7. `plugins/` 配下の QuickShop データパスをメモ  

### 売買のコツ（Paper 26.2 実測）

- **店主では買えない。** 購入は **別アカ**
- **管理/トレード GUI は使えない**（下記 Semver crash）→ `TRADE_DIRECT` で購入試験
- 買い手: 看板を**左クリック** → 1 個即購入 / **スニーク+左** → 全部
- 店主: 右クリックはチャット CONTROL_PANEL（文言が薄い／空でも店舗自体は生きている）

### 2026-08-08 — 管理 UI が出ない（原因確定）

- ログ: `SemverException: Invalid version (no patch version): 26.2.build.87`
- 発生箇所: `CONTROL_PANEL_UI` / `TRADE_UI` → TNE `PaperInventory.build` → Paper 版文字列を semver として parse
- クリックするたび `Could not pass event PlayerInteractEvent to QuickShop-Hikari`
- **対応**: GUI を捨て、`interaction.yml` を **TRADE_DIRECT / TRADE_DIRECT_ALL + CONTROL_PANEL(chat)** に戻す
- Modrinth 互換表記は 26.1.x まで。26.2 は公式対象外の可能性大


## コマンド早見

| 目的 | コマンド |
|------|----------|
| 直近 event | `/fuguqs` |
| cancel 実験 on/off | `/fuguqs cancel on` / `off` |
| Core 残高 | `/fugu balance` |
| QuickShop | `/qs`（製品ヘルプ） |

## まだやらない（S6-2）

- MONEY hold/capture Bridge
- item entitlement 同梱
- 税・Governor

## 完了条件

- G1–G6 を evidence に記入
- STATUS に **Adopt** または **Fallback** を固定

## 判定ルール（固定・変更しない）

| 結果 | 条件 | 次 |
|------|------|-----|
| **Adopt** | G1–G5 すべて PASS | S6-2 `FuguQuickShopBridge` |
| **Fallback** | G1–G5 のいずれか FAIL | 自作看板・チェスト shop（D-006） |

G6（state パス）は Adopt/Fallback どちらでも evidence 必須。

## LIVE 結果

### 2026-08-08 — **CLOSED Fallback**

| Gate | 結果 |
|------|------|
| G1 | PASS（enable） |
| G2 | **FAIL** |
| G3 | INCONCLUSIVE |
| G4 | **FAIL** |
| G5 | **FAIL** |
| G6 | PASS（`plugins/QuickShop-Hikari/`） |
| **判定** | **Fallback**（自作看板・チェスト shop / D-006） |

証拠: `distribution/spikes/evidence/s6-market/s6-1-live-fallback-2026-08-08.json`

- チャット CONTROL_PANEL: 「ショップコントロールパネル:」ヘッダのみ繰り返し（スクショ確認）。ボタン・価格なし
- PacketEvents 導入後も改善なし
- GUI（`CONTROL_PANEL_UI`/`TRADE_UI`）: `SemverException: Invalid version (no patch version): 26.2.build.87` で毎回クラッシュ
- 友達アカでも購入不可（ユーザー報告）
- → **QuickShop 不採用。S6-2 Bridge は開始しない**

### 2026-08-08 — display provider 不足（途中）

- 現象: ショップコントロールパネルに「店主」だけ表示、購入できない
- ログ: `Invalid display provider! No compatible display backend found`（ProtocolLib/PacketEvents 無し）
- 対応: **packetevents-spigot 2.13.0** を pin/stage、`shop.display-protocol: packetevents` に変更
- 結果: display 警告は消えたが UI/購入は復旧せず → Fallback
