# B-131（Phase 1）検証結果・証拠一覧

- 実施日: 2026-12-03
- 指揮官: Gemini 4 Neon / 実装: Gemini 4 Hydrogen（Lane A/B 並列） / 独立検証: パトロール（Gemini 4 Neon）
- 対象環境: 検証サーバー `C:\Users\12100f\Desktop\26.2`（本番 `26.2 - コピー`・秘密・プレイヤー DB 未変更）

---

## 1. クリーンビルド＆単体テスト結果（全 177 件 PASS）

- 生ログ: `docs/audits/2026-12-03-B-131-gradle-test.log`（`BUILD SUCCESSFUL in 19s`）
- 独立パトロール報告書:
  - Lane A（Paper）: `docs/audits/2026-12-03-B-131-patrol-lane-a.md` — **PASS（2回目・P0: 0 / P1: 0）**
  - Lane B（Companion）: `docs/audits/2026-12-03-B-131-patrol-lane-b.md` — **PASS（2回目・P0: 0 / P1: 0）**

| モジュール | テスト数 | 失敗 | スキップ | 成果物 JAR |
|---|---:|---:|---:|---|
| `fugu-combat` | 53 | 0 | 0 | `FuguCombat-0.1.0-COMBAT.jar`（222,113 bytes） |
| `fugu-command-hub` | 30 | 0 | 0 | `FuguCommandHub-0.1.0-HUB.jar`（56,189 bytes） |
| `fugu-companion-client` | 46 | 0 | 0 | `FuguCompanionClient.jar` |
| `fugu-companion-fabric` | 48 | 0 | 0 | `FuguCompanion-0.1.6-S9.jar`（372,717 bytes、実クライアント修正後） |
| **合計** | **177** | **0** | **0** | **すべて生成成功** |

---

## 2. 検証サーバー実機ライブテスト結果（ボット＋スクショ証拠あり＝検証済み）

配置先（検証のみ）:
- `C:\Users\12100f\Desktop\26.2\plugins\FuguCombat.jar`（SHA256 `50D6CC218CC88051A7E2C7BDB37016536A1BA6A743BDEF1167AC717E9E10B318`、旧 JAR は `plugin-backups\FuguCombat.jar.bak-20261203-before-b131` へ退避）
- `C:\Users\12100f\Desktop\26.2\client-mods\FuguCompanion-B131-combat.jar` および `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar`（SHA256 `F3A86A3486FAACD1EC9D9B5364B162C60A0D756699D6A9A99DD8D5B93126252A`、372,717 bytes、`jar tf` で `clientBot` 混入 0 件を確認済み）
  - ※ `26.2\plugins\FuguCommandHub.jar`（144KB）および `26.2\client-mods\FuguCompanion.jar`（1.1MB）は別ブランチ `b130-b132-complete`（`FuguJukebox` 等を含む）から同日 18:26 に配置された JAR が入っていたため、他ブランチ成果物を上書きせず保護しました。

| シナリオ | 回数 | 結果 | 主な実測値 | 証拠 JSON |
|---|---|---|---|---|
| `combat-reborn-p1` | 1回目 | **PASS (8/8)** | 仮想倉庫 4→5、紙 0、生活↔戦闘切替 OK、かかし不死 `hp=1024 dps=6.7`、剣のみ Ult `100.0→79.6 (-20.4)`、`fuguOrViaError=0` | `distribution/spikes/evidence/live-test/20261203-215052-combat-reborn-p1.json` |
| `combat-reborn-p1` | 2回目 | **PASS (8/8)** | 仮想倉庫 5→6、紙 0、生活↔戦闘切替 OK、かかし不死 `hp=1024 dps=6.7`、剣のみ Ult `100.0→79.6 (-20.4)`、`fuguOrViaError=0` | `distribution/spikes/evidence/live-test/20261203-215406-combat-reborn-p1.json` |
| `hunter-p2-forge`（既存回帰） | 1回 | **PASS (8/8)** | 証12→Lv5（レア固有1保持）→進化「連弩」→5連射 `100.0→69.6`、`fuguOrViaError=0` | `distribution/spikes/evidence/live-test/20261203-214827-hunter-p2-forge.json` |
| `hunter-p1-fixes`（既存回帰） | 1回 | **PASS (9/9)** | 罠出血・印・Ult CD短縮・雨・バックステップ全件 PASS、`fuguOrViaError=0` | `distribution/spikes/evidence/live-test/20261203-214949-hunter-p1-fixes.json` |

### スクリーンショット証拠（2回目 2026-12-03 21:56 JST、同階層 `docs/audits/2026-12-03-B-131-evidence-shots/` へ保存）

| ファイル | 撮影日時 | サイズ | 対応手順 |
|---|---|---:|---|
| `2026-12-03-B-131-evidence-shots/01-01-dummy-placed.png` | 2026-12-03 21:56:24 | 91,093 B | `/combat dummy` → ブロック設置型「訓練かかし」を石床上へ設置した直後 |
| `2026-12-03-B-131-evidence-shots/02-02-dummy-dps.png` | 2026-12-03 21:56:34 | 92,658 B | ダイヤ剣＋`/fuguskill 1`（連射）命中後（破壊されず生存・`DPS 6.7` ホログラム表示） |
| `2026-12-03-B-131-evidence-shots/03-03-combat-skill-cast.png` | 2026-12-03 21:56:56 | 85,012 B | クロスボウ非所持（剣のみ）状態で Ravager へ Ult（3波斉射）発動直後 |

---

## 3. 実 Minecraft 26.2 Fabric クライアント Bot 検証＆スクショ目視監査（2回連続 PASS）

本番配布 JAR へ 1 バイトも混入しない独立 `clientBot` ソースセット（`:fugu-companion-fabric:runClientBot`）と安全オーケストレーター（`distribution/scripts/real-client-test.ps1`）を構築し、実際の Minecraft 26.2 + Fabric + `FuguCompanion` を起動して検証サーバー `127.0.0.1:1123` へ接続・全 7 ステップ自動検証＋実 OpenGL スクショ 5 枚撮影を実施した。

### 実クライアント Bot で発見・修正した実機バグ＆UI改善
1. **訓練かかし右クリック重撃バグ修正**（`MinecraftCombatInputMixin`）: かかし `ArmorStand` 照準時に通常右クリックで重撃（`HEAVY`）、シフト＋右クリックで回収となるよう修正。
2. **戦闘モード中 `L` キー進捗誤爆バグ修正**（`MinecraftCombatInputMixin` / `FuguCompanionClient`）: 実クライアント Bot の `L` 押下で `AdvancementsScreen` が開く競合を検出し、`COMBAT` モード中の `keyAdvancements`/`keySocialInteractions` 抑制と `combatShoulderKey` の戦闘モード限定を実装。
3. **実機スクショ目視監査（Sonnet）による UI 重なり 3 点解消**:
   - 通常インベ「⚔ 戦闘画面」ボタンをポーション効果カードと非干渉な**インベ右上の上辺タブ位置**（`btn=(334,75,74x20)`）へ移動。
   - 戦闘 HUD（魂ゲージ＋7 枠スキルバー）へ高不透明ダークカード背景・枠幅拡大（30–38px）を適用しチャット透過を解消、キーヒントを等倍（1.0x）くっきりフォントへ変更。
   - 右上かかし DPS パネルをトースト帯の下（`y=72`）・等倍高不透明カードへ変更、戦闘画面の背景不透明度・コントラストを改善。

### 修正後の最終ラン結果（2 回連続 PASS）

| ラン | 結果 | 実測値（実 MC 26.2 クライアント計測） | 証拠ディレクトリ |
|---|---|---|---|
| 1回目 | **PASS (7/7)** | `lifeFov=70.00` / `combatFov=100.00` / `btn=(334,75,74x20) topEdge=true` / `shoulder=LEFT`（進捗誤爆なし） / `Q/E/F` バニラ抑止 / `HEAVY` 単独命中＋`hits=3 dps=4.66 maxHit=11.20` / `fuguErrors=0` / SHA-256復元一致 | `distribution/spikes/evidence/real-client/20261203-233832-combat-p1/` |
| 2回目 | **PASS (7/7)** | 同全 7 ステップ再現 PASS（`lifeFov=70.00`, `combatFov=100.00`, `hits=3 dps=4.66 maxHit=11.20`, `fuguErrors=0`, `forceload remove`, SHA-256復元一致） | `distribution/spikes/evidence/real-client/20261203-233942-combat-p1/` |

### 実機 OpenGL スクリーンショット証拠（`docs/audits/2026-12-03-B-131-real-client-shots/`、1280×720）

| ファイル | サイズ | 目視監査結果（Sonnet 再確認: P0: 0 / P1: 0 — PASS） |
|---|---:|---|
| `01-inventory-combat-tab.png` | 234,341 B | 通常インベ上辺右寄りに「⚔ 戦闘画面」配置、右のポーション効果カードと 5px 離れ非干渉 |
| `02-combat-menu-3d-pose.png` | 175,576 B | 3 カラム整列、左に 3D 自スキン武器ポーズ＋ドラッグ回転、中央スキル 6 枠＆白文字ステ良好 |
| `03-life-mode-hud.png` | 454,678 B | 一人称視点（FOV 70°）、左下に `[生活] [G] 戦闘へ` チップ、残高 HUD 正常 |
| `04-combat-mode-3rdperson-hud.png` | 463,017 B | 三人称背面視点（FOV 100°）、不透明カードでチャット透過解消、等倍キーヒント漢字くっきり |
| `05-combat-dummy-dps-hud.png` | 501,721 B | 訓練かかし生存＋ホログラム、右上橙枠 DPS パネル（`5s DPS: 4.7 / 累計: 23 / 最大: 11 / ヒット数: 3`）くっきり表示 |

- 独立パトロール（Gemini 4 Neon）による Bot・Mixin 変更監査: **PASS（P0: 0 / P1: 0、P2 5 件もすべて反映済み）**。
