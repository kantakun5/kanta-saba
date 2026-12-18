# B-249d 検証記録 — ネクロマンサー主力戦闘 16/18 技 Mixamo プロモーキャプ全面移行

- **Date**: 2026-12-15
- **Branch**: `feat/b249d-mocap-necromancer-full`
- **Plan**: [B-249d-MOCAP-NECROMANCER-FULL.md](../batches/B-249d-MOCAP-NECROMANCER-FULL.md)
- **Metrics**: [2026-12-15-B-249d-retarget-metrics.json](2026-12-15-B-249d-retarget-metrics.json)
- **Verdict**: **PASS（全ゲート・異種 4 体パトロール・実機 OpenGL・独立目視 Visual QA 合格）**

## 1. 移行スコープ & 非破壊

- **移行対象**: ネクロマンサー主力戦闘 **16 技**（`necromancer_basic_1/2/3`, `heavy`, `heavy_combo`, `dash_attack`, `plunge`, `frost_scythe`, `drain`, `curse`, `bone_prison`, `corpse_burst`, `summon`, `wraith_armor`, `ult`, `ult_evolved`）× Client/Studio 2 ツリー＝ **32 JSON**。
- **据え置き**: `necromancer_dodge` / `necromancer_just_dodge`（回避 2 技、未変更）。
- **大鎌 `-Y` 刃対応**: `viewer3d.js` `buildVoxelReaperScythe()` 実測（柄 `+Z: -0.45〜+0.93 / hub +0.95`、刃箱中心 `y=-0.12〜-0.58 / 実体 -0.02〜-0.63`）に基づき、`retarget_player_mocap.py` の `AXE` `-Y` 刃経路を `weapon in ("AXE", "SCYTHE")` へ拡張。
- **新プロファイル & 汎用ゲート**: `scythe_cast` / `scythe_buff`（`actionWindow` 対応）、および `ult_combo`（2 窓以上）の窓間速度谷ゲート（`<= 0.85`）＆ `tipSpeedValleysBetweenHitboxes` メトリクス記録を追加。
- **非破壊確認**:
  - `.java` 変更 **0 件**。
  - 既存 `B-249a/b/c` 31 技（62 JSON）は Blender 再生成・`git hash-object` ともに HEAD blob と **62/62 バイト完全一致**（既存 `warrior_ult_evolved` も多段谷ゲート `0.645 <= 0.85` で通過）。
  - 事前バックアップ `C:\Users\12100f\AppData\Local\Temp\opencode\b249d-mocap-necromancer-backup\20261215-pre-mocap` 32/32 SHA-256 保全、非キーフレームメタデータ 32/32 完全一致、UTF-8 BOM なし、`__pycache__`/`*.pyc` 0 件。

## 2. ビルド・単体テスト・決定性

- **Blender 4.5.17 LTS CLI（`PYTHONDONTWRITEBYTECODE=1`）**: `necromancer_full_manifest.json` を 2 回連続生成 → 全 16 技 PASS、32 JSON SHA-256 両回完全一致、Client/Studio 16/16 バイト完全一致。
- **Gradle 単体テスト**: `./gradlew :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava` → **BUILD SUCCESSFUL**。

## 3. 異種混成・並列 4 体独立パトロール

- **Round 1**: Patrol-2 / Patrol-3 が PASS（P0=0）。Patrol-1 と Patrol-4（SubQ Savant 1.4）が共通 P1（`ult_combo` 3 技の窓間谷ゲート＆メトリクス未記録）と P2（`wraith_armor` recovery > window・計画書大鎌実寸表記）を検出。
- **Wave 2 是正**: `_is_multi_stage` に `ult_combo`（2 窓以上）を追加し 3 技の谷メトリクスを記録（`heavy_combo=0.3423`, `ult=0.0815`, `ult_evolved=0.5567`）、`wraith_armor` を `recStartOffset=-4` で recovery `0.2107 < window 0.2495` へ改善、計画書実寸＆根拠を正確化。
- **Round 2（全 4 体 PASS・全 `P0: 0 / P1: 0`）**:
  - **Patrol-B249d-R2-1（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 0`）— `ult_combo` 谷ゲート・計画書・manifest 整合・非破壊。
  - **Patrol-B249d-R2-2（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 1`）— 0.5F 線形オイラー FK 独立再計算（SLERP 最大 `2.3995°`・純ヒンジ `0.0000°`・`-Y` 刃 `edge dot >= 0.7557`・`wraith_armor` `recovery < window`）。
  - **Patrol-B249d-R2-3（`meta/muse-ember-1.1#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 0`）— git 隔離衛生・バックアップ 32/32・Client/Studio 16/16・`B-249a/b/c` 62/62 一致。
  - **Patrol-B249d-R2-4（`opencode-go/subq-savant-1.4-free#max`）**: **PASS**（`P0: 0 / P1: 0 / P2: 1`）— 異種モデル敵対的クロス監査（全 16 技 FK 再計算・大鎌 `-Y` 刃・`ult_combo` 谷・`wraith_armor`/`curse` 独立検算）。

## 4. 実機 OpenGL 検証 & 独立目視 Visual QA

- **実機 OpenGL（`slot-2`・`combat-b241`）**: **PASS**（`CLIENT exit=0`, `reportPass=True`, `libraryErrorCount=0`, `fuguErrors=0`, `serverErrorCount=0`, `totalSkeletalApplies=278`, `screenshots=11`、`properties`/`ops` SHA-256 復元一致、`lease` 解放済）。
  - Evidence: `distribution/spikes/evidence/real-client/20261215-023843-slot-2-p13176-combat-b241/`
- **独立目視 Visual QA（`gemini-4-neon-high`・Read-Only）**: 代表 4 枚（`03-stance-assassin-aura-walk.png`, `07-warrior-signature-telegraph-hit-clean.png`, `08-warrior-vfx-full.png`, `11-phase-c-reticle-combo-hit.png`）を目視検査 → **PASS（`P0: 0 / P1: 0 / P2: 0`）**（3D モデル・VFX・HUD 破綻なし、全 108 モーション読込退行なし）。
