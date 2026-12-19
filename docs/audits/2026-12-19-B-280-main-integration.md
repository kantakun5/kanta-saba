# B-280 main 統合記録（2026-12-19）

- **対象**: `feat/b234b-tv-showcase`（ブランチ先端 `1fea808d`）→ `main`
- **main 統合前 HEAD**: `e2aa4ec8`（他レーン生成の未追跡監査資料を保全コミット・main dirty 解消済み）
- **main 取り込み**: `55ae5009`（`Merge branch 'main' into feat/b234b-tv-showcase`。main の 180 コミットを取り込み、コンフリクトなし）
- **統合コミット**: `fc3bfb9b`（`merge(B-280): Fugu TV Wave 3 実YouTube再生・TV操作UI・KantaLab 16メディア実機ショーケースを統合（978 tests・slot-3実機・E2E・パトロール4体/Visual QA PASS）`、parents: `e2aa4ec8` = main 統合前 / `55ae5009` = ブランチ先端）
- **merge リース**: `lease-3e14e92619d9`（取得 2026-12-19 19:14 JST・期限 19:44:36 → 統合・検証・記録後に解放）
- **ユーザー承認**: 2026-12-19「統合しよおおう」

## コンフリクト・保全確認

- main 取り込み時: `distribution/scripts/real-client-test.ps1`・`fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java`・`fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java` の 3 ファイルが自動マージ、コンフリクト 0。
- main へのマージ: コンフリクトなし。`main^2`（`55ae5009`）と統合後ツリーの差分 0、main 既存ファイルの削除 0（`git diff --diff-filter=D fc3bfb9b^1 fc3bfb9b` 空）。
- `B-234b` / `B-272` / `B-275` の既存証跡・`OnboardingNetworking.java` などは未改変。`real-client-test.ps1` の `tv-playback` 分岐・`rg` 確認、`FuguCompanionClient` の TV 3 登録、`FuguClientBotMod` の `tv-playback` 分派、`fugu-tv-core` jar-in-jar 設定の維持を確認。

## 統合後検証（main / `fc3bfb9b`、対象 3 モジュール）

実行コマンド:

```
gradlew.bat :fugu-tv-core:test :fugu-tv:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-tv:jar --rerun-tasks --no-daemon
```

| 対象 | 結果 |
|---|---|
| `fugu-tv-core` | **160 tests PASS**（13 suites / failures 0 / errors 0 / skipped 0） |
| `fugu-tv` | **319 tests PASS**（22 suites / failures 0 / errors 0 / skipped 0） |
| `fugu-companion-fabric` | **584 tests PASS**（85 suites / failures 0 / errors 0 / skipped 0） |
| 合計 | **1,063 tests PASS**（BUILD SUCCESSFUL in 1m26s） |
| `:fugu-companion-fabric:compileClientBotJava` / `:fugu-tv:jar` | **BUILD SUCCESSFUL** |
| `real-client-test.ps1` 構文 | Parser errors **0** |
| `git diff --check`（ブランチ取り込み後） | 問題なし |

- ブランチ側の事前検証（単体 978 件・`slot-3` 実機 1 回・`main` 取り込み前の独立パトロール 4 体 P0=0/P1=0・Visual QA PASS）は [検証記録](2026-12-19-B-280-tv-wave3-playback-verification.md) / [パトロール記録](2026-12-19-B-280-patrols.md) / [Visual QA 記録](2026-12-19-B-280-kantalab-visual-qa.md) を参照。
- main 取り込みによる fabric テスト増（499→584）は main 側で追加されたテストを含む。今回の対象 3 モジュール実行では失敗・エラー・スキップ 0。
- 実機再撮影・ブラウザ E2E の再実行は行っていない（ブランチ側の実機証跡・KantaLab 検証を公式証跡とする。統合後はコード・設定の差分がないことを確認）。
- KantaLab Platform（`Platform/services/mc-live-hub`、git 管理外）は B-280 検証時に更新・反映済み。共有サービスは並行レーンにより再起動され得る。

## ドキュメント更新

- [B-280 計画書](../batches/B-280-FUGU-TV-WAVE3-REAL-YOUTUBE-PLAYBACK.md): 状態を `CLOSED PASS` へ更新、main 統合記録を追記。
- [STATUS.md](../STATUS.md) / [NEXT-CONTEXT.md](../NEXT-CONTEXT.md): 「いまここ」「いまの到達点」へ B-280 の統合完了を追記（作業ブランチでは未編集）。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は本統合コミット後の main 上で更新（作業ブランチ保護ルール遵守）。

## 保護境界

- 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番プレイヤーデータ・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。
- 既存 B-234b / B-272 / B-275 証跡は未変更。
