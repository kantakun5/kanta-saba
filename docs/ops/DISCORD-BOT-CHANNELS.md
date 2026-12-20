# Discord ボット投稿チャンネル運用（カテゴリ構成・投稿対応表・設定手順）

対象バッチ: B-285（Discord連携ホワイトリスト自動追加＋ボット投稿の内容・カテゴリ整理）、B-306（プレイヤーチャット Webhook＋MC スキン顔アイコン、R2 で検証スロット実稼働検証＋Fugu 送出ゲートを追加）。正本は `docs/batches/B-285-DISCORD-WHITELIST-AUTO-AND-BOT-CHAT-TIDY.md`、`docs/batches/B-306-DISCORD-CHAT-AVATAR-WEBHOOK.md` と `docs/audits/2026-12-19-B-285-discord-whitelist-bot-chat-design.md`、`docs/audits/2026-12-20-B-306-discord-chat-avatar-webhook-design.md`。本書は運用手順の要約であり、正本と食い違う場合は正本を優先する。

## 位置づけ（承認範囲）

- 設計構成は本人確認済み（2026-12-19 18:18 JST の設計範囲承認）。**実際の設定・送信・検証は別承認までしない。**
- Minecraft スキン顔アイコン／プレイヤーチャット Webhook 配信は新規既定 OFF とする（スイッチなし実行は既存値を変更せず、既存 ON を止めるものでもない）。有効化は合成隔離（`-EnableWebhookChatAvatar`）と検証スロット slot-2/slot-3（`-EnableLiveWebhookChatAvatar`、§4）の opt-in スイッチ＋ Fugu 送出ゲート（§3）でのみ行い、本番は後日別承認まで拒否される。実効宛先・閲覧範囲・最小権限・取得先の最終ホストと送信項目を確認できない環境では有効化しない。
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
| プレイヤーチャット（MC → Discord） | DiscordSRV（Fugu が D-068 加工） | DiscordSRV `Channels.global`（`#minecraft`） | `MC名:Discord名: 本文`（Webhook モード時はプレフィックスなし。本文のみ） | DiscordSRV のメッセージ形式（`apply-discordsrv-chat-formats.ps1` が適用）。Webhook 配信キーと有効化スイッチは §3・§4 参照（新規既定 OFF。合成隔離／検証スロットのみ opt-in、Fugu ゲート必須） |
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
| `Experiment_WebhookChatMessageDelivery` | `false`（新規既定 OFF） | プレイヤーチャットの Webhook 配信。有効化は opt-in スイッチのみ: 合成隔離は `-EnableWebhookChatAvatar`、検証スロット slot-2/slot-3 は `-EnableLiveWebhookChatAvatar`（§4）。スイッチなし実行は値を変えず、既存 ON も止めない。本番は後日別承認まで両スイッチとも拒否。有効化は承認済みの単一ギルド・承認済みチャンネル・最小権限に限定し、実効宛先・閲覧範囲・最小権限・取得先の最終ホストと送信項目を確認できるまで行わない（MediaGateway のボイス／画像 Webhook とは別物で、そちらは現行運用を維持） |
| `Experiment_WebhookChatMessageFormat` | `"%message%"` | Webhook 配信時の本文形式（D-068 接頭辞なし）。有効化スイッチ時はこの値へ正規化する |
| `Experiment_WebhookChatMessageUsernameFormat` | `"%username%"` | 投稿者名は MC ユーザー名のみ（装飾表示名ではない）。有効化スイッチ時はこの値へ正規化する |
| `Experiment_WebhookChatMessageUsernameFromDiscord` | `false` | 投稿者名は MC 名のみとし、Discord 名を使わない。装飾表示名を本人性の証明にしない |
| `Experiment_WebhookChatMessageAvatarFromDiscord` | `false` | Minecraft スキンの顔アイコンを使う（Discord アバターへ上書きしない）。外部取得は `AvatarUrl` テンプレートで MC 名のみを渡す（UUID や texture 断片は送らない） |
| `AvatarUrl` | `"https://crafthead.net/helm/{username}/{size}"` | MC スキン顔の取得テンプレート（`{username}` のみ送信、`{size}` は DiscordSRV が置換、fragment なし）。有効化スイッチ時は常にこの明示値へ正規化する。既存値は空・上記テンプレート・`{username}` 版+`#{texture}`・`{uuid-nodashes}` 版+`#{texture}` の exact 一致のみ許可し、それ以外（別ホスト・http・非引用など）は無変更拒否する |

### プレイヤーチャット Webhook 送出ゲート（`fugu-discord-hub` の `config.yml`）

| キー | 既定値 | 意味・失敗時動作 |
|---|---|---|
| `player-chat-webhook-approved-guild-id` | `""`（空） | プレイヤーチャット Webhook 投稿を許可する単一ギルドの承認 ID。17–20 桁数字で設定する（実値は本書・ログに書かない） |
| `player-chat-webhook-approved-channel-id` | `""`（空） | 同上。許可チャンネルの承認 ID。ギルド ID と異なる値であること |

ゲートのルール（fail-closed、常に必須。無効化キーはない）:

- Webhook 配信が OFF のときはゲートは介入せず通常の Bot 投稿のまま。ON のときは送信直前に毎回、次のみを確認する: DiscordSRV 実効設定（本文形式・投稿者名形式・Discord 名/アバター不使用・`AvatarUrl` 明示テンプレートの完全一致）、承認ギルド/チャンネル ID の形式と相違なし、解決先チャンネルの ID・ギルド ID の承認値との完全一致、チャンネルで話せること（canTalk）、Bot の `MANAGE_WEBHOOKS`（チャンネル/ギルド実効）、JDA ready。1 つでも不成立・例外・不明なら無投稿とし、Bot モードや別宛先へフォールバックしない。ログは固定理由コードのみで、ID・本文・例外詳細は出さない。`DiscordChatChannelBlockWebhooks: true` はメッセージのエコー抑止設定であり権限とは別物で、適用時 preflight（§4、JAR ハッシュ・承認 ID と宛先一致・エコー抑止設定・Fugu JAR 存在）でのみ確認する。送信時ゲートは preflight を毎回再実行しない（設定・宛先・権限・JDA を毎回確認する）。
- 承認 ID が空・不正・欠落のときは全プレイヤーチャット Webhook 投稿を拒否する（フォールバックなし）。
- メンション無害化: Webhook モード時は送信直前の本文に生の `@everyone` / `@here` / ユーザー・ロールメンションが残らないよう無害化してから送る（通常文・カスタム絵文字は維持）。Webhook モード時は D-068 の `MC名:Discord名:` 接頭辞は付かず本文のみが投稿され、絵文字変換は従来どおり維持される。

## 4. DiscordSRV 設定スクリプト（`apply-discordsrv-chat-formats.ps1`）

既存の `messages.yml` チャット形式適用に加え、B-285 で DiscordSRV `config.yml` の `DiscordChatChannelBlockBots: true` 適用を追加した。既存の安全条件（`-Target` 必須、slot-1／本番は `-AllowProduction` なしで拒否、`op.lock`、maintenance チェック）は維持する。Discord への送信など外部操作は一切行わず、トークン・チャンネル ID・生の Discord ID を表示・ログ出力しない。B-306 では同じスクリプトに Webhook チャット有効化の opt-in スイッチを追加した（下記「B-306 Webhook チャット有効化」）。スイッチなしの既定動作は B-285 と同一で、Webhook キーは一切変更しない（既存 ON も変更しない）。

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

### B-306 Webhook チャット有効化（合成隔離・検証スロット）

スイッチは排他で、`-Restore` との併用・両スイッチ同時指定は無変更拒否する。有効化時は `DiscordChatChannelBlockBots: true` と Webhook 6 キー（`Experiment_WebhookChatMessageDelivery: true`、`Experiment_WebhookChatMessageFormat: "%message%"`、`Experiment_WebhookChatMessageUsernameFormat: "%username%"`、`Experiment_WebhookChatMessageUsernameFromDiscord: false`、`Experiment_WebhookChatMessageAvatarFromDiscord: false`、`AvatarUrl: "https://crafthead.net/helm/{username}/{size}"`）を 1 候補で設定する。検証は B-285 の厳格検証に加え、正規綴り厳守（大小文字違いの別表記は重複として拒否）、bool 3 キーは非引用 `true`/`false` のみ、文字列 3 キーは単純な二重引用符スカラーのみ、`AvatarUrl` は空または承認済み crafthead.net テンプレート exact 一致のみ許可し、候補では明示テンプレートへ正規化する。安全な行末コメントは保持し、値内の `#` と行末コメントは区別する。変更時は `config.yml`・`messages.yml` 両方の原本バックアップと両ファイルのハッシュを含む prepare 記録を `.fugu-infra/b285-discordsrv/` へ create-new で保全し、各置換直前の世代再確認と独立読戻しを経てから成功表示する（置換順は config → messages）。片方だけ成功・中断・読戻し不一致の場合は非成功（PARTIAL/UNKNOWN）として停止し、自動復元・再適用はしない。復元（`-Restore -RestoreManifest`）は schema v1（BlockBots のみ）・v2（7 キー、targetMode synthetic/live）両対応で、同一 Target・同一世代に限り `config.yml` のみを戻す（`messages.yml` は戻さない。全体ロールバックと誤認しない）。

合成隔離（候補生成・合成テスト用。実環境の有効化ではない）:

```powershell
distribution\scripts\apply-discordsrv-chat-formats.ps1 -Target <合成隔離 Target> -EnableWebhookChatAvatar
```

検証スロット（slot-2 / slot-3 のみ。本番・slot-1・合成隔離は拒否し、本番は後日別承認までこのスイッチでは有効化できない）:

```powershell
distribution\scripts\apply-discordsrv-chat-formats.ps1 -Target <検証スロット slot-2 または slot-3> -EnableLiveWebhookChatAvatar
```

ライブ有効化の preflight（すべて満たさなければ無変更拒否し、生値・ID は出力しない）:

1. 対象 `plugins\DiscordSRV-Build-1.30.5.jar` が存在し、リポジトリ配布物 `distribution\artifacts\DiscordSRV-Build-1.30.5.jar` と SHA-256 が一致する。
2. 対象 `plugins\FuguDiscordHub\config.yml` が存在し、`player-chat-webhook-approved-guild-id` / `player-chat-webhook-approved-channel-id` が厳格トップレベル解析で一意に抽出でき、両方 17–20 桁数字で異なる値である。
3. DiscordSRV `config.yml` の `Channels.global`（inline JSON 形式または block mapping 形式）を一意に抽出でき、承認チャンネル ID と完全一致する。
4. `DiscordChatChannelBlockWebhooks` が非引用の `true` である。
5. 対象 `plugins` 配下に `FuguDiscordHub*.jar` が 1 件以上存在する（ゲート入り JAR の配置は手順側で行い、実効ゲートは送信時と実測で確認する）。

検証スロットでの実 Discord 合成テスト手順（予約キュー経由。投稿は既存チャンネルへの合成文のみで、トークン・チャンネル ID・Webhook ID は画面・ログ・文書に出さない）:

1. 対象スロットの DiscordSRV `config.yml`/`messages.yml`、FuguDiscordHub `config.yml` と JAR をハッシュ付きでバックアップする。
2. FuguDiscordHub `config.yml` の承認ギルド/チャンネル ID を、既存の承認済み設定（`emoji-guild-id` 等と DiscordSRV `Channels.global`）からローカルで取得して設定する（値は出力しない）。一致は上記 preflight で確認する。
3. ゲート入り FuguDiscordHub JAR を対象スロットへ配置し、ライブスイッチを実行してバックアップ・manifest・読戻し一致を確認する。
4. サーバー起動前に `node distribution\scripts\verify-b306-webhook-live.mjs --target <対象スロット> --prefix B306-WEBHOOK-TEST- --save-webhooks <TEMP 配下のローカル一時ファイル>` を実行し、テスト前の Webhook 一覧を一時ファイルへ保存する（Webhook ID は画面・ログ・文書・証跡に出さない）。同一スナップショットは 2 回分のテストで保持し、最終後片付け完了後に削除する（削除失敗など再試行が必要な場合は、後片付け用に一時ファイルを保持してよい）。
5. サーバーを起動し、合成チャット（`B306-WEBHOOK-TEST-<stamp>` とメンション無害化確認文字列を含む）を投稿するシナリオ `b306-webhook-chat-avatar` を 2 回連続で実行する。各回、独立のローカル検証（トークン・ID を出さない固定項目の確認）を `--delete` 付きで実行し、Webhook 投稿であること、投稿者名が MC 名のみで D-068 接頭辞がないこと、本文に生メンションが残らないことを確認する。各回または最終回に `--cleanup-webhooks <同じ一時ファイル>` でテスト中に新規作成された Bot 所有 Webhook のみ削除する。終了コード 0 かつ `messagesDeleteFailed=0`・`webhooksDeleteFailed=0`（削除実行時）を確認する。アイコン表示の最終目視はユーザー確認とし、メッセージ JSON 単体でアイコン目視合格とはせず、確認できなかった項目は「未検証」と明記する。
6. 後片付け: 同一スナップショットを 2 回分保持したうえで、最終確認後に一時ファイルを削除し、テストで投稿した合成メッセージ・新規作成 Webhook が残っていないことを記録する（既存 Webhook は触らない。削除できなかった分は残存として記録する）。ローカル設定・JAR はバックアップからバイト一致で復元し SHA-256 を照合する。外部後片付けとローカル復元は別々に記録する。
7. 失敗時（権限不足・ゲート拒否・表示不一致・削除失敗など）は成功扱いにせず、固定理由で報告し、テスト設定を復元・合成投稿を可能な範囲で削除して本番へ進まない。

## 5. 本番適用手順（別承認・本番は触らない）

本番への適用は別承認とする。本書の存在や検証スロットでの確認をもって本番適用の承認とはみなさない。

1. **本番承認**: その会話でユーザーの明示 OK を取得する。過去の会話や計画書の OK は流用しない。
2. **Discord 側準備（ユーザー手動）**: カテゴリ／チャンネルを作成し、各宛先の閲覧範囲と権限（最小権限）を設定する。チャンネル ID はリポジトリ・本書・ログに残さず、設定／秘密情報の管理手順でのみ投入する。権限の実効範囲は配備前に各ルートで照合する。
3. **検証スロットでの確認**: 予約キュー経由で検証スロット（slot-2／slot-3 を優先）へステージし、種別チャンネル設定と `apply-discordsrv-chat-formats.ps1` を適用する。`config.yml` の `DiscordChatChannelBlockBots: true` 反映と読み戻し確認、2 回連続ライブテスト PASS、既存回帰 PASS を確認する。Webhook ライブ有効化は §4「B-306 Webhook チャット有効化」の手順（Fugu ゲート設定・preflight・合成テスト 2 回・後片付け・ローカル復元）でのみ行い、本番への適用はこの確認をもって承認されたとはみなさない。
4. **本番ステージ**: 通常手順（ステージ配備）で本番対象へ反映する。スクリプトの `-AllowProduction` は本番対象の場合のみステージ側が付ける。設定ファイル差分は本番 `config.yml` へ手動で反映する運用を守り、本番プレイヤーデータには触れない。
5. **配備後確認**: 承認された範囲で各投稿先への到達と、空以外の不正・未承認宛先での無投稿（fail-closed）を確認する。メンションが飛ばないこと、会話チャンネルへの誤混入がないことを目視・ログで確認する（生 ID は記録しない）。
6. **戻し方の確認**: config の戻しは §4 の生成紐づき復元（同じ Target・同じ世代のみ）。種別チャンネル設定や告知チャンネル設定を空へ戻す場合は従来宛先へ戻るが、本番の設定変更として同じ承認ゲートで扱う。

## 6. 未検証・保留事項

- 実 Discord への送信、DiscordSRV による Webhook 作成・投稿・削除、crafthead.net からの顔取得とアイコン表示は、§4 の検証スロット合成テスト（2 回連続・後片付け・ローカル復元）を実施するまで未検証とする。スクリプトの preflight や合成テストの合格は、稼働中 DiscordSRV の実効テンプレート・最終取得先・表示結果を保証しない。試験で作成した投稿／Webhook の後片付けは、ローカル復元と外部後片付けを別々に確認する。
- 連携完了イベントの実発火は実 Discord ユーザー操作が必要なため単体テストで担保し、実機イベント発火は未検証（ユーザー実機確認待ち）と扱う。
- 各チャンネルの実効閲覧範囲・最小権限は配備前にルートごとに照合する。確認できない宛先は設定しない（未設定時は承認済み基底／従来経路のみ。明示した不正・未承認・閲覧範囲違いの宛先は無投稿とする）。
