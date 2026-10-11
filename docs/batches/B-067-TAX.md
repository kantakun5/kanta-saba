# B — 税（Jobs の段階税、看板店 2%、税の半分を国庫へ）（I-042 / D-050）

状態: **CLOSED**（2026-10-11。検証ライブ `tax` 2 連続 8/8、オークションの税は 2 連続 8/8。本番未配備）  
設計: [plans/05-ECONOMY-GOVERNOR.md](../../plans/05-ECONOMY-GOVERNOR.md) §7（D-038 / D-050、Q-051 残件なし）  
ユーザー判断（2026-10-11）: **設計どおり**。看板店にも 2%、`/trade` と `/auction` の 2% も半分国庫へ。

## ゴール

1. **Jobs の段階税**: 1 日の Jobs 収入（総額）のうち、0〜500 は 0%、500〜2000 の部分は 5%、2000 を超えた部分は 10%（超えた分にだけ掛ける）
2. **看板店（`fugu-sign-shop`）に 2%**: 買い手は表示どおり払い、売り手は 98% を受け取る（`/trade` と同じく受け取る側の負担）
3. **税の行き先**: 税の半分を国庫（`treasury-player-uuid`、既定 `00000000-0000-0000-0000-000000000001`）へ、残りを `system:sink` で消す。`/trade`・`/auction`・看板店・Jobs のすべて
4. プレイヤーが今日の稼ぎと税を見られる（`/tax`）。段階に入ったときだけ 1 回お知らせ

## 非ゴール

- ガチャ・カジノ・株・FX への課税（Q-051 で課税しない）
- 国庫のお金の使い道（ためるだけ）
- basket 指数の表示
- 本番配備

## ロックした判断

| 項目 | 判断 |
|------|------|
| 1 日の区切り | 東京時間 **02:00**（ログイン報酬と同じ） |
| Jobs 収入の記録 | Core の DB に新しい表（V11、`jobs_daily_income`: プレイヤー、日付キー、総額 minor、税 minor）。再起動しても続きから。`fugu-jobs-bridge` が支払いをまとめて送るときに、その時点の今日の総額から限界税を計算して差し引く |
| 端数 | 税は minor 単位で切り捨て（FLOOR）。半分に分けるときは国庫 = 切り捨てた半分、消す = 残り（奇数の 1 minor は消す側） |
| 国庫への入れ方 | 既存の gacha / player-ux と同じく、Core の通貨サービスで国庫プレイヤーへ送る。消す側は既存の `postSinkChargeAsync` |
| 看板店 | 店の看板の表示価格は変えない。売り手の受け取りから 2% を引く。看板やチャットに「税 2%」と出す（文言はデザイン担当） |
| お知らせ | Jobs の税は支払いのたびに出さない。その日はじめて 500 と 2000 を超えたときに 1 回ずつチャットで知らせる |
| `/tax` | 今日の Jobs 総額・今日の税・次の段階まであと何コイン・リセットまでの時間。`/menu` にも入口（`fugu-command-hub` の `HubCatalog` に 1 行。触るのはここだけ） |
| config | 段階の境目と率、取引税の率、国庫の割合（既定 50%）は config。既定値は上の設計どおり |

## 並列の分担

| レーン | モジュール | 担当 |
|--------|------------|------|
| T1 | `fugu-core-*`（V11、今日の収入の読み書き API）、`fugu-jobs-bridge`（段階税、お知らせ）、`/tax` コマンド（置き場所は jobs-bridge）、`fugu-command-hub` の 1 行 | 実装（Grok 4.7） |
| T2 | `fugu-trade`、`fugu-auction`、`fugu-sign-shop`（2% と半分国庫） | 実装（Grok 4.7） |
| D | `docs/design/TAX-COPY.md` | デザイン（Haiku 5.5） |

T1 と T2 の境目: T2 は Core に手を入れない（既存の送金 API と sink だけ使う）。国庫 UUID は各モジュールの config。

## 手順

1. T1 / T2 / D を同時に。各レーンは自分のモジュールの単体テストだけ（段階の計算、境目をまたぐ 1 回の支払い、02:00 の切り替え、端数、半分の分け方）
2. 親: ステージ、ライブ（新シナリオ `tax`: bot に Jobs の支払いを RCON かテスト口で 600 → 税 5 と国庫 2〜3・お知らせ 1 回／看板店で 100 の売買 → 売り手 98、国庫 1、消える 1／`/trade` で同様）。スクショ
3. 計画書 CLOSED、STATUS / ROUTE-VS-NOW（I-042）、`plans/05-ECONOMY-GOVERNOR.md` に実装済みの追記、進捗を Discord へ

## 完了条件

- [x] Jobs の段階税が境目どおりに掛かり、再起動しても今日の総額が続く
- [x] 看板店・`/trade`・`/auction` の税が半分国庫・半分消える
- [x] `/tax` とお知らせが出る
- [x] 本番未変更

## 結果（2026-10-11）

**作ったもの**: Core の V11 `jobs_daily_income`（`JobsDailyIncomeService` / `JobsDailyIncomeCore`）。`fugu-jobs-bridge` の `JobsBracketTax` と `/tax`（`JobsTaxCommand`）。`fugu-command-hub` の `HubCatalog` に 1 行。看板店は `ShopTax`。`/trade` と `/auction` はそれぞれの `TaxSplit`（国庫は floor(半分)、残りは burn。ログ上の消し先は sink）。

単体テスト: `fugu-jobs-bridge` 17（JobsBracketTaxTest 11）、`fugu-core-paper` 56（JobsDailyIncomeCoreTest 4）、`fugu-sign-shop` 18（ShopTaxTest 9）、`fugu-trade` 14、`fugu-auction` 14、`fugu-command-hub` 5。ここまでは失敗 0。`fugu-core-plugin` は 36 件中 2 件失敗。`PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent` と `PhaseAClaimOrchestrationEvidenceTest` で、検証ワールドの特定 player dat を期待する既存テスト（このバッチとは別。環境依存）。

**ライブ tax**（`20261011-143946-tax.json` と `20261011-144100-tax.json`、どちらも 8/8）:

1 本目は今日の総額 0 から。

| 確認 | 結果 |
|------|------|
| Jobs 600（0→600） | プレイヤー +595.00、国庫 +2.50、burn +2.50。500 のお知らせ 1 回 |
| Jobs 600 の 2 回目（600→1200） | +570.00、国庫 +15.00、burn +15.00。500 のお知らせは出ない |
| 2000 超え（1200→2100） | +850.00、国庫 +25.00、burn +25.00。10% のお知らせ 1 回 |
| `/tax` | その時点で収入 600、税 5 |
| 看板店 100 | 買い手 −100、売り手 +98、国庫 +1、burn +1。売買後も看板は店主名 `fugubot2`（4 行目） |
| `/trade` 100 | 受け取り +98、国庫 +1、burn +1 |

2 本目は同じ東京日の続き（参加時点で gross 2100 / tax 85。サーバーを止めてもその日の総額は残る）。600 は 10% 帯で +540.00 / 国庫 +30.00 / burn +30.00。500 のお知らせは出ない。看板店と `/trade` は 1 本目と同じ +98 / +1 / +1。

スクショ: `20261011-143946-tax-shots/`（01-ジョブズ税のお知らせ、02-看板店、03-取引結果）、`20261011-144100-tax-shots/`（01-ジョブズ税、02-看板店、03-取引結果）。

**オークション**（`20261011-144322-auction.json` と `20261011-144942-auction.json`、どちらも 8/8）。落札ログはどちらも `taxMinor=10 netMinor=490 treasuryMinor=5 burnMinor=5`（5 コインの 2%）。

**見ていないこと**: basket。国庫の使い道。02:00 の日付切り替えそのものはライブでは見ていない（境目の計算は単体テスト。ライブで見た継続は、再起動後も同じ日の gross が残ること）。
