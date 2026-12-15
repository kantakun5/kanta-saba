# Batch B-249c: 暗殺者（アサシン）主力戦闘 16 技 Mixamo プロモーキャプ全面移行

- **Status**: `CLOSED`（2026-12-14 完了・[検証正本](../audits/2026-12-14-B-249c-verification.md)）
- **Date**: 2026-12-14
- **Branch / Worktree**: `feat/b249c-mocap-assassin-full` (`C:\fugu-wt\wt-b249c-mocap-assassin-full`)
- **Modules**: `distribution` (`distribution/combat-studio/mocap-retarget/`, `distribution/combat-studio/motions/assassin_*.json`), `fugu-companion-client` (`src/main/resources/fugu-companion/motions/assassin_*.json`)
  - Java ソース変更 **0 件**（稼働中レーンと完全非競合）。本番 `26.2 - コピー` / `pins.json` / `slot-1` 非接触。

## 1. ゴール / 非ゴール
- **ゴール**:
  - `B-249a` / `B-249b` の決定性 Blender 4.5.17 LTS CLI パイプライン（`retarget_player_mocap.py`）へ **片手短剣（`DAGGER`）向けプロファイル群**を追加し、暗殺者の主力戦闘 **16 / 18 技**を Mixamo プロモーキャプ（ローカル 34 FBX、特に片手アクション `Standing_Melee_Attack_*` 6 本＋跳躍・突進・全身モーション）へ全面移行する。
  - スキン・防具・マント・非キーフレームメタデータ（`trails`, `particles`, `hitboxes`, `camera`, `cutin`, `sounds`, `totalFrames`, `weapon` 等）を 100% 不変に保ち、Client / Studio バイト完全一致を維持する。
  - 既存の `B-249a`（5 技）・`B-249b`（10 技）の生成結果を 1 バイトも変化させない（完全非破壊）。
- **非ゴール**:
  - `assassin_dodge`（18F）・`assassin_just_dodge`（26F）の回避専用 2 技は即時応答性重視のため本バッチでは据え置き。
  - 他 4 職（狩人・魔道士・ネクロマンサー・聖職者）の展開は後続 `B-249d` 以降で段階実施。
  - Java 描画・ClientBot コードの改変は行わない。

## 2. ロックした判断・バックアップ
- **事前バックアップ**: `C:\Users\12100f\AppData\Local\Temp\opencode\b249c-mocap-assassin-backup\20261214-pre-mocap\`（対象 16 技 × 2 ツリー＝32 JSON・UTF-8 BOM なし `backup-manifest.json` に SHA-256 記録）。
- **非キーフレーム完全不変**: バックアップ JSON を不変ソースとして読み込み、`bones` / `keyFrames` 以外の全フィールドを 100% 保持する。
- **片手短剣（`DAGGER`）設計**:
  - 両手剣専用の両手握りゲート（`grip` / `bladeLine`）は片手プロファイルでは免除（テレメトリ記録のみ）とし、左手はバランス・補助動作として Mixamo の自然な全身連動を活かす。
  - 刃軸校正は `DAGGER` のジオメトリ（`SWORD` 系と同一の短剣刃軸、または `weapon` 定義準拠）で `blade·forearm` 非干渉を厳格維持する。
- **`B-249a` / `B-249b` 非破壊**: 既定引数（`warrior_pilot_manifest.json`）および `--manifest warrior_full_manifest.json` の再実行結果が HEAD とバイト完全一致することを確認する。

## 3. 対象 16 技とタイミング・プロファイル設計

| # | Clip ID | 技名 | 武器 | totalFrames | Hitbox 窓 | プロファイル | 主な候補 FBX 方針 |
|---|---|---|---|---|---|---|---|
| 1 | `assassin_basic_1` | 影刃・壱 | `DAGGER` | `22` | `8–12` | `one_hand_swing` | `Standing_Melee_Attack_Horizontal.fbx`（俊敏な右→左水平斬り） |
| 2 | `assassin_basic_2` | 影刃・弐 | `DAGGER` | `22` | `8–12` | `one_hand_swing` | `Standing_Melee_Attack_Horizontal.fbx` ミラー or `Downward`（切り返し差別化） |
| 3 | `assassin_basic_3` | 影刃・双連閃 | `DAGGER` | `30` | `10–14`, `16–21` | `one_hand_combo` | `Standing_Melee_Combo_Attack_Ver._1.fbx`（俊敏 2 連斬り） |
| 4 | `assassin_heavy` | 影縫い突進斬り | `DAGGER` | `32` | `12–19` | `one_hand_dash` | `Great_Sword_Slide_Attack.fbx` / `Standing_Melee_Attack_Downward.fbx`（前傾踏み込み一閃） |
| 5 | `assassin_heavy_combo` | 連携・瞬影背面斬 | `DAGGER` | `38` | `14–20`, `22–28` | `one_hand_combo` | `Standing_Melee_Combo_Attack_Ver._2.fbx`（回り込み 2 連斬り） |
| 6 | `assassin_dash_attack` | 瞬歩一閃 | `DAGGER` | `34` | `13–20` | `one_hand_dash` | `Great_Sword_Slide_Attack.fbx` / `Standing_Melee_Attack_360_Low.fbx`（低姿勢駆け抜け斬り） |
| 7 | `assassin_plunge` | 旋風双牙降下 | `DAGGER` | `44` | `19–26` | `one_hand_jump_slam` | `Great_Sword_Jump_Attack.fbx`（接地離陸→跳躍→高速降下斬り） |
| 8 | `assassin_cull` | 処刑の一閃 | `DAGGER` | `40` | `19–25` | `one_hand_swing` | `Standing_Melee_Attack_Downward.fbx` / `Heavy_Weapon_Swing.fbx`（深い溜め→必殺処刑斬り） |
| 9 | `assassin_flurry` | 千刃乱舞 | `DAGGER` | `46` | `9–16`, `19–26`, `29–34` | `one_hand_flurry` | `Standing_Melee_Combo_Attack_Ver._1/2.fbx`（3 段連続乱舞） |
| 10 | `assassin_shadow_step` | 影歩・背後襲撃 | `DAGGER` | `30` | `13–19` | `one_hand_dash` | `Standing_Melee_Attack_360_Low.fbx` / `Great_Sword_Slash_5.fbx`（素早い背後奇襲斬り） |
| 11 | `assassin_shuriken` | 影手裏剣 | `DAGGER` | `28` | `11–18` | `one_hand_throw` | `Standing_Melee_Attack_Horizontal/Downward.fbx`（スナップ投擲リリース） |
| 12 | `assassin_smoke` | 煙幕隠身 | `DAGGER` | `34` | `15–20` | `one_hand_utility` | `Great_Sword_Casting.fbx` / `Kneeling_Down.fbx` / `Roar.fbx`（煙幕投下・隠身構え） |
| 13 | `assassin_venom` | 猛毒の刃 | `DAGGER` | `32` | `13–19` | `one_hand_swing` | `Standing_Melee_Attack_360_High.fbx`（毒刃薙ぎ払い） |
| 14 | `assassin_detonate` | 毒刃起爆 | `DAGGER` | `38` | `17–24` | `one_hand_utility` | `Roar.fbx` / `Great_Sword_Casting.fbx`（印結び・起爆ポーズ） |
| 15 | `assassin_ult` | 無影・幻影斬 | `DAGGER` | `70` | `27–36`, `47–57` | `one_hand_ult_combo` | 長大溜め→幻影 2 連奥義（`Standing_Melee_Combo_Attack_Ver._2` / `360_High` 等） |
| 16 | `assassin_ult_evolved` | 絶影・百花繚乱斬 | `DAGGER` | `78` | `28–37`, `39–48`, `52–63` | `one_hand_ult_flurry` | 長大溜め→極大 3 連奥義（`Standing_Melee_Combo_Attack_Ver._1/2` 等） |

## 4. ハード検証ゲート（全 16 技・書込済みディスク JSON から再計算）
1. **ランタイム補間整合**: 全 13 ボーン・毎整数キー（`ease="linear"`）・0.5F 線形オイラー vs SLERP 乖離 **`<= 10.0°`**・`±180°` 不連続ゼロ・終端レストは SO(3) 角度 `< 0.01°`（線形オイラーの連続巻き `360°` は不連続防止のため許容）・F0 SO(3) 距離 `<= 115°`。
2. **接地・空間境界**:
   - 非跳躍 15 技: 全 0.5F で `footY` 接地誤差 **`[-0.015, +0.015]m`**、`hypot(root.x, root.z) <= 0.55m`（`one_hand_dash` 系は `<= 0.85m` まで厳密許可、eps なし）。
   - 跳躍技（`one_hand_jump_slam`: `assassin_plunge`）: (a) F0 および離陸前区間が接地 `[-0.015, +0.015]m`、(b) 実跳躍高 `maxFootY >= 0.15m`、(c) 着地後区間が接地 `[-0.015, +0.015]m`、(d) 全 0.5F で床貫通ゼロ（`minFootY >= -0.015m`）。
3. **刃・解剖学・多段ピーク同期**:
   - 肘・膝ヒンジ（コード上の安全帯と実出力の厳密値）: 検証ゲートは既存 `B-249a`/`B-249b` の安全帯として前腕 `rx_max <= 15°`・脛 `rx_min >= -10°` を必須とし（併せて前腕 `rx_min < -10°`・脛 `rx_max > 10°` の可動域も要求）、生成側のヒンジクランプ（前腕 `rx ∈ [-132°, 0°]`・脛 `rx ∈ [0°, 125°]`）により実出力は全 16 技で前腕 `rx <= 0°`・脛 `rx >= 0°` を厳密に達成する（純ヒンジ `|ry| <= 0.01°`・`|rz| <= 0.01°`、前腕・脛ともに厳密検証。メトリクスでも全 16 技 `forearmRxMax=0`・`shinRxMin=0`）。コード側の既存 `B-249a`/`B-249b` ゲート（前腕 `rx <= 15°` / 脛 `rx >= -10°` の安全帯）は変更しない。武器 `blade·forearm` 非干渉。
   - 片手短剣のため両手握り（`grip` / `bladeLine`）は全片手プロファイルで免除（テレメトリ記録のみ）。
   - 攻撃技は各判定窓内に切っ先速度ピークが存在し、多段技（2 段: `basic_3` / `heavy_combo` / `ult`、3 段: `flurry` / `ult_evolved`）は各判定窓すべてにピーク＋隣接窓間に速度谷が存在すること。
   - `one_hand_utility`（`assassin_smoke` / `assassin_detonate`）は非スイング／起爆・隠身技のため、武器切っ先速度比（windup/settle）・刃エッジ整合（edge dot）を免除（テレメトリ記録）し、代わりに全身／右手アクションピークが判定窓内・windup < hitbox・recovery <= 1.5×hitbox・接地・純ヒンジ・`blade·forearm` 非干渉・SLERP 乖離を厳格検証する。
   - `one_hand_throw`（`assassin_shuriken`）は投擲スナップ技のため、刃エッジ整合（edge dot）は免除（テレメトリ記録）し、判定窓内の切っ先／右手ピーク・windup/settle 比・接地・純ヒンジ・`blade·forearm` 非干渉・SLERP 乖離を厳格検証する。
4. **完全決定性＆非破壊**: Blender 4.5.17 CLI 2 回連続実行で全 16 技 SHA-256 完全一致・Client/Studio バイト一致・BOM なし・非キーフレーム 100% バックアップ一致・`__pycache__` 0 件・`B-249a`（5 技）および `B-249b`（10 技）とのバイト差分ゼロ。

## 5. 体制・完了条件
- **実装係**: `meta/muse-ember-1.1#max`（Wave 1: 片手短剣プロファイル対応＋34 FBX プローブ選定＋16 技生成＆ハードゲート検証＆非破壊確認＆Gradle テスト）
- **独立パトロール（新・異種混成 4 体並列）**:
  - `meta/muse-ember-1.1#max` × 3 体（(1) 数理・片手プロファイル・マニフェスト/計画書整合、(2) 全 16 技 0.5F 線形オイラー動態・多段ピーク・接地離陸、(3) git 衛生・バックアップ不変・Client/Studio 一致・`B-249a/b` 非破壊・契約）
  - `opencode-go/subq-savant-1.4-free#max` × 1 体（(4) 異種モデル独立クロス監査：ゲート抜け穴・片手/多段/投擲/隠身エッジケース・差別化・メトリクス独立検算）
  - 全 4 体 PASS（`P0: 0 / P1: 0`）。
- **実機確認＆目視 QA**: 空き検証スロット（`slot-2`/`slot-3`）で実機 OpenGL 確認（`combat-b241`：アサシン構え/歩行＋全 108 モーション読込 `libraryErrorCount=0`）＆独立目視 Visual QA PASS → `main` 統合。
