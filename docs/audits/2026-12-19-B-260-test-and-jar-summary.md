# B-260 指揮官 テスト実行・JAR 検査・検証前注記 要約（2026-12-19 最終）

- 実施: 指揮官（worktree `C:\Users\12100f\.local\share\opencode\worktree\779a04\b260-jukebox-mob-headbang`、branch `feat/b260-jukebox-mob-headbang`）
- 実装: `3630cff8`（L1〜L4 実装）→ `4d68dbda`（パトロール④ 1回目修正）→ 最終修正（パトロール④ D2 対応: `b165-jukebox-sync.mjs` / `JukeboxV2BotScenario.java`）

## 最終テスト実行（L4 D2 修正後、コミット対象の最終状態）
- コマンド:
  ```
  $env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
  .\gradlew.bat :fugu-jukebox:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon
  ```
- 実行ログ: `docs/audits/2026-12-19-B-260-gradle-test-final.log`（`BUILD SUCCESSFUL in 49s`）
- テスト結果（JUnit XML 集計、`%LOCALAPPDATA%\Temp\fugu-build\b260-jukebox-mob-headban-98ef3498`）:
  - `fugu-jukebox`: **tests=165 / failures=0 / errors=0 / skipped=0**
  - `fugu-companion-fabric`: **tests=408 / failures=0 / errors=0 / skipped=0**
  - 合計 **573 テスト全 PASS**、`:fugu-companion-fabric:compileClientBotJava` 成功
- `node --check`: `b165-jukebox-sync.mjs` exit 0、`jukebox-v2-seed.mjs` exit 0

## JAR 検査（BOT_HITS=0・最終）
- 対象 JAR: `%LOCALAPPDATA%\Temp\fugu-build\b260-jukebox-mob-headban-98ef3498\fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar`（16,963,917 bytes、2026-12-19 03:38:57、`:fugu-companion-fabric:jar --rerun-tasks --no-daemon` で再生成）
- 検査コマンド: `& (Join-Path $env:JAVA_HOME 'bin\jar.exe') tf <JAR> | Select-String -SimpleMatch 'clientBot'`
- 結果: **BOT_HITS=0**（clientBot 由来エントリ 0 件）

## 実機検証前の注記（ドキュメント側 TODO の解消）
- **`-TimeoutSec`**: `real-client-test.ps1 -Scenario jukebox-v2` は既定 300 秒だが `HARD_TIMEOUT_MS=360,000ms` のため、実行時は必ず **`-TimeoutSec 420`** を明示して記録する。
- **時刻復元フォールバック**: CUT04 の元 daytime/daylightCycle のチャット取得に失敗した場合、終了時は `time set day` / `doDaylightCycle true` にフォールバックし、report に元値 -1/true が残る（検証記録に明記する）。
- **`FUGU_SEED_EXCLUDE_CUT04=1`**: CUT04 トラックを seed から除外するスイッチ。`jukebox-v2` に設定すると CUT04 が不成立になるため、**`jukebox-v2` 以外の 4 シナリオ回帰でのみ使用**する（既定は含む）。
- **ハーネス未カバー項目**: 重複セッション・冷キャッシュ/欠損・通常取引とペット行動の対照は、Step 7 では可能な範囲のみ実施し、単体テスト・CUT04 で担保した旨を検証記録に明記する（取引 GUI 実操作は必須にしない）。
- **実装途中記録の扱い**: L1/L2/L3 の各実装報告にある「コンパイル停止・テスト未実行」は実装途中の記録であり、最終状態は本要約の 573 PASS・BOT_HITS=0。
- **L4 修正報告の docs 記述**: L4 修正報告（`implementation-L4-fix-report.md`）の「docs 未接触」は担当3ファイルについての記述。コミット `4d68dbda` に含まれる docs 追加は指揮官が行った。

## 未実施（実機検証で実施・別記録）
- 実機 2-Bot ライブ `b165-jukebox-sync` 2回連続、実クライアント `jukebox-v2` 2回連続、共有シード影響の 4 シナリオ回帰、Animated WebP 生成、多数セッション時の tick 計測。これらは未検証であり、完了報告時まで「未検証」と明記する。
