# 既存製品候補マトリクス

更新基準日: 2026-08-01

## 判定の読み方

- `導入候補`: 既存機能をそのまま利用する第一候補
- `API連携`: 本体は変更せず、公開APIやeventへ薄いadapterを追加
- `参考/fork候補`: license確認後のforkまたは設計参考。直ちに採用しない
- `新規作成`: 一致する既存製品がない、または安全境界を独自に持つべき
- `保留`: 26.2、license、API、保守性の確認不足

「26.2対応」は配布ページ等の表明であり、本構成全体での動作保証ではない。全候補を複製環境で検証する。

採用artifactは製品名だけで管理せず、正確なversion、正規配布元、SHA-256、license、platform BOM参加区分を記録する。BOM参加区分は`required-server`、`required-client`、`optional-bridge`、`external-worker`のいずれかとし、stateを永続化する製品には別途`stateful: true`、data/config schema version、migration分類、rollback可否を付ける。

- `required-server`: platform release manifestと一致しなければPaper起動と`ACTIVE`遷移を拒否する。
- `required-client`: `packwiz pack.toml`をclient依存の正本とし、platform manifestの`client_contract_id`へ束ねる。
- `optional-bridge`: manifestでversion/hashと試験済みCore API互換範囲を宣言した場合だけ独立更新を許す。不一致時はD-014どおり該当機能だけを停止する。
- `external-worker`: server側adapterと共有する契約versionをplatform manifestへ固定し、artifactを自前deployする場合はそのhashも記録する。
- `stateful: true`: `backward-compatible`、`verified down-migration`、`irreversible`のいずれかをmigrationごとに宣言する。第三者pluginを含め、down-migrationと一式restoreを実機検証していないものは`irreversible`相当として採用判定する。

## 基盤・配布

| 製品 | 用途 | 26.2状況 | License | 判定 | 採用前の確認 |
|---|---|---|---|---|---|
| [Paper](https://papermc.io/downloads/paper) | server基盤 | buildあり、現時点でexperimental | GPL-3.0（特定contributor部分はMIT選択あり） | 導入候補 | build番号/hash固定、Java 25、BOM=`required-server`、D-010一式restore/forward-fix |
| [Fabric Loader](https://fabricmc.net/use/installer/) | client loader | 26.2利用可 | Apache-2.0 | 導入候補 | BOM=`required-client`、実際に配るversion/hashを固定 |
| [Fabric API](https://github.com/FabricMC/fabric-api/releases) | client API | 26.2 releaseあり | Apache-2.0 | 導入候補 | BOM=`required-client`、Companionとの組合せ試験 |
| [packwiz](https://packwiz.infra.link/) | client依存manifest/export | version非依存 | MIT | 導入候補 | `pack.toml`はclient正本のみ。`.mrpack` export、再配布license、hashをplatform manifestへ束ねる |
| [PacketEvents](https://github.com/retrooper/packetevents/releases) | packet操作 | 26.2対応releaseあり | GPL-3.0 | 条件付き | custom payloadだけなら導入しない |
| [ProtocolLib](https://github.com/dmulloy2/ProtocolLib/releases) | 既存plugin依存 | 26.2はdevelopment build系 | GPL-2.0 | 保留 | 必須依存がある場合のみstage試験 |

## Discord・チャット・メディア

| 製品 | 使う機能 | 26.2状況 | License/API | 判定 | 限界・検証 |
|---|---|---|---|---|---|
| [DiscordSRV 1.30.5](https://github.com/DiscordSRV/DiscordSRV/releases) | account link、必須参加、双方向chat、role | 26.x修正あり、26.2候補 | GPL-3.0 / APIあり | 導入候補 | bot intents、rate limit、link DB、JDA version |
| [InteractiveChat 2026.1.1](https://hangar.papermc.io/LOOHP/InteractiveChat/versions/2026.1.1) | item/inventory共有、placeholder | 26.2明記 | GPL系 / APIあり | 導入候補 | chat pluginとのevent順序 |
| [InteractiveChatDiscordSRV 2026.1.1](https://hangar.papermc.io/LOOHP/InteractiveChatDiscordSRV/versions/2026.1.1) | Discordへitem画像、Discord画像/GIF preview | 26.2明記 | GPL系 | 導入候補 | 地図previewでありinline画像ではない、URL制限 |
| [TAB 6.1.0](https://github.com/NEZNAMY/TAB/releases/tag/6.1.0) | TAB、layout、header/footer | 26.2明記 | Apache-2.0 / APIあり | 導入候補 | scoreboard/nametag競合、80 slot上限 |
| [PlaceholderAPI](https://github.com/PlaceholderAPI/PlaceholderAPI/releases) | 既存製品の表示連携 | 26.2 support、experimental注意 | GPL-3.0 | 条件付き | expansionごとのlicense/負荷 |
| [Simple Voice Chat](https://github.com/henkelmax/simple-voice-chat) | client音声transport | 26.2 Paper/Fabric版候補 | source公開だがAll Rights Reserved系、OSS扱いしない / APIあり | 条件付き導入候補 | UDP port、client必須、pack再配布条件、音量/距離 |
| [CustomDiscs](https://github.com/Navoei/CustomDiscs) | 音源をdisc/角笛から再生 | 26.2明記版あり | MIT | API連携 | Soundboard自動取込は独自addonが必要 |
| [minemoji](https://github.com/cinnamondev/minemoji) | 固定emojiとDiscordSRV連携 | 公開版は26.1.2付近、26.2未確認 | Apache-2.0 | fork候補 | 26.2 port、emoji事前登録方式 |
| [BetterHud](https://github.com/toxicity188/BetterHud) | resource-pack HUD | 26.2 snapshot系 | MIT / APIあり | 保留 | 専用Fabric HUDを優先、font競合 |
| [Oraxen](https://docs.oraxen.com/) | 固定glyph/resource pack | 26.2候補あり | release時のlicenseを要確認 | 保留 | 動的emojiには不向き、再配布条件 |
| `FuguDiscordHub.jar` | DiscordSRV bridge、catch-up、presence、emoji/media、Soundboard adapter | 新規 | 自作 | 採用確定 | 薄いBridge。Coreのversion付きservice APIだけを利用し、Fugu DBへ直接接続しない。privacy、保持、SSRF、Discord Terms |
| `FuguCompanionBridge.jar` + Fabric Companion | handshake、inline emoji/image、HUD、keybind | 新規 | 自作 | 採用確定・薄いPaper Bridge | Bridge → Coreのversion付きAPIだけを利用し、Fugu DBへ直接接続しない。image decode、cache、client安全停止 |

## エンチャント・ガチャ

| 製品 | 使う機能 | 26.2状況 | License/API | 判定 | 限界・検証 |
|---|---|---|---|---|---|
| [UberEnchant 8.12.11](https://dev.bukkit.org/projects/uberenchant/files/8474400) | 任意itemへのunsafe enchant、1〜255 | 26.2明記 | GPL-3.0 / source公開 | 導入候補 | 対象外itemでは効果が発動しない場合、他製品との上限一本化 |
| [CustomAnvil](https://hangar.papermc.io/alexcrea/CustomAnvil) | 金床上限・cost・Too Expensive変更 | 26.2明記版あり | GPL-3.0 / APIあり | 条件付き | UberEnchantとの責務重複、金床での競合 |
| [CrazyCrates](https://github.com/Crazy-Crew/CrazyCrates) | crate key、roulette演出の参考 | 26.2 beta表記あり | MIT / APIあり | 参考 | 3列個別停止と合成は標準外 |
| 3リールガチャ | item/enchant/levelを個別poolから抽選 | 一致製品なし | 自作 | 新規作成 | transaction、切断、満杯、確率、天井 |

## 報酬・クエスト

| 製品 | 使う機能 | 26.2状況 | License/API | 判定 | 限界・検証 |
|---|---|---|---|---|---|
| [AxRewards 3.9.1](https://hangar.papermc.io/Artillex-Studios/AxRewards/versions/3.9.1) | 日次/週次claim、GUI、storage | 26.2明記 | MIT | 導入候補 | 外部claim API/event、timezone、二重claim |
| [Quests](https://github.com/PikaMug/Quests) | objective、条件、報酬、repeat | 26.2表記は配布元で差がある | MIT / Custom API | API連携 | 26.2実機、日替わりN件抽選は独自scheduler |
| Rewards/Quests製品別Bridge JAR | 任意command/item/currency/permission/ticketをCore operationへ変換 | 新規 | 自作 | API連携 | version付きCore API、Fugu DB直接write禁止、rewardの冪等性、pending delivery |

## 経済・職業・ショップ

基軸通貨providerは唯一の中核JAR `FuguCore.jar`内のCurrency Coreに確定した。Fugu DBのschema/write、migration/maintenance/recoveryはCoreだけが所有する。外部economy製品は同時登録せず、D-017に適合するread/非同期write範囲のVault互換、運営の一般機能、または不採用時のfallbackとして評価する。職業pluginは**Jobs Reborn 5.2.6.6をD-020で採用確定**。moneyだけ`FuguJobsBridge.jar`経由でCoreへ接続し、第二の職業製品は導入しない。

workspace外の調査資料`Minecraft-26.1.2-plugin-compatibility.md`に記録された製品群は、旧データの移行対象ではなく、運営が使い慣れているため優先的に再評価する製品一覧として扱う。この文書は特定端末の絶対pathへ依存せず、資料を移動する場合もbasenameと内容hashで同定する。サーバーは新規開始であり、互換性・API・安全要件を満たさない製品は置換してよい。

| 製品 | 使う機能 | 26.2状況 | License/API | 判定 | 限界・検証 |
|---|---|---|---|---|---|
| `FuguCore.jar` | Currency Core、Operation Coordinator、Entitlement/Delivery、Fugu DB lifecycle | 新規 | 自作 | 採用確定・唯一の中核JAR | BOM=`required-server`。全schema/write、分類付きmigration/maintenance/recoveryを単独所有。D-017のSQLite `WAL`/`FULL`、single-writer、bounded queue/transaction上限、COMMIT後成功。D-018の`long`/`INTEGER` amount、immutable currency contract、currency別balanced posting、exact arithmetic/limits/FX、version/hash、service API/DTO、DB/config schema、未対応schema起動拒否、DB障害、fault injection |
| [VaultUnlocked](https://github.com/TheNewEconomy/VaultUnlocked) | 既存plugin向けeconomy abstraction | 26.2明記版あり | LGPL-3.0 / API | 採用確定・版固定待ち | economy本体ではない。legacy APIは業務idempotency keyやdurable `operation_status=PENDING`を渡さず、同期writeだけの製品はD-017適合不可の場合がある |
| `FuguVaultBridge.jar` | VaultUnlockedからCore Currency serviceへの互換入口 | 新規 | 自作 | 採用確定・薄いBridge | API version、provider優先度、offline account、失敗応答。BigDecimal=`setScale(UNNECESSARY)`→exact minor、legacy double=`finite/positive/-0.0拒否`→`BigDecimal.valueOf`→exact、minor→double→minor round-trip安全帯、未知currency拒否を試験。`new BigDecimal(double)`/epsilon/暗黙rounding禁止。Fugu DB直接接続、COMMIT前成功/main-thread待機は禁止し、製品別Bridgeで非同期化不能またはexactnessを満たせないwrite経路は非対応 |
| [ExcellentEconomy](https://github.com/nulli0n/ExcellentEconomy) | 外部provider fallback | docs/sourceに26.2記述、artifact照合要 | GPL-3.0 / API | 初期不採用 | Currency Coreと同時登録しない |
| [EssentialsX](https://github.com/EssentialsX/Essentials) | home/teleport等の一般機能 | stableと26.2 branchの差を確認 | GPL-3.0 / eventあり | 経済以外は比較継続 | Economyを正本にせず、競合command/signを無効化またはFuguへ委譲 |
| DiamondEconomy | 現物連動通貨 | 26.1.2対応版あり、26.2再確認 | MIT / Vault provider | 初期不採用 | 現物連動要件がない限り導入せず、Currency Coreと同時登録しない |
| [EzEconomy](https://github.com/ez-plugins/EzEconomy) | 外部provider fallback | 26.2 source/release差を確認 | MIT / API | 初期不採用 | Currency Coreと同時登録しない |
| [Jobs Reborn](https://www.spigotmc.org/resources/jobs-reborn.4216/) `5.2.6.6` + `FuguJobsBridge.jar` | 職業定義、Jobs XP/points、action検出 / 基軸通貨はFugu SOURCE | JARは1.21.11 API・Folia対応。Paper 26.2はQ-057で実機 | GPL-3.0 / API,event | **採用確定（D-020）・Bridge設計中** | 必須CMILib。`JobsPaymentEvent.set(MONEY,0)`でVaultを止めFuguへ投稿（cancel禁止）。二重税・points/shop経路・SHA-256固定はQ-055〜Q-057 |
| [Shopkeepers](https://github.com/Shopkeepers/Shopkeepers) | 管理NPC shop | 26.2明記版あり | GPL-3.0 / API,event | 導入候補 | 本体はitem trade中心、仮想通貨bridgeが必要 |
| [EzShops](https://github.com/ez-plugins/EzShops) | server/player shop、需給価格 | 26.2明記版あり | MIT / API | 比較候補 | `FuguEconomyGovernor.jar`のPrice OracleとCore service APIとの境界 |
| [EconomyShopGUI](https://dev.bukkit.org/projects/economyshopgui) | GUI server shop | 26.2明記版あり | 本体と公開APIのlicenseを再確認 | 条件付き比較 | Vault失敗時に商品処理を進めないこと、Fugu bridge可否、非OSS本体の改造不可 |
| [QuickShop-Hikari](https://github.com/QuickShop-Community/QuickShop-Hikari) + `FuguQuickShopBridge.jar` | 看板・chest shop・価格設定UX + Core operation変換 | 6.2.0.11は26.1.2対応、26.2 artifact要確認 | license世代/API再確認 + 自作Bridge | 条件付き第一候補 | 薄いBridge → Core。決済前cancel、shop ID、lock、在庫fingerprint、標準決済停止をspike。Fugu DB直接write禁止。不適合なら同等shopを自作 |
| `FuguEconomyGovernor.jar` | 税、Price Oracle、村人、政策、分析、AI gate | 新規 | 自作 | 採用確定・薄いBridge/機能JAR | Coreのversion付きAPIでpostingを参照し、別台帳・Fugu DB writeを持たない |

## 市場・カジノ

| 製品 | 使う機能 | 26.2状況 | License/API | 判定 | 限界・検証 |
|---|---|---|---|---|---|
| [AuctionHousePlugin 1.5.1](https://hangar.papermc.io/ElaineQheart/AuctionHousePlugin/versions/1.5.1) | BIN、bid、税、GUI | 26.2明記 | GPL表記 | 導入候補 | 若いproject、escrow、再起動、同時入札、API可否 |
| [Lost-Auction 1.2.2](https://hangar.papermc.io/MintyItanium/Lost-Auction/versions/1.2.2) | BIN、bid、検索、履歴 | 26.2明記 | MIT表記 | 比較候補 | 利用実績が少ない、API/DB/返金 |
| [LotterySix 2026.1.2](https://hangar.papermc.io/LOOHP/LotterySix/versions/2026.1.2) | 数字選択lottery | 26.2明記 | 採用前再確認 | 条件付き | 共通bet ledgerと還元率公開 |
| CasinoRoulette | roulette/slot/crash候補 | 配布元で26.2表記を再確認 | MITとの調査結果、再確認 | 保留 | 新規project、切断返金、乱数、負残高 |
| [CrazyCrates](https://github.com/Crazy-Crew/CrazyCrates) | crate型遊技 | 26.2 beta表記 | MIT | 条件付き | crateと賭博walletの境界 |
| Auction/Casino製品別Bridge JAR | 共通stake、payout、tax、audit、settlement変換 | 新規 | 自作 | 新規作成 | Coreのversion付きAPIだけを利用し、Fugu DBへ直接writeしない。原子的決済、RTP。stake上限・self-exclusionは設けない（D-041／D-049） |

## RPG・難度

| 製品 | 使う機能 | 26.2状況 | License/API | 判定 | 限界・検証 |
|---|---|---|---|---|---|
| [EcoItems](https://github.com/Auxilor/EcoItems) | custom item、rarity、effect | eco基盤に26.2対応版あり | GPL-3.0 / API | API連携 | random affixは独自bridge、他item systemと併用しない |
| MMOItems | random modifier/templateの代替候補 | 26.2 dev系の確認が必要 | 独自/有料系、再配布不可 | 有料最終候補 | OSS優先方針では後順位 |
| [AuraSkills 2.3.12](https://hangar.papermc.io/Archy/AuraSkills/versions/2.3.12) | skill XP event、ability | 26.2 platform表記 | GPL-3.0 / API,event | 導入候補 | 生涯XPは別台帳、他skill製品と併用しない |
| [LevelledMobs](https://github.com/ArcanePlugins/LevelledMobs) | mob level、health/damage/drop | 26.2対応版あり | LICENSE/README表記に差があるためartifact/tag単位で確認 / API,PAPI | API連携 | serverDayは独自placeholder、初心者悪用対策 |
| [MythicMobs](https://modrinth.com/plugin/mythicmobs) | boss/custom skill | 26.2明記版は要確認 | 独自license | 保留 | LevelledMobsとの二重補正を除外 |
| Affix/Progression Bridge | random affix、生涯XP、rune、catch-up | 新規 | 自作 | 新規作成 | lore/component衝突、reset、悪用 |
| Extreme Potion Bridge | 倍化、gravity、FOV補助 | 新規 | 自作 | 新規作成 | client prediction、anti-cheat、effect上限 |

## ミニオン・バッグ

| 製品 | 使う機能 | 26.2状況 | License/API | 判定 | 限界・検証 |
|---|---|---|---|---|---|
| [AxMinions 1.0.20](https://hangar.papermc.io/Artillex-Studios/AxMinions/versions/1.0.20) | farming/mining/fishing/slaying等。sellerは後phase | Hangar/Modrinthで26.2明記 | MIT / MinionType API | **採用確定（D-021）・MVP** | H2 stateful backup、Jobs同時smoke、seller無効運用、upgrade Vaultは後でBridge化 |
| [ProbablyBackpacks 2.3](https://hangar.papermc.io/Brothergaming52/ProbablyBackpacks/versions/2.3) | tier、27〜120 slot、最大1024 stack | 26.2明記 | 公開license未確認 | 保留 | CuriosPaper依存、再配布条件、rollback/shop/hopper/dupe試験 |
| [Minepacks](https://github.com/GeorgH93/Minepacks) | permission別backpack、API | 26.2修正releaseあり | GPL-3.0 / API | OSS代替候補 | item rarityは独自連携、通常は最大6 row |

## 表示・監視

| 製品 | 使う機能 | 26.2状況 | License/API | 判定 | 限界・検証 |
|---|---|---|---|---|---|
| [spark](https://spark.lucko.me/) | TPS/MSPT/CPU/GC計測 | Paper同梱 | GPL-3.0、本体APIは別条件 | 導入済み相当 | 経済分析ではなく性能監視 |
| [Plan](https://github.com/plan-player-analytics/Plan) | Web分析、DataExtension | 26.2組合せ要確認 | LGPL-3.0 / API | 条件付き | Governorの監査・観測ledgerの代替ではない |
| [DecentHolograms](https://github.com/DecentSoftware-eu/DecentHolograms) | leaderboard表示 | 26.2対応release候補 | GPL-3.0 | 条件付き | snapshotを表示し毎tick再集計しない |
| Companion HUD | TPS、残高、差額、通知 | 新規 | 自作 | 新規作成 | GUI scale、overlay競合、表示ON/OFF |

## 採用保留の一般条件

D-019のtrust modelを製品機能で代替しない。製品内permission/role/OP/console/GUIはFugu authorizationではなく、管理writeはhuman identityを保持するtyped Bridge/APIからCoreへ渡す。製品やBridgeごとに別service principal、credential、audience、minimal scopeを要求し、共有credential、human role付与、他Bridge/Core admin API/Fugu DBへのcross-scopeを禁止する。既存製品がtyped pre-action hookを提供しない場合はread/display専用または隔離Bridgeとし、重要state-writeには採用しない。

次のいずれかに該当する製品は、対応表に26.2と書かれていても本番へ入れない。

- licenseが未指定、またはpackへの再配布条件が不明
- source tagと配布jarの対応が確認できない
- economyの出金・付与・escrowを監査するAPI/eventがない
- D-018の`currency_id`付きexact minor amountへ損失なく変換できない、floating amount/rateや暗黙roundingを強制する、未知currencyをfallbackする、または設定可能なmax balance/operationをVault round-trip安全帯内へ制限できない
- source/sink/system accountを含むcurrency別balanced posting、operation ID/quote version、税/fee/payout上限をBridgeで保証できない
- server restart、切断、二重click時の補償動作が不明
- 同じ表示領域、item metadata、economy、skillを別製品と二重管理する
- main threadでHTTP/DB/画像処理を行う
- untrusted mediaのdecode/convertやAI API通信をPaper JVM内で行い、外部processへ分離できない
- 26.2対応がsource branchだけで、release artifactがない
- 正確なartifact version、正規配布元、SHA-256、platform BOM参加区分をmanifestへ記録できない
- 必須componentなのにplatform bundleとの組合せE2E、preflight、cold-start smoke testを通せない
- 任意Bridgeなのに対応するCore service API/DTO version範囲を宣言できない、またはその範囲の契約試験がない
- stateful製品なのにdata/config schema versionとmigration履歴を特定できない
- stateful migrationのdown-migrationまたはD-010のcold backup epochからの一式restoreを検証できず、`irreversible`相当として運用する承認もない
- 単独JAR差し戻し、DBだけのrestore、component部分rollbackを前提にしないと更新・復旧できない
- console-only、OP/wildcard permission、Discord role/GUI confirmation、共有account/credentialだけを管理認可とし、D-019のhuman principal、scoped capability、step-up/approval-bound typed requestへ接続できない
- raw console/RCON/plugin console dispatch/command block/schedulerからactorを保持せずFugu state-writeできる、またはRCONを無効化/loopback・mTLS typed gateway化できない
- Bridge、bot、worker、CI/CDへhuman roleや過大scopeを要求し、他Bridge、Core admin API、Fugu DBへの到達を分離できない
- ledger/posting/balance/entitlement/operationの修正にSQLite CLI/live DB viewer/直接SQL/file replacementを要求し、Core typed repair・反対posting・一式restoreへ置換できない
- privileged request/approval/local audit/outboxをD-017の同一transactionへ記録できず、D-018 payload hash、D-016 fencing、COMMIT後成功を保証できない
- external append-only audit sink/checkpoint、secret/key ID分離、credential rotation/revocation、D-019のrisk tier/dual approval/time-lock禁止対象を迂回する

## API評価の区分

候補表の`APIあり`は採用に十分とは限らない。製品別Bridgeから`FuguCore.jar`への依存だけを許し、Coreから個別製品への依存は禁止する。Bridgeは対応するversion付きCore service APIを明示し、Fugu DB credentialや直接SQL経路を持たない。採用時は次を分けて記録する。

- read-only参照API
- 処理前にcancel可能なhook
- operation ID/idempotency
- reserve/capture/release
- result/status照会
- D-018のcurrency/amount/quoteを含むcanonical payload hash照合、exact minor/rate/limit契約、currency別balanced posting
- D-016のcontrol context照合を伴うrestart後settlement recovery。旧epoch・成否不明を自動settleせず`operation_status=UNKNOWN/QUARANTINED`へ隔離できること
- D-019のprincipal/caller/origin/authn/session/scope/reason/approvalを含むtyped privileged request envelope、risk tier、step-up/dual approval、transactional audit/outboxへ接続できること。製品permissionやconsoleだけの管理APIは不適合とする

経済、auction、casinoではread-only APIや処理後eventだけの製品をCoreの決済正本へ接続しない。`FuguEconomyGovernor.jar`は分析・政策Bridgeであり、決済正本ではない。

## 横断競合と正本

| 領域 | 正本 | 併用候補 | 禁止する二重管理 |
|---|---|---|---|
| 残高・金融履歴 | `FuguCore.jar`内Currency Coreのimmutable posting | VaultUnlocked + `FuguVaultBridge.jar`、`FuguEconomyGovernor.jar`分析 | 外部provider同時登録、Bridge/Governorの別台帳・Fugu DB直接操作、各gameの独自wallet直接操作 |
| operation・受取権 | `FuguCore.jar`内Operation Coordinator / Entitlement/Delivery | QuickShop/auction/casino/rewardの薄いBridge、共通DeliveryService | 製品内部escrowとFuguが双方settle、機能別mailbox、BridgeによるFugu DB write |
| 職業 | Jobs Reborn（D-020） | Governor収益adapter / `FuguJobsBridge` | ミニオン作業へ通常Jobs報酬を二重付与 |
| TAB/nametag | TAB | PlaceholderAPI expansion | 複数scoreboard/nametag製品が同じ表示を更新 |
| custom item/affix | EcoItemsまたは選定するitem system 1つ | AffixBridge | EcoItemsとMMOItemsが同じitemを所有 |
| skill | AuraSkills等1製品 | 生涯XPの観測台帳 | 複数skill systemの同一XP二重計上 |
| backpack内容 | 採用製品storageまたは独自Bag DBのどちらか | ownership/market adapter | ProbablyBackpacks storageと独自DBを双方正本化 |
| Discord link/chat | DiscordSRV | `FuguDiscordHub.jar` | Bridge独自link DB、二重chat relay |

## 現時点の互換性確認範囲

次は製品選定と並行して進められる。

- Paper/Java/Fabric/Companionのversion・hash固定とimmutable platform manifestへのBOM参加区分記録
- `deployment_id`と`client_contract_id`の分離、任意Bridgeだけの変更ではclient契約を無意味に変えないこと
- Paper外preflightによるmanifest/hash/必須artifact/version/API/DTO/schema/worker契約検査
- Paper MessengerとFabric codecのgolden vector/異常payload試験
- `FuguCore.jar`のposting、idempotency、hold、entitlement、claim receipt、DB schema/migration/maintenance/recovery、未対応schema起動拒否、DB障害fault injection
- Core service API version互換性、Coreから個別製品への依存がないこと、BridgeにFugu DB credential/SQLがないことの検査
- VaultUnlocked + `FuguVaultBridge.jar`のprovider登録、BigDecimal/legacy double exact conversion、minor→double→minor安全帯、未知currency/scale mismatch、失敗応答試験。`0.01`/`0.1`/`0.29`/`0.1+0.2`、nextUp/down、NaN/Infinity/`-0.0`を共有golden vectorで確認
- Core/Bridge/Companion/config parserのD-018 property/fuzz test: Long境界/overflow、limit±1、異常表記、JSON/binary round-trip、currency別balanced posting、deterministic remainder、projection rebuild、scale metadata mismatch時の`ACTIVE`拒否、conversion migration後の過去posting不変
- QuickShopの決済置換API spikeと、`FuguQuickShopBridge.jar`不適合時の自作shop切替判定
- 任意Bridge停止・更新失敗時にもCoreの残高、immutable posting、entitlement/mailboxが維持され、古い要求を自動再実行しないこと
- stateful第三者pluginごとのschema/migration分類、down-migration可否、一式restore後の整合性試験。未検証なら`irreversible`相当として扱うこと
- DiscordSRV/TAB/InteractiveChat等の既知候補の単体smoke test計画
- artifact単位のlicense、26.2表記、source tag、正規配布元、SHA-256確認
- online snapshot + 完全停止backupのrestore rehearsalとdupe test仕様。release rollbackはD-010の同一epoch一式restoreだけを許可すること

職業はJobs Reborn（D-020）、ミニオンはAxMinions 1.0.20（D-021）として確定した。Jobs/AxMinionsのCMILib・H2・26.2実機・Bridge詳細（Q-055〜Q-057、Q-082）とバッグ製品は、SHA-256・組合せE2E・正式BOM参加まで完了しない。

## 製品名共有後に行う照合

職業（Jobs）・ミニオン等について、名称/URL受領後または採用後に次を追記する。

1. 正確なversion、配布元、SHA-256、platform BOM参加区分
2. 26.2/Java 25対応の根拠
3. licenseと改変・再配布条件
4. 公開API、event、Core API/DTO互換範囲、DB/config schemaの安定性
5. statefulか否か。statefulならmigration ID、`backward-compatible` / `verified down-migration` / `irreversible`分類、rollback検証結果
6. 残高/報酬/売却を台帳へ記録できる経路（Jobsは`JobsPaymentEvent` money=0 + Fugu `jobs_pay`）
7. failure時の補償方法とD-010同一epochからの一式restore可否
8. 代替候補との差分と最終採否
