# Fugu 本番インフラ基盤マスター設計・運用計画書

- **文書 ID**: B-221
- **策定日**: 2026-12-10（**2026-12-13 改定**: 実機直接操作・UAC 承認可能化に伴い、権限方針を「ユーザー権限優先＋事前確認付き管理者権限可」へ改定）
- **対象環境**: 自宅 Windows PC 上の本番 Paper `26.2-87` サーバー（`Desktop\26.2 - コピー`）および周辺常駐サービス群
- **親バッチ計画**: [B-221-INFRA-MASTER-PLAN.md](../batches/B-221-INFRA-MASTER-PLAN.md)
- **関連文書**: [B-092-PROD-DEPLOY.md](../batches/B-092-PROD-DEPLOY.md) / [B-219-UNIFIED-RESOURCEPACK-HOST.md](../batches/B-219-UNIFIED-RESOURCEPACK-HOST.md) / [MEDIA-GATEWAY-PLAYIT.md](MEDIA-GATEWAY-PLAYIT.md) / [S5-5-PROD-GATE.md](S5-5-PROD-GATE.md)

## 1. 現行インフラ資産（42 スクリプト）と脆弱性マップ（P0 / P1 / P2）

### 1.1 現行スクリプト資産棚卸し（`distribution/scripts/` 計 42 本）

| カテゴリ | 本数 | 主なスクリプト | 役割・現状 |
|---|---:|---|---|
| 配備・ロールバック | 4 | `stage-prod-26.2.ps1`, `rollback-26.2.ps1`, `compute-deployment-id.ps1`, `controller-set-desired.ps1` | ビルド済み JAR 群のステージ配備、事前退避（`plugin-backups/stage-*`）、ロールバック、BOM deployment-id 計算 |
| クライアント配布・パック | 5 | `build-client-installer.ps1`, `build-unified-resourcepack.ps1`, `build-gacha-resourcepack.ps1`, `build-lounge-resourcepack.ps1`, `build-potions-resourcepack.ps1` | B-219 統合パック生成、Fabric Companion インストーラ／packwiz／`.mrpack` 生成 |
| 起動・トンネル・設定適用 | 6 | `start-all.ps1`, `start-playit.ps1`, `fugu-env.ps1`, `apply-discordsrv-chat-formats.ps1`, `apply-discordsrv-secrets.ps1`, `merge-levelledmobs-rules.ps1` | 検証系 5 サービス起動、playit 起動、環境パス解決、DiscordSRV 設定・シークレット適用／LevelledMobs 設定反映（本番起動の常駐監視は未整備） |
| 並列開発・検証・スモーク | 13 | `fugu-coord.ps1`, `verify-slots-init.ps1`, `live-test.ps1`, `real-client-test.ps1`, `test-parallel-coord.ps1`, `test-stage-epoch-rollback.mjs`, `security-smoke.ps1`, `run-preflight-local.ps1`, `s9-1-upload-smoke.ps1`, `s9-3-ttl-smoke.ps1`, `smoke-companion-required.ps1`, `verify-phase-a-claim-path.ps1`, `jukebox-v2-seed.mjs` | 3 スロット並列検証・セキュリティ検証・実機 E2E テスト・進捗補助 |
| プラグイン SHA ピン留め | 11 | `pin-auctionhouse.ps1`, `pin-axminions.ps1`, `pin-cmilib.ps1`, `pin-discordsrv.ps1`, `pin-jobs.ps1`, `pin-levelledmobs.ps1`, `pin-luckperms.ps1`, `pin-packetevents.ps1`, `pin-placeholderapi.ps1`, `pin-quickshop.ps1`, `pin-tab.ps1` | サードパーティ JAR の SHA 検証・`artifacts.lock.json` 更新 |
| 開発補助・レポート | 3 | `progress-report.ps1`, `combat-studio.ps1`, `capture-s03-polish-evidence.ps1` | 進捗自動投稿・開発補助ツール |

※ このほか `docs/ops/media-gateway-playit.ps1`（設定印字補助）とリポジトリ直下 `start-all.bat` が存在する。

### 1.2 脆弱性・運用ギャップマップ（P0 / P1 / P2）

| 優先度 | ID | 現状の課題・脆弱性 | 影響 | 対応サブバッチ |
|---|---|---|---|---|
| **P0** | V-01 | **自動バックアップ＆復元基盤の不在**: `stage-prod-26.2.ps1` の退避は JAR・`desired-state.json`・`traders.yml` のみで、プレイヤー DB（SQLite 7 種・H2・YAML/NDJSON・ワールド）の自動退避もディスク故障対策もない。 | DB 破損・誤操作・SSD 故障時に全プレイヤー資産（通貨・アイテム・建築・権限）が永久喪失。 | `B-221a` |
| **P0** | V-02 | **BetterModel `8166` の外部配信経路欠如**: `fugu-rpg` の `HuntModelPack.java` は `plugins/BetterModel/build.zip` を内蔵 HTTP（`hunt.model-pack-port: 8166`、`/nikillum.zip`）でのみ配信し、`gateway-pack-path` ミラーが未実装。 | playit 外部クライアントがハントボスの 3D モデルを受信できない。 | `B-221b` |
| **P0** | V-03 | **Jukebox 本番 HTTPS 経路の未確立**: `FuguJukebox/config.yml` は `media.allow-insecure-remote-http: false` が既定（Bearer トークン保護）だが、現行 playit MediaGateway トンネルは平文 HTTP。 | 本番で外部プレイヤーの Jukebox 再生が拒否される（緩めるとトークン平文漏洩）。 | `B-221b` |
| **P0** | V-04 | **クライアント配布マニフェストの版ズレ**: `pins.json` / `installer-manifest.json` / `latest.json` が `FuguCompanion-0.1.0-S9.jar` のまま（本番必須は `0.1.6-S9`）。また `build-client-installer.ps1` が旧 `build-gacha-resourcepack.ps1` を呼んでいる。 | `B-092` で `companion-required: true` 化しても配布版が古く、画像/UI 機能不整合や B-219 追従漏れが起きる。 | `B-221c` |
| **P0** | V-05 | **`stage-prod-26.2.ps1` の安全ガード・設定欠陥**: 本番パス拒否用の `-AllowProduction` スイッチが無い。`server.properties` 新規生成が `online-mode=false` 固定。`start-gateway.bat` / `start-worker.bat` の `--deployment-id` が `"deploy-s3-paper-26.2-87"` 固定。 | 誤コマンドでの本番上書きリスク、認証無効化リスク、BOM 更新時の署名・トークン不整合。 | `B-221c` |
| **P1** | V-06 | **本番プロセスの死活監視・自動復旧の不在**: `start-all.ps1` は検証環境（`Desktop\26.2`）向け一回起動のみで、本番 Paper・Gateway・Worker・playit・cloudflared のクラッシュ検知・再起動・通知がない。 | 夜間や外出中のプロセス異常終了時に長時間ダウンが放置される。 | `B-221d` |
| **P1** | V-07 | **シークレット検証の属人化と `.gitignore` 穴**: 6 種シークレットと本番設定の一括起動前検証がない。`.gitignore` に `**/proposal-secret.txt` と `**/discord-bot-token.txt` が未登録。 | dev 値残存のまま本番起動、または秘密ファイルの誤コミット事故。 | `B-221e` |
| **P2** | V-08 | **ディスク・ログ・SQLite WAL の無制限肥大化**: `plugin-backups/stage-*`・`logs/`・`crash-reports/`・`playit-agent.log`・SQLite `-wal` に自動ローテーション／チェックポイント／空き容量監視がない。 | 長期稼働でディスク満杯→ワールド保存失敗・SQLite 破損を招く。 | `B-221f` |

## 2. 設計原則と絶対制約

1. **権限方針（標準ユーザー権限優先＋事前確認付き管理者権限可・2026-12-13 改定）**: **現在はユーザーが実機 PC を直接操作・UAC 承認できる状況**であるため、旧「UAC 絶対禁止」制約は解除する。日常のバッチ・PowerShell スクリプトやバックアップ本体は引き続き標準ユーザー権限で完結できる設計を優先しつつ、本番専用機での常駐監視・自動起動（Windows サービス登録 `sc.exe`/NSSM、管理者タスクスケジューラ `/RL HIGHEST`、電源/スリープ制御、ファイアウォール設定等）に管理者権限が合理的な場合は、**ユーザーへ事前確認・UAC 承認を得たうえで正式な選択肢として採用してよい**（無断昇格はしない）。
2. **本番環境保護（Fail-Closed）**: 本番ディレクトリ（`Desktop\26.2 - コピー`、`Test-ProductionPath` 判定対象）への破壊的／配備操作は、明示スイッチ `-AllowProduction`＋サーバー停止確認（`session.lock`・`fugu-core.db` ロック・`server-port` 待受）の両方を満たさない限り即時拒否する。
3. **コンテンツ増設耐性（設定駆動・自動検出）**: B-219 の自動検出パターンを踏襲し、プラグインやリソースパック・永続ファイルが今後増えても、データディレクトリ走査やマニフェスト駆動でバックアップ・配信・検証から取りこぼさない構造にする。
4. **シークレット非露出**: シークレットの値・Webhook URL・API キーは、スクリプト標準出力・ログファイル・Discord 通知・Git リポジトリに一切出力しない（存在・長さ・一致ハッシュ・ファイルパスのみ記録）。
5. **原子性と一貫性**: DB バックアップは SQLite 公式オンラインバックアップ（`VACUUM INTO`）と `PRAGMA integrity_check` を必須とし、ファイル差し替えは一時ファイル→原子リネームで行う。

## 3. バックアップ＆リストア設計（P0：`B-221a`）

### 3.1 保護対象ストア全一覧（実コード照合済み）

| 分類 | 対象パス（本番ルート相対） | 方式・整合性要件 | クラウド同期 |
|---|---|---|---|
| **SQLite（Fugu 7 種）** | `plugins/FuguCore/fugu-core.db`（通貨台帳・報酬・稼働日・メールボックス）、`plugins/FuguDiscordHub/identity-registry.sqlite`（MC⇔Discord 紐付け）、`plugins/FuguMarket/market.db`（市場・株価・配当）、`plugins/FuguAuction/auction-house.db`（競売台帳）、`plugins/FuguLounge/lounge.db`（ラウンジ・ミニゲーム）、`plugins/FuguFishing/fishing.db`（釣り図鑑・記録）、`plugins/FuguGacha/casino.db`（カジノ統計・JP） | **ホット時**: `VACUUM INTO` で単一整合スナップショット生成＋`PRAGMA integrity_check` = `ok` 検証。**コールド時**: 停止確認後に `VACUUM INTO`（または WAL チェックポイント後コピー）＋`integrity_check`。 | **必須**（圧縮アーカイブに含める） |
| **サードパーティ DB** | `plugins/Jobs/jobs.sqlite.db`（SQLite、irreversible）、`plugins/AxMinions/data.mv.db`（H2、irreversible）、`plugins/LuckPerms/`（権限ストレージ） | `jobs.sqlite.db` は `VACUUM INTO` 可。**`AxMinions/data.mv.db` は H2 のためホットコピー禁止**（コールドバックアップ時のみ一式退避）。[S5-5-PROD-GATE.md](S5-5-PROD-GATE.md) の Backup epoch に従い一式整合を維持。 | **必須**（コールド世代） |
| **制御・設定** | `controller/desired-state.json`、`server.properties`、`ops.json`、`whitelist.json`、`banned-*.json`、各 `plugins/*/config.yml`、`plugins/FuguVillagerBridge/traders.yml` | 独立シークレットファイル（`*.secret`, `*-token.txt`, `*-key.txt`, `proposal-secret.txt`, `discord-webhook.url`）および秘密情報を含む `config.yml`（`DiscordSRV/config.yml`, `FuguProposalBridge/config.yml`, `FuguCore/config.yml` の `daily-challenge-secret`, `FuguJukebox/config.yml` の `gateway-shared-secret` 等）は**クラウド同期アーカイブから除外（または秘密キー値を `<REDACTED>` マスクしたテンプレートのみ同梱）**。秘密ファイル本体および未マスク `config.yml` は**ローカル限定（暗号化またはオフライン保管）**とし、§2.4 と整合させる。 | **必須**（秘密除外または `<REDACTED>` マスク済み） |
| **Fugu YAML / NDJSON ストア** | `plugins/FuguSignShop/{shops.yml,pending-items.yml}`、`plugins/FuguBags/bags.yml`、`plugins/FuguPlayerUx/{pets.yml,death-escrow.yml,last-deaths.yml}`、`plugins/FuguRpg/{lifetime-xp.yml,attack-tree.yml,catch-up.yml,hunt-state.yml,job-skill-binds.yml,job-skill-cd.yml}`、`plugins/FuguGacha/{pity.yml,slot-machines.yml,chest-claims.yml,pending-prizes.yml,sessions.yml,ticket-shop.yml,gokujo-wins.yml,casino-wagers.yml}`、`plugins/FuguAuction/{lot.yml,pending-items.yml}`、`plugins/FuguCombat/{players.yml,pending-rewards.yml}`、`plugins/FuguPotions/{alchemy-cauldrons.yml,alchemy-progress.yml}`、`plugins/FuguRaid/{raid-stats.yml,pending-recoveries.yml}`、`plugins/FuguJobsBridge/treasury-state.yml`、`plugins/FuguMobBridge/koma-pending.yml`、`plugins/FuguEnchantBridge/placed-enchant-snapshots.yml`、`plugins/FuguCore/coords-preferences.yml`、`plugins/FuguMarket/market.book`、`plugins/FuguJukebox/data/`（`jukebox-registry.ndjson` 含む）、`plugins/FuguSoundboard/custom/` | 新規プラグイン増設に対応するため、ホワイトリスト固定ではなく **`plugins/Fugu*/` 配下の `*.yml` / `*.ndjson` / `*.book` / `*.json` を自動走査**し、シークレット名パターン（`*.secret`, `*-token.txt`, `*-key.txt` 等）・一時ファイル（`*.tmp`, `*.lock`）を除外し、クラウド同期向けアーカイブでは秘密情報を含む `config.yml` も除外（または秘密キー値を `<REDACTED>` マスク）して収集する。 | **必須** |
| **ワールド一式** | `world/`、`world_nether/`、`world_the_end/`、`fugu_hunt_arena/`（`playerdata/`, `advancements/`, `stats/` 含む） | **コールド時**: サーバー停止後に ZIP 圧縮。**ホット時**: RCON 経由で `save-off` → `save-all flush` → コピー完了 → `finally` で必ず `save-on`（失敗時も `save-on` 保証）。 | **日次コールドのみ**（世代上限で容量制御） |
| **大容量メディア** | `plugins/FuguJukebox/media/`（最大 4GB 上限設定 `max-total-bytes: 4294967296`） | ローカル別フォルダ／別ドライブへは `robocopy /MIR` 相当の増分ミラー（履歴肥大化を防止）。 | **既定除外**（オプションで別フォルダ単一ミラー可。ZIP 世代アーカイブには含めない） |

### 3.2 コールド／ホット方式と保存先・世代設計

- **2 層保存先（ユーザー決定済み方針）**:
  1. **ローカル一次退避先**: 自宅 PC 内の別ドライブ（推奨: `D:\fugu-backups\prod\`、別ドライブがない場合は `%LOCALAPPDATA%\fugu-backups\prod\`）。
  2. **クラウド同期コピー先**: ユーザー権限で書き込み可能なクラウド同期フォルダ（例: `%USERPROFILE%\Google Drive\fugu-backups\prod\` または `%USERPROFILE%\OneDrive\fugu-backups\prod\`、設定 JSON `cloudSyncDir` で指定）。同期クライアントとのロック競合・中途同期を防ぐため、**ローカルで ZIP ＆ sha256 確定 → 同期先へ .tmp 名でコピー（ロック時は指数バックオフでリトライ）→ 完了後に最終名へ原子リネーム → 同期先で sha256 再検証**（不一致時は削除し Fail-Closed アラート）の手順を必須とする。
  3. **クラウド同期アーカイブの秘密除外・マスキングルール（§2.4 整合）**: クラウド同期アーカイブからは *.secret / *-token.txt / *-key.txt / proposal-secret.txt / discord-webhook.url を完全除外し、秘密情報を含む config.yml（DiscordSRV/config.yml, FuguProposalBridge/config.yml, FuguCore/config.yml の daily-challenge-secret, FuguJukebox/config.yml の gateway-shared-secret 等）も**除外または秘密キー値を <REDACTED> マスクしたテンプレートのみ同梱**する。秘密ファイル本体および未マスク config.yml は**ローカル限定（暗号化またはオフライン保管）**とする。
- **実行スケジュールと世代上限**:
  - **日次フル（コールド推奨、深夜低負荷枠 04:00 JST）**: オンライン 0 人時は自動停止→全ストア一式（ワールド＋H2＋SQLite 7 種＋YAML）をコールド退避→再起動。オンラインプレイヤー滞在時はホット方式（SQLite `VACUUM INTO`＋`save-off/save-all flush/save-on`）へ自動切替し、`AxMinions/data.mv.db` は次回停止時にコールド退避予定としてマーク。
    - 保持世代: **ローカル直近 14 日分＋週次 4 世代**／**クラウド同期先 直近 5 世代（上限容量目安 10GB 以内、超過時は最古世代から自動パージ）**。
  - **準リアルタイム DB スナップショット（ホット・4 時間おき）**: SQLite 7 種＋`jobs.sqlite.db`＋`plugins/Fugu*/` YAML/NDJSON＋`controller/desired-state.json` のみを `VACUUM INTO` で軽量退避（数 MB〜数十 MB）。
    - 保持世代: **ローカル直近 48 時間分（12 世代）**／**クラウド同期先 直近 6 世代（24 時間分）**。
  - **デプロイ前フル（コールド・必須）**: `B-092` および今後の `stage-prod-26.2.ps1 -AllowProduction` 実行前に必ず取得（ローカル＋クラウド両方に `pre-deploy-<timestamp>` としてピン留め、直近 3 デプロイ分保持）。

### 3.3 RPO / RTO 目標とスキーマ非互換ロールバック回避

| 指標 | 目標値 | 根拠 |
|---|---|---|
| **RPO（目標復旧時点）** | 経済・台帳・SQLite 系: **最大 4 時間**（デプロイ直前は 0 分）、ワールド・H2（AxMinions）: **最大 24 時間**（デプロイ直前は 0 分） | 4 時間ホット DB スナップショット＋日次／配備前フルバックアップ |
| **RTO（目標復旧時間）** | 単一 DB／設定破損: **15 分以内**、フル復元（ディスク障害含む）: **60 分以内** | ローカル即時展開＋クラウド同期フォルダからの取得 |

- **スキーマ非互換ロールバック回避ルール**:
  - 各バックアップに `backup-manifest.json`（`createdAtUtc`, `mode: cold|hot`, `deploymentId`, `controlEpoch`, 各 SQLite の `PRAGMA user_version`, 各 JAR の SHA-256, `integrityCheckPassed: true`）を同梱する。
  - `rollback-26.2.ps1` または `restore-prod-26.2.ps1` 実行時、**「古いプラグイン JAR＋新しい DB スキーマ（`user_version` 進み済み）」の組み合わせを自動検知して拒否（Fail-Closed）**する。スキーマ移行を伴うリリースを戻す場合は、JAR と DB・`controller/desired-state.json`・`world` を**同一 Backup epoch 一式で復元**する。

### 3.4 復元訓練手順（月次・検証スロット実施）

1. クラウド同期先（またはローカル）から最新の本番バックアップアーカイブを 1 つ選択し、本番には触れず隔離テスト先（検証スロットまたは一時ディレクトリ）へ `restore-prod-26.2.ps1 -VerifyOnly` で展開する。
2. `backup-manifest.json` の全ファイル SHA-256 と、展開された全 SQLite ファイルの `PRAGMA integrity_check` = `ok` を自動検証する。
3. 検証スロットで Paper 26.2 を起動し、起動ログに `SEVERE` / スキーマエラーがないこと、`/fugu balance`・`/fugu pack status` が正常応答することを確認する。
4. 実施日・所要時間・検証結果を運用ログへ記録し、15 分超過や異常があれば原因を是正する。

## 4. ネットワーク・トンネル・配信トポロジー（P0：`B-221b`）

### 4.1 全体トポロジー（ユーザー決定済み主案）

- **経路 1（ゲーム通信・playit TCP 維持）**: 外部プレイヤー → `atoms-buy.tun.ply.gg`（Tokyo）→ `127.0.0.1:25565`（Paper 26.2 本番）。
- **経路 2（画像・リソースパック配信・playit TCP 維持）**: 外部プレイヤー → `practically-terrier.tun.ply.gg:58136`（Singapore、HTTP/1.1 TCP）→ `127.0.0.1:8787`（`FuguMediaGateway`）。対象エンドポイントは `/v1/token`, `/v1/assets/*`（チャット画像）および `/packs/*`（B-219 統合パック・Soundboard・BetterModel ミラーの 3 パック）。
- **経路 3（Jukebox 音声ストリーミング・Cloudflare Tunnel HTTPS 分離）**: 外部プレイヤー → `https://jukebox.knt5.com`（例）→ `cloudflared`（ユーザー権限常駐）→ `127.0.0.1:8787` の **`/v1/jukebox/*` のみ転送**（`GET|HEAD /v1/jukebox/audio/{hash}`, `GET|HEAD /v1/jukebox/cover/{hash}`）。
- **ローカルループバック専用（外部非公開）**: Paper（`FuguMediaBridge` / `FuguJukebox`）→ `http://127.0.0.1:8787`（`control-base-url` / `gateway-local-url`）、Paper（`FuguProposalBridge`）→ `http://127.0.0.1:8788`（`FuguEconomyProposalWorker`）。

### 4.2 既存 playit 2 本維持とリソースパック 3 本の統合配信設計

| パック種別 | 元ファイル / ビルド元 | 検証スロットポート | 本番配信パス（MediaGateway `/packs/`） | 設定キー |
|---|---|---|---|---|
| 静的統合パック（`fugu-gacha` + `fugu-lounge` + `fugu-potions`） | `resourcepacks/FuguUnifiedPack.zip`（B-219 `build-unified-resourcepack.ps1`） | `8165` / `8265` / `8365` | `/packs/FuguUnifiedPack.zip` | `FuguCore/config.yml`: `unified-resource-pack.gateway-pack-path: "media-gateway/packs/FuguUnifiedPack.zip"`, `public-base-url: "http://practically-terrier.tun.ply.gg:58136/packs"`, `http-port: 0` |
| Soundboard 動的パック | `FuguSoundboard` 動的生成 ZIP | `8167` / `8267` / `8367` | `/packs/FuguSoundboardPack.zip` | `FuguSoundboard/config.yml`: `custom-pack.gateway-pack-path: "media-gateway/packs/FuguSoundboardPack.zip"`, `public-base-url: "http://practically-terrier.tun.ply.gg:58136/packs"` |
| **BetterModel 動的パック（B-221b 新設）** | `plugins/BetterModel/build.zip`（`fugu-rpg` `HuntModelPack.java`） | `8166` / `8266` / `8366` | **`/packs/FuguHuntBossPack.zip`** | `FuguRpg/config.yml`（新設）: `hunt.model-pack-gateway-path: "media-gateway/packs/FuguHuntBossPack.zip"`, `hunt.model-pack-public-base-url: "http://practically-terrier.tun.ply.gg:58136/packs"`, `hunt.model-pack-port: 0`（ミラー稼働時は内蔵 HTTP 起動を抑止） |

- **BetterModel `8166` ミラー新設仕様（`B-221b`）**:
  - `HuntModelPack.java` の `reloadZip()` 時に `hunt.model-pack-gateway-path` が設定されていれば、`plugins/BetterModel/build.zip` を一時ファイル経由で指定先（例: `media-gateway/packs/FuguHuntBossPack.zip`）へ原子コピーする（`FuguCore` / `FuguSoundboard` と同じミラー方式）。
  - 配信 URL は `hunt.model-pack-public-base-url`（末尾 `/` 除去）＋ファイル名（例: `http://practically-terrier.tun.ply.gg:58136/packs/FuguHuntBossPack.zip`）を組み立て、`SHA-1` を添えて `player.addResourcePack(...)` で送信する。
  - `hunt.model-pack-gateway-path` が空の場合は従来の `hunt.model-pack-port`（`8166`）内蔵 HTTP サーバー（`/nikillum.zip`）へフォールバックし、既存検証環境との完全な後方互換を保つ。

### 4.3 Jukebox 専用 Cloudflare Tunnel（HTTPS）分離設計（`B-221b`）

- **セキュリティ要件**: `FuguJukebox/config.yml` の `media.production: true`, `media.allow-dev-secret: false`, **`media.allow-insecure-remote-http: false`** を本番で絶対維持し、HMAC-SHA256 署名付き Jukebox Bearer トークンが平文 HTTP を通過することを防ぐ。
- **Cloudflare Tunnel ingress 設計**:
  - 既存の `cloudflared`（`%USERPROFILE%\.cloudflared\config.yml`、`knt5.com` 用にユーザー権限稼働中）へ、専用ホスト名（例: `jukebox.knt5.com`）を追加する。
  - **パス限定ルーティング**: `jukebox.knt5.com` に対して `path: ^/v1/jukebox/(audio|cover)/` のみ `service: http://127.0.0.1:8787` へ転送し、同ホストのそれ以外のパス（`/v1/token`, `/v1/assets/*`, `/health`, `/packs/*` 等）は `service: http_status:404` で遮断する。これにより制御系 API や他機能への攻撃面を広げない。
  - **FuguJukebox 本番設定**:
    - `media.mode: "gateway"`
    - `media.gateway-base-url: "https://jukebox.knt5.com"`（外部クライアント向け HTTPS オリジン）
    - `media.gateway-local-url: "http://127.0.0.1:8787"`（ローカル接続クライアント向け）
    - `media.gateway-shared-secret-file: "../FuguMediaBridge/media-gateway.secret"`（または空欄で `FuguMediaBridge` 自動参照）
- **既存 playit への影響**: ゼロ。画像アップロード・サムネイル・3 種の統合／動的リソースパックは従来どおり playit TCP トンネル `8787` を利用し、Cloudflare の利用規約・無料枠帯域リスクを最小化する（Jukebox 音声はキャッシュ無効・Range 対応ストリーミングで `FuguMediaGateway` の `--jukebox-root "%~dp0..\plugins\FuguJukebox\media"` から直接配信）。

## 5. クライアント配布＆`B-092` 本番配備ゲート整合（P0：`B-221c`）

### 5.1 クライアント配布マニフェスト `0.1.0-S9` → `0.1.6-S9` 同期手順

現在、`distribution/client-installer/pins.json`・`installer-manifest.json`・`distribution/patchnotes-site/client/latest.json` がすべて `FuguCompanion-0.1.0-S9.jar` のまま停止している。`B-092`（`companion-required: true` 同時有効化）に先立ち、`B-221c` で以下を同期する。

1. `distribution/client-installer/pins.json`:
   - `packVersion`: `"0.1.0-S9"` → `"0.1.6-S9"`
   - `companion.filename`: `"FuguCompanion-0.1.0-S9.jar"` → `"FuguCompanion-0.1.6-S9.jar"`
   - `clientContractId`（`"cc-s0-s3-v1"`）および `FuguCore` 側の `required-mod-version`（`"0.1.0"`）は握手互換のため維持する。
2. `distribution/scripts/build-client-installer.ps1` の **B-219 追従**:
   - 現行 159 行目の `build-gacha-resourcepack.ps1` 呼び出しを `build-unified-resourcepack.ps1` へ更新（統合パックの重複チェック・ビルド整合をインストーラ生成パイプラインに組み込む。パック本体は従来どおりサーバーホストとし、プレイヤー ZIP には同梱しない）。
3. `build-client-installer.ps1` を実行し、`installerVersion` を `1.0.5` → `1.0.6` へバンプして以下を一括再生成・SHA-256 整合確認する:
   - `distribution/client-installer/installer-manifest.json`
   - `distribution/patchnotes-site/client/latest.json`（`companionFilename: "FuguCompanion-0.1.6-S9.jar"`）
   - `distribution/packwiz/` および `.mrpack` / `FuguClientInstaller-1.0.6.zip`

### 5.2 `stage-prod-26.2.ps1` の 3 大ガード強化（`B-221c`）

1. **`-AllowProduction` ガード追加**:
   - パラメータに `[switch]$AllowProduction` を追加し、スクリプト冒頭で `if ((Test-ProductionPath $Target) -and (-not $AllowProduction)) { throw "REFUSAL: ..." }` を強制する（`rollback-26.2.ps1` と同等の安全水準へ統一）。
   - さらに本番パス指定時は、`B-221a` の配備前フルバックアップが直近 30 分以内に取得済みであること（または自動呼び出し）をゲート条件とする。
2. **`online-mode=true` の本番強制**:
   - 現行 1110 行目の `server.properties` 新規生成テンプレートで `online-mode=false` がハードコードされている。`Test-ProductionPath $Target` が真の場合は `online-mode=true` で生成し、既存 `server.properties` が `online-mode=false` の場合は本番 stage を Fail-Closed で中止する。
3. **`--deployment-id` の動的化**:
   - 現行 1024 行目（`start-gateway.bat`）と 1077 行目（`start-worker.bat`）の固定文字列 `"deploy-s3-paper-26.2-87"` を廃止する。
   - `plugins/FuguCore/config.yml` の `deployment-id`（または `compute-deployment-id.ps1` の出力値）を読み取り、`start-gateway.bat`・`start-worker.bat`・`FuguMediaBridge/config.yml`・`FuguProposalBridge/config.yml`・`FuguJukebox/config.yml` の `deployment-id` 不一致を検知・同期する。

## 6. 死活監視・自動再起動・クラッシュ検知（P1：`B-221d`）

### 6.1 常駐 Watchdog 設計（標準ユーザー権限／管理者登録の選択制・2026-12-13 改定）

- **実行基盤（自動起動方式）**: 実機 PC を直接操作・UAC 承認できるため、本番専用機用途に合わせて以下から選択して採用する（管理者権限を使う場合はユーザー事前確認・UAC 承認必須）。
  - **標準ユーザー権限案（UAC 不要・手軽）**: `%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup`（ユーザー別スタートアップフォルダ）の `.vbs`/`.cmd` ランチャー、またはユーザー権限タスクスケジューラ（`schtasks /Create /SC ONLOGON /RL LIMITED /RU "$env:USERNAME"` / `New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME`）から `distribution/scripts/watchdog-prod.ps1`（新規）を起動する。
  - **管理者権限案（本番専用機向け・要事前確認/UAC 承認）**: OS 起動時・サインイン前自動起動や復旧信頼性を重視する場合、タスクスケジューラ（`ONSTART` / `/RL HIGHEST`）または Windows サービス（NSSM / `sc.exe`）として `watchdog-prod.ps1` および本番プロセス群を登録できる。
- **多重起動防止**: `%LOCALAPPDATA%\fugu-watchdog\watchdog.lock` の排他ファイルロックと PID 記録により単一インスタンスを保証。
- **メンテナンス連動**: `controller/desired-state.json` が `MAINTENANCE`、または `%LOCALAPPDATA%\fugu-watchdog\maintenance.flag` が存在する間は自動再起動を抑止（手動停止やバックアップ中の誤再起動を防止）。

### 6.2 監視対象 5 プロセスとヘルスチェック仕様

| # | サービス | 監視方法（間隔: 30 秒） | 異常判定閾値 | 起動コマンド（本番） |
|---|---|---|---|---|
| 1 | **Paper 26.2 本番** | プロセス生存＋`127.0.0.1:25565` TCP 応答＋`world/session.lock` 保持確認 | 連続 2 回失敗（60 秒） | `Desktop\26.2 - コピー\start.bat`（`-nogui`、二重起動防止付き） |
| 2 | **FuguMediaGateway** | `GET http://127.0.0.1:8787/health`（HTTP 200、タイムアウト 3 秒） | 連続 2 回失敗 | `Desktop\26.2 - コピー\media-gateway\start-gateway.bat` |
| 3 | **FuguEconomyProposalWorker** | `127.0.0.1:8788` TCP / HTTP `/health` 応答（S10 有効時） | 連続 2 回失敗 | `Desktop\26.2 - コピー\ai-worker\start-worker.bat` |
| 4 | **playit エージェント** | プロセス `playit` / `playit-windows-x86_64-signed` 生存＋`%LOCALAPPDATA%\playit_gg\playit-agent.log` エラー監視 | プロセス消失 1 回 | `distribution/scripts/start-playit.ps1` |
| 5 | **cloudflared** | プロセス `cloudflared` 生存＋`https://knt5.com/` 疎通確認。Jukebox 設定後は §4.3 の `/health` 404 遮断設計と整合する `GET https://jukebox.knt5.com/v1/jukebox/audio/_probe` で MediaGateway 由来の `401` または `404` 応答を確認し、Cloudflare `502`/`503`/`530`（およびタイムアウト）を異常検知する | プロセス消失 1 回または疎通連続 3 回失敗 | `cloudflared.exe tunnel run` |

### 6.3 指数バックオフ・フラッピング停止・Discord アラート

- **指数バックオフ**: 異常検知後の再起動待機を **`5s → 15s → 45s → 120s`** と段階的に延長する。
- **フラッピング停止（サーキットブレーカー）**: 同一サービスが **10 分以内に 4 回連続でクラッシュ**した場合、自動再起動を停止して `CIRCUIT_OPEN` 状態へ遷移し、運用者の手動介入を要求する（ログと CPU の無限消費を防止）。
- **Discord Webhook アラート**:
  - 通知先 URL は `%LOCALAPPDATA%\fugu-watchdog\alert-webhook.url`（または `secrets/` 配下、git 管理外）から読み込み、値はログに出力しない。
  - 通知イベント: `DOWN`（検知）／`RECOVERED`（自動復旧成功）／`CIRCUIT_OPEN`（フラッピング停止・要緊急対応）／`CRASH_REPORT`（`crash-reports/` 新規ファイル検知）／`DISK_WARN`（空き容量低下）。
  - 同一事象の連投を防ぐため、通常アラートは 15 分クールダウン（`CIRCUIT_OPEN` は即時通知）。

## 7. ディスク・ログ・SQLite WAL 肥大化対策（P2：`B-221f`）

### 7.1 ローテーション・保持ポリシー

| 対象 | パス | 保持・ローテーション基準 |
|---|---|---|
| ステージ前退避 | `Desktop\26.2 - コピー\plugin-backups\stage-*` | 直近 **10 世代**を保持。超過分は古い順に削除（直近本番配備のピン留め世代は除外）。 |
| Paper サーバーログ | `Desktop\26.2 - コピー\logs\*.log.gz` | **30 日間**保持。30 日超を削除。 |
| クラッシュレポート | `Desktop\26.2 - コピー\crash-reports\*` | **30 日間または最新 30 件**を保持。 |
| playit エージェントログ | `%LOCALAPPDATA%\playit_gg\playit-agent.log` | **50 MB 超過時**に `.1`〜`.3` へ世代ローテーション（最大 3 世代）。 |
| 起動／Watchdog ログ | `%LOCALAPPDATA%\Temp\fugu-start-all\*.log`、`%LOCALAPPDATA%\fugu-watchdog\logs\*.log` | **14 日間**保持、単一ファイル 20 MB 上限でローテーション。 |

### 7.2 SQLite WAL 肥大化対策

- 対象: 本番の全 7 Fugu SQLite DB（`fugu-core.db`, `identity-registry.sqlite`, `market.db`, `auction-house.db`, `lounge.db`, `fishing.db`, `casino.db`）＋`Jobs/jobs.sqlite.db`。
- 対策:
  - 日次メンテナンス（04:00 JST のバックアップ直前または停止時）に `PRAGMA wal_checkpoint(TRUNCATE);` を実行し、`-wal` ファイルを 0 バイトへ切り詰める。
  - Watchdog 巡回時（1 時間おき）に各 `*-wal` ファイルサイズを監視し、**64 MB 超過で WARN アラート**を発報する（長時間未クローズの読み取りトランザクションの早期検知）。

### 7.3 空き容量閾値アラート

- 監視対象ドライブ: 本番ドライブ（`C:`）、ローカルバックアップ保存先ドライブ（例: `D:`）、クラウド同期フォルダ所在ドライブ。
- 閾値:
  - **20 GB 未満**: `WARN`（Discord 通知＋メンテナンスでの古いローカル世代パージを推奨）。
  - **10 GB 未満**: `CRITICAL`（Discord 緊急通知＋バックアップ開始前の空き容量不足時は古い世代を安全下限 3 世代まで自動パージ、それでも不足なら Fail-Closed でバックアップ中止し通知）。

## 8. セキュリティ・シークレット・本番起動前チェッカー（P1：`B-221e`）

### 8.1 6 種シークレット一括検証マトリクス

`distribution/scripts/prod-preflight-check.ps1`（新規）が本番起動前・配備前に以下 6 種を自動検証する（値は一切出力せず、存在・改行除去後長・禁止パターン・ペア一致ハッシュのみ評価）。

| # | シークレット種別 | 配置パス（本番ルート相対） | 必須要件・ペア一致検証 |
|---|---|---|---|
| 1 | MediaGateway 共有秘密 | `media-gateway/media-gateway.secret` ⇔ `plugins/FuguMediaBridge/media-gateway.secret`（＋`FuguJukebox` 共有参照） | 必須、16 文字以上、`change-me` / `dev-only-change-me` 禁止、両ファイルの SHA-256 完全一致 |
| 2 | ProposalWorker 共有秘密 | `ai-worker/proposal-secret.txt` ⇔ `plugins/FuguProposalBridge/config.yml` の `shared-secret`（**現行実コードは `config.yml` インライン、`shared-secret-file` は未実装**。`B-221e` で `shared-secret-file` 外部ファイル化を実装し移行） | S10 有効時必須、16 文字以上、`dev-only-change-me` / `CHANGE_ME...` 禁止、両者の値一致（`B-221e` 実装後は外部ファイル SHA-256 一致＋インライン空欄を検証） |
| 3 | Kimi API キー | `plugins/FuguDiscordHub/kimi-api-key.txt` | 要約機能有効時必須、非空、プレースホルダー文字列禁止 |
| 4 | Typesafe / Jev API キー | `ai-worker/typesafe-api-key.txt` | Jev 有効時必須、非空、`PASTE_TYPESAFE_API_KEY_HERE` 禁止 |
| 5 | Soundboard Discord Bot トークン | `plugins/FuguSoundboard/discord-bot-token.txt` | `/soundboard importdiscord` 利用時必須、非空、プレースホルダー禁止 |
| 6 | MediaGateway Discord Webhook | `media-gateway/discord-webhook.url` | 必須、`https://discord.com/api/webhooks/` 形式、`CHANGE_ME` 禁止 |

※ 追加検証: `plugins/FuguCore/config.yml` の `daily-challenge-secret` が開発既定値 `"fugu-daily-dev-secret"` のままでないことを検証する。

### 8.2 本番設定必須項目チェック（Fail-Closed）

チェッカーは以下の設定値を検証し、1 件でも違反があれば終了コード非 0 で起動・配備をブロックする:

- `server.properties`: `online-mode=true`
- `plugins/FuguCore/config.yml`: `companion-required: true`, `phase-a-auto-verify: false`, `unified-resource-pack.enabled: true`
- `plugins/FuguDiscordHub/config.yml`: `link-required: true`, `identity-kick-on-conflict: true`
- `plugins/FuguMediaBridge/config.yml`: `production: true`, `allow-dev-secret: false`, `allow-remote-control: false`, `control-base-url: "http://127.0.0.1:8787"`, `shared-secret: ""`（ファイル参照）
- `plugins/FuguJukebox/config.yml`: `media.production: true`, `media.allow-dev-secret: false`, `media.allow-insecure-remote-http: false`, `media.gateway-base-url` が `https://` 始まり
- `plugins/FuguProposalBridge/config.yml`: `production: true`, `allow-dev-secret: false`, `allow-remote-worker: false`, `auto-apply-within-guardrail: false`, `require-dual-approve: true`
- 全コンポーネント間（`FuguCore` / `FuguMediaBridge` / `FuguProposalBridge` / `FuguJukebox` / `start-gateway.bat` / `start-worker.bat`）で `deployment-id` が完全一致すること。
- 公開前セキュリティスモーク: `distribution/scripts/security-smoke.ps1` の PASS（無認証 `/v1/token` 401、公開 meta に `sub` なし）。

### 8.3 `.gitignore` 穴塞ぎとシークレット保護 ACL

- **`.gitignore` 追記（`B-221e`）**: 現行 `.gitignore` で未登録となっている以下 2 パターンを追加し、誤コミットを物理的に防止する:
  - `**/proposal-secret.txt`
  - `**/discord-bot-token.txt`
- **シークレット保護 ACL（標準ユーザー権限優先・必要時管理者調整可）**: シークレット配置時およびチェッカー実行時、標準ユーザー権限で実行可能な `icacls "<secret-file>" /inheritance:r /grant:r "$env:USERNAME:(R,W)"` を基本とし、Windows サービスアカウント等で実行する場合はユーザー事前確認のうえで対象アカウントへ最小権限を付与する。

## 9. 段階的実装ロードマップ（Phase 0 / Phase 1 / Phase 2）

| Phase | 時期・ゲート | サブバッチ | 担当スコープ | 依存関係 | 検証条件（PASS 基準） |
|---|---|---|---|---|---|
| **Phase 0** | **`B-092` 本番配備前の必須ゲート** | `B-221a` | インフラ（バックアップ） | なし | 検証スロットでコールド/ホット退避→復元→全 SQLite `integrity_check=ok`＋起動 2 回連続 PASS。クラウド同期先コピー＋世代上限動作。 |
| **Phase 0** | **`B-092` 本番配備前の必須ゲート** | `B-221b` | `fugu-rpg`＋インフラ（ネットワーク） | なし（`B-221a` と並列可） | `HuntModelPack` の `gateway-pack-path` ミラー単体テスト＋実機配信 PASS。Jukebox HTTPS（Cloudflare Tunnel `/v1/jukebox/*` 限定）実クライアント再生 PASS。 |
| **Phase 0** | **`B-092` 本番配備前の必須ゲート** | `B-221c` | インフラ（配布・配備） | `B-221a`（配備前退避連携） | `-AllowProduction` 拒否検証、`online-mode=true` 強制、`--deployment-id` 動的化、`pins.json`/`installer-manifest.json`/`latest.json` の `0.1.6-S9`＋B-219 ビルド完走。 |
| *(配備)* | *ユーザー明示 OK 後* | *`B-092`* | *本番配備実行* | *Phase 0 全 PASS* | *`B-092` 完了条件＋ユーザー目視確認* |
| **Phase 1** | **本番稼働直後の安定化** | `B-221d` | インフラ（監視・復旧） | `B-092` 稼働後（事前検証は検証スロットで実施） | 5 プロセス擬似停止→自動再起動→Discord 通知 PASS、フラッピング停止検証 PASS、スタートアップ登録または事前承認済み管理者タスク／Windows サービス登録確認。 |
| **Phase 1** | **本番稼働直後の安定化** | `B-221e` | `fugu-proposal-bridge`＋インフラ（セキュリティ） | Phase 0 完了後いつでも着手可 | `FuguProposalBridge` の `shared-secret-file` 外部ファイル化テスト PASS、`.gitignore` 穴塞ぎ `git check-ignore` 確認、6 種シークレット＆本番設定チェッカー Fail-Closed テスト PASS、`security-smoke.ps1` PASS。 |
| **Phase 2** | **恒久運用・肥大化防止** | `B-221f` | インフラ（保守・訓練） | `B-221a`, `B-221d` | ログローテーション・`PRAGMA wal_checkpoint(TRUNCATE)`・空き容量アラートの検証スロット実走 PASS、月次復元訓練 15 分以内完了。 |

## 10. 障害・復旧ランブック骨子

### 10.1 サーバークラッシュ時

1. **初動確認**: Watchdog からの Discord 通知（`DOWN` / `CIRCUIT_OPEN` / `CRASH_REPORT`）を確認する。自動復旧（`RECOVERED`）していれば、最新 `logs/latest.log` と `crash-reports/` で原因プラグインを特定する。
2. **`CIRCUIT_OPEN`（連続クラッシュ）時**:
   - `%LOCALAPPDATA%\fugu-watchdog\maintenance.flag` を作成して自動再起動を一時停止する。
   - `crash-reports/` と `logs/latest.log` の末尾を確認し、直前の変更・特定チャンク・特定プラグイン例外を切り分ける。
   - 原因解消またはロールバック後に `maintenance.flag` を削除して起動する。

### 10.2 DB 破損時（SQLite / H2）

1. **即時停止**: 破損検知ログ（`SQLITE_CORRUPT` / `database disk image is malformed` 等）が出たら、即座にメンテナンスフラグを立てて Paper サーバーを `/stop` する（二次破損防止）。
2. **現状保全**: 破損した DB ファイル（`-wal`, `-shm` 含む）を `quarantine/<timestamp>/` へ退避する（上書き消去しない）。
3. **整合復元**:
   - ローカル一次退避先（不可ならクラウド同期先）から、最新かつ `integrityCheckPassed: true` のバックアップを選定する。
   - `fugu-core.db`・`jobs.sqlite.db`・`AxMinions/data.mv.db`・`controller/desired-state.json` は [S5-5-PROD-GATE.md](S5-5-PROD-GATE.md) に従い **Backup epoch 一式で復元**する（単一ファイルだけの部分戻しで通貨・ジョブ・ミニオンの不整合を起こさない）。
4. **検証起動**: 復元後に全 SQLite の `PRAGMA integrity_check` = `ok` を確認し、サーバーを起動してログ正常・残高/権限整合を確認する。

### 10.3 デプロイ後ロールバック時

1. **停止と保全**: メンテナンスフラグを作成し、本番サーバーを停止する。念のため現状態の緊急スナップショットを取得する。
2. **スキーマ互換判定**:
   - **スキーマ変更なし（JAR / 設定のみ）**: `distribution/scripts/rollback-26.2.ps1 -Target "<本番パス>" -AllowProduction -DryRun` で差分確認後、`-DryRun` を外して実行し、`plugin-backups/stage-*` から JAR・`desired-state.json`・`traders.yml` を戻す。
   - **スキーマ変更あり（`user_version` 更新済み）**: `rollback-26.2.ps1` のみでは不整合となるため、配備直前の `pre-deploy-<timestamp>` フルバックアップから JAR＋全 DB＋`desired-state.json`＋ワールドを一式復元する。
3. **再検証**: `prod-preflight-check.ps1` で整合確認後、起動して `/fugu pack status`・Companion 接続・主要コマンドを確認する。

### 10.4 トンネル断時（playit / Cloudflare Tunnel）

1. **切り分け（ローカル vs 外部）**:
   - ローカル疎通確認: `127.0.0.1:25565`（Paper）、`http://127.0.0.1:8787/health`（MediaGateway）。ローカルが落ちていれば対象サーバー／Gateway の復旧を優先する。
2. **playit 断（ゲーム接続または画像・パック配信不可）**:
   - `%LOCALAPPDATA%\playit_gg\playit-agent.log` を確認し、プロセス停止・認証切れ・上流障害を切り分ける。
   - `distribution/scripts/start-playit.ps1` で再起動する（エージェント再起動だけで復旧しない場合は [playit.gg Tunnels](https://playit.gg/account/tunnels) で `atoms-buy.tun.ply.gg` と `practically-terrier.tun.ply.gg` の状態を確認）。
3. **Cloudflare Tunnel 断（Jukebox 再生不可または `knt5.com` 不可）**:
   - `%LOCALAPPDATA%\Temp\fugu-start-all\cloudflared.err.log`（または Watchdog ログ）を確認し、`cloudflared` プロセスを再起動する。
   - 復旧までの間も、playit 経由のゲーム参加・画像・リソースパック配信には影響しない（分離構成の利点）。Jukebox 復旧後、外部クライアントで 1 曲再生して HTTPS ストリーミング回復を確認する。
