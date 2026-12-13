# B-233 技術設計メモ: Fugu Block Studio（AI カスタムブロック生成スタジオ）

- **作成日**: 2026-12-13（改訂: 2026-12-13 最終監査官レビュー全指摘＆ユーザー承認記録反映）
- **基準コミット**: `main e6e25c132decab484823b5766e5e73f75ff33887`
- **作業ブランチ / Worktree**: `feat/b233a-blockgen-worker-and-spi` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b233a-blockgen-worker-and-spi`
- **参照正本**:
  - 最終監査官レビュー（Wave 1）: `C:\Users\12100f\Desktop\監査\B-233a-BLOCKGEN-WORKER-AND-SPI.md`
  - 最終監査官レビュー（親計画）: `C:\Users\12100f\Desktop\監査\B-233-AI-CUSTOM-BLOCK-STUDIO.md`
  - マスター計画書: [B-233-AI-CUSTOM-BLOCK-STUDIO.md](../batches/B-233-AI-CUSTOM-BLOCK-STUDIO.md)
  - Wave 1 実行計画書: [B-233a-BLOCKGEN-WORKER-AND-SPI.md](../batches/B-233a-BLOCKGEN-WORKER-AND-SPI.md)
  - 導線契約: `C:\Users\12100f\Desktop\監査\B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md` / `B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md`

---

## 1. 現行リポジトリ一次調査結果（実コード・バイナリ照合済み事実）

| 調査対象 | 実コード／バイナリ確認結果 | 設計への反映 |
|---|---|---|
| `fugu-contracts` (`Money`, `CurrencyId`, `MoneyParser`, `MoneyFormatter`) | 通貨は `Money(CurrencyId, long amountMinor)` で表現。配布設定の通貨は `CurrencyId("fugu_coin")`、**`currency-scale: 2`（`1 C = 100 minor`）**。 | 全価格定数を `fugu_coin` minor 単位で定義し、大単位／小単位変換・上限・負数・オーバーフローを `fugu-contracts` 共有テストで検証する。 |
| 既存経済モジュールの税率 (`fugu-sign-shop`, `fugu-auction` 各 `config.yml`) | **看板店 `2%`・競りモード `2%`・Auction House 既定 `5%`・対面 `/trade` `0%`**（本番値は未参照）。 | 公開カタログ販売税率（確定値 `0%`）と既存売買経路の税率を完全分離し、既存経路の税率は一切変更しない。 |
| `fugu-core-api` (`build.gradle.kts`) | `api(project(":fugu-contracts"))` のみの Pure Java（Bukkit/Paper 非依存）。 | 全者共有の型・ワイヤ・物理カタログ・予算定数は **`fugu-contracts`** へ配置。`fugu-core-api` はゲーム側 SPI（`CustomBlockService`）と参照モデルのみに留め、Gateway/Worker/Companion への逆流を防ぐ。 |
| `fugu-media-gateway` (`build.gradle.kts`, `MediaGatewayMain.java`, `JukeboxReadToken.java`, `JukeboxMediaHandler.java`) | `implementation(project(":fugu-contracts"))` のみの外部 HTTP サーバー（既定 `127.0.0.1:8787`）、`tasks.jar` が依存同梱 Fat JAR（`FuguMediaGateway-0.1.0-S9.jar`）を生成。`JukeboxMediaHandler` に `SecureDirectoryStream` / `NOFOLLOW_LINKS` / `NOSHARE_DELETE` / `isOther()` 拒否 / `fileKey()` 照合実装あり。`B-222` 台帳上の既存欠陥 `G4-M23-01..05`（是正バッチ `B-232`）が存在。 | ブロック画像機能は新規クラス群で分離実装し `B-232` 既存欠陥を完了扱いにしない。同じ `NOFOLLOW_LINKS` / `SecureDirectoryStream` 級防御＋原子的メタ確定＋先認可＋ループバック限定を採用。 |
| ローカル AI 互換橋 `http://127.0.0.1:28895/v1` | `GET /v1/models` で `gemini-4-hydrogen-high` 等の存在を確認。実態はローカルの `agy harness bus`（`pythonw`）であり、下流で運用者許可済みクラウドモデルへ中継する構成（完全オフライン推論ではない）。 | Worker の接続先は `http://127.0.0.1:28895/v1/chat/completions` のみ固定（リダイレクト・URL 変更禁止）。秘密・Bearer・個人識別子は非送信、造形プロンプトのみ中継でユーザー合意済み。Wave 1 はユーザー指示によりモック契約試験のみ実施（実推論は別承認待ち）。 |
| `AxMinions-1.0.20-all.jar` (`javap -p -c` 事前所見) | 実装ミニオンは 8 種（自動設置ミニオン不在）、`MinerMinionType` は `BlockBreakEvent` を発火せず `Block.getDrops`→`IslandIntegration.handleBlockBreak`→`setType(AIR)` を呼ぶ所見。**事前解析は実機保証ではない**。 | Wave 1 `PoC-3` で加入版・API・採掘/設置の介入可否を個別検証。公式拡張点で副作用前に制御できる証拠がなければ併用無効化。誤売却防止（`MinionStackRules`）のみ別合否として先行可。 |
| `fugu-companion-fabric` / `fugu-companion-client` | `CustomPacketPayload` + `StreamCodec` で `FriendlyByteBuf` 読み書き。既存 `HubProtocolClient` `MAX_S2C_BYTES=65536` / `MAX_C2S_BYTES=4096`、`AuctionProtocolCodec` 5B ヘッダ（4B magic + 1B version）＋UTF-8 JSON。`FBS1`/`FBA1`/`FBM1`/`FBC1`/`FBD1` の既存衝突 0 件。 | `fugu-contracts` に 5 チャネル共通仕様・共有コーデック・適合フィクスチャを実装し、ヘッダ込み実バイト長上限（S2C `65,536 B`, C2S `8,192 B`, Delta `4,096 B`）と件数上限を独立検証する。 |

---

## 2. ユーザー承認記録台帳（確定仕様・未承認との区別）

### 2.1 承認済み仕様一覧（承認記録紐付け済み）

| ID | カテゴリ | 項目 | 確定仕様（コード表現） | 承認記録 |
|---|---|---|---|---|
| **APR-01** | 通貨・生成 | 通貨 ID / スケール | `CurrencyId("fugu_coin")`, `scale = 2`（`1 C = 100 minor`） | 2026-12-13 10:39 JST 本会話ユーザー確定 |
| **APR-02** | ドラフト | 無料生成・レート・保持 | 無料（`0 minor`）、レート `6 秒/回`（`6_000 ms`）、プレイヤー同時保持上限 **`3 件`**（同時推論枠とは別）、絶対保持期限 `24 時間`（`86_400 秒`） | 2026-12-13 本会話ユーザー確定 |
| **APR-03** | 本登録 | 初回 16 個込み 100% SINK | `16×16` = `1,500 C` (`150_000 minor`) / `32×32` = `2,500 C` (`250_000 minor`) / `64×64` またはギミック付き = `3,500 C` (`350_000 minor`、条件重複時も上限 `350_000 minor` 固定)。初期はふぐコイン専用 | 2026-12-13 本会話ユーザー確定 |
| **APR-04** | 量産 | 登録後の量産（64 個） | `100 C` (`10_000 minor`, 100% SINK) または対応バニラ基材 `64 個` | 2026-12-13 本会話ユーザー確定 |
| **APR-05** | 公開・税率 | 公開カタログ販売と既存経路 | 初期は作成者専用（非公開）。公開 ON 時は作成者価格設定（既定 `200 C` = `20_000 minor`、無料 `0 minor` 可、上限 `10_000_000_000 minor`）、**公開カタログ販売税率 `0%`（非課税）**。**既存経路（看板店 `2%`・競り `2%`・Auction House 既定 `5%`・対面 `/trade` `0%`）は一切変更しない** | 2026-12-13 10:39 JST 本会話ユーザー確定 |
| **APR-06** | 物理・保護 | 物理優先・非公開化・削除・AxMinions | ①必須物理属性を優先し候補内で上面代表色との CIELAB $\Delta E_{76}$ 最小 `MapColor` を近似採用（候補なしは `UNSUPPORTED`、物理緩和禁止）。②非公開化は既存出品取消＋新規/二次流通停止、既所持・既設置は維持保護。③Tombstone 削除は新規設置/実行/流通停止、正本と物理ホストが一致する既設置箇所のみ `STONE` 置換。④AxMinions は PoC 不可なら誤売却防止のみ先行可、採掘・設置代替仕様は別確認 | 2026-12-13 本会話ユーザー確定 |
| **APR-07** | AI 橋運用 | 接続先・下流中継・PoC 範囲 | Worker 接続先は `http://127.0.0.1:28895/v1/chat/completions` のみ（既定モデル `gemini-4-hydrogen-high`）。下流のローカル `agy` 互換橋は運用者許可モデルへ**ブロック造形プロンプトのみ中継**（秘密・Bearer・個人識別子は絶対非送信）で合意。**Wave 1 PoC はモック契約試験のみ実施（実推論は別承認待ち）** | 2026-12-13 10:39 JST 本会話ユーザー確定 |
| **APR-08** | 描画互換 | 対象環境 | Vanilla / Fabric 26.2 標準環境を一次対象。Sodium / Iris は実機検証した特定版のみ互換扱い | 2026-12-13 本会話ユーザー確定 |

### 2.2 有限予算台帳＆障害時挙動（すべて承認済み・Wave 1 ロック）

各予算は独立した上限制約であり、他項目の代用としない。

| 領域 | 予算項目 | 確定上限 | 超過・障害時の挙動 | 適用 Wave |
|---|---|---:|---|---| 
| **ワールド配置** | 1 チャンク最大カスタムブロック数 | `512` 個 | 設置・ピストン押込を拒否（既存配置保護） | Wave 1 契約 / Wave 2 強制 |
| **BlockScript** | 1 スクリプト最大ノード数 | `32` ノード | 静的検証で Fail-Closed 拒否 | Wave 1 検証 / Wave 2 強制 |
| **BlockScript** | 1 トリガー最大実行ステップ | `256` ステップ | 静的費用見積超過拒否＋実行時打ち切り | Wave 1 検証 / Wave 2 強制 |
| **BlockScript** | 最大連鎖深度 | `3` 段 | 静的検証＋実行時連鎖カウンタ打ち切り | Wave 1 検証 / Wave 2 強制 |
| **BlockScript** | 最短周期実行間隔 | `10` tick (0.5 秒) | `10` 未満は静的検証拒否 | Wave 1 検証 / Wave 2 強制 |
| **BlockScript** | 周期スクリプト同時アクティブ数 | `16` 個 / チャンク | 上限到達時は追加起動拒否（既存停止しない） | Wave 1 契約 / Wave 2 強制 |
| **BlockScript** | 全ワールド合計トリガー上限 | **`64` トリガー / tick** | 超過分は当 tick スキップ（ワールド停止しない） | Wave 1 契約 / Wave 2 強制 |
| **画像** | 6 面ストリップ PNG 最大サイズ | **`65,536` B (64 KiB)** | **自動縮小・画素改変禁止**。明示エラー `PNG_SIZE_LIMIT_EXCEEDED` を返却し旧版を保持 | Wave 1 強制 |
| **Worker 実行** | 推論同時並列数 | `2` 並列 | 待機キューへ積む。満杯時は `429`/`503` 即拒否 | Wave 1 実装 |
| **Worker 実行** | ラスタライズ同時実行数 | `8` 並列 | 有界キュー待機・超過時 `503` | Wave 1 実装 |
| **Worker 実行** | 受付待機キュー上限 | `32` 件 | 超過時は `429 WORKER_BUSY` で即拒否 | Wave 1 実装 |
| **Worker 実行** | 1 プレイヤー同時稼働リクエスト | `1` 件（保持 3 件とは別） | 稼働中重複時は `429 PLAYER_IN_FLIGHT`（同一 `requestId` は冪等追跡） | Wave 1 実装 |
| **Worker HTTP** | リクエスト HTTP ボディ上限 | `524,288` B (512 KiB) | 超過時は `413 BODY_TOO_LARGE` 即切断 | Wave 1 実装 |
| **Worker 期限** | AI 推論タイムアウト / 全体期限 | `60 s` / `75 s` | 枠を必ず 1 回だけ解放し `504 TIMEOUT`、遅着応答は破棄 | Wave 1 実装 |
| **Worker 冪等** | 応答・冪等追跡キャッシュ | `128` 件 / `300 s` (5 分) | LRU 退避・期限失効（旧応答の誤適用なし） | Wave 1 実装 |
| **Gateway メモリ** | ブロック PNG メモリ LRU 上限 | **`16 MiB`** (`16,777,216` B) | キャッシュ外はディスク直接読取。LRU 退避のみで要求は落とさない | Wave 1 実装 |
| **Gateway 保存** | `world` ディスク総量上限 | **`1 GiB`** (`1,073,741,824` B) | 超過 PUT は `507 STORAGE_QUOTA_EXCEEDED`（既存データ無変更） | Wave 1 実装 |
| **Gateway 保存** | `draft` ディスク総量上限 | **`256 MiB`** (`268,435,456` B) | 超過 PUT は `507 DRAFT_QUOTA_EXCEEDED`（既存データ無変更） | Wave 1 実装 |
| **Gateway 保存** | 1 ドラフト最大リビジョン数 | `32` リビジョン | 超過 PUT は `429 DRAFT_REVISION_LIMIT` | Wave 1 実装 |
| **Gateway 保存** | 一時ファイル同時上限 | `64` ファイル | 超過時は `503 TEMP_FILE_LIMIT`、中断孤児はスイープ回収 | Wave 1 実装 |
| **Gateway 掃除** | 期限切れ・孤児スイープ | `60 s` 毎 / 最大 `512` 件/回 | 削除・スイープを直列ロックで排他し競合破損を防ぐ | Wave 1 実装 |
| **Gateway 読取** | 同時読取上限 | 全体 `64` / 1 プレイヤー `8` | 超過時は `429 READ_CONCURRENCY_LIMIT`（必ず解放） | Wave 1 実装 |
| **Companion** | クライアント GPU テクスチャキャッシュ | `64 MiB` LRU | ワールド離脱・切断・削除時に全解放 | Wave 3 実装 |

### 2.3 未承認・後続確認項目（Wave 1 では有効化しない）
- ローカル `127.0.0.1:28895/v1` への実推論実行（Wave 1 はモックのみ。実推論 PoC は別途ユーザー承認取得後に実施）。
- MediaGateway のブロック画像ルートの外部公開（承認済み HTTPS・対象ルート・責任者が決まるまでループバック `127.0.0.1` 検証のみ）。
- AxMinions 採掘・設置の代替仕様（PoC-3 で不可と確定した場合、Wave 4 前にユーザー確認）。
- 本番サーバー配備・`pins.json` 更新・管理者権限（UAC）を伴う常駐登録。

---

## 3. モジュール責務分離（A1 / A2 / A3 厳格設計）

```text
[fugu-contracts] (Pure Java 共有契約: 全モジュールが参照可・逆流ゼロ)
  |-- dev.fugu.contracts.blocks.CustomBlockContract (PDC キー・予算・通貨 minor・コード表)
  |-- dev.fugu.contracts.blocks.BlockFace6 / BlockResolution / BlockRenderLayer / 物理 Enum 群
  |-- dev.fugu.contracts.blocks.BlockArchetypeCatalog (版付き・必須物理優先・CIELAB ΔE76・非対応区分)
  |-- dev.fugu.contracts.blocks.BlockWireProtocol (FBS1/FBA1/FBM1/FBC1/FBD1 共有コーデック＆上限検査)
  |-- dev.fugu.contracts.blocks.BlockTextureAst / BlockScriptAst / Worker DTO 群
  v
[fugu-core-api] (Pure Java ゲーム側 SPI: Paper プラグインのみ参照・Worker/Gateway/Companion 非依存)
  |-- dev.fugu.api.blocks.CustomBlockService (不変スナップショット同期照会・Fail-Closed)
  |-- BlockLookupResult<T> / LookupStatus (FOUND / NOT_FOUND / UNLOADED / UNKNOWN / DELETED_TOMBSTONE)
  |-- PublicCatalogBlockView (非公開品の名前・ハッシュを構造的に除外)
  |-- CustomBlockSummary (探索・管理用) / PlacedBlockSnapshot / TransferQuery / TransferEligibility

[fugu-blockgen-worker] (依存: fugu-contracts のみ・Paper/通貨/DB/ワールド権限ゼロ・127.0.0.1:8789)
[fugu-media-gateway]   (依存: fugu-contracts のみ・127.0.0.1:8787・ループバック限定・B-232 既存コード非改変)
```

### 3.1 Lane A1: `fugu-contracts` & `fugu-core-api`
1. **型配置と逆流禁止**:
   - `fugu-contracts` のみ `fugu-blockgen-worker`・`fugu-media-gateway`・`fugu-companion-client` から依存可能とする。`fugu-core-api` は Paper プラグイン専用の SPI 契約に留める。
2. **`CustomBlockContract`（`fugu-contracts`）**:
   - PDC キー名定数（実 Bukkit `NamespacedKey` 生成は Wave 2 所有）: `fugu_blocks:block_def_id`, `fugu_blocks:block_rev`, `fugu_blocks:creator_uuid`, `fugu_blocks:chunk_palette_v1`, `fugu_blocks:chunk_gen`。
   - 通貨定数: `CURRENCY_ID = new CurrencyId("fugu_coin")`, `CURRENCY_SCALE = 2`, `MINOR_PER_COIN = 100L`。本登録 `150_000L / 250_000L / 350_000L`（上限 `350_000L`）、量産 `10_000L`、公開既定 `20_000L`、公開価格上限 `10_000_000_000L`、公開カタログ税率 `0`（`0 bps`）。
   - 大単位／小単位変換ヘルパー（`coinsToMinorExact`, `registrationFeeMinor(BlockResolution, boolean hasScript)`, `validatePublicStackPriceMinor(long)`）を提供し、負数・上限超過・オーバーフローを共有テストで検証する。
   - 全予算定数および統一エラーコード表（`CustomBlockErrorCode`）を単一正本化する。
3. **`CustomBlockService` SPI（`fugu-core-api`）**:
   - **同期スナップショット原則**: すべての照会メソッドは既ロード済み不変スナップショットのみを参照し、DB・HTTP・チャンク/ワールドロードを一切待機しない。
   - **状態分離（`BlockLookupResult<T>` / `LookupStatus`）**: `FOUND`、`NOT_FOUND`（バニラ/非登録）、`UNLOADED`、`UNKNOWN`、`DELETED_TOMBSTONE` を厳密分離。識別済みカスタム品が `UNLOADED` / `UNKNOWN` / `DELETED_TOMBSTONE` の場合は Fail-Closed で売却・取引・採掘を拒否する。
   - **投影分離**: 公開カタログ用 `PublicCatalogBlockView` は `visibility == PUBLIC && lifecycleState == ACTIVE` の項目のみ生成可能とし、非公開品の名前・ハッシュを型レベルで排除する（管理/本人用 `CustomBlockSummary` と共用しない）。
   - **流通照会契約（`TransferQuery` → `TransferEligibility`）**: 引数に `blockDefId`, `expectedRevision`, `actorUuid`, `counterpartyUuid`（受取側/相手）, `orderId`, `TransferAction` を明示。返却する `TransferEligibility` は**事前照会（advisory）であり確定許可ではない**。Wave 2/4 の不可逆点（出品確定・落札・受渡し・受領）で必ず両当事者・注文 ID・版・公開/削除状態を再照合し、非公開化と決済の先後関係（`PRE_SETTLEMENT_CANCEL_OR_REFUND` vs `POST_SETTLEMENT_DELIVER_TO_BUYER`）を区別して「消費後の単純拒否」を回復扱いにしない。
4. **ワイヤプロトコル（`BlockWireProtocol` in `fugu-contracts`）**:
   - 5 チャネル共通フレーム: **5 B ヘッダ（4 B big-endian ASCII magic + 1 B version=`1`）＋厳格 UTF-8 JSON**（画像バイナリ・Base64 搭載禁止）。
   - 輸送上限（ヘッダ込み実バイト長・MC 26.2 Play S2C 1 MiB / C2S 32 KiB 制限内、件数上限とバイト上限を独立検査）:
     - `fugu:block_studio_s2c` (`FBS1`, S2C, `MAX = 65_536 B`): ドラフトメタ＋ハッシュ＋短命認可参照、ページ化カタログ（最大 `24` 件/ページ・文字列長上限強制により最大状態でも `65,536 B` 以内を単体テストで証明）、処理状態、残高、通知。
     - `fugu:block_studio_c2s` (`FBA1`, C2S, `MAX = 8_192 B`): 操作種別、`requestId`, `draftId`, `baseRev`, `face`, 矩形 `(x0,y0,x1,y1)`, `prompt`（最大 240 文字）, `orderId`, `termsFingerprint`, ページ番号。
     - `fugu:block_meta_s2c` (`FBM1`, S2C, `MAX = 65_536 B`): 定義差分（最大 `64` 件/パケット、`world` ハッシュ＋短命認可参照、失効/更新時刻）。
     - `fugu:block_chunk_s2c` (`FBC1`, S2C, `MAX = 65_536 B`): チャンク初期/再同期（`worldKey`, `chunkX`, `chunkZ`, `chunkGen`, `seq`, `fullReset`, パレット最大 `512`、配置最大 `512` 個）。
     - `fugu:block_delta_s2c` (`FBD1`, S2C, `MAX = 4_096 B`): 差分更新（`worldKey`, `chunkX`, `chunkZ`, `chunkGen`, `seq`, 最大 `32` 変更）。欠損 `seq` や旧 `chunkGen` 受信時はクライアントが再同期要求または破棄する規約を固定。
5. **物理カタログ（`BlockArchetypeCatalog` in `fugu-contracts`）**:
   - `CATALOG_VERSION = 1`。必須物理条件（`renderLayer`, `lightLevel`, `redstoneConductive`, `pistonPolicy`, `toolKind`, `hardnessTier`, `blastTier`）を満たす候補のみへ厳密絞り込み（任意緩和禁止）。
   - 候補ゼロの場合は `MatchStatus.UNSUPPORTED` を返し、`MatchStatus.MATCHED_APPROXIMATE`（色近似採用）と明確区別する。
   - 候補内では上面代表色 sRGB → CIELAB（D65）へ変換し $\Delta E_{76}$ 最小を選定。完全同差時は `(deltaE76, priorityOrder, materialKey)` の決定論 tie-break を適用。
   - 純 Java テーブルだけでは Paper 26.2 実挙動を証明せず、隔離 PoC（`PoC-2`）で実 `Material` プロパティを別検証する。

### 3.2 Lane A2: `fugu-blockgen-worker`（新設・外部プロセス）
1. **プロセス境界・OS ファイル隔離・ライフサイクル**:
   - 既定バインド `127.0.0.1:8789`（非 loopback バインド拒否）。起動時に `--secret`（`--production` 時 dev 秘密拒否）、`--ai-base-url`（`http://127.0.0.1:28895/v1` または loopback テスト用モック URI のみ許可、リダイレクト完全禁止・入力由来 URL/Host 変更禁止・`Host` ヘッダ検証）、`--work-dir` を必須検証。
   - **専用作業領域の隔離検証**: `--work-dir` は正規化＋非 symlink・非 reparse point（`NOFOLLOW_LINKS` / `isOther()` 拒否）かつ既存 Paper サーバー/リポジトリ保護領域と分離された専用ディレクトリであることを起動時検査し、条件を満たさない場合は起動拒否（安全無効化）。OS 権限昇格は行わない（別承認事項）。
   - **ライフサイクル＆成果物**: `/healthz`（プロセス生存）と `/readyz`（設定検証完了・シャットダウン未開始・待機キュー余裕あり）を提供し、JVM シャットダウンフックで受付停止→進行中リクエストの有界待機→枠解放を行う。Gradle `tasks.jar` で `Main-Class: dev.fugu.blockgen.worker.BlockGenWorkerMain` およびランタイム依存（`fugu-contracts` 等）を同梱した実行可能 Fat JAR（`FuguBlockGenWorker-0.1.0-S9.jar`）を生成し、`ZipFile` で必須クラス同梱を検証する。
   - **非ログ規律**: 共有秘密、`Authorization` / `Bearer`、プレイヤー入力プロンプト本文、画像バイナリを stdout / stderr / 例外メッセージへ一切出力しない。
2. **有界実行・枠の一回解放・冪等追跡**:
   - 呼出エンドポイント（`X-Fugu-Blockgen-Secret` 必須、ボディ上限 `512 KiB`）:
     - `POST /v1/blockgen/generate`（初回生成）
     - `POST /v1/blockgen/edit-region`（矩形部分編集：`requestId`, `draftId`, `draftRev`, `baseSha256`, `basePngBase64`, `face`, `x0,y0,x1,y1`, `resolution`, `prompt`, `deadlineEpochMs`）
     - `POST /v1/blockgen/cancel`（`requestId` 取消）
     - `POST /v1/blockgen/validate-script`（`BlockScript v1` 静的検証）
   - 推論同時 `2`・ラスタ同時 `8`・待機キュー `32`・1 プレイヤー同時稼働 `1`（個人識別子は不可逆な不透明キー/スロット ID のみ使用、AI 下流へ絶対送信しない）・応答冪等キャッシュ `128 件 / 5 分`。
   - `AtomicBoolean released` で各セマフォ/プレイヤー枠を**停止・切断・タイムアウト・取消・例外のいかなる経路でも必ず 1 回だけ解放**し、期限切れ・取消済みの遅着応答は破棄して結果に適用しない。同一 `requestId` は二重受付せず進行中/キャッシュ結果を追跡返却。
3. **`BlockTextureAst v1` 決定論ラスタライザ＆厳密マスク合成**:
   - 6 面順固定（`UP=0, DOWN=1, NORTH=2, SOUTH=3, EAST=4, WEST=5`）、解像度 `16/32/64`。
   - 有限命令セット（`FILL`, `RECT`, `LINE`, `CHECKER`, `NOISE`（決定論 PRNG シード必須）, `BORDER`, `GRADIENT`, `PIXEL`, `COPY_FACE`）。`COPY_FACE` の依存グラフをトポロジカル検証し**自己参照・循環参照を必ず拒否**。
   - 固定 sRGB（`BufferedImage.TYPE_INT_ARGB`）・Nearest-Neighbor 単純リサイズ（重い減色/FFT なし）。指示文デリミタを安全根拠にせず、厳格 JSON スキーマ＆ホワイトリストパースのみを安全境界とする。
   - **厳密マスク合成＆0 bit 検証**: 入力ベース PNG の `SHA-256 == baseSha256` と寸法（`6W×W`）を検証後、対象 `face` の `[x0..x1] × [y0..y1]` 範囲のみ差し替え、PNG エンコード後に**再デコード**して、マスク外および他 5 面の全画素を**透明画素（`alpha == 0` の RGB ビット含む）まで 32-bit ARGB 完全一致（0 bit 差）**で自己検証する。
   - **64 KiB PNG 上限**: 可逆 PNG（最高圧縮レベル）が `65,536 B` を超えた場合、**自動縮小や画素改変を一切行わず**明示エラー `PNG_SIZE_LIMIT_EXCEEDED` を返却して旧版を保持させる。
4. **`BlockScript v1` 静的検証器 (`BlockScriptValidator`)**:
   - 許可トリガー・条件・アクションと引数境界・静的費用モデルを `fugu-contracts` 定義と共通化。最大 `32` ノード、推定ステップ `<= 256`、連鎖深度 `<= 3`、周期 `>= 10 tick`、禁止操作（コマンド/URL/ファイル/反射/通貨/アイテム/ループ/再帰/未知キー）をすべて Fail-Closed 拒否。静的合格を実行時安全性証明とせず、全ワールド `64 トリガー/tick`・再入場・保護領域・取消の強制を Wave 2 実行系へ引き渡す。

### 3.3 Lane A3: `fugu-media-gateway`（既存 Gateway への安全分離追加）
1. **既存コード・`B-232` との非干渉**:
   - 既存 `AssetStore`・`JukeboxMediaHandler`・`EmojiProxyService`・`DiscordWebhookPoster` は一切改変しない（`B-232` の既存欠陥 `G4-M23-01..05` は本 Wave の完了実績に含めない）。
   - 新規クラス群（`BlockTextureReadToken`, `BlockTextureStore`, `BlockTextureHandler`）を追加し、`MediaGatewayMain` へ最小限の `--blocks-root` 設定・`/v1/blocks/textures/` コンテキスト配線・シャットダウン/スイープ配線のみ行う。
2. **保存領域・原子的確定・再送非延長・掃除直列化**:
   - 保存先（`--blocks-root`、未指定時は `assetRoot.resolve("blocks")`）：
     - `world/<sha256>.png`（不変）
     - `draft/<draftId>/meta.properties`（`ownerUuid`, `createdEpochSec`, `expiresEpochSec`）＋`draft/<draftId>/<sha256>.png`
     - `tmp/`（一時書込領域・上限 `64` ファイル）
   - **PNG 有界検証（爆弾対策）**: バイト長 `<= 65,536 B` 確認 → PNG シグネチャ＋IHDR 先行パースで `width == 6 * height` かつ `height ∈ {16, 32, 64}` をデコード前に確認 → `ImageIO` 実デコードで寸法＆破損なし確認 → 内容 `SHA-256 == pathSha256` 確認。
   - **原子的確定＆再送/改版ルール**: 一時ファイルへ書き出して `ATOMIC_MOVE`（不可時は安全移動）で確定。ドラフト `PUT` 時はドラフト単位＋全体掃除ロックで直列化し、**既存 `draftId` が存在する場合、所有者不一致は `403 FORBIDDEN` で拒否し、既存 `expiresEpochSec` は延長しない（再送・改版で所有者や絶対期限を書き換えない）**。
   - **削除＆スイープ直列化・孤児回収**: `DELETE /v1/blocks/textures/draft/{draftId}` と 60 秒定期スイープ（上限 `512` 件/回）をロック直列化し、期限切れドラフト・メタ欠損孤児・中断一時ファイル（作成後一定時間経過した `tmp/*`）を安全回収する。
   - **ファイル安全防御**: `JukeboxMediaHandler` と同等の `SecureDirectoryStream` / `LinkOption.NOFOLLOW_LINKS` / `isOther()` 拒否 / `fileKey()` 照合を用い、symlink・NTFS junction・専用領域外・不明属性は即 `403` 拒否（OS で安全確認できない操作は無効化）。
3. **鍵分離認可・先認可原則・キャッシュ＆非公開分離・ループバック限定**:
   - `BlockTextureReadToken`: `HmacSHA256(masterSecretUtf8, "fugu-block-texture-read-v1")`（既存アップロード/Jukebox 鍵と完全分離）。クレーム: `sub`, `aud="block-texture-read"`, `dep`, `scope` (`world`|`draft`), `draftId`, `sha256`, `exp`, `jti`。クエリパラメータ `?token=` は `401 QUERY_TOKEN_FORBIDDEN` で即拒否。
   - **先認可原則**: `GET`, `HEAD`, 条件付き `If-None-Match`、および 16 MiB メモリ LRU キャッシュ命中時の**すべてにおいて、存在確認・メタ参照・304 判定より前に Bearer トークン検証と所有者/対象一致検証を実施**する。ドラフトで未認証は `401`、所有者/対象/スコープ不一致は一様に `403 FORBIDDEN` とし、他者へ存在有無・期限を一切漏洩させない（本人所有の期限切れのみ `410 GONE`）。
   - **キャッシュ＆公開境界**:
     - `draft`: `Cache-Control: private, no-store`, `X-Content-Type-Options: nosniff`。
     - `world`: `Cache-Control: private, max-age=300, must-revalidate`, `ETag: "<sha256>"`, `X-Content-Type-Options: nosniff`。配置の可視範囲（ワールド上で設置済みブロックを他プレイヤーが見るための `scope=world` 短命トークン）とカタログ販売公開設定（Paper 側で制御）は別責務。期限切れ・取消後は再取得不可（既配信バイト回収は非保証）。
   - **ループバック限定**: 本 Wave では `MediaGatewayMain` の `127.0.0.1` バインド上でのみ提供し、登録（`PUT`）・削除（`DELETE`）および未承認外部読取を外部公開しない。

---

## 4. Wave 2〜4（`B-233b` / `c` / `d`）引継ぎ責務（Wave 1 スコープ外）

- **Wave 2 (`B-233b`: `fugu-blocks`)**: SQLite WAL 正本＋チャンク PDC 世代ミラー復旧、Paper 権威 `BlockTextureReadToken` 発行、100% SINK 本登録・量産および注文 ID 先永続化の冪等配送（`COMMIT_UNKNOWN` 非再課金・満杯/切断時受取権または確定返金収束）、`BlockScriptVm` 実行時強制（全ワールド 64/tick・保護領域・連鎖/再入場/取消）。
- **Wave 3 (`B-233c`: Companion)**: `FBS1..FBD1` 実クライアント配線、石造り v2 3D 回転＆矩形選択分離 UI（`B-237` `← メニュー` 確定遷移準拠）、バックグラウンド PNG 検証＋64 MiB GPU LRU 描画＆全資源解放。
- **Wave 4 (`B-233d`: 既存プラグイン連携)**: `B-224` 採掘一括破壊単一処理・`AxMinions` 誤売却保護（採掘/設置は PoC-3 結果とユーザー別承認に従う）、`B-226` 看板店＆全 9 商人誤売却保護、`B-227` AH/Trade 不可逆点再照合＆非公開化出品取消（既存税率不変）、`B-236` `/menu` `gear/block_studio` 単一有効化。
