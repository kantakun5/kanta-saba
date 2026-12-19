# B-272 設計メモ: アクションバー仲裁基盤（共有所有確認）

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: 実装前設計（Dot 監査提出前）
- 関連: [B-270-CHAT-AI-ASSISTANT.md](../batches/B-270-CHAT-AI-ASSISTANT.md)（仲裁完了まで着工保留）／[B-270 設計](2026-12-19-B-270-chat-ai-design.md)／[B-270 追加設計](2026-12-19-B-270-chat-ai-additional-design.md)
- 目的: Dot 監査が B-270 に要求した「アクションバーの実所有を確認できる承認済み環境」を作る。現行 13 モジュールが各自 `Player#sendActionBar` を直接呼び共有の所有レジストリが無いため、全送信を単一の仲裁サービス経由へ移行し、プレイヤーごとの現在の所有者・リース・期限をサーバーが確認できるようにする。

---

## 1. ユーザー確定仕様（2026-12-19 質問ツール回答）

| # | 項目 | 確定内容 |
|---:|---|---|
| 1 | リース時間 | **既定 2 秒・最大 15 秒**（clamp 100ms..15,000ms）。期限切れは自然フェード（空文字送信なし） |
| 2 | 割り込み | **後勝ち**（新しい表示が現在の所有者を置き換える。現行の上書き挙動を維持）。所有を失った側は `renew` が false |
| 3 | 空文字送信 | **送らない**。仲裁が空文字・空白のみを無視する（`DartManager`・`HuntHud` の `sendActionBar(Component.empty())` は削除し、自然フェードに任せる） |
| 4 | 管理コマンド | **追加**: `/fugu actionbar status [player]`（OP 権限 `fugu.actionbar.status` 既定 OP）。現在の所有者・リース ID・残り時間・有効/期限切れを表示 |

---

## 2. 現行コード調査

### 2.1 直接送信の規模（`src/main/java` の `sendActionBar(` 呼び出し）
合計 **323 箇所 / 13 モジュール**:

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
- 既存テストで `sendActionBar` を参照するファイル: 8 本（`fugu-combat` 3、`fugu-lounge` 2、`fugu-raid` 3）。JUnit では FuguCore が起動せず Services 未登録のため、**フォールバック（直接送信）** で既存アサーションを維持できる設計にする。

### 2.2 共有サービス登録の既存パターン
- `fugu-core-api` に純 Java の interface を置き、`fugu-core-plugin` が実装を `Bukkit.getServicesManager().register(..., this, ServicePriority.Highest)` で登録・`unregister` する既存流儀（`CurrencyServiceRegistrar`、`PriceOracleServiceRegistrar` 等）。
- 全 13 モジュールが既に `dev.fugu.api.*`（`fugu-core-api`）を import し、`FuguCore` に depend/softdepend している。`build.gradle.kts` の `compileOnly(project(":fugu-core-api"))` は既に存在（`fugu-core-plugin` は `implementation`）。
- `fugu-core-api` は現在純 Java（Paper 依存なし）。`ActionBarOutbox`（Bukkit 取得ヘルパー）を置くため `fugu-core-api/build.gradle.kts` に `compileOnly(libs.paper.api)` とテスト用 `testImplementation(libs.paper.api)` を追加する（Adventure `Component` を使用）。

### 2.3 `/fugu` コマンド
- `/fugu` は `fugu-core-plugin/.../FuguCorePlugin.java` の `onCommand`（2034 行〜）の switch で処理。
- `plugin.yml` の `fugu` usage は `/fugu | /fugu <balance|hold|capture|release|transfer|holds|reward|asyncreward|mailbox|claim|status|vault|pack|tab>`。
- `actionbar` サブコマンドは未実装 → 追加する。

---

## 3. 全体フロー

```
[既存プラグイン（13 モジュール）]
  player.sendActionBar(text)
    → ActionBarOutbox.show("FuguCombat", player, text)   // 既定 2,000ms
    → ActionBarOutbox.show(owner, player, text, durationMs)
    → ActionBarOutbox.acquire(owner, player, ttlMs) / renew(player, leaseId, text) / release(leaseId)
        │
        ├─ Bukkit Services に ActionBarService 登録あり
        │    → PaperActionBarService（FuguCore）
        │        → ActionBarArbiter（所有・リース・期限・空文字拒否・後勝ち・単調時計）
        │        → 採用時のみ Bukkit.getPlayer(uuid).sendActionBar(component)（メインスレッド）
        │
        └─ Services 未登録（JUnit・起動順フォールバック）
             → 非空なら player.sendActionBar(component) に直接フォールバック

[FuguChatAi（B-270・仲裁完了後）]
  lease = ActionBarOutbox.acquire("FuguChatAi", player, 15_000)
  4 tick ごとに ActionBarOutbox.renew(player, lease, spinner)
    → 他機能の show で所有を失っていたら false（送信しない）→ チャットのみへフォールバック
  完了時: ActionBarOutbox.release(lease)（空文字は送らない）
```

---

## 4. 契約詳細

### 4.1 `fugu-core-api` 新規パッケージ `dev.fugu.api.actionbar`
- `ActionBarPublisher`（functional interface）: `void publish(UUID playerId, Component text)`。空文字は呼ばない契約。
- `ActionBarStatus`（record）: `String owner, long leaseId, long expiresAtMs, long remainingMs, boolean active`。
- `ActionBarService`（interface）:
  ```java
  long show(String owner, UUID playerId, Component text, long durationMs);
  long acquire(String owner, UUID playerId, long ttlMs);
  boolean renew(long leaseId, Component text);
  void release(long leaseId);
  void clear(UUID playerId);
  Optional<ActionBarStatus> status(UUID playerId);
  ```
- `ActionBarArbiter implements ActionBarService`（純ロジック・スレッド安全・単調時計注入）:
  - コンストラクタ: `ActionBarArbiter(ActionBarPublisher publisher, LongSupplier nowMs)`（既定時計 `System.nanoTime()/1_000_000L`）。
  - 状態: `Map<UUID, Lease>`（`leaseId, owner, text, expiresAtMs`）＋ `AtomicLong seq`（1 始まり、0 は無効）。
  - `DEFAULT_DURATION_MS = 2_000`、`MIN_DURATION_MS = 100`、`MAX_DURATION_MS = 15_000`。`show` の `durationMs` は clamp（既定値を渡す overload は Outbox 側）。
  - 空テキスト判定: `text == null || text.equals(Component.empty()) || PlainTextComponentSerializer.plainText().serialize(text).isBlank()` → **無視**（送信しない・既存リースを変更しない・`show` は 0 を返す）。
  - `show`: 空でなければ既存リースを置換（**後勝ち**）し、新リースを保存して publisher で即送信。返り値は新 leaseId。
  - `acquire`: 空テキストなし。既存リースを置換して新リースを保存、**送信しない**（`renew` で表示）。返り値は新 leaseId。
  - `renew(leaseId, text)`: 現在の有効リース（期限内かつ同一 leaseId）がなければ false（期限切れリースは除去）。有効なら、`text` が空なら送信せず true（所有維持）、非空なら publisher で送信して true。他機能に置換済みなら false。
  - `release(leaseId)`: 現在のリースと一致するなら除去（送信しない）。不一致は無視。
  - `clear(playerId)`: リース除去（送信しない）。退出・無効化時。
  - `status(playerId)`: 期限内の有効リースがあれば `ActionBarStatus(owner, leaseId, expiresAtMs, remainingMs, true)`、期限切れは除去して `Optional.empty()`。無効リースの status はない。
  - `owner`: null/空白は `"unknown"`、32 文字超は切り詰め（表示・照合用の安全化）。
  - 単調時計: 期限判定・残り時間はすべて注入 `nowMs`。壁時計を使わない。
- `ActionBarOutbox`（static、Paper/Bukkit 依存ヘルパー）:
  - `show(String owner, Player player, Component text)` → 2,000ms。
  - `show(String owner, Player player, Component text, long durationMs)`。
  - `acquire(String owner, Player player, long ttlMs)` → leaseId（Services 未登録時は 0）。
  - `renew(Player player, long leaseId, Component text)` → Services 登録時は `service.renew(leaseId, text)`、未登録時は非空なら `player.sendActionBar(text)` して true（フォールバック）。
  - `release(Player player, long leaseId)`。
  - `status(Player player)` → `Optional<ActionBarStatus>`（未登録時は empty）。
  - Services 取得: `Bukkit.getServicesManager().getRegistration(ActionBarService.class)`、登録があれば `service`。`player == null` は無視。text が空ならフォールバックでも送信しない。
  - === 例外は呼び出し元へ波及させない（仲裁不能時はフォールバック送信または何もしない）。==

### 4.2 `fugu-core-plugin` 配線
- `dev.fugu.paper.actionbar.PaperActionBarService implements ActionBarService`:
  - `ActionBarArbiter` を内包。publisher は `(uuid, component) -> { Player p = Bukkit.getPlayer(uuid); if (p != null) p.sendActionBar(component); }`（メインスレッド前提）。
- `ActionBarServiceRegistrar`（`CurrencyServiceRegistrar` に倣う）: `register(plugin, service)`（`ServicePriority.Highest`）／`unregister(plugin, service)`。
- `ActionBarQuitListener`: `PlayerQuitEvent`（MONITOR・非キャンセル不要）で `clear(player.getUniqueId())`。
- `FuguCorePlugin`:
  - `onEnable`: service 生成 → `ActionBarServiceRegistrar.register` → listener 登録。
  - `onDisable`: `ActionBarServiceRegistrar.unregister` → listener 解除。
  - `onCommand`: `case "actionbar"` を追加。`actionbar status [player]` のみ。
    - 権限: `fugu.actionbar.status`（既定 OP）。実行者がプレイヤーなら自分の状態、引数があれば `Bukkit.getPlayerExact` のオンラインプレイヤー状態。オフライン・未存在はメッセージ。
    - 出力（日本語・非ネオン装飾なしのプレーンテキスト）:
      - 有効: `[ActionBar] 所有者: <owner> / リース: <leaseId> / 残り <ms>ms（有効）`
      - なし: `[ActionBar] 現在のアクションバー表示はありません（所有なし）`
      - 引数不正: `使い方: /fugu actionbar status [player]`
    - コンソールからは引数必須。
  - `plugin.yml`: `fugu` の usage に `actionbar` を追加、`permissions` に `fugu.actionbar.status`（default: op）追加。
  - 移行: `fugu-core-plugin` 自身の 2 箇所（`CompanionHudPublisher`, `BossSoulbindGuardListener`）を `ActionBarOutbox.show("FuguCore", ...)` へ置換。

### 4.3 既存 13 モジュールの移行ルール
- 各 `player.sendActionBar(expr)` を `ActionBarOutbox.show("<PluginOwner>", player, expr)` へ置換し、`import dev.fugu.api.actionbar.ActionBarOutbox;` を追加。
- `<PluginOwner>`: `FuguCombat`, `FuguCooking`, `FuguRaid`, `FuguPotions`, `FuguLounge`, `FuguFishing`, `FuguGacha`, `FuguRpg`, `FuguPlayerUx`, `FuguCore`, `FuguMarket`, `FuguAuction`, `FuguMobBridge`。
- 受信変数名が `player` 以外（`p`, `target`, `ally`, `actor`, `owner`, `shooter` 等）でも同じく置換。
- 空文字送信の 2 箇所（`DartManager.java:914`、`HuntHud.java:46`）は該当行を**削除**（送信しない＝自然フェード）。周辺の状態管理（`flashUntil.remove` 等）は維持。
- 既存の表示文言・呼び出し回数・タイミングは変更しない。単発表示の既定リース 2 秒はバニラのアクションバー表示と同等で、送信内容は同一。
- `sendActionBar` の直接呼び出しを残さない（`fugu-chat-ai` 等の将来モジュールは除く。移行完了後は `sendActionBar(` の利用を `ActionBarOutbox` のみに限定する）。

### 4.4 B-270 への接続（本バッチ範囲外）
- B-272 完了後、B-270 の計画書に「仲裁基盤（`ActionBarOutbox`/`ActionBarService`）で所有確認が可能。FuguChatAi は `acquire`/`renew`/`release` を使い、所有喪失時はチャットのみへフォールバック」を反映して再監査・着工する。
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

- L0 の API/クラスシグネチャを設計メモ §4.1 で固定してから L0〜L5 を並列実装（各実装係は所有モジュール以外を編集しない）。
- L0 が `ActionBarOutbox` を提供してから L1〜L5 がビルド可能になるため、実装は L0 → L1〜L5。テスト実行は各レーンが自モジュールのみ実行し、最終統合テストは指揮官が全モジュールを実行。

---

## 7. 検証計画

### 7.1 単体・ビルド
- `:fugu-core-api:test`（新規 `ActionBarArbiterTest`・`ActionBarOutboxTest`）。
  - 空文字・空白のみの show で送信なし・既存リース維持・leaseId=0、後勝ち（旧 leaseId の renew が false）、acquire→renew 成功、他機能 show 後の renew false、期限ちょうど/超過（2 秒既定・15 秒 clamp）、release で空送信なし、clear、複数プレイヤー独立、owner 正規化、単調時計注入、status の残り時間。
- `:fugu-core-plugin:test`（`PaperActionBarService` の publisher 委譲、管理コマンドの権限・出力・オンライン/オフライン、退出 listener の clear、Registrar の登録/解除）。
- 移行 13 モジュールの既存単体テスト全実行（`fugu-combat`, `fugu-cooking`, `fugu-raid`, `fugu-potions`, `fugu-lounge`, `fugu-fishing`, `fugu-gacha`, `fugu-rpg`, `fugu-player-ux`, `fugu-core-plugin`, `fugu-market`, `fugu-auction`, `fugu-mob-bridge`）＋ `fugu-core-api`。結果を `docs/audits/2026-12-19-B-272-unit-test.log` に保存。
- ビルド JAR に `dev/fugu/api/actionbar/*` が同梱（`fugu-core-api`・`fugu-core-plugin`）、移行プラグインに `ActionBarOutbox` の重複クラスが同梱されないこと（`compileOnly`）。

### 7.2 独立パトロール 4 体（ember-patrol×3＋Savant×1・並列）
- A: `ActionBarArbiter`/`ActionBarService`/`ActionBarOutbox`（競合・期限・空文字・フォールバック）
- B: `fugu-core-plugin` 配線・`/fugu actionbar status`・退出 listener・`plugin.yml`
- C: 移行グループ A（`fugu-combat`, `fugu-cooking`, `fugu-raid`）の置換漏れ・空文字・既存テスト影響
- D: 移行グループ B（`fugu-potions`, `fugu-lounge`, `fugu-fishing`, `fugu-gacha`, `fugu-rpg`, `fugu-player-ux`, `fugu-market`, `fugu-auction`, `fugu-mob-bridge`）＋検証シナリオ
- P0/P1 全修正 → 再パトロール → 全員 `P0=0/P1=0`。

### 7.3 2-Bot ライブ検証（`b272-actionbar-arbiter`・`slot-2` 優先・予約キュー・2 回連続 PASS）
- 新規シナリオ `b272-actionbar-arbiter`:
  - 既存のアクションバー発火操作（候補: ポーション効果・料理・ルーレット・コンバットモード等、実装時に最小手順を確定）でアクションバーを表示させる。
  - Bot から `/fugu actionbar status <bot>` を実行し、`所有者: Fugu<X>` と残り時間（ms）を確認。
  - 別機能のアクションバー発火で所有者が切り替わる（後勝ち）ことを確認。
  - 2 秒以上待って `/fugu actionbar status` が「現在のアクションバー表示はありません（所有なし）」になることを確認。
  - 権限なしプレイヤー（必要なら `deop` 相当のテスト設定）で `fugu.actionbar.status` が拒否されることを確認。
  - 既存回帰シナリオ 1 本（例: `b245b-life-slice3`）を 2 回連続 PASS。
- 検証後 `slot-2` は SHA-256 完全復元。

### 7.4 実クライアント OpenGL（既存代表シナリオ回帰・2 回連続 PASS）
- `cooking-ui -RequireCompanion` 等の既存代表シナリオで、アクションバー表示・料理/ポーション等の画面回帰を 2 回連続 PASS（`fuguErrors=0`、Companion ゲート検証）。
- `/fugu actionbar status` のチャット出力をスクリーンショット保存。
- スクショ証跡を `docs/audits/2026-12-19-B-272-evidence-shots/` に保存。独立 Visual QA PASS（P0=0/P1=0）。

### 7.5 完了条件
- 単体・ビルド全 PASS（移行 13 モジュール＋core-api）。
- 独立パトロール 4 体＋再パトロール全員 `P0=0/P1=0`。
- ライブ `b272-actionbar-arbiter` 2 回連続 PASS＋既存回帰 2 回連続 PASS。
- 実クライアント回帰 2 回連続 PASS＋スクショ証跡＋Visual QA PASS。
- `docs/audits/2026-12-19-B-272-verification.md` 保存、計画書 CLOSED 化は別承認。
- 本番・`pins.json`・秘密・人 OP 名・他レーン計画書非接触。

---

## 8. 他レーンとの重複・前提

- 2026-12-19 時点の稼働レーンとの重複（`fugu-coord.ps1 lane-register` の競合検知）:
  - `feat/b257-raid-boundary-protection`: `fugu-combat`, `fugu-potions`, `fugu-fishing`, `fugu-rpg`, `fugu-player-ux`, `fugu-auction`, `fugu-mob-bridge`
  - `feat/b251-refining-unlock`: `fugu-core-api`, `fugu-core-plugin`, `fugu-cooking`, `fugu-potions`, `fugu-rpg`
  - `feat/b245b-life-slice4-fishing`: `fugu-fishing`
  - その他 `distribution` / `docs` は多数レーンと重複
- 本バッチは他レーンと広く重複するため、着手時に重複レーンの完了・マージ状況を再確認し、作業順を調整する。調整不能な場合はモジュール単位で順次着手・マージする（衝突の押し切りは禁止）。
- 前提: B-270 は本バッチ完了（仲裁基盤の利用可能化）まで着工しない。
