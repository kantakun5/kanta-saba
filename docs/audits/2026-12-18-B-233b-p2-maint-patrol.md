# B-233b｜工程 2B `P2-MAINT` 独立 4 体混成パトロール記録

- **作成日**: 2026-12-18（最終 R4 完了 2026-12-19）
- **対象**: `docs/batches/B-233b-P2-MAINT-RUN.md`、`fugu-blocks/src/harness/p2-maint/tool/**`、`fugu-blocks/src/harness/p2-maint/verifier/**`、`fugu-blocks/tools/isolation-supervisor/run-p2-maint.ps1`、README §5-6 追記
- **編成**: 毎ラウンド **Muse Ember 1.1 ×3（P-1: 設計/封印元検証、P-2: Tool、P-3: Verifier/Runner）＋ SubQ Savant 1.4 ×1（P-4: 横断）**、各ラウンド新規セッション・Read-Only・自己検証禁止・変更ファイルと設計該当節（§6.2 工程 2B / §6.4 / §2.2.2）に範囲限定。パトロールはファイル変更を行わず、指摘はすべて実装レーン（PM-A/PM-B/PM-C）へ差し戻して修正・再テストした。
- **最終判定**: **R4 全 4 体 PASS（P0=0 / P1=0 / P2=0）**。

## ラウンド別サマリ

| ラウンド | P-1 (Ember) | P-2 (Ember) | P-3 (Ember) | P-4 (SubQ) | 合計 |
|---|---|---|---|---|---|
| R1 | FAIL P0=0/P1=2/P2=4 | FAIL P0=0/P1=1/P2=6 | FAIL P0=0/P1=3/P2=6 | FAIL P0=0/P1=1/P2=9 | P0=0 / P1=7 / P2=25 |
| R2 | FAIL P0=0/P1=0/P2=7 | FAIL P0=0/P1=0/P2=3 | FAIL P0=0/P1=1/P2=8 | PASS P0=0/P1=0/P2=8 | P0=0 / P1=1 / P2=26 |
| R3 | FAIL P0=0/P1=0/P2=1 | PASS P0=0/P1=0/P2=0 | PASS P0=0/P1=0/P2=0 | FAIL P0=0/P1=0/P2=2 | P0=0 / P1=0 / P2=3 |
| R4 | **PASS P0=0/P1=0/P2=0** | **PASS P0=0/P1=0/P2=0** | **PASS P0=0/P1=0/P2=0** | **PASS P0=0/P1=0/P2=0** | **P0=0 / P1=0 / P2=0** |

- パイロット検証: 最終コード（R3 修正後）で 10 ケースすべて `P2M_VERIFIER_VERDICT PASS` / `failedCount=0`。最終 `-final` 実走は R4 合格後、`run-20261219-p2m-01-final` 〜 `10-final` で実施し全 PASS（[2026-12-18-B-233b-p2-maint.md](2026-12-18-B-233b-p2-maint.md)）。
- 実装レーンは途中でモデル一時不可用（`meta/muse-ember-1.1` unavailable）が発生したため、後続修正は新規セッションを `opencode-go/muse-ember-1.1#max` 指定で起動して継続した。

## 主な指摘と解消

### R1 → R2 修正
- **封印元同一性**: B1 封印元 `seeded-baseline-b1-manifest.json` の全 `files[]` 81 件・鍵ハッシュ検証、`base-manifest.json` 16 artifact pin 検証、`configProfileId` 再計算一致、fresh `base-manifest.json` 生成、実行後再検証を Runner/Verifier 双方へ追加。
- **Paper 読み込み jar 固定**: `-PaperJar`/`-VaultJar` pin 検証、`plugins/` を Vault/Core/Blocks 3 jar のみに制限（preflight-probe jar 除去）、root `paper.jar`・3 plugin jar の SHA を層 1／検証器で照合。
- **検証器の独立性強化**: ツール結果の必須 ID 重複検出、未解決 0 の tools inventory、ケース別正確 checkpoint seq 集合・境界ペア、case05 本番論理削除 6 条件再実行、case07 本番コーディネータ再分類（p6〜p9 `BLOCKED`）と不正承認 3 種再実行、case07 フェンス 7 行完全一致、case08 追加負対照（`supersedes` 不一致、改竄コピーへの Step1a 停止）と封印後 base 参照、case09/10 検査コピー SHA 一致・失効 tuple。
- **B1a 真の 2 相**: PRE checkpoint を close 前 canonical digest で構築し外部 WAL へ先行 publish → ローカル PRE 行なしで本番 coordinator が B1A 分類（`prev_script_boundary_id=NULL`）→ ローカル PRE 挿入 → COMMITTED を post-close digest で記録。
- **Runner/隔離**: `-EvidenceRoot` 既定 `docs/audits/2026-12-18-B-233b-p2-maint`・`-NoEvidenceCopy`・宛先排他、RunId 親ディレクトリ同居拒否、オフライン実 netstat サンプル、`server.properties` 強化（enable-query/rcon=false・enforce-whitelist=true）、Paper リスナー loopback 専用のみ、`paper-latest.log` 複製、robocopy 長パス対応、最終証跡衛生走査。

### R2 → R3 修正
- Verifier: `RUN_ID_CASE_UNIQUE` を親ディレクトリ単独所有の fail-closed に変更、tools inventory identity/dedupe/必須 7 エントリ、source base-manifest 欠落 FAIL・WorkDir 内解決・3 plugin jar/root paper.jar pin、layer1 schema/重複/size/必須 24・25 項目、`base-manifest.json`/`upstream-drain-attestation.json`/出力 JSON の衛生走査、`logs/latest.log` 含む 3 ログ必須（オフラインは 4 ログ不在）、オフライン runtime observations の waiver 除去・netstat 行数 >0・Paper 全 listener 検証、`StartupClassifier.withExpectedIdentity` 統一、Paper 専用チェックはオフラインで `skippedChecks` に分離し PASS 集計外。
- Tool: 検査コピーの `InspectionCopySet.bind`＋検証オープン＋一時コピー/sidecar cleanup 必須化、case09 sidecar 実測、case06 p3 `NOT_RESIDUAL` 述語、全 24 表＋WAL の zero-write スナップショット。
- Runner: `-Case` ValidateSet 除去（不正入力 exit 2）、WorkDir/証跡宛先の排他作成と TOCTOU 再確認、tools JSON を単一 `files`＋identity＋絶対パス化、`unexpectedPaperListeners` 記録・失敗、netstat 0 行 fail、最終証跡衛生走査、README 同期。
- Plan: CLI 例へ `--source-manifest`/`--p1-proof` 追加、順序・レーン記述修正。

### R3 → R4 修正
- `-PaperJar`/`-VaultJar` を B1 源像で欠落しているため全 10 ケース必須化（Phase 0 で pin 照合・未指定/不一致は WorkDir 作成前 exit 2）、README/計画同期。
- Tool/Verifier の 2 相ペア検証に `PRE.anchorSeq < COMMITTED.anchorSeq` と canonical digest 相違を追加、Verifier に `LOCAL_MAXLIVE_CANONICAL_MATCH`（最終 DB コピーの 22 表から本番 `CanonicalStateDigest` を再計算し maxLocal 行と照合）を追加。
- R4 最終確認: 上記 2 修正の取り込み、最終コードの新規パイロット（01-pilot8 / 10-pilot7）実走 PASS、残存 P0/P1/P2 なし。
