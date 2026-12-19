# B-260 独立パトロール F5W（ClientBot CUT04 観測プレイヤー隔離・遷移待ち）記録

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / 新規 Read-Only セッション `ses_d73499613ffebYDJBkG0qZ8TMI`）
- 対象: コミット `faff5eef`（`JukeboxV2BotScenario.java` のみ）
- 判定: **FAIL（P0=0 / P1=1 / P2=1 / P3=1）**

## 指摘

| 重大度 | 場所 | 内容 | 対応 |
|---|---|---|---|
| P1 | `JukeboxV2BotScenario.java:849-850,119-122,256,1290-1291,1325-1328` | CUT04 立ちテイム済み狼は `Owner=<クライアント offline UUID>`・`Sitting:0b`。クライアントを (9990.5,150,9990.5) へ遠隔待避すると狼–所有者距離 18.79 blocks となり、バニラ `FollowOwnerGoal` の追従開始（>10）・テレポート閾値（>12）を超えて狼がクライアント隅へテレポートし、セルから消失して WAIT_MOBS タイムアウト／サンプル不足になる（attempt3 は 8.25 blocks で未発現）。 | 狼の `Owner` を非接続固定ダミー UUID（`new UUID(0L, 260260L)`）へ変更。`Sitting:0b` と Owner NBT は維持し、プラグインのテイム判定（`isTamed() || getOwnerUniqueId()!=null`）対象を維持。 |
| P2 | `JukeboxV2BotScenario.java:1031-1042,1730-1774,1843-1851` | (a) settle ゲート実効窓が捨て 10 tick＋tickWait 2 を含む約 52 tick まで戻れば合格になり、計画書 §3.8「停止後 40 tick 以内」と定義がずれる。(b) `RandomLookAroundGoal` 等のバニラ AI ノイズは射程隔離では除去できない。 | (a) attempt4 の per-tick で実測を確認し、必要なら計画書の定義・失敗文言を明示改訂。(b) 隔離後に体 yaw ドリフトが残る場合は計画書 §3.5 のフォールバック（yaw 振幅 0）へ。 |
| P3 | `JukeboxV2BotScenario.java:838-850,2788-2819,1113-1116` | (a) 観測隅の床は準備スクリプトの石床依存。(b) 失敗時 cleanup にホストの遠隔位置 tp 復帰がない。(c) 撮影前待ち 5 tick は滞留時に遠方撮影の余地。 | (b) cleanup にホスト復帰 tp を追加。(c) 撮影前待ちを 8 tick に増やす。(a) は既存床前提をコメント明記／必要なら fill 追加。 |

## 確認できた整合点

- 観測距離（水平）: クライアント(9990.5,9990.5) から pig_a 11.70 / pig_b 13.60 / zombie 14.32 / spider 16.49 / wolf 18.79 / villager 15.26 / cat 17.00 / tagged 14.21。ホスト(10010.5,10010.5) から wolf 12.37・cat 13.00 が最小で全モブ > 最大 LookAtPlayerGoal 射程 10.0。
- 両隅とも準備スクリプトの `9990..10010 y149 stone` 上、forceload 済み。全モブはトラッキング範囲内・プラグイン半径 24 内。
- クライアントは OP 付与済みで `tp <player> x y z` 送信可能。HostBot は周期位置上書きなし。
- settle 10 tick 中はサンプル・`cut04TickInSegment` を進めず、初回実サンプルで `startEpochMs` を更新。シーク位置計算・HARD_TIMEOUT_MS・cut04WaitTotalTicks・CUT01〜14・EXPECTED_SHOTS・ゲート定数・JSON/CSV 形式に回帰なし。
- 撮影後は遠隔位置へ戻してから OFF_HYPE を開始、RESTORE のホスト復帰位置は HostBot 初期位置と一致。
- 新規 import・checked 例外なし。`runTick throws IOException` 維持。

## 状態

- P1 修正を `ember-max` へ委託済み（狼ダミー Owner・cleanup ホスト復帰・撮影待ち 8 tick）。修正後に再パトロール（F5X）を実施する。
- attempt4 実行タスクは P1 修正完了まで停止した。
