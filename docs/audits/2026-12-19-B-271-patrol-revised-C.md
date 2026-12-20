# B-271 追補2（§8 改訂版）独立パトロール C（Lane C: CB210・fugu-raid）— 2026-12-19

- 担当: ember-patrol（Muse Ember 1.1 max、読取専用・自己検証なし）
- 対象: 改訂版 §8 対応後の未コミット差分
- 初回: **FAIL（P0=0 / P1=1）**
  - P1-1 `recordJoinedPlayerEntered` が runId を受け取らず全 attempt を対象にし、旧runの ENTERING/COMMITTED attempt を新run参加で ENTERED 化して返金義務を消す・統計二重化し得る。
- 修正後再パトロール: **PASS（P0=0 / P1=0）**
  - runId 付き入口が当該run最新attemptのみ対象、cancelRequested/対象外状態/attempt無しは拒否、stats→marker→ENTERED順で部分失敗時 false・marker巻戻し。RaidRunService は session.runId() を伝播。旧入口は一意候補のみ委譲。旧run不変・返金義務維持の回帰テスト確認。
  - 併せて: statsRecorded 永続成功時のみ、無料ENTERING未試行確定時の CANCELLED_NO_CHARGE 解決、ジャーナル圧縮の force＋読戻し＋ATOMIC_MOVEのみ、世代欠如ゲート閉鎖、新規ログ非識別子、attempt無し確定拒否、Hub処理中表示テスト。
  - B-230回帰（ENTERING/UNKNOWN非返金、COMMITTED不在返金1回、REFUND_PENDING 未送出/送出不明の区別）、RaidStatsStore 読戻し維持。
  - 範囲: §8.6 Lane C ファイル＋テスト3本（RaidHubPanelProviderTest追加を含む）。
- 残置: P2（marker永続失敗後の明示再試行でstats再記録の余地、金銭・入場二重化なし）、P3（Hub処理中テストは FakeRuntime 経由で本番非同期分岐未経由、旧形式ENTERED直接再確認）。
