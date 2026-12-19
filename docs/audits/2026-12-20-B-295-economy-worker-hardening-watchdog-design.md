# B-295 設計メモ — 経済価格提案ワーカー堅牢化＋検証専用共有ワーカー常駐・自動再起動

- 作成: 2026-12-20（改訂: 2026-12-20 初回計画監査 NO-GO 対応）
- バッチ: B-295
- 状態: 計画（最終監査官の再監査待ち）
- 基準: `main` `62719ca7`（改訂時点）
- 関連計画書: [B-295 計画書](../batches/B-295-ECONOMY-PROPOSAL-WORKER-HARDENING-AND-WATCHDOG.md)
- 計画監査記録: [2026-12-20-B-295-plan-audit.md](2026-12-20-B-295-plan-audit.md)
- 事前調査: [2026-12-20-economy-proposal-worker-investigation.md](2026-12-20-economy-proposal-worker-investigation.md)
- 参考書式: [B-282 設計メモ](2026-12-19-B-282-server-admin-console-design.md)

---

## 0. ユーザー確定仕様（2026-12-20 質問ツール回答）

| 論点 | 確定内容 |
|---|---|
| 対象 | **AI 価格提案ワーカー**（`FuguEconomyProposalWorker` / `fugu-economy-proposal-worker`） |
| 対応範囲 | **堅牢化＋検証スロット整合＋常駐・自動再起動を含む** |
| 常駐の置き方 | **スロット外の共有ワーカー常駐**（`%LOCALAPPDATA%\fugu-verify\shared-proposal-worker\`・専用ポート **8798**・専用スーパーバイザで 15 秒監視・自動再起動・`slot-2`/`slot-3` の Bridge だけ 8798 を向く・`slot-1` 不変） |
| 検証ワーカーの Jev | **実 Jev キーを使う**（`--jev-key-file` 渡し・有料 API 呼び出し・PENDING 提案増の副作用を承認済み） |
| 秘密検証の範囲 | **`--production` の時のみ共通ポリシーで厳格化**。非 production は現行挙動維持 |
| OS タスク | 検証専用タスク `FuguVerifyProposalWorker`・`ONLOGON`/`LIMITED`・**main 統合後に main チェックアウトから登録**。管理者権限が必要なら実行前に再確認。本番・`slot-1` 対象外 |

---

## 1. 現行コード・運用の確認結果（2026-12-20）

### 1.1 経済指標→価格提案→価格反映の流れ

- 入力（匿名集計）: `playerCount` / `totalSupplyMinor` / `gini` / `sourceVolumeMinor` / `sinkVolumeMinor` / `basketIndex` / `catalog[]` / `itemFlows[]` / `itemHoldings[]`。
- `FuguProposalBridge`（`FuguAiCommand.java:224-335`）が起動時・24h 安全網・取引後 dirty パスで:
  1. `worker.healthAsync()`（3 秒タイムアウト）→ 応答なしなら `plugin.getLogger().warning("schedule skip: worker DOWN")` で終了。
  2. `POST <worker-base-url>/v1/propose`（`X-Fugu-Proposal-Secret`、上限 1 MiB。既定 URL は `http://127.0.0.1:8788`、`WorkerClient.java:30`）。
  3. 応答提案を `ProposalVerifier` で検証（`BAD_DEPLOYMENT`・期限・禁止内容・スキーマ・HMAC）。
  4. `require-dual-approve` / `auto-apply-within-guardrail` に応じて PENDING または `OracleApplier.apply` → `PriceOracleService.apply`。
- Worker（`EconomyProposalWorkerMain.java`）は Jev（`jev-1.13.0`）で品目ごとの 7 段階 Score を取得し `JevAssembly.assemble` で署名済み提案を返す。Jev 失敗時は heuristic へフォールバック（`--jev-required` 指定時を除く）。

### 1.2 残存欠陥（B-222 Group 3 `#26`・現行コードで確認）

| ID | 重要度 | 箇所 | 現行コードの事実 |
|---|---|---|---|
| `[G3-M26-01]` `B222-D136` | P1 | `JsonMini.java` / `EconomyProposalWorkerMain.java:131` | `JsonMini` に深さ管理なし（`readValue`→`readObject`/`readArray` 再帰）。`/v1/propose` ハンドラは `catch (Exception err)` のみで `StackOverflowError` を捕捉しない → 応答未返却・接続ハング |
| `[G3-M26-02]` `B222-D137` | P1 | `JevClient.java:379`（保有量 `held` 合算）・`JevClient.java`（`buyQty + sellQty` 判定）、`JevAssembly.java:431`（`buyQty + sellQty`）、`EconomyProposalWorkerMain.java:274, 287, 618-626, 684-700` | 生の `long` 加算。`metrics(json)` は `indexOf("\"totalSupplyMinor\"")` 等の文字列検索＋キャスト。文字列フィールド内の同名キーで誤抽出、`Long.MAX_VALUE` 飽和値で負数反転 |
| `[G3-M26-03]` `B222-D251` | P2 | `EconomyProposalWorkerMain.java:59-70, 88, 155-162, 656-670` | `validateSecret` は空白と `dev-only-change-me` のみ検査（`--production` で 16 文字未満・プレースホルダ・非 ASCII を弾かない）。`args[++i]` 境界チェックなし。shutdown hook / executor / HttpClient のクローズなし |

- `docs/batches/` に B-226 計画書なし。`fugu-economy-proposal-worker` の最新変更は B-221-W1（`b86a1b9d`）、`JsonMini.java` は B-058 以降未変更。

### 1.3 運用で確認した事実（監査 P0 の根拠を含む）

1. **停止確認 `Assert-FuguTargetServerStopped` の仕組み**（`distribution/scripts/lib/infra-common.ps1:2370-2482`、呼び出し `stage-prod-26.2.ps1:1087,1196,2035,2045` / `rollback-26.2.ps1:280,407,532,554` / `restore-prod-26.2.ps1` / `backup-prod-26.2.ps1` / `maintenance-prod.ps1:768`）
   - `Get-FuguStartupPorts` は対象の `server.properties` の server-port、`media-gateway/start-gateway.bat`（--port 既定 8787）、`ai-worker/start-worker.bat`（--port 既定 8788）、`map-gateway/start-map-gateway.bat`（8789/8790）を起動ポートとして列挙し、いずれかが LISTEN なら `SERVER_RUNNING_PORT`。
   - さらに `Win32_Process` 走査で、対象の正規化パス文字列をコマンドラインに含む `java*` プロセスがあれば `SERVER_RUNNING_PROCESS`。
   - **帰結**: `slot-2` 内・8788 で常駐ワーカーを動かすと、他スロットの `stage-prod` や本番の `backup`/`rollback`/`restore` まで `COLD_STOP_REQUIRED` で止まる。→ スロット外・8798 の共有ワーカー方式へ変更（§2・§3.4〜3.6）。
2. **`slot-1/2/3` の Bridge 設定と worker 起動値の deployment-id 不一致**
   - `slot-1/2/3` の `ai-worker/start-worker.bat`: `--deployment-id "deploy-s3-paper-26.2-87"`（`stage-prod-26.2.ps1:1892` 固定）。
   - `slot-1/2/3` の `plugins/FuguProposalBridge/config.yml`: `deployment-id: "19c1e5a24eb5dfcdf859133a0448e41ed69d0a1166086a2db63d740eb0270e92"`。
   - `ProposalVerifier` は不一致を `BAD_DEPLOYMENT` で拒否。`live-test` の `ai-price` は Bridge 設定から deployment-id を読んで専用 8791 で worker を起動するため通るが、`start-worker.bat` の常駐/手動起動は不一致になる。
3. **検証スロットに常駐・自動再起動の仕組みがない**
   - `slot-3` 23:50:55 / `slot-1` 23:42:49 の `logs/latest.log` に `schedule skip: worker DOWN`。watchdog の予定タスク・プロセスなし。
4. **検証スロットの構成**
   - `controller/desired-state.json` の deploymentId は `dc7dd225…`（BOM）。Bridge 設定の deployment-id は `19c1e5a2…`（Bridge 設定は staging で自動更新されていない）。本バッチは Bridge 設定の `deployment-id` を正本として扱い、BOM の仕組み・Bridge の deployment-id 値は変更しない。
   - 秘密: Bridge 設定の `shared-secret`（dev 値 18 文字・`allow-dev-secret: true`）と `ai-worker/proposal-secret.txt` の先頭行は一致（同一プロセス内比較・値は非表示）。
   - `slot-2` の `ai-worker/typesafe-api-key.txt` は存在（107 バイト）。共有ワーカーはこれをコピーして実 Jev に使う（ユーザー承認済み）。
   - `slot-2`/`slot-3` の `maintenance.lock.json` は `CLEAR`。`instance-bootstrap.json` の backupRoot は両スロット存在。
   - 本番 `26.2 - コピー` は 2026-09-01 時点の旧スナップショット（8/11 の Kimi 時代 jar・8788 未起動）。**本バッチでは触らない**。
5. **ポート 8798 は未使用・既存スクリプト/コードに参照なし**（リポジトリ grep 0 件、LISTEN 0 件）。

---

## 2. 設計方針（要約）

1. **欠陥 3 件は最小変更で厳密に修正**し、再現テストを追加する。公開契約（HTTP 応答形式・提案スキーマ・HMAC・`start(String[])` の戻り値）は変えない。
2. **deployment-id は `plugins/FuguProposalBridge/config.yml` のトップレベル `deployment-id` を単一正本**とする。`start-worker.bat`・共有ワーカー設定はそこから読む。
3. **常駐はスロット外の共有ワーカー（port 8798）＋専用スーパーバイザ**で行う。既存 `watchdog-prod.ps1` / `register-user-tasks.ps1` は変更しない（世代拘束・SCHTASKS 静的テスト・COLD_STOP 問題を回避）。
4. **共有ワーカーは実 Jev キーで動作**（ユーザー承認）。検証スロットの価格自動変更は既存設定（auto-apply false / dual-approve true）のまま。`slot-1` は 8788 のまま未接触。
5. **Bridge の URL 変更は `slot-2`/`slot-3` の `worker-base-url` 行のみ**。原子的書換・バックアップ・SHA 記録。
6. **OS タスク登録は main 統合後に main チェックアウトから**行う（worktree パス参照を残さない）。スクリプト自身が worktree 配下なら拒否する。

---

## 3. 詳細設計

### 3.1 `ProposalSecretPolicy` の `fugu-proposal-contract` 移設（実装 1A）

- 新規: `fugu-proposal-contract/src/main/java/dev/fugu/proposal/ProposalSecretPolicy.java`
  - パッケージ `dev.fugu.proposal`、`public final class`。既存 `fugu-proposal-bridge/src/main/java/dev/fugu/proposal/bridge/ProposalSecretPolicy.java` のロジックをそのまま移し、必要な API を `public` にする:
    - `public static final String DEV_SECRET = "dev-only-change-me"`, `RESUPPLY_PLACEHOLDER`, `MIN_PRODUCTION_LENGTH = 16`, `MAX_SECRET_FILE_BYTES = 4096`
    - `public record Decision(boolean ok, String code, String secret, boolean devWarning)`（`Decision.fail` / `Decision.ready` は package-private のままでも可）
    - `public static boolean allowed(String secret, boolean allowDevSecret, boolean production)`
    - `public static Decision resolve(String inlineSecret, String secretFileSetting, Path serverRoot, boolean allowDevSecret, boolean production)`
    - `public static Decision accept(String secret, boolean allowDevSecret, boolean production)`
    - `public static Path resolveWithinRoot(String setting, Path serverRoot)`
    - `public static String firstLine(String text)`
  - 判定内容・理由コード・dev 警告の挙動は既存と完全一致させる。
- `fugu-proposal-bridge/src/main/java/dev/fugu/proposal/bridge/FuguProposalBridgePlugin.java`: `dev.fugu.proposal.ProposalSecretPolicy` を import。旧 `bridge/ProposalSecretPolicy.java` を削除。
- テスト: 既存 `ProposalSecretPolicyTest`（365 行）を `fugu-proposal-contract/src/test/java/dev/fugu/proposal/ProposalSecretPolicyTest.java` へ移設（package 行変更のみ、ケース削減禁止）。`fugu-proposal-bridge` 側の旧テスト削除。
- 注意: bridge / worker の JAR は contract クラスを同梱する（`build.gradle.kts` の `from(sourceSets.main.output)`）。重複・参照不整合に注意。

### 3.2 Worker 堅牢化（実装 1B・1C）

#### (a) `JsonMini` 深さ制限（`[G3-M26-01]`）

- `static final int MAX_DEPTH = 32;` を追加。
- `readValue(int depth)` / `readObject(int depth)` / `readArray(int depth)` に深さを渡し、`depth > MAX_DEPTH` で `IllegalArgumentException("json nesting too deep")` を投げる（再帰呼び出し前に判定し、`StackOverflowError` に到達させない）。`parse(String)` の公開シグネチャは維持。
- テスト（新規 `JsonMiniTest`）:
  - 深さ 32 以下のネスト配列・オブジェクトがパースできる。
  - 1,000 段以上のネスト（`[` 連結・`{"a":` 連結）が `StackOverflowError` ではなく `IllegalArgumentException` になる。
  - 通常集計 JSON（v2/v3/v4）が従来どおりパースできる。

#### (b) `/v1/propose` ハンドラと停止クローズ（`[G3-M26-01]`・`[G3-M26-03]`）

- ハンドラ全体を `try/finally` で囲み、`HttpExchange`（または response body）を確実にクローズする。`catch (Exception err)` に加えて `Throwable` も捕捉し、**500 `PROPOSE_FAIL`** を返してクローズする。`proposeGate.release()` は必ず `finally`（二重クローズ例外は握りつぶす）。
- `start(args)` の互換維持:
  - 内部で `Running`（`HttpServer server`, `ExecutorService pool`, `JevClient jev`）を持つ `AutoCloseable` を返す `static Running startRunning(String[] args)` を導入し、`static HttpServer start(String[] args)` は `startRunning(args).server()` を返す。
  - `main` は `startRunning` の結果を保持し、`Runtime.getRuntime().addShutdownHook` で `server.stop(0)` → `pool.shutdownNow()` → `jev.close()`（null 安全）を実行。その後 `Thread.currentThread().join()`（既存どおり）。
  - テストは `startRunning` を使い、`close()` 後に `((ExecutorService) server.getExecutor()).isShutdown()` を検証。
- 深いネストの `/v1/propose` テスト: 深さ 1,000 のボディ送信 → 10 秒以内に **500 `PROPOSE_FAIL`** が返り、その後の通常リクエストが 200 で成功する（ハングしない）。

#### (c) `metrics(json)` の構造化抽出（`[G3-M26-02]`）

- `metrics(String json)` を `JsonMini.parse(json)` ベースに変更:
  - ルートが `OBJECT` でない・パース不能なら全項目既定値（`gini=0.41`, `playerCount=0`, `totalSupplyMinor=0`, `sourceVolumeMinor=0`, `sinkVolumeMinor=0`, `basketIndex=1.0`）。
  - 各キーはルート直下の `NUMBER` のみ採用。数値は有限値のみ採用（NaN/Infinity 不可）。`playerCount` は `[0, Integer.MAX_VALUE]` へクランプ、他の `long` は `[0, Long.MAX_VALUE]` へクランプ。`gini`/`basketIndex` は有限値ならそのまま。
  - 文字列フィールド内の `"totalSupplyMinor":...` には反応しない。
- テスト:
  - 文字列フィールドに `"totalSupplyMinor":999999999` を仕込んだ JSON で、実フィールド値（例: 123）が採用される。
  - 欠落・型不一致（数値キーが文字列）・壊れた JSON で既定値になる。
  - 正常 JSON で従来と同じ `Metrics` 値。

#### (d) 飽和加算（`[G3-M26-02]`・実装 1C が `SaturatingMath.java` を新規作成）

- 新規 `fugu-economy-proposal-worker/src/main/java/dev/fugu/proposal/worker/SaturatingMath.java`:
  - `static long saturatedAdd(long a, long b)`: 負の入力は 0 に正規化し、`a > Long.MAX_VALUE - b` なら `Long.MAX_VALUE`。結果は常に非負。
  - `static int clampToNonNegativeInt(double v)`: 有限でなければ 0、`0..Integer.MAX_VALUE` にクランプ。
  - 必要なら `static long clampToNonNegativeLong(double v)`。
- 置換対象:
  - `JevClient.java:379` 付近（保有量 `held = players + bags + containers`）および `buyQty + sellQty` 判定。
  - `JevAssembly.java:431` 付近（`buyQty + sellQty`）と保有量関連の加算箇所。
  - `EconomyProposalWorkerMain.java:287` 付近（`row.buyQty() + row.sellQty()`）および `JevAssembly.Metrics` へ渡す `playerCount` のキャスト。
- 1B は `SaturatingMath.saturatedAdd` / `clampToNonNegativeInt` を利用する（**1C が先に `SaturatingMath.java` を作成してから 1B 着手**）。
- テスト: `Long.MAX_VALUE` を含む `itemHoldings` / `itemFlows` 入力で提案生成・`metrics` が負数にならない／例外にならない。既存の通常値テストが不変で PASS。

#### (e) シークレット検証（`[G3-M26-03]`・ユーザー確定: production 時のみ厳格化）

- `EconomyProposalWorkerMain.validateSecret(String secret, boolean production)` のシグネチャは維持。
- `production == true` のとき: `ProposalSecretPolicy.Decision d = ProposalSecretPolicy.accept(secret, false, true)` を呼び、`!d.ok()` なら `IllegalStateException("refusing proposal secret: " + d.code())`（値は出さない）。
- `production == false` のとき: **現行ロジックを維持**（空白/ null は `IllegalStateException("proposal secret is blank")`、`DEV_SECRET` は既存の WARNING を stderr へ、それ以外はそのまま受理）。
- 既存テスト `EconomyProposalWorkerMainTest`（`productionRejectsBlankAndDefaultSecretAndDevLogsWarning` 等）を完全維持。
- 追加テスト（新規）: `--production` + 短い（16 文字未満）シークレット / 既知プレースホルダ（`change-me` 等）/ 非 ASCII / 大文字小文字違い DEV → 起動失敗。`--production` + 16 文字以上 ASCII → 成功。非 production + 短い通常シークレット（既存テスト `"secret"` 等）→ 従来どおり成功。

#### (f) CLI 引数境界（`[G3-M26-03]`）

- `start(args)`・`runDiagnose(args)` の `args[++i]` をすべて境界チェック付きヘルパへ置換（例: `requiredValue(args, nextIndex, flag)` → 範囲外なら `IllegalArgumentException("missing value for " + flag)`）。`parseTradeGate` の `argValue` と同様のメッセージ体系。
- テスト: `--port` 単独、`--secret-file` 単独、`--jev-key-file` 単独、`--jev-diagnose` 単独等で `ArrayIndexOutOfBoundsException` ではなく `IllegalArgumentException`。

### 3.3 `stage-prod-26.2.ps1` の `start-worker.bat` deployment-id 整合（実装 1D）

- 新規 lib `distribution/scripts/lib/proposal-worker-ops.ps1`:
  - `Get-FuguProposalBridgeDeploymentId -TargetPath <target>`:
    - `<target>\plugins\FuguProposalBridge\config.yml` を UTF-8（BOM 許容）で読み、**トップレベル行のみ** `(?m)^deployment-id[ \t]*:[ \t]*(.+?)[ \t]*$` に一致させる（先頭空白を許す `^\s*` は使わない＝入れ子キー無視）。
    - 値は Trim。前後が一致する `"…"` または `'…'` なら内側を採用。引用符外の末尾 `# コメント` を除去。空・`{{` を含む未解決トークン・先頭 `#` は `$null`。
    - ファイルなし/読取不可は `$null`。**秘密値は扱わない**。
  - `Get-FuguProposalWorkerDeploymentId -TargetPath <target> -Fallback <string>`: 上記が取得できればそれ、なければ Fallback。
  - `Get-FuguStartWorkerBatContent -JavaHome <string> -DeploymentId <string> -GateLines <string>`: 既存 `start-worker.bat` テンプレート生成を関数化（`stage-prod` と同一内容を再現）。
- `stage-prod-26.2.ps1` の S10 の `start-worker.bat` 生成部（`L1872-1908` 付近）:
  - スクリプト先頭の lib 読込箇所に `proposal-worker-ops.ps1` を追加（無ければ警告付きスキップ等、既存の他 lib 読込に倣う）。
  - `$workerDeploymentId = Get-FuguProposalWorkerDeploymentId -TargetPath $Target -Fallback "deploy-s3-paper-26.2-87"` を `--deployment-id "$workerDeploymentId"` に埋め込む。
  - それ以外の `start-worker.bat` の内容（`.fugu-infra` ゲート、`SECRET_FILE` チェック、JAVA_HOME、コメント）は現行のまま。
- テスト（`test-b295-proposal-worker-ops.mjs`）: 一時 Fixture で
  - トップレベル `deployment-id: "abc"` → `abc`
  - シングルクォート `deployment-id: 'abc'` → `abc`
  - 引用符なし＋末尾空白＋コメント `deployment-id: abc   # note` → `abc`
  - 入れ子 `  deployment-id: nested` は無視（トップレベル値が採用される／トップレスのみなら `$null`）
  - 空・欠落・未解決トークン `{{DEPLOYMENT_ID}}` → `$null`
  - `Get-FuguStartWorkerBatContent` の出力に `--deployment-id "abc"` が入ること

### 3.4 共有ワーカーのプロビジョニング（実装 1D）

- 新規 `distribution/scripts/provision-verify-proposal-worker.ps1`:
  - パラメータ: `[string]$Root`（省略時は `FUGU_VERIFY_SHARED_ROOT` 環境変数、それも無ければ `%LOCALAPPDATA%\fugu-verify\shared-proposal-worker`）、`[string]$BridgeSlot = "slot-2"`、`[string]$JarPath`、`[switch]$Apply`、`[switch]$Force`。
  - ルート検証: 正規化後に `%LOCALAPPDATA%\fugu-verify\shared-proposal-worker` と一致すること（`FUGU_VERIFY_SHARED_ROOT` 指定時はその配下で、`slot-1`/`slot-2`/`slot-3`/本番パス配下・重複を拒否）。シンボリックリンク/リパースポイント拒否。`Root` が既存ならディレクトリであること。
  - 対象スロット検証: `BridgeSlot` は `slot-2` / `slot-3` のみ（`slot-1`・本番・不明は `TARGET_REFUSED` exit 2）。`Resolve-FuguTargetIdentity` を用いて `VERIFY_SLOT_2`/`VERIFY_SLOT_3` を確認。
  - 入力検証: `slot-2` の `plugins\FuguProposalBridge\config.yml` が存在し、`Get-FuguProposalBridgeDeploymentId` が非空（`BRIDGE_DEPLOYMENT_ID_MISSING`）。`slot-2`/`slot-3` 両方の Bridge 設定の deployment-id を比較し不一致なら `DEPLOYMENT_ID_DRIFT` で拒否。`slot-2\ai-worker\proposal-secret.txt` と `typesafe-api-key.txt` が存在（`REQUIRED_FILE_MISSING`）。Bridge 設定の `shared-secret` と `proposal-secret.txt` 先頭行の一致を**同一プロセス内で比較**し、不一致なら `SECRET_MISMATCH`（値は出さない）。
  - `-JarPath` 指定時は存在・`.jar`・読取可を確認。未指定時は既存 `<Root>\FuguEconomyProposalWorker.jar` を再利用（無ければ `JAR_SOURCE_REQUIRED`）。ハッシュを記録。
  - 配置（`-Apply` 時のみ）: `<Root>\FuguEconomyProposalWorker.jar`（変更時のみコピー）、`proposal-secret.txt`（コピーのみ・内容非出力）、`typesafe-api-key.txt`（同）、`worker-config.json`（UTF-8 BOM なし・原子的置換）:
    ```json
    {
      "schemaVersion": 1,
      "port": 8798,
      "host": "127.0.0.1",
      "deploymentId": "<bridge deployment-id>",
      "bridgeSlot": "slot-2",
      "jar": "<Root>\\FuguEconomyProposalWorker.jar",
      "secretFile": "<Root>\\proposal-secret.txt",
      "jevKeyFile": "<Root>\\typesafe-api-key.txt",
      "bridgeConfigs": ["<slot-2 bridge config>", "<slot-3 bridge config>"]
    }
    ```
  - Bridge 設定の書換（`-Apply` 時のみ）: `slot-2`/`slot-3` の `plugins\FuguProposalBridge\config.yml` のトップレベル `worker-base-url` 行を `worker-base-url: "http://127.0.0.1:8798"` に原子的置換。元ファイルは初回変更時に `<Root>\backups\<slot>-FuguProposalBridge-config.yml.bak`（既存なら上書きしない）へ保管。他行は不変。`slot-1` は対象外。
  - DryRun 出力: 1 行 JSON（`schemaVersion`, `dryRun`, `action`, `root`, `bridgeSlot`, `deploymentId`, `jarSha256`, `bridgeConfigs`, `changes`）。`-Apply` 時は `action: "APPLIED"|"NOOP"`、`changedFiles` 等。秘密値・秘密の長さ以外の情報は出力しない（deploymentId は秘密ではない）。
  - 冪等性: 既存 `worker-config.json` と同一かつ jar/secret/key に変更なしなら `NOOP`。`worker-config.json` が異なり `-Force` なしなら `EXISTING_DIFFERS` で拒否（deployment-id 変更時は `-Force`）。

### 3.5 共有ワーカーのスーパーバイザ（実装 1D）

- 新規 `distribution/scripts/verify-proposal-worker-supervisor.ps1`:
  - パラメータ: `[string]$Root`（省略時は `worker-config` と同じ解決）、`[int]$PollSeconds = 15`、`[switch]$Once`。
  - 起動時: `worker-config.json` を読む（無ければ `CONFIG_MISSING` 終了）。単一インスタンスロック `<Root>\supervisor.lock`（`FileShare.None`、`SUPERVISOR_ALREADY_RUNNING`）。ログ `<Root>\logs\supervisor.jsonl`（1 MiB × 3 世代）。状態 `<Root>\state.json`（原子的更新）。
  - 各サイクル:
    1. `http://127.0.0.1:<port>/health` へ 2 秒タイムアウトで GET → 200 かつ JSON `ok:true` なら `NORMAL`。所有記録があれば健康確認を記録。
    2. ポートが LISTEN していて健康でない → 非所有として `UNHEALTHY_HOLD`（絶対に kill しない）。
    3. ポート未 LISTEN:
       - `state.json` に所有記録（pid・startTimeUtc・commandLineSha256）があり、3 点一致のプロセスが生きていれば `ALIVE_UNHEALTHY`（起動直後猶予: 連続 2 サイクル health 失敗＆所有プロセス生存中は再起動しない。3 サイクル目に自所有 PID を 3 点確認の上で停止して再起動可）。
       - 所有プロセスが死亡/不在なら、サーキットブレーカ確認（直近 600 秒の起動回数 >= 3 なら `CIRCUIT_OPEN` で停止し、ログに記録・手動リセット待ち）。枠があれば java を `-WindowStyle Hidden` で起動（`Start-Process -PassThru`、stdout/stderr を `<Root>\logs\worker.out.log` / `worker.err.log` へリダイレクト）。起動直後に pid/startTime/commandLine 指紋を `state.json` へ記録。
    4. サイクル結果を JSON ログへ追記。`-Once` なら 1 サイクルで結果 JSON を標準出力へ出して終了（テスト用）。
  - 終了処理: `-Once` 以外で SIGINT/終了時、`finally` で自所有 PID が 3 点一致する場合のみ停止（`Stop-Process`）。非所有 PID は触らない。
  - 秘密非出力: コマンドラインには `--secret-file` 等のパスだけ（値は含まれない）。ログ・例外・標準出力に秘密ファイル内容を出さない。
  - コマンドライン: `<JAVA_HOME>\bin\java.exe -jar <Root>\FuguEconomyProposalWorker.jar --port 8798 --secret-file <Root>\proposal-secret.txt --deployment-id <id> --jev-key-file <Root>\typesafe-api-key.txt`（作業ディレクトリ `<Root>`）。Java は `fugu-env.ps1` の `Get-FuguJavaHome` で解決。
  - テスト: Node テストで純関数部分（config 読込・状態遷移の判定）をテスト可能な形に切り出す、または `-Once` を「ポート未使用・jar なし」の Fixture で実行して `CONFIG_MISSING`/`JAR_MISSING` 系の失敗を検証。実起動・kill→再起動は Phase 3 実機で検証。

### 3.6 OS タスク登録（実装 1D）

- 新規 `distribution/scripts/install-verify-worker-task.ps1`:
  - パラメータ: `[string]$Root`、`[switch]$Register`、`[switch]$Unregister`、`[switch]$Start`、`[switch]$Status`、`[string]$TaskName = "FuguVerifyProposalWorker"`、`[string]$SchtasksExe = "schtasks.exe"`（`-SchtasksExe` は `FUGU_B295_TEST_MODE=1` のときのみ許可、無断で任意 exe を実行させない）。
  - 排他: `-Register` / `-Unregister` / `-Start` / `-Status` のいずれか必須。
  - **worktree 拒否**: `$PSScriptRoot`（または supervisor スクリプトの絶対パス）が `.local\share\opencode\worktree\` を含む場合は `WORKTREE_SCRIPT_PATH_REFUSED` で exit 2（main チェックアウトから実行させる）。
  - コマンドライン: `powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "<PSScriptRoot>\verify-proposal-worker-supervisor.ps1" -Root "<Root>" -PollSeconds 15`。`$trValue = $commandLine -replace '"','\"'` を作り、`/TR "$trValue"` として渡す（PowerShell 5.1 の配列引数で引用符が壊れないよう、既存 `register-user-tasks.ps1` の 55 行目と同じ方式）。
  - `-Register`: `schtasks.exe /Create /SC ONLOGON /RL LIMITED /TN <TaskName> /TR <trValue> /F` → 終了コード 0 を確認 → `/Query /TN <TaskName>` で存在確認。`/RU` は指定しない（当前ユーザー既定）。アクセス拒否（終了コード 1 かつ出力にアクセス拒否/ACCESS DENIED）は `TASK_REGISTER_ACCESS_DENIED` で exit 2 とし、**管理者への昇格・管理者タスク化は行わずユーザー確認を促す**。
  - `-Start`: `/Run /TN <TaskName>`、その後 `/Query /TN <TaskName>` で `Running` または登録確認。
  - `-Unregister`: `/Delete /TN <TaskName> /F` → `/Query` で不在確認。スーパーバイザ/worker プロセスは自動停止しない（別途 `-Root` の `state.json` 所有 PID のみを `verify-proposal-worker-supervisor.ps1` 停止手順で止める。ops docs に記載）。
  - `-Status`: `/Query /TN <TaskName> /V /FO LIST` の要約（登録有無・状態・実行パス文字列）を JSON 出力。実行パスに worktree が含まれないか確認。
  - 出力: 1 行 JSON。エラーは `{error: CODE}` と exit 2（拒否）/1（その他）。
  - テスト（Node）: `FUGU_B295_TEST_MODE=1` ＋ スタブ `schtasks` スクリプト（引数を記録して exit 0 を返す）で `-Register`・`-Unregister`・`-Start` の引数と `/TR` の引用符エスケープを検証。worktree パス拒否・フラグなし拒否・アクセス拒否時の分岐を検証。

### 3.7 運用手順・注意（`docs/ops/ECONOMY-WORKER.md`）

- 構成図: 匿名集計 → Bridge（slot-2/3 は `worker-base-url: http://127.0.0.1:8798`）→ 共有ワーカー 8798（実 Jev・`mode=jev`）→ 検証 → PENDING / Oracle。`slot-1` は従来どおり 8788。
- `worker DOWN` の意味、確認コマンド（`GET /health`、`schtasks /Query`、supervisor ログ、`state.json`、`fugu-coord`）。
- deployment-id 正本は Bridge 設定トップレベル `deployment-id`。共有ワーカー設定・`start-worker.bat` はこれに追随。
- 手順:
  1. ビルド: `:fugu-economy-proposal-worker:jar`。
  2. プロビジョン: `provision-verify-proposal-worker.ps1 -Apply -JarPath <jar>`（DryRun 既定）。
  3. タスク登録（main チェックアウトから）: `install-verify-worker-task.ps1 -Register -Start`。
  4. 確認: `schtasks /Query /TN FuguVerifyProposalWorker /V`、`GET http://127.0.0.1:8798/health`、supervisor ログ。
  5. 解除: `install-verify-worker-task.ps1 -Unregister` → スーパーバイザ停止（所有 PID のみ）。
- **実 Jev の副作用**: 検証スロットの Paper 起動・24h・取引後で実 API が呼ばれる（有料）。提案は PENDING のみで価格は自動変更されない。`slot-1` は 8788 のまま影響なし。
- **COLD_STOP 非干渉**: 共有ワーカーは 8798・スロット外パスのため `Assert-FuguTargetServerStopped` に掛からない。将来ポート番号や配置を変える場合は `Get-FuguStartupPorts` とパス走査を再確認すること。
- **再ステージ/設定変更時**: `slot-2`/`slot-3` の Bridge 設定が上書きされた場合や deployment-id が変わった場合は `provision ... -Apply` を再実行。スーパーバイザはスロット世代に依存しないため自動再起動は継続する。
- 本番は対象外（明示 OK 時に別手順・別バッチ）。旧本番スナップショットの注意も記載。

---

## 4. テスト計画（まとめ）

| 種別 | 対象 | 期待 |
|---|---|---|
| 単体 | `:fugu-proposal-contract:test` | 移設した `ProposalSecretPolicyTest` 全ケース PASS（既存と同数以上） |
| 単体 | `:fugu-proposal-bridge:test` | 全 PASS（`ProposalSecretPolicy` import 後も既存件数維持） |
| 単体 | `:fugu-economy-proposal-worker:test` | 全 PASS＋新規: 深さ制限/通常パース、深い JSON で 500 `PROPOSE_FAIL` 返却＆後続 200、metrics 誤抽出耐性・既定値、飽和加算、production シークレット（非 production 現行維持）、CLI 境界、close |
| ビルド | `:fugu-economy-proposal-worker:jar` | 成功・JAR 内容に `dev/fugu/proposal/ProposalSecretPolicy.class`・`SaturatingMath.class`・worker クラス |
| Node | `node distribution/scripts/test-b295-proposal-worker-ops.mjs` | PASS（deployment-id regex 全ケース、stage-prod bat 内容、provision の DryRun/Apply/冪等/Force/拒否、install-task の stub 登録/解除/開始/拒否/worktree 拒否） |
| Node 回帰 | `node distribution/scripts/test-b221d-watchdog.mjs` | **無変更で**既存全 PASS（116 passed 以上） |
| ライブ | `live-test.ps1 -Scenario ai-price`（slot-2） | 2 回連続 PASS（overlay/設定復元込み） |
| 共有ワーカー実機 | slot-2 予約下・supervisor 直接起動 | `/health` 200・`mode=jev`・`model=jev-1.13.0`・deployment-id 一致提案・kill→15 秒以内再起動（新 PID/health 200） |
| COLD_STOP 非干渉 | 稼働中に読み取り専用 `Assert-FuguTargetServerStopped` | slot-1/slot-2/slot-3/本番で `stopped=true`、`Get-FuguStartupPorts` に 8798 なし |
| 常駐有効化 | main 統合後 main からタスク登録 | `FuguVerifyProposalWorker`・`ONLOGON`/`LIMITED`・実行パスが worktree 外・タスク経由の自動再起動 |
| パトロール | A/B/C（Ember）＋D（Savant） | P0=0 / P1=0（差分再確認含む） |
| Visual QA | — | 変更がサーバー/スクリプトのみで UI なし。**N/A** と明記 |

---

## 5. リスクと対策

| リスク | 対策 |
|---|---|
| `ProposalSecretPolicy` 移設で Bridge の判定が変わる | 既存テスト全件移設＋import のみの変更、旧クラス削除後の重複なし確認、patrol A |
| `JsonMini` 深さ制限で正常な集計 JSON が拒否される | 既存 v2/v3/v4 テストと実サンプルで 32 段以内を確認。上限超過は明示エラー |
| `metrics` パース変更で既定値挙動が変わる | 既存テスト＋欠落/型不一致/壊れ JSON の既定値テストを追加 |
| 秘密値の漏洩（共有ルート配置・ログ・証跡） | 共有ルートは `%LOCALAPPDATA%` 配下・Git 管理外。スクリプト/ログ/証跡に値を出さない。監査で grep。テストは固定ダミー値のみ |
| 共有ワーカーが COLD_STOP を塞ぐ | 8798（起動スクリプト未記載）＋スロット外パス。Phase 3 で実測検証。将来変更時も同チェック |
| 実 Jev コスト・PENDING 提案増 | ユーザー承認済み。検証スロットは自動適用なし。運用手順・docs に明記。`slot-1` は 8788 のままで共有ワーカーに届かない |
| スーパーバイザの多重起動・所有権誤認 | 単一インスタンスロック、所有 PID の 3 点一致（PID・起動時刻・コマンドライン指紋）、非所有プロセス非停止、サーキットブレーカ |
| 再ステージで Bridge の URL が戻る・deployment-id が変わる | 既存 staging は Bridge 設定を上書きしない想定を Phase 3 で確認。変わった場合は `provision -Apply` 再実行を docs に明記 |
| タスク登録の権限不足・worktree 参照 | 登録は main 統合後に main から。スクリプトが worktree パスを拒否。アクセス拒否時はユーザー確認（無断昇格なし） |
| stage-prod の他レーン変更と競合 | 着手前に worktree 最新化とファイル重複確認。変更は開始バッチ生成節と lib 読込のみに限定 |
| 他レーンが `slot-2` を使用中 | `fugu-coord.ps1 reserve` で予約取得してからライブ・共有ワーカー実機検証を実施 |
