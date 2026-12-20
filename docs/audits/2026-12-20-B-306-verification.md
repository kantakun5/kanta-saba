# B-306 検証記録（2026-12-20 実装・合成テスト・検証スロット実Discordテスト・独立パトロール）

- 対象: `B-306-DISCORD-CHAT-AVATAR-WEBHOOK`
- ブランチ / worktree: `feat/b306-discord-chat-avatar-webhook` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b306-discord-chat-avatar-webhook`
- 基準 main: `e5716648`
- 候補コミット: `c044e0d7`（実装）→ `627e9b66`（パトロール指摘修正）→ `907344f8`（ライブシナリオ・Webhook削除エンドポイント修正）→ `e891591b`（初回証跡）→ `26134af0`（verify モード別判定・テスト65ケース化・文書整合）→ `2626b758`（最終パトロール結果反映）
- main 統合: `e6d7a63f`（統合前 main `8a8f47ce`、ブランチ tip `21ff1e9e`、2026-12-20 ユーザー main 統合承認済み）
- ユーザー承認: 2026-12-19 18:18 JST 設計範囲承認（DiscordSRV Webhook、crafthead.net 顔取得、MC 名のみ、チャンネル/権限は手動）。2026-12-20「実装しよう」＋質問回答「検証スロット→後で本番」「Fugu 側ゲートも実装」「既存チャンネルで合成テスト」。
- 保護境界: 本番 `26.2 - コピー`・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名は未接触。本番適用は未実施（後日別承認）。
- 正本: [計画書](../batches/B-306-DISCORD-CHAT-AVATAR-WEBHOOK.md) / [設計メモ](2026-12-20-B-306-discord-chat-avatar-webhook-design.md) / [運用書](../ops/DISCORD-BOT-CHANNELS.md)
- 証跡: [2026-12-20-B-306-evidence/](2026-12-20-B-306-evidence/)

---

## 1. 実施概要

| 工程 | 担当 | 内容 |
|---|---|---|
| 実装 L1 | ember-max | `apply-discordsrv-chat-formats.ps1`（合成/live スイッチ、preflight、7キー候補、manifest v1/v2、復元、PARTIAL/UNKNOWN）、`test-b306-webhook-chat.ps1`、`lib/b306-preflight.ps1`、`docs/ops/DISCORD-BOT-CHANNELS.md` |
| 実装 L2 | ember-max | `PlayerChatWebhookGate.java`（純判定＋反射アダプタ＋メンション無害化）、`DiscordSrvEmojiBridge` MONITOR ゲート/無害化、`FuguDiscordHubPlugin` 配線、`config.yml` 2キー、単体テスト、`b306-webhook-chat-avatar.mjs`、`verify-b306-webhook-live.mjs` |
| パトロール指摘修正 | ember-max | 値基準冪等、messages 単一読み、Channels block 抽出、preflight 純関数化と分岐テスト、PARTIAL/messages-only 試験、verify 対象ガード/削除終了コード/Webhook 厳格化、JDA ready 厳格化、シナリオ判定・配送待ち、Webhook 削除エンドポイント修正 |
| 指揮官検証 | 指揮官 | 合成テスト 65/65 PASS、`fugu-discord-hub` テスト、`test-b221c` 回帰、`slot-2` 実 Discord 合成テスト Run1/Run2 2 回連続 PASS＋Run3 cleanup 経路実証、削除・復元確認 |
| 独立パトロール | ember-patrol×3（＋異種代替） | 初回 A/C CONDITIONAL・B PASS → 指摘修正 → 最終再確認 A/B/C/D 全員 PASS（P0/P1/P2=0） |

---

## 2. 実装の要点

### 2.1 設定スクリプト（`distribution/scripts/apply-discordsrv-chat-formats.ps1`）
- 既定（スイッチなし）は B-285 動作を完全維持（`DiscordChatChannelBlockBots: true`、v1 manifest、messages.yml 整形）。
- 合成隔離専用 `-EnableWebhookChatAvatar`（`SYNTHETIC_ISOLATED` のみ）と、検証スロット専用 `-EnableLiveWebhookChatAvatar`（`VERIFY_SLOT_2/3` のみ、本番・slot-1・合成・不明は拒否）を追加。
- 有効化時は 7 キーを 1 候補で設定:
  - `DiscordChatChannelBlockBots: true`
  - `Experiment_WebhookChatMessageDelivery: true`
  - `Experiment_WebhookChatMessageFormat: "%message%"`
  - `Experiment_WebhookChatMessageUsernameFormat: "%username%"`
  - `Experiment_WebhookChatMessageUsernameFromDiscord: false`
  - `Experiment_WebhookChatMessageAvatarFromDiscord: false`
  - `AvatarUrl: "https://crafthead.net/helm/{username}/{size}"`
- 検証: 厳格 UTF-8（BOM/制御文字/混在改行/不正バイト）、タブ/先頭インデント、重複・大小文字別綴り、bool は非引用 true/false、文字列は単純二重引用符、AvatarUrl は空または承認済み crafthead テンプレート exact のみ、値内 `#` と行末コメントを区別。非対象トップレベルキー raw 不変を再検証。
- live preflight（`lib/b306-preflight.ps1`）: DiscordSRV JAR のリポジトリ配布物との SHA 一致、FuguDiscordHub config の承認 guild/channel（17–20 桁・相違）、DiscordSRV `Channels.global` 一意抽出と承認 channel 一致（inline JSON / block mapping・`Channels: # comment` 対応、深いネストは拒否）、`DiscordChatChannelBlockWebhooks` exact `true`、FuguDiscordHub JAR 存在。
- トランザクション: Phase1 は両ファイル候補・原本の単一読み検証のみ。変更前に両原本バックアップ＋SHA の prepare 記録＋manifest を create-new 保全。各置換直前に世代再確認、config→messages の順、独立読戻し後に成功表示。置換開始後の失敗・読戻し不能は `NONSUCCESS/PARTIAL` で停止し保全物保持・自動復元なし。置換前失敗だけ今回作成パスを掃除。全対象値が既に承認値なら値基準で無変更（書式差でも書込みなし）。
- 復元: schema v1（既存 BlockBots）と schema v2（B-306 7キー・targetMode）両対応。同一 Target・同一世代限定、config.yml のみ（messages.yml は戻さない旨を明示）。後続変更時は拒否し内容保持。復元置換例外は NONSUCCESS 固定文。

### 2.2 Fugu 送出ゲート（`fugu-discord-hub`）
- 新規 config（既定空）: `player-chat-webhook-approved-guild-id`、`player-chat-webhook-approved-channel-id`。空/不正は全プレイヤーチャット Webhook 拒否（fail-closed、Bot モード/別宛先へフォールバックなし）。
- `PlayerChatWebhookGate` が `GameChatMessagePostProcessEvent` の MONITOR で毎メッセージ判定。DiscordSRV 実効設定（Delivery が true の場合）で Format/UsernameFormat/UsernameFromDiscord/AvatarFromDiscord/AvatarUrl を exact 確認、approved ID 形式・相違、DiscordSRV が解決した JDA TextChannel の channel/guild ID 一致、JDA ready（status 取得時は CONNECTED 必須、取得不能時のみ DiscordSRV isReady フォールバック）、`canTalk`、Bot の `MANAGE_WEBHOOKS` を反射確認。不成立・例外・LinkageError はキャンセル＋固定理由ログのみ（ID/本文/例外詳細なし）。Delivery=false が明確な場合のみ非介入。
- メンション無害化: webhookMode 時、NORMAL 変換と MONITOR ゲートで `@everyone` / `@here` / `<@…>` / `<@&…>` を ZWSP で分断（冪等、通常文・絵文字・カスタム絵文字 `<:name:id>` 不変）。
- 既存 `DiscordSrvEmojiBridge` の D-068 接頭辞抑止・絵文字変換・既存テスト互換を維持。

### 2.3 ライブ検証ツール
- `distribution/live-test/scenarios/b306-webhook-chat-avatar.mjs`: fugubot1/2 参加、`B306-WEBHOOK-TEST-<stamp> @everyone <@123456789012345678>` 送信、サーバーログで送信者＋prefix確認、bot2受信確認、Webhook 配送待ち 6 秒、fugu/via エラー検査。
- `distribution/scripts/verify-b306-webhook-live.mjs`: slot-2/3 以外は `TARGET_REFUSED`、BotToken/Channels.global をローカル読み取り（非出力）、Discord REST API v10 で直近メッセージ検証（webhook_id、author=actor、D-068 接頭辞なし、生メンションなし、mentions 空）、`--delete` 削除、`--save-webhooks`/`--cleanup-webhooks`（厳格スナップショット、新規 Bot 所有 incoming 1 件のみ削除、`DELETE /webhooks/{id}`）、削除失敗時は ok=false・非0終了。出力・JSON証跡は固定 boolean/件数のみ。`iconVisuallyVerified:false` を明示。

---

## 3. テスト結果

### 3.1 合成テスト・回帰
| 対象 | 結果 |
|---|---|
| `distribution/scripts/test-b306-webhook-chat.ps1` | **65 / 65 PASS**（成功群・拒否群・v1/v2復元・preflight各分岐・PARTIAL・messages-only・値基準冪等・秘密非出力・ライブスイッチ本番/slot-1拒否・G1/G2でpreflight libも静的検査） |
| PowerShell AST parse（apply/test/preflight） | parseErrors=0、nonAsciiBytes=0 |
| `test-b221c-installer.mjs`（既知 test 11 の `falling back to` アサーションのみ一時コピーで除外） | **15 / 15 PASS**（test 13 apply-discordsrv 含む） |
| `test-b221c-installer.mjs` 原本 | test 11 で既知失敗（main 既存の `live-test.ps1` 警告文字列不整合。B-285 と同じ、本バッチ変更外） |
| `:fugu-discord-hub:test` | 38 suites / **357 tests / failures 0 / errors 0 / skipped 1**（skipped 1 は JDA 不在の既存 `JdaEventLogSenderTest`） |
| `:fugu-discord-hub:discordSrvJdaTest` | 1 suite / **3 tests / 0 failures** |
| `:fugu-discord-hub:jar` | BUILD SUCCESSFUL |
| `node --check`（scenario / verify） | exit 0 |
| `git diff --check` | 問題なし |

証跡: [test-b306-synthetic-65.txt](2026-12-20-B-306-evidence/test-b306-synthetic-65.txt) / [test-b221c-known-test11-skipped.txt](2026-12-20-B-306-evidence/test-b221c-known-test11-skipped.txt) / [fugu-discord-hub-tests.txt](2026-12-20-B-306-evidence/fugu-discord-hub-tests.txt)

### 3.2 実 Discord 合成テスト（検証スロット slot-2・既存チャンネル）
手順: 予約キュー経由で live-test が slot-2 lease を取得。対象の DiscordSRV `config.yml`/`messages.yml`、FuguDiscordHub `config.yml`/jar を SHA-256 付きでバックアップし、新ゲート入り `FuguDiscordHub.jar`（SHA-256 `07EEAED1…38A4`）を配置。`apply-discordsrv-chat-formats.ps1 -Target <slot-2> -EnableLiveWebhookChatAvatar` を実行（preflight 成功・manifest v2・prepare/backup 生成・readback 一致）。2 回目実行は値基準冪等で無変更を確認。

| 回 | シナリオ結果 | Discord検証（verify） | 削除 |
|---|---|---|---|
| 予備（ゲート実証） | 承認ギルド ID が誤っていたためゲートが `GUILD_MISMATCH` で拒否。**Discord 投稿なし**（fail-closed 実証）。実チャンネルの guild ID を Discord API からローカル取得して承認値修正 | prefixMatches=0 | — |
| Run1 `20261220-171012-slot-2-p54620-b306-webhook-chat-avatar` | **PASS**（5 steps、errors=1 は既知 ProposalBridge 開発秘密警告、fuguVia=0、properties/ops/Core config SHA 一致、lease 解放） | ok=true: messageFound=true, hasWebhookId=true, authorIsActor=true, contentHasPrefix=true, noD068Prefix=true, mentionsSafeContent=true, mentionsEmpty=true, avatarFieldObservable=true, avatarPresent=true, avatarLooksCrafthead=false | 合成メッセージ 1 件削除成功（deleteFailed=0） |
| Run2 `20261220-171120-slot-2-p62400-b306-webhook-chat-avatar` | **PASS**（同条件、fuguVia=0、各 SHA 一致、lease 解放） | ok=true（Run1 と同じ全チェック true、avatarLooksCrafthead=false） | 合成メッセージ 1 件削除成功（deleteFailed=0） |
| Run3 `20261220-173231-slot-2-p10196-b306-webhook-chat-avatar`（修正後 cleanup 経路実証） | **PASS**（5 steps、errors=1 既知、fuguVia=0、各 SHA 一致、lease 解放） | `--save-webhooks` 単独: ok=true・exit0・webhooksSaved=2・snapshotWebhookCount=2。ライブ後 `--delete --cleanup-webhooks`: ok=true・exit0、全メッセージチェック true、messagesDeleted=1/deleteFailed=0、webhooksDeleted=1/deleteFailed=0、webhookCleanup=performed、snapshotWebhookCount=2、newWebhooksFound=1、iconVisuallyVerified=false | 合成メッセージ 1 件＋新規 Webhook 1 件を自動削除成功 |

- 検証内容: 既存チャンネルに Webhook 投稿（`webhook_id` あり）、投稿者名 `fugubot1`（MC 名のみ・D-068 接頭辞なし）、本文に合成 prefix、`@everyone`/`<@…>` は ZWSP 分断され生メンションなし・`mentions` 空。`avatarPresent=true` を確認。ただしメッセージ JSON の avatar フィールドは crafthead URL 文字列ではなく（`avatarLooksCrafthead=false`）、**アイコンの見た目は画像・目視未確認**（`iconVisuallyVerified=false`）。設定は `AvatarUrl: "https://crafthead.net/helm/{username}/{size}"` をゲートが exact 強制しており、DiscordSRV 1.30.5 の `constructAvatarUrl` が username と size を置換することをバイトコード確認済み。最終目視はユーザー確認または本番前確認に残す。
- **後片付け**:
  - 投稿削除: Run1/Run2/Run3 各 1 件、合計 3 件を Discord API で削除成功（残存 0）。
  - Webhook: テスト前スナップショット 2 件。Run1/Run2 で Bot 所有 incoming が 1 件新規作成され、初回クリーンアップは `DELETE /channels/{channel}/webhooks/{id}` が 404 だったため `DELETE /webhooks/{id}` で手動削除（HTTP 204）し、スクリプトを `/webhooks/{id}` に修正（`907344f8`）。Run3 では修正後スクリプトの `--delete --cleanup-webhooks` が実 Discord で ok=true・exit0、`webhooksDeleted=1`・`webhooksDeleteFailed=0`・`newWebhooksFound=1` を確認（`verify-run3-cleanup.json`）。最終確認: `webhookCount=2`, `snapshotCount=2`, `newWebhooks=0`, `remainingTestMessages=0`。既存 Webhook 2 件は未変更。
  - ローカル復元: Run3 後も `apply-discordsrv-chat-formats.ps1 -Restore -RestoreManifest <b306 manifest>` で `config.yml` を pre-B306 バイトへ復元し、バックアップから `messages.yml`・`FuguDiscordHub/config.yml`・旧 `FuguDiscordHub.jar` を戻して 4 ファイルすべて SHA-256 一致を確認。一時バックアップ・Webhook スナップショットは削除。
  - サーバー停止・ports 未使用を確認。テスト以外のプレイヤーデータ・本番には触れていない。
- 証跡: [live-summary.txt](2026-12-20-B-306-evidence/live/live-summary.txt) / [verify-run1.json](2026-12-20-B-306-evidence/live/verify-run1.json) / [verify-run2.json](2026-12-20-B-306-evidence/live/verify-run2.json) / [verify-save-webhooks.json](2026-12-20-B-306-evidence/live/verify-save-webhooks.json) / [verify-run3-cleanup.json](2026-12-20-B-306-evidence/live/verify-run3-cleanup.json) / [live-apply.txt](2026-12-20-B-306-evidence/live/live-apply.txt) / [live-apply-idempotent.txt](2026-12-20-B-306-evidence/live/live-apply-idempotent.txt) / [live-apply-run3.txt](2026-12-20-B-306-evidence/live/live-apply-run3.txt) / [live-restore.txt](2026-12-20-B-306-evidence/live/live-restore.txt) / [live-restore-run3.txt](2026-12-20-B-306-evidence/live/live-restore-run3.txt) / [restore-hashes.txt](2026-12-20-B-306-evidence/live/restore-hashes.txt)

---

## 4. 独立パトロール

| 担当 | 初回（`c044e0d7`） | 修正後（`907344f8`） |
|---|---|---|
| A（スクリプト検証・復元・秘密） | CONDITIONAL（P0/P1 なし、P2×5）: preflight 分岐テスト不足、PARTIAL/UNKNOWN 未実証、冪等がバイト基準、messages 二重読み、Channels block 抽出 | **PASS（P0/P1/P2 なし、P3×2）** — 全 P2 解消確認 |
| B（Fugu ゲート） | **PASS**（P0/P1/P2 なし、P3×2） | **PASS（新規指摘なし）** — JDA ready・LinkageError 修正確認 |
| C（テスト・ライブ検証） | CONDITIONAL（P0/P1 なし、P2×3）: 事前スナップショット手順、削除失敗終了コード、対象ガード・Webhook 厳格特定 | **PASS（P0/P1/P2 なし、P3×3）** — 全 P2 解消＋Run3 実機 cleanup 証跡確認 |
| D（横断・異種） | Savant タイムアウトのため `general` 代替で実施。初回 CONDITIONAL（P0/P1 なし、P2×2）: verify のモード別 ok/終了コード矛盾、修正後 `/webhooks/{id}` 実機証跡欠落 | **PASS（P0/P1/P2 なし、P3×1）** — P2 全解消、Run3 実機 cleanup 証跡・文書整合確認 |

- 初回指摘への対応: preflight を `lib/b306-preflight.ps1` へ純関数化して全分岐テスト追加、値基準冪等、messages 単一読み、Channels 直下抽出、PARTIAL 誘発（messages を親が FileShare.Read で保持）・messages-only・置換前 cleanup 安全化、verify の slot-2/3 ガード・厳格スナップショット・新規 Webhook 1件限定・削除失敗時 ok=false/非0・`DELETE /webhooks/{id}`、JDA ready の DISCONNECTED 拒否、既存 bridge の LinkageError 捕捉、シナリオのログ判定/配送待ち 6 秒。手順書・計画書・設計メモへ事前スナップショット→削除→Webhook 後片付け→一時ファイル削除と完了条件を反映。
- R2 拡張計画書は Dot 文書監査へ再提出（受付 `0467036a…d25d8e5`）したが、30分待機で結果未返却（タイムアウト）だったため、以降はユーザー承認済み R2 設計と独立パトロールで検証した。本番適用・CLOSED は別承認のまま。
- 残存 P3（任意・非ブロッキング）: G1/G2 の静的検査対象に preflight lib は追加済みだが B285 パーサと lib パーサは二重実装のまま（同期コメントで運用）、`avatarLooksCrafthead` の無情報性は注記済み、検証記録の最終更新は本コミットで実施。

---

## 5. 未実施・未検証（証拠なし）

- **アイコンの目視確認**: メッセージ JSON の `avatarPresent=true` までは確認したが、Discord クライアント上での MC スキン顔画像の見た目確認は未実施（`iconVisuallyVerified=false`）。合成投稿は削除済み。`avatarLooksCrafthead` は Discord のメッセージ author.avatar が URL ではなくハッシュであるため常に false になる無情報フィールドだが、検証記録・JSON ではそのまま記録し、crafthead 実取得・表示の証明には使っていない。
- **本番適用**: `26.2 - コピー` への適用・本番実投稿・本番権限/閲覧範囲確認は未実施（後日別承認）。
- **他チャンネル・他ギルド・オフライン/オンライン UUID 混在環境**: 検証スロットの既存チャンネル・ボットのみ。実ユーザー（オンライン UUID）のアイコン取得は未検証。crafthead.net への実際の image 取得ログ/可用性は独立確認していない（Discord が投稿メッセージを表示した事実と avatarPresent=true を確認）。
- **Webhook 作成失敗時の挙動**（Bot に Manage Webhooks が無い場合）、Bot 再起動後の Webhook 再利用詳細、複数新規 Webhook が同時作成された場合の cleanup 拒否経路は実機未検証（コード上は fail-closed/1件限定）。
- Discord 実機での `@everyone` 通知有無のユーザー体感確認は未実施（`mentions=[]`・生メンションなしを API で確認）。

---

## 6. 保護対象非接触

本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 DB/playerdata、`secrets/`、人 OP 名 5 名、`ai-worker/` には触れていない。実 Discord は検証スロットの既存チャンネルへの合成テストのみ（Run1/Run2/Run3）で、削除・Webhook 後片付け・ローカル復元を実施済み。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集せず、main 統合・CLOSED 承認後に main 側で更新した。

---

## 7. main 統合・CLOSED 化（2026-12-20）

- 統合前確認: 最新 main `8a8f47ce`（B-307/B-305 取り込み後）をブランチへ取り込み（`21ff1e9e`、競合なし）。共有差分を再照合し、取り込み後に合成テスト 65/65 PASS・`:fugu-discord-hub:test` / `discordSrvJdaTest` / `jar` 成功（UP-TO-DATE 含む）・Node 構文チェック PASS を再確認。
- ユーザー main 統合承認後に `main` へ `--no-ff` マージ: **merge コミット `e6d7a63f`**（統合前 main `8a8f47ce`）。merge リース `lease-6d3e43cc35d9` を解放。
- ユーザー CLOSED 承認後に計画書を `CLOSED PASS` 化し、本検証記録・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を更新。レーン登録解除と worktree 片付けを実施。
- 未実施・別承認: アイコン見た目確認（`iconVisuallyVerified=false`）、β環境 `26.2 beta` への反映（ユーザー指定タイミング）、本番 `26.2 - コピー` への適用（本会話での明記まで完全待機）。
