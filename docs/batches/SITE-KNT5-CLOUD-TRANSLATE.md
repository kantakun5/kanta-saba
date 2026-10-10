# かんたクラウド翻訳を捨てる

状態: **CLOSED**（2026-09-07）

## ゴール

- かんたクラウドの多言語字幕翻訳を、UI・呼び出し・生成コードから消す
- アップロードとダウンロードは残す

## 非ゴール

- 文字起こし UI の作り込み（別件。info API が無い）
- DB から `translated_paths` カラムを DROP する
- かんたクラウド本体の廃止
- ボード / Discord 同期の変更

## ロックした判断

- 翻訳 API はもともとルーターに無かった。残骸の HTML/JS と `speech_to_text.py` の翻訳関数と、起動時の pending 掃除を消す
- SQLite カラムは触らない（既存行はそのまま）
- 日本語の Whisper 文字起こし表示は残す（動いていないが、翻訳とは別）

## 手順

1. `kanta_cloud_upload.html` から翻訳セクション・CSS・JS を削除
2. `ai/speech_to_text.py` から SRT 翻訳と翻訳焼き込みを削除
3. `main.py` の `translated_paths` pending 掃除を削除
4. `docs/MAP.md` の残件 8 を「捨てた」に更新
5. コード以外の June/July 史料は消さない

## 完了条件

- [x] クラウド画面に翻訳生成が無い
- [x] `translate_srt_with_kimi` が無い
- [x] 起動が `translated_paths` を掃除しない
- [x] MAP / STATUS を更新

2026-09-07: HTML/JS、SRT翻訳関数、起動時 pending 掃除を削除。DB カラムは残した。文字起こし UI と欠ける info API には手を出していない。

## 実装チャットへの依頼文

かんたクラウドの翻訳を消し飛ばす。upload/download は残す。DB カラムは DROP しない。
