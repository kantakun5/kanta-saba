# ボードの DOM を分け、CSS を1系統にする

状態: **CLOSED**（2026-09-07）

根拠: `castle_project/docs/MAP.md` §4.1–2 / §5.1。見た目ロックは `distribution/patchnotes-site/DESIGN.md`。

## ゴール

- DM スレッドを `#ai-response-text` の外の専用ペインにする
- 部屋ボード（AI 回答・ペイント・コメント）と入力バーと記憶モーダルを、互いに上書きしない
- ボード SPA（`index.html`）はスタイルシートを `index.css` 1本だけ読む

## 非ゴール

- 見た目の作り直し（紙 `#f6f5f4`、白カード 12px、CTA `#0075de`、IBM Plex Sans JP のまま）
- `knt5.css` ファイルの削除（かんたクラウドのナビがまだ読む）
- `editor.js` の board/dm/lobby 分割、ルーター分割、Bot 分割、認証強化
- Discord 同期・記憶・ペイントの仕様変更

## ロックした判断

- 壊れ方は「DM が `#ai-response-text` を乗っ取る」。直すのは DOM の切れ目。見た目トークンは DESIGN.md
- セッション画面に `is-dm` クラスを付け、`#board-view-pane` と `#dm-thread-pane` を切り替える
- 入力バーは両ペインの外（`workspace-main` の末尾）に置く
- CSS 1系統は「ボードが2枚読みしない」こと。`knt5.css` の上書きを `index.css` 末尾へ移す。ルールの重複整理はこのバッチではしない
- Refero MCP は無い。視覚の正本は DESIGN.md（既存ロックへの direct build）

## 手順

1. `index.html` に `#dm-thread-pane` を静的に置き、入力バーをボードペインから出す
2. `editor.js` の `setupDmBoardChat` が AI 回答 DOM を消さないようにする。DM のスクロールは `#dm-thread-scroll`
3. `knt5.css` を `index.css` 末尾へ移し、`index.html` から `knt5.css` を外す。`is-dm` 用ルールを足す
4. ブラウザで部屋ボードと DM を両方開く

## 完了条件

- [x] DM を開いても `#ai-response-text` の中に `.dm-board-chat` が無い
- [x] 部屋で AI 回答・ペイントツールが見える
- [x] `index.html` が読むボード用 CSS は `index.css` だけ
- [x] MAP §2.2 と STATUS を更新

2026-09-07: `#dm-thread-pane` を静的に置き、入力バーを `workspace-main` 末尾へ出した。`setupDmBoardChat` は AI 回答 DOM を消さない。ボード SPA は `index.css` 1本（旧 knt5 上書きを末尾へ移した）。かんたクラウドはこれまでどおり `knt5.css`。ライブで `dmInsideAi=false`、stylesheet は `index.css` のみを確認。

## 実装チャットへの依頼文

MAP のフロントの形からやれ。DM を `#ai-response-text` から出せ。ボードの CSS は1本。見た目は DESIGN.md のまま。
