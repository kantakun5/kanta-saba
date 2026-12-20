# B-306: Discordプレイヤーチャット Webhook＋MCスキン顔アイコン

- **状態**: `CLOSED PASS`（2026-12-20 `main` 統合 `e6d7a63f`・作業ブランチ最終 `2626b758`・合成テスト 65/65 PASS・検証スロット slot-2 実Discord合成テスト2回連続PASS＋cleanup経路実証・独立パトロール4体最終 PASS（P0/P1/P2=0）。β環境反映・本番 26.2 - コピー への適用・アイコン目視確認は別承認）
- **作成日**: 2026-12-20
- **ユーザー要望（2026-12-19）**: 「プレイヤーチャットのやつをボットが言うけど、プレイヤーごとにアイコンを反映するようにしてほしいな」
- **着工状況**: 2026-12-20 ユーザーが質問ツールで「実稼働有効化まで含めたい」「検証スロット→後で本番」「Fugu側ゲートも実装」「既存チャンネルで合成テスト」を選択。本R2版の範囲（検証スロット live enablement・Fugu送出ゲート・既存チャンネル合成テスト）で着工する。本番 `26.2 - コピー` は後日別承認。実 Discord の既存チャンネルへの合成テスト投稿と後片付けは本会話で承認済み。
- **関連**: [設計メモ](../audits/2026-12-20-B-306-discord-chat-avatar-webhook-design.md) / [B-285-DISCORD-WHITELIST-AUTO-AND-BOT-CHAT-TIDY](./B-285-DISCORD-WHITELIST-AUTO-AND-BOT-CHAT-TIDY.md) / [DISCORD-BOT-CHANNELS](../ops/DISCORD-BOT-CHANNELS.md) / [B-194-DISCORD-EVENT-LOG-CHANNEL](./B-194-DISCORD-EVENT-LOG-CHANNEL.md)
- **作業ブランチ / worktree**: `feat/b306-discord-chat-avatar-webhook` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b306-discord-chat-avatar-webhook`（起点 `main` `e5716648`）
- **担当モジュール**: `distribution`, `fugu-discord-hub`, `docs`（R1ヘッダは `distribution`, `docs` 想定だったが、R2拡張 §10 で `fugu-discord-hub` の送出ゲートを追加。R1本文の「Fugu Java変更なし」はR2で置換済み）
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名は未接触／非出力。本番配備は別承認。検証スロット slot-2 の既存チャンネルへの合成テスト（本会話で承認済み）はR2 §10.4のとおり実施し、投稿・新規Webhook削除・ローカル復元を完了した。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。
- **並列注意**: `distribution` / `docs` は他レーンと共有のため、変更ファイルは `distribution/scripts/apply-discordsrv-chat-formats.ps1`・新規テストスクリプト・`docs/ops/DISCORD-BOT-CHANNELS.md`・本バッチ計画書・設計メモ・検証記録・証跡のみに限定する。着工前と統合前に最新 main・共有差分を再照合する。

---

## 1. 2026-12-19 18:18 JSTの設計承認とB-306での採用案

| 項目 | 確定内容 |
|---|---|
| 表示方法 | Discord のプレイヤーチャットを **DiscordSRV の Webhook 配信**に切り替え、投稿者名を MC 名のみ、顔アイコンを MC スキンにする |
| アイコン取得元 | crafthead.net。空の `AvatarUrl` は提出側が調査した DiscordSRV 1.30.5 の既定値に依存する。最終取得先・渡る項目・稼働版は未確認。 |
| 投稿者名 | 装飾表示名ではなく **MC ユーザー名のみ**（`Experiment_WebhookChatMessageUsernameFormat: "%username%"`） |
| 本文形式 | `Experiment_WebhookChatMessageFormat: "%message%"`（D-068 の `MC名:Discord名:` 接頭辞なし。既存 Fugu Webhook モード対応が自動で抑止） |
| アイコン元の Discord アバター | 使わない（`Experiment_WebhookChatMessageAvatarFromDiscord: false`） |
| 既定 | 未設定・OFFからは新規有効化しない。スイッチなしは既存キー不変で、既存ONを停止しない。 |
| 有効候補の生成 | `-EnableWebhookChatAvatar` は合成隔離ターゲットのみ。スイッチ自体は外部操作・稼働環境の承認ではない。 |
| 対象チャンネル/カテゴリ作成・権限設定 | ユーザーが手動で行う（スクリプトは Discord サーバーを変更しない） |
| 実装範囲 | 設定スクリプトの opt-in 対応、厳格検証・原本保全・同一世代復元、合成テスト、運用手順書更新 |
| 実装外（別承認） | 実 Discord への送信・Webhook 作成/削除・crafthead.net 実取得・テストスロット有効化・本番適用 |

- 本人確認済みなのは指定済み宛先へのDiscordSRV Webhook、crafthead.netでの顔取得に必要なMC UUIDまたは名前、投稿者名はMC名のみ、チャンネル作成・権限設定は本人手動という範囲。キー・書式の詳細は採用案。指定3チャンネルへの一斉配送や公開範囲の拡張は認めない。
- 着工は対象版の本人確認を待つ。実有効化・外部送信・スロット・本番配備・main統合・CLOSEDは別承認。

---

## 2. 現行調査（2026-12-20・`main` `e5716648`）

- **DiscordSRV 1.30.5 の Webhook チャット配信**（`distribution/artifacts/DiscordSRV-Build-1.30.5.jar` の `config/ja.yml` と `WebhookUtil` / `DiscordSRV` バイトコード確認）:
  - 設定キー: `Experiment_WebhookChatMessageDelivery`（既定 false）、`Experiment_WebhookChatMessageUsernameFormat`（既定 `"%displayname%"`）、`Experiment_WebhookChatMessageFormat`（既定 `"%message%"`）、`Experiment_WebhookChatMessageUsernameFromDiscord`（既定 false）、`Experiment_WebhookChatMessageAvatarFromDiscord`（既定 false）、`AvatarUrl`（既定 `""`）。
  - 提出側調査で、DiscordSRV 1.30.5 は `AvatarUrl` が空のとき UUID 又は名前を含むcrafthead.net既定URLを組み立てるとされる。稼働中の実効設定・転送先の独立確認ではない。
  - `Experiment_WebhookChatMessageUsernameFormat` は `%displayname%` と `%username%` を置換する。MC ユーザー名のみを保証するため `%username%` を明示設定する。
  - `Experiment_WebhookChatMessageAvatarFromDiscord` が false の間は Discord ユーザーのアバターへ上書きされず、上記 MC スキン顔 URL が使われる。
- **Fugu 側 Webhook モード対応（B-285 実装済み）**:
  - `fugu-discord-hub/.../chat/DiscordSrvEmojiBridge.java` の `isWebhookDeliveryEnabled()` が DiscordSRV config の `Experiment_WebhookChatMessageDelivery` を実行時参照し、`transformOutbound(..., webhookMode)` で `LinkedChatFormatter.shouldPrefixDiscordOutbound` が webhook モード時は D-068 接頭辞を付けない。絵文字変換・ロールガードは維持される。
  - 既存テスト `DiscordSrvEmojiBridgeTest` に Webhook モードの接頭辞抑止・raw message only 形式のテストあり。本バッチで Java コード変更は不要。
  - 注: `AvatarUrl` が独自ホストを指すと crafthead.net 以外へ取得が向くため、有効化時は既存 `AvatarUrl` が空または承認済み crafthead.net テンプレート以外なら拒否する。
- **設定スクリプト**: `distribution/scripts/apply-discordsrv-chat-formats.ps1` は B-285 で `DiscordChatChannelBlockBots: true` の単一キー適用＋原本バックアップ＋ハッシュ manifest＋同一世代復元＋厳格 UTF-8/重複キー/型検証を実装済み。既存 `-Restore -RestoreManifest` は `schemaVersion=1` / `kind=b285-discordsrv-config` / `key=DiscordChatChannelBlockBots` のみ対応。新スイッチ・複数キー対応は未実装。
- **運用手順書**: `docs/ops/DISCORD-BOT-CHANNELS.md` は Webhook 配信を既定 OFF の候補として記載（`Experiment_WebhookChatMessageDelivery: false` 維持）。有効化スイッチの手順は未記載。
- **Discord サーバー側**: チャンネル/カテゴリ作成・Bot 権限付与は未確認・未変更。

---

## 3. ゴール / 非ゴール

### ゴール
1. `apply-discordsrv-chat-formats.ps1` に opt-in スイッチ `-EnableWebhookChatAvatar` を追加する。既定（スイッチなし）は従来どおり BlockBots＋messages.yml のみで、Webhook キーを有効化しない。
2. スイッチありの場合、DiscordSRV `config.yml` の以下 6 キーを 1 トランザクションで安全に設定する:
   - `Experiment_WebhookChatMessageDelivery: true`
   - `Experiment_WebhookChatMessageFormat: "%message%"`
   - `Experiment_WebhookChatMessageUsernameFormat: "%username%"`
   - `Experiment_WebhookChatMessageUsernameFromDiscord: false`
   - `Experiment_WebhookChatMessageAvatarFromDiscord: false`
   - `AvatarUrl: ""`
3. 既存 `DiscordChatChannelBlockBots: true` 適用と併用可能とし、厳格検証（UTF-8、BOM・制御文字・混在改行・タブインデント・先頭インデント・重複トップレベルキー・型異常・未承認 AvatarUrl ホストを無変更拒否）を維持・拡張する。
4. 変更時は原本バイトを create-new でバックアップし、ハッシュと変更対象キーのみの manifest を保存、世代再照合→原子的置換→読み戻し検証（対象値＋非対象トップレベルキー不変）を行い、二度目は無変更（冪等）。`-Restore -RestoreManifest` は既存 BlockBots manifest（schema v1）と新 Webhook manifest（schema v2）の両方を同一ターゲット・同一世代に限定して復元できる。
5. 合成ターゲットで再現可能な自動テストスクリプトを追加し、正常系・冪等・復元・異常系拒否・秘匿（トークン/チャンネル ID/生設定値を出力しない）・外部操作なしを検証する。
6. `docs/ops/DISCORD-BOT-CHANNELS.md` を更新し、Webhook チャット＋顔アイコンの前提条件（単一ギルド/承認済みチャンネル/Webhook 管理権限/チャンネル ID 秘匿）、有効化・復元コマンド、Fugu 側 Webhook モードの挙動、未検証事項（実 Discord・crafthead.net 実取得）を明記する。

### 非ゴール
- Discord サーバー上のチャンネル・カテゴリ作成、Bot 権限設定、Webhook の実作成・投稿・削除。稼働環境の設定有効化も対象外。
- Discord への実送信、`crafthead.net` への実問い合わせ、実クライアント/2-Bot ライブテストの実行。
- 本番 `26.2 - コピー` への適用、テストスロットへの適用（別承認）、`pins.json` 変更。
- Fugu の Java コード変更（`DiscordSrvEmojiBridge` 等は B-285 実装済みを利用）。ただし関連既存テストの回帰実行は行う。
- Webhook チャットの本文フォーマット変更（`%message%` 固定）、メンション仕様変更、Discord アバター使用。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の作業ブランチ編集（統合後 main 側で更新）。

---

## 4. ロックした判断

1. **既定 OFF**: 新規既定値の意味に限る。無指定実行は既存ONを含むWebhook 6キーを変更せず、稼働中の停止を保証しない。合成以外では有効化スイッチを拒否する。
2. **有効化時の必須値**:
   - `Experiment_WebhookChatMessageDelivery: true`
   - `Experiment_WebhookChatMessageFormat: "%message%"`
   - `Experiment_WebhookChatMessageUsernameFormat: "%username%"`
   - `Experiment_WebhookChatMessageUsernameFromDiscord: false`
   - `Experiment_WebhookChatMessageAvatarFromDiscord: false`
   - `AvatarUrl: ""`
3. **AvatarUrl 検証**: 有効候補生成では欠落、空、承認対象のcrafthead.netテンプレート2種の完全一致のみ許可。その他は無変更拒否。空への正規化は1.30.5の既定を選ぶ設定であり、実ロードされた版・実効URL・最終ホストの保証ではない。
4. **既存値の型検証**:
   - 対象キーが重複している場合は無変更拒否。
   - bool 3 キー（Delivery / UsernameFromDiscord / AvatarFromDiscord）は既存が absent または非引用の `true`/`false` のみ許可（引用符付き・数値・空・ネスト・複数行は型異常拒否）。
   - 文字列 3 キー（Format / UsernameFormat / AvatarUrl）は既存が absent または単純な二重引用符スカラー（制御文字・エスケープ・複数行・ネストなし）のみ許可。それ以外は型異常拒否。
   - 既存値が異なる安全なスカラーでもスイッチ明示時は承認値へ正規化する（バックアップから復元可能）。既存の非対象トップレベルキーは一切変更しない。
5. **トランザクションと manifest**:
   - スイッチなし: 既存 B-285 動作（`DiscordChatChannelBlockBots: true` のみ変更、schemaVersion=1 / kind=b285-discordsrv-config）を維持し、既存テスト互換を保つ。
   - スイッチあり: BlockBots と Webhook 6 キーを 1 候補にまとめて検証し、1 回のバックアップ＋schemaVersion=2 manifest（`kind: b306-discordsrv-webhook-chat-config`、`targetKeys` 配列、各キーの元状態（値そのものではなく `absent` / `false` / `true` / `string` / `empty` 等の固定状態ラベルのみ）、`originalSha256`、`candidateSha256`、`backupFileName`、`targetCanonicalPath`、`relPath`）を create-new で保存。秘密値・生設定値・チャンネル ID は manifest に書かない。
   - バックアップは `.fugu-infra/b285-discordsrv/` 配下（既存と同じ秘匿扱い）。manifest は schema v1/v2 両方を `-Restore` で判別し、同一ターゲット・同一 backupRoot 配下・バックアップハッシュ一致・現在ファイルが候補 SHA 一致の場合のみ原子的復元＋読み戻し検証。現在ファイルが原本 SHA なら無変更成功、それ以外（後続変更）は `B285_RESTORE_REFUSED generation-differs-later-changes-preserved` 相当の固定コードで拒否し内容を保持する。
   - スイッチありで既に全対象値が承認値（かつ BlockBots true）なら書き込み・バックアップ・manifest なしで成功（冪等）。
6. **書き込み前と失敗後**: 両候補と原本世代を検証するまで無変更。実書込み前に変更対象両ファイルの原本・復元情報を保全し、各置換直前に各世代を再確認。置換順序はconfig→messagesでも、原子的なのは各ファイルだけ。書込み開始後の失敗・結果不明はPARTIAL/UNKNOWN、原本と記録を保持し、成功表示・自動再適用・再起動/リロードをしない。config専用v1/v2復元を全体復元や停止の証拠にしない。
7. **秘密・ログ**: 例外・標準出力に config の生値、チャンネル ID、トークン、Webhook URL、例外詳細を出さない。固定コードとパス/キー名のみ。スクリプトは ASCII のみ（PowerShell 5.1 の BOM なし ANSI 解釈対策）。
8. **外部操作なし**: スクリプトはローカルファイルの読み書きと infra-common の op.lock のみ。Discord API・HTTP・`crafthead.net` へアクセスしない。実機検証・有効化は別承認。

---

## 5. 実装設計（詳細は設計メモ）

### 5.1 `distribution/scripts/apply-discordsrv-chat-formats.ps1`
- param に `[switch]$EnableWebhookChatAvatar` を追加。
- `Get-B285...` ヘルパーを一般化し、対象キー定義（常時 BlockBots、スイッチ時 Webhook 6 キー）を入力に候補生成・検証する。非対象比較は許可対象キー集合を除外して行う。
- 有効化時の既存値検証・欠落キー追記（末尾改行考慮）・既存行置換（行末コメント保持は可能な範囲で）・候補再検証・読み戻し検証を実装。
- manifest 書き出しを schema v1（従来）/v2（スイッチ時）に対応。`-Restore` は schema v1/v2 両対応。
- 出力メッセージは値を含めない固定文＋キー名/パスのみ（例: `Patched DiscordSRV webhook chat avatar settings: <config> (backup: ...; manifest: ...)`）。
- `-Target` の分類、ロック、リンク拒否、従来の整形は維持。新スイッチは合成隔離に限定し、`-AllowProduction` を併用しても許可しない。

### 5.2 新規合成テスト `distribution/scripts/test-b306-webhook-chat.ps1`
- ASCII のみ。`$env:TEMP` 配下に隔離合成ターゲット（`plugins\DiscordSRV\config.yml`・`messages.yml`・必要なら `.fugu-infra`）を作成し、`apply-discordsrv-chat-formats.ps1` を子プロセス実行して検証。本番/テストスロット/実 Discord/HTTP は一切触れない。
- 必須ケース:
  1. スイッチなし: Webhook キー未変更（false/欠落維持）、BlockBots=true、messages.yml 形式適用、manifest v1 作成。2 回目冪等。
  2. スイッチあり: 6 キーすべてが承認値、BlockBots=true、非対象キー・行末コメント等維持、manifest v2 作成。2 回目冪等（追加バックアップなし・バイト同一）。
  3. 復元: v2 manifest で原本バイト完全復元（readback hash 一致）、再実行は無変更成功。v1 manifest も従来どおり復元可能。適用後に手動変更を加えた世代は復元拒否し後続変更を保持。
  4. 異常系（すべて REFUSAL・無変更・messages.yml/config.yml ともバイト不変）: 対象キー重複、bool 型異常（引用符付き/数値/空/ネスト）、文字列型異常（非引用/エスケープ/複数行）、AvatarUrl 未承認ホスト（`https://crafatar.com/...` 等）、BOM、不正 UTF-8、混在改行、先頭インデント、タブインデント、トップレベル 0 件、config.yml が非 Leaf、本番ターゲットで `-AllowProduction` なし。
  5. 秘匿: 合成 config にテスト用センチネル（ダミーチャンネル ID/トークン様文字列）を入れ、スクリプトの stdout/stderr・manifest にセンチネルが含まれない。
  6. 出力が固定コード中心で、失敗時も生値を出さない。
- 実行は commander が行い、結果を証跡に保存。既存 `test-b221c-installer.mjs` の関連テスト（test 13 等）も回帰確認し、既知の test 11 不整合と区別して記録する。

### 5.3 `docs/ops/DISCORD-BOT-CHANNELS.md`
- 設定キー表に `Experiment_WebhookChatMessageUsernameFormat: "%username%"` と `AvatarUrl: ""` を追加し、意味・crafthead.net 既定・オフライン UUID 時の挙動を記載。
- 通常の手順書には合成ターゲットでの候補生成と復元だけを載せる。実環境の有効化コマンドとして案内しない。実効宛先・権限・閲覧範囲・同一世代・実ロードJAR・送信項目を確認できない環境は保留。
- Fugu 側: Webhook モード時は `DiscordSrvEmojiBridge` が D-068 接頭辞を抑止し本文のみ投稿、絵文字変換は維持、`%message%`・MC 名・MC スキン顔になることを記載。
- 実 Discord 送信・Webhook 作成・crafthead.net 実取得・テストスロット有効化・本番適用は未検証/別承認と明記。

---

## 6. レーン分割・実施手順

1. 指揮官: 返却版の対象・SHAと本人の実装指示を照合し、着工承認を確認する。確認までは後続ステップに進まない。
2. 実装（`ember-max` 1 体、ファイル非重複）: `distribution/scripts/apply-discordsrv-chat-formats.ps1`、`distribution/scripts/test-b306-webhook-chat.ps1`（新規）、`docs/ops/DISCORD-BOT-CHANNELS.md` を実装。自己検証禁止（ビルド/テスト実行は指揮官）。
3. 指揮官検証: 新テストスクリプト実行（全ケース PASS）、PowerShell 構文/ASCII チェック、既存回帰（`test-b221c-installer.mjs` の関連テスト、既知 test 11 は区別、`:fugu-discord-hub:test` で Webhook モード契約回帰）、`git diff --check`。結果と証跡を保存。
4. 独立パトロール（並列 4 体・Read-Only）: `ember-patrol`×3＋異種 1 体（Savant、タイムアウト時は `general` 代替）。観点: ①スクリプト検証・fail-closed・秘密 ②manifest/復元・世代・トランザクション ③テストスクリプト網羅・隔離・非外部操作 ④docs/仕様整合・Fugu連携・非ゴール。P0/P1=0、P2 は原則解消。
5. 検証記録・証跡保存（`docs/audits/2026-12-20-B-306-verification.md`、`docs/audits/2026-12-20-B-306-evidence/`）。
6. ユーザー報告。main 統合承認後に最新 main 取り込み・再テスト・再照合→統合→CLOSED 承認→状態更新・レーン片付け。
7. **別承認**: テストスロット/隔離 Discord 宛先での実有効化・実投稿・アイコン表示確認・後片付け（ローカル復元と外部後片付けを別確認）、本番適用。

---

## 7. 受入条件・完了条件

### 受入条件
- [ ] スイッチなし実行で Webhook キーが変更されず、既存の BlockBots/messages.yml 動作が維持される。
- [ ] 合成隔離の `-EnableWebhookChatAvatar` で6キーとBlockBotsが所定値になり、非対象不変・両原本保全・世代記録・読戻し・冪等が成立する。合成以外の有効化要求は無変更拒否。
- [ ] 対象キーの重複・型異常、未承認 AvatarUrl ホスト、文字コード/構文異常、本番ガード違反はすべて無変更拒否される。
- [ ] schema v1/v2 の `-Restore -RestoreManifest` が同一ターゲット・同一世代限定で復元し、後続変更時は拒否して内容を保持する。
- [ ] スクリプト出力/エラー/manifest に設定値・チャンネル ID・トークン様の秘密が漏れず、外部ネットワーク/Discord 操作がない。
- [ ] 合成テストスクリプトで上記全ケースが PASS し、既存関連回帰（`test-b221c` の関連テスト・`fugu-discord-hub` Webhook モードテスト）が確認される。
- [ ] 独立パトロール 4 体で P0=0 / P1=0。
- [ ] 手順書で合成候補生成・復元と稼働中有効化の別承認を区別する。
- [ ] 検証記録・証跡が `docs/audits/2026-12-20-B-306-evidence/` に保存される。

### 完了条件
- 受入条件と独立パトロールを満たし、別承認の main 統合・統合後確認・CLOSED 承認を経て完了。実 Discord 送信・実機確認・本番配備とは区別し、未実施は証跡に明記する。

---

## 8. 未実施・別承認範囲

- 実 Discord サーバーでの Webhook 作成・投稿・削除、実チャンネルへの送信、アイコン表示の目視確認。
- `crafthead.net` への実問い合わせ・レート/可用性確認。
- テストスロット（slot-2/slot-3）への本スクリプト適用・DiscordSRV 再起動・2-Bot/実クライアント確認。
- 本番 `26.2 - コピー` への適用（`-AllowProduction` 含む）。
- 上記はいずれも別承認・隔離宛先・合成データで行い、作成した投稿/Webhook の後片付けとローカル復元を別々に確認する。

---

## 9. 文書監査・変更履歴

- 2026-12-20: 初版作成（B-306）。B-285 §4.6 の設計承認を実装可能なスクリプト opt-in 仕様へ具体化。Dot 文書監査へ提出予定。
- 2026-12-20: R2拡張（検証スロット実稼働検証・Fugu送出ゲート・実Discord合成テスト）を実施。合成テスト65/65 PASS、`:fugu-discord-hub:test` 357 tests（0 failure, skipped 1既知）、`discordSrvJdaTest` 3 PASS、`slot-2` 実Discord合成テスト2回連続PASS＋cleanup経路実証（投稿・新規Webhook削除、ローカル4ファイルSHA復元、最終Webhook 2件・テスト投稿0件）、独立パトロール4体最終PASS（P0/P1/P2=0）。検証記録 [2026-12-20-B-306-verification.md](../audits/2026-12-20-B-306-verification.md)。アイコン目視未確認・本番未適用は別承認。
- 2026-12-20: 最新 main（B-307/B-305 等）取り込み後再検証し、ユーザー main 統合承認・CLOSED 承認を経て `main` へ統合（merge `e6d7a63f`）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新・レーン片付け済み。β環境・本番は未変更。

---

## 10. R2拡張: 実稼働有効化（検証スロット）＋Fugu送出ゲート＋実Discord合成テスト（2026-12-20 ユーザー承認）

> R1監査修正版（上記）のうち「`-EnableWebhookChatAvatar` を合成専用に限定」「実環境有効化は本版対象外」の部分を、ユーザー回答（検証スロット→後で本番／Fugu側ゲートも実装／既存チャンネルで合成テスト）に基づき以下へ拡張する。R1の厳格検証・正規綴り・原本保全・PARTIAL/UNKNOWN・秘密非出力・実効条件の考え方は維持する。

### 10.1 スクリプトの2モード
- `-EnableWebhookChatAvatar`: **合成隔離ターゲット専用**（R1どおり候補生成・テスト用）。`SYNTHETIC_ISOLATED` 以外は無変更拒否。
- `-EnableLiveWebhookChatAvatar`: **検証スロット専用**（`VERIFY_SLOT_2` / `VERIFY_SLOT_3`）。それ以外（`PRODUCTION_PROTECTED` / `SLOT_1` / `SYNTHETIC` / 不明）は無変更拒否（本番は後日別承認のため本版では拒否）。
  - 有効化前 preflight（すべて満たさなければ無変更拒否、生値・ID は出力しない）:
    1. 対象 `plugins\DiscordSRV-Build-1.30.5.jar` が存在し、リポジトリ `distribution\artifacts\DiscordSRV-Build-1.30.5.jar` と SHA-256 一致（ロード予定アーティファクトの同一性確認）。
    2. 対象 `plugins\FuguDiscordHub\config.yml` が存在し、`player-chat-webhook-approved-guild-id` と `player-chat-webhook-approved-channel-id` が 17–20 桁数字の異なる値で設定済み（厳格トップレベルパース）。
    3. DiscordSRV config のチャット宛先 `Channels.global`（inline JSON または block mapping）を一意に抽出でき、`player-chat-webhook-approved-channel-id` と一致する。抽出不能・複数・不一致は拒否。
    4. 抽出した `Channels.global` について、DiscordSRV config の `DiscordChatChannelBlockWebhooks` が `true` であること（Bot/Webhook エコー抑止設定の確認）。値が absent/false/不正なら拒否。
    5. 対象 FuguDiscordHub JAR が存在し、本バッチでビルドしたゲート入り JAR と同一 SHA であることは運用側で照合（スクリプトは存在確認のみ、実ゲートは送信時に fail-closed 確認）。
  - 設定値は合成モードと同じ 7 キー（BlockBots + Webhook 6 キー）だが、`AvatarUrl` は次項の明示テンプレートを設定する。
- `-Restore` と `-Enable*` の併用は拒否。

### 10.2 AvatarUrl の明示化
- R1では `AvatarUrl: ""` だったが、実ロード版依存を避けるため **`AvatarUrl: "https://crafthead.net/helm/{username}/{size}"`** を承認テンプレートとして明示設定する（username のみ送信・fragment なし・size は DiscordSRV が 128 に置換）。
- 既存 `AvatarUrl` は欠落/空/上記テンプレート/旧承認2テンプレート exact 一致のみ許可し、有効化・合成候補生成後は上記テンプレートへ正規化。それ以外は無変更拒否。
- Fugu ゲートも稼働中 DiscordSRV config の `AvatarUrl` が完全一致することを毎回確認する。

### 10.3 Fugu 側 プレイヤーチャット Webhook 送出ゲート（`fugu-discord-hub`）
- 新規 config キー（`fugu-discord-hub/src/main/resources/config.yml`、既定空）:
  - `player-chat-webhook-approved-guild-id: ""`
  - `player-chat-webhook-approved-channel-id: ""`
  - 空・不正は **全プレイヤーチャット Webhook を拒否**（fail-closed）。Bot 通常投稿や別宛先へフォールバックしない。
- `DiscordSrvEmojiBridge.Listener` に `GameChatMessagePostProcessEvent` の `ListenerPriority.MONITOR` ハンドラを追加（既存 NORMAL の絵文字変換・接頭辞抑止の後、DiscordSRV がチャンネル解決・権限確認・`DiscordUtil.sendMessage`/`WebhookUtil.deliverMessage` に入る前。DiscordSRV バイトコードで PostProcessEvent の cancel が送信中断になることを確認済み）。
- ゲート判定（新規クラス `PlayerChatWebhookGate`、テスト可能な純判定＋リフレクション環境アダプタ）:
  1. DiscordSRV `Experiment_WebhookChatMessageDelivery` が false なら通常 Bot モードとして何もしない（既存挙動不変）。
  2. true の場合:
     - DiscordSRV 実効設定（イベントごとに live 読込）: `Experiment_WebhookChatMessageFormat == "%message%"`、`Experiment_WebhookChatMessageUsernameFormat == "%username%"`、`Experiment_WebhookChatMessageUsernameFromDiscord == false`、`Experiment_WebhookChatMessageAvatarFromDiscord == false`、`AvatarUrl == "https://crafthead.net/helm/{username}/{size}"` をすべて確認。
     - Fugu config の approved guild/channel が 17–20 桁数字・異なる値で存在。
     - `event.getChannel()` を DiscordSRV `getDestinationTextChannelForGameChannelName` で JDA TextChannel に解決し、null でないこと、channel ID == approved channel、guild ID == approved guild、JDA ready、を確認。
     - 権限: `channel.canTalk()` true かつ Bot メンバーがそのチャンネル/ギルドで `Permission.MANAGE_WEBHOOKS` を持つことをリフレクションで確認（確認不能は拒否）。
     - メンション抑止: Webhook モード時、送信直前の processed message に対し `@everyone` / `@here` / `<@…>` / `<@&…>` が生のメンションとして残らないよう zero-width space 挿入で無害化（冪等）。既存 NORMAL 変換と MONITOR ゲートの両方で適用し、最終メッセージを確認。
     - いずれか1つでも不成立・例外・不明なら `event.setCancelled(true)` と固定理由コードのログのみ（ID・本文・例外詳細は出さない）。再送・別宛先・Bot モードへのフォールバックなし。
  - ゲートは追加の Fugu config キーで無効化できない（稼働中有効化時は常に必須）。
- 単体テスト（`fugu-discord-hub` 標準 `:test` で DiscordSRV/JDA 非依存の純判定＋偽環境）:
  - Webhook false→介入なし、approved 欠落/不正→拒否、各 DiscordSRV 設定不一致→拒否、channel/guild 不一致・未解決→拒否、canTalk/MANAGE_WEBHOOKS 不可/未確認→拒否、例外→拒否、全条件成立→許可。
  - メンション無害化（`@everyone`/`@here`/`<@id>`/`<@&id>`/通常文/絵文字/冪等）。
  - ログに ID・本文・例外詳細が出ないこと。
  - 既存 `DiscordSrvEmojiBridgeTest` の Webhook モード回帰を維持。

### 10.4 実 Discord 合成テスト（検証スロット・既存チャンネル、本会話で承認済み）
- 対象: `slot-2`（優先。使用中なら `slot-3`）。予約キュー経由。本番・slot-1 は触らない。
- 手順（指揮官）:
  1. 最新 main 取り込み後ビルド: `:fugu-discord-hub:test :fugu-discord-hub:jar :fugu-discord-hub:discordSrvJdaTest`、新テストスクリプト。
  2. 検証スロットの既存 config（DiscordSRV `config.yml`/`messages.yml`、FuguDiscordHub `config.yml`）と JAR をハッシュ付きバックアップ。
  3. 検証スロット FuguDiscordHub config に approved guild/channel ID を設定（既存 `emoji-guild-id` と DiscordSRV `Channels.global` からローカルで取得し、画面・ログ・文書に生 ID を出さない）。値の一致はスクリプト preflight で確認。
  4. 新 FuguDiscordHub.jar を検証スロットへ配置（ステージ手順/バックアップ付き）。
  5. `apply-discordsrv-chat-formats.ps1 -Target <slot-2> -EnableLiveWebhookChatAvatar` を実行し、backup/manifest 生成・readback 一致を確認。
  6. 実 Discord テスト前後に Webhook 後片付けを可能にするため、`node distribution/scripts/verify-b306-webhook-live.mjs --target <slot-2> --prefix B306-WEBHOOK-TEST- --save-webhooks <TEMP のローカル一時ファイル>` を実行し、既存 Webhook ID 一覧を一時ファイルへ保存（ID は画面・文書・証跡に出さない。テスト後に一時ファイルを削除）。
  7. サーバー起動＋2-Bot ライブシナリオ（新規 `b306-webhook-chat-avatar`）を **2 回連続**実行。合成チャット（`B306-WEBHOOK-TEST-<stamp>` とメンション無害化確認文字列を含む）を投稿し、サーバーログ/Fugu ログで拒否理由がないこと・DiscordSRV が Webhook 配信したことを確認。
  8. 各回の後に独立のローカル検証スクリプト（Discord API を Bot トークンで呼ぶが、トークン・チャンネル ID・Webhook ID を一切出力しない）を実行し、既存チャンネルの直近メッセージに Webhook 投稿があり、`content` に D-068 接頭辞がなく MC 名が投稿者名、生メンションがないことを確認。`--delete` でテスト投稿を削除し、`--cleanup-webhooks <同じ一時ファイル>` でテスト中に新規作成された Bot 所有 Webhook のみ削除し、一時ファイルを削除する。結果は固定フィールドのサニタイズ JSON として証跡保存。完了条件は終了コード 0 に加え、`messagesDeleteFailed=0`・`webhooksDeleteFailed=0`（削除実行時）を確認する。アイコン表示の独立確認はメッセージ JSON のみで合格扱いにせず、目視または payload/host 証拠で補完し、不明は未確認と明記する。
  9. 後片付け: テストで投稿した合成メッセージ・新規 Webhook が残っていないことを記録。ローカル config/JAR をバックアップからバイト一致復元し、SHA-256 照合。ローカル復元と外部後片付けを別々に証跡記録。
- 失敗時（権限不足・Webhook 作成不可・ゲート拒否・表示不一致・削除失敗）: 成功扱いにせず固定理由で報告し、テスト設定を復元・合成投稿を可能な範囲で削除。本番へ進まない。
- 実 Discord のアイコン目視はユーザーまたは画像確認手段で行い、証跡には何を確認できたか・できなかったかを明記。未確認を「検証済み」と書かない。
- ライブ preflight の各拒否分岐は `distribution/scripts/lib/b306-preflight.ps1` の純関数を合成テストから検証し、成功経路は検証スロット実機で確認する。PARTIAL/UNKNOWN は合成テストで置換失敗を誘発して検証する。

### 10.5 R2 受入条件（追加）
- [ ] `-EnableLiveWebhookChatAvatar` が検証スロット（slot-2/3）でのみ動作し、合成以外・本番・slot-1・preflight 不成立は無変更拒否。
- [ ] Fugu ゲートが Webhook 有効時の通常プレイヤーチャット全件に対し送出前に判定し、設定/宛先/権限/メンション/承認IDのいずれか不成立で無投稿・フォールバックなし。
- [ ] Fugu ゲート単体テスト（許可・各拒否・例外・メンション無害化・秘密非出力）と `:fugu-discord-hub:test` / `:fugu-discord-hub:discordSrvJdaTest` が全 PASS。
- [ ] 検証スロットで実 Discord 合成テスト 2 回連続 PASS（Webhook 投稿・MC 名・本文・D-068 接頭辞なし・生メンションなしを確認）または失敗理由と復元結果を証跡化。
- [ ] 合成投稿の外部後片付けとローカル config/JAR の SHA 一致復元を別々に確認。
- [ ] 本番 `26.2 - コピー` は未変更（後日別承認）。

### 監査R1: 合成で許す範囲と稼働中の停止条件
- `-EnableWebhookChatAvatar` は分類が確定した合成隔離先だけ。スイッチなしは既存ONも保持するため、停止確認の代用にしない。合成外の新規有効化は本版の完了条件に含めない。
- 別承認の稼働版では、承認済み単一ギルド・投稿種別ごとの実効チャンネル・許可された閲覧範囲・必要なBot権限・同じ宛先に属するWebhook・メンション抑止・設定世代を送出直前にも確認。変更・失効・不明な待機分は破棄し、旧Bot・別宛先・新設定へ流さない。これを設定だけで保証できない間は有効化しない。B-285のイベント抑止が通常プレイヤーチャットに継承されたとはみなさない。
- ロードするDiscordSRVアーティファクトと設定世代、実効テンプレートおよび最終取得先を独立に照合するまで有効化しない。Discordに渡る本文・MC名・顔URLと、顔の取得先に渡る情報は別に確認する。顔取得の識別子は必要なUUIDまたは名前の片方。URLへの追加情報（例: texture断片）や転送先の承認範囲が不明なら停止し、別サービス・Discordアバターへ切り替えない。
### 監査R1: 設定・復旧・証跡
- 両ファイルの候補と原本を照合し、変更分の原本と各候補・原本のSHAを準備記録に保全。各writerの排他または単独書込可能な隔離が証明できなければ無変更拒否。各置換直前に対象世代を再照合し、各読戻しまで排他を保持する。SHA一致は同じバイトの確認であり、単独で排他の証明にならない。
- 書込み後は両ファイルを独立読取で照合してから完了。片方だけ成功・中断・置換や読戻しの結果不明はPARTIAL/UNKNOWN。保全物を保持し、再適用・再起動・リロード・成功報告を禁止。復旧は同一隔離先で各対象が同一候補世代と確定した場合のみ。後続変更・不明状態を上書きしない。既に原本と一致しても復元操作の実施を意味しない。
- 合成で正規キーの型・一意性・非対象の保存を候補生成とは独立に確認する。成功群（承認テンプレートの値内#と行末コメントの判別を含む）と無変更拒否群を別ケースにし、既存ONへの無指定、片方だけ成功、中断、読戻し不明、再開と元からONの復元を必須にする。候補HEAD・実ファイルSHAとケース別期待値・結果・終了コードを保存。未実行・skip・集計のみは未判定とする。
- 本監査は静的文書のみ。合成試験、着工、実送信、実効権限、外部顔取得、実機、スロット、本番、統合、CLOSEDはいずれも確認・承認していない。
