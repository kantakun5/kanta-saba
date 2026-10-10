# Minecraft 26.2 企画台帳

更新基準日: 2026-08-06  
対象: Minecraft Java Edition 26.2 / 身内・少人数サーバー

> **実装の進捗はここに書かない。**  
> いま何が終わったか → [`docs/STATUS.md`](../docs/STATUS.md)  
> 元ルートとの対応 → [`docs/progress/ROUTE-VS-NOW.md`](../docs/progress/ROUTE-VS-NOW.md)  
> 書類マップ → [`docs/README.md`](../docs/README.md)  
> 本台帳（`plans/`）は設計・要件の正本。

## この台帳の使い方

- 新しい案は最初に [INBOX](INBOX.md) へ追加し、既存企画に統合できるかを確認する。
- 「確定」「仮決定」「未決定」を混同しない。未決定事項は [OPEN QUESTIONS](10-OPEN-QUESTIONS.md) に残す。
- 方針は決めたが数値・正式表を飛ばしたものは [一旦飛ばし台帳](11-DEFERRED-BACKLOG.md) に集約する。
- 既存製品は配布ページの対応表だけで採用せず、複製サーバーで回帰試験を通してから固定する。
- 企画の状態は `構想` → `調査済み` → `設計中` → `MVP確定` → `実装中` → `検証中` → `運用` と進める。
- 実装ピン（Paper build / SHA）の最新値は `distribution/artifacts.lock.json` と `docs/STATUS.md` を正とする（下記の「未選定」文は設計当時の残渣になり得る）。

## 共通の確定事項

- サーバー基盤: Paper 26.2 experimental build（運用時は検証済みbuild番号とSHA-256を固定。実buildは未選定）
- 実行環境: Java 25（distribution・patch versionは未選定）
- クライアント: Fabric 26.2の専用コンパニオンModを必須化
- Client配布: `packwiz pack.toml`をclient依存manifestの正本とし、`.mrpack`へ書き出して一括配布
- Platform release: `pack.toml`の上位にimmutable platform release manifestを置き、必須server componentと必須client packを検証済み一括releaseとして固定する
- Release識別子: server BOM全体の`deployment_id`と、configuration handshakeで許容するclient protocol/pack契約の`client_contract_id`を分離する
- 規模: 身内・少人数、単一Paperサーバーを初期対象とする
- 製品選定: 無料・OSS優先。有料・独自ライセンス製品は代替不能な場合だけ提案
- 改造方針: ライセンスが許可する場合のみfork。原則は公開APIによる薄い連携を優先
- サーバー権威: 残高、抽選結果、座標、報酬、取引、進行度は必ずサーバー側を正値とする
- 中核JAR: `FuguCore.jar`を唯一の中核JARとし、Currency Core、Operation Coordinator、Entitlement/Delivery、Fugu DB migration/maintenance/recoveryを収容する
- DB ownership: Fugu DBの全schema/write権限は`FuguCore.jar`だけが所有し、Bridgeと外部controllerはDB credential、SQL、migrationを持たない
- SQLite runtime: 初期Fugu DBはlocal fixed NTFS上の`WAL` + `synchronous=FULL`、Core内single-writer executor/connection、bounded queue、Core管理checkpointとする。Paper main threadでDB I/O/待機せず、SQLite COMMIT後だけ成功を返す
- 経済正本: Core内Currency Coreのimmutable posting。`VaultUnlocked` + `FuguVaultBridge.jar`はD-017に適合するread/非同期write向け互換層で、main thread同期writeは製品別Bridgeで安全に非同期化できなければ非対応
- Amount契約: D-018によりcanonical amountはJava signed `long`/SQLite `INTEGER`の`currency_id`固有minor unit。基軸通貨は`scale=2`。全Moneyにcurrencyを必須とし、floating amount/rate、暗黙rounding/FX、過去postingの再解釈を禁止する
- Posting/演算: operation内をcurrencyごとにsigned delta合計0としSOURCE/SINKにもsystem legを置く。exact arithmetic、bounded `BigInteger`、version付きrate/metadata/policy、deterministic remainder、安全上限とfail-closedを共通契約にする
- 取引境界: Core内Operation Coordinatorが金融postingと非通貨entitlementを同じDB transactionで確定する
- Bridge境界: `FuguVaultBridge.jar`、`FuguCompanionBridge.jar`、`FuguEconomyGovernor.jar`、`FuguDiscordHub.jar`、`FuguJobsBridge.jar`と製品別adapterを薄いJARとし、Coreのversion付きservice APIだけを利用する
- 依存方向: Bridge/機能 → Coreの一方向。CoreはQuickShop、Vault、DiscordSRV、Jobs等の個別製品を参照しない
- Control plane: Paper外controllerがPaper停止中も`controller_desired_state`、`control_transition_status`、`deployment_id`、単調増加`control_epoch` high-watermarkを永続保持し、restart/restoreでも巻き戻さない。Coreが採用済み契約、`core_local_state`、共通admission、writer barrier、Fugu DB operation状態を所有し、controller単独では`ACTIVE`を成立させない
- 起動default/effective ACTIVE: Paper/Coreは毎回新しいepochの`core_local_state=MAINTENANCE`から開始し、前回`ACTIVE`へ自動復帰しない。controller/Core双方の同一control契約と全gateが揃う場合だけ`effective_lifecycle_state=ACTIVE`とし、片側不明・不一致・到達不能、有限heartbeat/lease失効はfail-closed
- Admission/fencing: 全Bridge、管理command、scheduled/background task、transaction、entitlement、claimはCore共通gateを通る。仮受理時に`deployment_id` / `control_epoch`を割り当て、operation行のCOMMIT後だけdurable受付とし、durable side effect直前に現行契約を再検証して旧epochのcommitを拒否する
- 配布: Fugu管理の全非通貨配布を共通entitlement経由にし、実inventory投入はcommit後のclaimとする。claim開始前のmailbox待機はD-023の`entitlement_status=AVAILABLE`を正本とし、任意Bridge停止時も残高、immutable posting、entitlement/mailboxをCoreに維持する
- 障害運用: Fugu DB異常時は新規admissionを止め、epoch fence、writer barrier、上限付きdrain、曖昧operationの永続隔離を行う。safe fence/drain不能ならcontrollerがPaperを`control_transition_status=STOPPED_UNVERIFIED`として停止し、`controller_desired_state=MAINTENANCE`を維持する
- 復元: 日常のonline snapshotとは別に、D-016で`control_transition_status=MAINTENANCE_READY`を確認した完全停止backupだけを正式な災害復旧backup epochとする。`control_epoch`とは分離する。D-023によりcold backup内のcontroller store copyは監査・recovery evidenceであり、game restoreからlive high-watermarkへ自動適用しない
- Release train: 必須server componentと必須client packは検証済みbundleとして一括更新し、任意Bridgeだけをmanifest記載の試験済みCore API/DTO互換範囲内で独立更新できる
- 起動gate: Paper外のpreflight verifierでmanifest/hash/必須artifact/version/API/schemaを検査し、`external preflight` → `maintenance transition/fence/drain` → `verified cold backup` → `bundle配置` → `migration` → `invariant/smoke test` → D-019の独立human 2名によるstep-up dual approval付き`ACTIVE`の順を固定する。D-023のproduction必須policy未設定時は該当featureまたは`ACTIVE`をfail-closedする
- Rollback: migration後のJARだけの差し戻し、DBだけのrestore、component部分rollbackは禁止する。`ACTIVE`後または新format書込み後はforward-fixを原則とし、戻す場合はD-010の同一backup epochを一式restoreしてD-016のlocal `MAINTENANCE`/新`control_epoch`から再開する
- process/trust境界: Paper JAR分割はprocess isolation/security sandboxではなくPaper plugin全体がTCBになり得る。ゲーム状態へ同期アクセスする処理だけをPaper内へ残し、AI、画像・音声検査/変換、MediaGatewayを外部processへ分離する。侵害検出・復旧はexternal audit checkpoint、immutable backup、release manifestを使う
- 特権認可: D-019のdeny-by-default human RBAC + operation/target/currency/amount/件数/lifecycle/期限を限定したcapabilityを採用し、OP、wildcard、Discord role、raw console、RCON、client Mod、GUI確認をFugu authorizationにしない。service principalへhuman roleを付けず、Bridge/worker/bot/CI/controllerごとにcredential、audience、scopeを分離する
- Risk/approval: R0 read-only、R1 safe-side、R2 bounded + step-up、R3 high risk、R4 destructive recoveryに分類する。R0の機密readはtyped scopeで許可された単一対象の閲覧までとし、再配布可能な機密exportは件数・fields・期間・用途・出力先・TTLを上限化したR2以上とする。R1 credential revokeは列挙済みleafだけとし、root/controller/audit keyのrevoke・disable・rotation、列挙済みR3、R2上限超過から昇格した機密export、R4、`ACTIVE`は、起案者を数えず互いにも別人のhuman approver 2名から別々のstep-up approvalを必須とする。controller/Core一致のmachine gateとは別のhuman gateとして双方を要求する
- Time-lock: 第二承認者の代替は、起案者とは別のhuman approver 1名のstep-up approvalを残した上で、非`ACTIVE`・versioned上限内・可逆・事前allowlist済み操作だけに限定し、同じapproverの実行直前step-up、30分以上、別端末/別channel OOB確認、hash再表示、取消期間、外部監査を必須とする。起案者自身のapprovalだけでは開始・完了しない。`ACTIVE`、restore/salvage、identity trust root/recovery binding、audit purge/保持短縮、external audit checkpoint trust変更、controller epoch再確立、通貨mint、高価値・不可逆配布、escrow強制解放、root/controller/audit keyのrevoke・disable・rotationは絶対に代替不可。eligible policy未設定時はfail-closed
- 特権記録/修復: 承認gate対象の全human initiator/approverを、外部identity registryの同じcurrent revision上のauthoritative durable `person_id`へ収束させ、署名付き単調増加`identity_registry_revision`と検索可能なperson/binding/tombstone履歴をFugu DB restoreよりauthoritativeとする。特権requestを起案も承認もしない通常playerにはproofingを強制しない。revision/evidenceをtransaction外のcontrol laneでdurably adoptしてrequest/approvalへbindingする。`approval_policy_id`、`approval_policy_version`、`required_approval_count`をpersisted requestと各approval recordへ保存し、各approvalのcanonical hashへ明示的にbindingする。実行時はbusiness mutation直前の同一D-017 writer transactionでfinal state/epoch fence後にこの3 fieldを含むcanonical execution snapshot/hashを再構築し、persisted request/全approvalへbyte-for-byte照合して、全bound field、`required_approval_count`と一致する正確な`UNUSED`件数/期限/取消、human initiator/approver双方のcurrent authoritative person correlationとactive/eligibility/tombstone/conflict/split evidence、相互独立性、session/revocation、lifecycle、deployment/epoch、revision、manifest/policy/amount contract、current approval policyとのID/version/required-count一致、target/amount/count limitを再検証する。transaction中は外部callせず、起案者を含むcorrelation/evidenceのmissing/stale/unavailable/conflicting/split/tombstonedまたは他fieldとの不一致はmutation前に失効・再起案する。merge/rebind/recovery、削除・再登録、identity-state mismatchは影響sessionと、そのpersonが起案者または承認者として関与する全`UNUSED` approvalを実行前に失効させる。承認後のpolicy ID/version/required-count変更は影響する全`UNUSED` approvalを`CANCELLED`にし、旧requestを再解釈・自動upgradeせず、新規requestと再承認を要求する。再検証後の全approval consume、snapshot、業務変更、audit、outboxだけをall-or-nothingでCOMMITする。durable replay journalはCore/外部controller各正本でfail-closedとし、通常運用のDB直接編集/置換と旧identity/session/approvalの復活を禁止する
- Audit/secret/break-glass: signed checkpoint trustはrestorable Fugu state外へpinしrollback/self-bootstrapを拒否する。sink grace中はversioned allowlistのR0/列挙済みsafe-side R1だけ、終了後はcontroller hard-stopとmaintenanceだけを許可する。break-glass activation JTIの`UNUSED`→`CONSUMED`とimmutable session/result/operation IDをcontroller durable storeの同一transactionでCOMMITし、短命・非renewable・1操作sessionを最大1つだけ発行する。COMMIT/response不明時はblind retry/再発行せずauthoritative statusを照会し、証明不能ならavailability lossを受容してJTIをburnする。identity recoveryは起案/通知だけで権限を変更しない。stateはD-019のclosed namespaced/versioned enumで交換・保存する。`casino_wager_status` v1は`QUOTED/STAKED/RESOLVED/PAID/REFUNDED/CANCELLED/EXPIRED/MANUAL_REVIEW`をexhaustive setとし、quoteはstakeなしにrefundできない。`CANCELLED`はpersisted quote expiry前の明示取消、`EXPIRED`はexpiry到達後に限り、Core operation journal、wager/session idempotency key、全postingを照合してdurable stake不存在をauthoritatively確定できる場合だけ許可する。`MANUAL_REVIEW`は通常automation上terminalで、typed reconciliationもimmutable `stake_operation_id`、`result_evidence_id`、`result_evidence_hash`、`payout_operation_id`/`refund_operation_id`/`reconciliation_operation_id`と対応postingに従う。stake proof欠落・照会不能・COMMIT unknown・`operation_status=UNKNOWN/QUARANTINED`をno-stakeとみなさず、stake proofなしには`PAID`/`REFUNDED`へ進めず、terminal条件を満たすまでは中間状態へ戻さない。`PAID`/`REFUNDED`/`CANCELLED`/`EXPIRED`はterminalとする

## 優先度

- `P0`: 他企画の前提になる共通基盤
- `P1`: 初期サーバー体験に必要
- `P2`: 基盤完成後に追加する主要コンテンツ
- `P3`: 実験性が高く、後から深掘りする内容

## 企画一覧

| ID | 企画 | 主方式 | 優先度 | 状態 | 次の判断 |
|---|---|---|---|---|---|
| 00 | [共通アーキテクチャ](00-ARCHITECTURE.md) | Paper + Fabric + `FuguCore.jar` + thin Bridges | P0 | 設計中 | Paper build、Core service API version、DB schema、claim保存barrierを実機検証。D-023で`entitlement_status`/controller backup/feature policy gateを確定 |
| 01 | [Discord Hub](01-DISCORD-HUB.md) | DiscordSRV + `FuguDiscordHub.jar` + Fabric | P0 | 設計中 | D-067/068通知音・表示固定済み。実ID・AIキー残 |
| 02 | [エンチャント・3リールガチャ](02-ENCHANT-GACHA.md) | EnchantBridge + ガチャ | P2 | 設計中 | D-031カオス全開放。ハント方針D-034済み・ticket％とBridge優先が残件 |
| 03 | [プレイヤーUX・運営表示](03-PLAYER-UX.md) | Paper bridge + Fabric HUD | P1 | 設計中 | D-069〜071ペット・RTP・鏡済み |
| 04 | [ログイン報酬・デイリー](04-REWARDS-QUESTS.md) | 既存導入 + adapter | P1 | 設計中 | ログボD-032・デイリーD-033済み。objective具体表が残件 |
| 05 | [Economy Governor](05-ECONOMY-GOVERNOR.md) | `FuguCore.jar` + `FuguEconomyGovernor.jar` + Kimi worker | P0 | 設計中 | D-051: Kimi方針済み。実キー待ち |
| 06 | [市場・取引・カジノ](06-MARKET-CASINO.md) | 製品別Bridge + Core service API | P2 | 設計中 | D-051株案A済み。AH製品・BJ RTP・実キーが残件 |
| 07 | [RPG・進行・難度](07-RPG-PROGRESSION.md) | 既存導入 + Paper bridge + Fabric | P3 | 設計中 | D-066: ツリー具体は攻撃テストのみ。他スポーク停止 |
| 08 | [ミニオン・バッグ](08-MINIONS-BAGS.md) | AxMinions + 自作 FuguBags | P2 | 実装中 | D-036 自作バッグ着手。ミニオン seller は後phase |
| 09 | [既存製品候補表](09-CANDIDATE-MATRIX.md) | 調査台帳 | P0 | 調査済み | 実機試験結果と製品名を追記 |
| 10 | [未決事項](10-OPEN-QUESTIONS.md) | 意思決定台帳 | P0 | 設計中 | 対話ごとに回答・決定日を追記 |
| 11 | [一旦飛ばし・数値後詰め](11-DEFERRED-BACKLOG.md) | 後詰め作業リスト | P0 | 運用中 | D-025〜034周辺の飛ばし項目を集約 |

## 要件トレーサビリティ

| 原案ID | 要件 | 設計の正本 | 関連する未決事項 | 現在の扱い |
|---|---|---|---|---|
| I-001 | Discord必須連携 | [Discord Hub](01-DISCORD-HUB.md) | Q-012 | D-042: membership＋link、即kickなし、fail-soft |
| I-002 | Minecraft/Discord会話catch-up | [Discord Hub](01-DISCORD-HUB.md) | Q-010、Q-011、Q-054 | D-059: MC＋鯖情報＋雑談＋VC付随。実ID待ち |
| I-003 | Discord状態をTAB表示 | [Discord Hub](01-DISCORD-HUB.md)、[Player UX](03-PLAYER-UX.md) | Q-013 | D-042: linked MCのみ・opt-out・VC中のみ |
| I-004 | Discord絵文字の双方向表示 | [Discord Hub](01-DISCORD-HUB.md) | Q-014 | D-042: 動的・animated既定ON |
| I-005 | 双方向画像添付 | [Discord Hub](01-DISCORD-HUB.md) | Q-014 | D-042: clipboard MVP・click-to-load |
| I-006 | Soundboard角笛 | [Discord Hub](01-DISCORD-HUB.md) | Q-015 | D-050: CDなし・音量可・32blk |
| I-007 | チャット着信通知音 | [Discord Hub](01-DISCORD-HUB.md)、[INBOX](INBOX.md) | Q-016 | D-067: 他ユーザーのみ・既定ON・`/chatsound` |
| I-008 | 連携済みchat表示の固定化 | [Discord Hub](01-DISCORD-HUB.md)、[INBOX](INBOX.md) | Q-017 | D-068: `MC名:username(薄):本文`（フレンド追加用） |
| I-010 | 任意itemへのenchant | [Enchant/Gacha](02-ENCHANT-GACHA.md) | Q-033 | D-031: ブロック/食料可・意味不明OK |
| I-011 | 3リールガチャ | [Enchant/Gacha](02-ENCHANT-GACHA.md) | Q-030〜Q-034 | D-026〜031確定。カオス全開放 |
| I-020 | 座標shareとprivacy | [Player UX](03-PLAYER-UX.md) | Q-020、Q-023 | D-044: 初期public・approximate100。party後 |
| I-021 | error通知とTPS HUD | [Player UX](03-PLAYER-UX.md) | Q-021、Q-023 | D-046: errorはOP受け。D-044: TPSもOPのみ |
| I-022 | money HUDと資産ranking | [Player UX](03-PLAYER-UX.md) | Q-021、Q-022 | D-044: ふぐコインHUD・cash top10・opt-out |
| I-023 | 死亡時の有料アイテム保持 | [Player UX](03-PLAYER-UX.md)、[Economy Governor](05-ECONOMY-GOVERNOR.md) | Q-024 | D-035/050: 選択・80%・48h・死亡地点drop |
| I-030 | ログイン報酬 | [Rewards/Quests](04-REWARDS-QUESTS.md) | Q-040 | D-032/050: 2時・GUI・連続+累積・保持90日 |
| I-031 | デイリーチャレンジ | [Rewards/Quests](04-REWARDS-QUESTS.md) | Q-041 | D-033: 共同/簡単/変化球75。お題例追加済み。N待ち |
| I-032 | 連続接続ボーナス | [Rewards/Quests](04-REWARDS-QUESTS.md) | Q-042 | D-056: 15分=150／60分=ticket1。cap upgrade可 |
| I-040 | 村人通貨化 | [Economy Governor](05-ECONOMY-GOVERNOR.md) | Q-053 | D-049: 個数寄せ→残差コイン。独自GUI・割引 |
| I-041 | AIによる動的価格 | [Economy Governor](05-ECONOMY-GOVERNOR.md) | Q-052、Q-054 | D-051: K2.7・キー随時・月$10〜20。実キー待ち |
| I-042 | inflation/格差/職業balance | [Economy Governor](05-ECONOMY-GOVERNOR.md) | Q-051〜Q-052 | D-050: Jobs bracket・取引2%・basket5品 |
| I-050 | 直接取引とauction | [Market/Casino](06-MARKET-CASINO.md) | Q-060、Q-061 | D-055: AH第一試験・資格維持・延長+15s |
| I-051 | カジノ | [Market/Casino](06-MARKET-CASINO.md) | Q-062 | D-054: BJ規則確定。コイントス手数料0 |
| I-052 | リアルタイム株価取引 | [Market/Casino](06-MARKET-CASINO.md)、[Economy Governor](05-ECONOMY-GOVERNOR.md) | Q-063 | D-051: 案A・0.5%・初期allowlist・初期から。実キー待ち |
| I-060 | 極端ポーション | [RPG Progression](07-RPG-PROGRESSION.md) | Q-070 | D-043: 種類拡充・negativeも2倍。数値待ち |
| I-061 | craftごとのrandom affix | [RPG Progression](07-RPG-PROGRESSION.md) | Q-071 | D-043: 最低1・repair維持 |
| I-062 | 生涯XPルーン | [RPG Progression](07-RPG-PROGRESSION.md) | Q-072 | D-066: **攻撃のみテスト確定**・他は停止 |
| I-063 | 日数mobと後発救済 | [RPG Progression](07-RPG-PROGRESSION.md) | Q-073、Q-074 | D-043: 稼働日のみ・明示catch-up |
| I-064 | 作業台レベルとレアaffix | [RPG Progression](07-RPG-PROGRESSION.md) | Q-075、Q-071 | D-043: 個人・craft回数・weight |
| I-065 | 協力ハント（ジャイアントゾンビ等） | [RPG Progression](07-RPG-PROGRESSION.md)、[Enchant/Gacha](02-ENCHANT-GACHA.md) | Q-076 | D-058: Mythic Free優先・鯖向け調整 |
| I-070 | ミニオン改造 | [Minions/Bags](08-MINIONS-BAGS.md) | Q-082 | AxMinions採用（D-021）。自動売却は後phase。offline詳細待ち |
| I-071 | rarity付き大容量bag | [Minions/Bags](08-MINIONS-BAGS.md) | Q-080、Q-081 | **自作 FuguBags**（PB不採用: license未指定＋stack 1024不足） |
| I-080 | 管理者・特権操作trust model | [共通アーキテクチャ](00-ARCHITECTURE.md)、[D-019](10-OPEN-QUESTIONS.md)、[D-023](10-OPEN-QUESTIONS.md) | D-019の意図的未決値 | risk-tiered capability、独立human 2名、限定time-lock、外部auditを確定。feature policy未設定時fail-closed（D-023） |
| I-090 | ペット装備 | [Player UX](03-PLAYER-UX.md)、[INBOX](INBOX.md) | Q-090 | D-069: 装備＋抱っこ／リュック。馬系なし |
| I-091 | 地上ランダムTP | [Player UX](03-PLAYER-UX.md)、[INBOX](INBOX.md) | Q-091 | D-070: 再探索・500コイン・CD3分 |
| I-092 | 魔法の鏡（テラリア風） | [Player UX](03-PLAYER-UX.md)、[INBOX](INBOX.md) | Q-092 | D-071: 店5万・使用1500 |

意味変更を確定しない。設計上の初期推奨が原案を狭める場合は、関連Qの回答を得るまで「MVP確定」へ進めない。

## 推奨する実装順

体験マイルストーン（D-022）: **S0** Paper/Java/Fabric+release骨格 → **S1** controller+`FuguCore` → **S2** Companion handshake+座標/read-only HUD → **S3** VaultBridge+通貨reward+mailbox → **S4** Discord必須リンク+双方向chat（画像は後） → **S5** JobsBridge+AxMinions（sellerなし） → 以降QuickShop/ガチャ/市場/AI。AI・動的価格・実画像uploadはS4より後。

実装がこの順のどこまで薄く到達したかは [`docs/progress/ROUTE-VS-NOW.md`](../docs/progress/ROUTE-VS-NOW.md)（進捗％は書かない）。

詳細工程:

1. Paper 26.2候補buildでconfiguration-phase payload、task保留、timeout、world参加前disconnectをspikeし、対応build・Java 25・Fabric client・`packwiz pack.toml`を固定する。（S0）
2. immutable platform release manifestのschema、BOM参加区分、`deployment_id`/`client_contract_id`生成規則と、Paper外のpreflight verifierを実装する。（S0）
3. Paper外controllerのdurable storeと認証control APIを実装し、`controller_desired_state`、期待`deployment_id`、単調増加`control_epoch` high-watermark、`control_transition_status`をPaper停止中も保持する。restart/restoreでepochを巻き戻さず、controller state喪失時はfail-closed recoveryを要求し、controllerへFugu DB credential/write経路を与えない。（S1）
4. D-019のhuman principal/person dedup、approval atomic consume、clock continuity、durable replay journal、checkpoint trust/sink grace、break-glass、privacy feature gate、namespaced stateを先に契約化する。principal × scope × channel × lifecycle matrixとC1-C9 negative testを実装の入力にする。その上で`FuguCore.jar`のversion付きservice API、唯一のFugu DB schema/writer境界、共通admission gate、control契約採用、writer/commit fenceを実装し、Currency/Entitlement、同一transaction commit、claim receipt、分類付きmigration/recovery、未対応schema起動拒否を含める。（S1）
5. D-018のimmutable currency registry、`long`/SQLite `INTEGER` amount schema、canonical parser/wire DTO、currency別balanced posting、exact arithmetic/集計、rate/rounding/remainder、limits/config admission、明示FX、amount contract migrationをCoreへ実装する。Core/Vault Bridge/Companion/config parserの共有golden vectorを先に固定する。（S1）
6. D-017のSQLite single-writer executor/connection、通常/予約control lane付きbounded queue、command/transaction処理量上限、read executor、`WAL`/`FULL`等の実効PRAGMA検査、COMMIT後成功契約、Core管理checkpoint、WAL/disk guard、error分類/status照会を実装する。同期Vault writeを楽観的成功で回避せず、非同期化不能な製品を非対応にする。（S1）
7. D-016の`新規admission停止` → `epoch更新/fence` → `writer barrier` → `上限付きdrain` → `永続分類` → `world/playerdata/第三者plugin quiesce` → `invariant` → `control_transition_status=MAINTENANCE_READY`を実装し、各段階へfault injectionする。safe確認不能時の`control_transition_status=STOPPED_UNVERIFIED` hard-stopも実装する。（S1）
8. `external preflight` → `maintenance transition` → D-010 `verified cold backup` → `bundle配置` → `migration` → `invariant/smoke test` → 明示的`ACTIVE`のD-015 release state machineを実装し、部分rollbackと自動ACTIVE復帰を拒否する。`ACTIVE`はD-019の独立human 2名によるstep-up dual approvalとD-016のcontroller/Core machine gateの双方を要求し、time-lock代替を禁止する。正式cold backupにはD-022どおりFugu DB、world/playerdata、manifest、controller store、`plugins/Jobs/`、`plugins/AxMinions/data/`等を含める。（S1）
9. `FuguCompanionBridge.jar`の必須Mod/`client_contract_id` gateを成立させ、未導入・不一致clientが`PlayerJoinEvent`へ到達せず、`deployment_id`だけの変更では拒否されないことを確認する。座標共有とread-only HUDを載せる。（S2）
10. VaultUnlocked + `FuguVaultBridge.jar`をCore service APIと共通admissionへ接続し、D-018 exact conversion/round-trip安全帯を検証して競合provider/commandとBridgeからのDB直接接続を排除する。通貨1種のreward + mailboxで縦通しする。（S3）
11. QuickShop API spikeを行い、`FuguQuickShopBridge.jar`を実装する。不適合なら同等の看板・チェストshopを別Bridgeとして自作する。（S5以降）
12. `FuguDiscordHub.jar`からDiscordSRVの必須アカウントリンクと双方向チャットを成立させる。実画像uploadはI-005として別マイルストーン（Discord P3、S4より後）。（S4）
13. Jobs Reborn + `FuguJobsBridge.jar`（D-020/D-022: `JobsPaymentEvent` MONEY=0）をCoreへ接続する。CMILib+26.2 smoke必須。（S5）
14. ガチャとカジノを共通の支払い・entitlement・監査・epoch fencingへ接続する。
15. RPG進行、日数難度、AxMinions（sellerなし、D-021/D-022）、バッグを順次追加する。（S5にAxMinions基本導入を含めてよい）
16. 最後にKimiをread-only proposal-only service principalとして接続し、shadow運用を経てD-019のrisk tier、capability、human approval flowを有効化する。AI、Discord bot、worker自身を承認者にしない。

## リリースゲート

各機能は最低限、通常操作に加えて次を通すまで運用へ入れない。

- Paper起動前の外部preflightがplatform manifest、全hash、必須artifact、lifecycle controller/control API/store schema、Core/Bridge version/API/DTO/schema、worker契約を検証し、失敗時に起動または`ACTIVE`遷移を拒否すること
- 外部controllerがPaper停止中も`controller_desired_state`、`control_transition_status`、期待`deployment_id`、単調増加`control_epoch` high-watermarkを独立して永続・backupし、restart/game restoreで巻き戻さず、Fugu DBへ直接writeしないこと。controller state喪失・破損は`ACTIVE`を拒否し、read-only診断/監査から最大値を確認するoperator recoveryを要求すること
- clean start、restart、crash recovery、restore後は新しいepochの`core_local_state=MAINTENANCE`となり、前回`ACTIVE`へ自動復帰しないこと。controller/Core片側だけの許可、到達不能、不一致、有限heartbeat/lease失効では`effective_lifecycle_state=ACTIVE`が成立しないこと
- 全Bridge、管理command、scheduled/background task、transaction、entitlement、claimがCore共通admission gateを通り、仮受理時control契約をqueueへ伝播し、operation/control行のCOMMIT後だけdurable受付として、commit直前の旧epochを拒否すること
- SQLite JDBC/native artifact、実行時engine/compile optionsと`WAL`/`FULL`/foreign key等の実効PRAGMAをmanifest・起動時検査し、不一致では`ACTIVE`を拒否すること
- D-018のcurrency registry/amount contract、`long`/`INTEGER` type、currency別balanced posting、SOURCE/SINK system leg、limit/overflow headroom、Vault round-trip安全帯、scale metadataを`ACTIVE`前に検証し、不適合値をclampせず拒否すること
- Core/Vault Bridge/Companion/config parserでLong境界/overflow、limit±1、`0.01`/`0.1`/`0.29`/`0.1+0.2`、nextUp/down、NaN/Infinity/`-0.0`、異常表記、JSON/binary/Vault round-trip、deterministic remainder、rebuild、migration後の過去posting不変を共有golden vector/property/fuzz testで通すこと
- single-writer executor/connectionとbounded queueを維持し、Paper main threadがDB I/O/Future/COMMIT/checkpointを待たず、queue full時はside effect前に拒否し、control task用予約laneが枯渇しないこと
- command/transactionのwall-clock、statement、変更row、byte上限超過を全体rollbackし、部分commitやwriter/control laneの無制限占有を起こさないこと。maintenance専用chunk処理は中断・再開時も冪等であること
- queue投入やSQL途中ではなくSQLite COMMIT正常終了後だけ成功またはdurable `operation_status=PENDING`を返すこと。caller timeout/response喪失はstatus照会し、COMMIT成否不明時はblind retryせずgateを閉じ、DB復旧後の照合で確定不能な場合だけ`operation_status=UNKNOWN`を永続化すること
- `BUSY`の有限retry、disk-full/readonly/I/O error/corruption、writer停止、長時間reader、checkpoint starvation、WAL/disk thresholdをfault injectionし、fail-closed、原本保全、D-010一式restoreを確認すること
- maintenance遷移を`新規admission停止` → `epoch更新/fence` → `writer barrier` → `有限上限付きdrain` → `operation_status=PENDING`または`claim_status=PENDING_RETRY`/`UNKNOWN`/`QUARANTINED`への永続分類 → `world/playerdata/第三者plugin quiesce` → `invariant` → `control_transition_status=MAINTENANCE_READY`の順で実行し、timeoutや応答不明をmemory queueから自動再試行しないこと
- Core/DB応答不能時はcontrollerがPaperを`control_transition_status=STOPPED_UNVERIFIED`としてhard-stopし、`controller_desired_state=MAINTENANCE`を維持すること。process停止を正常drainやD-010 cold backup準備完了と誤認しないこと
- `external preflight` → D-016 `maintenance transition` → D-010 `verified cold backup` → `bundle配置` → `migration` → `invariant/smoke test` → D-019の独立human 2名によるstep-up dual approval付き`ACTIVE`を順守し、それまでjoin・取引を開放せずtime-lockで代替しないこと
- `ACTIVE`解除gateがmanifest/preflight、schema/API、DB invariant、pending/unknown/quarantined operation/claim、Bridge health、必要な第三者plugin quiesce/health、controller/Core契約一致を検証し、自動解除しないこと
- admission停止・quiesce確認不能な第三者pluginを正式cold backup/releaseの成功扱いにせず、Paper完全停止後に安全確認できる場合だけ許容すること
- 必須component不一致は起動/`ACTIVE`を拒否し、任意Bridge不一致は該当機能だけを停止してCore stateを維持すること
- migrationを`backward-compatible`、`verified down-migration`、`irreversible`に分類し、この分類でcomponent部分rollbackを許可せず、旧Coreが未対応新schemaをread/writeせず起動拒否すること
- migration後のCore/JARだけの差し戻し、DBだけのrestore、component部分rollbackを拒否すること。`ACTIVE`後または新format書込み後に戻す場合はD-010の同一backup epochからworld/playerdata/全DB/設定/全JAR/manifestを一式restoreすること
- 再起動、クラッシュ復帰、DB一時切断時に経済・配布が即時fail-closedし、server全体がD-016のmaintenance経路へ移行すること
- 操作途中のログアウト、GUI強制クローズ、連打、二重送信
- inventory満杯、残高不足、権限変更、依存プラグイン無効化
- 同じ要求の再送時に二重付与・二重課金せず、maintenanceを跨ぐ旧非同期operationをcommitしないこと
- online snapshotと完全停止backupを区別し、正式backupではSQLite writer/read connectionの正常closeと残存`-wal`の同一集合保存を確認し、`-shm`へ永続状態を依存せずDB+WALから再構築すること。正式backup epochから一式復元してposting・entitlement・受取票・control契約を照合すること
- 26.2 Paper build更新前後の回帰試験
- client Mod未導入、timeout、版/必須feature/`client_contract_id`不一致をconfiguration phaseで区別して拒否し、`deployment_id`だけの差では拒否せず、`PlayerJoinEvent`やjoin副作用が発火しないこと
- C1: 承認gate対象の全human initiator/approverが外部registryの同じcurrent revision上のauthoritative durable `person_id`へ収束すること、binding一意性、person-level dedupを試験し、特権requestを起案も承認もしない通常playerへproofingを強制しないこと。human initiatorまたはapproverのcorrelation/evidenceがmissing/stale/unavailable、proofing未完了、競合、split疑い、tombstonedなら起案・承認・実行を拒否すること。古いFugu DB restoreが外部`identity_registry_revision`、person correlation、tombstoneを巻き戻さず、旧alias/principalから独立した起案者/approverや独立approverを復活させないこと、merge/rebind/recovery後も削除・再登録を跨いで旧binding/person履歴を検索できること、identity-state mismatch、merge/rebind/recovery、削除・再登録が影響する全sessionと、そのpersonが起案者または承認者として関与する全`UNUSED` approvalを実行前に失効させること、起案者/approver aliasがcurrent `person_id`へcollapseして独立性を満たさないこと
- C2: business mutation直前の同一D-017 writer transactionで、final current-state read/D-016 epoch fence後かつconsume前にpersisted requestの`approval_policy_id`、`approval_policy_version`、`required_approval_count`を含むcanonical execution snapshot/hashを再構築し、persisted request/全approvalへbyte-for-byte照合すること。approval後のcapability/session revocation、approver merge/tombstone/conflict、identity revision、manifest/policy/amount contract、approval policy ID/version/required-countの各単独・複合mismatch、deployment/epoch/lifecycle、bound hash、target/amount/count limit、必要件数、同時consume、再利用、rollback、COMMIT unknownを拒否・失効するnegative testを行うこと。承認後のpolicy ID/version/required-count変更で、影響する全`approval_status=UNUSED` approvalが`CANCELLED`となり、旧requestを再解釈・upgradeせず、新規request作成と再承認なしには実行できないことをrecovery testすること。全approval consume/execution snapshot/業務変更/audit/outboxのall-or-nothingとwriter transaction中にregistry/IdP/controller/HTTPへexternal callしないこと、同一request replayが既存結果だけを返すこと
- C3: process restart/boot ID変更、wall-clock rollback/過大forward jump、clock source不明/continuity不能でpending approval/time-lockを失効し、TTL/取消window/30分最小待機を短縮・延長しないこと
- C4: controller activation storeのCOMMIT成功後response喪失、COMMIT未適用timeout、consume-response間crash、同時retry、status query unavailable/corruptへfault injectionすること。blind retry/再activation/1操作超過/session更新・再発行を拒否し、どのcaseでも2つ目のsession/operationが出ず、不明activationを安全に失えること。identity recovery起案がmetadata/audit/outbox/通知以外を変更せず、Core DB障害中もcontroller hard-stopすること
- C5: checkpoint trust unset/stale/revoked、signature/audience/algorithm/chain mismatch、sequence/epoch rollback、新key self-bootstrapを拒否し、R3 signer rotation/R4 trust変更とrestore recovery-chainを試験すること
- C6: sink grace中はversioned allowlistのR0/列挙済みsafe-side R1だけ、leaf revokeはlocal audit/outbox健全・容量内だけ許可し、grace後はnormal APIを全拒否してcontroller hard-stop/maintenanceだけ残すこと
- C7: durable replay journal key/replay、store unavailable/corrupt/unknown、restart非永続component、restore後旧journal/sessionを拒否して再認証/新generationを要求すること
- C8: Discord raw/summary/attachment/search/buffer/cache/audit/backup、private coordinate、detailed errorのprivacy policy欠落/不適合でdata投入前に収集・処理・read/exportを停止し、retention未設定でbuffer/catch-up停止、座標`hidden`、error deny/redactとなること。policy欠落時もtarget-specific erasureをaudit/outbox付きで受理しaudit purgeと分離すること
- C9: exact namespace/version/value serialization、owner-only write、全許可/禁止transitionとterminal、wrong namespace/unknown value・version/case coercion/裸の`Pending`を試験すること。Bridge/workerのCore-owned status write、validation前worker `SUCCEEDED`を拒否し、Rewardsのentitlement/claim ID + `claim_status`とCasinoの`casino_wager_status` mappingを確認すること。Casinoでは`CANCELLED`/`EXPIRED`を含むexhaustive set、`QUOTED`→`REFUNDED`禁止、stake proofなしのquote-stage `MANUAL_REVIEW`→`PAID`/`REFUNDED`禁止、stake/result/payout/refund/reconciliation evidence欠落・mismatch・COMMIT unknown時の遷移拒否、evidence整合時だけのtyped reconciliation、`PAID`/`REFUNDED`/`CANCELLED`/`EXPIRED`後の遷移拒否をnegative/recovery testすること。expiry前の明示取消だけを`CANCELLED`、expiry到達後だけを`EXPIRED`とし、`QUOTED`からの直接遷移はCore journal/idempotency key/全postingと一致するauthoritative no-stake proofを必須とするが`reconciliation_operation_id`を要求せず、`MANUAL_REVIEW`からの収束では同じno-stake proofを参照するimmutable `reconciliation_operation_id`が必須であること、stake proof欠落・照会不能・COMMIT unknown・`operation_status=UNKNOWN/QUARANTINED`をno-stakeと誤認してterminal化せず、欠落・mismatch・unknown時は`MANUAL_REVIEW`に留まること
- D-019のprincipal × scope × channel × lifecycle permission matrix、OP/wildcard/raw console/RCON、service cross-scope、session fixation、secret leak、machine/human gateをnegative/fault testすること
