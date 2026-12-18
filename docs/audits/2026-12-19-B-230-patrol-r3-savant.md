# 2026-12-19 B-230 独立パトロール Round 3（4/4: Savant 1.4-max 最終）

- 対象: コミット `3e3b378c`（差分 `a10a0302..3e3b378c` / `a35e56b7..3e3b378c`）
- 担当: 独立異種モデル `opencode-go/subq-savant-1.4-free#max`（Read-Only・新規）
- 判定: `VERDICT: FAIL (P0=0 / P1=1 / P2=7)`

## 確認内容
- 変更スコープは `fugu-raid`・`b149-raid-reborn.mjs`・`docs` に限定。本番・他モジュール・STATUS/NEXT-CONTEXT・秘密への接触なし。
- §3.1〜§3.4 の項目に実装・回帰テストが対応（テスト 62 suites / 561 tests、`@Test` 実数と一致）。
- 空 catch 静的ガード・b149 スロット探索の R2 指摘は解消。
- R2 P1 ①（返却マーカー）③（保全失敗時 TIMED_OUT/IDLE 防止・再試行）④（永続化成功後削除）は解消。②は一部未解消。

## P1 指摘
1. **degraded 中の返金繰延が `cancelRequested` を永続化せず sweep で回収されない**: `RaidEntryBillingService.enqueueRefundLocked` が degraded 早期 return を `attempt.cancelRequested = true` より前に行うため、既に degraded の状態で `refundRun` 等が COMMITTED 試行を返金しようとしても取消意思が残らず、回復後も孤児 COMMITTED が残る。

## P2 指摘
1. 返却マーカーの legacy フォールバック（`Math.max(markerTotal, fingerprintTotal)`）は同種別無関係アイテムで再配置スキップ・欠落し得る。
2. マーカー走査が storage/offhand/ender chest のみで armor/cursor を見ない。
3. 再試行時の戦績金額過小記録・markApplied 成功〜戦績記録間クラッシュで戦績欠落。
4. 帰還地点が失敗試行で消費され再試行時に既定スポーンへ戻る。
5. `resolveUnknownRemoval` 未配線（除去不明で恒久ブロック）。
6. `FileMailWal` 無制限蓄積・毎回全件書換。
7. `QuitCapture` 揮発性（意図として受容済み）。
