# B-279 再パトロール Patrol-B（S2 台帳・Bridge・自動再開の修正確認）レポート

- 判定: **PASS**
- 件数: P0=0 / P1=0 / P2=0 / P3=7
- 方法: Read-Only 静的監査（ビルド・テスト実行・コミットは指示により未実施）。修正差分と関連テストを前回レポート `docs/audits/2026-12-19-B-279-patrol-B-ledger.md`、Patrol-C の C-02/C-05、設計メモ §3.3 D-1/D-5・§3.4・§3.6・§6 と照合した。テストについては「実行結果」ではなく「仕様を固定するコードがあるか」を検証している。

## 前回指摘の解消確認

### B-01 [P1→解消] Core 照会の単一デッドライン

- 共有デッドライン: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaRecoveryService.java:57,97,158-174`（`AtomicLong deadlineNanos` を CAS で初回照会時に一度だけ固定し、全照会で共有）。既定は合計 3 秒。
- 残り時間での待機と期限後即凍結: 同 `:228-246`。`remainingNanos()<=0` なら `lookupFunction.apply` を呼ばず即 `UNKNOWN_FREEZE`。呼出時は `future.get(remainingNanos, NANOSECONDS)` で残り時間だけ待つ。タイムアウト・割込み・実行例外・実行時例外はすべて `UNKNOWN_FREEZE`（`:247-268`）。
- Phase1 と recovery フックの共有: `FuguGachaPlugin.java:121-146` が同一 `GachaRecoveryService` インスタンスで `runPendingChargeLookupPhase()`（Phase1）を実行し、その後 `runStartupRecovery` のフックから同じ `lookupPendingCharge` を呼ぶ。`GachaRecoveryService.java:94-95,192-203` の attempt 別キャッシュにより2回目以降は Core へ再投入しない。`GachaLedgerDb.java:1684-1728` はフック例外を行ごとに握り、決定を `PENDING_CHARGE` ガード付き CAS で TX 内適用し、`UNKNOWN_FREEZE` は stage3a の従来凍結（`:1759-1764`）に委ねる。
- 件数報告: `LookupPhaseReport`（`GachaRecoveryService.java:78-85`）の `lookedUp` は投入数の差分、`deadlineExceeded` は期限超過短絡数の差分（`:230,245,356-357,407-415`）。
- テスト: 5 分岐とキャッシュ（`B279S2LedgerBridgeRecoveryTest.java:514-593`）、50ms 実タイムアウト＋キャッシュ（`:596-625`）、注入時計で初回照会が予算を食い潰した後に投入しないこととフック共有・件数（`:633-682`）。行ごとの累積待ち（旧最大約50分）は解消した。厳密性・並行性の残存は BR-01/BR-02。

### B-02 [P2→解消] 破損セッション判定ゲート

- コマンド入口で権限→用途→空 evidence→対象解決→台帳有無の後に破損ゲートを通し、不一致なら `ERR INVALID_STATE_OR_CAS` で削除しない（`GachaCommand.java:1051-1088`）。判定子が null または例外でも fail-closed で拒否する（`:1073-1088`）。
- 本番配線は `pullService.sessions().isCorruptSession(uuid)` を判定に使い（`GachaCommand.java:1008-1011`）、成功後にのみ `refreshCorruptSessions()` を呼ぶ（`:1012-1016,1099-1111`）。
- テスト: 健全セッションは拒否され行が残り refresh もされないこと、破損時のみ削除＋refresh、空 evidence・権限・二重実行拒否（`B279S2LedgerBridgeRecoveryTest.java:852-951`）。

### B-03 [P2→解消] pending の分割カウントと CLAIM 案内

- 台帳側は総数（5 状態、`GachaLedgerDb.java:5728-5734`）と CLAIM 対象（`PENDING_DELIVERY`/`PARTIAL_DELIVERED_PAUSED`、`GachaLedgerDb.java:5743-5745`）を同一所有者述語で数える（`:5747-5769`）。残りは確認中/凍結として `total-claimable` に集約される（`GachaCompanionBridge.java:1087-1099`）。
- CLAIM は claim 前後の分割を取得し（`GachaCompanionBridge.java:582-591`）、案内文は次で分岐する（`:1061-1080`）: 対象残存時は在庫不足文言、対象なし・凍結のみ時は運営確認待ち、受取時は従来凍結分（claim 前基準）も併記する。claim 直後に検証中へ移った行を従来凍結に誤認しない点も正しい。
- テスト: 台帳カウント（`B279S2LedgerBridgeRecoveryTest.java:256-286`）と案内文純関数（`:289-303`）。残存は BR-03/BR-04/BR-06。

### B-04 [P2→解消] 設定検証テストの追加

- `enchant-max-level` 0/負値（`B279S2LedgerBridgeRecoveryTest.java:1006-1017`）は `FuguGachaPlugin.java:738` 経由で `GachaLevelBands` 構築時 `<1` 拒否（`GachaLevelBands.java:39-41,52`）へ到達する。
- 非整数重み 90.5/10.25（`:1019-1030`）は生値チェックで拒否される（`GachaLevelBands.java:55-71`）。
- `gokujo.win-chance-percent` の NaN/無限大（`:1032-1043`）は有限・範囲チェックで拒否される（`FuguGachaPlugin.java:740-745`）。
- reroll の `Long.MAX_VALUE` と FULL オーバーフロー値（`:1045-1059`）は `GachaRerollCosts` 構築時の int 範囲・最大倍率 FULL 検査で拒否される（`GachaRerollCosts.java:34-52`、`FuguGachaPlugin.java:756-776`）。

### B-07 [P3→解消（今回対象範囲）] GOKUJO ownedCount の限定

- 集計 SQL が `rarity<>'GOKUJO' OR gokujo_hit=1` で極上帯のハズレ行を除外する（`GachaLedgerDb.java:5486-5499`）。
- テストでハズレ placeholder 2 件を除外し、当選素材の distinct 2 件のみ数える（`B279S2LedgerBridgeRecoveryTest.java:310-330`）。

### B-09 [P3→解消] 再履行 boolean 集計

- コールバックが `boolean` を返し（`GachaRecoveryService.java:63-71`）、成功/対象外/失敗/完了済みスキップを分けて数え、戻り値は真の成功数のみ（`:429-498`）。本番配線は `GachaPullService.refulfillPaymentAttemptFromRecovery` の boolean をそのまま伝播する（`FuguGachaPlugin.java:238-240`）。
- テストで例外・true・false が混在しても成功は 1 件だけ数えられる（`B279S2LedgerBridgeRecoveryTest.java:685-736`）。

### C-05 [P3→解消] 履歴読取失敗時の `historyPresent=false`

- 履歴読取失敗時に `historyLoadFailed=true` とし、`resolveHistoryPresent` で台帳オープン時でも `historyPresent=false` に倒す（`GachaCompanionBridge.java:921-930,957-958,1122-1124`）。空履歴を「履歴なし」と偽装しない。
- ヘルパーの真理値表はテスト済み（`B279S2LedgerBridgeRecoveryTest.java:304-307`）。`buildSnapshot` 経由の統合テストはない（BR-06）。

### C-02 [P2→解消] サーバー側 `GachaWireCodec` 末尾往復テスト

- 新規 `B279WireCodecTailTest.java` が実エンコーダ/デコーダで往復一致と、`rerollFullCostMinor` の後に `historyPresent,history,codex,balanceOk,enchantMaxLevel,bandHints` が契約順で並ぶことを固定する（`:79-123`）。旧サーバー形状の既定値（`:125-137`）、history 30/codex 64 の上限と負の `enchantMaxLevel` クランプ（`:139-160`）、decode 側の history 31・codex 65・負値拒否（`:162-190`）も固定している。実装側の順序・上限は `GachaWireCodec.java:238-241,674-714,839-856,886-888` と一致する。

### A-01 [解消] `demoteConfirmedPendingFulfillToFrozen`

- 台帳側は同一 TX 内で状態確認・完了行確認・CAS 更新を行い、完了済み・状態不一致・未知・blank では何もしない（`GachaLedgerDb.java:5943-5988`）。
- 呼出側は昇格した行について履行失敗（`!result && unfulfilledFrozen`）時に必ず降格へ進み、例外時も降格を試み、失敗はログのみで握る（`GachaPullService.java:4845-4916` の結果集約、`4917-4938` の降格）。テストが成功・二重呼出・完了行あり・対象外状態・未知・null/blank を固定する（`B279S2LedgerBridgeRecoveryTest.java:811-847`）。

## 指摘

### BR-01 [P3] 残り時間の計算が投入前に固定され、`apply` 所要時間が予算から差し引かれない

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaRecoveryService.java:228-246`
- 内容: `remainingNanos` を `lookupFunction.apply(request)` の前に計算し、その値をそのまま `future.get(...)` に渡す。投入自体（本番は `CurrencyService` 解決＋ Core writer への非ブロッキング `offer`）やスレッド停止が長引くと、待機終了時刻が共有デッドラインをその分だけ超えうる。旧 B-01 の行ごとの累積は解消しているため P3 とするが、「1 本の future 待ちでデッドラインを厳密に守る」形にはなっていない。
- 根拠: 同 `:226-246`。本番投入は `fugu-core-paper/.../SingleWriterSqliteEngine.java:60-73` の `queue.offer` で通常は即時だが、残り時間の再計算位置が保証の境界になる。
- 修正案: `apply` 後に残り時間を再計算し、ゼロ以下なら待たずに `UNKNOWN_FREEZE`、正ならその値で `get` する。注入時計で `apply` 内に時計を進めて pending な future を返すテストも追加する。

### BR-02 [P3] 決定キャッシュの取得と登録が非原子で、並行呼出時に同一 attempt を二重投入しうる

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaRecoveryService.java:192-203,245`
- 内容: `decisionCache.get` → `computeDecision` → `put` が原子でないため、同一 attempt への並行呼出では2回 `apply` されうる（Core 側は読み取り専用 SELECT のため実害は投入と件数の二重化のみ）。本番の呼出経路は `onEnable` の単一スレッドであるため症状は出ないが、`ConcurrentHashMap` を使うAPIとしては「attempt あたり最大1回」がスレッドセーフでない。
- 根拠: 同 `:192-203`。デッドライン自体は CAS（`:158-169`）で共有されるため、累積待ちの再発にはつながらない。
- 修正案: attempt ごとの `CompletableFuture<Decision>` を `putIfAbsent` で集約し、作成者だけが投入・待機する（待機者は残り時間の範囲で結果を共有する）。並行同一 attempt 呼出で投入1回になるテストを追加する。

### BR-03 [P3] CLAIM で一部受取後に claimable が残っても案内文に残件が出ない

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaCompanionBridge.java:1061-1068`、テスト `B279S2LedgerBridgeRecoveryTest.java:289-303`
- 内容: `claimed>0` の分岐は成功と従来凍結分だけを述べ、`claimableAfter>0`（空き不足で残っている対象分）を捨てる。凍結のみの場合の誤案内は解消したが、部分受取＋残件のケースでは案内が不完全になる。純関数テストにもこの分岐がない。
- 根拠: 同 `:1061-1080`。`claimNotice(claimed, claimableAfter, frozenAfter, frozenBefore)` は `claimableAfter` を受け取るのに成功分岐では使っていない。
- 修正案: 成功分岐でも `claimableAfter>0` なら残件文言を付す（例: 「未受取 N 件が残っています」）。`claimNotice(2, 3, 0, 0)` 等のテストケースを追加する。

### BR-04 [P3] claimable 件数の所有者述語が実際の CLAIM 配送対象と微差を持つ（レガシー行の辺縁）

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaLedgerDb.java:5713-5745`（述語・カウント）、同 `:2725-2740`（`listPendingDeliveries`）
- 内容: 状態の分割（2 状態 vs 残り）は `listPendingDeliveries` と一致するが、所有者述語が異なる。カウント側の第2項は親種別無条件の `parent_attempt_or_session_id=プレイヤーUUID` であり、配送側は `parent_kind='PLAYER_DELIVERY'` ガード付き。逆に配送側にある `attempt_id IN (slot_spins)` 項がカウント側にない。直接所有列を持つ現行行では差分は出ないが、レガシーな間接行では claimable 数と実際に配送可能な行数がずれて BR-03 の案内にも波及しうる。総数と claimable の内部的な合計は同一述語で一貫しているため表示側のみで P3 とする。
- 根拠: 述語定義同士の比較（`:5714-5720` vs `:2731-2740`）。
- 修正案: 所有者述語を共通定数化して両経路で共有するか、少なくとも差異をコメントで正本化する。

### BR-05 [P3] `GachaLedgerDb.discardCorruptSession` 自体は無ゲートで、防御はコマンド層のみ

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaLedgerDb.java:5776-5822`
- 内容: 台帳メソッドは evidence 非空と行存在だけを見て無条件に DELETE する。本番の唯一の呼出経路である管理コマンドは B-02 ゲートを通すため現行の実害はないが、将来の呼出側がゲートを忘れると健全セッションを消せる形が残る。
- 根拠: 同 `:5784-5816`（破損性は未検証）、呼出側のゲートは `GachaCommand.java:1071-1091`。
- 修正案（任意）: 台帳 TX 内で破損述語（`Predicate<String> playerUuid` 等）を再確認してから削除するオーバーロードに寄せるか、メソッドの可視性を絞ってガード済み入口からしか呼べない形にする。

### BR-06 [P3] Fix-2 テストの残存穴（コード上は正しいが固定されていない分岐）

- 場所: `B279S2LedgerBridgeRecoveryTest.java:256-308,852-951`、`B279WireCodecTailTest.java:162-190`
- 内容: (1) B-03 の DB テストが `DELIVERY_DISPATCHED_VERIFYING`/`DELIVERED_INVENTORY_VERIFYING`（総数側）と `PARTIAL_DELIVERED_PAUSED`（claimable 側）を挿入していない（SQL リスト自体は目視で正しい）。(2) C-05 は純関数 `resolveHistoryPresent` のみで、台帳例外時に `buildSnapshot` が `historyPresent=false` を出す統合経路は未テスト。(3) B-02 の判定子 null/例外で fail-closed になる分岐（`GachaCommand.java:1073-1088`）が未テスト。(4) `B279WireCodecTailTest` は bandHints 上限（decode 17 件拒否、`GachaWireCodec.java:916-918`）を固定していない。
- 根拠: 上記テスト範囲と現行実装の分岐の比較。いずれも本監査でコード上の誤りは確認していない。
- 修正案: 任意。(1) は状態行の追加、(2) は例外を投げる台帳 seam での snapshot 検証、(3) は null/例外 predicate の2ケース、(4) は bandHints 17 件の拒否ケースを追加する。

### BR-07 [P3] 設計メモの「3 秒」記述が行ごと予算と読み分けにくい

- 場所: `docs/audits/2026-12-19-B-279-gacha-design.md:142,187,250`
- 内容: §3.3 D-5 の「行ごとに呼び…タイムアウト（上限 3 秒）」と §3.6・§6 の「3 秒タイムアウト／上限 3 秒待機」は、合計影響が上限 3 秒であることは書かれているものの、実装の正本である「全行で共有する単調デッドライン1本・期限後の新規投入なし・行ごとに再配分しない」が明示されていない。旧実装の誤読（行ごとに 3 秒）を再発させうる文書の曖昧さとして残る。
- 根拠: 実装 `GachaRecoveryService.java:57,158-246` は共有デッドライン方式であり、要求仕様の文面がそれを一意に表していない。
- 修正案: 設計メモ該当3箇所へ「サービス全体で共有する単一デッドライン（初回照会開始+3秒）。期限後は投入せず即 `UNKNOWN_FREEZE`」と追記する。コード変更は不要。

## 総括

前回 FAIL の主因であった B-01（タイムアウト累積）は単一デッドライン＋キャッシュ共有で解消し、B-02/B-03/B-04、C-02/C-05、B-07、B-09、A-01 もそれぞれ契約どおりに修正され、対応テストが仕様を固定している。修正差分に新たな P0/P1/P2 級の退行・契約違反は検出されなかったため **PASS**（P0=0/P1=0/P2=0/P3=7）とする。残存 P3 はデッドラインの厳密化・並行性・表示の完全性・防御の多重化・テストと文書の穴であり、完了条件（P0/P1 なし）を妨げない。なお前回 P3 のうち Fix-2 の対象外だったもの（B-05/B-06/B-08/B-10/B-11/B-12）は今回の確認範囲に含めていない。
