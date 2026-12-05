# B-136 検証結果: PoE 級 3 ツリー 360° 放射状ルーンツリー（全 458 ノード）＋解放/装備分離＋魂ビルド刷新＋インベントリ横バフ/デバフ表示

- **検証日**: 2026-12-04
- **判定**: **PASS**（全単体テスト **345/345 PASS**［`fugu-combat` 118 + `fugu-core-plugin(main)` 48 + `fugu-companion-client` 118 + `fugu-companion-fabric` 61］＋`quiet-wolf` `fugu-core-plugin` **96/96 PASS**・`BOT_HITS=0`・独立 Patrol 全系統 Round 2 **PASS（P0: 0 / P1: 0 / P2: 0）**・2-Bot `combat-reborn-p6-runes` **2 回連続 PASS**＋`combat-reborn-p5` 回帰 PASS・実 Minecraft 26.2 クライアント `combat-p6` **7 回 PASS**［初回装備自動同期＋フル装備 15 行上シフト＋暗色背景パネル 2 パターン撮影含む］＋`combat-p5` 回帰 PASS・目視 Visual QA Round 3 **PASS（P0: 0 / P1: 0 / P2: 0）**＆ Round 7 暗色背景パネル最終 **PASS（P0: 0 / P1: 0 / P2: 2〜3 任意メモ）**）
- **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`)**: **未変更**（検証 `26.2` ポート `1123` と `%APPDATA%\.minecraft\mods\` のみ更新。旧版は `26.2\plugin-backups\20261204-pre-b136\` へ退避済み）

---

## 1. 成果物 & 配置ハッシュ

| 成果物 | 配置先 | サイズ | SHA-256 | 備考 |
|---|---|---:|---|---|
| `FuguCombat-0.1.0-COMBAT.jar` | `C:\Users\12100f\Desktop\26.2\plugins\FuguCombat-0.1.0-COMBAT.jar` | 639,409 bytes | `eb73e73a7892c96643ab220dc19f841b56a1bce8cc541862334ed58f48d4f902` | 検証サーバーのみ配置 |
| `FuguCore.jar`（`quiet-wolf` 同期版） | `C:\Users\12100f\Desktop\26.2\plugins\FuguCore.jar` | 17,438,628 bytes | `9e58a877ca91bd7b6f13f68b2df212ddd487e5d37b3c3ce464706e9704c9ec93` | 既存クラス欠落 0（`ONLY_OLD=0`）・初回装備キャッシュ修正反映（旧版退避済み・`main` 側も同一修正反映済み） |
| `FuguCompanion-0.1.6-S9.jar` | `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` | 826,830 bytes | `6e092aaf8e95b65d39e6097a6920d0a15818b1b283711163548792f171771022` | **`BOT_HITS=0`**（`InventoryOverlayLayout` 自動上シフト＋チャット回避＋`InventoryEnchantOverlay` 薄い暗色背景パネル＋`try/finally` 例外安全化済み） |

- **既存凍結プロトコル**: `HelloC2S`・`fugu:media_*`・`FCS1`・`FCI1`・`FCM1`・`FCA1` は完全無変更。
- **新規独立チャネル**: `fugu:combat_tree_s2c`（`FCT1` v1・256KB 上限・戦闘 85 ノード時 33.4KB）および `fugu:combat_tree_c2s`（`FCR1` v1）。

---

## 2. 実装ハイライト

1. **3 つの独立 360° フル放射状ツリー（全 458 ノード / 代償キーストーン 74 種）**
   - **戦闘ツリー (`combat`, 85 ノード)**: 60° 間隔 6 大枝（武勇・斬撃 / 精密・会心 / 元素・反応 / ソウル・魔力 / 鉄壁・回復 / 瞬迅・回避）＋横断リンク＋代償キーストーン 14 種（魂 4 大キーストーン含む）
   - **生活ツリー (`life`, 73 ノード)**: 60° 間隔 6 大枝（採掘・坑道 / 伐採・開拓 / 農業・収穫 / 釣り・海洋 / 建築・高所 / 探索・旅運）＋代償キーストーン 12 種
   - **6 職専用ツリー (`hunter` / `warrior` / `mage` / `assassin` / `priest` / `necromancer`, 各 50 ノード × 6 ＝ 300 ノード)**: 各職 4 大枝＋横断リンク＋代償キーストーン各 8 種（計 48 種）
2. **3 本立て SP / XP プール（互いに食わない完全独立設計）**
   - 戦闘 SP（初期 6 / 上限 80）・生活 SP（初期 6 / 上限 80、`FuguRpg` 生涯 XP と無損失同期）・職別 SP（各職独立・初期 5 / 上限 60）、戦闘外無料リスペック（`RESPEC:combat` / `RESPEC:life` / `RESPEC:job:<job>`）
   - 旧 `FuguRpg` `ATK01〜11` の冪等な前提連鎖移行と旧マスタリー二重適用抑止を完備。
3. **解放（Unlock）と装備（Equip）の完全分離**
   - SP で解放したノードは永続保持し、戦闘外なら **1 クリックで装備 ON ⇔ 解除 OFF**（`TOGGLE:<nodeId>`）。
   - 排他グループ（ソウル 4 流派 `soul_doctrine`、ネクロ召喚 2 流派 `necro_summon_doctrine`）は複数解放可能かつ **装備時に自動入替**（同時装備不可）。
4. **魂（ソウル）共通 MP 刷新＆4 大キーストーン**
   - 攻撃命中・重撃・職行動・微自然回復（基礎 `+2/秒`・小数キャリー蓄積）で単体ボス戦でも枯れずに回る共通 MP。
   - 魂 4 流派: `魂枯れの暴君`（回復-80%/獲得-35% ⇔ スキル与ダメ+42%/魂技会心+18%）・`魂燃の過負荷`（消費+35% ⇔ 上限+50/スキルダメ+32%/範囲+1.2m）・`無限の魂泉`（最大HP-20%/単発ダメ-12% ⇔ 自然回復+5/s・消費-30%・CD+12%）・`血魂転換`（自然回復-100% ⇔ 魂不足時 HP0.4/魂で肩代わり発動［致死防止］＋魂技吸血+5%）。
5. **生活ルーン実働＆増殖/保護対策**
   - 鉱石・原木・一般地形の設置ブロック座標をチャンク PDC (`life_placed_blocks`) で永続追跡＋ピストン伸縮追従＋地形 XP レート制限で無限増殖＆無限 XP を完全遮断。
   - `BlockBreakEvent` は `EventPriority.MONITOR` 登録で保護領域を尊重し、自動再植は種 1 個を確実に消費できた場合のみ実行。
   - 建築リーチ（`BLOCK_INTERACTION_RANGE`）・掘削速度（`MINING_EFFICIENCY`）・水中採掘（`SUBMERGED_MINING_SPEED`）・落下軽減・段差アシスト等を実働化。
6. **Companion 専用 PoE 風放射状キャンバス UI (`CombatRuneTreeScreen`)**
   - マウスドラッグ移動・カーソル基準ズーム（`0.14x`〜`1.80x`）・検索欄＆`Enter`フォーカス移動（`代償` / `keystone` 対応）・右下ライブミニマップ＆クリック移動・3 本立て SP バッジ・効果サマリーミニパネル・ドラッグ誤クリック防止（5px しきい値）。
7. **インベントリ横ルーンバフ/デバフ常設オーバーレイ (`InventoryRuneBuffOverlay`)**
   - ネイティブ 1.0x 鮮明日本語描画、金 `★`（キーストーン）・緑 `+`（バフ）・赤 `-`（代償デバフ）を折り返し行まで維持、` / ` 区切り単位の綺麗な改行、バニラポーション効果全件カウント＆ポーション多数時の左側空き領域自動退避（インベントリ・`⚔ 戦闘画面` タブ・ポーション 4 枠・左エンチャント表示・右下 HUD と衝突 0）。

---

## 3. 自動テスト・独立パトロール・実機検証サマリー

| ゲート | 結果 | 詳細・証跡 |
|---|---|---|
| 単体テスト (`fugu-combat`) | **PASS (118/118)** | 27 スイート・失敗 0・スキップ 0（ログ: [2026-12-04-B-136-gradle-test.log](2026-12-04-B-136-gradle-test.log)） |
| 単体テスト (`fugu-core-plugin`) | **PASS (main 48/48・quiet-wolf 96/96)** | `CompanionHudEquipPanelTest` 7 件含む（1 skip は既存 `PlayerdataPathsTest`） |
| 単体テスト (`fugu-companion-client`) | **PASS (118/118)** | 30 スイート・失敗 0・スキップ 0（`InventoryOverlayLayoutTest` 17 件含む） |
| 単体テスト (`fugu-companion-fabric`) | **PASS (61/61)** | 10 スイート + `compileClientBotJava` PASS、`BOT_HITS=0` |
| 独立 Patrol A（サーバー） | **Round 2 PASS** | P0: 0 / P1: 0（Round 1 P0×3 / P1×7 全解消）[2026-12-04-B-136-patrol-server.md](2026-12-04-B-136-patrol-server.md) |
| 独立 Patrol B（クライアント＆シナリオ） | **Round 2 PASS** | P0: 0 / P1: 0 / P2: 0（Round 1 全 18 件解消）[2026-12-04-B-136-patrol-client.md](2026-12-04-B-136-patrol-client.md) |
| 独立 Patrol（初回装備＋上シフト＋暗色背景パネル） | **Round 2 PASS** | P0: 0 / P1: 0 / P2: 0（全指摘解消・`try/finally`・定数単一ソース・pure ヘルパーテスト化） |
| 2-Bot 検証ライブ `combat-reborn-p6-runes` Run 1 | **PASS (6/6)** | `fuguVia=0`、`properties`/`ops` SHA-256 復元一致 (`20261204-201835-combat-reborn-p6-runes.json`) |
| 2-Bot 検証ライブ `combat-reborn-p6-runes` Run 2 | **PASS (6/6)** | **2 回連続 PASS**、`fuguVia=0` (`20261204-202428-combat-reborn-p6-runes.json`) |
| 2-Bot 回帰 `combat-reborn-p5` | **PASS (8/8)** | `fuguVia=0` (`20261204-203022-combat-reborn-p5.json`) |
| 実クライアント `combat-p6` Run 1〜3 | **PASS (8/8 → 9/9)** | 3 回連続 PASS・`fuguErrors=0`（魂自然回復・死霊従者 6 体・3 プール独立リスペック・デュアルショット） |
| 実クライアント `combat-p6` Run 4〜7（初回装備＋フル装備 15 行上シフト＋暗色背景パネル最終） | **PASS (10/10)** | `initial_equip_panel_sync` PASS (`lines=2`) ＋ フル装備 15 行＋薄い暗色背景パネル最終 JAR `05`/`05b` 撮影・`fuguErrors=0` (`20261205-161554-combat-p6`) |
| 実クライアント回帰 `combat-p5` | **PASS (8/8)** | 7 枚撮影・`fuguErrors=0` |
| 目視 Visual QA（全 7 枚 / Round 3〜7） | **Round 7 PASS** | Round 3 **P0: 0 / P1: 0 / P2: 0**・Round 7（`05`＋`05b` 薄い暗色背景パネル統一・チャット回避・外枠/文字左端一致）**P0: 0 / P1: 0 / P2: 2〜3（任意メモ）** [2026-12-04-B-136-visual-qa.md](2026-12-04-B-136-visual-qa.md) |
| 残留プロセス＆環境整合 | **PASS** | `PORT1123=0` / `JAVAW=0` / `MARKER=False` / `VIA=0` / 本番 `26.2 - コピー` 未変更 |

---

## 4. 実機スクリーンショット証跡（全 7 枚・Visual QA Round 3 & 7 全 PASS）

1. [01-rune-tree-combat-360.png](2026-12-04-B-136-evidence-shots/real-client-p6/01-rune-tree-combat-360.png) — 戦闘ルーンツリー 85 ノード 360° 全景（6 大枝・3 プール SP バッジ・検索欄・ミニマップ）
2. [02-rune-tree-soul-keystone-toggle.png](2026-12-04-B-136-evidence-shots/real-client-p6/02-rune-tree-soul-keystone-toggle.png) — 魂キーストーン `魂枯れの暴君` 拡大ホバーツールチップ（効果/代償/相性/装備解除ガイド）
3. [03-rune-tree-life-360.png](2026-12-04-B-136-evidence-shots/real-client-p6/03-rune-tree-life-360.png) — 生活ルーンツリー 73 ノード 360° 全景（`天空の建築家` 解放ルート発光）
4. [04-rune-tree-job-necromancer.png](2026-12-04-B-136-evidence-shots/real-client-p6/04-rune-tree-job-necromancer.png) — ネクロマンサー職専用ツリー 50 ノード（`ネクロマンサーSP:42/60`・2 系統キーストーン解放）
5. [05-inventory-rune-buff-debuff.png](2026-12-04-B-136-evidence-shots/real-client-p6/05-inventory-rune-buff-debuff.png) — インベントリ同時表示（ポーション 0 件）：左に薄い暗色背景パネル付きフル装備エンチャント一覧 15 行・右にルーン効果一覧（1.0x 鮮明日本語・左右バランス良好・全 HUD 非干渉）
6. [05b-inventory-enchant-rune-potions4.png](2026-12-04-B-136-evidence-shots/real-client-p6/05b-inventory-enchant-rune-potions4.png) — インベントリ同時表示（ポーション 4 件）：右にバニラポーション 4 枠・左上に薄い暗色背景パネル付きフル装備エンチャント 15 行（自動上シフト）・左下にルーン効果一覧（外枠 `x=12px`／文字 `x=22px` 揃え・上下間約 12〜14px・チャット上端まで約 40px・重なり 0）
7. [06-live-soul-regen-and-legion.png](2026-12-04-B-136-evidence-shots/real-client-p6/06-live-soul-regen-and-legion.png) — 実戦画面（魂上限拡張 `84/145`・`死霊従者` 6 体召喚・訓練かかし DPS HUD）
