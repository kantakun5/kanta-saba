# B-178 総合検証レポート（FuguJukebox × `/menu` フル導線・インラインパネル2種・UI戻りボタン）

- **バッチ**: `B-178`（[B-178-JUKEBOX-MENU-HUB-LINK.md](../batches/B-178-JUKEBOX-MENU-HUB-LINK.md)）
- **実施日**: 2026-12-06
- **総合判定**: **PASS（全自動テスト・実機 2 プレイヤー 5 カット 2 連続 PASS・Visual QA R2 UNCONDITIONAL GO・Patrol R1〜R3 すべて GO）**
  - ※ 実クライアントでの最終目視・操作感承認はユーザー確認をもって確定します。

## 1. 実装サマリ

1. **`fugu-jukebox`**:
   - 定数プール隔離 `JukeboxHubPanelBridge` + `JukeboxHubPanelProvider`（`HubPanelProvider` SPI 登録、`FuguCore` 不在/旧版時は `INFO` スキップ、`API_HITS=0`）。
   - `jukebox_sync`（同期聴取・周囲の音楽）：同期状態・同期許可・オンライン対象一覧＋1 クリック同期（ワイヤー互換スロット `listen_0..` / `stop_sync`）・`同期タブを開く` / `ライブラリを開く` / `同期解除` / `許可OFF・ON` / `最新化`。
   - `op_jukebox`（OP専用管理・回収）：fail-closed 権限チェック、稼働セッション・登録台数・進行中取込ジョブ（行クリック取消 `cancel_job_0..`）・回収待ち・`設定リロード` / `孤児ホログラム掃除` / `Jukebox UIを開く` / `最新化`。
   - `/jukebox ui [library|album|eq|sync]` タブ指定オープン＆Tab 補完。
2. **`fugu-command-hub`**:
   - `HubCatalog` の `jukebox_ui`（ホームおすすめ＆`音楽・ソーシャル`）文言/キーワードを B-165 機能へ刷新し、`jukebox_sync`（`keepOpen=true`, `command="jukebox ui sync"`）を新設。
3. **`fugu-companion-client` & `fugu-companion-fabric`**:
   - `JukeboxLayoutMath` 左ドック上端の空き帯に `backToMenuButton`（`← メニュー`・等倍 `1.0f` 中立石ボタン・紫枠ツールチップ付き）を追加し、`HubClientMod.requestOpenMenu(client)` 経由で `/menu` とワンクリック往復。
   - 2 プレイヤー実クライアント 5 カット検証シナリオ `jukebox-menu` および `real-client-test.ps1` の非 ASCII `@argfile` 対応を追加。

## 2. 検証結果

- **単体テスト**:
  - `fugu-jukebox`: 21 suites / 65 tests PASS (`API_HITS=0`)
  - `fugu-command-hub`: 13 suites / 65 tests PASS
  - `fugu-companion-client`: 46 suites / 210 tests PASS
  - `fugu-companion-fabric`: 28 suites / 123 tests PASS (`BOT_HITS=0` / `JIJ_BOT_HITS=0`)
- **実クライアント 2 プレイヤー OpenGL（`jukebox-menu`、`slot-2` + `gui-client`）**:
  - Run #1（[run1-summary.json](2026-12-06-B-178-evidence-shots/real-client-jukebox-menu/run1-summary.json)）: **6/6 PASS**、`serverErrorCount=0`、`serverFuguErrorCount=0`、5 PNG
  - Run #2（[summary.json](2026-12-06-B-178-evidence-shots/real-client-jukebox-menu/summary.json)）: **6/6 PASS**、`serverErrorCount=0`、`serverFuguErrorCount=0`、5 PNG（全件 `1280×720`・`173KB〜231KB`・マゼンタ `0`）
  - 環境復元: `FuguJukebox/config.yml`・`server.properties`・`ops.json` すべて SHA-256 一致復元済み。
- **独立監査**:
  - [2026-12-06-B-178-patrol.md](2026-12-06-B-178-patrol.md): **GO（P0=0 / P1=0 / P2=0）**
  - [2026-12-06-B-178-visual-qa.md](2026-12-06-B-178-visual-qa.md): **UNCONDITIONAL GO（B-178 起因 P0=0 / P1=0 / P2=0）**
  - ギャラリー: [gallery.html](2026-12-06-B-178-evidence-shots/real-client-jukebox-menu/gallery.html)
