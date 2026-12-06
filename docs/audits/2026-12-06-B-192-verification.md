# B-192 検証記録 — 作業台（Crafting Table）での作業台レベル・進捗リアルタイム表示

- **対象バッチ**: B-192（旧仮番 B-189/B-191 から兄弟レーン非重複へ採番整理）
- **対象モジュール**: `fugu-crafting` 単独（他稼働レーン非重複・`fugu-companion-fabric` 差分 0）
- **検証日**: 2026-12-06
- **総合判定**: **CLOSED（PASS）**

---

## 1. ビルド・単体テスト

- コマンド: `./gradlew.bat :fugu-crafting:test :fugu-crafting:jar --rerun-tasks --no-daemon`
- 結果: **`BUILD SUCCESSFUL`（102/102 PASS・失敗 0・スキップ 0）**
  - 新規 `WorkbenchLevelDisplayTest`: 全 Lv.1〜5 表示文言、最大レベル表記、Bukkit `§x` 16 進カラー往復、`#C6C6C6` 背景上の WCAG AA `>= 5.0:1` コントラスト比全 7 色（`TITLE_BASE_COLOR #3F3F3F`・`TITLE_SUB_COLOR #484848`・Lv1〜5 濃色）、`null`/負数/空/単一/ゼロ幅しきい値、`decideTitleOverride` 既存上書き保護、次ティック `applyRefresh`、`handleClose`、別トップインベントリ防御、`handleQuit`、`shutdown` を網羅。
- 成果物 JAR: `FuguCrafting-0.1.0-CRAFTING.jar`
  - ワークツリー最終ビルド SHA-256: `A635A99584E8BD9AB883B268E3812748E585080DEE481BC4432D28C83C75DBA4`
- `FuguCore` 定数プール隔離検査（`javap -v FuguCraftingPlugin`）: `dev/fugu/api/hub` への Class/Methodref/Fieldref 参照 **0 件**。

---

## 2. 独立コードパトロール

- 記録: [2026-12-06-B-192-patrol.md](2026-12-06-B-192-patrol.md)
- 監査モデル: `gemini-4-neon-high`（`harness_bus_call_agy`・`mode=read_only`）
- 結果: Round 1〜Round 4（最終版・BossBar 撤去＆次ティック `InventoryView#setTitle` 同期監査）→ **PASS（P0: 0 / P1: 0 / P2: 0）**

---

## 3. 実 Paper 2-Bot ライブ回帰テスト（`slot-2`・最終 JAR）

- 検証対象 JAR SHA-256: `A635A99584E8BD9AB883B268E3812748E585080DEE481BC4432D28C83C75DBA4`（`built == target` 一致確認）
- シナリオ: `craft-affix`（`live-test.ps1 -Scenario craft-affix -NoCoord -NoShots`・`fugu-coord.ps1` `verify-server` リース取得→解放済み）

| 回 | 実行時刻 (JST) | 結果 | ステップ | `fuguOrViaErrorCount` | `properties`/`ops` 復元 | 証跡 JSON |
|---|---|---|---|---|---|---|
| **Run 1** | 17:48:57 | **PASS** | **16/16** | **0** | `True` / `True` | [run1-craft-affix.json](2026-12-06-B-192-evidence-shots/run1-craft-affix.json) |
| **Run 2** | 17:51:33 | **PASS** | **16/16** | **0** | `True` / `True` | [run2-craft-affix.json](2026-12-06-B-192-evidence-shots/run2-craft-affix.json) |

> **補足観測（B-192 非起因・既存ハーネスメモ）**: 検証途中で `iron_boots` がランダムに `move` を引いた際、既存シナリオ `distribution/live-test/scenarios/craft-affix.mjs` の `hasMoveFeet` が `move roll missing affix_move_feet on movement_speed slot feet` で失敗する事象を確認（`B-192` は `AffixItems`/`AffixEffects`/`CraftKeys`/`craft-affix.mjs` に一切無変更であり、B-160 `80559df` 時の `heldNbt` 分岐変更以降に既存のハーネス条件と食い違っている可能性あり）。別タスクとして追跡対象。

---

## 4. 実クライアント OpenGL 撮影 ＆ 独立マルチモーダル Visual QA（`slot-1`・最終 JAR）

- 記録: [2026-12-06-B-192-visual-qa.md](2026-12-06-B-192-visual-qa.md)
- 実機レポート: [report.json](2026-12-06-B-192-evidence-shots/real-client/report.json) / [summary.json](2026-12-06-B-192-evidence-shots/real-client/summary.json)
  - `CLIENT exit=0` / `reportPass=true` / `fuguErrors=0` / `properties/ops match=True`
  - `workbenchTitleBefore`: `作業台 Lv.3 (132/150)`
  - `workbenchTitleAfter`: `作業台 Lv.3 (133/150)`（同じ作業台を開いたままダイヤの剣をクラフトした直後にリアルタイム更新）
  - `menuCraftSubtitle`: `作業台 Lv.3（133/150・あと17個）`
- 独立 Visual QA（`gemini-4-neon-high`）: Round 1 FAIL（BossBar 競合検出→BossBar 完全撤去＋タイトル即時同期へ刷新）→ **Round 2 全 3/3 枚 PASS（P0: 0 / P1: 0 / P2: 0）**
  - [01-workbench-open.png](2026-12-06-B-192-evidence-shots/real-client/01-workbench-open.png)
  - [02-workbench-after-craft.png](2026-12-06-B-192-evidence-shots/real-client/02-workbench-after-craft.png)
  - [03-menu-craft-subtitle.png](2026-12-06-B-192-evidence-shots/real-client/03-menu-craft-subtitle.png)

---

## 5. 非影響・保護確認

- 一時的な実クライアント撮影フック（`fugu-companion-fabric`）は撮影後即時リバート済み（コミット差分 0）。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番プレイヤーデータ・他稼働レーン担当モジュールは完全に未変更。
