# B-302 実装パトロール B（L2 life / L1 XP）— 結果

- 実施: 2026-12-20 / Muse Ember 1.1 (max) 独立パトロール（Read-Only）
- 対象: L2 (`c0ca7941`/`4c648e2d`)＋ L1 XP 部分 (`1b2cb064`)
- 判定: **NO-GO** — P0=0 / P1=2 / P2=6 / P3=3（既定 OFF のため直ちの実害なし）

## 合格確認
L2 の `recordAttributedActivity` 順序・`DAY_MISMATCH` 無書込み・重複保存日 Key・pricing/source 登録・`("minion","xp",3)`・`xpBps` 1回適用・許可表・登録解除。L1 の残枠10/増分15→10、初回/日跨ぎ/runEpoch BASELINE、観測カーソルと予約の分離、eventId/digest/parent/operationId 固定、AcceptanceQuery 一致必須、既定 OFF。

## P1
1. **凍結解除後の初回観測が BASELINE にならない（同 runEpoch 内）**: `baselinePendingIndividuals` は確認時カーソル書込み失敗時のみ設定で、その場合は停止チェックに先に弾かれ到達不能。通常の再照合確定時は未設定のため、凍結窓の増分を再開後に遡って付与し得る（R7/R8/R9-F 違反）。修正: reconcile/凍結解除経由の確定時に `baselinePending` を立て、次回観測を必ず BASELINE_NO_GRANT にする。
2. **復元ゲート未使用**: `blockReason` を呼ばず、reconcile 再送は `anchorPending` なし、NO_GRANT の `anchorConfirmed` 戻り値を破棄。旧接頭辞ジャーナルで `usedBaseXp` 過小→別 count/parent で同一範囲を再付与し得る。修正: 新規予約/NO_GRANT 前に route 別ゲート確認、アンカー 2 相を XP イベント/NO_GRANT にも適用、失敗時カーソル前進禁止、V-10 旧接頭辞ケース追加。

## P2
- receiptMatches が parentStatus=ACTIVE・JOB_XP 枝 COMPLETED を未検証。
- UNSUPPORTED（Life 不在/旧 provider）を終端 QUARANTINED 化（未確認として PENDING 保持すべき）。
- HELD/QUARANTINED の解放経路なし（DAY_MISMATCH 無書込み証明済みでも予約解放・再開不可、recover で恒常停止）。
- 確定順序: RES_STATE→アンカーCONFIRMED→CURSOR で全正本一致前に CONFIRMED。NO_GRANT の xp-nogrant PENDING 孤児に回復手段なし。
- recover がメインスレッド同期実行で最大30s×件数、callLife が毎回新規 executor（有界でない・タイムアウト後孤児）。
- テスト不足: DUPLICATE 系・一時ブロック・UNSUPPORTED・NOT_FOUND 再送・世代/所有者変更 baseline・同一 run 凍結解除・クラッシュ窓・複数個体合算、L2 の同一親/内容相違競合/重複時の時計後退/DAY_MISMATCH 保存値、NO_GRANT の Life 無書込み統合証拠。

## P3
- TX 外検証が隔離親判定に先行、固定内容では到達せず。
- ZERO_DELTA でも毎回ジャーナル＋アンカー追記（O(n²) 単調肥大）。
- DB プローブ不能時の観測欠落後に窓内増分を付与し得る（字面不一致）。fugu-life 側に F 個別ゲートなし。
