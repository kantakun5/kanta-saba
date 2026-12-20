# B-243c-6（外部 Paper 26.2 プラグイン 全5分割 横断統合仕上げ：β70JAR統合・LP37権限一本化・全31本同時検証）検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（2026-12-20 実装・自己テスト全4スイートPASS［`test-b243c6` 23/23含む］・`slot-2` 全31本同時ライブ2連続PASS＆421件SHA-256完全復元・実 `Desktop\26.2 beta` 70 JAR 再配備＆2連続ヘッドレス起動スモーク＋LP 37権限H2永続確認・独立パトロール4体＋P1修正後再監査2体 `P0=0 / P1=0` 完了）
- **計画書**: [B-243C-6-BETA-UNIFICATION-AND-CLOSEOUT](../batches/B-243C-6-BETA-UNIFICATION-AND-CLOSEOUT.md)
- **親計画 / 5分割検証記録**:
  - 共通基盤: [B-243C-EXTERNAL-PAPER-PLUGINS](../batches/B-243C-EXTERNAL-PAPER-PLUGINS.md) / [基盤検証記録](./2026-12-20-B-243c-foundation-verification.md)
  - 5分割: [B-243c-1](./2026-12-20-B-243c-1-verification.md) / [B-243c-2](./2026-12-20-B-243c-2-verification.md) / [B-243c-3](./2026-12-20-B-243c-3-verification.md) / [B-243c-4](./2026-12-20-B-243c-4-verification.md) / [B-243c-5](./2026-12-20-B-243c-5-verification.md)
- **作業ブランチ / worktree**: `feat/b243c-6-beta-unification` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b243c-6-beta-unification`（起点 `main` `1009e5b0`）

---

## 1. 実装・変更ファイル一覧（5ファイル）

初回実装はファイル非重複の2レーンで `opencode-go/muse-ember-1.1#max` サブエージェントへ並列委譲し（Lane 1: `ses_d6e50b67effeIYGIpdZbBW0wpY`、Lane 2: `ses_d6e50b67cffe3FmSVPxppPPiv3`）、初回パトロール指摘を受けた `test-b243c5` / `test-b243c6` の `-WorkRoot` 削除ガード強化もファイル非重複の `opencode-go/muse-ember-1.1#max` 2レーン（c6側: `ses_d6e16a919ffeOacPYG67IL4BUE`）へ委譲した。既存マニフェスト `b243c-external-plugins.json`・各プラグイン設定ファイル内容・Fugu Java モジュールは一切変更していない。

| # | ファイル | 変更内容 |
|---:|---|---|
| 1 | `distribution/scripts/stage-beta-26.2.ps1` | 純粋 ASCII（非 ASCII バイト 0）・PS 5.1 互換維持。`Get-BetaB243cSplit2Artifacts`（`B-243c-2` 6 JAR の size/SHA-256/SHA-512 厳格検証）を追加し、`ImageFrame`（`config.yml` のみコピー・`luckperms-default-permissions.txt` スキップ・`UploadService` `Enabled: false` ＆ `127.0.0.1` 検査）・`InteractionVisualizer`・`Veinminer`（4 JSON）・`magnetic` の計7シードを配備。`B-243c-4`（5 JAR＋`InteractiveChat-PacketEvents-1.3.2.jar`＋実運用シード）も既定有効へ昇格（後方互換の `[switch]$IncludeB243c4` を残し、個別除外用 `[switch]$SkipB243c2` / `[switch]$SkipB243c4` と同時指定 `REFUSAL` を追加）。既定配備は **全70プラグイン JAR / 全173ファイル**。 |
| 2 | `distribution/configs/luckperms/default-group-seed.commands` | UTF-8 BOMなし・LF改行・タブ0。`B-243c-5` の既存22コマンド（`axminions.place.*` 8行・`gsit.*` 13行・`vault.update` 1行）に、`B-243c-2` 合意済みの `ImageFrame` 一般プレイヤー15コマンド（`imageframe.create`〜`imageframe.preference`、OP管理権限除外）を統合し、全 **37コマンド**の単一冪等シードに一本化。 |
| 3 | `distribution/scripts/test-b243c4-admin-chat-configs.ps1` | 純粋 ASCII・全186項目維持。`MiniMOTD` Java `ConfigLoader` プローブで `minimotd-paper-2.2.5.jar`・`main.conf`・`plugin_settings.conf` を `$probeDir` 内へ一時コピーし、`Push-Location $probeDir`（`finally { Pop-Location }`）下の相対 ASCII パスで `@argfile` を実行するよう修正。Windows `java.exe` ランチャの `@argfile` CP932 デコードによる日本語リポジトリパス（`Desktop\じさく`）での `NoClassDefFoundError` を解消。 |
| 4 | `distribution/scripts/test-b243c5-configs-and-scripts.ps1` | 純粋 ASCII 維持。`(b4)` の `default-group-seed.commands` 検証を統合後の **37行**（`imageframe.create` / `create.animated` / `preference` 含有、および `admin` / `purge` / `giveinvisibleframe` / `reload` / `.others` 不混入）へ更新。さらに `-WorkRoot` へ範囲外・基底自体・既存パスが渡された場合の `REFUSAL` 拒否と `New-Item` 成功後のみの `ResolvedWorkRoot` / `WorkRootCreated` 設定・`finally` での `Test-TestStrictlyUnder` 再検証を追加。 |
| 5 | `distribution/scripts/test-b243c6-beta-unification.ps1` | 新規（純粋 ASCII・PS 5.1）。4スクリプトの構文/ASCII、`stage-beta` の全 Split 関数・スイッチ・競合/本番パス `REFUSAL`、全31 JAR＋ブリッジのピン検証、`B-243c-2` 7シード、LP 37行と `ImageFrame` 15行の完全順序一致・DryRun 37件、日本語名フォルダ（`じさく`）配下での `MiniMOTD` `ConfigLoader` プローブ耐性、および `-WorkRoot` 厳格ガード回帰チェック2件（外部既存フォルダ番兵保全・基底パス指定 `REFUSAL`）を含む **全23項目**を自動検査。 |

---

## 2. 単体・静的・自己テスト結果

- `distribution/scripts/pin-b243c-external-plugins.ps1 -VerifyOnly`: **PASS**（31 artifacts + `InteractiveChat-PacketEvents-1.3.2.jar` runtime-support）
- `distribution/scripts/verify-b243c-external-plugins-static.ps1`（全31本一括＋各 Split 個別）: **PASS**（`failures=0`, `missingHardDepends=0`, `unknownHardDepends=0`, `commandCollisions=0`）
- `distribution/scripts/test-b243c-external-plugins.ps1`: **68/68 PASS**（`exit=0`）
- `distribution/scripts/test-b243c4-admin-chat-configs.ps1`: **186/186 PASS**（`exit=0`）
- `distribution/scripts/test-b243c5-configs-and-scripts.ps1`: **27/27 PASS**（`exit=0`）
- `distribution/scripts/test-b243c6-beta-unification.ps1`: **23/23 PASS**（`exit=0`、日本語フォルダ名 `じさく` 配下での `MiniMOTD` `motds.size=3` ロード確認および `-WorkRoot` 範囲外・基底 `REFUSAL` 時の既存フォルダ保全確認含む）
- `distribution/scripts/test-tab-seed.ps1`: **PASS**（`exit=0`）
- 統合後 Java モジュール単体テスト＆全36 JAR ビルド:
  - `:fugu-qol:test` ＆ `:fugu-enchant-bridge:test`: **BUILD SUCCESSFUL**（失敗0）
  - 全32 Fugu プラグイン＋`fugu-companion-fabric`＋3 ゲートウェイ `:jar`（141 tasks）: **BUILD SUCCESSFUL**（`exit=0`）

---

## 3. 実機検証①：`slot-2` 全31 JAR（＋ブリッジ）同時ステージ 2-Bot ライブ検証（2回連続 PASS）

証跡: `docs/audits/2026-12-20-b243c-6-all31-evidence/`（`verification-summary.json`, `slot-restore-verify.json`, `run-1/`, `run-2/`）。

- **コマンド**: `distribution/scripts/verify-b243c-external-plugins.ps1 -Slot slot-2 -EvidenceDir "docs\audits\2026-12-20-b243c-6-all31-evidence"`（`-Split` 無指定 ＝ **全5分割 31 JAR ＋ `InteractiveChat-PacketEvents-1.3.2.jar` ＋ 全設定シード一括投入**）
- **予約リース**: `lease-43b101a0a2c3`（`slot-2`、13:28〜13:38 JST）
- **結果サマリー**: **`overallOk=true` / `pinOk=true` / `staticOk=true` / `stageOk=true` / `runs=2/2` / `allRunsPass=true` / `cleanupOk=true` / `releaseOk=true`**
- **Live Run 1/2**（`20261220-133347-custom-p42100-b243c-external-plugins.json`、`durationMs=26507`、`pass=true`、11/11 ステップ PASS）:
  - RCON `plugins` で **71プラグイン（Paper 7: `Chunky, ChunkyBorder, FuguSoundboard, magnetic, MiniMOTD, Veinminer, Veinminer_Enchantment` ＋ Bukkit 64: 全新規・更新外部プラグイン・`InteractiveChat-PacketEvents`・Fugu 全ベースライン）** すべて有効確認（`missingExternal=[]`, `missingFugu=[]`, `missingRuntimeSupport=[]`）。
  - `fugubot1` / `fugubot2` 参加 → **`FreedomChat`（`rewrite-chat: true`）と `InteractiveChat`（`[pos]` → `[座標: Overworld 10001 150 10001]`）と `FuguDiscordHub` の3者同時稼働下で通常チャット往復および座標プレースホルダ展開が正常動作**することを実測確認。
  - OP ボット `/fugu balance`、`/beds list`、`/plan info`（`5.9 build 3945` / `SQLite (OPEN)`）、RCON `papi version`（`2.12.3`）、`interactivechat`（`2026.1.3.0`）、`maintenance status`（`[メンテナンス] メンテナンスモードは現在無効です。`）、`chunky`（日本語コマンド一覧）すべて応答確認。
  - `127.0.0.1:8804` 非待受監視 `polls=1786` / `observedOpen=false`、`Maintenance` `maintenance-enabled: false`、ログ検査 **`fuguOrViaErrorCount=0`**（`newErrorCount=1` は既知の検証環境専用 `[FuguProposalBridge] ... DEVELOPMENT shared secret` のみ）。
- **Live Run 2/2**（`20261220-133637-custom-p28480-b243c-external-plugins.json`、`durationMs=26429`、`pass=true`、11/11 ステップ PASS）:
  - 同一31本ステージ環境のまま連続2回目も全11ステップ PASS、`8804` `polls=367` `observedOpen=false`、**`fuguOrViaErrorCount=0`**。
- **SHA-256 完全復元＆リース解放**:
  - `slot-restore-verify.json` にて `restore.ok=true`, `fileCount=421`, `filesVerified=421`, `extraFiles=0`、外部 claim-proof 台帳も `existed=true`, `restored=true`, `verified=true` で完全一致復元、`lease-43b101a0a2c3` 解放済み。

---

## 4. 実機検証②：実 `Desktop\26.2 beta` 全70 JAR 再配備 ＋ 一時コピー2回連続起動スモーク＆LP 37権限H2永続確認

証跡: `docs/audits/2026-12-20-b243c-6-beta-evidence/`。

1. **事前退避＆全70 JAR クリーン再配備**:
   - 既存 `C:\Users\12100f\Desktop\26.2 beta`（146ファイル）を `%LOCALAPPDATA%\Temp\opencode\b243c6-beta-prebackup-20261220-133647` へ SHA-256 台帳付きで退避（`pre-restage-backup-info.json`）。
   - `stage-beta-26.2.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta" -SkipBuild`（本 worktree でビルド済みの全36 Fugu JAR＋リソースパック5種隔離ビルド使用）を実行し、`exit=0` で完了（`stage-beta-70jars-run.log`: **`Beta stage complete: target=C:\Users\12100f\Desktop\26.2 beta files=173`**）。
   - 静的完全性検査（`beta-70jars-static-verify.json`: **`ok=true`**）:
     - 総ファイル数 **173**（`fugu-beta-stage.json` **172エントリ** 全件のバイト数・SHA-256 不一致 **0件**）
     - `plugins/*.jar` **70本** ＝ Fugu 32（`FuguLife`・`FuguQoL`・`FuguEnchantBridge` 含む、`FuguBlocks` 0件）＋ 既存外部 5 ＋ BetterModel 1 ＋ `B-243c-1` 8 ＋ `B-243c-2` 6 ＋ `B-243c-3` 6 ＋ `B-243c-4` 5 ＋ `InteractiveChat-PacketEvents-1.3.2` 1 ＋ `B-243c-5` 6（`packeteventsJars=["packetevents-spigot-2.15.1.jar"]` 重複なし、旧置換6 JAR 混入 0件）
     - `plugins/LuckPerms/fugu-default-group-seed.commands` **37コマンド**、`plugins/ImageFrame/luckperms-default-permissions.txt` 非混入（`false`）、実秘密/`*.db`/`bags.yml`/`pins.json`/`world*`/`logs` 混入 **0件**。
2. **一時コピー先での2回連続ヘッドレス起動スモーク＆LP 37権限 RCON 適用・H2 DB 直接検証**:
   - 試行履歴（証跡もすべてサブフォルダに無改変保存）:
     - `attempt1-runner-fileshare/`: スモーク実行補助スクリプトが `File.ReadAllText`（`FileShare.Read`）で稼働中 `latest.log` を読んだため Windows 共有違反で `Done (` 検知待機がタイムアウト、また H2 照会に AxMinions 側 H2 `2.2.220` JAR を選んで MVStore format 不一致（Paper 自体は 70 プラグイン `Done (140.606s)` で正常起動）。
     - `attempt2-h2-value-keyword/`・`attempt3-h2-url-param/`: `FileStream(..., FileShare.ReadWrite)` 化＋LuckPerms 同梱 `h2-driver` 使用へ修正し Paper 2連続起動・LP 37権限 RCON 適用は PASS、H2 直接 SQL の `VALUE` 予約語／`NONKEYWORDS` URL 指定のみ調整。
     - **最終実行（attempt 4）**: `beta-70jars-smoke-result.json` **`overallOk=true`（`exit=0`）**。
   - **最終実行の実測値**:
     - **Boot 1**: `initializedPlugins=70`, `done=true`（`152.406s`）, `exitCode=0`, `stoppedCleanly=true`, `enableErrorCount=0`, `fuguSevereCount=0`（秘密未設定時期待通知3件のみ）, `fuguCoreActive=true`, `ledgerFailClosed=false`, `ledgerBytes=1306`, **`lpSeedApplyExit=0`**（`apply-luckperms-default-seed.ps1` RCON 37コマンド全適用成功・パスワード露出0）, `planEndpointsWhileRunning=["127.0.0.1:8804"]`（`planLoopbackOnly=true`, `planHttpStatus=302`）, `imageFrame8517Endpoints=[]`（8517非公開）, `vaultUpdaterRan=false`, `gsitUpdaterRan=false`。
     - **Boot 2**: `initializedPlugins=70`, `done=true`（`52.543s`）, `exitCode=0`, `stoppedCleanly=true`, `enableErrorCount=0`, `fuguSevereCount=0`, `fuguCoreActive=true`, `ledgerFailClosed=false`, **`ledgerBytes=2042`（`ledgerGrew=true`）**, `planEndpointsWhileRunning=["127.0.0.1:8804"]`（`planLoopbackOnly=true`, `planHttpStatus=302`）, `imageFrame8517Endpoints=[]`。
     - 停止後 `8804` クローズ確認: `planClosedAfterStop=true`、全31プラグイン＋`InteractiveChat-PacketEvents` 両 Boot 欠落 0（`missingPluginsBoot1=[]`, `missingPluginsBoot2=[]`）。
     - **LuckPerms H2 DB 永続検証**（`beta-70jars-lp-h2-verify.txt`）: `LUCKPERMS_GROUP_PERMISSIONS` の `default` グループに **37行**（`axminions.place.*` 8行＋`gsit.*` 13行＋`imageframe.*` 15行＋`vault.update=false` 1行）が完全一致で永続化されていることを直接 JDBC 照会で確認。
     - 実 `C:\Users\12100f\Desktop\26.2 beta` は未起動クリーン状態（`betaCleanFiles=173`, `betaPluginJarCount=70`）のまま維持。

---

## 5. 保護境界・未検証事項

- **保護境界遵守**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、`slot-1`（`Desktop\26.2`）、本番プレイヤーデータ、`secrets/`、`ai-worker/` 実秘密は一切未接触・非出力。他稼働レーン（`B-277` `client-installer` 等、`B-296`、`B-304`）の編集ファイルとも重複ゼロ。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- **ボット・保護対象 OP 名スキャン**: ライブ検証ボットは `fugubot1`・`fugubot2` のみ。新規証跡2ディレクトリ全ファイルを保護対象 OP 名 5 名で単純文字列スキャンした結果、テスト操作としての使用は **0件**。`2026-12-20-b243c-6-beta-evidence` 全22ファイルでは出現 **0件**、`2026-12-20-b243c-6-all31-evidence` では `slot-2` 既存 DB 由来の起動時 `Duplicate in database for (kantatest)` ログ通知が `run-1` / `run-2` の `.paper.log` **2ファイル**に各1行出るのみ（他4名は0件）。
- **未検証・対象外（正直な境界）**:
  1. 実クライアント（FuguCompanion 導入 Minecraft 実機 GUI）での各外部プラグインの見た目・エフェクト・操作手触り（`ImageFrame` 画像描画、`InteractionVisualizer` 3D作業台表示、`Veinminer` 一括採掘・3秒苗木再植、`magnetic` 吸引演出、`VillagerInABukkit` 3D商人捕獲拒否、`MinecartTrains` 8両編成走行、`GSit` 着席/騎乗、`TAB` ヘッダー/フッター、`MiniMOTD` / `Maintenance` サーバー一覧表示、`Plan` ローカルブラウザ画面）の最終目視確認（ユーザー担当）。
  2. 本番ワールド最遠座標確認後の `/chunkyborder add` 境界実設定、および本番サーバー（`26.2 - コピー`）への B-092 ゲート配備。

---

## 6. 独立パトロール（4体並列・異種混成・Read-Only＋P1修正後の差分再監査）

### 6.1 初回 4体並列パトロール

新規セッション・Read-Only で `opencode-go/muse-ember-1.1#max` × 3体（A・B・C）＋ `opencode-go/subq-savant-1.4-free#max` × 1体（D）を観点分割で並列稼働させた。

- **Patrol A**（`Muse Ember 1.1 / max` — `stage-beta-26.2.ps1` 全5分割70 JAR統合・シード配置・本番/競合 `REFUSAL` 監査）: **`PASS`（`P0=0 / P1=0`）**
- **Patrol B**（`Muse Ember 1.1 / max` — LP 37権限シード・`test-b243c4` 日本語パス修正・`test-b243c5` / `test-b243c6` 監査）: 初回 **`P1=1`** を検出（`test-b243c5` / `test-b243c6` にて `-WorkRoot` へ許可基底外・基底自体・既存フォルダを指定して `REFUSAL` 例外となった際、`ResolvedWorkRoot` 代入順序により `finally` で誤削除され得る経路）
- **Patrol C**（`Muse Ember 1.1 / max` — `slot-2` 全31本同時2連続ライブ検証証跡・421件＋外部台帳 SHA-256 完全復元・リース解放・実 `Desktop\26.2 beta` 70 JAR 2連続スモーク＆LP 37権限 H2 永続証跡監査）: **`PASS`（`P0=0 / P1=0`）**
- **Patrol D**（`SubQ Savant 1.4 / max` — 異種モデル敵対的横断監査：保護境界・秘密/OP名・テストスクリプト境界防御）: `-WorkRoot` 境界防御の強化対象を確認、保護境界違反・秘密漏洩 **0件**

### 6.2 `-WorkRoot` ガード修正＆異種 Read-Only 再パトロール（B-2 / D-2）

ファイル非重複の `Muse Ember 1.1 (max)` 2体（c6側: `ses_d6e16a919ffeOacPYG67IL4BUE`）で `test-b243c5-configs-and-scripts.ps1` / `test-b243c6-beta-unification.ps1` に `Test-TestStrictlyUnder`（同一基底・親・兄弟プレフィックスを `false` 拒否）、既存パス事前拒否（`WorkRoot already exists`）、`New-Item` 成功後のみの `ResolvedWorkRoot` / `WorkRootCreated` 設定、`finally` 削除直前の `Test-TestStrictlyUnder` 再検証を実装し、`test-b243c6` に回帰チェック2件（外部既存フォルダ＋sentinel保全検証、基底自体指定 `REFUSAL` 検証）を追加して全4スイート再実行 PASS（`test-b243c5` **27/27**、`test-b243c6` **23/23**、`test-b243c4` **186/186**、`test-b243c-external-plugins` **68/68**）を確認したうえで、新規 Read-Only セッション2体で再監査を実施した。

| パトロール | モデル | セッションID | 監査範囲 | 最終判定 | 指摘内訳・処置 |
|---|---|---|---|---|---|
| **B-2** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6e144d01ffewMMyQgvPZiaF1z` | 初回 P1 解消確認・3スクリプト純粋ASCII/Parser・LP 37権限完全一致・`test-b243c4` 日本語パス耐性＆186件維持 | **PASS** | `P0=0 / P1=0 / P2=0 / P3=2`（初回 P1 完全解消確認。残余 P3 は c6 自身の subprocess 拒否テスト追加余地など非阻害の網羅性メモ2件） |
| **D-2** | `opencode-go/subq-savant-1.4-free (max)` | `ses_d6e144d00ffej1LmWoPLTz4OoG` | 異種モデル横断：`git status`/`diff` 全量・`-WorkRoot` 抜け穴有無・保護境界・秘密/人間OP名5名スキャン | **PASS** | `P0=0 / P1=0 / P2=0 / P3=7`（`-WorkRoot` 防御抜け穴なし・保護境界違反0件・秘密/OP名テスト使用0件を確認。P3-5 の旧項目数表記 `21/21` は本記録で `23/23` へ更新済み。他 P3 は temp 配下 junction 字句判定等の非阻害メモ） |

---

## 7. `main` 統合・日本語リポジトリパス直接実行確認

- `merge` リース `lease-e8e7e54379c4` 取得および `check-main-clean`（`clean=true`）確認のうえ、`feat/b243c-6-beta-unification`（`ae08153e`）を `main` へ `--no-ff` 統合（マージコミット **`f389fe2e`**）。
- 統合直後に日本語パスである本番リポジトリ作業ツリー `C:\Users\12100f\Desktop\じさく` 上で直接 `test-b243c4-admin-chat-configs.ps1` および `test-b243c6-beta-unification.ps1` を実行し、それぞれ **`186/186 PASS`（`exit=0`）**・**`23/23 PASS`（`exit=0`）** を実測確認。
