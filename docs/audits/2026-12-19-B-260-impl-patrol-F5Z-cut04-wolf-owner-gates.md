# B-260 独立パトロール F5Z（改訂6 ClientBot CUT04 狼 Owner・ゲート再設計）記録

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / 新規 Read-Only セッション `ses_d7336c16dffeRsOpRETrkXEiGE`）
- 対象: コミット `fe7be47f` の `JukeboxV2BotScenario.java` 差分
- 判定: **PASS（P0=0 / P1=0 / P2=0 / P3=1）**

## 指摘

| 重大度 | 場所 | 内容 | 対応 |
|---|---|---|---|
| P3 | `JukeboxV2BotScenario.java:223-228`（`Cut04MobSpec` Javadoc）、`:256-259`（spider コメント） | 旧ゲート体系（body-drift/yaw 絶対ゲート等）の説明が残存。実行時 `cellGateNote`・評価コメントは正しい | コメント整備は後続コミットで実施（挙動不変）。 |

## 確認した整合点

- **狼 Owner**: `offlinePlayerUuidNbtInts(HOST_BOT)` は `UUID.nameUUIDFromBytes("OfflinePlayer:fugubot2")`（既存クライアント Owner 式と同一、`HOST_BOT="fugubot2"` は `real-client-test.ps1:1967` と一致）。`CUT04_WOLF_DUMMY_OWNER` の残存参照なし。
- **観測位置**: ホスト `(10010.5,150,10007.5)` は forceload/石床/空気内で壁と非干渉、待機中移動なし。全個体距離: pig_a 15.81 / pig_b 14.76 / zombie 13.04 / spider 13.60 / **wolf 9.49** / villager 11.40 / cat 10.30 / tagged 12.04。狼は 1x1 セル内変位を考慮しても最大 9.74 で「>LookAtPlayer 8.0」「<FollowOwner 開始 10.0」「<Sit 近接 12.0」を満たす。クライアント `(9990.5,9990.5)` は全個体 11.70〜18.79 で全 LookAt 範囲外。
- **javap 再確認（Paper 26.2）**: Wolf は `FollowOwnerGoal(10.0,2.0)`・`LookAtPlayerGoal(8.0)`・`SitWhenOrderedToGoal` を登録。`SitWhenOrderedToGoal.canUse` は orderedToSit=false・owner 非 null・同一レベル・distSq<144・owner lastHurtByMob==null で false（owner null なら true の旧条件）。`FollowOwnerGoal.canUse` は distSq < start² で false。両者ともオンラインのホスト Owner＋今回距離設定で成立。
- **ゲート再設計**: `cut04SettledWithin40` は eligible 6 体の pitch のみ（baselinePitchMedian null ガードあり）±10° 同時成立で判定、attempt4 データでは tick 0 成立見込み。失敗文言は計画書 §3.8 改訂6 と一致。yaw 振幅/分散・body drift 失敗判定は削除され、metrics 計算・`Cut04MobMetrics` フィールド・report JSON 出力・CSV 回転列は残存（記録のみ）。`CUT04_BODY_DRIFT_MAX` 残存参照なし。固定 ON>=4/OFF<=1/除外<4、歩行相対 ON>OFF、Pos、Health、サンプル数の各ゲートは無改変。
- **JSON/cleanup/回帰**: `"yawOffsetApplied": false` は report（`:1991-1993`）・`cut04-pertick.json`（`:2110-2111`）ともカンマ・括弧配置が有効。`bestEffortCleanup` の `tp fugubot2 10007.1 150 10002.5 facing 10004.5 150.8 10002.5` は有効構文で正常系 RESTORE・HostBot 初期位置と一致。CUT01〜14、撮影フロー、制御ファイル方式、EXPECTED_SHOTS=14、HARD_TIMEOUT_MS=360000、settle 10 tick、クライアント観測位置、CSV 列に回帰なし。

## 未確認点

- ビルド・実機 attempt5 での狼 Owner 解決、ON pitch 相対ゲート、Pos 相対ゲートは実測待ち。プラグイン側フォールバックは F5Y で確認。
