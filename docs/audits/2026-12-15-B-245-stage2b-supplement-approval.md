# B-245a-sandbox 段階2B 追補承認票（P1-1 是正・再隔離）

- **承認日時**: 2026-12-15 18:49 JST
- **承認主体**: ユーザー（本会話での明示選択「１いこう」: Patrol D P1-1 是正・隔離再適用・再 RUN・再パトロール）
- **対象範囲**: `B-245a-sandbox` の段階3再実行のみ（実サーバー・実クライアント・本番操作は対象外・OFF 固定）
- **紐付け凍結 3 文書 SHA-256（不変）**: 正本 `2A0D2A09…4050A2` / 背景 `660E9584…CB3A8` / v9 マニフェスト `55DF49F2…249F`
- **先行承認**: `docs/audits/2026-12-15-B-245-stage2b-approval-and-application.md`（構成2・ホスト OS 強制隔離）

## 1. 追補確認した技術的差分（P2-1）

前回 2B 申請文言からの差分（非管理者・隔離境界維持を確認済み）を再隔離でも維持することを追補承認：
1. アカウント `fugu_sbx_a` は `BUILTIN\Users` 所属（非管理者・Administrators 非所属）。標準ランタイム実行に必要。
2. 起動は `CreateProcessWithLogonW`（`dwLogonFlags=0`、`CREATE_SUSPENDED`）＋ Job Object（`KILL_ON_JOB_CLOSE`）＋ ETW。`SeDenyNetworkLogonRight`・`SeDenyRemoteInteractiveLogonRight` は維持。
3. WinSta0（mask `0x103`）・Default デスクトップ（mask `0x41`）に SID 向け最小 ACE を追加。
4. WFP 受信ループバック許可（weight `0x2000`）を維持しつつ、**今回 P2-3 対応で受信 17 ポート遮断（TCP/UDP×V4/V6、weight `0x3000`）を追加**（合計 144 フィルタ）。WFP 実測ダンプ（`netsh wfp show filters`）を監査領域へ保存（P2-2 対応）。
5. 各実行根の `gradle-user-home/gradle.properties` に `org.gradle.problems.report=false`。
6. プロファイルディレクトリ `C:\Users\fugu_sbx_a` は生成後に主体 A へ FullControl Deny を付与。

## 2. P1-1 是正内容（今回の再 RUN で追加）

- 各 RUN の監視ループで 1 秒ごとに Job Object 所属全 PID の `Win32_Process`（ppid・image・CommandLine・ExecutablePath）を継続取得・記録。
- 同 PID の `Get-NetTCPConnection`／`Get-NetUDPEndpoint` を毎秒取得し、ループバック待受ポートの所有 PID・役割（GradleDaemon/GradleWorkerMain/Launcher 等）を記録。確立済みループバック接続は宛先ポートの待受所有 PID が Job 内か照合。
- 想定外イメージ・未分類 Java 役割・非ループバック待受/接続・実機サービス 17 ポート待受/接続・Job 外プロセスのループバック待受への接続を検知した時点で `TerminateJob` し即 `FAIL`。
- ETW 解析側で全ループバックポート対が「観測された Job 所有待受ポート」で被覆されていることを必須判定。
- 証跡は各 RUN の `proofs/<runId>-endpoint-ownership.json`・`.jsonl` として不変アーカイブへ保存。

## 3. その他 P2 対応

- P2-4: 証跡文書に `archiveFileCount` の定義（`manifest-sha256.tsv` 自体を除く収載数、実体は +1）を明記。
- P2-5: 台帳トップレベル `generatedAt` は初回作成時刻である旨を明記。
- P2-6: ロールバック記録票にプロファイル削除済みを記載済み。適用記録にも追記する。
- P2-1（静的スキャン方法論）: `prepare-preflight.ps1` を内容走査＋無害ヒット分類に修正し、新旧スキャン JSON を保存。
- P2-3（到達不能重複ブロック）: 固定ソース保護のため今回は未変更（後続保守バックログ）。
