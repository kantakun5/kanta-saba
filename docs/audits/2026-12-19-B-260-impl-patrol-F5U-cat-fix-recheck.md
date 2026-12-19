# B-260 ClientBot CUT04 追加修正 独立パトロール F5U（ホスト隔離・JSON 括弧修正）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d738267bfffee4qUlaYOPHp2tM`
- 対象: コミット `112ba621` の `JukeboxV2BotScenario.java` 差分（+16/−1）、失敗解析、L4 fix7 報告、run1 証跡、`JukeboxHostBotScenario` / `MobHeadbangService` / `JukeboxCommand` / `plugin.yml`
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=1 / P3=2）

## 重大度別指摘表

P0 / P1: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2 | `JukeboxV2BotScenario.java:1107-1126`、失敗経路 `1086-1093`→`failAndStop`→`bestEffortCleanup` | headbang ON 復元は成功経路（CUT04_RESTORE）のみ。CUT04 ゲート失敗時は例外で `failAndStop`→`bestEffortCleanup` となり、復元送信がないためクライアント・ホストとも OFF のまま検証スロットの設定に残る | `bestEffortCleanup` で CUT04 開始済みなら両方 `headbang on` を best-effort 送信（後続修正で対応） |
| P3 | `JukeboxV2BotScenario.java:836,1119` | ホスト OFF/ON の read-back 確認なし。`execute as` 失敗でも例外にならないが、OFF 区間ゲートが失敗するため誤 PASS にはならない（fail-safe） | 任意: ホストセッション存在確認等 |
| P3 | `JukeboxV2BotScenario.java:818-820,836` | 召喚とホスト OFF の間にホストが数 tick 適用する余地はあるが、tickWait=16＋WAIT_MOBS を経て baseline 開始するため実質影響なし | 対応不要 |

## 確認した整合点（要点）
- `HOST_BOT="fugubot2"`、`jukebox` コマンド登録・権限（`fugujukebox.use` 既定 true）、`JukeboxCommand` の headbang 処理、`MobHeadbangService` が毎 tick 所有者設定を読むことを確認（当時の静的確認）。
- `writeCut04Evidence` の `json.append("}}")` で括弧・カンマが釣り合い有効 JSON になること（旧証跡の 25799 文字目 parse 失敗も再確認）。
- 変更が 4 箇所に限定され、セグメント順・60 tick・ゲート値・HARD_TIMEOUT_MS/EXPECTED_SHOTS・他カット・cleanup に回帰なし。
- 残存リスク（headbang yaw offset による体 yaw 回転の可能性）と再実行での実測・計画書フォールバック方針の記録を確認。

## 確認範囲・未確認点
- 確認: `112ba621` 差分、CUT04 全体、HostBot、Service/Command/plugin.yml、run1 証跡。Read-Only 厳守。
- 未確認: 実機再実行（指揮官側）。**追記: その後の実機 attempt2 で `execute as fugubot2` は Bukkit コマンドに元 sender（fugubot1）のまま渡りホスト設定が変わらないことが判明したため、本修正のホスト隔離方式は制御ファイル方式へ差し替え（別コミット・別パトロール）。JSON 括弧修正は attempt2 で有効 JSON を確認済み。**
