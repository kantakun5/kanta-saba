# B-260 独立パトロール F5AC（改訂8 CUT04 検証環境隔離）記録

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / 新規 Read-Only セッション `ses_d7319fbbdffe7YnGkr9VINdMmy`）
- 対象: コミット `19dbb74b`（`JukeboxV2BotScenario.java` のみ、+54/−2）
- 判定: **PASS（P0=0 / P1=0 / P2=1 / P3=2）**

## 指摘

| 重大度 | 場所 | 内容 | 対応 |
|---|---|---|---|
| P2 | `FuguMobBridgePlugin` / `MobBridgeConfig` | `MobBridgeConfig` は onEnable 時 1 回構築の不変スナップショットで稼働中書換は効かない。 | attempt スクリプトはサーバー停止中に `enabled:false` へ変更してから起動する（起動ログで pack 無効を確認）。 |
| P3 | `JukeboxV2BotScenario.java:877-899` | 掃除 `kill @e[type=...]` に距離制限なし（検証スロット専用で計画列挙どおり）。 | 検証スロット専用の許容範囲として記録。 |
| P3 | `JukeboxV2BotScenario.java:2159,841-854` | `mobSpawningDisabledDuringCut04:true` は成功確認なしの固定値。 | コマンド成功前提として記録（照会タイムアウト時は既定 true で false→復元）。 |

## 確認した整合点

- `tickCut04QueryTime`: `gamerule doMobSpawning` 照会、3 値（daytime/daylight/mobSpawning）が揃うか 40 tick 超で継続。`parseMobSpawningQuery` は逆順走査で false→true 判定、`parseDaylightCycleQuery` は `domobspawning` 行を除外するガードで誤読なし。`doMobSpawning false` は `cut04WorldMutated=true` の前に送信。`restoreCut04World` が daylight→mobSpawning→time の順で復元、`cut04WorldMutated` ガード冪等、正常系 `tickCut04Restore` と cleanup 経路で呼ばれる。`/summon` には影響しない。
- `tickCut04BuildCells` 冒頭の `kill @e[tag=fugu_crazy_mob]` と敵対 22 種はセル構築・召喚より前に実行。タグ名は `CrazyMobSpawnListener.TAG` と一致、ID は Paper 26.2 有効表記。ボス/プレイヤー/アイテム非対象。応答チャットは後続でクリアされ解析を汚染しない。
- report JSON の `originalMobSpawning` / `mobSpawningDisabledDuringCut04` は有効 JSON。既存フィールド・pig/wave/settle 構造不変。EXPECTED_SHOTS=14・HARD_TIMEOUT_MS=360000・settle 10 tick・観測位置・狼 Owner・波ゲート・各ゲートに回帰なし。
- `CrazyPackSpawner.start`/`tick` と `CrazyMobSpawnListener.onSpawn` はいずれも `config.enabled()` false で早期 return。パック種別 6 種は掃除リストに全て含まれる。

## 未確認点

- 実機 attempt10/11（スロット停止中の `enabled:false` 起動ログ確認含む）は commander 側で実施。
