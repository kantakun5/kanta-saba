# B-168 — Discord チャット基盤改修＆動的サーバー絵文字（Wave 1 / Wave 2）

## 1. 状態

- **状態**: `CLOSED PASS（Wave 1・Wave 2 全実装・全検証 PASS）`
- **Wave 1 証跡**: 独立パトロール（`docs/audits/2026-12-06-B-168-wave1-patrol.md` — Round 2/3/4 PASS: P0=0/P1=0/P2=0）、単体テスト（`docs/audits/2026-12-06-B-168-wave1-gradle-test.log` — 22 suites / 121 tests / 0 failures、`COMPANION_HITS=0`）、実機ライブ検証（`docs/audits/2026-12-06-B-168-wave1-verification.md` — Round 4 PASS: 全 5 シナリオ 28/28 ステップ PASS、`b168-discord-chat-wave1` 2 回連続 PASS、`FuguDiscordHub` 起因エラー 0 件）
- **Wave 2 証跡**: 統合 5 モジュール単体テスト（`docs/audits/2026-12-06-B-168-wave2-gradle-test.log` — 106 suites / 479 tests / 0 failures / 0 skipped、`BOT_HITS=0` / `JIJ_BOT_HITS=0` / `COMPANION_HITS=0`）、独立パトロール Server R2（`docs/audits/2026-12-06-B-168-wave2-patrol-server.md` — PASS: P0=0/P1=0/P2=0）、独立パトロール Client R2/R3（`docs/audits/2026-12-06-B-168-wave2-patrol-client.md` — PASS: P0=0/P1=0/P2=0）、実クライアント OpenGL 検証 R2（`docs/audits/2026-12-06-B-168-wave2-verification.md` — `slot-3` `discord-emoji` 2 回連続 6/6 PASS、24/24 スロット READY、`animPixelDelta=1032`、ホバーツールチップ ACTIVE、`fuguErrors=0`）、独立マルチモーダル Visual QA R2（`docs/audits/2026-12-06-B-168-wave2-visual-qa.md` — PASS: P0=0/P1=0、R1 指摘 10/10 解消、証拠 6 枚 `docs/audits/2026-12-06-B-168-evidence-shots/`）
- **起票日**: 2026-12-06
- **ブランチ / Worktree**: `feat/b168-discord-chat-emoji`（`b168-discord-chat-emoji`）
- **関連設計正本**: `plans/01-DISCORD-HUB.md`（§5・§8）、`plans/INBOX.md`（`I-004`/`I-007`/`I-008`）、`plans/10-OPEN-QUESTIONS.md`（`D-042`/`D-067`/`D-068`）、`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` v2
- **ユーザー承認**: 2026-12-06 会話にて案 B＋動的サーバー絵文字（1〜6 の推奨仕様・数値すべて）承認済み

---

## 2. ゴール / 非ゴール

### ゴール

#### Wave 1（`fugu-discord-hub` 単体・並列競合ゼロ）
1. **D-068 連携チャット表示の完全実装＆本文非破壊化**
   - JDA（DiscordSRV 経由）からフレンド追加用 `username` を自動取得（`config.yml` の `discord-usernames` を優先上書き、数値 snowflake は全境界で絶対拒否、TTL 10 分キャッシュ＋リンク更新時無効化）。
   - Paper `AsyncChatEvent` の `ChatRenderer` でゲーム内表示を Adventure `Component` 化（連携済み: 白 `MC名` + 灰 `:Discord名:` + 白 ` 本文`、未連携: 白 `MC名: 本文`）。
   - レガシー `AsyncPlayerChatEvent.setMessage()` の書き換えを廃止し、DiscordSRV や他プラグインへ原文のまま渡す。`GameChatMessagePostProcessEvent`（`NORMAL` 優先度）で非 Webhook 時のみ D-068 形式を付与し、Webhook 時・未パッチ環境でも送信者名の二重表示を起こさない。
2. **D-067 チャット通知音の修復・永続化・Companion 連携**
   - MC→MC に加え、実 Discord→MC 受信時にも通知音を鳴らす（リンク済み本人がオンラインなら本人を除外、システムメッセージは鳴らさない、0.5 秒デバウンス）。
   - 通知音再生を必ず Paper メインスレッドへディスパッチし、非同期スレッドからの Bukkit API 呼び出しを撲滅する。
   - `/chatsound` の ON/OFF 設定を `plugins/FuguDiscordHub/chatsound-prefs.tsv` へ原子的永続化する。
   - `fugu:discord_emoji_s2c` を購読している Wave 2+ Companion クライアントには `fugu:notice_s2c`（`chat_sound`）を送信し、バニラ・旧 Companion へはサーバー側 `Sound.BLOCK_NOTE_BLOCK_PLING` にフォールバックする（二重鳴動防止・移行期無音防止）。
3. **Discord→MC 受信の堅牢化＆責務分離**
   - `DiscordSrvChatBridge`（旧 `DiscordSrvEmojiBridge`）を「観測・記録・通知音」と「絵文字変換」に分離し、`emoji-enabled: false` でも記録・`/fugudiscord catchup`・`/matome`・通知音が止まらないようにする。
   - `DiscordGuildMessagePostProcessEvent`（`NORMAL` 優先度）で `getMinecraftMessage()` の Adventure `Component` を直接 `replaceText` 変換し、クリック可能 URL・Hover・RGB ロール色・返信装飾を破壊しない。
   - Discord メッセージ ID による LRU 重複排除（256 件）を導入し、添付ファイル・スタンプ付き投稿での 2〜4 重記録・多重鳴動を防止する。
4. **サーバー絵文字カタログ基盤・`:x:` バグ修正・同期チャネル `FDE1`・`/emoji search`**
   - `EmojiCatalog` を **emoji ID 正本** へ刷新し、`available` 状態とロール制限 ID を保持。同名衝突時は ID 昇順で決定論的な別名（`name`, `name_2`, ...）を付与する。
   - `EmojiText` の正規表現バグを修正して `:x:` を正常変換できるようにし、組み込み Unicode 絵文字表を日常頻出系へ拡充（既存 26 種・`+1`/`-1` 完全互換）。
   - MC→Discord 送信時は送信者のロール制限／`available` を検査し、利用不可絵文字にはゼロ幅スペース `:\u200Bname:` を挿入して DiscordSRV `translateEmotes` の代理展開を抑止。同名衝突別名 `:name_2:` は他絵文字名と衝突しない `<a?:alias:id>` へ安全展開し、`guardMentions` で新規メンション混入を防止する。
   - ゲーム内チャット Component 中のカスタム絵文字へ `insertion="fugu_emoji:<id>:<alias>"` と `HoverEvent`（`:alias:`）を付与し、未対応クライアントでは `:alias:` がそのまま読める設計にする。
   - Companion 向け同期チャネル `fugu:discord_emoji_s2c`（`FDE1` v1・strict UTF-8・最大 256KB・Guild ID 非含有・画像バイナリ非含有）を実装し、参加時およびカタログ変更時に配信する。
   - `/emoji search <query>` / `/emoji list [page]` コマンドを追加（クリックでチャット欄に `:alias:` 挿入）。
5. **会話まとめ（`/matome`・自動まとめ）・ログ保存・リンク強制の安定化**
   - `ChatLog` / `LifeLog` をメモリキャッシュ＋単一バックグラウンド IO スレッドへの非同期追記＆閾値コンパクション化し、メインスレッド I/O をゼロにする（`onDisable` で安全フラッシュ）。
   - `AbsenceTracker` / `SummarySent` を tmp＋`ATOMIC_MOVE` 化し、保存失敗は `WARNING` ログ出力。
   - `SummaryCache` を単一スロットから最大 32 件の有界 LRU へ拡張。
   - `/matome` 失敗時に `SummaryRateLimit` のクールダウン消費を取り消し、即再試行可能にする。
   - `SummaryPrompt` のモデル出力から `§` と制御文字を除去。
   - `link-required: true` で DiscordSRV 遅延 attach 時に既オンラインプレイヤーを再評価する（`04-discord-media-companion.md` #1）。
   - `DiscordSrvPresenceLookup` で `getMainGuild()` を優先参照し、ポーリングの JDA 照会を非同期化する。
   - プレイヤー向け文言（`/chatsound`・リンク猶予／キック・競合通知・`/emoji`）を `HubTexts` に日本語統一。

#### Wave 2（`fugu-media-gateway` / `fugu-media-bridge` / `fugu-companion-client` / `fugu-companion-fabric`）
1. **MediaGateway 動的サーバー絵文字配信＆GIF 防御**
   - `POST /v1/emoji/catalog`（loopback + `X-Fugu-Media-Secret`）でサーバー許可絵文字 ID 一覧を同期。
   - `GET /v1/emoji/{id}?anim=1`（`Authorization: Bearer <media-grant>`）で許可済み ID のみ Discord CDN から初回取得し、64×64 PNG または `AnimPng`（最大 15 FPS / 32 フレーム）へ安全変換・ディスクキャッシュ配信（`ETag` 対応）。
   - `GifPreview` の各フレーム単体寸法検査を追加（巨大フレームによる OOM 防止・総点検 #2）。
   - `PREVIEW_GATE.tryAcquire()` を `consumeJti()` より前へ移動し、BUSY 時のトークン空消費を防止（総点検 #5）。
2. **MediaBridge 不備修正**
   - `/media discord` の自己エコー防止を `B-108` 以降のキャプション形式に合わせて修復（Webhook 自己投稿の二重 `[画像]` 抑止）。
   - DiscordSRV 購読を定期リトライ化し、遅延起動時の取りこぼしを解消。
   - `complete`→`discord` 順序競合の解消（`complete` 完了連携または安全な待機）。
3. **Companion 動的サーバー絵文字描画・入力 UX・通知音・サムネ競合修正**
   - `fugu:discord_emoji_s2c`（`FDE1` v1）受信・状態保持＋MediaGateway からの非同期取得・デコード・上限付きキャッシュ（メモリ 256 件 / ディスク 32MB）。
   - `ChatComponent` でのインライン絵文字描画（1 行高さ 9〜10px 相当の正方形、静画＋アニメ既定 ON、上限 15 FPS・最大 32 フレーム、`reduceMotion`／OFF 設定時は静止画または `:name:`、ホバー `:name:` 表示、失敗時 `:name:` フォールバック）。
   - `ChatScreen` に `:name:` オートコンプリートと純正石 UI（`MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠・非ネオン）の絵文字ピッカー（6 列グリッド・検索・最近使った枠）を追加。
   - D-067 `ChatSoundCue`（`fugu:notice_s2c` `chat_sound`）の実再生を実装。
   - `InlineThumbs` の同時クリック `TOKEN_REPLAY` 修正（総点検 #3）および遅延 offer 誤オープン修正（総点検 #5）。

### 非ゴール
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・本番プレイヤー DB・秘密ファイルへの変更。
- DiscordSRV のチャット配送自体の置き換え。
- 外部クライアントから Discord CDN への直接通信。
- `companion-required: true` への変更（`false` 維持）。
- 作業ブランチ上での `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 編集（`main` マージ時のみ更新）。

---

## 3. ロックした判断（変えないこと・契約・互換性）

| 項目 | 決定・契約 |
|---|---|
| 絵文字描画サイズ・上限 | チャット 1 行高さ（9〜10px 相当の正方形・Gateway 64×64px）、アニメ既定 ON、上限 15 FPS / 32 フレーム、クライアント LRU メモリ 256 件 / ディスク 32MB |
| 同期チャネル契約 | `fugu:discord_emoji_s2c`（ヘッダ 5B: Magic `0x46444531` `FDE1` + version `1`、本文: strict UTF-8 JSON、最大 262,144B）。Guild ID・画像バイナリ・CDN URL・秘密値は絶対非含有 |
| 通知音移行互換 | `fugu:discord_emoji_s2c` 購読済みクライアントは `fugu:notice_s2c` (`chat_sound`)、未購読（バニラ・旧 Companion）は Paper 側 `BLOCK_NOTE_BLOCK_PLING` |
| D-068 識別子規則 | フレンド追加用 `username` のみ表示（サーバニック・表示名・数値 snowflake は出さない） |
| D-067 通知音規則 | 他人発言（MC＋Discord）のみ鳴動。自分・システムは鳴らさない。既定 ON、0.5 秒間引き、`/chatsound` 永続化 |
| UI デザイン | Companion 絵文字ピッカーは `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` v2（`/menu` 準拠・非ネオン・`McUiPalette`/`McGuiChrome`）に厳密準拠 |
| セキュリティ境界 | Paper JVM は画像バイナリを扱わない。MediaGateway の `/v1/emoji/{id}` は Paper 同期済み許可カタログ ID のみ応答（オープンプロキシ禁止） |
| 既存プロトコル互換 | `HelloC2S (0.1.0)`・`fugu:media_offer`・`fugu:media_config`・`FCS1`/`FCI1`/`FCM1`/`FCA1`/`FCT1`/`FCR1`/`FSH1`/`FSA1`/`FRH1`/`FMK1`/`FMA1`/`FMN1` は無変更 |

---

## 4. 手順 / レーン分割

### Wave 1（先行着手・`fugu-discord-hub` 単独）
- **Lane 1A（爆速実装係 / Gemini 4 Hydrogen）**: `chat/*`（`LinkedChatFormatter`, `MinecraftChatListener`, `DiscordUsernameResolver`, `ChatSoundService`, `EmojiCatalog`, `JdaEmojiCatalogLoader`, `EmojiText`, `DiscordEmojiWireCodec`, `DiscordSrvEmojiBridge`, `EmojiCommand`）＋単体テスト
- **Lane 1B（爆速実装係 / Gemini 4 Hydrogen）**: `summary/*`・`link/*`・`identity/*`・`presence/*`・`HubTexts`（非同期 `ChatLog`/`LifeLog`、原子的 `AbsenceTracker`/`SummarySent`、LRU `SummaryCache`、失敗時レート返却、`§` 除去、遅延 attach オンライン再評価、`getMainGuild()` 優先、日本語化）＋単体テスト
- **Lane 1C（爆速実装係 / Gemini 4 Hydrogen）**: `FuguDiscordHubPlugin`・`plugin.yml`・`config.yml`・`build.gradle.kts`・`apply-discordsrv-chat-formats.ps1`・ライブテストシナリオ `b168-discord-chat-wave1.mjs` の統合結線
- **Wave 1 独立パトロール（Gemini 4 Neon）**: 全差分・スレッド安全性・バイナリ/ワイヤ整合・セキュリティ境界・回帰監査 → `docs/audits/2026-12-06-B-168-wave1-patrol.md`
- **Wave 1 検証**: `:fugu-discord-hub:test` 全 PASS、予約スロットでステージ配備＆ライブテスト（`b168-discord-chat-wave1` 2 連続 PASS ＋ `discord-emoji` / `chat-summary` / `chat-summary-sources` 回帰 PASS）→ `docs/audits/2026-12-06-B-168-wave1-verification.md`

### Wave 2（他レーン統合確認後に着手・4 モジュール横断）
- 着手前に `fugu-coord.ps1 status` で `B-158` / `B-164` / `B-165` の統合状況を確認し、最新 `main` ベースでレーン登録して着手。
- **Lane 2A**: `fugu-media-gateway`（`/v1/emoji/catalog`・`/v1/emoji/{id}`・64×64 PNG/AnimPng キャッシュ・`GifPreview` フレーム寸法検査・`PREVIEW_GATE` 先判定）＋単体テスト
- **Lane 2B**: `fugu-media-bridge`（自己エコー防止修復・DiscordSRV 定期再購読・`complete→discord` 競合解消・`FuguDiscordHub` との絵文字カタログ同期ブリッジ）＋単体テスト
- **Lane 2C**: `fugu-companion-client` + `fugu-companion-fabric`（`FDE1` コーデック/状態・Gateway 取得＆LRU メモリ/ディスクキャッシュ・チャット内インライン描画・`:name:` 補完・純正石 UI 絵文字ピッカー・D-067 通知音再生・`InlineThumbs` `TOKEN_REPLAY`/遅延 offer 修正・`clientBot` 検証シナリオ）＋単体テスト（`BOT_HITS=0`）
- **Wave 2 独立パトロール（Gemini 4 Neon）＆実クライアント OpenGL 2 連続 PASS（スクショ証拠＋独立 Visual QA）** → `docs/audits/2026-12-06-B-168-wave2-patrol.md` / `verification.md` / `visual-qa.md`

---

## 5. 完了条件

### Wave 1 完了条件
- [x] `:fugu-discord-hub:test` 全 PASS（テストログを `docs/audits/2026-12-06-B-168-wave1-gradle-test.log` へ保存 — 22 suites / 121 tests / 0 failures）
- [x] 独立パトロール（Gemini 4 Neon）で P0/P1 = 0 合格（`docs/audits/2026-12-06-B-168-wave1-patrol.md` — R2/R3/R4 PASS: P0=0/P1=0/P2=0）
- [x] 検証スロットで `b168-discord-chat-wave1` 2 回連続 PASS＋既存 `discord-emoji` / `chat-summary` / `chat-summary-sources` 回帰 PASS（`docs/audits/2026-12-06-B-168-wave1-verification.md` — R4 全 5 シナリオ 28/28 ステップ PASS、`FuguDiscordHub` 起因エラー 0 件）
- [x] 本番サーバー・本番 DB・秘密ファイル未変更

### Wave 2 完了条件
- [x] 対象 5 モジュール単体テスト全 PASS（`docs/audits/2026-12-06-B-168-wave2-gradle-test.log` — 106 suites / 479 tests / 0 failures、Companion 本番 JAR への `clientBot` 混入 `BOT_HITS=0` / `JIJ_BOT_HITS=0`、サーバー JAR `COMPANION_HITS=0`）
- [x] 独立パトロール（Gemini 4 Neon）で P0/P1 = 0 合格（Server R2 `docs/audits/2026-12-06-B-168-wave2-patrol-server.md`・Client R2/R3 `docs/audits/2026-12-06-B-168-wave2-patrol-client.md` いずれも P0=0/P1=0/P2=0）
- [x] 実クライアント OpenGL 検証 2 回連続 PASS（`docs/audits/2026-12-06-B-168-wave2-verification.md` — R2 `slot-3` 2 連続 6/6 PASS、スクリーンショット 6 枚＋JSON を `docs/audits/2026-12-06-B-168-evidence-shots/` へ保存＋独立マルチモーダル Visual QA R2 `docs/audits/2026-12-06-B-168-wave2-visual-qa.md` PASS: P0=0/P1=0）
- [x] 本番サーバー・`pins.json`・本番 DB・秘密ファイル未変更
