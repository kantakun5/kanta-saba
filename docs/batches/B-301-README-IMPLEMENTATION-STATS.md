# B-301: README リポジトリトップへの実装規模（総行数・言語別）掲載

- **状態**: `CLOSED PASS`（検証記録: [2026-12-20-B-301-verification.md](../audits/2026-12-20-B-301-verification.md)）
- **作成日**: 2026-12-20
- **作業ブランチ / worktree**: `docs/b301-readme-implementation-stats` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b301-readme-stats`
- **レーン ID**: `ses_d70098c93ffeJ47qW5CHly3VAo`
- **対象**: `README.md`、`distribution/scripts/measure-loc.mjs`、本計画書
- **基準 `main`**: `929acd0d`（実装開始時 `13a2f10f` から追従）

---

## 1. 背景・ユーザー要望

- ユーザー要望: 「総行数と言語別のやつやりたいな」「リポジトリトップに貼るやつしたいな」
- GitHub 標準では総行数（LOC）は表示されないため、README のリポジトリトップに実装規模セクションを掲載し、再集計可能なスクリプトを同梱する。

## 2. ゴール / 非ゴール

### ゴール

1. `README.md` の冒頭（「はじめに」の直前）に「実装規模（LOC）」セクションを追加し、総行数・コード行数・言語別テーブル（上位 15 言語＋その他）・集計条件を表示する。
2. `distribution/scripts/measure-loc.mjs` を追加し、`git ls-files` の追跡ファイルから言語別行数を再集計できるようにする（Node.js 標準モジュールのみ、`--markdown` で README 貼り付け用 Markdown を出力）。
3. 集計値は `main`（`929acd0d`）時点の実測値と一致させる。

### 非ゴール

- コード本体・ビルド設定・テスト・本番環境・`pins.json`・秘密情報への変更。
- GitHub Actions による自動更新（今回は静的表記＋手動再集計スクリプトのみ）。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の編集（作業ブランチでは編集しない）。

## 3. ロックした判断

| 項目 | 内容 |
|---|---|
| 掲載場所 | `README.md` 冒頭、導入文の直後・`## はじめに` の前 |
| 集計単位 | Git 追跡ファイルの物理行数（空行込み）。改行コードは `\n` 基準で 1 行と数える |
| 除外 | 画像・音声・3D バイナリ・JAR/ZIP・DB 等のバイナリ（拡張子判定＋先頭 8KB の NUL 判定）。UTF-16LE/BE の BOM 付きテキストは NUL を含むがテキストとして行数を計上する |
| 言語表記 | JSON / Java / .bbmodel / Markdown / JavaScript / PowerShell / Python / .log / CSV / CSS / YAML / Text / Kotlin / HTML / SQL / その他 |
| コード行数 | Java・Kotlin・JavaScript・TypeScript・Python・PowerShell・Shell・Batch・SQL・GLSL・Lua・Gradle・Groovy の合計 |
| 備考 | JSON はモーション・リソースパック・モデル定義・監査データを多く含む旨、`.bbmodel` は JSON 形式の 3D モデル（Blockbench）である旨を明記 |
| 再集計 | `node distribution/scripts/measure-loc.mjs`（通常表示）／`--markdown`（README 用 Markdown、現在ブランチ・作業ツリー変更有無を表示）。README 値は基準コミット時点のスナップショットであり、再集計値は差分で変動する旨を明記 |

## 4. 手順

1. 計画書作成（本書）。
2. `distribution/scripts/measure-loc.mjs` を実装。
3. 基準 `main`（`929acd0d`）のクリーン作業ツリーでスクリプトを実行し、集計値（テキスト 9,749 ファイル・4,975,542 行・実装コード 1,800,063 行）を確定。
4. 出力値で `README.md` に実装規模セクションを追加。
5. スクリプト実行・`--markdown` 出力・README 差分を確認し、検証記録を `docs/audits/2026-12-20-B-301-verification.md` に作成。
6. 独立パトロール4体（変更ファイル限定）を実施し、指摘（UTF-16テキスト計上・再集計注記・表現）を反映。
7. 本計画書を `CLOSED PASS` 化し、`merge` リース取得・`check-main-clean` 後に `main` へ統合、`origin/main` へ push。

## 5. 完了条件

- `node distribution/scripts/measure-loc.mjs` が成功し、README の数値と一致する。
- `node --check distribution/scripts/measure-loc.mjs` PASS。
- README の Markdown テーブル・リンク・強調が崩れていない。
- 独立パトロールで P0/P1 なし。
- 検証記録・計画書 CLOSED 化・`main` 統合・GitHub push 完了。

## 6. 保護

本番・検証スロット・`pins.json`・秘密情報・他レーンのファイルには触れない。
