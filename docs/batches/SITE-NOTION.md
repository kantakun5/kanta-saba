# 案内サイト Notion 見た目適用

状態: **CLOSED**（2026-08-31）

## ゴール

`C:\Users\12100f\Downloads\DESIGN (1).md`（Notion）のトークンで knt5.com 案内サイトの見た目を組み直す。プレイヤー向けの文言・構成は維持。

## 非ゴール

- コマンド・数値・導入手順の変更
- Paper / プラグイン
- Notion のロゴ・キャラクターマーク・英語コピーの移植
- プレイヤー DB

## ロックした判断

- 一次参照は Downloads の Notion DESIGN.md。Hyperstudio ロックは置き換える
- キャンバス `#f6f5f4`、カード `#ffffff`、主ボタンは `#0075de` のみ
- カードに影を付けない。区切りは `rgba(0,0,0,0.08)`
- インストーラーの固定バーは残す。見た目だけ Notion の sticky nav
- `index.html` / `slot.html` は同じ CSS

## 手順

1. DESIGN.md を `distribution/patchnotes-site/DESIGN.md` に置く
2. `styles.css` をトークン差し替え
3. フォントリンクと cache-bust。ヒーローにハイライトピルのみ
4. ブラウザで導入・コマンド・スロットを確認

## 完了条件

- [x] キャンバス `#f6f5f4`、本文 `#615d59`、見出しインク
- [x] 青 CTA はダウンロードのみ。カードに影なし
- [x] 文言・表の数値は変わっていない
- [x] `slot.html` も同じ見た目

## 実装メモ

- 正本: `distribution/patchnotes-site/DESIGN.md`（Notion）
- CSS: `styles.css?v=20260831n`
- フォント: Inter / Source Serif 4
- 導入ブロックはマリーゴールド。アドレスカードは midnight。要約カードはアクセント回転
