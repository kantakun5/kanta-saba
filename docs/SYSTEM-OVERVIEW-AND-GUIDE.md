# Fugu サーバー 全プラグイン・システム概要＆使い方ガイド

- 更新日: 2026-12-01
- 対象環境: Paper 26.2-87 / Fabric 26.2 / Java 25（モノレポ全 43 モジュール / 配備 29 Fugu JAR）
- 対象読者: プレイヤー・サーバー管理者・開発者

---

## 1. システム全体像（アーキテクチャ）

Fugu サーバーは **Paper プラグイン群（26 JAR）** を中核に、**Fabric クライアント MOD（1 JAR）**、**常駐外部サービス（2 JAR + Cloudflare Tunnel）**、および **共有ライブラリ・検証ツール群（14 モジュール）** で構成されるモノレポ設計です。

```text
[Minecraft 26.2 クライアント + FuguCompanion.jar (Fabric)]
   │  ├─ Minecraft 通信（ゲーム本体: playit / ローカル 1123）
   │  ├─ プラグインチャンネル（HUD / FOV / 画像設定 / Jukebox 制御・10Hz .viz）
   │  └─ HTTPS / HTTP Range（画像アップロード・サムネ・Jukebox 音声/カバー）
   ▼                                             ▼
[Paper 26.2-87 + 26 Fugu プラグイン]        [Cloudflare Tunnel (https://media.knt5.com)]
   │  ├─ FuguCore（SQLite 単一書込台帳・通貨・Hold/Capture・郵便・PriceOracle）   │
   │  ├─ 経済・商業 / ガチャ・カジノ / RPG・戦闘・レイド / 音楽・生活系          ▼
   │  ├─ FuguDiscordHub ◀──▶ DiscordSRV ◀──▶ Discord ギルド             [FuguMediaGateway (:8787)]
   │  ├─ FuguMediaBridge / FuguJukebox ──────────────────────────────────┘ (画像・パック・音声/カバー配信)
   │  └─ FuguProposalBridge ◀──▶ [FuguEconomyProposalWorker] (AI 価格提案・承認制)
```

### 1.1 実行コンポーネント別一覧

| 種別 | 成果物 | 役割 |
|---|---|---|
| **サーバー本体プラグイン（26 JAR）** | `FuguCore.jar` ほか 25 本 | ゲーム内ロジック・経済台帳・GUI・イベント制御 |
| **クライアント MOD（1 JAR）** | `FuguCompanion.jar`（Fabric 26.2） | HUD・画像送受信/GIF/WebP・FOV 演出・Jukebox OpenAL 再生/10 バンド EQ/Notion UI/3D カバー/TAB |
| **メディア配信サーバー（1 JAR）** | `FuguMediaGateway.jar`（`:8787`） | 画像/GIF/WebP・パック・Jukebox 音声/カバーの署名付き HTTP Range 配信（Paper 本体に画像/音声バイトを載せない設計） |
| **AI 経済提案ワーカー（1 JAR）** | `FuguEconomyProposalWorker.jar` | 保有量・取引ログから価格改定案を作成（残高直接書込は禁止、管理者承認制） |
| **公開トンネル** | `cloudflared`（`fugu-media` → `https://media.knt5.com`） | MediaGateway の高速 HTTPS 公開（管理面 `/v1/inspect` 遮断）。ゲーム本体は `playit` を維持 |
| **共有基盤・検証モジュール（14）** | `fugu-contracts`, `fugu-core-api`, `fugu-core-paper`, `fugu-controller`, `fugu-identity-registry`, `fugu-audit-sink`, `fugu-preflight`, `fugu-companion-bridge`, `fugu-companion-client`, `fugu-vault-bridge`, `fugu-rewards-bridge`, `fugu-proposal-contract`, `fugu-jukebox-core`, `fugu-test-harness` | 型契約・SQLite エンジン・署名/検証・BOM ハッシュ/Preflight・DSP/Opus/FFT 共有・結合テスト基盤 |

### 1.2 併用サードパーティプラグイン（12 JAR）

| プラグイン | Fugu での役割 |
|---|---|
| `VaultUnlocked` | 他プラグイン向けの経済 API ブリッジ（実体は `FuguCore` 台帳） |
| `LuckPerms` | 権限・グループ管理 |
| `Jobs` | 職業報酬の元イベント提供（実際の支払と累進課税は `FuguJobsBridge` が横取りして `FuguCore` へ記帳） |
| `AxMinions` | ミニオン稼働（付属 seller は無効化し `FuguMinionBridge` 経由で安全売却） |
| `LevelledMobs` | サーバー稼働日数連動のモブ難易度スケーリング（`/difficulty` と連動） |
| `BetterModel` | 固有トレーダー 8 人・ハントボス等のカスタム 3D モデル描画 |
| `DiscordSRV` | Discord 双方向テキスト連携・Bot 基盤（`FuguDiscordHub` / `FuguMediaBridge` が拡張） |
| `PlaceholderAPI` / `TAB` | TAB リスト・プレースホルダ表示（座標公開・Jukebox 聴取バッジ等） |
| `GSit` | スロット筐体の着席連携 |
| `BottledExp` / `CMILib` | 経験値ボトル・共通依存ライブラリ |

---

## 2. プレイヤー向け機能＆使い方ガイド

まずは **`/menu`** を開けば、主要なコマンド・GUI へワンクリックでアクセスできます。

---

### 2.1 ハブ・通貨・報酬・基本設定

#### `FuguCommandHub` — コマンドハブ＆物価かご
- **概要**: 全機能へのクリックメニューと、経済の目安になる 5 品物価かご。
- **コマンド**:
  - `/menu`（別名: `/hub`, `/fmenu`, `/cmds`）: プレイヤー向け総合メニュー GUI を開く（郵便未受取件数も表示）。
  - `/bukka`（別名: `/prices`）: 代表 5 品目の現在価格（物価かご）を確認。

#### `FuguCore` — ふぐコイン台帳・郵便・報酬・HUD・座標・難易度
- **概要**: 全経済プラグイン共通の単一通貨（**ふぐコイン**、小数点 2 桁）と、インベントリ満杯時にも安全に届く郵便（Mailbox）、各種デイリー/ログイン報酬、HUD、座標共有、稼働日難易度を提供。
- **コマンド**:
  - `/fugu balance` / `/fugu transfer <player> <amount>` — 残高確認・送金
  - `/fugu mailbox` / `/fugu claim` — 郵便の確認・受け取り（満杯時やオフライン時の報酬が入る）
  - `/loginreward`（`/logbo`, `/rewards`） — ログイン報酬 GUI・受け取り（東京 02:00 区切り）
  - `/onlinebonus`（`/obonus`） — オンライン接続時間ボーナス
  - `/daily`（`/dailies`） — デイリーチャレンジ進捗確認・報酬受取
  - `/achievements`（`/jisseki`） — 進捗（実績）達成コイン報酬の一覧・確認
  - `/hud [money|stats|performance] toggle` — Companion HUD の残高・統計・TPS 表示切替
  - `/coords` / `/coords gui` / `/coords visibility <public|approximate|hidden>` — 現在座標のチャット共有・TAB 公開範囲設定
  - `/difficulty`（`/serverday`） — サーバー稼働日数に応じた現在のモブ難易度を確認

--- 

### 2.2 経済・ショップ・取引・投資（8 システム）

#### `FuguServerShop` — サーバーショップ（Oracle 連動売買）
- **概要**: 全 1,400 品目超の価格オラクルに連動していつでも売買できる公式ショップ（買値＝Oracle×1.20、売値＝Oracle×0.80）。レイド戦利品の即換金先。
- **コマンド**:
  - `/shop` — カテゴリ別 GUI を開く
  - `/shop search <語>` — 英語 Material 名・日本語別名・カテゴリ名で検索
  - `/shop buy <item> [数量]` / `/shop sell <item> [数量]` — コマンドで直接 1〜2,304 個売買

#### `FuguSignShop` — プレイヤー看板チェスト店
- **概要**: 自分のチェストを無人販売／買取ショップ化（取引税 2%：半分が国庫・半分が消滅）。全額エスクロー＋ワールド保存整合で複製・税逃れを防止。
- **使い方**:
  1. チェストを置き、売りたい（または買いたい）アイテムを手に持つ。
  2. チェストを見ながら `/fugushop create <価格>`（または手動/Oracle 価格モード）。
  3. 購入者はチェスト／看板を左クリックで取引。
- **コマンド**:
  - `/fugushop create|mode|change|remove|info|list` — 店舗の作成・価格モード切替・管理
  - `/fugushop browse [page]` / `/fugushop search <語>` — サーバー内の公開看板店を検索・一覧表示（売り切れ・買取満杯時はオーナーへ通知）

#### `FuguVillagerBridge` — 固有トレーダー 8 人＆村人取引
- **概要**: 8 人の固有トレーダー（BetterModel 外見・無敵・02:00 JST 在庫更新）と、なじみ度（Tier 0〜4：最大 8% 割引・1 日購入枠拡大・限定品解放）システム。GUI 下段に **購入／売却／納品** の 3 タブを備える。
- **8 人のトレーダー**:
  - 武器屋ガルド（`weapons`）／防具屋ベルカ（`armor`）／食料品マロン（`food`）／薬屋リラ（`potion`）／鉱石商ドルガ（`ores`）／魔術師セラ（`magic`）／建築士トビ（`blocks`）／闇市ザン（`blackmarket`：通常アイテム全種を Oracle×80% で買取）
- **コマンド**:
  - `/fuguvillager traders` / `prices` / `quote` / `rep` — トレーダー一覧・相場・なじみ度確認

#### `FuguTrade` — プレイヤー間直接トレード
- **概要**: GUI でアイテム＋ふぐコインを安全に交換（双方確認 → 3 秒カウント → 最終確認、コイン取引税 2%）。途中クラッシュでも再開・返還される永続保護付き。
- **コマンド**: `/trade <player>`（別名: `/ftrade`, `/ptrade`）

#### `FuguAuction` — チャット入札オークション
- **概要**: 手持ちアイテムを最低価格付きで出品し、全体チャットで入札し合う時限オークション（終了間際の延長・差額 hold 管理）。
- **コマンド**: `/auction sell <最低価格>` / `/auction join` / `/auction cancel`

#### `FuguJobsBridge` — 職業収入＆日次累進課税
- **概要**: `Jobs` の職業収入を `FuguCore` へ記帳し、東京 02:00 リセットの日次累計に応じた累進課税（〜2,000: 0% / 〜6,000: 5% / 〜12,000: 10% / 12,000 超: 20%、税の半分は国庫・半分は消滅）を適用。
- **コマンド**: `/tax` — 今日の Jobs 収入・税額・次の税率段階までを確認

#### `FuguMinionBridge` — ミニオン自動売却
- **概要**: `AxMinions` のリンクチェスト内アイテムを安全に一括売却してふぐコインへ還元。
- **コマンド**: `/minionsell [on|off|status]`

#### `FuguMarket` — 株＆為替マーケット
- **概要**: サーバー内経済（モブ討伐・Jobs・ショップ売上）に連動する架空銘柄と、実為替（日銀/ECB）連動の FX をふぐコインで売買。
- **コマンド**: `/kabu` / `/kabu buy` / `/kabu sell` / `/kabu help`

---

### 2.3 ガチャ＆カジノ（`FuguGacha`）

- **ガチャ**: チケットまたはコインで抽選。天井（Pity）・再抽選・郵便受取・独自テクスチャリソースパック対応。
  - `/gacha` / `/gacha pull|odds|buy|claim|resume|ticket|pity|resourcepack`
- **コインフリップ（PvP）**: プレイヤー同士の 1 対 1 賭け。
  - `/coinflip <player> <金額>` → 相手が `/coinflip accept` または `/coinflip deny`
- **ブラックジャック（対ハウス）**: ヒット／スタンド／ダブル／インシュアランス対応。
  - `/blackjack <金額>` → `/blackjack hit|stand|double|insurance|no|status`
- **3 リールスロット（対ハウス）**: 設置されたスロット筐体に座ってプレイ（理論 RTP 約 98%、1 回最大 10,000・日次上限は Jobs 収入で拡張）。
  - `/slot odds` / `/slot <金額>`

---

### 2.4 冒険・レイド・RPG・戦闘・装備（5 システム）

#### `FuguRaid` — モジュール式多階層レイド（B-130）
- **概要**: 専用ワールド `fugu_raid` に自動生成される **3 階層・3 テーマ（1F `FACILITY` / 2F `ARCHIVE` / 3F `VAULT_FORGE`）・36 室** の脱出型レイド。
  - **エレベーター**: 日照センサー上で **ジャンプ＝上階**／**しゃがみ＝下階**。
  - **戦利品と抽出**: 4 ティア換金チェスト＆11 種モブから戦利品を集め、2F 予備／3F メインのロードストーン上で **5 秒静止** して生還。持ち帰った戦利品はそのまま `/shop sell` で即換金可能。
  - **死亡ルール**: 自前装備は 100% 保護（ロストなし）、レイド戦利品のみロスト。時間切れ（20 分）時は 50% 個数ランダム持ち帰り。
- **コマンド**:
  - `/raid start` / `/raid join` / `/raid leave` / `/raid status` / `/raid map [1-3]`

#### `FuguCombat` — ジョブ連携 MMO 戦闘＆スキル鍛冶（B-120 / B-121）
- **概要**: Hunter クラスによる通常 7 種＋Ult のスキル戦闘（6 枠ロードアウト）。自然湧きの強化「イカれモブ」討伐でコイン＆スキルアイテムを参加者全員へ分配。不要スキルの分解で「狩人の証」を得て、Lv1→5 強化・6 種の進化（連弩／捕縛罠／狩猟印／残影／雷嵐／百獣の王）が可能。
- **コマンド**:
  - `/class`（戦闘ジョブ選択）、`/loadout`（スキル枠＆CD 確認・鍛冶ボタン）、`/passives`（パッシブツリー）、`/skillforge [upgrade|evolve|dismantle|status]`（強化・進化・分解 GUI）

#### `FuguRpg` — 生涯 XP・ルーン・職スキル・協力ハント
- **概要**: 行動で貯まる生涯 XP と SP による攻撃スポークルーン強化、いつでも発動できる職スキル 2 枠、およびアリーナ参加型の協力ボスハント（チョガス／ニッキルム）。後発プレイヤー向けキャッチアップ補正あり。
- **コマンド**:
  - `/runes`（スキルツリー GUI）、`/progress`（生涯 XP/SP 確認）
  - `/jobskill [bind|slot|use]`、`/js1`（既定キー `R`）、`/js2`（既定キー `G`）
  - `/hunt [status|join|start|vote|claim]`（協力ハント参加・開始・投票・報酬受取）

#### `FuguMobBridge` — イカれモブ・RGB モブ
- **概要**: 自然湧きモブを視覚マーク付きで強化・群れ出現させる演出＆討伐ボーナス基盤（`FuguCombat` 等と連携）。

#### `FuguCrafting` / `FuguEnchantBridge` / `FuguPotions` — クラフト・エンチャント・ポーション拡張
- **`FuguCrafting`**: 作業台クラフト回数でレベル上昇（Lv1〜5：閾値 0/20/60/150/300）。制作物にレアリティと 6 種付加（攻撃・採掘・耐久・移動・落下軽減・幸運）が付く（砥石・ネザライト化・金床改名にも対応）。
  - コマンド: `/craftlevel [help]`
- **`FuguEnchantBridge`**: 任意のアイテムへバニラエンチャント効果を適用・引き継ぎ（設置ブロック・ボート/トロッコ・食べ物/ポーション・クラフト合算 255 超え等）。
- **`FuguPotions`**: サーバー独自の極端ポーション 13 種（`amplify`, `low_gravity`, `high_gravity`, `shrink`, `grow`, `dealt_up`, `taken_up`, `food_double`, `food_half`, `poop_smell`, `poop_slip`, `fov_wide`, `fov_narrow`）。FOV 系は Companion と連動。

---

### 2.5 音楽・サウンド・画像共有・Discord 連携（4 システム）

#### `FuguJukebox`（＋`FuguCompanion`＋`FuguMediaGateway`）— 音楽ジュークボックス（B-131）
- **概要**: URL（YouTube 等）から高音質 48kHz ステレオ Ogg Opus を取り込み、設置または背負って再生できる本格ジュークボックス。Cloudflare 経由の高速 Range ストリーミング、公式カバーアート自動検索＆3D 回転表示、10 バンドパラメトリック EQ（8 プリセット＋Copy-on-Write＋他人専用 EQ＋再生者 EQ バイパス）、サーバー解析 16 バンドリアルタイムビジュアライザー、20Hz モブヘドバン、バニラレコード割り込み EQ、TAB 聴取表示、他人の曲 1 クリック取得に対応。
- **基本操作（Companion 導入時）**:
  - 設置ジュークボックスに **`Ctrl+Shift+右クリック`** → Notion ホワイト 4 タブ設定画面を開く（MOD 未導入時はフォールバックチェスト GUI）
  - 設置ジュークボックスに **`Ctrl+Shift+左クリック`** → 背負う／降ろす（ホットバー満杯時は「ホットバーを開けてください」）
  - Minecraft の **サウンド設定画面** に「自分のジュークボックス」「他人のジュークボックス」の 2 本スライダーが追加され、全 UI・コマンド・キーと双方向同期。
- **コマンド**: `/jukebox`（別名 `/jb`）
  - `/jb ui` — 設定画面を開く
  - `/jb add <URL>` — 曲・プレイリストを取り込む
  - `/jb play|stop|pause|resume|next|prev` — 再生操作
  - `/jb album ...` — アルバム作成・曲追加/削除・改名
  - `/jb eq ...` / `/jb volume <own|others> <0-100>` — EQ・音量設定
  - `/jb backpack` / `/jb headbang` / `/jb cover` / `/jb grab [player]` / `/jb status`

#### `FuguSoundboard` — 角笛サウンドボード
- **概要**: ヤギの角笛にバニラ 24 音＋Discord ギルドから取り込んだカスタム音を割り当てて周囲約 32 ブロックへ再生（聞く側が自分/他人音量を個別設定可能）。
- **コマンド**:
  - ヤギの角笛を持って `/soundboard` — 音選択 GUI（45 音/ページ）を開く
  - `/soundboard volume [self|others] <0-100>` — 自分用／他人用の音量設定

#### `FuguMediaBridge` — ゲーム内画像共有（PNG / JPEG / WebP / 動く GIF）
- **概要**: クリップボードやローカルファイルから画像を送り、チャットにサムネイル表示＆クリックで拡大プレビュー（Discord へも自動投稿、2MB 超 PNG/JPEG は自動圧縮）。
- **操作**:
  - **`U` キー**: クリップボードの画像を即アップロード
  - **`J` キー**: ゲーム内ファイル選択画面（ピクチャ／ダウンロード／デスクトップ／スクショ切替、ドラッグ＆ドロップ対応）
  - チャットの `[画像] … クリックで見る` またはサムネイルをクリックして閲覧（Esc で閉じる）
- **コマンド**: `/media status|info|forget|show`

#### `FuguDiscordHub` — Discord 連携＆不在チャットまとめ
- **概要**: Discord アカウント連携ゲート、双方向テキストチャット、受信通知音、不在中の公開チャット AI 要約。
- **コマンド**:
  - `/chatsound` — チャット受信通知音の ON/OFF
  - `/matome` — 不在中の公開チャットを短く要約

---

### 2.6 生活・便利機能（2 システム）

#### `FuguPlayerUx` — 移動・ペット・死亡保護・所持金ランキング
- `/rtp` — オーバーワールドの安全な場所へランダムテレポート
- `/mirror` — 魔法の鏡（ホーム帰還。レイド参加中は戦利品持ち出し防止のためブロック）
- `/pet` — ペット装備＆持ち運び
- `/deathcoords`（`/deaths`, `/deathloc`） — 直近 5 件の死亡座標を表示（クリックでコピー）
- `/deathkeep` — 死亡時に落とした所持品をコイン払いで選択買い戻し（選択ロック・クラッシュ保護付き）
- `/baltop`（`/okanemochi`） — ふぐコイン所持金トップ 10 表示

#### `FuguBags` — レアリティバッグ（仮想スタック）
- **概要**: 複数レアリティのバックパック（仮想スタック対応・自動収納）。他人の保護ドロップやレイド戦利品の不正吸い取りはブロック。
- **コマンド**: `/bag`（別名: `/backpack`, `/bp`）— 手持ちバッグを開く

---

## 3. Fabric クライアント MOD（`FuguCompanion`）操作＆設定リファレンス

配布物: `client-mods/FuguCompanion.jar`（導入先: `%APPDATA%\.minecraft\mods\FuguCompanion.jar`、Fabric API 26.2 が必要）

### 3.1 キーバインド一覧（全 11 種）

| 機能 | カテゴリ | 既定キー |
|---|---|---|
| 画像アップロード（クリップボード） | その他 | **`U`** |
| 画像をファイルから送る | その他 | **`J`** |
| 職スキルスロット 1（`/js1`） | その他 | **`R`** |
| 職スキルスロット 2（`/js2`） | その他 | **`G`** |
| FOV 演出の切替 | その他 | 未割当 |
| 動きを減らすの切替 | その他 | 未割当 |
| ジュークボックス 再生 / 一時停止 | ジュークボックス | 未割当 |
| ジュークボックス 次の曲 | ジュークボックス | 未割当 |
| ジュークボックス 前の曲 | ジュークボックス | 未割当 |
| ジュークボックス 音量アップ | ジュークボックス | 未割当 |
| ジュークボックス 音量ダウン | ジュークボックス | 未割当 |

### 3.2 クライアント設定ファイル

- `config/fugu-companion/media.properties` — ローカル短絡 `gateway=`、サムネ表示 `inlineThumbnails` / `inlineThumbWidthPx`（既定 200）/ `inlineThumbHeightPx`（既定 72）、画像フォルダ `imageFolders`
- `config/fugu-companion/fov.properties` — FOV 演出 ON/OFF・動きを減らす設定

---

## 4. 管理者・運用者向けコマンド＆手順

### 4.1 主要管理者コマンド（`op` / 管理者権限）

| 分野 | コマンド | 用途 |
|---|---|---|
| **通貨・難易度** | `/fugu <reward|hold|capture|release|status|vault>` / `/difficulty setday <n>` | 経済診断・手動付与・稼働日数操作 |
| **AI 経済・保有量** | `/fuguai <status|export|pull|list|show|prices|approve>` / `/fuguholdings <scan|status>` | AI 価格提案の取得・承認、ワールド保有量集計 |
| **価格・店・村人** | `/fuguprice reset-to-table [--all|<item>]` / `/fuguvillager <spawn|remove|restock|reload|models|repadd|represet>` | 価格表リセット、固有トレーダー設置・在庫補充・モデル確認 |
| **Jobs・ミニオン** | `/fugujobs grant [player] <coins>` / `/minionsell run` | 検証用 Jobs 付与・ミニオン即時売却 |
| **カジノ・ガチャ** | `/gacha ticket|pity` / `/slot place|remove|luck` | チケ付与・天井調整・スロット筐体設置 |
| **レイド・ハント・戦闘** | `/raid <rebuild|end|test|metrics> [seed]` / `/hunt <arena here|stop>` / `/elite` / `/progress grant|set` | レイド再生成・性能指標、ハント会場設定・停止、精英テスト |
| **アイテム・モブ検証** | `/bag give <player> <rarity>` / `/fuguenchant give <mat> <ench> <lv>` / `/fugupotion give <player> <種別> [数]` / `/rgbmob [type] [数]` | バッグ・異常エンチャント・極端ポーション・RGB モブ付与/湧き |
| **音楽・音・Discord** | `/jb <reload|admin>` / `/soundboard <reload|importdiscord>` / `/fugudiscord <status|adopt|presence|catchup|summary>` | Jukebox/Soundboard リロード・Discord 音一括取込・Discord 診断 |

### 4.2 ビルド・ステージング・検証スクリプト（`distribution/scripts/`）

| スクリプト | 役割 |
|---|---|
| `stage-prod-26.2.ps1` | 全成果物ビルド→`artifacts.lock.json` 検証→ローカル preflight→対象サーバーへ JAR・設定・`desired-state.json`（canonical `deploymentId`＋`controlEpoch` 単調昇格）を安全配備。稼働中サーバーへの上書きは自動停止ガードで拒否。 |
| `compute-deployment-id.ps1` | `distribution/manifests/platform-s0-s3.json` からサーバー BOM の canonical SHA-256（64 桁 hex `deploymentId`）を算出。 |
| `controller-set-desired.ps1` | `controller/desired-state.json` の状態切替（`ACTIVE` / `DRAINING` / `MAINTENANCE` 等）。 |
| `live-test.ps1` | 検証サーバー `26.2` 専用（本番パスは強制拒否）の自動ライブ検証＋WebGL スクショ撮影。終了時に `server.properties`/`ops.json` をバイト一致復元し一時 Via JAR を撤去。 |
| `build-client-installer.ps1` | プレイヤー向けクライアント導入パッケージ生成。 |
| `security-smoke.ps1` | MediaGateway・認証面・権限境界のセキュリティスモーク。 |

### 4.3 運用の絶対ルール

- **検証サーバー**: `C:\Users\12100f\Desktop\26.2`（自由検証用）
- **本番サーバー**: `C:\Users\12100f\Desktop\26.2 - コピー`（**明示的な本番配備承認なしに触らない**）
- **秘密ファイル**: `*.secret`, `secrets/`, `ai-worker/`, `discord-webhook.url`, `kimi-api-key.txt` 等はリポジトリへ絶対コミットしない。
- **リソースパック**: `distribution/resourcepack/FuguGachaTickets.zip` は生成物につきコミット除外。
