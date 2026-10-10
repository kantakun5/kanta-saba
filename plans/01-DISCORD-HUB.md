# Discord Hub

更新基準日: 2026-08-08  
優先度: P0

## 1. 目標

Discordを単なるチャット転送先ではなく、Minecraftサーバーのコミュニケーション基盤にする。

- Minecraft参加にはDiscord account linkを必須にする。
- Minecraft/Discordの会話、画像、絵文字、状態を相互に扱う。
- 途中参加者が「現在の目的、参加者、決定、進捗、次の作業」を短時間で理解できるcatch-upを提供する。
- Discord API data、チャット内容、画像を必要以上に保持・外部送信しない。

## 2. 既存製品をそのまま使う範囲

### DiscordSRV 1.30.5

正本として使うもの:
- Minecraft UUIDとDiscord user IDのaccount link
- 未連携者のjoin拒否
- Minecraft/Discord双方向チャット
- Discord server membership/role条件
- role同期、基本通知

独自AddonからDiscordSRVのAPI/eventを利用し、link情報を別DBへ無断複製しない。Addon側で必要なmapping cacheは短期とし、正本はDiscordSRVに置く。

### InteractiveChat 2026.1.1

使うもの:
- Minecraft chatでのitem/inventory共有
- hover/click可能なchat component
- custom placeholder

### InteractiveChatDiscordSRV 2026.1.1

使うもの:
- Minecraftのitem/inventory表示をDiscordへ変換
- Discordの画像/GIFをMinecraftで地図preview
- Discord添付をclick/hover可能なchat要素にする

限界:
- Discord画像をchat行内へ直接描画するものではない。
- Minecraftから任意のローカル画像を選択してuploadする機能ではない。
- 動的な全Discord emojiをFabric HUD/chat rendererへ渡す仕組みではない。

### TAB 6.1.0

使うもの:
- Minecraft player listの通常表示
- linked playerのDiscord状態placeholder
- 必要ならlayout領域にDiscord-only memberを限定表示

Discord memberを無制限に並べない。TAB layoutは有限なので、既定では`linkedかつMinecraft online`を中心にし、Discord-only表示を有効にする場合も`online/idle/DND`または指定roleへ絞る。

## 3. `FuguDiscordHub.jar`

`FuguDiscordHub.jar`はDiscordSRV等の製品APIを扱う薄いBridge JARであり、必要なFugu機能には`FuguCore.jar`のversion付きservice APIだけでアクセスする。依存はDiscord Hub → Coreの一方向で、CoreはDiscordSRVやDiscord Hubを参照しない。Discord HubはFugu DB credential、SQL、repository、migrationを持たず、停止時にもCoreの残高、immutable posting、entitlement/mailboxへ影響させない。

### module・process境界

Paper JVM内（`FuguDiscordHub.jar`）:
1. `LinkGate`: DiscordSRV link/membership/roleをjoin時に確認
2. `ChatContext`: 許可されたMinecraft chatとDiscord messageを短期bufferへ共通schemaで正規化
3. `CatchUpBridge`: ACL確認・redact後の短いrequestを外部workerへ送り、構造化結果を検証
4. `PresenceBridge`: Discord presence/voice stateをTABとFabricへ送る
5. `EmojiBridge`: emoji catalog、ID、asset metadataを同期
6. `MediaBridge`: upload token、asset ID、権限、Discord投稿を管理し、media binaryを処理しない
7. `SoundboardBridge`: catalogとgame内permissionを管理し、decode/convertは外部sandboxへ依頼

外部process:
1. `CatchUpSummarizer`: redact済みcontextの要約だけを実行
2. `MediaGateway`: HTTPS transfer、画像検査、decode/re-encode、EXIF削除、短期保存、quota/TTL
3. `MediaConversionSandbox`: 音声・画像等のuntrusted dataを制限付きprocessで変換

Paper JARの分割はprocess crashやOOMを隔離しない。`FuguDiscordHub.jar`を含む全Paper JARは同じJVM資源を共有する。Discord Hub Bridge停止時はDiscord固有の新規入口と表示だけを停止し、Coreの確定済み残高、immutable posting、entitlement/mailboxを変更・削除しない。catch-up・画像・変換workerが停止した場合は該当機能だけを停止し、DiscordSRVの基本chatを継続させる。Paper側はbounded queue、timeout、circuit breakerを通し、main threadでworker応答を待たない。

## 4. 必須アカウント連携

DiscordSRVのMinecraft UUID ↔ Discord user IDは参加条件の検証済みbindingであり、D-019のhuman principalや特権authorizationそのものではない。Discord display name、Minecraft player名、Discord role、bot interaction/buttonを管理identityまたは承認として扱わない。特権identityのunlink/rebind/recoveryはFuguのtyped identity operationへ渡し、step-up、全session失効、旧新binding監査を必須とする。identity trust root/recovery binding変更はR4 maintenance-only + 独立human 2名のstep-up dual approvalで、time-lock代替を禁止する。Discord botは通知/proposal専用service principalであり、human approverとして数えない。

### join flow

```mermaid
sequenceDiagram
    participant P as Player
    participant Paper as Paper
    participant DSRV as DiscordSRV
    participant Discord as Discord

    P->>Paper: Join
    Paper->>DSRV: UUIDのlinkを照会
    alt 未連携
        Paper-->>P: link codeと手順を表示して退出
    else 連携済み
        DSRV->>Discord: member/roleをcacheまたはAPIで確認
        alt server未参加（特定roleは不要・D-042）
            Paper-->>P: 不足条件を表示して退出
        else 条件充足
            Paper-->>P: Join許可
        end
    end
```

### failure behavior（D-042・身内向け緩め）

- Discord API一時障害時に、全員を即座に締め出さない。
- 最近検証済みのlinked member cacheで **fail-soft**（初期目安 **6時間**）。期限内はjoin暫定許可。オンライン中の既存playerはAPI死でも追い出さない。
- 初回参加・未連携・cacheなしは検証できなければ拒否（リンク自体は必須のまま）。
- Discord鯖から退出／unlink: **即kickしない**。**次回joinから拒否**（身内向けに緩い）。
- **特定role必須はしない**（membership＋linkだけでよい）。
- player名変更やDiscord表示名変更に依存せず、UUID/user IDを利用する。

## 5. 双方向チャット

### routing

- 対象channelをallowlistで明示する。
- Minecraft global chatとDiscord channelの対応を設定で定義する。
- bot/webhook由来、system message、編集、削除、返信を区別する。
- 自分が転送したmessageを再取得してloopさせないようorigin IDを付ける。
- duplicate eventはDiscord message ID/Minecraft message IDでdeduplicateする。

### 表示（I-008 / Q-017 / D-068）

Minecraft側・Discord側とも同じルール（DiscordSRVの別々表示はFuguが上書き）。

**連携済み**
- 形式: `マイクラ名:ディスコID(薄文字):本文`
- 例: `Steve:fugutarou:こんにちは`（中央だけグレー）
- **ディスコID**: Discordの **フレンド追加用ユーザー名（一意ハンドル／username）**。サーバニック・グローバル表示名は出さない。数字のsnowflakeはチャットに出さない（内部紐づけ専用）
- 正本の紐づけは UUID ↔ Discord snowflake（表示用ハンドルが変わっても紐づけは壊れない。表示は現在のusernameを参照）
- 薄文字: MCは Adventure グレー。Discord側は可能な範囲で控えめ

**未連携**
- MC発: `マイクラ名:本文`
- Discord発: `ディスコID:本文`（同じくフレンド追加用username）

**適用開始**: Discord連携成功時からこのフォーマットを使う。自分の発言も同じ。

その他表示:
- reply元をhoverで表示
- attachmentは検査済みpreviewまたはclick URL
- custom emojiはFabric対応clientならinline、未対応時は`:name:` fallback
- Discord側: 必要ならskin/avatar。item/inventoryは既存Addon。Adventure→安全なDiscord Markdown。mention既定無効、`@everyone`/role ping禁止

### チャット着信音（I-007 / Q-016 / D-067）

- **他ユーザー**のチャットが、自分のゲーム内チャットに届いたとき通知音を鳴らす
- **MC発**も **Discord→MC** も対象（どちらも「人が喋った」）
- **自分の発言は鳴らさない**
- **システム**（参加／退出／death等）は鳴らさない
- 音: 短く軽いピン（バニラ寄り。差し替え可）
- **既定ON**。`/chatsound` で個人ON/OFF
- 連投間引き: 目安 **0.5秒に1回まで**
- 実装: **Fabric Companion** 側で再生（音量・個人設定が効く）。サーバは着信イベントだけ渡す
- メンション別音は初期なし（後で足せる）

### moderation

- Minecraft/Discord双方のmute・block方針を決める。
- Discordで削除されたmessageをMinecraft履歴やcatch-up bufferから削除できるようにする。
- webhook impersonationを避けるためlinked IDを内部metadataに保持する。
- command、token、IP、credentialらしき文字列をAI送信前にredactする。

## 6. 文脈理解とcatch-up

### ユーザー体験

候補command:
- `/catchup`: 自分が最後に見た後の要約
- `/catchup 2h`: 過去2時間の要約
- `/catchup project <name>`: 話題/プロジェクト別
- `/catchup status`: 現在追跡中の活動一覧
- `/catchup forget`: 自分に紐づく既読位置/要約設定を削除

join時は全文を自動送信せず、「未読の活動があるため `/catchup` で確認」の短い案内だけにする（D-042）。自動要約連打とAPI費用を避ける。

### 要約schema案

採用する要約workerの出力を自由文だけにせず、対応可能なら`strict: true`のJSON Schemaで次を返す。

- `time_range`
- `summary`
- `active_threads[]`
  - `topic`
  - `participants`（公開表示名。AI送信時は仮名化可）
  - `goal`
  - `current_state`
  - `next_actions[]`
  - `locations[]`（共有が許可された大まかな場所だけ）
- `decisions[]`
- `open_questions[]`
- `confidence`
- `source_message_ids[]`

AIが存在しない決定を作らないよう、各decision/next actionはsource IDへ紐づけ、UIから原文へ遷移できるようにする。ただし閲覧権限のないDiscord channelへは遷移させない。

### context抽出（D-042 / D-059）

#### catch-up対象channel（D-059）

対象は **狭め**（雑談＋鯖情報＋可能ならVC付随テキスト＋MCチャット）。

| 論理名 | 用途 | catch-up |
|---|---|---|
| `mc-global` | **Minecraft内グローバルチャット** | **必須で入れる** |
| `server-info` | **鯖情報**（お知らせ相当のテキストch） | **入れる** |
| `general` | **雑談** | **入れる** |
| `voice-text-*` | **VCに付随するテキストチャンネル** | **読めるなら入れる**（権限・APIで取得できるものだけ。取得不可はスキップ） |

**入れない**: staff / admin / mod、private / ticket / DM相当、bot-only・spam専用など。上以外の一般chは初期は載せない（必要なら後からconfig追加）。

実Discordの表示名は異なってよい。configで論理名↔channel IDを紐づける。後から追加・削除可。

- bufferは **source付きの共通1本**（originで区別）。
- raw／要約の保持目安 **7日**（身内向けに長め。設定変更可）。
- 要約の閲覧: **linked member** なら可（厳格なrole分けはしない）。
- Minecraft/Discord双方を`origin`、channel、message ID、reply、edit/delete、timestamp、linked pseudonymを持つ共通schemaへ正規化する。
- versioned privacy policyはraw message、summary、attachment、search index、catch-up buffer、response cache、audit metadata、backup copyごとにdata class、subject/target、purpose、precision、read/export、destination、TTL、削除伝播、redaction、audit scopeを定義する。必須field欠落・不適合・未知versionなら、そのclassの収集・処理・read・exportをdata投入前に無効化する。
- 要約要求者のlinked Discord IDと現在のchannel/thread ACLで、AI入力を作る直前にmessageをfilterする。共有summary cacheはACL revisionまたは閲覧可能集合をkeyへ含める。
- retention/TTLが未設定・不適合なら暗黙fallbackせずfail-closed（未設定時停止は維持）。
- bot message、spam、重複、join/leave通知を除外する。
- 画像はAIへ直接送らず、明示的に必要な場合だけ検査・要約対象とする。
- UUID、Discord user ID、IP、token、残高、非公開座標を外部の要約workerへ送らない。
- 要約workerが停止したら既存chatを止めず、AIなしの未読件数/話題抽出へ縮退するか「要約を生成できない」と返す。

### AIの位置づけ

- catch-up用AIは事実抽出・要約のみで、permissionやgame stateを変更しない。
- Discord API dataをmodel trainingへ使わない。
- no-training、保持期間、削除伝播、再委託先を定めた書面条件を確認できるまで、Discord本文をクラウドへ送らない。
- **初期から要約AIを載せる方針**（D-051）。第一候補は経済と同じ **Kimi `kimi-k2.7-code`**（別キー・別worker）。
- 条件を満たせない／キー未設定時は self-hosted model または AIを使わない抽出的catch-upへ縮退する。
- 経済用`EconomyProposalWorker`とはcredential、input、保存領域、auditを完全に分離する。
- server memberへ対象channel、保持期間、外部AI利用、削除方法を明示する。

### edit/delete/権限変更

- Discord messageのedit/deleteをraw bufferへ反映し、関連する既生成summary、AI response cache、search index、attachment preview/gateway copyを失効・削除伝播する。
- role剥奪、channel permission変更、thread archive時にもACL revisionを更新し、古いsummaryを再利用しない。
- raw message、summary、添付、search、buffer、cache、監査metadata、backupごとにTTL、物理消去可否、restore時の再適用、最小tombstoneをprivacy policyで定める。
- `/catchup forget`は既読位置だけを削除する。本人由来dataの削除requestは別のtyped privacy operation/窓口で、versioned target typeと具体的subject/message/asset targetを指定して処理する。このsafe-side erasureはprivacy policy欠落時にも受理し、原本/派生物への削除または失効とaudit/outboxをD-017 transactionへ記録する。
- erasure後に残せるのは重複処理防止・法令・restore時再適用に必要な最小非内容tombstoneだけとし、本文/添付/secretを残さない。subject erasure、transient cache eviction、buffer purge、append-only audit証拠のpurge/保持短縮は別operation/scopeとし、audit purgeはD-019のR4を維持する。

## 7. Discord presenceをTABへ表示

### 取得

- `GUILD_PRESENCES` intentでonline/idle/DND/offlineとactivityを取得する。
- member一覧が必要なら`GUILD_MEMBERS` intentを使う。
- 双方向chat/catch-upでmessage本文を扱うには`MESSAGE_CONTENT` intentが必要。Developer Portalで有効化し、取得不可時は本文要約を停止して明示的に縮退する。
- VC参加表示はvoice stateを利用する。
- invisibleはAPI上offline相当であり、見破る機能は作らない。

### 表示（D-042）

- **linkedかつMinecraft online** のplayerだけを主対象。**Discord-onlyはTABに載せない**。
- status表示は本人 **opt-out可**。
- VCは **`VC中`だけ**（channel名は出さない）。
- activity/game名、custom status、private VC名は出さない。
- invisibleはoffline相当のまま見破らない。

## 8. Discord絵文字

### 固定方式と動的方式

- 固定絵文字だけならresource pack/glyphでも可能。
- Discord serverで追加・変更された絵文字を即時反映するため、Fabric Companionで動的描画する。

### 同期

Paper側が送るもの:
- guild IDを直接表示せず、server-local catalog version
- emoji ID、表示名、animated flag、content hash、検査済みasset endpoint/token

Fabric側:
- message中のDiscord emoji tokenを解析
- `:name:` autocompleteまたはemoji pickerで入力し、Paper側がaliasをemoji IDへ解決してDiscordへ送る
- bounded disk/memory cache
- hashでcache invalidation
- decode失敗、削除済み、利用権限なしの場合は`:name:` fallback
- animated emojiはFPS/CPU上限を設定し、静止frame fallbackを持つ

Discord emoji名は変更可能なので永続キーに使わず、emoji IDを正本にする。名前衝突時はMinecraft入力候補で区別できるaliasを生成する。role制限と`available`状態を確認し、linked memberがDiscord上で利用できないemojiを代理投稿しない。

## 9. 双方向画像添付

### DiscordからMinecraft（D-042）

- MVP: InteractiveChatDiscordSRVの地図preview等を流用可
- 画像は **click-to-load**（全員へ自動decodeしない）
- animated emojiは **既定ON**（負荷が出たら静止fallback／OFFへ）

### MinecraftからDiscord（D-042）

Minecraft clientは任意ローカルfile pathをserverへ送らない。候補flow:

1. playerが`/image upload`またはchat UIボタンを押す。
2. serverが短命・一回限り・player紐付きupload tokenを発行する。
3. Fabric Companionが **clipboard画像**（MVP）またはfile pickerで選び、Paper JVMを経由せず外部`MediaGateway`へHTTPS uploadする。
4. `MediaGateway`の制限付きsandboxが検査、decode、EXIF削除、再encodeを行い、成功したasset IDとinspection resultだけをPaperへ返す。
5. Paperはasset IDと権限を再検証し、gatewayからDiscordへuploadさせるか、size上限内の検査済みstreamだけを非同期でDiscordへ中継し、Minecraft chatへpreview componentを投稿する。

**MVPはclipboard画像**。URL貼付は補助のみで完了扱いにしない。file pickerは後追い可。身内向けなのでquotaは緩めでよいが、サイズ／pixel上限は残す。

### 検査

- allowlist MIMEとmagic bytesの一致
- file size、width/height、総pixel数、frame数、展開後memory
- decompression bomb、壊れたimage、過剰animation
- URL入力時はSSRF対策: scheme、DNS解決、private/link-local/loopback、redirect先を検査
- timeout、download上限、同時数、player rate limit
- malware scanは画像decode sandboxと併用候補
- Discord attachmentの署名付きCDN URLは期限付きのため永続参照にしない。期限後は元messageを権限確認付きで再取得するか、明確なTTLを持つgateway copyを使う
- EXIF/GPS metadataを削除してから再encodeする
- 本人/Discord側で削除された時にraw、preview、gateway copy、summary cacheへ削除を伝播する

## 10. Soundboard角笛

### 既存利用

- Simple Voice Chatで音声をclientへ届ける。
- CustomDiscsでヤギの角笛・disc等から音源を再生する。

### 新規adapter（D-042）

1. Discord Soundboard catalogをREST/eventで同期する（**自鯖Soundboardのallowlist**。権利確認は緩くてよいが、外部無断音源の無限取込はしない）。
2. sound ID、name、available、volume、content hashを保存し、create/update/delete eventへ追随する。
3. linked memberなら利用可（厳格role分けはしない）。必要時にDiscord CDNから取得し検査。
4. 外部`MediaConversionSandbox`でCustomDiscs形式へ変換しhash cache。Paper JVM内ではdecode/convertしない。
5. **GUIで音源選択**し、角笛へ割当（固定1音だけにしない）。**音量はプレイヤーが調節可**（D-049）。
6. 使用時に距離・音量を再確認。**cooldownは設けない**（D-049）。**聞こえる距離の目安は32ブロック**（D-050）。

### failure behavior

- Soundboardから削除/無効化された音は再生せず、itemを壊さない。
- download/convert失敗時にmain threadを止めない。
- 同時再生数を制限する（playerごとのcooldownは設けない・D-049）。
- アップロード者の権利とMinecraft内での取得・変換・再配布可否を確認し、著作権や不適切音源を管理者がdenylistへ入れられるようにする。
- 削除/update時は古いcacheをpurgeする。
- Discord上で実際に鳴らす機能とMinecraft内再生を分離する。MVPはMinecraft内だけ。

## 11. command・permission案

下表のpermission、Discord role、Discord button/GUIは入口の可視性だけを決め、D-019のFugu authorizationやapprovalにしない。管理操作はhuman identityを保持するauthenticated typed admin APIへ変換し、次のoperationとtierを固定する。

- `discord.denylist.add`は有害音源・送信元を停止するR1とし、canonicalな明示sound/source targetだけを受け付ける。`*`、`all`、pattern、range、group selector、実行時展開queryをtargetに使わない
- `discord.denylist.remove`は、versioned policyに列挙された単一の明示的leaf sound targetについて、target種別・影響上限・actor別/global rolling-window件数の全てが上限内の場合だけR2 + step-upで許可する。複数target、aggregateなsource target、上限超過を受け付けず、要求分割でR3を迂回させない
- 複数leaf targetまたは単一でもaggregateなsource targetの解除は別typed operationの`discord.denylist.remove_bulk`とする。展開済みで有限・正規化済み・sort済み・重複のない具体的target一覧、target種別、件数、影響範囲、`expected_denylist_revision`、policy versionをcanonical payloadへ含め、versioned上限内でもR3 + 起案者を数えない独立human 2名双方のstep-up dual approvalを必須とする。time-lock代替を許可せず、D-017 transactionで全件をall-or-nothingに処理し、revision不一致、上限未設定・不適合・超過時は拒否する
- wildcard、pattern、range、group selector、実行時展開queryによる解除は常にfail-closedで拒否し、R3へ昇格させない。保護limitの弱体化はdenylist解除ではなく`discord.config.activate`のR3 semantic-diff経路だけで扱う。break-glassではdenylist解除を起案・承認・実行せず、被害停止にはhard-stopまたは`MAINTENANCE`を使う
- `discord.config.reload_same_hash`は既にactiveなimmutable configの同一hash再読込だけを許すR1とする。新しいversion/hashを有効化する`discord.config.activate`はsemantic diffを検証し、versioned上限内ならR2 + step-up、privacy/authn/SSRF/retention guardの弱体化、allowlist・egress・credential audience・limitの拡大はR3 + dual approvalとする。diffを分類できない、署名/hash不一致、未検証configは拒否する
- `discord.transient_cache.evict`は再構築可能なcacheを既存retentionより早く消すだけのR1、会話buffer等の保存データを管理者が期限前削除する`discord.buffer.purge`は対象・期間・件数を上限化したR2 + step-upとする。通常TTL expiryはservice principalの列挙scopeで実行する
- `discord.subject.erasure`はversioned target type、subject、具体的message/asset範囲、safe-directionだけを受け付ける専用operationとし、privacy policy欠落時にも無効化しない。対象外拡張やaudit purgeへ転用せず、削除伝播と最小tombstoneをaudit/outbox付きで記録する
- audit証拠のpurge/保持短縮と`external audit checkpoint trust`変更はR4 + 独立human 2名のstep-up dual approval + maintenance-onlyとし、time-lock代替を禁止する。identity recoveryは通常のR4 requestへ起案し、Discord role/botだけで実変更しない

subject erasure、cache、buffer、auditを同じ`purge` scopeへまとめない。secret/token、不要な会話本文を特権auditへ記録しない。

| Command | 説明 | Permission |
|---|---|---|
| `/discord link` | DiscordSRVのlink導線 | DiscordSRV既存permission |
| `/catchup [期間]` | 許可範囲の会話要約 | `fugu.catchup.use` |
| `/catchup forget` | 自分のcatch-up設定削除 | `fugu.catchup.use` |
| `/chatsound` | チャット着信音の個人ON/OFF | `fugu.chatsound.toggle` |
| `/discordstatus toggle` | TAB上の自分のDiscord状態表示切替 | `fugu.discord.status.toggle` |
| `/emoji search <query>` | 利用可能絵文字を検索 | `fugu.emoji.use` |
| `/image upload` | 短期upload session開始 | `fugu.image.upload` |
| `/soundboard list` | 利用可能音源一覧 | `fugu.soundboard.use` |
| `/soundboard horn <sound>` | 手持ち角笛へ割当 | `fugu.soundboard.assign` |
| `/discordhub reload` | immutableな同一hashの再読込を起案。新config有効化は別typed operation | `fugu.discord.admin.entry` |
| `/discordhub purge <scope>` | cache evictionまたは上限付きbuffer削除を起案。audit purgeには使用不可 | `fugu.discord.admin.entry` |
| `/discordhub denylist add/remove <target>` | 明示targetへのtyped変更を起案。addと単一leaf removeを別tierで評価し、wildcardや複数targetを拒否 | `fugu.discord.admin.entry` |
| `/discordhub denylist remove-bulk <change-set-id>` | 事前展開・固定済みtarget一覧のR3 `discord.denylist.remove_bulk`を起案。command引数からpattern/queryを展開しない | `fugu.discord.admin.entry` |

## 12. 段階導入（Discord P1〜P4）とI-005

「MVP」語は使わず、Discord機能は **P1〜P4**、全体体験は **S0〜**（D-022）と呼ぶ。

### P1
- DiscordSRV account link必須
- 双方向chat
- InteractiveChat item/inventory共有
- Discord画像の既存地図preview（**I-005未完了**）

### P2
- `/catchup`手動実行、単一allowlist channel、短期buffer
- linked playerのDiscord statusをTABへ表示
- privacy告知と削除command

### P3
- Fabricで動的emoji描画
- Discord画像のinline/overlay preview
- Minecraftから安全な画像upload（**I-005完了条件**: clipboardまたはfile pickerによる実画像。URL貼付だけでは完了扱いにしない）

### P4
- Soundboard catalogと角笛
- project/topic別catch-up、source引用、個人既読位置

## 13. 受け入れ条件

- 未連携・server未参加を正しい理由で拒否できる（特定role必須はD-042で不要）。
- Discord停止時のfail-soft/fail-closed境界が設定どおり動く。
- chat loop、duplicate、mention爆撃を起こさない。
- catch-upが対象外channelや削除済みmessageを引用しない。
- raw/summary/attachment/search/buffer/cache/audit/backupのprivacy policy必須field欠落・不適合・未知versionでは、対象classがdata投入前から収集・処理・read・exportされず、retention未設定時にbuffer/catch-upが停止する。
- policy欠落時にもtarget-specific `discord.subject.erasure`を受理し、原本/派生物へ削除・失効を伝播してaudit/outboxと最小非内容tombstoneを残す一方、audit purge/保持短縮へ昇格・転用しない。
- AI timeout時も通常chatが継続する。
- invisible/private VC情報を漏らさない。
- imageの偽装MIME、巨大pixel、SSRF、期限切れtokenを拒否する。
- emoji/image decode失敗時に文字fallbackし、clientを落とさない。
- Soundboard削除後の角笛、同時連打、変換失敗が安全に処理される。
- Discord role/bot/button/display nameがFugu管理権限やhuman approvalにならず、identity rebind/recovery、retention/audit purgeがD-019のrisk tierと代替不可dual approvalを迂回できない。
- denylist add、単一leaf remove、明示target一覧によるremove_bulk、same-hash reload/config activate、transient cache eviction/buffer purge/audit purgeを別typed operationとして認可し、操作名、共通permission、alias、要求分割を変えてtierを迂回できない。
- denylist解除はtargetのUnicode/case/aliasをcanonical化してから判定する。単一removeのactor別/global rolling-window上限を超える分割要求を拒否し、remove_bulkは固定target一覧・件数・影響範囲・`expected_denylist_revision`・policy versionをapproval-bound canonical hashへ含め、D-017 transactionで全件成功または全件失敗とする。
- unknown config diff、未設定・不適合なthreshold/target種別/影響上限/rolling-window/bulk上限、wildcard/pattern/range/group/実行時queryによるdenylist解除、空・重複・未知targetを含むbulk解除、上限超過またはrevision不一致のbulk解除、署名/hash不一致config、cache scopeを装うbuffer/audit削除をfail-closedで拒否する。
- denylist解除をbreak-glass、Discord bot/role/button、共通permission、raw console、直接DB操作で実行できず、Core DB/local audit/outboxへ記録できない場合やexternal audit sinkのgrace中はD-019どおりR2/R3解除を拒否する。bulk途中のDB障害、同一idempotency keyの異payload、replay、古い`control_epoch`、approval後のrevision/policy/epoch/deployment変更で部分解除またはstale approval利用が起きない。

## 14. 未決事項

- catch-upのallowlist: **鯖情報＋雑談＋読めるVC付随テキスト＋MCチャット**（D-059）。実ID紐づけと要約AIキーが残作業
- Soundboardの聞こえる距離 → **32ブロック**（D-050）。cooldownなし・音量調節はD-049
- clipboard以外のfile picker実装タイミング
- Discord API cache 6時間の微調整
- **チャット着信音** → **D-067**（他ユーザーのみ・MC/Discord→MC・既定ON・`/chatsound`・0.5s間引き・Companion再生）
- **連携済みchat表示固定** → **D-068**（`MC名:フレンド追加用username(薄):本文`。ニック・表示名なし）
