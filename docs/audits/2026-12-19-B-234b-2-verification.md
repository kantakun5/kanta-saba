# B-234b-2（Fugu TV Wave 2B）検証記録（ゲート 1〜3）

- **作成日**: 2026-12-19
- **ブランチ / worktree**: `feat/b234b2-wave2b` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b234b2-wave2b`
- **計画書**: [B-234b-2-FUGU-TV-WAVE2B-GENERAL-SALE.md](../batches/B-234b-2-FUGU-TV-WAVE2B-GENERAL-SALE.md)（本記録はゲート 4 前の検証記録）
- **対象コミット**: 実装 `d2e25d5a`（TV 側）／`c019413b`（L8 Registry/Verifier/Policy/Coordinator）／`99701911`（stage-prod 配置）／`9d27f0aa`（manifest 更新）／`57e204f5`（L9 シナリオ・overlay・Wave2A ハーネス整合）／`7e26b052`（シナリオ最終・クリーンアップ直列化。ライブ実行はこの状態で実施）

## 1. 判定サマリ

| ゲート | 判定 | 証跡 |
|---|---|---|
| ゲート 1（TV 側実装） | **PASS** | `:fugu-tv:test` 295件 / `:fugu-command-hub:test` 77件 / `:fugu-tv:check` PASS、独立パトロール 12 体（3 巡×4 体）全 PASS |
| ゲート 2（Registry / Verifier / Policy / Coordinator） | **PASS** | 5 モジュール合計 1,118 件 / 失敗0（後述）、独立パトロール 4 体全 PASS |
| ゲート 3（一般販売 実機ライブ） | **PASS（2 回連続）** | `b234b2-fugu-tv-general` 2 回連続 PASS（8/8 ステップ・実測 JSON/ログ保存） |
| ゲート 3（検証ハーネス回帰 `stage-tv-verify.ps1 -Run`） | **PASS** | 方式 A・5 起動すべて PASS・`VERIFIED_PASS`、総時間 1,365.19 秒 / 2,400 秒、UAC 承認のもと実行 |

## 2. 単体テスト（ゲート 1・2）

| モジュール | テスト数 | 失敗/エラー | 備考 |
|---|---:|---:|---|
| `fugu-tv` | 295 | 0 | 21 suites。`:fugu-tv:check`・`:fugu-tv:gate1CandidateManifest` 検査 A/B PASS |
| `fugu-command-hub` | 77 | 0 | 13 suites |
| `fugu-core-api` | 199 | 0 | 30 suites |
| `fugu-core-plugin` | 357 | 0 | 55 suites・既知 skip 1（`PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`） |
| `fugu-villager-bridge` | 190 | 0 | 32 suites |
| **合計** | **1,118** | **0** | 既知環境依存以外 0 失敗 |

- 独立パトロール: ゲート 1 は初回 4 体 → 指摘修正 → 再 4 体 → P0/P1 修正 → 最終 4 体すべて PASS。ゲート 2 は 4 体（Ember 3＋異種モデル 1）すべて PASS。
- 残余 P2（非ブロッキング）: `/tv play <source>`（tvId 無指定）の設置直後キャッシュ未更新、`TvTraderUnlockBridge` の検査 B 一覧追加、`ShopCompanionBridge` の「21 SKUs」コメント等。詳細は計画書 §6 と本記録 §4。

## 3. ゲート 3 一般販売ライブ検証

### 3.1 実行環境・成果物

- **検証スロット**: `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`、Paper port 1124 / RCON 25576）
- **予約・リース**（`fugu-coord.ps1` 予約キュー経由・実行後自動解放）:
  - ステージ: `stage-20261218202932-09a666d2`（`lease-0e06fad3a571`）
  - Run1: `lease-2f2da03d12a3` / Run2: `lease-81cfc6ca93d5`
- **ステージ**: `distribution\scripts\stage-prod-26.2.ps1 -Target auto -StageNext -StageS5 -StageS6F -StageS9 -StageS10` → EXIT=0（preflight PASS、`fugu-core-plugin` SHA 一致）
  - 備考: `live-test.ps1 -Stage` は親の `FUGU_OP_LOCK_TOKEN` を子 `stage-prod` が継承して `op.lock runId` 不一致になる既存不整合があるため、B-230 と同じく「`stage-prod` 直接実行 → `live-test.ps1`（`-Stage` なし）」で実施。
- **manifest**: `distribution/manifests/platform-s0-s3.json` 更新（`9d27f0aa`）
  - `fugu-core-plugin.sha256 = d249c22a73e4c3677c66fe0903e424e78e3190ea00e3975f05e4475e4660bf77`
  - `deploymentId = 368f6662790e5fc7b1597c392595502c53f459d0224a5c3d84b0238eec574477`
- **ステージ済み主要 JAR（slot-2）**:

| ファイル | bytes | SHA-256 |
|---|---:|---|
| `plugins/FuguCore.jar`（`FuguCore-0.1.0-S3.jar`） | 18,367,562 | `d249c22a73e4c3677c66fe0903e424e78e3190ea00e3975f05e4475e4660bf77` |
| `plugins/FuguTv.jar`（`FuguTv-0.1.0-TV.jar`、一般 JAR） | 594,915 | `4b4dc5e29cdb5217a43e8aad7f5ac519a0f0a6920cf7a2673320db8fdfa69841` |
| `plugins/FuguVillagerBridge.jar` | 526,233 | `d97e20dafc1569e27e9da636e6229b3acc1766d27bd372e41fb9e3ce0aa6f933` |
| `plugins/FuguCommandHub.jar` | 175,820 | `c2e492ea2b27e0af2cca8e1b7520fe476854bcd8af587318c97329aef2b1a360` |

- **overlay**: `distribution/live-test/overlays/b234b2-tv-general-sale.yml`
  - `purchase.enabled: true` / `public-history.enabled: true`
  - `placement.world-protection-policies: {world: {allowEmptyRequiredProviders: true, emptyProvidersJustification: "b234b2 live-test"}}`（一般販売設置は既定テンプレートの空ポリシーでは fail-closed 拒否のため、検証用ワールド `world` にポリシーを付与）
  - `configByteMatch=true`（終了時に SHA-256 バイト一致復元）
- **claim-proof フィクスチャ**: slot-2 既存の旧 deployment 用 anchor/journal/外部台帳が `claim-proof` 起動時 fail-closed を起こしたため、3 点を `C:\Users\12100f\AppData\Local\Temp\fugu-analysis\b234b2-slot2-claimproofs-backup-20261219` へ退避し、新 deployment で初回自動初期化させた（B-230 と同手順。`plugins/FuguCore/claim-proofs-anchor.json`, `claim-proofs.db`, `C:\Users\12100f\AppData\Local\fugu-core-ledger\slot-2\restore-ledger.jsonl`）。
- **検証シナリオ**: `distribution/live-test/scenarios/b234b2-fugu-tv-general.mjs`（2-Bot 用標準ランナー・`fugubot1` のみ使用）

### 3.2 2 回連続実行結果

| # | 実行時刻 (JST) | 結果 | 時間 | 証跡 JSON（`docs/audits/2026-12-19-B-234b-2-evidence/`） | SHA-256 |
|---|---|---|---:|---|---|
| 1 | 06:08:56〜06:13:20 | **PASS** | 251.7s | `live-test-run1.json` | `bb1c2d1c58a52a2489401bd9c3f741cd74fa5e1d7e97dac83ae21dcb8cc0950c` |
| 2 | 06:13:32〜06:17:56 | **PASS** | 252.1s | `live-test-run2.json` | `fe11946bdcff137869c81ce6d533d000ed7e057e47f6e34e1e17cae794cf192e` |

- 時刻はハーネスの実行区間（`runId` と元証跡ファイル名のタイムスタンプ）、時間はシナリオ JSON の `durationMs`。
- 両 Run とも **8/8 ステップ PASS**・`nodeExit=0`・`fuguOrViaErrorCount=0`・`configByteMatch` / `propertiesByteMatch` / `opsJsonMatch` / `viaJarsRemoved=true`。
- `newErrorCount=1` は両 Run とも本バッチ無関係の既存 `FuguProposalBridge` 開発用シークレット警告（`fuguOrVia=false`）。エラー行は JSON の `newErrorLines` に記録済み（生 Paper ログは `distribution/spikes/evidence/live-test/` にローカル保持・非追跡）。

### 3.3 実測項目（両 Run 共通・Run1 代表値）

| 項目 | 実測結果 |
|---|---|
| トビ棚カタログ（`/shop` トビ GUI 2 ページ走査） | `Fugu TV 1x1` 500,000 minor（page0/slot44）、`Fugu TV 3x2` 1,500,000 minor（page1/slot1）、`Fugu TV 4x3` 3,000,000 minor（page1/slot0）— 3 品すべて PASS |
| FTC1 拒否系 | buyerUuid 不一致 → `PERMISSION_DENIED` / `tv:buyer_mismatch`、価格改ざん（quote 時・submit 時）→ `RESYNC_RESUBSCRIBE_REQUIRED` / `equipment:PRICE_OR_GENERATION_MISMATCH`、60 秒 TTL 経過 quote → `RESYNC_RESUBSCRIBE_REQUIRED` / `equipment:QUOTE_REQUIRED_OR_EXPIRED` |
| FTC1 購入×4（小型） | quote `QUOTE_ISSUED` → submit `equipment:COMPLETED` → QueryStatus `equipment:COMPLETED`。各回 `balanceDeltaMinor = -500000`（5,000C、100% SINK）、`totalPriceMinor=500000`、Core entitlement 発行、`/fugu claim` 成功（`saveObserved=true`） |
| 受取品 PDC | `fugu:trader_equipment="EQ:fugu-tv:tv_small_1x1"`、`fugu_tv:equipment_tag="fugu_tv:tv_small_1x1"`、`fugu_tv:place_item=1b`、`fugu_tv:placement_token=UUID`（`/data get entity` 実測） |
| 設置・回収・再設置 | P1 設置 → `origin_channel='GENERAL_ORDER'`、`placement_token=itemToken`。`/tv pickup` accepted → 返却 claim で新規トークン発行（ゼロロスト）→ 再設置で再度 `GENERAL_ORDER` ACTIVE |
| 公開履歴・`FTH1` | `fixture.b234a.sync-test-10s` 再生開始で `tv_public_history` 行（`DIRECT_MEDIA` / `VERIFIED_PUBLIC` / `live_hint=0` / `recorded_at_ms` が本 Run 時刻）→ `FTH1` QueryHomePage（subGen=1）で `totalCount=1`・`ids=["fixture.b234a.sync-test-10s"]` |
| 個人上限 3 台 | 小型 3 台設置（すべて `GENERAL_ORDER`）→ 4 台目設置拒否、`tv_installations` 3 台維持・4 台目アイテム未消費（4 台目購入自体は許可＝設置時判定） |
| 売却保護 | `/shop sell` で TV アイテムクリック → 「この品は買い取れません」拒否、所持数 1→1・残高 1,695,232→1,695,232 minor（不変）。`sellProtection.status=PROTECTED` |
| 再実行クリーンアップ | 前回 Run 残置 ACTIVE TV を `/tv admin remove` で 1 台ずつ直列削除（Run1 は 1 台、Run2 は 3 台、全 attempt 1 で成功）。`/fugu claim`＋`clear` 後、新規の一意 requestId/stableOrderId で再実行 |

### 3.4 `/tv play` の既知挙動（P2・非ブロッキング）

- 設置直後は `TvPlaybackManager` のメインスレッドキャッシュが未更新で、`/tv play <source>`（tvId 無指定）は `nearestTv` が空のため `tv: unavailable` を返す（キャッシュは `refreshStatusCacheAsync` の約 100 秒周期で更新）。
- `/tv play <source> <tvId>`（明示 tvId）は `loadSnapshot(tvId)` のキャッシュミス時に非同期リフレッシュを起動するため、1 回目 `tv: unavailable` → 約 1.2 秒後の 2 回目で `tv: accepted` を実測（両 Run とも attempt 1=unavailable / attempt 2=accepted）。
- 本バッチの検証は明示 tvId 経路で実施。設置直後の tvId 無指定 `/tv play` の可用性改善は次バッチ候補（P2）。

### 3.5 検証ハーネス回帰（Wave 2A ハーネス・`stage-tv-verify.ps1 -Run`）

- **実行**: ユーザー UAC 承認のもと管理者昇格で `stage-tv-verify.ps1 -Run -OuterRunId b234b2-g3-20261219a -PaperSeedDir %LOCALAPPDATA%\fugu-tv-verify-seed-v2 -ArchiveDir C:\fugu-tv-verify-archive\b234b2-g3-20261219a -ConfirmEulaAccepted -IsolationMode A` を実行。対象 HEAD は `2303f630`（final manifest `build/fugu-tv-artifacts.json` SHA-256 `8fb4d482f60754aac6be0c05dba454413a0e669e887e682fd580df0664b4b2aa`、`:fugu-tv:gate1CandidateManifest` 検査 A/B PASS 再生成後）。`-SelfTest` も別途 PASS（exit 0）。
- **結果**: **PASS（exit 0）**。ルート `isolation-verdict.json`: `verdict=VERIFIED_PASS`, `isolationMode=A`, `allLaunchesFourPointPass=true`, `outboundIsolationVerdict=VERIFIED_PASS`, `limitedObservation=false`, `firewallRestoredOrNotApplied=true`, `firewallRuleCountAfterRemoval=0`, `elapsedSec=1365.19`。`budget.json`: `withinBudget=true`, `totalBudgetSec=2400`。
- **5 起動内訳**:

| 起動 | 結果 | 所要秒 | scenario-result |
|---|---|---:|---|
| `general-off` | PASS (`VERIFIED_PASS`) | 50.686 | pass=true / steps=5 / failures=0 / unclosed=0 |
| `general-on` | PASS (`VERIFIED_PASS`) | 51.4 | pass=true / steps=5 / failures=0 / unclosed=0（Wave2B マトリクス期待値で PASS） |
| `verify-run1/main` | PASS (`VERIFIED_PASS`) | 510.855 | pass=true / steps=14 / failures=0 / unclosed=0 |
| `verify-run1/restart-check` | PASS (`VERIFIED_PASS`) | 196.98 | pass=true / steps=6 / failures=0 / unclosed=0 |
| `verify-run2/main` | PASS (`VERIFIED_PASS`) | 498.318 | pass=true / steps=14 / failures=0 / unclosed=0 |

- **アーカイブ**: `C:\fugu-tv-verify-archive\b234b2-g3-20261219a`（84 ファイル・1,088,969 バイト）。`firewallRuleCountAfterRemoval=0` を確認し、slot-2 等の共有スロット・本番には接触していない。

## 4. 残余リスク・申し送り

- **`/menu` 実機確認・スクリーンショット**: 一般販売ライブシナリオは bot 実行で `/menu` パネルの実機呼出・PNG 証跡を含まない（`TvHubPanelProvider` は単体テスト 13 件等で検証、`/shop` 棚は GUI 走査で実測）。`/menu` の実クライアント目視は実クライアント確認または Wave 3 側で実施する。
- **スクリーンショット**: 検証証跡は実測 JSON・DB 実測・Paper ログで担保（PNG なし）。実クライアントの見た目確認はユーザー担当（[VISUAL-CHECKS.md](../ops/VISUAL-CHECKS.md)）。
- **本番配備**: 未実施。`config.yml` 既定は全 false のまま。本番有効化は別承認（B-092 手順、`pins.json` 非接触）。
- **検証スロット状態**: slot-2 に検証で生成した 3 ACTIVE TV・注文/履歴 DB を保持（検証スロット内テストデータ）。claim-proof バックアップは Temp に残置。`slot-1`・本番・他セッションのデータには未接触。検証ハーネスの一時実行ルート（ephemeral）はハーネスにより退避・後始末済み。
- **P2 候補**: `/tv play` 無指定の即時利用、シナリオの価格 null 許容・売却 SKIPPED 許容、`TvTraderUnlockBridge` 検査 B 一覧追加、`ShopCompanionBridge` の 21→24 コメント、`FuguTvPlugin` の `furnitureManager.setVerifyCompiledSupplier` fail-closed 対称化、Hub の `clearPlayer` 直後 pending 世代管理等（計画書 §6 記載）。
- **既知のスクリプト不整合**: `live-test.ps1 -Stage` の `FUGU_OP_LOCK_TOKEN` 継承による `op.lock runId` 不一致（既存・B-230 でも報告）。`stage-prod` 直接実行→`live-test.ps1` で回避。

## 5. ゲート 4 統合記録（2026-12-19）

- **main 統合**: `merge(B-234b-2)` = `c47341a2`（main 親 `c627cacf`・ブランチ `87bd1214`）。merge リース `lease-bd4148fef3d4` 取得後に実施。ユーザー明示承認済み（本番配備・`pins.json`・本番 config 有効化は別承認）。
- **統合時の main 汚れ**: 他セッションの未コミット 7 件（`B-260` 計画書・`B-268` 証跡等）により `check-main-clean` は `clean=false` だったが、ユーザー明示指示（汚れを無視して merge 実行）に従い、当該ファイルへ未接触のまま統合した。
- **統合後テスト**: 統合コミットと同一コード木で `:fugu-core-api:test` 199 / `:fugu-core-plugin:test` 357（既知 skip 1）/ `:fugu-villager-bridge:test` 190 / `:fugu-tv:test` 295 / `:fugu-command-hub:test` 77 = **1,118 件 / 失敗0・エラー0**、`:fugu-tv:check` PASS。
- **ドキュメント**: 計画書 `CLOSED` 化、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 更新（main 側）。
