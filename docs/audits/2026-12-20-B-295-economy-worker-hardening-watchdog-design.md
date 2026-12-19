# B-295 設計メモ — 経済価格提案ワーカー堅牢化＋検証スロット常駐・自動再起動（watchdog）

- 作成: 2026-12-20
- バッチ: B-295
- 状態: 計画（最終監査官の検査待ち）
- 基準: `main` `6c3a0773`（B-293 統合後）
- 関連計画書: [B-295 計画書](../batches/B-295-ECONOMY-PROPOSAL-WORKER-HARDENING-AND-WATCHDOG.md)
- 事前調査: [2026-12-20-economy-proposal-worker-investigation.md](2026-12-20-economy-proposal-worker-investigation.md)
- 参考書式: [B-282 設計メモ](2026-12-19-B-282-server-admin-console-design.md)

---

## 0. ユーザー確定仕様（2026-12-20 質問ツール回答）

| 論点 | 確定内容 |
|---|---|
| 対象 | **AI 価格提案ワーカー**（`FuguEconomyProposalWorker` / `fugu-economy-proposal-worker`、127.0.0.1:8788） |
| 対応範囲 | **堅牢化＋検証スロット整合＋常駐・自動再起動（watchdog）を含む** |
| OS タスク | 検証スロットのみ。`ONLOGON` / `LIMITED`。管理者権限が必要なら実行前に再確認。本番・`slot-1` は対象外 |

---

## 1. 現行コード・運用の確認結果（2026-12-20）

### 1.1 経済指標→価格提案→価格反映の流れ

- 入力（匿名集計）: `playerCount` / `totalSupplyMinor` / `gini` / `sourceVolumeMinor` / `sinkVolumeMinor` / `basketIndex` / `catalog[]` / `itemFlows[]` / `itemHoldings[]`。
- `FuguProposalBridge`（`FuguAiCommand.java:224-335`）が起動時・24h 安全網・取引後 dirty パスで:
  1. `worker.healthAsync()`（3 秒タイムアウト）→ 応答なしなら `plugin.getLogger().warning("schedule skip: worker DOWN")` で終了。
  2. `POST http://127.0.0.1:8788/v1/propose`（`X-Fugu-Proposal-Secret`、上限 1 MiB）。
  3. 応答提案を `ProposalVerifier` で検証（`BAD_DEPLOYMENT`・期限・禁止内容・スキーマ・HMAC）。
  4. `require-dual-approve` / `auto-apply-within-guardrail` に応じて PENDING または `OracleApplier.apply` → `PriceOracleService.apply`。
- Worker（`EconomyProposalWorkerMain.java`）は Jev（`jev-1.13.0`）で品目ごとの 7 段階 Score を取得し `JevAssembly.assemble` で署名済み提案を返す。Jev 失敗時は heuristic へフォールバック（`--jev-required` 指定時を除く）。

### 1.2 残存欠陥（B-222 Group 3 `#26`・現行コードで確認）

| ID | 重要度 | 箇所 | 現行コードの事実 |
|---|---|---|---|
| `[G3-M26-01]` `B222-D136` | P1 | `JsonMini.java` / `EconomyProposalWorkerMain.java:131` | `JsonMini` に深さ管理なし（`readValue`→`readObject`/`readArray` 再帰）。`/v1/propose` ハンドラは `catch (Exception err)` のみで `StackOverflowError` を捕捉しない → 応答未返却・接続ハング |
| `[G3-M26-02]` `B222-D137` | P1 | `JevClient.java`（`buyQty + sellQty` 付近）、`JevAssembly.java`（保有量合算付近）、`EconomyProposalWorkerMain.java:274, 618-626, 684-700` | 生の `long` 加算。`metrics(json)` は `indexOf("\"totalSupplyMinor\"")` 等の文字列検索＋キャスト。文字列フィールド内の同名キーで誤抽出、`Long.MAX_VALUE` 飽和値で負数反転 |
| `[G3-M26-03]` `B222-D251` | P2 | `EconomyProposalWorkerMain.java:59-70, 88, 155-162, 656-670` | `validateSecret` は空白と `dev-only-change-me` のみ検査（`--production` で 16 文字未満・プレースホルダ・非 ASCII を弾かない）。`args[++i]` 境界チェックなし。shutdown hook / executor / HttpClient のクローズなし |

- `docs/batches/` に B-226 計画書なし。`fugu-economy-proposal-worker` の最新変更は B-221-W1（`b86a1b9d`）、`JsonMini.java` は B-058 以降未変更。

### 1.3 運用で確認した不整合

1. **検証スロットの `start-worker.bat` と Bridge 設定の deployment-id 不一致**
   - `slot-1/2/3` の `ai-worker/start-worker.bat`: `--deployment-id "deploy-s3-paper-26.2-87"`（`stage-prod-26.2.ps1:1892` 固定）。
   - `slot-1/2/3` の `plugins/FuguProposalBridge/config.yml`: `deployment-id: "19c1e5a24eb5dfcdf859133a0448e41ed69d0a1166086a2db63d740eb0270e92"`。
   - `ProposalVerifier` は不一致を `BAD_DEPLOYMENT` で拒否。`live-test` の `ai-price` は Bridge 設定から deployment-id を読んで専用 8791 で worker を起動するため通るが、常駐起動（8788）は不一致になる。
2. **検証スロットに常駐・自動再起動の仕組みがない**
   - `slot-3` 23:50:55 / `slot-1` 23:42:49 の `logs/latest.log` に `schedule skip: worker DOWN`。watchdog の予定タスク・プロセスなし。`watchdog-services.example.json` には `proposal-worker` 定義（`autoRestart: true`）があるが未適用。
3. **watchdog の世代拘束（既存仕様・変更しない）**
   - `watchdog-prod.ps1` はレコードの `deploymentId`/`generationId` が現行 `.fugu-infra/generation-state.json` と一致しない場合 `UNKNOWN_OBSERVATION` / `GENERATION_MISMATCH` で自動操作しない（`L1051-1064`, `L1165`, `L871-873`）。検証スロットが再ステージされると watchdog の所有記録は世代不一致になるため、再ステージ後は状態リセット手順が必要（運用 docs に明記）。
4. **検証スロットの構成**
   - `controller/desired-state.json` の deploymentId は `dc7dd225…`（BOM）。`FuguProposalBridge/config.yml` の deployment-id は上記 `19c1e5a2…` で異なる（Bridge 設定は staging で自動更新されていない）。
   - 秘密: Bridge 設定の `shared-secret`（dev 値 18 文字・`allow-dev-secret: true`）と `ai-worker/proposal-secret.txt` の先頭行は**一致**（同一プロセス内比較で確認・値は非表示）。
   - `instance-bootstrap.json` の backupRoot は `slot-2`=`%LOCALAPPDATA%\Temp\fugu-b239-infra-root-s2`、`slot-3`=`%LOCALAPPDATA%\Temp\fugu-b239-infra-root` に存在。`maintenance.lock.json` は両スロット `CLEAR`。
   - 本番 `26.2 - コピー` は 2026-09-01 時点の旧スナップショット（8/11 の Kimi 時代 jar・8788 未起動）。**本バッチでは触らない**。

---

## 2. 設計方針（要約）

1. **欠陥 3 件は最小変更で厳密に修正**し、再現テストを追加する。公開契約（HTTP 応答形式・提案スキーマ・HMAC・`start(String[])` の戻り値）は変えない。
2. **deployment-id は `plugins/FuguProposalBridge/config.yml` を単一正本**とする。`start-worker.bat` と検証スロット watchdog 設定はそこから読む。Bridge 設定の値そのものや BOM deployment-id の仕組みは変更しない（スコープ最小）。
3. **常駐は既存 `watchdog-prod.ps1` をそのまま利用**し、検証スロット用の `watchdog-services.json` を新規プロビジョニングスクリプトで生成する。watchdog 本体のロジック・テストは変更しない。
4. **実タスク登録は既定 DryRun を維持**し、明示フラグ時のみ実行。検証スロット以外は拒否。本番は実登録経路でも拒否。
5. 常駐は **ポート 8788 がホスト共有のため `slot-2` の 1 本のみ**。`slot-3` は必要時に手動で watchdog を起動する（同時 2 本禁止を docs に明記）。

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
- テスト: 既存 `ProposalSecretPolicyTest`（365 行）を `fugu-proposal-contract/src/test/java/dev/fugu/proposal/ProposalSecretPolicyTest.java` へ移設（package 行変更のみ、ケース削減禁止）。`fugu-proposal-bridge` 側の旧テスト削除。必要なら Bridge 側に互換スモークを 1 本残す。
- 注意: `fugu-proposal-bridge` と `fugu-economy-proposal-worker` は両方とも contract のクラスを自 JAR に同梱している（`build.gradle.kts` の `from(sourceSets.main.output)`）。クラス名重複・参照不整合に注意。

### 3.2 Worker 堅牢化（実装 1B・1C）

#### (a) `JsonMini` 深さ制限（`[G3-M26-01]`）

- `static final int MAX_DEPTH = 32;` を追加。
- `readValue(int depth)` / `readObject(int depth)` / `readArray(int depth)` に深さを渡し、`depth > MAX_DEPTH` で `IllegalArgumentException("json nesting too deep")` を投げる（再帰呼び出し前に判定し、`StackOverflowError` に到達させない）。`parse(String)` は `parse(text)` の公開シグネチャを維持。
- テスト（新規 `JsonMiniTest` または既存テストへ追加）:
  - 深さ 32 以下（例: 32）のネスト配列・オブジェクトがパースできる。
  - 1,000 段以上のネスト（`[` 連結・`{"a":` 連結）が `StackOverflowError` ではなく `IllegalArgumentException` になる。
  - 通常集計 JSON（v2/v3/v4）が従来どおりパースできる。

#### (b) `/v1/propose` ハンドラと停止クローズ（`[G3-M26-01]`・`[G3-M26-03]`）

- ハンドラ全体を `try/finally` で囲み、`HttpExchange`（または response body）を確実にクローズする。`catch (Exception err)` に加えて `catch (Throwable)` 系でも 500 `PROPOSE_FAIL` を返してクローズする（`Error` で無応答ハングにしない）。`proposeGate.release()` は必ず `finally`。
  - 例: `try { ... } catch (Throwable err) { try { writeJson(500, ...) } catch (Throwable ignored) {} } finally { try { ex.close(); } catch ... ; proposeGate.release(); }`（`HttpExchange` 実装や `writeJson` の既存挙動を確認して二重クローズ例外を握りつぶすこと）。
- `start(args)` の互換維持:
  - 内部で `Running`（`HttpServer server`, `ExecutorService pool`, `JevClient jev`）を持つ `AutoCloseable` を返す `static Running startRunning(String[] args)` を導入し、`static HttpServer start(String[] args)` は `startRunning(args).server()` を返す（既存テスト・呼び出し互換）。
  - `main` は `startRunning` の結果を保持し、`Runtime.getRuntime().addShutdownHook` で `server.stop(0)` → `pool.shutdownNow()` → `jev.close()`（null 安全）を実行。その後 `Thread.currentThread().join()`（既存どおり）。
  - テストは `startRunning` を使い、`close()` 後に `((ExecutorService) server.getExecutor()).isShutdown()` を検証。JevClient は `close()` が例外を出さないこと（必要ならモック/フラグ）。
- 深いネストの `/v1/propose` テスト: 深さ 1,000 のボディ送信 → 10 秒以内に 500（または 400）応答が返り、その後の通常リクエストが 200 で成功する（ハングしない）。

#### (c) `metrics(json)` の構造化抽出（`[G3-M26-02]`）

- `metrics(String json)` を `JsonMini.parse(json)` ベースに変更:
  - ルートが `OBJECT` でない・パース不能なら全項目既定値（`gini=0.41`, `playerCount=0`, `totalSupplyMinor=0`, `sourceVolumeMinor=0`, `sinkVolumeMinor=0`, `basketIndex=1.0`）。
  - 各キーはルート直下の `NUMBER` のみ採用。数値は有限値のみ採用（NaN/Infinity 不可）。`playerCount` は `[0, Integer.MAX_VALUE]` へクランプ、他の `long` は `[Long.MIN_VALUE?]` → 仕様は「負数に反転させない」ため `[0, Long.MAX_VALUE]` へクランプ（既存正常値は不変）。`gini`/`basketIndex` は有限値ならそのまま（異常値でも既存仕様どおり）。
  - 文字列フィールド内の `"totalSupplyMinor":...` には反応しない。
- テスト:
  - 文字列フィールドに `"totalSupplyMinor":999999999` を仕込んだ JSON で、実フィールド値（例: 123）が採用される。
  - 欠落・型不一致（数値キーが文字列）・壊れた JSON で既定値になる。
  - 正常 JSON で従来と同じ `Metrics` 値。

#### (d) 飽和加算（`[G3-M26-02]`）

- 共通ヘルパ（例: `static long saturatedAdd(long a, long b)`）を Worker 内に置き、以下を置換:
  - `JevClient.java`: `buyQty + sellQty`（`trades` 判定）、および保有量・数量の加算箇所（`Long.MAX_VALUE` 飽和入力を確認）。
  - `JevAssembly.java`: `held` 合算（`players + bags + containers` 等）と該当加算箇所。
  - `EconomyProposalWorkerMain.java`: `activity.put(..., new long[]{row.trades(), row.buyQty() + row.sellQty()})` の加算。`JevAssembly.Metrics` へ渡す `playerCount` のキャストも安全化。
- ルール: 負の入力は 0 として扱う（飽和入力は非負前提）。`a > Long.MAX_VALUE - b` なら `Long.MAX_VALUE`。結果が負数にならないこと。
- テスト: `Long.MAX_VALUE` を含む `itemHoldings` / `itemFlows` 入力で提案生成・`metrics` が負数にならない／例外にならない。既存の通常値テストが不変で PASS。

#### (e) `--production` シークレット検証の共通化（`[G3-M26-03]`）

- `EconomyProposalWorkerMain.start(args)` の `validateSecret` を `ProposalSecretPolicy` ベースに変更:
  - 既存どおり `secretFile` が読める場合は `readKeyFile`（`firstLine` と同等の BOM/CRLF 正規化）で読み込む。
  - `boolean allowDevSecret = !production;` として `ProposalSecretPolicy.accept(secret, allowDevSecret, production)` を呼ぶ。
  - `!decision.ok()` なら `IllegalStateException("refusing proposal secret: " + decision.code())`（シークレット値は出さない）。
  - `decision.devWarning()` なら既存同等の警告を `System.err` へ出す。
  - 既存の `validateSecret(String, boolean)` はテスト互換のため残すか、内部で新実装を呼ぶ薄いラッパにする（既存テストのシグネチャを壊さない）。
- テスト: `--production` + 短いシークレット/プレースホルダ（`change-me` 等）/非 ASCII → 起動失敗。`--production` + 16 文字以上 ASCII の通常シークレット → 起動成功。非 production + dev シークレット → 警告付き成功（既存どおり）。

#### (f) CLI 引数境界（`[G3-M26-03]`）

- `start(args)`・`runDiagnose(args)` の `args[++i]` をすべて境界チェック付きヘルパへ置換（例: `private static String requiredValue(String[] args, int nextIndex, String flag)` → 範囲外なら `IllegalArgumentException("missing value for " + flag)`）。`parseTradeGate` の `argValue` と同様のメッセージ体系。
- テスト: `--port` 単独、`--secret-file` 単独、`--jev-key-file` 単独、`--jev-diagnose` 単独等で `ArrayIndexOutOfBoundsException` ではなく `IllegalArgumentException`（起動失敗）になる。

### 3.3 `stage-prod-26.2.ps1` の `start-worker.bat` deployment-id 整合（実装 1D）

- 新規 lib `distribution/scripts/lib/proposal-worker-ops.ps1`:
  - `Get-FuguProposalBridgeDeploymentId -TargetPath <target>`: `<target>\plugins\FuguProposalBridge\config.yml` を UTF-8 で読み、`(?m)^\s*deployment-id\s*:\s*"?([^"\r\n#]+)"?\s*(?:#.*)?$` で最初の値を取得。値が空・`{{` を含む等の未解決トークンなら `$null`。ファイルなし/読取不可も `$null`。**秘密値は扱わない**。
  - `Get-FuguProposalWorkerDeploymentId -TargetPath <target> -Fallback <string>`: 上記が取得できればそれを返し、なければ Fallback（既定 `deploy-s3-paper-26.2-87`）。
  - `Get-FuguVerifyWorkerWatchdogConfig -TargetPath <target> -DeploymentId <string>`: watchdog-services オブジェクト（§3.4）を返す純関数。
- `stage-prod-26.2.ps1` の S10 の `start-worker.bat` 生成部（`L1872-1908` 付近）:
  - ドットソースで lib を読み込み（スクリプト先頭の lib 読込箇所に追加）、`$workerDeploymentId = Get-FuguProposalWorkerDeploymentId -TargetPath $Target -Fallback "deploy-s3-paper-26.2-87"` を `--deployment-id "$workerDeploymentId"` に埋め込む。
  - それ以外の `start-worker.bat` の内容（`.fugu-infra` ゲート、`SECRET_FILE` チェック、JAVA_HOME、コメント）は現行のまま。
  - `Assert-StageDeploymentIdConsistency` は 64 hex のみ検査するため、非 64 hex 値（既定値）でも既存挙動に影響しない。Bridge 設定が 64 hex の場合は worker 起動値と一致する。
- テスト（`test-b295-proposal-worker-ops.mjs`）: 一時 Fixture に `plugins/FuguProposalBridge/config.yml` を作り、`Get-FuguProposalBridgeDeploymentId` が色々な YAML 表記（クォートあり/なし/コメント/空/欠落/未解決トークン）で正しい値を返すこと、`stage-prod` の開始バッチ生成テンプレートが同値を埋め込むことを確認（テンプレート関数を lib 側に置くか、生成結果を検証できる形にする）。

### 3.4 検証スロット watchdog 設定プロビジョニング（実装 1D）

- 新規 `distribution/scripts/provision-verify-worker-watchdog.ps1`:
  - パラメータ: `[Parameter(Mandatory)][string]$Target`, `[switch]$Apply`, `[switch]$Force`（既定は DryRun 出力）。
  - 事前検査: `infra-common.ps1` をドットソースし `Resolve-FuguTargetIdentity -Target $Target` → `targetClass` が `VERIFY_SLOT_2` / `VERIFY_SLOT_3` のみ許可。`VERIFY_SLOT_1_PROTECTED`・`PRODUCTION_PROTECTED`・`UNKNOWN_REFUSED` は `TARGET_REFUSED` で exit 2。シンボリックリンク/リパースポイントは `Assert-FuguNoReparsePoint` 等で拒否。
  - 必須ファイル存在: `ai-worker\FuguEconomyProposalWorker.jar`、`ai-worker\proposal-secret.txt`、`plugins\FuguProposalBridge\config.yml`。欠落時は `REQUIRED_FILE_MISSING` で書き込み拒否。`ai-worker\typesafe-api-key.txt` は任意（無ければ警告）。
  - `DeploymentId = Get-FuguProposalBridgeDeploymentId -TargetPath <canonical target>`。取得できない場合は `BRIDGE_DEPLOYMENT_ID_MISSING` で拒否。
  - `Inspect-FuguInfraState` で現在分類を取得し出力に含める（`MANAGED` 以外は警告。`-Apply` は拒否しないが、watchdog が動作しない旨を出力）。
  - 生成内容（`<target>\.fugu-infra\watchdog-services.json`、UTF-8 BOM なし・改行 LF/CRLF どちらでも ConvertFrom-Json 可能）:
    ```json
    {
      "schemaVersion": 1,
      "pollSeconds": 15,
      "httpTimeoutMs": 2000,
      "circuit": { "windowSeconds": 600, "maxRestarts": 3 },
      "excludedServices": [
        { "id": "FuguMapGateway", "reason": "B-295: verify proposal-worker watchdog only; map gateway is not managed here" },
        { "id": "BlockGenWorker", "reason": "B-295: verify proposal-worker watchdog only" }
      ],
      "services": [
        {
          "id": "proposal-worker",
          "kind": "proposal-worker",
          "enabled": true,
          "port": 8788,
          "autoRestart": true,
          "dependsOn": [],
          "externalDependsOn": [],
          "command": {
            "filePath": "{{JAVA_HOME}}\\bin\\java.exe",
            "args": [
              "-jar", "{{TARGET}}\\ai-worker\\FuguEconomyProposalWorker.jar",
              "--port", "8788",
              "--secret-file", "{{TARGET}}\\ai-worker\\proposal-secret.txt",
              "--deployment-id", "<DeploymentId>",
              "--jev-key-file", "{{TARGET}}\\ai-worker\\typesafe-api-key.txt"
            ],
            "workingDirectory": "{{TARGET}}\\ai-worker"
          }
        }
      ]
    }
    ```
  - 冪等性: 既存ファイルと生成オブジェクトが JSON 等価なら何もしない（`action: "NOOP"`）。異なる場合は `-Force` なしで `EXISTING_DIFFERS` 拒否。`-Force` 時は一時ファイルへ書き出し→原子的置換（`Write-FuguJsonAtomicReplace` 等の既存ヘルパを使用）。
  - 出力: 標準出力に 1 行 JSON（`schemaVersion`, `dryRun`, `action`, `target`, `targetClass`, `instanceId`, `infraClassification`, `watchdogServicesPath`, `deploymentId`, `port`, `serviceCount` 等）。**シークレット値は含めない**。
  - テスト（Node から PowerShell を呼ぶ Fixture テスト）:
    - `slot-1` / 本番 / 不明パス → 拒否（exit 2・`TARGET_REFUSED`）。
    - DryRun では書き込まない。
    - `-Apply` で期待 JSON（1 サービス・port 8788・deployment-id が Bridge 設定と一致）。
    - 再実行が `NOOP`、Bridge 設定の deployment-id を変えた場合 `-Force` なし拒否・`-Force` で更新。
    - 必須ファイル欠落・deployment-id 欠落で拒否。

### 3.5 ユーザータスク登録の実経路（実装 1D）

- `distribution/scripts/register-user-tasks.ps1` 拡張（既存 `-DryRun` 出力は完全維持）:
  - 追加パラメータ: `[switch]$Register`, `[switch]$Unregister`, `[switch]$Start`（`-Start` は `-Register` と併用時のみ有効）。
  - 排他: `-DryRun` / `-Register` / `-Unregister` のいずれか 1 つ必須。どれもなしは従来どおり `REFUSAL_DRYRUN_REQUIRED` で exit 2（メッセージに `-Register`/`-Unregister` の存在を追記可）。
  - 対象制限: `-Register` / `-Unregister` は `targetClass` が `VERIFY_SLOT_2` / `VERIFY_SLOT_3` のみ許可。`VERIFY_SLOT_1_PROTECTED`・`PRODUCTION_PROTECTED`（`-AllowProduction` でも不可）・`UNKNOWN_REFUSED` は `TARGET_REFUSED` で exit 2。既存の `slot-1` 拒否メッセージは維持。
  - タスク定義: 既存 DryRun と同じ `taskName = "<TaskNamePrefix>-<instanceId>"`、`commandLine = powershell.exe -NoProfile -ExecutionPolicy Bypass -File "<watchdog-prod.ps1>" -Target "<target>" [-PollSeconds N]`。`ONLOGON` / `LIMITED`。
  - 登録: `schtasks.exe /Create /SC ONLOGON /RL LIMITED /TN <taskName> /TR "<commandLine>" /F` を配列引数で実行。終了コード 0 を確認後、`schtasks.exe /Query /TN <taskName>` 成功を確認。`-Start` 指定時は `schtasks.exe /Run /TN <taskName>` を実行。
  - 解除: `schtasks.exe /Delete /TN <taskName> /F` → `/Query` で不在確認。
  - 出力 JSON: `{schemaVersion:1, dryRun:false, registered:true/false, removed:true/false, started:true/false, targetClass, instanceId, taskName, trigger:"ONLOGON", runLevel:"LIMITED", verified:true}` 等。エラー時は既存形式 `{error: CODE}` + exit 2（拒否）/1（その他）。
  - 注意: 実行の成否・権限不足は実機で確認。必要ならユーザーに再確認。本番用タスクは作成しない。
- テスト:
  - 既存 DryRun テスト（`test-b221d-watchdog.mjs`）が全 PASS のまま。
  - `-Register`/`-Unregister` の拒否系を Fixture で検証（slot-1・本番・不明パス・フラグなし）。実 OS タスク操作はテスト内では行わず、ライブ検証（Phase 3）でのみ実施。

### 3.6 運用手順・注意（`docs/ops/ECONOMY-WORKER.md`）

- 構成図（匿名集計 → Bridge スケジュール → Worker 8788 → 検証 → Oracle）と `worker DOWN` の意味・確認コマンド（`GET /health`、`watchdog-prod.ps1 -Once`、`fugu-coord`、ログ）。
- deployment-id の正本は `plugins/FuguProposalBridge/config.yml` であり、`start-worker.bat` と検証 watchdog 設定はそこから生成/プロビジョニングされること。手動起動は `ai-worker\start-worker.bat`、常駐は watchdog タスク。
- 検証スロット手順:
  1. `provision-verify-worker-watchdog.ps1 -Target slot-2 -Apply`
  2. `register-user-tasks.ps1 -Target slot-2 -Register -Start`（または手動で `watchdog-prod.ps1 -Target <path>` をバックグラウンド起動）
  3. 確認: `schtasks /Query /TN FuguWatchdog-<instanceId>`、`GET http://127.0.0.1:8788/health`、`.fugu-infra/watchdog-state.json`、ログ（標準出力 JSON）。
  4. 解除: `register-user-tasks.ps1 -Target slot-2 -Unregister`。watchdog プロセスを止める場合は所有 PID を確認して停止（無関係プロセス停止禁止）。
- **ポート 8788 はホスト共有**: 常駐は `slot-2` の 1 本のみ。`slot-3` で常駐させる場合は `slot-2` の watchdog/worker を止めてから。
- **再ステージ後**: スロットの `generationId`/`deploymentId` が変わると watchdog は `GENERATION_MISMATCH` で自動操作を停止する。再ステージ後は watchdowg 停止 → 旧所有 worker の確認/停止（3 点確認された所有 PID のみ）→ `.fugu-infra/watchdog-state.json` の対象レコード削除（または退避）→ watchdog 再起動、で新しい世代として起動させる。手順で秘密は表示しない。
- 本番は対象外（明示 OK 時に別手順・別バッチ）。旧本番スナップショットの注意も記載。

---

## 4. テスト計画（まとめ）

| 種別 | 対象 | 期待 |
|---|---|---|
| 単体 | `:fugu-proposal-contract:test` | 移設した `ProposalSecretPolicyTest` 全ケース PASS（既存と同数以上） |
| 単体 | `:fugu-proposal-bridge:test` | 全 PASS（`ProposalSecretPolicy` import 後も既存件数維持） |
| 単体 | `:fugu-economy-proposal-worker:test` | 全 PASS＋新規: 深さ制限/通常パース、深い JSON でハングしない、metrics 誤抽出耐性・既定値、飽和加算、production シークレット、CLI 境界、close |
| ビルド | `:fugu-economy-proposal-worker:jar` | 成功・JAR 内容に `dev/fugu/proposal/ProposalSecretPolicy.class` と worker クラス |
| Node | `node distribution/scripts/test-b295-proposal-worker-ops.mjs` | PASS（provision・lib ヘルパ・register 拒否系） |
| Node 回帰 | `node distribution/scripts/test-b221d-watchdog.mjs` | 既存全 PASS（116 passed 以上） |
| ライブ | `live-test.ps1 -Scenario ai-price`（slot-2） | 2 回連続 PASS（overlay/設定復元込み） |
| 常駐実機 | slot-2 watchdog | health 200・deployment-id 一致提案・kill→自動再起動・タスク登録確認 |
| パトロール | A/B/C（Ember）＋D（Savant） | P0=0 / P1=0（差分再確認含む） |
| Visual QA | — | 変更がサーバー/スクリプトのみで UI なし。**N/A** と明記 |

---

## 5. リスクと対策

| リスク | 対策 |
|---|---|
| `ProposalSecretPolicy` 移設で Bridge の判定が変わる | 既存テスト全件移設＋import のみの変更、旧クラス削除後の重複なし確認、patrol A |
| `JsonMini` 深さ制限で正常な集計 JSON が拒否される | 既存 v2/v3/v4 テストと実サンプルで 32 段以内を確認。上限超過は明示エラー |
| `metrics` パース変更で既定値挙動が変わる | 既存テスト＋欠落/型不一致/壊れ JSON の既定値テストを追加 |
| 秘密値の漏洩 | 例外メッセージ・出力・証跡に値を含めない。テストは固定のダミー値のみ。監査で grep |
| watchdog が他レーンの Paper テストに干渉 | 監視対象は proposal-worker のみ（Paper は含めない）。`dependsOn: []`。`slot-2` 1 本のみ |
| 常駐 worker によりスケジュールが実 Jev を呼ぶ | 検証スロットの `auto-apply-within-guardrail: false`・`require-dual-approve: true` のため価格は自動変更されない。提案は PENDING 保存のみ。運用 docs に明記 |
| 再ステージで自動再起動が止まる | 既存の世代拘束を維持し、運用手順で状態リセットを明記 |
| stage-prod の他レーン変更と競合 | 着手前に worktree 最新化とファイル重複確認。変更は `start-worker.bat` 生成節と lib 読込のみに限定 |
| OS タスク登録が権限不足で失敗 | 検証スロット・ONLOGON/LIMITED。失敗時は無理に昇格せずユーザーへ再確認 |
| 他レーンが `slot-2` を使用中 | `fugu-coord.ps1 reserve` で予約取得してからライブ・常駐検証を実施 |
