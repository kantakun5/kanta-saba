# B-233b｜工程 0 非流通事前証明（P1-PREFLIGHT）実行計画書

- **作成日**: 2026-12-15
- **前提**: 2026-12-15 ユーザー選択肢 1 により、作業ブランチ `feat/b233b-fugu-blocks-paper` へ中間コミット（`260fb2d0`）実施済み、引き続き **工程 0 `P1-PREFLIGHT` 単独実行**の承認あり。
- **状態**: 実行計画（P1-PREFLIGHT のみ。他の隔離プロファイル・本番・`distribution/` 変更・`main` 統合は別承認）。

## 1. 目的と範囲

- 設計書 §6.2 工程 0 および計画書 §4-5 に従い、**クリーン新規隔離初期像**上で実 Paper `26.2-87` を用いて非流通事前証明項目を実測し、全項目合格時のみ層 1 `configProfileId` と復元世代発行下限（`issuedRestoreGen=0` 等）に紐付く **`p1-preflight-proof.json`** を生成する。
- P1-PREFLIGHT の入口条件に P1-PREFLIGHT 合格を課さない（非循環）。流通・経済・通常配置・`CustomBlockService` 公開は閉鎖維持する。
- **実施しない範囲**: `BASELINE-INIT-EMPTY` / B1・B2・B3 / `N-OUTER` / `C-DENY-OUTER` / `N-INNER` / `C-DENY-INNER` / `N-*-MULTI` / `P2` / `P2-MAINT` / `P3`、共有スロット `slot-1..3`、共有ポート `8787`/`28895`/`25565`/`1123-1125`/`25575-25577`、実 AI、本番 `26.2 - コピー`、`main` 統合、`distribution/` への書込。

## 2. 隔離境界

- 実行 ID: `run-20261215-p1preflight-<8hex>`（新規採番）。
- 出力先: `%LOCALAPPDATA%\Temp\opencode\b233b-live-<runId>\P1-PREFLIGHT\`（supervisor 検証済み構造）。
- 専用ループバックポート: `isolation-supervisor.ps1` が `run-init-manifest.json` に記録した `paperGame` / `worker` / `gateway` / `mockAi` / `harnessBridge` のみ。共有ポート拒否を実測。
- 成果物・入力は隔離ディレクトリ内のコピーのみ（原本・共有スロット・本番・`distribution/` は読取専用参照もしない。ただし `distribution/artifacts/paper-26.2-87.jar` / `VaultUnlocked-2.20.2.jar` はビルド済み固定配置物として SHA-256 を照合して隔離コピーするに留め、`distribution/` 配下は変更しない）。※実際には Paper 公式 SHA-256 と一致確認済み。VaultUnlocked は同固定版を隔離コピー。
- 全所有プロセスのクリーン停止・待受ポート解放・閉域外送信 0・共有ポートアクセス 0 を実測記録する。

## 3. Lane V 追加ツール（実装係へ委譲・ファイル非重複）

| 担当レーン | ファイル | 責務 |
|---|---|---|
| Probe | `fugu-blocks/src/harness/preflight-probe/**`, `fugu-blocks/tools/isolation-supervisor/build-harness-jars.ps1` | Paper 上で実測専用プラグイン `FuguBlocksPreflightProbe` を追加ビルド。実世界/PDC/負 Y/511・512 分割/`.mca` 再保存差分/`players/data` 配置/DataVersion を実測し `probe-report.json` 出力。 |
| Verifier | `fugu-blocks/src/harness/preflight-verifier/**` | 独立 Java 検証器 `P1PreflightVerifier`。停止後ディスク検証（Core 31 表 7 シード、`.mca` 三点、`.dat` 5 状態/系譜/通常保存差、4 領域独立ダイジェスト双方向照合、`AnchorPublishGate` 直列化 WAL 読戻し）、`run-evidence.json` と合格候補 `p1-preflight-proof.candidate.json` を出力。 |
| Runner | `fugu-blocks/tools/isolation-supervisor/run-p1-preflight.ps1`, `README.md` | 隔離初期像準備→`isolation-supervisor.ps1`（O1〜O6）→ 隔離 Mock AI/Worker/Gateway/Paper 起動・ポート実測・クリーン停止 → verifier 実行 → `ExternalEvidenceVerifier` 非循環照合 → 全合格時のみ proof 正式化。解決・停止・失敗証跡を `WorkDir` に保存。 |

- 本追加は Lane V（`fugu-blocks/src/harness/**` / `fugu-blocks/tools/isolation-supervisor/**`）に限定し、本番 `fugu-blocks/src/main/**`・`fugu-contracts/**`・`settings.gradle.kts`・`distribution/**` は変更しない。
- 完了後、Lane V 追加分に対する独立 Read-Only パトロール（変更ファイル限定）＋既存 5 モジュール回帰を実施。

## 4. 実測項目と合格条件

1. **層 1/2 マニフェスト**: `isolation-supervisor.ps1 -Profile P1-PREFLIGHT -InitMode INIT_EMPTY` が O1〜O6c 全通過し、`base-manifest.json`（必須 7 成果物＋設定テンプレート等の SHA-256）と `run-init-manifest.json` を生成。全成果物の実 SHA-256 と `configProfileId` を再計算一致。
2. **実 Paper 26.2-87 起動・設定固定**: `version` が `26.2-87`、`unified-resource-pack.enabled=false` を実測確認。Resource Pack 待受なし、待受ポートは専用ループバックのみ、禁止ポート待受 0。FuguCore が `ACTIVE` で起動。
3. **初回 Core 31 表 7 シード照合**: 停止後 `fugu-core.db` を `QuiescenceProof` 付き immutable 読取で `CoreSchemaVerifier.verifyInitialEmpty` に合格（31 表・7 シード・24 業務表 0 行・`fugu-blocks:*` 0 件）。切り捨てコピー上の Core 正規 `control_contract` 更新を別計上。
4. **チャンク PDC / 分割 / 負 Y 実測**: Paper 実測の world フォルダ・`players/data` 配置・DataVersion・PDC ルートタグ名を記録。空チャンク（`chunk_gen`＋目次 JSON）が本番 `RegionMcaFileReader` で decode 合格。511/512 セル分割 PDC（各 3 パート）が合格。負 Y `-64, -17, -16, -1, 0, 319` の `.mca` 3 点照合（一意 BYTE `Y` タグ＋実ブロック）合格。
5. **`.mca` 通常保存非誤認**: 対象セル以外への追加入力＋再 `world.save()` で `r.0.0.mca` 全体 SHA-256 が変化し、その前後で対象セルの `.mca` 3 点照合が継続合格。
6. **初期 `GENESIS_ABSENT` / 系譜 / `.dat`**: 実 Paper の `players/data/<uuid>.dat` 配置にクリーン `.dat` を作成し `PlayerDatFileProbe` が `READABLE_CLEAN_NO_CUSTOM_MARKERS` を返すこと、別 UUID の `FILE_ABSENT` が genesis 不適格（`isGenesisCandidate()==false`、`PlayerLineageStore.classifyPhase1==REJECT_PROBE_NOT_CLEAN`）で拒否されることを確認。ダミー在庫＋模擬レシートを模した NBT へ `asset_gen_v1`＝`v1|1|0|<GENESIS_LINEAGE_FINGERPRINT>` 等を刻印し `READABLE_WITH_CUSTOM_MARKERS`・marker一致を確認。非マーカー NBT 変動で全体 SHA-256 が変わっても状態・marker が維持されることを確認。
7. **4 領域双方向独立正本**: Core DB・Gateway `blocks-root`・world `.mca`・players `.dat` の実一次値から独立ダイジェストを算出し、期待値↔観測値の双方向一致および外部 WAL 個別目録への記録・独立再計算一致を確認。
8. **`AnchorPublishGate` 直列化外部 WAL 読戻し**: 使い捨て `BlocksDatabase`＋`ExternalWalStore`＋`WalAnchorPublisher`（`AnchorPublishGate`）で INIT_EMPTY 発行後、strict WAL 読戻し・補助ミラー一致・snapshot SHA 一致・`verifyExternalSelfConsistency` 合格を確認。
9. **非循環外部照合**: `ExternalEvidenceVerifier` が `base-manifest.json`・`run-init-manifest.json`・`run-evidence.json`・Core テスト要約（`excluded_by_policy = 10` 明記・非「全件 PASS」表記）で `VERIFY_RESULT verdict=PASS`。
10. **証明書発行**: 上記全合格時のみ `p1-preflight-proof.json` を正式出力（`configProfileId` 一致、`issuedRestoreGen=0`、`minValidRestoreAnchorSeq=0`、`issuedRestoreSetId`、`passed=true`、`result="PASS"`、全検査結果と証跡 SHA-256 を保持）。

## 5. 完了時証跡

- `WorkDir` 内: `base-manifest.json`, `run-init-manifest.json`, `supervisor-report.json`, `runtime-observations.json`, `run-evidence.json`, `probe/probe-report.json`, `preflight-verification-report.json`, `p1-preflight-proof.json`, プロセスログ、`external-verifier.log`。
- `docs/audits/2026-12-15-B-233b-p1-preflight.md`（UTF-8 総括）および `docs/audits/2026-12-15-B-233b-p1-preflight.log`（UTF-8 実行ログ・SHA-256 一覧）。`p1-preflight-proof.json` は WorkDir と監査ディレクトリへ同一バイトで保存。
- 失敗時は proof を出力せず、失敗項目と実測ログを保存して停止する（未実施・失敗を PASS としない）。

## 6. 実走前の実測・検証で検出した不具合と是正（2026-12-15）

1. **Probe レポート契約不足（Lane V）**: `probe-report.json` に検証器契約の `schema:"b233b-preflight-probe/v1"` と `errors:[]` が欠落 → Probe 実装を修正（本番コード非影響）。
2. **`CoreSchemaVerifier` が実 FuguCore 初期 DB と不一致（本番 `fugu-blocks` コード）**:
   - 実 V5/V7 マイグレーション列との不一致 3 表: `login_reward_milestones` 列順、`daily_shared_assignment` / `daily_personal_assignment` の `assigned_at_utc`。
   - 実 `FuguCore.open()` は `ensureFixtureCurrencyAndAccounts()` で初期シードアカウントに 1 対 1 対応する `balance_projections` 2 行（`system:source`/`system:sink`, `fugu_coin`, `balance_minor=0`）を作成する。
   - 実 Paper 起動〜正常停止で `server_day_state.cumulative_uptime_ms` は稼働時間分だけ進む（`current_day=1` 維持）。
   - 是正: 実マイグレーション列へ一致化、`balance_projections` は厳密にシステム 2 行・0 残高のみ許容（それ以外の行は FAIL）、`server_day_state` は `id=1`・`current_day=1`・`cumulative_uptime_ms>=0` を許可（シード行存在と業務データ混入 0 の不変条件は維持）。テストも実態へ同期し、実測値を P1-PREFLIGHT 監査報告へ明記する。
3. **Paper 26.2 ワールドレイアウトと PlayerData 解決（本番 `fugu-blocks` コード）**:
   - 実 Paper `26.2-87` では `World#getWorldFolder()` が `<server>/world/dimensions/minecraft/overworld` を返し、`.mca` は `<dim>/region/*.mca`（`RegionMcaFileReader` と整合）だが、Player `.dat` は `<server>/world/players/data/<uuid>.dat` に置かれる。
   - 現行 `PlayerDatFileProbe.candidatePaths` / `FuguBlocksPlugin.playerDataDir` は渡されたフォルダ直下しか見ないため、実 Paper の dimension フォルダ渡しで `FILE_ABSENT` 誤判定となる。
   - 是正: `PlayerDatFileProbe.resolveLevelRoot` を追加し、`.../<level>/dimensions/<namespace>/<dim>` 形式のときレベルルートへ正規化して `players/data` / `playerdata` を解決する。`FuguBlocksPlugin.playerDataDir` も同じ解決を使用。`.mca` 用ワールドフォルダ解決は変更しない。回帰テスト追加。
4. **実走で追加検出した Lane V 事象**: Worker work-dir の `server.properties` 祖先マーカー拒否、Vault FastStats/bStats/update-check・Paper update-checker/spark・Paperclip 初回取得・authlib Yggdrasil Key Fetcher による外部送信、Probe の非同期リージョン書込競合による 1 回目 SHA null、supervisor `configProfileId` 正準ソートの PowerShell カルチャ順不一致 → すべて是正。

## 7. 実行結果（2026-12-15 完了）

- **P1-PREFLIGHT PASS（2 回連続）**:
  - `run-20261215-p1preflight-05` → PASS
  - `run-20261215-p1preflight-06`（正本証跡）→ PASS
  - `configProfileId=88bae580681482dbb53b06944d08871137eaff0aa48b22d28dedb3b47f303bf1`
  - `P1PreflightVerifier` 21/21 PASS、`ExternalEvidenceVerifier` `VERIFY_RESULT verdict=PASS passes=38 failures=0`
  - `externalEgressConnections=0`、Resource Pack 待受なし、全所有プロセス停止・ポート解放、原本書込 0、Core copy 正規制御更新 1 別計上
  - 正式 proof: `p1-preflight-proof.json`（`issuedRestoreGen=0`, `minValidRestoreAnchorSeq=0`, `issuedRestoreSetId=rset-deploy-s3-paper-26-2-87`）
- 監査報告書: [2026-12-15-B-233b-p1-preflight.md](../audits/2026-12-15-B-233b-p1-preflight.md) / [2026-12-15-B-233b-p1-preflight.log](../audits/2026-12-15-B-233b-p1-preflight.log)
- 6 モジュールテスト最終記録: 5 モジュール全件実行 PASS **818/818**（`fugu-blocks` 446 含む）＋`:fugu-core-plugin:test` allowlist PASS **123/123**（`excluded_by_policy=10` 分離）
- 本計画の範囲（工程 0 P1-PREFLIGHT）は完了。工程 1 以降（`BASELINE-INIT-EMPTY`／B1-B3／`N-*`／`P2`／`P2-MAINT`／`P3`）・`main` 統合・本番・`distribution/` は未実施かつ別承認待ち。
