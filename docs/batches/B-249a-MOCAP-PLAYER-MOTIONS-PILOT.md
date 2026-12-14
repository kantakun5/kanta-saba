# Batch B-249a（旧仮番 B-247）: Mixamo プロモーキャプ → Blender 4.5 CLI プレイヤー 13 ボーンモーション刷新パイロット（戦士 5 技）

- **Status**: `CLOSED`（2026-12-14 ユーザー比較承認・Round 4 並列 3 体パトロール全 PASS・`slot-2` 実機 OpenGL 撮影＆独立目視 Visual QA 全 PASS・`main` 統合済 → 後続 `B-249b` へ継続移行）
  - ※別レーンで `B-247-KANTALAB-COOKING-SHOWCASE` が先に `main` 統合されたため、番号衝突回避で正式バッチ番号を **`B-249a`** へ整理した（スクリプト内部ラベル・証跡ファイル名の一部は旧仮番 `b247` のまま保持）。
- **Date**: 2026-12-13 〜 2026-12-14
- **Verification Report**: [docs/audits/2026-12-13-B-249a-verification.md](../audits/2026-12-13-B-249a-verification.md)
- **Before / After Evidence**: [02-b247-before-vs-after-warrior-combo.webp](../audits/2026-12-13-B-249a-evidence-shots/02-b247-before-vs-after-warrior-combo.webp) / [01-b247-warrior-combo-mocap.webp](../audits/2026-12-13-B-249a-evidence-shots/01-b247-warrior-combo-mocap.webp)
- **Branch / Worktree**: `feat/b247-mocap-player-pilot` (`C:\fugu-wt\wt-b247-mocap-player-pilot`)
- **Modules**: `distribution` (`distribution/combat-studio/mocap-retarget/`, `distribution/combat-studio/motions/warrior_*.json`), `fugu-companion-client` (`src/main/resources/fugu-companion/motions/warrior_*.json`)
  - 稼働中レーン（`ses-b209-ashvald-v2` 等）が変更中の Java ソースには一切触れず、専用 worktree 内で Python パイプライン新設と戦士 5 技 JSON のみ対象とする。
  - 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー` / `pins.json`）・`main`・`slot-1`・ローカル MOD・KantaLab はユーザー比較承認まで非接触。

## 1. Goal（目的・到達目標）
B-209（アシュヴァルド V3/V3.1）で実証された **Blender 4.5.17 LTS Portable CLI ＋ Mixamo プロモーキャプ（FBX）＋ 数値自動検証パイプライン** を、プレイヤー戦闘モーションへパイロット展開する。

- **プレイヤーのスキン・防具・マント・持ちアイテムを 100% 不変**に保ったまま、既存の 13 ボーン JSON 形式（`root, head, body, rightArm, rightForearm, leftArm, leftForearm, rightLeg, rightShin, leftLeg, leftShin, weapon, leftWeapon`）へ Mixamo モーキャプをリターゲティングする。
- 既存の全メタデータ（`schemaVersion`, `id`, `name`, `job`, `fps=60`, `totalFrames`, `weapon`, `trails`, `particles`, `hitboxes`, `camera`, `cutin`, `sounds`）は完全保持し、ゲームバランス・判定フレーム・効果音タイミングを一切変えない。
- 戦士 5 技の Before（現行 B-241 手打ち）/ After（B-247 モーキャプ）を実機 OpenGL Animated WebP およびキーフレームで比較し、全 6 職展開または微調整・ロールバックをユーザーが判断できるようにする。

## 2. バックアップ＆ロールバック保証
- 事前バックアップ取得済み: `C:\Users\12100f\AppData\Local\Temp\opencode\b247-mocap-pilot-backup\20261213-pre-mocap\`
  - 対象 5 技 JSON（`client-motions/`・`studio-motions/` 双方、SHA-256 記録済み `backup-manifest.json`）
  - 現行ローカル MOD `FuguCompanion-0.1.6-S9.jar` コピー＆SHA-256
  - ワンコマンド復元スクリプト: `restore-b247-backup.ps1`（SHA-256 照合付き）
- さらに独立ブランチ／worktree 作業のため、`main`（`ffb5b8ee`）は完全不変。

## 3. 対象 5 技とタイミング契約

| # | Clip ID | 技名 | 武器 | totalFrames (60fps) | Hitbox 開始–終了 (hitstop) | 狙い（Mixamo FBX 選定方針） |
|---|---|---|---|---|---|---|
| 1 | `warrior_basic_1` | 剛剣・横薙ぎ | `SWORD` | `30` | `12–17` (`hs=4`) | 右上〜横の重厚な初段薙ぎ払い（体重移動＋腰の回転） |
| 2 | `warrior_basic_2` | 剛剣・逆袈裟 | `SWORD` | `32` | `13–19` (`hs=5`) | 低めから振り上げる逆袈裟・返し斬り |
| 3 | `warrior_basic_3` | 剛剣・豪快叩きつけ | `SWORD` | `40` | `19–25` (`hs=6`) | 頭上への大きな溜めから踏み込み叩きつけ |
| 4 | `warrior_heavy_combo` | 連携・烈火剛斬 | `SWORD` | `44` | `15–20` (`hs=6`), `25–31` (`hs=9`) | 実モーキャプ 2 連撃コンボ（1 撃目 F15・2 撃目 F25 へ時間同期） |
| 5 | `warrior_cleave` | 豪剣薙ぎ | `AXE` | `36` | `16–22` (`hs=8`) | 全身の軸回転を使う大振りの広範囲薙ぎ払い |

## 4. リターゲティング数理仕様（符号・床接地・刃エッジ整合）
1. **座標系・オイラー順（`RigPoseMapper.java` / `CombatRigV2Math.java` / `anim-viewer.js` 完全一致）**:
   - Studio 座標系: 右手系 **`+X` = キャラ左, `+Y` = 上, `+Z` = 前**（1.0 = 1 ブロック）。
   - オイラー順: 全 13 ボーンで **Intrinsic `YXZ`（度、`[rx, ry, rz]`）**。
   - 階層: `root`（`ROOT_ROTATION_PIVOT_Y = 0.90`）→ `body`（`(0, 0.75, 0)`）→ `head` / `rightArm` / `leftArm`、`rightArm` → `rightForearm` → `weapon`、`leftArm` → `leftForearm` → `leftWeapon`、`root` → `rightLeg` / `leftLeg` → `rightShin` / `leftShin`。
2. **レストポーズ差分＆解剖学的ヒンジ制約（`CombatSixJobsMotionsTest.java` 100% 準拠）**:
   - 肘（`rightForearm`, `leftForearm`）: `rot.x <= 0`（屈曲が負方向、上限 `<= 15°`・全クリップで `< -10°` 達成）。
   - 膝（`rightShin`, `leftShin`）: `rot.x >= 0`（屈曲が正方向、下限 `>= -10°`・全クリップで `> 10°` 達成）。
   - 隣接キーフレーム間のオイラー連続アンラップ（`±180°` フリップ禁止、1 ステップ変化過大禁止）。
   - `root.pos` は `[-3.2, 3.2]` 以内、実戦で見やすい自然な踏み込み量に調整。
3. **厳密接地（`computeFootWorldYxz` FK 一致）**:
   - 接地フェーズでは両足先端の最小ワールド Y が `0.0` になるよう `root.pos.y` を厳密補正（床貫通・宙浮きゼロ）。跳躍区間のみ実モーキャプの足リフト量を反映。
4. **刃エッジ方向整合（B-209 V3.1 教訓の水平展開）**:
   - `weapon` ローカル `+Z` = 刀身方向、刃エッジ = `±Y`（斧は `-Y`）。スイング速度ピーク（hitbox 区間）で刃エッジと手首/切っ先速度の内積 `|dot(edge, vel)| >= 0.70` を数値保証し、腹打ちロールを防止。
5. **ピーク時間同期＆密サンプリング**:
   - Mixamo モーキャプの実際の最大振り速度フレームを検出し、滑らかな区分ワープで各技の `hitboxes[0].startFrame`（`warrior_heavy_combo` は 2 ピークを F15 / F25）へ 1:1 同期。
   - 2 フレーム刻み（16〜23 キーフレーム、`>= 14` 保証）の `linear` サンプリングで人間本来の加減速カーブを損なわず再現し、終端フレームは綺麗にレストへ収束。
6. **SHA-256 完全同期**:
   - `distribution/combat-studio/motions/<id>.json` と `fugu-companion-client/src/main/resources/fugu-companion/motions/<id>.json` へ同一バイト列を出力し、`CombatSixJobsMotionsTest.all108BundledJsonResourcesMatchCombatStudioMotionsSha256` を無改変 PASS。

## 5. 役割分担・品質ゲート
- **指揮官（Gemini 4 Neon）**: 設計・バックアップ・worktree 隔離・計画書・最終受け入れ。
- **実装係（`meta/muse-ember-1.1#max`）**:
  - ローカル Mixamo FBX（`C:\Users\12100f\AppData\Local\Temp\opencode\b209-v3-assets\anims\`）の自動解析＆最適 5 本選定
  - `distribution/combat-studio/mocap-retarget/retarget_player_mocap.py` & `warrior_pilot_manifest.json` 実装
  - Blender 4.5.17 CLI 実行・数値メトリクス `docs/audits/2026-12-13-B-247-retarget-metrics.json` 出力・全アサーション PASS
  - Gradle 単体テスト（`:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --no-daemon`）全 PASS
- **独立コードパトロール（`meta/muse-ember-1.1#max` × 並列 3 体・Read-Only・別セッション）**: 座標変換/オイラー順、接地/刃エッジ/タイミング、生成 5 技ポーズ/契約保持の 3 観点に分割して並列監査。
- **実機 OpenGL 検証＆独立目視 Visual QA（Gemini 4 Neon・マルチモーダル）**:
  - 空き検証スロット（`slot-2` / `slot-3`）で `combat-b241` 実機 Animated WebP 撮影（`docs/audits/2026-12-13-B-247-evidence-shots/`）
  - 現行 B-241 静止画・動画との Before / After 比較と独立目視 Visual QA 合格。
