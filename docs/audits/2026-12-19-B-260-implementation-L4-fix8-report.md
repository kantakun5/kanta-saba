# B-260 ClientBot CUT04 追加修正報告（ホスト BOT 制御ファイル方式）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / 新規セッション `ses_d737fe721ffeRIH4v8sdoKT47y`）
- 状態: 修正完了・`:fugu-companion-fabric:compileClientBotJava` BUILD SUCCESSFUL（実機・独立検証は指揮官側）

## 背景
attempt2 で `execute as fugubot2 run jukebox headbang off` は Paper 26.2 の Bukkit プラグインコマンドに元の CommandSender（fugubot1）のまま渡り、ホスト BOT の設定が変わらないことが判明（ホスト側チャットに OFF メッセージなし）。共有 outDir の制御ファイル経由でホスト自身にコマンドを実行させる方式へ変更。

## 変更ファイル（2件）
- `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/JukeboxHostBotScenario.java`（+60）
- `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/JukeboxV2BotScenario.java`（+77/−10 相当）

## 変更点
1. **ホスト BOT 制御ファイル監視（HostBot）**: `KEEP_ALIVE` で毎 tick `tickHeadbangControl`。`host-headbang-control.txt` の `on`/`off` が前回適用状態（初期 on）と異なればホスト自身が `jb headbang <state>` を送信し、10 client ticks 待ってから `host-headbang-ack.txt` に適用状態を書き込む。制御ファイルなし/不正値/IO 失敗は無視し再生維持ロジックは不変。
2. **クライアント側（V2）**:
   - `tickCut04BuildCells`: `execute as` を削除し、ack ファイル削除＋control に `off` を書き込み（`throws IOException` 追加）。
   - `tickCut04WaitMobs`: readiness 条件に `ack=="off"` を追加、タイムアウトメッセージに `hostHeadbangAck=` を追加。
   - `beginCut04Segment`: コメントを実態（ホストは control 経由で CUT04 中 OFF 固定、ON/OFF はクライアントのみ）に更新。
   - `tickCut04Restore`: `execute as` を削除し control に `on` を書き込み（失敗は非致命ログ）。クライアント自身 `jb headbang on` は維持。
   - `bestEffortCleanup`: `cut04CellsBuilt` が true なら control `on` 書き込み＋接続生存時に `jb headbang on` 送信（失敗時復元、冪等）。
   - `cut04-pertick.json` の `json.append("}}")` は維持。
3. セグメント順・60 tick 観測・ゲート値・`HARD_TIMEOUT_MS`/`EXPECTED_SHOTS`・他カット・cleanup の既存動作は不変。

## 確認
- `:fugu-companion-fabric:compileClientBotJava --no-daemon` → BUILD SUCCESSFUL（11s）。
- 実機再検証（attempt3）・独立パトロールは指揮官側で実施。
