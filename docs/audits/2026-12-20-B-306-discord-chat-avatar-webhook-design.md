# B-306 設計メモ: Discordプレイヤーチャット Webhook＋MCスキン顔アイコン

- 作成: 2026-12-20（指揮官: DeepSeek V4.1 Flash 1214）
- 対象バッチ: `B-306-DISCORD-CHAT-AVATAR-WEBHOOK`
- 基準: `main` `e5716648`（worktree `wt-b306-discord-chat-avatar-webhook` / branch `feat/b306-discord-chat-avatar-webhook`）
- 種別: 実装前の設計メモ（**計画書 `docs/batches/B-306-DISCORD-CHAT-AVATAR-WEBHOOK.md` が正本**。本書は現行コード・DiscordSRV 1.30.5 の調査と詳細設計）

---

## 1. 要望と確定仕様

### 1.1 要望（2026-12-19）
> 「プレイヤーチャットのやつをボットが言うけど、プレイヤーごとにアイコンを反映するようにしてほしいな」

提出者申告: 2026-12-20に「実装しよう」。対象版・範囲の独立確認は未完了。

### 1.2 既存の設計承認（2026-12-19 18:18 JST）と本バッチの適用範囲
- 既存設計承認: DiscordSRVの指定済み宛先へのWebhook作成・投稿・削除、crafthead.netの顔取得に必要なMC UUIDまたは名前、投稿者名はMC名のみ。記載3チャンネルは一斉配送の許可ではない。チャンネル作成と権限設定は本人手動。
- 18:18 時点では「着工・自動有効化・外部操作／実証・統合／CLOSED・本番配備は別決裁。今回は現行維持」とされ、B-285 では実装されなかった。
- B-306は設定スクリプト・合成試験・手順書の設計案。Java変更なしは現案の制約であり、その制約で実効条件を保証できなければ稼働環境ではOFFを維持する。着工対象版・範囲の本人確認待ち。実Discord操作・外部取得・スロット・本番は別承認。

### 1.3 設定候補（実効値・稼働承認ではない）
| 項目 | 値 | 根拠 |
|---|---|---|
| Webhook 配信 | `Experiment_WebhookChatMessageDelivery: true`（合成候補のみ） | 稼働中の有効化ではない |
| 本文 | `Experiment_WebhookChatMessageFormat: "%message%"` | D-068 接頭辞なし。Fugu 側 webhook モードが二重接頭辞を抑止 |
| 投稿者名形式 | `Experiment_WebhookChatMessageUsernameFormat: "%username%"` | 装飾表示名ではなく MC ユーザー名のみ（「MC名のみ」仕様） |
| Discord 名使用 | `Experiment_WebhookChatMessageUsernameFromDiscord: false` | MCユーザー名を用いる。認証済み本人の証明ではない |
| Discord アバター使用 | `Experiment_WebhookChatMessageAvatarFromDiscord: false` | MC スキン顔を使う |
| アバター URL | `AvatarUrl: ""` | DiscordSRV 1.30.5 の既定（空）が crafthead.net を選択 |
| 既定 | 新規既定OFF、スイッチなしは既存値不変 | 既存ONを停止しない |

---

## 2. 現行調査

### 2.1 DiscordSRV 1.30.5（`distribution/artifacts/DiscordSRV-Build-1.30.5.jar`）
- `config/ja.yml`（リソース）より:
  - 49 行: `Experiment_WebhookChatMessageDelivery: false`
  - 50 行: `Experiment_WebhookChatMessageUsernameFormat: "%displayname%"`
  - 51 行: `Experiment_WebhookChatMessageFormat: "%message%"`
  - 52 行: `Experiment_WebhookChatMessageUsernameFromDiscord: false`
  - 53 行: `Experiment_WebhookChatMessageAvatarFromDiscord: false`
  - 59 行: `AvatarUrl: ""`（コメント: 空でデフォルト値、`{texture} {username} {uuid} {uuid-nodashes} {size}` 利用可）
- `WebhookUtil.lambda$deliverMessage$0`（`javap -c` 確認）:
  - `DiscordSRV.getAvatarUrl(Player)` または `getAvatarUrl(name, uuid)` でアバター URL を取得。
  - `Experiment_WebhookChatMessageUsernameFormat` の `%displayname%` を表示名、`%username%` を `OfflinePlayer.getName()` に置換。
  - `Experiment_WebhookChatMessageFormat` の `%displayname%` / `%username%` / `%message%` を置換。
  - `Experiment_WebhookChatMessageAvatarFromDiscord` が true のときのみ Discord メンバーの `getEffectiveAvatarUrl()` で上書き。
  - `Experiment_WebhookChatMessageUsernameFromDiscord` がユーザー名に Discord 名を使う分岐。
- `DiscordSRV.constructAvatarUrl`（`javap -c` 確認）:
  - `AvatarUrl` が空なら、正規 UUID（オンライン）は `https://crafthead.net/helm/{uuid-nodashes}/{size}#{texture}`、オフライン UUID は `https://crafthead.net/helm/{username}/{size}#{texture}` を既定として選択。
  - `crafatar.com` を含む設定は警告の上 crafthead.net 既定へ差し替えられる（本スクリプトでは事前拒否）。
- 実 Discord への送信・Webhook 作成は別承認のため未実施。

### 2.2 Fugu `fugu-discord-hub`（B-285 実装済み）
- `DiscordSrvEmojiBridge.isWebhookDeliveryEnabled()` が DiscordSRV config の `Experiment_WebhookChatMessageDelivery` を反射取得。
- `transformOutbound(..., webhookMode)`:
  - 絵文字変換 `EmojiText.prepareForDiscordSrv(...)` は維持。
  - `LinkedChatFormatter.shouldPrefixDiscordOutbound(webhookMode, rawMessageOnlyFormat, body, playerName)` は `webhookMode == true` のとき即 false を返し、D-068 の `MC名:Discord名:` 接頭辞を付けない。
- `DiscordSrvEmojiBridgeTest` に Webhook モード・raw message only 形式のテストあり（B-285 時点 323 tests）。
- 提出側調査では設定追従が見込まれる。対象バージョンと契約の合成回帰が必要で、宛先の送出時制御を既存Fuguコードが保証するという意味ではない。

### 2.3 `apply-discordsrv-chat-formats.ps1`（B-285 実装済み）
- `-Target` 必須、`Resolve-FuguTargetIdentity` で本番/検証スロット/合成隔離を分類。本番は `-AllowProduction` 必須、slot-1/不明は拒否。
- `Enter-FuguOpLock` で `.fugu-infra` op.lock、maintenance lock 再入対応。
- `messages.yml` の整形（`MinecraftChatToDiscordMessageFormat` 等を `%message%` へ）。
- `plugins/DiscordSRV/config.yml` の `DiscordChatChannelBlockBots: true` 単一キー適用:
  - 厳格 UTF-8（BOM/制御文字/不正バイト/混在改行/タブインデント/先頭インデント/0 件拒否）、重複トップレベルキー拒否、bool 型検証。
  - 変更時は `.fugu-infra/b285-discordsrv/config.yml.<run>.bak` と `.manifest.json`（schemaVersion=1, kind=`b285-discordsrv-config`, key=`DiscordChatChannelBlockBots`, ハッシュ、バックアップ名）を create-new 作成。
  - 世代再照合（バックアップ/manifest 前と置換直前）、原子的置換、読み戻し（対象値 true・非対象トップレベルキー不変）。
  - 2 回目は無変更（冪等）。
  - `-Restore -RestoreManifest`: 同一ターゲット・backupRoot 配下・manifest schema v1/kind/key 検証、元/候補/現在 SHA 照合、原本一致なら無変更成功、候補一致なら原子的復元＋読み戻し、それ以外は後続変更保持で拒否。
- 制約: 単一キー専用・Webhook キー未対応・新スイッチなし。

### 2.4 運用手順書・既存テスト
- `docs/ops/DISCORD-BOT-CHANNELS.md`:
  - 設定キー表に `Experiment_WebhookChatMessageDelivery: false`（既定 OFF 維持）・`Format: "%message%"`・`UsernameFromDiscord: false`・`AvatarFromDiscord: false` を記載。
  - 稼働中の有効化は管理者確認や設定キーだけで成立しない。後述の実効条件が実証されるまで保留。
- `distribution/scripts/test-b221c-installer.mjs` test 13 が `apply-discordsrv-chat-formats.ps1` の本番分離・maintenance 再入・合成適用を検証。test 11 は main 既存の `live-test.ps1` 警告文字列不整合で既知失敗（B-285 記録）。

---

## 3. 実装設計

### 3.1 スクリプト param とキー定義

```powershell
param(
  [Parameter(Mandatory = $true)][string]$Target,
  [switch]$AllowProduction,
  [switch]$Restore,
  [string]$RestoreManifest = "",
  [switch]$EnableWebhookChatAvatar
)
```

- トップレベルに正規綴りだけを許す。大文字小文字を畳んだ比較は別表記・重複の検出にだけ用い、既存キーの同義扱いには用いない。
  - 常時対象: `DiscordChatChannelBlockBots` → bool `true`
  - `-EnableWebhookChatAvatar` 時のみ追加:
    - `Experiment_WebhookChatMessageDelivery` → bool `true`
    - `Experiment_WebhookChatMessageFormat` → quoted string `"%message%"`
    - `Experiment_WebhookChatMessageUsernameFormat` → quoted string `"%username%"`
    - `Experiment_WebhookChatMessageUsernameFromDiscord` → bool `false`
    - `Experiment_WebhookChatMessageAvatarFromDiscord` → bool `false`
    - `AvatarUrl` → quoted string `""`
- `-Restore` と `-EnableWebhookChatAvatar` の同時指定は拒否（復元は manifest の種類で決まる）。`-Restore` は従来どおり `-RestoreManifest` 必須、`-RestoreManifest` は `-Restore` 必須。

### 3.2 既存値の型検証（スイッチあり時）

- すべての対象キーについて、トップレベルエントリが 2 件以上なら `REFUSAL: B285_CONFIG_DUPLICATE_KEY`（既存コード踏襲）で無変更停止。
- bool キー:
  - absent または raw token が `true` / `false`（前後空白・行末コメント可）のみ許可。引用符付き・数値・空・`{}`/`[]`・複数行などは `REFUSAL: B306_CONFIG_TYPE_ANOMALY <key>` で拒否。
  - 既存値が期待と異なっても安全な bool なら承認値へ書き換える。
- 文字列キー:
  - absent または raw が単純な二重引用符スカラー `"..."`（内部に `"`・`\`・制御文字・改行を含まない）のみ許可。非引用・単一引用符・エスケープ・複数行・ネストは `REFUSAL: B306_CONFIG_TYPE_ANOMALY <key>`。
  - `AvatarUrl` はさらに内側の値が空、または以下の承認済みテンプレート exact 一致のみ許可:
    - `https://crafthead.net/helm/{uuid-nodashes}/{size}#{texture}`
    - `https://crafthead.net/helm/{username}/{size}#{texture}`
    それ以外は固定コードで無変更拒否。空は版依存の既定を選ぶだけで、外部取得先の実効保証ではない。
  - `Format` / `UsernameFormat` は既存が安全な引用文字列なら承認値へ上書き。
- 既存行にコメントがある場合は可能なら保持する（BlockBots の既存 `Get-B285TrailingComment` を再利用）。ただし文字列値に `#` を含む場合はコメント扱いしないよう、単純引用スカラーのパースで行末コメントを分離する。複雑な場合はコメントを落とさず安全側で拒否してもよい（拒否コードは `REFUSAL: B306_CONFIG_SYNTAX_ANOMALY`）。
- 追記・置換前後を、対象版の実パーサーと同等性が確認できる構造検証で比較する。同等性が不明な形式は無変更拒否。対象外の意味・値と対象外バイトを保存し、単一のトップレベルマッピングで重複なしと確定できた場合だけ許可。

### 3.3 manifest と復元

- スイッチなし:
  - 既存 B-285 形式を維持（schemaVersion=1, kind=`b285-discordsrv-config`, key=`DiscordChatChannelBlockBots`, originalValue state 等）。既存 `test-b221c` test 13 互換。
- スイッチあり:
  - schemaVersion=2, kind=`b306-discordsrv-webhook-chat-config`, relPath=`plugins/DiscordSRV/config.yml`, targetCanonicalPath, runId, appliedAtUtc, originalSha256, candidateSha256, backupFileName, targetKeys（配列: 上記 7 キー名）, originalStates（キー→`absent`/`false`/`true`/`quoted-string`/`approved-crafthead` 等の固定ラベルのみ。生値・URL 実値・ID は保存しない）を create-new 保存。
  - バックアップは `.fugu-infra/b285-discordsrv/config.yml.<run>.bak`、manifest は同 dir の `config.yml.<run>.manifest.json`。
  - 変更が必要な場合のみ作成し、不要（全対象キーが既に承認値）ならバックアップ/manifest を作らず出力 `DiscordSRV webhook chat avatar already configured: <config>`。
  - 置換開始前に無変更が確定した時だけ今回生成の未使用記録を整理可。開始後の失敗・中断・読戻し不能時は原本・manifestを保全しPARTIAL/UNKNOWNとして扱う。
- `-Restore -RestoreManifest`:
  - manifest パスは `backupRoot` 配下の Leaf に限定。JSON schema 検証:
    - v1: kind=`b285-discordsrv-config`, schemaVersion=1, relPath, key=`DiscordChatChannelBlockBots`（既存互換）。
    - v2: kind=`b306-discordsrv-webhook-chat-config`, schemaVersion=2, relPath, targetKeys 配列が期待 7 キー集合と完全一致（順不問・重複なし）、originalStates が固定ラベルのみ。
  - 共通: ハッシュ 64 hex、targetCanonicalPath 正規化一致、backupFileName mask `^config\.yml\.[A-Za-z0-9._-]+\.bak$`、バックアップ実ハッシュ一致、現在ファイル SHA が原本なら無変更成功、候補なら世代再確認後原子的置換＋読み戻し原本 SHA 一致、それ以外は後続変更保持で拒否。
   - v2復元後はconfig.ymlの原本に戻る。原本のDeliveryがtrueならtrueに戻り、停止を保証しない。
- v1/v2の `-Restore` はconfig専用。messages.yml、既送信投稿、作成済みWebhook、稼働中設定の停止・復旧を示さない。2ファイルの復元は後述の各世代の照合を要する。

### 3.4 外部操作・秘密

- スクリプトはローカルファイル以外に書き込まず、ネットワーク・Discord API・crafthead.net にアクセスしない。外部コマンドも起動しない。
- 出力・例外は固定コード＋キー名/パスのみ。config の値・URL・チャンネル ID・トークン・例外詳細を出さない。既存 `Write-Host "Patched ...: $config (backup: ...; manifest: ...)"` はパスのみで可。
- ファイルは ASCII のみ（BOM なし PowerShell 5.1 対策）。テストスクリプトも ASCII のみ。

### 3.5 `docs/ops/DISCORD-BOT-CHANNELS.md` 更新

- DiscordSRV 設定表:
  - `Experiment_WebhookChatMessageDelivery`: 新規既定false。明示スイッチ時のtrueは合成候補のみ。
  - `Experiment_WebhookChatMessageFormat`: `"%message%"`。
  - `Experiment_WebhookChatMessageUsernameFormat`: `"%username%"`（MC ユーザー名のみ、表示名を使わない）。
  - `Experiment_WebhookChatMessageUsernameFromDiscord`: `false`。
  - `Experiment_WebhookChatMessageAvatarFromDiscord`: `false`（MC スキン顔アイコン）。
  - `AvatarUrl`: 合成候補は空。提出側調査の1.30.5既定への委譲で、実送信時の取得先と項目は未検証。
- 手順書は合成隔離での候補生成と復元を記述する。実環境有効化は実効条件の実証と本人の別承認まで不可。再起動・リロードも本監査の対象外。
- 未検証事項（実 Discord 送信・Webhook 作成/投稿/削除・crafthead.net 実取得・アイコン目視・テストスロット/本番適用）を明記。

---

## 4. テスト計画

### 4.1 新規 `distribution/scripts/test-b306-webhook-chat.ps1`（合成テスト）
- `$env:TEMP` 配下にテストごとの隔離ディレクトリを作成（`SYNTHETIC_ISOLATED` 扱い）。各テストは `plugins\DiscordSRV\config.yml` と `messages.yml` を用意し、スクリプトを `powershell.exe -NoProfile -ExecutionPolicy Bypass -File` で実行。BOM 等の特殊ファイルは生バイトで書く。
- ケース一覧:
  1. 既定実行（スイッチなし）: 現実的な DiscordSRV 風 config（`Experiment_WebhookChatMessageDelivery: false`, `Format: "%message%"`, `UsernameFormat: "%displayname%"`, `UsernameFromDiscord: false`, `AvatarFromDiscord: false`, `AvatarUrl: ""`, `DiscordChatChannelBlockBots: false`, 非対象キー複数、行末コメント、CRLF/LF）。→ BlockBots=true、Webhook キーは不変、messages.yml 形式適用、v1 manifest 1 件。2 回目は差分なし・追加 manifest なし。
  2. 有効化（スイッチあり、上記 config）: 6 キー承認値（UsernameFormat `%username%`、AvatarUrl `""` 等）、BlockBots=true、非対象キー不変、v2 manifest 1 件、バックアップ原本一致。2 回目は無変更・追加バックアップなし・全ファイル同一。
  3. 有効化（キー欠落 config）: 7 キーが末尾追記され承認値になる。
  4. 有効化（既存 Format="%displayname%" 等の安全な引用文字列/真偽値）: 承認値へ正規化。
  5. 復元 v2: 適用後 `-Restore -RestoreManifest <v2 manifest>` で原本バイト完全復元、再実行で無変更成功。適用後に手動変更を加えた場合は拒否し、後続変更バイト保持。別ターゲット/manifest 改ざん/バックアップ破損も拒否。
  6. 復元 v1: スイッチなし適用で作った v1 manifest が従来どおり復元できる（両立確認）。
  7. 異常系（各ケースで config.yml・messages.yml の事前バイトが完全一致のまま、バックアップ/manifest 追加なし）:
     - 対象キー重複（BlockBots / Delivery / AvatarUrl 等）
     - bool 型異常: `Experiment_WebhookChatMessageDelivery: "true"`、`1`、空、`{}`、複数行
      - 文字列型異常: 非引用、エスケープ、単一引用符、複数行は拒否。正常な行末コメントは下記成功群で確認。
     - AvatarUrl 未承認: `https://crafatar.com/avatars/{uuid}`、`https://evil.example/{username}`、`http://crafthead.net/...`、引用符なし
      - 正規綴り以外の対象キー、単一マッピングとして解釈を確定できない形式、独立読取と不一致は拒否。
     - BOM、不正 UTF-8、混在改行、先頭インデント、タブインデント、トップレベル 0 件、config.yml がディレクトリ
      - 本番・スロット・不明区分への新スイッチはすべて拒否。実パスを触らず合成分類fixtureまたは同一候補と同一呼出し経路に結び付く証跡で確認。
  8. 秘匿: 合成 config の非対象キーにテスト用センチネル（`B306_SECRET_SENTINEL_...` 等、実秘密ではないダミー）を含め、スクリプト出力・エラー・manifest にセンチネルが出ないこと。エラー時も同様。
   9. 外部操作なし: 文字列スキャンは補助。合成隔離・外部通信なしで実施し、呼出先を含め静的確認する。
- テストスクリプトは全 PASS で終了コード 0、失敗時は非 0 と固定テスト名を出力。実 Discord・実サーバー・テストスロットには触れない。

### 4.2 既存回帰
- 関連回帰の必須ケースは個別に判定する。test 11は同条件の基準候補と突合できた場合に限り既存不整合と区別する。
- `:fugu-discord-hub:test`（`JAVA_HOME=C:\fugu-work\tools\jdk-25`、`GRADLE_USER_HOME=\gradle-home-fugu`）を回帰実行し、既存 Webhook モード契約テストを含む全件 PASS を確認（コード変更なしの確認）。
- `git diff --check`、PowerShell AST 構文チェック、対象スクリプトの ASCII-only 確認。

---

## 5. リスクと緩和

| リスク | 緩和 |
|---|---|
| 通常実行で誤って有効化・停止済みと誤認 | 既存値を維持するため既存ONをOFFとみなさない。合成外の明示有効化は拒否 |
| 設定上のURLと実効送信先が異なる | 稼働版・設定世代・実効テンプレート・実効転送先・渡る項目を確認できるまで有効化しない |
| 装飾表示名が投稿者名になる | `Experiment_WebhookChatMessageUsernameFormat: "%username%"` を明示設定（DiscordSRV が `getName()` で置換することをバイトコード確認） |
| Fugu 側で D-068 接頭辞が二重になる | B-285 実装済み `DiscordSrvEmojiBridge` webhookMode 抑止を利用し、既存テストで回帰確認 |
| manifest 破損・後続変更上書き | schema v1/v2 厳格検証、同一 target/backupRoot/ハッシュ/世代限定、後続変更時は拒否 |
| 設定値・ID のログ漏洩 | 固定コード・キー名・パスのみ出力。manifest は状態ラベルとハッシュのみ。合成テストでセンチネル非出力を確認 |
| 宛先・顔表示・後片付けの実機証明なし | 未検証として保留。実操作は別承認。現段階では合成以外で有効化しない |
| 既存 BlockBots 運用を壊す | スイッチなし時は schema v1・既存出力・既存順序を維持し、既存テストと回帰で確認 |

---

## 6. 保護境界・未実施範囲

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名・実 Discord サーバー・外部 HTTP には触れない。
- 合成テストは `$env:TEMP` の隔離ディレクトリのみ。テストスロット/本番への適用、DiscordSRV 再起動、実 Discord 確認、`crafthead.net` 実取得、Webhook 作成・投稿・削除、アイコン目視は別承認で実施する。
- 証跡は `docs/audits/2026-12-20-B-306-verification.md` / `docs/audits/2026-12-20-B-306-evidence/` に保存し、未実施事項を明記する。

### 監査R1: 合成で許す範囲と稼働中の停止条件
- `-EnableWebhookChatAvatar` は分類が確定した合成隔離先だけ。スイッチなしは既存ONも保持するため、停止確認の代用にしない。合成外の新規有効化は本版の完了条件に含めない。
- 別承認の稼働版では、承認済み単一ギルド・投稿種別ごとの実効チャンネル・許可された閲覧範囲・必要なBot権限・同じ宛先に属するWebhook・メンション抑止・設定世代を送出直前にも確認。変更・失効・不明な待機分は破棄し、旧Bot・別宛先・新設定へ流さない。これを設定だけで保証できない間は有効化しない。B-285のイベント抑止が通常プレイヤーチャットに継承されたとはみなさない。
- ロードするDiscordSRVアーティファクトと設定世代、実効テンプレートおよび最終取得先を独立に照合するまで有効化しない。Discordに渡る本文・MC名・顔URLと、顔の取得先に渡る情報は別に確認する。顔取得の識別子は必要なUUIDまたは名前の片方。URLへの追加情報（例: texture断片）や転送先の承認範囲が不明なら停止し、別サービス・Discordアバターへ切り替えない。
### 監査R1: 設定・復旧・証跡
- 両ファイルの候補と原本を照合し、変更分の原本と各候補・原本のSHAを準備記録に保全。各writerの排他または単独書込可能な隔離が証明できなければ無変更拒否。各置換直前に対象世代を再照合し、各読戻しまで排他を保持する。SHA一致は同じバイトの確認であり、単独で排他の証明にならない。
- 書込み後は両ファイルを独立読取で照合してから完了。片方だけ成功・中断・置換や読戻しの結果不明はPARTIAL/UNKNOWN。保全物を保持し、再適用・再起動・リロード・成功報告を禁止。復旧は同一隔離先で各対象が同一候補世代と確定した場合のみ。後続変更・不明状態を上書きしない。既に原本と一致しても復元操作の実施を意味しない。
- 合成で正規キーの型・一意性・非対象の保存を候補生成とは独立に確認する。成功群（承認テンプレートの値内#と行末コメントの判別を含む）と無変更拒否群を別ケースにし、既存ONへの無指定、片方だけ成功、中断、読戻し不明、再開と元からONの復元を必須にする。候補HEAD・実ファイルSHAとケース別期待値・結果・終了コードを保存。未実行・skip・集計のみは未判定とする。
- 本監査は静的文書のみ。合成試験、着工、実送信、実効権限、外部顔取得、実機、スロット、本番、統合、CLOSEDはいずれも確認・承認していない。

---

## 7. R2拡張: 実稼働検証（検証スロット）＋Fugu送出ゲート＋実Discord合成テスト

2026-12-20 ユーザー回答（検証スロット→後で本番／Fugu側ゲートも実装／既存チャンネルで合成テスト）を反映した追加設計。R1設計のうち「Switchは合成専用」「実環境有効化は対象外」を以下で置き換え、その他のR1制約（正規綴り・厳格検証・原本保全・PARTIAL/UNKNOWN・秘密非出力）は維持する。

### 7.1 スクリプト 2 モードと preflight

- 既存の `-EnableWebhookChatAvatar` は **SYNTHETIC_ISOLATED 専用** のまま（合成テスト候補生成）。
- 新規 `-EnableLiveWebhookChatAvatar`:
  - 許可対象は `VERIFY_SLOT_2` / `VERIFY_SLOT_3` のみ。`PRODUCTION_PROTECTED`（後日別承認まで）、`VERIFY_SLOT_1_PROTECTED`、`SYNTHETIC_ISOLATED`、不明は無変更拒否（固定コード `B306_LIVE_TARGET_REFUSED` 等）。
  - preflight（config/messages 候補検証前、すべて無変更で拒否）:
    1. `plugins\DiscordSRV-Build-1.30.5.jar` が Leaf で存在し、リポジトリの `distribution\artifacts\DiscordSRV-Build-1.30.5.jar` と SHA-256 一致。不一致/欠落は `REFUSAL: B306_LIVE_PREFLIGHT discord-srv-artifact`。
    2. `plugins\FuguDiscordHub\config.yml` が Leaf で存在し、厳格 UTF-8/トップレベル解析で `player-chat-webhook-approved-guild-id` と `player-chat-webhook-approved-channel-id` を一意に抽出。両方 17–20 桁数字・異なる値。欠落/型不正/重複/不一致は `REFUSAL: B306_LIVE_PREFLIGHT gate-config`。
    3. DiscordSRV `config.yml` の `Channels.global` を一意に抽出できる（inline JSON `Channels: {"global": "<id>"}` または block mapping の `global: "<id>"`）。抽出値が gate の approved channel ID と完全一致。それ以外は `REFUSAL: B306_LIVE_PREFLIGHT destination-mismatch`。
    4. `DiscordChatChannelBlockWebhooks` が厳格 bool `true`（absent/false/型不正は拒否）。
    5. `plugins\FuguDiscordHub-Build-...jar` または `FuguDiscordHub*.jar` が 1 件以上 Leaf で存在（実行中 JAR のゲート有無は送信時ゲートと 2-Bot 実測で確認、preflight は欠落拒否のみ）。
    6. `FuguDiscordHub/config.yml` に gate 無効化キー等は存在させない（ゲートは常時必須）。
- 設定ターゲット 7 キー:
  - 常時: `DiscordChatChannelBlockBots: true`
  - Webhook 6 キー:
    - `Experiment_WebhookChatMessageDelivery: true`
    - `Experiment_WebhookChatMessageFormat: "%message%"`
    - `Experiment_WebhookChatMessageUsernameFormat: "%username%"`
    - `Experiment_WebhookChatMessageUsernameFromDiscord: false`
    - `Experiment_WebhookChatMessageAvatarFromDiscord: false`
    - `AvatarUrl: "https://crafthead.net/helm/{username}/{size}"`
- `AvatarUrl` 既存値検証: 欠落、または二重引用符スカラーで値が空 / `https://crafthead.net/helm/{username}/{size}` / `https://crafthead.net/helm/{username}/{size}#{texture}` / `https://crafthead.net/helm/{uuid-nodashes}/{size}#{texture}` の exact 一致のみ許可し、候補では常に `https://crafthead.net/helm/{username}/{size}` へ正規化。それ以外は `REFUSAL: B306_CONFIG_AVATAR_URL_UNEXPECTED`。
  - username のみ送信、fragment なし、`{size}` は DiscordSRV が 128 に置換することをバイトコードで確認済み。オフライン UUID 環境でも username テンプレートは動く。
- トップレベル対象キーは正規綴り（大小文字完全一致）の行のみを対象とする。大小文字を畳んで一致する別綴りが存在する場合は、対象キーの重複/別表記として無変更拒否（正規キーへ勝手に同義扱いしない）。
- manifest は R1 §3.3 の schema v2（`kind: b306-discordsrv-webhook-chat-config`、`targetKeys` 7 キー、`originalStates` 固定ラベル、`targetMode: "synthetic" | "live"` を追加してよい）。live でも生値・ID は保存しない。
- 2 ファイル書込みの R1 制約（各ファイル原本・候補・SHA を保全、各置換直前の世代再確認、各読戻しまで排他保持、片方成功/中断/読戻し不明は PARTIAL/UNKNOWN、保全物保持、自動再適用/成功報告なし、config専用復元は全体復旧を意味しない）を `messages.yml` と `config.yml` の両方に実装する。R1の `apply-discordsrv-chat-formats.ps1` は元々 config→messages の順で書くため、prepare 記録（両ファイル原本バックアップと SHA）を Phase1 完了後に作成し、各置換直前再照合、両ファイル独立読戻し、失敗時 PARTIAL/UNKNOWN 出力で停止する。

### 7.2 Fugu ゲート設計（`fugu-discord-hub`）

- 新規クラス `dev.fugu.discord.hub.chat.PlayerChatWebhookGate`（package-private/public）:
  - 純判定: `record Settings(boolean webhookDelivery, String format, String usernameFormat, boolean usernameFromDiscord, boolean avatarFromDiscord, String avatarUrl, String approvedGuildId, String approvedChannelId, String resolvedChannelId, String resolvedGuildId, boolean canTalk, boolean canManageWebhooks)`
  - `static Decision evaluate(Settings s)` → `ALLOW` または固定 `DenyReason`:
    - `NOT_WEBHOOK_MODE`（ゲート非介入）
    - `APPROVAL_MISSING` / `APPROVAL_INVALID`
    - `DISCORD_CONFIG_MISMATCH`
    - `DESTINATION_UNRESOLVED` / `DESTINATION_MISMATCH` / `GUILD_MISMATCH`
    - `PERMISSION_DENIED` / `PERMISSION_UNKNOWN`
  - `Decision` は `allow` / `gateActive` / `reason`。`webhookDelivery=false` は `gateActive=false, allow=true`。
  - 文字列比較: approved IDs は `^[0-9]{17,20}$` かつ非等。format/usernameFormat/avatarUrl は exact 一致。boolean はすべて期待値。resolved IDs は完全一致。
  - `static String neutralizeMentions(String processed)`:
    - `@everyone` → `@\u200beveryone`、`@here` → `@\u200bhere`、`<@` → `<@\u200b`（`<@&` も同様に分割）。既に `\u200b` が続く場合は二重挿入しない。通常文・絵文字・既存 `<:emoji:id>` は変更しない。
    - DiscordSRV の Webhook メッセージ送信時にマスメンション/ユーザー/ロールメンションが発火しないことを目的とする（Discord の実際の挙動は live テストで `@everyone` テスト文字列と `mentions` 空を確認）。
- `DiscordSrvEmojiBridge` 配線:
  - コンストラクタに `Supplier<String> approvedWebhookGuildId` / `Supplier<String> approvedWebhookChannelId` を追加（既存コンストラクタは空供給のオーバーロードで互換維持）。`FuguDiscordHubPlugin` は `() -> getConfig().getString("player-chat-webhook-approved-guild-id", "")` / channel を渡す。
  - NORMAL の `onGameToDiscord` の `transformOutbound` で webhookMode 時は `neutralizeMentions` も適用（絵文字・ロール処理の後、D-068 抑止済み本文へ）。
  - 同 Listener に `@Subscribe(priority = ListenerPriority.MONITOR) onGameToDiscordWebhookGate(GameChatMessagePostProcessEvent event)`:
    - `event.isCancelled()` なら return。
    - リフレクションで DiscordSRV 実効設定を取得（Delivery/Format/UsernameFormat/UsernameFromDiscord/AvatarFromDiscord/AvatarUrl）。取得不能は `gateActive=true` 相当で拒否側に倒す（Webhook モード判定不能時は安全側=キャンセル? ただし通常 Bot モードで DiscordSRV 未接続時に誤キャンセルしないよう、`DiscordSRV.config()` が取得でき Delivery が true と確認できた場合のみゲート作動。Delivery false 確認時は非介入。取得例外時は非介入ではなく「Webhook モード判定不能」としてキャンセルするか? 稼働中は DiscordSRV config は通常取得可能。例外時キャンセルで fail-closed とし、固定ログ `WEBHOOK_GATE_UNCONFIRMED` を出す）。
    - 解決した JDA channel の ID/guild ID/canTalk/manageWebhooks をリフレクション取得（既存 `DiscordSrvRelay` の手法を参考に、`github.scarsz.discordsrv.DiscordSRV.getPlugin().getDestinationTextChannelForGameChannelName(event.getChannel())`、`channel.getId()`、`channel.getGuild().getId()`、`channel.canTalk()`、`guild.getSelfMember().hasPermission(channel, Permission.MANAGE_WEBHOOKS)` 相当）。Permission enum は DiscordSRV shaded JDA のクラス名で反射取得。
    - `neutralizeMentions(event.getProcessedMessage())` を再適用して `event.setProcessedMessage(...)`。
    - 拒否時 `event.setCancelled(true)`、ログは `webhook chat gate denied: <reason>`（ID/本文/例外詳細なし）のみ。許可時は追加ログなし（または INFO 1 行固定）。
- config.yml（`fugu-discord-hub/src/main/resources/config.yml`）:
  ```
  # B-306: only the approved guild/channel may receive player-chat Webhook posts.
  # Blank or invalid = deny all player-chat Webhook posts (fail-closed; no fallback to bot mode/other channel).
  player-chat-webhook-approved-guild-id: ""
  player-chat-webhook-approved-channel-id: ""
  ```
- 単体テスト（`fugu-discord-hub/src/test/java/...`、標準 `:test` で DiscordSRV JAR 非依存）:
  - `PlayerChatWebhookGateTest`: 許可/Webhook非作動/approval欠落・不正/各設定不一致/宛先未解決・channel不一致・guild不一致/canTalk false/MANAGE_WEBHOOKS false/例外・未確認の全分岐、固定 reason、秘密非出力。
  - メンション無害化テスト（`@everyone`, `@here`, `<@123>`, `<@&456>`, 通常文, 絵文字, 冪等）。
  - `DiscordSrvEmojiBridgeTest` 追加: webhookMode 時のみ無害化、通常モード不変、既存テスト回帰。
  - ゲートのリフレクション環境アダプタは偽オブジェクト/プロキシで成功率・拒否率を検証できる範囲でテスト。DiscordSRV/JDA 実型テストを追加する場合は `discordSrvJdaTest` に分離（共有 test classpath へ DiscordSRV JAR を混ぜない B-285 教訓を維持）。

### 7.3 実 Discord 合成テスト計画（検証スロット）

- 新規シナリオ `distribution/live-test/scenarios/b306-webhook-chat-avatar.mjs`（または既存 smoke を流用し、新規の方が検証項目を固定できるため新設推奨）:
  - `budgetMs` 短め（例 3 分）。`fugubot1` で参加、`fugubot2` で受信確認。`fugubot1.chat("B306-WEBHOOK-TEST-<stamp> @everyone <@123456789012345678>")` を送信し、`fugubot2` が描画されたチャットを受信（既存 smoke 同様、D-068 表示は MC 側で従来どおり）。シナリオは Discord API を呼ばない。
- 新規ローカル検証スクリプト `distribution/scripts/verify-b306-webhook-live.mjs`（または `.ps1`）:
  - 引数 `-Target <slot-2>` と `-TokenPrefix B306-WEBHOOK-TEST-`。対象の `plugins\DiscordSRV\config.yml` から BotToken と Channels.global ID をローカル読み取り（**絶対に標準出力・エラー・ファイルへ出さない**）、Discord REST API `GET /channels/{channel_id}/messages?limit=20` を Bot 認証で取得。
  - 検証（固定フィールドのみ出力、ID/トークンは出力しない）:
    - 直近メッセージに `content` が `B306-WEBHOOK-TEST-` で始まるものが存在。
    - `webhook_id` が存在（Webhook 投稿）。
    - `author.username` が `fugubot1`（D-068 接頭辞なし・MC 名）。
    - `content` に `B306-WEBHOOK-TEST-` とテスト本文が含まれ、`@everyone` が生文字列でなく zero-width space で分断されている、`mentions` 配列が空。
    - メッセージ `author` に avatar/URL 関連フィールドがあれば crafthead.net 由来かを確認。なければ「メッセージ JSON からはアイコン URL を独立確認できない」と明記し、ユーザー目視または DiscordSRV ログ（秘密を出さない範囲）で補完。
  - テスト投稿削除: `DELETE /channels/{channel_id}/messages/{message_id}` を試行し成功/失敗件数を記録。`--delete` 実行時に失敗が1件でもあれば `ok=false`・終了コード非0とする。
  - Webhook後片付け: テスト前に `--save-webhooks <TEMP path>` で既存 Webhook 一覧（厳格スキーマ・ID は一時ファイルのみ）を保存し、テスト後に `--cleanup-webhooks <同ファイル>` でテスト中に新規作成された Bot 所有 incoming Webhook のみ削除する（`owner.id` 等の Bot 所有条件・DiscordSRV 由来条件・想定外複数の場合は削除せず拒否）。失敗件数があれば `ok=false`・終了コード非0。一時ファイルは終了後に削除し、標準出力・証跡には ID を出さない。
  - 対象ガード: `--target` は `%LOCALAPPDATA%\fugu-verify\slot-2` または `slot-3` と正規化完全一致のみ許可し、それ以外（本番・slot-1・任意パス）は固定エラー `TARGET_REFUSED` で拒否。
  - 実行は指揮官がローカルで行い、出力はサニタイズ JSON として `docs/audits/2026-12-20-B-306-evidence/live/` に保存（ID・トークン・生 Webhook URL は保存しない）。JSON の `avatarFieldObservable`/`iconVisuallyVerified` を区別し、JSON 単体でアイコン目視合格とはしない。
- 検証スロット手順:
  1. 予約: `fugu-coord.ps1 reserve` で slot-2（使用中なら slot-3）を確保。
  2. バックアップ: 対象スロットの `plugins\DiscordSRV\config.yml`、`messages.yml`、`plugins\FuguDiscordHub\config.yml`、`plugins\FuguDiscordHub*.jar` を `.fugu-infra` 外の一時バックアップ（または `distribution/artifacts` 配下の検証バックアップ）へ SHA-256 付き保存。
  3. FuguDiscordHub config の approved ID 設定: 既存 `emoji-guild-id`（または `identity-guild-id`）と DiscordSRV `Channels.global` の値を、コンソールに表示しない PowerShell で読み取り `player-chat-webhook-approved-guild-id` / `player-chat-webhook-approved-channel-id` 行へ書き込む（生 ID はログ・文書に出さない）。config バックアップは手順2で取得済み。
  4. ビルドした `FuguDiscordHub.jar` を対象スロット `plugins/` へ配置（`stage-prod-26.2.ps1` の対象スロット向け手順または直接バックアップ付きコピー。B-221 のステージが使える場合はそれに従う）。
  5. `apply-discordsrv-chat-formats.ps1 -Target <slot> -EnableLiveWebhookChatAvatar` を実行（preflight が通ることを確認、manifest/backup/readback の結果を記録）。
  6. `live-test.ps1 -Scenario b306-webhook-chat-avatar -Target <slot>` を **2 回連続**実行（予約キュー経由）。各回の後に `verify-b306-webhook-live.mjs` を実行し、Webhook 投稿・作者名・本文・メンション安全性を確認、合成投稿を削除。
  7. サーバー停止後、ローカル config と旧 JAR をバイト一致復元し SHA-256 照合。DiscordSRV の Webhook 新規作成分が残っていれば削除結果を記録。復元と外部後片付けを別々に記録。
  8. 失敗時も手順7の復元・後片付けを必ず実施し、失敗理由を固定コード/サニタイズ出力で記録。
- 検証スロットで使う Discord チャンネルは既存 `Channels.global`（本会話で合成テスト承認済み）。実ユーザーへの影響を最小化するため投稿は 1 シナリオあたり 1〜2 件の合成文のみ、削除を試みる。メンションは無害化により通知されないことを目標とし、万一通知リスクがある挙動（生メンション）を検出した場合は直ちに失敗として以後のテストを止める。

### 7.4 R2 の完了条件・未実施範囲
- 完了条件: R1 受入条件＋R2 受入条件（計画 §10.5）、独立パトロール4体 P0/P1=0、検証スロット実 Discord 合成テスト2回連続 PASS（または失敗と復元を証跡化）、ローカル復元・外部後片付け確認。main 統合・CLOSED は別承認。本番適用は後日別承認。
- 未実施: 本番 `26.2 - コピー` 適用、本番での実投稿確認、Discord アイコンの最終目視（可能ならユーザー確認）、実効権限の本番側事前照合、Webhook 新規作成失敗時の挙動（権限不足の場合の実測）、他チャンネル・他ギルド。
