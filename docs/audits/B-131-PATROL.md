# B-131 Music Jukebox — Round 1 Pre-Implementation Design Patrol

- 実施日: 2026-11-30
- 監査: Kimi K3.1 Pro（独立設計パトロール）
- 範囲: `docs/batches/B-131-JUKEBOX-MUSIC.md`、`MediaGatewayMain.java`、`FuguCompanionClient.java` のみ
- 判定: **実装着手前に P0 の設計修正が必要**。Java ソースは変更していない。

## 重要指摘

### [P0] JB-01 — Java 側の URL 検査だけでは yt-dlp の SSRF / ローカルファイル読取を防げない

設計書 94–96 行の `ProcessBuilder(List)`、`--`、HTTP(S) 限定、DNS 検査は入口のコマンドインジェクションには有効だが、yt-dlp が内部で処理するリダイレクト、プレイリスト entry、字幕・サムネ、extractor 派生 URL には及ばない。DNS Rebinding、IPv4-mapped IPv6、別表記 IP、`file:` 等への誘導も入口検査では止まらない。ffmpeg のプロトコル機能をリモート URL へ直接使わせる場合も同じ穴になる。

**必須対策**

1. 実プロセスの全 egress を、リダイレクト毎・接続毎に公開 IP を強制する専用 fetch proxy / network sandbox 経由に限定する。単なる事前 `UrlSafety` 呼出を完了条件にしない。
2. DNS 解決結果を接続先へ固定し、loopback/private/link-local/multicast/unspecified に加え、metadata 系アドレス、IPv4-mapped/compatible IPv6、非標準 IP 表記を拒否する。全解決アドレスを検査する。
3. 単曲とプレイリストを分け、metadata 展開後の各 entry URL を再検証する。単曲は playlist 展開不可、playlist は最大 50 件を展開前後の両方で強制する。
4. ffmpeg へは検証済みのローカル正規化ファイルだけを渡し、ネットワークプロトコル・外部設定・不要 demuxer/decoder を無効化する。
5. 子プロセスは専用低権限ユーザー、専用作業ディレクトリ、秘密情報を含まない環境変数で実行し、Gateway/Paper の secret・プレイヤーデータ・任意ファイルへの読取権を与えない。`--ignore-config` 等で外部 yt-dlp 設定も拒否する。
6. 可能なら対応 extractor/ホストを許可リスト化する。任意サイト対応を維持するなら、上記の egress 隔離をリリース必須条件とする。

### [P0] JB-02 — PDC とイベント cancel だけでは背負いアイテムの exactly-once / 設置保護を保証できない

設計書 98 行は `fugu_jukebox_backpack=1` と `session_id` に依存しているが、同じ session から複数 ItemStack を区別できない。クリエイティブの複製・Pick Block、カーソル保持中の死亡、keepInventory、複数イベントの同tick競合、クラッシュ直前の保存などで複製・消失する。さらに他人の設置ジュークボックスへの即破壊・Ctrl+Shift 操作に対する所有者規則が未定義である。

**必須対策**

1. 物理個体ごとの `instanceId`、所有者 UUID、`PLACED|CARRIED|RECOVERY|CONSUMED` 状態、単調増加 version を持つ**サーバー正本レジストリ**を作る。PDC は識別子の写しに留め、 stack size=1・stack 不可を強制する。
2. pickup/place/break/death/respawn/logout/world change/shutdown を同じ個体キーの直列トランザクションとして処理し、状態遷移とアイテム/ブロック変更を冪等にする。クラッシュ復旧用に永続化してから見た目を更新する。
3. 死亡は keepInventory の両経路で、ドロップ、元 inventory、respawn コピー、カーソル/offhand を同一 `instanceId` で照合する。二重返却せず、オフライン時は recovery inbox へ 1 個だけ退避する。
4. creative clone、container/cursor/bundle/shulker、crafting/smithing/anvil、hopper/dispenser、item merge/pickup、drop/despawn を網羅する。禁止操作はクライアント判定ではなくサーバーで拒否する。
5. 設置破壊・BlockDamage・Ctrl+Shift 左右・UI 操作・背負い・設定変更に所有者/管理者/保護プラグインの権限判定を適用する。他人の creative 即破壊でも先にキャンセルされることを検証する。
6. chunk unload ではブロック正本を残して描画/再生を冪等停止し、load 時に `instanceId` 単位で再構築する。ItemDisplay/TextDisplay の孤児掃除も同キーで行い、不要な chunk 常時読込をしない。

### [P1] JB-03 — タイムアウト、子孫プロセス、一時ファイルの quota が未完である

`destroyForcibly` は通常その Process だけであり、yt-dlp が起動した ffmpeg 等は残り得る。stdout/stderr を消費しないと timeout 前に pipe 詰まりで停止する。総量 4GB だけでは、同時 2 job の temp、30 分 FLAC、再エンコード前後、cover/viz、失敗残骸を止められない。

**必須対策**

- Windows は Job Object（`KILL_ON_JOB_CLOSE`）、POSIX は独立 process group/cgroup で**子孫ごと**停止し、soft stop → grace → force kill → `waitFor` まで実装する。
- stdout/stderr は別スレッドで bounded に drain し、metadata/download/transcode/cover を含む wall-clock deadline を設ける。キュー待機時間にも期限を付ける。
- job 毎・ユーザー毎・全体の予約上限を原子的に消費し、temp を含む実書込 byte を counted stream で監視する。上限到達時は中止して `finally` / restart sweeper で job ディレクトリを掃除する。
- グローバル/ユーザー別 bounded queue、サーバー停止時の取消、起動時の stale lock/temp 回収を追加する。出力全体を `readAllBytes` しない。

### [P1] JB-04 — Gateway 16 スレッド共有池は Range / pack の slow client で飢餓する

現行 `MediaGatewayMain` 607–615 行は全 context を 16 本・queue 256・`AbortPolicy` で共有する。`/packs/` は 654–706 行で応答完了まで worker と semaphore を保持する。長時間 streaming をここへ追加すると、8 本の pack と低速音声応答で health/token/control まで停止する。queue 満杯時の reject もHTTP応答へ変換されていない。

**必須対策**

1. streaming と control/health を分離した bounded executor とする。可能なら non-blocking/async sendfile を使い、少なくとも音声専用の active connection / per-subject 上限を設ける。
2. read/write/idle deadline、低速送信者の切断、1 request 最大時間、全クライアントとユーザー毎の同時数を強制する。2MB 応答でも worker を無制限保持しない。
3. rejection を捕捉して drain/close し、`503 + Retry-After` を返す。例外で connection を放置しない。
4. `/health` と token 発行を飽和した streaming queue の後ろへ置かない。Paper 側も token mint を同期ゲームスレッドで待たない。

### [P1] JB-05 — query token と全員向け TAB token が capability を漏洩する

設計書 53 行の `?token=` は Cloudflare/逆 proxy のアクセスログ、ブラウザ・診断ログに残る。71 行の session token 配布に加え、75 行の `TAB_ROSTER` が全員へ token を送る設計は重大である。`sub` 束縛が正しければ他人には無効だが、不要な秘密の配布であり、束縛不備時は全メディア読取へ直結する。

**必須対策**

- Jukebox 配信は **`Authorization: Bearer` のみ**を標準とし、`?token=` は削除する。後方互換が必要な場合も loopback の開発モード限定とし、Cloudflare では拒否・ログ遮断する。
- `SESSION_UPSERT` の token は受信者ごとに発行してその本人へだけ送る。`TAB_ROSTER` から token と署名付き URL を完全に削除し、cover 閲覧者にも本人 `sub` の別 token を個別発行する。
- token payload は正準 UUID、`aud=jukebox-read`、`dep`、正確な hash、種別 audio/cover、有効期限へ束縛し、media-upload とは鍵または HMAC key separation を分ける。
- mint する `sub/hash` は認証済み Paper セッションと聴取権から決め、C2S の subject を信用しない。ログには token・署名付き URL を出さない。
- 15 分を超える再生は本人へ新 token を個別 push する。既に開始した Range 応答を期限途中で切る必要はなく、次の HTTP 要求で新 token を検証する。

### [P1] JB-06 — Range parser とファイルオープンには境界・symlink・TOCTOU が残る

64 hex と `normalize/startsWith` だけでは、root 内の symlink/junction 経由を防げない。現行 `/packs/` も 678–680 行で `Files.isRegularFile` がリンクを辿る。Range は overflow、suffix `bytes=-0`、空ファイル、開始位置 EOF、複数 `Range` ヘッダ、複数区間、切断時の扱いを固定する必要がある。

**必須対策**

- 単一 `bytes=start-end | start- | -suffix` のみ受理する。`416` には `Content-Range: bytes */size` を付け、`206` には実送出区間の `Content-Range`・正確な `Content-Length`・`Accept-Ranges: bytes` を付ける。
- `start >= size`、suffix=0、空ファイルは 416、終端は size-1 に clamp、数値 overflow は拒否する。複数区間は multipart を作らず 416/400 に統一し、`If-Range` 不一致で無制限 200 fallback しない。
- 2MB cap 後の実区間をヘッダと一致させ、圧縮を無効化する。ファイルは immutable に原子的 rename し、オープン済み handle の長さを基準にする。
- 最終ファイルを `NOFOLLOW_LINKS` / `SecureDirectoryStream` 相当で開き、root からの containment を実体で確認する。realpath 検査と後続 open の TOCTOU だけに依存しない。
- クライアント切断・短い write・IOException で exchange/stream/semaphore を必ず解放する。

### [P1] JB-07 — Cloudflare Tunnel の公開面と cache 契約が未分離である

現行 listener は loopback だが、設計どおり :8787 全体を Tunnel へ付けると `/v1/token`、`/v1/inspect`、upload、Discord control も同じ公開入口になる。shared secret 認証があっても公開不要面を増やす。また Cloudflare 側の cache 設定が origin の `private, no-store` を上書きすると per-user メディアを共有 cache する危険がある。

**必須対策**

- control/token mint は Paper⇔Gateway の別 listener または loopback-only interface に残し、Tunnel ingress/route では Jukebox GET と意図した公開 GET だけを許可する。`X-Fugu-Media-Secret` をクライアントへ絶対に配らない。
- Tunnel 側 cache bypass を明示し、`Cache-Control: private, no-store` に加えて必要なら `CDN-Cache-Control: no-store` / `Cloudflare-CDN-Cache-Control: no-store` を設定する。query token 非対応なら `Vary` や共有 cache 鍵で誤配布を解決しようとしない。
- 本番 mediaBaseUrl は HTTPS を強制し、remote HTTP やクロスオリジン redirect への Authorization 転送を拒否する。`X-Content-Type-Options: nosniff`、不要 CORS 無効を追加する。
- `/packs/` は public cache 方針を別途定義し、Jukebox の private/no-store 契約と混ぜない。

### [P1] JB-08 — EQ Copy-on-Write / override / bypass の状態遷移が曖昧である

「編集した瞬間にコピー」「1度編集したら latch」「再生者 EQ バイパス」だけでは、同時編集、reset 後の継承、emitter/listener のどちらへ適用するかが実装者依存になる。band list の浅いコピーは不変デフォルト破壊につながる。

**必須対策**

- 不変 default、owner profile、others override を別 ID・別深さの immutable object にし、最初の編集で一度だけ deep copy する。version/CAS または単一スレッド直列更新で複製と lost update を防ぐ。
- reset は `othersOverrideEnabled=false` に戻し、その時点の自分 EQ を即継承する。自分 EQ 更新時は override 無しの他人用 EQ へ即反映し、override 有りは保持する。
- `bypassEmitterEq=true` は**emitter EQ stage だけをゼロにし、listener の own/others EQ と音量は残す**と定義する。server/client で適用順を固定し、二重適用を防ぐ。
- session に emitterEq revision、settings sync に listener revision を付け、遅延パケットが新設定を巻き戻さないようにする。状態機械の単体テーブルを先に確定する。

### [P1] JB-09 — 最大ゲイン重畳と係数更新で Biquad が clipping / 不安定化し得る

48kHz で 16kHz band は Nyquist 内だが、10 band +12dB と preamp +6dB の重畳は soft limiter 無しには破綻する。NaN、極端 Q、係数の途中更新、denormal、seek 後の履歴も音割れ/発振原因になる。

**必須対策**

- Q/gain/frequency/sample rate の有限値と範囲を検査し、double で係数計算・`a0` 正規化、安定な Transposed Direct Form II を使う。デノーマル対策を入れる。
- final chain は preamp → 10 band → stereo 共通ゲインの soft limiter とし、最終 PCM でも finite/range assert を行う。片 ch だけの limiter で定位を変えない。
- profile 更新は audio block 境界で係数を切替え、短い crossfade を行う。seek/track/format 変更では filter 履歴をリセットする。
- impulse、sine、DC、32/125/16k、Q max、全 band +12dB、preamp +6dB、長時間 denormal、連続設定変更を自動テストする。

### [P1] JB-10 — boolean 再入ガードだけでは音量同期がループ・巻戻りする

`OptionInstance` の初期 callback、GUI、key repeat、`/jb volume`、SETTINGS_SYNC echo が交差すると、boolean guard は「停止中の更新喪失」と「古い応答による巻戻り」を防げない。カスタム OpenAL は Minecraft SoundEngine の master / RECORDS volume を自動継承しない可能性がある。

**必須対策**

1. サーバー設定を正本として revision を単調増加させ、全入力を同じ reducer に通す。client は `connectionEpoch + seq` の自分の要求を管理し、古い ACK/SYNC を破棄して自分の echo を再送しない。
2. GUI の初期値適用は HELLO snapshot 読込までは送らず、key/UI はローカル即時反映＋50–100ms 程度の coalesce＋最終値 flush とする。サーバーにも op 別 rate limit を適用する。
3. 最終 gain を `master × records/category × own-or-others × fades` と一度だけ定義し、通常の SoundEngine とカスタム OpenAL で二重乗算/二重再生しない。master=0 と RECORDS=0 が両経路を必ず無音にする。
4. 自分/他人の切替、接続断、二画面同時操作、key auto-repeat、画面を閉じた直後の遅延 ACK をテストする。永続化は debounce＋atomic write とする。

### [P1] JB-11 — Mob headbang は別プラグイン・region thread・物理との干渉条件が不足している

周囲 24m/32 体は 1 session 当たりの上限でしかなく、密集した複数 jukebox で entity scan/update が倍増する。`setVelocity` と fallDistance リセットは既存の落下・raid・他 plugin の物理を壊す。全 entity を async Netty/ingest thread から触る設計も不可である。

**必須対策**

- Bukkit 検索・metadata・teleport/velocity・Equipment/PDC 操作は正しい main/region/entity scheduler に限定する。Folia 互換を目指すなら global scheduler と entity iterator を共有しない。
- boss、Player、NPC、invulnerable、NoAI、ride/passenger、sleeping、空中、tamed、保護対象に加え、`fugu-villager-bridge` / `fugu-rpg` / `fugu-raid` の明示的な metadata/PDC/bridge hook を deny-by-default で除外する。永続化 flag や AI 設定を変更しない。
- hop は可能なら描画のみとする。物理 hop が必須なら着地位置・onGround・頭上・段差を検査し、既存 velocity/fallDistance を安易に上書きしない。plugin 起因ダメージだけを短期識別子で抑制し、通常落下まで無効化しない。
- session stop、disable、world/chunk unload、entity invalid で即 TTL 停止する。world/entity 毎の総上限、更新レート、scan cap を設け、負荷計測を行う。

### [P1] JB-12 — Vanilla disc interrupt は world+pos+epoch のサーバー状態機械が必要である

`SoundSource.RECORDS` と座標だけの `SoundEngineMixin` は、近接した別 jukebox、同座標の次の disc、遅延 stop を誤認する。eject/break/hopper/end の同tick競合では、退避曲の二重再開・消失や vanilla/custom の同時再生が起こる。一方、単体 disc まで常時 hook すると要件 14 に違反する。

**必須対策**

1. サーバー正本を `world UUID + BlockPos + interruptEpoch` とし、`CUSTOM_PLAYING → DISC_INTERRUPT → CUSTOM_RESUME/STOPPED` を冪等遷移させる。disc item と退避 position、退避 track version を保存する。
2. insert/eject/break/hopper/block update を中央ハンドラで同tick再検証する。client の disc start/end はヒントに留め、終了時刻・現在 record・session 有効性をサーバーで確定する。
3. Mixin は「対応する interrupt epoch が存在し、resource id と装着 disc、正確な音源座標が一致」した時だけ迂回する。standalone と他の RECORDS は完全 no-op とする。
4. mixin/icon map は immutable snapshot 等で audio/render/network thread 間を安全に共有し、stop/disconnect で古い source とローカル decoder を解放する。vanilla source を確実に一度だけ抑制し、DSP を二重起動しない。
5. custom 側が stop/owner change/break 済みなら再開せず、複数 jukebox と seek/pause の時計を独立して検証する。

### [P1] JB-13 — 全 C2S op の認可・parser・rate limit を契約化する必要がある

INTERACT の距離/権限再検証は明記されているが、他 op の object-level authorization は未記載である。改変クライアントが track/album/profile ID、他人名、座標、seq を偽造できる。軽量自作 JSON codec は malformed UTF-8、深い入れ子、重複キー、巨大文字列、非有限数の拒否を自前で保証しなければならない。

**必須対策**

- 全 op を `認証済み接続 UUID → 所有者/聴取距離/セッション状態 → 引数 schema → レート → 直列処理` の共通パイプラインに通す。`PLAY_TRACK/ALBUM_MUTATE/EQ_UPDATE/GRAB_TRACK/COVER_REFETCH/SEEK` の対象 ID と所有権を個別検証する。
- packet 到着時に割当前の長さ上限を検査し、UTF-8 decoder は malformed/unmappable を REPORT、JSON は trailing data/重複キー/深さ/文字列/配列/数値を制限する。unknown version/op と binary の magic/count/length mismatch を安全に拒否する。
- 32,768 byte は Minecraft 実装の transport 上限との境界を確認し、実送信上限を双方の min 以下へ下げる。超過応答はページングし、Netty event loop 上で重い処理をしない。
- ingest とは別に、UI mutation、grab、cover refetch、key/volume の token bucket と bounded main-thread queue を設ける。違反ログも rate limit する。

### [P2] JB-14 — Companion 統合時の lifecycle と既存メディア秘密の分離を明文化する

`FuguCompanionClient` は JOIN/DISCONNECT（67–99 行）と単一 tick loop（143–195 行）を持ち、既存 `SESSION` / `BUSY` は media upload 用である。ここへ Jukebox を追加した際、既存 upload token を読取用途へ流用したり、disconnect 後も audio/decode/range executor が残る設計は避ける必要がある。

**必須対策**

- Jukebox 専用の state、token store、network handler、audio/decode executor を作り、media-upload の `SESSION`/`BUSY`/token を共有しない。
- DISCONNECT/world change で再生、token refresh、range 接続、未送信設定、interrupt map、HUD を確定停止する。JOIN の HELLO 完了まで旧 server の session を復活させない。
- client tick では key 処理と軽い state 適用だけを行い、HTTP/Opus/FFT/ファイル I/O を分離する。OpenAL 呼出 thread と stop の所有権を固定する。

### [P2] JB-15 — 現行 pack の全員共通 rate/gate は Jukebox 負荷モデルに流用できない

`PACK_RATE.allow("packs")` は全員で 30/10s、`PACK_GATE` は全員で 8 を共有するため、一部の slow client が全体を拒否できる。Jukebox を同じ方式にすると一人の連打・多数 Range で全員が 429 になる。

**必須対策**

- subject 別の同時数/rate に加え、全体上限と fair queue を使う。public pack は信頼できる Tunnel 経路でのみ client IP を補助情報とし、偽造可能な forwarded header を信用しない。
- Range の大量小要求を client 側で coalesce/prefetch し、再試行に exponential backoff+jitter を付ける。429/416/404 の retry 可否を区別する。

### [P2] JB-16 — 観測・復旧時に秘密と再帰的障害を出さない運用契約が必要である

URL、 extractor エラー、HTTP 例外、player metadata をそのまま構造化せず出力すると、署名/query token や個人情報が残る。また自動 token refresh の失敗ループは Gateway 飽和をさらに悪化させる。

**必須対策**

- log/metric は hash の短縮表示、instanceId、subject UUID、job id、status、bytes、duration に限定し、URL query、Authorization、shared secret、metadata 全文を記録しない。
- ingest deadline、active process tree、temp/cache bytes、streaming active/rejected、token 401/expiry、buffer underrun、主スレッド処理時間を計測する。
- 手動運用コマンドで ingest job cancel、孤児 display/progress 回収、backpack recovery inbox 返却を冪等実行できるようにする。

## 実装前に固定すべき受入れテスト

| 区分 | 最低限のゲート |
|---|---|
| プロセス/SSRF | metadata redirect、playlist 内 `file:`、DNS Rebinding、IPv4-mapped IPv6、metadata IP、ffmpeg 派生接続を全て遮断。timeout 後に子孫プロセス 0、temp 0 を確認 |
| 資源 | 低速 Range ×16 超、queue 満杯、切断連続でも health/token が応答。temp 込み quota と per-user queue を超えない |
| Range/auth | 単一/開始省略/suffix/0/空/EOF/overflow/multi-range/If-Range/切断を網羅。query/TAB に token が無く、cross-sub/hash/aud/dep が全て 401 |
| Backpack | death×keepInventory 両方、creative clone、logout/crash、hopper、world/chunk unload、他人 break/left-click の各直後に正本・block・inventory・recovery の合計が常に 1 |
| EQ/音量 | COW 同時編集、reset 継承、emitter bypass、遅延 SETTINGS_SYNC、key repeat、master/RECORDS=0、最大 EQ の finite/no-clip を確認 |
| Mob | boss/NPC/raid/保護 entity、複数 session、chunk unload、正しい scheduler で他 plugin 状態不変・tick 予算内を確認 |
| Vanilla disc | standalone 完全不干渉、近接 2 台、同座標連続 disc、hopper insert/eject、break/end 同tickで誤 hook・二重音・誤再開なし |
| Protocol | oversize、bad UTF-8、重複キー、深 JSON、偽造 UUID/座標/ID、op flood、disconnect/join で安全拒否・資源解放を確認 |

## Round 1 サマリ

| 領域 | 最大 severity | 現設計の主要欠陥 | 完了判定 |
|---|---:|---|---|
| yt-dlp / ffmpeg / 資源 | **P0** | 入口検査は子プロセス内部 fetch・子孫 kill・temp quota を保証しない | egress sandbox＋process-tree kill＋実書込 quota を設計化 |
| Gateway Range/HMAC/ Tunnel | **P1** | 16 threads 共有、query/TAB token、Range/symlink、公開 control 面 | 応答分離、header-only・本人別 token、厳密 Range、listener 分離 |
| Backpack / 設置保護 | **P0** | PDC+event cancel 中心で個体 ID・永続取引・所有者保護が不足 | instanceId 正本、冪等復旧、全経路 exactly-once テスト |
| EQ / DSP | **P1** | COW/reset/bypass の単一意味と最大ゲイン安定性が未定義 | 状態遷移表、revision、stability/clip テスト |
| 音量双方向同期 | **P1** | boolean guard では stale update/echo を防げず、master 適用が不明 | server revision、echo suppress、最終 gain を一次定義 |
| Mob headbang | **P1** | region/thread、他 plugin 判定、hop 物理、world 全体負荷が未定義 | scheduler 固定、明示 deny、TTL/総 cap、物理安全試験 |
| Vanilla disc | **P1** | RECORDS+座標照合では race/nearby/standalone を区別できない | world+pos+epoch の冪等状態機械と厳密 mixin gate |
| Protocol / client lifecycle | **P1** | 全 op の認可・strict decode・rate が未契約、token/executor 分離が必要 | 共通認可 decoder、個別 rate、Jukebox 専用 lifecycle |

**集計: P0 = 2、P1 = 11、P2 = 3。Round 2 へ進む前に少なくとも JB-01 / JB-02 を設計書へ反映し、全 P1 の受入れ条件を実装タスク化すること。**

## Round 2A Implementation Patrol (Core / Server / MediaGateway)

- 実施日: 2026-11-30
- 監査: Kimi K3.1 Pro（独立実装パトロール）
- 方法: 指定された Core / Paper plugin / MediaGateway の実 Java ソースを照合し、必要な呼出側・テストも追った。Java ソースは一切変更していない。
- 判定: **実装パトロール不合格。新規 P0 = 2、P1 = 13、P2 = 8。** 特に JB-17 / JB-18 を解消するまで backpack の exactly-once を主張できない。
- 既存テスト: `:fugu-jukebox-core:test :fugu-jukebox:test :fugu-media-gateway:test --no-daemon --rerun-tasks` を実走し、**BUILD SUCCESSFUL（14 tasks executed）**。ただし、以下のイベント cancel、bundle、対人距離、実書込 quota、高速連続 crossfade 等には十分な回帰テストがない。

### Round 1 指摘の実装ステータス

| ID | 状態 | 実装で確認できたこと / 残件 |
|---|---|---|
| JB-01 | **OPEN（P0 gate 未通過）** | `UrlSafety` の全 DNS アドレス検査と `SafeEgressProxy` の接続先 pinning はある。一方、HTTP Host 検証（JB-23）、全転送期限（JB-24）が残り、外部 process を Paper と別権限・強制 network sandbox で動かす仕組みも `ProcessTreeRunner.java:343-351` にはない。 |
| JB-02 | **OPEN（P0）** | instanceId/version/nonce と永続 registry は実装済み。しかし後段イベント cancel（JB-17）、bundle と浅い再走査（JB-18）、保存失敗（JB-19）で正本・アイテム・ブロックが乖離する。 |
| JB-03 | **OPEN（P1）** | bounded drain・deadline・descendant kill の骨組みはある。playlist 累積 quota、子孫取りこぼし、queued shutdown の reservation 解放が未完（JB-20〜22）。 |
| JB-04 | **PARTIAL（P1）** | control 8 threads と stream 24 threads は分離済みで、503 + `Retry-After` もある（`MediaGatewayMain.java:311-323, 888-954`）。それでも slow client の write/read/request deadline がなく stream 面が飢餓する（JB-33）。 |
| JB-05 | **CLOSED（今回範囲）** | `SESSION_UPSERT` / refresh は受信者 UUID 毎に mint され（`PlaybackManager.java:733-801`）、`TAB_ROSTER` は token/URL を持たない。Gateway は query token を拒否し、header-only・hash/kind/dep/exp・HMAC key separation を検査する。 |
| JB-06 | **OPEN（P1/P2）** | 単一 Range、206/416、If-Range、2 MiB header 整合は実装済み。suffix clamp の意味 (JB-35) と、pack の直接 symlink / Jukebox open の TOCTOU（JB-34）が残る。 |
| JB-07 | **OPEN（P1）** | `private, no-store`・CDN no-store・nosniff は実装済みで listener は loopback（`MediaGatewayMain.java:346`、`JukeboxMediaHandler.java:494-499`）。しかし production remote HTTPS 強制と Tunnel ingress 分離はコードで保証されない（JB-36）。 |
| JB-08 | **CLOSED（今回範囲）** | `EqProfile` の deep immutable copy、`EqPolicy` の COW/reset 継承、emitter bypass、revision は実装済み。 Paper 側更新も main thread で直列化される。 |
| JB-09 | **PARTIAL（P2）** | 係数検査・TDF-II・denormal flush・reset・stereo-linked limiter・最大 boost テストはある。crossfade 中の再更新だけ不連続になる（JB-38）。 |
| JB-10 | **CLOSED（今回範囲）** | `VolumeSyncModel` の HELLO gate、75ms coalesce、epoch/revision、echo suppression、master/category を含む最終 gain は実装済み。server も volume revision を単調増加させている。 |
| JB-11 | **OPEN（P1/P2）** | main-thread tick、deny list、per-session/global apply cap、velocity guard はある。立っている tamed mob が除外されず、scan 自体も無制限（JB-28 / JB-29）。 |
| JB-12 | **OPEN（P1）** | `BlockKey + interruptEpoch` の状態機械はあり、IDLE standalone は `VANILLA_PASSTHROUGH`。しかし他 plugin の後段 cancel を織り込まずに interrupt/resume する（JB-27）。 |
| JB-13 | **OPEN（P1/P2）** | strict decode、per-op limit、主要 op の object auth はある。GRAB の距離認可欠落、main queue 無制限、全 op schema fail-safe 未完（JB-30〜32）。 |
| JB-14 | **PARTIAL（P2 / Client は別監査）** | Server の epoch/rate 清掃と `coverRefetchPool.shutdownNow()` はある。ただし refetch は無制限 virtual thread で、disconnect epoch に束縛されない（JB-26）。Client audio/decoder lifecycle は今回範囲外。 |
| JB-15 | **PARTIAL（P2）** | Jukebox media には subject rate + subject/global active cap がある。既存 public pack は依然として全員共通 `30/10s` と `8` gate（JB-39）。 |
| JB-16 | **OPEN（P2）** | ingest log は URL query を除外し、stderr/token/secret を直接出していない。一方、temp/proc-tree/streaming/backpressure 指標が実装されず、JB-20 / JB-26 の復旧検査も合格していない。 |

### 新規指摘

### [P0] JB-17 — BlockPlace / BlockBreak の永続遷移が後段イベント cancel に負ける

- `BackpackProtectionListener.java:86-104` は HIGH で backpack 設置を処理し、`BackpackService.java:281-291` で先に CARRIED→PLACED を永続化する。保護 plugin が HIGHEST で設置を cancel すると、実ブロックは無いのに registry は PLACED となり、手持ちの旧 version/nonce は無効化される。
- `BackpackProtectionListener.java:125-151` は LOWEST で stop/consume まで実行する。所有者でも保護 plugin が後で破壊を cancel すれば、ブロックは残るが registry は CONSUMED、再生は停止する。以後は ownership 保護も外れる。
- 必要対応: early handler では deny 判定だけに留め、最終的に cancel されていないことを MONITOR / 次 tick で検証してから一意の transaction として commit する。cancel 時 rollback と冪等 reconcile も必須。

### [P0] JB-18 — Bundle 内の ItemStack を検査せず、同一 version/nonce の第 2 個を再発行できる

- `BackpackProtectionListener.java:253-287` は player inventory 内の click を概ね許可し、cursor の背負いアイテムを bundle へ入れる操作を拒否しない。`BackpackService.java:380-440` の sanitize / 存在確認は inventory 最上段と cursor だけで、nested bundle/container を見ない。
- その状態で `/jb backpack` を実行すると `BackpackService.java:214-225` が「有効な item が無い」と判断し、同じ version/nonce の新 item を発行する。旧 item を bundle ごとなどこかへ保管すれば、物理的に 2 個の有効 tag が共存する。次の設置で旧 tag が stale になることは、共存時点の exactly-once 違反を解消しない。
- 必要対応: bundle / shulker / 全 nested storage を拒否または再帰走査し、再発行前に owner の全保管場所との照合を行う。通常 survival の bundle を使った回帰テストを追加する。

### [P1] JB-19 — Registry 保存失敗を握りつぶし、全経路で fail-close していない

- 通常 jukebox 設置の `IOException` は `BackpackProtectionListener.java:100-104` で無視され、未登録ブロックが設置される。break 時の consume 失敗も `BackpackProtectionListener.java:149-150` で無視される。
- death/quit では `BackpackService.java:349-362` が drop/inventory/offhand/cursor から先に item を除去し、その後 `BackpackService.java:364-372` で RECOVERY 保存する。保存失敗は warning だけなので、CARRIED の正本と実物が残る場所を欠く。
- 必要対応: 永続化できない操作はイベントを cancel し、recovery 保存に失敗した item は除去せず再試行可能に保つ。crash fault injection を入れる。

### [P1] JB-20 — Process-tree kill に compete window があり、shutdown 中の queued reservation は解放されない

- `ProcessTreeRunner.java:281-339` は descendants を一次 snapshot してから root を順に kill するだけで、Windows Job Object / POSIX process group は使っていない。snapshot 後に生まれた子孫や、root 死亡後の新規子孫は `taskkill` 条件 (`:327-335`) をすり抜け得る。
- `YtDlpIngestService.java:199-211` は `shutdownNow()` 後 5 秒で proxy close と temp sweep に進む。未開始の queued Runnable は `runJob` の finally (`:291-295`) を通らないため、job ID と `QuotaManager` reservation が残る。
- 必要対応: OS レベルの group/job kill、全子孫終了確認、queue drain 時の explicit release、runner 終了後の sweep を行う。

### [P1] JB-21 — Playlist と temp 実書込みが原子 reservation を大幅に超過できる

- job 受理時は 1 件分の `maxJobBytes` だけ予約する（`YtDlpIngestService.java:158-164`）。しかし playlist loop (`:238-258`) は entry ごとに download / transcode を行い、それぞれに同じ上限を独立適用する（`:380-420`）。
- 最後は累積値を無検査で `commitReservation` に渡す（`:292`）が、`QuotaManager.java:96-113` は予約・user/global limit を超えてもそのまま加算する。`wrapCountedStream` (`QuotaManager.java:195-221`) は production では一度も使われず、input + encoded + viz + cover の同時 temp/persist bytes も止まらない。
- 必要対応: playlist 全件分の予約/逐次追予約、全出力の counted sink、超限時の commit 拒否と rollback を原子的に行う。

### [P1] JB-22 — duration=0/unknown を許し、実メディア長と cover 時間を再検査していない

- metadata の duration は `duration > 0` のときだけ検査される（`YtDlpIngestService.java:331-334`）。yt-dlp の flat entry / live stream で 0・欠損なら、そのまま download と transcode を通す。viz から実長を得ても `policy.isDurationAllowed` を再適用していない（`:434-451`）。
- `remainingTimeout` は期限超過後も最低 5 秒を返す（`:538-540`）。cover search (`:455-464`) には deadline/cancel token が無く、直列 HTTP timeout と API rate sleep が job deadline の外で続く。
- 必要対応: unknown duration は download 前に拒否または実長 probe を必須とし、transcode 後・viz 後の実長を再検査する。全 stage 共通の絶対時刻と cancel-aware HTTP/sleep を使う。

### [P1] JB-23 — Absolute-URI は検証するが、HTTP Host header は未検証のまま upstream へ渡す

- `SafeEgressProxy.java:228-239` は absolute-URI の host/IP/allowlist を検査する。一方 `:253-278` は client supplied `Host` をそのまま outbound request へ残し、存在する場合は safe URL から再生成しない。
- したがって許可 domain の IP に接続しながら、別 domain や内部向け virtual-host 名を Host へ指定できる。optional domain allowlist の目的を bypass し、reverse proxy 背面の別 virtual host へ到達し得る。
- 必要対応: 受信 Host は常に破棄し、検証済み authority（IPv6 brackets を含む）からただ 1 個再生成する。Content-Length / Transfer-Encoding の矛盾も明示拒否する。

### [P2] JB-24 — Proxy の SO_TIMEOUT は read idle だけで、総 transfer 時間と write blocking を止められない

- `SafeEgressProxy.java:203-217, 282-300` の upstream timeout は read idle だけであり、`copyStream` (`:334-340`) / `copyBounded` (`:343-354`) には総 byte・総時間・write deadline がない。30 秒未満ごとの trickle response や blocking write は 64 connection permits と virtual thread を占有し続ける。
- 必要対応: connect とは別に request 全体 deadline と転送量 limit を設け、両方向を close/cancel で確実に解放する。

### [P1] JB-25 — ImageIO decode 後の寸法検査では decompression bomb を防げない

- `CoverArtService.java:322-333` は先に `ImageIO.read` で全画像を decode し、その後で 4096 上限を確認する。2 MiB 以下の圧縮画像でも巨大な width/height を宣言されると、上限判定前に巨大メモリを要求し、Paper process を OOM させ得る。
- 必要対応: `ImageReader` で decode 前に寸法・pixel 数・memory estimate を reject し、decode 自体にも専用 resource limit を掛ける。

### [P2] JB-26 — Cover refetch は無制限 virtual thread + 長い sleep で、join/disconnect/cancel に従わない

- `JukeboxChannelHandler.java:69` は `newVirtualThreadPerTaskExecutor` で、`:411-449` の各 refetch を無制限投入する。`CoverArtService.java:426-448` の interrupt はフラグ復元だけで処理を中止せず、次の HTTP/search へ進む。古い player epoch の完了後更新も再検証しない。
- 必要対応: global/user bounded queue、job ID + connection epoch の cancel、API sleep/HTTP/callback の全段階での中断確認を行う。

### [P1] JB-27 — Disc insert/eject/hopper の副作用を最終イベント結果の前に実行している

- insert は `BackpackProtectionListener.java:213-231`、hopper insert は `:324-339` で、後段 handler が cancel する前に custom session を停止して DISC_INTERRUPT へ進める。
- eject は `:198-210`、hopper eject は `:341-347` で、指定 tick 後に実 disc の有無と新 epoch を確認せず resume task を schedule する。保護 plugin が eject/hopper move を cancel しても custom が再開し、vanilla + custom の二重再生が起こり得る。
- 必要対応: MONITOR/次 tick で最終 inventory/block state を確認し、実際に起こった disc 遷移だけを epoch 付き中央 handler へ反映する。

### [P1] JB-28 — 立っている tamed pet が headbang 対象から抜けている

- `MobHeadbangService.java:183-214` は `Sittable.isSitting()` だけを candidate flag にしており、`Tameable.isTamed()` を収集していない。`MobHeadbangFilter.java:68-115` にも tamed 判定はない。お座りしていない犬・猫等へ setRotation / setVelocity が入り、pet AI と干渉する。
- 必要対応: tamed/owner 付き、未指定の NPC/plugin metadata を deny-by-default で除外する。

### [P2] JB-29 — Global cap は apply だけで、密集 session 数 × entity scan と候補生成を制限できない

- `MobHeadbangService.java:68-105` は各 session で `getNearbyEntities`、distance 計算、PDC/scoreboard tag 走査を全件実行してから、`:111-115` の global cap を呼ぶ。複数 jukebox が重なると同じ mob を session 毎に再走査する。
- 必要対応: world/chunk/entity 単位の共有 scan、session/world 毎の scan budget、処理時間計測を入れる。

### [P1] JB-30 — GRAB_TRACK の明示 sessionId/ownerUuid が聴取距離と object auth を bypass する

- `ProtocolAuthRouter.java:216-224` は GRAB_TRACK を含まず default 許可になる。`PlaybackManager.java:531-548` も、明示された sessionId / ownerUuid から得た target に距離・world・listener 確認がない。nearest fallback だけ距離を使う。
- TAB roster が公開する識別子を使い、遠方/別 world の再生曲を自分の library へ取得できる。`autoPlay` を連打する必要はなく、library 取得自体が越権である。
- 必要対応: router と manager の双方で現在の world/range/session 状態を再検証し、他人 session の明示選択も同じ認可 rule に通す。

### [P1] JB-31 — Per-op rate limit 前の main-thread scheduling が無制限で、28 KiB frame も複製される

- `JukeboxChannelHandler.java:119-138` は Netty 受信ごとに最大 28 KiB を clone し、`runTask` へ無制限 enqueue する。実際の `router.route` / rate limit は main thread 到達後（`:141-148`）なので、 flood は rate limit より先に memory と main queue を消費する。
- 必要対応: 受信側の軽量 token bucket + bounded dispatcher、per-player pending cap、超過時の即 drop を導入する。

### [P2] JB-32 — 全 op の args schema は router で完結せず、dispatcher 例外が main-task 上へ逃げる

- `ProtocolAuthRouter.java:165-227` は一部 op と引数だけを検査し、多くの op は default 許可となる。`:136-140` の dispatcher 呼出は decode/auth の try/catch の外であり、例えば `PLAY_TRACK` の `trackId` 欠落は `JukeboxChannelHandler.java:272-276` の `requireString` が例外を投げる。安全な reject result にならない。
- 必要対応: 全 op を typed schema で validate し、dispatch 境界も捕捉して INVALID_ARGS として終了させる。validation fuzz を各 op に追加する。

### [P1] JB-33 — 2 MiB cap だけでは MediaGateway の slow-client worker 占有を解決できない

- pool は分離されたが、`JukeboxMediaHandler.java:277-307` は FileChannel から response OutputStream へ同期送る。read/write/idle/request 総時間の deadline はない。subject/global semaphore (`:179-200`) は write が返るまで解放されない。
- pack/upload/jukebox が同じ `streamExecutor` (`MediaGatewayMain.java:370-372, 505-580, 855-858`) を使うため、低速接続が 24 workers と queue を消費すれば media 面は停止する。health/token が control pool で生きることは改善だが、JB-04 の受入れ条件には未達である。
- 必要対応: transport socket deadline または async streaming、absolute request deadline、切断時の即時解放と fairness を実装する。

### [P1] JB-34 — Pack は symlink を直接たどり、Jukebox の open 後検査は opened handle を検証していない

- `MediaGatewayMain.java:1029-1053` は `Files.isRegularFile(file)` とその後の `newInputStream(file)` が symlink をたどるため、root 外 file への `<hash>.zip` symlink をそのまま配信する。
- `JukeboxMediaHandler.java:400-427` は Windows 等では `NOFOLLOW_LINKS` 失敗時に follow-open へ fallback し、open 後も「現在の pathname」の attrs/realpath を調べるだけで、開いた channel の実体/fileKey を照合しない。攻撃者が check-open-check の間に file を入替えて元へ戻せば、別実体の channel を返せる。
- 必要対応: pack も NOFOLLOW で開き、Jukebox は `SecureDirectoryStream` 相当で open する。opened handle の属性を正とし、fallback follow-open を許可しない。

### [P2] JB-35 — 2 MiB clamp が suffix Range の「末尾」意味を壊す

- `HttpRangeParser.java:128-141` は `start=fileSize-suffix` を計算した後、その start から 2 MiB を返す。`suffix > 2 MiB` のとき、要求した suffix 区間の先頭側を返し、実ファイル末尾を含まない。末尾から container metadata を読む client は誤データを受け取る。
- 必要対応: suffix 要求の end は常に `fileSize-1` とし、cap するなら `start=max(0, fileSize-maxChunkBytes)` 側を短くする。`suffix > cap` の回帰テストを追加する。

### [P1] JB-36 — Production remote mediaBaseUrl に HTTPS 強制がなく、Bearer を平 HTTP へ送れる

- `JukeboxConfig.java:138-153` は production でも `http/https` の両方を normalize し、`:323-334` は remote へその origin を返す。設定不備時の fallback も loopback HTTP (`:139-140`) である。remote HTTP が設定されると Authorization Bearer が盗聴・改変可能で、loopback fallback では外部 client が自分自身へ接続する。
- 必要対応: production remote には HTTPS origin を fail-closed で必須化し、loopback HTTP は loopback client 専用に限定する。Tunnel では `/v1/jukebox/` 等の意図した GET 以外、control/token/upload への ingress を拒否する。

### [P2] JB-37 — Hotbar full メッセージが要求 literal と一致しない

- 実装定数は `BackpackHotbarPolicy.java:17` の `ホットバーを開けてください` で、`BackpackService.java:175-180, 216-221, 248-251, 303-308` も同じ文字列を送る。要求される正確な文言は **`「ホットバーを開けてください」`** で、角括弧が不足している。chat / TOAST とも一致させ、Byte/Unicode 単位のテストを固定する。

### [P2] JB-38 — Crossfade 中の profile 再更新が直前の混合出力を捨て、波形が跳ぶ

- `ParametricEqProcessor.java:142-160` は boundary ごとに `previousChain=activeChain` とする。A→B の 64 sample crossfade 中に B→C が来ると、現在の A/B blended output ではなく B chain を old とするため、その sample で B 100% 相当へ不連続に戻る。
- 最大値・NaN・stereo balance の対策は有効だが、連続 EQ 変更時の click 防止という JB-09 条件は未完である。現在の混合 chain/output を crossfade の新起点として扱うか、更新を現在の fade 完了まで coalesce し、複数更新を block ごとに注入するテストを追加する。

### [P2] JB-39 — Public pack の全員共通 rate/gate は未分離のまま残っている

- `MediaGatewayMain.java:285-286` は単一 `TokenRateGate(30,10s)` と `Semaphore(8)` を作り、`:1039-1045` で `packRate.allow("packs")` を全 client 共通に消費する。JB-15 で追加された subject 別制御は Jukebox だけで、既存 pack の slow client / request flood は全員を拒否できる。
- 必要対応: trusted transport context の client key 別 rate + active cap と fair global admission を pack にも適用する。forwarded header を無検証で信用しない。

### Round 2A 完了条件

1. JB-17 / JB-18 を修正し、保護 plugin cancel×place/break、bundle→再発行、death×keepInventory、creative clone、hopper、保存失敗で「registry + block + inventory + recovery」の物理合計が常に 1 であることを実イベントテストで確認する。
2. JB-20〜25 / JB-33〜34 を修正し、playlist 50 件・unknown duration・巨大圧縮画像・quota 超過・子孫生成競合・slow client・symlink 入替競合を adversarial test 化する。
3. JB-27〜32 を修正し、後段 cancel、遠距離 GRAB、main queue flood、全 op malformed args、standing tamed pet、複数 session 密集時の tick 予算を確認する。
4. その後も残る P2（suffix、HTTP制約、hotbar literal、連続 crossfade、pack fairness、cover lifecycle）を解消してから Round 2B または実機受入れへ進む。

**結論: 既存の 3 module 全テストは PASS だが、実装の release gate は P0/P1 未解消のため FAIL。Round 1 の主要防御はかなり追加されている一方、exactly-once・quota・認可・イベント確定性に実証可能な穴が残っている。**

## Round 2A Implementation Patrol (Security / Ingest / Backpack / Disc / Gateway)

No P0 finding. The following implementation issues require fixes:

- **[P1] Playlist imports can exceed the per-job byte reservation.** `fugu-jukebox/src/main/java/dev/fugu/jukebox/ingest/YtDlpIngestService.java:159` reserves only `maxJobBytes`, but `:253-257` processes every entry and `:380` / `:420` apply that full limit independently to each item. **Fix:** enforce one aggregate remaining-byte budget across all staged, audio, visualization, and cover artifacts, refusing publication before the job exceeds its reservation.
- **[P1] Cover downloads have a DNS-rebinding path when no loopback proxy is configured.** `fugu-jukebox/src/main/java/dev/fugu/jukebox/cover/CoverArtService.java:363` validates one DNS resolution, while `:370-373` opens a direct connection that resolves the hostname again when `egressProxy` is null. **Fix:** require the pinning `SafeEgressProxy` for remote fetches (fail closed if absent), or connect to the validated pinned address while preserving correct Host/TLS hostname verification.
- **[P1] Block-break handling mutates persistent state before cancellation is final.** `fugu-jukebox/src/main/java/dev/fugu/jukebox/service/BackpackProtectionListener.java:125-151` runs at `LOWEST` with `ignoreCancelled=false` and stops playback, removes the hologram, and consumes the registry instance even if the break is already cancelled or is cancelled later; the placed block can then lose its registration/item state. **Fix:** perform only authorization cancellation at `LOWEST`; defer irreversible side effects to `MONITOR` with `ignoreCancelled=true` (and verify removal), or verify the block is gone on the next tick.
- **[P1] Windows/no-`NOFOLLOW` fallback reopens a symlink race.** `fugu-media-gateway/src/main/java/dev/fugu/media/gateway/JukeboxMediaHandler.java:400-427` falls back to a following open, then validates the pathname rather than the file actually opened; a path swapped around the open/checks can leave the returned channel referring to a different file. **Fix:** fail closed when no-follow open is unavailable or use descriptor-relative secure opening plus verification of the opened descriptor, not subsequent pathname attributes.
- **[P2] Disc state transitions occur before Bukkit outcomes are final.** `fugu-jukebox/src/main/java/dev/fugu/jukebox/service/BackpackProtectionListener.java:198-234` interrupts/resumes at `HIGH`, and `:314-348` repeats this for hopper events without `ignoreCancelled=true`; later cancellation or a failed vanilla transfer leaves phantom disc interrupts or resumes custom audio without an eject. **Fix:** observe at `MONITOR` with cancelled events ignored, then verify actual jukebox disc contents next tick before applying epoch-checked transitions.
- **[P2] Image dimensions are checked only after full decode.** `fugu-jukebox/src/main/java/dev/fugu/jukebox/cover/CoverArtService.java:326-334` calls `ImageIO.read` before enforcing `MAX_DECODE_DIMENSION`, so a compressed oversized image can exhaust heap before the guard runs. **Fix:** use `ImageReader` to inspect and bound dimensions/pixel count before decoding or allocating the image.
- **[P2] Published audio can escape quota accounting on later failure.** `fugu-jukebox/src/main/java/dev/fugu/jukebox/ingest/YtDlpIngestService.java:423-429` moves audio into the library before analysis/cover/registration at `:431-491`; an exception bypasses `IngestOutcome`, and the outer cleanup at `:291-295` deletes only the item directory and commits bytes already accumulated from earlier items. **Fix:** publish only after all failure-prone stages succeed, or explicitly roll back newly published artifacts / charge their bytes on every failure path.
- **[P2] Unknown metadata duration bypasses duration policy.** `fugu-jukebox/src/main/java/dev/fugu/jukebox/ingest/YtDlpIngestService.java:331-334` validates only positive reported durations, while the computed duration at `:434-451` is never rechecked. **Fix:** reject missing duration unless a bounded probe establishes an allowed actual duration, and enforce the policy on decoded duration before track registration.
- **[P2] Disc coordinator retains dead block entries indefinitely.** `fugu-jukebox/src/main/java/dev/fugu/jukebox/service/VanillaDiscCoordinator.java:163-176`, `:227-245`, and `:251-260` replace entries with `IDLE` instead of removing them, including on block invalidation. **Fix:** remove entries once no custom snapshot or active disc remains, especially in `onBlockBreakOrInvalidated`.
- **[P2] Proxy close/accept race can leak a client socket and permit.** `fugu-jukebox-core/src/main/java/dev/fugu/jukebox/core/security/SafeEgressProxy.java:122-131` adds the client before `workerPool.execute`; `close()` can concurrently shut down the pool and clear `activeSockets`, making submission throw `RejectedExecutionException` before worker cleanup runs. **Fix:** catch submission rejection and remove/close that client and release its permit, while rechecking `running` before submission.

## Round 2B Implementation Patrol (Client / Mixins / OpenAL / Renderer / Headbang)

- **[P1] Range responses are fully heap-buffered, defeating progressive streaming and permitting OOM on large/Range-ignoring responses.** `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/jukebox/ProgressiveRangeAudioSource.java:270,420,432,440-442` uses `BodyHandlers.ofByteArray()` and only writes after the entire response arrives. A regular `200` (or an oversized `206`) can allocate the whole track and exhaust the client heap. **Required fix:** use a streaming body handler, enforce the requested chunk bound while copying to disk, abort oversize/misbehaving responses, and preserve cancellation/close semantics.
- **[P1] Download completion/cache commits do not validate Range semantics and can persist truncated or corrupt audio.** `ProgressiveRangeAudioSource.java:425-454,461-464` treats every `416` after offset zero as EOF, accepts `200` at any offset, and advances by arbitrary `206` bodies without checking `Content-Range` start/end against the request. Early `416` therefore marks a partial file complete; repeated/wrong ranges are cached under the track hash. **Required fix:** accept `200` only for the initial full-file response; for every `206`, require exact start and `end-start+1 == body.length` plus a consistent total; accept `416` as EOF only when a valid `Content-Range: bytes */N` proves `offset == N` (otherwise fail and do not commit).
- **[P2] OpenAL playback starts after the first 40 ms buffer instead of priming the queue, making network/decode jitter produce repeated underruns.** `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/jukebox/JukeboxAudioEngine.java:657-669,719-735` calls `applyLiveSourceState()` after each queue operation, and that method starts every non-playing source. **Required fix:** queue/prime the initial buffers before the first `alSourcePlay`, then start once; subsequently restart only an unintended stopped/underrun source, respecting pause state.
- **[P2] Deferred option synchronization can overwrite newer slider input with stale captured values.** `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/jukebox/JukeboxVolumeSync.java:123-145` captures `own/others` before `Minecraft.execute`; while queued, a user change updates the controller but the stale apply later sets the sliders with callbacks suppressed, leaving UI and effective volume divergent. **Required fix:** coalesce pending applies and read the bound controller's latest values on the client thread (or use a monotonic revision and discard stale jobs).

No additional actionable defect was confirmed in the three mixins, world-cover renderer, or `MobHeadbangService.java` within this read-only patrol.

## Round 3 Final Verification Patrol

- Date: 2026-11-30
- Auditor: Kimi K3.1 Pro (independent final verification)
- Method: targeted source inspection only; no Java files changed and Gradle was not rerun. The supplied `docs/audits/b131-gradle-test.log` records `BUILD SUCCESSFUL` with 32 actionable tasks.
- Scope: every JB-17 through JB-39 finding, the additional Round 2A disc/proxy P2 findings, and all four Round 2B findings. Duplicate Round 2A reports are folded into their corresponding JB IDs below.

| Finding | Severity | Status | Verification evidence / remaining issue |
|---|---:|---|---|
| JB-17 place/break finality | P0 | **CLOSED** | Place and break authorization is separated from mutation; irreversible work is at `MONITOR, ignoreCancelled=true` (`BackpackProtectionListener.java:113-160,184-245`). |
| JB-18 nested backpack duplication | P0 | **CLOSED** | Bundle/shulker/container insertion is blocked and lookup, sanitization, recovery, and reissue checks recurse through nested items (`BackpackProtectionListener.java:348-409`; `BackpackService.java:151-235,601-803`). |
| JB-19 persistence fail-close | P1 | **CLOSED** | Placement/break failures cancel the operation; recovery is persisted before physical removal and failed IDs are retained (`BackpackService.java:454-491,549-599`). |
| JB-20 process-tree/shutdown cleanup | P1 | **CLOSED** | Repeated descendant convergence, forcible termination, Windows tree kill, and waits are present; queued and remaining jobs release reservations (`ProcessTreeRunner.java:298-399`; `YtDlpIngestService.java:253-287`). |
| JB-21 aggregate quota/atomic publish | P1 | **OPEN** | Aggregate staging accounting and commit fail-close exist, but permanent publication still uses the full reservation remainder instead of the aggregate budget remainder; see the remaining P1 below. |
| JB-22 duration/deadline gates | P1 | **CLOSED** | Unknown duration requires an allowed probe, decoded duration is rechecked before publication, cover work shares cancellation/deadline, and no artificial timeout floor remains (`YtDlpIngestService.java:457-468,566-590,694-720,976-984`). |
| JB-23 proxy Host/smuggling | P1 | **CLOSED** | Incoming Host is discarded and canonical authority is regenerated; ambiguous/unsupported request framing is rejected (`SafeEgressProxy.java:367-468`). |
| JB-24 proxy transfer deadline | P2 | **CLOSED** | Requests now have an absolute deadline and transfer budget with close/abort handling (`SafeEgressProxy.java:105-125,245-308`). |
| JB-25 image/SSRF fail-close | P1 | **CLOSED** | `ImageReader` checks dimensions/pixels before `read`; cover HTTP requires the pinned proxy and returns null without it (`CoverArtService.java:475-520,554-565`). This also closes the duplicate Round 2A DNS-rebinding P1. |
| JB-26 cover lifecycle | P2 | **CLOSED** | Bounded four-thread/16-queue pool, disconnect cancellation, 20-second deadline, and epoch checks are present (`JukeboxChannelHandler.java:66-69,179-195,227-255,662-717`). |
| JB-27 disc transition finality | P1 | **CLOSED** | Interact/hopper transitions are observed at MONITOR and verified against actual disc state next tick with epoch checks (`BackpackProtectionListener.java:311-330,436-494`). |
| JB-28 tamed pet exclusion | P1 | **CLOSED** | Tamed/owned candidates are flagged and rejected (`MobHeadbangService.java:204-236`; `MobHeadbangFilter.java:111`). |
| JB-29 entity scan cap | P2 | **CLOSED** | A tick-global scan budget and cross-session entity deduplication bound scanning (`MobHeadbangService.java:72-126`). |
| JB-30 GRAB object/distance auth | P1 | **CLOSED** | Router and playback manager both revalidate explicit targets for same-world/audible range (`ProtocolAuthRouter.java:446-467`; `PlaybackManager.java:529-580`). |
| JB-31 Netty inbound guard | P1 | **CLOSED** | Per-player token bucket and 16-pending cap run before frame cloning/main-thread scheduling, with release on every path (`JukeboxChannelHandler.java:71-163,264-301`). |
| JB-32 full op validation | P2 | **CLOSED** | Every valid C2S op has a validator; argument and dispatcher `IllegalArgumentException`s become safe rejects (`ProtocolAuthRouter.java:121-153,177-201`). |
| JB-33 gateway streaming isolation/deadline | P1 | **CLOSED** | Jukebox has a dedicated bounded executor and scheduled absolute request deadline that closes channel/exchange; pack streaming also has a deadline (`MediaGatewayMain.java:542-587,637-646,1131`; `JukeboxMediaHandler.java:371-490`). |
| JB-34 no-follow open | P1 | **CLOSED** | Jukebox secure/no-follow paths fail closed without a following fallback; `/packs/` uses the same safe open (`JukeboxMediaHandler.java:545-605,841-857`; `MediaGatewayMain.java:1306-1320`). |
| JB-35 suffix tail clamp | P2 | **CLOSED** | Suffix responses clamp the start while preserving `end=fileSize-1` (`HttpRangeParser.java:128-142`). |
| JB-36 production HTTPS | P1 | **CLOSED** | Remote production origins require HTTPS unless the explicit legacy override is enabled; loopback HTTP is returned only to loopback clients and remote failure yields an empty origin (`JukeboxConfig.java:380-423`; `JukeboxChannelHandler.java:340-352`). |
| JB-37 exact hotbar literal | P2 | **CLOSED** | Shared constant is exactly `「ホットバーを開けてください」` and is used for chat/toast (`BackpackHotbarPolicy.java:17`; `BackpackService.java:304-314`). |
| JB-38 repeated crossfade update | P2 | **CLOSED** | Updates coalesce in `pendingEq` until the active 64-sample fade completes rather than replacing its old chain (`ParametricEqProcessor.java:154-176`). |
| JB-39 per-client pack fairness | P2 | **CLOSED** | Transport-IP keyed rate/concurrency admission plus global admission is used for packs; forwarding headers are ignored (`MediaGatewayMain.java:240-345,1283-1304,1350-1450`). |
| Round 2B heap-buffered Range responses | P1 | **CLOSED** | `BodyHandlers.ofInputStream()` and bounded disk copying are used; oversize/truncated bodies fail without cache commit (`ProgressiveRangeAudioSource.java:307-356,544-769`). |
| Round 2B Range/cache semantic validation | P1 | **CLOSED** | Initial-only 200, exact 206 start/length/total consistency, and proof-based 416 EOF are enforced before `completedDownload` permits commit (`ProgressiveRangeAudioSource.java:581-738,892-917`). |
| Round 2B OpenAL priming | P2 | **CLOSED** | Three initial buffers precede playback, short EOF is primed explicitly, and pause/underrun handling is gated by `primed` (`JukeboxAudioEngine.java:659-715,749-777`). |
| Round 2B deferred volume sync | P2 | **CLOSED** | Pending applies coalesce and the client-thread flush reads the controller's latest values (`JukeboxVolumeSync.java:140-195`). |
| Additional Round 2A disc-entry retention | P2 | **CLOSED** | Dead IDLE entries are removed and block invalidation removes the entry (`VanillaDiscCoordinator.java:179-180,232-269`). |
| Additional Round 2A proxy close/accept race | P2 | **CLOSED** | Running state is rechecked and rejected execution removes/closes the client and releases its permit (`SafeEgressProxy.java:191-241`). |

### Remaining issues

- **[P1] JB-21 remains OPEN — permanent publication can exceed the aggregate job byte budget.** `fugu-jukebox/src/main/java/dev/fugu/jukebox/ingest/YtDlpIngestService.java:734-750` passes `job.reservedBytes - committedBytesSoFar` to publication, and `:789-817` uses that value for final audio/viz/cover writes. It does not use `jobBudget.remainingBytes()` or consume those final writes from `jobBudget`, even though the staged input, encoded audio, viz, and cover were already charged at `:633,664,691,729`. Thus staged bytes plus simultaneous permanent copies can exceed the reservation despite the commit-time persisted-byte check. Publication must use the aggregate remaining budget (and account/rollback final writes atomically), not the original reservation remainder.
- No remaining P0 or P2 issue was confirmed in the requested scope.

**Final tally: P0 = 0, P1 = 1, P2 = 0. Verdict: `NO-GO` (JB-21 must be closed before release).**

## Round 4 Micro-Patrol (JB-21 Closure)

- **JB-21: CLOSED.** publishStagedArtifacts preflights all new permanent audio/viz/cover bytes against jobBudget.remainingBytes(), bounds each counted permanent write by the remaining budget, and consumes the bytes written after every artifact. This prevents staged plus simultaneous permanent copies from exceeding the aggregate reservation.
- Rollback coverage remains in place: the hardening test forces LibraryStore.addTrack failure and verifies removal of every newly written audio/viz/cover artifact and no media-asset registration. Aggregate-budget tests also verify fail-before-publish behavior, exact remaining-budget accounting, and successful publication.
- Gradle evidence supplied for this patrol: BUILD SUCCESSFUL, 32/32 tasks executed. No Gradle run or Java edits performed.
- **Final verdict: GO - P0=0 / P1=0 / P2=0.**
