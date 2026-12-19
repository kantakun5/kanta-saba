# B-260 実装後 独立パトロール④ 再確認（D2: 検証シナリオ・証跡・完了条件・境界）

- 実施日: 2026-12-19
- 担当: `opencode-go/subq-savant-1.4-free#max`（異種モデル枠 / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d759c2821ffend97Q6ZeQReSfT`
- 対象: 修正コミット `4d68dbda`（親 `3630cff8`）の差分 `git diff 3630cff8..4d68dbda`、前回記録 `2026-12-19-B-260-impl-patrol-D-audit-evidence.md`、L4 修正報告、`test-and-jar-summary`、計画書 §3.8/§5、設計メモ §2.7、関連 `LibraryStore`/`FuguJukeboxPlugin`/`JukeboxCommand` 設定保存経路
- 判定: **VERDICT: FAIL**（P0=0 / **P1=1** / P2=2 / P3=7）

## 重大度別指摘表

### P1（修正必須）

| 場所 | 内容 | 修正案 |
|---|---|---|
| `distribution/live-test/scenarios/b165-jukebox-sync.mjs:2191-2195`（OFF 後）, `:2217-2221`（ON 後） | **settings.json の直接確認が永続化フラッシュと競合し、機能が正常でもライブテストがほぼ確実に落ちる。** `/jb headbang off` の `updateSettings` はメモリ更新のみで dirty 登録し（`LibraryStore.java:583-590`）、ディスク書き込みは非同期の 100 tick（5秒）周期タスク（`FuguJukeboxPlugin.java:271-274`）。チャット応答直後（~0.1-0.3秒後）の読み取りは旧値 `true`（シード既定、`jukebox-v2-seed.mjs:513`）のままの公算が大で `offSetting !== false` で誤って throw。ON 後も同様（旧値 `false`）。 | ファイルが期待値になるまで最大 6〜7 秒ポーリング（例 200ms 間隔）してから判定。または機能ゲートは `/jb headbang status`（メモリ値）で行い、settings.json は遅延永続化の証跡として待機後に記録する。 |

### P2（改善推奨）

| 場所 | 内容 | 修正案 |
|---|---|---|
| `JukeboxV2BotScenario.java:224`（spider 3×3）, `:1728-1743`, `:1600-1644`, `:1673-1675` | クモを 3×3 セルへ移したことで `stationary=true` の前提が崩れた。1×1 では可動域が実質 0 だったが、3×3 では当たり判定上も中心から最大 ~1.1m 動ける。`maxDispOnCalm > 0.5`・`bodyDriftOnCalm > 5°`・settle の yaw ±10° はクモの徘徊で実機時に誤 FAIL する公算が大きい。 | クモは walking 個体と同じ相対判定（Pos・bodyDrift）に分離するか、`stationary` を維持するならセル内可動を許容する値へ再調整し根拠を report に残す。 |
| `JukeboxV2BotScenario.java:1761-1766` | 歩行個体（オオカミ/村人）にも yaw 振幅・分散の `ON > OFF` ゲートが残る。AI 歩行の yaw が OFF 区間で大きいと flake する。L4 報告の「復帰判定は pitch のみ（yaw は生値記録）」は settle には当てはまるが、この yaw ゲートは残存しており記述と完全一致しない。 | 歩行個体は yaw ゲートを相対比較のまま許容するか、生値記録のみにする。報告文言を実態に合わせる。 |

### P3（軽微）

| 場所 | 内容 | 修正案 |
|---|---|---|
| `b165-jukebox-sync.mjs:2192`, `:2218` | `readBot1HeadbangSetting` が `null`（未読・不在・壊れ）を返すとゲートを素通り（note のみ）。 | 最終実行記録に「null は検証不成立」と明記するか、ON 復帰側だけでも再試行。 |
| `jukebox-v2-seed.mjs:604-609`, `:654-661`, `:727` | 除外時は `audioHash3` が空バッファの hash のため、過去 run の t3 メディア行が media-index に残る（tracks 行は消えるので実害小）。 | 必要なら `cut04Included=false` 時に CUT04 既知ハッシュ行も除去。 |
| テスト証跡の対象 | 573 PASS・BOT_HITS=0 は親 `3630cff8` 時点の証跡。修正 `4d68dbda` は `compileClientBotJava` のみ（`node --check` は報告にあるがログ未保存）。 | 最終コミットでも同一コマンドを再実行しログを `docs/audits/` に更新（指揮官対応）。 |
| `2026-12-19-B-260-implementation-L4-fix-report.md:30` | 「変更は担当3ファイルのみ／docs 未接触」は `4d68dbda` の実差分（docs 追加）と不一致。 | 報告の記述を実差分に合わせる（指揮官が注記）。 |
| 検証記録 | 時刻クエリ失敗時フォールバック（`time set day`/`true`）の明記（前回 P3）は未対応。 | 実クライアント実行記録に追記（指揮官）。 |
| 実行時の `-TimeoutSec` | `real-client-test.ps1:38` は jukebox-v2 既定 300s で `HARD_TIMEOUT_MS=360s` より先に切れる。実行記録への `-TimeoutSec 420` 明記は未実施。 | 実クライアント実行時に必ず `-TimeoutSec 420` を指定して記録。 |
| `JukeboxV2BotScenario.java:806` | 拡張した床 stone（x10007-10008 / z9992-9993 等）は cleanup で復元されない（従来床も同様。検証スロット限定）。 | 検証スロットの一時領域として許容。必要なら cleanup に fill air を追加。 |
| `FUGU_SEED_EXCLUDE_CUT04` | jukebox-v2 に設定すると CUT04 が必ず成立しない。既定 include は安全だが運用ミス余地あり。 | 検証記録に「jukebox-v2 以外でのみ使用」と明記。 |

## 前回指摘の解消状況

### P1（前回）: **解消**
- 成功条件は召喚後実測 UUID の `|Δseed| >= 0.5` ＋全個体存在＋CUT04 再生中。`pigUuidOk` は `pigUuidNbtApplied` として証跡のみに降格（:849-868）。
- 再召喚条件に `|Δseed| < 0.5` を含み、15 tick 周期・欠落個体を片方ずつ・中間域なら pig_a、極端域なら pig_b を kill→再召喚（:883-910）。
- 上限回数なし＋候補リスト末尾クランプでも再召喚継続、360 tick でタイムアウト FAIL（欠落・NBT 適用・試行回数・実測 seed・再生状態を明示, :911-918）。「回復不能」解消。
- 候補 seed を SplitMix64 で独立検算: A 側最大 0.033164、B 側最小 0.974082、全 cross 最小差 0.940918（>=0.5）。自己照合は全 A/B 候補の境界と cross 最小差を検査（:1200-1243）。欠陥検知能力あり。
- 残る限界: UUID NBT が効かない場合は確率的収束（タイムアウトで FAIL 終了、停止性確保）。許容範囲。

### P2 の状況
- findCut04Mob type フィルタ: 対応済（type 一致＋寸法連動半径、クモ ~1.13m で取りこぼしなし）。
- クモ 3×3 セル: 対応済だが**新規 P2 発生**（stationary ゲートと矛盾）。
- 歩行個体の相対ゲート＋ON_CALM2: 一部対応（pitch 相対化・ON_CALM2 ゲート・settle yaw 除外は実装。yaw 振幅/分散ゲートは残存）。
- settings.json 直接確認: 実装されたが**新規 P1**（タイミング競合）。
- ハーネス未カバー項目明記: 対応済（コメント＋`ctx.note` :1949-1952, :1980-1982）。
- seed フラグ化: 一部対応（`FUGU_SEED_EXCLUDE_CUT04=1` で一貫除外、既定従来どおり）。4/5 シナリオ回帰は未実施（指揮官予定）。
- BOT_HITS=0 記録: 対応済（`test-and-jar-summary`）。

### P3 の状況
- 未使用 `CUT04_CAMERA_X`: 解消（参照なし）。
- gradle ログ件数: 解消扱い（`test-and-jar-summary` に 573）。
- L2/L3 報告最終状態: 緩和（summary に説明）。
- 時刻フォールバック記録・`-TimeoutSec` 実行記録: 未対応（指揮官）。

## 確認した整合点（要約）
- `hash01` 式・固定ベクタ独立照合一致。成功判定は実測 UUID ベースで NBT 適用可否から独立。`pigUuidNbtApplied`・`pigAttemptA/B` を report に記録し JSON 構文維持。
- レイアウト: クモ 3×3 中心 (10006,9994)、オオカミ (10007,9998)、床 x9996..10008 / z9992..10003。壁・屋根重なりは同一材質で整合。ジュークボックス (10000,9997)・プレイヤー観測点 (9999.5,150,9996.5) と干渉なし。
- 既存 14 カット・`EXPECTED_SHOTS=14` 不変、cleanup は `halfSize` 対応で二重実行も冪等。
- seed 除外時: 音声/.viz/メディア行/tracks 行を一貫除外、`print-json` 2 トラック維持、cleanup 整合。
- 境界: `8c95c460..HEAD` の変更は計画 §4.4 範囲＋`docs/audits/` のみ。STATUS/NEXT-CONTEXT・本番・pins.json・real-client-test.ps1・FrameCaptureRecorder・FuguClientBotMod 非変更。作業ツリー clean。
- 実機・ライブ・実クライアント・Animated WebP・4シナリオ回帰は未実施明記、計画書 §5 未チェック。検証済み主張なし。

## 確認範囲・未確認点
- 確認: `git diff 3630cff8..4d68dbda` 対象3ファイル全差分、前回 D 記録、L4 修正報告、`test-and-jar-summary`、l4fix gradle ログ、計画書 §3.8/§5、設計メモ §2.7、`LibraryStore`/`FuguJukeboxPlugin`/`JukeboxCommand` の設定保存経路、`real-client-test.ps1` timeout 行、ブランチ境界。
- 未確認（実行禁止）: 実機挙動、settings.json フラッシュ実時間、クモ 3×3 セル内の実際の移動量、`node --check`/`compileClientBotJava` 再実行、4/5 シナリオ回帰、Animated WebP、ライブ・実クライアント実行。
