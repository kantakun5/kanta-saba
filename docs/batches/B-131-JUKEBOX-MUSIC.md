# B-131 — 音楽ジュークボックスプラグイン（FuguJukebox + FuguCompanion + FuguMediaGateway + Cloudflare Tunnel）

- 作成: 2026-11-30
- 状態: **CLOSED（自動検証 2 連続 PASS＋Cloudflare Tunnel 移行完了・人間実クライアント目視確認未実施）** → 検証台帳: [B-131-VERIFICATION.md](../audits/B-131-VERIFICATION.md)
- 対象環境: Paper 26.2-87 / Fabric 26.2 / Java 25
- 置換対象: 検証サーバー `26.2` の旧試作 `JukeboxMusic-0.1.0.jar` および `jukebox-companion-0.1.0.jar`

---

## 1. 確定アーキテクチャ方針（ユーザー承認済み 2026-11-30）

1. **サーバー側**: モノレポ内モジュール **`fugu-jukebox-core`**（純 Java 25、Bukkit/Minecraft 非依存）＋ **`fugu-jukebox`**（Paper 26.2 プラグイン `FuguJukebox.jar`）として正式実装し、旧試作 `JukeboxMusic-0.1.0.jar` を置換する。
2. **クライアント MOD**: 既存の **`FuguCompanion`**（`fugu-companion-fabric`）へ統合し、`fugu-jukebox-core` と純 Java Opus デコーダ（`org.concentus:Concentus:1.0.2`）を同梱する（プレイヤーは 1 つの MOD で全機能を利用可能）。
3. **HTTP ストリーミング配信**: 既存の **`FuguMediaGateway`**（`:8787`）へ署名付き Range 対応エンドポイント `/v1/jukebox/audio/{hash}`・`/v1/jukebox/cover/{hash}` を統合する（`FuguMediaBridge` の `gateway-base-url` 1 行切替＋ローカル接続 `127.0.0.1` 自動短絡をそのまま共有）。単独開発・自動テスト用に `fugu-jukebox` 内蔵 HTTP フォールバックも設定で選択可能とする。
4. **最終工程（Phase 5）— Cloudflare Tunnel 移行**: Minecraft ゲーム本体（`atoms-buy.tun.ply.gg`、Tokyo1 11〜18ms）は `playit` を維持したまま、HTTP メディア配信（`FuguMediaGateway :8787` — チャット画像・Soundboard パック・Jukebox 音声/カバーアート）を `C:\fugu-work\tools\cloudflared.exe`（UAC 不要・ユーザー空間実行）による **Cloudflare Tunnel（東京エッジ HTTPS）** へ移行する。

---

## 2. 全 17 要件と詳細設計仕様

| # | 要件 | 実装仕様 |
|---|---|---|
| 1 | yt-dlp URL 取り込み＆アルバム化・事後編集 | 単曲 URL → `Track`、再生リスト URL → `Album` 自動生成。取り込み済みの曲から後からアルバム作成・曲追加・削除・曲順変更・改名可能。コンテンツハッシュ重複排除。 |
| 2 | 公式カバーアート Web 検索＋サムネフォールバック | 4 段階パイプライン: Step 0 yt-dlp 公式正方形 (`\|w-h\|/max<=0.05`, `>=300px`) → Step 1 iTunes Search API (`JP`→`US`, `600x600bb`, 3.5s レート制御) → Step 2 MusicBrainz v2 (`1.1s/req`, `User-Agent`) + Cover Art Archive (`front-500`) → Step 3 動画サムネ。`歌ってみた/cover/remix/nightcore/arranged/MAD/作業用BGM` は自動 Web 検索スキップ（手動再検索のみ許可）。曲長差 `<= 8s` + 正規化類似度ゲート + SSRF 遮断 + 512×512 PNG キャッシュ。 |
| 3 | 細密 10 バンド EQ（8 デフォルト・Copy-on-Write・他人専用 EQ・再生者 EQ バイパス） | 10 バンド（32, 64, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz）、`-12..+12 dB`（0.5dB 刻み）、プリアンプ `-6..+6 dB`、各バンド Q 値（0.3〜4.0）＆フィルタ種別（LowShelf/Peaking/HighShelf）、ソフトリミッタ内蔵。8 種の不変デフォルトプロファイル（`Flat`, `Bass Boost`, `Vocal Clear`, `Lo-Fi Warm`, `Club / EDM`, `Acoustic`, `Treble Sparkle`, `Late Night`）。デフォルトを 1 箇所でも編集した瞬間に自動コピー保存＆アクティブ化（Copy-on-Write）。他人ジュークボックス用 EQ は未編集時は自分の EQ を継承し、1 度でも編集すると `othersOverrideEnabled=true` として永続適用（リセット可）。`bypassEmitterEq` トグルで再生者 EQ をバイパス／尊重を即時切替。 |
| 4 | 背負いジュークボックス | 設置ジュークボックスを背負って移動しながら再生継続。背中追従 `ItemDisplay`＋上部回転ジャケット＋実座標 3D 追従。死亡・ログアウト・ワールド移動・アイテム投棄/移動で複製・消失ゼロの原子的回収・復元。 |
| 5 | モブのヘドバン（既定 ON・切替可） | 既定 ON（オーナー別 ON/OFF 切替）。`.viz` の実音ビート配列に同期して周囲 24m・最大 32 体の通常モブが首振り＋軽いホップ。他プラグイン非干渉（プレイヤー・ボス・NPC/無敵/NoAI・`fugu-villager-bridge`・`fugu-rpg` ボス・`fugu-raid` モブ・空中/騎乗/就寝中を除外、落下ダメージゼロ）。 |
| 6 | 高音質ステレオ再生＋3D 空間化 | `yt-dlp` + `ffmpeg` → `Ogg Opus 192kbps / 48kHz Stereo`（設定で `128k`/`256k`/`FLAC`・任意 `-14 LUFS` 正規化）→ HTTP Range プログレッシブ配信（先頭 ~64KB で即再生開始）＋クライアント LRU ディスクキャッシュ（512MB）→ `Concentus` 純 Java デコード → 48kHz float 10 バンド Biquad EQ → 距離減衰（最大 48m）＋頭部向きベースステレオパン/クロスフィード → `AL_FORMAT_STEREO16` OpenAL 出力。 |
| 7 | ワールド内回転ジャケット＋曲名・アーティスト名 | ジュークボックス上部（`+1.35m`）に正方形ジャケットが滑らかに回転し、曲名・アーティスト名を表示。MOD 導入者は実ジャケットテクスチャ 3D クワッド描画（`LevelRenderEvents`）、MOD 未導入者へは `ItemDisplay`＋`TextDisplay` フォールバック。 |
| 8 | Minecraft オーディオ設定画面との 2 系統音量双方向完全同期 | `SoundOptionsScreenMixin` で Minecraft 26.2 オーディオ設定画面へ直接「自分のジュークボックス」「他人のジュークボックス」の 2 本の `OptionInstance<Double>` スライダーを注入。`VolumeSyncStore`（再入防止ガード付き）により、オーディオ設定画面・Jukebox UI・音量キーバインド・`/jb volume`・サーバー永続設定が常に双方向一致。 |
| 9 | 5 種キーバインド（Controls 登録） | 再生/停止、次の曲、前の曲、音量アップ、音量ダウン（カテゴリ: ジュークボックス）。 |
| 10 | 操作系（Ctrl+Shift+右/左クリック＋ホットバー空きチェック） | 設置ジュークボックスに `Ctrl+Shift+右クリック` → Notion 設定画面を開く（フォールバック `/jb ui`）。`Ctrl+Shift+左クリック` → 背負い／降ろし切替。背負う際、ホットバー（0〜8）に空きが無ければ背負わず **`「ホットバーを開けてください」`** を表示。 |
| 11 | 画面中央左 HUD | ミニジャケット・曲名・アーティスト名・再生進捗バー・16 本リアルタイムビジュアライザー・聴取元バッジ（自分／他人名＋1 クリック取得アクション）。 |
| 12 | Notion ホワイト UI 統一 | `distribution/patchnotes-site/DESIGN.md` 準拠（キャンバス `#f6f5f4`、カード `#ffffff`、インク `#1a1a1a`、補助 `#757575`、罫線 `#e5e3df`、アクセント `#0075de`、スカイ `#e6f3fe`、成功 `#1aae39`、警告 `#dd5b00`、危険 `#e03e3e`、カード角丸 12px、HUD `rgba(255,255,255,0.92)`）。 |
| 13 | バニラレコード割り込み＋聞き手 EQ 適用 | yt-dlp 再生中にバニラレコードを挿入すると yt-dlp を一時停止・退避してレコード再生へ移行。`FuguCompanion` の `SoundEngineMixin` が該当座標の `SoundSource.RECORDS` をフックし、クライアント側ローカル `.ogg` を `JOrbisAudioStream` でデコードして 10 バンド EQ＋2 系統音量同期 OpenAL DSP へ流す（著作権音源をサーバー保存しない）。バニラ勢は通常のレコード音を聴取。取り出し/終了で yt-dlp を再開可能。 |
| 14 | バニラレコード単体通常再生 | yt-dlp 非再生時のバニラレコード挿入は 100% バニラ標準動作のまま無干渉で再生。 |
| 15 | TAB 聴取ステータス反映（非再生者含む） | 自分が流していなくても他人のジュークボックスを聴取していれば `ListeningRosterService` に登録。`PlaceholderAPI` 拡張（`%fugujukebox_listening%`, `%fugujukebox_track%`, `%fugujukebox_artist%`, `%fugujukebox_owner%`, `%fugujukebox_tab_badge%`）で全プレイヤーの TAB へ反映＋`FuguCompanion` の `PlayerTabOverlayMixin` でプレイヤー名横にミニジャケット＋8 本ミニビジュアライザーチップを描画。 |
| 16 | サーバー解析主導リアルタイムビジュアライザー | 取り込み時に `ffmpeg` 22050Hz mono PCM パイプから純 Java 1024 点 Hann 窓 16 バンド対数 FFT（20Hz＝50ms 刻み）＋スペクトルフラックス・ビート/BPM 検出を実行し `<hash>.viz`（CRC32 付き、19.2KB/分）を保存。再生時は 10Hz で +150ms（3〜4 フレーム）先読みバンドル（~0.8KB/s）を配信し、クライアントが OpenAL 実再生時計 `audioClockMs` と照合＋60fps アタック/リリース補間＋有効 EQ 曲線乗算して描画。 |
| 17 | 他人の再生中の曲を取得 | HUD / TAB / 設定 UI「周囲の再生中」/ `/jb grab [player]` から 1 クリックで他人の曲を自分のライブラリへコピー追加＆即再生可能（サーバー上の音声・カバー・`.viz` ハッシュ共有により再ダウンロード 0 秒）。 |

---

## 3. モジュール構成と依存関係

- `fugu-jukebox-core`（純 Java 25・JUnit 5）
  - 依存: `com.google.code.gson:gson` または `jackson-databind` ではなく軽量ゼロ依存 JSON コーデック＋`org.concentus:Concentus:1.0.2`（Pure Java Opus デコーダ）
  - 担当: データモデル（`Track`, `Album`, `EqBand`, `EqProfile`, `DefaultEqProfiles`, `PlayerJukeboxSettings`, `VolumeState`, `ListeningEntry`）、プロトコルエンコーダ/デコーダ（`JukeboxProtocol`）、`.viz` バイナリコーデック（`VizFile`）、16 バンド FFT＆ビート解析（`ServerFftAnalyzer`）、カバーアート照合・ノイズ除去（`CoverArtMatcher`）、EQ ポリシー状態機械（`EqPolicy`）、音量同期状態機械（`VolumeSyncModel`）、10 バンド Biquad EQ＋ソフトリミッタ（`ParametricEqProcessor`）、ステレオ維持 3D 空間化（`StereoSpatializer`）、Ogg Opus デコーダ（`OggOpusDecoder`）、HMAC トークン署名・検証（`JukeboxToken`）、SSRF URL 検証（`UrlSafety`）。
- `fugu-jukebox`（Paper 26.2 プラグイン `FuguJukebox.jar`）
  - 依存: `fugu-jukebox-core`, `paper-api` (`compileOnly`), `PlaceholderAPI`（反射フックで任意依存、ビルド時外部リポ不要）
  - 担当: `YtDlpIngestService`, `CoverArtService`, `LibraryStore`, `PlaybackManager`, `BackpackService`, `MobHeadbangService`, `WorldHologramService`, `ListeningRosterService`, `TabAndPlaceholderHook`, `JukeboxPluginChannel`, `StandaloneMediaServer`（フォールバック）, `JukeboxCommand` (`/jukebox`, `/jb`), `JukeboxFallbackGui`（MOD 未導入者向けチェスト GUI）。
- `fugu-media-gateway`（既存モジュール拡張）
  - 追加 CLI オプション: `--jukebox-root <path>`（既定: 未設定時は無効または指定ディレクトリ）
  - 追加エンドポイント: `GET /v1/jukebox/audio/{hash}`（`Range` / `206 Partial Content` / `Accept-Ranges: bytes` / `Content-Type: audio/ogg` or `audio/flac` / `Cache-Control: private, no-store`）、`GET /v1/jukebox/cover/{hash}`（`Content-Type: image/png` / `Cache-Control: private, no-store`）。認証は `Authorization: Bearer <token>` または `?token=<token>` の短命 HMAC-SHA256 トークン（`aud="jukebox-read"`, `hash`, `sub`, `dep`, `exp`、定数時間検証）。ハッシュは `^[a-f0-9]{64}$` 厳格一致でパストラバーサル完全遮断。
- `fugu-companion-fabric`（既存モジュール統合）
  - 依存追加: `implementation(project(":fugu-jukebox-core"))`, `include(project(":fugu-jukebox-core"))`, `implementation("org.concentus:Concentus:1.0.2")`, `include("org.concentus:Concentus:1.0.2")`
  - 追加 Mixin（`fugu-companion.client.mixins.json`）:
    1. `SoundOptionsScreenMixin`: `SoundOptionsScreen#addOptions` 末尾へ 2 本の `OptionInstance<Double>` スライダー注入
    2. `SoundEngineMixin`: `SoundEngine#play(SoundInstance)` で割り込み中バニラレコードのみフックしローカル `.ogg` を `JOrbisAudioStream` → 10 バンド EQ OpenAL へ迂回
    3. `PlayerTabOverlayMixin`: `PlayerTabOverlay#extractPingIcon` で聴取中プレイヤーへミニジャケット＋8 本ビジュアライザーチップ描画
  - 追加クライアント実装: `JukeboxClientMod`, `JukeboxNetworking`, `JukeboxVolumeSync`, `JukeboxAudioEngine`（Progressive HTTP Range + LRU ディスクキャッシュ + Concentus + EQ + StereoSpatializer + OpenAL `AL_FORMAT_STEREO16`）, `JukeboxNowPlayingHud`（中央左 Notion ホワイト HUD）, `JukeboxSettingsScreen`（Notion ホワイト 4 タブ設定画面）, `JukeboxWorldCoverRenderer`（`LevelRenderEvents` 3D 回転ジャケット）, `JukeboxInteractionHandler`（`Ctrl+Shift+右/左クリック`＋5 キーバインド）。

---

## 4. プラグインチャンネルプロトコル契約（`fugu:jb_s2c` / `fugu:jb_c2s`）

- チャンネル名: `fugu:jb_s2c`（Server → Client）、`fugu:jb_c2s`（Client → Server）
- 最大フレームサイズ: 32,768 bytes（超えるライブラリ一覧はページング分割送信）
- エンベロープ形式: UTF-8 JSON（`{"v":1,"op":"...",...}`）＋高頻度ビジュアライザーのみコンパクトバイナリフレーム（先頭マジック `0x4A 0x56` = `'J','V'`、1 フレーム 16 byte × 3〜4 フレーム ≒ 80 byte）
- 主要 S2C オペレーション:
  - `HELLO_ACK`: サーバー設定（`mediaBaseUrl`, `gatewayMode`, `capabilities`）＋初期 `PlayerJukeboxSettings`（音量 2 系統・EQ プロファイル一覧・他人専用 EQ・バイパス・ヘドバン設定）
  - `SESSION_UPSERT` / `SESSION_STOP`: 再生セッション情報（`sessionId`, `ownerUuid`, `ownerName`, `mode=PLACED|BACKPACK|VANILLA_DISC`, `world`, `x/y/z`, `trackMeta`, `audioUrl`, `coverUrl`, `token`, `startedAtServerMs`, `paused`, `positionMs`, `emitterEq`）
  - `VIZ_BUNDLE`（バイナリ）: 10Hz +150ms 先読み 16 バンドフレーム＋ビート強度
  - `LIBRARY_PAGE`: プレイヤーの曲・アルバム一覧（ページング）
  - `NEARBY_PLAYING`: 周囲の他人が再生中のセッション一覧（Grab 対象）
  - `TAB_ROSTER`: 全聴取中プレイヤー一覧（UUID・曲名・カバーハッシュ・トークン・8 本簡易エネルギー）
  - `SETTINGS_SYNC`: 音量・EQ・ヘドバン設定のサーバー確定値
  - `OPEN_UI`: 指定ジュークボックス（設置/背負い）の設定画面を開く命令
  - `INGEST_STATUS`: 取り込み進捗（`QUEUED/DOWNLOADING/ANALYZING/COVER_SEARCH/DONE/ERROR`）
  - `TOAST`: ユーザー通知（例: `「ホットバーを開けてください」`）
- 主要 C2S オペレーション:
  - `HELLO`: クライアント能力通知（`fugu-companion` Jukebox v1 対応）
  - `INTERACT_JUKEBOX`: `Ctrl+Shift+右/左クリック` 通知（`action=OPEN_UI|TOGGLE_BACKPACK`, `world`, `x/y/z` — サーバー側で距離・権限・ブロック種別・ホットバー空きを厳格再検証）
  - `KEY_ACTION`: `PLAY_PAUSE|NEXT|PREV|VOL_UP|VOL_DOWN`
  - `INGEST_URL`: URL 取り込み要求
  - `PLAY_TRACK` / `PLAY_ALBUM` / `STOP` / `SEEK` / `ALBUM_MUTATE`（作成/追加/削除/並替/改名）
  - `EQ_UPDATE`（プロファイル保存・Copy-on-Write・他人専用 EQ 編集/リセット・バイパス切替・削除）
  - `VOLUME_UPDATE`（`ownVolume`, `othersVolume`, `seq`）
  - `HEADBANG_TOGGLE` / `COVER_REFETCH` / `GRAB_TRACK` / `REQUEST_LIBRARY`

---

## 5. セキュリティ・安全性・非干渉不変条件

1. **コマンドインジェクション完全防止**: `yt-dlp` / `ffmpeg` は必ず `ProcessBuilder(List<String>)` で直接実行（`cmd.exe`/`powershell` 不使用）。URL 前には `--` を必ず配置し、`https://` または `http://` のみ許可。改行・制御文字・`-` 始まり文字列を拒否。
2. **SSRF 遮断**: URL 取り込み・カバーアート取得の双方で、DNS 解決後の全 IP が loopback (`127.0.0.0/8`, `::1`)・private (`10/8`, `172.16/12`, `192.168/16`, `fc00::/7`)・link-local (`169.254/16`, `fe80::/10`)・multicast・unspecified でないことをリダイレクト各ホップで再検証。
3. **リソース枯渇防御**: 同時取り込み数上限 `2`、プレイヤー別レート制限（3 回/分）、最大曲長 `1800s`、最大プレイリスト曲数 `50`、プロセス強制タイムアウト（単曲 180s / プレイリスト 600s、子プロセス含め `destroyForcibly`）、総キャッシュ容量上限（設定可能、既定 4GB）。
4. **HTTP Range & トークン安全性**: ハッシュは `^[a-f0-9]{64}$` 厳格一致、`Path.normalize()`＋親ディレクトリ包含確認、HMAC-SHA256 短命トークン（定数時間比較、有効期限 15 分、再生中は自動更新）、`Cache-Control: private, no-store`、Range リクエストは単一レンジ上限 2MB/応答でストリーミング送出しヒープ枯渇を防止。
5. **背負いアイテム複製・消失ゼロ**: 背負いアイテムは PDC (`fugu_jukebox_backpack=1`, `session_id`) で識別。ドロップ・チェスト/ホッパー移動・クラフト・オフハンド移動をキャンセル。死亡時はアイテムをドロップせず即座にインベントリ外から安全回収してセッション停止。ログアウト・サーバー停止時も自動回収し、設置ブロック重複・消失を起こさない。
6. **非ゴール・保護領域**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、秘密ファイル（`*.secret`, `secrets/`, `ai-worker/`）、プレイヤー DB、`playerdata`、`bags.yml`、`distribution/resourcepack/FuguGachaTickets.zip` は一切変更しない。

---

## 7. Round 1 パトロール指摘（JB-01〜JB-16）の設計反映

- **JB-01 [P0] Egress 隔離・SSRF**: `SafeEgressProxy`（`127.0.0.1:0` 専用 HTTP/CONNECT プロキシ）を `yt-dlp --proxy` へ強制し、全接続・リダイレクト・extractor 派生 URL で DNS 解決結果の全 IP（loopback/private/link-local/CGNAT/metadata/IPv4-mapped IPv6/非標準表記）を検証し接続先 IP を固定（DNS Rebinding 遮断）。デフォルトドメイン allowlist＋`--ignore-config --no-exec --no-cookies --proto https,http`。単曲 (`--no-playlist`) とプレイリスト (`--flat-playlist --playlist-end 50` 展開後全 entry 再検証) を分離。`ffmpeg` には `-protocol_whitelist file,pipe -nostdin` で検証済みローカルファイルのみ渡す。子プロセス環境変数は最小限に絞り秘密を含めない。
- **JB-02 [P0] 背負い Exactly-Once 正本**: サーバー正本 `JukeboxRegistry`（個体 UUID `instanceId`, `ownerUuid`, `PLACED|CARRIED|RECOVERY|CONSUMED`, 単調 `version`）を crash-atomic 保存後にワールド/インベントリを更新。PDC は `instanceId`/`version`/`nonce` の写し＋`maxStackSize=1`。pickup/place/break/death(`keepInventory` 両経路)/respawn/logout/world-change/shutdown/creative-clone/container/hopper/chunk-unload を `instanceId` 単位で直列冪等処理。他人の設置ブロック破壊・Ctrl+Shift・操作は所有者/管理者権限で拒否。
- **JB-03 [P1] 子孫プロセス強制停止＆実書込 Quota**: `ProcessHandle.descendants()` 再帰強制終了＋Windows `taskkill /F /T /PID` フォールバック、stdout/stderr 有界別スレッド drain（上限 64KB）、wall-clock・queue wait 期限、`QuotaManager`（job/user/全体＋temp 込み予約）、起動時 stale temp 掃除。
- **JB-04 / JB-15 [P1/P2] Gateway スレッド分離＆公平制限**: `MediaGatewayMain` を `controlExecutor`（`/health`, `/v1/token`, `/v1/inspect`, `/v1/discord/*`）と `streamExecutor`（`/v1/jukebox/*`, `/packs/*`, `/v1/upload`, `/v1/assets/*/bytes`、Queue 満杯時は `503 + Retry-After` 返却）へ分離。Jukebox は subject 別同時数上限 (3)＋全体上限 (16)＋subject 別レートバケットで公平制御。
- **JB-05 [P1] Header-Only 認証＆個別トークン**: `?token=` を廃止し `Authorization: Bearer` のみ受理。`HMAC(secret, "fugu-jukebox-read-v1")` で upload 鍵と暗号学的分離。トークンは `sub`/`aud=jukebox-read`/`dep`/`hash`/`kind=audio|cover`/`exp`（15 分 TTL、10 分毎個別更新）へ束縛。`TAB_ROSTER` にはトークン/署名 URL を一切載せず、必要時に本人宛て `REQUEST_COVER_TOKEN` で個別発行。ログへ秘密/トークン/URL クエリを一切出力しない。
- **JB-06 [P1] 厳密 Range & Symlink/TOCTOU 防御**: `RangeParser` で単一レンジのみ受理（416 `Content-Range: bytes */size`、空ファイル/overflow/suffix=0/複数レンジ拒否、2MB チャンク上限整合、`If-Range` 不一致時の無制限 200 禁止）。64 hex＋`NOFOLLOW_LINKS`＋`toRealPath` 包含確認＋オープン済み `FileChannel.size()` 基準送出。
- **JB-07 [P1] Tunnel 公開面分離＆キャッシュ抑止**: Cloudflare Tunnel ingress で公開パスのみ許可し control-secret 専用面を遮断。Jukebox 応答へ `Cache-Control: private, no-store`, `CDN-Cache-Control: no-store`, `Cloudflare-CDN-Cache-Control: no-store`, `X-Content-Type-Options: nosniff` を付与。クライアントはクロスオリジンリダイレクトや非許可スキームへ `Authorization` を転送しない。
- **JB-08 / JB-09 [P1] EQ 状態機械＆Biquad 安定化**: 全 EQ 変更は不変オブジェクト＋単調 `revision` の `EqPolicy` 経由。Copy-on-Write は初回編集で 1 度だけ deep copy。`bypassEmitterEq=true` は emitter EQ 段のみゼロ化し listener の own/others EQ と音量を保持。Biquad は double 係数・`a0` 正規化・Transposed Direct Form II・denormal 除去・64 サンプルブロック境界クロスフェード・ステレオ共通ゲインのソフトリミッタ（定位維持）・最終 finite/range 検証。
- **JB-10 [P1] 音量同期 Revision 制御**: `VolumeSyncModel` で `connectionEpoch + serverRevision + pendingSeq` を管理し stale ACK/echo を破棄。`HELLO_ACK` 前の送信を抑止、UI/キーはローカル即時反映＋75ms coalesce＋最終 flush。最終ゲインは `clamp01(mcMaster) * clamp01(ownOrOthers) * spatialAttenuation * fade` の単一定義（Master=0 で全経路必ず無音）。
- **JB-11 [P1] Mob ヘドバン非干渉**: メイン/リージョンスレッド限定、deny-by-default 除外（Player/Boss/NPC/invulnerable/NoAI/riding/sleeping/tamed-sitting/`fugu-raid`/`fugu-rpg`/`fugu-villager-bridge`/`fugu-mob-bridge` PDC・タグ）、全セッション合算 64 体/tick 上限、着地・頭上安全確認付きの微細ホップ（`0.18`、落下ダメージ非発生、`fallDistance` 非改変）。
- **JB-12 [P1] バニラレコード割り込み状態機械**: `BlockKey(worldUuid,x,y,z) + interruptEpoch` をサーバー正本とし `IDLE → CUSTOM_PLAYING → DISC_INTERRUPT → CUSTOM_RESUME/IDLE` を同 tick 再検証（insert/eject/break/hopper/終了）。`SoundEngineMixin` は不変スナップショットで `(pos<=0.6m, discSoundKey, active epoch)` 一致時のみ迂回し、単体レコードは 100% no-op。
- **JB-13 / JB-14 / JB-16 [P1/P2] プロトコル厳格化・クライアント分離・運用**: パケット上限 28,672B、UTF-8 `REPORT`、`StrictJson`（深さ/重複キー/文字列長/trailing/非有限数拒否）、全 C2S op の共通認可・op 別レート制限。`FuguCompanion` 内は既存 upload `SESSION`/`BUSY` と完全分離し `DISCONNECT`/ワールド移動で全スレッド/OpenAL/HTTP を確定停止。`/jb admin cancel|cleanup|recover` と構造化メトリクス（秘密非出力）を実装。

---

## 6. 実装・検証フェーズ計画

- **Stage 0（完了）**: 本設計書確定 ＋ Kimi K3.1 Pro Round 1 設計パトロール（`docs/audits/B-131-PATROL.md`）の全 16 件（P0=2 / P1=11 / P2=3）を下記 7 節のアーキテクチャ要件へ反映済み。
- **Phase 1**: `fugu-jukebox-core` ＋ `fugu-jukebox`（Paper 26.2 プラグイン）＋ `fugu-media-gateway` Jukebox Range 配信エンドポイント実装＆単体テスト全通。
- **Phase 2 & 3**: `fugu-companion-fabric` 統合（Concentus Opus + 10 バンド EQ + ステレオ 3D 空間化 + `SoundOptionsScreenMixin` 2 スライダー双方向同期 + 5 キーバインド + `Ctrl+Shift+右/左クリック` + Notion ホワイト HUD/設定 UI + 回転ジャケット + `PlayerTabOverlayMixin` + `SoundEngineMixin` バニラレコード割り込み EQ）＆単体テスト全通。
- **Phase 4**: Kimi K3.1 Pro Round 2 実装パトロール（P0=0 / P1=0 まで修正）→ 検証 `26.2` へ旧試作バックアップ置換ステージング → 総合ライブ検証シナリオ（`distribution/live-test/scenarios/jukebox-music.mjs`）**2 連続 PASS**＋スクショ保存。
- **Phase 5（最終工程）**: `C:\fugu-work\tools\cloudflared.exe` による Cloudflare Tunnel 移行（ゲーム本体 playit 維持、HTTP メディア配信 `FuguMediaGateway :8787` を東京エッジ HTTPS へ切替・実測検証）→ `docs/audits/B-131-VERIFICATION.md`・`STATUS.md`・`NEXT-CONTEXT.md` 更新（人間実クライアント目視・聴取確認は「未実施」として明記）。
