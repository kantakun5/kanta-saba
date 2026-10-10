# B — 自作オークション（I-050 / D-040 / D-055）

状態: **CLOSED**（2026-10-10。検証ライブ 2 連続 PASS。本番未載せ）  
実装は **このファイルを渡した別チャット** で行う。  
進捗正本: [STATUS.md](../STATUS.md)  
設計: [plans/06-MARKET-CASINO.md](../../plans/06-MARKET-CASINO.md) §5 / D-040 / D-055  
製品判定: [B-055-AUCTION-SPIKE.md](B-055-AUCTION-SPIKE.md) **CLOSED Fallback**  
手本: [B-050-TRADE.md](B-050-TRADE.md)（Core hold / 2% sink / 内容入り bag 拒否）

| | パス |
|--|------|
| 検証 | `C:\Users\12100f\Desktop\26.2` |
| 本番 | `C:\Users\12100f\Desktop\26.2 - コピー`（**このバッチでは触らない**） |
| リポジトリ | `C:\Users\12100f\Desktop\じさく` |

B-055 の Fallback。**チャット入札の timed auction 1 本だけ。** BIN GUI・製品 Bridge・Jobs 税はやらない。

## ゴール

1. 新規 `fugu-auction` / `FuguAuction.jar`。手持ち 1 スタックを `/auction sell <最低額>` で出品。即 escrow。
2. 全体チャットで **2 分後に開始**（参加ボタン）。押した人だけが入札資格。告知中に切断しても資格は残る。
3. 開始後、参加者の **正の整数だけ**のチャット行を入札に消費する。非参加者の数字は普通のチャット。
4. 入札額は Core **hold**。出し抜かれたら idempotent に release。終了時は winner capture + 税 2% FLOOR `postSinkCharge` → `system:sink` + item を winner へ（満杯は mailbox / `/fugu claim`）。入札なしは item を出品者へ戻す。
5. 終了 **10 秒以内**の有効入札で **+15 秒**（連続可・上限なし）。同一 player **0.5 秒**以内の再入札は無視。
6. `/menu` に入口。スモークは `docs/ops/AUCTION-SMOKE.md`。検証 PASS まで本番に載せない。

## 非ゴール

- BIN / 出品一覧 GUI / `/ah`（製品コマンドを取らない）
- 同時開催・待ち行列
- AuctionHousePlugin / Lost-Auction / `fugu-spike-auction` の本採用（spike モジュールは残してよい。検証 `plugins\` には置かない）
- `/trade` の本番載せ
- Jobs 税、看板店税、treasury 50/50
- Soundboard、株、ポーション、affix、作業台、ペット GUI
- wash trade / alt 検知
- D-022、プレイヤー DB
- knt5 / MAP §4.6（別線）

## ロックした判断

| 項目 | 判断 |
|------|------|
| モジュール | 新規 **`fugu-auction`**。Core に GUI/SQLite を足さない。`fugu-core-api` + contracts + paper。softdepend `FuguBags` |
| 同時 | **進行中は 1 件。** 次の `sell` は拒否 |
| 出品 | メインハンド 1 スタック。`/auction sell <正の整数コイン>`。最低額以上の整数だけ入札可。自分は参加も入札も不可 |
| 禁止 item | 内容入り FuguBags、中身ありシュルカー/バンドル。空 bag は可（`fugu-trade` の `BagSoftDep` を真似る） |
| 告知 / 入札窓 | 既定 **120s / 120s**。`config.yml` で短縮可（検証スモーク用）。D-040 の 2 分告知は既定値 |
| 参加 | 告知チャットのクリック → `/auction join`。コマンドでも可。開始後の新規 join は不可 |
| 数値 | 正の整数ふぐコインのみ（scale=2 の major）。小数・カンマ・記号・Unicode 数字は拒否。入札行は通常チャットへ出さない |
| 税 | 落札額の **2% FLOOR** を winner から sink。出品者へはネット。入札なしは税 0。treasury にしない |
| 延長 | 残り 10s 以内の有効入札で +15s。上限なし |
| 切断 | 告知中 logout: ボタン押済なら資格維持。開始後 logout: hold 維持。戻って続き可 |
| キャンセル | 出品者は **告知中だけ** `/auction cancel`。入札開始後は cancel しない |
| restart | 期限が過ぎて最高入札 hold がある → **1 回だけ settle**。それ以外（告知中・入札中・入札なし）は cancel、hold release、item 返却。自動で別 epoch の曖昧 settle はしない |
| 経済 | Vault 同期 write 禁止。reason は `auction` |
| 本番 | 検証 PASS まで `26.2 - コピー` に載せない |
| JDK | `C:\fugu-work\tools\jdk-25` |

## 既存で使うもの

- `CurrencyService.holdFundsAsync` / `captureHoldAsync` / `releaseHoldAsync` / `postSinkChargeAsync`（`fugu-trade` と同じ）
- 禁止 item: `fugu-trade` の `TradeItemRules` / `BagSoftDep`
- mailbox: 既存 `/fugu claim`
- CommandHub: `HubCatalog` にボタン（plugin=`FuguAuction`）
- stage: `-StageNext` に `FuguAuction.jar`。**付け忘れると次の stage で消える対象にも入れる**

`fugu-spike-auction` は観測用のまま。本プラグインにしない。

## 手順

### 0. 契約

`plans/06-MARKET-CASINO.md` §5、D-040、D-055、B-055 の Fallback 理由を読む。G2/G5/G7 が FAIL なので製品 Event に乗らない。

### 1. モジュール

`settings.gradle.kts` に `fugu-auction`。`fugu-trade` と同じ compileOnly。`plugin.yml`: depend `FuguCore`、softdepend `FuguBags`。コマンド `auction`、permission `fugu.auction.use` default true。

### 2. FSM

`ANNOUNCE` → `BIDDING` → `SETTLED` | `CANCELLED`。yaml に未完了を残す（SQLite 禁止）。

unit: 整数パース、0.5s debounce、+15s 延長、2% FLOOR、禁止 item、seller 入札拒否、restart 分岐（期限切れ+hold → settle / それ以外 → cancel）。

### 3. チャット

Adventure の参加ボタン。`AsyncChatEvent`（または現行 Paper 相当）で参加者の整数行だけ cancel。連打は無視。出し抜き時は前 hold を release してから新 hold。hold 失敗ならその入札は無効（チャットにも出さない）。

### 4. settle

1. 最高入札なし → item を出品者へ（満杯は mailbox）
2. あり → 税 sink → winner hold を出品者へ capture → 他 hold を release → item を winner へ（失敗分 mailbox）
3. 途中失敗で「課金だけ残る」を置かない。idempotency key は `auction-{lotId}-{step}`。`currentTimeMillis` を key に入れない

### 5. 配線

`HubCatalog`、`stage-prod-26.2.ps1` の StageNext と「StageNext なしで削除する jar」。`docs/ops/AUCTION-SMOKE.md`（検証では announce/bid を数十秒に短縮してよい）。

### 6. 検証（ライブテスト。人は入らない）

[ops/LIVE-TEST.md](../ops/LIVE-TEST.md) の基盤で `scenarios/auction.mjs` を書き、`live-test.ps1 -Scenario auction -Stage` で回す（2026-10-10 追記）。

- ボット 3 体: 出品者 `fugubot1`、入札者 `fugubot2`、非参加者 `fugubot3`
- コインは一時 op の `/fugu reward`（Core 既存の管理コマンド。使い方はコードで確認）で配る。op は finally で外す
- 告知 / 入札窓は overlay で `plugins/FuguAuction/config.yml` を数十秒に短縮（実行中だけ。バイト一致で戻す）
- 見る: 告知 → join（クリックの代わりに `/auction join`）→ 参加者の整数チャットだけ入札、非参加者の数字は通常チャット → 0.5s 連打無視 → 残り 10s 以内の入札で +15s → 出し抜きで旧 hold が戻る（`/fugu balance` の差分）→ 落札で 2% sink と item 移動 → 入札なしで出品者へ返却 → 告知中 cancel → 内容入り bag 拒否 → 告知中に切断した参加者の資格維持
- restart 分岐は単体テストで見る（ライブでは任意）
- 2 回連続 PASS。製品 AH jar が検証 `plugins\` に残っていたら外す。本番は載せない

## 完了条件

- [x] `/auction sell <額>` で告知が流れ、参加ボタンまたは `/auction join` で資格が付く
- [x] 参加者の整数チャットだけが入札。非参加者の数字は通常チャット。0.5s 連打無視（unit。ライブは chat spam 10s のため未送）。+15s 延長（extendWait 23s）
- [x] 出し抜きで旧 hold が戻り、落札で 2% sink + item 移動が Core operation 付きで残る
- [x] 入札なし・告知中 cancel・内容入り bag 拒否が動く
- [x] 告知中切断でも参加資格が残る（unit およびライブで quit → 再参加 → 入札成立）
- [x] `FuguAuction` が SQLite を import しない（BridgeNoSqliteImportTest）
- [x] `live-test.ps1 -Scenario auction` が 2 回連続 PASS。実行後 `server.properties` / `ops.json` / FuguAuction config がバイト一致
- [x] `:fugu-auction:test` が通る
- [x] AUCTION-SMOKE があり、計画書 CLOSED、STATUS / ROUTE-VS-NOW が一致
- [x] 本番未載せ。プレイヤー DB 未コピー

## 結果（2026-10-10）

検証 `Desktop\26.2` で `live-test.ps1 -Scenario auction -Stage` が 2 連続 PASS。

- `distribution/spikes/evidence/live-test/20261010-172252-auction.json`
- `distribution/spikes/evidence/live-test/20261010-172942-auction.json`

落札は `fugubot2 が 5 税 0.1 出品者へ 4.9`、ログ `taxMinor=10 netMinor=490`、capture と sink の operation あり。残高は入札 2 のあと -2、4 のあと -4（-6 ではない）。延長後の落札まで 23s。`propertiesByteMatch` / `opsJsonMatch` / `configByteMatch` はどちらも true。本番 `26.2 - コピー` は未変更。製品 AH jar は検証 plugins に無い。

税は capture が全額移動で sink が escrow から引けないため、ネット hold と税 hold に分ける。同一プレイヤーの上げは先に release、他人の出し抜きは先に新 hold。満杯アイテムは `/fugu claim` ではなく `pending-items.yml`（エンチャを落とさない）。チャットは Jobs / DiscordSRV が legacy `AsyncPlayerChatEvent` を使うため、そちらのイベントでも入札を取る。

## 追記（B-057・2026-10-10）

表示の手直し [B-057-AUCTION-COPY.md](B-057-AUCTION-COPY.md) で、次を仕様として追認した。経済（hold / capture / sink / 税 / 延長 / 決済順）は変えていない。

- 入りきらないアイテムは `/fugu claim` ではなく `plugins/FuguAuction/pending-items.yml`。次回ログインで渡す（エンチャントを落とさない。FuguTrade と同じ）。上の結果と同じ。
- 0.5 秒以内の再入札は無視し、本人に「連打は無視しました」を返す。
- 5 コイン落札の表示は `税 0.10（2%）` と出品者へ `4.90コイン`。内部は従来どおり `taxMinor=10` / `netMinor=490`。

## 実装チャットへの依頼文

```text
docs/batches/B-056-AUCTION.md に従って I-050 自作オークションを実装して。
BIN GUI・製品 Bridge・Jobs税・treasury・本番載せはやらない。計画のゴール・非ゴール・ロックした判断を守る。
新規モジュール fugu-auction。Core API のみ。プレイヤー DB は触らない。
検証 Desktop\26.2 で PASS するまで本番 26.2 - コピー に載せない。テストは人に頼まず live-test.ps1 の auction シナリオで回す。
終わったら計画書を CLOSED にし、STATUS と ROUTE-VS-NOW と AUCTION-SMOKE を更新して。
```
