# B-132 (Phase 2: 大型強化ツリー合体＆やり込み完成) 検証レポート

- 実施日: 2026-12-04
- 親計画: `C:\Users\12100f\.opencode\plan\FUGU-COMBAT-REBORN-PLAN.md`（Phase 2）
- バッチ計画書: `docs/batches/B-132-COMBAT-REBORN-P2.md`
- 対象環境: 検証サーバー `C:\Users\12100f\Desktop\26.2`（Paper 26.2-87 / `127.0.0.1:1123`）＋ 実 Minecraft 26.2 Fabric クライアント Bot
- 最終判定: **PASS（Phase 2 完了・本番未変更）**

---

## 1. クリーンビルド＆単体テスト（292/292 PASS）

- 実行ログ: `docs/audits/2026-12-04-B-132-gradle-test.log`
- 環境: `JAVA_HOME=C:\fugu-work\tools\jdk-25` / `GRADLE_USER_HOME=C:\gradle-home-fugu`

| モジュール | テスト数 | 失敗 | エラー | スキップ | 判定 |
|---|---:|---:|---:|---:|---|
| `:fugu-rpg` | 86 | 0 | 0 | 0 | PASS |
| `:fugu-combat` | 82 | 0 | 0 | 0 | PASS |
| `:fugu-command-hub` | 30 | 0 | 0 | 0 | PASS |
| `:fugu-companion-client` | 46 | 0 | 0 | 0 | PASS |
| `:fugu-companion-fabric` | 48 | 0 | 0 | 0 | PASS |
| **合計** | **292** | **0** | **0** | **0** | **PASS** |

### ビルド成果物＆ステージング記録

| 成果物 | サイズ | SHA-256 | 配置先 |
|---|---:|---|---|
| `FuguCombat-0.1.0-COMBAT.jar` | 311,655 B | `F30F27650B6504531A720E647A1B6B6F69CCB3B22B9061E1B76E3A2ABCCEC771` | `26.2\plugins\FuguCombat.jar` |
| `FuguRpg-0.1.0-S8.jar` | 248,540 B | `645F5AD3B9733F3BE16CFAB21DA5313AE37C618F94FBFE90A2FA7891468A7A69` | `26.2\plugins\FuguRpg.jar` |
| `FuguCompanion-0.1.6-S9.jar` | 372,805 B | `9A9BA332BA9F2B4418DB6A3B58EBABBA32151D09BEF8CC90E77494BF3977535C` | `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` / `26.2\client-mods\FuguCompanion-B132-combat.jar` |

- `jar tf FuguCompanion-0.1.6-S9.jar`: **98 エントリ中 `bot` / `clientBot` 混入 0 件**。
- 事前バックアップ: `26.2\plugin-backups\20261204-pre-b132\FuguCombat.jar`（B-131版）・`FuguRpg.jar`（18:26版、`RpgHubPanelProvider`/`HuntSettlementStore` 入り）。`26.2\plugins\FuguCommandHub.jar` と `26.2\client-mods\FuguCompanion.jar` は未変更。

---

## 2. 独立パトロール監査（`agy-neon`・2ラウンド）

- 前半（`fugu-rpg` 委譲・29ノードツリー・無損失移行・クリーンアップ）: `docs/audits/2026-12-04-B-132-patrol-tree-rpg.md`
  - Round 1: P0:0 / P1:6 / P2:7 → 全 P1 および主要 P2 を修正
  - Round 2: **PASS（P0: 0 / P1: 0 / P2: 5 非ブロッカー）**
- 後半（鍛冶拡張・全8進化・6属性/4反応・コンボマクロ・Companion連携）: `docs/audits/2026-12-04-B-132-patrol-forge-combat.md`
  - Round 1: P0:0 / P1:4 / P2:7 → 全 P1 および主要 P2 を修正
  - Round 2: **PASS（P0: 0 / P1: 0 / P2: 2 非ブロッカー）**

---

## 3. 検証サーバー ライブテスト（`live-test.ps1`）

| シナリオ | 実行ID | ステップ | `fuguOrViaError` | `properties`/`ops` SHA-256復元 | 判定 |
|---|---|---:|---:|---|---|
| `combat-reborn-p2`（1回目） | `20261204-010304-combat-reborn-p2` | 6/6 | 0 | 一致 (`True`) | **PASS** |
| `combat-reborn-p2`（2回目） | `20261204-010911-combat-reborn-p2` | 6/6 | 0 | 一致 (`True`) | **PASS** |
| `combat-reborn-p2`（3回目・cleanup復元付） | `20261204-012501-combat-reborn-p2` | 6/6 | 0 | 一致 (`True`) | **PASS** |
| `combat-reborn-p1`（回帰） | `20261204-013102-combat-reborn-p1` | 8/8 | 0 | 一致 (`True`) | **PASS** |
| `hunter-p2-forge`（回帰） | `20261204-013358-hunter-p2-forge` | 8/8 | 0 | 一致 (`True`) | **PASS** |
| `hunter-p1-fixes`（回帰） | `20261204-013429-hunter-p1-fixes` | 9/9 | 0 | 一致 (`True`) | **PASS** |

### `combat-reborn-p2` 実測ハイライト
- **29ノード統合ツリー＆リスペック＆生活スキル遮断**: `戦闘XP +5000`、`hunter_quick → hunter_ranged → hunter_crit → hunter_sniper` 習得、`hunter_barrage` 排他分岐拒否、`死線の射手` 習得、戦闘外無料リセット（全SP返還）、`ATK01 鋭利` 習得、戦闘モード中 `/js1` 遮断（`[JobSkill] 戦闘モード中は生活職スキルを使えません`）。
- **スキル鍛冶拡張＆全8進化**: `投網` ロック → コモン一括分解（ロック個体は保護しつつ3個分解＋証+3）→ `投網` レア昇格（証-6）→ サブステ再抽選（`クリ率 → クリダメ +10%`、証-2）→ エピック必殺 `百獣の斉射 Lv.1` 鍛造（証-15）→ Lv5 `炸裂矢` → `連環爆矢` 進化（証-4）。
- **訓練かかし属性反応＆コンボマクロ**: 火（`連環爆矢`）＋雷（`連射`）で過負荷反応発動（`[かかし:通常] DPS 9.0 | 計 45 | 最大 18.8 (6打) | 反応 1`、HP=1024不死維持）、`/combat macro set 1 2 3` → `/combat macro run` でコンボ自動実行（`計 45 → 65`）。

---

## 4. 実 Minecraft 26.2 Fabric クライアント Bot ＆ 目視QA

| 実行ID | ステップ | 主要実測値 | サーバーエラー | 復元一致 | 判定 |
|---|---:|---|---:|---|---|
| `20261204-013551-combat-p1`（1回目） | 7/7 | `lifeFov=70.00`, `combatFov=100.00`, `shoulder=LEFT`, `equippedSlots=6`, `dps=4.95 total=24.75 maxHit=11.20 hits=3` | 0 | `True` | **PASS** |
| `20261204-014349-combat-p1`（2回目・トースト消去＆B-132ボタン座標検証付） | 7/7 | `lifeFov=70.00`, `combatFov=100.00`, `shoulder=LEFT`, `equippedSlots=6`, `最強自動装備`/`コンボマクロ` 可視・非重複検証OK, `dps=4.95 total=24.75 maxHit=11.20 hits=3` | 0 | `True` | **PASS** |

### 目視QA（Sonnet 5.5・2ラウンド）
- 証跡フォルダ: `docs/audits/2026-12-04-B-132-evidence-shots/`（`real-client/` 5枚＋`report.json`/`summary.json`、`live-p2/` 2枚＋JSON）
- Round 1: 4/5枚（戦闘HUD・かかしDPSカード・live-p2 2枚）**P0:0 / P1:0 PASS**。`02-combat-menu-3d-pose.png` のみ接続直後のバニラ右肩トースト2枚が新規ペアボタン行に被っていたため、テスト専用 `CombatP1BotScenario.java` に `client.gui.toastManager().clear()` を追加して再撮影。
- Round 2（`02-combat-menu-3d-pose.png`）: **PASS（P0: 0 / P1: 0 / P2: 1）** — 右ペイン全ボタン視認OK、`最強自動装備 | コンボマクロ` の整列・幅・行間・文字切れ無し・コントラスト良好、ヘッダ `SP:15` 鮮明。

---

## 5. 安全境界チェック

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`: **未変更**
- 秘密・プレイヤーDB・`FuguCore`・`distribution/resourcepack/FuguGachaTickets.zip`: **未変更**
- 既存プロトコル握手（`HelloC2S 0.1.0`）・`fugu:media_*`・`FCS1`/`FCI1` v1 後方互換: **維持確認済み**
