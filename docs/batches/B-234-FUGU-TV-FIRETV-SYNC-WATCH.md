# B-234: Fugu TV — マイクラ内 3D テレビ家具 × Fire TV 風ホーム UI × YouTube / ニコニコ同時視聴＆ローカルアカウント連携

> **単一規範の優先順位（2026-12-13 更新）**:
> - 親計画の監査反映正本: `C:\Users\12100f\Desktop\監査\B-234-FUGU-TV-FIRETV-SYNC-WATCH.md`
> - **Wave 1 (`B-234a`) の実装チーム唯一規範**: [B-234a-FUGU-TV-CORE-AND-MODELS.md](B-234a-FUGU-TV-CORE-AND-MODELS.md)（v4）および [2026-12-13-B-234a-design.md](../audits/2026-12-13-B-234a-design.md)（v4）
> - 本文書内の旧ワイヤー仕様（`FTS1` / Treasury 衝突の `FTA1` / 65,536B・131,072B）および §6 旧 Wave 1 着手テンプレートは **無効化済み** であり、実装・試験の規範には使わない。

- **作成日**: 2026-12-12
- **状態**: `計画`（ユーザーヒアリング全項目確定・実装未着手）
- **ブランチ / Worktree**: `feat/b234-fugu-tv` / `[fugu-wt]/wt-b234-fugu-tv`
- **レーン ID**: `ses-b234-fugu-tv`
- **本計画フェーズ対象**: `docs`（`docs/batches/B-234-FUGU-TV-FIRETV-SYNC-WATCH.md` 新設のみ。`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・実装コード・`distribution/**`・本番・`pins.json` 未接触）
- **実装フェーズ対象モジュール（予定）**:
  - 新設: `fugu-tv-core`（純 Java 契約・URL/JSON/弾幕/同期コーデック）, `fugu-tv`（Paper 26.2 プラグイン・3D 家具・同期セッション・SQLite WAL）
  - 既存連携: `fugu-companion-client`, `fugu-companion-fabric`, `fugu-command-hub`, `distribution`（`FuguUnifiedPack.zip` 3D モデル統合・ステージ配備スクリプト）

---

## 1. 状態・位置づけ

Fugu Platform（Paper 26.2 + Fabric 26.2 `FuguCompanion` 必須環境 `B-200`）のワールド内に設置できる **3D テレビ家具（3 サイズ）** を新設し、テレビを開くと **Fire TV 風のダークシネマ・ホーム画面** からトレンド・ランキング・検索、さらには **各プレイヤー個人の YouTube / ニコニコ動画連携アカウントのコンテンツ（登録チャンネル新着・マイリスト・フォロー新着・履歴等）** を一覧ブラウズして、その場にいる友達や遠隔の仲間と **YouTube・ニコニコ動画（流れるコメント弾幕付き）をリアルタイム同時視聴（Watch Together）** できる新機能 **`Fugu TV`** の作業計画書である。

### 既存基盤・他バッチとの整合と並列関係
- **自宅サーバー回線＆トンネル保護（`B-221` 整合）**: 動画ストリーム本体はサーバー（`MediaGateway` / playit / Cloudflare Tunnel）を一切経由せず、**各クライアントがローカルで直接取得・デコード**し、サーバーは「再生 URL・基準時刻・シーク状態・共有キュー」のみを同期する。これにより自宅 Windows PC の上り帯域消費ゼロ・Cloudflare 利用規約抵触ゼロを保証する。
- **ローカル完結アカウント連携（`B-203` Jukebox 資産活用）**: OAuth トークンおよびニコニコのログインセッションは各プレイヤーのローカル PC のみに暗号化保管し、Minecraft サーバーや他プレイヤーへは 1 バイトも送信しない。
- **導線再編 4 ウェーブ（`B-236`〜`B-239`）との完全整合**:
  - `B-236`（`/menu` 9 カテゴリ＆キー再編）に合わせ、`/menu` の `social` カテゴリへ `FuguTv`（`/tv`）を動的プラグインフィルタ付きで登録し、シアター拡大ホットキー `V` は **「非戦闘モードかつ 3D テレビ注視中のみ発火」**（戦闘中のウルト `V` キーと完全非競合）とする。
  - `B-237`（`← メニュー` 帰還標準化）に合わせ、`FireTvHomeScreen` 左上へ `/menu`（`H` キー案内整合）へのワンクリック帰還ボタンを備える。
  - `B-238`（4 商人への 3D 設備集約＆初期街対面アンロック）に合わせ、3 サイズの 3D テレビ家具を **建築士 トビ（`blocks`）** のカタログへ `TraderEquipmentProvider`（`SoftDep` 疎結合）で提供し、`/tv` からの直接購入時も `TraderStateService#isUnlocked("blocks")` 検査と連動させる（**2026-12-14 Wave 2A 先行例外承認〔承認①＋②〕**: Wave 2A `B-234b` では一般販売・外部取得・公開履歴・`/menu` 公開・`FTC1` 購入配線・管理者発行・管理者無返却削除・自動返金・中断後郵便自動再送をすべて物理封止 OFF とし、単体購入フォールバックは採用しない。建築士トビ棚統合・`B-238` 共通購入応答契約確定・一般販売は Wave 2B `B-234b-2` 以降の独立ゲートへ分離する）。
- **既存レーンとの排他調整**: `B-222` 監査是正ロードマップ（特に `B-231` Companion Client/Fabric）や `B-233`（AI カスタムブロック）・`B-236`〜`B-239` と `fugu-companion-*` / `fugu-command-hub` を触るタイミングが重なる場合は、`fugu-coord.ps1 status` でレーン排他を確認しながらサブバッチ（`B-234a`〜`B-234d`）を進行する。

---

## 2. ゴール / 非ゴール

### ゴール（ユーザー確定仕様）
1. **クライアント直接ストリーム取得 ＋ ポータブル `yt-dlp` / `ffmpeg` 自動配置による 3D テレビ描画**:
   - Companion クライアント起動後または初回テレビ視聴時に、ユーザー権限領域（`%LOCALAPPDATA%\fugu-companion\bin\` 等、**UAC 昇格ゼロ**）へ SHA-256 ピン検証済みのポータブル `yt-dlp`・`ffmpeg` を自動配置する。
   - 映像フレームはオフスレッドパイプから `DynamicTexture`（`NativeImage`）へ転送してワールド内の 3D テレビスクリーン面にフルブライト描画し、音声は OpenAL ストリーミングバッファで 3D 空間再生（距離減衰・方向定位）する。
2. **YouTube ＋ ニコニコ動画（コメント弾幕オーバーレイ対応）＋ 公開 MP4 対応**:
   - YouTube（通常動画・限定公開・ショート・ライブ）とニコニコ動画（`sm*` / `so*` / `nm*` / `watch/*`）、および公開 HTTPS MP4/WebM 直リンクに対応する。
   - ニコニコ動画再生時は `nvComment` コメントデータを取得し、**3D テレビ画面上およびシアター拡大視点上に流れるコメント（弾幕：`naka` 横スクロール / `ue`・`shita` 固定・色・サイズ・衝突回避レーン制御）** をリアルタイム描画する（視聴者ごとに ON/OFF・不透明度・表示量切替可）。
3. **Fire TV 風ダークシネマ・ホーム画面 UI ＆ キー 1 つでのシアター拡大固定視点**:
   - テレビ右クリックで開く専用 UI（`FireTvHomeScreen`）は、黒鉄テレビベゼル外枠の中にサムネイルが映える **Fire TV 風ダークシネマ UI（テレビ専用デザイン例外）** を採用し、上部ヒーローバナーと横スクロールのコンテンツ棚（いま再生中・共有キュー / YouTube トレンド・登録新着 / ニコニコランキング・フォロー新着 / マイリスト・再生リスト / 視聴履歴）を配置する。
   - 再生開始後は GUI を閉じて **ワールド内の 3D テレビ画面を見ながら自由に歩き回れる** ほか、非戦闘時にテレビを注視中のホットキー（既定 `V` キー・`B-236` 戦闘ウルト非競合）またはリモコンボタン 1 つで **画面拡大「シアター固定視点」（チャット・弾幕・ミニリモコン対応）** へ即座に切り替えられる。
4. **個人のアカウント接続（YouTube PKCE ＋ ニコニコ フル連携）と同時視聴（Watch Together）**:
   - **YouTube**: Google OAuth 2.0 PKCE（`127.0.0.1` ループバック・`youtube.readonly`）で接続し、登録チャンネル新着・自分の再生リスト・高評価動画をホーム棚に表示する。
   - **ニコニコ動画（フル連携）**: クライアントローカル専用のログイン連携（セッション情報を OS ユーザー領域で DPAPI / AES-GCM 暗号化保存、サーバー非送信）により、**非公開/公開マイリスト・フォロー新着・あとで見る・視聴履歴** までホーム棚に統合表示する。
   - **ぴったり同時視聴（Watch Together）**:
     - 同一テレビの周囲にいる全プレイヤー（および途中合流者）をサーバー基準クロックで `±250ms` 以内に自動同期するほか、離れた場所から同じ番組に合流できる **遠隔同時視聴（Watch Along）** と、クライアント設定での **複数テレビ同時デコード（既定 1 台／最大 2 台同時視聴切替可）** に対応する。
     - ログイン必須・プレミアム・メンバー限定動画もサーバー側で一律遮断せず同期配信し、**各自のローカル連携アカウントで視聴権限を持つプレイヤー同士ならそのまま同時視聴可能** とする（権限未保持クライアントのみテレビ画面上に案内カードを表示）。
5. **リモコン権限 3 モード・共有予約キュー・FuguJukebox 自動ミュート**:
   - 設置オーナーがテレビごとに **`誰でも操作OK (EVERYONE)` / `共有キュー追加のみ全員OK (QUEUE_ONLY・既定)` / `オーナーのみ (OWNER_ONLY)`** を切替でき、みんなで「次に再生」キューへ動画を積んで連続視聴できる。
   - テレビ再生音が有効な視聴範囲内（またはシアター/Watch Along 視聴中）では、クライアント側で **`FuguJukebox` の音楽再生を自動的にミュート** し、視聴終了・範囲離脱時に元の音量へ自動復帰させる。
6. **3 サイズ 3D テレビ家具（100% SINK 購入・個人上限 3 台・ゼロロスト回収）**:
   - `1×1` 小型モニター（`5,000C`）、`3×2` リビングワイドテレビ（`15,000C`・スタンド/壁掛け対応）、`4×3` シアター大画面スクリーン（`30,000C`・壁掛け）を `FuguUnifiedPack.zip`（`B-219`）統合 3D モデルとして実装し、個人合計 **3 台** まで設置可能とする。

### 非ゴール（今回やらないこと）
- Widevine 等の商用 DRM 保護サブスク映像（Amazon Prime Video / Netflix / Disney+ 等）の復号・ミラー配信。
- サーバー（`MediaGateway`）側での動画ファイルダウンロード中継や再エンコード配信。
- プレイヤーの OAuth トークン・ニコニコ `user_session` Cookie のサーバー送信・共有・ログ出力。
- 本番サーバー（`[home]/Desktop/26.2 - コピー`）・`pins.json`・本番プレイヤー DB の変更。

---

## 3. ロックした判断（確定仕様・アーキテクチャ・安全契約）

### 3.1 確定仕様・経済数値テーブル

| 項目 | 確定仕様・数値 | 理由・備考 |
|---|---|---|
| 動画取得・デコード方式 | **案A：クライアント直接取得 ＋ `%LOCALAPPDATA%\fugu-companion\bin\` への `yt-dlp`/`ffmpeg` 自動配置** | 自宅サーバー上り帯域ゼロ・UAC 不要・MC 26.2 での CEF ネイティブクラッシュ回避 |
| 対応動画ソース | **YouTube**（動画/限定公開/ショート/Live）・**ニコニコ動画**（弾幕対応）・**公開 HTTPS MP4/WebM** | 身内サーバーでの同時視聴ニーズの核に集中し品質を高めるため |
| ニコニコ弾幕描画 | **対応（3D テレビ面 ＆ シアター拡大視点の両方）** | ローカル設定で ON/OFF・透過度 `20〜100%`・文字サイズ・最大行数切替可 |
| YouTube アカウント連携 | **Google OAuth 2.0 PKCE (`127.0.0.1` ループバック)** | 登録チャンネル新着・マイ再生リスト・高評価をホーム棚に表示（トークンはローカル限定） |
| ニコニコ アカウント連携 | **フル連携（ローカル専用セッション暗号化保管・サーバー非送信）** | 非公開マイリスト・フォロー新着・あとで見る・視聴履歴までホーム棚に表示＆ローカル認証再生対応 |
| UI デザイン | **テレビ専用例外：黒鉄ベゼル ＋ Fire TV 風ダークシネマ UI** | 16:9 動画サムネイルとフォーカス棚の視認性・家電体験を最大化するため |
| 視聴画面モード | **ワールド内 3D スクリーン描画 ＋ キー 1 つ（`V`）でシアター拡大固定視点** | 部屋で集まって歩き回る楽しさと、じっくり大画面で見る快適さの両立 |
| リモコン権限・同時視聴 | **`EVERYONE` / `QUEUE_ONLY`（既定）/ `OWNER_ONLY` ＋ 共有予約キュー ＋ Watch Along ＋ 最大 2 台同時デコード設定可** | 荒らしではない誤スキップを防ぎつつ、みんなで次々動画を投げ込める体験にするため |
| Jukebox 干渉制御 | **テレビ視聴中はローカルで `FuguJukebox` を自動ミュート（離脱・停止で自動復帰）** | BGM と動画音声の二重再生を確実に防ぐため |
| テレビ家具 3 サイズ＆価格 | ① **`1×1` 卓上小型モニター：`5,000C`**／② **`3×2` リビングワイドTV：`15,000C`**（スタンド/壁掛け自動切替）／③ **`4×3` シアター大画面：`30,000C`**（壁掛け） | 全額 **100% SINK**（`FuguLounge` のダーツ `5k`・ビリヤード `15k`・ルーレット `20k` と経済整合） |
| 個人設置上限・回収 | **1 人あたり全サイズ合計 `3 台` まで**／オーナー `Shift+左クリック` ゼロロスト回収 | チャンク負荷・画面乱立を抑えつつ自室・共用ラウンジ・シアターに置ける台数 |
| 音声距離・デコード上限 | 3D 空間音声半径 **既定 `24m`**（`12〜36m` 調整可）／同時映像デコード **既定 `1 台`（設定で `2 台` 可）** | 複数台設置エリアでの CPU/VRAM 負荷スパイク防止と 2 画面同時視聴ニーズの両立 |

### 3.2 クライアント映像・音声・弾幕エンジン設計（`fugu-companion-fabric`）

1. **ポータブルバイナリ管理（`TvBinaryBootstrap`）**:
   - 保存先：`%LOCALAPPDATA%\fugu-companion\bin\`（macOS/Linux 環境でもユーザーキャッシュ配下）。
   - 公式リリース URL（HTTPS:443 固定）から取得後、ハードコードされた **SHA-256 チェックサム一致を検証してから原子配置** する（不一致時は即削除し Fail-Closed）。UAC 昇格は一切発生しない。
   - `yt-dlp` は定期的に仕様変更が入る YouTube/ニコニコに対応できるよう、`--no-exec`・`--no-playlist`・許可プロトコル `https` 限定フラグを強制する。
2. **非同期フレーム＆PCM デコードパイプライン（`TvMediaPlayer`）**:
   - `yt-dlp --dump-single-json` でストリーム URL・タイトル・長さ・フォーマットを解決後、`ffmpeg` を 2 系統（または映像 stdout＋音声ローカルパイプ）で起動する：
     - **映像**: 視距離とテレビサイズに応じたターゲット解像度（標準 `1280×720@30fps`、省負荷 `854×480@24fps`）の raw RGBA フレームをリングバッファ（深さ 3 フレーム、再利用 `ByteBuffer` で GC 抑制）へ読み込み、レンダースレッドで `NativeImage` → `DynamicTexture.upload()` を 1 フレーム最大 1 回実行する。
     - **音声**: `48,000Hz` 16-bit PCM を OpenAL ストリーミングソースへ供給する。通常時はテレビ中心座標の 3D 減衰音源（`AL_INVERSE_DISTANCE_CLAMPED`、最大 `24m`）、シアター拡大視点または遠隔 Watch Along 時は 2D ステレオ音源へシームレスに切り替える。
   - **確実なプロセス寿命管理**: セッション切替・距離外退避・`ClientPlayConnectionEvents.DISCONNECT`・JVM シャットダウンフックのすべてで `ProcessHandle.descendants()` を含むプロセスツリーを即時終了させ、バックグラウンド残留プロセスを 0 に保つ。
3. **同期クロック＆ドリフト補正（`TvSyncClock`）**:
   - サーバーとの RTT 補正付き時刻オフセットから目標再生位置 `targetPosMs = anchorVideoPosMs + (nowServerMs - anchorServerEpochMs) * playbackRate` を算出する。
   - `|actualPosMs - targetPosMs| <= 250ms`: そのまま滑らかに再生。
   - `250ms < diff <= 1,200ms`: 音声ピッチ/送出レート微調整またはソフトフレームスキップで無違和感追従。
   - `diff > 1,200ms`（途中合流・シーク直後）: `ffmpeg -ss` で目標秒数へ即時ハードシークし、「同期中…」ミニスピナーを表示。
4. **ニコニコ弾幕レンダラ（`NicoDanmakuOverlay`）**:
   - `vposMs` ソート済みコメント配列に対し、現在再生位置のアクティブ窓を二分探索で O(log N) 抽出。
   - `naka`（右→左スクロール・12 レーン衝突回避）、`ue`（上部中央積み）、`shita`（下部中央積み）を黒縁取り高視認テキストでテレビのスクリーン UV 領域内へクリップ描画する（Vanilla / Sodium / Iris 完全互換）。

### 3.3 ローカル完結アカウント連携＆セキュリティ境界

1. **サーバー非送信・秘密隔離の不変条件**:
   - YouTube の OAuth アクセストークン／リフレッシュトークン、およびニコニコの `user_session` / OAuth トークンは **`fugu:tv_*` パケットに一切含めない**（サーバーへ送るのは選択された動画の公開正規化 URL `https://www.youtube.com/watch?v=...` / `https://www.nicovideo.jp/watch/sm...` と公開タイトル・秒数・サムネ URL のみ）。
   - すべての認証モデルクラスで `toString()` をオーバーライドして `<REDACTED>` マスクし、クラッシュレポートや `latest.log` への漏洩を封鎖する。
2. **YouTube 連携（`TvYouTubeAccountClient`）**:
   - `B-203` の `127.0.0.1:0` エフェメラルポート OAuth 2.0 PKCE (`S256`)＋定数時間 `state` 検証を継承。
   - YouTube Data API v3 から「登録チャンネル新着フィード」「マイ再生リスト一覧＆中身」「高評価プレイリスト (`LL`)」をクライアントから直接 HTTPS 取得し、Fire TV ホーム画面の棚へ供給する。
3. **ニコニコ フル連携（`TvNicoAccountClient`）**:
   - クライアント内でローカル完結するニコニコログイン連携ヘルパー（ローカルループバック案内画面からの安全なセッション連携、180 秒自動クローズ）を提供する。
   - 取得したセッション資格情報は Windows 標準 DPAPI（`CryptProtectData` 相当またはユーザー固有鍵 AES-256-GCM）で暗号化した `<gameDir>/config/fugu-companion/tv-accounts.dat` にのみ保存する。
   - ニコニコ API（マイリスト v2 `/api/watch/v3` / `/v1/users/me/mylists` / ニコレポ新着 / 視聴履歴）から個人のマイリスト（非公開含む）・フォロー新着・履歴を直接取得して Fire TV 棚に表示し、ログイン必須/プレミアム高画質ストリーム取得時はローカル `yt-dlp` プロセスへメモリ/保護パイプ経由でのみ認証ヘッダを渡す。
4. **SSRF・不正 URL 防御**:
   - サーバー側の公開トレンド/ランキング検索（`SafeEgressProxy` + `UrlSafety` 経由）およびクライアント側の URL/サムネイル取得は、すべて **HTTPS:443 かつ厳格ホスト許可リスト**（YouTube / Niconico / 検証済み公開 HTTPS メディア、プライベート IP・ループバック・メタデータ IP 全拒否）を通過したもののみ許可する。

### 3.4 Jukebox 自動ミュート連携（`JukeboxTvDuckingBridge`）

- `TvClientRuntime` が「現在ローカルで音声出力中のアクティブテレビが 1 台以上ある（`PLAYING` かつ距離内またはシアター/Watch Along 中、かつ TV ミュート OFF）」状態を `boolean isTvAudioActive()` として公開する。
- `JukeboxAudioEngine` 側は毎ティックこれを参照し、`true` の間は既存の再生同期タイムラインを切らずに実効ゲインのみを `0.0f`（150ms スムーズフェード）へ自動ミュートし、`false` に戻った瞬間に元の設定音量へフェード復帰させる。HUD 上にも控えめに `TV視聴中ミュート` バッジを表示する。

---

## 4. ワイヤープロトコル＆段階的レーン分割（手順）

### 4.1 Server ↔ Companion 通信プロトコル（B-234a 単一規範へ一本化・8B ヘッダ＋厳格 UTF-8 JSON）
> 旧候補（`FTS1`・Treasury 衝突の `FTA1`・`65,536B`/`131,072B`）は廃止。詳細は [B-234a-FUGU-TV-CORE-AND-MODELS.md](B-234a-FUGU-TV-CORE-AND-MODELS.md) §2 を正本とする。
- `fugu:tv_state_s2c` (`FTV1`, S2C, max `28,672` B): 再生状態・単調 `stateRevision`・時計アンカー・現在再生メディア（長いキューとは分離）。
- `fugu:tv_queue_s2c` (`FTQ1`, S2C, max `28,672` B): 共有キュー一覧ページ（最大 50 件を実エンコード計測でページ分割）。
- `fugu:tv_home_s2c` (`FTH1`, S2C, max `28,672` B): 共有ホーム棚/検索ページ（`<=20` 件/ページ＋実エンコード上限検証）。個人棚はクライアント内で合成し共有 DTO に持たせない。
- `fugu:tv_clock_s2c` / `fugu:tv_clock_c2s` (`FTK1`, 方向分離, max `4,096` B): RTT クロック試料交換。
- `fugu:tv_action_c2s` (`FTC1`, C2S, max `16,384` B): 確定操作（再生操作・再同期/ページ要求・`B-238` 委譲購入操作を別型分離、初回購入に設置済み `tvId` 不要、TV 独自 S2C 購入応答 Magic は追加しない）。

### 4.2 段階的サブバッチ＆並列レーン分割（`B-234a` 〜 `B-234d`）

| サブバッチ | レーン構成 | 担当モジュール（非重複） | 主な実装内容 |
|---|---|---|---|
| **B-234a（Wave 1: 純 Java コア契約・3D 家具素材・制御動画フィクスチャ）** | Lane A1 | `fugu-tv-core`（新設）, `settings.gradle.kts`（B-233a と統合直列化） | URL 構造化（パース直後 `UNVERIFIED`/`UNKNOWN`）・注入 DNS/SSRF 検査（`src/test` ループバック隔離）、5 フレーム契約（`FTV1`/`FTQ1`/`FTH1`/`FTK1`/`FTC1`・秘密非保持）、`B-238` 見積・注文照合フィクスチャ、`TvSyncClock`（単調 `stateRevision`・確認済みライフサイクル遷移）、ニコニコ `nvComment` 弾幕パーサー＆12 レーン、補助ツール台帳＆固定引数、C 建て定価＆`currencyScale` 厳密換算、共有幾何適合試験（※個人認証/OAuth PKCE は Wave 1 非対象） |
| 同 Wave 1 並列 | Lane A2 | `distribution`（新規ファイルのみ・共有 `build-unified-resourcepack.ps1` 非改変） | 独立共有幾何契約 JSON（A2 唯一編集）・3 サイズ 12 モデル（`4×3` 2×2＝4 分割）・4 テクスチャ決定論生成＆3D プレビュー、`build-tv-resourcepack.ps1` による使い捨て 2 ツリー隔離統合検証（`fugu-gacha`/`fugu-lounge`/`fugu-potions`）、`generate-tv-test-fixture.ps1` によるオフライン制御動画＆共通 PTS 全数デコード実測 |
| **B-234b（Wave 2A 先行中核基盤 / Wave 2B `B-234b-2` 分離）** | Lane B1〜B3 | Wave 2A: `fugu-tv-core`, `fugu-tv`（新設）, `settings.gradle.kts`, ゲート 2 専用ハーネス新規 3 ファイル（Wave 2B: `fugu-command-hub`, トビ棚統合等） | **2026-12-14 Wave 2A 先行例外承認（承認①＋②）**: Wave 2A (`B-234b`) は一般販売・外部取得・公開履歴・`/menu` 公開・`FTC1` 購入配線・管理者発行・管理者無返却削除・自動返金・中断後郵便自動再送を物理封止 OFF とした中核基盤（SQLite WAL・3 サイズ設置/保護/ゼロロスト回収・上限 3 台・再生同期/権限 3 モード・隔離検証 JAR 購入検証）のみ先行。建築士トビ棚統合・`/menu` 公開・公開履歴・外部検索・`B-238` 配送不成立時の単一返金/郵便再送の実運用/実測・一般販売は Wave 2B (`B-234b-2`) 以降の独立ゲートへ分離 |
| **B-234c（Wave 3: クライアント動画デコーダ・3D テレビ描画・弾幕・Jukebox ミュート）** | Lane C1 | `fugu-companion-client`, `fugu-companion-fabric` | `TvBinaryBootstrap`（`%LOCALAPPDATA%\fugu-companion\bin\` への SHA-256 検証付き `yt-dlp`/`ffmpeg` 自動配置・UAC ゼロ）、`TvMediaPlayer`（raw RGBA フレーム→`DynamicTexture` ＆ PCM→OpenAL 3D/2D 空間音声＋プロセスツリー完全終了保証・最大 1〜2 台同時デコード制御）、`TvWorldScreenRenderer`（3D スクリーン面描画＋ニコニコ弾幕オーバーレイ）、シアター拡大固定視点（`V` キー）、Watch Along 同期、`JukeboxAudioEngine` 自動ミュート連動 |
| **B-234d（Wave 4: Fire TV 風ホーム UI・YouTube/ニコニコ個人アカウント連携・総合実機検証）** | Lane D1 | `fugu-companion-client`, `fugu-companion-fabric` | `FireTvHomeScreen`（黒鉄ベゼル＋Fire TV 風ダークシネマ UI・ヒーロー枠・横スクロール棚・リモコン＆共有キュー操作・弾幕/画質/同時デコード設定）、YouTube OAuth PKCE 連携棚（登録新着・マイ再生リスト・高評価）、ニコニコ DPAPI/AES-GCM 暗号化ローカルフル連携棚（非公開マイリスト・フォロー新着・履歴・認証ストリーム再生）、`TvUiBotScenario`（`src/clientBot`）＆フル実機検証 |

---

## 5. 完了条件（品質ゲート＆証跡規律）

1. **単体テスト＆ビルド完全通過**:
   - 新設・変更全モジュール（`fugu-tv-core`, `fugu-tv`, `fugu-command-hub`, `fugu-companion-client`, `fugu-companion-fabric`）の `./gradlew <module>:test --rerun-tasks --no-daemon` が 100% PASS。
   - 必須単体テスト網羅：
     - YouTube / ニコニコ / MP4 URL 正規化と SSRF・不正スキーム・プライベート IP 完全拒否テスト。
     - 5 フレーム契約（`FTV1`/`FTQ1`/`FTH1`/`FTK1`/`FTC1`・`FTA1`/`FTS1` 拒否）ワイヤープロトコル境界長＆往復テスト、共有 DTO 秘密非保持・防御的検査・秘匿ラッパー検証テスト（個人認証は後続 Wave の公式認可確認後のみ）。
     - SQLite WAL 永続化、100% SINK 購入 `COMMIT_UNKNOWN` 冪等性、個人合計 3 台上限、3 権限モード（`EVERYONE`/`QUEUE_ONLY`/`OWNER_ONLY`）認可＆共有キュー自動遷移テスト。
     - `TvSyncClock` ドリフト補正（`<=250ms` 維持 / 中ズレ微調整 / `>1,200ms` シーク）とニコニコ弾幕 12 レーン非重複レイアウト計算テスト。
     - Jukebox 自動ミュート状態遷移（TV 再生開始→ミュート、一時停止/離脱/切断→元音量復帰）および `ffmpeg`/`yt-dlp` サブプロセス強制終了リークゼロテスト。
   - `:fugu-companion-fabric:compileClientBotJava` および `:fugu-companion-fabric:jar` 成功、本番 JAR 内の `BOT_HITS=0` / `JIJ_BOT_HITS=0`、および `FuguUnifiedPack.zip` ビルド成功（重複エントリ 0・バックスラッシュ 0）。
2. **独立 Read-Only コードパトロール合格**:
   - Server 班・Client/Security 班の独立パトロール（`docs/audits/YYYY-MM-DD-B-234-patrol.md`）にて **`P0=0 / P1=0`**（トークン/Cookie のサーバー送信ゼロ・ログ露出ゼロ、VRAM `DynamicTexture` / OpenAL バッファ / サブプロセスリークゼロ、コマンドインジェクションゼロ）。
3. **隔離検証スロット（`slot-2` / `slot-3`）2-Bot ライブテスト 2 回連続 PASS**:
   - `fugu-coord.ps1` 予約キュー経由で `live-test.ps1 -Scenario b234-fugu-tv` を **2 回連続 PASS**（3 サイズ購入 `-5,000C`/`-15,000C`/`-30,000C` 100% SINK 確認 → 4 台目上限拒否 → `QUEUE_ONLY` で他プレイヤーのキュー追加成功＆不正スキップ拒否 → 2 人同期タイムスタンプ進行＆途中合流シーク一致 → `Shift+左クリック` ゼロロスト回収、`fuguVia=0`）。※Wave 2A (`B-234b`) では一般販売・実クライアント項目を Wave 2B (`B-234b-2`) 以降へ分離し、隔離検証 JAR＋専用自己完結ハーネス（承認③＋④a＋④b 後）で中核基盤を検証する。
4. **実クライアント OpenGL 視覚検証 2 回連続 PASS ＆ 独立 Visual QA**:
   - `real-client-test.ps1 -Scenario fugu-tv-ui -RequireCompanion` を **2 回連続 PASS**（`fuguErrors=0`）し、`docs/audits/YYYY-MM-DD-B-234-evidence-shots/` に以下のスクリーンショット証跡を保存：
     1. ワールド内に設置された 3 サイズ（`1×1` / `3×2` / `4×3`）の 3D テレビ家具外観（紫黒欠損ゼロ・Z-fighting ゼロ）
     2. `FireTvHomeScreen` ホーム画面（黒鉄ベゼル＋ダークシネマ UI・ヒーローバナー・YouTube/ニコニコ横スクロール棚・サムネイル描画・文字切れ/重なりゼロ）
     3. アカウント連携タブ（YouTube PKCE ＆ ニコニコ ローカルフル連携ガイド・連携状態表示・秘密値マスク確認）
     4. 共有キュー＆リモコン権限切替画面（`QUEUE_ONLY` 予約リスト表示）
     5. ワールド内 3D テレビ画面での実動画フレーム再生＋ニコニコ流れるコメント弾幕オーバーレイ＋Jukebox 自動ミュート状態確認カット
     6. `V` キー切替によるシアター拡大固定視点（ミニリモコン＆弾幕同時表示）カット
   - 独立マルチモーダル Visual QA（`docs/audits/YYYY-MM-DD-B-234-visual-qa.md`）で全カット `P0=0 / P1=0`。

---

## 6. Wave 1 引き継ぎ規範（旧テンプレート無効化済み）

> **無効化通知**: 従来の Wave 1 着手用テンプレート（旧 `FTS1`/`FTA1`・旧上限・Wave 1 認証マスク・共有 `build-unified-resourcepack.ps1` 直接統合を含んでいた記述）は **監査により無効化済み**（参照不可）。
> Wave 1（`B-234a`）の唯一の規範は **[B-234a-FUGU-TV-CORE-AND-MODELS.md](B-234a-FUGU-TV-CORE-AND-MODELS.md)**（v4）および **[2026-12-13-B-234a-design.md](../audits/2026-12-13-B-234a-design.md)**（v4）である。Wave 1 着工時は、ユーザーが **Wave 1 の実装のみを明示承認** したことを確認したうえで、同計画書の 5 フレーム契約・B-219 使い捨て 2 ツリー隔離検証・共通 PTS 制御動画実測・共有ファイル直列統合ルールに従って実施する。
