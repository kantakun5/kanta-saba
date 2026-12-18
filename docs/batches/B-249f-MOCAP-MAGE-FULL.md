# Batch B-249f: 魔道士（メイジ）主力戦闘 16/18 技 Mixamo プロモーキャプ全面移行

- **Status**: `CLOSED`（**PASS** — 2026-12-15 Wave 2 是正後 異種 4 体パトロール Round 2 全 PASS・`slot-3` 実機 OpenGL `combat-b241` PASS・独立目視 Visual QA 4 枚 PASS、[検証記録](../audits/2026-12-15-B-249f-verification.md)）
- **Date**: 2026-12-15
- **Branch / Worktree**: `feat/b249f-mocap-mage-full` (`C:\Users\12100f\.local\share\opencode\worktree\779a04\b249f-mocap-mage-full`)
- **Modules**: `distribution` (`distribution/combat-studio/mocap-retarget/`, `distribution/combat-studio/motions/mage_*.json`), `fugu-companion-client` (`src/main/resources/fugu-companion/motions/mage_*.json`)
  - Java ソース変更 **0 件**（稼働中レーンと完全非競合）。本番 `26.2 - コピー` / `pins.json` / `slot-1` 非接触。

## 1. ゴール / 非ゴール
- **ゴール**:
  - `B-249a`〜`B-249e` の決定性 Blender 4.5.17 LTS CLI パイプライン（`retarget_player_mocap.py`）へ **魔杖（`STAFF`・片手武器）向けの対称ヘッド刃方向免除／片手キャスト・バフプロファイル（`one_hand_cast`／`one_hand_buff`）の実運用** を追加し、魔道士の主力戦闘 **16 / 18 技**を Mixamo プロモーキャプ（ローカル 34 FBX）へ全面移行する。
  - スキン・防具・マント・グリモワール／盾・非キーフレームメタデータ（`trails`, `particles`, `hitboxes`, `camera`, `cutin`, `sounds`, `totalFrames`, `weapon` 等）を 100% 不変に保ち、Client / Studio バイト完全一致を維持する。
  - 既存 `B-249a`（5 技）・`B-249b`（10 技）・`B-249c`（16 技）・`B-249d`（16 技）・`B-249e`（16 技）の生成結果 **計 63 技（126 JSON）** を 1 バイトも変化させない（完全非破壊）。
- **非ゴール**:
  - `mage_dodge`（22F）・`mage_just_dodge`（30F、蒼穹の位相避け）の回避専用 2 技は即時応答性重視のため本バッチでは据え置き。
  - 最後の 1 職（狩人）の展開は後続 `B-249g` で実施。
  - Java 描画・ClientBot コードの改変は行わない。

## 2. ロックした判断・バックアップ
- **事前バックアップ**: `C:\Users\12100f\AppData\Local\Temp\opencode\b249f-mocap-mage-backup\20261215-pre-mocap\`（対象 16 技 × 2 ツリー＝32 JSON・UTF-8 BOM なし `backup-manifest.json` に SHA-256 記録）。
- **非キーフレーム完全不変**: バックアップ JSON を不変ソースとして読み込み、`bones` / `keyFrames` 以外の全フィールドを 100% 保持する。
- **魔杖（`STAFF`）の形状・刃方向設計**:
  - `viewer3d.js` の `buildVoxelArcaneStaff()` 実測により、`STAFF` は `+Z` 軸の長柄（`z=+0.25` 中心、基部 `-0.38`、先端金具 `z=0.72`）に **±X/±Y 対称の 4 本クレードル＋中心結晶オーブ**（クレードル `±0.09` at `z=0.88`、オーブ `0.14×0.14×0.14` at `z=0.98`、先端 `z=1.08`）を持つ。単一の切断刃エッジを持たないため、**エッジ整合（`edge dot`）は免除しテレメトリ記録のみ**（`isStaff`／`edgeDotExempt` を metrics に記録、`is_axe` は `AXE`/`SCYTHE` のみで不変）。
  - **片手武器（右手に魔杖、左手はグリモワール／聖域シールド）**: 既存 `B-249c`/`B-249e` の片手プロファイル系（`one_hand_*`）を適用し、**両手グリップ／blade-line を免除（テレメトリ記録のみ）**とする。武器・前腕非干渉、手首 Z、切っ先世界 Z、接地、純ヒンジ、SLERP 乖離は厳格維持する。
  - **魔法キャスト／バフのプロファイル**: 近接的斬撃・突進・跳躍・多段奥義は既存の `one_hand_swing` / `one_hand_dash` / `one_hand_jump_slam` / `one_hand_ult_combo` を用いる。魔法発動系には既存 `one_hand_cast`（hitbox 窓内で action score ピーク・windup < 窓最大・recovery <= 1.5×窓最大）を実運用し、非 hitbox の `mage_blink` / `mage_sanctuary` は `one_hand_buff` ＋明示 `actionWindow` で検証する。既存プロファイルの意味・出力は不変に保つ。
  - `mage_heavy_combo` は **hitbox が 1 窓 `(21, 31)` のみ**のため、2 窓以上を要求する `one_hand_combo` は使用しない（`one_hand_swing` または `one_hand_cast` で単窓として検証）。
  - **非 hitbox 2 技の `actionWindow`**: `mage_blink`（転移 `[9, 17]`）・`mage_sanctuary`（結界 `[13, 26]`）は manifest で明示する `actionWindow` 内に全身／右手アクションピークが存在すること（windup < actionWindow max、recovery <= 1.5×actionWindow max）を厳格検証する（実測: blink action peak `@12.5`、sanctuary `@14.5`）。
  - **分離左手武器（グリモワール）の保持**: mage backup 16 技中 15 技の `leftWeapon` は `space="root"` 分離 keyframe（浮遊する魔導書の軌道）で、writer の既定出力（identity＋guard 減衰 rot・space なし）ではランタイム分離カバレッジ（`CombatSixJobsMotionsTest` の分離武器クリップ `>= 20`）が 26 → 11 へ低下しテストが失敗するため、**spec フラグ `preserveLeftWeaponDetached=true`（mage 16 技のみ）** で backup の `space="root"` pos/space を **dst frame 軸（`0..totalFrames`）でサンプルしてそのまま保持**する（backup key は clip/dst 軸にあり FBX source 軸ではないため warp は適用しない。整数key は exact pos/space をverbatim移行し F0/終端は backup の F0/最終 pos と一致、key 間は両端の space が一致する場合のみ線形補間し mixed-space 区間では root 化しない。rot/ease は writer 経路不変＝全 Python ゲート・全既存 spec 出力に影響なし。`mage_frost_nova` backup は通常装着のため no-op）。武器骨分離 keyframe（4 技の backup に存在）は従来どおり手装着モーキャプ杖へ置換する。
- **`B-249a/b/c/d/e` 非破壊**: 既存 5 マニフェスト（計 63 技）の再実行結果が HEAD とバイト完全一致することを確認する。

## 3. 対象 16 技とタイミング・プロファイル設計

| # | Clip ID | 技名 | 武器 | totalFrames | Hitbox 窓 | プロファイル（採用） | 採用 FBX（window） | 実測ピーク |
|---|---|---|---|---|---|---|---|---|
| 1 | `mage_basic_1` | 魔弾・初式 | `STAFF` | `28` | `10–17` | `one_hand_cast` | `Standing_Melee_Attack_Downward.fbx` (`13–33`, anatomical) | action `@12.5`（窓最大 `0.2655`／windup `0.2605`／recovery `0.2465`） |
| 2 | `mage_basic_2` | 魔弾・弐式 | `STAFF` | `28` | `10–18` | `one_hand_cast` | `Great_Sword_Slash_5.fbx` (`6–25`, 非ミラー) | action `@11.5`（`0.7575`／`0.3060`／`0.4974`） |
| 3 | `mage_basic_3` | 魔弾・三連星 | `STAFF` | `36` | `15–23` | `one_hand_cast` | `Standing_Melee_Combo_Attack_Ver._2.fbx` (`19–39`, anatomical) | action `@18.5`（`0.4897`／`0.3889`／`0.3193`） |
| 4 | `mage_heavy` | アルカナ貫通波 | `STAFF` | `38` | `17–25` | `one_hand_cast` | `Great_Sword_Slash_2.fbx` 第2振り (`28–50`) | action `@18.5`（`0.2939`／`0.2912`／`0.4327`） |
| 5 | `mage_heavy_combo` | 連携・元素収束砲 | `STAFF` | `44` | `21–31`（単窓） | `one_hand_cast` | `Great_Sword_Slash_2.fbx` 第2振り (`28–50`, 別 warp) | action `@27.5`（`0.2290`／`0.1729`／`0.3387`、`one_hand_combo` 不使用） |
| 6 | `mage_dash_attack` | 位相閃光スウィープ | `STAFF` | `36` | `13–21` | `one_hand_dash` | `Great_Sword_Slash_5.fbx` (`6–25`, 真ミラー) | tip `@15.5`、windup 比 `0.6156`、settle 比 `0.6088`、root `0.3257m <= 0.85m` |
| 7 | `mage_plunge` | 星墜メテオドロップ | `STAFF` | `44` | `19–27` | `one_hand_jump_slam` | `Great_Sword_Jump_Attack.fbx` (`15–40`) | tip `@21.5`、跳躍高 `0.3233m`（離陸前 `0.0096m`／着地後 `0.0037m`） |
| 8 | `mage_fireball` | 紅蓮火球 | `STAFF` | `36` | `17–25` | `one_hand_cast` | `Great_Sword_Casting.fbx` 第1バースト (`8–24`) | action `@20.5`（`0.2616`／`0.1761`／`0.1954`） |
| 9 | `mage_arcane_orb` | 魔力追尾弾 | `STAFF` | `38` | `18–28` | `one_hand_cast` | `Mutant_Roaring.fbx` 第2バースト (`42–56`) | action `@19.5`（`0.2012`／`0.1632`／`0.1861`） |
| 10 | `mage_chain_lightning` | 連鎖雷撃 | `STAFF` | `36` | `15–23` | `one_hand_cast` | `Great_Sword_Slash_4.fbx` spin1 (`10–33`) | action `@17.5`（`0.6430`／`0.3091`／`0.3739`） |
| 11 | `mage_frost_nova` | 氷結ノヴァ | `STAFF` | `42` | `18–27` | `one_hand_cast` | `Roar.fbx` 第1バースト (`18–40`) | action `@21.5`（`0.1698`／`0.1616`／`0.2424`） |
| 12 | `mage_gravity` | 重力崩壊 | `STAFF` | `48` | `25–35` | `one_hand_cast` | `Great_Sword_Slash_2.fbx` 第2振り (`28–50`, ストレッチ warp) | action `@30.5`（`0.2549`／`0.1670`／`0.3148`） |
| 13 | `mage_ult` | 星墜・メテオストーム | `STAFF` | `74` | `32–42`, `45–58` | `one_hand_ult_combo` | `Two_Hand_Sword_Combo.fbx` (`6–57`) | tip `@37.5`（各窓 `0.8463`／`0.6391`）、谷比 `0.4790`、settle 比 `0.5328` |
| 14 | `mage_ult_evolved` | 創世・星辰大崩壊 | `STAFF` | `82` | `34–46`, `48–64` | `one_hand_ult_combo` | `Great_Sword_Slash_4.fbx` (`10–62`) | tip `@38.5`（各窓 `0.7561`／`0.5484`）、谷比 `0.3631`、settle 比 `0.4047` |
| 15 | `mage_blink` | 空間転移 | `STAFF` | `26` | `[]`（`actionWindow [9, 17]`） | `one_hand_buff` | `Great_Sword_Slash_5.fbx` (`6–25`, 真ミラー warp) | action `@12.5`（窓最大 `0.7774`／windup `0.2805`／recovery `0.4064`） |
| 16 | `mage_sanctuary` | 聖域の結界 | `STAFF` | `46` | `[]`（`actionWindow [13, 26]`） | `one_hand_buff` | `Roar.fbx` 第2バースト (`42–56`) | action `@14.5`（`0.2308`／`0.1930`／`0.1760`） |

> 採用 FBX は全 34 種の Blender 実測プローブ（右手/左手速度・グリップ距離・足上昇・腰ドリフト・胴体ピッチ）後に確定した（採用 10 ソース／不採用 24 ソースの理由は `mage_full_manifest.json` の `fbxVarietyInspection` に記載）。主な不採用経緯: `Heavy_Weapon_Swing`（`heavy_combo` 試行で膝 front `0.10m`／bodyRz `42.9°`）、`Standing_Melee_Attack_360_Low`（`gravity` 試行で wristZ `-0.0444m`・tipZ 平均 `-0.58m`）、`Great_Sword_Slide_Attack`（`blink` 試行で action peak が窓外）、`Standing_Melee_Attack_Horizontal`（B-249e の wristZ/武器ステップ却下先例）。重複ソースは別 warp・別モード（cast/swing/buff・ミラー）で差別化した（`Great_Sword_Slash_5` ×3、`Great_Sword_Slash_2` ×3、`Great_Sword_Slash_4` ×2、`Roar` ×2 バースト）。override の全容は各 identity の `Overrides:` に列記し、metrics と一致する。

## 4. ハード検証ゲート（全 16 技・書込済みディスク JSON から再計算）
1. **ランタイム補間整合**: 全 13 ボーン・毎整数キー（`ease="linear"`）・0.5F 線形オイラー vs SLERP 乖離 **`<= 10.0°`**・`±180°` 不連続ゼロ・終端レストは SO(3) 角度 `< 0.01°`・F0 SO(3) 距離 `<= 115°`。
2. **接地・空間境界**:
   - 非跳躍 15 技: 全 0.5F で `footY` 接地誤差 **`[-0.015, +0.015]m`**、`hypot(root.x, root.z) <= 0.55m`（`one_hand_dash` は `<= 0.85m` まで厳密許可）。
   - 跳躍技（`one_hand_jump_slam`: `mage_plunge`）: (a) F0 および離陸前区間が接地 `[-0.015, +0.015]m`、(b) 実跳躍高 `maxFootY >= 0.15m`、(c) 着地後区間が接地 `[-0.015, +0.015]m`、(d) 全 0.5F で床貫通ゼロ（`minFootY >= -0.015m`）。
3. **魔杖・解剖学・多段ピーク・キャスト/バフ同期**:
   - 肘・膝ヒンジ: コードゲート安全帯＋生成クランプ（前腕 `[-132°, 0°]`・脛 `[0°, 125°]`）により実出力は全 16 技で厳密 `rx <= 0°` / `rx >= 0°`（純ヒンジ `|ry| <= 0.01°`・`|rz| <= 0.01°`）。武器 `blade·forearm` 非干渉。
   - 片手 STAFF のため両手グリップ／blade-line／エッジ整合は免除（テレメトリ記録のみ）。`one_hand_swing` / `one_hand_dash` / `one_hand_jump_slam` / `one_hand_ult_combo` の攻撃技は切っ先（`+Z`）速度の各判定窓内ピーク・windup/settle 比・手首 Z 床・切っ先世界 Z・多段 2 窓技（`ult` / `ult_evolved`）の窓間速度谷（`<= 0.85`、`tipSpeedValleysBetweenHitboxes` 記録）を厳格検証。
   - `one_hand_cast` 採用技は action score が hitbox 窓内でピーク・windup < 窓最大・recovery <= 1.5×窓最大、接地・純ヒンジ・武器前腕非干渉・SLERP 乖離を厳格検証（tip 速度はテレメトリ記録）。
   - 非 hitbox 2 技（`one_hand_buff`: `blink` / `sanctuary`）は明示 `actionWindow` 内に全身／右手アクションピーク、windup < window max、recovery <= 1.5×window max を厳格検証。
4. **完全決定性＆非破壊**: Blender 4.5.17 CLI 2 回連続実行で全 16 技 SHA-256 完全一致・Client/Studio バイト一致・BOM なし・非キーフレーム 100% バックアップ一致・`__pycache__` 0 件・`B-249a`（5 技）/`B-249b`（10 技）/`B-249c`（16 技）/`B-249d`（16 技）/`B-249e`（16 技）計 63 技（126 JSON）とのバイト差分ゼロ。

### 実測結果（Wave 1 実装・全 16 技 PASS）
- **決定性**: Blender 4.5.17 CLI 3 回連続（最終 manifest 確定後含む）で 32 JSON SHA-256 完全一致、Client/Studio 16/16 バイト一致、BOM なし、非キーフレーム 100% バックアップ一致、`__pycache__`/`*.pyc` 0 件、resourcepack zip 生成なし。
- **Wave 2 是正（leftWeapon サンプル軸）**: パトロール指摘により、backup `leftWeapon` のサンプル時刻を FBX source 軸（`src_series[df]`）から **dst frame 軸（`df`）** へ修正。Wave 2 再生成（2 回連続・SHA 一致）で独立検証: `mage_arcane_orb` の backup distinct pos 16 種がすべて出力に存在し exact key フレームは完全一致、全フレーム pos は backup 線形評価と最大誤差 `0.0005m` 以内、分離 15 技すべて F0/最終 pos が backup と一致、`mage_frost_nova` は Wave 1 出力とバイト同一（no-op）。
- **既存非破壊**: 既存 5 manifest 再実行（pilot=`b249e-nondestr-a-backup`、warrior=`b249b client-motions`、assassin=`b249e-nondestr-c-backup`、necromancer/priest=各 backup `client`）すべて PASS し、63 技（126 JSON）は HEAD blob と正規化バイト完全一致（差分ゼロ）。左手分離保持は spec フラグゲートのため他 spec では不在（priest 再実行でも一致を確認）。
- **主要実測**: SLERP 乖離最大 `2.754°`（`mage_basic_3`、gate `<=10°`）、全フレーム接地誤差最大 `0.0148m`（`mage_blink`、gate `<=0.015m`）、root 半径最大 `0.5484m`（dash は `0.3257m <= 0.85m`）。純ヒンジは全 16 技で厳密（前腕 `rx_max=0°`／脛 `rx_min=0°` 側）。多段谷比 `ult 0.4790`／`ult_evolved 0.3631`（gate `<=0.85`）。跳躍（plunge）跳躍高 `0.3233m`、離陸前 `0.0096m`／着地後 `0.0037m`／`minFootY -0.0037m`。
- **要注意マージン（厳格ゲート内・通過済み）**: cast windup 比が近い技 — `mage_heavy` windup `0.2912` < 窓最大 `0.2939`（約 1% マージン）、`mage_basic_1` `0.2605 < 0.2655`（約 2%）、`mage_frost_nova` `0.1616 < 0.1698`（約 5%）。いずれも strict `<` ゲートを満たすが、再生成時の warp/override 変更では再確認が必要。
- **Gradle**: `:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava` → BUILD SUCCESSFUL（907 tests・0 failures）。初回は分離左手武器の未保持により `CombatSixJobsMotionsTest`（分離武器 `>=20`、11 クリップ）が失敗し、上記 `preserveLeftWeaponDetached` で回復（26 クリップ）。

## 5. 体制・完了条件
- **実装係**: `meta/muse-ember-1.1#max`（Wave 1: STAFF 片手・対称刃免除＋`one_hand_cast`/`one_hand_buff` 実運用＋16 技生成＆ハードゲート検証＆63 技非破壊確認＆Gradle テスト）
- **独立パトロール（異種混成 4 体並列）**:
  - `meta/muse-ember-1.1#max` × 3 体（(1) 数理・STAFF/片手プロファイル・`actionWindow`・マニフェスト/計画書整合、(2) 全 16 技 0.5F 線形オイラー動態・多段ピーク・跳躍接地離陸、(3) git 衛生・バックアップ 32 JSON・Client/Studio 一致・`B-249a/b/c/d/e` 126 JSON 非破壊・契約）
  - `opencode-go/subq-savant-1.4-free#max` × 1 体（(4) 異種モデル独立クロス監査：STAFF 形状・片手ゲート・`one_hand_cast`/`actionWindow`・ゲート抜け穴・差別化・メトリクス独立検算）
  - 全 4 体 PASS（`P0: 0 / P1: 0`）をもって本バッチの完了条件とする（Wave 1 パトロールで検出された `leftWeapon` サンプル軸バグは Wave 2 で是正済み）。
- **実機確認＆目視 QA**: 空き検証スロット（`slot-3` 優先）で実機 OpenGL 確認（`combat-b241`：全 108 モーション読込 `libraryErrorCount=0`）＆独立目視 Visual QA PASS → `main` 統合。
