# B-260 実装レーン L4 報告（検証シナリオ）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / サブエージェント）
- セッションID: `ses_d75c50408ffdMvMFtRLiu4Xi0X`
- 状態: 実装完了（実機・ライブ・実クライアント実行は未実施）

## 変更ファイル（L4 担当3ファイルのみ）
- `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/JukeboxV2BotScenario.java`（CUT04 強化）
- `distribution/live-test/scenarios/b165-jukebox-sync.mjs`（Step 7 拡張）
- `distribution/scripts/jukebox-v2-seed.mjs`（CUT04 専用トラック追加）

本番・`pins.json`・`secrets/`・`STATUS.md`/`NEXT-CONTEXT.md`・`FrameCaptureRecorder.java`・`FuguClientBotMod.java`・`real-client-test.ps1` は未接触。実機実行なし。

## CUT04 実装要点
- 既存 14 カット構造・report/スクショ検証・`finally` クリーンアップ・タイムアウト処理は維持。45 tick フォールスルー PASS は廃止。
- `hash01` 厳密式（SplitMix64）を複製し、固定 UUID ベクタ（`new UUID(0,1187)`→0.0002778…、`new UUID(0,18)`→0.9991968…、RFC4122 例→0.6349204129498641、zero/null→0.0、許容 1e-12）で開始時自己照合（失敗時即 FAIL）。ブタ 2 体は上記 UUID を NBT 指定で召喚（`|Δseed|≈0.9989 >= 0.5(案)`）、クライアント側で UUID・seed 差を検証し不一致時は再召喚（最大3回→FAIL）。
- TRACK1 の `.viz` は overall 0.361–0.771 で hype 連続成立 0ms / calm 0ms（seed 生成式複製で実測）。そのため計画書 §3.8 方針どおり CUT04 専用トラック `trk_v2cut04` を seed に追加（calm `[0,20000)` overall≈0.162 / hype `[20000,44000)` overall≈0.863 / 以降通常）。区間は安定区間の中央（calm 中心 10000ms、hype 安定 `[21350,45250]` 内の中心 33750ms）を採用。seek 開始値は `FUGU_CUT04_CALM_START_MS`（既定 5500）/ `FUGU_CUT04_HYPE_START_MS`（既定 32250）/ `FUGU_CUT04_TRACK_ID` の環境変数で上書き可能。SEEK は `JukeboxNetworking.sendControl(instanceId,"SEEK",pos)`。
- アリーナ: 屋根付きガラス隔離セル×8（種別ごと独立、攻撃届かない配置）、ブタ 2 体は 2 ブロック離隔。`time set midnight`＋`doDaylightCycle false` の前に元値をチャットから取得し、終了時（および失敗時クリーンアップ）に復元。`Invulnerable`/`NoAI` 不使用、全個体 `PersistenceRequired:1b`。
- 召喚個体: ブタ2（QUAD）・ゾンビ（HUMANOID）・クモ（ARTHROPOD）・立ちテイム済みオオカミ（Owner・`Sitting:0b`）・名前付き村人（CustomName）・座りテイム済み猫（除外）・保護タグ個体（`Tags:["trader",…]` のみ）。
- 観測: `BASELINE_OFF`(20tick) → `ON_CALM`(60) → `OFF_CALM`(60) → `ON_CALM2`(60) → SEEK hype `ON_HYPE`(60) → `OFF_HYPE`(60)。per-tick の `xRot/yHeadRot/yBodyRot/Pos/Health` と区間 epoch ms を `cut04-pertick.csv/.json` として report と同じ run ディレクトリへ保存。`04-mob-headbang-world.png` は hype ON 中に撮影。`HARD_TIMEOUT_MS` は 210,000→**360,000ms**（300秒超のため検証実行時に `-TimeoutSec` 明示が必要な旨をコメントに明記）。`EXPECTED_SHOTS=14` は不変。`/jb headbang status` 出力を取得し位相ずれ幅を解析（環境変数→既定 90ms の出典を report に記録）。
- 合否基準（案・数値）: 振幅＝区間内局所ピーク−直前の谷の差の中央値（補間なし20Hz）。ON_CALM/ON_HYPE pitch 振幅 >=4°、OFF_CALM/OFF_HYPE <=1°、ON yaw 振幅・分散 > OFF。ブタ波は解析期待値 `|Δseed|×spread`（calm）と hype 時 ×0.35（上限31.5ms相当）を併記し、pitch 系列の相互相関（lag ±6 tick）で判定（calm は符号一致＋相関>0.2、hype はサブ tick のため符号のみゲート・lag0許容）。体 yaw 正味ドリフト <=5°、停止後 40 tick 以内に安静ベースライン ±10° 復帰、対象外個体は ON でも pitch 振幅 <4°、Health は区間開始前基準 ±0.1、静止個体の水平 `Pos` 変位 <=0.5。report.json の `metrics.cut04` に全指標・ゲート結果・status 出力・区間 epoch・フレーム突合用注記を記録（失敗時も部分指標出力）。

## Step 7 拡張要点（`b165-jukebox-sync.mjs`）
- 合否を `maxPigFall > 0.01` から「最大 fall_distance <=0.25（案）」「Y 変位 <=0.25（案）」「Health 不変（±0.1 案）」へ変更。`fallDistance` 非変更の根拠（プラグインは `setVelocity(velY=0.18)` のみで書き換えなし）を note に記録し、通常ゲームの落下値を 0 と断言しない。
- 既定 ON は「Step 開始時点の BOT1 `settings.json` の `mobHeadbangEnabled=true`」＋「無コマンドでブタが pitch 振れ」の対照で検証。`/jb headbang off` で停止（pitch range <=2）→ `on` で再開、`status` 出力確認（「モブヘドバン: ON」行）、未知引数 `bogus` で使い方表示＋設定不変（pitch 継続）、無敵村人除外は従来どおり。
- 立ちテイム済みオオカミ・名前付き村人・座り猫を summon して Phase A で観測（可能ならゲート、できなければ CUT04/単体担保として note 明記。取引 GUI 操作は必須にしない）。失敗時も `finally` で headbang ON 復旧（best-effort）＋全タグ個体 kill、outer cleanup にも新タグ追加。Step タイムアウト 60s→240s。

## シード（`jukebox-v2-seed.mjs`）
- TRACK1/TRACK2 の `.viz` 生成・曲情報・アルバムは不変。CUT04 トラックの音声＋probe `.viz`、媒体インデックス行、両ボットの tracks.ndjson 行追加のみ（カバーは cover1 流用、アルバム非追加）。`buildStandaloneConfigYaml` に B-260 新キー（allow-tamed-pets/allow-named-villagers/hype-threshold/phase-spread/groups 全 true）を追加。`print-json` は従来どおり 2 トラック（既存単体テスト `assertEquals(2, tracks.size())` を壊さないため）の旨コメント。seed 状態ファイルに `audioHash3` と区間定数を追加（cleanup 復元対象）。

## 確認結果（実行済み）
- `node --check b165-jukebox-sync.mjs` / `jukebox-v2-seed.mjs`: 両方 exit 0。
- `:fugu-companion-fabric:compileClientBotJava`: **BUILD SUCCESSFUL**。
- `:fugu-companion-fabric:test --tests "*JukeboxSyncListenClientTest*"`: **BUILD SUCCESSFUL**（print-json 2 トラック互換確認）。
- probe `.viz` 実測: calm 安定 `[0,19950]`、hype 安定 `[21350,45250]`、全観測窓（5500–14500 / 32250–38250）で calm/hype 成立。
- `hash01` 複製式は L1 実装（`MobHeadbangChoreography.java:120-129`）と完全一致、RFC4122 ベクタ期待値は L1 テストと一致。status 第5項目「位相ずれ幅: 90ms」文言とも解析一致。

## 未実施・残課題
- 実機・ライブ・実クライアント実行は未実施（指揮官の予約キュー実行待ち）。Animated WebP 化は `timing.tsv` と区間 epoch の突合手順として report に注記のみで生成は未実施。
- 共有シードに CUT04 トラック行が増えるため、他4シナリオ（`jukebox-menu`/`jukebox-hud-customizer`/`jukebox-sub-import`/`jukebox-discover`）の回帰確認が必要（指揮官の最終判断事項）。
- `BOT_HITS=0` の JAR エントリ検査は未実施（指揮官側で確認）。

## 判断に迷った点（指揮官・パトロール確認事項）
1. 体 yaw ドリフトの相対化: 歩行する狼・村人は「ON ドリフト − OFF ドリフト <=5°」の相対ゲート（生値も report に併記）、静止個体は絶対 <=5°。字面どおり絶対ゲートへ戻す場合は1箇所変更で可能。
2. hype 時波ゲートの緩和: 期待遅延がサブ tick（<=31.5ms）のため符号のみゲート、lag/相関は証跡に記録。
3. 時刻復元: チャット応答で元の daytime/daylightCycle を取得、失敗時は `day`/`true` へフォールバック（report に元の値 -1/true が残る）。
4. クライアント側個体識別: 26.2 マッピングに `Entity.getTags()` が無くコンパイル不可だったため、隔離セル中心への近接で同定（サーバー側タグは kill 用に維持）。`yBodyRot` は public フィールド参照に変更。
5. `EXPECTED_SHOTS` は CUT04 が1ショットのままのため 14 で不変（更新対象は timeout のみ）。
