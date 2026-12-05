# B-134 検証結果: Fugu Combat Reborn Phase 4（鳴潮級 60fps 骨格モーション・3D 武器軌跡・専用ドットパーティクル・ヒットストップ・必殺カットイン・マルチ同期）

- **検証日**: 2026-12-04
- **判定**: **PASS**（全自動テスト・独立 Patrol 全系統・Web Studio 全16クリップ・検証サーバー 2-Bot マルチ同期 2回連続・実 Minecraft 26.2 クライアント Bot 2回連続・Sonnet 5.5 目視 QA すべて合格。B-134b ウルト中全UI非表示＆MMO ドラッグ HUD レイアウトエディタ追補含む）
- **本番サーバー (`26.2 - コピー`)**: **未変更**（検証サーバー `26.2` ポート `1123` と `%APPDATA%\.minecraft\mods\` のみ更新）

## 1. 成果物 & ビルド整合性
- **単一ソース 60fps モーション JSON（全 16 クリップ）**:
  - `distribution/combat-studio/motions/*.json` ↔ `fugu-companion-client/src/main/resources/fugu-companion/motions/*.json`：**16/16 SHA-256 完全一致**
  - 一覧: `hunter_basic_1`, `hunter_basic_2`, `hunter_basic_3`, `hunter_heavy`, `hunter_heavy_combo`, `hunter_dodge`, `hunter_just_dodge`, `hunter_rapid`, `hunter_trap`, `hunter_mark`, `hunter_backstep`, `hunter_rain`, `hunter_net`, `hunter_blast`, `hunter_ult`, `hunter_ult_evolved`
- **配布 JAR & 隔離チェック**:
  - `FuguCombat-0.1.0-COMBAT.jar`: `344,020 B`（SHA-256 `D6F3C9B91A156BF794214FFEDE227F65C3514A7E4C27BB96B62B35FC31E6CEDC`）
    - 検証配置: `C:\Users\12100f\Desktop\26.2\plugins\FuguCombat.jar`（旧版バックアップ: `26.2\plugin-backups\20261204-pre-b134\FuguCombat.jar`）
  - `FuguCompanion-0.1.6-S9.jar`: `539,020 B`（SHA-256 `5781895D7F755AE0AAF95512128A16B7029D784900997902BE4698DFDE9BAB05`）
    - `jar tf`: `121` エントリ中 **`bot/` / `Scenario` / `ClientBot` 混入 0 件**、`assets/fugu-companion/textures/vfx/pixel_trail.png` & `pixel_particle.png` 同梱確認済み（`vfxHits=2`）
    - 配置: `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` および `26.2\client-mods\FuguCompanion-B134-combat.jar`
- **左下ボタンガイド 0.85x 調整**:
  - `CombatHudOverlay.renderHintPanel` のみ `HINT_PANEL_SCALE = 0.85f`（`Matrix3x2fStack` `try/finally` 保護・非干渉配置）
  - 実クライアント証拠: [01-shoulder-right-hint085.png](2026-12-04-B-133-evidence-shots/real-client-p3/01-shoulder-right-hint085.png)（Sonnet 5.5 PASS）

## 2. 統一 Clean 単体テスト結果
ログ: [2026-12-04-B-134-gradle-test.log](2026-12-04-B-134-gradle-test.log)（`--rerun-tasks --no-daemon`）

| モジュール | スイート数 | テスト数 | 失敗 | エラー | スキップ |
|---|---:|---:|---:|---:|---:|
| `fugu-rpg` | 29 | 86 | 0 | 0 | 0 |
| `fugu-combat` | 25 | 99 | 0 | 0 | 0 |
| `fugu-command-hub` | 7 | 30 | 0 | 0 | 0 |
| `fugu-companion-client` | 23 | 73 | 0 | 0 | 0 |
| `fugu-companion-fabric` | 10 | 59 | 0 | 0 | 0 |
| **合計** | **94** | **347** | **0** | **0** | **0** |

## 3. 独立コード監査（Patrol — `agy-neon`）
- **Patrol A（Core: サーバー `FCA1`・クライアント数学/VFX・16 JSON）**: **PASS**（R1: P0:0 / P1:0 / P2:5 → うち P2-2/P2-3/P2-5 解消）— [2026-12-04-B-134-patrol-core.md](2026-12-04-B-134-patrol-core.md)
- **Patrol B（MC 26.2 Mixin・3D 座標系・VFX・0.85x HUD・シナリオ）**: **PASS**（R1 P1×2/P2×6 全解消 → **R2: P0:0 / P1:0 / P2:0**）— [2026-12-04-B-134-patrol-render.md](2026-12-04-B-134-patrol-render.md)

## 4. Web 3D タイムラインスタジオ検証
- `node distribution/combat-studio/verify-studio.mjs`: **`[verify-studio] ALL CHECKS PASSED`**
- `/api/motions` で全 16 クリップ検証 + Playwright で全 16 クリップ実ロード＆WebGL 非単色描画確認 + `console.error` / `pageerror` 0件 + ループバック限定/パストラバーサル防御 PASS。

## 5. 検証サーバーライブテスト（`26.2` ポート `1123`）
- **`combat-reborn-p4`（2-Bot マルチ同期・全16クリップ・全スキル/回避/重撃/3段コンボ）**:
  - **Run 1**: **PASS** (`steps=5, fuguVia=0, EXIT 0`, `20261204-073140-combat-reborn-p4.json`)
  - **Run 2**: **PASS** (`steps=5, fuguVia=0, EXIT 0`, `20261204-074823-combat-reborn-p4.json`)
  - 8m 離れた `fugubot2` が `fugu:combat_actor_motion_s2c` (`FCA1`) 経由で `fugubot1` の全行動ブロードキャストを実受信確認。
- **回帰 `combat-reborn-p3`**: **PASS** (`steps=5, fuguVia=0, EXIT 0`, `20261204-075403-combat-reborn-p3.json`)
- `server.properties` / `ops.json` SHA-256 復元 100% 一致・Via JAR 完全削除・残留プロセスゼロ（`PORT1123=0 JAVAW=0`）。

## 6. 実 Minecraft 26.2 クライアント自動 Bot テスト & 目視 Visual QA
証拠ディレクトリ: [2026-12-04-B-134-evidence-shots/real-client-p4/](2026-12-04-B-134-evidence-shots/real-client-p4/)

- **`combat-p4`（最終ビルド）**:
  - **Run 1**: **PASS** (`6/6 steps`, `screenshots=6`, `fuguErrors=0`, `EXIT 0`)
  - **Run 2**: **PASS** (`6/6 steps`, `screenshots=6`, `fuguErrors=0`, `EXIT 0`, `20261204-074720-combat-p4`)
  - 実測メトリクス（Run 2）: `receivedActorPacketCount=6`, `totalSkeletalApplies=248`, `totalFirstPersonApplies=30`, `totalTrailQuadsSubmitted=5664`, `totalParticlesSubmitted=5312`, `totalHitstopTriggers=5`, `remoteSyncVerified=true`。
- **回帰 `combat-p3`**: **PASS** (`6/6 steps`, `screenshots=5`, `fuguErrors=0`)
- **回帰 `combat-p1`**: **PASS** (`7/7 steps`, `screenshots=5`, `fuguErrors=0`)
- **Claude Sonnet 5.5 Visual QA**:
  - R1（P0:0 / P1:3）で通常斬り・実戦必殺・1人称の軌跡窓/撮影タイミングを検出 → 5クリップの軌跡窓・彩度・粒子サイズ・1人称スラッシュ位置・ピークフレーム捕捉を改善。
  - **R2 判定: PASS（P0: 0 / P1: 0 / P2: 8）** — 全 6 枚（[01-live-combo-slash-3p.png](2026-12-04-B-134-evidence-shots/real-client-p4/01-live-combo-slash-3p.png), [02-live-heavy-impact.png](2026-12-04-B-134-evidence-shots/real-client-p4/02-live-heavy-impact.png), [03-live-ult-cutin-3p.png](2026-12-04-B-134-evidence-shots/real-client-p4/03-live-ult-cutin-3p.png), [04-first-person-motion.png](2026-12-04-B-134-evidence-shots/real-client-p4/04-first-person-motion.png), [05-studio-ult-evolved.png](2026-12-04-B-134-evidence-shots/real-client-p4/05-studio-ult-evolved.png), [06-studio-just-dodge.png](2026-12-04-B-134-evidence-shots/real-client-p4/06-studio-just-dodge.png)）で 3D 三日月軌跡・ドットパーティクル・骨格ポーズ・実戦カットイン（`[STUDIO]` 非漏れ）・1人称スラッシュ・0.85x ボタンガイドを確認。

## 7. B-134b 追補（ウルト中全UI非表示 & MMO 式マウスドラッグ HUD レイアウト編集）
- **ウルトカットイン中の全 UI 非表示**: `CombatStudioOverlay` が 17 種の `VanillaHudElements` を `HudElementRegistry.replaceElement` でラップ＋`CombatHudOverlay` / `MoneyHudOverlay` / `SlotOddsHudOverlay` もカットイン中（`screen == null` 時）は自動非表示。
- **MMO 式ドラッグ＆ドロップ HUD 編集画面 (`CombatHudLayoutScreen`)**: `I` キー戦闘メニュー（`CombatMenuScreen`、`427x240` 小画面含む完全非重複）内の「`HUD配置・サイズ編集`」から起動。スキルバー（既定 85%）・操作ガイド（85%）・かかし DPS（90%）を透過グリッド上でマウス左ドラッグ自由配置（中央スナップ・Shift 解除・ホイール拡縮 50%〜130%・透明度 20%〜100%・左右中央プリセット・矢印微調整・`combat.properties` 永続化・ドラッグ中ゼロ I/O）。
- **最終 JAR**: `FuguCompanion-0.1.6-S9.jar`（`562,890 B`, SHA-256 `9B7864C097174F4362530C16AC0D79EC6FCFA525F03BCA62FD3C854EBC368553`, `botHits=0`）。
- **検証**: 単体テスト追加後 `fugu-companion-client` **81/81**・`fugu-companion-fabric` **61/61** PASS、独立 Patrol R2 **PASS（P0:0/P1:0/P2:0）**（[2026-12-04-B-134b-patrol-hud.md](2026-12-04-B-134b-patrol-hud.md)）、実クライアント `combat-p4`（7/7・実マウスドラッグ検証含む）**2回連続 PASS**＋`combat-p3`/`combat-p1` 回帰 PASS、Sonnet 5.5 Visual QA **PASS（P0:0/P1:0）**（[03-live-ult-cutin-3p.png](2026-12-04-B-134-evidence-shots/real-client-p4/03-live-ult-cutin-3p.png), [05-studio-ult-evolved.png](2026-12-04-B-134-evidence-shots/real-client-p4/05-studio-ult-evolved.png), [07-hud-layout-editor.png](2026-12-04-B-134-evidence-shots/real-client-p4/07-hud-layout-editor.png), [08-custom-hud-left-70pct.png](2026-12-04-B-134-evidence-shots/real-client-p4/08-custom-hud-left-70pct.png)）。
