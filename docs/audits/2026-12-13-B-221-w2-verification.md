# B-221 Wave 2（G2A）検証証跡

## メタデータ（§5.3 必須項目）

| 項目 | 値 |
|---|---|
| **ゲート** | `G2A Wave 2`（`B-221b` MediaGateway 物理分離・HuntModelPack＋`B-221c` 世代配備/巻戻し・完全隔離インストーラ・ハーネス排他） |
| **検証日時 (UTC / JST)** | `2026-12-16T06:36:47Z` – `2026-12-16T06:40:34Z`（`2026-12-16 15:36–15:40 JST`、最終 G2A 実機実行。単体・静的試験は同日実施） |
| **`planSha256`** | `45ACEC48947968DB08530E379E4ACE1873F79BC8153E6272D075FBDCEC2F4484`（`docs/batches/B-221-IMPL-INFRA-FOUNDATION.md` 凍結原本・不変確認済み） |
| **`masterPlanSha256`** | `764920A51091F5788AC407DDD0BEE657D8BEF0A08A16168F2FA15412BEA85246`（`docs/ops/INFRASTRUCTURE-MASTER-PLAN.md` 凍結原本・不変確認済み） |
| **`commitSha`（基線）** | `8f756b6ddd9fa69cb69b860b9e4efb4e591ee41a`（ブランチ `feat/b221-infra-impl`、worktree `wt-b221-infra-impl`。変更は未コミット、`main` 未変更） |
| **`runId`** | `g2a-stage-1` / `g2a-stage-2` / `g2a-rollback-1` / live1・live2（isolated slot-3 copy） / `installer-v1.0.6-isolated` / `four-tree-recheck` |
| **`coordLeaseId`** | `lease-6c6a1bf436ad`（owner=`ses-b221-infra`、resource=`verify-server`、slot=`slot-3`。`before-rename` / `after-isolate-target` / `after-stage-1` / `after-installer-isolated` / `after-live-1` / `after-stage-2` / `after-live-2` / `after-rollback` の 8 時点で継続所有を実測確認後、解放済み） |
| **`targetClass`** | 合成隔離検証専用（`slot-3` 原本を一時退避し複製したコピーで実行。実 `slot-3`・`slot-1`・本番・実トンネルには非接触。実行後 `slot-3` 原状復帰・退避物削除を確認） |
| **`preState` → `postState`** | stage-1: LEGACY_ADOPT（合成コピー）→ MANAGED / stage-2: MANAGED → MANAGED / rollback: MANAGED → MANAGED / live1・live2: 起動・停止（arm 既定閉鎖） |
| **復元完了・配備判定** | **PASS**（`stage→live` 2 回連続＋`rollback`＋3 パック系統実機確認＋G2A 全体 4 ツリー差分 0） |
| **本番・`slot-1`・`pins.json` 非接触** | 確認済み（`pins.json` / `distribution/packwiz/**` / `distribution/patchnotes-site/**` / `distribution/resourcepack` tracked 4 ZIP は無変更。本番 `Desktop\26.2 - コピー`・`slot-1` `Desktop\26.2`・Gateway/playit 設定・`.cloudflared` 非接触） |

---

## 1. 自動テスト・静的ゲート証拠

| # | 検証項目 | コマンド | 結果 |
|---|---|---|---|
| ①-a | MediaGateway 単体（新規・更新 4 テスト含む） | `.\gradlew.bat :fugu-media-gateway:test :fugu-rpg:test --rerun-tasks --no-daemon` | **BUILD SUCCESSFUL / media-gateway 117 tests・failures=0・errors=0**（`JukeboxListenerIsolationTest` 12、`JukeboxGatewayTest` 15、`BlockTextureGatewayIntegrationTest` 6、`MediaGatewayViewEndpointTest` 1） |
| ①-b | fugu-rpg 単体（`HuntModelPackTest` 含む） | 同上 | **rpg 161 tests・failures=0・errors=0**（`HuntModelPackTest` 10） |
| ①-c | B-219 既存 3 パック系・Core 単体（無変更モジュール） | `.\gradlew.bat :fugu-core-plugin:test :fugu-gacha:test :fugu-lounge:test :fugu-potions:test --rerun-tasks --no-daemon` | **BUILD SUCCESSFUL**（core-plugin 133 / gacha 161 / lounge 412 / potions 59、全 0 fail。旧個別 HTTP 抑止・Lounge/Potions standalone フォールバック含む） |
| ②-a | ネットワークパック実プロセス試験 | `node distribution/scripts/test-b221b-network-pack.mjs` | **PASS（56 checks / 0 fail）**（別受入 A/B、CLI 行 1〜10、Soundboard 3 者 SHA、Cloudflare テンプレート回帰） |
| ②-b | セキュリティスモーク（無変更実行） | `powershell -NoProfile -ExecutionPolicy Bypass -File distribution/scripts/security-smoke.ps1` | **SECURITY SMOKE PASS**（実行主体: 指揮官。固定ポート起動を伴うため R3 パトロールは再実行せず結果を受理。`security-smoke.ps1` は `git diff` 0 行） |
| ③ | stage/rollback/controller スイート | `node distribution/scripts/test-stage-epoch-rollback.mjs` | **ALL 36 TESTS PASSED**（Step 0〜4、5 起動口ゲート、重複 JAR 清掃、change-set 有り単独 Controller 完走、非 managed 実効設定の世代感度、Jukebox URL 10 ケース、保全資格情報マスク、パック隔離、rollback 再開 removed 検証、sqlite-ops YAML 回帰） |
| ④ | インストーラ・ハーネス隔離スイート | `node distribution/scripts/test-b221c-installer.mjs` | **All 15 tests passed**（旧 gacha 呼出し廃止、`-OutputBaseDir` 双方向拒否・隔離、同梱型別ハッシュ、JAR 双方清掃、同版異物 `VERSION_ARTIFACT_MISMATCH`/`BASELINE_MANIFEST_MISSING`、`-SkipDownload` 基線、fixture 4 ツリー差分 0、ハーネス機能テスト 7 系統） |
| ⑤ | Wave 1 回帰（バックアップ/復元・プリフライト） | `node distribution/scripts/test-b221a-backup-restore.mjs` / `node distribution/scripts/test-b221e-preflight.mjs` | **54/54 PASS** / **375 passed, 0 failed** |
| ⑥ | 実機 `slot-3` G2A ドライバ | `node <TempOpencode>\run-b221-g2a-slot3-verify.mjs` | **overall PASS**（§5 詳細、`b221-g2a\report.json`） |
| ⑦ | `verify-slots-init -Refresh` 隔離機能検証 | `node <TempOpencode>\run-b221-g2a-verify-slots-fn.mjs` | **PASS**（fresh init ポート書換え、`-Refresh` 後も宛先 `.fugu-infra/instance-bootstrap.json` 保持・source `.fugu-infra` 非コピー・stale 除去・`MANAGED` 維持） |

---

## 2. 別受入 A（既定閉鎖）／別受入 B（専用入口有効化）

| 受入 | 検証内容 | 証拠 | 判定 |
|---|---|---|---|
| **A: 既定閉鎖（`:8787`）** | `/v1/jukebox`・`/v1/jukebox/`・`/v1/jukebox/audio/*`・`/v1/jukebox/cover/*`・POST が常時 `404 {"ok":false,"code":"JUKEBOX_PATH_ISOLATED"}`。`/health` は `jukebox:false, jukeboxMode:"disabled"`。一般 `/packs/*`・`/v1/token` 非拡大。`--production` 有無に非依存。CLI 10 行決定表（Row1〜10）・`jukeboxPortProvided` と `-1` センチネル・`FUGU_REQUIRE_PRODUCTION=="1"` 完全一致・Row10 製品 CLI 拒否 | `:fugu-media-gateway:test` 117、`test-b221b-network-pack.mjs` PASS 56 checks、`security-smoke.ps1` PASS、G2A live1/live2 `/health` `ok=true/jukebox=false/jukeboxMode=disabled` ＋ `/v1/jukebox`・`/v1/jukebox/audio/<64hex>` 404 | **PASS** |
| **B: 専用入口有効化時** | `:8787` `/health` `jukebox:true, jukeboxMode:"split-loopback"` ＋ `/v1/jukebox/*` 404。専用 `127.0.0.1:<jukeboxPort>`（実 `HttpServer.getAddress()` が loopback・非ループバック接続拒否を実測）で audio/cover `200`/HEAD/Range `206`・無認証 `401 NO_TOKEN`・`_probe` `400 BAD_HASH`・`/v1/jukebox` `/health` `/v1/token` `/packs/*` `/v1/assets/*` POST `404`・正規トークン動作。外部/ローカル解決後 URL 交差検証と Cloudflare `jukebox.knt5.com` コメントテンプレート確認 | `JukeboxListenerIsolationTest`（split 実 HTTP・loopback 実測）、`test-b221b-network-pack.mjs` 受入 B 群 56 checks、`test-stage-epoch-rollback.mjs` test 33（stage Jukebox URL 10 ケース）、Cloudflare 回帰（`^/map(/.*)?$`→`:8789` 対称ペア維持・`jukebox.knt5.com` は `http_status:404` より前で非アクティブ・active ingress 9 件不変） | **PASS**（ローカル隔離実測のみ。外部音声公開・DNS/Tunnel 反映・`b165-jukebox-sync.mjs` GATEWAY 対応は別承認/別バッチで未実施） |

- 旧同居 legacy は製品 JAR から実体除去（`startServer` が `allowLegacySharedJukeboxForTestOnly=true` を `LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCT` で fail-closed 拒否、メインは常時 404、`/health` は disabled/split のみ）。`ServerConfig` の述語・互換コンストラクタ・`with*` 保持・`.withSplitJukebox` は凍結 §3.6 どおり維持し、製品 API に `withLegacySharedJukeboxForTestOnly` は存在しない。Row10 拒否コード `LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCT_CLI` を `docs/ops/MEDIA-GATEWAY-PLAYIT.md` に明文化。
- `servePack` は欠落プローブ専用枠（120/10s、stream 枠 10/10s・2/client・8 global とは別）を持ち、チャネルを開かない存在確認の後、欠落は stream 枠を消費せず、既存パックは admission 通過後にのみ `openSafePackFile` で再解決・オープン。30 連発欠落後も valid パック 200、active deny 時は未オープン、を実テストで確認。

---

## 3. パック 3 系統の個別確認

| 系統 | 確認内容 | 実測値・証跡 | 判定 |
|---|---|---|---|
| **B-219 静的統合パック** | 隔離 `build-unified-resourcepack.ps1` と stage 隔離ビルド→ターゲット `resourcepacks/FuguUnifiedPack.zip`・`media-gateway/packs/FuguUnifiedPack.zip`・`FuguUnifiedPack.manifest.json`（両ディレクトリ同一バイト）・MediaGateway `/packs/FuguUnifiedPack.zip` の 4 者 SHA-256 一致＋buildId。ここでの manifest 宣言 sha256 は manifest が記録する **ZIP 本体の sha256**（manifest ファイル自身の SHA-256 ではない）。既存旧個別サービス抑止/フォールバック試験（core-plugin/gacha/lounge/potions 無変更）PASS | live1: buildId `unified-36ba54c2a07e5902` / manifest 宣言 sha256 `36ba54c2a07e5902b6a95d92db83396bb71cc6d224461f5313855644af353020`（manifest 宣言値・resourcepacks ZIP・media-gateway packs ZIP・HTTP の 4 者一致）。live2: buildId `unified-df3fb76461a8ed39` / SHA-256 `df3fb76461a8ed396b9c936a5b8a33455ef7d91268b4b8cb4a41a7b7644ca3a6`（4 者一致。ZIP 内容は同一だがビルド時刻依存で live1 とは別ハッシュ）。 | **PASS** |
| **Soundboard 動的パック** | 実際に起動した `FuguSoundboard` プラグインの内蔵 HTTP（slot-3 設定 `custom-pack.http-port: 8367`、`/FuguSoundboardPack.zip`）≠ミラーファイル `media-gateway/packs/FuguSoundboardPack.zip`≠MediaGateway `/packs/FuguSoundboardPack.zip` の 3 者 SHA-256 一致（ライブ 2 回）。`test-b221b-network-pack.mjs` は合成 built-in で不一致検出・復旧・不在 404 も検証（環境変数で実物 built-in 指定可） | 3 者すべて SHA-256 `8d197e16707170da0d028c694f65937cc24e6ff2728fd83bdca6f448ca910172`、524,870 bytes、live1/live2 双方 | **PASS** |
| **Hunt 動的パック** | 実 `FuguRpg` プラグイン＋BetterModel 実物でミラーモード起動。事前 `plugins/BetterModel/build.zip`（SHA `9e72368720848802afd88ceb0403fae8411b23f2cd66246e24561560a6accd79`, 2,481,570 bytes）→ミラー `media-gateway/packs/FuguHuntBossPack.zip`→Gateway `/packs/` 200 の SHA 一致、ログ `hunt pack mirror url=http://127.0.0.1:8787/packs/FuguHuntBossPack.zip`（末尾 `/` 除去）。live2 で `build.zip` 破損＋既存ミラーありの状態で起動→ミラー削除・Gateway 404・ログ `BetterModel pack mirror source invalid` を確認。2×2 キー確定表、port 範囲外無効化、Target 内外パス、ZIP 検証・原子ミラー、BetterModel 不在時ミラー削除を単体で検証（`resolveTargetRoot` 相対 dataFolder 対応含む） | live1 mirror/gateway/source SHA 一致 `9e723687…`。live2 `huntFailClosed {mirrorDeleted:true, gatewayStatus:404, failClosedLogVerified:true}`。`HuntModelPackTest` 10 件 PASS。 | **PASS** |

- 注意: 計画 §3.6 の Soundboard 既定例 `8167` は slot-1 系既定値であり、検証に用いた合成 `slot-3` 設定の実効値は `8367`（`verify-slots-init` のスロット別割当どおり）。実際の待受ポートを設定から読み取って検証した。

---

## 4. 配布 ZIP・ビルド JAR・実クライアント適用の 3 証拠分離

| 証拠種別 | 実績 | 状態 |
|---|---|---|
| **配布 ZIP ハッシュ（隔離候補生成）** | `build-client-installer.ps1 -OutputBaseDir <isolated> -SkipBuild -SkipDownload -SkipSiteCopy -InstallerVersion 1.0.6` → 隔離 `site-preview/downloads/FuguClientInstaller-1.0.6.zip` SHA-256 `f94f1791c84a0f4fdd8dc7077a16df6666a7e735c1553819a9b1ba1146bc9c0a`、`latest.json` installerVersion 1.0.6、`installer-manifest.json` companion filename `FuguCompanion-0.1.0-S9.jar`（別時刻の clean 再検証ビルドは別隔離先で `6dc092b9…`。同一バージョンでも ZIP はビルド時刻依存で別ハッシュになるため混同しない。いずれも公開先・リポジトリ非書込み）。`pins.json` / `version.json` / `releases.json` / `distribution/packwiz/**` / 公開先は無変更 | **隔離生成のみ PASS（G2B 未実施・公開なし）** |
| **ビルド JAR ハッシュ** | `FuguCompanion-0.1.0-S9.jar` SHA-256 `51ef500791e337b5e376c623fa9fab3e297c8559c03a094e6c88693834232742`（隔離 installer ログ）、MediaGateway/RPG は `:fugu-media-gateway:test` 117 / `:fugu-rpg:test` 161 のビルド成果で検証。stage 生成 5 起動口 bytes 記録（start.bat 1624 / start.ps1 1642 / start-gateway.bat 1825 / start-worker.bat 1571 / start-map-gateway.bat 2642） | **PASS（テスト・隔離生成まで）** |
| **実クライアント適用** | Minecraft 実クライアントでのパック配信・適用・スクリーンショット確認は未実施（本 Wave は技術線 G2A のローカル隔離のみ） | **未検証（§5.2 に従い正常確認に混入しない）** |

---

## 5. G2A 実機検証（合成隔離 `slot-3` コピー）

実行: `run-b221-g2a-slot3-verify.mjs`（`b221-g2a\report.json`）。`slot-3` 原本は退避・コピー上で実行し、終了時にコピー削除・原本復帰・リース解放を確認。

### 5.1 継続所有・epoch・proof 連鎖

- `lease-6c6a1bf436ad` を 8 チェックポイントで所有確認（すべて `ok=true`, owner=`ses-b221-infra`）。終了時 `slot3Restored=true`, `leaseReleased=true`。
- 基線 epoch（合成コピー既存 `desired-state.json`）= 8。
- **Run 1（`g2a-stage-1`）**: `stage-prod-26.2.ps1 -Target slot-3 -SkipCoord -StageS5 -StageS6F -StageNext -StageS9 -StageS10 -BackupRoot <temp> -InitializeInfraState -RunId g2a-stage-1` → exit 0。Step1 閉鎖→配置→Step3 controller→Step4 開門、`controlEpoch=9` / HWM `COMMITTED epoch=9` / `desiredState=ACTIVE` / `maintenanceState=CLEAR` / `pre-state.json` 保存 / `proof-history/9.json` 保存・`lastProofSha256=978afd725486422d5fd391e2a07d8817b97399efcfee9895b268153d3acd46db`。
- **Run 2（`g2a-stage-2`）**: 同一 `-BackupRoot`（`-SkipBuild`）→ exit 0、`controlEpoch=10` / HWM `COMMITTED epoch=10` / `ACTIVE` / `CLEAR` / `proof-history/10.json`・`lastProofSha256=b989f7b5df2e696c74997b61490fc0816a9db74fb25c42e875f0083a59cd9b65`（単調進行）。
- **配布/巻戻し（`g2a-rollback-1`）**: `rollback-26.2.ps1 -Target slot-3 -BackupRoot <temp> -RunId g2a-rollback-1` → exit 0、`controlEpoch=11` / HWM `COMMITTED epoch=11` / `ACTIVE` / `CLEAR` / `proof-history/11.json` 保存。バックアップ元 `plugin-backups/stage-20261216-...`。`quarantineDirExists=false`（0 件）は、live2 の外部安全措置で stage-2 が配置した Discord 2 JAR を起動前に `.g2a-off` へ退避しており、rollback 時点で `created` 対象実体が存在しなかったため。quarantine 移動の正常系は `test-stage-epoch-rollback.mjs` test 21 等で隔離検証。
- 生成 5 起動口すべてに `.fugu-infra` ゲート（`maintenance.flag`/`maintenance.lock.json != CLEAR`/`op.lock`）が存在し、`maintenance.flag` 設置時の負対照で **stage1・stage2 とも 5/5 が exit 1・`FUGU_INFRA_CLOSED`・Paper 非起動**（検証スクリプト内の判定記録。生 stdout の別ファイル保存はなし）。既定 `start-gateway.bat` に `--jukebox-port`/`--jukebox-root` なし（既定閉鎖）。
- **保全資格情報マスク**: stage1/stage2/rollback の `preserved/.../files/server.properties` で `rcon.password`・`management-server-secret`・`management-server-tls-keystore-password` がすべて `__RESUPPLY_REQUIRED__`（プレースホルダ）で保存され、実値非露出。ライブ target の `server.properties` は不変（テスト 34 で実証）。

### 5.2 ライブ起動とパック配線（同一世代）

- 隔離コピー上で実 Paper 26.2 サーバーを起動（`plugins` は stage 済み、外部通信防止のため DiscordSRV / FuguDiscordHub の JAR のみ `.g2a-off` へ退避、他は実プラグイン）。`Done` 確認後、生成済み `media-gateway/start-gateway.bat` で MediaGateway を起動（`:8787`）。
- live1・live2 の両方で `/health` `ok=true, jukebox=false, jukeboxMode=disabled`、`/v1/jukebox`・`/v1/jukebox/audio/<64hex>` 404 `JUKEBOX_PATH_ISOLATED`、§3 の 3 パック系統一致、§5.1 の Hunt fail-closed を確認。
- 外部音声・外部 Jukebox URL・実トンネル・実 Discord 接続は未使用（loopback のみ）。`Soundboard` の外部 public-base-url には接続せず、loopback 内蔵 HTTP を比較元とした。

### 5.3 G2A 全体 4 ツリー無変更（主証拠）＋隔離インストーラ

- 対象: `distribution/{client-installer,packwiz,patchnotes-site,resourcepack}`（無視ファイル含む）。アルゴリズム: 各ツリー全ファイルの `relPath|size|mtimeMs|sha256` を **JS `localeCompare` 順（Node/ICU 実行環境依存）** でソートし改行連結した SHA-256（`report.json.fourTreeWholeRun.algorithm` に明記。同一 Node 環境で独立再計算一致を確認済み）。
- **G2A 全行程（stage1→installer→live1→stage2→live2→rollback）の前後**で digest が一致: before = after = **`0e7073a78cd4f01a6c1b053bf76ca42a619ae00ffcf73e61726eaba01f976325`**、差分 **0**、件数 `client-installer 16 / packwiz 4 / patchnotes-site 32 / resourcepack 944`（`client-installer` 16 は G2A 実行前から配置済みの無視ファイル `payload/` ベースライン 3 JAR を含む。G2A 実行中は増減なし）。
- 同じ digest `0e7073a7…` は `four-tree-recheck.json`（G2A 後に隔離 installer を再実行した前後スナップショット）とも一致（diff 0）。`resourcepack` は 944 ファイル（旧 stage が生成した無視ファイル `FuguUnifiedPack.zip`/manifest は実行前に除去済みで、実行後もリポジトリには生成されない）。
- stage のパックビルドは `%TEMP%\fugu-stage-packs-<runId>-<pid>` へ隔離（単純 4 ビルダーは隔離コピー、統合パックは `-OutDir`）、リポジトリ `distribution/resourcepack` への書込み・旧 ZIP 読取ゼロ。統合 manifest はターゲット `resourcepacks/`・`media-gateway/packs/` へ同一バイトで連結し、管理パターンに追加済み。
- 隔離インストーラ候補生成（`-OutputBaseDir <temp>\installer-out`、`-SkipBuild -SkipDownload -SkipSiteCopy -InstallerVersion 1.0.6`）: exit 0、隔離 `latest.json` 1.0.6・ZIP 生成、リポジトリ 4 ツリー差分 0（step 内 digest `0e7073a7…` 前後一致）。`-SkipBuild` は `<IsoRoot>/build-root/fugu-companion-fabric/libs/` へ事前配置した読取専用 Companion スナップショットを使用。`TEMP/TMP`・`GRADLE_USER_HOME`・`FUGU_BUILD_ROOT`・`--project-cache-dir` は隔離根のみ。

---

## 6. 5 種証拠の分離記録（§5.2 準拠）

1. **①`VerifyOnly`（非起動完全性・負対照）**: `test-b221a-backup-restore.mjs` 54/54 PASS（正規表現・破損・未知・ReparsePoint・不正 epoch 等の負対照を含む）。W2 での W1-A 変更は `sqlite-ops.mjs` YAML パーサ補強と `infra-common.ps1` 再計算 1 箇所のみで、回帰 54/54 を再確認。
2. **②復元起動（単調 epoch＋Guard）：** G1 の `COMPLETE_COLD` 復元 2 回連続＋`FRESH_INIT` 隔離復元は [2026-12-13-B-221-w1-verification.md](2026-12-13-B-221-w1-verification.md) に記録（W2 では未再実行）。W2 は stage/rollback の世代原子的確定（epoch 8→9→10→11、HWM COMMITTED、proof-history 9/10/11、`maintenanceState=CLEAR`）と実 Paper/MediaGateway の隔離起動で確認。
3. **③パック有効とクライアント配信/適用**: §3 の 3 パック系統ライブ確認（B-219 静的・Soundboard 実 built-in 3 者・Hunt ミラー＋失敗時 404）および §4 の隔離配布 ZIP/JAR。**実クライアント適用は未検証**と明記。
4. **④残高・物品/現物・未決済台帳・DB・ワールドの 3 者実照合**: G1 の [w1-verification](2026-12-13-B-221-w1-verification.md) で合成データ 3 者照合済み。W2 はバックアップ/復元データ経路を変更していない（回帰 54/54）が、W2 実機 G2A では残高 3 者照合を再実行していない（未実行型を正常確認へ混ぜない）。
5. **⑤独立パトロール判定者記録**: [2026-12-13-B-221-w2-patrol.md](2026-12-13-B-221-w2-patrol.md)（結論・P0/P1/P2 推移、R1→R3 の閉鎖履歴）。

---

## 7. 非接触・境界・未検証

- **非接触確認**: 凍結原本 2 本の SHA-256 は上記値で不変。本番 `Desktop\26.2 - コピー`・`slot-1` `Desktop\26.2`・`pins.json`・`distribution/client-installer/{pins.json,version.json,releases.json,installer-manifest.json}`・`distribution/packwiz/**`・`distribution/patchnotes-site/downloads/**`/`latest.json`・実トンネル/DNS/`.cloudflared` は未変更・非接触。`slot-3` は G2A 終了後に原状復帰済み、`fugu-coord` にリース残なし。
- **未実施（G2B/G2C/G4）**: 配布ピン 5 種更新（G2B）、`patchnotes-site` 公開・`jukebox.knt5.com` 有効化・実トンネル/DNS（G2C/G4）、本番配備・実 OS タスク登録・外部通知、外部音声 Jukebox の公開は行っていない。
- **未検証**: 実 Minecraft クライアントでのパック適用・スクリーンショット、実公開 URL 経由の Soundboard/Hunt 配信、`b165-jukebox-sync.mjs` の GATEWAY 分離対応（別 Jukebox バッチ）、実 target（slot-3/本番）での `COMPLETE_COLD` 復元再訓練（Wave 3 G3 予定）。
- **計画外変更の承認記録（§7）**: パトロールで必要となった W1-A 所有 2 ファイルの最小修正（`sqlite-ops.mjs` YAML パーサ補強、`infra-common.ps1` の Step4 再計算 1 箇所の無絞り統一）は 2026-12-16 にユーザー再承認済み（[B-221-W2-INFRA-WAVE2.md](../batches/B-221-W2-INFRA-WAVE2.md) §7）。他所有外変更なし。
- **残存する非ブロッキング P2 観察（詳細は [w2-patrol.md](2026-12-13-B-221-w2-patrol.md)）**: ①`sqlite-ops.mjs` の設定読み込み UTF-8 デコードが非厳格（不正バイトは U+FFFD 置換）、②`generationId` の実効設定マスクキーは凍結 §3.4 列挙（`rcon.password`・`daily-challenge-secret`・`BotToken`・`shared-secret`・`gateway-shared-secret`）で、third-party 設定に残る秘密候補キーは直接出力されないが世代入力にハッシュとして含まれる、③`infra-common.ps1` に未使用の `Get-FuguManagedRelPathsFromChangeSet` が残置、④restore の初期 generationId は inventory 絞りで Step4 は無絞り再計算のため、余剰隔離一致に依存（fail-closed、W3 実 target 訓練で証跡確認予定）、⑤`HuntModelPack` の `enabled=false` は既存ミラーを自動削除しない（仕様どおり・PLAYIT.md に明記）、⑥`sqlite-ops.mjs` の YAML 二重引用符キー内で未知エスケープ `\q`/`\x` がリテラル化（実 config 非該当・YAML 専用厳格 decoder は将来課題）、⑦stage の単純 4 パック隔離ビルド出力欠落時は WARN 継続（unified は throw。現行ビルダーは失敗時必ず非 0 終了）、⑧`start-all` の Paper 起動確認タイムアウト時はロックを解放する残余窓（停止確認は別途 jar 排他＋CIM コマンドライン検出）、⑨4 ツリー digest は JS `localeCompare` 順依存、⑩`test-b221c-installer` の start-all 検証は全 Skip＋静的順序が主（子プロセスの実ロック保持時間は将来課題）。
