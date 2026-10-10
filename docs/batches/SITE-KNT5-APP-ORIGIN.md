# knt5.com /app ホストエラー（8000 未起動）

状態: **CLOSED**（2026-09-06）

## ゴール

- 公開 `https://knt5.com/app` が Cloudflare 502 / ホストエラーで終わらない
- この PC で FastAPI が `127.0.0.1:8000` を聞く

## 非ゴール

- ハブ / Minecraft 案内の見た目
- トンネル UUID の差し替え、apex DNS のやり直し
- AI チャット本体の作り直し（コードは `/app/board` に残っている）
- FastAPI 側の token トンネルを起動すること

## ロックした判断

- 公開トンネルは **knt5-patchnotes** 一本。`/app` は `config.yml` どおり 8000
- `CLOUDFLARE_TUNNEL_ENABLED=false` のまま（二重トンネルにしない）
- 別マシン由来の壊れた `castle_project\venv` は使わない。この PC の Python で作り直す

## 手順

1. 実測: 公開 `/` は 200、公開 `/app` は 502、ローカル 8780 は生き、8000 は down
2. この PC に Python 3.12 を入れる（winget）
3. `castle_project\venv` を作り直し、`requirements.txt` を入れる
4. `main.py` を起動し、ローカル 8000 と公開 `/app` を確認
5. 起動スクリプトが壊れた venv ランチャを「ある」と誤認しないよう、必要なら探してから実実行できるか見る

## 完了条件

- [x] `http://127.0.0.1:8000/app` が応答する
- [x] `https://knt5.com/app` が 502 でない
- [x] STATUS を更新

2026-09-06: この PC に Python 3.12 が無く、`castle_project\venv` は別マシン向けだった。Python を入れて venv を作り直し FastAPI を起動。公開 `/app` は 200。token トンネルは起動していない。`click` は huggingface-hub と噛み合う 8.4.2 にした。

## 実装チャットへの依頼文

アプリタブがホストエラー。ハブは通る。`/app` は 8000 の FastAPI。この PC に Python がなく venv が別マシン向けなので、Python を入れて venv を作り直し FastAPI を起こす。token トンネルは起動しない。
