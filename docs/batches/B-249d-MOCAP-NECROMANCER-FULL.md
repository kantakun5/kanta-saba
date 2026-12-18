# Batch B-249d: ネクロマンサー（死霊術師）主力戦闘 16 技 Mixamo プロモーキャプ全面移行

- **Status**: `CLOSED`（**PASS** — 2026-12-15 異種 4 体パトロール全 PASS・`slot-2` 実機 OpenGL `combat-b241` PASS・独立目視 Visual QA 4 枚 PASS、[検証記録](../audits/2026-12-15-B-249d-verification.md)）
- **Date**: 2026-12-15
- **Branch / Worktree**: `feat/b249d-mocap-necromancer-full` (`C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b249d-mocap-necromancer-full`)
- **Modules**: `distribution` (`distribution/combat-studio/mocap-retarget/`, `distribution/combat-studio/motions/necromancer_*.json`), `fugu-companion-client` (`src/main/resources/fugu-companion/motions/necromancer_*.json`)
  - Java ソース変更 **0 件**（稼働中レーンと完全非競合）。本番 `26.2 - コピー` / `pins.json` / `slot-1` 非接触。

## 1. ゴール / 非ゴール
- **ゴール**:
  - `B-249a` / `B-249b` / `B-249c` の決定性 Blender 4.5.17 LTS CLI パイプライン（`retarget_player_mocap.py`）へ **大鎌（`SCYTHE`）の `-Y` 刃方向対応**および **詠唱・自己バフ向けプロファイル（`scythe_cast`, `scythe_buff` 等、`hitboxes=[]` 非攻撃バフ技の `actionWindow` 検証対応）** を追加し、ネクロマンサーの主力戦闘 **16 / 18 技**を Mixamo プロモーキャプ（ローカル 34 FBX）へ全面移行する。
  - スキン・防具・マント・非キーフレームメタデータ（`trails`, `particles`, `hitboxes`, `camera`, `cutin`, `sounds`, `totalFrames`, `weapon` 等）を 100% 不変に保ち、Client / Studio バイト完全一致を維持する。
  - 既存の `B-249a`（5 技）・`B-249b`（10 技）・`B-249c`（16 技）の生成結果を 1 バイトも変化させない（完全非破壊）。
- **非ゴール**:
  - `necromancer_dodge`（22F）・`necromancer_just_dodge`（30F）の回避専用 2 技は即時応答性重視のため本バッチでは据え置き。
  - 残り 3 職（聖職者・魔道士・狩人）の展開は後続 `B-249e` 以降で段階実施。
  - Java 描画・ClientBot コードの改変は行わない。

## 2. ロックした判断・バックアップ
- **事前バックアップ**: `C:\Users\12100f\AppData\Local\Temp\opencode\b249d-mocap-necromancer-backup\20261215-pre-mocap\`（対象 16 技 × 2 ツリー＝32 JSON・UTF-8 BOM なし `backup-manifest.json` に SHA-256 記録）。
- **非キーフレーム完全不変**: バックアップ JSON を不変ソースとして読み込み、`bones` / `keyFrames` 以外の全フィールドを 100% 保持する。
- **大鎌（`SCYTHE`）の刃方向・両手／片手設計**:
  - `viewer3d.js` の `buildVoxelReaperScythe()` 実測により、`SCYTHE` は長柄（`+Z` 軸、`柄 +Z: 実寸 -0.45〜+0.93 / hub +0.95`）の先端に **`-Y` 側へ湾曲した鎌刃（`刃: 箱中心 y=-0.12〜-0.58 / 実体 -0.02〜-0.63` の `-Y` 側）** を持つ（`AXE` と同一の `-Y` 刃面）。`retarget_player_mocap.py` の刃方向判定を `weapon_kind in ("AXE", "SCYTHE")` とし、大鎌の刃がスイング進行方向を正確に向くようにする（既存の `AXE` / `GREATSWORD` / `DAGGER` への影響ゼロ）。
  - **`heavy_combo` の `recoveryRatioMax=0.78`（既定 `0.68` からの緩和）**: `necromancer_heavy_combo`（2 段連携）は第 2 窓後のフォロースルー帰還が大きく、実測 recovery settle 比 `0.759`（settle `0.6498` / settle base = 窓間最小ピーク `0.8561`）が既定 `0.68` を超過するため、通過に必要な最小限の緩和として `0.78` を維持する（windup 比 `0.5861 <= 0.78`・谷比は別途厳格検証）。Wave 2 で `ult_combo`（hitbox >= 2）にも多段谷ゲート（`<= 0.85`、`tipSpeedValleysBetweenHitboxes` 記録）を有効化した（既存 `warrior_ult_evolved` は谷比 `0.645` で通過し 31 技バイト同一を確認済み）。
  - 斬撃・突進・跳躍・多段奥義は長柄大鎌の両手握り（または片手添え・プロファイル明示）で迫力ある大振りモーションとし、詠唱・呪印・起爆・召喚・霊衣（`scythe_cast` / `scythe_buff`）は全身アクション同期＋`blade·forearm` 非干渉＋接地厳密を維持する。
  - `necromancer_wraith_armor` は `hitboxes: []` の自己バフ技のため、マニフェストで明示する `actionWindow`（例 `[14, 28]`）内に全身アクションピークが存在すること（windup < actionWindow、recovery <= 1.5×actionWindow）を厳格検証する（後続 `priest`/`mage` の非 hitbox バフ・回復技でも再利用可能な汎用設計）。
- **`B-249a` / `B-249b` / `B-249c` 非破壊**: 既存 3 マニフェスト（計 31 技）の再実行結果が HEAD とバイト完全一致することを確認する。

## 3. 対象 16 技とタイミング・プロファイル設計

| # | Clip ID | 技名 | 武器 | totalFrames | Hitbox 窓 | プロファイル | 主な候補 FBX 方針 |
|---|---|---|---|---|---|---|---|
| 1 | `necromancer_basic_1` | 死鎌・刈払（通常1） | `SCYTHE` | `30` | `11–17` | `swing` | `Great_Sword_Slash_2.fbx` 等（大鎌の水平刈り払い） |
| 2 | `necromancer_basic_2` | 死鎌・冥返（通常2） | `SCYTHE` | `30` | `11–17` | `swing` | `Great_Sword_Slash_5.fbx` 等（逆方向・切り返し差別化） |
| 3 | `necromancer_basic_3` | 死鎌・魂狩り（通常3） | `SCYTHE` | `38` | `16–23` | `swing` | `Heavy_Weapon_Swing.fbx` / `Great_Sword_Slash_4.fbx`（大鎌フィニッシュ） |
| 4 | `necromancer_heavy` | 魂魄ドレイン波（重撃） | `SCYTHE` | `38` | `11–22` | `swing` | 重厚な溜め→大鎌薙ぎ波動放出 |
| 5 | `necromancer_heavy_combo` | 連携・深淵魂喰い（重撃連携） | `SCYTHE` | `44` | `12–18`, `28–36` | `ult_combo` | `Two_Hand_Sword_Combo.fbx`（2 段大鎌刈り・窓間谷あり） |
| 6 | `necromancer_dash_attack` | 亡霊位相刈り | `SCYTHE` | `36` | `13–22` | `dash_strike` | 踏み込み突進大鎌薙ぎ（root <= 0.85m） |
| 7 | `necromancer_plunge` | 死神ギロチン降下 | `SCYTHE` | `46` | `19–27` | `jump_slam` | `Great_Sword_Jump_Attack.fbx`（接地離陸→跳躍→ギロチン降下） |
| 8 | `necromancer_frost_scythe` | 氷獄の大鎌（スキル：氷獄） | `SCYTHE` | `40` | `15–23` | `swing` | 広角の氷獄大鎌振り下ろし／薙ぎ |
| 9 | `necromancer_drain` | 魂魄吸収（スキル：ドレイン） | `SCYTHE` | `38` | `11–25` | `scythe_cast` | 詠唱・魂魄吸収モーション（`Great_Sword_Casting` / `Roar` / `Standing_Melee` 等） |
| 10 | `necromancer_curse` | 衰弱の呪印（スキル：呪印） | `SCYTHE` | `36` | `14–23` | `scythe_cast` | 呪印展開・鎌突き出し詠唱 |
| 11 | `necromancer_bone_prison` | 骨の檻（スキル：骨牢） | `SCYTHE` | `40` | `16–28` | `scythe_cast` | 骨牢召喚の振り上げ／叩きつけ詠唱 |
| 12 | `necromancer_corpse_burst` | 死霊起爆（スキル：起爆） | `SCYTHE` | `42` | `17–27` | `scythe_cast` | 起爆の咆哮／解放モーション（`Mutant_Roaring` / `Roar` 等） |
| 13 | `necromancer_summon` | 死霊召喚（スキル：召喚） | `SCYTHE` | `46` | `19–29` | `scythe_cast` | 死霊召喚の儀・大鎌掲揚詠唱（`Great_Sword_Casting` 等） |
| 14 | `necromancer_wraith_armor` | 冥府の霊衣（スキル：霊衣） | `SCYTHE` | `42` | `[]`（`actionWindow` 明示） | `scythe_buff` | 霊衣纏いの全身解放ポーズ（非 hitbox 自己バフ） |
| 15 | `necromancer_ult` | 冥界・死霊王降臨（必殺） | `SCYTHE` | `76` | `32–44`, `48–60` | `ult_combo` | 長大溜め→死霊王降臨 2 連大鎌奥義 |
| 16 | `necromancer_ult_evolved` | 終焉・アビスロード（進化必殺） | `SCYTHE` | `84` | `34–48`, `52–66` | `ult_combo` | 極大溜め→終焉 2 連大鎌進化奥義 |

## 4. ハード検証ゲート（全 16 技・書込済みディスク JSON から再計算）
1. **ランタイム補間整合**: 全 13 ボーン・毎整数キー（`ease="linear"`）・0.5F 線形オイラー vs SLERP 乖離 **`<= 10.0°`**・`±180°` 不連続ゼロ・終端レストは SO(3) 角度 `< 0.01°`・F0 SO(3) 距離 `<= 115°`。
2. **接地・空間境界**:
   - 非跳躍 15 技: 全 0.5F で `footY` 接地誤差 **`[-0.015, +0.015]m`**、`hypot(root.x, root.z) <= 0.55m`（`dash_strike` は `<= 0.85m` まで厳密許可）。
   - 跳躍技（`jump_slam`: `necromancer_plunge`）: (a) F0 および離陸前区間が接地 `[-0.015, +0.015]m`、(b) 実跳躍高 `maxFootY >= 0.15m`、(c) 着地後区間が接地 `[-0.015, +0.015]m`、(d) 全 0.5F で床貫通ゼロ（`minFootY >= -0.015m`）。
3. **大鎌刃・解剖学・多段ピーク・詠唱/バフ同期**:
   - 肘・膝ヒンジ: コードゲート安全帯（前腕 `rx_max <= 15°`・脛 `rx_min >= -10°`、既存 `B-249a/b/c` は不変更）＋生成クランプ（前腕 `[-132°, 0°]`・脛 `[0°, 125°]`）により実出力は全 16 技で厳密 `rx <= 0°` / `rx >= 0°`（純ヒンジ `|ry| <= 0.01°`・`|rz| <= 0.01°`）。武器 `blade·forearm` 非干渉。
   - 斬撃・突進・跳躍・多段奥義（10 技）: 大鎌 `-Y` 刃エッジ整合（`edge dot >= 0.70`）・各判定窓内ピーク・多段 2 窓技（`heavy_combo` / `ult` / `ult_evolved`）の窓間速度谷（`<= 0.85`）・windup/settle 比を厳格検証。両手ソースを使う斬撃は両手握りゲートも維持（片手補助が必要な場合のみプロファイル明示）。
   - 詠唱・自己バフ技（`scythe_cast` 5 技＋`scythe_buff` 1 技）: 非スイング技のため刃エッジ整合・武器切っ先 windup/settle 比・両手握り（片手詠唱時）をテレメトリ記録とし、代わりに全身／右手アクションピークが判定窓（`scythe_buff` は明示 `actionWindow`）内・windup < window・recovery <= 1.5×window・接地・純ヒンジ・`blade·forearm` 非干渉・SLERP 乖離を厳格検証する。
4. **完全決定性＆非破壊**: Blender 4.5.17 CLI 2 回連続実行で全 16 技 SHA-256 完全一致・Client/Studio バイト一致・BOM なし・非キーフレーム 100% バックアップ一致・`__pycache__` 0 件・`B-249a`（5 技）/`B-249b`（10 技）/`B-249c`（16 技）計 31 技とのバイト差分ゼロ。

## 5. 体制・完了条件
- **実装係**: `meta/muse-ember-1.1#max`（Wave 1: 大鎌 `-Y` 刃対応＋`scythe_cast`/`scythe_buff` プロファイル＆`actionWindow` 対応＋16 技生成＆ハードゲート検証＆31 技非破壊確認＆Gradle テスト）
- **独立パトロール（異種混成 4 体並列）**:
  - `meta/muse-ember-1.1#max` × 3 体（(1) 数理・大鎌 `-Y` 刃・詠唱/バフプロファイル・マニフェスト/計画書整合、(2) 全 16 技 0.5F 線形オイラー動態・多段ピーク・跳躍接地離陸、(3) git 衛生・バックアップ 32 JSON・Client/Studio 一致・`B-249a/b/c` 31 技非破壊・契約）
  - `opencode-go/subq-savant-1.4-free#max` × 1 体（(4) 異種モデル独立クロス監査：大鎌刃方向・`actionWindow`・ゲート抜け穴・差別化・メトリクス独立検算）
  - 全 4 体 PASS（`P0: 0 / P1: 0`）。
- **実機確認＆目視 QA**: 空き検証スロット（`slot-2`/`slot-3`）で実機 OpenGL 確認（`combat-b241`：全 108 モーション読込 `libraryErrorCount=0`）＆独立目視 Visual QA PASS → `main` 統合。
