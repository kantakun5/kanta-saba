# B-302 再パトロール B（L2/F）— 結果

- 実施: 2026-12-20 / Muse Ember 1.1 (max) 独立パトロール（Read-Only）
- 判定: **NO-GO** — P0=0 / P1=2（修正不完全）/ P2=4 / P3=3

## P1
1. **同一 owner の他個体が凍結解除後も BASELINE にならない**: 凍結は owner 単位（`stoppedPlayers` の owner 全個体を停止しカーソル不進）だが、`baselinePendingIndividuals` 付与は確定/解放した個体のみ（`confirmReservation` / `releaseReservation`）。個体 A の未確定予約で owner 停止→A 確定後、同 owner の個体 B（予約なし）は次回観測が旧カーソル起点の通常増分となり停止窓の増分を遡及付与し得る。修正: 凍結解除時（reconcile 確定・release）に当該 owner の全カーソル個体へ baselinePending を付与（または停止中未観測印で初回 BASELINE 化）。同 runEpoch で「A 停止中に B 増加→A 確定後 B 初回無付与・次回から増分」テスト追加。
2. **NO_GRANT アンカー孤児解決が旧接頭辞検出を迂回**: `resolveAnchorOrphans` の NO_GRANT 分支は digest 一致のみでジャーナル実在・seq を検証せず `anchorConfirmed(ledger.headSeq(), headHash())` を無条件記録。CONFIRMED が store head を上書きし高水位が下がり得る。NO_GRANT PENDING 直後クラッシュ＋旧接頭辞巻戻しでゲート検出をすり抜け、別 eventId/parent で再付与し得る。修正: 孤児 CONFIRMED 前に (a) 当該 op のジャーナルエントリ実在 (b) 現在 headSeq >= 既存アンカー head を確認。未満/不在は PENDING のまま。V-10 に「NO_GRANT 未確定＋旧接頭辞」追加。

## P2
- `releaseReservation` が未配線・テストなし（権威証明 NOT_FOUND 必須等のコードは正しいが実運用解放経路が無い）。管理経路＋タイムアウト照会、NOT_FOUND 解放/FOUND 拒否テスト追加。
- `queryAcceptance` にタイムアウトなし（呼び出し側スレッドで直接実行）。有界 executor＋タイムアウトへ。
- クラッシュ回復残存窓: RELEASED 遷移後の anchor PENDING 孤児が対象外、HELD/QUARANTINED で anchor PENDING 残存、`completeConfirmedCursors`/孤児解決のクラッシュ窓テストなし。
- NO_GRANT アンカー失敗時もカーソル前進（anchored=false でもメモリカーソル前進）。失敗時はカーソル不進・凍結/同一 opId 再試行可能に。

## P3
- ZERO_DELTA 毎回ジャーナル＋アンカー追記 O(n²)、`lifeCallExecutor` shutdown なし、Life 世代ピン tuple の安全側過剰、ジャーナル書込み失敗時の回復経路。

## 合格確認
対象個体の同 runEpoch BASELINE、新規付与/NO_GRANT/BASELINE/再送前のゲート必須、確定順序、GRANT 旧接頭辞ブロック、receiptMatches 拡張、UNSUPPORTED PENDING、DUPLICATE/一時ブロック再送、残枠10/増分15→10、CAP_FULL 無書込み、overhaul executor 非メイン、L2 LifeStoreGenerationQuery の read-only/fail-closed。
