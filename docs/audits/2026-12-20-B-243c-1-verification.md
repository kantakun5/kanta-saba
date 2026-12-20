# B-243c-1（外部 Paper 26.2 プラグイン：運用・保護8本）検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（2026-12-20 実装・単体テスト・ベータステージ検証・ライブ2連続PASS・独立パトロール4体 P0=0/P1=0 完了）
- **計画書**: [B-243C-1-EXTERNAL-INFRA-PLUGINS](../batches/B-243C-1-EXTERNAL-INFRA-PLUGINS.md)（親計画: [B-243C-EXTERNAL-PAPER-PLUGINS](../batches/B-243C-EXTERNAL-PAPER-PLUGINS.md)、スコープ正本: [2026-12-13-B-243-selected-scope-and-links](./2026-12-13-B-243-selected-scope-and-links.md)）
- **作業ブランチ / worktree**: `feat/b243c-1-infra` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-1-infra`（起点 `main` `08ee7d90`）
- **対象 split ID**: `B-243c-1`（8 JAR: `CoreProtect 25.0`, `Chunky 1.5.120`, `ChunkyBorder 1.2.87`, `AxInventoryRestore 3.19.0`, `WorldEdit 7.4.6`, `WorldGuard 7.0.19`, `ViewDistanceTweaks 2.19.1-RELEASE`, `FreedomChat 1.7.9`）

---

## 1. 実装・配備物一覧

### 1.1 実運用設定シード（`distribution/configs/b243c/<PluginName>/` 計10ファイル）と手順書

すべてユーザー確定の13項目（2026-12-20 一括ヒアリング合意値）に基づき、UTF-8 BOMなし・スペースインデント（タブ0）で整備した。他 Split のテンプレート（`Plan`, `ImageFrame`, `Maintenance`）および共有 `distribution/configs/b243c/README.md`・共通検証スクリプト・`b243c-external-plugins.json` は未編集。

| # | ファイル | 合意仕様の主要確定値 |
|---:|---|---|
| 1 | `distribution/configs/b243c/CoreProtect/config.yml` | `database-type: duckdb`, `duckdb-memory-limit: 256MB`, `duckdb-threads: 2`, `auto-purge: 60d`, `default-radius: 10`, `max-radius: 100`, `api-enabled: true`、高頻度ノイズ8項目（`pistons`, `leaf-decay`, `mushroom-growth`, `vine-growth`, `sculk-spread`, `item-drops`, `item-pickups`, `hopper-transactions`）＋既定 `fire-extinguish` を `false`、延焼/液体追跡/チェスト出し入れ/WorldEdit記録等は `true` 維持 |
| 2 | `distribution/configs/b243c/Chunky/config.yml` | `language: ja`, `continue-on-restart: false`, `force-load-existing-chunks: false`, `silent: false`, `update-interval: 5`（OP限定） |
| 3 | `distribution/configs/b243c/ChunkyBorder/config.yml` | `borders.json` 非配置（本番座標確認後に `/chunkyborder add`、`fugu_raid`/`fugu_hunt_arena` 除外）、`message: "&cこれ以上先（ワールド境界）へは進めません。"`, `use-action-bar: false`（チャット欄通知）, `prevent-mob-spawns: true`, `prevent-enderpearl: true`, `prevent-chorus-fruit: true`, `prevent-end-gateway: false`, `visualizer-enabled: false` |
| 4 | `distribution/configs/b243c/AxInventoryRestore/config.yml` | `database.type: "h2"`, `automatic-backup: { enabled: true, seconds: 300 }`, `container-close: false`（他6トリガー `true`）, `cleanup-after-days: 14`, `save-limits`: `death: 50`, `automatic: 30`, `manual: 30`, `join/quit/world-change/ender-chest: 20`, `gamemode-change: 10`, `container-close: 0`, `total: 200`, `update-notifier.on-join: false`（OP限定） |
| 5 | `distribution/configs/b243c/WorldEdit/config.yml` | `limits.max-blocks-changed: { default: 100000, maximum: 500000 }`, `max-radius: 100`, `max-brush-radius: 6`, `logging.log-commands: true`, `command-block-support: false`（OP限定） |
| 6 | `distribution/configs/b243c/WorldGuard/config.yml` | `op-permissions: true`, `build-permission-nodes.enable: false`, `regions.enable: true`, `gameplay.block-potions: []`, `mobs.block-creeper-block-damage: false`、チェスト看板保護無効 |
| 7 | `distribution/configs/b243c/WorldGuard/worlds/fugu_raid/config.yml` | `regions.enable: false`（レイド専用ワールドの保護を `FuguRaid` へ100%委譲） |
| 8 | `distribution/configs/b243c/WorldGuard/worlds/fugu_hunt_arena/config.yml` | `regions.enable: false`（ハント専用ワールドの保護を `FuguRpg` へ100%委譲） |
| 9 | `distribution/configs/b243c/ViewDistanceTweaks/config.yml` | `enabled: true`, `update-notify: false`, `ticks-per-check: 200`, `increase-mspt-threshold: 38.0`, `decrease-mspt-threshold: 45.0`, `prioritize-simulation-distance: true`, `world`（view `8〜16` / sim `6〜10` / `priority-world: true`）, `world_nether`（view `6〜12` / sim `4〜8` / weight `0.8`）, `world_the_end`（view `6〜12` / sim `4〜8` / weight `0.5`）, `fugu_raid`・`fugu_hunt_arena`（`exclude: true` / weight `0.0`） |
| 10 | `distribution/configs/b243c/FreedomChat/config.yml` | `rewrite-chat: true`, `claim-secure-chat-enforced: false`, `send-prevents-chat-reports-to-client: true`, `rewrite-bedrock-only: false` |
| 11 | `distribution/configs/b243c-1/README.md` | B-243c-1 運用・権限表・Fugu保護優先順・Chunky定型コマンド手順書（有人 `60 cps` / 無人 `150 cps`） |
| 12 | `distribution/scripts/stage-beta-26.2.ps1` | `Get-BetaB243cSplit1Artifacts` による `B-243c-1` 8 JAR の size/SHA-256/SHA-512 検証・`plugins/` 配置・8プラグイン設定シード10ファイルの再帰コピー・マニフェスト/ツリー検証統合 |

### 1.2 Fugu Java 連携・競合ガード（`fugu-qol` / `fugu-enchant-bridge`）

- **Q-23 調査棒 OP限定化＋CoreProtect 25.0 実 API 適合**:
  - `fugu-qol/src/main/resources/plugin.yml`: `fugu.qol.inspectstick` を `default: op` へ変更。
  - `fugu-qol/src/main/java/dev/fugu/qol/command/QolCommand.java`: `/qol ` Tab補完で非OP・権限なし一般プレイヤーに `inspectstick` を出さないよう制限。
  - `fugu-qol/src/main/java/dev/fugu/qol/feature/light/InspectStickBridgeFeature.java`: CoreProtect 25.0 の `boolean isEnabled()` を最優先プローブし、`void testAPI()` を誤呼び出ししないよう修正。`blockLookup(Block, int)` を明示優先選択して `LookupOptions` オーバーロード誤選択を解消し、`parseResult(String[])` による可読履歴整形（失敗時は従来行整形へフォールバック）を実装。
- **WorldGuard 7.0.19 / WorldEdit 7.4.6 反射連携ガード（`fugu-core-api` 無編集）**:
  - `fugu-qol/src/main/java/dev/fugu/qol/spi/WorldGuardProbe.java`・`CoreSpiBridge.java`
  - `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/WorldGuardProbe.java`・`EnchantActionGuardHelper.java`
  - `WorldEdit` はロード＆有効時のみ非領域編集ツールとして Layer 6 未統合ブロックから除外（配備のみ未ロード・無効時は `UNKNOWN` Fail-Closed 維持）。
  - `WorldGuard` はロード＆有効かつ `WorldGuard.getInstance().getPlatform()`（`GlobalStateManager` / `RegionContainer`）が健全に到達可能な場合のみ統合済みとし、セル照会で `useRegions == false` ワールドは `UNOWNED`、`__global__` 拒否または保護リージョン内は `OWNED("WorldGuard", regionId)`、自由領域は `UNOWNED`、未ロード・無効・プラットフォーム未初期化・例外時は `UNKNOWN`（Fail-Closed）を返す。他6件の未統合プラグインは従来通り無条件 Fail-Closed を維持し、`FuguQolPlugin` / `SpiPortHolder` の SPI 型非露出制約（Profile S 隔離）も維持。

---

## 2. 単体テスト・静的検証・ベータステージ検証結果

1. **単体テスト全実行**:
   - コマンド: `.\gradlew.bat :fugu-qol:test :fugu-enchant-bridge:test --rerun-tasks --no-daemon`
   - 結果: **`BUILD SUCCESSFUL in 40s`**（既存テスト全件＋新規追加テスト `InspectStickCoreProtect25Test`、`QolCommandTest` Tab補完/OP検証、`CoreSpiBridgeTest` WG/WE統合・Fail-Closed検証、`EnchantActionGuardHelperTest` WG/WE統合・Fail-Closed検証 すべて PASS。ローカルピン JAR に対する `URLClassLoader` 実クラスシグネチャ検証も PASS）。
2. **ピン検証・静的検証・自己テスト**:
   - `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-1`: **8/8 PASS**（size / SHA-512 / SHA-256 全一致）。
   - `verify-b243c-external-plugins-static.ps1 -Split B-243c-1 -BaselinePluginsDir <slot-2\plugins>`: **PASS**（`ok=true`, `pinned=8`, `baselineRemaining=41`, `failures=0`, `missingHardDepends=0`, `unknownHardDepends=0`, `commandCollisions=0`）。
   - `test-b243c-external-plugins.ps1`: **68/68 PASS**（`passed=68 failed=0 overallOk=True`、実運用設定シード10ファイルを含めた `B-243c-1` stage→verify→restore SHA-256 完全一致往復を含む）。
3. **`stage-beta-26.2.ps1` 一時空フォルダ実ビルド＆ステージ検証**:
   - 一時空フォルダ `%LOCALAPPDATA%\Temp\opencode\b243c-1-beta-stage-smoke` をターゲットに実行（検証後クリーンアップ済み、`Desktop\26.2 beta` 実フォルダ非接触）。
   - 結果: `LOCK verified 14 pinned artifacts` → `B-243c-1 verified 8 pinned artifacts` → 全モジュールビルド＆リソースパック生成 → `Staged tree verified` → **`Beta stage complete: files=126`**（マニフェスト記録 125 ファイル、`configSeedsCount=46` のうち B-243c-1 設定シード 10 件・B-243c-1 JAR 8 本すべて SHA-256 検証 PASS）。

---

## 3. `slot-2` ライブ検証（2回連続 PASS・実運用設定適用）

### 3.1 試行履歴（失敗証跡も改変せず保存）

| 試行 | 結果 | 内容・証跡 |
|---|---|---|
| attempt1（09:11〜09:18 JST） | FAIL（exit 1） | リース `lease-b5e3660d4767`。8プラグイン全ロード・2ボット参加・ボット間チャット（`FreedomChat` `rewrite-chat: true` 有効下）・`/fugu balance`・`/beds list`・外部プローブ（`papi version` / `chunky` 日本語応答）の **8/9 ステップ PASS・外部プラグインエラー0件**。ステップ9（ログ検査）のみ、08:35 頃の先行別検証から `slot-2` 外に残存していた孤児台帳 `%LOCALAPPDATA%\fugu-core-ledger\slot-2\restore-ledger.jsonl`（4633 bytes, `sha256=823bf239…`、`plugins\FuguCore` 側 anchor/db 不在）により `[FuguCore] claim-proof lineage is partial` が1件出て FAIL。復元 419/419・リース解放成功。証跡: `docs/audits/2026-12-20-b243c-1-evidence-attempt1-fail-orphan-ledger/`（`NOTE.md` 付き） |
| 孤児台帳退避（09:20 JST） | 完了 | `slot-2` リース下で上記孤児外部台帳1ファイルを `%LOCALAPPDATA%\Temp\opencode\b243c-1-slot2-orphan-external-ledger-backup-20261220\` へ SHA-256 マニフェスト付き退避（マニフェスト写し: `docs/audits/2026-12-20-b243c-1-evidence/orphan-external-ledger-retired-manifest.txt`）しリース解放 |
| **attempt2（最終・09:20:39〜09:22:47 JST）** | **PASS（2/2 連続）** | リース `lease-17da1ce09517`。**`overallOk=true` / `pinOk=true` / `staticOk=true` / `stageOk=true` / `runs=2/2` / `allRunsPass=true` / `cleanupOk=true` / `releaseOk=true` / `errors=[]`**。証跡: `docs/audits/2026-12-20-b243c-1-evidence/` |

### 3.2 最終実行（attempt2）の詳細実測値

- **ステージ内容**: 外部 JAR **8本** ＋ 実運用設定シード **10ファイル**（`AxInventoryRestore/config.yml`, `Chunky/config.yml`, `ChunkyBorder/config.yml`, `CoreProtect/config.yml`, `FreedomChat/config.yml`, `ViewDistanceTweaks/config.yml`, `WorldEdit/config.yml`, `WorldGuard/config.yml`, `WorldGuard/worlds/fugu_hunt_arena/config.yml`, `WorldGuard/worlds/fugu_raid/config.yml`）。変更前 `slot-2\plugins` バックアップ **419ファイル**、外部台帳 `existed=false`。
- **Live Run 1/2**（`20261220-092047-custom-p54564-b243c-external-plugins.json`、`durationMs=13975`、`pass=true`）:
  - 9/9 ステップ PASS：RCON `plugins` で **51プラグイン（Paper 3 + Bukkit 48）** 中に選択外部8本＋Fugu代表7本すべて有効確認 → `fugubot1` / `fugubot2` 参加 → ボット間チャット往復成功（`FreedomChat` `rewrite-chat: true` 稼働下） → `fugubot1` OP付与＆`/fugu balance`（`761194.67 fugu_coin`） → `/beds list` 応答確認 → 外部プローブ `papi version` ＆ `chunky`（`language: ja` により日本語ヘルプ応答を確認） → 起動・稼働ログ検査 `loadFail=0`, `externalMentions=0`, **`fuguOrViaErrorCount=0`**（`newErrorCount=1` は既知の検証環境専用 `[FuguProposalBridge] ... DEVELOPMENT shared secret` のみ）。
- **Live Run 2/2**（`20261220-092202-custom-p57448-b243c-external-plugins.json`、`durationMs=13993`、`pass=true`）:
  - 連続2回目も同一ステージ環境のまま 9/9 ステップ PASS、`loadFail=0`, `externalMentions=0`, **`fuguOrViaErrorCount=0`**。
- **スロット SHA-256 完全復元＆リース解放**（`slot-restore-verify.json` / `coord-release.log` / `verification-summary.json`）:
  - `restore.ok=true`, `fileCount=419`, `filesVerified=419`, `extraFiles=0`、`externalLedger`（`existed=false`, `restored=true`, `verified=true`：検証中に生成された外部台帳も確実に削除復元）、`server.properties`（`4f9beb96…`）・`ops.json`（`7ea86ea9…`）・`FuguCore/config.yml`（`401d7833…`）すべて実行前後 SHA-256 完全一致、`lease-17da1ce09517` 解放済み。

---

## 4. 保護境界・未検証事項の明記

- **保護対象未接触**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、`Desktop\26.2 beta` 実フォルダ、本番 Gateway/playit、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` の値は一切未接触・非出力。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- **ボット・保護対象 OP 名機械スキャン**: ライブ検証で使用したボットは `fugubot1`・`fugubot2` のみ。全証跡ディレクトリ2件（`2026-12-20-b243c-1-evidence`・`2026-12-20-b243c-1-evidence-attempt1-fail-orphan-ledger`）の全ファイルを保護対象 OP 名 5 名で機械スキャンした結果、テスト操作としての使用は **0件**。`slot-2` 既存 DB 由来の起動時 `Duplicate in database` ログ行として保護対象 OP 名 1 名が `paper.log` **3ファイル**（attempt1 run-1、最終 run-1、最終 run-2）に各1件・計3件出現している（共通基盤監査と同一の既存データ由来通知であり、証跡保全のためログ未改変。他4名は0件）。
- **未検証・対象外（正直な境界）**:
  1. 実クライアント（FuguCompanion 導入 GUI）での各プラグインの網羅的ゲーム内操作・チェスト GUI（`AxInventoryRestore` 等）の見た目最終目視確認（ユーザー担当）。
  2. 本番ワールドの既存建築最遠座標を確認したうえでの `/chunkyborder add` 境界実設定および `/chunky start` 事前生成の本実行。
  3. 他4分割（`B-243c-2`〜`B-243c-5`）との31本同時ステージ検証および本番配備（B-092 ゲート）。

---

## 5. 独立パトロール（4体並列・異種混成・Read-Only）

| パトロール | モデル | セッションID | 担当範囲 | 判定 | 指摘内訳・処置 |
|---|---|---|---|---|---|
| **A** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6f270392ffezyilRntwC6CooE` | 設定シード10ファイル・`b243c-1/README.md`・`stage-beta-26.2.ps1` | **PASS** | `P0=0 / P1=0 / P2=1` — P2: 手順書への `/chunkyborder wrap none` 押し戻し明示推奨 → `distribution/configs/b243c-1/README.md` に反映済み |
| **B** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6f27038effePYeLGf14SCLE7W` | `fugu-qol` / `fugu-enchant-bridge` Java連携・Fail-Closed・単体テスト | **PASS** | `P0=0 / P1=0 / P2=3` — P2: 反射本体直接呼出テスト補強余地・javadoc軽微表現差・非OP拒否直接呼出テスト補強余地（いずれも実コードFail-Closed確認済み・非阻害として記録受容） |
| **C** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6f27037bffemJsGoPanYyS1mi` | ライブ検証2連続PASS・SHA-256復元・証跡・監査記録整合 | **PASS** | `P0=0 / P1=0 / P2=1` — P2: §3.2 リース解放引用先への `coord-release.log` 併記 → 本記録 §3.2 に反映済み |
| **D** | `opencode-go/subq-savant-1.4-free (max)` | `ses_d6f215b6dffeZgQ3Rm4CHphIfI` | 異種モデル敵対的横断監査（保護境界・他Split非干渉・秘密/OP名・Fail-Closedエッジケース） | **PASS** | `P0=0 / P1=0 / P2=0` — 禁止対象変更0件・リース漏れなし・実秘密/保護OP名露出なし・`PASSTHROUGH=ALLOW`×`BUILD=DENY` 競合や例外時の Fail-Closed 確認済み |

- **最終判定**: **全4体 PASS（P0=0 / P1=0）**。
