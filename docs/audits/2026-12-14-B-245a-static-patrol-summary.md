# B-245a-sandbox ソース実装＆異種混成・独立静的パトロール最終サマリ

- **作成日時**: 2026-12-14 20:12 JST
- **対象範囲**: `B-245a-sandbox`（単体・隔離基盤のみ／段階 2A 実装先行フェーズ）
- **実行状況**: 段階 2B 方針（RUN 前に隔離構成確定）に従い、`gradle` / `javac` / `git commit` / OS・VM 設定変更は **未実行**（静的監査＋Python `sqlite3 :memory:` DDL 検証＋`sqlite-jdbc 3.50.3.0` バイトコード照合のみ）。**コンパイル・単体テスト実行・JAR 実バイト検証は未検証**。

## 1. 実装規模（Wave A + Wave B）

- `settings.gradle.kts`: 2 行追加のみ（`"fugu-life-core"`・`"fugu-life"`、既存追跡ファイルの他変更 0 件）
- `fugu-core-api`: 新規 5 SPI（固定必須 21 クラス・ネスト型限定・`reasonCode` 閉集合 20 種・`CanonicalParentId`・Bukkit/ネットワーク API 0 件）＋単体テスト 5 本（計 10 ファイル）
- `fugu-life-core`: 外部依存ゼロ・固定必須 11 中核クラス・Golden 9 本/抽選 Golden 4 本・拒否 20 種・受信状態機械 4 種＋単体テスト 9 本（計 21 ファイル）
- `fugu-life`: `build.gradle.kts`（`:fugu-life:verifyLifeArtifacts` 3 段階実バイト照合）・`plugin.yml`・隔離 `FuguLifePlugin`＆無接続証明テスト・全 23 表＋単調 6 トリガ・`LifeSingleWriterSqliteEngine`・S2/S3/S4/S6/N1・14 技・同意 10 条件＆N2（`SqliteSafetyRevocationStore` 含む）・読取専用コマンド・自家設置純モデル＋単体テスト群（計 69 ファイル）
- 凍結 3 文書 SHA-256（全ラウンド通じて不変確認済み）:
  - `docs/batches/B-245-FUGU-LIFE-REBORN.md`: `2A0D2A09...`
  - `docs/design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md`: `660E9584...`
  - `docs/audits/2026-12-14-B-245-v9-resubmit-manifest.md`: `55DF49F2...`

## 2. 異種混成・独立静的パトロール経過（Round 1〜5）

体制: `meta/muse-ember-1.1#max`（実装係と独立した Read-Only パトロール班）＋ `opencode-go/subq-savant-1.4-free#max`（異種モデル敵対的パトロール班）。

| Round | 実施班 | 結果 | 主な検出と是正（実装係へ委譲・自己検証なし） |
|---|---|---|---|
| **Round 1** | A/B/C (`Muse Ember 1.1`) + D (`SubQ Savant 1.4`) | A:`PASS(0/0/3)` / B:`FAIL(0/4/7)` / C:`FAIL(0/1/1)` / D:`FAIL(1/6/18)` | **P0**: `LedgerSqlSupport.getNullable*` 非公開化修正。**P1**: VFX 0 件クリア・手順 B 失効照合・手順 C 有料 RETRY 拒否・`main_jobs_version` 取引内 CAS・N1 `CLAIMED`/500 XP/全契機再評価・HUD/WireCodec テスト 3 件。**P2**: 自己対象 CAST 合成拒否・単調世代・`SqliteSafetyRevocationStore`・`verifyLifeArtifacts` 個別行出力・無接続証明強化ほか一括是正（F1〜F3）。 |
| **Round 2** | A/B/C (`Muse Ember 1.1`) + D (`SubQ Savant 1.4`) | A/B/C:`PASS(0/0/0)` / D:`FAIL(0/4/4)` | **P1**: Lv100 `xp_carry_rem=0`・Lv25/40 跨ぎ `slot1/2`＆`skill_assign_version` 更新・`ConsentServiceTest` `SQLiteConfig` read-only 接続・`LifeSkillCatalogTest` slot 期待値。**P2**: `clearUnpersistedExpiry` コミット後解除・`UNPROVABLE_QUARANTINED` 分類・単一 SQL 採番・ロック外 N2 永続化を是正（F4-A/B）。 |
| **Round 3** | A/B/C (`Muse Ember 1.1`) + D (`SubQ Savant 1.4`) | A/B:`PASS(0/0/0)` / C:`FAIL(0/1/0)` / D:`FAIL(0/3/2)` | **P1**: `ConsentService` `USER_REVOKE` のロック外 `appendSafetySnapshot` 呼出漏れ・`MockLifeLedgerPort` 手順 A 期限超過優先順＆手順 B `persistedExpiryInTx` 限定 clear・`MockLifeLedgerPortTest.seedSwitch` `switch_seq` 連番化。**P2**: 凍結時 carry 既 Lv100 限定化・`LifeSingleWriterSqliteEngine` `submitGate` 原子化を是正（F5-A/B）。 |
| **Round 4** | R4-1 (`Muse Ember 1.1`) + R4-2 (`SubQ Savant 1.4`) | R4-1:`PASS(0/0/0)` / R4-2:`FAIL(0/1/0)` | F5 全 5 観点および DDL/ロック整合は全 `PASS`。全 Java import 走査で残存 1 件の `LifeSingleWriterSqliteEngineTest.java` `ExecutionException` import 欠落を検出→F6 で是正。 |
| **Round 5** | R5 (`SubQ Savant 1.4`) | **`PASS(0/0/0)`** | F6 解消・全 3 モジュール（`fugu-core-api` / `fugu-life-core` / `fugu-life`）欠落 import 0 件・追跡変更 `settings.gradle.kts` 2 行のみ・凍結 3 文書 SHA-256 一致を確認。 |

## 3. 最終静的判定と次ステップ

- **静的パトロール最終判定**: **全領域・異種モデル `PASS`（`P0=0 / P1=0 / P2=0`）**
- **次ステップ（段階 2B）**: ユーザー確認のうえ **隔離 RUN 構成を確定・独立 2B 適用記録票を作成**し、`gradle` による実コンパイル・全単体テスト・`:fugu-life:verifyLifeArtifacts` 3 段階実バイト照合を実行して実測証拠を確定する。
