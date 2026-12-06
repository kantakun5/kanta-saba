# B-193: Monster Hunter x Wuthering Waves AAA Combat Motion Overhaul（Engine V2・Split-Limb Armor/Texture Bending・全6職108クリップ刷新）

- **Status**: `CLOSED PASS`
- **Branch**: `feat/b193-combat-motion-aaa-overhaul`
- **Base Commit (`main`)**: `e35ac561f95266f30ff7194f351d862a1fba7177`
- **Worktree**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b193-combat-motion-aaa`
- **Lane Session**: `ses-b193-combat-motion-aaa`
- **Target Modules**: `fugu-combat`, `fugu-companion-client`, `fugu-companion-fabric`, `distribution`, `docs`

---

## ゴール

Monster Hunter の重厚な溜め・ヒットストップ・体重移動と、Wuthering Waves の高速連撃・空中急降下・カメラワークを融合した **AAA コンバットモーション基盤 V2** を構築し、Minecraft 26.2 の防具・スキンを含む **2分割関節（肘・膝）テクスチャ曲げ**（カスタム GLSL シェーダー不使用、Iris/Sodium 完全互換）および **全6職 × 18クリップ = 108クリップ** の全面刷新を Fabric 実機と Web 3D Combat Studio で 1:1 同期達成する。

---

## Wave 1: Engine V2（`fugu-companion-client`）

対象パッケージ: `dev.fugu.companion.client.combat.motion`（`MotionTimeline`, `MotionTimelineEvaluator`, `MotionTimelineJson`, `MotionTimelineLibrary`, `RigPoseMapper`, `PixelVfxMath`, `ActorMotionManager`）

- **13ボーン骨格拡張（後方互換維持）**:
  - 既存7ボーン: `head`, `body`, `rightArm`, `leftArm`, `rightLeg`, `leftLeg`, `weapon`
  - V2追加6ボーン: `root`（全身ルート位置/回転/スケール）、`rightForearm`, `leftForearm`（肘FK）、`rightShin`, `leftShin`（膝FK）、`leftWeapon`（左手武器/双剣/盾/弓サブ武器）
  - `torso` FK 階層対応（腰/体幹回転に頭・両腕が追従する正運動学）
- **`BoneKeyframe` 拡張**:
  - `scale` (`Vec3f`, 既定 `(1, 1, 1)`) を追加し、タメ時の圧縮・斬撃時の武器拡大/伸縮を表現
  - `space` (`"hand"` | `"root"`, 既定 `"hand"`) を追加し、手から離れて旋回・投擲・展開するデタッチ武器軌道をサポート
- **カメラ & カットイン拡張**:
  - `CameraEvent.rollDelta`（ダッチアングル傾き［度］）を追加
  - `CutinEvent.cameraMode`（ウルト・フィニッシュ時のシネマティックカメラモード切替）を追加
- **新イージングカーブ & ルート可動域拡大**:
  - 重撃タメ・瞬間加速・強反動・オーバーシュートに対応する高コントラスト新規イージングを追加
  - 空中急降下・跳躍・ステップ回避・ダッシュ斬りに対応するため `root` オフセット許容範囲を拡大（安全クランプ維持）
- **`PixelVfxMath` V2 アンカー追従**:
  - 13ボーン関節（前腕・脛・両武器・デタッチ武器）に連動したトレイル/粒子/残像ゴーストアンカー計算へ刷新

---

## Wave 2: Fabric MC 26.2 クライアント描画刷新（`fugu-companion-fabric`）

対象パッケージ: `dev.fugu.companion.fabric.client` / `dev.fugu.companion.fabric.client.mixin`

- **`AvatarRendererMixin`**:
  - `setupRotations` にて `root` ボーンのフル位置・回転・スケールを `PoseStack` に適用（`body` のみの平行移動から刷新、`reduceMotion` 時のヒットストップ振動ガード継続）
- **`PlayerModelMixin`**:
  - `torso` FK（体幹の回転・位置を頭・両腕へ伝播）
  - **2分割関節（Split-Limb）スキン & オーバーレイ描画**: `rightArm`/`leftArm`（＋`rightSleeve`/`leftSleeve`）を上腕/前腕に、`rightLeg`/`leftLeg`（＋`rightPants`/`leftPants`）を太腿/脛に分割し、`rightForearm`/`leftForearm`/`rightShin`/`leftShin` の関節角度で屈曲
- **防具 2分割テクスチャ曲げ「気合テクスチャ曲げ」（`HumanoidArmorLayer` / `EquipmentLayerRenderer` / `HumanoidModel`）**:
  - MC 26.2 の `ModelPart$Cube` / `ModelPart$Polygon` / `ModelPart$Vertex` の正確な UV 分割（上段/下段の袖・レギンス・ブーツ帯をテクスチャ座標ベースで分割再構築）により、バニラ防具・トリム・エンチャントグリントすべてを関節に沿って追従屈曲
  - **カスタム GLSL シェーダー一切不使用**（標準 `SubmitNodeCollector` / `RenderTypes.armorCutoutNoCull` / `armorEntityGlint` / `Sheets.armorTrimsSheet` 経路を維持し Iris / Sodium 完全互換）
- **`ItemInHandLayerMixin`（＋`ItemInHandRendererMixin`）**:
  - `ItemInHandLayer.submitArmWithItem` 経由で `space="root"` のデタッチ武器、`scale` 適用武器、および `leftWeapon`（オフハンド武器）を描画
  - 一人称視点（`ItemInHandRendererMixin`）も V2 武器スケール・オフハンド・`reduceMotion` 準拠に整合
- **`CameraShoulderMixin`**:
  - `CameraEvent.rollDelta` によるダッチロールを `Camera.rotation` へ適用（`forwards`/`up`/`left` ベクトル再回転および `matrixPropertiesDirty |= 3` でビュー行列キャッシュ無効化を保証）
  - `CutinEvent.cameraMode` に応じたシネマティックカットインカメラ補間・壁貫通ガード・`reduceMotion` 配慮

---

## Wave 3: `fugu-combat` サーバートリガー刷新

- **空振り通常攻撃 3段コンボ**: 敵ヒット無し（空振り）でも近接 3段コンボモーション（`<job>_basic_1` → `_2` → `_3`）が発火するよう拡張
- **弓・クロスボウ発射モーショントリガー**: 射撃イベントに連動したコンバットモーション配信
- **空中急降下攻撃（Aerial Plunge）**: 空中からの落下攻撃で全6職 `<job>_plunge` を発火
- **スプリントダッシュ攻撃（Sprint Dash Attack）**: ダッシュ中の斬り込みで全6職 `<job>_dash_attack` を発火
- **重撃ヒットストップ強化**: ヘビー攻撃・フィニッシュ等のヒットストップを **8–10F** へ引き上げ、手応えを大幅に強化

---

## Wave 4: Web 3D Combat Studio 1:1 アップグレード（`distribution/combat-studio`）

- **13ボーン関節リグ（Split-UV 四肢＋防具バンド）**: Fabric クライアントと同一の UV 分割・FK 階層・防具屈曲を Three.js リグで 1:1 再現
- **武器描画 V2**: `weapon` + `leftWeapon` の二刀/オフハンド、`space="root"` デタッチ軌道、ボーン `scale` を 1:1 反映
- **カメラ V2 プレビュー**: `rollDelta` ダッチロールおよび `CutinEvent.cameraMode` カットインアングルのリアルタイム再生
- **108クリップカタログ対応**: 全6職 × 18クリップ（新規 `plunge` / `dash_attack` 12種含む）のUI一覧・検索・再生・録画対応
- **`verify-studio.mjs` 強化**: 13ボーン・防具分割・108クリップ整合・ロール/カットイン検査を自動検証に追加

---

## Wave 5: 全6職 108クリップ AAA モーション全面刷新

対象6職: `warrior`, `assassin`, `hunter`, `mage`, `priest`, `necromancer`（各18クリップ = 計108クリップ）

- **新規 12クリップ制作**: 各職 `<job>_plunge.json` × 6、`<job>_dash_attack.json` × 6
- **既存 96クリップ全面刷新**: 全クリップを 16–24 キーフレームの高密度 AAA 振付（予備動作・腰の捻り・肘膝屈曲・武器軌跡・8–10F重撃ヒットストップ・フォロースルー・ダッチロール/カットイン演出）へ刷新
- **108/108 SHA-256 完全同期**:
  - `fugu-companion-client/src/main/resources/fugu-companion/motions/*.json`
  - `distribution/combat-studio/motions/*.json`
  の全108ファイルがバイト単位（SHA-256）で完全一致することを保証

---

## Wave 6: 検証・完了基準

- [x] Gradle 全スイート PASS（**`590 / 590 PASS`**: `:fugu-combat:test` `172/172`（37スイート）、`:fugu-companion-client:test` `277/277`（60スイート）、`:fugu-companion-fabric:test` `141/141`（32スイート）、`:fugu-combat:jar`・`:fugu-companion-fabric:jar` ビルド成功）
- [x] 本番 MOD JAR 隔離確認（`FuguCompanion-0.1.6-S9.jar`: `BOT_HITS=0`, `JIJ_BOT_HITS=0`）、全 `108` モーション JSON 同梱・SHA-256 `108/108` Studio ↔ Fabric 完全一致（manifest SHA-256: `8a3be143f7021ed611fbcff48acfbd563b9867ea02b876c291e9e2e3f19a79ae`、`0` フロアクリップ違反）、および `4/4` VFX PNG アトラス SHA-256 完全一致（`particle_atlas.png` Tile 6 細身桜花びら刷新含む）
- [x] Vanilla / Sodium / Iris 描画安全性確認（カスタム GLSL シェーダー `0`、`SplitLimbGeometry` の実コンストラクタ `ModelPart.Cube` UV/膨張/シート高復元を JUnit にて精製前パスで実証）
- [x] Web 3D Combat Studio E2E: `node distribution/combat-studio/verify-studio.mjs` → **`ALL CHECKS PASSED`**（`108` クリップ、`13` ボーン、分割関節防具 ON、`space="root"`、`leftWeapon`、`rollDelta`、`cameraMode`、`0` ブラウザ/コンソールエラー）
- [x] 独立コードパトロール Round 2（`explore`, read-only）→ **`PASS`（`P0: 0 / P1: 0 / P2: 0`）**
- [x] 独立 Visual QA Round 3（`gemini-4-neon-high`, read-only）→ **`PASS`（`P0: 0 / P1: 0`, `12/12` ショット PASS）**（注: `claude-opus-5-5-high` が AI クレジット残高エラーを返したため、独立マルチモーダル read-only レビューを Round 1–3 を通じて `gemini-4-neon-high` で実施）
- [x] `main` リベース・マージ（`65d9f848`、リベース後 3 モジュール単体 **658/658 PASS**・`BOT_HITS=0`/`JIJ_BOT_HITS=0`）、ローカル MOD（`%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar`）配備、`main` 上 `verify-studio.mjs` **`ALL CHECKS PASSED`** ＆稼働中 Web Studio（`http://127.0.0.1:4173`・108 クリップ＆`particle_atlas.png` SHA-256 一致）リフレッシュ完了（2026-12-07）

### 検証証跡・レポート

- **検証監査レポート**: [2026-12-06-B-193-verification.md](../audits/2026-12-06-B-193-verification.md)
- **12ショット証跡ギャラリー**: [2026-12-06-B-193-evidence-shots/](../audits/2026-12-06-B-193-evidence-shots/)

### 確定メトリクス一覧

| 項目 | 結果 |
|---|---|
| **108/108 クリップ同期** | 全6職（`warrior`, `assassin`, `hunter`, `mage`, `priest`, `necromancer`）× 18クリップ（既存 `16` 刷新 + 新規 `*_plunge` / `*_dash_attack` `2`）、Studio ↔ Fabric バイト単位 SHA-256 `108/108` 完全一致（manifest SHA-256: `8a3be143f7021ed611fbcff48acfbd563b9867ea02b876c291e9e2e3f19a79ae`）、フロアクリップ違反 `0` 件 |
| **4/4 VFX PNG アトラス同期** | Fabric ↔ Studio バイト単位 SHA-256 `4/4` 完全一致（`particle_atlas.png` Tile 6 細身桜花びら更新済み） |
| **Gradle 全スイート** | **`590 / 590 PASS`**（`:fugu-combat:test` `172/172`・37スイート / `:fugu-companion-client:test` `277/277`・60スイート / `:fugu-companion-fabric:test` `141/141`・32スイート） |
| **本番 JAR 隔離** | `FuguCompanion-0.1.6-S9.jar`（`BOT_HITS=0`, `JIJ_BOT_HITS=0`）、`108` モーション JSON + `4` VFX PNG アトラス同梱確認済み |
| **Vanilla / Sodium / Iris 安全** | カスタム GLSL シェーダー不使用、`SplitLimbGeometry` の実コンストラクタ `ModelPart.Cube` UV/膨張/シート高復元を精製前 JUnit テストで実証 |
| **Web 3D Studio E2E** | `node distribution/combat-studio/verify-studio.mjs` → **`ALL CHECKS PASSED`**（`108` クリップ、`13` ボーン、分割防具 ON、`space="root"`、`leftWeapon`、`rollDelta`、`cameraMode`、ブラウザ/コンソールエラー `0`） |
| **独立 Patrol Round 2** | `explore` (read-only): **`PASS`（`P0: 0 / P1: 0 / P2: 0`）** |
| **独立 Visual QA Round 3** | `gemini-4-neon-high` (read-only): **`PASS`（`P0: 0 / P1: 0`, `12/12` ショット PASS）**（`claude-opus-5-5-high` 残高エラーのため Rounds 1–3 を `gemini-4-neon-high` にて独立監査） |
