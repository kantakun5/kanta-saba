# 未決事項・対話キュー

更新基準日: 2026-08-08

このファイルは回答待ちの事項を管理する。回答を得たら削除せず、`決定済み`へ移して決定日・理由・影響ファイルを残す。

方針済みだが数値・正式表を対話で飛ばしたものは [11-DEFERRED-BACKLOG.md](11-DEFERRED-BACKLOG.md) に集約する（重複記載可。正本の「残件」欄と突き合わせる）。

## 共通基盤

### Q-000 実行baseline
- 状態: 一部決定・検証待ち
- Paper 26.2のbuild番号とSHA-256。
- Java 25のdistributionとpatch version。
- Fabric Loader/APIとCompanionのversion/hash。
- `FuguCore.jar`は初期SQLite `WAL` + `synchronous=FULL`のsingle-writer/bounded queue契約とし、将来PostgreSQLへ移行可能なrepository interfaceを持つ。Fugu DBのschema/write、migration/maintenance/recoveryを単独所有する（D-014、D-017）。
- maintenance/ACTIVEは外部controllerとCoreの二層control plane、単調増加`control_epoch`、共通admission/commit fenceで制御する（D-016）。
- backup方式はD-010で決定済み。実際のschedule、保存先、保持期間は未決定。
- 影響: `00-ARCHITECTURE.md`、全MVP。

## 最優先: 外部製品

### Q-001 経済provider
- 状態: 決定済み（D-005）。実装version・artifactは作成時に固定
- 内容: `FuguCore.jar`内のCurrency Coreを基軸通貨の唯一のprovider兼台帳正本とし、`VaultUnlocked` + `FuguVaultBridge.jar`を互換層にする（JAR境界はD-014で確定）。ただしD-017により、main thread同期writeしか利用できず製品別Bridgeで安全に非同期化できない経路は互換対象外とする。
- 残件: なし（安全上限はD-048）。
- 影響: Economy Governor、HUD、全transaction、既存Vault plugin。

### Q-002 職業plugin
- 状態: 決定済み（D-020）
- 内容: [Jobs Reborn](https://www.spigotmc.org/resources/jobs-reborn.4216/) `5.2.6.6` を職業製品とする。配布JAR参照: `C:\Users\12100f\Downloads\Jobs5.2.6.6.jar`。
- 残件: CMILib版固定とPaper 26.2実機smoke（Q-057=D-022で必須gate化）、SHA-256入手時固定。money intercept/points経路はD-022で決定済み。
- 影響: 支払いevent、職業時給、税、catch-up、daily objective、`FuguJobsBridge.jar`。

### Q-003 ミニオンplugin
- 状態: 決定済み（D-021）
- 内容: [AxMinions](https://hangar.papermc.io/Artillex-Studios/AxMinions/versions/1.0.20) `1.0.20` をミニオン製品とする。自動売却・Governor連携・高度改造は後phase。MVPは配置・収穫・linked chest・upgrade等の基本動作確認が主目的。
- 残件: Paper 26.2実機smoke、H2 stateful backup分類（D-022でepoch参加確定）、Jobs同時loaded確認（Q-057と一体）。
- 影響: AxMinions採否、API/fork、chunk/offline、経済。

## Discord Hub

### Q-010 catch-up対象
- 状態: 決定済み（D-042 / D-051 / D-059）
- 内容:
  - **Minecraft内グローバルチャット**は必須で対象。
  - Discord: **鯖情報**（お知らせ相当）＋**雑談**。
  - **VC付随テキストch**は読めるなら入れる（権限・APIで取得できるものだけ）。
  - staff/private等は除外。後からconfigで追加可。
- 残件: 実channel IDの紐づけ作業。
- 影響: `01-DISCORD-HUB.md`。

### Q-011 保持と閲覧
- 状態: 決定済み（D-042 / D-051）
- 内容: 保持目安 **7日**。要約は **linked member** 可。join時は `/catchup`案内のみ。クラウド要約は no-training必須。
- 影響: `01-DISCORD-HUB.md`。

### Q-012 account状態変化
- 状態: 決定済み（D-042）
- 内容: Discord **membership＋link必須**、特定role不要。退出は **即kickせず次回join拒否**。API障害は **約6h fail-soft**、オンラインは追い出さない。
- 影響: `01-DISCORD-HUB.md`。

### Q-013 TAB/presence
- 状態: 決定済み（D-042）
- 内容: linked MC勢のみ。Discord-only非表示。opt-out可。VCは「VC中」のみ。
- 影響: `01-DISCORD-HUB.md`、`03-PLAYER-UX.md`。

### Q-014 画像・絵文字
- 状態: 決定済み（D-042）
- 内容: MC→Discordは **clipboard MVP**。Discord→MCは **click-to-load**。animated既定ON。
- 影響: `01-DISCORD-HUB.md`。

### Q-015 Soundboard角笛
- 状態: 決定済み（D-042 / D-049 / D-050）
- 内容: GUI選択で角笛割当。自鯖Soundboard allowlist。linkedなら利用可。**cooldownなし**。**音量調節可**。**聞こえる距離 32ブロック**。
- 残件: なし（必要なら距離の微調整のみ）。
- 影響: `01-DISCORD-HUB.md`。

### Q-016 チャット着信通知音
- 状態: 決定済み（D-067）
- 内容: 他ユーザーchatのみ（MC発＋Discord→MC）。自分／システムは鳴らさない。既定ON。`/chatsound`で切替。0.5秒間引き。Companion再生。メンション別音は初期なし。
- 残件: 具体sound IDの選定。
- 影響: `01-DISCORD-HUB.md`、`03-PLAYER-UX.md`。

### Q-017 連携済みチャット表示の固定化
- 状態: 決定済み（D-068）
- 内容: 連携済みは `マイクラ名:ディスコID(薄文字):本文`。ディスコIDは **フレンド追加用username（一意ハンドル）**。サーバニック・表示名は出さない。snowflakeは内部のみ。未連携は送信元側のみ。双方向同形式。連携成功時から適用。DiscordSRV上書き。
- 残件: Discord側の「薄文字」表現の実装ディテール。username変更時の表示更新。
- 影響: `01-DISCORD-HUB.md`。

## 座標・HUD

### Q-020 座標privacy
- 状態: 決定済み（D-044）・party接続は残件
- 内容: TAB常時表示の初期は **`public`（だいたい常時公開）**。`approximate`=100block。`hidden`/`party`は本人切替可。PvPは初期強制なし。管理者の非公開閲覧はD-019。
- 残件: party plugin接続。
- 影響: `03-PLAYER-UX.md`、I-020。

### Q-021 HUD
- 状態: 決定済み（D-044）
- 内容: ふぐコインを満腹/XP付近に常時。`+`/`-` animation。`/hud`でON/OFF・プリセット。**TPS/MSPTはOPのみ**。
- 残件: 正確なpixel位置・icon。
- 影響: `03-PLAYER-UX.md`、I-021、I-022。

### Q-022 資産ranking
- 状態: 決定済み（D-044）
- 内容: 初期は **cash top 10公開**＋自分の順位。**opt-out可**（集計からも除外）。net worthは後段。
- 影響: `03-PLAYER-UX.md`、I-022。

### Q-023 partyと管理表示
- 状態: 決定済み（D-046）
- 内容:
  - **party製品は一旦飛ばす**。座標`party` modeは無効／非表示。
  - **error要約通知の受信はMinecraft OPへ丸投げ**（身内向け）。stack全文・secretは出さない。
  - 残高・決済・特権operationの認可は **D-019のまま**（OPを金融認可にはしない）。
- 影響: `03-PLAYER-UX.md`、I-021。

### Q-024 死亡時の有料アイテム保持
- 状態: 決定済み（D-035 / D-050）
- 内容（D-035）:
  - 対象: インベントリ・防具・オフハンド。経験値は初期対象外。`keepInventory`世界では無効。
  - flow: 死亡→escrow→リスポーンGUIで **残したいitemを自分で選択** → 選択分だけ課金・返却。
  - 未選択: **死亡地点へdrop相当**。escrow期限 **48時間**（切れたら全部drop相当・D-050）。
  - 料金: Oracle合計の **80%**。**最低料金なし**。quote version固定。
  - 例外: PvP・自殺・voidも同じ。Governor経由。複製・消失なし。
- 残件: Oracle更新周期はGovernor/I-041と共通。
- 影響: `03-PLAYER-UX.md`、`05-ECONOMY-GOVERNOR.md`、I-023、I-041。

## ガチャ・エンチャント

### Q-030 ガチャ代償
- 状態: 決定済み（D-026）
- 内容（D-026）:
  - **ticket 1枚 = 1回**。手持ち右クリック使用。自動優先消費なし。
  - レア度: `Common` / `Uncommon` / `Rare` / `Epic` / `Legendary`。
  - **流通**: `Common`のみ店売り可。`Uncommon`以上は報酬・宝箱・協力コンテンツ・P2P。
  - **通貨1回（Common相当）**: `100` ふぐコイン（`10000` minor）。
  - **Common店**: 価格 `100` ふぐコイン / 枚、`Asia/Tokyo`暦日あたり購入上限 `5` 枚。
- level帯・天井・供給役割は D-028 / D-029。残件は帯内weight詳細と具体％表のみ。
- 影響: `02-ENCHANT-GACHA.md`、`06-MARKET-CASINO.md`、I-011、I-032、I-065。

### Q-031 停止操作と3列の独立性
- 状態: 決定済み（D-027）
- 内容: 結果はserver先行確定。停止clickは演出のみ。表示は3列、抽選は条件付き（item→enchant→level）。統計的完全独立は採らない。animation skip / reduce motionを許可。skill modeは不採用。
- 影響: `02-ENCHANT-GACHA.md`、ガチャMVP。

### Q-032 確率と救済
- 状態: 決定済み（D-028）
- 内容: `/gacha odds`でレア別level帯と概算weight（主帯90/上振れ10）を公開。同一ticketレアで上振れ以外が連続90回の次を上振れ保証。catch-upはガチャ外（Q-074）。duplicate救済はMVPなし。
- 影響: `02-ENCHANT-GACHA.md`。

### Q-033 unsafe enchant
- 状態: 決定済み（D-031）
- 内容: ブロック・食料含む広範囲itemに、バニラenchantを相性不問でランダム付与。意味不明OK。enchantは初回から全開放。curseも出す。Bridge効果は後追い可（未実装でも付与・表示）。
- 影響: `02-ENCHANT-GACHA.md`、`FuguEnchantBridge`。D-029のcurse初期OFF/実効果のみ制限を上書き。

### Q-034 ガチャ画面
- 状態: 決定済み（D-029）
- 内容: Paper sessionが正本。MVPはserver inventory GUI。Fabricは任意の見た目強化のみ。
- 影響: `02-ENCHANT-GACHA.md`、Companion protocol。

## 報酬・daily

### Q-040 ログイン報酬
- 状態: 決定済み（D-032）
- 内容（D-032）:
  - 日区切り: `Asia/Tokyo` **02:00**。
  - 受け取り: 自動付与しない。**お知らせ風の専用GUI**でclaim。
  - streak: **連続（猶予1日）** と **累積（減らない）** の両方。
  - 未受け取り: 消さずバックログ。保持上限 **90日**（D-050）。
  - 毎日ticket: Common必須1 + 10% Uncommon追加（D-030）。
  - **マイルストーン（累積）**: 7日で **Rare ticket 1**、30日で **Epic ticket 1**（通常枠と別。各閾値1回限り）。
- 残件: お知らせGUI見た目詳細。
- 影響: `04-REWARDS-QUESTS.md`、I-030。

### Q-041 daily challenge
- 状態: 決定済み（D-033 / D-052）
- 内容（D-033）:
  - 枠: **共同1**（全員共通）+ **個人2**。日区切り `Asia/Tokyo` 02:00。rerollなし。GUI claim。
  - 個人カテゴリweight: **簡単25 / 変化球75**。
  - ミニオン/自動化: 進行に数える（有効）。
  - 報酬: 共同クリアで50コイン+Common、個人各30コイン、3件全部でUncommon追加。
  - **N表・正式pool・共同ボス貢献（1%ダメまたは30秒）はD-052**。
- 残件: なし（微調整はconfig）。
- 影響: `04-REWARDS-QUESTS.md`、I-031、I-070、ticket供給。

### Q-042 連続接続ボーナス
- 状態: 決定済み（D-025 / D-056）
- 内容:
  - I-030とは別。連続オンライン。切断で即リセット。GUI claim。`Asia/Tokyo`。
  - **15分ごと**: **`150` ふぐコイン**。**60分ごと**: Common ticket `1`（同時到達で両方）。
  - 日次base cap: 15分枠 `8` / 60分枠 `4`。
  - upgrade: 累計接続 **20時間ごと**最大4段。段ごと +2/+1。天井 **16/8**。課金なし。
  - AFK強化なし（ゆるめ）。ticket IDはガチャCommonと共通。`/onlinebonus`表示。
- 残件: なし（UI文言の微調整のみ）。
- 影響: `04-REWARDS-QUESTS.md`、I-032、I-011のticket供給。

## 経済

### Q-050 通貨
- 状態: 決定済み（D-018、D-024、D-048）
- 内容: scale=2、表示`ふぐコイン`、初期1000、MVP単一基軸。
- 安全上限（D-048）: 残高5000万、leg/request 100万、operation合計200万、hold 100万、tax/fee/payout 100万、legs 32、入力18桁。**日次SOURCE上限なし**（player/serverとも）。超過は拒否。
- 影響: `05-ECONOMY-GOVERNOR.md`、全transaction。

### Q-051 税
- 状態: 決定済み（D-038 / D-050）
- 内容:
  - 行き先: **split 約50% burn / 約50% treasury**。
  - Jobs日次: **0–500 → 0%**、**500超–2000 → 5%**、**2000超 → 10%**（超えた分だけ・D-050）。
  - AH／直接取引／市場: **2%**（D-050）。
  - **非課税**: カジノ、株、FX。ガチャ通貨課金は追加税なし。富裕税オフ。休眠税なし。
  - Jobs最終ネットはGovernor累進が主。soft capでゼロ支給にしない。
- 残件: なし（微調整はconfig）。
- 影響: `05-ECONOMY-GOVERNOR.md`、I-042、I-051、I-052、カジノ/株/FX。

### Q-052 目標と指標
- 状態: 決定済み（D-038 / D-050）・時給比率は後詰め可
- 内容: プレイヤー公開はbasket物価＋職業時給帯。詳細格差は運営向け。
  - **basket**: パン、オーク原木、鉄インゴット、石炭、エンドパール（D-050）。
- 残件: 時給目標比率の数値。
- 影響: `05-ECONOMY-GOVERNOR.md`、HUD。

### Q-053 村人
- 状態: 決定済み（D-037 / D-049）
- 内容:
  - 独自merchant風GUI。エメラルド→ふぐコイン。バニラ割引反映。
  - ぶつぶつ: **先に渡す個数を増やして価値を寄せ**、なお足りない分は **全部コイン補填**。半分こハイブリッドはしない。余剰コイン返却なし。
- 残件: バニラ割引式の寄せ方、stack上限時の表示。
- 影響: `05-ECONOMY-GOVERNOR.md`、I-040、I-041、Price Oracle。

### Q-054 KimiとAI worker
- 状態: 決定済み（D-047 / D-049 / D-051）・キー実体は運用時
- 内容:
  - 経済: **Kimi K2.7 Code**（標準。HighSpeed初期なし）、匿名aggregate、proposal-only worker。
  - **guardrail内は自動反映**。職業倍率も同様（D-049）。
  - **最低sample人数・稼働1週間ゲートなし**。
  - **APIキーは随時受領して接続可**。月予算ceiling目安 **$10〜20**（D-051）。
  - **Discord要約も初期から**。同じKimi候補・**別キー／別worker**。no-training必須、不可なら縮退（D-051）。
  - **2026-10-10 Jev に変更**: 経済 worker は Kimi ではなく TypeSafe `jev-1.13.0`。Discord 要約の Kimi 方針は残す。
- 残件: Discord 側の実キー設定、no-training条項の最終確認、channel allowlist名。経済の Jev キーは検証の worker 隣にあり、リポジトリには入れない。
- 影響: `05-ECONOMY-GOVERNOR.md`、`01-DISCORD-HUB.md`、I-041。

### Q-055 Jobs money intercept点
- 状態: 決定済み（D-022）
- 内容: **B** — `JobsPaymentEvent`で`set(CurrencyType.MONEY, 0)`し、boost/limit後の最終額をFugu `SOURCE`/`jobs_pay`へ投稿する。`setCancelled(true)`は使わない。
- 影響: `05-ECONOMY-GOVERNOR.md`、`FuguJobsBridge.jar`。

### Q-056 Jobs points / shopの通貨経路
- 状態: 決定済み（D-022）
- 内容: Jobs内部`POINTS`はJobs内完結。`shopItems.yml`のVault支払いは当面`FuguVaultBridge`互換write。専用BridgeはD-017不適合が実機で出た場合だけ追加する。
- 影響: Governor観測、D-017適合範囲。

### Q-057 Jobs + CMILibの26.2実機gate
- 状態: 決定済み（D-022）・検証待ち
- 内容: Jobs `5.2.6.6` + CMILib をPaper 26.2 / Java 25の必須smoke gateとする。artifact SHA-256は入手時にplatform BOMへ固定する。
- 影響: `09-CANDIDATE-MATRIX.md`、release train。

## 市場・カジノ

### Q-060 直接取引
- 状態: 決定済み（D-040 / D-050）
- 内容: `/trade <player>` で相手指定。**距離制限なし**。item・通貨・混在可。内容入りbag不可。取引税 **2%**。**combat中も可**。最終確認 **3秒**。
- 残件: なし（微調整はconfig）。
- 影響: `06-MARKET-CASINO.md`、I-050。

### Q-061 オークション
- 状態: 決定済み（D-040 / D-055）
- 内容: 全体チャットで **2分後開始を告知**＋参加ボタン。参加登録者のみ、チャットに **数値入力で入札**。BINはGUI併存可。内容入りbag不可。取引税 **2%**。
  - 製品: **AuctionHousePlugin第一試験**。チャット入札はFugu必須。
  - 2分窓切断: **資格維持**。開始後切断もhold維持。
  - 延長: 終了10秒以内で+15秒（上限なし）。数値は正整数のみ。再入札0.5秒無視。
- 残件: 実機での製品適合（不足時Lost-Auction／自作）。
- 影響: `06-MARKET-CASINO.md`、I-050。

### Q-062 カジノ
- 状態: 決定済み（D-038 / D-041 / D-054）
- 内容:
  - **非課税**（D-038）。
  - MVP種目: **ブラックジャック**、**PvPコイントス**（D-041）。
  - **プレイヤー向けstake上限なし**（技術ceilingと残高のみ）。
  - odds/RTP公開、server先行結果。**self-exclusionなし**（D-049）。**PvPコイントス手数料 0%**（D-050）。
  - **BJ規則（D-054）**: 6デッキ、S17、BJ 3:2、ダブル任意、スプリット1回、サレンダーなし、保険あり、サイドベットなし。RTP目安99.0〜99.5%。
- 残件: BJ有理数表の実装固定値（方針済み）。
- 影響: `06-MARKET-CASINO.md`、I-051。

### Q-063 リアルタイム株価取引・FX
- 状態: 決定済み（D-038 / D-039 / D-045 / D-051）・実アカウントは導入時
- 内容:
  - 非課税・現実市場・ふぐコイン決済。**初期から導入**。
  - provider: **案A**（無料〜安め。Finnhub第一・Alpha Vantage等フォールバック）。~$100級は不採用。
  - 遅延前提＋成行は **次の確定quoteでfill**。ランダム待ち **0〜2秒**。
  - **broker手数料 0.5%**。
  - 初期allowlist: 株 `AAPL` `MSFT` `NVDA` `TSLA` `7203.T`／FX `USDJPY` `EURUSD`。後から変更可。
  - 空売り初期なし。障害時は新規停止。
- 残件: 実APIキー、利用規約の最終確認、保有上限の緩め値。
- 影響: `06-MARKET-CASINO.md`、`05-ECONOMY-GOVERNOR.md`、I-052。

## RPG

### Q-070 極端ポーション
- 状態: 決定済み（D-043 / D-052）・後段候補は残
- 内容: 種類多め。negativeも2倍対象。FOV opt-out/clamp必須。
  - **MVP 13種の数値・duration・順はD-052表**（効果2倍／FOV／重力／scale／ダメ振れ／満腹／うんこ系）。
- 残件: 各recipe、後段候補の実装順。
- **2026-10-10**: Companion を本番で強制導入するとユーザーが決定。FOV 広／狭は Companion の S2C 信号で実装する（B-064）。サーバーだけで完結する 11 種は B-063。
- 影響: `07-RPG-PROGRESSION.md`、I-060。

### Q-071 affix
- 状態: 決定済み（D-043 / D-052）
- 内容: ツール＋防具、最低1、5レア。repair/金床/smithingは維持。reroll後段。
  - 初期pool: 攻撃+/掘削+/耐久+/移動+/落下耐性/幸運薄め。**grindstoneでは消さない**。
- 残件: レア別数値帯の微調整。
- 影響: `07-RPG-PROGRESSION.md`、I-061。

### Q-072 生涯XP/ルーン
- 状態: 決定済み（D-043 / D-052 / D-053 / D-060〜D-065）
- 内容: vanilla獲得XP累積台帳。入口7閾値はセンター。**円状二本立て**（一般RPG常時＋職／ハント）。外側ほどニッチ（D-061）。SPはD-060。強さは **％基準（D-062）**。respecは **コインで剥ぐ**（単葉／内側からの一括・D-063）。解放は累計XP→SP。**各スポーク約10ノード**（D-064）。**攻撃スポークATK01〜11採用**（D-065）。
- 残件: 円GUI詳細。**他スポーク／職葉は一旦停止**（D-066）。攻撃のリーチ上限・夜刃％の微調整のみ。
- 影響: `07-RPG-PROGRESSION.md`、I-062、I-065。

### Q-073 日数難度
- 状態: 決定済み（D-043 / D-052）
- 内容: **稼働日のみ進行**。seasonなし。**+8%/日・上限なし**（D-071）。partyはmax寄り。
- 影響: `07-RPG-PROGRESSION.md`、I-063。

### Q-074 catch-up
- 状態: 決定済み（D-043 / D-052）
- 内容: 明示XP/drop。**最大+25%**（差が縮むと減衰）。ガチャ隠れ確率いじり禁止。弱いふり対策あり。
- 影響: `07-RPG-PROGRESSION.md`、I-063。

### Q-075 作業台レベルとレアaffix
- 状態: 決定済み（D-043）
- 内容: **個人進捗**、craft回数で上昇、affix rarity **weight改善**（保証枠増なし）。ツール＋防具。
- 影響: `07-RPG-PROGRESSION.md`、I-064、I-061。

### Q-076 協力ハント
- 状態: 決定済み（D-034 / D-052 / D-053 / D-058 / D-060 / D-061）
- 内容:
  - MMOボス。22:00／鈍化40%／高Lv1.3倍／投票過半数CD6h。**2人以下不可**。
  - コイン **80〜150**。ticket％表D-052。AFK60秒無報酬。claim **72h**。
  - MVP: ダメ／支援。職スキル: **軽い1つ・CD大**。**強化は円状職ツリー**（D-061）。
  - ボス: **MythicMobs Free優先・鯖向け調整**（D-058）。Premium/MEは後段任意。
- 残件: Mythic実機調整、ツリー絶対％・respec・円GUI。
- 影響: `07-RPG-PROGRESSION.md`、`02-ENCHANT-GACHA.md`、I-065、Jobs、ticket供給。

## バッグ

### Q-080 バッグ形態とtier
- 状態: 決定済み（D-036 / D-050 / D-057）
- 内容（D-036）:
  - 形態: 手持ち袋 → GUI。常用オープンは原則1つ。
  - rarity: Common〜Legendary（ガチャ同名）。
  - **種類制限なし**。入れ子（bag/shulker等）のみ禁止。
  - 内部stack（仮想）: 512 / 2,048 / 8,192 / 32,768 / 131,072。
  - slot目安: 9 / 18 / 27 / 36 / 54。
  - 死亡keep: bagは原子単位＋escrowロック（§7.1）。
  - 製品: **自作 FuguBags**（2026-08-13）。ProbablyBackpacks は license Unspecified かつ stack 1024 不足で不採用。空bagのみAH可。
- 残件: 検証スモーク。
- 影響: `08-MINIONS-BAGS.md`、I-071、D-035。

### Q-081 ownership/lifecycle
- 状態: 決定済み（D-036 / D-050）・細部は残件
- 内容: 内容入りはAH/直接取引不可（空は可）。死亡は袋ごと（中身はinstance維持）。死亡keepは原子単位。**soulboundなし**（D-050）。
- 残件: 専用譲渡の細部、tier downgrade時overflow。
- 影響: `08-MINIONS-BAGS.md`。

## ミニオン

### Q-082 ミニオンoffline処理
- 状態: 決定済み（D-022）
- 内容: MVPはAxMinions defaultどおり **chunk loaded時のみ**。offline catch-upなし。chunk loader乱用は運用で抑制。Fugu側上限付きoffline simulationとserver停止時間の扱いは後phase。Jobs同時loaded smokeはQ-057と合わせて実施。
- 影響: `08-MINIONS-BAGS.md`、Economy Governor。

## ペット・移動（新規・未対話）

### Q-090 ペット装備
- 状態: 決定済み（D-069）
- 内容: Shift+RMB GUI。頭・胴・足＋武器1。狼・狐は口くわえ。防具外見なし。オーナーのみ。死亡時装備ドロップ。抱っこ／おすわり系ペットリュック（肩から顔のぞき希望）。馬系は対象外。下ろしはShift+Q。運搬中も被弾・窒息あり。Fugu自作。
- 残件: 防具％、正式allowlist、顔のぞき見た目。
- 影響: `03-PLAYER-UX.md`。

### Q-091 地上ランダムTP
- 状態: 決定済み（D-070）
- 内容: 安全な地上へランダムTP。アイテム＋`/rtp`。OWのみ。**見つからなければ再探索**（上限付き）。**500ふぐコイン**、CD3分、戦闘中不可。範囲500〜3000帯。
- 残件: 再探索回数／タイムアウトの実数、巻物レシピ。
- 影響: `03-PLAYER-UX.md`。

### Q-092 魔法の鏡（テラリア風）
- 状態: 決定済み（D-071）
- 内容: ベッド／リスポーン優先、なければワールドスポーン。再利用アイテム。詠唱約3秒。**鯖店 50,000**で販売。**使用1回 1,500**。CD5分。戦闘中不可。全次元可。
- 残件: 店の置き場所・見た目。
- 影響: `03-PLAYER-UX.md`。

## 決定済み

### D-001 基本構成
- 決定日: 2026-07-25
- 内容: Paper 26.2 + Fabric client companion + 一括pack。
- 理由: Paper plugin資産とclient専用UIを両立するため。
- 影響: 全ファイル。

### D-002 対象規模
- 決定日: 2026-07-25
- 内容: 身内・少人数。
- 理由: ユーザー回答に基づく。全員へ同一packを配り、単一serverから始めるため。
- 影響: Discord配布、AI sample数、DB、運用負荷。

### D-003 製品選定
- 決定日: 2026-07-25
- 内容: 無料・OSS優先。有料は代替不能な場合のみ。
- 理由: ユーザー回答に基づき、改造可能性、再配布、長期保守を優先するため。
- 影響: EcoItems優先、MMOItems等は後順位。

### D-004 AI権限
- 決定日: 2026-07-25
- 内容: 経済用Kimiは匿名化aggregateの分析と提案だけ。全AI workerへgame stateの直接変更権限を与えない。
- 理由: 誤出力やprompt injectionがゲーム状態へ直接反映されることを防ぐため。
- 注記: Discord catch-upは別worker。初期からKimi要約可（D-051）。redact・no-training必須。
- 影響: Economy Governor、Discord catch-up。

### D-005 基軸通貨の正本（問題①）
- 決定日: 2026-07-25
- 内容: `FuguCore.jar`内Currency Coreのimmutable postingを残高・金融履歴の唯一の正本とし、現在残高は再構築可能なprojectionとする。`VaultUnlocked` + `FuguVaultBridge.jar`は既存plugin向け互換入口とする（具体的JAR境界はD-014）。D-017確定後はreadまたは非同期commit後応答に適合するwriteだけを対象とし、main thread同期writeは製品別Bridgeで安全に非同期化できなければ非対応とする。
- 理由: idempotency、operation status、hold/capture、balanced postingを自前で保証し、providerと監査台帳の二重正本を避けるため。
- 注記: serverは新規開始のため既存残高migrationは不要。EssentialsXは非経済機能へ利用できるが、EssentialsX Economy等を同時provider登録しない。
- 影響: `00-ARCHITECTURE.md`、`05-ECONOMY-GOVERNOR.md`、`09-CANDIDATE-MATRIX.md`。

### D-006 QuickShop売買の所有者（問題②）
- 決定日: 2026-07-25
- 内容: QuickShop-Hikariの看板・チェスト・店舗UXを残し、決済と商品受取は`FuguQuickShopBridge.jar`からCoreのversion付きOperation service APIへ渡す。必要APIが不足する場合はQuickShop風shopを自作する。
- 理由: QuickShop標準のin-process rollbackだけに依存せず、売買operation、posting、受取権、再起動時照合をFugu側で永続化するため。
- 採用条件: 決済前cancel/置換、安定shop ID、排他lock、在庫前後状態、標準入出金・税の二重実行防止。
- 影響: `00-ARCHITECTURE.md`、`05-ECONOMY-GOVERNOR.md`、`06-MARKET-CASINO.md`、`09-CANDIDATE-MATRIX.md`。

### D-007 Transaction境界（問題③）
- 決定日: 2026-07-25
- 内容: `FuguCore.jar`内のOperation Coordinator/Currency/Entitlementを金融postingと非通貨entitlementの唯一のDB transaction ownerとする。業務commit pointは両方が同じtransactionで確定した時点とする（具体的JAR境界はD-014）。
- 理由: 「課金のみ」「受取権のみ」が確定する別DB間の部分成功を防ぐため。
- 影響: `00-ARCHITECTURE.md`、`02-ENCHANT-GACHA.md`、`04-REWARDS-QUESTS.md`、`05-ECONOMY-GOVERNOR.md`、`06-MARKET-CASINO.md`。

### D-008 Entitlement適用範囲（問題④）
- 決定日: 2026-07-25
- 内容: Fuguが管理するitem、permission、ガチャ、報酬、shop、auction、escrow返却等の全非通貨配布を共通entitlement経由にする。即時受取はcommit後の最適化とする。
- 理由: 機能ごとの直接配布、地面drop、個別mailboxをなくし、満杯・offline・依存停止・再起動を共通処理するため。
- 影響: `00-ARCHITECTURE.md`、`02-ENCHANT-GACHA.md`、`04-REWARDS-QUESTS.md`、`06-MARKET-CASINO.md`。

### D-009 Claim handoff（問題⑤）
- 決定日: 2026-07-25
- 内容: 一意な`claim_attempt_id`とitemの一時受取票、短時間inventory lock、playerdata保存barrier、再起動時のDB状態・受取票・control context照合を使い、実質一回配布を目標とする。D-016のfenceを跨いだ旧attemptを再commitせず、監査付きreconciliationで安全に収束できない場合や判定不能時は再発行せず`claim_status=UNKNOWN/QUARANTINED`へ移す。
- 理由: Fugu DBとMinecraft player inventoryを同一transactionにできないため。
- 注記: Paper 26.2で保存完了を確証できるかを実機spikeする。厳密なexactly-onceとは表現しない。
- 影響: `00-ARCHITECTURE.md`、DeliveryService、全非通貨配布adapter。

### D-010 Backup方式（問題⑥）
- 決定日: 2026-07-25
- 内容: 日常のオンラインsnapshotと、災害復旧に使う定期的な完全停止backupを併用する。正式な復元点は、D-016の`control_transition_status=MAINTENANCE_READY`を確認後、world/playerdata/Fugu DB/全plugin DB/設定/全JAR/immutable platform release manifest/採用済みcontrol契約を同じbackup epochで保存した完全停止backupだけとする。backup epochと`control_epoch`は分離する。
- 理由: 稼働中にlockされたplugin DBを単純コピーすると、複数storeが別時点となり、課金・受取・在庫を整合して復元できないため。
- 運用条件: process停止や`control_transition_status=STOPPED_UNVERIFIED`だけを正常drain/backup準備完了と扱わない。SQLiteはwriter/read connectionの正常closeを必須とし、残存`-wal`はDB本体と同じbackup集合へ含める。`-shm`は復元正本にせずDB+WALから再構築する。remote upload成功とhash照合までlocal copyを削除しない、別媒体に最低2世代、quota/lock除外を成功扱いにしない、定期復元試験を行う。
- 影響: `00-ARCHITECTURE.md`、release/運用手順、全stateful plugin。

### D-011 Fugu DB障害時運用（問題⑦）
- 決定日: 2026-07-25
- 内容: Fugu DB異常時はCoreの共通admissionを即時fail-closedし、D-016のepoch fence、writer barrier、上限付きdrain、永続分類、quiesce経路でserver全体をmaintenanceへ移行する。要求をqueueして復旧後に遅延実行しない。safe fence/drainを確認不能ならcontrollerがPaperを`control_transition_status=STOPPED_UNVERIFIED`として停止し、`controller_desired_state=MAINTENANCE`を維持する。
- 理由: 決済失敗後の商品・報酬だけの付与、古い価格・在庫での遅延処理、memory queue消失を防ぐため。
- 復旧条件: Paper/Coreは`core_local_state=MAINTENANCE`から開始し、schema、posting balance、hold、`operation_status=PENDING`/`UNKNOWN`/`QUARANTINED`、`claim_status=CLAIMING`/`PENDING_RETRY`/`DELIVERED`/`UNKNOWN`/`QUARANTINED`、受取票、control契約、Vault provider、Bridge/第三者plugin healthを検査する。D-016の解除gateとD-019の独立human 2名によるstep-up dual approval後だけ`ACTIVE`にし、自動解除やtime-lock代替を許可しない。
- 影響: `00-ARCHITECTURE.md`、`05-ECONOMY-GOVERNOR.md`、全transaction/entitlement adapter。

### D-012 必須Companion handshake（問題⑧）
- 決定日: 2026-07-25
- 内容: 専用Fabric Companionをconfiguration phaseで検証し、Mod/version/必須feature/protocol/`client_contract_id`が適合するまでworld参加へ進めない。このgateを安定提供できないPaper buildは採用しない。
- 理由: play-phase検証では、未導入clientでもjoin reward、presence、権限、経済・配布等の副作用が先に発火し得るため。
- 失敗時: 未導入、timeout、version、feature、protocol、`client_contract_id`不一致を区別してworld参加前にdisconnectする。server BOM全体を表す`deployment_id`の差だけではclientを拒否せず、play-phase隔離worldをfallbackにしない。
- 検証: configuration payload/task保留/timeout/disconnect、再configurationの冪等性、`PlayerJoinEvent`未発火を固定Paper buildで試験する。
- 影響: `00-ARCHITECTURE.md`、`INDEX.md`、`FuguCompanionBridge.jar`、Fabric Companion、immutable platform release manifest。

### D-013 Paper内外のprocess境界（問題⑨）
- 決定日: 2026-07-26
- 内容: ゲーム状態へ同期アクセスするevent、`FuguCore.jar`、既存plugin BridgeだけをPaper JVMへ置き、`EconomyProposalWorker`、`CatchUpSummarizer`、`MediaGateway`、画像・音声変換sandboxを別OS process/containerへ分離する（具体的JAR境界はD-014）。
- 理由: Paper pluginを別jar/moduleへ分けても、main thread、heap、GC、OOM、無限loop、共有resource枯渇は同一JVM内で隔離できないため。
- 障害時: 外部worker障害では該当するAI・catch-up・media機能だけを停止または縮退し、基本chatと通常gameplayを継続する。`FuguCore.jar`/Fugu DB障害はD-011どおり全体maintenanceへ移行する。
- Paper側契約: bounded queue、request/response上限、timeout、circuit breaker、health checkを持ち、main threadで外部応答を同期的に待たない。外部workerへPaper API、game state write、Currency Core、console権限を与えない。
- 影響: `00-ARCHITECTURE.md`、`01-DISCORD-HUB.md`、`05-ECONOMY-GOVERNOR.md`、`INDEX.md`。

### D-014 Core/Bridge JAR境界（問題⑩）
- 決定日: 2026-07-26
- 中核: `FuguCore.jar`を唯一の中核JARとし、Currency Core、Operation Coordinator、Entitlement/Delivery、Fugu DBのschema/migration/maintenance/recoveryを置く。
- Bridge: `FuguVaultBridge.jar`、`FuguCompanionBridge.jar`、`FuguEconomyGovernor.jar`、`FuguDiscordHub.jar`、`FuguQuickShopBridge.jar`、`FuguJobsBridge.jar`およびRewards/Auction等の製品別adapterは薄いBridge JARとして分離する。
- 依存/API: 依存はBridge/機能 → Coreの一方向だけとし、CoreはQuickShop、Vault/VaultUnlocked、DiscordSRV等の個別製品を参照しない。BridgeはCoreのversion付きservice APIだけを利用し、対応API versionを起動時に検証する。
- DB ownership: Fugu DBの全schema/write権限はCoreだけが所有する。BridgeへDB credentialを与えず、直接SQL、repository、migration、残高・posting・entitlement/mailbox更新を禁止する。
- 障害時: 任意Bridgeが未導入、停止、更新失敗、API非互換でも、Coreは確定済み残高、immutable posting、entitlement/mailboxを維持する。該当する新規入口とUIだけを停止し、memory queueから古い操作を自動再実行しない。Core/DB障害はD-011どおり全体maintenanceへ移行する。
- process境界: このJAR分割はprocess isolationではなく、全Paper JARは同じJVM資源と障害を共有する。AI、`MediaGateway`、画像・音声変換はD-013どおり外部processに置く。
- 理由: 金融・配布の不変条件とDB lifecycleを単一ownerへ集約しつつ、製品固有連携を交換・停止可能にし、Coreへの逆依存と直接DB更新を防ぐため。
- 影響: `00-ARCHITECTURE.md`、`INDEX.md`、`01-DISCORD-HUB.md`、`05-ECONOMY-GOVERNOR.md`、`06-MARKET-CASINO.md`、`09-CANDIDATE-MATRIX.md`、全Bridge/adapter。

### D-015 リリース原子性とrollback境界（問題⑪）
- 決定日: 2026-07-26
- release train: 必須server componentと必須client packを検証済み一括releaseとして固定する。任意Bridgeだけ、platform manifestにversion/hashと試験済みCore service API互換範囲を宣言したうえで独立更新を許す。
- manifest: `packwiz pack.toml`はclient依存manifestの正本として残し、その上位にimmutable platform release manifestを置く。Paper build/hash、Java distribution、外部lifecycle controller/control API/store schema、`FuguCore.jar`、Core service API/DTO version、必須Bridge version/hash、DB/config schema version、Fabric Loader/API、Companion Mod/client pack、外部worker契約version、stateful第三者pluginのversion/migration情報を含める。
- 識別子: `deployment_id`はserver BOM全体を識別し、`client_contract_id`はD-012のconfiguration handshakeで許容するclient protocol/pack契約を識別する。任意Bridge更新で`deployment_id`が変わっても、`client_contract_id`が同じならclientを拒否しない。
- preflight/state: Paper起動前の外部verifierがmanifest、hash、必須artifact、lifecycle controller/control API/store schema、Core/Bridge version/API/schema互換性を検査する。更新順序を`external preflight` → D-016の`maintenance transition/fence/drain` → D-010の`verified cold backup` → `bundle配置` → `migration` → `invariant/smoke test` → D-019の独立human 2名によるstep-up dual approval付き`ACTIVE`に固定し、`ACTIVE`までjoin・取引を開放しない。
- migration: `backward-compatible`、`verified down-migration`、`irreversible`に分類する。分類はcomponent部分rollbackを許可するものではない。旧Coreが未対応の新schemaを検出した場合はread/writeせず起動拒否する。stateful第三者pluginもrollback可否が未検証なら`irreversible`相当とする。
- rollback境界: migration後のCore/JARだけの差し戻し、DBだけのrestore、component部分rollbackを禁止する。`ACTIVE`前かつ新format書込み前だけ検証済み旧bundleへ戻せる。`ACTIVE`後または新format書込み後は原則forward-fixとし、戻す場合はD-010の同一backup epochからworld、playerdata、Fugu DB、全plugin DB、設定、全JAR、platform manifest/control契約を一式restoreし、D-016どおりlocal `MAINTENANCE`と新しい`control_epoch`から再開する。
- 不一致時: 必須component不一致はPaper起動または`ACTIVE`遷移を拒否する。任意Bridge不一致はD-014どおり該当機能と新規入口だけを停止し、Coreの残高、posting、entitlement/mailboxを保持する。
- 理由: server/client/dataの組合せずれと部分rollbackによる不可逆な状態破壊を防ぎつつ、client契約を変えない任意Bridge更新で不要なclient拒否を避けるため。
- 影響: `00-ARCHITECTURE.md`、`INDEX.md`、`09-CANDIDATE-MATRIX.md`、D-010 backup運用、D-012 handshake、全release/deploy手順。

### D-016 maintenance/ACTIVE control planeとfencing（問題⑫）
- 決定日: 2026-07-26
- control plane: Paper外のcontrollerがPaper起動前・停止中も`controller_desired_state`、期待する`deployment_id`、単調増加`control_epoch` high-watermark、`control_transition_status`をcontroller専用durable storeへ保持する。controller storeを独立してbackupし、restart/game restoreでもepochを巻き戻さない。controller state喪失・破損時は`ACTIVE`を禁止し、Coreのread-only診断/監査等から最大観測値を確認して全値より大きいepochを再確立する監査済みoperator recoveryを要求する。`FuguCore.jar`が採用済み契約、`core_local_state`、共通admission、writer barrier、Fugu DB上のoperation状態を所有し、controllerはFugu DBへ直接read/writeせずCoreのDB ownership（D-014）を維持する。
- 起動/ACTIVE: controllerは起動世代ごとにhigh-watermarkより大きい新しいepochのmaintenance契約を先に保存し、Paper/Coreは`core_local_state=MAINTENANCE`から開始して前回`ACTIVE`へ自動復帰しない。`effective_lifecycle_state=ACTIVE`はcontroller/Core双方が同じ`deployment_id` / `control_epoch`で許可し、全health/gateが成立した場合だけ導出する。片側不明・不一致・到達不能、有限heartbeat/lease失効、controller単独の許可はfail-closedとする。
- admission/fencing: Coreが全Bridge、管理command、scheduled/background task、transaction、entitlement、claimへ共通gateを提供する。各operationは仮受理時の`control_epoch`と必要な`deployment_id`をqueue commandへ伝播し、operation/control行のCOMMIT後だけdurable受付とする。金融posting、entitlement、claim state、world/playerdata等のdurable side effect直前にCoreが現行契約を再検証し、旧epochのcommitとepoch付け替えretryを拒否する。
- maintenance遷移: `新規admission停止` → `epoch更新/fence` → `writer barrier` → `上限付きin-flight drain` → `operation_status=PENDING`または`claim_status=PENDING_RETRY`/`UNKNOWN`/`QUARANTINED`への永続分類 → `world/playerdata/第三者plugin quiesce` → `invariant検査` → `control_transition_status=MAINTENANCE_READY`確定の順とする。timeout/応答不明をmemory queueから自動再試行せず、全待機に設定可能な有限上限を必須とし、無限待機を禁止する。
- hard-stop/cold backup: Core/DB応答不能でsafe fence/drainを確認できない場合、controllerはPaperを停止し、`controller_desired_state=MAINTENANCE`を維持して`control_transition_status=STOPPED_UNVERIFIED`へ記録する。process停止だけを正常drain、`control_transition_status=MAINTENANCE_READY`、D-010のverified cold backup準備完了として扱わない。
- 解除gate: manifest/preflight、schema/API、DB invariant、pending/unknown/quarantined operation・claim、Bridge health、world/playerdata、必要な第三者plugin quiesce/health、controller/Core control契約一致を検査し、D-019の独立human 2名によるstep-up dual approval付きの監査可能な明示操作でのみ`ACTIVE`を許可する。controller/Core一致はmachine gate、human approvalは別のhuman gateであり双方を要求する。自動解除とtime-lock代替は禁止する。admission停止・quiesceを確認できない第三者pluginは正式cold backup/release gateを満たさず、確認可能ならPaper完全停止後だけ安全と扱う。
- 統合: D-011のDB障害maintenance、D-010のcold backup、D-015のrelease state machineは本control planeと同じ遷移・fence・解除gateを使用する。`control_epoch`とbackup epochは別用途の識別子として分離する。
- 理由: 単純なmaintenance flag、process停止、Bridge個別判定では、古い非同期処理の遅延commit、部分開放、曖昧operationの再実行、backup/releaseの誤成功を防げないため。
- 影響: `00-ARCHITECTURE.md`、`INDEX.md`、`05-ECONOMY-GOVERNOR.md`、D-010/D-011/D-014/D-015、全Bridge・transaction・entitlement・claim・release/deploy実装。

### D-017 SQLite runtime/durability契約（問題⑬）
- 決定日: 2026-07-26
- 採用: 少人数・単一Paperの初期Fugu DBはlocal fixed NTFS上のSQLite `WAL` + `synchronous=FULL`とし、`FuguCore.jar`内の専用single-writer executor/connection 1本だけがwriteする。SMB/NAS、同期directory、外部writerを禁止する。
- thread/queue: Paper main threadでDB read/write、COMMIT、checkpoint、DB Future待機を行わない。通常業務とcontrol taskを同じwriter順序へ直列化し、control用予約laneを持つbounded queueへimmutable commandだけを渡す。件数/概算byte/ageのhard cap、高水位、deadlineを必須とし、full時はside effect前に`CORE_BACKPRESSURE`として拒否して別memory queueへ移さない。各command/transactionにも有限のwall-clock、statement数、変更row数、入力/生成byte上限を設け、上限超過を部分commitせずrollbackする。持続するwriter停止/queue滞留はD-011/D-016へ昇格する。
- commit/result: 原則`BEGIN IMMEDIATE`を使い、idempotency、残高、業務状態、D-016のepoch fenceをwriter内で再検証する。SQLite `COMMIT`正常終了後だけ成功を返し、queue投入をdurable受付と呼ばない。`operation_status=PENDING`もoperation/control context行のCOMMIT後だけ返す。caller timeout/response喪失はstatus照会する。COMMIT成否不明時はblind retryせずgateを閉じ、DB復旧後にoperation/idempotency/posting/entitlementを照合し、確定不能時だけ監査transactionで`operation_status=UNKNOWN`を永続化する。
- runtime profile: `journal_mode=WAL`、`synchronous=FULL`、全connectionの`foreign_keys=ON`、有限`busy_timeout`、Core管理checkpointのため`wal_autocheckpoint=0`、read connectionの`query_only=ON`、shared cache不使用を起動時にquery-backする。JDBC/native artifact、`sqlite_version()`、compile optionsをplatform manifestへ固定し、不一致時は`ACTIVE`を拒否する。`busy_timeout`とretryの合計時間を有限にする。
- checkpoint/disk: 通常はwriter executor上のtransaction外で`PASSIVE` checkpointを実行し、`RESTART`/`TRUNCATE`はmaintenanceでread停止/writer drain後だけ行う。WAL進捗とDB/TEMP/snapshot volumeのsoft/hard reserveを監視し、hard割れ・checkpoint不能はD-011へ昇格する。
- error/recovery: transaction開始前で未commitが確証できる`SQLITE_BUSY`だけを同一operation/idempotency/control epochかつ有限deadline内でretryできる。`FULL`、`IOERR`、想定外`READONLY/CANTOPEN`、`CORRUPT/NOTADB`、writer死亡、COMMIT outcome不明、PRAGMA/invariant不一致等はfail-closedとする。破損原本を自動修復せずsidecarと共に保全し、監査付きsalvageまたはD-010の同一backup epoch一式restoreを行う。DBだけを戻さない。
- Vault境界: 標準Vault同期writeでPaper main threadを待機させたり、COMMIT前に楽観的成功を返したりしない。製品別Bridgeで元eventをcancelして非同期operation化できないwrite経路は非対応としてfail-closedにする。
- 保証範囲: `FULL`もstorage firmware、controller、filesystem/OS障害まで絶対保証しないため、D-010のbackup/restore rehearsalを維持する。power-loss試験は本番ではなく同等storageの破棄可能環境で行う。
- PostgreSQL trigger: 複数writer/host、remote DB、HA/replication/PITR/強いrole分離が必要、または最適化後もcommit p99/queue age/backpressure/checkpoint starvation/RTO/RPO/file-lock干渉が継続的にSLOを満たさない場合に移行する。
- 影響: `00-ARCHITECTURE.md`、`INDEX.md`、`05-ECONOMY-GOVERNOR.md`、D-010/D-011/D-014/D-015/D-016、全Core DB/Bridge実装。

### D-018 Canonical amount・通貨契約（問題⑭）
- 決定日: 2026-07-27
- 採用: 推奨案A-2。canonical amountはJava signed 64-bit `long`、SQLite `STRICT` tableの`INTEGER`、単位は`currency_id`固有のminor unitとする。基軸通貨は`scale=2`（1 major = 100 minor）。全Moneyに`currency_id`を必須とし、DB/API/JSON/protocolのcanonical amountへfloating pointを使わない。
- immutable identity: `currency_id`、scale、minor unitの意味、`amount_contract_version`は作成後不変でIDを再利用しない。scale変更は新しい`currency_id`と明示conversion operationで移行し、過去postingを`UPDATE`/再解釈しない。表示名/symbol/安全上限等はversion付きmetadata/policyとして変更でき、operationへ適用versionを記録する。
- request/posting: 外部operationの`amount_minor`はcanonical ASCII decimal integer stringの正のmagnitudeだけを受理し、負数、zero/`-0`、小数、scientific notation、先頭`+`、不要な先頭zero、grouping/locale comma、空白、Unicode数字、入力長/上限超過を拒否する。signed `delta_minor`はCoreだけが生成し、`Long.MIN_VALUE`を到達不能にする。派生tax/feeが0 minorならzero legを作らない。
- human input境界: command/GUI等の人間向けmajor-unit入力だけは、locale非依存のASCII decimalを対象currencyのscaleへ`RoundingMode.UNNECESSARY`で完全変換できる場合に限って受理し、Core serviceへ渡す前にinteger minorへ正規化する。負数、zero/`-0`/`-0.0`、NaN/Infinity、sub-minor、scientific notation、先頭`+`、grouping/locale comma、空白、Unicode数字、過長、上限超過を拒否し、表示用format済み文字列をoperation APIへ再入力しない。
- balance: 1 operationのpostingはcurrencyごとにsigned delta合計0とし、SOURCE/SINKにも明示system account legを持たせる。異なるcurrencyを相殺しない。`tax_minor`等はpostingから導くsummaryで、balance projection/cacheは同じDB transactionで検証する派生値とする。黙示的mint/burnを禁止する。
- exact arithmetic/audit: Javaの加減算/符号反転は`Math.addExact`/`subtractExact`/`negateExact`、quantity×price、rate、posting合計等は上限付き`BigInteger`中間値から`longValueExact`へ変換する。canonical監査にSQL `TOTAL()`、`REAL` cast、floating aggregateを使わない。SQLite `SUM`は64-bit内を証明したbounded queryだけ、長期/全台帳はbounded page + `BigInteger`で集計する。overflow、不均衡、`REAL`混入はinvariant violationとしてadmissionを閉じ、D-017/D-011のfail-closedへ送る。
- API/wire: Java DTOは`currency_id` + `long amount_minor`、JSONはASCII canonical decimal integer string、binaryはprotocol versionで固定した明示byte orderのsigned int64または同じcanonical integer stringとする。外部requestのidempotency key再送はcurrency、amount、counterparty、quote ID等のcanonical payload hashが初回と一致する場合だけ同じ結果を返し、不一致を拒否する。
- Vault: `BigDecimal`経路は`setScale(scale, RoundingMode.UNNECESSARY)`後にexact minor conversionする。legacy `double`はfinite、positive、non-negative-zero（`-0.0`でない）ことを確認し、`BigDecimal.valueOf(double)` → `UNNECESSARY` → `longValueExact`とする。`new BigDecimal(double)`、epsilon、暗黙roundingは禁止する。Vaultへ返す値もminor → double → canonical minorのround-tripが一致する安全帯だけを対応範囲とし、通貨ごとのmax balance/operationをその内側に置く。未知currency名を基軸通貨へfallbackせず、D-017の同期write禁止境界を維持する。
- rate/rounding: 税率はbasis points（/10,000）、より細かい倍率は必要時ppm（/1,000,000）、casino odds/FX等は上限付きrational numerator/denominatorとし、free-form `double` rateを禁止する。税は原則operation全体のtax baseへ一度だけ`FLOOR`し、分割購入で丸めを回避できないようにする。splitはfloor後のlargest remainder順、同率はstable leg IDでtie-breakし、commit前に配分合計を検証する。burn/treasury/residual移動は明示postingにする。
- limits/config: 通貨/account種別ごとにmax balance、request principal、leg、operation total、hold、tax/fee/payout、leg count、rate、入力長の上限を持つ。**日次SOURCE上限は設けない**（D-048）。config amountはminor integer stringとし、`ACTIVE`前に既存値、相互関係、overflow headroom、Vault round-trip安全帯を検証する。不適合は起動/`ACTIVE`を拒否し、既存値をclampしない。ふぐコイン具体値はD-048。
- UI/FX: clientはserver確定integer balance/quoteとversion付き表示metadataをexact formattingするだけで、経済的roundingをしない。locale/grouping/symbolは表示限定。暗黙FXを禁止し、exchange専用operationへsource/destination currency/amount、quote ID/expiry、bounded rational rate/version、rounding rule、fee leg、residual ruleを記録し、各通貨内を別々にbalanceさせる。
- release gate: Core/Vault Bridge/Companion/config parserでgolden vectorとproperty/fuzz testを共有する。Long境界/overflow、limit±1、`0.01`/`0.1`/`0.29`/`0.1+0.2`、nextUp/down、NaN/Infinity/`-0.0`、異常表記、JSON/binary/Vault round-trip、通貨別balanced posting、deterministic remainder、projection rebuild、scale metadata mismatch時の`ACTIVE`拒否、migration後の過去posting不変を必須試験にする。
- 未決: なし（安全上限の具体値はD-048。表示名・初期残高・MVP単一基軸はD-024、基軸`scale=2`はD-018）。
- 理由: floating point・丸め・overflow・通貨scale変更・Vault変換・複数通貨相殺による台帳不整合を、入口から監査・表示・移行まで一つのexact contractで防ぐため。
- 影響: `00-ARCHITECTURE.md`、`03-PLAYER-UX.md`、`05-ECONOMY-GOVERNOR.md`、`06-MARKET-CASINO.md`、`09-CANDIDATE-MATRIX.md`、`INDEX.md`、全通貨Bridge/adapter。

### D-019 管理者・特権操作trust model（問題⑮）
- 決定日: 2026-07-28
- 採用: A案のrisk-tiered capabilities。人間の職務はdeny-by-default RBACで割り当て、実行時はoperation、target、currency、amount、件数、lifecycle state、有効期限を限定したcapabilityで認可する。起案者を数えない独立した人間承認者2名を運用前提として確保し、`admin`、`*`、Minecraft OP、Discord role、raw console sender、RCON、client Mod、GUI上の確認をFugu authorizationとして一括継承しない。
- 継承: D-014のCore/Bridge JAR境界、D-015のstrict release train、D-016のexternal controller + `FuguCore.jar`と`control_epoch` fencing、D-017のSQLite runtime/COMMIT契約、D-018のcanonical amount契約を変更せず、その上に認証・認可・承認・監査を追加する。controller/Core双方の一致は機械的なmachine gate、独立した人間2名の承認はhuman gateであり、片方を他方の代替にしない。

#### Principalとtrust boundary
- 製品に依存しない安定IDのhuman principalを人間identityの正本とする。Minecraft UUID/OP、Discord user、Discord bot、Paper console、RCON、external controller、CI/CD、`FuguCore.jar`、各Bridge、external worker、backup agent、DB/filesystem operator、command block/schedulerを別principalとして扱い、暗黙に同じ権限へ束ねない。
- Minecraft UUID、Discord user ID、OS identityは検証済みbindingであり、人名、display name、player名をidentityにしない。1つの検証済みbindingは同時にちょうど1つのactive human principalへだけ属する。承認gate対象の特権requestを起案するhuman initiatorと、そのrequestを承認する全human approverは、復元対象のFugu DB外にあるversion付き外部/運用identity registryが発行するproofing/correlation recordにより、複数accountを横断してcurrentかつdurableな内部`person_id`へ収束させる。human gateの独立性と起案者との差異はaccountやhuman principal IDではなく、同じauthoritative registry revision上のcurrent `person_id`で判定する。外部registryの署名付き単調増加`identity_registry_revision`、旧binding/person/correlation履歴、tombstoneはFugu DB restoreより常にauthoritativeであり、古いFugu DBから巻き戻し・削除・再登録できない。これは承認gate対象のhuman initiator/approver eligibilityだけの追加要件であり、特権requestを起案も承認もしない通常playerへ侵襲的な本人確認を要求しない。
- proofing未完了、同一binding/personの重複・競合、複数active principalへのsplit疑い、tombstone済み、またはcurrent correlationを証明できないidentityは、承認gate対象のhuman initiator/approverとして不適格とする。merge/rebind/recoveryでは旧principal、binding、correlationを検索可能な履歴としてtombstone化し、削除・再登録・別account作成後も現行`person_id`へ辿れるようにする。変更はregistry revisionを増加させ、影響する全sessionと、そのpersonが起案者または承認者として関与する全`approval_status=UNUSED` approvalを実行前に失効させ、別人性を再取得できないよう外部registryの履歴と照合する。共有accountを禁止し、unlink/rebind/recoveryはstep-up認証、全session失効、旧新binding/person/tombstone監査を必須とする。
- 同一Paper JVM内のBridge分離は責務・依存境界であってsecurity sandboxではない。Paper plugin全体がTCBになり得る。Core/JVM侵害はexternal audit checkpoint、immutable backup、D-015 release manifestで検出・復旧し、より強い予防隔離が必要になった場合はCore/DBを将来別processへ移す。

#### Authorizationとservice principal
- human roleの例は`player-support`、`moderator`、`economy-operator`、`entitlement-recovery`、`deployer`、`security-operator`、`auditor`、`approver`とする。roleは職務を表すだけで、実操作は対象・上限・期限を持つcapability scopeへ絞る。break-glassをstanding roleにしない。
- service principalへhuman roleを付けない。Bridgeごとに別credential、audience、最小scopeを持たせ、他Bridge、Core管理API、Fugu DBへ到達させない。external workerはread/proposal-only、Discord botは通知/proposal、CI/CDはartifact検証・upload・deployment proposal、controllerはlifecycle、client Modは入力補助だけを担当する。
- raw consoleへFugu state-write scopeを与えない。正規の管理経路はhuman identityを最後まで保持するauthenticated typed admin APIまたはconsole proxyとする。RCONは既定無効とし、必要な場合だけloopbackまたはmTLS gatewayでtyped requestへ変換し、human actorを保持できないcommandを拒否する。pluginによるconsole dispatch、command block、schedulerは独立service principalとして、列挙済みscopeだけを与える。

#### Privileged request envelopeとcommit
- 全特権command/APIは、`request_id`、`correlation_id`、state change時の`idempotency_key`、human/service actor ID、humanの場合の`person_id`、caller service、audience、origin channel、authn method/assurance/time、session IDと`session_generation`、秘密値を含まないcredential/key ID、requested/granted scopeを持つ。approval bindingへ短命なsession token値そのものを入れず、再認証・失効境界を表すassuranceとgenerationへ結ぶ。
- approval-bound canonical hashには少なくとも`request_id`、起案者の`person_id`/human principal、caller/audience/origin、authn assurance/`session_generation`、requested/granted scope、operation type/target/canonical payload、reason/case、`deployment_id`、`control_epoch`、`identity_registry_revision`、manifest/policy/`amount_contract_version`、`approval_policy_id`、`approval_policy_version`、`required_approval_count`を含める。これら3つのapproval policy fieldを含む全bound fieldはpersisted requestに保存し、各approvalはその全fieldから生成した同一canonical hashへbindingする。各approval recordにもbinding対象の`approval_policy_id`、`approval_policy_version`、`required_approval_count`とbound hashを保存し、hashだけを文脈なしで残さない。request/envelopeにはさらに`correlation_id`、各approvalのID・approver person/principal・approval time/TTL・`approval_status`・bound hash、result/error、before/after hash、Core operation/transaction IDを記録する。D-018の経済操作hashには`currency_id`、`amount_minor`、counterparty、quote/versionも含める。
- 外部identity registryは署名付き単調増加`identity_registry_revision`と、対象principal/binding/personのactive・eligibility・tombstone・conflict evidenceを発行する。controller/Coreは特権実行前に認証済みcontrol laneからcurrent revision/evidenceをdurably adoptし、request/approvalへそのrevisionをbindingする。merge/rebind/recovery、tombstone、競合検出はrevisionを必ず増加させ、影響する実行をfenceし、関連sessionと全`UNUSED` approvalを失効させてから新revisionをadmitする。未知・stale・期限切れ・署名不正・利用不能・high-watermark未満のevidenceではfail-closedとする。
- 特権実行の業務変更直前、同じD-017 writer/commit境界内で、Coreは最終current-state readとD-016 epoch fenceの後に、persisted requestの`approval_policy_id`、`approval_policy_version`、`required_approval_count`を含む全bound fieldからcanonical execution snapshotとapproval-bound canonical hashを再構築する。永続requestおよび全approvalとbyte-for-byte一致することを確認し、全bound field、`required_approval_count`と一致する正確なapproval件数、全approvalが`UNUSED`・未期限切れ・未取消であること、起案者のcurrent capability/scope・authn assurance・`session_generation`・revocation、承認gate対象のhuman initiatorと全human approverについて同じadopt済みregistry revision上のcurrent authoritative `person_id` correlationおよびactive/eligibility/tombstone/conflict/split evidence、起案者/承認者相互のperson独立性、current lifecycle/admission、`deployment_id`、`control_epoch`、adopt済みでfreshな`identity_registry_revision`、manifest/policy/`amount_contract_version`、current approval policyとのID/version/required-count一致、target/amount/count limitを再検証する。同じ人物の旧alias/principalはcurrent `person_id`へcollapseして独立人数に数えない。起案者を含むいずれかのcorrelation/evidenceがmissing、unknown、stale、unavailable、conflicting、split、tombstonedまたは他fieldと不一致なら業務変更前に拒否し、影響approvalを`CANCELLED`として再起案するか、期限切れなら`EXPIRED`とする。approval後に`approval_policy_id`、`approval_policy_version`、`required_approval_count`のいずれかが変更された場合は、影響する全`approval_status=UNUSED` approvalを`CANCELLED`へ遷移させ、旧requestを再解釈・自動upgradeせず、新しいrequestの作成と再承認を必須とする。
- writer transaction中にidentity registry、IdP、controller、HTTP、外部pluginへnetwork/external callを行わない。transaction内ではdurably adopted evidence/current high-watermarkとFugu DB上のcurrent stateだけを読む。adopt済みevidenceがfreshかつ外部high-watermarkと一致すると証明できなければ実行を開始せず、revision更新のadopt/invalidationが完了するまで拒否する。
- 上記recompute/revalidation後にだけ、必要な全approvalの条件付き`approval_status=UNUSED`から`CONSUMED`、execution snapshot、業務変更、local audit、outboxを同じD-017 transactionでall-or-nothingにCOMMITする。consume競合、件数不足、失効/取消、COMMIT成否不明は成功とせずgateを閉じて照合する。同じ`request_id`/idempotency keyかつcanonical hash一致のreplayは既存の確定結果だけを返し、approvalを再consumeしない。異payload再利用は拒否する。

#### Risk tier
- `R0 read-only`: health、redact済みstatus、invariant結果、typed scopeで許可された単一対象の機密read。通常認証で単独実行でき、機密readとaudit閲覧は記録する。bulk download、file生成、clipboard/外部channel転送、複数対象抽出など再配布可能なexportはR0に含めない。
- `R1 safe-side`: kick/mute、通知再送、事前列挙されたleaf service credentialのrevoke、`MAINTENANCE`移行、緊急停止。単独実行でき、fail-closedや被害停止を承認待ちにしない。root/controller/audit keyのrevoke・disable・rotationはR1に含めない。
- `R2 bounded traceable change`: versioned config上限内の小額compensation adjustment、未claimかつ上限内entitlementの発行/取消、確定状態に基づくpending claim再開、cold backup作成、leaf service credential rotation、事前承認範囲内のpolicy/rate canary、機密audit export。単独human + step-up再認証を要求する。機密exportは件数、fields、期間、用途、出力先、TTLをversioned policyで上限化する。上限超過は、versioned policyが昇格規則を定義している場合だけR3のdual approval経路へ送り、それ以外は拒否する。
- `R3 high risk`: SOURCE/mintまたは上限超過adjustment、配布済み/高価値entitlement修正、escrow強制解放、posting/deliveryを伴うquarantine解決、limit緩和、承認範囲外policy/rate、production deploy/migration、root/controller/audit keyのrevoke・disable・rotation、`MAINTENANCE`から`ACTIVE`への遷移。ここに列挙したoperationとR2上限超過から昇格した機密exportは、独立した人間2名双方のstep-up付きdual approvalを必須とし、対象に応じてmaintenance-onlyとする。その他のR3もdual approvalを既定とし、後述の条件を全て満たしてversioned policyへoperation単位で個別列挙された場合だけtime-lock代替を検討できる。
- `R4 destructive recovery`: verified cold backupのrestore/salvage、controller epoch再確立、identity trust root/recovery binding変更、audit purge/保持短縮、external audit checkpoint trust変更。maintenance-only、独立した人間2名のdual approval、immutable recovery plan hashを必須とする。
- R2/R3の数値threshold、対象、件数を自由入力や慣例で曖昧にしない。具体値はversioned policyへ固定して`ACTIVE`前に検証し、未設定・不適合なら上位tier側へ倒すか拒否する。昇格先の承認規則が未設定なら拒否する。

#### Dual approval
- dual approvalは起案者を数えず、互いに別`person_id`で起案者の`person_id`とも異なる2名のeligible human approverから、別々のapproval IDを1件ずつ得ることを意味する。principal/accountが別でも同じpersonなら独立と数えず、proofing未完了・binding競合・split疑い・tombstone identityを拒否する。起案者のapproval、同一personの二重approval、同一人物のMinecraft・Discord・OS上の別account、service principal、bot、controller、共有accountを数えず、2名双方へstep-up認証を要求する。
- 各approvalは前節の`approval_policy_id`、`approval_policy_version`、`required_approval_count`を含む同一approval-bound canonical hashへbindingし、`approval_status`を`UNUSED`、`CONSUMED`、`EXPIRED`、`CANCELLED`のいずれかとして永続化する。bound field、payload、epoch、deployment、manifest、policy、またはこの3 fieldのいずれかの変更で、影響する全`approval_status=UNUSED` approvalを`CANCELLED`へ遷移させる。既存requestの意味を新policyで再解釈・自動upgradeせず、新しいrequestを作成して全承認を取り直す。各approvalは一回限り、有限TTL、自動延長なしとし、具体的TTLはversioned policyで決める。
- 長時間restoreは2名が同じimmutable recovery plan hashへ承認し、plan変更時は両者から再承認を得る。D-016のcontroller/Core一致はmachine gate、起案者を除く別person 2名のapprovalはhuman gateであり、`ACTIVE`、restore等では双方を同時に満たす。

#### Time-lockによる限定代替
- 独立第二承認者の代替は例外である。非`ACTIVE`、versioned上限内、可逆、事前列挙済みのoperationに限り、起案者とは別personのeligible human approver 1名によるstep-up approvalを残した上で、同じapproverの実行直前step-up再認証、30分以上のtime-lock、別端末または別channelでのout-of-band確認、canonical内容hashの再表示、取消可能期間、外部監査を全て満たす場合だけ、2件目のhuman approvalを代替できる。起案者自身のapprovalだけでtime-lockを開始・完了しない。
- TTL、取消window、time-lockは、各bootで永続化したaccepted wall-clock high-watermarkと同一boot内のmonotonic elapsed timeを併用して判定する。process restart、boot ID変更、wall-clock rollback、versioned上限を超えるforward jump、clock source不明、または連続性を証明できない場合は全pending approval/time-lockを`approval_status=CANCELLED`または`EXPIRED`として再起案し、待ち時間を短縮も延長もしない。初期契約はrestartを跨ぐ継続を認めず、将来認める場合だけFugu restore外の認証済みexternal time/high-watermark evidenceとversioned policyを別途要求する。
- eligible operationと上限をversioned policy allowlistへ個別に列挙し、wildcardを禁止する。payload、epoch、deployment、policyの変更、approval TTL/clock異常、external audit sink保証喪失時は取消して再起案する。allowlistや上限が未決ならfail-closedで許可しない。
- `ACTIVE`、restore/salvage、identity trust root/recovery binding変更、audit purge/retention短縮、external audit checkpoint trust変更、controller epoch再確立、通貨mint、高価値または不可逆な配布、escrow強制解放、root/controller/audit keyのrevoke・disable・rotationにはtime-lock代替を絶対に許可しない。R3であることだけを理由に自動的なtime-lock eligibleにせず、これら以外でも可逆性、versioned上限、個別allowlistの全てを満たさなければdual approvalまたは拒否とする。

#### Break-glass
- break-glass credentialはoffline保管、短TTL、対象限定scopeとし、通常host/plugin configへ常置せず、通常認証失敗から自動fallbackしない。activation credential/JTIはFugu DBとは別のexternal controller durable storeで、1つのJTIを`break_glass_activation_status=UNUSED`から`CONSUMED`へ条件付き遷移させるのと、immutableなemergency session/result IDおよびoperation IDを記録するのを同じcontroller-store transactionで原子的にCOMMITする。COMMIT確認後だけ短命・更新不可・scope限定・1操作限りのemergency sessionを最大1つ発行し、session/JTIの再利用・再activation・別操作への振替を禁止する。controller storeが利用不能・破損・状態不明ならactivationを拒否する。
- controller-store COMMIT outcomeまたはresponse deliveryが不明ならblind retryもsession再発行も行わず、JTI/operation IDでauthoritative activation statusを照会する。`CONSUMED`はterminalであり同じsession/resultを照会できても再発行せず、未commitを確証できても同じJTIを再試行しない。statusを証明できない、照会不能、または結果が破損している場合はavailability lossを受容してそのactivationを安全側にburnし、新たに正規承認されたJTIを要求する。いずれの経路でも2つ目のemergency sessionまたはoperationを発行しない。
- activation時は強制`MAINTENANCE`、通常session全失効、外部通知、理由入力、全操作監査を行う。1操作として選べるのはhard-stop、maintenance維持、事前列挙されたleaf service credentialのrevoke、redact済み診断、通常のidentity recovery requestの起案のいずれか1つだけとする。Core/Fugu DB障害でもexternal controllerのhard-stopを妨げない。leaf credentialのrotationはbreak-glass内で完了せず、通常R2のstep-up経路へ引き渡す。
- identity recovery request起案の副作用はcase/request metadata、理由・連絡先、timestamp、audit/outbox、external notificationだけに限定する。binding、role、credential、lock、approval、trust rootを変更せず、approval/execution authorityを発行しない。break-glass突入時の全通常session失効はこの制限とは別に必ず実行する。
- `ACTIVE`、mint、entitlement発行、escrow解放、audit purge/保持短縮、policy/limit弱体化、DB直接write、root/controller/audit keyのrevoke・disable・rotation、identity trust root/recovery bindingの実変更、controller epoch再確立、external audit checkpoint trust変更、restore/salvageを明示的に禁止する。break-glassはR3/R4の起案・承認・実行gateを代替せず、identity recovery requestを自動承認または実変更へ昇格させない。使用後はbreak-glass credentialと影響を受けたleaf credentialのrotation、事後reviewを必須とする。通常R2/R3/R4認証経路が復旧してrotationとreviewを完了するまで`MAINTENANCE`を維持し、`ACTIVE` gateを拒否する。

#### DB repair、restore、audit
- ledger、posting、balance、entitlement、operationに対する通常運用の直接`UPDATE`/`DELETE`、SQLite CLI/live DB viewerからのwrite、DB file replacementを禁止する。修正はCoreのtyped adjustment/compensation/entitlement repair/quarantine resolutionだけを使い、committed postingは更新・削除せず反対postingで訂正する。forensic調査は停止後に作成したhash付きcopyをread-onlyで用いる。
- local auditは業務transactionと同時に記録するappend-only logとし、monotonic sequenceとprevious hashを持つ。ledgerは金融正本、auditは誰が、なぜ、どの認証・承認で操作したかの証拠であり、第二の残高正本にしない。actor、caller、request、approval、result、before/after hash、credential key ID、epoch、deployment、transaction/posting/entitlement参照を記録し、secret値や不要な会話本文を入れない。成功だけでなくauth failure、拒否、replay、self-approval、TTL切れ、hash mismatch、stale epoch、機密read/export、audit閲覧、retention/purge requestも監査する。
- transactional outboxはCore/DB operatorとは別credentialのexternal append-only sinkへ配送する。checkpoint trust setは復元可能なFugu state外のimmutable/versioned deployment/controller trust stateへpinし、sink identity、signer key IDとpublic-key hash、許可algorithm、audience、chain/genesis/previous anchor、単調sequence、`control_epoch` high-watermark、issue time/freshness/lease、revocation、quorum/bootstrap policyを含める。unset、stale、revoked、chain欠落、signature/audience/algorithm不一致、sequence/epoch rollbackを拒否する。新trust setは新keyだけでself-bootstrapできず、旧trust setで既に認可されたsigner lifecycle rotationはR3、root/trust anchor・sink・quorum・algorithm・verification policyの変更はR4とする。
- restoreはD-010/D-015/D-016/D-017のverified cold backup epoch、manifest/hash/schema、world/playerdata、Fugu DB、全plugin DB、全JARを一式で使い、DB/JAR/audit単体restoreを禁止する。復元後は旧chainを黙って継続せず、最後に外部受理済みcheckpoint、旧audit sequence/hash、backup epoch、新`control_epoch`を参照する`recovery-chain`先頭entryから新しい監査chainを開始する。外部checkpoint/control high-watermarkを証明できなければ`ACTIVE`へ進めない。
- external sinkだけが停止しlocal audit/outboxが健全かつ容量内でchain一致している間、versioned有限grace中に許可するnormal API state changeは、version付き`sink_outage_grace_allowlist`へoperation ID単位で列挙したR0と安全側R1だけとする。leaf revokeは明示列挙済みでlocal audit/outboxが健全・容量内の場合だけ許可し、曖昧な`support`、通常gameplay一括、wildcardを許可根拠にしない。R2以上、`ACTIVE`、restoreは拒否する。grace終了後はnormal APIのstate changeとleaf revokeも拒否し、external controllerのout-of-band hard-stop、maintenance transition、maintenance保持だけを許可する。
- local audit書込失敗、outbox full/容量不明、chain mismatchでは全normal API state changeを拒否し、Fugu DBの成否に依存しないexternal controller hard-stopを起動する。grace/allowlist/outbox/checkpoint lease値はversioned configとして`ACTIVE` preflightで検証し、未設定・不適合ならgraceを開始しない。
- orderingはDB sequence、transaction ID、`control_epoch`を正とし、wall clockだけへ依存しない。accepted wall-clock high-watermarkと同一boot monotonic elapsed timeを使い、rollback/過大forward jump/restart/clock source不明ではapproval依存操作を拒否してpending approval/time-lockを安全側へ失効する。

#### Privacy feature enable gate
- versioned privacy policyはfeature/data classごとに、data class、subject/target、purpose、precision、収集・処理条件、read/export scope、destination、TTL、削除伝播、redaction、audit scopeを必須fieldとして持つ。少なくともDiscord raw message、summary、attachment、search index、catch-up buffer、response cache、audit metadata、backup copy、非公開座標、詳細errorを別classとして定義し、classや必須fieldが未設定・不適合・未知versionなら、そのfeatureへの収集・処理・read・exportをdata投入前に無効化する。
- Discord retention/TTLが未設定ならraw/buffer/search/summary/cache/attachment処理とcatch-upを開始せず、暗黙の既定保持へfallbackしない。非公開座標は`hidden`を既定とし、policy不明時は共有・閲覧・exportしない。詳細errorは既定deny/redactとし、policy不明時はraw detailを通知/cacheへ投入せず、許可済み一般化errorだけを表示する。
- policy欠落を本人dataの消去拒否理由にしない。featureの通常enable gateとは別に、versioned target typeと具体的subject/targetを要求するtyped erasureを常時safe-side経路として残し、原本・派生summary・attachment copy・search/buffer/cache・restore後再生成物への削除/失効伝播をaudit/outboxと同じD-017 transactionで記録する。必要最小限の非内容tombstone metadataだけを法令・重複処理防止・restore時再適用のため保持し、削除済み本文やsecretをtombstoneへ残さない。通常のsubject erasureと、append-only監査証拠のpurge/保持短縮を別operation/scopeにし、後者はR4のままとする。backup/auditの即時物理消去可否とrestore時再適用は各class policyへ明示し、未定なら新規収集は停止してもtyped erasure request自体は受理する。

#### Secret、session、identity lifecycle
- serviceごとに別credential、audience、minimal scope、短TTL、rotation/revocationを持たせる。OS key storeまたはACL付きsecret fileを優先し、command line、plugin config、Git、chat、log/stack trace、AI prompt、client pack、平文backupへsecretを入れない。backup secretは暗号化し、復号keyを別保管する。manifest/auditにはsecret ID/key IDだけを記録する。
- sessionは短TTLとし、privilege昇格時に新しい`session_generation`で再発行する。role change、identity merge/rebind/recovery、break-glass使用後は関連sessionを全失効する。特権requestのreplay防止は曖昧なmemory cacheではなくdurable replay journalを必須とし、CoreはD-017所有のFugu DB、external controllerはcontroller専用durable storeへ保存する。一意keyはprincipal、humanの場合の`person_id`、`session_generation`、audience、nonce、request hash、`control_epoch`を含める。retentionは最大request/session/approval lifetimeにclock skew/recovery marginを加えた期間以上とし、具体値未設定は特権requestを拒否する。
- replay journalが利用不能・破損・state不明なら特権requestをfail-closedで拒否する。restartを跨いで永続性を保証できないcomponentは関連session/credentialを失効し、再認証と新generationを要求する。restoreでは復元されたjournal/sessionを再利用せず、外部high-watermark後の新generationから開始する。
- IdP停止時にMinecraft OP、console、RCONへfallbackしない。versioned operation IDで明示許可されたread-only R0または制約済みbreak-glassだけへ縮退し、曖昧な`support`分類を許可根拠にしない。

#### Normative state namespace
wire/DB/audit/APIへportable stateを保存・交換するときは`namespace`、`enum_version`、大文字ASCIIの`value`を必須とする。次表のvalue集合はv1でexhaustiveであり、owner/writer以外はproposalまたはread-onlyとする。未知namespace/value/version、wrong namespaceの同名token、case mismatch、case coercion、裸の`Pending`はdeserialize/admission時にfail-closedで拒否し、推測・default・別enumへのfallbackをしない。値追加・削除・意味変更はenum versionとplatform release trainを更新する。

| namespace / enum version | sole authoritative owner/writer | exhaustive value set | allowed transitions | terminal values |
|---|---|---|---|---|
| `operation_status` / v1 | `FuguCore.jar` Operation Coordinator | `REQUESTED`, `HELD`, `PENDING`, `COMMITTED`, `RELEASED`, `REJECTED`, `UNKNOWN`, `QUARANTINED` | create→`REQUESTED`; `REQUESTED`→`HELD`/`PENDING`/`COMMITTED`/`REJECTED`/`UNKNOWN`/`QUARANTINED`; `HELD`→`PENDING`/`COMMITTED`/`RELEASED`/`UNKNOWN`/`QUARANTINED`; `PENDING`→`HELD`/`COMMITTED`/`RELEASED`/`REJECTED`/`UNKNOWN`/`QUARANTINED`; `UNKNOWN`→`COMMITTED`/`RELEASED`/`REJECTED`/`QUARANTINED`は監査付きreconciliationのみ; `QUARANTINED`→`COMMITTED`/`RELEASED`/`REJECTED`はtyped repair/reconciliationのみ。列挙外遷移なし | `COMMITTED`, `RELEASED`, `REJECTED`。`UNKNOWN`, `QUARANTINED`は通常自動処理上terminalで、監査付き経路だけが解除可能 |
| `entitlement_status` / v1 | `FuguCore.jar` Entitlement/Delivery Core | `AVAILABLE`, `FULFILLED`, `CANCELLED`, `EXPIRED` | create→`AVAILABLE`; `AVAILABLE`→`FULFILLED`は対応claimが`CLAIMED`へ収束した同一transactionのみ; `AVAILABLE`→`CANCELLED`はtyped cancel/repairのみ（active claimがある場合は先にclaimを`UNKNOWN`/`QUARANTINED`へ隔離）; `AVAILABLE`→`EXPIRED`は`expires_at`到達後のみ。`FULFILLED`/`CANCELLED`/`EXPIRED`からの遷移なし。claim開始前のmailbox待機はclaim row不存在 + `AVAILABLE`で表す。同一entitlementのactive claimは最大1つ | `FULFILLED`, `CANCELLED`, `EXPIRED` |
| `claim_status` / v1 | `FuguCore.jar` Entitlement/Delivery Core | `CLAIMING`, `PENDING_RETRY`, `DELIVERED`, `CLAIMED`, `UNKNOWN`, `QUARANTINED` | `entitlement_status=AVAILABLE`からclaim開始→`CLAIMING`; `CLAIMING`→`PENDING_RETRY`/`DELIVERED`/`UNKNOWN`/`QUARANTINED`; `PENDING_RETRY`→`CLAIMING`/`UNKNOWN`/`QUARANTINED`; `DELIVERED`→`CLAIMED`/`UNKNOWN`/`QUARANTINED`; `UNKNOWN`→`DELIVERED`/`CLAIMED`/`QUARANTINED`は受取票を伴う監査付きreconciliationのみ; `QUARANTINED`→`DELIVERED`/`CLAIMED`はtyped repair/reconciliationのみ。列挙外遷移なし。durable operation `PENDING`とclaim `PENDING_RETRY`を混同しない。`CLAIMED`収束時に同一transactionで`entitlement_status=FULFILLED`へ遷移する | `CLAIMED`。`UNKNOWN`, `QUARANTINED`は通常自動claim上terminalで、監査付き経路だけが解除可能 |
| `control_transition_status` / v1 | external lifecycle controllerのcontroller durable store | `REQUESTED`, `FENCING`, `DRAINING`, `MAINTENANCE_READY`, `ACTIVE_READY`, `FAILED`, `STOPPED_UNVERIFIED` | create→`REQUESTED`; `REQUESTED`→`FENCING`/`FAILED`/`STOPPED_UNVERIFIED`; `FENCING`→`DRAINING`/`FAILED`/`STOPPED_UNVERIFIED`; `DRAINING`→`MAINTENANCE_READY`/`FAILED`/`STOPPED_UNVERIFIED`; maintenance attemptの`MAINTENANCE_READY`は同一recordで遷移しない。ACTIVEは別attemptをcreate→`REQUESTED`→`FENCING`→`ACTIVE_READY`/`FAILED`/`STOPPED_UNVERIFIED`とする。列挙外遷移なし | `MAINTENANCE_READY`, `ACTIVE_READY`, `FAILED`, `STOPPED_UNVERIFIED` |
| `controller_desired_state` / v1 | external lifecycle controllerのcontroller durable store | `MAINTENANCE`, `ACTIVE` | initial→`MAINTENANCE`; `MAINTENANCE`↔`ACTIVE`。`ACTIVE`要求だけではeffective stateにならない。列挙外遷移なし | なし |
| `core_local_state` / v1 | `FuguCore.jar` ControlPlane | `MAINTENANCE`, `ACTIVE` | initial→`MAINTENANCE`; `MAINTENANCE`→`ACTIVE`は全gate後のみ; `ACTIVE`→`MAINTENANCE`はfail-closedを含め常時可。列挙外遷移なし | なし |
| `effective_lifecycle_state` / v1 | writerなし。controller/Core契約、heartbeat/lease、health gateから`FuguCore.jar` AdmissionGateが導出 | `MAINTENANCE`, `ACTIVE` | 保存済みdesired/local valueから直接遷移させず、条件成立中だけ`ACTIVE`、それ以外は`MAINTENANCE`へ導出。列挙外valueなし | なし |
| `approval_status` / v1 | `FuguCore.jar` privileged approval service | `UNUSED`, `CONSUMED`, `EXPIRED`, `CANCELLED` | create→`UNUSED`; `UNUSED`→`CONSUMED`/`EXPIRED`/`CANCELLED`。他遷移なし | `CONSUMED`, `EXPIRED`, `CANCELLED` |
| `break_glass_activation_status` / v1 | external controller activation store | `UNUSED`, `CONSUMED`, `EXPIRED`, `CANCELLED` | create→`UNUSED`; `UNUSED`→`CONSUMED`/`EXPIRED`/`CANCELLED`。他遷移なし。COMMIT/status不明時はJTIを再利用せずactivationを運用上burnし、statusを推測して別valueを書かない。`CONSUMED`からsessionを再発行しない | `CONSUMED`, `EXPIRED`, `CANCELLED` |
| `worker_job_status` / v1 | `FuguCore.jar` durable worker-job coordinator | `QUEUED`, `LEASED`, `RUNNING`, `RESULT_PENDING_VALIDATION`, `SUCCEEDED`, `RETRY_WAIT`, `CANCEL_REQUESTED`, `CANCELLED`, `FAILED_TERMINAL`, `EXPIRED`, `QUARANTINED` | create→`QUEUED`; `QUEUED`→`LEASED`/`CANCEL_REQUESTED`/`EXPIRED`/`QUARANTINED`; `LEASED`→`RUNNING`/`RETRY_WAIT`/`CANCEL_REQUESTED`/`EXPIRED`/`QUARANTINED`; `RUNNING`→`RESULT_PENDING_VALIDATION`/`RETRY_WAIT`/`CANCEL_REQUESTED`/`FAILED_TERMINAL`/`EXPIRED`/`QUARANTINED`; `RESULT_PENDING_VALIDATION`→`SUCCEEDED`/`RETRY_WAIT`/`CANCEL_REQUESTED`/`FAILED_TERMINAL`/`EXPIRED`/`QUARANTINED`; `RETRY_WAIT`→`QUEUED`/`CANCEL_REQUESTED`/`EXPIRED`/`QUARANTINED`; `CANCEL_REQUESTED`→`CANCELLED`/`RESULT_PENDING_VALIDATION`/`FAILED_TERMINAL`/`EXPIRED`/`QUARANTINED`。列挙外遷移なし | `SUCCEEDED`, `CANCELLED`, `FAILED_TERMINAL`, `EXPIRED`, `QUARANTINED` |
| `casino_wager_status` / v1 | `FuguCore.jar` Casino Wager Coordinator | `QUOTED`, `STAKED`, `RESOLVED`, `PAID`, `REFUNDED`, `CANCELLED`, `EXPIRED`, `MANUAL_REVIEW` | create→`QUOTED`; `QUOTED`→`STAKED`/`CANCELLED`/`EXPIRED`/`MANUAL_REVIEW`; `STAKED`→`RESOLVED`/`REFUNDED`/`MANUAL_REVIEW`; `RESOLVED`→`PAID`/`REFUNDED`/`MANUAL_REVIEW`。`QUOTED`→`CANCELLED`はpersisted quote expiry前の明示取消、`QUOTED`→`EXPIRED`はexpiry到達後に限り、いずれも同じD-017 writer transaction内でwager/session idempotency key、Core operation journal、postingを照合してdurable stake不存在をauthoritatively確定し、未解決のCOMMIT unknownまたは`operation_status=UNKNOWN/QUARANTINED`がない場合だけ許可する。不明・矛盾時は`MANUAL_REVIEW`へ移す。`MANUAL_REVIEW`は通常automation上terminalで、typed reconciliationだけが次へ遷移できる: 同じno-stake proofを持つimmutable `reconciliation_operation_id`がある場合だけ、expiry前の明示取消は`CANCELLED`、expiry到達後は`EXPIRED`へ収束でき、単なるstake proof欠落・照会不能・COMMIT unknownをstake不存在と扱わない。`PAID`はdurable `stake_operation_id`、`result_evidence_id`、`result_evidence_hash`と`payout_operation_id`または対応payout postingを持つ`reconciliation_operation_id`の全proof、`REFUNDED`はdurable `stake_operation_id`と`refund_operation_id`または対応refund postingを持つ`reconciliation_operation_id`の全proofを必須とする。証拠がterminal条件を満たすまで`MANUAL_REVIEW`に留め、中間状態へ戻さない。列挙外遷移なし | `PAID`, `REFUNDED`, `CANCELLED`, `EXPIRED`。`MANUAL_REVIEW`は通常自動処理上terminal |

`control_transition_status`はcontrollerが遷移attempt/resultを所有し、`controller_desired_state`、Coreが所有する`core_local_state`、導出専用`effective_lifecycle_state`と別namespaceである。Coreは認証control APIを通じて遷移進捗を返してもcontroller storeへ直接writeせず、controllerもFugu DBへwriteしない。

`worker_job_status`はtransportに依存しない。lease失効またはretryable failureはCore coordinatorだけがbounded retry policyに従って`RETRY_WAIT`へ移し、新しいlease generationで`QUEUED`へ戻す。external workerはresult proposalだけを返し、statusを書けない。`SUCCEEDED`はCoreがresultのauthenticity、schema、policy、`deployment_id`、`control_epoch`、期限、上限を検証した後だけ許可し、validation前resultは`RESULT_PENDING_VALIDATION`に留める。変更はversion bumpとrelease trainを要し、v1のtransportをここでは固定しない。

`casino_wager_status` recordはquote identity/expiryに加え、stakeがdurably COMMITされた場合だけimmutable `stake_operation_id`、resolutionが確定した場合だけimmutable `result_evidence_id`と`result_evidence_hash`、payout/refund/reconciliationを実行した場合だけ`payout_operation_id`/`refund_operation_id`/`reconciliation_operation_id`を保持し、参照先operationのidempotency payload、対応payout/refund posting、status、`deployment_id`、`control_epoch`およびresult evidenceを照合できなければ状態を前進させない。quote段階から`MANUAL_REVIEW`へ入ったrecordはstatus選択だけで`PAID`/`REFUNDED`にできない。Core operation journal、wager/session idempotency key、全postingを照合してdurable stake不存在をauthoritatively確定し、同じno-stake proofを参照するimmutable `reconciliation_operation_id`がある場合だけ、persisted quote expiry前の明示取消は`CANCELLED`、expiry到達後は`EXPIRED`へ収束できる。stake proofの単なる欠落、照会不能、矛盾、COMMIT成否不明、または関連`operation_status=UNKNOWN/QUARANTINED`をno-stake proofとして扱わず`MANUAL_REVIEW`に留める。durable stakeがあるreview recordでも、`PAID`にはresult evidenceとpayout/reconciliation operation、`REFUNDED`にはrefund/reconciliation operationのproofを必須とし、証拠不足・矛盾・COMMIT成否不明は`MANUAL_REVIEW`に留め、中間状態へ戻して通常automationを再開しない。

#### Test/release gate
- C1: 承認gate対象の全human initiator/approverが外部registryの同じcurrent revision上のauthoritative durable `person_id`へ収束すること、binding一意性、person dedup、通常playerのうち特権requestを起案も承認もしない者へproofingを強制しないscopeを試験する。human initiatorまたはapproverのcorrelation/evidenceがmissing/stale/unavailable、proofing未完了、競合、split疑い、tombstonedなら起案・承認・実行を拒否することを確認する。古いFugu DB restoreが外部`identity_registry_revision`、person correlation、tombstoneを巻き戻せず、旧alias/principalから独立した起案者/approverや独立approver 2名を復活させないこと、merge/rebind/recovery後も削除・再登録を跨いで旧binding/person履歴を検索できること、identity-state mismatch、merge/rebind/recovery、削除・再登録が影響する全sessionと、そのpersonが起案者または承認者として関与する全`UNUSED` approvalを実行前に失効させること、起案者/承認者の別aliasがcurrent `person_id`へcollapseして独立性を満たさないことをnegative/recovery testする。
- C2: business mutation直前の同一D-017 writer transactionで、persisted requestの`approval_policy_id`、`approval_policy_version`、`required_approval_count`を含むcanonical execution snapshot/hashを再構築し、persisted request/全approvalへbyte-for-byte照合する。approval後のcapability/session revocation、approver merge/tombstone/conflict、`identity_registry_revision`変更、manifest/policy/`amount_contract_version`変更、`approval_policy_id`/`approval_policy_version`/`required_approval_count`の各単独・複合mismatch、`deployment_id`/`control_epoch`/lifecycle変更、bound-hash mismatch、target/amount/count limit変更、approval件数不足・同時consume、再利用、作成/実行rollback、COMMIT outcome不明を拒否・失効するnegative testを行う。承認後にpolicy ID/version/required-countのいずれかを変更したrecovery testでは、影響する全`approval_status=UNUSED` approvalが`CANCELLED`となり、旧requestが再解釈・upgradeされず、新規request作成と再承認なしに実行できないことを確認する。final current-state readとepoch fence後、consume/mutation前にrevalidationされ、全approval consume/execution snapshot/業務変更/audit/outboxがall-or-nothingであること、writer transaction中にidentity registry/IdP/controller/HTTPへのexternal callがないこと、同一request replayが既存結果だけを返して再consumeしないことを確認する。
- C3: wall-clock rollback/過大forward jump、process restart、boot ID変更、clock source不明、continuity証明不能でpending approval/time-lockが失効し、TTL/取消window/30分以上の最小待機が短縮・延長されないことを試験する。
- C4: controller activation storeへfault injectionし、COMMIT成功後response喪失、COMMIT未適用timeout、consumeとresponse間crash、同時retry、status query unavailable/corruptを試験する。JTI/status照会以外のblind retry、再activation、1操作超過、emergency session更新・再発行を拒否し、どのcaseでも2つ目のsession/operationが出ず、不明activationを安全に失えることを確認する。identity recovery起案が許可metadata/audit/outbox/通知以外を変更せず、Core DB障害中もcontroller hard-stopできることも維持する。
- C5: checkpoint trust unset/stale/revoked、signature/audience/algorithm/chain mismatch、sequence/epoch rollback、新keyだけのself-bootstrapを拒否する。旧trust承認済みR3 rotationとR4 trust変更を分離し、restore後のrecovery-chain参照を試験する。
- C6: grace中は`sink_outage_grace_allowlist`の列挙R0/R1だけ、leaf revokeはlocal audit/outbox健全・容量内だけ成功すること、grace後はnormal API state changeを全拒否してcontroller hard-stop/maintenanceだけ残ることを試験する。
- C7: durable replay journalのkey衝突・replay、store unavailable/corrupt/unknown、restart非永続componentのsession invalidation、新generation、restore後の旧journal/session拒否を試験する。
- C8: Discord raw/summary/attachment/search/buffer/cache/audit/backup、private coordinate、detailed errorのpolicy欠落/不適合が収集・処理・read/export前にfeatureを無効化し、Discord retention未設定でbuffer/catch-up停止、座標hidden、詳細error denied/redactedとなることを試験する。一方、typed target-specific erasureはpolicy欠落時もaudit/outbox付きで利用可能であり、audit purge/保持短縮へ化けないことを試験する。
- C9: 全portable stateのexact `namespace` + `enum_version` + `value` serialize/deserialize golden vector、owner-only write、全許可/禁止transition、terminal不変性、同名tokenのwrong namespace、未知namespace/value/version、case mismatch/coercion、裸の`Pending`を試験する。Bridge/external workerによるCore-owned status write、validation前worker resultの`SUCCEEDED`化を拒否し、Rewardsのentitlement/claim ID + `claim_status` mappingとCasinoの`casino_wager_status` mappingがoperation/claim enumへ混入しないことを試験する。Casinoでは`CANCELLED`/`EXPIRED`を含むv1 exhaustive set、`QUOTED`→`REFUNDED`禁止、quote-stage `MANUAL_REVIEW`からstake proofなしの`PAID`/`REFUNDED`禁止、stake/result/payout/refund/reconciliation operation evidenceの欠落・mismatch・COMMIT unknown時の遷移拒否、typed reconciliationによる証拠整合した収束、`PAID`/`REFUNDED`/`CANCELLED`/`EXPIRED`後の全遷移拒否をnegative/recovery testする。さらに、quote expiry前の明示取消だけが`CANCELLED`、expiry到達後だけが`EXPIRED`となること、`QUOTED`からの直接遷移はauthoritative no-stake proofを必須とするが`reconciliation_operation_id`を要求せず、`MANUAL_REVIEW`からの収束では同じno-stake proofを参照するimmutable `reconciliation_operation_id`が必須であること、stake proof欠落・照会不能・COMMIT unknown・`operation_status=UNKNOWN/QUARANTINED`をno-stakeと誤認してterminal化せず、欠落・mismatch・unknown時は`MANUAL_REVIEW`に留まることを試験する。
- principal × scope × channel × lifecycle permission matrixを作り、OP/wildcard/raw console/plugin console dispatch/command block/RCON、Bridge/worker/CI/botのcross-scope、Core admin API、Fugu DBアクセスを拒否する。session fixation、同じidempotency keyの異payload、service principalをapproverとする要求も試験する。
- IdP outage/lockout、DB tamper、config/log/chat/AI payload/backupのsecret leakを試験する。D-017のCOMMIT前成功禁止、D-018 exact amount、D-016 fencing、machine/human両gateをfault injectionする。通常認証復旧後のrotation/review完了までmaintenanceを解除できないこともrelease gateとする。
- 未決: dual approval TTLの具体値、R2/R3の金額・件数threshold、time-lock eligible operationと上限、external audit sink grace/outbox/checkpoint lease、clock skew/過大forward jump上限、replay journal recovery margin、audit/privacy retention/redactionの具体値。いずれもversioned policy/configへ設定して`ACTIVE`前に検証し、未設定時は該当feature/privileged operationを許可しない。30分以上のtime-lock、別person 2名、break-glass 1 activation=1 operation、代替不可operationは未決へ戻さない。
- 理由: OP、console、Discord role、共有credential、直接DB編集等の暗黙trustを排し、D-016〜D-018の機械的不変条件に人間identity、risk別認可、承認、外部監査を結合して、侵害・誤操作・復旧時にも説明可能かつfail-closedにするため。
- 影響: `00-ARCHITECTURE.md`、`INDEX.md`、`01-DISCORD-HUB.md`〜`09-CANDIDATE-MATRIX.md`、外部controller、`FuguCore.jar`、全Bridge/worker、CI/CD、backup/recovery/監査運用。

### D-020 職業plugin（Jobs Reborn）
- 決定日: 2026-08-01
- 内容: 職業製品は[Jobs Reborn](https://www.spigotmc.org/resources/jobs-reborn.4216/)（Spigot resource `4216`、調査artifact `5.2.6.6`、GPL-3.0）を採用する。必須依存はCMILib。職業定義・action検出・Jobs XP・Jobs points・GUI/quest/limitはJobsが所有する。基軸通貨の発行だけを`FuguJobsBridge.jar`がInterceptし、`FuguCore.jar`の`SOURCE` posting（`reason_code: jobs_pay`）へ渡す。CoreはJobs classをcompile/runtime dependencyにしない。
- JAR調査で確認した接続面:
  - 推奨: `JobsPaymentEvent.set(CurrencyType.MONEY, 0D)`でVault depositを止め、同額をFuguへ投稿。eventはasyncのためBridgeはthread-safeにCoreへ渡す。
  - 代替: `JobsPrePaymentEvent.setAmount(0D)`（sync）。boost/limit前の値になる点に注意。
  - 禁止: 両eventの`setCancelled(true)`（moneyだけでなくexp/pointsも消える）。
  - `Economy.PaymentMethods.Money: false`単独はevent金額が0になりBridgeが原生値を失うため、Fugu正本化には使わない。
  - VaultはJobsが必要とするが、money payoutはBridgeが0にして実質通さない。XP/pointsはJobs側に残す。
- 両立しないもの: 第二の職業製品、Jobs native Vault moneyとFugu `jobs_pay`の二重SOURCE、ミニオン作業への既定Jobs報酬（`08-MINIONS-BAGS.md`既定無効のまま）。
- 残る確認: Q-057の実機検証。Q-072（生涯XPにJobs XPを含めるか）は別途。Q-055/Q-056/Q-082はD-022で決定済み。
- 理由: 既存運用経験があり、公開API/eventで「Jobs=職業進行、Fugu=台帳」の責務分離が成立するため。現行アーキテクチャ（製品別Bridge → Core）と衝突しない。
- 影響: `00-ARCHITECTURE.md`、`05-ECONOMY-GOVERNOR.md`、`09-CANDIDATE-MATRIX.md`、`08-MINIONS-BAGS.md`、`04-REWARDS-QUESTS.md`、`INDEX.md`、本ファイルのQ-002。

### D-021 ミニオンplugin（AxMinions）
- 決定日: 2026-08-01
- 内容: ミニオン製品は[AxMinions](https://hangar.papermc.io/Artillex-Studios/AxMinions/versions/1.0.20) `1.0.20`（MIT、Hangar/ModrinthでPaper 26.2明記）を採用する。CoreはAxMinions classを依存しない。将来の薄い`FuguMinionsBridge`はstats/将来`MINION_SELL`用に分離可能とする。
- MVP範囲: 配置・作業・linked chest・基本upgrade。**seller/自動売却・Price Oracle・Governor batchは後phase**（ユーザー方針）。
- 実装調査上の適合点:
  - chunk load/unloadでtick制御。offline catch-upなし → `08-MINIONS-BAGS`のchunk loaded baselineと一致。
  - Jobs Rebornへのsoft/hard dependなし。farmer/miner/slayer/fisherは標準player Break/Kill/Fish eventを発火しにくい実装 → 既定のJobs非二重化と整合しやすい（実機smokeは残件）。
  - seller無効ならtick中のVault money writeなし。upgradeの`requirements.money`はMVPで0または後でBridge化。
  - 自前H2（`plugins/AxMinions/data`）はstateful。D-010 backupへ含める。
- 禁止/回避: MVPでseller配布を出さない。Jobs報酬をミニオン作業へ付けない既定は維持。
- 残件: Paper 26.2+Java 25+Jobs同時smoke（D-022/Q-057）、artifact SHA-256、upgrade Vault経路のD-017扱い。Q-082はD-022で決定済み。
- 理由: 26.2対応・MIT・MinionType APIがあり、自動売却を後回しにすればFugu台帳・Jobs採用方針と衝突するhard blockerがないため。
- 影響: `08-MINIONS-BAGS.md`、`09-CANDIDATE-MATRIX.md`、`INDEX.md`、本ファイルのQ-003/Q-082。

### D-022 実装前ゲート（slice・backup・画像語義・Jobs/Minion残件）
- 決定日: 2026-08-01
- 内容:
  1. **Vertical slice（A-24）**: 体験マイルストーンをS0〜S5で固定する。S0=Paper/Java/Fabric+release骨格、S1=controller+`FuguCore`、S2=Companion handshake+座標/read-only HUD、S3=VaultBridge+通貨reward+mailbox、S4=Discord必須リンク+双方向chat（画像は後）、S5=JobsBridge+AxMinions（sellerなし）。AI・動的価格・実画像uploadはS4より後。詳細工程は`INDEX.md`推奨実装順1〜16に対応する。
  2. **Backup epoch参加store（A-05）**: 正式cold backupにFugu DB（+必要WAL）、world/playerdata、platform manifest、controller durable store、`plugins/Jobs/`、`plugins/AxMinions/data/`、および採用確定した他stateful plugin dataを必須含める。Jobs/AxMinions H2は当面`irreversible`。artifact SHA-256は入手時にBOM固定。
  3. **画像MVP語義（A-25）**: I-005完了はMinecraft→Discordの実画像添付成功時のみ（clipboardまたはfile picker）。Discord P1の地図preview/URLはI-005未完了。「MVP」語を避け、全体はS0〜、DiscordはP1〜P4と呼ぶ。
  4. **Q-055**: Jobs money interceptは`JobsPaymentEvent`でMONEY=0（案B）。
  5. **Q-056**: pointsはJobs内完結。shop Vaultは当面`FuguVaultBridge`。
  6. **Q-057**: CMILib+Jobsの26.2 smokeを必須gate。SHAは入手時固定。
  7. **Q-082**: MVPはchunk loadedのみ／catch-upなし。Fugu offline simulationは後phase。
- 理由: アーキレビュー再照合の「いまやった方がいい」枠を、実装着手前に閉じるため。
- 影響: `INDEX.md`、`00-ARCHITECTURE.md`、`01-DISCORD-HUB.md`、`05-ECONOMY-GOVERNOR.md`、`08-MINIONS-BAGS.md`、`09-CANDIDATE-MATRIX.md`、architecture-review Canvas、本ファイル。

### D-023 entitlement pre-claim・controller backup・feature policy gate
- 決定日: 2026-08-01
- 内容:
  1. **`entitlement_status` v1**: claim開始前の受取権正本を`AVAILABLE`/`FULFILLED`/`CANCELLED`/`EXPIRED`とする。claim attempt未開始のmailbox待機はclaim row不存在 + `AVAILABLE`で表す。同一entitlementのactive claimは最大1つ。`CLAIMED`収束と同一transactionでのみ`FULFILLED`へ遷移する。
  2. **controller backup semantics**: cold backup内のcontroller store copyは監査・recovery evidenceであり、game restoreからlive high-watermarkへ自動適用しない。live epochの正本はcontroller独立storeと独立backup/recovery。game restore toolはlive controller store上書きを拒否する。
  3. **feature policy gate**: 通貨名・symbol・上限、approval TTL、audit grace、privacy retention等はversioned policyへ置き、未設定時は推測defaultせず該当featureをfail-closed。test fixture policyとproduction policyを分離し、production必須field欠落では`ACTIVE`を拒否または該当featureだけを停止する。
- 理由: H-03/H-05相当の曖昧さと、未決運用値の暗黙defaultによる本番開放を実装着手前に閉じるため。
- 影響: `00-ARCHITECTURE.md`、`INDEX.md`、Core DDL/state enum、mailbox/claim実装、backup/restore tooling、policy schema。

### D-024 基軸通貨の表示と初期残高
- 決定日: 2026-08-03
- 内容:
  - MVPは基軸通貨1つのみ。追加通貨は作らない。
  - canonical `currency_id`: `fugu_coin`（不変）。`scale=2`はD-018のまま。
  - 表示名: `ふぐコイン`。専用symbolは使わず、表示は`{amount} ふぐコイン`（例: `1,000 ふぐコイン`）。
  - 新規playerの初期残高: `1000` major = `100000` minor。account作成時に明示SOURCE posting（`reason_code: initial_balance`）で付与し、silent balance setをしない。
  - Vault互換名は`fugu_coin`へ明示mapする。未知名を基軸へfallbackしない。
- 残件: なし（安全上限はD-048）。
- 理由: 少人数身内サーバー向けに単一通貨でHUD/台帳/報酬を単純化し、Fuguブランドと一致する表示にするため。
- 影響: `05-ECONOMY-GOVERNOR.md`、`03-PLAYER-UX.md`、`INDEX.md`、Q-001/Q-050、全通貨表示。

### D-025 連続接続ボーナスの基本ルール
- 決定日: 2026-08-03（閾値: 2026-08-06、数値確定・cap upgrade方針: 2026-08-06）
- 内容:
  - I-032はI-030ログイン報酬とは別システムとする。
  - 計測は連続オンライン時間。切断した時点で連続時間を即リセットし、再接続猶予は設けない。
  - 報酬受け取りはGUI claim（自動付与しない）。
  - 日次上限やperiod表示のcalendar timezoneは`Asia/Tokyo`。
  - 企画意図に、接続維持を促してオンライン人数を厚く見せる用途を含む。MVPのAFK判定はゆるめ。
  - マイルストーンと初期報酬:
    - **15分ごと**: `10` ふぐコイン → **D-056で `150` に更新**。
    - **60分ごと**: ガチャticket `1`枚（Common）。60分到達時は当該15分枠分も両方付与する。
  - **日次cap（初期base）**: 15分枠 `8`回 / 60分枠 `4`回。upgrade方針は **D-056**。
  - 報酬型は共通Reward Adapter。ガチャticket供給はD-026と連携する。
- 残件: upgrade詳細は **D-056**。
- 理由: ユーザーが仮案を承認し、1日上限は将来アップグレード可能にするとしたため。
- 影響: `04-REWARDS-QUESTS.md`、`INDEX.md`、Q-042、I-032。

### D-026 ガチャ代償は通貨+5レアticket（Common店・上位はP2P/コンテンツ）
- 決定日: 2026-08-03（枚数/5レア/右クリック/流通: 2026-08-06、価格: 2026-08-06）
- 内容:
  - 支払いは基軸通貨`ふぐコイン`とガチャticket。
  - **ticket 1枚 = 1回**。レア度: `Common` / `Uncommon` / `Rare` / `Epic` / `Legendary`。
  - 消費レア度がenchant levelリールへ影響。ランダム性は残し、高レアほど良い帯のweightが上がる。
  - **使用は手持ち右クリック**。inventory自動消費なし。
  - **流通**: `Common`のみ店売り可。`Uncommon`以上は報酬・宝箱・協力コンテンツ・P2P。無制限の全レア店売りはしない。
  - **価格**:
    - 通貨直回し（Common相当）: `100` ふぐコイン / 回（`amount_minor=10000`）。
    - Common ticket店: `100` ふぐコイン / 枚、日次購入上限 `5` 枚（`Asia/Tokyo`暦日）。
  - XPやdaily token単独支払いは採用しない。
  - 支払い・結果・entitlementは既存のreserve/capture/DeliveryService契約に従う。
- 残件: なし（level帯・天井・供給役割はD-028/D-029）。具体％表と帯内weightは実装詳細。
- 理由: 初期残高1000でも数回試せ、Commonは店で補えるが買い占めにくく、高レアはP2P/コンテンツに残すため。
- 影響: `02-ENCHANT-GACHA.md`、`04-REWARDS-QUESTS.md`、`06-MARKET-CASINO.md`、Q-030、I-011、I-032、I-065。

### D-027 ガチャ結果決定と3列ルール
- 決定日: 2026-08-06
- 内容:
  - 支払いhold後、commit前にserver CSPRNGでitem/enchant/levelを全確定・永続化する。
  - 停止clickは演出のみ。技量・ping・FPS・macro・skipで結果を変えない。skill modeは不採用。
  - UIは3列表示、抽選は条件付き（item→許可enchant→許可level）。統計的完全独立は採らない。
  - animation skipとreduce motionを許可する。
- 理由: 公平性、監査、切断再開、不正耐性を優先し、操作感は演出で残すため。
- 影響: `02-ENCHANT-GACHA.md`、Q-031。

### D-028 ガチャlevel帯・公開・天井
- 決定日: 2026-08-06
- 内容:
  - ticketレア別level帯:
    - Common: 主帯1-3 / 上振れ4-5
    - Uncommon: 主帯2-4 / 上振れ5-6
    - Rare: 主帯3-5 / 上振れ6-8
    - Epic: 主帯4-7 / 上振れ8-10
    - Legendary: 主帯6-10 / 上振れ11以上（enchant上限内、不足時は上限clamp）
  - 公開概算weight: 主帯90 / 上振れ10。帯内levelの整数weightはconfigで後詰め可。
  - ticketレアはlevelリールのみ変更。item/enchantリールへのレア補正はMVPなし。
  - `/gacha odds`で帯と概算weight、条件付き抽選、天井を公開する。
  - 天井: 同一ticketレア（通貨直回し=Common）で上振れ以外が連続90回の次の1回を上振れ保証。カウンターは上振れでリセット。レア非共有。
  - ガチャ本体に個人catch-up補正を入れない（Q-074へ分離）。duplicate救済はMVPなし。
- 理由: レア差をlevel期待値で表現しつつ、透明な天井で極端な長ハズレを防ぐため。
- 影響: `02-ENCHANT-GACHA.md`、Q-032。

### D-029 ガチャpool・GUI・供給方針
- 決定日: 2026-08-06（item/enchant/curse範囲はD-031で更新）
- 内容:
  - 金床・ガチャ・管理付与は共通max policyを正本とする。
  - Paper sessionが正本。MVP UIはserver inventory GUI。Fabricは任意の見た目強化のみ。
  - 供給役割の骨格は維持。宝箱％・ログボticket数値はD-030。
  - 旧「実効果のみ」「curse初期OFF」はD-031で撤回。
- 影響: `02-ENCHANT-GACHA.md`、Q-034。

### D-030 ガチャ細部（帯内均等・宝箱％・ログボticket）
- 決定日: 2026-08-06
- 内容:
  1. 帯内levelは均等weight。
  2. ログイン報酬ticket: 必ずCommon 1 + 独立10% Uncommon追加。将来高レア枠可。
  3. 宝箱（独立・重複可）: 通常 Dirt15.0/ Poteto7.0/ Common3.0/ Uncommon1.2/ Rare0.30/ Epic0.09/ Ultimate0.03/ Legendary0.008/ God0.0025/ かんたもりもり0.0009%、エンド系 Dirt25.0/ Poteto10.0/ Common5.0/ Uncommon2.0/ Rare0.60/ Epic0.18/ Ultimate0.06/ Legendary0.01/ God0.0030/ かんたもりもり0.0010%。
- 影響: `02-ENCHANT-GACHA.md`、`04-REWARDS-QUESTS.md`、Q-040。

### D-031 ガチャpoolはカオス全開放
- 決定日: 2026-08-07
- 内容:
  - Item: サバイバル入手バニラを広く。ブロック・食料・素材含む。意味不明OK。
  - Enchant: バニラenchantを初めから全部。相性不問。curseも出す。
  - Bridge効果は後追い可。未実装でも付与・表示して当選。
  - Item/Enchantは均等weight。Phaseでpoolを絞らない。
- 理由: ユーザーがネタ・カオス方針を明示したため。
- 影響: `02-ENCHANT-GACHA.md`、I-010、I-011、Q-033。

### D-070 防護は flat 実数・イカれモブで脅威ギャップ埋め
- 決定日: 2026-08-11
- 内容:
  - Bridge 防護系（Protection / Fire / Blast / Projectile / Feather Falling）は **％ではなく flat HP 軽減**。level soft-cap + 合計 flat-cap。
  - オフハンドは防護・移動パッシブ置き場として採用。
  - 自然湧き敵の一部を **見た目識別できるイカれモブ**（Glow・名前・マゼンタ防具・高エンチャント武器）にする。装備ドロップ既定オフ。
  - 日数モブ強化（D-052）は床、イカれモブは尖り。ボス/Mythic は二重強化しない。
- 理由: 高Lv防護の％無敵化を避け、モブ脅威とのギャップを視覚付きカオス装備で埋めるため。
- 影響: `fugu-enchant-bridge`、`fugu-mob-bridge`、`docs/ops/ENCHANT-BRIDGE-SMOKE.md`、`docs/ops/MOB-BRIDGE-SMOKE.md`。

### D-032 ログイン報酬の日区切り・GUI・streak・マイルストーン
- 決定日: 2026-08-07（マイルストーン報酬: 2026-08-08）
- 内容:
  - 日区切り: `Asia/Tokyo` **02:00**。calendar period。
  - 受け取り: 自動付与しない。**お知らせ風の専用GUI**でclaim。
  - streak: **連続（1 period猶予）** と **累積（減らない）** の両方。
  - 未受け取りはバックログとして残す。保持上限は設定（初期は大きめ可）。
  - 毎日ticketはD-030。
  - **累積マイルストーン**: 7日 → Rare ticket 1、30日 → Epic ticket 1。通常日次枠と別。各閾値は1回限り。
- 理由: ユーザー指定の受け方に加え、7/30の報酬をRare/Epicへ引き上げたため。
- 影響: `04-REWARDS-QUESTS.md`、Q-040、I-030、I-011の上位ticket供給。

### D-033 デイリーチャレンジ
- 決定日: 2026-08-08（お題カテゴリ追記: 2026-08-08）
- 内容:
  - **共同枠1**（全員共通）+ **個人枠2**。rerollなし。日区切りはログボと同じ `Asia/Tokyo` 02:00。
  - 個人枠カテゴリ: **簡単 weight 25 / 変化球 weight 75**。
  - **ミニオン/自動化の進行は有効**。
  - 報酬: 共同クリアでふぐコイン50+Common ticket1、個人クリア各ふぐコイン30、3件全部で追加Uncommon ticket1。GUI claim。
  - お題例:
    - 簡単: 釣る、掘る、食べる、ダメ与える、歩く（＋置く/焼く/クラフト等）
    - 変化球: 特定エフェクト、ディメンション移動、土の材質変更（＋バイオーム/天候/金床等）
    - 共同: ボス撃破、プレイヤー取引、お金を稼ぐ、カジノ（＋AH/協力ハント等）
- 残件: 必要数N、共同ボス貢献条件、カテゴリ内正式poolの採用リスト確定。
- 理由: ユーザー提示の三分類と変化球75、および追加例の拡充。
- 影響: `04-REWARDS-QUESTS.md`、Q-041、I-031、I-070、ticket供給。

### D-034 協力ハント
- 決定日: 2026-08-08
- 内容:
  - **MMO型ボス**: 大型本体 + 子分召喚 + エリア攻撃。代表例ジャイアントゾンビ。枠は増やせる。
  - **職業ハントスキル**: Jobsに紐づくencounter専用スキル（例: きこり→前方木壁防御、冒険→望遠鏡で地点指定支援）。正式表は後詰。
  - **湧き**: 毎日 **22:00** 確定候補、活動鈍化、高レベル偏り、投票。いずれも **3人以上** 必須（2人以下は湧かない／召喚不可）。
  - **報酬**: レア寄り確率テーブル。**ふぐコインは必ず**（金額に上下）。金リンゴ・ネザライト系・上限突破エンチャント本・ticket等。ticketはUncommon〜Rare主・Epic以上薄い。
  - **公平**: AFKは報酬なし。ダメージMVP・支援MVPに通常より上位の追加アイテムを **各1つだけ**。
- 残件: 数値の多くは **D-052**。ボスは **D-058**。ツリーは **D-061**（円状二本。絶対％・respec残）。
- 理由: ユーザー提示のボス像・湧き・報酬・独占/放置/MVP方針を採用。
- 影響: `07-RPG-PROGRESSION.md`、`02-ENCHANT-GACHA.md`、Q-076、I-065、Jobs、ticket供給。

### D-035 死亡時の有料アイテム保持（選択式）
- 決定日: 2026-08-08（価値経路・料率追記: 2026-08-08）
- 内容:
  - 対象: **インベントリ・防具・オフハンド**。経験値は初期対象外。`keepInventory`世界では機能オフ。
  - flow: 死亡時escrow → リスポーン後GUIで **プレイヤーが残したいitemを選択** → 選択分のみふぐコイン支払い成功で返却。未選択は通常drop相当。
  - 料金: 選択分の価値は **Price OracleのDBカタログ**（通常の所持item評価と同じ）。**AIが経済状況に応じて価格改定を提案**し検証後反映（AIの直接DB書込は禁止）。keep料金＝Oracle合計の **80%**。**最低料金なし**。GUI〜決済はquote version固定。
  - 例外なし初期: PvP・自殺・void死も同一。Economy Governor経由。失敗時に複製・消失しない。
- 残件: 未選択放出とescrow期限。Oracle更新周期・自動適用幅はGovernor/I-041と共通。
- 理由: 選択式＋Oracle/AI価値。料率はユーザー指定の80%、最低料金なし。
- 影響: `03-PLAYER-UX.md`、`05-ECONOMY-GOVERNOR.md`、Q-024、I-023、I-041。

### D-036 rarity付きバッグ
- 決定日: 2026-08-08
- 内容:
  - 手持ち袋GUI。rarityはCommon〜Legendary。
  - **種類制限なし**。container入れ子のみ禁止。
  - 内部仮想stack: Common **512** / Uncommon **2,048** / Rare **8,192** / Epic **32,768** / Legendary **131,072**。
  - slot目安: 9 / 18 / 27 / 36 / 54。
  - 内容入りはAH・直接取引不可。死亡は袋ごと。中身はinstance DB正本。
  - **死亡keep（D-035）**: bagは原子単位。escrow中ロック。料金＝殻＋中身Oracle合計の80%。中身だけのkeep不可。二重instance禁止。
- 残件: 検証スモーク（製品は自作 FuguBags で確定）。
- 理由: ユーザーが種類制限不要・stack馬鹿上げを指定。死亡keep制御への懸念に原子単位＋ロックで回答。
- 影響: `08-MINIONS-BAGS.md`、`03-PLAYER-UX.md`、Q-080、Q-081、I-071、D-035。

### D-037 村人取引の仮想通貨化
- 決定日: 2026-08-08
- 内容:
  - **独自merchant風GUI**。エメラルド要求／付与は **ふぐコイン** に置換（Oracle換算）。
  - **バニラ割引を反映**: reputation、治癒割引、Hero of the Village等をserver料金へ適用（見た目だけ安くしない）。
  - **ぶつぶつ交換**: 渡す側・もらう側のOracle価値を比較し、差額を個数／コインで制御（手順の確定は **D-049**）。
  - 非エメラルド材料は残す。個数の確定はOracle＋決定論的clamp。AIは経済連動の提案のみ。
  - quote version固定。Governor / OperationCoordinator経由。
- 残件: 割引のバニラ完全一致度、stack上限時の表示（余剰返却なし・個数優先はD-049）。
- 理由: ユーザーがバニラ割引反映と、ぶつぶつ時のコイン／個数制御を要求したため。
- 影響: `05-ECONOMY-GOVERNOR.md`、Q-053、I-040、I-041、Price Oracle。

### D-038 税・格差と非課税範囲
- 決定日: 2026-08-08
- 内容:
  - 税の行き先: **split 約50% burn / 約50% treasury**。
  - 課税: Jobs軽い累進、AH・直接取引・市場の少額取引税。Governor累進がJobs最終ネットの主。soft capでゼロにしない。
  - **非課税**: **カジノ**、**リアルタイム株取引**、**FX**。ガチャ通貨課金は追加税なし。富裕税オフ。休眠税なし。
  - 公開指標: basket物価＋職業時給帯（プレイヤー）。詳細格差は運営向け。
  - 株・FXは企画として継続（方式はQ-063等）。税legは付けない。
- 残件: Jobs bracket／取引税／basket → **D-050で決定**。株・FX方針は **D-051**（実キーは導入時）。
- 理由: ユーザーが税案を承認し、カジノ・株・FXを非課税としたため。
- 影響: `05-ECONOMY-GOVERNOR.md`、`06-MARKET-CASINO.md`、Q-051、Q-052、Q-062、Q-063、I-042、I-051、I-052。

### D-039 株・FXは現実市場
- 決定日: 2026-08-08
- 内容:
  - リアルタイム株取引・FXの価格源は **現実市場**（架空銘柄市場は主経路にしない）。
  - 決済はゲーム内 **ふぐコイン** のみ。現実通貨の入出金・換金はしない。
  - 課税なしはD-038どおり。取得は利用規約に合うAPI／遅延付きフィードを前提。
- 残件: provider選定、遅延秒数、銘柄・通貨ペア一覧、手数料、取引時間外の扱い、障害時停止 → **D-051で方針決定**（実キーは導入時）。
- 理由: ユーザーが現実市場を指定したため。
- 影響: `06-MARKET-CASINO.md`、`05-ECONOMY-GOVERNOR.md`、Q-063、I-052。

### D-040 直接取引・オークションUX
- 決定日: 2026-08-08
- 内容:
  - **直接取引**: コマンドで相手player指定。**距離制限なし**。item／ふぐコイン／混在可。escrow＋二重confirm。内容入りbag不可。
  - **オークション**: 全体チャットで **2分後に開始**を告知し、**参加ボタン**で事前登録。開始後は登録者だけがチャットに **数値を打ち込んで入札**。BINはGUI併存可。
  - 取引税はD-038（％後詰め）。製品はAuctionHousePlugin第一試験、チャット入札はFugu要件として被せる／不足時自作。
- 残件: 製品採否、参加者が2分窓で切断した時、数値正規化、anti-spam、延長ルール。
- 理由: ユーザー指定の開始・入札UXを採用。
- 影響: `06-MARKET-CASINO.md`、Q-060、Q-061、I-050。

### D-041 カジノMVP種目とstake
- 決定日: 2026-08-08
- 内容:
  - MVP: **ブラックジャック**と **PvPコイントス**。
  - **プレイヤー向けstake上限（1回/時間/日）は設けない**。技術的overflow ceilingと残高不足チェックのみ。
  - 非課税はD-038どおり。house／任意手数料はtreasury寄せを初期推奨。
  - 結果はserver権威。`/casino odds`で公開。**self-exclusionは設けない**（D-049）。**コイントス手数料0%**（D-050）。
  - BJ詳細は **D-054**。
- 残件: なし（有理数表の実装値のみ）。
- 理由: ユーザーがBJ＋PvPコイントス、上限不要を指定。
- 影響: `06-MARKET-CASINO.md`、Q-062、I-051。

### D-042 Discord Hub方針（身内向け緩め）
- 決定日: 2026-08-08
- 内容:
  - link＋Discord membership必須。**特定role不要**。退出は即kickせず **次回join拒否**。API障害は約6h fail-soft、オンラインは追い出さない。
  - catch-up: **MCチャット必須**＋Discord **鯖情報**・**雑談**。VC付随テキストは読めるなら入れる（D-059）。保持7日、linked閲覧、joinは`/catchup`案内のみ。
  - TAB: linked MCのみ、opt-out可、VCは「VC中」のみ。Discord-only非表示。
  - 画像: clipboard MVP、click-to-load、animated既定ON。
  - Soundboard: GUI選択、自鯖allowlist、**cooldownなし**、**音量調節可**、距離 **32ブロック**（D-050）。
- 残件: 実channel ID紐づけ。要約AIは初期からKimi・別キー（D-051）。no-training確認。
- 理由: ユーザーが仮案を承認し、身内鯖なので厳しくしすぎないよう緩和。
- 影響: `01-DISCORD-HUB.md`、Q-010〜015、I-001〜006。

### D-043 RPG進行一式
- 決定日: 2026-08-08
- 内容:
  - **ポーション**: 候補を拡充（倍化・視覚・物理・サイズ・戦闘・ネタ等）。negativeも2倍対象。FOV opt-out/clamp必須。
  - **affix**: ツール＋防具、最低1、5レア。repair/金床/smithingは維持。reroll後段。
  - **作業台level**: 個人、craft回数、rarity weight改善のみ。
  - **生涯XP/ルーン**: vanilla獲得累積。ゆるい直線＋少しbranch。XP外進行なし。respec後段。
  - **日数難度**: **稼働日のみ**（停止中は進まない）。seasonなし。上限付き。partyはmax寄り。
  - **catch-up**: 明示XP/drop等。ガチャ隠れ補正なし（D-028）。
- 残件: 数値表の多くは **D-052**。巨大ツリーは **D-061**。ポーションrecipe・ボス製品は残。
- 理由: ユーザーが仮案を承認。ポーション増量と、日数は停止中ストップを指定。
- 影響: `07-RPG-PROGRESSION.md`、Q-070〜075、I-060〜064。

### D-044 HUD・ranking・座標（身内公開寄り）
- 決定日: 2026-08-08
- 内容:
  - **座標**: TAB常時表示の初期は **`public`**。`approximate`=100block。`hidden`等へ本人切替可。PvP強制なし（後付け可）。partyは製品後。
  - **TPS/MSPT**: **Minecraft OPのみ**。
  - **所持金HUD**: 満腹/XP付近、ふぐコイン、差分animation、`/hud`プリセット。
  - **ranking**: cash **top 10公開**＋自分順位、**opt-out可**。net worth後段。
- 残件: party接続、widgetの正確位置、管理者座標閲覧scopeの運用値。
- 理由: ユーザーがだいたい常時公開とOP限定TPSを指定。HUD/rankingは直前仮案を採用。
- 影響: `03-PLAYER-UX.md`、Q-020〜022、I-020〜022。

### D-045 株・FXの取扱いと遅延対策
- 決定日: 2026-08-08
- 内容:
  - 銘柄・FXペアは **config allowlist**。**後から追加・削除・休止可能**。
  - 遅延による速報チート対策: **低遅延フィードを優先**。やむを得ず遅延する場合、成行は表示値で確定せず **受付後の次の確定quoteでfill**（短いランダム待ちを足せる）。古い／死んだfeedでは取引停止。
  - 空売り初期なし。手数料はconfig。全員同一feed規則。
- 残件: provider選定、初期リスト、手数料％、ランダム待ちの幅 → **D-051**。
- 理由: ユーザーが遅延のずるを懸念し、取扱いを後からいじれるよう求めたため。
- 影響: `06-MARKET-CASINO.md`、Q-063、I-052。

### D-046 party後回し・error通知はOP受け
- 決定日: 2026-08-08
- 内容:
  - **party製品は一旦飛ばす**。座標`party` modeは未実装扱い。
  - game内 **error要約の受信者はMinecraft OP**（身内向けに簡易化）。redact・dedupe・secret非表示は維持。
  - 通貨・決済・特権操作の認可モデル（D-019）は変更しない。
- 残件: 将来partyを入れるときの製品選定。
- 理由: ユーザーがpartyスキップとOP丸投げ（通知）を指定。
- 影響: `03-PLAYER-UX.md`、Q-023、I-021。

### D-047 AI（Kimi）とguardrail内自動反映
- 決定日: 2026-08-08
- 内容:
  - 経済AI: **Kimi K2.7 Code**、匿名aggregateのみ、別processのproposal worker。
  - Price Oracle等: **guardrail内なら自動反映**（価格1日±3%等）。承認クリック不要。最低sample／稼働1週間は **D-049で撤廃**。
  - guardrail外・税率大幅・SOURCE/mintは自動反映しない。
  - Discord catch-up: **初期から要約AI**（D-051で上書き）。経済workerと分離・別キー。
  - worker障害時はAIだけ停止、ゲーム継続。
- 残件: 実キー・no-training確認（方針はD-051）。
- 理由: ユーザーが仮案承認＋自動反映希望。
- 影響: `05-ECONOMY-GOVERNOR.md`、`01-DISCORD-HUB.md`、Q-054、I-041、D-035 Oracle。

### D-048 ふぐコイン安全上限
- 決定日: 2026-08-08
- 内容（major）:
  - max balance **5000万**、1 leg/request **100万**、operation合計 **200万**、hold **100万**、tax/fee/payout **100万**、legs **32**、minor入力 **18桁**。
  - **日次SOURCE上限は設けない**（player／serverとも）。
  - 超過は切捨てず拒否。config変更可。
- 理由: 仮案を承認。一日あたり上限だけ不要との指定。
- 影響: `05-ECONOMY-GOVERNOR.md`、Q-001、Q-050、D-018 admission。

### D-049 ぶつぶつ個数優先・AIサンプル撤廃・Soundboard
- 決定日: 2026-08-08
- 内容:
  - **村人ぶつぶつ**: 安いitemで高いitemを取られないよう、**まず渡す個数を増やして価値を寄せ**、なお足りない分は **全部ふぐコイン**で埋める。半分こハイブリッドはしない。`V_give >= V_receive` 時は追加コインなし・余剰返却なし。
  - **AI**: 最低sample人数・稼働1週間ゲートを設けない。普通に分析・提案。根拠不足はschema／confidenceで弾く。
  - **Soundboard**: **cooldownなし**。**音量はプレイヤー調節可**。聞こえる距離は **D-050で32ブロック**。
  - **カジノ**: **self-exclusion（期間設定）は設けない**。
- 残件: 村人のstack上限表示。
- 理由: ユーザーが差額はコイン、個数で不公平取引を防ぎたい、人数サンプル不要、self-exclusion不要と指定。
- 影響: `05-ECONOMY-GOVERNOR.md`、`01-DISCORD-HUB.md`、`06-MARKET-CASINO.md`、Q-015、Q-053、Q-054、Q-062、D-037、D-041、D-042、D-047。

### D-050 残件数値バッチ（税・basket・UX）
- 決定日: 2026-08-08
- 内容:
  - **Jobs累進**: 日次 0–500 → 0%、500超–2000 → 5%、2000超 → 10%（超えた分だけ）。
  - **取引税**: AH／直接取引／市場 **2%**。
  - **basket**: パン、オーク原木、鉄インゴット、石炭、エンドパール。
  - **PvPコイントス手数料**: **0%**。
  - **死亡keep**: 未選択は死亡地点drop。escrow **48時間**。
  - **直接取引**: combat中可。最終確認 **3秒**。
  - **bag**: **soulboundなし**。
  - **Soundboard距離**: **32ブロック**。
  - **ログボ未受取**: 保持 **90日**。
- 残件: なし（契約・製品・表類は別DEF）。
- 理由: ユーザーが残件束を一括OK。
- 影響: `05`/`06`/`03`/`04`/`01`/`08`、Q-015/024/040/051/052/060/062/081、DEF多数。

### D-051 外部契約方針（Kimi・株フィード・Discord要約）
- 決定日: 2026-08-08
- 内容:
  - **Kimi経済**: `kimi-k2.7-code`標準。キーは **いつでも受領して接続可**。月ceiling目安 **$10〜20**。HighSpeed初期なし。
  - **Discord要約**: **初期から欲しい**。同じKimi候補・**別キー／別worker**。no-training必須、不可／未設定時は抽出縮退。
  - **株・FX**: **~$100級は不可 → 案A**。無料〜安め（Finnhub第一、Alpha Vantage等）。**初期から導入**。手数料 **0.5%**。ランダム待ち **0〜2秒**。初期allowlist（AAPL/MSFT/NVDA/TSLA/7203.T、USDJPY/EURUSD）。次quote fillはD-045どおり。
  - **2026-10-10 Jev に変更**: 経済 worker のモデルは `kimi-k2.7-code` ではなく TypeSafe System One `jev-1.13.0`。キーは `TYPESAFE_API_KEY` または `typesafe-api-key.txt`。入力 $0.042 / 100 万トークン、出力無料。Discord 要約の Kimi・別キー、および株・FX の文は変更しない。
- 残件: Discord 要約と株フィードの実APIキー、各利用規約の最終確認、catch-up channel名。
- 理由: ユーザーがキー随時・株はAで初期から・要約も初めから、と指定。
- 影響: `05-ECONOMY-GOVERNOR.md`、`06-MARKET-CASINO.md`、`01-DISCORD-HUB.md`、Q-054、Q-063、DEF-083/112/140。

### D-052 表バッチ（デイリー・ハント・RPG数値）
- 決定日: 2026-08-08
- 内容:
  - **デイリー**: お題pool全採用。簡単/変化球/共同のN表。共同ボス貢献は与ダメ≥1%または参加≥30秒。
  - **ハント**: ticket％（なし35/U35/R22/E7/L1）、コイン80〜150、鈍化40%/15分、高Lv1.3倍、投票過半数CD6h、AFK60秒、claim72h、支援MVPスコア定義。
  - **職スキル方針**: 既定12職に **軽いスキル1つ**、CD **120〜180s**。効果文言は対話で確定（仮案表を`07`に記載）。
  - **ポーションMVP**: 13種のduration/効果（2倍60s、FOV±45s、重力±60s、scale0.5/1.5・45s、ダメ±40%・30s、満腹×2/÷2・90s、うんこ2種）。
  - **affix初期6種**、grindstoneで消さない。
  - **ルーン閾値** 500〜100kの7段。難度当初 **+2%/日・上限+60%** → **D-071で +8%/日・上限撤廃**。catch-up **最大+25%**。
- 残件: ポーションrecipe、ツリー絶対％／respec／円GUI（形状はD-061）、Mythic実機調整。
- 理由: ユーザーが表束をほぼOK。職スキルは丁寧に詰める。ポーションMVPは詳細化して固定。
- 影響: `04-REWARDS-QUESTS.md`、`07-RPG-PROGRESSION.md`、Q-041、Q-070〜076、DEF-010〜012、040〜049、120〜123。

### D-071 日数モブ強化の％改定
- 決定日: 2026-08-13
- 内容:
  - I-063 稼働日強化は **+8%/稼働日**（旧案 +2% から引き上げ）。
  - **+60% 上限を撤廃**。
  - LevelledMobs + `%fugu_server_day%`。イカれ武器/防具エンチャも同率でスケール。
  - プレイヤー密集地へのイカれ集団召喚（既定: 2人以上・約10分CD・4〜7体）。
- 理由: ユーザー指示（A案採用時に上限撤廃・2%は弱い→8%・集団召喚・イカれ装備も強化）。
- 影響: `07-RPG-PROGRESSION.md`、Q-073、D-052、DEF-123、`FuguMobBridge`、`docs/ops/SERVER-DAY-SMOKE.md`。

### D-053 職スキル確定・巨大スキルツリーで強化
- 決定日: 2026-08-08
- 内容:
  - ハント職スキル12種はD-052仮案どおり **確定**（軽い効果・CD 120〜180s・encounterのみ）。
  - **めちゃくちゃ大きいスキルツリー**を採用。スキルの強化・派生はそこで行う（本体は弱いまま）。
  - 燃料は **生涯XP**。既存7閾値は入口マイルストーン。その先に巨大ノード網。
  - Jobs XPは初期ツリー燃料にしない。respec後段。
- 残件: 絶対％・respec・見た目は後詰め。形状は **D-061** で円状二本立てへ改定。
- 理由: ユーザーが職スキル案を承認し、強化は巨大ツリー側にしたいと指定。
- 影響: `07-RPG-PROGRESSION.md`、Q-072、Q-076、I-062、I-065、DEF-045、DEF-122。

### D-072 職スキル日常作業リチューン
- 決定日: 2026-08-18
- 内容:
  - anytime のまま。採取は **作業モード**（木こり一伐2分／鉱夫鉱脈2分／掘削地ならし1分／建築速築2分／探検洞窟見え2分）。CD は効果＋休み1分。
  - 一括破壊の追加ブロックは **本物の breakBlock**（Silk 宝箱チケット・Jobs・Fortune・耐久）。
  - 漁師は **投網**（1尾ごとに釣りチケット判定）。醸造は **調合の雨**（ランダムバフスプラッシュ）。農家は回復ゾーン＋作物1段階。職人応急は耐性のまま。
  - 狩人威嚇／武器鍛冶砥ぎ（次3打）／エンチャント魔力の膜は戦闘寄りのまま。
- 残件: 職ツリー表（旧・壁／柱／ぬかるみ前提）の引き直し。数値 cap の実機調整。
- 理由: ユーザーが日常で押したくなる職らしさを指定（一括破壊・2分・投網・洞窟見え・ポーションばらまき）。
- 影響: `07-RPG-PROGRESSION.md`、`docs/ops/JOB-SKILLS-SMOKE.md`、`fugu-rpg` jobskill、`FuguGacha.rollFishingCatchTickets`。

### D-073 ハント職スキル（レイドフォーム）
- 決定日: 2026-08-19
- 内容:
  - キー・bindは日常と同じ。`/hunt` 中だけ採取4職は **全く別技**（壁・柱・足場・ぬかるみ地形は不採用。めり込み・邪魔を避ける）。
  - 木こり **薙ぎ**（扇形ノック＋小ダメ）／鉱夫 **急所**（ボス発光＋被ダメ増）／掘削 **足元崩し**（遅延＋跳躍不可、ブロック非改変）／建築 **支え**（味方落下無効＋薄い吸収）。
  - 残り8職は日常と同じ技を **調整**：ハントCD 60秒、効果を少し厚く（投網の魚ドロップと農家の作物はハント中オフ）。
  - 日常CDとハントCDは独立。
- 残件: 検証スモーク。急所の被ダメ増％の実機調整。ハント技の予告対応は **D-074**。
- 理由: 日常リチューン後、採取技はボスで無用またはアリーナ破壊。壁系はクリップするので不採用。戦闘職は別技まで増やさない。
- 影響: `07-RPG-PROGRESSION.md`、`docs/ops/JOB-SKILLS-SMOKE.md`、`docs/ops/HUNT-SMOKE.md`、`fugu-rpg` jobskill / hunt。

### D-074 ハント職スキルを予告に合わせる
- 決定日: 2026-09-07
- 内容:
  - 12職すべてにハント正解を1文。日常（D-072）は不変。
  - 薙ぎ／投網 CD **25秒**。狩人ハント名 **囮**（ボス視線8秒）。醸造ハント名 **解毒**（雄叫びの鈍足・弱体）。職人応急は次の1発を実軽減。
  - 急所＝THRUSTキャンセル、足元崩し＝着地キャンセル、支え＝打ち上げ無効、種＝地点DR、膜＝味方吸収、砥ぎ＝隙の5打、見え＝潜伏。
- 残件: 検証スモーク。
- 理由: ボスが予告円＋眷属に固まった。D-073 は巨大ゾンビ想定で、狩人／鍛冶／醸造が空、眷属CDが合わない。
- 影響: `07-RPG-PROGRESSION.md`、`docs/ops/HUNT-SMOKE.md`、`docs/batches/HUNT-SKILL-REBUILD.md`、`fugu-rpg` HuntBossKit / JobSkillType。

### D-054 ブラックジャック規則
- 決定日: 2026-08-08
- 内容:
  - 6デッキ、切札約75%、**S17**（soft 17スタンド）、BJ **3:2**。
  - ダブルは最初2枚・合計制限なし。スプリットは同ランク1回・Aは1枚のみ。
  - サレンダーなし、保険あり（2:1）、サイドベットなし。
  - RTP目安 **99.0〜99.5%**。house profitはtreasury。server先行結果。
- 残件: 実装時の有理数golden vector。
- 理由: ユーザーが仮案を承認。
- 影響: `06-MARKET-CASINO.md`、Q-062、I-051、DEF-100。

### D-055 オークション製品・切断・延長
- 決定日: 2026-08-08
- 内容:
  - 製品第一試験: **AuctionHousePlugin**。チャット入札UXはFugu必須（不足時Lost-Auction比較／自作）。
  - 告知〜開始2分で切断しても **参加資格維持**。開始後切断も **bid hold維持**。
  - 延長: 終了10秒以内の有効入札で **+15秒**（連続可・上限なし）。
  - 数値: 正の整数ふぐコインのみ。同一player **0.5秒**以内再入札無視。
- 残件: 実機spikeでの製品適合判定。
- 理由: ユーザーが仮案を承認。
- 影響: `06-MARKET-CASINO.md`、Q-061、I-050、DEF-090〜092。

### D-056 連続接続ボーナス報酬・upgrade
- 決定日: 2026-08-08
- 内容:
  - 15分報酬を **`150` ふぐコイン**（`15000` minor）に改定（旧10は廃止）。
  - 60分はCommon ticket 1のまま。base cap 8/4。
  - upgrade: 累計接続 **20時間ごと**最大4段。段ごと 15分枠+2／60分枠+1。天井 **16/8**。課金・店売りなし。
  - ticket IDはガチャCommonと共通。AFK強化はMVPなし。`/onlinebonus`で表示。
- 残件: なし。
- 理由: ユーザーが10コインは少なすぎるとし150を指定。upgrade案は承認。
- 影響: `04-REWARDS-QUESTS.md`、Q-042、D-025、I-032、DEF-020〜024。

### D-057 バッグ製品方針
- 決定日: 2026-08-08（採否確定 2026-08-13）
- 内容:
  - 当初: ProbablyBackpacks第一試験。license確認必須。不可／不適合なら Minepacks＋Fugu adapter。
  - **2026-08-13**: PB 不採用（Hangar license Unspecified、仮想 stack 上限 1024 ≪ 131,072）。**自作 FuguBags** を正とする。
  - Fuguのrarity・仮想stack・死亡keep・取引制約が正本。空bagのみAH。slot目安は据え置き。
- 残件: 検証スモーク（`docs/ops/BAG-SMOKE.md`）。
- 理由: D-057 の「license不可／不適合なら Fugu」条項を適用。
- 影響: `08-MINIONS-BAGS.md`、Q-080、I-071、DEF-060〜062。

### D-058 協力ハントボスはMythic製品優先
- 決定日: 2026-08-08
- 内容:
  - **MythicMobs Freeを優先採用**。ボス定義をいじってこの鯖に馴染ませる。
  - Premium／ModelEngineは必須にしない（後段任意）。
  - Fuguは湧き・人数・報酬・MVP・職スキル・AFK・Deliveryを正本。LevelledMobs二重補正禁止。
  - 製品不足時だけFuguで補完／最終手段で自作。
  - MVP代表ボス: ジャイアントゾンビ系（大・adds・AoE）。
- 残件: 実機でのmob/skill調整。
- 理由: ユーザーが製品優先・鯖向け調整を指定。
- 影響: `07-RPG-PROGRESSION.md`、Q-076、I-065、DEF-046。

### D-059 catch-up対象channel
- 決定日: 2026-08-08
- 内容:
  - **Minecraft内グローバルチャット**を必ずcatch-up対象にする。
  - Discordは **鯖情報**（お知らせ相当）と **雑談** を入れる。
  - **VC付随テキストch**は権限・APIで読めるなら入れる（読めなければスキップ）。
  - staff/private等は除外。実名はconfigでID紐づけ。後から追加可。
- 残件: 実Discord channel IDの設定作業。
- 理由: ユーザーが鯖情報・雑談・VC付随（読めるなら）・MCチャットを指定。
- 影響: `01-DISCORD-HUB.md`、Q-010、I-002、DEF-110。

### D-060 巨大スキルツリー骨格
- 決定日: 2026-08-08
- 内容:
  - **形状**: 共通ハブ（入口7段＋汎用パッシブ）＋ **職ブランチ×12**。
  - **消費**: 生涯XPは減らない。別枠 **SP** を累積到達で付与しノード購入。入口7段で計13 SP、以降 +50k XPごと +2 SP。
  - **投資制限**: 共通ハブ＋**現在加入中の職**のみ。未加入は閲覧・薄ロック。
  - **ハブ**: H01〜H15（生存・支援・与ダメ小・汎用応急など）。encounter／ハント寄与限定。
  - **職テンプレ**: 各職 コア3段＋派生A/B＋奥。効果は相対帯（小／中／大）。本体スキルは弱いまま。
  - **UI**: `/runes` をツリー本体GUIに拡張。`/progress` はXP・SP表示。
- 残件: 絶対％／tick、respec、アイコン・レイアウト。形状は **D-061** で改定。
- 理由: 計画「巨大スキルツリー設計（骨格固定）」を採用し文書化。
- 影響: `07-RPG-PROGRESSION.md`、Q-072、I-062、DEF-122。

### D-061 円状・一般RPG＋職の二本立てツリー
- 決定日: 2026-08-08
- 内容:
  - **幅広の円状分岐**: 中央（入口7段）から放射。中腹で叉割れ、**先端ほどニッチ**。
  - **二本立て**:
    - **一般RPG**: 誰でも投資可。内側は常時の弱い％。外側は条件付きニッチ。
    - **職／ハント**: 12職スポーク。加入中のみ購入。本体スキルはencounterのまま。内側は弱い常時フレーバー＋スキル土台、外側は派生・奥。
  - SPプールは両ツリー共通（D-060カーブ継承）。
  - 旧D-060の「共通ハブH01〜H15＋線形職ブランチ」は、この円状二領域に吸収・再配置。
  - UIは `/runes` で円状（二領域またはタブ）。**円状二本立てのビジュアル方針をユーザー承認で採用確定**。
- 残件: 一般スポーク叉の正式葉、円GUI実装詳細。％方針はD-062、respecはD-063。
- 理由: ユーザーが円状・二本立て・外側ニッチを指定し、概念図を「これでいこう」と承認。
- 影響: `07-RPG-PROGRESSION.md`、Q-072、I-062、DEF-122。

### D-062 ツリー効果の絶対値は％基準
- 決定日: 2026-08-08
- 内容:
  - 与ダメ・被ダメ・HP・速度・ドロップ等の **強さは％で表す**（フラット攻撃+1は不採用）。
  - 帯の目安: 最内 **2〜3%**、小 **5%**、中 **10%**、大 **15%**。
  - 時間・範囲ブロック・CD秒は％にできないため別単位のまま。
- 残件: 各ノードへの％割当の最終表。
- 理由: ユーザーが絶対値は％でいきたいと指定。
- 影響: `07-RPG-PROGRESSION.md`、Q-072、DEF-122。

### D-063 ツリーrespecはコインで剥ぐ（単葉／一括）
- 決定日: 2026-08-08
- 内容:
  - **解放・購入**は累計生涯XP→SPのみ（コインでは買えない）。
  - **respec**はふぐコインでノードを剥ぐ。SP返還。
  - **単葉**: 子なしノードを1つ。
  - **一括**: 内側のノードを指定し、**そのノード＋外側の子孫をまとめて剥ぐ**（一気にやり直したい用）。料金は対象のリング単価 **合算**。
  - 単価: 50 / 100 / 250 / 500 / 1000（5+）。treasuryへ。CDなし。一括は確認UI必須。不足時は全拒否。
- 残件: 料金の微調整のみ（config）。
- 理由: ユーザーがコイン剥ぎ・外側ほど高い・解放は累計EXPを指定。続けて内側からの一括剥ぎも要求。
- 影響: `07-RPG-PROGRESSION.md`、Q-072、I-062、DEF-122。

### D-064 各スポークおおよそ10ノード
- 決定日: 2026-08-08
- 内容:
  - 一般RPG・職／ハントとも、**スポーク1本あたりおおよそ10ノード**（内側〜先端・叉込み）。
  - 深さは3〜5段＋中腹叉で10前後に収める。職テンプレは足りなければ薄い常時葉で埋める。
- 残件: 各スポークの10枠の具体中身一覧。
- 理由: ユーザーがノード規模を「10とか」と指定。
- 影響: `07-RPG-PROGRESSION.md`、Q-072、I-062、DEF-122。

### D-065 一般・攻撃スポーク採用
- 決定日: 2026-08-08
- 内容:
  - 攻撃スポーク **ATK01〜11**（約10）を採用。幹: 鋭利→切れ込み→伸ばす一打。叉: リーチ（さらに届く→剣気→突き／薙ぎ）と火力（重撃→狩人の瞳→夜刃／アンデッド特効）。
  - ブラインストーム残りは拡張用プール。
- 残件: リーチ合計上限の実数値、夜刃の％幅の最終値。
- 理由: ユーザーが仮案をそのまま採用と指定。
- 影響: `07-RPG-PROGRESSION.md`、Q-072、I-062、DEF-122。

### D-066 ツリー具体設計は攻撃テストのみ・一旦停止
- 決定日: 2026-08-08
- 内容:
  - スキルツリーの **追加のスポーク具体化は一旦止める**。
  - テスト／先行確定は **一般・攻撃スポーク（D-065）だけ**。
  - 防御以降の一般スポーク・職／ハントの葉詰めは再開時に続ける。骨格（円状・％・剥ぎ・約10/スポーク）は維持。
- 残件: 再開時に防御から、または別企画へ。
- 理由: ユーザーが頭を使うので一旦停止し、攻撃だけテスト確定・別へ移行と指定。
- 影響: `07-RPG-PROGRESSION.md`、Q-072、I-062、DEF-122。

### D-067 チャット着信通知音
- 決定日: 2026-08-08
- 内容:
  - 他ユーザーのチャットがゲーム内に届いたら通知音。MC発・Discord→MCとも対象。
  - 自分の発言・システムメッセージは鳴らさない。
  - 既定ON。`/chatsound`で個人切替。連投は約0.5秒に1回まで。
  - Fabric Companionで再生。メンション別音は初期なし。
- 残件: 具体sound asset/ID。
- 理由: ユーザーが仮案をそのまま採用と指定。
- 影響: `01-DISCORD-HUB.md`、Q-016、I-007。

### D-068 連携済みチャット表示の固定化
- 決定日: 2026-08-08
- 内容:
  - 連携済み: `マイクラ名:ディスコID(薄文字):本文`。双方向同じ。
  - ディスコIDは **フレンド追加に使うDiscord username（一意ハンドル）**。サーバニック・グローバル表示名は出さない。
  - 数字のsnowflakeはチャットに出さない（UUID↔snowflakeの内部紐づけ専用）。
  - 未連携: MC発はマイクラ名のみ、Discord発は同usernameのみ。
  - 連携成功時から適用。DiscordSRVの別表示はFuguが上書き。
- 残件: Discord側グレー表現、username変更時の表示更新。
- 理由: ユーザーが仮案を承認し、表示はフレンド追加用ID（名前・ニック不要）と訂正。snowflakeではない。
- 影響: `01-DISCORD-HUB.md`、Q-017、I-008。

### D-069 ペット装備・抱っこ／ペットリュック
- 決定日: 2026-08-08
- 内容:
  - 装備: Shift+RMB GUI。頭・胴・足＋武器1。防具外見なし（弱い被ダメ軽減）。狼・狐のみ武器を口くわえ表示。非攻撃モブも保持可。オーナーのみ。死亡時装備ドロップ。Fugu自作。
  - **抱っこ**: passengerで前／腕付近。
  - **ペットリュック**: おすわり系（猫・狼等）が背中リュックに座る。可能なら肩から顔をのぞかせる。
  - **馬系は実装しない**。
  - 抱っことリュックは同時不可。**下ろしは Shift+Q**（GUIでも可）。
  - 運搬中も敵攻撃・窒息・押しつぶしはペットに通る（保護しない）。
- 残件: 防具％、正式allowlist、顔のぞき調整。
- 理由: ユーザーが装備仮案を承認し、抱っこ／リュック・馬除外・被弾あり・Shift+Q下ろしを指定。
- 影響: `03-PLAYER-UX.md`、Q-090、I-090。

### D-070 地上ランダムTP
- 決定日: 2026-08-08
- 内容:
  - 安全な露出地表へランダムTP。アイテム＋`/rtp`同条件。オーバーワールドのみ。
  - 溶岩・虚空・水中等を避けて探索。**失敗で終わらせず上限付き再探索**。極端タイムアウト時のみ未消費で中止。
  - 料金 **500ふぐコイン**／回（treasury）。CD **3分**。戦闘中不可。
  - 範囲: スポーン基準半径帯 **500〜3000**（config）。
- 残件: 再探索上限の実数、アイテムレシピ。
- 理由: ユーザーが仮案をベースに、再探索必須・一回500を指定。
- 影響: `03-PLAYER-UX.md`、Q-091、I-091。

### D-071 魔法の鏡
- 決定日: 2026-08-08
- 内容:
  - 拠点戻りアイテム（RTPと別）。戻り先はベッド／個人リスポーン → なければワールドスポーン。
  - 再利用。詠唱約3秒（移動でキャンセル・その回は未課金）。
  - **鯖店価格 50,000 ふぐコイン**。**使用1回 1,500 ふぐコイン**（treasury）。
  - CD5分。戦闘中不可。全次元から利用可。
- 残件: 店配置・アイテム見た目。
- 理由: ユーザーが店売り5万・一回1500消費を指定。
- 影響: `03-PLAYER-UX.md`、Q-092、I-092。

### 文書化運用
- 決定日: 2026-07-25
- 内容: 以後、各問題の決定直後に設計の正本と本決定台帳へ反映してから次の問題へ進む。
