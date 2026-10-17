# B — 所持金トップ 10（I-022 / D-044）

状態: **CLOSED**（2026-10-12。検証ライブ 2 回 PASS。本番未配備）  
設計: [plans/03-PLAYER-UX.md](../../plans/03-PLAYER-UX.md) §7、D-044（cash top 10）  
親のロック（2026-10-12）: `balance_projections` の `fugu_coin`。`system:*` と国庫 `00000000-0000-0000-0000-000000000001` と config の隠し UUID を外す。上位 10 人と、圏外なら自分の順位。表示は scale 2。結果は N 秒キャッシュ（既定 60）。読み取り専用で、サーバースレッドを止めない。

## ゴール

1. ふぐコインの所持が多い順に **10 人**を、名前と金額で出す
2. 見た人が 10 人より下なら、**自分の順位と金額**を足す
3. 入口は `fugu-player-ux` の `/baltop`（別名 `/okanemochi`）。既存の「ふぐコイン」画面（`/fugu` の残高メニュー）にボタンを 1 つ足す
4. Core は読み取り専用の API。表の追加・マイグレーションはしない

## 非ゴール

- 流動資産・総資産（liquid / net worth）
- プレイヤー自身が切り替える opt-out コマンド（隠し UUID は config だけ）
- 隠した人を匿名経済集計（`AnonymousAggregateService`）からも外すこと
- スタッフだけ隠した人が見える別画面
- Companion サイドバーへの順位表示（`fugu-companion-fabric` は触らない。サイドバーは所持金 1 行のまま）
- `/menu` のカタログ編集（`fugu-command-hub` は触らない。親が後で 1 行足す）
- 本番配備、ライブ実行、コミット

## ロックした判断

| 項目 | 判断 |
|------|------|
| 正本 | `balance_projections.balance_minor`。通貨は `fugu_coin`。口座は `player:<player_id>:fugu_coin` だが、検索は `accounts.account_kind = 'PLAYER'` かつ `account_id NOT LIKE 'system:%'` |
| 除外 | 上の system 条件に加え、呼び出し元が渡す ID。player-ux は **常に** 国庫 `00000000-0000-0000-0000-000000000001` と config `treasury-player-uuid`（同じなら 1 つ）と `money-top-hidden-players` を渡す。UUID は小文字の `UUID.toString()` で完全一致 |
| 順位 | 多い順。同額は `player_id` の昇順で **別順位**（1 位と 2 位。同順位にはしない）。0 と負も対象。行が無い人は順位なし |
| エスクロー | 投影に戻さない。ホールドで既に減っている残高がそのまま出る |
| 件数の上限 | 対象が 10_000 人を超えたら順位を切らず、読み取りを失敗させる |
| キャッシュ | Core は毎回読む。player-ux が結果のリストをメモリに持つ。既定 60 秒、config `money-top-cache-seconds` は 1〜3600 に丸める。残高が変わっても期限まで古いまま |
| スレッド | `CashTopService.list` は `CompletableFuture` をすぐ返し、SQLite の writer スレッドで読む（`submit`。`submitAndJoin` は使わない）。コマンドはメインスレッドで `get` しない。名前解決（`OfflinePlayer`）は結果をメインへ戻してから |
| コマンド | **`/baltop`**。別名 **`/okanemochi`**。権限 `fugu.baltop.use`（既定 true）。このリポジトリの plugin.yml に同名は無い。`/wealth` は liquid / net worth 用に残っているので使わない。`/baltop` は短い英語の入口、`/okanemochi` は身内向けの別名 |
| コンソール | 上位 10 だけ出す（自分の順位行は無い）。ライブはボットが `/baltop` を打つ |
| 金額 | scale 2 の固定小数（`MoneyFormatter`）に、所持金サイドバーと同じ 3 桁区切り。単位は `ふぐコイン`。例: `1,234.50 ふぐコイン` |
| 名前 | オンラインでなくても `Bukkit.getOfflinePlayer(UUID).getName()`。名前が無ければ player id をそのまま出す |
| 画面 | `EconomyMenuGui`（`/fugu` で開く「ふぐコイン」）の残高の隣（枠 11）に「所持金トップ」。押すとインベントリを閉じて `baltop` を実行する。HUD の切替画面には置かない |
| マイグレーション | なし |

### API（この形で固定）

`dev.fugu.api.economy.CashTopService`（`fugu-core-api`）

- 定数 `TOP_LIMIT = 10`、`MAX_POPULATION = 10_000`
- `record Row(String playerId, long balanceMinor)`
- `CompletableFuture<List<Row>> list(String currencyId, Set<String> excludePlayerIds)`
- 返り値は対象者の全員（上位 10 ではない）。並びが順位。0 番が 1 位
- `currencyId` が空、または `[A-Za-z0-9_]{1,64}` でないときは `IllegalArgumentException` で失敗
- 対象が `MAX_POPULATION` を超えたときは `IllegalStateException` で失敗（途中で切らない）
- `excludePlayerIds` は呼び出し直後にコピーする（後から集合を変えても読んでいるクエリは変わらない）
- 同じ `player_id` の行が複数あるときは、大きい残高を 1 行にする
- 実装は `dev.fugu.core.economy.CashTopCore`。`FuguCore.cashTop()`。Paper では `CashTopServiceRegistrar` が `ServicesManager` へ登録する
- 見た人の順位・文言・キャッシュは Core に置かない（player-ux）

## 並列の分担

| レーン | モジュール | 担当 |
|--------|------------|------|
| M1 | `fugu-core-api`、`fugu-core-paper`、`fugu-core-plugin`、`fugu-player-ux`、この計画書、`docs/design/MONEY-TOP-COPY.md`、`distribution/live-test/scenarios/money-top.mjs` | このチャット |

触らない: `fugu-rpg`、`fugu-command-hub`、`fugu-media-bridge`、`fugu-companion-fabric`、`fugu-discord-hub`、ミニオン、`docs/STATUS.md`。

## 手順

1. この計画書を書いてから実装する
2. Core の読み取りと player-ux の表示。単体テストは順位・除外・同額・0 と負・キャッシュ期限・文言
3. 指定の Gradle（api / paper / plugin / player-ux の test と、player-ux と core-plugin の jar）。既知の plugin 失敗 2 件以外は落とさない
4. ライブシナリオは書くだけ。起動しない
5. 親: ステージ、ライブ（`money-top`）、コミット、STATUS / ROUTE-VS-NOW、`/menu` の 1 行

## 完了条件

- [x] 上位 10 と、圏外の自分の順位が出る。system・国庫・隠し UUID は出ない（単体テスト。ライブは親）
- [x] サーバースレッドで SQLite を待たない（`list` は future を返し、writer が動くまで未完了）
- [x] `/baltop` と `/okanemochi`、ふぐコイン画面のボタン
- [x] 単体テストが既知の 2 件以外成功（`fugu-core-plugin` の `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent` と `PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`）
- [x] ライブシナリオ `money-top.mjs` がある（このチャットでは実行しない）
- [x] 本番未変更。STATUS はこのチャットでは更新しない
- [ ] 親: ステージ、ライブ、コミット、`/menu` の 1 行、STATUS / ROUTE-VS-NOW

## 実装メモ（2026-10-12）

Core の `CashTopService.list` は対象者全員を多い順で返す。player-ux が 60 秒キャッシュし、上位 10 と圏外の自分の行を出す。文言は [MONEY-TOP-COPY.md](../design/MONEY-TOP-COPY.md)。ライブは未実行。

## 実装チャットへの依頼文

B-075 のゴール・非ゴール・上の API だけを実装する。`docs/STATUS.md` は触らない。`/menu` は足さない。ライブは書いても実行しない。コミットしない。

親が後で `HubCatalog` に足す 1 行（スロット 5 は空いている。テストの件数 34 は 35 になる）:

```java
new Entry(5, "GOLD_INGOT", "所持金トップ", "/baltop", "baltop", "FuguPlayerUx", "fugu.baltop.use"),
```

## 結果

証拠: `20261012-021122-money-top.json`、`20261012-021223-money-top.json`（どちらも 4/4）。スクショ `01-所持金トップ.png`。

手順: FuguCore / FuguPlayerUx / FuguJobsBridge を確認し、3 ボットが参加、職業収入 120 / 360 / 240 のあと `/baltop` が台帳順と一致。

数字: 1 本目は順位 2 / 4 / 5、minor 1248858 / 691300 / 554000。2 本目は 1260858 / 726200 / 578000。多い順は fugubot1 > fugubot2 > fugubot3。

飛ばしたこと: 圏外の自分の行と、system・国庫・隠し UUID の除外は単体テスト側。

残: 本番未配備。

預かり口座（B-080 の未決）: 済み（2026-10-18、B-088）。既定 config の `money-top-hidden-players` に `00000000-0000-0000-0000-000000000002` があり、国庫 `00000000-0000-0000-0000-000000000001` もトップから外れる。新しい隠しリストは足していない。単体テストが、その 2 つの UUID が行に出ないことを固定した。キャッシュの既定は B-088 で 10 秒（この計画書の「既定 60」は当時の値）。
