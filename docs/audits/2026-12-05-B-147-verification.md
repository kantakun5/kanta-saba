# B-147 検証ログ（案C `/menu` 超忠実チェストスロット棚＋スリム 3D 商人ドック＋デザイン正本 v2）

- **検証日**: 2026-12-05
- **ブランチ**: `feat/b147-mc-ui-redesign`（並列隔離 worktree `b147-ui-mockups`）
- **最終判定**: **CLOSED PASS**（単体テスト 196/196 PASS、独立パトロール Round 2 PASS、実機 2 連続 PASS、独立マルチモーダル Visual QA Round 2 PASS）

---

## 1. 実装・ドキュメント変更サマリ

- **承認済みモック**: [00-compare-4way.png](../design/mockups/b147/00-compare-4way.png) / [03-plan-c-menu-chest-dense.png](../design/mockups/b147/03-plan-c-menu-chest-dense.png)（生成スクリプト: [render_mockups.py](../design/mockups/b147/render_mockups.py)）
- **共通デザイン正本 v2**: [docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)（案C 準拠 `442×256` 2 コンテナ標準・`DISABLED_BTN_TEXT = 0xFF4A4A4A`・MC 26.2 `WithInactiveMessage` 対策・再利用テンプレートまで全面更新）
- **バッチ計画書**: [docs/batches/B-147-SHOP-UI-PLAN-C-MENU-FAITHFUL.md](../batches/B-147-SHOP-UI-PLAN-C-MENU-FAITHFUL.md)
- **コード改修**:
  - `fugu-companion-client`: `McUiPalette.java`, `McUiPaletteTest.java`, `ShopLayoutMath.java`, `ShopLayoutMathTest.java`
  - `fugu-companion-fabric`: `McGuiChrome.java`, `TraderShopScreen.java`

---

## 2. クリーンビルド・単体テスト・JAR 隔離

- **実行コマンド**: `:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon`
- **ログ**: [2026-12-05-B-147-gradle-test.log](2026-12-05-B-147-gradle-test.log)
- **単体テスト結果**: **196 / 196 PASS**（failures=0, errors=0, skipped=0）
  - `:fugu-companion-client:test`: **130 / 130 PASS**
  - `:fugu-companion-fabric:test`: **66 / 66 PASS**
  - `:fugu-companion-fabric:compileClientBotJava`: **BUILD SUCCESSFUL**
- **生成 JAR**: `FuguCompanion-0.1.6-S9.jar`（901,823 bytes）
  - **SHA-256**: `6C395EB935D511D7A59E85EE90530D73E1DD1047F4ED8198264397A7DE75209A`
  - **BOT_HITS**: **`0`**（外側 166 エントリ・内包 JiJ 3 本・`fabric.mod.json` すべて 0 件）

---

## 3. 実 Minecraft 26.2 クライアント試験（2 回連続 PASS）

| 回 | スロット | ランディレクトリ | Exit | reportPass | screenshots | fuguErrors | properties / ops 復元 SHA-256 | リース解放 |
|---|---|---|---|---|---|---|---|---|
| Run 1 | `slot-2` | `20261205-210804-slot-2-p29544-shop-ui-v2` | `0` | `True` | `6` | `0` | `match=True` / `match=True` | 解放済み |
| Run 2 | `slot-2` | `20261205-210944-slot-2-p6660-shop-ui-v2` | `0` | `True` | `6` | `0` | `match=True` / `match=True` | 解放済み |

### コミット済み OpenGL 実機エビデンス（Run 2）

- [01-shop-ui-pokke-buy.png](2026-12-05-B-147-evidence-shots/real-client-shop-ui-v2/01-shop-ui-pokke-buy.png)
- [02-shop-ui-pokke-haggle-deal.png](2026-12-05-B-147-evidence-shots/real-client-shop-ui-v2/02-shop-ui-pokke-haggle-deal.png)
- [03-shop-ui-zan-blackmarket-sell.png](2026-12-05-B-147-evidence-shots/real-client-shop-ui-v2/03-shop-ui-zan-blackmarket-sell.png)
- [04-shop-ui-lila-potion-extreme.png](2026-12-05-B-147-evidence-shots/real-client-shop-ui-v2/04-shop-ui-lila-potion-extreme.png)
- [05-shop-ui-hub-9traders.png](2026-12-05-B-147-evidence-shots/real-client-shop-ui-v2/05-shop-ui-hub-9traders.png)
- [06-world-3-redesigned-traders.png](2026-12-05-B-147-evidence-shots/real-client-shop-ui-v2/06-world-3-redesigned-traders.png)

---

## 4. 独立監査結果

- **独立パトロール Round 2（`agy-neon`）**: **PASS**（`P0: 0 / P1: 0 / P2: 2`）— [2026-12-05-B-147-patrol.md](2026-12-05-B-147-patrol.md)
- **独立マルチモーダル Visual QA Round 2（`gemini-4-neon-high`）**: **PASS**（`P0: 0 / P1: 0 / P2: 3`）— [2026-12-05-B-147-visual-qa.md](2026-12-05-B-147-visual-qa.md)

---

## 5. 安全境界確認

- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/pins.json`・`secrets/`・プレイヤー DB は完全未変更。
- `旧GUI` ボタン本番コード残存 0 件（サーバー側 `/shop classic` および非 Mod チェストフォールバックは維持）。
