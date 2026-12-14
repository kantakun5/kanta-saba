# 独立パトロール監査報告: B-228a Phase 1（Lane 0A: 共通経済・DB・非 TOCTOU 耐久精算・受取権・単一参加予約・家具保護）

- **監査日**: 2026-12-13
- **監査担当**: 独立パトロール（Gemini 4 Neon / Read-Only）
- **対象ブランチ / Worktree**: `feat/b235-lounge-lifegame` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b235-lounge-lifegame`
- **参照正本**:
  - `docs/batches/B-228a-LOUNGE-BOARDGAME-HARDENING.md`（§2.1, §2.2, §2.4, §4, §5）
  - `docs/audits/2026-12-13-B-228a-B-235-design.md`（§0, §1.1〜§1.5）
- **監査対象実装（全 8 件）**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/db/LoungeDatabase.java`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/core/LoungeConfig.java`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/LoungeItems.java`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/LoungeProtectionListener.java`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/economy/LoungeEconomy.java`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/economy/LoungeClaimService.java`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/LoungeParticipationRegistry.java`
- **監査対象単体テスト（全 7 件）**:
  - `LoungeDatabaseLane0ATest.java`, `LoungeEconomyTest.java`, `WagerEscrowCoordinatorTest.java`, `LoungeClaimServiceTest.java`, `LoungeParticipationRegistryTest.java`, `LoungeProtectionListenerTest.java`, `CardGameManagerTest.java`（差分）

---

## 判定サマリー（最新: 3 巡目 Gate 1 最終確認）

- **最新判定（3 巡目 Gate 1 最終確認）**: **`PASS`**（`P0`: 0 件 / `P1`: 0 件 / `P2`: 0 件 ＋ 据置 Lane 0B 配線メモ 1 件）
  - 1 巡目 14 件および 2 巡目 6 件（計 20 件）の指摘がすべて実コード・回帰テスト付きで解消され、新規の競合・退行なし。Lane 0B 着手可。
- **2 巡目実績**: **`BLOCK`**（`P0`: 0 件 / `P1`: 2 件 / `P2`: 4 件 ＋ Lane 0B 配線メモ 1 件）
- **1 巡目実績**: **`BLOCK`**（`P0`: 6 件 / `P1`: 5 件 / `P2`: 4 件、計 15 件）

| 重要度 | 件数 | 主な領域 |
|---|---:|---|
| **P0（ブロッカー）** | 6 | 進行中対局の保持誤解放エクスプロイト、1v1 保持のグループ誤認による 2 倍払い＆市場口座流出、既存精算への脚追記による二重払い、起動ゲート事前開放＆`LoungeClaimService` ゲート未検査、受取権の無条件返金（コイン増殖）＆並行二重配送、`hasRecordedDecision` の DB 障害時 Fail-Open |
| **P1（重要）** | 5 | `lounge_wager_legs` の定期リトライ欠如（`TRANSFER_OUT` 滞留）、かまど `F` キー（`SWAP_OFFHAND`）投入抜け穴、`clearPlayer` の `SETTLEMENT_PENDING` 誤削除＆同期漏れ、Write-Ahead のメインスレッド同期 fsync ＆ DB スレッドでの Bukkit API 呼出し罠、`lockBoth` 2 人目 DB 失敗無視・`settlingPlayers` 参照カウント欠如・`currencyId` ハードコード |
| **P2（軽微・改善）** | 4 | `isDbFailure` の SQLite エラー判定漏れ、`LoungeClaimService` 遷移失敗無視＆並列配送、`INTENT` 未解決行の掃除＆`insertWagerTxIfAbsent` 化、Lane 0B 配線時の注意点 |

---

## 指摘一覧

### P0（ブロッカー：6 件）

#### [P0-1] `WagerEscrowCoordinator.recoverOpenHolds()` が進行中対局の `HELD` 保持を解放してしまう（対局中リログによる無リスク賭博エクスプロイト）
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:820-886`（特に `854-880`）
- **問題詳細**: `recoverPlayerOnJoin()` → `recoverOpenHolds(playerUuid, nowMs)` が、`lounge_wager_tx` で `HELD / INTENT / RELEASE_PENDING` の保持を検出した際、`hasRecordedDecision(tx.matchId())` しか検査せず、**当該 `matchId` が現在進行中（`activeEscrows` / `activeGroupEscrows` に存在、またはロック取得中）であるかを確認せずに即座に `RELEASE_PENDING → ledger.releaseHold()` を実行**している。
- **再現条件**:
  1. プレイヤー A・B が賭け対局を開始し、双方の保持が `HELD` になる（決着前のため `hasRecordedDecision == false`）。
  2. プレイヤー A が対局中（`RECONNECT_GRACE` 猶予内）に一度切断してすぐ再ログインする。
  3. ログイン時フックで `recoverPlayerOnJoin(playerA, nowMs)` が実行され、`recoverOpenHolds` が A の `HELD` 保持を即解放する。
  4. 対局続行中に賭け金が A へ返還され、A が敗北しても `captureHold` が失敗し無リスク賭博が成立する。
- **具体的修正方針**:
  - `hasActiveEscrow(tx.matchId())` に加え、`lockBoth` / `lockGroup` の実行中 `matchId` を追跡する `lockingMatches` セットを導入し、進行中・ロック中対局に属する `HELD` / `INTENT` 保持は `recoverOpenHolds` で絶対に解放せずスキップする。
  - 進行中対局のプレイヤーに対して `recoverPlayerOnJoin` を呼んでも保持が解放されない回帰テストを追加する。

#### [P0-2] `recordDecisionAndSettle` × `reconstructGroupSession` が 1v1 `lockBoth` 保持（相手＝勝者）をグループ保持（相手＝`escrowAccount`）と誤認し、勝者へ 2 倍支払い＆市場エスクロー口座から不正流出する
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:481-511, 1000-1029`（特に `1003-1009`）
- **問題詳細**:
  - `recordDecisionAndSettle` の Javadoc（482 行）は *"Usable for chinchiro / life-game / group matches alike"* と記載しているが、実装は `activeGroupEscrows.remove(matchId)` しか参照せず、見つからない場合に `reconstructGroupSession(matchId)` へフォールバックする。
  - `reconstructGroupSession`（1003 行）は `lounge_wager_tx` から `kind == "HOLD"` の行を復元する際、**`escrowAccount.equals(tx.opponentUuid())` を一切検証していない**。
  - 1v1 の `lockBoth` で作成された保持は `seller` が **相手プレイヤー本人**（`playerB` / `playerA`）であり `escrowAccount` ではない。にもかかわらず `recordDecisionAndSettle` が呼ばれると、`buildGroupPlan` が (1) 敗者保持を `CAPTURE_HOLD` して勝者へ直接 `stake` 入金し、さらに (2) 回収確定後に依存 `TRANSFER_OUT` で **`escrowAccount`（`SYSTEM_MARKET_ESCROW`）から勝者へもう 1 回 `stake` を送金**してしまう（§2.4-2「市場口座からの独立性・対局回収額上限」への致命的違反）。
- **再現条件**: `lockBoth(matchId, p1, p2, 10_000L, ...)` 後に `recordDecisionAndSettle(matchId, Map.of(p1, 20_000L, p2, 0L), ...)` を呼ぶ（Lane 0B でチンチロ等 1v1 ゲームをそのまま接続すると毎回発動する）。
- **具体的修正方針**:
  - `reconstructGroupSession(matchId)` に `escrowAccount.equals(tx.opponentUuid())` の検証を必須追加し、相手が `escrowAccount` でない保持からは絶対に `GroupEscrowSession` を復元しない。
  - 1v1 `lockBoth` 保持に対して決着記録＋精算を行う場合は、`activeEscrows`（および DB の 2 者相互 `HOLD`）を検出して 1v1 直接回収計画（`CAPTURE_HOLD`＋勝者 `RELEASE_HOLD`、`TRANSFER_OUT` なし）を構築するか、1v1 専用メソッドへ明確分離する。

#### [P0-3] `saveWagerSettlementPlan` の無条件 `INSERT OR IGNORE` により、既存精算（完了済み含む）への異結果再呼出しで新規 `TRANSFER_OUT` 脚が追記され、二重払い（`paidOut > capturedConfirmed`）が発生する
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/db/LoungeDatabase.java:1834-1865`、`fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:536-557, 691-705`
- **問題詳細**:
  - `LoungeDatabase.saveWagerSettlementPlan`（1838-1862 行）は、`lounge_wager_tx` への `INSERT OR IGNORE` の挿入結果（`executeUpdate() > 0`）を確認せず、無条件に全 `legs` を `INSERT OR IGNORE` している。
  - さらに `executeLegs`（695-698 行）が全脚完了して `matchId:settlement` を `SETTLED` にしても、元の `HOLD` 行（`matchId:grp-hold-*` / `matchId:hold-*`）の `state` が **`HELD` のまま永久に終端遷移しない**。
  - そのため、完了済み・決定済み `matchId` に対して異なる配当マップで `recordDecisionAndSettle` が再呼出しされると、(1) `HOLD` 行が `HELD` のままなので `reconstructGroupSession` が成功し、(2) `tx` 行は `INSERT OR IGNORE` で無視される一方、別 `leg_id` を持つ新 `TRANSFER_OUT` 脚（例：`matchId:p3:surplus` や `matchId:p3:win-1`）が既存の `CAPTURED` 済み `matchId:p3:capture` に依存する形で `INTENT` 挿入され、(3) `executeLegs`（667-672 行）がその新 `TRANSFER_OUT` を即発火して `escrowAccount` から二重出金する。
  - 副次障害として、完了済み全対局の `HOLD` 行が `listOpenWagerTx()` に永続残留し、再起動ごとに過去の全プレイヤーへ `queryOpenHolds` が実行され無限劣化する。
- **再現条件**: 3 人戦（P1・P2・P3、P3 敗北）で `recordDecisionAndSettle(matchId, {P1:20k, P2:10k, P3:0})` が完了（P3 の `capture` 脚が `CAPTURED`）した後、同じ `matchId` で `recordDecisionAndSettle(matchId, {P1:15k, P2:15k, P3:0})`（別 `sliceSeq` の `win-1` 脚が生成される）を再呼出しする。
- **具体的修正方針**:
  - `saveWagerSettlementPlan` は `tx` の `INSERT OR IGNORE` が実際に 1 行挿入した場合（`executeUpdate() > 0`）のみ `legs` を挿入し、`boolean` で初回挿入成否を返す。
  - `settleRecordedGroup` / `recordDecisionAndSettle` は最初に `db.findWagerTx(matchId + ":settlement")` を確認し、既存なら新計画を作らず `resumeRecordedSettlement(matchId, nowMs)` へ委譲する（既に `SETTLED` なら即 `SettleResult(true, false)`）。
  - 各 `CAPTURE_HOLD` / `RELEASE_HOLD` 脚の終端確定時、または `settlement` の `SETTLED` 遷移時に、対応する `HOLD` 行（`lounge_wager_tx`）も `SETTLED` / `RELEASED` へ遷移させる。

#### [P0-4] 起動金融ゲート（`acceptingFinancialOps`）が起動復旧完了前に開放される＆`LoungeClaimService` が金融ゲートを一切検査していない
- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/db/LoungeDatabase.java:655-686, 836-839`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:915-962`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/economy/LoungeClaimService.java:94-131, 165-223`
- **問題詳細**:
  1. `LoungeDatabase` コンストラクタ（839 行）が、起動時復旧（`recoverAllRecordedStates`）の前に **`this.acceptingFinancialOps = true;`** を設定している（§2.4-1「起動時は記録主体（オフラインを含む）との照合完了から順に再開する」・設計 §1.1「`migrate → recoverAllRecordedStates` 完了後にのみ開く」に違反）。
  2. `WagerEscrowCoordinator.recoverAllRecordedStates`（940-961 行）が、`recoverOpenHolds(player)` で `Unavailable` / `Error`（`report.confirmed() == false`）が返っても、**959 行で無条件に `db.completeStartupRecovery()` を呼んでゲートを開いてしまう**。
  3. `LoungeClaimService`（`purchase` / `registerPickupIntent` / `confirmPickupEntitled` / `beginRefund` / `deliverPending`）が `db.isAcceptingFinancialOps()` を一切検査しておらず、DB 障害（`markDbFailure`）や停止処理（`closeFinancialGate`）でゲートを閉じても家具購入・返金が素通りする。
- **再現条件**:
  - `new LoungeDatabase(path)` 直後（`recoverAllRecordedStates` 未実行）に `lockBoth` や `purchase` を呼ぶと受理される。
  - `CurrencyService` 不在状態で `recoverAllRecordedStates` を呼ぶと `confirmed == false` なのに `financialGateOpened == true` になる。
  - `db.markDbFailure("disk")` 後に `claimService.purchase(...)` を呼ぶとゲートで拒否されず DB・Ledger へ進む。
- **具体的修正方針**:
  - `LoungeDatabase` 初期状態は `acceptingFinancialOps = false` とし、`completeStartupRecovery()` 成功時のみ開く。
  - `recoverAllRecordedStates` は全対象プレイヤーで `report.confirmed() == true` を確認できた場合のみ `db.completeStartupRecovery()` を呼ぶ（未確認があれば閉じたまま `financialGateOpened = false` を返し再試行待ちとする）。
  - `LoungeClaimService` の全金融受付入口（`purchase` / `registerPickupIntent` / `beginRefund`）で `!db.isAcceptingFinancialOps()` を検査し、閉鎖時は即 `PayOutcome.SERVICE_UNAVAILABLE` を返す。

#### [P0-5] `LoungeClaimService.beginRefund` / `deliverPending` に状態遷移 CAS ガードが無く、配送済み家具への二重返金（コイン増殖）や並行二重付与が発生する
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/LoungeClaimService.java:165-223, 265, 326-347`、`fugu-lounge/src/main/java/dev/fugu/lounge/db/LoungeDatabase.java:2115-2127`
- **問題詳細**:
  1. **無条件返金（コイン増殖＋家具・返金の両取り）**: `LoungeDatabase.transitionClaimState`（2119 行）は `WHERE op_id = ?` のみで遷移元状態を一切検査しない。`LoungeClaimService.beginRefund(opId, nowMs)`（165-176 行）も現在状態や `sourceKind` を確認せず `REFUND_PENDING` へ上書きし、`moved` の真偽を無視して `resumeRefund` → `ledger.sourceRefund(...)` を実行する。結果、`DELIVERED`（配送済み）、`INTENT`（未課金）、`DELIVERING`（配送中）、`PICKUP`（無料回収）のいずれでも `sourceRefund` が発火し、**家具を持ったまま返金を受ける／未課金で返金を受ける** 脆弱性となる（§2.4-4 違反）。
  2. **並行配送の二重付与**: `deliverPending`（196-219 行）は `ENTITLED` と `DELIVERING` の両方を受け入れ、205 行の `transitionClaimState(opId, DELIVERING)` も CAS ではなく戻り値 `moved` も無視している。`/lounge claim` 連打や `deliverAllEntitled` と `retryDueClaims` の並走で 2 スレッドが同時に `deliverer.deliver(...)` を呼び、家具を二重付与しうる（さらに `LoungeItems.createPlaceableItem` には `opId` PDC が無いため、Paper 実実装で `ALREADY_GIVEN` をインベントリから識別できない）。
  3. **`DELIVERING` 滞留の定期復旧漏れ**: `retryDueClaims`（265 行）は `listClaimsByState(ClaimState.ENTITLED)` しか取得せず、`DELIVERING` でクラッシュ残留した受取権を定期復旧しない。
- **再現条件**:
  - 購入→`deliverPending` で `DELIVERED` になった `opId` に対して `beginRefund(opId, now)` を呼ぶと、家具が手元にあるのに `sourceRefund` が成功し `REFUNDED` になる。
  - 同一 `opId` へ `deliverPending` を 2 並列呼び出しすると、`deliverer.deliver` が 2 回呼ばれる。
- **具体的修正方針**:
  - `LoungeDatabase` に CAS 遷移 `compareAndTransitionClaimState(UUID opId, Set<ClaimState> expectedFrom, ClaimState target, long nowMs)`（`WHERE op_id = ? AND state IN (...)`）を導入する。
  - `beginRefund` は `sourceKind == PURCHASE` かつ `ENTITLED → REFUND_PENDING` の CAS 成功時（または既存 `REFUND_PENDING` の再開）のみ `sourceRefund` を実行し、`INTENT` / `DELIVERING` / `DELIVERED` / `REFUNDED` / `PICKUP` を明確拒否する。
  - `deliverPending` は `ENTITLED → DELIVERING` の CAS 成功（およびインプロセス `inFlightDeliveries` 排他）時のみ `deliverer.deliver` を呼ぶ。クラッシュ復旧時の二重付与防止として家具 PDC への `claim_op_id` 刻印契約（または `DELIVERING` 復旧手順）を定義し、`retryDueClaims` の対象へ `DELIVERING` も含める。

#### [P0-6] `WagerEscrowCoordinator.hasRecordedDecision()` が DB 障害時に Fail-Open（`false`）を返し、決定済み対局が一律返金されうる
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:985-998, 855, 1140, 1178`
- **問題詳細**:
  - `hasRecordedDecision(UUID matchId)` が `db.findWagerTx(matchId + ":settlement")` で `IOException` を捕捉した際に `return false;` を返している（995-997 行）。
  - DB 障害時に `cancelAndReleaseGroup` / `cancelAndReleaseBoth` / `recoverOpenHolds` が「未決定」と誤認して敗者保持の `releaseHold` を実行してしまう（Fail-Open）。
  - また 991-993 行に `WagerTxState.SETTLED` が含まれておらず、完了済み対局に対して `hasRecordedDecision` が `false` を返す。
- **再現条件**: 決定済み対局がある状態で DB 読取が `IOException` を起こした際に `cancelAndReleaseBoth` / `cancelAndReleaseGroup` / `recoverOpenHolds` が呼ばれる。
- **具体的修正方針**:
  - `IOException` 時は **Fail-Closed（`true` を返すか `IOException` を呼び出し側へ伝播して解放を即中止）** とし、`WagerTxState.SETTLED` も決定済み（`true`）に含める。

---

### P1（重要：5 件）

#### [P1-1] `WagerEscrowCoordinator` に `lounge_wager_legs` / `lounge_wager_tx` の定期リトライ経路が無く、回収確定後の `TRANSFER_OUT` 一時失敗が再起動まで永久滞留する
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:305-324, 536-557, 761-781, 1250-1379`
- **問題詳細**:
  - グループ精算で敗者 `CAPTURE_HOLD` 確定後に `TRANSFER_OUT` が一時失敗すると、`lounge_wager_legs` の `next_retry_ms` が更新されるだけで `lounge_pending_ops` には入らない。しかし `retryPendingOps(long nowMs)`（1250 行）は旧 `lounge_pending_ops` しか処理せず、`lounge_wager_legs` / `lounge_wager_tx` を一切リトライしない。
  - 敗者保持は既に `CAPTURED` されてオープン保持一覧から消えているため、プレイヤー再ログイン時の `recoverPlayerOnJoin`（`queryOpenHolds` 起点）でも拾われず、サーバー再起動まで配当が `escrowAccount` に閉じ込められる。
  - 1v1 の `settleWinner`（307-322 行）も `lounge_pending_ops` 経由で完遂した場合に `lounge_wager_legs` / `lounge_wager_tx` を `SETTLED` 更新しないため台帳が永遠に未完了のまま残る。
- **具体的修正方針**:
  - `retryDueWagerSettlements(long nowMs)` を実装して `retryPendingOps(nowMs)` に統合し、期限到来した未完了 `lounge_wager_legs`（`resumeRecordedSettlement`）および未完了 `RELEASE_PENDING` 行を定期再駆動する。
  - `recoverPlayerOnJoin` でも `queryOpenHolds` に加え、当該プレイヤーが関与する未完了 `lounge_wager_legs` / `lounge_wager_tx` を再開する。

#### [P1-2] `LoungeProtectionListener.onInventoryClick` が `F` キーオフハンド交換（`ClickType.SWAP_OFFHAND`）を見落としており、オフハンドの家具をかまどスロットへ投入できる
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/LoungeProtectionListener.java:287-310, 359-373`
- **問題詳細**: `onInventoryClick`（295-300 行）は `ClickType.NUMBER_KEY` しか確認しておらず、`ClickType.SWAP_OFFHAND`（`F` キーによるオフハンド交換）を検査していない。オフハンドに家具アイテムを持った状態でかまど・燻製器・溶鉱炉を開き、燃料または精錬スロット上で `F` キーを押すと `currentItem` / `cursor` / `hotbarSwapIsLounge` すべてが `false` となり、家具がかまどスロットへ投入される（`[G8-M43-03]` 抜け穴）。
- **具体的修正方針**: `event.getClick() == ClickType.SWAP_OFFHAND` かつ `event.getWhoClicked() instanceof Player player` の場合に `LoungeItems.isLoungeItem(player.getInventory().getItemInOffHand())` を検査し、`rawSlotInTop` ならキャンセルする。`LoungeProtectionListenerTest` に `SWAP_OFFHAND` ケースを追加する。

#### [P1-3] `LoungeParticipationRegistry.clearPlayer()` が `SETTLEMENT_PENDING` 予約を無条件消去する＆`subscribeUi` / 1 引数 `release` に同期漏れがある
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/LoungeParticipationRegistry.java:226-263`
- **問題詳細**:
  - `clearPlayer(UUID playerUuid)`（234-245 行、Javadoc に *"Full quit cleanup"* と記載）が、`reservations.remove(playerUuid)` を予約状態に関係なく無条件実行する。Lane 0B の `PlayerQuitEvent` がこれを呼ぶと、`SETTLEMENT_PENDING` / `LOCKING_HOLD` / `ACTIVE_MATCH` 中に切断→即再ログインしたプレイヤーの予約が消え、精算完了前に別卓へ多重参加できてしまう。
  - `subscribeUi`（254 行）と 1 引数 `release(UUID)`（226 行）に `synchronized` が無く、`clearPlayer` / `closeUi` / `tryReserve` との並行呼出しでレースが起きる。
- **具体的修正方針**:
  - 切断処理用 `handlePlayerQuit(UUID playerUuid)` を新設（または `clearPlayer` の契約を安全化）し、UI 購読・観戦のみ解除して `SETTLEMENT_PENDING` 等の精算・対局中予約は絶対に消去しない（`LOBBY_SEATED` のみ自動解放するか、各マネージャーの明示 `release(player, generation)` に委ねる）。
  - `subscribeUi` と `release(UUID)` へ `synchronized` を付与する。

#### [P1-4] Write-Ahead 書込みが呼び出し元（メインスレッド）で同期 fsync されている＆`LoungeClaimService` が DB スレッド上で `ItemDeliverer` を呼ぶスレッド境界違反
- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:212, 228, 238, 298, 380, 541, 719, 749, 840, 868, 891`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/economy/LoungeClaimService.java:200-219`
- **問題詳細**:
  - `WagerEscrowCoordinator` の `lockBoth` / `lockGroupStep` / `settleWinner` / `settleRecordedGroup` は `db.callAsync(...)` を使わず `db.upsertWagerTx` / `db.saveWagerSettlementPlan` を呼び出し元スレッド（Paper メインスレッド）で同期実行しており、`PRAGMA synchronous=FULL` の fsync と `LoungeDatabase` の `synchronized` 待ちでメインスレッドをブロックする（`[G8-M43-13]`・設計 §1.1 違反）。また `thenApply` 内で `.join()`（719, 749, 868, 891 行）を多用しており共通プール枯渇リスクがある。
  - 逆に `LoungeClaimService.deliverPending`（200, 207 行）は `db.callAsync` の `.thenCompose` 内（すなわち `fugu-lounge-db` 専用スレッド上）で `deliverer.hasSpace` / `deliverer.deliver` を呼んでいる。Lane 0B で Bukkit `Player.getInventory()` を触る実装を接続すると、非メインスレッドからの Bukkit API 呼出し例外＆DB 単一レーン閉塞を引き起こす。
- **具体的修正方針**:
  - `WagerEscrowCoordinator` の全 DB 操作を `db.callAsync(...).thenCompose(...)` へ非同期化し、コールバック内 `.join()` を `.thenCompose` へ置換する。
  - `LoungeClaimService` は `ItemDeliverer` 実行用のメインスレッド `Executor` を受け取るか、`ItemDeliverer.deliver` を `CompletableFuture<DeliveryOutcome>` 戻り値にして Bukkit メインスレッドへ安全に切替える契約へ改める。

#### [P1-5] `lockBoth` 2 人目 `HELD` 遷移失敗無視・`withSettlingPlayer` 参照カウント欠如・`currencyId` `"fugu_coin"` ハードコード・遷移失敗後の金融 API 続行
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:247, 289, 381, 574, 656-672, 711, 770, 974, 1034, 1091, 1381-1396`
- **問題詳細**:
  1. `lockBoth` 247 行が `tryTxTransition(txB, HELD, payB.operationId(), nowMs)` の戻り値を無視し、DB 記録失敗時も `LockResult.success()` を返してしまう（クラッシュ時に `holdB` の `hold_op_id` が空のままとなり `QUARANTINED` 化）。
  2. `withSettlingPlayer`（1381-1396 行）が `Set<UUID>`＋`boolean added` のため、同一プレイヤーへ 2 本以上の脚が並行実行されると先に完了した脚が `settlingPlayers` から早期削除する。また 664 行の `executeTransferLegs` 実行中に勝者側 UUID が `settlingPlayers` に入らない。
  3. `WagerEscrowCoordinator` 内 5 箇所（289, 381, 574, 974, 1034 行）で `"fugu_coin"` がハードコードされており、`LoungeEconomy.setCurrencyId` / リロードに追従しない（§2.4-1 金種記録要件）。
  4. `executeReleaseLeg`（711 行）・`executeTransferLegs`（770 行）・`releaseHoldTx`（1091 行）が `tryLegTransition` / `tryTxTransition` の失敗を無視して金融 API を呼んでいる。
- **具体的修正方針**:
  - `lockBoth` 247 行でも `tryTxTransition` 失敗時は双方保持をロールバックして失敗を返す。
  - `settlingPlayers` を `ConcurrentHashMap<UUID, AtomicInteger>` の参照カウント方式にし、`executeTransferLegs` の受取プレイヤーも保護対象に含める。
  - `Ledger` または設定サプライヤから現行 `currencyId` を取得して記録する。
  - DB 障害による遷移失敗時は金融 API 呼出しを中止する。

---

### P2（軽微・堅牢化・Lane 0B 注意点：4 件）

#### [P2-1] `LoungeDatabase.isDbFailure(SQLException)` の SQLite エラーコード・メッセージ判定漏れ
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/db/LoungeDatabase.java:2324-2333`
- **問題詳細**: `msg.contains("ioerror")` を探しているが `sqlite-jdbc` は `[SQLITE_IOERR]`（`ioerr`）を出力する。また `SQLITE_READONLY`（`readonly`）・`SQLITE_CANTOPEN`（`unable to open`）・`SQLITE_NOTADB`（`not a database`）も漏れており、DB 障害時に金融ゲートが閉じないケースがある。
- **具体的修正方針**: `ex.getErrorCode()` に加え `ioerr`, `readonly`, `cantopen`, `unable to open`, `not a database`, `protocol`, `busy` を判定に追加する。

#### [P2-2] `LoungeClaimService.confirmPickupEntitled` / `resumeCharge` の遷移失敗無視＆`deliverAllEntitled` の並列実行
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/LoungeClaimService.java:127-131, 226-241, 307-310`
- **問題詳細**: `confirmPickupEntitled`（129-130 行）および `resumeCharge`（307-310 行）が `transitionClaimState` の `false` を無視して `ENTITLED` 成功を返す。また `deliverAllEntitled`（226-241 行）は Javadoc「in claim order」に反し全件を並列投入しており、空きスロット 1 枠時に順序非決定・競合を生む。
- **具体的修正方針**: 遷移失敗時は失敗 `ClaimOutcome` を返し、`deliverAllEntitled` は `thenCompose` による順次直列実行へ改める。

#### [P2-3] `lockBoth` / `lockGroupStep` の `upsertWagerTx` による状態巻き戻しリスク＆`INTENT` 空 `hold_op_id` 行の滞留
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:212, 238, 380, 820-886`
- **問題詳細**: `upsertWagerTx` は衝突時に `state = INTENT` で上書きしうるため `insertWagerTxIfAbsent`（`LoungeDatabase:1697`）を使うべき。また `holdFunds` コールバック未到達クラッシュ後、起動復旧で `queryOpenHolds` が `Confirmed(empty)` を返しても `hold_op_id == ""` の `INTENT` 行が `lounge_wager_tx` に永久残留する。
- **具体的修正方針**: `lockBoth` / `lockGroupStep` で `insertWagerTxIfAbsent` を採用し、`recoverOpenHolds` で `Confirmed(empty)` かつ `hold_op_id == ""` の旧 `INTENT` 行（進行中対局外）を安全に整理できるようにする。

#### [P2-4] Lane 0B 配線時の確認・連携メモ
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/FuguLoungePlugin.java:66-67, 191-205, 221-262, 293-355`
- **詳細**: 現時点では `FuguLoungePlugin` が旧 2 引数 `new WagerEscrowCoordinator(economy.asLedger(), database)` のまま、`recoverAllRecordedStates` / `escrow.shutdown()` / `economy.reloadFromConfig(updated)` / `LoungeClaimService` / `LoungeParticipationRegistry` が未接続（Lane 0B スコープ）。Lane 0B では起動順（`new LoungeDatabase` → `recoverAllRecordedStates` → ゲート開放）、停止順（`escrow.shutdown()` → 各マネージャー停止 → `database.shutdown()`）、定期タスクへの `retryDueClaims`＋`retryDueWagerSettlements` 追加を漏れなく配線すること。

---

## 確認済み良好点（裏付けつき）

1. **SQLite WAL＋`PRAGMA synchronous=FULL` の完全維持**: `LoungeDatabase.java:2554-2561` で `WAL`・`synchronous=FULL`・`foreign_keys=ON`・`busy_timeout=5000` を固定し、`NORMAL` 混入はゼロ。`LoungeDatabaseLane0ATest.java:35-40` でも `synchronousMode() == 2` を機械検証済み。
2. **単一 DB スレッド＆`close()` ドレイン設計**: `LoungeDatabase.java:640, 2244-2277` で `fugu-lounge-db` 単一スレッド＋モニタ外 `awaitTermination(30s)` により、デッドロックせず全保留書込みをドレインしてからクローズする。
3. **v1→v2 無損失・冪等マイグレーション**: `LoungeDatabase.java:824-830, 2593-2814` で既存 `lounge_stats` / `lounge_installations` を壊さず列・テーブル追加をトランザクション実行し、再オープンでも冪等（`LoungeDatabaseLane0ATest.java:66-122`）。
4. **`OpenHoldsQueryResult` と `PayOutcome` の厳格分離**: `LoungeEconomy.java:83-208, 246-249, 442-485` で `Confirmed` / `Unavailable` / `Error` および 4 種 `PayOutcome` を分離し、デフォルト実装も安全側（`Unavailable`）。`setCurrencyId` / `reloadFromConfig`（46-58 行）も `volatile` 対応済み。
5. **グループ精算の敗者別スライス配分数学**: `WagerEscrowCoordinator.java:513-532, 559-629` で `Math.multiplyExact` / `Math.addExact` によるオーバーフロー検査と厳密整数スライス配分（各敗者 `CAPTURE_HOLD` 額 `==` 依存 `TRANSFER_OUT` 合計、丸め誤差ゼロ）を実装しており、上記 P0-2・P0-3 を修正すれば任意人数・部分回収失敗でも `paidOut <= capturedConfirmed` が成立する。
6. **停止時一律返金廃止と未知保持の `QUARANTINED` 隔離**: `WagerEscrowCoordinator.java:159-164, 845-850, 969-983` で停止時に一律返金を行わず、台帳未証明の旧保持を理由名一致で解放せず `QUARANTINED` 隔離する方針が実装されている。
7. **受取権の指数バックオフ上限 60s（回数破棄なし）と満杯時維持**: `LoungeClaimService.java:29, 84-87, 200-203, 209-214, 349-354` で上限破棄なし・満杯時 `ENTITLED` 維持・足元ドロップ削除廃止を確認。
8. **家具アイテム保護の基本イベント網羅**: `LoungeProtectionListener.java:153-158, 252-285, 312-331, 508-518` で `PrepareItemCraft` / `CraftItem` / `CrafterCraft` / `FurnaceBurn` / `InventoryDrag` / `InventoryMoveItem` / `BlockPlace` / `PlayerInteract(OFF_HAND)` を網羅（残る抜け穴は P1-2 の `SWAP_OFFHAND` のみ）。
9. **秘密情報の非出力**: 全監査対象ファイルで API キー・トークン・生例外メッセージのログ／DB 露出がないことを確認。

---

## 2 巡目独立パトロール結果（Gate 1 判定）

- **監査日**: 2026-12-13
- **前提確認**: 指揮官実行 `:fugu-lounge:test --rerun-tasks --no-daemon` 39 スイート / 302 テスト / 0 失敗 / 0 エラー / 0 スキップ（パトロール側は実装・テスト非編集、Gradle 非実行）。
- **判定**: **`BLOCK`**（`P0=0 / P1=0` 基準に対し、新規・残存 **`P1` 2 件** の是正が必要）
- **残存・新規件数**: **`P0`: 0 件 / `P1`: 2 件 / `P2`: 4 件**（＋据置 P2-4 配線メモ 1 件）

### 1 巡目指摘 全 14 件の解消確認表

| ID | 1 巡目指摘概要 | 2 巡目判定 | 実コード・回帰テスト裏付け |
|---|---|---|---|
| **P0-1** | `recoverOpenHolds` による進行中対局保持の誤解放 | **解消** | `WagerEscrowCoordinator.java:116, 190-192, 234-241, 469-476, 1189-1195, 1205-1209, 1286-1287`（`lockingMatches`＋`hasActiveEscrow` 保護）。テスト `WagerEscrowCoordinatorTest.java:808-857`。 |
| **P0-2** | 1v1 `lockBoth` 保持のグループ誤認（2 倍払い＆市場口座流出） | **主問題解消**（注: 新規 `P1-R2-2`） | `WagerEscrowCoordinator.java:678-682, 695-700, 716-739, 1519, 1551-1580`（`escrowAccount.equals(opponentUuid)` 厳格分離＋1v1 直接回収/引分計画）。テスト `WagerEscrowCoordinatorTest.java:860-913`。 |
| **P0-3** | `saveWagerSettlementPlan` の脚追記二重払い＆`HOLD` 行滞留 | **解消** | `LoungeDatabase.java:1839-1874`（`tx` 初回挿入時のみ `legs` 挿入し `boolean` 返却）、`WagerEscrowCoordinator.java:664-668, 769-773, 928, 973, 1005, 1042-1069, 1109`（既存精算再開＋元 `HOLD` 行の終端遷移）。テスト `WagerEscrowCoordinatorTest.java:916-948`。 |
| **P0-4** | 起動ゲート事前開放＆`LoungeClaimService` ゲート未検査 | **解消** | `LoungeDatabase.java:642, 656-686, 837-840`（初期 `false`→`completeStartupRecovery()` のみ開放）、`WagerEscrowCoordinator.java:1448-1488`（全員 `confirmed` 時のみ開放）、`LoungeClaimService.java:107-113, 124, 142, 161, 209, 259, 340, 375`（全入口ゲート検査）。テスト `WagerEscrowCoordinatorTest.java:951-986`、`LoungeClaimServiceTest.java:344-368`。 |
| **P0-5** | 受取権の無条件返金・並行二重配送・`DELIVERING` 滞留 | **解消**（注: `P2-R2-2`） | `LoungeDatabase.java:2125, 2159-2187`（CAS＋`listDueClaims` へ `DELIVERING` 追加）、`LoungeClaimService.java:80, 220-245, 262-272, 302-333, 386-388`（`PURCHASE`+`ENTITLED` 限定 CAS 返金、`inFlightDeliveries` 排他、配送 CAS）、`LoungeItems.java:21, 139-170`（`KEY_CLAIM_OP_ID` PDC）。テスト `LoungeClaimServiceTest.java:371-485`。 |
| **P0-6** | `hasRecordedDecision` の DB 障害時 Fail-Open＆`SETTLED` 漏れ | **解消** | `WagerEscrowCoordinator.java:1497-1511`（`SETTLED` 含む＋例外時 `markDbFailure`＆`true` 返却）。テスト `WagerEscrowCoordinatorTest.java:989-1014`。 |
| **P1-1** | `lounge_wager_legs` 定期リトライ欠如＆旧 1v1 脚未完了 | **解消**（注: `P2-R2-4`） | `WagerEscrowCoordinator.java:1338-1373, 1786-1848, 1855-1897, 1959, 2030`（`retryDueWagerSettlements` 統合、ログイン時脚再開、旧 `pending_ops` 完了時の脚/`HOLD` 終端化）。テスト `WagerEscrowCoordinatorTest.java:1017-1072`。 |
| **P1-2** | かまど `F` キー（`SWAP_OFFHAND`）投入抜け穴 | **解消** | `LoungeProtectionListener.java:296, 302-304, 313, 372, 376`。テスト `LoungeProtectionListenerTest.java:86-94`。 |
| **P1-3** | `clearPlayer` の `SETTLEMENT_PENDING` 誤削除＆同期漏れ | **解消** | `LoungeParticipationRegistry.java:226, 239-270, 279`（`handlePlayerQuit`/`clearPlayer` は `LOBBY_SEATED` のみ解除、`release(UUID)`・`subscribeUi` に `synchronized` 付与）。テスト `LoungeParticipationRegistryTest.java:145-176`。 |
| **P1-4** | メインスレッド同期 fsync ＆ DB スレッドでの `ItemDeliverer` 呼出し | **解消** | `WagerEscrowCoordinator.java` 全非同期経路を `db.callAsync`＋`thenCompose` 化（コールバック内 `.join()` 解消）、`LoungeClaimService.java:79, 91-95, 292-293, 316-318`（`deliveryExecutor` 分離）。テスト `LoungeClaimServiceTest.java:488-525`。 |
| **P1-5** | `lockBoth` 2 人目 `HELD` 失敗無視・`settlingPlayers` 参照カウント・`currencyId` 固定・遷移失敗続行 | **一部残存**（`P1-R2-1`） | 2 人目 `HELD` ロールバック（`317-333`）、`Ledger.currencyId()` 化（`LoungeEconomy.java:252-254, 317-319` / `WagerEscrowCoordinator.java:194-197`）、遷移失敗時中断（`951, 1021, 1238, 1626`）は解消。ただし `settlingPlayers` 実装に `P1-R2-1` の並行競合あり。 |
| **P2-1** | `LoungeDatabase.isDbFailure` の SQLite エラー判定漏れ | **解消** | `LoungeDatabase.java:2384-2409`（`baseCode = errorCode & 0xFF`＋`ioerr`/`readonly`/`cantopen`/`unable to open`/`not a database`/`protocol`/`busy` 追加）。 |
| **P2-2** | `confirmPickupEntitled`/`resumeCharge` 失敗無視＆`deliverAllEntitled` 並列化 | **解消** | `LoungeClaimService.java:164-170, 336-366, 438-445`（CAS＋`reloadOutcome`、直列 `deliverSequentially`）。テスト `LoungeClaimServiceTest.java:528-568`。 |
| **P2-3** | `upsertWagerTx`→`insertWagerTxIfAbsent`＆孤立 `INTENT` 掃除 | **解消**（注: `P2-R2-3`） | `WagerEscrowCoordinator.java:274, 305, 535, 1174-1176, 1279-1308`。 |

### 2 巡目新規・残存指摘一覧

#### P1（重要：2 件）

##### [P1-R2-1] `WagerEscrowCoordinator.settlingPlayers` の `AtomicInteger` 参照カウント競合（`remove(player, count)` の参照一致バグ）＆旧 `GROUP_TRANSFER` 経路での無条件 `remove`
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:112-113, 204-229, 1985-1986, 2025-2027, 2034-2051`
- **問題詳細**:
  1. `acquireSettling`（211-213 行）・`withSettlingPlayer`（2036-2038 行）が `computeIfAbsent(player, ...).incrementAndGet()` を行い、`releaseSettling`（224-227 行）・`withSettlingPlayer`（2041-2043, 2046-2048 行）が `count.decrementAndGet() <= 0` の後に `settlingPlayers.remove(player, count)` を実行している。`AtomicInteger` は `Object.equals` をオーバーライドしない（参照等価 `==`）ため、スレッド A が `decrementAndGet()` で `0` にした直後・`remove(player, count)` の前にスレッド B が同じ `count` を取得して `incrementAndGet()`（`0 -> 1`）しても、スレッド A の `remove(player, count)` が **現在値 `1` のカウンタごとマップから削除** してしまう。結果、精算進行中にもかかわらず `isSettling(player)` が `false` となり、後続の `lockBoth`/`lockGroup` がすり抜ける。
  2. `retryPendingOps` の `GROUP_TRANSFER` ループ（1985-1986, 2025-2027 行）が `acquireSettling`/`releaseSettling` ではなく `putIfAbsent(player, new AtomicInteger(1))`＋`finally` での無条件 `settlingPlayers.remove(op.playerUuid())` のまま残っており、並走する別精算の参照カウントを丸ごと消去する。
- **再現条件**: 同一プレイヤーに対して 2 つの精算（例: 定期リトライと現在精算、または並列脚の `whenComplete` と新規 `acquireSettling`）が同時境界で交差する、または旧 `GROUP_TRANSFER` リトライ中に別精算が `acquireSettling` する。
- **具体的修正方針**:
  - `settlingPlayers` を `ConcurrentHashMap<UUID, Integer>` に変更し、獲得は `settlingPlayers.merge(player, 1, Integer::sum)`、解放は `settlingPlayers.computeIfPresent(player, (k, v) -> v <= 1 ? null : v - 1)` へ統一する（キー単位の原子的ロックで競合ゼロ）。
  - `GROUP_TRANSFER` ループも `acquireSettling(List.of(op.playerUuid()))` / `releaseSettling(acquired)` を使用する。

##### [P1-R2-2] `recordDecisionAndSettle` の 1v1 分岐が検証・部分分配拒否の前に `activeEscrows.remove` している＆0-stake 1v1 で空 `holdOpId` 脚を DB に挿入する
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:678-682, 716-739`
- **問題詳細**:
  1. グループ分岐（669-676 行）は `validateGroupPayouts` の後に `activeGroupEscrows.remove` し `stake <= 0L` を即完了するが、1v1 分岐（678-682 行）は `settleOneVersusOneFromPayouts` を呼ぶ **前に** `activeEscrows.remove(matchId, escrow)` している。`settleOneVersusOneFromPayouts` が部分分配拒否（738 行 `SettleResult(false, true)`）または不正マップ（721/727 行 `IllegalArgumentException`、703 行の `.exceptionally` で握り潰し）になった場合、`activeEscrows` から生対局が消滅する一方、DB にも `:settlement` が記録されない。直後にプレイヤーが再ログインすると `recoverOpenHolds` が `hasActiveEscrow == false && hasRecordedDecision == false` と判定して **生対局の保持を誤解放** し、また後続の `settleWinner` 呼出しも `activeEscrows.remove == null` で無音スキップ（`SettleResult(true, false)`）となる。
  2. `lockBoth(..., stakeMinor = 0L, ...)` の 1v1 対局へ `recordDecisionAndSettle(matchId, Map.of(p1, 0L, p2, 0L), ...)` を呼ぶと、729 行 `payA == stake && payB == stake` に一致し、`settleDrawPlan` が空の `holdAOpId=""` / `holdBOpId=""` で `RELEASE_HOLD` 脚を DB に挿入して永続失敗リトライに陥る。
- **再現条件**: `lockBoth(matchId, p1, p2, 10_000L, ...)` → `recordDecisionAndSettle(matchId, Map.of(p1, 15_000L, p2, 5_000L), ...)` の直後に `recoverPlayerOnJoin(p1, ...)` または `settleWinner(matchId, p1, p2, ...)` を呼ぶ／あるいは `stakeMinor == 0L` の 1v1 で `recordDecisionAndSettle` を呼ぶ。
- **具体的修正方針**:
  - 1v1 分岐でも `stakeMinor <= 0L` を先に短絡し（`activeEscrows.remove` して `SettleResult(true, false)`）、`stakeMinor > 0L` の場合は入力検証と勝者/引分判定（部分分配なら拒否）を完了して実行が確定した後にのみ `activeEscrows.remove(matchId, escrow)` する（拒否時は `activeEscrows` に残したまま返す）。
  - 上記 2 ケース（部分分配拒否後の `hasActiveEscrow == true`＋再ログイン保護、および 0-stake 1v1 の `recordDecisionAndSettle`）の回帰テストを追加する。

#### P2（軽微・堅牢化：4 件）

##### [P2-R2-1] `executeLegs` の `executingSettlements.add(matchId)` 後に `try/catch` が無く、同期例外時に `matchId` が永久ロックされる
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:865-945`
- **詳細**: 865 行で `executingSettlements.add(matchId)` した後、868-943 行の構築処理に `try/catch` が無いため、同期例外発生時に 944 行の `whenComplete` へ到達せず `executingSettlements` に `matchId` が残留する。868-944 行を `try { ... } catch (RuntimeException | Error ex) { executingSettlements.remove(matchId); throw ex; }` で囲むこと。

##### [P2-R2-2] `LoungeClaimService.doDeliverPending` が `DELIVERING` 復旧時にも `hasSpace` を先行評価するため、最終 1 枠付与直後クラッシュ時に `ALREADY_GIVEN` 収束が遅れる
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/LoungeClaimService.java:291-307`
- **詳細**: インベントリ残り 1 枠へ家具付与直後（`DELIVERING` → `DELIVERED` 永続化前）にクラッシュすると、再ログイン時は満杯（`hasSpace == false`）となり `deliverer.deliver`（`ALREADY_GIVEN` 判定）が呼ばれない。`rec.state() == ClaimState.DELIVERING` の場合は `hasSpace` を飛ばして直接 `deliverAndMark` へ進めば、満杯でも即 `ALREADY_GIVEN -> DELIVERED` へ収束し、未付与＋満杯時も `deliverAndMark` 内の `NO_SPACE` 分岐で安全に `ENTITLED` へ戻る。

##### [P2-R2-3] `lockBoth` / `lockGroupStep` で `insertWagerTxIfAbsent` が `Boolean.FALSE`（重複 `matchId`）を返しても続行される
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:274-280, 305-312, 535-542`
- **詳細**: `if (insertedA == null)` のみ失敗扱いにしており、`Boolean.FALSE`（既存 `tx_id` 衝突）時に `holdFunds` と `txTransitionAsync(..., HELD)` が走って既存終端行を上書きしうる。`!Boolean.TRUE.equals(inserted)` で拒否すべき。

##### [P2-R2-4] `retryDueWagerSettlements` が全脚終端済み・`SETTLEMENT` 行のみ未終端のケースを拾わない
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/economy/WagerEscrowCoordinator.java:1788-1800`
- **詳細**: `listOpenWagerTx()` ループが `RELEASE_PENDING` のみ対象にしており、全脚が既に終端済みで `SETTLEMENT` 行の `SETTLED` 更新だけ一時失敗した対局が定期リトライで拾われない（起動・ログイン復旧では拾われる）。`"SETTLEMENT".equals(tx.kind()) && tx.nextRetryMs() <= nowMs` も `matches` に含めると盤石。

### 2 巡目で新たに確認できた良好点

1. **`LoungeClaimService` の排他・スレッド境界・ゲート全面統制**: `beginRefund` と `deliverPending` の競合が SQLite `BEGIN IMMEDIATE` 上の `compareAndTransitionClaimState` で厳密排他され、`ItemDeliverer` が `deliveryExecutor` 上でのみ実行されることを実コード（`LoungeClaimService.java:220-245, 292-333`）とテスト（`LoungeClaimServiceTest.java:371-525`）の両面で確認。
2. **`WagerEscrowCoordinator` の非同期化と `saveWagerSettlementPlan` の原子性**: メインスレッド同期 fsync および非同期コールバック内 `.join()` が一掃され、`saveWagerSettlementPlan` の初回挿入ガード＋元 `HOLD` 行終端遷移により二重払い・無制限滞留の双方を解消済み。
3. **`LoungeParticipationRegistry`・`LoungeProtectionListener`・`LoungeDatabase` の完治**: P1-2 (`SWAP_OFFHAND`)・P1-3 (`handlePlayerQuit` / `synchronized`)・P2-1 (`isDbFailure` エラーコード網羅)・P0-4 (起動ゲート初期閉鎖) はすべて退行なく綺麗に完了。

---

## 3 巡目独立パトロール結果（Gate 1 最終確認）

- **監査日**: 2026-12-13
- **前提確認**: 指揮官実行 `./gradlew.bat :fugu-lounge:test --rerun-tasks --no-daemon` 一発 BUILD SUCCESSFUL・全 PASS（回帰テスト 7 件追加済み。パトロール側は実装・テスト非編集、Gradle 非実行）。
- **最終判定（Gate 1）**: **`PASS`**
- **残存件数**: **`P0`: 0 件 / `P1`: 0 件 / `P2`: 0 件**（Lane 0B 配線メモ `P2-4` のみ次レーンへ引き継ぎ）

### 2 巡目指摘 全 6 件の解消確認表

| ID | 2 巡目指摘概要 | 3 巡目判定 | 実コード・回帰テスト裏付け |
|---|---|---|---|
| **P1-R2-1** | `settlingPlayers` の `AtomicInteger` 参照一致競合＆旧 `GROUP_TRANSFER` 無条件 `remove` | **解消** | `WagerEscrowCoordinator.java:112, 180-186, 203-227, 2003, 2042, 2049-2058`（`ConcurrentHashMap<UUID, Integer>` へ置換し、`merge(player, 1, Integer::sum)` / `computeIfPresent(..., value <= 1 ? null : value - 1)` へ統一。無条件 `remove` は全廃済み、`GROUP_TRANSFER` も `acquireSettling`/`releaseSettling` 使用）。テスト `WagerEscrowCoordinatorTest.java:1144-1238`（2 件）。 |
| **P1-R2-2** | `recordDecisionAndSettle` 1v1 分岐での `activeEscrows` 先行削除＆0-stake 1v1 空 `holdOpId` 脚挿入 | **解消** | `WagerEscrowCoordinator.java:676-681, 715-748`（`activeEscrows.get` で参照のみ行い、入力検証→`stake <= 0L` 短絡（脚なし `remove`）→引分/勝者確定分岐の後にのみ `activeEscrows.remove(matchId, session)` を実行。部分分配拒否時は生対局を維持）。テスト `WagerEscrowCoordinatorTest.java:1240-1293`（2 件）。 |
| **P2-R2-1** | `executeLegs` の `executingSettlements.add` 後 `try/catch` 欠如 | **解消** | `WagerEscrowCoordinator.java:874-958`（`try { ... } catch (RuntimeException | Error ex) { executingSettlements.remove(matchId); throw ex; }` で同期例外時の残留を防止）。 |
| **P2-R2-2** | `LoungeClaimService.doDeliverPending` の `DELIVERING` 復旧時 `hasSpace` 先行評価 | **解消** | `LoungeClaimService.java:291-296, 316-336`（`DELIVERING` 復旧時は `hasSpace` 事前判定をスキップして `deliveryExecutor` 上で `deliverAndMark` を直接呼び、`ALREADY_GIVEN` は即 `DELIVERED` 収束、未付与満杯時も `NO_SPACE -> ENTITLED` へ安全復帰）。テスト `LoungeClaimServiceTest.java:574-597`。 |
| **P2-R2-3** | `lockBoth` / `lockGroupStep` の `insertWagerTxIfAbsent` `Boolean.FALSE` 継続 | **解消** | `WagerEscrowCoordinator.java:272-278, 303-310, 533-540`（3 箇所すべて `!Boolean.TRUE.equals(inserted)` で拒否し、後続の `holdFunds` 呼出し・既存在行上書きを遮断）。テスト `WagerEscrowCoordinatorTest.java:1295-1324`。 |
| **P2-R2-4** | `retryDueWagerSettlements` が全脚終端済み `SETTLEMENT` 行を拾わない | **解消** | `WagerEscrowCoordinator.java:1809-1828, 1121-1130`（`"SETTLEMENT".equals(tx.kind()) && tx.nextRetryMs() <= nowMs` を回収対象へ追加し、`resumeRecordedSettlement` で全脚終端時に `SETTLED` へ収束）。テスト `WagerEscrowCoordinatorTest.java:1326-1353`。 |

### 新規競合・退行点検サマリー

- **参照カウント対称性**: `WagerEscrowCoordinator.java` 全体で `settlingPlayers` 操作は `acquireSettling` / `releaseSettling` / `withSettlingPlayer`（`merge`・`computeIfPresent`）のみに統一され、例外経路（`RuntimeException | Error`）および `whenComplete` / `finally` で漏れ・アンダーフローがないことを確認。
- **1v1 並行決定耐性**: `activeEscrows.get` → `settleOneVersusOneFromPayouts` 経路は重複呼出し時にも DB 側 `saveWagerSettlementPlan` の初回挿入ガード＋`executingSettlements` で冪等性を維持し、DB 再構築経路（`reconstructOneVersusOneSessionAsync`）とも整合。
- **スレッド境界**: `LoungeClaimService.deliverAndMark` は `DELIVERING` 直行経路を含め `deliveryExecutor` 上でのみ `ItemDeliverer.deliver` を呼んでおり、DB 専用スレッドへの逆流なし。
- **Gate 1 結論**: 最終監査 §2.4 の全 5 要件を満たし、`P0=0 / P1=0 / P2=0` で **Gate 1 `PASS`**。Lane 0B（既存ゲーム配線・`FuguLoungePlugin` 起動/停止/定期リトライ接続）へ進行可能。
