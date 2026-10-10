# knt5 / 要塞の全体地図（文書だけ）

状態: **CLOSED**（2026-09-07）

## ゴール

- 古びた文書とコードを突き合わせ、**「どうしたかったか / いま何があるか / これから何を実装するか」** を1本の正本にまとめる
- 大改修のコードには入らない。次バッチがこの正本だけを見て分割・再構築できるようにする

## 非ゴール

- FastAPI / `editor.js` / Discord Bot のリライト
- Fugu Minecraft（Paper・プラグイン・`plans/`・S0〜S10）
- 進捗ボード（sintyoku）の中身
- `.env` / `credentials.json` / `token.json` / Cookie の値を読むこと
- 既存の June・July 文書を消すこと

## ロックした判断

- 対象は **knt5.com のアプリ面**（`castle_project`）と、公開ハブとの切れ目（`じさく/distribution/patchnotes-site`）だけ。Minecraft 本線は別地図のまま
- 画面上の呼称は [SITE-KNT5-UNIFY.md](SITE-KNT5-UNIFY.md) どおり **knt5.com**。文書の中では史料として「要塞 / 砲撃 / かんたクラウド / もりもり」を残してよい
- 自己満・利用者は本人だけ、なので大改修してよい。ただし **このバッチは文書**。コード改修は地図のあと別バッチ
- 正本の置き場は `castle_project/docs/MAP.md`（新規）。`docs/analysis/*` と July 台帳は消さず「史料」と明記する
- 現行コードと食い違う古い記述は、訂正せずに「当時こう書いてあった / いまはこう」と並べる



## 見つかった軌跡（実装チャットはここから読む）

軌跡はある。本人の日記ではなく、移行時の分析と July の再整理が残っている。

### A. どうしたかったか（意図）


| ファイル                                                   | 日付         | 信頼             | 何が書いてあるか                                               |
| ------------------------------------------------------ | ---------- | -------------- | ------------------------------------------------------ |
| `castle_project/docs/analysis/01_OVERVIEW.md`          | 2026-06-13 | 意図は有用。事実は古い    | 要塞＝自宅サーバー1プロセス。Discord↔Web、共同ボード、AI記憶、かんたクラウド、Tunnel監視 |
| `castle_project/docs/PROJECT_OVERVIEW_AND_GOALS.md` §8 | 2026-07-02 | 意図の基準候補        | 7つのゴール（双方向通信、常駐AI、共同WS、ファイル退避、公開監視、ミニゲーム、後から堅牢化）       |
| `castle_project/docs/analysis/10_recommendations.md`   | 2026-06-13 | 改修骨格の参考        | ルーター分割、Bot Cog、Alembic、認証、サービス層                        |
| `じさく/docs/batches/SITE-KNT5-UNIFY.md`                  | 2026-09-05 | **公開面の後からの意図** | 画面は knt5.com。ハブ `/` とアプリ `/app`。CPU は公開に出さない。要塞呼びは外す   |
| `じさく/distribution/patchnotes-site/DESIGN.md`           | 2026-09    | 見た目ロック         | 紙 `#f6f5f4`、白カード 12px、CTA `#0075de`                    |


世界観の言葉はコードにも残る: `main.py`「最強もりもりハイブリッド・サーバー」、`api/routers.py`「Web要塞」「砲撃」、`db/models.py`「城の住人」。

### B. 古びた分析（事実は現行と照合すること）


| ファイル                                      | 日付    | いま信じてはいけない点                                                                  |
| ----------------------------------------- | ----- | ---------------------------------------------------------------------------- |
| `docs/analysis/00_INDEX.md`               | 06-13 | `09_migrations_scripts.md` 等、存在しないファイルを指す                                    |
| `docs/analysis/01`〜`08`                   | 06-13 | 「セッションAPIが無い」「OAuthが無い」。現行 `api/routers.py` にはある                             |
| `docs/analysis/08_frontend.md`            | 06-13 | かんたクラウド Web は実装済みと書いて、セッションは未実装、と **現行と逆転**                                  |
| `docs/API_SURFACE.md` / `NEXT_ACTIONS.md` | 07-02 | かんたクラウド Web が未接続と書いてある。現行は `POST /api/kanta-cloud/upload` と `/app/cloud` がある |
| `docs/API_SURFACE.md`                     | 07-02 | `GET /` がポータル、`/board` がSPA。現行は公開ハブが 8780、アプリは `/app/board`                  |
| `temp_memo_knt5_*.txt`                    | —     | 中身は「テスト送信！」程度。意図の史料にしない                                                      |


July 02 の台帳は「当時の現状」として残す: `CURRENT_STATE_INVENTORY.md` `MIGRATION_STATUS.md` `DATA_AND_MIGRATIONS.md` `NEXT_ACTIONS.md`。

### C. いまの公開構成（コード側の後書き。地図で1枚にする）

- 公開ハブ 8780: `/` `/fugu` `/progress`。CPU/VRAM なし
- FastAPI 8000: `/app/board`（旧ポータル `/app` はボードへ302）、`/app/cloud`、`/session/{token}`、`/api` `/auth` `/ws`
- ボード内部: ロビー / 部屋（中央AIボード＋右の人チャット） / DM（中央が会話、右チャット隠し） / 記憶モーダル / ペイント・コメント・スタンプ
- 壊れ方の典型: `index.css`（旧ダーク）＋ `knt5.css`（紙の上書き）＋巨大 `editor.js`。DMは `#ai-response-text` 乗っ取り



## 正本 `docs/MAP.md` に書く章（これ以外は増やさない）

1. **どうしたかったか** — A の意図を短く。7ゴール＋世界観用語
2. **いまの地図** — プロセス（8000 / 8780 / Bot / Tunnel）、画面、主要API、DBテーブル、WS。2026-09 のコード根拠つき
3. **史料の読み方** — B の表。どれが古い嘘か
4. **まだやる（意図ベースの残件）** — コード改修はしない。リストだけ。少なくとも:
  - かんたクラウドの字幕翻訳UIは UNIFY で外した → 戻すかは未決
  - Cookie 署名 / httponly、`API_TOKEN` 未設定時オープン
  - `api/routers.py` と `bot/discord_bot.py` の分割
  - ルート直下の `tmp_*` `migrate_*` 隔離
  - ボードを「部屋 / DM / 入力 / 記憶」でDOM分離（乗っ取りをやめる）
  - CSS を1系統にする
  - 監視ゲージ（ポータル閉鎖でサイトから消えた）
5. **大改修の骨格（文書）** — 推奨ディレクトリと「先に切る境界」。実装手順は書かない



## 手順

1. `castle_project/docs/MAP.md` を上記5章で書く。根拠は現行 `main.py` `api/routers.py` `static/` `bot/discord_bot.py` `db/models.py` と、上の史料表
2. `castle_project/docs/PROJECT_OVERVIEW_AND_GOALS.md` の冒頭に「正本は MAP.md。本書は 2026-07-02 のスナップショット」と1段落足す（本文は書き換えない）
3. `じさく/docs/STATUS.md` の「いまここ」を MAP へ向ける
4. コードは触らない。ブラウザ確認も不要



## 完了条件

- [x] `castle_project/docs/MAP.md` がある
- [x] 意図 / 現行地図 / 史料の嘘 / 残件 / 改修骨格の5章がある
- [x] June 分析の「APIが無い」を現行と並べて否定している
- [x] Fugu の数値・コマンドを書いていない
- [x] STATUS を更新

2026-09-07: 正本 `castle_project/docs/MAP.md`。June/July は消さず史料。コードは触っていない。



## 実装チャットへの依頼文

SITE-KNT5-CASTLE-MAP。コードは触るな。`castle_project/docs/` の June 分析と July 台帳と、9月の SITE-KNT5-UNIFY を読んで `docs/MAP.md` を書け。古い記述は消さず「当時 / いま」で並べろ。Fugu は入れるな。