# Batch B-243c-4: 外部 Paper 26.2 プラグイン — 管理・チャット5本

- **状態**: `計画`（別セッションで実行・未着手）
- **作成日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTERNAL-PAPER-PLUGINS](./B-243C-EXTERNAL-PAPER-PLUGINS.md)
- **対象 split ID**: **`B-243c-4`**（マニフェストの `split` が `B-243c-4` の5件）
- **担当モジュール**: `distribution`（検証実行・必要最小限の修正）／`docs`（監査記録・計画 CLOSED 化）
- **保護境界**: 本番・`pins.json`・`artifacts.lock.json`・本番データ・`secrets/`・`.env` 等は未接触・非出力。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。

## 1. 対象5本（`group=admin`）
| # | pluginName | バージョン | ファイル | 依存・注意 |
|---:|---|---|---|---|
| 1 | InteractiveChat | 2026.1.3 | `InteractiveChat-2026.1.3.0.jar` | PlaceholderAPI＋Vault 必須（ベースラインに有） |
| 2 | InteractiveChatDiscordSrvAddon | 2026.1.3 | `InteractiveChatDiscordSrvAddon-2026.1.3.0.jar` | InteractiveChat＋DiscordSRV 必須 |
| 3 | Maintenance | 5.1.1 | `Maintenance-Paper-5.1.1.jar` | テンプレートで `maintenance-enabled: false` |
| 4 | MiniMOTD | 2.2.5 | `minimotd-paper-2.2.5.jar` | |
| 5 | Plan | 5.9+build.3945 | `Plan-5.9-dev-build-3945.jar` | beta・テンプレートで `Webserver.Disable_Webserver: true` |

## 2. ゴール / 非ゴール
- **ゴール**: `-Split B-243c-4` でピン検証→静的検証（5件・hard 依存充足・衝突0）→`slot-2` 優先のステージ／Paper 実起動・2回連続ライブ PASS→SHA-256 復元→リース解放→証跡→独立パトロール4体 P0=0/P1=0→監査記録・計画 CLOSED→`main` 統合。
- **確認する安全設定**: `Maintenance` の config が `maintenance-enabled: false` であること（自動メンテ突入なし）。`Plan` の Web サーバーが無効で `127.0.0.1:8804` が listening でないこと。InteractiveChat 系でチャット疎通が壊れないこと。
- **非ゴール**: 他分割、本番配備、Discord 本番接続設定・MOTD 本番文面・Plan 本番公開設定の確定、追加34件、ユーザー実機目視の代替主張。

## 3. ロックした判断
- 対象は上記5 JAR のみ。他 split の JAR・テンプレートをステージしない。
- InteractiveChat / Addon はベースラインの PlaceholderAPI・Vault・DiscordSRV をそのまま利用し、既存設定を上書きしない。
- 検証スロットは `slot-2` を使用する（現行 `slot-3` の FuguCore 外部台帳パスは許可ルート外のため fail-closed で拒否される。使う場合は設定正規化が必要）。`slot-2` が塞がっている場合はキュー待ちする。静的検証のベースラインは `slot-2\plugins` 固定。
- Plan / Maintenance の本番運用値はユーザー確認事項とし、本バッチは検証用安全テンプレートのみ。

- 共通基盤のマニフェスト・スクリプト・シナリオは原則編集しない（不具合時は最小修正を記録し、別セッションと同時編集しない）。
- 証跡 JSON は UTF-8 BOM なし（PS5.1 では `Get-Content -Raw -Encoding UTF8`）。`-EvidenceDir` は新規/空のみで、既存非空はラッパーが拒否する（再実行は旧証跡を退避名へ変更するか新規ディレクトリ指定）。

## 4. 手順（別セッション）
1. 最新 `main` から worktree／ブランチ（例 `feat/b243c-4-admin-chat`）+ `lane-register -Modules distribution,docs -Batch B-243c-4`。計画を `IN PROGRESS` に。
2. `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-4`（未取得は `-Split B-243c-4` で取得）。
3. `verify-b243c-external-plugins-static.ps1 -Split B-243c-4 -BaselinePluginsDir "$env:LOCALAPPDATA\fugu-verify\slot-2\plugins" -Out <evidence>\static-verify.json` → PASS。
4. `verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-4 -EvidenceDir "docs\audits\2026-12-20-b243c-4-evidence"` → 2回連続 PASS・8804 非待受・`maintenance-enabled: false`・復元 PASS・リース解放（証跡 `docs/audits/2026-12-20-b243c-4-evidence/`）。失敗時は ember-max 委譲で修正→再実行。
5. 独立パトロール4体（Read-Only：A=5件ピン/静的、B=Plan/Maintenance 安全設定・8804 非公開・ステージ復元、C=ライブ2回/チャット疎通/証跡、D=敵対的横断・本番未接触）P0=0/P1=0。
6. 監査記録 `docs/audits/2026-12-20-B-243c-4-verification.md`、計画 `CLOSED PASS`、コミット→merge リース→`main` 統合→片付け。

## 5. 完了条件
- [ ] `-Split B-243c-4` ピン5/5・静的検証 PASS（依存不足0・衝突0）
- [ ] ライブ検証 2 回連続 PASS（5プラグイン＋Fugu 回帰、Fugu/Via エラー0、8804 非待受、Maintenance 無効）
- [ ] スロット SHA-256 復元・リース解放
- [ ] 独立パトロール4体 P0=0/P1=0
- [ ] 監査記録・計画 CLOSED・`main` 統合・片付け
- **未検証明記**: Plan Web UI/Discord 連携/MiniMOTD 表示等の網羅的機能・見た目最終確認、本番配備
