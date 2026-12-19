# Batch B-243c-5: 外部 Paper 26.2 プラグイン — 既存更新6本

- **状態**: `計画`（別セッションで実行・未着手）
- **作成日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTERNAL-PAPER-PLUGINS](./B-243C-EXTERNAL-PAPER-PLUGINS.md)
- **対象 split ID**: **`B-243c-5`**（マニフェストの `split` が `B-243c-5` の6件）
- **担当モジュール**: `distribution`（検証実行・必要最小限の修正）／`docs`（監査記録・計画 CLOSED 化）
- **保護境界**: 本番・`pins.json`・`artifacts.lock.json`・本番データ・`secrets/`・`.env` 等は未接触・非出力。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。

## 1. 対象6本（既存更新・`group=upgrade`）
| # | pluginName | 新バージョン | 新ファイル | 旧ファイル（置換） |
|---:|---|---|---|---|
| 1 | GSit | 3.9.0 | `GSit-3.9.0.jar` | `GSit-3.5.1.jar`（検証ベースラインに無ければ新規追加） |
| 2 | LuckPerms | v5.5.95-bukkit | `LuckPerms-Bukkit-5.5.95.jar` | `LuckPerms-Bukkit-5.5.65.jar` |
| 3 | TAB | 6.2.1 | `TAB v6.2.1.jar` | `TAB.v6.1.0.jar` |
| 4 | Vault（VaultUnlocked） | 2.21.0 | `VaultUnlocked-2.21.0.jar` | `VaultUnlocked-2.20.2.jar` |
| 5 | AxMinions | 1.0.21 | `AxMinions-1.0.21-all.jar` | `AxMinions-1.0.20-all.jar` |
| 6 | packetevents | 2.15.1+spigot | `packetevents-spigot-2.15.1.jar` | `packetevents-spigot-2.13.0.jar` |

## 2. ゴール / 非ゴール
- **ゴール**: `-Split B-243c-5` でピン検証→静的検証（6件・旧JAR置換後の依存閉包/衝突0）→`slot-2` 優先のステージ（旧JAR退避・新JAR配置）／Paper 実起動・2回連続ライブ PASS→SHA-256 復元（旧 JAR 復元）→リース解放→証跡→独立パトロール4体 P0=0/P1=0→監査記録・計画 CLOSED→`main` 統合。
- **確認事項**: Fugu ブリッジ群が更新後も正常（`/fugu balance` 応答、チャット、Vault/LuckPerms/TAB/AxMinions/PacketEvents 連携エラーなし）。既存設定ディレクトリ（TAB/LuckPerms/Vault/AxMinions 等）が上書きされず、復元後旧 JAR と設定 SHA-256 が一致すること。
- **非ゴール**: 他分割、本番配備、Fugu 側のコード改修（互換修正が必要なら別バッチ/ユーザー判断）、追加34件、ユーザー実機目視の代替主張。

## 3. ロックした判断
- 対象は上記6 JAR のみ。他 split の JAR・テンプレートをステージしない。
- 旧 JAR はマニフェスト `replacesFiles` に従い退避・新 JAR 配置（対象スロットに旧 JAR が無い場合は単純追加）。既存設定は保持。
- 検証スロットは `slot-2` を使用する（現行 `slot-3` の FuguCore 外部台帳パスは許可ルート外のため fail-closed で拒否される。使う場合は設定正規化が必要）。`slot-2` が塞がっている場合はキュー待ちする。静的検証のベースラインは `slot-2\plugins` 固定。
- 更新後の本番採用は検証結果を記録したうえで別途ユーザー判断・明示 OK。

- 共通基盤のマニフェスト・スクリプト・シナリオは原則編集しない（不具合時は最小修正を記録し、別セッションと同時編集しない）。
- 証跡 JSON は UTF-8 BOM なし（PS5.1 では `Get-Content -Raw -Encoding UTF8`）。`-EvidenceDir` は新規/空のみで、既存非空はラッパーが拒否する（再実行は旧証跡を退避名へ変更するか新規ディレクトリ指定）。

## 4. 手順（別セッション）
1. 最新 `main` から worktree／ブランチ（例 `feat/b243c-5-upgrades`）+ `lane-register -Modules distribution,docs -Batch B-243c-5`。計画を `IN PROGRESS` に。
2. `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-5`（未取得は `-Split B-243c-5` で取得）。
3. `verify-b243c-external-plugins-static.ps1 -Split B-243c-5 -BaselinePluginsDir "$env:LOCALAPPDATA\fugu-verify\slot-2\plugins" -Out <evidence>\static-verify.json` → PASS（旧JAR除外後の衝突0）。
4. `verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-5 -EvidenceDir "docs\audits\2026-12-20-b243c-5-evidence"` → 2回連続 PASS・復元 PASS・リース解放（証跡 `docs/audits/2026-12-20-b243c-5-evidence/`）。失敗時は ember-max 委譲で原因修正（設定互換等）→再実行。
5. 独立パトロール4体（Read-Only：A=6件ピン/静的/旧置換、B=旧JAR退避・設定保持・SHA復元、C=ライブ2回/Fugu回帰/証跡、D=敵対的横断・本番未接触）P0=0/P1=0。
6. 監査記録 `docs/audits/2026-12-20-B-243c-5-verification.md`、計画 `CLOSED PASS`、コミット→merge リース→`main` 統合→片付け。

## 5. 完了条件
- [ ] `-Split B-243c-5` ピン6/6・静的検証 PASS（旧置換後の依存不足0・衝突0）
- [ ] ライブ検証 2 回連続 PASS（更新6プラグイン＋Fugu 回帰、Fugu/Via エラー0）
- [ ] 旧 JAR・既存設定含むスロット SHA-256 復元・リース解放
- [ ] 独立パトロール4体 P0=0/P1=0
- [ ] 監査記録・計画 CLOSED・`main` 統合・片付け
- **未検証明記**: GSit 動作・TAB 見た目・AxMinions 実挙動等の網羅的機能・見た目最終確認、本番配備
