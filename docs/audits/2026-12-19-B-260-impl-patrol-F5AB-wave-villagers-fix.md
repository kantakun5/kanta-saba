# B-260 独立パトロール F5AB（F5AA P0 修正再確認: villager_b セル移設・wave 証跡）記録

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / 新規 Read-Only セッション `ses_d732d278fffeNAxGNlPpD1epeP`）
- 対象: コミット `4a6589c7`（`JukeboxV2BotScenario.java` のみ、+15/−2）
- 判定: **PASS（P0=0 / P1=0 / P2=0 / P3=0）**

## 確認した整合点

- **P0 修正**: `villager_b=(10001,10001,h0)`。壁・屋根の生成範囲は x10000..10002 / z10000..10002（y150..153）で JB `(10000,150,9997)` を含まない（最寄り北壁 z10000 で 3 ブロック離隔）。`clearCut04Cells` の矩形も z10000..10002 で JB 非接触、床ストリップは y149 のみ。旧残骸除去 `fill 10001 150 9996 10002 152 9998 air` も JB を含まない。
- **他セル非干渉**: 内部重複なし。tagged_excluded (10001,9999) とは共有壁 z10000・共有屋根行 z10000 を同材（glass/stone）で共有するのみ。床 fill（x9996..10008, z9992..10003）内。召喚位置 (10001.5,150,10001.5)、`findCut04Mob` box/maxDist 1.0 は他モブ（villager √13、tagged 距離2・型違い）と非混同。JB から √17≈4.12<24、host から √117≈10.82（コメント一致）、client から √242≈15.56。
- **CUT13 回帰なし**: 新セルは JB を保持し、セル清除は CUT04_RESTORE 時点で CUT13 より前。
- **P2/P3**: `cut04WaveUuidNbtApplied` は `tickCut04WaitMobs` で実測 UUID 比較により設定・readiness 成功時に格納され、report JSON の `pigUuidNbtApplied` 直後に正しいカンマで `"waveUuidNbtApplied"` を出力。タイムアウト文言に `waveSeedA/B` 追加（変数スコープ整合）。hash01 自己テストに waveA `0.013768217967337515`（UUID(0,257)）・waveB `0.9934100335766433`（UUID(0,213)）を追加（全精度一致・許容 1e-12）。
- **回帰・コンパイル**: 差分は上記＋コメントのみ。観測位置・狼 Owner・波ゲート式/しきい値・pig 診断・settle/pitch/Pos/Health/除外・10 tick settle・CUT01〜14・EXPECTED_SHOTS=14・HARD_TIMEOUT_MS=360000・制御ファイル・撮影フローに変更なし。新規 import・checked 例外なし。

## 未確認点

- 実機 attempt6（JB 保持・CUT13・wave ゲート成立・hash 自己テスト実行 PASS）は commander 側で確認。
