# B-196 — 作業台 Companion サイドパネル ＆ `/menu` 付け直し直行 ＆ 確率差分表示

- **状態**: `CLOSED（PASS）`（2026-12-06 完了）
- **採番メモ**: `B-194`（Discord イベントログ分離）・`B-195`（Jukebox HUD 編集＆URL 取込）が `main` 統合済みのため、連番の `B-196` として採番。
- **対象モジュール**: `fugu-crafting`, `fugu-companion-client`, `fugu-companion-fabric`
- **非対象（接触禁止）**: `fugu-command-hub`, `fugu-core-plugin`（後続 `B-197` で分離実施）, 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）, `distribution/client-installer/pins.json`
- **作業ブランチ / worktree**: `feat/b196-workbench-companion-panel`（専用隔離 worktree）

---

## 1. ゴール

1. **サーバー同期プロトコル `fugu:craft_wb_s2c`（`FWB1` v1 バイナリ・上限 1,024B）**:
   - `fugu-crafting` に `WorkbenchSyncProtocol`（純 Java エンコーダ）および `WorkbenchCompanionSync`（`FuguCore` 非依存・`PlayerRegisterChannelEvent` / `InventoryOpenEvent`〔`WORKBENCH`・MONITOR・非キャンセル〕/ `CraftListener#commit` 後の即時プッシュ）を新設する。
   - 現在レベル・最大レベル・累計クラフト数・現在/次しきい値・次まで個数・5 レアリティの現在排出確率（1/10% 整数）と次レベル排出確率（1/10% 整数）をリアルタイム同期する。
2. **Companion 作業台サイドパネル（`CraftingScreen`・MC UI v2 準拠）**:
   - [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) v2 準拠（`McGuiChrome` / `McUiPalette`・石造り `#C6C6C6`・トウヒ木目ヘッダー・非ネオン・1.0x 整数フォント・全文字対 `#C6C6C6` WCAG AA `>= 4.5:1`）で、作業台の**右側**に高さ 166px 一致のサイドパネルを描画する。
   - レシピ本は左側に開くため干渉ゼロ。レシピ本開閉による `leftPos` 移動と画面幅へ毎フレーム追従し、幅に応じて通常展開 / コンパクト展開 / 自動折りたたみ / 非表示へ自動切替する。
   - 手動折りたたみトグル（`◀` / `Lv.N ▶`）は `config/fugu-companion/workbench-panel.properties` に永続化する。
   - 装備クラフト完了直後に作業台を開いたままレベル・進捗バー・排出確率＋次 Lv 差分がリアルタイム更新される。
3. **作業台から `/menu`「作業台レベル・付け直し」へワンクリック直行**:
   - パネル下部の `付け直し・詳細` ボタンクリックで、作業台コンテナを安全に閉じた上で `HubClientMod.requestOpenMenuEntry(client, "craftlevel")` を呼び出し、`/menu` の「作業台レベル・付け直し」インラインパネルを直接開く（ホーム未ピン留め時は所属カテゴリへ自動切替・狭画面時はインスペクタ直行・Hub 未接続時は `/craftlevel` フォールバック）。
4. **`CraftGui` ＆ `CraftingHubPanelProvider` の次レベル確率差分表示**:
   - `/craftlevel` 確率表および `/menu` 進捗タブの排出確率表示で、Lv < 最大時に次レベル確率・差分（例: `+1.2%` / `-5.3%`）を確認できるようにする（既存フォーマット API の後方互換維持）。

---

## 2. 変更予定ファイル

### `fugu-crafting`
- 新規: `WorkbenchSyncProtocol.java`（`FWB1` v1 エンコーダ・定数・1/10% 計算）
- 新規: `WorkbenchCompanionSync.java`（チャンネル登録・WORKBENCH オープン・クラフト確定時の S2C 送信）
- 新規テスト: `WorkbenchSyncProtocolTest.java`
- 更新: `FuguCraftingPlugin.java`（チャンネル登録/解除・`WorkbenchCompanionSync` 接続）
- 更新: `CraftListener.java`（`commit` 後の即時 S2C 同期呼び出し）
- 更新: `CraftGui.java`（次 Lv 差分付き確率行ヘルパー＋`levelNodeItem` 反映）
- 更新: `CraftingHubPanelProvider.java`（進捗タブ確率行へ次 Lv 確率・差分併記）
- 更新テスト: `CraftGuiTest.java`, `CraftingHubPanelProviderTest.java`

### `fugu-companion-client`
- 新規: `dev.fugu.companion.client.craft.WorkbenchPanelSnapshot.java`
- 新規: `dev.fugu.companion.client.craft.WorkbenchProtocolCodec.java`
- 新規: `dev.fugu.companion.client.craft.WorkbenchPanelState.java`
- 新規: `dev.fugu.companion.client.craft.WorkbenchPanelLayout.java`
- 新規テスト: `WorkbenchProtocolCodecTest.java`, `WorkbenchPanelLayoutTest.java`, `WorkbenchPanelStateTest.java`

### `fugu-companion-fabric`
- 新規: `dev.fugu.companion.fabric.client.craft.WorkbenchNetworking.java`
- 新規: `dev.fugu.companion.fabric.client.craft.WorkbenchOverlay.java`
- 更新: `FuguCompanionClient.java`（ネットワーキング・オーバーレイ登録、接続時設定ロード、切断時リセットの最小差分）
- 更新: `HubMenuState.java`（`focusEntry(String)` 追加）
- 更新: `HubClientMod.java`（`requestOpenMenuEntry(Minecraft, String)` 追加）
- 更新: `HubMenuScreen.java`（狭画面初期インスペクタ直行オプション最小追加）
- 更新テスト: `HubMenuStateTest.java`
- 実機撮影用 clientBot シナリオ: `WorkbenchPanelBotScenario.java`（`src/clientBot` 隔離・本番 JAR 混入 0 件）

---

## 3. 完了条件（品質ゲート）

- [x] `fugu-crafting` / `fugu-companion-client` / `fugu-companion-fabric` 単体テスト全実行（`--rerun-tasks`）546/546 PASS＆`BOT_HITS=0`/`JIJ_BOT_HITS=0`
- [x] `javap -v FuguCraftingPlugin` で `FuguCore` 定数プール非依存（`FUGU_CORE_CP_HITS=0`）を確認
- [x] 独立コードパトロール Round 3 PASS（`P0:0/P1:0/P2:0`）→ [パトロール](../audits/2026-12-06-B-196-patrol.md)
- [x] 検証スロット `slot-2` 2-Bot ライブテスト `craft-affix` 2 回連続 16/16 PASS（`fuguOrViaErrorCount=0`）→ [検証記録](../audits/2026-12-06-B-196-verification.md)
- [x] 実クライアント OpenGL 撮影 `workbench-panel` 2 回連続 5/5 PASS ＆ 独立マルチモーダル Visual QA Round 2 全 5/5 枚 PASS（`P0:0/P1:0/P2:0`）→ [Visual QA](../audits/2026-12-06-B-196-visual-qa.md)
- [x] `main` 統合＆統合 `FuguCompanion-0.1.6-S9.jar` ローカル mods 配備＆レーン・worktree 片付け
