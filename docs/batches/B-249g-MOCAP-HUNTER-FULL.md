# Batch B-249g: 狩人（ハンター）主力戦闘 16/18 技 Mixamo プロモーキャプ全面移行

- **Status**: `CLOSED`（**PASS** — 2026-12-15 異種 4 体パトロール全 PASS・`slot-3` 実機 OpenGL `combat-b241` PASS・独立目視 Visual QA 4 枚 PASS、[検証記録](../audits/2026-12-15-B-249g-verification.md)）
- **Date**: 2026-12-15
- **Branch / Worktree**: `feat/b249g-mocap-hunter-full` (`C:\Users\12100f\.local\share\opencode\worktree\779a04\b249g-mocap-hunter-full`)
- **Modules**: `distribution` (`distribution/combat-studio/mocap-retarget/`, `distribution/combat-studio/motions/hunter_*.json`), `fugu-companion-client` (`src/main/resources/fugu-companion/motions/hunter_*.json`)
  - Java ソース変更 **0 件**（稼働中レーンと完全非競合）。本番 `26.2 - コピー` / `pins.json` / `slot-1` 非接触。

## 1. ゴール / 非ゴール
- **ゴール**:
  - `B-249a`〜`B-249f` の決定性 Blender 4.5.17 LTS CLI パイプライン（`retarget_player_mocap.py`）へ **十字弩（`CROSSBOW`・片手武器）向けの対称ボディ刃方向免除／DIAMOND_SWORD 片手エッジ検証／`one_hand_cast` 多窓アクション谷ゲート／狩人固有の `leftWeapon` オフハンド演舞保持** を追加し、狩人の主力戦闘 **16 / 18 技**を Mixamo プロモーキャプ（ローカル 34 FBX）へ全面移行する。
  - スキン・防具・マント・オフハンド・非キーフレームメタデータ（`trails`, `particles`, `hitboxes`, `camera`, `cutin`, `sounds`, `totalFrames`, `weapon` 等）を 100% 不変に保ち、Client / Studio バイト完全一致を維持する。
  - 既存 `B-249a`（5 技）・`B-249b`（10 技）・`B-249c`（16 技）・`B-249d`（16 技）・`B-249e`（16 技）・`B-249f`（16 技）の生成結果 **計 79 技（158 JSON）** を 1 バイトも変化させない（完全非破壊）。最後の 1 職のため、これで 6 職・計 95 技の主力戦闘モーション移行が完結する。
- **非ゴール**:
  - `hunter_dodge`（22F）・`hunter_just_dodge`（28F、ジャスト回避・極）の回避専用 2 技は即時応答性重視のため本バッチでは据え置き。
  - Java 描画・ClientBot コードの改変は行わない。

## 2. ロックした判断・バックアップ
- **事前バックアップ**: `C:\Users\12100f\AppData\Local\Temp\opencode\b249g-mocap-hunter-backup\20261215-pre-mocap\`（対象 16 技 × 2 ツリー＝32 JSON・UTF-8 BOM なし `backup-manifest.json` に SHA-256 記録）。
- **非キーフレーム完全不変**: バックアップ JSON を不変ソースとして読み込み、`bones` / `keyFrames` 以外の全フィールドを 100% 保持する。
- **武器形状・刃方向設計**:
  - **`DIAMOND_SWORD`（5 技）**: `viewer3d.js` `buildVoxelDiamondSword()` は `+Z` 刃、幅 `0.13` が `±Y` 方向の両刃剣（crossguard `±Y`）。既存 `SWORD` と同じく `is_axe=False`（刃方向 `+Y` エッジ整合ゲート `>=0.70` を厳格維持）。片手武器（右手に剣、左手は狩人のオフハンドブレード）として `one_hand_*` の両手グリップ／blade-line 免除を適用。
  - **`CROSSBOW`（11 技）**: `viewer3d.js` `buildVoxelCrossbow()` は `+Z` ストック（`z=0.16` 中心）、`±X` 対称のプロッド（`0.62` 幅 at `z=0.38`）、弦（`±X`）、装填ボルト（`+Z`、先端 `z=0.52`）。切断刃エッジを持たないため、MACE/STAFF と同様に **エッジ整合（`edge dot`）は免除しテレメトリ記録のみ**（`isCrossbow`／`edgeDotExempt` を metrics 記録、`is_axe` は `AXE`/`SCYTHE` のみ不変）。片手武器として両手グリップ／blade-line は免除。
  - **魔法/射撃キャストプロファイル**: 射撃・設置・補助技は `one_hand_cast`（hitbox 窓内で action score ピーク・windup < 窓最大・recovery <= 1.5×窓最大）、近接剣技は `one_hand_swing`／2 窓 `one_hand_combo`、突進は `one_hand_dash`、跳躍は必要なら `one_hand_jump_slam`、多段奥義は必要なら `one_hand_ult_combo` を用いる。
  - **多窓クリップの多段ゲート**: `hunter_basic_2`（2 窓）、`hunter_plunge`（2 窓）、`hunter_rapid`（5 窓）、`hunter_ult`（3 窓）、`hunter_ult_evolved`（3 窓）は **各 hitbox 窓に個別ピーク＋隣接窓間の谷 `<= 0.85`** を必須とする。`one_hand_cast` に 2 窓以上を割り当てる場合、既存 cast ゲートに加えて **action score の per-window ピーク／windup < 最小窓ピーク／recovery <= 1.5×最小窓ピーク／窓間 action 谷 <= 0.85（`actionValleysBetweenHitboxes` 記録）** を新設して厳格検証する（既存 79 技の cast は全て 1 窓なので既存出力・ゲート判定は不変）。tip-speed 系プロファイル（`one_hand_combo`／`one_hand_flurry`／`one_hand_ult_combo` 等）は既存の `tipSpeedValleysBetweenHitboxes` 谷 `<= 0.85` を適用する。
  - `hunter_heavy_combo` は hitbox 単窓 `(16, 24)` のため 2 窓以上を要求する `one_hand_combo` は使用しない（`one_hand_swing` または `one_hand_cast`）。
  - **`hunter_plunge`** は 2 窓 `(9–20, 22–29)`。`one_hand_jump_slam` を採用する場合は jump 接地離陸・実跳躍高 `>=0.15m`・床貫通なしを必須とし、cast/combo 系を採用する場合は 2 窓 multi-stage 谷ゲートを必須とする（どちらも計画書・manifest に明記）。
- **`leftWeapon`（狩人のオフハンド＝狩猟用ブレード）の authored 演舞保持**:
  - hunter backup の `leftWeapon` は全 16 技で手書きのオフハンド／投射演出トラック（`hunter_net`＝投網、`hunter_rain`＝ボルトの雨、`hunter_trap`＝狩猟罠、`hunter_ult`／`hunter_ult_evolved`＝百獣の斉射・王 で `space="root"` の投射体軌道＋多回転スピン＋スケール拡大を含む。他技も `basic_3`／`dash_attack`／`plunge` 等にオフハンド回転、残りは静止）。
  - **spec フラグ `preserveLeftWeaponChoreography=true`（hunter 16 技のみ）** を追加し、backup の `leftWeapon` を **dst frame 軸で各整数フレームに runtime の Easing（`MotionTimeline.Easing.apply` と同一式）でサンプリング**し、`pos` / `rot` / `scale` / `space` をすべて保持する（出力キーは `ease="linear"` の密フレーム。backup の 30fps 整数フレーム評価値と一致させ、フレーム間は線形補間）。`rot`/`scale` も保持するため、投網・矢雨・罠・奥義の投射体スピン／拡大／`space="root"` がそのまま残る。
  - これらは骨格モーションではなく **意図的な多回転 VFX 演舞（`hunter_ult_evolved` は Y 軸 3000° 超）** のため、フラグ付きクリップに限り `leftWeapon` を骨格連続性（max euler step `<=55°`）および線形 vs SLERP 乖離 `<=10°` の対象外とし、代わりに **専用保持ゲート**（全フレームで backup の runtime Easing 評価値と `pos/rot/scale/space` が丸め範囲で一致、有限値、F0 主値 `<=180°`、終端レスト、フレーム整合）を厳格検証する。他 12 ボーンの厳格ゲートは不変。
  - 既存 mage の `preserveLeftWeaponDetached`（pos/space のみ保持、`_is_staff` 用）は不変のまま共存させる。他 79 技には両フラグとも不活性で、motion 出力はバイト不変。
- **`B-249a/b/c/d/e/f` 非破壊**: 既存 6 マニフェスト（計 79 技）の再実行結果が HEAD とバイト完全一致することを確認する。

## 3. 対象 16 技とタイミング・プロファイル設計

| # | Clip ID | 技名 | 武器 | totalFrames | Hitbox 窓 | プロファイル（採用） | 採用 FBX（実測確定） |
|---|---|---|---|---|---|---|---|
| 1 | `hunter_basic_1` | 疾風斬り・初段（通常1） | `DIAMOND_SWORD` | `26` | `10–14` | `one_hand_swing` | `Great_Sword_Slash_2` src16–30（tip peak @12.5、edge min 0.8568） |
| 2 | `hunter_basic_2` | 疾風斬り・二段（通常2） | `DIAMOND_SWORD` | `28` | `7–9`, `14–17`（2 窓） | `one_hand_combo` | `Two_Hand_Sword_Combo` src28–79 第2–3カット（per-hit [1.62, 1.0655]、tip 谷 max 0.5336、edge min 0.836） |
| 3 | `hunter_basic_3` | 疾風斬り・終段（通常3） | `DIAMOND_SWORD` | `34` | `14–21` | `one_hand_swing`（anatomical） | `Standing_Melee_Attack_Downward` src13–33（tip peak @17.5、edge min 0.9371） |
| 4 | `hunter_heavy` | 黄金貫通突き（重撃） | `DIAMOND_SWORD` | `42` | `18–25` | `one_hand_swing` | `Great_Sword_Slash_2` src28–50（tip peak @20.5、edge min 0.8517） |
| 5 | `hunter_heavy_combo` | 連携貫通重撃（連携重撃） | `DIAMOND_SWORD` | `42` | `16–24`（単窓） | `one_hand_swing` | `Great_Sword_Slash_2` src16–30 慢速ワープ（tip peak @23.5、edge min 0.9384、`one_hand_combo` 不使用） |
| 6 | `hunter_backstep` | バックステップ（スキル：バックステップ） | `CROSSBOW` | `28` | `12–20` | `one_hand_cast` | `Great_Sword_Slash_5` src6–25（action peak @12.5） |
| 7 | `hunter_dash_attack` | 疾風スライディング剛射 | `CROSSBOW` | `36` | `12–19` | `one_hand_dash`（mirror=true、root 0.3248m <= 0.85m） | `Great_Sword_Slash_5` src6–25（tip peak @14.5） |
| 8 | `hunter_plunge` | 空襲矢雨降下 | `CROSSBOW` | `44` | `9–20`, `22–29`（2 窓） | `one_hand_jump_slam`（jump ゲート採用） | `Great_Sword_Jump_Attack` src15–40（apex src24–25、slam src32 を第1窓へ圧縮、maxFootY 0.3255m） |
| 9 | `hunter_blast` | 炸裂矢（スキル：炸裂矢） | `CROSSBOW` | `38` | `18–27` | `one_hand_cast` | `Great_Sword_Slash_5` src6–25 伸張ワープ（action peak @20.5） |
| 10 | `hunter_mark` | 狩人の印（スキル：狩人の印） | `CROSSBOW` | `28` | `10–18` | `one_hand_cast` | `Great_Sword_Slash_2` src28–50（action peak @15.5、`tipZMeanMin=-0.35`） |
| 11 | `hunter_net` | 投網（スキル：投網） | `CROSSBOW` | `32` | `14–22` | `one_hand_cast`（anatomical） | `Standing_Melee_Combo_Attack_Ver._2` src19–39（action peak @18.5、`leftWeapon` root 12F 保持） |
| 12 | `hunter_rain` | ボルトの雨（スキル：ボルトの雨） | `CROSSBOW` | `40` | `20–34` | `one_hand_cast` | `Great_Sword_Slash_4` src10–33 第1スピン（action peak @26.5、`leftWeapon` root 26F 保持） |
| 13 | `hunter_rapid` | 連弩五連射（ラピッド） | `CROSSBOW` | `44` | `6–9`, `12–15`, `18–21`, `24–27`, `31–36`（5 窓） | `one_hand_cast`（5 窓 action 谷ゲート採用） | `Great_Sword_Slide_Attack` src1–65（per-window action [0.4878, 0.428, 0.8793, 0.8864, 0.4435]、谷比 max 0.8048） |
| 14 | `hunter_trap` | 狩猟罠（スキル：罠） | `CROSSBOW` | `30` | `14–22` | `one_hand_cast` | `Mutant_Roaring` src42–56 第2バースト（action peak @15.5、`leftWeapon` root 12F 保持） |
| 15 | `hunter_ult` | 百獣の斉射（必殺） | `CROSSBOW` | `72` | `28–35`, `38–44`, `47–56`（3 窓） | `one_hand_cast`（3 窓 action 谷ゲート採用） | `Two_Hand_Sword_Combo` src6–79（per-window action [0.4119, 0.7598, 0.5508]、谷比 [0.7292, 0.754]、`leftWeapon` root 57F 保持） |
| 16 | `hunter_ult_evolved` | 百獣の王（進化必殺） | `CROSSBOW` | `78` | `28–36`, `39–47`, `50–60`（3 窓） | `one_hand_ult_combo`（tip 谷） | `Great_Sword_Slash_4` src10–85（per-hit [1.4759, 0.9623, 0.3984]、tip 谷 max 0.5736、`leftWeapon` root 63F 保持） |

> 実測確定（実装係・最終メトリクス `docs/audits/2026-12-15-B-249g-retarget-metrics.json` と整合）。不採用候補と理由（`Standing_Melee_Attack_Horizontal` の tip peak 前倒し／wrist behind torso、`Great_Sword_Casting` の回復 action スパイクとガードブレンド起因の action peak 外逸、`Roar` 第1バーストの回復 action 超過、`Two_Hand_Sword_Combo` flurry 化の limb step 124°、`Slash_5` combo 化の第2 tip peak 弱さ、等）は `hunter_full_manifest.json` の `fbxVarietyInspection` に記載。`hunter_plunge` は jump ゲート採用（§2 の jump 採用時条項どおり multi-window tip 谷の代替）、`hunter_ult` は tip 谷（ult_combo）で settle 1.175x／weapon step 66° に詰まったため cast 多窓 action 谷へ切替えて通過（谷比 [0.7292, 0.754]）。

## 4. ハード検証ゲート（全 16 技・書込済みディスク JSON から再計算）
1. **ランタイム補間整合**: 全 13 ボーン・毎整数キー（`ease="linear"`）・0.5F 線形オイラー vs SLERP 乖離 **`<= 10.0°`**・`±180°` 不連続ゼロ・終端レストは SO(3) 角度 `< 0.01°`・F0 SO(3) 距離 `<= 115°`（`leftWeapon` は `preserveLeftWeaponChoreography` の専用保持ゲートに従う）。
2. **接地・空間境界**:
   - 非跳躍 15 技: 全 0.5F で `footY` 接地誤差 **`[-0.015, +0.015]m`**、`hypot(root.x, root.z) <= 0.55m`（`one_hand_dash` は `<= 0.85m` まで厳密許可）。
   - 跳躍採用時（`one_hand_jump_slam`）: 離陸前・着地後接地 `[-0.015, +0.015]m`、実跳躍高 `maxFootY >= 0.15m`、全 0.5F 床貫通なし（`minFootY >= -0.015m`）。
3. **武器・解剖学・多段ピーク・キャスト同期・leftWeapon 保持**:
   - 肘・膝ヒンジ: コードゲート安全帯＋生成クランプ（前腕 `[-132°, 0°]`・脛 `[0°, 125°]`）により実出力は全 16 技で厳密 `rx <= 0°` / `rx >= 0°`（純ヒンジ `|ry| <= 0.01°`・`|rz| <= 0.01°`）。武器 `blade·forearm` 非干渉。
   - 片手武器のため両手グリップ／blade-line は免除（テレメトリ記録のみ）。DIAMOND_SWORD（5 技）は刃エッジ整合 `edge dot >= 0.70` を厳格検証。CROSSBOW（11 技）は対称プロッドでエッジ免除（テレメトリ記録のみ、`isCrossbow`／`edgeDotExempt`）。
   - 攻撃プロファイル（swing/combo/dash/jump/ult）は切っ先速度の各判定窓内ピーク・windup/settle 比・手首 Z 床・切っ先世界 Z、多窓技は窓間 tip 谷 `<=0.85` を厳格検証。
   - `one_hand_cast` 採用技は action score が各判定窓内でピーク・windup < 最小窓ピーク・recovery <= 1.5×窓ピーク、多窓技は窓間 action 谷 `<=0.85`（`actionValleysBetweenHitboxes` 記録）、接地・純ヒンジ・武器前腕非干渉・SLERP 乖離を厳格検証。
   - **`leftWeapon` 保持ゲート**: `preserveLeftWeaponChoreography=true` の全技で、各整数フレームの `pos/rot/scale/space` が backup の runtime Easing（`MotionTimeline.Easing.apply` 同一式）評価値と丸め範囲（`<=0.002`、scale 省略時の既定値差を含む実測最大 0.0015）で一致し、有限値・密フレーム整合・F0 主値 `<=180°`・終端レスト `[0,0,0]` を厳格検証。フラグ付きクリップの `leftWeapon` のみ骨格連続性／SLERP ゲートを専用保持ゲートへ置換する。
4. **完全決定性＆非破壊**: Blender 4.5.17 CLI 2 回連続実行で全 16 技 SHA-256 完全一致・Client/Studio バイト一致・BOM なし・非キーフレーム 100% バックアップ一致・`__pycache__` 0 件・`B-249a`〜`B-249f` 計 79 技（158 JSON）とのバイト差分ゼロ。

## 5. 体制・完了条件
- **実装係**: `meta/muse-ember-1.1#max`（Wave 1: CROSSBOW 片手対称刃免除＋`one_hand_cast` 多窓 action 谷ゲート＋`leftWeapon` 演舞保持＋16 技生成＆ハードゲート検証＆79 技非破壊確認＆Gradle テスト）
- **独立パトロール（異種混成 4 体並列）**:
  - `meta/muse-ember-1.1#max` × 3 体（(1) 数理・CROSSBOW/DIAMOND_SWORD プロファイル・多窓谷・`leftWeapon` 保持・マニフェスト/計画書整合、(2) 全 16 技 0.5F 線形オイラー動態・多段ピーク・jump 接地離陸・leftWeapon 保持検算、(3) git 衛生・バックアップ 32 JSON・Client/Studio 一致・`B-249a`〜`f` 158 JSON 非破壊・契約・テストカバレッジ）
  - `opencode-go/subq-savant-1.4-free#max` × 1 体（(4) 異種モデル独立クロス監査：武器形状・片手ゲート・多窓 action 谷・`leftWeapon` 保持の抜け穴・差別化・メトリクス独立検算）
  - 全 4 体 PASS（`P0: 0 / P1: 0`）をもって完了条件とする。
- **実機確認＆目視 QA**: 空き検証スロット（`slot-3` 優先）で実機 OpenGL 確認（`combat-b241`：全 108 モーション読込 `libraryErrorCount=0`）＆独立目視 Visual QA PASS → `main` 統合。

## 6. 実装時検証結果（2026-12-15・実装係自己検証まで。Status は `IN_PROGRESS` のまま）
- **16/16 PASS**: Blender 4.5.17 CLI で `hunter_full_manifest.json` 全 16 技がハードゲート（接地・純ヒンジ・SLERP・SWORD エッジ厳格／CROSSBOW 免除・片手免除・多窓谷・cast action・`leftWeapon` 保持・武器前腕非干渉・root cap・jump 接地離陸）を PASS（`docs/audits/2026-12-15-B-249g-retarget-metrics.json`、audit `pass=true`）。主要実測: DIAMOND_SWORD edge min 0.836–0.9384（全て >=0.70）、rapid action 谷比 max 0.8048、ult action 谷比 [0.7292, 0.754]、ult_evolved tip 谷 max 0.5736、plunge jump maxFootY 0.3255m / pre 0.0005m / post 0.0065m / minFootY -0.0065m、全技 grounded 誤差 <=0.015m、SLERP 乖離 <=4.031°、`leftWeapon` 保持最大差 0.0015（root-space: net 12F / rain 26F / trap 12F / ult 57F / ult_evolved 63F）。
- **決定性**: 同一マニフェスト 2 回連続実行で hunter 36 ファイル（16 技×2 ツリー + dodge 据置 2×2）SHA-256 完全一致、Client/Studio 16/16 バイト一致、BOM なし、非キーフレーム 100% バックアップ一致、`__pycache__`/`*.pyc` 0 件。
- **既存 79 技非破壊**: 既存 6 マニフェスト（`warrior_pilot` / `warrior_full` / `assassin_full` / `necromancer_full` / `priest_full` / `mage_full`）を各自の不変バックアップで再実行し、全 79 技（158 JSON）が HEAD とバイト完全一致（SHA-256 比較で差分ゼロ）。B-249a/c の元バックアップ JSON は B-249e 作成の非破壊コピー（`b249e-nondestr-a-backup` 5 件 / `b249e-nondestr-c-backup` 16 件、サイズが当時の `backup-manifest.json` と一致）を使用。
- **Gradle**: `:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava` **BUILD SUCCESSFUL**（`CombatSixJobsMotionsTest` 含む。全 108 モーション中 root-space `leftWeapon` 26 技 >=20、leftWeapon アニメーション 81 技 >=50 を独立集計でも確認）。
- **git 衛生**: 内容差分は `retarget_player_mocap.py`・hunter 32 JSON・`hunter_full_manifest.json`・metrics・本計画書のみ（`git diff --name-only` 33 件。既存モーション再書込み分は stat/EOL のみで内容差分なし・SHA 一致）。resourcepack zip・Java ソース・`STATUS.md`/`NEXT-CONTEXT.md` は不変。未了: 独立パトロール 4 体・実機確認・目視 QA（指揮官担当）。
