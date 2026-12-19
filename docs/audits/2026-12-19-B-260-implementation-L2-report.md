# B-260 実装レーン L2 報告（サービス統合）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / サブエージェント）
- セッションID: `ses_d75c09414ffe68xKG4PaO5J2Ic`
- 状態: 本体実装完了・`compileJava` 成功（`:fugu-jukebox:test` は L3 旧コンストラクタ欠落のコンパイルエラー19件で停止）

## 変更ファイル（3件）
1. `fugu-jukebox/src/main/java/dev/fugu/jukebox/service/MobHeadbangService.java`（全面改訂）
2. `fugu-jukebox/src/main/java/dev/fugu/jukebox/FuguJukeboxPlugin.java`（最小2箇所のみ：`onDisable` の `close()` 呼出、`reloadJukeboxConfig` 代入直後の `reloadConfig` 呼出）
3. 新規 `fugu-jukebox/src/test/java/dev/fugu/jukebox/service/MobHeadbangServiceTest.java`（17テスト）

## 実装の要点（計画書 §3.5・§4.5）
- **コンストラクタ互換**: 既存 2/3 引数版維持、`ExecutorService`＋`LongSupplier`（単調 ms）注入版と4引数版を新設。内部 Executor は遅延初期化の単一 daemon スレッド。注入 Executor は Service 所有、`close()` で `shutdownNow`。
- **非同期 viz ミラー**: `ConcurrentHashMap<String, VizEntry>`＋挿入順キューで上限 **32件**（古い順削除、単一スレッド Executor が唯一の書き手）。成功時は非同期側で `prepareBeatTimes` を1回実行し同一参照を保持、失敗時は retry `now+30,000ms`（上限512件・期限切れ遅延掃除＋最古期限から切り捨て）。`inFlight` は完了時に必ず解除。空 hash（VANILLA_DISC）は投入なし。メインスレッドはミラーのみ参照しミス即フォールバック（ファイル I/O なし）。
- **時計ドメイン統一**: retry 期限・ホップ経過は注入 `LongSupplier`（既定 `System.nanoTime()/1_000_000L`）。`tickMainThread(nowMs)` の壁時計は `currentPositionMs`（セッション位置）専用。
- **BeatView 算出・キャッシュ**: eligible セッションごとにミラーヒットなら `fromViz(viz, sortedBeatTimes, posMs, 110, hypeThreshold)`、ミスなら `fallback(posMs)` を無状態再計算（毎 tick クローン/ソートなし）。`lastBeatBySession(sessionId, audioHash, startedAtServerMs, BeatView)` をメイン tick で更新し、対象外キーを毎 tick 削除。`latestBeatForSession` 公開（`BeatView` または null）。VANILLA_DISC もフォールバックをキャッシュ。
- **20Hz 再確認**: セッション優先順は `activeSessions` スナップショット順（`LinkedHashMap` 化）。5Hz スキャンはヒントとして `selectForTick(..., options, enabledGroups)`（options/enabledGroups は毎 tick 現行 config から導出）。適用直前に (i) 生存 (ii) セッション現在 eligible (iii) `mob.getWorld()==sessionWorld` かつ半径内 (iv) 新鮮な `toCandidate` で `isEligible/isGroupEnabled` 再評価を純関数 `passesRevalidation` に切り出し検証。落ちた候補はフィルタのみ（繰り上げ・付け替えなし）。
- **向き**: 基準は毎 tick 体 yaw `mob.getLocation().getYaw()`、`targetYaw = normalizeYaw(bodyYaw + pose.yawOffsetDeg())`（純関数化）。体 yaw 非有限時は `computeTargetYaw` が NaN を返し `eye.getYaw()` 方向へ pitch のみ適用。`lookAt` ターゲットは既存式と同型（水平3.0/pitch3.0、`60f,45f` 維持）、事前ゲートなし。
- **小ホップ**: `shouldHop(group, beat, elapsed) && canSafeMicroHop(...)`、速度 0.18・`fallDistance`/AI フラグ非変更。`lastHopMsByMob` は単調 ms・上限 **4096件**（古い順除去）・200tick 毎に10秒超過除去・空セッション時周期クリア。エントリ無しは経過∞（`Long.MAX_VALUE`）で初回ホップ可とし、ホップ時に記録。制御元切替でも UUID キーで引継ぎ、catch-up なし。
- **ライフサイクル**: `close()`（closed フラグで投入抑止＋フォールバック維持、`shutdownNow`、冪等）、`reloadConfig`（volatile 差替え）。派生値は毎 tick 現行 config から導出。
- **既存維持**: 20Hz シグネチャ・paused/チャンク除外・`toCandidate` 不変・上限（24m/32/64/256）・pitch ±40° clamp 不変。

## 実行コマンドと結果
- `.\gradlew.bat :fugu-jukebox:compileJava --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL**（既存の非推奨 API ノートのみ。L2 本体＋L3 コマンドの `latestBeatForSession` 契約は解決済み）。
- `.\gradlew.bat :fugu-jukebox:test --rerun-tasks --no-daemon` → **BUILD FAILED（compileTestJava エラー19件）**。全19件とも同一原因「`JukeboxConfig` に適切なコンストラクタが見つかりません」。対象は既存テスト＋L3 新規テストのみ。`MobHeadbangServiceTest.java` にはエラーなし（テスト実行には未到達）。

## 【要対応】L3 起因のブロッカー（L2 範囲外・未修正）
L3 が旧長形式コンストラクタ（`allowInsecureRemoteHttp` 付き・末尾 `hologramEnabled` 終了）を新マスタ（B-260 5引数追加）へ置換し削除した。計画書 §3.4「既存2コンストラクタは新マスタへ委譲」を満たすには旧長形式を委譲コンストラクタとして復活させる必要がある。失敗19件:
`JukeboxFallbackGuiReadOnlyTest:128`、`JukeboxConfigMobHeadbangTest:221`、`ExternalMetadataResolverTest:381`、`IngestAndQuotaHardeningTest:33,232`、`JukeboxChannelHandlerToastTest:111`、`ProtocolAndWireCompatibilityTest:150,163,176,189,200,212`、`BackpackDeathIgnoreCancelledTest:298`、`BackpackEventSafetyTest:369`、`JukeboxMapSnapshotServiceTest:40`、`PlaybackManagerModRosterTest:72`、`PlaybackManagerSyncListenTest:78`、`PlaybackManagerWireAndAuthTest:66`、`WorldHologramVisibilityTest:200`
- 推奨修正（L3 担当）: 旧長形式シグネチャの委譲コンストラクタを新マスタへ `true,true,0.62,90,null` で委譲する形で再追加。その後 `:fugu-jukebox:test --rerun-tasks --no-daemon` を再実行。

## 判断に迷った点（計画書に明示なし）
- `normalizeYaw` の範囲は **(-180, 180]** を採用（`-180` は `180` へ丸め）。
- `computeTargetYaw` の非有限時は NaN センチネルを返し、呼出側で `eye.getYaw()` へフォールバック。
- 再確認 (iv) は5Hz キャッシュ候補ではなく適用時に `toCandidate` で新鮮評価。
- 再確認 (ii) のセッション eligible は tick 冒頭の eligible 構築＋適用時のワールド再取得で判定（チャンク判定は同 tick 冒頭分）。
- retry 再試行は `now >= retryAfter` で許可。

## 残課題
- L3 ブロッカー解消後の `:fugu-jukebox:test` 全 PASS 確認（L2 テストは未実行のため「検証済み」としない）。
- `tickMainThread` の Bukkit 依存経路（スキャン/適用）は純関数抽出分＋空セッション分のみ単体検証。実機の体 yaw ドリフト・頭部挙動は CUT04（実機検証）で確認前提。
