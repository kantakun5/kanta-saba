# B-272 設計メモ: アクションバー仲裁基盤（共有所有確認）

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: 計画・着工／統合保留（Dot静的監査改訂版。実装・実画面・本番・実機未確認）
- 関連: [B-270-CHAT-AI-ASSISTANT.md](../batches/B-270-CHAT-AI-ASSISTANT.md)／[B-270 設計](2026-12-19-B-270-chat-ai-design.md)／[B-270 追加設計](2026-12-19-B-270-chat-ai-additional-design.md)。承認済みB-270正本は別レーンで照合する。B-272文書完了だけではB-270を解除しない。
- 目的: 対象環境の送信を正規の仲裁サービスに集約し、現在接続に対する最後の非空送信のサーバー受理を確認する。リースは画面の状態そのものではない。B-270チャットAI本体は範囲外。

---

## 1. ユーザー確定仕様（2026-12-19 質問ツール回答）

| # | 項目 | 確定内容 |
|---:|---|---|
| 1 | リース時間 | **既定 2 秒・最大 15 秒**（clamp 100ms..15,000ms）。期限切れは自然フェード（空文字送信なし） |
| 2 | 割り込み | **後勝ち**（新しい表示が現在の所有者を置き換える。現行の上書き挙動を維持）。所有を失った側は `renew` が false |
| 3 | 空文字送信 | **送らない**。仲裁が空文字・空白のみを無視する（`DartManager`・`HuntHud` の `sendActionBar(Component.empty())` は削除し、自然フェードに任せる） |
| 4 | 管理コマンド | **追加**: `/fugu actionbar status [player]`（OP権限 `fugu.actionbar.status` 既定OP）。現在接続の有効リースの所有者・ID・残り時間、仲裁上の所有なし、確認不可を区別する |

---

## 2. 現行コード調査

### 2.1 直接送信の規模（`src/main/java` の `sendActionBar(` 呼び出し）
固定HEAD `6fc82ba766087a8926dfc94c3c23906bd4cb4a18` の直接呼出し集計は **323箇所 / 13モジュール**（移行台帳は321置換＋2削除）。

| モジュール | 呼び出し数 | 主なファイル |
|---|---:|---|
| `fugu-combat` | 91 | SkillService / 各ジョブ Executor / CombatModeService / ComboMacroService 等 |
| `fugu-cooking` | 89 | KitchenStationManager / SkilletCookingManager / CauldronCookingManager / CropManager 等 |
| `fugu-raid` | 42 | RaidTacticalListener / RaidBossService / RaidLiftService / RaidRunService 等 |
| `fugu-potions` | 41 | AlchemyCauldronManager / PotionService / PotionSpecialEffects 等 |
| `fugu-lounge` | 24 | BilliardManager / RouletteManager / DartManager / BlackjackManager |
| `fugu-fishing` | 14 | PullMinigameService / FishingListener / LavaFishingService / NaburaService |
| `fugu-gacha` | 7 | CasinoJuice / SlotMachineManager / CrashService / GachaPullService / SlotFx |
| `fugu-rpg` | 5 | HuntHud / AttackEffectListener / HuntBossKit |
| `fugu-player-ux` | 4 | PetCompanionBridge / PetRpgService |
| `fugu-core-plugin` | 2 | CompanionHudPublisher / BossSoulbindGuardListener |
| `fugu-market` | 2 | MarketBroker / MarketBoardManager |
| `fugu-auction` | 1 | AuctionService |
| `fugu-mob-bridge` | 1 | CrazyPackSpawner |

- 共通のアクションバー所有レジストリ／仲裁サービスは存在しない（`ActionBarBroker` 等のクラスなし）。
- 空文字で消している箇所: `fugu-lounge/.../DartManager.java:914`（`shooter.sendActionBar(Component.empty())`）と `fugu-rpg/.../HuntHud.java:46`（`player.sendActionBar(Component.empty())`）。
- 既存テストで `sendActionBar` を参照するファイルは8本（combat 3、lounge 2、raid 3）。観測境界を注入し、正規サービス相当で非空Componentの回数・内容を検査する。テストのために実行時の迂回を足さない。

### 2.2 共有サービス登録の既存パターン
- `fugu-core-api` に純 Java の interface を置き、`fugu-core-plugin` が実装を `Bukkit.getServicesManager().register(..., this, ServicePriority.Highest)` で登録・`unregister` する既存流儀（`CurrencyServiceRegistrar`、`PriceOracleServiceRegistrar` 等）。
- 既存の13送信元のうち、Raid・Potions・Lounge・MobBridgeの `plugin.yml` はFuguCoreを `softdepend` とする。他はCore自身か必須依存。CoreなしでAPIクラスが読み込めるとは仮定しない。任意依存の意味は§4.3で維持する。
- `fugu-core-api` は現在純 Java（Paper 依存なし）。`ActionBarOutbox`（Bukkit 取得ヘルパー）を置くため `fugu-core-api/build.gradle.kts` に `compileOnly(libs.paper.api)` とテスト用 `testImplementation(libs.paper.api)` を追加する（Adventure `Component` を使用）。

### 2.3 `/fugu` コマンド
- `/fugu` は `fugu-core-plugin/.../FuguCorePlugin.java` の `onCommand`（2034 行〜）の switch で処理。
- `plugin.yml` の `fugu` usage は `/fugu | /fugu <balance|hold|capture|release|transfer|holds|reward|asyncreward|mailbox|claim|status|vault|pack|tab>`。
- `actionbar` サブコマンドは未実装 → 追加する。

---

## 3. 全体フロー

```
[既存プラグイン（13モジュール）]
  非空の既存Componentを元の送信時点で渡す（321件、ほか2件は削除）
    → ActionBarOutbox.show(owner, player, component[, ttlMs])
    → 正規FuguCoreと同じ提供世代・対象接続を検査
    → メインスレッドで受理・送信・リース更新を直列化
    → PaperActionBarServiceの単一publisherで送信
    → 失敗・未登録・混在の場合、仲裁APIは何も送らず失敗
  任意依存4モジュールのCore非配置構成のみ:
    → Coreのクラスをロードしない既存one-shot表示境界（仲裁なし）
    → 有効リースやB-270適格性を返さない

[B-270 接続案のみ、実装・承認は別]
  token = acquire("FuguChatAi", player, firstSpinner, ttlMs)
  課題完了、利用不可・所有喪失、独立した表示時間上限で停止
  最大4 tickに1回、有効中のみ非空 renew。falseならチャットのみ
  最大送信頻度は4 tickに1回。リースが有効な間だけ非空 renew、falseならチャットのみ
  自動再取得・リトライで別所有者を上書きしない


```

---

## 4. 契約詳細

### 4.1 `fugu-core-api` 新規パッケージ `dev.fugu.api.actionbar`
- `ActionBarPublisher` は現在接続に対する非空送信を実行し `ACCEPTED`（Paper呼出し正常終了）・`NOT_SENT`（未送信を確定）・`UNKNOWN`（結果不明）を返す。クライアント描画の保証ではない。
- `ActionBarStatus` は所有者の安全な表示名、表示用リースID、残りmsを持つ。状態は `ACTIVE` / `NONE` / `UNAVAILABLE` を区別する。管理表示用IDを操作用トークンとして扱わない。
- `ActionBarService`（interface）:
  ```java
  // 各引数のsessionは現在接続を指す。操作用Tokenは不透明、無効時はOptional.empty。
  Optional<LeaseToken> show(String owner, SessionRef session, Component text, long ttlMs);
  Optional<LeaseToken> acquire(String owner, SessionRef session, Component firstText, long ttlMs);
  boolean renew(SessionRef session, LeaseToken lease, Component text);
  void release(SessionRef session, LeaseToken lease);
  // clear(SessionRef)はCore内部の退出用。status(SessionRef)はACTIVE/NONE/UNAVAILABLEを返す。
  ```
- `ActionBarArbiter` はメインスレッド専用。純ロジックでも同一実行器上に制限し、メイン外同期APIは送らず拒否する。既存の送信元がメイン外なら移行前に台帳化し、現在接続・提供世代に束縛したメインへの受渡しと元の順序を同等に証明する。受付だけでは成功と返さない。順序を保存できなければ着工範囲を再審査する。
  - コンストラクタ: `ActionBarArbiter(ActionBarPublisher publisher, LongSupplier nowMs)`。既定は `System.nanoTime()` の相対経過をms換算し、開始点の壁時計・絶対時刻に依存しない。
  - 接続ごとに1つ。提供インスタンス／enable世代、対象UUIDとログイン世代、発行時の所有元と不透明トークンを束縛し、同じUUIDや連番でも世代をまたいで再利用しない。受取プレイヤーの同一性を省略しない。期限切れはアクセス・定期掃除・退出・無効化で解放。
  - `DEFAULT_DURATION_MS = 2_000`、`MIN_DURATION_MS = 100`、`MAX_DURATION_MS = 15_000`。`show` の `durationMs` は clamp（既定値を渡す overload は Outbox 側）。
  - null、空、可視内容が空白のみと確定したComponentは送らず、既存リースも変えない。単純なプレーン文字列化だけで翻訳・キー・スコア等を空と断定しない。構造を区別し、元のComponentを改変せず渡す。
  - `show` / `acquire`: 非空表示を現在接続へ直列送信し `ACCEPTED` のときのみ新リースを確定する。`acquire` は初回非空表示必須で、無送信の予約は所有を奪わない。別の既存送信元の新規showも後勝ち。
  - `NOT_SENT` では新リースを作らず、まだ現行かつ有効と確認できる旧リースだけを維持する。`UNKNOWN`（送信例外等）では既存所有も保証せず `UNAVAILABLE`、直接送信や自動再試行をしない。新たな明示的な受理、または接続／サービスの初期化でのみ解除。
  - `renew`: 接続・提供世代・トークンが現在の所有と一致し、`now < deadline` で、非空の送信が新たに受理されたときだけ true。成功時は記憶したclamp済みTTLで `now + TTL` に更新（今から最大15秒）。空白・期限ちょうど／超過・古い世代・非受理はfalse。B-270等の絶対表示上限はこの更新では伸ばさない。
  - `release`: 提供世代、現接続、現在のトークンが全て一致するときだけ除去。旧トークンは後勝ちした相手のリースを解除しない。空文字を送らない。
  - `clear`: Coreが対象の**離脱した接続世代**にだけ適用し、遅延した退出通知が再接続側を消さない。disable時は受理停止後に全リースを無効化。空文字を送らない。
  - `status`: サーバー受理情報のみ。期限超過・解放は `NONE`、提供元／送信状態が確認不能なら `UNAVAILABLE`。期限切れや解放でクライアントが同時に消すとは限らず、自然フェードに任せる。
  - `owner`: 承認済みモジュールの表示用識別子のみ。管理出力に送信本文や個人情報を載せない。所有の同一性は文字列ではなく現在の不透明トークンと接続で判定する。
  - 単調時計: 期限判定・残り時間はすべて注入 `nowMs`。壁時計を使わない。
- `ActionBarOutbox`（static、Paper/Bukkit 依存ヘルパー）:
  - `show(String owner, Player player, Component text)` は2,000ms、TTL指定版は100〜15,000msにclampする。API提供元が不成立なら空結果。
  - `acquire(String owner, Player player, Component firstText, long ttlMs)` は初回送信受理時のみ操作用トークン。
  - `renew(Player player, LeaseToken lease, Component text)` はPlayerを対応する現在接続として再検査し、採用できないならfalse。
  - `release(Player player, LeaseToken lease)` は対象の現リースが一致しなければ何もしない。
  - `status(Player player)` はサーバー受理の有効／なし／確認不可を返す。
  - 正規の有効なFuguCoreと、その提供クラス／登録インスタンス／enable世代を照合。優先度だけで別の登録結果を正規とみなさない。未登録・外国提供元・複数不整合・無効化は失敗。
  - 予期する実行例外は呼出元のゲーム処理へ拡散させず、失敗を計測・必要最小限ログ。広いLinkageError握りつぶしで互換を装わない。未登録／異常から直接送信する経路はOutboxには持たない。


### 4.2 `fugu-core-plugin` 配線
- `dev.fugu.paper.actionbar.PaperActionBarService implements ActionBarService`:
  - publisherのみが仲裁構成で実送信する。対象の現Player実体と世代を照合し、期限・所有チェックからPaper送信、リース確定まで同一メインスレッドの順序で処理。未接続は未送信。結果不明なら信頼状態を落とし戻り値も成功にしない。
- `ActionBarServiceRegistrar`: 正規FuguCoreが登録する。`ServicePriority.Highest` は既存流儀だが本人性の根拠にはせず、重複／異常は受理しない。解除するのは登録した当該インスタンスだけ。
- `ActionBarQuitListener`: `PlayerQuitEvent` でその接続世代だけ無効化。join/再joinは別の世代として開始する。
- `FuguCorePlugin`:
  - `onEnable`: リスナー・接続世代・提供元の準備が完了してから正規サービスを公開。開始失敗は閉じたまま。
  - `onDisable`: 受理停止→世代と全リース無効化→自分の正規登録だけ解除→リスナー／予定処理解除。遅延処理を旧世代のまま送信しない。
  - `onCommand`: `case "actionbar"` を追加。`actionbar status [player]` のみ。
    - 権限: `fugu.actionbar.status`（既定 OP）。実行者がプレイヤーなら自分の状態、引数があれば `Bukkit.getPlayerExact` のオンラインプレイヤー状態。オフライン・未存在はメッセージ。
    - 出力（日本語・非ネオン装飾なしのプレーンテキスト）:
      - 有効: `[ActionBar] 仲裁所有者: <owner> / リース: <leaseId> / 残り <ms>ms（有効）`
      - なし: `[ActionBar] 仲裁上の所有なし`。確認不可: `[ActionBar] 仲裁状態を確認できません`。画面の空白や表示の継続はこの出力から断定しない。
      - 引数不正: `使い方: /fugu actionbar status [player]`
    - コンソールからは引数必須。
  - `plugin.yml`: `fugu` の usage に `actionbar` を追加、`permissions` に `fugu.actionbar.status`（default: op）追加。
  - 移行: `fugu-core-plugin` 自身の 2 箇所（`CompanionHudPublisher`, `BossSoulbindGuardListener`）を `ActionBarOutbox.show("FuguCore", ...)` へ置換。

### 4.3 既存 13 モジュールの移行ルール
- 元の受け手・Component・スレッドと順序を確認し、321件を `show` に移行する。型・既存の装飾・翻訳を変更しない。Core任意依存の4モジュールだけは下記の互換境界を経由。
- `<PluginOwner>`: `FuguCombat`, `FuguCooking`, `FuguRaid`, `FuguPotions`, `FuguLounge`, `FuguFishing`, `FuguGacha`, `FuguRpg`, `FuguPlayerUx`, `FuguCore`, `FuguMarket`, `FuguAuction`, `FuguMobBridge`。
- 受信変数名が `player` 以外（`p`, `target`, `ally`, `actor`, `owner`, `shooter` 等）でも同じく置換。
- 空文字送信の 2 箇所（`DartManager.java:914`、`HuntHud.java:46`）は該当行を**削除**（送信しない＝自然フェード）。周辺の状態管理（`flashUntil.remove` 等）は維持。
- 既存の文言・順序・回数・タイミングは承認済み正常構成で維持（空送信2件を除く）。リース既定2秒は仲裁状態の寿命であり、バニラの画面表示時間と同一とは仮定しない。
- Raid/Potions/Lounge/MobBridgeのCore非配置構成だけ、Core APIにリンクしない入口から元の非空one-shotを各モジュール1境界で維持。Core有無の分岐までAPI型を参照せず、仲裁側は遅延ロード。Core配置済みで停止中・未登録・旧版・異常なら互換側に落とさず失敗。lease API・所有報告は互換側に設けない。設定や配備で未確認の縮退は承認せず、二構成を別々に検証する。
- 仲裁構成の直接送信はCoreのPaper publisherのみ。互換境界以外は直接送信、メソッド参照、同義API・パケット／ラッパーも棚卸し。grepの件数だけで実環境の排他性を証明しない。

### 4.4 B-270 への接続（本バッチ範囲外）
- B-272の文書返却では有効化しない。実対象と同じ承認済み構成についてロード済みプラグイン・拡張とJAR/SHA、正規提供元、全送信経路（外部／バニラ・別パケット経路を含む）の排他性を証明し、異常・互換経路がないときに限り、B-270正本を改訂・別監査・別承認する。不明や変更時はチャットのみ。B-270の絶対表示上限・4 tick間隔・無空文字を上書きせず、所有喪失で再取得しない。
- 本バッチでは `fugu-chat-ai` は作成しない。

---

## 5. 変更ファイル（想定）

```text
settings.gradle.kts（変更なし・新設モジュールなし）
fugu-core-api/build.gradle.kts（compileOnly/testImplementation paper.api 追加）
fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarPublisher.java
fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarStatus.java
fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarService.java
fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarArbiter.java
fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarOutbox.java
fugu-core-api/src/test/java/dev/fugu/api/actionbar/ActionBarArbiterTest.java
fugu-core-api/src/test/java/dev/fugu/api/actionbar/ActionBarOutboxTest.java
fugu-core-plugin/src/main/java/dev/fugu/paper/actionbar/PaperActionBarService.java
fugu-core-plugin/src/main/java/dev/fugu/paper/actionbar/ActionBarServiceRegistrar.java
fugu-core-plugin/src/main/java/dev/fugu/paper/actionbar/ActionBarQuitListener.java
fugu-core-plugin/src/main/java/dev/fugu/paper/FuguCorePlugin.java（追記: 登録/解除・case "actionbar"）
fugu-core-plugin/src/main/resources/plugin.yml（usage・permission 追加）
fugu-core-plugin/src/test/java/...（新規テスト: 管理コマンド・登録）
fugu-combat/...（56 ファイル・91 箇所置換）
fugu-cooking/...（17 ファイル・89 箇所置換）
fugu-raid/...（14 ファイル・42 箇所置換）
fugu-potions/...（7 ファイル・41 箇所置換）
fugu-lounge/...（4 ファイル・24 箇所置換＋DartManager 空送信削除）
fugu-fishing/...（6 ファイル・14 箇所置換）
fugu-gacha/...（5 ファイル・7 箇所置換）
fugu-rpg/...（3 ファイル・5 箇所置換＋HuntHud 空送信削除）
fugu-player-ux/...（2 ファイル・4 箇所置換）
fugu-core-plugin/...（2 ファイル・2 箇所置換）
fugu-market/...（2 ファイル・2 箇所置換）
fugu-auction/...（1 ファイル・1 箇所置換）
fugu-mob-bridge/...（1 ファイル・1 箇所置換）
distribution/live-test/scenarios/b272-actionbar-arbiter.mjs（新規）
distribution/live-test/overlays/b272-actionbar-arbiter.yml（新規・必要時）
docs/audits/...（検証記録・パトロール）
# 追加する任意依存4モジュールの各1互換境界・テスト、APIのToken/SessionRef等の正確なパスは着工前台帳で承認。上記は候補であり新規ファイルを無条件には許可しない。
```

---

## 6. レーン分割（ファイル非重複）

| レーン | 所有 | 内容 |
|---|---|---|
| L0 コア | `fugu-core-api`, `fugu-core-plugin`（`FuguCorePlugin`, `plugin.yml`, `actionbar/*` 含む） | 仲裁 API・Arbiter・Outbox・Paper 実装・登録/解除・退出 listener・`/fugu actionbar status`・自身の 2 箇所移行・テスト |
| L1 移行 A | `fugu-combat` | 91 箇所置換・既存テスト回帰 |
| L2 移行 B | `fugu-cooking` | 89 箇所置換・既存テスト回帰 |
| L3 移行 C | `fugu-raid`, `fugu-rpg` | 42＋5 箇所置換（`HuntHud` 空送信削除含む）・既存テスト回帰 |
| L4 移行 D | `fugu-potions`, `fugu-lounge` | 41＋24 箇所置換（`DartManager` 空送信削除含む）・既存テスト回帰 |
| L5 移行 E | `fugu-fishing`, `fugu-gacha`, `fugu-player-ux`, `fugu-market`, `fugu-auction`, `fugu-mob-bridge` | 14＋7＋4＋2＋1＋1 箇所置換・既存テスト回帰 |
| L6 検証 | `distribution/live-test` | `b272-actionbar-arbiter` シナリオ・overlay |

- L0の契約と正確なファイル台帳を承認後に固定し、L0が先行してL1〜L5が使用。L6も別の検証承認前にライブ枠を動かさない。
- L0 が `ActionBarOutbox` を提供してから L1〜L5 がビルド可能になるため、実装は L0 → L1〜L5。テスト実行は各レーンが自モジュールのみ実行し、最終統合テストは指揮官が全モジュールを実行。

---

## 7. 検証計画

### 7.1 単体・ビルド
- `:fugu-core-api:test`（新規 `ActionBarArbiterTest`・`ActionBarOutboxTest`）。
  - 非空の初回受理でのみ所有成立、後勝ち、期限境界・期限更新・clamp、空のshow/renew無送信、古いrelease無効、別プレイヤー独立、単調時計、期限切れ整理。offline/NOT_SENT/例外UNKNOWN・世代違い・再接続/disable・メイン外・遅延順序・別provider・重複providerを網羅。文字列化では落ちる可視Componentも確認。
- `:fugu-core-plugin:test`（`PaperActionBarService` の publisher 委譲、管理コマンドの権限・出力・オンライン/オフライン、退出 listener の clear、Registrar の登録/解除）。
- 移行 13 モジュールの既存単体テスト全実行（`fugu-combat`, `fugu-cooking`, `fugu-raid`, `fugu-potions`, `fugu-lounge`, `fugu-fishing`, `fugu-gacha`, `fugu-rpg`, `fugu-player-ux`, `fugu-core-plugin`, `fugu-market`, `fugu-auction`, `fugu-mob-bridge`）＋ `fugu-core-api`。結果を `docs/audits/2026-12-19-B-272-unit-test.log` に保存。
- FuguCore.jarの単一APIクラス同一性、依存元のcompileOnly、移行JARに複製がないことを確認。core-api.jarはCoreに梱包するビルド入力で、単独プラグイン配備しない。Core非配置で任意依存4本がロードでき、正規Core構成では同一世代の仲裁のみ、旧／停止／未登録では直送なし。固定HEAD台帳の323=321＋2、実配備候補の同義経路も確認。

### 7.2 独立パトロール 4 体（ember-patrol×3＋Savant×1・並列）
- A: `ActionBarArbiter`/`ActionBarService`/`ActionBarOutbox`（競合・期限・空文字・フォールバック）
- B: `fugu-core-plugin` 配線・`/fugu actionbar status`・退出 listener・`plugin.yml`
- C: 移行グループ A（`fugu-combat`, `fugu-cooking`, `fugu-raid`）の置換漏れ・空文字・既存テスト影響
- D: 移行グループ B（`fugu-potions`, `fugu-lounge`, `fugu-fishing`, `fugu-gacha`, `fugu-rpg`, `fugu-player-ux`, `fugu-market`, `fugu-auction`, `fugu-mob-bridge`）＋検証シナリオ
- P0/P1 全修正 → 再パトロール → 全員 `P0=0/P1=0`。

### 7.3 2-Bot ライブ検証（`b272-actionbar-arbiter`・`slot-2` 優先・予約キュー・2 回連続 PASS）
- 専用シナリオは予約・対象枠／実行／復元の個別承認後のみ実施。非本番・許可済み検証Botだけ。データ・設定・成果物・権限の変更可能範囲の事前目録を作る。
  - 同一受け手Botに、周期リフレッシュを排した既存相当の1回送信A/Bを、異なる所有者・無害な別文言で順次起動する。2人目は混線しない対照。現セッション・単調時刻・受理順・送信記録を合わせる。
  - A有効→Bへ後勝ちを管理出力で確認。旧Aのrenew/releaseはBを変えず送信0、正規のB renewのみ受理。空文字0、二人目に出ないことを送信記録で確認。
  - 取消、再接続、提供元切替・停止、同一ID相当の古い処理、寿命境界は隔離ケースに分離。送信をスキップしたとき成功にせず、既存表示を確認不能と区別。
  - 最終に受理された送信の期限を基準に仲裁上の所有なしを確認（固定sleepだけで判定しない）。同じ相手の実画面は別採取し、後勝ち順と自然フェードを確認する。
  - 権限なしの本人／他人照会拒否、権限付き自身と指定対象、コンソールの引数必須、オフライン・未存在を確認。実人OPや本番権限は変更しない。
  - 既存回帰シナリオ 1 本（例: `b245b-life-slice3`）を 2 回連続 PASS。
- 許可した変更範囲を当初の存在・不在も含めて復元し、元のSHA-256・権限・スロット状態を確認。新規一時ファイルは不在に戻す。差異・範囲超出・復元未確認はFAIL/保留。

### 7.4 実クライアント OpenGL（既存代表シナリオ回帰・2 回連続 PASS）
- `cooking-ui -RequireCompanion` 等の既存代表シナリオで、アクションバー表示・料理/ポーション等の画面回帰を 2 回連続 PASS（`fuguErrors=0`、Companion ゲート検証）。
- 管理出力のスクショはサーバー証跡のみ。専用の受け手の画面（連続フレーム／録画）でA→B、旧A再送なし、ネイティブの残留・自然フェードを送信記録と照合し、既存代表回帰とは別判定。
- スクショ証跡を `docs/audits/2026-12-19-B-272-evidence-shots/` に保存。独立 Visual QA PASS（P0=0/P1=0）。

### 7.5 完了条件
- 単体・ビルド全 PASS（移行 13 モジュール＋core-api）。
- 独立パトロール 4 体＋再パトロール全員 `P0=0/P1=0`。
- ライブ `b272-actionbar-arbiter` 2 回連続 PASS＋既存回帰 2 回連続 PASS。
- 実クライアント回帰 2 回連続 PASS＋スクショ証跡＋Visual QA PASS。
- 検証記録を保存。計画書CLOSED化・main統合・B-270の再監査／着工は別承認。
- 本番・`pins.json`・秘密・人 OP 名・他レーン計画書非接触。

---

## 8. 他レーンとの重複・前提

- 2026-12-19 時点の稼働レーンとの重複（`fugu-coord.ps1 lane-register` の競合検知）:
  - `feat/b257-raid-boundary-protection`: `fugu-combat`, `fugu-potions`, `fugu-fishing`, `fugu-rpg`, `fugu-player-ux`, `fugu-auction`, `fugu-mob-bridge`
  - `feat/b251-refining-unlock`: `fugu-core-api`, `fugu-core-plugin`, `fugu-cooking`, `fugu-potions`, `fugu-rpg`
  - `feat/b245b-life-slice4-fishing`: `fugu-fishing`
  - その他 `distribution` / `docs` は多数レーンと重複
- 許可済みの個別ファイル／APIと最新親HEAD・他レーン差分・所有者を着工前に台帳化。衝突は順序調整または保留、最新統合候補を再棚卸し・再検証。未移行JAR／Core単体の混在を所有証明として有効化しない。
- この文書返却は着工、隔離実機／クライアント検証、統合、CLOSED、本番のどれも承認しない。B-270は承認済み実相当環境の検証・B-270再監査・別承認が終わるまで着工保留。
