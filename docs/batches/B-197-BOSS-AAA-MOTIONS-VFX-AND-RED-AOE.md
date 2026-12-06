# B-197: 全ボス AAA モーション・超リッチ VFX 刷新＆強攻撃「赤い地面攻撃範囲」表示

## 1. 状態

- **状態**: **CLOSED (PASS)**（2026-12-07）
- **作業ブランチ**: `feat/b197-boss-aaa-motions-vfx-aoe`（専用 worktree `C:\fugu-wt\wt-b197-boss-aaa-motions-vfx-aoe`・レーン `ses-b197-boss-aaa-vfx-aoe`）
- **関連バッチ**: `B-190`（6 体 3D ボス＆ハント大刷新・CLOSED PASS）/ `B-193`（戦闘職 AAA モーション刷新）
- **ユーザー確定事項**:
  1. **案 1-A**: サーバー側 Paper 26.2 薄型発光 `BlockDisplay`（半透明赤床面＋外周発光枠＋0→100% 拡張チャージ面）＋高密度エッジ粒子で 4 形状（円形・扇形・直線・安全リング付きドーナツ）を描画（全プレイヤー＆Iris/Sodium 互換、`fugu-companion-client` / `src/client` 非接触で他レーン競合ゼロ）。
  2. **案 2（レベル別難易度スケール）**: レイド 4 ボス強攻撃の赤い地面予兆時間を Tier（難度レベル）別にスケールさせ、着弾時に赤範囲外へ避ければ完全回避可能（`config.yml` `boss.telegraph.*` 調整可・`[10..60]` クランプ: **Tier 1 `1.5s (30t)` / Tier 2 `1.3s (26t)` / Tier 3 `1.1s (22t)` / Tier 4 `1.0s (20t)`・虚空テレポ斬り `0.8s (16t)`**、`FRENZY` 変異時 `0.9x`・下限 `14t`）。
  3. **案 3-A**: B-190 新規 6 体の 3D モーション（全 39 クリップ）を 24fps イージング焼き込み AAA 振付（18〜56 キーフレーム/トラック・平均 31.8）へ全面刷新＋ハント全 4 体＆レイド全 4 体（計 8 ボス）すべてに立体 `BlockDisplay` 含む超リッチ VFX＆赤い地面攻撃範囲を適用。

---

## 2. 実装サマリ（全 4 レーン完了）

1. **Lane 1 (`distribution/boss-models/` + `distribution/configs/bettermodel/models/`)**:
   - `boss_bbmodel_lib.py` に `Ease` イージング関数群・24fps 密サンプリング焼き込み（`curve` / `pose_track` / `oscillate`）・`validate_animations` を追加。
   - 6 体全 **39 クリップ**（`ignis_rex` 7・`glacies_mech` 7・`raid_iron_warden` 6・`raid_arch_lich` 6・`raid_forge_titan` 6・`raid_void_sovereign` 7）を 5 段階 AAA 振付（溜め沈み込み＆コア膨張 → 緊迫ホールド → `IN_QUINT`/`SNAP` 爆発解放 → 着弾ヒットストップ → 遅延フォロースルー）へ刷新し、`output/`・`distribution/configs/bettermodel/models/` へバイト一致で再出力（UV 重複 0・連結整合 `comps=1` / `raid_arch_lich` `comps=2` 維持）。
2. **Lane 2 (`fugu-rpg/src/main/java/dev/fugu/rpg/hunt/`)**:
   - `HuntGroundAoE.java` 新設：4 形状（`CIRCLE`・`CONE`・`LINE`・`DONUT` / `safeBandDonut`）、Z ファイティング回避 3 層 Y 分離（`+0.030` / `+0.045` / `+0.060`）、0→100% 2tick 補間チャージ拡張、`setPersistent(false)`・全輝度 `(15,15)`・PDC タグ・上限キャップ（`<=72/zone`・`<=160/global`）・終了/チャンクロード自動清掃。
   - `HuntTelegraph.java` / `HuntBossKit.java` 統合：ハント全 4 ボス（`ignis_rex` / `glacies_mech` / `nikillum` / `chogath`）の全強攻撃＋ブリンク着地へ 1:1 当たり判定一致で適用。
   - `HuntFx.java` 刷新：落下隕石（`MAGMA_BLOCK`）・飛翔氷槍（`BLUE_ICE`）・隆起氷柱（`PACKED_ICE`）・深淵斬撃リボン等の立体 3D `BlockDisplay` VFX（8〜24t 自動消去・上限 96）、目線帯（`y+1.3..1.9`）の目潰し粒子＆`EXPLOSION_EMITTER` 全面撤去、遅延 `Sound` 評価によるヘッドレステスト安全化。
   - `HuntB197GroundAoeAndVfxTest.java` 新設（10 テスト全 PASS）。
3. **Lane 3 (`fugu-raid/src/main/java/dev/fugu/raid/`)**:
   - `RaidBossTelegraphMath.java` / `RaidConfig.java` / `config.yml`: Tier 1〜4 難易度別予兆ティック（`30 / 26 / 22 / 20・16t`）・`FRENZY 0.9x` 下限 `14t`・`[10..60]` クランプ。
   - `RaidGroundAoE.java` 新設：`CIRCLE`・`LINE_AND_CIRCLE`・床面 Y スナップ（`resolveGroundY`）・`fugu_raid_telegraph_display` + `MOB_RUN_ID_KEY` PDC タグ・`<=64` 上限・`purgeOwnedEntities` / `shutdown` / `EntitiesLoadEvent` 自動清掃。
   - `RaidBossFx.java` 新設：ウォーデン地割れ、リッチ回転魔方陣＆柱テザー、タイタン溶岩破片＆炉心噴射、ソヴリン空間裂傷＆重力渦の立体 VFX＋非眩惑粒子＆立体音響。
   - `RaidBossService.java` 刷新：全 4 ボス強攻撃（Forge Titan 新規「溶岩ハンマー強打 `CLIP_SLAM`」含む）を単一駆動 2tick 予兆タスク＋予兆中ボス移動固定＋回避可能着弾判定＋太字イエロー高コントラスト警告（`notifyArenaTelegraphWarning`）へ刷新。
   - `RaidB197TelegraphAndVfxTest.java` 新設（回帰テスト含む全 PASS）。
4. **Lane 4 (`fugu-companion-fabric/src/clientBot/.../BossModelsShowcaseBotScenario.java` のみ)**:
   - `src/client` / `src/main` 非接触のまま、実機 `Display.BlockDisplay` 赤 AoE 検出（`redCount > 0` 厳密検証・モブ遮蔽回避）による 4 カットを追加し全 11 カット自動検証へ拡張。

---

## 3. 検証証跡（全ゲート PASS）

- **統合ビルド＆単体テスト（`--rerun-tasks`）**: [2026-12-06-B-197-gradle-test.log](../audits/2026-12-06-B-197-gradle-test.log) — `:fugu-rpg:test` **134/134 PASS**・`:fugu-raid:test` **421/421 PASS**・`:fugu-companion-fabric:compileClientBotJava` / `:jar` PASS・**`BOT_HITS=0 / JIJ_BOT_HITS=0`**。
- **独立コードパトロール**: [R1](../audits/2026-12-06-B-197-patrol-r1.md)（`P0=0 / P1=4` 指摘）→ 全件修正＋回帰テスト追加 → [R2](../audits/2026-12-06-B-197-patrol-r2.md) **PASS（`P0=0 / P1=0`）**。
- **実サーバー＋BetterModel 3.4.1＋実 Fabric クライアント OpenGL 2 回連続検証**: `slot-3` 2 回連続 PASS ＆ `slot-1` 2 回連続 PASS（全 11/11 カット・`fuguErrors=0`・`properties/ops SHA-256 match=True`）。
- **独立マルチモーダル Visual QA**: [2026-12-06-B-197-visual-qa.md](../audits/2026-12-06-B-197-visual-qa.md)（R1→R2→R3 経て **全 11/11 カット PASS・`P0=0 / P1=0`**、証拠 PNG：[2026-12-06-B-197-shots/](../audits/2026-12-06-B-197-shots/)）。
