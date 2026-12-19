# B-260 実装後 独立パトロール③（サービス統合・性能・既存回帰）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d75b704d7ffe6lEAQe4XolfEIS`
- 対象: 実装コミット `3630cff8` のうち `MobHeadbangService.java`, `FuguJukeboxPlugin.java`（差分2行）, `MobHeadbangServiceTest.java`、接点API、計画書 §2・§3.1・§3.2・§3.5・§3.8・§4.5、設計メモ §2.6
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=1 / P3=5）

## 重大度別指摘表

P0: なし ／ P1: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2-1 | `MobHeadbangService.java:363-364, 424-429` | 再スキャン判定が `cachedSelectedBySession.keySet()`（選定結果があったセッションのみ）と eligible キー集合の比較のため、選定結果ゼロの eligible セッションが1つでもあると毎 tick キー不一致となり、`getNearbyEntities` スキャンが 5Hz ヒントではなく 20Hz で実行され続ける。計画書 §3.5「5Hz スキャンはヒント」と部分的に乖離。旧コードから同一ロジックを踏襲した既存挙動であり新規導入の回帰ではないが、B-260 で tick を全面的に書き換えながら §3.5 を再掲したため注記する（結果があるセッションのみの場合は 5Hz で動作する）。正しさ・上限には影響せず性能側のみ | スキャン時点の eligible キースナップショットを別フィールドに保持し、再スキャン判定はそちらと比較する。§5 の tick 計測証跡で定量化してから直すのが順序として妥当 |
| P3-1 | `MobHeadbangService.java:462-464` | `withinRadius` が false（別ワールド・半径外）でも無条件に `toCandidate`（PDC キー走査・乗客・タグ取得）を生成してから `passesRevalidation` で落としている。20Hz・上限64体で毎 tick 最大64回の無駄なスナップショット生成 | (i)〜(iii) を先に短絡判定し、通過した場合のみ `toCandidate` を生成するよう順序を変える（純関数シグネチャは維持可） |
| P3-2 | `MobHeadbangService.java:131-162, 188-195` | `close()` と遅延 Executor 生成の競合防御がない（メインスレッド契約外でのみ発生）。`shutdownNow` で破棄された投入済みタスクは `finally` が実行されず `vizInFlight` エントリが残る（close 後のサービスは破棄される前提のため実害小） | `vizExecutor()` の同期ブロック内で `closed` 再確認し closed なら生成物を即 shutdown／`close()` 時に `vizInFlight` をクリア |
| P3-3 | `MobHeadbangService.java:209-213` | `loadAndCacheViz` が `RuntimeException` のみ捕捉。`Error` 系は `finally` で inFlight 解除されるが retry 記録が残らず再投入され得る（`loadVizFile` は IOException を内部で empty 化するため発生確率低） | 失敗記録の捕捉を `Throwable` に広げる（スレッドを殺さない範囲で） |
| P3-4 | `MobHeadbangService.java:442-446` | 再確認 (ii) の `sessionEligibleNow` は適用時点ではワールド再取得のみで、paused／所有者設定／チャンクは tick 冒頭の eligible 構築結果に依存する。同一メインスレッド tick 内は同期で原子的のため実質等価だが、コードから前提が読み取りにくい | コメントに「同一 tick 内のメインスレッド実行により適用時点再判定と等価」旨を追記 |
| P3-5 | `MobHeadbangServiceTest.java` 全体 | テストギャップ: retry 上限512件の trim、遅延内部 Executor 生成後の `close()` の shutdown、reload 後の tick 実効値（threshold/cap）を通しで見る検証がない。コード精読では正しく、§3.8 のサービス統合テスト項目は純関数レベルで満たしている | 余力があれば trim テスト等を追加（受入可否に影響しない） |

## 確認した整合点（要点）
- **コンストラクタ・ライフサイクル**: 既存2引数（95-97）・3引数（99-101）委譲維持、既存9テストファイル16箇所は2引数版で残存（grep 16件確認）。4/5引数の注入版（103-116）、内部 Executor は遅延初期化の単一 daemon スレッド（141-162、`synchronized` 二重チェック、`"fugu-headbang-viz"`）。`close()` は CAS 冪等・closed フラグ投入抑止・Service 所有で `shutdownNow`（131-139）。`config` は `volatile`（75）、`reloadConfig` は参照差替え（119-121）。`FuguJukeboxPlugin` の差分は `onDisable` の `close()`（304）と `reloadJukeboxConfig` 代入直後の `reloadConfig`（317）の2行のみ。
- **非同期 viz 取得**: `vizMirror` は `VizEntry(VizFile, sortedBeatTimes)` の `ConcurrentHashMap`、上限32件・挿入順キューで古い順削除（216-228、本番書き手は単一スレッド Executor のみ）。`vizInFlight` は完了時 `finally` で必ず解除（211-213）、投入時拒否・retry ブロック時も解除（183, 191）。`vizRetryAfterMs` は30,000ms・上限512件・期限切れ遅延掃除＋最古期限切り捨て（230-255）。空 `audioHash` は非同期投入しない（170、テストで0回検証）。メインスレッドはミラー参照のみでミス即フォールバックしファイル I/O・クローン・ソートなし。`prepareBeatTimes` はサービス内203行の1箇所のみ。`LibraryStore.vizCache` は `synchronizedMap` で既存10Hz 経路と並行しても安全側。`PlaybackManager`/`LibraryStore`/`PlaybackSession` は非変更。
- **時計ドメイン**: retry 期限・ホップ経過は注入 `LongSupplier` 単調 ms（既定 `System.nanoTime()/1_000_000L`、115）。`tickMainThread` の `nowMs` は `refreshBeatCache` 経由の `currentPositionMs(nowMs)` 専用（287-303）で retry/ホップ判定に混入なし。`PlaybackManager:890` の既存呼出と矛盾なし。`lastHopMsByMob` は単調 ms・上限4096件（古い順除去、582-596）・200tick毎10秒超過除去（315-317）・空セッション時100tick毎クリア（321-323）維持。エントリ無しは経過∞（`Long.MAX_VALUE`）で初回ホップ可（573-579）、UUID キー引継ぎ・catch-up なし。
- **BeatView 算出・キャッシュ**: 毎 tick 無状態再計算、`fromViz(...110, threshold)`／`fallback(posMs)`（273-280）。`lastBeatBySession` は対象外（activeSessions に無い・paused・所有者 OFF・ワールド無し・チャンク未ロード）を tick 毎削除（287-289＋332-350）。`latestBeatForSession` は `BeatView`/null を返しメインスレッド限定（257-267）。VANILLA_DISC はフォールバックがキャッシュされる（テスト170-187）。`JukeboxCommand:490-491` の null 伝搬契約と整合。
- **20Hz 再確認**: `activeSessions` スナップショット順 `LinkedHashMap`（330）。`selectForTick(..., options, enabledGroups)` は毎 tick 現行 config から導出（359-415）。`passesRevalidation` (i)〜(iv)（482-497）。落ちた候補はフィルタのみ、`seenEntities` 重複排除で同一モブ1tick1セッション。`toCandidate` 差分なし。上限数値変更は選定時適用（次回スキャンまで最大4tick遅延、仕様内）。
- **yaw 適用**: 体 yaw 基準、`normalizeYaw(bodyYaw + offset)`（607）、`normalizeYaw` は (-180,180]（-180→180、535-547）。非有限時は NaN センチネル→`eye.getYaw()` 方向へ pitch のみ（608-610）。`lookTarget` は水平3.0/pitch3.0、速度 `60f,45f` 維持（561-570, 614）で旧式と同一（yaw 源のみ変更）。累積なし、事前ゲートなし。
- **ホップ・安全**: `shouldHop && canSafeMicroHop`（616-622）、速度0.18、`fallDistance`/AI フラグ書込みなし（grep 確認）。上限（24m/per-session 32/global 64/scan 256）維持。既存 public API（`tickMainThread` シグネチャ・コンストラクタ2本・`DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK`）維持、削除は private 旧 `BeatSnapshot` 系のみ。
- **テスト**: `MobHeadbangServiceTest` 17 テスト（`@Test` 17件）。ミラー共有参照の `assertSame`、retry 境界（期限1ms前ブロック・ちょうど期限許可）、close 後投入なしを `submissionCount` で検証（298-302）、refresh フォールバック維持、`passesRevalidation` 全ゲート、4096件キャップ、`normalizeYaw` 境界を固定。指揮官ログの BUILD SUCCESSFUL（27 tasks）と整合。

## 実装担当判断メモへの評価
- `normalizeYaw` (-180,180]: 妥当（-180 と 180 は同一角度）。
- 非有限体 yaw 時の NaN センチネル→eye yaw pitch のみ: 妥当（計画書文言どおり）。eye yaw 自体が非有限の場合の扱いは未定義だが実ゲーム上ほぼ発生せず P3 注記相当。
- 適用時の新鮮 `toCandidate` 評価: 妥当（§3.5 (iv)）。P3-1 の短絡化で更に改善可能。
- (ii) を tick 冒頭 eligible＋適用時ワールド再取得で判定: 妥当（同一メインスレッド tick 内は原子）。P3-4 は注記のみ。
- retry 再試行 `>=`: 妥当（「期限を過ぎていれば」との差は1ms境界のみ、テスト固定）。

## 確認範囲・未確認点
- 確認範囲: `MobHeadbangService.java` 全文、`MobHeadbangServiceTest.java` 全文、`FuguJukeboxPlugin.java` 差分2行、計画書 §2・§3.1・§3.2・§3.5・§3.8・§4.5、設計メモ §2.6–2.7、再パトロール総括、L1/L2 実装報告、gradle テストログ。接点API参照確認。Read-Only・ビルド/テスト実行なし。
- 未確認点: (1) Bukkit 依存の tick 非空経路（スキャン→適用→頭部挙動・体 yaw ドリフト）は実機 CUT04 証跡が残る。(2) 多数セッション時の tick 処理時間計測は未実施（P2-1 は実測での裏付けが必要）。(3) テスト PASS 件数（165/408）はログ本文に数値がなく Gradle タスク成功からの傍証（指揮官の XML 集計で確定済み）。(4) `JukeboxConfig`・`JukeboxCommand` 内部詳細と検証シナリオ側は他パトロール担当。
