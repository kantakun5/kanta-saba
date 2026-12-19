# B-260 ClientBot CUT04 追加修正 独立パトロール F5V（ホスト BOT 制御ファイル方式）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d737dc970ffeE3UMdBdL4RTnxa`
- 対象: コミット `5e61b0d5` の `JukeboxHostBotScenario.java` / `JukeboxV2BotScenario.java` 差分、attempt2 解析、L4 fix8 報告、F5U 記録、両シナリオ CUT04 周辺、`real-client-test.ps1` の共有 outDir / done.flag、計画書該当節
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=2 / P3=2）

## 重大度別指摘表

P0 / P1: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2 | `JukeboxHostBotScenario.java:258-268,288-290` | ack 書き込みは pending クリア後に試行し失敗を握り潰すため、失敗すると以後 ack 再発行がなくクライアントは 360 tick 待ちで失敗（fail-safe だが原因ログなし）。evidence dir 再利用時の古い ack 削除後も同様 | pending クリアを ack 書き込み成功後へ移す、または ack 欠落時に再書き込み |
| P2 | `JukeboxV2BotScenario.java:2697-2710`、`JukeboxHostBotScenario.java:91-95` | 失敗経路では cleanup の control=`on` 書き込み後、ホストが次 tick に読む前に `done.flag` で終了する競合余地。次回 CUT04 は control=`off` が初期値 `on` と異なるため必ず再送・ack され自己回復し、CUT04 合否への影響なし | failFlush 後に done.flag、またはホスト終了前に制御を1回処理 |
| P3 | `JukeboxHostBotScenario.java:291-294` | ack は read-back ではなく 10 tick 待ちの時間ベース。loopback＋後続 WAIT_MOBS/baseline 20 tick で実質安全、未処理なら OFF ゲートが失敗し誤 PASS なし | 任意: 待機延長や status 読戻し |
| P3 | `JukeboxV2BotScenario.java:847-851,858-862` | 制御ファイル IO 失敗で CUT04 即失敗（リトライなし）。ローカル書込みで通常成功。非原子的 write の途中読みはホスト側無視＋再試行と WAIT_MOBS で吸収 | 任意: リトライ／atomic move |

## 確認した整合点（要点）
- 制御/ack の流れ: クライアントが ack 削除＋control=`off` 書き込み→ホストが `KEEP_ALIVE` で毎 tick 監視し自身で `jb headbang off` 送信→10 tick 後 ack=`off`→クライアント readiness 条件に ack=`off` を含みタイムアウトに ack 内容を出力。検知 1 tick＋10 tick は 360 tick 予算内。
- 共有 outDir は `real-client-test.ps1` が両ボットへ同一 `$EvidenceDir` を `-Dfugu.bot.out` で渡し、両 `resolveOutDir` 実装が一致。evidence dir は run ごとに新規、クライアントも開始時 ack 削除で二重保護。
- コンパイル整合: `tickCut04BuildCells` の `throws IOException` と呼出側 `runTick`/`onEndTick` 捕捉、`writeHostHeadbangControl` 呼出側の Throwable 捕捉を静的確認。fix8 の `compileClientBotJava` 成功と一致。
- 復元・冪等性: 正常経路 `tickCut04Restore` control=on、cleanup でも冪等再送。失敗経路 `cut04CellsBuilt` 時のみ control=on＋接続生存時 `jb headbang on`。`cut04CellsBuilt` は control 書き込み前に立つ。
- 回帰なし: 差分は HostBot の KEEP_ALIVE 追加と V2 の CUT04 制御・cleanup に限定。再生維持ロジック、セグメント順・60 tick・ゲート値・`HARD_TIMEOUT_MS`/`EXPECTED_SHOTS`・他カット・`json.append("}}")` 不変。`execute as ... run jukebox headbang` は完全除去。
- 残存リスク（単独セッションでの headbang yaw による体 yaw 回転可能性、>5° なら計画書フォールバック）が記録されている。

## 確認範囲・未確認点
- 確認: `5e61b0d5` 差分、両シナリオ CUT04/cleanup/resolveOutDir/終了処理、attempt2 解析、F5U、計画書、`real-client-test.ps1` の outDir/done.flag、attempt2 証跡構成。Read-Only 厳守。
- 未確認（実行禁止）: attempt3 での ack タイミング実測・ON/OFF 対照・体 yaw ドリフト、10 tick でのサーバー処理完了実測（静的推定）、ボット設定永続化の実挙動。
