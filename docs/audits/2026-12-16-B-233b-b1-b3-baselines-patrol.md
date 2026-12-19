# B-233b 工程 1 B1/B2/B3 独立パトロール記録

- **実施日**: 2026-12-16
- **対象**: B1/B2/B3 実装一式（本番在庫スナップショット／Harness・Seeder／Verifier／Runner・Supervisor／計画書）および B1/B2/B3 実行証跡
- **体制**: 実走前および修正後再確認とも、独立 Read-Only 4 体混成（Muse Ember 1.1 ×3＋SubQ Savant 1.4 ×1、各別セッション・自己検証禁止・実装担当と分離）
- **最終判定**: **PASS（P0=0 / P1=0 / P2=0）**

## 1. 実走前パトロール（初回）と修正

初回は 4 体すべて FAIL（合計 P0×1 / P1×1 / P2×8、重複除く）で、以下を修正した:

| 指摘 | 内容 | 修正 |
|---|---|---|
| P0/P1（Harness・SubQ 重複） | B2 seed の `BlockPhysicsSpec` が `BlockArchetypeCatalog` に存在せず、`WorkerGenerationDispatchPort.applyResult` が必ず UNSUPPORTED 失敗 | `SOLID,0,true,PICKAXE,NORMAL,NORMAL,MOVABLE` へ変更、送信前に `BlockArchetypeCatalog.select` match を事前検証。厳格 64hex `.png` のみポーリング |
| P1（SubQ） | `block_drafts.unique_sha_count` が更新されず B2 検証 `=2` と矛盾 | `DraftLifecycleService.applyGenerationResult` で stored/finished 資産の distinct sha 数を `MIN(32, …)` で維持。33 資産でも CHECK 0..32 違反なしをテスト |
| P2（Prod） | CORE 在庫レコード形式が計画と不一致 | 計画 §2.2 を実装形式（`v1;op;…` / `v1;posting;…`）へ統一（B2 では CORE 0 件） |
| P2（Prod） | pending 在庫が seq のみ鍵で rollback 時に誤バインド | `(anchorSeq,boundaryId)` 複合キー化、同 seq 別 boundary の rollback 後も生存側が自分の在庫で発行成功するテスト追加 |
| P2（Verifier） | B2 最終 checkpoint の snapshot-issuing が必須条件でない | `b2-gateway-inventory-snapshot` に `!b2FinalIssuing` を追加、draft status は `ready` 限定 |
| P2（Verifier） | B3 worldUuid/worldKey の end-to-end 結合不足、intent/cell/chunk 不整合未検出 | source/seed report/DB の worldUuid・worldKey 一致必須、intent_cells と intent の world 一致・`floorDiv(x,16)` chunk 照合、manifest worldKey 出力を追加 |
| P2（Verifier/Runner） | 新 runExecutionId が source と別であること未検証 | verifier で source の runExecutionId 相違を必須化、runner で supervisor 後に衝突拒否 |
| P2（Verifier） | B3 Blocks 検査コピー不在を PASS 扱い | 全プロファイルで実在・bind/open/schema/meta/unchanged を必須化 |
| P2（Verifier） | source manifest の schema/initMode 未検証 | B1 source=`b233b-sealed-baseline-a-manifest/v1`/`BASELINE-INIT-EMPTY`/`INIT_EMPTY`（旧A互換）、B2/B3 source=`b233b-seeded-baseline-b1-manifest/v1`/`BASELINE-EXISTING-ANCHOR`/`EXISTING_HISTORY` を厳密検証 |
| P2（Runner/Seeder） | B3 worldKey 未解決・seeder 検証不足 | runner が source manifest の worldKey を解決して `--world-key` で渡し、seeder は worldKey レポート、seq1 deployment/epoch 照合、publish 後 DB `storedEquals`・RESERVED intent・ACTIVE fence 再読検証を追加 |

## 2. 修正後再パトロール（最終）

| 担当 | 判定 | 主な確認内容 |
|---|---|---|
| Production（Muse Ember） | **PASS** P0/P1/P2=0 | CORE 形式の計画一致、PendingKey `(seq,boundaryId)` の put/get/remove 一貫と rollback テスト、`MIN(32, …)` と 33 資産テスト、旧コンストラクタ後方互換 |
| Harness/Seeder（Muse Ember） | **PASS** P0/P1/P2=0 | concrete catalog 一致 spec、`BlockArchetypeCatalog.select` 事前検証、strict SHA polling、seeder の worldKey/tail 照合/DB 再読検証、fail-closed 終了 |
| Verifier/Runner/Supervisor（Muse Ember） | **PASS** P0/P1/P2=0 | B2 snapshot-issuing 必須、draft status `ready`、B3/source world/chunk 結合、runExecutionId 源泉差、B3 検査コピー必須、source schema/initMode 検証、runner/supervisor 契約整合 |
| SubQ 独立横断（SubQ Savant 1.4） | 初回 FAIL（P1×2/P2×1 等）→ 修正後最終 **PASS** P0/P1/P2=0 | 物理仕様・`unique_sha_count` 未更新・上限 32 超 CHECK 違反の 3 件を順次修正後、`:fugu-blocks:test` 独立再実行 501 件（499 PASS/2 skip）と 5 モジュール合算 871 PASS＋skip2、Core allowlist 123/123（除外 10 分離）を確認。production/harness/verifier コンパイル・クラス重複 0 も確認 |

## 3. 残余 P3（判定不算入・監査上の注記）

- pending 在庫の rollback 孤児は機能上 inert だが、同一プロセスで多数 rollback するとメモリに残る（将来 discard/sweep 余地）。
- `unique_sha_count` の distinct は `delete_phase` を見ない「保存済み資産数」定義。B2 は OPEN のみで影響なし。
- CORE 在庫は起動時 Core 検査コピー由来（計画 §2.2 の制約）。実行中に生じた Core operation は将来の在庫一致検証上の盲点。
- B3 の `worldKey` はレポート/manifest 上の値で、DB には intent/cell の worldUuid と chunk 座標のみが残る（source と一致検証済み）。
- B1/B2 の共有ポート/実 AI 非アクセス計数 0 は構成由来であり、ログ実測の egress/listener 0 と専用ポート割当で担保。
- B2 wire report の基本 handshake 項目は `completed` と専用 port 一致で担保し、個別 schema 完全検査は未実施。
- `runExecutionId` は `runexec-<RunId>` のため B1/B2/B3 で同一 RunId を使うと衝突拒否される（意図した fail-closed）。

## 4. 実走結果との関係

- 上記最終 PASS 後に修正なしで B1/B2/B3 を実行し、各独立検証器（B1 29/29、B2 30/30、B3 30/30）および ExternalEvidenceVerifier（各 40/40）が PASS した。実走証跡は [2026-12-16-B-233b-b1-b3-baselines.md](2026-12-16-B-233b-b1-b3-baselines.md) を参照。
