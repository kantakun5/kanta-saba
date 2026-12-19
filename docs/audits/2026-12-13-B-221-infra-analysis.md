# B-221 本番インフラ基盤 徹底検証・ギャップ分析＆実装設計メモ

- **作成日**: 2026-12-13
- **担当**: インフラ指揮官（`ses-b221-infra` / `feat/b221-infra-impl`）
- **基準 `main`**: `ffb5b8ee`（全 50 モジュール / `distribution/scripts/` 45 本）
- **精査対象設計書**:
  - [INFRASTRUCTURE-MASTER-PLAN.md](../ops/INFRASTRUCTURE-MASTER-PLAN.md)（`B-221` マスター設計書）
  - [B-221-INFRA-MASTER-PLAN.md](../batches/B-221-INFRA-MASTER-PLAN.md)（`B-221` 親計画書）
  - [2026-12-10-B-221-patrol.md](2026-12-10-B-221-patrol.md) / [B-092-PROD-DEPLOY.md](../batches/B-092-PROD-DEPLOY.md) / [B-219-UNIFIED-RESOURCEPACK-HOST.md](../batches/B-219-UNIFIED-RESOURCEPACK-HOST.md)
  - [S5-5-PROD-GATE.md](../ops/S5-5-PROD-GATE.md) / [MEDIA-GATEWAY-PLAYIT.md](../ops/MEDIA-GATEWAY-PLAYIT.md) / [PARALLEL-SESSIONS.md](../ops/PARALLEL-SESSIONS.md)
  - [2026-12-11-B-222-MASTER-DEFECT-LEDGER.md](2026-12-11-B-222-MASTER-DEFECT-LEDGER.md)（`B-222` 全モジュール監査台帳）
  - 並列進行中 `B-242e` 接続仕様（`B-242-MAP-GATEWAY-B221-HOOKS.md`）

---

## 1. 結論サマリー（設計書 vs 現行実コード・実機環境の突合結果）

`B-221` マスター設計書（2026-12-10 策定）を現行 `main`（2026-12-13、`ffb5b8ee`）の実コード・実スクリプト・実機ディスク環境と 1 項目ずつ裏取り検証した結果、**そのまま設計書の文面どおりに実装すると本番障害・データ欠落・全面 401 認証停止・`C:` ドライブ枯渇を引き起こす重大ギャップ 10 件（`G-01`〜`G-10`）** を特定した。

実装着手前にこれらをすべて設計・計画書レベルで塞ぎ、検証スロット（`slot-2` / `slot-3`）での破壊系・異常系を含む反復実機テストで証明する。

---

## 2. 実コード・実機計測で判明した 10 大ギャップと是正設計

### G-01 `[P0 / 実機容量危機]` `C:` ドライブ残り `19.94 GB` とクラウド同期フォルダの `C:` 圧迫リスク

- **実機計測値（`Win32_LogicalDisk`）**:
  | ドライブ | 種別 / FS | 総容量 | 空き容量 | 判定 |
  |---|---|---:|---:|---|
  | `C:` | 内蔵 NTFS（OS・検証スロット・`OneDrive`・Gradle ビルド一時領域） | 347.79 GB | **19.94 GB** | **危険（既に §7.3 `WARN < 20GB` 到達）** |
  | `D:` | 内蔵 NTFS | 952.84 GB | **37.18 GB** | 余裕小（フル世代保持には狭い） |
  | `E:` | 内蔵 NTFS | 447.12 GB | **206.19 GB** | 良好 |
  | `F:` | 内蔵 NTFS | 111.68 GB | **111.58 GB** | 良好（ほぼ空） |
  | `G:` | 内蔵 NTFS | 931.51 GB | **741.67 GB** | **最適（最大空き容量）** |
  | `H:` | リムーバブル FAT32 (`ESD-USB`) | 14.42 GB | 7.68 GB | 除外（4GB 単一ファイル制限・USB インストーラ） |
- **問題点**:
  1. 設計書 §3.2 の推奨例 `D:\fugu-backups\prod\`（空き 37GB）およびフォールバック `%LOCALAPPDATA%\fugu-backups\prod\`（`C:` 空き 19.94GB）のまま日次フル退避や ZIP 一時圧縮を行うと、`C:` が枯渇して Paper ワールド保存失敗・SQLite 破損を招く。
  2. `%USERPROFILE%\Google Drive` は実機に存在せず、`%USERPROFILE%\OneDrive` は存在するが **`C:\Users\12100f\OneDrive` 配下のためコピー時に `C:` 空き容量を直接消費する**（日次フル 10GB を置くと `C:` 残り 9GB となり `CRITICAL` 割れする）。
- **是正設計**:
  - ローカル一次退避先および **ZIP 圧縮の一時作業ディレクトリ（staging temp）も必ず別物理ドライブ（第 1 候補 `G:\fugu-backups\`、第 2 候補 `E:\fugu-backups\`）上に配置**し、`C:` への一時書込をゼロにする。
  - クラウド同期先が `C:` ドライブ上（`OneDrive` 等）にある場合は、①空き容量プリチェック（コピー後予測空き < 15GB ならフル ZIP 同期を拒否し軽量ホット DB＋設定スナップショットのみ同期）、または ②別ドライブ上のクラウド同期フォルダを指定可能とする安全弁を必須化する。

### G-02 `[P0 / 増設ドリフト]` 保護対象 SQLite・永続資産の増加（7 種 → 現行 `main` 10 種＋進行中 2 種＋外部資産）

- **事実（`jdbc:sqlite:` 全モジュール実コード走査）**:
  - 設計書 §3.1 / §7.2 の「Fugu SQLite 7 種」（`fugu-core.db`, `identity-registry.sqlite`, `market.db`, `auction-house.db`, `lounge.db`, `fishing.db`, `casino.db`）に加え、12-10〜12-13 の機能統合で以下が追加されている：
    1. `plugins/FuguCooking/cooking.db`（`CookingDatabase.java:37`、`main` 統合済み：料理ランク・図鑑・AI 料理レシピ・設置宴会）
    2. `plugins/FuguMap/map.db`（`MapDatabase.java:141`、`main` 統合済み：パーティ・ピン・3 状態死亡マーカー・イベント）
    3. `map-gateway/sessions.db`（`SessionStore.java:67`、`main` 統合済み：**`plugins/` 外の `map-gateway/` 配下**にある OAuth セッション・失効台帳）
    4. 並列進行中 Wave 2: `plugins/FuguBlocks/*.db`（`B-233b`）および `plugins/FuguTv/*.db`（`B-234b`）
    5. 周辺・サードパーティ資産:
       - **`media-gateway` の `--blocks-root`**（`MediaGatewayMain.java:656`、`B-233a` で `main` 統合済み：AI 生成カスタムブロックの PNG アセットストア）
       - **`plugins/BetterModel/`**（9 商人＋5 ハントボスの `.bbmodel` と `BetterModel` JAR。`stage-prod-26.2.ps1` や `artifacts.lock.json` で配布されずサーバー現地配置のみのため、退避漏れすると SSD 故障時に 3D モデルが失われる）
       - `fugu-controller` / `fugu-audit-sink` は現在 `src/main` で独立 `.db` を開いておらず、`FuguCore` は `fugu-core.db` 単一であることを実コードで確認済み。
- **是正設計**:
  - 固定 7 種のハードコードを廃止し、`<Target>/plugins/**/*.{db,sqlite}`（`*.mv.db` と `map-gateway/cache/**` を除く SQLite ヘッダ `SQLite format 3\0` 判定）＋ `<Target>/map-gateway/*.{db,sqlite}` を**自動検出**して全件 `VACUUM INTO`＋`PRAGMA integrity_check`＋`PRAGMA user_version` 記録＋`wal_checkpoint(TRUNCATE)` の対象とする。
  - コールド退避には `plugins/BetterModel/`（大容量一時キャッシュ除く `models/`・設定・JAR）および `media-gateway` の `blocks` 永続ディレクトリも自動包含する。

### G-03 `[P0 / 全面 401 停止トラップ]` `--deployment-id` 動的化における `desired-state.json`（64 桁 hex）と各 `config.yml` の不一致

- **実コード事実**:
  - `FuguCorePlugin.java:212-219`: `controller/desired-state.json` が存在する場合（`stage-prod-26.2.ps1:561` が毎回生成）、`FuguCore` は `FuguCore/config.yml` の `deployment-id`（`"deploy-s3-paper-26.2-87"`）を**無視**し、`desired-state.json` の **64 桁 hex BOM ハッシュ**（`compute-deployment-id.ps1` 算出）を採用する。
  - 一方、`FuguMediaBridge/config.yml`、`FuguProposalBridge/config.yml`、`FuguJukebox/config.yml`（`media.deployment-id`）、`FuguMap/config.yml`（`gateway.deployment-id: dev`）は初回 Paper 起動までファイル自体が存在しないか、既存値（`"deploy-s3-paper-26.2-87"` / `"dev"`）が保持される。
  - 設計書 §5.2 #3 の記載どおり `start-gateway.bat` / `start-worker.bat` の `--deployment-id` だけを動的化（または `FuguCore/config.yml` を参照）すると、BOM 更新時に `Gateway/Worker` と `Bridge/Jukebox/Map` の `deployment-id` が食い違い、**画像・絵文字・Jukebox 音声・AI 価格提案・Web マップ内部 RPC がすべて `401 Unauthorized` / `foreign deploymentId` で全面停止する**。
- **是正設計**:
  - 単一正本を `controller/desired-state.json` の `deploymentId`（64 桁 hex）に統一する。
  - `stage-prod-26.2.ps1` 実行時に対象プラグイン（`FuguCore`, `FuguMediaBridge`, `FuguProposalBridge`, `FuguJukebox`, `FuguMap`）の `config.yml` が未存在なら JAR 既定リソースから先行シードしたうえで、他設定値を一切壊さず該当 `deployment-id` 行のみを `start-gateway.bat` / `start-worker.bat` / `start-map-gateway.bat` と同一の 64 桁 hex へ原子的同期する。
  - `rollback-26.2.ps1` 実行時も、ロールバック先の `bakDepId` へ各 `config.yml` と `start-*.bat` を再同期して不整合ゼロを保証する。

### G-04 `[P0 / Windows ロック半壊配備]` 周辺 JVM 稼働中の `stage` 途中クラッシュとロールバック対象漏れ

- **実コード事実**:
  - `stage-prod-26.2.ps1` の `Assert-TargetServerStopped`（L158-174）は `session.lock` と Paper `server-port` しか確認しておらず、`fugu-core.db` ロック（`rollback-26.2.ps1:95` にはある）および周辺 JVM（`FuguMediaGateway.jar` `:8787`、`FuguEconomyProposalWorker.jar` `:8788`、`FuguMapGateway.jar` `:8789/:8790`）のポート待受・JAR ファイルロックを一切確認していない。
  - Windows NTFS では JVM 稼働中に JAR 上書きが `IOException` で失敗するため、Paper だけ止めて `MediaGateway` 稼働中に `stage-prod-26.2.ps1` を実行すると、`plugins/Fugu*.jar` 書き換え完了後に L1021 `FuguMediaGateway.jar` コピーでクラッシュし、**本番環境が新旧 JAR 混在で半壊する**。
  - また `Backup-TargetRuntime`（L203-225）と `rollback-26.2.ps1`（`Test-AllowedRollbackRelPath` L117-123）が `plugins/Fugu*.jar` のみ対象で、`media-gateway/FuguMediaGateway.jar`・`ai-worker/FuguEconomyProposalWorker.jar`・`map-gateway/FuguMapGateway.jar`・`resourcepacks/FuguUnifiedPack.zip` を退避・復元できない。
- **是正設計**:
  - `stage-prod-26.2.ps1` と `rollback-26.2.ps1` の停止検査を共通強化し、対象ディレクトリ配下の全上書き対象 JAR（`paper.jar`, `plugins/Fugu*.jar`, `media-gateway/FuguMediaGateway.jar`, `ai-worker/FuguEconomyProposalWorker.jar`, `map-gateway/FuguMapGateway.jar`）の書き込み排他ロック（`Test-LockHeld`）と `fugu-core.db` ロックを **1 ファイルも書き換える前に一括事前検査（Fail-Closed）** する。
  - `Backup-TargetRuntime` と `rollback-26.2.ps1` の許可リストに周辺 3 JVM JAR・`start-*.bat`・`resourcepacks/FuguUnifiedPack.zip`（＋`media-gateway/packs/FuguUnifiedPack.zip`）を追加する。

### G-05 `[P0 / 外部パック配信]` `HuntModelPack.java` の `port: 0` 罠とリソースパックパイプライン整合

- **実コード事実**:
  - `HuntModelPack.java:56`: `int port = Math.max(1, plugin.getConfig().getInt("hunt.model-pack-port", 8166));` となっており、設計書 §4.2 のとおり `hunt.model-pack-port: 0` を設定すると特権ポート `1` を bind しようとして `IOException` → L71 `return;` で早期脱出し、**`PlayerJoinEvent` も `reloadZip()` も動かず外部配信が完全停止する**。
  - `build-client-installer.ps1:159`: 旧 `build-gacha-resourcepack.ps1` 呼び出しのまま残存（`build-unified-resourcepack.ps1` 未追従）。
  - `build-unified-resourcepack.ps1:103-109`: 必須エントリ検証に新設済み `fugu_cooking`（や `fugu_tv`）の検証が含まれておらず、また `stage-prod-26.2.ps1:1005-1019` が `media-gateway/packs/` に旧個別 `FuguLounge3D.zip` / `FuguPotions3D.zip` もコピーし続けている。
- **是正設計**:
  - `HuntModelPack.java` で `hunt.model-pack-gateway-path`（相対パス時は `plugin.getServer().getWorldContainer()` 基準で正規化）と `hunt.model-pack-public-base-url` をサポートし、`port <= 0` かつ外部 URL＋ミラーパス有効時は内蔵 `HttpServer` を起動せず `reloadZip()` 時の原子ミラー（一時ファイル＋`ATOMIC_MOVE`）と `addResourcePack` 送信を正常稼働させる（未設定時は従来 `8166` `/nikillum.zip` 完全互換）。
  - Jukebox HTTPS 分離（`/v1/jukebox/(audio|cover)/`）について、リポジトリ全体の `/v1/jukebox` 呼び出し箇所を全件 grep 検証し、`JukeboxMediaHandler.java:46-52` および `Companion` 側の全呼び出しが `/v1/jukebox/audio/{hash}` と `/v1/jukebox/cover/{hash}` の 2 種のみであることを裏取り確認済み（パス限定遮断で機能欠損ゼロ）。

### G-06 `[P1 / 秘密漏洩防止]` `.gitignore` 未保護ファイル実測検出とシークレット検査対象の拡張（6 種 → 11 種）

- **`git check-ignore` 実測で判明した未無視（NOT IGNORED）ファイル**:
  1. `discordsrv.secrets.ps1`（ルート直下：`discordsrv.secrets.example.ps1:1` が案内するコピー先だが `.gitignore:40` の `secrets/` にマッチせず未保護！）
  2. `**/sarashina-api-key.txt`（`fugu-villager-bridge` と `fugu-cooking` が参照するが未保護！）
  3. `**/proposal-secret.txt`（設計書 §8.3 記載）
  4. `**/discord-bot-token.txt`（設計書 §8.3 記載）
  5. `**/*.sqlite`, `**/*.sqlite-wal`, `**/*.sqlite-shm`, `**/*.mv.db`（`identity-registry.sqlite` や `AxMinions/data.mv.db` が `.gitignore:51` の `*.db` にマッチせず未保護！）
- **追加された本番シークレット（`prod-preflight-check.ps1` 統合必須）**:
  - 設計書 §8.1 の 6 種＋`daily-challenge-secret` に加え、⑦ `sarashina-api-key.txt`（商人 AI / 料理 AI 有効時）、⑧ `fugu-cooking` `visual-ai.api-key-file`（設定時）、⑨ `map-gateway/map-gateway.secret` ⇔ `plugins/FuguMap/map-gateway.secret`（16 文字以上・SHA-256 ペア一致、`B-242` フック §4）、⑩ `map-gateway/discord-oauth.secret`（16 文字以上）＆ `map-gateway/cookie-signing.secret`（**32 文字以上**）、⑪ `fugu-blockgen-worker` `--secret-file`（稼働時）を網羅する。
  - クラウド同期バックアップの `<REDACTED>` マスク対象キーも、`shared-secret` / `daily-challenge-secret` / `gateway-shared-secret` / `DiscordSRV BotToken` に加え、`rcon.password`（`server.properties`）と `webhook` URL 系を汎用パターン＋明示キーの二重フィルタでマスクする。

### G-07 `[P1 / 監視誤爆防止]` Watchdog のローカルオリジン監視漏れによる `cloudflared` 誤爆サーキットブレーカー問題

- **論理欠陥の発見**:
  - 設計書 §6.2 #5 は `cloudflared` の異常判定に `https://knt5.com/` の疎通失敗を使っているが、`knt5.com` のオリジンである **`patchnotes-site` ローカル HTTP サーバー（`127.0.0.1:8780`、クライアント `latest.json`・インストーラ配布元）が監視対象に入っていない**。
  - `:8780` が停止すると Cloudflare が `502` を返し、Watchdog が正常な `cloudflared` を 4 回再起動して `CIRCUIT_OPEN` に追い込み、`jukebox.knt5.com` や `knt5.com/map` まで全断させる。
- **是正設計**:
  - Watchdog の監視対象に **`patchnotes-site`（`127.0.0.1:8780`）** と **`FuguMapGateway`（`127.0.0.1:8789/map/health`、`start-map-gateway.ps1` 連携、`B-242` フック §3 準拠）** を追加（有効フラグ駆動で拡張可能）。
  - `cloudflared` の外部 URL プローブ異常は **「ローカルオリジン（`:8780` / `:8787` / `:8789`）が正常応答しているにもかかわらず外部 HTTPS が `502/503/530`/タイムアウトした場合」または「`cloudflared` プロセス消失時」のみ** トンネル異常と判定し、原因切り分けミスによる巻き添え再起動を防止する。
  - また `stage-prod-26.2.ps1` が生成する `start.bat` / `start.ps1`（L1144, L1149）が、①一時 worktree の `$Root` パスを埋め込む問題（worktree 片付け後にリンク切れ）、②本番の JVM ヒープ設定を毎回 `-Xms1G -Xmx2G` で上書きする問題を修正する（本番既存 `start.bat` 保持または環境変数/`jvm.args` 分離）。

### G-08 `[P1 / 決定論的 DB 操作]` Windows 非 ASCII パス（`26.2 - コピー`）と稼働中 `SQLITE_BUSY` に耐える SQLite 実行基盤

- **実機確認事実**:
  - 実機 PATH 上の `sqlite3.exe`（`3.50.6` 32-bit）は Android SDK `platform-tools` 由来であり、環境依存かつ Windows 非 ASCII パスエスケープや `busy_timeout` 未設定時の `SQLITE_BUSY` 即時失敗リスクがある。
  - 一方、本環境には `C:\fugu-work\tools\jdk-25` と Node.js 標準 `node:sqlite`（`controller-set-desired.ps1:61` で稼働実績あり）が常設されている。
- **是正設計**:
  - 外部 `sqlite3.exe` 非依存で、常設ランタイム（`node:sqlite` または JDK `sqlite-jdbc`）を用いた共通 SQLite ユーティリティを構築し、必ず **`PRAGMA busy_timeout = 15000;`** を設定したうえで `VACUUM INTO`・出力先 `PRAGMA integrity_check`・`PRAGMA user_version` 取得・`PRAGMA wal_checkpoint(TRUNCATE)` を実行する（日本語パス・スペース含有パスでの単体/実機テストを必須化）。

### G-09 `[運用整合]` 権限方針の文書間統一と本番・`pins.json` 明示 OK ゲートの厳格分離

- `B-221-INFRA-MASTER-PLAN.md`（L23, L32, L45, L48）に 12-10 時点の「UAC 絶対禁止」表記が残っているため、`AGENTS.md` および `INFRASTRUCTURE-MASTER-PLAN.md`（12-13 改定：標準ユーザー権限優先＋事前確認付き管理者タスク/サービス登録も選択可）と整合させる。
- `AGENTS.md` 安全ルールに従い、`distribution/client-installer/pins.json`（および本番ディレクトリ `Desktop\26.2 - コピー`、実機 `%USERPROFILE%\.cloudflared\config.yml`）の更新は**この会話でのユーザー明示 OK を確認した後にのみ**実行する。

### G-10 `[並列調整]` 稼働中 11 レーンとのモジュール・ファイル衝突マトリクス

| 稼働中レーン | 状態 | 対象モジュール / 変更中インフラファイル | `B-221` との競合有無と回避策 |
|---|---|---|---|
| `ses-b242e-map-chat-dist` | パトロール済・統合直前 | `distribution/scripts/{stage-prod-26.2.ps1, verify-slots-init.ps1, live-test.ps1, real-client-test.ps1}`, `cloudflare/config.yml.example`, `start-map-gateway.ps1`, `B-242-MAP-GATEWAY-B221-HOOKS.md` | **直接競合あり（`distribution`）**。`B-242e` の `main` マージ完了を待つかユーザー確認後に `stage-prod-26.2.ps1` を触り、`B-242-MAP-GATEWAY-B221-HOOKS.md` の接続仕様を `B-221a/d/e` に最初からネイティブ統合する！ |
| `ses-b235-lounge-lifegame` | `slot-3` 検証中 | `distribution/scripts/real-client-test.ps1`, `fugu-lounge`, `fugu-companion-*` | `real-client-test.ps1` は `B-221` で編集不要（ファイル非重複）。モジュール `distribution` 登録のみ事前確認。 |
| `ses-b209-ashvald-v2` | 稼働中 | `fugu-rpg`（`Ashvald*`, `HuntBossKit`, `HuntListener`, `HuntService`） | `HuntModelPack.java` / `config.yml` とは**ファイル非重複**だが、モジュール `fugu-rpg` が重複するためユーザー事前確認または先行/後続調整を行う。 |
| `ses-b247-mocap-player-pilot` | 計画書のみ | `docs/batches/B-247-...`（`distribution` 未編集） | ファイル競合なし（モジュール名のみ重複）。 |
| —（未占有） | **空き** | `fugu-proposal-bridge`, `.gitignore`, 新規スクリプト群（`backup-prod-26.2.ps1`, `restore-prod-26.2.ps1`, `watchdog-prod.ps1`, `prod-preflight-check.ps1`, `maintenance-prod.ps1`, `register-user-tasks.ps1`） | **競合ゼロで即時設計・実装可能**。 |

---

## 3. ミスを極小化する段階実行＆多重検証アーキテクチャ（提案構成）

一度に全スクリプトを混ぜて実装するのではなく、**ファイル非重複のサブバッチ**に切って爆速実装係（`opencode/muse-ember-1.1-free#max`）へ並列委譲し、各サブバッチごとに **①自動テスト（異常系・破損系・ロック競合・非 ASCII パス含む）→ ②独立パトロール（`agy gemini-4-neon-xhigh` モジュール分割並列）→ ③検証スロット（`slot-2`）での実機 2 回連続 PASS** を積み上げる。

| Wave | サブバッチ | 実装範囲（すべて G-01〜G-09 反映済） | 多重検証ゲート |
|---|---|---|---|
| **Wave 1** | **B-221a**（バックアップ＆リストア基盤） | `backup-prod-26.2.ps1` / `restore-prod-26.2.ps1` / SQLite 共通ヘルパー＋自動テストスイート（全 SQLite 自動検出・`busy_timeout=15000` `VACUUM INTO`・`integrity_check`・`user_version` 互換拒否・別ドライブ temp/保存・インライン秘密 `<REDACTED>` マスク・クラウド `.tmp`→原子リネーム＋SHA-256 再検証・`B-242` `map.db`/`sessions.db` 対応） | 自動異常系テスト（破損 DB 拒否・スキーマ逆行拒否・秘密非露出・日本語パス）＋ `slot-2` 実機コールド＆ホット退避→隔離復元→Paper 起動確認 **2 回連続 PASS** ＋ 独立パトロール |
| **Wave 1** | **B-221e**（シークレット外部化＆起動前チェッカー） | `.gitignore` 穴完全封鎖（`discordsrv.secrets.ps1`, `sarashina-api-key.txt`, `proposal-secret.txt`, `discord-bot-token.txt`, `*.sqlite*`, `*.mv.db`）、`fugu-proposal-bridge` `shared-secret-file` 実装＆単体テスト、`prod-preflight-check.ps1`（全 11 種秘密＋`B-242` ペア検証＋本番設定 Fail-Closed＋値出力ゼロ保証） | `:fugu-proposal-bridge:test --rerun-tasks` PASS ＋ `git check-ignore` 全件 PASS ＋ チェッカー異常注入テスト（欠損・dev 値・不一致・`online-mode=false` 拒否・秘密非露出検査）＋ `security-smoke.ps1` PASS ＋ 独立パトロール |
| **Wave 2** | **B-221b**（外部パック配信＆Jukebox HTTPS テンプレート） | `fugu-rpg` `HuntModelPack.java`（`port <= 0` 対応・`worldContainer` 基準 `gateway-pack-path` 原子ミラー・フォールバック互換）＋単体テスト、`cloudflare/config.yml.example` の `jukebox.knt5.com` `^/v1/jukebox/(audio|cover)/` 限定ルート＆運用手順更新 | `:fugu-rpg:test --rerun-tasks` PASS ＋ `slot-2` 実機で `BetterModel/build.zip` ミラー生成＆SHA-1 配信 2 回連続 PASS ＋ 独立パトロール |
| **Wave 2** | **B-221c**（配備・ロールバック安全化＆配布同期） | `stage-prod-26.2.ps1` & `rollback-26.2.ps1`（`-AllowProduction` 必須化・周辺全 JVM JAR 事前ロック検査・周辺 JAR ロールバック対応・本番 `online-mode=true` 強制・`desired-state.json` 64 桁 hex `deployment-id` 全 `config.yml`/`start-*.bat` 一括同期・本番 `start.bat` 保護）、`build-client-installer.ps1` B-219 追従、（明示 OK 時）`pins.json` / `0.1.6-S9` 再生成 | `test-stage-epoch-rollback.mjs` 拡張 PASS（本番パス拒否・稼働中 Gateway ロック事前拒否・`deployment-id` 全一致・ロールバック往復）＋ `build-client-installer.ps1` 完走 SHA-256 検証 ＋ `slot-2` ライブテスト 2 回連続 PASS ＋ 独立パトロール |
| **Wave 3** | **B-221d + B-221f**（常駐 Watchdog＆保守・WAL/容量管理） | `watchdog-prod.ps1`（Paper / MediaGateway / ProposalWorker / MapGateway / PatchnotesSite `:8780` / playit / cloudflared のオリジン分離監視、指数バックオフ、4 回/10 分サーキットブレーカー、メンテナンス抑止、Discord Webhook 通知）、`register-user-tasks.ps1`（ユーザー権限／管理者タスク選択対応）、`maintenance-prod.ps1`（ログ・`stage-*` ローテーション、全 SQLite `wal_checkpoint(TRUNCATE)`、空き容量閾値アラート） | 検証環境での擬似プロセス停止→自動復旧→フラッピング `CIRCUIT_OPEN` 停止テスト PASS ＋ WAL 切り詰め・ローテーション実走テスト PASS ＋ 月次復元訓練リハーサル（15 分以内実証）＋ 独立パトロール |

---

### G-11 `[P0 / スキーマ逆行検知漏れ＆WAL復元破損]` SQLite スキーマ管理 4 方式混在と復元時残留 `-wal`/`-shm` 汚染

- **実コード事実**:
  - 設計書 §3.3 は `PRAGMA user_version` のみでスキーマ進行を検知する前提だったが、実 Java コードを全件調査した結果、**最重要の `fugu-core.db`（`MigrationRunner.java:59-70` → `schema_history` V1〜V14）と `map.db`（`MapDatabase.java:174` → `schema_meta`）は `PRAGMA user_version` が常に `0` のまま**であり、`cooking.db`（`CookingDatabase.java:737`）は `user_version=0` のまま `ALTER TABLE ADD COLUMN` で列追加していることが判明した（`PRAGMA user_version` を使うのは `market.db`, `auction-house.db`, `lounge.db`, `fishing.db` のみ）。
  - `PRAGMA user_version` だけを見ると `fugu-core.db` が V15 へ移行した後でも `0 == 0` と誤判定して旧 JAR へロールバックしてしまい、起動時に `IllegalStateException("unknown schema version: 15")` でクラッシュする。
  - また復元時にターゲット側の古い `*-wal` / `*-shm` を残したまま `VACUUM INTO` スナップショットで `.db` 本体だけを上書きすると、次回 open 時に古い WAL フレームが再生されて DB が即座に破損する。
- **是正設計**:
  - `distribution/scripts/lib/sqlite-ops.mjs`（Node.js `v24.19.0` 標準 `node:sqlite`・日本語 `コピー` パス実機動作検証済み）にて、`effectiveVersion = max(PRAGMA user_version, schema_history.MAX(version), schema_meta.version)` **および** 全テーブルのカラム集合指紋（`tableColumns`）を採取し、どちらかがバックアップ時点より進んでいれば JAR 単独ロールバックを Fail-Closed 拒否する。
  - `restore-prod-26.2.ps1` は既存 DB を `quarantine/<timestamp>/` へ退避する際、対象パスの残留 `*-wal` / `*-shm`（H2 は `*.trace.db` / `*.lock.db`）を確実に除去してから復元ファイルを原子配置する。

---

## 4. Rev3 追補（2026-12-13 最終監査差し戻し 19 件反映・単一規範への統合記録）

> **注意（旧 Rev2 メモの上書き）**: 本ファイル §1〜§3 は初回突合（`ffb5b8ee` 時点）の履歴メモである。最終監査（`B-221-IMPL-INFRA-FOUNDATION-RECHECK.md` / `INFRASTRUCTURE-MASTER-PLAN-B221-IMPL-RECHECK.md`）の P0 5 件・P1 12 件・P2 2 件を受け、`main` `c024fc8ccf3d1968b148c3df4c183308b4d2d32e` へ再基準のうえ以下を **Rev3 単一正本** へ上書き確定した：

1. **永続資産明示レジストリ＆未決済突合（P0-1）**: 拡張子走査のみを廃止し、`FuguMinionBridge/{owners.txt,pending/*.txt}`・`FuguCooking/cooking-durability-journal.jsonl`・`FuguLounge/lounge.db` V3（`lounge_wager_legs`/`lounge_claims`）・`media-gateway/media-assets/consumed-jti.tsv` 等を含む全 50 モジュール永続資産を `asset-registry.json` へ明示登録。復元後の未決済突合を必須化。
2. **復旧点分類＆停止連続証明（P0-2）**: 全体復元適格は前後 2 回の OS レベル停止証明を満たす `COMPLETE_COLD` のみ（`MAINTENANCE` は停止証明でない、`HOT_DIAGNOSTIC` / `PARTIAL_SCOPED` は全体復元禁止、自動 `/stop` なし）。
3. **合成限定＆クラウド持出し既定 `disabled`（P0-3）**: 全検証・復元訓練は合成データ限定。旧 Rev2 の `cloudSyncMode: "hot-only"`（生 SQLite 同期）と否定リストマスク案を撤回し、別途データ分類・暗号化/鍵管理の合意成立まで **`cloudSyncMode: "disabled"`（生データすべてローカル限定）** へ変更。
4. **世代原子性・変更全集合・最高 `controlEpoch` 外部保全（P0-4, P1-2）**: 永続保守ロック（`maintenance.lock.json`）・`change-set.json`（`created` 削除差分含む）・`generationId`・ターゲット外 `epoch-hwm.json` を導入。
5. **Jukebox 物理リスナー分離（P0-5）**: `fugu-media-gateway` に `--jukebox-port`（テンプレート `:8786`）を追加して playit `:8787` の `/v1/jukebox/*` を `404` 物理遮断。外部 Jukebox 音声は経路分離証拠と別承認が揃うまで既定 OFF。
6. **DB 別名前空間＋完全 DDL スキーマ互換（P1-1）**: 旧 G-11 の単純 `max()` 合算を撤回し、`fugu_fishing` KV `schema_meta`・`fugu_map` `version` 列・`fugu_lounge` V3 等を DB 別名前空間＋完全構造 DDL 指紋で管理。
7. **承認・検証・監視の厳格分離（P1-3〜P1-12）**: `B-242e` 未統合かつ `MapGateway`/`BlockGen` ポート `8789` 衝突未合意のため起動対象外、`prod-preflight-check.ps1` の純粋 Read-Only 化（`icacls` 排除）、`auto`/`slot-1` フォールバック廃止、インストーラ 3 ゲート分離（`G2A` 隔離生成／`G2B` 新規明示 OK で `pins.json` 等 5 種／`G2C` 外部公開分離）、`JukeboxMediaHandler` `/v1/jukebox/audio/_probe`=`400`・64 桁 0=`401 NO_TOKEN` 契約整合、WAL 返値 3 列検証＆稼働中非強制。

## 5. Rev4.5 追補（2026-12-13 Rev3.1 最終監査＆独立パトロール全件反映・実コード裏取り訂正）

Rev3.1 最終監査（`B-221-IMPL-INFRA-FOUNDATION-REV3.1-RECHECK.md` / `INFRASTRUCTURE-MASTER-PLAN-B221-IMPL-REV3.1-RECHECK.md`）および Rev4〜Rev4.4 独立パトロール 3 並列・単独深掘り探索を受け、以下を実コード裏取りのうえ **Rev4.5 単一正本** へ反映・訂正した：
1. `FuguCooking/cooking-durability-journal.jsonl` は JSONL ではなく UTF-8 タブ区切り 8 種レコード（`DurabilityJournal.java:31-60,401-468,470-524`, `CookingDatabase.java:660-666,715,2997-3015`）であり、起動時空コンパクション 0B を DB 未完了 0 件突合時のみ条件付き正当許容とし、`DELIVERY_PROG`（live DB 行または journal-only fallback）・`HIGH_WATER` 割当不変条件を含む 5 正規状態を区別突合する。
2. `plugins/FuguCore/evidence/last-claim.json`（`ClaimEvidenceWriter.java:13-54`）は `excluded-documented` 専用分類へ統一し台帳代用禁止。`AssetStore.java:198-205,214-267` の初回消費前不在・期限掃除後 0B `consumed-jti.tsv` を `REQUIRED_IF_PRESENT_OR_GLOB`＋`allowEmptyWhenValid: true` として分離。
3. `MediaGatewayMain` は `--production` 有無によらず既定でメイン `:8787` `/v1/jukebox`・`/v1/jukebox/*` を常時 `404 JUKEBOX_PATH_ISOLATED` 物理遮断とし、CLI 層（10 行決定表・`jukeboxPortProvided`・`FUGU_REQUIRE_PRODUCTION=="1"`）とプログラム層（`ServerConfig` 述語・互換コンストラクタ/`with*`・`RunningServer` API・複合ヘルパー `.withSplitJukebox`/`.withLegacySharedJukeboxForTestOnly`）の明確分離・`/health` `jukebox`/`jukeboxMode` 値・既存 3 テスト必須更新・`b165-jukebox-sync` の `STANDALONE` 限定を確定。
4. `build-client-installer.ps1` から旧 `build-gacha-resourcepack.ps1` 呼出しを廃止（`build-unified-resourcepack.ps1` にも `-OutDir` を追加）し、`-OutputBaseDir` で全出力・ZIP 同梱元・`-SkipDownload` 時 repo payload 読取専用基線・隔離合成 `latest.json` まで完全隔離、バイパス無しで新版 `-InstallerVersion` 候補生成 vs 同版異物 3 ファイル無条件拒否へ統一、公開/成果物 4 ツリー差分 `0` を無変更主証拠化。また W3-F から G0 凍結原本 `INFRASTRUCTURE-MASTER-PLAN.md` への書込を撤去し、訓練実測を独立証跡 `2026-12-13-B-221-restore-drill-log.md` へ分離した。
5. 構造上インライン必須キー（`daily-challenge-secret`, `BotToken`, `rcon.password`）のキー単位マスク保存（`__RESUPPLY_REQUIRED__`）＋`preflight` 残存明示拒否（`UNRESUPPLIED_PLACEHOLDER`）＋復元時単一正本 `secret-resupply.ps1`（`<SupplyDir>/files/`＋`<SupplyDir>/inline-secrets.json`）・`.gitignore` 14 パターン＋末尾 `!*.example` 新規追加、`HuntModelPack` 失敗時メモリ消去＆既存ミラー削除（`404` 化）・Soundboard 内蔵 HTTP (`8167`) 比較 3 者 SHA 一致、**生成 4 起動口（`start.bat`/`start.ps1`/`media-gateway/start-gateway.bat`/`ai-worker/start-worker.bat`）**・事前排他（`FUGU_OP_LOCK_TOKEN`）＋停止確認→Step 0〜4 統一順（**restore 時 Step 0 への検証済み archive 側 epoch 源合算＋`FRESH_INIT` 宛先初回 restore の HWM `CreateNew` floor 特例**・Step 1 `Set-FuguMaintenanceDesiredState`・Step 3 `proof-history/` 保管＆`lastProofSha256` 連鎖）・全書込ハーネス排他統合（`verify-slots-init.ps1` の robocopy `/XD .fugu-infra` 除外による宛先 `MANAGED` 保護含む）、Watchdog 所有 3 点一致 adopt、`Temp\fugu-build` worktree 逆算掃除を確定した。

最新の単一規範（同時更新・競合ゼロ・G0 凍結対象）:
- 実装計画書（Rev4.5）: [B-221-IMPL-INFRA-FOUNDATION.md](../batches/B-221-IMPL-INFRA-FOUNDATION.md)
- 親マスター設計書（Rev4.5）: [INFRASTRUCTURE-MASTER-PLAN.md](../ops/INFRASTRUCTURE-MASTER-PLAN.md)

### Rev5 改訂（2026-12-14・基準 `main` `8f756b6ddd9fa69cb69b860b9e4efb4e591ee41a`）

- `main` `8f756b6d` への追従（`B-242e`/`B-242f`/`B-249a` 統合反映：スクリプト 46 本・生成起動口 5 本・`start-map-gateway.ps1` 排他参加・Map DB 2 種＆秘密 4 ファイル棚卸し・Map 自動起動は引き続き対象外）。
- Dot 独立再監査（受付 ID `f9c9efb4240719a81dbd9cb59a4989cc22b1bd7d3051c3bfb97cd4d628d7544c`）の指摘全 16 件＋追加適用条件 4 項目を実装計画書 Rev5・親設計書 Rev5 双方へ同時反映。
- 単一規範正本リンクを Rev5 へ最新化：実装計画書（Rev5）[B-221-IMPL-INFRA-FOUNDATION.md](../batches/B-221-IMPL-INFRA-FOUNDATION.md)／親マスター設計書（Rev5）[INFRASTRUCTURE-MASTER-PLAN.md](../ops/INFRASTRUCTURE-MASTER-PLAN.md)。
