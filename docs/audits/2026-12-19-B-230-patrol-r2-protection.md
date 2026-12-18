# 2026-12-19 B-230 独立パトロール Round 2（1/3: 保護・換金・入場課金・復旧・通貨）

- 対象: `feat/b230-raid-hardening` コミット `a35e56b7`（差分 `3ee15c8b..a35e56b7`）
- 担当: 独立パトロール（`ember-patrol`、Read-Only）
- 単体テスト参照: `docs/audits/2026-12-19-B-230-unit-test.log`（61 suites / 547 tests PASS）

## 判定
`VERDICT: FAIL (P0=0 / P1=2 / P2=6)`

## Round 1 指摘の修正確認
- UNKNOWN 孤児 COMMITTED: 通常経路は修正済みだが degraded 時繰延に P1 残存。
- 返却 ATTEMPTED クラッシュ窓: 順序は入ったが指紋照合が非権威で P1 残存。
- ExchangeJournal 全件隔離: 修正済み（局所隔離・原本保全・degraded）。
- 入場課金ジャーナル fail-open: 書込時 degraded は入ったが、繰延返金の再駆動欠落で P1 残存。
- shutdown 50% パリティ: 修正済み（実経路テストあり）。
- R1 P2 の地上ガード shift-click/Qドロップ/例外 fail-closed、通貨 MATCH-only は修正済み。

## P1 指摘
1. **返却 ATTEMPTED の指紋照合が権威的でない**: 材料＋artifact_id＋tier＋value の照合は部分配置（PARTIAL 保存失敗/クラッシュ）、saveData 後のチェスト移動、同種別の別個体、照合例外で二重付与/欠落を起こし得る。一意な返却マーカー等で配置済みを権威判定する必要。
2. **degraded 時に繰延された返金義務が自動再駆動されない**: `enqueueRefundLocked` が degraded 中に COMMITTED 維持で繰延するが、回復後・起動時ロード・スケジューラが再処理せず、課金済み未入場のまま孤児 COMMITTED が残る。

## P2 指摘
1. `STALE_CONTROL_EPOCH` 分類が初回課金で UNKNOWN に後退（Core は fence を DB 書込前に実行しており明示拒否が妥当）。換金・郵便の EXPLICIT_REJECTED とも不整合。
2. 通貨ゲート下流の null fail-open（`RaidRunService` の billing null→true、`RaidArtifactExchangeService` の runService null→true）。
3. `resolveUnknownRemoval` 未配線（除去不明で恒久ブロック）。
4. `FileMailWal` の無制限蓄積・全件書換・1行破損で全停止。
5. 入場課金ジャーナルの不正行スキップ・原本保全なし compaction・改行なし追記の連結余地。
6. 地上ガードの自己画面判定が holder 種別のみでプレイヤー同一性・サイズ未確認。
