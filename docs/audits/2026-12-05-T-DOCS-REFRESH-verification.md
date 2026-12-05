# 検証サマリ: T-DOCS-REFRESH

- **実施日**: 2026-12-05
- **ブランチ / worktree**: `feat/docs-onboarding-refresh`（`docs-refresh`）
- **バッチ計画**: [T-DOCS-REFRESH.md](../batches/T-DOCS-REFRESH.md)
- **総合判定**: **PASS**（独立パトロール PASS・P2 2 件反映済み）

---

## 1. Before / After サイズ比較（P2 反映後の最新実測）

| ファイル | Before (Bytes / KB) | After (Bytes / KB) | 差分 (Bytes / KB) |
|---|---:|---:|---:|
| `AGENTS.md` | 3,832 B (3.74 KB) | 4,477 B (4.37 KB) | +645 B (+0.63 KB) |
| `docs/NEXT-CONTEXT.md` | 47,618 B (46.50 KB) | 8,128 B (7.94 KB) | -39,490 B (-38.56 KB) |
| `docs/OPENCODE-HANDOFF.md` | 26,660 B (26.04 KB) | 12,370 B (12.08 KB) | -14,290 B (-13.96 KB) |
| `docs/STATUS.md` | 91,876 B (89.72 KB) | 23,057 B (22.52 KB) | -68,819 B (-67.21 KB) |
| `README.md` | 3,856 B (3.77 KB) | 8,688 B (8.48 KB) | +4,832 B (+4.72 KB) |
| `docs/README.md` | 4,026 B (3.93 KB) | 5,951 B (5.81 KB) | +1,925 B (+1.88 KB) |
| `.cursor/rules/work-batch-plans.mdc` | 1,366 B (1.33 KB) | 2,395 B (2.34 KB) | +1,029 B (+1.00 KB) |
| `docs/batches/README.md` | 1,183 B (1.16 KB) | 1,825 B (1.78 KB) | +642 B (+0.63 KB) |
| `docs/ops/LIVE-TEST.md` | 11,322 B (11.06 KB) | 17,001 B (16.60 KB) | +5,679 B (+5.55 KB) |
| `docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md` | 6,148 B (6.00 KB) | 9,806 B (9.58 KB) | +3,658 B (+3.57 KB) |
| `docs/ops/VISUAL-CHECKS.md` | 15,913 B (15.54 KB) | 16,557 B (16.17 KB) | +644 B (+0.63 KB) |
| `docs/ops/SERVER-SHOP-SMOKE.md` | 2,383 B (2.33 KB) | 3,009 B (2.94 KB) | +626 B (+0.61 KB) |
| **更新 12 ファイル合計** | **216,183 B (211.12 KB)** | **113,264 B (110.61 KB)** | **-102,919 B (-100.51 KB)** |

### 目標サマリ

- **Tier 1 合計（上記先頭 4 ファイル）**: `169,986 B (166.00 KB)` → `48,032 B (46.91 KB)`（`-121,954 B / -119.10 KB`）
- **初回必読（`AGENTS.md + docs/NEXT-CONTEXT.md`）**: `12,605 B (12.31 KB)`（上限目標 <= 10 KB の `NEXT-CONTEXT.md` 7.94 KB 達成）
- **`OPENCODE-HANDOFF.md` 込み（上記 3 ファイル）**: `24,975 B (24.39 KB)`（`OPENCODE-HANDOFF.md` 12.08 KB <= 14 KB、`STATUS.md` 22.52 KB <= 28 KB 達成）
- **新規アーカイブ（`docs/progress/STATUS-ARCHIVE-2026-08-11.md`）**: `58,157 B (56.79 KB)`（旧 `STATUS.md` 退避対象との突合で欠落 **0 行**）

---

## 2. 検証結果サマリー

- **リンク監査**: 全 14 ファイル 281 件の相対 Markdown リンクを検証し、実質リンク切れ **0 件**（アーカイブ内の `.gitignore` 対象過去証拠リンク 6 件はメインリポで 6/6 実在確認）。
- **モジュール整合**: `settings.gradle.kts` の 40 モジュールと `README.md` / `docs/STATUS.md` の記載が **100% 一致**（漏れ・余分・名称誤り 0 件、旧 `fugu-server-shop` の現役扱い 0 件）。
- **自動テスト・ビルド**（[2026-12-05-T-DOCS-REFRESH-tests.log](2026-12-05-T-DOCS-REFRESH-tests.log)）:
  - `test-parallel-coord.ps1 -RequireLane1`: **18/18 PASS**（SKIP=0 / FAIL=0）
  - `test-stage-epoch-rollback.mjs`: **15/15 PASS**
  - `gradlew printBuildRoot :fugu-contracts:test --no-daemon`: **BUILD SUCCESSFUL**
- **独立パトロール**（[2026-12-05-T-DOCS-REFRESH-patrol.md](2026-12-05-T-DOCS-REFRESH-patrol.md)）: **PASS**（P0: 0 / P1: 0 / P2: 2 → P2 2 件とも本仕上げで反映済み）
  1. `docs/STATUS.md` L44: `Gradle 41 モジュール（当時）＆Patrol PASS` に補記。
  2. `docs/OPENCODE-HANDOFF.md` L154: `FuguCompanionClient.java` / `CombatKeyBindings.java` に合わせて既定キー表記（`R / H`、戦闘モード切替 `G`、戦闘画面 `I` 他）を更新。

---

## 3. 未検証・対象外範囲

- 本バッチはドキュメント更新のみ（Java / Gradle / PowerShell / リソースパック / 本番 `26.2 - コピー` 変更なし）のため、ライブサーバー起動および実クライアント GUI 撮影は未実施（既存テスト・Gradle ビルド・リンク/整合機械検証でカバー）。
