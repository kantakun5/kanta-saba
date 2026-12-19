# B-260 独立パトロール F5AE（spider Pos ゲート変更）記録

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / 新規 Read-Only セッション `ses_d730f94a3ffeKbnTUzr6lvLvS7`）
- 対象: コミット `62a90809`（`JukeboxV2BotScenario.java` のみ、+33/−5）
- 判定: **PASS（P0=0 / P1=0 / P2=2 / P3=0）**

## 指摘

| 重大度 | 場所 | 内容 | 対応 |
|---|---|---|---|
| P2 | `JukeboxV2BotScenario.java:225-228,260-262,2259` | 新ゲート後も「non-confined は OFF 相対 Pos」とする旧説明が `cellGateNote` 等に残存（JSON 証跡に出力）。 | 残存 P2 として記録（機能・ゲート判定は新実装どおり）。 |
| P2 | `JukeboxV2BotScenario.java:1494,1504,1133-1142,2047-2052` | 個体特定半径 `maxDist=halfSize+1.0` が `cellLimit` と同一のため `maxCellOffset` ゲート超過分岐は実質到達不能。セル外逸脱はサンプル不足ゲートで CUT04 全体が fail-closed になる。 | 残存 P2 として記録（逸脱は PASS にならない fail-closed を確認）。 |

## 確認した整合点

- `maxCellOffset` は空で null、セル中心 `(cellX+0.5, cellZ+0.5)` からの水平距離最大値を返す。非 confined ゲート `cellLimit = halfSize+1.0`（spider 2.0 / 1x1 1.0）を ON_CALM・ON_HYPE の両方で判定。spider 実移動は約 1.1 以内で余裕あり。confined の絶対 0.5 ゲート不変。`maxDispOnCalm/OffCalm/OnHype` の計算・記録維持。
- 他ゲート（pitch/excluded/health/settle/wave/yaw 記録のみ）・`doMobSpawning` 退避復元・残存敵掃除・床保持・観測位置・狼 Owner・CUT01〜14・EXPECTED_SHOTS=14・HARD_TIMEOUT_MS=360000・settle 10 tick は差分外で不変。
- JSON の `maxCellOffsetOnCalm/OnHype` 追加は有効（カンマ・括弧整合）。計画書改訂10・attempt11/12 ノートの方針と一致。

## 未確認点

- ビルド・実機 attempt13/14（2 回連続 PASS）は commander 側で実施。
