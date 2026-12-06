# B-160 実機・単体・独立パトロール総合検証レポート

- **バッチ**: `B-160`（`feat/b160-craft-affix-v2`）
- **検証日**: `2026-12-06`
- **対象モジュール**: `fugu-crafting` 単独（他 39 モジュールおよび本番 `26.2 - コピー` 未変更）
- **検証対象スロット**: `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`、Paper `26.2-87`、`127.0.0.1:1124` / RCON `25576`、`offline-mode=true`、外部トンネルなし）
- **検証ボット**: `fugubot1`（人間 OP 名 5 名不使用）
- **総合判定**: **PASS（単体 82/82 PASS・独立パトロール Round 2 PASS・ライブテスト `craft-affix` 16/16 2 回連続 PASS・`fuguVia=0`）**

---

## 1. ステージング記録（`slot-2` / 変更 JAR 限定）

`fugu-coord.ps1` で `slot-2` リースを取得し、旧 `FuguCrafting.jar` を `slot-2\plugin-backups\20261206-pre-b160\FuguCrafting.jar` へ退避した上で差し替え（作業後リース解放済み）。

| ファイル | サイズ (bytes) | SHA-256 |
|---|---:|---|
| `FuguCrafting.jar` (`FuguCrafting-0.1.0-CRAFTING.jar`) | `150,425` | `6E7077A10CA1F938BFC3D101EF1B6E781AC9F43CE1803B1EBFBC152046A5AC7A` |

---

## 2. 単体テスト＆独立パトロール結果

- **Gradle 単体テスト＆ビルド**（ログ: [2026-12-06-B-160-gradle-test.log](2026-12-06-B-160-gradle-test.log)）:
  - コマンド: `gradlew.bat :fugu-crafting:test :fugu-crafting:jar --rerun-tasks --no-daemon`
  - 結果: **BUILD SUCCESSFUL**（**19 クラス / 82 テスト / failures=0 / errors=0 / skipped=0**）
- **ライブシナリオ構文検証**: `node --check distribution\live-test\scenarios\craft-affix.mjs` **PASS**
- **独立パトロール**（担当: Gemini 4 Neon XHigh、報告: [2026-12-06-B-160-patrol.md](2026-12-06-B-160-patrol.md)）:
  - Round 1: FAIL（P0: 0 / P1: 3 / P2: 5）→ 爆速実装係（Gemini 4 Hydrogen）にて全 8 件修正＆テスト +10 件追加
  - **Round 2**: **PASS**（残存 **P0: 0 / P1: 0 / P2: 1 非ブロッカー**、`FuguCore` 未導入耐性バイトコード確認済み）

---

## 3. 実機ライブテスト結果（`slot-2` / Paper `26.2-87` / 2 回連続 PASS）

| 実行 | シナリオ | 結果 | Steps | 時間 | `fuguVia` | 証跡ファイル |
|---|---|---|---:|---:|---:|---|
| **Run 1** | `craft-affix` | **PASS** | **16/16** | `106.8s` | `0` | [run1-craft-affix.json](2026-12-06-B-160-evidence-shots/run1-craft-affix.json) |
| **Run 2** | `craft-affix` | **PASS** | **16/16** | `104.7s` | `0` | [run2-craft-affix.json](2026-12-06-B-160-evidence-shots/run2-craft-affix.json) |

### 実測ハイライト（Run 1 / Run 2 共通）
- **プラグイン起動**: `FuguCrafting enabled`（エラー・ソフト依存警告 0 件）
- **新アフィックス実測**:
  - `haste`（攻撃速度+）: Run 1 `iron_sword uncommon haste=5`（`affix_haste`＋バニラ基礎攻撃力維持）、Run 2 `netherite_sword common haste=3`
  - `defense`（防御+）: Run 1 `iron_boots common defense=1`、Run 2 **`iron_helmet common defense=1`**（ヘルメットにも防御+付与、バニラ防御属性は暗黙維持）
  - `crit`（会心+）: Run 1 `bow common crit=3` / `netherite_sword rare attack=4,crit=8`、Run 2 リロール後 `iron_sword uncommon crit=5`
  - `reach`（採掘リーチ+）: Run 2 `iron_pickaxe epic reach=14,durability=20`
- **加工引き継ぎ**: エンチャント付与・金床修理・砥石（Sharpness 除去＋付加維持）・鍛冶台ネザライト強化（`rare attack=4,crit=8` および `common haste=3`）すべて 2 連続 PASS
- **`/craftlevel` 54 枠 GUI ＆ 互換チャット**: タイトル `作業台レベル・付け直し`（GOLD + BOLD）・54 スロット起動と同時に `作業台レベル: Lv3 / 作った数: 109→117 個` チャット要約出力、`/craftlevel help` 全 12 種表示を確認
- **GUI 2 モードリロール＆100% SINK 消費＆`affix_rerolls` 保持**:
  - Run 1: `iron_sword` `haste=5` → `attack=3`、`rerolls=1`、残高 `173931.39 → 173131.39`（正確に `-800.00` コイン SINK 消費）、`craft_count` 不変、金床修理後も `affix_rerolls=1` 維持
  - Run 2: `iron_sword` `durability=10` → `crit=5`、`rerolls=1`、残高 `173131.39 → 172331.39`（正確に `-800.00` コイン SINK 消費）、`craft_count` 不変、金床修理後も `affix_rerolls=1` 維持
- **証拠スクリーンショット**: [01-鉄の剣.png](2026-12-06-B-160-evidence-shots/craft-affix/01-鉄の剣.png)（`73,731` bytes、prismarine-viewer WebGL 撮影、`shotErrors=[]`）
- **環境復元確認**: Run 1 / Run 2 ともに `server.properties`・`ops.json` の SHA-256 前後一致 (`match=True`)、一時 Via JAR 撤去 (`viaJarsRemoved=True`)、`fugu-coord.ps1` リース解放確認済み。
- ※ `newErrorCount=1` は `FuguProposalBridge` の既知検証用 dev secret 通知のみで、`fuguOrViaErrorCount=0`。

---

## 4. 検証スコープ区分（証拠規律）

- **ゲーム内実機検証済み（Paper 26.2 `slot-2` 実測ログ＋スクリーンショット証拠あり）**:
  - `FuguCrafting` v2 起動・既存旧 `config.yml` 残存環境での後方互換フォールバック動作
  - 新アフィックス（`haste` / `defense` / `crit` / `reach`）および既存 6 種の抽選・PDC 保存・属性付与・Lore 描画
  - ヘルメットへの新防具アフィックス付与（1 枠固定解消）
  - エンチャント・金床修理・砥石・鍛冶台ネザライト強化での付加および `affix_rerolls` 引き継ぎ
  - `/craftlevel` による 54 枠 `/menu` 準拠 GUI 起動＋チャット要約互換、`/craftlevel help` 全 12 種出力
  - GUI からの「効果だけリロール」100% SINK 課金・残高減算・`craft_count` 不変・`affix_rerolls` 増加＆金床後維持
---

## 5. 実クライアント OpenGL 撮影＆独立 Visual QA（2026-12-06 追記）

- **実行環境**: `slot-1`（`C:\Users\12100f\Desktop\26.2`、`127.0.0.1:1123`、Paper `26.2-87`）＋ 実 Minecraft 26.2 Fabric クライアント（`real-client-test.ps1 -Scenario craft-affix-v2`、一時隔離 worktree で実行・`main` の `fugu-companion-fabric` は未変更）。
- **実機結果**: `CLIENT exit=0`, `reportPass=True`, `screenshots=7`, `fuguErrors=0`, `properties/ops SHA-256 match=True`。
  - 実作業台クラフト: 鉄の剣（`レア / 会心+ 8% / 攻撃速度+ 8%`）、鉄ヘルメット（`コモン / 最大体力+ 2%`）
  - GUI 実リロール: `[付け直し] 効果だけリロール: レア → レア（会心+ 8% / 攻撃+ 4% / 消費: 1,500 コイン）`、残高 `¥175,260.82 → ¥173,760.82`（`-1,500.00`）、HUD ATK `6 → 6.2`、`付け直し回数: 0 回 → 1 回`
- **証拠スクリーンショット（7 枚、`docs/audits/2026-12-06-B-160-evidence-shots/real-client/`）**:
  1. [01-craftlevel-main-hover-item.png](2026-12-06-B-160-evidence-shots/real-client/01-craftlevel-main-hover-item.png)
  2. [02-craftlevel-hover-full-reroll.png](2026-12-06-B-160-evidence-shots/real-client/02-craftlevel-hover-full-reroll.png)
  3. [03-craftlevel-hover-keep-reroll.png](2026-12-06-B-160-evidence-shots/real-client/03-craftlevel-hover-keep-reroll.png)
  4. [04-craftlevel-catalog-12.png](2026-12-06-B-160-evidence-shots/real-client/04-craftlevel-catalog-12.png)
  5. [05-craftlevel-odds.png](2026-12-06-B-160-evidence-shots/real-client/05-craftlevel-odds.png)
  6. [06-craftlevel-after-reroll.png](2026-12-06-B-160-evidence-shots/real-client/06-craftlevel-after-reroll.png)
  7. [07-craftlevel-chat-and-help.png](2026-12-06-B-160-evidence-shots/real-client/07-craftlevel-chat-and-help.png)
- **独立マルチモーダル Visual QA（Claude Opus 5.5 High）**: **PASS（条件付き：P0: 0 / P1: 1 / P2: 8）** — [2026-12-06-B-160-visual-qa.md](2026-12-06-B-160-visual-qa.md)
  - P1-1: 「レア（レア）」等の「レア」／「レアリティ」表記混在（文言調整候補）

---

## 6. Phase 1.1: Visual QA フォローアップ修正＆再検証（2026-12-06 追記）

Round 1 Visual QA の指摘（P1-1 および P2-2 / P2-5 / P2-6 / P2-7 / P2-8）を `fugu-crafting` 単独で修正し、全品質ゲートを再通過した。

- **JAR 成果物**: `FuguCrafting.jar`（`152,165` bytes / SHA-256 `DEF5F73129A2A15050579530F2A8A9585C015E88E621E7A364D1D31C62C35931`、`slot-3` ステージング済み・バックアップ `plugin-backups/20261206-pre-b160-polish/`）
- **単体テスト**: `:fugu-crafting:test --rerun-tasks --no-daemon` **19 クラス / 89 テスト全 PASS（failures=0, errors=0, skipped=0）**
- **独立パトロール（Gemini 4 Neon XHigh）**: **PASS（P0: 0 / P1: 0 / P2: 0）** — [2026-12-06-B-160-visual-polish-patrol.md](2026-12-06-B-160-visual-polish-patrol.md)（Paper 26.2 `TOOLTIP_DISPLAY` バイトコード安全性確認済み）
- **2-Bot ライブテスト（`slot-3` / `craft-affix` / 2 回連続 PASS）**:
  - Run 1: **16/16 PASS**（`fuguVia=0`, `properties/ops match=True`）— [polish-run1-craft-affix.json](2026-12-06-B-160-evidence-shots/polish-run1-craft-affix.json)
  - Run 2: **16/16 PASS**（`fuguVia=0`, `properties/ops match=True`）— [polish-run2-craft-affix.json](2026-12-06-B-160-evidence-shots/polish-run2-craft-affix.json)
- **実クライアント OpenGL 再撮影（`slot-3`、`127.0.0.1:1125`、`real-client-test.ps1 -Scenario craft-affix-v2`、一時隔離 worktree で実行・`main` の `fugu-companion-fabric` は未変更）**:
  - 結果: `CLIENT exit=0`, `timedOut=False`, `reportPass=True`, `screenshots=9`, `fuguErrors=0`, `properties/ops SHA-256 match=True`
  - 証拠スクリーンショット（9 枚、`docs/audits/2026-12-06-B-160-evidence-shots/real-client-v2/`）:
    1. [01-craftlevel-main-hover-item.png](2026-12-06-B-160-evidence-shots/real-client-v2/01-craftlevel-main-hover-item.png)
    2. [02-craftlevel-hover-full-reroll.png](2026-12-06-B-160-evidence-shots/real-client-v2/02-craftlevel-hover-full-reroll.png)
    3. [03-craftlevel-hover-keep-reroll.png](2026-12-06-B-160-evidence-shots/real-client-v2/03-craftlevel-hover-keep-reroll.png)
    4. [04-craftlevel-catalog-overview.png](2026-12-06-B-160-evidence-shots/real-client-v2/04-craftlevel-catalog-overview.png)
    5. [05-craftlevel-catalog-hover-crit.png](2026-12-06-B-160-evidence-shots/real-client-v2/05-craftlevel-catalog-hover-crit.png)
    6. [06-craftlevel-odds-overview.png](2026-12-06-B-160-evidence-shots/real-client-v2/06-craftlevel-odds-overview.png)
    7. [07-craftlevel-odds-hover-lv3.png](2026-12-06-B-160-evidence-shots/real-client-v2/07-craftlevel-odds-hover-lv3.png)
    8. [08-craftlevel-after-reroll.png](2026-12-06-B-160-evidence-shots/real-client-v2/08-craftlevel-after-reroll.png)
    9. [09-craftlevel-chat-help-and-summary.png](2026-12-06-B-160-evidence-shots/real-client-v2/09-craftlevel-chat-help-and-summary.png)
- **独立マルチモーダル Visual QA Round 2（Claude Sonnet 5.5 High）**: **無条件 PASS（P0: 0 / P1: 0 / Round 1 対象 6 件 P1-1・P2-2・P2-5・P2-6・P2-7・P2-8 すべて RESOLVED）** — [2026-12-06-B-160-visual-qa-r2.md](2026-12-06-B-160-visual-qa-r2.md)

- **引き続きユーザー手触り・実戦確認待ち**:
  - Rare / Epic / Legendary 作成・リロール時の音・パーティクル体感、および Epic/Legendary 全体リロール時の 2 クリック確認操作感
  - 実戦戦闘での `defense` 上限 20% 軽減・`crit` 1.35 倍発動（近接＆矢着弾・`THORNS`/自射矢除外）・`health`/`knockback`/`reach` の実プレイ体感
  - `FuguCore` 停止中／未導入時のリロール案内、および課金後アイテム移動・切断時の自動返金挙動
