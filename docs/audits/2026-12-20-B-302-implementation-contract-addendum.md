# B-302 実装契約追補 — 監査返却（保留）・独立パトロール D・ユーザー再確認への回答

- 状態: **計画・着工保留（再監査 GO 待ち）**。本文書は監査返却 `blocked` と独立パトロール D の指摘、および追加ユーザー確認への実装契約上の回答。監査 GO（P0/P1=0）まで実装・起動・検証スロット操作・配備を開始しない。
- 日付: 2026-12-20
- 基準: `docs/batches/B-302-MINION-OVERHAUL.md`（R3 版 `20EEC36F…`＋R5/R6 整合編集）＋ `docs/audits/2026-12-20-minion-overhaul-analysis-and-design.md`（R3 版 `BFDCF97A…`）＋本追補（R4/R5/R6 回答が優先）。食い違う場合はより厳しい側（安全側）を採る。旧 SHA `EBB7709B…`/`A851950E…` は履歴。
- 監査履歴: 06:46版（3b329fbf）は保留案保存のみ、未返却。改番してblockedで返却した689d3c5bとは別。06:55版は照合不一致で未着手。
- 独立パトロール: `docs/audits/2026-12-20-B-302-plan-patrol-4-{A,B,C}-r4.md` および `docs/audits/2026-12-20-B-302-plan-patrol-4-D.md`（旧版 D）。R4 版 D の指摘は本追補 R6 で解消。

---

## 0. 追加ユーザー確認（2026-12-20）

| 論点 | 確定内容 |
|---|---|
| A 実設定の money=0 | **上流既定の金額を明示設定して Core 徴収する**。`distribution/configs/axminions/minions/*.yml`（seller を除く 7 種）の Lv2〜10 の `upgrades.<lv>.requirements.money` を `1,000 / 3,000 / 10,000 / 20,000 / 50,000 / 150,000 / 500,000 / 1,000,000 / 5,000,000`（各ミニオン合計 6,734,000 ふぐコイン）へ変更する。現行配備は全 0 円なので、これは明示的な仕様変更。 |
| F 日次上限の数え方 | **base XP で 500/人/日**。既存のメイン +20% / サブ 50% 適用後の実付与は最大 600（メイン）／250（サブ）。 |
| F 付与条件 | **自動売却の ON/OFF・チェスト接続・売却成否と独立**。5 分ごとの観測で、seller を除く全配置ミニオンのアクション増分を対象。 |
| A 不確定時 | **保留・隔離で保持**。自動返金・自動再課金・記録削除をしない。照合・再適用で解決。 |
| 受取・育成の対象（監査記録の本人決定 05:50 JST） | **対応 Companion かつ既存の売却権限 `fugu.minion.sell` が有効なプレイヤーに限定**。バニラ `/menu` は既存の状態表示のみ。非対応・権限なしは理由と必要条件を案内し、取得済み/未取得の権利を消さない。売却運用・管理者権限・既存コマンドを広げない。 |

---

## 1. 監査返却・パトロール指摘の対応表

| 指摘 | 対応（本追補の節） |
|---|---|
| 監査 A: 個体同一性・設置世代・Core 確定と Ax 永続反映・ネイティブ停止の証明 | §3.1（DB 行 id + 設置世代 + 永続読戻し、ネイティブ停止の実効確認） |
| 監査 B: 耐久な受取権と引渡し確認（カウンタ加算では不可） | §3.2（Core メールボックス entitlements で発行、新規 Core 読取 API で FULFILLED_PROVEN 確認後に消費） |
| 監査 F: 個体世代・帰属日・上限予約/消費・受理日ずれ | §3.3（イベント固定の pending 予約、受理日照会 API、境界ルール、停止条件） |
| 監査 D: 一度限りの結び付け、対応 Companion・売却権限、バニラ非表示 | §3.5 |
| 監査 C: 既存設定・翻訳の全上書き禁止、ケース単位固定、JAR と実体比較 | §3.4 |
| 監査 G: ケースID・SHA・環境・skip を PASS に含めない、2 回連続、別承認 | §3.6 |
| パトロール D P0-1: 実設定 money=0 | §0・§3.1・§3.4（上流既定値を明示設定・起動時検証） |
| パトロール D P1-1: 冪等キーがレベル遷移を含まない | §3.1（intentId 単位の固定キー、遷移ごとに別キー） |
| パトロール D P1-2: 受取のクラッシュ窓 | §3.2（耐久 intent + Core entitlement + 引渡し確認で消費） |
| パトロール D P1-3: XP 冪等・digest・受理日 | §3.3 |
| パトロール D P1-4: 新規台帳のバックアップ分類 | §3.7 |
| パトロール D P1-5: ネイティブ無効化の確定手段 | §3.1 |
| パトロール D P1-6: 実機検証マトリクス | §3.6 |
| パトロール D P2/P3 群 | §3.1〜§3.8 に反映（権限表・状態機械・定数テスト・文言・近似明記 等） |

---

## 3.1 A: アップグレード徴収・個体同一性・永続読戻し

### 3.1.1 個体 ID と設置世代（AxMinions 1.0.20 の実構造に基づく）
- AxMinions H2 の `axminions_minions` は `id INT AUTO_INCREMENT PRIMARY KEY` と `location_id` を持ち、保存は `MERGE INTO axminions_minions(...) KEY(location_id)`（既存行更新では `id` を保持）、撤去は `DELETE ... WHERE location_id=?`（再設置で新しい `id` が採番される）。この `id` を **個体 ID** とする。
- 設置世代は FuguMinionBridge が `PreMinionPlaceEvent`（MONITOR・cancel 無視）で対象座標の世代を +1 し、耐久状態ファイルへ保存する。個体同一性は `(individualId=axminions_minions.id, generation, world, x, y, z, locationId, ownerUUID, typeId)` の組で判定する。どれか 1 つでも不一致・読み取れない場合は「同一個体」とみなさない（アップグレード・徴収を開始しない／保留）。
- **耐久読取プローブ `AxMinionDurabilityProbe`（FuguMinionBridge 内、read-only）**:
  - AxMinions `DataHandler` 実体 `H2DataHandler` の非公開 `dataSource`（HikariDataSource）へリフレクションで接続を取得し、`SELECT id, level, actions, owner_id, type_id, location_id FROM axminions_minions WHERE location_id=?` のみを実行する（書込みは AxMinions 公開 API `saveMinion` 経由のみ）。
  - リフレクション・接続・SQL・行不在・型不一致はすべて「読取不能（unknown）」として fail-closed。AxMinions JAR の実 SHA-256 / バージョンがピン（1.0.20-all.jar）と一致しない場合も読取不能として機能 OFF。
  - 読取は非同期スレッドのみ（メインスレッドで DB 待ちしない）。結果はメインスレッドへ戻す。
  - このプローブは隔離スロットで `saveMinion` → SELECT 読戻しの往復一致を実測確認してから有効化する（§5 V-1）。未確認の間は A 機能・B 機能を OFF。

### 3.1.2 ネイティブアップグレードの停止（多層・実効確認）
1. 起動時に fail-closed 独自 `EconomyIntegration` を `AxMinionsAPI.getINSTANCE().getIntegrations().register(...)` し、**`getEconomyIntegration()` が登録したインスタンスと同一であることを起動時および各操作前に確認**する。`getBalance` は常に 0.0、`giveBalance`/`takeBalance` は no-op（FINE ログ）。不一致・登録不能・例外は A/B 機能を OFF にしパネルへ理由表示。
2. すべての種・Lv2〜10 で `requirements.money > 0`（§0）とするため、ネイティブアップグレードの残高判定（`getBalance() < money`）は必ず失敗する。隔離スロットで「ネイティブ GUI クリックで Lv が上がらない・残高/アイテム/統計が変化しない」ことを実測確認する（§5 V-2）。`gui.items.upgrade` の非表示は補助（設定自動更新で復活し得るため根拠にしない）。
3. 実行時セルフチェック: 条件不一致なら A 機能（Fugu 課金・アップグレード）を停止し、未完了 intent は保留のまま（勝手に削除・再課金しない）。

### 3.1.3 徴収・適用の状態機械（`plugins/FuguMinionBridge/upgrades/<intentId>.json`）
- intentId = ランダム UUID。`IdempotencyKey = "minion-upgrade-" + intentId`（起動後も再生成しない。同一ミニオンの別遷移・別試行は別 intentId＝別キー）。
- 保存項目（書込み前に全項目固定・SHA-256 payloadHash 付き・一時ファイル＋fsync＋原子的置換）: intentId, key, playerUUID, individualId, generation, location(world,x,y,z), locationId, typeId, fromLevel, toLevel, moneyMinor, currencyId, scale, requiredActions, observedActions, state, createdAt, updatedAt, attemptCount, lastErrorOrNull。
- 状態:
  - `PREPARED`（耐久保存済み・未送信） → 送信時に `CHARGING`。
  - `CHARGING`（Core `postSinkChargeAsync` 送信済み） → OK かつ COMMITTED 確認で `COMMITTED`。確定失敗（残高不足・検証失敗等で未課金が証明できるもの）は `FAILED_DEFINITE`（レベル変更なし・終端ログ保存）。不明（例外・タイムアウト・UNKNOWN）は `CHARGING` のまま照合待ち（同一キー再送なし・lookup のみ）。
  - `COMMITTED`（Core で引き落とし確定） → 適用直前にメインスレッドで「同一 individualId/generation/owner/type/location・レベル==fromLevel・actions 要件充足・必要なら他 intent 不在」を再検証。不一致は `QUARANTINED_MISMATCH`（自動返金・再課金・削除なし）。
  - 検証一致 → `minion.setLevel(toLevel)`、`minion.markDirty()`、非同期で `DataHandler.saveMinion(minion)` を呼び、§3.1.1 プローブで「同一 id・同一 location_id・owner/type 一致・level == toLevel」を読戻し確認できるまで `APPLIED_PENDING_VERIFY`（成功通知はまだ出さない）。確認できたら `APPLIED_VERIFIED`（終端。成功通知 1 行＋監査ログ保存後に intent 削除、削除失敗は再試行）。
  - 読戻し不能・不一致は `APPLIED_PENDING_VERIFY` で保持（lookup/再読戻しを継続。勝手に再適用しない）。`QUARANTINED_*` は人による確認対象として保持し、パネル/ログに明示（自動処理なし）。
- 起動時・定期復旧: 全 intent を読み、`PREPARED` は未送信のまま（送信前に前提再検証）、`CHARGING`/`COMMITTED`/`APPLIED_PENDING_VERIFY` は Core lookup（`lookupSinkChargeAsync`）とプローブ読戻しで状態を進める。`lookup` が NOT_FOUND/UNKNOWN/UNAVAILABLE の間は保留（キー不変・新規発行なし・再課金なし）。`CONTRADICTORY/PAYLOAD_MISMATCH/CORRUPT` は `QUARANTINED`。
- 連打・並行: `(playerUUID, individualId)` と `(individualId)` の in-flight 集合＋耐久 intent の存在でロック。2 つ目の intent 作成を拒否。in-flight は耐久記録・復旧の代替にしない。
- 金額変換: `currency-scale`（0..9 のみ）で major→minor 厳密整数（端数・負値・範囲外は拒否）。表示額は intent に固定し、実行時に再計算しない（不一致なら拒否）。
- 不確定・隔離の運用: 自動返金なし。`/menu` パネルとログで保留/隔離件数を表示し、管理者は `plugins/FuguMinionBridge/upgrades/` の intent と Core 照会結果を根拠に手動解決する手順を `docs/ops/MINION-OPERATIONS.md`（新設）に記載（管理コマンドの新設・権限拡大はしない）。

### 3.1.4 要件判定
- `nextLevel = level + 1`、`hasReachedMaxLevel(minion)` または `nextLevel > 10` は対象外。
- `requiredMoneyMajor = minion.getType().getDouble("requirements.money", nextLevel)`、`requiredActions = minion.getType().getDouble("requirements.actions", nextLevel)`（AxMinions と同一呼び出し）。`getActionAmount() < requiredActions` は拒否。
- 全 7 種・全 Lv2〜10 で `requirements.money` が上記階段と一致することを FuguMinionBridge 起動時セルフチェック＋単体テストで検証（0 以下・欠落は A 機能 OFF）。

---

## 3.2 B: マイルストーン報酬 — Core メールボックス発行＋引渡し証明

### 3.2.1 方式（カウンタ先行加算を廃止）
- ミニオンアイテムは Fugu が直接インベントリへ入れない。**Core の報酬オペレーション（`OperationService.executeReward`、sourceAmount 0）で耐久な AVAILABLE entitlement（メールボックス）として発行**し、プレイヤーは既存の Core メールボックス受取フロー（`/menu` 郵便 or `/fugu mailbox`）で受け取る。消費（受取済み確定）は **Core の引渡し証明が `FULFILLED_PROVEN` を返したときだけ**行う。
- 表示名→AxMinions type ID の明示マップ（自動変換・推測禁止）: `Miner→miner` / `Lumberjack→lumber` / `Farmer→farmer` / `Fisher→fisher` / `Crafter→crafter` / `Collector→collector` / `Slayer→slayer`。`seller` と未知 ID は拒否。アイテムは `MinionTypes.valueOf(typeId)` → `getItem(1, 0L, 0L)` で生成（PDC `Keys.MINION_TYPE=typeId`, `Keys.LEVEL=1`, `Keys.STATISTICS=0`, `Keys.CHARGE=0`）。GO 前に隔離環境でアイテムが配置可能・Lv1/actions0 であることを確認（§5 V-3）。

### 3.2.2 Core 読取 API 追加（引渡し確認手段）
- 対象モジュールに `fugu-core-api`, `fugu-core-paper`, `fugu-core-plugin` を追加（read-only 照会 API と実装・テストのみ。既存契約・挙動は変更しない）。
- `EntitlementService` に default で `UNSUPPORTED` を返す照会を追加:
  - 入力: `EntitlementDeliveryLookupRequest(EntitlementId entitlementId, PlayerId ownerPlayerId, ControlContext controlContext)`。
  - 出力: `EntitlementDeliveryLookupResult(FuguErrorCode errorCode, DeliveryProofStatus proofStatus, EntitlementStatus entitlementStatusOrNull, String claimAttemptIdOrNull, String detailOrNull)`。`proofStatus` は `OperationInspectionResult.DeliveryProofStatus` を再利用（`FULFILLED_PROVEN` / `FULFILLED_AWAITING_JOURNAL_CONFIRM` / `CLAIM_IN_PROGRESS` / `UNCLAIMED_AVAILABLE` / `CLAIM_QUARANTINED` / `FULFILLED_UNPROVEN_ANOMALY` / `CANCELLED_OR_EXPIRED` / `DELIVERY_LOOKUP_UNAVAILABLE`）。
  - 実装: Core の既存 axis-2 判定ロジック（`OperationCoordinator` の delivery 判定）を共通ヘルパーへ抽出し、`inspectOperationByIdempotencyKeyAsync` と同一意味論で実装する。所有者不一致・entitlement 不在・読み取り不能は成功に畳まず、エラー/隔離側へ倒す。claim-proof journal は `ClaimProofJournalReader` を用い、参照実装と同じ整合条件（attempt/entitlement/operation/player/payloadSha/saveGen/savedDatSha）を確認する。
  - 登録は既存 `EntitlementServiceRegistrar` の実体に実装を載せる（新規サービス登録・権限拡大なし）。

### 3.2.3 Fugu 側の請求権状態機械（`plugins/FuguMinionBridge/milestones/<claimId>.json`）
- 達成数 = `floor(min(7職レベル)/10)`（0..10）。FuguLife 未接続・プロフィール取得失敗は「未確認」（0 扱い・失効扱いにしない。新規請求を停止し既存権利は保持）。
- 1 プレイヤーにつき未終端 claim は最大 1 件。`reservedOrDeliveredCount = DELIVERED_CONFIRMED 件数 + 未終端 claim 件数` が達成数未満のときだけ新規請求可。
- 請求（`INTENT`）: オンライン・`fugu.minion.sell` あり・対応 Companion・typeId 許可リスト・予算内を確認 → `claimId`・`milestoneCount=reservedOrDeliveredCount+1`・typeId・アイテム payload（Core `EntitlementItemPayload` の正規形式に合わせた `item_b64` 付き JSON。Core 検証器の往復一致を単体＋隔離で確認）・reward idempotency key（`"minion-milestone-" + claimId`、固定）を耐久保存（fsync）。
- 発行（`ISSUED`）: 非同期スレッドから Core `executeReward`（sourceAmount 0、entitlementType 固定値、上記キー・payload）を 1 回呼ぶ。結果 OK/COMMITTED → entitlementId/operationId を記録し `ISSUED`。同キー再呼び出しは同一結果（IDEMPOTENCY_CONFLICT は QUARANTINE）。確定失敗は `FAILED_DEFINITE`（権利未消費・端末ログ）。例外・タイムアウト・不明は `INTENT`/`ISSUED` 保持（同一キーのみ再照会・再実行、新キー発行なし）。
- 受取待ち（`ISSUED`）: パネルに「郵便に届いています。`/menu` の郵便から受け取ってください」と表示。同じプレイヤーの追加請求は不可（1 件上限）。
- 確認（`ISSUED` → `DELIVERED_CONFIRMED`）: `EntitlementService.lookupDelivery` を周期的（パネル inspect 時・5 分周期・ログイン時）に照会し、`FULFILLED_PROVEN` のときだけ消費を確定（耐久保存）。`FULFILLED_AWAITING_JOURNAL_CONFIRM`/`CLAIM_IN_PROGRESS`/`UNCLAIMED_AVAILABLE` は保留（権利未消費）、`FULFILLED_UNPROVEN_ANOMALY`/`CLAIM_QUARANTINED`/MISMATCH は `QUARANTINED`（再発行・消費・削除なし）、`DELIVERY_LOOKUP_UNAVAILABLE`/例外は保留、`CANCELLED_OR_EXPIRED` は `QUARANTINED`（運用確認まで自動再発行しない）。
- 既存の受取済み件数・進行中 claim はファイルから復元。破損・欠落・復元不明は空から再開せず全請求を停止（fail-closed）、既存権利のファイルはバックアップから復旧可能。
- 受取連打・並行: プレイヤー単位 in-flight ロック＋claim ファイル存在チェック。二重請求・二重発行なし。

---

## 3.3 F: 生活職 XP — 予約・帰属日・冪等の耐久設計

### 3.3.1 追加契約（fugu-life / core-api 任意照会）
- `fugu-life`: 価格・ソース登録は監査修正版のとおり（`fugu_minions`、6 actionKey、`unitBaseXp=1`/`unitBaseMinor=0`/`maxCount=500`/`{JOB_XP}` のみ）。加えて、受理日検証用の **read-only 照会**を提供する:
  - `LifeActivityAcceptanceQuery`（`fugu-core-api` の新規小インターフェース、`fugu-life` が ServicesManager 登録）: `Optional<AcceptanceReceipt> find(String sourceId, String operationId)` → `{canonicalParentId, jobId, actionKey, count, evidenceDigest, acceptedDayKey, parentStatus}`。`fugu-life` の SQLite へ単一リーダー経由で読み取り専用照会（書込みなし）。未実装/未登録/読取不能は `UNAVAILABLE`（付与停止側）。
- 親仕様: `("minion", "xp", 3)`（`RegisteredSourceRegistry` 登録）。components は `[ownerUUID, "<individualId>_<generation>", "<eventId先頭32hex>"]`（各要素 `[A-Za-z0-9._-]{1,64}`）。operationId は `minion-xp-<eventId>`（eventId=64hex、固定）。`evidenceVersion=1`。

### 3.3.2 イベント固定と耐久 pending（`plugins/FuguMinionBridge/life-xp/<eventId>.json`）
- 観測は 5 分ごと。ミニオンごとに `individualId`・`generation`・`owner`・`typeId`・`lastAction`・最終観測時刻を耐久状態に保持。`individualId` 不明・世代不一致・連続性不明（所有者/種類変更・action 減少・DB プローブ不能・置換）は基準のみ更新し付与しない。
- 初回観測は基準保存のみ。差分 `delta = currentAction - lastAction > 0` のとき:
  - `dayKey = MinionDay.dayKey(now)`（東京 02:00 区切り）。前回観測時刻と現在が別 dayKey をまたぐ場合、その差分は帰属日を判定できないため**付与せず**基準のみ更新（ログに `ambiguous_day_boundary`）。境界前 60 秒以内・境界まで 120 秒未満の送信は行わない。
  - その日の残枠（500 − 当日確定/予約済み base XP）から `count = min(delta, remaining)`。`count < 1` なら基準のみ更新（上限超は切り捨て・翌日繰越なし）。1 イベント `count <= 500`。
  - `eventId = SHA-256("minion-xp:v1|" + owner + "|" + individualId + "|" + generation + "|" + typeId + "|" + fromAction + "|" + toAction + "|" + count + "|" + dayKey + "|" + actionKey + "|" + job)`、`evidenceDigest = SHA-256("minion-xp-evidence:v1|" + 上記全項目 + "|" + sourceVersion)` の 64hex 小文字。
  - **送信前に** `{eventId, operationId, parentId, owner, job, actionKey, count, evidenceDigest, evidenceVersion=1, fromAction, toAction, dayKey, state=PENDING, createdAt}` を耐久保存（fsync）。後から count/digest/parent を変更しない（別サイズ再送禁止）。予約はこの pending で当日残枠から差し引く。
- 送信・確定:
  - 同一 pending は完全同値（operationId/parentId/count/evidenceDigest/evidenceVersion=1）でのみ再送する。
  - `ACCEPTED` または `DUPLICATE`/`DUPLICATE_CROSS_SOURCE`（同一内容の重複）→ `LifeActivityAcceptanceQuery` で受理内容と `acceptedDayKey` を確認。予約 dayKey と一致し、source/job/actionKey/count/digest が一致した場合のみ `CONFIRMED` にし、当日確定量へ count を加算、`lastAction` を toAction へ更新。
  - `acceptedDayKey` が予約日と不一致 → 自動で別日へ振替・遡及付与しない。`DAY_MISMATCH_HOLD` として保持し、そのプレイヤーの XP 連携を停止（ログ・パネルに「要確認」）。照会 API の実受理日で正当性を説明できるまで確定しない。
  - `TEMPORARILY_BLOCKED` / `PENDING_OUTCOME_UNKNOWN` / `UNCONNECTED` / 例外・タイムアウト / 照会 `UNAVAILABLE` → pending 保持（予約継続・lastAction は toAction に進めない・新規イベント作成および新規 delta の確定を保留）。同一内容のみ再送/照会。
  - `REJECTED`（恒久拒否）・`QUARANTINED_CONFLICT`/`UNKNOWN_QUARANTINED` → 自動継続せず XP 連携を停止しログ＋保留（予約・基準を推測で進めない）。
  - 状態ファイル保存失敗時は送信しない（fail-closed）。pending は確定/隔離まで削除しない。
- メイン/サブ倍率は `LifeActivityService` 側の既存適用に任せ、Fugu 側で二重適用しない。上限判定は base XP（API に渡す count 合計）で行う。

---

## 3.4 C: 設定・翻訳の差分適用（全上書き禁止）

- `distribution/scripts/stage-prod-26.2.ps1:1400-1421` の AxMinions seed 一括 `Copy-Item` を廃止し、専用の**ケース固定マイグレーション** `distribution/scripts/apply-axminions-minion-config.ps1` を用意する（stage から呼び出すのは承認後）。
- マイグレーション契約:
  - 対象ケースを `distribution/configs/axminions/migrations/B-302.v1.json` に固定列挙: (a) 7 種 × Lv2〜10 の `upgrades.<lv>.requirements.money` を 0 → 上流既定値へ、(b) `place-permissions: true → false`、(c) `messages.yml` の日本語訳シード適用（対象原文 SHA-256 一致時のみ）。各ケースに「期待する旧値（型・値・原文ハッシュ）」「新値」「適用対象ファイル」を明記。
  - 適用前に元ファイルを `<backupRoot>/generation-<n>/` へ原本コピー＋SHA-256 記録（元不在も記録）。対象ファイルの現状が期待旧値と完全一致する場合のみ書込み。部分一致・想定外カスタム値・別バージョンは書かずに中止し差分を報告（fail-closed）。全書込みは一時ファイル＋原子的置換。
  - 同世代同一適用は no-op（二度適用で無変更）。同一世代へのみ原本から差分復元可能。`reset`/`rollback` は対象世代のバックアップと現状 SHA が一致する場合のみ復元。
  - 適用後に YAML パーサで全対象ケース再検証＋SHA-256 マニフェスト保存。`money > 0`・上記階段一致・`place-permissions == false` を確認できなければ中止。
- `messages.yml`: 上流英語原本（jar 内）の全キーを保持しプレースホルダ `<...>` を変えない日本語訳を用意。`config-version: 9` は原本と同一に保つ。隔離スロットで AxMinions 起動後に SHA が変化しない（自動更新・自動再展開がない）ことを確認する（§5 V-4）。変化する場合はシード適用を中止し、起動後書換えの代替手順（承認済み差分のみ）を別途確認する。
- ランタイム照合: FuguMinionBridge 起動時に読み込まれた AxMinions プラグインの JAR 実体（`getPlugin("AxMinions").getClass().getProtectionDomain().getCodeSource()` のファイル SHA-256、または plugins 配下の固定 JAR パス）を記録・ピン照合し、不一致なら A/B 機能を OFF。Fugu 側 JAR 自身の候補 SHA もログに残す。
- `stage-prod-26.2.ps1` の managed patterns（`:506-529`）へ `plugins/AxMinions/messages.yml` と新規台帳ディレクトリを追加し、ロールバック対象に含める。`place-permissions=true` のログ文言を更新。
- ガイド・プレイヤー文書（`HubCatalog`/`EarningGuideCatalog`/`docs/player/17-qol.md`/`02-commands.md`/`docs/ops/S5-4-AXMINIONS.md`）を最新仕様へ更新し、`MinionTexts.usage()`・`plugin.yml` usage に `run` を反映。`/kasegi` カードは変更点を簡潔に記載（自動売却 ON 前に自分で入れた保護対象外の物も売却され得る注意、生涯最大 10 体と同時配置既定 5 体の区別）。

---

## 3.5 D: パネル・権限・一度限りの操作

- 対象: 既存 `/menu` インライン `minionsell` パネル（`HubPanelView` 上限内）。バニラ `/menu` チェスト GUI には新規操作を出さない（既存の状態表示・既存コマンドのみ。既存の `HubCatalog`/`HubGuiListener` の挙動は変えない）。
- 権限表:

| 操作 | 必要権限 | 対象 | 備考 |
|---|---|---|---|
| パネル表示（一覧・状態） | `fugu.minion.sell`（既存 `checkAccess`） | 本人のミニオン/本人の生活職のみ | 非 Companion 経路では既存表示のみ |
| 自動売却 ON/OFF | `fugu.minion.sell` | 本人 | 既存と同一 |
| OP 今すぐ実行 | `fugu.minion.admin`（既存） | 全プレイヤー | 既存確認フロー維持 |
| マイルストーン受取（請求） | `fugu.minion.sell`＋対応 Companion | 本人・自分の達成分のみ | 1 プレイヤー未終端 1 件 |
| アップグレード実行 | `fugu.minion.sell`＋対応 Companion | 本人のミニオン（個体 ID/世代一致）のみ | 3.1 の状態機械 |

- 一度限りの結び付け: パネル `inspect` ごとにサーバー側で「パネル世代（per-player 単調増加）」と「選択/確認トークン（ランダム 128bit、actionId `select_<token>` / `upgrade_<token>` / `claim_<type>_<token>` は `[a-z0-9_]{1,32}` に収める）」を発行し、トークンに `(playerUUID, panelGeneration, individualId, generation, ownerUUID, fromLevel, toLevel, moneyMinor, currencyId, action deadlined)` または `(milestoneCount, typeId, claimId)` をサーバー側メモリに固定保持する。
  - 実行時に「オンライン・同一プレイヤー・最新 panelGeneration・直近 inspect で発行した未使用トークン・期限（例: 120 秒）内・権限有効・対象の個体/世代/レベル/要件/表示額が不変」を再検証。1 回使ったトークンは即消費し、古いクリック・パネル再表示・再接続・画面遷移・権限失効・対象変動ではすべて無効（副作用なし、通知のみ）。
  - 選択は行番号・actionId 文字列の使い回しを禁止。`select` による選択状態もパネル世代/個体 ID に束縛し、一覧変動で破棄。
  - PanelAction の実処理はメインスレッド（既存 `runOnMain`）で検証し、非同期処理（Core 照会・課金・プローブ）中の再操作は in-flight ロックで拒否。
- 表示: メトリクス最大 4・セクション最大 6・行 24/セクション・アクション最大 8。上限ちょうどの場合は clamp による欠落がないことを単体テスト（定数テスト）で保証。一覧は最大 24 行（AxMinions 配置上限 5 のため通常 5 行）＋選択中詳細は 1 件のみ表示。メインスレッドでは DB 読み取り・プローブを直接呼ばない（非同期結果のキャッシュを表示し、未取得は「未確認」）。例外時は既存パネル相当の停止/失敗表示にフォールバックし操作を出さない。
- 既存互換: 既存 actionId（`toggle_on`/`toggle_off`/`run_now`/`confirm_run`/`cancel_run`）と OP 確認フロー、`MinionHubPanelProvider` の既存 public/package static メソッドは維持。メトリクス配列の位置・内容を変更する場合は `MinionHubPanelProviderTest` の期待値を明示更新し、既存 actionId と OP フローのテストはそのまま PASS させる。
- 文言: AxMinions 不在/FuguLife 不在/権限なし/非 Companion/停止中は、理由と必要条件を日本語で表示し、既存の権利（受取待ち・未終了 intent）を消さない。

---

## 3.6 G: 検証マトリクス（別承認後の隔離環境で実施）

| ID | 検証項目 | 方法 | 証拠 |
|---|---|---|---|
| V-1 | `saveMinion`→DB 読戻しで `id`/level/actions 一致、再設置で `id` 変化 | slot-2/3 隔離・合成 minions | ログ/JSON、単体テスト |
| V-2 | ネイティブアップグレード不成立（money>0＋fail-closed Economy、GUI クリックで Lv/残高/統計不変） | RCON/実クライアント | スクショ＋前後 JSON |
| V-3 | マイルストーン受取: 全職 Lv10 達成→パネルで 7 種から選択→Core 郵便 AVAILABLE→受取→`lookupDelivery=FULFILLED_PROVEN`→受取済み確定。満杯/未受取/再起動/二重クリックで欠損・二重なし | 実クライアント（`/menu` 操作）＋`/lifeadmin` 等 | スクショ＋Core/Bridge 状態 JSON |
| V-4 | AxMinions `messages.yml` 日本語適用後、再起動で SHA 不変。`config.yml` 差分（money・place-permissions）維持 | 隔離スロット再起動 | SHA マニフェスト |
| V-5 | アップグレード: 表示額＝徴収額、Core COMMITTED、読戻し level 一致、残高不足・失敗・再起動・二重クリックで二重課金/未適用なし | 実クライアント＋単体（状態機械） | スクショ＋台帳/DB 読戻し |
| V-6 | 生活職 XP: 対応職のみ・1action=1baseXP・500base/日・メイン+20%/サブ50%・初回遡及なし・自動売却 OFF でも付与・再送/再起動/日跨ぎで二重付与なし・不明時停止 | 単体＋隔離ライブ | 単体結果＋life DB 照会 JSON |
| V-7 | 自動売却 5 分既定・既存 `minion-autosell` 回帰（seller 拒否・オンオフ・無人 run）＋実配置〜リンク〜入金 | 2-Bot（ログ/JSON）＋実クライアント（スクショ） | 2 回連続 PASS 結果 |
| V-8 | パネル UI/権限: 非対応・権限なし・古いトークン・再接続で操作不可、既存パネル回帰 | 単体＋実クライアント | スクショ＋単体結果 |

- 2-Bot 検証の証拠はログ/サマリ JSON（スクリーンショット要求は実クライアントのみ）。実クライアント検証は `gui-client` 予約・隔離 slot-2/3・合成データのみ。
- フィクスチャ: ボットは `fugubot1`〜`fugubot3` のみ、人 OP 名 5 名は不使用（テスト・ログ・文書に書かない）。生活職レベルは `/lifeadmin` 等の既存検証コマンドで合成、残高は Core 検証コマンドで合成。`budgetMs` と 5 分待機を含むシナリオは 1 回あたり上限を明記して 2 回連続実行。
- テスト結果: ケース ID・結果・候補 SHA・環境をファイル（`docs/audits/2026-12-20-B-302-unit-tests.txt`）へ保存。既知環境依存 2 件は同一ケース・同一失敗理由を対照版で確認した場合のみ別記し、必須ケースの失敗・skip を PASS に含めない。
- 実装・検証・統合・本番・CLOSED はそれぞれ別承認。監査 GO と各承認を混同しない。

---

## 3.7 台帳・バックアップ分類
- `docs/ops/INFRASTRUCTURE-MASTER-PLAN.md` の `economy-world-core` 非 DB 台帳一覧へ以下を追加（分類・空可条件・復元確認付き）:
  - `plugins/FuguMinionBridge/upgrades/*.json`（未完了 intent を含む。空可条件: あり／削除は端末確定後のみ）
  - `plugins/FuguMinionBridge/milestones/*.json`（受取権・引渡し状態。空可）
  - `plugins/FuguMinionBridge/life-xp/*.json` および `life-xp-state.txt`（予約・基準。空可）
  - `plugins/FuguMinionBridge/placement-generations.txt`
- 復元確認: これらを欠いた状態での起動は A/B/F 機能を OFF（fail-closed）。復元時はバックアップと同一 SHA を確認。

---

## 3.8 実装レーン更新（ファイル非重複）
- **L0 `fugu-core-api` / `fugu-core-paper` / `fugu-core-plugin`**（Ember）: `EntitlementService.lookupDelivery`（read-only）＋共通 delivery-proof ヘルパー＋単体テスト。既存 `inspectOperationByIdempotencyKeyAsync` の意味論不変（回帰テスト）。
- **L1 `fugu-minion-bridge`**（Ember）: 3.1/3.2/3.3/3.5 の実装（プローブ、Economy fail-closed、状態機械、メール発行、XP 予約、パネル、権限/トークン、間隔 5 分）＋単体テスト。L0 の API シグネチャ確定後に着手。
- **L2 `fugu-life`**（Ember）: actionKey/価格/`RegisteredSourceRegistry`＋`LifeActivityAcceptanceQuery`（read-only）＋単体テスト。
- **L3 導線・設定・文書**（Ember）: `fugu-command-hub`（カタログ/ガイド/テスト）、`distribution/scripts/apply-axminions-minion-config.ps1`＋ケース定義＋`stage-prod-26.2.ps1` 差分（全面コピー廃止）、`messages.yml` 日本語、`docs/player/*`、`docs/ops/*`、`INFRASTRUCTURE-MASTER-PLAN.md`。既存ユーザー設定を上書きしないケース固定。
- **L4 検証シナリオ**（L1/L0 確定後、Ember）: `distribution/live-test/scenarios/` 新規、`fugu-companion-fabric/src/clientBot` 実クライアントシナリオ、`real-client-test.ps1` 限定分岐。既存 `minion-autosell.mjs` 回帰維持。
- 実装者への注意: すべて **GO 後**。着手前に §5 の隔離確認結果を計画へ追記し、再監査を通す。

---

## 4. 完了条件（監査修正版 §5 に追加）
- [ ] L0〜L4 の実装が監査 GO 後の別承認で実施され、ケース ID 付きテスト結果が保存されている。
- [ ] §5 の V-1〜V-4 の隔離確認（プローブ読戻し・ネイティブ停止・messages 再起動不変・アイテム payload 往復）が証跡付きで PASS。
- [ ] A: 課金確定→個体/世代一致→適用→DB 読戻し一致までをケース化し、残高不足・失敗・再起動・二重クリック・別個体/座標/世代不一致で二重課金・未適用誤判定・自動返金がない。
- [ ] B: Core 郵便発行〜受取〜`FULFILLED_PROVEN` 確認後だけ消費。未受取・停止・再起動・満杯・二重請求で欠損・二重付与なし。type 明示マップ（Lumberjack→`lumber` 等）と seller 拒否をテスト。
- [ ] F: 個体/世代・帰属日・上限予約/消費・受理日照会・停止条件をケース化し、日跨ぎ・境界・再送・別サイズ・再起動で二重付与なし。
- [ ] 設定マイグレーションがケース固定・差分のみ・原本バックアップ・冪等・失敗時無変更で、既存カスタム値を消さない。
- [ ] パネル: 一度限りトークン/パネル世代/個体束縛・権限・非 Companion 非表示・既存互換テスト PASS。
- [ ] 既有の監査修正版 §5 の全項目、独立パトロール 4 体合格、ライブ/実クライアント 2 回連続 PASS、Visual QA、ユーザー最終目視、CLOSED、main 統合、STATUS/NEXT-CONTEXT 更新（別承認）。

---

## 5. 実装前に隔離環境で確認する未確定事項（確認まで機能 OFF）
- **V-1**: `H2DataHandler` の非公開 `dataSource` へのリフレクション読取が AxMinions 1.0.20 実機で安定動作し、`saveMinion` 後の SELECT が即時一致し、再設置で `id` が変わること。
- **V-2**: fail-closed EconomyIntegration 登録後、`getEconomyIntegration()` が登録インスタンスと一致し、ネイティブ GUI のアップグレードクリックが失敗して副作用がないこと（money>0 設定後）。
- **V-3**: Core `executeReward`＋`EntitlementItemPayload` で生成したミニオンアイテム（`item_b64`）が郵便受取でき、配置可能で Lv1/actions0 であること。Core 検証器の正規化往復・所有者制約のテスト。
- **V-4**: `messages.yml` 日本語版と `config.yml` の money/place-permissions 差分が AxMinions 起動・再起動で保持され、自動更新で上書きされないこと（変化する場合は設定適用方式を再設計）。
- **V-5**: `LifeActivityAcceptanceQuery` が受理日・内容を正しく返し、Life 側 DB と Fugu 側 pending の照合が成立すること（受理日のずれを検知できること）。
- **V-6**: `HubPanelRequest` は playerId のみで接続世代を持たないため、per-player パネル世代/トークンを provider 側で保持する方式が実クライアントの再接続・画面遷移・再 inspect で正しく無効化されること。

上記はすべて「未確認」であり、確認できるまで該当機能を既定 OFF（設定 `minion-overhaul.enabled: false` 等の安全既定）で実装し、隔離検証・個別承認を得てから有効化する。実装順は L0→L1/L2→L3→L4、各段階で単体テスト→独立パトロール→隔離検証→報告。

## Dot 06:46版静的再監査（3b329fbf・返却保留）

原本3文書とそのHEADを固定。この補記は下記の論点について本文および追補の既存記述に優先する。Astra 6.2／HIGH、指揮官と独立4担当による静的確認。実装、テスト、外部、本番、統合、CLOSEDの承認ではない。本文の旧受付と旧候補SHAは履歴。本人確認済みの「受取・育成＝対応Companion＋売却権限、バニラは状態表示のみ」を維持する。

- **A 強化（P1）**：Axの個体ID・設置世代・Core照会・読戻しを追加した点は改善。追補47–58,66–70,223の事前照合と後続SELECTだけでは、座標キーによる非同期保存の最中に置き直した別個体への影響を防げない。撤去・設置・力のある全書き手に同じ世代の保護を適用し、書込みする瞬間に同一個体・世代・操作を裁定し、他の操作を読戻して成功とみなさない。Ax標準側についても、設定や連携変更後に単独操作を止められる根拠が揃うまで、該当機能を徴収前からOFFとし開放しない。全0から有償へ変える根拠・対象・範囲は本人の確認記録と差分で照合し、この監査から設定適用を承認しない。
- **B 報酬（P1）**：Coreの耐久受取権を使う改善は維持。追補84,88–103,149–163は請求を対応Companion・売却権限で絞る一方、実引渡しを既存郵便口に任せるため、同じ条件が引渡しにも成立すると示していない。該当受取権に限り、現行の接続と権限を実引渡し直前に確認できる仕組み、同一の本人・権利・操作・内容・保存世代で受領済みを確認する根拠が必要。一般郵便を変更・制限しない。取得と受領の成立を区別し、不可なら発行・引渡しを止め、権利を保持。不明時は再発行・推測消費なし。Coreの新規APIや既存照合コード変更は別承認。追補内の配置可能性確認は文書GO前の実機実行指示ではない。
- **F XP（P1）**：予約・イベント固定・受理日照会は改善。追補117,120–125,227の日境界前の余裕時間と受理後の不一致検知は、遅延した処理が別の日にXPを加算するのを防げない。Life権威側で、実受理の時点の同一帰属日を付与と同じ処理境界で拒否できる証拠が前提。所有者×帰属日の予約＋確定残枠は全個体で直列化。不確定分を予約から除かず、別日に再送しない。受理日と処理結果の照会しかできない間は付与をOFF。
- **復元・比較**：関連台帳とAx・Core・Lifeの同じ復元世代を照合し、ファイル単位の巻戻しで新しい既受領・確定XP・課金を失わない。配置パスのJARだけを実ロードの証拠とせず、起動前の候補と実ロードを独立照合。文書GOと検証・配備・統合を分け、未実施やOFFを機能成功と数えない。

残る実効P1があるため、この受領版に通常返却はしない。G側の実機、実データ、安全な運用復旧は今回未検証。

追加精査：同じ本人・同じ達成段階に対する権利発行は恒久的に一意であること。古いがSHAが正しいバックアップのローカル件数を初回扱いし、別claimIdで既発行の段階を再発行しない。Core・本人保存・Bridgeの復元世代と台帳の完全性が照合できなければ新規発行OFF、旧権利保持。

UI補記（追補160を訂正）：操作IDの32文字上限に種類名と128bitトークンを詰め込まない。短い操作種別接頭辞と128bitを表現できる許可文字の固定長表現だけを送り、報酬の種類・対象・価格はサーバー側の一度限りの対応表に保持する。形式・長さ・現行本人セッション・未使用を確認できなければ操作停止。

---

## R4 回答 — 06:46版 保留記録（R2/R3）の P1 への実装契約（2026-12-20）

本節は上記および監査修正版より優先する。**全機能は再監査 GO と個別承認まで既定 OFF**。以下は「実装仕様の提示」であり、実装・実機確認・設定適用・Core/Ax 変更の承認ではない（いずれも別承認）。

### R4-A: 書込み瞬間の個体・世代裁定（座標キー非同期保存による別個体汚染の防止）
- 問題: `DataHandler.saveMinion` は `KEY(location_id)` の MERGE。事前照合→別スレッドで保存の間に撤去・再設置が起きると、別個体の行へ旧オブジェクトを書く恐れがある。
- 対策（**AxMinions の単一 DB キュー上で書込み瞬間に裁定**）:
  1. AxMinions の `ThreadedQueue`（`AxMinionsPlugin.Companion.getDataQueue()`。`getPlugin("AxMinions")` のクラスローダからリフレクション取得。取得不能・型不一致は A 機能 OFF）へ書込みタスクを投入し、AxMinions 自身の保存・削除・自動保存と**同じ FIFO 直列境界**で実行する。
  2. 書込みタスク内で、同一キュー上で `SELECT id, level, actions, owner_id, type_id, location_id FROM axminions_minions WHERE location_id=?` を実行し、`id == intent.individualId` かつ owner/type/location 一致かつ Fugu の耐久世代表の現在世代 == intent.generation かつ intent が当該個体の唯一 active であることを確認する。1 つでも不一致なら **`saveMinion` を呼ばず中止**（`QUARANTINED_MISMATCH`。他個体へは一切書かない）。
  3. 一致した場合のみ `saveMinion(minion)` を実行し、**同じキュー内で直後に SELECT 読戻し**する。`id` 同一・`level == toLevel`・`owner/type/location` 一致を確認したときだけ `APPLIED_VERIFIED`。同じキュー内なので他の Ax 書き手・他操作は割り込めない。読戻し不一致は隔離（成功扱いしない）。
  4. 適用前のメインスレッド処理（`setLevel` はメインスレッド必須）: 同一メインスレッドタスク内で「プレイヤー・権限・対象ミニオンの現在世代・intent 状態 COMMITTED・fromLevel 一致・actions 要件」を確認 → `minion.setLevel(toLevel)`・`markDirty()` → 上記書込みタスクを**同じタスク内で**投入。以後の撤去・設置イベントはメインスレッドで世代を +1 し、後続 DB タスクとして FIFO に並ぶ。保存タスクが世代不一致を検出したら保存中止（旧オブジェクトは撤去済みで永続化されない）。
  5. 撤去・設置の世代保護: `PreMinionPlaceEvent`（MONITOR）で世代を +1（耐久保存）。撤去は `Minion.remove()`／`deleteMinion` 経路と `getMinions()` 差分・DB 行不在の観測で世代を無効化（世代は単調増加、再利用しない）。設置・撤去・管理 give の Ax 側書込みはすべて同じデータキューを通ることを V-2 で確認する。**世代・個体 ID・操作 ID を書込みタスク内で裁定できない場合は A 機能 OFF（徴収前から停止）**。
  6. 全0→有償の変更: 対象は seller を除く 7 種 × Lv2〜10 の計 63 キー（`upgrades.<2..10>.requirements.money` を 0 → 1,000/3,000/10,000/20,000/50,000/150,000/500,000/1,000,000/5,000,000）に限定し、本人確認記録（2026-12-20 質問ツール回答）とケース固定差分（§3.4）で照合する。設定適用・Ax 変更は監査承認ではなく別承認。
  7. Ax 標準アップグレードの単独停止: fail-closed `EconomyIntegration` の実効プロバイダ一致を**徴収前**に確認できなければ A 機能を OFF。設定変更・reload・再起動後も停止が維持される証拠（V-2）が得られるまで開放しない。`gui.items.upgrade` 除去は補助に留める。

### R4-B: マイルストーン報酬の恒久一意性・引渡し直前ゲート・受領証明
- **恒久一意性**: 請求キーをローカル採番に依存させず、`rewardKey(owner, stage) = "minion-milestone-v1-" + ownerUUID + "-" + stage`（stage 1..10、永久不変）とする。同一本人・同一段階では常に同一キーで Core `executeReward` を冪等再実行する（replay は既存 operation/entitlement を返すのみで新規発行しない）。旧バックアップのローカル件数は発行根拠にしない。既存 entitlement の payload と異なる再実行は `IDEMPOTENCY_CONFLICT` → 隔離（再発行しない）。ローカル type 不明・照合不能時は新規発行せず保留。
- **Core 追加 API（別承認）**:
  1. `EntitlementService.lookupRewardByKey(RewardKeyLookupRequest(owner, idempotencyKey, controlContext))` → `{operationId, entitlementId, entitlementType, payloadJson, status}`（read-only、本人・キー一致のみ。存在しない/照合不能/不整合を区別）。
  2. `EntitlementService.lookupDelivery(...)`（§3.2.2）に受領証明フィールドを追加: `claimAttemptId, operationId, payloadSha256, savedDatSha256, saveGeneration, proofStage(CORE_CONFIRMED/PRUNED)`。`FULFILLED_PROVEN` は同一の本人・entitlementId・operationId・payloadSha256・保存世代の一致を Fugu 側で照合できることを条件とする。
  3. **`EntitlementClaimGuard` SPI（新規・別承認）**: entitlementType が `minion_reward` のときだけ、Core の既存実引渡し処理（インベントリ変更加前・claim 確定前）で `Guard.check(entitlementId, claimAttemptId, owner, payloadJson)` を呼ぶ。FuguMinionBridge が唯一の guard を登録し、**その瞬間の** (a) プレイヤーがオンライン・(b) 現行 Companion セッションが有効（既存の Companion 接続台帳/ゲートで確認できること。確認 API が無ければ別途 API 承認まで B は OFF）・(c) `fugu.minion.sell` 有効・(d) owner 一致を確認。拒否時はアイテム付与も entitlement 消費も行わず理由を返す（権利保持）。**一般郵便（他 entitlementType）の一覧・受取・検証は一切変更しない**。guard 未登録/例外/判定不能は拒否側（fail-closed）。
- **発行・受領の分離**: 発行（`executeReward` COMMITTED + AVAILABLE entitlement）は引渡しではない。受取済み確定は `FULFILLED_PROVEN` かつ guard 通過の受領記録を Fugu が `lookupDelivery` で照合できたときのみ（ローカル claimId ファイルは素案として保持し、権威は Core の (owner, stage) キーと受領証明）。`UNCLAIMED_AVAILABLE`/`CLAIM_IN_PROGRESS`/`FULFILLED_AWAITING_JOURNAL_CONFIRM`/照会不能は保留、`FULFILLED_UNPROVEN_ANOMALY`/`CLAIM_QUARANTINED`/`CANCELLED_OR_EXPIRED` は隔離（再発行・推測消費なし）。
- **復元世代照合**: 発行・消費の前に、共有マニフェスト `restore-generation.json`（バックアップ/復元ツールが単一世代として発行: generation、Core DB/restore-ledger 世代、Ax H2 と Life DB のチェックポイントSHA、Fugu 台帳世代）を読み、Core の restore ledger 世代・Life 側復元/クロック世代・Fugu 台帳世代・Ax バックアップ世代が同一であることを確認する。1 つでも不一致・欠落・不明なら**新規発行 OFF・旧権利は Core 側に保持**（ファイル単位の部分復元をしない。復元は全体世代単位）。テストは「古いが SHA 正しいバックアップ」で既発行段階が再発行されないこと、新規受領/確定XP/課金が部分巻戻しで失われないことを必須ケースにする。

### R4-F: 生活職 XP の権威側・同一処理境界での帰属日拒否と全個体直列化
- **Life 権威側 API（別承認・`fugu-core-api`/`fugu-life`）**: 既存 `LifeActivityEvent` 型は変えず、新規の strict 記録経路 `LifeSkillService.recordAttributedActivity(AttributedActivityRequest)`（default は `UNSUPPORTED`）を追加。
  - 要求: sourceId=`fugu_minions`, operationId, parentId, playerId, job, actionKey, count(1..500), completedAt, evidenceVersion=1, evidenceDigest(64hex), **attributionDayKey**。requestedBranches は `{JOB_XP}` 固定。
  - `fugu-life` 実装: 単一 SQLite トランザクション内で `acceptedDay = LifeClock.dayKey(clock.now())` を算出し、`acceptedDay != attributionDayKey` なら **何も書かずに** `AttributedActivityResult.Status.DAY_MISMATCH` を返す（既存 reason code  closed set は変更しない）。一致時のみ既存の価格・claim・重複検出と同じ TX で `JOB_XP` を確定。応答に `acceptedDayKey` と確定結果を含める。これにより遅延処理が別日に加算される経路を権威側で遮断する（境界余裕時間や事後照会に依存しない）。
  - 受理日と処理結果の照会しかできない間・本 API の同一 TX 拒否が V-5 で確認できるまでは**付与 OFF**。
- **所有者×帰属日の予約と確定残枠の直列化**: FuguMinionBridge 内の単一ライター（例: 専用単一スレッド executor＋耐久ジャーナル追記＋fsync、プレイヤー×日で 1 本の残枠 = 500 − 予約済み − 確定済み）ですべての配置ミニオンの予約・送信・確定を直列化する。予約は送信前に対象（owner, day, eventId, individualId, generation, actionKey, from,to,count,digest,attributionDayKey）ごと耐久保存。不確定・DAY_MISMATCH・照会不能は**予約を解除しない**。別日への再送・別サイズ再送は禁止。確定は `ACCEPTED` かつ応答の acceptedDayKey == attributionDayKey かつ照会一致時のみ。上限超過分は切り捨て（翌日繰越なし）。状態/照合不能・不一致はそのプレイヤーの付与を停止（要確認表示・旧権利保持）。
- 5 分観測の日跨ぎ区間は従来どおり付与しない（ambigous は baseline のみ更新）。

### R4-D: パネル操作 ID 形式（32 文字上限の是正）
- actionId は `[a-z0-9_]{1,32}` の範囲で、**短い操作種別接頭辞（2 文字）＋ 128bit を表す 26 文字固定長トークン（lowercase base32 `[a-z2-7]`、128bit を 5bit×26=130bit に詰め、余り 2bit は 0 固定）**のみとする:
  - `up_<26>`（選択中ミニオンのアップグレード実行）、`sl_<26>`（ミニオン選択）、`mt_<26>`（受取種類の選択・種類はサーバー側対応表）、`cl_<26>`（選択解除）、長さは 29 文字。既存 actionId（`toggle_on`/`toggle_off`/`run_now`/`confirm_run`/`cancel_run`）は不変。
  - 報酬種類・対象個体・世代・from/to・価格・通貨・claim 状態は actionId に含めず、**サーバー側の一度限りの対応表**（token → 固定パラメータ＋発行時刻＋失効＋未使用）に保持。
  - 受信時に「形式（正規表現・29 文字）」「長さ」「対応表に存在」「未使用」「現行本人セッション（オンライン・同一 playerUUID・最新 panelGeneration・許可された Companion 経路）」「期限」「権限」「対象の不変性」をすべて確認できなければ操作停止（副作用なし）。使用済みは即時消費し、再接続・再表示・画面遷移・別個体・次段階へ読み替えない。

### R4-復元・実ロード照合
- 候補 JAR のパス/SHA 比較だけで実ロードを証明しない。`Plugin#getClass().getProtectionDomain().getCodeSource().getLocation()`、`Plugin#getClass().getClassLoader().getResource(...)` の実体 URI、クラスローダのリソースストリーム SHA を起動時に取得して、起動前候補（配置マニフェスト）の SHA と独立照合し、不一致・不明は A/B/F OFF。AxMinions だけでなく FuguMinionBridge 自身も同様に照合・記録する。
- 復元は世代単位（§R4-B）で、ファイル単位の部分巻戻しを禁止。監査・検証・配備・統合・本番・CLOSED はそれぞれ別承認とし、未実施や OFF を機能成功として数えない。

### R4 未確認（実装・隔離確認まで OFF）
- AxMinions データキューのリフレクション取得と、設置・撤去・auto-save の全書込みが同キュー経由であること（V-2）。
- Core の Companion 現行セッション確認 API の有無と、`EntitlementClaimGuard` の実引渡し直前呼出し位置（V-9）。
- `recordAttributedActivity` の同一 TX 日不一致拒否と、Fugu 単一ライター予約との整合（V-5）。
- 共有復元世代マニフェストと各ストア世代の照合（V-10）。
- 上記が揃うまで A/B/F と新規 UI 操作は既定 OFF。不足する Core API/フック・Ax 連携は別承認を得てから実装する。

---

## R5 回答 — 独立パトロール A/B/C（R4 文書）指摘の解消（2026-12-20）

本節は R4 回答の該当記述に優先する。**全機能は再監査 GO・個別承認まで既定 OFF**。以下は実装契約の確定であり、実装・実機確認・設定適用・Core/Ax 変更の承認ではない。

### R5-A（パトロール A: P1×4）
1. **`setLevel` の内部保存を正とする（書込み瞬間裁定の訂正）**:
   - AxMinions `Minion.setLevel(int)` は内部で `DataQueue.submit(saveMinion)` を無条件に投入する。`markDirty()` は永続化と無関係（使用しない）。Fugu は `saveMinion` を再実行しない。
   - 適用は **単一のメインスレッドタスク**で: (a) 自分・対象プレイヤーがオンライン/権限あり/プラグイン有効（disable 処理中でない）(b) intent が `COMMITTED` で他の適用が無い (c) `getMinions()` から取得した**同一 Minion オブジェクト参照**が当該 location に存在し owner/type 一致 (d) level == fromLevel、`getActionAmount() >= requiredActions` (e) 耐久世代表の現在世代 == intent.generation、直近の probe で得た DB `id` == intent.individualId (f) ロード済み実効 `requirements.money` が階段一致、をすべて確認 → 一致時のみ `minion.setLevel(toLevel)` を呼ぶ（これが唯一の書込み）。不一致なら `setLevel` を呼ばない。
   - `setLevel` 直後に同じ `DataQueue` へ**検証タスク**を投入する（内部保存タスクの後に FIFO で実行）。キュー上で `SELECT id, level, actions, owner_id, type_id, location_id FROM axminions_minions WHERE location_id=?` を実行し、同一 `id`・同一 location/owner/type・`level == toLevel` を確認できたときだけ `APPLIED_VERIFIED`（成功通知・耐久監査ログ）。不一致・行不在・読取不能は **`QUARANTINED_REFLECTED_UNVERIFIED`（DB 反映済み・未検証として保持。未適用扱い・「書かなかった」扱い・自動再適用/再課金/返金はしない）**。
   - 復旧: 起動時に probe で判定し、同一 `id` で `level == toLevel` → `APPLIED_VERIFIED`、同一 `id` で `level == fromLevel` かつ `COMMITTED`・同一世代・復元世代一致 → 上記メインタスクの事前確認を全部通した場合のみ同一 intent で 1 回適用（再課金なし）、それ以外は隔離。意図・キーは不変。
   - **書込み手一覧**（契約に明記）: 設置・撤去（`Minion.remove`）・`/axminions reset|extraSlot`・auto-save・`setLevel` 内部保存は AxMinions `ThreadedQueue` 経由で直列。`AxMinionsPlugin.disable()` の直接同期 `saveMinion` はキューの外（下記 V-2 必須ケース）。auto-save はキュー実行時に live リストを走査する無条件書き手。撤去は公開イベントが無く `getMinions()` 差分＋DB 行不在で検出（ポーリング上限 200 tick、世代無効化の遅延は DB `id` 照合が主防御）。`PreMinionPlaceEvent` 後の配置失敗でも世代 +1 される（誤隔離方向で安全と明記）。
   - **disable/reload 競合**: 自分/サーバ停止処理では新規適用を拒否し、進行中 intent は `APPLIED_PENDING_VERIFY` として保持（再課金なし）。起動後は probe で上記復旧。`ThreadedQueue` の生存（スレッド/killed フラグ）を確認できない場合・disable 中競合が V-2 で未確認の間は A 機能 OFF。
2. **ネイティブ停止の恒常化（`/axminions reload` 対策）**:
   - `hooks.economy: custom` を設定シードに含め、起動時に fail-closed `EconomyIntegration` を登録する（`/axminions reload` が Vault/PlayerPoints を再登録しない構成にする）。
   - それでも (a) 20 tick ごとの常駐監視で `getEconomyIntegration() == 登録インスタンス` を確認し、不一致なら即再登録＋A 機能を OFF（徴収停止）、(b) `PlayerCommandPreprocessEvent` で `/axminions reload` を検知し次 tick に再確認・再登録、(c) `gui.items.upgrade` 除去を設定シードに適用（auto-update で復活しないことを V-2 で確認。復活する場合はロード済み GUI 項目を無効化する確定手段を別途承認まで A OFF）、(d) economy が null の場合は残高検査がスキップされ無料になるため、null/不一致を即検知して A OFF。
   - **V-2 必須ケース**: 起動直後・`/axminions reload` 後・`/axminions reload` 直後の連続クリック・再起動×2 後のネイティブ GUI アップグレード試行（Lv2/同種複数回）で、レベル・残高・統計・アイテムが不変であること。1 つでも成功経路があれば A 機能を開放しない。
3. **money 実効値の常時再検証**: 操作直前と 20 tick ごとに、ロード済み全 `MinionType`（`MinionTypes.getMinionTypes()`、seller 除く 7 種）の `getType().getDouble("requirements.money", lv)`（lv=2..10 の 63 実効値）が上記階段（>0 の厳密一致）であることを確認。不一致・0・欠落・例外は徴収前から A 機能 OFF（未完了 intent は保留）。
4. **全 0→有償**: 7 種 × 9 レベル = 63 キー、本人確認記録（2026-12-20 回答）と `B-302.v1.json` の差分・SHA で照合、設定適用は別承認（監査承認ではない）。

### R5-B（パトロール B: P1×4 / P2×6 / P3×3）
1. **引渡し直前 guard の境界と拒否遷移**（Core 既存コード変更・別承認。実装されるまで B OFF）:
   - `MailboxClaimRunner` の 6 段（reservation→FIXED→grant→物理配置）に対し、`minion_reward` 限定で (1) **reservation 前**に入口検査（拒否は attempt を作らず理由付き SKIP、entitlement は AVAILABLE のまま）、(2) **FIXED 固定後・grant 直前**の main スレッド再検査（拒否は既存 `cancelUnstartedAttemptAsync` 相当で `CANCELLED_PRE_START`＋attempt 行削除、entitlement は AVAILABLE 保持、インベントリ無変更）、(3) grant 後・物理配置直前の再検査で拒否された場合の安全な中断は**未配置証明付きの新規 Core 遷移が承認されるまで実装しない**（その間 B OFF）。guard は DeliveryCore writer ではなく runner の main hop から呼ぶ。
   - guard 判定は payload ではなく Core DB の `entitlementType == "minion_reward"` 固定値で行う。一般郵便（他 type）の挙動は不変更。
2. **Companion 現行セッション確認 API の新設（別承認）**: `HubChannelHandler` の内部 set は公開 API が無く、HELLO は clientVersion 未検証で Companion 再起動に追従できない。`fugu-core-api` に `CompanionSessionService` を新設（HELLO で owner/セッション世代/クライアント種別/バージョンを記録、quit・再接続・再 HELLO・互換不一致で世代更新、`verifyCurrent(playerId, entitlementType)` のみ公開）。`HubChannelHandler` は HELLO 検証済みの場合だけ記録。API 完成・検証まで B OFF。既存 API で確認可能という前提を撤回。
3. **`lookupDelivery` の再定義**: 既存 `ExpectedOperationContract` 6 種に reward は無いため「同一意味論」を撤回。新規 axis-1（reward 契約: COMMITTED・sourceAmount 0 で legs 0・player/type=`minion_reward`/payload hash 一致・entitlement ちょうど 1 件。ABSENT / COMMITTED_VERIFIED / CONTRADICTORY_OR_CORRUPT / LOOKUP_UNAVAILABLE を区別）＋既存 axis-2 判定の共通ヘルパー移植。実装先は `OperationService` 拡張または `EntitlementCore` への journal reader/claim attempt SQL 注入のいずれかを実装仕様で確定。既存 `inspectOperationByIdempotencyKeyAsync` の回帰テスト必須。照合責任: Core が attempt/entitlement/operation/player/payloadSha/saveGen/restoreCheckpoint/datasetFingerprint（要否を実装仕様で確定）内部照合、Bridge は entitlementId/operationId/payloadSha256/proofStage のみ照合（Bridge は保存世代を持たないため保存世代照合は Core 内部条件）。
4. **`lookupRewardByKey` 仕様表**: 入力 `(ownerPlayerId, idempotencyKey, controlContext)`。キー埋込 UUID・引数 owner・`operations.player_id`・`entitlements.player_id` の 4 者一致、`entitlementType == "minion_reward"`、entitlement ちょうど 1（0/2+ は矛盾）、status は FOUND / ABSENT / CONTRADICTORY / LOOKUP_UNAVAILABLE を区別。FOUND の場合は `executeReward` を呼ばず保存済み payload をそのまま採用（型再選択・再生成禁止）。
5. **payload スキーマ**: `{"id":"fugu:minion_reward","count":1,"item_b64":"<AxMinions getItem(1,0,0) の ItemStack バイト Base64>"}` 固定。`fugu:minion_reward` は実在 Material でないため `EntitlementItemPayload` の material フォールバックは空になり fail-closed。`item_b64` 復号後「PDC `Keys.MINION_TYPE` が許可 7 種のいずれか・`Keys.LEVEL == 1`・`Keys.STATISTICS == 0`・`Keys.CHARGE == 0`」を発行前と受取検証で確認（既存 `MailboxItemPayloadVerifier` が `item_b64` を通すこと・必要なら新 type 用検証追加は別承認）。V-3 で parse→PDC→配置可能性を実測。
6. **状態再構築の統一**: stage 状態は Core の「FOUND（stage キー）× lookupDelivery の FULFILLED_PROVEN 集合」から再構築し、ローカル milestone ファイルはキャッシュ・保留記録に限定（正本にしない）。再構築後も未終端 1 件上限を維持。`lookupRewardByKey` が FOUND なら payload 不変。
7. **復元世代の第一防御とマニフェスト（別承認）**: Core の `minion_reward` 発行 API/TX 内で、復元台帳（ClaimReceiptJournal の restoreLedgerGeneration / minCoreOperationsCount）を writer TX で検証し、基準未満・不一致・不明なら新規発行を拒否（既存権利は保持）。復元ツールは全ストア停止中に単一世代 `restore-generation.json` を発行（generationId、Core=台帳世代+minOps、Ax=バックアップ世代 ID＋DB SHA、Life=DB 世代（clock 水準＋activity 最大）、Bridge=台帳世代）し復元対象外の外部に保全。Bridge は新規 read-only 照合 API で Core 世代を取得して全世代一致を確認してから発行。不一致・API 未提供・不明は新規発行 OFF。
8. **R4-D トークン符号化の確定**: `SecureRandom` 16byte（128bit）を RFC4648 無 pad base32（`a-z2-7` 26 文字、最終字下位 2bit=0）へ符号化。正規表現 `^(up|sl|mt|cl)_[a-z2-7]{26}$`（29 文字）。decoder は非正規（余り bit 非 0・大文字・長さ違い）を拒否。テストベクトル固定。対応表は key=`(playerUUID, token)`、値に固定パラメータ・発行時刻・失効・未使用。消費は main スレッドで副作用前に原子的 remove。期限切れ掃除と player あたり件数上限（例: 32）で inspect 濫用を防ぐ。`HubWireCodec.panelView` の 32KB trim/truncate で token が消えた場合は操作不能（fail-safe）として扱い、サーバ側でも形式検証を別途実施。

### R5-F（パトロール C: F-1〜F-8）
- **適用順序の固定**（`recordAttributedActivity`、同一 SQLite TX 内）: (1) 既存隔離親 → 既存隔離応答（無書込み） (2) 一時不可/時計後退 → `TEMPORARILY_BLOCKED`（無書込み） (3) 親存在（同一 canonical parent）→ 既存の重複/競合判定。重複応答（ACCEPTED 既存/DUPLICATE/DUPLICATE_CROSS_SOURCE）の `acceptedDayKey` は**保存親の日 Key** を返す。競合時のみ既存隔離書込み (4) 親不在かつ (source, operationId) 競合なしの場合のみ `acceptedDay = dayKey(clock.now())` を算出し `acceptedDay != attributionDayKey` → **無書込みで `DAY_MISMATCH`**（parent/claim/clock/journal を一切書かない） (5) 一致 → 既存と同じ TX で parent/claim/clock を作成。`requestedBranches={JOB_XP}` 固定、`fugu_minions` の (actionKey, job) 許可表に不一致なら無書込み `REJECTED`。各順序を単体ケース化。
- **配線**: `ExternalSkillServiceProvider`（`LifeCompanionUiService:2306-2344`）に `recordAttributedActivity` override を追加し `activityService` へ委譲。`FuguLifePlugin` で `LifeActivityAcceptanceQuery` を ServicesManager 登録・解除（既存 `LifeSkillService` 登録と同寿命）。旧 provider の default `UNSUPPORTED` は「未確認」として付与停止側。
- **親仕様統一**: 全文書で `("minion","xp",3)` に統一（R4 以前の `("minion","action",3)` は無効）。`LifeCompanionUiService` の production registry に `fugu_minions`→`("minion","xp",3)` を登録。`RegisteredSourceRegistry.createDefault()` にも同登録を追加（テスト用パリティ）。
- **イベントジャーナル**：確定済みと結果不明の全予約（隔離含む）を本人×予約日で再起動時に復元し、直列化して上限を判定。不明な個体は新規付与せず基準も前進させない。付与なしの観測は同じ正本に区別して保存。
- **復旧**：同一本人・canonical parent・操作ID・XP枝・内容/量・予約日・世代に一致した確定受理だけ進める。親記録ありだけでは不可。同じ権威世代で未付与と旧処理終端（以後も受理されない）まで証明できる場合だけ予約を解放する。その他は隔離と水位を維持。
- **実行基盤**：不変スナップショットと有界キューを維持。タイムアウトや飽和は非付与の根拠としない。新規付与を行わず、未解決個体の観測基準を進めない。
- **保守ゲート**: production 配線の `maintenance` は `() -> false` 固定のため本番不発と明記し検証対象外。`completedAt` は装飾（未使用）と定義。
- **既存互換**: `evidenceVersion` は重複判定で比較されない。倍率は受理時固定。V-6 で固定する。

### R5-C（パトロール C: C-1〜C-7）
- **切替**: `stage-prod-26.2.ps1` の AxMinions 全面 Copy-Item 廃止・`apply-axminions-minion-config.ps1` 呼出し・元不在時のシード生成を同一変更で行う。apply はサーバ停止中のみ・`-Target` 必須。
- **3 状態冪等**: 各ケースで旧値/新値/想定外を定義（旧値→書込み、新値→no-op で成功、想定外→無変更で中止）。数値はプレーン整数（カンマなし）、UTF-8 BOM なし、tmp→原子的置換。
- **検証範囲**: 起動・`/axminions reload`・再起動×2 後に `messages.yml` 全キー値/プレースホルダ、`place-permissions=false`、7 種 63 キーの数値・型・階段を再検証（seller は検証対象外）。1 つでも不一致なら設定適用の成功とみなさず A OFF。
- **messages 原本**: ピン留め AxMinions JAR 内エントリの SHA-256・全キー集合・プレースホルダ一覧を `B-302.v1.json` に固定し、適用前にキー集合完全一致・プレースホルダ集合一致を検査（不一致は中止）。
- **バックアップ**: `backupRoot` 実パスと保持世代数を固定。`stage-prod-26.2.ps1` の managed patterns に `plugins/AxMinions/messages.yml`・`minion_reward` 台帳ディレクトリを追加。起動時自己検査で money/place-permissions 不一致は OFF。世代記録と stage 退避の不整合を避けるため、apply の generation は stage の退避世代と同じ採番系で記録。
- **実ロード照合**: `Plugin#getClass().getProtectionDomain().getCodeSource()` のファイル SHA-256 を必須とし、クラスローダ資源は補助比較。配置マニフェストは stage/preflight で生成し固定。誤 JAR ロードの負テストを追加。
- **復元世代**: §R5-B7 の外部マニフェスト・論理世代で定義し、Life DB を `INFRASTRUCTURE-MASTER-PLAN` の分類一覧へ追加。復元基盤（V-10）が整うまで未実施と明記し OFF 維持。

### R5-G（パトロール C: G-1〜G-6）
- **検証 ID 一本化**: 下表 V-01〜V-15 に統一（旧 V-1〜V-10・R4 の V-9/V-10 は下表へ読み替え）。§3.6・§5・本文の参照をすべて付け替える。

| ID | 検証項目 | 区分 | 証拠 |
|---|---|---|---|
| V-01 | probe: saveMinion→DB 読戻し、`id` 保持/再設置で新 `id` | 隔離スロット（合成 Ax DB） | ログ/JSON＋単体 |
| V-02 | ネイティブ停止: 起動/`reload`/reload 直後連続クリック/再起動×2/config 変更（money=0 復活含む）後に升級不可・残高/統計不変 | 隔離スロット＋実クライアント | スクショ＋前後 JSON＋単体 |
| V-03 | マイルストーン発行〜受取: payload parse→PDC→配置、通知/満杯/停止/再起動/二重請求なし、`(owner,stage)` 冪等 replay、古いバックアップで再発行なし | 単体＋隔離＋実クライアント | スクショ＋Core/Bridge JSON |
| V-04 | 設定差分 3 状態・冪等・世代バックアップ・messages 全キー・起動/reload/再起動×2 で保持 | 隔離スロット | SHA マニフェスト＋再検証 JSON |
| V-05 | アップグレード: 表示額=徴収額、COMMITTED→適用→読戻し、残高不足/失敗/再起動/disable 中/二重クリック/別個体・世代不一致で二重課金・誤適用なし | 単体＋隔離＋実クライアント | スクショ＋台帳/DB JSON |
| V-06 | XP 正常: 対応職のみ・1action=1baseXP・500base/日・メイン+20%/サブ50%・初回遡及なし・自動売却 OFF でも付与・collector/seller 除外 | 単体＋隔離ライブ | 単体結果＋Life DB 照会 JSON |
| V-07 | XP 負/境界: 固定時計で DAY_MISMATCH が DB 行数不変（無書込み）、時計後退、日跨ぎ、別日/別サイズ再送、再起動再構築、pending 中個体ブロック、上限超過切捨て、Life 不在で停止 | 単体（固定時計・一時 DB） | 単体結果（DB 行数前後含む） |
| V-08 | 引渡し guard: 対応 Companion なし/セッション切れ/権限なし/古い token/再接続/画面遷移で受取・育成不可、権利保持、一般郵便は不変 | 単体＋実クライアント | 単体結果＋スクショ |
| V-09 | `lookupDelivery`/`lookupRewardByKey`: 全 status 分岐、既存 inspect 回帰、三/四者一致、ABSENT/CONTRADICTORY 区別 | 単体（core） | テスト結果 |
| V-10 | 復元世代: マニフェスト不一致/欠落で新規発行 OFF・旧権利保持、部分復元で新規受領/確定 XP/課金が失われない（基盤未完の間は未実施・OFF） | 隔離 | マニフェスト＋JSON |
| V-11 | 実ロード照合: 正常版一致、誤 JAR ロード（負）で A/B/F OFF | 隔離 | ログ＋SHA |
| V-12 | 既存回帰: 自動売却 5 分既定・`minion-autosell`・既存パネル actionId/OP 確認・MinionStackRules・SellJournal v2 | 2-Bot＋単体 | 2 回連続 PASS 結果 |
| V-13 | 既存フィーチャ 5 分バッチ実配置〜リンク〜入金・XP 増分（5 分×2 周期） | 隔離ライブ（予算 900,000ms/回） | 2 回連続 PASS ログ/JSON |
| V-14 | 実クライアント `/menu` パネル表示・操作・スクショ（一覧/受取/アップグレード/権限/非対応案内） | 実クライアント | スクショ＋report |
| V-15 | 復元・ロールバック後の整合（全世代一致時に限る） | 隔離 | マニフェスト＋SHA |

- **ケース割当**: V-01/03/05/07/08/09/10/11/15 は単体（固定時計・一時 DB・合成 Ax DB）で境界/負を網羅し、V-02/03/04/05/06/08/12/13/14 の隔離ライブ・実クライアントは正常系＋観測可能な異常系のみ。固定時計は単体専用（本番 `LifeClock` は system）、隔離ライブの actions は停止中スロットの合成 Ax DB へ fixture 投入→起動後に増分観測（本番 DB 不使用、実施は別承認）。
- **候補 SHA 定義**: 実装コミット SHA＋Docs 差分 SHA-256＋ビルド JAR 各 SHA-256 の組を証跡に記録。
- **既知環境依存 2 件**: `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`。同一ケース・同一失敗理由を対照版で確認した場合のみ別記し、必須ケースの失敗・skip は PASS に含めない。
- **完了条件の整合**: 「gui.items.upgrade 除去」は R4-A7/R5-A2 の補助であり、単独では合格条件にしない（ネイティブ停止の実証 V-02 が条件）。

### R5 未確認（実装・隔離確認まで OFF）
- V-01〜V-15 のうち、特に V-02（`reload`/disable 競合・economy null）、V-03（Core 新 API・guard）、V-05（disable 競合）、V-07（同一 TX 日拒否）、V-10（復元世代基盤）、V-11（実ロード）は別承認後の隔離確認まで未確認。Core API/フック・Ax 連携・設定適用はそれぞれ別承認。

---

## R6 回答 — 独立パトロール D（R4 版）の P1-1・P2/P3 の解消（2026-12-20）

本節は R4-A/R5-A の適用書込み手順を**置換**し、優先する。全機能は再監査 GO・個別承認まで既定 OFF。

### R6-A（パトロール D P1-1: 裁定前の未裁定保存の排除）
- `Minion.setLevel(int)` は内部で `DataQueue.submit(saveMinion)` を無条件投入し、`markDirty()` も auto-save を誘発し得るため、**Fugu は `setLevel`・`markDirty`・`DataHandler.saveMinion` を一切呼ばない**（裁定前の保存を存在させない）。
- レベルの確定は **AxMinions `DataQueue` 内の単一タスク**で完結させる:
  1. 再照合: `SELECT id, level, actions, owner_id, type_id, location_id FROM axminions_minions WHERE location_id=?` を同一キュー上で実行し、`id == intent.individualId`、location/owner/type 一致、`level == fromLevel`、`actions >= requiredActions`、耐久世代表の現在世代 == intent.generation、対象 intent が当該個体の唯一 active、ロード済み実効 `requirements.money` が階段一致、plugin が有効（disable 処理中でない）を確認。不一致は**書込み・メモリ変更とも行わず** `QUARANTINED_MISMATCH`（行不在・読取不能も同様）。
  2. 一致時のみ同一接続で `UPDATE axminions_minions SET level=? WHERE id=? AND location_id=? AND level=?`（fromLevel 条件付き CAS）を実行し、更新行数 == 1 を確認（0 なら他書込みありとして隔離・無変更扱い）。
  3. 同じキュー内で直ちに `SELECT id, level, owner_id, type_id, location_id WHERE location_id=?` を読戻し、同一 `id`・`level == toLevel`・owner/type/location 一致を確認。不一致なら隔離（成功扱いしない・自動再適用/再課金/返金なし）。
  4. 読戻し一致後にのみ、同じキュー内で `Minion` 実体の非公開 `level` フィールド（`com.artillexstudios.axminions.minions.Minion`、ピン 1.0.20 で存在を確認）へ `toLevel` を反射設定し（以後の auto-save が toLevel を読むようにする）、メインスレッドへホップして同一オブジェクトが生存・世代一致の場合のみ公開 `updateArmour()`・`updateInventories()` を呼び表示を同期し、成功通知を出す。メインスレッドの同一性再確認が外れた場合は通知せず隔離ログ（DB は当該旧行のみ更新済み、新個体には触れない）。
  - 反射設定・SQL 接続・DataQueue のいずれかが利用不能/型不一致なら **A 機能 OFF（徴収前）**。反射・UPDATE・読戻しの往復は V-01/V-02/V-05 で隔離実測し、それまで A OFF。
   - 結果未確定の隔離は、同一個体・設置世代・from/toの競合操作を新規徴収前に耐久的に遮断する。元の操作が確定した、または非徴収・未適用で旧処理が終端したと証明できるまで解除しない。無関係な操作には広げない。
- 優先関係: 本節が R4-A #4/R5-A1 の「メインスレッドで setLevel を呼ぶ」手順に優先する。

### R6-B（P2/P3 の確定）
1. **actionId**: 計画 §3-D は R4-D/R5-B（`up_/sl_/mt_/cl_` + 26 字 base32、計 29 文字）に統一済み。受信時は正規表現 `^(up|sl|mt|cl)_[a-z2-7]{26}$` に加え、26 文字目（最終字）の未使用 2bit が 0 であること（非正規符号化拒否）を検証する。
2. **LifeSkillService SPI**: 既存メソッド・型・既存テストは不変。追加 default メソッド `recordAttributedActivity`（default `UNSUPPORTED`）と read-only 照会（`LifeActivityAcceptanceQuery`）は別承認の追加契約であり、旧プロバイダは「未確認＝付与停止」。
3. **受取権の権威**: 追補 §3.2.3 の「ローカル claimId/受取済み件数から復元」記述は R4-B/R5-B により置換（権威は Core の `(owner, stage)` 恒久キー＋`lookupRewardByKey`＋`lookupDelivery` の `FULFILLED_PROVEN`。ローカルファイルはキャッシュ・保留・未終端 1 件管理のみ）。
4. **A 金額表記**: 計画 §1 A を上流既定額の明示設定（63 キー、各ミニオン計 6,734,000、追補 §0 の本人確認記録）へ統一済み。
5. **EconomyIntegration**: 計画 §3-A を R4-A/R5-A（起動時登録・実効一致確認・常駐監視・drift 時 OFF/再登録、V-02 まで A OFF）へ統一済み。
6. **復元世代の台帳刻印（P2-6）**: 共有マニフェストだけに依存せず、Fugu の各台帳ファイル（intent/claim/XP event）のヘッダに `{restoreGenerationId, seq, prevHash, thisHash}` を刻み、追記・置換のたびにハッシュ連鎖を更新する。起動時に (a) 外部保全アンカー（マニフェスト）と (b) 全台帳ファイルの連鎖・世代 ID を突合し、1 ファイルでも世代・連鎖・SHA が不整合/欠落/古い場合は A/B/F の新規処理を OFF とし旧権利を保持する（ファイル単位の部分巻戻しを検知）。復元・ロールバックは世代単位のみ承認。
7. **entitlementType**: `minion_reward`（固定文字列）。`lookupRewardByKey`・`lookupDelivery`・`EntitlementClaimGuard` はすべてこの固定値で判定する。
8. **DAY_MISMATCH**: 新規 `recordAttributedActivity` の戻り列挙 `AttributedActivityResult.Status`（例: CONFIRMED / DUPLICATE / DAY_MISMATCH / REJECTED / TEMPORARILY_BLOCKED / LOOKUP_UNAVAILABLE）で表現し、既存 `ActivityRecordResult.REASON_CODES` 20 種の closed set は変更しない。
9. **F の職マッピング根拠**: ユーザー確認記録（2026-12-20 質問ツール回答「アクション比例＋日次上限（推奨）」の選択肢説明: Miner→採掘師、Lumber/Farmer→農林料理師、Fisher→漁師、Crafter→鍛冶職人、Slayer→探検家、Collector なし）に基づく確定仕様。変更時は再確認。
10. **参照更新**: 06:46版の保留案を参照。3b329fbfを返却済み・承認済みと扱わない。

### R6 検証追加（V-05/V-02 の必須ケース）
- **裁定前保存が存在しないことの証明**: `setLevel`/`markDirty`/`saveMinion` 未呼出しのスパイ／バイトコード静的チェック＋隔離で (a) 裁定不一致時に DB 行・メモリ・装甲が不変 (b) 一致時のみ UPDATE 1 行→読戻し一致→表示更新の順に進むことを単体・隔離で確認。
- **UPDATE CAS 失敗（0 行）・読戻し不一致・反射不能・DataQueue 停止・disable 競合**: すべて書込みなしまたは隔離（成功通知なし・再課金なし・新規個体へ無影響）。
- 上記が V-01/V-02/V-05 で未確認の間は A 機能を開放しない。

## 07:06版の静的監査による訂正（R7案・返却保留）
本節と上の訂正がR4〜R6の旧手順に優先する。A/B/Fの新規処理は契約・実装・別承認の証拠が揃うまでOFF。既存の権利、一般郵便、売却運用、バニラの既存状態表示は維持。受取・育成は対応Companionと既存売却権限の両方が必須。費用案、XP数値・職対応は提出側記録であり、本人承認の根拠が確認できるまでは承認済みとしない。

- **A 強化**（元310–315,387–393,410）：キュー外の停止保存を含む全レベル書き手と共通の排他が必要。DB・メモリ・耐久な適用証跡を同じintentに結び、現在レベルだけでは確定しない。監視・次tick再登録は補助に留め、標準操作の停止を実決定点で証明する。課金開始前と不可逆な確定直前に本人・現行Companion世代と売却権限を同一操作に紐付け再確認し、失効・不明なら進めない。既に徴収した場合は照合まで意図を保持し、再課金・自動返金・再適用しない。V-02/V-05の開放条件に停止時の永続値とロック保持を含める。
- **B 報酬**（元321–329,402、計画80–81）：発行と実引渡しの直前に、権威記録の固定選択を正規Ax IDへ変換し、実物PDCの種別と等値を確認。許可7種でも別種・不明なら権利を保持して停止。世代と内部連鎖だけでなく、復元対象外の最新確定の高水位と各正本を照合（または基準以降の無書込みを証明）。同一世代内の古い正当な接頭辞も最新と誤認せず、不明なら新規発行・再付与を停止し旧権利を保持。V-03/V-10にそれぞれの否定条件を明記。
- **F XP**（元278,332,335–337,361）：予約日の照合とXPの付与は同じLife処理内に維持。隔離も予約に残し、放棄や確定を証明できない間は水位保持。付与なし観測は副作用なしで同じ正本に記録する。V-07は行数だけでなく保存値（XP、時計、関連行）も比較する。
- **UI**（元282–285,329,397）：29字の正規表現を維持し、権威側の一時表に操作種別・確認段階・対象・価格・接続／画面世代を固定。受信種別、本人、世代、確認段階が一致する未使用のものだけ一度受理。種別が違う操作や失効は副作用なし。
- **履歴**：06:46版3b329fbfは原本と全文保留案を保存したが未返却。07:06版も未返却。実機・実害は未確認。

---

## R7 回答 — 07:06版 監査訂正（返却保留）への契約確定（2026-12-20）

本節は R4〜R6 の旧手順に優先する。**A/B/F と新規 UI 操作は契約・実装・別承認の証拠が揃うまで既定 OFF**。既存の権利・一般郵便・売却運用・バニラの既存状態表示は維持する。

### R7-0 本人確認記録（費用案・XP 数値・職対応の承認根拠）
2026-12-20の質問ツール回答として提出者が記録した内容（436の本人決定以外は、今回の監査で元回答や対象範囲を独立照合できていない）:
- スコープ: A〜G すべて。
- A 支払い: 「Core台帳で確実に徴収（推奨）」→ 再確認で「上流既定の金額を設定して徴収（推奨）」＝ seller を除く 7 種 × Lv2〜10 の 63 キーを 1,000 / 3,000 / 10,000 / 20,000 / 50,000 / 150,000 / 500,000 / 1,000,000 / 5,000,000（各ミニオン計 6,734,000）へ明示設定。現行配備は全 0 円であることを提示済み。
- A 不確定時: 「保留・隔離で保持（推奨）」＝自動返金・自動再課金・記録削除なし。
- B 入手: 「全職コンプリート型」／「受取時に7種から選ぶ」／「`/menu` から手動受取」／配置権限は「誰でも配置可にする（推奨）」（`place-permissions: false`、配置上限既定 5 は維持）。
- E: 「5分・全ミニオン」（対象は非 seller 全ミニオン、稼働不問、日次上限なし維持）。
- F: 「アクション比例＋日次上限（推奨）」／上限は「base XP で 500 上限（推奨）」／付与は「自動売却と独立して付与（推奨）」。選択肢説明の職対応（Miner→採掘師、Lumber/Farmer→農林料理師、Fisher→漁師、Crafter→鍛冶職人、Slayer→探検家、Collector なし）を本人が選択。
- 受取・育成の対象: 監査記録の本人決定（05:50 JST）「対応 Companion かつ `fugu.minion.sell` 有効。バニラ `/menu` は既存状態表示のみ」を維持。
- D UI: 「/menu パネル拡張（推奨）」。
（436は本人決定を確認済み。それ以外は照合前の提出者申告とし、実装・設定適用・本番・検証は全項目別承認。）

### R7-A 強化（排他・実決定点・同一 intent 結び付け・実行時再認可）
1. **全レベル書き手との共通排他**:
   - レベルの全書き手を列挙: `Minion.setLevel` 内部保存（Fugu は呼ばない）／Fugu の DataQueue 適用タスク／auto-save（DataQueue）／設置・撤去・reset・extraSlot（DataQueue）／`AxMinionsPlugin.disable()` の直接同期保存（キュー外）。
   - 依存順や受入フラグは補助。新規受入を止め、既に認可済み又は進行中の適用が安全に決着・引継ぎしたことを待ち合わせてから、キュー外のAx停止保存へ移る。適用と停止保存が共通排他・同じ世代で裁定できない構成は徴収前からA OFF。
   - DB・メモリ・耐久証跡を同一 intent に結ぶ: (1) DataQueue 同一タスクで再照合→`UPDATE ... WHERE id=? AND location_id=? AND level=fromLevel`（CAS）→行数 1 確認→SELECT 読戻し（id/level/owner/type/location）一致 (2) 一致後にのみ同一タスク内で `level` 反射更新（以後の auto-save が toLevel を読む） (3) **同一タスク内で fsync 付き適用証跡**（intentId・DB 行スナップショット SHA-256・読戻し値・タスク通し番号・時刻）を台帳へ追記し、追記完了後にのみ `APPLIED_VERIFIED` とする（追記失敗は `APPLIED_UNVERIFIED_RECEIPT` で保持し、成功通知・再適用・再課金なし。証跡追記のみ再試行）。現在レベル一致だけでは成功としない。メインスレッドは同一オブジェクト・同一世代を確認して `updateArmour()`/`updateInventories()`・成功通知。
2. **標準操作の停止を実決定点で証明**:
   - ネイティブの実決定点は `MinionInventoryListener` の `EconomyIntegration.getBalance(player) < money`。Fugu の fail-closed `EconomyIntegration` は呼出しのたびに（プレイヤー・要求額・返却値・時刻・呼出し通し番号）を呼出し監査ログへ記録し、V-02 ではネイティブ GUI クリック時に **この実決定点へ到達して `0 < money` で失敗したこと（呼出し監査ログ）＋レベル/残高/統計/アイテム不変** を証拠化する。到達が観測できない・他プロバイダが実効・例外時は A OFF。
   - 常駐監視・次 tick 再登録は補助（補助であることを明記）。`hooks.economy: custom`・起動時登録・`gui.items.upgrade` 非表示は補助防衛。V-02 は起動／`/axminions reload` 直後連続クリック／再起動×2／config 変更（money を 0 に戻す改変を含む）／disable 競合で実決定点到達と不変を確認し、停止時の永続値とロック保持も証拠化する。1 つでも未確認なら A OFF。
3. **課金開始前と不可逆確定直前の実行時再認可（同一操作へ束縛）**:
   - `PREPARED` に `playerUUID`・`companionSessionGeneration`（`CompanionSessionService` の現行世代）・権限確認結果・individualId/generation を固定。Core 送信前に「オンライン・`fugu.minion.sell` 有効・`verifyCurrent(player, sessionGeneration)` 一致・ゲーム状態/世代一致」を再確認。失効・不一致・不明なら**課金せず** `FAILED_PRECHECK`（耐久ログ）。
   - 課金送出および不可逆UPDATEそれぞれで本人・現行Companion・売却権限・世代を再確認し、失効と各副作用を同じ有効性境界で裁定する。非同期の読み取りだけでは代用不可。不能・不明なら実行しない。既に徴収済みなら耐久保持し、再課金・自動返金・再適用なし。
   - 既に徴収済みで確定前に失効した場合も同様に保持し、自動処理しない。

### R7-B 報酬（正規 ID/実物 PDC 一致・復元対象外の高水位）
1. **発行前と実引渡し直前の種別・実物一致**:
   - 権威記録の表示名を明示マップで正規 Ax ID（`miner`/`lumber`/`farmer`/`fisher`/`crafter`/`collector`/`slayer`）へ変換し、`MinionTypes.valueOf(id)` で生成した実物 `ItemStack` の PDC を確認: `Keys.MINION_TYPE == 正規ID`、`Keys.LEVEL == 1`、`Keys.STATISTICS == 0`、`Keys.CHARGE == 0`。確認結果（`minion_type`, `item_sha256`）を entitlement payload に固定し、発行 intent に保存。生成物・PDC が不一致/不明なら発行しない。
   - 実引渡し直前（Core の `minion_reward` 用検証＋`EntitlementClaimGuard` 最終段）で payload の `item_b64` を復号し、`Keys.MINION_TYPE` が payload の `minion_type`・権威記録・正規ID と完全一致し、`item_sha256` も一致することを確認。許可 7 種の別種であっても不一致なら**権利を保持して停止**（entitlement AVAILABLE のまま・claim 取消/未配置遷移・インベントリ無変更・リトライで別種を配らない）。payload 検証は Core 側の `minion_reward` 専用検証として別承認。
2. **復元対象外の最新確定高水位と各正本の照合**:
   - 復元対象外の外部台帳に、操作ID・現行世代・対象正本を束縛した未確定記録を、各不可逆な操作の前に耐久化する。各正本の内容と同一操作の確定結果を照合できた時だけ外部に確定を追記する。後追いハッシュだけ、件数だけでは代替不可。
   - 起動時・新規発行/付与/適用の前に、各正本の最新確定値（Core は新設 read-only API、Fugu は台帳 head、Life は照会/DB 世代、Ax は probe＋バックアップ世代）が外部アンカーの高水位と一致（または基準以降の無書込みを証明）することを確認。**同一世代内の古い正当な接頭辞**（例: 1 イベント前の SHA 正しい台帳）でも seq/hash がアンカー高水位未満なら古いと判定し、新規発行・再付与・課金・付与を停止して旧権利を保持（アンカー欠落・読取不能も OFF）。
3. **V-03/V-10 否定ケース**: 別種 PDC 混入、別 claimId での同一 (owner,stage) 再発行、古い正当接頭辞への巻戻し、外部アンカー欠落、部分復元、Core/Fugu/Life/Ax の世代不一致をそれぞれ独立ケースにし、権利保持・新規処理停止を証拠化する。

### R7-F XP（同一処理内維持・隔離予約保持・NO_GRANT 記録・保存値比較）
- 予約日の照合（`attributionDayKey`）と `JOB_XP` 付与は `recordAttributedActivity` の**同一 SQLite TX 内**で維持（R5-F の適用順序どおり）。
- 隔離（`DAY_MISMATCH`・`QUARANTINED`・照会不能・例外）も**予約から除かず**、放棄・確定を権威側の同一世代・同一操作 ID・未受理/終端の証明で確認できるまで水位・予約を保持。自動解除・別日再送なし。
- NO_GRANTは付与・予約・日次枠の記録と区別。棄却が確定し未解決の予約と重ならない範囲に限り、同じ正本に個体・観測世代・時刻・from/toを固定して観測カーソルだけを一度前進させる。XP・予約・上限を変えない。停止中分・上限切捨て・日跨ぎ不明分を再開後に遡及加算しない。
- V-07 は行数比較に加え、**保存値**（XP、clock watermark、関連行の値・ハッシュ）の前後一致を証拠化する。

### R7-D UI（権威側一時表の固定項目と確認段階）
- 29 文字形式 `^(up|sl|mt|cl)_[a-z2-7]{26}$` を維持（追加接頭辞なし）。
- サーバー側一時表の各エントリに `{playerUUID, token, opType(up/sl/mt/cl), confirmationStage, target(individualId/generation/owner または milestoneStage/typeId), price(moneyMinor/currencyId または なし), connection/sessionGeneration, panelGeneration, issuedAt, expiresAt, used}` を固定保持。
- 受信時は「token 形式・長さ・最終字未使用 2bit=0」「本人一致」「現行セッション世代・パネル世代一致」「未使用・期限内」「`actionId` の操作種別が一時表の `opType` と一致」「一時表の `confirmationStage` が現在の操作段階（選択→確認→実行）と一致」「対象・価格が表示時スナップショットと不変」をすべて確認し、一致する未使用エントリだけを一度受理（副作用前に原子的 remove）。種別違い・段階違い・失効・再利用は副作用なしで拒否。

### R7 未確認（変更なし・すべて別承認後）
- V-01〜V-15 の隔離確認、Core 新 API/フック、Ax 連携、設定適用、実機検証は未実施・未確認。契約文の整備は監査 GO ではない。実装は別承認。

## 07:12版の監査訂正（R8案）
R7以前の対象記述に優先する。07:12版は返却保留。受取・育成は対応Companionと売却権限の両方が必要。A/B/Fと新規UIは前提を証明できるまでOFF。既存権利・一般メール・既存の状態表示は変更しない。

- **A**（元442–450）：停止保存との排他は進行中の処理を含む。手順が扱えないタイミングでは新規徴収不可。適用証跡の書き漏れがあっても、現在レベルだけで事後に成功証拠を再生成せず保留。V-02では有償時の数量比較と、設定0・プロバイダ欠落など比較だけでは拒否できない場合の別ゲートを区別。別ゲートがなければ未対応、標準側まで止まるとは表明しない。
- **Bと復元**（元458–460）：事前の未確定記録と、正本ごとの同一操作・現行内容の証拠を両端で照合。正本だけ確定して外部が未確定、外部が読めない、同じ件数で内容が別、旧接頭辞へ戻った場合は再開しない。既存権利は保全。V-10に正本確定と外部記録の間の中断を追加。発行・受取の選択種と実物照合は改善を維持。
- **F**（元115–118,279,464–465）：未確定予約は保持し、処理済み観測カーソルと別管理。V-07の範囲に日跨ぎ後の正常窓、停止再開、同じ観測の再読、予約と重なる観測の拒否を含める。
- **UIと承認**：操作種別・確認段階の固定は維持。費用案やXP値・職対応を本人確認済みと扱うには再確認可能な原記録が必要。実機・実装・着工・統合はそれぞれ未承認。

---

## R8 回答 — 07:12版 監査訂正（返却保留）への契約確定（2026-12-20）

本節は R7 回答を補強し、優先する。**A/B/F と新規 UI 操作は契約・実装・別承認の証拠が揃うまで既定 OFF**。既存権利・一般郵便・売却運用・既存状態表示は変更しない。

### R8-0 本人確認の再記録（2026-12-20・質問ツール回答）
以下は質問ツールを通じて本人に再提示し回答を得たという提出側の記録。監査で元回答を独立照合した記録ではない:
1. 質問「Aのアップグレード金額を上記で確定してよいですか？」（選択肢: seller を除く 7 種 × Lv2〜10 の 63 キー＝Lv2 1,000 / Lv3 3,000 / Lv4 10,000 / Lv5 20,000 / Lv6 50,000 / Lv7 150,000 / Lv8 500,000 / Lv9 1,000,000 / Lv10 5,000,000、各ミニオン合計 6,734,000、Core 台帳で徴収）→ 回答「**この金額で確定（推奨）**」。
2. 質問「FのXP上限・レート・職対応を上記で確定してよいですか？」（base XP 500/人/日・メイン +20% で最大 600／サブ 50% で最大 250、1 アクション=1 base XP、Miner→採掘師、Lumber/Farmer→農林料理師、Fisher→漁師、Crafter→鍛冶職人、Slayer→探検家、Collector なし、自動売却 ON/OFF と無関係）→ 回答「**この内容で確定（推奨）**」。
3. 質問「B・E・D・不確定時の扱いを上記で確定してよいですか？」（B: 全職 Lv10/20/…/100 ごとに 1 体・最大 10 体、受取時に 7 種から選択、`/menu` から手動受取、seller 除外、`place-permissions: false`。E: 5 分間隔・非 seller 全ミニオン・日次上限なし維持。A 不確定時: 保留・隔離（自動返金/再課金/削除なし）。D: `/menu` パネル拡張。受取・育成は対応 Companion＋`fugu.minion.sell` 必須、バニラは状態表示のみ）→ 回答「**すべてこの内容で確定（推奨）**」。
- 本人原回答を照合するまでは、件名・範囲・日付の記録が揃った提出側申告として扱う。受取・育成の対応Companionと既存売却権限の要件のみ本人決定を確認済み。実装・設定適用・本番・検証は別承認。

### R8-A 停止保存との共有排他・証跡・実決定点
1. **停止保存を含む排他（共通ロック＋停止バリア）**:
   - 進行中の適用全体に加え、Axのキュー外停止保存も同じ停止境界に参加する。新規受付を閉じ、完了待ちを確認するか、旧処理が永続・メモリのいずれにも書けなくなった根拠を得た場合だけ停止保存が進む。待ち時間超過の記録・依存順・新規徴収停止だけでは同時実行中の操作を排除できない。この境界に参加できない構成では徴収前からA OFF。
   - 停止中に確定できなかった intent は `APPLIED_PENDING_VERIFY` / `STOP_UNRESOLVED` で保持し、再起動後は「新規課金・新規適用を当該個体について遮断したまま」証跡と DB を照合する。**手順が扱えないタイミング（ロック取得不能・キュー停止・フラグ不明）では新規徴収を行わない**。この共有排他が V-05 で確認できない構成は徴収前から A OFF。
2. **現在レベルから成功証跡を再生成しない**:
   - 適用証跡（intentId・DB 行スナップショット SHA-256・読戻し値・タスク通し番号・時刻、fsync）の追記に失敗した場合、または証跡欠落を検出した場合は `APPLIED_UNVERIFIED_RECEIPT` として保留し、**DB の現在 level が toLevel であっても事後に成功証跡を再生成せず**、成功通知・APPLIED_VERIFIED 化・再適用・再課金・自動返金をしない。復旧は元タスクの記録が完全に一致した場合のみ。現在レベルだけでは確定しない。
3. **実決定点の証明と別ゲートの区別**:
   - fail-closed `EconomyIntegration.getBalance` は `-1.0` を返す（`-1 < money` は money ≥ 0 の全価格で成立するため、設定 money が 0 へ戻された場合も比較で拒否できる）。呼出しのたびに（player・要求額・返却値・時刻・通し番号）を呼出し監査ログへ記録する。
   - V-02では残高比較が呼ばれる場合と、プロバイダ不在等で比較自体を通らない場合を分離する。登録やポーリングは後追いの観測。後者にも操作の実決定点で止める独立の防御が必要。不明な構成ではA OFF、標準側が止まったとは表明しない。
   - V-02/V-05 の開放条件に、停止中の永続値（DB level、intent 状態、証跡）とロック保持（再起動後も当該個体の新規課金・適用が遮断されていること）を含める。
4. **実行時再認可の同一有効性境界**:
   - 課金送出前と不可逆 CAS UPDATE 直前に、本人オンライン・現行 Companion セッション世代一致（`CompanionSessionService.verifyCurrent`）・`fugu.minion.sell` 有効・対象個体/世代一致を、それぞれの副作用と同じ有効性境界で再認可する（非同期の事前読み取りキャッシュのみで代用しない）。失効・不一致・不明なら当該副作用を実行せず、徴収済みなら意図を耐久保持（再課金・自動返金・再適用なし）。スレッド安全な照会が V-02/V-05 で確認できない間は A OFF。

### R8-B 復元対象外アンカーの両端照合（事前未確定記録と確定記録）
- 外部アンカーは「後追いのハッシュ・件数」ではなく、**不可逆操作の前に耐久化する未確定記録**と、**正本確定後にのみ追記する確定記録**の 2 相にする:
  1. 操作前に `PENDING(opId, generationId, store, 対象個体/段階, 意図ダイジェスト, 期待する正本seq/内容ハッシュ)` を外部アンカー（復元対象外・fsync）へ追記。
  2. 操作ごとに必要な全正本と段階を事前に固定する。Coreと本人保存の受領証拠、Axの同一個体・世代・intentの適用記録、Fugu台帳、Lifeの受理証拠のうち当該経路に必要なもの全てを同一操作として照合してからCONFIRMEDを記録する。件数や現在値だけでは不十分。ひとつでも未確定なら再開・再送しない。
  3. 起動時・新規操作前に、外部アンカーの最新確定高水位と各正本の head を照合し、`PENDING` の未解決、正本だけ確定して外部未確定、外部が読めない、同じ件数で内容が別、同一世代内の古い正当接頭辞への巻戻し、外部欠落を検出した場合は**再開しない**（A/B/F の新規処理を OFF、既存権利は保全）。自動での再発行・再付与・記録削除なし。解消は運用者の照合手順（原本証跡の一致確認）のみ。
  4. V-10 に「正本確定と外部記録の間でのクラッシュ／中断」「外部未確定のまま正本のみ確定」「同一件数・別内容」「旧接頭辞への巻戻し」を独立ケースとして追加。V-03 に別種 PDC 混入・別 claimId 再発行（否定）を維持。

### R8-F 未確定予約と処理済み観測カーソルの分離
- 予約台帳（未確定・隔離・確定済み予約）と、処理済み観測カーソル（個体 ID・世代・最後に処理した action 値・日キー・最終観測時刻）を別管理する。
- 未解決予約と重ならない確定NO_GRANTは観測カーソルのみ一度前進する。停止中や日跨ぎの不明区間は加算しない。再開時、未確定予約との重なりがなく同一個体・現行世代の信頼できる最初の観測だけを無付与の新ベースラインとして同一正本へ耐久化し、以後の増分のみ算入する。未解決と重なる場合は観測位置も予約も維持。
- 隔離・照会不能・例外の予約は予約台帳に残し、権威側の同一世代・同一操作・未受理/終端証明なしに解除しない。
- V-07 に「日跨ぎ後の正常窓」「停止→再開」「同じ観測の再読（カーソル不変・XP 不変）」「予約と重なる観測の拒否」を追加し、行数だけでなく保存値（XP・clock watermark・関連行の値/ハッシュ）の前後一致を証拠化する。

### R8-UI 変更なし
- 29 文字形式・一時表項目（opType / confirmationStage / target / price / connection-session / panelGeneration / used / expiry）と受信時全一致検証は R7-D のとおり。UI・操作種別・確認段階の固定を維持する。

### R8 未確認
- R7 未確認に同じ。実装・設定適用・実機検証・統合・本番・CLOSED はすべて別承認であり、本追補は契約文の整備に限る。

## 07:17版の静的監査訂正（R9案・未返却）
対象項目は前の手順よりこの訂正を優先する。07:17版は返却保留。強化の停止と進行中の処理が衝突しない裁定、復元で関係する全正本の同一操作証拠、XP再開時の無付与の起点が必要。各経路は前提を満たすまではOFF。受取・育成の既存権限制限、権利・通常郵便・既存状態表示は維持。

- A（元499–505）：タイムアウトは未決着の記録に過ぎない。停止保存側を含む共通の排他または旧処理がもはや書けない保証が必要。V-05では待機が解けた後の旧処理の再開も含めて不変を判定する。V-02のポーリングは実決定点のゲートとして扱わない。権限失効と副作用を同じ境界で判定し、現在レベルから証拠を再生成しない改善は維持。
- B（元511–515）：事前未確定記録は維持。復元時に正本を省略せず、各経路で関係する正本と状態を全件確認する。不明なら未確定のまま、新規発行や再付与なし。
- F（元518–521）：旧日最終観測→新日の初回を無付与の起点として保存→次の同一日・同一世代の正常な窓でのみ付与。途中再起動・停止→再開でも同じ。不明な予約が重なる間は凍結。V-07に観測カーソルと日枠・関連保存値の確認を加える。
- 承認（元491–495）：本人回答への独立照合はできていないため、費用・XP・その他運用値は提出側記録と表示する。UI形式・権限維持を、実装・試験・配備・統合の承認と同一視しない。

---

## R9 回答 — 07:17版 監査訂正（返却保留）への契約確定（2026-12-20）

本節は R8 のうち停止バリア・実決定点・復元正本集合・XP 再開起点の記述を置換し、優先する。**A/B/F と新規 UI 操作は前提を満たすまで既定 OFF**。本人回答の独立照合は監査側で未実施のため、費用案・XP 値・その他運用値は提出側記録として扱う。既存権利・一般郵便・既存状態表示は維持。

### R9-A 停止バリア（タイムアウトで進めない）と実決定点
1. **共通排他・停止バリア（fenced gate + 完了待ち）**:
   - Fugu は `applyGate`（単一ロック）と単調増加の `applyEpoch` を持つ。DataQueue の適用タスクは (a) ロック取得前に gateClosed/epoch を確認し、閉じていれば**何も書かず**中止 (b) ロックを取得して再確認 (c) 再照合→CAS UPDATE→読戻し→メモリ level 反射→適用証跡 fsync を**ロック保持中に同じ DataQueue タスク内で**完了 (d) ロック解放。
   - 停止要求を受理した時点で新規徴収・適用の受入とキュー投入を先に閉じる。停止境界ではロック内で世代を閉じ、開始済みの適用の安全な終了を待つ。キュー内の未開始操作はゲート・世代不一致で無変更停止。時間切れや依存順だけではAxの停止保存へ進んだ根拠にしない。Ax単独停止・reloadを含め排他を証明できない構成は徴収前からOFF。
   - ロック待ちがハングする可能性（JDBC/fsync のハング）を排除できない構成・待機が解けた後の旧処理不変を V-05 で証明できない構成は**徴収前から A OFF**（タイムアウトを根拠に停止保存へ進まない）。停止中に確定できなかった intent は `APPLIED_PENDING_VERIFY` / `STOP_UNRESOLVED` で保持し、再起動後も当該個体の新規課金・適用を遮断したまま証跡と DB を照合する。
   - V-05 必須ケース: 各状態（PREPARED／CAS 実行中／CAS 後・読戻し前／読戻し後・証跡書込み中）での disable・再起動・reload、および「待機が解けた後に旧処理が再開しても書かない」こと、停止中の永続値（DB level・intent 状態・証跡）とロック保持（再起動後も当該個体が遮断）を確認。
2. **実決定点の証明（ポーリングはゲートにしない）**:
   - `getBalance` は `-1.0` を返し、呼出しごとに（player・要求額・返却値・時刻・通し番号）を呼出し監査ログへ記録する。V-02 で「残高比較が呼ばれる経路」は**実決定点の呼出し監査ログ到達＋`-1 < money` 失敗＋レベル/残高/統計/アイテム不変**を証拠化する。
   - 「プロバイダ不在（null）等で比較自体が呼ばれない経路」は、常駐監視・次 tick 再登録・設定 `custom` を**ゲートとして扱わない**（後追い観測に過ぎない）。操作の実決定点で止める独立の防御（Core/Ax 側の承認済みフック、または bypass 不能と実証された設定無効化）が実装・確認されるまで、この経路については **A OFF とし、標準側が止まったとは表明しない**。V-02 は両経路を分離して記録する。
3. **実行時再認可の同一境界**: 課金送出前と不可逆 CAS UPDATE 直前（ロック内）に、本人オンライン・`CompanionSessionService.verifyCurrent` の現行世代一致・`fugu.minion.sell` 有効・対象個体/世代一致を、**それぞれの副作用と同じ境界で同期判定**する（キャッシュ・非同期事前読み取りで代用しない）。失効・不一致・不明なら当該副作用を実行せず、徴収済みなら意図を耐久保持（再課金・自動返金・再適用なし）。スレッド安全な同期判定が V-02/V-05 で確認できない間は A OFF。
4. R8 の「現在レベルから成功証跡を再生成しない（`APPLIED_UNVERIFIED_RECEIPT` で保留）」を維持。

### R9-B 復元時の全正本照合（経路別の正本集合を省略しない）
- 外部アンカーの `PENDING` には当該経路の**全正本と確認項目を事前に列挙**し、`CONFIRMED` は列挙した全正本が同一操作・同一内容・同一世代で一致した場合のみ追記する。1 つでも未確定・読取不能・内容不一致・省略は `PENDING` のまま固定し、再開・新規発行・再付与・課金・適用・付与を行わない（既存権利は保全、自動修復なし）。

| 経路 | `PENDING` に固定し `CONFIRMED` 前に全件照合する正本・項目 |
|---|---|
| アップグレード課金・適用 | Core: charge operation/ledger（冪等キー・player・金額・通貨・COMMITTED）／AxMinions H2: `axminions_minions` 行（individualId・location_id・owner・type・level・actions）／Fugu: intent ジャーナル＋適用証跡（タスク通し番号・スナップショット SHA）／外部アンカー／復元世代（Core・Ax・Fugu） |
| マイルストーン発行 | Core: operations＋entitlements（恒久キー `(owner,stage)`・type=`minion_reward`・payload hash）／Fugu: claim キャッシュ・意図・選択種固定／Life: 達成判定に使ったプロフィール世代・スナップショット（利用する場合）／外部アンカー／復元世代（Core・Fugu・Life） |
| マイルストーン受領確定 | Core: entitlement 状態 FULFILLED・claim_attempt CLAIMED・claim-proof journal（attempt/entitlement/operation/player/payloadSha/saveGen/savedDatSha・CORE_CONFIRMED/PRUNED）／playerdata 保存証跡（保存世代）／Fugu: milestone 状態・選択種・`item_sha256`／外部アンカー／復元世代（Core・Fugu・playerdata） |
| 生活職 XP（付与操作） | Life: 同一親・claim・branchの受理結果（source/op/parent/count/digest/acceptedDay/job/actionKey）／Fugu: XPイベント・予約・観測カーソル／外部アンカー／復元世代（Life・Fugu） |

- 上記は経路ごとに省略不可。V-10 に「いずれか 1 正本の欠落・読取不能・同件数別内容・正本のみ確定／外部未確定・旧接頭辞巻戻し」の否定ケースを各経路分追加する。

### R9-F XP 再開時の無付与起点（BASELINE）と凍結
- 観測カーソル: `{individualId, generation, owner, type, actionKey, dayKey, runEpoch(起動/停止再開ごとに更新), lastAction, lastObservedAt}` を単一ジャーナルで管理。
- **無付与起点（BASELINE_NO_GRANT）**: 次のいずれかに該当する最初の観測は、XP・予約・日次上限を一切変更せず、同一ジャーナルへ `BASELINE_NO_GRANT(fromAction, toAction, dayKey, runEpoch, observedAt)` を記録してカーソルを現在値へ前進させる（以後の同条件の観測増分のみ付与対象）:
  1. 日キーが変わった後の新日初回観測（旧日の最終観測 action → 新日初回 action は無付与）
  2. プラグイン起動・再起動・停止→再開後の初回観測（途中で加算された可能性がある差分は無付与）
  3. 個体 ID・世代・所有者・種類の連続性が変わった/不明だった後の初回観測
  4. 未解決予約との重なりで凍結していた状態が解消された後の初回観測。凍結を解いた最初の観測は必ず無付与の起点とする。
- 未解決の予約（PENDING/隔離/照会不能）と重なる区間は**凍結**し、観測カーソルも予約も進めない。凍結解除は権威側の同一世代・同一操作・未受理/終端証明がある場合のみで、解除後は必ず上記 BASELINE から再開する。
- 通常付与は同じ日・runEpoch・個体・世代で無付与起点以後、未解決予約と重ならない観測だけ。上限付近では残枠と増分の小さい方だけを予約・付与し、超過分のみ棄却する。残枠ゼロ、対象外、差分ゼロでは全量NO_GRANT。付与可能分がある場合、無付与部分だけを先確定して観測カーソルを進めない。
- V-07 は「旧日最終→新日初回は無付与 BASELINE」「翌同一日・同一世代の正常窓で付与」「途中再起動・停止→再開後の初回は無付与」「同じ観測の再読でカーソル・XP 不変」「予約と重なる観測の凍結（カーソル・予約とも不変）」「観測カーソル・日枠・関連保存値（XP・clock watermark・ジャーナルハッシュ）の前後一致」を必須ケースとする。

### R9-UI・承認
- UI は R7-D/R8-UI から変更なし（29 文字形式・一時表項目・全一致検証・種別/確認段階/世代/本人/未使用/期限）。
- 費用案・XP 値・職対応その他は提出側記録であり、監査側の独立照合が済むまで本人承認済みとは表示しない（受取・育成の対応 Companion＋既存売却権限のみ本人決定確認済み）。実装・設定適用・実機検証・統合・本番・CLOSED はすべて別承認。

## R10（07:24版の文書監査訂正）
対象項目はR9以前に優先する。実装・設定適用・隔離試験・統合・本番・CLOSEDはすべて別承認。A/B/Fと新規UIは、実装と個別開放条件の証拠が揃うまでOFF。既存権利・通常郵便・既存表示は維持。

| 確定経路 | 外部PENDINGに固定する参加正本と最終証拠 |
|---|---|
| XP付与あり | Fuguの観測・予約と、Lifeの同一操作の受理結果と関連正本。予約確定とLife受理日・内容を照合後のみ確定。 |
| 観測のみ BASELINE_NO_GRANT / NO_GRANT | Fuguの同一個体・世代・runEpoch・日キー・from/toについて耐久観測記録と観測カーソルの一体記録、外部アンカー。Lifeへ送らず、Lifeの受理記録を要求・生成せず、XP・予約・日枠を変更しない。未確定予約と重なるか照合不能ならカーソルも変えない。 |

既にLifeへ送ったか不明な操作は、無付与観測へ付け替えない。復元時に全体の世代を照合する既存の要件は保つ。V-07/V-10では、無付与起点と全量棄却にLife書込みがないこと、残枠10・増分15なら10だけ予約・付与され残り5を棄却すること、重複・再起動後に二重計上しないことを別々に判定する。
停止要求時は新規受付・投入を先に止め、未開始操作は無変更で破棄、進行中の仕事と停止保存が重ならないことが開放条件。安全な待合せを保証できないものはA OFF。テスト未実施を成功の根拠にしない。
費用・XP数値等の本人原回答は未照合の提出側記録。対応Companionかつ既存売却権限が受取・育成に必須という本人決定のみ確認済み。
