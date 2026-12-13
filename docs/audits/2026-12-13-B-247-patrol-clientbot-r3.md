# B-247 独立コードパトロール再監査レポート（clientBot / r3）

- **対象日**: 2026-12-13
- **対象バッチ**: B-247（実機ショーケース撮影モード）
- **前回レポート**: `docs/audits/2026-12-13-B-247-patrol-clientbot-r2.md`（PASS）
- **監査対象範囲**: `git diff HEAD -- fugu-companion-fabric/` および未追跡ファイル
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CookingUiBotScenario.java`
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CookingShowcaseHelper.java`
- **判定**: **PASS**
- **検出件数**: `P0: 0` / `P1: 0` / `P2: 0`

---

## 1. 監査チェック結果

| # | チェック項目 | 判定 | 確認内容・根拠 |
|---|---|---|---|
| 1 | 変更範囲制限（`src/clientBot` 以外への変更ゼロ） | **PASS** | `git status --short fugu-companion-fabric/` 上、変更は `CookingUiBotScenario.java`、新規追加は `CookingShowcaseHelper.java` の 2 ファイルのみ。いずれも `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/` 配下であり、`src/main`・`src/client` への変更は 0 件。 |
| 2 | 通常モード（`FUGU_BOT_COOKING_SHOWCASE` 未設定）の完全保護 | **PASS** | `showcaseMode` は `FUGU_BOT_COOKING_SHOWCASE=1` または `-Dfugu.bot.cookingShowcase=true` のみ有効。未設定時はタイムアウト（`220_000ms`）、ステージ構築、シード投入、出力ファイル名、タブ遷移、クリーンアップが完全に既存経路のまま維持。`CookingUiBotScenario.java` 内の `set from entity @s SelectedItem` も既存 3 箇所（L922/L928/L934）で不変。`tickCleanup`/`failAndStop` の `setHudHidden(client, false)` は非表示時のみトグルする冪等・null 安全実装。 |
| 3 | リソースリーク防止（HUD 非表示・スニーク・エンティティ・調理設備・ブロック） | **PASS** | ・**HUD 非表示**: `setHudHidden(client, false)` が `tickShowcaseCloseupSetup`・`tickCleanup`・`failAndStop`（`bestEffortCleanup` より前）で復元。<br>・**スニーク**: `keyShift` と `player.setShiftKeyDown` を通常設置完了後（L1197-1198）、`tickCleanup`（L1647-1650）、`bestEffortCleanup`（L2039-2044）で解除。<br>・**エンティティ／設備／ブロック**: `cleanupShowcaseStage` が `kill @e[tag=fugu_b247_showcase]`、`cook admin clearstations/clearfeasts/clearskillets`、`fill 10290 148 10290 10310 156 10310 minecraft:air`（3,969 ブロック、配置範囲 `[10290..10310]×[148..154]×[10290..10304]` を完全包含）と `clear @s` を正常終了・`failAndStop` 双方で実行。キッチン撮影後の個別撤去（L1214-1226）も `y=149` 床を破壊せず `y=150..152` を撤去。 |
| 4 | コマンド長（220 文字以内）および脆弱な `distance=` セレクタ排除 | **PASS** | 全ショーケースコマンドの最大長は `/give`（`ai:b247_hamburg`）の **203 文字**、`data merge entity` が **193 文字**、`summon minecraft:item` が **164 文字**、`CookingShowcaseHelper` 経由が最大 **120 文字**で、すべて 220 文字以内。対象 2 ファイルに `distance=` セレクタは 0 件で、固有タグ（`fugu_b247_disp_<idx>` / `fugu_b247_frame_<idx>` / `fugu_b247_drop`）＋`limit=1` および共通タグ `fugu_b247_showcase` に統一。 |
| 5 | `overlayClearTicks` / `client.gui.overlay()` 制御の安全性 | **PASS** | L247-263 で `showcaseMode && packLoaded && phase != Phase.CLEANUP && phase != Phase.FINISH && phase != Phase.DONE` に限定されており、`CLEANUP`/`FINISH`/`DONE` でデッドロックしない。上位の `hardTimeoutMs` 判定（L233）の後に実行されるためオーバーレイ滞留時もタイムアウトで確実に終了。`CLEAN_FRAME_WAIT` 中にオーバーレイが出た場合も `cleanTicks = CLEAN_FRAME_TICKS` へ巻き戻して安全に再待機する。 |

---

## 2. 指摘事項

なし（`P0: 0` / `P1: 0` / `P2: 0`）。
