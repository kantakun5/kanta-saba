# B-260 ClientBot CUT04 追加修正報告（狼ダミー Owner・cleanup 復帰・撮影待ち）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / 新規セッション `ses_d73473d7affeAvuCV1I2QsHT3h`）
- 状態: 修正完了・`:fugu-companion-fabric:compileClientBotJava` BUILD SUCCESSFUL（実機・独立検証は指揮官側）
- 背景: 独立パトロール F5W P1（遠隔待避で狼のバニラ `FollowOwnerGoal` が発動）

## 変更ファイル（1件のみ）
- `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/JukeboxV2BotScenario.java`（+16 / −2）

## 変更点
1. **P1: 狼 Owner を固定非接続 UUID へ**（269–272, 1295行）: `CUT04_WOLF_DUMMY_OWNER = new UUID(0L, 260260L)` を追加し、`summonCut04Mob` の wolf ケースを `Owner:<dummy>` に変更。`Sitting:0b` は維持し、Owner NBT 付きでテイム済み判定・非座り対象を維持。猫は従来の `offlineOwnerUuidNbtInts()` のまま。
2. **P3c: 撮影前待ち**（1120行）: `tickCut04Shot` の `tickWait` 5→8 tick。
3. **P3b: 失敗時 cleanup**（2806–2814行）: `cut04CellsBuilt` 復元時に best-effort で `tp fugubot2 10007.1 150 10002.5` を追加。正常系 RESTORE は不変。
4. 観測位置・settle 10 tick・ゲート値・CSV/JSON・EXPECTED_SHOTS・HARD_TIMEOUT_MS・CUT01〜14 は不変。

## 確認
- `:fugu-companion-fabric:compileClientBotJava --no-daemon` → BUILD SUCCESSFUL（9s）。
