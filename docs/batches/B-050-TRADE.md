# B — 直接取引 `/trade`（I-050）

状態: **CLOSED**（2026-08-22）  
実装はこの計画書のゴール・非ゴール・ロックした判断だけ。  
進捗正本: [STATUS.md](../STATUS.md)  
設計: [plans/06-MARKET-CASINO.md](../../plans/06-MARKET-CASINO.md) §3 / D-040 / D-050  
既存 primitive: [ops/S6-0-TRADE-PROBE.md](../ops/S6-0-TRADE-PROBE.md)（hold/capture/transfer のみ。GUI 取引ではない）

| | パス |
|--|------|
| 検証 | `C:\Users\12100f\Desktop\26.2` |
| 本番 | `C:\Users\12100f\Desktop\26.2 - コピー`（このバッチの本番載せは検証 PASS 後） |
| リポジトリ | `C:\Users\12100f\Desktop\じさく` |

残件 B を全部やらない。**I-050 の直接取引だけ。** AH・Jobs 税・Soundboard は次々回。

## ゴール

1. `/trade <player>` で相手指定の直接取引 GUI。距離制限なし。combat 中も可。
2. item とふぐコインを混在できる。双方 confirm → **3 秒**の最終確認 → 双方 final で settle。
3. 通貨の移動は Core（hold/capture または transfer）。Vault 同期 write 禁止。
4. 取引税 **2% FLOOR**（通貨レグのみ）。検証で黄金経路が通る。
5. `/menu` に入口。スモーク手順を `docs/ops/TRADE-SMOKE.md` に書く。

## 非ゴール

- オークション（I-050 の AH 半。D-055 製品試験は別バッチ）
- Jobs 所得税・basket（I-042）。看板店 `/shop` への取引税もこのバッチでは付けない
- D-038 税収 50/50 treasury（Core に treasury 口座がまだ無い）。**このバッチは 2% 全額 `system:sink`（burn）**
- 内容入り bag の譲渡、AH、ペット装備
- D-022、escrow 強制解放の dual approval
- `/trade mailbox` 専用実装（失敗時は既存 `/fugu claim` / Core mailbox でよい）

## ロックした判断

| 項目 | 判断 |
|------|------|
| モジュール | 新規 **`fugu-trade`** / `FuguTrade.jar`。Core に GUI を足さない。Bridge → `fugu-core-api` のみ。SQLite 禁止 |
| 開始 | `/trade <player>`。自分自身・オフラインは拒否 |
| 距離 / combat | 制限なし / 可（D-040 / D-050） |
| confirm | 内容変更で双方の confirm 解除。1 回目 confirm のあと **3 秒**待ってから final 可 |
| item | 提示した時点で **実インベントリから escrow**（コピー表示だけにしない）。final 直前に item hash 再検証 |
| 禁止 | 内容入り FuguBags、中身ありシュルカー/バンドル、相手の袋を開ける操作。空 bag は可 |
| 税 | 各プレイヤーが **出したコインの 2% FLOOR** を `postSinkCharge`。アイテムのみ取引は税 0（Oracle 課税はしない） |
| 失敗 | コインは hold release。item はインベントリへ戻す。満杯は Core mailbox / `/fugu claim` |
| logout | session を破棄せず、相手にキャンセル可。restart 後は yaml に残した未 settle をキャンセルして返却（自動 settle しない） |
| 本番 | 検証 PASS まで `26.2 - コピー` に載せない。載せるなら jar 手動コピー。フル stage するなら `-Target` + `-StageNext` |
| JDK | `C:\fugu-work\tools\jdk-25` |

## 既存で使うもの

- `CurrencyService.holdFundsAsync` / `captureHoldAsync` / `releaseHoldAsync` / `transferAsync` / `postSinkChargeAsync`
- 参考実装: `fugu-gacha` の coinflip（dual hold）、`fugu-sign-shop` の capture 失敗時の扱い、`fugu-player-ux` の deathkeep escrow
- CommandHub: `HubCatalog` にボタン追加（plugin=`FuguTrade`）
- stage: `stage-prod-26.2.ps1` の `-StageNext` リストへ `FuguTrade.jar` を足す（付け忘れると次の stage で消える対象にも入れる）

S6-0 の `/fugu hold|capture|transfer` は管理/probe のまま残す。プレイヤー入口にはしない。

## 手順

### 0. 契約の確認

`plans/06-MARKET-CASINO.md` §3 と D-040 を読む。Core の hold が「買い手→売り手」1 方向前提なら、**双方がコインを出す**ケースは hold 2 本 or settle 時 transfer + sink。テストで双方コイン・片方だけ・アイテムのみの 3 パターンを必須にする。

### 1. モジュール骨格

`settings.gradle.kts` に `fugu-trade`。`fugu-sign-shop` と同じ compileOnly（contracts + core-api + paper）。`plugin.yml`: depend `FuguCore`、softdepend `FuguBags`。コマンド `trade`、permission `fugu.trade.use` default true。

### 2. GUI + session

チェスト GUI。自分枠 / 相手枠（相手のは閲覧）。コイン額はボタンまたはサイン入力（既存 shop の金額 UX に合わせる）。連打・二重 session 拒否。

unit: confirm 解除、3 秒 window、禁止 item、空 bag 可。

### 3. settle

1. 双方 item hash 一致
2. 双方コインを hold（0 なら skip）
3. 税 2% FLOOR を sink（0 なら skip）
4. ネットを相手へ capture/transfer
5. item を相手インベントリへ。失敗分は mailbox
6. 途中失敗は hold release + item 返却。**capture 後に item 付与失敗を課金成功のまま放置しない**（sign-shop 側の順序を真似る: 付与できる見込みを先に、または mailbox を正とする）

idempotency key は `trade-{sessionId}-{step}`。`currentTimeMillis` を毎回変えない。

### 4. 配線

`HubCatalog`、`stage-prod-26.2.ps1` の StageNext 追加と「StageNext なしで削除する jar 一覧」。`docs/ops/TRADE-SMOKE.md`。

### 5. 検証

検証サーバーへ `-StageNext`。二人（または alt）でスモーク。本番は検証 PASS 後。

## 完了条件

- [x] `/trade <player>` で GUI が開く。内容変更で confirm が落ちる。3 秒 final がある（実装。検証 boot PASS。二人操作は TRADE-SMOKE）
- [x] アイテムのみ / コインのみ / 混在が Core operation 付きで通る（hold/sink/capture 経路。LIVE は TRADE-SMOKE）
- [x] 2% 税がコイン出しに付き、アイテムのみは税 0（unit PASS）
- [x] 内容入り bag を置けない。logout で消金・消 item しない
- [x] `FuguTrade` が SQLite を import しない（unit + harness archunit）
- [x] TRADE-SMOKE があり、STATUS / ROUTE-VS-NOW / この計画書が CLOSED で一致
- [x] プレイヤー DB をコピーしていない

## 結果（2026-08-22）

検証 `Desktop\26.2` へ `-StageNext`。boot `FuguTrade enabled tax=2% FLOOR windowMs=3000`。本番 `26.2 - コピー` には未載せ。黄金経路の二人操作は [TRADE-SMOKE](../ops/TRADE-SMOKE.md)。

## 実装チャットへの依頼文

```text
docs/batches/B-050-TRADE.md に従って I-050 直接取引 /trade を実装して。
AH・Jobs税・treasury 50/50 はやらない。計画のゴール・非ゴール・ロックした判断を守る。
新規モジュール fugu-trade。Core API のみ。プレイヤー DB は触らない。
検証 Desktop\26.2 で PASS するまで本番 26.2 - コピー に載せない。
終わったら計画書を CLOSED にし、STATUS と ROUTE-VS-NOW と TRADE-SMOKE を更新して。
```
