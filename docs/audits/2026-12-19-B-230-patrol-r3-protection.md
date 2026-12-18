# 2026-12-19 B-230 独立パトロール Round 3（1/4: 保護・換金・入場課金・復旧・通貨）

- 対象: コミット `3e3b378c`（差分 `a35e56b7..3e3b378c`）
- 担当: `ember-patrol`（Read-Only・新規）
- 判定: `VERDICT: FAIL (P0=0 / P1=1 / P2=6)`

## R2 指摘の解消
- R2 P1-2（degraded 繰延返金の自動再駆動）: 解消（`sweepDeferredRefunds` 配線、テストあり）。
- R2 P2（STALE 初回=明示拒否、ジャーナル破損 fail-closed、Exchange の null fail-closed）: 解消。
- R2 P1-1（返却 ATTEMPTED の権威マーカー）: 部分解消。通常窓は塞がったが下記 P1 残存。

## P1 指摘
1. **HELD 返却マーカー付きアイテムの移動/再換金による二重付与窓**: `saveData` 失敗・`PLACED` 永続化失敗で HELD 中、同一セッションで新規換金が実行可能（ブロック対象が INTENT/UNKNOWN 未確認のみ）。またマーカー品をチェストへ移すと次回ログイン走査（storage/offhand/ender のみで armor/cursor 未対象）で見つからず全量再配置→二重付与。meta 例外を null 握り潰しで過少計上する余地も。

## P2 指摘
1. legacy（マーカー無し）エントリの `max(marker, fingerprint)` フォールバックが同種別個体を誤認し欠落し得る。
2. 換金リプレイ・郵便再送で `STALE_CONTROL_EPOCH` が明示拒否に流れ、課金照合の UNKNOWN 扱いと不整合。
3. `RaidRunService` の billing null→true 残存。
4. `resolveUnknownRemoval` 未配線。
5. `FileMailWal` 無制限蓄積・全件書換・1行破損で全停止。
6. 地上ガードの自己画面判定が holder 種別のみ。
