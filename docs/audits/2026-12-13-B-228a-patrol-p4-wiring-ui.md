# 独立パトロール監査レポート: B-228a Lane 0B（共有ファイル配線 Wave 2B ＆ Companion 3画面・通信 0B-3）

- **実施日**: 2026-12-13（1 巡目 / 2 巡目再検査 / 3 巡目ピンポイント再検査）
- **対象**: Server 配線 8 ファイル / Companion 8 ファイル / テスト 5 ファイル（3 巡目は残存 `[P1-2]` のみ 2 ファイル限定で再検査）
- **判定**: **PASS**（3 巡目再検査で残存 `[P1-2]` 解消を確認・全指摘解消）
- **検出件数**: 1 巡目 **P0: 1 件 / P1: 2 件 / P2: 1 件** → 2 巡目残存 **P0: 0 件 / P1: 1 件 / P2: 0 件** → 3 巡目残存 **P0: 0 件 / P1: 0 件 / P2: 0 件**

---

## 指摘詳細

### [P0-1] 非同期設置完了時のアイテム消費スキップによる家具アイテム増殖

- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/LoungeInstallationManager.java:638-693`
- **現象**:
  `place()` はメモリ上で空間を予約（`installationsById.put` / `indexInstallation`）した直後に `db.callAsync(() -> db.insertInstallation(rec))` を実行し、完了後のメインスレッドコールバック `finishPlaceSuccess()`（678-693行）で `held` が対象家具か再判定してから `consumeOneFromHand()` を呼んでいる。
- **再現経路**:
  1. サバイバルプレイヤーが家具アイテムを手に持って床を右クリックし、`place()` が非同期 DB 挿入を開始する。
  2. DB 挿入完了（1〜数 tick）までの間に、プレイヤーがホットバーを別スロットへ切り替える・アイテムを移動/ドロップする・切断する（または1個所持のまま隣接マスを連打する）。
  3. `finishPlaceSuccess()` が実行されると `spawnVisuals(rec)` で設置は完了し DB にも永続化される一方、`LoungeItems.parsePlaceableType(held).filter(type::equals).isPresent()` が `false` となり **`consumeOneFromHand()` がスキップされる**。
  4. 設置済み家具（回収可能）と手元の家具アイテムの両方が残り、高額家具を無限増殖できる。また `!player.isOnline()` チェックも欠落しているため切断時にも未消費設置が発生する。
- **修正案**:
  - `place()` 受付時（メインスレッド、空間予約と同時）にサバイバル時は手元から 1 個を先行消費する（併せて同一プレイヤーの二重設置を防ぐ `inFlightPlacements` を設ける）。
  - DB 挿入が失敗した場合は `rollbackPlace(rec)` と合わせてアイテム返却（オンラインかつ空きありなら即返却、それ以外は `LoungeClaimService` で受取権発行）する構成へ改める。

---

### [P1-1] ポーカー `HAND_OVER` 中の `ACT_POKER_LEAVE` で精算拒否時に `leaveOrForfeit` へ誤フォールスルー

- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/companion/LoungeCompanionBridge.java:745-759`
- **現象**:
  `ACT_POKER_LEAVE` のハンドラが、`HAND_OVER` 時に `cashedOut = cardGameManager.cashOutPokerSeat(player)` を実行した後、`if (!cashedOut)` で `cardGameManager.leaveOrForfeit(player, false)` および `sendCloseSnapshot(player, rec.id())` を無条件に実行している。
- **再現経路**:
  1. ポーカーの `HAND_OVER` フェーズ中に、着席者が Companion UI の「精算して離席」を押す（または観戦者・精算保留中のプレイヤーが `ACT_POKER_LEAVE` を送る）。
  2. 金融ゲート一時閉鎖・精算処理中・着席条件不一致等で `cashOutPokerSeat(player)` が `false` を返す。
  3. 処理が中断されず `leaveOrForfeit(player, false)` へフォールスルーし、さらに `sendCloseSnapshot` で UI が強制クローズされる（`LoungeCommand.java:1011-1015` の `/lounge poker cashout|leave` は `cashOutPokerSeat` が `false` のとき何もしない挙動であり、仕様不整合）。
- **修正案**:
  - `th.phase() == TexasHoldemEngine.Phase.HAND_OVER` の分岐内では `if (cardGameManager.cashOutPokerSeat(player)) { sendCloseSnapshot(player, rec.id()); }` で完結させて `return`（または `else` 分岐）し、`leaveOrForfeit` へフォールスルーさせない。

---

### [P1-2] `ACT_CLOSE` の世代照合が毎スナップショット更新の `statusBannerSeq` 完全一致要求のため競合時に UI 購読がリーク

- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/companion/LoungeCompanionBridge.java:226-228, 581-593, 980-982, 1011-1013`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/lounge/FuguCardTableScreen.java:106`（および `FuguLoungeScreen.java:88`, `FuguRouletteScreen.java:141`）
- **現象**:
  `pushTableSnapshot` / `pushLauncherSnapshot` がスナップショット送信のたびに `statusBannerSeq` をインクリメントして `openUiGenerationByPlayer` を上書きし、`ACT_CLOSE` は `shouldApplyCloseGeneration(action.longArg(), currentGeneration)` で完全一致（`==`）を要求している。また、`openForPlayer`（357/372行）と `push*Snapshot`（982/1013行）の双方で `subscribeUiGeneration` を毎回呼び直している。
- **再現経路**:
  1. クライアントが `FuguCardTableScreen` を開いており、受信済み最新 `statusBannerSeq = 10` を保持している。
  2. 他プレイヤー操作・ボット進行・タイマー等でサーバーが `pushTableSnapshot` を送り `openUiGenerationByPlayer` が `11` に進む。
  3. パケット到着前の 1 RTT 以内にプレイヤーが ESC で画面を閉じると、クライアントは `CLOSE(generation=10)` を 1 回だけ送信して画面を閉じる。
  4. サーバーは `10 == 11` が偽のため `CLOSE` を無視し、`openScreenKindByPlayer` と `participationRegistry` の UI 購読が解除されないまま残留する。
- **修正案**:
  - 画面オープン時に確定する世代 `openSeq` を別途保持し、`actionGeneration >= openSeq` かつ現在の `installId` と整合する場合に購読解除を適用する（前画面の遅延 `CLOSE` は `actionGeneration < openSeq` として確実に棄却しつつ、同一画面内の最新スナップショットとの 1 RTT 競合を許容する）。
  - `subscribeUiGeneration` は画面オープン/切替時のみ呼び出し、同一画面へのスナップショット再送ごとの再登録を避ける。

---

### [P2-1] `/lounge admin list <owner>` でのメインスレッド同期 DB 読み取り

- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/LoungeCommand.java:1755-1777`
- **現象**:
  `resolveOwnerFilter(String raw)` がオンライン/キャッシュ/UUID に該当しない場合、メインスレッドから直接 `db.findStatsByName(raw)` を同期実行している（`/lounge stats <name>` は `db.callAsync` を使用して非同期化済み）。
- **再現経路**: オフラインかつキャッシュに存在しないプレイヤー名を指定して `/lounge admin list <name>` を実行すると、メインスレッド上で SQLite クエリがブロッキング実行される。
- **修正案**: `admin list` の所有者名検索も `db.callAsync(() -> db.findStatsByName(raw))` へ移し、`plugin.isEnabled()` ガード付きのメインスレッドコールバックで結果を出力する。

---

## 確認済み良好点

1. **`FuguLoungePlugin` 起動/停止/リロード（Lane 0A 引き継ぎ P2-4）**:
   - 3 引数 `WagerEscrowCoordinator`・`LoungeClaimService`（メインスレッド配達 Executor 付き）・`LoungeParticipationRegistry` が全 7 マネージャ・両 Companion Bridge・`LoungeInstallationManager` へ漏れなく注入されている。
   - 定期タスク `pendingOpsTask` は `!database.isStartupRecoveryComplete()` の間 `triggerStartupRecoveryAsync()` のみを駆動し、`processPendingPurchases`（`retryDueClaims`）・`retryDueWagerSettlements`・`retryPendingOps` の実行を抑止している。
   - `safeShutdown()` はタスク停止 → `escrow.shutdown()` 先行（`cancelAllActive` 撤去済み）→ Bridge 解除 → 各マネージャ停止 → `database.close()` の順序を厳守している。`reloadLoungeConfig()` で `economy.setCurrencyId(updated.currency())` も反映済み。
2. **`LoungeInstallationManager` 購入・回収・保護**:
   - 購入・所有者回収が `LoungeClaimService` へ移行され、`giveOrDrop` による足元ドロップが完全撤去されている（満杯/オフライン時は `ENTITLED` 維持、タグ照合による冪等 `ItemDeliverer`、ログイン時 `handlePlayerJoin` 配達）。
   - 管理者撤去時のルーレット/BJ 非ロック着席者の強制退席（ロック/精算中は拒否）と、`LoungeProtectionListener` のクラフト/かまど/ホッパー/オフハンド設置防御が網羅されている。
   - `onPlayerJoin` からの `escrow.recoverPlayerOnJoin` は `CompletableFuture` を返す非同期実装であることを確認。
3. **コマンド・GUI・統計・`plugin.yml`**:
   - `/lounge shoot` 引数なし対応、`/lounge poker cashout|leave`、`/lounge roulette`/`bj` の 12m・同一/許可ワールド強制、`/lounge leave` のコイントス/チンチロ保留挑戦キャンセル、`plugin.yml` からの `coinflip`/`blackjack` 撤去と `bj3d` 追加を確認。
   - 戦績 3 経路（`/lounge stats`・`LoungeMenuGui`・`LoungeCompanionBridge`）すべてに BJ・コイントス・チンチロが反映され、`Bukkit.getOfflinePlayer(String)` は完全撤去済み。主要統計/ランキング参照は `db.callAsync` + `plugin.isEnabled()` ガード付き。
4. **Companion 3 画面＆通信（`[G2-M11-04]`）**:
   - `FuguLoungeScreen` / `FuguCardTableScreen` / `FuguRouletteScreen` が `LoungeScreenCloseGuard` を共有し、`onClose()` + `removed()` の冪等 1 回送信および `markServerClosed()` 後の 0 回送信を満たしている。
   - `LoungeNetworking` が `DISCONNECT` / `AFTER_CLIENT_LEVEL_CHANGE` で全 3 画面の `markServerClosed` + 両 ClientState クリアを実施し、`readRemainder` が配列確保前に 256 KiB 上限（`LoungePayloadGuard`）を検証している。
   - ポーカー `HAND_OVER` の「精算して離席」UI は非ネオン配色（`0xFF6B2D2D`）で着席者のみ有効、観戦者は無効化されている。`FuguCompanionClient.java` が `git status` 上で非変更であることを確認。

---

## 2 巡目再検査結果

- **実施日**: 2026-12-13（独立パトロール・Read-Only・難所再検査）
- **判定**: **BLOCK**
- **残存件数**: **P0: 0 件 / P1: 1 件 / P2: 0 件**
- **再検査対象（限定 5 ファイル）**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/LoungeInstallationManager.java`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/LoungeCommand.java`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/companion/LoungeCompanionBridge.java`
  - `fugu-lounge/src/test/java/dev/fugu/lounge/LoungeInstallationManagerPlaceTest.java`
  - `fugu-lounge/src/test/java/dev/fugu/lounge/companion/LoungeCompanionBridgeTest.java`

### 1 巡目指摘ごとの再検査判定

| ID | 判定 | 確認結果 |
|---|---|---|
| `[P0-1]` | **解消（PASS）** | `LoungeInstallationManager.place()`（664-788 行）で `db.isStartupRecoveryComplete()` と `tryBeginPlacement(inFlightPlacements, playerId)` を先行チェックし、メインスレッドで空間予約と同時にサバイバル手元一致検証・`consumeOneFromHand()` 先行消費を実施。不一致・テスト同期経路・非同期 DB `whenComplete`・`shutdown()`（391 行）の全経路で `inFlightPlacements` が解放されリークなし。DB 挿入失敗時は `runOnMainThread`（`plugin.isEnabled()` ガード付き）で `rollbackPlace()`＋`returnPlaceItemOnFailure()` を実行し、オンライン空きあり時は直接返却（`leftover` 発生時はフォールバック）、オフライン/満杯時は `issuePlaceRollbackEntitlement()`（`LoungeClaimService` 経由の `INTENT`→`ENTITLED`→`deliverPending`）へ遷移。DB スレッドからの Bukkit API 呼出なし、増殖・消失穴なし。単体テスト（`LoungeInstallationManagerPlaceTest`）確認済み。 |
| `[P1-1]` | **解消（PASS）** | `LoungeCompanionBridge.java:782-799` の `ACT_POKER_LEAVE` が `handOver` 判定を `if (handOver) { if (cardGameManager.cashOutPokerSeat(player)) { sendCloseSnapshot(player, rec.id()); } } else { ... }` に厳密分離済み。`HAND_OVER` 中に `cashOutPokerSeat(player)` が `false` の場合、`leaveOrForfeit` にも `sendCloseSnapshot` にも絶対フォールスルーしない（`/lounge poker cashout|leave` と完全一致）。 |
| `[P1-2]` | **未解消（BLOCK・残存 P1: 1 件）** | `shouldApplyCloseGeneration` の `>=` 化（1 RTT 同一画面更新競合の受理）と `noteUiScreenPush` の同一画面 push 時の `subscribeUiGeneration` 再登録抑止は解消済み。一方、**同一テーブル再オープン／画面切替時に `statusBannerSeq` がインクリメントされない経路が残り、前画面の遅延 `ACT_CLOSE` を棄却できない**（詳細は下記）。 |
| `[P2-1]` | **解消（PASS）** | `LoungeCommand.java:1715-1785` の `/lounge admin list <owner>` が `resolveOwnerFilterDirect`（オンライン→`getOfflinePlayerIfCached`→UUID 解析のみ）＋`db.callAsync(() -> db.findStatsByName(raw))` へ非同期化済み。スケジューラ投入前後で二重 `plugin.isEnabled()` ガードあり、エラー/未検出ハンドリングも適切。 |

### 残存指摘詳細

#### [P1-2 残存] Launcher オープン／同一テーブル再オープン・画面切替時に `bumpSeq=false` のため `baseSeq` が進まず、前画面の遅延 `ACT_CLOSE` を棄却できない

- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/companion/LoungeCompanionBridge.java:271-280`（`noteUiScreenPush`）
  - `fugu-lounge/src/main/java/dev/fugu/lounge/companion/LoungeCompanionBridge.java:387, 402, 415, 452, 462, 653, 846`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/companion/LoungeCompanionBridge.java:1020-1021, 1646-1649`（`pushLauncherSnapshot` / `nextOrCurrentSeq`）
- **現象**:
  `openUiBaseByPlayer` の基準世代 `baseSeq` は「新画面オープン／切替時に `statusBannerSeq` が前画面の最新値より厳密に進む（`newBaseSeq > oldSeq`）」ことを前提に `actionGeneration >= openBaseGeneration` で判定している（229-239 行、`LoungeCompanionBridgeTest:413-419`）。しかし以下の経路で `baseSeq` が進まないため、前画面の遅延 `ACT_CLOSE` が `>=` を満たして新画面の UI 購読を破壊する。
  1. **同一テーブル Launcher のクローズ→再オープン**: `openForPlayer`（402 行）および `openLauncherOnlyForPlayer`（415 行）が `pushLauncherSnapshot(..., "OPEN", false)` を呼んでいるため、`nextOrCurrentSeq(playerId, false)` が `counter.get()`（前回と同一値、初回から `bumpSeq=true` イベントが無ければ永続的に `0`）を返す。`sendCloseSnapshot` やクローズ直後に同一テーブルの Launcher を再オープンすると `baseSeq` が前画面の `seq` と一致し、前画面の遅延 `ACT_CLOSE(installId, seq)` が `installMatches && seq >= seq` で受理され、新画面の `openScreenKindByPlayer` と `participationRegistry` UI 購読を誤解除する。
  2. **同一テーブルの `TABLE` → `LAUNCHER` 画面切替**: `pushTableSnapshotIfOpenOrSeated`（452・462 行）や `openLauncherOnlyForPlayer`（415 行）、`ACT_OPEN_TAB`（653 行）が `bumpSeq=false` で `"LAUNCHER"` を push する。`CARD_TABLE`／`POKER_TABLE`（例: `seq=10`）から同一テーブルの `"LAUNCHER"` へ切り替わると、`noteUiScreenPush` は `kind` 変化を検知して `UiBase(installId, "LAUNCHER", 10)` を記録するが、`seq` が進んでいないため前画面 `FuguCardTableScreen` からの 1 RTT 遅延 `ACT_CLOSE(installId, 10)` が `10 >= 10` で受理され、新 `LAUNCHER` 購読を誤解除する。
  3. **同一 `(installId, kind)` への明示的 `"OPEN"` 再オープン**: `openForPlayer`（387 行）や `handleStartOrOpen`（846 行）が既存の `openUiBaseByPlayer`（例: `UiBase(T1, "CARD_TABLE", 10)`、直前 push は `11`）が残存したまま `"OPEN"`（`seq=12`）を push した場合、`noteUiScreenPush`（273-277 行）が `installId` と `kind` の一致で早期 return し `baseSeq` を `12` へ更新しないため、再オープン前の遅延 `ACT_CLOSE(T1, 11)` が `11 >= 10` で受理される。
- **修正案**:
  1. `pushLauncherSnapshot` で **新画面オープン／切替**（`openUiBaseByPlayer.get(playerId)` が未登録、または `installId`／`kind` が変化、または `"OPEN".equals(eventKind)`）に該当する場合は、引数の `bumpSeq` に依らず必ず `nextOrCurrentSeq(playerId, true)` で世代を 1 進める（同一画面内でのタブ/ドラフト更新や再送のみ `bumpSeq=false` を維持）。
  2. `noteUiScreenPush` に明示的オープン判定（例: `boolean explicitOpen`）を持たせ、`current` が同一 `(installId, kind)` であっても `explicitOpen == true` なら `openUiBaseByPlayer` の `baseSeq` を新しい `seq` へ更新する（`uiSubscriptionGenerationByPlayer` が既に存在すれば `subscribeUiGeneration` の重複再登録は行わない）。
  3. `LoungeCompanionBridgeTest` に、同一テーブル Launcher 再オープン・`TABLE`→`LAUNCHER` 切替・明示的 `"OPEN"` 再オープン後の前世代遅延 `ACT_CLOSE` 棄却と、同一画面非 `"OPEN"` 更新時の 1 RTT 競合受理＆非再購読を検証する純粋メソッドテストを追加する。

### 補足（非ブロッキング確認事項）

- `LoungeInstallationManager.java:720`: `endPlacement(inFlightPlacements, playerId)` は DB スレッドの `whenComplete` 先頭（`runOnMainThread` 実行前）で呼ばれているが、`installationsById`/`blockIndex` 予約と先行消費が既に完了しているため 1 tick 窓でも増殖・消失・重複設置は発生しない。
- `LoungeInstallationManager.java:792`: `finishPlaceSuccess` の設置音再生先ワールドは `player.getWorld()` を参照しているが、別ワールド移動直後の 1 tick で音が別ワールド側座標に鳴る軽微挙動のみ（可能なら `Bukkit.getWorld(rec.world())` が望ましい）。

---

## 3 巡目再検査結果

- **実施日**: 2026-12-13（独立パトロール・Read-Only・ピンポイント再検査）
- **判定**: **PASS**
- **残存件数**: **P0: 0 件 / P1: 0 件 / P2: 0 件**
- **再検査対象（限定 2 ファイル）**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/companion/LoungeCompanionBridge.java`
  - `fugu-lounge/src/test/java/dev/fugu/lounge/companion/LoungeCompanionBridgeTest.java`

### `[P1-2]` 確認結果（解消・PASS）

| 確認ポイント | 判定 | 根拠 |
|---|---|---|
| 1. `openForPlayer` / `openLauncherOnlyForPlayer` / `TABLE→LAUNCHER` 切替（`bumpSeq=false` 経路）での単調増加・初回 `seq >= 1`・旧 `ACT_CLOSE` 棄却 | **PASS** | `pushLauncherSnapshot`（1052-1055 行）および `pushTableSnapshot`（1084-1087 行）が `isUiScreenOpenEvent`・`isNewUiScreen`・`requiresUiGenerationBump(bumpSeq, screenOpened, newScreen)`（266-284 行）を経由して `nextOrCurrentSeq` を呼出。初回オープン（`currentBase == null` → `newScreen=true`）・同一テーブル再オープン（`eventKind="OPEN"` / `newScreen=true`）・`TABLE→LAUNCHER` 切替（`kind` 不一致 → `newScreen=true`、`pushTableSnapshotIfOpenOrSeated`:494 / `ACT_OPEN_TAB`:685 / `openLauncherOnlyForPlayer`:447）のすべてで `bump=true` となり、`bannerSeqByPlayer`（ログアウト/解除以外で非リセット）が単調増加し初回から `seq >= 1`・新 `baseSeq > 旧 seq` が成立するため、旧画面の遅延 `ACT_CLOSE` は `shouldApplyCloseGeneration`（238-240 行）で確実に棄却される。 |
| 2. 既存 `openUiBaseByPlayer` 残存中の明示的 `"OPEN"` 再オープンでの `baseSeq` 更新と重複 `subscribeUiGeneration` 抑止 | **PASS** | `noteUiScreenPush`（301-312 行）が `shouldAdvanceUiBase(sameScreen, screenOpened)`（`!sameScreen || screenOpened`、291-293 行）で判定。同一 `(installId, kind)` への明示的 `"OPEN"` では `requiresUiGenerationBump` で `seq` を進めつつ `openUiBaseByPlayer` の `baseSeq` を新 `seq` へ更新する一方、`if (!sameScreen)` ガードにより既に登録済みの `subscribeUiGeneration` は再呼出されない（`openUiBaseByPlayer` と `uiSubscriptionGenerationByPlayer` の生成・破棄は `noteUiScreenPush` / `closeUiSubscription` / `unregister` で一致）。 |
| 3. 1 RTT 同一画面更新競合の受理（`>=`）退行有無・追加 3 テストの実効性 | **PASS** | `shouldApplyCloseGeneration` は `actionGeneration >= openBaseGeneration` を維持し、同一画面の非 `"OPEN"` 更新では `shouldAdvanceUiBase(true, false) == false` で `baseSeq` 固定・非再購読のまま `seq` のみ進むため 1 RTT 競合受理に退行なし。`LoungeCompanionBridgeTest`（431-533 行）の `UiGenerationSim` および 3 テスト（`launcherReopenAdvancesBaselineAndRejectsDelayedCloseFromPreviousOpen` / `tableToLauncherSwitchAdvancesBaselineAndRejectsDelayedTableClose` / `explicitReopenOfSameScreenAdvancesBaselineWithoutResubscribing`）は本番と同一の純粋判定ヘルパ 5 種を直接検証しており、各要件の退行を検知できる実効性を確認。 |
