# knt5.com 公開キャッシュ

状態: **CLOSED**（2026-09-06）

## ゴール

- スマホ版の直した CSS/HTML が `https://knt5.com/` で見える
- CSS が Cloudflare / ブラウザに 4 時間残らない

## 非ゴール

- 見た目の再設計
- トンネルの差し替え

## ロックした判断

- HTML はもともと `no-store`。CSS/JS にも同じにする
- クエリ `?v=` は残す（古い HTML が残った端末向け）

## 手順

1. 公開 HTML と CSS の中身をローカルと比較
2. 静的サーバーと FastAPI の CSS/JS に `Cache-Control: no-store`
3. ハブ 8780 を再起動して公開を再確認

## 完了条件

- [x] 公開 `styles.css` が新しいピル（inline-block）
- [x] CSS の Cache-Control が no-store（公開は `cf=BYPASS`）
- [x] STATUS を更新

2026-09-06: 直した CSS はオリジンに載っていたが、クエリ `?v=20260906m` のまま中身を更新したので Cloudflare が最大 4 時間 HIT していた。CSS/JS も `no-store`、クエリを `20260906n` に上げ、ハブを再起動した。FastAPI `/static` の css/js も `no-store`。公開ハブ HTML は `styles.css?v=20260906n`、`cf=DYNAMIC`。

## 実装チャットへの依頼文

スマホ修正が公開に見えない。CSS が 4 時間キャッシュ。no-store にしてハブを再起動する。
