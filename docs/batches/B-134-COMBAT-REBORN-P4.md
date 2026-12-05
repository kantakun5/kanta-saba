# B-134: Combat Reborn Phase 4 — 鳴潮級60fps骨格モーション・3D武器軌跡・ドットパーティクル・ヒットストップ・必殺カットイン（ハンター全技 + マルチ同期）

- **作成日**: 2026-12-04
- **親計画**: `C:\Users\12100f\.opencode\plan\FUGU-COMBAT-REBORN-PLAN.md`（Phase 4）
- **前提バッチ**: B-131（Phase 1 PASS）, B-132（Phase 2 PASS）, B-133（Phase 3 PASS）
- **ステータス**: **PASS / VERIFIED（2026-12-04、検証環境＆実クライアント目視 QA 合格・本番未変更）**

## 1. ゴールと受入条件
1. **ハンター全技 60fps タイムライン JSON（単一ソース 16 クリップ）**:
   - `distribution/combat-studio/motions/*.json` と `fugu-companion-client/src/main/resources/fugu-companion/motions/*.json` の 16 クリップが SHA-256 完全一致。
   - 通常3段（`hunter_basic_1`, `hunter_basic_2`, `hunter_basic_3`）、重撃2種（`hunter_heavy`, `hunter_heavy_combo`）、回避2種（`hunter_dodge`, `hunter_just_dodge`）、全8スキル（`hunter_rapid`, `hunter_trap`, `hunter_mark`, `hunter_backstep`, `hunter_rain`, `hunter_net`, `hunter_blast`, `hunter_ult`）、進化必殺（`hunter_ult_evolved`）。
2. **独立マルチ同期プロトコル `fugu:combat_actor_motion_s2c` (`FCA1` v1)**:
   - 既存 `HelloC2S (0.1.0)`, `fugu:media_*`, `FCS1`, `FCI1`, `FCM1` は完全無変更・後方互換。
   - サーバーが通常コンボ・重撃・回避・ジャスト回避・全ハンタースキル発動時に、発動者および同一ワールド半径 48m 以内の Companion 接続プレイヤーへ `FCA1` を即時ブロードキャスト。
   - ヒットストップはクライアント側モーション描画の短時間フリーズフレーム（`hitstopFrames`）のみで表現し、サーバー TPS は一切止めない。
3. **Minecraft 26.2 本番 60fps 3D 骨格・武器・VFX レンダリング**:
   - **三人称骨格アニメーション（自分 + 周囲マルチプレイヤー）**: `AvatarRendererMixin` + Fabric `RenderStateDataKey` + `PlayerModelMixin`（`setupAnim` / `translateToHand`）で `head/body/rightArm/leftArm/rightLeg/leftLeg/weapon` を SO(3) 厳密座標変換（`(px,py,pz) -> (+16px, -16py, -16pz)`, `(rx,ry,rz) -> (+rx, -ry, -rz)`）で 60fps 補間適用。終了前 4F でバニラ待機へ滑らかブレンド戻し。
   - **一人称武器/腕アニメーション**: `ItemInHandRendererMixin`（`submitArmWithItem`）で武器振り・チャージ・反動を一人称ビューへ反映。
   - **3D ワールド空間のドット武器軌跡 & 専用ドットパーティクル**: `CombatWorldVfxRenderer`（`LevelRenderEvents.COLLECT_SUBMITS`）が `pixel_trail.png` / `pixel_particle.png` を用いて、自プレイヤーと周囲プレイヤー双方の三日月軌跡（2層エミッシブ）と 5種ドットパーティクル（`pixel_spark`, `pixel_slash`, `pixel_ring`, `pixel_cross`, `pixel_charge`）を 3D 空間描画。
   - **実戦での必殺カットイン & カメラ連動**: Studio モード外の実戦スキル発動でも必殺カットイン・カメラ揺れ/ズーム・FOV 演出が動作（`reduceMotion` 尊重、`[STUDIO]` バッジは Studio 時のみ）。
4. **独立検証・実クライアント描画検証**:
   - `agy-neon` 独立 Patrol PASS（P0=0 / P1=0）。
   - 統一 Gradle Clean Test 全パス + `jar tf` で出荷 JAR に `bot/` 混入 0 件。
   - Web 3D Studio `verify-studio.mjs` 全 16 クリップロード検証 PASS。
   - 検証サーバー（`26.2` ポート `1123`）`combat-reborn-p4` 2回連続 PASS + 回帰 PASS + 実クライアント Bot `combat-p4` 2回連続 PASS + Visual QA PASS。

## 2. レーン分割

| レーン | モジュール / 対象 | 主な成果物 |
|---|---|---|
| **Lane A** | `distribution/combat-studio/motions/` & `fugu-companion-client/.../motions/` | 全 16 クリップ JSON（60fps） + `MotionTimelineLibrary.BUNDLED_CLIP_IDS` 更新 + SHA-256 同期 |
| **Lane B** | `fugu-combat` | `CombatActorMotionCodec` (`FCA1` v1), `CombatMotionBroadcaster`, `SkillService`/`CombatDamageListener`/`CombatModeService` 連動, `CombatStudioService.CANONICAL_CLIPS` 拡張, 単体テスト |
| **Lane C** | `fugu-companion-client` | `CombatActorMotionCodec` (`FCA1` v1), `ActorMotionManager`（マルチアクター + ヒットストップ + ブレンド戻し）, `RigPoseMapper`, `PixelVfxMath`, 単体テスト |
| **Lane D** | `fugu-companion-fabric` & `distribution/live-test/` | `pixel_trail.png`, `pixel_particle.png`, `CombatMotionRuntime`, `CombatMotionNetworking` 拡張, `AvatarRendererMixin`, `PlayerModelMixin`, `ItemInHandRendererMixin`, `CombatWorldVfxRenderer`, `CameraShoulderMixin`/`FovEffect`/`CombatStudioOverlay` 実戦統合, `CombatP4BotScenario`, `combat-reborn-p4.mjs`, 単体テスト |

## 3. 座標・レンダリング規約（Web 3D Studio との 1:1 整合）
- Web 3D Studio（JSON 空間）: 前 `+Z`, 左 `+X`, 右 `-X`, 上 `+Y`。
- Minecraft `ModelPart` 空間: 前 `-Z`, 左 `+X`, 右 `-X`, 下 `+Y`（1 ブロック = 16 ModelPart 単位）。
- 変換は X 軸周り 180° 回転 `R_x(pi) = diag(1, -1, -1)`（`SO(3)` 保存）:
  - 位置加算: `(dx, dy, dz)_MC = (+px * 16, -py * 16, -pz * 16)`
  - 回転（ラジアン）: `(xRot, yRot, zRot)_MC = (+rx, -ry, -rz)`
- ワールド空間 VFX 基底（プレイヤー `bodyYaw` 度）:
  - `forward = (-sin(yaw), 0, cos(yaw))`
  - `left = (cos(yaw), 0, sin(yaw))`
  - `up = (0, 1, 0)`
  - JSON 座標 `(x, y, z)` → `playerPos + left * x + up * y + forward * z`。

## 4. 検証ログ
- 統一 Clean テスト: **347/347 PASS**（`docs/audits/2026-12-04-B-134-gradle-test.log`、`botHits=0`、`vfxHits=2`、16/16 JSON SHA-256 一致）
- 独立 Patrol（`agy-neon`）: Patrol A **PASS（P0:0/P1:0）**、Patrol B R2 **PASS（P0:0/P1:0/P2:0）**
- Web 3D Studio: `verify-studio.mjs` 全 16 クリップロード＆描画 **PASS**
- 検証サーバーライブ（`26.2`）: `combat-reborn-p4`（2-Bot マルチ同期）**2回連続 PASS** + `combat-reborn-p3` 回帰 **PASS**
- 実クライアント Bot（最終ビルド）: `combat-p4` **2回連続 PASS** + `combat-p3` / `combat-p1` 回帰 **PASS** + Sonnet 5.5 Visual QA R2 **PASS（P0:0/P1:0）**
- 詳細レポート: [2026-12-04-B-134-verification.md](../audits/2026-12-04-B-134-verification.md)
