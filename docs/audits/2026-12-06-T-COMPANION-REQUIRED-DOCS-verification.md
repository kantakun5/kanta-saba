# 検証レポート: T-COMPANION-REQUIRED-DOCS（参加に Fugu Companion 必須の方針追記・一括書き換え）

- **検証日**: 2026-12-06
- **判定**: **PASS**
- **計画書**: [T-COMPANION-REQUIRED-DOCS.md](../batches/T-COMPANION-REQUIRED-DOCS.md)
- **設計メモ**: [2026-12-06-T-COMPANION-REQUIRED-DOCS-design.md](2026-12-06-T-COMPANION-REQUIRED-DOCS-design.md)
- **独立パトロール**: [2026-12-06-T-COMPANION-REQUIRED-DOCS-patrol.md](2026-12-06-T-COMPANION-REQUIRED-DOCS-patrol.md)
- **単体テストログ**: [2026-12-06-T-COMPANION-REQUIRED-DOCS-gradle-test.log](2026-12-06-T-COMPANION-REQUIRED-DOCS-gradle-test.log)

---

## 1. 変更範囲（全 13 ファイル＋計画/設計/監査文書）

### Lane A: 開発ルール・プロジェクト文書（7 ファイル）
1. `AGENTS.md` — 基本ルールに「参加は Fugu Companion 必須（バニラ参加不可・新機能も Companion 前提で非 Mod 代替チェスト GUI 新規作成必須化解除）」を追記。危険技術制約 1・3 に `B-200` 統合前の過渡期安全注記（設定先行 `companion-required: true` 禁止）を反映。
2. `README.md` — 冒頭・`fugu-companion-fabric` 役割・`Safety defaults` に参加必須方針および過渡期注記を追記。
3. `docs/NEXT-CONTEXT.md` — §2（本番/Companion）・§4（危険技術制約）・§5（次候補に `B-200`）を統一更新。過去バッチ完了メモは未改変。
4. `docs/STATUS.md` — スコープ表 `D-022`・最新完了ライン先頭・残件 §2・ピン欄・モジュール表 #9 を統一更新。過去完了行 `B-169`〜`B-196` は未改変。
5. `docs/batches/B-092-PROD-DEPLOY.md` — P0 注意・決定事項・ロック判断 #2・本番確認の 4 箇所を「`B-200` 統合確認後に `companion-required: true`（未統合過渡期のみ一時 `false`）」へ統一。
6. `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` — §5 に Companion 必須方針を追記し、新規画面は原則 Companion 専用画面（§4）、§5 は既存/`classic`/2-Bot 互換チェスト GUI の統一ルールと明記。
7. `docs/progress/ROUTE-VS-NOW.md` — 工程 #9・二つのホーム表・残件 #1 に 2026-12-06 方針確定および `B-200` 過渡期注記を反映。

### Lane B: プレイヤー向け案内（6 ファイル）
8. `distribution/patchnotes-site/fugu/index.html` — `#join` リード/入る前に/バッジ、`#install` ピル/見出し/リード、`#faq`（接続拒否・バニラのままではダメですか？）の全 6 箇所を「参加には Fugu Companion 導入が必須・バニラ参加不可」へ刷新。
9. `distribution/patchnotes-site/fugu/slot.html` — パトロール P2-2 追補で `#hud` の「Companion を入れていると」「クライアントが古い・未導入なら」表現を整合。
10. `distribution/patchnotes-site/index.html` — Minecraft 案内カード説明文に「参加に必須の Companion インストーラー」を反映。
11. `distribution/client-installer/はじめにお読みください.txt` — 冒頭を参加必須・バニラ参加不可へ更新。
12. `distribution/client-installer/README-ja.txt` — 同上（`はじめにお読みください.txt` とバイト完全一致）。
13. `distribution/client-installer/README.txt` — 英語版冒頭に `REQUIRED to join this server (vanilla clients cannot join)` を明記。

---

## 2. テスト・検証実績

| 検証項目 | コマンド / 手段 | 結果 | 証跡 |
|---|---|---|---|
| 既存関連単体テスト（`:fugu-companion-bridge:test`） | `.\gradlew.bat :fugu-companion-bridge:test :fugu-core-plugin:test --no-daemon` | **PASS**（6 スイート・**24/24 PASS**・0 fail / 0 error / 0 skip） | [gradle-test.log](2026-12-06-T-COMPANION-REQUIRED-DOCS-gradle-test.log) |
| 既存関連単体テスト（`:fugu-core-plugin:test`） | 同上 | **PASS**（25 スイート・**101 件**・0 fail / 0 error / 既知環境依存 skip 1、`BUILD SUCCESSFUL in 43s`） | [gradle-test.log](2026-12-06-T-COMPANION-REQUIRED-DOCS-gradle-test.log) |
| HTML 構文＆UTF-8 検証（3 ページ） | Python `HTMLParser`（`fugu/index.html` / `fugu/slot.html` / `index.html`） | **PASS**（全 3 ファイル `unclosed=[]` / `err=[]`・UTF-8 BOM なし・文字化け 0） | 本検証実行結果 |
| 日本語説明書 2 本完全一致検証 | バイト比較 / SHA-256（`はじめにお読みください.txt` vs `README-ja.txt`） | **PASS**（2,379 B・SHA-256 `1B0058818E6F7356590F722CD4077118E047BA3B8A20628EB5C30053B8BDB0B7` 完全一致） | [パトロールレポート](2026-12-06-T-COMPANION-REQUIRED-DOCS-patrol.md) |
| 禁止対象非接触チェック | `git status -s` / `git diff --stat` | **PASS**（本番 `26.2 - コピー`・`pins.json`・`out/`・`payload/`・`latest.json`・Java・`config.yml`・`FuguGachaTickets.zip`・過去アーカイブ すべて変更 0 件） | [パトロールレポート](2026-12-06-T-COMPANION-REQUIRED-DOCS-patrol.md) |
| 独立パトロール（Gemini 4 Neon） | R1 全体監査 → P2-1/P2-2 解消 → R2 追補監査 | **PASS（P0: 0 / P1: 0）** | [パトロールレポート](2026-12-06-T-COMPANION-REQUIRED-DOCS-patrol.md) |

> **ゲーム内実機検証の扱い**: 本タスクはドキュメント・HTML・インストーラー説明書テキストの更新のみであり、サーバー/クライアントの実行バイナリや Java ロジックは変更していません（ゲーム内動作検証は **対象外／未実施**。サーバー側必須ゲート実機検証は別セッション `B-200` で実施予定）。

---

## 3. 安全・保護規律チェック

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・本番プレイヤー DB・`distribution/client-installer/pins.json`: **完全未変更**
- 秘密情報（`secrets/`・API キー・webhook URL 等）の読取/出力/コミット: **0 件**
- UAC 昇格操作: **0 回**
- 過渡期安全保護: `fugu-core-plugin/src/main/resources/config.yml` の `companion-required: false` は未変更維持（`B-200` 統合前の誤切断を防止）
