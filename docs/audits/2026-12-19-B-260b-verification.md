# B-260b 検証記録（2026-12-19）— 凍結村人・行商人の NoAI 残留復帰

- **対象**: `docs/batches/B-260b-FROZEN-VILLAGER-NOAI-RECOVERY.md`
- **作業ブランチ**: `feat/b260b-frozen-villager-noai-recovery`（親 main `e2aa4ec8`）
- **対象実装**: `MobHeadbangService`（PDC マーカー `fugujukebox:headbang_frozen_noai` BYTE 1／凍結・解放・復帰）、`FrozenVillagerRecoveryListener`（`EntitiesLoadEvent` / `EntitiesUnloadEvent`）、`FuguJukeboxPlugin`（リスナー登録＋有効化時走査）
- **ビルド JAR**: `FuguJukebox-0.1.0-JUKEBOX.jar`、1,069,442 B、SHA-256 `599F0A98D39DC676571A09814B95383CD1E80F1B12259B864DA13E0D18B1264F`
- **保護対象**: 本番・本番データ・`pins.json`・Gateway/playit・`secrets/`・人 OP 名・他レーン成果物・`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は未接触。config キー・確定数値・演出・Companion 契約は不変。

## 1. 単体テスト・ビルド

- 実行: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-jukebox:test --rerun-tasks --no-daemon`
- 結果: **30 suites / 210 tests PASS（failures=0 / errors=0 / skipped=0）**、BUILD SUCCESSFUL in 22s。内訳: `MobHeadbangServiceTest` 58 tests、`FrozenVillagerRecoveryListenerTest` 4 tests を含む全 30 スイート。
- 実行ログ: `docs/audits/2026-12-19-B-260b-gradle-test.log`、JUnit スイート別集計: `docs/audits/2026-12-19-B-260b-junit-summary.txt`。
- テスト追加コミット: `8146a6ff`（パトロール A P2 指摘の PDC get/remove 例外、管理中マーカー欠落補完、キー注入経路等 9 テスト追加。本番コード変更なし）。
- 追加テスト概要: 凍結時マーカー付与、マーカー書込み失敗で未凍結、`setAI(false)` 失敗時ロールバック、再凍結・管理中マーカー欠落補完、通常解放／empty tick／`reloadConfig` OFF／`close()` で AI 復帰＋マーカー削除、削除失敗・`setAI(true)` 失敗時の記録維持と再試行、参照不能／無効個体のマーカー残置、ロード／アンロード復帰（マーカーなし不触・失敗時維持・複数個体継続・stale 記録除去）、PDC 例外分岐、キー注入コンストラクタ、`MobHeadbangFilter` での eligible 維持、リスナー委譲。

## 2. 2-Bot ライブ `b260b-frozen-villager-recovery` 2 回連続 PASS

- 検証スロット: `slot-2`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-2`）。merge リソース等は未使用、`verify-server,gui-client` をリース `lease-459b79c0e5aa` で保持中に実施し終了後解放。
- ステージング: スロット既存 `plugins/FuguJukebox.jar`（SHA-256 `FD645869…`）・`plugins/FuguJukebox/config.yml`（`989BD8F4…`）・`plugins/FuguMobBridge/config.yml`（`A0B251FA…`）をバイトバックアップし、B-260b JAR（`599F0A98…`）を配備。
- 実行コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Scenario b260b-frozen-villager-recovery -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-2 -Owner ses_d76648e23ffeNobX5enamhEjoy -NoCoord`
- **runA**: `20261219-191948-custom-p36740`、`pass=true` / steps **6/6 PASS** / `fuguOrViaErrorCount=0` / EXIT 0。証跡: `docs/audits/2026-12-19-B-260b-evidence/live/runA-evidence.json`・`runA.log`。
- **runB**: `20261219-192100-custom-p47720`、`pass=true` / steps **6/6 PASS** / `fuguOrViaErrorCount=0` / EXIT 0。証跡: `docs/audits/2026-12-19-B-260b-evidence/live/runB-evidence.json`・`runB.log`。
- ゲート内容（両 run 共通）:
  - マーカー付き＋`NoAI:1b` 名前付き村人を遠方セル `(35200,200,36200)` に召喚し、召喚直後に NoAI=1b・マーカーあり・UUID を実測確認。
  - 両 BOT を約 700m 遠方 `(35900,200,36900)` へ退避し、セレクタが空になるまで待ってチャンクアンロードを実証。BOT1 を戻して**同一 UUID**で再ロードし、NoAI タグ消滅（AI ON）＋マーカー `fugujukebox:headbang_frozen_noai` 消滅を確認。
  - ネガティブ対照: マーカーなし＋`NoAI:1b` の名前付き村人（別セル `(35232,200,36200)`）は同じアンロード/リロード後も `NoAI:1b` 維持・マーカーなし（プレイヤー設定 NoAI 不触）。
  - サイクル 2: 別個体を再召喚し、同じ復帰ゲートを再確認。
  - Step6: `fuguOrViaErrorCount=0`（`errors=1` は WebGL スクリーンショットのページ警告のみで、Fugu/Via エラー 0）。
- 証跡の注記（runA/B ログ）: `doMobSpawning` の照会コマンドが Paper 26.2 で `Incorrect argument` となり、シナリオは gamerule を変更せず継続（`changed=false`）。ハーネス制約により、サーバー再起動・プラグイン有効化時走査・`EntitiesLoadEvent` 単独・stale 記録除去はライブ未実施（単体テストで担保、§6 残存課題）。

## 3. 実クライアント `jukebox-v2` 回帰 2 回連続 PASS

- 実行環境: 上記と同一 `slot-2` リース内。実行時のみ `plugins/FuguJukebox/config.yml` を `mode: "standalone"`、`plugins/FuguMobBridge/config.yml` を `enabled: false` へ一時変更（バイトバックアップから終了後復元）。
- 実行コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\real-client-test.ps1 -Scenario jukebox-v2 -TimeoutSec 420 -Owner ses_d76648e23ffeNobX5enamhEjoy -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-2 -NoCoord`
- **attempt1**: `20261219-192223-slot-2-p47692-jukebox-v2` — `pass=True` / `timedOut=False` / `reportPass=True` / `report status=PASS` / steps 15 / screenshots **14** / `serverFuguErrorCount=0` / `serverErrorCount=0` / `restoreOk=true`（properties・ops・config SHA 一致）。CUT04: `yawOffsetApplied=False`、`waveBestLagCalmTicks=-3`、`waveBestLagHypeTicks=-1`、`waveUuidNbtApplied=True`、`pigUuidNbtApplied=True`、`mobSpawningDisabledDuringCut04=True`、`originalMobSpawning=True`。
- **attempt2**: `20261219-192414-slot-2-p50620-jukebox-v2` — `pass=True` / `timedOut=False` / `reportPass=True` / `report status=PASS` / steps 15 / screenshots **14** / `serverFuguErrorCount=0` / `serverErrorCount=0` / `restoreOk=true`。CUT04: `yawOffsetApplied=False`、`waveBestLagCalmTicks=-2`、`waveBestLagHypeTicks=0`、`waveUuidNbtApplied=True`、`pigUuidNbtApplied=True`、`mobSpawningDisabledDuringCut04=True`、`originalMobSpawning=True`。
- 証跡: `docs/audits/2026-12-19-B-260b-evidence/real-client/attempt1|attempt2/`（`report.json`・`summary.json`・`cut04-pertick.csv/json`・`client.stdout.log`・`host-client.stdout.log`・`paper.stdout.log`・14 PNG・`run.log`）。

## 4. スロット復元・証跡

- `slot-2` をバイトバックアップから復元し SHA-256 一致を確認: `plugins/FuguJukebox.jar` = `FD645869F5A6BEBA45884BDCCAC7C32136943FDF76A94C567EE42DE55B123383`、`plugins/FuguJukebox/config.yml` = `989BD8F42C4FF07D9A1B2146B7252EDAF99D64154EB7C0472D3E2C69356D5F80`、`plugins/FuguMobBridge/config.yml` = `A0B251FABB767EA70F23019FCC3F787056D20FEBAE883E62A1D73EADB66EBCF8`。
- リース `lease-459b79c0e5aa` は解放済み（slot-2 / gui-client とも FREE を確認）。`slot-3`・`slot-1` は未接触。
- `slot-2` の一部の実行で live-test が `properties`/`ops`/`FuguCore config` の SHA 一致復元を確認済み（ログ記載）。

## 5. 独立パトロール（Read-Only・新規セッション 4 体）

- **A（コード・単体テスト・例外安全・仕様整合 / Ember）**: `VERDICT: PASS`（P0=0 / P1=0、P2=4 テスト網羅、P3=5 備考）。P2 指摘は §1 の追加テストで反映（詳細は §6）。
- **B（ライブシナリオ・計画・ハーネス整合 / Ember）**: `VERDICT: PASS`（P0=0 / P1=0、P2=3、P3=6）。P2-1（実証範囲の表現）・P2-2（ステージング手順）は本計画書 §4 と本記録へ反映。P2-3（cleanup の成否検証）は実行済みシナリオを変更しないため残存課題へ明記。
- **C（保護ルール・差分範囲・計画先行 / Ember）**: `VERDICT: PASS`（P0=0 / P1=0 / P2=0、P3=4）。差分 8 ファイルは許可範囲内、保護ファイル・確定数値・config 不変、秘密・人 OP 名混入なし。
- **D（敵対的エッジケース・回帰リスク / SubQ）**: `VERDICT: PASS`（P0=0 / P1=0、P2=2、P3=7）。Paper 26.2 実 JAR のバイトコードで `EntitiesUnloadEvent` 発火→エンティティ保存の順序（通常セーブはイベント非発火）を確認。P2 は (1) アンロード復帰後〜非同期保存の間に対象モブが再凍結されるレース（次回ロード復帰で自己修復）、(2) 復帰が一度失敗した場合の短期再試行ギャップ（次回ロード/再起動で再試行）で、いずれも残存課題へ明記。

## 6. 残存課題・注記（非ブロッキング）

- **ライブ実証範囲**: 新規ライブシナリオは Unload+Load 合算経路のみ実証（`EntitiesUnloadEvent` 単独／`EntitiesLoadEvent` 単独の切り分けはハーネス制約で不可）。サーバー再起動後の有効化時走査、クラッシュ残留マーカー復帰、stale 記録除去は単体テストで担保し、ライブ未実施と明記する。
- **b165 回帰**: 既存 `b165-jukebox-sync` の新 JAR での再実行は未実施。通常凍結・解放経路を含む実クライアント `jukebox-v2` 2 回連続 PASS で代替。
- **シナリオ cleanup**: シナリオの kill / forceload 解除応答確認と、`doMobSpawning` 照会の Paper 26.2 構文差異（`Incorrect argument`、gamerule は未変更のまま）は残存（シナリオ変更は検証済み版と差分になるため今回は未修正）。
- **パトロール B P3**: スクリーンショットは非ゲート（WebGL 警告で空画像、数値証跡が主）、`MAIN` セルがチャンク境界を跨ぐ、cleanup の準備前失敗時挙動、ワンダリングトレーダーはライブ未検証（単体は村人・行商人両方）等。
- **パトロール C P3**: 計画書チェックリスト・件数証跡の追記タイミング、レーン登録モジュールに `fugu-companion-fabric` を含むが差分は 0（ClientBot コンパイル確認のみ）。
- **パトロール A P3**: `removeFrozenNoAiMarker` の残留 BYTE 1 以外は実害なし、`recoverMarkedEntities` の `isValid()` ガードなし、有効化時走査は `Bukkit` 静的依存で単体テスト対象外、等。
- **パトロール D P2/P3**:
  - P2-1: `EntitiesUnloadEvent` で復帰した直後、非同期のエンティティ保存完了までに対象モブが再凍結されると NoAI＋マーカーが保存され得る（Paper の実装順序に依存する低確率レース。次回ロード時の復帰処理で自己修復されるが、「アンロードで必ず残留ゼロ」は厳密保証ではない）。最終保険はロード時／有効化時復帰とする。
  - P2-2: 復帰処理が PDC 読み取り例外等で一度失敗した個体（管理記録なし）は、その個体がロードされたままの間は次回チャンクロード／再起動まで再試行されない。低頻度な保証ギャップとして記録。
  - P3: テスト用 Fake PDC の `get` が欠落時に null ではなく型デフォルト値を返す差異、有効化時走査の単体テストなし、PDC namespace 定数とプラグイン名由来キーの二重管理、Paper 更新時のイベント順序再確認、プレイヤーが後から付けた NoAI をマーカー残留個体で上書きし得る仕様上の受容、有効化時全ロード個体走査の性能・リスナー常駐、等。
- 未追跡の B-260 生フレーム `docs/audits/2026-12-19-B-260-evidence-shots/frames-run{1,3,4}/` は今回も未コミット（対象外）。
