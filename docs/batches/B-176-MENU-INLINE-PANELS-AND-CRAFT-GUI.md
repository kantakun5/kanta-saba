# B-176 — `/menu` インラインパネル拡充 ＆ クラフト付け直し GUI `/menu` 内統合

- **状態**: `CLOSED（PASS）`（2026-12-06 完了・検証環境配備済み・本番未変更）
- **参照元**: `quiet-wolf`（`wip/quiet-wolf-b135-b138-menu-hub-ui` / `744989a`、参照専用・変更禁止）
- **対象モジュール（他稼働レーン非重複 8 モジュール）**:
  - `fugu-crafting`, `fugu-command-hub`
  - `fugu-core-plugin`, `fugu-player-ux`, `fugu-jobs-bridge`, `fugu-minion-bridge`, `fugu-rpg`, `fugu-gacha`
- **非対象（他稼働レーン占有中・接触禁止）**:
  - `fugu-discord-hub`, `fugu-media-gateway`, `fugu-media-bridge`, `fugu-companion-client`, `fugu-companion-fabric`（`ses-b168`）
  - `fugu-raid`（`ses-b173`）
  - `fugu-villager-bridge`, `fugu-auction`, `fugu-sign-shop`（`ses-b174`）
  - 廃止済み `fugu-server-shop`（復活厳禁）

---

## 1. ゴール

1. **クラフト付け直し GUI を `/menu` インラインパネル内へ完全統合（`fugu-crafting` + `fugu-command-hub`）**:
   - `CraftingHubPanelProvider` を 3 タブ化（**`付け直し台`**〔既定〕・`進捗・レベル`・`12種図鑑` ＋ `チェスト版` ボタン維持）。
   - `/menu` を閉じずに、インベントリ内の付加付き対象装備を一覧からクリック選択（既定はメインハンド／先頭対象装備）し、所持コイン・現在レアリティ・付加効果・リロール回数・**全体リロール費用**・**レア維持リロール費用**を確認してそのままインライン実行可能にする。
   - 課金・スナップショット検証・Epic/Legendary 2 クリック確認（300ms デバウンス）・不整合/例外/停止時の全額自動返金・効果音/粒子は既存の `RerollService` を 100% 共有し、二重実装や抜け道をゼロにする。リロール後は `refreshDashboard=true` で `/menu` ヘッダー残高も即時更新する。
   - `HubCatalog` で `craftlevel` をホーム初期ピン留め（`defaultPinned=true`）にし、`/menu` を開いてすぐアクセス可能にする。また `pet`（B-169 専用 Companion UI 実装済み）の不要なインライン上書きを行わず専用 UI 導線を維持する。
2. **空き 6 プラグインのインラインパネル一括導入（計 16〜17 エントリ追加 → 合計 20 パネル稼働）**:
   - **`fugu-core-plugin`**（`CoreHubPanelProvider`）: `fugu_mailbox`（郵便一覧）・`fugu_claim`（一括受取）・`hud`（HUD トグル）・`coords_gui`（座標共有/TAB 公開）・`difficulty`（稼働日/モブ強化）・`op_core`（OP 管理）。※未実装の `fugu_packs` / `fugu_pay` は除外。
   - **`fugu-player-ux`**（`BaltopHubPanelProvider` + `PlayerUxHubPanelProvider`）: `baltop`（お金持ちランキング）・`deathcoords`（死亡座標 5 件）・`rtp`（ランダム TP 状態＆実行）・`mirror`（帰還ミラー状態＆実行）。※`pet` は B-169 専用 Companion UI を維持するため登録しない。
   - **`fugu-jobs-bridge`**（`JobsTaxHubPanelProvider` + `JobsOpHubPanelProvider`）: `tax`（職業累進税）・`op_jobs`（OP 管理）。
   - **`fugu-minion-bridge`**（`MinionHubPanelProvider`）: `minionsell`（状態確認・ON/OFF 切替・手動売却）。
   - **`fugu-rpg`**（`RpgHubPanelProvider`）: `progress`（生涯 XP・SP・追いつき補正・ハント状態）・`op_rpg`（OP 管理）。
   - **`fugu-gacha`**（`SlotOddsHubPanelProvider` ＋ `op_casino` 整合確認）: `slot_odds`（スロット当選確率表）。※`slot_play` は B-170 Casino Reborn 専用 UI 導線を維持するため登録しない。
3. **安全設計要件**:
   - `FuguCore` 任意依存（`softdepend`）プラグインは `HubPanelBridge`＋`Class.forName(..., false, loader)` で定数プールを隔離し、`FuguCore` 不在/旧版でもクラッシュせず `INFO` ログでスキップ。
   - 全 `HubPanelProvider` の非同期実行は `Throwable` を捕捉し 10 秒タイムアウトハングを防止。
   - `FuguServerShop` / `fugu_packs` / `fugu_pay` 参照 0 件、`fugu-companion-fabric` 差分 0。

---

## 2. 並列レーン分割（Wave 1 非重複）

| レーン | 担当 | 対象モジュール |
|---|---|---|
| **Wave 1A** | `agy-claude` | `fugu-crafting`, `fugu-command-hub`（クラフト付け直し GUI インライン統合＋`craftlevel` ホーム導線） |
| **Wave 1B** | `agy-neon` | `fugu-core-plugin`（`CoreHubPanelProvider` 抽出・現行 `main` 整合・`fugu_packs`/`fugu_pay` 除外） |
| **Wave 1C** | `agy-neon` | `fugu-player-ux`, `fugu-minion-bridge`, `fugu-jobs-bridge`（`baltop`/`deathcoords`/`rtp`/`mirror`/`minionsell`/`tax`/`op_jobs`、`pet` 非乗っ取り） |
| **Wave 1D** | `agy-claude` | `fugu-rpg`, `fugu-gacha`（`progress`/`op_rpg`/`slot_odds`/現行 Casino・Gacha 整合） |
| **Wave 2** | 独立パトロール（別モデル） | 8 モジュール全差分監査・`FuguServerShop`/抜け道/定数プール隔離・全テスト独立再実行 |
| **Wave 3** | 指揮官 | 検証スロット全 8 JAR 配備・2-Bot ライブテスト 2 連続 PASS・実クライアント OpenGL 撮影（インラインクラフトリロール＆各新パネル）＋独立 Visual QA・`main` 統合・`slot-1` 配置・片付け |

---

## 3. 完了条件

- [x] 全 8 モジュール単体テスト＆JAR ビルド全 PASS（685/685 PASS + 既知環境 skip 1）
- [x] 独立パトロール PASS（Round 2: P0: 0 / P1: 0 / 未解消 P2: 0 → [パトロール](../audits/2026-12-06-B-176-patrol.md)）
- [x] 検証スロットで 2-Bot ライブテスト 2 回連続 PASS（`slot-1` `b135-menu-hub` 2 連続 7/7 PASS＋`craft-affix` 16/16 PASS、`fuguVia=0`）
- [x] 実クライアント OpenGL 撮影（`/menu` 内クラフト付け直し実リロール・`baltop`・`difficulty`・`fugu_mailbox`・`minionsell`・`progress`・`slot_odds` 計 9 枚）＋独立 Visual QA Round 4 PASS（P0: 0 / P1: 0 / P2: 0 → [Visual QA](../audits/2026-12-06-B-176-visual-qa.md)）
- [x] `main` 統合・`slot-1` 配置・worktree＆レーン片付け → [検証レポート](../audits/2026-12-06-B-176-verification.md)
