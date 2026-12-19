# B-302 実装契約追補 — 監査返却（保留）・独立パトロール D・ユーザー再確認への回答

- 状態: **計画・着工保留（再監査 GO 待ち）**。本文書は監査返却 `blocked` と独立パトロール D の指摘、および追加ユーザー確認への実装契約上の回答。監査 GO（P0/P1=0）まで実装・起動・検証スロット操作・配備を開始しない。
- 日付: 2026-12-20
- 基準: `docs/batches/B-302-MINION-OVERHAUL.md`（監査修正版 `EBB7709B…`）＋ `docs/audits/2026-12-20-minion-overhaul-analysis-and-design.md`（監査修正版 `A851950E…`）＋本追補。監査修正版と本追補が食い違う場合は、より厳しい側（安全側）を採る。
- 監査受付: `689d3c5b70c62926224a1b32a15c5797feb643c83265f9c62aa530d17bbe44d0`（返却判定は `docs/audits/2026-12-20-B-302-plan-audit.md`）
- 独立パトロール: `docs/audits/2026-12-20-B-302-plan-patrol-4-D.md`（A/B/C は到着後追記）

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
