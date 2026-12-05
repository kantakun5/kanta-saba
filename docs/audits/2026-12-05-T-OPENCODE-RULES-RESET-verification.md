# 検証サマリー: T-OPENCODE-RULES-RESET

- **実施日**: 2026-12-05
- **ブランチ**: `feat/opencode-rules-reset`（専用 worktree `opencode-rules`）
- **計画書**: [T-OPENCODE-RULES-RESET.md](../batches/T-OPENCODE-RULES-RESET.md)
- **最終判定**: **CLOSED PASS**（独立パトロール PASS・P2 2 件反映済み・回帰テスト全合格）

---

## 1. 変更ファイルと実測サイズ

入口 4 本（`AGENTS.md` / `NEXT-CONTEXT.md` / `OPENCODE-HANDOFF.md` / `STATUS.md`）を **OpenCode 専用 3 本構成**へ統合し、不要設定 2 ファイルを削除した。

| 区分 | ファイル | 更新後実測サイズ（作業ツリー） | 内容 |
|---|---|---:|---|
| **更新（入口 1）** | [AGENTS.md](../../AGENTS.md) | 8,043 B（7.85 KB） | 全領域開発可・品質ゲート・保護ルール・環境コマンド・並列 5 ルールを統合 |
| **更新（入口 2）** | [docs/NEXT-CONTEXT.md](../NEXT-CONTEXT.md) | 8,063 B（7.87 KB） | 3 本構成同期・旧縛り撤去・19 項目確定版へ更新 |
| **更新（入口 3）** | [docs/STATUS.md](../STATUS.md) | 23,964 B（23.40 KB） | 3 本構成同期・`D-022`/`D-066` 縛り除去・`T-DOCS-REFRESH`/`T-OPENCODE-RULES-RESET` 追記 |
| **更新（案内）** | [README.md](../../README.md) | 8,732 B（8.53 KB） | デザイン非介入・`OPENCODE-HANDOFF` 行削除（40 モジュール・3 スロット維持） |
| **更新（案内）** | [docs/README.md](../README.md) | 5,555 B（5.42 KB） | 3 本構成・Cursor 参照削除 |
| **更新（案内）** | [docs/batches/README.md](../batches/README.md) | 1,801 B（1.76 KB） | 計画書必須・本番 DB 限定・`AGENTS.md` 参照へ変更 |
| **更新（退避）** | [docs/progress/STATUS-ARCHIVE-2026-08-11.md](../progress/STATUS-ARCHIVE-2026-08-11.md) | 58,606 B（57.23 KB） | L69 の廃止リンク 1 箇所のみ無害化（欠落 0 行） |
| **新規（計画）** | [docs/batches/T-OPENCODE-RULES-RESET.md](../batches/T-OPENCODE-RULES-RESET.md) | 6,769 B（6.61 KB） | 全 19 項目ロック・3 レーン分割・`CLOSED PASS` |
| **削除** | `docs/OPENCODE-HANDOFF.md` | 0 B（削除） | `AGENTS.md` へ統合廃止 |
| **削除** | `.cursor/rules/work-batch-plans.mdc` | 0 B（削除） | 空の `.cursor/rules/` ごと削除 |
| **削除** | `.cursor/mcp.json` | 0 B（削除） | 削除（`.cursor/skills/refero-design/` 全 12 ファイルは完全保持） |

- **入口 3 本合計**: **40,070 B（39.13 KB）**（旧 4 本計 48,032 B / 46.91 KB から `-7.78 KB` 削減）
- **初回必読 2 本（`AGENTS.md` + `docs/NEXT-CONTEXT.md`）**: **16,106 B（15.73 KB）**

---

## 2. 検証結果サマリー

- **全 19 項目の反映**: 撤廃 8・緩和 2・維持 9 を現役 6 ファイルへ漏れなく反映（撤廃ルール残骸 0 件、`.cursor/skills/refero-design/` 全 12 ファイル無変更）。
- **相対 Markdown リンク監査**: 更新 7＋計画書 1＋`docs/ops/*.md` 37＝計 45 ファイル・298 リンクを検査し、現役文書のリンク切れ **0 件**（廃止ファイルへのリンク 0 件、`STATUS-ARCHIVE` の `.gitignore` 管理ローカル証跡 6 件のみ既知除外）。
- **自動テスト・ビルド（[2026-12-05-T-OPENCODE-RULES-RESET-tests.log](2026-12-05-T-OPENCODE-RULES-RESET-tests.log)）**:
  - `distribution/scripts/test-parallel-coord.ps1 -RequireLane1`: **18/18 PASS**（`EXIT=0`）
  - `node distribution/scripts/test-stage-epoch-rollback.mjs`: **15/15 PASS**（`EXIT=0`）
  - `.\gradlew.bat printBuildRoot :fugu-contracts:test --no-daemon`: **BUILD SUCCESSFUL**（`EXIT=0`）
- **独立パトロール（[2026-12-05-T-OPENCODE-RULES-RESET-patrol.md](2026-12-05-T-OPENCODE-RULES-RESET-patrol.md)）**: **PASS**（P0: 0 / P1: 0 / P2: 2 → P2-1 `docs/STATUS.md:L45` の表現＆検証欄更新・P2-2 CRLF 統一の 2 件とも反映済み）。

---

## 3. 未検証・対象外範囲

- 本バッチはドキュメントおよび不要設定ファイルの整理のみ（Java / Gradle / PowerShell / リソースパック / 本番環境 `26.2 - コピー` は一切未変更）のため、ライブサーバー起動・2-Bot シナリオ・実クライアント GUI 撮影は対象外とし、既存回帰テスト・代表 Gradle ビルド・全リンク機械検査・独立パトロールで検証した。
