# B-173 検証レポート: Fugu Raid 拡張（Tier 4 深淵・第 4 ボス・遭遇イベント 3 種・新戦術＆変異・パーティ MVP）

- **バッチ ID**: `B-173`
- **実施日**: 2026-12-06
- **作業ブランチ / レーン**: `feat/b173-raid-abyss-events`（`ses-b173-raid-abyss-events`、対象モジュール: `fugu-raid` 単独）
- **最終検証 JAR**: `FuguRaid-0.1.0-RAID.jar`（SHA-256: `2291B02C35DE9E9E8648E7DEC20C01354F869E6CE93CBE27D49973DE0EF5EC1E`）
- **総合判定**: **PASS（単体テスト 407/407・独立パトロール Round 3 `P0:0/P1:0/P2:0`・実 Paper ライブ検証 2 連続＋既存回帰・実クライアント OpenGL 2 連続・独立マルチモーダル Visual QA Round 3 すべて合格）**

---

## 1. 変更範囲とモジュール境界

- **編集・新設モジュール**: **`fugu-raid` のみ**（`fugu-companion-*`, `fugu-combat`, `fugu-villager-bridge`, `fugu-command-hub`, `fugu-core-plugin` 等への変更 **0 件**・並列他レーンと完全ゼロ競合）。
- **主な新設・変更ファイル**:
  - 新設（Production）: `RaidEncounterService.java`, `RaidPeddlerGui.java`, `RaidPeddlerHolder.java`, `RaidMvpTracker.java`
  - 新設（Tests）: `RaidAbyssBossAndMutatorTest.java`, `RaidEncounterAndPeddlerTest.java`, `RaidTacticalV2AndMvpTest.java`
  - 新設（Live Test）: `distribution/live-test/scenarios/b173-raid-abyss-events.mjs`
  - 変更: `FuguRaidPlugin.java`, `RaidTier.java`, `RaidFloorTheme.java`, `RaidMutator.java`, `RaidArtifactCatalog.java`, `RaidArtifactItems.java`, `RaidTreasureGenerator.java`, `RaidWave4LootPopulator.java`, `RaidRoomCatalog.java`, `RaidRoomTemplate.java`, `RaidRoomArchitecture.java`, `RaidDecorPlan.java`, `RaidDecorDisplayService.java`, `RaidBossArchetype.java`, `RaidBossService.java`, `RaidMobArchetype.java`, `RaidMobService.java`, `RaidDifficultyMath.java`, `RaidDownedService.java`, `RaidCombatSoftDep.java`, `RaidTacticalItems.java`, `RaidTacticalListener.java`, `RaidGimmickService.java`, `RaidRunService.java`, `RaidSessionGuardListener.java`, `RaidHudBridge.java`, `RaidLobbyGui.java`, `RaidStatsStore.java`, `RaidStatsGui.java`, `RaidCommand.java`, `RaidWorldService.java`, `distribution/live-test/scenarios/b149-raid-reborn.mjs`（4-Tier ロビー GUI の slot 10 対応）
- **安全境界確認**:
  - 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB/`playerdata`/`bags.yml`・`secrets/`・人間 OP 名・Discord 通知: **一切未接触**。
  - 外部契約完全後方互換: Companion HUD `FRH1` v1（wire `tier=3` ＋ `tierName="Tier 4 深淵"` / `floorCount=4`）、闇市ザン査定（wire `artifact_tier=4` ＋ `artifact_display_tier=5` ＋正確な `artifact_value_minor`）、`raid-stats.yml` v1 後方互換。

---

## 2. 単体テスト・網羅幾何検証（`50 suites / 407 tests / 0 failures`）

- **コマンド**: `.\gradlew.bat :fugu-raid:test :fugu-raid:jar --rerun-tasks --no-daemon`（`JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`）
- **結果**: **`BUILD SUCCESSFUL`** / `GRADLE_EXIT=0`
- **JUnit 集計**: **50 suites / 407 tests / 0 failures / 0 errors / 0 skipped**（完全ログ: `docs/audits/2026-12-06-B-173-gradle-test.log`）
- **主要テスト内訳**:
  - `RaidRoomCatalogTest`: 全 **53 テンプレート**（`ABYSS_SANCTUM` 13 種＋`VAULT_FORGE_SECONDARY_EXIT` 1 種追加）× 全接続パターン × 全サイズの **274,752 部屋網羅幾何検証**を不変条件無緩和で全 PASS。
  - `RaidAbyssBossAndMutatorTest` / `RaidTierTest` / `RaidArtifactCatalogTest`: Tier 4 数値（4F・30m・¥35,000・CD 45m・2〜3 変異・Tier 5 深淵遺物 5 種 ¥22k〜¥38k）・`VOID_SOVEREIGN`（HP 13,000・虚空テレポ斬り境界安全・重力引き寄せクランプ・P2 結晶柱 50% DR→5s 1.45x ブレイク窓・護衛完全清掃）・`FRH1` / 闇市ザン互換全 PASS。
  - `RaidEncounterAndPeddlerTest`: 迷宮の行商人（`RaidSessionGuardListener` 透過許可・未脱出鑑定品交換・在庫上限・重複防止）、呪いの黄金箱（65% 大当たり / 35% ミミック・鍵保護・開封状態整合・Display 清掃）、深層ハンター（脅威度 `>=60%`・1 周最大 1 回・+20% 倍率加算＋レイド鍵）全 PASS。
  - `RaidTacticalV2AndMvpTest`: 新変異 4 種（`BLOOD_MOON`/`TREASURE_FEVER`/`TIME_WARP`/`GLASS_CANNON`）・新戦術 3 種（`smoke_bomb`/`sonar_compass` 非スタック＆満杯保護/`revive_syringe`・`HAND->OFF_HAND` 二重発火防止）・`RaidMvpTracker`・4-Tier `RaidLobbyGui`（slots `10,12,14,16`）・`RaidStatsStore` v1 後方互換全 PASS。

---

## 3. 独立コードパトロール（`docs/audits/2026-12-06-B-173-patrol.md`）

| ラウンド | 対象 | 判定 | 件数 | 主な対応 |
|---|---|---|---|---|
| Round 1A / 1B | 初版全体（独立読取専用サブエージェント 2 系統） | FAIL | P0:2 / P1:7 / P2:6 | `RaidSessionGuardListener` の `RaidPeddlerHolder`/`WanderingTrader` 透過許可、`VOID_SOVEREIGN` テレポ＆P2 座標境界、ミミック鍵/Display/開封状態、ソナー非スタック保護、正バフ残留清掃、P2 護衛清掃、動的湧き変異適用、右手/左手二重発火防止を全修正＋回帰テスト追加 |
| Round 2 | R1 修正後全体（`ses_db668082fffe76vfTw5Y0kD74g`） | FAIL | P0:0 / P1:1 / P2:3 | `shutdown()` での正バフ清掃順序、`applyCasterDebuff` の `ABYSS_VOID_STALKER` 対象化、ボス撃破 MVP フォールバック、召喚ミニオンアリーナ境界制御を修正 |
| Round 3 | 最終版（`ses_db668082fffe76vfTw5Y0kD74g`） | **PASS** | **P0:0 / P1:0 / P2:0** | 全指摘解消・407 テスト再通過を確認 |

---

## 4. 実 Paper ライブ検証（最終 JAR `2291B02C...`）

### 4.1 新規 Tier 4 深淵＆遭遇シナリオ（`b173-raid-abyss-events` / 2 回連続 PASS）

| Run | Slot | Evidence ID | 判定 | Steps | `fuguVia` | 復元整合 |
|---|---|---|---|---|---|---|
| **Final Run 1** | `slot-3` | `20261206-142225-slot-3-p4304-b173-raid-abyss-events` | **PASS** | 5/5 | 0 | `properties/ops match=True`, `viaJarsRemoved=True` |
| **Final Run 2** | `slot-3` | `20261206-142536-slot-3-p31140-b173-raid-abyss-events` | **PASS** | 5/5 | 0 | `properties/ops match=True`, `viaJarsRemoved=True` |
| Pre-framing Run 1 | `slot-2` | `20261206-134533-slot-2-p25504-b173-raid-abyss-events` | PASS | 5/5 | 0 | `properties/ops match=True`, `viaJarsRemoved=True` |
| Pre-framing Run 2 | `slot-2` | `20261206-134708-slot-2-p26168-b173-raid-abyss-events` | PASS | 5/5 | 0 | `properties/ops match=True`, `viaJarsRemoved=True` |

- 実機確認項目: `/raid` 4-Tier ロビー GUI（slots `10,12,14,16`＋Tier 4 `NETHER_STAR`）、Tier 4 4F `ABYSS_SANCTUM`＋`ABYSS_BOSS_ARENA`＋カタログ `/53`、迷宮の行商人右クリック GUI＆物々交換（`応急回復キット ×2 ＋ スモークボム ×1`）、スモークボム発動、呪いの黄金箱 2 種（`JACKPOT`＋`MIMIC_SLAIN`）、4F ヴォイド・ソヴリン Phase 2 水晶柱破壊＆撃破＋秘伝スキル封印書 `2` 冊付与、MVP リザルト表示、終了後残留エンティティ `0`（`fugu_raid_encounter` / `fugu_raid_mob` / `fugu_raid_decor` すべて 0）。

### 4.2 既存 2-Bot レイド総合回帰（`b149-raid-reborn` / `slot-2`）

| Run | Evidence ID | 判定 | Steps | `fuguVia` | 復元整合 |
|---|---|---|---|---|---|
| **Regression** | `20261206-135049-slot-2-p28600-b149-raid-reborn` | **PASS** | 5/5 | 0 | `properties/ops match=True`, `viaJarsRemoved=True` |

---

## 5. 実クライアント OpenGL 自動検証（`raid-reborn` / `slot-2` / 2 回連続 PASS）

| Run | Evidence ID | 判定 | Screenshots | `fuguErrors` | `zeroOverlap` | 復元整合 |
|---|---|---|---|---|---|---|
| **Run 1** | `20261206-135615-slot-2-p20388-raid-reborn` | **PASS** | 6/6 (8/8 steps) | **0** | `true` | `restoreOk=true` |
| **Run 2** | `20261206-135740-slot-2-p35224-raid-reborn` | **PASS** | 6/6 (8/8 steps) | **0** | `true` | `restoreOk=true` |

---

## 6. 独立マルチモーダル Visual QA（`docs/audits/2026-12-06-B-173-visual-qa.md`）

- **Round 1（FAIL: `P0:0 / P1:2`）** → **Round 2（FAIL: `P0:1 / P1:3 / P2:3`）** → シナリオ側 viewer ウォームアップ＆撮影構図修正 → **Round 3 最終判定: PASS（P0: 0 / P1: 0 / P2: 6）**。
- 精選証拠スクショ（計 11 枚）:
  - 実クライアント OpenGL（`docs/audits/2026-12-06-B-173-evidence-shots/real-client/`）: `01-menu-with-raid.png`, `02-raid-lobby-gui.png`, `03-raid-hud-entrance.png`, `04-raid-lift-charging.png`, `05-raid-boss-arena-hud.png`, `06-raid-stats-gui.png`
  - 4F 深淵聖域・遭遇イベント（`docs/audits/2026-12-06-B-173-evidence-shots/abyss-events/`）: `01-peddler-npc.png`, `02-treasure-mimic-encounter.png`, `03-4f-abyss-sanctum-room.png`, `04-4f-abyss-exit.png`, `05-4f-void-sovereign-arena.png`

---

## 7. 残存確認事項（人間確認）

- 自動テスト・独立パトロール・実機ライブ検証・実クライアント OpenGL 撮影・独立マルチモーダル Visual QA はすべて合格済み。実プレイでの Tier 4 深淵の戦闘テンポ（ヴォイド・ソヴリン Phase 2 水晶柱破壊・重力パルス・虚空テレポ斬り）および行商人・黄金箱・ソナー・スモークボムの手触り・経済バランス感は人間プレイにて最終確認予定。
