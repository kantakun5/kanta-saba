# T-COMPANION-REQUIRED-DOCS — 参加に Fugu Companion 必須の方針追記・一括書き換え

- **状態**: **CLOSED PASS**（2026-12-06 完了）
- **担当ブランチ / worktree**: `docs/t-companion-required-docs`
- **ユーザー確定事項（2026-12-06 対話確認済み）**:
  1. **書き換え範囲**: 開発ルール・AI 引き継ぎ文書・設計文書（`AGENTS.md` / `docs/NEXT-CONTEXT.md` / `docs/STATUS.md` / `docs/batches/B-092-PROD-DEPLOY.md` / `README.md` / `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` / `docs/progress/ROUTE-VS-NOW.md`）およびプレイヤー向け案内（`distribution/patchnotes-site/fugu/index.html` / `distribution/patchnotes-site/fugu/slot.html` / `distribution/patchnotes-site/index.html` / `distribution/client-installer/はじめにお読みください.txt` / `README-ja.txt` / `README.txt`）を一括更新する。
  2. **`B-200` との関係・書き方**: 方針を「**参加に Fugu Companion（Fabric 26.2 Mod）必須**（バニラ参加不可、今後の新機能も Companion 前提・非 Mod 代替 GUI の新規必須化を解除）」へ全面書き換えしつつ、別セッション `ses-b200-companion-required` が実装中のサーバー側ゲート `B-200`（configuration-phase hello ＆ `companion-required: true`）が `main` へ統合されるまでの過渡期に限り、設定ファイルだけ先に `companion-required: true` にしない技術注記を併記し、検証・パトロール後に `main` へ即時統合する。

---

## 1. ゴール / 非ゴール

### ゴール
1. 全 AI セッションの入口文書（`AGENTS.md` / `docs/NEXT-CONTEXT.md` / `docs/STATUS.md` / `README.md`）および運用・設計文書（`B-092-PROD-DEPLOY.md` / `MINECRAFT-UI-DESIGN-SYSTEM.md` / `ROUTE-VS-NOW.md`）を、「サーバー参加は **Fugu Companion 必須**」の確定方針へ統一更新する。
2. `B-200`（configuration-phase hello ゲート）が `main` 統合されるまでの過渡期安全注記（未統合のまま `config.yml` だけ `companion-required: true` にすると誤切断/fail-open される点）を正確に併記し、事故を防ぐ。
3. プレイヤー向け案内（`knt5.com` の Minecraft 案内ページ `fugu/index.html`・ハブ `index.html`・クライアントインストーラー説明書 3 本）の「バニラでも接続できることがある」等の旧表記をすべて「**参加には Fugu Companion 導入が必須（バニラ参加不可）**」へ明確化する。

### 非ゴール（絶対に触らない対象）
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`、本番プレイヤー DB / `playerdata` / `bags.yml`
- `distribution/client-installer/pins.json`・`installer-manifest.json`・`version.json`・`out/*.zip`・`payload/*`・`distribution/patchnotes-site/client/latest.json`（配布バイナリ・ピン変更は禁止）
- Java 実装コードおよび `fugu-core-plugin/src/main/resources/config.yml`（`B-200` の責務。本タスクで `companion-required` を先行変更しない）
- 過去のバッチ完了記録や監査アーカイブ（`docs/progress/STATUS-ARCHIVE-2026-08-11.md`、過去 `docs/audits/*`、完了済み `B-169`/`B-182`/`B-184`/`B-187`/`B-191` 等の当時の検証事実メモ）
- `distribution/resourcepack/FuguGachaTickets.zip`（コミット除外）

---

## 2. ロックした判断

1. **方針の正本表現**: 「**サーバー参加には Fugu Companion（Fabric 26.2 Mod）の導入が必須（バニラ未導入では参加不可）**。今後の新機能・UI も Companion 導入前提で設計してよく、非 Mod 向け代替チェスト GUI の新規実装は必須としない。」
2. **過渡期安全注記の統一**: 「`B-200`（configuration-phase hello ゲート）が `main` へ統合されるまでの過渡期に限り、設定だけ先行して `companion-required: true` へ変更しない（統合後に `true` へ切替）。」
3. **並列担当の分離**:
   - **Lane A（開発ルール・文書）**: `AGENTS.md`, `README.md`, `docs/NEXT-CONTEXT.md`, `docs/STATUS.md`, `docs/batches/B-092-PROD-DEPLOY.md`, `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`, `docs/progress/ROUTE-VS-NOW.md`
   - **Lane B（プレイヤー向け案内）**: `distribution/patchnotes-site/fugu/index.html`, `distribution/patchnotes-site/fugu/slot.html`, `distribution/patchnotes-site/index.html`, `distribution/client-installer/はじめにお読みください.txt`, `distribution/client-installer/README-ja.txt`, `distribution/client-installer/README.txt`
4. **編成と検証規律**: 実装は爆速実装係（`gemini-4-hydrogen`）が 2 レーン並列で行い、検証は独立パトロール（`gemini-4-neon`）および自動チェック（文字コード/HTML 構文/grep 整合＋既存関連単体テスト `:fugu-companion-bridge:test :fugu-core-plugin:test`）を実施して全証跡を `docs/audits/` へ保存する。

---

## 3. 手順

1. 専用 worktree（`docs/t-companion-required-docs`）で計画書（本ファイル）および設計メモ（`docs/audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-design.md`）を作成する。
2. 爆速実装係（`gemini-4-hydrogen`）2 班並列で Lane A / Lane B を書き換える。
3. 独立パトロール（`gemini-4-neon`）で全変更箇所・未更新漏れ・保護ファイル非接触・`B-200` 過渡期注記・HTML 構造を監査し、結果を `docs/audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-patrol.md` に記録する（P0/P1 があれば修正→再パトロール）。
4. 整合性検証（HTML/UTF-8/grep 監査）および既存単体テスト（`:fugu-companion-bridge:test :fugu-core-plugin:test`）を実行し、結果を `docs/audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-verification.md` とテストログへ保存する。
5. 本計画書を `CLOSED PASS` 化し、`fugu-coord.ps1 acquire -Resources merge -Wait` ＋ `check-main-clean` を経て `main` へ統合後、リース解放・`lane-done`・worktree 片付けを行う。

---

## 4. 完了条件

- [x] 設計メモ・計画書がファイル化されている
- [x] Lane A（開発ルール・文書 7 ファイル）が方針確定＋過渡期注記で整合更新されている
- [x] Lane B（プレイヤー向け案内 6 ファイル：`fugu/slot.html` 追補含む）が「参加に Companion 必須・バニラ参加不可」へ整合更新されている
- [x] 禁止対象（本番、`pins.json`、Java/config.yml、`FuguGachaTickets.zip`）が一切未変更である
- [x] 独立パトロール（`gemini-4-neon`）R1→R2 が PASS（P0: 0 / P1: 0 / P2: 0）である
- [x] 既存関連単体テスト（31 スイート 125 件 0 fail）および HTML/UTF-8/SHA-256 整合テストが PASS し、ログと検証報告が `docs/audits/` に残っている
- [x] `merge` リース経由で `main` へ安全統合し、リース解放・レーン完了・片付けを行う

---

## 6. 完了結果（2026-12-06）

- **最終判定**: **CLOSED PASS**
- **証跡**:
  - 設計メモ: [docs/audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-design.md](../audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-design.md)
  - 独立パトロール（R1→R2 無条件 GO・P0/P1/P2=0）: [docs/audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-patrol.md](../audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-patrol.md)
  - 検証レポート: [docs/audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-verification.md](../audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-verification.md)
  - 単体テストログ（`:fugu-companion-bridge:test` 24/24・`:fugu-core-plugin:test` 101 件 0 fail）: [docs/audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-gradle-test.log](../audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-gradle-test.log)

---

## 5. 実装チャットへの依頼文

`docs/audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-design.md` のファイル別仕様に従い、担当レーン（Lane A または Lane B）の対象ファイルのみを更新すること。禁止対象（本番環境、`pins.json`、配布 zip、Java ソース、`config.yml`、過去アーカイブ）は一切触らないこと。
