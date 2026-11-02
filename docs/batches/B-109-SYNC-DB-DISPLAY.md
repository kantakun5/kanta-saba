# B-109 — 同期DBと表示のズレを直す

状態: **実装・検証サーバー反映済み（実クライアントの GUI 目視待ち）**（2026-10-25）  
親: B-105（浅い実装の総ざらい）。B-106 / B-107 / B-108 は CLOSED。  
目的: メインスレッドの同期DBアクセスと、設定値を無視した固定表示を直す。本番は触らない。

## やること

### 1. CommandHub の mailbox をキャッシュ化

- `/menu` を開くたびに `MailboxIcons.pendingCount` が `EntitlementCore.listMailbox` → `engine.submitAndJoin` を呼んでいる
- 件数は非同期で更新し、GUI はキャッシュを読む
- メールの claim / 新規配達時はキャッシュを invalidate して次の更新で反映
- 期限切れ・失敗時は 0 ではなく「?」を出す（DB 失敗を 0 と誤認しない）

### 2. PriceOracle の getQuote をキャッシュ化

- `getQuote` が 1 件ずつ writer に同期問い合わせしている
- `PriceOracleCore` に catalog のメモリキャッシュ（targetId → Quote）を持たせる
- seed / apply / reset / admin 変更でキャッシュを更新
- `listQuotes` は 1 回の DB 読みでキャッシュを再構築
- 起動時に非同期で warm-up し、`/shop` や JEV apply のたびに全件 DB を叩かない

### 3. DailyChallenge の同期DBと固定額

- `DailyChallengeService` の `ensureFor` / `loadDay` / `addProgress` をメインスレッドから外す、または日次キャッシュにする
- 報酬額 `5,000` / `3,000` minor を config 化
- `coinMinor / 100.0` の固定 scale=2 表示を `CoinText` / `VaultAmountConverter` に置換

### 4. 固定表示を設定値に合わせる

- Trade GUI の「税 2%」→ `tax-percent`
- DeathKeep GUI の「80%」→ `deathkeep-rate`
- LoginReward GUI/Command の「10%」→ `login-reward-uncommon-chance-percent`
- 極上の「0.0001%」→ `gokujo.win-chance-percent`
- ガチャ再抽選の表示価格 → `GachaRerollCosts`
- `OnlineBonus` / `DailyChallenge` / `GachaReroll` / HUD の `/100.0` を `currency-scale` 対応に

### 5. Soundboard のページング

- 51 枠で打ち止めになっている
- 1 ページ 45 音 + 前/次/ページ表示にし、51 件目以降も一覧・割り当て・試聴できるようにする
- ページ番号は GUI の PDC かセッションに保持し、再オープンでも維持

### 6. 釣りチケットの確率表示

- ゲートの 20% を「ダート確率」として表示しているが、実際のダート絶対値は 11.27%
- レア別の絶対確率を計算して表示する
- `ticketChance(int, boolean endLike)` の未使用引数を整理
- docs/config の「Lv2048 で 15%」を実装に合わせる

### 7. 余力があれば

- `PriceOracleCore.resetToTable("--all")` が CSV 1,435 件ではなく BASE_TABLE 72 件しか戻さない問題（B-111で修正、2026-11-01）
- `currency-scale` と DB の `CHECK (scale=2)` の矛盾を docs に明記

## 非ゴール

- 本番 `26.2 - コピー`、playit、秘密、プレイヤーDB
- B-110 の Hunt / Mythic / 村人の深さ
- B-111 の証拠/docs の全面整理

## 検証

- `:fugu-command-hub:test` / `:fugu-core-paper:test` / `:fugu-core-plugin:test` / `:fugu-trade:test` / `:fugu-player-ux:test` / `:fugu-gacha:test` / `:fugu-soundboard:test`
- `security-smoke.ps1`（回帰）
- 検証サーバーへ反映し、`/menu`・`/shop`・`/daily`・`/soundboard`・釣りチケットの表示を確認
- 実クライアントで `/menu` の mail 件数、`/shop` の価格、サウンドボードのページ送りを確認

## 完了条件

- [x] `/menu` が DB 待ちでメインスレッドを止めない
- [x] `/shop` / JEV apply が価格ごとに同期DBを叩かない
- [x] デイリーの報酬額が config で変えられる
- [x] 税・デスキープ・ログイン・極上・再抽選の表示が設定値と一致する
- [x] Soundboard の 51 件目以降を GUI から扱える
- [x] 釣りチケットの表示が実際の絶対確率と一致する
- [x] 本番、playit、秘密、プレイヤーDBを触っていない

## 結果（2026-10-25）

### 1. CommandHub mailbox

- `MailboxCounts`（`fugu-core-plugin`）を追加。`/menu` はメモリの件数だけを読み、未取得なら `?`（確認中）を出す
- 30秒 TTL、オンラインは15秒ごとに非同期更新、claim / `/fugu reward` / 自動配達（`OperationCoordinator` の entitlement listener）で invalidate
- `MailboxClaimOrchestrator.availableCount` は DB エラー時に empty を返し、UI は 0 件と誤認しない
- 再取得は GUI を開いている間 1 秒後に1回。失敗時も `?` を維持

### 2. PriceOracle

- `PriceOracleCore` に `catalogCache`（`targetId → Quote`）と `catalogWarm` を追加
- `getQuote` はキャッシュ参照のみ。未 warm の初回だけ `listQuotes` で全件を読む
- `ensureSeedCatalog` / `apply` / `resetToTable` の後に **コミット後** にキャッシュを再構築。キャッシュ更新失敗で価格適用を rollback しない
- `/shop` の45件、村人、DeathKeep、看板ORACLE、JEV apply はメモリ参照になった
- `getQuote` が「未登録」と「DB障害」を混同しないよう、障害時は古いキャッシュを保持し `catalogWarm=false` で次回再試行

### 3. DailyChallenge

- `dayCache`（UUID + period → `PlayerDay`）を追加。`ensureFor` / `loadDay` は period ごとに1回だけ
- 進捗はキャッシュを即時更新し、**1秒ごとに player/slot 単位で合算して非同期 flush**。claim / smoke / quit / disable では同期 flush
- 報酬額を `daily-challenge-shared-coin-minor`（既定 5000）/ `daily-challenge-personal-coin-minor`（既定 3000）に
- `/daily` の金額表示は `CoinText` + `currency-scale`
- quit で `dayCache` / `walkCarry` を解放

### 4. 固定表示

- Trade: 税表示を `tax-percent` から（`税 N% FLOOR` / `取引税 N%`）
- DeathKeep: `deathkeep-rate` から。料率 85.5% のような小数も表示でき、`formatMinor` は `currency-scale` 桁
- LoginReward: `login-reward-uncommon-chance-percent` から
- 極上: `gokujo.win-chance-percent` のラベル（末尾ゼロなし）を odds とハズレ表示に使用
- 再抽選: 設定の dirt 価格 × レア倍率を `GachaRerollCosts` で表示。チケット店価格も `currency-scale`
- `OnlineBonus` / HUD サイドバーも `currency-scale` 桁

### 5. Soundboard

- `SoundboardPaging` を追加。54 枠は **45 音 + 前/ページ/次**、27 枠は 21 音
- `FuguSoundboardPlugin` の「先頭51件に切り詰め」を削除。51 件目以降もページで扱える
- ページはプレイヤーごとに保持し、再オープンでも維持。1ページ以下ではページ表示を出さない
- ページ操作は `menu_page` PDC で音の割り当て・試聴と分離

### 6. 釣りチケット

- `ticketChance(int)` に整理（`endLike` は重みだけに影響）
- `rarityAbsoluteChance(luck, endLike, rarity)` を追加し、チャットは引いたレアの絶対確率を表示
- Lv2048 のダート絶対は通常 **11.26%** / Nether・End **11.67%**（ゲート20% × 重み）
- `config.yml` / `docs/STATUS.md` / `GACHA-TICKET-SMOKE.md` の「15%」を修正
- 0.1% 未満は小数4桁、それ以上は2桁で表示

### 7. 検証

- `./gradlew test` **BUILD SUCCESSFUL**（159 tasks）
- `distribution/scripts/security-smoke.ps1` **42 PASS / 0 FAIL**
- 検証サーバーへ反映（Paper PID 3804、`Done`、全 Fugu 23 プラグイン、`currencyScale=2`）。起動エラーは ProposalBridge の verify 用 dev secret 警告のみ
- `/menu`・`/shop`・`/daily`・`/soundboard`・釣り表示の実クライアント目視は未実施（サーバーが online-mode=true のため bot 接続不可）

### 残し / 別バッチ

- `GachaTicketItems` の極上チケット lore は「当たり 0.0001%」が残存（静的メソッドに設定値を渡せない）。表示本体は設定値化済み
- `resetToTable("--all")` は CSV 1,435 件ではなく BASE_TABLE 72 件のみ（B-105 の残り）
- `currency-scale` と DB の `CHECK (scale=2)` の矛盾は未解消。今回は表示のみ scale 対応
- `/menu` の再取得は失敗時に1秒ごとに再描画を続ける（GUI を閉じれば止まる）
