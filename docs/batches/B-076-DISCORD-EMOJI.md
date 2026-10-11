# B-076 — Discord 絵文字の双方向（I-004）

状態: **CLOSED**（2026-10-12。検証ライブ 2 回 PASS。本番未配備）  
前提: チャットの配送は DiscordSRV のまま（Hub は Bukkit の `PluginManager#registerEvent` で DiscordSRV のイベントを受けない）。クライアントでのアニメ絵文字描画は対象外（`fugu-companion-fabric` / `fugu-media-bridge` は触らない）。

## ゴール

1. Discord → ゲーム: カスタム絵文字 `<:name:id>` と `<a:name:id>` は `:name:` にする。クライアントのフォントで出る Unicode はそのまま。出ないものは読める短い表記にする
2. ゲーム → Discord: ギルドのカスタム絵文字と一致する `:name:` は `<:name:id>`（アニメは `<a:name:id>`）。組み込みの短い表にある `:smile:` のような短い名前は Unicode にしてよい
3. `@everyone` などのメンションは、いま止まっているままにする。変換で新しいメンションを足さない

## 非ゴール

- クライアントでのカスタム絵文字・アニメの描画、絵文字ピッカー、リソースパック
- DiscordSRV のチャット配送を Hub が置き換えること
- ロール制限で使えない絵文字の除外（同名が複数あるときは置換しない）
- 本番配備、ライブ実行、コミット

## ロックした判断

| 項目 | 判断 |
|------|------|
| モジュール | `fugu-discord-hub` のみ |
| カスタム絵文字 | `<a?:name:id>`。name は `[A-Za-z0-9_]{2,32}`、id は数字 17〜20 桁。静画もアニメもゲーム内は `:name:` |
| フォントで出す Unicode | BMP の記号だけ通す。`U+00A9` `U+00AE` `U+203C` `U+2049` `U+2122` `U+2139` `U+2194`–`U+2199` `U+21A9`–`U+21AA` `U+231A`–`U+231B` `U+2328` `U+23CF` `U+23E9`–`U+23F3` `U+23F8`–`U+23FA` `U+24C2` `U+25AA`–`U+25AB` `U+25B6` `U+25C0` `U+25FB`–`U+25FE` `U+2600`–`U+27BF` `U+2B00`–`U+2BFF` `U+3030` `U+303D` `U+3297` `U+3299`。直後の `U+FE0E` / `U+FE0F` は捨てる。補助面（`U+1F000` 以降）は通さない |
| 出ない Unicode | 組み込み表にあればその `:名前:`。ゼロ幅接合・肌色・国旗・表に無い塊は `:絵文字:` ひとつ |
| 組み込み表 | `grinning` `smile` `joy` `sweat_smile` `slight_smile` `wink` `cry` `sob` `rage` `thinking` `thumbsup` `thumbsdown` `wave` `ok_hand` `clap` `pray` `eyes` `fire` `tada` `skull` `100` `heart` `star` `warning` `white_check_mark` `x`。別名 `+1`→thumbsup、`-1`→thumbsdown。逆引きは本名だけ |
| ゲーム → Discord の実送信 | `GameChatMessagePostProcessEvent` の時点では、表の短い名前だけ Unicode にする。ギルドにある `:name:` は短いまま残す。DiscordSRV の `translateEmotes` がこの後に `<:name:id>` へ 1 回だけ変える。ここで先に `<:name:id>` を書くと、同じ `:name:` がもう一度置換されて壊れる |
| 完成形の関数 | `EmojiText.toDiscord` はテスト用に `<:name:id>` / `<a:name:id>` を自分で作る。同名が 2 つ以上なら置換しない |
| メンション | `@everyone` `@here` `<@id>` `<@&id>` `<#id>` の個数が増えたら、その変換は捨てて元の文に戻す |
| フック | DiscordSRV の `api.subscribe`（`@Subscribe`、優先度 MONITOR）。Bukkit の HandlerList は使わない。コンパイルは `compileOnly` の DiscordSRV 1.30.5。実行時にクラスが無ければ情報ログ 1 行で絵文字変換だけ切る。チャット配送は続ける |
| カタログ | JDA をリフレクションで読む（`getEmojis` が無ければ `getEmotes`）。起動後と 5 分ごと。Bot の投稿は記録しない |
| ゲーム内の自分の発言 | `AsyncPlayerChatEvent` の表示は変えない（打った字のまま）。変えるのは Discord へ出る処理後の文と、Discord からゲームへ出る文、`/fugudiscord inject` |
| Discord → 記録 | 変換後の本文を `bridge.record`（再放送しない）。公開チャンネルだけ |
| 設定 | `emoji-enabled: true` |
| 文言 | プレイヤーに見える代替は `:絵文字:` のみ。`HubTexts` に置く |

## 手順

1. 変換の単体テスト（カスタム、アニメ、フォント内の記号、補助面、表、同名、メンションが増えないこと）
2. 親: ステージ、ライブ `discord-emoji`。Discord 側の見た目はシナリオにスキップと書いてある
3. 計画書 CLOSED、STATUS / ROUTE-VS-NOW（I-004）は親

## 完了条件

- [ ] Discord 由来のカスタム絵文字がゲームでは `:name:` になる
- [ ] フォント外の Unicode が `:名前:` か `:絵文字:` になる。フォント内の記号はそのまま
- [ ] ゲームの `:name:` が、ギルドの絵文字なら Discord 上でカスタム絵文字になる（配送は DiscordSRV）
- [ ] `@everyone` などを新しく鳴らす形にしない
- [ ] 本番未変更

## 実装チャットへの依頼文

`fugu-discord-hub` だけ。上のロックどおり絵文字を両方向に変換する。クライアント描画と DiscordSRV の配送の置き換えはしない。単体テストまで。ステージ・ライブ・コミットはしない。

## 結果

証拠: `20261012-021312-discord-emoji.json`、`20261012-021347-discord-emoji.json`（どちらも 6/6）。スクショなし。

手順: カスタムは名前、フォント外は短い名前、フォント内はそのまま、`@everyone` は文字、ゲーム内の入力はそのまま。

数字: `:blobcat:` は名前、`:grinning:`、`❤` はそのまま。ゲーム内は `:smile: こんにちは`。

飛ばしたこと: Discord 側の `@everyone` ピン（ハーネスに Discord クライアントが無い）。ゲーム→Discord のカスタム絵文字描画（DiscordSRV の translateEmotes はフックのあと）。

残: 本番未配備。
