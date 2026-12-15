# Batch B-209「灰燼の覇王・アシュヴァルド」V3《Elden Boss Engine》最終検証・監査記録（2026-12-13）

- **ブランチ / Worktree**: `feat/b209-ashvald-boss` (`C:\fugu-wt\wt-b209-ashvald-boss`、`main` B-241 統合済み `26802bd3` 取り込み済み)
- **スコープ**: ユーザー承認済み「案 C フル革命」に基づく V3《Elden Boss Engine》全面刷新
  1. 汎用 glTF 2.0 (`.glb`) 純 Java 4 ボーン LBS CPU スキニング＆クォータニオン SLERP アニメーションエンジン（Vanilla / Sodium / Iris 100% 互換、標準 `RenderTypes` のみ、カスタム GLSL ゼロ）。
  2. Blender 4.5.17 LTS Portable CLI によるダークファンタジー重鎧騎士＋彫刻大剣（4.8m）＋9 尖塔ゴシック王冠・深紅バイザー・Voronoi 溶岩胸炉心＆黒鉄爪ケージ・3 層大型左肩甲・肩掛け襟＆鎖留め具・多襞焼け焦げボロマント＋Mixamo プロ大剣モーキャプ全 11 クリップ統合 `ashvald_elden.glb`。
  3. サーバー実移動アクション刷新（`DRAG_LUNGE` 壁衝突停止付き加速ダッシュ実移動、`SKY_METEOR_SLAM` 天井クランプ付き放物線跳躍、溜め前半旋回追尾→振り下ろし直前軸ロック）、実床ブロック色サンプリング 3D 地形破壊破片・火花・溶岩亀裂・白金黄金フラッシュ VFX。
  4. B-241 ジャスト回避／見切り連動の体勢崩し（P1=100 / P2=120、ジャスト回避 40、通常 5〜12、3.0s 膝崩れ `MOTION_STAGGER_KNEEL`、被ダメ 1.5x、8s 無被弾 8.0/s 回復）。
  5. **既存バランス＆既存 4 ボス完全不変**（仮想 HP 10,000・人数補正 +45%/人・55% 第 2 形態移行・各技のダメージ／範囲は未変更）。
- **本番環境**: 完全非接触（検証専用 `slot-3` のみ使用、実行後に退避 JAR・`config.yml`・`server.properties`・`ops.json` を SHA-256 完全一致で復元）。

## 1. Blender アセット生成・単体テスト・ビルド・JAR 汚染検査

- **GLB 生成（Blender 4.5.17 LTS Portable CLI）**:
  - 出力: `fugu-companion-fabric/src/client/resources/assets/fugu-companion/models/boss/ashvald_elden.glb`（`11,735,984 bytes`, 15,896 頂点 / 24,623 三角形 / 71 ボーン / 全 11 クリップ `min=0.033s` 自動検証 PASS / 6 ソケット完備）。
- **全 5 モジュール単体テスト＆ビルド（JDK 25, `--no-daemon`）**:

```powershell
$env:JAVA_HOME = 'C:\fugu-work\tools\jdk-25'
.\gradlew.bat :fugu-combat:test :fugu-rpg:test :fugu-mob-bridge:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar :fugu-rpg:jar :fugu-combat:jar --no-daemon
```

- **結果**: `BUILD SUCCESSFUL`（全モジュール GREEN、GLB 実ファイル結合テスト `AshvaldEldenGltfIntegrationTest`・体勢値テスト `AshvaldStanceTrackerTest`・アニメーション制御テスト `AshvaldAnimationControllerTest` すべて PASS）。
- **ビルド済み JAR 検証**:
  - `FuguCompanion-0.1.6-S9.jar`: `15,385,433 bytes`, SHA-256 `1ECAFCEDAB3CFDD675EBE92310BF696DDFC544EAEDEC173E735E4B9B26442DD8`
    - **`BOT_HITS=0`**（`clientBot` / `bot/` クラス混入ゼロ）
    - **`GLB_ENTRIES=assets/fugu-companion/models/boss/ashvald_elden.glb`**
  - `FuguRpg-0.1.0-S8.jar`: `443,985 bytes`, SHA-256 `E97A28716A1B18B378F579D3886D599037D726466BF038DAD6B160CE25D203AF`
  - `FuguCombat-0.1.0-COMBAT.jar`: `746,285 bytes`, SHA-256 `3EA5F8B926EA52B30CF7570BFBE41E3480FFDA1A3CB69DF6B3B82AA96417A90A`

## 2. 独立コードパトロール（モジュール分割・並列・変更ファイル限定）

| 対象範囲 | モデル | 判定 | 指摘件数 |
|---|---|---|---|
| 初回 3 モジュール並列パトロール（`fugu-companion-client` / `fugu-companion-fabric` / `fugu-rpg` + `fugu-combat`、P1 3 件修正後再パトロール） | `gemini-4-neon` | **PASS** | P0: 0 / P1: 0 |
| R2 修正差分パトロール（`GlbParser` / `HuntBossKit` / `GltfMeshRenderer` / `AshvaldBossRenderer` 等 6 ファイル） | `gemini-4-neon` | **PASS** | P0: 0 / P1: 0 |
| R3 修正差分パトロール（`AshvaldAnimationController` / `AshvaldBossRenderer` / `AshvaldTerrainDebrisRenderer` / `AshvaldBossBotScenario`） | `gemini-4-neon` | **PASS** | P0: 0 / P1: 0 / P2: 4 |
| R4 修正差分パトロール（`CLEAVE_WARP`・体勢崩し白金黄金バースト・`resetEncounterTracking` 等 3 ファイル） | `gemini-4-neon` | **PASS** | P0: 0 / P1: 0 / P2: 1 |
| R5 最終差分パトロール（`submitSlashRibbons` 床クランプ `ry+0.16`・`cleanTicks` ガード 2 ファイル） | `gemini-4-neon` | **PASS** | P0: 0 / P1: 0 |

## 3. 実機 OpenGL 検証（`slot-3` / `slot-1`, `-RequireCompanion`, 2 回連続 PASS）

| 回次 | 実行時刻 (JST) | スロット / モード | エビデンスフォルダ | 結果 | 所要時間 | 出力 | Companion Gate | Fugu エラー | SHA-256 復元 |
|---|---|---|---|---|---|---|---|---|---|
| **Run #1** | 2026-12-13 18:35:19 | `slot-3` / 静止画 6 枚＋20fps Animated WebP 4 本 (`FUGU_BOT_B209_ANIM=1`) | `distribution/spikes/evidence/real-client/20261213-183519-slot-3-p16160-ashvald-boss` | **PASS (`EXIT 0`)** | 68.33s | 静止画 6/6 + WebP 4/4 (`8.63MB`) | `verified=True` (`gateEnabled=True`, `configureAccepted=True`, `legacyFailOpen=False`) | 0 | 全 5 ファイル完全一致 |
| **Run #2** | 2026-12-13 18:43:47 | `slot-1` / 通常静止画 6 枚 | `distribution/spikes/evidence/real-client/20261213-184347-slot-1-p30892-ashvald-boss` | **PASS (`EXIT 0`)** | 35.46s | 静止画 6/6 (`03`: `p=0.37 trailQuadCount=29`) | `verified=True` (`gateEnabled=True`, `configureAccepted=True`, `legacyFailOpen=False`) | 0 | 全 5 ファイル完全一致 |

### Run #1 各ステップ実測
- `01-hunt-gui-5bosses.png`: 5 ボス石造ロビー GUI、アシュヴァルド選択確認
- `02-ashvald-phase1-front.png`: `hp=10000/10000 phase=1 motion=0 (MOTION_IDLE) dist=7.6 relAngle=24.0`
- `03-ashvald-cleave-aoe.png`: `motion=2 progress=0.37 trailQuadCount=30 zone=CONE(size=8.5, secondary=110.0, elapsedTicks=4/7)`
- `04-ashvald-phase2-molten.png`: `hp=3840/10000 phase=2 molten=true motion=6 progress=0.61 dist=8.4 relAngle=20.0`
- `05-ashvald-closeup-detail.png`: `hp=3840/10000 phase=2 molten=true motion=0 dist=3.5 targetY=+3.25 relAngle=14.0`
- `06-ashvald-back-cape.png`: `hp=3840/10000 phase=2 molten=true motion=0 dist=6.6 angle=152.0 targetY=+2.35`
- `01-ashvald-walk-drag.webp`: `frames=50 observedWalkDrag=true moved=5.42m maxSpeed=0.094` (`1.83MB`)
- `02-ashvald-cleave-lunge.webp`: `frames=52 motionId=3 (DRAG_LUNGE) maxTrailQuads=38 sawBurst=true sawZone=true` (`2.30MB`)
- `03-ashvald-phase2-ignite.webp`: `frames=55 phase=2 sawIgnite=true sawMolten=true sawBurst=true` (`2.21MB`)
- `04-ashvald-parry-stagger.webp`: `frames=55 sawKneel=true sawFlinch=true stance=0.0..120.0` (`2.30MB`)
- `cleanup_hunt_stop`: `/hunt stop` 後のボス・床 AoE 完全消去確認

## 4. 最終実機ビジュアル＆アニメーション目視監査（`gemini-4-neon` R5 FINAL）

証拠ファイル保存先: [`docs/audits/2026-12-13-B-209-v3-evidence-shots/`](./2026-12-13-B-209-v3-evidence-shots/)

### 4.1 静止画 6 枚（平均 **9.17 / 10**, **GO**, P0: 0 / P1: 0 / P2: 2）

| # | ファイル | 採点 | 判定 | 目視監査サマリー |
|---|---|---:|---|---|
| 01 | [`01-hunt-gui-5bosses.png`](./2026-12-13-B-209-v3-evidence-shots/01-hunt-gui-5bosses.png) | **9.2 / 10** | **GO** | 5 ボス選択グリッド・アシュヴァルド固有アイコン・技ガイド・操作ボタンすべて鮮明、文字切れ・崩れなし。 |
| 02 | [`02-ashvald-phase1-front.png`](./2026-12-13-B-209-v3-evidence-shots/02-ashvald-phase1-front.png) | **9.3 / 10** | **GO** | 黒鉄甲冑・金属リム光・9 尖塔王冠・深紅バイザー・無遮蔽の胸炉心＆爪ケージ・4.8m 大剣シルエット・0% 体勢ゲージ・接地影すべて重厚。 |
| 03 | [`03-ashvald-cleave-aoe.png`](./2026-12-13-B-209-v3-evidence-shots/03-ashvald-cleave-aoe.png) | **8.6 / 10** | **GO** | 白熱〜橙の三日月斬撃リボンが床面上に明瞭に視認でき、220° 扇形 AoE を薙ぐ大剣先端へ途切れなく接続（浮遊板完全消滅）。 |
| 04 | [`04-ashvald-phase2-molten.png`](./2026-12-13-B-209-v3-evidence-shots/04-ashvald-phase2-molten.png) | **9.4 / 10** | **GO** | 赤黒く変貌した空・咆哮ポーズ・発火大剣・足元の溶鉄渦＆繊細亀裂・尖頭黒曜石シャード・全方位衝撃波・遅延ゲージ `-6,160` が完全調和。 |
| 05 | [`05-ashvald-closeup-detail.png`](./2026-12-13-B-209-v3-evidence-shots/05-ashvald-closeup-detail.png) | **9.3 / 10** | **GO** | 爆発残骸ゼロの極近接バスト。9 尖塔王冠・灼熱眼光・Voronoi 胸炉心＆爪ケージ・鎖留め具・3 層肩甲・発火大剣まで高密度。 |
| 06 | [`06-ashvald-back-cape.png`](./2026-12-13-B-209-v3-evidence-shots/06-ashvald-back-cape.png) | **9.2 / 10** | **GO** | 背面ボロマントが自然な重力ドレープで垂れ、深紅→炭化黒→赤熱ほつれ裾の質感・Z ファイトゼロ・足元亀裂デカールも好調和。 |

### 4.2 20fps Animated WebP 動画 4 本（平均 **9.15 / 10**, **GO**, P0: 0 / P1: 0 / P2: 5）

| # | ファイル | 採点 | 判定 | 目視監査サマリー |
|---|---|---:|---|---|
| 01 | [`01-ashvald-walk-drag.webp`](./2026-12-13-B-209-v3-evidence-shots/01-ashvald-walk-drag.webp) | **9.0 / 10** | **GO** | 暗夜空プリウォーム済み・F1 からミッドストライド開始、大剣引きずり火花＆重厚歩行→氷滑りなしの自然停止＆技接続。 |
| 02 | [`02-ashvald-cleave-lunge.webp`](./2026-12-13-B-209-v3-evidence-shots/02-ashvald-cleave-lunge.webp) | **9.3 / 10** | **GO** | 14m 直線予兆に沿う実移動低姿勢地引き突進→打ち上げ三日月リボン→尖頭黒曜石シャード飛散＆焦げ亀裂まで破綻なし。 |
| 03 | [`03-ashvald-phase2-ignite.webp`](./2026-12-13-B-209-v3-evidence-shots/03-ashvald-phase2-ignite.webp) | **9.2 / 10** | **GO** | 一人称炎オーバーレイ完全ゼロ。暗夜→真紅空の映画的遷移、垂直掲剣→胸張り咆哮→全方位衝撃波→溶鉄大剣点灯まで圧倒的。 |
| 04 | [`04-ashvald-parry-stagger.webp`](./2026-12-13-B-209-v3-evidence-shots/04-ashvald-parry-stagger.webp) | **9.1 / 10** | **GO** | 炎ゼロ・チャットエラーゼロ。体勢蓄積 120/120 到達と同時に白金黄金バースト＆`✦ 体勢崩し ― 致命の一撃 ✦` バナー点灯、遅延ゼロ即時片膝崩れ＆致命追撃。 |
