# Economy Governor

更新基準日: 2026-08-01  
優先度: P0

## 1. 目的

`FuguCore.jar`内の`CurrencyCore`を基軸通貨の唯一のprovider兼台帳正本とし、職業、村人、サーバーショップ、プレイヤー市場、報酬、ガチャ、カジノの通貨移動を同じposting modelで確定・観測・制御できる基盤を作る。既存Vault pluginは、readまたはD-017の非同期commit後応答に適合するwriteだけを`VaultUnlocked`と`FuguVaultBridge.jar`経由でCoreへ接続し、main thread同期writeは製品別Bridgeで安全に非同期化できる場合だけ採用する。

`FuguEconomyGovernor.jar`は薄いBridge/機能JARであり、Coreとは別の会計台帳を持たず、version付きservice APIから確定postingを参照して理由分類、税、価格、政策、分析を担当する。Fugu DBへ直接接続・writeせず、CoreもJobs、QuickShop等の製品APIやGovernor実装を参照しない。AIは経済を直接操作する管理者ではなく、匿名化集計から変更案を提出するread-only analystとする。適用可否は決定論的ruleとD-019のrisk tierに応じたhuman step-up/dual approvalで決める。

## 2. 解決する問題

- Jobs等の報酬が無から通貨を生み、source超過でインフレする。
- 職業ごとの時給差、プレイスタイル差、既存資産によって格差が拡大する。
- 村人のエメラルド取引が仮想通貨経済から独立し、裁定経路になる。
- サーバーショップ、村人、オークションに異なる価格が付き、無限売買が生じる。
- Vault互換APIだけでは残高変更の理由、相手、source/sink/transferを包括的に取得できない。
- AIへ直接API/console権限を与えると、誤提案やprompt injectionが即座に経済破壊へつながる。

## 3. 用語と会計分類

### transaction class

- `SOURCE`: システムが新しい通貨を発行する
  - Jobs報酬、管理ショップの買取、ログイン通貨報酬、管理者mint
- `SINK`: 通貨が流通から消える
  - 管理ショップでの購入、burnされる税、ガチャ代、修理費
- `TRANSFER`: 既存通貨が所有者間を移動する
  - プレイヤー送金、オークション代金、国庫へ移す税、escrow口座への一時移動
- `ADJUSTMENT`: 移行、補正、rollback、reconcile

`ESCROW`は通貨生成量を表す分類ではなく、settlementまで資金を保持する口座とoperation stateとして扱う。税を国庫口座へ移すだけならsinkではなくtransferである。インフレ抑制を目的にする場合、国庫支出とburnを分けて計測する。

### Canonical amountと通貨registry（D-018）

- canonical amountはJava signed 64-bit `long`、SQLite `STRICT` tableの`INTEGER`とし、canonical列への`REAL`/TEXT混入を拒否する。単位は`currency_id`固有のminor unitで、基軸通貨は`scale=2`（1 major = 100 minor）とする。
- `currency_id`、scale、minor unitの意味、`amount_contract_version`は作成後不変で、廃止IDを再利用しない。scale変更は新しい`currency_id`を作り、明示conversion operationで移す。過去postingの`UPDATE`や新scaleでの再解釈を禁止する。
- 表示名、symbol、安全上限等はversion付きdisplay metadata/policyとして変更できる。operationには適用した`amount_contract_version`、display metadata version、policy versionを記録し、履歴の意味を再現可能にする。
- 全Moneyに`currency_id`を必須とする。Java DTOは`currency_id` + `long amount_minor`、JSONはASCII canonical decimal integer string、binary protocolはsigned int64または同じcanonical integer stringとする。DB/API/JSON/protocolのcanonical amountにfloating pointを使わない。
- 外部operation requestの`amount_minor`は正のcanonical integer magnitudeだけを受理する。負数、zero、`-0`、小数表記、scientific notation、先頭`+`、不要な先頭zero、grouping/locale comma、前後/内部空白、Unicode数字、入力長/上限超過を拒否する。signed `delta_minor`はCoreだけがposting生成時に作り、`Long.MIN_VALUE`を入力・演算・永続値の全経路で到達不能にする。
- command/GUI等の人間向けmajor-unit入力だけは、locale非依存のASCII decimalを対象currencyのscaleへ`RoundingMode.UNNECESSARY`で完全変換できる場合に受理し、Bridge/command handlerでinteger minorへ正規化してからCore serviceへ渡す。負数、zero/negative zero、NaN/Infinity、sub-minor、scientific notation、先頭`+`、grouping/locale comma、空白、Unicode数字、過長、上限超過を拒否し、表示用format済み文字列をAPI入力に再利用しない。
- 派生tax/feeが0 minorならzero legを作らず、監査上必要な拒否はpostingではなく別event logへ残す。

### exact arithmeticと集計

- 加算、減算、符号反転は`Math.addExact`、`Math.subtractExact`、`Math.negateExact`を使う。quantity × unit price、rate適用、posting合計、split numerator等は設定上限を適用したbounded `BigInteger`中間値で計算し、`longValueExact`でcanonical amountへ戻す。
- canonical監査にSQLite `TOTAL()`、`REAL` cast、floating aggregateを使わない。SQLite `SUM`は対象件数と各値からsigned 64-bit内と証明できるbounded queryだけに使う。長期/全台帳集計はbounded pageで読み、Java `BigInteger`へ加算する。
- unexpected overflow、currencyごとの不均衡、canonical列への`REAL`混入、scale/contract metadata不一致はledger invariant violationである。operationをrollbackし、共通admissionを閉じ、D-017/D-011のfail-closed・maintenance経路へ移す。clamp、wrap、近似値で継続しない。

## 4. Canonical Ledger（残高・金融履歴の正本）

`CurrencyCore`のimmutable postingを残高・金融履歴の唯一の正本とする。現在残高はpostingから再構築可能なprojectionであり、検索速度のため残高行を保存する場合もpostingと同じDB transactionで更新する。不一致時は外部pluginの値へ合わせず、postingからprojectionを再構築する。

管理者の増減・移行・補正もCoreのversion付きadjustment service APIを通し、直接DB更新を禁止する。`FuguEconomyGovernor.jar`は同じpostingを参照して分類・政策を管理し、別の監査台帳や残高を二重に保持しない。Fugu DBのschema、write、migration、maintenance、recoveryは`FuguCore.jar`だけが所有する。

### 会計model

確定会計は単一actor/counterparty行ではなく、1 operationに複数のimmutable postingを持つbalanced modelを必須とする。各posting legは`currency_id`とCore生成のsigned `delta_minor`を持ち、operation内でcurrencyごとにdelta合計を厳密に0にする。異なるcurrency間の差額で相殺しない。例: buyer debit、seller credit、tax burn、treasury credit、escrow移動を別legとして同じcorrelationへ束ねる。SOURCE/SINKにも発行元・焼却先の明示system account legを置き、黙示的mint/burnを禁止する。`ESCROW`はSOURCE/SINK/TRANSFERと同列の通貨生成分類ではなく、escrow accountへのTRANSFERとoperation stateで表現する。

`tax_minor`、`fee_minor`、gross/net等はpostingから再計算できる派生summaryであり、会計正本にしない。balance projection/cacheもpostingと同じDB transactionで更新・検証する派生値とし、独立更新やclampを禁止する。

mutableなsaga/operation stateと、確定後に変更しないpostingを分離する。item取引の金融commitは、物理inventory投入ではなく冪等な`DeliveryService` entitlementがdurableかつclaim可能になった時点とし、offline・満杯時の受取は後続claimとして扱う。

### 必須field

- `transaction_id`: UUID等の一意ID
- `idempotency_key`: 外部操作単位の一意key
- `deployment_id`: admission時にCoreが採用していたserver BOM/control契約
- `control_epoch`: admission時の単調増加fencing token。child task、entitlement、claim attemptへ伝播する
- `occurred_at`
- `currency_id`
- `class`: source/sink/transfer/adjustment
- `reason_code`: jobs_pay、villager_buy、auction_settle等
- `actor_account_id`
- `counterparty_account_id`
- 外部request/summaryの`amount_minor`（正のmagnitude）
- posting legの`delta_minor`（Core生成signed value）
- `amount_contract_version` / display metadata version
- `balance_before_minor` / `balance_after_minor`（projectionとして取得可能な場合）
- `origin_plugin` / `origin_version`
- `item_key` / `quantity`（商品取引時）
- `tax_minor`
- `policy_version`
- D-019 `operation_status` v1: `REQUESTED`/`HELD`/`PENDING`/`COMMITTED`/`RELEASED`/`REJECTED`/`UNKNOWN`/`QUARANTINED`。sole owner/writerは`FuguCore.jar` Operation Coordinator
- D-019 `claim_status` v1: `CLAIMING`/`PENDING_RETRY`/`DELIVERED`/`CLAIMED`/`UNKNOWN`/`QUARANTINED`（claim段階を持つoperationのみ）。sole owner/writerは`FuguCore.jar` Entitlement/Delivery Core
- `correlation_id`: 元操作、反対posting、claim attemptを束ねる
- `metadata`: allowlistされた小さな構造化fieldのみ

player名、item lore全文、chat、IP、任意plugin objectをmetadataへ保存しない。

### 不変条件

- 同じ`idempotency_key`を再処理しても残高・受取権を二度変更しない。再送時はcurrency、amount、counterparty、quote ID等のcanonical payload hashが初回と完全一致する場合だけ初回結果を返し、同じkeyでpayloadが異なる要求を拒否する。
- committed postingを更新・削除・再解釈せず、訂正は同じamount contractに基づく反対postingのadjustment/compensationで行う。
- transferのdebit/credit、税、treasury、escrow、SOURCE/SINK system account legを同じoperationとDB transactionへ束ね、currencyごとの`delta_minor`合計を0にする。異なるcurrencyを相殺しない。
- 金融postingと非通貨entitlementを伴う操作は`OperationCoordinator`だけがcommitし、同じFugu DB transactionで確定する。
- 全operationはCore共通admission gateで仮受理時の`deployment_id` / `control_epoch`をqueue commandへ伝播し、operation/control行のCOMMIT後だけdurable受付とする。金融posting、hold、entitlement、claim state等のcommit直前にCoreのwriter fence内で現行契約との一致を再検証する。旧epochはcommitせず、Bridgeやbackground taskによる現行epochへの付け替えretryを禁止する。
- 実inventoryへの投入はcommit後のclaimであり、金融commitの一部にしない。claimも同じcontrol contextを伝播し、maintenance fenceを跨いだ旧attemptや物理side effect不明は自動再開せず`claim_status=UNKNOWN/QUARANTINED`へ分類する。

### 状態機械

図中のstateはD-019のclosed namespaced enum v1に対応する。`operation_status`と`claim_status`は別namespaceであり、Bridge/workerは書けず、同名tokenでも跨いで比較・deserializeしない。図は主要flowを示し、exhaustive value/transition/terminal contractはD-019のNormative state namespace表を正本とする。未知namespace/value/version、case mismatch/coercion、裸の`Pending`はfail-closedで拒否する。

```mermaid
stateDiagram-v2
    state "operation_status=REQUESTED" as Requested
    state "operation_status=REJECTED" as Rejected
    state "operation_status=HELD" as Held
    state "operation_status=COMMITTED" as Committed
    state "operation_status=RELEASED" as Released
    state "claim_status=CLAIMING" as Claiming
    state "claim_status=DELIVERED" as Delivered
    state "claim_status=CLAIMED" as Claimed
    state "claim_status=PENDING_RETRY" as PendingRetry
    state "claim_status=UNKNOWN" as ClaimUnknown
    state "claim_status=QUARANTINED" as ClaimQuarantined
    [*] --> Requested
    Requested --> Rejected: validation_failed
    Requested --> Held: funds_held
    Held --> Committed: postings_and_entitlement_committed
    Held --> Released: cancelled_before_commit
    Committed --> Claiming: claim_started
    Claiming --> Delivered: side_effect_and_receipt_saved
    Delivered --> Claimed: receipt_verified_and_removed
    Claiming --> PendingRetry: classified_retryable_same_epoch
    PendingRetry --> Claiming: explicit_retry_same_epoch
    Claiming --> ClaimUnknown: side_effect_response_unknown
    PendingRetry --> ClaimQuarantined: control_epoch_changed
    ClaimUnknown --> ClaimQuarantined: reconciliation_required
    Claiming --> ClaimQuarantined: state_or_receipt_ambiguous
    Released --> [*]
    Rejected --> [*]
    Claimed --> [*]
```

Currency-only operationはentitlement/claim段階を持たず`operation_status=COMMITTED`で完了する。item/permission等を伴うoperationの業務commit pointは、postingとclaim可能なentitlementが同じtransactionで確定した時点である。`claim_status=PENDING_RETRY`からのretryは同じ現行epochで安全が確認できる一時失敗だけを明示的に行い、maintenance fence後や成否不明の操作を自動再試行しない。durable受付済みで業務commit前のoperationは`operation_status=PENDING`、成否不明のoperationは`operation_status=UNKNOWN`とする。operationの`PENDING`はclaimの`PENDING_RETRY`とは別namespace・別意味であり、裸の`Pending`へ正規化しない。

## 5. Currency Coreと互換adapter

基軸通貨providerは`FuguCore.jar`内の`CurrencyCore`へ統一する。MVPの基軸はD-024により`currency_id=fugu_coin`、表示名`ふぐコイン`、専用symbolなし（表示は`{amount} ふぐコイン`）、新規player初期残高`1000` major = `100000` minor（`reason_code: initial_balance`の明示SOURCE）。`VaultUnlocked`は互換層、`FuguVaultBridge.jar`はCoreのversion付きCurrency service APIへの入口であり、Fugu DBを直接参照しない。EssentialsX Economy、DiamondEconomy等を同時にprovider登録しない。

### Currency Core interface要件

- controller/Coreの一致した`deployment_id` / `control_epoch`と有限heartbeat/leaseから導出するeffective `ACTIVE`、起動世代ごとの新しいepoch、全stateful入口の共通admission
- 仮受理時control contextのqueue伝播、operation/control行COMMIT後のdurable受付、commit直前fence、writer barrier、stale/rollback epoch拒否
- account存在/作成
- current balance projection
- 一意な`operation_id`と`idempotency_key`
- operation status query
- reserve/hold、capture、release
- deposit/withdraw/transfer/adjustment
- affordability checkと並行更新制御
- immutable currency identity（`currency_id`、scale、minor unit、`amount_contract_version`）とversion付きdisplay metadata/policy
- D-018のamount/rate/limit validation、currencyごとのbalanced posting、exact arithmetic
- 明示的なexchange quote/operation。暗黙FXや未知currencyの基軸通貨fallbackは禁止
- offline player操作
- posting購読とhealth/invariant check

### DB実行・結果契約

Currency/Operation serviceのwriteはD-017のsingle-writer bounded queueへ渡し、SQLite `COMMIT`が正常終了した後だけ`operation_status=COMMITTED`または成功を返す。queue投入はdurable acceptanceではなく、`operation_status=PENDING`を返す場合もoperation行と`deployment_id` / `control_epoch`がcommit済みでなければならない。queue full/high-watermarkでは新規課金と商品・権限side effectを同時に拒否し、別memory queueへ移して後で実行しない。

caller timeout、response喪失時はoperation ID/idempotency keyでstatusを照会する。COMMIT outcome不明時はwithdraw/depositを再実行せず共通gateを閉じ、DB復旧後にoperation行、idempotency結果、posting/entitlementを照合する。それでも確定不能な場合だけ監査transactionで`operation_status=UNKNOWN`を永続化し、memory上の推定をdurable分類済みとは扱わない。D-016のcontrol契約採用と業務writeは同じsingle-writer順序で処理し、commit fence検証後からCOMMIT完了までepochを差し替えない。

標準Vaultの同期write APIにはdurableな`operation_status=PENDING`応答がない。Paper main thread上の呼出しでDB Futureを待つ、またはSQLite COMMIT前に楽観的成功を返す実装は禁止する。製品別Bridgeが元eventをcommit前にcancelし、Core operationを非同期実行して結果後に安全なside effectへ進められる場合だけwrite連携を採用する。同期Vault writeしか使えずこの制約を満たせない製品は非対応としてfail-closedにする。cached balance/read値はHUD等の表示最適化に限り、課金可否とwrite成功の根拠には使わない。

### Vault exactness境界と保証

Vaultの`BigDecimal`経路は対象`currency_id`のscaleへ`setScale(scale, RoundingMode.UNNECESSARY)`した後、minor unitへexact変換して`longValueExact`する。legacy `double`入力はfinite、positive、non-negative-zero（`-0.0`でない）ことを確認し、`BigDecimal.valueOf(double)` → `setScale(..., UNNECESSARY)` → exact minor conversion → `longValueExact`の順にする。`new BigDecimal(double)`、epsilon比較、暗黙rounding、近似値のclampは禁止する。

Vaultへ返す残高/結果はcanonical minor → `double` → 上記canonical minorのround-tripが一致する範囲だけを対応する。currencyごとのmax balance/request/operationをその安全帯内に設定し、超過は非対応として拒否する。Vaultのcurrency名はregistryへ明示mapし、未知名やscale不一致を基軸通貨へfallbackしない。これらはD-017の同期write禁止、COMMIT前成功禁止を緩和しない。

通常のVault APIは業務操作のidempotency keyや、QuickShopの売買全体を表すoperation IDを渡さない。そのため保証を分ける。

1. 自作機能は`OperationCoordinator`を使い、operation単位のidempotency、status query、hold/capture、postingとentitlementの同時commitを保証する。
2. 既存Vault pluginの個々の入出金は、呼出し元がD-017の非同期commit後応答契約を満たす場合だけCurrency Core内で原子的にpostingする。同じ業務要求の再実行かは個別Bridgeなしでは判定できず、main thread同期writeしか使えない経路は非対応とする。
3. Jobs、QuickShop、auction、casino等は処理前hookを持つ個別Bridgeで元処理をcancelし、非同期の業務operationをFuguへ渡す。
4. 管理者はFuguのadjustment commandだけを使い、Essentials等の競合経済command/signを無効化する。
5. 起動時にVault providerがFuguであること、posting/projection不変条件、schema versionを検査し、違反時はfail-closedにする。

### QuickShop-Hikari

QuickShopの看板、チェスト、店舗作成、価格設定のUXは維持する。`FuguQuickShopBridge.jar`が標準決済前に売買を捕捉し、shop ID、buyer/seller、item/quantity、quote/taxをCoreのversion付きOperation service APIへ渡す。BridgeはFugu DBへ直接書かず、CoreはQuickShop APIを参照しない。採用には以下を必須とする。

- 標準決済前にcancel/置換できるhook
- restart後も安定したshop ID
- 処理中shopの排他lock
- item/数量/在庫の前後状態取得
- QuickShop標準入出金・税との二重実行防止

APIが不足する場合はQuickShop内部実装へ危険に依存せず、QuickShop風の看板・チェストshopを自作する。物理チェストinventoryとFugu DBは同じtransactionにできないため、operationと在庫fingerprintを先に保存し、再起動時に変更前/後の状態を照合する。どちらとも一致しない場合は店舗を凍結してmanual reviewへ送る。

## 6. 職業収益と調整

### Jobs Reborn接続（D-020）

製品はJobs Reborn `5.2.6.6`（必須: CMILib）。責務分割は次のとおり。

| 所有者 | 内容 |
|---|---|
| Jobs | 職業YAML、action検出、Jobs XP、Jobs points、GUI、daily quest、income limit、schedule boost |
| `FuguJobsBridge.jar` | moneyだけInterceptし、Core `SOURCE` / `reason_code: jobs_pay`へ投稿。税・倍率・soft cap政策はGovernor参照 |
| `FuguCore.jar` | 基軸通貨台帳。Jobs APIを参照しない |
| `FuguEconomyGovernor.jar` | 職業時給metric、累進Jobs所得税、catch-up、policy提案 |

接続方針（JAR `5.2.6.6`調査済み）:

1. **既定hook（D-022）**: `JobsPaymentEvent`で`set(CurrencyType.MONEY, 0D)`し、取得した金額をFuguへ渡す。このeventはasyncのため、Bridgeはmain-thread待機せずCoreの非同期operation APIへ渡す（D-017）。
2. **禁止**: 両eventの`setCancelled(true)`（XP/pointsまで消える）。`Economy.PaymentMethods.Money: false`単独（Bridgeが原生金額を失う）。
3. JobsのVault依存は残すが、money payoutは0にして実質通さない。Vault providerはFuguのみ。Jobs pointsはJobs内完結（D-022）。
4. Jobs側income limitとGovernor累進税の二重抑制は観測上許容しつつ、政策でどちらが最終ネットを決めるかをQ-051と合わせて明示する。
5. ミニオン作業へのJobs報酬は既定無効（`08-MINIONS-BAGS.md`）。CMILib+26.2 smokeは必須gate（D-022）。

### 取得するmetric

- 職業、行動、skill/job level
- boost前、tax前、tax後の支給額
- AFKを除いたactive playtime
- playerごとのgross/net時給
- 職業別P10/P50/P90、人数、観測時間
- 上位playerへの所得集中
- sourceとしての総発行額

平均値だけでは一部の高収益playerに引っ張られるため、中央値と分位点を主に使う。観測者数・時間が少ない職業を自動調整しない。

### 調整可能なpolicy

- job/action別基礎報酬倍率
- 1時間/1日soft capと逓減
- AFK/automation判定時の倍率
- server全体source/sink imbalanceに応じる緩やかなglobal multiplier
- newcomer catch-up bonus
- 高所得者への累進tax

「働くほど稼げる」を維持するため、hard capで収益を0にせず、閾値以降を逓減させる。catch-up bonusは総資産だけでなく、参加日、active time、進行度を併用し、資産を別accountへ移して偽装できないようにする。

## 7. 税と格差（I-042 / D-038）

実装更新（2026-12-06、[B-180](../docs/batches/B-180-TAX-TREASURY-AND-SIGNSHOP-UX.md)）: Jobs の日次累進限界税を `0〜15,000: 0%` / `15,000超〜50,000: 5%` / `50,000超: 10%`（東京 02:00 リセット、最高20%廃止）へ緩和。`/pay`・`/trade`（対面直接取引）は **0% 非課税**、市場系（看板店 現地＆遠隔・フリマ/オークション）は **一律 2%**、株・為替は **0.5%**。国庫は `/tax`・`/treasury` で残高と目標ゲージを見える化し、配当・予算上限付きJobsキャッシュバックブースト・イベント支給・任意焼却・任意自動トリガー（1-C・全モード完全ゼロインフレ）を実装。

### 税種別（D-038）

初期オン:

- **Jobs所得税**: 支給時の軽い累進（低所得はほぼ0）
- **取引税**: player market、auction、直接取引（少額％）

初期オフ / 非課税:

- **カジノ**: **非課税**（stake/payoutともlevyなし）
- **リアルタイム株取引（I-052）**: **非課税**
- **FX（明示通貨交換）**: **非課税**
- **ガチャの通貨課金**: 追加税なし（支払自体がsink）
- **富裕税**: 初期オフ
- **休眠資産税**: 身内のため **採用しない**

### rate・rounding・split契約

税率はbasis points（/10,000）を標準とし、より細かい政策倍率が必要な場合だけppm（/1,000,000）を使う。casino odds、FX等は上限付きrational numerator/denominatorとし、free-form `double` rateをconfig/APIへ入れない。rate versionと適用policy versionをoperationへ保存する。

税は原則としてoperation全体のtax baseへ一度だけ適用し、bounded `BigInteger`で積を求めて`FLOOR`する。lineごとに先に丸めて分割購入で税を回避できる設計にしない。複数宛先へのsplitはfloor後にlargest remainder順で配り、remainder同率はstable leg IDでtie-breakする。commit前に各配分が非負・上限内であり、合計が元totalと一致することを検証する。burn、treasury、residualはいずれも明示posting legにする。

### progressive bracket（D-038 / D-050）

- Jobs最終ネットの主制御は **Governor累進**（Jobs側income limitは保険・二重抑制は観測上許容）
- bracketを超えた部分だけに高率。境界で手取り逆転しない
- soft cap: 日次で伸びを鈍らせても支給ゼロにはしない
- **初期bracket（日次所得・ふぐコイン major、D-050）**:

| 日次所得帯 | 税率（超えた分だけ） |
|---|---|
| 0〜500 | **0%** |
| 500超〜2000 | **5%** |
| 2000超 | **10%** |

### 取引税（D-050）

- AH／直接取引／player market（QuickShop等）: **2%**（tax baseへ一度・FLOOR）
- 行き先はD-038どおり split 約50% burn / 約50% treasury

### tax destination（D-038）

- **split**: 税収の **約50% burn / 約50% treasury**（初期）
- `burn`: 通貨量を減らす
- `treasury`: イベント、公共事業、catch-upへ再分配（不足なのに配らない）
- 国庫支出は新規発行ではなくtreasury transfer

### 安全上限とconfig admission（D-048）

通貨/account種別ごとにmax balance、外部request、1 leg、operation total、hold、tax/fee/payout、leg count、rate、入力文字数の上限を設定する。値はminor integer stringまたは整数rate fieldとして保存し、floating point configを禁止する。

**ふぐコイン（`fugu_coin`）初期値（D-048）** — major単位。minorは×100:

| 項目 | 上限（major） | minor |
|---|---|---|
| player max balance | 50,000,000 | 5,000,000,000 |
| 1 leg / 1 request | 1,000,000 | 100,000,000 |
| 1 operation total | 2,000,000 | 200,000,000 |
| hold | 1,000,000 | 100,000,000 |
| tax/fee/payout 1本 | 1,000,000 | 100,000,000 |
| legs / operation | 32 | — |
| amount入力（minor文字列） | 18桁 | — |

- **player日次SOURCE上限: なし**
- **server日次SOURCE上限: なし**
- 超過は切捨てず **拒否**。configで後から変更可（緩和はadmission再検証）

起動時と`ACTIVE`遷移前に、全既存残高/hold/pending operationが上限内か、上限間の大小関係、最大leg数を掛けたposting合計のoverflow headroom、rate中間値、Vault round-trip安全帯を検証する。違反時は起動/`ACTIVE`を拒否し、既存残高やoperationをclamp・切捨てしない。

### 明示的FX

暗黙の通貨変換、同名currency推測、異なる通貨のposting相殺を禁止する。交換は専用operationとし、source/destinationの`currency_id`と`amount_minor`、quote ID/expiry、上限付きrational rateとversion、明示rounding rule、fee leg、residualの明示account/legを保存する。各通貨はそれぞれのposting集合内でbalanceさせ、conversion後も過去postingのscale/意味を変更しない。

### 観測する格差

- Gini
- P10/P50/P90/P99残高
- 上位1%/10%保有率
- 平均と中央値
- newcomerがmedianへ到達する時間
- 分位別実効税率

身内少人数ではGiniが少人数の1件で大きく動くため、固定目標値だけで自動調整しない。最低4週間または十分なtransaction数のbaselineを作る。

### 公開指標（D-038 / D-050）

- プレイヤー向け: **basket物価** と職業あたりのざっくり時給帯
- 運営向け: Gini、分位、実効税率など詳細
- **初期basket（5品・D-050）**: パン、オーク原木、鉄インゴット、石炭、エンドパール
- 時給目標比率の数値は後詰め可

### 株・FX（税以外の位置づけ / D-039 / D-045）

- **株（I-052）** と **FX** は **現実市場**（D-039）。決済はふぐコインのみ
- 銘柄・ペアは **configで後から変更可**（D-045）
- 遅延チート対策: 低遅延優先／成行は次の確定quoteでfill（D-045）
- **課税なし**（D-038）

## 8. 村人取引の仮想通貨化（I-040 / D-037）

### 重要な制約

vanilla merchant recipeの材料はItemStackであり、エメラルド数を0にしてVault残高へ自然に置換する設計ではない。完全な仮想通貨決済は独自GUIを第一案にする。

### 推奨方式: Merchant-like GUI（D-037）

- 見た目は村人取引に近い独自GUI
- Paper側で村人UUID/profession/level/trade IDを識別
- 価格、在庫、使用回数、割引、reputationをserverで算出
- click時に価格version、残高、在庫を再確認する。inventory空きは即時claim可否にだけ使い、購入可否の必須条件にしない
- hold後、capture、税/売上posting、item entitlement、uses/XP更新予約を`OperationCoordinator`へ渡し、同じFugu DB transactionで確定する
- commit後にDeliveryServiceが冪等claimを行い、満杯・offline・一時障害時はpending entitlementを維持する

### vanilla GUI維持の代替

取引eventをcancelし、別途通貨決済とitem付与を行う方式はshift-click、trade XP、restock、client表示同期の検証が難しい。MVPで採用する場合は限定profession/recipeから始める。

### エメラルド枠 → ふぐコイン（D-037）

- バニラでエメラルドを要求／付与する側は **ふぐコイン** に置換
- コイン額は Price Oracle の該当item価値を基準に換算し、下記の **バニラ割引を乗せる**
- quote version固定（表示〜確定まで）

### バニラ割引の反映（D-037）

独自GUIでも、可能な限り **バニラと同系統の割引状態を読んで料金に反映**する。

対象例:
- 村人に対する **reputation / 交易レベル** による値引き
- **治癒（ゾンビ村人治療）** 後の永続割引
- **Hero of the Village** 等の一時割引
- demand による値動きを採る場合も、バニラ式または同等のserver算出に寄せる

client表示の「安い」見た目だけ真似してserver料金が違う、は禁止。割引後金額を正本にする。

### ぶつぶつ交換（item↔item）と差額制御（D-037 / D-049）

エメラルドを介さない（または両側が主にitemの）交換では、安いitemで高いitemをほぼそのまま取れる状態を防ぐ。

1. プレイヤーが **渡すitem** のOracle価値合計 `V_give`
2. プレイヤーが **もらえるitem** のOracle価値合計 `V_receive`
3. 目標: `V_give` を `V_receive` に近づける

**手順（D-049）**:

1. **まず個数調整**: 渡す側の必要個数を増やし、`V_give` が `V_receive` に届くか、stack／レシピ上の上限まで寄せる（安い物を1個だけで高い物を取るのを防ぐ）
2. **残り差額は全部ふぐコイン**: 個数を上限まで寄せてもなお `V_receive > V_give` なら、不足分 `D` を **コインだけで補填**（個数とコインの半分こはしない）
3. `V_give >= V_receive` になった場合（渡す方が高い／同等）: **追加コインなし**。余剰のコイン返却は **しない**（item sink維持）

- 個数の最終決定は Price Oracle価値 + 決定論的rule。AIは経済連動の提案のみ
- バニラ割引は実質レートにも同じdiscount factorを掛ける
- GUIには「必要個数」「追加コイン」を明示する

### 材料方針の整理（D-037）

- エメラルド枠: 全額コイン化
- 非エメラルド材料: **残す**（全置換しない）。必要個数はOracle＋上記差額制御＋AI提案の反映後値
- 混合レシピ（コイン＋item）: 独自GUI向きで許可

AIに個数を直接決めさせず、Price Oracleが算出した価値と設定ruleから決定論的にround/clampする。

## 9. Price Oracle

### 入力

- vanilla/custom recipe graph
- 原材料の採取時間、処理時間、fuel、tool耐久
- rarity metadata（priorに限定）
- server shopの実売買
- auction/marketの実約定価格
- volume、unique buyer/seller、在庫
- villager trade volume
- world/seasonによる供給条件

listing価格ではなく成立した取引を使う。自己売買・循環取引・極端な少量取引を除外する。

### recipe valuation

- 複数recipeは最も安全な原価候補を使う
- 副産物の価値を差し引く
- reversible recipeとcraft/decraft cycleを検出する
- fuel/time/tool costを含める
- custom item keyをmaterial名だけでなくnamespaced ID/PDCで識別する
- enchant、damage、affix、custom componentを無視して同一価格にしない

### market valuation

- volume-weighted executed price
- low liquidity haircut
- outlier/price manipulation除外
- bid/ask spread
- stale dataの時間減衰
- 新商品はrecipe/manual anchorから開始

### guardrails

- playerが購入時に支払う価格を、同じ状態の商品をserverへ売った時に受け取る価格より高くし、即時往復の利益を禁止する
- server shop、村人、craft/decraftを跨ぐ無限裁定をsimulationする
- 1周期の変更上限
- floor/ceiling
- （最低transaction／trader数によるハードゲートは設けない・D-049。低流動性はconfidence／haircutで扱う）
- 必需品と新商品の自動変更を初期無効
- policy versionと価格snapshotを保存

### DB上の価格カタログとAI更新（D-047）

- 商品（namespaced item + enchant/affix等の価値キー）ごとの推定価値を **Fugu側のPrice Oracleカタログとして永続**する（version付きsnapshot。GovernorはCore API経由で参照し、BridgeがFugu DBへ直接書かない）
- **AIは経済状況（匿名aggregate）に応じて価格改定を提案**する。AI/workerにDB credentialや直接UPDATE権限は与えない
- **guardrail内（例: 商品価格 1日最大±3%）**なら、schema検証・上限・floor/ceiling通過後に **自動反映**（OP承認不要・D-047／D-049。最低sampleゲートなし）
- guardrail外・税率の大幅変更・SOURCE/mint級は **自動反映しない**（却下 or D-019の重い承認）
- 消費者: server shop、村人、資産`net worth`、**死亡時有料保持（I-023 / D-035）** など。同一versionの価格を共有する
- 死亡保持では支払GUI開始時にquoteを固定し、決済完了までそのsnapshotを使う

## 10. Kimi分析（D-047）

`EconomyProposalWorker`はPaper JVMとは別のOS process/containerとしてdeployする。Paper内の`AnonymousAggregateExporter`はversion付き匿名aggregateをbounded queueまたは明示的なbatch file/APIへ渡し、workerはKimi API通信、schema生成、重い分析を外部processで行う。Paperへ返せるのは署名またはrequest IDに紐づくproposal documentだけであり、workerにPaper API、Currency Core、console、Fugu DB credentialを与えない。

Paper側はproposalのschema、base policy version、expiry、上限を決定論的に再検証する。worker停止・timeout・queue満杯時はAI提案だけを停止し、経済決済・手動policy・集計を継続する。Paper main threadからworker応答を同期的に待たない。

### model（D-047 / D-051）

- 優先: **`kimi-k2.7-code`**（標準。HighSpeedは初期不採用）
- 理由: Structured Outputの複雑schema対応がK2.6より安定
- `strict: true`を明示
- model固有の固定sampling parameterを上書きしない
- API model名/versionをpolicy reportへ記録
- **APIキーは運用者がいつでも渡せる**（D-051）。キー受領後に接続してよい（「観測が何週間」等のハードゲートなし）
- 月次予算ceiling目安 **$10〜20**（超過でworker停止・提案だけ止まる）
- Discord要約とは **別キー／別worker**（混ぜない）

K2.6を使う場合はschemaを単純化し、同じ決定論的validatorを必須にする。

**2026-10-10 Jev に変更（B-058）。** 上の Kimi 文は消さない。経済 worker のモデルは `kimi-k2.7-code` ではなく TypeSafe AI System One の `jev-1.13.0`（`jev-latest` は使わない）。`POST https://api.typesafe.ai/v1/systemone`。Score は -3〜+3 の自由数値ではなく 2〜10 段階の rubric なので、7 段階を -3%〜+3% に線形対応する。確信度は公式 Score 式。`|変化| < 0.25%` は据え置き、確信度 0.75 以上は risk `low`、0.45 以上は `medium`、未満は提案に入れない。最大 12 品目。失敗時は計算式（`warnings` に `jev-fallback-heuristic`）。キーは `TYPESAFE_API_KEY` または `ai-worker\typesafe-api-key.txt`。入力 $0.042 / 100 万トークン、出力無料。Discord 要約の Kimi 方針は変えない。

**2026-10-10 匿名集計 v3（B-059）。** v2 だけでは Jev が品目を区別できず全部据え置きになった。Core に `item_trade_log`（`target_id`, `channel` = `server_shop` / `sign_shop` / `villager`, `direction` = `buy` / `sell`, `quantity`, `amount_minor`, `created_at_utc`。**プレイヤー列なし**）を足し、お金の動きが確定した取引だけを書く（返金・確定失敗は書かない。村人のアイテム交換は金額 0 の `buy`）。集計 v3 は v2 の項目をそのまま残し、`itemFlows`（品目ごとの直近 7 日の `buyQty` / `sellQty` / `buyMinor` / `sellMinor` / `trades`、カタログ全品目、0 も出す）を足す。worker は `itemFlows` を共有 `state` に入れず、各品目の質問の `instructions` に入れる（v2 なら以前の質問のまま）。

**2026-10-10 匿名集計 v4（B-060）。** Core の内部表 `item_holdings`（`holder_kind` = `player` / `bag` / `container`、保有者ごとに丸ごと差し替え、**Core の外には出さない**）に、`fugu-holdings`（手持ち・防具・オフハンド・カーソル・エンダー、その中のシュルカー 1 段、ワールドのチェスト類をチャンク単位）と `fugu-bags`（全バッグ）が報告する。集計 v4 は v3 の項目をそのまま残し、`itemHoldings`（品目ごとの `players` / `bags` / `containers` / `holders`、更新が 30 日以内の行だけ、カタログ全品目）を足す。worker は各品目の `instructions` に `held_by_players` / `held_in_bags` / `held_in_containers` / `holders` を入れる。取引がほぼ無い品目は、大量保有でも小さな値下げまで。全チャンク走査、エンティティの持ち物、オフラインの `.dat` は数えない。

**2026-10-10 取引の下限（B-061）。** Jev の答えの後、worker が機械的に切る。7 日の取引が 3 回以上かつ売買の合計が 16 個以上なら Jev の答えを使う。満たさない品目は据え置き（`few_trades`）。例外として、保有の合計が 256 以上・保有者 2 以上の品目の値下げだけ −1% まで許す。v2 の集計では掛けない。数値は worker の引数で変えられる。

### 送信するdata

日次/週次の匿名化aggregate:
- 通貨量、source/sink/transfer、理由別総額
- basket price index、商品別volume/price trend
- job別時給の分位点
- Gini、残高分位、newcomer catch-up time
- 在庫切れ、spread、market concentration
- 前回policyと変更後の観測結果

送らないdata:
- player名、UUID、Discord ID、IP
- chat、自由記述、item lore
- API key、DB情報
- 個別playerの生transaction列

### output schema概念

- `analysis_period`
- `observations[]`: metric、value、baseline、confidence
- `proposals[]`
  - target type/id
  - current value
  - proposed value
  - expected effect
  - risk
  - evidence metrics
- `warnings[]`
- `no_change_reason`

AI出力にcommand、SQL、URL、scriptを許可しない。

### 適用flow（D-047）

```mermaid
flowchart LR
    Ledger[Ledger] --> Aggregator[AnonymousAggregator]
    Aggregator --> Kimi[KimiReadOnly]
    Kimi --> SchemaCheck[SchemaValidation]
    SchemaCheck --> PolicyCheck[DeterministicPolicyCheck]
    PolicyCheck -->|within guardrail| AutoApply[AutoApply]
    PolicyCheck -->|outside guardrail| RejectOrHeavy[RejectOrD019]
    AutoApply --> Monitor[Monitor]
    Monitor -->|regression| Rollback[Rollback]
```

- **guardrail内**: schema／決定論的policy／floor・ceiling通過後に **自動反映**（OP承認不要・D-049。sample人数ゲートなし）
- **guardrail外・税率大幅・SOURCE/mint級**: 自動反映しない（却下、またはD-019の重い承認）
- 自動反映の履歴は監査ログに残す。異常ならrollback

### AIに与えない権限

- Currency Coreのdeposit/withdraw/adjustment
- DB write（提案document以外）
- console command
- filesystem config write
- shop/villager price APIの直接叩打（Core経由のversioned applyのみ）
- arbitrary HTTP/tool call
- plugin reload/restart

### 初期guardrail（D-047・身内向け）

- 商品価格: 1日最大 **±3%**（この内側は自動反映可）
- 職業倍率: 価格と同様、guardrail内は **自動反映可**（D-049）
- 税率: 1週最大±0.5pp → **自動反映対象外**（手動／重い承認）
- **最低sample人数・稼働1週間ゲートは設けない**（D-049）。データが少なくても分析・提案してよい。根拠不足はschema／confidenceで弾く
- 同一targetの再変更は24時間以上空ける
- 必需品・新商品・低流動性は初期manualまたは自動OFF可

### Discord catch-up AI（D-047 / D-051）

- 経済workerとは **別worker・別APIキー**
- **初期リリースから要約AIを載せる**（D-051）。モデルは経済と同じく **Kimi（`kimi-k2.7-code`）** を第一候補
- 条件: **no-training／学習利用禁止**、削除伝播、再委託の確認が取れること。取れない場合だけ self-host または AIなし抽出へ縮退
- キー未設定時は AIなし抽出へ縮退（基本chatは継続）

## 11. Market/HUD連携

- market/casino/reward/gachaの各Bridgeは`FuguCore.jar`のversion付きOperation service APIを利用する。
- `FuguEconomyGovernor.jar`はversion付き購読APIからcommit済みpostingを受け、理由分類、税、価格、分析へ利用する。
- Companion HUDへ`currency_id`、exactなabsolute `balance_minor`/`delta_minor`、display metadata version、reason category、sequenceを送る。clientは経済的roundingをせずformattingだけを行う。
- public leaderboardはCurrency Coreのbalance projection snapshotから生成する。異なるcurrencyを暗黙換算して合算しない。
- Price Oracleの価格をshop/村人/資産評価へ同じversionで配る。
- policy変更中に古いpriceで決済しないよう、quote IDとexpiryを使う。

## 12. command・permission案

下表のpermissionはUI到達性の目安であり、Fugu authorizationの根拠ではない。D-019のauthenticated typed admin APIでhuman principal、step-up、capability scope、risk tier、approval-bound canonical hashを検証し、OP、wildcard、raw console、RCON、Discord role、GUI確認から管理権限を継承しない。AI/workerはproposal-onlyである。

- redacted stats/invariant参照はR0、reconcile検査や緊急停止は結果に応じてR0/R1とする。
- versioned上限内の小額compensation adjustment、事前承認範囲内のpolicy/rate canaryはR2 + step-upとする。
- SOURCE/mint、上限超過adjustment、limit緩和、承認範囲外policy/rate、本番migrationはR3とする。この列挙operationは独立human 2名双方のstep-up dual approvalを必須とし、mintやroot/controller/audit key変更をtime-lock eligibleにしない。
- ledger/posting/balanceを直接編集せず、Core typed adjustment/compensationと反対postingだけを使う。request/approval/audit/outboxはposting等と同じD-017 transactionへ記録し、D-018 canonical amount payload hashをbindingする。

| Command | 説明 | Permission |
|---|---|---|
| `/money` | 基軸通貨残高 | economy既存permission |
| `/economy stats` | 公開可能な経済指標 | `fugu.economy.stats` |
| `/economy ledger <id>` | transaction追跡 | `fugu.economy.audit` |
| `/economy reconcile` | posting・残高projection・operation・entitlementのread-only整合検査（R0。修正は別typed operation） | `fugu.economy.admin` |
| `/economy proposal list` | AI提案一覧 | `fugu.economy.policy` |
| `/economy proposal approve <id>` | 提案承認 | `fugu.economy.policy` |
| `/economy proposal reject <id>` | 提案却下 | `fugu.economy.policy` |
| `/economy policy rollback <version>` | policy rollback | `fugu.economy.policy` |
| `/villager prices` | 現在価格と更新時刻 | `fugu.villager.view` |

## 13. MVP

### Phase 1: `FuguCore.jar`
- Currency Coreのaccount、immutable currency registry、D-018の`long`/SQLite `INTEGER` amount schema、currency別balanced posting、balance projection
- operation ID/idempotency、canonical payload hash、hold/capture/release、status query
- exact arithmetic、bounded `BigInteger`集計、rate/rounding/largest-remainder、limit/config admission、明示FX
- Entitlement Coreとの同一DB transaction commit
- 外部controller/Core二層control契約、起動時local `MAINTENANCE`、共通admission、`control_epoch` commit fence、writer barrier
- version付きservice APIと互換性検査
- Fugu DB schema/writeの単独ownership、migration/maintenance/recovery。外部controllerへFugu DB write権限を与えない
- D-017のSQLite `WAL` + `synchronous=FULL`、専用single-writer executor/connection、bounded queue、command/transaction処理量上限、read executor、実効PRAGMA検査、COMMIT後成功、Core管理checkpoint、WAL/disk guard、error分類/status照会
- VaultUnlocked + `FuguVaultBridge.jar`とprovider登録検査。同期writeをmain thread待機やCOMMIT前成功で代替せず、製品別Bridgeで非同期化不能な経路は非対応
- adjustment command、posting/projection再構築、invariant check
- DB障害時の新規admission停止、上限付きdrain、`operation_status=UNKNOWN/QUARANTINED`隔離、safe確認不能時のcontroller hard-stop
- manifest/schema/invariant/pending operation/Bridge・第三者plugin health、D-016 machine gate、D-019の独立human 2名step-up dual approvalを通す明示`ACTIVE` gate

### Phase 2: 既存製品Bridgeと市場
- QuickShop 6.2.0.11+ API spikeと`FuguQuickShopBridge.jar`。API不適合なら自作看板・チェストshop
- `FuguJobsBridge.jar`（D-020）: Jobs money intercept spike（Q-055）、CMILib/26.2 smoke（Q-057）
- 限定professionのmerchant-like GUI
- Price Oracle v1: manual anchor + recipe + executed market price
- market adapter、税、escrow
- source/sink/transfer集計とHUD snapshot

### Phase 3: 政策
- Jobs職業別時給、格差、basket price index
- manual policy versioning
- tax/global multiplier/catch-up

### Phase 4: Kimi
- 匿名export
- proposal-only、schema/validator
- shadow/backtest
- D-019のhuman step-up/必要なdual approval、canary、rollback

Kimiはキー受領後に接続可（D-051）。観測ゼロでも提案は出してよいが、根拠不足はschemaで弾く。

## 14. 受け入れ条件

- 同じidempotency keyのpurchase requestを再送しても二重posting・二重entitlementを作らず、同じoperation結果を返す。
- 全transaction/entitlement/claim、Bridge、管理write、scheduled/background taskがCoreの共通admissionを通り、仮受理時の`deployment_id` / `control_epoch`をqueueへ伝播し、operation/control行のCOMMIT後だけdurable受付とする。
- capture、seller/tax posting、claim可能なentitlementが同じDB transactionでcommitまたは全てrollbackされ、commit直前に現行control契約との一致をCoreが再検証する。maintenance遷移後の旧epoch operationはcommitされない。
- SQLite COMMIT正常終了後だけ成功/`operation_status=COMMITTED`を返し、durable `operation_status=PENDING`もoperation/control context行のCOMMIT後だけ返す。queue fullでは課金と商品/権限side effectを共に拒否する。command/transaction処理量上限を超えた操作も部分commitせず全体rollbackする。
- caller timeout、response喪失時はoperation statusを照会する。COMMIT outcome不明時はwithdraw/depositをblind retryせずgateを閉じ、DB復旧後のoperation/idempotency/posting/entitlement照合でも確定不能な場合だけ監査transactionで`operation_status=UNKNOWN`を永続化する。
- Paper main thread上の同期Vault writeでDB完了を待たず、楽観的成功も返さない。製品別Bridgeで元eventをcancelして非同期化できない経路は非対応となる。
- claim途中の強制停止後、受取票、DB状態、control contextから再発行の要否を照合し、旧epochまたは判定不能時は自動再試行せず`claim_status=UNKNOWN/QUARANTINED`へ移る。
- `operation_status`/`claim_status`をexact namespace + v1 + canonical uppercase valueでserializeし、owner以外のwrite、全禁止transition、terminalからの通常遷移、wrong namespace、unknown value/version、case coercion、裸の`Pending`を拒否する。
- source/sink/transferを理由別に再計算できる。
- balance projectionをimmutable postingから再構築し、再構築前後が一致する。全operationでcurrencyごとの`delta_minor`合計が0で、SOURCE/SINKにもsystem account legがあり、異なるcurrencyを相殺しない。
- external amountの異常表記、Long境界/overflow、limit±1、`0.01`/`0.1`/`0.29`/`0.1+0.2`、nextUp/down、NaN/Infinity/`-0.0`を共有golden vector/property/fuzz testで検証し、Core/Vault Bridge/Companion/config parserが同じ判定をする。
- VaultのBigDecimal/legacy double変換と返却round-tripがexactであり、安全帯外、未知currency、scale mismatchを拒否する。
- tax/fee splitがoperation全体への1回の`FLOOR`とdeterministic largest remainderで配られ、stable leg ID同率処理後も配分合計が元totalと一致する。
- currency scale/contract metadata mismatchを`ACTIVE`前に拒否し、明示conversion migration後も過去postingの意味が不変である。
- Vaultへ登録されたproviderがFugu以外の場合、またはoverflow、currency別posting不均衡、canonical amount列への`REAL`混入を含むDB/invariant異常時に経済・配布の共通gateを閉じ、D-016のepoch fence/drainへ移す。safe確認不能時はPaperを停止するが、停止だけを正常maintenance/cold backup完了と扱わない。
- Paper/Core再起動時は前回`ACTIVE`へ自動復帰せず、controller/Core双方の一致したmachine gate、全解除gate、D-019の独立human 2名によるstep-up dual approvalが揃うまで経済入口を開かず、time-lockで代替しない。
- QuickShop標準決済とFugu bridgeが二重実行されず、強制停止後にshop operationと在庫fingerprintを照合できる。
- 村人価格versionが古い場合は再quoteし、表示と請求がずれない。
- recipe/market/shop間の既知の無限裁定を検出する。
- Kimiへ個人dataを送らず、schema外/上限外/根拠不足の提案を拒否する。
- **guardrail内のOracle価格改定は自動反映可**（D-047）。guardrail外・mint級はD-019。AIが直接DB/consoleを叩かない。
- policy rollbackで前versionへ戻り、適用履歴が残る。
- HUD/leaderboardはabsolute balanceとsnapshotへ収束する。
- `FuguEconomyGovernor.jar`、Vault/Jobs/QuickShop等の任意Bridge停止後も、Core内の残高、immutable posting、entitlement/mailboxが失われず、該当入口だけが停止する。復旧時はCoreのoperation/status APIから再照合し、Bridgeのmemory queueを自動再実行しない。
- 村人独自GUI: バニラ割引適用後の請求がserver正本と一致する。ぶつぶつは個数寄せ→残差コイン（D-049）で、AI直書きが無い（D-037）。

## 15. 未決事項

- 職業pluginはD-020/D-022でJobs採用・intercept/points経路決定済み。残件はQ-057実機smoke
- QuickShop 6.2.0.11+の決済置換API spike結果と、bridge継続または自作shopへの切替判定
- 基軸通貨はD-024で`fugu_coin` / 表示`ふぐコイン` / 初期`1000` major / MVP単一。`scale=2`とD-018 roundingは決定済み
- 各通貨/account種別のmax balance等 → **D-048でふぐコイン具体値決定。日次SOURCE上限なし**
- 税をburn/treasury/splitのどれにするか → **D-038でsplit 50/50決定**。Jobs bracket／取引税2%は **D-050**
- Jobs income limitとGovernor累進税のどちらを最終ネットの主制御にするか → **D-038でGovernor主**
- publicに見せる経済指標とleaderboard範囲 → **D-038でbasket＋時給帯**。basket5品はD-050。leaderboard範囲は別途
- casino/株/FXへの課税 → **D-038で非課税**
- job調整の対象とsoft cap
- Price Oracleのmanual anchor → basketはD-050。その他anchor後詰め可
- Kimi API契約、保持条件、利用予算 → **D-051**: キー随時、標準`kimi-k2.7-code`、月$10〜20目安、Discordと別キー。**2026-10-10 Jev に変更**: 経済 worker だけ `jev-1.13.0`。Discord 要約の Kimi 文は残す
- 職業倍率の自動反映 → **価格と同様に可**（D-049）
- 最低sample人数・1週間ゲート → **なし**（D-049）
- 村人（D-037／D-049）: 割引のバニラ完全一致度、stack上限時のGUI表示
