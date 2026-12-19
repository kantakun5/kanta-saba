# B-242: Fugu Map 統合マップ基盤 — ゲーム内シンプルミニマップ＆ナビ × Web 3D/2D リアルタイムマップ × 汎用パーティ × 3状態死亡回収 × AIブロック/Jukebox/チャット/イベント統合

- **作成日**: 2026-12-13（事前独立パトロール 2 班 A/B＋独立再パトロールの全 P0/P1/P2 指摘反映済み v3）
- **状態**: CLOSED PASS（2026-12-14 全 Wave B-242a〜B-242g 実装・独立パトロール・隔離実機/ブラウザ 2 連検証＆Visual QA 完了・main 統合済み。ユーザー実機手触り確認＆本番展開は別承認待ち）
- **基準コミット**: `main e6e25c13`（既存実コード参照パスは `C:\Users\12100f\Desktop\じさく` 基準）
- **ブランチ / Worktree**: `feat/b242-fugu-map` / `wt-b242-fugu-map`（`B-241` は `feat/b241-combat-job-identity` で予約済みのため `B-242` を採番）
- **レーン ID**: `ses-b242-fugu-map`
- **事前監査ログ**: `docs/audits/2026-12-13-B-242-plan-preaudit.md`
- **本計画フェーズ対象**: `docs`（`docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md` および `docs/audits/2026-12-13-B-242-plan-preaudit.md` のみ。`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・実装コード・`distribution/**`・本番・`pins.json` 未接触）
- **実装フェーズ対象モジュール（予定）**:
  - **新設（3 モジュール）**: `fugu-map-core`（純 Java 共有モジュール：プロトコルコーデック・可視性フィルタ・メッシャー数学・死亡3状態・パーティ純モデル、`fugu-jukebox-core` 準拠で Companion 側へ Jar-in-Jar 共有）、`fugu-map`（Paper 26.2 プラグイン・SQLite WAL `map.db`・汎用 `/party`・死亡実体追跡・イベント集約・差分タイル/メッシュ生成・Web チャット＆全経路ウィスパー）、`fugu-map-gateway`（独立軽量 HTTP/WS ゲートウェイプロセス・永続 SQLite セッション台帳・Discord OAuth2 認証・Three.js 3D/2D Web アプリ配信・スキン/絵文字/AI ブロック/Jukebox 認証プロキシ）
  - **既存連携**: `fugu-core-api`, `fugu-identity-registry`, `fugu-companion-bridge`, `fugu-core-plugin`, `fugu-player-ux`, `fugu-discord-hub`, `fugu-combat`, `fugu-jukebox`, `fugu-fishing`, `fugu-rpg`, `fugu-raid`, `fugu-mob-bridge`, `fugu-villager-bridge`, `fugu-command-hub`, `fugu-companion-client`, `fugu-companion-fabric`, `settings.gradle.kts`, `.gitignore`, `distribution`

---

## 1. 状態・位置づけ

Fugu Platform（Minecraft 26.2 Paper `26.2-87` ＋ Fabric `FuguCompanion` 必須環境 `B-200`）において、JourneyMap の煩雑な多層設定を排除した**直感的なゲーム内ミニマップ／全体マップ／シンプルナビ**と、BlueMap を超えるサーバー独自統合を備えた**完全自作 Web 3D/2D リアルタイムマップ（`https://knt5.com/map`）**を単一のサーバー権威基盤「**Fugu Map**」として構築するマスター作業計画書である。

本基盤は単独の地図描画に留まらず、以下 4 つの実プレイ課題を一体で解決する：
1. **死亡→丸腰特攻→再死亡によるアイテム所在ロスト（萎え落ち循環）の根絶**: 既存 `DeathKeep` と完全共存しつつ全死亡を 3 状態（地面ドロップ／DeathKeep 保管／丸腰）に自動分類し、地面実体 PDC 追跡＋チャンクロード実測デスポーン残り時間＋回収完了自動消灯を実現する。
2. **汎用パーティ基盤の確立**: `CoordinateShareService.Visibility.PARTY` 予約枠を正式解放し、パーティ内での位置非公開バイパスおよび時間切れしない一時ピン共有を提供する。
3. **既存 Fugu 独自機能との完全統合**: `B-233` AI カスタムブロック動的 6 面テクスチャ（向き `facing`・動的 `state` 含む）、`FuguCombat` 含む 3D スキン全モーション同期（`PLAY/STOP/HITSTOP`）＆一人称/追従視点視聴、`FuguJukebox`（`PLACED/BACKPACK/VANILLA_DISC`）のマップ表示＆Web 同期再生、4 系統自動イベント表示、MC＋Discord 双方向チャット（Discord 絵文字対応）＆全経路ウィスパーを制約ゼロで直結する。
4. **完全メンバー限定セキュリティ**: `https://knt5.com/map` は閲覧段階から Discord OAuth2 ＋既存 MC 紐付け照合＋永続セッション台帳による即時失効を必須（Fail-Closed）とし、全プライバシー判定をサーバー側で強制する。

### 既存・進行中バッチとの整合および直列化関係

| 関連バッチ | 関係・整合契約 | 並列・統合ルール |
|---|---|---|
| **`B-221` インフラ基盤** | ポート `8789`/`8790`（検証スロット別オフセット分離）非重複、`cloudflared` `knt5.com`/`www.knt5.com` `^/map(/.*)?$` 対称ルート、`.gitignore` `*.secret` 保護（`B-242a` で先行追加）、`map.db`/`sessions.db` `VACUUM INTO` バックアップを整合。`B-221a/d/e`（`watchdog-prod.ps1` / `prod-preflight-check.ps1`）は現 `main` 未実装のため、統合済みなら追記・未統合なら `B-242` 単独の `distribution/scripts/start-map-gateway.ps1`＋統合フック仕様書を配置する分岐契約とする | `distribution/**` 更新は `B-221` 稼働レーンと排他確認 |
| **`B-222` 監査是正 (`B-223`〜`B-232`)** | `fugu-companion-*`（`B-231`）、`fugu-discord-hub`（`B-230`）、`fugu-player-ux`（`B-229`）、`fugu-core-plugin`（`B-223`）が共通対象 | 着手前に `fugu-coord.ps1 status` で担当モジュール非重複を確認し、重複時は直列統合 |
| **`B-233` AI カスタムブロック** | 現 `main` 未マージのため、`B-242a` で `fugu-core-api` に共通読取 SPI `dev.fugu.api.blocks.CustomBlockMapQuerySpi`（`facing`/`stateByte`/`stateTextureSha256`/`resolution`/`renderLayer`/`lightLevel` 読取＋`CustomBlockVisualListener#onCustomBlockVisualChanged` 変更通知フック）を確定配置する。`B-233` 未マージ時は No-Op（Fail-Safe）で動作し、`B-233` 統合時は `fugu-blocks` が同 SPI を実装して無停止接続する（6 面ストリップ PNG 上限は `B-233` `MediaGateway` `/v1/blocks/textures/{sha256}.png` と完全一致の `64 KiB`） | `fugu-core-api` SPI 経由の疎結合（前後不問） |
| **`B-236` / `B-237` 導線再編 Wave A/B** | 現行 `main e6e25c13` では `HubClientMod.java:20`・`JukeboxClientMod.java:42` が `GLFW_KEY_M` を使用中（`B`/`N` は未使用）。`B-236` は `M`/`B`/`N` を「外部マップ Mod 用予約帯（Companion 未割当）」として解放する計画だが、**本バッチ `B-242`（内蔵 Fugu Map）が `B-236` の `M`/`B`/`N` 予約帯を正式引き継ぎする**。`B-242c` は `B-236` 統合後に合流し、キー重複ゼロ単体テストを「`M`/`B`/`N` は Fugu Map 専用キー・他機能との重複ゼロ」検証へ更新する。`FuguMapScreen` 左上 `← メニュー` は `B-237` の共通デバウンス安全部品（成功応答まで元画面保持）に準拠し、`/menu` 導線は `B-236` 確定 ID（`adventure` / `social`）へ接続する | `B-242c` は `B-236`/`B-237` の `fugu-companion-fabric`・`fugu-command-hub` 変更と直列化 |
| **`B-240` / `B-209` / `B-241`** | `fugu-companion-*` / `fugu-rpg` / `fugu-combat` を他レーンが稼働中。`B-242a`・`B-242b`（新設モジュール中心）と `B-242d`（`fugu-map-gateway`）を先行可能とし、既存共有モジュール接触フェーズは必ずレーン排他を取る | 共有モジュール変更は 1 レーンずつ直列統合 |

---

## 2. ゴール / 非ゴール

### ゴール（ユーザー確定要件）

1. **ゲーム内 Companion ミニマップ・全体マップ・シンプルナビ（UX 最優先・非ネオン MC UI v2）**:
   - `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`（`McUiPalette` / `McGuiChrome` 石目 `#C6C6C6`・`spruce_planks` 木製見出し・非ネオン・WCAG AA `>= 4.5:1`・全 `1.0x` 等倍日本語・ピン色は §2.5 マイクラ染料 12 色プリセット限定）に完全準拠したミニマップ HUD（`MINIMAP_HUD`）・上部コンパス案内バー（`MAP_NAV_HUD`）・浮遊全体マップ（`FuguMapScreen`）を実装する。
   - ミニマップ設定は **4 項目のみ（形状: 丸/四角、回転: 追従/北固定、洞窟: 自動/地上、ズーム: 近/中/遠）** に厳選し、JourneyMap 的な設定肥大を排除する。
   - 既存 `CombatHudLayoutScreen`（`/hud layout` / `/hud editor`）へ `MINIMAP_HUD`・`MAP_NAV_HUD` を統合し、ドラッグ移動・スケール・透過度・中央スナップ・ミニマップ 4 設定の即編集・リセット（**「全リセット」および `MINIMAP_HUD` 標準化時はレイアウトとミニマップ 4 設定の両方を初期値へリセット**）に対応する。
   - キーバインドは **`M`＝全体マップ開閉、`B`＝モーダルなしで現在地へ即座に個人ピン作成（`ピン #N`・最大 50 個/人・サーバー同期、名前/染料色/アイコン変更は全体マップ画面から）、`N`＝ミニマップ表示 ON/OFF 切替** とする。
   - プレイヤー（移動追従）・個人ピン・パーティ一時ピン・共有座標ピン（3 分）・死亡ピン・イベントを選択して案内開始すると、**上部コンパス案内バー＋ミニマップ外周矢印**でシンプルに案内する（3D ワールド光の柱は出さない。6m 以内到着で自動完了。異ディメンション対象時は「別ディメンション」表示＋距離計算停止）。
2. **汎用パーティ基盤（`PartyService` SPI ＋ `/party` ＋ マップ操作）**:
   - `fugu-core-api` に共通 `PartyService` SPI を新設し、最大 8 人・招待有効 60 秒・自動解散なしの `/party` コマンドおよび全体マップ/Web マップ上のワンクリック招待・参加・脱退を実装する（既存 `fugu-raid` 4 人制 `/raid party` とは独立運用とし UI 文言で明確区別）。
   - パーティ所属中はメンバー間で `HIDDEN` / `APPROXIMATE` / `PARTY` 設定をサーバー側で自動バイパスし、精細位置・3D モーション・一人称/追従視点を共有する（透明化・スペクテイター・制限ワールドはバイパス対象外）。
   - パーティ一時ピンは全体マップ右クリックで設置でき（1 人 3 個・パーティ全体 12 個）、**時間切れ自動消滅なし**とする。本人が既に 3 個所持時は本人最古ピンを FIFO 置換し、**パーティ全体 12 個到達かつ本人 3 個未満のときはエラーで拒否（他人のピンを自動削除せず手動削除待ち）**する。
3. **3 状態死亡記録＆地面アイテム実体追跡（萎え落ちゴミ循環の完全排除）**:
   - 既存 `DeathLocationStore` / `DeathKeepListener` / `DeathEscrowStore` と完全共存しつつ SQLite `map.db` に直近 50 件/人を永続化する（**アクティブなアイテムあり死亡は最大 50 件・期限なし保護**とし、非アクティブ履歴から優先プルーニング。50 件すべてアクティブ満杯時は新規 `EMPTY_DEATH` が既存アクティブを押し出さない）。
   - 全死亡を **① `DROPPED_ON_GROUND`（地面ドロップあり：残スタック/残個数・真エンチャント PDC 含む重要装備ハイライト・チャンクロード実測デスポーン残り時間・本人全回収完了で自動 `RECOVERED` 消灯・他者/モブ拾得や焼失/消滅時は `LOST` として回収数/喪失数内訳付きで区別明示）** / **② `ESCROW_HELD`（`DeathKeep` 保管中：買い戻し期限・未選択分ドロップ時に自動で `DROPPED_ON_GROUND` 遷移）** / **③ `EMPTY_DEATH`（丸腰デス：アイコンのみ縮小・文字は `1.0x`＋`TEXT_MUTED`・一覧最下位）** に自動判別し、1 クリック「アイテムあり死亡へ即案内」を提供する。
4. **完全自作 Web 3D/2D リアルタイムマップ（`https://knt5.com/map`・閲覧含め Discord メンバー限定）**:
   - Discord OAuth2 ログイン＋指定ギルド所属＆既存 MC アカウント紐付け照合＋永続セッション台帳（即時失効対応）を通過したメンバーのみ閲覧・API・WS 接続を許可する（Fail-Closed）。
   - 許可ワールドホワイトリスト（既定: Overworld・Nether［自動天井空洞カット＋Web 手動 Y スライス］・The End）のみをオフスレッド差分生成（ブロック変更 1〜3 秒反映）で 3D/2D 描画し、ローカルクライアント JAR 由来の WebGL2 `DataArrayTexture`（バイオーム着色 LUT・非立方体 4 区分対応）＋`B-233` AI カスタムブロック動的 6 面テクスチャ（`facing`/`state` 反映）の両方に対応する。
   - 10Hz バイナリ差分同期（`FMA2` v1）で 3D スキンモデル（Classic/Slim 自動判別）をリアルタイム描画し、バニラ動作＋`FuguCombat` の `PLAY/STOP/HITSTOP` 独自モーションまで再現する。一人称視点（自頭非表示）／三人称追従カメラ切替を提供し、可視性・視点許可は位置公開設定に 1 本連動（パーティ自動バイパス・権限喪失時即時 `pov_revoked` 強制解除）させる。
   - `FuguJukebox`（`PLACED / BACKPACK / VANILLA_DISC`）をマップ上へ波紋・範囲リング・曲名・ジャケット・ビジュアライザで反映し、Paper RPC 短命トークン＋分割 Range 中継（秘密・トークン非露出）での Web 同期再生に対応する。
   - MC＋Discord 双方向チャット（`[Web]` 表記・`allowedMentions=[]`・`EmojiCatalog.canUse` 強制＋`/map/api/emojis/{id}` 認証プロキシ・重複ループ防止）および **Web ↔ MC / MC → Web 閲覧中（`/w` `/msg` `/tell` `/r` `/reply`） / Web ↔ Web** の全経路ウィスパーを実装する。
5. **4 系統自動イベント＆ランドマーク表示**:
   - ① 釣り大会＆水面/溶岩ナブラ、② ボスハント＆レイド開催、③ 虹モブ・強敵パック・戦利品コマバトル、④ 運営 `/map event` ピン＆9 商人（座標永続キャッシュ新設）・主要施設ランドマークを `MapEventProvider` SPI で自動集約し、許可ワールドフィルタ＋カテゴリ切替付きで表示する。

### 非ゴール（今回やらないこと）
- 本家 BlueMap / JourneyMap / Dynmap 等のサードパーティ地図プラグイン/MOD の導入・依存。
- 3D ワールド内の光の柱（ビーコン柱）演出（ユーザー指定によりシンプル案内＝コンパスバー＋ミニマップ矢印のみ）。
- Web 一人称視点での非プレイヤーエンティティ（通常モブ・粒子・ドロップアイテム 3D 実体・プレイヤーのインベントリ GUI 画面）のライブミラーリング（Web 3D は同期済み地形＋AI カスタムブロック＋可視プレイヤー＋簡易手持モデルの再現に集中し、誇大保証をしない）。
- Mojang 著作物テクスチャ PNG の Git リポジトリ同梱（ローカル JAR からのランタイム抽出生成＋非存在時プロシージャル色フォールバックで回避）。
- `fugu-lounge` 卓募集のマップ自動表示（ユーザー選択により今回スコープ外。`MapEventProvider` SPI で後日追加可能）。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・稼働中 `%USERPROFILE%\.cloudflared\config.yml`・本番プレイヤーデータへの無断接触。

---

## 3. ロックした判断（確定仕様・未承認前提・アーキテクチャ・安全契約）

### 3.1 ユーザー確定仕様・数値テーブル（全 16 項目ロック済み）

| カテゴリ | 項目 | ロックした確定値・仕様 |
|---|---|---|
| エンジン基盤 | 3D/2D マップ方式 | 完全自作 `Fugu Map`（Paper 差分メッシャー＋WebGL2 `DataArrayTexture` Three.js ビューア＋Companion 2D ミニマップ/全体マップ） |
| Web 公開・認証 | URL / 閲覧権限 | `https://knt5.com/map`（`www.knt5.com/map*` はログイン前に `301 https://knt5.com/map*` 正規化）。**閲覧・API・WS すべて Discord OAuth2 ＋ MC 紐付け済みメンバー限定（Fail-Closed）** |
| 汎用パーティ | 人数・招待・解散・エッジケース | 最大 **8 人** / 招待有効 **60 秒** / 自動解散なし（全員脱退または `/party disband` のみ）。リーダー `/party leave` 時は残存最古参へ自動委譲、`/party transfer <name>` 提供。オフラインメンバーは SQLite 永続保持（8 人枠消費・リーダーは名前/UUID 指定でキック可）。既所属者の別パーティ参加は先脱退必須、複数招待は `/party accept [招待者]`。既存 4 人制 `/raid party` とは独立運用（UI で「探索パーティ(8人)」と明示区別） |
| パーティ一時ピン | 上限・寿命・12 個衝突 | 1 人 **3 個**（パーティ全体上限 **12 個**） / **時間切れ自動消滅なし**（手動削除・パーティ解散時消去のみ） / 全体マップ右クリック設置。本人 3 個所持時は本人最古 1 件を FIFO 置換。**パーティ全体 12 個到達かつ本人 3 個未満のときはエラー拒否（他人のピンを自動削除せず手動削除待ち）** |
| 個人恒久ピン | 上限・同期・`B` キー | **50 個 / 人**（SQLite サーバー永続・ゲーム内と Web で双方向同期）。**`B` キーはモーダルなしで即座に現在地へ `ピン #N` 作成**（名前・マイクラ染料 12 色・アイコン編集は全体マップ `M` から） |
| 共有座標ピン | 連動・表示寿命・制限世界 | `/coords` 実行時にチャット共有＋マップ上 **3 分間** クリック案内ピン自動生成（許可ワールドのみ。制限ワールド内 `/coords` はマップピン非生成） |
| 位置公開＆視点 | 可視性連動・バイパス | `public`＝全員精細表示＆視点視聴可 / `approximate`＝日次 HMAC 原点オフセット 100m ぼかし円のみ（Y 非公開・3D/視点/携帯 JB 不可） / `party`・`hidden`＝他人非表示。**パーティ所属メンバー間は全モード自動バイパスして精細位置＆視点視聴可**（透明化・スペクテイター・制限ワールドは例外として OP 含め `SELF` 以外完全非表示） |
| 死亡履歴 | 上限・保護・分類 | **50 件 / 人**（SQLite 永続）。**アクティブなアイテムあり死亡（`DROPPED_ON_GROUND` / `ESCROW_HELD`）は最大 50 件・期限なし保護**（プルーニングは `EMPTY_DEATH`→`RECOVERED`→`LOST` の古い方から優先削除。50 件すべてアクティブ満杯のときは、**新規がアクティブ死亡の場合のみ最古アクティブを退避**し、**新規が `EMPTY_DEATH` の場合は既存アクティブ 50 件を保護して新規 `EMPTY_DEATH` を記録スキップ**）。3 状態自動判別＋実体 PDC 追跡＋ロード実測タイマー＋本人回収自動消灯（他者/モブ拾得は `LOST` 区別＋回収/喪失内訳表示） |
| 3D 動作・地形同期 | 更新周期・対象世界 | プレイヤー動作同期 **10Hz**（`FMA2` v1 バイナリ差分＋1Hz ハートビート） / ブロック差分反映 **1〜3 秒** / 対象は **許可ワールドホワイトリスト（既定: Overworld・Nether［自動天井空洞カット＋Web 手動 Y スライス］・The End）** のみ。許可外ワールドはすべて自動制限ワールド（地形生成禁止・座標非公開） |
| Jukebox 連動 | 可視化・再生 | `PLACED` / `BACKPACK` / `VANILLA_DISC` 3 モード対応（`VANILLA_DISC` は音符・曲名表示のみ、音声同期対象外）。Paper RPC 短命トークン＋分割 Range 中継で **Web 同期再生**（非公開プレイヤーの携帯 JB は位置漏洩防止のため除外＆非公開化時 WS 即時停止） |
| チャット・ウィスパー | 転送・経路 | Web 発言は `[Web]` 表記で MC＋Discord 双方向配信（`allowedMentions=[]`・`EmojiCatalog.canUse` 強制・重複ループ防止）。ウィスパーは `fugu-map` で `/w` `/msg` `/tell` `/r` `/reply` 優先登録し **Web ↔ MC / MC → Web 閲覧中 / Web ↔ Web** の全経路対応 |
| 自動表示イベント | 対象 4 系統 | ① 釣り大会＆ナブラ、② ボスハント＆レイド、③ 虹モブ・強敵パック・コマバトル、④ 運営 `/map event` ピン＆9 商人（座標永続キャッシュ新設）・主要施設ランドマーク（全出力を許可ワールドホワイトリストでフィルタ） |
| ゲーム内 UX | キー・案内・設定・リセット | `M`＝全体マップ / `B`＝モーダルなし即個人ピン作成 / `N`＝ミニマップ切替（`B-236` 予約帯の正式引き継ぎ）。案内は **上部コンパスバー＋ミニマップ外周矢印**（光の柱なし・6m 自動完了・異ディメンションは名称のみ表示）。ミニマップ設定は **4 項目のみ** ＋ `CombatHudLayoutScreen` 統合（**「全リセット」および `MINIMAP_HUD` 標準化時はレイアウトと 4 設定の両方を初期値へリセット**） |
| UAC 権限方針 | ユーザー範囲既定＋最新改定整合 | プレイヤー PC 側（Companion）は **100% UAC 不要**。サーバー PC 側（`fugu-map-gateway` / 常駐）も **ユーザー範囲常駐（`%LOCALAPPDATA%`・現行ユーザータスクスケジューラ）を既定**とする。万一 Windows サービス登録・FW 設定等 UAC 昇格が必要な場合のみ、2026-12-13 改定の本体 `AGENTS.md` に従いユーザー事前確認＋明示承認のうえで実行可（無断昇格禁止・非実機/未承認時は `NEEDS-ADMIN.md` 記録して止まる） |

### 3.2 本番有効化前の未承認・前提確認テーブル（監査必須チェック）

実装自体はモック／検証スロットで完走可能だが、**本番有効化前に以下 5 項目の確定・設定が必須**（未設定項目がある間は該当機能を Fail-Closed で停止する）：

| # | 前提・未承認項目 | 既定の安全動作（未設定時） | 本番有効化に必要な作業 |
|---|---|---|---|
| 1 | **Discord OAuth2 アプリ登録**（`client_id` / `client_secret` / Redirect URI `https://knt5.com/map/auth/callback` / 対象 `guild_id`） | `production=true` かつ OAuth シークレット未設定時は起動拒否。さらに **`production=true && allowDevMockAuth=true` は JVM 起動時例外終了（Fail-Closed）**。開発時（`production=false`）でも `CF-Connecting-IP`/`CF-Ray`/`X-Forwarded-For` ヘッダが存在するリクエストではモック認証を無条件 `403` 拒否し、起動時一時トークンヘッダ `X-Fugu-Dev-Mock-Token` を必須化 | Discord Developer Portal でアプリ作成し、`map-gateway/discord-oauth.secret`（`.gitignore` `*.secret` 管理外）へ配置 |
| 2 | **ギルド所属検査経路** | 主系: Paper 側 `DiscordSRV` JDA 経由のギルド所属＋`IdentityRegistry` 照合（OAuth スコープ最小 `identify` のみ）。DiscordSRV 不在または Paper 接続断時は Fail-Closed でログイン拒否 | 本番 `DiscordSRV` 稼働確認 |
| 3 | **Cloudflare Tunnel 本番 ingress 追記** | リポジトリ内 `distribution/patchnotes-site/cloudflare/config.yml.example` のみ更新（`knt5.com` と `www.knt5.com` の対称 2 エントリを `8780` 直前へ配置）。実機の `%USERPROFILE%\.cloudflared\config.yml` は未接触 | ユーザー明示 OK 後に実機 `config.yml` へ `knt5.com`/`www.knt5.com` の `^/map(/.*)?$` → `http://127.0.0.1:8789` を追記 |
| 4 | **バニラテクスチャ抽出元クライアント JAR** | `--mc-client-jar` 未指定または検証 CI 環境ではプロシージャル色（`MapColor`＋陰影）`DataArrayTexture` へ安全フォールバック | サーバー PC 上の公式 MC 26.2 クライアント JAR パスを設定（リポジトリ同梱禁止） |
| 5 | **先行バッチ統合順序（`B-236`/`B-237`/`B-233`/`B-221`）** | `B-233` は `B-242a` 配置の共通読取 SPI で SoftDep No-Op。`B-221` 未統合時は単独スクリプト分岐。`B-236`/`B-237` は `B-242c` 実装前に統合状況を確認し、`M`/`B`/`N` 引継後のキー重複ゼロを単体テストで強制 | `B-236` 統合後に `B-242c` を `main` 統合（`B-233`/`B-221` は前後不問） |

### 3.3 既存実コード照合（`main e6e25c13`）と正確な接続設計

事前独立パトロール 2 班で実ファイル・行番号・型制約まで突合した正確な接続設計を以下へロックする：

1. **座標共有＆可視性（`fugu-companion-bridge` `CoordinateShareService.java:14-19, 49-60, 78-84, 102` / `fugu-core-plugin` `CoordinateShareBridge.java:55, 113-130` / `CoordsCommand.java:47-53, 83-87` / `CoordsGui.java:20-59` / `plugin.yml:44` / `FuguCoordsExpansion.java:40-57` / `CoordinateMessages`）**:
   - 現行 `CoordinateShareService.parseVisibility("party")`（**L57**）が `Optional.empty()` を返し、`CoordinateShareBridge.java:119-122` も `PARTY` を拒否、`CoordsCommand.java:51, 85`・`CoordsGui.java:20-59`・`plugin.yml:44` にも `party` が未登録である。
   - **接続方針**: Wave 2（Lane B1）に **`fugu-companion-bridge`** を正式追加し、`CoordinateShareService.java:57` を `Optional.of(Visibility.PARTY)` へ解放、`CoordsCommand` ヘルプ/補完・`CoordsGui`（4 モードボタン）・`plugin.yml` usage・`CoordinateShareBridge`・`coords-preferences.yml` 永続化を一貫対応する。また `CoordinateShareService.approximate`（TAB `%fugucoords_*%` 用）もマップ側と同一の日次 HMAC 原点オフセット格子へ揃え、`FuguCoordsExpansion.java:50-54`（`%fugucoords_y%` 空文字）および `CoordinateMessages.tabLine` で `APPROXIMATE` 時の Y 座標を省略して TAB 経由の境界逆算迂回を防ぐ。制限ワールド内の `/coords` 実行時はマップ共有ピンを生成しない。
2. **MC ⇔ Discord アイデンティティ照合＆スレッド安全化（`IdentityRegistry.java:20-129` / `LinkIdentityAdopter.java:37-43`）**:
   - 現行 `IdentityRegistry` は正引き `resolve(PrincipalId)` のみで逆引きが存在せず、さらに**無同期の単一 JDBC `Connection`** 上で `setAutoCommit(false)/commit()` を直接操作している（WAL・`person_id` インデックスも未設定）。このまま Web OAuth 非同期照合とログイン時 `bind()` が並行実行されると DB 競合・例外が発生する。
   - **接続方針**: `B-242a` で `IdentityRegistry` 全メソッド（`revision`/`bind`/`resolve`/`findActivePrincipals`/`close`）を `synchronized (dbLock)` で直列化し、初期化時に `PRAGMA journal_mode=WAL; PRAGMA busy_timeout=5000;` と `CREATE INDEX IF NOT EXISTS idx_person_bindings_person_id ON person_bindings(person_id)` を適用し、`findActivePrincipals(PersonId)` を追加する（並行マルチスレッド単体テスト必須）。**Wave 2（Lane B2）へ前倒しして** `fugu-discord-hub` に `FuguIdentityLookupService` 実装と 3 系統即時失効監視（`AccountUnlinkedEvent`・JDA `GuildMemberRemoveEvent`・`PlayerKickEvent`/30 秒周期 `BanList` 差分照合）を登録する。
3. **死亡履歴＆`DeathKeep` 連携（`fugu-core-api/build.gradle.kts:1-14` / `DeathLocationStore.java:17-48` / `DeathKeepListener.java:69-103, 108-112, 138-162` / `DeathEscrowStore.java:70-148`）**:
   - **`fugu-core-api` は `paper-api` 非依存の純 Java モジュール**のため、`org.bukkit.entity.Item` 参照は渡せない。また Bukkit `PlayerDeathEvent#getDrops()` は `ItemStack` であり `Item` エンティティ未生成、かつ `DeathKeepListener`（`HIGHEST`）がドロップを抜き取る前に `DeathEscrowStore.create()` が旧エスクローの `dropAllAndClose(oldEscrow)` を実行する。
   - **接続方針**: `fugu-core-api` の `DeathLifecycleSpi` は純 Java DTO（`escrowId`, `playerUuid`, `worldName`, `x/y/z`, `expiresAtMs`, `totalStacks`, `totalItems`, `List<DeathItemSummary>`, `List<UUID> spawnedItemEntityIds`）のみを受け取る。`DeathEscrowStore.dropItems` のメインスレッド `runSync` 内で生成した `Item#getUniqueId()` を収集して同期通知し、`fugu-map` が同一メインスレッド上で `Bukkit.getEntity(uuid)` を解決して PDC `fugu:death_record_id` を刻印する（直接ドロップ追跡と相関手順の詳細は `3.8`）。リスポーン時のチャット案内は既存 `DeathKeepListener.onRespawn`（20 tick 後 `DeathKeepGui` 自動オープン）と重複しないよう 1 行導線へ整理する。
4. **チャット＆Discord 絵文字（`BidirectionalChatBridge.java:13-66` / `MinecraftChatListener.java:110-119` / `DiscordSrvChatHook.java:7-25` / `EmojiCatalog.java:25-120`）**:
   - `DiscordSrvChatHook.java:8-9` 準拠で DiscordSRV イベントは必ず `DiscordSRV.api.subscribe(...)` 専用クラスへ隔離する（Bukkit `registerEvent` 禁止）。
   - Web 発言は `Component.text("[Web] " + mcName + ": ")` 出力のみで偽 `AsyncChatEvent` を発火しない。Discord 転送時は必ず `setAllowedMentions(List.of())`（`@everyone`/`@here`/ロールメンション完全無効化）＋Markdown 制御無害化を強制し、絵文字ピッカー＆展開時は送信者ロールに対し `EmojiCatalog.canUse(entry, memberRoleIds, linked)` をサーバー側強制する。
5. **Jukebox 再生状態＆TCB 分離音声プロキシ（`PlaybackSession.java:21-25, 42-55` / `PlaybackManager.java:149-186, 1394, 1445, 1479-1540` / `LibraryStore.java:71, 640-651` / `ListeningRosterService.java:19-81` / `JukeboxMediaHandler.java:56-58, 251-275` / `JukeboxReadToken.java:59-119`）**:
   - 実コードの `PlaybackSession.Mode` は **`PLACED` / `BACKPACK` / `VANILLA_DISC`** の 3 種であり、`vizSample` は `LibraryStore#loadVizFile(audioHash)` と `ListeningRosterService.downsample16To8(...)` から算出する。`VANILLA_DISC`（`track == null`）はマップ上の音符＋曲名表示のみとし Web 音声同期対象外とする。
   - `MediaGateway` の `/v1/jukebox/audio/{hash}` は `media-gateway.secret` 由来 HMAC の `JukeboxReadToken` 必須・1 リクエスト 30 秒タイムアウト・同時 16 上限を持つ。TCB 分離のため **`fugu-map-gateway` に `media-gateway.secret` は絶対に渡さない**。再生／ジャケット要求時に Gateway が `8790` RPC で Paper（`fugu-map` → `fugu-jukebox` `JukeboxMapSnapshotSpi`）へ `(viewerMcUuid, sessionId, kind)` の短命 `JukeboxReadToken`（TTL 60〜120 秒）発行を依頼し（Paper 側で可視性＋`SyncListenService` `allowSync` 再検証）、Gateway はブラウザの `Range` 要求を **上限 512 KiB〜1 MiB チャンク** へ分割中継して数 ms で上流スロットを解放する。
6. **`FuguCombat` 独自モーション同期（`CombatMotionBroadcaster.java:111-225` / `CombatActorMotionCodec.java:16-120`）**:
   - `CombatMotionBroadcaster` が `fugu:combat_actor_motion_s2c`（`FCA1`）を送信する箇所（L111-225 付近）から、`MapActorMotionListener`（`fugu-core-api` SPI）へ `ActorMotionEvent(actorUuid, op[PLAY/STOP/HITSTOP], motionId, speed, hitstopFrames, targets)` をノンブロッキング通知し、アニメーション停止・ヒットストップ・v2 ターゲット座標まで Web 側で忠実再現する。
7. **4 系統自動イベント情報源（Lane B2 読み取り専用スナップショット API 追加）**:
   - 既存クラスの内部フィールドが `private` かつ一部は座標キャッシュ未保持であるため、Lane B2 で各サービスへ軽量な読み取り専用スナップショット API を追加し、メインスレッド上で安全に座標解決して `MapEventProvider` へ供給する：
     - 釣り: `FishingTournamentService`（全体向け `currentStatus()` 追加）＋ `NaburaService`（`activeSpots()` 追加）
     - ハント/レイド: `HuntService`（開催・アリーナ/ボス状態）＋ `RaidRunService`（募集/進行状態）。全出力は `fugu-map` の許可ワールドホワイトリストを通し、制限ワールド（`fugu_raid`・`fugu_hunt_arena`）開催イベントは自動で「進行中バナー＋通常世界の入場ゲート/開始案内」へ変換する（`/hunt arena here` 等の通常世界座標のみピン表示）
     - モブ/コマ: `RainbowMobHandler`（`activeRainbowMobIds()` 追加）＋ `CrazyPackTracker`（`activePacks()` 追加、エンティティ UUID からロード中座標解決）＋ `KomaBattleService`/`KomaBattleManager`（`activeBattleSummaries()` 追加、参加プレイヤー座標から解決）
     - 商人/施設: `fugu-villager-bridge`（`TraderSpawnService` / `TraderCatalog`）へ **9 商人座標キャッシュ＆永続化（`trader-locations.yml`：生成/ロード/移動時に自動更新）** を新設＋`/map event` 運営イベント（SQLite 永続）
8. **HUD エディタ統合（`CombatHudLayout.java:20-56` / `CombatClientSettings.java:65, 141-143` / `CombatHudLayoutScreen.java:31-53, 105-182, 318-366, 707-739`）**:
   - 既存 7 パーツ（`SKILL_BAR`, `HINT_PANEL`, `DUMMY_PANEL`, `JUKEBOX_HUD`, `RAID_HUD`, `RAID_BANNER`, `PET_HUD`）に 2 パーツを追加（`CombatClientSettings` は `HudPart.values()` 動的ロードのため既存 `combat.properties` と完全後方互換）：
     - `MINIMAP_HUD("minimapHud", "ミニマップ", 1.00f, 0.95f, 0.992f, 0.014f)`（右上配置）
     - `MAP_NAV_HUD("mapNavHud", "マップ案内", 1.00f, 0.95f, 0.50f, 0.015f)`（上部中央配置、バニラ BossBar 表示時は自動 Y オフセット回避）
   - **9 パーツ対応レイアウト改修（必須）**: ① 9 パーツ＋操作ボタンでも `640×360` で日本語ラベルが切れないようツールバーを 3 段構成（またはパーツ選択切替）へ再配分、② `MAP_NAV_HUD`（上部中央 `y ≈ 9px`）や `RAID_BANNER` 選択時／通常プレビュー重複時は `toolbarY()` を自動で下部寄せへ退避しドラッグ阻害ゼロ、③ `isPartVisibleInPreview()` でレイドプレビュー時に `MINIMAP_HUD`/`MAP_NAV_HUD` を自動非表示（`RAID_HUD` 重複防止）、④ `MINIMAP_HUD` 選択時は Row 3 を「ミニマップ 4 設定（形状/回転/洞窟/ズーム）」へ切替えて `MapClientSettings`（`map.properties`）へ即時保存、⑤ **「全リセット」（および `MINIMAP_HUD` 選択時の「標準」）で `CombatClientSettings` と `MapClientSettings` の両方を初期値へリセット**する。

### 3.4 アーキテクチャ・ポート・スロット分離・TCB 分離設計

`plans/INDEX.md` および `B-221` の TCB 分離原則に従い、外部 Web トラフィック・Discord OAuth 秘密鍵・永続セッション台帳を Paper JVM から完全隔離する（また `fugu-map-gateway` へ `media-gateway.secret` は一切渡さない）：

```text
[Browser https://knt5.com/map]  (www.knt5.com/map* -> 301 https://knt5.com/map*)
   │ HTTPS / WSS (Cloudflare Tunnel: knt5.com & www.knt5.com ^/map(/.*)?$ のみ転送)
   ▼
[fugu-map-gateway] (独立 JVM プロセス・SQLite map-gateway/sessions.db 保持)
   ├─ Public HTTP/WS : 127.0.0.1:8789 (/map/* のみ許可・それ以外は 404)
   │   ├─ Discord OAuth2 (PKCE+state) + 永続 session_id Cookie + CSRF 検証
   │   ├─ Three.js 3D/2D Webアプリ (vendor/ 同梱 ESM・CDN禁止) + 2Dタイル / 3Dメッシュ配信
   │   ├─ /map/ws (認証済み限定 WebSocket: 10Hz FMA2 バイナリ差分・イベント・チャット・ウィスパー・チャンク購読)
   │   ├─ /map/api/skins/{uuid}.png (登録済みUUID限定・Mojang allowlist キャッシュ・ボット用Steve/Alex)
   │   ├─ /map/api/emojis/{id} (EmojiCatalog登録済みID限定・cdn.discordapp.com 厳格 allowlist＋ローカルLRU・64KiB)
   │   ├─ /map/api/blocks/textures/{sha256}.png (127.0.0.1:8787 ループバック転送・64KiB上限)
   │   └─ /map/api/jukebox/audio/{sessionId} & cover/{sessionId} (Paper 8790 RPC短命トークン＋512KiB-1MiB分割Range中継)
   └─ Internal RPC/Stream : 127.0.0.1:8790 (ループバック専用・Cloudflare 非公開・双方向 HMAC-SHA256)
         ▲
         │ 双方向チャレンジ応答 (双方32Bノンス+±30s+deployment-id) + 5秒HB + 再接続時 FULL_SYNC Fail-Closed
         ▼
[Paper 26.2: fugu-map プラグイン]
   ├─ SQLite WAL: plugins/FuguMap/map.db (パーティ・ピン・死亡3状態・運営イベント・チャンク版・player_profiles)
   ├─ Off-thread Chunk Mesher (2 threads, 20 chunks/sec 上限, ChunkSnapshot+境界+AIブロック不変DTO)
   ├─ SoftDep/SPI Hooks: CustomBlockMapQuerySpi / Jukebox / Combat / DiscordHub / PlayerUx / 4系統Events
   └─ Companion Play Channels (PayloadTypeRegistry 独立登録): fugu:map_state_s2c / map_tile_s2c / map_action_c2s
```

- **ポート非重複＆検証スロット並列分離表（`main e6e25c13` 全文検索検証済み）**:
  - `8789`/`8790` およびオフセット `8889/8890`・`8989/8990` は既存全コード・スクリプト・他計画書と競合ゼロ。
  - 複数検証スロット同時稼働時のポート衝突を防ぐため、`verify-slots-init.ps1` および各スロット `config.yml`/起動引数で以下オフセットを固定割当する：

| 環境 | Map Gateway Public (HTTP/WS) | Paper ↔ Gateway Internal RPC | 備考 |
|---|---|---|---|
| **本番 / `slot-1`** | `127.0.0.1:8789` | `127.0.0.1:8790` | 本番 `cloudflared` 転送先（`slot-1` と本番は同時起動しない） |
| **検証 `slot-2`** | `127.0.0.1:8889` | `127.0.0.1:8890` | `live-test.ps1` / `real-client-test.ps1` AI 第 1 候補 |
| **検証 `slot-3`** | `127.0.0.1:8989` | `127.0.0.1:8990` | `live-test.ps1` / `real-client-test.ps1` AI 第 2 候補 |

### 3.5 可視性・パーティバイパス・視点視聴の完全権限マトリクス（サーバー側強制）

**絶対原則**: クライアント（Companion / Web ブラウザ）へ未認可の座標・動き・装備・死亡ピン・携帯 Jukebox を送信してクライアント側で隠す実装を禁止する。全フィルタリングは `fugu-map`（Companion 向け）および `fugu-map-gateway`（Web 向け、Paper から同期された可視性・パーティ membership に基づき視聴者セッションごとに投影）でサーバー側強制する。

| 対象プレイヤーの状態 | 本人 (`SELF`) | 同一パーティ (`SAME_PARTY`) | その他メンバー (`OTHER`) | 公開 TAB (`%fugucoords_*%`) |
|---|---|---|---|---|
| **`PUBLIC`（許可ワールド）** | 精細＋全情報 | 精細＋3D動作＋1P/追従視点 | 精細＋3D動作＋1P/追従視点 | 精細座標 |
| **`APPROXIMATE`（許可ワールド）** | 精細＋全情報 | **バイパス: 精細＋3D動作＋1P/追従視点** | **100m ぼかし円のみ（Y非公開・3D/視点/携帯JB除外）** | 同一 100m ぼかし座標（Y 非公開） |
| **`PARTY`（許可ワールド）** | 精細＋全情報 | **バイパス: 精細＋3D動作＋1P/追従視点** | **完全非表示（マーカー・3D・視点・携帯JBすべて除外）** | 非表示（空文字） |
| **`HIDDEN`（許可ワールド）** | 精細＋全情報 | **バイパス: 精細＋3D動作＋1P/追従視点** | **完全非表示（マーカー・3D・視点・携帯JBすべて除外）** | 非表示（空文字） |
| **透明化ポーション中 / スペクテイター（OP 含む）** | 本人のみ精細可 | **完全非表示（バイパス対象外）** | **完全非表示** | 非表示 |
| **許可外ワールド（`fugu_raid`, `fugu_hunt_arena`, 全インスタンス）** | 制限バッジのみ（地形非表示） | **「レイド/ハント中」バッジのみ（座標・地形・視点・携帯JBすべて非公開）** | **バッジのみ（座標・地形非公開）** | 非表示 |

- **許可ワールド明示ホワイトリスト（Fail-Closed）**: `fugu-map` の `config.yml` に `mapped-worlds: [world, world_nether, world_the_end]` を明示登録し、**ここに含まれない全ワールド（`fugu_raid`・`fugu_hunt_arena`・設定変更された `raid.world` / `hunt.colosseum-world`・将来追加の全インスタンス世界）は自動的に制限ワールド扱い**とする（ブラックリスト漏れを原理的に根絶）。また `RaidCommandGuard.java:12` 準拠でレイド中は `/w`/`/r` 許可・`/party`/`/map` 遮断となる仕様を明示維持する。
- **ぼかし座標（`APPROXIMATE`）の境界逆算＆交差特定防止**: 固定格子 `x=100k` とセッション毎ソルトを廃止し、格子原点自体を日次＋ワールド別 HMAC でずらす式を採用する：
  - `offsetX = hmac(serverDailySalt, playerUuid + ":" + world + ":" + epochDay) % 100`、`snapX = Math.floor((x + offsetX) / 100.0) * 100.0 - offsetX + 50.0`（Z 同様、Y 非公開）。日次（24h）固定により再ログイン交差特定を防ぎ、原点オフセットにより `x=100k` 境界往復逆算も防ぐ。TAB `%fugucoords_*%`（`CoordinateShareService.approximate`・`FuguCoordsExpansion`・`CoordinateMessages.tabLine`）も同じ計算・Y 省略を共有する。
- **認可喪失時の即時強制解除契約**: パーティ脱退/キック、可視性切替（`PUBLIC`→`HIDDEN`/`APPROXIMATE`/`PARTY`）、`EntityPotionEffectEvent(INVISIBILITY)`、`PlayerGameModeChangeEvent(SPECTATOR)`、`PlayerChangedWorldEvent`（制限ワールド入場）をトリガーに、権限を失った全視聴者へ ① 次フレームから対象データ（座標・モーション・携帯 JB）を完全除外、② Web 1P/3P 視点視聴中なら `pov_revoked` を即時送信してカメラを安全俯瞰へ戻す、③ Companion ナビ追従中なら即時ナビ解除＋通知を行う。
- **死亡ピン**: 本人のみ閲覧・ナビ可能（パーティメンバーであっても他人の死亡位置・装備内容は自動公開しない）。

### 3.6 通信プロトコル仕様（マジック・実輸送上限・レート制限・ページング・DoS 上限）

全既存チャンネル（`FMK1`/`FMA1`/`FMN1`/`FCA1`/`FBS1`/`FTV1` 等）と衝突しない専用マジック 6 種（`FMP1`/`FMT1`/`FMW1`/`FMG1`/`FM3D`/`FMA2`）を割り当て済み（独立パトロール全文検索で衝突ゼロ実証）。`fugu:map_*` 3 チャンネルは `fugu-jukebox` / `fugu-raid` と同様に独立 Play チャンネル（`MapNetworking.register()` で `PayloadTypeRegistry.clientboundPlay()/serverboundPlay()` 登録、`CompanionChannel` enum は変更不要）とし、`fugu-map-core` の単一コーデックを `fugu-companion-client`（`api`）および `fugu-companion-fabric`（`implementation`＋`include` Jar-in-Jar）で共有する（二重実装ゼロ）。上限値は **4B マジック＋1B バージョン＋ヘッダを含む実輸送フレーム総バイト数** とする。

| チャンネル | 方向 | 4B マジック / 版 | 実輸送上限（ヘッダ込） | 役割・ページング・防御仕様 |
|---|---|---|---|---|
| `fugu:map_state_s2c` | Paper → Companion | `FMP1` v1 | `32_767` B / フレーム | 軽量 `op` 分離（`ACTOR_DELTA` のみ 2〜5Hz 高頻度送信、`PINS_PAGE` / `DEATHS_PAGE` / `EVENTS_SYNC` / `PARTY_SYNC` / `NAV_STATE` は差分・ページング送信）。`stateGen` 単調増加番号付きで旧フレーム破棄。未対応クライアントへは無害スキップ |
| `fugu:map_tile_s2c` | Paper → Companion | `FMT1` v1 | `32_767` B / フレーム | 2D チャンクタイル（1 チャンク `16×16` パレット索引＋標高バイト＋洞窟レイヤー、deflate 後 ~250〜500 B、1 フレーム最大 48 チャンク）。`worldGen`・`chunkRev` 付き |
| `fugu:map_action_c2s` | Companion → Paper | `FMW1` v1 | `8_192` B / フレーム | 個人ピン CRUD（上限 50）、パーティ一時ピン設置/削除（1 人 3 個 FIFO・全体 12 個超過時エラー拒否）、パーティ招待/参加/脱退/キック/委譲、ナビ開始/解除、公開設定変更、`DROPPED_ON_GROUND` 手動確認、タイル要求（1 秒 10 リクエスト上限）。全入力をサーバー側で権限・文字長・染料色 ID・座標範囲検証 |
| `127.0.0.1:8790` Internal Stream | Paper ↔ Gateway | `FMG1` v1 (WS/TCP) | `262_144` B / フレーム | 単一ホスト内ループバック限定（`127.0.0.1`/`::1`、TLS 不要根拠: 外部 NIC 非公開・他ホスト不達）＋**双方向 HMAC-SHA256 チャレンジ応答**（双方 32B CSPRNG ノンス＋`±30s` タイムスタンプ＋`deployment-id`）＋5 秒ハートビート＆指数バックオフ再接続。再接続時は **`FULL_SYNC`（全可視性・パーティ・Jukebox・イベント・チャンク版）完了 ACK まで Gateway の外部 WS 配信・Jukebox 中継を Fail-Closed 抑止** |
| `wss://knt5.com/map/ws` | Gateway ↔ Browser | JSON + Binary (`FM3D` v1 / `FMA2` v1) | Client→GW `4_096` B / GW→Client `131_072` B | 永続セッション Cookie 検証＋`Origin: https://knt5.com` 厳格照合通過後のみ Upgrade 許可。**DoS 上限**: 1 ユーザー最大 **3 WS 接続**、全体最大 **64 接続**（設定上限 128）、チャンク購読半径 **12 チャンク**・変更 **4 回/秒**。`FM3D` v1 は 3D チャンクメッシュ差分、`FMA2` v1 は 10Hz プレイヤー状態コンパクトバイナリ差分（~40B/人・姿勢/モーション/手持/視点AOI優先配信、`fugu-map-core` 単一コーデックで生成・`fugu-map-gateway`／Browser で送受信）。**Web のカメラ移動・購読が Paper の新規チャンクロードを誘発することを絶対禁止** |

### 3.7 SQLite スキーマ（`plugins/FuguMap/map.db`・WAL モード）

すべての書き込みは専用非同期 DB ライタースレッド（単一接続＋`PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA foreign_keys=ON; PRAGMA busy_timeout=5000;`、定期 10 分およびシャットダウン時に `PRAGMA wal_checkpoint(TRUNCATE)` 実行）で行い、Paper メインスレッドの I/O ブロックをゼロにする。起動時に `schema_meta.version` がコード対応版より大きい場合は **Fail-Closed で起動拒否** する。

- `schema_meta(version INTEGER PRIMARY KEY, applied_at_ms INTEGER NOT NULL)`
- `player_profiles(mc_uuid TEXT PRIMARY KEY, mc_name TEXT NOT NULL, discord_name TEXT, skin_url TEXT, skin_model TEXT NOT NULL, updated_at_ms INTEGER NOT NULL)` — `PlayerJoinEvent` および OAuth ログイン時に更新（オフライン表示名・スキン URL キャッシュ TTL 24h）
- `parties(party_id TEXT PRIMARY KEY, leader_uuid TEXT NOT NULL, created_at_ms INTEGER NOT NULL)`
- `party_members(party_id TEXT NOT NULL, player_uuid TEXT NOT NULL UNIQUE, joined_at_ms INTEGER NOT NULL, FOREIGN KEY(party_id) REFERENCES parties(party_id) ON DELETE CASCADE)` — `INDEX(party_id, joined_at_ms)`
- `party_pins(pin_id TEXT PRIMARY KEY, party_id TEXT NOT NULL, owner_uuid TEXT NOT NULL, world TEXT NOT NULL, x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL, label TEXT NOT NULL, dye_color_id TEXT NOT NULL, created_at_ms INTEGER NOT NULL, FOREIGN KEY(party_id) REFERENCES parties(party_id) ON DELETE CASCADE)` — `INDEX(party_id, owner_uuid, created_at_ms)`。自動消滅カラムなし
- `personal_pins(pin_id TEXT PRIMARY KEY, owner_uuid TEXT NOT NULL, world TEXT NOT NULL, x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL, name TEXT NOT NULL, icon TEXT NOT NULL, dye_color_id TEXT NOT NULL, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)` — `INDEX(owner_uuid, created_at_ms)`（1 人上限 50 件をトランザクション内検査）
- `death_records(death_id TEXT PRIMARY KEY, player_uuid TEXT NOT NULL, world TEXT NOT NULL, x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL, cause TEXT NOT NULL, state TEXT NOT NULL CHECK(state IN ('DROPPED_ON_GROUND','ESCROW_HELD','EMPTY_DEATH','RECOVERED','LOST')), escrow_id TEXT, escrow_expires_at_ms INTEGER, total_stacks INTEGER NOT NULL, remaining_stacks INTEGER NOT NULL, remaining_items INTEGER NOT NULL, recovered_stacks INTEGER NOT NULL, lost_stacks INTEGER NOT NULL, key_items_json TEXT NOT NULL, despawn_remaining_ticks INTEGER NOT NULL, chunk_loaded INTEGER NOT NULL, died_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)` — `INDEX(player_uuid, died_at_ms DESC)`, `INDEX(escrow_id)`, `INDEX(state, world)`
- `admin_events(event_id TEXT PRIMARY KEY, title TEXT NOT NULL, description TEXT NOT NULL, category TEXT NOT NULL, world TEXT NOT NULL, x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL, radius REAL NOT NULL, starts_at_ms INTEGER NOT NULL, expires_at_ms INTEGER NOT NULL, created_by TEXT NOT NULL)` — `INDEX(expires_at_ms)`
- `chunk_revisions(world TEXT NOT NULL, chunk_x INTEGER NOT NULL, chunk_z INTEGER NOT NULL, rev INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL, PRIMARY KEY(world, chunk_x, chunk_z))`

### 3.8 死亡 3 状態ライフサイクル＆地面アイテム実体追跡仕様

```text
PlayerDeathEvent
  ├─ 同一 (playerUuid, tick) で DeathLifecycleSpi.onDeathEscrowCreated 発火済み
  │    └─ ESCROW_HELD 記録（MONITOR で EMPTY_DEATH 重複作成しない）
  │         ├─ 全額買い戻し完了 (onDeathEscrowResolved) ──► RECOVERED (自動消灯)
  │         └─ 一部未選択 / キャンセル / 期限切れ / 次回死亡時の旧エスクロー自動ドロップ
  │              └─ DeathEscrowStore.dropItems() -> onDeathEscrowDropped(oldEscrowId, spawnedEntityIds)
  │                   └─ escrow_id で既存行を引き当て、同一メインスレッドで Entity PDC 刻印＆追跡Set登録
  │                        └──► DROPPED_ON_GROUND (最強調ピン)
  ├─ drops 空 & escrow なし ───────────────────────────────► EMPTY_DEATH (アイコン縮小・1.0x灰文字・最下位)
  └─ DeathKeep 無効 / 直接ドロップあり
       └─ 残存 ItemStack へ一時マーカー PDC (fugu:tmp_death_id) 付与
            └─ 直後の同期 ItemSpawnEvent で ItemStack の一時 PDC を即剥離し
               Item エンティティ本体へ fugu:death_record_id 刻印＆追跡Set<UUID>へ登録（スタック互換性 100% 維持）
                 └──► DROPPED_ON_GROUND
                      ├─ EntityPickupItemEvent (本人 UUID):
                      │    ├─ 部分拾得 (event.getRemaining() > 0) ──► remaining_items のみ減算（追跡継続）
                      │    └─ 全拾得 (event.getRemaining() == 0) ───► 追跡Setから単回除去（冪等化）し
                      │                                               recovered_stacks++, remaining_stacks--
                      ├─ EntityPickupItemEvent (他者/モブ):
                      │    ├─ 部分拾得 (event.getRemaining() > 0) ──► remaining_items 減算（追跡継続）
                      │    └─ 全拾得 (event.getRemaining() == 0) ───► 追跡Setから単回除去し
                      │                                               lost_stacks++, remaining_stacks--（回収完了にしない）
                      ├─ InventoryPickupItemEvent (ホッパー):
                      │    ├─ 部分吸引 (残個数 > 0) ────────────────► remaining_items 減算（追跡継続）
                      │    └─ 完全吸引 (残個数 == 0) ───────────────► 追跡Setから単回除去し
                      │                                               lost_stacks++, remaining_stacks--
                      ├─ EntityRemoveEvent (Cause が UNLOAD / MERGE / PICKUP 以外):
                      │    └─ 追跡Setに未処理残存する場合のみ単回除去し lost_stacks++, remaining_stacks--
                      │       （奈落/炎/溶岩/爆発/時間消滅全網羅・PICKUP 除外＆Set冪等化で二重計上ゼロ）
                      ├─ ItemMergeEvent ───────────────────► 異 death_id / 通常ドロップとの合体はキャンセル禁止。
                      │                                      同一 death_id 同士のみ合体許可（消滅側をSet除去し remaining_stacks--）
                      ├─ remaining_stacks == 0 到達判定 ────► recovered_stacks > 0 && lost_stacks == 0 -> RECOVERED（自動消灯）
                      │                                      lost_stacks > 0（全喪失または一部回収＋一部喪失）-> LOST
                      │                                      （UI に「回収 X スタック / 喪失 Y スタック」と内訳・理由を明示）
                      └─ サーバー再起動・EntitiesLoadEvent ─► 隣接 3×3 チャンク含む PDC 付き生存 Item と再照合
```

- **チャンクロード実測タイマー＆WAL 保護**: ロード中チャンクの追跡エンティティから `min(6000 - item.getTicksLived())` を 1 秒周期で**メモリ上**更新し、SQLite 永続化は **10 秒周期バッチ＋チャンクアンロード時＋状態遷移時＋シャットダウン時** のみ実行して WAL 肥大化を防止する。アンロード時は `chunk_loaded = 0` としてタイマー停止・UI に「残り `4:32`（非ロード中・停止中）」を表示。
- **重要装備サマリー (`key_items_json`)**: `EnchantBridgeQuery` / 真エンチャント PDC（`DeathKeepPricing.java:287-289` 準拠）を参照して真レベル（例: `ネザライト剣(鋭さ2048)`）を抽出し、シュルカーボックス・`fugu:bag_instance`・高レア品を優先最大 5 件記録。金床カスタム名は装飾/制御文字除去＋32 文字上限でサニタイズ。
- **萎え落ち防止 UX＆保護上限**: リスポーン時の案内は既存 `DeathKeepListener.onRespawn` 通知および 20 tick 後 `DeathKeepGui` 自動オープンを阻害せず 1 行統合導線（`/map nav death` クリック実行）とする。アクティブなアイテムあり死亡（`DROPPED_ON_GROUND` / `ESCROW_HELD`）は **最大 50 件・期限なし保護** とする（プルーニングは非アクティブ履歴 `EMPTY_DEATH`→`RECOVERED`→`LOST` の古い方から優先削除。50 件すべてアクティブで満杯のときは、**新規死亡がアクティブ（`DROPPED_ON_GROUND` / `ESCROW_HELD`）の場合のみ最古アクティブ 1 件を退避**し、**新規死亡が `EMPTY_DEATH` の場合は既存アクティブ 50 件を保護して新規 `EMPTY_DEATH` を記録スキップ**することで丸腰デスによる装備ロストを原理的に防ぐ）。

### 3.9 3D/2D 地形メッシャー・WebGL2 テクスチャ配列・`B-233` AI ブロック統合＆負荷予算

| 項目 | 仕様・有限予算（上限強制） |
|---|---|
| **メインスレッド負荷** | `ChunkSnapshot(includeBiome=true)`＋隣接境界 1 列（キャッシュ参照）＋同一ティック `CustomBlockMapQuerySpi` 配置スナップショットの不変 DTO 取得のみ実行（1 tick 最大 2 チャンク、予算 `<= 1.0ms/tick`）。メッシュ構築・圧縮・I/O は完全オフスレッド（2 スレッド固定プール、キュー上限 256、重複座標自動マージ） |
| **差分反映レイテンシ** | ブロック設置/破壊/爆発/ピストン/燃焼/成長/`CustomBlockVisualListener#onCustomBlockVisualChanged` で `(world, cx, cz, sectionY)` を汚損マーク → `1.0s` デバウンス後に再生成し `1〜3 秒` で WS 配信 |
| **3D メッシュ形式 (`FM3D` v1)＆非立方体・バイオーム着色** | `16×16×16` セクション単位で 4 区分メッシュ化：① 不透過フル立方体＝Greedy Meshing（隣接境界 1 列含む面カリング＋頂点 AO 4 段階）、② 階段/ハーフブロック/柵/板ガラス＝簡易プリミティブテンプレート、③ 花/草/松明＝交差クワッド、④ 水/氷/色付きガラス＝半透明パス。草/葉/水はバイオーム LUT 頂点カラー乗算で灰化を防止。1 セクション平均 4〜18 KiB（deflate 後） |
| **ネザー天井カット＆洞窟表示** | **2D タイル/ミニマップ（ネザー・洞窟）**: `y = 122` から下向き走査し最初に連続 2 ブロック以上の空洞を抜けた直下の固体表面を採用（安全フォールバック付き）。**Web 3D（ネザー）**: 岩盤直下の連続固体天井層を自動スキップする天井カリング＋Web UI の **手動 Y スライス高さスライダー** を提供 |
| **ディスクキャッシュ＆初回スキャン** | `map-gateway/cache/meshes/` 上限 **2 GiB**（LRU 退避）。初回フルスキャンは既存生成済みチャンクのみを対象に `world.getChunkAtAsync(cx, cz, false)`（`gen=false`・未生成チャンク絶対非生成、同時ロード上限 16＋即チケット解放、低優先度 10 chunks/sec、TPS 19.5 未満時は自動一時停止） |
| **バニラテクスチャ（WebGL2 `DataArrayTexture`）** | Greedy Meshing のタイリング UV 破綻・ミップマップ滲みを原理的に根絶するため、単一 2D アトラスではなく **WebGL2 `THREE.DataArrayTexture`（`16×16×N` 層、`sampler2DArray`・ハードウェア `RepeatWrapping`＋ミップマップ）** を採用する。ローカル MC 26.2 クライアント JAR から初回起動時に `assets/minecraft/textures/block/*.png` を抽出パック（リポジトリ非同梱、JAR 不在時は `MapColor` 単色＋法線陰影へ自動フォールバック、WebGL2 非対応端末は 2D モードへフォールバック） |
| **`B-233` AI ブロック対応** | `CustomBlockMapQuerySpi`（SoftDep）で座標・`facing(NORTH/SOUTH/EAST/WEST/UP/DOWN)`・`stateByte(0..7)`・`stateTextureSha256`・`resolution(16/32/64)`・`renderLayer`・`lightLevel` を取得し、メッシュ `customBlockOverlays[]` へ格納。Web 側は `/map/api/blocks/textures/{sha256}.png`（`MediaGateway` `127.0.0.1:8787` ループバックプロキシ、`^[0-9a-f]{64}$` 厳格検証、`nosniff`、**`64 KiB` 上限**＝`B-233` 完全一致、クライアント GPU LRU 上限 256）で `facing` 回転付き 6 面ストリップを `NearestFilter` 描画 |
| **Web クライアント VRAM/1P 視点/同梱** | 2 段階 LOD（近距離: フル 3D 半径 12 チャンク、中遠距離: ハイトマップ簡易 3D 半径 48 チャンク、俯瞰: 2D 高速タイル自動切替）。距離外メッシュは `geometry.dispose()` 即時解放。1P 視点視聴時は対象プレイヤー自身の頭・胴メッシュを非表示（手元アイテムのみ描画）＋周辺チャンク最優先プリフェッチ。Three.js はピン留め ESM バンドル（ライセンス＋SHA-256 検証）を `fugu-map-gateway/src/main/resources/web/vendor/` へ同梱（CDN 禁止） |
| **Companion 2D タイル予算** | クライアントメモリ LRU 最大 512 チャンク（約 32 MiB 未満）、OpenGL `DynamicTexture` アトラス 1 枚再利用、ワールド切替・切断時に必ず `close()` 解放 |

### 3.10 セキュリティ・認証・チャット/ウィスパー・Jukebox 保護契約

1. **Discord OAuth2 メンバー限定ゲート・永続セッション台帳・CSRF 防御（Fail-Closed）**:
   - 未認証リクエストは `/map/auth/login`・`/map/auth/callback`・`/map/health`（最小応答のみ）を除きすべて `401` またはログイン画面リダイレクト。`Host: www.knt5.com` の `/map*` はログイン前に `301 https://knt5.com/map*` へ正規化。
   - OAuth2 は **Authorization Code + PKCE (`S256`) + 128-bit 乱数 `state` Cookie**（サーバー側有界マップ上限 1,024 件・TTL 5 分・コールバック単回消費削除＋定数時間比較）。ログイン IP レート制限は `CF-Connecting-IP` 基準で **10 回/分**。
   - **永続セッション台帳（`map-gateway/sessions.db` SQLite WAL）**: `web_sessions(session_id PRIMARY KEY, discord_user_id, mc_uuid, created_at_ms, expires_at_ms, last_verified_ms, revoked INTEGER)` を管理し、Cookie（`HttpOnly; Secure; SameSite=Lax; Path=/map`）には HMAC 署名付き `session_id` のみ格納（24h＋スライド最大 7 日）。Gateway 再起動でもログアウト・失効が復活しない。
   - 状態変更 HTTP API（`/map/auth/logout` 含む）はすべて `POST`/`PUT`/`DELETE` 限定とし、`Origin == https://knt5.com`＋`Sec-Fetch-Site: same-origin`＋`X-Fugu-CSRF: 1` を必須検証する。
   - ログイン完了時に `8790` RPC で Paper 側へ照会し、① 対象ギルド所属 AND ② `IdentityRegistry`（または未採用 `DiscordSRV` リンク）でコンフリクトなしの `mcUuid` 紐付けあり AND ③ Minecraft BAN されていないこと、の 3 条件全一致時のみセッション発行。
   - **即時＆定期失効**: 5 分周期再検証に加え、Paper 側 3 系統（`AccountUnlinkedEvent`・JDA `GuildMemberRemoveEvent`・`PlayerKickEvent`/30 秒周期アクティブ対象 `BanList` 差分照合）から即時失効を `8790` プッシュし、`revoked=1` 更新＋該当 WS を `4401` で即時切断。Paper 接続断時は新規ログイン拒否＋再検証期限超過セッションを Fail-Closed で `4401` 切断。
   - **開発モック認証の多重安全鎖**: `production=true && allowDevMockAuth=true` は JVM 起動時例外終了。開発モード時でも `CF-Connecting-IP`/`CF-Ray`/`X-Forwarded-For` 付与リクエストは `403` 拒否＋一時トークンヘッダ `X-Fugu-Dev-Mock-Token` 必須。
2. **シークレット保護＆`.gitignore` Wave 1 前倒し**:
   - 新設シークレット 3 種：`map-gateway/map-gateway.secret` ⇔ `plugins/FuguMap/map-gateway.secret`（ペア SHA-256 一致必須）、`map-gateway/discord-oauth.secret`、`map-gateway/cookie-signing.secret`（32B 以上）。
   - **Wave 1（`B-242a`）最優先**で `.gitignore` へ `*.secret`・`map-gateway/cache/`・`map-gateway/sessions.db*` を追加し、`git check-ignore` 単体検証を必須化。`production=true` 時は `dev` 値／16 文字未満を Fail-Closed で起動拒否。
3. **SSRF・パストラバーサル・XSS・コマンドインジェクション・メンション爆撃完全遮断**:
   - **スキンプロキシ（`/map/api/skins/{uuid}.png`）**: `player_profiles` 登録済み（紐付けまたはログイン履歴あり）UUID のみ許可し未知 UUID は `404` 即拒否（Mojang 無制限照会・キャッシュ枯渇 DoS 禁止）。URL は `https://textures.minecraft.net/texture/[0-9a-f]{40,128}` 完全一致（リダイレクト無効、3 秒タイムアウト、64 KiB 上限、PNG マジック検証）。オフラインボット/失敗時は組み込み Steve/Alex PNG へフォールバック。
   - **絵文字プロキシ（`/map/api/emojis/{id}`）**: 認証 Cookie 必須、Paper から同期された `EmojiCatalog` 登録済み `^\d{17,20}$` のみ許可し、`https://cdn.discordapp.com/emojis/{id}.{png|gif}?size=64` 厳格 allowlist 取得＋Gateway ローカル LRU キャッシュ（リダイレクト禁止、3 秒タイムアウト、64 KiB 上限、PNG/GIF マジック検証、`nosniff`、`media-gateway.secret` 非依存）へ一本化して CSP `img-src 'self' data: blob:` を維持。
   - **チャット＆ウィスパー安全化**: 平文正規化（制御文字・`§`/`&` 除去、チャット 256 文字/ピン名 32 文字上限）、Paper 側 `Component.text(...)` 出力のみ（`dispatchCommand` 全面禁止）、Discord 送信時 `allowedMentions=[]`＋Markdown 無害化、`EmojiCatalog.canUse` サーバー側強制、トークンバケット（5 通/10 秒・バースト 3）＋ミュート判定（Paper Ban＋Discord タイムアウト/連携ミュート設定）。Web 側は `textContent` 原則＋`innerHTML` 全面禁止＋厳格 CSP（`default-src 'self'; img-src 'self' data: blob:; connect-src 'self' wss:; script-src 'self'; object-src 'none'`）。
   - **全経路ウィスパー（`/w` `/msg` `/tell` `/r` `/reply`）**: `fugu-map` が Paper `LifecycleEvents.COMMANDS` で優先登録し、宛先補完に「MC オンライン ∪ 認証済み Web 閲覧中メンバー」を統合（`@a` 等セレクタ拒否）。① MC＋Web 両方なら重複なしで双方へ配信、② Web のみ閲覧中なら Web へ配信＋送信者へ `[Web閲覧中へ送信]` 表示、③ 不在時エラー、④ `/r` は MC/Web 問わず直近相手へ返信、⑤ ギルドメンバー限定の仕様として Web 閲覧中配信を許可。
4. **Jukebox 認証プロキシ（`JB-05` 準拠・TCB 分離）**:
   - `fugu-map-gateway` に `media-gateway.secret` を渡さず、音声（`/map/api/jukebox/audio/{sessionId}`）およびカバー（`/map/api/jukebox/cover/{sessionId}`）の要求ごとに Paper `8790` RPC から可視性＋`allowSync` 再検証済みの短命 `JukeboxReadToken`（60〜120 秒）を取得してループバック取得のみに使用。ブラウザへのトークン/秘密露出ゼロ。
   - `Range` 要求を **512 KiB〜1 MiB チャンク** へ分割中継（1 ユーザー同時 1 ストリーム・`Cache-Control: private, no-store`・`nosniff`）して上流 30 秒タイムアウト＆16 同時上限を回避。曲切替/一時停止/シーク/非公開化時は WS `jukebox_sync`/`jukebox_revoke` 即時送信（ドリフト `> 350ms` 補正、RTT/2 時刻校正、クリック起動）。Chromium/Firefox を正式対応とし、Safari の Ogg 非対応時は UI 案内を表示する。

---

## 4. 実装手順・段階的 Wave ＆ 並列レーン分割（`B-242a` 〜 `B-242e`）

各 Wave が単独でビルド＆単体テスト通過可能な **5 サブバッチ（`B-242a`〜`B-242e`）** に分割し、依存逆転ゼロ・共有モジュール競合ゼロで進行する（`settings.gradle.kts` は Wave 1 → Wave 2 → Wave 4 で順次 `include(...)` を直列追加）。

| サブバッチ | レーン構成 | 担当モジュール（非重複） | 主な実装内容 |
|---|---|---|---|
| **B-242a（Wave 1: 秘密保護・共通 SPI・純 Java 共有コア基盤）** | Lane A1 | `.gitignore`, `fugu-core-api`, `fugu-identity-registry`, `fugu-map-core`（新設）, `settings.gradle.kts` | **最優先**: `.gitignore` へ `*.secret`・`map-gateway/cache/`・`map-gateway/sessions.db*` 追加＆`git check-ignore` 検証。`fugu-core-api` へ純 Java SPI 群（`PartyService` / `MapEventProvider` / `DeathLifecycleSpi`［純 Java DTO＋`List<UUID>`］ / `JukeboxMapSnapshotSpi` / `MapActorMotionListener`［`PLAY/STOP/HITSTOP`＋`targets`］ / `FuguIdentityLookupService` / `CustomBlockMapQuerySpi`［`facing`/`state`＋`CustomBlockVisualListener`］）新設。`IdentityRegistry` へ `synchronized (dbLock)`＋WAL＋`person_id` インデックス＋`findActivePrincipals` 追加（並行テスト必須）。`fugu-map-core`（`FMP1`/`FMT1`/`FMW1`/`FMG1`/`FM3D`/`FMA2` 単一コーデック、可視性＆パーティバイパス純エンジン、日次 HMAC 100m ぼかし、死亡 3 状態遷移機械、パーティ一時ピン 3/12 規則純モデル、Greedy Meshing＆ネザー空洞 2D 純数学） |
| **B-242b（Wave 2: `fugu-map` Paper 本体・パーティ・死亡追跡・メッシャー・全 SPI 接続）** | Lane B1 | `fugu-map`（新設）, `fugu-companion-bridge`, `fugu-core-plugin`, `fugu-player-ux`, `settings.gradle.kts` | SQLite WAL `map.db`（全 9 テーブル・7 インデックス・`schema_meta` Fail-Closed・10 秒バッチ永続化・`wal_checkpoint`）、汎用 `/party`（委譲/解散/オフラインキック/独立並存）、`fugu-companion-bridge` `parseVisibility("party")` 解放＆日次オフセット統一、`CoordsCommand`/`CoordsGui`/`plugin.yml` 4 モード化＆`FuguCoordsExpansion`/`CoordinateMessages.tabLine` の `APPROXIMATE` 時 Y 省略＆制限世界ガード、`DeathKeepListener`/`DeathEscrowStore` 接続＆`ItemSpawnEvent` 一時 PDC 移設＆追跡 `Set<UUID>` 冪等管理（`EntityRemoveEvent` `UNLOAD/MERGE/PICKUP` 除外・部分拾得/ホッパー部分吸引対応・異 `death_id` `ItemMergeEvent` 禁止・真エンチャント PDC 抽出・50 件無期限アクティブ保護＆満杯時 `EMPTY_DEATH` 非上書き）、許可ワールドホワイトリスト、オフスレッド差分 2D/3D メッシャー（バイオーム LUT・非立方体 4 区分・`getChunkAtAsync(false)`・`CustomBlockMapQuerySpi` SoftDep）、10Hz 状態＆`8790` 双方向 HMAC＋`FULL_SYNC` ストリーム、Paper `LifecycleEvents.COMMANDS` `/w`/`/msg`/`/tell`/`/r`/`/reply` 登録 |
| 同 Wave 2 後続/並列 | Lane B2 | `fugu-discord-hub`, `fugu-combat`, `fugu-jukebox`, `fugu-fishing`, `fugu-rpg`, `fugu-raid`, `fugu-mob-bridge`, `fugu-villager-bridge` | **`FuguIdentityLookupService` 実装＋3 系統即時失効監視（`AccountUnlinkedEvent`/`GuildMemberRemoveEvent`/`PlayerKickEvent`＋30s `BanList` 照合）を Wave 2 へ前倒し実装**。`CombatMotionBroadcaster`（L111-225）モーション通知、`JukeboxMapSnapshotSpi`（`PLACED/BACKPACK/VANILLA_DISC`・`LibraryStore#loadVizFile`・短命 `JukeboxReadToken` 発行 RPC）、釣り/ナブラ/虹モブ/クレイジーパック/コマバトル各サービスの読み取り専用スナップショット API 追加、`fugu-villager-bridge` 9 商人座標永続キャッシュ新設＆`MapEventProvider` 登録 |
| **B-242c（Wave 3: Companion ミニマップ・全体マップ・ナビ・HUD エディタ統合）** | Lane C1 | `fugu-companion-client` | `fugu-map-core` へ `api` 依存（単一コーデック共有）、クライアントマップ状態・2D タイルキャッシュ・ナビ追従計算（異ディメンション対応）、`CombatHudLayout.HudPart` へ `MINIMAP_HUD`/`MAP_NAV_HUD` 追加、`MapClientSettings`（4 設定のみ `map.properties` 永続化） |
| 同 Wave 3 順次 | Lane C2 | `fugu-companion-fabric`, `fugu-command-hub` | **※ `B-236` 統合確認後着手**。`fugu-map-core` を `implementation`＋`include`（Jar-in-Jar）、独立 Play チャンネル `MapNetworking.register()`、MC UI v2 石造りミニマップ HUD（丸/四角・追従/北固定・自動洞窟・3 段階ズーム・外周ナビ矢印・染料 12 色限定）、上部コンパス案内バー（BossBar 回避）、`CombatHudLayoutScreen` 9 パーツ対応（3 段化・上部中央退避・レイドプレビュー非表示・`MINIMAP_HUD` Row 3・全リセットで 4 設定含め初期化）、`FuguMapScreen`（パン/ズーム・プレイヤー選択案内・パーティ招待＆右クリック一時ピン・3 状態死亡一覧［アイコン縮小・`1.0x` 文字］＆即案内・4 系統イベントフィルタ・`B-237` 準拠 `← メニュー`）、`M`/`B`（モーダルなし即作成）/`N` 登録（`B-236` 予約帯引継・重複ゼロテスト更新）、`/menu` `adventure`/`social` 枠追加、`MapUiBotScenario`（`src/clientBot`） |
| **B-242d（Wave 4: `fugu-map-gateway` ＆ Three.js Web 3D/2D・スキン/視点・AI ブロック・Jukebox 再生）** | Lane D1 | `fugu-map-gateway`（新設）, `settings.gradle.kts` | `127.0.0.1:8789`（Public `/map/*`、`www.knt5.com` 301 正規化）＋`127.0.0.1:8790`（Internal 双方向 HMAC＋`FULL_SYNC` Fail-Closed）分離サーバ、SQLite `sessions.db` 永続セッション台帳＋Discord OAuth2（PKCE＋`state` 有界マップ＋CSRF＋開発モック多重防御＋即時/定期失効）、ローカル JAR WebGL2 `DataArrayTexture` 抽出＆フォールバック、`B-233` 6 面ストリッププロキシ（64 KiB）、登録済み UUID 限定スキンプロキシ＆ボットフォールバック、`/map/api/emojis/{id}` allowlist＋LRU 認証プロキシ、Jukebox 分割 Range 中継（`audio/{sessionId}`・`cover/{sessionId}`・Paper RPC 短命トークン・トークン非露出・WS 即時停止）、Three.js（`vendor/` 同梱 ESM・3D/2D・ネザー手動 Y スライス・LOD・`FM3D`/`FMA2` v1 バイナリ復号＆10Hz スキンリグ・1P 自頭非表示/3P カメラ・DoS 接続上限） |
| **B-242e（Wave 5: 双方向チャット＆Discord 絵文字・全経路ウィスパー結合・配布/検証スクリプト整備・総合検証）** | Lane E1 | `fugu-discord-hub`, `fugu-map`, `fugu-map-gateway`, `distribution` | ループ防止 Web↔MC↔Discord 双方向チャット（`allowedMentions=[]`・`EmojiCatalog.canUse` 強制・絵文字ピッカー）、全経路ウィスパー（Web↔MC `/w`/`/r`・Web↔Web）結合、`distribution/patchnotes-site/cloudflare/config.yml.example`（`knt5.com`/`www.knt5.com` 対称追記）、`verify-slots-init.ps1`（スロット別ポート `8789/8889/8989`）・`stage-prod-26.2.ps1`（4 箇所: `$nextJars`/非 `-StageNext` 削除/`map-gateway/` 配備/SHA-256）・`live-test.ps1`/`real-client-test.ps1`（Gateway 起動・停止・ログ採取・シナリオ追加）。`B-221` 統合済みなら `watchdog-prod.ps1`/`prod-preflight-check.ps1` 追記、未統合なら `distribution/scripts/start-map-gateway.ps1` 単独スクリプト＋`B-221` 統合フック仕様書を配置。2-Bot・実クライアント・実ブラウザ総合検証 |

### 開発・マージ手順（安全ルール厳守）
1. 各サブバッチ着手前に `fugu-coord.ps1 status` および `check-main-clean` を実行し、専用 worktree・一意レーン登録で隔離作業する（作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 非編集）。
2. 実装は爆速実装係へ委譲し、実装担当による自己検証を禁止する。検証は必ず独立パトロール（`P0=0 / P1=0`）および指揮官が行う。
3. 実機検証は `fugu-coord.ps1` 予約キュー経由で `slot-2`（`8889/8890`） / `slot-3`（`8989/8990`）を優先使用し、本番サーバー・本番プレイヤー DB・`pins.json`・稼働中 `cloudflared` 設定にはユーザー明示 OK がない限り一切接触しない。
4. サーバー PC 側常駐はユーザー範囲（現行ユーザータスクスケジューラ・`%LOCALAPPDATA%`）を既定とし、管理者権限（UAC）を要する操作を行う場合のみ実施前に内容と対象をユーザーへ提示して明示承認を得る（未承認・非実機時は `NEEDS-ADMIN.md` へ記録して止まる）。

---

## 5. 完了条件（品質ゲート＆証跡規律）

以下すべての項目を満たし、証跡を `docs/audits/YYYY-MM-DD-B-242-*.md` およびスクリーンショットフォルダへ保存した時点で `CLOSED` とする（証拠なき「動作確認済み」は一切禁止）。

### 5.1 単体テスト＆ビルド完全通過
- [x] 新設・変更全モジュール（`fugu-core-api`, `fugu-identity-registry`, `fugu-map-core`, `fugu-map`, `fugu-map-gateway`, `fugu-companion-bridge`, `fugu-core-plugin`, `fugu-player-ux`, `fugu-discord-hub`, `fugu-combat`, `fugu-jukebox`, `fugu-fishing`, `fugu-rpg`, `fugu-raid`, `fugu-mob-bridge`, `fugu-villager-bridge`, `fugu-command-hub`, `fugu-companion-client`, `fugu-companion-fabric`）の `./gradlew <module>:test --rerun-tasks --no-daemon` が 100% PASS（既知環境依存 2 件除く）。
- [x] 必須単体テスト網羅：
  - **秘密保護＆並行 DB**: `git check-ignore` で `*.secret` / `sessions.db` / `cache/` が除外されること、`IdentityRegistry` の並行 `bind()`＋`findActivePrincipals()` マルチスレッド競合ゼロ、`map.db` `schema_meta` 未来版 Fail-Closed 拒否。
  - **可視性＆パーティバイパス全表**: `PUBLIC`/`APPROXIMATE`/`PARTY`/`HIDDEN` × `SELF`/`SAME_PARTY`/`OTHER` × 透明化（OP 含む）/スペクテイター/許可外ワールド（`fugu_raid`, `fugu_hunt_arena`, 任意インスタンス）の全組み合わせで未認可データが 1 バイトも出力されないこと、日次 HMAC 原点オフセット格子（TAB Y 省略含む）の境界非漏洩、権限喪失時の即時 `pov_revoked`＋ナビ解除。
  - **パーティ＆一時ピン**: 最大 8 人上限、招待 60 秒失効、リーダー脱退最古参委譲、オフライン保持＆キック、1 人 3 個 FIFO 置換、**全体 12 個到達かつ本人 3 個未満時のエラー拒否**、時間経過で自動消滅しないこと、解散時全消去。
  - **死亡 3 状態＆実体追跡**: `DeathKeep` 保管時の `EMPTY_DEATH` 非重複、`DeathEscrowStore.dropItems`（旧エスクロー含む `escrow_id` 相関）→`DROPPED_ON_GROUND`、`ItemSpawnEvent` 一時 PDC 剥離（スタック互換性維持）、`EntityPickupItemEvent` 部分拾得（`getRemaining() > 0`）＆ホッパー部分吸引時の残存継続、`EntityRemoveEvent(UNLOAD/MERGE/PICKUP)` 除外＋追跡 `Set<UUID>` 冪等除去（本人回収が `LOST` にならないこと）、一部回収＋一部喪失時の `LOST` 内訳表示、異 `death_id` `ItemMergeEvent` キャンセル、チャンク非ロード時タイマー停止、**アクティブ 50 件無期限保護＆50 件アクティブ満杯時の新規 `EMPTY_DEATH` スキップ（既存アクティブ非上書き）**、真エンチャント PDC 抽出、再起動復元。
  - **プロトコル＆内部ストリーム防御**: `FMP1`（`op` 分離）/`FMT1`/`FMW1`/`FMG1`/`FM3D`/`FMA2` の往復・ヘッダ込み上限超過拒否・不正マジック/旧世代拒否・レート制限、`8790` 双方向 HMAC チャレンジ応答＆再接続時 `FULL_SYNC` ACK 前 Fail-Closed 抑止。
  - **認証・セキュリティ**: `production=true && allowDevMockAuth=true` JVM 起動拒否、開発モック時の転送ヘッダ `403` 拒否、未認証 `/map/*` 拒否、`www.knt5.com` 301 正規化、PKCE＋`state` 単回消費、状態変更 CSRF 拒否、永続 `sessions.db` の再起動越え失効、3 系統即時失効→WS `4401` 切断、Paper 切断時 Fail-Closed、未知 UUID スキン `404`・allowlist 外 SSRF 拒否、`/map/api/emojis/{id}` allowlist、AI ブロック 64 KiB・SHA-256 検証、Jukebox RPC 短命トークン（`media-gateway.secret` 非保持）＆512KiB-1MiB 分割 Range ＆非公開携帯 JB 拒否＆`VANILLA_DISC` 安全処理、チャット `allowedMentions=[]`・`EmojiCatalog.canUse`・装飾/XSS/ループ遮断、WS 同時接続/購読 DoS 上限＆Web 由来チャンクロードゼロ。
  - **メッシャー＆UI 契約**: Greedy Meshing＋境界カリング＋バイオーム着色 LUT＋非立方体 4 区分＋ネザー `y=122` 空洞走査、`B-233` `facing` 回転付き 6 面 UV、`CombatHudLayout` 9 パーツ `640×360` 非重複クランプ＆`MAP_NAV_HUD` ツールバー退避＆全リセットで 4 設定初期化、Companion 全初期 `KeyMapping` 重複 `0 件`（`M`/`B`/`N` 引継確定）、染料 12 色プリセット＆`McUiPalette` WCAG AA `>= 4.5:1`＆等倍 `1.0x`。
- [x] `:fugu-companion-fabric:compileClientBotJava` および `:fugu-companion-fabric:jar` 成功。ビルド済み `FuguCompanion-*.jar` および内部 `META-INF/jars/*` に対する Zip エントリ走査（`jar tf` / PowerShell `ZipFile` 検査）で `BOT_HITS=0` / `JIJ_BOT_HITS=0` を実証し監査ログへ記録。

### 5.2 独立 Read-Only コードパトロール合格
- [x] Server 班（`fugu-map` / SPI / SQLite / 権限）・Client 班（`fugu-companion-*` / VRAM 解放）・Web/Security 班（`fugu-map-gateway` / OAuth / 永続セッション / WS / Three.js 解放）の独立パトロール（`docs/audits/YYYY-MM-DD-B-242-patrol.md`）にて **`P0=0 / P1=0`**。

### 5.3 隔離検証スロット 2-Bot ライブテスト 2 回連続 PASS
- [x] `fugu-coord.ps1` 予約キュー経由で `live-test.ps1 -Scenario b242-fugu-map`（`slot-2: 8889/8890` または `slot-3: 8989/8990`）を **2 回連続 PASS**（`fuguVia=0`）：
  - `/party` 作成・招待・参加・リーダー脱退委譲・`HIDDEN` 状態でのパーティ位置バイパス確認・パーティ一時ピン 3 個 FIFO 置換＆全体 12 個エラー拒否・解散消去
  - `/coords` 共有→3 分共有座標ピン生成、`/coords visibility party`＆`CoordsGui` 4 モード、個人ピン CRUD＆再起動永続化、制限ワールド（`fugu_raid`）での座標/地形非表示
  - `DeathKeep` 保管中→未選択ドロップ→地面実体追跡→本人回収自動消灯、他者拾得時の `LOST` 区別、丸腰再死亡時に前回装備ドロップが埋没しないこと
  - 4 系統イベント（釣り大会/ナブラ・ハント・虹モブ/コマ・9 商人キャッシュ・`/map event`）集約、Web↔MC 双方向チャット（`allowedMentions=[]`・重複 0）・`/w`/`/r` 全経路ウィスパー（Web のみ閲覧中宛て含む）到達

### 5.4 実クライアント OpenGL ＆ 実ブラウザ視覚検証 2 回連続 PASS ＆ 独立 Visual QA
- [x] `real-client-test.ps1 -Scenario fugu-map-ui -RequireCompanion` を **2 回連続 PASS**（`fuguErrors=0`）＋ Web マップ実ブラウザ検証（ユーザー範囲 `%LOCALAPPDATA%` Playwright Chromium・UAC 不要で検証スロットの `http://127.0.0.1:<slotPort>/map` へ実接続）を **2 回連続 PASS** し、`docs/audits/YYYY-MM-DD-B-242-evidence-shots/` へ以下 7 カットのスクリーンショット証跡を保存（コミット・JAR SHA-256・使用スロット・テストログ併記）：
  1. **ゲーム内ミニマップ HUD（丸/四角・回転・自動洞窟）＆上部コンパス案内バー**（非ネオン石造り・文字重なり/豆腐ゼロ）
  2. **`CombatHudLayoutScreen` 9 パーツ編集画面**（`640×360` 文字切れゼロ・`MAP_NAV_HUD` ツールバー非重複・`MINIMAP_HUD` Row 3 4 設定操作・全リセット反映）
  3. **`FuguMapScreen` 全体マップ**（プレイヤー選択→案内、右クリックパーティ一時ピン、3 状態死亡一覧＆「アイテムあり死亡へ即案内」、4 系統イベントピン、左上 `← メニュー` ボタン、`B` キー即ピン作成通知）
  4. **Web マップ未認証ゲート画面（Discord ログイン要求）および未紐付け/失効拒否画面（Fail-Closed 証跡）**
  5. **Web マップ 3D 俯瞰＆2D 切替表示**（Overworld バイオーム着色・非立方体 / Nether 自動空洞カット＋手動 Y スライス / The End、`B-233` モック `facing` 付き 6 面 AI ブロック描画含む）
  6. **Web 3D プレイヤーリアルタイム同期＆一人称（自頭非表示）/追従視点画面**（スキン動作・`FuguCombat` モーション・手持装備・Jukebox `PLACED/BACKPACK/VANILLA_DISC` 表示＆同期再生 UI・権限剥奪時 `pov_revoked` 証跡）
  7. **Web チャット（Discord 絵文字表示/ピッカー）＆全経路ウィスパー送受信証跡**（MC 実画面＋Web 実画面の対比）
- [x] 独立マルチモーダル Visual QA（`docs/audits/YYYY-MM-DD-B-242-visual-qa.md`）で全カット **`P0=0 / P1=0`**。
- [ ] 実クライアントの手触り・最終目視合格をユーザー確認後、`merge` リース経由で `main` 統合・`STATUS.md` / `NEXT-CONTEXT.md` 更新・本計画書 `CLOSED` 化（本番非接触・ユーザー最終手触り確認待ち）。

---

## 6. 実装チャットへの依頼文（Wave 1 着手用テンプレート）

```text
最新の AGENTS.md・docs/NEXT-CONTEXT.md・docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md を読み、fugu-coord.ps1 status と check-main-clean を確認したうえで、専用 worktree（feat/b242a-map-core-and-spi）とレーン登録（ses-b242a-map-core）を作成し、B-242a（Wave 1: 最優先で .gitignore へ *.secret / map-gateway/cache/ / map-gateway/sessions.db* を追加＆git check-ignore 検証、fugu-core-api へ純 Java SPI 群［PartyService / MapEventProvider / DeathLifecycleSpi(純Java DTO+UUID) / JukeboxMapSnapshotSpi / MapActorMotionListener(PLAY/STOP/HITSTOP+targets) / FuguIdentityLookupService / CustomBlockMapQuerySpi(facing/state+CustomBlockVisualListener)］新設、fugu-identity-registry の synchronized(dbLock)+WAL+person_id インデックス+findActivePrincipals 追加＆並行テスト、および新設純 Java 共有モジュール fugu-map-core の FMP1/FMT1/FMW1/FMG1/FM3D/FMA2 単一コーデック・可視性＆パーティバイパス純エンジン・日次 HMAC 原点オフセット 100m ぼかし・死亡 3 状態遷移機械・パーティ一時ピン 3/12 規則純モデル・2D/3D チャンクメッシャー純数学）を実装してください。
指揮官は設計・タスク分解・最終受入に専念し、実装は別担当へ委譲、検証は独立パトロール（P0=0/P1=0）で実施してください。対象モジュール単体テスト全PASSまで完了し、本番サーバー・pins.json・docs/STATUS.md・docs/NEXT-CONTEXT.md には一切触れないでください。
```

---

## 7. 完了実績サマリー（2026-12-14 CLOSED PASS）

全 Wave（`B-242a`〜`B-242g`）の実装・単体テスト・独立パトロール・隔離実機検証・Visual QA を完了し `main` へ統合済み（最新統合 `37b7d697`）。本番非接触であり、ユーザー実機手触り確認＆本番展開は別承認待ち。

| サブバッチ | マージコミット | 内容 | 検証・監査ログ |
|---|---|---|---|
| **B-242a**（Wave 1） | `bf16bf89` | 秘密保護（`.gitignore`）・共通純 Java SPI 7 種・`IdentityRegistry` 並行化・`fugu-map-core`（6 マジック単一コーデック・可視性/パーティ純エンジン・死亡 3 状態・2D/3D メッシャー純数学） | [設計メモ](../audits/2026-12-13-B-242a-design-memo.md) / [パトロール](../audits/2026-12-13-B-242a-patrol.md) |
| **B-242b**（Wave 2 Lane B1） | `14c381ee` | `fugu-map` Paper 本体（SQLite WAL `map.db`・汎用 `/party`・3 状態死亡実体追跡・差分メッシャー・8790 HMAC・`/w`/`/r`）＋ `fugu-companion-bridge` / `fugu-core-plugin` / `fugu-player-ux` | [設計メモ](../audits/2026-12-13-B-242b-design-memo.md) / [パトロール](../audits/2026-12-13-B-242b-patrol.md) |
| **B-242b2**（Wave 2 Lane B2） | `33f3a5ea` | 既存 8 モジュール Map SPI 実装（`discord-hub` 3 系統即時失効・`combat` モーション通知・`jukebox` 同期/トークン・4 系統イベント集約＆9 商人永続キャッシュ） | [設計メモ](../audits/2026-12-13-B-242b2-design-memo.md) / [パトロール](../audits/2026-12-13-B-242b2-patrol.md) / [テスト結果](../audits/2026-12-13-B-242b2-test-results.md) |
| **B-242d**（Wave 4） | `b3bcc609` | `fugu-map-gateway`（`8789`/`8790` 分離・Discord OAuth2＋永続 `sessions.db`・Three.js 3D/2D ビューア・10Hz スキン＆1P/3P 視点・AI ブロック/Jukebox/絵文字認証プロキシ） | [設計メモ](../audits/2026-12-13-B-242d-design-memo.md) / [パトロール](../audits/2026-12-13-B-242d-patrol.md) / [テスト結果](../audits/2026-12-13-B-242d-test-results.md) |
| **B-242e**（Wave 5） | `1189582b` | 双方向チャット＆Discord 絵文字・全経路ウィスパー結合・配布/検証スクリプト整備。`slot-2` 2-Bot＋Playwright 実ブラウザ `b242-fugu-map` 2 回連続 PASS（`0/0/0/0`）・独立 Visual QA 7 枚 PASS（`0/0/0`） | [設計メモ](../audits/2026-12-13-B-242e-design-memo.md) / [パトロール](../audits/2026-12-13-B-242e-patrol.md) / [テスト結果](../audits/2026-12-13-B-242e-test-results.md) / [実機証跡](../audits/2026-12-13-B-242e-evidence/) |
| **B-242f**（Web UI v2） | `e0b0548e` | Web UI v2 全面刷新（MC UI v2 石造り・実マイクラ素材 10 種テクスチャ抽出・浮遊ドック＆5 タブ）。`slot-2` 2 連 PASS・Visual QA 8 枚 `0/0/0` PASS | [パトロール](../audits/2026-12-14-B-242f-patrol.md) / [テスト結果](../audits/2026-12-14-B-242f-test-results.md) / [実機証跡](../audits/2026-12-14-B-242f-evidence/) |
| **B-242g**（Web フォント） | `b73e6652` | Web UI v2 へ IBM Plex Sans JP / Mono WOFF2 セルフホスト導入（ゼロ CDN）。`slot-2` 2 連 PASS・Visual QA 8 枚 `0/0/0` PASS | [監査](../audits/2026-12-14-B-242g-map-web-ibm-font-audit.md) / [実機証跡](../audits/2026-12-14-B-242g-evidence/) |
| **B-242c**（Wave 3） | `37b7d697` | Fugu Companion ゲーム内ミニマップ HUD（丸/四角・追従/北固定・自動洞窟・3 段階ズーム・染料 12 色）・上部コンパス案内バー（BossBar 回避・6m 自動到着）・全体マップ画面 4 タブ・`CombatHudLayoutScreen` 10 パーツ統合・`M`/`B`/`N` キー解放（全 26 初期キー重複 0）・`/menu` 導線（`fugu_map`/`fugu_party`）。3 モジュール 157 クラス 830 テスト PASS・`BOT_HITS=0`・`MAP_CORE_JIJ=1`・異種混成並列 4 体独立パトロール（Ember 1.1 max × 3 ＋ SubQ Savant 1.4 max × 1）全班 PASS・`slot-2` 実クライアント OpenGL `fugu-map-ui -RequireCompanion` 2 回連続 PASS（7 枚・`fuguErrors=0`）・独立 Visual QA 7 枚 `0/0/0` PASS。最新 `main` 撮影証跡: `distribution/spikes/evidence/real-client/20261214-182047-slot-2-p24408-fugu-map-ui/` | [計画](B-242c-MAP-COMPANION-MINIMAP-HUD.md) / [監査](../audits/2026-12-14-B-242c-map-companion-audit.md) |
