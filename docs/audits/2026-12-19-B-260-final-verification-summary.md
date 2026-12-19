# B-260 最終検証サマリ（2026-12-19）

- 作業ツリー: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b260-jukebox-mob-headbang`（branch `feat/b260-jukebox-mob-headbang`）
- 対象 HEAD: 本記録コミット時点（最新コードコミットは b165 Step7 ペン修正 `4b32f41b`、ClientBot 最終修正は spider Pos ゲート `62a90809`、Jukebox プラグイン最終コードは改訂6 yaw 振幅 0 フォールバック `fe7be47f` 系＋一時診断ログ revert `651e7e0c` 系）
- プラグイン JAR SHA-256: `8F37035694FABE66571BFE54BE8F293D513D8D92C080B0C86948689037C29917`
- 検証スロット隔離（改訂8 ほか）: 実行時のみ `plugins/FuguJukebox/config.yml mode: standalone`（元 SHA slot-2 `989BD8F4…` / slot-3 `98BE1186…`）、`plugins/FuguMobBridge/config.yml enabled: false`（元 SHA slot-2 `A0B251FA…` / slot-3 `DE856F85…`）へ一時変更し、各実行後に SHA-256 一致復元。slot-3 一時配備 JAR は元 `FD645869…` へ復元済み。slot-2 JAR は検証配備の `8F370356…` のまま（検証スロットのみ）。本番・本番データ・`pins.json`・`secrets/`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・他モジュールは非接触。

## 1. 単体テスト・ビルド・成果物
- `:fugu-jukebox:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon`: **BUILD SUCCESSFUL**（exit 0、47s）。結果: `fugu-jukebox` 29 ファイル **184 テスト** failures=0/errors=0/skipped=0、`fugu-companion-fabric` 64 ファイル **408 テスト** failures=0/errors=0/skipped=0（計 **592 テスト**）。ログ: `docs/audits/2026-12-19-B-260-gradle-test-final.log`。
- FuguCompanion JAR `FuguCompanion-0.1.6-S9.jar`（SHA `8FBE5EB8…`、639 エントリ）: `jar tf | Select-String clientBot` → **BOT_HITS=0**。
- `node --check distribution/scripts/jukebox-v2-seed.mjs` → exit 0、`node --check distribution/live-test/scenarios/b165-jukebox-sync.mjs` → exit 0。
- 独立パトロール: 初期 4 観点シリーズ（A〜D / A2〜D2 など）＋修正ごとの個別パトロール（F2〜F5AF）。最終修正シリーズ: F5Y（yaw フォールバック）PASS、F5Z（狼 Owner/ゲート再設計）PASS、F5AA（波村人ペア）FAIL(P0=1)→F5AB PASS、F5AC（隔離）PASS、F5AD（床穴）PASS、F5AE（spider Pos）PASS、F5AF（b165 ブタペン）PASS。最終 3 観点パトロール（A: コード・テスト・計画整合、B: 実機証跡・数値再計算、C: 保護ルール・差分範囲）は全員 **PASS（P0=0/P1=0）**。記録: `docs/audits/2026-12-19-B-260-final-patrol-A-code-tests.md`・`...final-patrol-B-evidence.md`・`...final-patrol-C-safety-scope.md`。

## 2. 実クライアント `jukebox-v2` 2 回連続 PASS
- attempt13（slot-2, `res-ce8612687819`, 15:15:57〜15:17:40）・attempt14（slot-2, `res-7102675056ea`, 15:17:51〜15:19:32）: 両方 `reportPass=True` / **steps 15/15 PASS**（CUT01〜CUT14＋cleanup）/ `screenshots=14` / `fuguErrors=0` / `tabRosterCountObserved=2` / `hostDetected/sync3d/sync2d/vanillaDisc/fallbackGui=true` / EXIT 0。
- CUT04: 全ゲート PASS（attempt13 / attempt14）— `waveBestLagCalmTicks=-2`（corr 0.5214 / 0.5453）、`waveBestLagHypeTicks=0`（corr 0.5586 / 0.5982）、`waveExpectedDelayCalmMs=-88.1678`、`waveSeedA=0.0138`/`waveSeedB=0.9934`、`waveUuidNbtApplied=true`、`pigUuidNbtApplied=true`、`settleCalm/Hype=true`、`hash01SelfTest=PASS`（waveA/waveB 含む）、`originalMobSpawning=true`、`mobSpawningDisabledDuringCut04=true`、`yawOffsetApplied=false`。全対象個体 OFF pitch 0.0、ON_CALM 15.9〜38.0°、ON_HYPE 37.3〜63.3°、除外 2 体 0.0、health 変化 0、spider cellOffset 0.0〜0.8（<=2.0）。
- 証跡: `docs/audits/2026-12-19-B-260-evidence-shots/attempt13|attempt14/`（14 PNG・`cut04-pertick.csv/json`・`report.json`・`summary.json`・実行ログ・`headbang-status.txt`・`effective-config-mob-headbang.txt`・`frames-timing-fugubot1.tsv`）、`animated/`（`cut04-ON_CALM.webp` 45f / `OFF_CALM` 45f / `ON_HYPE` 46f / `OFF_HYPE` 46f、960×638、libwebp_anim、ffprobe 確認）、生フレーム `frames-run1/3/4` は作業ツリー保管（容量のため git 未追加）。詳細 `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt13-14-pass.md`。
- 追加で attempt15-mspt（slot-2, `res-56393e197e4f`, 16:10:17〜16:12:01）も `reportPass=True` / 15/15 / 14 shots / fuguErrors=0 で PASS（計測用）。
- 経緯: attempt4（隔離・settle）→ attempt5（狼 Owner・wave 村人ペア・yaw 0）→ attempt6（初の CUT04〜11 PASS、CUT12 FAIL）→ attempt7〜10 で原因究明（crazy 自然敵・CUT04 床穴によるホスト落下死 respawn）→ 修正（改訂8〜10）→ attempt11 初全 PASS → attempt12 spider Pos 相対ゲートのみフレーク → 修正（改訂10）→ attempt13/14 2 回連続 PASS。

## 3. 共有シード回帰 4 シナリオ（`FUGU_SEED_EXCLUDE_CUT04=1`）
- `jukebox-menu` PASS（steps 6, shots 5）、`jukebox-hud-customizer` PASS（steps 8, shots 7）、`jukebox-sub-import` PASS（steps 9, shots 5）、`jukebox-discover` PASS（steps 7, shots 6）。各実行で properties/ops SHA 一致・cleanup 正常・config 復元一致。詳細 `docs/audits/2026-12-19-B-260-regression-4scenarios.md`（初回 menu はテストビルドとの並行競合によるクラッシュのため単独再実行で PASS）。

## 4. 2-Bot ライブ `b165-jukebox-sync` 2 回連続 PASS（現行 JAR）
- runC（slot-3, `res-fa80bcb2c0fd`, 15:51:59〜15:58:57）・runD（slot-3, `res-1cdae24a10db`, 15:59:07〜16:06:05）: 両方 `pass=true` / steps **11/11 PASS** / `fuguOrViaErrorCount=0` / duration ~396s / EXIT 0、properties/ops/Via SHA 復元一致。
- Step7（JSON detail は 500 字で截断されるため冒頭部引用＋全体は `pass=true` 11/11 で全ゲート通過）: `pigA=[-1.2..33.7]`（runC）/`[0.0..33.7]`（runD）、`fallMax=0`、`yDisp=0.000`、`health=10->10`、`offDown=0`、`resume+unknown-arg ok`、`status ok`、NoAI ライフサイクル全 PASS（ON frozen/OFF released/re-ON frozen/unnamed unchanged/pig unchanged）、`invulnerable villager untouched`。以降の wolf/名前付き村人/猫ゲートはシナリオ上 throw が無く Step7 自体が PASS したことによる（detail 末尾は截断）。
- 修正経緯: runA PASS（修正前）、runB は AI ブタがジュークボックスへ自動ジャンプし `pig Y displacement=1.000` で FAIL → Step7 ブタを 1×1 ガラスペン隔離（`4b32f41b`、F5AF PASS）→ runC/runD 2 回連続 PASS。詳細 `docs/audits/2026-12-19-B-260-live-b165-rev6-runC-runD-pass.md`、証跡 `distribution/spikes/evidence/live-test/20261219-155202-slot-3-p46364-b165-jukebox-sync.json`・`20261219-155910-slot-3-p44540-b165-jukebox-sync.json`。

## 5. tick 処理時間計測（`/mspt`・`/tps`）
- b165 runC/runD（2 BOT・1 セッション・近傍モブ 5 体＝ブタ/無敵村人/立ちテイム狼/名前付き村人/座り猫）: 5s avg 中央値 **3.5 / 3.1 ms**、p95 4.8 / 5.9 ms、最大 11.5 / 13.3 ms、TPS 1m 中央値 20.0（両 BOT オンライン範囲: runC 15:52:20〜15:58:51、runD 15:59:28〜16:05:59、各 79 サンプル）。runA/runB 参考値も保存。
- jukebox-v2 attempt15（2 アクティブセッション・CUT04 9 モブ＋2 BOT）: 5s avg 中央値 **5.0 ms**、p95 8.6 ms、TPS 20.0（両 BOT オンライン範囲 16:11:14〜16:11:54、9 サンプル。TSV 全体は 16:10:33〜16:11:54）。
- 詳細 `docs/audits/2026-12-19-B-260-live-mspt-summary.md`、TSV `docs/audits/2026-12-19-B-260-live-mspt-*.tsv`。

## 6. 残存課題・注記（非ブロッキング）
- 改訂6: 通常個体の適用 yaw 振幅は 0（pitch のみ）。`MobHeadbangChoreography` の yaw ±18° 計算・テストは保持。本番での yaw 揺らぎ適用は別承認。
- F5AE P2 2 件: `cellGateNote` 等に「non-confined は OFF 相対 Pos」の旧文言が残存（実装・判定は絶対セルオフセット）。`maxCellOffset` ゲートは個体特定半径と同値で超過分岐は実質サンプル不足ゲートによる fail-closed。
- F5AF P3: b165 ペン設置 fill の応答検査なし（失敗時は Y ゲート/cleanup が後始末）。
- F5V P2: host-headbang-ack 書込み失敗・終了競合のフェイルセーフ余地。
- 既存からの残存課題（計画書 §3.5 / §3.4 関連・非ブロッキング）: (1) 名前付き村人・行商人の凍結中にチャンクアンロード/クラッシュが起きると NoAI が NBT に残留し得る（検証スロット・本番で発生し得る暫定許容。PDC マーカー＋ロード時復帰は次スライス候補）。(2) 既存 10Hz 経路の同期 `loadVizFile` は非ゴールとして残置（headbang 経路のメインスレッドは非同期ミラー参照でファイル I/O なし。既存経路の最適化は別課題）。
- 証跡の `effective-config-mob-headbang.txt` は実行前の**原本 config.yml** からの mob-headbang 関連キー抽出（`mode: "gateway"` 表記）。実行時は検証のため一時的に `standalone` へ変更し終了後に SHA-256 一致復元しており、mob-headbang 関連値（閾値 0.62・spread 90ms・半径 24.0・上限 32/64・全グループ ON）は実行時有効値。
- 同時再生セッション >2 の高負荷試験は別途未実施（2 セッション＋9 モブ条件まで計測）。
- 未追跡の生フレーム `docs/audits/2026-12-19-B-260-evidence-shots/frames-run{1,3,4}` は容量（各 200MB 超）のため git 管理外（ローカル保管）。
- 責任者による最終独立レビュー・CLOSED 判断・本番配備は別途（本検証は非本番検証スロットのみ）。
