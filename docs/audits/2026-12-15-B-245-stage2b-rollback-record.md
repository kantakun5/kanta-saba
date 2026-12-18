# B-245a-sandbox 段階2B 隔離環境ロールバック記録票（別票）

- **実施日時**: 2026-12-15 02:27:35〜02:31:41 JST（親ロールバック 02:27:35〜02:28:25、補完クリーンアップ 02:28:37〜02:31:41）
- **実施主体**: 主体 B（UAC 管理者権限・常駐昇格ヘルパー経由）
- **対象**: 段階2B 承認・適用記録票（`docs/audits/2026-12-15-B-245-stage2b-approval-and-application.md` / `2026-12-15-B-245-stage2b-application-record.md`）で適用した OS 隔離設定の全撤去
- **状態**: **ロールバック完了・検証済み**（隔離アカウント・ACL ACE・Firewall/WFP・WinSta/Desktop ACE・ETW はすべて除去済み。証跡は保持）

## 1. 実施内容と結果

| 手順 | 内容 | 結果 |
|---|---|---|
| 1. ETW 停止 | `logman stop FuguB245aSbxAudit -ets`、`logman query` で非存在確認 | 停止済み／アクティブセッションなし（query exit 非0） |
| 2. WFP 撤去 | `audit/wfp-filters.tsv` の全 76 フィルタ ID を `FwpmFilterDeleteById0`、サブレイヤ `b245a000-0000-4000-8000-000000000001` を `FwpmSubLayerDeleteByKey0` で削除 | `Uninstall = OK`。`netsh wfp show filters` 出力 XML（7,583,233 bytes）に `FUGU_B245A_SBX` 名ヒット **0 件** |
| 3. Windows Firewall 撤去 | `FUGU_B245A_SBX_*` 4 ルール削除 | 4 ルール削除、残存 **0** |
| 4. WinSta0 / Default ACE 撤去 | 追加した `fugu_sbx_a` SID ACE を SDDL から除去し `SetUserObjectSecurity` | WinSta0/Default とも更新成功、SDDL に SID 含まず（検証済み） |
| 5. NTFS ACE 撤去 | 作業木・`inputs-ro`・`C:\fugu-sandbox\b245a`／`runs`／`audit`／`evidence`・`C:\Users\fugu_sbx_a`・`C:\Windows\assembly` を `icacls /remove`。禁止 24 パス（`C:\gradle-home-fugu`、`C:\fugu-work`、`%LOCALAPPDATA%\fugu-verify`、`Desktop\26.2`、`Desktop\26.2 - コピー`、本命 `.git`、`C:\fugu-wt` 2 件、他 worktree 18 件）および `runs` 配下 41 実行根は初回リスト不備のため未処理だったが、補完として .NET `DirectorySecurity.PurgeAccessRules(SecurityIdentifier)`＋`Set-Acl` で除去 | 主要パスは `icacls /remove` 成功。補完後、全禁止パス・全 runs 実行根で SID ACE **0 件**、サンプル子ファイル（`gradle-home-fugu\caches\modules-2\modules-2.lock`、`fugu-work\tools\jdk-25\bin\java.exe`）も **0 件** |
| 6. アカウント削除 | `Remove-LocalUser fugu_sbx_a` | 削除成功、`Get-LocalUser` 存在 False、`secpol` の `fugu_sbx_a` 権限行 **0 件** |
| 7. プロファイル削除 | `C:\Users\fugu_sbx_a`（OS が試行時に作成）を初回 `Remove-Item` がアクセス拒否 → 補完で管理者権限 `cmd /c rd /s /q` 実行。ProfileList レジストリキー削除 | ディレクトリ・レジストリキーとも削除済み（存在 False） |
| 8. 秘密情報整理 | 無効化済みパスワードファイル `audit\fugu_sbx_a.credential.txt` を削除 | 削除済み |

- 実行ログ: `C:/fugu-sandbox/b245a/audit/logs/rollback.log`、`cleanup-profile.log`、`cleanup-profile2.log`、`cleanup-acls.log`、`cleanup-acls-dotnet.log`、`verify-rollback.log`

## 2. ロールバック後検証（実測）

- ローカルアカウント `fugu_sbx_a`: **存在せず**。プロファイルディレクトリ・ProfileList 登録: **存在せず**。LSA ユーザー権限（secpol）の `fugu_sbx_a` 行: **0 件**。
- Windows Firewall `FUGU_B245A_SBX_*`: **0 件**。WFP の `FUGU_B245A_SBX` フィルタ: **0 件**。
- WinSta0 / Default デスクトップ SDDL: `fugu_sbx_a` SID ACE **なし**（元の ACE 群のみ）。
- NTFS: 作業木（および `settings.gradle.kts`）、`inputs-ro`（および `jvm.dll`）、`C:\fugu-sandbox\b245a`、`runs`、`audit`、`evidence`、`C:\Windows\assembly`、禁止 24 パス、`runs` 配下 41 実行根のすべてで `fugu_sbx_a` SID ACE **0 件**（証跡ディレクトリの内容は不変保持）。
- ETW セッション `FuguB245aSbxAudit`: **存在せず**。
- 凍結 3 文書 SHA-256（再計算一致）: 正本 `2A0D2A09...4050A2` / 背景 `660E9584...CB3A8` / v9 マニフェスト `55DF49F2...249F`。
- 最終 RUN 台帳 `C:/fugu-sandbox/b245a/evidence/run-ledger.json` の SHA-256 はロールバック後も `c60f24d317807a154df14a650006129b5fa4e1063ee46d441b0e05eec96be151` で不変。
- 本番サーバー・検証スロット・`pins.json`・本番プレイヤーデータ・凍結文書・`LifeDatabase.java` DDL には未接触。

## 3. 残置物（意図的保持）

- `C:\fugu-sandbox\b245a\evidence\`（不変証跡アーカイブ・RUN 台帳）および `C:\fugu-sandbox\b245a\audit\`（ログ・目録・WFP 記録・aborted-attempts・host-scripts）は監査完了まで保持（ロールバック手順 5 の任意削除は監査完了後に実施可能）。
- `C:\fugu-sandbox\b245a\runs\` と `inputs-ro\` は証跡確認用に未削除（OS 権限・アカウント・ルールはすべて撤去済みで隔離は解除されている）。
- 常駐昇格ヘルパーは本記録作成後に `STOP` 送信で停止する。

---

## 4. 再隔離 v3（P1-1 是正）のロールバック追記（2026-12-15 19:25〜19:28 JST）

再パトロール 4 班すべて PASS（P0=0/P1=0）後、構成2隔離 v3（SID `S-1-5-21-3631633792-3511938818-1826089601-1009`、WFP 144 フィルタ、ACL 再付与）を完全撤去した。

- 実施ログ: `C:/fugu-sandbox/b245a/audit/logs/rollback-v3.log`、`verify-rollback-v3.log`
- **ETW** `FuguB245aSbxAudit`: 停止・非存在確認（query exit 非0）。
- **WFP**: 144 フィルタ＋サブレイヤ削除 `Uninstall=OK`。`netsh wfp show filters` 実測ダンプ（7,620,402 bytes）で `FUGU_B245A_SBX` ヒット **0**、SID `...-1009` ヒット **0**。
- **Windows Firewall**: `FUGU_B245A_SBX_*` 4 ルール削除、残存 **0**。
- **LSA 権限**: 現 SID `...-1009` および旧隔離時の残存 SID `...-1008` の `SeBatchLogonRight` / `SeDenyNetworkLogonRight` / `SeDenyRemoteInteractiveLogonRight` 等を `LsaRemoveAccountRights` で除去。`secedit` エクスポートの `fugu_sbx_a`・`-1009`・`-1008` ヒット **0**。
- **WinSta0 / Default デスクトップ**: 両 SID の ACE 除去（`winsta_has_sid=False`, `desktop_has_sid=False`）。
- **NTFS ACL**: 作業木・`inputs-ro`・sandbox root/`runs`・`audit`・`evidence`・`C:\Windows\assembly`・禁止パス（`C:\gradle-home-fugu`、`C:\fugu-work`、`%LOCALAPPDATA%\fugu-verify`、`Desktop\26.2`、`Desktop\26.2 - コピー`、本命 `.git`、`C:\fugu-wt` 2 件、他 worktree 17 件）・`runs` 配下実行根から両 SID の ACE を `PurgeAccessRules`＋`Set-Acl` で除去（残存検証で LEFTOVER 0）。
- **アカウント・プロファイル**: `fugu_sbx_a` 削除（存在 False）、`C:\Users\fugu_sbx_a` なし、ProfileList 登録なし、`audit/fugu_sbx_a.credential.txt` 削除済み。
- **常駐昇格ヘルパー**: `STOP` 送信で停止（プロセス非存在確認）。
- **保全**: 最終系列 `20261215-190937JST` の不変証跡アーカイブ・RUN 台帳（SHA-256 `da2f8eaa11ec666569878f3dfe1edec87d88fbcee67e8facca5b9d4e522461aa`）、`audit/` のログ・目録・WFP 記録・実測ダンプ・aborted-attempts は保持。凍結 3 文書 SHA-256 は不変（正本 `2A0D2A09...4050A2` / 背景 `660E9584...CB3A8` / v9 マニフェスト `55DF49F2...249F`）。
- **本番サーバー・検証スロット・`pins.json`・本番プレイヤーデータ・凍結文書・`LifeDatabase.java` DDL には未接触。**
