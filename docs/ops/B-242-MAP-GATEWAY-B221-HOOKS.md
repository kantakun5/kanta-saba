# B-242: FuguMapGateway と B-221 インフラ基盤の統合フック仕様

- **作成日**: 2026-12-13（B-242e Wave 5 班 4）
- **親計画書**: `docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md`（§3.4, §3.10, §4 `B-242e`）
- **現行スクリプト**: `distribution/scripts/start-map-gateway.ps1`（単独起動・停止・状態確認）
- **位置づけ**: 本書は将来 `B-221`（`watchdog-prod.ps1` / `prod-preflight-check.ps1` / `VACUUM INTO` バックアップ）が `main` へ統合されたときに追記すべき接続点だけを定義する。`B-221` のスクリプトは現時点ではリポジトリに存在しないため、本書の記載は「未統合でも単独運用できる」ことと「統合時にこの節をそのまま実装できる」ことを両立させる接続仕様である。`B-221` の既存ファイルは本バッチでは変更しない。

---

## 1. 現行（B-221 未統合時）の単独運用

`distribution/scripts/start-map-gateway.ps1` が単独運用の正本である。

| 操作 | コマンド例 |
|---|---|
| 状態確認（検証 slot-2） | `start-map-gateway.ps1 -Action status -Slot slot-2` |
| 起動（検証 slot-2） | `start-map-gateway.ps1 -Action start -Slot slot-2` |
| 停止（検証 slot-2） | `start-map-gateway.ps1 -Action stop -Slot slot-2` |
| 本番起動 | `start-map-gateway.ps1 -Action start -Slot prod -Target "<本番パス>" -AllowProduction -Production` |

基本契約:

- 既定はユーザー範囲実行（管理者昇格・Windows サービス・ファイアウォール変更は一切行わない）。
- `-Slot` は `auto|slot-1|slot-2|slot-3|prod`。省略時は `-Target` からスロットを推定する。`-PublicPort` / `-PaperPort` を指定した場合はスロット値より優先される。
- 本番パス（`26.2 - コピー` 配下）または `-Slot prod` は、その実行で `-AllowProduction` を明示しない限り拒否する（`REFUSAL`、終了コード `2`）。
- 起動は `map-gateway\FuguMapGateway.jar` を対象とし、PID ファイル `map-gateway\fugu-map-gateway.pid`（PID・生成時刻・公開ポート・Paper ポートのみ。秘密は書かない）で管理する。停止は PID ファイルのプロセスが `FuguMapGateway.jar` であることをコマンドラインで確認してからのみ行う。
- 起動成功条件は `GET http://127.0.0.1:<publicPort>/map/health` の `ok=true`（最大 30 秒待機）。`paperConnected=false` の場合は警告のみで、Paper 側の起動待ちとして扱う。
- 標準出力と標準エラーは `map-gateway\fugu-map-gateway.out.log` / `.err.log` へ保存する。
- シークレットの内容は一切出力しない（存在・長さ不足・プレースホルダらしさ・ペア一致の可否だけを報告する）。

本番向けの二重起動ボタンとして `stage-prod-26.2.ps1` は `map-gateway\start-map-gateway.bat` も生成する（3 種の秘密ファイルの存在チェック、`--production true`、公開ポート `8789` / Paper ポート `8790`）。`start-map-gateway.ps1` を常駐運用の正本とし、`.bat` は手動起動用とする。

## 2. ポート分離表（B-221 統合後も不変）

| 環境 | Map Gateway Public (HTTP/WS) | Paper ↔ Gateway Internal RPC | 備考 |
|---|---|---|---|
| 本番 / `slot-1` | `127.0.0.1:8789` | `127.0.0.1:8790` | 本番 `cloudflared` 転送先（`slot-1` と本番は同時起動しない） |
| 検証 `slot-2` | `127.0.0.1:8889` | `127.0.0.1:8890` | `live-test.ps1` / `real-client-test.ps1` AI 第 1 候補 |
| 検証 `slot-3` | `127.0.0.1:8989` | `127.0.0.1:8990` | `live-test.ps1` / `real-client-test.ps1` AI 第 2 候補 |

- Cloudflare Tunnel のリポジトリ内例（`distribution/patchnotes-site/cloudflare/config.yml.example`）は `knt5.com` と `www.knt5.com` の対称 2 エントリで `^/map(/.*)?$` → `http://127.0.0.1:8789` を転送する。実機の `%USERPROFILE%\.cloudflared\config.yml` の書き換えはユーザー明示 OK 時のみ。
- 検証スロットの初期化では `verify-slots-init.ps1` が `plugins\FuguMap\config.yml` の `gateway.internal-port` と（存在すれば）`map-gateway\map-gateway.properties` の `publicPort` / `paperPort` をスロット値へ揃える。
- `B-221` の監視・配備前チェックはこの表を正本として参照し、ポート番号を独自にハードコードしないこと（参照元は本書 §2 と `B-242` §3.4）。

## 3. `watchdog-prod.ps1` への追記仕様（B-221 統合時）

`watchdog-prod.ps1` が統合されたら、既存の監視対象（Paper・メディアゲートウェイ等）と同じ周期・同じログ出力規約で以下を追加する。監視エンドポイントはループバックのみを叩く。

1. **生存確認（毎周期）**: `GET http://127.0.0.1:8789/map/health` をタイムアウト 2 秒で取得し、`ok=true` を正常とする。`paperConnected` は「Paper↔Gateway 内部接続中」を意味し、監視側では参考情報として記録するだけにする（`false` でも Gateway 自体の死活異常にはしない。Paper 側の監視が別途異常を検出する）。
2. **単独スクリプトとの二重管理回避**: 起動・停止は `start-map-gateway.ps1 -Action start|stop -Slot prod -AllowProduction` 経由に統一する。`watchdog-prod.ps1` からは `-Action status` 相当の確認だけを行い、再起動が必要な場合は単独スクリプトの `stop` → `start` を順に呼ぶ（PID ファイルなしにプロセスへ直接シグナルを送らない）。
3. **異常時の扱い**: 連続失敗が既存監視のしきい値（例: 3 周期連続）を超えた場合のみ、既存の通知経路（`discord-webhook.url` 等。秘密はログに出さない）へ「FuguMapGateway health NG（ポート・最終成功時刻のみ）」を通知する。応答本文や秘密ファイルの内容は通知に含めない。
4. **検証スロットでは発動しない**: `watchdog-prod.ps1` は本番専用のため、`slot-2` / `slot-3` の Gateway には適用しない（検証は `live-test.ps1 -Scenario b242-fugu-map` が一時起動・停止する）。

## 4. `prod-preflight-check.ps1` への追記仕様（B-221 統合時）

配備前チェックへ以下を追加する。いずれも「内容を出力せず可否だけを出す」方針とし、失敗時は既存チェックと同じく配備を止める。

1. **配置物の存在**: `map-gateway\FuguMapGateway.jar`、`map-gateway\start-map-gateway.bat`、`map-gateway\map-gateway.secret.example` / `discord-oauth.secret.example` / `cookie-signing.secret.example` の存在（`stage-prod-26.2.ps1 -StageNext` の生成物）。
2. **秘密ファイル 3 種の強度**: `map-gateway\map-gateway.secret` と `map-gateway\discord-oauth.secret` は 16 文字以上・プレースホルダでないもの、`map-gateway\cookie-signing.secret` は 32 文字以上であること。中身・長さ・ハッシュ値は出力しない。
3. **秘密ペア検証**: `map-gateway\map-gateway.secret` と `plugins\FuguMap\map-gateway.secret` の SHA-256 が一致すること（ペア不一致のまま Paper↔Gateway 接続は成立しないため Fail-Closed）。ハッシュ値自体も出力せず「一致 / 不一致」だけを出す。片方のみ存在する場合は欠落側を失敗として報告する。
4. **設定整合**: `plugins\FuguMap\config.yml` の `gateway.internal-port` が `8790`、`gateway.host` がループバックであること。`gateway.deployment-id` と `start-map-gateway.bat` / `start-map-gateway.ps1` が使う `deployment-id` が一致すること（不一致は Paper 接続拒否の原因になるためpreflight で止める）。`map-gateway.properties` が存在する場合は `discordClientId` キーの存在だけを確認し、値は出力しない。
5. **production 禁止事項**: Paper 側・Gateway 側のどちらでも `production=true` かつ開発用モック認証有効は禁止（Gateway は JVM 起動時に例外終了する二重防御）。preflight でも設定テキスト上の両立を検出したら失敗にする。

## 5. バックアップ仕様（`VACUUM INTO` 統合時）

`B-221` の `VACUUM INTO` バックアップへ以下を追加する。SQLite の WAL 前提（`PRAGMA journal_mode=WAL`）のため、コピーではなく `VACUUM INTO` で整合した単一ファイルを作る。

| 対象ファイル | 生成元 | バックアップ先の目安 | 備考 |
|---|---|---|---|
| `plugins\FuguMap\map.db` | Paper 側 SQLite（パーティ・ピン・死亡・運営イベント） | 既存バックアップ先配下に `map\map.db.<日時>` | Paper 停止中または `wal_checkpoint` 後に取得するのが理想。稼働中取得する場合は `VACUUM INTO` の一貫性に委ねる |
| `map-gateway\sessions.db` | Gateway の永続セッション台帳 | 既存バックアップ先配下に `map\map-gateway-sessions.db.<日時>` | セッション失効状態も含め復元される。復元時は Gateway 停止中に差し替える |

- バックアップ取得前に Gateway / Paper のどちらが対象 DB を開いているかは意識せず、`VACUUM INTO` の単一トランザクションに委ねる（WAL ファイル自体の複写は禁止）。
- `map-gateway\cache\`（メッシュキャッシュ、上限 2 GiB）はバックアップ対象外とし、復元時に再生成させる。キャッシュ側の `.secret` 系ファイルや `sessions.db-wal` / `-shm` もコピーしない。
- `B-221` の既存バックアップ手順に「対象パス一覧」がある場合は、上記 2 ファイルをその一覧へ追記する形にし、保持期間・世代数・検証（ハッシュ記録）は既存手順に合わせる。

## 6. 統合時チェックリスト

`B-221` 統合時は担当レーンが以下を確認してから本書へ「統合済み」注記を追記する。

- [ ] `watchdog-prod.ps1` の監視周期へ §3 の health チェックが入り、通知文に秘密・本文が含まれないこと
- [ ] `prod-preflight-check.ps1` へ §4 の 5 項目が入り、失敗時に配備が止まること
- [ ] `VACUUM INTO` のバックアップ一覧へ §5 の 2 DB が入り、実際に復元手順（停止→差替→起動→`/map/health` で `paperConnected=true`）が検証済みであること
- [ ] ポート分離表（§2）が `B-221` 側の記述と一致すること
- [ ] 本番 `cloudflared` 設定への追記はユーザーの明示 OK 後に行い、リポジトリ内例（`config.yml.example`）との差分だけを確認すること

秘密ファイル（`*.secret`、`discord-oauth.secret`、`cookie-signing.secret`、`map-gateway.secret`）の内容は、統合後も画面・ログ・通知・監査記録のいずれへも出力しない。
