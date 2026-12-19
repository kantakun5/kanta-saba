# B-233 技術設計メモ: Fugu Block Studio（AI カスタムブロック生成スタジオ）

> **独立監査反映・全文参照版（非正本）**：Wave 2は G0差戻し・仕様凍結／着工保留（前回の履歴 P0=0 / P1=5 / P2=1、今回は非合算）。本コピーの注記は新たなAPR合意ではない。従来の確定仕様を維持し、実装・試験・開放は別承認。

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
| **APR-09** | Wave 2 VM 体験 | 実行クールダウン | `LAUNCH` / `TELEPORT` / `ON_INVENTORY` クールダウン = **`20 tick`（1 秒）**（仕様合意であり実装着手許可とは別） | 2026-12-13 16:12 JST 本会話ユーザー明示確定（質問 3: A） |
| **APR-10** | Wave 2 保護領域 | 保護ワールド既定＆不明時方針 | 既定禁止ワールド = **`fugu_raid*`・`fugu_hunt_arena`**（`config.yml` 追加拡張可）。看板店・鍛造台を保護対象とし、保護判定不明時は常に拒否（Fail-Closed 固定） | 2026-12-13 16:12 JST 本会話ユーザー明示確定（質問 3: A） |
| **APR-11** | Wave 2 SPI＆上限 | 地図 SPI 未登録＆登録上限撤廃 | `CustomBlockMapQuerySpi` は Wave 2 未登録（地図側の安全 No-Op 維持、Wave 3/4 で `B-242b` 担当と合意のうえ実装）。**「50,000 定義で新規登録停止」の登録件数上限は撤廃**（登録件数上限なし、常駐キャッシュ予算と完全分離しキャッシュ未取得を `NOT_FOUND` にしない） | 2026-12-13 16:12 JST 本会話ユーザー明示確定（質問 3: A） |
| **APR-12** | Wave 2 範囲・検証・保存証拠 | `distribution/` 延期・専用使い捨てライブ環境・NBT 保存証拠 | ①Wave 2 スコープから `distribution/` 配備スクリプト変更を明示延期（他レーン競合解消後の後続バッチで担当明記のうえ実施）。②実 Paper 2 回連続ライブ検証は共有検証スロット（`slot-2`/`slot-3`）を変更せず、**専用使い捨て隔離 Paper 環境**（独立ディレクトリ・独立未使用ポート・同一初期像から各回独立実行）で実施。③基材消費・引渡しの保存証明は `<uuid>.dat` の GZIP/NBT 直接照合で同一保存像を証明し、成立証明前および証明不能時は課金・消費・引渡しを開始しない（レシート不在による再付与/再消費および全所持品スナップショット書き戻しを全面禁止） | 2026-12-13 16:12 JST 本会話ユーザー明示確定（質問 1・2・4: すべて A） |
| **APR-13** | Wave 2 料金・スクリプト | 空スクリプト（`nodes: []`）正規化と料金区分（`W1-14`） | 有効な空配列 `nodes: []` はスクリプト未設定（`has_script = 0`）へ正規化し、検証済み非空（1 ノード以上）のときのみ `has_script = 1` とする（`16×16` 登録料は空なら `150,000 minor`、非空なら `350,000 minor`）。更新時に旧スクリプト行を引き継がず、発行後の定義本文は不変 | 2026-12-13 17:17 JST 本会話ユーザー明示確定（質問 1/4: 推奨案） |
| **APR-14** | Wave 2 VM 発火 | 無人破壊・`SKIP` 時の `ON_BREAK`（`W1-07`） | 無人破壊・主体不明・`BreakToken` 不在・ドロップ抑止（`SKIP`）では `ON_BREAK` を発火せず、主体と生成結果が確証された通常破壊の当該実行内 1 回のみ発火する（再起動後の自動再生なし） | 2026-12-13 17:17 JST 本会話ユーザー明示確定（質問 2/4: 推奨案） |
| **APR-15** | Wave 2 安全規約・依存・併存停止 | 消費 0 モード拒否・Core 限定依存・隔離実効依存・CD 単位・未証明併存の起動時事前停止（`W0-02`/`W1-10`） | ①消費 0 モード（クリエイティブ等）および追跡不能モードでの設置は Wave 2 で事前拒否（通常モード自然消費 1 個のみ許可）。②`fugu-blocks` から `fugu-core-plugin` への `compileOnly`（通貨設定 `fugu_coin / scale = 2` 照会アダプタ限定・供給不一致時は経済経路全閉鎖）＋隔離試験初期像へ `VaultUnlocked-2.20.2.jar`・`controller/desired-state.json (ACTIVE)`・専用新規 DB/world/試験資産/正規 Companion hello 等を含めること。③CD 単位厳密化（`LAUNCH`/`TELEPORT`＝主体 UUID×作用種別、`ON_INVENTORY`＝所持者 UUID ごと、19t 拒否/20t 解禁・持ち替え/再接続短縮不可）。④`FuguEnchantBridge`（`HIGH` 先行現物生成・復元・次 tick 返却）等に対し先行排他と単一発行を立証できない併存構成は起動時から対象経路を自動停止し、別承認の併存試験 fixture で立証するまで開放しない（既存モジュール無改変を維持） | 2026-12-13 17:17 JST 本会話ユーザー明示確定（質問 3/4: 推奨案） |
| **APR-16** | Wave 2 復旧・整合 | 本人永続保存世代＋DB 外独立整合記録（`W0-01`） | 確定済み操作後の本人 `.dat` 単独巻戻りおよび DB 自体の巻戻りを検出するため、Player PDC 永続世代 `fugu_blocks:asset_gen_v1`（版付き固定エンコード・64 件履歴掃除後も消去禁止・全資産経路共用）と、DB 外の独立整合チェックポイント照合（SQLite `integrity_checkpoints` との連続性・再計算ダイジェスト・4 領域復元単位照合）を Wave 2 起動照合に採用する。範囲不明・一致証明不能時は公開・入場・ワールド利用を開放せず無条件停止し、異常時の追加消費・再交付・巻戻し・無断補填を全面禁止する（※ 本 `APR-13〜27` は仕様・安全規約の合意であり、G0 合格・G1 確認・着工・隔離試験実行・一般開放・本番配備の各承認とは厳格に分離管理する） | 2026-12-13 17:17 JST 本会話ユーザー明示確定（質問 4/4: 推奨案） |
| **APR-17** | Wave 2 決済範囲 | 有料公開カタログ購入（`CATALOG_BUY_PAID`）の未証明構成閉鎖（`V5-04`） | 現行無改変 `FuguCore` には他経路（Core 管理コマンド等）との hold 外部排他および照会時の注文完全相関が存在しないため、Wave 2 の未証明構成では **有料公開カタログ購入（`CATALOG_BUY_PAID`）の新規受付を初回から閉鎖（Fail-Closed）** とする（登録 100% SINK・コイン量産 100% SINK・基材量産・無料公開カタログ購入 `CATALOG_BUY_FREE` は Wave 2 対象。有料公開購入は Core 側の外部排他・相関照会を別バッチ＋別承認で整備した構成でのみ開放する） | 2026-12-13 18:11 JST 本会話ユーザー明示確定（V5 再監査確認 1/4: 推奨案） |
| **APR-18** | Wave 2 起動監督・状態遷移 | Paper 外側起動監督＋上流先行遮断未証明の Core 切替不可（`W0-01`/`W0-02`/`V5-03`） | ①`FuguBlocks` 未ロード・無効化・異常停止・未証明併存構成時に既設置カスタムブロックや既所持品を保護するため、**Paper 外側の「起動監督」** が起動前構成検査・外部アンカー照合・未証明併存遮断を完了するまで一般入場および保護対象ワールドを開かず、`FuguBlocks` 異常停止・動的依存変化時も保護対象ワールド閉鎖／サーバー停止を行う。②現行無改変 `FuguCore` 下では、**単一の上流遷移責任者が `FuguBlocks` の全受付を先行閉鎖→排出してから `ControlPlane` へ切替指示を出す構成を証明できないオンライン `ACTIVE → MAINTENANCE` 切替を不可（未証明構成では初回から経済・登録・ドラフト経路を閉鎖）** とする | 2026-12-13 18:11 JST 本会話ユーザー明示確定（V5 再監査確認 2/4: 推奨案） |
| **APR-19** | Wave 2 スクリプト認可 | 実行不可スクリプト組合せの保存・見積・確定時事前拒否（`V5-09`） | 7×6×9 実行可否表で拒否となるトリガー×作用組合せ、`ON_INVENTORY`/`ON_BREAK` での `REDSTONE_ON` 条件、および物理属性不整合（`PULSE_REDSTONE` に `redstoneConductive == false` または `renderLayer != SOLID`）を、**ドラフト保存・見積・確定のすべてで事前拒否**し（実行不能ギミックへの `350,000 minor` 課金を防止）、実行時も作用先・保護・予算を毎回再検する | 2026-12-13 18:11 JST 本会話ユーザー明示確定（V5 再監査確認 3/4: 推奨案） |
| **APR-20** | Wave 2 カタログ操作 | 公開化・非公開化・価格変更の 3 操作厳格分離（`V5-10`） | 初期状態 `PRIVATE` を維持し、カタログ操作を **`publish_block`（`PRIVATE → PUBLIC` 専用）・`unpublish_block`（`PUBLIC → PRIVATE` 専用）・`set_public_price`（公開状態を変えない価格編集専用・暗黙公開禁止）** の 3 操作へ厳格分離する。いずれも対象定義 ID・作成者・`ACTIVE`・期待公開状態・`revision` を単一原子更新で検査する | 2026-12-13 18:11 JST 本会話ユーザー明示確定（V5 再監査確認 4/4: 推奨案） |
| **APR-21** | Wave 2 稼働中保護境界 | 開始前閉鎖と稼働中先行遮断の分離・既存資産構成の不開放（`W0-02`） | 開始前から非公開・閉鎖初期値を維持する「開始前閉鎖主体（起動監督）」と、稼働中にプラグイン停止・監督故障時に入場済み操作を副作用前に遮断する「稼働中先行遮断主体」を分離定義する。現行無改変 Paper `26.2-87` ＋ `fugu-blocks` 単体の Wave 2 範囲では後者を実現・証明できないため、**異常検知後停止だけで入場済み操作を保護できると見なさず、使い捨て隔離検証プロファイル（新規資産）を除き既存資産を持つ構成（通常利用・共有スロット・本番）は一切開かない**（通常開放には別バッチでの稼働中先行遮断機構整備を必須とする） | 2026-12-13 18:38 JST 本会話ユーザー明示確定（V6 再監査確認 1/4: 推奨案） |
| **APR-22** | Wave 2 独立正本・共有 SHA | 4 領域独立正本直接照合＆共有 SHA の課金前実保存検証（`W0-01`） | 既存 Core / Gateway 無改変のまま、Core（Core SQLite 正本＋初回 `replay=false` 実応答）・Gateway（`--blocks-root/world/*.png` と `draft/*` 実ファイル直接読取＆SHA-256 検証：再 PUT や LRU キャッシュを保存証拠にしない）・ワールド（`.mca`）・本人（`.dat`）の 4 領域独立正本を同一 `restore_set_id` で独立照合し、課金前（共有 SHA 含む）に実保存を検証する。正規の承認範囲で独立証跡を取得できない構成では課金・該当経路・開放を停止する | 2026-12-13 18:38 JST 本会話ユーザー明示確定（V6 再監査確認 2/4: 推奨案） |
| **APR-23** | Wave 2 自然物理保護 | 無人許可のピストン限定・爆発/自然物理の全カスタムセル保護（`V5-06`） | Wave 2 の無人操作許可は証明済み専用予約を持つピストン（`PISTON_MOVE`/`PISTON_BREAK`）のみに限定し、爆発（`BLAST_PROOF` 属性の有無を問わず全カスタム対象セル）およびその他自然物理（燃焼・水流・崩壊・成長・ディスペンサ等）から対象カスタムセルを保護し、部分保護が不可能な場合はイベント全体を拒否（キャンセル）する | 2026-12-13 18:38 JST 本会話ユーザー明示確定（V6 再監査確認 3/4: 推奨案） |
| **APR-24** | Wave 2 見積固定・VM/削除認可 | 見積正準契約＆基材提示・VM 3 主体個別認可・一般/管理削除分離（`V5-08`/`V6-02`/`V6-03`） | ①見積の正準バイト列を同一注文へ転記し主体・版・ドラフト世代・画像・AST・数量・金額・基材種別/消費数（`64`/`0`）・配送条件を固定、変更時は再見積必須、再提示は全契約一致時のみ既存結果返却。②発行済み VM は作成者本人・正当な作用者・無人許可を区別し `ACTIVE`・物理版・作用先・配布条件で個別認可。③一般削除は作成者本人＋`ACTIVE`＋版一致、管理 `/blockadmin tombstone` は管理権限で対象可としつつ、双方とも 6 条件排他（未完発火含む）＆同一 TX 既設一括 `TOMBSTONE_PENDING` 化を厳守する | 2026-12-13 18:38 JST 本会話ユーザー明示確定（V6 再監査確認 4/4: 推奨案） |
| **APR-25** | Wave 2 無人ピストン終端・保護 | `BREAK_ON_PUSH` セルのピストン保護＆無人許可の `MOVABLE` 限定・`SKIP`/`NOT_ELIGIBLE` 物理境界終端（`R03`） | `APR-23` の無人ピストン範囲を Wave 2 では **証明済み専用予約を持つ `MOVABLE` 移動（`PISTON_MOVE`）のみ** に限定し、`BREAK_ON_PUSH` 属性のカスタムブロックセルも `IMMOVABLE` と同様にピストン保護対象として `setCancelled(true)` で拒否する（アイテム消滅・不正ドロップの双方を防止）。併せて一般則として、あらゆる破壊（有人非ドロップおよび将来拡張含む権限済み無人破壊一般）で `drop_ledger = SKIP`・`break_script_audit = NOT_ELIGIBLE_PRE_BOUNDARY` となった場合は物理境界 1（`WORLD_PHYSICAL`）を完全終端とし、現物を出す境界 2（`DROP`）および発火境界 3（`BREAK_SCRIPT`）へ一切進めない | 2026-12-13 19:02 JST 本会話ユーザー明示確定（V7 再監査 R03 確認: 推奨案） |
| **APR-26** | Wave 2 先行保存停止方針 | 先行保存・未完予約残留時の明示停止＋読取専用事実採取・手動保全のみ（起動時自動確定なし、`W0-01`） | 外部アンカーと DB 連番が一致した状態で在庫（`.dat`）・チャンク（`.mca`）・Core・Gateway の保存だけ先に進み次の外部アンカー更新前に停止したケース、および未完予約・未完境界が 1 件以上残留した状態での起動について、Wave 2 では起動時自動確定・起動時自動再実行（旧 `MATERIAL_DEBITING`/`DELIVERING` の起動時自動 `PROVED`/`NO_EFFECT` 遷移、`drop_ledger=PENDING` の起動時自動ドロップ実行、`CREATED` の起動時自動取消、`break_script_audit` の起動時自動書換、DB 1 歩先進の自動外部追従等）を受入条件から外し、**明示的全体停止（閉鎖維持）＋読取専用の事実採取（書込 0・再起動/再送 0）＋承認済み静止 `restore-manifest.json` による手動保全（`RESTORE_SEAL`）のみ**に統一する（※ 仕様・範囲の合意であり、G0 合格・G1 確認・着工・隔離試験・開放・本番配備の承認には代用しない） | 2026-12-13 19:36 JST 本会話ユーザー明示確定（V8 再監査 W0-01 確認: 推奨案） |
| **APR-27** | Wave 2 併存試験範囲 | 他プラグイン併存許可試験（`C-ALLOW`）の Wave 2 未解禁固定（`R11`） | 他プラグイン（`FuguSignShop`/`FuguCombat`/`FuguEnchantBridge`）との連携・併存許可は Wave 4（`B-233d`）の責務として明確分離し、**Wave 2 の完了条件は未証明併存の拒否証明（`C-DENY-OUTER` / `C-DENY-INNER`）までとし、`C-ALLOW` 併存許可試験および併存開放は未解禁のまま固定**する。これにより本番 `FuguBlocks-0.1.0-BLOCKS.jar` へ併存許可例外・バイパスを 1 行も置かないことを構造保証する（※ 仕様・範囲の合意であり、G0 合格・G1 確認・着工・隔離試験・開放・本番配備の承認には代用しない） | 2026-12-13 19:36 JST 本会話ユーザー明示確定（V8 再監査 R11 確認: 推奨案） |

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

Wave 2の停止・既存資産の保全運用は子設計書の独立再審査を優先して閉鎖維持。既存APRを追加承認とみなさず、静止保全・併存・開放を自動実行しない。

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

### Wave 2同期の参照（今回の非正本注記）
旧試行のパート・ACKは後続の別試行へ転用せず、ミラーの独立読戻し前は完了通知しない。[B-233b技術設計](B-233b-FUGU-BLOCKS-DESIGN.md)が現行提案の範囲。親設計への実装・開放承認を付与しない。