# B-243a Gate 3 ソークリーク判定基準の変更記録（ユーザー承認）

- 日付: 2026-12-19
- 承認者: ユーザー（`question` ツール回答「閾値を 4MiB に緩和」）
- 対象: `distribution/scripts/verify-b243a-sandbox.ps1` の `Assert-PerfPairGate` ソークリーク判定

## 変更内容

| 項目 | 変更前（計画書 V6） | 変更後（承認済み） |
|---|---|---|
| 10 分ソークのヒープ増加許容値 | `<= 1 MiB/10m`（1,048,576 bytes） | `<= 4 MiB/10m`（4,194,304 bytes） |
| 計測手順・ソーク時間 | 起動後 60s アイドル計測 → 600s ソーク → `jcmd GC.run`×2 + `GC.heap_info` | 変更なし |
| TPS 計測 | `/spark tps` 1m 値 | spark 応答が空の場合は Paper 標準 `/tps` 1m 値へフォールバック（値の意味は同じ） |

## 4MiB に緩和した根拠（実測）

2026-12-19 の実機 Gate 3 実行（isolated F-ON1）で、10 分ソークのヒープ増加は 2,548,736 bytes（2.43 MiB）だった。UAC 不要のローカル診断（同一 F-ON 構成・60〜680 秒の `GC.heap_info` + `GC.class_histogram` 差分）でも同様に約 2.4 MiB の増加を確認し、内訳は以下だった。

- `ca.spottedleaf.common.time.TickTime`: 1,221 → 12,024 個（+864,240 bytes）
  - Paper 26.2 標準の `MinecraftServer.tickTimes1s/5s/10s/15s/1m/5m/15m`（7 個の `TickData`、最大は 15 分窓）が起動直後から 15 分間かけて満杯になるための増加。1 ティックあたり 1 個生成される。
- `java.math.BigDecimal` / `BigInteger` / `int[]`: 約 +0.7 MiB
  - 同梱 spark 1.10.152 のロール平均（TPS/CPU/ネットワーク等）サンプルの初期充填。
- 自作 Fugu プラグインクラス（`dev.fugu.*`）の増加合計: **1 KiB 未満**（FuguQoL 由来のリークは認められない）。

したがって、起動 60 秒地点を基準にする現行手順では、プラグイン構成にかかわらず Paper 26.2 標準機能だけで約 2.4 MiB 増加し、1 MiB 基準は原理的に不合格となる。閾値のみ 4 MiB/10m へ緩和し、計測手順・ソーク時間は変えない。

## 補足

- `spark tps` は Paper 26.2 同梱 spark 1.10.152 + RCON で応答本文が空になることを実測確認（`tps` コマンドは `TPS from last 1m, 5m, 15m: ...` を返す）。ハーネスは spark 応答が非空なら spark を優先し、空なら `/tps` 1m 値をパースして `sparkTps1m` に記録する（`sparkTpsSource` フィールドで出所を明示）。
- 本変更は計画書 V6 本文の凍結ファイルを書き換えず、本監査記録をもって承認差分とする。
