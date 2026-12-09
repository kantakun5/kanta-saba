# Batch B-214: KantaLab へ B-200 / B-196 / B-176 ショーケース反映 ＆ 公開サイト全体（KantaLab・`/fugu`）の専用クライアント必須方針統一

- **状態**: `CLOSED`（完了日: 2026-12-09 / 最終受入: GO）
- **作成日**: 2026-12-09
- **関連バッチ**: [B-200](./B-200-COMPANION-REQUIRED-GATE.md) / [B-196](./B-196-WORKBENCH-COMPANION-PANEL.md) / [B-176](./B-176-MENU-INLINE-PANELS-AND-CRAFT-GUI.md) / [B-212](./B-212-KANTALAB-B199-ALCHEMY-FURNACE-SHOWCASE.md)
- **検証記録**: [2026-12-09-B-214-kantalab-verification.md](../audits/2026-12-09-B-214-kantalab-verification.md)

---

## 1. ゴール / 非ゴール

### ゴール
1. `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / `https://knt5.com/progress/`、ポート `127.0.0.1:8002`）の公開カタログへ、完了済み（全ゲート PASS・`main` 統合済み）の以下 3 バッチを最上位ショーケースとして反映する：
   - **B-200**: `feat-companion-required-gate`（カテゴリ `life`・実装日 `2026-12-07`・実クライアント PNG 4 枚・レート `rate-companion-required-gate`）
   - **B-196**: `feat-workbench-companion-panel`（カテゴリ `gacha`・実装日 `2026-12-06`・実クライアント PNG 5 枚・レート `rate-workbench-companion-panel`）
   - **B-176**: `feat-menu-inline-panels-and-craft-reroll`（カテゴリ `life`・実装日 `2026-12-06`・実クライアント PNG 6 枚・レート `rate-menu-inline-panels-v2`）
2. `mc-live-hub` 公開カタログ全域（`collector.py` の機能説明・コマンド説明・キャプション・レート説明）に残存している旧方針表現（「バニラ参加でも」「専用クライアント未導入でも」「非導入向け」「バニラは54枠チェスト」等）を、**参加は専用クライアント MOD 必須＋既存 `classic` / `chest` は任意の画面切替機能** という現行仕様へ統一する（正当なゲーム要素語「バニラ金床」「バニラレシピ本」「バニラ全19種」「バニラサウンド設定」「バニラ・Sodium・Iris」および B-200/B-134 の「未導入時はワールド入場前にブロック」表現は維持）。
3. `mc-live-hub` の AI 検索（`services/ai_search.py`）へ専用クライアント必須・参加条件・作業台サイドパネル・クラフト付け直し・`/menu` インラインパネル関連の同義語・ひらがなマッピングを追加し、検索ヒット性を強化する。
4. `C:\Users\12100f\Desktop\Platform\services\site-hub`（`https://knt5.com/fugu` および `/fugu/slot.html`、ポート `127.0.0.1:8780`）に残存していた旧方針表現（「バニラ参加OK」「必須ではありません」「推奨・任意」「バニラでも遊べます」「未導入なら `/slot odds`」等）を B-200 準拠（Fugu Companion 導入必須・バニラ参加不可）へ更新し、公開サイト全体（`/fugu` と `/progress/`）の案内矛盾を解消する。
5. 回帰単体テスト（`mc-live-hub`・`site-hub`）を追加・更新し、独立コードパトロール・安全単独再起動・実 Chromium Playwright E2E（デスクトップ＆モバイル）・独立マルチモーダル Visual QA の全ゲートを通過させる。

### 非ゴール / 安全境界
- 本番 Minecraft サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・Minecraft Java/Fabric モジュール・`distribution/combat-studio/motions/*.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・他 Platform サービス（`:8000`/`:8001`/`:8003`）は一切変更しない。
- 公開文面およびフロントエンドには `sanitizer.py` の禁止パターン（`B-xxx`, `fugu-*`, `Companion`, `Mixin`, `fugubot`, パス, ポート番号, モデル名等）や禁止 HTML/CSS/JS（`innerHTML`, `!important`, `-gradient(` 等）を一切含めない（`site-hub` の `/fugu` 側では既存ページ規約どおり `Fugu Companion` 製品名表記を維持しつつ、セキュリティ＆スタイルテスト要件を厳守する）。

---

## 2. 完了条件

- [x] `mc-live-hub` 単体テスト（新設 B-200/B-196/B-176 カタログ＆旧バニラ参加表現ゼロ回帰＆AI 検索テスト含む）全件 PASS
- [x] `site-hub` 単体テスト（Fugu Companion 必須案内＆旧任意表現ゼロ回帰テスト含む）全件 PASS
- [x] 独立 Read-Only コードパトロール PASS（`P0=0 / P1=0`）
- [x] `mc-live-hub`（`:8002`）および `site-hub`（`:8780`）の安全単独再起動（他サービス無停止）＆ローカル・公開 `https://knt5.com/progress/`・`/api/lab/catalog`・メディア 15 枚・`https://knt5.com/fugu`・`/fugu/slot.html` の HTTP 200 確認
- [x] 実 Chromium Playwright E2E（デスクトップ `1440x900` ＆モバイル `390x844`、エラー 0・横溢れ 0・公開 AI 検索確認）＋証跡スクショ保存（`docs/audits/2026-12-09-B-214-kantalab-shots/`）
- [x] 独立マルチモーダル Visual QA PASS（`P0=0 / P1=0`）＆検証記録 `docs/audits/2026-12-09-B-214-kantalab-verification.md` 作成・本計画書 `CLOSED` 化

---

## 3. 完了サマリー

- **最終判定**: **GO（`CLOSED PASS` / 2026-12-09）** — 詳細は [2026-12-09-B-214-kantalab-verification.md](../audits/2026-12-09-B-214-kantalab-verification.md) を参照。
- **反映内容**:
  - `mc-live-hub`（`collector.py` / `ai_search.py` / `tests/`）へ B-200・B-196・B-176 先頭 3 ショーケース、実クライアント PNG 全 15 枚、新規レート 3 件、専用クライアント必須方針への文言統一、バニラ参加意図判定付き AI 検索同義語を反映（`lab.js` は変更なし）。
  - `site-hub`（`fugu.html` / `slot.html` / `site.css` / `tests/test_site_hub.py`）の案内文を Fugu Companion 導入必須・バニラ参加不可へ統一し、Visual QA Round 1 で検出した `.connect-box strong` P1 を直下子セレクタ化（`.connect-box > div > strong` 等）＋回帰テストで解消。
- **品質ゲート実測**:
  - 単体テスト: `mc-live-hub` `215 passed` / `site-hub` `15 passed`（失敗・スキップ 0）
  - 独立コードパトロール: 最終 PASS（`P0=0 / P1=0 / P2=1`）、`site-hub` CSS 差分 PASS（`P0=0 / P1=0 / P2=2`）
  - 安全単独再起動＆公開疎通: `:8002` / `:8780` のみ単独再起動（`:8000`/`:8001`/`:8003`/`:8004` PID 不変）、公開カタログ `v-74effa44350fee63`（`features: 53`, `commands: 57`, `rates: 73`）、対象メディア 15/15 枚 HTTP 200、公開 AI 検索 5/5 クエリ期待通り
  - 実 Chromium Playwright E2E: Round 1 **38 PASS / 0 FAIL**、Round 2 `08`/`13` 再撮影＆`getComputedStyle` 実測 PASS
  - 独立マルチモーダル Visual QA（AGY `gemini-4-neon-high`, `read_only`）: 全 13 枚最終合算 **PASS（`P0=0 / P1=0`）**
- **安全境界**: 本番サーバー（`26.2 - コピー`）・`pins.json`・Minecraft Java/Fabric モジュール・`distribution/combat-studio/motions/*.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・他 Platform サービスへ一切接触せず完了。
