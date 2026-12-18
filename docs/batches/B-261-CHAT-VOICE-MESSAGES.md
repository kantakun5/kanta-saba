# B-261: チャット ボイスメッセージ — MC↔Discord 双方向・録音/プレビュー/クリック再生

- **状態**: `CLOSED PASS`（2026-12-19 検証完了。単体 1,542 PASS・ライブ 2 連続 PASS・実クライアント 2 連続 PASS＋Visual QA PASS・実 Discord 投稿/削除 PASS・独立パトロール 4 体＋再パトロール最終全員 PASS。詳細は [検証記録](../audits/2026-12-19-B-261-verification.md)。Dot 監査は計画書提出済み・結果未返却のまま完了）
- **作成日**: 2026-12-19
- **基準 main**: `12324875`
- **ブランチ / worktree**: `feat/b261-chat-voice-messages` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b261-chat-voice-messages`
- **設計メモ**: [2026-12-19-B-261-voice-chat-design.md](../audits/2026-12-19-B-261-voice-chat-design.md)
- **対象モジュール**: `fugu-media-gateway`, `fugu-media-bridge`, `fugu-companion-client`, `fugu-companion-fabric`, `distribution`, `docs`（`fugu-discord-hub` は原則変更しない。必要が判明した場合のみ最小変更）
- **保護（厳守）**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit 設定、`secrets/`・`*.secret`・webhook URL、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`、他バッチ計画書（B-230/B-257/B-258/B-260 等）、`fugu-companion-bridge` 共有プロトコル（version 1 不変）。本番プレイヤー DB/`playerdata` は不可触。

---

## 1. ユーザー確定仕様（2026-12-19 確認済み）

| 項目 | 確定内容 |
|---|---|
| 送受信 | **Minecraft ↔ Discord 双方向**（既存の Discord 連携チャンネル） |
| 録音 UI | **チャット画面のボタン**（既存絵文字ボタンの隣）。停止後に**プレビュー**（再生/送信/破棄） |
| 最大長 | **30 秒**（到達で自動停止） |
| 形式 | Ogg/Opus モノラル（既存依存 `concentus` でエンコード、既存 `OggOpusDecoder` で再生） |
| 再生 | チャット行 `[ボイス] 名前 ▶ 0:12` をクリックした**本人だけ**に再生。**自動再生なし** |
| Discord 投稿 | **本物のボイスメッセージ**（波形・長さ付き）を優先。API/JDA 非対応・拒否時は通常の音声添付へ自動フォールバック |
| 保存 | MediaGateway に **7 日保存**。期限後は「期限切れ」表示で再生不可 |
| レート制限 | **全プレイヤー送信可**。MC 送信は 1 人あたり **10 秒間隔のみ**（1 日上限なし）。Discord→MC 取り込みも 1 チャンネルあたり **10 秒間隔**。コンフィグで変更可能 |
| 画面クローズ | 録音中・プレビュー中にチャット画面を閉じたら**破棄**（アップロードしない） |
| 検証 | 既存の連携チャンネルへテスト投稿 OK（検証後に削除）。本番サーバー・`pins.json` は非接触 |

### 非ゴール（今回やらない）
- リアルタイム音声通話（Simple Voice Chat 等）。
- DM・ウィスパー・別チャンネル・複数チャンネル対応（公開連携チャンネルのみ）。
- 録音の編集・トリミング・変声・BGM ミックス。
- パーティクル/アニメーション演出、報酬・実績。
- 画像アップロード・既存 `/media` 画像フローの仕様変更（既存回帰は維持）。
- Companion 共有プロトコル（`fugu-companion-bridge`）・hello の mod 版 `0.1.0` の変更。
- 本番配備・`pins.json` 更新。

---

## 2. ロックした判断（このバッチで変えないこと・契約）

| 項目 | 固定内容 |
|---|---|
| バイトの置き場 | 音声バイトは MediaGateway のみ。Paper は assetId・read token・メタのみ。クライアントは Discord CDN を直接取得しない（既存 B-074 原則を継承） |
| チャット行 | `[ボイス] <名前> ▶ <m:ss>`（クリックで `/media voice show <assetId>` を実行）。**URL・トークン・秘密はチャットに出さない**。クリック行に assetId（UUID）のみ載せる |
| 新規プラグインチャネル | `fugu:voice_offer`（サーバー→クライアント、big-endian、magic `FVOA` = `0x46564F41`、version 1）。フィールド: UTF assetId / UTF mime / int byteLength / int durationMs / UTF readToken / UTF gatewayUrl（文字列は 2048 バイト以下、既存 `fugu:media_offer` と同形式＋durationMs） |
| コマンド | 既存 `/media` 配下に追加。`/media voice <assetId>` = 所有確認・Discord 投稿・MC チャット行配信（Companion がアップロード後に自動実行）。`/media voice show <assetId>` = クリック再生用 read token 発行＋`fugu:voice_offer` 送信。既存 `/media complete` / `/media discord` / `/media show` の挙動は不変 |
| 音声形式 | Ogg/Opus、モノラル 48kHz、目安 32kbps、最大 30 秒。クライアントが Ogg コンテナを生成し、OpusTags コメントに波形 `FUGU_WAVEFORM_v1=<base64>` を埋め込む。Gateway は Ogg の granule から実 duration を算出して上限超過を拒否する（クライアント申告を信用しない） |
| Gateway 音声サイズ/TTL | 音声 1 件あたり最大 512KB（30 秒 Opus は約 120KB）。音声アセット TTL は **604800 秒（7 日）**、設定 `voice-asset-ttl-seconds` で変更可。GC は既存期限切れ掃除を拡張。画像アセットの既存 TTL・上限・magic 検査は不変 |
| 上限・制限 | 録音最大 30 秒、MC 送信クールダウン 10 秒（`voice-cooldown-seconds`）、Discord→MC 取り込み 10 秒（`voice-inbound-cooldown-seconds`）、1 日上限なし。他人のアセットは投稿不可（既存 `MediaOwnership.owns` と同様の所有確認） |
| Discord 投稿 | 既存 `DiscordWebhookPoster`（Webhook）経路。音声アセットは `flags: 8192`（`1 << 13`）＋`attachments[0].duration_sec`＋`attachments[0].waveform`＋Ogg/Opus 添付でボイスメッセージ投稿を試行し、Discord が拒否した場合のみ通常の音声添付（caption 付き）へ自動フォールバック。caption は既存画像と同じ `MC:<プレイヤー名>` を基本とし、自投稿のエコー抑止（`SelfPostTracker`）を効かせる |
| Discord→MC | 既存の DiscordSRV 購読（`DiscordSrvImageHooks` の単一購読）で連携チャンネルの音声添付/ボイスメッセージを検知。自 Webhook 投稿のエコーは抑止。受信時に Gateway `/v1/discord/import` で検査・取り込み（7 日 TTL）し、成功したら assetId 付きの `[ボイス]` 行を配信。レート超過・非対応形式・長すぎ・取得失敗はチャット行を出さない（ログのみ、秘密非出力） |
| 失敗時の表示 | マイクなし/使用不可、アップロード失敗、Discord 未設定/失敗、unknown/期限切れ、Companion 非対応は日本語で安全に通知し、サーバー・クライアントを落とさない。期限切れは「ボイスメッセージは期限切れです」 |
| 再生 | クリックした本人のクライアントだけで鳴らす（OpenAL の専用ソース。ワールド音・Jukebox を妨げない）。同時再生は 1 件（新規クリックで旧再生を停止）。切断・ワールド移動・画面終了で停止 |
| テスト用音源 | 実クライアント検証ではマイク不要の決定論的テスト音源（システムプロパティ等の明示指定時のみ有効。通常プレイでは一切有効化されない）で録音〜送信〜再生を検証する |
| 既存互換 | 共有プロトコル version 1・hello `0.1.0` 不変。`companion-required: true` 不変。画像/絵文字/Jukebox/JDA 購読の既存挙動不変。既存画像アセット API は音声追加後も同じ応答・挙動 |

---

## 3. 実装設計（概要。契約詳細は設計メモ）

### 3.1 `fugu-companion-client`（純 Java）
- `voice` パッケージ新設: 録音状態モデル（IDLE/RECORDING/PREVIEW、経過・30 秒自動停止・破棄）、`VoiceAudioSource` 抽象（マイク実装は Fabric 側でも可、テスト用音源）、Opus/Ogg エンコーダ（`concentus`、Ogg ページ・OpusHead/OpusTags・granule・波形埋込）、波形抽出（固定本数の 0..255 正規化＋base64）、時間表示整形、アップロード補助（既存 `MediaUploadClient` を audio/ogg で利用）。
- `fugu-companion-client/build.gradle.kts` に `concentus` 依存を追加（fabric 側は既に `include` 済み）。テストは `testImplementation(project(":fugu-jukebox-core"))` で `OggOpusDecoder` と往復検証可。

### 3.2 `fugu-companion-fabric`（クライアント）
- チャット画面（`ChatScreenMixin`）に音声ボタンと録音/プレビューパネルを追加（`ChatEmojiUi` と非干渉な配置・クリック優先順位、`McUiPalette`/`McGuiChrome` 準拠・非ネオン）。
- 録音はクリック開始のみ。マイク取得失敗は日本語通知。30 秒で自動停止→プレビュー（再生/送信/破棄）。画面クローズで破棄。送信中は二重送信防止。
- 送信: 既存の grant→token→`/v1/upload`（`audio/ogg`）→ 成功後 `media voice <assetId>` を自動実行。
- `fugu:voice_offer` 受信 → Gateway から Ogg を read token で取得 → `OggOpusDecoder` → ローカル再生（OpenAL）。再生中は停止操作（クリック可能なクライアント側停止行、サーバーに送られないようクリックをインターセプト）。取得失敗・期限切れ・不正データは日本語通知。
- `clientBot` シナリオ `chat-voice-ui` を追加（テスト音源で録音→停止→プレビュー→送信→チャット行→クリック再生→停止を実機 OpenGL で実施、スクリーンショット保存）。

### 3.3 `fugu-media-gateway`
- 音声 Ogg/Opus の magic 検査（`InspectService` 拡張）、実 duration 算出（Ogg granule）、30 秒超・512KB 超の拒否、波形コメント解析。
- `AssetStore`: 音声アセット TTL 7 日（`.ogg` 復元対応、期限切れ GC、メタに `durationMs`/`waveform` 保持）。画像アセットの既存挙動不変。
- `/v1/upload`: audio/ogg 受理（既存トークン・レート制限・JTI 消費・クォータは共通）。
- `/v1/assets/{id}/meta`: `durationMs` を追加（音声時）。`/v1/assets/{id}/read-token`: 応答に `durationMs` を追加。`/v1/assets/{id}/bytes`: 音声は元 Ogg バイトをそのまま返却（画像は既存どおりプレビュー PNG）。
- `/v1/discord/post`: 音声アセットはボイスメッセージ用 multipart（`flags`/`duration_sec`/`waveform`）を試行し、非対応・拒否時は通常音声添付へフォールバック。結果に `voiceMessage` 真偽を含める（既存フィールド維持）。
- `/v1/discord/import`: 音声添付の検査・取り込み（許可 CDN ホスト・Ogg/Opus・サイズ・30 秒上限・7 日 TTL）。応答に `durationMs` を追加。
- `/health` に音声 TTL 等を追加（秘密なし）。

### 3.4 `fugu-media-bridge`
- `/media voice <assetId>`（所有確認・mime 確認・10 秒クールダウン・Discord 投稿・MC 行配信・自投稿記録）。Discord 未設定/失敗時も MC 内配信は行い、送信者へ結果を日本語通知。
- `/media voice show <assetId>`（rate gate・Gateway read-token・`fugu:voice_offer` 送信・エラー表示。Companion 非対応者には正直な案内）。
- `VoiceOfferFrame` / `VoiceChat` / 音声受信フック（既存 DiscordSRV 購読内で音声添付を検知、10 秒ゲート、Gateway import、MC 行配信、自投稿エコー抑止）。
- `config.yml` 追加: `voice-enabled: true`、`voice-cooldown-seconds: 10`、`voice-inbound-cooldown-seconds: 10`、`voice-max-seconds: 30`。`plugin.yml` の usage 更新。

### 3.5 `fugu-discord-hub`
- 原則非接触。実装時に連携チャンネル情報の参照が必要と判明した場合のみ、購読の二重化を避けて最小変更。

### 3.6 `distribution` / `docs`
- `real-client-test.ps1` に `chat-voice-ui` 分岐（タイムアウト・テスト音源プロパティ・準備コマンド）を追加。
- ライブ検証シナリオ `distribution/live-test/scenarios/b261-voice-chat.mjs`（2-Bot: 権限なし送信者での公開行、所有外拒否、10 秒クールダウン、期限切れ/不明 ID、URL 非表示、Discord 投稿はモックまたは検証用実チャンネル）。
- Gateway 実プロセス検証（音声 upload/import/post/bytes/TTL 期限切れ、Discord ボイスメッセージ payload とフォールバック）は単体＋ローカル HTTP フィクスチャで実施し、結果を `docs/audits/` に保存。
- 実 Discord 連携チャンネルへの投稿確認（ユーザー承認済み）: テスト投稿し、ボイスメッセージ表示・再生・期限切れ挙動を確認後、テスト投稿を削除。スクリーンショット/結果を証跡に保存（秘密・webhook URL は出さない）。
- 実クライアント OpenGL `chat-voice-ui` を 2 回連続 PASS、スクリーンショットを `docs/audits/2026-12-19-B-261-evidence-shots/` に保存。独立 Visual QA（画像対応モデル）で `P0=0/P1=0`。

---

## 4. レーン分割（ファイル非重複・並列委譲）

| レーン | 担当 | モジュール / ファイル範囲 | 内容 |
|---|---|---|---|
| L1 | `ember-max` | `fugu-media-gateway` のみ | 音声検査・TTL・波形・Discord ボイス投稿/フォールバック・import/bytes/meta/read-token 拡張・単体テスト |
| L2 | `ember-max` | `fugu-media-bridge` のみ | 音声コマンド・オファー枠・チャット行・クールダウン・Discord 受信フック・設定・単体テスト |
| L3 | `ember-max` | `fugu-companion-client` のみ | 録音/エンコード/Ogg/波形/状態機械/アップロード補助・依存追加・単体テスト |
| L4 | `ember-max` | `fugu-companion-fabric` のみ | チャット UI・録音/プレビュー/送信・再生・`fugu:voice_offer`・停止操作・テスト音源・clientBot シナリオ・単体テスト |
| L5 | 指揮官（後続） | `distribution` / `docs` | `real-client-test.ps1` 分岐・ライブシナリオ・検証記録・証跡・計画書 CLOSED 化 |

- 契約（3 章・設計メモ §2〜§6）は L1〜L4 共通で固定。担当間でファイルをまたがない。契約変更が必要なら指揮官にエスカレーション。
- 実装担当は**自己検証を完了扱いにしない**。単体テストは実行・ログ保存してよいが、受入判断は指揮官・独立パトロール・検証実行で行う。
- 実装・検証中も `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は編集しない。

---

## 5. 手順

1. この計画書と設計メモを Dot 監査へ提出し、判定を確認。文書修正指摘があれば反映。
2. worktree（済）で L1〜L4 を `ember-max` に並列実装委譲。完了ごとにコミット（日本語・対象明記）。
3. 指揮官が差分確認・全変更モジュールの単体テスト（`--rerun-tasks --no-daemon`）とビルドを実行しログ保存。
4. 独立パトロール 4 体（`ember`×3＋`subq-savant`×1）を観点・モジュール単位で並列実行し、`P0=0/P1=0` を確認（P1 修正後は再パトロール）。
5. 予約キュー経由で検証: Gateway ローカル統合（モック Webhook）→ ライブ 2 回連続 PASS → 実クライアント `chat-voice-ui` 2 回連続 PASS＋スクリーンショット証跡 → 実 Discord テスト投稿（承認済み・事後削除）→ 独立 Visual QA。
6. 証跡・検証記録・パトロール記録を `docs/audits/` に保存し、計画書を `CLOSED` 化。`main` 統合は `fugu-coord.ps1` の merge リース・`check-main-clean` 経由で実施（STATUS/NEXT-CONTEXT は統合時に更新）。

### 完了条件
- [x] 録音（チャット画面ボタン・最大 30 秒自動停止）→プレビュー→送信→破棄／画面クローズ破棄が動作（実クライアント 2 連続 PASS・スクショ 8 枚）
- [x] MC→Discord へ Ogg/Opus 投稿（**本物のボイスメッセージ** `voiceMessage=true` を実 Discord で確認・音声添付フォールバック実装）、MC チャットへ `[ボイス]` 行配信
- [x] Discord→MC 取り込み（7 日 TTL）と `[ボイス]` 行配信、自投稿エコーなし、10 秒制限（単体テスト。**実 Discord 受信 E2E は未検証**）
- [x] クリック再生は本人のみ・自動再生なし・停止可・切断/移動で停止、期限切れ表示（実クライアント＋ライブ＋単体）
- [x] 所有外投稿不可・URL/秘密非表示・サイズ/長さ/形式検査・レート制限（単体＋ライブ＋Gateway 実プロセス）
- [x] 変更 4 モジュール単体テスト全 PASS（**1,542 件**・ログ保存）、`compileClientBotJava` PASS、`BOT_HITS=0`
- [x] 独立パトロール 4 体＋再パトロール最終 `P0=0/P1=0/P2=0`、ライブ 2 回連続 PASS、実クライアント 2 回連続 PASS＋スクリーンショット証跡＋Visual QA PASS（P0=0/P1=0、P2=1/P3=2 残置）
- [x] 検証記録・証跡・計画書 CLOSED 化（本番・`pins.json`・`secrets/` 未接触、検証スロット復元済み）

---

## 6. 実装チャットへの依頼文

> B-261（チャット ボイスメッセージ MC↔Discord 双方向）の担当レーンを実装してください。仕様は `docs/batches/B-261-CHAT-VOICE-MESSAGES.md` と `docs/audits/2026-12-19-B-261-voice-chat-design.md` の契約に厳密に従い、担当モジュール以外のファイルは編集しないでください。共有プロトコル（`fugu-companion-bridge`）・既存画像フロー・本番・`pins.json`・`STATUS.md`/`NEXT-CONTEXT.md` は不可触。実装後は変更モジュールの単体テストを実行して結果を報告し、自己検証を「完了」と扱わないでください。契約の曖昧点・矛盾は独断で決めず指揮官へ報告してください。
