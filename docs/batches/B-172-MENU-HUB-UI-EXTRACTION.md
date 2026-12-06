# B-172 — `/menu` Companion Hub UI クリーン抽出＆`main` 統合（`quiet-wolf` サルベージ・UI 無変更）

- **状態**: `CLOSED（PASS）`（2026-12-06 完了）
- **参照元アーカイブ**: `quiet-wolf`（`wip/quiet-wolf-b135-b138-menu-hub-ui` / `744989a`、マージ禁止・参照専用）
- **対象モジュール**: `fugu-core-api`, `fugu-command-hub`, `fugu-crafting`, `fugu-companion-fabric`, `docs`
- **ユーザー確定方針**: `quiet-wolf` から `/menu` 専用 Companion UI を **UI デザイン無変更** でクリーン抽出し、廃止済み `fugu-server-shop` を復活させず・現行 `main` の新機能（`/kasegi`, `/kabu news`, `/casino`, `/raid`, `/craftlevel` v2 等）を 100% 維持した状態で `main` へ統合する。

---

## 1. ゴール / 非ゴール

### ゴール
1. **`fugu-core-api` SPI 抽出**: `dev.fugu.api.hub.{HubPanelProvider, HubPanelRequest, HubPanelView}` と単体テストを `quiet-wolf` から抽出。
2. **`fugu-command-hub` ハブ基盤抽出＆現行 `main` 整合**:
   - `fugu:hub_s2c` / `fugu:hub_c2s` 通信・9 カテゴリ＋ホーム＋`OP専用` カタログ・リアルタイムダッシュボード・インラインパネル基盤（内蔵 `fugu_balance` / `bukka` / `bottle_exp`＋`ServicesManager` 動的解決）を抽出。
   - 現行 `main` の `EarningGuide*`（`/kasegi`）・`PriceBasketHistoryStore`・`kabu news`・`casino`・`raid`・`craftlevel` v2・`FuguVillagerBridge`（`/shop`）を 100% 保持し、廃止済み `FuguServerShop` 参照を 0 件にする。
   - `HubPanelProvider` 未登録の項目は `OPEN_MENU` 送信時に自動で `inlineView=false`（通常詳細＋緑の実行ボタン）へフォールバックさせ、壊れた「プロバイダ未登録」パネルを出さない。
3. **`fugu-crafting` インラインパネル連携**: `CraftingHubPanelProvider` を B-160 全 12 種アフィックス対応＋「付け直し台を開く」アクション付きで登録。
4. **`fugu-companion-fabric` `/menu` UI 抽出（UI 無変更）**:
   - `HubMenuScreen` / `HubLayoutMath` / `HubMenuModel` / `HubMenuState` / `HubPinStore` / `HubProtocolClient` / `HubClientMod` / `HubNetworking` / `mailbox.png`・`mailbox_pending.png` を UI 無変更で移植。
   - キーバインドは現行 `main` の `jobSkill2Key (H)` と衝突しない `M`（`GLFW_KEY_M`、`KeyMapping.Category.MISC`）を使用。
   - `companion-required: false` 維持（非 Mod クライアントおよび `/menu chest` は従来どおりチェスト GUI 動作）。

### 非ゴール
- `HubMenuScreen` の見た目・配色・石 UI 化（ユーザー指示により UI 無変更）。
- `quiet-wolf` ブランチの直接マージ、`fugu-server-shop` の復活、他並列セッション担当モジュール（`fugu-combat`, `fugu-player-ux`, `fugu-jukebox`, `fugu-rpg`, `fugu-market`, `fugu-discord-hub`, `fugu-mob-bridge`）の改変。
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` および `pins.json` の変更。

---

## 2. レーン分割

| レーン | 担当 | 担当範囲（非重複） |
|---|---|---|
| **Wave 1A** | `agy-claude` | `fugu-core-api`, `fugu-command-hub`, `fugu-crafting`, `distribution/live-test/scenarios/b135-menu-hub.mjs` |
| **Wave 1B** | `agy-neon` | `fugu-companion-fabric`（`hub/`・テクスチャ・lang・`FuguCompanionClient` 最小フック） |
| **Wave 2** | 独立パトロール（`agy-neon-xhigh`） | 全差分監査・`FuguServerShop` 0 件確認・`BOT_HITS=0`・単体テスト独立再実行 |
| **Wave 3** | 指揮官 | 検証スロット配備・ライブテスト 2 連続 PASS・実クライアント `/menu` OpenGL 撮影＋独立 Visual QA・`main` 統合・片付け |

---

## 3. 完了条件

- [x] 4 モジュール単体テスト＆ビルド全 PASS（253/253 PASS：`fugu-core-api` 7 + `fugu-command-hub` 64 + `fugu-crafting` 93 + `fugu-companion-fabric` 89）
- [x] `FuguServerShop` 参照 0 件、`BOT_HITS=0` / `JIJ_BOT_HITS=0`、UI 4 ファイル `quiet-wolf` SHA-256 完全一致
- [x] 独立パトロール PASS（[クライアント](../audits/2026-12-06-B-172-patrol-client.md) / [サーバー R2](../audits/2026-12-06-B-172-patrol-server.md)：P0: 0 / P1: 0）
- [x] 検証スロット `slot-2` で `b135-menu-hub` ライブテスト 2 回連続 7/7 PASS（`fuguVia=0`）
- [x] 実クライアント OpenGL `/menu` 7 枚撮影＋独立 Visual QA PASS（[Visual QA](../audits/2026-12-06-B-172-visual-qa.md) / [総合検証](../audits/2026-12-06-B-172-verification.md)）
- [x] `main` 統合・`slot-1` 配置・worktree 片付け
