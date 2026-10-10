# 案内サイト Hyperstudio 見た目適用

状態: **CLOSED**（2026-08-31）

## ゴール

`C:\Users\12100f\Downloads\DESIGN.md`（Hyperstudio）のトークンで knt5.com 案内サイトの見た目を組み直す。プレイヤー向けの文言・構成は維持。

## 非ゴール

- コマンド・数値・導入手順の変更
- Paper / プラグイン
- Hyperstudio のロゴ・英語コピーの移植
- プレイヤー DB

## ロックした判断

- 一次参照は Downloads の Hyperstudio DESIGN.md。Linear ロックは置き換える
- 見出しは weight 400。影なし。区切りは 1px `#212121`
- 主ボタンは白ピル（黒文字）。金はアイコンのみ。紫・緑グラデは使わない
- インストーラーの固定バーは残す（必須導線）。見た目だけ Hyperstudio
- `index.html` / `slot.html` は同じ CSS

## 手順

1. DESIGN.md を `distribution/patchnotes-site/DESIGN.md` に置く
2. `styles.css` をトークン差し替え
3. フォントリンクと cache-bust
4. ブラウザで導入・コマンド・スロットを確認

## 完了条件

- [x] キャンバス `#101010`、本文 `#9c9c9c`、見出し `#f3f3f3`
- [x] 白ピル CTA、影なし
- [x] 文言・表の数値は変わっていない
- [x] `slot.html` も同じ見た目

## 実装メモ

- 正本: `distribution/patchnotes-site/DESIGN.md`（Hyperstudio）
- CSS: `styles.css?v=20260831j`
- フォント: Inter / IBM Plex Mono（Aeonik / Input の代替）
- 緑はステータスドット `#98ff38` のみ。金は手順番号 `#6f6759`
