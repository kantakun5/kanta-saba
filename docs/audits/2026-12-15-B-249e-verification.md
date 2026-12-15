# B-249e 検証記録 — 聖職者主力戦闘 16/18 技 Mixamo プロモーキャプ全面移行

- **Date**: 2026-12-15
- **Branch**: `feat/b249e-mocap-priest-full`
- **Plan**: [B-249e-MOCAP-PRIEST-FULL.md](../batches/B-249e-MOCAP-PRIEST-FULL.md)
- **Metrics**: [2026-12-15-B-249e-retarget-metrics.json](2026-12-15-B-249e-retarget-metrics.json)
- **Verdict**: **PASS（全ゲート・異種 4 体パトロール・実機 OpenGL・独立目視 Visual QA 合格）**

## 1. 移行スコープ & 非破壊

- **移行対象**: 聖職者主力戦闘 **16 技**（`priest_basic_1/2/3`, `heavy`, `heavy_combo`, `dash_attack`, `plunge`, `lance`, `purify`, `smite`, `ult`, `ult_evolved`, `aegis`, `blessing`, `bloom`, `heal`）× Client/Studio 2 ツリー＝ **32 JSON**。
- **据え置き**: `priest_dodge` / `priest_just_dodge`（回避 2 技、未変更）。
- **聖槌 `MACE` 対応**: `viewer3d.js` `buildVoxelHolyMace()` 実測（柄 `+Z: 0.12` 中心、頭部箱 `z=0.60` `0.18×0.18×0.30`、フランジ `±X/±Y` `±0.14`、先端 `z=0.80`、単一刃エッジなし）に基づき、`retarget_player_mocap.py` に `MACE` 専用の edge dot 免除（`_is_mace`／`isMace`／テレメトリ記録）を追加。片手武器として両手グリップ／blade-line は既存 `one_hand_*` 免除を適用（テレメトリのみ）。
- **新プロファイル & `actionWindow`**: `one_hand_cast` / `one_hand_buff` を追加（`scythe_cast` / `scythe_buff` と同じ action score ゲートを共有）。非 hitbox 4 技（`aegis` `[14,28]`, `blessing` `[16,30]`, `bloom` `[16,28]`, `heal` `[13,26]`）は明示 `actionWindow` でピーク・windup・recovery を厳格検証。`priest_ult` のみ `recoveryRatioMax=0.78`（settle 比 `0.7599` > 既定 `0.68`、`B-249d` `necromancer_heavy_combo` と同一先例・windup `0.3068`／谷比 `0.3926` は別途厳格）。`priest_bloom` は windup `0.1291` < window max `0.1336`（約 4% マージンで strict `<` 通過）。
- **非破壊確認**:
  - `.java` 変更 **0 件**。
  - 既存 `B-249a/b/c/d` 47 技（94 JSON）は再実行・`git hash-object` ともに HEAD blob と **94/94 バイト完全一致**（差分ゼロ）。
  - 事前バックアップ `C:\Users\12100f\AppData\Local\Temp\opencode\b249e-mocap-priest-backup\20261215-pre-mocap` 32/32 SHA-256 保全、非キーフレームメタデータ 32/32 完全一致、UTF-8 BOM なし、`__pycache__`/`*.pyc` 0 件。

## 2. ビルド・単体テスト・決定性

- **Blender 4.5.17 LTS CLI（`PYTHONDONTWRITEBYTECODE=1`）**: `priest_full_manifest.json` を 2 回連続生成 → 全 16 技 PASS、32 JSON SHA-256 両回完全一致、Client/Studio 16/16 バイト完全一致。
- **主要実測**: 全 16 技で純ヒンジ厳密（前腕 `rx_max=0` / 脛 `rx_min=0`）、武器前腕非干渉、接地誤差最大 `0.0135m`、SLERP 乖離（Blender 実測）最大 `2.972°`（独立 double 再計算では最大 `0.34°`）、root cap 最大 `0.5485m`（dash は `0.3257m <= 0.85m`）。`priest_plunge` 跳躍高 `0.3229m`（離陸前 `0.0093`／着地後 `0.0037`／`minFootY -0.0037`）。多段谷は `heavy_combo 0.2232` / `ult 0.3926` / `ult_evolved 0.2218`（全 `<= 0.85`）。
- **Gradle 単体テスト**: `./gradlew :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava` → **BUILD SUCCESSFUL**。

## 3. 異種混成・並列 4 体独立パトロール（全 4 体 PASS・全 `P0: 0 / P1: 0`）

- **Patrol-B249e-1（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 3`）— MACE 形状と edge 免除、`one_hand_cast`/`one_hand_buff`/`actionWindow` 配線・抜け穴、manifest/計画書/metrics 三者整合、ハードゲート担保。
- **Patrol-B249e-2（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 1`）— 全 16 技を独立 FK で再計算。接地・root・純ヒンジ・SLERP・多段谷・jump 離着陸・`overheadSlam`・action score 4 技・blade-forearm・非キーフレーム・SHA が一致（P2: Blender float32 slerp 非正規化による metrics SLERP の保守的過大値、真値でも最大 2.972° でゲート影響なし）。
- **Patrol-B249e-3（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 1`）— git 衛生（対象 36 パスのみ・BOM 0・pycache 0）、バックアップ 32/32、Client/Studio 16/16、既存 47 技 94 JSON 差分ゼロ、`.java` 0、再実行による既存出力バイト不変を確認（P2: 既存クリップ再実行 metrics に `isMace:false` キーが増えるのみ・motion 出力影響なし）。
- **Patrol-B249e-4（`opencode-go/subq-savant-1.4-free#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 2`）— 異種モデル敵対的クロス監査。全 16 技の純 Python FK 独立検算、MACE ゲート免除の妥当性、`is_axe` 非混入、プロファイル誤免除なし、`priest_ult`／`priest_bloom`／`priest_basic_1` の判断整合、差別化（11 FBX・16 技すべて異なる warp）を確認。

## 4. 実機 OpenGL 検証 & 独立目視 Visual QA

- **実機 OpenGL（`slot-3`・`combat-b241`）**: **PASS**（`CLIENT exit=0`, `reportPass=True`, `libraryErrorCount=0`, `fuguErrors=0`, `serverErrorCount=0`, 全 12 ステップ PASS, `totalSkeletalApplies=280`, `screenshots=11`、`properties`/`ops` SHA-256 復元一致、`lease` 解放済）。
  - Evidence: `distribution/spikes/evidence/real-client/20261215-124812-slot-3-p4852-combat-b241/`
  - 補足: 検証時、`slot-2` は他レーンが 12:34 に投入した作業中サーバー JAR 群で本バッチ無関係の `FuguDiscordHub` INFO 例外 3 件が発生し、`slot-3` は旧 12/13 サーバー JAR で `warrior_clean_wait` が失敗した。そこで現行 `main` 相当ビルドを `slot-3` へ再ステージ（`stage-prod-26.2.ps1` preflight PASS）してクリーンな PASS を取得した（`slot-2` の他レーン成果物は非変更）。
- **独立目視 Visual QA（`gemini-4-neon-high`・Read-Only）**: 代表 4 枚（`07-warrior-signature-telegraph-hit-clean.png`, `08-warrior-vfx-full.png`, `10-priest-signature-heal.png`, `11-phase-c-reticle-combo-hit.png`）を目視検査 → **PASS（`P0: 0 / P1: 0 / P2: 0`）**（3D モデル・聖槌／盾・VFX・回復ポップアップ・HUD 破綻なし、全 108 モーション読込退行なし）。
  - 証跡: [2026-12-15-B-249e-evidence-shots](2026-12-15-B-249e-evidence-shots/)
