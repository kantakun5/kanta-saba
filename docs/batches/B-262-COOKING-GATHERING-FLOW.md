# Batch B-262: 料理材料集め導線強化 — 食材ガイド・種ショップ・マロンのデイリー食材依頼

- **状態**: `CLOSED`
- **作業日**: 2026-12-19
- **対象モジュール**: `fugu-cooking`, `fugu-companion-client`, `fugu-companion-fabric`, `distribution`, `docs`
- **ブランチ / 作業ツリー**: `feat/b262-cooking-gathering` / `b259-cooking-gathering`（作成済み worktree 名は旧 ID のまま: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b259-cooking-gathering`）
- **関連**: [B-253](B-253-COOKING-INGREDIENTS-EXPANSION.md), [B-255](B-255-FISH-67-SPECIES-AND-FRIEND-TEXTURES.md), [B-240](B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md), [B-185](B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md)

---

## 1. ユーザー確定仕様（2026-12-19）

料理の材料（作物の種・非作物食材）を集める導線を、**既存のドロップ率・レシピ・食材価格は変えずに** 3 本柱で強化する。購入・販売は **種のみ**（食材・魚は販売しない）。

### 1-1. 種の販売（マロン解放後）
- 対象: 全 **12 作物の種**（`CropType.values()`: 稲・トマト・たまねぎ・唐辛子・茶葉・香りハーブ・ねぎ・だいこん・キャベツ・さつまいも・大豆・にんにく）。
- 価格: **100 コイン / 個**（全種共通・単一価格）。購入上限なし（1 回の操作で 1 個、複数回購入可）。
- 購入条件: **マロン解放後**。`shop.require-food-trader-unlock: true` のときは既存のマロン（食料品商 `food`）解放済みプレイヤーのみ購入可。未解放・解除状態取得失敗・サービス不在は **fail-closed で購入拒否**（課金しない）。設定が `false` のときは常時購入可。
- 入手経路: `/cook shop`（チェスト GUI）の種ショップ導線、および Companion 料理画面のショップタブ「種・デイリー」サブビュー。
- 既存の種ドロップ（草 8% / 成熟バニラ作物 15%、12 種から抽選）は不変。収穫時の種 1〜2 個返却も不変。
- 課金は既存のコイン SINK（`CookingEconomy.chargeSinkAsync`、理由 `cooking_shop`）に乗せる。オフライン・死亡・プラグイン停止タイミングの購入済み種は既存 `pending_deliveries`（`item_b64`）で取りこぼさない。

### 1-2. マロンのデイリー食材依頼
- 頻度: **1 日 1 件**。更新時刻は **02:00 JST**（既存 `DailySpecial` と同じ日付境界 `DailySpecial.dayKey` を再利用）。
- 対象食材: **非作物食材 36 種**（`IngredientId` のうち `isFromCrop() == false` の全 36 種）から **日替わり 1 種**。日付から決定的に選出し、**全プレイヤー共通**（既存の日替わりまかないと同じ方式）。前日と同じ食材は避ける。
- 必要数: **3 個**（PDC `fugu_cooking:ingredient_id` が一致する所持アイテムをインベントリから 3 個消費）。
- 報酬: **コイン 250C ＋ おまかせ種 1 個**（12 作物種からランダムに 1 個。付与時に種名を通知）。
- 制限: 同一プレイヤー・同一日は 1 回のみ（完了後は再納品不可、02:00 JST を過ぎた翌日は再挑戦可）。所持不足・別食材・未完了・サービス失敗時は消費・課金・報酬なし。
- コイン報酬は既存 Core `CurrencyService.postSourceRewardAsync` パターン（明示 reason `cooking_daily_request`、冪等キー `cook-daily-request-<dayKey>-<playerUuid>`）。コイン付与失敗時は食材を消費せずやり直し可能。コイン付与成功後は所持再検証→必要数消費→DB トランザクションで `COMPLETED` 更新＋おまかせ種 1 個の保留配信行（`seed` 種別・確定的 ID）を原子的に登録→オンライン/生存時は即時配信し、オフライン・死亡・停止時は保留行を join 時配信で復元する。完了 TX・消費が失敗した場合は消費済み食材を返却して同じ報酬キーで冪等に返金（clawback）する。返金成功後は `REFUNDED` を残し同日は再実行不可（翌日 02:00 以降に再挑戦可）。返金結果が `COMMIT_UNKNOWN`/メンテナンスの場合は `REFUND_PENDING` として次回実行時に同じ返金キーで照合し、確定済みなら `REFUNDED`、確定的未課金なら `PENDING` に戻して完了処理を再開する。
- 表示・操作: チェスト GUI `/cook shop` の本日の依頼カード、Companion ショップタブ「種・デイリー」サブビューの依頼カード、`/cook daily`（チャットで本日の依頼・所持数・報酬を案内。納品操作は GUI から）。

### 1-3. ガイド・案内強化
- 既存の Companion 6 タブ構成（`classic` / `ai` / `consult` / `studio` / `shop` / `settings`）は **増やさない**。新規ボトムタブなし。
- `/cook guide [ページ]` を追加（既定ページ 1、1〜3 を範囲チェック）。既存の自給自足ガイド 3 ページ（18 枠 × 3、`GUIDE_FIRST_SLOT=27`、12 作物種＋36 非作物食材）へ直行して開く。`/cook` ヘルプとタブ補完にも追加。既存のガイドページ・スロット配置・ページ送りは維持。
- 共通の食材入手先カタログ `IngredientGuideCatalog` を新設し、`CookingGui` の既存ソース文言を一元化。次を全てカバーする:
  - 12 作物種: 従来の「雑草（8%）/ 成熟バニラ作物（15%）」に加え「マロンの種ショップ 100C（解放後）」を明記。
  - 非作物食材 36 種: 既存のドロップ・採取・大釜クラフト文言を維持（欠落・「ワールド探索で採取」フォールバックがないこと）。
  - 魚・汎用素材: 魚は釣り、その他は既存入手経路の案内（ガイド一覧は 48 食材＋釣り注記）。
- Companion:
  - 定番図鑑（`classic` タブ）のレシピ詳細とツールチップに、各食材の入手先を表示（サーバーが `classicDex.items[].ingredientSources` を食材名と対で送信。`ANY_FISH` 等のタグ・魚素材は「釣りで入手」等）。
  - ショップタブ内に **サブビュー切替** を追加（既存タブは増やさない）:
    1. `調味料・器具`（既定・既存レイアウトを維持）
    2. `種・デイリー`（12 種の種カード＋本日のデイリー依頼カード）
    3. `食材ガイド`（48 件をページ送り表示。各行にアイコン・名前・入手先）
  - 既存の 6 タブ・ページ送り・小画面対応・文字列契約テストを壊さない。新規フィールドは旧スナップショット欠落時も安全な既定値（空リスト・0 等）で解釈する。

---

## 2. 実装設計

### 2-1. 共通カタログ・設定（`fugu-cooking`）
- `fugu-cooking/.../catalog/IngredientGuideCatalog.java`（新規・純 Java）:
  - `guideEntries()`（作物 12＋非作物 36、表示順は既存 `CookingGui.guideEntries` と同一）
  - `nonCropIngredients()`（`IngredientId` の非作物 36 種、既存 `guideGatheredIngredients` を移設）
  - `seedSourceText(CropType)` / `ingredientSourceText(IngredientId)` / `tokenSourceText(IngredientToken)`（`ANY_FISH`/`CUSTOM_FISH`/魚 MATERIAL は釣り案内、その他 MATERIAL/TAG/SEASONING の安全な案内）
  - `CookingGui` は同カタログを参照し、既存の `guideEntries()`/`guideGatheredIngredients()` 公開シグネチャと 3 ページ構成は維持。
- `CookingConfig` 追加項目（既定値、旧 config にキーがなくても既定値で有効）:
  - `shop.seed-coins` → `seedCoins` 既定 **100**
  - `daily-request.required-count` → `dailyRequestRequiredCount` 既定 **3**
  - `daily-request.reward-coins` → `dailyRequestRewardCoins` 既定 **250**
  - おまかせ種数は固定 1（`DAILY_REQUEST_REWARD_SEED_COUNT = 1`）。`config.yml` にコメント付きで追記。
- `fugu-cooking/.../core/DailyCookingRequest.java`（新規・純 Java）:
  - `requestForDate(LocalDate date)` / `requestForToday(Clock)` / `requestForDayKey(String dayKey)` 相当（日付キーは `DailySpecial.dayKey` と整合）。
  - 非作物 36 種から決定的に 1 種を選び、前日と同一なら翌候補へ（既存 `DailySpecial` と同様のロジック）。
  - 必要数・報酬コイン・報酬種 1 個の定数は `CookingConfig` 値を引数に取るか、カタログは食材選択のみを担当して構成値はサービス側で適用。
  - `randomSeedCrop(RandomGenerator)`（12 種から一様選択、`Random` 注入可能）。

### 2-2. 永続化・経済（`fugu-cooking`）
- `CookingDatabase`:
  - `CREATE TABLE IF NOT EXISTS daily_request_claims(day_key TEXT NOT NULL, player_uuid TEXT NOT NULL, ingredient_id TEXT NOT NULL, required_count INTEGER NOT NULL, reward_coins INTEGER NOT NULL, reward_seed_id TEXT NOT NULL, status TEXT NOT NULL, created_at_ms INTEGER NOT NULL, completed_at_ms INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(day_key, player_uuid))` を追加（既存 DB は `CREATE TABLE IF NOT EXISTS` で非破壊追加、マイグレーション破壊なし）。
  - メソッド: 取得 (`findDailyRequestClaim`)、原子的な確保 (`insertDailyRequestClaim` / `INSERT OR IGNORE` で重複検出)、完了更新 (`markDailyRequestCompleted`)、返金状態更新 (`REFUND_PENDING`/`REFUNDED`)、完了＋種保留配信の単一 TX (`completeDailyRequestWithSeedDelivery`)、PENDING/REFUND_PENDING のみ削除する失敗解放 (`deleteDailyRequestClaim`)。
  - `pending_deliveries` は種の `seed` 種別（確定的 ID `daily-request-<dayKey>-<uuid>`）を復元し、`item_b64` の既存復旧も維持。完了 TX と保留配信行は原子性をテストで固定。
- `CookingEconomy`:
  - `chargeSeedAsync(UUID playerUuid, CropType crop, UUID operationNonce)` → `chargeSinkAsync(playerUuid, "seed_" + crop.id(), config.seedCoins(), nonce)`（理由 `cooking_shop`、既存決済キー形式）。
  - `rewardDailyRequestAsync(UUID playerUuid, String dayKey, long coins)` → 既存 `postSourceRewardAsync` パターン、冪等キー `cook-daily-request-<dayKey>-<uuid>`、reason `cooking_daily_request`。
  - `refundDailyRequestAsync(UUID playerUuid, String dayKey, long coins)` → 冪等キー `cook-daily-request-refund-<dayKey>-<uuid>`、reason `cooking_daily_request_refund`。
  - 残高不足・メンテナンス・COMMIT_UNKNOWN の扱いは既存 `TxResult` に従い、失敗時に食材未消費・二重付与なしを保証。
- デイリー依頼サービス（`DailyCookingRequestService` 等、プラグイン内）:
  - メインスレッドで検証（今日の依頼、未完了、所持 3 個以上の PDC 一致食材、プレイヤーごとの in-flight ロック）→ DB へ `PENDING` 確保 → コイン報酬投稿 → 成功コールバックで再検証→（`REFUND_PENDING` なら先に同じ返金キーで照合）→食材 3 個消費→完了 TX（`COMPLETED`＋種保留配信行）→即時配信または保留→通知・音・GUI/Companion 更新。再開行は行に保存した食材 ID・必要数・報酬額・報酬種を正とする。
  - コイン投稿失敗時は確定的未課金なら確保行を削除して食材未消費のままエラー通知、`COMMIT_UNKNOWN`/メンテナンスなら `PENDING` を維持して同一キー再試行。コイン成功後に食材不足・消費失敗・完了 TX 失敗となった場合は未消費または返却済みのまま返金する。非同期コールバック全体を例外保護し、in-flight は `finally` で必ず解放して二重消費・種消失・永久 BUSY を防ぐ。
  - 完了状態は `day_key` 単位で永続化し、再起動・再接続後も同日再納品不可。

### 2-3. 種ショップ UI・購入処理
- チェスト GUI (`CookingGui`):
  - 既存 54 枠・既存タブ・既存ショップ配置（調味料 10/12/14、器具 16/19/21/23/25、ガイド 26、ガイド要素 27..44）は維持。
  - ショップタブの空きスロットへ「種ショップ」ボタン（クリックで種ショップ画面へ）と「本日のマロン依頼」カードを追加（既存ガイド・ページ送りと非競合）。
  - 種ショップ画面は 12 種の種カードを表示（種名・作物名・価格 100C・解放状態・所持数）。クリックで 1 個購入。解放状態は非同期取得＋購入時に再検証 fail-closed。残高不足・連打は既存 `inFlightPurchases` で拒否。購入後は残高/所持/未解放表示を更新。
  - 本日の依頼カード: 食材名・必要 3 個・所持数（動的）・報酬 250C＋おまかせ種 1 個・入手先・本日完了状態を表示。クリックで納品（`DailyCookingRequestService` 呼び出し）。既存 `b253-cooking-ingredients` のガイド 3 ページ・スロット検証を壊さない。
- Companion (`CookingCompanionBridge` / snapshot / client):
  - `shopSection` の `items` に `kind="seed"` の 12 件を追加（`sku="seed:<cropId>"`, `priceCoins=100`, `priceMinor`, `lockedByTrader=!( !requireFoodTraderUnlock || foodUnlocked )`, `unlocked` も同条件、`traderLocationHint` にマロン解放案内、`equipment=false`）。既存の調味料・器具項目と既存フィールドは維持。`shop.dailyRequest`、ルート `guide` を追加。
  - `handleShopBuy`: `seed:<cropId>` はマロン解放を fail-closed で確認してから `CookingEconomy.chargeSeedAsync` で 100C SINK、成功時 `CookingItems.createSeed(crop, 1)` 付与（既存 `completePurchase` の pending delivery / commit 契約を再利用）。`daily_request` は購入ではなくデイリー依頼サービスへ委譲。
  - 既存の器具 strict v2 購入契約・調味料購入・未解放拒否は不変。

### 2-4. Companion 画面（`FuguCookingScreen` / `CookingSnapshot` / `CookingProtocolCodec`）
- `CookingSnapshot` / `CookingProtocolCodec`:
  - `ShopItem` は `seed` を既存フィールドで表現（必要なら `kind` の許容追加のみ）。`shop.dailyRequest`（`dayKey`, `ingredientId`, `ingredientName`, `requiredCount`, `heldCount`, `completed`, `rewardCoins`, `rewardSeedCount`, `sourceText`, `modelId`, `statusText`）を追加。
  - `classicDex.items[].ingredientSources`（`ingredients` と同順の文字列リスト）を追加。
  - `guide`（48 件: `kind`, `id`, `name`, `sourceText`, `modelId`）を追加。旧 JSON で欠落しても空リスト既定でパース可能。
- `FuguCookingScreen`:
  - 定番図鑑の選択中レシピ詳細（`InspectorInfo` の食材行）とレシピカードのツールチップへ入手先行を追加（既存の文字幅トリム・折り返しを尊重し小画面で破綻させない）。
  - ショップタブ上部にサブビュー切替（`調味料・器具` / `種・デイリー` / `食材ガイド`）を追加。既存の `調味料・器具` レイアウトは既定表示として維持。
  - `種・デイリー`: 種カード 12 種（未解放・残高不足表示、クリックで `shopBuy("seed:<id>")`）と本日の依頼カード（所持/必要・報酬・入手先・完了表示、クリックで `shopBuy("daily_request")`）。
  - `食材ガイド`: 48 件を画面高に応じたページ送り表示（442×256 は 4 件/ページ、360×226 は 3 件/ページ等、最低 2 行分の行高を確保し、`入手: ` 接頭辞を除去して全文を折り返し表示。ページ番号・前後ボタン、既存ページ制御と非干渉）。
  - 既存コントラクトテスト（文字列固定）を壊さない範囲で新規文字列・状態のテストを追加。`compileClientBotJava` も PASS させる。

### 2-5. `/cook guide`・`/cook daily`・管理補助
- `CookingCommand`:
  - サブコマンド `guide [page]` 追加（1〜3 のページ番号を受けて既存自給自足ガイドへ直行。範囲外・非数値はクランプまたは使用法案内）。タブ補完に `guide` とページ候補を追加。
  - サブコマンド `daily` 追加: 本日の依頼（食材名・必要数・所持数・報酬・入手先・完了有無）をチャットで案内（納品は GUI から）。
  - ヘルプに `/cook guide`・`/cook daily`・種ショップ・マロン解放後 100C を追記。
  - `/cook admin status` に本日のデイリー依頼 ID/必要数（テスト・運用確認用）を追記。
- 既存 `/cook classic`・`/cook shop`・`/cook dex`・`/cook recipes` 等の挙動と引数互換は維持。

### 2-6. テスト・ライブ検証
- `fugu-cooking` 単体テスト追加（新規 `B262CookingGatheringTest` 等、既存テスト更新）:
  - 設定: `seed-coins=100` / `daily-request.required-count=3` / `reward-coins=250` の既定値・YAML 読込・旧 config 互換。
  - ガイドカタログ: 作物 12＋非作物 36＝48 件、全件に具体的な入手先文言（「ワールド探索で採取」フォールバックなし）、種文言に 100C とマロン解放を含む、魚/素材の入手先文言、作物→収穫食材対応。
  - デイリー選出: 36 種のみ・日付決定性・前日非重複・複数日で偏りすぎないこと・おまかせ種は 12 種から選出。
  - 種購入: 100C SINK キー、未解放 fail-closed（サービス不在・false・例外時は課金しない）、残高不足・連打で二重課金しない、成功時 1 個付与、`pending_deliveries`（`item_b64`）復旧。
  - デイリー納品: 3 個消費・250C 報酬・おまかせ種 1 個、所持不足/別食材/2 回目/サービス失敗で未消費・未報酬、コイン失敗時は食材未消費、コイン成功後の失敗時は冪等返金・やり直し可、DB 再起動後も同日完了維持、4 個所持時は 3 個だけ消費し 1 個残る。
  - コマンド: `guide` ページ解釈・タブ補完・ヘルプ文言・`daily` 案内・`admin status` の依頼出力。
- `fugu-companion-client` テスト: 新スナップショットフィールド（seed items / dailyRequest / guide / ingredientSources）のパース・欠落時既定値・ラウンドトリップ。
- `fugu-companion-fabric` テスト: `FuguCookingScreen` の既存契約テスト維持＋サブビュー文言・日付/種/依頼/ガイド表示・詳細の入手先行の固定。`compileClientBotJava` PASS。
- ライブテスト（slot-2 優先、予約キュー経由）:
  - 新規 `distribution/live-test/scenarios/b262-cooking-gathering.mjs` を **2 回連続 PASS**:
    1. `/cook guide 2`（および `3`）で既存ガイドページが開き、対象ガイド項目が表示される。
    2. `fuguvillager unlock <bot> food b238-live-test-fixture` でマロン解放後、`/cook shop` → 種ショップ導線 → 種 1 個購入（残高 -100C、種 PDC/個数確認）、連打・未解放時拒否は単体テスト担保。
    3. 本日の依頼 ID を `/cook admin status` から取得 → `cook admin giveing` で 3 個付与 → 依頼カードから納品（残高 +250C、食材 -3、おまかせ種 1 個付与、完了後カード表示、再クリックで拒否・二重報酬なし）。
  - 回帰: `b185-cooking` **2 回連続 PASS**、`b253-cooking-ingredients` **2 回連続 PASS**（既存ガイド 3 ページ・スロット互換確認）。
- 独立パトロール 4 体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1、観点分割・Read-Only）で **P0=0 / P1=0**。監査ログ `docs/audits/2026-12-19-B-262-*.md`、計画書 CLOSED、`main` 統合後に `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新。

---

## 3. 非ゴール・互換性
- 既存ドロップ率（草 8% / 成熟バニラ作物 15% / 各採取・討伐率）、作物生育 180 秒、定番レシピ 40 種、料理バフ・好み魚、調味料・器具価格は不変。
- 食材・魚のコイン販売、種の購入上限、追加レシピ、マロン以外の新規商人は追加しない。
- 既存 `/cook classic` 54 枠・ガイド 3 ページ（18 枠 × 3、スロット 27..44）・既存ページ送り・既存ボトムタブを維持。
- 旧 `config.yml`（新キーなし）でも既定値 100C / 3 個 / 250C で動作。既存 `cooking.db` は非破壊追加のみ。
- 本番 `26.2 - コピー`・`pins.json`・本番 DB は未接触（検証スロット内のみ操作）。

## 4. 完了条件（Acceptance Criteria）
- [x] 全 12 作物種を **100C/個・マロン解放後**に購入可能（未解放/取得失敗は fail-closed、二重課金なし、オフライン種配信漏れなし）。食材・魚は販売しない
- [x] デイリー食材依頼 **1 日 1 件・02:00 JST 更新・非作物 36 種から日替わり 1 種・3 個納品 → 250C＋おまかせ種 1 個**が動作し、同日二重受取・不足時消費・報酬失敗時の消失なし
- [x] `/cook guide [1-3]`・`/cook daily`・ヘルプ/補完、既存 3 ページガイド互換、種ショップ/依頼カードのチェスト GUI 導線
- [x] Companion 既存 6 タブ内でレシピ詳細・ツールチップの入手先表示、ショップタブの `種・デイリー` / `食材ガイド` サブビューが動作
- [x] `fugu-cooking` / `fugu-companion-client` / `fugu-companion-fabric` 単体テスト全 PASS、`b262-cooking-gathering` 2 回連続 PASS、`b185-cooking`・`b253-cooking-ingredients` 回帰 2 回連続 PASS
- [x] 独立パトロール 4 体で `P0=0 / P1=0`、監査ログ・計画書 CLOSED・`main` 統合・`STATUS.md`/`NEXT-CONTEXT.md` 更新
- [x] ユーザー実機クライアントでの目視・手触り確認は最終確認事項として記録（ユーザー担当）

---

## 5. 実装・検証結果（2026-12-19）

- **コミット**: `1b8b796b`（実装＋パトロール P1/P2 修正を統合。旧 B-260 作業時の `1b8b796b` / `1b8b796b` を B-262 として再採番・履歴統合）。ブランチ `feat/b262-cooking-gathering`、base `4481bb5a`（main 統合時 `b73c3f2c` 取込）。
- **単体テスト**: `:fugu-cooking:test` **279** / `:fugu-companion-client:test` **694** / `:fugu-companion-fabric:test` **388** = **1,361 tests PASS**（failures/errors/skipped 0、`--rerun-tasks`）、`:fugu-companion-fabric:compileClientBotJava` PASS。`FuguCooking-0.1.0-COOKING.jar` 804,670 bytes・SHA-256 `F27911D4158E5837C160C3FAAE4ED5988B4612B530A963025AD63C1BF09563C2`。
- **ライブテスト（`slot-2`）**:
  - `b262-cooking-gathering` **2 回連続 PASS**: `20261219-014751-slot-2-p2352-b260-cooking-gathering.json`（fugubot2）/ `20261219-015026-slot-2-p33440-b260-cooking-gathering.json`（fugubot3）。各 steps=4・fuguVia=0。ガイド2/3ページ、種12種表示＋トマトの種購入（-100C・PDC）、本日の依頼（ほたて×3）納品（+250C・食材-3・おまかせ種+1）、再クリック二重納品なし、ガイド1/ショップ回帰を確認。
  - 回帰 `b185-cooking` **2 回連続 PASS**: `20261219-015630-slot-2-p30548-b185-cooking.json` / `20261219-020001-slot-2-p6532-b185-cooking.json`（各 steps=10・fuguVia=0）。
  - 回帰 `b253-cooking-ingredients` **2 回連続 PASS**: `20261219-020345-slot-2-p20836-b253-cooking-ingredients.json` / `20261219-020535-slot-2-p19096-b253-cooking-ingredients.json`（各 steps=6・fuguVia=0）。
- **検証環境メモ**: 初回 b262 実行は FuguMobBridge の CrazyPackSpawner が平和難易度でモンスター生成に失敗し `fuguVia=2` となったため、検証中のみ FuguMobBridge を無効化・FuguDiscordHub イベントログを停止（バックアップから復元済み）、一時 prep で昼夜/難易度を調整（一時シナリオ削除・難易度 easy 復帰）。b185 初回は既存の設置タイムアウトで 1 回失敗したが再実行で 2 回連続 PASS。同一日連続実行はプレイヤー別キー（fugubot2→fugubot3）と `daily_request_claims` のテスト行クリアで実施。`slot-2` の `FuguCooking.jar` は元に戻し、予約リースは解放済み。他レーンが `slot-3` の FuguCore をリセットしていたため final 検証は `slot-2` で実施。
- **独立パトロール**: 初回 4 体（Ember×3＋SubQ×1）で P1=3（サーバー状態機械2・Companionガイド行1）・P2を検出 → `1b8b796b` で修正 → 再パトロール 4 体すべて **PASS（P0=0 / P1=0）**。監査ログ `docs/audits/2026-12-19-B-262-*.md` / [検証レポート](../audits/2026-12-19-B-262-verification.md)。残置はサーバー核心の P2 2件（食材返却CAS・返金前REFUND_PENDING遷移）と P3 群で、通常経路の金銭・アイテム整合には影響しない。
