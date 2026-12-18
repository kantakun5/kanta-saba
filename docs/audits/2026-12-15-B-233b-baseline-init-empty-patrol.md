# B-233b 工程 1 対照 A（BASELINE-INIT-EMPTY）独立パトロール記録

- **実施日**: 2026-12-15
- **対象**: `BASELINE-INIT-EMPTY` 実装・修正差分、P1-PREFLIGHT 再発行、最終実行 run-06 / run-07 の封印像・証跡
- **体制**: 独立 Read-Only 4 体混成（Muse Ember 1.1 ×3＋SubQ Savant 1.4 ×1、各別セッション・自己検証禁止・実装担当と分離）
- **最終判定**: **PASS（P0=0 / P1=0 / P2=0、非ブロッキング P3 参考のみ）**

## 1. パトロール結果

| 担当 | 対象範囲 | 判定 | 主な確認内容 |
|---|---|---|---|
| Production（Muse Ember） | 本番 `fugu-blocks` 差分（`InitialEmptyEligibility`, `FuguBlocksConfig`, `FuguBlocksPlugin`, `BlocksDatabase`, `DbStudioActionPort`, `RegionMcaFileReader`, 関連テスト） | **PASS** P0/P1/P2=0（P3=5） | manifest BOM＋strict JSON、fallback 優先（既存 DB/WAL/mirror で通常分類へ、初期化しない）、eligibility 各領域、fresh schema＋genesis seq1 sealed、`inspectWorldRegionLite` の region 未作成空処理、EXISTING_HISTORY 回帰なし、`CustomBlockMapQuerySpi` 未登録、本番/共有パス非接触 |
| Runner/Supervisor/Probe/Harness（Muse Ember） | `run-baseline-init-empty.ps1`, `run-p1-preflight.ps1`, `isolation-supervisor.ps1`, 共有テンプレート, `build-harness-jars.ps1`, `PreflightProbePlugin`, `BaselineWireProbe` | **PASS** P0/P1/P2=0（P3=6） | SQLite backup 引数順 `backup("main", copyPath, null)`＋非空コピー検証、db/wal 前後一致（shm 記録のみ）、`channelsRegistered` は `List<String>` で `fugu:hello_s2c` 包含、region 事前作成なし（`world`/`players`/`players/data` のみ）、`PaperRuntimeDir` 必須、単一引用符エスケープ、`expectedGateCode` 未指定時 null、専用 loopback ポートのみ、proof/attestation/HMAC、失敗時クリーンアップ、`distribution/` 非接触 |
| Verifier/封印証跡（Muse Ember） | `BaselineInitEmptyVerifier.java`, 計画書 §6.5, 最終 run-06/07 証跡・封印像 | 初回 **FAIL**（P2=2）→ 修正後 **PASS**（P2=0、P3=3） | 指摘: ①leak 検出時のレポート再生成が `sanitizeStatic` の 4000 字切断・空白圧縮で不正 JSON になる／埋め込み `sk-` 未検出、②live Core `price_oracle_catalog` が件数・形状のみで価格完全照合欠落。両方修正後、再パトロールで leak レポート JSON 保全・`sk-` 検出（`task-1` 非誤検出）、`EXPECTED_PRICE_ORACLE_SEED_PRICES` との完全照合（件数 1434/1434、nonSeed/duplicate/missing/extra/priceMismatch 全 0、価格非出力）、23/23・40/40、73 ファイル SHA-256、秘密非漏洩を独立再計算で確認 |
| SubQ 独立横断（SubQ Savant 1.4） | 本番・Lane V・Runner/Supervisor/Verifier・P1 run-09/10・baseline run-06/07・テスト主張の横断 | **PASS** P0/P1/P2=0（P3=6） | 16 成果物 pin から `configProfileId` 再計算一致、run-06/07 で同一 config・別 sealed ID・sealed 混入なし、23/23・40/40、73 ファイル size/SHA 一致、P1 proof バイト一致、実行 JAR 内の B-233b コードを `javap` 確認、テスト 494 件（492/494、skip 2）と Core 123/123（133−除外10）を独立裏取り、秘密漏洩なし |

## 2. 修正反映サイクル

1. 実走前パトロール指摘（backup 引数順・BOM・`channelsRegistered` 型・Core 事後検証と PLAY join・`PaperRuntimeDir` 必須・report 再生成）を修正し、最終テスト・JAR 再ビルド後に P1-PREFLIGHT を再発行。
2. 実走中の切り分け（region 事前作成、新規ワールド region 未作成の anchor 証拠、`expectedGateCode` 空文字）を修正。
3. 検証器パトロールの P2 2 件を修正し、最終成果物で `BASELINE-INIT-EMPTY` を run-06 / run-07 と 2 回連続再実行。
4. 再パトロール（Verifier）および SubQ 横断パトロールまで P0/P1/P2=0 を確認。

## 3. 非ブロッキング P3 参考（判定不算入・監査上の注記）

- Worker/Gateway/MockAI の `exitCode=-1` は強制停止記録。Paper は exit 0 のクリーン停止を証明。
- `sharedGateway8787Accesses` / `realAi28895Accesses` は構成由来の 0 固定値（専用 loopback ポート・禁止ポート待受検査・閉域テンプレートで構造的に非接続）。
- `sealed-baseline-a` は読み取り専用で扱い、消費時に manifest 再検証する。検証中に external の SQLite open が列挙外 `-shm/-wal` を作成した場合は除去し、manifest 列挙 73 ファイルの一致を再確認済み。
- `InitialEmptyEligibility` は Core 検査コピー読取後の `verifyUnchangedAfterRead` を再確認しないが、verifier 側で同検査を実施済み。
- 旧監査文書（`2026-12-15-B-233b-patrol.md` 等）のテスト件数は各時点の履歴値。最新正本は `2026-12-15-B-233b-baseline-init-empty.md` / `p1-preflight.md` / Core テスト要約の **866 実行・864 PASS・skip 2**、Core allowlist **123/123（`excluded_by_policy=10` 分離）**。
