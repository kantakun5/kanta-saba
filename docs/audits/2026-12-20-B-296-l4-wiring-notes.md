# B-296 L4（配線）メモ — 世代・ticker・試聴ゲート・2パス照合・生成カウンタ（2026-12-20）

- 担当: L4（配線・接続/world 世代・ticker 登録・試聴ゲート・2 パス照合・生成カウンタ）。
- 正本: 追補 §13.1・§14.4・§15.4・§16.3（世代加算の単一所有）・§17.2（scanConfirm 2 パス）・§18.1・§19・末尾 06:44 Dot 補記 1、r9 §2.4・§2.6・§2.7、L3 メモ（`2026-12-20-B-296-l3-notes.md`）。
- 本メモは検証結果ではない。単体テストは書いたが**未実行**（L4 指示によりテスト実行・自己検証禁止）。合格判定は L5/L6 と独立パトロールの実測で行う。

## 1. 公開 API（V1 / L5 / L6 向け）

### `FuguCompanionClient`（`fugu-companion-fabric/.../client/FuguCompanionClient.java`）

| API | 意味 |
|---|---|
| `public static long connectionGeneration()` | 接続世代。初期値 1。V1 が復帰トークン・held の同一接続判定に参照する正確な名前 |
| `public static long worldGeneration()` | world 世代。初期値 1。V1 が同一 world 判定に参照する正確な名前 |

- 実体は `private static final AtomicLong CONNECTION_GENERATION` / `WORLD_GENERATION`（各 `new AtomicLong(1L)`）。
- **加算の単一所有（§16.3）**: 加算はこのクラスだけ。`CONNECTION_GENERATION.incrementAndGet()` は DISCONNECT ハンドラ内に 1 箇所のみ、`WORLD_GENERATION.incrementAndGet()` は LEVEL ハンドラ内に 1 箇所のみ。他ハンドラ・他クラスでは加算しない。消費側（V1 の `terminateExternal` / tick 検知）は読取と比較のみ。

### `MediaUploadClient`（`fugu-companion-client/.../media/MediaUploadClient.java`）

| API | 意味 |
|---|---|
| `public static long createdCountForTest()` | 生成回数（static `AtomicLong CREATED_COUNT`）。テスト用。生成 0 を L5 が確認する |
| `public static void resetCreatedCountForTest()` | カウンタを 0 に戻す。テスト用 |

- 計数は最終 3 引数コンストラクタの末尾でのみインクリメントする。1 引数コンストラクタは 3 引数へ委譲するため二重計数しない。
- 既定で常時計数するが単純インクリメントのみで負荷はゼロ。生成以外の挙動・通信・cancel は不変。コンストラクタ自体は接続しない。

## 2. 加算順序（ハンドラ配線）

- DISCONNECT ハンドラ: 既存の `ChatVoiceUi.onDisconnect()` の**直前**に `CONNECTION_GENERATION.incrementAndGet()` を置いた。`ChatVoiceUi.onDisconnect()`（引数なし）・`VoicePlaybackService.onDisconnect(client)` の既存呼出は維持。
- LEVEL（`AFTER_CLIENT_LEVEL_CHANGE`）ハンドラ: 既存の `ChatVoiceUi.onLevelChange()` の**直前**に `WORLD_GENERATION.incrementAndGet()` を置いた。`ChatVoiceUi.onLevelChange()`（引数なし）・`VoicePlaybackService.onLevelChange(client)` の既存呼出は維持。
- 意図: 世代不一致を先に確定してから音声側の終端処理が走るため、V1 側の検知（tick 冒頭 fallback を含む）は「世代が変わった後」の状態だけを見る。加算順序の契約は `B296L4WiringContractTest` がソース順序で固定する。

## 3. ticker 登録位置

- `onInitializeClient()` の冒頭、`ClipboardImageReader.ensureAwtClipboardAllowed()` の直後に `FuguHudStateTicker.register();` を**一度だけ**追加した（`ClientTickEvents.END_CLIENT_TICK.register` より前）。
- `FuguHudStateTicker.register()` 自体は冪等（L3 実装）だが、呼出は 1 箇所・1 回に限る。既存の `ChatVoiceUi.tick(client)` / `VoicePlaybackService.tick(client)` 呼出は維持し、他挙動は変更していない。
- これにより Money 期限・Combat 状態前進（`CompanionHudState.tick()` / `CombatHudOverlay.advanceLiveState`）と MapNav 到着処理（`MapClientMod.onClientTick` 経由）が毎 tick 進む。配線前はこれらが止まるため、L5/L6 の検証前に必ず本配線が入っていることを確認すること。

## 4. `VoicePlaybackService.tick` の試聴ゲート条件（§12.4/§16.2 RB6-09・r9 §2.6）

許可条件は次のとおり（`client.gui.screen()` を null 安全・例外安全に取得し、取得失敗時は不許可）:

- `ChatScreen` のとき: REMOTE / PREVIEW のいずれも許可（従来どおり）。
- `VoiceMessageScreen` のとき: `MODEL.kind() == VoicePlaybackModel.Kind.PREVIEW` のときのみ許可。**REMOTE は専用画面では許可しない**（従来どおり停止）。
- それ以外の Screen（null を含む）: 従来どおり `stopForScreenChange()` で停止する。

実装は `screen instanceof ChatScreen || (screen instanceof VoiceMessageScreen && MODEL.kind() == VoicePlaybackModel.Kind.PREVIEW)` の単一の許可式で、並列 V1 が作成する `VoiceMessageScreen`（同一 voice パッケージ）を参照する。最終整合までは同クラス未存在のため本ファイル単独ではコンパイルできない（想定内）。

## 5. `VoiceMessages.scanConfirm` の 2 パス化（§15.1 RA5-04・§17.2 RB7-06）

- 同一走査範囲（`scanCount` 件・newest-first、上限は履歴サイズでクランプ）で2パス走査する。
  - 第 1 パス: 自己完了行（`isOwnConfirmLine`: `[ボイス]` 行＋RunCommand `media voice show <assetId>` の完全一致）を探し、見つかれば即 `ConfirmResult(true, null)`。
  - 第 2 パス: 完了行が無かった場合のみ拒否行（`isSendRejection`）を探し、最初（最新）に見つかった拒否行を返す。
- 完了行が拒否行より古くても SENT（完了優先）。範囲外（アンカーより前）は両パスとも見ない。null / 空 / `scanCount <= 0` / assetId null は `ConfirmResult.NONE`。
- **Dot 補記 1 との関係**: 本番クライアントはこの照合結果を SENT 確定に使わない（L4 音声 V1 の production ゲートで常に UNKNOWN）。assetId 行は候補特定のみ。純関数は旧 B-261 の回帰・診断・fake オラクル用に存続する旨を Javadoc に明記した。既存 `isOwnConfirmLine` / `isSendRejection` / `ConfirmEntry` / `ConfirmResult` の API は不変で、`VoiceFetchMessagesTest` の期待（候補検出）も壊さない。

## 6. テスト（新規・未実行）

- `VoiceConfirmScanOrderTest`（`fugu-companion-fabric/src/test/.../media/`）: 新しい拒否行＋古い自己完了行→SENT／完了行なし→ newest 拒否行／アンカーより前の完了行・拒否行を無視／矛盾行（完了＋拒否）で完了優先／assetId 不一致は確定しない／null・空・scanCount 0・負・assetId null→NONE／null・空白エントリのスキップと scanCount クランプ。
- `MediaUploadClientCounterTest`（`fugu-companion-client/src/test/.../media/`）: reset→0、3 引数コンストラクタ 2 回生成（接続しない）→2、1 引数委譲生成→3（単一計数）、reset→0。例外は投げない。
- `B296L4WiringContractTest`（`fugu-companion-fabric/src/test/.../client/`）: 世代 getter の存在、各 `incrementAndGet()` が 1 箇所のみで対応する `ChatVoiceUi` ハンドラ呼出より前にあること、`FuguHudStateTicker.register()` が 1 回のみで END_CLIENT_TICK 登録より前にあること、既存 tick 呼出の維持、試聴ゲート式（`ChatScreen` / `VoiceMessageScreen` / `Kind.PREVIEW` / `stopForScreenChange()`）の存在。

## 7. L5 / L6 への引き継ぎ

1. **生成カウンタ**: 「生成してはいけない経路」（V1 の production ゲート等）の検証では、対象操作の前に `resetCreatedCountForTest()` し、操作後に `createdCountForTest() == 0` を確認する。counter は JVM 内 static のため、同一 JVM で並行する他検証と混ぜないこと。
2. **世代**: 切断・world 変更のたびに世代が 1 ずつ進むこと（他ハンドラでは進まないこと）を、V1 の held/pending 捕捉値との比較で確認する。初期値は両方 1。
3. **ticker**: 配線により Money/Combat の状態前進が tick で進む。L5/L6 では配線後ビルドで必須代表 HUD の実描画（可視→Screen 中非表示→復帰＋状態読取）を確認すること。プローブ計数は補助であり実描画の証明にしない（r9 §2.6）。
4. **試聴ゲート**: 専用画面で PREVIEW 試聴が継続すること、専用画面で REMOTE が停止すること、ChatScreen では従来どおり再生できることを実観測する。測定時は `VoiceMessageScreen` の最終版（V1）が入った候補で固定すること。
5. **scanConfirm**: 本番では候補検出に留まり SENT 確定に使わないこと（production ゲートは常に UNKNOWN）。fake オラクルでの SENT 模擬はこの純関数経由のみ。`VoiceFetchMessagesTest` の期待は「候補検出」と読み替える。
6. **コンパイル前提**: `VoicePlaybackService` は V1 の `VoiceMessageScreen` を参照するため、V1 完了前の単独コンパイルは失敗する。統合候補でのみ検証すること。
