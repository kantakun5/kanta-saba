# B-249f 検証記録 — 魔道士主力戦闘 16/18 技 Mixamo プロモーキャプ全面移行

- **Date**: 2026-12-15
- **Branch**: `feat/b249f-mocap-mage-full`
- **Plan**: [B-249f-MOCAP-MAGE-FULL.md](../batches/B-249f-MOCAP-MAGE-FULL.md)
- **Metrics**: [2026-12-15-B-249f-retarget-metrics.json](2026-12-15-B-249f-retarget-metrics.json)
- **Verdict**: **PASS（全ゲート・異種 4 体パトロール Round 2・実機 OpenGL・独立目視 Visual QA 合格）**

## 1. 移行スコープ & 非破壊

- **移行対象**: 魔道士主力戦闘 **16 技**（`mage_basic_1/2/3`, `heavy`, `heavy_combo`, `dash_attack`, `plunge`, `fireball`, `arcane_orb`, `chain_lightning`, `frost_nova`, `gravity`, `ult`, `ult_evolved`, `blink`, `sanctuary`）× Client/Studio 2 ツリー＝ **32 JSON**。
- **据え置き**: `mage_dodge` / `mage_just_dodge`（回避 2 技、未変更）。
- **魔杖 `STAFF` 対応**: `viewer3d.js` `buildVoxelArcaneStaff()` 実測（+Z 柄 `z=0.25` 中心・基部 `-0.38`・collar `0.72`、`±X/±Y` クレードル `±0.09 at z=0.88`、中心結晶オーブ `0.14 at z=0.98`、先端 voxel 中心 `1.08`／実最大 `1.12`、単一刃エッジなし）に基づき、`retarget_player_mocap.py` に `STAFF` 専用 edge dot 免除（`_is_staff`／`isStaff`／`edgeDotExempt`、テレメトリ記録）を追加。`is_axe` は `("AXE","SCYTHE")` のみ不変。片手武器として両手グリップ／blade-line は `one_hand_*` 免除（テレメトリのみ）。
- **プロファイル構成**: `one_hand_cast` 10 技（`basic_1/2/3`, `heavy`, `heavy_combo`, `fireball`, `arcane_orb`, `chain_lightning`, `frost_nova`, `gravity`）＋`one_hand_buff` 2 技（`blink [9,17]`, `sanctuary [13,26]`、明示 `actionWindow`）＋`one_hand_swing` 0＋`one_hand_dash` 1（`dash_attack`）＋`one_hand_jump_slam` 1（`plunge`）＋`one_hand_ult_combo` 2（`ult`, `ult_evolved`）。`mage_heavy_combo` は hitbox 単窓 `(21,31)` のため `one_hand_combo` 不使用。
- **分離グリモワール保持**: mage backup は 15/16 技の `leftWeapon` が `space="root"` の浮遊軌道（`frost_nova` のみ通常装着）。spec フラグ `preserveLeftWeaponDetached=true`（mage のみ）で backup の `leftWeapon` pos/space を **dst frame 軸 `df`** で保持（整数 key は exact verbatim、補間は両端 space 一致時のみ、mixed-space は root 化しない）。rot/ease は writer 経路（guard-decay→rest、linear）。`CombatSixJobsMotionsTest` の detached カバレッジ `>=20` は **26 件**で充足。
- **非破壊確認**:
  - `.java` 変更 **0 件**、resourcepack 変更 0、`STATUS.md`/`NEXT-CONTEXT.md`/`pins.json` 非接触。
  - 既存 `B-249a/b/c/d/e` 63 技（126 JSON）は HEAD と **126/126 バイト完全一致**（差分ゼロ）。
  - 事前バックアップ `C:\Users\12100f\AppData\Local\Temp\opencode\b249f-mocap-mage-backup\20261215-pre-mocap` 32/32 SHA-256 保全、非キーフレームメタデータ 32/32 完全一致、UTF-8 BOM なし、`__pycache__`/`*.pyc` 0 件。

## 2. ビルド・単体テスト・決定性

- **Blender 4.5.17 LTS CLI（`PYTHONDONTWRITEBYTECODE=1`）**: `mage_full_manifest.json` を 2 回連続生成 → 全 16 技 PASS、32 JSON SHA-256 両回完全一致、Client/Studio 16/16 バイト完全一致。
- **主要実測**: 全 16 技で純ヒンジ厳密（前腕 `rx_max=0` / 脛 `rx_min=0`）、武器前腕非干渉（hb 最大 `0.261`、all 最大 `0.2998`）、接地誤差最大 `0.0148m`（`mage_blink`）、SLERP 乖離 最大 `2.754°`（`mage_basic_3`）、root radial 最大 `0.5484m`（dash `0.3257m <= 0.85m`）。`mage_plunge` 跳躍高 `0.3233m`（離陸前 `0.0096`／着地後 `0.0037`／`minFootY -0.0037`）。多段谷は `ult 0.479` / `ult_evolved 0.3631`（全 `<= 0.85`）。`blink` / `sanctuary` の actionWindow ピークは `@12.5` / `@14.5`。cast 薄マージンも strict `<` 通過（`heavy` windup `0.2912 < 0.2939`、`basic_1` `0.2605 < 0.2655`、`frost_nova` `0.1616 < 0.1698`）。
- **leftWeapon 修正（Wave 2）**: Round 1 パトロールで `src_series[df]`（FBX source 軸）サンプルによるバグを検出（`mage_arcane_orb` の軌道が 1 点固定・F0/終端が backup と最大 1.6m ずれ）。**dst frame 軸 `df` サンプル**へ修正し、分離 15 技すべて F0/最終 pos が backup と完全一致、全フレーム誤差 `<= 0.0005m`、`mage_arcane_orb` は backup の 16 distinct 軌道（18 key）を復元、`mage_frost_nova` は装着 no-op を確認。
- **Gradle 単体テスト**: `./gradlew :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava` → **BUILD SUCCESSFUL**（907 tests・0 failures、分離武器カバレッジ 26）。

## 3. 異種混成・並列 4 体独立パトロール

- **Round 1**: Patrol-1（P0: `leftWeapon` 時系列軸バグ、他 P2×3）と Patrol-4 SubQ（P1: 同 `leftWeapon` 軸バグ、他 P2×5）が FAIL。Patrol-2 / Patrol-3 は PASS（P0/P1=0）。
- **Wave 2 是正**: `preserveLeftWeaponDetached` を dst frame 軸 `df` サンプルへ修正（整数 key exact、uniform-space のみ補間、mixed-space は root 化しない。rot/ease は writer 経路）、計画書/manifest/metrics を実測に合わせ更新。
- **Round 2（全 4 体 PASS・全 `P0: 0 / P1: 0`）**:
  - **Patrol-B249f-R2-1（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 0`）— `leftWeapon` 修正・16 軌道復元・F0/終端一致・計画書/manifest/metrics 整合・非回帰。
  - **Patrol-B249f-R2-2（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 2`）— 独立 float64 FK 全 16 技再計算（leftWeapon 最大誤差 `0.0005m`、F0/終端差 0、全ゲート・action スコア・谷・jump・接地一致。P2 は Blender float32 SLERP の保守的過大値と 3 桁丸め差）。
  - **Patrol-B249f-R2-3（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 0`）— git 衛生（`.java` 0・resourcepack 0・BOM 0・pycache 0）、バックアップ 32/32、Client/Studio 16/16、既存 63 技 126 JSON 差分ゼロ、フラグは mage のみ、計画書 `IN_PROGRESS` 確認。
  - **Patrol-B249f-R2-4（`opencode-go/subq-savant-1.4-free#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 4`）— 異種モデル敵対的クロス監査。root-space 273/273 key verbatim 一致、全 backup mixed-space 0、arcane_orb 16 軌道復元、`frost_nova` no-op、STAFF/プロファイル/薄マージン/独立検算一致（P2 は SLERP 保守差・文書表現精度・mixed-space fallback・先端 voxel 実寸表記）。

## 4. 実機 OpenGL 検証 & 独立目視 Visual QA

- **実機 OpenGL（`slot-3`・`combat-b241`・Wave 2 修正後再実行）**: **PASS**（`CLIENT exit=0`, `reportPass=True`, `libraryErrorCount=0`, `fuguErrors=0`, `serverErrorCount=0`, 全 12 ステップ PASS, `totalSkeletalApplies=284`, `screenshots=11`、`properties`/`ops` SHA-256 復元一致、`lease` 解放済）。
  - Evidence: `distribution/spikes/evidence/real-client/20261215-134834-slot-3-p14892-combat-b241/`
- **独立目視 Visual QA（`gemini-4-neon-high`・Read-Only・差し替え後の最新 4 枚）**: `04-stance-mage-grimoire-spring.png`, `08-warrior-vfx-full.png`, `09-mage-signature-vfx-target.png`, `11-phase-c-reticle-combo-hit.png` を目視検査 → **PASS（`P0: 0 / P1: 0 / P2: 0`）**（3D モデル・魔杖／浮遊グリモワール位置・`mage_fireball` VFX・HUD 破綻なし、全 108 モーション読込退行なし）。
  - 証跡: [2026-12-15-B-249f-evidence-shots](2026-12-15-B-249f-evidence-shots/)
