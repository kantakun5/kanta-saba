# T-OPENCODE-RULES-RESET: OpenCode 専用ルール刷新・3 本構成統合・Cursor 遺物撤廃

- **作成日**: 2026-12-05
- **状態**: CLOSED PASS（2026-12-05 完了・独立パトロール PASS・P2 2 件反映済み）
- **背景**: ユーザーが Cursor に戻らず今後すべて OpenCode で Vibe コーディングする方針を確定。全 19 項目の「いる / いらない」ヒアリング結果をリポジトリ入口文書へ完全反映する。
- **ゴール**:
  1. 入口文書を **3 本構成**（`AGENTS.md` + `docs/NEXT-CONTEXT.md` + `docs/STATUS.md`）へ統合し、`docs/OPENCODE-HANDOFF.md` を廃止する。
  2. `.cursor/rules/work-batch-plans.mdc` と `.cursor/mcp.json` を削除し、現役文書から Cursor 言及を全廃する（`.cursor/skills/refero-design/` のデザイン参考素材のみ残存）。
  3. ユーザー確定の全 19 項目（撤廃・緩和・現状維持）を漏れ・矛盾なく反映する。
- **非ゴール**:
  - Java / Gradle / PowerShell ソースコードや本番環境 `26.2 - コピー` の変更。
  - `.cursor/skills/refero-design/` の削除、過去履歴アーカイブ（`STATUS-ARCHIVE-2026-08-11.md`）の本文改変（壊れリンク 1 箇所の最小修正のみ許可）。

---

## 1. ロックした判断（全 19 項目・ユーザー確定）

### 撤廃（文書から完全に消す）
1. **デザイン領域の禁止**: 完全撤廃（OpenCode で UI・HUD・文言・Web サイト・リソースパック・モデル全部 OK）。
2. **コミット・push 縛り**: 完全撤廃（`FuguGachaTickets.zip` 除外や push 制限を書かず普通に git 運用）。
3. **Cursor 遺物**: 現役文書内の Cursor / `.cursor/plans` / `.cursor/rules` 言及を全削除。`.cursor/rules/work-batch-plans.mdc` と `.cursor/mcp.json` を削除（`.cursor/skills/refero-design/` 素材だけ残存）。
4. **進捗 Discord 自動投稿**: 自動投稿ルールを撤廃（`progress-report.ps1` はユーザー指示時のみ）。
5. **Companion 技術鉄則**: 文書ルールとしては削除（コード側で判断）。
6. **凍結プロトコル 10 種の制限**: 文書ルールとしては削除（都度コード側で判断）。
7. **古い後回し・停止縛り**: `D-022` 元ルート工程 3〜8 後回し、`D-066` ルーン他スポーク停止、`B-110` 死にコード温存、`B-120` 保留などの縛りを削除。
8. **`docs/OPENCODE-HANDOFF.md`**: 廃止（必要最小限の環境・コマンド・品質ゲートは `AGENTS.md` へ統合）。

### 緩和して残す
9. **プレイヤーデータ保護**: **本番の**プレイヤー DB・`playerdata`・`bags.yml` のコピー・上書き・移行のみ禁止（検証スロット内のテストデータ操作は自由）。
10. **秘密ファイル保護**: `secrets/`・`*.secret`・API キー・webhook URL・`ai-worker/` は **画面/ログ出力禁止＆git コミット禁止**（デバッグ等のローカル参照のみ許可）。

### 現状維持で残す
11. **日本語＆簡潔報告**: 返事・質問・報告・計画書・コミットは日本語。結論先・短く・選択肢＋おすすめ 1 つ・生ログ非貼付。
12. **計画書先行**: 実装前に必ず `docs/batches/` へ計画書を書く（毎回必須）。
13. **数値・仕様の確認**: 値段・確率・税率・上限・倍率・時間・新機能優先度・外部サービス追加・友達に見える仕様変更は毎回ユーザー確認。
14. **本番サーバー保護**: `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、本番 Gateway・playit はその会話で明示 OK したときだけ触る。
15. **ボット＆人の OP 名保護**: ボットは `fugubot1`〜`fugubot3` のみ。人の OP 名 5 名（`kanntakun05` / `poterian0818` / `kantatest` / `sato` / `ttmhs417`）禁止。`offline-mode` は `127.0.0.1` 限定。
16. **UAC（管理者昇格）絶対禁止**: ユーザー権限ツールで代替し、必須時のみ `NEEDS-ADMIN.md` へ記録して止まる。
17. **検証証拠＆人目視**: 証拠（スクショ/ログ）付きのみ「検証済み」。実クライアント手触り・最終目視合格はユーザー担当。
18. **複数セッション並列ルール＆作業ブランチ文書制限**: `fugu-coord.ps1` 起動時確認・自動 worktree 隔離・3 スロット予約キュー・`merge` リース統合・作業ブランチでの `STATUS.md` / `NEXT-CONTEXT.md` 非編集を維持。
19. **品質ゲート＆危険技術制約 3 種**: 触ったモジュールの単体テスト全実行・ライブテスト 2 回連続 PASS・独立パトロール合格を維持。技術的に危ない制約 3 種（`companion-required: false` 維持、廃止済み `fugu-server-shop` を復活させない、`B-092` 本番配備時の必須注意点）のみ維持。

---

## 2. 並列レーン分割（ファイル重複ゼロ）

| レーン | 担当 | 対象ファイル |
|---|---|---|
| **Lane 1** | Hydrogen #1 | `AGENTS.md`（統合更新）、`docs/NEXT-CONTEXT.md`（更新）、`docs/OPENCODE-HANDOFF.md`（削除） |
| **Lane 2** | Hydrogen #2 | `docs/STATUS.md`（更新）、`docs/progress/STATUS-ARCHIVE-2026-08-11.md`（L69 の旧 `OPENCODE-HANDOFF.md` リンクのみ無害化） |
| **Lane 3** | Hydrogen #3 | `README.md`、`docs/README.md`、`docs/batches/README.md`、`.cursor/rules/work-batch-plans.mdc`（削除）、`.cursor/mcp.json`（削除） |

---

## 3. 完了条件（Definition of Done）

- [x] `docs/OPENCODE-HANDOFF.md`・`.cursor/rules/work-batch-plans.mdc`・`.cursor/mcp.json` が削除され、`.cursor/skills/refero-design/` は無傷で残っている。
- [x] 入口 3 本（`AGENTS.md` / `docs/NEXT-CONTEXT.md` / `docs/STATUS.md`）＋案内 3 本（`README.md` / `docs/README.md` / `docs/batches/README.md`）に全 19 項目の決定が矛盾なく反映され、撤廃ルールの残骸が 0 件である。
- [x] 対象ファイルおよび `STATUS-ARCHIVE-2026-08-11.md` 内の相対 Markdown リンク切れ 0 件。
- [x] 独立パトロール（Gemini 4 Neon）が PASS（P0: 0 / P1: 0）。
- [x] 既存テスト（`test-parallel-coord.ps1` / `test-stage-epoch-rollback.mjs` / 代表 Gradle ビルド）が PASS し、`merge` リース経由で `main` へ安全統合＆worktree 片付け完了。

### 関連監査・検証資料
- [独立パトロール監査レポート](../audits/2026-12-05-T-OPENCODE-RULES-RESET-patrol.md)
- [検証サマリー](../audits/2026-12-05-T-OPENCODE-RULES-RESET-verification.md)
- [回帰テスト・Gradle 実行ログ](../audits/2026-12-05-T-OPENCODE-RULES-RESET-tests.log)
