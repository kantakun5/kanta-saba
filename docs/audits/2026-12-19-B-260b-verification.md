# B-260b 検証記録（2026-12-19）— 凍結村人・行商人の NoAI 残留復帰

- **対象**: `docs/batches/B-260b-FROZEN-VILLAGER-NOAI-RECOVERY.md`
- **作業ブランチ**: `feat/b260b-frozen-villager-noai-recovery`（親 main `e2aa4ec8`、最新 main `a6d7721d` を `873084da` で取り込み・コンフリクト解消済み）
- **対象実装**: `MobHeadbangService`（PDC マーカー `fugujukebox:headbang_frozen_noai` BYTE 1／凍結・解放・復帰）、`FrozenVillagerRecoveryListener`（`EntitiesLoadEvent` / `EntitiesUnloadEvent`）、`FuguJukeboxPlugin`（リスナー登録＋有効化時走査）
- **最終ビルド JAR**（main 取り込み後）: `FuguJukebox-0.1.0-JUKEBOX.jar`、1,075,444 B、SHA-256 `4F703E4FB03BF27D17399120D2CC9893C1C080057D25AB8F27CDAE6B3AC3A6EB`
  - 参考: main 取り込み前のブランチ単体 JAR は 1,069,442 B / `599F0A98D39DC676571A09814B95383CD1E80F1B12259B864DA13E0D18B1264F`
- **main 取り込み時のコンフリクト**: `FuguJukeboxPlugin.java` の 2 箇所（`registerEvents` 群と QoL SPI 関連メソッド）。B-260b のリスナー登録・有効化時走査と main（B-243a）の `registerEvents(this, this)`・QoL SPI 登録／`onPluginEnable` を両方保持して解消。B-260b 本体（`MobHeadbangService` 等）は main 側変更なし。
- **保護対象**: 本番・本番データ・`pins.json`・Gateway/playit・`secrets/`・人 OP 名・他レーン成果物・`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は未接触。config キー・確定数値・演出・Companion 契約は不変。

## 1. 単体テスト・ビルド

- 実行（main 取り込み後・最終）: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-jukebox:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon`
- 結果: **33 suites / 222 tests PASS（failures=0 / errors=0 / skipped=0）**、BUILD SUCCESSFUL in 44s、`compileClientBotJava` PASS。main 取り込み前のブランチ単体でも **30 suites / 210 tests PASS**（`8146a6ff`）。
- 実行ログ: `docs/audits/2026-12-19-B-260b-gradle-test.log`（最終 merged main 版）、JUnit スイート別集計: `docs/audits/2026-12-19-B-260b-junit-summary.txt`。
- 追加テスト概要: 凍結時マーカー付与、マーカー書込み失敗で未凍結、`setAI(false)` 失敗時ロールバック、再凍結・管理中マーカー欠落補完、通常解放／empty tick／`reloadConfig` OFF／`close()` で AI 復帰＋マーカー削除、削除失敗・`setAI(true)` 失敗時の記録維持と再試行、参照不能／無効個体のマーカー残置、ロード／アンロード復帰（マーカーなし不触・失敗時維持・複数個体継続・stale 記録除去）、PDC get/remove 例外分岐、キー注入コンストラクタ、`MobHeadbangFilter` での eligible 維持、リスナー委譲（計 9 件はパトロール A P2 反映 `8146a6ff`）。

## 2. 2-Bot ライブ `b260b-frozen-villager-recovery` 2 回連続 PASS（最終 JAR）

- 検証スロット: `slot-3`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-3`）、`verify-server,gui-client` をリース `lease-edc5a1f2629a` で保持中に実施し終了後解放。
- ステージング: スロット既存 `plugins/FuguJukebox.jar`（SHA-256 `95472068…`）・`plugins/FuguJukebox/config.yml`（`98BE1186…`）・`plugins/FuguMobBridge/config.yml`（`DE856F85…`）をバイトバックアップし、最終 JAR `4F703E4F…` を配備。
- 実行コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Scenario b260b-frozen-villager-recovery -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-3 -Owner ses_d76648e23ffeNobX5enamhEjoy -NoCoord`
- **runC**: `20261219-194426-custom-p51112`、`pass=true` / steps **6/6 PASS** / `fuguOrViaErrorCount=0` / EXIT 0。証跡: `docs/audits/2026-12-19-B-260b-evidence/live/runC-evidence.json`・`runC.log`。
- **runD**: `20261219-194530-custom-p38516`、`pass=true` / steps **6/6 PASS** / `fuguOrViaErrorCount=0` / EXIT 0。証跡: `docs/audits/2026-12-19-B-260b-evidence/live/runD-evidence.json`・`runD.log`。
- ゲート内容（両 run 共通）:
  - マーカー付き＋`NoAI:1b` 名前付き村人を遠方セル `(35200,200,36200)` に召喚し、召喚直後に NoAI=1b・マーカーあり・UUID を実測確認。
  - 両 BOT を約 700m 遠方 `(35900,200,36900)` へ退避し、セレクタが空になるまで待ってチャンクアンロードを実証。BOT1 を戻して**同一 UUID**で再ロードし、NoAI タグ消滅（AI ON）＋マーカー `fugujukebox:headbang_frozen_noai` 消滅を確認。
  - ネガティブ対照: マーカーなし＋`NoAI:1b` の名前付き村人（別セル `(35232,200,36200)`）は同じアンロード/リロード後も `NoAI:1b` 維持・マーカーなし（プレイヤー設定 NoAI 不触）。
  - サイクル 2: 別個体を再召喚し、同じ復帰ゲートを再確認。
  - Step6: `fuguOrViaErrorCount=0`（`newErrorCount=1` は既知の `[FuguProposalBridge] FuguProposalBridge is using the DEVELOPMENT shared secret` ERROR 行で `fuguOrVia=false`・`notable=false`。WebGL スクリーンショットの `SHOT WARN` はこれとは別行で、いずれも Fugu/Via エラー 0）。
- 証跡の注記（runC/D ログ）: `doMobSpawning` の照会コマンドが Paper 26.2 で `Incorrect argument` となり、シナリオは gamerule を変更せず継続（`changed=false`）。ハーネス制約により、サーバー再起動・プラグイン有効化時走査・`EntitiesLoadEvent` 単独・stale 記録除去はライブ未実施（単体テストで担保、§6 残存課題）。
- 参考（main 取り込み前のブランチ JAR `599F0A98…` でも `slot-2` で同シナリオ runA/runB 2 回連続 PASS、実クライアント `jukebox-v2` 2 回連続 PASS を確認済み）。

## 3. 実クライアント `jukebox-v2` 回帰 2 回連続 PASS（最終 JAR）

- 実行環境: 上記と同一 `slot-3` リース内。実行時のみ `plugins/FuguJukebox/config.yml` を `mode: "standalone"`、`plugins/FuguMobBridge/config.yml` を `enabled: false` へ一時変更（バイトバックアップから終了後復元）。
- 実行コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\real-client-test.ps1 -Scenario jukebox-v2 -TimeoutSec 420 -Owner ses_d76648e23ffeNobX5enamhEjoy -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-3 -NoCoord`
- **attempt1**: `20261219-194639-slot-3-p34608-jukebox-v2` — `pass=True` / `timedOut=False` / `reportPass=True` / `report status=PASS` / steps 15 / screenshots **14** / `serverFuguErrorCount=0` / `serverErrorCount=0` / `restoreOk=true`（properties・ops・config SHA 一致）。CUT04: `yawOffsetApplied=False`、`waveBestLagCalmTicks=-2`、`waveBestLagHypeTicks=0`、`waveUuidNbtApplied=True`、`pigUuidNbtApplied=True`、`mobSpawningDisabledDuringCut04=True`、`originalMobSpawning=True`。
- **attempt2**: `20261219-194826-slot-3-p21648-jukebox-v2` — `pass=True` / `timedOut=False` / `reportPass=True` / `report status=PASS` / steps 15 / screenshots **14** / `serverFuguErrorCount=0` / `serverErrorCount=0` / `restoreOk=true`。CUT04: `yawOffsetApplied=False`、`waveBestLagCalmTicks=-2`、`waveBestLagHypeTicks=0`、`waveUuidNbtApplied=True`、`pigUuidNbtApplied=True`、`mobSpawningDisabledDuringCut04=True`、`originalMobSpawning=True`。
- 証跡: `docs/audits/2026-12-19-B-260b-evidence/real-client/attempt1|attempt2/`（`report.json`・`summary.json`・`cut04-pertick.csv/json`・`client.stdout.log`・`host-client.stdout.log`・`paper.stdout.log`・14 PNG・`run.log`）。

## 4. スロット復元・証跡

- **slot-3**（最終検証）をバイトバックアップから復元し SHA-256 一致を確認: `plugins/FuguJukebox.jar` = `95472068813F61CD2FBE4374D3BD40AC616F3DA2EE8A6206F9A72B2EA2D89384`、`plugins/FuguJukebox/config.yml` = `98BE1186577F3F17A3F445582D39E5188DB886DA1A14FAE0D5613B2C176DEEB7`、`plugins/FuguMobBridge/config.yml` = `DE856F851CF8DFA9729F87904366D7627728781B86C7C7FDD6B2625DFE6C8251`。リース `lease-edc5a1f2629a` は解放済み（slot-3 / gui-client とも FREE）。
- **slot-2**（main 取り込み前の参考 run）もバイトバックアップから復元し SHA-256 一致を確認: JAR `FD645869F5A6BEBA45884BDCCAC7C32136943FDF76A94C567EE42DE55B123383`、Jukebox config `989BD8F42C4FF07D9A1B2146B7252EDAF99D64154EB7C0472D3E2C69356D5F80`、MobBridge config `A0B251FABB767EA70F23019FCC3F787056D20FEBAE883E62A1D73EADB66EBCF8`、リース `lease-459b79c0e5aa` 解放済み。
- `slot-1` は未接触。
- 証跡ディレクトリ: `docs/audits/2026-12-19-B-260b-evidence/`（live・real-client・run.log を含む）ほか `docs/audits/2026-12-19-B-260b-gradle-test.log`・`2026-12-19-B-260b-junit-summary.txt`。
- 証跡ログの秘匿処理: Paper 起動時の既存 Duplicate-in-database 警告行に含まれていた人名・UUID は、コミットした証跡コピー（`real-client/attempt1|2/paper.stdout.log`）で `<redacted-player>` / `<redacted-uuid>` にマスク済み（テスト・コードでの人 OP 名使用はなし）。

## 5. 独立パトロール（Read-Only・新規セッション 4 体）

- **A（コード・単体テスト・例外安全・仕様整合 / Ember）**: `VERDICT: PASS`（P0=0 / P1=0、P2=4 テスト網羅、P3=5 備考）。P2 指摘は 9 テスト追加（`8146a6ff`）で反映。
- **B（ライブシナリオ・計画・ハーネス整合 / Ember）**: `VERDICT: PASS`（P0=0 / P1=0、P2=3、P3=6）。P2-1（実証範囲の表現）・P2-2（ステージング手順）は計画書 §4 と本記録へ反映。P2-3（cleanup の成否検証）は残存課題へ明記。
- **C（保護ルール・差分範囲・計画先行 / Ember）**: `VERDICT: PASS`（P0=0 / P1=0 / P2=0、P3=4）。差分は許可範囲内、保護ファイル・確定数値・config 不変、秘密・人 OP 名混入なし。
- **D（敵対的エッジケース・回帰リスク / SubQ）**: `VERDICT: PASS`（P0=0 / P1=0、P2=2、P3=7）。Paper 26.2 実 JAR のバイトコードで `EntitiesUnloadEvent` 発火→エンティティ保存の順序（通常セーブはイベント非発火）を確認。P2 は (1) アンロード復帰後〜非同期保存間の再凍結レース（次回ロード復帰で自己修復）、(2) 復帰一度失敗時の再試行ギャップ（次回ロード/再起動で再試行）で、残存課題へ明記。
- 主な指摘の詳細は `docs/audits/2026-12-19-B-260b-patrol-summary.md` を参照。

## 6. 残存課題・注記（非ブロッキング）

- **ライブ実証範囲**: 新規ライブシナリオは Unload+Load 合算経路のみ実証（`EntitiesUnloadEvent` 単独／`EntitiesLoadEvent` 単独の切り分けはハーネス制約で不可）。サーバー再起動後の有効化時走査、クラッシュ残留マーカー復帰、stale 記録除去は単体テストで担保し、ライブ未実施と明記する。
- **b165 回帰**: 既存 `b165-jukebox-sync` の新 JAR での再実行は未実施。通常凍結・解放経路を含む実クライアント `jukebox-v2` 2 回連続 PASS で代替。
- **シナリオ cleanup**: シナリオの kill / forceload 解除応答確認と、`doMobSpawning` 照会の Paper 26.2 構文差異（`Incorrect argument`、gamerule は未変更のまま）は残存（シナリオ変更は検証済み版と差分になるため今回は未修正）。
- **パトロール B P3**: スクリーンショットは非ゲート（WebGL 警告で空画像、数値証跡が主）、`MAIN` セルがチャンク境界を跨ぐ、cleanup の準備前失敗時挙動、ワンダリングトレーダーはライブ未検証（単体は村人・行商人両方）等。
- **パトロール C P3**: 計画書チェックリスト・件数証跡の追記タイミング（本記録で反映済み）、レーン登録モジュールに `fugu-companion-fabric` を含むが差分は 0（ClientBot コンパイル確認のみ）。
- **パトロール A P3**: `removeFrozenNoAiMarker` の残留 BYTE 1 以外は実害なし、`recoverMarkedEntities` の `isValid()` ガードなし、有効化時走査は `Bukkit` 静的依存で単体テスト対象外、等。
- **パトロール D P2/P3**:
  - P2-1: `EntitiesUnloadEvent` で復帰した直後、非同期のエンティティ保存完了までに対象モブが再凍結されると NoAI＋マーカーが保存され得る（Paper の実装順序に依存する低確率レース。次回ロード時の復帰処理で自己修復されるが、「アンロードで必ず残留ゼロ」は厳密保証ではない）。最終保険はロード時／有効化時復帰とする。
  - P2-2: 復帰処理が PDC 読み取り例外等で一度失敗した個体（管理記録なし）は、その個体がロードされたままの間は次回チャンクロード／再起動まで再試行されない。低頻度な保証ギャップとして記録。
  - P3: テスト用 Fake PDC の `get` が欠落時に null ではなく型デフォルト値を返す差異、有効化時走査の単体テストなし、PDC namespace 定数とプラグイン名由来キーの二重管理、Paper 更新時のイベント順序再確認、プレイヤーが後から付けた NoAI をマーカー残留個体で上書きし得る仕様上の受容、有効化時全ロード個体走査の性能・リスナー常駐、等。
- 未追跡の B-260 生フレーム `docs/audits/2026-12-19-B-260-evidence-shots/frames-run{1,3,4}/` は今回も未コミット（対象外）。
