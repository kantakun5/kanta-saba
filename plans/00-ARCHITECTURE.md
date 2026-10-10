# 共通アーキテクチャ

更新基準日: 2026-08-01

## 1. 目的

Paperの豊富なサーバープラグイン資産を活かしつつ、vanilla clientでは難しいHUD、動的画像、キー入力、FOV補助をFabric client-only Modで実現する。経済・抽選・進行度はサーバーを唯一の正本とし、クライアントは表示と操作要求だけを担当する。

## 2. 確定した構成

- Minecraft Java Edition 26.2
- Paper 26.2 experimental build / Java 25
- Fabric Loader + Fabric API 26.2のclient-onlyコンパニオンMod
- `packwiz pack.toml`をclient依存manifestの正本とし、`.mrpack`へexport
- `pack.toml`の上位にserver/client全体を束ねるimmutable platform release manifestを置く
- 初期対象は単一Paperサーバー、身内・少人数
- 無料・OSS優先

Paper 26.2は現時点でexperimental扱いのため、「最新版を自動追随」せず、検証を通したbuild番号・download URL・SHA-256・Java distributionをplatform release manifestへ固定する。必須server componentと必須client packは検証済みの一括releaseとして扱い、任意Bridgeだけをmanifestで宣言・試験済みのCore API互換範囲内で独立更新できる厳格なplatform release trainを採用する。

## 3. 論理コンポーネント

```mermaid
flowchart LR
    Player[Player] --> FabricCompanion[FabricCompanion]

    subgraph PaperJVM[Paper JVM - same process]
        CompanionBridge["FuguCompanionBridge.jar"]
        DiscordHub["FuguDiscordHub.jar"]
        EconomyGovernor["FuguEconomyGovernor.jar"]
        QuickShopBridge["FuguQuickShopBridge.jar"]
        ProductBridges["FuguJobsBridge / Minions / Rewards bridges"]
        DiscordSRV[DiscordSRV]
        QuickShop[QuickShop-Hikari]
        VaultConsumers["Compatible Vault Consumers<br/>(read / async-write only)"]
        VaultUnlocked[VaultUnlocked]
        VaultBridge["FuguVaultBridge.jar"]
        JobsProvider[Jobs Reborn]
        MinionsProvider[AxMinions]
        MarketProviders[ShopAuctionCasino]
        AggregateExporter[AnonymousAggregateExporter]
        ProposalValidator[DeterministicValidator]
        AdminApproval[AdminApproval]

        subgraph CoreJar["FuguCore.jar - only core JAR"]
            CoreServiceApi[VersionedCoreServiceAPI]
            ControlPlane[ControlPlane]
            AdmissionGate[CommonAdmissionGate]
            OperationCoordinator[OperationCoordinator]
            CurrencyCore[CurrencyCore]
            EntitlementCore[EntitlementCore]
            DeliveryService[DeliveryService]
            DbLifecycle[DBMigrationMaintenanceRecovery]
            CoreServiceApi --> AdmissionGate
            ControlPlane --> AdmissionGate
            AdmissionGate --> OperationCoordinator
            AdmissionGate --> CurrencyCore
            AdmissionGate --> DeliveryService
            OperationCoordinator --> CurrencyCore
            OperationCoordinator --> EntitlementCore
            EntitlementCore --> DeliveryService
        end

        VaultConsumers --> VaultUnlocked
        VaultUnlocked --> VaultBridge
        QuickShop <--> QuickShopBridge
        JobsProvider <--> ProductBridges
        MinionsProvider <--> ProductBridges
        MarketProviders <--> ProductBridges
        DiscordHub <--> DiscordSRV
        EconomyGovernor <--> JobsProvider
        EconomyGovernor <--> MinionsProvider
        EconomyGovernor <--> MarketProviders
        CompanionBridge -->|"versioned service API"| CoreServiceApi
        DiscordHub -->|"versioned service API"| CoreServiceApi
        EconomyGovernor -->|"versioned service API"| CoreServiceApi
        QuickShopBridge -->|"versioned service API"| CoreServiceApi
        ProductBridges -->|"versioned service API"| CoreServiceApi
        VaultBridge -->|"versioned service API"| CoreServiceApi
        EconomyGovernor --> AggregateExporter
        ProposalValidator --> AdminApproval
    end

    subgraph ExternalProcesses[External processes]
        LifecycleController[MaintenanceActiveController]
        CatchUpSummarizer[CatchUpSummarizer]
        EconomyProposalWorker[EconomyProposalWorker]
        MediaGateway[MediaGateway and media sandbox]
    end

    LifecycleController <-->|"deployment and control contract"| ControlPlane
    FabricCompanion <-->|"versioned custom payload"| CompanionBridge
    DiscordSRV <--> Discord[Discord]
    DiscordHub -->|"redacted bounded request"| CatchUpSummarizer
    CatchUpSummarizer -->|"structured result"| DiscordHub
    AggregateExporter -->|"anonymous aggregate"| EconomyProposalWorker
    EconomyProposalWorker -->|"proposal only"| ProposalValidator
    DiscordHub -->|"signed token and control"| MediaGateway
    FabricCompanion <-->|"HTTPS asset transfer"| MediaGateway
    MediaGateway -->|"asset ID and inspection result"| DiscordHub

    OperationCoordinator --> TransactionDB[(Fugu DB)]
    CurrencyCore --> TransactionDB
    EntitlementCore --> TransactionDB
    DbLifecycle --> TransactionDB
```

### `FuguCompanionBridge.jar`

担当:
- configuration phaseでのclient handshakeとfeature negotiation
- world参加前のMod/version/必須feature/`client_contract_id`検証と接続拒否
- TPS/MSPT、残高、権限、表示設定の同期
- 座標共有actionの受付
- Fabric側HUD・画像・絵文字に必要な安全なmetadataの送信
- world参加後はoptional featureだけを明示的に縮退

担当しないこと:
- Discord履歴の永続保管
- 経済残高の独自保存
- 抽選結果のクライアント決定
- 画像binaryのcustom payload直送

### Fabric Companion

担当:
- 右上HUD、残高差分animation、必要なoverlay
- 座標共有用keybind
- Discord絵文字と許可済み画像の描画
- 極端なFOVを安全にclampする任意設定
- 対応サーバー以外では全機能を無効化

clientが送信してよいのは、`share_coordinates`のようなaction ID、表示設定、UI応答などに限定する。座標、残高、抽選結果、権限をクライアント申告値から採用しない。

### 独自Paperプラグインの分離

`FuguCore.jar`を唯一の中核JARとし、次の境界を固定する。

1. `FuguCore.jar`
   - `ControlPlane` / `AdmissionGate`: controllerとのcontrol契約採用、起動時local `MAINTENANCE`、全stateful入口の共通admission、`control_epoch` writer/commit fence
   - `CurrencyCore`: account、immutable posting、残高projection、hold/capture/release、operation status
   - `OperationCoordinator`: idempotency keyと仮受理時control contextを受け、operation/control行のCOMMIT後だけdurable受付とし、Currency/Entitlementを1 commitへ束ねる
   - `EntitlementCore` / `DeliveryService`: item、permission等の受取権、claim状態、実inventory・permissionへの引き渡し、共通mailbox view
   - Fugu DBのschema定義、migration、maintenance、backup/recovery連携、health/invariant check
2. `FuguVaultBridge.jar`: VaultUnlockedとCoreの通貨serviceを結ぶ互換層。readまたはD-017の非同期commit後応答に適合するwriteだけを対象とし、同期writeは製品別Bridgeを要求する
3. `FuguCompanionBridge.jar`: Fabric Companionとの通信、handshake、表示同期
4. `FuguEconomyGovernor.jar`: 税、価格、政策、村人、市場分析、AI提案。Coreのpostingを参照し、別の残高・会計正本を持たない
5. `FuguDiscordHub.jar`: DiscordSRV連携、catch-up、presence、media/soundboard
6. `FuguQuickShopBridge.jar`、Jobs/Rewards/Auction/Gacha/Casino/RPG等の製品・機能別JAR: 外部製品eventをCoreの業務operationへ変換する薄いBridge/adapter

依存方向は**Bridge/機能JAR → `FuguCore.jar`**の一方向だけとする。CoreはQuickShop、Vault/VaultUnlocked、DiscordSRV、Jobs、Rewards、Auction等の個別製品classやAPIをcompile/runtime dependencyとして参照しない。各BridgeはCoreが公開するversion付きservice APIだけを利用し、起動時に対応API major/rangeを検証する。互換範囲外なら理由を明示してそのBridgeだけを停止し、reflectionやCore内部classへの依存で回避しない。service DTO、operation結果、error codeにもversionを持たせ、後方互換変更と破壊的変更を区別する。

Fugu DBのschemaとwrite権限は`FuguCore.jar`だけが所有する。BridgeはFugu DB credentialを持たず、SQL、repository、migrationを実行せず、残高変更、posting、hold、entitlement、mailbox、operation状態をversion付きservice APIへ要求する。製品固有の表示設定や短期cacheを別storeへ持つ場合もFuguの金融・受取権schemaを複製せず、Coreとの整合点をservice契約で定義する。

`/gacha mailbox`、`/rewards mailbox`、`/trade mailbox`は別々の保存実装を持たず、Core内の同じ`DeliveryService`の用途別viewとする。任意のBridgeが未導入、停止、更新失敗、API非互換になっても、Coreは確定済み残高、immutable posting、pending/claim中のentitlement、mailboxを保持し続ける。該当する新規入口と製品固有UIだけを停止し、Bridge復旧時はCoreのoperation/status APIから再照合する。Bridgeのmemory queueから古い操作を自動再実行したり、停止を理由に確定postingやentitlementを削除・巻き戻したりしない。

Paper内でJARを分ける目的は責務、依存、更新、機能単位disableを管理することであり、process障害の分離やsecurity sandboxではない。`FuguCore.jar`と全Bridge JARは同じPaper JVM、main thread、heap、GC、filesystem、DB待ちの影響を共有し、Paper plugin全体がTCBになり得る。OOM、main-thread stall、無限loop、共有resource枯渇や悪意あるpluginから他plugin/Coreを守る境界として扱わない。AI、`MediaGateway`、画像・音声変換は問題⑨どおり別OS process/containerへ置く。Core/JVM侵害はD-019のexternal audit checkpoint、D-010のimmutable backup、D-015のrelease manifestで検出・復旧し、より強い予防隔離が必要になった場合はCore/DBを将来別processへ移す。

Fuguが管理するitem、permission、auction返却、ガチャ結果、報酬、ショップ商品は全て、実inventoryへ直接渡す前に`EntitlementCore`へ受取権を永続化する。業務上のcommit pointは実inventory投入ではなく、金融postingとclaim可能な受取権が同じDB transactionで確定した時点とする。即時受取はcommit後の最適化に限定する。

### 外部processへの分離

ゲーム状態へ同期アクセスするevent受付、validation、`FuguCore.jar`、既存plugin APIを扱うBridgeだけをPaper JVMへ置く。次はPaperとは別のOS process/containerとしてdeployする。

- `EconomyProposalWorker`: 匿名化aggregateだけを受け、policy提案だけを返す。game state変更権限なし
- `CatchUpSummarizer`: opt-in範囲のredact済み会話断片を受け、構造化要約だけを返す。game state変更権限なし
- `MediaGateway`: HTTPS upload/download、MIME/magic byte検査、画像decode/re-encode、EXIF削除、malware scan、短期asset保存、quota/TTL/access control
- 音声や画像の変換sandbox: untrusted mediaのdecode/convertをPaper heapで行わない

Paper側は短い構造化request、署名付き短期token、asset ID、worker resultだけを扱う。workerごとにbounded queue、同時実行上限、request size、timeout、circuit breaker、health checkを持ち、Paper main threadから同期HTTP待ちを行わない。queue overflow時は金融・削除eventを落とさず、presence/preview等の低優先eventをcoalesceまたは拒否する。

外部worker停止時はcatch-up、画像upload/preview、AI提案等の該当機能だけを明示的に停止または縮退し、DiscordSRVの基本chatと通常gameplayを継続する。worker復旧後に古い自由操作を自動実行せず、期限切れrequestを破棄または再要求する。`FuguCore.jar`/Fugu DB障害だけは問題⑦どおりserver全体をmaintenanceへ移す。

各workerはcredential、input schema、保存領域、audit log、保持・削除policyを分離する。Discord本文についてno-training、保持期間、削除伝播、再委託先を定めた契約条件を確認できない間は、Kimiへ送信せず、self-hosted要約またはAIを使わない抽出的catch-upへ縮退する。

### Maintenance/ACTIVE control planeと状態正本

Paper JVM外にlifecycle専用controllerを置き、Paper起動前・停止中もcontroller専用のdurable storeで`controller_desired_state`、期待する`deployment_id`、単調増加する`control_epoch`のhigh-watermark、`control_transition_status`と監査証跡を保持する。`control_epoch`はdeployment変更、restart、restoreでも0へ戻さず、controller storeをgame backupから古い値へ巻き戻さない。controller stateが消失・破損して既知の最大epochを証明できない場合は`ACTIVE`を禁止する。operatorはcontroller backup、Coreのread-only診断API、監査log等から最大観測値を収集し、全値より大きいepochをcontroller専用storeへ再確立する監査済みrecoveryを行う。これはcontrollerによるFugu DB writeではない。controllerはFugu DB credential、repository、migration、金融・entitlement write権限を持たず、Fugu DBへ直接read/writeしない。Fugu DB内の採用済みcontrol契約、operation、posting、entitlement、claim状態は従来どおり`FuguCore.jar`だけが書き、controllerは認証されたcontrol APIとprocess start/stopだけを使う。

状態の正本と実効状態を次のように分ける。

- 外部controllerは`controller_desired_state`と、次にCoreへ提示する`deployment_id` / `control_epoch`契約、`control_transition_status`の正本である。
- `FuguCore.jar`は採用したcontrol契約、`core_local_state`、admission、writer barrier、Fugu DB上のoperation状態の正本である。Bridgeのboolean、cache、設定fileをmaintenance判定の正本にしない。
- `effective_lifecycle_state=ACTIVE`は保存済みbooleanではなく、controllerが`controller_desired_state=ACTIVE`を許可し、Coreも`core_local_state=ACTIVE`を許可し、双方の`deployment_id`と`control_epoch`が完全一致し、必要なhealth/gateが継続して成立している場合だけ導出する。controller単独、Core単独では成立しない。
- controller/Coreの片側が不明、到達不能、認証不能、契約不一致、epoch後退、必須health喪失なら実効状態を直ちに非`ACTIVE`としてfail-closedにする。稼働中の双方許可は認証済みheartbeat/leaseで継続確認し、設定可能な有限期限を超えたらCoreが共通gateを閉じる。無期限cacheを許可証にしない。
- Paper/Coreはclean start、crash recovery、release後の初回起動を問わず`core_local_state=MAINTENANCE`から開始する。前回の`ACTIVE`許可は再利用せず、保存された旧状態だけで自動復帰しない。controllerは起動世代ごとにdurable high-watermarkより大きい新しい`control_epoch`のmaintenance契約を先に保存し、Coreが採用する。後述のgateとD-019の独立human 2名によるstep-up dual approvalを通すまで`ACTIVE`にならない。

### 管理者・特権操作trust model（D-019）

#### Principal、認証、認可境界

人間identityの正本は製品非依存の安定したhuman principal IDとし、Minecraft UUID、Discord user ID、OS identityは同時にちょうど1つのactive principalへ属する検証済みbindingとする。承認gate対象の特権requestを起案するhuman initiatorと、そのrequestを承認する全human approverは、復元対象Fugu DB外のversion付き外部/運用identity registryによるproofing/correlation recordで、複数accountを横断してcurrentかつdurableな内部`person_id`へ収束させ、独立性をaccount/principalではなく同じauthoritative registry revision上のpersonで判定する。外部registryの署名付き単調増加`identity_registry_revision`、旧binding/person/correlation履歴、tombstoneはFugu DB restoreよりauthoritativeであり、古いFugu DBから巻き戻さない。proofing未完了、binding重複・競合、split-principal疑い、tombstone済み、current correlation証明不能は承認gate対象のhuman initiator/approverとして不適格とし、merge/rebind/recoveryは旧identity/bindingを検索可能な履歴としてtombstone化し、削除・再登録後もcurrent `person_id`へ辿って別人性の回復を禁止し、影響する全sessionと、そのpersonが起案者または承認者として関与する全`approval_status=UNUSED` approvalを実行前に失効させる。特権requestを起案も承認もしない通常playerへこの本人確認を要求しない。Minecraft OP、Discord user/bot、Paper console、RCON、external lifecycle controller、CI/CD、`FuguCore.jar`、各Bridge、external worker、backup agent、DB/filesystem operator、command block/schedulerは全て別principalであり、display name、player名、人名、共有accountをidentityにしない。

人間の職務はdeny-by-default RBACの`player-support`、`moderator`、`economy-operator`、`entitlement-recovery`、`deployer`、`security-operator`、`auditor`、`approver`等へ割り当てるが、実行時認可はoperation、target、currency、amount、件数、lifecycle state、有効期限を限定したcapability scopeで行う。`admin`、wildcard permission、Minecraft OP、Discord role、raw console sender、RCON、client Mod、GUI上の確認をFugu authorizationへ昇格させない。service principalへhuman roleを与えず、Bridgeごとに別credential/audience/scopeを持たせて他Bridge、Core管理API、Fugu DBへの横移動を拒否する。workerはread/proposal-only、Discord botは通知/proposal、CI/CDはartifact検証・upload・deployment proposal、controllerはlifecycle、client Modは入力補助に限定する。

raw consoleにはFugu state-write scopeを与えない。管理writeはhuman identityを保持するauthenticated typed admin APIまたはconsole proxyから行う。RCONは既定無効とし、必要時だけloopback/mTLS gatewayでtyped request化してactorを保持できないcommandを拒否する。plugin console dispatch、command block、schedulerは独立service principalとして事前列挙scopeだけを持つ。IdP停止時はOP/console/RCONへfallbackせず、versioned operation IDで列挙されたR0または後述の制約付きbreak-glassへ縮退し、曖昧な`support`分類を使わない。

#### 特権request、risk tier、human gate

全特権command/APIはD-019のprivileged request envelopeを使う。approval-bound canonical hashには`request_id`、起案者`person_id`/human principal、caller/audience/origin、authn assurance/`session_generation`、requested/granted scope、operation/target/canonical payload、reason/case、`deployment_id`、`control_epoch`、`identity_registry_revision`、manifest/policy/`amount_contract_version`、`approval_policy_id`、`approval_policy_version`、`required_approval_count`を必須とし、短命session token値へは結ばない。この3つのapproval policy fieldを含む全bound fieldをpersisted requestへ保存し、各approval recordにも同じ3 fieldとその同一canonical hashを保存してbindingする。経済操作には`currency_id`、`amount_minor`、counterparty、quote/versionも含める。外部registryの署名付きrevision/eligibility/tombstone evidenceはtransaction外の認証済みcontrol laneでdurably adoptし、unknown/stale/unavailableなら拒否する。merge/rebind/recovery/tombstone/conflictはrevisionを増加させ、影響実行をfenceして関連session/`UNUSED` approvalを失効させてから新revisionをadmitする。

approval作成はrequest snapshot/audit/outboxと同じD-017 transactionへ保存する。特権実行では、業務変更直前かつ同じD-017 writer transaction内で、最終current-state readとD-016 epoch fence後にpersisted requestの`approval_policy_id`、`approval_policy_version`、`required_approval_count`を含むcanonical execution snapshot/hashを再構築し、persisted requestと全approvalへbyte-for-byte照合する。全bound field、`required_approval_count`と一致する正確な必要件数と全approvalの`UNUSED`/未期限切れ/未取消、起案者のcurrent capability/scope・authn assurance・session generation/revocation、承認gate対象のhuman initiatorと全human approverについて同じadopt済みregistry revision上のcurrent authoritative `person_id` correlationおよびactive/eligibility/tombstone/conflict/split evidence、起案者/承認者相互のperson独立性、lifecycle/admission、deployment/epoch、adopt済みfresh identity revision、manifest/policy/amount contract、current approval policyとのID/version/required-count一致、target/amount/count limitを再検証する。起案者を含むcorrelation/evidenceのmissing/unknown/stale/unavailable/conflicting/split/tombstonedまたは他fieldとの不一致はmutation前に拒否して失効・再起案し、旧alias同士はcurrent personへcollapseする。承認後に`approval_policy_id`、`approval_policy_version`、`required_approval_count`のいずれかが変わった場合は、影響する全`approval_status=UNUSED` approvalを`CANCELLED`へ遷移させ、旧requestを再解釈・自動upgradeせず、新しいrequestと再承認を要求する。writer transaction中にregistry/IdP/controller/HTTP/外部pluginを待たない。再検証後だけ全approvalの条件付き`UNUSED`→`CONSUMED`、execution snapshot、業務変更、audit/outboxをall-or-nothingにし、consume競合/COMMIT outcome不明は成功にしない。canonical hash一致の同一request replayだけが既存結果を返して再consumeしない。

risk tierを次に固定する。

- `R0 read-only`: health、redact済みstatus、invariant結果、typed scopeで許可された単一対象の機密read。通常認証で単独実行し、機密readとaudit閲覧は監査する。bulk download、file生成、clipboard/外部channel転送、複数対象抽出等の再配布可能なexportは含めない
- `R1 safe-side`: kick/mute、通知再送、事前列挙されたleaf service credentialのrevoke、`MAINTENANCE`移行、緊急停止。単独実行でき、fail-closedを承認待ちにしない。root/controller/audit keyのrevoke・disable・rotationは含めない
- `R2 bounded traceable change`: versioned上限内の小額compensation adjustment、未claimかつ上限内entitlement発行/取消、確定状態に基づくpending claim再開、cold backup作成、leaf credential rotation、承認済み範囲のpolicy/rate canary、機密audit export。単独humanのstep-upを必須とする。機密exportは件数、fields、期間、用途、出力先、TTLのversioned上限内だけを許可する。上限超過はversioned policyに昇格規則がある場合だけR3へ送り、それ以外は拒否する
- `R3 high risk`: SOURCE/mintまたは上限超過adjustment、配布済み/高価値entitlement修正、escrow強制解放、posting/deliveryを伴うquarantine解決、limit緩和、承認範囲外policy/rate、production deploy/migration、root/controller/audit keyのrevoke・disable・rotation、`MAINTENANCE`から`ACTIVE`への遷移。ここに列挙したoperationとR2上限超過から昇格した機密exportは独立した人間2名双方のstep-up付きdual approvalを必須とし、対象に応じてmaintenance-onlyとする。その他のR3もdual approvalを既定とし、versioned policyへoperation単位で個別列挙され後述の全条件を満たす場合だけtime-lock代替を検討できる
- `R4 destructive recovery`: cold backup restore/salvage、controller epoch再確立、identity trust root/recovery binding変更、audit purge/保持短縮、external audit checkpoint trust変更。maintenance-only、独立した人間2名のdual approval、immutable recovery plan hashを必須とする

dual approvalは起案者と異なり互いにも別`person_id`のeligible approver 2名から別approval IDを得る。principal/accountが別でも同じperson、proofing未完了、binding競合、split疑い、tombstone identityは拒否する。各approvalは`approval_policy_id`、`approval_policy_version`、`required_approval_count`を含む前節のhashへbindingし、`approval_status=UNUSED/CONSUMED/EXPIRED/CANCELLED`で一回限り・有限TTL・自動延長なしとする。この3 fieldを含むbound field変更時は影響する全`UNUSED` approvalを`CANCELLED`にし、新しいrequestで再承認する。長時間restoreは2名が同じimmutable plan hashへ承認し、変更時は再承認する。D-016 machine gateと別person 2名のhuman gateは別条件として双方を満たす。

第二承認者のtime-lock代替は、非`ACTIVE`、versioned上限内、可逆、versioned policyへ個別列挙済みのoperationだけに限定する。起案者と別personのeligible approver 1名のstep-up、実行直前再認証、30分以上、OOB確認、hash再表示、取消期間、外部監査を全て要求する。TTL/取消/time-lockはpersisted accepted wall-clock high-watermarkと同一boot monotonic elapsed timeで判定し、restart、boot ID変更、clock rollback、上限超過forward jump、clock source不明、continuity証明不能時はpending approval/time-lockを失効して再起案する。初期契約ではrestart跨ぎを認めず、将来の継続にはFugu restore外の認証済みexternal time/high-watermark evidenceとversioned policyが必要である。`ACTIVE`、restore/salvage、identity trust root/recovery binding、audit purge/保持短縮、external checkpoint trust変更、controller epoch再確立、mint、高価値/不可逆配布、escrow強制解放、root/controller/audit key変更は絶対に代替しない。

#### Break-glass、audit、secret

break-glass activation JTIはexternal controller durable storeで、1つのJTIの`break_glass_activation_status=UNUSED`→`CONSUMED`とimmutable emergency session/result ID・operation IDの記録を同じcontroller-store transactionで原子的にCOMMITする。COMMIT確認後だけ、短命・更新不可・scope限定・1操作限りのemergency sessionを最大1つ発行する。COMMIT outcomeまたはresponse deliveryが不明ならblind retryやsession再発行をせず、JTI/operation IDでauthoritative statusを照会する。`CONSUMED`はterminalで再発行せず、statusを証明できない、照会不能、破損の場合はavailability lossを受容してJTIをburnし、新しい正規承認済みJTIを要求する。1 activationはhard-stop、maintenance維持、列挙leaf revoke、redact済み診断、identity recovery起案のうち厳格に1操作だけで、どの経路でも2つ目のsession/operationを発行しない。Core DB障害でもcontroller hard-stopを妨げない。identity recovery起案の副作用はcase/request metadata、理由/連絡先、timestamp、audit/outbox、外部通知だけで、binding/role/credential/lock/approval/trust rootやauthorityを変更しない。break-glass突入時の全通常session失効は維持し、R3/R4実変更は禁止する。

external audit checkpoint trust setはFugu restore外のimmutable/versioned deployment/controller trust stateへpinし、sink identity、signer key ID/public-key hash、algorithm、audience、chain/genesis/previous anchor、monotonic sequence、`control_epoch` high-watermark、issue/freshness/lease、revocation、quorum/bootstrapを検証する。unset/stale/revoked/missing-chain/signature mismatch/rollbackを拒否し、新keyだけでself-bootstrapしない。旧trust認可済みsigner lifecycle rotationはR3、root/trust anchor・sink・quorum・algorithm・verification policy変更はR4である。restore後は最後の外部accepted checkpoint、旧sequence/hash、backup epoch、新epochを参照するrecovery-chain entryから再開し、旧chainを黙って継続しない。

sink停止中はlocal audit/outboxが健全・容量内・chain一致している有限graceに限り、versioned `sink_outage_grace_allowlist`へoperation IDで列挙したR0と安全側R1だけを許可する。leaf revokeも列挙済みの場合だけで、曖昧な`support`や通常gameplay一括を許可根拠にしない。grace後はnormal API state change/leaf revokeを拒否し、external controller hard-stop、maintenance transition/holdingだけを許す。local audit失敗、outbox full/不明、chain mismatchは全normal API state changeを拒否してout-of-band hard-stopする。

service credentialはprincipalごとに分離する。特権replay防止はmemory cacheでなくdurable replay journalとし、CoreはD-017-owned storage、controllerは別durable storeへ、principal/`person_id`/`session_generation`/audience/nonce/request hash/`control_epoch`の一意keyを保存する。retentionは最大request/session/approval lifetime + clock skew/recovery margin以上とし、store unavailable/corrupt/unknownや値未設定は拒否する。restart永続性がないcomponentはsession/credentialを失効して再認証/新generationを要求し、restore済みjournal/sessionは再利用しない。

#### Privacy feature enable gate

versioned privacy policyはdata class、subject/target、purpose、precision、収集/処理、read/export、destination、TTL、削除伝播、redaction、audit scopeをfeatureごとに定義する。Discord raw/summary/attachment/search/buffer/cache/audit/backup、非公開座標、詳細errorの必須fieldが欠落・不適合なら、そのfeatureはdata投入前から収集・処理・read・exportを無効化する。Discord retention未設定はbuffer/catch-up停止、座標は`hidden`、詳細errorはdeny/redactをsecure defaultとする。

privacy policy欠落時も、typedかつsubject/target固有のsafe-side erasure requestは停止しない。消去/失効は原本と派生物へ伝播し、audit/outboxをD-017 transactionへ記録して、法令・重複防止・restore時再適用に必要な最小非内容tombstoneだけを保持する。subject erasureとaudit証拠purge/保持短縮を別operation/scopeとし、後者はR4を維持する。

#### Typed repairとrestore

ledger、posting、balance、entitlement、operationへの通常運用の直接`UPDATE`/`DELETE`、SQLite CLI/live DB viewer write、DB file replacementを禁止する。修正はCoreのtyped adjustment/compensation/entitlement repair/quarantine resolutionだけを通し、committed postingは反対postingで訂正する。forensic調査は停止後のhash付きcopyをread-onlyで行う。restoreはD-010のverified cold backup epochからmanifest/hash/schema、world/playerdata、Fugu DB、全plugin DB、全JARを一式で行い、DB/JAR/audit単体restoreを拒否する。復元後は全human/service session、`approval_status=UNUSED`のapproval、break-glass activation、復元されたreplay journalを再利用せず失効扱いとする。外部controller/checkpointで復元前high-watermarkを証明し、それを超える新しい`control_epoch`、新credential/session generation、recovery-chain、dual-approved `ACTIVE` gateを要求し、証明不能なら拒否する。

### 状態namespaceと共通admission gate

wire/DB/audit/APIのportable stateはD-019のclosed contractどおりexact `namespace` + `enum_version` + 大文字ASCII `value`を必須とする。v1は`operation_status`=`REQUESTED/HELD/PENDING/COMMITTED/RELEASED/REJECTED/UNKNOWN/QUARANTINED`（FuguCore Operation Coordinator）、`entitlement_status`=`AVAILABLE/FULFILLED/CANCELLED/EXPIRED`（FuguCore Entitlement/Delivery Core、D-023）、`claim_status`=`CLAIMING/PENDING_RETRY/DELIVERED/CLAIMED/UNKNOWN/QUARANTINED`（FuguCore Entitlement/Delivery Core）、`control_transition_status`=`REQUESTED/FENCING/DRAINING/MAINTENANCE_READY/ACTIVE_READY/FAILED/STOPPED_UNVERIFIED`（external controller store）、`approval_status`=`UNUSED/CONSUMED/EXPIRED/CANCELLED`（FuguCore privileged approval service）、`break_glass_activation_status`=`UNUSED/CONSUMED/EXPIRED/CANCELLED`（external controller activation store）、`worker_job_status`=`QUEUED/LEASED/RUNNING/RESULT_PENDING_VALIDATION/SUCCEEDED/RETRY_WAIT/CANCEL_REQUESTED/CANCELLED/FAILED_TERMINAL/EXPIRED/QUARANTINED`（FuguCore durable worker-job coordinator）、`casino_wager_status`=`QUOTED/STAKED/RESOLVED/PAID/REFUNDED/CANCELLED/EXPIRED/MANUAL_REVIEW`（FuguCore Casino Wager Coordinator）をexhaustive setとする。Casinoはcreate→`QUOTED`、`QUOTED`→`STAKED`/`CANCELLED`/`EXPIRED`/`MANUAL_REVIEW`、`STAKED`→`RESOLVED`/`REFUNDED`/`MANUAL_REVIEW`、`RESOLVED`→`PAID`/`REFUNDED`/`MANUAL_REVIEW`だけを通常遷移とし、`MANUAL_REVIEW`は通常automation上terminalとする。`CANCELLED`はpersisted quote expiry前の明示取消、`EXPIRED`はexpiry到達後に限り、Core operation journal、wager/session idempotency key、全postingを同じD-017 writer transactionで照合してdurable stake不存在をauthoritatively確定し、未解決のCOMMIT unknownまたは`operation_status=UNKNOWN/QUARANTINED`がない場合だけ許可する。`QUOTED`からのこの直接遷移には`reconciliation_operation_id`を要求しない。typed reconciliationはimmutable `stake_operation_id`、`result_evidence_id`、`result_evidence_hash`、`payout_operation_id`/`refund_operation_id`/`reconciliation_operation_id`と対応postingに従い、`MANUAL_REVIEW`からno-stake terminalへ進む場合だけ、同じno-stake proofを参照するimmutable `reconciliation_operation_id`を必須とする。単なるstake proof欠落・照会不能・COMMIT unknownをstake不存在と扱わない。`PAID`/`REFUNDED`は対応する全durable proofがある場合だけ許可し、証拠がterminal条件を満たすまでは`MANUAL_REVIEW`に留め、中間状態へ戻さない。`PAID`/`REFUNDED`/`CANCELLED`/`EXPIRED`はterminalである。desired/local/effective lifecycleはそれぞれ`controller_desired_state`、`core_local_state`、`effective_lifecycle_state` v1の`MAINTENANCE/ACTIVE`で分離する。owner以外はproposal/read-onlyで、Bridge/external workerはCore-owned statusを書かない。transition、terminal、lease/retry/validation条件の正本はD-019表とし、未知namespace/value/version、wrong namespace、case mismatch/coercion、裸の`Pending`をfail-closedで拒否する。

`FuguCore.jar`は全Bridge、管理command、join後のstateful action、scheduled/background task、transaction、entitlement、claimの入口へ同じadmission serviceを提供する。各入口は用途別scopeを宣言し、通常業務は実効`ACTIVE`時だけ受理する。maintenance中に必要なread-only診断、lifecycle操作、reconciliationは専用scopeと監査付き許可を通し、Bridge独自判定や直接side effectでgateを迂回しない。共通gateへ接続できない第三者pluginのstateful機能は無効化するか、後述のquiesce制約を適用する。

Coreは各operationを共通gateで仮受理してwriter queueへ渡す時点で`operation_id`、`deployment_id`、`control_epoch`、admission scopeを割り当て、child task、queue message、claim attemptまで同じcontrol contextを伝播する。この仮受理・queue投入はdurable受付ではなく、operation行とcontrol contextがFugu DBへCOMMITされた後だけ、業務commit前のdurable受付を`operation_status=PENDING`として返す。queue full、deadline切れ、fence変更でCOMMIT前に拒否されたoperationは受付済みと呼ばない。単なるscheduler登録時ではなく各実行の仮受理時に採番し、memory上だけのepochを正本にしない。controllerがepochを増加させるときもFugu DBを直接変更せず、Coreがcontrol APIで採用・永続化する。Coreはepochの後退や同じepochに対する異なるdeployment契約を拒否する。

金融posting、balance/hold、operation、entitlement、claim state、inventory/playerdata/permission等のdurable side effectは、commit直前にCoreのwriter fence内で現在の`deployment_id` / `control_epoch`と完全一致することを再検証する。検証とcommitの間にepochを差し替えられないbarrier/lock境界を持ち、古いepochは明示的に`STALE_CONTROL_EPOCH`としてcommitを拒否する。Bridgeやbackground taskがepochを現在値へ付け替えて再試行することは禁止し、状態照合と新しい冪等operationの作成を伴うreconciliationだけを許す。物理side effectの成否が不明なclaimは成功扱いやblind retryにせず`claim_status=UNKNOWN`または`claim_status=QUARANTINED`へ送る。

### `ACTIVE`からmaintenanceへの遷移

正常なmaintenance遷移は次の順序を崩さない。

1. Coreの共通gateで新規join、新規業務admission、管理write、scheduler/background実行を停止する。
2. controllerが次の`control_epoch`をdurable storeへ単調増加で保存し、Coreが新epochを採用して旧epochをfenceする。deployment変更時も同じ契約更新を通す。
3. Coreのwriter barrierで、fence前にcommit直前検査を通過済みのwriterが終了したことを確認し、旧epochの新たなcommitが開始できないことを証明する。
4. in-flight operation/claimを上限付きでdrainし、確定状態を照会して`operation_status=PENDING`、または`claim_status=PENDING_RETRY`/`UNKNOWN`/`QUARANTINED`へ永続分類する。timeout、応答不明、外部side effect不明はmemory queueから自動再試行しない。
5. world/playerdataを保存barrierまで進め、stateful第三者pluginのadmission停止、flush、DB close/quiesceを確認する。
6. posting、balance、hold、operation、entitlement/claim receipt、world/playerdata、第三者plugin stateのinvariantを検査する。
7. controllerとCoreが同じ契約で遷移結果を記録した場合だけcontroller-owned `control_transition_status=MAINTENANCE_READY`とする。`controller_desired_state=MAINTENANCE`やPaper process停止だけを正常drain完了の証拠にしない。

各drain、barrier、flush、health確認には設定可能な有限の上限を必須とし、値は実機fault injectionと計測で決める。無限待機は禁止する。CoreまたはDBが応答不能でepoch採用、writer barrier、永続分類を安全に確認できない場合、外部controllerはPaperを停止し、`controller_desired_state=MAINTENANCE`を維持して`control_transition_status=STOPPED_UNVERIFIED`の異常結果を記録する。これは`control_transition_status=MAINTENANCE_READY`でもD-010のverified cold backup準備完了でもなく、Core/DB復旧後のreconciliationと管理者reviewを必要とする。

stateful第三者pluginはmanifestにadmission停止・flush/quiesce・health確認方法を宣言する。稼働中にそれらを確認できないpluginは正式release/cold backupのonline drain条件を満たさず、Paper完全停止後にstore closeと整合性を確認できる場合だけ停止後安全として扱う。完全停止後にも確認不能なら正式cold backupと次の`ACTIVE`遷移を拒否する。

### Maintenance解除と明示的`ACTIVE`遷移

`ACTIVE`への遷移はD-019のR3操作であり、独立した人間2名双方のstep-up付きdual approvalによる監査可能な明示操作だけで開始する。time-lock代替、自動解除、起動時復帰、controller単独の切替を禁止する。少なくとも次を全て通す。

- D-015のimmutable manifest、外部preflight、artifact hash、`deployment_id`、Core/Bridge API/DTO、config/DB schema、migration状態
- posting/balance、hold、operation、entitlement、claim receiptのDB invariantと、`operation_status=PENDING`/`UNKNOWN`/`QUARANTINED`および`claim_status=PENDING_RETRY`/`UNKNOWN`/`QUARANTINED`の列挙・承認済み処置。D-018のcurrency registry/amount contract、currency別balanced posting、limit/overflow headroom、canonical列type、Vault round-trip安全帯も検査し、曖昧な未解決operation/claimを残したまま開放しない
- Vault provider、必須Bridge、外部worker契約、configuration handshakeのhealth。任意Bridgeはmanifestどおり安全にdisabledであること
- world/playerdataと、必要なstateful第三者pluginのquiesce解除・health・schema。admission停止や整合確認不能なpluginを迂回しない
- controller/Core双方が同じ現行`deployment_id` / `control_epoch`を保持し、Core側の全admission/commit fence試験が成功すること

全gate成功後、controllerとCoreが同じcontrol契約へ明示的に`ACTIVE`許可を記録して初めて実効`ACTIVE`となる。途中失敗、片側応答喪失、契約変化時は`MAINTENANCE`へ戻し、開放途中の入口を閉じる。この制御はD-011のDB障害maintenance、D-010のverified cold backup、D-015のrelease state machineへ共通で使う。

## 4. Platform release train

### Immutable platform manifestとBOM

`packwiz pack.toml`はFabric client依存の正本として維持し、その内容とexport結果を上位のimmutable platform release manifestから参照する。`pack.toml`だけでserver BOMを管理しない。platform manifestは少なくとも次をversionとSHA-256または明示的な契約versionで固定する。

- Paper build、配布元、SHA-256とJava distribution/patch
- `FuguCore.jar`、Core service API/DTO version、Fugu DB schema version、config schema version
- SQLite JDBC/native artifactのversion/hash、実行時`sqlite_version()`、compile options、D-017の必須PRAGMA profile。実効値は起動時にquery-backし、manifestとの不一致を`ACTIVE`へ進めない
- 外部lifecycle controllerのversion/hash、control API契約version、controller store schema/config version。controller storeの内容はplatform/game backupへ巻き戻さず、独立したdurability/backup/restore方針を持つ
- 必須Bridgeのversion/SHA-256と対応Core API範囲
- Fabric Loader、Fabric API、Companion Mod、client pack/`pack.toml` exportのversion/hash
- 外部workerごとのrequest/response契約version（自前deploy artifactはversion/hashも含む）
- stateful第三者pluginのversion/hash、data/config schema、migration ID、migration分類とrestore/down-migration検証結果
- artifactごとのBOM参加区分（`required-server`、`required-client`、`optional-bridge`、`external-worker`）

manifestは発行後に書き換えず、内容が変われば新しいreleaseを発行する。`deployment_id`はserver側BOM全体のcontent identityとし、任意Bridgeの許可された独立更新でも変わる。`client_contract_id`はconfiguration handshakeで許容するprotocol範囲、必須feature、Companion Mod/client pack契約のidentityとする。両者を同じ「release ID」と呼ばない。任意Bridge更新で`deployment_id`だけが変わり、client契約が同じなら`client_contract_id`を維持し、clientを無意味に拒否しない。

必須server/client componentは検証済みbundleとして一括昇格させ、個別の先行更新を許さない。任意Bridgeだけは、manifestにversion/hash、任意区分、試験済みCore service API/DTO互換範囲を宣言し、その範囲の契約試験を通した場合に独立更新できる。必須componentの欠落・hash/version/schema/API不一致はPaper起動または`ACTIVE`遷移を拒否する。任意Bridgeの不一致はD-014どおり当該Bridgeと新規入口だけを停止し、Coreの確定済み残高、immutable posting、entitlement/mailboxは保持する。

### 起動前preflightとrelease state

Paper JVMや`FuguCore.jar`が起動できない場合にも検証できるよう、release bundleとは独立した外部preflight verifierをPaper起動前に実行する。verifierはmanifestの真正性/形式、全artifact hash、必須artifactの存在、BOM参加区分、Java/Paper/Fabric/Companion、lifecycle controller/control API/store schema、Core API/DTO、DB/config schema、SQLite JDBC/native artifactと宣言runtime profile、外部worker契約、stateful第三者plugin migrationの互換性を検査し、証跡を保存する。実行時engine/compile optionsと実効PRAGMAはCore起動後のlocal `MAINTENANCE`で追加検証する。Core起動時の自己検査は二段目の防御であり、外部preflightの代替にしない。

更新の状態と順序は次に固定する。

1. `external preflight`: 候補bundleと現行schema/契約の静的互換性をPaper外で検査する。失敗時は現行稼働を変更しない。
2. `maintenance transition`: D-016の順序で新規admission停止、epoch更新/fence、writer barrier、in-flight drain、永続分類、world/playerdata/第三者plugin quiesce、invariant検査を行う。`control_transition_status=MAINTENANCE_READY`を確認できない異常hard-stopは次へ進めない。
3. `verified cold backup`: D-010の手順でPaperを完全停止し、world/playerdata/Fugu DB/全plugin DB/設定/全JAR/platform manifestを同じbackup epochに保存してhashとremote copyを検証する。`control_epoch`はoperation fencing、backup epochは復元集合の識別子であり、同一概念として使い回さない。
4. `bundle配置`: manifestどおりの一括bundleを配置し、部分的なJAR差替えを行わない。
5. `migration`: 宣言済みmigrationだけを適用し、実行済みIDと新format書込み開始点を記録する。
6. `invariant/smoke test`: schema、SQLite engine/compile options/実効PRAGMA、single-writer/queue/checkpoint health、posting、hold、operation、entitlement/claim、control contract/fence、Vault provider、必須Bridge、configuration handshake、stateful plugin、外部worker契約を検査する。
7. `explicit ACTIVE`: Paper/Coreはlocal `MAINTENANCE`で起動し、D-016の解除gate、controller/Core双方の一致したmachine gate、D-019の独立human 2名によるstep-up dual approvalのhuman gateを全て通した場合だけjoinと取引を開放する。time-lock代替、単にPaper processが起動した状態、前回状態の復元を`ACTIVE`と呼ばない。

この手順を具体化する運用runbookは実装前に必要だが、本設計更新では新規runbookファイルを作成しない。

### Migration分類とrollback境界

全DB/config/stateful plugin migrationを次のいずれかに分類し、platform manifestへ記録する。

- `backward-compatible`: 旧Coreが安全に理解できる既存formatを維持し、新旧が宣言範囲でread/write可能。互換期間と終了条件を試験する。この分類はcomponent部分rollbackの許可ではない。
- `verified down-migration`: 旧bundleへ戻すためのdown-migrationがあり、production相当cloneでdata/invariantを失わず往復できることを検証済み。ただし実行は`ACTIVE`前の旧bundle全体への復帰計画、またはD-010の一式restoreを伴う承認済み手順に限る。
- `irreversible`: down-migration不能、破壊的変換、新format書込み後に旧実装が安全に扱えないもの。

分類にかかわらず、旧CoreがmanifestまたはDB上の未対応schema versionを検出したら、推測でread/writeせず起動を拒否する。stateful第三者pluginはmigration仕様、down-migration、一式restore後の整合性を検証できない限り`irreversible`相当として扱う。

migration後のCore/JARだけの差し戻し、DBだけのrestore、Bridge/pluginを含むcomponent部分rollbackは禁止する。`ACTIVE`到達前かつ新formatへの書込み開始前に限り、preflight済みの旧bundle全体へ戻せる。`ACTIVE`到達後または新format書込み後は原則forward-fixとする。例外的に戻す場合はD-010のverified cold backup epochを選び、world、playerdata、Fugu DB、全plugin DB、設定、全JAR、platform release manifest/control契約を同じbackup epochから一式restoreする。online snapshotや別backup epochの組合せをrelease rollbackに使わず、復元後はD-016どおりlocal `MAINTENANCE`と新しい`control_epoch`から再開する。

## 5. Client/Server通信

### namespaceとchannel案

- `fugu:hello_c2s`: configuration C2S。Mod version、対応protocol範囲、feature flags、clientが保持する`client_contract_id`、server nonce
- `fugu:hello_s2c`: configuration S2C。server protocol範囲、必須feature、許容`client_contract_id`、一時nonce、timeout。server BOMの`deployment_id`は診断情報として送れても接続可否の比較値にしない
- `fugu:state_s2c`: TPS、MSPT、`currency_id`付きinteger minor balance、display metadata version、HUD状態
- `fugu:action_c2s`: 座標共有、UI操作などの列挙済みaction
- `fugu:notice_s2c`: 管理通知、残高差分、catch-up利用可能通知
- `fugu:media_s2c`: image ID、短期token、寸法、hash等のmetadataのみ

### protocol規則

- protocol versionを整数で持ち、未知の必須fieldは拒否する。
- 文字列長、配列長、enum、数値範囲を両側で検証する。
- actionにはsession nonce、単調増加sequence、rate limitを設ける。
- 同じsequenceの再送は同じ応答を返すか無視し、処理を重複させない。
- wire formatとしてbyte order、UTF-8、field length、optional field、C2S/S2C codecをprotocol versionごとに固定し、golden vectorを保存する。
- Moneyは常に`currency_id`と組にし、protocol versionで固定した明示byte orderのbinary signed int64またはASCII canonical decimal integer stringで送る。clientはserver確定minor integerとversion付きdisplay metadataをexact formattingするだけで、経済的roundingや暗黙FXを行わない。
- Paperのraw `byte[]`とFabric typed payloadの対応を明文化し、network threadからPaper main thread/Fabric render threadへ安全にhandoffする。
- malformed、unknown、oversized payloadを切断または機能無効化し、HUD/actionにはPaper上限より十分小さい用途別上限を設定する。
- 必須handshakeはconfiguration phaseのPaper configuration taskとして実行し、検証完了までworld参加へ進めない。このgateを公開APIで安定提供できないPaper buildは採用しない。
- handshake中は`PlayerJoinEvent`、join reward、presence、経済・配布session、座標共有を開始しない。configuration再入場時も同じconnection attempt IDで冪等に処理する。
- nonceは古い応答のreplay防止に使い、clientの真正性を証明する秘密鍵とは扱わない。
- HUD stateは約1秒ごとの低頻度同期とevent差分を併用する。
- 画像binaryや大きな会話履歴をplugin messagingへ載せない。
- server main threadでHTTP、AI、画像decode、DB集計を実行しない。

### client未導入・不一致

本企画ではコンパニオンModを必須にする。login後のconfiguration phaseでserverが`hello_s2c`を送り、既定10秒以内に有効な`hello_c2s`を受け取れなければ、world参加前に接続を終了する。未導入、timeout、Mod version不一致、必須feature不足、protocol不一致、`client_contract_id`不一致を区別し、導入先と必要versionをcomponentで表示する。

server更新時は、immutable platform release manifestで明示した互換client契約だけを許容する。必須feature、経済・権限に関わるprotocol、`client_contract_id`が非互換なら縮退させず拒否する。server BOM全体を表す`deployment_id`の差だけでは拒否せず、任意Bridge更新でclient契約が不変なら既存clientを受け入れる。HUD装飾等のoptional featureだけをfeature negotiationで無効化できる。play-phase隔離worldをfallbackにせず、configuration gateを通せないPaper buildは採用不可とする。

## 6. データと永続化

### 初期推奨

身内・単一サーバーのMVPは、local fixed NTFS volume上のSQLiteを`WAL` + `synchronous=FULL`で開始し、`FuguCore.jar`だけをFugu DB全schemaのowner/writerとする。Core内にrepository interfaceを定義し、将来PostgreSQLへ移行可能にする。schema migration、maintenance、recovery、採用済みcontrol契約とoperation control contextの永続化もCoreだけが実行し、Bridgeと外部controllerへDB credentialや直接read/write経路を与えない。SMB/NAS、OneDrive等の同期directory、network filesystemへ稼働DBを置かない。

- schema migrationとversion管理
- 採用済み`deployment_id` / `control_epoch`、operationごとのadmission control context、遷移結果
- transaction IDの一意制約
- idempotency keyの一意制約
- append-onlyな会計posting
- account balance projectionとpostingの同一transaction更新
- hold/capture/releaseとoperation status
- entitlement、claim attempt、escrow、補償状態
- policy versionと適用履歴
- player privacy設定

### Money schema・API・migration契約（D-018）

canonical amountはJava signed 64-bit `long`、SQLite `STRICT` tableの`INTEGER`とし、canonical列への`REAL`/TEXT混入を拒否する。単位は`currency_id`固有のminor unitで、基軸通貨は`scale=2`（1 major = 100 minor）とする。全Money fieldに`currency_id`を必須とし、Java DTOは`currency_id` + `long amount_minor`、JSONはASCII canonical decimal integer string、binary protocolは明示byte orderのsigned int64または同じcanonical integer stringとする。DB/API/JSON/custom payload/configのcanonical amountにfloating pointを使わない。

currency registryの`currency_id`、scale、minor unitの意味、`amount_contract_version`は作成後不変でIDを再利用しない。表示名、symbol、安全上限等はversion付きmetadata/policyとして変更でき、operationへ適用versionを記録する。scale変更は新しい`currency_id`を作るschema/data migrationと明示conversion operationでのみ行い、既存postingを`UPDATE`したり新scaleで再解釈したりしない。旧currencyのpostingは元contractのまま監査・rebuild可能に保つ。

外部operationの`amount_minor`は正のASCII canonical decimal integer magnitudeだけを受理し、負数、zero/`-0`、小数表記、scientific notation、先頭`+`、不要な先頭zero、grouping/locale comma、空白、Unicode数字、文字数/設定上限超過を拒否する。command/GUI等の人間向けmajor-unit入力だけはlocale非依存のASCII decimalを対象currencyのscaleへ`RoundingMode.UNNECESSARY`で完全変換できる場合に受理し、Bridge/command handlerでinteger minorへ正規化してからCore serviceへ渡す。負数、zero/negative zero、NaN/Infinity、sub-minor、scientific notation、先頭`+`、grouping/locale comma、空白、Unicode数字、過長、上限超過と表示用format済み文字列の再入力を拒否する。signed `delta_minor`はCoreだけが生成し、`Long.MIN_VALUE`を到達不能にする。Java演算は`Math.addExact`/`subtractExact`/`negateExact`、quantity×price、rate、posting合計はbounded `BigInteger`と`longValueExact`を使う。

postingはoperation内でcurrencyごとにsigned delta合計0とし、SOURCE/SINKにも明示system account legを持たせる。異なるcurrencyを相殺せず、派生tax/fee summaryとbalance projection/cacheを正本にしない。canonical監査へSQLite `TOTAL()`、`REAL` cast、floating aggregateを使わず、`SUM`は64-bit内を証明したbounded queryだけ、長期/全台帳はbounded page + Java `BigInteger`で集計する。

currency/account種別ごとにmax balance、request principal、leg、operation total、hold、tax/fee/payout、leg count、player/reason別・server/currency別日次SOURCE発行、rate、入力長上限を設定する。amount configはminor integer stringとする。起動/`ACTIVE`前に既存値、上限間関係、overflow headroom、Vault round-trip安全帯を検証し、不適合時はclampせず拒否する。overflow、currency別不均衡、`REAL`混入、scale/contract metadata mismatchはinvariant violationとしてD-017/D-011のfail-closedへ送る。

暗黙FXを禁止する。exchange専用operationにsource/destination currency/amount、quote ID/expiry、上限付きrational rate/version、rounding rule、fee leg、residual ruleを記録し、各通貨のpostingを別々にbalanceさせる。

`CurrencyCore`のimmutable postingを残高・金融履歴の唯一の正本とする。現在残高はpostingから再構築可能なprojectionであり、他plugin、Bridge、管理者による直接DB更新を禁止する。`VaultUnlocked`と`FuguVaultBridge.jar`はCoreのversion付きCurrency service APIへの互換入口だが、D-017に適合するreadまたは非同期write経路だけを対象とする。main thread同期writeしか使えない製品は製品別Bridgeで安全に非同期化できなければ非対応とし、別のeconomy providerを同時登録しない。

### SQLite runtimeとdurability契約

`FuguCore.jar`内に、通常業務とcontrol taskを一つの順序へ直列化するDB writer executorを1本だけ置く。専用writer connectionも長寿命の1本だけとし、connection poolへ入れずwriter thread以外から使わない。D-016のcontrol契約採用、epoch fence、writer barrier、障害分類、shutdownは、通常業務queueとは別の予約枠または優先control laneを通すが、consumer/writerを増やさない。第二Core/Paper process、SQLite CLI、DB viewer、backup agent等による外部writeを禁止する。posting、balance、operation、entitlementを別SQLite fileへ分割せず、同じ原子的transactionを必要とするstateは同じFugu DBへ置く。

Paper main threadは件数、概算memory byte、最大queue ageを持つbounded queueへimmutable commandを渡すだけとし、DB read/write、COMMIT、checkpointを実行または同期的に待たない。commandへPlayer、World、Inventory等のlive objectを保持せず、DB完了後のMinecraft side effectだけをPaper schedulerでmain threadへ戻す。transaction中にPaper API、外部plugin、HTTP、player応答を待たない。readは少数・boundedなread executor/connectionへ分離し、connectionごとに`query_only=ON`、有限deadlineを設け、DML/DDL/checkpointとwriteへの昇格を禁止する。

queueには件数と概算byteのhard cap、high-watermark、operation deadlineを必須とする。high-watermarkでは新規stateful admissionを抑制し、full時は`CORE_BACKPRESSURE`等を即時返して購入、報酬、claim等をside effect前に拒否する。別のmemory queueやschedulerへ移して遅延実行しない。queue投入はdurable acceptanceではなく、`operation_id`とcontrol contextを含むoperation行がSQLiteへCOMMITされた後だけ、業務commit前のdurable受付を`operation_status=PENDING`と呼べる。writer進行停止、oldest-age超過、連続fullが設定された有限監視期間を超えた場合はD-011/D-016のmaintenance経路へ昇格する。

各command/transactionには設定可能な有限のwall-clock deadline、最大statement数、最大変更row数、最大入力/生成byteを設け、単一operationがwriterやD-016のepoch fence/barrierを無制限に占有しないようにする。上限超過はCOMMIT前にrollbackしてoperation単位で拒否し、途中までを別transactionへ自動分割して部分成功させない。正当に大きいmigration、projection再構築、salvage等は通常業務queueへ載せず、local `MAINTENANCE`の専用scopeでchunk単位のcheckpoint/resume状態を永続化し、各chunkにも有限上限を適用する。具体値は実機負荷試験で固定し、platform config/manifestで監査可能にする。

write transactionは原則`BEGIN IMMEDIATE`で競合を早期検出し、idempotency、残高、業務状態をwriter内で再検証する。D-016のcontrol契約採用と業務writeを同じsingle-writer順序に置き、COMMIT直前のepoch fenceからCOMMIT完了までの間に別epochを採用できないbarrierを維持する。SQLite `COMMIT`が正常終了した後だけAPI/Futureを成功完了する。queue投入、SQL実行途中、commit要求前に成功を返さない。`operation_status=PENDING`応答も対応operation行のCOMMIT後だけ返す。caller timeoutまたはresponse喪失後はoperation ID/idempotency keyでstatusを照会する。COMMIT成否不明時は通常失敗としてblind retryせず、まず共通gateを閉じる。DB接続復旧後にoperation行、idempotency結果、posting/entitlementを照合し、それでも確定不能な場合だけ新しい監査transactionで`operation_status=UNKNOWN`を永続化する。障害中のmemory上のUNKNOWN表示をdurable分類済みとは扱わない。

起動時のlocal `MAINTENANCE`で全connectionの実効設定をquery-backし、少なくとも`journal_mode=WAL`、`synchronous=FULL`、`foreign_keys=ON`、有限`busy_timeout`を確認する。`wal_autocheckpoint=0`とし、Core管理checkpointを使用する。read connectionには`query_only=ON`を確認し、shared cacheを使わない。SQLite JDBC/native artifactのversion/hash、実行時`sqlite_version()`、compile optionsをplatform manifestへ固定し、必須PRAGMA不一致なら`ACTIVE`を拒否する。`busy_timeout`と独自retryの合計wall-clock budgetを有限にし、二重の長時間待機や無限retryを禁止する。

通常checkpointはmain threadやCOMMIT callerで行わず、writer executor上のtransaction外で`PASSIVE`を実行する。WAL bytes/frames、commit数、disk free、checkpointの`BUSY`・進捗・所要時間を監視する。`RESTART`/`TRUNCATE`はmaintenanceでread pool停止とwriter drain後に有限timeout付きで行う。`journal_size_limit`は縮小目標であってhard capではない。DB、Windows TEMP、snapshot出力先の空き容量にsoft/hard reserveを持たせ、soft割れでは重い集計・online backupを抑制してcheckpointを確認し、hard割れ、WAL hard threshold到達かつcheckpoint進行不能では新規admissionを閉じてD-011へ移る。

失敗は次のように分類する。

- 残高不足、validation、既知idempotency/unique conflictはoperation単位で終了する。
- 主にtransaction開始前の`SQLITE_BUSY`だけを、未commitが確証でき、同じoperation ID/idempotency key・同じ`control_epoch`・deadline内である場合に限り、回数と総時間が有限のbackoff付きretry対象とする。
- `SQLITE_LOCKED`、`SQLITE_BUSY_SNAPSHOT`、read connectionからのwrite、複数writer検出は実装/接続契約違反として隠さず、反復時はmaintenance対象とする。
- `SQLITE_FULL`、`SQLITE_IOERR_*`、想定外の`READONLY`/`CANTOPEN`、`CORRUPT`/`NOTADB`、writer死亡、connection再確立不能、COMMIT outcome不明、PRAGMA不一致、integrity/FK/ledger invariant不一致、disk hard reserve割れは新規admissionを閉じ、D-011/D-016へ即時昇格する。

`CORRUPT`/`NOTADB`時は原本と`-wal`/`-shm`を保全し、原本上で自動VACUUM/REINDEXや上書き修復を行わない。復旧は監査付きの新規DBへのsalvage、またはD-010の同一backup epochから全storeを一式restoreし、DBだけを過去へ戻さない。通常起動は`quick_check`と`foreign_key_check`、完全な`integrity_check`はmaintenance、障害復旧、定期検査で使い分ける。稼働中の`.db`、`-wal`、`-shm`を削除、移動、個別raw copyせず、online snapshotはSQLite Online Backup API等をbackgroundで使う。Defender/backup toolの干渉は実機試験し、必要な除外はDB directoryへ狭く限定する。

`FULL`はWindows VFSへ永続化要求を出すが、storage firmware、controller cache、filesystem/OS障害まで絶対保証しない。D-010のbackup、restore rehearsal、corruption recoveryを引き続き必須とする。初期からPostgreSQLへ変更するtriggerは、複数Paper/Core writerまたは複数host、remote DB、HA/replication/PITR・強いrole分離が必要になった場合とする。実測では、最適化後もcommit p99/queue ageがSLOを継続超過する、通常負荷でbackpressure拒否やcheckpoint starvation/WAL hard thresholdが反復する、backup/restoreがRTO/RPOを満たさない、Windows file-lock干渉でmaintenanceが反復する場合を移行判断とする。移行後もCore単独transaction owner、idempotency、D-016 fencing、commit前成功禁止、成否不明時のstatus照会を維持する。

### entitlement lifecycle（D-023）

`claim_status`はclaim attemptの進行だけを表す。claim開始前のmailbox待機・取消・期限切れは別namespaceの`entitlement_status` v1で表す。

- `AVAILABLE`: postingと同一transactionで発行済みのclaim可能な受取権。mailbox viewの正本。claim attempt未開始、または完了していない場合もここへ留める。
- `FULFILLED`: 対応claimが`claim_status=CLAIMED`へ収束した受取権。再claimしない。
- `CANCELLED`: typed cancel/repairにより未受取のまま無効化。既にactiveな`CLAIMING`/`DELIVERED`がある場合は先にclaimを`UNKNOWN/QUARANTINED`へ隔離してから取消する。
- `EXPIRED`: `expires_at`到達後に未`FULFILLED`のまま失効。期限未設定の受取権はexpireしない。

規則:

1. entitlement発行時は必ず`entitlement_status=AVAILABLE`で作成し、この時点ではclaim rowを作らない。
2. 同一`entitlement_id`に対するactive claimは最大1つ（`CLAIMING`/`PENDING_RETRY`/`DELIVERED`）。同時claimは一意制約で拒否する。
3. `AVAILABLE`からのみclaim開始を許可し、開始時に`claim_status=CLAIMING`のattemptを作る。`entitlement_status`はclaim完了まで`AVAILABLE`のまま維持する。
4. claimが`CLAIMED`へ収束した同一transactionでだけ`AVAILABLE`→`FULFILLED`とする。
5. Bridgeは`entitlement_status`/`claim_status`を書けず、Core service API経由のtyped operationだけが遷移する。
6. mailbox列挙は`entitlement_status=AVAILABLE`を正本とし、claim attemptの有無は補助表示に限る。

### claim handoff

DBの受取権とMinecraftのplayer inventoryは同じtransactionにできないため、次の段階的handoffを使う。

1. `entitlement_status=AVAILABLE`のentitlementからclaimを開始し、`claim_status=CLAIMING`へ遷移して一意な`claim_attempt_id`を保存する。
2. itemへ一時的なFugu受取票を付与し、短時間のinventory lock中にmain threadで投入する。
3. playerdataの保存barrierを通過後、DBを`claim_status=DELIVERED`へ更新する。
4. 受取票を除去して再保存し、DBを`claim_status=CLAIMED`へ更新し、同じtransactionで`entitlement_status=FULFILLED`へ遷移する。
5. 再起動時はDB状態、受取票、control contextを照合する。投入済みを確証できる場合は旧attemptを再commitせず監査付きreconciliationで完了状態へ収束させ、再発行しない。旧epochで安全な収束を証明できない場合や判定不能時は`claim_status=UNKNOWN/QUARANTINED`へ移して自動再発行しない。

Paper 26.2でplayerdata保存完了を確証できるかを実機spikeし、確証できない経路はmanual reviewへ移す。本方式は厳密な単一transactionではなく、受取票と保存barrierによる実質一回配布を保証目標とする。

### backup epoch

日常のオンラインsnapshotと、災害復旧用の完全停止backupを分ける。ここでいうbackup epochは復元対象一式のIDであり、D-016の`control_epoch`とは別field・別用途にする。

- オンラインsnapshotはSQLite Online Backup API等の各store固有手段を使い、監査・軽微な復旧用とする。これ単体をserver全体の復元点とは呼ばない。
- 正式な復元点ではD-016のmaintenance遷移を完了し、`control_transition_status=MAINTENANCE_READY`、未完了operation/claimの永続分類、world/playerdata/第三者plugin quiesceを確認してからPaperを完全停止する。process停止だけ、または`control_transition_status=STOPPED_UNVERIFIED`を正常drainの代用にしない。
- 停止後にworld、playerdata、Fugu DB、全plugin DB、設定、全JAR、immutable platform release manifestと採用済みcontrol契約、およびcontroller durable storeのhash付きcopyを同じbackup epoch IDで保存し、hashを記録する。SQLiteはmaintenance checkpointを必要に応じて行ったうえでwriter/read connectionの正常closeを必須とし、checkpoint完了だけをclean closeの代替にしない。close後も`-wal`が残る場合はDB本体のpersistent stateの一部として同じbackup集合へ含める。`-shm`はpersistent contentを持たない再構築可能なWAL indexであり復元正本にせず、復元時は接続を閉じた状態でDBと必要なWALを配置してSQLiteに再構築させる。
- **controller store semantics（D-023）**: cold backup内のcontroller store copyは監査・recovery evidenceであり、game/world/Fugu DB restoreからlive controller high-watermarkへ自動適用しない。live `control_epoch` high-watermarkの正本はcontroller自身の独立durable storeと独立backup/recoveryであり、game restore toolはlive controller storeへの上書きを拒否する。operator recoveryはevidence copyとCore read-only診断から観測最大epochを確認し、全値より大きいepochをcontroller専用recovery手順で再確立する。
- remote upload成功とhash照合が完了するまでlocal copyを削除せず、別媒体に最低2世代を保持する。quota不足やlockによる除外を成功扱いにしない。
- 復元は同じbackup epochの全構成を一式で行い、DBだけ、JARだけ、componentだけを別epochから混ぜない。復元後は残高だけでなくmailbox、claim receipt、escrow、QuickShop、auction、bag、minion batchとpostingを照合する。Paper/Coreは復元された前回`ACTIVE`を採用せずlocal `MAINTENANCE`で起動し、新しい`control_epoch`と明示的解除gateを通す。定期的な復元rehearsalをrelease gateに含める。

### feature policy gate（D-023）

通貨表示名/symbol、安全上限、approval TTL、audit sink grace、privacy retention、stake上限等の運用値はversioned policy schemaへ置き、コード内の推測defaultでproduction `ACTIVE`を成立させない。test/staging fixture policyとproduction policyを分離し、production必須fieldが未設定・不適合なら該当featureだけをfail-closedで停止する。Coreの台帳・mailbox・診断・maintenance経路は維持する。

### 秘密情報

Discord bot token、Kimi API key、DB credential、署名鍵等はD-019どおりservice principalごとに分離し、audience/minimal scope/短TTL/rotation/revocationを持たせる。OS key storeまたはserver外のACL付きsecret fileを優先し、command line、plugin config、Git、chat、log/stack trace、AI prompt、client pack、平文backupへ含めない。backup secretは暗号化して復号keyを別保管し、manifest/auditにはsecret ID/key IDだけを記録する。

## 7. 一括配布

1. `packwiz pack.toml`をclient依存manifestの正本にする。
2. Minecraft 26.2、Fabric Loader、Fabric API、Companion Mod、Simple Voice Chat等のclient artifactのversionとhashを固定する。
3. packwizから`.mrpack`へexportし、そのartifact hashと`client_contract_id`をimmutable platform release manifestへ束ねる。
4. server artifact、external worker契約、DB/config schema、stateful plugin migration情報は`pack.toml`ではなく上位のplatform manifestで管理する。
5. Modrinth AppまたはPrism Launcherでimportできる形にする。
6. 同梱jarごとに再配布可否とlicenseを記録する。
7. 独自ライセンスで再配布不可のjarはpackへ直接同梱せず、許可された配布経路と検証hashをplatform manifestに記録する。

`.mrpack`のimportは継続的な自動更新そのものではない。自動同期が必要ならPrismのpre-launchでpackwiz-installerを利用し、失敗時は古いpackのまま起動させず明示的に停止する。

## 8. 既存製品との責務境界

- DiscordSRV: account link、Discord/Minecraft chat、role同期の正本
- TAB: player list、header/footer、既存placeholder表示
- 外部lifecycle controller: Paper停止中も`controller_desired_state`、`control_transition_status`、期待`deployment_id`、`control_epoch`を永続保持し、認証control APIとprocess start/stopを担当する。Fugu DBへ直接接続せず、単独で`ACTIVE`を成立させない
- `FuguCore.jar`: ControlPlane/共通AdmissionGate、Currency Core、Operation Coordinator、Entitlement/DeliveryとFugu DBのschema/migration/maintenance/recoveryを所有する唯一の中核JAR
- `FuguVaultBridge.jar` + VaultUnlocked: 既存Vault plugin向け互換入口。Coreのversion付きservice APIと共通admissionだけを利用し、Fugu DBへ直接接続しない。D-018どおりBigDecimalは`setScale(..., UNNECESSARY)`後にexact minor変換し、legacy `double`はfinite/positive/`-0.0`拒否の検証後に`BigDecimal.valueOf`からexact変換する。返却もminor→double→minorのround-trip安全帯だけを対応し、未知currencyを基軸通貨へfallbackしない。通常のVault呼び出しには業務idempotency keyやdurable `operation_status=PENDING`応答がないため、既存pluginの業務操作全体まで自動的に冪等にはならない。D-017どおりmain threadでCOMMITを待たず、COMMIT前の楽観的成功も返さないため、製品別Bridgeで非同期化できないwrite経路は非対応とする
- `FuguEconomyGovernor.jar`: Coreのpostingをversion付きservice API経由で参照し、理由分類、税、政策、村人、Price Oracle、分析を担当する。別の会計正本を作らない
- QuickShop-Hikari: 看板、チェスト、店舗作成、価格設定のUX。売買前hookと安定shop ID等のAPIが採用条件
- `FuguQuickShopBridge.jar`: QuickShopの標準決済を停止し、売買をCoreのversion付きOperation serviceへ渡す。Fugu DBへ直接書かない。必要なAPIが不足する場合は内部実装へ依存せず、QuickShop風の看板・チェストshopを自作する
- Jobs provider（Jobs Reborn 5.2.6.6、D-020）: 職業定義、action検出、Jobs XP、Jobs points、GUI/limit/quest。基軸通貨の発行はしない
- `FuguJobsBridge.jar`: `JobsPaymentEvent`（またはQ-055で選ぶ`JobsPrePaymentEvent`）で`CurrencyType.MONEY`を0にし、算出額をCoreのversion付きOperation serviceへ`SOURCE`/`reason_code: jobs_pay`として渡す。eventの`setCancelled(true)`は使わない。Fugu DBへ直接書かない。CoreはJobs APIを参照しない
- AxMinions（1.0.20、D-021）: ミニオン配置・作業・linked chest。MVPはseller/自動売却なし。chunk loaded時のみ。自前H2はbackup epoch参加必須
- 将来`FuguMinionsBridge.jar`: stats観測と後phaseの`MINION_SELL`変換用。CoreはAxMinions APIを参照しない。ミニオン作業へのJobs報酬は既定無効
- AxRewards/Quests: UI、進捗、claim。最終報酬は共通reward adapterへ接続
- LevelledMobs/AuraSkills: mob levelとskill event。独自台帳やcatch-up値をbridge
- Simple Voice Chat/CustomDiscs: 音声transportと音源再生

EssentialsXはhome/teleport等で利用できるが、EssentialsX Economyを基軸通貨providerとして登録しない。`/money`、`/pay`、`/eco`等はFuguへ割り当てるかFugu providerへ正しく委譲することを実機確認し、競合する経済command・signを無効化する。DiamondEconomyは現物連動通貨を別途採用しない限り導入しない。PlayerPointsを使う場合も基軸通貨と別のcurrency/accountとして扱う。Jobs内部pointsは基軸通貨と別物として扱い、shopのVault支払いはQ-056で経路を確定する。

同じ領域を複数製品に管理させない。特に、経済provider、職業製品、ミニオン製品、装備item ID/affix system、scoreboard/nametag、skill systemは各1製品へ統一する。起動時にVaultの登録providerがFuguであることを検査し、別providerの登録、台帳不整合、schema不整合を検知した場合は経済処理を開始しない。

## 8.1 アーキテクチャ・レビュー追跡

初回レビュー（2026-07-25）のP0構造問題はD-005〜D-019で契約解決済み。再照合（2026-08-01）ではD-020/D-021に加え、D-022でvertical slice（S0〜S5）、backup epoch参加store、I-005語義、Jobs intercept/points、ミニオンoffline MVPを閉じた。Canvas `architecture-review` に各指摘の状態を保持する。なお残る未解決はclient信頼境界、少人数匿名aggregate、manual review SLA、非機能budget数値など。

## 9. ライセンス方針

- MIT/Apache/BSD: noticeと条件を保ち、必要なら薄いforkも可能
- GPL: 配布する改変版には対応source、著作権表示、同一license等を満たす
- AGPL: network利用条項も含め個別確認する
- license未指定/All Rights Reserved/有料: 無断改変・再配布を行わず公開API連携だけにする
- 「GitHubでsourceが見える」と「OSS」は同義ではない

候補表のlicenseは採用前にrelease artifactとrepositoryの両方で再確認する。

## 10. 障害と境界条件

### 必須の一般動作

- 任意Bridgeの依存製品が無い、またはCore service API versionが非互換の場合は理由を明示して該当Bridgeと新規入口だけを停止する。`FuguCore.jar`とFugu DBは経済・配布全体の必須依存であり、Bridge停止中も確定済み残高、immutable posting、entitlement/mailboxを保持する。
- 全Bridge、管理command、scheduled/background task、transaction、entitlement、claimはCoreの共通admission gateを通る。仮受理時の`deployment_id` / `control_epoch`をqueue commandへ伝播し、operation行とcontrol contextのCOMMIT後だけdurable受付とする。durable side effectのcommit直前に同じ契約を再検証し、古いepochを拒否する。
- Discord、Kimi、画像gatewayの障害でPaper main threadを止めない。
- timeout後に遅延応答が届いても二重処理せず、epochが古い応答をcommitしない。
- inventory満杯、offline、切断時もFugu管理の非通貨配布はpending entitlementとして保持し、地面dropを既定にしない。
- generic console commandは冪等性や補償だけでなくhuman actorも保持できないため、D-019のFugu state-write authorizationに使わない。currency/item/permission等のauthenticated typed admin API/adapterを使い、raw console、OP、wildcard、RCON、plugin console dispatch、command block/schedulerによる迂回を拒否する。
- 金融postingとentitlementの確定は同じFugu DB transactionで行い、commit後の実inventory投入失敗を課金失敗として巻き戻さない。受取権をpendingに保ち、後続claimで再開する。ただしmaintenance fenceを跨いだclaimは旧epochで継続せず、永続状態をreconciliationして現行epochの新しいclaim attemptとして明示的に再開する。
- 再起動後のpending/escrow/claim attemptはCoreが状態とcontrol contextを照合する。旧epoch、受取票矛盾、外部side effect不明は自動再実行せず、operationは`operation_status=UNKNOWN/QUARANTINED`、claimは`claim_status=UNKNOWN/QUARANTINED`へ移す。
- clockずれに弱い処理はDB時刻と一意なperiod IDで管理する。
- player名ではなくUUID、Discord表示名ではなくDiscord user IDを永続キーにする。

### Fugu DB障害時

Fugu DBへ接続できない、write/read検査に失敗する、D-018のoverflow/currency別posting不均衡/amount列`REAL`混入/scale・contract metadata不一致を含む台帳不変条件が壊れている、migration versionが不一致、またはCoreが未対応の新schema versionであることを`FuguCore.jar`が検知したら、DBをread/writeせず起動を拒否するか、稼働中ならD-011とD-016を一つのfail-closed経路として扱う。

1. Coreの共通admission gateを閉じ、`FuguVaultBridge.jar`を含む全Bridge、管理write、scheduled/background taskの新規stateful操作を明示的な失敗として返す。
2. controllerは`controller_desired_state=MAINTENANCE`と増加後の`control_epoch`を先に永続化し、Coreへfenceを要求する。DB障害でCoreが新epochを採用できない場合も旧epochの操作を許可しない。
3. QuickShop、EconomyShopGUI、送金、ガチャ、カジノ、auction、報酬、mailbox claim、escrow確定等をitem、在庫、権限へ触れる前にcancelする。要求をmemory queueへ保存して復旧後に遅延実行しない。
4. Core/DBが応答する範囲でwriter barrier、in-flight drain、`operation_status=PENDING`/`UNKNOWN`/`QUARANTINED`または`claim_status=PENDING_RETRY`/`UNKNOWN`/`QUARANTINED`への永続分類、world/playerdata/第三者plugin quiesce、invariant検査を上限付きで試みる。
5. 安全なfence/drainを確認できなければcontrollerがPaperをhard-stopし、`control_transition_status=STOPPED_UNVERIFIED`として`controller_desired_state=MAINTENANCE`を維持する。停止だけをD-010 cold backupの準備完了と扱わない。

復旧後もPaper/Coreは`core_local_state=MAINTENANCE`から開始し、自動的に受付を開かない。schema、posting balance、hold、`operation_status=PENDING`/`UNKNOWN`/`QUARANTINED`、`claim_status=CLAIMING`/`PENDING_RETRY`/`DELIVERED`/`UNKNOWN`/`QUARANTINED`、受取票、control contract、Vault provider、Bridge/第三者plugin healthを検査し、D-016の全解除gateとD-019の独立human 2名によるstep-up dual approvalを通した場合だけ`ACTIVE`を明示許可する。time-lock代替は禁止する。外部pluginがVault失敗後も商品・報酬だけを処理する、または共通gate/quiesceへ接続できない場合、そのpluginはadapter完成まで無効化する。

### 性能

- Paper同梱sparkでMSPT、CPU、GC、DB queue age/depth、writer/COMMIT latency、checkpoint、WAL bytes/frames、disk reserveを計測する。
- Paper main threadでDB Future、COMMIT、checkpointを同期的に待たない。
- placeholderを毎tick外部問い合わせしない。
- leaderboardと経済集計はsnapshotを生成し、表示要求ごとに全件再計算しない。
- Discord/APIはbounded queue、timeout、retry上限、circuit breakerを持つ。

## 11. 回帰試験チェックリスト

- clean install、既存data migration、通常停止、強制停止。全起動でlocal `MAINTENANCE`となり、前回`ACTIVE`へ自動復帰しない
- controller/Coreの片側停止、到達不能、認証失敗、`deployment_id`/`control_epoch`不一致・後退時にeffective `ACTIVE`が成立しない
- 全Bridge、管理command、scheduler/background task、transaction/entitlement/claimが共通admission gateを迂回できない
- admission直後、hold後、posting/entitlement commit直前、claim/playerdata side effect前後でepochを更新し、旧epochのcommit拒否と`operation_status`/`claim_status`の`UNKNOWN`/`QUARANTINED`分類を確認
- maintenance遷移の各段階でtimeout/crashを注入し、有限上限、writer barrier、永続分類、第三者plugin quiesceを検証。hard-stopを`control_transition_status=MAINTENANCE_READY`やcold backup成功と誤認しない
- platform manifest改ざん、artifact欠落/hash不一致、必須component/API/schema不一致を外部preflightと明示的`ACTIVE` gateで拒否
- `deployment_id`だけが変わる任意Bridge更新で同じ`client_contract_id`のclientを受理し、client契約変更時だけconfiguration phaseで拒否
- migration各分類の往復/拒否試験、旧Coreによる未対応新schemaのread/write拒否
- `ACTIVE`前かつ新format書込み前の旧bundle復帰と、`ACTIVE`後/新format書込み後のforward-fixまたはD-010 backup epoch一式restore
- Core/JARだけ、DBだけ、componentだけの部分rollbackを運用・自動化の両方で拒否
- join/quit/reconnect、client version mismatch
- SQLite engine/version/compile optionsと`WAL`/`FULL`/foreign key等の実効PRAGMA不一致を`ACTIVE`前に拒否
- `BEGIN`前、write途中、COMMIT直前/直後、response前のJVM kill、破棄可能な同等storage環境でのforced reboot/controlled power-loss。成功応答済みoperationを外部記録と再起動後DBで照合
- DB `BUSY`/`LOCKED`、disk-full/readonly/I/O error、長時間reader、WAL/SHM lock、queue full/writer停止、checkpoint starvation、WAL/disk soft/hard threshold、Defender/backup tool干渉
- command/transactionのwall-clock、statement、変更row、byte上限超過で全体rollbackとなり、部分commitせず、control laneとepoch fence/barrierが飢餓しないこと。maintenance専用chunk処理は中断・再開時も重複適用しないこと
- crash後の`quick_check`/`foreign_key_check`、maintenanceでの`integrity_check`、posting/balance/hold/entitlement/control context invariant。破損時に原本を変更せず一式restoreできること
- 同期Vault writeしか提供しない製品がmain threadをblockまたはcommit前成功せず、製品別Bridgeで非同期化不能ならfail-closed/非対応となること
- Discord rate limit、Kimi timeout、画像decode失敗
- 同時購入、同時入札、GUI連打、packet再送
- D-018共有golden vector/property/fuzz: Long境界/overflow、各limit±1、`0.01`/`0.1`/`0.29`/`0.1+0.2`、nextUp/down、NaN/Infinity/`-0.0`、負数/zero、scientific notation、先頭`+`、comma/空白/Unicode数字、JSON/binary/Vault round-trip
- currency別balanced posting、SOURCE/SINK system leg、deterministic largest remainder、projection rebuild、scale/contract metadata mismatch時の`ACTIVE`拒否、conversion migration後も過去postingの意味が不変であること
- inventory満杯、残高丁度、残高不足、offline受取
- 日付境界、timezone/DST、サーバー時計変更
- backup restore後の台帳照合
- Paper build、Java patch、各plugin更新ごとのsmoke test
- C1: 承認gate対象の全human initiator/approverが外部registryの同じcurrent revision上のauthoritative durable `person_id`へ収束すること、verified binding一意性、person-level dedupを試験し、特権requestを起案も承認もしない通常playerにはproofingを強制しない。human initiatorまたはapproverのcorrelation/evidenceがmissing/stale/unavailable、proofing未完了、競合、split疑い、tombstonedなら起案・承認・実行を拒否する。古いFugu DB restoreが外部`identity_registry_revision`、person correlation、tombstoneを巻き戻さず、旧alias/principalから独立した起案者/approverや独立approverを復活させないこと、merge/rebind/recovery後も削除・再登録を跨いで旧binding/person履歴を検索できること、identity-state mismatch、merge/rebind/recovery、削除・再登録が影響する全sessionと、そのpersonが起案者または承認者として関与する全`UNUSED` approvalを実行前に失効させること、起案者/approver aliasがcurrent `person_id`へcollapseして独立性を満たさないことをnegative/recovery testする
- C2: business mutation直前の同一D-017 writer transactionで、final current-state read/D-016 epoch fence後かつconsume前にpersisted requestの`approval_policy_id`、`approval_policy_version`、`required_approval_count`を含むcanonical execution snapshot/hashを再構築し、persisted request/全approvalへbyte-for-byte照合する。approval後のcapability/session revocation、approver merge/tombstone/conflict、identity revision、manifest/policy/amount contract、approval policy ID/version/required-countの各単独・複合mismatch、deployment/epoch/lifecycle、bound hash、target/amount/count limit、必要件数、同時consume、再利用、rollback、COMMIT unknownを拒否・失効するnegative testを行う。承認後のpolicy ID/version/required-count変更では、影響する全`approval_status=UNUSED` approvalを`CANCELLED`にし、旧requestを再解釈・upgradeせず、新規requestと再承認なしに実行できないことをrecovery testする。全approval consume/execution snapshot/業務変更/audit/outboxのall-or-nothingと、writer transaction中にregistry/IdP/controller/HTTPへexternal callしないこと、同一request replayが既存結果だけを返すことを試験する
- C3: restart/boot ID変更、clock rollback/過大forward jump/source不明/continuity不能でapproval/time-lockを失効し、TTL・取消window・30分最小待機を短縮/延長しない
- C4: controller activation storeのCOMMIT成功後response喪失、COMMIT未適用timeout、consume-response間crash、同時retry、status query unavailable/corruptへfault injectionする。blind retry/再activation/1操作超過/session更新・再発行を拒否し、どのcaseでも2つ目のsession/operationが出ず、不明activationを安全に失えること、identity recovery起案の副作用限定、Core DB障害中のcontroller hard-stopを試験する
- C5: checkpoint unset/stale/revoked/signature/audience/algorithm/chain mismatch、sequence/epoch rollback、新key self-bootstrapを拒否し、R3 rotation/R4 trust変更とrestore recovery-chainを試験
- C6: grace allowlist外、local audit/outbox不健全時のleaf revoke、grace後normal APIを拒否し、controller hard-stop/maintenanceだけを残す
- C7: replay journal outage/corrupt/unknown、restart非永続component、restore後旧journal/sessionを拒否して新generationを要求する
- C8: Discord/coordinate/error privacy policy欠落時defaultと、欠落時にもtyped erasureが利用可能でaudit purgeとは分離されることを試験
- C9: exact namespace/version/value serialization、owner-only write、全許可/禁止transitionとterminal、wrong namespace/unknown value・version/case coercion/裸の`Pending`を試験する。Bridge/workerのCore-owned status write、validation前worker `SUCCEEDED`を拒否し、Rewardsのentitlement/claim ID + `claim_status`とCasinoの`casino_wager_status` mappingを確認する。Casinoでは`CANCELLED`/`EXPIRED`を含むexhaustive set、`QUOTED`→`REFUNDED`禁止、stake proofなしのquote-stage `MANUAL_REVIEW`→`PAID`/`REFUNDED`禁止、stake/result/payout/refund/reconciliation evidenceの欠落・mismatch・COMMIT unknown時の遷移拒否、evidence整合時だけのtyped reconciliation、4 terminal value後の遷移拒否をnegative/recovery testする。expiry前の明示取消だけが`CANCELLED`、expiry到達後だけが`EXPIRED`となり、`QUOTED`からの直接遷移はCore journal/idempotency key/全postingと一致するauthoritative no-stake proofを必須とするが`reconciliation_operation_id`を要求せず、`MANUAL_REVIEW`からの収束では同じno-stake proofを参照するimmutable `reconciliation_operation_id`が必須であること、stake proof欠落・照会不能・COMMIT unknown・`operation_status=UNKNOWN/QUARANTINED`をno-stakeと誤認してterminal化せず、欠落・mismatch・unknown時は`MANUAL_REVIEW`に留まることも試験する
- D-019 permission matrix、OP/wildcard/raw console/RCON、service cross-scope、session fixation、secret leak、machine/human gateをnegative/fault testする
