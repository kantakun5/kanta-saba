# B — 物価かご（5品の今の値段と合計）（I-042）

状態: **CLOSED**（2026-10-12。検証ライブ 2 回 PASS。本番未配備）  
設計: [plans/05-ECONOMY-GOVERNOR.md](../../plans/05-ECONOMY-GOVERNOR.md) §7 公開指標（D-038 / D-050）。5品は [plans/INBOX.md](../../plans/INBOX.md) I-042 と [plans/10-OPEN-QUESTIONS.md](../../plans/10-OPEN-QUESTIONS.md) D-050 で決定済み。  
文言: [docs/design/PRICE-BASKET-COPY.md](../design/PRICE-BASKET-COPY.md)

このチャットの範囲は表示だけ。時給目安は数字が決まるまで出さない。`docs/STATUS.md` は触らない。

## ゴール

1. プレイヤーが **パン、オーク原木、鉄インゴット、石炭、エンドパール** の今の値段と、1個ずつの合計をチャットで見られる（`/bukka`、別名 `/prices`）
2. 同じ入口が `/menu` にある（`HubCatalog` の 1 行）
3. 昨日と 7 日前の記録があれば、品ごとと合計に差分を出す。記録が無ければ差分は出さず、その旨を 1 行書く
4. 値段の正本は Core の Price Oracle（`PriceOracleService`、`/fuguai prices` と同じ 1 個あたり）。ショップの購入 120% は掛けない

## 非ゴール

- 時給目安、職業の時給帯、Gini、分位（数字はユーザー待ち）
- 100 を基準にした指数、取引量での重み、ショップの買値・売値
- `fugu-core-*` や `fugu-server-shop` への履歴テーブル追加、他モジュールの編集
- Oracle の apply ログを物価の履歴として読む（公開 API に履歴が無い）
- 本番配備、ステージ、ライブ実行、コミット

## ロックした判断

| 項目 | 判断 |
|------|------|
| 5品 | `minecraft:bread` パン、`minecraft:oak_log` オーク原木、`minecraft:iron_ingot` 鉄インゴット、`minecraft:coal` 石炭、`minecraft:ender_pearl` エンドパール。個数は各 1。表示順はこの順 |
| 値段 | `Bukkit.getServicesManager().load(PriceOracleService.class).getQuote(id)` の `price`（major）。minor は scale 2 で HALF_UP（`BigDecimal.valueOf(double)`）。0 以下・非数は欠測 |
| 初期値 | Oracle が無い、またはその品が無いときだけ。Core の seed と同じ major: パン 3、原木 4、鉄 10、石炭 2、パール 50。合計 69。行に「初期値」と付ける。初期値は履歴に書かない |
| 合計 | 表示している 5 行の和（既定 69）。指数にはしない |
| 差分 | 東京の暦日（`Asia/Tokyo` の 0:00。Jobs の 02:00 ではない）。昨日 = 当日−1、先週 = 当日−7 のその日の最後の記録。その日がファイルに無ければ、その比較だけ省く。合計の差分は、5品すべてが Oracle で、かつその日の記録が 5品そろっているときだけ。今日が初期値の品は差分を出さない。比較できる行が 1 つも無いのに、昨日か先週の記録自体はあるときは「記録が溜まって」とは書かない |
| 履歴 | `plugins/FuguCommandHub/bukka-daily.txt`（`# fugu-bukka 1` と `# scale 2`、1 日 1 行、品は 1 個あたりの minor）。コマンドを見たときと、起動 20 秒後から 20 分ごとに今日の行を上書き。21 日より古い行は捨てる。読めない、版が 1 より新しい、scale が config と違うファイルは上書きしない |
| コマンド | `/bukka`。別名 `/prices`。権限 `fugu.bukka.use`（default true）。コンソールも可（ライブの RCON 用）。リポジトリ内の `plugin.yml` に `bukka` / `prices` は無い。`/fuguai prices` と `/fuguvillager prices` はサブコマンドのまま |
| `/menu` | slot 33、素材 `BREAD`、名前 `物価`、説明 `5品の今の値段`、コマンド `bukka`、権限 `fugu.bukka.use`。プラグイン欄は空（このプラグイン自身のコマンド） |
| config | `fugu-command-hub/src/main/resources/config.yml`。scale 2、時間帯 `Asia/Tokyo`、履歴 21 日、スナップショット 20 分、上の 5 品と初期値。壊れた行は飛ばし、品が 0 件なら上の既定に戻す。個数は 1〜64、品は最大 8 |
| 文言 | プレイヤー向けは短く、`PriceBasketTexts` に集約。見出しに「ふぐコイン」。各行の数字は単位なし。時給とは書かない |
| 触る場所 | `fugu-command-hub`、この計画書、`docs/design/PRICE-BASKET-COPY.md`、`distribution/live-test/scenarios/price-basket.mjs`（書くだけ。実行しない） |

## 並列の分担

| レーン | モジュール | 担当 |
|--------|------------|------|
| B | `fugu-command-hub` のみ（計画書・文言・ライブシナリオは上の 3 ファイル） | このチャット |

他チャットが `fugu-rpg`、`fugu-media-bridge`、`fugu-companion-fabric`、`fugu-core-*`、`fugu-player-ux`、`fugu-discord-hub`、ミニオン新規を触る。ここからは読まない書き込みをしない。Oracle は既存の `PriceOracleService` だけ使う。

## 手順

1. この計画書を書いてから、`fugu-command-hub` に表示・履歴・`/menu` の 1 行を足す
2. 単体テストだけ: `:fugu-command-hub:test :fugu-command-hub:jar`（他モジュールのテストは回さない）
3. ライブシナリオ `price-basket.mjs` を置く。親が後で検証サーバーで回す。このチャットでは Paper を起動しない
4. 計画書は実装中のまま。CLOSED、STATUS、ROUTE-VS-NOW は親がライブのあと

## 完了条件

- [ ] `/bukka` が 5 品の Oracle 値段と合計を出す。欠測は初期値と分かる
- [ ] 昨日・7 日前のファイルがあれば差分、無ければ 1 行で「まだ」と出る
- [ ] `/menu` の slot 33 から同じコマンドが開く
- [ ] 時給目安は出ていない
- [ ] 他モジュールは未変更。本番未配備

## 実装チャットへの依頼文

B-073。物価かごは 5 品（パン、オーク原木、鉄、石炭、エンドパール）の Oracle 1 個あたりと合計だけ。時給は出さない。履歴は command-hub の `bukka-daily.txt`。`/bukka`（別名 `/prices`）と `/menu` slot 33。`fugu-command-hub` 以外のモジュールは編集しない。単体テストまで。ライブは書かない実行。STATUS は触らない。

## 結果

証拠: `20261012-021003-price-basket.json`、`20261012-021044-price-basket.json`（どちらも 4/4）。スクショ `01-物価かご.png`。

手順: Oracle の 5 品、履歴が無いとき、昨日と先週、プレイヤーの `/bukka`。

数字: パン 3、オーク原木 4、鉄 10.2、石炭 2、エンドパール 50、合計 69.2。昨日 +0.5、先週 +1（品ごと昨日 +0.1、先週 +0.2）。

飛ばしたこと: fugubot2 と fugubot3 は未参加。`/menu` の slot 33 は HubCatalogTest 側。このシナリオは `/bukka` だけ。

残: 時給目安は数字が決まるまで出さない。本番未配備。
