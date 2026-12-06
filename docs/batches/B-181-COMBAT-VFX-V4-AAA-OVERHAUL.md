# B-181: Combat VFX エンジン V4（Lv1〜Lv4 安全ブルーム全部入り AAA ピクセルアート刷新）

- **状態**: `CLOSED PASS`（2026-12-06）
- **ブランチ**: `feat/b181-combat-vfx-v4-aaa-overhaul`
- **ユーザー承認**: Lv1（スプライトシート＋トレイル質感＆UVスクロール＋3色グラデ＋速度ストレッチ）＋Lv2（地面魔法陣デカール＋立体3Dメッシュ）＋Lv3（実着弾・連鎖ワールド座標同期＋残像ゴースト）＋Lv4安全版（Iris/Sodium完全互換マルチパス・ソフトブルームハロー＋画面ヒットフラッシュ＆エッジビネット）の全実装。

## 1. 共通ドット絵テクスチャアトラス（Fabric Mod ↔ Web Studio 1:1 同一 PNG）

配置先（SHA-256 完全一致同期）:
- `fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/vfx/`
- `distribution/combat-studio/public/textures/vfx/`

1. `particle_atlas.png`（64×64、4×4 グリッド×16×16 ドット絵、全 16 種粒子専用絵柄：実ドクロ・花弁・矢じり・鎖・ルーン文字・結晶破片・火花・十字閃光・煙・オーブ・渦弧・衝撃破片・柱線・ソフトグロー）
2. `trail_atlas.png`（128×128、4 バンド×128×32：`SLASH` / `FLAME` / `LIGHTNING` / `ARCANE_HOLY`）
3. `decal_atlas.png`（256×256、2×2 グリッド×128×128：`MAGIC_CIRCLE` / `CRACK_IMPACT` / `FROST_STAR` / `SANCTUM_SEAL`）
4. `glow_halo.png`（64×64、滑らかなガウス放射ソフトブルーム）

## 2. Lv1: スプライトアトラス・トレイル質感＆UVスクロール・3色グラデ・速度ストレッチ（Java/JS 1:1）

- `PixelVfxMath`（Java）↔ `viewer3d.js` / `motion-eval.js`（JS）1:1 拡張（既存 96 モーション JSON と完全後方互換）:
  - `TrailQuad` に先端→中腹→尾の頂点カラーグラデーション（`argb0` / `argb1`）・ライフサイクル出現/減衰フェード・質感別 UV バンド（`SLASH`/`FLAME`/`LIGHTNING`/`ARCANE_HOLY`）＆フレーム連動 UV スクロールを追加。
  - `ParticleSprite` に `atlasIndex (0..15)`・速度ベクトル `velDir`・速度方向ストレッチ倍率（`stretchX`/`stretchY`）を追加。Web Studio も従来の立方体 `BoxGeometry` を廃止し、実機と同じテクスチャ付きビルボード／速度ストレッチクワッドで描画。

## 3. Lv2: 地面魔法陣デカール＆立体 3D メッシュ VFX（Java/JS 1:1）

- `PixelVfxMath.buildGroundDecals(...)`: 詠唱・着弾・防御スキルで足元または標的足元に回転・展開する地面デカール（魔法陣・ひび割れ・氷星・聖盾紋章）を描画（二重レイヤー：本体＋加算発光コア）。
- `PixelVfxMath.buildVolumetricMeshes(...)`: 立体 3D ボクセル/多面体プリミティブ VFX（`CRYSTAL_SPIKES` 氷柱/骨柱/岩棘、`SHOCK_SPHERE` 衝撃球/オーブ殻、`JUDGMENT_BEAM` 八角形天罰光柱、`SHIELD_PRISM` 黄金盾プリズム）を実機・Studio 双方で描画（`reduceMotion` LOD・上限ガード付き）。

## 4. Lv3: 実着弾・連鎖ワールド座標同期（`FCA1` v1/v2 互換）＆残像ゴースト

- `CombatActorMotionCodec`（`fugu-combat` & `fugu-companion-client`）:
  - 既存 `FCA1` v1 を 100% 維持しつつ、任意の実着弾／連鎖座標リスト（0〜6 点、`float x,y,z`）を運ぶ **`FCA1` v2** を追加（`targets` 空なら従来どおり v1 出力）。
- `CombatMotionBroadcaster` & `SkillService.java`（兄弟 `*SkillExecutor.java` 非接触）:
  - 遠距離・範囲・連鎖スキル発動時に実際の標的座標／最大 4 体の連鎖敵座標を解決し `broadcastPlayTargeted` で送信。
  - 実機クライアントで `anchor="target"` が実着弾点へ追従し、`mage_chain_lightning` は敵 A → 敵 B → 敵 C へ本当にジグザグ稲妻が連鎖する。
- **残像ゴースト（Afterimage Clones）**:
  - 回避・バックステップ・シャドウステップ・フラリー・アサシンウルト・ブリンク・チャージで `frame - 3 / -6 / -9` の半透明発光シルエット残像 3 体を実機（`CombatWorldVfxRenderer`）＆Web Studio（`viewer3d.js`）双方に描画（`reduceMotion` 時 OFF）。

## 5. Lv4（Iris/Sodium 完全互換）: マルチパス・ソフトブルームハロー＆画面ヒットフラッシュ

- `PixelVfxMath.buildBloomHalos(...)` ↔ `CombatWorldVfxRenderer`（`RenderTypes.eyes(GLOW_HALO_TEX)`）＆ `viewer3d.js`（`AdditiveBlending` ソフトスプライト）: 光源コア・雷撃節点・着弾点・5 発目フィニッシュ・魔法陣中心に柔らかい放射ブルームハローを重ね、外部シェーダー Mod（Iris/Sodium）非競合のまま HDR 風グローを実現。
- `CombatStudioOverlay.java` & Web Studio: 重撃・ヒットストップ・ウルト発動時の極短（2〜4F・最大 alpha `<= 0.18`）エッジビネット＆ヒットフラッシュ（`reduceMotion` 時 OFF）。

## 6. 検証・完了基準

1. 全 4 枚 VFX テクスチャ PNG の Fabric ↔ Studio SHA-256 完全一致。
2. `:fugu-combat:test` / `:fugu-combat:jar` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `:fugu-companion-fabric:jar`（`BOT_HITS=0`）全 PASS（`FCA1` v1/v2・アトラス UV・UV スクロール・速度ストレッチ・地面デカール・立体メッシュ・ブルーム・多点連鎖雷撃・残像の単体テスト込み）。
3. Web Studio `verify-studio.mjs` 全 PASS（V4 テクスチャ読込・デカール・立体メッシュ・ブルーム・残像検査込み）。
4. 代表 12 シーン（実ドクロ・花弁・地面魔法陣＋氷柱・天罰光柱＋ひび割れ・連鎖雷撃＋ブルーム・回避残像 3 体・5 連射金フィニッシュ・黄金盾紋章＋プリズム等）を撮影し、独立 Visual QA（`claude-opus-5-5-high`）**PASS（P0:0 / P1:0）**＆独立パトロール **PASS（P0:0 / P1:0）**。
5. `main` リベース＆マージ、MOD JAR 再配置、起動中 Web Studio (`http://127.0.0.1:4173`) で即反映確認。

## 7. 最終検証証跡（CLOSED PASS / 2026-12-06）

- **検証レポート**: [`docs/audits/2026-12-06-B-181-verification.md`](../audits/2026-12-06-B-181-verification.md)
- **Visual QA 証拠スクリーンショット（12 枚）**: [`docs/audits/2026-12-06-B-181-evidence-shots/`](../audits/2026-12-06-B-181-evidence-shots/)
- **Gradle 単体テスト（合計 511/511 PASS）**:
  - `:fugu-combat:test`: `162/162` PASS
  - `:fugu-companion-client:test`: `220/220` PASS
  - `:fugu-companion-fabric:test`: `129/129` PASS
- **Web Combat Studio 検証**: `node distribution/combat-studio/verify-studio.mjs` → `ALL CHECKS PASSED`
- **JAR 隔離・アセット同梱**: `FuguCompanion-0.1.6-S9.jar` — `BOT_HITS=0`, `JIJ_BOT_HITS=0`、4 枚すべての V4 VFX PNG アトラス同梱確認済み
- **テクスチャパリティ（SHA-256 4/4 完全一致）**: `fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/vfx/` ↔ `distribution/combat-studio/public/textures/vfx/` の全 4 枚（`particle_atlas.png` / `trail_atlas.png` / `decal_atlas.png` / `glow_halo.png`）がバイト単位で完全一致
- **独立パトロール（Round 2, `explore`, read-only）**: **PASS（P0: 0 / P1: 0 / P2: 0）**
- **独立 Visual QA（Round 4, `claude-opus-5-5-high`, read-only）**: **PASS（P0: 0 / P1: 0、12/12 ショット PASS；任意の P2 ポリッシュメモを記録済み）**
