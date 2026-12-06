# B-138 独立パトロール監査レポート（Round 1）

- **監査対象**: バッチ B-138（送金 UI `/pay`・全コマンド UI 完結化・OP 専用メニュー統合・権限/UI 不具合修正）
- **監査担当**: 独立レビュアー（Gemini 4 Neon / Read-Only Patrol Round 1）
- **監査日**: 2026-12-03
- **対象ワークツリー**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`

---

## 1. 総合判定

| 項目 | 結果 |
|---|---|
| **判定** | **NO-GO**（P0=0 / P1=0 / P2=0 未達） |
| **P0（重大・即時停止）** | **0 件** |
| **P1（高・出荷阻害）** | **2 件** |
| **P2（中・要修正）** | **3 件** |
| **P3（低・参考/堅牢化）** | **1 件** |

### 判定理由サマリー
非 OP への OP メニュー非露出（`HubChannelHandler` / `HubGui` / `HubGuiListener` / `MenuCommand`）、全 21 OP パネルの権限分離（マルチ権限含む）、`PayService` の送金二重送信防止・冪等キー・レイドワールド拒否、`HubWireCodec` ↔ `HubProtocolClient` のプロトコル対称性、全 51 `keepOpen=true` 項目のプロバイダ網羅、`performCommand` インジェクション不在、および Gradle テスト（2089 件 / failures=0）・Client GameTest（9 枚 PNG 生成）は高い完成度で実装されていた。

一方で、**実運用 Paper サーバー上で 100% 発火する非メインスレッドからの Bukkit API 呼び出し**が 2 箇所（`CoreHubPanelProvider` の `fugu_pay` 確認・送金コールバック、`MediaHubPanelProvider` の `op_media` セッション発行コールバックおよび入口）に存在し（P1×2）、さらにヘッダー `dayRect` のインライン未対応、`JukeboxCommand`/`RaidCommand`/`SoundboardCommand` の OP タブ補完漏洩（他プレイヤーの進行中ジョブ ID 露出含む）、および 3 つの OP パネルにおける 2 段階確認の入力値未固定（TOCTOU）が残っているため（P2×3）、**NO-GO** と判定する。

---

## 2. 指摘事項一覧

### [P1-1] `CoreHubPanelProvider` (`fugu_pay`) の非同期コールバックから Bukkit API・可変ドラフト状態へ直接アクセス

- **箇所**:
  - `fugu-core-plugin/src/main/java/dev/fugu/paper/hub/CoreHubPanelProvider.java:533-562`（`inspectPayAsync`）
  - `fugu-core-plugin/src/main/java/dev/fugu/paper/hub/CoreHubPanelProvider.java:723-737`（`handlePayToConfirm`）
  - `fugu-core-plugin/src/main/java/dev/fugu/paper/hub/CoreHubPanelProvider.java:755-768`（`handlePayConfirmSend`）
  - `fugu-core-plugin/src/main/java/dev/fugu/paper/hub/CoreHubPanelProvider.java:2326-2332`（`BukkitRuntime.isInRaidWorld`）
  - `fugu-core-plugin/src/main/java/dev/fugu/paper/pay/PayService.java:263, 481-498, 607-617, 630`
- **再現経路**:
  1. プレイヤーが Companion `/menu` の `fugu_pay` パネルで「確認へ進む」または「送金を実行」を押下する。
  2. `handlePayToConfirm` は `payService.getBalanceMinorAsync(playerId)`（Bukkit async scheduler スレッドで完了: `PayService.java:263, 630`）の `.thenCompose(...)` 内で直接 `inspectPayAsync(...)` を呼び出す。
  3. `handlePayConfirmSend` は `payService.transferAsync(...)`（`ForkJoinPool.commonPool()` で完了: `PayService.java:481-498`）の `.thenCompose(...)` 内で直接 `inspectPayAsync(...)` を呼び出す。
  4. `inspectPayAsync` (`:540-544`) はメインスレッドへ復帰せず、そのまま `payService.listOnlineTargets(playerId)`（`Bukkit.getOnlinePlayers()` 走査: `PayService.java:609`）、`runtime.isInRaidWorld(playerId)`（`Bukkit.getPlayer(playerId)` + `player.getWorld().getName()`）、および非同期スレッドとメインスレッドで共有される `PayDraft` の可変フィールド（`draft.candidates`, `draft.confirming`）を直接読み書きする。
- **影響**:
  - Companion UI からの送金操作（確認・実行）の**毎回 100%** で Paper 非メインスレッドから Bukkit API 呼び出しとデータ競合が発生する。実サーバー上で `ConcurrentModificationException`・スレッド安全性例外・ドラフト破損を引き起こす。
- **修正方針**:
  - `inspectPayAsync` 内（または `handlePayToConfirm` / `handlePayConfirmSend` の `.thenCompose` 入口）で `runOnMainFuture(...)` を経由してメインスレッドへ戻してから `PayDraft` 更新、`listOnlineTargets`、`isInRaidWorld` を実行する。`payDrafts` の操作もすべてメインスレッドに集約する。

---

### [P1-2] `MediaHubPanelProvider` (`op_media` / `media_status`) の非メインスレッドからの Bukkit 権限再検証呼び出し

- **箇所**:
  - `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/MediaHubPanelProvider.java:156-178`（`inspect`, `act`）
  - `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/MediaHubPanelProvider.java:421-423`（`issueUploadSession`）
  - `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/MediaHubPanelProvider.java:449-470`（`fetchAndRenderOp`）
  - `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/MediaHubPanelProvider.java:826-858`（`bukkitAccess`, `bukkitOpAccess`, `bukkitHasSessionPerm`）
- **再現経路**:
  1. OP プレイヤーが `op_media` パネルで「アップロードセッション発行」を確認・実行する。
  2. `issueUploadSession` (`:421-423`) は `client.issueTokenAsync(...)`（HTTP 非同期スレッド）完了後の `.thenCompose(...)` 内でメインスレッドに戻さず `fetchAndRenderOp(...)` を呼び出す。
  3. `fetchAndRenderOp` (`:454, :470`) は非同期スレッド上で直接 `gateOpView(request)`（`Bukkit.getPlayer`, `player.isOnline()`, `player.hasPermission`）および `sessionPermCheck.apply(request.playerId())`（`Bukkit.getPlayer`, `player.isOnline()`, `player.hasPermission`, `player.isOp()`）を呼び出す。
  4. さらに他の 20 個の OP パネルプロバイダとは異なり、`inspect()` / `act()` の入口自体にも `runOnMain` ディスパッチが存在しない。
- **影響**:
  - `op_media` のセッション発行時に毎回 HTTP 非同期スレッドから Bukkit オンライン/権限 API が直接呼ばれる。また `HubPanelProvider` 契約上、別スレッドから `inspect`/`act` が呼ばれた際にもメインスレッド権限再検証要件を満たせない。
- **修正方針**:
  - `MediaHubPanelProvider` に `CompletableFuture` 対応の `runOnMainFuture(...)`（プラグイン停止時 `try/catch (RuntimeException)` 保護込み）を追加し、`inspect()` / `act()` 入口および `issueUploadSession()` の `.thenCompose` コールバックでメインスレッドに復帰してから `gateView` / `gateOpView` / `sessionPermCheck` を評価する。

---

### [P2-1] `HubMenuScreen` ヘッダー `dayRect` クリックが `difficulty` をインライン表示せず旧コマンド実行 (`EXECUTE`) している

- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/hub/HubMenuScreen.java:1297-1300`
  - 参照: `fugu-command-hub/src/main/java/dev/fugu/hub/HubCatalog.java:652-665`（`id="difficulty"`, `category="adventure"`, `keepOpen=true`）
- **再現経路**:
  - Companion メニュー画面ヘッダーの稼働日数/難易度チップ（`dayRect`）をクリックする。
  - `mailboxRect` (`:1301-1308`)・`balanceRect` (`:1309-1312`) は `openEntryInInspector(...)` に移行済みだが、`dayRect` だけ `executeByIdIfPresent("difficulty")` のまま残っているため、C2S `EXECUTE` が送信され `/difficulty` がチャット実行される。
- **影響**:
  - B-138 で `CoreHubPanelProvider` により UI 完結化された `difficulty` パネルが開かず、ヘッダー操作のみ旧チャット出力へフォールバックする不整合が発生する。
- **修正方針**:
  - `HubMenuScreen.java:1297-1300` を `openEntryInInspector("adventure", "difficulty");` に変更する。

---

### [P2-2] OP サブコマンド・実行中ジョブ ID のタブ補完漏洩（`JukeboxCommand` / `RaidCommand` / `SoundboardCommand`）

- **箇所**:
  - `fugu-jukebox/src/main/java/dev/fugu/jukebox/cmd/JukeboxCommand.java:42-46, 492-528`
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidCommand.java:290-325`
  - `fugu-soundboard/src/main/java/dev/fugu/soundboard/SoundboardCommand.java:61-66`
- **再現経路**:
  1. 非 OP プレイヤーが `/jb <TAB>` を入力すると `reload`, `admin` が補完候補に出る。さらに `/jb admin <TAB>` で `cancel/cleanup/recover`、**`/jb admin cancel <TAB>` でサーバー全体の進行中インジェストジョブ ID (`plugin.ingestService().activeJobIds()`)**、`/jb admin recover <TAB>` でオンラインプレイヤー一覧が権限チェックなしで返却される。
  2. 非 OP プレイヤーが `/raid <TAB>` を入力すると `fugu.raid.admin` 専用の `end`, `rebuild`, `test` が補完候補に出る。
  3. 非 OP プレイヤーが `/soundboard <TAB>` を入力すると `fugu.soundboard.admin` 専用の `reload`, `importdiscord` が補完候補に出る。
- **影響**:
  - 実行自体は各ハンドラで権限拒否されるため権限昇格には至らないが、B-138 で `BagCommand` / `FuguVillagerCommand` に実施した「非 OP への OP サブコマンド非露出」と一貫せず、特に `JukeboxCommand` は他プレイヤーの進行中ジョブ ID を非 OP へ露出する。
- **修正方針**:
  - `JukeboxCommand.onTabComplete` で `fugujukebox.admin`、`RaidCommand.onTabComplete` で `fugu.raid.admin`、`SoundboardCommand.suggest` で `fugu.soundboard.admin` を判定し、未所持者には管理者サブコマンドおよび配下引数を一切返さない。

---

### [P2-3] 一部 OP パネルの 2 段階確認で入力値をスナップショット固定せず `confirm_*` 時に `request.input()` を再読込している

- **箇所**:
  - `fugu-rpg/src/main/java/dev/fugu/rpg/RpgHubPanelProvider.java:328-344, 364-379`（`confirm_xp_grant` `:332`、`confirm_xp_set` `:368`）
  - `fugu-gacha/src/main/java/dev/fugu/gacha/GachaHubPanelProvider.java:420-436, 451-471`（`confirm_give_ticket` `:427`、`confirm_fulfill` `:462`）
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidHubPanelProvider.java:351-376`（`confirm_rebuild` `:363`）
- **再現経路**:
  - 例：`op_rpg` で入力欄に `100` を入れて「XP 付与（確認）」を押し確認バナーを表示したあと、入力欄を `999999` に変更（または誤入力）した状態で「確定」を押すと、確認画面に表示された `100` ではなく変更後の `999999` で `grantXp` / `setXp` が実行される。同様に `op_casino` では配布先プレイヤー名・発送メモ、`op_raid` ではシード値が確認後に入力欄から再読込される。
- **影響**:
  - 経済・報酬・ワールド破壊に関わる OP 操作において、2 段階確認で承認したパラメータと実際に実行されるパラメータが乖離する（TOCTOU / 誤操作防止の形骸化）。なお `CoreHubPanelProvider` / `PotionsOpHubPanelProvider` / `EnchantOpHubPanelProvider` / `MobOpHubPanelProvider` / `JobsOpHubPanelProvider` / `MarketOpHubPanelProvider` / `ServerShopHubPanelProvider` / `DiscordOpHubPanelProvider` では `PendingAction` に確定値を保存しており正しく設計されている。
- **修正方針**:
  - `req_*` 時に検証済みの値（XP 数値・対象プレイヤー名・シード値・メモ等）をプレイヤー別の `PendingAction` へスナップショット保存し、`confirm_*` 時は `request.input()` を再読込せず保存済みスナップショットを使用する（もしくは入力値が変化していたら確認をやり直させる）。

---

### [P3-1]（参考）複数プロバイダの `runTask` スケジュール先ラムダ内部に `try/catch (RuntimeException)` が未配置

- **箇所（代表例）**:
  - `fugu-proposal-bridge/src/main/java/dev/fugu/proposal/bridge/ProposalOpHubPanelProvider.java:655-668`（`isPrimaryThread()` 分岐のみ `try/catch` があり、`runTask` 内にはない）
  - `fugu-bags/src/main/java/dev/fugu/bags/BagOpHubPanelProvider.java:128-137`
  - `fugu-gacha/src/main/java/dev/fugu/gacha/GachaHubPanelProvider.java:129-145, 170-185`
  - `fugu-market/src/main/java/dev/fugu/market/MarketOpHubPanelProvider.java:136-152`
  - その他 `BaltopHubPanelProvider.java:143-157` 等（対照的に `CoreHubPanelProvider.java:2079-2085` はスケジュール先ラムダ内も `try/catch` で保護済み）
- **影響**:
  - `Bukkit.getScheduler().runTask(plugin, task)` のスケジュール失敗自体は全プロバイダで `try/catch (RuntimeException)` 保護済みであり、かつ `HubPanelService` 側に 10 秒タイムアウトがあるため無限ハングには至らない。ただし非メインスレッドからのスケジュール先実行中に予期せぬ `RuntimeException` が発生した場合、`future.complete(...)` が呼ばれず 10 秒間応答遅延する。
- **改善案**:
  - `runOnMain` ヘルパー内のスケジュール先ラムダを `try { task.run(); } catch (RuntimeException ex) { future.complete(...); }` で統一保護する。

---

## 3. 5 項目別 検証結果チェックリスト

### 3.1 OP 専用分離・Fail-Closed セキュリティ
- **非 OP への OP 情報非露出（OK）**:
  - `HubChannelHandler.java:181-215`: `OPEN_MENU` 構築時に `HubSecurity.canUse` / `HubSecurity.isOpEntry` で非 OP へ `admin` カテゴリおよび `opOnly=true` エントリを一切送信しない。
  - `HubGui.java:61-63, 91-96, 303-322, 365-375`・`HubGuiListener.java:48-50, 81-83`: バニラフォールバック GUI でもスロット 51 の OP タブボタンは権限保持時のみ表示・クリック受理。
  - `MenuCommand.java:87-95`: `/menu admin` 指定時は権限・OP 条件を再検証し非 OP は拒否。
- **全 21 OP パネルの権限分離監査（20/21 完全 OK、1 件 P1-2）**:
  - `op_core` (`CoreHubPanelProvider`): `fugu.admin` と `fugu.difficulty.admin` を操作別に厳格分離（OK）。
  - `op_hud_perf` (`CoreHubPanelProvider:1745, 2111`): `runtime.isOp(playerId)`（`player.isOp()` 厳格必須）を確認（OK）。
  - `op_bags` (`BagOpHubPanelProvider`): `fugu.bag.give` と `fugu.bag.audit` を操作別分離（OK）。
  - `op_casino` (`GachaHubPanelProvider`): `fugu.gacha.admin` と `fugu.casino.admin` を操作別分離（OK、ただし 2 段階確認値未固定あり P2-3）。
  - `op_rpg` (`RpgHubPanelProvider`): `fugu.progress.grant` と `fugu.hunt.admin` を操作別分離（OK、ただし 2 段階確認値未固定あり P2-3）。
  - `op_ai` (`ProposalOpHubPanelProvider`): `fugu.ai.use` / `fugu.ai.pull` / `fugu.ai.approve` + `approver-allowlist` 分離（OK）。
  - `op_media` (`MediaHubPanelProvider`): `fugu.media.admin` と `fugu.media.session`（セッション発行は `fugu.media.session` または `isOp` のみ）を分離（権限設計 OK、**非メインスレッド再検証あり → P1-2**）。
  - その他 14 パネル（`op_market`, `op_price`, `op_signshop`, `op_holdings`, `op_jobs`, `op_villager`, `op_potions`, `op_enchant`, `op_rgbmob`, `op_combat`, `op_raid`, `op_discord`, `op_jukebox`, `op_soundboard`）: すべて `inspect()`・`act()` 双方でメインスレッド上のオンライン状態＋権限再検証を確認（OK）。
- **監査で見つかった 5 件のセキュリティ修正（コマンド実行は 5/5 OK、タブ補完に P2-2）**:
  1. `/raid start <seed>`: `RaidCommand.java:159-165, 248-250` で `canStartWithSeed`（`fugu.raid.admin`）チェック確認（OK）。
  2. `/fugushop refresh`: `SignShopPlugin.java:239-247, 281-283` で `canRefresh`（`fugu.signshop.admin`）チェック確認（OK）。
  3. `/jb status`: `JukeboxCommand.java:73-79` で `fugujukebox.use` 権限チェック追加を確認（OK）。
  4. `BagCommand` タブ補完: `BagCommand.java:110-138` で `fugu.bag.give` / `fugu.bag.audit` 別にフィルタ済み（OK）。
  5. `FuguVillagerCommand` タブ補完: `FuguVillagerCommand.java:474-544` で `fugu.villager.admin` フィルタ済み（OK）。
  - ※他コマンドの OP タブ補完漏れ 3 件を **P2-2** として計上。

### 3.2 `/pay`・`fugu_pay` 金融安全性
- **`PayService`（OK）**:
  - `inFlight` 排他ロック（`ConcurrentHashMap.newKeySet()`）は同期例外・`null` future・`.handle(...)` 全経路で確実に解放される。
  - 送金ごとに一意な UUID `IdempotencyKey` を生成し、最小額（`DEFAULT_MIN_MINOR=1`）・最大額（`DEFAULT_MAX_MINOR=100_000_000`）・自分自身への送金・送信者/受信者のレイドワールド滞在・メンテナンス中をすべて拒否。
  - オフライン宛先検索は `Bukkit.getOfflinePlayerIfCached(name)` のみ使用し、Mojang HTTP ブロッキングなし。
  - 受信者通知は `runtime.runOnMain(...)` でメインスレッド復帰済み（`PayService.java:459-460`）。
- **`PayGui` / `PayGuiListener` / `PayCommand`（OK）**: 2 段階確認・金額上限・インベントリドラッグ/クリック保護を確認。
- **`CoreHubPanelProvider` (`fugu_pay`)（要修正 → P1-1）**: 2 段階確認・成功時 `refreshDashboard=true` は OK だが、`handlePayToConfirm` / `handlePayConfirmSend` 後の `inspectPayAsync` が非同期スレッド上で `listOnlineTargets` / `isInRaidWorld` / `PayDraft` にアクセスしている（**P1-1**）。

### 3.3 プロトコル・入力安全性・51 項目カバレッジ・プラグイン登録
- **プロトコル対称性（OK）**: `HubWireCodec` ↔ `HubProtocolClient` 間で `MAX_S2C_BYTES = 65536`、`opOnly` / `actionId` / `input` / `inlineView` フィールド定義、`PANEL_ACTION.input` 最大 64 code points＋制御文字拒否、`truncateStrings` で `row.actionId` / `action.id` を切り詰めない保証が完全一致。
- **`performCommand` インジェクション検査（OK）**: リポジトリ全体の `performCommand|dispatchCommand` を全件検査し、`request.input()` 等の外部入力を連結する箇所は **0 件**（`HubPanelService` の `bottle_exp` は固定リテラル `"bottle get 1"`, `"bottle get max"`, `"bottle store max"` のみ）。
- **`actionId` 規約（OK）**: 全 28 プロバイダのリテラルおよび動的プレフィックス（`select_p_`, `select_prop_`, `pick_p_`, `select_claim_`, `select_player_`, `show_asset_`, `select_mob_`, `copy_`, `select_pet_`, `select_pot_`, `preset_`, `select_skill_`, `select_s_`, `select_tr_`, `stake_`, `bet_*` 等）が `[a-z0-9_]{1,32}` に適合。
- **51 `keepOpen=true` カバレッジ（OK）**: `HubCatalog` 全 80 件中 `keepOpen=true` 51 件（うち `opOnly=true` 21 件）について、ビルトイン 3 件（`fugu_balance`, `bukka`, `bottle_exp`）＋ 28 プロバイダ 48 件＝計 51 件すべて対応確認。
- **プラグイン登録/解除と `FuguCore` 依存（OK）**: 全 26 プラグインの `plugin.yml` / `paper-plugin.yml`（`fugu-soundboard` の `dependencies.server.FuguCore` 含む）に `FuguCore` 依存宣言を確認。プロバイダ保有全 24 プラグインの `onEnable` 登録・`onDisable` 解除（`FuguRaidPlugin` の有効/無効両分岐含む）を確認。

### 3.4 UI 完結化・誤操作防止・ライフサイクル
- **`DeathKeepGui` / `DeathKeepGuiListener`（OK）**: スロット 53 が `"close"`（BARRIER）→ `"close_confirm"`（RED_WOOL）の 2 段階確認となり、他操作でリセットされることを確認。
- **`LoginRewardGui`（OK）**: 日別スロットを `18..25` に制限し超過分をスロット 25 に `+N日` 集約、`CLOSE_SLOT=26` を最後に描画し上書きバグ解消を確認。
- **`AchievementGui` / `CoreMenusListener`（OK）**: 45 件/ページのページネーション（`page:` プレフィックス、前後矢印・カテゴリ戻り・閉じるボタン）を確認。
- **`SoundboardGui` / `SoundboardCommand` / `SoundboardListener`（OK）**: 角笛未所持でも `horn == null` で「角笛サウンドボード (視聴・音量モード)」が開き、右クリック試聴・音量調整・閉じる操作が NPE なく動作し、左クリック割り当て時のみ角笛所持メッセージを返すことを確認。
- **`HubMenuScreen`（一部要修正 → P2-1）**: 2 行アクションフッター・`panelInputBox`・OP タブ配色/バッジは良好だが、`dayRect` クリックが `executeByIdIfPresent("difficulty")` のまま（**P2-1**）。

### 3.5 テスト・Client GameTest エビデンス
- **Gradle テストログ (`docs/audits/b138-gradle-test.log`)**: `BUILD SUCCESSFUL in 19s`（182 actionable tasks: 9 executed, 173 up-to-date、失敗ログなし）。
- **JUnit XML 集計（`C:\Users\12100f\AppData\Local\Temp\fugu-build` 配下）**:
  - **suites = 472 / tests = 2089 / failures = 0 / errors = 0 / skipped = 4**
  - skipped 4 件は既知の環境依存/診断用テスト（`PlayerdataPathsTest#liveWorldFolderUsesModernLayoutWhenPresent`, `JevAssemblyTest#diagnose3ReplayHoldsCoalAndCobblestone`, `JevClientTest#realJevOnce`, `ProposalSchemaValidatorTest#bootstrapAllowsLargeDelta`）のみであり、B-138 新規テストのスキップ・失敗なし。
- **Client GameTest (`docs/audits/b138-client-gametest.log` / `FuguCompanionUiGameTest.java`)**:
  - `BUILD SUCCESSFUL in 28s`（`08-pay-transfer` のクリック可能行・インライン入力・2 行 6 アクション、および `09-op-admin-tab` の OP 専用タブ/バッジ検証を実行・通過）。
- **スクリーンショット (`docs/audits/b138-shots/01-*.png` ～ `09-*.png`)**: 全 9 枚存在・非 0 バイト（63,753 ～ 184,779 bytes）・テクスチャ欠落マゼンタピクセル 0 検証通過。
  - `01-hub2p-home-mailbox-unread.png` (164,522 B)
  - `02-hub2p-mailbox-claimed.png` (159,538 B)
  - `03-hub2p-economy-bukka.png` (170,741 B)
  - `04-hub2p-economy-baltop.png` (170,660 B)
  - `05-hub2p-settings-chatsound.png` (159,629 B)
  - `06-hub2p-casino-slot-odds.png` (184,779 B)
  - `07-hub2p-small-window-toggle.png` (63,753 B)
  - `08-pay-transfer.png` (165,697 B)
  - `09-op-admin-tab.png` (175,204 B)

---

## 4. GO 判定に向けた必須修正アクション

1. **P1-1**: `CoreHubPanelProvider.inspectPayAsync`（および `handlePayToConfirm` / `handlePayConfirmSend` コールバック）を `runOnMainFuture` でメインスレッド復帰させる。
2. **P1-2**: `MediaHubPanelProvider` の `inspect()` / `act()` 入口および `issueUploadSession()` 後続コールバックをメインスレッド復帰させ、Bukkit 権限再検証を必ずメインスレッドで実行する。
3. **P2-1**: `HubMenuScreen.java:1297-1300` の `dayRect` クリックを `openEntryInInspector("adventure", "difficulty")` に変更する。
4. **P2-2**: `JukeboxCommand` / `RaidCommand` / `SoundboardCommand` のタブ補完で管理者権限チェックを追加し、非 OP へ OP サブコマンドおよび進行中ジョブ ID を返さないようにする。
5. **P2-3**: `RpgHubPanelProvider` (`confirm_xp_grant` / `confirm_xp_set`)、`GachaHubPanelProvider` (`confirm_give_ticket` / `confirm_fulfill`)、`RaidHubPanelProvider` (`confirm_rebuild`) で 2 段階確認時の入力値を `PendingAction` にスナップショット固定する。
6. 上記修正後、回帰テスト（単体テスト追加＋全 Gradle テスト＋Client GameTest 再実行）を実施し、Patrol Round 2 で再監査を行う。

---

# B-138 独立パトロール監査レポート（Round 2 / 再監査）

- **監査担当**: 独立レビュアー（Gemini 4 Neon / Read-Only Patrol Round 2）
- **監査日**: 2026-12-03
- **対象ワークツリー**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`

---

## 5. Round 2 総合判定

| 項目 | 結果 |
|---|---|
| **最終判定** | **GO**（`P0=0 / P1=0 / P2=0` 全達成・Round 1 全 5 件＋P3 1 件すべて解消） |
| **P0（重大・即時停止）** | **0 件** |
| **P1（高・出荷阻害）** | **0 件**（Round 1 の 2 件すべて解消） |
| **P2（中・要修正）** | **0 件**（Round 1 の 3 件すべて解消） |
| **P3（低・参考/堅牢化）** | **0 件**（`GachaHubPanelProvider.runOnMain` 内側 `try/catch` も解消確認） |

### 判定理由サマリー
Round 1 で検出した P1×2 件・P2×3 件および参考 P3×1 件について、実コードと新規追加された回帰テスト（+10 テスト）・全 472 スイート / 2099 テストの JUnit XML・Client GameTest 再実行ログ・全 9 枚の再撮影 PNG・`FuguCompanion-0.1.7-S9.jar` の GameTest 非混入（`GAMETEST_LEAK_COUNT=0`）をすべて突合検証した。抜け漏れおよび新規リグレッションは 0 件であり、**GO** と判定する。

---

## 6. Round 1 指摘事項の解消証跡

### [P1-1] 解消済: `CoreHubPanelProvider` (`fugu_pay`) の非同期後メインスレッド復帰
- **実コード確認**:
  - `fugu-core-plugin/src/main/java/dev/fugu/paper/hub/CoreHubPanelProvider.java:327-393`（`inspect` / `act`）: 入口で `runOnMainFuture` 経由メインスレッド復帰し `runtime.inspectPlayer(playerId)`・`gateView` を実行、`.exceptionally(...)` で保護。
  - 同 `:538-576`（`inspectPayAsync`）: 入口を `runOnMainFuture` でラップし、`payDrafts`・`payService.listOnlineTargets(playerId)`・`draft.candidates`・`runtime.isInRaidWorld(playerId)` をすべてメインスレッドで実行。`getBalanceMinorAsync` 完了後も `.thenCompose(balOpt -> runOnMainFuture(() -> buildPayView(...)))` でメインスレッドへ復帰。
  - 同 `:737-758`（`handlePayToConfirm`）: `getBalanceMinorAsync` 後 `.thenCompose` 内で `runOnMainFuture` を経由してから `draft.confirming = true` と `inspectPayAsync(...)` を実行。
  - 同 `:776-801`（`handlePayConfirmSend`）: `transferAsync` 後 `.thenCompose` 内で `runOnMainFuture` を経由してから `payDrafts.remove(playerId)` / `draft.confirming = false` と `inspectPayAsync(...)` を実行。
  - 同 `:2098-2120`（`runOnMainFuture`）: プライマリスレッド判定および `runtime.runOnMain` の外側・内側ともに `try/catch (RuntimeException)` で確実に `failedFuture` / `completeExceptionally`。
- **テスト証跡**:
  - `fugu-core-plugin/src/test/java/dev/fugu/paper/hub/CoreHubPanelProviderTest.java:896-1109`（`fuguPayAsyncCallbacksReturnToMainThreadForBukkitAndDraftAccess`）: 独立した `test-core-main` / `test-core-async` スレッドで `inspect` → `select_p_0` → `set_amount` → `to_confirm` → `confirm_send` を通し、`offMainCalls == List.of()` と `runOnMainCalls >= +2` を検証。
  - `TEST-dev.fugu.paper.hub.CoreHubPanelProviderTest.xml`: `tests=12 fail=0 err=0`（`2026/12/03 18:16:09`）。

### [P1-2] 解消済: `MediaHubPanelProvider` (`op_media` / `media_status`) のメインスレッド復帰・例外保護
- **実コード確認**:
  - `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/MediaHubPanelProvider.java:212-247`（`inspect` / `act`）: 入口で `runOnMainFuture(...).thenCompose(f -> f).exceptionally(ex -> errorView(...))` を適用。
  - 同 `:283-315`（`handleShowAsset`）および `:499-508`（`issueUploadSession`）: `tokenIssuer.apply(...)` 後続 `.thenCompose` で `runOnMainFuture(() -> fetchAndRenderOp(...)).thenCompose(f -> f)` を経由し、メインスレッド復帰後に `gateOpView`（`opAccessCheck`）および `sessionPermCheck` を評価。
  - 同 `:867-892`（`runOnMainFuture`）: `!plugin.isEnabled()` チェック、`isPrimaryThread` 判定、および `mainRunner.accept(...)` の外側・内側に `try/catch (RuntimeException)` を実装し、停止時でもハングしない。
- **テスト証跡**:
  - `fugu-media-bridge/src/test/java/dev/fugu/media/bridge/MediaHubPanelProviderTest.java:158-312`（`inspectActAndAsyncSessionIssuanceRunAllPermissionChecksOnMainThread`, `runOnMainFutureFailureNeverHangsInspectOrAct`）: `CountDownLatch` による実非同期完了で `offMainCalls == List.of()`・`mainRunnerCalls >= +2` およびスケジューラ例外時の即座エラー応答を検証。
  - `TEST-dev.fugu.media.bridge.MediaHubPanelProviderTest.xml`: `tests=6 fail=0 err=0`（`2026/12/03 18:16:12`）。

### [P2-1] 解消済: `HubMenuScreen` ヘッダー `dayRect` のインライン表示統一と GameTest 整合
- **実コード確認**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/hub/HubMenuScreen.java:1297-1300`: `dayRect` クリックが `openEntryInInspector("adventure", "difficulty");` に統一され、`executeByIdIfPresent` の残存呼び出しなし。
  - `fugu-companion-fabric/src/gametest/java/dev/fugu/companion/fabric/gametest/FuguCompanionUiGameTest.java:880, 961`: `difficulty` エントリ定義が `keepOpen=true`（`inlineView = entry.keepOpen()`）に変更され、`HubCatalog.java:652-665` と完全一致。

### [P2-2] 解消済: `JukeboxCommand` / `RaidCommand` / `SoundboardCommand` の非管理者タブ補完フィルタ
- **実コード確認**:
  - `fugu-jukebox/src/main/java/dev/fugu/jukebox/cmd/JukeboxCommand.java:44-49, 75-77, 517-564`: `ADMIN_SUBS = List.of("reload", "admin")` を分離し、`isAdmin(sender)`（`fugujukebox.admin || isOp`）のみ候補追加。`:530-532` の `if ("admin".equals(sub) && !admin) return List.of();` により `admin` 配下（`cancel`/`cleanup`/`recover`・`activeJobIds`・オンライン名）を非管理者へ一切返却しない。
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidCommand.java:248-254, 298-330`: `ADMIN_SUBS = List.of("end", "test", "rebuild")` を分離し、`isAdmin(sender)`（`fugu.raid.admin || isOp`）のみ候補追加。
  - `fugu-soundboard/src/main/java/dev/fugu/soundboard/SoundboardCommand.java:13-15, 62-85`: `ADMIN_SUBS = List.of("reload", "importdiscord")` を分離し、`isAdmin(sender)`（`fugu.soundboard.admin || isOp`）のみ候補追加。
- **テスト証跡**:
  - `JukeboxOpHubPanelProviderTest#tabCompletionHidesAdminSubcommandsAndActiveJobsFromNonAdmins`（`tests=3 fail=0 err=0`, `18:16:52`）
  - `RaidWave2cPanelAndSecurityTest#tabCompletionHidesAdminSubcommandsFromNonAdmins`（`tests=5 fail=0 err=0`, `18:17:05`）
  - `SoundboardOpHubPanelProviderTest#suggestHidesAdminSubcommandsFromNonAdmins`（`tests=2 fail=0 err=0`, `18:17:07`）

### [P2-3] 解消済: 3 つの OP パネル 2 段階確認における入力値スナップショット固定（TOCTOU 対策）＋ `GachaHubPanelProvider.runOnMain` 堅牢化
- **実コード確認**:
  - `fugu-rpg/src/main/java/dev/fugu/rpg/RpgHubPanelProvider.java:58, 322-400, 544-562`: `req_xp_grant` / `req_xp_set` 時に `PendingAction(op, targetPlayerId, targetPlayerName, amount)` を保存し、`confirm_xp_grant` / `confirm_xp_set` では `request.input()` を再読込せずスナップショット値で実行。確認バナーにも対象プレイヤー名・確定 XP 値を表示。
  - `fugu-gacha/src/main/java/dev/fugu/gacha/GachaHubPanelProvider.java:50, 179-203, 438-534, 696-716`: `req_give_ticket` / `req_fulfill` 時に `PendingAction(action, targetName, rarity, amount, claimId, note)` を保存し、`confirm_give_ticket` / `confirm_fulfill` では `request.input()` を再読込せずスナップショット値で実行。確認バナーにも対象名・レア度・個数および `claimId`・メモを表示。加えて `runOnMain`（`:179-203`）の内側 `try/catch (RuntimeException)` も追加済み（Round 1 P3 解消）。
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidHubPanelProvider.java:50, 337-381, 611-627`: `req_rebuild` 時に `PendingAction(op, seed)` を保存（空欄 `null` 含む）し、`confirm_rebuild` では `request.input()` を再読込せず `snapshot.seed()` で `rebuildAsync` を実行。確認バナーにも `seed=<値>` または `ランダムseed` を表示。
- **テスト証跡**:
  - `RpgWave2cPanelAndGuiTest#confirmXpGrantAndSetUseSnapshottedValuesInsteadOfModifiedInput`（`tests=3 fail=0 err=0`, `18:17:10`）
  - `GachaWave2cHubAndGuiTest#confirmGiveTicketAndFulfillUseSnapshottedValuesInsteadOfModifiedInput`・`#runOnMainCompletesExceptionallyWhenScheduledLambdaThrows`（`tests=5 fail=0 err=0`, `18:17:15`）
  - `RaidWave2cPanelAndSecurityTest#confirmRebuildUsesSnapshottedSeedInsteadOfModifiedInput`（`tests=5 fail=0 err=0`, `18:17:05`）

---

## 7. Round 2 最終テスト・証跡整合確認

- **ソース修正最終時刻**: `2026/12/03 18:10:39` ～ `18:14:39`（9 対象ファイルすべて）
- **JUnit XML 集計（`C:\Users\12100f\AppData\Local\Temp\fugu-build`）**:
  - **suites = 472 / tests = 2099 / failures = 0 / errors = 0 / skipped = 4**（Round 1 比 +10 テストすべて成功。対象 7 テストクラスの XML 更新時刻 `18:16:09` ～ `18:17:15`、ソース修正後に全件実行済）
  - skipped 4 件は既知の環境依存/診断用テストのみ（Round 1 と同一）。
- **Gradle テストログ (`docs/audits/b138-gradle-test.log`)**: `BUILD SUCCESSFUL in 8s`（182 actionable tasks: 182 up-to-date, 更新時刻 `2026/12/03 18:18:18`）。
- **Client GameTest ログ (`docs/audits/b138-client-gametest.log`)**: `BUILD SUCCESSFUL in 28s`（22 actionable tasks: 3 executed, 19 up-to-date, 更新時刻 `2026/12/03 18:18:46`）。
- **スクリーンショット (`docs/audits/b138-shots/01-*.png` ～ `09-*.png`)**: 全 9 枚がソース修正後の `2026/12/03 18:18:42` ～ `18:18:44` に再生成され、全件非 0 バイト（63,845 ～ 184,890 bytes）。
  - `01-hub2p-home-mailbox-unread.png` (164,532 B, `18:18:42`)
  - `02-hub2p-mailbox-claimed.png` (159,466 B, `18:18:42`)
  - `03-hub2p-economy-bukka.png` (170,650 B, `18:18:42`)
  - `04-hub2p-economy-baltop.png` (170,645 B, `18:18:43`)
  - `05-hub2p-settings-chatsound.png` (159,715 B, `18:18:43`)
  - `06-hub2p-casino-slot-odds.png` (184,890 B, `18:18:43`)
  - `07-hub2p-small-window-toggle.png` (63,845 B, `18:18:44`)
  - `08-pay-transfer.png` (165,638 B, `18:18:44`)
  - `09-op-admin-tab.png` (175,085 B, `18:18:44`)
- **Companion JAR GameTest 非混入検証**:
  - `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-fabric\libs\FuguCompanion-0.1.7-S9.jar`（1,101,999 B, `2026/12/03 18:18:54`）: **`GAMETEST_LEAK_COUNT=0`**。
