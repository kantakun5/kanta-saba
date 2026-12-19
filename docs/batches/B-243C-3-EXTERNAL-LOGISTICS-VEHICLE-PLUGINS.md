# Batch B-243c-3: 外部 Paper 26.2 プラグイン — 物流・村人・乗物6本

- **状態**: `計画`（別セッションで実行・未着手）
- **作成日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTERNAL-PAPER-PLUGINS](./B-243C-EXTERNAL-PAPER-PLUGINS.md)
- **対象 split ID**: **`B-243c-3`**（マニフェストの `split` が `B-243c-3` の6件）
- **担当モジュール**: `distribution`（検証実行・必要最小限の修正）／`docs`（監査記録・計画 CLOSED 化）
- **保護境界**: 本番・`pins.json`・`artifacts.lock.json`・本番データ・`secrets/`・`.env` 等は未接触・非出力。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。

## 1. 対象6本（旧 1.21.8 引き継ぎ・`group=legacy`）
| # | pluginName | バージョン | ファイル |
|---:|---|---|---|
| 1 | VillagerInABukkit | 1.6.4 | `VillagerInABukkit-paper-1.6.4.jar` |
| 2 | SilkSpawners_v2 | 3.1.0 | `SilkSpawners_v2.jar` |
| 3 | Hopplet | 0.1.22 | `Hopplet-0.1.22.jar` |
| 4 | Bookshelf | 2026.1.4 | `Bookshelf-2026.1.4.0.jar` |
| 5 | MinecartTrains | 1.4.3 | `MinecartTrains-1.4.3.jar`（PuddingAPI 必須・beta） |
| 6 | PuddingAPI | 2611162255 | `PuddingAPI-2611162255.jar`（beta） |

## 2. ゴール / 非ゴール
- **ゴール**: `-Split B-243c-3` でピン検証→静的検証（6件・PuddingAPI 依存含む・衝突0）→`slot-2` 優先のステージ／Paper 実起動・2回連続ライブ PASS→SHA-256 復元→リース解放→証跡→独立パトロール4体 P0=0/P1=0→監査記録・計画 CLOSED→`main` 統合。
- **確認事項**: `VillagerInABukkit` が Fugu 3D 商人を誤捕獲しない既定設定であること（コード/設定確認・可能なら安全な範囲でログ/コマンド確認）。MinecartTrains/PuddingAPI は beta 版でありロード・コマンド応答・エラーなしを確認。Hopplet 等の既定で自動搬送設定が既存ベースラインと矛盾しないこと。
- **非ゴール**: 他分割、本番配備、追加34件、Fugu 3D 商人/ミニオン/物流の仕様変更、ユーザー実機目視の代替主張。

## 3. ロックした判断
- 対象は上記6 JAR のみ。他 split の JAR・テンプレートをステージしない。
- `MinecartTrains` は `PuddingAPI` と同 split で同時投入。
- 検証スロットは `slot-2` を使用する（現行 `slot-3` の FuguCore 外部台帳パスは許可ルート外のため fail-closed で拒否される。使う場合は設定正規化が必要）。`slot-2` が塞がっている場合はキュー待ちする。静的検証のベースラインは `slot-2\plugins` 固定。
- beta プラグインの採用可否は検証結果を記録し、本番導入は別途ユーザー判断・明示 OK。

- 共通基盤のマニフェスト・スクリプト・シナリオは原則編集しない（不具合時は最小修正を記録し、別セッションと同時編集しない）。
- 証跡 JSON は UTF-8 BOM なし（PS5.1 では `Get-Content -Raw -Encoding UTF8`）。`-EvidenceDir` は新規/空のみで、既存非空はラッパーが拒否する（再実行は旧証跡を退避名へ変更するか新規ディレクトリ指定）。

## 4. 手順（別セッション）
1. 最新 `main` から worktree／ブランチ（例 `feat/b243c-3-logistics-vehicle`）+ `lane-register -Modules distribution,docs -Batch B-243c-3`。計画を `IN PROGRESS` に。
2. `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-3`（未取得は `-Split B-243c-3` で取得）。
3. `verify-b243c-external-plugins-static.ps1 -Split B-243c-3 -BaselinePluginsDir "$env:LOCALAPPDATA\fugu-verify\slot-2\plugins" -Out <evidence>\static-verify.json` → PASS。
4. `verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-3 -EvidenceDir "docs\audits\2026-12-20-b243c-3-evidence"` → 2回連続 PASS・復元 PASS・リース解放（証跡 `docs/audits/2026-12-20-b243c-3-evidence/`）。失敗時は ember-max 委譲で修正→再実行。
5. 独立パトロール4体（Read-Only：A=6件ピン/静的、B=VillagerInABukkit 既定/Fugu 誤捕獲・ステージ復元、C=ライブ2回/証跡、D=敵対的横断・本番未接触）P0=0/P1=0。
6. 監査記録 `docs/audits/2026-12-20-B-243c-3-verification.md`、計画 `CLOSED PASS`、コミット→merge リース→`main` 統合→片付け。

## 5. 完了条件
- [ ] `-Split B-243c-3` ピン6/6・静的検証 PASS（依存不足0・衝突0）
- [ ] ライブ検証 2 回連続 PASS（6プラグイン＋Fugu 回帰、Fugu/Via エラー0）
- [ ] スロット SHA-256 復元・リース解放
- [ ] 独立パトロール4体 P0=0/P1=0
- [ ] 監査記録・計画 CLOSED・`main` 統合・片付け
- **未検証明記**: 各プラグインの網羅的ゲーム内機能・VillagerInABukkit の捕獲拒否実操作・本番配備
