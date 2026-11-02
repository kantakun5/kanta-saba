# B — オークション製品 spike（I-050 / D-055）

状態: **CLOSED Fallback**（2026-09-07）  
> **履歴（2026-10-24）:** `fugu-spike-auction` のコードは [B-104](B-104-SPIKE-CLEANUP.md) で削除済み。この文書は当時の手順・結果。
実装はこの計画書のゴール・非ゴール・ロックした判断だけ。  
進捗正本: [STATUS.md](../STATUS.md)  
設計: [plans/06-MARKET-CASINO.md](../../plans/06-MARKET-CASINO.md) §5 / D-040 / D-055  
手本: [ops/S6-1-QUICKSHOP-SPIKE.md](../ops/S6-1-QUICKSHOP-SPIKE.md)（Adopt / Fallback）  
`/trade` は [B-050-TRADE.md](B-050-TRADE.md) CLOSED（検証のみ・本番未載せ）

| | パス |
|--|------|
| 検証 | `C:\Users\12100f\Desktop\26.2` |
| 本番 | `C:\Users\12100f\Desktop\26.2 - コピー`（**このバッチでは触らない**） |
| リポジトリ | `C:\Users\12100f\Desktop\じさく` |

残件 B の I-050 残り。**製品適合の実機判定だけ。** 自作 AH 本体・チャット入札本実装・本番載せはやらない。

## ゴール

1. 検証 Paper 26.2-87 で **AuctionHousePlugin 1.5.1** を載せて gate を測る。
2. 決済前に止められるか、listing ID が restart 後も安定か、Fugu 残高を製品が直接動かさないかを記録する。
3. チャット入札（2分告知＋参加ボタン＋数値）を製品の上に被せられるかを見る。不可なら Adopt しない。
4. G1 で落ちたら **Lost-Auction 1.2.2** を同じ gate で一度だけ試す。
5. 結果を **Adopt** または **Fallback（次バッチで自作 `fugu-auction`）** と書いて閉じる。証拠 JSON を残す。

## 非ゴール

- 自作オークション GUI / チャット入札の本実装
- Core への AH Bridge 本実装
- `/trade` の本番載せ
- Jobs 税、Soundboard、株、ポーション
- 本番 `26.2 - コピー` への製品 jar
- `artifacts.lock.json` へ UNVERIFIED のまま本番 BOM 追加
- HUNT-SKILL-REBUILD の検証スモーク（別件。コードは実装中のまま）
- プレイヤー DB

## ロックした判断

| 項目 | 判断 |
|------|------|
| 第一試験 | AuctionHousePlugin **1.5.1**（Hangar / 26.2 明記 / GPL 表記） |
| 比較 | G1 FAIL のときだけ Lost-Auction **1.2.2**（MIT） |
| チャット入札 | **Fugu 必須**（D-040）。製品 GUI BIN だけでは Adopt しない |
| 経済 | 製品の Vault 同期 write は不可。hook で止められないなら Fallback |
| 内容入り bag | 出品させない（D-036）。spike で「置けるか」だけ見る |
| 税 | まだ実装しない。メモだけ |
| 配備 | **検証のみ。** 終わったら製品 jar を検証から外すか、stage で残らないようにする |
| JDK | `C:\fugu-work\tools\jdk-25` |

## Gate

QuickShop と同じ読み方。G1–G5 全部 PASS **かつ** G7 PASS → **Adopt**（次バッチで Bridge）。どれか FAIL → **Fallback**。

| # | 条件 | 見るもの |
|---|------|----------|
| G1 | Paper 26.2 で enable | 起動ログ。依存欠けで落ちない |
| G2 | 決済前に cancel できる | 公開 event / API。無ければ FAIL |
| G3 | restart 後 listing ID が同じ | 出品 → stop → start |
| G4 | item / 数量 / 価格が取れる | ログまたは小さな観測 plugin |
| G5 | cancel 後 Fugu 残高不変 | `/fugu balance` |
| G6 | 保存場所が分かる | `plugins/<製品>/` を記録（backup 分類用） |
| G7 | チャット入札を Fugu 側に置換できる見込み | 製品チャット入札を止められる / 無視できる。GUI だけの bid は FAIL |

## 手順

1. 検証 Paper を止める。製品 jar は `distribution/artifacts/` に置き、SHA-256 を証拠へ書く。lock の production BOM にはまだ載せない。
2. 検証 `plugins\` へコピー。VaultUnlocked / FuguCore は既にある前提。製品が別 Economy を要求したら **載せず FAIL**（Fugu 以外の provider を足さない）。
3. 起動。G1。落ちたら Lost-Auction を同じ手順で一度。
4. 出品 1 件。G2–G5。hook が無ければ観測 plugin を `fugu-spike-auction` 程度で最小に足してよい（本 Bridge は禁止）。
5. `/stop` → 起動。G3。
6. チャットに数字を打って製品が入札してしまうかを見る。G7。
7. `distribution/spikes/evidence/` に JSON（製品名・version・SHA・G1–G7・Adopt/Fallback）。`docs/ops/S-AUCTION-SPIKE.md` に手順を残す。
8. 検証から製品 jar を外す（次の通常 stage で消えるならそれでよい）。

## 完了条件

- [x] G1–G7 が PASS / FAIL で埋まっている
- [x] Adopt か Fallback が一文で書いてある
- [x] 本番 plugins に AH 製品が無い
- [x] プレイヤー DB 未コピー
- [x] この計画書 CLOSED、STATUS / ROUTE-VS-NOW 更新

## 判定（2026-09-07）

**Fallback（次バッチで自作 `fugu-auction`）。** AuctionHousePlugin 1.5.1 は G1/G3/G4/G6 PASS、G2/G5/G7 FAIL。G1 PASS のため Lost-Auction は未試験。証拠: `distribution/spikes/evidence/s-auction/s-auction-spike-2026-09-07.json`。手順: [ops/S-AUCTION-SPIKE.md](../ops/S-AUCTION-SPIKE.md)。

## 実装チャットへの依頼文

```text
docs/batches/B-055-AUCTION-SPIKE.md に従って I-050 オークションの製品 spike をやって。
自作 AH・チャット入札本実装・本番載せはやらない。G1–G7 を測って Adopt か Fallback だけ決める。
Fugu 以外の Economy provider を足さない。プレイヤー DB は触らない。本番 26.2 - コピー は触らない。
終わったら証拠 JSON と ops/S-AUCTION-SPIKE.md を残し、計画書を CLOSED、STATUS と ROUTE-VS-NOW を更新して。
```
