# S6-F — 自作チェスト shop

親: [S6-MARKET.md](../progress/S6-MARKET.md)  
対象: `C:\Users\12100f\Desktop\26.2`  
前提: S6-0 hold/capture **CLOSED PASS** / S6-1 QuickShop **Fallback**

## MVP

- **販売**と**買取**の両方
- **手置き看板は不要** — `/fugushop create` が壁看板を自動設置
- チェスト上に **商品 ItemDisplay** ＋ 価格（販売=緑 / 買取=赤）— **表示距離 約15マス**（遠いと消える）
- チェスト or 看板 **左クリック** で 1 個取引
- 店主はチェスト右クリックで在庫。他人は開けない
- 日本語名: 同梱 `lang/ja_jp.json`（Minecraft 公式翻訳）
- 決済: hold → 在庫移動 → capture（失敗時 release）

## 使い方

1. チェストに商品を入れる（販売）／空きを確保（買取）  
2. 対象アイテムを手に持ち、チェストを見て  
   - `/fugushop create 1.00` → **販売**（手動価格）  
   - `/fugushop create 1.00 買取` → **買取**  
   - `/fugushop create oracle` → **Oracle 購読**（看板に ★、30秒ごと再描画）  
3. 別アカが左クリックで取引  
4. `/fugushop change oracle` / `/fugushop change 1.00` で価格モード切替  
5. `/fugushop remove` または破壊で削除  
6. `/fugushop refresh` で看板・表示を再配置

### Oracle 購読（2026-08-09）

- `pricingMode=ORACLE` の店は `PriceOracleService.getQuote(material key)` を購読
- カタログ無ければ `oracle-fallback-minor`（default 100 = 1.00）
- 既存店は `MANUAL`（`shops.yml` に無ければ互換）
- スモーク: diamond を手に持ち `/fugushop create oracle` → 看板が `102.00 ★` 等

**Oracle 購読 LIVE PASS 2026-08-09** — create oracle / 表示 / 取引まで通確認。

### 2026-08-09 — UX: 自動看板 + ItemDisplay

- 手で看板を置く手順は不要のまま、create 時に壁看板を自動設置
- チェスト上に Paper `ItemDisplay` で商品表示（PacketEvents 不要）

### 2026-08-09 — F2–F5 offline PASS / S6 close

- 購入: `ShopPurchaseService` hold → 在庫取出 → capture（失敗時 release）
- 永続: `ShopStore` → `plugins/FuguSignShop/shops.yml`
- unit: `ShopPurchasePathTest` + `ShopPriceParserTest` PASS
- 証拠: `s6-f-offline-close-2026-08-09.json` / `s6-close-2026-08-09.json`
- **友達 LIVE F2–F5** は下表チェックリストのまま任意フォロー

### 2026-08-08 — F1 PASS

- 起動一覧に `FuguSignShop`、QuickShop / packetevents / spike **なし**
- ログ: `FuguSignShop enabled currency=fugu_coin shops=0`
- 証拠: `s6-f-live-f1-2026-08-08.json`

## Gate（LIVE）

| # | 条件 | 状態 |
|---|------|------|
| F1 | enable（QS 無し） | **PASS** |
| F2 | 友達が 1 個購入 → buyer 減 / seller 増 / アイテム移動 | **LIVE 報告あり**（看板時代）／チェスト左クリックで再確認可 |
| F3 | NSF で残高・在庫不変 | **offline PASS** |
| F4 | hold 後在庫失敗で release | **offline PASS** |
| F5 | restart 後 shop 残存 | **offline PASS**（YAML） |

## D-006

QuickShop UX を残す条件は満たせず Fallback。自作チェスト shop が D-006 の代替パス。
