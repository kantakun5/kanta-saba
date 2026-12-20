# B-311 検証記録: みんなでβテスト直前セットアップ（最新main統合パック反映・ショップ初回承認・公開/RP/Gateway/OP事前構成）

- **検証日**: 2026-12-20
- **対象バッチ**: [B-311-BETA-PRELAUNCH-SETUP.md](../batches/B-311-BETA-PRELAUNCH-SETUP.md)
- **設計メモ**: [2026-12-20-B-311-beta-prelaunch-setup-design.md](./2026-12-20-B-311-beta-prelaunch-setup-design.md)
- **基準コミット**: `7e027be4e6df76cbffea1cda3c677646746a3a0c`（`B-312`・`B-243d-2`・`B-310`・`B-309`・`B-308` 統合後最新 `main`）
- **証跡ディレクトリ**: `docs/audits/2026-12-20-B-311-evidence/`
- **Dot監査提出**: 受付ID `c83e0440690887c5415c41b03f42a4e74df65a56a9c4010ffdd6524a4e5d4598`（実装着手前に提出済み・静的文書判定返却済み）

---

## 1. 成果物と保護境界の確認

- **新規スクリプト（既存ファイル編集 0 件）**:
  - `distribution/scripts/configure-beta-runtime.ps1`（純粋 7-bit ASCII 違反バイト `0`・PowerShell 5.1 Parser 構文エラー `0`）
  - `distribution/scripts/test-configure-beta-runtime.ps1`（純粋 7-bit ASCII 違反バイト `0`・PowerShell 5.1 Parser 構文エラー `0`・人間 OP 名出現 `0`）
- **保護境界**:
  - 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、検証 `slot-1`（`Desktop\26.2`）、`%LOCALAPPDATA%\fugu-verify\*`、`distribution/client-installer/` 全体、`distribution/artifacts.lock.json`、本番 `secrets/` に未接触。
  - `distribution/client-installer/pins.json` SHA-256 は Stage 3 開始前・出力直後・完了後（および独立パトロール実測）とも `2445b0634f8e56064d6752fa5918a14dc73a0ff7cc395d79d8453dd05ea11e63` で完全不変（Stage 2 構築ログでも `pins verified 6 artifacts` を確認）。
  - 生成された内部共有シークレット 7 ファイルの値・ハッシュは標準出力・ログ・証跡 JSON・本記録のどこにも一切出力していない。

---

## 2. 単体自己テスト（`test-configure-beta-runtime.ps1`）

- **実行コマンド**: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-configure-beta-runtime.ps1`
- **ログ**: `docs/audits/2026-12-20-B-311-evidence/unit-test-run.log`（UTF-8 BOM なし・LF、終了コード `0`）
- **結果**: **7/7 全件 PASS**
  - `T01`: 両スクリプトの純粋 7-bit ASCII（違反 0 バイト）＆ PS 5.1 AST 構文検査（エラー 0 件）
  - `T02`: Fail-Closed 拒否 10 ケース（本番パス、`slot-1`、`slot-2`、リポジトリ、`distribution\client-installer`、`-AllowBeta` なし実ベータ、`-AllowBeta -OnlineMode:$false`、重複ポート、未ステージ空フォルダ、`world\session.lock` あり）すべて終了コード `2` で無書き込み拒否
  - `T03`: 未構成フィクスチャへの `-CheckOnly -Json` が終了コード `1`・`INCOMPLETE`・無書き込み
  - `T04`: 適用で終了コード `0`・UTF-8 BOM なし・`server.properties` 確定値（`function-permission-level=3` 保持含む）・9 プラグイン設定確定値・`AxMinions` `B-302` マイグレーション（`place-permissions: false`、`hooks.economy: custom`、非 seller 7 種×9 段階料金、`messages.yml` 日本語シード）・`purchase-orders.init-approval` 発行・内部共有シークレット 7 ファイル（≥32 文字、3 ペアバイト一致、出力への秘密値露出 0）・非ベータ時 `ops.json` 不生成・補助ファイル生成（`start-gateways.bat` / `check-beta-ready.bat` / `copy-luckperms-commands.bat` / `BETA-SETUP-GUIDE.txt` / `map-gateway.properties.example`）
  - `T05`: 適用後 `-CheckOnly -Json` が終了コード `0`・`ok=true`・`status=READY`・`proposalSecretSynced=true`・`axMinionsMigrated=true`
  - `T06`: 2 回目再実行の冪等性（終了コード `0`、シークレット 7 ファイルのバイト不変、`init-approval` 再発行なし）
  - `T07`: 片側シークレット欠落時の既存側からの同値復元（exit `0`）、および `proposal-secret.txt` / `media-gateway.secret` ペア不一致時の `SECRET_PAIR_MISMATCH` 拒否（exit `2`）

---

## 3. Stage 2: ベータ統合パック一時構築＆一時コピー 2 回連続起動・Gateway 疎通スモーク

- **証跡**:
  - `docs/audits/2026-12-20-B-311-evidence/stage2-pack-build.log`
  - `docs/audits/2026-12-20-B-311-evidence/stage2-client-pack-build.log`
  - `docs/audits/2026-12-20-B-311-evidence/stage2-smoke-boot1.log`
  - `docs/audits/2026-12-20-B-311-evidence/stage2-smoke-boot2.log`
  - `docs/audits/2026-12-20-B-311-evidence/stage2-smoke-result.json`
- **パック構築結果（`%LOCALAPPDATA%\Temp\opencode\` 配下）**:
  - サーバー束: 総ファイル **543 件**、`plugins/*.jar` **100 本**、`datapacks-seed/fugu_b243c_e1_overrides` **308 件**、`fugu-default-group-seed.commands` **71 コマンド**、`fugu-beta-stage.json`（`sourceCommit=7e027be4…`、`fileCount=542`）実ファイル SHA-256 不一致 `0`・欠落 `0`・実秘密 `0`。
  - βクライアント束: 総ファイル **16 件**、`mods/*.jar` **12 本**、`fugu-beta-client-mods.json`（`fileCount=15`、`modJarCount=12`）実ファイル SHA-256 不一致 `0`・欠落 `0`。
- **一時スモークコピー（`b311-stage2-smoke\server`、高番ループバックポート `35565/38787/38788/38790`、`-AllowBeta` なし＝人間 OP 名不使用）**:
  - `configure-beta-runtime.ps1` 適用 `CONFIGURED`（exit `0`）→ `-CheckOnly` `READY`（exit `0`、`opsCount=0`、`ops.json` 不在）。
  - `FuguMediaGateway`（`127.0.0.1:38787`）`/health` = **HTTP 200**、`FuguEconomyProposalWorker`（`127.0.0.1:38788`）`/health` = **HTTP 200**。
  - **Boot 1**: `Done` 到達（`297.5s`）、正常 `stop` 終了コード `0`、Enabling distinct **100 / 100 プラグイン**、`FuguBlocks` 出現 **0 件**、`Found new data pack` **13 件**（`file/fugu_b243c_e1_overrides` 含む）。
    - `FuguCore state=ACTIVE`、スモーク一時側外部台帳 `restore-ledger.jsonl` 自動生成（`1,306 bytes`、実 Desktop 側は不在維持）。
    - `B-309` 購入ジャーナル: `purchase-orders.init-approval` 消費（`true`→`false`）→ `purchase-orders.init-consumed`（`332 bytes`）＋ `purchase-orders.db`（`28,672 bytes`）＋ `.db.generation` 生成。
    - `BetterModel` `build.zip` 生成（`2,398,090 bytes`）、`FuguMediaBridge`・`FuguProposalBridge` 秘密読込有効化、`AxMinions` B-302 構成読込。
    - **MediaGateway `/packs/*` 配信照合（4 種すべて HTTP 200 ＆ SHA-256 完全一致）**:
      - `FuguUnifiedPack.zip`: HTTP `200` / `15,549,167 bytes` / SHA-256 一致 `true`
      - `nikillum.zip`: HTTP `200` / `2,398,090 bytes` / SHA-256 一致 `true`
      - `FuguLounge3D.zip`: HTTP `200` / `2,547,833 bytes` / SHA-256 一致 `true`
      - `FuguPotions3D.zip`: HTTP `200` / `23,594 bytes` / SHA-256 一致 `true`
      - ※ `FuguSoundboardPack.zip` は `custom/sounds.yml` にカスタム音声が取り込まれた時点で動的ビルド＆`media-gateway/packs/FuguSoundboardPack.zip` へミラー出力される仕様。
  - **Boot 2**: `Done` 到達（`48.9s`）、正常 `stop` 終了コード `0`、Enabling distinct **100 / 100 プラグイン**、既存 `purchase-orders.db` 再読込成功、外部台帳追記（`2,042 bytes`、`+736 bytes`）。
  - **エラーログ監査**: Boot 1 / Boot 2 とも `SEVERE` **0 件**、`/ERROR]` **5 行**（外部トークン未配置に伴う `DiscordSRV` 1 行・`FuguDiscordHub FAIL-OPEN` 1 行、および Paper 停止時の `InteractiveChat` 無効化・PacketEvents/非同期タスク Nag 計 3 行のみで、起動・機能阻害エラー 0 件）。
  - **後片付け**: 全プロセス終了・ポート非待受確認後に `b311-stage2-smoke`（および Stage 3 完了後に `b311-stage2-pack` / `b311-stage2-client-mods`）を削除済み。

---

## 4. Stage 3 手順A: 実ベータ（`C:\Users\12100f\Desktop\26.2 beta`）への退避付き反映＆事前構成

- **証跡**:
  - `docs/audits/2026-12-20-B-311-evidence/stage3-restage.log`
  - `docs/audits/2026-12-20-B-311-evidence/stage3-client-export.log`
  - `docs/audits/2026-12-20-B-311-evidence/stage3-apply-result.json`
- **実行前クリーン判定ゲート（Fail-Closed）**:
  - 稼働中のβ関連 Java / スクリプトプロセス `0` 件。
  - 既存ファイル `173` 件（`bb23ee91` マニフェスト `172` 件と `missing=0 / mismatch=0 / extra=0` で完全一致）。
  - `world*` / `fugu_hub` / `level.dat` = `0`、DB = `0`、`logs` = `0`、`session.lock` = `0`、`.example` 以外の実秘密 = `0`、兄弟 `Desktop\fugu-core-ledger-beta` = `false`（未起動クリーン確定）。
- **事前コールド退避**:
  - `%LOCALAPPDATA%\fugu-beta-backups\prestage-20261220-215448` へ全 `173` ファイルを退避し、台帳 `prestage-20261220-215448.ledger.json` と全件 SHA-256 一致（`missing=0 / mismatch=0 / extra=0`）を確認してから元フォルダ内をクリア。
- **最新 `main`（`7e027be4`）再ステージ＆βクライアントパック同梱**:
  - `stage-beta-26.2.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta" -SkipBuild` 終了コード `0`：`543` ファイル（プラグイン `100` JAR）、`fugu-beta-stage.json` 全 `542` 件 SHA-256 一致（`missing=0 / mismatch=0 / extra=0`）。
  - `export-beta-client-mods.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta\client-mods-beta" -SkipBuild` 終了コード `0`：`16` ファイル（Fabric 26.2 クライアント Mod `12` JAR＋設定 2 件＋README＋manifest）、全件 SHA-256 一致、`pins.json` 不変。
- **ランタイム事前構成（`configure-beta-runtime.ps1 -AllowBeta`）**:
  - 適用 `CONFIGURED`（exit `0`）→ `-CheckOnly -AllowBeta` `READY`（exit `0`、`ok=true`）。
  - `opsCount=5`（`ops.json` 5 名 level 4）・`whitelistCount=5`（予備 `whitelist.json` 5 名）、`initApprovalState=present`（`purchase-orders.init-approval` 発行済み）、内部共有鍵 7 ファイル（各 `65 bytes`・UTF-8 BOM なし・3 ペアすべてバイト完全一致）、`axMinionsMigrated=true`、補助ファイル 5 点（`start-gateways.bat` / `check-beta-ready.bat` / `copy-luckperms-commands.bat` / `BETA-SETUP-GUIDE.txt` / `map-gateway/map-gateway.properties.example`）生成済み。
  - 最終ファイル内訳: **計 591 ファイル**（サーバー束 `543` ＋ `client-mods-beta` `16` ＋ 新規シード `config.yml` `7` ＋ `AxMinions/messages.yml` `1` ＋ `AxMinions` マイグレーション世代バックアップ `9` ＋ 内部共有シークレット `7` ＋ `purchase-orders.init-approval` `1` ＋ `ops.json`/`whitelist.json` `2` ＋ 補助バッチ・ガイド `5`）。
  - **未起動クリーン維持確認**: `world*` / `level.dat` = `0`、DB = `0`、`logs` = `0`、`session.lock` = `0`、`Desktop\fugu-core-ledger-beta` = `false`。

---

## 5. 独立パトロール結果（4 体並列・Read-Only・自己検証なし）

| パトロール | モデル | 分担範囲 | 判定 | 指摘件数 |
|---|---|---|---|---|
| パトロール A | `opencode-go/muse-ember-1.1#max` | 7-bit ASCII・PS 5.1 AST・Fail-Closed 保護ガード・秘密非露出・単体テスト網羅性 | **PASS** | `P0=0 / P1=0 / P2=0 / P3=5` |
| パトロール B | `opencode-go/muse-ember-1.1#max` | 実ベータ `Desktop\26.2 beta` 配備実体（591 件）・確定設定値・秘密ペア一致・未起動クリーン・退避台帳照合 | **PASS** | `P0=0 / P1=0 / P2=0 / P3=0` |
| パトロール C | `opencode-go/muse-ember-1.1#max` | Stage 2 スモーク証跡・生ログ実体・4 段階リリース規律・秘密混入ゼロ・未検証範囲の正直性 | **PASS** | `P0=0 / P1=0 / P2=2 / P3=4` |
| パトロール D | `opencode-go/subq-savant-1.4-free#max` | 異種モデル横断：セキュリティ不変条件・境界/冪等性・バッチ整合・保護対象無傷監査 | **PASS** | `P0=0 / P1=0 / P2=2 / P3=6` |

- **非ブロッキング改善メモ（P2/P3・今後の堅牢化候補）**:
  - `-CheckOnly` モードでの設定値不変条件（`online-mode=true` / `companion-required: true` / `production: true` 等）の読戻し検証追加、および人間 OP 出力条件への実ベータパス一致判定追加
  - 一時オフラインスモーク実行時の `server-ip=127.0.0.1` 明示指定

---

## 6. 未検証事項（明記）

以下は本バッチのヘッドレス・ループバック事前構成のスコープ外であり、**未検証**である。

- 実クライアント（`client-mods-beta` 12 Mod 導入 Fabric 26.2）からの実ログイン・ゲーム内操作・UI 描画・スクリーンショット Visual QA
- Playit 公開トンネル（`atoms-buy.tun.ply.gg` / `http://practically-terrier.tun.ply.gg:58136`）越しの外部回線からの接続・RP ダウンロード実測
- 手動配置する外部秘密（`DiscordSRV` BotToken、`media-gateway/discord-webhook.url`、`map-gateway/discord-oauth.secret` & `map-gateway.properties`、`ai-worker/typesafe-api-key.txt` / `sarashina-api-key.txt`、`plugins/FuguDiscordHub/kimi-api-key.txt`）投入後の外部サービス実連携
- ユーザーの初回 `start.bat` 起動（`Done` 到達）後に `copy-luckperms-commands.bat` で Paper コンソールへ貼り付ける LuckPerms `default` グループ 71 権限の実投入
