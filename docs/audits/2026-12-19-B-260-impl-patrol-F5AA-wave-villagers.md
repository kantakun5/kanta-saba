# B-260 独立パトロール F5AA（改訂7 CUT04 波ゲート村人ペア変更）記録

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / 新規 Read-Only セッション `ses_d73303a35ffeMDvA64kvTUlYcM`）
- 対象: コミット `e1162eff`（`JukeboxV2BotScenario.java` のみ）
- 判定: **FAIL（P0=1 / P1=0 / P2=1 / P3=2）**

## 指摘

| 重大度 | 場所 | 内容 | 対応 |
|---|---|---|---|
| P0 | `JukeboxV2BotScenario.java:271,1299-1306,1314-1322,153` | 新セル `villager_b` (10001,9996) の南壁 glass `fill 10000 150 9997 10002 152 9997` が設置済みジュークボックス `PLACED_JB_POS=(10000,150,9997)` を上書き破壊し、`clearCut04Cells` でも air 化。CUT04 以後 JB 再配置経路がなく CUT13（PLACED セッション＋ディスク使用）が確定的に失敗する。attempt5 はセルが JB に触れなかったため未顕在。 | `villager_b` セルを **(10001,10001)** へ移設（bbox x10000..10002/z10000..10002、JB 非接触、床 fill 内、他セル内部と非重複）。修正委託済み。 |
| P1 | — | なし | — |
| P2 | `JukeboxV2BotScenario.java:959-970,981` | wave seed 分離度が readiness 条件に入っていない（実測記録のみ）。NBT 未適用なら期待ラグが小さくなり calm ゲートが不安定化し得る。 | `waveUuidNbtApplied` を report に記録＋タイムアウト文言へ wave seed 追加（再召喚リトライは省略、失敗は fail 側）。 |
| P3 | `:1380-1423` | wave 固定 UUID の hash01 自己テストベクタがない。 | 257→0.013768217967337515、213→0.9934100335766433 を追加委託。 |
| P3 | `:1027-1034` | セットアップ失敗文言に wave seed が出ない。 | P2 対応と併せて追加委託。 |

## 確認した整合点

- 固定 UUID 村人ペア: `villager`（cell 10003,9998）・`villager_b` とも eligible、UUID `[I;0,0,0,257]`/`[I;0,0,0,213]`、CustomName/Tags/PersistenceRequired の SNBT 有効。seed 257→0.013768…、213→0.993410…、|Δ|=0.9796、calm 期待 −88.17ms / hype −30.86ms、pig 候補 UUID と非重複。
- 波ゲート: `villager`/`villager_b` の ON_CALM/ON_HYPE pitch で相互相関、しきい値既存踏襲（calm: lag≠0・符号一致・corr>0.2、hype: 符号一致・lag0 許容、spread<=0 skip）、失敗文言 `wave villager calm/hype`。pig 相関は診断記録に降格。attempt5 villager 系列（60 tick ゼロ 0・振幅 43.6°）から村人ペアは lag≈−2/corr≈0.99 で成立見込み。
- report JSON 新フィールドのカンマ・括弧有効、既存 pig 系維持、`cellGateNote` 更新。`villager_b` のサンプル数・settle・pitch/Pos/Health ゲート・CSV/JSON・cleanup は spec ループで自動適用。CUT01〜14・制御ファイル・撮影・EXPECTED_SHOTS=14・HARD_TIMEOUT_MS・settle 10 tick に回帰なし。

## 未確認点

- ビルド・実機は commander 側で修正後パトロール（F5AB）→ attempt6 として確認。
