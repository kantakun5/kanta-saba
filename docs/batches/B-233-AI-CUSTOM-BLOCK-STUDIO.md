# B-233: AI カスタムブロック生成スタジオ（Fugu Block Studio）— 3D 回転・部位選択 AI 編集 × 動的スクリプト × 無限カタログ基盤

> **監査指摘を反映した修正版**: `C:\Users\12100f\Desktop\監査\B-233-AI-CUSTOM-BLOCK-STUDIO.md`

- **作成日**: 2026-12-12
- **状態**: `計画`（ユーザー要件ヒアリング全 14 項目確定・数値テーブル最終確認待ち・実装未着手）
- **ブランチ / Worktree**: `feat/b233-ai-block-studio` / `[fugu-wt]/wt-b233-ai-block-studio`
- **レーン ID**: `ses-b233-ai-block-studio`
- **本計画フェーズ対象**: `docs`（`docs/batches/B-233-AI-CUSTOM-BLOCK-STUDIO.md` 新設のみ。`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・実装コード・`distribution/**`・本番・`pins.json` 未接触）
- **実装フェーズ対象モジュール（予定）**:
  - 新設: `fugu-blocks`（Paper プラグイン）, `fugu-blockgen-worker`（外部 AI 生成＆ラスタライズ Worker）
  - 既存連携: `fugu-core-api`, `fugu-media-gateway`, `fugu-command-hub`, `fugu-enchant-bridge`, `fugu-minion-bridge`, `fugu-sign-shop`, `fugu-auction`, `fugu-trade`, `fugu-companion-client`, `fugu-companion-fabric`, `distribution`

---

## 1. 状態・位置づけ

Fugu Platform（Paper 26.2 + Fabric 26.2 `FuguCompanion` 必須環境）において、プレイヤーが欲しい `1×1×1` ブロックを自然言語プロンプトから即座に AI 生成し、**専用 Companion UI 上で 3D ブロックをくるくる回してマウスドラッグで面・部位を範囲選択しながら部分編集**でき、さらに **AI 生成の固有ギミック（スクリプト）と完全なサバイバル物理互換**を備えたまま**サーバー無停止・リソースパック再読込フリーズなし・種類数無制限**でワールドに実体化できる新基盤「**Fugu Block Studio**」のマスター作業計画書である。

### 既存バッチ（`B-222` 是正ロードマップ `B-223`〜`B-232`・導線再編 `B-236`〜`B-239`）との前後・並列関係
- `fugu-enchant-bridge` の効率強化一括破壊改修（`B-222` 専任監査 `[EFF-P0-01..06]` / `B-225` 相当）と `CustomBlockService` SPI を整合させるため、一括破壊フック接続（`B-233d`）は該当バッチとレーン調整（または統合後に着手）する。
- `fugu-companion-*`（`B-231` / `B-236`〜`B-239`）および `fugu-media-gateway`（`B-232`）と担当モジュールが重なる場合は `fugu-coord.ps1 status` で排他確認してから各サブバッチ（`B-233a`〜`B-233d`）を開始する。また `/menu` カテゴリ配置および `FuguBlockStudioScreen` 左上の `← メニュー` 帰還導線は `B-236`・`B-237` の標準仕様に準拠する。

---

## 2. ゴール / 非ゴール

### ゴール（ユーザー確定仕様）
1. **チャット即時仮生成 → Companion 3D 回転＆マウス範囲選択・部位編集ワークフロー**:
   - `/blockgen <プロンプト>`（または `/blockstudio` / `/menu` 内「ブロック生成スタジオ」画面のプロンプト欄）から、初回プロンプト 1 本で 6 面テクスチャ・物理属性・固有ギミック付きのドラフトブロックを生成し、そのまま専用 GUI（`FuguBlockStudioScreen`）の 3D プレビューへ遷移する。
   - プレイヤーは UI 中央の 3D プレビュー上でブロックを **マウスドラッグで 360° 自由回転（Yaw / Pitch ＋ ズーム）** させ、任意の面（`UP` / `DOWN` / `NORTH` / `SOUTH` / `EAST` / `WEST`）の上をマウスドラッグして **矩形範囲 `(x0, y0)〜(x1, y1)`（1 ドット単位〜面全体）を選択** し、「この部分だけ〇〇に変えて」「ここに鍵穴を足して」等の追加プロンプトで **選択部位だけをピンポイント AI 再編集** できる（Undo / Redo・面のコピー/ミラー・全体リロール対応）。
2. **マルチ解像度・自由スタイル＆最小後処理構成**:
   - テクスチャ解像度は **`16×16`（標準）・`32×32`・`64×64`** から選択可能とし、バニラ風ドット絵だけでなく自由画風も許容する。
   - 重いシームレス化・減色量子化後処理パイプラインは入れず、**AI 出力（構造化キャンバス描画）の目標解像度への単純リサイズ＋選択マスク厳密クリップ合成のみ** の高速・シンプル構成とする。
3. **AI 生成スクリプトによる自由ギミック（`BlockScript v1` サンドボックス VM）**:
   - 見た目・基本物理特性だけでなく、右クリック・歩行/着地・スニーク・レッドストーン入力・矢命中・周期パルス等で発火する **固有ロジック/スクリプト（状態切替・ジャンプ台/推進・バフ付与・音/粒子・信号出力・近距離移動・ブロック内状態変化など）** を AI が生成・編集できる。
4. **サーバー無停止・`F3+T` フリーズなし・種類数「無限大」の完全動的ランタイム基盤**:
   - 固定個の Fabric `Block` レジストリ枠やリソースパック再配信（`addResourcePack` リロード硬直）を一切使わず、**物理アーキタイプ基底バニラブロック ＋ SQLite WAL 無制限カタログ ＋ `MediaGateway` 非同期 PNG 配信 ＋ Companion OpenGL `DynamicTexture` ページング LRU キャッシュ** により、ユーザーが望む限り何千〜何万種類でも無停止で生成・即時設置できる。
5. **サバイバル 4 大互換（`a, b, c, d` すべて初期 MVP 必須）**:
   - **(a) 採掘・一括破壊**: 適正ツール判定、効率強化（`Efficiency` 一括破壊）および職業スキルでの同種 `blockDefId` 限定連鎖採掘、実カスタムブロック `ItemStack` 回収（幸運増殖防止）。
   - **(b) 物理・回路**: 爆発耐性ティア制御、ピストン押出/引戻し時のカスタム座標追従（および不動属性対応）、レッドストーン導通/非導通＆スクリプト信号出力。
   - **(c) ミニオン連携**: `AxMinions`（`fugu-minion-bridge`）によるカスタムブロックの自動採掘（カスタム `ItemStack` としてチェスト格納）・自動設置、および自動売却（`MinionBatchRunner`）での安価バニラ材誤売却防止ガード。
   - **(d) 地図色＆削除時安全フォールバック**: 上面テクスチャ代表色と知覚色差 $\Delta E$ 最小の `MapColor` 基底ブロック自動選定によるバニラ地図（`FILLED_MAP`）色反映、およびブロック定義削除（Tombstone 化）時の安全な代替バニラブロック（既定 `STONE`）への自動置換。
6. **ふぐコイン経済（100% SINK）＆公開トグル制御のマルチ流通**:
   - 新規カタログ登録時にふぐコイン（またはチケット）を 100% SINK 消費し、登録後は少額コインやバニラ基材から量産できる。
   - ワールド上の見た目・挙動同期は全プレイヤーへ自動配信しつつ、**カタログからの入手・看板店（`SignShop`）・オークション・`/trade` 流通は「作成者本人のみ（既定：非公開）」** とし、作成者が **公開トグルを ON** にしたブロックのみ他プレイヤーの購入・二次流通を解禁する。

### 非ゴール（今回やらないこと）
- 階段・ハーフブロック・柵・壁などの非立方体バリアント形状、および `.bbmodel` 等の非立方体 3D 家具モデル生成（対象は `1×1×1` 立方体ブロックに集中）。
- 複数ブロックを一括配置する建築物・構造物ジェネレータ。
- 重い画像後処理（FFT/Poisson シームレス補正・強制パレット減色量子化）。
- プロンプトの表現検閲・NSFW フィルタ・OP 事前承認キュー（身内サーバー方針により表現は自由、技術的クラッシュ/悪用ガードのみ Fail-Closed 実装）。
- 本番サーバー（`[home]/Desktop/26.2 - コピー`）・`pins.json`・本番プレイヤーデータへの接触。

---

## 3. ロックした判断（ユーザー確定事項・技術アーキテクチャ・安全契約）

### 3.1 ユーザー確定事項一覧

| 項目 | ロックした決定内容 |
|---|---|
| 対象環境・保存形式 | Fugu Platform（`jisaku`：Paper 26.2 + Fabric Companion 必須）統合バッチ `B-233`／`docs/batches/` 標準 6 章形式 |
| ブロック形状 | `1×1×1` 立方体ブロックのみ（6 面独立テクスチャ保持） |
| 解像度・画風・後処理 | `16×16`（既定）/ `32×32` / `64×64` 選択可・画風自由・後処理は単純リサイズ＋選択範囲マスク合成のみ |
| 生成・部位編集 UX | チャット `/blockgen <prompt>` または GUI で初回生成 → Companion 専用石造り v2 UI で 3D ブロックをマウス回転し、面上の任意矩形をマウス範囲選択して部位単位プロンプト編集 |
| ギミック範囲 | AI がロジック・スクリプト（`BlockScript v1`）まで生成し自由な固有ギミックを付与可能 |
| 反映方式・上限 | サーバー再起動なし・リソパ再読込なし・登録種類数上限なし（無限大スケール） |
| 経済・共有ポリシー | ふぐコイン 100% SINK でカタログ登録＋登録後は量産可。全員に描画同期しつつ、入手・売買は **既定＝作成者専用／公開トグル ON 時のみ他人も購入・流通可** |
| AI 推論エンドポイント | ローカル `harness-bus` OpenAI 互換ブリッジ **`http://127.0.0.1:28895/v1`** を使用 |
| 安全・制限方針 | 表現規制なし（身内サーバー仕様）。レイド/ハント/カジノ等の制限エリア遮断・透明当たり判定ハメ防止・VM サンドボックス等の技術防御のみ Fail-Closed |
| サバイバル必須互換 | `(a)` 適正ツール＆効率強化一括破壊・回収、`(b)` 爆発耐性・ピストン・RS導通、`(c)` AxMinions 自動設置/採掘、`(d)` 地図色反映＆削除時フォールバックをすべて MVP 必須化 |

### 3.2 `http://127.0.0.1:28895/v1` 実コード照合に基づく AI 生成＆部位編集パイプライン設計

`harness-bus` 実コード（`harness_bus/http_app.py:743-744`, `harness_bus/bridge.py:146-215, 506`）を照合した結果、以下の技術制約が確定している：
- 利用可能ルートは `GET /v1/models` および `POST /v1/chat/completions`（最大 16 MiB・`Host: 127.0.0.1:28895` または `localhost:28895` 必須・`Content-Type: application/json` 必須）。
- `/v1/images/generations` ルートは存在せず、`ag-local-bridge` は `image_url` 添付をテキスト省略（`text-only`）する。

この実仕様に 100% 適合し、かつ「3D 範囲選択からの部位編集」を劣化ゼロで実現するため、外部プロセス **`fugu-blockgen-worker`**（`plans/INDEX.md` の TCB 分離原則準拠：Paper プロセス外で AI 通信と画像ラスタライズを実行）を以下のハイブリッド構成とする：

1. **構造化キャンバス描画 AST（`BlockTextureAst v1`）＋ Java2D ラスタライザ**:
   - LLM（既定 `gemini-4-neon`、高速部位編集用モデルも `config.yml` で指定可）に対し、6 面分の描画仕様 JSON（カラーパレット＋仮想キャンバス上の図形/グラデーション/ノイズ/材質パターン/ピクセルパッチ命令列）、物理属性 JSON、および `BlockScript v1` AST を構造化出力させる。
   - Worker 内の決定論 Java2D ラスタライザが仮想キャンバス（例：`64×64` または目標解像度直描き）をレンダリングし、指定解像度（`16×16` / `32×32` / `64×64`）へ単純リサイズして 6 面ストリップ PNG（横 `6W × H`、1 ブロックあたり約 1〜16 KiB）を生成する。
2. **マウス範囲選択 `(face, x0, y0, x1, y1)` の厳密マスク編集**:
   - クライアントの 3D プレビュー上でプレイヤーが立方体へのレイキャスト（AABB 6 面交差＋UV 逆算 `0..W-1, 0..H-1`）により選択した面 `face` と矩形 `[x0..x1, y0..y1]` を C2S 送信する。
   - Worker は対象面の現在ピクセル格子をコンパクトなパレットインデックス文字列（`16×16`=256 セル〜`64×64`=4,096 セル、十数 KB 以内で `SAFE_AGY_USER_PROMPT_BYTES = 160 KB` 内に余裕で収まる）としてプロンプトへ埋め込み、選択座標 `[x0..x1, y0..y1]` に対する編集命令を `/v1/chat/completions` へ要求する。
   - ラスタライズ合成時に **選択マスク外のピクセルは元画像を 100% バイト保持** するため、選んだ部位以外が勝手に変わる事故が原理的に発生しない。セッション中は最大 16 段の Undo / Redo 履歴を保持する。
3. **将来拡張プロバイダ抽象（`BlockAiProvider`）**:
   - Worker のバックエンドは `ag_local_chat_ast`（既定：`http://127.0.0.1:28895/v1/chat/completions`）を標準としつつ、将来 `/v1/images/*` 互換サーバーを追加した場合も `config.yml` 切替のみで単純リサイズ取込できるインターフェースに分離する。

### 3.3 無限スケール・動的ワールド実体化＆Companion 描画アーキテクチャ

1. **物理アーキタイプ基底ブロック選定（`BlockArchetypeMapper`）**:
   - ワールド上の実ブロックには、各カスタムブロックの物理特性（不透過固体 / カットアウト透過 / 半透明、硬さ階層、適正ツール、レッドストーン導通有無、発光レベル `0..15`）と **上面テクスチャ平均 RGB に最も近いバニラ `MapColor`（知覚色差 $\Delta E$ 最小）** を兼ね備えたバニラホスト `Material`（16 色コンクリート/テラコッタ/羊毛/色付きガラス、木材、石材、発光ブロック等）を自動割当する。
   - これにより、バニラ物理衝突・足音・導通・光源伝播・**地図（`FILLED_MAP`）の色反映（要件 `d`）** がサーバー負荷ゼロでネイティブ成立する。硬さ微調整は採掘時の `Attribute.BLOCK_BREAK_SPEED` / サーバー採掘進行度補正で吸収する。
2. **チャンクパレット永続化（`PlacedCustomBlockStore` / `custom_blocks.db`）**:
   - `fugu-blocks` 専用 SQLite WAL DB（`custom_blocks.db`, `synchronous=FULL`, 非同期 single-writer + メインスレッド Read キャッシュ）に以下を保持：
     - `block_definitions`: `block_id` (`INTEGER PRIMARY KEY AUTOINCREMENT`), `creator_uuid`, `name`, `prompt_history_json`, `resolution` (`16`/`32`/`64`), `texture_sha256`, `archetype_material`, `physics_json`, `script_ast_json`, `is_public` (`0`/`1`), `status` (`ACTIVE`/`DELETED`), `created_at_ms`, `updated_at_ms`
     - `placed_blocks`: `(world_uuid, chunk_x, chunk_z, packed_local_pos)` → `(block_id, facing, state_byte, state_kv_json)`
   - チャンクの `PersistentDataContainer` にもコンパクトなパレット `byte[]` をミラー書き込みし、チャンクロード時の O(1) 即時復元とワールドバックアップ整合を保証する。
3. **Companion ゼロフリーズ動的描画（`FuguCompanion`）**:
   - **テクスチャ配信**: 生成確定／プレビュー更新された 6 面ストリップ PNG は `MediaGateway`（`/v1/blocks/textures/{sha256}.png`、コンテンツアドレス指定で不変キャッシュ可）へ原子配置し、既存 `B-098` 経路（ローカル接続時 `127.0.0.1:8787` 短絡／外部接続時 playit 公開 URL）で非同期取得する。
   - **VRAM / ディスク LRU 管理**: クライアントは `%APPDATA%\.minecraft\fugu-cache\blocks\` に SHA-256 キャッシュを保存し、GPU 側は解像度別ページング `DynamicTexture` アトラス（VRAM 上限キャップ付き LRU、退避時も視界内再進入でディスクから非同期再装填）で管理するため、**登録数が数万種類に増えても VRAM リーク・上限クラッシュを起こさない**（`onDisconnect` / `close()` で 100% 解放）。
   - **ワールド＆アイテム描画**:
     - チャンク購読時 S2C `fugu:block_chunk_s2c` (`FBC1` v1) および単発差分 `fugu:block_delta_s2c` (`FBD1` v1) で視界内のカスタムブロック配置パレットを同期。
     - 視界内チャンクセクションごとにカリング＆バッチ化されたカスタム 6 面クワッドを、周囲の BlockLight / SkyLight・AO（陰影）をサンプリングして基底ブロック表面に完全一致描画（Vanilla / Sodium / Iris 互換・Z-fighting 防止オフセット／基底面カリング）。未取得の数十 ms 間は紫黒欠損を出さず石目プレースホルダを表示。
     - インベントリ・ホットバー・手持ち・ドロップ `ItemStack`（`minecraft:custom_data` 内の `fugu_blocks:id` / `sha256` 参照）も動的テクスチャを用いた立体アイソメトリック `1×1×1` ブロックとして描画する。

### 3.4 `BlockScript v1` サンドボックス＆技術的 Fail-Closed 安全契約

1. **スクリプト VM 境界（`BlockScriptVm`）**:
   - チューリング非完全（ループ上限なし再帰なし）・1 トリガー最大 **`256` ステップ** 打ち切り。
   - **許可トリガー**: `ON_PLACE`, `ON_BREAK`, `ON_RIGHT_CLICK`, `ON_LEFT_CLICK`, `ON_STEP_ON`, `ON_LAND_ON`, `ON_SNEAK`, `ON_PROJECTILE_HIT`, `ON_REDSTONE`, `ON_PULSE_TICK`（最小間隔 `10 tick`、プレイヤー近傍ロード済みチャンクかつチャンクあたり同時アクティブ上限内のみ）。
   - **許可アクション**: 速度ベクトル付与（上限クランプ `|v| <= 3.5`：ジャンプ台・コンベア等）、ポーション効果付与（許可リスト＆最大 Lv/秒数クランプ）、パーティクル発生（密度上限付き）、バニラ効果音再生、ブロック状態値 `state (0..7)` 切替（連動テクスチャ/発光/レッドストーン出力切替）、ActionBar/チャット演出メッセージ（近傍本人または半径 16m 以内、スパム CD 付き）、短距離安全移動（半径 `<= 24m`・窒息/奈落/保護領域先拒否）。
   - **絶対禁止（VM 命令セットレベルで非存在）**: 通貨操作（`CurrencyService`）、アイテム生成/複製、任意コマンド実行、OP 権限変更、ファイル/ネットワーク I/O、Java リフレクション。
2. **領域・悪用・流通ガード**:
   - **制限ワールド/施設完全遮断**: `fugu_raid*`、`fugu_hunt_arena`、カジノ/ラウンジ卓近傍、看板店・市場ボード・錬金炉・水槽等の保護施設座標への設置およびスクリプト発火を Fail-Closed 拒否。
   - **透明ハメ防止**: 固体当たり判定を持つブロックで 6 面平均不透明度 `< 15%` の場合は自動で外周フレーミング画素または「当たり判定なし装飾モード」へ強制し、完全不可視の窒息/閉じ込め罠を防止。
   - **非公開ブロックの流通ロック（要件 `4B`）**: `is_public == false` のブロックは PDC / DB 双方で `creator_uuid` を照合し、他プレイヤーによるカタログ量産、`SignShop` 陳列、`FuguAuction` 出品、`/trade` 投入、ホッパー/ドロッパー経由の他者取得販売をサーバー側で拒否する（公開トグルを ON にした瞬間から流通解禁）。

### 3.5 経済・上限の仮置き提案値（`AGENTS.md` ルールに基づく着手前確認テーブル）

`AGENTS.md`（「値段・上限・時間等は勝手に決めず案と理由を並べて確認する」）に従い、実装着手時にロックする数値案を以下に定義する：

| 項目 | 仮置き案 | 理由 |
|---|---|---|
| ドラフト初回生成＋部位編集プレビュー | **無料**（レート制限：1 人 `6 秒に 1 回`・未確定ドラフト保持 3 個まで） | 3D で回して納得いくまで部位編集を試せる手触りを損なわないため（実体化しない限りワールド負荷・経済影響ゼロ） |
| カタログ本登録（実体化確定・初回 16 個支給込み） | **`1,500` ふぐコイン（100% SINK）**（`32×32` は `2,500C`、`64×64` またはスクリプト付きは `3,500C`） | 気軽に建材を増やせつつ、無意味な大量ゴミ登録を抑止し経済 SINK として機能する水準（魚拓 `1,500C`・水槽 `5,000C` と整合） |
| 登録済みブロックの追加量産（64 個 = 1 スタック） | **`100` ふぐコイン（100% SINK）** または **対応バニラ基材 64 個交換** | 建築で数百〜数千個使う際に破産せず、サバイバル採掘素材の使い道も維持するため |
| 他プレイヤーの公開ブロック購入（1 スタック） | 作成者が設定した価格（既定 `200C`、うち `2%` 取引税＝`B-180` 看板店と同率）または無料配布設定可 | 建築職人プレイヤーがオリジナル建材ブランドを作って稼げる経済導線になるため |

---

## 4. ワイヤープロトコル＆モジュール別レーン分割（手順）

### 4.1 Companion 通信プロトコル（Pure-Java ヘッダ＋UTF-8 JSON）
- `fugu:block_studio_s2c` (`FBS1` v1, max `131_072` B): Studio UI スナップショット（進行中ドラフト状態、6 面プレビュー SHA-256/インライン RGBA、物理/スクリプト要約、マイカタログ＆公開カタログ一覧、Undo/Redo 段数、コイン残高、通知）。
- `fugu:block_studio_c2s` (`FBA1` v1, max `8_192` B): 初回プロンプト送信、部位選択編集（`face`, `x0`, `y0`, `x1`, `y1`, `editPrompt`）、解像度変更（`16`/`32`/`64`）、面コピー/リセット、Undo/Redo、物理/スクリプト再生成、カタログ確定登録（`termsFingerprint` 付き）、量産取得、公開トグル切替、ブロック論理削除。
- `fugu:block_meta_s2c` (`FBM1` v1, max `65_536` B): ブロック定義メタデータ差分配信（`blockId`, `rev`, `name`, `resolution`, `renderLayer`, `lightLevel`, `stateTextures[]` SHA-256）。
- `fugu:block_chunk_s2c` (`FBC1` v1, max `65_536` B) / `fugu:block_delta_s2c` (`FBD1` v1, max `4_096` B): チャンク単位パレット初期同期および設置・破壊・ピストン移動・状態変化のリアルタイム座標差分同期。

### 4.2 段階的サブバッチ＆並列レーン分割（`B-233a` 〜 `B-233d`）

| サブバッチ | レーン構成 | 担当モジュール（非重複） | 主な実装内容 |
|---|---|---|---|
| **B-233a（Wave 1: AI Worker ＆ コア SPI・MediaGateway 配信基盤）** | Lane A1 | `fugu-core-api`, `fugu-blockgen-worker`（新設） | `CustomBlockService` SPI（同種判定・採掘/ミニオン/流通照会）、`http://127.0.0.1:28895/v1/chat/completions` クライアント（`Host` ヘッダ厳守・タイムアウト/サーキットブレーカー）、`BlockTextureAst` Java2D ラスタライザ＆単純リサイズ（`16`/`32`/`64`）＆矩形マスク部分合成、`BlockScript v1` AST パーサ/バリデータ |
| 同 Wave 1 並列 | Lane A2 | `fugu-media-gateway` | `/v1/blocks/textures/{sha256}.png` 静的/動的配信エンドポイント（`ETag`/`304`・`nosniff`・64 KiB 上限・メモリ LRU キャッシュ・パストラバーサル完全遮断） |
| **B-233b（Wave 2: `fugu-blocks` サーバー本体・SQLite・物理＆スクリプト VM）** | Lane B1 | `fugu-blocks`（新設）, `settings.gradle.kts`, `distribution/scripts/stage-prod-26.2.ps1` | SQLite WAL `custom_blocks.db`、チャンク PDC パレット同期、`BlockArchetypeMapper`（$\Delta E$ 最小 `MapColor` 基底ブロック選定・削除時 `STONE` 自動置換 `d`）、設置/適正ツール破壊 `(a)`・爆発/ピストン/RS `(b)`、`BlockScriptVm`（256 step 制限・制限ワールド遮断・透明ハメ防止）、100% SINK 登録＆量産（`COMMIT_UNKNOWN` 冪等保護）、`/blockgen` `/blockstudio` コマンド |
| **B-233c（Wave 3: Companion 3D 回転・範囲選択 Studio UI ＆ 動的 OpenGL 描画）** | Lane C1 | `fugu-companion-client` | `BlockStudioProtocolCodec` (`FBS1`/`FBA1`/`FBM1`/`FBC1`/`FBD1`)、3D ブロック回転トラックボール＆6 面レイキャスト→UV 矩形範囲選択数学（`BlockPreviewRaycastMath`）、クライアントチャンクパレット＆Undo/Redo 状態モデル |
| 同 Wave 3 順次/並列 | Lane C2 | `fugu-companion-fabric` | `FuguBlockStudioScreen`（MC UI v2 石造り `442×256`・3D 回転＆マウスドラッグ範囲選択マーキー枠・部位プロンプト入力・解像度切替・カタログ/公開トグル・`← メニュー`）、`DynamicBlockTextureAtlas`（ディスクキャッシュ＋GPU ページング LRU）、ワールドカスタムブロック＆3D アイソメ `ItemStack` 動的レンダラ、`BlockStudioBotScenario`（`src/clientBot`） |
| **B-233d（Wave 4: 既存モジュール横断統合＆フル実機検証）** | Lane D1 | `fugu-enchant-bridge`, `fugu-minion-bridge`, `fugu-sign-shop`, `fugu-auction`, `fugu-trade`, `fugu-command-hub` | 効率強化一括破壊の同種 `blockDefId` 連鎖対応 `(a)`、`AxMinions` 自動採掘/設置＆自動売却除外保護 `(c)`、非公開ブロックの看板店/AH/トレード出品拒否＆公開ブロック流通解禁、`/menu` カタログ＆`BlockStudioHubPanelProvider` インライン導線 |

---

## 5. 完了条件（品質ゲート＆証跡規律）

1. **単体テスト＆ビルド完全通過**:
   - 変更・新設全モジュールの `./gradlew <module>:test --rerun-tasks --no-daemon` が 100% PASS。
   - 必須単体テスト網羅：
     - `127.0.0.1:28895/v1/chat/completions` モック＆ライブ疎通、`16`/`32`/`64` 単純リサイズ、矩形選択 `(face, x0..x1, y0..y1)` 編集時に**選択範囲外ピクセルが 1 bit も変化しない**不変条件テスト。
     - 3D トラックボール回転角からの 6 面レイキャスト＆UV ピクセル座標逆算精度テスト。
     - `BlockScriptVm` の 256 ステップ上限強制停止、不正アクション拒否、レイド/ハント領域 Fail-Closed 拒否テスト。
     - SQLite WAL 永続化、`COMMIT_UNKNOWN` 再試行・二重課金ゼロ、非公開ブロックの `SignShop`/`Auction`/`Trade` 拒否、削除 Tombstone 化時の `STONE` 置換テスト。
     - ピストン連鎖移動（押出・引戻し）・爆発耐性・効率強化一括破壊の同種 `blockDefId` 限定連鎖・`AxMinions` チェスト回収＆誤売却防止テスト。
   - `:fugu-companion-fabric:compileClientBotJava` および `:fugu-companion-fabric:jar` 成功、生成 JAR 内の `BOT_HITS=0` / `JIJ_BOT_HITS=0`。
2. **独立 Read-Only コードパトロール合格**:
   - Server 班・Client 班の独立監査（`docs/audits/YYYY-MM-DD-B-233-patrol.md`）にて **`P0=0 / P1=0`**（VRAM `NativeImage`/`DynamicTexture` 解放漏れゼロ、チャンクアンロード時のメモリリークゼロ、SSRF/パストラバーサルゼロ）。
3. **隔離検証スロット（`slot-2` / `slot-3`）ライブテスト 2 回連続 PASS**:
   - `fugu-coord.ps1` 予約キュー経由で `live-test.ps1 -Scenario b233-ai-block-studio` を **2 回連続 PASS**（生成→SINK 課金→設置→ピストン移動→適正ツール回収→非公開取引拒否→公開切替後取引成功→削除フォールバック確認、`fuguVia=0`）。
4. **実クライアント OpenGL 視覚検証 2 回連続 PASS ＆ 独立 Visual QA**:
   - `real-client-test.ps1 -Scenario block-studio-ui -RequireCompanion` を **2 回連続 PASS**（`fuguErrors=0`）し、`docs/audits/YYYY-MM-DD-B-233-evidence-shots/` に以下のスクリーンショット証跡を保存：
     1. `/menu` 内「ブロック生成スタジオ」インラインパネル
     2. `/blockgen` 初回生成直後の `FuguBlockStudioScreen` 3D プレビュー画面
     3. 3D ブロックを斜めに回転させ、特定面をマウスドラッグで矩形範囲選択している状態（選択ハイライト枠＆部位編集プロンプト入力）
     4. 部位編集適用前後の比較＆Undo/Redo・解像度（`16×16` / `32×32` / `64×64`）表示
     5. ワールド内に複数種類設置されたカスタムブロック（光源・透過・通常固体）と手持ち/ホットバー 3D アイコン描画（紫黒豆腐ゼロ・文字重なりゼロ）
     6. ギミックスクリプト発火（ジャンプ台/状態切替等）およびバニラ地図（`FILLED_MAP`）への色反映確認カット
   - 独立マルチモーダル Visual QA（`docs/audits/YYYY-MM-DD-B-233-visual-qa.md`）で全カット `P0=0 / P1=0`。

---

## 6. 実装チャットへの依頼文（Wave 1 着手用テンプレート）

```text
最新の AGENTS.md・docs/NEXT-CONTEXT.md・docs/batches/B-233-AI-CUSTOM-BLOCK-STUDIO.md を読み、fugu-coord.ps1 status と check-main-clean を確認したうえで、専用 worktree（feat/b233a-blockgen-worker-and-spi）で B-233a（Wave 1: fugu-core-api の CustomBlockService SPI、fugu-blockgen-worker の http://127.0.0.1:28895/v1/chat/completions 連携＋BlockTextureAst Java2D ラスタライザ＆16/32/64単純リサイズ＆矩形選択マスク部分合成＋BlockScript v1 バリデータ、および fugu-media-gateway の /v1/blocks/textures/{sha256}.png 配信）を実装・単体テスト全PASS・独立パトロールまで完了させてください。本番環境・pins.json・docs/STATUS.md・docs/NEXT-CONTEXT.md には触れないでください。
```
