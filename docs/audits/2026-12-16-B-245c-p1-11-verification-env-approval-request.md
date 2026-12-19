# B-245c スコープ B 実機検証（P1-11 検証環境排他）承認申請票

- **作成日**: 2026-12-16
- **状態**: **承認済み（2026-12-16 ユーザー承認・2026-12-17 実施完了）** — 実施結果は [2026-12-17-B-245c-p1-11-verification-evidence.md](2026-12-17-B-245c-p1-11-verification-evidence.md)、Visual QA は [2026-12-17-B-245c-visual-qa.md](2026-12-17-B-245c-visual-qa.md)
- **対象**: `B-245c` スコープ B の実機検証（実クライアント OpenGL 検証・2-Bot ライブテスト・独立 Visual QA）
- **根拠**: `docs/batches/B-245-FUGU-LIFE-REBORN.md` §4.5（P1-11 検証環境の排他）／`docs/batches/B-245c-LIFE-UI-HUD-WAVE3.md` §4.2
- **事前状況**: 実装・全単体テスト（client 689 / fabric 348 / hub 71 / life 221 / life-core 124、全 0 fail/error/skip）・`:fugu-life:verifyLifeArtifacts` PASS・独立パトロール 4 班 **P0=0 / P1=0** 完了。実クライアント/実サーバー検証は未実施。

## 1. 使用する検証資源（本番非接触）

- **検証スロット**: `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`、Paper 26.2 / port 1125・RCON 25577、priority=2）を第一候補。`fugu-coord.ps1` で空き・利用権を確認し、予約キュー経由で使用する。`slot-1`（人間確認用 `Desktop\26.2`）は使用しない。
- **本番非接触**: `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、本番 Gateway/playit、本番プレイヤーデータ、凍結 3 文書には一切触れない。
- **利用権**: 予約・取得・解放は親セッション（`ses_d920bc793ffeK2V1KxBu0yclXv`）に一本化し、子プロセスは再取得・解放しない。`real-client-test.ps1` / `live-test.ps1` は予約キュー（`-Owner` / `-ReservationId`）経由で実行する。

## 2. 事前バックアップ・復元（同一起点へ戻す）

1. 検証開始前に `slot-3` が停止中（Paper プロセスなし）であることを確認する。
2. **`slot-3` 全体**を `%LOCALAPPDATA%\Temp\opencode\b245c-slot3-backup-<timestamp>` へコピーし、全ファイルの相対パス・サイズ・SHA-256 マニフェストを保存する（DB・WAL・ワールド・playerdata・Core/Jobs/国庫・設定・JAR・権限を一括退避）。
3. クライアント実行根（`fugu-companion-fabric/run-bot*` など、存在する場合）も同様にバックアップし、設定・スクリーンショット以外の変更を検証後に復元する。
4. 検証終了後（失敗・中断時も同じ手順）:
   - サーバー・クライアントプロセス停止、残留プロセス 0 を確認。
   - `slot-3` をバックアップから完全復元し、事前マニフェストと全ファイル一致（差分 0）を検証。
   - 起動→停止の復元予行（Paper が正常起動し `plugins/FuguLife.jar` 不在・元の `FuguCommandHub.jar` 復元・`plugins/FuguLife/` 除去を確認）後、利用権を解放する。
5. 変更は検証スロット内の一時配置のみとし、本番・他スロットへ波及させない。

## 3. 検証スロットへの一時変更（復元前提）

- ビルド成果物 `:fugu-life:jar` を `slot-3/plugins/FuguLife.jar` に配置（既存なし）。
- ビルド成果物 `:fugu-command-hub:jar` で `slot-3/plugins/FuguCommandHub.jar` を更新（元 JAR はスナップショットに保持）。
- `slot-3/plugins/FuguLife/config.yml` を **検証専用** `verification-fixture: true` で作成（依頼 3 枠の確定値 fixture。既定は false のまま、本番配布物には入れない）。
- 既存 `FuguCore` の `companion-required: true` は実クライアント検証では維持。2-Bot（Mineflayer）検証では `distribution/live-test/overlays/companion-required-false.yml` による一時スワップ（`live-test.ps1` の既存機構、終了時バイト復元）のみ使用する。
- テストプレイヤーは `fugubot1` / `fugubot2`（規定ボット名のみ）を使用。人 OP 名は使用しない。`slot-3` 内のテストデータ操作のみ許可。

## 4. 追加する検証ハーネス（テスト専用・製品外）

1. **実クライアント用 clientBot シナリオ**（`fugu-companion-fabric/src/clientBot/**`、製品 JAR から除外・`compileClientBotJava` のみ）:
   - `LifeUiBotScenario`（シナリオ名 `b245c-life-ui`）: 参加→`/life` で `FuguLifeScreen` を開き、5 タブを巡回してスクリーンショット取得、メイン職切替（王冠バッジ）、直通コマンド後の画面クローズ、ESC→`/life` 再オープン、`/menu` の生活職ハブ導線、`/life vfx` の FLV1 3D 補助描画、`LifeHudOverlay` 表示、HUD レイアウト画面の `生活HUD` 表示、`G` キー／モード切替での即時 HUD 切替、`← メニュー` 帰還を実測。
   - `LifePeerBotScenario`（シナリオ名 `b245c-life-peer`、`fugubot2`）: 同意検証の相手役。プロンプト受信・承認/拒否の同意バー操作・スクリーンショット取得。
   - `real-client-test.ps1` に `b245c-life-ui` ↔ `b245c-life-peer` の対応（1〜2 行）を追加し、`-RequireCompanion` で実行する。
2. **2-Bot ライブ検証シナリオ**（`distribution/live-test/scenarios/b245c-life.mjs`、検証専用）:
   - `fugubot1` / `fugubot2` で `/life`・`/life1`・`/life2`・`/life vfx` を実行し、サーバーエラー 0・`FuguLife` プラグインによる検証 fixture 初期化（`plugins/FuguLife/life.db` の `life_profiles` / `life_job_progress` 7 職 / `life_daily_quest_sets`・`life_daily_quests` 3 枠・`qgen:` ジャーナル・`state_version=1`）、同意検証コマンドのサーバー処理・クラッシュなしを確認。既存 `companion-required-false.yml` オーバーレイで一時スワップし、終了時に SHA-256 バイト一致復元を行う。

> **モジュール重複の確認**: `distribution/**` は稼働中レーン（`ses-b234b-fugu-tv-paper`, `ses-b221-infra`, `ses-b249h-kantalab-mocap-reel`）と共有モジュール。追加変更は上記検証ハーネスのみに限定し、並行所有の承認を依頼する。

## 5. 検証実行手順（承認後）

1. `fugu-coord.ps1 status` / `check-main-clean` 確認。
2. `slot-3` の事前バックアップ＆マニフェスト作成。
3. 検証用 JAR ビルド（`fugu-life:jar` / `fugu-command-hub:jar` / `fugu-companion-fabric` クライアントは clientBot 実行タスクでビルド）と一時配置。
4. **実クライアント検証 2 回連続**: `real-client-test.ps1 -Scenario b245c-life-ui -RequireCompanion` を予約キュー経由で 2 回実行（各回 `summary.json`・`report.json`・`peer-report.json`・スクリーンショット・ログ取得、`fuguErrors=0`、`companionGateVerified=true`）。
5. **2-Bot ライブテスト 2 回連続**: `live-test.ps1 -Scenario b245c-life` を予約キュー経由で 2 回実行（各回 `pass=true`、エラー 0、DB 検証）。
6. **独立 Visual QA**: 取得スクリーンショットを画像入力対応モデル（例 `gemini-4-neon`）で目視監査（`P0=0 / P1=0`、非ネオン石造り v2・5 タブ・HUD・VFX・同意バー・既存 UI 非退行）。
7. サーバー・クライアント停止、バックアップ完全復元・マニフェスト一致・起動停止予行、利用権解放。
8. 証跡文書（`docs/audits/2026-12-16-B-245c-...md`）作成、パトロール結果・テスト結果・実機証跡を記録。コミット・`main` 統合はユーザー指示後。

## 6. ユーザー承認欄（2026-12-16 記入済み）

- [x] P1-11 検証環境排他（`slot-3` 使用、全体バックアップ・復元、検証用 JAR/fixture 一時配置、実クライアント 2 回＋2-Bot 2 回＋Visual QA）を承認する。
- [x] `distribution/**` の検証ハーネス追加（`real-client-test.ps1` の対応表、`live-test/scenarios/b245c-life.mjs`）と、稼働中レーンとの並行所有を承認する。
- [x] `fugu-companion-fabric/src/clientBot/**` にテスト専用シナリオ（`b245c-life-ui` / `b245c-life-peer`）を追加することを承認する。

**承認者**: ユーザー（本会話での選択回答「承認して実機検証へ（おすすめ）」）　**承認日時**: 2026-12-16 JST
