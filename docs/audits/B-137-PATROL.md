# B-137 独立パトロール監査レポート（`/menu` Companion 2ペインUI完結化・全17項目インライン化）

- **監査日**: 2026-12-03
- **監査担当**: Independent Patrol Auditor（Gemini 4 Neon）
- **対象ブランチ/ワークツリー**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`
- **参照計画書**: `docs/batches/B-137-HUB-INLINE-UI.md`
- **最終判定（Round 2）**: **GO**（`P0=0 / P1=0 / P2=0`）
- **履歴**: Round 1 = `NO-GO (P0=0 / P1=2 / P2=3)` → 全5件修正確認 → Round 2 = **`GO (P0=0 / P1=0 / P2=0)`**

---

## 1. 総合判定サマリー（Round 1 → Round 2）

| 重要度 | Round 1 | Round 2（残件） | 状況 |
|---|---:|---:|---|
| **P0** | 0 | **0** | 問題なし |
| **P1** | 2 | **0** | `P1-01`・`P1-02` ともに修正・回帰テスト追加を確認（RESOLVED） |
| **P2** | 3 | **0** | `P2-01`・`P2-02`・`P2-03` すべて修正・回帰テスト追加を確認（RESOLVED） |

全17項目の `keepOpen=true` カバレッジ・全15モジュールのテスト＆ビルド（257 suites / 1,160 tests PASS）・実クライアント GameTest 7枚再撮影（27s PASS）・メールアイコン SHA-256 一致・`GAMETEST_LEAK_COUNT=0`・`git diff --check` EXIT=0 をすべて確認済み。新規リグレッションはゼロのため **GO** を発行する。

---

## 2. 指摘事項一覧（修正必須）

### [P1-01] `HubWireCodec.panelView` の文字列切り詰めがプロトコル識別子 `action.id` を破壊し、クライアント側で `PANEL_VIEW` が破棄される

- **該当箇所**:
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubWireCodec.java:249-255, 264-276, 516-519`
  - 受信側検証: `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/hub/HubProtocolClient.java:388, 502-514`
- **問題の詳細**:
  - `HubWireCodec.panelView` のステップ2（249-255行）では `cap` を `512, 256, 128, 64, 32, 16, 8` の順に下げて `working.truncateStrings(cap)` を呼ぶ。
  - `MutableView.truncateStrings(int maxCodePoints)` の 516-519 行で次のように `action.id` も切り詰めている:
    ```java
    for (MutableAction action : actions) {
        action.id = truncateCodePoints(action.id, Math.min(32, maxCodePoints));
        action.label = truncateCodePoints(action.label, maxCodePoints);
    }
    ```
  - `truncateCodePoints` は上限超過時に末尾へ省略記号 `'…'` (U+2026) を付与するため、`cap` が `16` や `8` に達すると `claim_all`（9文字）→ `claim_a…`、`mode_minecraft`（14文字）→ `mode_mi…`、`view_target`（11文字）→ `view_ta…` のように**正当なアクションIDが不正文字を含む文字列へ破壊される**。
  - クライアントの `HubProtocolClient.parsePanelAction`（510行）は `isValidActionId(id)`（`[a-z0-9_]{1,32}`）を厳格検証しているため、`'…'` を含む `action.id` を1つでも含む `PANEL_VIEW` パケットは `Optional.empty()` で全体破棄され、UI がローディング表示のまま固着する。
  - 同様に 267 行の `truncateCodePoints(nonNull(working.entryId), 32)` や 395 行の `entryId = ""` フォールバックも、`HubProtocolClient.isValidEntryId(entryId)`（388行）に違反する。
- **具体的な修正方針**:
  1. `MutableView.truncateStrings`（516-519行）では `action.label` のみを切り詰め、**`action.id` には絶対に `truncateCodePoints` を適用しない**（アクション数がサイズ圧迫する場合はステップ3 `dropLastOptionalElement()` がアクション単位で安全に削除する）。
  2. `MutableView.from(HubPanelView)`（446-459行）で `validToken(action.id()) == null` のアクションを事前除外し、プロバイダ不具合による不正ID混入でも `PANEL_VIEW` 全体が破棄されないようにする。
  3. `HubProtocolTest` に「`mode_minecraft` や `claim_all` 等の9〜14文字アクションIDを持つ巨大 `PANEL_VIEW` が切り詰められても、出力JSONの全 `actions[].id` が `[a-z0-9_]{1,32}` を満たし `'…'` を含まない」検証テストを追加する。

### [P1-02] `HubPanelService` ビルトイン `bukka` の権限 `fugu.bukka.use` 再検証漏れ（および `fugu_balance` のオフライン時 fail-closed 漏れ）

- **該当箇所**:
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubPanelService.java:112-117, 147-163, 338-363`
- **問題の詳細**:
  - `HubPanelService.dispatch()`（115-117行）は `BUKKA_ENTRY_ID` に対して `inspectBukka()` を引数なしで呼んでおり、`inspectBukka()` 内で `fugu.bukka.use` 権限およびプレイヤーのオンライン状態を一切再検証していない。
  - 上流の `HubChannelHandler` では `HubGui.visible(player, entry)` が確認されるものの、本バッチのセキュリティ要件（全プロバイダが自身の権限を独立して fail-closed 再検証すること）に対して、`fugu_balance` や他15プロバイダはすべて独自に権限再検証している一方、`bukka` のみ抜け落ちている。
  - また `inspectBalance(HubPanelRequest request)`（148-163行）は `if (online != null && !hasBalancePermission(online))` となっており、`Bukkit.getServer() != null` 環境で `online == null`（オフライン）または `!online.isOnline()` の場合に拒否せず非同期 SQLite 参照へ進んでしまう。
- **具体的な修正方針**:
  1. `inspectBukka(HubPanelRequest request)` に引数を追加し、`Bukkit.getServer() != null` 時に `Player online = Bukkit.getPlayer(request.playerId())` を確認して、オフライン時はオフラインビュー、`!online.hasPermission(PriceBasketCommand.PERMISSION)`（`fugu.bukka.use`）時は権限なし（`TONE_DANGER`）ビューを即返却する。
  2. `inspectBalance(HubPanelRequest request)` でも `Bukkit.getServer() != null` 時に `online == null || !online.isOnline()` を fail-closed でオフラインビュー返却にする。
  3. `HubPanelService` にテスト可能な権限判定フック（他プロバイダと同様の package-private コンストラクタ等）を用意し、`HubPanelServiceTest` で `fugu_balance`（`fugu.balance`）および `bukka`（`fugu.bukka.use`）の権限拒否ケースを自動テストする。

### [P2-01] `HubPanelService.inspectBukka()` 内で `PriceBasketCommand.quotes()` が非同期スレッドから `Bukkit.getServicesManager()` を参照している

- **該当箇所**:
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubPanelService.java:339-359`
  - `fugu-command-hub/src/main/java/dev/fugu/hub/PriceBasketCommand.java:128-148`
- **問題の詳細**:
  - `inspectBukka()` は 339-348 行で設定とファイルパスをメインスレッドで事前取得しているにもかかわらず、355 行の `supplyAsync` ラムダ内で `PriceBasketCommand.quotes()`（内部で `Bukkit.getServicesManager().load(PriceOracleService.class)` を実行）を呼んでいる。
  - 現状の Paper 実装では内部ロックによりクラッシュは起きにくいが、同バッチ内の `JobsTaxHubPanelProvider.java:53-60` と同じく、Bukkit API（`ServicesManager`）参照はメインスレッドで解決してから非同期ラムダへ渡す方がスレッド境界として一貫している。
- **具体的な修正方針**:
  - `inspectBukka()` 内の `supplyAsync` に入る前に `final PriceBasketOracle.Quotes quotes = PriceBasketCommand.quotes();` を取得し、非同期タスク内で `quotes` を使うよう変更する。

### [P2-02] プラグイン停止競合時のスケジューラ例外未捕捉（5プロバイダ）および `CoreHubPanelProvider` エラー経路での `outcome` 引き継ぎ漏れ

- **該当箇所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/BaltopHubPanelProvider.java:103-105, 143-163`
  - `fugu-jobs-bridge/src/main/java/dev/fugu/jobs/JobsTaxHubPanelProvider.java:66-88, 93-103`
  - `fugu-sign-shop/src/main/java/dev/fugu/signshop/SignShopHubPanelProvider.java:172-193`
  - `fugu-villager-bridge/src/main/java/dev/fugu/villager/VillagerHubPanelProvider.java:323-343`
  - `fugu-minion-bridge/src/main/java/dev/fugu/minion/MinionHubPanelProvider.java:112-132`
  - `fugu-core-plugin/src/main/java/dev/fugu/paper/hub/CoreHubPanelProvider.java:248-252, 310-316`
- **問題の詳細**:
  1. 上記5プロバイダの `runOnMain` / `runTaskAsynchronously` 呼び出しは `if (!plugin.isEnabled())` の直後に `Bukkit.getScheduler().runTask(...)` を無保護で呼んでおり、直前にプラグイン停止が走った場合 `IllegalPluginAccessException` が発生して `future` が未完了のまま残る（`BaltopHubPanelProvider.java:103` の `whenComplete` 内では例外が握り潰され、`HubPanelService` の 10秒タイムアウトまで返らなくなる）。`CoreHubPanelProvider.java:631-642` や `HubPanelService.java:568-582` は既に `try/catch (RuntimeException)` で即時完了させており、統一が望ましい。
  2. `CoreHubPanelProvider.inspectMailboxAsync` の 248-252 行（`entitlements == null || ctx == null`）および 310-316 行（`runtime.runAsync` 例外時）で、`outcome != null`（`claim_all` 実行直後の再読込）であっても `claimNotice(outcome, 0)` ではなく `fixedNotice`（空文字）を参照しており、さらに 251 行は `refreshDashboard` を `false` 固定で捨てている（265-275行・297-307行と不整合）。
- **具体的な修正方針**:
  1. 5プロバイダの `runTask` / `runTaskAsynchronously` 呼び出しを `try { ... } catch (RuntimeException ex) { future.complete(stoppedView()); }` で保護する。
  2. `CoreHubPanelProvider.java:248-252, 310-316` でも 265-275 行と同様に `Notice notice = outcome != null ? claimNotice(outcome, 0) : new Notice(fixedNotice, fixedNoticeTone);` と `refreshDashboard` を引き継ぐ。

### [P2-03] `HubMenuScreen` フッターアクションボタン幅計算のデッドコードと右端はみ出し余地

- **該当箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/hub/HubMenuScreen.java:997-1014`
- **問題の詳細**:
  - 1009-1012 行の `int w = Math.max(16, Math.min(widths[i], ifoot.right() - padX - cursorX)); if (w <= 0) { break; }` は `Math.max(16, ...)` により `w <= 0` が到達不能なデッドコードになっている。
  - さらに 997-1004 行の縮小ループで前方のボタンが `Math.max(20, ...)` で下限維持された結果、最終ボタンの `remaining` が `16` 未満になった場合、1001行の `Math.max(16, remaining)` と 1009行の `Math.max(16, ...)` が `ifoot.right() - padX - cursorX` の右端クランプを上書きし、`inspectorFooter` の右枠外へはみ出す可能性がある。
- **具体的な修正方針**:
  - 1009-1012 行を `int maxAvail = ifoot.right() - padX - cursorX; if (maxAvail <= 0) { break; } int w = Math.min(widths[i], maxAvail);` に修正し、縮小ループでも合計幅が `availW` を超えないように比例配分＋端数調整する。

---

## 3. 監査チェックリスト検証結果

### 3.1 Wire Protocol 整合性（`HubWireCodec` ↔ `HubProtocolClient` ↔ `HubMenuModel`）

| 項目 | 結果 | 根拠 |
|---|---|---|
| `OPEN_MENU` の `inlineView` 追加＆省略時 `keepOpen` フォールバック | PASS | `HubWireCodec.java:218` / `HubProtocolClient.java:63, 347-354` |
| `INSPECT` / `PANEL_ACTION` の閉じたキー集合＆ `[a-z0-9_]{1,32}`・`/`, ` `, `:` 禁止（双方向） | PASS | `HubWireCodec.java:56-61, 117-160` / `HubProtocolClient.java:31, 84-97, 138-162` |
| `PANEL_VIEW` キー集合完全一致＆ `refreshDashboard` のワイヤ非出力 | PASS | `HubWireCodec.java:546-601` / `HubProtocolClient.java:64-80, 370-514` / `HubProtocolTest.java:311` |
| `HubWireCodec.panelView` の 32,000B 超過時トリミング安全性 | **FAIL (P1-01)** | 行トリミング・UTF-8コードポイント境界・非null保証は良好だが、`truncateStrings` 517行が `action.id` へ `…` を付与してワイヤ規約を破壊 |

### 3.2 全17項目カバレッジ・スレッド安全・ライフサイクル・権限再検証

`HubCatalog.java` の `keepOpen=true` 全17項目を1対1で照合し、抜け・タイポゼロを確認した。

| # | `entryId` | プロバイダ / モジュール | 実行スレッド制約 | 登録/解除・Quit掃除 | 権限再検証 | 判定 |
|---|---|---|---|---|---|---|
| 1 | `fugu_claim` | `CoreHubPanelProvider` (`fugu-core-plugin`) | inspect: SQLite非同期 / act: メイン＋`PlayerdataSaveBarrier` / inspect非受取・`refreshDashboard=true` | `onEnable`/`onDisable` OK（マップ無） | `fugu.command` | PASS（P2-02 軽微） |
| 2 | `fugu_mailbox` | `CoreHubPanelProvider` (`fugu-core-plugin`) | 同上 | 同上 | `fugu.command` | PASS（P2-02 軽微） |
| 3 | `fugu_packs` | `CoreHubPanelProvider` (`fugu-core-plugin`) | メイン軽量・`applyTo`・メンテ中許可 | 同上 | `fugu.command` | PASS |
| 4 | `fugu_balance` | `HubPanelService` (`fugu-command-hub`) | SQLite `CurrencyService` 非同期 | プラグイン内包・`shutdown()` | `fugu.balance`（オフライン判定漏れ） | **P1-02** |
| 5 | `bukka` | `HubPanelService` (`fugu-command-hub`) | Oracle＋履歴ファイル非同期（`quotes()` 位置 P2-01） | プラグイン内包・`shutdown()` | **`fugu.bukka.use` 未検証** | **P1-02 / P2-01** |
| 6 | `baltop` | `BaltopHubPanelProvider` (`fugu-player-ux`) | `CashTopService.list` 非同期→メインで名前解決（`.join()` なし） | `onEnable`/`onDisable` OK | `fugu.baltop.use` | PASS（P2-02 軽微） |
| 7 | `tax` | `JobsTaxHubPanelProvider` (`fugu-jobs-bridge`) | `JobsDailyIncomeService.get` 非同期 | `onEnable`/`onDisable` OK | `fugu.tax.use` | PASS（P2-02 軽微） |
| 8 | `fugushop_list` | `SignShopHubPanelProvider` (`fugu-sign-shop`) | メイン＋`isChunkLoaded` ガード | `onEnable`/`onDisable`＋`PlayerQuitEvent`＋`clearState()` | `fugu.signshop.use` | PASS（P2-02 軽微） |
| 9 | `fugushop_browse` | `SignShopHubPanelProvider` (`fugu-sign-shop`) | 同上 | 同上 | `fugu.signshop.use` | PASS（P2-02 軽微） |
| 10 | `villager_prices` | `VillagerHubPanelProvider` (`fugu-villager-bridge`) | メイン 5m レイトレース＋行商人カタログ | `onEnable`/`onDisable`＋`PlayerQuitEvent`＋`clearState()` | `fugu.villager.use` | PASS（P2-02 軽微） |
| 11 | `minionsell` | `MinionHubPanelProvider` (`fugu-minion-bridge`) | メイン `OwnerBook` | `onEnable`/`onDisable` OK | `fugu.minion.sell`＋`run_now` は `fugu.minion.admin` 厳格制限 | PASS（P2-02 軽微） |
| 12 | `progress` | `RpgHubPanelProvider` (`fugu-rpg`) | メイン軽量（オンメモリ） | `onEnable`/`onDisable` OK | `fugu.progress.view` | PASS |
| 13 | `raid_status` | `RaidHubPanelProvider` (`fugu-raid`) | メイン軽量（オンメモリ） | `onEnable`（有効/無効両方）/`onDisable` OK | `fugu.raid.use` | PASS |
| 14 | `slot_odds` | `SlotOddsHubPanelProvider` (`fugu-gacha`) | 純粋計算 | `onEnable`/`onDisable`＋`PlayerQuitEvent`＋`clearAll()` | `fugu.casino.use` | PASS |
| 15 | `matome` | `DiscordHubPanelProvider` (`fugu-discord-hub`) | `inspect()` は LLM/レート制限非消費 / `generate` 非同期・130秒タイムアウト | `onEnable`/`onDisable` OK | `fugu.matome.use` | PASS |
| 16 | `chatsound` | `DiscordHubPanelProvider` (`fugu-discord-hub`) | メイン＋原子 YAML 保存（`.tmp` → `ATOMIC_MOVE`） | `onEnable`/`onDisable` OK | `fugu.chatsound.toggle` | PASS |
| 17 | `media_status` | `MediaHubPanelProvider` (`fugu-media-bridge`) | `healthAsync()` 非同期・`GatewayOrigin.accept()` で userinfo/秘密非露出 | `onEnable`/`onDisable` OK（`plugin.yml` に `depend: [FuguCore]` 有） | `fugu.media.use` | PASS |

### 3.3 セキュリティ＆Fail-Closed（`HubChannelHandler`）

- `fugu_raid` 内: `INSPECT` はサイレント拒否（チャットスパムなし）、`PANEL_ACTION` は `RAID_DENIED` 通知＋250ms クールダウン（`HubChannelHandler.java:104-109, 146-162`）— **PASS**。
- 実行前後再検証: `fugu.hub.use`、`HubGui.visible`、`entry.keepOpen()`、オンライン状態、非レイド、単調増加 `requestSeq` を非同期投入前および完了後のメインスレッド返却時の両方で再検証（`HubChannelHandler.java:323, 337-355, 437-452`）— **PASS**。
- `PlayerQuitEvent` および `close()` で `hubClients`, `openTimes`, `refreshTimes`, `executeTimes`, `inspectTimes`, `panelActionTimes`, `requestSequences` をすべて解放 — **PASS**。

### 3.4 Companion 2ペインUI・GameTest・成果物検証

- `HubMenuScreen`: 全3箇所の `enableScissor` が `try/finally { g.disableScissor(); }` で保護（245, 469, 713行）。描画ループ `extractRenderState` 内で `INSPECT`/`PANEL_ACTION` 送信ゼロ。クリック/スクロール判定は左一覧・右インスペクタ・ヘッダー（メール/残高/更新/稼働日/バニラ/閉じる）・インスペクタヘッダー（狭幅 `[← 一覧]`・ピン・更新）・フッターボタンで座標一致（フッター狭幅クランプのみ **P2-03**）。
- 差分メールテクスチャ: ヘッダー（337行）・一覧カード（493行）・右インスペクタヘッダー（668行）の3箇所すべてで使用。SHA-256 はリソースパックとバイト単位で完全一致:
  - `mailbox.png`: `7596BFEF7053446C79872356BA66ABDB29A88AC648F48DF8B8C109C800FC2812`
  - `mailbox_pending.png`: `CA8D2A89EBD596EDC7BD5F062E68D56F032E3D27A6DCCE0D471E3BEE2E034889`
- `HubLayoutMath`: `320x200`〜`1920x1080` の全解像度で2ペイン（`iw >= 420`）・狭幅1ペイン（`iw < 420`）の非重複・完全内包を確認（`HubLayoutMathTest` PASS）。
- ビルド・テスト・GameTest 証跡:
  - `docs/audits/b137-gradle-test.log`: 全15モジュール＋`compileGametestJava` `BUILD SUCCESSFUL in 1m 3s`。
  - `docs/audits/b137-client-gametest.log`: `BUILD SUCCESSFUL in 31s`、実クライアントスクショ7枚（`01`〜`06`: `1280x720`、`07`: `760x480`）生成確認。`FuguCompanionUiGameTest` にパネル内ピクセル差分 >1000px・マゼンタ 0px・赤バッジ `#D93838`／枠 `#FF7A45`／通知ドット消滅・全角スペース `　` および 0件検索ティック・狭幅1ペイン切替の実アサーション完備。
  - 本番 JAR 混入検査: `C:/Users/12100f/AppData/Local/Temp/fugu-build/fugu-companion-fabric/libs/FuguCompanion-0.1.7-S9.jar`（1,090,296 bytes）に対し `GAMETEST_LEAK_COUNT=0` を確認。
  - `git diff --check`: 終了コード 0（コンフリクトマーカー・末尾空白エラーなし）。

---

## 4. Round 2 再監査結果（全5件 RESOLVED / リグレッション 0）

### 4.1 Round 1 指摘事項の解消確認

| ID | 修正ファイル・行番号 | 検証結果 |
|---|---|---|
| **P1-01** | `fugu-command-hub/src/main/java/dev/fugu/hub/HubWireCodec.java:267, 287-290, 383, 400, 457-460, 525-527`<br>`fugu-command-hub/src/test/java/dev/fugu/hub/HubProtocolTest.java:392-475` | **RESOLVED**: `truncateStrings` は `action.label` のみを切り詰め `action.id` を不変維持。`MutableView.from` が `validToken(action.id())` で不正トークンを除外し、`safeEntryId` が `entryId` を常に `[a-z0-9_]{1,32}` に保つ。`panelViewTruncationPreservesActionIdsAndFiltersInvalidTokens` で過大文字列＋混在不正トークン＋不正 `entryId` を網羅検証済み。 |
| **P1-02** | `fugu-command-hub/src/main/java/dev/fugu/hub/HubPanelService.java:50-59, 145-150, 180-198, 373-391, 663-699`<br>`fugu-command-hub/src/test/java/dev/fugu/hub/HubPanelServiceTest.java:355-409` | **RESOLVED**: `inspectBukka(HubPanelRequest)` が `builtinAccess` 経由で `online != null && online.isOnline()` と `fugu.bukka.use`（`PriceBasketCommand.PERMISSION`）を fail-closed 再検証。`inspectBalance` も `OFFLINE`/`DENIED` 両方を fail-closed 返却。`builtinBalanceAndBukkaFailClosedWhenDeniedOrOffline` で4パターンすべて検証済み。 |
| **P2-01** | `fugu-command-hub/src/main/java/dev/fugu/hub/HubPanelService.java:392-414` | **RESOLVED**: `PriceBasketCommand.quotes()` の解決を `supplyAsync(...)` 前のメインスレッドへ移動し、他設定・パス解決と統一。 |
| **P2-02** | `BaltopHubPanelProvider.java:152-156` / `JobsTaxHubPanelProvider.java:66-93, 107-111` / `SignShopHubPanelProvider.java:182-186` / `VillagerHubPanelProvider.java:332-336` / `MinionHubPanelProvider.java:121-125` / `CoreHubPanelProvider.java:215-329` | **RESOLVED**: 全5プロバイダの `runTask` / `runTaskAsynchronously` を `try/catch (RuntimeException)` で保護し停止競合時に `stoppedView()` で即時完了。`CoreHubPanelProvider` は `applyMailboxOutcomeNotice` に一本化し、全エラー・メンテ・起動中経路で `outcome` 通知と `refreshDashboard` を確実に引き継ぐ。 |
| **P2-03** | `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/hub/HubLayoutMath.java:218-256`<br>`fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/hub/HubMenuScreen.java:989-1018`<br>`fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/hub/HubLayoutMathTest.java:103-119` | **RESOLVED**: `HubLayoutMath.distributeFooterButtonWidths` による厳密な予算内比例配分＋余り分配を導入し、`HubMenuScreen` からデッドコード `Math.max(16, ...)` を撤去して `limitRight - cursorX` を上限厳守。`footerButtonWidthsNeverOverflowAcrossNarrowAndWideContainers` で狭幅〜広幅（`availW=0..400`）の非超過を検証済み。 |

### 4.2 Round 2 リフレッシュ証跡の確認

- **公式 Gradle テスト＆ビルド (`docs/audits/b137-gradle-test.log`, 2026/12/03 14:17:51)**: `BUILD SUCCESSFUL in 1m 3s`（89 actionable tasks: 89 executed）。15モジュール全 XML 集計 **`SUITES=257 / TESTS=1160 / FAILURES=0 / ERRORS=0`**。
- **実クライアント GameTest (`docs/audits/b137-client-gametest.log`, 2026/12/03 14:18:32)**: `BUILD SUCCESSFUL in 27s`。`docs/audits/b137-shots/` に最新7枚（`01`〜`06`: `1280x720`、`07`: `760x480`、14:18:29〜14:18:31 生成）を確認。
- **本番 JAR 混入検査**: `C:/Users/12100f/AppData/Local/Temp/fugu-build/fugu-companion-fabric/libs/FuguCompanion-0.1.7-S9.jar`（1,090,813 bytes, 14:17:45）で **`GAMETEST_LEAK_COUNT=0`**。
- **差分健全性**: `git diff --check` **`EXIT=0`**。

### 4.3 最終判定

- **P0 = 0 / P1 = 0 / P2 = 0** → **GO**
