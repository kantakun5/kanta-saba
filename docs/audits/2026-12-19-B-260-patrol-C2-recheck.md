# B-260 実装前 独立パトロール C2（再確認: サービス統合・I/O・性能・既存回帰）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d75dffeecffeQZ1UdtXMlJkhEj`
- 対象: 改訂2 計画書・設計メモ・前回 C 記録・現行調査メモ、指定6コードファイル＋テスト内生成箇所
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=4 / P3=5）

## 重大度別指摘

### P0（着工不可）: なし
### P1（着工前に修正すべき欠陥）: なし
前回 P1 5件は改訂2でいずれも実装可能な水準まで具体化された（残件は P2/P3 の明確化事項）。

### P2（改善推奨）

| # | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2-1 | 計画書 §3.2（124,133行）・§3.5（182行）、`VizFile.beatMs()` 109-111行、`VizFile.isBeatNear` 135-143行 | `BeatView.beatTimesMs` のため、毎 tick・毎セッションで `viz.beatMs()` のクローン（最大72,000要素＝288KB）をコピー＋ソートし、さらに未シフト `onBeat` には線形走査の `viz.isBeatNear` を併用する二重コスト。典型曲（3〜5分・約360〜600拍）では20Hzでも許容範囲だが、仕様上限72,000拍ではソート1回が数ms級となり複数セッションで無視できない。前回 P3-1 への対応が「二分探索の追加」に留まり、クローン側はむしろ常態化した。 | ソート済み配列はミラー投入時（非同期スレッド上）に1回だけ作り、ハッシュと共に保持して各 `BeatView` へ同一参照を渡すこと。未シフト `onBeat` もソート済み配列への二分探索で代替すれば線形走査も不要になる（結果は同一）。最低でも「ソート済み確認 O(n) でソート省略」を明記すること。機能仕様は変えずに実装時最適化で吸収可能だが、計画書に1文あると確実。 |
| P2-2 | 計画書 §3.5（178,196行）、`PlaybackManager.java:890`、`PlaybackSession.java:192-197` | retry 期限とホップ経過で使う時計のドメインが固定されていない。`tickMainThread` の `nowMs` は壁時計（セッション位置計算用）であり、単調時計 `LongSupplier` とは別ドメイン。retry の `now + 30_000` を壁時計と単調時計で混ぜると「常時期限切れ＝毎 tick 再投入」または「永遠に再試行しない」のいずれかに倒れる。また単調時計化後の初回ホップ（`lastHopMsByMob` にエントリ無し）の扱い（既定0のままでは単調時計原点依存で初回が抑止され得る）が未定義。 | 「retry 期限・ホップ経過はいずれも注入 `LongSupplier`（単調 ms）で統一し、`tickMainThread` の `nowMs` 引数はセッション位置計算専用」「エントリ無しは経過∞＝判定可能」と1行で pin すること。 |
| P2-3 | 計画書 §2（57行）vs §3.5（193行）・設計メモ §2.6 | yaw 有効化ゲートの文言が矛盾する。§2 は「（実機確認まで有効化しない）」、§3.5 は「（実機確認まで yaw を有効化しないゲートは不要だが、問題判明時は振幅0へ差し戻し）」。後者が CUT04 でドリフトを測ってから差し戻すという検証として成立する唯一の解釈だが、前段を文字通り読むと L2 が yaw を常時0で実装し CUT04 のドリフト測定が空転する。 | §2 の括弧を §3.5・設計メモに合わせて「CUT04 で体 yaw ドリフトを測定し、基準超過時は yaw 振幅0へ差し戻して再検証（本番配備は別承認）」へ統一すること。 |
| P2-4 | 計画書 §3.8（247行）・§5（329行） | 「多数セッション時の tick 処理時間（セッション数・モブ数・平均/最大・計測方法）を証跡に記録」は追加されたが、計測手段が未指定。`PlaybackManager` は非変更方針でタイマ計測の置き場が無く、実クライアント（外部プロセス）からはサーバー側 tick 時間を読めない。 | 検証スロット側の手段（例: サーバー MSPT 表示/spark、またはサービス内にゲート付き計測を一時導入して除去）を1つ指定すること。閾値は従来どおり別途でよい。 |

### P3（軽微）

| # | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3-1 | 計画書 §3.5（178-179,196行） | ミラー上限32・`lastHopMsByMob` 上限4096はいずれも「案」表記で、`ConcurrentHashMap`/`HashMap` への「古い順削除」の順序保持手段（補助キュー/LinkedHashMap 等）が未指定。`vizRetryAfterMs` には上限・掃除が無く、失敗ハッシュごとに無期限に蓄積する（実害は小さい）。 | 上限を確定値として固定し、順序保持の補助構造を1行で指定。retry マップは期限切れの遅延掃除または同上限での打ち切りを推奨（単一スレッド Executor が唯一の書き手なので実装容易）。 |
| P3-2 | 計画書 §3.5（182-184行）・§3.7（214行） | status キャッシュの端点が未定義: (a) 曲切替/seek 直後〜次 tick までの最大1tick（≦50ms）の陳腐化した `BeatView` を読む可能性（タプル検証を読み側で行うか）、(b) セッション開始直後でキャッシュ未投入時の null 扱い、(c) 同一所有者の複数セッション解決（`findByOwner` 先頭一致という前例の明示）。 | (a) は「次 tick で上書き・対象外削除されるため陳腐化は最大1tick」と受容を明記するか、コマンド側で保持タプルと照合する形に寄せること。(b) null 時は第6項省略、(c) は `PlaybackManager.findByOwner`（179-187行）流用を明記すること。あわせて空ハッシュ（VANILLA_DISC）の非同期投入抑止も明記推奨（現行203行のガード踏襲）。 |
| P3-3 | 現行 `MobHeadbangFilter.java:214`、計画書 §3.3 | 距離同点時のタイブレークは改訂2でも未決定（前回 P3-3 残）。stable sort のため入力順依存であり、安全性・1セッション割当てには影響しない。 | UUID の二次比較キーを足すか「入力順でよい」と明記すること。 |
| P3-4 | 計画書 §3.5（175行）・§4.4 L2・§4.5（315行） | `close()` 後の再投入ガード（closed フラグ/ `RejectedExecutionException` 捕捉）、注入コンストラクタの型（`ExecutorService` か）と所有権（`close()` で shutdown してよいか）、`reloadConfig` 時の派生値（`EligibilityOptions`・`enabledGroups`）の再構築要否が未明記。いずれも既存コード様式で吸収可能。 | 「派生値は tick 毎に現行 config から導出」「close 後は投入せずフォールバック維持」「注入 Executor は Service が所有」と各1行で固定すること。 |
| P3-5 | 計画書 §3.5（191-192行） | 体 yaw 非有限時の「pitch のみ」の目標点の作り方（現行の eye yaw 流用が自然だが未明記）と `normalizeYaw` の規約（sin/cos 経由では等価なため実害なし）が未指定。 | 「eye yaw 方向へ pitch だけ適用」と1文添えること。 |

## 前回指摘（P1）の解消状況

| 前回# | 判定 | 根拠（改訂2） |
|---|---|---|
| P1-1 `.viz` 非同期化の具象方式 | 解消 | サービス内・遅延初期化・単一スレッド daemon Executor、`ConcurrentHashMap` ミラー＋`inFlight`＋retryAfter 30,000ms＋上限32、`close()` を `onDisable()`、`reloadConfig` を `reloadJukeboxConfig()` から呼ぶ配線、L2 担当ファイルに `FuguJukeboxPlugin.java` 追加（§4.4）。既存10Hz経路は非ゴール残置と明記（§1・§3.5）、`LibraryStore`/`PlaybackManager`/`FrameCaptureRecorder` は非変更。コンストラクタ互換（2/3引数）＋注入コンストラクタも明記。残る時計ドメイン・上限機構は P2-2/P3-1。 |
| P1-2 世代定義 | 解消 | 二層分離で確定: `VizFile` は `audioHash` キー再利用（§2・§3.5）、`BeatView` は毎 tick 無状態再計算、status キャッシュは `(sessionId, audioHash, startedAtServerMs, BeatView)`＋対象外削除＋メインスレッド限定（§3.5）。`PlaybackSession` の `startedAtServerMs` は seek（218行）・一時停止再開（207行）・曲切替（226行）で変わり、`audioHash()`（321-323行）と合わせた世代信号として実在することを確認。残る読取時端点は P3-2。 |
| P1-3 失敗時リトライ | 解消 | `inFlight` による重複投入抑止、失敗時 `retryAfter = now + 30_000ms`、成功時 retry 記録削除、完了時 inFlight 必ず解除（§3.5）。30秒間隔なら破損ファイルの再読込は無視できる頻度。残る時計 pin とマップ有界化は P2-2/P3-1。 |
| P1-4 yaw 基準 | 解消 | 体 yaw 基準＋`normalizeYaw(bodyYaw + offset)`、前回命令値への加算なし、非有限時は yaw 抑止、実機で体が動けば無効化（§2・§3.5）。現行の eye yaw 累積構造（`MobHeadbangService.java:241-247`）を置き換える形で実装可能。ゲート文言の §2/§3.5 矛盾のみ P2-3。 |
| P1-5 20Hz 再確認 | 解消 | 優先順の正本は `activeSessions` スナップショット順＋`LinkedHashMap` 保持（§3.5）、再確認項目 (i)〜(iv) を定義、落ちた候補はフィルタのみで繰り上げなし、付け替えなし、同一モブ1セッション（§2・§3.5）で固定。モブ側チャンクは必須とせず中心側のみ必須という選択も明記。 |

前回 P2 の反映: P2-1 status API → 反映。P2-2 reloadConfig 配線 → 反映。P2-3 作業量計測 → 条件と証跡化は反映、計測手段のみ P2-4。P2-4 純関数/小クラス化 → 反映。P2-5 単調時計の定義と有界化 → 定義は反映、ドメイン pin と端点は P2-2/P3-1。P3-1 は `fugu-jukebox-core` 非対象が明記され部分反映（クローン常態化は P2-1）。P3-2 VANILLA_DISC の status 表示 → 反映。P3-3 タイブレーク → 未反映（P3-3 として残置）。

## 確認した整合点

- 既存コンストラクタ2本（`MobHeadbangService.java:56-64`）とテスト内直接生成16箇所・9ファイル（grep で再確認）は、互換維持＋遅延初期化方針と整合。
- `LibraryStore.loadVizFile`（636-655行）はメソッド自体が非 synchronized でファイル I/O 中にストアのモニタを保持せず、`vizCache` は `synchronizedMap` の LRU 32件（71-78行）。単一スレッド Executor からの呼出しは安全で、ミラー上限32はストア側と一致。`VizFile` は配列クローン保持・読み取りのみで他スレッド共有可能（`fugu-jukebox-core` 変更不要）。
- 配線先が実在: `FuguJukeboxPlugin` の生成（108行）・`onDisable`（282-310行）・`reloadJukeboxConfig` の代入直後（315行）、`headbangService` フィールド/getter（54,419行）。最小変更で `close()` / `reloadConfig()` を差し込める。
- `activeSessions()` の基盤は `LinkedHashMap`（`PlaybackManager.java:67-68`）＋コピー返却（151-155行）のため、スナップショット順の正本化は既存構造と一致。20Hz 入口（889-891行）不変で足りる。
- 既存10Hz経路の同期 `loadVizFile`（`PlaybackManager.java:1584,1641`）が残存することは grep で再確認済みであり、改訂2はこれを非ゴールとして正しく境界を引いている。
- 新数値の性能概算: retry30秒、ミラー32件、`lastHopMsByMob` 4096件、1tick 処理量は適用上限64体＋セッション数比例の範囲で、支配項は既存の `getNearbyEntities` と P2-1 のソートのみ。「scan256 は重複排除後・グループ除外候補も含む」カウントも現行 `scannedEntities++` の位置（146行）と整合。

## 確認範囲・未確認点

- 確認範囲: 対象4文書（計画書 §1-§6、設計メモ §1・§2・§2.6・§3、現行調査、前回パトロールC全件）と対象コード6ファイル（`MobHeadbangService` 全体、`PlaybackManager` の activeSessions/tickHeadbang/viz読込、`FuguJukeboxPlugin` の生成・タイマ・onDisable・reload、`LibraryStore.loadVizFile` 周辺、`VizFile`、`PlaybackSession`）および `new MobHeadbangService` のテスト内生成箇所。
- 未確認点: ビルド・テストは読み取り専用制約により未実行（16箇所の生成照合は grep 結果に基づく）。`lookAt` が頭のみに作用するか・体 yaw ドリフトの有無（CUT04 で確認する前提、P2-3 の文言統一が前提）。実トラックの beat 数分布（72,000拍ファイルが実在するかは生成器側に依存し本範囲外）。tick 処理時間の実測値（P2-4 の手段確定後）。`JukeboxCommand` 側の `findByOwner` 利用・メインスレッド実行の実配線（対象コード範囲外、計画書 §3.6 の記述に依存）。
