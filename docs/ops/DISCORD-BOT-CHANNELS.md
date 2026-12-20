# Discord ボット投稿チャンネル運用（カテゴリ構成・投稿対応表・設定手順）

対象バッチ: B-285（Discord連携ホワイトリスト自動追加＋ボット投稿の内容・カテゴリ整理）。正本は `docs/batches/B-285-DISCORD-WHITELIST-AUTO-AND-BOT-CHAT-TIDY.md` と `docs/audits/2026-12-19-B-285-discord-whitelist-bot-chat-design.md`。本書は運用手順の要約であり、正本と食い違う場合は正本を優先する。

## 位置づけ（承認範囲）

- 設計構成は本人確認済み（2026-12-19 18:18 JST の設計範囲承認）。**実際の設定・送信・検証は別承認までしない。**
- Minecraft スキン顔アイコン／プレイヤーチャット Webhook 配信は既定 OFF とする。実効宛先・閲覧範囲・最小権限・取得先の最終ホストと送信項目を確認できるまで OFF のままにする。
- チャンネル・カテゴリの作成、改名、権限設定はユーザーが手動で行う。本バッチのコード・スクリプトは Discord サーバー側を作成・変更しない。
- Bot は承認済みチャンネル ID のみへ送信する。空は既存の承認済み経路のみ使用する（イベントログは基底 `event-log-channel-id`、スロット告知は従来の DiscordSRV global/chat/main 解決。§2・§3 参照）。空以外の明示不正・未承認・閲覧範囲違い・権限なし・未検出・送信失敗は無投稿（fail-closed）であり、別チャンネルへ勝手に送り直さない。
- 本書にはトークン・Webhook URL・生の Discord ID（チャンネル ID の実値を含む）を書かない。チャンネル ID は設定キー名またはプレースホルダで表記し、実値は各モジュールの設定／秘密情報の管理手順でのみ扱う。
- 本番サーバー（`26.2 - コピー`）・`pins.json`・本番 DB/playerdata・`secrets/` には、この手順の実行承認がない限り触らない。

## 1. 推奨カテゴリ／チャンネル構成

| カテゴリ | チャンネル | 用途 |
|---|---|---|
| Minecraft 会話 | `#minecraft` | プレイヤー会話・Web チャット・ボイスメッセージ・画像 |
| Minecraft ログ | `#minecraftサーバー関係` | イベントログ（参加・初参加・退出・死亡・実績・起動・停止） |
| Minecraft お知らせ | `#minecraft-お知らせ`（新設） | スロット大当たり等の告知 |

任意の分割（コード変更なしで可能）:

- イベントログを「Minecraft ログ」カテゴリ内で 4 チャンネルに分ける場合: 参加退出／死亡／実績／起動停止用チャンネルを作成し、§3 の種別チャンネル設定キーを設定する。分けなければ従来どおり `#minecraftサーバー関係` 1 本へ集約する。
- メディアを分ける場合: MediaGateway の Webhook を別チャンネルの Webhook へ差し替える（運用側の差し替えのみ。コード変更は不要）。Webhook URL は本書・ログ・チャットに出さない。

宛先案は会話 `#minecraft`、イベントログ `#minecraftサーバー関係`、お知らせ `#minecraft-お知らせ`。種別分けは任意だが、配備前に各ルートの閲覧者（誰が読めるか）と実効権限を照合する。

## 2. 投稿対応表

| 種別 | 送信経路 | 現在の宛先 | 形式 | 設定キー |
|---|---|---|---|---|
| プレイヤーチャット（MC → Discord） | DiscordSRV（Fugu が D-068 加工） | DiscordSRV `Channels.global`（`#minecraft`） | `MC名:Discord名: 本文`（Webhook モード時はプレフィックスなし。本文のみ） | DiscordSRV のメッセージ形式（`apply-discordsrv-chat-formats.ps1` が適用）。Webhook 配信キーは §3 参照（既定 OFF） |
| Web チャット（Map） | `DiscordHubMapChatBridge`（JDA） | DiscordSRV メインチャンネル（`#minecraft`） | `[Web] 名前: 本文` | DiscordSRV `Channels`（ID は秘密情報側で管理） |
| ボイスメッセージ／画像 | `fugu-media-bridge` → MediaGateway Webhook | MediaGateway の単一 Webhook チャンネル | Discord ネイティブボイス／添付画像 | MediaGateway の Webhook 設定（秘密情報側。URL は出さない）。任意で別チャンネルの Webhook へ差し替え |
| スロット大当たり告知 | `fugu-gacha` の告知経路（DiscordSRV 経由／専用宛先時は JDA） | 専用 ID 設定時はそのチャンネル。未設定時は従来どおり DiscordSRV の global/chat/main（`#minecraft` に混在） | `[スロット] 名前 が … を当てた！ 賭け金 X → Y`（文言は現行維持） | `discord-announce-channel-id`（§3） |
| 参加／初参加／退出 | `fugu-discord-hub` イベントログ（JDA） | 種別 ID 設定時はそのチャンネル。空のときのみ基底 `event-log-channel-id`（`#minecraftサーバー関係`） | Embed。B-285 から文言簡潔化:「○○ さんが参加しました」「○○ さんが初参加しました」「○○ さんが退出しました」 | `event-log-channel-join-id`、基底は `event-log-channel-id` |
| 死亡 | 同上 | 種別 ID 設定時はそのチャンネル。空のときのみ基底 | Embed。現行の死亡メッセージをそのまま | `event-log-channel-death-id` |
| 実績 | 同上 | 種別 ID 設定時はそのチャンネル。空のときのみ基底 | Embed。「○○ さんが進捗「×」を達成しました」 | `event-log-channel-achievement-id` |
| 起動／停止 | 同上 | 種別 ID 設定時はそのチャンネル。空のときのみ基底 | 現行テキスト（`:white_check_mark:`／`:octagonal_sign:`）を維持 | `event-log-channel-lifecycle-id` |
| チャンネルトピック | DiscordSRV | `#minecraft` | オンラインプレイヤー数など | DiscordSRV 設定 |
| 他 BOT の Discord 投稿流入抑止 | DiscordSRV 受信側 | Minecraft チャットへ流さない | — | `DiscordChatChannelBlockBots: true`（`apply-discordsrv-chat-formats.ps1` が DiscordSRV `config.yml` へ適用） |

Minecraft 側チャット表示（D-068 形式 `[Discord | ロール] 名前 » 本文`、および `[ボイス]`／`[画像]`／`[スロット]`／`[Web]` 接頭辞）は変更しない。イベントログの既存色分けと起動・停止テキストも変更しない。

## 3. 追加・関連設定キー一覧

### 種別チャンネル（`fugu-discord-hub` の `config.yml`）

| キー | 既定値 | 意味・失敗時動作 |
|---|---|---|
| `event-log-channel-join-id` | `""`（空） | 参加／初参加／退出の専用宛先。空のときのみ基底 `event-log-channel-id` を使用 |
| `event-log-channel-death-id` | `""`（空） | 死亡の専用宛先。空のときのみ基底を使用 |
| `event-log-channel-achievement-id` | `""`（空） | 実績の専用宛先。空のときのみ基底を使用 |
| `event-log-channel-lifecycle-id` | `""`（空） | 起動／停止の専用宛先。空のときのみ基底を使用 |

共通ルール（fail-closed）:

- 種別キーが空でない場合、その宛先だけを使う。基底チャンネルや会話チャンネルへ逃がさない。
- 空以外の不正値（形式不正）・未承認・チャンネル未検出・権限なし・送信失敗は無投稿とする。ログは固定コードのみとし、生 ID や例外詳細を出さない。
- 専用宛先は実効の閲覧範囲と個別権限を確定し、適用の別承認があるまで空のままにする。
- キュー投入は予約であって送信許可ではない。送出直前に種別・承認済み宛先・実効閲覧範囲と権限・設定世代・メンション抑止を再確認し、変更・権限失効・不明の待機分は破棄する（別宛先への再送なし）。配送結果不明分も自動再送しない。

### スロット告知専用チャンネル（`fugu-gacha` の `config.yml`）

| キー | 既定値 | 意味・失敗時動作 |
|---|---|---|
| `discord-announce-channel-id` | `""`（空） | スロット大当たり告知の専用宛先。空は従来どおり DiscordSRV の global/chat/main 解決。snowflake 指定時はそのチャンネルへ JDA で送信（メンション無効、2000 文字以内）し、不正値・未検出・権限なし・JDA 未準備時は無投稿（フォールバックしない）。`#minecraft-お知らせ` 新設時はここへそのチャンネル ID を設定する（実値は本書に書かない） |

### ホワイトリスト自動追加（`fugu-discord-hub` の `config.yml`）

| キー | 既定値 | 注意 |
|---|---|---|
| `whitelist-auto-add` | `false`（OFF） | 明示有効化（既定 OFF）後の真正新規連携のみを対象とし、起動時の一括追加は行わない。既存リンクは起動時に観測として記録するだけでホワイトリストへ追加しない。連携解除しても付与済み登録を自動削除せず、手動除外は再連携・再起動・設定復元でも優先する。連携の来歴完全性・同じ連携の永続成立・手動除外の有無を確認できない経路／環境では、設定値にかかわらず自動追加 OFF・手動運用を維持する。詳細条件は正本（B-285 計画書 §4.1）を参照 |

### DiscordSRV 側（`plugins/DiscordSRV/config.yml`）

| キー | 値 | 注意 |
|---|---|---|
| `DiscordChatChannelBlockBots` | `true` | Discord の他 BOT 投稿が Minecraft チャットへ流れなくなる。プレイヤー発言・Web チャット・ボイス／画像／スロットの MC 側表示は不変。手編集ではなく `apply-discordsrv-chat-formats.ps1` で適用する（§4） |
| `Experiment_WebhookChatMessageDelivery` | `false`（既定 OFF を維持） | プレイヤーチャットの Webhook 配信は既定 OFF の専用オプション。通常の適用スクリプトからは有効化しない。有効化は承認済みの単一ギルド・承認済みチャンネル・最小権限に限定し、実効宛先・閲覧範囲・最小権限・取得先の最終ホストと送信項目を確認できるまで OFF とする（MediaGateway のボイス／画像 Webhook とは別物で、そちらは現行運用を維持） |
| `Experiment_WebhookChatMessageFormat` | `"%message%"` | Webhook 配信を将来有効化する場合の本文形式（設計値。現時点では配信自体が OFF） |
| `Experiment_WebhookChatMessageUsernameFromDiscord` | `false` | 投稿者名は認証済み MC 名のみとし、Discord 名を使わない。装飾表示名を本人性の証明にしない |
| `Experiment_WebhookChatMessageAvatarFromDiscord` | `false` | Minecraft スキンの顔アイコンを使う設計だが、既定 OFF。外部取得（crafthead.net への MC UUID または MC 名のうち必要な片方のみ）は別承認まで行わない |

## 4. DiscordSRV 設定スクリプト（`apply-discordsrv-chat-formats.ps1`）

既存の `messages.yml` チャット形式適用に加え、B-285 で DiscordSRV `config.yml` の `DiscordChatChannelBlockBots: true` 適用を追加した。既存の安全条件（`-Target` 必須、slot-1／本番は `-AllowProduction` なしで拒否、`op.lock`、maintenance チェック）は維持する。Discord への送信など外部操作は一切行わず、トークン・チャンネル ID・生の Discord ID を表示・ログ出力しない。

`config.yml` 適用時の検証と保全:

1. 対象は対象 Target の `plugins/DiscordSRV/config.yml` のみ。厳密な UTF-8（BOM・制御文字・置換文字・混在改行を異常として検出）、行頭タブの禁止、先頭インデント行とトップレベルエントリ0件（コメント・インデントのみ）の拒否、トップレベルキーの重複検出、対象キーの型検証（ブール `true`／`false` 以外、引用符付き文字列、空値、ネスト値などは型異常として拒否）を行う。
2. 重複キー・型／構文／文字コード異常・原本世代競合（検証後に原本が変わっていた場合）は無変更で停止する。世代再照合は保全ファイル作成前と置換直前の2回行い、置換直前で競合した場合は今回作成した保全ファイル（バックアップ／manifest）も除去して対象ツリーを無変更に戻す。`messages.yml` への書き込みより前に config の検証と候補生成を終えるため、config 異常時は両ファイルとも変更しない。
3. 変更が必要な場合は、原本バイト列を `.fugu-infra/b285-discordsrv/` 配下へ create-new で保全し、ハッシュと対象情報のみを含む manifest（JSON）を同じフォルダへ create-new で記録する（manifest に設定値そのものや秘密情報は含めない。バックアップは原本の複製なので `config.yml` 本体と同じ秘匿扱いとする）。
4. 最終原本照合（ハッシュ再確認）と原子的置換は同じ `op.lock` 境界内で行い、配置後に読み戻して対象値 `true` と非対象トップレベルキーの不変を確認する。
5. 二度目の適用は差分なし（冪等）。すでに `true` の場合は書き込みもバックアップ作成もしない。
6. 複数対象で片側だけ確定した場合や結果不明の場合は非成功として停止し、旧状態への自動上書き復元はしない。保全済みバックアップと manifest が証跡として残る。

`config.yml` が存在しない対象（`messages.yml` のみ置かれた部分対象）では、従来動作を維持してスキップ警告を出す。この警告が出た場合は BlockBots 未適用として扱い、成功とみなさず、DiscordSRV の設定生成状態を確認してから再実行する。通常の DiscordSRV 導入環境では `config.yml` が存在する。`config.yml` パスが存在してもディレクトリ等でファイルでない場合はスキップせず拒否して停止する。

復元（config.yml のみ。生成に紐づく）:

```powershell
# 適用時に出力される manifest パスを用いる（実値はコマンドの実行時に指定し、本書には残さない）
distribution\scripts\apply-discordsrv-chat-formats.ps1 -Target <対象 Target> -Restore -RestoreManifest <manifest パス>
```

- 同じ隔離先（同じ Target）と同じ世代に限定する。現在の `config.yml` が適用時の候補バイト列と完全一致する場合のみ、保全済み原本バイト列へ原子的に戻し、読み戻しハッシュで確認する。
- 適用後に無関係な変更・手動の除外・未確定状態が入っている場合は復元を拒否し、旧データを上書きしない。バックアップと manifest は削除しない。すでに原本バイト列に戻っている場合は無変更で成功表示する。
- `-Restore` は `messages.yml` を復元しない。スクリプト全体のロールバックは従来のステージ／ロールバック手順に従う。

## 5. 本番適用手順（別承認・本番は触らない）

本番への適用は別承認とする。本書の存在や検証スロットでの確認をもって本番適用の承認とはみなさない。

1. **本番承認**: その会話でユーザーの明示 OK を取得する。過去の会話や計画書の OK は流用しない。
2. **Discord 側準備（ユーザー手動）**: カテゴリ／チャンネルを作成し、各宛先の閲覧範囲と権限（最小権限）を設定する。チャンネル ID はリポジトリ・本書・ログに残さず、設定／秘密情報の管理手順でのみ投入する。権限の実効範囲は配備前に各ルートで照合する。
3. **検証スロットでの確認**: 予約キュー経由で検証スロット（slot-2／slot-3 を優先）へステージし、種別チャンネル設定と `apply-discordsrv-chat-formats.ps1` を適用する。`config.yml` の `DiscordChatChannelBlockBots: true` 反映と読み戻し確認、2 回連続ライブテスト PASS、既存回帰 PASS を確認する。実 Discord・外部スキン取得の実証は別承認の隔離宛先・合成データのみとし、Webhook 配信（既定 OFF）は有効化しない。
4. **本番ステージ**: 通常手順（ステージ配備）で本番対象へ反映する。スクリプトの `-AllowProduction` は本番対象の場合のみステージ側が付ける。設定ファイル差分は本番 `config.yml` へ手動で反映する運用を守り、本番プレイヤーデータには触れない。
5. **配備後確認**: 承認された範囲で各投稿先への到達と、空以外の不正・未承認宛先での無投稿（fail-closed）を確認する。メンションが飛ばないこと、会話チャンネルへの誤混入がないことを目視・ログで確認する（生 ID は記録しない）。
6. **戻し方の確認**: config の戻しは §4 の生成紐づき復元（同じ Target・同じ世代のみ）。種別チャンネル設定や告知チャンネル設定を空へ戻す場合は従来宛先へ戻るが、本番の設定変更として同じ承認ゲートで扱う。

## 6. 未検証・保留事項

- 実 Discord への送信、DiscordSRV による Webhook 作成・投稿・削除、crafthead.net からの顔取得は未実施であり、別承認の隔離宛先・合成データによる試験まで未検証とする。試験で作成した投稿／Webhook の後片付けは、ローカル復元と外部後片付けを別々に確認する。
- 連携完了イベントの実発火は実 Discord ユーザー操作が必要なため単体テストで担保し、実機イベント発火は未検証（ユーザー実機確認待ち）と扱う。
- 各チャンネルの実効閲覧範囲・最小権限は配備前にルートごとに照合する。確認できない宛先は設定しない（未設定時は承認済み基底／従来経路のみ。明示した不正・未承認・閲覧範囲違いの宛先は無投稿とする）。
