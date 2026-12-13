# Batch B-209「灰燼の覇王・アシュヴァルド」V2 最終検証・監査記録（2026-12-13）

- **ブランチ / Worktree**: `feat/b209-ashvald-boss` (`C:\fugu-wt\wt-b209-ashvald-boss`)
- **スコープ**: 2026-12-13 拡大フォレンジック監査で特定した全ビジュアル P0/P1 欠陥の根治（造形・ポーズ・テクスチャ・斬撃リボン・床 Gouraud AoE・3D アルファフェザー炎 VFX・バニラ粒子撤去・Bot 撮影安定化）。ゲームバランス数値（仮想 HP 10,000 / 人数補正 / ダメージ / 判定・ZoneSpec / 55% 閾値）および既存 4 ボス挙動は完全不変。
- **本番環境**: 未変更（検証専用 `slot-3` のみ使用、実行後に退避 JAR・`config.yml`・`server.properties`・`ops.json` を SHA-256 一致で復元）。

## 1. 単体テスト・ビルド・JAR 汚染検査

実行コマンド（JDK 25、`--no-daemon`）:

```powershell
.\gradlew.bat :fugu-rpg:test :fugu-mob-bridge:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --no-daemon
```

- **結果**: `BUILD SUCCESSFUL`（`GRADLE_EXIT=0`）
- **Companion JAR**: `FuguCompanion-0.1.6-S9.jar`（`4,172,282 bytes`, `2026-12-13 15:46:28`）
  - `BOT_HITS=0`（`clientBot` / `BotScenario` / `ClientBot` 混入ゼロ）
  - `FOG_MIXIN=1`（`FogRendererMixin` 正常同梱）
  - `SKY_MIXIN=1`（`SkyRendererMixin` 正常同梱）
- **RPG 検証 JAR**: `FuguRpg-0.1.0-S8.jar`（`435,693 bytes`, `2026-12-13 15:26:48`, SHA-256 `5CED4AF97A35051F34E7F274332B2A4DE2FE00F412AB793BF5092B3F9487E325`）

## 2. 独立コードパトロール（モジュール分割・並列・スコープ限定）

ユーザー追加方針に従い、変更モジュール別に分割・変更ファイル限定で独立リードオンリー監査を実施。

| 対象モジュール / 範囲 | モデル | 判定 | 指摘件数 |
|---|---|---|---|
| `fugu-companion-client`（骨格・モーション・斬撃数理・雰囲気・床ゾーン） | `gemini-4-neon-low` | **PASS** | P0: 0 / P1: 0 / P2: 0 |
| `fugu-companion-fabric`（メッシュ・テクスチャ・レンダラー・床 AoE・雰囲気 Mixin） | `gemini-4-neon-low` | **PASS** | P0: 0 / P1: 0 / P2: 0 |
| `fugu-rpg`（`HuntBossKit` / `HuntFx` / `AshvaldCompanionBridge` 等のサーバー側） | `gemini-4-neon-low` | **PASS** | P0: 0 / P1: 0 / P2: 0 |
| 追修正マイクロパトロール 1（`AshvaldBossBotScenario.java` `{NoAI:1b,Motion:[0,0,0]}`・クールダウン待機） | `gemini-4-neon-low` | **PASS** | P0: 0 / P1: 0 / P2: 2 |
| 追修正マイクロパトロール 2（`AshvaldMeshGeometry.java` クロスガード翼刷新・背骨リセス） | `gemini-4-neon-low` | **PASS** | P0: 0 / P1: 0 / P2: 0 |

## 3. 実機 OpenGL 検証（`slot-3`, `-RequireCompanion`, 2 回連続 PASS）

最終ビルド（`FuguCompanion` 15:46:28 + `FuguRpg` SHA-256 `5CED4AF9...`）にて `real-client-test.ps1 -Scenario ashvald-boss -Target slot-3 -Owner ses-b209-ashvald-v2 -RequireCompanion` を **2 回連続実行**。

| 回次 | 実行時刻 (JST) | エビデンスフォルダ | 結果 | 所要時間 | スクショ | Companion Gate | Fugu エラー | 設定/ops 復元 SHA-256 |
|---|---|---|---|---|---|---|---|---|
| **Run #1** | 2026-12-13 15:47:57 | `distribution/spikes/evidence/real-client/20261213-154757-slot-3-p32536-ashvald-boss` | **PASS (`EXIT 0`)** | 25.19s | 6/6 | `verified=True` (`gateEnabled=True`, `configureAccepted=True`, `legacyFailOpen=False`) | 0 | `config.yml` / `server.properties` / `ops.json` 全一致 |
| **Run #2** | 2026-12-13 15:49:55 | `distribution/spikes/evidence/real-client/20261213-154955-slot-3-p19728-ashvald-boss` | **PASS (`EXIT 0`)** | 18.48s | 6/6 | `verified=True` (`gateEnabled=True`, `configureAccepted=True`, `legacyFailOpen=False`) | 0 | `config.yml` / `server.properties` / `ops.json` 全一致 |

- Run #1 各ステップ実測:
  - `01-hunt-gui-5bosses.png`: 5 ボス石造ロビー GUI、アシュヴァルド選択確認
  - `02-ashvald-phase1-front.png`: `hp=10000/10000 phase=1 motion=0 (MOTION_IDLE) dist=8.2 relAngle=26.0 unfreezeSent=true`
  - `03-ashvald-cleave-aoe.png`: `motion=2 progress=0.33 trailQuadCount=8 zone=CONE(size=8.5, secondary=110.0, elapsedTicks=17/23)`
  - `04-ashvald-phase2-molten.png`: `hp=3840/10000 phase=2 molten=true motion=6 progress=0.61 dist=9.0 relAngle=-22.0`
  - `05-ashvald-closeup-detail.png`: `hp=3840/10000 phase=2 molten=true motion=6 dist=4.6 targetY=+2.85 relAngle=-14.1`
  - `06-ashvald-back-cape.png`: `hp=3840/10000 phase=2 molten=true motion=6 dist=6.8 angle=152.0 relAngle=152.0`
  - `cleanup_hunt_stop`: `/hunt stop` 後のボス描画・床 AoE 完全消去確認
- Run #2 各ステップ実測:
  - `01`〜`06` 全 6 枚 PASS（`02`: `motion=0`, `03`: `motion=2 progress=0.33 trailQuadCount=8 zone=CONE(18/23)`, `04`〜`06`: `phase=2 molten=true`, `cleanup_hunt_stop`: PASS）。

## 4. 最終 6 枚実機スクショ目視監査（`gemini-4-neon-high` ＋拡大クロップ精査）

証拠スクリーンショット保存先: [`docs/audits/2026-12-13-B-209-v2-evidence-shots/`](./2026-12-13-B-209-v2-evidence-shots/)

| # | ファイル | 判定 | P0 / P1 / P2 | 目視確認サマリー |
|---|---|---|---|---|
| 01 | [`01-hunt-gui-5bosses.png`](./2026-12-13-B-209-v2-evidence-shots/01-hunt-gui-5bosses.png) | **PASS** | 0 / 0 / 0 | 5 ボス均等配置・アシュヴァルド選択ハイライト・専用兜エンブレム・技ガイド・フッター 6 ボタンすべて鮮明で切れ・潰れなし。 |
| 02 | [`02-ashvald-phase1-front.png`](./2026-12-13-B-209-v2-evidence-shots/02-ashvald-phase1-front.png) | **PASS** | 0 / 0 / 0 | クロスヘア下の攻撃クールダウンバー 100% 消失。右肩担ぎ姿勢・重厚な十字鍔・完全無遮蔽の胸炉心・黒鉄/古金装甲・暗灰空・ボスバーすべて鮮明。 |
| 03 | [`03-ashvald-cleave-aoe.png`](./2026-12-13-B-209-v2-evidence-shots/03-ashvald-cleave-aoe.png) | **PASS** | 0 / 0 / 1 | バニラ四角粒子・破片ゼロ。刀身エッジ密着の 3D 溶鉄斬撃リボン（針状スパイク・隙間なし）と滑らかな連続 Gouraud 220° 床 AoE 扇形が整合。 |
| 04 | [`04-ashvald-phase2-molten.png`](./2026-12-13-B-209-v2-evidence-shots/04-ashvald-phase2-molten.png) | **PASS** | 0 / 0 / 1 | 足元のバニラ溶岩ドット 100% 消失。両手把持・無遮蔽の灼熱炉心＆王冠兜・深紅空・滑らかな衝撃波リング・ソフトな刀身発光オーラ。 |
| 05 | [`05-ashvald-closeup-detail.png`](./2026-12-13-B-209-v2-evidence-shots/05-ashvald-closeup-detail.png) | **PASS** | 0 / 0 / 1 | 蜘蛛脚状クロスガード突起 100% 撤去→極厚鍛造鉄＋古金フィニアルのゴシック十字鍔へ刷新。折り紙三角形炎 100% 消失。ダマスカス鋼・白熱ルーン・溶鉄亀裂脈・灼熱胸炉心・兜すべて明瞭。 |
| 06 | [`06-ashvald-back-cape.png`](./2026-12-13-B-209-v2-evidence-shots/06-ashvald-back-cape.png) | **PASS** | 0 / 0 / 1 | 上部マントへの背骨貫通スライバー 100% 消失。金菱形刺繍帯・焼け焦げ熾火ボロ裾・背面装甲接合・接地ブーツすべて破綻なし、床ドットゼロ。 |

- **最終目視合計**: **6 / 6 PASS（P0: 0 / P1: 0 / P2: 4）**
