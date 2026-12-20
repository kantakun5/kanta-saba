# B-271 受付442df3e2改訂版 独立パトロール A（Lane A: LB01・fugu-bags）— 2026-12-19

- 担当: ember-patrol（Muse Ember 1.1 max、読取専用・自己検証なし）
- 対象: 最新改訂（Dot受付 `442df3e2…`・design `0484D895…`）対応差分
- 判定: **PASS（P0=0 / P1=0 / P2=0 / P3=1）**
- 確認済み:
  - §8.2 L367: 付与（grantBag/createBag/BagCommand give）は登録＋シェル生成＋インベントリ交付を同一op内で実行し、登録同一性・シェルID/等級/世代・数量1の読戻し＋両側保存確認後にのみ CONFIRMED・返却・成功表示。溢れ/シェル失敗/登録消失は UNKNOWN 保留・null。
  - delete/strip は数量一致・残存なし・ビュー閉塞＋台帳消失の照合後、ESCROW 再試行は現 lock 状態一致時のみ CONFIRMED（不一致は UNKNOWN）。
  - COMPENSATED 集約は COMPENSATE種別・compensatesリンク・同一世代・集約CONFIRMED・元段階settled必須、読込検証も同一、元段階非上書き。FUBAGOPS1 旧ファイルは劣化＋非上書き保全＋書込拒否。
  - 既存 P1/P2 修正（shared op 複数バッグ/lock→unlock、pickup 両側照合、ログ非個人情報、旧void互換＋型付き入口）維持。範囲は Lane A ファイル＋テストに限定。
- 残置: P2（DENIED再試行時の現lock不一致でNOT_APPLIED、読込検証の非終端stage拒否）、P3（pickup 残量の実体読戻し）。FUBAGOPS2 表記は旧レイアウト衝突回避のため維持。
