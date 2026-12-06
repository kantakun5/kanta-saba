# B-178 — FuguJukebox × `/menu` フル導線・インラインパネル2種・UI戻りボタン

- **作成**: 2026-12-06
- **状態**: **CLOSED**（2026-12-06 完了 — [検証レポート](../audits/2026-12-06-B-178-verification.md) / [Visual QA R2 UNCONDITIONAL GO](../audits/2026-12-06-B-178-visual-qa.md) / [Patrol R1-R3 GO](../audits/2026-12-06-B-178-patrol.md)）
- **ブランチ / worktree**: `feat/b178-jukebox-menu-hub`（`C:\fugu-work\wt-b178-jukebox-menu-hub`、レーン `ses-b178-jukebox-menu-hub`）
- **対象モジュール**: `fugu-jukebox`, `fugu-command-hub`, `fugu-companion-client`, `fugu-companion-fabric`, `distribution/scripts/real-client-test.ps1`
- **ユーザー確定スコープ**: **案C（案A フル導線＋2種インラインパネル ＋ JukeboxSettingsScreen「← メニュー」戻りボタン）**

## 1. ゴール
1. **`fugu-jukebox` 側 `/menu` インラインパネル2種 + `/jb ui <tab>` 直通**:
   - `JukeboxHubPanelBridge`（`Class.forName(..., false, loader)` 定数プール隔離）経由で `JukeboxHubPanelProvider` を `HubPanelProvider` SPI 登録（`FuguCore` 不在/旧版でも安全スキップ）。
   - **`jukebox_sync`（同期聴取・周囲の音楽）**: 同期状態・同期許可・オンライン同期聴取可能プレイヤー一覧を表示し、`/menu` 内の行クリック 1 回で同期聴取開始／解除・同期許可 ON/OFF・`同期・設定タブを開く` (`jukebox ui sync`)・`ライブラリを開く` (`jukebox ui library`) を操作可能にする。
   - **`op_jukebox`（OP専用管理・回収）**: fail-closed OP/管理者権限チェックの上で稼働セッション・登録台数・進行中取込ジョブ（行クリック取消）・回収待ち・`設定リロード`・`孤児ホログラム掃除` を `/menu` 内で完結操作可能にする。
   - `/jukebox ui [library|album|eq|sync]` のタブ指定オープンおよびタブ補完を追加。
2. **`fugu-command-hub` カタログ刷新**:
   - 既存 `jukebox_ui`（ホームおすすめ＆`音楽・ソーシャル`）のサマリ・詳細・検索キーワードを B-165 最新機能（10バンドEQ・背負い・同期聴取）に合わせて更新（専用 UI を開く `keepOpen=false` は維持）。
   - `音楽・ソーシャル` カテゴリに `jukebox_sync`（`keepOpen=true`, `command="jukebox ui sync"`）を新設。
3. **Jukebox Stone UI v2 戻り導線 (`fugu-companion-client` / `fugu-companion-fabric`)**:
   - `JukeboxLayoutMath` の左ドック上端（クリエイティブタブ帯と同じ上部ラインの空き領域）に `backToMenuButton`（`← メニュー`・等倍 `1.0f` 石ボタン・非重複・純正紫枠ツールチップ付き）を追加。
   - `HubClientMod.requestOpenMenu(client)` 経由で `/menu` へワンクリック往復可能にする。
4. **実機検証＆独立監査**:
   - 全 4 モジュール単体テスト＆`BOT_HITS=0` / `JIJ_BOT_HITS=0`。
   - 実クライアント 2 プレイヤー OpenGL 5 カット（`jukebox-menu`: ホーム→同期聴取インラインパネル＆実同期→OP管理パネル→`/menu` から Tab 4 直通＆`← メニュー` ボタン→`/menu` 往復帰還）を 2 連続 PASS 撮影。
   - 独立パトロール（Neon）＆独立 Visual QA（`claude-opus-5-5-high`）全 GO の上で `main` へ順次統合。

## 2. 非ゴール
- 本番サーバー `26.2 - コピー`、`pins.json`、本番 DB、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md`（作業ブランチ上）は変更しない。
- `HubMenuScreen` の見た目・デザインは変更しない（`B-172` 方針維持）。
