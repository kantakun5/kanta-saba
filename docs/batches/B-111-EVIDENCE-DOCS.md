# B-111 証拠・TTL smoke・docs鮮度

状態: **実装・検証済み（2026-11-01、B-111bは2026-11-02にCLOSED）**  
親: `docs/audits/2026-10-24-shallow-review.md`（グループE #4, #11, #12）  
目的: リリース前に「証拠が本物か」「TTLが本当に切れるか」「docsがコードと合っているか」を揃える。

---

## 1. ゴール

- Phase A の claim 証拠が、実際のclaimフローから出る。
- TTL smokeが、TTL切れを待ってから検証する。
- `docs/STATUS.md` / `docs/batches/` / `docs/ops/` の「未実装／残り／PASS」がコードと一致する。
- 本番 `26.2 - コピー`、playit、秘密、プレイヤーDBは触らない。

## 2. 非ゴール

- test-harness の統合テスト強化（B-111b、2026-11-02 CLOSED）。
- `deploymentId` の canonical BOM hash 移行（B-111b、2026-11-02 CLOSED）。
- B-110 の Hunt 修正。

## 3. 実装

### Phase A evidence

- `PhaseAClaimOrchestrationEvidenceTest` を修正。
  - 一時DB（`@TempDir`）で grant → startClaim → completeClaim を実走。
  - `CLAIMED` / `FULFILLED`、`QUARANTINED` / `AVAILABLE` を**実際の結果**から取得。
  - 固定文字列の証拠JSONを廃止。
  - live `playerdata` 依存と、skip時に証拠を書く `assumeTrue` を削除。
  - テストUUID `00000000-0000-0000-0000-0000000000a1` を使用。
- 証拠：
  - `distribution/spikes/evidence/s3-economy/phase-a-orchestration.json`
  - `last-claim-claimed.json`
  - `last-claim-nosave.json`

### TTL smoke

- `distribution/scripts/s9-3-ttl-smoke.ps1` を修正。
  - TTL資産とDELETE資産を分離。
  - TTL 8秒を実際に待つ。
  - TTL資産：
    - 期限前 `/meta` 200、read-token 発行、`/bytes` 200。
    - 期限後 `/meta` 410 `ASSET_EXPIRED`。
    - 期限後の新read-token 410 `ASSET_EXPIRED`。
  - DELETE資産：
    - DELETE 200 `deleted:true`。
    - `/meta` 410 `ASSET_DELETED`。
  - `distribution/spikes/evidence/s9-media/s9-3-ttl-smoke-<stamp>.json` に結果を書く。
  - Gradleの `Note:` をstderrで拾って止まらないよう `2>&1` + `Continue`。

### Price Oracle

- `PriceOracleCore.resetToTable("--all")` が BASE_TABLE 72件だけ戻していた問題を修正。
  - `fullCatalog()`：BASE_TABLE 72件を優先し、CSV 1,434件を追加（重複はBASE_TABLE優先）。
  - `readCsvCatalog()` にCSVパースを共通化。
  - `seedCsvCatalogLocked` も同じパーサーを使用。
- `PriceOracleCoreTest`：
  - `resetAllWritesFullReviewedCatalog` を追加。
  - 既存の `--all` 期待値を72件から全カタログ（>=1,400）へ更新。

### docs鮮度

- `docs/ops/HUNT-SMOKE.md`：
  - 参加者はアリーナ参加者、`min-players` は検証1/本番4。
  - 場外・別ワールドは追いかけない。
  - 基礎報酬はダメージ/支援必須。
  - 22:00自動開始を削除。
- `docs/STATUS.md`：
  - ハントの `min-players=1` 記述をB-110の参加者ゲートへ更新。
- `docs/batches/A-15-BAGS-HUNT.md`：
  - 2026-11-01のB-110注記を追加。
- `docs/batches/B-092-PROD-DEPLOY.md`：
  - 本番設定に `hunt.enabled: true` / `hunt.min-players: 4` を追加。
- `docs/batches/B-108-SECURITY-PRIVACY.md`：
  - `resetToTable` の残件をB-111修正済みへ更新。
- `docs/audits/2026-10-24-shallow-review.md`：
  - B-110/B-111の訂正ノートを追加予定。

## 4. 検証

### Phase A

- `:fugu-core-plugin:test --tests dev.fugu.paper.claim.PhaseAClaimOrchestrationEvidenceTest` **PASS**。
- 証拠JSONが `CLAIMED/FULFILLED` と `QUARANTINED/AVAILABLE` を実結果から含むことを確認。

### Price Oracle

- `:fugu-core-paper:test --tests dev.fugu.core.economy.PriceOracleCoreTest` **PASS**。

### TTL smoke

- `distribution/scripts/s9-3-ttl-smoke.ps1` **2回連続PASS**。
- TTL 8秒を実際に待ち、期限切れ `ASSET_EXPIRED`、期限後のread-token拒否、DELETE `ASSET_DELETED` を確認。
- 証拠：
  - `distribution/spikes/evidence/s9-media/s9-3-ttl-smoke-20261101-230435.json`
  - `distribution/spikes/evidence/s9-media/s9-3-ttl-smoke-20261101-230534.json`

### 回帰

- `:fugu-core-plugin:test` / `:fugu-core-paper:test` / `:fugu-core-api:test` **PASS**。

## 5. 既知の制限

- B-111b（test-harness統合テスト、`deploymentId` canonical BOM hash）は2026-11-02にCLOSED。詳細は [B-111b](B-111b-CANONICAL-BOM.md)。
- `FuguCore` のPaper jarは次回stageで反映（B-111のPhase A/PricOracle修正はソース・テストのみ）。
- `-Stage` のGradle `Note:` 問題はB-110でstageスクリプトを修正済み（次回の `-Stage` で確認）。
- 本番、playit、秘密、プレイヤーDBは未変更。
