# B-136 PAY — `/pay` と詳細からの送金

状態: **サーバー側実装・単体/統合PASS（2026-11-15）。未CLOSED。** B-136-0/A/B/C（V15・`PayService`・`/pay`・3秒確認GUI・通知・ログイン/再起動復旧）まで実装。B-135からの送金入口（金額入力→`/pay` start）はクライアント実装・単体まで。**独立故障・境界検証は使い捨て環境で完了（§15.9、主要シナリオ2回連続PASS）。** B-135実クライアントの実機確認・stage・ユーザー目視は未実施。  
前提: B-134のオフライン索引（Core V14）とB-135の詳細画面。B-131は実機検証中で未CLOSED（別件継続）。B-132 / B-133はCLOSED済み。  
親: `plans/10-OPEN-QUESTIONS.md` D-048（ふぐコイン安全上限）、`plans/00-ARCHITECTURE.md`（Currency Core / CoreのみDB write）。  
対象決定: **D-048**（1回100万・日次SOURCE上限なし・minor 18桁・scale 2）、**D-018**（currency scale）。  
関連: [B-134](B-134-TAB-DATA.md) / [B-135](B-135-TAB-INTERACTION.md)

> **管理probeを流用しない**: 既存 `/fugu transfer` は `s6_0_probe` と `System.currentTimeMillis()` キーの管理用probe。`/pay` は**別の公開コマンド・別サービス・別キー**で実装する。

---

## 1. ゴール

1. 一般プレイヤー向け **`/pay <target> <amount>`** を追加する。UUID宛て、自己送金拒否、exact decimal、正の額、**1回100万ふぐコイン上限**、日次上限なし、税なし、オフライン宛可、受け手承認なし。
2. **送り手の3秒最終確認**を入れる。`/pay` 後3秒は送金せず、3秒経過後に**本人が最終確認ボタン**を押して初めて実行する。途中の`/pay cancel`はいつでも可。**TABクリックで再送しない**。
3. 操作意思を**1件のintent**として扱う。per-senderのin-flight lock、**固定の冪等キー**、同一クリック/リトライで1回。**新しい時刻キーで再送しない**。最終確認ボタンの連打/TABクリックでも2回目を送らない。
4. `key / from / to / amount / reason` が一致することをCoreの冪等性で確認する。残高不足・自己送金・不正は拒否。**unknown COMMITでは新keyで再送しない**。失敗時は非破壊。
5. 受取人へ**オンライン通知**と**次ログイン時1回通知**（永続通知の最小実装、`playerdata`不使用）。通知と履歴の保持は**無期限**。TTLで自動削除しない。
6. **履歴は本人のみ**。監査はUUIDで行い、metadataに本名・IP等を保存しない。名前変わり・なりすましはUUIDで防ぐ。
7. B-135の詳細からは**送金画面へ進むボタン**で同じ`/pay`へ接続する。ただし`/pay`を先に独立検証し、UI依存にしない。
8. 単体＋統合＋使い捨て実機2回連続。送金連打・自己送金・残高不足・100万超・offline通知・3秒キャンセル・再起動・二重付与・同一recipient UUIDを確認する。

## 2. 非ゴール

- **税**（取引税・送金税・国庫leg）。`/pay` は税なし。
- **日次上限**（1日あたりの送金回数/金額）。作らない。
- **受け手の承認/拒否**。送金は即時確定。
- **net worth / 装備資産 / 銀行口座**。cashのみ。
- **D-048の技術上限の変更**。max balance、operation合計、hold、legs、minor桁、**SOURCE上限**を変えない。1回100万はD-048の1 leg/request 100万の範囲で**検査するだけ**。
- **管理probe `/fugu transfer` の公開流用・仕様変更**。既存probeは残す。
- **送金の取消/返金**。committed transferを逆仕訳しない。
- **公開leaderboard・送金ランキング**。
- **新通貨・複数通貨**。`fugu_coin` のみ。
- デザイン最終文言。仮文言は最小限。
- 本番配備、実DB、`playerdata`、`bags.yml`、秘密。

## 3. ロックした判断

### 3.1 ユーザー決定（変更禁止）

| # | 判断 |
|---|---|
| L-1 | `/pay <target> <amount>` を一般プレイヤーに提供。 |
| L-2 | 宛先は**UUID**。名前は解決の入口だけ。自己送金は拒否。 |
| L-3 | 金額は**exact decimal parse**。正の額のみ。**1回100万コイン上限**。日次上限なし。税なし。 |
| L-4 | **オフライン宛可**、**受け手承認なし**。 |
| L-5 | 送り手の**3秒最終確認**。3秒後は**本人が最終確認ボタン**を押す。途中のキャンセル可。TABクリックで再送しない。 |
| L-6 | 操作意思は**1件**。in-flight lock、固定冪等キー、同一クリック/リトライで1回。**新しい時刻キーの再送をしない**。 |
| L-7 | unknown COMMITでは**新keyで再送しない**。同じkeyで照会のみ。結果不明を表示し、新規再送を禁じる。失敗時は非破壊。 |
| L-8 | 受取人へオンライン通知＋次ログイン時1回通知。永続通知の最小実装。`playerdata`を使わない。通知・履歴の保持は**無期限**。 |
| L-9 | 履歴は**本人のみ**。監査はUUID。metadataに本名・IP等を保存しない。名前変わりはUUIDで扱う。 |
| L-10 | B-135からはボタン経由で呼ぶが、`/pay`を先に独立検証し、UI依存にしない。 |

### 3.2 この計画でロックした技術判断

| # | 判断 | 理由 |
|---|---|---|
| T-1 | Coreの**単一writer TX** `CurrencyService.transfer/transferAsync` を使う。`/pay`専用の残高操作を作らない。 | 二重支出・部分適用を防ぐ。 |
| T-2 | 冪等キーは **`player-pay-<intentId>`**。`intentId` はUUID。`System.currentTimeMillis()` を使わない。 | 再送で同じキー。時刻キーの抜け道を消す。 |
| T-3 | Coreのpayload hashは `key/from/to/currency/amount/reason` を含む。`reason="player_pay"` 固定。 | 一致確認。 |
| T-4 | 3秒は**保留**。3秒経過後も送金せず、`AWAITING_CONFIRM` で本人の最終確認ボタンを待つ。3秒経過後のcancelも可。logout/server停止で中止。 | 自動送金を防ぎ、最終確認を本人の明示操作にする。 |
| T-5 | `PENDING/AWAITING_CONFIRM/SENDING/COMMITTED/FAILED/UNKNOWN/EXPIRED/CANCELLED` の状態機械。 | unknownを失敗と混同しない。確認待ちを送金中と混同しない。 |
| T-6 | `UNKNOWN` は**同じkeyで状態照会のみ**。送金の再試行・新keyは作らない。ユーザーには「結果不明」を表示し、新規`/pay`をロックする。 | 二重送金を防ぐ。無制限再送をしない。 |
| T-7 | 受取通知は`pay_notification` table。オンライン時は即時、オフライン時は次joinで1回。**保持は無期限、TTL削除なし**。 | `playerdata`不使用。通知を勝手に消さない。 |
| T-8 | 履歴は`pay_intent`を本人のfrom/toで検索。他人の履歴は見せない。**保持は無期限**。 | プライバシー。会計台帳は既存のoperations/postingsを保持。 |
| T-9 | 名前は表示だけ。実行時の宛先はintent作成時のUUID固定。名前変更で宛先を変えない。 |
| T-10 | 既存 `/fugu transfer` は触らない。`/pay`は別command/サービス。 | 管理probeの流用禁止。 |
| T-11 | 宛先は**索引に存在するUUIDだけ**。オンラインでも索引を再検証する。索引に無い相手は拒否し、口座を推測で作らない。 | 誤送金防止。 |

## 4. 残るユーザー決定

**なし。** 以下は決定済み。実装値/デザイン仮だけが残る。

| # | 状態 | 内容 |
|---|---|---|
| D-1 | 決定済み | 3秒後は**自動送金せず**、本人が最終確認ボタンを押す。途中のキャンセル可。TABクリックで再送しない。 |
| D-2 | 決定済み | 通知・履歴・既存会計台帳の保持は**無期限**。通知TTLで削除しない。 |
| D-3 | 決定済み | `UNKNOWN` は**same key照会のみ**。無制限再送しない。結果不明を表示し、新規再送を禁じる。 |
| D-4 | 決定済み | 索引は**新規参加分のみ**。backfillなし。索引に無い相手への送金は拒否。オンラインでもUUIDと索引を再検証。口座を推測で作らない。 |
| I-1 | 実装値 | 3秒の確認待ち、`UNKNOWN`照会間隔、historyのページサイズ。 |
| I-2 | デザイン仮 | 送金画面・最終確認ボタンの見た目/文言。既存モックに沿う。`docs/design`は触らない。色・アニメーション追加は非ゴール。 |

## 5. 現状のコードと制約

| 対象 | 現状（2026-11-15 読み取り） |
|---|---|
| 公開`/pay` | **無い**。`fugu-core-plugin/plugin.yml` にも `pay` 無し。 |
| Pay API | `fugu-core-api/.../pay/PayRequest.java` と `PayConfirmationWindow.java` は実装・単体PASS。**`PayService`・command・DBはまだ無い**。 |
| 管理probe | `FuguCorePlugin` の `/fugu transfer` が `transferAsync` を呼ぶ。オンラインのみ、`s6_0_probe`、`System.currentTimeMillis()` キー。**流用しない**。 |
| Core transfer | `CurrencyCore.transferTx` が `amount>0`、from≠to、残高、`operations`/`postings` を単一TXで処理。`replayIfPresent` は key + payload hash 一致で既存statusを返す。 |
| 冪等性 | `TransferRequest(idempotencyKey, from, to, amount, controlContext, reason)`。hashにkey/from/to/currency/amount/reason。 |
| Core DB | `MigrationRunner` は**V14まで**（V14=`player_directory`、B-134で追加済み）。B-136のV15はV14の後へ直列に追加する。**V14を別名で作り直さない**。 |
| 通知 | 既存のmailbox/claimはアイテム用。コイン送金の「次ログイン時1回」は無い。 |
| 履歴 | `operations`/`postings` はあるが、`/pay`用の本人向けviewは無い。 |
| 識別 | CoreはUUID/PlayerId。名前は表示用。 |

**重要**: B-134のV14とB-136のV15は同じCore DB migration列。**並列に別々のV14を作らない**。B-134 → B-136の順。

### 5.1 TAB表示OFF時のdirectory

- **TAB表示の設定（`tab-enabled`）と、`/pay`の宛先directoryは分離する。** `/pay`は`tab-enabled=false`でも使えなければならないため、`TabDirectory` / `PlayerDirectoryCore` のlogin/quit更新はTAB表示のON/OFFに連動させない。
- **新しい別名APIは作らない。** 既存 `TabDirectory` / `PlayerDirectoryCore` をそのまま使う。
- directoryが未初期化・停止・例外の場合は、`/pay`を**fail-closed**で拒否する（オンラインでも推測で口座を作らない）。
- 既存コードは`tab-enabled`内でdirectoryを組み立てているため、B-136で**directoryのライフサイクルだけ分離**する。TAB snapshot/PAPIは`tab-enabled`に従ったままでよい。

### 5.2 manifestのCore SHA

- `distribution/manifests/platform-s0-s3.json` のCore SHAは古いまま。**今は編集しない。**
- B-136のCore変更（V15/PayService）が終わってCoreが固まってから、**B-092の前に**manifestを再生成する。
- それまでstage/preflightの`LOCAL_HASH`不一致は既知として扱い、手でSHAを書き換えない。

## 6. データモデル

### 6.1 `pay_intent`（V15）

```sql
CREATE TABLE pay_intent (
  intent_id TEXT PRIMARY KEY,
  idempotency_key TEXT NOT NULL UNIQUE,
  from_uuid TEXT NOT NULL,
  to_uuid TEXT NOT NULL,
  amount_minor INTEGER NOT NULL,
  currency_id TEXT NOT NULL,
  reason TEXT NOT NULL,          -- 'player_pay'
  state TEXT NOT NULL,           -- PENDING/AWAITING_CONFIRM/SENDING/COMMITTED/FAILED/UNKNOWN/EXPIRED/CANCELLED
  created_utc INTEGER NOT NULL,
  execute_after_utc INTEGER NOT NULL,
  confirmed_utc INTEGER,         -- 本人の最終確認
  updated_utc INTEGER NOT NULL,
  operation_id TEXT,             -- Core operation (COMMITTED時)
  last_error TEXT                -- codeのみ。名前/IPは入れない
);
CREATE INDEX idx_pay_intent_from ON pay_intent(from_uuid, created_utc DESC);
CREATE INDEX idx_pay_intent_to ON pay_intent(to_uuid, created_utc DESC);
```

- 名前・IP・Discord IDは入れない。UUIDと金額、reasonのみ。
- `amount_minor` は scale 2 のminor。1,000,000 major = 100,000,000 minor。
- 履歴は `from_uuid = self OR to_uuid = self` で本人のみ。
- **新しい永続データはこのPay専用の`pay_intent` / `pay_notification`だけ**。`playerdata`・`bags.yml`・既存の実DBは触らない。会計は既存の`operations`/`postings`を保持し、新しい台帳を作らない。

### 6.2 `pay_notification`（V15）

```sql
CREATE TABLE pay_notification (
  notification_id TEXT PRIMARY KEY,
  intent_id TEXT NOT NULL,
  recipient_uuid TEXT NOT NULL,
  from_uuid TEXT NOT NULL,
  amount_minor INTEGER NOT NULL,
  currency_id TEXT NOT NULL,
  created_utc INTEGER NOT NULL,
  delivered_utc INTEGER,
  delivery_channel TEXT       -- CHAT / LOGIN / NONE
);
CREATE INDEX idx_pay_notification_pending ON pay_notification(recipient_uuid, delivered_utc);
```

- committed時だけ1行。オンラインなら即時送って`delivered_utc`、オフラインなら次joinで送って`delivered_utc`。
- **1回通知**。送信前に`delivered_utc`を立てる（at-most-once）。送信失敗はログに残し、履歴で確認できる。二重通知より、通知落ちを選ぶ。
- **保持は無期限**。TTL・定期削除を入れない。履歴も無期限。会計台帳は既存の`operations`/`postings`をそのまま保持する。

### 6.3 状態機械

```text
/pay → PENDING (execute_after = now+3000)
  ├ /pay cancel / logout / server stop → CANCELLED/EXPIRED（送金しない）
  └ 3秒経過 → AWAITING_CONFIRM（まだ送金しない）
        ├ /pay cancel → CANCELLED（送金しない）
        └ 本人が最終確認ボタン（1回） → SENDING
              ├ Core OK/COMMITTED → COMMITTED + operation_id + notification
              ├ Core error (VALIDATION_FAILED/INVALID_ARGUMENT/...) → FAILED（非破壊）
              └ timeout/exception/結果不明 → UNKNOWN
                    └ 同じkeyで状態照会のみ（再送しない）
                          ├ COMMITTED → COMMITTED + notification
                          └ 未確定 → UNKNOWNのまま。新規送金はロック
```

- `PENDING/AWAITING_CONFIRM/SENDING/UNKNOWN` の間、同じ送り手の新規`/pay`は**拒否**（in-flight lock）。
- `COMMITTED`/`FAILED`/`CANCELLED`/`EXPIRED` でlock解除。
- `AWAITING_CONFIRM` は自動では消えない。`/pay cancel`・logout・server再起動まで保持する（勝手に送金しない安全側）。
- **最終確認ボタンは1回だけ**。TABクリック/連打/再描画で再送しない。確認後はボタンを無効化。
- 再起動時:
  - `PENDING`/`AWAITING_CONFIRM` は `EXPIRED`（3秒窓や確認待ちを跨いだ送金はしない）。
  - `SENDING`/`UNKNOWN` は同じkeyで**照会のみ**。committedなら確定・通知、未確定ならUNKNOWNのまま。再送しない。
  - 新keyを作らない。

## 7. コマンドとフロー

### 7.1 `/pay <target> <amount>`

1. senderがPlayer、`fugu.pay.use`。
2. `target` を `TabDirectory.resolve` でUUIDへ。オンライン名/索引名/完全UUID。**オンラインでも索引に存在することを再検証**。索引に無い/曖昧は拒否。口座を推測で作らない。
3. self UUIDは拒否。
4. `amount` を **BigDecimal** でparse。許可: 数字と最大2桁小数。拒否: カンマ、指数、符号、`NaN`、`Infinity`、3桁以上の小数、0以下。
5. `amount <= 1,000,000.00`。minorへexact変換。D-048の他上限はCoreに任せる。
6. 既存の `PENDING/AWAITING_CONFIRM/SENDING/UNKNOWN` intentがあれば拒否（in-flight）。同じfrom/to/amountのPENDING/AWAITING_CONFIRMがあれば既存を返す（連打1回）。
7. `pay_intent` をPENDINGで保存。`execute_after=now+3000`。表示:
   「3秒後に <name> へ <amount> の最終確認を表示します。中止は /pay cancel」
8. 3秒後、main threadで状態を再確認（cancel/logout/停止でない）。**`AWAITING_CONFIRM`へ。まだ送金しない。**
9. 本人が**最終確認ボタン**を1回押す。`confirmed_utc`を保存し、`SENDING`へ。**TABクリック/連打/再描画では再送しない**。ボタンは確認後/送信中は無効。
10. `transferAsync(new TransferRequest(new IdempotencyKey("player-pay-"+intentId), from, to, Money.ofMinor(currencyId, minor), ctx, "player_pay"))`。
11. 結果:
    - `OK/COMMITTED`: `COMMITTED`、`operation_id`、通知行。senderへ「送金しました」。recipientへ通知。
    - `errorCode != OK`: `FAILED`、コードのみ。残高/アイテムは動かない。
    - exception/timeout: `UNKNOWN`。新key禁止。`/pay status`で同じkey照会のみ。
12. 失敗時も相手の残高を直接いじらない。返金/逆仕訳をしない。

### 7.2 `/pay cancel`

- 自分の `PENDING/AWAITING_CONFIRM` のみCANCELLED。SENDING/UNKNOWN/COMMITTEDは取消不可。
- `AWAITING_CONFIRM` は自動では消えない。cancel/logout/restartまで保持。二重クリックしても1回。TABクリックでcancel/再送を繰り返さない。

### 7.3 `/pay status [intent]`

- 自分のintentのみ。`UNKNOWN`なら同じkeyでCoreのoperationを**照会のみ**（再送・新key禁止）。
- committedなら通知/履歴を補完。未確定なら「結果不明」を明示し、新規`/pay`をロックする。

### 7.4 `/pay history [page]`

- `from_uuid=self OR to_uuid=self` のみ。相手の名前は現在名（directory）で表示。UUIDは保持。
- 金額、時刻、状態、相手UUID/名前、intent ID。他playerの履歴は見せない。

### 7.5 B-135からの呼出し

- B-135が置く**送金画面へ進むボタン**から、B-136の送金画面へ接続する。ボタン自体はB-135、画面と実行はB-136。
- 画面で金額を入力し、`/pay <uuid> <amount>` を実行する。**同じサーバー側PayService**を使う。UI専用の残高操作を作らない。B-135単独では送金しない。
- `/pay` を先にbotで2回連続PASSしてからUIを付ける。UIが壊れても`/pay`は動く。
- 送金画面は相手がonline/offlineどちらでも可（B-134のdirectoryに居る場合）。金額入力の最終文言は仮。TABクリック/連打で再送しない。

### 7.6 金額parse（exact）

| 入力 | 判定 |
|---|---|
| `1` / `1.5` / `1.50` / `0.01` / `1000000` / `1000000.00` | OK（上限含む） |
| `0` / `-1` / `1.001` / `1,000` / `1e3` / `NaN` / `Infinity` / `+1` | 拒否 |
| `1000000.01` | 拒否（上限超） |
| 18桁超のminor | 拒否（D-048） |

- `double`/`Double.parseDouble`を使わない。`BigDecimal`でscale 2にexact変換。
- 通貨scaleはCore configの `currency-scale`（現在2）。勝手に1や0にしない。

## 8. 対象モジュール / ファイル候補

| モジュール | ファイル候補 | 内容 |
|---|---|---|
| `fugu-core-paper` | `src/main/resources/db/migration/V15__pay.sql` | `pay_intent` / `pay_notification`（V14の後） |
| | `.../migration/MigrationRunner.java` | **V14の後にV15を追加** |
| | `.../pay/PayIntentStore.java` | intent CRUD、in-flight、履歴、UNKNOWN照会 |
| | `.../pay/PayNotificationStore.java` | 通知行、次ログイン1回 |
| | `.../pay/PayService.java` | 3秒、状態機械、transferAsync、同一key照会 |
| | `src/test/.../PayAmountTest.java` / `PayStateMachineTest.java` / `PayIdempotencyTest.java` | 単体 |
| `fugu-core-plugin` | `.../pay/PayCommand.java` | `/pay`, cancel, status, history |
| | `.../pay/PayLoginListener.java` | 次ログイン通知、PENDING失効、SENDING/UNKNOWN照会 |
| | `FuguCorePlugin.java` | service生成、command登録、notification |
| | `src/main/resources/plugin.yml` | `pay` command、`fugu.pay.use` 既定true |
| `fugu-core-api` | 必要なら `PayView` などread-only interface | B-135/B-136で共有する最小API。**新しい金額操作APIは作らない** |
| `fugu-companion-fabric` / `fugu-tab` | B-135のボタンから開く**送金画面＋金額入力** | B-136の後半。`/pay`を呼ぶだけ。ボタン自体はB-135。B-135単独では送金しない |
| `tests` | bot scenario `pay-smoke` | 下記 |

**触らない**: `FuguCorePlugin` の既存 `/fugu transfer` probe（残す）、`fugu-enchant-bridge`（B-131）、`fugu-server-shop`/`fugu-villager-bridge`（B-132）、`fugu-raid`（B-133）、税/日次上限/SOURCE上限。

## 9. 実装順

```text
B-136-0 金額/状態機械の単体（DBなし）
B-136-A V15 + PayIntentStore/PayNotificationStore + PayService
B-136-B /pay, cancel, status, history + plugin.yml + login listener
B-136-C 単体・統合（Core DB）
B-136-D bot `pay-smoke` 2回連続（UIなし）
B-136-E 送金画面/金額入力の接続（B-135のボタンから）
B-136-F UI込みの使い捨て実機・ユーザー目視
```

**依存**: B-134のV14/directoryが先（オフライン宛）。B-135の詳細画面が先（UI統合）。`/pay`本体はB-135と並行可だが、UI統合はB-135の後。

## 10. テスト

### 10.1 単体

| 対象 | ケース |
|---|---|
| amount | 上表のOK/拒否、境界1,000,000、minor 18桁、scale 2、BigDecimal exact |
| state | PENDING→AWAITING_CONFIRM→SENDING→COMMITTED、cancel、logout、restart、FAILED、UNKNOWN、lock |
| idempotency | 同じkey/同じpayload→1回、同じkey/違うpayload→IDEMPOTENCY_CONFLICT、新keyを作らない、TABクリック/連打で1回 |
| target | 自分、NOT_FOUND、AMBIGUOUS、名前変更、UUID固定、**onlineでも索引に無ければ拒否**、口座を推測で作らない |
| notification | online/offline、次login1回、再loginなし、送信失敗ログ、**無期限保持でTTL削除なし** |
| history | 本人のfrom/toのみ、他人の履歴不可、**無期限保持** |
| audit | 名前/IPを保存しない、UUIDのみ |

### 10.2 統合（Core DB）

- V14→V15 migration。既存tableを壊さない。
- transfer成功で残高が `-amount/+amount`、`operations`/`postings` が1件。
- 残高不足で変化なし。
- 同じkey再実行でoperationが増えない。
- UNKNOWN状態から同じkey照会でCOMMITTEDを回収（新keyなし、再送なし）。
- 3秒PENDING/確認待ちAWAITING_CONFIRMで再起動→EXPIRED、送金なし。確認後のSENDINGで再起動→same key照会、二重なし。
- 通知行が1件、次loginで1回。TTL/定期削除で消えない。

### 10.3 使い捨て実機（bot `pay-smoke`、2回連続）

| # | 確認 |
|---|---|
| 1 | `fugubot1`→`fugubot2` 正常送金。3秒後に最終確認ボタンを押して実行。両者残高、履歴、通知。 |
| 2 | 3秒以内に`/pay cancel`→送金なし。確認待ち中もcancel可。 |
| 3 | 3秒以内に同じ`/pay`を連打→intent 1件。3秒後に最終確認1回→送金1回。 |
| 4 | 最終確認ボタンを連打/TABクリック→送金1回。再描画で再送しない。 |
| 5 | 自己送金→拒否、残高不変。 |
| 6 | 残高不足→拒否、残高不変。 |
| 7 | 1,000,000.01→拒否、1,000,000.00→成功。 |
| 8 | offline `fugubot3` へ送金→成功、次loginで通知1回、再loginで0回。通知/履歴がTTLで消えない。 |
| 9 | 送金中にserver停止→再起動→same key照会、二重なし。確認待ちで停止→EXPIRED、送金なし。 |
| 10 | `/pay status`でUNKNOWN→COMMITTED回収、新keyなし・再送なし。 |
| 11 | 同じrecipient UUIDで名前変更（検証環境）→同じUUIDへ送金、別人へ行かない。 |
| 12 | onlineでも索引に無いUUID（検証用）→拒否、口座を作らない。 |
| 12b | `tab-enabled=false` でも `TabDirectory` がlogin/quitで更新され、`/pay`が使える。directory停止時はfail-closedで拒否。 |
| 13 | 履歴は本人のみ。他人の`/pay history`に出ない。 |
| 14 | 税なし（treasury/sink不変）、日次上限なし（複数回可）、D-048の他上限は不変。 |
| 15 | `/pay`が`s6_0_probe`/`System.currentTimeMillis`キーを使っていない。 |
| 16 | B-135の送金画面へ進むボタンからB-136の画面を開き、同じPayServiceを呼ぶ。UIが落ちても`/pay`は動く。 |

- 同一jarで**2回連続PASS**。失敗WARNはFAIL。
- ボットは`fugubot1`〜`fugubot3`のみ。実プレイヤーのコインを使わない。
- 実DB/playerdata/bagsは使わない。使い捨てCore DBのみ。

### 10.4 evidence

commit（実装時）/ jar SHA256 / 起動ログ / migration version / intent/operation/notification rows / 2回の結果 / 失敗。本番は使わない。

## 11. 環境と禁止

- 新規の使い捨て環境。既存検証サーバーを使わない。
- 実DB、`playerdata`、`bags.yml`、本番、秘密を触らない・読まない。
- ボットは`fugubot1`〜`fugubot3`のみ。
- 実プレイヤーの残高・名前・IPを使わない。検証用UUIDのみ。
- 3秒/確認待ちの間にサーバーを落とすテストは使い捨てだけで行う。
- コミットはユーザーの明示指示があるまでしない。`distribution/resourcepack/FuguGachaTickets.zip`は毎回外す。

## 12. Roll back

| 対象 | 方法 |
|---|---|
| コード | `/pay` command/serviceをrevert/disable。既存`/fugu transfer`は残す |
| DB | V15は追加tableのみ。dropしない。失敗時は使い捨てDBを破棄 |
| 進行中intent | PENDING/AWAITING_CONFIRMはEXPIRED、SENDING/UNKNOWNはsame key照会のみ。**新keyで再送しない** |
| committed transfer | **戻さない**。返金/逆仕訳をしない。履歴で説明 |
| 通知 | 未送信行は残す。再ログインで1回。送信済みは戻さない。**無期限保持、TTL削除なし** |
| UI | B-135の送金画面へ進むボタンを外す。`/pay`は残せる |

## 13. 失敗時の回復・安全側

| 場面 | 挙動 |
|---|---|
| Core停止/サービス無し | `/pay`拒否。残高を直接触らない |
| 残高不足/自己/不正/上限超 | 拒否。intent FAILED。残高不変 |
| transfer timeout/例外 | UNKNOWN。same key照会のみ。新key・再送禁止。新規`/pay`はロック |
| CoreがCOMMITTEDを返したが応答が不明 | same keyで照会→COMMITTED。通知/履歴を補完。再送しない |
| 通知保存失敗 | 送金は維持。ログ。履歴で確認。返金しない。行は無期限保持 |
| 履歴取得失敗 | 「履歴取得不可」。残高は触らない |
| server再起動 | PENDING/AWAITING_CONFIRM→EXPIRED、SENDING/UNKNOWN→same key照会のみ。二重なし |
| 名前変更/曖昧名 | intentのUUIDへ。曖昧な新規解決は拒否 |
| 索引に無い相手 | onlineでも拒否。口座を作らない。 |

## 14. 完了条件

- [ ] `/pay`が一般プレイヤーに提供され、`/fugu transfer`を流用していない。
- [ ] UUID宛て、自己拒否、exact decimal、正の額、1回100万上限、日次上限なし、税なし、offline可、承認なし。
- [ ] 3秒後は自動送金せず、本人の最終確認ボタンで1回だけ実行。途中のcancel可。TABクリック/連打で再送しない。
- [ ] intent 1件、in-flight lock、固定key、同一クリック/リトライ1回、新時刻キーなし。
- [ ] key/from/to/amount/reasonの一致。unknownはsame key照会のみ、新key・再送なし。失敗時非破壊。
- [ ] オンライン通知＋次ログイン1回通知。通知・履歴・会計台帳は無期限、TTL削除なし。`playerdata`不使用。
- [ ] 索引は新規参加分のみ、backfillなし。索引に無い相手はonlineでも拒否。口座を推測で作らない。
- [ ] `tab-enabled=false` でも既存`TabDirectory`/`PlayerDirectoryCore`でdirectoryを維持し、`/pay`が使える。directory unavailableはfail-closed。新しい別名APIなし。
- [ ] manifestのCore SHAは編集していない。再生成はCore固定後・B-092前の別作業。
- [ ] 履歴は本人のみ。監査はUUIDのみ。名前/IPを保存しない。
- [ ] B-135の送金画面へ進むボタンは同じPayServiceを呼ぶ。`/pay`はUI非依存でPASS。
- [ ] 単体・統合・bot 2回連続PASS。UI込みのユーザー目視。
- [ ] D-048の他上限/SOURCE上限を変えていない。
- [ ] 本番・実DB・playerdata・bags・秘密を触っていない。**本番配備していない。**

## 15. 結果

### 15.1 2026-11-15 サーバー側実装（B-136-A/B/C）

実装したもの（すべてこのworktree。コミットはしていない）。

| モジュール | ファイル | 内容 |
|---|---|---|
| `fugu-core-paper` | `src/main/resources/db/migration/V15__pay.sql` | `pay_intent` / `pay_notification`。V14の後ろに直列。UUID・金額・時刻・currencyIdだけ。名前/IP/Discord IDなし。TTL/削除なし。 |
| | `.../migration/MigrationRunner.java` | `V15__pay` を登録（V14はそのまま）。 |
| | `.../pay/PayIntentState.java` / `PayIntent.java` | 状態機械と1行の値。`operationKey()` が `player-pay-<intentId>` の唯一の組み立て場所。 |
| | `.../pay/PayIntentStore.java` | 作成/再利用/ロック、条件付き状態遷移、履歴、再起動時のEXPIRED、SENDING/UNKNOWN照会用の読み取り。削除メソッドなし。 |
| | `.../pay/PayNotification.java` / `PayNotificationStore.java` | 受取通知（`RECEIPT`）と送信者結果（`SENDER_RESULT`）。`(intent_id, kind)` 一意。配信はclaim方式でat-most-once。削除なし。 |
| | `.../pay/PayAmount.java` | `MoneyParser`（BigDecimal）でscale 2のexact変換、正のみ、1回100万コイン上限。`double`不使用。 |
| | `.../currency/CurrencyCore.java` | 読み取り専用 `lookupOperation(key)` と `transferPayloadHash(...)` を追加。照会は口座もoperationも作らない。 |
| | `.../FuguCore.java` | V15 storeを公開（`payIntents()` / `payNotifications()`）。 |
| `fugu-core-plugin` | `.../pay/PayService.java` | 3秒窓、状態機械、`transferAsync` 1回、同一key照会、in-flight lock、通知行、復旧。 |
| | `.../pay/PayCommand.java` / `PayRuntime.java` / `PayConfirmGui.java` / `PayLoginListener.java` / `PayText.java` / `PayPresence.java` / `PayOperationReader.java` / `BukkitPayPresence.java` | `/pay` とサブコマンド、3秒後の最終確認GUI（27枠の最小構成）、オンライン即時／次ログイン1回配信、ログイン/quitフック、仮文言。 |
| | `FuguCorePlugin.java` | PayService/PayRuntime生成、`pay` コマンド登録、通知・quit listener。**`tab-enabled` の外で `TabDirectoryListener` を常時登録**（§5.1）。 |
| | `src/main/resources/plugin.yml` | `pay` コマンドと `fugu.pay.use`（既定true）。 |

**触っていない**: 既存 `/fugu transfer` probe（`s6_0_probe` / `System.currentTimeMillis()` キー）、V14、税、日次上限、D-048の他上限、`manifest`、B-135のクライアント側。

### 15.2 V15

```sql
pay_intent(intent_id PK, idempotency_key UNIQUE, from_uuid, to_uuid, amount_minor,
           currency_id, reason, state, created_utc, execute_after_utc, confirmed_utc,
           updated_utc, operation_id, last_error, CHECK(from_uuid <> to_uuid))
  + idx_pay_intent_from / idx_pay_intent_to / idx_pay_intent_state

pay_notification(notification_id PK, intent_id, kind, recipient_uuid, from_uuid,
                 amount_minor, currency_id, created_utc, delivered_utc,
                 delivery_channel, UNIQUE(intent_id, kind))
  + idx_pay_notification_pending / idx_pay_notification_intent
```

V14の `player_directory` と既存の `operations`/`postings`/`balance_projections` は変更していない。fresh DB（V1→V15）とV1だけのファイルからのupgradeの両方をテストした。

### 15.3 状態遷移（実装どおり）

```text
/pay <target> <amount>
  ├ 自己UUID/自己名 → 拒否（DB書き込みなし）
  ├ 金額不正/100万超 → 拒否（DB書き込みなし）
  ├ directory AMBIGUOUS/NOT_FOUND/UNAVAILABLE → 拒否（口座を作らない）
  ├ 同じfrom/to/amount/currencyのPENDING/AWAITING_CONFIRM → 同じintentを返す
  ├ 他のPENDING/AWAITING_CONFIRM/SENDING/UNKNOWN → REJECTED_IN_FLIGHT
  └ それ以外 → PENDING（execute_after = now + 3000, key = player-pay-<intentId>）

PENDING
  ├ 2,999ms以前の advance/confirm → REJECTED_TOO_EARLY（状態はPENDINGのまま）
  ├ 3,000ms以後の advance → AWAITING_CONFIRM（送金しない）
  ├ cancel → CANCELLED
  └ logout/再起動 → EXPIRED

AWAITING_CONFIRM
  ├ confirm（本人・1回）→ 条件付きUPDATEでSENDING（confirmed_utcを同時に書く）
  ├ cancel → CANCELLED
  └ logout/再起動 → EXPIRED

SENDING
  ├ Core OK/COMMITTED → COMMITTED + operation_id + 受取通知1行
  ├ Core error code → FAILED（コードのみ。残高不変）
  └ 例外/timeout/非COMMITTED → UNKNOWN（last_errorはコードのみ）

SENDING の status/confirm（同じkey照会のみ）
  ├ operation未作成 かつ confirmed_utc+30,000ms未満 → SENDINGのまま「処理中」
  ├ operation未作成 かつ 30,000ms経過 → UNKNOWN（再送しない）
  └ operationあり（hash/owner一致・COMMITTED）→ COMMITTED + 通知補完

再起動時の復旧（P1-1 / P2-3）
  ├ PENDING/AWAITING_CONFIRM → EXPIRED
  ├ SENDING/UNKNOWN で operation が存在 → hash/owner検証済みなら COMMITTED + 通知補完
  ├ SENDING/UNKNOWN で operation が無い（lookup成功・operation_id IS NULL）→ FAILED(COMMIT_UNKNOWN)
  │    → 送金不成立が確定。同じintent/keyは再送せず、新しい意思の/payは別keyで受け付ける
  ├ lookup自体が使えない/例外 → 状態を変えない（UNKNOWNのまま）
  └ COMMITTED で RECEIPT が無い → 通知行だけ補完（送金は再実行しない）

COMMITTED / FAILED / CANCELLED / EXPIRED → lock解除。履歴・通知行は無期限。
```

- 名前の宛先解決は**UUIDまたは現在名の完全一致のみ**。`TabDirectory.resolve` のprefixフォールバックはTAB検索用で、`/pay`では完全一致しなければ `REJECTED_NOT_FOUND`（複数候補は `REJECTED_AMBIGUOUS`）。自己名のprefixも宛先にしない。
- 二重クリック/GUI再表示は、`AWAITING_CONFIRM → SENDING` の条件付きUPDATEが1回だけ通すことで防ぐ。`PayRequest.equals` は連打判定に使っていない。
- 3秒タイマーはintentId単位で1本だけarmする（REUSEDで増やさない）。
- 通知は commit 時に `RECEIPT` 1行。オンラインなら即時、オフラインなら次joinで `delivered_utc` を立てて1回だけ送る。復旧で確定した場合は送信者へ `SENDER_RESULT` を1行。

### 15.4 テスト（同じ環境で実行）

| 実行 | 結果 |
|---|---|
| `:fugu-core-paper:test` | **109件 / 0 fail / 0 skip** |
| `:fugu-core-plugin:test` | **174件 / 0 fail / 1 skip**（skipは既知の `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`） |
| `:fugu-core-plugin:jar` | BUILD SUCCESSFUL |
| `:fugu-core-api:test` | 今回の変更なし（B-136 APIは前回PASSのまま）。 |

新規テスト:

- `PayAmountTest`（core-paper）: exact decimal、2桁まで、0/負/カンマ/指数/NaN/Infinity/`+`、1,000,000.00境界、1,000,000.01拒否、18桁超拒否。
- `PayIntentStoreTest`: V15適用とV14維持、key/currency/execute_after、連打で1件、異なる金額/相手はロック、UNKNOWNロック、SENDINGの1回claim、COMMITTEDがFAILED/UNKNOWNに降格しない、cancel/EXPIRED、再起動でPENDINGのみEXPIRED、履歴は本人のみ・ページング。
- `PayNotificationStoreTest`: `(intent,kind)` 1行、claimは1回だけ、`delivered_utc`/channel、行は残る（TTLなし）。
- `PayOperationLookupTest`（core-paper）: keyでCOMMITTEDを読める、payload hash一致、読み取りでoperation/口座を増やさない。
- `PayServiceStartTest`: 自己（UUID/名前）、exact金額と上限、名前→UUID、索引に無いオンライン相手は拒否して口座を作らない、AMBIGUOUS、directory unavailableのfail-closed、名前とUUIDの不一致、同一パラメータの再利用とロック、履歴の本人限定。
- `PayServiceConfirmTest`: **2,999ms不可 / 3,000ms可**、残高 `-amount/+amount` とoperation 1件、二重confirm/連打で1件、残高不足は非破壊、cancel、SENDINGはcancel不可、所有者チェック、logout EXPIRED、`cancelAll`、`PayRequest.operationKey()` とintent作成時currencyIdの固定。
- `PayServiceUnknownTest`: 応答喪失→UNKNOWN→新規ロック、同じkey照会でCOMMITTED回収（再送なし・operation増えない）、未確定はUNKNOWNのまま、payload不一致はCOMMITTED扱いにしない、再起動でPENDINGはEXPIRED、COMMITTED済みSENDINGは復旧、受取通知は1回だけ・無期限、オンライン即時poke、履歴の他人非表示。

`PlayerDirectoryCoreTest` / `MigrationV2UpgradeTest` / `JobsDailyIncomeCoreTest` / `ItemTradeLogCoreTest` / `ItemHoldingsCoreTest` の schema version 期待値を14→15へ更新した（V15追加のため）。

### 15.5 未実施（この会話ではやらない）

- bot `pay-smoke` の2回連続PASS。**ライブは別担当が新規使い捨て環境で行う。**
- stage / 検証サーバー / 実DB / `playerdata` / `bags.yml` / 本番。
- B-135の詳細画面から送金画面への**実機**接続（コードは接続済み。§15.5a）。
- 実クライアント目視（GUIの見た目・3秒後の開き方・通知の見え方）。
- `manifest` のCore SHA再生成（Coreが固まった後、B-092の前）。
- gitコミット（指示があるまでしない。`distribution/resourcepack/FuguGachaTickets.zip` は毎回外す）。

### 15.5a B-135からの送金入口（クライアント実装、実機未確認）

- 入口: B-135の詳細パネル「送金画面へ」。サーバーのBrigadierツリーに `pay` がある時だけ有効（新チャネルなしのfeature detect）。古いサーバーでは「送金画面へ（未対応）」。
- 押すと金額入力（数字と `.` のみ、最大10文字）に切り替わり、Enter/もう一度ボタンで **`pay <uuid> <amount>`** をチャットと同じ `ClientPacketListener.sendCommand` で送る。
- サーバーは `PayCommand` → `PayRuntime.start` → `PayService.start` の既存経路。3秒後に `PayConfirmGui` が開き、本人の確認クリックが `PayService.confirm` を呼ぶ。**クライアントは `/pay confirm` を送らない。**
- オンライン/オフラインのどちらも入口を出す（自分は不可）。索引・残高・上限・selfはサーバーが判定。オフラインの取引（`/trade`）は不可のまま。クライアントは口座検索・残高・現金処理をしない。
- 単体は `fugu-companion-client` の `TabPayEntry` / `TabOverlayState.payCommand` / `TabTradeAction.payEntry` と、`fugu-companion-fabric` のrender安全テスト。実機の金額入力→3秒→GUI→確認は未実施。

### 15.6 仮文言（デザイン待ち）

`fugu-core-plugin/.../pay/PayText.java` と `PayConfirmGui.java` のタイトル・アイテム名・lore が仮。主な文:

- 「送金の下書きを作りました: <相手> へ <金額> コイン。3秒後に最終確認を表示します。中止は /pay cancel」
- 「最終確認待ちです。画面のボタンか /pay confirm <id> で1回だけ実行します。」／「送金しました: <相手> へ <金額> コイン。」
- 「送金の結果が不明です。二重送金を防ぐため再送はしません。/pay status <id> で照会してください。」
- 受取「<送信者> から <金額> コインを受け取りました。」
- GUIタイトル「送金の最終確認」／ボタン「この内容で送金する」「中止する」

### 15.7 残存リスク（実装後）

- 通知はat-most-once。claim後にチャット送信が落ちると通知は出ない。履歴（`pay_intent` / `pay_notification`）で確認できる。
- UNKNOWNのまま残ったintentは、Coreにoperationが現れない限り自動確定できない。同じkeyの照会のみで、新しいkey・再送をしない安全側。**起動時復旧**で、operationが存在しないことが確認できたものは `FAILED(COMMIT_UNKNOWN)` になり、新しい意思の`/pay`は別keyで受け付ける（稼働中に30秒を超えたUNKNOWNは、次回起動までロックが残る）。
- `AWAITING_CONFIRM` のまま放置するとin-flight lockが続く。cancel/logout/再起動で解除。TTLは今回入れていない。
- 確認待ちのまま再起動するとEXPIRED。送金はされない。
- 索引はV14導入後に参加した人だけ。オンラインでも索引外は拒否する（D-4）。
- D-048のmax balance等は不変。高額送金はCoreの既存上限で拒否され得る。
- GUIは最小構成（27枠）。見た目の作り込みと最終文言はデザイン担当。
- `fugu-core-plugin:test` のskip 1件は既知の環境依存（ワールドのplayerdata前提）。
- 名前が `confirm` / `cancel` / `status` / `history` の相手は、コマンドのサブコマンドと衝突するため **UUID指定**で送る（完全一致名でもコマンド経由ではサブコマンドとして解釈される）。

### 15.8 2026-11-15 独立レビュー対応（P1 / P2）

P0なし。P1 2件・P2 8件を同一B-136の範囲で修正した。新しい機能・本番・実DB・gitは変更していない。

| # | 指摘 | 対応 |
|---|---|---|
| P1-1 | UNKNOWN永久ロック | 起動時復旧で、旧プロセスの `SENDING`/`UNKNOWN` のうち `operation_id IS NULL` かつ `lookupOperation` が「無し」を返したものは `FAILED(COMMIT_UNKNOWN)`。**同じintent/keyは再送しない**。新しい意思は別keyで作成可能。operationがあればhash/owner検証後に通知補完。lookup不能/例外時は状態を変えない。失敗時は送信者へ次ログイン用の結果通知を1行追加。 |
| P1-2 | prefix誤送金 | `/pay` の名前解決を**完全一致のみ**に変更（UUIDも可）。prefixが1人に当たっても `REJECTED_NOT_FOUND`、複数は `REJECTED_AMBIGUOUS`。B-134のTAB検索prefix仕様は不変。確認GUIは解決後の名前とUUIDを表示。自己名prefixは宛先にしない。 |
| P2-3 | COMMITTED直後の通知失敗 | `COMMITTED` かつ `RECEIPT` 未作成のintentを起動時に検出し、通知行だけ補完。送金は再実行しない。 |
| P2-4 | join通知50件打ち切り | 50件のバッチが満杯なら次tickで続きをclaimし、空になるまで同じログイン中に配信。`PayDeliveryLoop` で判定。 |
| P2-5 | SENDING直後のUNKNOWN化 | `confirmed_utc + 30,000ms` までは `SENDING`（処理中）を返し、UNKNOWNにしない。30秒経過後もoperationが無い場合のみUNKNOWN。 |
| P2-6 | advance例外で無言PENDING | タイマー失敗/例外/`REJECTED_UNAVAILABLE` は本人へ「確認画面を開けませんでした。/pay cancel で中止できます。」を表示。新しい送金はしない。 |
| P2-7 | REUSEDでタイマー重複 | `PayConfirmationArmer` でintentId単位に1本だけarm。窓表示・cancel・quit・終了状態でrelease。 |
| P2-8 | IDEMPOTENCY_CONFLICTをFAILED扱い | `UNKNOWN` としてロックし、照会のみ。残高不変とは断定しない。 |
| P2-9 | 受け手に未成立の下書きが見える | 履歴SQLを `from_uuid=self OR (to_uuid=self AND state='COMMITTED')` に変更。送信者の履歴は従来どおり。 |
| P2-10 | サブコマンド名の相手 | 完全一致名/UUIDで送金可能なことをテストし、コマンド経由ではUUID指定が必要な制限を §15.7 に明記。 |

追加・更新したテスト:

- `PayIntentStoreTest`: 受け手の履歴はCOMMITTEDのみ、`findCommittedMissingReceipt`、履歴ページングの期待値更新。
- `PayNotificationStoreTest`: **51件を50+1でclaim**し、配信済みも履歴に残る。
- `PayServiceStartTest`: prefix単独/複数/51件超の拒否、自己名prefix拒否、サブコマンド名へのUUID送金、履歴の受け手非表示。
- `PayServiceConfirmTest`: SENDINGの29,999ms/30,000ms境界（処理中→UNKNOWN→遅延COMMITTED）、IDEMPOTENCY_CONFLICT→UNKNOWN。
- `PayServiceUnknownTest`: 起動時のoperation無しSENDING→FAILEDと新規意思の受付、UNKNOWN→FAILED、lookup不能時はFAILEDにしない、COMMITTEDのRECEIPT補完（operation増加なし）。
- `PayConfirmationArmerTest` / `PayDeliveryLoopTest`: タイマー1本、50件バッチの継続判定。

結果: `:fugu-core-paper:test` 109件 / `:fugu-core-plugin:test` 174件（skip 1は既知の環境依存）で failure 0。

### 15.9 2026-11-15 独立故障・境界検証（使い捨て環境・実測）

§15.8 のレビュー対応後ソースを再ビルドし、新規使い捨て Target（`%LOCALAPPDATA%\Temp\opencode\b136-pay-verify\target`、MC 11337 / RCON 25575、offline、新規ワールド・新規 V15 DB）で確認した。本番・既存検証・実DB・playerdata・bags・秘密・git は未変更。jar SHA256 は `fa846a5f1e11dbb481d65bd8c4af5f9c57bec404a93459ec1b46131f579a548e`、`:fugu-core-paper:test` 109件 / `:fugu-core-plugin:test` 174件（skip 1は既知）/ `:fugu-core-api:test` 63件、いずれも失敗0。

| # | 実測 | 結果 |
|---|---|---|
| 1 | 2,400ms の confirm は PENDING のまま・operation 0。3,300ms の GUI で相手名/UUID/金額を表示。確認ボタン2連打で intent 1・operation 1・残高1回。同一 from/to/amount の再 `/pay` は intent 1件、別金額は `REJECTED_IN_FLIGHT`。confirm 済みの再 confirm でも operation は増えない。 | PASS |
| 2 | `fugubot` / `f` / `Bo` / 一意 prefix `uniq` / 60件の `paypref` / 自己名 prefix `cb6b` は NOT_FOUND。完全名と完全 UUID だけ成功。自己名・自己 UUID は拒否。50件超は fake `player_directory` 行のみで、実プレイヤーアカウントは作っていない。 | PASS |
| 3 | `1,000,000.00` 成功（postings は TRANSFER 2本・合計0、税/SOURCE/SINK leg なし）。`1,000,000.01` / `0` / `-1` / `1e3` / `NaN` / `Infinity` / `1,000` / `0.001` / `+1` / `1.001` は拒否。同日の複数送金も成功（日次上限なし）。 | PASS |
| 4 | PENDING / AWAITING_CONFIRM で停止→再起動は **EXPIRED**・送金なし。確認クリック直後の kill→再起動は **COMMITTED**（operation 1・受取通知1・残高1回）。operation の無い SENDING を DB フィクスチャで作り再起動すると **FAILED(COMMIT_UNKNOWN)**・送金なし・送信者向け結果通知1件。その後、新しい意思の `/pay` は別 key で成功（永久ロックなし）。COMMITTED の RECEIPT 行を消して再起動すると、起動時に受取通知だけ1行補完し、operation・残高は不変（送金の再実行なし）。 | PASS |
| 5 | 10秒の SENDING は status で「処理中」のまま。31秒の SENDING は UNKNOWN になり operation 0・残高不変。operations 照会不能時は UNKNOWN のまま（FAILED にしない）。実在 operation を持つ intent を UNKNOWN に戻すと status で COMMITTED に回収し、operation 1のまま・残高不変・受取通知ちょうど1件。再 status でも増えない。 | PASS |
| 6 | `fugubot3` を索引後にログアウトし、`fugubot1` 26件＋`fugubot2` 25件＝51件送金。次ログイン1回で受取51件（50件バッチ＋続きを同一ログインで配信）、DB も `LOGIN` で51件。再ログインは0件。履歴は6ページ51件で下書き・中止・失敗は非表示。送信者履歴は27件/25件で混ざらない。再起動後も再配信0・履歴51件・通知行51件。 | PASS |
| 7 | `tab-enabled=false` でも login/quit で `player_directory` が更新され、`/pay` が GUI 確認まで成功。`player_directory` を退避すると fail-closed で intent/operation を作らない。索引外 UUID は NOT_FOUND で `accounts` 行も作らない。 | PASS |
| 8 | `confirm` / `cancel` / `status` / `history` の相手は素の名前ではサブコマンド扱い。**UUID 指定では送金成功**し、GUI の info に「相手: confirm」「UUID: aaaa…0001」を表示。 | PASS |
| 9 | 主要シナリオを同一 jar で **2回連続 PASS**（15/15、83.8s / 83.9s）。再起動・補完 12/12、通知 11/11、通知永続 3/3、TAB OFF 6/6、lookup 故障注入は挙動6/6 PASS（log scan のみ注入した SQL 例外を検出）。 | PASS |

証拠: [20261115-b136-pay-verification](../../distribution/spikes/evidence/live-test/20261115-b136-pay-verification/)（README、run JSON、Paper/コンソールログ、jar/設定 SHA、DB スナップショットと状態 JSON、シナリオ）。SENDING kill の実レースは COMMITTED に着地したため、operation 無しの `FAILED(COMMIT_UNKNOWN)` は使い捨て DB の SENDING 行で同じ復旧経路を確認した。31秒 UNKNOWN・照会例外・COMMITTED 遅延回収も同様に使い捨て DB の状態操作で境界を作っている。

**CLOSED 判断: まだ CLOSED にしない。** 依頼されたサーバー側の故障・境界は残件なしで PASS したが、B-136-F の B-135 実クライアント（金額入力→3秒→GUI）実機確認、ユーザー目視、stage、Core 固定後の manifest 再生成、コミットが残っている。

## 16. 実装チャットへの依頼文

```text
B-136 PAY を開始してください。計画書は docs/batches/B-136-PAY.md。

前提:
- B-134のV14 `player_directory` と `TabDirectory`/`PlayerDirectoryCore` が先。B-135の詳細画面はUI統合だけ。
- 既存 /fugu transfer は管理probe。流用しない。s6_0_probe / System.currentTimeMillis キーを使わない。

実装:
1. V15 pay_intent / pay_notification、PayIntentStore、PayNotificationStore、PayService。
2. /pay <target> <amount>、/pay cancel、/pay status、/pay history。UUID宛て、自己拒否、BigDecimal exact、正の額、1回100万上限、日次上限なし、税なし、offline可、承認なし。
3. 3秒PENDING→AWAITING_CONFIRM。本人の最終確認ボタン1回→SENDING→COMMITTED/FAILED/UNKNOWN。in-flight lock、key=player-pay-<intentId>、TABクリック/連打で再送しない。UNKNOWNはsame key照会のみ。新key・再送禁止。
4. 通知はonline即時＋次login1回。履歴は本人のみ。UUIDのみ、名前/IPを保存しない。通知・履歴・会計台帳は無期限、TTL削除なし。
5. 宛先は索引に存在するUUIDのみ。onlineでも索引を再検証。索引に無い相手は拒否し、口座を推測で作らない。
6. /payを先にbotで2回連続PASS。その後B-135の送金画面へ進むボタンから、B-136の送金画面/金額入力を接続する。B-135単独では送金しない。

テスト:
- 連打、自己、残高不足、100万超、offline通知、3秒キャンセル、再起動、二重付与、同一recipient UUID、名前変更。
- 使い捨て環境、fugubot1〜3のみ。実DB/playerdata/bags/本番/秘密は触らない。
- 結果とevidenceを計画書へ追記。コミットは指示があるまでしない。
```


## 17. 2026-11-15 実クライアント独立検証（未CLOSED）

B-135と同じ実クライアント（`FuguCompanion-0.1.6-S9.jar` SHA256 `1EC07DF5…`、Core `FA846A5F…`）と
新規の使い捨てサーバー `127.0.0.1:11450` / 新規DBで、B-135の入口からと直接 `/pay` の両方を確認した。
製品コード・本番・実DB・`playerdata`・`bags.yml`・実 `.minecraft` の mods/logs は未変更。

| 確認 | 結果 |
|---|---|
| 12.34送金（3秒→GUI→確認1回） | PASS。`operations` 1件、`postings` ±12.34、受取通知1件 |
| 2.950秒の早すぎるconfirm | PASS（拒否）。「最終確認はあと 1 秒です。」、残高不変、`confirmed_utc=null` |
| 二重クリック/再描画 | PASS。緑ボタン2回でも1回だけ。run1/run2とも `operations=1` / `postings=2` |
| 3秒以内のcancel | PASS。`CANCELLED`、残高不変。確認待ち中のcancelも可 |
| offline宛＋次ログイン1回 | PASS。kickしたfugubot3へ5.00、receiptは `delivered_utc=null` → 次ログインで1回、再ログイン0回 |
| ターゲット表示 | PASS。GUI tooltipに相手名・UUID・金額・操作ID |
| prefix / 完全一致 | PASS。`fug` は `NOT_FOUND`、intentを作らない。完全一致のみ |
| 1回上限 | PASS。`1,000,000.01` 拒否、`1,000,000.00` 成功（±1,000,000、operation 1件） |
| 税なし・日次上限なし | PASS。送金はplayer間 `TRANSFER` のみ。treasury/sinkへの税legなし。複数回送金可 |
| 履歴 | PASS。本人はfrom/to、受け手はCOMMITTEDのみ。他clientに他人の履歴なし |
| 通常ケースのSENDING/UNKNOWN | PASS（未発生）。intentはCOMMITTED 6 / CANCELLED 3、SENDING/UNKNOWN 0 |
| B-135入口から | PASS。パネル→金額入力→`/pay <uuid> <amount>`→3秒→GUI。確認/中止とも動作 |
| 2回連続 | run1/run2 PASS（通常送金・opt-out・詳細・二重クリック） |

**未実施・残存**: SENDING 30秒猶予とUNKNOWN回復の**障害注入**（Core停止/timeout/結果喪失）は実機で
再現していない。通常ケースでUNKNOWNにならないことだけを確認した。単体/統合のPASSを実機PASSに
読み替えない。取引ボタンはB-135側の `/fugu tab trade` 不在のため別途FAIL。**B-136は未CLOSED。**

証拠: `C:\Users\12100f\AppData\Local\Temp\opencode\b135-b136-live\EVIDENCE-SUMMARY.md`、
`run1.json` / `run2.json`、`shots/100-*.png`〜`125-*.png`、`evidence/db-summary.txt`。


## 18. 2026-11-16 第2ラウンド実クライアント回帰（未CLOSED）

B-135 §17修正後の同一クライアントjar（`AA2B47F8…`）と現在のCore（`C5132434…`）で、送金の回帰を確認した。
新規 `127.0.0.1:11550` / 新規DB。製品コード・本番・実DB・playerdata・bags・実 `.minecraft` の mods/logs は未変更。

| 確認 | 結果 |
|---|---|
| 0.50送金（1回目） | PASS。`operations=1` / `postings=2`。`shots-r2/392`〜`393` |
| 0.50送金（2回目） | PASS。二重クリックでも1回だけ。DB `01a2285f…` |
| 早すぎるconfirm | 第1ラウンドで2.950秒拒否を確認済み（今回のjarでもCoreの3秒経路は不変） |
| offline宛 0.25 | PASS。receiptは未配信→次ログインで1回、再ログイン0回。`410`〜`412`、`login-r2-1/2.jsonl` |
| 通常ケースのSENDING/UNKNOWN | PASS（未発生）。intentは COMMITTED 3件のみ |
| 履歴・税なし・上限 | 第1ラウンドのPASSを維持（今回の変更はB-135経路のみ） |
| B-135入口から | 第1ラウンドでPASS。今回のjarでも取引GUIの双方表示を確認 |

**残存**: SENDING 30秒猶予・UNKNOWN回復の障害注入は今回も未実施。通常送金は1回でCOMMITTEDになり、
UNKNOWNに落ちないことだけを確認した。**B-136は未CLOSED。**

証拠: `EVIDENCE-SUMMARY-R2.md`、`shots-r2/392`〜`412`、`login-r2-1/2.jsonl`。


## 19. 2026-11-17 §20後の送金回帰（未CLOSED）

`FuguTrade A4658662…` / `FuguCore C06B21AD…` / Companion `8570D18E…`、新規 `127.0.0.1:11750` / 新規DB。

| 確認 | 結果 |
|---|---|
| 送金0.50 | PASS。3秒後に最終確認GUI、二重クリックでも1回。`shots-r3/571/572`、DB `dd0e0132…` |
| 取引busy | PASS（B-135側）。`543-trade-busy2.png` |
| 通常取引 | PASS（双方GUI）。`540` / `573` |
| offline通知・prefix・100万境界 | 今回未再実行（B-136コードは未変更、前回PASSを維持） |

**B-136は未CLOSED。** 証拠: `EVIDENCE-SUMMARY-R3.md`、`shots-r3/570`〜`572`。


## 20. 2026-11-17 §21修正後の送金回帰（未CLOSED）

`FuguCore DEADB4CE…` / `FuguTrade A4658662…` / Companion `FCC85A77…`、新規 `127.0.0.1:11850` / 新規DB。

| 確認 | 結果 |
|---|---|
| 0.50送金 | PASS。3秒→GUI→二重クリック1回。DB `98896efb…` |
| offline 0.25 | PASS。次ログイン1回、再ログイン0回 |
| prefix拒否 | PASS。`fug` は拒否、intent増えず |
| 100万境界 | PASS。`1,000,000.01` 拒否、`1,000,000.00` COMMITTED `1688fcfb…` |
| 取引busy | PASS（B-135側） |
| SENDING猶予/UNKNOWN回復 | 未実施（障害注入） |

**B-136は未CLOSED。** 証拠: `EVIDENCE-SUMMARY-R4.md`、`shots-r4/688/690/700/702`。

## 21. 2026-11-17 cash公開制御のopt-in修正（未CLOSED、B-135 §24と同一）

B-136の送金・通知は「所持金を公開している相手」の詳細を見る導線と同じ `TabCashCache` を使う。
R7で opt-in 後に `CASH_MINOR` が全targetでUNKNOWNのままだったため、Core側で修正した。

- 読み込み中のエントリに8秒の期限を設け、消失した読み込みを再試行する。
- cash読み込みを専用スレッドに分離し、共通ForkJoinPoolの詰まりで止まらないようにした。
- `PENDING`（未読み込み=UNKNOWN）と `FAILED`（DBタイムアウト等=UNAVAILABLE）を区別し、
  値が無いときに0を出さない。
- `/fugu tab cash on|off` でそのプレイヤーのキャッシュを無効化、`cash reload` で全clear。
- `/fugu tab status` に `cashCache(...)` の診断行。

送金/通知のコード（`PayService`・`pay_intent`・通知）は変更していない。B-136は未CLOSEDのまま。
詳細と実機項目は [B-135 §24](B-135-TAB-INTERACTION.md)。


## 21. 2026-11-17 R8: 送金の最終確認（未CLOSED）

Core `F30DD40D…` / Companion `81311B32…` / FuguTrade `A4658662…`、新規 `127.0.0.1:12250` / 新規DB。

- 0.50送金: COMMITTED `ada31e99…`、operations 1 / postings 2。`shots-r8/1110-pay1.png`
- 0.25送金: COMMITTED `9edc6c75…`、operations 1 / postings 2。`1111-pay2.png`
- どちらも3秒後の最終確認GUI、二重クリックで1回。
- offline通知・prefix・100万境界は今回未再実行。SENDING猶予/UNKNOWN回復の障害注入も未実施。

**B-136は未CLOSED。** 証拠: `EVIDENCE-SUMMARY-R8.md`。

## 22. 2026-11-17 R8 cash再修正（未CLOSED、B-135 §25）

`/pay` のcommit通知とTAB詳細のcashは同じ `TabCashCache` を使う。R8でopt-in後もUNKNOWNだった原因は、
TTL切れの読み取りで**取得済みの値を捨ててPENDINGを返していた**こと（3秒ごとの詳細更新と5秒TTLの組合せ）。

- 再読み込み中・失敗後も最後の金額を保持し、`read` は常に値を返す（stale-while-revalidate）。
- commit通知は `invalidate` ではなく `refresh`（値を保持したまま強制再取得）。送金直後にUNKNOWNへ落ちない。
- opt-inは `invalidate` + 先読みで直後から残高、`cash reload` は値を保持して再取得のみ。
- 実サーバー（fresh DB）で `cash off`→HIDDEN、`cash on`→VISIBLE、commit後→新残高、別target混線なしを確認。

送金/通知のコードは変更なし。B-136は未CLOSED。詳細は [B-135 §25](B-135-TAB-INTERACTION.md)。


## 22. 2026-11-17 R9: 送金・通知の最終確認（未CLOSED）

Core `34EC78D9…` / Companion `81311B32…` / FuguTrade `A4658662…`、新規 `127.0.0.1:12350` / 新規DB。

- 0.50送金: COMMITTED `91ff7d31…`、operations 1 / postings 2。送金後 `¥100,000.50`。
- 0.25送金: COMMITTED `3eb94e9a…`、operations 1 / postings 2。
- prefix `fug` 拒否、1,000,000.01拒否（intent増えず）。
- offline 0.25: 次ログイン通知1回、再ログイン0回。
- 3秒GUI・二重クリック1回。
- SENDING猶予/UNKNOWN回復の障害注入は未実施。

**B-136は未CLOSED。** 証拠: `EVIDENCE-SUMMARY-R9.md`、`shots-r9/1211/1230`、`login-r9-1/2.jsonl`。
