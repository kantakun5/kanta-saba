# B-260 追加修正報告（改訂6: yaw 振幅 0 フォールバック・CUT04 狼 Owner／ゲート再設計）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max）
  - プラグイン: セッション `ses_d73393901ffeyoC8y7vZKu1RCO`
  - ClientBot: セッション `ses_d733938feffefcGMS7layVMTXQ`
- 背景: `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt4-analysis.md`、計画書改訂6

## 変更点

### 1. プラグイン yaw 振幅 0 フォールバック（計画書 §3.5 フォールバック発動）
- `fugu-jukebox/src/main/java/dev/fugu/jukebox/service/MobHeadbangService.java`（723–729行付近）: 通常個体の `lookAt` ターゲット yaw を `computeTargetYaw(loc.getYaw(), 0.0f)`（現在の体 yaw、yaw オフセット 0）へ変更。pitch・非有限フォールバック・速度引数・ホップ・凍結個体 `setRotation` は不変。`MobHeadbangChoreography.pose` の yaw ±18° 計算は保持（本番適用は別承認）。
- `fugu-jukebox/src/test/java/dev/fugu/jukebox/service/MobHeadbangServiceTest.java`（1079–1089行付近）: `nonFrozenPigUsesLookAtAndNotSetRotationViaStep` の期待 `lookYaw` を `computeTargetYaw(20.0f, 0.0f)` に変更し、`|pose.yawOffsetDeg()| > 1` かつ offset ありターゲットと ≥1° 異なることを追加検証。

### 2. ClientBot CUT04（`JukeboxV2BotScenario.java` のみ）
- 狼 Owner をオンラインホスト BOT `fugubot2` の offline UUID へ（`offlinePlayerUuidNbtInts(String)` 追加、`CUT04_WOLF_DUMMY_OWNER` 削除、`summonCut04Mob` wolf ケース）。理由: offline owner ではバニラ `SitWhenOrderedToGoal.canUse()` が true になり強制座り→除外・AI 停止（attempt4 実測）。
- ホスト観測位置 `CUT04_OBSERVE_HOST_POS` を `10010.5 150 10007.5`（狼 9.49 blocks: >LookAt 8 / <FollowOwner 10 / <Sit 近接条件 12、猫 10.30 > 10、他モブ最小 ~11.4）。クライアント位置は不変。
- settle ゲート（`cut04SettledWithin40`）を全個体 pitch のみへ変更し、失敗文言を `pitch not within baseline +/-10deg by tick 40` に更新。
- yaw 振幅/分散 `ON>OFF` と体 yaw ドリフト（絶対・相対）の失敗判定を削除（metrics 計算・`Cut04MobMetrics`・CSV/JSON 出力は生値記録として維持）。`CUT04_BODY_DRIFT_MAX` 定数削除。
- `report.json`（metrics.cut04）と `cut04-pertick.json` のトップレベルに `"yawOffsetApplied": false` を追加。`cellGateNote` 文言更新。
- `bestEffortCleanup` のホスト復帰 tp を `CUT04_HOST_ORIGINAL_TP` 定数再利用へ（F5X P3）。
- 不変: クライアント/ホスト観測位置（クライアント）、settle 10 tick、pitch/位置/体力/除外/settle band 数値、CSV 列、制御ファイル方式、撮影フロー、CUT01〜14、EXPECTED_SHOTS、HARD_TIMEOUT_MS。

## 確認（司令官側で再実行）
- `:fugu-jukebox:test --rerun-tasks --no-daemon`: BUILD SUCCESSFUL、29 ファイル 184 テスト failures=0 errors=0（`MobHeadbangServiceTest` 36、`MobHeadbangChoreographyTest` 21、`MobHeadbangFilterTest` 13、`MobHeadbangBeatAnalysisTest` 16、`JukeboxConfigMobHeadbangTest` 10）。
- `:fugu-companion-fabric:test --rerun-tasks --no-daemon`: BUILD SUCCESSFUL（exit 0）。
- `:fugu-companion-fabric:compileClientBotJava --no-daemon`: 実装係が BUILD SUCCESSFUL 確認（15s）。

## 未確認点
- 実クライアント attempt5・独立パトロール（F5Y/F5Z）・最終フルテストは指揮官側で実施。
