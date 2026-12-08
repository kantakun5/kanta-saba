# B-196 検証記録 — 作業台 Companion サイドパネル ＆ `/menu` 付け直し直行 ＆ 確率差分表示

- **対象バッチ**: B-196
- **対象モジュール**: `fugu-crafting`, `fugu-companion-client`, `fugu-companion-fabric`
- **検証日**: 2026-12-06
- **総合判定**: **CLOSED（PASS）**

---

## 1. ビルド・単体テスト・隔離検査

- コマンド: `./gradlew.bat :fugu-crafting:test :fugu-crafting:jar :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:jar :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon`
- 結果: **`BUILD SUCCESSFUL`（3 モジュール計 120 スイート 546/546 PASS・失敗 0・スキップ 0）**
  - `fugu-crafting`: 22 スイート **104/104 PASS**
  - `fugu-companion-client`: 65 スイート **300/300 PASS**
  - `fugu-companion-fabric`: 33 スイート **142/142 PASS**
- 成果物 JAR SHA-256:
  - `FuguCrafting-0.1.0-CRAFTING.jar`: `83DF9F93C92F8A4430A60968092F13EBAC12A0C9E541B446D036BCD081FD94AE`
  - `FuguCompanion-0.1.6-S9.jar`: `9E22EBE49C0DB881560356E9D9A4FECEF847E3BC94AAA58A7EAA2625AC5A5B6C`
- 静的隔離検査:
  - `javap -v FuguCraftingPlugin` (`dev/fugu/api/(hub|currency)`): **`FUGU_CORE_CP_HITS=0`**
  - `FuguCompanion-0.1.6-S9.jar` ＆内包 JIJ: **`BOT_HITS=0` / `JIJ_BOT_HITS=0`**

---

## 2. 独立コードパトロール

- 記録: [2026-12-06-B-196-patrol.md](2026-12-06-B-196-patrol.md)
- 監査モデル: `agy-neon-xhigh`（Round 1〜3）
- 結果: **Round 3 PASS（P0: 0 / P1: 0 / P2: 0）**

---

## 3. 実 Paper 2-Bot ライブ回帰テスト（`slot-2`）

- シナリオ: `craft-affix`（`live-test.ps1 -Scenario craft-affix -NoShots`・`fugu-coord.ps1` 経由）

| 回 | 結果 | ステップ | `fuguOrViaErrorCount` | `properties`/`ops` 復元 | 証跡 JSON |
|---|---|---|---|---|---|
| **Run 1** | **PASS** | **16/16** | **0** | `True` / `True` | [run1-craft-affix.json](2026-12-06-B-196-evidence-shots/run1-craft-affix.json) |
| **Run 2** | **PASS** | **16/16** | **0** | `True` / `True` | [run2-craft-affix.json](2026-12-06-B-196-evidence-shots/run2-craft-affix.json) |

---

## 4. 実クライアント OpenGL 検証 ＆ 独立マルチモーダル Visual QA（`slot-2`・最終ビルド）

- シナリオ: `workbench-panel`（`real-client-test.ps1 -Scenario workbench-panel`・最終ビルド **2 回連続 PASS**）
  - Run 1 (`20261206-230956`): `CLIENT exit=0`, `reportPass=True`, `screenshots=5`, `fuguErrors=0`, `properties/ops match=True`
  - Run 2 (`20261206-231110`): `CLIENT exit=0`, `reportPass=True`, `screenshots=5`, `fuguErrors=0`, `properties/ops match=True`
- 独立 Visual QA（`gemini-4-neon-high`）: [2026-12-06-B-196-visual-qa.md](2026-12-06-B-196-visual-qa.md) — **Round 2 全 5/5 枚 PASS（P0: 0 / P1: 0 / P2: 0）**
- 証跡: [report.json](2026-12-06-B-196-evidence-shots/real-client/report.json) / [summary.json](2026-12-06-B-196-evidence-shots/real-client/summary.json) / 5 枚 PNG

---

## 5. 非影響・保護確認

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・本番プレイヤーデータ・`fugu-command-hub` は完全に未変更。
