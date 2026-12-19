# B-260 ClientBot CUT04 追加修正報告（観測プレイヤー隔離・セグメント遷移待ち）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / 新規セッション `ses_d734ac32effeXE3vvqm8cHuysw`）
- 状態: 修正完了・`:fugu-companion-fabric:compileClientBotJava` BUILD SUCCESSFUL（実機・独立検証は指揮官側）

## 背景
attempt3 でホスト設定 OFF は成功したが、プレイヤー近接によるバニラ `LookAtPlayerGoal` 干渉（OFF 区間 pitch 振れ・ON 体 yaw 汚染）とセグメント開始直後の遷移残差サンプルで CUT04 が 10 ゲート失敗した。

## 変更ファイル（1件のみ）
- `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/JukeboxV2BotScenario.java`（+60 / −1）

## 変更点
1. **定数追加**: `CUT04_SEGMENT_SETTLE_TICKS=10`、観測位置クライアント `(9990.5,150,9990.5)`・ホスト `(10010.5,150,10010.5)`、撮影用クライアント tp、ホスト復帰 tp。
2. **観測位置への待避（`tickCut04BuildCells`）**: モブ召喚後、クライアントとホストを全 `LookAtPlayerGoal` 射程外（pig 6/wolf 8/cat 10 等）の遠隔位置へ tp。CUT01〜03・CUT05〜14 の位置は不変。
3. **遷移待ち（`beginCut04Segment` / `tickCut04Observe`）**: SEEK＋`jb headbang on/off` 送信後 10 tick はサンプル・tick カウントを進めず、settle 後に 60 tick（BASELINE 20 tick）を記録。`startEpochMs` は settle 後の初回サンプル時刻に合わせる。CUT04 全体で約 +3 秒。
4. **CUT04_SHOT**: 撮影前にクライアントを従来見学位置 `(9999.5,150,9996.5) facing (10002,150.8,9995)` へ戻し `tickWait=5` 後に撮影。撮影後は遠隔観測位置へ戻してから OFF_HYPE 開始（settle が tp 遅延を吸収）。
5. **CUT04_RESTORE**: ホストを元位置 `(10007.1,150,10002.5) facing (10004.5,150.8,10002.5)` へ復帰（CUT05 同期距離用）。
6. ゲート値・`cut04-pertick.csv/json` 形式・ホスト制御ファイル方式・他カット・`EXPECTED_SHOTS` は不変。

## 確認
- `:fugu-companion-fabric:compileClientBotJava --no-daemon` → BUILD SUCCESSFUL（8s）。
- 実機 attempt4・独立パトロールは指揮官側で実施。
