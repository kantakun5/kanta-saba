# B-245a-sandbox 段階 2B 独立事前承認申請票（構成 2：ホスト OS 強制隔離）

- **申請日時**: 2026-12-15 00:35 JST
- **状態**: **ユーザー承認待ち（OS/VM/権限変更 未適用・Gradle 未起動）**
- **対象範囲**: **`B-245a-sandbox`（段階 2B 隔離環境準備および段階 3 単体・JAR 隔離 RUN）のみ**
  - 実サーバー接続・実経済・実クライアント・検証スロット（`slot-1/2/3`）・本番環境・二段目の通信許可はすべて対象外（OFF 固定）
- **紐付け凍結 3 文書 SHA-256（段階 1/2A と完全一致・不変確認済み）**:
  1. `docs/batches/B-245-FUGU-LIFE-REBORN.md`: `2A0D2A0986CA08874DE9131BC4A45FE6274420177333A3EF8C87F254AD4050A2`
  2. `docs/design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md`: `660E9584B80C81D1D74F6A360AC13A6828A846CB418A6E6F5CB51BD7797CB3A8`
  3. `docs/audits/2026-12-14-B-245-v9-resubmit-manifest.md`: `55DF49F2124D7605DBE04C43CAF45F75AC63C9D724681FF5FCC2D1DD4A17249F`
- **先行完了票（参照のみ）**:
  - 段階 1 設計審査判定票: Dot 独立再監査（`80fbdad0c5bfbfad0d047ab47a9610a7da834a3d7eb8557c5efcec26246cb7ab`）
  - 段階 2A 着工許可票: `docs/audits/2026-12-14-B-245-stage2a-start-approval.md`
  - 段階 2A 静的パトロール最終サマリ: `docs/audits/2026-12-14-B-245a-static-patrol-summary.md`（Round 1〜5 異種モデル全 `PASS (P0=0/P1=0/P2=0)`）

---

## 1. 構成 2 採用の根拠（非昇格・読み取り実測）

- **OS / CPU**: `Microsoft Windows 11 Pro` (`10.0.26200`, SKU 48) / `AMD Ryzen 7 9800X3D`（`VirtualizationFirmwareEnabled=True`）
- **VM 機能の現状**: `Containers-DisposableClientVM`（Windows Sandbox）・`Microsoft-Hyper-V-All`・`VirtualMachinePlatform`・`HypervisorPlatform` はすべて無効（`InstallState=2`、`HypervisorPresent=False`、`WindowsSandbox.exe` なし）
- **採用理由**: 構成 1（一時 VM）は Windows 機能有効化と PC 再起動 1 回を要するため、2026-12-15 00:34 JST のユーザー選択に基づき、正本 v9 §S1 の **構成 2（ホスト OS 強制隔離・再起動不要・同等保証の起動前証明）** を採用する。
- **B-Guest の扱い**: 非 VM 構成のため正本 v9 §S1 に従い `B-Guest = N/A（非VM構成のため）` とし、ホスト側管理者権限の **主体 B による連続観測（ETW＋WFP＋Job Object）** を必須とする。
- **`SANDBOX_INPUTS_RO` 元資産（6 点すべて実在確認済み・コピー元として読取のみ）**:
  - JDK 25: `C:\fugu-work\tools\jdk-25`
  - Gradle 9.5.1 配布物: `C:\gradle-home-fugu\wrapper\dists\gradle-9.5.1-bin`
  - Gradle RO 依存キャッシュ元: `C:\gradle-home-fugu\caches\modules-2`（`files-2.1` / `metadata-2.107`）
  - Fabric Loom キャッシュ元: `C:\gradle-home-fugu\caches\fabric-loom`
  - 補助 JAR 2 件: `distribution\artifacts\VaultUnlocked-2.20.2.jar` / `PlaceholderAPI-2.12.3.jar`
  - init スクリプト: 正本 v9 §S1 固定内容の `sandbox-cache.init.gradle.kts` を新規生成

---

## 2. 事前承認を求める OS / 権限変更内容（UAC 管理者権限・再起動不要）

隔離ルートを **`C:\fugu-sandbox\b245a\`** に集約し、以下の 4 点のみを設定する（OS 機能の追加/削除・レジストリ恒久変更・既存データ改変は行わない）。

### 変更 1｜専用非特権ローカルアカウント作成
- **対象**: ローカルユーザー **`fugu_sbx_a`**（主体 A 専用）
- **内容**: ランダム強パスワードで新規作成し、標準 `Users` / `Administrators` に属さない最小権限アカウント（対話ログオン不要・ネットワークログオン不可・パスワード変更不可）として作成する。

### 変更 2｜NTFS 明示 ACL（3 主体権限分離）
- **`fugu_sbx_a`（主体 A）へ R/W（Modify）を許可する唯一の範囲**:
  - 当該 `runId` の実行書込根 `C:\fugu-sandbox\b245a\runs\<runId>\` のみ
- **`fugu_sbx_a` へ RO（Read & Execute）のみ許可・書込/削除を明示 Deny**:
  - 作業木 `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b245-life-jobs-revival`
  - 読取専用固定入力 `C:\fugu-sandbox\b245a\inputs-ro`
- **`fugu_sbx_a` へ全面アクセス禁止（明示 Deny ACL：読取・書込・列挙・削除すべて拒否）**:
  - `C:\fugu-sandbox\b245a\audit`（`SANDBOX_AUDIT_ROOT`・主体 B 専用）
  - `C:\fugu-sandbox\b245a\evidence`（`SANDBOX_EVIDENCE_ARCHIVE`・主体 B 専用）
  - `C:\gradle-home-fugu`・`C:\fugu-work`
  - `C:\Users\12100f\Desktop\26.2`・`C:\Users\12100f\Desktop\26.2 - コピー`・`%LOCALAPPDATA%\fugu-verify`
  - `C:\Users\12100f\Desktop\じさく\.git` および他 worktree
- ※既存フォルダの元 ACL / 継承設定は一切削除・改変せず、`fugu_sbx_a` SID 向けの ACE のみを追加する。

### 変更 3｜Windows Firewall / WFP アウトバウンド＆既存ポート遮断ルール
- **ルール名プレフィックス**: `FUGU_B245A_SBX_*`
- **内容**: `fugu_sbx_a` の SID に紐づく以下の通信を **起動前に実効ブロック** する：
  - 非ループバック全通信（IPv4/IPv6・TCP/UDP/ICMP のアウトバウンド＆インバウンドすべて）
  - 本機既存実機サービスポートへのループバック通信（`1123-1125`, `25565`, `25575-25577`, `8165-8167`, `8265-8267`, `8365-8367`, `8787`）
- **許可される唯一の通信**: 同一 `runId` 内の `GradleLauncher ↔ single-use GradleDaemon ↔ GradleWorkerMain` 間における `127.0.0.1`/`::1` エフェメラル TCP IPC のみ（主体 B が両端 PID・コマンドライン・親子関係・ポート束縛を同時記録し、役割外ループバックや独自 `ServerSocket` 検知時は即停止・`FAIL`）。

### 変更 4｜主体 B（管理者権限）による `CREATE_SUSPENDED` ＋ Job Object ＋ ETW 連続監査
- **内容**:
  1. 主体 B が `fugu_sbx_a` として Gradle 9.5.1 を `CREATE_SUSPENDED` で起動
  2. Windows Job Object（`JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`）へ割当（全子孫プロセスへ強制継承）
  3. ホスト側 ETW 監査セッション（セッション名 `FuguB245aSbxAudit`：プロセス作成/終了・TCP/UDP ネットワーク・ファイル監査）を開始し、開始証明を `SANDBOX_AUDIT_ROOT` へ書き出し
  4. `ResumeThread` で実行開始
  5. 終了時は **①主体 A 終了 → ②Job Object 所属 PID `0` 件の独立確認 → ③主体 B 証跡コレクタによる不変証跡アーカイブ＆`run-ledger.json` 固定 → ④隔離解除（Job Object / ETW 停止）** の厳格順序を遵守

---

## 3. ロールバック手順（再起動不要・完全原状復帰）

段階 3 完了後、または中断・ロールバック指示時は、以下を管理者権限で実行して完全に原状復帰する：

1. `FuguB245aSbxAudit` ETW セッションの停止・削除、および `fugu_sbx_a` 残存プロセス `0` 件の確認
2. `FUGU_B245A_SBX_*` の Windows Firewall / WFP ルールを全件削除
3. 既存ディレクトリへ付与した `fugu_sbx_a` SID 向けの ACE のみを `icacls <path> /remove fugu_sbx_a` で除去（元の継承 ACL は不変）
4. ローカルアカウント `fugu_sbx_a` を削除（`net user fugu_sbx_a /delete`）
5. 必要に応じ証跡転記・監査完了後に `C:\fugu-sandbox\b245a\` を削除

---

## 4. 承認欄（ユーザー確認後に別票の「段階 2B 承認・適用記録票」を起票）

- 上記「変更 1〜4」および「ロールバック手順」に基づく **UAC 昇格による構成 2 隔離環境構築** と、プリフライト全項目合格後の **段階 3 隔離 RUN 実行（`suite`＋`jar-run1/2/3`）** を承認いただくことで、独立 2B 承認・適用記録票を確定して準備へ進みます。
