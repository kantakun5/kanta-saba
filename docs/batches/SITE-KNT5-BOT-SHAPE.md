# Bot の形: 中継とコマンドをファイルへ切る

状態: **CLOSED**（2026-09-07）

根拠: `castle_project/docs/MAP.md` §4.4 / §5.3

## ゴール

- `bot/discord_bot.py` の一本 `on_message` を、中継・取り込み・`!` コマンド・AI 応答のファイルに分ける
- `from bot.discord_bot import bot` と Web が使う中継関数はこれまでどおり import できる
- Discord 同期の契約は変えない（`discord_message_id`、bot 投稿だけ編集・削除可、エコー抑制）

## 非ゴール

- `discord.ext.commands` の Cog 化（`!` の startswith 判定を変える）
- 認証の締め、HTTP の追加分割、フロントの変更
- 捨てたミニゲームの復活、コマンド文言の変更

## ロックした判断

- 切るだけ。関数の中身は移す。応答もコマンド名も変えない
- `discord.Client` のまま。Cog は次々回（parser が変わる）
- MAP の `bot/cogs/` は ext.commands 用。このバッチは `bot/relay.py` `bot/commands.py` `bot/ai.py` `bot/ingest.py`
- 公開 import は `bot.discord_bot` から出す: `bot`, `relay_to_dm`, `build_dm_synced_content`, `dm_content_has_attachments`, `apply_web_edit_to_dm`, `apply_web_delete_to_dm`

## 手順

1. `bot/client.py`（Client）と `bot/relay.py`（Web↔DM 同期）を置く
2. `on_message` を ingest / DM・ギルド AI / `!` コマンドへ切る
3. `discord_bot.py` はイベント配線と公開 import だけにする
4. `from bot.discord_bot import bot, relay_to_dm` が通ることを確認する
5. MAP §2.4 を更新する

## 完了条件

- [x] `on_message` が取り込み・コマンド・AI を呼ぶだけになっている
- [x] Web が使う中継関数が同じ名前で import できる
- [x] `!help` `!balance` `!ai` の分岐が残っている
- [x] MAP / STATUS を更新

2026-09-07: `bot/client.py`（Client）、`bot/relay.py`（Web↔DM 同期）、`bot/ingest.py`、`bot/ai.py`、`bot/commands.py`、`bot/background.py`。`discord_bot.py` はイベント配線と公開 import。`on_message` は約20行。Cog 化はしていない。

## 実装チャットへの依頼文

MAP の Bot の形をやれ。中継と `!` コマンドをファイルへ切れ。Client のまま。同期契約は変えるな。Cog 化はするな。
