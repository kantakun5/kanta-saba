# 市場・直接取引・カジノ

更新基準日: 2026-08-08  
優先度: P2

## 1. 目標

- プレイヤー同士が詐欺やitem消失を避けて直接交換できる。
- 固定価格販売と入札型オークションを提供する。
- 経済sinkと娯楽を両立する複数のカジノgameを、共通wallet/ledgerの上へ安全に載せる。
- 株と為替は架空 8 社とドル円・ユーロ円（B-080）。手数料は売買の 0.5% で、半分は国庫、半分は消える。決済はふぐコインのみ。現実の株価フィードは使わない。旧素描の「現実市場・非課税」（D-039 / D-038）はこの採用で上書き。

## 2. 共通原則

- 全通貨移動は`FuguCore.jar`内のCurrency Coreを通し、`FuguEconomyGovernor.jar`はCoreのversion付きservice APIから同じpostingを政策・分析に使う。
- 金融postingとitem/permission等の受取権はCore内Operation Coordinatorが同じFugu DB transactionで確定する。物理inventoryへの引き渡しはcommit後のclaimとする。
- 取引・auction・casino・直接取引の各operationはD-016/D-017どおりCore共通admission gateを通り、仮受理時の`control_epoch`をqueue commandへ伝播してoperation/control行のCOMMIT後だけdurable受付とする。settlement、payout、refund、escrow確定のcommit直前にCoreが現行epochを再検証し、maintenance fenceを跨いだ旧attemptは自動settle/自動refundせず`operation_status=UNKNOWN/QUARANTINED`へ隔離してreconciliationへ送る。
- QuickShop、Auction、Casino、直接取引等は製品・機能別の薄いBridge JARからCoreへ一方向に依存する。Bridgeは対応Core API versionを検証し、Fugu DBへ直接read/writeしない。Coreは各製品APIを参照しない。
- quote、stake、bid、price、fee、tax、payout、refundはD-018の`currency_id` + positive `amount_minor`で表し、quote ID/expiry、amount/display metadata/policy versionをcommit前に明示する。外部requestにsigned deltaやfloating amount/rateを受けない。
- operationのpostingはcurrencyごとにsigned `delta_minor`合計0とし、house、escrow、treasury、burn、SOURCE/SINK/residualも明示account legにする。異なるcurrencyを相殺しない。
- GUI close、logout、restart、同時操作を通常経路として設計する。
- 賭博要素は身内serverのルールと参加者の合意を前提にし、現実通貨・換金性を持たせない。

## 3. 直接取引（I-050 / D-040）

### 開始（D-040）

- **コマンドで相手プレイヤーを指定**する（例: `/trade <player>`）
- **距離制限なし**（同一サーバー内なら遠距離・別座標でも可）
- world制限は初期なし（必要なら後で政策追加）

### 安全取引GUI

両者が次をescrowへ置く。
- item stacks
- currency amount（ふぐコイン）
- **混在可**（最初から）

flow:
1. AがBをコマンド指定してrequest
2. 双方がitem/currencyを提示
3. どちらかが内容を変更したら双方のconfirmを解除
4. 双方が1回目confirm
5. **最終確認window 3秒**（D-050）
6. 双方がfinal confirm
7. escrowをatomicに近い順序でsettle
8. 失敗時は共通DeliveryServiceのmailbox/元の残高へ返却

### validation

- quest、**内容入りbag**、禁止custom item（空bagは可・D-036）。bagに **soulboundは付けない**（D-050）
- item PDC/component全体をsnapshot/hash
- shulker等のnested inventory
- durability、enchant、affix、custom name
- currency registry、positive canonical `amount_minor`、request/leg/operation/hold上限、残高、Vault round-trip安全帯
- idempotency key再送時のcurrency/amount/counterparty/quote ID等のcanonical payload hash一致
- **combat中も取引可**（D-050）。距離制限なしはD-040どおり

itemをGUI上のcopy表示だけにせず、取引中は実inventoryからescrowへ移す。client表示と実itemがずれないようfinal直前にhashを再検証する。取引税は **2%**（D-050）。

## 4. QuickShop-Hikariとチェストshop

QuickShop-Hikariの看板、チェスト、店舗作成、価格設定のUXは残し、標準の決済・item受渡しを金融上の正本にしない。`FuguQuickShopBridge.jar`が決済前の売買要求を捕捉し、店舗を排他lockしてCoreのversion付きOperation service APIへ渡す。

flow:
1. 安定したshop ID、buyer/seller、item/quantity、`currency_id`、unit/total `amount_minor`、quote ID/expiry/version、tax policy version、在庫fingerprintを取得
2. bounded `BigInteger`でquantity × priceを再計算し`longValueExact`後、buyer資金をhold
3. 店舗在庫を再検証し、対象itemを隔離
4. operation全体のtax baseへ税を一度だけ`FLOOR`し、capture、seller credit、tax/burn/treasury posting、buyer entitlementを同じFugu DB transactionでcommit
5. commit後にDeliveryServiceが即時claimを試み、満杯・offline時はmailboxへ保持
6. 再起動時はoperationと在庫の変更前/後fingerprintを照合し、判定不能なら店舗を凍結してmanual review

採用には、標準決済前のcancel/置換hook、安定shop ID、排他lock、在庫前後状態取得、標準入出金・税の二重実行防止が必要である。QuickShop自身のtransaction rollbackは通常例外への補助防御として評価するが、Fuguの永続operationに代えない。公開APIで満たせない場合は内部実装へ依存せず、同等の看板・チェストshopを自作する。

## 5. オークション（I-050 / D-040）

### UX（D-040）: 告知 → 参加登録 → チャット入札

1. **全体チャット**へ「**2分後**にオークション開始」を告知（click可能な **参加ボタン** 付き）
2. 開始までに参加ボタンを押したplayerだけが入札資格を持つ
3. 開始後、参加者がチャットに **数値だけ**（入札額）を打ち込むと入札として扱う
4. 非参加者の数字チャットは通常チャット（入札にしない）
5. 参加中の純粋な数値行は入札に消費し、通常チャットへ流さない／または薄くシステム表示（spam対策は後詰め）

BIN（即決）listingsは別GUI経路として残してよいが、**timed bidの主UXは上記チャット入札**とする。

### 候補製品

- AuctionHousePlugin 1.5.1: BIN、bid、税、GUI、26.2表記。第一試験候補（チャット入札はFugu側で被せる／不足なら自作）
- Lost-Auction 1.2.2: 検索、履歴、BIN、bid、MIT表記。比較候補

標準決済前hook・安定listing ID・escrow照会が取れない場合は上流連携・合法fork・自作を検討する。

### listing type

- timed bid（チャット入札・D-040）
- fixed price/BIN（GUI、併存可）
- partial stack sale（後段）

### auction escrow

- 出品itemは即時escrowへ移す
- bid金額はholdする。outbid時はidempotentに返金
- 同時bidはDB lock/versionで直列化
- 終了時はwinner、seller、tax、item deliveryを同じsettlementへ束ねる
- seller/winner offlineでも共通DeliveryServiceのmailbox/残高へ確実に届く
- 内容入りbagは出品不可（D-036）

### edge cases（D-040 / D-055）

- 終了直前bidによる延長: 終了 **10秒以内**の有効入札で **+15秒**（連続可。身内向けに **上限なし**）
- server停止中に期限到達
- 告知〜開始の2分窓でlogoutした参加者: **参加ボタン押済なら資格維持**（再ログイン可・D-055）
- 開始後切断: **入札hold維持**。戻って続き可
- item/pluginが更新で読めなくなる
- seller ban/delete
- winner残高が外部で減る（hold前提で回避）
- DB timeout後のstatus/control context照合。blind retryせず、成否不明・旧epochは`operation_status=UNKNOWN/QUARANTINED`へ隔離
- 自己入札、altを使う価格操作、wash trade
- チャット数値: **正の整数ふぐコインのみ**。小数・カンマ・記号・Unicode数字は拒否（canonical minorへ）
- anti-spam: 同一player **0.5秒**以内の再入札は無視

bidは事前holdを推奨し、終了時に残高不足となる設計を避ける。取引税は **2%**（D-050）。

### 製品方針（D-055）

- **第一試験**: AuctionHousePlugin（BIN等GUI）
- チャット入札UX（2分告知＋参加＋数値）は **Fugu要件として必須**。製品が足りなければBridge被せ／Lost-Auction比較／自作

## 6. Market data

market/auctionの税率はbasis points（必要時ppm）、価格倍率はbounded rationalとし、free-form `double` rateを禁止する。税は分割購入のlineごとではなくoperation全体のtax baseへ原則一度だけ`FLOOR`する。burn/treasury等へ分ける場合はfloor後のlargest remainder順、同率はstable leg IDで決め、commit前に配分合計が元totalと一致することを検証する。0 minorの派生tax/fee legは作らない。

- listing価格と実約定価格を分離
- item identityをmaterialだけで集約しない
- buyer/seller、volume、price、tax、durationを台帳へ記録
- 自己売買、短時間循環、少額spamをPrice Oracleから除外
- public historyに個人情報を出しすぎない

## 7. Casino Core

個別game pluginが直接Vaultを操作する構成を避け、可能なら共通adapterへ接続する。

### 共通session

- session ID / idempotency key
- game ID/version
- player UUID
- `currency_id`、`stake_minor`、`tax_minor`（カジノは原則0・D-038）、`fee_minor`（positive canonical magnitude）
- amount contract/display metadata/policy/odds version、quote ID/expiry
- server-side result/seed commitment（必要な場合）
- `payout_minor`と明示house/SOURCE/SINK/treasury/residual posting
- immutable operation evidence: stakeがdurably COMMITされた場合だけ`stake_operation_id`、resolution確定時だけ`result_evidence_id`と`result_evidence_hash`、payout/refund/reconciliation実行時だけ`payout_operation_id`/`refund_operation_id`/`reconciliation_operation_id`。各operation参照はidempotency payload、posting、`operation_status`、`deployment_id`、`control_epoch`と、result参照はserver-side result/seed commitmentと照合する
- D-019 `casino_wager_status` v1: `QUOTED`/`STAKED`/`RESOLVED`/`PAID`/`REFUNDED`/`CANCELLED`/`EXPIRED`/`MANUAL_REVIEW`。sole owner/writerは`FuguCore.jar` Casino Wager Coordinatorで、Casino Bridge/game pluginはproposal/read-only
- timestamps

`casino_wager_status` v1の許可遷移はcreate→`QUOTED`、`QUOTED`→`STAKED`/`CANCELLED`/`EXPIRED`/`MANUAL_REVIEW`、`STAKED`→`RESOLVED`/`REFUNDED`/`MANUAL_REVIEW`、`RESOLVED`→`PAID`/`REFUNDED`/`MANUAL_REVIEW`とする。`PAID`/`REFUNDED`/`CANCELLED`/`EXPIRED`はterminal、`MANUAL_REVIEW`は通常automation上terminalである。`QUOTED`から`CANCELLED`/`EXPIRED`への直接遷移は、前者をpersisted quote expiry前の明示取消、後者をexpiry到達後に限定し、Core operation journal、wager/session idempotency key、全postingを同じD-017 writer transactionで照合してdurable stake不存在をauthoritatively確定し、未解決のCOMMIT unknownまたは`operation_status=UNKNOWN/QUARANTINED`がない場合だけ許可する。この直接遷移には`reconciliation_operation_id`を要求しない。証拠が欠落・照会不能・矛盾・unknownなら`MANUAL_REVIEW`へ移す。typed reconciliationだけが`MANUAL_REVIEW`を動かせるが、status選択を証拠の代用にしてはならない。`MANUAL_REVIEW`から`CANCELLED`/`EXPIRED`へ収束する場合は、同じno-stake proofを参照するimmutable `reconciliation_operation_id`と同じ取消-vs-expiry ruleを必須とする。stake proofの単なる欠落・照会不能・矛盾・COMMIT成否不明をstake不存在と扱わず`MANUAL_REVIEW`に留め、`PAID`/`REFUNDED`は禁止する。durable stakeがある場合も、`PAID`には`result_evidence_id`、`result_evidence_hash`と`payout_operation_id`または対応payout postingを持つ`reconciliation_operation_id`、`REFUNDED`には`refund_operation_id`または対応refund postingを持つ`reconciliation_operation_id`のimmutable proofを要求し、参照operationのpayload/posting/status/control contextが整合しない、またはCOMMIT成否不明なら`MANUAL_REVIEW`に留め、中間状態へ戻して通常automationを再開しない。Core `operation_status`/`claim_status`とは別namespaceであり、stake/payout/refundの金融commitは対応operationを参照する。未知namespace/value/version、lowercase/case coercion、wrong namespaceを拒否し、Bridgeがstatusを直接writeしない。

### 公正性

- server CSPRNGを使う
- clientの見た目/timingで結果を決めない
- RTP、各結果の確率、house edgeは上限付きrational numerator/denominatorで設定・検査し、free-form `double`を使わない
- payoutはbounded `BigInteger`中間値から明示rounding ruleでminor unitへ変換し`longValueExact`する。payout/tax/fee/operation total上限を超えたsessionを開始しない
- config変更時はgame/odds/policy versionを更新
- 抽選後にresultを書き換えない
- 管理者が個別playerの勝敗を操作できる裏口を作らない

必要ならcommit-reveal方式を将来検討するが、秘密seed管理と検証UIを伴う。単に`Math.random`やtimestamp seedを使わない。

## 8. 種目（I-051 / D-041）

### MVP（D-041）

1. **ブラックジャック**（dealer rule・shoe／デッキ監査・server先行結果）
2. **PvPコイントス**（player対player wager。双方stake escrow → server CSPRNG → settle）

### ブラックジャック規則（D-054）

- デッキ: **6デッキ** shoe。切札 **約75%** でシャッフル
- dealer: **17でスタンド**（**soft 17もスタンド**）
- blackjack配当: **3:2**
- ダブル: **最初の2枚のみ**、合計制限なし
- スプリット: **同じランクのみ・1回まで**。Aスプリット後は1枚のみ・再スプリットなし
- サレンダー: **なし**
- 保険: **あり**（2:1）
- サイドベット: **なし**（MVP）
- 勝ち 1:1、BJ 3:2、押し返還、負け没収
- dealer／house profit → **treasury**（税legではない）
- 基本戦略想定のRTP目安 **約99.0〜99.5%**（house edge 約0.5〜1%）。正確な有理数表は実装時に固定し`/casino odds blackjack`で公開
- 結果は **server先行**（CSPRNG）。clientは演出のみ

### 後段候補

- roulette / slot / crash
- LotterySix 等の既存製品試験
- horse/pig race観戦型
- weekly jackpot

演出・建築・spectatorは種目を面白くする補助。MVPは上記2種に絞る。

### ステーク上限（D-041）

- **プレイヤー向けの1回／時間／日stake上限は設けない**
- 技術的なamount overflow／Core安全ceiling（D-018）だけは残す（残高以上は当然不可）

### 経済（D-041＋D-038／D-050）

- **非課税**（税legなし）
- house edge / RTPは種目ごとにrationalで設定し`/casino odds`で公開（**BJはD-054**）
- BJのhouse profitは **treasury** 寄せ（税のburn/treasury splitとは別）
- **PvPコイントス手数料: 0%**（D-050）
- **self-exclusionなし**（D-049）

## 8.1 株・FX（I-052 / D-038 / D-039 / D-045 / D-051）

2026-10-12 採用（B-080。B-083 でノイズと利益上限と値幅停止を調整）: 銘柄は架空 8 社（ふぐ水産、さくら鉄道、ねおん電機、もち農場、やま鉱山、つき醸造、かぜ運輸、ほし観測）と、ドル円・ユーロ円。現実の株価フィードは使わない。手数料は売買の 0.5% で、半分は国庫、半分は消える。下の「現実市場を主にする」「米国株の初期リスト」「非課税」は旧素描で、この採用が上書きする。

- リアルタイム株取引とFXを市場機能として載せる
- **初期から導入する**（後段飛ばしにしない・D-051）
- 価格源（採用）: ドル円は日本銀行、ユーロ円は ECB。株は架空 8 社。現実株のフィードは使わない（D-039 の「架空を主にしない」は上書き）
- 全約定はGovernor / Coreの明示operation（FXは明示conversion）。決済は **ふぐコインのみ**（現実換金禁止）
- **税 leg は付けない**。売買の 0.5% は手数料で、半分は国庫、半分は消える（D-038 の「非課税」は行き先が決まる前の素描）
- Paper外 **MarketFeedWorker** が取得。Coreは確定quoteだけを正とする

### provider・手数料（D-051・案A）

- 月額 **~$100級の低遅延有料は採用しない**
- **無料〜安めフィード**を第一とする（候補: **Finnhub** 第一試験、不適合時 **Alpha Vantage** 等）
- 遅延前提で運用し、成行は表示値で確定せず **次の確定quoteでfill**（D-045）
- 受付〜fillに **ランダム待ち 0〜2秒**（任意・config）
- **broker手数料: 0.5%**（税ではない。半分は国庫、半分は消える）
- 利用規約・再配布・ゲーム内利用可否を導入前に確認。不可なら別providerへ切替

### 銘柄・ペア（D-045 / D-051）

- 取扱いは **configのallowlist**（株・FXペアとも）
- **後から追加・削除・休止できる**
- **取扱い（採用）**: 株は架空 8 社。為替は `USDJPY` と `EURJPY`。旧素描の `AAPL` / `MSFT` / `NVDA` / `TSLA` / `7203.T` と `EURUSD` は使わない
- 削除／休止中は新規注文不可。既存保有は売却のみ可などpolicyで明示

### 遅延とずる対策（D-045）

問題: 表示が遅延だと、現実の速報を見ている人が「まだ古い安値／高値」でゲーム内約定できて不公平になる。

方針:
1. 有料低遅延は予算外のため、**案Aフィード＋次quote fill**で公平性を担保する（D-051）
2. GUIの価格は **参考表示** と明記
3. **成行は「注文受付時点の表示値」では約定しない**。受付後、**次に届いた確定quote** でfill
4. 必要なら受付〜fillに **短いランダム待ち（0〜2秒）** を足す
5. フィード停止・異常・古いすぎるquoteでは **新規取引停止**
6. 全playerは同じfeed／同じ規則

空売りは初期なし。保有上限はconfig（緩め可）。時間外・休場は新規ストップ（最終確定値の表示は可）。

## 9. 責任ある利用と経済policy

- **stakeの回数・金額のプレイヤー向け上限は設けない**（D-041）。Coreの技術ceilingと残高チェックのみ
- player向けのstake上限・self-exclusion期間設定は設けない（D-041／D-049）。残高不足と技術ceilingのみ。
- 連続loss時の追い課金を促すUIを避ける
- 未成年を含む身内serverである可能性を踏まえ、現実通貨購入tokenや換金を禁止
- payout source、tax、house profitを台帳で分離
- **カジノは非課税**（D-038）。株と為替の 0.5% は税ではなく手数料で、半分は国庫、半分は消える。AH/直接取引の取引税とは別
- house profit／任意手数料のtreasury配分（カジノ税ではない）
- AIが個人の賭博傾向を使って還元率を変えない
- MVP種目はブラックジャックとPvPコイントス（D-041）

## 10. command・permission案

permissionとGUIは到達性だけを制御し、D-019のFugu authorizationには使わない。市場/カジノの管理操作はhuman identityを保持するauthenticated typed admin APIからCoreへ渡し、OP、wildcard、raw console、RCON、Discord role、client Mod/GUI confirmationによる迂回を拒否する。redacted audit参照はR0、safe-side停止はR1、確定状態に基づく上限内pending再開はR2 + step-up、escrow強制解放またはposting/deliveryを伴うquarantine解決、高価値entitlement修正、limit緩和はR3 + 独立human 2名双方のstep-up dual approval必須とする。高価値/不可逆配布やescrow解放をtime-lock eligibleにしない。

| Command | 説明 | Permission |
|---|---|---|
| `/trade <player>` | 相手指定の直接取引（距離制限なし） | `fugu.trade.use` |
| `/trade mailbox` | 返却/受取 | `fugu.trade.use` |
| `/ah` | オークションGUI（BIN等） | 製品既存permission |
| `/auction` | 進行中auctionの状況・参加 | `fugu.auction.use` |
| `/casino` | casino lobby | `fugu.casino.use` |
| `/casino odds [game]` | 確率/RTP／ハウスエッジ表示 | `fugu.casino.odds` |
| `/market audit <id>` | settlement監査 | `fugu.market.audit` |

## 11. MVP

1. QuickShop 6.2.0.11+の決済前hook・shop ID・lock・在庫API spike
2. `FuguQuickShopBridge.jar`による1種類のチェストshop売買とfault injection。API不適合なら自作shopへ切り替え
3. 直接取引GUIとescrow
4. AuctionHousePlugin/Lost-Auctionを複製環境で比較
5. Auction/Casino等の薄いBridge JAR、Core service API経由のlisting/settlement記録
6. **ブラックジャック**と**PvPコイントス**（D-041）
7. 共通stake/payout/refund adapter（カジノ税legなし）
8. probability/RTP validator、session audit、`/casino odds`

## 12. 受け入れ条件

- QuickShop bridge経由の購入でbuyer debit、seller credit、tax、item entitlementが1つのoperationとして残り、標準決済と二重実行されない。
- QuickShop売買の各side effect直前/直後に強制停止しても、再起動時に在庫fingerprintとoperationを照合でき、曖昧な店舗は自動再実行せず凍結される。
- 双方がconfirm後に内容変更するとconfirmが解除される。
- nested/custom itemをすり替えられない。
- logout/restart/DB timeout後にescrowが消えず、二重返却されない。
- 同時bidは一人だけ成功し、outbid金が確実に返る。
- server offline中に終了したauctionを再起動後は現行epochで照合して1回だけsettleし、maintenance fenceを跨いだ曖昧なsettlementは自動実行せず隔離する。
- casinoのstake成功後にplugin停止してもresolveまたは返金でき、epoch不一致・成否不明時は自動再実行せず`operation_status=UNKNOWN/QUARANTINED`へ移す。
- `casino_wager_status`をexact namespace + v1 + canonical uppercase valueでserializeし、`CANCELLED`/`EXPIRED`を含むexhaustive set、owner以外のwrite、全禁止transition、terminal後の再settle、unknown value/version、case coercion、operation/claim namespaceへの混入を検証する。`QUOTED`→`REFUNDED`と、durable stake proofなしのquote-stage `MANUAL_REVIEW`→`PAID`/`REFUNDED`を拒否し、stake/result/payout/refund/reconciliation evidenceの欠落・mismatch・COMMIT unknownではreviewに留まり、evidence整合時だけtyped reconciliationできる。expiry前の明示取消だけが`CANCELLED`、expiry到達後だけが`EXPIRED`となること、`QUOTED`からの直接遷移はCore journal/idempotency key/全postingと一致するauthoritative no-stake proofを必須とするが`reconciliation_operation_id`を要求せず、`MANUAL_REVIEW`からの収束では同じno-stake proofを参照するimmutable `reconciliation_operation_id`が必須であること、stake proof欠落・照会不能・COMMIT unknown・`operation_status=UNKNOWN/QUARANTINED`をno-stakeと誤認してterminal化せず、欠落・mismatch・unknown時は`MANUAL_REVIEW`に留まることも検証する。
- result animationをclient改造してもpayoutが変わらない。
- 負stake、zero/`-0`、上限超過、NaN/Infinity、sub-minor、小数/scientific notation、先頭`+`、comma/空白/Unicode数字を拒否する。
- RTP/odds/rateのbounded rational、quantity×price/payoutのexact arithmetic、limit±1を管理commandと共有golden vectorで検証できる。
- 税/fee splitのlargest remainderとstable leg ID tie-breakが決定論的で、配分合計が元totalと一致する。
- 市場/カジノの全通貨移動が`currency_id`、amount/policy/quote version、reason付き台帳に残り、currencyごとにbalanceする。
- QuickShop/Auction/Casino等の任意Bridgeを停止しても、Core内の残高、immutable posting、escrow entitlement/mailboxが維持され、停止中の要求を復旧後に自動再実行しない。
- escrow release/quarantine resolution等の管理操作がD-019のtyped request、risk tier、scope、step-up/dual approval、監査を通り、raw console/OP/wildcard/RCON/直接DB更新では実行できない。

## 13. 未決事項

- 採用auction製品（チャット入札UXはD-040でFugu側要件）
- カジノ: MVPはBJ＋PvPコイントス。BJ規則は **D-054**。コイントス手数料0%・self-exclusionなしはD-049/050
- house／技術ceiling以外の安全数値
- 株・FX: **架空 8 社 + ドル円・ユーロ円**（B-080）。手数料 0.5% は半分国庫・半分消滅。現実株フィードは使わない。旧素描の現実市場・非課税・米国リストは上書き
- オークション参加者が告知〜開始の2分で切断した時の資格、チャット数値の正規化細部
- ガチャticketのUncommon以上の供給率・協力ドロップ（Common店価格`100`・日次`5`と流通方針はD-026で決定済み）
- 直接取引の距離制限・開始方法はD-040で決定済み（コマンド指定・距離なし・混在可）
