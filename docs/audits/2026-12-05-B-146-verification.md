# B-146 検証結果: マイクラ純正風（`/menu` 準拠）UI デザインシステム標準化・ショップ UI 刷新・旧 GUI ボタン撤去

- **検証日**: 2026-12-05
- **最終判定**: **CLOSED PASS**
  - **再利用 UI デザイン正本**: [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) 作成、`AGENTS.md`・`docs/README.md`・`docs/NEXT-CONTEXT.md` へリンク統合（`McUiPalette` と 55/55 定数＋9/9 商人染料色が 1:1 完全一致）
  - **統一クリーン単体テスト（`--rerun-tasks`）**: **192/192 全 PASS（失敗 0・エラー 0・スキップ 0）** — [2026-12-05-B-146-gradle-test.log](2026-12-05-B-146-gradle-test.log)
    - `fugu-companion-client`: **126/126 PASS**（`McUiPaletteTest` 6 件 WCAG AA ≥4.5:1 検証・`ShopLayoutMathTest` 実効ページネーション検証含む）
    - `fugu-companion-fabric`: **66/66 PASS**（`compileClientBotJava` PASS）
  - **Companion 本番 JAR 隔離チェック**: `FuguCompanion-0.1.6-S9.jar`（887,199 B / SHA-256 `8705B6E78838EBC919A1B20409005ED78627D74500D95E30CEA26C084A518F97`）— **`OUTER_BOT_HITS=0` / `NESTED_BOT_HITS=0`**
  - **独立パトロール（Gemini 4 Neon）**: Round 2 **完全 PASS（P0: 0 / P1: 0 / P2: 0）** — [2026-12-05-B-146-patrol.md](2026-12-05-B-146-patrol.md)
  - **実 Minecraft 26.2 クライアント自動テスト `shop-ui-v2`（予約キュー経由 `slot-2` 初回実走・2 回連続）**: **2/2 連続 PASS（`fuguErrors=0`・`旧GUI` 不在＆4 タブ存在検証 PASS・SHA-256 復元一致）**
    - Run 1 (`20261205-200506-slot-2-p36788-shop-ui-v2`, `slot-2` port `1124`): `EXIT 0`, `reportPass=True`, `screenshots=6`, `fuguErrors=0`, `haggleBps=100 emotion=DEAL`, `properties`/`ops` SHA-256 一致
    - Run 2 (`20261205-200612-slot-2-p33084-shop-ui-v2`, `slot-2` port `1124`): `EXIT 0`, `reportPass=True`, `screenshots=6`, `fuguErrors=0`, `haggleBps=100 emotion=HAPPY`, `properties`/`ops` SHA-256 一致
  - **実クライアント OpenGL スクショ 6 枚 独立目視 Visual QA（Gemini 4 Neon `read_only`）**: Round 2 **完全 PASS（P0: 0 / P1: 0 / P2: 0）** — [2026-12-05-B-146-visual-qa.md](2026-12-05-B-146-visual-qa.md)
  - **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`)**: **完全未変更**（`plugins` 最新更新 `FuguRpg.jar@08/21/2026 21:29:06` 維持、`pins.json` 未変更）
  - **残留環境チェック**: `OPEN_VERIFY_PORTS=0` / `JAVAW_COUNT=0`

---

## 1. 実装・改修サマリ

| ファイル | 内容 |
|---|---|
| `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` | `/menu`（`generic_54.png`）・`InventoryScreen`・`MerchantScreen`・書見台/本 UI に準拠した再利用可能デザインシステム正本（色トークン 55 種＋9 染料色、4 隅カットベベル＆18×18 スロット幾何、ネオン禁止則、`McGuiChrome` 実装テンプレート、サーバーチェスト GUI 基準、Visual QA チェックリスト） |
| `AGENTS.md`, `docs/README.md`, `docs/NEXT-CONTEXT.md`, `docs/STATUS.md` | UI デザイン正本への参照リンク追加および `B-146` 完了反映 |
| `fugu-companion-client/.../ui/McUiPalette.java`, `McUiPaletteTest.java` | 純 Java カラートークン正本＋WCAG 2.1 コントラスト比／HSL 彩度ヘルパー。明石面（`#C6C6C6`）・無効カード面（`#A4A4A4`）・羊皮紙面（`#ECE4D0`）・暗面（`#262626`/`#1F1E1C`）すべての文字組み合わせで ≥4.5:1 を単体テストで自動保証 |
| `fugu-companion-client/.../shop/ShopLayoutMath.java`, `ShopLayoutMathTest.java` | サーバーページ×ローカルスクロールの実効ページネーション計算 `computePagination(...)`（ポッケ `1/2`、リラ `1/4`〜`4/4`）追加＋単体テスト |
| `fugu-companion-fabric/.../client/McGuiChrome.java` | 任意画面から再利用可能な MC 26.2 描画プリミティブ（`drawScreenBackdrop`, `drawContainerPanel`, `drawInsetWell`, `drawItemSlot`, `drawStoneCard`, `drawStageWell`, `drawParchmentSpeechBox`, `drawDarkCounter`, `drawProgressBar`, `drawActiveTabMarker`, `drawDividerVertical`/`Horizontal`） |
| `fugu-companion-fabric/.../client/TraderShopScreen.java` | 非ネオン `/menu` 風へ全面刷新、`旧GUI` ボタン完全撤去＆4 タブ全幅均等配置、売却カード `+¥...` 補完、実効ページネーション反映、`EditBox` プレースホルダー明度改善、割引価格幅フォールバック＆`pose` `try/finally`、Hub 時 `平常` バッジ非表示 |
| `fugu-companion-fabric/src/clientBot/.../ShopUiV2BotScenario.java` | `verifyShopTabChrome` を追加し、ライブ画面上で `旧GUI` ボタン不在と 4 タブ存在を自動検証 |

---

## 2. 配置物とバックアップ

| 配置先 | ファイル | サイズ | SHA-256 |
|---|---|---:|---|
| `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` | `FuguCompanion-0.1.6-S9.jar`（`BOT_HITS=0`） | 887,199 B | `8705B6E78838EBC919A1B20409005ED78627D74500D95E30CEA26C084A518F97` |
| `C:\Users\12100f\Desktop\26.2\client-mods\FuguCompanion-B146-mc-ui.jar` | 同上アーカイブコピー | 887,199 B | `8705B6E78838EBC919A1B20409005ED78627D74500D95E30CEA26C084A518F97` |

- **退避バックアップ**: `%APPDATA%\.minecraft\mods-backup\FuguCompanion-0.1.6-S9-before-b146.jar`

---

## 3. 実クライアント OpenGL スクリーンショット証跡（6 枚・Visual QA Round 2 PASS）

1. [01-shop-ui-pokke-buy.png](2026-12-05-B-146-evidence-shots/real-client-shop-ui-v2/01-shop-ui-pokke-buy.png)
2. [02-shop-ui-pokke-haggle-deal.png](2026-12-05-B-146-evidence-shots/real-client-shop-ui-v2/02-shop-ui-pokke-haggle-deal.png)
3. [03-shop-ui-zan-blackmarket-sell.png](2026-12-05-B-146-evidence-shots/real-client-shop-ui-v2/03-shop-ui-zan-blackmarket-sell.png)
4. [04-shop-ui-lila-potion-extreme.png](2026-12-05-B-146-evidence-shots/real-client-shop-ui-v2/04-shop-ui-lila-potion-extreme.png)
5. [05-shop-ui-hub-9traders.png](2026-12-05-B-146-evidence-shots/real-client-shop-ui-v2/05-shop-ui-hub-9traders.png)
6. [06-world-3-redesigned-traders.png](2026-12-05-B-146-evidence-shots/real-client-shop-ui-v2/06-world-3-redesigned-traders.png)
