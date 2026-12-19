# B-302 再々パトロール B（L2/F・XP）— 結果

- 実施: 2026-12-20 / Muse Ember 1.1 (max) 独立パトロール（Read-Only）
- 対象: 修正コミット `d3e5d6b9`（fugu-minion-bridge の XP 部分）。fugu-life / fugu-core-api は変更なし（前回合格維持）。
- 判定: **GO 可** — P0=0 / P1=0 / P2=2 / P3=3（前回 P1×2 解消、残件は運用・堅牢化側で fail-closed）
- 実行テスト: `:fugu-minion-bridge:test --tests LifeXpServiceTest` → BUILD SUCCESSFUL

## 前回 P1 の解消確認
- **P1-1 解消**: `LifeXpService.markOwnerBaselinePending` が owner 全カーソル個体へ付与（確定時 wasStopped/再送時・解放時から呼出し）。`siblingIndividualBaselinesAfterOwnerUnfreeze` は同一 runEpoch で A 停止中に B 50→60、解除後 A/B とも BASELINE（Life 呼出し不変）、次回から通常増分（calls=3）を実証。
- **P1-2 解消**: NO_GRANT 孤児解決は `LifeXpJournal.containsNoGrantEntry`（verify 成功＋owner/個体/from/to/dayKey/type 完全一致）＋ `ledger.headSeq/hash >= anchorHead` のときのみ確定、不満は PENDING 維持。テスト2件（実在/不在・旧接頭辞巻戻し）妥当。

## P2（残件・安全側）
1. **XP 予約解放経路が運用到達不可**: `releaseReservation`（同期処理・NOT_FOUND 解放/FOUND 拒否・タイムアウト照会・`releaseReservationAsync`）は実装済だが `FuguMinionBridgePlugin.tryReleaseLifeXpReservation` に呼出し元が無く、`MINION-OPERATIONS.md` も配線なしと明記。HELD 滞留は外部手段なしでは回復しない（凍結継続で安全）。既存管理導線への配線または運用手順の到達手段明示が課題。
2. **GRANT 孤児解決に高水位ガードなし**: 状態（CONFIRMED/HELD/QUARANTINED/RELEASED）で解決するが NO_GRANT 側の `headSeq >= anchorHead` 検証がない。到達には迂遠な巻戻し時系列を要し、同一 operationId の冪等・runEpoch 再 BASELINE で過剰付与には至らないため P1 としない。対称ガード追加を推奨。

## P3
- NO_GRANT 解決で旧 `digest == sha256("xp-nogrant|"+opId)` 再計算検証が無く pending.digest をそのまま使用（アンカー連鎖の健全性依存）。
- 高水位比較が `ledger.headSeq()` インスタンス値依存（起動時 reload 済み、`verify()` 結果の head がより堅牢）。
- 専用テスト不足: タイムアウト照会、`releaseReservationAsync`/shutdown 配線、HELD/QUARANTINED/RELEASED 孤児の個別解決、`receiptMatches` 各項目不一致。`anchorPending` 先行化によるジャーナル失敗時 PENDING 孤児（fail-closed、次回同一 op 再試行可）。`holdReservation`/`releaseReservation` の anchorConfirmed 戻り値無視。

## 合格確認
`crashAfterConfirmCompletesCursorOnRecover` 実在・妥当、NO_GRANT アンカー失敗時のカーソル不進＋凍結テスト実在、`lifeCallExecutor.shutdown` 配線済み。新規回帰なし（BASELINE 付与は無付与方向のみ、凍結は owner 単位維持、500/日枠・確定順序・ゲート必須は既存合格維持）。
