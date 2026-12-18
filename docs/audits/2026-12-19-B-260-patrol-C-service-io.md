# B-260 実装前 独立パトロール C（サービス統合・I/O・性能・既存回帰）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー）
- セッションID: `ses_d75f8d0fdffeml5T1MhlmVviCv`
- 対象: `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md` / `docs/audits/2026-12-18-B-260-jukebox-mob-headbang-design.md` / `docs/audits/2026-12-18-jukebox-mob-headbang-current-analysis.md`、`fugu-jukebox` 関係コード（`MobHeadbangService`, `PlaybackManager`, `FuguJukeboxPlugin`, `LibraryStore`, `VizFile`, `PlaybackSession`, 既存テストの `new MobHeadbangService` 生成箇所）
- 観点: サービス統合・I/O・性能・既存回帰

## 結果: VERDICT: FAIL（P0 なし・P1=5・P2=5・P3=3）

### P0（着工不可）
なし。禁止モジュール（`fugu-jukebox-core` 等）の変更は不要と確認（下記）。ただし P1 が残るため FAIL。

### P1（着工前に修正すべき欠陥）

| # | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P1-1 | B-260計画書 §3.5／§4.4 L2、現行 `MobHeadbangService.java:56-64,200-224`、`LibraryStore.java:636-655`、`FuguJukeboxPlugin.java:108,299-310`、`PlaybackManager.java:1584,1641` | `.viz` 非同期化の具象方式が未決定。現行サービスは Plugin/Executor を持たず（コンストラクタは config+store のみ）、ライフサイクル（生成・停止・disable 時片付け）の担当ファイルが §4.4 L2 に無い。Bukkit 非同期スケジューラなら Plugin 注入と `FuguJukeboxPlugin` 改修、サービス内 Executor なら `close()` 配線とスレッド生成タイミングがそれぞれ必要で、レーン割当てが変わる。また 20Hz 経路を非同期化しても、同じメインスレッドの 10Hz 経路（`pushVizBundle:1584`、`rebuildRoster:1641`）が `loadVizFile` の同期ロード（未キャッシュ時はファイル読込＋CRC/パース、`LibraryStore.java:644-654`）を残すため、「メインスレッドから I/O を外す」目的が字面ほど達成されない。併走時はメイン側と非同期側の重複ロード（チェック→読込→put が非原子的）も発生する（結果の正しさには影響なし）。 | 着工前に方式を1つに固定すること。(a) 実行主体（Bukkit async／サービス内単一スレッド Executor のどちらか）、(b) 2引数コンストラクタの委譲先と遅延初期化方針、(c) disable 時の停止責任者と対象ファイル（`FuguJukeboxPlugin.java`／`LibraryStore.java` は `fugu-jukebox` 内で変更可能だが §4.4 への追加割当てが必要）、(d) メインスレッド側は「キャッシュヒット時のみ読む」設計とし、そのための peek 相当 API が要るか（サービス側ミラーキャッシュで代替可）、(e) `PlaybackManager` の 10Hz 同期ロードを対象に含めるか、「headbang 経路限定・残存は既存問題」として明記するか。`LibraryStore` 変更はモジュール上は許可範囲内であり、ここは「着工保留」事由ではない。 |
| P1-2 | 計画書 §2（曲反応）・§3.2・§3.5、現行 `PlaybackSession.java:27,192-227,321-323` | 「旧曲/旧世代の遅延結果破棄」「巻き戻し・曲変更で旧解析を持ち越さない」とあるが、世代の定義が無い。`PlaybackSession` に世代番号は無く、`sessionId` は `switchTrack`（キュー送り）でも不変、`seekTo`／一時停止再開も同一セッションのままである。利用可能な既存信号（`sessionId`＋`audioHash()`＋`startedAtServerMs`＋位置の後退検知）のどれで世代を構成するか未定のままでは、遅延完了時の破棄判定と status キャッシュの無効化を実装・テストできない。 | 世代キーを定義すること。推奨は2層分離: (1) `VizFile` の取得結果は audioHash キーで再利用可能（遅延しても陳腐化しない＝破棄不要）、(2) `BeatView`/status キャッシュは `(sessionId, audioHash, startedAtServerMs)` 等のスナップショットと照合し、seek・曲切替・一時停止再開で自動的に不一致になる形にする。あわせて hype を「posMs 基準の過去2秒フレームから毎回無状態に算出」するなら巻き戻し持越し問題は構造的に解消する旨を明記すること（ローリングバッファ方式なら世代必須）。 |
| P1-3 | 計画書 §3.5（冷キャッシュ・破損・未取得時フォールバック）、現行 `LibraryStore.java:636-655` | 失敗時のネガティブキャッシュ／リトライ間隔が未定義。現行 `loadVizFile` は無効ハッシュ・不在・破損いずれも `empty` を返し、キャッシュに失敗を記録しない。非同期化後に「メインはキャッシュのみ読む」だけでは、未取得・破損の曲について毎 tick 非同期タスクを再投入する（20Hz×セッション数）形になり、破損ファイルは毎回 最大約1.4MB の読込＋CRC を繰り返す。現行のメインスレッド毎 tick 同期試行（`MobHeadbangService.java:204`）の置換として不十分。 | ハッシュ単位の試行中／失敗記録とリトライ間隔（例: 初回失敗後は一定時間再試行しない、曲そのものが同一なら再試行しない等）を §3.5 に追加すること。配置はサービス内ミラーキャッシュか `LibraryStore` へのネガティブキャッシュ API 追加かを選択し、レーン割当てに反映すること。 |
| P1-4 | 計画書 §3.1・§3.5、設計メモ §2.6/§3、現行 `MobHeadbangService.java:226-247` | yaw の基準「安定した自然向き」の取得方法が未定義。現行実装は毎 tick `mob.getEyeLocation().getYaw()`（前 tick の `lookAt` で既に動いた頭向き）を基準に目標点を作っており、`lookAt(x,y,z,60f,45f)` は到達可能な18°以内のオフセットを1 tick でほぼ再現する。ここに絶対オフセットを単純加算すると tick ごとに累積し、頭が回り続ける／暴れる。体の向きを基準にするか、初回適用時の頭向きを基準として保持し続けるか、再取得タイミング（AI が自然に振り返った時・セッション切替時・5Hz スキャン時）や「向き不明として抑止」の判定条件が決まっていない。§3.8 の実機対照（頭と体を別観測、確認できなければ有効化しない）はゲートとして正しいが、L2 実装者が基準セマンティクスを選べる状態では着工できない。 | 基準の定義を計画書に固定すること（例: 適用開始時に観測した自然向きをモブ単位で保持し、制御元切替・基準から大きく逸脱したターン検知時に再取得、取得直後でなければ抑止、等）。オフセット計算自体は純関数化し（基準yaw＋オフセット→目標yaw の正規化）、サービス側の状態保持（モブ単位ベースライン表と掃除条件）を §3.5 に明記すること。`lookAt` の速度引数 60f/45f 維持は現行通りでよい。 |
| P1-5 | 計画書 §3.5（5Hz ヒント＋20Hz 直前再確認、同一モブ1セッション・安定優先順）、現行 `MobHeadbangService.java:87-108,116-194` | 再確認の適用方法と優先順の安定性が未定義で、現行コードとも矛盾する。(1) 現行の適用ループ（183-194行）はキャッシュ済み選択に対し生存確認しかしておらず、距離・ワールド・チャンク・除外条件・グループ設定を再確認しない。新要件で「直前再確認後に落ちた枠を、スキャン済み候補から繰り上げる（再選定）のか、次回5Hzスキャンまで欠けたままにする（フィルタのみ）のか」が決まっていない。(2)「安定した優先順」に対し、現行は `eligibleSessions` が `HashMap`（88行）でセッション反復順が保証されず、スキャン予算256と global 64 の先取り順が不定になる。モブ側チャンクのロード確認対象（セッション中心のみかモブ位置か）も未定義。 | §3.5 に再確認セマンティクスを固定すること: 優先順の正本（例: `activeSessions()` スナップショット順）、フィルタのみ／再選定の別、再確認項目の定義（所有者設定・現在再生・同一ワールド・距離・対象チャンクはセッション中心＋モブ位置のどちらを必須とするか・既存除外・グループ）。実装は上限内（適用対象は最大64体）に閉じるため作業量上の問題は小さいが、検証可能性のために必須。 |

### P2（改善推奨）

| # | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2-1 | 計画書 §3.5・§3.7、現行 `PlaybackManager.java:151-155,179-187`、`FuguJukeboxPlugin.java:419` | status 用 API の署名・キー・スレッド規約が未定義。サービスは毎 tick 渡される `activeSessions` スナップショットを保持しておらず、所有者→セッション解決は `PlaybackManager.findByOwner`（先頭一致）が正本である。同一所有者の複数セッション時の選択、BeatView キャッシュのスレッド（書き手はメイン tick、読み手はコマンド実行＝メイン想定だが未明記）、非同期完了ハンドラから直接書く場合の同期方針が決まっていない。 | API は sessionId キーとし、所有者解決はコマンド側（`findByOwner` 前例）に寄せる形を推奨。キャッシュはメイン tick が毎 tick 再構築し、対象外セッションを自動で落とす（停止・一時停止・設定OFF・切替で §3.5 の破棄要件を構造的に満たす）ことを明記。読み書きはメインスレッドに限定する旨を注記すること。 |
| P2-2 | 現行 `FuguJukeboxPlugin.java:312-331`、計画書 §3.4・§3.5 | 設定リロード時に `jukeboxConfig` フィールドだけが差し替わり、`MobHeadbangService` は旧 config 参照のまま（既存4キーでも同じ既存問題）。新規キー（緩和2設定・hype閾値・位相幅・グループ別ON/OFF）をサービスが読む設計だと、リロード後も旧値が効き続ける。 | リロード時にサービスへ新 config を渡す導線（差替え可能な参照／生成し直し）を §4.4 の対象ファイルに含めるか、「再起動まで未適用」を明記すること。 |
| P2-3 | 計画書 §2（走査上限・tick全体作業量を測る）・§5 | 「多数セッション時の tick 全体作業量を測る」とあるが、§5 完了条件に計測手順・合否閾値が無い。現行の作業量はセッション数に概ね比例し、`isBeatNear` の線形走査（次項）と `getNearbyEntities` の戻り全件確保（上限は後段の走査カウントのみ）が既存の支配項である。 | §5 に計測条件（セッション数・モブ密度・tick処理時間の記録方法）を少なくとも証跡として追加すること（数値閾値の確定はユーザー確認事項なので、記録必須・閾値判断は別途、としてよい）。 |
| P2-4 | 設計メモ §2.7（サービス統合テスト「可能な範囲」）、現行 `MobHeadbangService.java:71-109` | `tickMainThread` は `Bukkit.getWorld` 等の静的依存で単体テストしにくく、BeatView キャッシュ・yaw基準保持・世代照合をそのままでは検証できない。`LibraryStore` は final のため差し替えモックも不可（実ストア＋`cacheVizFile` での事前投入は可能）。 | 生成照合・基準保持・再確認フィルタを純関数／小クラスに切り出してテスト可能にすることを計画に含めること。既存9テストファイルの直接生成はコンストラクタ互換維持で回帰しない見込み。 |
| P2-5 | 計画書 §3.1（小ホップ単調時計・制御元変更時の引継ぎ）、現行 `MobHeadbangService.java:51,74-83,249-262`、`PlaybackManager.java:890` | モブ単位 `lastHopMsByMob` で制御元切替後も引継ぎが効く構造は既にある。ただし時刻源は `System.currentTimeMillis()`（壁時計）で、時計後退時は差分負→抑制側に倒れる（安全）一方、空セッション時の一括クリア（74-76行）と10秒経過除去（81-82行）で「引継ぎ」は消える。計画の「単調時計」の意味が未定義。 | 「単調」の定義を、ホップ間隔判定が制御元切替や seek でリセットされないこと、と明記し、壁時計後退時も抑制側に倒れる現行挙動でよいか注記すること。条件本体（接地・頭上passable・\|velY\|<0.05）と速度0.18、`fallDistance`・AIフラグ非変更は現行維持可能。 |

### P3（軽微）

| # | 場所 | 内容 |
|---|---|---|
| P3-1 | 現行 `VizFile.java:135-143,109-115` | `isBeatNear` は beat 全件の線形走査（現行も毎 tick・毎セッション）。新規コードで `beatMs()` 等のクローン返却 API を毎 tick 呼ばないこと（`bandEnergyUnsigned` 直接読みは現行通りでよい）。`isBeatNear` の高速化は `fugu-jukebox-core` 変更になるため今回対象外とし、必要なら別バッチとする旨の但し書き推奨。 |
| P3-2 | 計画書 §2・§3.7 | status の項目6は設定OFF・一時停止時は BeatView 破棄により省略される解釈になること、VANILLA_DISC（audioHash 空→フォールバック BeatView）で表示されること、を明記するとコマンド実装（L3）との齟齬を防げる。 |
| P3-3 | 現行 `MobHeadbangFilter.java:214` | 距離同点時の順序は入力順依存で、同一モブを1セッションに寄せる要件には影響しないが「安定した優先順」をテストで固定するなら UUID 等のタイブレーク要否を決めること。 |

### 確認した整合点

- 既存安全上限・除外は現行コードと一致し計画の不変方針と整合: 半径24m、per-session 32／global 64／scan 256（`MobHeadbangFilter.java:19-23`、スキャン間隔4tick=`MobHeadbangService.java:46,116`）、paused 除外（91行）、チャンク未ロード除外（104行）、deny-by-default 除外一式と `canSafeMicroHop`（接地・頭上passable・|velY|<0.05、`MobHeadbangFilter.java:151-156`）、小ホップ速度0.18・`fallDistance` 非変更（`MobHeadbangService.java:249-262`）。
- `.viz` 読込は `fugu-jukebox-core` 変更なしで非同期化可能: `VizFile` は配列をクローン保持しフレーム読み取りは参照のみでスレッド安全、`LibraryStore.vizCache` は `synchronizedMap` の LRU（32件）で他スレッドからの `loadVizFile` 呼び出し自体は安全。必要な追加変更は `fugu-jukebox` 内（サービス／ストア／プラグイン）に収まり、禁止モジュール変更は不要。§4.4 のレーン割当てにファイルを追加することが条件。
- 既存コンストラクタ互換: 2引数版（`MobHeadbangService.java:56-58`）と3引数版（60-64行）が現行で、`new MobHeadbangService(cfg, store)` 直接生成は指定9ファイル16箇所（`WorldHologramVisibilityTest`、`PlaybackManagerWireAndAuthTest`、`PlaybackManagerSyncListenTest`、`BackpackEventSafetyTest`、`JukeboxChannelHandlerToastTest`、`JukeboxFallbackGuiReadOnlyTest`、`BackpackDeathIgnoreCancelledTest`、`JukeboxMapSnapshotServiceTest`、`PlaybackManagerModRosterTest`）に存在。両シグネチャを委譲で残せば回帰しない。ただしコンストラクタ内で即時スレッド生成するとテスト生成のたびにリークするため遅延初期化を推奨（P1-1）。
- 実行モデルは整合: `FuguJukeboxPlugin.java:262-269` の毎 tick タイマ→`PlaybackManager.tickHeadbang20Hz:889-891`→`tickMainThread`。`activeSessions()` はコピー済みスナップショット（`PlaybackManager.java:151-155`）で、保持しても安全。
- フォールバック（viz 無し・VANILLA_DISC は audioHash 空で即フォールバック、`PlaybackSession.java:321-323`／`MobHeadbangService.java:221-223`）は計画 §2 の既存同等条件と一致。頭だけ動くかの実機ゲート（計画 §3.5・§3.8、設計メモ §3）の位置付けは妥当で、静的調査で未確認な点として正しく扱われている。

### 確認範囲・未確認点

- 確認範囲: 指定3文書（計画書 §2・§3.1・§3.2・§3.5・§3.8・§5、設計メモ §1・§2.2・§2.6・§2.7、現行調査 §2.1〜2.6）と、指定コード一式（`MobHeadbangService` 全体、`PlaybackManager` の tickHeadbang／activeSessions および viz 読込箇所、`FuguJukeboxPlugin` の生成・タイマ・リロード周辺、`LibraryStore.loadVizFile` 周辺、`VizFile`、`PlaybackSession`）および `new MobHeadbangService` のテスト内生成箇所。`MobHeadbangFilter` は上限・ホップ条件の照合のために参照した。
- 未確認点: vanilla `LookControl` が頭のみに作用するか・体/AI への影響（実機未測、計画の CUT04 ゲートで確認する前提）、多数セッション時の実 tick 時間（実機計測なし）、非同期方式の最終決定（P1-1）、同一所有者複数セッションの実運用頻度。ビルド・テストは読み取り専用制約により未実行。
