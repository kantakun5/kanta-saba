# B-172 総合検証レポート（`/menu` Companion Hub UI クリーン抽出）

- **日付**: 2026-12-06
- **計画書**: [B-172-MENU-HUB-UI-EXTRACTION.md](../batches/B-172-MENU-HUB-UI-EXTRACTION.md)
- **参照元**: `quiet-wolf`（`wip/quiet-wolf-b135-b138-menu-hub-ui` / `744989a`、未変更・参照専用）
- **最終判定**: **CLOSED PASS**

---

## 1. 単体テスト・ビルド結果（全 4 モジュール 253/253 PASS）

| モジュール | テスト結果 | 備考 |
|---|---|---|
| `:fugu-core-api:test` | **7/7 PASS** | `HubPanelViewTest`（`dev.fugu.api.hub.*` SPI 契約） |
| `:fugu-command-hub:test` | **64/64 PASS** | `HubCatalogTest` / `HubDashboardServiceTest` / `HubPanelServiceTest` / `HubProtocolTest` / `HubWireCodecTest` / `MailboxIconsTest`（廃止 `FuguServerShop` 0 件ガード・`minionsell status` 統一・C1 制御文字拒否含む） |
| `:fugu-crafting:test` | **93/93 PASS** | `CraftingHubPanelProviderTest`（B-160 全 12 種アフィックス・`ACT_OPEN_GUI`・非同期例外非ハング含む）、`FuguCraftingPlugin` 定数プール隔離を `javap -v` で確認 |
| `:fugu-companion-fabric:test` | **89/89 PASS** | Hub 系 5 スイート 19 件含む。`HubMenuScreen.java` / `HubLayoutMath.java` / `mailbox.png` / `mailbox_pending.png` は `quiet-wolf` と **SHA-256 完全一致（UI 無変更）** |
| **合計** | **253/253 PASS** | 失敗 0 / エラー 0 / スキップ 0 |

### 静的隔離・非復活ゲート
- **廃止 `FuguServerShop` / `servershop` / `shop_search` 参照**: **0 件**
- **Companion 本番 JAR 隔離**: `BOT_HITS=0` / `JIJ_BOT_HITS=0`
- **キーバインド**: `M`（`GLFW_KEY_M`、`KeyMapping.Category.MISC`、`main` の `jobSkill2Key = H` と衝突 0）

---

## 2. 独立クロスパトロール結果

| 対象 | 担当 | 判定 | レポート |
|---|---|---|---|
| Wave 1B（クライアント `fugu-companion-fabric`） | Claude Opus 5.5 (High) | **PASS**（P0: 0 / P1: 0 / P2: 3） | [2026-12-06-B-172-patrol-client.md](2026-12-06-B-172-patrol-client.md) |
| Wave 1A（サーバー＆プロトコル整合） | Gemini 4 Neon XHigh | **Round 2 PASS**（P0: 0 / P1: 0 / P2: 2） | [2026-12-06-B-172-patrol-server.md](2026-12-06-B-172-patrol-server.md) |

- Round 1 で検出された P1 3 件（`b135-menu-hub.mjs` Step 6 の `fugu_raid` 遅延生成対応、未実装 `fugu_packs`/`fugu_pay` 除去、`minionsell` → `minionsell status` 統一）およびコード P2 5 件＋ルート一時ファイル `fabric.mod.json`（P2-7）をすべて解消済み。

---

## 3. ライブ検証結果（`slot-2`）

### 3.1 2-Bot ライブテスト `b135-menu-hub`（2 回連続 PASS）

| 回 | 結果 | ステップ | `fuguOrViaErrorCount` | `properties` / `ops.json` SHA-256 | 証跡 |
|---|---|---|---|---|---|
| Run 1 | **PASS** (`EXIT 0`, 64.8s) | **7/7 PASS** | `0` | 一致 (`true`) | [run1-b135-menu-hub.json](2026-12-06-B-172-evidence-shots/run1-b135-menu-hub.json) |
| Run 2 | **PASS** (`EXIT 0`) | **7/7 PASS** | `0` | 一致 (`true`) | [run2-b135-menu-hub.json](2026-12-06-B-172-evidence-shots/run2-b135-menu-hub.json) |

- 検証項目: 未読郵便 CMD `11002`（slot 47 & 22）→ 報酬タブ保持 → 受取後 CMD `11001` → 経済タブ `/bukka` → `/menu chest`・`/menu economy` フォールバック → `fugu_raid` ワールドでの Fail-Closed 拒否（`レイド中は /menu を開けません`＋ウィンドウ未開放）。

### 3.2 実クライアント OpenGL 撮影 ＆ 独立 Visual QA

- **実行**: `slot-2`（`127.0.0.1:1124`）、`real-client-test.ps1 -Scenario menu-hub` → **PASS**（`CLIENT exit=0`、`timedOut=False`、`reportPass=True`、9/9 ステップ、`screenshots=7`、`fuguErrors=0`、`properties`/`ops` SHA-256 一致）
- **証跡 JSON**: [report.json](2026-12-06-B-172-evidence-shots/real-client/report.json) / [summary.json](2026-12-06-B-172-evidence-shots/real-client/summary.json)
- **独立 Visual QA（Claude Sonnet 5.5 High）**: **PASS**（[2026-12-06-B-172-visual-qa.md](2026-12-06-B-172-visual-qa.md) — `F-1` は既存 `main` の `MailboxIcons` サーバーリソースパック仕様と証明済み・退行 0）

| # | ファイル | 内容 |
|---|---|---|
| 01 | [01-menu-hub-home.png](2026-12-06-B-172-evidence-shots/real-client/01-menu-hub-home.png) | `/menu` Companion Hub ホーム（残高 `185,592.91`・封筒アイコン・`Day 21 (+160%)`・11 タブ・`ショップ` 表示） |
| 02 | [02-menu-hub-economy-balance.png](2026-12-06-B-172-evidence-shots/real-client/02-menu-hub-economy-balance.png) | 内蔵インラインパネル「残高」 |
| 03 | [03-menu-hub-economy-bukka.png](2026-12-06-B-172-evidence-shots/real-client/03-menu-hub-economy-bukka.png) | 内蔵インラインパネル「物価かご」（`144 コイン`） |
| 04 | [04-menu-hub-craftlevel-status.png](2026-12-06-B-172-evidence-shots/real-client/04-menu-hub-craftlevel-status.png) | `CraftingHubPanelProvider` 進捗（`Lv.3`・`117 個`・`あと 33 個`・`3.4%`・`付け直し台を開く` ボタン） |
| 05 | [05-menu-hub-craftlevel-guide-12.png](2026-12-06-B-172-evidence-shots/real-client/05-menu-hub-craftlevel-guide-12.png) | 付加効果・レアリティ・金床継承ガイド（B-160 12 種対応） |
| 06 | [06-menu-hub-to-craft-gui.png](2026-12-06-B-172-evidence-shots/real-client/06-menu-hub-to-craft-gui.png) | 「付け直し台を開く」押下による 54 枠 `作業台レベル・付け直し` GUI 遷移 |
| 07 | [07-menu-chest-fallback.png](2026-12-06-B-172-evidence-shots/real-client/07-menu-chest-fallback.png) | `/menu chest` バニラ 54 枠フォールバック |

---

## 4. 検証済み成果物 SHA-256

| JAR | サイズ | SHA-256 |
|---|---:|---|
| `FuguCore-0.1.0-S3.jar`（`dev.fugu.api.hub.*` 同梱） | `17,320,808 B` | `AEAB6779CDB4FA533640C7ECACE250D05638C51276E697C71AA23CC6207BF4BE` |
| `FuguCommandHub-0.1.0-HUB.jar` | `170,553 B` | `0F188BE836A5F076CA2D2D6C89917A2549CB3D5F0F43A67B6972D90738239BC6` |
| `FuguCrafting-0.1.0-CRAFTING.jar` | `163,958 B` | `DAA3088E2FBAF29FE7F127210EF979CF6B958F1D91435237FFA50544EB7E8C0A` |
| `FuguCompanion-0.1.6-S9.jar`（worktree 検証時） | `1,299,937 B` | `E13A84F6EC38A2D2839D8BF5C0801170F7EB5C37F19111B30E1EFF4F67CB28CC` |
| `FuguCompanion-0.1.6-S9.jar`（`main` 統合版・B-171+B-172） | `1,304,962 B` | `94B570C6739BD69D7D46FC9A3759C1448C0CF0A15B5D861A4E067392DD7D3DC8` |

- `main` マージ（`7463b10`）後に `:fugu-core-api:test :fugu-command-hub:test :fugu-crafting:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:jar --no-daemon` 全 PASS・`BOT_HITS=0` / `JIJ_BOT_HITS=0`・`HUB_HITS=6` を確認済み。
