# 独立パトロール監査レポート: B-228a Lane 0B（Blackjack / Roulette）

- 監査日: 2026-12-13（3 巡目再検査実施）
- 対象: `fugu-lounge` ブラックジャック・ルーレット（3 巡目限定対象: 本番 3 ファイル / テスト 3 ファイル）
- 判定: **PASS**（3 巡目再検査・P0=0 / P1=0 / P2=0）
- 1 巡目指摘件数: P0: 2 件 / P1: 3 件 / P2: 2 件
- 2 巡目残存・新規指摘件数: P0: 3 件 / P1: 1 件 / P2: 1 件
- 3 巡目残存・新規指摘件数: **P0: 0 件 / P1: 0 件 / P2: 0 件**

---

## 指摘詳細

### P0（マージ不可・必須修正）

#### [P0-1] `RouletteManager.completeSpin` が非同期精算完了前に `SETTLEMENT_PENDING` 予約を即座に解除/上書きする
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteManager.java:1623, 1641-1650, 1668-1669, 1790-1795`
- **再現経路**:
  1. リアルコイン賭けのスピン完了時、`completeSpin`（L1623）が `settleRealPlayer` を呼び出し、`settlingPlayers.add(playerId)` と `registryMarkSettlement(playerId)`（`State.SETTLEMENT_PENDING`）を実行する（L1668-1669）。
  2. 非同期の `ledger` 決済・DB 記録が終わる前の**同一メソッド末尾**で、遅延退席者には `registryRelease(e.getKey())`（L1645）、残留着席者には `registryResetToLobby(seat.playerId(), rt.record.id())`（L1649）が即座に実行される。
  3. 一方、`settleRealPlayer` の非同期完了 `finally`（L1790-1795）では `settlingPlayers.remove(playerId)` のみ行い、レジストリを更新しない。
  4. 結果として、リアルコイン精算中にもかかわらず `SETTLEMENT_PENDING` が即座に消滅し、精算中の他ゲーム同時参加抑止・復帰契約が破綻する。
- **修正案**: `completeSpin` の L1645 / L1649 で `settlingPlayers.contains(pid)` のプレイヤーに対するレジストリ解放・降格を抑止し、`settleRealPlayer` 完了後（メインスレッド同期）に着席継続なら `LOBBY_SEATED` へ復帰、退席済みなら `registryRelease` を実行する。

#### [P0-2] `shutdown()` が進行中（ロック済み）ラウンドのホールドを一律返金（`releaseHold`）している
- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/blackjack/BlackjackManager.java:2447-2451, 2522-2555`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteManager.java:1824-1828, 1884-1916`
- **再現経路**:
  1. リアルコインでディール開始済み（ブラックジャック: `DEALING`〜`DEALER_DRAWING`）またはスピン中（ルーレット: `Phase.SPINNING`・当選番号確定済み）のロック状態のまま `shutdown()` を実行する。
  2. 両 Manager の `shutdown()` は `abortRuntimeSafely` を呼び出し、`roundId != null && !holds.isEmpty()` の全ホールドに対して一律 `ledger.releaseHold(...)`（失敗時は `PendingOpKind.RELEASE_HOLD` を永続化）と日次賭け額ロールバックを行う。
  3. すでに精算開始済み（`activeRoundHolds` クリア済み）のラウンドは返金されないが、ロック中ラウンドへの一律返金が残存しており、`shutdown()` に関する回帰テストも未整備。
- **修正案**: 当選番号が確定しているルーレットの `SPINNING` 中は `shutdown()` で確定精算し、ブラックジャックのロック中ラウンドも一律返金せず確定精算または仕様に沿った保全処理へ統一する。あわせて両 Manager に `shutdown()` 回帰テストを追加する。

---

### P1（修正推奨・仕様抜け）

#### [P1-1] `[G8-M43-09]` 着席後の操作および Bridge 入口で同一ワールド・距離・禁止ワールド検証が抜けている
- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteManager.java:806-1034`（`setMode`, `placeBet`, `removeBet`, `undoBet`, `clearBets`, `rebet`, `doubleBets`, `resetPracticeChips`, `spin`）
  - `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteCompanionBridge.java:132-151, 277-282, 350-360`（`openForPlayer`, `dispatchAction`, `isWithinDistance`）
  - `fugu-lounge/src/main/java/dev/fugu/lounge/blackjack/BlackjackManager.java:693-766, 880-912`（`undoOrRebet`, `dealOrReady`）
- **再現経路**:
  1. ルーレットで `seatOrOpen` 後に 1 ベット配置（`totalStagedCoins() > 0` のため自動退席対象外）した状態で、12m 超遠方・別ワールド・禁止ワールド（`fugu_raid_*` 等）へ移動する。
  2. `RouletteCompanionBridge.dispatchAction`（L278）は `seatedHere == true` のとき距離/ワールド検査をスキップし、`RouletteManager.placeBet` / `rebet` / `doubleBets` / `spin` / `setMode` も `canPlayerEnterTable` を呼ばないため遠隔・禁止ワールドから操作・スピン開始が通る。また `openForPlayer`（L132）と `isWithinDistance`（L350）に禁止ワールド検査がない。
  3. ブラックジャックでも `undoOrRebet`（L693）と `dealOrReady`（L880）に `canPlayerEnterTable` 検証がなく、着席後の遠方/別ワールド/禁止ワールドからのリベット・ディール開始が通る。
- **修正案**: `RouletteManager` のベット・モード・スピン各入口、`BlackjackManager` の `undoOrRebet` / `dealOrReady`、`RouletteCompanionBridge.openForPlayer` / `dispatchAction` に `canPlayerEnterTable`（同一ワールド・12m 以内・禁止ワールド拒否）を適用する。

#### [P1-2] `BlackjackManager` でも `SETTLEMENT_PENDING` が非同期精算完了時に更新されず `resetRoundToBetting` と競合する
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/blackjack/BlackjackManager.java:2198-2206, 2228-2229, 2401-2405`
- **再現経路**:
  1. `settleRealPlayer`（L2229）で `registryMarkSettlement(playerId)` を実行するが、非同期完了 `finally`（L2401-2405）では `settlingPlayers.remove(playerId)` のみでレジストリを遷移させない。
  2. `AnimStage.RESULT` 中に他プレイヤーの `betOnSeat` / `dealOrReady` 等で `resetRoundToBetting`（L2198-2206）が走ると、`settlingPlayers.contains(pid)` を確認せず `leaveSeatInternal`（`registryRelease`）や `registryResetToLobby` を実行し、精算未完了中に `SETTLEMENT_PENDING` を上書き/解放してしまう。
- **修正案**: `resetRoundToBetting` では精算中プレイヤーのレジストリ遷移を抑止し、`settleRealPlayer` 完了時に着席状態に応じて `LOBBY_SEATED` 復帰または `registryRelease` を実行する。

#### [P1-3] `registryReserve` の成否未確認、および `shutdown` / `rt == null` 経路での `registryRelease` 漏れ
- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/blackjack/BlackjackManager.java:215-221, 408-410, 683-685, 1162-1164, 2507`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteManager.java:222-228, 417-419, 761-763, 781-783, 1876`
- **再現経路**:
  1. `betOnSeat`（L684）および `seatOrOpen`（L762）はエンジン着席後に `registryReserve` を呼び出し、`registry.tryReserve(...)` の戻り値を無視している。他ゲーム予約と競合してもエラーにならず、テーブル着席とレジストリ状態が乖離する。
  2. `abortRuntimeSafely`（BJ L2507 / RL L1876）や `rt == null` フォールバック（BJ L409, L1163 / RL L418, L782）で `playerToInstall.remove` のみ実行し `registryRelease(pid)` を呼んでいない。
- **修正案**: 着席確定前に `tryReserve` の成否を検証し、失敗時は着席拒否（`OTHER_MATCH`）を返す。`abortRuntimeSafely` および `rt == null` 経路でも `registryRelease(pid)` を呼ぶ。

---

### P2（軽微・改善）

#### [P2-1] `[G8-M43-14]` `BlackjackManager.handlePlayerQuit` で `practiceChipsByPlayer` 削除直後にエントリが再登録される
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/blackjack/BlackjackManager.java:399, 412-417, 2158-2160, 2758-2760`
- **再現経路**: 練習モードでベット配置済みのプレイヤーが切断すると、`handlePlayerQuit`（L399）で `practiceChipsByPlayer.remove(playerId)` した直後に L417 → `leaveSeatInternal`（L2759）が `practiceChipsByPlayer.put(pid, practiceChips(pid) + refundPractice)` を実行し、オフラインプレイヤーのキャッシュが初期チップ＋返金額で再作成される。ロック中切断後の練習勝利精算（L2159）でも同様に再登録される。
- **修正案**: `handlePlayerQuit` のキャッシュ削除を `leaveSeatInternal` 呼び出し後に移動し、切断済みプレイヤーの練習勝利精算では `practiceChipsByPlayer` へ書き戻さない。

#### [P2-2] `[G2-M11-04]` `RouletteCompanionBridge` の同一テーブル再オープン時 CLOSE 競合と Bridge 統合テスト不足
- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteCompanionBridge.java:77-80, 260-269, 284`
  - `fugu-lounge/src/test/java/dev/fugu/lounge/roulette/RouletteCompanionBridgeTest.java:16-45`
- **再現経路**: `shouldCloseSubscription` は `installId` の一致または空文字（`""`）のみで判定するため、同一テーブル `"tbl-1"` を閉じて即座に再オープンした際に旧画面の `ACT_CLOSE("tbl-1")` や空 `installId` の `ACT_CLOSE("")` が遅延到着すると、新世代の UI 購読（`uiGenerationByPlayer`）を閉じてしまう。また `RouletteCompanionBridgeTest` は `LoungeParticipationRegistry` を直接検証するのみで、`RouletteCompanionBridge` の `openForPlayer` → `ACT_CLOSE` 実経路をテストしていない。
- **修正案**: クローズ要求に世代番号を含めるか空 `installId` での無条件クローズを抑止し、`RouletteCompanionBridge` 実経路の回帰テストを追加する。

---

## 確認済み良好点

- **`[G8-M43-10]` ロールバック実 UUID**: `RouletteManager.ActiveHold` が `playerUuid` を保持し、`releaseLockedHoldsRollback`（L2157）で `new UUID(0L, 0L)` ではなく実プレイヤー UUID を `PendingOpRecord` へ記録している。`RouletteWorldInteractionTest.releaseLockedHoldsRollbackRecordsRealPlayerUuid` で回帰確認済み。
- **`[G8-M43-14]` 近傍 Entity 走査**: `BlackjackTableVisuals.despawnWorldEntities`（L611-624）および `RouletteTableVisuals.despawnWorldEntities`（L447-460）が `world.getEntitiesByClasses` を廃止し、`world.getNearbyEntities(center, 6.0, 5.0, 6.0)` へ移行済み。
- **`[G8-M43-09]` 自動退席・強制退席ガード**: 未ベット・非ロック・非精算中シートに対する `120秒` 無操作 / `12m` 超 / 別ワールドでの自動退席（`shouldAutoUnseat` / `tickIdleAutoUnseat`）、およびベット済み・ロック中・精算中を保護する `forceUnseatNonLockedPlayers` ガードが両 Manager で実装・単体テスト済み。
- **`[G2-M11-04]` 画面閉鎖の非離脱保証**: `RouletteCompanionBridge` の `ACT_CLOSE` は着席離脱や返金を一切行わず、別テーブル由来の陳腐 `CLOSE` を無視して UI 購読のみを閉じる構造になっている。

---

## 2 巡目再検査結果

- **再検査日**: 2026-12-13（難所再検査・Read-Only）
- **判定**: **BLOCK**
- **残存・新規指摘件数**: **P0: 3 件 / P1: 1 件 / P2: 1 件**

### 1 巡目指摘の解消状況サマリー

| 1 巡目 ID | 状態 | 概要 |
|---|---|---|
| P0-1 / P1-2 | **未解消＋新規退行** (`[R2-P0-1]`) | `completeSpin` / `resetRoundToBetting` / `leaveSeatInternal` の `settlingPlayers` ガードは追加されたが、非同期スレッド境界違反・無差別 `registryRelease` による他ゲーム予約破壊・ルーレット精算中離席の即時破棄が残存/発生 |
| P0-2 | **主幹解消・残存あり** (`[R2-P1-1]`) | ルーレット `SPINNING` および BJ 確定フェーズの確定精算＋`inFlightFutures` 待機＋未決定ラウンド分離＋回帰テストは実装済み。`shutdown()` テーブルループの例外隔離と `ExecutionException` 継続処理が未整備 |
| P1-1 | **解消済み** | `RouletteManager` 10 入口、`RouletteCompanionBridge` (`openForPlayer` / `dispatchAction` / `isWithinDistance`)、`BlackjackManager` (`betOnSeat` / `undoOrRebet` / `setPracticeMode` / `dealOrReady`) すべてに同一ワールド・12m・禁止ワールド検証を適用済み |
| P1-3 | **新規退行** (`[R2-P0-2]`) | `tryReserve` 事前検証へ移動したが、`seatPlayer` / `placeBet` 失敗時に予約をロールバックせず返却し、満席クリック等で永久 `OTHER_MATCH` ロックアウトを引き起こす |
| P2-1 | **主幹解消・軽微残存** (`[R2-P2-1]`) | `handlePlayerQuit` のキャッシュ削除順序移動と `!isDisconnected` ガードは実装済み（`abortRuntimeSafely` の切断者書き戻し・直接回帰テストのみ残存） |
| P2-2 | **新規退行** (`[R2-P0-3]`) | `openBaseGeneration` がクライアントへ未送信の内部連番のため実クライアントの `ACT_CLOSE` が恒常的に拒否される。テストもリフレクション注入で実経路を回避 |

### 2 巡目 残存・新規指摘詳細

#### [R2-P0-1] `SETTLEMENT_PENDING` 完了処理の非同期スレッド境界違反・無差別 `registryRelease` による他ゲーム予約破壊・ルーレット精算中離席の即時破棄
- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/blackjack/BlackjackManager.java:243-263, 417-423, 718, 908, 1193-1197, 2428-2460`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteManager.java:250-266, 447-451, 802-816, 829-1084, 1842-1868`
- **問題点**:
  1. **無差別 `registryRelease(pid)` による他ゲーム予約破壊**: 両 Manager の `registryRelease(pid)`（BJ L243-248 / RL L250-255）は `reservationOf(pid)` の現在世代をそのまま `registry.release(pid, res.generation())` へ渡しており、`GameKind`・`installId`・期待世代を一切照合しない。特に `BlackjackManager.handlePlayerQuit`（L417-422）は BJ 未着席（`installId == null`）でも `registryReleaseIfNotSettling(playerId)` を呼ぶため、ルーレットやポーカー等で進行中/精算中のプレイヤーが切断すると BJ 側ハンドラが他ゲームの `ACTIVE_MATCH` / `SETTLEMENT_PENDING` 予約を破壊する。`rt == null` 経路（BJ L1195 / RL L805）も同様に他ゲーム予約を誤解放し得る。
  2. **ルーレット精算中離席・切断での `SETTLEMENT_PENDING` 即時破棄**: `RouletteManager.completeSpin` 内の `finishSpin()` によりフェーズは `RESULT`（`isPlayerLockedInSpin == false`）へ遷移する。非同期精算完了前にプレイヤーが `unseatPlayer`（L815）または `handlePlayerQuit`（L451）を実行すると即座に退席成功し、`registryReleaseIfNotSettling` ではなく `registryRelease(playerId)` を直接呼ぶため `SETTLEMENT_PENDING` が即座に消滅する。直後に他ゲームへ着席すると、遅れて完了した `finishDb`（L1852）が無差別 `registryRelease(playerId)` で新ゲームの予約まで破壊する。
  3. **非同期スレッドからの非スレッドセーフ構造体アクセス＆競合**: 両 Manager の `settleRealPlayer` は `finishDb` を `runTaskAsynchronously`（RL L1861 / BJ L2452）で非同期実行し、`finally` 内（非同期スレッド上）でメインスレッド専用の `HashMap`（`runtimesByInstall` / `playerToInstall`）および非スレッドセーフな `engine`（`isSeated` / `findSeatByPlayer`）へ直接アクセスしている（RL L1856 は `notifyTableUpdated` のみ `runOnMain`、BJ は `runOnMain` なし）。さらに `settlingPlayers.remove(playerId)` をレジストリ遷移より先に実行し、`registryResetToLobby`（release + reserve の非原子的 2 ステップ・戻り値無視）を呼ぶ。BJ L2439 は精算元 `installId` すら保持せず `playerToInstall.get(playerId)` を参照するため別テーブル予約を誤更新し得る。加えて、着席継続中プレイヤーの `RouletteManager.placeBet/rebet/doubleBets/spin/setMode`（L829-1084）や `BlackjackManager.undoOrRebet/dealOrReady`（L718, L908）に `settlingPlayers` ガードがなく、精算完了前に次ラウンドが `ACTIVE_MATCH` 化すると旧ラウンドの `finishDb` が `LOBBY_SEATED` へ降格させ得る。
- **修正案**:
  - `registryRelease` を `GameKind`・`installId`・（精算時は `registryMarkSettlement` 時点で取得した）期待世代の一致時のみ解放する形へ改め、`BlackjackManager.handlePlayerQuit` の `installId == null` 分岐で他ゲーム予約を触らないようにする。
  - `RouletteManager.unseatPlayer`（L815）および `handlePlayerQuit`（L451）を `registryReleaseIfNotSettling` へ統一する。
  - 両 Manager の `settleRealPlayer` で精算完了後の状態判定・レジストリ遷移・`settlingPlayers.remove` をメインスレッド（`runOnMain`、シャットダウン時は同期）へ集約し、BJ でも精算元 `installId` と期待世代を保持・照合する。着席後のベット/開始入口にも `settlingPlayers` ガードを追加する。

#### [R2-P0-2] `tryReserve` 事前検証後のエンジン失敗時にレジストリ予約がロールバックされない（永久ロックアウト）
- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteManager.java:776-784`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/blackjack/BlackjackManager.java:695-704`
- **再現経路**:
  1. ルーレットの満席テーブル（6 名着席済み）を未着席の 7 人目がクリックして `seatOrOpen` を呼ぶと、L777 で `registryReserve` が成功して `LOBBY_SEATED` 予約が作成された後、L780 の `rt.engine.seatPlayer(...)` が `TABLE_FULL` で失敗し、L782-784 が予約を解放せずそのまま返却する。
  2. ブラックジャックでも `betOnSeat` で `existingSeat.isEmpty()` かつ `amountCoins > maxRoundCoins`（L696 前に未検証）等のケースで L696 の `registryReserve` 成功後に L700 の `rt.engine.placeBet(...)` が失敗し、L702-704 が予約を解放せず返却する。
  3. `playerToInstall` にも `rt.engine` にも未登録のまま予約だけ残留するため、自動退席・`forceUnseatNonLockedPlayers`・（RL では `installId == null` で早期 return する）`handlePlayerQuit` でも回収されず、プレイヤーは全ラウンジゲームから永久に `OTHER_MATCH` で締め出される。
- **修正案**: 新規に `registryReserve` した直後の `seatPlayer` / `placeBet` が `!res.ok()` で失敗した場合、必ず取得した世代（または所有一致）で `registryRelease` を実行してロールバックし、回帰テストを追加する。

#### [R2-P0-3] `RouletteCompanionBridge` の `openBaseGeneration` がクライアントへ未送信のため実クライアントの `ACT_CLOSE` が恒常的に拒否される
- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteCompanionBridge.java:53-55, 103-128, 194-205, 316-321, 342-344`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteManager.java:2063-2100`
  - `fugu-lounge/src/test/java/dev/fugu/lounge/roulette/RouletteCompanionBridgeTest.java:56-85`
- **再現経路**:
  1. `openForPlayer`（L195-196）は `RouletteCompanionBridge` 内部専用カウンタ `openGenerationSequence.incrementAndGet()`（全プレイヤー共有、1 以上）を `openBaseGenerationByPlayer` へ保存するが、直後に送信する `WireSnapshot`（`RouletteManager.buildSnapshotForViewer` L2067-2100）にはこの値が含まれない（送信されるのは別系列のプレイヤー単位 `bannerSeq` のみ）。
  2. 実クライアントが画面閉鎖時に `ACT_CLOSE`（`longArg == 0L`、あるいは仮に `bannerSeq` を返しても `openGenerationSequence` と不一致）を送ると、`dispatchAction`（L319）→ `handleCloseAction` → `shouldAcceptClose`（L111: `actionGeneration >= openBaseGeneration`）が `0 >= 1`（または `bannerSeq < globalSeq`）で常に `false` となる。
  3. 結果、実クライアントからの画面閉鎖が一切受理されず、`openInstallByPlayer` / `uiGenerationByPlayer` が解放されないまま `pushTableSnapshotToViewers` が閉鎖済みクライアントへ S2C スナップショットを送り続ける。
  4. `RouletteCompanionBridgeTest.staleGenerationCloseAfterReopenIsRejectedCurrentGenerationAccepted`（L56-85）は `openForPlayer` / `dispatchAction` を通さずリフレクション（`mapOf(bridge, ...)`）で偽の `5L` を直接注入しているため、このプロトコル不整合を検知できていない。
- **修正案**: クライアントが実際に受信・返送できる値（例: `openForPlayer` で送信した `WireSnapshot.bannerSeq()` を `openBaseGenerationByPlayer` に記録し、クライアント側の `ACT_CLOSE` に同 `bannerSeq` を載せる、または `FLR1`/`FLC1` 契約に明示的な `openGeneration` を追加して送受信を一致させる）に統一し、`openForPlayer` → `WireSnapshot` → `dispatchAction(ACT_CLOSE)` の実経路を通す回帰テストへ差し替える。

#### [R2-P1-1] `shutdown()` テーブルループの例外隔離欠如および `inFlightFutures` 待機 `ExecutionException` 即時中断
- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/blackjack/BlackjackManager.java:2502-2542`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteManager.java:1886-1925`
- **再現経路**:
  1. 両 Manager の `shutdown()` のテーブル走査ループ（BJ L2504-2516 / RL L1888-1895）に `try/catch` がなく、1 テーブル目の `completeSpin` / `tickDealerDrawing` / `abortRuntimeSafely` で予期しない `RuntimeException`（シャットダウン中のビジュアル・サウンド・DB・Ledger 同期例外等）が発生すると、後続テーブルの確定精算・未決定ホールド解放・`inFlightFutures` 待機・ビジュアル撤去がすべて中断される。
  2. `inFlightFutures` 待機ループ（BJ L2530 / RL L1909）が `catch (Exception ignored) { break; }` となっているため、1 件の `ExecutionException` で即座にループを抜け、待機中に追加された後続 future を待たずに終了する。
- **修正案**: 各テーブルの確定精算・`abortRuntimeSafely`・ビジュアル撤去を個別に `try/catch (RuntimeException)` で隔離してログ出力しつつ全テーブル完走を保証し、`inFlightFutures` 待機では `TimeoutException` / `InterruptedException` のみ `break`（`ExecutionException` は残時間内でループ継続）とする。

#### [R2-P2-1] `abortRuntimeSafely` 切断者書き戻し・確定精算後の誤警告・回帰テスト実効性ギャップ
- **箇所**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/blackjack/BlackjackManager.java:2515, 2570, 2583`
  - `fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteManager.java:1894`
  - `fugu-lounge/src/test/java/dev/fugu/lounge/blackjack/BlackjackWorldInteractionTest.java:780-794`
- **詳細**:
  - `BlackjackManager.abortRuntimeSafely`（L2570, L2583）は `!isDisconnected(pid)` を見ずに `practiceChipsByPlayer.put(...)` するため、切断中 `pendingLeavePlayers` が残るテーブル撤去（`despawnVisuals`）時にオフラインキャッシュが再登録される。
  - 両 Manager の `shutdown()` は確定精算直後にも `abortRuntimeSafely(rt, "サーバー停止のため...中断しました。")` を呼ぶため、正常精算済みプレイヤーへ「中断しました」警告チャットが送られる（確定精算済みテーブルには `reasonJp = null` を渡すのが適切）。
  - `BlackjackWorldInteractionTest.quitReleasesPracticeAndChipSelectionCaches`（L780-794）は練習ベット未配置のまま `handlePlayerQuit` を呼んでおり、P2-1 の実経路を検証していない。また、BJ の `SETTLEMENT_PENDING` 維持・RL 精算中 `unseatPlayer`/`handlePlayerQuit`・`tryReserve` 失敗時ロールバック・着席後の遠隔操作拒否についても直接回帰テストを追加するのが望ましい。

---

## 3 巡目再検査結果

- **再検査日**: 2026-12-13（難所再検査・XHigh・Read-Only コード監査）
- **判定**: **PASS**
- **残存・新規指摘件数**: **P0: 0 件 / P1: 0 件 / P2: 0 件**

### 2 巡目指摘 5 件の解消確認

| 2 巡目 ID | 状態 | 検証根拠 |
|---|---|---|
| `[R2-P0-1]` | **解消済み** | 両 Manager の `settleRealPlayer` 完了側（BJ L2487-2504 / RL L1913-1929）が `registryFinish` をメインスレッド（`runTask`、プラグインなし/停止時のみ同期）へ集約し、`registryAfterSettlement`（世代・`GameKind`・`installId` 一致検証→着席継続は `LOBBY_SEATED` 復帰・離席は解放）実行後に `settlingPlayers.remove` を実施。`registryRelease` は `GameKind`＋`installId`＋世代一致時のみ解放（BJ L252-260 / RL L259-267）、BJ 未着席 `handlePlayerQuit`（L451-456）は他ゲーム予約へ非干渉。RL `unseatPlayer`（L844, L854）・`handlePlayerQuit`（L473, L484）は `registryReleaseIfNotSettling` へ統一済み。RL 全操作入口（`seatOrOpen`/`setMode`/`placeBet`/`removeBet`/`undoBet`/`clearBets`/`rebet`/`doubleBets`/`resetPracticeChips`/`spin`、L794-1131）および BJ 全操作入口（`betOnSeat`/`undoOrRebet`/`setPracticeMode`/`dealOrReady`、L661-964）すべてに `settlingPlayers` ガードを確認。 |
| `[R2-P0-2]` | **解消済み** | `RouletteManager.seatOrOpen`（L810-823）および `BlackjackManager.betOnSeat`（L728-743）が「未着席かつ既存予約なし」の新規予約時のみ `reservedHere = true` を立て、直後の `seatPlayer` / `placeBet` 失敗時に `registryRelease(pid, rec.id())` で所有・世代一致解放する実装を確認。同卓既存予約の誤消去および他ゲーム予約への干渉なし。 |
| `[R2-P0-3]` | **解消済み** | `RouletteCompanionBridge.openForPlayer`（L192-203）が実送信 `WireSnapshot.statusBannerSeq()` を `openBaseGenerationByPlayer` に記録し、`dispatchAction`（L342-343）も `currentBannerSeq(pid)` を使用。`RouletteManager.buildSnapshotForViewer`（L2174-2176）は `AtomicInteger(0).incrementAndGet()` のため初回オープンから `>= 1`（初回 `0` の抜け穴なし）かつ再オープン毎に単調増加し、`shouldAcceptClose`（L101-110）が空 `installId`・他卓・旧世代 `ACT_CLOSE` を棄却しつつ現世代および 1 RTT 更新後（`>= openBaseGeneration`）を受理。`RouletteCompanionBridgeTest.realOpenPathCloseGenerationFollowsSentSnapshotSeq`（L106-202）はリフレクション偽注入を廃止し、実 `openForPlayer` 送信バイト列復号経由で検証。 |
| `[R2-P1-1]` | **解消済み** | 両 Manager の `shutdown()`（BJ L2561-2629 / RL L1962-2030）でテーブル毎の確定精算・`abortRuntimeSafely`・各ビジュアル `despawn()` を個別 `try/catch (RuntimeException)` で隔離しログ出力。`inFlightFutures` 待機ループ（BJ L2593-2614 / RL L1990-2011）は `TimeoutException` / `InterruptedException` のみ `break` し、`ExecutionException` 時は残時間内で継続待機する実装を確認。 |
| `[R2-P2-1]` | **解消済み** | `BlackjackManager.abortRuntimeSafely`（L2656, L2669）が切断済みプレイヤーへの練習チップ書き戻しを `!isDisconnected(...)` で抑止。両 Manager の `shutdown()`（BJ L2584 / RL L1981）は確定精算済み卓へ `reasonJp = null` を渡し誤警告を抑止。追加回帰テスト 8 件（BJ: `quitWithPracticeBetDoesNotReRegisterCaches` / `quitWhileNotSeatedAtBlackjackPreservesOtherGameReservation` / `gatedRealSettlementKeepsPendingUntilCompletionThenRestoresLobby` / `engineBetFailureRollsBackFreshReservation`、RL: `tableFullSeatFailureRollsBackReservation` / `settlingPlayerUnseatAndQuitKeepPendingUntilSettlementCompletes` / `seatedPlayerFarAwayCannotOperate`、Bridge: `realOpenPathCloseGenerationFollowsSentSnapshotSeq`）が実経路を検証していることを確認。 |

### 補足メモ（非ブロッキング）

- `RouletteCompanionBridge` サーバー側の `ACT_CLOSE` 世代契約（`longArg` に最新 `statusBannerSeq` を格納）は本 6 ファイル範囲内で整合済み。クライアント側（`fugu-companion`・本再検査対象外）の `ACT_CLOSE` 送信実装との結合確認は実クライアント検証チェックリスト側で担保する前提とする。
