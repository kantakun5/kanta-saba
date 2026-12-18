# B-261 検証記録 — チャット ボイスメッセージ（MC↔Discord 双方向）

- **作成日**: 2026-12-19
- **状態**: **`CLOSED PASS`**（単体・ライブ 2 連・実クライアント 2 連＋Visual QA・実 Discord 投稿・独立パトロール 4 体＋再パトロールまで完了）
- **計画書**: [B-261-CHAT-VOICE-MESSAGES.md](../batches/B-261-CHAT-VOICE-MESSAGES.md)
- **設計メモ**: [2026-12-19-B-261-voice-chat-design.md](2026-12-19-B-261-voice-chat-design.md)
- **ブランチ**: `feat/b261-chat-voice-messages`（worktree `wt-b261-voice-chat`）
- **主なコミット**: `1b7df00c`（計画・設計）→ `b62bd9e4`（L1〜L4 実装）→ `32464455`（L5 検証配線）→ `148a0ccd`（パトロール指摘修正）→ `4499cb98`（送信確認 P1 修正）→ `95aa990e`（Discord messageId 抽出・検証スクリプト・再パトロール記録）
- **ユーザー確定仕様（2026-12-19）**: MC↔Discord 双方向 / チャット画面のボタン / 停止後に確認して送信 / 最大 30 秒 / クリック再生は本人のみ・自動再生なし / 7 日保存 / 全員送信可・10 秒間隔のみ / 画面クローズ破棄 / 本物の Discord ボイスメッセージ優先＋音声添付フォールバック / 既存連携チャンネルへテスト投稿 OK（検証後削除）

---

## 1. 結果サマリ

| ゲート | 結果 | 内容 |
|---|---|---|
| 単体テスト（4 モジュール） | **PASS** | **1,542 件 / failures=0 / errors=0 / skipped=0**（gateway 157・bridge 105・companion-client 846・companion-fabric 434）。ログ [unit-tests-final.log](2026-12-19-B-261-evidence/unit-tests-final.log) |
| `compileClientBotJava` / JAR | **PASS** | `FuguCompanion-0.1.6-S9.jar` 17,041,310B `20D49227…`、**`BOT_HITS=0`**（666 entries）。`FuguMediaGateway-0.1.0-S9.jar` 544,061B `491E1488…`、`FuguMediaBridge-0.1.0-S9.jar` 113,234B `0F8914C5…` |
| 2-Bot ライブ `b261-voice-chat`（slot-2） | **PASS（2 回連続）** | Run1 `20261219-030046-slot-2-p6496` / Run2 `20261219-030233-slot-2-p29744`。各 `pass=true`・10/10 ステップ・`fuguOrViaErrorCount=0`・`newErrorCount=1`（既知環境警告 `FuguProposalBridge` DEVELOPMENT secret のみ）。[Run1](2026-12-19-B-261-evidence/live-test-run1.json) / [Run2](2026-12-19-B-261-evidence/live-test-run2.json) / [Run1 スクショ](2026-12-19-B-261-evidence/live-test-run1-shot.png) / [Run2 スクショ](2026-12-19-B-261-evidence/live-test-run2-shot.png) |
| Gateway 実プロセス検証（no webhook） | **PASS** | 実 `FuguMediaGateway.jar` をテストポートで起動し、token→upload（Ogg/Opus 8492B, 2000ms）→meta（sub/expires/durationMs）→read-token→bytes（`audio/ogg`・SHA-256 一致）→`/v1/discord/post` 503 `DISCORD_DISABLED` を確認。[ログ](2026-12-19-B-261-evidence/gateway-verify-nowebhook.log) |
| 実 Discord 投稿・削除 | **PASS** | 実連携チャンネルへ **本物のボイスメッセージ**投稿成功: `discordCode=OK` / **`voiceMessage=true`** / `messageDeleted=true`（messageId `1583547214662336553`、HTTP 204 削除）。[Run2 ログ](2026-12-19-B-261-evidence/gateway-verify-real-discord-run2.log) |
| 実クライアント `chat-voice-ui`（slot-3・`-RequireCompanion`） | **PASS（2 回連続）** | Run1 `20261219-045706-slot-3-p30468` / Run2 `20261219-045805-slot-3-p18104`。各 `reportPass=true`・**screenshots=8**・`fuguErrors=0`・`COMPANION_GATE verified=True gateEnabled=True configureAccepted=True legacyFailOpen=False`・`config/properties/ops` SHA-256 一致復元。証跡 [run1](2026-12-19-B-261-evidence/real-client-run1/) / [run2](2026-12-19-B-261-evidence/real-client-run2/) |
| 独立 Visual QA（`gemini-4-neon-high`） | **PASS** | **P0=0 / P1=0 / P2=1 / P3=2**。全 8 枚でボイスボタン→録音→プレビュー→送信→`[ボイス]` 行→クリック再生→停止の遷移・非ネオン・文字化け/切れなしを確認。[記録](2026-12-19-B-261-visual-qa.md) |
| 独立パトロール（ember×3＋subq-savant×1） | **全 PASS** | 初回 4 体全員 PASS（P0=0/P1=0、P2 計 9 件一意）→ 修正 `148a0ccd` → 再パトロール（A/B/D PASS、C は送信確認走査の P1 検出→`4499cb98` で修正→再々パトロール PASS）。最終全員 **P0=0/P1=0/P2=0**。 |
| 保護対象 | **未接触** | 本番 `26.2 - コピー`・`pins.json`・本番 Gateway/playit・`secrets/`・`STATUS.md`/`NEXT-CONTEXT.md`・共有プロトコル（version 1 不変）。検証ボットは `fugubot1`/`fugubot2` のみ。 |

### 実クライアント `chat-voice-ui` 実測メトリクス（Run1 / Run2）

- `previewDurationMs`: 3640 / 3620、`previewOggBytes`: 15250 / 15168
- `uploadOk=true`・`voiceLineFound=true`・`playbackSeen=true`・`playbackStoppedByClick=true`（`playbackDetail=stop-click-actual-line`）・`sendConfirmed=true`・`gatewayRequired=true`・`testTone=true`
- 8 スクリーンショット: `01-chat-voice-button` / `02-recording` / `03-preview` / `04-preview-playing` / `05-after-send` / `06-voice-line` / `07-playing` / `08-stopped`
- 実操作経路: チャット画面の `声` ボタンを実マウスクリック → 約 3.5 秒テスト音源録音 → 停止 → プレビュー再生/停止 → 送信（実 Gateway へ Ogg/Opus アップロード→`/media voice`）→ 実チャット component の `[ボイス]` 行を `ChatScreen.handleComponentClicked` 経由でクリック → 再生 → 実 `[■ 停止]` 行クリックで停止。

---

## 2. 実装内容（概要）

- **`fugu-media-gateway`**: Ogg/Opus 検査（`VoiceOggParser`・CRC/granule/波形コメント `FUGU_WAVEFORM_v1`）、音声 7 日 TTL（`--voice-asset-ttl-seconds` 既定 604800・上限 366 日）、512KiB/30.5 秒上限、`/v1/upload`・`/v1/inspect`・`meta`・`read-token`・`bytes`（音声は raw Ogg）・`/v1/discord/post`（ボイスメッセージ multipart `flags=8192` + `duration_sec` + `waveform`、HTTP 拒否時は音声添付へ自動フォールバック、`voiceMessage`/`messageId` 返却）・`/v1/discord/import` 音声対応・`/health` 拡張。
- **`fugu-media-bridge`**: `/media voice <assetId>`（所有確認・mime/長さ/サイズ検証・10 秒クールダウン・Discord 投稿・MC 行配信・Discord 失敗時も MC 配信し通知）、`/media voice show <assetId>`（read token→`fugu:voice_offer`・期限切れ/不明/BAD_MIME 表示）、チャット行 `[ボイス] 名前 ▶ m:ss`（クリックは `media voice show` のみ・URL/秘密非表示）、`fugu:voice_offer` v1（`FVOA`）、DiscordSRV 単一購読内の音声添付受信（Ogg/Opus 限定・自投稿除外・10 秒/チャンネル・import 後 mime/duration/bytes 再検証）、`config.yml` 4 キー追加。
- **`fugu-companion-client`**: `VoiceOggEncoder`（48kHz mono Opus 32kbps・20ms フレーム・Ogg ページ/CRC/lacing/EOS・`OpusTags` 波形コメント・決定論的・30 秒上限）、`VoiceWaveform`、`VoiceTime`、`VoiceSessionModel`、`MediaUploadClient` キャンセル対応。
- **`fugu-companion-fabric`**: `ChatVoiceUi`/`VoiceUiLayout`（絵文字ボタン左隣の `声` ボタン・録音パネル・プレビューパネル・`McGuiChrome`/`McUiPalette` 石調非ネオン）、`VoiceRecorder`（マイクはボタン操作時のみ、テスト音源は `fugu.voice.testSource` 明示時のみ）、worker スレッドでの Opus エンコード/デコード、送信確認（新着先頭アンカー走査で自分の `[ボイス]` 行/拒否を判定、拒否・未確認時はプレビュー保持、最大 60 秒後追い確認、閉じる/破棄でアップロード中断）、`VoicePlaybackService`/`VoiceAudioEngine`（OpenAL 専用ソース・caps 作成・本人のみ・同時 1 件・自動再生なし・`ChatScreen` 以外で停止・切断/レベル変更で解放）、`VoiceNetworking`/`VoiceOfferDecoder`/`VoiceFetchClient`、`ChatVoiceUiBotScenario`（`chat-voice-ui`）。
- **`distribution`**: `real-client-test.ps1` の `chat-voice-ui` 分岐（timeout 420s・`fugu.voice.requireGateway=true`/`fugu.voice.testSource=tone` を argfile/環境変数で伝播・終了時除去）、`live-test/scenarios/b261-voice-chat.mjs`（モック Gateway 同梱 10 ステップ）、`live-test/fixtures/b261-voice-fixture.ogg`（8492B・2.0 秒 440Hz・L3 エンコーダ生成）、`scripts/verify-b261-voice-gateway.ps1`。

---

## 3. 検証詳細

### 3.1 2-Bot ライブ `b261-voice-chat`（slot-2）

- 実行: `live-test.ps1 -Scenario b261-voice-chat -Target <slot-2> -Owner <本セッション>`。各回約 1 分（ステップ 10/10 PASS）。
- 確認ステップ: 0 モック Gateway 起動 → 1 プラグイン有効・両ボット参加・bot1 のみ `fugu:voice_offer` 登録 → 2 未知 ID「不明なボイスメッセージ」（URL/トークン非表示）→ 3 期限切れ ID「ボイスメッセージは期限切れです」→ 4 所有外公開拒否（行・投稿なし）→ 5 bot1 所有アセット公開で両ボットへ `[ボイス] fugubot1 ▶ 0:02`・Discord 投稿1件 caption `MC:fugubot1` → 6 10 秒以内の連投抑止（クールダウン文言確認・追加行/投稿なし）→ 6b 11 秒後に再実行成功（0:03・投稿2件）→ 7 Companion なし bot の show で「ボイス再生には Fugu Companion が必要です」・read-token 不増 → 8 スクリーンショット。
- 環境復元: `properties`/`ops`/`FuguCore/config.yml` SHA-256 一致、Via JAR 除去、coord リース自動解放。

### 3.2 Gateway 実プロセス＆実 Discord 投稿

- no-webhook: 上記サマリのとおり token→upload→meta→read-token→bytes（SHA-256 一致）→post 503 `DISCORD_DISABLED` PASS。
- 実 Webhook（1 回目）: `discordCode=OK`, **`voiceMessage=true`**。ただし検証スクリプトが添付 URL の数字をメッセージ ID と誤認して自動削除に失敗（[gateway-verify-real-discord.log](2026-12-19-B-261-evidence/gateway-verify-real-discord.log)）。Discord API（v9 channel messages）で `flags=8192`・`content=MC:b261-verify`・添付 `voice-message.ogg` の投稿を特定し、Webhook メッセージ削除 API で **HTTP 204 削除済み**（`id=1583546132431110144`）。
- 修正後（`95aa990e`）: Gateway 応答にトップレベル `messageId` を追加＋スクリプト削除修正のうえ再投稿 → `discordCode=OK` / **`voiceMessage=true`** / `messageId=1583547214662336553` / **`messageDeleted=true`**（[Run2 ログ](2026-12-19-B-261-evidence/gateway-verify-real-discord-run2.log)）。テスト投稿は残っていない。
- 注: 1 回目の削除は Webhook 自メッセージ削除 API ではなく Discord API v9 で投稿を特定して削除した（経緯を証跡に明記）。

### 3.3 実クライアント `chat-voice-ui`（slot-3）

- 事前: slot-3 の `FuguMediaBridge/config.yml` の `public-gateway-url`/`gateway-base-url` を一時的に `http://127.0.0.1:8787` へ変更（バックアップ→終了後復元、SHA-256 一致確認）。新 `FuguMediaGateway.jar`（slot-3 の secret/deployment-id）をローカル 8787 で起動（webhook なし＝`DISCORD_DISABLED` 経路）、`FuguMediaBridge.jar` を新版へ差し替え。テスト音源は `fugu.voice.testSource=tone`（マイク不要・決定論的サイン波）。
- 実行: `real-client-test.ps1 -Scenario chat-voice-ui -Target <slot-3> -RequireCompanion -NoCoord` を 2 回。両回 `reportPass=true`・8 スクリーンショット・`fuguErrors=0`・Companion ゲート検証済。
- 注: 実マイクでの録音・実際にスピーカーから音が聞こえることの人間体感は未確認（ユーザー手触り確認事項）。OpenAL 初期化はクライアント上で成功し再生完了/停止が記録されている。

### 3.4 独立パトロールと修正履歴

- 初回 4 体（`ember-patrol`×3＋`opencode-go/subq-savant-1.4-free#max`×1、`b62bd9e4` 対象）: 全員 **PASS**（P0=0/P1=0）。P2 一意 9 件（波形コメント境界例外、`voice-max-seconds` 未配線、受信/show mime 未検証、OpenAL caps・失敗時無音成功表示、送信中破棄・アップロード中断、プレビュー早期破棄、モーダル/クローズ再生継続、描画スレッド Opus 処理、clientBot 実クリック迂回）。[A](2026-12-19-B-261-patrol-A.md) / [B](2026-12-19-B-261-patrol-B.md) / [C](2026-12-19-B-261-patrol-C.md) / [D](2026-12-19-B-261-patrol-D.md)
- 修正 `148a0ccd` 後再パトロール: A PASS（P0/P1/P2=0、P3=3）・B PASS（0/0/0、P3=4）・D PASS（0/0/新規 0、P3=15）・C **FAIL**（P1=1 送信確認の走査方向が逆＋P2=1 厳格ゲートに `sendConfirmed` 欠落）。[A 再](2026-12-19-B-261-patrol-A-recheck.md) / [B 再](2026-12-19-B-261-patrol-B-recheck.md) / [D 再](2026-12-19-B-261-patrol-D-recheck.md)
- `4499cb98`（Fix-C2: 新着先頭アンカー走査・`sendConfirmed` 必須化・ENCODING 世代管理・discard 世代ガード・60 秒後追い確認）後、再々パトロール C **PASS**（P0/P1/P2=0、P3=6）。[C 再々](2026-12-19-B-261-patrol-C-recheck.md)
- Discord `messageId` 抽出修正（`95aa990e`）は検証スクリプト用の追加修正で、パトロール対象の契約不変。

### 3.5 独立 Visual QA

- `gemini-4-neon-high` による 8 枚目視: **PASS（P0=0/P1=0/P2=1/P3=2）**。
  - P2: 録音/プレビューパネルが下部 HUD（HP ハート左 2・XP バー左端・ホットバー 1 枠目左上）に重なる（操作・判読は阻害せず、非ブロッキング）。
  - P3: プレビュー再生中の波形/秒数の進行表示が静的。
  - P3: `DISCORD_DISABLED` 内部コードが送信後メッセージに露出。
- 詳細: [2026-12-19-B-261-visual-qa.md](2026-12-19-B-261-visual-qa.md)

---

## 4. 残置（非ブロッキング）

### 4.1 未検証・ユーザー確認待ち
- **Discord→MC の実 Discord 受信**: 実装・単体テストは完了しているが、実 Discord クライアント/ボットからのボイスメッセージ投稿→MC チャット行配信の実機 E2E は未実施（検証スロットの DiscordSRV は外部接続検証を実施していない）。**未検証**と明記する。
- **実マイク録音・実スピーカー聴感**: 検証は決定論的テスト音源＋クライアント内再生完了/停止記録で実施。実マイク権限・実音量・聴感はユーザー実機確認待ち。
- **実クライアント手触り**: 最終目視・体感はユーザー担当。
- DiscordSRV 自身の音声添付テキスト relay による二重行の有無（実 Discord 受信未検証のため未確認）。

### 4.2 Visual QA 指摘
- パネルの下部 HUD 重なり（P2）、プレビュー再生中の進行表示（P3）、`DISCORD_DISABLED` 内部コード表示（P3）。

### 4.3 パトロール残置 P3（主なもの）
- クールダウンが検証前に消費（Gateway 保護優先・コメント明記）。
- 確認走査は新着順先行一致のため、自分の行より新しい拒否行が混ざると拒否優先でプレビュー保持（誤確定は assetId 完全一致で防止）。固定 5 秒表示後は 60 秒後追い確認。
- `VoicePlaybackService`/`VoiceAudioEngine`: 世代チェックと engine 起動の狭い競合、再生ごとのデバイス開閉。
- 狭幅（幅 200 未満）でピッカーとの重なり余地。デコード展開量上限なし（Gateway 30 秒検証に依拠）。
- `AssetStore` 再起動時 subject=`restored`（既存制約）、復元スキップ `.ogg` のディスク残置、`discord-voice` 共有 subject の 32MB クォータ。
- テスト穴: 255 セグメント超/255 倍数 lacing、fetch 実 HTTP（REDIRECT/OVERSIZED/Content-Type）、30 秒 encode→decode 往復、コマンド振り分け/配線の単体テスト、`MediaUploadClient` cancel 単体テスト。
- `DISCORD_DISABLED` の日本語化・受信 author 名の表示名化。

### 4.4 検証環境メモ
- 検証スロット `slot-2`（ライブ）・`slot-3`（実クライアント）。`slot-2` の配備 JAR は終了後に原版へ復元（gateway `3DD49B3E…`・bridge `587FE559…` 一致確認）、`slot-3` の一時 config 変更もバックアップから復元（`F97209D3…`）・JAR 原版復元。起動したローカル Gateway は停止、coord リース（slot-3/gui-client・media-gw）は解放済み。一時バックアップ・PID ファイルは削除済み。
- 本番 `26.2 - コピー`、`pins.json`、本番 Gateway/playit、`secrets/`、`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は未接触。
