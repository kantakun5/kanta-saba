# B-286 設計メモ: βテスト用サーバー配備（`Desktop\26.2 beta`）

- 作成: 2026-12-19 17:xx JST（指揮官: DeepSeek V4.1 Flash 1214）
- 関連計画書: `docs/batches/B-286-BETA-STAGING-26.2.md`
- 基準: `main` `6509c10b`（作業ブランチ `feat/b286-beta-staging` / worktree `wt-b286-beta-staging`）
- 種別: 実装前の設計・現行コード調査メモ（確定仕様は計画書とあわせて参照）

---

## 1. ユーザー確定事項（2026-12-19 質問ツール回答）

| 項目 | 確定内容 |
|---|---|
| 配備先 | `C:\Users\12100f\Desktop\26.2 beta`（ユーザーがこのPCのデスクトップに新規作成・17:19:43・中身 0 件を確認。当初指定の `C:\Users\unnti\OneDrive\Desktop\26.2 beta` はこのPCに存在しなかったため「すまんデスクトップに作った」との回答） |
| 含める範囲 | **ゲートウェイ等も含む**（サーバー一式＋Companion Mod＋MediaGateway / MapGateway / EconomyProposalWorker の別プロセスと設定雛形。秘密設定は含めない） |
| ワールド/DB/接続設定 | **新規ワールド・新規DB・既定設定**（秘密情報は含めず、Discord 等は空/無効のまま起動可能に） |
| ビルド基準 | **現行 main 全モジュール**（`6509c10b` / B-284 まで。FuguLife・FuguTV を含む。追加調査後、FuguBlocks は完全除外で確定） |

---

## 2. 現行コード調査結果

### 2.1 既存の本番/検証ステージとの関係

- `distribution/scripts/stage-prod-26.2.ps1`（2134 行）は本番/検証スロット向けで、以下に強く結合しているため **β用にはそのまま流用しない**（既存ファイルは一切変更しない）:
  - `Assert-StageTargetIdentity` / `Resolve-FuguTargetIdentity` が未登録パスを `UNKNOWN_REFUSED` で拒否する。
  - B-221 W2-C の `.fugu-infra` / maintenance / controller desired-state / generationId / HWM ロック / preflight 証跡が必須。
  - `start.bat` はモノレポ内の `distribution/patchnotes-site`（knt5.com + tunnel）を起動し、`$Root` 絶対パスを埋め込む。
- 新しい専用スクリプト `distribution/scripts/stage-beta-26.2.ps1` を**新規追加**し、β専用の独立・ポータブルな配備を行う。既存の `stage-prod-26.2.ps1` / `pins.json` / 本番・スロットには触れない。

### 2.2 プラグインモジュール一覧（`plugin.yml` または `paper-plugin.yml` を持つ = 32。うち FuguBlocks はβ完全除外で採用 31）

| JAR 名 | Gradle モジュール | 備考 |
|---|---|---|
| FuguCore.jar | fugu-core-plugin | stage-prod 対象 |
| FuguAuction.jar | fugu-auction | 〃 |
| FuguBags.jar | fugu-bags | 〃 |
| **FuguBlocks.jar** | **fugu-blocks** | **stage-prod 未対応。βでは完全除外（ユーザー確定・§2.5）** |
| FuguCombat.jar | fugu-combat | 〃 |
| FuguCommandHub.jar | fugu-command-hub | 〃 |
| FuguCooking.jar | fugu-cooking | 〃 |
| FuguCrafting.jar | fugu-crafting | 〃 |
| FuguDiscordHub.jar | fugu-discord-hub | 〃 |
| FuguEnchantBridge.jar | fugu-enchant-bridge | 〃 |
| FuguFishing.jar | fugu-fishing | 〃 |
| FuguGacha.jar | fugu-gacha | 〃 |
| FuguHoldings.jar | fugu-holdings | 〃 |
| FuguJobsBridge.jar | fugu-jobs-bridge | 〃 |
| FuguJukebox.jar | fugu-jukebox | 〃 |
| **FuguLife.jar** | **fugu-life** | **stage-prod 未対応（今回追加）** |
| FuguLounge.jar | fugu-lounge | 〃 |
| FuguMap.jar | fugu-map | 〃 |
| FuguMarket.jar | fugu-market | 〃 |
| FuguMediaBridge.jar | fugu-media-bridge | 〃 |
| FuguMinionBridge.jar | fugu-minion-bridge | 〃 |
| FuguMobBridge.jar | fugu-mob-bridge | 〃 |
| FuguPlayerUx.jar | fugu-player-ux | 〃 |
| FuguPotions.jar | fugu-potions | 〃 |
| FuguProposalBridge.jar | fugu-proposal-bridge | 〃 |
| FuguRaid.jar | fugu-raid | 〃 |
| FuguRpg.jar | fugu-rpg | 〃 |
| FuguSignShop.jar | fugu-sign-shop | 〃 |
| FuguSoundboard.jar | fugu-soundboard | `paper-plugin.yml` 形式 |
| FuguTrade.jar | fugu-trade | stage-prod 対象（`plugin.yml`） |
| FuguTv.jar | fugu-tv | stage-prod 対象（`plugin.yml`） |
| FuguVillagerBridge.jar | fugu-villager-bridge | stage-prod 対象（`plugin.yml`） |

- 別プロジェクト成果物: `FuguCompanion.jar`（`fugu-companion-fabric`）、`FuguMapGateway.jar`（`fugu-map-gateway`）、`FuguMediaGateway.jar`（`fugu-media-gateway`）、`FuguEconomyProposalWorker.jar`（`fugu-economy-proposal-worker`）。
- `fugu-blocks` は `FuguBlocks` 単体 JAR（`blockgen-worker` を内包する Gradle 構成）。

### 2.3 外部プラグイン / 固定アーティファクト

- `distribution/artifacts/`（git 管理外・ローカル固定済み。`distribution/artifacts.lock.json` に SHA 記載あり）:
  - `paper-26.2-87.jar`（Paper 26.2-87）
  - `VaultUnlocked-2.20.2.jar` / `LuckPerms-Bukkit-5.5.65.jar` / `PlaceholderAPI-2.12.3.jar` / `TAB.v6.1.0.jar`
  - `DiscordSRV-Build-1.30.5.jar` / `LevelledMobs-4.5.3.2-b159.jar`
  - `CMILib1.5.9.6.jar` / `Jobs5.2.6.6.jar` / `AxMinions-1.0.20-all.jar`
- `bettermodel-3.4.1-paper.jar`（`distribution/artifacts/` と `distribution/third-party/` の両方に存在・同一サイズ。git 管理外）:
  - B-190 の 3D ボス表現が BetterModel 3.4.1 前提。設定シード `distribution/configs/bettermodel/models/`（`.bbmodel`＋`.png` 17 ファイル、git 管理）も既存。
  - stage-prod は新規ターゲットに BetterModel を配置しないが、検証スロットの一部は既存配置で動作している。βでは「全モジュール＋3D ボス込みの構築物」として BetterModel を同梱する。
- 同梱しないもの: `QuickShop-Hikari`（StageS6 は歴史的フォールバック・本番不使用）、`ViaVersion`/`ViaBackwards`（lock 上 `TEST_ONLY`）、MythicMobs（B-110 で削除済み・jar なし）、旧スロット手動配置の GSit/BottledExp/AuctionHouse 等（現行 main の配備対象外）。

### 2.4 設定シード / リソースパック / ゲートウェイ

- 既存 `stage-prod` が非本番向けに実施している配置を踏襲する:
  - 設定シード: `FuguCore/config.yml`、`FuguMap/config.yml`、`FuguTv/config.yml`、`FuguAuction/config.yml`、`FuguVillagerBridge/traders.yml`、`TAB/groups.yml`、`LevelledMobs/rules-fugu-day.yml`＋`merge-levelledmobs-rules.ps1` による `rules.yml`、`AxMinions/config.yml`＋`minions/*`（`seller.yml` は削除）、`BetterModel/models/*`（新規）。
  - リソースパック 5 種を隔離ビルドして配置: `FuguGachaTickets.zip` / `FuguLounge3D.zip` / `FuguCooking3D.zip` / `FuguPotions3D.zip` / `FuguUnifiedPack.zip`＋`FuguUnifiedPack.manifest.json`。`resourcepacks/` と `media-gateway/packs/`（Lounge・Potions・Unified＋manifest）の両方へ。
  - ゲートウェイ: `media-gateway/`（jar＋`start-gateway.bat`＋`media-gateway.secret.example`＋`discord-webhook.url.example`）、`map-gateway/`（jar＋`start-map-gateway.bat`＋secret example 3 種）、`ai-worker/`（jar＋`start-worker.bat`＋`proposal-secret.txt.example`＋`typesafe-api-key.txt.example`）。
  - **秘密情報は一切同梱しない**: `*.secret` / `*.url` / `*api-key*.txt` / `proposal-secret.txt` の実ファイルは作らない。ゲートウェイの `start-*.bat` は未設定時に終了する既存仕様を維持。
- `server.properties` 既定値（stage-prod の既定テンプレートと同一）: `online-mode=false`, `max-players=20`, `spawn-protection=0`, `motd=Fugu 26.2`, `server-port=25565`, `view-distance=10`, `simulation-distance=8`。`eula.txt` は `eula=true`。
- `FuguCore` 既定 `companion-required: true`（Companion 必須）。`FuguLife` 既定 `verification-fixture: false`。`FuguMap` 既定 `gateway.production: false`・`secret-file: map-gateway.secret`。
- 対象ディレクトリ `C:\Users\12100f\Desktop\26.2 beta` は現在空（0 件）。**新規ワールド/DB は初回起動時に Paper が生成**する前提とし、ステージ時点ではワールド/DB/ログを含めない。

---

## 2.5 起動スモークで判明した追加事項（2026-12-19・実装中に反映）

1. **FuguCore 独立起動の条件（重要）**: 既定 `controller/desired-state.json` が無い新規ターゲットでは `ControllerBootGate` が `MAINTENANCE` 判定となり、`economy/Vault/login-reward` が無効化される（Jobs も Vault Economy 不在エラー）。また `claim-proofs.external-ledger-path` 未設定だと claim/confirm/prune/link が OFF になる。→ β配備で以下をシードする:
   - `controller/desired-state.json` = `{"deploymentId":"deploy-s3-paper-26.2-87","controlEpoch":1,"desiredState":"ACTIVE"}`（FuguCore 既定 config の `deployment-id`/`control-epoch` と整合）
   - `plugins/FuguCore/config.yml` の `claim-proofs.external-ledger-path` を配備先の外側（兄弟フォルダ）`../fugu-core-ledger-beta/restore-ledger.jsonl` に設定（`ExternalRestoreLedgerStore.isExternalPath` は deploymentRoot 外であることを要求。相対パスはサーバールート基準で解決される）。台帳フォルダは初回起動時に自動作成。
2. **FuguBlocks の扱い（ユーザー確定: βから完全除外）**:
   - 現行 `FuguBlocks` は `FuguBlocksConfig` が「隔離検証専用モード」以外の起動を拒否し、多数の必須設定・HMAC/上流 drain/preflight 証明・Core/Blocks 検査コピー・worker/gateway を要求する。
   - さらに Wave 2 の共存ゲート `CoexistenceGate.DENIED_COPRESENCE_PLUGINS = [FuguSignShop, FuguEnchantBridge, FuguCombat]` により、これら主要 3 プラグインが有効な通常サーバーでは FuguBlocks は仕様上必ず HALTED する（共存解禁は Wave 4 未実装）。
   - ユーザーへ再確認し「**完全に除外**（ファイルも置かない）」で確定（2026-12-19）。βの Fugu プラグインは **31 本**（32 - FuguBlocks）。`plugins/*.jar` は 31 Fugu＋外部 9＋BetterModel = **41 本**。
3. **BetterModel `build.zip`**: 起動直後は FuguRpg が `plugins\BetterModel\build.zip` 未生成警告を出すことがあるが、BetterModel が起動中に生成し、FuguRpg は再試行で読み込む（スモークで `hunt pack bytes=2398090` を確認済み）。2 回目起動も検証する。
4. **秘密未設定時の想定ログ**: DiscordSRV の BotToken 未設定 ERROR、FuguDiscordHub の link gate FAIL-OPEN 通知、FuguMediaBridge `DEV_SECRET_REFUSED`、FuguProposalBridge `SECRET_FILE_MISSING` は、秘密を同梱しない本パッケージでは想定どおり（プラグインは安全側で無効/待機）。README に明記する。FuguBlocks 除外後は `FuguBlocks config rejected` は出ない。

---

## 3. 設計方針（新規スクリプト）

### 3.1 `distribution/scripts/stage-beta-26.2.ps1`（新規・PowerShell 5.1・ASCII のみ）

- パラメータ:
  - `-Target <path>`: 既定は `[Environment]::GetFolderPath('Desktop')` 配下の `26.2 beta`。明示指定可。
  - `-SkipBuild`: 既存の worktree ビルドキャッシュを使う場合のみ。
- 事前ガード（すべて配置前に拒否）:
  - 対象がリポジトリ配下・本番パス（`26.2 - ` 始まり/`コピー` バイト検出）・`Desktop\26.2`（slot-1）・`%LOCALAPPDATA%\fugu-verify\slot-*`・`distribution/client-installer`・`secrets` 配下なら拒否。
  - 対象が存在して空でない場合は拒否（新規ワールド前提・既存上書き禁止）。存在しない場合は作成可。
  - `distribution/artifacts.lock.json` の `localPath` 付きアーティファクトを全件 SHA-256 検証（不一致で中断）。
  - 秘密ファイル（`secrets/`・`*.secret`・webhook URL・API キー・`ai-worker/` 実体）は読取・コピー・ログ出力しない。`pins.json` は触れない。
- ビルド: `$Root` の worktree 用ビルドルート（`Get-FuguBuildRoot`）へ、31 プラグイン＋Companion＋MapGateway＋MediaGateway＋ProposalWorker＋コア依存を `gradlew :module:jar --no-daemon` で一括ビルド（`fugu-blocks` は含めない）。
- ステージング: 一時ディレクトリ（`%LOCALAPPDATA%\Temp\...`）にすべて構築・検証後、対象へコピー。途中失敗で対象に半端なファイルを残さない。
- 生成ランチャー:
  - `start.bat` / `start.ps1`: モノレポ参照・`.fugu-infra` ゲート・patchnotes/tunnel 起動を含めない。Java は `%JAVA_HOME%` → `C:\fugu-work\tools\jdk-25` → PATH の `java` の順で解決。JVM 引数は `fugu-paper-jvm.ps1` の `Get-FuguPaperJvmArgs(Line)` を流用。Paper は `-jar paper.jar --nogui`。
  - ゲートウェイ 3 本: 既存 `stage-prod` の引数・雛形を踏襲しつつ `.fugu-infra` ゲートと `$Root` 固定パスを除去し、Java 解決をポータブル化。実秘密は作らない。
- 生成物マニフェスト `fugu-beta-stage.json`: `sourceCommit`・`stagedAt`・`target`・全同梱物の `path`/`sha256`/`bytes`・`configSeeds`・`omissions`（秘密・ワールド・DB を含めない旨）。秘密パス/値は記録しない。

### 3.2 期待する最終構成（`26.2 beta`）

```
paper.jar, eula.txt, server.properties, start.bat, start.ps1, README.txt, fugu-beta-stage.json
controller/desired-state.json   (deploymentId=deploy-s3-paper-26.2-87, controlEpoch=1, desiredState=ACTIVE)
plugins/  (Fugu 31 JAR + 外部 9 種 + bettermodel-3.4.1-paper.jar = 41 JAR)
plugins/FuguCore/config.yml (claim-proofs.external-ledger-path="../fugu-core-ledger-beta/restore-ledger.jsonl"),
plugins/FuguMap/config.yml, FuguTv/config.yml, FuguAuction/config.yml,
plugins/FuguVillagerBridge/traders.yml, TAB/groups.yml, LevelledMobs/rules.yml + rules-fugu-day.yml,
AxMinions/config.yml + minions/*, BetterModel/models/*, FuguLife/config.yml
resourcepacks/ (5 ZIP + FuguUnifiedPack.manifest.json)
client-mods/FuguCompanion.jar
media-gateway/ (jar + start-gateway.bat + *.example + packs/)
map-gateway/ (jar + start-map-gateway.bat + *.example)
ai-worker/ (jar + start-worker.bat + *.example)
```

- 初回起動の副作用として配備先の兄弟に `fugu-core-ledger-beta/restore-ledger.jsonl`（claim-proof 外部台帳）が作られる（配備先の外側・fail-closed 要件）。2 回目起動でも台帳検証が通ることをスモークで確認する。

---

## 4. 検証方針

- ステージ結果のマニフェスト照合（全ファイル SHA-256）、JAR 本数（41）、秘密ファイル不在（`.example` のみ）を機械確認。
- FuguBlocks は仕様上除外（ユーザー確定）。`plugins/` に FuguBlocks 関連ファイルが無いことも確認する。
- 保護対象非接触の確認: `git status` に新規追加のみ、`pins.json`・本番ディレクトリ・既存スロットの変更なし。
- 単体テスト一式（全 Gradle モジュール `test`）を実行しログ保存（既知環境依存 2 件は既知として記録）。
- ステージ物の**ヘッドレス起動スモーク**: ASCII 一時コピー先でテスト専用ポート（25565 以外）に変更して Paper を起動し、`Done (` 到達・プラグイン有効化エラー 0（Fugu 系/BetterModel）・`FuguLife`/`FuguTv`/`FuguSoundboard`/`BetterModel` ロードと `FuguBlocks` 不在をログで確認。ログと要約を `docs/audits/2026-12-19-B-286-evidence/` に保存。実クライアント/ゲーム内操作の検証は本バッチでは実施しない（**未検証と明記**）。
- 独立パトロール 4 体（Ember 1.1 max ×3＋SubQ Savant 1.4 max ×1、Read-Only・対象限定）→ P0/P1 修正→再パトロール。
