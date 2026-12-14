# B-234a: Fugu TV Wave 1 — 純 Java コア契約（fugu-tv-core）・3D テレビ家具素材・制御動画フィクスチャ

- **作成日**: 2026-12-13（同日 再々監査反映完全版 v4）
- **状態**: `CLOSED`（2026-12-13 12:42 JST Wave 1 全品質ゲート＆独立パトロール `PASS (P0=0, P1=0)` 達成／同日 `main` 統合済み `e2789fb9`［実装 `796f0c42`］）
  - 2026-12-13 11:12 JST ユーザーより v4 単一規範に基づく **Wave 1 (`B-234a`) のみの着工明示承認** を受領（B-238 本接続・外部視聴・補助バイナリ配布・公式認可・本番配備は未承認のまま明確に分離）。
  - 実測検証報告書: [2026-12-13-B-234a-verification.md](../audits/2026-12-13-B-234a-verification.md)（3D 生成 0 エラー / `:fugu-tv-core:test` **96/96 PASS・0 fail・0 skip** / B-219 隔離 3 ケース PASS・元ツリー不変 / 制御動画共通原点 PTS・240 枚 6,000 セル 0 不一致）
  - 独立パトロール報告書: [2026-12-13-B-234a-patrol.md](../audits/2026-12-13-B-234a-patrol.md)（第 1 回指摘 13 件すべて修正後、第 2 回再監査 #1 `PASS (P0=0, P1=0, P2=2)`・#2 `PASS (P0=0, P1=0, P2=0)`）
- **親計画・監査基準**: [B-234 親計画（本 worktree 単一規範同期済み）](B-234-FUGU-TV-FIRETV-SYNC-WATCH.md) / 親計画監査版 `C:\Users\12100f\Desktop\監査\B-234-FUGU-TV-FIRETV-SYNC-WATCH.md` / 再々監査版 `C:\Users\12100f\Desktop\監査\B-234a-FUGU-TV-CORE-AND-MODELS-V3-RECHECK.md` / `B-219` 正本 / `B-238` 監査版
- **ブランチ / Worktree**: `feat/b234a-fugu-tv-core-and-models` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b234a-fugu-tv-core-and-models`
- **レーン ID**: `ses-b234a-fugu-tv-core`
- **詳細設計メモ**: [2026-12-13-B-234a-design.md](../audits/2026-12-13-B-234a-design.md)（v4）
- **担当モジュール**: `fugu-tv-core`（新設）, `settings.gradle.kts`（B-233a と共有、着工前調整・統合直列化対象）, `distribution`（**新規ファイルのみ**: `resourcepack/fugu-tv/**`, `spikes/tv-models/**`, `scripts/build-tv-resourcepack.ps1`, `scripts/generate-tv-test-fixture.ps1` — 共有 `build-unified-resourcepack.ps1` は非改変）

---

## 1. 位置づけ・単一規範・範囲・並列排他

本バッチは `B-234`（Fugu TV：3D テレビ家具 × Fire TV 風ホーム × 同時視聴）の **Wave 1 (`B-234a`)** として、具象環境に依存しない **純 Java コア契約モジュール `fugu-tv-core`**、**3 サイズ 3D テレビ家具静的素材＆生成/使い捨て 2 ツリー隔離統合検証**、および **オフライン合成制御動画フィクスチャ生成＆共通タイムライン PTS 全数デコード実測基盤** を構築する。

### 単一規範の確定（親計画との衝突解消済み）
- 本 worktree 内の親計画 [B-234-FUGU-TV-FIRETV-SYNC-WATCH.md](B-234-FUGU-TV-FIRETV-SYNC-WATCH.md) における旧ワイヤー仕様（`65,536B`/`131,072B`・旧 `FTS1`・Treasury 衝突の旧 `FTA1`）、Wave 1 認証マスク、共有 `build-unified-resourcepack.ps1` 直接統合、および §6 旧 Wave 1 着手テンプレートは **無効化・改訂済み** であり、**本計画書（v4）と設計メモ（v4）を実装チームの唯一規範**とする。
- `main` 側の同名親計画は並列隔離規律により直接編集せず、本ブランチの `main` 統合時に同時同期する。

### 範囲の厳格な境界
- **本 Wave に含むもの**: `fugu-tv-core`（JDK 25 `java-library`・外部ランタイム依存 0・テスト JUnit 5 のみ）の契約・純粋ロジック・決定論フィクスチャ単体試験、`distribution` 内の独立共有幾何契約 JSON・新規 TV 静的素材・生成検証・使い捨て 2 ツリーによる無改変元ビルダー B-219 隔離統合互換検証・合成制御動画生成＆共通 PTS 全数デコード実測スクリプト。
- **本 Wave に含まないもの（別 Wave・未実装・未検証）**:
  - Paper `fugu-tv` の配置・保護・回収・SQLite・購入・`/tv`（既定は `B-238` 統合後の `B-234b`。**2026-12-14 先行例外承認〔承認①＋②〕**: 一般販売・外部取得・公開履歴・`/menu` 公開・`FTC1` 購入配線・管理者発行・管理者無返却削除・自動返金・中断後郵便自動再送をすべて物理封止 OFF とした中核基盤のみ Wave 2A `B-234b` として先行し、トビ棚統合・`/menu` 公開・一般販売・単一返金/郵便再送実運用は Wave 2B `B-234b-2` 以降の独立ゲートへ分離）。
  - 映像/音声の実取得・OpenAL・`DynamicTexture`・`V` キー単一ディスパッチ・Jukebox ダッキング（→ `B-234c`）。
  - Fire TV ホーム UI・個人アカウント連携（公式認可/規約再確認）・公開履歴運用・2 クライアント同時出力実測（→ `B-234d`）。
  - 外部サイトへの実ネットワーク接続テスト、DRM 復号、認証情報抽出・制限回避、Paper/Gateway での動画中継・変換・再配布。
  - 本番サーバー・`pins.json`・本番データ・作業枝での `docs/STATUS.md` / `docs/NEXT-CONTEXT.md`・`fugu-companion-*` / `fugu-command-hub` / `fugu-core-api`・共有 `build-unified-resourcepack.ps1` の変更、生成済み ZIP / MP4 の git コミット。

### 並列レーンと共有ファイルの扱い
- `fugu-companion-*` / `fugu-command-hub` / `fugu-core-api` は変更対象外。
- **`settings.gradle.kts` は `ses-b233a-blockgen-worker-and-spi`（B-233a）と共有**。着工前に共有ファイルの担当・編集枠・統合順を確定し、同一ファイルの担当競合中は A1 の `settings.gradle.kts` 編集を止める。未編集の静的観測を今後の排他とみなさない。専用 worktree 内の Lane A1 は `include(...)` 末尾へ `"fugu-tv-core"` の 1 行のみ追加する。`main` 統合は `merge` リースで 1 本ずつ直列化し、実行時は必ず `-Owner ses-b234a-fugu-tv-core -Resources merge -DurationMinutes 10 -TtlMinutes 20 -Wait -Json` と `check-main-clean`・取得結果を確認（`docs/ops/PARALLEL-SESSIONS.md:81-87`）、完了後は `try / finally` 相当で確実にリースを解放し、両バッチ統合後に `fugu-tv-core` / `fugu-blockgen-worker` の登録が各 1 件であることを確認する。
- `distribution` は `ses-b185-cooking` / `ses-b240-cooking-ui` / `ses-b235-lounge-lifegame` とモジュール共有するが、既存共有スクリプト・既存パックは一切変更せず新規ファイルのみ追加し、検証成果物は使い捨ての一時ディレクトリへ分離する。作業開始直前・統合直前に `fugu-coord.ps1 status` と `check-main-clean` と担当範囲を確認し、重複時は非重複作業のみ進める。

---

## 2. 維持仕様と v4 再々監査反映契約

| 領域 | 確定契約（全監査指摘反映・実装規範） | 照合根拠 |
|---|---|---|
| 通信責務の境界 | 動画本体は将来も各クライアントが適法な経路で直接取得し、Paper/Gateway で中継・変換・再配布しない。同期制御通信は発生する | 親計画監査版・再々監査 §2 |
| メディア参照と未確認 (`UNVERIFIED`) 分離 | `TvMediaUrlParser` はサービス候補・正規化 ID・URL 形状ヒントを構造化するだけで、パース直後は必ず **`accessStatus=UNVERIFIED`・`seekability=UNKNOWN`**（Live URL 形状は `liveHint=true` の別軸）。YouTube 通常/Shorts や `.mp4`/`.webm` 拡張子だけでは公開・シーク可とみなさない。公開履歴・公開ランキング投入（原案 50 件/30 日は後続承認連動）は公式経路確認済みの **`VERIFIED_PUBLIC` のみ許可**。任意公開ホスト接続可を保証せず、URL/Content-Type のみを認可に使わない | 再々監査 §2（39行） |
| SSRF 防御と **`src/test` 完全隔離** | コア (`src/main`) は純粋 URL 判定と依存注入した名前解決 (`DnsResolver`)・リダイレクトホップ・Content-Type 検査のみ。外部接続テストは Wave 1 に含めない。**配布コア (`src/main`) に loopback 許可 API やテスト切替を一切置かず**、loopback フィクスチャ検証は `src/test` のテスト専用ヘルパ/フィクスチャへ完全隔離する。後続 Wave では実行器・各リダイレクト・実接続先・補助プロセスまで同一境界を強制することを必須条件とする | 再々監査 §2（40行） |
| ワイヤ Magic 分離＆5 フレーム契約 | Treasury 使用済み `FTA1` を廃止し、監査基準の追跡対象ソースで衝突未確認の 5 識別子を候補固定（共有枝統合後にも再照合）。すべて 8B ヘッダ（`Magic 4B + Ver(1) 1B + Dir(0x01=S2C / 0x02=C2S) 1B + Flags(0) 1B + Reserved(0) 1B`）：<br>・`FTV1` (`fugu:tv_state_s2c`, S2C, `<=28,672B`): 再生状態＋単調 `stateRevision`＋時計アンカー＋現在再生メディア（長いキューと分離）<br>・`FTQ1` (`fugu:tv_queue_s2c`, S2C, `<=28,672B`): 共有キュー一覧ページ（最大 50 件を実エンコード計測でページ分割・超過時安全拒否）<br>・`FTH1` (`fugu:tv_home_s2c`, S2C, `<=28,672B`): 共有ホーム棚/検索ページ（`<=20` 件/ページ＋実エンコード上限検証）<br>・`FTK1` (`fugu:tv_clock_s2c`/`fugu:tv_clock_c2s`, Dir 分離, `<=4,096B`): RTT 試料交換（`pingId`, `subscriptionGeneration`, `clientSendMonoMs`, `serverEpochMs`, `expiresAtEpochMs`）<br>・`FTC1` (`fugu:tv_action_c2s`, C2S, `<=16,384B`): 確定操作（ローカル選択は非送信）。`TvPlaybackAction` / `TvSyncQueryAction` / `TvPurchaseAction` を sealed interface で分離。方向違い・別チャネル Magic・`FTA1`/`FTS1` 混入・旧版を明示拒否 | 再々監査 §2（41行）・`TreasuryWireCodec.java:14-20` |
| 共有 DTO の秘密非保持 | 共有型 (`FTV1`/`FTQ1`/`FTH1`/`FTK1`/`FTC1`) に秘密・OAuth・Cookie・署名付き取得 URL・個人棚・資格情報フィールドを **構造上持たせない**。禁止語/署名 URL 検査・ログ秘匿ラッパーは第 2 層防御。将来の補助プロセスにも平文引数・ログで渡さず、公式な安全経路確定まで対応機能は無効 | 再々監査 §2（42行） |
| `B-238` 購入往復・注文の厳格照合 | 初回購入に設置済み `tvId` は要求しない。見積・注文・結果照会は再生と別型とし、B-238 共通応答型/経路は既定では Wave 2 着工前に合意する（TV 独自 S2C 購入応答 Magic は追加しない）。**2026-12-14 先行例外承認（承認①＋②）**: Wave 2A (`B-234b`) では TV 独自 S2C 購入応答 Magic を新設せず `FTC1` 購入配線も無効のまま維持し、購入確認・結果照会は隔離検証 JAR 専用の本人コマンド `/tv verify quote\|buy\|order` のみに限定、`B-238` 共通応答型/経路の確定と `FTC1` 購入接続は Wave 2B (`B-234b-2`) 着工前ゲートへ明示延期する。<br>・**見積照合**: **本人 (`buyerUuid`)・現在の `requestId`・提供元 (`fugu_tv`)・商人 (`blocks`)・SKU・数量・通貨 ID (`fugu_coin`)／`currencyScale`・単価 minor・カタログ世代・条件指紋 (`termsFingerprint`)・見積 ID (`quoteId`)／有効期限** をすべて照合。<br>・**注文照合**: **本人 (`buyerUuid`)・`stableOrderId`・対応する発注/照会 `requestId`** の **すべて** を照合し、不変の注文記録（提供元・商人・SKU・数量・見積条件）から確認する。必要な記録や相関が得られなければ成功を表示しない。<br>・**終端保護・競合拒否**: `PENDING` / `DELIVERED` / `REFUNDED` / `REJECTED` / `INDETERMINATE` を区別し、**遅延した `PENDING`・`INDETERMINATE` で確定結果を巻き戻さず**、**競合する確定結果は自動採用せず再照合 (`CONFLICT_TERMINAL_RECONCILE_REQUIRED`)** とする。失効・条件不一致・未解放は無課金、不明・再送時は同一 `stableOrderId` で照会のみ継続。Wave 1 では B-238 合意候補として純 Java フィクスチャ試験のみ（実決済・配送・配置なし） | 再々監査 §2（43行）・`B-238` 監査版（24-36行） |
| 購読・タイムライン・`stateRevision` と `TvSyncClock` | `FTV1` の `stateRevision` は同一接続/購読/タイムライン内で状態変化ごとに単調増加。<br>・**旧パケット非リセット**: 旧接続・旧 TV・旧購読・旧タイムライン・旧版は **現在の状態・時計を変えず破棄**し、現在と異なるパケットが来ただけで勝手にリセットしない。<br>・**確認済みライフサイクル切替**: 有効な接続確立・購読切替・確認済み再起動イベント経由でのみ時計・世代を切り替え、初期スナップショットで再同期する。<br>・**同版の冪等／矛盾分離**: 同一世代・同版・同内容の再送は冪等、**同版で内容矛盾は適用せず確認済み経路で状態取り直し**。`queueRevision`/`explicitSeekSeq` は別管理。<br>・**時計＆補正**: 注入単調時計・記録済み `pingId`・送信時刻・ローカル期限・測定 RTT を照合し、異常試料破棄・時計跳躍/確認済み切断/TV 切替リセット。**停止/一時停止/バッファ/異常をシーク可否より優先（速度補正なし）**。安定シーク可素材のみ `<=250ms` 維持 / `>250–1,200ms` `0.95–1.05x` / `>1,200ms` 再位置合わせ（通常 `1,500ms` 間隔・明示シーク区別）。Live/非シークは `LIVE_PASSTHROUGH`（`±250ms` 保証外） | 再々監査 §2（44行）・親監査版（36-42行） |
| 弾幕パーサー＆12 レーン | オフライン `nvComment` フィクスチャで 2 MiB・5,000 件・120 コードポイント上限、プレーンテキスト無害化、`vposMs` O(log N) 窓抽出、`naka` 12 レーン衝突＆追いつき回避、`ue`/`shita` 積み、端末設定（不透明度 `20..100%` 等）を検証（実サービス形式・適法利用は後続確認） | 再々監査 §2（45行） |
| 補助ツール台帳＆固定引数 | Windows x64 ユーザー領域を自動配置候補、他 OS は `USER_PATH_ONLY`。供給元・版・ライセンス・`archiveSha256` と展開後 `executableSha256` を分離し、未確定ピンはダウンロード無効（Fail-Closed）。ローカル実測ハッシュを公開配布物の証明にしない。固定引数はシェル非経由の `List<String>` 構築試験とし、引数列のみで実行時通信境界が成立するとみなさない | 再々監査 §2（46行） |
| 家具定価・通貨 `scale`・共有幾何 | 通貨 `fugu_coin`。**C 建て定価を正本**: `fugu_tv:tv_small_1x1` = **`5,000 C`**（1×1 卓上）、`fugu_tv:tv_wide_3x2` = **`15,000 C`**（3×2 スタンド/壁掛け）、`fugu_tv:tv_theater_4x3` = **`30,000 C`**（4×3 壁掛け）。全額 SINK・合計 3 台・トビ `blocks`・オーナー `Shift+左` 回収。`priceMinorForScale(int currencyScale)` は整数厳密換算とし固定 minor 額（`500,000` 等）を決済額にハードコードしない。**独自上限 9 を廃止**し、負値・未対応/未確認 scale・10^scale/金額乗算の `long` オーバーフロー・通貨 ID/`scale` 不一致は提供・課金を止め、丸め・黙示変更・既定値差し替えを行わない（許容範囲は既存 DB `scale=2`/設定層を踏まえ B-238 と Wave 2 前に合意）。既定（`2`）と非既定（`0`, `1`, `3`, `6` 等）および負値・オーバーフロー境界を試験。4 方位の原点・占有・重複排除支持面・各パート・画面四隅・前面 `+0.004B` 候補・ヒット境界は独立共有幾何 JSON を基準に最終生成モデル JSON と照合（保護・PDC/DB 復旧は Wave 2） | 再々監査 §2（47行）・`FuguCorePlugin.java:199`・`V1__init.sql:20` |
| 3D モデル座標余裕＆4×3 4 分割 | MC 26.2 `[-16, 32]` 制約に対し `4×3`（64×48u）は **2×2 の 4 パート分割（`bottom_left`/`bottom_right`/`top_left`/`top_right`、各 32×24u、上下余白 `>=8u`）** とし、全 **12 モデル・12 アイテム定義**・64×64 非ネオンテクスチャ 4 種・全参照整合・UV・接合面・層深度・4 方向実変換を機械検証＋マルチアングル 3D プレビュー出力（ソフトウェアプレビューは実クライアント全条件の Z-fighting ゼロを証明しない） | 再々監査 §2（48行） |
| B-219 無改変・隔離 2 ツリー | 既存 **`fugu-gacha` / `fugu-lounge` / `fugu-potions` の 3 パック**を両ツリーへ同一入力として用意（`fugu-fishing` は代替にしない）。ツリー A は 3 パックのみ、ツリー B は同一コピーに `fugu-tv` のみ追加。両方に `distribution/scripts/` と `distribution/resourcepack/` の相対構造を作り、確認済み共有ビルダーを **無改変コピー** して実行する。元ツリー実行・元資産移動/削除・共有スクリプト改変・TV 常時必須化を一切禁止。コピー元/コピー先 SHA-256、各パック入力一覧と個別ハッシュ、`sourcePacks`、必須 5 件（`pack.mcmeta`・`fugu-gacha` 由来 `assets/minecraft/items/paper.json` & `assets/fugu_raid/items/raid_key.json`・`fugu-lounge`・`fugu-potions`）、両 ZIP/マニフェスト、`/` 区切り、非 BOM、大小文字非区別重複ゼロ・全参照チェック（B では TV 12 モデル/12 定義/4 テクスチャ全参照を別検査）、および前後比較による **元スクリプト・元資産・現行 ZIP/マニフェスト不変** を検証・記録 | 再々監査 §2（49行）・`B-219:14,29`・`build-unified-resourcepack.ps1:8-43,103-153` |
| オフライン制御動画と共通 PTS 全数デコード実測 | 承認済みローカル `ffmpeg`/`ffprobe` と合成素材のみ。10 秒・`640×360`・`24fps`（240 フレーム）・H.264/AAC-LC 48kHz ステレオ・可視 `F=000..239` と時刻・1 秒周期点灯・440Hz 音声パルス。時間依存音声ゲートは `aevalsrc` によるサンプル時刻合成（`volume` 既定 `eval=once` 禁止）。生 RGB/PCM には時刻がないため、**同一デコード実行で映像 `showinfo` PTS＋生 RGB24、音声 `ashowinfo` ブロック PTS/サンプル数＋生 PCM を採取**し、`ffprobe` フレーム/パケット情報と照合して共通原点タイムラインへ載せる。音声サンプル時刻は `ブロックPTS + サンプル差 / 48,000` で算出。映像・音声を各々先頭 0 にリセットしない | 再々監査 §2（50行）・ローカル FFmpeg `aevalsrc`/`showinfo`/`ashowinfo` |

### 制御動画のタイムベース・測定方法・全 240 枚照合・許容差（事前固定・変更禁止）
- **タイムベース＆共通原点**: 映像 `24 fps`（1 フレーム = 約 `41.667 ms`、デコード `showinfo` PTS 採取）、音声 `48,000 Hz` ステレオ AAC-LC（1 AAC フレーム = `1,024 samples` = 約 `21.333 ms`、デコード `ashowinfo` ブロック PTS＋`nb_samples` 採取）。音声サンプル時刻 = `block_pts_time + (sample_idx - block_start_sample) / 48000.0`。映像・音声を別々の 0 原点に寄せ直さず、同一 MP4 の共通原点で比較する。
- **測定の再現性（固定パラメータ）**:
  - 映像点灯 ROI: `x=[20, 620), y=[290, 340)`、平均輝度 `Y = 0.299R + 0.587G + 0.114B`、点灯閾値 `Y >= 200.0`（消灯帯 `Y <= 30.0`）。
  - 音声エンベロープ: 1 ms 非重複窓（`48 samples/window`、窓時刻 = 先頭サンプルの実 PTS）、正規化ステレオ RMS でパルス ON `>= 0.05`（連続 3 窓 = 3 ms 以上で立上り開始・先頭窓時刻採用）、無音 `< 0.01`（連続 10 窓 = 10 ms 以上で立下り終了）。
  - AAC プライミング・先頭トリム・末尾パディング: `ffprobe` コンテナ/パケット先頭 PTS と `ashowinfo` デコード先頭 PTS・総デコードサンプル数を対比記録し、デコーダ適用済みトリムを二重補正しない。PTS 欠損・生データ件数不一致は未検証扱い（即 FAIL）。
- **映像合格基準＆全 240 枚可視表示の機械照合**: `640×360`、`24 fps`、デコード厳密 `240` フレーム。点灯開始フレーム番号 = 厳密 `[0, 24, 48, 72, 96, 120, 144, 168, 192, 216]`（各 3 フレーム点灯、点灯開始 PTS 誤差 `<= 1.0 ms`）。可視 `F=000..239` と時刻表示は、黒背景固定位置に等幅 `consola.ttf` で描画し、独立生成した同フォント等幅リファレンスグリフとの各文字セル正規化相互相関（NCC `>= 0.85` かつ最適文字 == 期待文字）で **全 240 枚×全文字を再現可能に全数照合**する（代表 4 枚や画素非均一性だけで代用しない）。
- **音声合格基準**: PCM デコード検出パルス数 = 厳密 `10` 発（初回 `k=0` 含む）、無音区間 = `9` 箇所（各 `850〜910 ms`）、隣接パルス周期 = `1,000 ms ± 5.0 ms`、各パルス持続 = `120 ms ± 25.0 ms`。
- **A/V 時刻差基準**: 共通タイムライン上の各 10 発 `audioOnsetMs - videoOnsetMs` を全数記録し、全発 `|A/V 差| <= 60.0 ms` かつジッタ（max − min）`<= 10.0 ms`。ツール版・フィルタ・測定原点・各 PTS・AAC トリム/遅延の扱い・SHA-256・固定閾値・全 240 枚文字照合結果と合否を証跡保存（許容差は v3 維持、実測後に合わせて変更しない）。

---

## 3. 実装体制・並列レーン分割・作業手順

### 編成と規律
- **共有幾何 JSON の編集担当と生成順（並列化の前提）**: `distribution/spikes/tv-models/tv_furniture_geometry_contract.json` は **Lane A2 のみを唯一の編集担当** に固定する。仕様から導出した独立した期待値（安定 SKU・全 12 モデル/定義 ID・4 方位・原点/占有/重複排除支持面・各パート相対オフセット・画面四隅・`+0.004B` 候補・ヒット境界）を先に固定し、`generate_tv_models.py` で上書きしない（読み取り専用照合）。Lane A1 は契約 JSON および生成済み最終モデル/アイテム JSON の参照・適合テストを担当し、生成結果で期待値を上書きしない。
- **指揮官（Gemini 4 Neon）**: 設計・タスク分解・計画/設計文書管理・受入判断に専念（実装コードは書かない）。
- **爆速実装係（`opencode/muse-ember-1.1-free`・variant `max`）**: 非重複ファイルで Lane A1 / A2 を並列実装。
- **独立パトロール（`ag-local-bridge/gemini-4-neon`・variant `xhigh`）**: 実装完了後に Read-Only で全コード・テスト・モデル・アセットを独立監査（実装担当による自己検証禁止、`P0=0 / P1=0` と目視確認を分離記録）。

### Wave 1 レーン分割（A1 / A2 パス完全非重複・`settings.gradle.kts` は B-233a 共有調整対象）
| レーン | 担当 | 対象パス（厳格非重複） | 主成果物 |
|---|---|---|---|
| **Lane A1** | 実装係 #1 | `settings.gradle.kts`, `fugu-tv-core/**` | Gradle 登録・純 Java コア・`src/test` 限定ループバックフィクスチャ・B-238 購入/scale/同期ゴールデンテスト・JUnit 5。共有幾何契約 JSON および最終生成モデル/アイテム JSON を参照して双方向適合試験を実施 |
| **Lane A2** | 実装係 #2 | `distribution/spikes/tv-models/**`, `distribution/resourcepack/fugu-tv/**`, `distribution/scripts/build-tv-resourcepack.ps1`, `distribution/scripts/generate-tv-test-fixture.ps1` | 独立共有幾何契約 JSON の唯一編集担当・3 サイズ 12 モデル（`4×3` 4 分割）・4 テクスチャ・マルチアングル 3D プレビュー・B-219 使い捨て 2 ツリー隔離 3 ケース（`fugu-gacha`/`fugu-lounge`/`fugu-potions`）・サンプル時刻合成＆共通 PTS/全 240 枚照合制御動画スクリプト |

### 実行手順
1. **着工前の停止条件（本ステップで充足確認）**:
   - 親計画旧テンプレート無効化・単一規範統一済み。
   - 計画書/設計メモ v4 へ B-219 正パック名（`fugu-gacha`/`fugu-lounge`/`fugu-potions`）、B-238 見積・不変注文記録・終端保護、`TvSyncClock` 確認済みライフサイクル遷移＆同版矛盾分離、共通 PTS＆全 240 枚可視照合、通貨独自上限 9 撤廃、共有幾何 JSON 唯一担当＆順序、`settings.gradle.kts` 共有調整＆`-Owner` リース手順を同期済み。
   - ユーザーから **Wave 1 (`B-234a`) の実装のみの明示承認** を取得する（B-238 本接続・外部視聴・配布・本番配備承認は兼ねない）。
   - 着工直前に `fugu-coord.ps1 status` / `check-main-clean` と B-233a の `settings.gradle.kts` 編集状況を再確認する。
2. **並列実装（Lane A1 ＋ Lane A2）**: 承認後、独立共有幾何契約 JSON の仕様を固定したうえで非重複範囲を 2 レーン並列実装する。
3. **ビルド＆実測検証（厳守する作業順）**:
   1. 独立共有幾何契約 JSON（`distribution/spikes/tv-models/tv_furniture_geometry_contract.json`）が固定されていることを確認（生成器による上書き禁止）。
   2. `python distribution\spikes\tv-models\generate_tv_models.py` を実行して最終 12 モデル/12 定義/4 テクスチャ・プレビューを出力＆自己検証。
   3. `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-tv-core:test --rerun-tasks --no-daemon` を実行し、純 Java コア単体試験 **および最終生成モデル/アイテム JSON の Java 適合試験** を 0 fail・0 skip で通過確認（古い生成物・生成物未存在・試験スキップで通過させない）。
   4. `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\build-tv-resourcepack.ps1` を実行。
   5. `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\generate-tv-test-fixture.ps1` を実行。
   6. 採取した隔離パック入力一覧・ハッシュ・元ツリー不変証明、および A/V 共通 PTS 対応表・全 240 枚可視文字照合結果・宣言済み許容差合否を読み戻し確認する。
4. **独立パトロール＆分離目視確認**: 実装者と別の独立パトロール（`ag-local-bridge/gemini-4-neon`, `xhigh`）がコア・防御設計・アセットを監査（`docs/audits/2026-12-13-B-234a-patrol.md` で `P0=0 / P1=0`）。`preview-tv-3d.png` 等の目視確認と、デコード実測/テスト証跡（`docs/audits/2026-12-13-B-234a-verification.md`、コミット・JDK・ツール識別・ハッシュ付き）を分離記録する。
5. **クローズ＆統合待機**: 全品質ゲート通過後にのみ本計画書を `CLOSED` 化。生成 ZIP/MP4 はコミット対象外。`main` 統合は `fugu-coord.ps1 acquire -Owner ses-b234a-fugu-tv-core -Resources merge -DurationMinutes 10 -TtlMinutes 20 -Wait -Json` と `check-main-clean` で B-233a と直列化し、統合後 `fugu-tv-core`/`fugu-blockgen-worker` 登録各 1 件を確認、`finally` 相当で確実にリース解放する。

---

## 4. 受入条件（品質ゲート）

1. **コア (`fugu-tv-core`)**: `:fugu-tv-core:test --rerun-tasks --no-daemon` で **`0 fail / 0 skip`**（未実施があれば明記）。実ネットワーク接続テストは含めない：
   - URL 正規化と未知/未確認メディアを公開・シーク可扱いしない試験、`VERIFIED_PUBLIC` のみ公開履歴許可、注入 DNS・リダイレクト検査、**配布コア (`src/main`) にループバック例外が存在しないことの確認**と `src/test` 隔離フィクスチャ試験。
   - 5 フレーム（`FTV1`/`FTQ1`/`FTH1`/`FTK1`/`FTC1`）の版/方向/別チャネル Magic/Treasury `FTA1`/旧 `FTS1` 混入拒否、厳格 UTF-8・重複キー・未知型・深さと総要素数上限、キュー 50 件と長文 UTF-8 の実エンコード上限、共有 DTO の秘密非保持＋防御的深層検査。購入は `tvId` なし、見積と注文を別型分離し、本人・全照合条件・相関 ID 不一致・失効・不変記録欠損を拒否。発注再送・不明結果・遅延応答で同一 `stableOrderId` を維持し、確定結果を巻き戻さず、確定競合は再照合へ倒すことを確認。
   - `TvSyncClock`: 旧接続・旧 TV・旧購読・旧タイムライン・旧版は現状態をリセットせず破棄。確認済みライフサイクル遷移（接続/再購読/再起動）経由でのみ再同期し、同版同内容は冪等、同版矛盾は不適用。遅れて届く停止/再開/シーク、時計跳躍と確認済み切断、`pingId`/送信時刻/ローカル期限/RTT 拒否、停止優先・3 補正帯域と `1,500ms` 間隔・明示シーク区別、Live 非保証を検証。
   - 弾幕: 2 MiB/5,000 件/120 コードポイント・プレーンテキスト化・`vposMs` O(log N) 窓抽出・12 レーン衝突/追いつき回避・`ue`/`shita`・端末設定境界。
   - 補助ツール台帳＆引数: `archiveSha256` 未確定ピンの自動 DL 停止、OS 分離、構造化固定引数（危険フラグ/改行/先頭 `-` 拒否、`--` 終端）。
   - 家具契約＆幾何: 3 SKU の C 建て定価を維持。既定（`2`）と非既定（`0`, `1`, `3`, `6` 等）の厳密換算、負値・オーバーフロー・通貨 ID/`scale`/見積条件不一致で無課金停止を確認（独自上限 9 なし）。独立共有幾何 JSON を基準に 4 方位・負座標・重複排除支持面・各パート・画面四隅・前面 `+0.004B` 候補・ヒット境界を最終生成 JSON で双方向照合。
2. **3D 素材・隔離統合パック・制御動画 (`distribution`)**:
   - `generate_tv_models.py` 自己検証 0 エラー（全 12 モデル/12 定義/4 テクスチャの `[-16,32]`・回転・UV・参照切れ 0・継ぎ目/層深度・4 方向変換検証・独立契約 JSON 照合）＋マルチアングル 3D プレビュー PNG 生成。
   - パックは ① TV 単体、② `fugu-gacha`/`fugu-lounge`/`fugu-potions` のみ、③ 同一 3 入力＋`fugu-tv` を全 PASS。②③ は別々の使い捨て一時ツリーで無改変元ビルダーを実行。元ツリー・元スクリプト・現行 ZIP/マニフェストの不変、各パック入力一覧＆個別ハッシュ、`sourcePacks`、必須 5 件、TV 12 モデル/12 定義/4 テクスチャ全参照、両隔離 ZIP・マニフェストのハッシュを実測ログへ保存。
   - 動画は `ffprobe` と同一デコード実行の映像 `showinfo` / 音声 `ashowinfo` 共通原点 PTS 対応表、全 240 枚の可視 ID/時刻の機械グリフ全数照合、点灯 10 回、PCM 10 発（初回含む）＆無音 9 区間、各 A/V 差、AAC トリム/遅延の根拠、固定測定パラメータ、宣言済み許容差、ツール版、フィルタ、SHA-256 を保存（PTS 欠損や代表 4 枚のみ確認で合格にしない）。
3. **証跡・監査・非過剰主張**:
   - コミット・JDK・素材/生成器/ツール識別を `docs/audits/2026-12-13-B-234a-verification.md` へ保存。
   - 独立パトロール `docs/audits/2026-12-13-B-234a-patrol.md` で **`P0=0 / P1=0`**（目視確認と分離記録）。
   - **未検証範囲**: Wave 1 が合格しても、ゲーム内実機描画・音声再生・Paper 配置/保護/回収/購入・2 クライアント同時同期はすべて未実装・未検証（Wave 2〜4 対象）であることを明記する。
