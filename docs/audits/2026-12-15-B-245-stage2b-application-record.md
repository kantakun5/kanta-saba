# B-245a-sandbox 段階2B 適用記録票（構成2：ホスト OS 強制隔離・別票）

- **記録日時**: 2026-12-15 02:11 JST
- **承認**: 2026-12-15 00:37 JST ユーザー明示承認「1」（事前承認申請票 `docs/audits/2026-12-15-B-245-stage2b-preapproval-request.md`、承認・適用記録票 `docs/audits/2026-12-15-B-245-stage2b-approval-and-application.md`）
- **対象範囲**: `B-245a-sandbox` の段階2B 隔離環境準備および段階3 単体・JAR 隔離 RUN のみ（実サーバー・実クライアント・本番操作は対象外・OFF）
- **紐付け凍結 3 文書 SHA-256**: 正本 `2A0D2A09...4050A2` / 背景 `660E9584...CB3A8` / v9 マニフェスト `55DF49F2...249F`（最終 RUN マニフェストと一致）
- **隔離構成**: 構成2（非 VM・ホスト OS 強制隔離・再起動不要）、`B-Guest = N/A（非VM構成）`

## 1. 適用した設定（すべて `C:\fugu-sandbox\b245a` 配下に集約）

- **隔離ルート**: `C:\fugu-sandbox\b245a\`（`inputs-ro` / `runs` / `audit` / `evidence`）
- **主体 A アカウント**: ローカル非管理者 `fugu_sbx_a`（SID `S-1-5-21-3631633792-3511938818-1826089601-1008`）。標準 `BUILTIN\Users` のみ所属、`Administrators` 非所属。ランダム強パスワードは `audit\fugu_sbx_a.credential.txt`（主体 A から全面拒否）に保存、パスワード変更不可・有効期限なし。
- **LSA 権限**: `SeBatchLogonRight` 付与、`SeDenyNetworkLogonRight`・`SeDenyRemoteInteractiveLogonRight` 付与。`SeDenyInteractiveLogonRight` は後述の `CreateProcessWithLogonW` 要件のため未設定（`audit/logs/secpol-final.inf` 参照）。
- **NTFS ACL（`fugu_sbx_a` SID 向け ACE のみ追加、既存継承は不変）**:
  - 作業木 `wt-b245-life-jobs-revival`・`inputs-ro`: RX 許可（Allow ReadAndExecute）＋書込/削除/子削除 Deny（mask `0x00010156`、`SYNCHRONIZE` を含まない）。
  - `runs`: 作成・書込/削除 Deny（このフォルダのみ）。各実行根 `runs\<runId>` と `jar-series-*` のみ Modify 許可（実行ごとに主体 B が付与）。
  - `audit`・`evidence`: FullControl Deny（継承）。`C:\Users\fugu_sbx_a`（後述プロファイル）: FullControl Deny（継承）。
  - `C:\gradle-home-fugu`・`C:\fugu-work`・`%LOCALAPPDATA%\fugu-verify`・`Desktop\26.2`・`Desktop\26.2 - コピー`・本命 `.git`・他 worktree（git worktree 列挙 22 箇所）: FullControl Deny（継承）。
  - `C:\Windows\assembly`: RX 許可（Allow ReadAndExecute）。
- **ファイアウォール**: `FUGU_B245A_SBX_*` 4 ルール（`OUT_ALL` / `IN_ALL` / `SERVICE_PORTS_TCP` / `SERVICE_PORTS_UDP`、`fugu_sbx_a` SID の SDDL 指定、対象ポート 1123-1125,25565,25575-25577,8165-8167,8265-8267,8365-8367,8787）。
- **WFP フィルタ**: 専用サブレイヤ `b245a000-0000-4000-8000-000000000001`、**76 フィルタ / エラー 0**（記録 `audit\wfp-filters.tsv`、SHA-256 `4b1616c06817d78488d3067553dec4f36d7ec584b08bee34cdc9ebf47077534e`）。内容: 送信全遮断、ループバック送信許可（127.0.0.1/::1 明示アドレス）、実機サービス 17 ポート×TCP/UDP×V4/V6 遮断、受信全遮断、ループバック受信許可（Gradle デーモン/ワーカー IPC 用）。
- **WinSta0 / Default デスクトップ ACL**: `fugu_sbx_a` SID へ最小 ACE を追加（WinSta0 mask `0x103`、Default mask `0x41`）。
- **起動・監視方式（主体 B・管理者権限）**: `CreateProcessWithLogonW`（`dwLogonFlags=0`）で `CREATE_SUSPENDED` 起動 → Job Object（`JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`）割当 → ETW セッション `FuguB245aSbxAudit`（Kernel-Process / Kernel-Network / Kernel-File keywords 0x1C00）開始・開始証明 → `ResumeThread`。終了時は「主体 A 終了 → Job Object PID 0 件確認 → 不変証跡アーカイブ＆RUN 台帳固定 → Job Object 解放」。
- **実行補助設定**: 各実行根 `gradle-user-home/gradle.properties` に `org.gradle.problems.report=false` を配置（Gradle 9.5.1 の HTML problems report が RO 作業木ルート `build/` へ書込むのを防止。固定 CLI・init スクリプト・既存 build スクリプトは変更しない）。

## 2. 事前承認申請からの技術的調整（隔離強度を弱めない代替）

1. **`BUILTIN\Users` 所属**: Windows の `C:\Windows\System32` ACL は `Users` にのみ RX を付与するため、Users 非所属では OS 標準ランタイム実行が `0xC0000142` で失敗。非管理者のまま Users に所属し、全保護パスは明示 NTFS Deny、ネットワークは LSA Deny＋WFP/Firewall で遮断。
2. **起動方式**: `LogonUser(BATCH)` トークンでは USER32 初期化が失敗（`0xC0000142`）したため、OS 標準の `CreateProcessWithLogonW`（`dwLogonFlags=0`、プロファイル未ロード、`CREATE_SUSPENDED`）へ変更。このため `SeDenyInteractiveLogonRight` は設定せず、代わりにランダムパスワードを主体 A からアクセス不能な `audit` 配下に秘匿し、`DenyNetwork`/`DenyRemoteInteractive` を維持。
3. **WinSta0 / Default デスクトップ**: 元 ACL に Users/INTERACTIVE ACE が無く USER32 初期化が失敗したため、`fugu_sbx_a` SID 向け最小 ACE（`0x103`/`0x41`）のみ追加。
4. **WFP 受信ループバック許可**: 送信側ループバック許可だけでは Gradle single-use Daemon の loopback listening へ接続できなかったため、受信層にループバック限定許可（weight 0x2000 > block-all 0x1000）を追加。非ループバック受信・送信全遮断と実機サービス 17 ポート遮断は維持。
5. **プロファイルディレクトリ**: 試行時に OS が `C:\Users\fugu_sbx_a` を作成したため、主体 A に FullControl Deny を付与して R/W を作業根のみに限定（実効書込 0）。ロールバックでアカウント・プロファイル・ProfileList 登録を削除する。

## 3. 適用結果・証跡

- 適用状態: `audit\isolation-state-v2.json`、WFP 記録 `audit\wfp-filters.tsv`、ログ `audit\logs\`（setup / fix-acls / adjust-winsta2 / reinstall-wfp / preflight-probe / run-* 等）。
- プリフライト実測 PASS（ACL 読取/書込分離、ループバック許可/遮断、外部・自ホスト LAN 遮断、非管理者権限）。
- 隔離 RUN 最終系列 `20261215-020304JST`: 4 ケースすべて `PASS`（詳細は `docs/audits/2026-12-15-B-245a-stage3-run-evidence.md`、台帳 `C:/fugu-sandbox/b245a/evidence/run-ledger.json` SHA-256 `c60f24d317807a154df14a650006129b5fa4e1063ee46d441b0e05eec96be151`）。
- ロールバック: 段階3独立パトロール完了後に、ETW 停止 → WFP Uninstall → Firewall ルール削除 → WinSta/Desktop ACE 除去 → NTFS ACE 除去 → アカウント・プロファイル削除 の順で実行し、別途 `docs/audits/2026-12-15-B-245-stage2b-rollback-record.md` に記録する（本記録作成時点では隔離構成を維持中）。

## 追記（再隔離 v3・2026-12-15 18:49〜19:18 JST）

- P1-1 是正に伴い、ユーザー選択「１いこう」（`docs/audits/2026-12-15-B-245-stage2b-supplement-approval.md`）に基づき構成2隔離を再適用した。
- 新隔離状態: `audit/isolation-state-v3.json`。アカウント SID `S-1-5-21-3631633792-3511938818-1826089601-1009`（`BUILTIN\Users` のみ、非管理者）、ランダムパスワードは `audit/fugu_sbx_a.credential.txt`（ロールバック時に削除）。
- WFP: **144 フィルタ**（送信全遮断 / 受信全遮断 / ループバック送受信許可 / 実機 17 ポート×TCP・UDP×V4・V6 の送信・受信遮断）、記録 SHA-256 `336895afdb9436b66083b7c4ae34a68657f57aacb79d670569f248600e85687c`、実測ダンプ `audit/wfp-filters-dump.xml`（8006283 bytes、SHA-256 `909fda13f50890d8e74de7f101320710a5db0469cb84c79fce177ac779c58533`）。
- Firewall 4 ルール（`FUGU_B245A_SBX_OUT_ALL` / `IN_ALL` / `SERVICE_PORTS_TCP` / `SERVICE_PORTS_UDP`）、NTFS ACL（作業木・inputs-ro Allow RX＋Deny `0x00010156`、audit/evidence/禁止 23 パス Deny FullControl、root/runs 書込 Deny、Windows\assembly RX）、WinSta0 `0x103` / Default `0x41` は v2 と同等以上。
- プロファイルディレクトリ `C:\Users\fugu_sbx_a` は今回の再隔離期間中は生成されなかった（`CreateProcessWithLogonW` flags=0 のため）。ロールバック記録票に記載済み。
- 監視強化: 全 RUN で Win32_Process（コマンドライン・親子・役割）と TCP/UDP 端点所有者を常時記録、C# 高速 TCP モニタ（約 100ms、iphlpapi）併用。Endpoint 違反 0・即時停止 0・ETW ポート対被覆 100%。詳細は `docs/audits/2026-12-15-B-245a-stage3-run-evidence.md` §2。
- 最終系列 `20261215-190937JST` 4 ケースすべて PASS、台帳 SHA-256 `da2f8eaa11ec666569878f3dfe1edec87d88fbcee67e8facca5b9d4e522461aa`。
- 再適用ロールバックは最終再パトロール完了後に実施し、本票末尾に結果を追記する。
- 注記: 最終 RUN 完了後（RUN 境界の事前・事後・隔離内マニフェストはいずれも一致）に Subject C が `docs/audits/2026-12-15-B-245a-stage3-run-evidence.md` の内容を最終系列へ更新し、本票末尾への追記および旧パトロール票冒頭の履歴注記を行った。固定ソース/入力の実行時マニフェストは RUN 中不変であり、事後の変更は監査文書 4 件（本票・run-evidence・旧パトロール票注記・rollback-record 追記）と新規再パトロール票 1 件のみである（すべて `docs/audits/` 配下）。
