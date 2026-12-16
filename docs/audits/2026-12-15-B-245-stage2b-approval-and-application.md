# B-245a-sandbox 段階 2B 独立承認・適用記録票（構成 2：ホスト OS 強制隔離）

- **承認日時**: 2026-12-15 00:37 JST
- **承認主体**: ユーザー（本会話での明示承認「1」: 段階 2B 事前承認申請票の変更 1〜4・ロールバック手順・プリフライト全合格後の段階 3 隔離 RUN を承認）
- **承認対象**: **`B-245a-sandbox`（段階 2B 隔離環境準備および段階 3 単体・JAR 隔離 RUN）のみ**
  - 実サーバー接続・実経済・実クライアント・検証スロット（`slot-1/2/3`）・本番環境・二段目の通信許可はすべて対象外（OFF 固定）
- **紐付け凍結 3 文書 SHA-256（承認時点実測・一致確認済み）**:
  1. `docs/batches/B-245-FUGU-LIFE-REBORN.md`: `2A0D2A0986CA08874DE9131BC4A45FE6274420177333A3EF8C87F254AD4050A2`
  2. `docs/design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md`: `660E9584B80C81D1D74F6A360AC13A6828A846CB418A6E6F5CB51BD7797CB3A8`
  3. `docs/audits/2026-12-14-B-245-v9-resubmit-manifest.md`: `55DF49F2124D7605DBE04C43CAF45F75AC63C9D724681FF5FCC2D1DD4A17249F`
- **事前承認申請票**: `docs/audits/2026-12-15-B-245-stage2b-preapproval-request.md`（承認済）
- **先行完了票**:
  - 段階 1 設計審査判定票: Dot 独立再監査（`80fbdad0c5bfbfad0d047ab47a9610a7da834a3d7eb8557c5efcec26246cb7ab`）
  - 段階 2A 着工許可票: `docs/audits/2026-12-14-B-245-stage2a-start-approval.md`
  - 段階 2A 静的パトロール最終サマリ: `docs/audits/2026-12-14-B-245a-static-patrol-summary.md`

## 1. 承認した隔離構成（構成 2・再起動不要）

- **隔離ルート**: `C:\fugu-sandbox\b245a\`
  - `inputs-ro`（`SANDBOX_INPUTS_RO`・読取専用固定入力）
  - `runs\<runId>`（`SANDBOX_RUN_ROOT`・ケース別 R/W 実行根）
  - `audit`（`SANDBOX_AUDIT_ROOT`・主体 B 専用）
  - `evidence`（`SANDBOX_EVIDENCE_ARCHIVE`・主体 B 専用）
- **変更 1**: 専用非特権ローカルアカウント `fugu_sbx_a`（主体 A 専用・ランダム強パスワード・最小権限）
- **変更 2**: NTFS 明示 ACL（`fugu_sbx_a` SID 向け ACE のみ追加・既存継承 ACL 不変更）
  - 当該 `runId` 実行根のみ R/W、作業木（`wt-b245-life-jobs-revival`）と `inputs-ro` は RO＋書込/削除 Deny
  - `audit`・`evidence`・`C:\gradle-home-fugu`・`C:\fugu-work`・検証/本番スロット・本命 `.git` および他 worktree は全面 Deny
- **変更 3**: Windows Firewall / WFP ルール `FUGU_B245A_SBX_*`（`fugu_sbx_a` SID 向け非ループバック全遮断＋本機既存実機サービスポートのループバック遮断。同一 `runId` の Gradle 内部 IPC エフェメラル TCP のみ許可・ETW で役割外接続を監視）
- **変更 4**: 主体 B（UAC 管理者権限）による `CREATE_SUSPENDED` → Job Object（`JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`）→ ETW 監査セッション `FuguB245aSbxAudit` 開始証明 → `ResumeThread`。終了時は「主体 A 終了 → Job Object 所属 PID 0 件独立確認 → 不変証跡アーカイブ＆`run-ledger.json` 固定 → 隔離解除」の厳守
- **ロールバック**: ETW 停止 → `FUGU_B245A_SBX_*` ルール削除 → 追加 ACE のみ除去 → `fugu_sbx_a` 削除 → 証跡確認後 `C:\fugu-sandbox\b245a\` 削除

## 2. 適用記録

- **適用開始**: 2026-12-15 00:37 JST（以下の実測記録は準備完了後に追記）
- **B-Guest**: `N/A（非 VM 構成のため）`
- **プリフライト結果**: 未実施（準備完了後に記録）
