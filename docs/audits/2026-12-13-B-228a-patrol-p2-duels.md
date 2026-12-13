# B-228a Lane 0B 独立パトロール監査レポート（ビリヤード・ダーツ・チンチロ・コイントス）

- 監査日: 2026-12-13
- 対象: `BilliardManager`, `BilliardSession`, `BilliardTableVisuals`, `DartManager`, `DartSession`, `ChinchiroManager`, `CoinTossManager` および対応テスト 4 件
- **判定: `PASS`**（2 巡目再検査合格）
- **残存件数: P0 = 0 / P1 = 0 / P2 = 0**（1 巡目指摘 P1 = 4 / P2 = 3 は全件解消済み）

---

## 指摘詳細

### P1（マージ前修正必須）

#### [P1-1] `CoinTossManager.shutdown()` が一律返金（`cancelAndReleaseBoth`）を実行したまま
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/cointoss/CoinTossManager.java:894-917`
- **チェック項目**: `[G8-M43-13]` / `[G8-M43-14]`（`shutdown()` 一律返金なし）
- **再現経路**:
  1. 賭けコイントス対戦（BO1 または BO3 最終投）を開始すると、`beginNextRound`（L773）で `duel.engine.flipNextRound()` により勝敗が確定し、`FLIGHT_TICKS` 経過後の `onRoundLanded`（L817）まで `duel.settled == false` のまま飛行演出が走る。
  2. 演出中にサーバー停止等で `shutdown()` が呼ばれると、L905-912 で `escrow.cancelAndReleaseBoth(duel.engine.matchId(), nowMs).get(5, TimeUnit.SECONDS)` が全アクティブ対戦に対して同期実行される。
  3. `BilliardManager` / `DartManager` / `ChinchiroManager` と異なり一律返金が残存しており、確定済みフライト中の勝敗無効化およびシャットダウン時最大 5 秒/試合のブロッキングを引き起こす。
- **修正案**: `shutdown()` では `duel.visuals.despawn()` とメモリ上のマップ掃除のみ行い、`escrow.cancelAndReleaseBoth(...)` 呼び出しを削除する（耐久エスクローの回復は `WagerEscrowCoordinator` 側に委ねる）。あわせて `CoinTossManagerTest` に `shutdown()` が返金を呼ばない回帰テストを追加する。

#### [P1-2] ダーツ `/lounge throw`（引数なし）がタイミングバー＆散らばり（`applyTimingScatter`）を完全バイパス
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/darts/DartManager.java:454-477`
- **チェック項目**: `[G8-M43-02]`（一般プレイヤーは引数なし確定のみ許可、ゲージ/タイミングをバイパス不可）
- **再現経路**:
  1. 通常クリック操作（`handlePlayerClick`, L531-551）では、`AIMING` → クリックで `TIMING` へ遷移し、`TIMING` 中のクリックで `DartboardVisuals.timingCursorAtTick` + `applyTimingScatter(...)` によりタイミング誤差を反映して投擲する。
  2. 一方、`throwFromCommand(player, null, null)`（L469-476）では、`AIMING` / `TIMING` のいずれでも `applyTimingScatter` を一切通さず、`session.aimU()/aimV()` または `session.lockedAimU()/lockedAimV()` へ散らばりゼロで即 `launchDartFlight` を実行する。
  3. 一般プレイヤーが賭けマルチ対戦中に `/lounge throw` を実行するだけで、タイミングバー操作と散らばりを完全に回避して 100% 精密投擲できてしまう（`BilliardManager.shootFromCommand` L531-545 は `AIMING -> CHARGING` 切替とライブゲージ値を使用しており一貫していない）。
- **修正案**: `explicitU == null && explicitV == null` の一般経路は `handlePlayerClick(player, true)` と同等に `AIMING` 時は `lockAimForTiming()` で `TIMING` へ遷移し、`TIMING` 時は `timingCursorAtTick` + `applyTimingScatter` を適用して投擲する。また L454 の直指定判定は `explicitU != null || explicitV != null` とし、片側のみ指定されたケースも明示拒否する。

#### [P1-3] ビリヤード `joinLobby` のロック失敗・中断経路で `LoungeParticipationRegistry` 予約がリーク
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/billiards/BilliardManager.java:339-424`
- **チェック項目**: `[G8-M43-13]` / `[G8-M43-14]`（`LoungeParticipationRegistry` 単一予約連携）
- **再現経路**:
  1. 挑戦者が賭けロビーへ `joinLobby` すると、L339 で `registryReserveLobby(challengerId, installId)`、L352-353 で `hostId` / `challengerId` 双方に `registryMarkLocking`（`LOCKING_HOLD`）が設定される。
  2. `escrow.lockBoth` が残高不足（NSF）・エラー・相手オフライン・`!stillValid`・`externalMatchCheck` 失敗等で中断すると（L361-424）、`lockingChallengers` は解除されるが `participationRegistry.release(challengerId)` が一切呼ばれない。
  3. `challengerId` は `session.opponentUuid()` に未設定のため、その後ホストがロビーを解散しても `registryReleaseAll(session)` の対象にならず、挑戦者は再接続するまで全ラウンジゲームへ参加不能になる（ホスト側も `LOCKING_HOLD` のまま `LOBBY_SEATED` に戻らない）。
- **修正案**: `joinLobby` の全失敗・中断分岐で `participationRegistry` から `challengerId` を解放し、`session` が `LOBBY` のまま残る場合はホストの予約状態を `LOBBY_SEATED` へ戻す。

#### [P1-4] ダーツの非ホスト `LOBBY` 離脱・`despawnVisuals` で `LoungeParticipationRegistry` 予約がリーク
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/darts/DartManager.java:404-412`, `199-207`
- **チェック項目**: `[G8-M43-13]` / `[G8-M43-14]`（`LoungeParticipationRegistry` 単一予約連携）
- **再現経路**:
  1. 非ホストプレイヤーがダーツの `LOBBY` に参加すると L311 で `registryReserveLobby`（`LOBBY_SEATED`）が登録される。
  2. 試合開始前に非ホストが `/lounge leave`（`leaveOrForfeit`, L404-412）を実行すると、`session.removeLobbyPlayer(playerId)` と `installByPlayer.remove(playerId)` のみ実行され、`participationRegistry.release(playerId)` が呼ばれない。
  3. `session.playerUuids()` から削除済みのため、後にロビーが終了しても `registryReleaseAll(session)` で解放されず、切断するまで他ゲームに参加不能になる。また `despawnVisuals`（L199-207）でも `registryReleaseAll(session)` が呼ばれていない。
- **修正案**: L406 付近で `participationRegistry.release(playerId)`（`GameKind.DARTS` 確認付きが望ましい）を呼び、L201 の `despawnVisuals` でも `registryReleaseAll(session)` を呼ぶ。

---

### P2（軽微・改善推奨）

#### [P2-1] ダーツ 3〜4 人戦で手番プレイヤー棄権・切断タイムアウト時に次プレイヤーの 30 秒クロックがリセットされない
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/darts/DartManager.java:1030-1044`
- **再現経路**: 3〜4 人戦で現在手番のプレイヤーが 25 秒経過後に棄権/切断タイムアウトし `handleForfeitOrElimination` で次プレイヤーへ手番が移る際、L1043 で `session.setState(State.AIMING)` を設定しているが `session.resetTurnClock(System.currentTimeMillis())` を呼んでいないため、次プレイヤーの残り時間が 5 秒しか残らない。
- **修正案**: L1043 直後に `session.resetTurnClock(System.currentTimeMillis());` を追加する。

#### [P2-2] チンチロ演出中切断（`onPlayerQuit`）時に戦績（`recordStatsAsync`）が記録されない
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/chinchiro/ChinchiroManager.java:620-640`
- **再現経路**: 確定精算自体は開始時の `recordDecisionAndSettle` で完遂されるため金銭不整合は起きないが、`onPlayerQuit` で `duel.settled = true` かつ `activeDuelsById.remove(matchId)` するため `settleCompletedDuel` が呼ばれず、`database.recordChinchiroResult` がスキップされる。
- **修正案**: `onPlayerQuit` で `duel` を確定終了させる際（未記録時のみ）にも `recordStatsAsync` を呼ぶ。

#### [P2-3] `CoinTossManager.acceptChallenge` が非同期ロック中に `LOCKING_HOLD` を予約していない
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/cointoss/CoinTossManager.java:515-583`
- **再現経路**: `lockingPlayers` でコイントス内二重開始は防いでいるが、`participationRegistry` への登録が `escrow.lockBoth` 完了後（L580-581, `ACTIVE_MATCH`）のため、非同期ロック中に他ゲーム側から `participationRegistry` 経由で予約が入る微小な競合窓が残る。
- **修正案**: `ChinchiroManager` と同様に `lockBoth` 実行前に `State.LOCKING_HOLD` を予約し、失敗時に解放する。

---

## 確認済み良好点

- **`[G8-M43-01]` / `[G8-M43-04]` チンチロ耐久精算**: `ChinchiroManager` は単一 5 倍 `lockGroup` 取得後、`DuelOutcome` 確定直後かつ `ChinchiroVisuals` 生成前に `escrow.recordDecisionAndSettle` を Write-Ahead 記録している（L752-763）。`groupPayoutsMinor` の 1x/2x/3x/5x/引分の合計は常に `10 * baseStakeMinor` で過不足なく、`onPlayerQuit`（L624-639）および `shutdown()`（L650-656）で一切返金しない。未確定中止（L719-727）のみ `cancelAndReleaseGroup` で解放しており仕様通り。
- **`[G8-M43-02]` ビリヤード直指定・8m ガード**: `BilliardManager.shootFromCommand`（L508-563）・`placeCueBallFromCommand`（L565-584）とも、同一ワールド＋8m 以内・`fugu.lounge.admin` かつ `stakeMinor == 0` かつソロ限定を正しく強制しており、引数なし `/lounge shoot` もライブゲージ（`AIMING -> CHARGING -> oscillatePower01`）に従う。`explicitYawDeg` の `Double.isFinite` 検証も実装済み。
- **`[G8-M43-08]` 手番タイムアウト**: ビリヤード 45 秒/打（超過ファウル・2 連続敗北・通常ショットでリセット）およびダーツ 30 秒/投（超過 MISS・2 連続敗北/脱落・通常投擲でリセット）とも境界値・連続カウンタ・リセット処理が正しく実装され、単体テストでも境界検証済み。
- **`[G8-M43-11]` チンチロ設定・UI 規約**: `maxStakeCoins(config)` が `config.maxWagerMinor() / 100L` を参照し、挑戦・受諾・ソロ全経路で `config.isDisallowedWorld` を遮断、セットアップ GUI タイトルも `LoungeTexts.guiTitle(...)` に統一済み。
- **`[G8-M43-13]` / `[G8-M43-14]` その他**: `BilliardManager` / `CoinTossManager` の戦績記録は `db.runAsync` で非同期化済み、`ChinchiroManager.onPlayerQuit` の `soloCooldownUntil.remove` 実装済み、`BilliardTableVisuals.despawnWorldEntities` は `world.getNearbyEntities(center, 6.0, 5.0, 6.0, ...)` の近傍走査へ改善済み、両マネージャーに `cancelPendingChallenge(UUID)` が実装済み。

---

## 2 巡目再検査結果

- **再検査日**: 2026-12-13
- **判定**: `PASS`（残存: P0 = 0 / P1 = 0 / P2 = 0、新規退行なし）

| 指摘ID | 状態 | 確認内容 |
|---|---|---|
| **P1-1** | 解消済み | `CoinTossManager.shutdown()`（L935-961）から `cancelAndReleaseBoth` を完全撤去。`!duel.settled` および `lockingPlayers` に対し `registryReleaseNonSettlement`（L218-226、`SETTLEMENT_PENDING` を保護）のみ実行。`CoinTossManagerTest.shutdownDoesNotReleaseEscrowHoldsForInFlightDuel` で回帰検証済み。 |
| **P1-2** | 解消済み | `DartManager.throwFromCommand`（L470-505）で `hasExplicitU != hasExplicitV` の片側指定を拒否。引数なし一般経路は `AIMING` → `lockAimForTiming()` で `TIMING` 遷移、`TIMING` → `timingImpact(...)`（`timingCursorAtTick` + `applyTimingScatter`）経由で投擲。`DartRuntimeTest.throwFromCommandWithoutArgsUsesTimingFlowAndRejectsPartialSpecs` で検証済み。 |
| **P1-3** | 解消済み | `BilliardManager.joinLobby`（L373-483）で同期 `RuntimeException`・`shuttingDown`/無効化・`!stillValid`・ロック失敗/NSF・他ゲーム参加中・オフラインの全 7 失敗/中断経路に `rollbackJoinLobbyReservations` を配置。挑戦者予約の generation 解放とホスト `LOCKING_HOLD -> LOBBY_SEATED` 復帰を `BilliardRuntimeTest` 2 件で検証済み。 |
| **P1-4** | 解消済み | `DartManager.leaveOrForfeit`（L419-428）の非ホスト `LOBBY` 離脱で `registryReleasePlayer`（`GameKind.DARTS` + `installId` + generation 確認）を追加、`despawnVisuals`（L215）でも `registryReleaseAll(session)` を呼出。`DartRuntimeTest.nonHostLobbyLeaveAndDespawnReleaseRegistryReservations` で検証済み。 |
| **P2-1** | 解消済み | `DartManager.handleForfeitOrElimination`（L1066）で `session.setState(State.AIMING)` 直後に `session.resetTurnClock(System.currentTimeMillis())` を追加。`DartRuntimeTest.forfeitInThreePlayerMatchResetsNextPlayerTurnClock` で検証済み。 |
| **P2-2** | 解消済み | `ChinchiroManager.onPlayerQuit`（L634）および `settleCompletedDuel`（L975, L1000）を `recordDuelStatsOnce`（L1003-1019、`duel.statsRecorded` ガード）へ統一。`ChinchiroManagerTest.playerQuitDuringRevealRecordsStatsExactlyOnce` で 1 回記録を検証済み。 |
| **P2-3** | 解消済み | `CoinTossManager.acceptChallenge`（L565-566）で `escrow.lockBoth` 前に双方へ `State.LOCKING_HOLD` を予約し、失敗/シャットダウン時は `registryReleaseForMatch`（L573-574）で解放、成功時は `registryMarkActive`（L621-622）で昇格。`CoinTossManagerTest.acceptChallengeReservesLockingHoldDuringAsyncEscrowLock` で検証済み。 |
