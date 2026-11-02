# S-AUCTION-SPIKE — AuctionHousePlugin 製品判定（I-050 / D-055）

> **履歴（2026-10-24）:** `fugu-spike-auction` のコードは [B-104](../batches/B-104-SPIKE-CLEANUP.md) で削除済み。この文書は当時の手順・結果。

親: [B-055-AUCTION-SPIKE.md](../batches/B-055-AUCTION-SPIKE.md)  
対象ランタイム: `C:\Users\12100f\Desktop\26.2`（検証のみ）  
本番 `C:\Users\12100f\Desktop\26.2 - コピー` は触らない。  
方針: Bridge は作らない。G1–G7 を測って **Adopt / Fallback** だけ決める。

## 候補

| 製品 | version | 配布 | 備考 |
|------|---------|------|------|
| AuctionHousePlugin | **1.5.1** | Hangar `ElaineQheart/AuctionHousePlugin` | 第一試験。26.2 明記 / GPL / `depend: [Vault]` |
| Lost-Auction | 1.2.2 | Hangar `MintyItanium/Lost-Auction` | **G1 FAIL のときだけ。** 今回は未試験 |
| FuguSpikeAuction | 0.1.0-B055 | monorepo `fugu-spike-auction` | Event 走査 + listing dump + 任意 seed。本 Bridge ではない |

License: GPL（Hangar 表記）。SHA は証拠 JSON。`artifacts.lock.json` の production BOM には載せていない。

## Gate

QuickShop と同じ読み方。G1–G5 全部 PASS **かつ** G7 PASS → **Adopt**（次バッチで Bridge）。どれか FAIL → **Fallback**。

| # | 条件 | 見るもの |
|---|------|----------|
| G1 | Paper 26.2 で enable | 起動ログ |
| G2 | 決済前 cancel | 公開 event / API。無ければ FAIL |
| G3 | restart 後 listing ID が同じ | 出品 → stop → start |
| G4 | item / 数量 / 価格が取れる | ログまたは観測 plugin |
| G5 | cancel 後 Fugu 残高不変 | `/fugu balance`。hook が無いなら FAIL |
| G6 | 保存場所 | `plugins/<製品>/` |
| G7 | チャット入札を Fugu 側に置換できる見込み | 製品チャット入札を止められる / 無視できる。**GUI だけの bid は FAIL** |

## 手順（検証）

サーバ停止後:

```powershell
$env:JAVA_HOME = "C:\fugu-work\tools\jdk-25"
powershell -File C:\Users\12100f\Desktop\じさく\distribution\scripts\pin-auctionhouse.ps1
# copy distribution/artifacts/AuctionHouse-1.5.1.jar → Desktop\26.2\plugins\
# optional: build :fugu-spike-auction:jar → FuguSpikeAuction.jar
# start.bat（JDK C:\fugu-work\tools\jdk-25）
```

1. 起動ログで `AuctionHouse enabled`（VaultUnlocked の plugin 名は `Vault`。Fugu 以外の Economy は足さない）
2. 公開 purchase/bid Event が無ければ G2 FAIL
3. 出品 1 件（プレイヤーが居なければ観測 plugin が `JsonNoteStorage.createNote` で DIRT seed 可）
4. `/fuguah` またはログで item / 数量 / 価格
5. `/stop` → 起動 → 同じ listing ID
6. チャットに数字だけ打って製品が入札するか（GUI bid のみなら G7 FAIL）
7. 終わったら製品 jar と `FuguSpikeAuction.jar` を検証 `plugins\` から外す

### 製品の決済（1.5.1 ソース / バイトコード）

- BIN: `ConfirmBuyGUI` → `ItemNoteStorage.setSoldIfOnAuction` のあと `eco.withdrawPlayer`。Event なし。応答を見ない
- bid: `ConfirmBidGUI` も同様に `withdrawPlayer`
- 検索チャット: `ChatInputManager` は `activePlayers` のときだけ `AsyncPlayerChatEvent` を cancel

FuguCore の Vault 同期 write は D-017 で fail-closed。製品は失敗しても item を渡しうる。

## コマンド早見

| 目的 | コマンド |
|------|----------|
| 製品 AH | `/ah` `/ah sell <price>` `/ah bid <price>` |
| 観測 dump | `/fuguah` |
| Core 残高 | `/fugu balance` |

## まだやらない

- 自作オークション GUI / チャット入札本実装
- Core への AH Bridge
- 本番 jar
- Jobs 税

## LIVE 結果

### 2026-09-07 — **CLOSED Fallback**

| Gate | 結果 |
|------|------|
| G1 | PASS（`AuctionHouse enabled` 91ms / 再起動後も enable） |
| G2 | **FAIL**（公開 Event 0。Vault `withdrawPlayer` 直呼び） |
| G3 | PASS（`noteID=00000000-0000-4000-8000-00000000a055` が restart 後も同じ） |
| G4 | PASS（DIRT×4 / price=10.0 を観測 plugin が取得） |
| G5 | **FAIL**（cancel hook なし）。参考: Vault withdraw probe は FAILURE・残高不変（D-017） |
| G6 | PASS（`plugins/AuctionHouse/` + `data/notes.json`） |
| G7 | **FAIL**（timed bid は GUI + `/ah bid`。数値チャットは入札にならない） |
| **判定** | **Fallback**（次バッチで自作 `fugu-auction`） |

証拠: `distribution/spikes/evidence/s-auction/s-auction-spike-2026-09-07.json`

- Lost-Auction 1.2.2 は G1 PASS のため未搭載
- 本番 plugins に AH 製品なし
- プレイヤー DB 未コピー
- ピン jar は `distribution/artifacts/AuctionHouse-1.5.1.jar`（gitignored）。lock の production BOM 未追加
