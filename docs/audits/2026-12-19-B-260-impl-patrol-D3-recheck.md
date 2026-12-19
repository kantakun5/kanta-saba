# B-260 実装後 独立パトロール④ 再確認2回目（D3: 検証シナリオ・証跡・完了条件・境界）

- 実施日: 2026-12-19
- 担当: `opencode-go/subq-savant-1.4-free#max`（異種モデル枠 / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d758bcb3effe0nbTOMkdSnCZ3Y`
- 対象: `git diff 4d68dbda..d82f6608`（HEAD `d82f6608`、親 `4d68dbda`、作業ツリー clean）、D2 記録、L4 fix2 報告、最終テストログ、`test-and-jar-summary`、計画書 §3.8/§4.4/§5、設計メモ §2.7、`LibraryStore`/`FuguJukeboxPlugin`/`JukeboxCommand` 設定保存経路、`real-client-test.ps1:38`
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=0 / P3=7）

## 重大度別指摘表

P0: なし ／ P1: なし ／ P2: なし

| 場所 | 内容 | 修正案 |
|---|---|---|
| `JukeboxV2BotScenario.java:1151-1152` | 拡張床の復元が B-260 追加分のうち x9996..10002 / z10003 / y149 の 7 ブロックを残す（build は z9992..10003、cleanup は x10003..10008 全 z と x9996..10002 の z9992..9993 のみ）。検証スロット限定で実害なし | `fill 9996 149 10003 10002 149 10003 minecraft:air` を追加（元アリーナ床 z9994..10002 は不可侵のまま） |
| `docs/audits/2026-12-19-B-260-implementation-L4-fix2-report.md:27` | 「ポーリング実測回数はライブ実行時の note で確認できる」とあるが、実装の note は最終値のみ（試行回数・経過時間は未記録） | note に試行回数/経過 ms を含めるか、報告文言を「最終値のみ記録」に修正 |
| `b165-jukebox-sync.mjs:2061-2077` | ポーリングは wall-clock 7 秒固定。flush は tick 基準 5 秒のため、サーバーが約 14 TPS 未満に低下すると正常でも期限切れ FAIL になり得る | 余裕を見て ~10 秒へ延長、または実測待ち時間を note に残し実行記録で確認可能にする |
| `b165-jukebox-sync.mjs:1963-1978` | ステップ開始時の既定 ON 確認は settings.json 不在/壊れ時に note のみで素通り（前回 P3 の null 素通りは off/on 側だけ解消） | 既定 ON 確認も読めない場合は「不成立」として記録するか、後段の pitch ゲートで担保と明記 |
| `JukeboxV2BotScenario.java:1800-1812` | クモは絶対 `maxDispOnHype` ゲートを失い、Hype の相対 Pos ゲートもない（Calm のみ相対）。生値は report に残る | 必要なら Hype も OFF_HYPE 相対で追加。現状は許容 |
| `docs/audits/2026-12-19-B-260-test-and-jar-summary.md:17` | `node --check` は exit 0 の主張のみでログ未保存（前回 P3 の残り） | 出力を `docs/audits/` に保存 |
| `jukebox-v2-seed.mjs:604-609` 等 | seed 除外時の過去 t3 メディア行残存（前回 P3・未対応） | 実害小・開発用のみ。許容（fix2 報告に明記済み） |

## 前回指摘の解消状況

### P1（前回1件）: **解消**
- `waitForHeadbangSetting(expected, label)` 追加（`b165-jukebox-sync.mjs:2061-2077`）。200ms×35回＋最終読取≒7秒で、非同期 flush の実周期 100 tick=5秒を1周期＋余裕で被覆。
- 単発読み取りは廃止（:2213, :2236）。期待値は OFF=false / ON=true（`JukeboxCommand.java:443-453` と一致）。
- null（不在/未読/壊れ）は素通しせず「settings persistence unverifiable」で FAIL。値不一致の期限切れも最終値を含めて FAIL（:2068-2076）。
- ポーリング中は他コマンドを発行せず状態を変えない。失敗時も `finally` が ON 復旧（:2286-2298）、最終 cleanup が settings.json バックアップを復元（:981-992）。
- Step 7 上限 240s（:2308）: 追加待ち最悪約14秒。RCON 遅延込み概算でも数十秒〜約70秒で余裕。

### P2（前回2件）: **解消**
1. クモ: `Cut04MobSpec.confined` 新設（:194-200）。クモは `stationary=true`（pitch 絶対維持）＋`confined=false`。settle は yaw 除外し pitch のみ（:1643）、bodyDrift・Pos は OFF 相対（:1785-1812）。絶対ゲート（drift<=5°・disp<=0.5・settle yaw±10°）は 1×1 拘束個体のみ。根拠は report の `cellGateNote`（:1981）と各個体の `stationary/confined` フラグ（:1949-1950）。
2. 歩行個体: yaw 振幅/分散の ON>OFF ゲートは `confined` のみ（:1777-1784）。オオカミ/村人は生値記録のみ。pitch は静止個体=絶対（:1739）、歩行個体=OFF 相対（:1755-1770）を維持。

### P3（前回8件）
- null 素通り: 解消（off/on 側）。既定 ON 確認側は残存（上表）。
- seed 除外時 t3 メディア行: 未対応・許容（実害小、既存注記）。
- 最終コミットのテスト証跡: 対応（`gradle-test-final.log` 保存、49s BUILD SUCCESSFUL）。`node --check` ログのみ未保存。
- L4 報告の docs 記述齟齬: 注記済み（summary:30 が指揮官追加分と説明）。
- 時刻フォールバック明記: 対応（summary:26）。
- `-TimeoutSec 420`: 対応（summary:25。`real-client-test.ps1:38` 既定 300s < `HARD_TIMEOUT_MS=360s` と整合）。
- 拡張床 cleanup: ほぼ対応。7 ブロック残存（上表）。
- `FUGU_SEED_EXCLUDE_CUT04`: 対応（summary:27「jukebox-v2 以外でのみ使用」）。

## 修正による新規バグ・回帰の有無
- `b165-jukebox-sync.mjs`: 変更は Step 7 の2箇所のみ（＋コメント）。Step 7 の流れ・finally・outer cleanup・240s タイムアウト・他 Step は非変更。新規回帰なし。
- `JukeboxV2BotScenario.java`: `confined` 追加によるゲート分岐を全箇所確認。既存14カット・`EXPECTED_SHOTS=14`・`HARD_TIMEOUT_MS=360s` 不変。report JSON は `mobs` 各フィールドと `cellGateNote`（`gateFailures` の後・`framesNote` の前）でカンマ整合し構文有効。`clearCut04Cells` は kill 送信後の実行順で、元アリーナ床（z9994..10002）を壊さず冪等。
- コンパイル: `gradle-test-final.log:77-84` に `compileClientBotJava` と `BUILD SUCCESSFUL in 49s` を確認。`node --check` はログ未保存のため静的構文確認のみ（新規関数は構文上有効）。

## 確認した整合点（要約）
- 最終テストログ（49s・27 tasks）は summary と一致。fugu-jukebox 165 / fugu-companion-fabric 408 は JUnit XML 集計値（指揮官確認）。
- `test-and-jar-summary.md`: 最終テスト・BOT_HITS=0（JAR 16,963,917 bytes）・`-TimeoutSec`・時刻フォールバック・seed 除外運用・ハーネス未カバー担保・未検証明記を含む。
- 未実施（2-Bot ライブ2回連続、実クライアント2回連続、4シナリオ回帰、Animated WebP、tick 計測）は「未検証」と明記、計画書 §5 未チェック。検証済み主張なし。
- 境界: `git diff --name-status 8c95c460..d82f6608` は計画 §4.4 対象＋`docs/audits/`・計画書のみ。STATUS/NEXT-CONTEXT・pins.json・real-client-test.ps1・FrameCaptureRecorder・PlaybackManager・LibraryStore・本番/秘密ファイル変更なし。

## 確認範囲・未確認点
- 確認: `4d68dbda..d82f6608` 全差分（コード2ファイル＋docs）、D2 記録、L4 fix2 報告、最終テストログ、summary、計画書 §3.8/§4.4/§5、設計メモ §2.7、再パトロール総括、`LibraryStore`/`FuguJukeboxPlugin`/`JukeboxCommand` 設定保存経路、`real-client-test.ps1:38`、ブランチ境界。
- 未確認（実行禁止）: 実際のポーリング待ち時間・クモの徘徊量・各ゲートの実機挙動、`node --check`/テストの再実行と件数再集計、BOT_HITS=0 の再検査、ライブ・実クライアント・Animated WebP・4シナリオ回帰。
- 判定根拠: 静的レビューで P0/P1=0。残存は P3 のみで実機検証前の受入を妨げない。
