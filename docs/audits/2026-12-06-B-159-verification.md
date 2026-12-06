# B-159 検証レポート: レイドダンジョン建築・装飾・ギミック視覚演出＆Display Entity 豪華刷新

- **バッチ ID**: `B-159`
- **実施日**: 2026-12-06
- **作業ブランチ / レーン**: `feat/b159-raid-decor`（`ses-b159-raid-decor`、対象モジュール: `fugu-raid` 単独）
- **最終検証 JAR**: `FuguRaid-0.1.0-RAID.jar`（SHA-256: `8D46CC7C49A0A390FA7862FC887AC7254F5681DE6DD4ED2D8C2C1C3FC33EA846`）
- **総合判定**: **PASS（全自動検証・独立コードパトロール・実クライアント OpenGL 2 連続・独立マルチモーダル Visual QA すべて合格）**

---

## 1. 変更範囲とモジュール境界

- **編集・新設モジュール**: `fugu-raid` のみ（`fugu-companion-*`, `fugu-combat`, `fugu-villager-bridge`, `fugu-command-hub`, `fugu-core-plugin` 等への変更 **0 件**）。
- **主な新設・変更ファイル**:
  - 新設: `RaidRoomArchitecture.java`, `RaidDecorPlan.java`, `RaidDecorDisplayService.java`, `RaidRoomArchitectureTest.java`, `RaidDecorPlanAndServiceTest.java`, `distribution/live-test/scenarios/b159-raid-decor-tour.mjs`
  - 変更: `FuguRaidPlugin.java`, `RaidRoomTemplate.java`, `RaidWorldService.java`, `RaidRunService.java`, `RaidGimmickService.java`, `RaidLiftService.java`, `RaidBossService.java`
- **安全境界確認**:
  - 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/pins.json`・本番 Gateway/playit・本番 DB/`playerdata`/`bags.yml`・`secrets/`・`ai-worker/`: **一切未接触**。
  - `companion-required: false` 維持、`FuguGachaTickets.zip` コミット対象外。

---

## 2. 単体テスト・網羅幾何検証（`47 suites / 396 tests / 0 failures`）

- **コマンド**: `.\gradlew.bat :fugu-raid:cleanTest :fugu-raid:test :fugu-raid:jar --no-daemon`（`JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`）
- **結果**: **`BUILD SUCCESSFUL in 34s`** / `GRADLE_EXIT=0`
- **JUnit 集計**: **47 suites / 396 tests / 0 failures / 0 errors / 0 skipped**（完全ログ: `docs/audits/2026-12-06-B-159-gradle-test.log`）
- **主要テスト内訳**:
  - `RaidRoomCatalogTest`: 全 39 テンプレート × 全接続パターン × 全サイズの **202,176 部屋網羅幾何チェック**を不変条件無緩和で全 PASS（6 面封鎖・P0 通路・チェスト/モブ導線・ボイド透け防止・`FORBIDDEN_MATERIALS`）。
  - `RaidBossArenaTest`: ボスアリーナ中央 5×5 `ly=1..7 AIR`・4 柱対称・安全境界全 PASS。
  - `RaidRoomArchitectureTest`（新設）: 3 テーマ別建築ディテール・ドアアーチ＆門柱・高天井コーベル/シャンデリア・特別部屋（エントランス/リフト鎖シャフト/脱出キャノピー）・3 テーマ別ボスアリーナ D4 完全 4 回対称性・決定論性全 PASS。
  - `RaidDecorPlanAndServiceTest`（新設）: Display 上限キャップ（部屋別 10/12/20・全体 `<=320`）・3D 外接ボックス非埋没/非干渉・BMP 記号限定（非 BMP サロゲートペア 0）・チャンクチケット取得/解放・`EntitiesLoadEvent` 掃討・無人 `/raid rebuild` ガード・例外縮退時のラン起動継続・ギミック/宝箱ライブ切替・完全掃除全 PASS。

---

## 3. 独立コードパトロール（`docs/audits/2026-12-06-B-159-patrol.md`）

| ラウンド | 対象 | 判定 | 件数 | 主な対応 |
|---|---|---|---|---|
| Round 1 | Wave 1A + 1B 初版 | FAIL | P0:0 / P1:5 / P2:8 | チャンクチケット＆`EntitiesLoadEvent`、無人 rebuild 停止、例外縮退、ボス炉心/銘板/4 柱 3D 分離、ボス部屋対称性、BMP 統一等 |
| Round 2 | R1 修正後全体 | **PASS** | P0:0 / P1:0 / P2:2 | 全 P1×5・P2×7 解消、396 テスト独立再実行 PASS |
| Round 2.5 | Visual QA ポリッシュ差分 | FAIL | P0:0 / P1:1 / P2:2 | Java 4 ファイル全 PASS、`b159-raid-decor-tour.mjs` の資金付与コマンド修正 |
| Round 2.6 | 最終ポリッシュ差分 | **PASS** | **P0:0 / P1:0 / P2:0** | 深夜固定 `18_000L`・黄色太字衝撃波・D4 床対称・入口 3D 離間・ツアー安全座標すべて PASS |

---

## 4. 実 Paper 2-Bot ライブ検証（`slot-1` / 最終 JAR `8D46CC7C...`）

### 4.1 3 階層建築ツアー（`b159-raid-decor-tour` / Tier 2 3F）

| Run | Evidence ID | 判定 | Steps | `fuguVia` | `sky_px` | 復元整合 |
|---|---|---|---|---|---|---|
| Tour Final | `20261206-112354-custom-p11068-b159-raid-decor-tour` | **PASS** | 5/5 (6 shots) | 0 | **0 (全 6 枚)** | `properties/ops match=True`, `viaJarsRemoved=True` |
| Tour R2 | `20261206-110906-custom-p19264-b159-raid-decor-tour` | **PASS** | 5/5 (5 shots) | 0 | **0 (全 5 枚)** | `properties/ops match=True`, `viaJarsRemoved=True` |

### 4.2 レイド総合回帰（`b149-raid-reborn` / 2 回連続 PASS）

| Run | Evidence ID | 判定 | Steps | `fuguVia` | Displays / 合成性能 | 復元整合 |
|---|---|---|---|---|---|---|
| **Run 1** | `20261206-112510-custom-p39652-b149-raid-reborn` | **PASS** | 5/5 | 0 | `displays=84/84` | `properties/ops match=True`, `viaJarsRemoved=True` |
| **Run 2** | `20261206-112656-custom-p36028-b149-raid-reborn` | **PASS** | 5/5 | 0 | `displays=84/84`, `synthMs=49ms`, `applyMs=48ms`, `ticks=19`, `maxTickMs=3.96ms` | `properties/ops match=True`, `viaJarsRemoved=True` |

- 全 BlockData（`minecraft:iron_chain[axis=y]`, `minecraft:waxed_copper_bulb[lit=true]` 等）が実 Paper 26.2-87 上でエラー 0 件で配置完了。
- 終了時 `PORT_LISTENERS=0`、リース解放済み。

---

## 5. 実クライアント OpenGL 自動検証（`raid-reborn` / 2 回連続 PASS）

| Run | Evidence ID | 判定 | Screenshots | `fuguErrors` | `zeroOverlap` | `sky_px` | 復元整合 |
|---|---|---|---|---|---|---|---|
| **Run 1** | `20261206-112047-custom-p16340-raid-reborn` | **PASS** | 6/6 | **0** | `true` | **0 (全 6 枚)** | `properties/ops match=True` |
| **Run 2** | `20261206-112220-custom-p36260-raid-reborn` | **PASS** | 6/6 | **0** | `true` | **0 (全 6 枚)** | `properties/ops match=True` |

---

## 6. 独立マルチモーダル Visual QA（`docs/audits/2026-12-06-B-159-visual-qa.md`）

- **Phase 1（FAIL: `P0:0 / P1:1 / P2:3`）** → 入口初期視点が閉壁向きだった点・ボス床コントラスト・リフト粒子密度を特定しコード改善。
- **Round 2（FAIL: `P0:0 / P1:2`）** → 突入 12 tick 目の隣接チャンク端に昼空色（`world.setTime(6_000L)`）が映る点および赤衝撃波文字のコントラスト不足を特定し、`18_000L` 深夜固定＋黄色太字衝撃波＋暗色ボス床へ改善。
- **Round 3 最終判定**: **PASS（P0: 0 / P1: 0 / P2: 2）**
  - 実クライアント OpenGL 6 枚（＋Run 1 衝撃波捕捉 1 枚）＋ 3 階層建築ツアー 6 枚の全精選ショットで、青空漏れ 0（定量 `sky_px=0` 全 23 枚）・Display 埋没 0・文字化け/豆腐 0・GUI 回帰 0 を確認。

### 精選証拠スクリーンショット一覧

- 実クライアント OpenGL（`docs/audits/2026-12-06-B-159-evidence-shots/real-client/`）:
  - `01-menu-with-raid.png` — `/menu` レイド導線（回帰 0）
  - `02-raid-lobby-gui.png` — `/raid` ロビー GUI（回帰 0）
  - `03-raid-hud-entrance.png` — 1F エントランス（扉アーチ＆装飾柱・天井ランタン・回転銅電球コア・壁の剣 ItemDisplay・`[ 1F 産業地下施設 ]` 銘板・暗黒奥行き）
  - `04-raid-lift-charging.png` — 1F リフト起動中（台座・コア・適正パーティクル・防衛 HUD）
  - `05-raid-boss-arena-hud.png` — ボスアリーナ（暗色磨き石＆金斑床・5 点照明ノード・赤字ボス領域銘板・ボスバー）
  - `05b-raid-boss-arena-shockwave.png` — ボスアリーナ衝撃波（高コントラスト黄色太字 `⚠ アイアン・ウォーデンの衝撃波！` 捕捉）
  - `06-raid-stats-gui.png` — 戦績・ランキング GUI（回帰 0）
- 3 階層建築ツアー（`docs/audits/2026-12-06-B-159-evidence-shots/decor-tour/`）:
  - `01-1f-facility-arch-chandelier.png` — 1F 産業地下施設 アーチ＆天井梁＆シャンデリア
  - `02-1f-elevator-chain-shaft.png` — 1F エレベーター 4 本鎖シャフト＆天井発光枠
  - `03-2f-archive-library-decor.png` — 2F 古書庫 両壁多段本棚＆ソウルランタン＆木梁＆クモの巣
  - `04-3f-vault-boss-capitals-octagon.png` — 3F 炉心玉座ボスアリーナ 暗色黒曜/金床＆天井リング＆4 柱対称
  - `05-3f-boss-pillar-capital-closeup.png` — 3F ボス柱頭＆壁接続斜め梁（フライングバットレス）近接
  - `06-3f-exit-beacon-canopy.png` — 3F 脱出室 プリズマリン＆チェーン＆金枠キャノピー

---

## 7. 残存確認事項（人間確認）

- 自動検証・実クライアント OpenGL 撮影・独立マルチモーダル Visual QA はすべて PASS 済み。実プレイでの照明の雰囲気・10-tick 補間回転アニメの滑らかさ・環境音ボリューム感の最終手触り確認は人間プレイにて確認予定。
