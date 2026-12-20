# B-271 受付442df3e2改訂版 独立パトロール C（Lane C: CB210・fugu-raid）— 2026-12-19

- 担当: ember-patrol（Muse Ember 1.1 max、読取専用・自己検証なし）
- 対象: 最新改訂（Dot受付 `442df3e2…`・design `0484D895…`）対応差分
- 判定: **PASS（P0=0 / P1=0 / P2=1 / P3=2）**
- 確認済み:
  - §8.4 L387: `confirmEnteredAndRefundAbsent` は enteredIds 不在だけで他者を確定しない。不在 COMMITTED は `nonEntryProven||cancelRequested` の場合のみ補償候補、それ以外は保持。不在 ENTERING は保持、UNKNOWN/CHARGING はキャンセル意図記録のみで即返金なし。期限・一部成功・遅着で他者を巻き込まない。
  - `nonEntryProven` はジャーナル field17 に耐久記録（旧行 false で fail-closed、保存失敗時ロールバック）。`abortEntering`/`recordAuthoritativeNonEntry` は成功時のみ true。呼出元は未テレポート観測境界・definite-failure のみで記録。
  - 入場確定は stats 保存→statsRecorded マーカー耐久→ENTERED の順、開始成功通知は参加者ごとに ENTERED＋statsRecorded 両立時のみ。
  - 返金は別補償op契約（固定refund key・REFUND_PENDING耐久＋dispatchedマーカー読戻し後1回・REFUNDEDはCONFIRMED耐久後のみ）。「返金済み」通知はCONFIRMED前に出ず、未送出確定と送出不明を区別。
  - 新テスト（一部参加者マトリクス、証明の再起動耐久・選択性・遅着確定、補償op分離・CONFIRMED前未完了、abort巻戻し、stats失敗保持）確認。既存 P1/P2 修正・B-230 回帰維持。範囲は Lane C ファイル＋テストのみ。
- 残置: P2（marker永続失敗後の明示再試行でstats再記録の余地、金銭・入場二重化なし）、P3（旧形式ENTERED行の再確認余地、refundRun の証明統一）。
