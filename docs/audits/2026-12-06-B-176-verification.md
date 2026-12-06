# B-176 検証レポート（`/menu` インラインパネル拡充 ＆ クラフト付け直し GUI 統合）

- **対象バッチ**: [B-176-MENU-INLINE-PANELS-AND-CRAFT-GUI.md](../batches/B-176-MENU-INLINE-PANELS-AND-CRAFT-GUI.md)
- **実施日**: 2026-12-06
- **判定**: **CLOSED（PASS）** — 8 モジュール単体全 PASS、独立コードパトロール R2 PASS（P0:0/P1:0/P2:0）、検証スロット 2-Bot ライブテスト 3 本全 PASS（`fuguVia=0`）、実クライアント OpenGL 9 枚＋独立 Visual QA R4 PASS（P0:0/P1:0/P2:0）、`fugu-companion-fabric` 変更 0 件

---

## 1. 実装サマリー（8 モジュール・新規インラインパネル 17 件＋クラフト付け直し統合）

1. **クラフト付け直し GUI の `/menu` インライン完全統合（`fugu-crafting` + `fugu-command-hub`）**:
   - `CraftingHubPanelProvider` を 3 タブ化（既定 `Tab.REROLL` 付け直し台・`Tab.STATUS` 進捗/確率・`Tab.GUIDE` 12 種図鑑＋`チェスト` 54 枠 GUI ボタン）。
   - `/menu` を閉じずにインベントリ対象装備（`sel_0`..`sel_35`）をクリック選択し、`全体リロール`・`レア維持リロール` を直接実行。課金・スナップショット検証・Epic/Legendary 2 クリック確認・300ms デバウンス・自動返金・SE/粒子は `RerollService#attemptRerollWithOutcome` を 100% 共有。選択スロット消失時のサイレント別装備切替禁止ガード（Patrol P1-1）実装済み。成功時は `refreshDashboard=true` で `/menu` ヘッダー残高を即時更新。
   - `HubCatalog` で `craftlevel` をホーム初期ピン留め（`defaultPinned=true`）に設定し、`pet`（B-169 専用 UI）は `keepOpen=false` を明示維持。
2. **6 プラグインへのインラインパネル展開（計 17 エントリ追加 → 内蔵 3＋クラフト 1＋6 プラグイン 17＋既存接続分を含め実機 `inline=23` パネル稼働）**:
   - **`fugu-core-plugin`**: `fugu_mailbox`, `fugu_claim`（`MailboxClaimRunner#claimBatchDetailed` 共有で B-158 個数配送を維持）, `hud`, `coords_gui`, `difficulty`, `op_core`（未実装 `fugu_packs`/`fugu_pay`・廃止 `FuguServerShop` は 0 件）。
   - **`fugu-player-ux`**: `baltop`, `deathcoords`, `rtp`, `mirror`（`pet` は B-169 専用 UI 維持のため未登録）。
   - **`fugu-minion-bridge`**: `minionsell`（状態確認・ON/OFF 切替・OP 2 段階手動実行）。
   - **`fugu-jobs-bridge`**: `tax`, `op_jobs`。
   - **`fugu-rpg`**: `progress`, `op_rpg`。
   - **`fugu-gacha`**: `slot_odds`, `op_casino`（`slot_play` は B-170 Casino Reborn 専用 UI 維持のため未登録）。
3. **安全設計**:
   - `FuguCore` 任意依存の全 6 プラグインで `*HubPanelBridge`＋`Class.forName(..., false, loader)` による定数プール隔離を実装し、`javap -v` で主クラスの `dev/fugu/api/hub/HubPanel*` 参照 **0 件** を確認。
   - 全プロバイダの非同期/メインスレッド処理で `Throwable` を捕捉し 10 秒ハングを防止。
   - `fugu-companion-fabric` 差分 0 件（100% サーバー側拡張、既存 `FuguCompanion-0.1.6-S9.jar` でそのまま稼働）。

---

## 2. 自動テスト・独立パトロール結果

### 2-1. 全 8 モジュール Gradle 単体テスト

- Patrol R2 全強制再実行（`--rerun-tasks --no-daemon`）: **686 件中 685 PASS / 0 FAIL / 0 ERROR / 1 SKIP**（SKIP 1 件は既知環境依存 `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`）。
- Visual QA R2/R3 軽微レイアウト調整後の再実行（`:fugu-crafting:test`, `:fugu-core-plugin:test`, `:fugu-gacha:test`）: すべて **BUILD SUCCESSFUL（0 FAIL）**。

| モジュール | テスト件数 | PASS | FAIL | SKIP | 最終 JAR SHA-256（`b176-menu-panels` ビルド） |
|---|---:|---:|---:|---:|---|
| `fugu-command-hub` | 65 | 65 | 0 | 0 | `0E699255398460C3A4F86277FC3175E864A822AA1930F9551A6CA060325172B2` |
| `fugu-crafting` | 99 | 99 | 0 | 0 | `AA0DD50A5CA10F988AC7E991F449977E57376C56B87ABD692766381213176E6A` |
| `fugu-core-plugin` | 101 | 100 | 0 | 1 | `15FC8561A4718E55700A6A7031D1FD572AB64C4B4E5D036ACA250B4E24CD38D8` |
| `fugu-player-ux` | 78 | 78 | 0 | 0 | `C967C65A80C06FA7C30FDF17509BDF912DBC2FF12C1A932F29324485ADADC028` |
| `fugu-minion-bridge` | 43 | 43 | 0 | 0 | `F01207B64FF8C1657A38AD69E1AFBB51F21E6799577AE5BB349A2FDD715B7F04` |
| `fugu-jobs-bridge` | 29 | 29 | 0 | 0 | `6006A78E6F7B802206A57B61541F472F0F22880369BE6FE586479D63B997D2C0` |
| `fugu-rpg` | 111 | 111 | 0 | 0 | `3EE4733932E4ADF8C262EFF21B6E077C200CC6ED46B2A2333201D2681C15AD8F` |
| `fugu-gacha` | 160 | 160 | 0 | 0 | `844995715D58EE91143777DD4FA92260008ECE5DD09FCCC0A5DFBCAAD895FE2F` |
| **合計** | **686** | **685** | **0** | **1** | 全 8 JAR ビルド＆検証スロット配備確認済み |

### 2-2. 独立コードパトロール（`agy-neon-xhigh`）

- 詳細: [2026-12-06-B-176-patrol.md](2026-12-06-B-176-patrol.md)
- Round 1: `FAIL（P0: 0 / P1: 1 / P2: 5）` → P1-1（選択スロット消失時サイレント切替防止）および P2-1〜P2-5 全 6 件を修正・単体テスト追加。
- **Round 2**: **PASS（P0: 0 / P1: 0 / 未解消 P2: 0）**、定数プール隔離 6/6 PASS、`FuguServerShop`/`fugu_packs`/`fugu_pay` 0 件確認。

---

## 3. 検証サーバー 2-Bot ライブテスト ＆ 実クライアント OpenGL 検証

### 3-1. `slot-1` 2-Bot ライブテスト（`fuguVia=0`・`properties/ops` バイト復元一致）

| シナリオ | 実行回数 | 結果 | 証跡 |
|---|---|---|---|
| `b135-menu-hub` | Run 1 | **7/7 PASS**（`fuguVia=0`・`EXIT 0`） | [run1-b135-menu-hub.json](2026-12-06-B-176-evidence-shots/run1-b135-menu-hub.json) |
| `b135-menu-hub` | Run 2（連続） | **7/7 PASS**（`fuguVia=0`・`EXIT 0`） | [run2-b135-menu-hub.json](2026-12-06-B-176-evidence-shots/run2-b135-menu-hub.json) |
| `craft-affix`（B-160 回帰） | Run 1 | **16/16 PASS**（`fuguVia=0`・`EXIT 0`） | [run1-craft-affix.json](2026-12-06-B-176-evidence-shots/run1-craft-affix.json) |

### 3-2. 実 Fabric 26.2 クライアント OpenGL 9 カット撮影 ＆ 独立 Visual QA

- 実行: `real-client-test.ps1 -Scenario menu-panels -Target C:\Users\12100f\Desktop\26.2`（`slot-1`＋`gui-client` リース下、撮影後一時ボットシナリオは完全撤去し `fugu-companion-fabric` 差分 0）。
- 実機結果: `CLIENT exit=0`, `reportPass=True`, `entries=78`, `inline=23`, `craftPinnedOnHome=true`, `rerollExecuted=true`（実 SINK `-1,500F`・残高 `269,353.78 -> 267,853.78`・リロール回数 `0 -> 1`・効果更新）, `screenshots=9`, `fuguErrors=0`。
- 独立 Visual QA（`gemini-4-neon-high`）: Round 4 **PASS（P0: 0 / P1: 0 / P2: 0・全 9 枚 `OK`）** → [2026-12-06-B-176-visual-qa.md](2026-12-06-B-176-visual-qa.md)。

---

## 4. 非影響確認

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`quiet-wolf`: **一切未変更**。
- 他稼働レーン占有モジュール（`fugu-companion-fabric`, `fugu-discord-hub`, `fugu-media-*`, `fugu-raid`, `fugu-villager-bridge`, `fugu-auction`, `fugu-sign-shop`）: **コミット差分 0 件**。
