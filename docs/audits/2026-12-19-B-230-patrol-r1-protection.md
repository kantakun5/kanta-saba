# 2026-12-19 B-230 独立パトロール Round 1（1/3: 保護・換金・入場課金・復旧・通貨）

- 対象: `feat/b230-raid-hardening` コミット `3ee15c8b`（差分 `a10a0302..3ee15c8b`）
- 担当: 独立パトロール（`ember-patrol`、Read-Only）
- 観点: G7-M40-01/02/03、§3.3 通貨・精算・復旧・郵便・ストア、関連テスト
- 単体テスト参照: `docs/audits/2026-12-19-B-230-unit-test.log`（61 suites / 523 tests PASS）

## 判定
`VERDICT: FAIL (P0=0 / P1=5 / P2=7)`

## P1 指摘
1. **課金 `OUTCOME_UNKNOWN` の孤児 COMMITTED 未返金**: `RaidRunService.abortStartingSession` が billing へ cancel/refund 通知せず、`confirmEnteredAndRefundAbsent` の UNKNOWN 不在分岐も cancelRequested を立てない。照合で COMMITTED になっても返金されない経路。
2. **換金返却 `INVENTORY_ATTEMPTED` のクラッシュ窓**: addItem→DONE 永続化間に playerdata flush がなく、DONE 保存失敗時に Reconciler のメール配達で二重付与、逆順ではロストの余地。
3. **`RaidExchangeJournal` の全件隔離**: 1 エントリ破損で全件隔離・メモリ空化し、未確定換金が実行時から消える（`RaidRecoveryStore` 同等の局所隔離・原本保全が必要）。
4. **入場課金ジャーナルが fail-open**: `persistLocked` が書込失敗を無音継続し、義務喪失・ID再利用余地。degraded 化と FileOps seam による障害注入テストが必要。
5. **タイムアウト/停止の 50% 保持パリティ未達**: `shutdown()` が `planStrip` で 100% 剥奪、オフラインは封印書のみ（同一ルール・封印書対象のロックに違反）。

## P2 指摘
1. 地上ガードがプレイヤー画面の安全な shift-click 収納（CRAFTING top の MOVE_TO_OTHER_INVENTORY）まで遮断。
2. Q ドロップ（PlayerDropItemEvent）が地上ガード対象外（解釈依存）。
3. ガードの例外時ヘルパーが fail-open（sneak/crafter/hotbar）。
4. 通貨ゲートの下流 API が UNVERIFIABLE で fail-open（`canStartNewCharge` 等）。
5. `STALE_CONTROL_EPOCH` の分類が初回課金と照合で不整合。
6. 除去不明エントリがあるプレイヤーの新規換金が止まらない／解決 API 未配線。
7. `FileMailWal` が無制限蓄積・毎回全件書換。

## 確認済み（問題なし）
- 新規取引の canonical 2 ゲート（MATCH のみ、既存未確定は再換算なし）
- 換金 WAL の除去前永続化・結果分離・明示拒否返却・unknown 同一 ID リプレイ
- 返金リトライ・有界キャッシュ・義務正本
- 郵便 `INTERNAL`→`OUTCOME_UNKNOWN` 統一、WAL 先行、ストア原本保全・degraded 保存拒否
- 地上ガード本体の拒否範囲・正規開封維持・fugu_raid 内無干渉
