# B-271 追補2（§8 改訂版）独立パトロール B（Lane B: LCO01・fugu-cooking）— 2026-12-19

- 担当: ember-patrol（Muse Ember 1.1 max、読取専用・自己検証なし）
- 対象: 改訂版 §8 対応後の未コミット差分
- 初回: **FAIL（P0=0 / P1=1）**
  - P1-1 新規ログに playerUuid/chargeKey/refundKey/idempotencyKey/deliveryId/例外メッセージ/絶対パスが出力（§8.1(9)違反）。
- 修正後再パトロール: **PASS（P0=0 / P1=0）**
  - 追加・変更ログは固定理由コード＋例外型名（一部件数）のみ。識別子・例外メッセージ・絶対パス・Throwable 添付なしを差分 grep 含め確認。
  - 併せて: DurabilityJournal 追記後の実ディスク読戻し（size/SHA/tail/identity）、配送進捗/完了の実ディスク照合、AiRecipeService 同期/使用量例外時の pending＋UNKNOWN 保持、品目手渡し直前の lifecycle 再確認、直配布例外時の子＋親 UNKNOWN。
  - 旧ジャーナル互換（OP_* を旧へ追加せず cooking-durability-ops.tsv 分離）、§8.1 ライフサイクル、課金→生成→補償子op、配送確定順序を維持。
  - 範囲: Lane B 許可ファイル＋新規 Journal/テストのみ。
- 残置: P2（解決印/完了印の未知対象受理、受領票のみ完了の来歴区別）、P3（DailyCookingRequestService は §8.6 対象外で未変更）。
