# B-287 冒険ガイド（必須プラグイン相互連携チュートリアル導線＋カスタム実績7章）設計メモ

- 作成: 2026-12-19（指揮官セッション `ses_d72a229faffeDu4Ih2uxhl6SBa`）
- 状態: **確定（ユーザー確認済み・実装前／最終監査提出用）**
- 作業ブランチ: `feat/b287-tutorial-guide`（worktree `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b287-tutorial-guide`）／基準 `main` `6509c10b`
- 関連計画書: [docs/batches/B-287-ADVENTURE-GUIDE.md](../batches/B-287-ADVENTURE-GUIDE.md)
- 関連正本: [docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) / [docs/ops/LIVE-TEST.md](../ops/LIVE-TEST.md) / [docs/ops/VISUAL-CHECKS.md](../ops/VISUAL-CHECKS.md)

---

## 1. ユーザー要望と確定仕様

### 1.1 要望（原文要旨）
1. 各必須プラグインたちを相互に繋いで導線（いわゆるチュートリアル的）を作りたい。
2. 行動を過剰に制限したくない。
3. マイクラの実績を新しく作りつつ、今ある導線づくりも活かしたい。

### 1.2 確定仕様（2026-12-19 質問ツール回答）
| 項目 | 確定内容 |
|---|---|
| 対象範囲 | **基盤＋全7章**を B-287 で実装（7章×3ステップ＋章完了） |
| 新実績 | カスタム実績タブ「ふぐ冒険ガイド」。ルート `fugu:guide/root`（報酬対象外）＋ **7章×（ステップ3＋章完了1）＝28実績**。合計29ノード |
| 実績報酬 | 既存 `achievement-cover-all` の `other` 既定をそのまま適用。**1件＝300.00コイン＋Commonガチャチケット1枚**（既存 `AchievementRewardConfig` 経路）。全章達成時 **合計8,400.00コイン＋Commonチケット28枚**。ルートは `skip-roots` で対象外 |
| 表示場所 | 実績画面の新タブ＋ `/guide` チェスト GUI＋ **Companion 専用「冒険ガイド」画面**（`/guide ui`）＋ `/menu`・`/kasegi` からの導線＋既存 B-239 オンボーディング（ようこそ画面・3ステップHUD・初回トースト）の活用 |
| 既存 B-239 との関係 | 既存のようこそ画面・3ステップ・初回トースト・入門報酬（Commonチケット×3）は**不変**。新ガイドは独立した進行（`guide.yml`）を持ち、既存導線はそのまま残す |
| 過去分の遡及 | **遡及しない**（全員ゼロから）。旧状態からの自動達成をしない。そのため全21ステップは**新規・既存どちらでも再実行可能な行動**で判定 |
| 並行作業 | 稼働中レーンと**ファイル非重複で並行着手可**（衝突時は都度調整） |

### 1.3 設計原則（非制限）
- ガイドは**案内・記録・実績解除のみ**。プレイヤーの移動・コマンド・UI 操作をロックしない。順番強制・テレポート・未達成ペナルティ・強制画面なし。
- ガイド表示はプレイヤーが `/guide`・`/menu`・`/kasegi` から任意に開く。新規の自動ポップアップや強制 HUD 追加はしない（既存 B-239 の自動オファーはそのまま）。
- ステップ判定はサーバー側の既存「成功点」でのみ行う。クライアント自己申告なし。
- FuguBlocks（stage-prod 未配備・隔離検証専用）と FuguTv（既定ゲート OFF）は**必須ステップに使わない**（関連ヒントでのみ言及可）。

---

## 2. 現行コード調査サマリ（`main` `6509c10b`）

- `settings.gradle.kts` は55モジュール。Paper `26.2-87` / Fabric Companion 必須。
- 既存導線: B-239 オンボーディング（`fugu-player-ux` `dev.fugu.playerux.onboarding`、`plugins/FuguPlayerUx/onboarding.yml`、`fos1/foc1`、`OnboardingService`：menu/trader/combat 3ステップ＋入門報酬 Common×3）、`/kasegi`（`fugu-command-hub` `EarningGuideCatalog` 6タブ）、`/menu`（`HubCatalog` 9カテゴリ＋home、88エントリ）。
- 実績報酬: `fugu-core-plugin` `AchievementRewardListener` → `AchievementRewardService.onAdvancementDone`（`PlayerAdvancementDoneEvent`）。`achievement-cover-all: true`、`achievement-skip-recipes: true`、`achievement-skip-roots: true`。`achievement-defaults.other` = `amount-minor: 30000`（=300.00コイン）＋`ticket-rarity: common`＋`ticket-count: 1`。未知カテゴリは `other` にフォールバック。`/achievements` はカテゴリ一覧がハードコード（story/adventure/nether/end/husbandry）。
- Paper API `26.2.build.87`: `UnsafeValues#loadAdvancement(NamespacedKey, String)` / `removeAdvancement(NamespacedKey)`、`AdvancementProgress#awardCriteria(String)`、`PlayerAdvancementDoneEvent`、`PlayerAdvancementCriterionGrantEvent` を確認。既存リポジトリにカスタム実績登録の実績なし。
- `fugu-core-api` は `compileOnly(libs.paper.api)` 依存あり（Paper 型の API ヘルパー配置可能）。大半のプラグインが `fugu-core-api` に compileOnly 依存済み。

### 2.1 章別フック候補（調査結果・実装時の基準点）
| ステップID | プラグイン | フック候補（ファイル:行は調査時点） |
|---|---|---|
| `ch1/menu` | FuguPlayerUx | `OnboardingBukkitBridge.onPluginMessageReceived` の `TYPE_HUB_SHOWN`（`OnboardingBukkitBridge.java:186-216`）。既存オンボーディング状態に依存させず bridge 側で必ず `markStep` |
| `ch1/kasegi` | FuguCommandHub | `EarningGuideGui.open(Player, Tab)`（`EarningGuideGui.java:40-47`）で `openInventory` 後 |
| `ch1/combat_mode` | FuguCombat | `CombatModeService.setMode` 成功時（`CombatModeService.java:144-195`） |
| `ch2/login` | FuguCore | `LoginRewardCommand` の GUI 表示分岐（`LoginRewardCommand.java:42-45`）※コマンド/GUI共通の GUI open 位置が取れればそちら |
| `ch2/daily` | FuguCore | `DailyChallengeCommand` の GUI 表示分岐（`DailyChallengeCommand.java:45-48`） |
| `ch2/achievements` | FuguCore | `AchievementGui.open(Player)`（`AchievementGui.java:43-91`。コマンド・メニュー両経路をカバー） |
| `ch3/cook` | FuguCooking | `FuguCookingPlugin.PluginCookCallback.onCookCompleteWithChef`（`FuguCookingPlugin.java:1943`）→ `handleStandardComplete`（`:2037`）成功確定。または `StationListener.fireCookComplete`（`StationListener.java:886`）成功後 |
| `ch3/fish` | FuguFishing | `FishingGameplayService.deliverCaughtFish`（`FishingGameplayService.java:170`）成功確定（カスタム/バニラ共通の釣果配布点） |
| `ch3/life` | FuguLife | `LifeActivityService.recordActivity`（`LifeActivityService.java:271`）が `ACCEPTED` を返した時点（または `LifeCompanionUiService.notifyAccepted` `:1936`） |
| `ch4/combat_skill` | FuguCombat | `SkillService.cast`（`SkillService.java:299-399`）成功時（`true` 返却） |
| `ch4/hunt_hit` | FuguRpg | `HuntService.onDamage`（`HuntService.java:814-831`）でボス被ダメ加算成功時 |
| `ch4/raid_enter` | FuguRaid | `RaidRunService.onRunBuildReady`（`RaidRunService.java:1813-2001`）で各参加者を `enterActiveRun`（`:1951-1963`）後 |
| `ch5/shop` | FuguVillagerBridge | 購入成功 `VillagerPurchaseService.afterFixedBuy`（`:215`）ほか `afterFuguPotionBuy` `:428` / `afterFuguCookingBuy` `:621` / `afterVanillaEmeraldBuy` `:793` / `afterBarter` `:1008`、売却成功 `TraderSellService.afterPay`（`:1447`） |
| `ch5/auction` | FuguAuction | `AuctionHouseService.postListing`（`:260-418`）で `store.insertListing` 成功後（出品完了通知 `:389-404`） |
| `ch5/market` | FuguMarket | `MarketBroker` の買い成立（`applyBuy`・`recordSettledTrade` `:883-904`）および売り成立（`tellSold` `:1154-1190`） |
| `ch6/gacha` | FuguGacha | `GachaPullService` の履歴記録 `recordPullHistory`（`:834-862`）／`recordBatchHistory`（まとめ開封）成功点 |
| `ch6/lounge` | FuguLounge | `CoinTossManager` のソロ決着（`tick` 内 `:789-796`）および対戦決着 `onRoundLanded`（`:836-889`） |
| `ch6/jukebox` | FuguJukebox | `FuguJukeboxPlugin.openUiForPlayer`（`:383-406`）成功時（`/jb ui`） |
| `ch7/hunt_defeat` | FuguRpg | `HuntService.settleAndFinish` の `HuntBossDefeatedEvent` 発火時（`:1439-1445`）の `eligiblePlayers` 各員 |
| `ch7/forge` | FuguEnchantBridge | `ForgeSessionService.finalizeRun`（`:848-927`）で `run.outcome.isWin()` 成功時 |
| `ch7/pet` | FuguPlayerUx | `PetRpgService.performPetting`（`:539-585`）成功時、または `feedTreat`（`:1367-1390`）成功時 |

※ 実装時は上記を起点に、最終的にビルドが通る正確な位置（成功通知・課金確定後・キャンセル除外）へ置く。フックは処理を止めない（例外を握りつぶしてログのみ）。

---

## 3. 7章×3ステップ 詳細（確定案）

各ステップは**再実行可能な成功行動**。ステップ達成でカスタム実績1件（300C＋Commonチケット1枚）。同章の3ステップ達成で章完了ノード（同じく1件）を解除し、チャットで章完了を通知する。

| 章 | ステップ | 表示名（実績/GUI） | ヒント・例 | 判定フック |
|---|---|---|---|---|
| **第1章 はじめの一歩**（基本操作） | `ch1/menu` | ふぐメニューを開く | `H`キー または `/menu` | `OnboardingBukkitBridge` の `HUB_SHOWN` ack |
| | `ch1/kasegi` | 総合ガイドを開く | `/kasegi` | `EarningGuideGui.open` |
| | `ch1/combat_mode` | 戦闘モードを切り替える | `G`キー または `/combat mode toggle` | `CombatModeService.setMode` 成功 |
| **第2章 暮らしと稼ぎ**（報酬・郵便・実績） | `ch2/login` | ログイン報酬を確認する | `/loginreward` | `LoginRewardCommand` GUI表示 |
| | `ch2/daily` | デイリーお題を確認する | `/daily` | `DailyChallengeCommand` GUI表示 |
| | `ch2/achievements` | 実績報酬を確認する | `/achievements`（新ガイド実績の報酬もここで確認） | `AchievementGui.open` |
| **第3章 生活職**（料理・釣り・仕事） | `ch3/cook` | 料理を1品作る | `/cook`（例:「ふぐ刺し」魚＋だし昆布・まな板） | `FuguCookingPlugin` 調理完了コールバック |
| | `ch3/fish` | 魚を1匹釣り上げる | `/fish`／釣り竿で水辺へ | `FishingGameplayService.deliverCaughtFish` |
| | `ch3/life` | 生活職の仕事を1回完了する | `/life`（採掘・伐採・農林・畜産など） | `LifeActivityService` `ACCEPTED` |
| **第4章 戦闘と冒険**（戦闘・ハント・レイド） | `ch4/combat_skill` | 戦闘スキルを1回発動する | `/class` で職業選択 → `/fuguskill 1` など | `SkillService.cast` 成功 |
| | `ch4/hunt_hit` | 協力ハントのボスにダメージを与える | `/hunt join` → `/hunt start`（1人から開始可） | `HuntService.onDamage` |
| | `ch4/raid_enter` | レイドに入場する | `/raid start`（Tier1 900コイン・ソロ可） | `RaidRunService.onRunBuildReady` 入場者 |
| **第5章 お金と取引**（お店・オークション・株） | `ch5/shop` | お店で売買を成立させる | 初期スポーン街で商人解放 → `/shop` | `VillagerPurchaseService.after*`／`TraderSellService.afterPay` |
| | `ch5/auction` | オークションに出品する | `/auction`（1コイン〜・同時5件まで） | `AuctionHouseService.postListing` 成功 |
| | `ch5/market` | 株を1回売買する | `/kabu`（1コイン〜・手数料0.5%） | `MarketBroker` 買い/売り成立 |
| **第6章 遊びと社交**（ガチャ・ラウンジ・音楽） | `ch6/gacha` | ガチャを1回引く | `/gacha`（1回100コイン or チケット） | `GachaPullService` 課金確定後の履歴記録 |
| | `ch6/lounge` | コイントスを1回プレイする | `/cointoss solo`（無料・1人で可） | `CoinTossManager` ソロ/対戦決着 |
| | `ch6/jukebox` | ジュークボックス画面を開く | `/jb ui` | `FuguJukeboxPlugin.openUiForPlayer` |
| **第7章 拡張・やり込み**（討伐・鍛冶・ペット） | `ch7/hunt_defeat` | 協力ハントのボスを討伐する | `/hunt`（みんなで協力） | `HuntBossDefeatedEvent` の対象者 |
| | `ch7/forge` | エンチャント鍛造を1回成功させる | 金床を Shift+右クリック／`/forge open`（ベース＋エンチャント素材＋コイン/XP） | `ForgeSessionService.finalizeRun` で `outcome.isWin()` |
| | `ch7/pet` | ペットをなでる／おやつをあげる | `/pet`（契約はアレイ/ウーパールーパー/熱帯魚に Shift+右クリック） | `PetRpgService.performPetting`／`feedTreat` 成功 |

- 合計: ステップ実績21＋章完了実績7＝**28実績**（＋ルート1＝29ノード）。全章達成時 8,400C＋Commonチケット28枚（既存既定）。
- 章の GUI には「関連プラグイン・関連コマンド」も表示（`/alchemy`, `/forge`, `/jobskill`, `/passives`, `/runes`, `/pet`, `/trade`, `/fugushop`, `/fuguholdings`, `/minionsell`, `/tax`, `/treasury`, `/lounge`, `/chinchiro`, `/soundboard`, `/coords`, `/party`, `/map`, `/chatsound`, `/matome`, `/media voice`, `/fugu claim`, `/bag`, `/deathkeep` など）。`/tv` は準備中、BlockGen は対象外として案内。

---

## 4. アーキテクチャ設計

### 4.1 モジュールと責務
1. **`fugu-core-api`（新規 `dev.fugu.api.guide`）**
   - `AdventureGuideSink`（インターフェース）: `void markStep(UUID playerId, String stepId);`。ガイド有効/無効は実装側で処理。例外は投げない契約。
   - `AdventureGuideSignals`（静的ヘルパー）: `markStep(Player player, String stepId)` で `Bukkit.getServicesManager().load(AdventureGuideSink.class)` を解決し、不在/失敗時は静かに無視（プラグインの処理を止めない・ログ過多を避ける）。テスト用に純粋なオーバーロードを用意。
   - `AdventureGuideSteps`（定数）: 21ステップID・7章ID・ルート/ゴールの実績キー文字列。単一の定義元。
2. **`fugu-player-ux`（新規 `dev.fugu.playerux.guide`、既存 `onboarding` とは独立 store）**
   - `GuideCatalog`: 7章・21ステップ・7ゴールの純データ（ID、章ID、番号、タイトル、説明、ヒント、コマンド文字列、アイコン Material、関連コマンド/プラグイン名、実績キー）。実績キーは `fugu:guide/<chapter>/<step>` / `fugu:guide/<chapter>/goal`（`categoryOf` が `guide` → 既存 `other` 既定で報酬）。
   - `GuideState` / `GuideStore`: `plugins/FuguPlayerUx/guide.yml`（schema-version 1、UUIDごとの達成ステップ集合＋タイムスタンプ、章完了フラグ、保存形式は既存 `OnboardingStore` の単一ライター・temp+ATOMIC_MOVE・破損退避パターン）。メインスレッド I/O 禁止、`onDisable` flushSync。
   - `GuideService`: `AdventureGuideSink` 実装。`markStep` は任意スレッドから呼ばれても安全（既知IDのみ受理、既達成は no-op、重複・並行呼び出しでも1回だけ）。状態保存後、メインスレッドで `awardCriteria("done")` を実行。3ステップ達成で章ゴール判定→ゴール criteria 付与＋章完了チャット1回。全章完了チャット1回。参加時は保存済み達成ステップの criteria を再同期するのみ（**過去状態の遡及判定は一切しない**）。ガイド無効/未登録/障害時は既存機能に影響させない（try/catch 隔離）。
   - `GuideAdvancementRegistrar`: 起動時（`onEnable`・メインスレッド）に29ノードのカスタム実績を `Bukkit.getUnsafe().loadAdvancement(key, json)` で登録。ルートはタブ（背景付き）、章ごとに `root → step1 → step2 → step3 → goal` の鎖。既に同名キーが存在する場合は再登録しない（reload 冪等）。disable 時は削除しない（プレイヤーの実績進捗保護）。失敗時はログを残しガイド初期化を隔離停止（`FuguPlayerUx` 本体・オンボーディングは継続）。
     - JSON 形式は Paper 26.2 実機でスパイク検証（`display`/`parent`/`criteria`/`requirements`、`awardCriteria("done")` で `PlayerAdvancementDoneEvent` 発火→既存 `AchievementRewardService` が300C＋Commonチケット1枚を付与するところまで必須）。表示フレーム: ステップ=task、章完了=goal、ルート=タブ。
   - `GuideCommand`（`/guide`、権限 `fugu.guide.use` 既定 true）: 引数なし→チェストGUI、`ui`→Companion専用画面（S2C送信。未接続時はチャット案内）、`status`→チャットで7章進捗と次の一歩、`next`/`hint`→次の一歩とヒント、`help`。`/guide` から任意コマンドを実行する機能は持たない（誤操作防止）。
   - `GuideChestGui`: 54枠チェストGUI（`/kasegi` と同系統の非ネオン・日本語・既存 `GuiUtil` 流儀）。トップ画面: 7章アイコン（進捗 `n/3`・状態・次の一歩のヒント）＋「次の一歩」＋「Companion専用画面で見る」（`/guide ui` を実行）＋閉じる。章クリックで詳細（27枠: 3ステップ＋章ゴール＋戻る）。表示専用（ステップ項目クリックでコマンド実行はしない）。
   - `GuideCompanionBridge`: `fugu:guide_s2c` 送信（後述プロトコル）。参加中オンラインかつチャンネル購読確認時のみ送信。
   - `FuguPlayerUxPlugin` 配線: `guide.enabled`（既定 true）追加、初期化は既存オンボーディングと分離。`GuideProgressSink` を `Bukkit.getServicesManager().register(AdventureGuideSink.class, ...)` で登録、disable で解除。`plugin.yml` に `guide` コマンドと `fugu.guide.use` 権限追加。
   - 既存フック: `OnboardingBukkitBridge` の `HUB_SHOWN` 受信で `CH1_MENU` を `markStep`（オンボーディング状態・有効無効に依存せず、既存処理は不変）。`PetRpgService.performPetting`／`feedTreat` 成功で `CH7_PET`。
3. **`fugu-core-plugin`（小改修のみ）**
   - `AchievementRewardService.categoryLabel` に `"guide" -> "冒険ガイド"`。
   - `AchievementRewardCommand.CATEGORIES` に `"guide"` 追加（タブ補完・一覧見出し）。
   - `AchievementGui`: `CATEGORIES` に `"guide"` 追加、アイコン `BOOK`/`COMPASS`、6カテゴリが収まるスロット配置へ（11〜15の5枠固定を6枠へ安全に調整）＋既存テスト更新。
   - GUI 表示フック: `LoginRewardCommand` GUI分岐→`CH2_LOGIN`、`DailyChallengeCommand` GUI分岐→`CH2_DAILY`、`AchievementGui.open`→`CH2_ACHIEVEMENTS`。
   - 実績報酬の額・対象・冪等キー・バックフィル仕様は**変更しない**（既存 `other` 既定がそのまま新実績に適用される）。
4. **`fugu-command-hub`**
   - `HubCatalog`: `settings` に `adventure_guide` エントリ追加（`onboarding_guide` の近傍。タイトル「冒険ガイド（チュートリアル）」、コマンド `guide`、権限 `fugu.guide.use`）。`HOME_RECOMMENDED` と既存カテゴリ構成は原則不変（テストの件数・期待値を更新）。
   - `EarningGuideCatalog`: WALK タブに「冒険ガイド：次の一歩」カード追加（`command = "guide"`、既存の空きスロットへ）。既存カード文言は不変。
   - `EarningGuideGui.open` 成功時に `CH1_KASEGI` を `markStep`。
5. **`fugu-companion-client`（新規 `dev.fugu.companion.client.guide`）**
   - `GuideProtocolCodec`: 純 Java のフレーム encode/decode＋ `GuideSnapshot`/`GuideChapter`/`GuideStep` モデル。厳格検証（magic/version/長さ上限/UTF-8/件数上限/文字列長/ID重複/未知フィールド拒否）。
   - 単体テスト（ラウンドトリップ・境界・不正入力・truncation・oversize・アイコン/コマンド文字列制約）。
6. **`fugu-companion-fabric`**
   - `client/guide/GuideNetworking`: `fugu:guide_s2c` 受信→ `GuideProtocolCodec.decode`→クライアントスレッドで `AdventureGuideScreen` を開く（復号失敗はログのみ・画面は開かない）。初期化登録を `FuguCompanion` クライアント初期化へ追加。
   - `client/guide/AdventureGuideScreen`: MC UI v2 準拠（`McUiPalette`/`McGuiChrome`、石パネル＋木目ヘッダー＋羊皮紙カード、非ネオン・1.0x 日本語）。7章一覧/切替、各章 3ステップ＋章ゴールの ✓/○、進捗 `n/3`、次の一歩、ヒント・コマンド表示、折り返し、スクロール（小画面対応・最小 360×226 で崩れない）、`戻る`/Esc で閉じる。`reduceMotion` 対応（アニメなしでも成立）。既存 `OnboardingRenderGuards` 等のガード流儀に従い他画面/チャット/レイドHUDと競合しない。
   - `clientBot`: 新シナリオ `AdventureGuideUiBotScenario` を追加し `FuguClientBotMod` にディスパッチ追加。
7. **各プラグインフック（第1〜7章）**
   - 2.1 の表の位置に `AdventureGuideSignals.markStep(player, AdventureGuideSteps.XXX)` を1行挿入するのみ。既存の処理順・課金・通知・キャンセル条件は一切変えない。ガイド不在/無効時は完全 no-op。
   - 対象: `fugu-combat`（ch1/combat_mode, ch4/combat_skill）、`fugu-life`（ch3/life）、`fugu-cooking`（ch3/cook）、`fugu-fishing`（ch3/fish）、`fugu-rpg`（ch4/hunt_hit, ch7/hunt_defeat）、`fugu-raid`（ch4/raid_enter）、`fugu-villager-bridge`（ch5/shop）、`fugu-auction`（ch5/auction）、`fugu-market`（ch5/market）、`fugu-gacha`（ch6/gacha）、`fugu-lounge`（ch6/lounge）、`fugu-jukebox`（ch6/jukebox）、`fugu-enchant-bridge`（ch7/forge）。
8. **`distribution`**
   - 新 2-Bot ライブシナリオ `distribution/live-test/scenarios/b287-adventure-guide.mjs`。
   - 実クライアント検証: `distribution/scripts/real-client-test.ps1` に `adventure-guide-ui` 分岐追加＋clientBot シナリオ。
   - `distribution/manifests/platform-s0-s3.json` の FuguCore sha256/deploymentId を最終ビルドに合わせ更新（Core API 変更のため）。`stage-prod-26.2.ps1` は原則変更不要（既存対象モジュールのみ）。

### 4.2 Companion プロトコル（`fugu:guide_s2c`、S2C 一方向）
- フレーム: `[4B magic BE 0x46475331 "FGS1"][1B version=1][4B bodyLen BE][UTF-8 JSON body]`。最大 `16384` バイト。C2S チャネルは設けない（クライアントから任意文字列・コマンドを受け取らない）。
- body JSON（全キー必須、追加キーは decode 拒否）:
```json
{
  "completedSteps": 3,
  "totalSteps": 21,
  "nextStepId": "ch1/combat_mode",
  "chapters": [
    {
      "id": "ch1",
      "title": "はじめの一歩",
      "subtitle": "基本操作・メニュー",
      "icon": "minecraft:compass",
      "goalDone": false,
      "steps": [
        {"id": "ch1/menu", "title": "ふぐメニューを開く", "hint": "Hキー または /menu", "command": "/menu", "done": true}
      ]
    }
  ]
}
```
- `chapters` は必ず7件（`ch1`..`ch7` 固定順）、各 `steps` 必ず3件、`steps[].id` は `<章ID>/<step>`、`icon` は `minecraft:[a-z0-9_]+`、文字列上限は id=32 / title=48 / subtitle=48 / hint=120 / command=64、`completedSteps` 0..21、`nextStepId` は全完了時のみ空文字。日本語は UTF-8。`/guide ui` 実行時点のスナップショットを送る（画面内の表示は静的画面、進捗更新は再度 `/guide ui` で開き直し）。

### 4.3 永続化・冪等・遡及なし
- `guide.yml` schema-version 1。1プレイヤー: `doneSteps`（21ビット相当のID集合）＋`completedAt` 等。章ゴールは「3ステップすべて done」から導出可能だが、チャット1回通知と criteria 同期のため `announcedGoals`／`completedGoals` を保存。
- ステップ達成の保存と criteria 付与は「既達成なら no-op」。クラッシュ等で保存済みだが criteria 未付与の場合は参加時に criteria を再付与（既に done なら Paper 側が no-op。報酬は `AchievementRewardService` の冪等キー `achievement:<uuid>:fugu:guide/...` で二重付与なし）。
- **遡及なし**: 参加時・起動時に既存プラグイン状態（商人解放、クラス、実績等）を読み取ってステップを埋める処理は実装しない。`HUB_SHOWN` 等の新規イベントのみで判定する。

### 4.4 ガード・失敗分離・セキュリティ
- ガイド初期化失敗は `FuguPlayerUx` の他機能（RTP/鏡/ペット/デスキープ/既存オンボーディング）を巻き込まない（既存の `startOnboarding` と同様に隔離）。
- `AdventureGuideSignals.markStep` はガイド不在・無効・例外を吸収して no-op。プラグイン側の成功処理を失敗させない。
- スレッド規律: Bukkit API（criteria 付与・inventory・plugin message）はメインスレッドのみ。ストアは単一ライター async。`markStep` は任意スレッドから安全。
- `/guide` は情報表示と GUI/画面を開くのみ。外部入力・任意コマンド実行・他プレイヤーの進捗変更は不可。
- 新規の経済数値・確率・上限変更なし（既存 `other` 既定の適用のみ、ユーザー確認済み）。

---

## 5. 検証計画（完了条件の詳細）

1. **単体テスト（全変更モジュール）**: 下表の全 `:test` を実行し、失敗0（既知環境依存2件は既知として記録）。テスト結果ログを `docs/audits/` へ保存。
   - 最低対象: `fugu-core-api`, `fugu-core-plugin`, `fugu-player-ux`, `fugu-command-hub`, `fugu-companion-client`, `fugu-companion-fabric`, `fugu-combat`, `fugu-life`, `fugu-cooking`, `fugu-fishing`, `fugu-rpg`, `fugu-raid`, `fugu-villager-bridge`, `fugu-auction`, `fugu-market`, `fugu-gacha`, `fugu-lounge`, `fugu-jukebox`, `fugu-enchant-bridge`。
   - 追加タスク: `:fugu-companion-fabric:compileClientJava` / `:fugu-companion-fabric:compileClientBotJava`、`:fugu-life:verifyLifeArtifacts`（life 変更のため）、対象モジュールの jar ビルド/コンパイル。
   - 実行環境: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`, `--no-daemon`。非 ASCII パス起因の事象は既存バッチの対処（ASCII 出力先等）に従う。
2. **新規ライブシナリオ `b287-adventure-guide`（2-Bot）** — `slot-2`/`slot-3` 予約キュー経由で **2回連続 PASS**:
   - 起動ログ/コマンドでカスタム実績29ノード登録を確認。
   - 各章の代表ステップを実際の操作（メニュー表示 ack 相当、`/kasegi`、`/combat mode toggle`、GUI 表示系、生活職作業、釣り、戦闘スキル、ハント被ダメ、レイド入場、お店売買、オークション出品、株売買、ガチャ、コイントス、`/jb ui`、ハント討伐、鍛冶、ペットなで等）で発火させ、ステップ達成→実績解除→報酬（300C＋Commonチケット1枚/件、章完了含む）を残高・郵便/受取で検証。
   - 冪等性: 同じ操作の再実行で残高・チケット・進捗が増えない。
   - 遡及なし: 事前状態があるプレイヤーでも新規イベント前は0/21スタート。
   - 既存 B-239 オンボーディング挙動・報酬（Common×3）が不変。
   - 実装難所（レイド入場900C・鍛冶の素材/XP・ペット契約等）は、検証スロット内でテスト用にコマンド/アイテム付与・RCON 準備してよい（本番コードに検証用バイパスを入れない）。シナリオ内で準備手順を明記。
3. **既存回帰**: `b239-onboarding-and-quick-action`（既存オンボーディング）の回帰 PASS を確認（可能なら 2 回連続、少なくとも 1 回）。`fugu-companion-fabric` 側既存テスト全 PASS。
4. **実クライアント検証 `adventure-guide-ui -RequireCompanion`** — **2回連続 PASS**（`slot-2`/`slot-3`、`gui-client` 予約経由）＋スクリーンショット証跡を `docs/audits/2026-12-19-B-287-evidence/` に保存:
   - `/guide` チェスト GUI トップ＋章詳細
   - `/guide ui` Companion「冒険ガイド」画面（章一覧・詳細・スクロール／最小サイズ）
   - `/menu` の「冒険ガイド」導線、`/kasegi` WALK のガイドカード
   - バニラ実績画面の新タブ「ふぐ冒険ガイド」（可能なら実機クライアントのキー入力/画面遷移で撮影。撮影できない場合は未検証と明記し、サーバー側実績登録・達成イベントのライブログで代替した範囲を明記）
   - `fuguErrors=0`、Companion ゲート検証、使用後スロット復元 SHA 一致を確認。
5. **独立 Visual QA**（画像入力対応モデル、例: `gemini-4-neon-high`）: スクショ目視で P0/P1=0。指摘は修正→再判定。
6. **独立パトロール 4 体**（`ember-patrol`×3＋`subq-savant-1.4-free#max`×1、対象分割: ①基盤/サービス/実績登録・報酬 ②Companion プロトコル/画面 ③Hub/Core/生活・基本操作フック ④戦闘/経済/遊びフック・横断（スレッド/冪等/遡及なし/非制限））。P0/P1 修正→再パトロール合格（P0=0/P1=0）。
7. **計画書 `CLOSED` 化・検証記録**: `docs/audits/2026-12-19-B-287-verification.md` に実行コマンド・結果・証跡・未検証事項・既知制約を記録。`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` はブランチ上で編集せず merge 時に更新。本番・`pins.json`・秘密・本番 DB・人 OP 名は非接触。

---

## 6. リスクと対策
- **カスタム実績 JSON 形式の世代差（Paper 26.2）**: 実装最初に最小スパイク（1ノード登録→criteria付与→toast/`PlayerAdvancementDoneEvent`→報酬）を実機/テストで確認してから29ノードへ展開。形式確定までのノード生成は1箇所（Registrar）に集約。
- **既存実績報酬への意図しない影響**: ルートは `skip-roots`、新キーは `categoryOf = guide`→`other` 既定のみ。既存カテゴリ・既存報酬額・既存バックフィルは不変。テストで既存バニラ実績の付与額が変わらないことを確認。
- **`/achievements` 一覧の6カテゴリ化による GUI レイアウト**: 27枠のスロット配置とテスト期待値を明示更新。既存5カテゴリの位置が極端に変わらないよう配置。
- **フック追加による既存挙動変化**: 各フックは `markStep` 呼び出しのみ（戻り値・例外なし契約）。既存モジュールの単体テスト全実行で回帰確認。
- **ガイド初期化失敗の巻き添え**: try/catch 分離＋`guide.enabled` キルスイッチ。
- **スレッド事故**: `markStep` のメインスレッドディスパッチとストア単一ライターをテストで担保。
- **重複レーンとの競合**: ファイル非重複で着手し、main 統合時は `acquire merge`＋`check-main-clean` で順次マージ。競合時は無理せず報告。

---

## 7. 実装前チェック（計画提出時点）
- 本設計メモと計画書 `docs/batches/B-287-ADVENTURE-GUIDE.md` を最終監査官（Dot 監査 `jisaku-dot-audit`）へ提出する。
- 監査 OK 後に `ember-max` 並列実装へ着手。実装コード・既存ファイル・本番・秘密・保護対象は未変更（本メモと計画書のみ作成）。
