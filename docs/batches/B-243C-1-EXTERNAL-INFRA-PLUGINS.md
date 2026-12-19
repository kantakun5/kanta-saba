# Batch B-243c-1: 外部 Paper 26.2 プラグイン — 運用・保護の新規8本

- **状態**: `計画`（別セッションで実行・未着手）
- **作成日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTERNAL-PAPER-PLUGINS](./B-243C-EXTERNAL-PAPER-PLUGINS.md)（マニフェスト・ピン・静的検証・ステージ復元・ライブ検証ラッパー・安全テンプレート）
- **対象 split ID**: **`B-243c-1`**（マニフェスト `distribution/manifests/b243c-external-plugins.json` の `split` が `B-243c-1` の8件）
- **担当モジュール**: `distribution`（検証実行・必要最小限の修正）／`docs`（監査記録・計画 CLOSED 化）
- **保護境界**: 本番 `26.2 - コピー`、`pins.json`、`artifacts.lock.json`、本番 Gateway/playit、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` の値は未接触・非出力。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。ボットは `fugubot1`〜`fugubot3` のみ。

## 1. 対象8本（すべて新規・`group=infra`）
| # | pluginName | バージョン | ファイル |
|---:|---|---|---|
| 1 | CoreProtect | 25.0 | `CoreProtect-CE-25.0.jar` |
| 2 | Chunky | 1.5.120 | `Chunky-Paper-1.5.120.jar` |
| 3 | ChunkyBorder | 1.2.87 | `ChunkyBorder-Paper-1.2.87.jar`（Chunky 必須） |
| 4 | AxInventoryRestore | 3.19.0 | `AxInventoryRestore-3.19.0.jar` |
| 5 | WorldEdit | 7.4.6 | `worldedit-bukkit-7.4.6.jar` |
| 6 | WorldGuard | 7.0.19 | `worldguard-bukkit-7.0.19.jar`（WorldEdit 必須） |
| 7 | ViewDistanceTweaks | 2.19.1-RELEASE | `view-distance-tweaks-2.19.1-RELEASE.jar` |
| 8 | FreedomChat | 1.7.9 | `FreedomChat-Paper-1.7.9.jar` |

## 2. ゴール / 非ゴール
- **ゴール**: `-Split B-243c-1` でピン検証→静的検証（8件・hard 依存閉包・衝突0）→`slot-2` 優先のステージ／Paper 実起動・2回連続ライブ PASS→SHA-256 復元→リース解放→証跡保存→独立パトロール4体 P0=0/P1=0→監査記録・計画 CLOSED→`main` 統合。
- **確認する安全設定**: `FreedomChat` は `rewrite-chat: false` テンプレート、`ViewDistanceTweaks` は `enabled: false` テンプレートが適用されること。`ChunkyBorder` は境界を新規設定・生成しないこと。`WorldEdit`/`WorldGuard` はコマンド応答とロードのみ。
- **非ゴール**: 他4分割（c-2〜c-5）、本番配備、追加34件、本番 BOM 変更、ゲーム内バランス・価格変更、ユーザー実機目視の代替主張。

## 3. ロックした判断
- 対象は上記8 JAR のみ。他 split の JAR・設定テンプレートをステージしない。
- 既存 Fugu ベースライン・既存設定（TAB/LuckPerms/Vault 等）は変更しない。
- 検証スロットは `slot-2` を使用する（現行 `slot-3` の FuguCore 外部台帳パスは許可ルート外のため fail-closed で拒否される。使う場合は設定正規化が必要）。`slot-2` が塞がっている場合はキュー待ちする。静的検証のベースラインは `slot-2\plugins` 固定。
- 本文・ログに秘密情報を出さない。

- 共通基盤のマニフェスト・スクリプト・シナリオは原則編集しない（不具合時は最小修正を記録し、別セッションと同時編集しない）。
- 証跡 JSON は UTF-8 BOM なし（PS5.1 では `Get-Content -Raw -Encoding UTF8`）。`-EvidenceDir` は新規/空のみで、既存非空はラッパーが拒否する（再実行は旧証跡を退避名へ変更するか新規ディレクトリ指定）。

## 4. 手順（別セッション）
1. 最新 `main` から専用 worktree／ブランチ（例 `feat/b243c-1-infra`）を作成し `fugu-coord.ps1 lane-register -Modules distribution,docs -Batch B-243c-1`。計画書を `IN PROGRESS` に更新。
2. `distribution/scripts/pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-1`（未取得は `-Split B-243c-1` で取得）。
3. `distribution/scripts/verify-b243c-external-plugins-static.ps1 -Split B-243c-1 -BaselinePluginsDir "$env:LOCALAPPDATA\fugu-verify\slot-2\plugins" -Out <evidence>\static-verify.json` → PASS。
4. `distribution/scripts/verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-1 -EvidenceDir "docs\audits\2026-12-20-b243c-1-evidence"` → ライブ2回連続 PASS・復元検証 PASS・リース解放（証跡 `docs/audits/2026-12-20-b243c-1-evidence/`）。失敗時は原因修正（ember-max 委譲）→再実行。
5. 独立パトロール4体（Read-Only：A=マニフェスト/ピン/静的8件、B=ステージ復元/安全設定、C=ライブ2回/証跡/復元、D=敵対的横断・本番未接触・スコープ）で P0=0/P1=0。
6. 監査記録 `docs/audits/2026-12-20-B-243c-1-verification.md` 作成、本計画を `CLOSED PASS` 化、コミット→merge リース→`check-main-clean`→`main` 統合→レーン/worktree 片付け。

## 5. 完了条件
- [ ] `-Split B-243c-1` ピン8/8・静的検証 PASS（依存不足0・衝突0）
- [ ] ライブ検証 2 回連続 PASS（8プラグイン＋Fugu 回帰、Fugu/Via エラー0）
- [ ] スロット SHA-256 復元・リース解放
- [ ] 独立パトロール4体 P0=0/P1=0
- [ ] 監査記録・計画 CLOSED・`main` 統合・片付け
- **未検証明記**: 各プラグインの網羅的ゲーム内機能・見た目最終確認、本番配備
