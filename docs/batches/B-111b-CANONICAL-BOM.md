# B-111b canonical BOM hash・test-harness 統合

状態: **CLOSED（2026-11-02）**  
親: [B-111](B-111-EVIDENCE-DOCS.md) の残り。  
目的: `deploymentId` をサーバーBOMの canonical hash にし、test-harness を実Coreまで統合する。

---

## 1. ゴール

1. **canonical deploymentId**
   - サーバーBOMだけを canonical JSON にして SHA-256（64桁hex）を計算。
   - manifest の自己IDを hash に含めない。
   - `COMPUTE_AT_PREFLIGHT` を staged jar の実SHAで解決する。
2. **preflight 検証**
   - camelCase / snake_case 両方の manifest で canonical hash を照合。
   - 未解決の REQUIRED_SERVER hash は fail。
   - UTF-8 BOM 付き manifest も読める。
3. **ツール**
   - deploymentId の印刷。
   - controller desired-state の固定ID廃止。
4. **test-harness 統合**
   - 実 `FuguCore` の posting を fault / duplicate submit で検証。

## 2. ロックした判断

| 項目 | 値 |
|---|---|
| hash対象 | `schemaVersion`、`apiVersions.coreServiceApi`、`sqliteProfile`、`REQUIRED_SERVER` artifacts（id/version/sha256） |
| 除外 | `deploymentId` / `clientContractId`、REQUIRED_CLIENT、OPTIONAL_BRIDGE、notes/source/license |
| 形式 | SHA-256 64桁hex |
| artifact順 | id昇順 |
| 未解決hash | fail-closed |
| runtime切替 | B-092 本番配備で行う。B-111bでは計算・検証・ツールまで |

## 3. 実装結果（2026-11-02）

- `PlatformManifestHasher`：
  - server BOM subset の canonical hash。
  - `deploymentId` / `deployment_id` の自己参照を除外。
  - `resolvedShaById` で `COMPUTE_AT_PREFLIGHT` を解決。
  - REQUIRED_SERVER の未解決 hash を拒否。
- `PreflightVerifier`：
  - camelCase / snake_case の `deploymentId` を canonical hash と照合。
  - resolved hash を受け取る overload。
- `ArtifactHashVerifier`：
  - 実SHAを `ArtifactCheck.actualSha256` として返す。
- `PreflightMain`：
  - manifest の UTF-8 BOM を除去。
  - staged jar の実SHAで canonical ID を計算。
  - `--print-deployment-id` を追加。
  - evidence に `canonicalDeploymentId` を追加。
- ツール：
  - `distribution/scripts/compute-deployment-id.ps1`
  - `controller-set-desired.ps1` は固定IDを廃止し、manifestから計算。
  - `run-preflight-local.ps1` は config の固定IDではなく canonical ID を使用。
- manifest：
  - `distribution/manifests/platform-s0-s3.json` の `deploymentId` を `ba1ed6aa...` に更新。
  - FuguCore SHAを現行 jar に固定（`73926f41...`）。リリース時に再生成する。
- test-harness：
  - `CoreFaultIntegrationTest` を追加。
  - 実 `FuguCore.openInMemory()` の posting で crash-before-commit と duplicate submit を検証。

## 4. 検証結果（2026-11-02）

- 単体テスト **PASS**：
  - `:fugu-contracts:test`
  - `:fugu-preflight:test`
  - `:fugu-test-harness:test`
  - `:fugu-core-paper:test`
- `CoreFaultIntegrationTest` 2件 PASS：
  - crash-before-commit 後も残高0、再実行で1回だけ加算。
  - duplicate submit 3回でも同じ idempotency key で残高1回だけ。
- preflight **2回連続PASS**：
  - `distribution/spikes/evidence/s0-preflight/b111b-canonical-1.json`
  - `distribution/spikes/evidence/s0-preflight/b111b-canonical-2.json`
  - `distribution/spikes/evidence/s0-preflight/preflight-local.json`
- canonical ID：
  - `ba1ed6aa84dae8a2857d5e7d2a6201c7a2529855ec58a9c0096e67fe09ff9fad`
- `controller-set-desired.ps1` を一時targetで実行：
  - canonical IDが書き込まれ、UTF-8 BOMなしを確認。
- 本番、playit、秘密、プレイヤーDBは未変更。
- 検証サーバーの既存 controller desired-state は旧IDのまま。B-092 で切り替える。

## 5. 完了条件

- [x] `deploymentId` がサーバーBOMのcanonical hashになる。
- [x] camelCase / snake_case のmanifestでcanonical照合する。
- [x] `COMPUTE_AT_PREFLIGHT` を実SHAで解決する。
- [x] 未解決hashをfail-closedにする。
- [x] test-harnessが実Coreでfault/duplicateを検証する。
- [x] 単体テスト・preflight 2回PASS。
- [x] 本番、playit、秘密、プレイヤーDBを触っていない。
