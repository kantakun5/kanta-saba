# B-295 設計メモ — 経済価格提案ワーカー堅牢化＋検証専用共有ワーカー常駐・自動再起動

- 作成: 2026-12-20（改訂: 2026-12-20 初回 NO-GO・2回目/3回目 CONDITIONAL 対応）
- バッチ: B-295
- 状態: 計画（最終監査官の差分再確認待ち）
- 基準: `main` `e0929e6f`（改訂時点）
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
| 秘密検証の範囲 | **production モード（`--production` フラグまたは環境変数 `FUGU_PROPOSAL_PRODUCTION` / `FUGU_PRODUCTION` が真）の時のみ共通ポリシーで厳格化**。非 production は現行挙動維持 |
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
| `[G3-M26-02]` `B222-D137` | P1 | `JevClient.java:379`（保有量 `held` 合算）、`JevAssembly.java:431`（`buyQty + sellQty`）、`EconomyProposalWorkerMain.java:274, 287, 618-626, 684-700` | 生の `long` 加算。`metrics(json)` は `indexOf("\"totalSupplyMinor\"")` 等の文字列検索＋キャスト。文字列フィールド内の同名キーで誤抽出、`Long.MAX_VALUE` 飽和値で負数反転 |
| `[G3-M26-03]` `B222-D251` | P2 | `EconomyProposalWorkerMain.java:59-70, 88, 155-162, 656-670` | `validateSecret` は空白と `dev-only-change-me` のみ検査（production で 16 文字未満・プレースホルダ・非 ASCII を弾かない）。`args[++i]` 境界チェックなし。shutdown hook / executor / HttpClient のクローズなし |

- `docs/batches/` に B-226 計画書なし。`fugu-economy-proposal-worker` の最新変更は B-221-W1（`b86a1b9d`）、`JsonMini.java` は B-058 以降未変更。

### 1.3 運用で確認した事実（監査 P0 の根拠を含む）

1. **停止確認 `Assert-FuguTargetServerStopped` の仕組み**（`distribution/scripts/lib/infra-common.ps1:2370-2482`、呼び出し `stage-prod-26.2.ps1:1087,1196,2035,2045` / `rollback-26.2.ps1:280,407,532,554` / `restore-prod-26.2.ps1` / `backup-prod-26.2.ps1` / `maintenance-prod.ps1:768`）
   - `Get-FuguStartupPorts` は対象の `server.properties`、`media-gateway/start-gateway.bat`（--port 既定 8787）、`ai-worker/start-worker.bat`（--port 既定 8788）、`map-gateway/start-map-gateway.bat`（8789/8790）を起動ポートとして列挙し、いずれかが LISTEN なら `SERVER_RUNNING_PORT`。
   - さらに `session.lock` と jar を**排他オープン**し、`Win32_Process` 走査で対象の正規化パス文字列をコマンドラインに含む `java*` プロセスがあれば `SERVER_RUNNING_PROCESS`。**排他ロックを取るため本番・`slot-1` では実行しない**（読み取り専用の `Get-FuguStartupPorts` と CIM 走査のみ）。
   - **帰結**: `slot-2` 内・8788 で常駐ワーカーを動かすと、他スロットの `stage-prod` や本番の `backup`/`rollback`/`restore` まで `COLD_STOP_REQUIRED` で止まる。→ スロット外・8798 の共有ワーカー方式へ変更。
2. **`slot-1/2/3` の Bridge 設定と worker 起動値の deployment-id 不一致**
   - `slot-1/2/3` の `ai-worker/start-worker.bat`: `--deployment-id "deploy-s3-paper-26.2-87"`（`stage-prod-26.2.ps1:1892` 固定）。
   - `slot-1/2/3` の `plugins/FuguProposalBridge/config.yml`: `deployment-id: "19c1e5a24eb5dfcdf859133a0448e41ed69d0a1166086a2db63d740eb0270e92"`。
   - `ProposalVerifier` は不一致を `BAD_DEPLOYMENT` で拒否。`live-test` の `ai-price` は Bridge 設定から deployment-id を読んで専用 8791 で worker を起動するため通るが、`start-worker.bat` の常駐/手動起動は不一致になる。
3. **検証スロットに常駐・自動再起動の仕組みがない**
   - `slot-3` 23:50:55 / `slot-1` 23:42:49 の `logs/latest.log` に `schedule skip: worker DOWN`。watchdog の予定タスク・プロセスなし。
4. **検証スロットの構成**
   - `controller/desired-state.json` の deploymentId は `dc7dd225…`（BOM）。Bridge 設定の deployment-id は `19c1e5a2…`（Bridge 設定は staging で自動更新されていない）。本バッチは Bridge 設定のトップレベル `deployment-id` を正本として扱い、BOM の仕組み・Bridge の deployment-id 値は変更しない。
   - 秘密: `slot-2`/`slot-3` の Bridge 設定は inline `shared-secret`（dev 値 18 文字・`allow-dev-secret: true`）。`ai-worker/proposal-secret.txt` の先頭行と一致（同一プロセス内比較・値は非表示）。`shared-secret-file` があれば Bridge はそちらを優先する（`ProposalSecretPolicy.java:58`）。
   - `slot-2` の `ai-worker/typesafe-api-key.txt` は存在（107 バイト）。共有ワーカーはこれをコピーして実 Jev に使う（ユーザー承認済み）。
   - `slot-2`/`slot-3` の `maintenance.lock.json` は `CLEAR`。`instance-bootstrap.json` の backupRoot は両スロット存在。
   - 本番 `26.2 - コピー` は 2026-09-01 時点の旧スナップショット（8/11 の Kimi 時代 jar・8788 未起動）。**本バッチでは触らない**。
5. **ポート 8798 は未使用・既存スクリプト/コードに参照なし**（リポジトリ grep 0 件、LISTEN 0 件）。
6. **Bridge の設定読み込み**（`FuguProposalBridgePlugin.java:57`、`WorkerClient.java:30`）: `worker-base-url` は `onEnable` で一度だけ読む。変更反映には **Paper 再起動が必要**。
7. **`plugins/*/config.yml` は実効設定（effectiveConfigInputs）に含まれ世代 ID の計算に入る**（`asset-registry.json:136`、`infra-common.ps1:2312-2320`）。手動編集は正規の stage と同じ扱いではなく、次回 stage で世代再計算される。
8. **`stage-prod-26.2.ps1` に DryRun スイッチは無い**（パラメータは `-SkipBuild` 等のみ）。実 stage は予約スロットで実行する。`rollback-26.2.ps1` の `-DryRun` は Step 0-4 前に exit するため停止確認を通らない。

---

## 2. 設計方針（要約）

1. **欠陥 3 件は最小変更で厳密に修正**し、再現テストを追加する。公開契約（HTTP 応答形式・提案スキーマ・HMAC・`start(String[])` の戻り値）は変えない。
2. **deployment-id は `plugins/FuguProposalBridge/config.yml` のトップレベル `deployment-id` を単一正本**とする。`start-worker.bat`・共有ワーカー設定はそこから読む。
3. **常駐はスロット外の共有ワーカー（port 8798）＋専用スーパーバイザ**で行う。既存 `watchdog-prod.ps1` / `register-user-tasks.ps1` は変更しない。
4. **共有ワーカーは実 Jev キーで動作**（ユーザー承認）。検証スロットの価格自動変更は既存設定のまま（PENDING のみ）。`slot-1` は 8788 のまま未接触。
5. **Bridge の URL 変更は `slot-2`/`slot-3` の `worker-base-url` 行のみ**。両スロットの有効リース（`acquire`）＋停止＋CLEAR＋op.lock 取得可を前提に原子的書換（完了後 `release`）。反映は Paper 再起動。
6. **OS タスク登録は main 統合後に main チェックアウトから**行う。git による worktree 判定で拒否し、XML 登録で 72 時間制限を排除する。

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
- aggregate は契約上 JSON のため、`buildProposal` 冒頭（空/`{}` の fixture 分岐の後）で `JsonMini.parse(aggregateJson)` により構文検証する。深さ超過に加えて一般の不正 JSON も **500 `PROPOSE_FAIL`** とし、部分抽出データで署名提案を作らない（fail-closed。パトロール B-01 で妥当判定済み）。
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
  - `JevClient.java:379` 付近（保有量 `held = players + bags + containers`）。`JevClient.java` に `buyQty + sellQty` の加算は無い（`JevClient.java:264-265, 382, 402-403` は他フィールド）。
  - `JevAssembly.java:431` 付近（`buyQty + sellQty`）と保有量関連の加算箇所。
  - `EconomyProposalWorkerMain.java:287` 付近（`row.buyQty() + row.sellQty()`）および `JevAssembly.Metrics` へ渡す `playerCount` のキャスト。
- 1B は `SaturatingMath.saturatedAdd` / `clampToNonNegativeInt` を利用する（**1C が先に `SaturatingMath.java` を作成してから 1B 着手**）。
- テスト: `Long.MAX_VALUE` を含む `itemHoldings` / `itemFlows` 入力で提案生成・`metrics` が負数にならない／例外にならない。既存の通常値テストが不変で PASS。

#### (e) シークレット検証（`[G3-M26-03]`・ユーザー確定: production モード時のみ厳格化）

- production モードの定義は既存 `isProductionEnv()`（`EconomyProposalWorkerMain.java:53,643-654`）に従う: `--production` フラグ、または環境変数 `FUGU_PROPOSAL_PRODUCTION` / `FUGU_PRODUCTION` が真（`true`/`1`/`yes` 大文字小文字無視・前後空白除去）。
- `EconomyProposalWorkerMain.validateSecret(String secret, boolean production)` のシグネチャは維持。
- `production == true` のとき: `ProposalSecretPolicy.Decision d = ProposalSecretPolicy.accept(secret, false, true)` を呼び、`!d.ok()` なら `IllegalStateException("refusing proposal secret: " + d.code())`（値は出さない）。
- `production == false` のとき: **現行ロジックを維持**（空白/ null は `IllegalStateException("proposal secret is blank")`、`DEV_SECRET` は既存の WARNING を stderr へ、それ以外はそのまま受理）。
- 既存テスト `EconomyProposalWorkerMainTest`（`productionRejectsBlankAndDefaultSecretAndDevLogsWarning` 等）を完全維持。
- 追加テスト（新規）: production モード（フラグ経路および環境変数経路の両方）で短い（16 文字未満）シークレット / 既知プレースホルダ（`change-me` 等）/ 非 ASCII / 大文字小文字違い DEV → 起動失敗。production + 16 文字以上 ASCII → 成功。非 production + 短い通常シークレット（既存テスト `"secret"` 等）→ 従来どおり成功。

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
  - スクリプト先頭の lib 読込箇所に `proposal-worker-ops.ps1` を追加。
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
  - パラメータ: `[string]$Root`（省略時は `FUGU_VERIFY_SHARED_ROOT` 環境変数、それも無ければ `%LOCALAPPDATA%\fugu-verify\shared-proposal-worker`）、`[string]$BridgeSlot = "slot-2"`、`[string]$JarPath`、`[string]$CoordOwner`、`[switch]$Apply`、`[switch]$Force`。
  - ルート検証: 正規化後に既定の共有ルートと一致（`FUGU_VERIFY_SHARED_ROOT` 指定時はその値）し、`slot-1`/`slot-2`/`slot-3`/本番パス配下・**リポジトリ配下**・重複を拒否。シンボリックリンク/リパースポイント拒否。`Root` が既存ならディレクトリであること。
  - 対象スロット検証: `BridgeSlot` は `slot-2` / `slot-3` のみ（`slot-1`・本番・不明は `TARGET_REFUSED` exit 2）。`Resolve-FuguTargetIdentity` で `VERIFY_SLOT_2`/`VERIFY_SLOT_3` を確認。
  - **`BridgeSlot` の役割**: `-BridgeSlot`（既定 `slot-2`）を基準スロットとし、deployment-id の取得元・`proposal-secret.txt` と `typesafe-api-key.txt` のコピー元・`worker-config.json` の `bridgeSlot` に一貫して使う（以下の `<BridgeSlot>` 表記）。
  - 入力検証: `<BridgeSlot>` の `plugins\FuguProposalBridge\config.yml` が存在し、`Get-FuguProposalBridgeDeploymentId` が非空（`BRIDGE_DEPLOYMENT_ID_MISSING`）。`slot-2`/`slot-3` 両方の Bridge 設定の deployment-id を比較し不一致なら `DEPLOYMENT_ID_DRIFT`。
  - **実効秘密の検証（PB-05）**: 新規 lib 関数 `Get-FuguSlotEffectiveBridgeSecret -TargetPath <slot>`（`proposal-worker-ops.ps1`）:
    - Bridge の `ProposalSecretPolicy.resolve` と同じ順: トップレベル `shared-secret-file` が非空ならスロットルート内に限定して解決（外・symlink は拒否）し先頭行（BOM 除去・CR/LF 切断・Trim）。無ければトップレベル inline `shared-secret` を Trim。inline が空なら `allow-dev-secret: true` かつ `production: false` のときのみ `dev-only-change-me`。それ以外はエラー。
    - slot-2 / slot-3 の実効秘密を比較し不一致なら `SECRET_DRIFT`。`<BridgeSlot>` の `ai-worker\proposal-secret.txt` 先頭行（BOM/CRLF 正規化）と一致しなければ `SECRET_MISMATCH`。値・ハッシュは出力しない（真偽のみ）。
  - `-JarPath` 指定時は存在・`.jar`・読取可を確認。未指定時は既存 `<Root>\FuguEconomyProposalWorker.jar` を再利用（無ければ `JAR_SOURCE_REQUIRED`）。ハッシュ記録。
  - 配置（`-Apply` 時のみ）: `<Root>\FuguEconomyProposalWorker.jar`、`proposal-secret.txt`（`<BridgeSlot>` のコピー・内容非出力）、`typesafe-api-key.txt`（`<BridgeSlot>` のコピー・内容非出力）、`worker-config.json`（UTF-8 BOM なし・原子的置換、既存と異なり `-Force` なしなら `EXISTING_DIFFERS`）:
    ```json
    {
      "schemaVersion": 1,
      "port": 8798,
      "host": "127.0.0.1",
      "deploymentId": "<bridge deployment-id>",
      "bridgeSlot": "slot-2",
      "unhealthyCycles": 3,
      "jar": "<Root>\\FuguEconomyProposalWorker.jar",
      "secretFile": "<Root>\\proposal-secret.txt",
      "jevKeyFile": "<Root>\\typesafe-api-key.txt",
      "bridgeConfigs": ["<slot-2 bridge config>", "<slot-3 bridge config>"]
    }
    ```
  - **`-Apply` のスロット前提（PB-03 / PC-01）**:
    - `-CoordOwner` 必須。有効リース（`status -Json` の `activeLease`）は **`fugu-coord.ps1 acquire -Owner <owner> -Slot slot-2 -Resources verify-server`** と **`-Slot slot-3 -Resources verify-server`** で取得する（`reserve` は予約のみで `activeLease` を作らない。事前予約がある場合は `reserve`→`acquire -ReservationId <id>` で消費）。`fugu-coord.ps1 status -Json` で `slot-2`/`slot-3` 両方に owner == `-CoordOwner` の有効リースがあることを確認（無ければ `SLOT_NOT_RESERVED`）。`-Apply` 完了後に両リースを `release` する。
    - 両スロットの `maintenance.lock.json` が `CLEAR`（`INFRA_NOT_CLEAR`）。
    - 両スロットの server port（`server.properties` の server-port）が LISTEN していない（`SLOT_NOT_STOPPED`）。加えて `ai-worker/start-worker.bat` のポート等、`Get-FuguStartupPorts` の各ポートが LISTEN していないこと（読み取りのみ）。
    - 両スロットの `op.lock` を `FileShare.None` で開いて即解放できること（`OP_LOCK_BUSY`）。取得中は他操作をしない。
  - Bridge 設定の書換（`-Apply` 時のみ）: `slot-2`/`slot-3` の `plugins\FuguProposalBridge\config.yml` のトップレベル `worker-base-url` 行を `worker-base-url: "http://127.0.0.1:8798"` に原子的置換。元ファイルは初回変更時に `<Root>\backups\<slot>-FuguProposalBridge-config.yml.bak`（既存なら上書きしない）へ保管。他行は不変。`slot-1` は対象外。変更前後の SHA-256 を出力に含める（秘密ではない）。
  - **基盤状態・世代の記録（PB-08 / PC-02）**:
    - 各スロットの `.fugu-infra\instance-bootstrap.json` を読み `backupRoot` を取得し、`Inspect-FuguInfraState -Target <slot> -BackupRoot <backupRoot>` を `-Apply` 前後で実行して分類・predicates・corruptFiles を記録（`-BackupRoot` なしでは常に `DIRTY_ABORTED` になるため必須。実スロットで `backupRoot` 不在/不正は `INFRA_BOOTSTRAP_INVALID` で拒否）。
    - 各スロットの `controller\desired-state.json`（無ければ `.fugu-infra\generation-state.json`）から 64 hex の `deploymentId`（BOM）を取得し、`Get-FuguGenerationId -Target <slot> -DeploymentId <64hex>` の再計算成功を前後で記録する。Bridge 設定の deployment-id（`19c1e5a2…` 等、BOM とは別値）は **渡さない**。64 hex が取得できない実スロットは fail-closed（`BOM_DEPLOYMENT_ID_MISSING`）。
    - Node 合成 Fixture（`FUGU_B295_TEST_MODE=1`・infra ファイル不在）では `infraBefore`/`infraAfter` を `notApplicable`、世代再計算を `skipped` とし分類変化判定もスキップする。
    - 分類が `MANAGED` から変わった場合は警告を出し、`-Force` なしなら書き込みをロールバックする（`INFRA_CLASS_CHANGED`）。
    - 出力 JSON に `infraBefore` / `infraAfter`（各スロットの `classification`, `backupRoot`, `bomDeploymentId` 有無, `generationRecomputeOk`）を含める。
  - DryRun 出力: 1 行 JSON（`schemaVersion`, `dryRun`, `action`, `root`, `bridgeSlot`, `deploymentId`, `jarSha256`, `bridgeConfigs`, `changes`, `infraBefore`, `infraAfter`, `secretChecks`）。`-Apply` 時は `action: "APPLIED"|"NOOP"`、`changedFiles` 等。秘密値は一切出力しない。
  - 冪等性: 既存 `worker-config.json` と同一かつ jar/secret/key に変更なしなら `NOOP`（プロビジョン自体は `-Force` 不要、ただし `-Apply` のスロット前提チェックは行う）。

### 3.5 共有ワーカーのスーパーバイザ（実装 1D）

- 新規 `distribution/scripts/verify-proposal-worker-supervisor.ps1`:
  - パラメータ: `[string]$Root`（省略時は既定共有ルート）、`[int]$PollSeconds = 15`、`[switch]$Once`。
  - 起動時: `worker-config.json` を読む（無ければ `CONFIG_MISSING` 終了）。単一インスタンスロック `<Root>\supervisor.lock`（`FileShare.None`、`SUPERVISOR_ALREADY_RUNNING`）。スーパーバイザログ `<Root>\logs\supervisor.jsonl`（1 MiB × 3 世代）。状態 `<Root>\state.json`（原子的更新）。
  - 各サイクル（判定順）:
    1. `GET http://127.0.0.1:<port>/health`（2 秒タイムアウト）→ 200 かつ JSON `ok:true` なら `NORMAL`。不健康カウンタを 0 にリセット。
    2. 健康でない場合、`Get-NetTCPConnection -State Listen -LocalPort <port>` で LISTEN の有無と `OwningProcess` を取得:
       - **LISTEN あり**: `state.json` の所有記録（PID・startTimeUtc・commandLineSha256）と 3 点照合。
         - **所有一致（PB-02）**: 不健康連続サイクル数をインクリメント（state に保存）。`unhealthyCycles`（既定 3＝約 45 秒）未満なら `UNHEALTHY_OWNED_WAIT`。到達したら 3 点確認の上でその PID を停止（`Stop-Process -Id`）し、サーキットブレーカ確認の上で再起動を試みる（この再起動も直近 600 秒の起動回数に計上）。成功時は `RESTARTED_AFTER_UNHEALTHY`、枠超過なら `CIRCUIT_OPEN`。
         - **所有不一致**: `UNHEALTHY_HOLD`（絶対に停止しない・再起動もしない）。
       - **LISTEN なし**:
         - `state.json` の所有プロセスが 3 点一致で生存中なら `ALIVE_UNHEALTHY_WAIT`（起動直後猶予。連続 `unhealthyCycles` 回不健康なら 3 点確認の上で停止して再起動、サーキット計上）。
         - 所有プロセスが死亡/不在なら、サーキットブレーカ確認（直近 600 秒の起動回数 >= 3 なら `CIRCUIT_OPEN`）。枠があれば java を `-WindowStyle Hidden` で起動（`Start-Process -PassThru`、stdout/stderr を `<Root>\logs\worker-<起動世代連番>-out.log` / `-err.log` へリダイレクト。**世代切替方式で、実行中ファイルはリネームせず最新 5 世代を超えた古い世代を削除**（PB-09））。起動直後に pid/startTime/commandLine 指紋を `state.json` へ記録し `action: "STARTED"`。
    3. サイクル結果を JSON ログへ追記。`-Once` なら 1 サイクルで結果 JSON を標準出力へ出して終了（テスト用）。
  - 終了処理: 非 `-Once` の終了時（finally）、自所有 PID が 3 点一致する場合のみ停止。非所有 PID は触らない。
  - 秘密非出力: コマンドラインはパスのみ（値なし）。ログ・例外・標準出力に秘密ファイル内容を出さない。
  - コマンドライン: `<JAVA_HOME>\bin\java.exe -jar <Root>\FuguEconomyProposalWorker.jar --port <port> --secret-file <Root>\proposal-secret.txt --deployment-id <id> --jev-key-file <Root>\typesafe-api-key.txt`（作業ディレクトリ `<Root>`）。Java は `fugu-env.ps1` の `Get-FuguJavaHome` で解決。
  - テスト（Node）: `-Once`＋モック HTTP サーバー（LISTEN するが `/health` に 200/ok を返さない、または返す）で:
    - 非所有プロセスが LISTEN 中 → `UNHEALTHY_HOLD`（プロセスが生存したままであること）。
    - 所有記録をモックプロセス（CIM の PID・起動時刻・コマンドライン指紋）に一致させ、テスト用 `worker-config.json` の `unhealthyCycles: 1` で `-Once` 実行 → 所有プロセス停止＋再起動試行（jar なし Fixture なら起動失敗/circuit 計上を確認。モックはテストが起動したプロセスなので停止可）。
    - 健康応答 → `NORMAL`。`CONFIG_MISSING` 等の失敗系。

### 3.6 OS タスク登録（実装 1D）

- 新規 `distribution/scripts/install-verify-worker-task.ps1`:
  - パラメータ: `[string]$Root`、`[switch]$Register`、`[switch]$Unregister`、`[switch]$Start`、`[switch]$Status`、`[string]$TaskName = "FuguVerifyProposalWorker"`、`[string]$SchtasksExe = "schtasks.exe"`（`-SchtasksExe` は `FUGU_B295_TEST_MODE=1` のときのみ許可）。
  - 排他: `-Register` / `-Unregister` / `-Start` / `-Status` のいずれか必須。
  - **worktree 拒否（PB-07 / PC-03）**: lib 関数 `Test-FuguScriptPathIsWorktree -Path <dir>` を実装:
    - `git -c core.quotepath=false -C <dir> rev-parse --path-format=absolute --git-dir --git-common-dir` を UTF-8 出力（`[Console]::OutputEncoding` / `$OutputEncoding` を UTF-8 にして取得。非 ASCII パス「じさく」対応）で実行し、`--git-dir` と `--git-common-dir` をそれぞれ正規化（`[System.IO.Path]::GetFullPath` 等）して比較。異なる場合は worktree → 拒否。`--path-format=absolute` 非対応の古い git では `<dir>` 基準で相対パスを結合して正規化する。
    - さらに `git -c core.quotepath=false -C <dir> worktree list --porcelain` の先頭エントリ（main チェックアウト）のパスを正規化し、スクリプトパスがその配下でなければ拒否。
    - git が利用できない/エラー時は fail-closed で拒否。
    - 対象は `$PSScriptRoot`（installer）と supervisor スクリプト絶対パスの両方。**適用は `-Register` のみ**（`-Status` は `worktreePathDetected` を表示、`-Start`/`-Unregister` は許可）。拒否コード `WORKTREE_SCRIPT_PATH_REFUSED` exit 2。
  - **タスク XML 生成（PB-04）**: lib 関数 `New-FuguVerifyWorkerTaskXml -SupervisorPath <string> -Root <string> -PollSeconds <int> -UserId <string>` を純関数化（`<Command>powershell.exe</Command>`、`<Arguments>-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "&lt;SupervisorPath&gt;" -Root "&lt;Root&gt;" -PollSeconds &lt;n&gt;</Arguments>`、`<WorkingDirectory>&lt;Root&gt;</WorkingDirectory>`）:
    - Task Scheduler 1.2 XML（`<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">`）。
    - `<Triggers><LogonTrigger><Enabled>true</Enabled><UserId><current user></UserId></LogonTrigger></Triggers>`
    - `<Principals><Principal id="Author"><UserId><current user></UserId><LogonType>InteractiveToken</LogonType><RunLevel>LeastPrivilege</RunLevel></Principal></Principals>`
    - `<Settings>`: `<MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>`、`<DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>`、`<StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>`、`<ExecutionTimeLimit>PT0S</ExecutionTimeLimit>`、`<Enabled>true</Enabled>`、`<StartWhenAvailable>true</StartWhenAvailable>`、`<RestartOnFailure><Interval>PT1M</Interval><Count>3</Count></RestartOnFailure>`（任意だが設定する）。
    - `<Actions Context="Author"><Exec><Command>powershell.exe</Command><Arguments>-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "&lt;supervisor path&gt;" -Root "&lt;Root&gt;" -PollSeconds 15</Arguments><WorkingDirectory>&lt;Root&gt;</WorkingDirectory></Exec></Actions>`（XML エスケープ必須）。
  - コマンドライン: `powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "<PSScriptRoot>\verify-proposal-worker-supervisor.ps1" -Root "<Root>" -PollSeconds 15`。XML へ埋め込む。
  - `-Register`: XML を一時ファイルへ書き出し（`<Root>\logs\task-<timestamp>.xml` 等、秘密なし）、`<SchtasksExe> /Create /TN <TaskName> /XML <xml> /F` を配列引数で実行。終了コード 0 後に `Get-ScheduledTask -TaskName <TaskName>` で存在確認し、`Export-ScheduledTask` XML から `ExecutionTimeLimit PT0S` 等を検証。成功で JSON 出力（`registered: true`, `taskName`, `executionTimeLimit: "PT0S"`, `multipleInstances: "IgnoreNew"`, `runLevel: "Limited"`, `execute`, `arguments`）。一時 XML は削除。
  - **アクセス拒否判定（PB-06）**: `schtasks` 非ゼロ終了かつ `Get-ScheduledTask` で不在の場合、出力に `拒否|denied|アクセス` が含まれる（または終了コードから拒否と判断）なら `TASK_REGISTER_ACCESS_DENIED` exit 2 で停止し、管理者への昇格・管理者タスク化は行わずユーザー確認を促す。その他は `TASK_REGISTER_FAILED` exit 1。
  - `-Start`: `<SchtasksExe> /Run /TN <TaskName>` → `Get-ScheduledTask` で状態確認。
  - `-Unregister`: `<SchtasksExe> /Delete /TN <TaskName> /F` → `Get-ScheduledTask` で不在確認。スーパーバイザ/worker プロセスは停止しない（ops docs の手順で所有 PID のみ停止）。
  - `-Status`: `Get-ScheduledTask -TaskName <TaskName>`（無ければ `registered:false`）＋`Export-ScheduledTask` / `Get-ScheduledTaskInfo` から `State`, `TaskPath`, `Execute`, `Arguments`, `ExecutionTimeLimit`, `MultipleInstances`, `DisallowStartIfOnBatteries`, `StopIfGoingOnBatteries`, `LastRunTime`, `LastTaskResult`, `worktreePathDetected` を JSON 出力。ローカライズ文字列に依存しない。
  - テスト（Node）: Phase 2 のテストは worktree 内で実行されるため、worktree 拒否に掛からないよう **一時ディレクトリに独立した `git init` リポジトリを作り、installer/supervisor/lib をコピーしてそこから実行**する。`FUGU_B295_TEST_MODE=1` ＋ スタブ `schtasks`（引数記録・任意で日本語メッセージを stderr に出し exit 1）で、
    - XML 生成関数の設定値（`PT0S`, `IgnoreNew`, バッテリー false, `-WindowStyle Hidden`, エスケープ、`<Command>`/`<Arguments>`/`<WorkingDirectory>`）。
    - `-Register` 成功経路（stub が `Get-ScheduledTask` 代替の登録台帳を返す仕組みは、テスト用に `FUGU_B295_TASK_STUB_STATE` を指定した場合だけ参照する等の限定フックで検証）。
    - アクセス拒否（日本語メッセージ＋不在）→ `TASK_REGISTER_ACCESS_DENIED`。
    - `-Unregister` / `-Start` / `-Status` / フラグなし拒否。
    - worktree 判定: 独立 `git init` リポジトリに `git worktree add` した Fixture から installer を呼んで `-Register` が `WORKTREE_SCRIPT_PATH_REFUSED`、main 側コピーでは成功。`Test-FuguScriptPathIsWorktree` 単体でも main/worktree を検証（Windows の git が利用可能な環境で実行。不可なら fail-closed テストのみ）。

### 3.7 運用手順・注意（`docs/ops/ECONOMY-WORKER.md`）

- 構成図: 匿名集計 → Bridge（slot-2/3 は `worker-base-url: http://127.0.0.1:8798`）→ 共有ワーカー 8798（実 Jev・`mode=jev`）→ 検証 → PENDING / Oracle。`slot-1` は従来どおり 8788。
- `worker DOWN` の意味、確認コマンド（`GET /health`、`schtasks /Query /TN FuguVerifyProposalWorker /XML`、`Get-ScheduledTask`、supervisor ログ、`state.json`、`fugu-coord`）。
- deployment-id 正本は Bridge 設定トップレベル `deployment-id`。共有ワーカー設定・`start-worker.bat` はこれに追随。
- 手順:
  1. ビルド: `:fugu-economy-proposal-worker:jar`。
  2. 有効リース取得: `fugu-coord.ps1 acquire -Owner <owner> -Slot slot-2 -Resources verify-server` と `-Slot slot-3 -Resources verify-server`（予約がある場合は `reserve`→`acquire -ReservationId`）。Paper 停止・maintenance CLEAR・op.lock 取得可を確認。
  3. プロビジョン: `provision-verify-proposal-worker.ps1 -Apply -CoordOwner <owner> -JarPath <jar>`（DryRun 既定）。各スロットの bootstrap `backupRoot` を渡した `Inspect-FuguInfraState -BackupRoot` と、desired-state の 64 hex BOM deploymentId を渡した `Get-FuguGenerationId` を前後で確認し、完了後に両リースを `release`。
  4. タスク登録（main チェックアウトから）: `install-verify-worker-task.ps1 -Register -Start`。`Export-ScheduledTask` で `ExecutionTimeLimit=PT0S`・worktree 外パスを確認。
  4b. **stage / ライブテストの資源取得**: `live-test.ps1` と `stage-prod-26.2.ps1` は `fugu-coord.ps1 reserve` で予約を取って `-Owner`/`-ReservationId` で渡す（`stage-prod` が内部で `acquire` する）。手動の有効リースを保持したままだと同一 owner でも `slot_busy` になるため、先に `release` する。
  5. **Paper 再起動**: `slot-2`/`slot-3` は `worker-base-url` を `onEnable` で読むため、設定反映には Paper 再起動が必要。
  6. 確認: `GET http://127.0.0.1:8798/health`、supervisor ログ、Bridge ログ（`worker DOWN` なし・`PENDING` 保存）、worker kill → 15 秒以内再起動。
  7. 解除: `install-verify-worker-task.ps1 -Unregister` → スーパーバイザ停止（所有 PID のみ）。
- **実 Jev の副作用**: 検証スロットの Paper 起動・24h・取引後で実 API が呼ばれる（有料）。提案は PENDING のみで価格は自動変更されない。`slot-1` は 8788 のまま影響なし。他レーン向けに `docs/ops/PARALLEL-SESSIONS.md` と `docs/STATUS.md` のシングルトン表へ 8798 共有ワーカー（実 Jev 呼び出しあり）を記載。
- **非干渉**: 共有ワーカーは 8798・スロット外パスのため `Assert-FuguTargetServerStopped` に掛からない。本番・`slot-1` には排他ロックを取る停止確認を実行しない（`Get-FuguStartupPorts` と CIM 走査のみ）。将来ポート・配置を変える場合は再確認。
- **設定変更の扱い**: `plugins/*/config.yml` は effectiveConfigInputs に含まれ世代 ID 計算に入る。手動編集と同じ扱いであり、次回 stage で世代再計算される。stage 後に `worker-base-url` が戻っていないか確認し、戻っていれば `provision ... -Apply` を再実行。
- 本番は対象外（明示 OK 時に別手順・別バッチ）。旧本番スナップショットの注意も記載。

---

## 4. テスト計画（まとめ）

| 種別 | 対象 | 期待 |
|---|---|---|
| 単体 | `:fugu-proposal-contract:test` | 移設した `ProposalSecretPolicyTest` 全ケース PASS（既存と同数以上） |
| 単体 | `:fugu-proposal-bridge:test` | 全 PASS（`ProposalSecretPolicy` import 後も既存件数維持） |
| 単体 | `:fugu-economy-proposal-worker:test` | 全 PASS＋新規: 深さ制限/通常パース、深い JSON で 500 `PROPOSE_FAIL` 返却＆後続 200、metrics 誤抽出耐性・既定値、飽和加算、production モード（フラグ・環境変数）シークレット、非 production 現行維持、CLI 境界、close |
| ビルド | `:fugu-economy-proposal-worker:jar` | 成功・JAR 内容に `dev/fugu/proposal/ProposalSecretPolicy.class`・`SaturatingMath.class`・worker クラス |
| Node | `node distribution/scripts/test-b295-proposal-worker-ops.mjs` | PASS（deployment-id regex 全ケース、stage-prod bat 内容、実効秘密解決・ドリフト、provision の DryRun/Apply 前提/冪等/Force/拒否、supervisor の健康/非所有 `UNHEALTHY_HOLD`/所有時不健康再起動/ログ世代、install-task の XML 生成設定値・stub 登録/解除/開始・日本語アクセス拒否・worktree 拒否） |
| Node 回帰 | `node distribution/scripts/test-b221d-watchdog.mjs` | **無変更で**既存全 PASS（116 passed 以上） |
| ライブ | `live-test.ps1 -Scenario ai-price`（slot-2） | 2 回連続 PASS（overlay/設定復元込み） |
| 共有ワーカー実機 | slot-2/3 有効リース取得下・supervisor 直接起動 | `/health` 200・`mode=jev`・`model=jev-1.13.0`・deployment-id 一致提案・kill→15 秒以内再起動（新 PID/health 200） |
| 非干渉 | 読み取り専用チェック＋予約停止 slot-2/一時 Fixture | (1) 全ターゲットの `Get-FuguStartupPorts` に 8798 なし (2) worker/supervisor のコマンドラインに全ターゲット正規化パスなし (3) 稼働有無で `Assert-FuguTargetServerStopped` 結果が同一（stopped=true）。本番・slot-1 では排他チェック未実行 |
| 基盤整合 | `-Apply` 前後の `Inspect-FuguInfraState -BackupRoot <bootstrap backupRoot>` / `Get-FuguGenerationId -DeploymentId <desired-state 64hex>` | 両スロット `MANAGED`・再計算成功。stage 後も確認 |
| Bridge 経路 E2E | slot-2 Paper 起動（main 統合後） | `schedule skip: worker DOWN` なし・`schedule PENDING proposalId=... await approval` 記録 |
| 常駐有効化 | main 統合後 main からタスク登録 | `FuguVerifyProposalWorker`・XML 設定（`PT0S`, `IgnoreNew`, バッテリー条件なし）・実行パスが worktree 外・`ONLOGON`/`LIMITED`・タスク経由の自動再起動 |
| stage 整合 | slot-3 予約で標準 `stage-prod-26.2.ps1` | 成功・stage 後 Bridge URL が 8798（必要なら再 provision）・分類 `MANAGED` |
| パトロール | A/B/C（Ember）＋D（Savant） | P0=0 / P1=0（差分再確認含む） |
| Visual QA | — | 変更がサーバー/スクリプトのみで UI なし。**N/A** と明記 |

---

## 5. リスクと対策

| リスク | 対策 |
|---|---|
| `ProposalSecretPolicy` 移設で Bridge の判定が変わる | 既存テスト全件移設＋import のみの変更、旧クラス削除後の重複なし確認、patrol A |
| `JsonMini` 深さ制限で正常な集計 JSON が拒否される | 既存 v2/v3/v4 テストと実サンプルで 32 段以内を確認。上限超過は明示エラー |
| `metrics` パース変更で既定値挙動が変わる | 既存テスト＋欠落/型不一致/壊れ JSON の既定値テストを追加 |
| 秘密値の漏洩（共有ルート配置・ログ・証跡） | 共有ルートは `%LOCALAPPDATA%` 配下・Git 管理外。スクリプト/ログ/証跡に値を出さない。監査で grep。テストは固定ダミー値のみ。実効秘密は真偽のみ出力 |
| 共有ワーカーが COLD_STOP を塞ぐ | 8798（起動スクリプト未記載）＋スロット外パス。読み取り専用チェック（起動ポート・CIM パス）＋予約停止 slot-2/一時 Fixture での停止確認一致で実証。本番/slot-1 へ排他チェックしない |
| 実 Jev コスト・PENDING 提案増 | ユーザー承認済み。検証スロットは自動適用なし。運用手順・docs・並列 docs に明記。`slot-1` は 8788 のままで共有ワーカーに届かない |
| スーパーバイザの多重起動・所有権誤認 | 単一インスタンスロック、所有 PID の 3 点一致（PID・起動時刻・コマンドライン指紋）、非所有プロセス非停止、サーキットブレーカ |
| 所有 worker が LISTEN のまま不健康（固まり） | 所有 PID の 3 点一致を確認し、連続 `unhealthyCycles` サイクル（既定 3）で停止→再起動。再起動はサーキットに計上。モックテストで検証 |
| 設定変更で世代/基盤状態がずれる | `-Apply` 前後で、bootstrap `backupRoot` 付きの `Inspect-FuguInfraState` と desired-state の 64 hex deploymentId 付き `Get-FuguGenerationId` を記録し、分類変化時はロールバック。運用手順に「手動編集と同じ・次回 stage で再計算」を明記。main 統合後に実 stage で確認 |
| slot-3 使用中に Bridge 設定を壊す | `-Apply` 前提に両スロットの有効リース（`acquire`）・Paper 停止・maintenance CLEAR・op.lock 取得可を必須化。満たさなければ拒否。stage 実行時は手動リースを `release` し `reserve`→`-ReservationId` で予約キューに渡す |
| 再ステージで Bridge の URL が戻る・deployment-id が変わる | stage 後に URL を確認し戻っていれば `provision -Apply` 再実行を手順化。deployment-id 変更時も `-Apply` |
| タスクの 72 時間停止・日本語ロケール判定・worktree 参照 | XML 登録で `ExecutionTimeLimit=PT0S`・`IgnoreNew`・バッテリー条件なしを明示し XML/`Get-ScheduledTask` で検証。アクセス拒否は終了コード＋不在確認＋`拒否|denied|アクセス`。worktree は git の `--git-dir`/`--git-common-dir` 比較と main worktree 配下必須で判定。登録は main 統合後 |
| ログの無限肥大 | worker ログは再起動ごとに世代切替＋最新 5 世代保持。supervisor ログは 1 MiB × 3 世代 |
| stage-prod の他レーン変更と競合 | 着手前に worktree 最新化とファイル重複確認。変更は開始バッチ生成節と lib 読込のみに限定 |
| 他レーンが `slot-2`/`slot-3` を使用中 | プロビジョンは `fugu-coord.ps1 acquire` で両スロットの有効リースを取得して実行し終了後 `release`。ライブ・stage は `reserve`→スクリプトの予約キュー経由（`-Owner`/`-ReservationId`）で実行 |
