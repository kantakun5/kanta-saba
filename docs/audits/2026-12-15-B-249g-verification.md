# B-249g 検証記録 — 狩人主力戦闘 16/18 技 Mixamo プロモーキャプ全面移行

- **Date**: 2026-12-15
- **Branch**: `feat/b249g-mocap-hunter-full`
- **Plan**: [B-249g-MOCAP-HUNTER-FULL.md](../batches/B-249g-MOCAP-HUNTER-FULL.md)
- **Metrics**: [2026-12-15-B-249g-retarget-metrics.json](2026-12-15-B-249g-retarget-metrics.json)
- **Verdict**: **PASS（全ゲート・異種 4 体パトロール・実機 OpenGL・独立目視 Visual QA 合格）**

## 1. 移行スコープ & 非破壊

- **移行対象**: 狩人主力戦闘 **16 技** — `DIAMOND_SWORD` 5 技（`hunter_basic_1/2/3`, `heavy`, `heavy_combo`）＋`CROSSBOW` 11 技（`backstep`, `dash_attack`, `plunge`, `blast`, `mark`, `net`, `rain`, `rapid`, `trap`, `ult`, `ult_evolved`）× Client/Studio 2 ツリー＝ **32 JSON**。
- **据え置き**: `hunter_dodge` / `hunter_just_dodge`（回避 2 技、未変更）。
- **武器形状・免除**:
  - `DIAMOND_SWORD` は `+Z` 刃・`±Y` 幅 `0.13` の両刃剣。既存 `SWORD` と同じ `is_axe=False` の `+Y` エッジ整合ゲート `>=0.70` を厳格維持（実測 min `0.836`〜`0.9384`）。
  - `CROSSBOW` は `+Z` ストック＋`±X` 対称プロッド＋`+Z` ボルトで切断刃なし。MACE/STAFF と同様に edge dot 免除（`_is_crossbow`／`isCrossbow`／`edgeDotExempt`、テレメトリのみ）。`is_axe` は `("AXE","SCYTHE")` のみ不変。両武器とも片手プロファイルで grip/blade-line は免除（テレメトリのみ）。
- **プロファイル**: `one_hand_swing` 4（basic_1/3, heavy, heavy_combo（単窓 `(16,24)` のため combo 不使用））＋`one_hand_combo` 1（basic_2、2 窓 tip 谷 `0.5336`）＋`one_hand_dash` 1（dash_attack、root `0.3248m <= 0.85m`）＋`one_hand_jump_slam` 1（plunge、跳躍高 `0.3255m`／離陸前 `0.0005`／着地後 `0.0065`／minFootY `-0.0065`）＋`one_hand_cast` 8（backstep/blast/mark/net/rain/rapid/trap/ult）＋`one_hand_ult_combo` 1（ult_evolved、3 窓 tip 谷 `0.5736`）。
- **`one_hand_cast` 多窓 action 谷ゲート新設**: 2 窓以上の cast で per-window action 最大・windup < 最小窓ピーク・recovery `<= 1.5×` 最小窓ピーク・隣接窓間 action 谷 `<= 0.85×` 隣接最小ピークを検証し `actionValleysBetweenHitboxes` を記録。`hunter_rapid`（5 窓・谷比 `[0.5322, 0.4242, 0.8048, 0.3896]`）・`hunter_ult`（3 窓・谷比 `[0.7292, 0.754]`）で適用。既存 79 技の cast は全て実効 1 窓のため不活性（motion 出力・既存判定不変）。
- **`leftWeapon` オフハンド演舞保持**: 狩人の backup `leftWeapon` は手書きのオフハンド／投射演出（`net` 投網・`rain` ボルトの雨・`trap` 狩猟罠・`ult`／`ult_evolved` 百獣の斉射で `space="root"` の投射軌道＋多回転スピン＋スケール拡大、`basic_3`／`dash_attack`／`plunge` の回転等を含む）。spec フラグ `preserveLeftWeaponChoreography=true`（hunter 16 技のみ）で backup を dst 整数フレームへ Java `MotionTimeline.Easing.apply` と同一式の Easing でサンプリングし、`pos/rot/scale/space` を全保持（出力は密フレーム `ease="linear"`、3 桁丸め、scale は 1 から 0.002 超乖離時のみ、space は root のみ記載）。フラグ付きのみ `leftWeapon` を骨格連続性／SLERP 対象外とし、専用保持ゲート（全フレームで backup 期待値と `<=0.002`、有限値、フレーム整合、F0 主値 `<=180°`、終端レスト、space 厳密一致）を適用。全 16 技で最大差 `0.0015`、space 一致率 100%、root-space フレームは `net 12F / rain 26F / trap 12F / ult 57F / ult_evolved 63F`。既存 mage の `preserveLeftWeaponDetached` と共存。
- **非破壊確認**:
  - `.java` 変更 **0 件**、resourcepack 変更 0、`STATUS.md`/`NEXT-CONTEXT.md`/`pins.json` 非接触。
  - 既存 `B-249a`〜`B-249f` 79 技（158 JSON）は HEAD と **158/158 バイト完全一致**（差分ゼロ）。`hunter_dodge`/`hunter_just_dodge` も未変更。
  - 事前バックアップ `C:\Users\12100f\AppData\Local\Temp\opencode\b249g-mocap-hunter-backup\20261215-pre-mocap` 32/32 SHA-256 保全、非キーフレームメタデータ 16/16 完全一致、UTF-8 BOM なし、`__pycache__`/`*.pyc` 0 件。
  - `CombatSixJobsMotionsTest` カバレッジ: root-space 武器 **26 技**（`>=20`）／leftWeapon アニメーション **81 技**（`>=50`）。

## 2. ビルド・単体テスト・決定性

- **Blender 4.5.17 LTS CLI（`PYTHONDONTWRITEBYTECODE=1`）**: `hunter_full_manifest.json` を 2 回連続生成 → 全 16 技 PASS、32 JSON SHA-256 両回完全一致、Client/Studio 16/16 バイト完全一致。
- **主要実測**: 全 16 技で骨格 12 ボーンの純ヒンジ厳密、SLERP 乖離 最大 `4.031°`（`hunter_ult_evolved`）、武器前腕非干渉（hb 最大 `0.2469`／all 最大 `0.3310`）、接地誤差最大 `hunter_rapid 0.0149708m`（strict `<=0.015` 内、metrics 表示は `0.015`）、root radial 最大 `0.5485m`（dash `0.3248m`）。DIAMOND_SWORD エッジ min 5/5 `>=0.836`。
- **Gradle 単体テスト**: `./gradlew :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava` → **BUILD SUCCESSFUL**。

## 3. 異種混成・並列 4 体独立パトロール（全 4 体 PASS・全 `P0: 0 / P1: 0`）

- **Patrol-B249g-1（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 5`）— CROSSBOW/DIAMOND_SWORD 形状・免除、`one_hand_cast` 多窓谷（rapid 0.8048 / ult 0.754）、`preserveLeftWeaponChoreography` 配線・Easing 17 式 Java 一致・専用ゲート、manifest/計画書/metrics 整合・override 理由・rapid 接地境界。
- **Patrol-B249g-2（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 3`）— 独立 FK 全 16 技再計算。SLERP 最大 4.031°、接地 rapid `0.0149708 <= 0.015`、SWORD edge 0.836〜0.938、多窓谷、jump、`leftWeapon` 16 技 全フレーム保持（最大差 `0.00150`、space 100%、root フレーム一致）、非キーフレーム・パリティ・差別化。
- **Patrol-B249g-3（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 1`）— git 衛生（対象 36 パスのみ・`.java` 0・resourcepack 0・BOM 0・pycache 0）、バックアップ 32/32、既存 5 職 180 JSON 非破壊、隔離再実行での既存出力バイト一致、Gradle PASS、coverage 26/81、計画書 `IN_PROGRESS` 確認（P2: manifest の未採用 FBX 件数表記の軽微な数え違い）。
- **Patrol-B249g-4（`opencode-go/subq-savant-1.4-free#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 7`）— 異種モデル敵対的クロス監査。実 JDK で Java Easing enum を実行し Python 移植と 2040 点で差 0.0、実 Java `evaluateBoneTrack` と backup 16 トラック×1922 クエリで float32 完全一致（Python double 差最大 2.4e-4）、`leftWeapon` 全 16 技・全フレーム再計算一致、多窓谷・edge・接地・jump・独立 FK 検算一致（P2 は保持ゲート共有サンプラの将来回帰リスク、整数フレーム線形補間の高 fps 差、rapid 接地マージン、ボルト先端表記、未使用 recoveryRatioMax、NaN 入力、未採用 FBX 件数表記）。

## 4. 実機 OpenGL 検証 & 独立目視 Visual QA

- **実機 OpenGL（`slot-3`・`combat-b241`）**: **PASS**（`CLIENT exit=0`, `reportPass=True`, `libraryErrorCount=0`, `fuguErrors=0`, `serverErrorCount=0`, 全 12 ステップ PASS, `totalSkeletalApplies=280`, `screenshots=11`、`properties`/`ops` SHA-256 復元一致、`lease` 解放済）。`gui-client` 混雑時は調整台帳の待機キュー経由で `slot-3` を取得して実行（`slot-1` 不使用）。
  - Evidence: `distribution/spikes/evidence/real-client/20261215-150713-slot-3-p25116-combat-b241/`
- **独立目視 Visual QA（`gemini-4-neon-high`・Read-Only）**: `03-stance-assassin-aura-walk.png`, `07-warrior-signature-telegraph-hit-clean.png`, `08-warrior-vfx-full.png`, `11-phase-c-reticle-combo-hit.png` を目視検査 → **PASS（`P0: 0 / P1: 0 / P2: 0`）**（3D モデル・武器・VFX・HUD 破綻なし、全 108 モーション読込退行なし）。
  - 証跡: [2026-12-15-B-249g-evidence-shots](2026-12-15-B-249g-evidence-shots/)
- **シリーズ完結**: これで 6 職（戦士 15＋暗殺者 16＋ネクロマンサー 16＋聖職者 16＋魔道士 16＋狩人 16）＝ **計 95 技**の主力戦闘モーション Mixamo プロモーキャプ移行が完了。
