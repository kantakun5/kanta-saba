# B-108 — セキュリティとプライバシー

状態: **CLOSED**（2026-10-25。実クライアントでサムネイル/プレビュー確認済み）  
親: B-105（浅い実装の総ざらい）。B-106 / B-107 は CLOSED。  
目的: 公開トンネル・一般プレイヤー・悪意あるクライアントから見た穴を塞ぐ。本番は触らない。

## なぜ必要か

B-105 の C / F グループで、次の穴が見つかっている。

- `/v1/token` が無認証。公開 playit トンネルから誰でも upload token を発行でき、2MB を無制限に保存できる
- `/media complete` が Gateway の所有者を見ず、`AssetRegistry` を上書きできる
- `/media forget` が Gateway の削除結果を見る前にローカル登録を消す
- `/v1/assets/{id}/meta` が `sub`（プレイヤー UUID）を公開している
- `/fuguai approve` / `fugu.ai.use` が default true。`/fuguai pull` は誰でも連打でき、有料 Jev を呼べる
- `applyToOracle` が HMAC / expiry / deployment を再検証しない
- `shared-secret: dev-only-change-me` の起動ガードが無い
- Discord の snowflake が Minecraft チャットに出る

## やること

### 1. MediaGateway の認証・容量

- `/v1/token` は次のどちらかを要求する
  - `X-Fugu-Media-Secret: <control secret>`（Paper の管理コマンド用）
  - `Authorization: Bearer <media-grant>`（Paper がプレイヤー UUID に発行する短命 HMAC grant、aud=`media-grant`、TTL 10分）
- `sub` は UUID を要求。grant の `sub` を正とし、body の `sub` は無視する
- 匿名 token は `--allow-anonymous-token` を明示したときだけ。`--production` では起動拒否
- `/v1/token` に subject 単位のレート制限（10回/分）
- `/v1/upload` は token の one-time jti を維持
- `AssetStore` に総バイト上限（`--max-total-bytes`、既定 256MB）を追加。超過は 507 `QUOTA`
- `/v1/inspect` は `X-Fugu-Media-Secret` を要求
- `/v1/assets/{id}/meta` は public では `sub` を返さない。control secret があるときだけ `sub` を返す

### 2. Paper 側の grant と所有権

- `MediaConfigFrame` v2 に `gatewayUrl` + `uploadGrant` を載せる。v1 も decode 可能にする
- `FuguMediaBridgePlugin` が `MediaGrant` を発行し、join 時と2分ごとに再送
- `MediaGrant` は `fugu-contracts` に置き、Gateway の `TokenService` と同じ payload/HMAC 形式にする
- `GatewayClient.issueGrant` / `assetMetaAsync` を追加
- `/media complete`
  - assetId を canonical UUID に正規化
  - `RateGate` で連打を制限
  - Gateway の meta を control secret 付きで取得し、`sub` が実行者と一致することを確認
  - `AssetRegistry.note` は `putIfAbsent`。他人の所有なら拒否
  - 成功時だけチャットに broadcast
- `/media discord` は所有者（または admin）だけ
- `/media forget` は Gateway の削除成功（または既に DELETED/EXPIRED/UNKNOWN）のときだけローカルを消す

### 3. Discord のプライバシー

- `lookupDiscordUsername` は snowflake を返さない。解決できなければ empty
- Discord→MC の unlinked 表示は `Discord:message`（`?` ではない）
- `LinkedChatFormatter` の表示決定を純関数化してテスト

### 4. 提案ブリッジ

- `fugu.ai.use` / `fugu.ai.approve` を default false（op のみ）
- `fugu.ai.pull` を追加し default false。`/fuguai pull` は権限 + cooldown + single-flight
- manual pull と auto pull は同じ `autoBusy` / `lastAutoMillis` を共有し、同時実行と `jev-min-gap` を守る
- `applyToOracle` で `ProposalVerifier.verify` を再実行（HMAC / expiry / deployment）
- `ProposalInbox` に上限と古い entry の prune
- `shared-secret` が空 or `dev-only-change-me` で `allow-dev-secret: false` なら plugin を disable
- B-092 の手順に「本番の proposal secret と worker の secret を同じ値にする」を追加

### 5. 攻撃テスト

- JUnit:
  - `MediaGrant` の round-trip / tamper / expiry
  - `TokenService` が `MediaGrant` を受ける
  - `AssetStore` の quota
  - `AssetRegistry` の owner 上書き拒否
  - `LinkedChatFormatter` の snowflake 非表示
  - `ProposalVerifier` の expiry / HMAC / deployment
  - `PullGate` の cooldown / single-flight
- `distribution/scripts/security-smoke.ps1`
  - temp secret で gateway を別ポートに起動
  - 無認証 `/v1/token` → 401
  - 偽 grant → 401
  - 正しい control secret / grant → 200
  - token replay → 401
  - 無認証 `/v1/inspect` → 401
  - public meta に `sub` が無い
  - quota 超過 → 507
  - 秘密は画面に出さない
- サブエージェントに変更後の差分を攻撃レビューさせる

## 非ゴール

- 本番 `26.2 - コピー`、playit、秘密、プレイヤーDB
- worker `/v1/propose` の認証（localhost のみ。必要なら別バッチ）
- Companion の configuration-phase hello
- 価格・経済ロジックの変更

## 検証

- `:fugu-contracts:test` / `:fugu-media-gateway:test` / `:fugu-media-bridge:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `:fugu-proposal-bridge:test` / `:fugu-proposal-contract:test` / `:fugu-discord-hub:test`
- `security-smoke.ps1` を temp gateway で実行
- 検証サーバーへ新しい gateway / bridge / Companion を反映
- 実クライアントで画像 upload → `/media complete` → サムネ/プレビューを確認
- 旧クライアント（grant 無し）が upload できないことを確認（fail-closed）

## 完了条件

- [x] 無認証で `/v1/token` を叩けない
- [x] grant 無し・偽 grant・期限切れ grant で upload token を発行できない
- [x] token の one-time 性が維持されている
- [x] public meta に `sub` が出ない
- [x] `/media complete` が他人の asset を登録できない
- [x] `/media forget` が Gateway 失敗時にローカルを消さない
- [x] `/fuguai` の危険コマンドが op のみ
- [x] 期限切れ・改ざん proposal を approve できない
- [x] snowflake が MC チャットに出ない
- [x] 本番、playit、秘密、プレイヤーDBを触っていない

## 結果（2026-10-25）

### Media

- `MediaGrant`（`fugu-contracts`）を追加。Paper がプレイヤー UUID に短命 grant を発行し、`MediaConfigFrame` v2 で Companion に渡す。Companion は grant を `/v1/token` に送る
- `/v1/token` は control secret または grant を必須化。`sub` は UUID、per-subject 10/min、匿名は `--allow-anonymous-token` の明示時だけ（`--production` では起動拒否）
- `/v1/upload` は one-time jti、per-subject 20/min、`AssetStore` の総量 quota（既定 256MB、`--max-total-bytes`）とプレイヤー別 quota（既定 32MB、`--max-subject-bytes`）を追加。`put` を同期化し、並列 upload でも quota を超えない
- `/v1/inspect` / `/v1/assets/{id}/read-token` / `DELETE /v1/assets/{id}` は control secret 必須。`/v1/assets/{id}/meta` は public では `sub` も `expires` も返さず、secret があるときだけ返す
- Gateway の HTTP executor を固定 16 threads、preview encode を semaphore 2、`Cache-Control: no-store`、jti/tombstone/rate map の上限を追加
- Paper は `control-base-url`（loopback）と `public-gateway-url` を分離。secret は公開 URL に送らない
- `/media complete` は canonical UUID + rate gate + Gateway meta の `sub` 照合。`AssetRegistry.note` は first-owner-wins
- `/media discord` は所有者/admin のみ。caption から assetId を削除
- `/media forget` は Gateway 削除成功（または DELETED/EXPIRED/UNKNOWN）のときだけローカルを消す
- `/media info` は所有者/admin 以外で投稿者名・時刻を隠す。`tokenPreview` を削除
- `GatewaySecret` / `MediaSecret` は dev 既定値を既定で拒否。verify は `--production` + ランダム secret file、Paper は `production: true` + `shared-secret-file` で運用

### Proposal

- `fugu.ai.use` / `fugu.ai.approve` / `fugu.ai.pull` を default op に
- `/fuguai pull` は権限 + `PullGate`（single-flight + cooldown）。auto/manual で gate を共有
- auto-apply を既定 false。`require-dual-approve: true` のときは scheduled/manual とも承認なしに Oracle へ適用しない
- `applyToOracle` で HMAC / expiry / deployment / created / max TTL を再検証
- `ProposalInbox` は `putIfAbsent`（terminal 状態を上書きしない）、500件/24h 上限
- `OracleApplier` は未知 targetId を `NO_QUOTE` で拒否
- `PriceOracleCore.applyLocked` は SAVEPOINT で全 changes を atomic に適用（途中失敗で先行変更も rollback）
- `ProposalVerifier` は created の未来時刻と TTL 上限（2h）を検証
- ProposalBridge は dev secret で起動拒否（`production` なら `allow-dev-secret` でも拒否）。verify だけ `allow-dev-secret: true` + SEVERE 警告
- Worker `/v1/propose` は `X-Fugu-Proposal-Secret` 必須、body 1MB 上限、同時 2 件まで
- stage の `start-worker.bat` は `proposal-secret.txt` + `--secret-file`。dev secret の直書きを削除
- `approver-allowlist`（空なら OP 全員）と `/fuguai prices|list|show` の表示上限を追加

### Discord

- `lookupDiscordUsername` / `DiscordUsernameResolver` / `LinkedChatFormatter` / `MinecraftChatListener` の全境界で snowflake を拒否
- `MinecraftChatListener` は `plainChatLine` を使い、config に snowflake が入っても MC チャットに出さない
- `%fugudiscord_discordid%` は常に mask。full は `expose-discord-id: true` のときだけ
- `/fugudiscord status` / `presence` は mask。`LinkIdentityAdopter` のログも mask
- summary のモデル出力にも redact を適用
- `apply-discordsrv-chat-formats.ps1` で `MinecraftChatToDiscordMessageFormat` の `%displayname%` を削除し、Discord→MC を `%username%` に変更

### 検証

- `:fugu-contracts:test` / `:fugu-media-gateway:test` / `:fugu-media-bridge:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `:fugu-proposal-contract:test` / `:fugu-proposal-bridge:test` / `:fugu-economy-proposal-worker:test` / `:fugu-core-paper:test` / `:fugu-discord-hub:test` 成功
- `distribution/scripts/security-smoke.ps1` **PASS**（42 checks）:
  - 無認証 `/v1/token` 401 / forged grant 401 / **wrong-key grant 401 / expired grant 401** / valid grant 200
  - **control secret 経路 200 / `/v1/token/validate` 無認証 401**
  - upload 1回 200 / replay 401
  - public meta に `sub` なし / `expires` なし / secret 付き meta に owner
  - read-token 無認証 401 / secret 200
  - **grant の sub が body sub より優先 / 別 subject は upload 可能**
  - `/v1/inspect` 無認証 401 / secret 200
  - delete 無認証 401 / secret 200
  - quota 507 / **global quota も 507** / **bogus `/packs/` 30回の後でも valid pack 200** / **secret がログに出ない / `--production --allow-anonymous-token` を拒否** / **grant の使い回し上限 429** / token rate limit 429
- 実公開 Gateway（playit）でも確認:
  - 無認証 `/v1/token` 401
  - control secret（loopback）200
  - grant 付き public `/v1/token` 200 → public `/v1/upload` 200
  - public meta に `sub` なし / trusted meta に owner / DELETE 200
- 検証サーバー: Paper PID 14788、Gateway PID 2636。全 Fugu プラグインロード、`autoApply=false`、`dualApprove=true`、dev secret の SEVERE 警告（verify のみ）
- **2026-10-25 13:10 実クライアント確認**:
  - サーバーログに `media config sent player=9091e7a4-... gateway=http://practically-terrier.tun.ply.gg:58136` を複数回確認（grant v2 配布）
  - `kantatest issued server command: /media complete e4eba6ea-2ce1-4e05-96b7-c8a2d51fdba9`、続けて `/media discord ...`
  - Gateway health: `assets=2, liveBytes=591910`（ユーザーの画像が保存された）
  - ユーザー目視: **サムネイルとクリックプレビューともに OK**
- 新しい Companion jar を `.minecraft/mods/FuguCompanion-0.1.6-S9.jar` に配置（SHA256 `BDBB5E44ED2587B5627A22F15BA341FCC77C92CB1E83C38086F71BFDA948CEA1`）
- 本番、playit、秘密、プレイヤーDBは未変更

### 赤チームレビュー後の追加修正

- P1: プレイヤー別 quota を HTTP でも確認（subject A は 507、subject B は 200）。`/packs/` をストリーム化し、同時 4 + 30/10s に制限。`/media discord` に `discordGate` を接続し、Gateway 側も 10/10s に制限
- P1: `MediaOwnership` / `ForgetFlow` / `MediaVisibility` を純関数化し、complete/forget の判定をテスト
- P2: grant の使い回しを grant あたり 5回/10分に制限（`GRANT_REPLAY`）
- P2: `/media token|session` を `fugu.media.session`（op）に制限。`/v1/token/validate` は control secret 必須
- P2: grant 分岐でも body を 8KB まで drain。grant の `sub` が body の `sub` より優先されることを smoke で確認
- P2: proposal の同一 ID 再投入を拒否（inbox の古い JSON と新しい doc のズレを防止）。`approve` を synchronized 化。`applyToOracle` で承認数と pause を再確認
- P2: `PriceOracleCore.apply` も reset 後の pause 中は `PAUSED`。テスト追加
- P2: `control-base-url` が loopback でない場合はプラグイン起動拒否（`allow-remote-control` 明示時のみ許可）
- P2: proposal secret は production で 16 文字以上・printable ASCII 必須
- P2: Discord→MC の sender も snowflake を `Discord` に置換。`plainLinked`/`formatLinked`/resolver cache も防御
- P2: `apply-discordsrv-chat-formats.ps1` に `-AllowProduction` ガード。stage は本番判定時だけ渡す
- P2: `start-gateway.bat` に `cd /d "%~dp0"`、`--max-subject-bytes`、`-Dsun.net.httpserver.maxReqTime=15`
- P2: Gateway の secret fingerprint ログを削除

### 残し / 別バッチ

- grant の `jti` は one-time ではなく、**grant あたり 8 回/10分**に制限（grant TTL と同枠）。完全 one-time が必要なら grant をアップロードごとに再発行する
- `/v1/token/validate` は control secret 必須に変更（以前は無認証）
- TLS は未導入。control は loopback に閉じたが、upload token / grant は playit の平文経路を通る
- Paper の `AssetRegistry` はメモリのみ。Paper 再起動後は `/media complete` の再登録が必要。Gateway 再起動後の `restored` asset は owner 不明
- worker `/health` は無認証（localhost のみ）
- dual approve の alt 対策は `approver-allowlist` の運用に依存
- B-111（2026-11-01）で `resetToTable("--all")` は BASE_TABLE 72件＋CSVの全カタログを戻すよう修正（B-105 の残り）

