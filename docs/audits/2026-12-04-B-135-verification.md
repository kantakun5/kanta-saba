# B-135 検証結果: Fugu Combat Reborn Phase 5（全 6 戦闘職体制 — ハンター・ウォーリアー・メイジ・アサシン・プリースト・ネクロマンサー）

- **検証日**: 2026-12-04
- **判定**: **PASS**（全自動単体テスト 265/265・96/96 モーション JSON SHA-256 完全一致・独立 Patrol 両系統 PASS・Web 3D Studio 全 96 クリップ PASS・検証サーバー 2-Bot `combat-reborn-p5` 2 回連続 PASS＋`combat-reborn-p4` 回帰 PASS・実 Minecraft 26.2 クライアント `combat-p5` 2 回連続 PASS＋`combat-p4` 回帰 PASS・Claude Sonnet 5.5 目視 Visual QA PASS）
- **本番サーバー (`26.2 - コピー`)**: **未変更**（検証サーバー `26.2` ポート `1123` と `%APPDATA%\.minecraft\mods\` のみ更新。旧版は `26.2\plugin-backups\20261204-pre-b135\` へ退避済み）

---

## 1. 成果物 & ビルド整合性
- **全 6 戦闘職カタログ**: `HUNTER`（既存・100% 互換維持）/ `WARRIOR` / `MAGE`（回復結界あり） / `ASSASSIN` / `PRIEST` / `NECROMANCER`（旧未実装 `FARMER`/`MINER` 刷新）
  - **合計 48 スキル・48 進化・全 48 スキル Tier I/II/III 固有効果・全 6 属性マッピング**。
  - **職別ロードアウト保存/復元 (`jobLoadouts` / `jobLoadoutUids`)** ＆ **職別スターター受取済みフラグ (`starterClaimedJobs`)** を `players.yml` に後方互換で永続化。
  - **武器対応拡張 (`WeaponPowerMath`)**: 杖（`BLAZE_ROD`/`BREEZE_ROD`）・魔導書（`BOOK`/`ENCHANTED_BOOK`）・鎌（`*_HOE`）を追加。
- **単一ソース 60fps モーション JSON（全 96 クリップ = 6 職 × 16 クリップ）**:
  - `distribution/combat-studio/motions/*.json` ↔ `fugu-companion-client/src/main/resources/fugu-companion/motions/*.json`：**96/96 SHA-256 完全一致**
  - `MotionTimelineLibrary.BUNDLED_CLIP_IDS`（96件）↔ `CombatStudioService.CANONICAL_CLIPS`（96件）：順序付き 1:1 一致
- **ビルド JAR & Bot 隔離**:
  - `FuguCombat-0.1.0-COMBAT.jar`: `485,405 bytes`
  - `FuguMobBridge-0.1.0-S1.jar`: `50,833 bytes`（`fugu_combat_minion` を敵用 HP 名札対象から除外）
  - `FuguCompanion-0.1.6-S9.jar`: `671,500 bytes`、`jar tf` での `bot/`・`Scenario` 混入 **0 件**
- **プロトコル互換**: `HelloC2S (0.1.0)`・`fugu:media_*`・`FCS1 v1`・`FCI1 v1`・`FCM1 v1`・`FCA1 v1` 完全無変更。

---

## 2. 単体テスト（合計 265/265 PASS）
- ログ: [2026-12-04-B-135-gradle-test.log](2026-12-04-B-135-gradle-test.log)
  - `:fugu-combat:test`: **111/111 PASS**（26 suites、0 failures / 0 errors）
  - `:fugu-companion-client:test`: **84/84 PASS**（25 suites、96/96 SHA-256 & `pixel_burst` 検証含む）
  - `:fugu-companion-fabric:test`: **61/61 PASS**（10 suites）
  - `:fugu-mob-bridge:test`: **9/9 PASS**（4 suites、`necroMinionIsNotTreatedAsEnemy` 含む）

---

## 3. 独立コードパトロール（`agy-neon`・2 系統）
- **Patrol A（サーバー側 `fugu-combat`）**: [2026-12-04-B-135-patrol-server.md](2026-12-04-B-135-patrol-server.md)
  - Round 1 で **P0×3**（鍛冶一括分解の他職ロードアウト保護漏れ・スターター無限分解増殖・棘ダメージ同期再帰）＋ **P1×6**（安全テレポート・ミニオン誤爆隔離・転職/死亡時クリア・他職サブステ遮断・全 40 新スキル Tier 固有効果実装）を検出・全修正。
  - **Round 2 判定: PASS（P0: 0 / P1: 0 / P2: 2）**。
- **Patrol B（クライアント・96 モーション・Web Studio）**: [2026-12-04-B-135-patrol-client.md](2026-12-04-B-135-patrol-client.md)
  - **判定: PASS（P0: 0 / P1: 0 / P2: 5）**（指摘された P2 全 5 件も Lane C で解消済み）。

---

## 4. 実機テストで発見＆修正した重要不具合
1. **Paper 26.2 吸収バリア上限 (`MAX_ABSORPTION=0`)**: 生 `setAbsorptionAmount()` が 0 にクランプされていたのを、`SkillService.grantAbsorptionShield`（`PotionEffectType.ABSORPTION` 併用）へ全 10 箇所統一して完治。
2. **`FuguMobBridge` と死霊従者名札の競合**: `HealthNametag.isEnemy` が `fugu_combat_minion` を敵扱いし `死霊従者` 名札を `❤ 24/24` で上書きしていたのを、`FuguMobBridge` 側除外＋`NecroMinionManager` 側防御再設定で完治。

---

## 5. 自動実機検証（Web Studio / 2-Bot サーバーライブ / 実 Minecraft 26.2 クライアント）
- **Web 3D モーションスタジオ (`node distribution/combat-studio/verify-studio.mjs`)**: **ALL CHECKS PASSED**（全 6 職 96 クリップ・`#jobFilterSelect`・7 種武器メッシュ `CROSSBOW/SWORD/AXE/STAFF/DAGGER/MACE/SCYTHE`・コンソールエラー 0）。
- **検証サーバー 2-Bot ライブテスト (`live-test.ps1`)**:
  - `combat-reborn-p5` **2 回連続 PASS（8/8 ステップ、`fuguVia=0`）**: `20261204-131240-combat-reborn-p5.json` / `20261204-132938-combat-reborn-p5.json`（6 職切替＆ロードアウト保持・ウォーリアー吸収盾＆必殺・メイジ属性反応＆聖域回復＆メテオ・アサシン背後＆毒起爆＆必殺・プリースト `fugubot2` 味方回復＆イージス＆ソウル獲得＆必殺・ネクロマンサー死霊召喚＆プレイヤー無害＆生活モード完全消滅）。
  - `combat-reborn-p4` **回帰 PASS（5/5 ステップ、`fuguVia=0`）**: `20261204-133753-combat-reborn-p4.json`。
- **実 Minecraft 26.2 クライアント Bot (`real-client-test.ps1`)**:
  - `combat-p5` **2 回連続 PASS（8/8 ステップ・7 枚撮影・`fuguErrors=0`、3D 軌跡 15,984 クワッド・ドット粒子 12,244 個・死霊従者 4 体召喚＆生活モード完全消滅）**。
  - `combat-p4` **回帰 PASS（8/8 撮影・MMO HUD ドラッグ編集＆ウルト全 UI 非表示含む、`fuguErrors=0`）**。
  - 終了後確認: `PORT1123=0 JAVAW=0`（残留プロセス 0、`server.properties` / `ops.json` SHA-256 完全一致）。
- **Claude Sonnet 5.5 独立目視 Visual QA（実機 7 枚）**:
  - **判定: PASS（P0: 0 / P1: 0）** — 証拠スクショ一式: `docs/audits/2026-12-04-B-135-evidence-shots/real-client-p5/`
    1. [01-class-gui-6jobs.png](2026-12-04-B-135-evidence-shots/real-client-p5/01-class-gui-6jobs.png)
    2. [02-warrior-cleave-and-ult.png](2026-12-04-B-135-evidence-shots/real-client-p5/02-warrior-cleave-and-ult.png)
    3. [03-mage-sanctuary-heal.png](2026-12-04-B-135-evidence-shots/real-client-p5/03-mage-sanctuary-heal.png)
    4. [04-mage-ult-meteor.png](2026-12-04-B-135-evidence-shots/real-client-p5/04-mage-ult-meteor.png)
    5. [05-assassin-shadow-flurry.png](2026-12-04-B-135-evidence-shots/real-client-p5/05-assassin-shadow-flurry.png)
    6. [06-priest-ult-seraphim.png](2026-12-04-B-135-evidence-shots/real-client-p5/06-priest-ult-seraphim.png)
    7. [07-necromancer-summon-ult.png](2026-12-04-B-135-evidence-shots/real-client-p5/07-necromancer-summon-ult.png)
- **ユーザー帰宅後の実機手触り確認手順書**: [USER-REAL-CLIENT-TEST-CHECKLIST.md](../ops/USER-REAL-CLIENT-TEST-CHECKLIST.md)（未実施・帰宅後に確認）。
