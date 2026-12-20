# B-271 追補2（§8 改訂版）独立パトロール A（Lane A: LB01・fugu-bags）— 2026-12-19

- 担当: ember-patrol（Muse Ember 1.1 max、読取専用・自己検証なし）
- 対象: 改訂版 §8 対応後の未コミット差分
- 初回: **FAIL（P0=0 / P1=2）**
  - P1-1 `BagService.parentIdForSharedOp` が sharedOpId のみ由来で、複数バッグ・lock/unlock が衝突し未施錠バッグを CONFIRMED 扱い。
  - P1-2 pickup 預入の地面除去が CONFIRMED 後（リスナー）に行われ、元側照合なしで複製リスク。
- 修正後再パトロール: **PASS（P0=0 / P1=0）**
  - 親IDは `shared+bagId+kind` 由来で独立、同一shared複数バッグ・lock→unlock・再試行冪等・片方失敗時CONFIRMED/UNKNOWN分離をテスト確認。
  - pickup は effect 内でバッグ増→地面 reduceBy、元減＝先増＝taken を照合後のみ保存・CONFIRMED。除去失敗/例外は UNKNOWN 保留、リスナー二重除去なし。
  - 併せて: 保全ログ非絶対パス、COMPENSATED/子UNKNOWN時の保留写像、BagGui null fail-closed。
  - 範囲: fugu-bags の §8.6 Lane A 列挙ファイル＋新規 Journal/テストのみ。
- 残置: P2（moved=0 でもジャーナル＋saveSync が走る）、P3（pickup 残量の実体読戻し）。
