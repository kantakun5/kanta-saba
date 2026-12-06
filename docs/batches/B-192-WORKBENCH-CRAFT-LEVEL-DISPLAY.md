# B-192 — 作業台（Crafting Table）での作業台レベル・進捗リアルタイム表示

- **状態**: `CLOSED（PASS）`（2026-12-06 完了）
- **対象モジュール（単独・他稼働レーン非重複）**: `fugu-crafting`
- **非対象（接触禁止）**: `fugu-companion-fabric`, `fugu-companion-client`, `fugu-command-hub`, `fugu-lounge`, `fugu-fishing`, `fugu-sign-shop`, `fugu-jobs-bridge`, `fugu-cooking`, `fugu-potions`, `fugu-rpg`, `fugu-raid`, `fugu-mob-bridge`

---

## 1. ゴール

1. **実際の作業台（`InventoryType.WORKBENCH`）を開いた画面タイトルで作業台レベル＆進捗を即視認・リアルタイム更新する（バニラ／Companion 共通・100% サーバー側）**:
   - `InventoryOpenEvent#titleOverride`（`EventPriority.HIGH`・他プラグインの既存 `titleOverride` 非侵害）により、作業台タイトルバーへ高コントラスト暗色（`#C6C6C6` 背景上で全色 WCAG AA >= 5.0:1・非ネオン）で **`作業台 Lv.N (count/next)`**（最大時 **`作業台 Lv.5 (最大)`**）を表示する。
   - 装備クラフト完了（`CraftListener#commit`）の次ティックに、本リスナーが管理する開中の `WORKBENCH` に対してのみ `InventoryView#setTitle`（Bukkit `§x` 16 進カラー保持）でタイトルを **`作業台 Lv.N (count+1/next)`**（レベルアップ時は新レベル色＆次段階へ）リアルタイム同期する。
   - 上部 HUD（更新バナー・他 BossBar・トースト）との競合やコンテナ暗転スクリムによる視認性低下を構造的にゼロにするため、バニラ BossBar は使用しない。
2. **`/menu`「作業台レベル・付け直し」既定タブ（付け直し台）のサブタイトルにも進捗を表示**:
   - `CraftingHubPanelProvider` の付け直しタブサブタイトルを `作業台 Lv.N（count/next・あとX個）`（最大時 `作業台 Lv.5 最大（累計 N個）`）にし、タブ切替なしでレベルと次まで個数を確認できるようにする。

---

## 2. 完了条件

- [x] `fugu-crafting` 単体テスト（`WorkbenchLevelDisplayTest` 含む 102/102）＆ JAR ビルド全 PASS
- [x] 独立コードパトロール Round 4 PASS（P0: 0 / P1: 0 / P2: 0）→ [パトロール](../audits/2026-12-06-B-192-patrol.md)
- [x] 検証スロット `craft-affix` 2-Bot ライブテスト 2 連続 16/16 PASS（`fuguVia=0`）→ [検証記録](../audits/2026-12-06-B-192-verification.md)
- [x] 実クライアント OpenGL 撮影（作業台オープン直後・クラフト直後のタイトルリアルタイム更新・`/menu` 付け直しタブサブタイトル）＋独立 Visual QA Round 2 PASS（P0: 0 / P1: 0 / P2: 0）→ [Visual QA](../audits/2026-12-06-B-192-visual-qa.md)
- [x] `main` マージ・`slot-1` 配備・worktree＆レーン片付け
