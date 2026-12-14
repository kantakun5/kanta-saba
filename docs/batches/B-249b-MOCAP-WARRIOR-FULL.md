# Batch B-249b: 戦士残り主力戦闘 10 技 Mixamo プロモーキャプ全面移行

- **Status**: `CLOSED`（2026-12-14 完了 — Blender 4.5.17 決定性生成・Gradle 全テスト・独立 3 体パトロール Round 2 全 `0/0/0` PASS・`slot-2` 実機 OpenGL `combat-b241` PASS・独立目視 Visual QA PASS。[検証書](../audits/2026-12-14-B-249b-verification.md)）
- **Date**: 2026-12-14
- **Branch / Worktree**: `feat/b249b-mocap-warrior-full` (`C:\fugu-wt\wt-b249b-mocap-warrior-full`)
- **Modules**: `distribution` (`distribution/combat-studio/mocap-retarget/`, `distribution/combat-studio/motions/warrior_*.json`), `fugu-companion-client` (`src/main/resources/fugu-companion/motions/warrior_*.json`)
  - Java ソース変更 **0 件**（稼働中レーンと完全非競合）。本番 `26.2 - コピー` / `pins.json` / `slot-1` 非接触。

## 1. ゴール / 非ゴール
- **ゴール**:
  - `B-249a` で実証した Blender 4.5.17 LTS CLI 決定性リターゲットパイプライン（`retarget_player_mocap.py`）をマルチマニフェスト対応（`--manifest` / `--backup-dir` / `--metrics-out`）へ拡張し、戦士の残り主力戦闘 10 技を Mixamo プロモーキャプ（ローカル 34 FBX）へ全面移行する。
  - これにより戦士の攻撃・スキル **15 / 18 技**（`B-249a` 5 技 ＋ `B-249b` 10 技）をプロモーキャプ化する。
  - スキン・防具・マント・非キーフレームメタデータ（`trails`, `particles`, `hitboxes`, `camera`, `cutin`, `sounds`, `totalFrames`, `weapon` 等）を 100% 不変に保ち、Client / Studio バイト完全一致を維持する。
- **非ゴール**:
  - `warrior_guard`, `warrior_dodge`, `warrior_just_dodge`（防御・回避専用 3 技）は即時応答性重視のため本バッチでは据え置き。
  - 他 5 職（暗殺者・狩人・魔道士・ネクロマンサー・聖職者）の展開は後続 `B-249c` 以降で段階実施。
  - Java 描画・ClientBot コードの改変は行わない。

## 2. ロックした判断・バックアップ
- **事前バックアップ**: `C:\Users\12100f\AppData\Local\Temp\opencode\b249b-mocap-warrior-backup\20261214-pre-mocap\`（対象 10 技 × 2 ツリー＝20 JSON・UTF-8 BOM なし `backup-manifest.json` に SHA-256 記録）。
- **非キーフレーム完全不変**: バックアップ JSON を不変ソースとして読み込み、`bones` / `keyFrames` 以外の全フィールドを 100% 保持する。
- **`B-249a` 非破壊**: 既定引数（引数なし実行）は `warrior_pilot_manifest.json` 互換を維持し、`B-249a` 5 技 JSON へ回帰を出さない。

## 3. 対象 10 技とタイミング・プロファイル設計

| # | Clip ID | 技名 | 武器 | totalFrames | Hitbox (hitstop) | プロファイル | 主な候補 FBX 方針 |
|---|---|---|---|---|---|---|---|
| 1 | `warrior_heavy` | 剛剣・重斬り | `SWORD` | `38` | `17–23` (`hs=9`) | `swing` | `Heavy_Weapon_Swing.fbx` / `Great_Sword_Slash_2/3`（溜め→重厚振り抜き） |
| 2 | `warrior_slam` | 大地粉砕 | `AXE` | `48` | `25–33` (`hs=8`) | `jump_slam` | `Great_Sword_Jump_Attack.fbx` / 頭上叩きつけ（跳躍→接地叩きつけ） |
| 3 | `warrior_whirlwind` | 竜巻旋風 | `AXE` | `54` | `10–22` (`hs=4`), `24–40` (`hs=7`) | `spin` | `Great_Sword_High_Spin_Attack.fbx` / `Standing_Melee_Attack_360_High/Low`（連続回転薙ぎ） |
| 4 | `warrior_charge` | 突撃突破 | `SWORD` | `38` | `12–24` (`hs=7`) | `dash_strike` | `Great_Sword_Slide_Attack.fbx` / `Great_Sword_Run.fbx` 等（前傾踏み込み突撃） |
| 5 | `warrior_dash_attack` | 突進薙ぎ払い | `SWORD` | `36` | `13–20` (`hs=7`) | `dash_strike` | `Great_Sword_Slide_Attack.fbx` / `Great_Sword_Slash_5.fbx`（駆け抜け薙ぎ払い） |
| 6 | `warrior_plunge` | 兜割り | `SWORD` | `46` | `19–26` (`hs=9`) | `jump_slam` | `Great_Sword_Jump_Attack.fbx`（高所跳躍→急降下縦斬り） |
| 7 | `warrior_warcry` | 覇者の咆哮 | `AXE` | `44` | `16–26` (`hs=5`) | `warcry` | `Great_Sword_Power_Up.fbx` / `Roar.fbx` / `Mutant_Roaring.fbx`（全身咆哮＋武器掲げ） |
| 8 | `warrior_counter` | 破砕のカウンター | `SWORD` | `40` | `22–28` (`hs=8`) | `counter` | `Great_Sword_Impact_2.fbx` または防御受け→鋭い返し斬り |
| 9 | `warrior_ult` | 天覇・剛断 | `AXE` | `72` | `34–46` (`hs=10`) | `ult_heavy` | 長大溜め→極大一閃（`Great_Sword_Power_Up` / `Heavy_Weapon_Swing` / `Jump_Attack` / `Slash` 最適選定） |
| 10 | `warrior_ult_evolved` | 終焉・紅蓮天覇斬 | `AXE` | `80` | `35–44` (`hs=8`), `49–60` (`hs=10`) | `ult_combo` | 極大 2 連撃奥義（`Two_Hand_Sword_Combo` / `Great_Sword_High_Spin_Attack`＋叩きつけ等） |

## 4. ハード検証ゲート（全 10 技・書込済みディスク JSON から再計算）
1. **ランタイム補間整合**: 全 13 ボーン・毎整数キー（`ease="linear"`）・0.5F 線形オイラー vs SLERP 乖離 **`<= 10.0°`**・`±180°` 不連続ゼロ・終端レストは SO(3) 角度 0°（線形オイラーの連続巻き `360°` は不連続防止のため許容）・F0 SO(3) 距離 `<= 115°`。
2. **接地・空間境界**:
   - 通常/回転/咆哮/カウンター系: 全 0.5F で `footY` 接地誤差 **`[-0.015, +0.015]m`**、`hypot(root.x, root.z) <= 0.55m`（突進系は `<= 0.85m` まで許可、Java 上限 `3.2m` 内）。
   - 跳躍系（`jump_slam`）: (a) F0（および離陸前区間）が接地 `[-0.015, +0.015]m`、(b) 実跳躍高 `maxFootY >= 0.15m`、(c) 着地後区間が接地 `[-0.015, +0.015]m`、(d) 全 0.5F で床貫通ゼロ（`minFootY >= -0.015m`）。
3. **刃・解剖学**: 肘 `rx <= 0°`・膝 `rx >= 0°`（純ヒンジ `|ry|=|rz|=0`、前腕・脛ともに厳密検証）、武器 `blade·forearm` 非干渉、攻撃技は判定窓内に切っ先速度ピーク＆刃エッジ整合。`warcry` は咆哮ポーズ主体の非スイング技であるため、武器切っ先速度比（windup/settle）・刃エッジ整合（edge dot）・grip/bladeLine は免除し（grip/bladeLine はテレメトリのみ）、代わりに咆哮ポーズピーク（`16–26F` 内）・windup<hitbox・recovery<=1.5×・接地・純ヒンジ・blade·forearm 非干渉・SLERP 乖離を厳格検証する。
4. **完全決定性＆整合**: Blender 4.5.17 CLI 2 回連続実行で全 10 技 SHA-256 完全一致・Client/Studio バイト一致・BOM なし・非キーフレーム 100% バックアップ一致・`__pycache__` 0 件。

## 5. 体制・完了条件
- **実装係**: `meta/muse-ember-1.1#max`（Wave 1: 汎用マルチマニフェスト対応＋10 技生成＆数値検証＆Gradle テスト）
- **独立パトロール**: `meta/muse-ember-1.1#max` × **並列 3 体**（数理/プロファイルゲート、0.5F 線形オイラー動態 10 技、git 衛生/バックアップ/ディスク検証）全 3 体 PASS（`P0=0 / P1=0`）
- **実機確認＆目視 QA**: 空き検証スロット（`slot-2`/`slot-3`）で実機 OpenGL 確認＆KantaLab/3D プレビュー等を含む視覚監査 PASS → `main` 統合。
