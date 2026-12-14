# 独立パトロール監査レポート: B-228a Lane 0B（カード・ポーカー群 `fugu-lounge/cards`）

- **監査日**: 2026-12-13（2巡目再検査: 2026-12-13）
- **対象**: `fugu-lounge/src/main/java/dev/fugu/lounge/cards/` 変更10ファイル ＋ `fugu-lounge/src/test/java/dev/fugu/lounge/cards/` 変更5ファイル（2巡目は修正7ファイルを重点再検査）
- **判定**: **PASS**（1巡目 `BLOCK` → 全8件解消・新規退行なし）
- **残存件数**: P0: 0件 / P1: 0件 / P2: 0件（1巡目指摘 P0: 1 / P1: 4 / P2: 3 はすべて解消済み）

---

## 指摘詳細

### P0（必須修正・データ/予約整合性破壊）

#### [P0-1] `LoungeParticipationRegistry` の世代・テーブル未照合による他テーブル予約の破壊
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/cards/CardGameManager.java:240-265`, `957`, `1636`, `1775`, `1836`（参照: `CardGameSession.java:185-193`）
- **再現経路**:
  1. 3人対戦（カードまたはポーカー）のテーブルAで、プレイヤーXが途中棄権（`handleSeatDeparture:1636`）または個人キャッシュアウト（`cashOutPokerSeat:957`）を行うと、`registryReleaseHuman(X)` で予約が解放される。
  2. 解放されたプレイヤーXは、テーブルA継続中に別テーブルBへ着席し、レジストリ上にテーブルBの予約を保持する。
  3. テーブルAが終了すると、`finishMatch:1775` → `registryMarkSettlement(session)` が **`session.humanPlayerIds()`（離脱・キャッシュアウト済みの全席を含む）** に対して無条件に `reg.markSettlementPending(X, now)` を実行し、テーブルBの予約状態を汚染する。
  4. さらに終了カウントダウン後の `cleanupAndResetToIdle:1836` → `registryReleaseAll(session)` が世代未指定の `reg.release(X)` を実行するため、**テーブルBで対戦中のプレイヤーXの予約が強制削除され、別ゲームへの二重参加が可能になる**。
- **修正案**:
  - `registryMarkSettlement` / `registryReleaseAll` / `registryReleaseHuman` で `reg.reservationOf(id)` を確認し、予約の `installId`（または `matchId` / `generation`）が当該セッションと一致する場合のみ遷移・`release(id, generation)` を実行する。あわせて `registryMarkSettlement` は精算対象・未離脱席（または一致予約）のみに限定する。

---

### P1（必須修正・実害バグ / 仕様不整合）

#### [P1-1] 7並べ途中棄権時に手札が場へ展開されず、残存プレイヤーのレーンが永久封鎖される
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/cards/SevensEngine.java:170-186`（対比: `pass()` ドボン処理 `283-290`）
- **再現経路**:
  1. 3人以上の7並べで席2が `S6` を所持したまま途中棄権する。
  2. `eliminateOrForfeitSeat(2)` が `placeOnBoardAndExpand(card)` を呼ばずに `hands.get(seat).clear()` のみ実行するため、`S6` が盤面に出ないまま消滅し `minRank[SPADES]` が `7` で固定される。
  3. 以降、残存プレイヤーが持つ `S5〜SA` は一切出せず、全員パス枯渇で強制ドボンに追い込まれる。
- **修正案**:
  - `eliminateOrForfeitSeat()` でも既存ドボン処理（`286-290`）と同様に、`hands.get(seat).clear()` の前に全手札へ `placeOnBoardAndExpand(card)` を実行する。

#### [P1-2] UNO 途中棄権者がいる状態で `PICK_SWAP_TARGET` がタイムアウトすると未捕捉例外で進行不能になる
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/cards/CardGameManager.java:1721-1724`（関連: `UnoEngine.java:456-458`）
- **再現経路**:
  1. 3人以上の UNO で席1が途中棄権済み。
  2. 席0が「7」を出して `Phase.PICK_SWAP_TARGET` に入り、ターンタイムアウトを迎える。
  3. `autoActTimeoutSeat()` が `int target = (seat + 1) % uno.players().size();`（＝棄権済みの席1）をそのまま `uno.pickSwapTarget(0, 1)` へ渡すため、`UnoEngine.java:456-458` の `IllegalArgumentException("Forfeited seats cannot swap hands")` が毎 tick 送出され、テーブルがスタックする。
- **修正案**:
  - `autoActTimeoutSeat()` で `seat` 以外かつ `!uno.isSeatForfeited(candidate)` な最初の生存席を選択する。

#### [P1-3] `LoungeParticipationRegistry` 連携の抜け漏れ（切断復帰未通知・ロック失敗/切断時の `LOCKING_HOLD` 残留）
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/cards/CardGameManager.java:1056-1073`, `1526-1588`
- **再現経路**:
  1. **復帰未通知**: `handlePlayerQuit:1005-1007` は `participationRegistry.handlePlayerQuit(playerId)` を呼ぶが、猶予時間内に再ログインした `handlePlayerJoin:1056-1073` でレジストリ側へ復帰通知していない。
  2. **`LOCKING_HOLD` 残留**: `lockGroup` 失敗（`1526-1537`）や `anyStateChanged` キャンセル（`1548-1555`）でロビーが解散せず継続するケースにおいて、残存プレイヤーは `registryMarkLocking:1501` の `LOCKING_HOLD` 状態のまま `LOBBY_SEATED` に戻らず、また `cleanupDisconnectedDuringLock:1568-1576` でロビーから除外された切断者のレジストリ予約も解放されない。
- **修正案**:
  - `handlePlayerJoin` の復帰パスでレジストリ側の復帰処理（`markActiveMatch` 等、世代/installId 一致確認付き）を呼ぶ。
  - `cleanupDisconnectedDuringLock` で除外プレイヤーの予約を解放し、ロビー継続時は残存メンバーの予約状態を `LOBBY_SEATED` へ復帰させる。

#### [P1-4] ポーカー個人キャッシュアウト確定後、残存全員が切断/棄権すると確定配当が無視され初期賭け金返金になる
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/cards/CardGameManager.java:1037-1043`, `fugu-lounge/src/main/java/dev/fugu/lounge/cards/CardGameSession.java:655-660`
- **再現経路**:
  1. 3人ポーカーで A が `HAND_OVER` に個人キャッシュアウトし、確定配当 `shareA` が `pokerCashOutPayoutsMinor` に記録される（`CardGameSession.java:472` の契約では以後の切断でも不変）。
  2. 残存 B・C が全員切断すると `handlePlayerQuit:1037` の `session.allHumansDisconnected()` が `true` になり、`escrow.cancelAndReleaseGroup(...)` で A を含む全員へ初期賭け金がそのまま返金されてしまう。
  3. また `computeFinalPayoutsMinor:655-660` でも `nonForfeitedSeats.isEmpty()` 時に `pokerCashOutPayoutsMinor` を参照せず全員へ `stake` を返す。
- **修正案**:
  - 個人キャッシュアウト済み席が存在する卓で残存全員が切断/棄権した場合は一律キャンセル返金せず、キャッシュアウト済み席へ確定配当を支払い、残卓プール（`pokerRemainingPoolMinor`）を残存席で均等配分して `settleMultiPlayerPayouts` で精算する。

---

### P2（軽微・改善推奨）

#### [P2-1] UNO 途中棄権時の手札返却先が `discardPile` ではなく `drawPile` 末尾無シャッフル追加
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/cards/UnoEngine.java:179`
- **詳細**: `drawPile.addAll(hands.get(seat))` でカード総数保存・枯渇防止自体は成立しているが、確定仕様表現「手札を捨て札山返却」と異なり、捨て札山底（`discardPile.add(0, ...)`）へ戻してリシャッフル対象にする方が仕様一致かつ手札順の予測防止になる。

#### [P2-2] 3人以上 UNO で途中棄権により実効2人になった際の `REVERSE` がスキップ扱いにならない
- **箇所**: `fugu-lounge/src/main/java/dev/fugu/lounge/cards/UnoEngine.java:373`
- **詳細**: `if (n == 2)` が初期人数 `players.size()` 固定のため、3人戦で1人棄権し実効2人になっても `REVERSE` が方向反転＋1歩進行になる。実効未棄権人数で判定すると自然。

#### [P2-3] `CardGameManagerTest` のマネージャ層回帰テスト不足
- **箇所**: `fugu-lounge/src/test/java/dev/fugu/lounge/cards/CardGameManagerTest.java`
- **詳細**: エンジン単体テストは充実しているが、`CardGameManager.cashOutPokerSeat()` 経由のエスクロー精算、`shutdown()` 非返金、`LoungeParticipationRegistry` 単一予約連携（他テーブル独立性・復帰・ロック失敗時）のマネージャ結合テストを追加すると再発防止になる。

---

## 確認済み良好点

- **`[G8-M43-06]` ポーカー個人キャッシュアウト＆ブラインド上昇**:
  - `TexasHoldemEngine.cashOutSeat()` (`611-640`) と卓終了 `cashOut()` (`550-571`) が適切に分離され、`HAND_OVER` 以外・二重離席を確実に拒否。
  - `proportionalShareMinor()` (`646-654`) は `BigInteger` で厳密な切り捨て計算を行い、0割・負値ガード済み。端数 minor は `pokerRemainingPoolMinor` に保持され、残2人以上で継続・残1人で `MATCH_OVER`、総額保存が破綻しない（`CardGameSession.java:476-523, 662-714`）。
  - 5ハンドごと 1.5 倍ブラインド上昇・上限 200/400（`TexasHoldemEngine.java:753-760`）および `minRaiseIncrement` / `postBlind` / AI レイズ基準への反映（`798-801, 1004, 1200`）が一貫して実装されている。
- **`[G8-M43-07]` 3人以上カード途中棄権**:
  - `OldMaidEngine.eliminateOrForfeitSeat()` (`108-145`) はジョーカーを含む残札を生存隣席へ1枚ずつ分配・即時ペア除去・空手札上がり処理・輪除外を正しく実施。
  - `DaifugoEngine.eliminateOrForfeitSeat()` (`191-223`) は手札破棄＋最下位確定（`foulFinishOrder`）＋親棄権時の場流し＋手番送り・残1人決着まで整合。
  - `UnoEngine` の `0`/`7` 対象除外（`456-458, 619, 630, 638-657`）および `nextSeat()` の棄権席スキップ（`705-719`）も正常。
- **`[G8-M43-08]` 対人 Speed タイムアウト**:
  - `SpeedEngine.tickTimers()` (`122-163`) が片側めくり後 5 秒自動めくり（`FLIP_AUTO_MS = 5_000L`）と 90 秒無操作終了（`INACTIVITY_FINISH_MS = 90_000L`、残札少側勝ち・同数引分）を実装し、`CardGameManager.tick()` (`1104`) から駆動されている。
- **`[G8-M43-14]` 近傍エンティティ掃除**:
  - `CardTableVisuals.despawnWorldEntities()` (`273-284`) および `PokerTableVisuals.despawnWorldEntities()` (`312-323`) が全ワールド走査から `world.getNearbyEntities(center, 6.0, 5.0, 6.0, ...)` へ移行済み（`cards/` 配下に `getEntitiesByClasses` 残存なし）。
- **共通契約（シャットダウン・プラグイン有効性ガード）**:
  - `CardGameManager.shutdown()` (`1146-1176`) は進行中エスクローの一律返金を行わず、`LOBBY_SEATED` 予約のみ世代照合付きで解放する安全実装へ改修済み。
  - `plugin.isEnabled()` ガードが非同期コールバック（`1508`）・統計非同期書込（`1827`）・メインスレッド転送（`2026`）に配置されている。

---

## 2 巡目再検査結果

- **再検査日**: 2026-12-13（独立パトロール Read-Only・難所再検査 XHigh）
- **最終判定**: **PASS**
- **残存件数**: P0: 0件 / P1: 0件 / P2: 0件（1巡目指摘 8 件すべて解消・新規退行なし）
- **対象ファイル（7ファイル限定）**:
  - `fugu-lounge/src/main/java/dev/fugu/lounge/cards/{CardGameManager,CardGameSession,SevensEngine,UnoEngine}.java`
  - `fugu-lounge/src/test/java/dev/fugu/lounge/cards/{CardGameManagerTest,OldMaidSevensSpeedTest,UnoEngineTest}.java`

### 指摘別解消確認

| ID | 重要度 | 状態 | 根拠・検証結果 |
|---|---|---|---|
| **P0-1** | P0 | **解消** | `CardGameManager.registryMatches()` (`221-235`) が `session.installId().equals(r.installId())` を最優先で検証した上で `r.matchId() == null \|\| r.matchId().equals(session.matchId())` を照合。全遷移・解放（`registryMarkLocking` / `registryMarkActive` / `registryMarkSettlement` / `registryReleaseHuman` / `registryReleaseAll` / `registryRestoreLobbySeated` / `registryRestoreOnRejoin` / `shutdown`）が `registryMatches` で保護され、解放は全箇所 `reg.release(id, res.get().generation())` の世代指定付き。さらに `registryMarkSettlement` (`271-274`) は棄権・キャッシュアウト済み席を明示スキップ。**`matchId == null` 誤一致検証**: 別テーブル（例: テーブルBの `LOBBY_SEATED`）は `installId` 不一致で即 `false` となり絶対に汚染されない。同一テーブル上では `hasActiveMatch` により新旧セッションが並存できず、`tick()` (`1158`)・非同期ロック完了 (`1592`) とも `sessionsByInstall.get(installId) == session` を確認し、`cleanupAndResetToIdle()` (`1930-1931`) もメインスレッド同期で削除・解放するため、`r.matchId() == null` による旧セッション誤一致経路は存在しない（`LOBBY` 解散・`startSessionMatchNow` の `LOBBY`→`ACTIVE_MATCH` 昇格時のみ正当一致）。 |
| **P1-1** | P1 | **解消** | `SevensEngine.eliminateOrForfeitSeat()` (`182-185`) が `hands.get(seat).clear()` の前に `new ArrayList<>(hands.get(seat))` で全手札へ `placeOnBoardAndExpand(card)` を実行。カード順序に依存せず `boardCards` と `minRank`/`maxRank` が正しく展開され、レーン永久封鎖が発生しない。 |
| **P1-2** | P1 | **解消** | `CardGameManager.pickTimeoutSwapTarget()` (`1797-1806`) が自席以外かつ `!uno.isSeatForfeited(candidate)` の最初の生存席を返し、`autoActTimeoutSeat()` (`1814-1818`) は `target >= 0` をガードして `uno.pickSwapTarget(seat, target)` を呼出。未捕捉例外によるスタック経路が解消。 |
| **P1-3** | P1 | **解消** | (1) `handlePlayerJoin()` (`1136-1138`) が `registryRestoreOnRejoin()` (`318-331`) を呼び出し、`registryMatches` 確認付きで `ACTIVE_MATCH` / `LOCKING_HOLD` / `LOBBY_SEATED` へ復帰。(2) `cleanupDisconnectedDuringLock()` (`1636-1665`) がロック中切断者を `registryReleaseHuman()` (`1649`) で世代照合解放し、ロビー継続時は `registryRestoreLobbySeated()` (`302-315`, `1662`) で残存メンバーの `LOCKING_HOLD` を `LOBBY_SEATED` へ復帰。 |
| **P1-4** | P1 | **解消** | `handlePlayerQuit()` (`1103-1109`) および `handleSeatDeparture()` (`1769-1773`) が `session.hasPokerCashOuts()` 時に `escrow.cancelAndReleaseGroup()` を呼ばず `finishMatch(session, -1, ...)` へ経路変更。`CardGameSession.computeFinalPayoutsMinor()` は全員棄権経路 (`655-671`)・残存全員切断経路 (`690-705`) の双方で、非キャッシュアウト（かつ生存）席へ `splitEvenlyAmong(..., pokerRemainingPoolMinor)` で均等配分（余り 1 minor ずつ先頭席へ加算）した後に `mergePokerCashOuts()` で確定配当を上書き合成。キャッシュアウト席と残プール配分対象は互いに素であり、任意の人数・端数で総額保存（`sum == seats.size() * stakeMinor`）が厳密に成立。 |
| **P2-1** | P2 | **解消** | `UnoEngine.eliminateOrForfeitSeat()` (`181-183`) が手札を `discardPile.addAll(0, returned)` で捨て札山底へ返却。`topDiscard()` (`size - 1`) を不変に保ちつつリシャッフル対象へ組み込み、カード総数も保存。 |
| **P2-2** | P2 | **解消** | `UnoEngine.playCard()` (`375-392`) の `REVERSE` 判定が生存席数 `activeCount == 2` に変更され、3人戦から途中棄権で実効2人になった際も方向反転せず `advanceTurn(2)`（スキップ相当）で正しく手番が自席へ戻る。 |
| **P2-3** | P2 | **解消** | `CardGameManagerTest` (`579-803`) にマネージャ結合回帰テスト 6 件、`OldMaidSevensSpeedTest` (`230-250`) に7並べ棄権レーン展開テスト、`UnoEngineTest` (`230-245`, `317-328`) に捨て札山底返却・実効2人リバーステストが追加され、いずれもモック誤魔化しのない実効アサーションで全8指摘の再現経路をカバー。 |

### 新規退行確認

- 修正7ファイルの変更箇所全体にわたり、`ConcurrentModificationException`・NPE・ゼロ除算・エスクロー二重精算/誤返金・`shutdown()` 規約違反等の新規退行なし。
