# knt5.com ホストエラー（502）

状態: **CLOSED**（2026-09-05）

## ゴール

- ブラウザで `https://knt5.com/` を開いたときの Cloudflare ホストエラー / 502 をなくす
- www なしと www ありの両方が、同じハブ（8780）を返す

## 非ゴール

- 見た目の作り直し
- Minecraft / playit
- トークンの再発行（必要なら別バッチ）

## ロックした判断

- 公開トンネルは **knt5-patchnotes** 一本。ローカル `config.yml` のパス分割を使う
- FastAPI 側の token トンネル（名前 `knt5`）は起動しない
- apex（`knt5.com`）の DNS も patchnotes に向ける。www だけ直って apex だけ 502、は残さない

## 手順

1. 実測: ローカル 8780 / 8000、公開 `knt5.com` と `www.knt5.com`
2. `cloudflared tunnel route dns --overwrite-dns knt5-patchnotes knt5.com`
3. FastAPI 8000 が落ちていれば起動（`/app` 用）
4. 公開 `https://knt5.com/` が 200 になることを確認

## 完了条件

- [x] `https://knt5.com/` が 200（ハブ）
- [x] `https://www.knt5.com/` が 200（ハブ）
- [x] STATUS を更新

2026-09-05: apex の CNAME を `knt5-patchnotes` に上書き。www はもともとこのトンネル。古い named tunnel `knt5` は FastAPI 8000 向けのままだったので、8000 が落ちると www なしだけ 502 になっていた。

## 実装チャットへの依頼文

`https://knt5.com/` が Cloudflare 502 / ホストエラー。www は通っている。apex の DNS を knt5-patchnotes に上書きし、必要なら FastAPI を起こす。
