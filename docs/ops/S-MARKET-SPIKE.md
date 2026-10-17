# S — 株と為替の下調べ（B-079）

親: [B-079-MARKET-SPIKE.md](../batches/B-079-MARKET-SPIKE.md)  
設計: [plans/06-MARKET-CASINO.md](../../plans/06-MARKET-CASINO.md) §8.1（I-052 / D-038 / D-039 / D-045 / D-051）  
調査日: 2026-10-12  
方法: 各社の公開ページを読んだ。API キーは取っていない。相場エンドポイントの実呼出しはしていない。`secrets/` と `ai-worker/` は読んでいない。

これは法律意見ではない。利用条件は改定される。実装前に、人がその日のページをもう一度見る。

---

## 1. 結論（要約）

| 論点 | 判定 |
|------|------|
| 友達数人の画面に、非商用で値段を出してよい無料源 | **為替の終値だけ**が、出典付きで再利用可と読める。株は、調べた無料・個人有料では不可と読める |
| ドル円 | **日本銀行**の営業日 1 回（東京市場、17 時時点）。キー不要。商用でなければ出所明記で転載可 |
| ユーロ円・ユーロドル | **ECB 参照レート**。キー不要。営業日 16:00 CET ごろに 1 回。出典必須。取引目的での使用は ECB が強く非推奨 |
| 日本株（7203 / 6758 / 7974） | **J-Quants が公式**だが、個人プランは「他人が見られる状態」を営利・非営利とも禁止。無料はさらに **12 週間遅れ**。Yahoo 非公式は技術的には取れるが利用条件が自動取得を禁止 |
| 米国株の無料 API | Finnhub・Alpha Vantage・Twelve Data・Massive（旧 Polygon）は、いずれも **個人利用**で、再配布または他人への表示を別契約にしている |
| 設計の第一候補 Finnhub | 無料は米国向け。国際市場の相場は料金表では月 **$3,500** 側。再配布と派生結果の共有は書面が要る |
| 月 $100 前後で日本株 | Twelve Data の個人 Pro は月 **$99** からで Japan が載る。再配布は別契約。D-051 の「約 $100 級は不採用」に当たる |
| ビットコイン円 | CoinGecko は技術的に円建てを出せる。無料 Demo は試用。生データの再配布は Enterprise 等の別ライセンス |
| moomoo OpenAPI（2026-10-12 追記） | **不可**。日本の API 利用規約が、第三者への再配信と、金融商品取引以外の目的での利用を禁じる。日本株の相場が取れるかは文書が割れる。§10 |
| 推奨 | 現実の株価を友達に見せる源は、moomoo を含めて見つからない。銘柄を多くするなら **架空銘柄**、または **日銀・ECB の為替 + 架空の株**。§11 |

画面に出す最小の注記（案 1）:

- ドル円: 「出所: 日本銀行」
- ユーロ円: `Source: ECB statistics.`
- 「現実の為替の売買ではない。ふぐコインのゲーム」
- ECB の参照レートは情報提供であり、取引に使うことを ECB は強く非推奨としている、という短い一文

---

## 2. 候補一覧

「友達の画面」は、サーバーが取得した数字を、キーを持たない他のプレイヤーへ見せる、という意味。本人のパソコンの中だけで見る分析とは分けて判定した。

| 候補 | キー | 無料枠 | 更新 | 日本株 | 友達の画面 | 止まりにくさ |
|------|------|--------|------|--------|------------|----------------|
| Frankfurter（ECB を指定） | 不要 | 日次・月次の上限なし。乱用のレート制限あり。自前ホスト可 | 営業日 1 回（ECB は約 16:00 CET） | なし（為替） | **出典を書けば可**（権利は ECB 側） | ボランティアの中継。落ちたら ECB Data Portal へ |
| ECB Data Portal / 参照レート | 不要 | 公表統計 | 同上 | なし | **出典を書けば可。取引目的は強く非推奨** | 一次ソース |
| 日本銀行 | 不要 | 公表 | 営業日、営業時間終了後。系列は 17 時時点のドル円 | なし（為替） | **非商用かつ出所明記なら転載可。改変不可** | 一次ソース。専用の相場 API は未確認 |
| exchangerate.host | 要 | **100 回/月**。次は月 $14.99 で 1 万回 | 料金ページは 60 秒更新。FAQ はヒストリカルが EOD | なし | **再配布と、書面のないアプリへの埋め込みを禁止** | APILayer 運営。以前のキー無し無制限ではない |
| Alpha Vantage | 要 | **25 回/日**。教育・OSS の審査で無制限の記載あり | 日次は無料側。米国のリアルタイムと 15 分遅れは有料＋資格 | ドキュメントは global equity。東証が無料で返るかは未呼出 | **不可と読める**（本人以外が見る例が商用。再許諾・譲渡不可） | 枠が小さく、過去に枠が減っている |
| Finnhub | 要 | **60 回/分**。Websocket 50 銘柄の欄あり。OHLC の欄は無料側が空 | サイトは米国株・為替・暗号の無料リアルタイムをうたう | 料金表の国際市場は All-In-One **$3,500/月**。LSE 以外の国際は終値、と注記 | **不可**（データも派生結果も、書面なく第三者へ共有しない） | 個人プランの条件が厳しい。日本株は事実上対象外 |
| Twelve Data | 要 | 8 クレジット/分、**800 回/日**。米国株はリアルタイム。国際は trial symbols | 米国・為替・暗号は無料でリアルタイムの記載。日本は Pro | **Pro（月 $99 から）** の一覧に Japan。遅延ラベルはページ抽出上は無し（リアルタイムとは断定しない） | **個人プランは再配布不可、第三者への商用表示不可**。再配布は別契約 | 文書は新しい（利用区分の記事は 2026-08-04） |
| Stooq | サイトの Terms はアカウント任意。CSV の簡易 URL は第三者まとめでは 2026 年初からキー | 公式の日次上限は見当たらない。第三者まとめは日次枠あり | 日足の一括 CSV あり。分足は短い履歴という第三者まとめ | **あり**（db/h に tse stocks） | **Stooq の同意なしの再配布は不可** | 非公式 API。条件が予告なく変わる、と Terms にある |
| J-Quants | 要 | Free: **5 回/分**。株価は **12 週間遅れ**、直近 12 週を除く 2 年 | 日足。分足は有料アドオンで、しかも日次配信（リアルタイムではない） | **東証の公式**。7203 等はコード指定 | **不可**。有料の個人プランでも、他人が閲覧できるアプリは営利・非営利とも禁止 | 取引所系で中身は信頼できる。使い方が合わない |
| Yahoo Finance（非公式） | 公式の相場 API は無い | スクレイピングは枠の契約ではない | サイト上は日中も更新されることが多い | **画面上はある**（7203.T 等）。公式にゲーム利用は書いていない | **不可**。自動取得の禁止、競合するデータフィードの禁止、商用の再利用禁止 | 非公開の URL は予告なく壊れる |
| Massive（旧 Polygon.io） | 要 | 米国株 Basic: **5 回/分**、終値、履歴 2 年 | 無料は終値。Starter 月 $29 と Developer 月 $79 は 15 分遅れ。リアルタイムは Advanced | **なし**（米国株） | **個人プランは不可**。顧客に見せるのは Business。株式 Business はページ上 **月 $2,499** | 旧ドメインの API は残るとページにある。日本株は無い |
| CoinGecko | Demo は要 | **1 万回/月**、**100 回/分**。鮮度は「from 60 sec」 | 多くのエンドポイントは 1〜5 分キャッシュ。有料の simple/price は 30 秒というサポート記事 | なし（暗号）。円建ては API の建て値で指定する形 | **Demo は試用**。生データや API の再配布は標準の商用ライセンスでも不可。画面への組み込みは有料側の話で、料金表と説明文の境界が揃っていない | 暗号の参照先としては長い。ゲームの本番枠ではない |
| moomoo OpenAPI（OpenD） | moomoo ID。初回にアンケートと規約。取引は総合口座 | 米国株は moomoo証券向けの表でプロモ中 LV3 無料の記載。日本株は「ストアで購入」と「現在不可」の二表 | 権限があればリアルタイム登録。スナップショット例は 30 秒に 60 回 | 文書が割れる。権限表の一方は不可 | **不可**（再配信禁止、取引以外の目的禁止） | OpenD を起動しログインを維持する必要がある |

FRED（セントルイス連銀）のドル円系列は、公的な別系統としてある。API は無料キー。ただし利用条件が、他のユーザーに FRED の条件への同意を求め、ギャンブルに関連する用途を禁じる。コインの売買がそこに入るかは解釈が分かれるので、**このゲームの正本にはしない**。条件: https://fred.stlouisfed.org/docs/api/terms_of_use.html

---

## 3. 為替（キーなしで友達に出せる側）

### 3.1 ECB と Frankfurter

ECB のユーロ参照レートは、TARGET 営業日の **およそ 16:00 CET** に更新される。14:10 CET ごろのコンサテーションに基づく。情報提供が目的で、**取引に使うことは強く非推奨**。

- レートの説明: https://www.ecb.europa.eu/stats/policy_and_exchange_rates/euro_reference_exchange_rates/html/index.en.html
- 統計の再利用: 公開統計は、出典を引用し（例: “Source: ECB statistics.”）、統計とメタデータを改変しなければ、商用・非商用とも無料で再利用できる。https://www.ecb.europa.eu/stats/ecb_statistics/governance_and_quality_framework/html/usage_policy.en.html
- データセットの説明（EXR、スポットは ECB）: https://data.ecb.europa.eu/data/datasets/exr/data-information

円と米ドルは、どちらも「1 ユーロあたりいくら」で出る。ユーロ円は円の系列をそのまま使う。ドル円を ECB の二つの系列から割り算すると、それは ECB が公表した統計そのものではない。再利用方針の「改変しない」に合わせ、**ドル円の正本は日銀、ユーロ円の正本は ECB の円系列**にする。ユーロドルを出すなら、ECB の「1 ユーロあたりの米ドル」をそのまま出す。

Frankfurter は中央銀行の公表を集める API。コードは MIT。レートの権利は Frankfurter ではなく各発行元。キー不要。日次・月次の呼出上限は無く、乱用防止のレート制限だけ、とドキュメントにある。既定は複数ソースのブレンドなので、**`providers=ecb` を必ず付ける**。ブレンドは公式レートではない。

- ドキュメント: https://frankfurter.dev/
- ライセンスと発行元一覧: https://frankfurter.dev/license/
- ECB プロバイダ: https://frankfurter.dev/providers/ecb/
- 発行元の条件を調べた議論（ECB は出典付きで再配布可、という整理）: https://github.com/lineofflight/frankfurter/discussions/221

自前でホストできる。公開インスタンスが止まっても、ECB Data Portal を直接読めば同じ数字に戻せる。約定に使う値は、日付と系列が付いた確定値だけ。取れなければ前日の数字で埋めない。

日本時間では、夏時間（CEST）の 16:00 は当日 23:00、冬時間（CET）の 16:00 は翌日 0:00。週末と TARGET の休日は更新されない。

### 3.2 日本銀行

外国為替市況を、2007-01-04 以降、毎営業日の営業時間終了後に公表している。市場参加者からの情報で、**訂正があり得る**。公表の見直し対象にもなり得る、とページにある。

- 日次の説明: https://www.boj.or.jp/statistics/market/forex/fxdaily/index.htm
- 時系列のドル円: 「東京市場 ドル・円 スポット 17時時点」（コード表記 `FM08'FXERD04`）。一覧: https://www.stat-search.boj.or.jp/info/nme_Mdframe.html
- ホームページの著作権: 商用、注記で無断転載禁止のもの、写真・イラスト・画像、を除き、**出所を明記すれば転載・複製できる**。無断の改変はできない。商用は情報サービス局へ事前相談。https://www.boj.or.jp/about/copyright.htm
- 時系列サイトも同旨: https://www.stat-search.boj.or.jp/info/notice.html

参加費を取らない友達だけのサーバーは、このページが事前相談を求めている「商用」には当たらない、と読んだ。参加費・グッズ・配信の収益が付いたら、出す前に日銀へ相談する。数字の桁をゲーム用に丸めて「日銀のレート」と呼ばない。ゲーム内コインへの換算は、日銀の数字とは別行に「ゲーム内の単位価格」と書く。

機械取得用の安定した公式 API は、この調査では確認していない。Frankfurter のライセンスページは Bank of Japan を発行元に載せている。中継が日銀のどの系列か（17 時時点か、中心相場か）は、実装時にレスポンスの日付と値を日銀の公表と突き合わせてから使う。突き合わせできないなら日銀の公表だけを正にし、中継では約定しない。

### 3.3 exchangerate.host（不採用）

APILayer の有料 API になっている。以前のキー無し・無制限ではない。

- 料金: 無料 100 回/月。Basic 月 $14.99 で 1 万回。ページは 60 秒更新を掲げる。https://exchangerate.host/pricing
- FAQ は、ヒストリカルが EOD で、前日分が GMT 00:05 に出る、とも書く。https://exchangerate.host/faq
- 条件: https://exchangerate.host/terms
- 禁止: 書面で明示された許可の使い方を除き、コンテンツの再配布（組織の内も外も）、およびアプリソフトへのデータの埋め込み。https://exchangerate.host/permitted-prohibited-use

株は無い。100 回/月でも 1 日 1 回の数通貨なら枠は足りるが、友達の画面に出す許可が読めない。ECB / 日銀で足りるので使わない。

---

## 4. 株（友達の画面には、今の契約では載らない）

### 4.1 J-Quants（JPX の個人向け。公式だが用途が違う）

個人投資家の私的利用。整形された過去データを API で取るサービス。取引所が出すデータ、とサイトが説明している。

料金（2026-10-12 の料金表）:

| プラン | 月額（税込） | 呼出 | 株価 |
|--------|----------------|------|------|
| Free | 0 | 5 回/分 | 日通し。**直近 12 週間は無い**。そこから 2 年 |
| Light | 1,650 円 | 60 回/分 | 日通し。過去 5 年。当日が取れるのはこちらの説明（無料は当日不可、と FAQ） |
| Standard | 3,300 円 | 120 回/分 | 日通し。過去 10 年。指数・信用など |
| Premium | 16,500 円 | 500 回/分 | 前場と日通し。過去 20 年 |

分足・ティックはアドオン月 5,500 円。**日次配信で、リアルタイムではない**（JPX の説明ページも同旨）。

- 料金と FAQ: https://jpx-jquants.com/ja
- プラン別の期間: https://jpx-jquants.com/ja/spec/data-spec
- 利用目的: https://jpx-jquants.com/ja/help/usage
- 利用規約: https://jpx-jquants.com/ja/termsofservice
- JPX の紹介: https://www.jpx.co.jp/markets/other-data-services/j-quants-api/index.html

利用目的ページの要点:

- 個人の私的利用だけ。私的利用は、自分の投資分析やポートフォリオ管理。
- 法人は社内・非営利でも不可。外部配信は J-Quants Pro。
- データそのものを第三者が閲覧できる形で配布しない。
- 分析結果を継続反復して第三者へ配信するのも私的利用ではない。
- アプリは、**各ユーザーが自分のキーで取り、本人以外に見せない**構成だけが許容例。サーバーがデータを貯めて中継する構成は禁止例。
- 解約後は、取得データと、元データを復元できる派生物を消す。

Minecraft の共有サーバーは、運営のキーで取った終値を友達が見る。禁止例にそのまま当たる。Light に課金しても、この禁止はプランの差ではなくサービスの目的として書かれている。Pro の見積もりはこの調査では取っていない。

無料の 12 週間遅れは、ゲームの「今日のトヨタ」には使えない。遅れを我慢しても、画面に出す許可は無い。

### 4.2 Finnhub（設計の第一候補）

- 料金（株式・ファンダメンタル）: https://finnhub.io/pricing  
  Free は $0、個人利用、60 回/分。米国のカバー。Websocket は 50 銘柄の欄がある。OHLC の欄は Free 側が空で、All-In-One 側に 30 年以上。国際市場（TSX、LSE、Euronext、ドイツ取引所）は All-In-One。注記: LSE は 15 分遅れ、**それ以外の国際市場は終値のみ**。All-In-One は **$3,500/月、年払い**。
- 別ページに暗号などの Basic 月 $49.99（四半期払い、個人利用）がある。https://finnhub.io/pricing-crypto-api これは日本株の包括ライセンスではない。
- トップは、株・為替・暗号の無料リアルタイム API をうたう。https://finnhub.io/
- 利用条件: https://finnhub.io/terms-of-service

Redistribution Rights and Personal Use の要旨: Finnhub から得たデータ、およびそれから導いた結果を、書面の承認なく誰とも第三者と再配布・共有しない。サイト上のプランは、別段の記載がなければすべて個人利用。個人プランは、書面なしでは事業が社内で使うこともできない。証券の専門家などは個人プランの対象外。

「派生結果も共有しない」なので、レートから計算したふぐコイン価格を友達に見せるのも、書面が無い限り許可とは読めない。日本の 7203 / 6758 / 7974 は、無料欄の対象として料金表に出ていない。

D-051 が Finnhub を第一にしたのは、安いフィードとして。2026-10-12 の料金表では、日本株と「他人に見せる」の両方が無料では閉じている。

### 4.3 Alpha Vantage（設計の次点）

- キーと枠: 無料はデータセットの多くが **1 日 25 回**。審査した OSS または教育は無制限、という記載。https://www.alphavantage.co/support/
- 有料の入口は premium ページ。検索時点の表示は 75 回/分が月 $49.99 から。https://www.alphavantage.co/premium/
- 米国のリアルタイムと 15 分遅れは、取引所・FINRA・SEC の規制対象で、**無料ではない**。個人の非商用でも有料会員と資格確認（Alpha X Terminal）の手順がある。商用は別途連絡。https://www.alphavantage.co/realtime_data_policy/
- 利用条件: https://www.alphavantage.co/terms_of_service/

ライセンスの要旨: 別途書面がなければ、個人の非商用。次のような場合は商用になる、として、投資の分析・研究・試験・監視など私的で個人的な範囲を超えること、法人として使うこと、**ユーザー以外の個人または団体が直接または間接に情報へアクセスできる形で提供すること**（証券業でなくても）、金融の専門職、を挙げている。ライセンスは非独占・再許諾不可・譲渡不可・取り消し可。

友達の画面は、「ユーザー以外が情報にアクセスする」例に当たると読める。メール（premium@alphavantage.co）で書面をもらわない限り、ゲームには使わない。

`TIME_SERIES_DAILY` のドキュメントは global equity の日足、と説明する。例示シンボルは IBM。https://www.alphavantage.co/documentation/ 東証シンボルが無料キーで安定して返るかは、キーを取って呼んでいないので未確認。呼ばなくても、上のライセンスでこの用途は閉じている。

為替（`FX_DAILY` 等）と暗号の日足も同じアカウントの 25 回/日に入る、とドキュメントの構成上は見える。枠が小さい。ECB / 日銀があるので、為替をここに寄せない。

### 4.4 Twelve Data

- 料金の表: Basic $0 は 8 クレジット/分かつ 800 回/日、米国のリアルタイム株・為替・暗号、内部の非表示利用。Grow は月 $29 から（米国＋一部海外、国際は EOD が多い）。Pro は月 $99 からで 70 以上の市場。https://twelvedata.com/pricing.md
- 株式の市場一覧: Basic は米国リアルタイムと、国際は trial symbols。Japan は **Pro / Venture** の一覧。同じ行の他国には “EOD delay” や “20 min delay” が付く。Japan は機械抽出では遅延ラベルが付いていなかった。リアルタイムとは書かない。https://twelvedata.com/stocks/
- 利用条件: 原則は内部利用。再配布や外部表示は、プラン・アドオン・別契約で明示されたときだけ。https://twelvedata.com/terms
- 個人と商用: 個人プラン（Basic, Grow, Pro, Ultra）は個人または内部。再配布と、第三者への商用表示は不可。ビジネスプランは商用表示と内部利用が可能だが、**米国以外の値段の商用は追加承認、再配布はどんな場合も別契約**。記事の更新表示は 2026-08-04。https://support.twelvedata.com/en/articles/5332349-commercial-and-personal-usage

無料でも米国株のリアルタイムは技術的には近い。友達に出す許可は無い。日本株は月 $99 の個人 Pro に載るが、D-051 の予算外で、しかも再配布は別。トヨタの数字がマーケティングページに出ていること（調査日のページに 7203 の表示があった）は、こちらの API 枠で使えるという意味ではない。

### 4.5 Stooq

- 利用条件: https://stooq.com/terms.html  
  5.3 **サイト上のデータの再配布は、Stooq の同意なしでは不可**。連続アクセスは保証しない。S&P の指数は個人の非商用のみ、という別条がある。条件は予告なく変わり得る。
- 日足などの一括置き場に Japan / tse stocks がある。https://stooq.com/db/h/

`https://stooq.com/q/d/l/?s=....jp` のような CSV は、Stooq 自身の API 仕様書ではなく、広く使われている URL。第三者のまとめ（2026 年初から CAPTCHA のキー、日次枠あり、超過すると本文が “Exceeded the daily hits limit”）: https://github.com/api-evangelist/stooq 公式の上限数字は Terms に無い。

日本株・米国株・為替・暗号が一つのサイトにある、という意味では便利。同意のメールを出さない限り、ゲームのフィードにはしない。同意をもらっても、S&P 系の指数（SPY の中身の指数そのもの）は別条件。

### 4.6 Yahoo Finance（非公式。使わない）

公式の一般向け相場 API は、この調査では見つかっていない。よく使われるのは `query1.finance.yahoo.com` 等の非公開 URL と、それを包むライブラリ。

Yahoo の利用条件（2026-10-12 に取得）: https://legal.yahoo.com/us/en/yahoo/terms/otos/index.html

- 2.d.ix: ロボット、スパイダー、スクレイパー、データマイニング等の**自動手段でデータを集めることを、事前の明示の許可なく禁止**
- 2.d.x: サービスやデータ提供者の代わりになるデータベース、アーカイブ、アプリ、**データフィード**、ウィジェットを作ることを禁止
- 2.e: 別段の明示がなければ、サービスの商用目的のアクセスと再利用を禁止
- 2.h: 書面の許可なく、コンテンツの複製・配布・派生物の作成・商用利用を禁止
- 米国の Yahoo Finance の提供者は Yahoo Finance LLC、という定義がある（14.2）

トヨタ 7203.T、ソニー 6758.T、任天堂 7974.T、米国株、為替、BTC-JPY がサイト上は揃う。ゲームサーバーから定期取得してプレイヤーへ配るのは、上の条に当たると読める。非公開 URL は予告なく止まる。**カバレッジが一番広くても、採用しない。**

### 4.7 Massive（旧 Polygon.io）

2025 年に Massive へ名前が変わっている。ポリゴンのエンドポイントは残る、と株式ページにある。

- 株式: https://massive.com/stocks  
  無料 Basic: 終値、5 回/分、履歴 2 年、カード不要。Starter 月 $29 は 15 分遅れ。Developer 月 $79 も 15 分遅れ。リアルタイムは Advanced と Business。**顧客に見せる権利は Business。株式 Business は月 $2,499** とページにある。
- 個人かプロか: 個人プランは自分の非業務利用。再配布は不可。プロと、顧客に見せる用途は Business。https://massive.com/knowledge-base/article/what-are-pro-and-non-pro-classifications-for-massives-stock-data
- 相場の条件（2025-08-28 更新の表示）: 事前の書面なしに、相場データや派生作品を第三者へ再配布・表示しない。https://massive.com/legal/market-data-terms-of-service  
  旧 URL: https://polygon.io/legal/market-data-terms-of-service
- 無料で何が即時使えるか: 終値の足、参照データ。トレード・気配・スナップショット・Websocket は無料に無い。https://massive.com/knowledge-base/article/how-quickly-can-i-access-massives-market-date

米国株の終値 API としては形が良い。日本株は無い。友達に見せるライセンスは月 $2,499 で、D-051 の範囲外。月 $29 の 15 分遅れは、遅延のゲームには技術的に足りても、表示の許可は個人プランに無い。

---

## 5. ビットコイン（円）

CoinGecko。

- 料金: https://www.coingecko.com/en/api/pricing  
  Demo は $0、1 万コール/月、100 回/分、鮮度は from 60 sec、帰属表示が要る、ライセンス欄は空。説明文は「試用と探索」。Basic は年払いで月 $29 相当、鮮度 from 10 sec。Analyst は年払いで月 $103.2 相当、リアルタイム。同じページの License 行は Basic 以上が Commercial、説明文は Basic を個人利用、Analyst 以上を商用ライセンス、と読める箇所がある。境界は実装前に人が料金表を見比べる。
- 更新間隔の記事: 多くは 1〜5 分キャッシュ。有料の simple/price は 30 秒、という例。https://support.coingecko.com/hc/en-us/articles/4538807536665-How-often-does-data-get-updated-or-refreshed
- API 条件: 自分の製品に組み込んで対価を取ることはできる、と書きつつ、**API またはその一部の販売・再許諾・再配布・シンジケーションは、別途の契約がなければ不可**。帰属は “Powered by CoinGecko”。https://www.coingecko.com/en/api_terms
- 商用とカスタムの違い: 標準の商用ライセンスは Basic 以上、というサポート記事。生データの再配布と、帰属を外す白ラベルは Enterprise。https://support.coingecko.com/hc/en-us/articles/16760512207257-What-Are-the-Differences-Between-Commercial-and-Custom-Licenses
- 帰属のガイド: https://brand.coingecko.com/resources/attribution-guide

円建ては、価格 API の建て通貨に JPY を指定する形がドキュメント上の一般的な使い方。この調査ではキーを取って `bitcoin` / `jpy` を呼んでいない。

24 時間動くので、為替の「営業日に 1 回、次の公表で約定」より、速報を見た抜け道と、1 日のコイン発行が増えやすい。設計の allowlist にも無い。**初期は入れない。** 入れるなら Demo の試用枠ではなく、表示が許される有料プランを人が選んでから。

---

## 6. 組み合わせ（計画書と同じ 3 案）

| 案 | 中身 | 長所 | 短所 |
|----|------|------|------|
| **1（推し）** | 日銀のドル円 + ECB のユーロ円。Frankfurter は `providers=ecb` のときだけユーロ側に使う。営業日 1 回。株なし | キー不要。友達への表示の根拠が一番はっきりしている。速報アービトラージが小さい | 日中動かない。設計リストの株は出ない。ECB の「取引目的は非推奨」を画面に書く |
| **2** | 案 1 に、許可が取れたら Alpha Vantage か Finnhub の米国株終値 | 設計の候補名に近い。終値なら 25 回/日でも数銘柄は回りうる | 書面が来るまで不可。日本株は埋まらない。15 分遅れの米国は無料ではない |
| **3** | 表示ライセンス付きの法人契約（J-Quants Pro、Twelve Data の再配布契約、Massive Business） | 日本株または米国株を、契約の範囲で出せる可能性がある | 月 $100 を明らかに超えるものがある。見積もり未取得。リアルタイムとは限らない |

不採用に固定するもの: Yahoo の非公式取得、Stooq の同意なし利用、J-Quants 個人プランのサーバー中継、exchangerate.host、無料 Finnhub / Alpha Vantage / Twelve Data / Massive を「とりあえず画面に出す」、**moomoo OpenAPI を友達の画面に出すこと**（§10）。

---

## 7. ゲーム側でデータに依存する制約

計画書の素描が前提にしている事実だけをここへ残す。

- 案 1 の約定は 1 日 1 回より細かくできない。15 分ごとに動くゲームは、案 2 の書面と、遅れつきフィードが両方そろってから。
- 「次の確定気配」は、**まだプレイヤーが外で見られない次の公表**を指す。すでに出た終値で、見た人が先に買う形にはしない。
- ECB と日銀は訂正し得る。約定後の書き換えはしない。次の公表から反映する。
- 取得失敗時は新規ストップ。前日コピーで埋めない。
- レートは有理数（分子・分母）か、桁を決めた整数で持つ。double を台帳のレートにしない（設計の既存ルール）。
- 手数料 0.5% は税 leg ではない。行き先は **2026-10-12 に半分国庫・半分消滅**で決まった。分け方の実装先例は B-067（国庫が切り捨ての半分、端数は sink）。上限は親が小さめ一式（1 銘柄 10,000、1 人 20,000、1 日の実現利益 1,000。config）。

東証の立ち会い（平日 9:00–11:30、12:30–15:30 日本時間）と米国の通常立会（米東部 9:30–16:00。日本時間では夏およそ 22:30–翌 5:00、冬およそ 23:30–翌 6:00）は、株を入れたときの休場判定に使う。案 1 の為替には使わない。為替の休みは、日銀の営業日と ECB の TARGET 営業日。

---

## 8. ユーザー判断（記録）

| 日付 | 判断 | メモ |
|------|------|------|
| 2026-10-12 | 手数料 0.5% は **半分国庫・半分消滅**。上限は親が小さめ一式 | 1 銘柄 10,000、1 人合計 20,000、1 日の実現利益 1,000 ふぐコイン。config で変えられる。銘柄を現実株にするか架空にするかは、この行の時点では未決。moomoo は §10 で不可 |
| 2026-10-12 | B-080 でハイブリッドを採用 | 架空 8 社とドル円・ユーロ円。手数料 0.5% は半分国庫・半分消滅。現実株フィードは使わない。質問 1 と質問 5 はこの採用で閉じた |

質問 2（ビットコイン）は入れない。質問 1 と質問 5 は、上の B-080 の行で閉じた。

---

## 10. moomoo証券 OpenAPI（2026-10-12 追記）

判定: **友達の画面に値段を出す用途では不可。** 日本株が API で取れるかは文書が割れている。取れたとしても、このゲームには使えない。弁護士の意見ではない。

moomoo の OpenAPI は、Futu OpenAPI と同じ形の **OpenD**（自分の PC かクラウドで動かすゲートウェイ）経由。ドキュメントは v10.11。

### 10.1 口座・資格

日本の API 利用規約の相手は、**moomoo証券の証券口座を持っている人**。

> 本規約は、moomoo証券株式会社の証券口座を保有するお客様が、当社が利用を許諾したソフトウェア（以下「ソフトウェア」といいます。）を介して、…API…を利用するにあたり、その取扱い及び遵守すべき事項を定めることを目的とします。

出典: [Moomoo API 利用規約](https://www.moomoo.com/jp/support/topic7_477) 第1条。

同じ規約の第2条5項は、口座と認証情報の **唯一の利用者**であることを求める。第2条4項は、認証情報を第三者に使わせない。

一方、API ドキュメントは「口座開設の制限なく、moomoo ID で OpenD にログインできる」とも書く（[権限と利用限度額](https://openapi.moomoo.com/moomoo-api-doc/jp/intro/authority.html)）。ログインと、日本の利用規約が想定する証券口座は、文書の上で揃っていない。初回ログインのあと、アンケートと規約への同意が要る、と権限ページにある。

取引機能は総合口座が要る（[Moomoo APIについて](https://www.moomoo.com/jp/support/topic7_474)）。相場の取得は、ドキュメント上は moomoo ID とパスワードで OpenD に入ればよい、と概要にある（[概要](https://openapi.moomoo.com/moomoo-api-doc/jp/intro/intro.html)）。

### 10.2 何が無料で、日本株は取れるか

権限ページに表が二つある。

- 一つ目: 日本の株式・ETF は **相場情報ストアで購入**。米国株の LV1 / LV2 はアプリの権限と共有されず、Nasdaq Basic 等の購入。
- 二つ目（米国先物の行に「moomoo証券では現在ご利用いただけません」とある表）: 米国の株式・ETF は **プロモーション期間中、LV3（Nasdaq Basic + Nasdaq TotalView + NYSE Arcabook）が無料**。Arca の深度は非専門ユーザーのアンケートが要る。**日本の株式・ETF は「現在ご利用いただけません」**。米国先物・米国指数・日本の先物も不可。暗号はプロモ中無料。

同じ v10.11 の概要の取引表では、**moomoo証券の本番取引で日本の株式・ETF・REITが ○**、デモは X。相場の対応表でも日本の株式・ETFが ○ になっている（[概要](https://openapi.moomoo.com/moomoo-api-doc/jp/intro/intro.html)）。

moomoo証券の解説記事は、これと逆のことを書いている。

> 現時点では、Moomoo API経由で日本株の取引（売買）および相場データの取得には対応しておりません。Moomoo APIでお取引いただけるのは、米国株および米国株オプションとなります。

出典: [Python×米国株のガイド](https://www.moomoo.com/jp/learn/python-openapi-guide-for-us-stocks) の Q3。更新日はページ上で確認していない。

したがって、**日本口座で日本株の値段が API から取れるとは、この調査では言えない。** 米国株のリアルタイムは、moomoo証券向けの表ではプロモ中無料と読める。プロモの終了日は書いていない。為替（グローバル市場の外国為替）は概要の表で X。

登録枠（同時にリアルタイム受信できる数）は、moomoo証券の預かり資産を香港ドル換算した額などで自動的に決まる。口座が無い、または 1 万香港ドル未満は **100**。1 万香港ドル以上は 300。50 万香港ドル以上、または月間約定 200 件超、または月間売買代金 200 万香港ドル超で 1000。1 銘柄 × 1 種類のデータで枠を 1 つ使う。過去ローソク足は直近 7 日で銘柄ごとに 1 枠。レート制限は API ごと。スナップショットの例は **30 秒に 60 回**。出典は権限ページ。

### 10.3 友達に見せてよいか（原文）

日本の API 利用規約（[topic7_477](https://www.moomoo.com/jp/support/topic7_477)）:

> 当社は、お客様に対し、ソフトウェアの内容を第三者へ販売すること、第三者へ再配信すること、第三者と共同して利用すること、閲覧端末以外へ転載すること、インターネットアクセスポイントを不明にする行為、または当社システムに過度な負荷を与える行為を禁止します。

第3条3項。

> お客様は、ソフトウェアを介した金融商品取引以外の目的でAPIを利用することはできません。

第3条5項。

> お客様は、APIを第三者に対し、有償・無償を問わず、譲渡、使用許諾その他の方法により利用させること、または担保に供することはできません。

第3条8項。

moomoo証券のアプリ利用規約の別紙「相場情報利用規約」（更新日の表示は 2023-06-12。[https://www.moomoo.com/ja/terms/japan](https://www.moomoo.com/ja/terms/japan)）:

> 本規約において提供される相場情報は、本規約に基づいて行われる権利許諾の範囲内で提供されることとし、かつ、お客様の個人利用を目的とします。

1.①。

> お客様は、本アプリ等を通じて提供された相場情報の全部又は一部について、相場情報プロバイダーの事前の書面による同意なしには、いかなる方法又は形式においても、無償有償を問わず、ダウンロード、またはその他の技術手段を用いて保存し、第三者に提供、配信してはならない。

1.⑥。プロバイダーの列挙に **株式会社東京証券取引所** が含まれる。

グループ会社 Moomoo Technologies Inc. の英語の Terms（最終更新の表示は 2025-12-05。[https://www.moomooapp.com/terms](https://www.moomooapp.com/terms)）Schedule I:

> 1.1 Market Data provided herein is for the exclusive use of you for your personal use, within the scope of the activities authorized hereunder and not for any illegal purpose.

> 1.2 You are expressly prohibited from redistributing or otherwise disseminating the said Market Data or any part thereof in any manner or format whatsoever, to any individual or legal entity whatsoever, either for free or for valuable consideration, without the prior written consent of the applicable Market Data Providers, its holding companies and/or any subsidiaries of such holding companies.

非商用でも、数人でも、書面の同意が無い再配信は 1.2 の禁止に入る。ゲームサーバーが OpenD から取った数字を友達のクライアントへ出すのは、第3条3項の再配信と、閲覧端末以外への転載に当たる。ふぐコインの売買は moomoo の金融商品取引ではないので、第3条5項の「取引以外の目的」にも当たる。

Java SDK の POM はライセンス名を “Moomoo API Code Non-Commercial License Agreement” としている。日本の API 利用規約第2条2項も、その契約への同意を求めている。License.txt の本文は、この調査では取得できなかった（GitHub のその URL は 404）。判定は、上の公開された利用規約で足りる。

### 10.4 技術

- OpenD を **ローカル PC かクラウド**で起動し、moomoo ID でログインしたあと、TCP で SDK がつながる。OpenD が止まると取得も止まる。ゲームに出し続けるなら、プレイ中は起動とログインを維持する（[OpenD 概要](https://openapi.moomoo.com/moomoo-api-doc/en/opend/opend-intro.html)）。スマホだけでは動かない、と解説記事 Q5 が書いている。
- 対応 OS: Windows、macOS、CentOS、Ubuntu。
- SDK: ドキュメントは Python、**Java**、C#、C++、JavaScript。Maven の例は `com.moomoo.openapi:moomoo-api:10.10.7008`（[Maven Central](https://central.sonatype.com/artifact/com.moomoo.openapi/moomoo-api/10.10.7008)）。Paper のプロセスに証券のログインを載せない。載せるなら設計どおり Paper の外。
- ログイン情報をゲームサーバーに置くことになる。規約は唯一の利用者であり、第三者に使わせない、と書いている。

### 10.5 このサーバーでの結論

多くの日本株と米国株を、友達の画面に出す源にはしない。米国株がプロモで無料でも、再配信は別の問題。日本株は、権限表の「現在ご利用いただけません」と解説記事が、概要の ○ と食い違う。食い違いが解消しても、第3条と相場情報利用規約 1.⑥ は残る。

---

## 11. 架空銘柄と、為替とのハイブリッド（2026-10-12 追記）

設計 D-039 は、価格の正本を現実市場とし、架空銘柄を主にしない、と書いていた。2026-10-12、B-080 で **11.2 を採用**した。架空は 8 社。為替はドル円とユーロ円。手数料は 0.5% で、半分は国庫、半分は消える。現実の株価フィードは使わない。下の比較は、その判断の前のメモ。

### 11.1 架空銘柄だけ

サーバーの中の会社の値段を、ランダムウォークに、Jobs の収入・看板店の売買高・モブの討伐数など、すでにサーバーが持っている信号を足して動かす。

- 長所: 銘柄を何社でも足せる。ライセンスも OpenD もキーも不要。友達に見せてよい。値段がサーバーの出来事とつながるので、現実の速報で抜く抜け道が無い。休場の扱いを自分で決められる。
- 短所: トヨタやアップルの本当の値段ではない。D-039 を変える。ランダムだけだと皆が同じ方向に乗り、コインの発行が増えやすい（上限は §8 の小さめ一式で止める）。信号の係数を config にしないと、Jobs を稼ぐだけで株も上がる、という抜けになる。

### 11.2 ハイブリッド（現実の為替 + 架空の株）

ドル円は日銀、ユーロ円は ECB。営業日 1 回、出典を画面に出す（§3）。株は 11.1 の架空。

- 長所: 為替は現実の終値で、表示の根拠がある。株は何社でも、ライセンスなし。為替と株で「本物」と「ゲーム」が分かれる。OpenD も証券口座も要らない。
- 短所: 画面で二種類だと説明する必要がある。為替は 1 日 1 回しか動かない。架空の株は D-039 の「現実市場を主にする」から外れる。為替の注記（ECB は取引目的を非推奨）は残る。

推し: 銘柄を多くしたいなら **11.2**。現実の株価そのものが欲しいなら、moomoo では埋まらない。書面で再配信を許す契約を別途取る話に戻る（§6 の案 3）。

---

## 9. 参考 URL

為替:

- https://frankfurter.dev/
- https://frankfurter.dev/license/
- https://frankfurter.dev/providers/ecb/
- https://www.ecb.europa.eu/stats/policy_and_exchange_rates/euro_reference_exchange_rates/html/index.en.html
- https://www.ecb.europa.eu/stats/ecb_statistics/governance_and_quality_framework/html/usage_policy.en.html
- https://data.ecb.europa.eu/data/datasets/exr/data-information
- https://www.boj.or.jp/about/copyright.htm
- https://www.boj.or.jp/statistics/market/forex/fxdaily/index.htm
- https://www.stat-search.boj.or.jp/info/notice.html
- https://exchangerate.host/pricing
- https://exchangerate.host/terms
- https://exchangerate.host/permitted-prohibited-use
- https://fred.stlouisfed.org/docs/api/terms_of_use.html

株:

- https://finnhub.io/pricing
- https://finnhub.io/pricing-crypto-api
- https://finnhub.io/terms-of-service
- https://www.alphavantage.co/support/
- https://www.alphavantage.co/terms_of_service/
- https://www.alphavantage.co/premium/
- https://www.alphavantage.co/realtime_data_policy/
- https://www.alphavantage.co/documentation/
- https://twelvedata.com/pricing.md
- https://twelvedata.com/stocks/
- https://twelvedata.com/terms
- https://support.twelvedata.com/en/articles/5332349-commercial-and-personal-usage
- https://stooq.com/terms.html
- https://stooq.com/db/h/
- https://jpx-jquants.com/ja
- https://jpx-jquants.com/ja/help/usage
- https://jpx-jquants.com/ja/spec/data-spec
- https://jpx-jquants.com/ja/termsofservice
- https://www.jpx.co.jp/markets/other-data-services/j-quants-api/index.html
- https://legal.yahoo.com/us/en/yahoo/terms/otos/index.html
- https://massive.com/stocks
- https://massive.com/legal/market-data-terms-of-service
- https://polygon.io/legal/market-data-terms-of-service

暗号:

- https://www.coingecko.com/en/api/pricing
- https://www.coingecko.com/en/api_terms
- https://support.coingecko.com/hc/en-us/articles/4538807536665-How-often-does-data-get-updated-or-refreshed
- https://support.coingecko.com/hc/en-us/articles/16760512207257-What-Are-the-Differences-Between-Commercial-and-Custom-Licenses

moomoo / OpenD（2026-10-12）:

- https://www.moomoo.com/jp/support/topic7_477
- https://www.moomoo.com/ja/terms/japan
- https://www.moomooapp.com/terms
- https://openapi.moomoo.com/moomoo-api-doc/jp/intro/intro.html
- https://openapi.moomoo.com/moomoo-api-doc/jp/intro/authority.html
- https://www.moomoo.com/jp/support/topic7_474
- https://www.moomoo.com/jp/learn/python-openapi-guide-for-us-stocks
- https://openapi.moomoo.com/moomoo-api-doc/en/opend/opend-intro.html
- https://openapi.moomoo.com/moomoo-api-doc/en/opend/opend-cmd.html
- https://central.sonatype.com/artifact/com.moomoo.openapi/moomoo-api/10.10.7008
