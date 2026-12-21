# B-319: README 実装規模（LOC）数値の最新化

- **状態**: `CLOSED PASS`（検証記録: [2026-12-21-B-319-verification.md](../audits/2026-12-21-B-319-verification.md)）
- **作成日**: 2026-12-21
- **対象**: `README.md`（「実装規模（LOC）」セクションの数値・表の更新）、本計画書、検証記録
- **基準 `main`**: `fcf26a55`
- **関連**: [B-301 計画書](B-301-README-IMPLEMENTATION-STATS.md) / [B-301 検証記録](../audits/2026-12-20-B-301-verification.md)

---

## 1. 背景・ユーザー要望

- B-301 で追加した README「実装規模（LOC）」は基準 `929acd0d` 時点のスナップショット。
- その後 `main` が `fcf26a55` まで進行し、ユーザーから「数値も頼む」との依頼。最新状態の数値へ更新する。

## 2. ゴール / 非ゴール

### ゴール

1. `node distribution/scripts/measure-loc.mjs --markdown` をクリーンな `main`（`fcf26a55`）で実行した出力に合わせて、`README.md` の「実装規模（LOC）」セクションの日付・基準コミット・総行数・ファイル数・実装コード・言語別テーブル・注記を更新する。
2. 更新内容を検証記録 `docs/audits/2026-12-21-B-319-verification.md` に記録する。

### 非ゴール

- `distribution/scripts/measure-loc.mjs` の仕様変更（B-301 の集計ロジックをそのまま使用）。
- コード本体・ビルド設定・本番・ベータ・`pins.json`・秘密情報・`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` の変更。

## 3. ロックした判断

| 項目 | 内容 |
|---|---|
| 集計基準 | クリーンな `main` `fcf26a55`（編集前）時点 |
| 更新方法 | 既存スクリプトの `--markdown` 出力をそのまま掲載値として採用（手計算・改変なし） |
| 変更範囲 | `README.md` の該当セクション、計画書、検証記録のみ |
| 完了条件 | `node --check` / スクリプト実行 / READMEセクションと `--markdown` 出力の完全一致 / `git diff --check` PASS、`main` へコミット・push（B-301 の検証済みスクリプト出力の機械的更新のため独立パトロールは省略） |

## 4. 手順

1. クリーンな `main` で `node distribution/scripts/measure-loc.mjs --markdown` を実行。
2. 出力で `README.md` の「実装規模（LOC）」セクションを更新。
3. README セクションと再実行出力の完全一致・`git diff --check` を機械確認し、検証記録を作成。
4. 本計画書を `CLOSED PASS` 化し、`main` へコミット・push。

## 5. 保護

本番・ベータ・検証スロット・`pins.json`・秘密情報・他レーンのファイルには触れない。
