# B-132 独立パトロール報告書 — Round 1

- 実施日: 2026-12-01
- 担当: Kimi K3.1 Pro（常時パトロール・独立差分レビュー）
- 対象: Wave 1〜4E、`BUG-001`〜`BUG-144` の 144 件、34 Java モジュール＋`distribution/scripts/controller-set-desired.ps1`
- 除外: Wave 4F の `BUG-145`〜`BUG-156`（後続フォローアップで追加監査）
- 方法: 元台帳と Wave 計画を突合し、未コミット差分・新規 Java 実装・回帰テストを読み取り専用で確認。`git diff` と現行行番号を使用。
- 検証制約: ソース・テストは未編集。Gradle は別担当の `build.gradle.kts` 編集競合を避けるため未実行。以下は静的監査結果であり、ビルド/テスト PASS を別途主張するものではない。
- 秘密・本番環境: 非アクセス。

## 1. Round 1 サマリー

| 区分 | 件数 |
|---|---:|
| OK（該当欠陥が実コードで十分に止血されている） | 121 |
| FIX_NEEDED（修正済みだが残存欠陥・片手落ち・回帰またはテスト不十分） | 22 |
| MISSING（要求された実装・回復経路が存在しない） | 1 |
| **合計** | **144** |

| 重要度 | 検出件数 | 判定 |
|---|---:|---|
| P0 | 2 | 即停止して修正が必要 |
| P1 | 19 | リリース前修正が必要 |
| P2 | 3 | 追加の実装・テスト改善が必要 |

## 判定: **NO-GO**

`BUG-009` は元の P0 経路がそのまま残っており、`RaidRecoveryReconciler` の回帰テストが危険な挙動を仕様として肯定している。また `BUG-008` の CLOSED 保存失敗時にも支払済みアイテムを交付するため、旧 YAML からの再買い戻し複製を止められない。P0 が 2 件残り、複数の決済・配送・永続化 P1 も未解消のため、Wave 1〜4E を検証環境・本番へ進めることはできない。

なお、121 件の `OK` は各元台帳の成立経路を現行コード上で塞いだことを意味する。全モジュールのビルド成功を意味しない。

---

## 2. 指摘一覧（P0）

### P-001 — `BUG-009` / P0経路が温存。`outcomeUnknown=true` でも `EXPLICIT_REJECTED` を未 commit と誤認して二重付与

- **重要度**: P0
- **ファイル**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRecoveryReconciler.java:179-213`
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidMailboxFallback.java:181-189`
  - 問題を固定してしまっているテスト: `fugu-raid/src/test/java/dev/fugu/raid/RaidRecoveryReconcilerTest.java:194-215`
- **欠陥内容**: Reconciler は `OUTCOME_UNKNOWN` と `CORE_UNAVAILABLE && item.outcomeUnknown()` だけを安全保留する。`STALE_CONTROL_EPOCH` 等の非 OK は `EXPLICIT_REJECTED` となり、`item.outcomeUnknown()==true` でも 204-213 行の inventory fallback へ進む。元台帳の「初回郵便は DB commit 済み、replay が非 OK → メール＋インベントリ」という P0 が解消されていない。
- **テストの問題**: `explicitRejectionClearsUnknownAndAddsAllThenFlushes` が、`outcomeUnknown=true` の item を明示拒否から直接インベントリへ付与する危険挙動を正常と断言している。モックではなく要件そのものを誤って固定した回帰テストである。
- **必須修正方針**: `item.outcomeUnknown()==true` の間は `DELIVERED` 以外の全結果（`EXPLICIT_REJECTED`・`CORE_UNAVAILABLE`・`OUTCOME_UNKNOWN`・null）を同一 key/payload の安全保留とし、inventory fallback を絶対に実行しない。元 P0 シナリオを郵便 DB commit 済み＋replay 非 OK で検証するテストへ置き換える。

### P-002 — `BUG-008` / DeathKeep CLOSED の永続化失敗を握り潰して交付。旧 OPEN から再買い戻し複製

- **重要度**: P0
- **ファイル**: `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrowStore.java:102-111`, 呼出側 `DeathKeepService.java:87-97`
- **欠陥内容**: コメントは「Persist CLOSED synchronously BEFORE」だが、`closeAfterPaid()` は `escrow.markClosed()` とメモリ上の close 後に `saveSync()` の boolean を検査せず、Bag unlock と残余ドロップを進める。呼出側もそのまま選択品を `giveItems()` または `dropItems()` する。保存に失敗し旧 YAML が OPEN のままなら、現プロセスで既に選択品を受取済みでも、クラッシュ再起動後に同じ escrow を再購入できる。
- **必須修正方針**: `saveSync()==false` では交付・ドロップ・unlock を行わず、支払い済み状態を `PAID/SETTLING` の不変レコードとして安全保留/冪等返金する。CLOSED の確認できる永続化成功以前に現物を動かしてはいけない。保存失敗を注入したクラッシュ再起動テストを追加する。

---

## 3. 指摘一覧（P1）

### P-003 — `BUG-014` / Trade の pending を `addItem()` 前に全消去。クラッシュで商品を永久消失

- **重要度**: P1
- **ファイル**: `fugu-trade/src/main/java/dev/fugu/trade/TradePendingStore.java:107-142`, 呼出側 `TradeService.java:746-776`
- **欠陥内容**: 二重交付防止として `yaml.set(id,null)` + save を先に行い、その後に全 item を `addItem()` する。clear 成功〜add/remainder save の間にクラッシュすると、ディスク上の pending もインベントリ永続化も欠け、商品を失う。remainder save が失敗しても無視される。元の複製を単純に消失へ置き換えている。
- **必須修正方針**: per-item delivery token と交付済み証跡をプレイヤー/playerdata 側へ保存し、交付済み確認まで YAML を残す。複数スタックそれぞれの部分交付・部分保存・再起動をテストする。

### P-004 — `BUG-014` / Auction も同じ clear-before-add で落札品永久消失

- **重要度**: P1
- **ファイル**: `fugu-auction/src/main/java/dev/fugu/auction/AuctionPendingStore.java:83-117`, 呼出側 `AuctionService.java:764-773`, `1066-1081`
- **欠陥内容**: Trade と同じく pending を先に消してから `addItem()` しており、add 前/中のクラッシュ、leftover 保存失敗で落札品を失う。`enqueueOnce` で token 化するだけでは実交付の crash-atomic にならない。
- **必須修正方針**: P-003 と同じ per-item 交付証跡方式へ変更し、落札品の crash-before-add / crash-partial-add / restart 後再開テストを追加する。

### P-005 — `BUG-017` / 同一最高入札者の旧 hold 復元失敗を `null` のまま確定。無入札化が残る

- **重要度**: P1
- **ファイル**: `fugu-auction/src/main/java/dev/fugu/auction/AuctionService.java:511-546`
- **欠陥内容**: 同一 bidder でも旧 standing を先に release している。新 hold/commit 失敗時は `rehold()` を試すが、その結果が `null` であっても `lot.standing = restored` を保存する。Core 障害・新 epoch・再 hold の残高条件が失敗した瞬間に、旧 hold も新 hold も無い無入札 lot となる。
- **必須修正方針**: 差額/追加 hold を原子化する。旧 hold release 方式を残すなら、復元成功が確定するまで旧 standing を保持し、復元失敗は SETTLING せず永続 retry とする。`rehold()==null` を保存しない。

### P-006 — `BUG-018` / 看板店が net 額と税を別 escrow に分離したまま。税回避経路が未解消

- **重要度**: P1
- **ファイル**: `fugu-sign-shop/src/main/java/dev/fugu/signshop/ShopPurchaseService.java:186-204`, `415-474`, `630-699`
- **欠陥内容**: 初期 hold は `price - tax` の net だけで、商品交付成功後に treasury hold/capture と sink charge を別途実行する。treasury/tax route 失敗時も警告を出して `finish()` するため、net 支払後の残高不足や障害で税を逃れる。`ShopTax.route` の改善は別送金という根本構造を変えていない。
- **必須修正方針**: 最初から price 全額を escrow し、capture 内で owner への net、treasury への share、burn を一つの確定精算として完了させる。税の全 leg 完了前に商品交付/取引完了しない。

### P-007 — `BUG-023` / 再抽選 stale session 補償が fire-and-forget。返金失敗時は没収が残る

- **重要度**: P1
- **ファイル**: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPullService.java:777-804`, `1047-1063`
- **欠陥内容**: GUI close 等で対象 session が消えた後の返金 `refundReroll()` は `transferAsync` の結果を確認しない。再送も永続補償レコードもなく、Core が落ちている/transfer が失敗すると capture 済みの金額を失う。in-flight lock は追加されたが、補償完遂は保証されていない。
- **必須修正方針**: capture 前に決済状態を永続化し、stale 検出時は同じ idem key で返金が成功するまで retry する。Core offline を含む返金失敗テストを追加する。

### P-008 — `BUG-024` / Slot 配当送金が 3 回のメモリ再試行で打ち切られる

- **重要度**: P1
- **ファイル**: `fugu-gacha/src/main/java/dev/fugu/gacha/SlotService.java:546-589`
- **欠陥内容**: `retryWinTransfer()` は attempt 1〜3 のみで、失敗した後の pending は存在しない。別の一時障害が長引くだけで勝者への配当が永久欠落する。同一 idem key は維持されたが耐久再試行機構ではない。
- **必須修正方針**: 配当済み確認まで pending を永続化し、起動時/定期 task で同一 idem key を使って無期限または運用上限まで再送する。3 回超過・再起動を含むテストを追加する。

### P-009 — `BUG-025` / BJ・CF hold 永続化と全 reason 回復スキャンが未実装（MISSING）

- **重要度**: P1
- **ファイル**: `fugu-gacha/src/main/java/dev/fugu/gacha/BlackjackService.java:37-39`, `558-691`, `fugu-gacha/src/main/java/dev/fugu/gacha/CoinflipService.java:174-301`, 回復側 `SlotService.java:478-483`, `FuguGachaPlugin.java:109-137`
- **欠陥内容**: BJ/CF の進行中 hold・カード状態・精算状態はメモリのみで、起動時は slot shutdown 後の保存だけ。orphan scan は `HOLD_REASON.equals("slot")` だけで `blackjack` / `blackjack_insurance` / `blackjack_double` / `coinflip` を拾わない。元の HELD 資金塩漬けと部分的 capture/release の回復不能が残る。
- **必須修正方針**: BJ/CF の操作 ID・状態を永続化し、起動時に全対象 reason を調べて同一 idem key で capture/release/利益送金を再開する。少なくとも資金の安全な復旧を全 reason で保証する。

### P-010 — `BUG-026` / 保存失敗を返さない session put と clear-before-add の pending で有料景品消失

- **重要度**: P1
- **ファイル**: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaSessionStore.java:118-140`, `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPendingStore.java:51-93`, 呼出側 `GachaPullService.java:655-667`
- **欠陥内容**: `put()` が `save()` の成否を返さず、保存不能でも呼出側は抽選完了を続行し再起動で session が消える。`take()` は削除を先に確定してから景品を `addItem()` し、`pending.deliver()` も pending を先に消してから付与するため、crash-before-add は景品・チケットの永久消失になる。
- **必須修正方針**: session の write-ahead 成功を `put()` の boolean で確認し、失敗時は capture/release または永続保留する。交付証跡方式へ変更し、take/deliver の crash 前後をテストする。

### P-011 — `BUG-046` / Jobs 税 pending が最初の税 leg 前に永続化されていない

- **重要度**: P1
- **ファイル**: `fugu-jobs-bridge/src/main/java/dev/fugu/jobs/JobsPaymentBridgeListener.java:417-439`, `570-635`
- **欠陥内容**: gross 付与成功後に `pendingLedger.removePay()` を先に実行し、`PendingTax` はメモリ上の `inFlightTaxes` に入れるだけで `splitTax()` 開始前に `saveTax()` しない。split 完了時の保存だけのため、gross 済み〜税未済のクラッシュで pending から tax も pay も消え、累進課税を回避できる。元の状態遷移は永続 atomically になっていない。
- **必須修正方針**: pay 削除前に税 pending を atomic に書き出し、treasury/burn 各 leg 成功をその場で永続化してから次へ進める。gross 済み crash・treasury 済み crash・burn 済み crash の 3 点をサービスレベルでテストする。

### P-012 — `BUG-049` / PAYING 中の旧 escrow が連続死亡で置き換えられる

- **重要度**: P1
- **ファイル**: `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrowStore.java:52-85`, `113-137`
- **欠陥内容**: 連続死亡時に前の escrow が PAYING なら drop/close はしなくなったが、その後も無条件に新しい escrow を作り `openByPlayer` を上書きする。旧決済失敗時に旧 escrow を開く経路から外れ、`byId` に孤立して再開不能/放置となる。
- **必須修正方針**: PAYING 中は新規 escrow 作成を拒否するか、旧 escrow を決済完了まで保持し置換不可とする。旧決済失敗時の保持/再開を含め、連続死亡テストを追加する。

### P-013 — `BUG-076` / ticket shop の保存失敗後も即交付。再購入 key の replay でも重複交付

- **重要度**: P1
- **ファイル**: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPullService.java:301-324`, `GachaTicketShopStore.java:36-42`, 決済 key 生成 `GachaPullService.java:256-299`
- **欠陥内容**: capture 後に `recordPurchaseAtomic()` が false でもログだけでチケットを交付する。保存失敗後の再起動では日次 counter が巻き戻る上、同じ `gacha-shop-<player>-<period>-<next>` 決済 key は Core が replay を返しても、`replay` フラグを見ずにもう一度 `deliverOrPending()` するため実質無料の duplicate になる。
- **必須修正方針**: purchase counter の atomic save 成功前にチケットを渡さない。Core replay 時は既に交付済みの purchase id として扱い、当日レコード未復旧ならチケットではなく補償レコードだけを再開する。

### P-014 — `BUG-016` / ServerShop return box が交付後保存で重複可能、保存失敗時は返却不能にもなる

- **重要度**: P1
- **ファイル**: `fugu-server-shop/src/main/java/dev/fugu/servershop/SellReturnStore.java:51-81`, `110-129`, enqueue 呼出側 `ShopPurchaseService.java:61-71`
- **欠陥内容**: deliver は `addItem()` してから `save()` を呼んでおり、save 前クラッシュ/失敗で旧 pending から再交付できる。逆に、offline return 登録時の encode/save は boolean を見ず、書けなければ返却自体を失う。ネストした `enqueueAll()` は synchronized 再入で 1 件ごとに書き込むので、書き込み失敗・部分永続化の扱いも曖昧。
- **必須修正方針**: pending 登録の成否を呼出側へ返し、配達済み証跡方式へ変更する。crash-after-add/save-failed と offline enqueue-failed のテストを追加する。

### P-015 — `BUG-091` / Villager return box も同様に crash で返却品の重複/消失が起こる

- **重要度**: P1
- **ファイル**: `fugu-villager-bridge/src/main/java/dev/fugu/villager/VillagerReturnStore.java:54-76`, `108-142`, `185-206`
- **欠陥内容**: 交付後の `save()` の成否を確認していないため、旧 YAML が残れば再ログインで同じ品を再交付できる。offline enqueue の失敗も無視される。encode 失敗や leftover の re-encode 失敗時は該当 stack を永続化せず省略する。
- **必須修正方針**: enqueue/deliver に必須成功条件を設け、per-item 交付証跡・再開を導入する。返却品は欠落させず明示的に安全保留する。

### P-016 — `BUG-032` / PendingSkillBox の clear-before-add でオフライン報酬が消失

- **重要度**: P1
- **ファイル**: `fugu-combat/src/main/java/dev/fugu/combat/PendingSkillBox.java:76-113`
- **欠陥内容**: 先に全未受取を YAML から消して保存し、その後 `addItem()` する。crash-before-add でスキル報酬がなくなる。また WebMail 障害の永続化に失敗したオンラインユーザーには足元へ落として `true` を返しているため、pity が確定し、他人拾得/デスポーン時に要求された永続報酬にならない。
- **必須修正方針**: P-003 と同じ交付証跡へ統一し、`fallback()` の保存失敗時に pity/report を確定しない。永続保存できない品は積極的に保護して再試行する。

### P-017 — `BUG-036` / Hunt outbox の enqueue 失敗を無視し、保管成功表示のまま encounter を消去

- **重要度**: P1
- **ファイル**: `fugu-rpg/src/main/java/dev/fugu/rpg/hunt/HuntRewardOutbox.java:87-96`, `HuntRewards.java:99-133`, `137-181`, `233-236`
- **欠陥内容**: `enqueue()` が `save()` の boolean を返すのに、呼出側 `enqueuePending()` が無視する。Core failure＋outbox save failure でも「再送キューへ保管」と表示して stats/active を閉じるため、報酬を永続的に失う。
- **必須修正方針**: outbox save 成功を報酬処理の完了条件にし、失敗時は encounter settlement の完了を保留、または別の確実な報酬箱に退避する。`save=false` を注入して報酬維持を検証する。

### P-018 — `BUG-119` / 非 OP の `/raid test` 単体実行で無制限ランダム再生成が可能

- **重要度**: P1
- **ファイル**: `fugu-raid/src/main/java/dev/fugu/raid/RaidCommand.java:170-179`, `fugu-raid/src/main/java/dev/fugu/raid/RaidWorldService.java:397-409`, 権限 `fugu-raid/src/main/resources/plugin.yml:15-19`
- **欠陥内容**: seed ありだけ admin へ制限し、引数なしの `SeedParseResult.Absent()` は全員の `world.join(null)` のまま。in-flight でなければ `rebuildAsync(seed=null)` へ到達する。seed 指定禁止でもランダム seed で同じ supersede/再生成 DoS を連打できる。
- **必須修正方針**: 再生成する全 `/raid test` 経路を admin 限定、または既存 placing/build/run を supersede せずに join-only にする。`/raid test`（単体）と `/raid test <seed>` の双方を連打する権限テストを追加する。

### P-019 — `BUG-116` / スピン前の座位検証が「対象椅子への着席」でなく「近くで何らかの着座」

- **重要度**: P1
- **ファイル**: `fugu-gacha/src/main/java/dev/fugu/gacha/SlotSitBridge.java:56-97`, 呼出側 `SlotMachineManager.java:529-541`
- **欠陥内容**: `isSittingOnSeat()` は GSit の true、または任意の非 Boat/Minecart vehicle、`Pose.SITTING` と対象座標まで 2m 以内しか見ない。対象筐体のシート entity/ownership を照合せず、近くの別椅子・ArmorStand に座っていても通る。`isNonSeatVehicle()` 追加だけでは必須の実着席検証になっていない。
- **必須修正方針**: GSit/fallback seat entity と対象 machine の紐付けを照合し、`live.occupant`・実 vehicle・world・距離の全てを spin 前に確認する。筐体外の別椅子/任意 `Pose.SITTING` を拒否するテストを追加する。

### P-020 — `BUG-065` / PreflightVerifier が渡された resolved hash を canonical 計算に使っていない

- **重要度**: P1
- **ファイル**: `fugu-preflight/src/main/java/dev/fugu/preflight/PreflightVerifier.java:47-54`, `133-154`（特に 144 行）
- **欠陥内容**: `resolvedShaById` は受取側で `resolved` に入るが、`PlatformManifestHasher.deploymentId(manifest, resolved)` ではなく `deploymentId(manifest)` を呼んでいる。`COMPUTE_AT_PREFLIGHT` の正当な staged jar であっても unresolved とみなされ、valid manifest が起動前検証を通らない。直接 hasher のテストだけではこの統合バグを検出できない。
- **必須修正方針**: canonical 計算に `resolved` を渡し、COMPUTE entry の actual hash を検証する。`PreflightVerifier.verify(..., resolvedShaById)` の統合テストで valid COMPUTE 受理・pin/non-pin 混在・unresolved 拒否を確認する。

### P-021 — `BUG-144` / controlEpoch 復元が desired-state 依存で、DB 現 epoch から再採番できない

- **重要度**: P1
- **ファイル**: `distribution/scripts/controller-set-desired.ps1:21-44`
- **欠陥内容**: 以前の desired-state が存在すれば monotonic になるが、不存在/削除/別 host からの再ステージでは必ず `ControlEpoch=1` から始まる。台帳の「existing desired-state.json または DB の現在値」のうち DB fallback が実装されておらず、既存 DB に同 deployment epoch=1 や epoch>=2 があれば起動不能を再発させる。
- **必須修正方針**: 安全な読取専用の DB query（現在 deployment_id/epoch）を追加し、同一 dep は max(epoch) 維持、変更時は current+1 にする。ファイルがないケース・ファイルより DB が新しいケース・破損ケースを fail-closed とする。

---

## 4. 指摘一覧（P2）

### P-022 — `BUG-139` / SQLite splitter が trigger 内の `CASE ... END` 等を誤って本体終端とみなす

- **重要度**: P2
- **ファイル**: `fugu-core-paper/src/main/java/dev/fugu/core/migration/MigrationRunner.java:224-251`
- **欠陥内容**: `BEGIN` 以降は単純に `inTriggerBody=true`、`END` で即 false になる。trigger 内の `CASE ... END` でも false になるため、その直後の `;` で trigger を分割する。将来の migration で発生する可能性のある statement reader の片手落ち。追加テストは `BEGIN...END` 単純形のみ。
- **必須修正方針**: token 種別や入れ子深度（BEGIN/CASE/IF 等）を認識し、外側の `END;` だけを終端とする。CASE・comment 内偽キーワード・文字列内 END を含む trigger テストを追加する。

### P-023 — `BUG-003` / Mirror/RTP 側二重防御が raid 参加照会ではなく world 名のみ

- **重要度**: P2
- **ファイル**: `fugu-player-ux/src/main/java/dev/fugu/playerux/MirrorService.java:106-124`, `RtpService.java:10-17`, `67-77`
- **欠陥内容**: Raid 本側の外部 TP キャンセル、レイド外 drop/pickup 防止はあるが、Mirror/RTP は現在地の world 名しか照合しない。状態不整合で ACTIVE participant が既に外部 world にいる場合、MirrorService/RtpService の独自防御は guard を通らない。テストも world 名だけ。
- **必須修正方針**: soft-depend 経由で確定した active participant API を照会する。照会不可時は Raid plugin enabled なら fail-closed にし、参加者外部 world での使用を拒否するテストを追加する。

### P-024 — 重要イベント・競合の回帰テストが annotation/純関数確認中心で、実挙動を検証していない

- **重要度**: P2（テスト品質）
- **関連 BUG**: `BUG-002`, `BUG-003`, `BUG-004`, `BUG-068`, `BUG-107`, `BUG-117`, `BUG-118`, `BUG-120`
- **ファイル**:
  - `fugu-gacha/src/test/java/dev/fugu/gacha/BlackjackSafetyRegressionTest.java:19-46`
  - `fugu-raid/src/test/java/dev/fugu/raid/RaidEscapeGuardRegressionTest.java:13-23`
  - `fugu-bags/src/test/java/dev/fugu/bags/BagListenerProtectionTest.java:58-63`
  - `fugu-jukebox/src/test/java/dev/fugu/jukebox/service/BackpackDeathIgnoreCancelledTest.java:13-22`
  - `fugu-gacha/src/test/java/dev/fugu/gacha/GachaSafetyRegressionTest.java:48-81`
  - `fugu-raid/src/test/java/dev/fugu/raid/RaidSafetyWave23RegressionTest.java:31-46`
- **欠陥内容**: UUID 生成・`@EventHandler` 属性だけを確認するケースが多く、二つ目の同時 deal、cancelled pickup の entity 非除去、cancelled death の JB 保持、保護キャンセル後の drop 非付与、対象外着席/TP/ピストンの実挙動を確認していない。annotation は正しくても P0/P1 の成立経路を証明できない。とくに RaidEscape は handler の活性条件/外部宛先キャンセルそのものを呼び出していない。
- **必須修正方針**: Bukkit event object または最小 server stub を使い、イベントの優先順位と副作用まで検証する。「cancelled event を注入して `autoDeposit`/`removeItem`/Jukebox recovery/drop が呼ばれない」ことを assert する。BJ は開始 lock 取得失敗と capture/release/transfer 非 OK の check chain を実際に走らせる。

---

## 5. Wave 別 144 件突合チェック表

凡例: `OK` = 要件どおりの止血を現行コードで確認。`FIX_NEEDED` = 実装はあるが残存又は新規の欠陥。`MISSING` = 必須実装がない。`P-xxx` は上の指摘への対応。

### Wave 1（34 件中 32 OK / 2 FIX_NEEDED）

| BUG ID | 結果 | 短い根拠 |
|---|---|---|
| BUG-001 | OK | `DeathKeepGuiListener:63-70,99-102` で決済中操作を拒否。`DeathKeepService:37` の immutable index から選択/非選択を算出。 |
| BUG-002 | OK | `BlackjackService:38,113-116,142` の deal lock と UUID key、`requireOk()` release/capture/transfer 検査で同時 hold と無配当経路を止水。 |
| BUG-003 | FIX_NEEDED | Raid TP/drop/pickup は防止されたが、Mirror/RTP 側参加照会が world 名のみ（P-023）。 |
| BUG-004 | OK | `BagPickupListener:23` が `ignoreCancelled=true`。Raid LOWEST で他人 self_drop を cancel し HIGH の袋吸入を止める。 |
| BUG-005 | OK | `DeliveryCore:178-186` が `QUARANTINED` を active claim に含め、新 attempt ではなく同一 ID を再開。 |
| BUG-015 | OK | `ShopChestLookup` が両ハーフと共有 inventory を解決し、開封/破壊/hopper 送受を保護。 |
| BUG-019 | OK | 上段の `NUMBER_KEY`/`SWAP_OFFHAND` も hotbar/offhand 実アイテムを検査。 |
| BUG-020 | OK | `onFrame()` が `event.getHand()` のアイテムを検査。 |
| BUG-027 | OK | explosion list から snapshot block を外して AIR/contents clear/手動復元を一経路に集約。 |
| BUG-028 | OK | Enderman の対象 snapshot pickup を cancel。 |
| BUG-029 | OK | ANVIL 系・DRAGON_EGG・POINTED_DRIPSTONE を落下転送へ追加。 |
| BUG-030 | OK | 死亡実 drop を呪い解除後の `kept` へ置換。 |
| BUG-031 | OK | drop は similarity + amount 一致を優先、不足時は実数を按分除去。 |
| BUG-043 | OK | `VillagerBarter:215-295` で Material 集計、clone 作業配列への atomic 除去と不足時未変更を実装。 |
| BUG-068 | OK | Backpack death handler が `HIGHEST, ignoreCancelled=true`。 |
| BUG-069 | OK | Trade 受入 `BagSoftDep.rejectReason()` が `fugu_jb_instance` key を拒否。 |
| BUG-070 | OK | Auction sell 同様に `fugu_jb_instance` 出品拒否。 |
| BUG-074 | OK | Frame 処理を ItemFrame/ArmorStand/Allay に限定し村人右クリックを阻害しない。 |
| BUG-077 | OK | Binding も hotbar/offhand 側をチェック。 |
| BUG-078 | OK | `inv.getContents()` を一度だけ走査し storage/extra を重複なく処理。 |
| BUG-079 | OK | Craft enchant 合算を long 中間計算＋`Integer.MAX_VALUE` 飽和化。 |
| BUG-080 | OK | dispenser の実 ItemStack を位置・期間制限付きで vehicle PDC に関連付け。 |
| BUG-100 | OK | Sweeping は soft cap と半径 32・対象 64 の hard cap。 |
| BUG-101 | OK | Fortune roll 4096・stack 64・roll 集約で同期生成を制限。 |
| BUG-102 | OK | Looting roll 4096・drop ごと overflow 64・XP 飽和加算。 |
| BUG-103 | OK | Thorns の finalDamage<=0 非反射と try/finally の ThreadLocal 再入 guard。 |
| BUG-104 | OK | migrated flag で legacy rescale を 1 回限定、以後は remaining/oldMax。 |
| BUG-105 | OK | container 材質・BlockStateMeta を Infinity place refund から除外。 |
| BUG-106 | OK | `saturatedProduct()` を int cast 前に clamp。 |
| BUG-107 | OK | Silk Touch drop は MONITOR で cancellation 確定後のみ生成。 |
| BUG-108 | OK | bucket empty は hand 入力を検査し結果へ PDC/使用回数を伝播。 |
| BUG-132 | OK | SaveBarrier は primary world の players/data を優先監視。 |
| BUG-133 | OK | 初回・size/mtime/SHA 差分で同一 ms write を判定。 |
| BUG-144 | FIX_NEEDED | desired-state からの epoch 継承のみで DB fallback なし（P-021）。 |

### Wave 2（52 件中 35 OK / 16 FIX_NEEDED / 1 MISSING）

| BUG ID | 結果 | 短い根拠 |
|---|---|---|
| BUG-006 | OK | `commitStarted` を不可逆処理前に永続化し、SETTLING を capture/tax ごとの状態で再開。 |
| BUG-007 | OK | death drop 撤去前に escrow の sync/atomic create を成功確認。失敗時は vanilla drop を残す。 |
| BUG-008 | FIX_NEEDED | `closeAfterPaid()` の save false を見ず交付して旧 OPEN 複製可能（P-002）。 |
| BUG-009 | FIX_NEEDED | outcomeUnknown + EXPLICIT_REJECTED も inventory へ進み二重付与（P-001）。 |
| BUG-010 | OK | WAL 失敗時に `mailedRollbackClears` で郵便成功分を元スロットから減算。 |
| BUG-011 | OK | writer 内 `Math.addExact` と catch/rollbackで残高 overflow 拒否。 |
| BUG-012 | OK | close は running=false 後に queue を drainし、破棄時も Future 例外完了。 |
| BUG-014 | FIX_NEEDED | Trade/Auction とも pending を addItem 前に消し crash-loss を導入（P-003/P-004）。 |
| BUG-016 | FIX_NEEDED | ServerShop の return delivery が add 後保存で再交付/保存失敗（P-014）。 |
| BUG-017 | FIX_NEEDED | 旧 hold release 後に復元失敗しても `standing=null` で確定（P-005）。 |
| BUG-018 | FIX_NEEDED | net escrow と tax 別送金のままで failure 後 finish（P-006）。 |
| BUG-021 | OK | `coinPullInFlight` が hold 開始〜session 完了まで player 単位で直列化。 |
| BUG-022 | OK | coin pull/ticket/reroll の capture 失敗で releaseQuiet を実行。 |
| BUG-023 | FIX_NEEDED | stale 返金が result 無確認の async 一度のみ（P-007）。 |
| BUG-024 | FIX_NEEDED | 配当 retry が max 3 で終了し pending なし（P-008）。 |
| BUG-025 | MISSING | BJ/CF hold 永続化・全 reason 起動 recovery が存在しない（P-009）。 |
| BUG-026 | FIX_NEEDED | session put が save 成否を返さず、pending も clear-before-add（P-010）。 |
| BUG-041 | OK | `RecipeLockTable` が villager/recipe の決済を直列化し owner-aware release。 |
| BUG-042 | OK | `postSourceRewardAsync` 同期例外を catch し素材返却と inFlight 解除。 |
| BUG-044 | OK | `remainderAfterBatch` が credited + pending を照合し batch covered 分を消費。 |
| BUG-045 | OK | drain 失敗を `markFailed` または atomic pending ledger へ送り再試行。 |
| BUG-046 | FIX_NEEDED | tax pending が最初の leg 前に保存されない crash gap（P-011）。 |
| BUG-047 | OK | PREPARING を chest 削除前に保存し、全削除/未削除/不明を照合。 |
| BUG-048 | OK | DoubleChest を canonical 化し multi-owner chest を batch から除外。 |
| BUG-049 | FIX_NEEDED | PAYING除外は drop/expire だけで新 escrow による置換を防げていない（P-012）。 |
| BUG-050 | OK | 未解決 world では dropAllAndClose を延期し CLOSED 化しない。offline 時は現在地 fallback。 |
| BUG-067 | OK | slot ごとの delivered sequence を成功時だけ進め、再抽出に `_rN` を使用。 |
| BUG-071 | OK | 単価負値拒否・`Math.multiplyExact` 失敗で pending を保存したまま中断。 |
| BUG-072 | OK | recovery loop が全 session を処理するよう continue 化。 |
| BUG-073 | OK | 税を quotient/remainder 方式で overflow なく計算し inFlight は終了解除。 |
| BUG-075 | OK | wager 初回予約を atomic save で確認し、失敗時は refund/拒否。 |
| BUG-076 | FIX_NEEDED | 日次購入数の保存失敗後も交付し replay でも重複する（P-013）。 |
| BUG-090 | FIX_NEEDED | clone 返却は実装されたが返却箱の crash/save atomic が不十分（P-015）。 |
| BUG-091 | FIX_NEEDED | 永続返却箱自体の enqueue/deliver 失敗処理が不十分（P-015）。 |
| BUG-109 | OK | player PDC の attempt ID を saveData と同時永続化して既交付分だけ reconcile。 |
| BUG-110 | OK | `isClaimed` な ALREADY 分岐も未達 milestone を同じ idem key で再評価。 |
| BUG-111 | OK | Core/Service とも long 加算して target に clamp。 |
| BUG-112 | OK | Content-Length + bounded InputStream で 1MiB を超えた応答を遮断。 |
| BUG-113 | OK | buy の `unitsForCost` exception を `Refuse.AMOUNT` に変換。 |
| BUG-114 | OK | cap 判定は減算比較、集計は飽和加算で wrap しない。 |
| BUG-115 | OK | `Long.MAX_VALUE / 100` 境界と default fallback が起動時に適用。 |
| BUG-116 | FIX_NEEDED | spin 前 seat 検証が近距離・任意着座で実 machine seat 一致ではない（P-019）。 |
| BUG-117 | OK | 保護対象ピストン・燃焼をキャンセル、爆発保護も維持。 |
| BUG-118 | OK | death/dismount/teleport vacate と tick/spin 前検証があり離席ロックと遠隔 spin を遮断。 |
| BUG-134 | OK | complete 非 OK/非 CLAIMED 時に inventory 全体 rollback + marker削除 + saveData。 |
| BUG-135 | OK | 単一 Snapshot を `afterCommit` のみで公開。 |
| BUG-136 | OK | context/localState/desired を snapshot から同時評価し writer で変更。 |
| BUG-137 | OK | warm 時だけ cache を使い、refresh 失敗で即 cold 化して DB 読み戻す。 |
| BUG-138 | OK | cached名だけ解決し OfflinePlayer の UUID を直接利用。同期 Mojang 呼出を回避。 |
| BUG-139 | FIX_NEEDED | trigger 内 CASE END を本体終端として誤分割（P-022）。 |
| BUG-140 | OK | `VaultPlayerNames.nameOf()` が null UUID で null を返す。 |
| BUG-141 | OK | targetId は厳密検証、JSON 文字列は引用符・バックスラッシュ・制御文字を escape。 |

### Wave 3（26 件中 23 OK / 3 FIX_NEEDED）

| BUG ID | 結果 | 短い根拠 |
|---|---|---|
| BUG-032 | FIX_NEEDED | fallback 箱の clear-before-add と保存失敗時の地上 drop（P-016）。 |
| BUG-033 | OK | UNLOAD で参加台帳を除去せず、reload 後に kill できる。 |
| BUG-034 | OK | skill damage の uncancelled/finalDamage>0 成立時だけ Soul 加算。 |
| BUG-035 | OK | Rain は 1,000ms 経過を見て最大 1 回/周期。 |
| BUG-036 | FIX_NEEDED | outbox save 失敗を無視して Core 未 ACTIVE 報酬を失う（P-017）。 |
| BUG-037 | OK | arena ticket 保持 + null/非 living で無報酬 abort、dead 以外は撃破認定しない。 |
| BUG-038 | OK | enable/start の孤立 tag 照合 remove、active 主体は保持。 |
| BUG-039 | OK | arena 内なら非参加者の破壊/設置/bucket も stop。 |
| BUG-040 | OK | extra は次 tick と毎 break 前に hand/durability/material を再確認。 |
| BUG-051 | OK | teleport 直前に online/dead/活用 combat を再検証し返金。 |
| BUG-052 | OK | offline/false teleport で refund と CD 解除。 |
| BUG-053 | OK | ground/feet/head に FIRE/CAMPFIRE/CACTUS/WITHER_ROSE 等を拒否。 |
| BUG-081 | OK | Crossbow projectile tag/weapon を判別し直接殴打や他 projectile とは分離。 |
| BUG-082 | OK | quit/expiry/stop で Backstep/Ult map を清掃。 |
| BUG-083 | OK | loaded world/chunk と onEnable で RGB mobへ再 attach。 |
| BUG-084 | OK | SoulMath が long 加算から cap で飽和。 |
| BUG-085 | OK | 上限到達時は分解せず消失を防止し内側は saturate。 |
| BUG-086 | OK | pack tick 初めに期限切れ cooldown を removeIf。 |
| BUG-087 | OK | TP escape を cancel/離脱処理、world 離脱でも gate を除去。 |
| BUG-088 | OK | Click/Drag/Drop/ItemBreak/Pickup も次 tick apply。 |
| BUG-089 | OK | 10秒刻みの atomic flush が catchup/lifetime 両方を保存。 |
| BUG-119 | FIX_NEEDED | 非 OP の seed なし `/raid test` からランダム再生成（P-018）。 |
| BUG-120 | OK | PLACING の爆発/ピストンを cancel し着火 TNT/minecart を purge。 |
| BUG-121 | OK | `/raid leave` は TP 成功後のみ戻り先を消費し失敗時に復元。 |
| BUG-122 | OK | preflight を 256 edit chunk と tick budget に分割。 |
| BUG-123 | OK | elevator は liquid/fire/hazard を拒否。 |

### Wave 4A〜4E（32 件中 31 OK / 1 FIX_NEEDED）

| BUG ID | 結果 | 短い根拠 |
|---|---|---|
| BUG-013 | OK | `companion-required` の silent false 化を削除し fail-closed gate 化。 |
| BUG-054 | OK | Content-Length 前検査 + 2MiB 超で即 abort＋temp 削除。 |
| BUG-055 | OK | temp Ogg 成功後だけ atomic replace、失敗時は旧 Ogg を温存。 |
| BUG-056 | OK | catalog/zip を worker thread で構築し apply のみ main。 |
| BUG-057 | OK | link-required は未 attach でも gate 登録し attach 後に全員再評価。 |
| BUG-058 | OK | manual は rate limit を先に判定し log read/model call は worker へ移動。 |
| BUG-059 | OK | 発行 nonce の一致 + 一回消費 + timeout/disconnect revoke。 |
| BUG-060 | OK | 空・既定 HMAC secret を startup で拒否（dev は明示許可時のみ）。 |
| BUG-061 | OK | proposed/current ratio と live raw/round も finite/上下限を検査。 |
| BUG-062 | OK | `(deployment_id, proposal_id)` を Core TX 内の raw log で uniqueness を検査。 |
| BUG-063 | OK | transition に expected epoch の WHERE 条件付与。 |
| BUG-064 | OK | 3 store とも dbLock + BEGIN IMMEDIATE/busy timeout で JDBC を排他。 |
| BUG-065 | FIX_NEEDED | `resolved` が Verifier の canonical 計算に渡されていない（P-020）。 |
| BUG-066 | OK | state/watermark seed を同一 transaction/idempotent 補修。 |
| BUG-092 | OK | importer は plugin shared field、command も同じ shared instance を利用。 |
| BUG-093 | OK | canonical null は early error、AssetRegistry も null を Optional.empty。 |
| BUG-094 | OK | PENDING は dirty 維持、AUTO_APPLY 成功時だけ clear。 |
| BUG-095 | OK | APPLY_FAILED から approve を受け ACCEPTED_STUB へ再挑戦できる。 |
| BUG-096 | OK | SHA-256 を厳密 hex64 に検査。 |
| BUG-097 | OK | `schema_version` を integer 1 のみ受理、string/double を拒否。 |
| BUG-098 | OK | bounded body を 10秒 watchdog 後に semaphore を取得。 |
| BUG-099 | OK | diagnosis は sibling temp + fsync + atomic move、秘密漏洩時は旧ファイル維持。 |
| BUG-124 | OK | `/v1/token`・`/v1/upload`・assets 等に request deadline を body 前に設定。 |
| BUG-125 | OK | consumedJti に exp、期限切れのみ prune、満杯は fail-closed。 |
| BUG-126 | OK | JTI を append file に保存し restart 後も blocking。 |
| BUG-127 | OK | descriptor と reader size を decode/read 前に制限する image bomb テスト付属。 |
| BUG-128 | OK | upload/token/meta 全経路で bounded response + finally disconnect。 |
| BUG-129 | OK | preview は monotonic overall deadline + disconnect を実装。 |
| BUG-130 | OK | response 後の BODY_IO/TIMEOUT は non-retryable で fallback 送信を抑制。 |
| BUG-131 | OK | Files.size を HTTP 前に検査し `readNBytes(MAX+1)` と oversize 拒否。 |
| BUG-142 | OK | desired-state は sibling temp の fsync 後に atomic move し、同時読込でも破損 JSON を残さない。 |
| BUG-143 | OK | `controlEpoch` を integral number + long 範囲 + 1 以上で検査し、小数と文字列を拒否。 |

## 6. 次の必須ゲート

1. P-001/P-002 を最優先で正し、元 P0 シナリオを正しいテストで確認すること。
2. 全 pending 配達を crash-atomic に統一し、clear-before-add と add-after-save の両方のケースに crash 注入テストを追加すること。
3. 各 HOLD/税/worker attempt の進捗を次の不可逆動作の前に永続化すること。
4. 本書の FIX_NEEDED/MISSING を CLOSED へ更新したあと、同一差分を再監査する。Gradle は担当間競合解消後に触った全モジュールで実行し、検証ライブを 2 連続 PASS すること。
5. Wave 4F (`BUG-145`〜`BUG-156`) は別レビューとして残件追跡し、未検証のまま一括 GO しないこと。

---

# Round 1B: Wave 4F (PS1 12 件) 監査結果

- 実施日: 2026-12-01
- 対象: `BUG-145`〜`BUG-156`、`build.gradle.kts`、`stage-prod-26.2.ps1`、`build-gacha-resourcepack.ps1`、`live-test.ps1`、`build-client-installer.ps1`
- 方法: 現行全行と `git diff`、実際の成果物構成を静的重点合。PowerShell スクリプトは実行せず、`System.Management.Automation.Language.Parser` でのみ構文解析した。4 PS1 ファイルとも parse error=0。Gradle・秘密・本番には非接触。
- 集計: **OK 11 / FIX_NEEDED 1 / MISSING 0（全 12 件）**。新規不具合は **P0=0 / P1=1 / P2=1**。
- 判定: **NO-GO（Wave 4F）**。BUG-155 の canonical 伝播など主要変更は実装されているが、B-131 `FuguJukebox` 自体を build/stage から落としてしまうため、現行の全機能ランタイムを生成できない。Round 1 の未解消指摘は別途継続して追跡すること。

## Round 1B 指摘

### P-025 — `stage-prod-26.2.ps1` が B-131 `FuguJukebox.jar` を全く build/stage しない。検証ランタイムからジュークボックスが落ちる

- **重要度**: P1（新規リグレッション）
- **関連**: BUG-148（worktree artifact 解決）、既存 B-131 配布経路
- **ファイル**:
  - モジュール存在の証明: `settings.gradle.kts:63-64`
  - `distribution/scripts/stage-prod-26.2.ps1:262-300`（buildTasks 一覧）、`581-659`（StageNext 側 jar map）、`774-779`（config だけを参照）
  - 期待される jar 名: `fugu-jukebox/build.gradle.kts:24-27`
- **欠陥内容**: `FuguJukebox` は独立した Java モジュールで成果物は `FuguJukebox-<version>.jar` だが、`StageNext` の Gradle task に `:fugu-jukebox:jar` がない。コピー先 map にも該当エントリーがない。唯一 `$JukeboxCfg` に deploymentId を同期するだけなので、新規 target では Jukebox 用 jar を永遠に配置できず、既存 target には古い jar が残って現在 source と乖離する。B-130 `FuguRaid` は build/copy 両方に含まれていることを確認した。
- **必須修正方針**: `StageNext` の `buildTasks` に `:fugu-jukebox:jar` を追加し、`nextJars` に `Module="fugu-jukebox"; Name="FuguJukebox.jar"; Pattern="FuguJukebox*.jar"` を加える。`Resolve-ModuleJar` 経由で 1 件だけ選ぶこと。B-131 jar の存在・hash が staged manifest に現れることを smoke/assertion 化し、`StageNext` 完了時に jar と依存モジュールが起動時に確定できるか検証する。

### P-026 — `Test-PaperProcessMatchesTarget()` は相対 `paper.jar` なら任意ディレクトリの Paper を target と誤認する

- **重要度**: P2（BUG-149 の fail-closed 強化不足）
- **ファイル**: `distribution/scripts/live-test.ps1:203-225`、現行の新規起動は絶対パス化済み `994-996`
- **欠陥内容**: `Get-PaperJarFromCommandLine()` が相対 `paper.jar` を返した場合、217 行の rooted 判定が false となり、218〜223 行の target 比較を行わずにそのまま `return $true` する。そのため旧式の `-jar paper.jar --nogui` を起動元が分からないプロセスでも、検証 target の Paper として扱われる。新しい live-test 起動は絶対パスで安全側に修正されているが、過去の marker/restart/既存 Paper プロセスを扱う経路は fail-closed ではない。
- **必須修正方針**: rooted jar だけを一致候補にし、相対 jar は必ず不一致とする。`Start-Process` の WorkingDirectory と `-jar` の実パスをマーカーへ保存して照合する。相対 `paper.jar`、別 worktree、別 verify target、production-looking path の 4 種で「kill も restore も許可しない」ことをテストする。

## Round 1B BUG-145〜156 突合表

| BUG ID | 結果 | 実コード確認と根拠 |
|---|---|---|
| BUG-145 | OK | `stage-prod-26.2.ps1:227-237` が pin ごとに sha256 の有無と hex64 を検査し、欠損/非 hex は `continue` せず即 throw。 |
| BUG-146 | OK | controller/resourcepack/preflight/Discord patch/LevelledMobs merge の external exit を即検査。resourcepack ZIP は temp sibling からの move、stage も missing ZIP を拒否する。 |
| BUG-147 | OK | `Read-Utf8Text` + `Write-Utf8NoBom` が QuickShop/Gacha YAML と deploymentId 更新で使われる。UTF-8 BOM 混入なし。 |
| BUG-148 | FIX_NEEDED | Root hash による `Temp\fugu-build-wt-*`、明示 `-PfuguBuildRoot`、非 runtime jar の除外/複数 jar 拒否は修正済み。ただし B-131 artifact の build/copy 経路欠落を P-025 で検出。 |
| BUG-149 | OK* | production marker は code point と UTF-8 byte の 2 系統、「26.2 - 」検査、link target も確認。新規起動は rooted jar/作成時刻で照合。ただし相対 jar の伝統形式は P-026 が残る。 |
| BUG-150 | OK | `originalOpsExists` を marker に保存し、元不在なら復元時削除、元存在なら backup＋hash 検証を必須化。cleanup も同じ条件で行う。 |
| BUG-151 | OK | Tailscale status は EAP Continue で両出力を回収し、`$LASTEXITCODE != 0` は REFUSAL、port 一致も REFUSAL とする。 |
| BUG-152 | OK | `build-client-installer.ps1:266-286` が `$Root/gradlew.bat` と `Resolve-ModuleJar` を使用し、別 repository のビルド成果物を拾わない。 |
| BUG-153 | OK | stale mods 清掃後に ZIP/mrpack それぞれの mods entry 完全一致を `OpenRead` で検証。追加・旧版・backslash entry は fail-closed。 |
| BUG-154 | OK | `Save-Url` は sibling temp へ curl 後に SHA 合格で move、finally で temp 破棄。`SkipDownload` 時も全 pin を必須ファイルとして検証する。 |
| BUG-155 | OK | desired-state の canonical 64hex を media bridge/proposal config へ同期し、`start-gateway.bat`/`start-worker.bat` へ同一 `$CanonicalDeploymentId` を注入。 |
| BUG-156 | OK | stage の規範 `server.properties` に全必須キーを生成し、live-test は rcon port を既存値から取得・検証してそのまま書き戻す。 |

\* BUG-149 は新規起動・現行実行フローでは止められるが、P-026 の相対 jar 互換経路が残るため零リスク評価ではない。

## Round 1B の必須ゲート

1. P-025 の `FuguJukebox` build/copy missing entry を修正し、B-131 jar copy が staged manifest に現れることを確認する。
2. P-026 で不確かな相対 jar を kill/restore 対象から明示的に外す。
3. Wave 4F 以外に検出された Round 1 の P0/P1 とは独立に、4 PS1 が fail-closed を保ったまま変更されたことを確認するため、両修正後の追加パトロールを実施する。実装者が XML/zip/mrpack を生成できる安全な検証コピーでは、実行確認も 2 連続で求めること。

---

# Round 2A: PS1 指摘（P-021, P-025, P-026）再監査

- 実施日: 2026-12-01
- 対象: `distribution/scripts/controller-set-desired.ps1`、`stage-prod-26.2.ps1`、`live-test.ps1`
- 方法: 修正差分と現行該当コードを読み取り専用で確認し、3 ファイルを PowerShell AST で構文解析した。parse error は全て 0。Gradle・秘密・本番には非接触。
- 判定: **PS1 の 3 件は全て CLOSED。PS1 スコープでは GO**。新規 P0/P1/P2 の検出は 0。Round 1/Java 領域の未解消指摘は、この判定の対象外として引き続き追跡する。

## P-021 — CLOSED: desired-state と DB の現 epoch を統合して monotonic にしている

- `controller-set-desired.ps1:25-148` が SQLite DB を `mode=ro` で開き、`quick_check(1)`、認識済み table の存在、`control_contract`/`controller_state`/`controller_epoch_watermark` と epoch を確認する。未知 schema、読取不能、JSON 異常、非整数、負値時は必ず停止する。
- Python/launcher 不在、実行失敗、解析失敗時も黙って epoch=1 に戻らず、明示 `-ControlEpoch` を要求する fail-closed 方針になっている。
- `controller-set-desired.ps1:152-216` は desired-state と全 DB 候補から最大 epoch を集計する。同一 deployment かつ watermark 追越のない場合だけ最大 epoch を維持し、deployment 変更または watermark 追越時は `maxEpoch+1` にする。同じ deployment の古い snapshot と新しい DB の競合も拒否される。
- `controller-set-desired.ps1:160-175` は小数・文字列など不正 desired-state を受理しない。既存 JSON が無い場合だけ既存データが無い扱いにし、epoch=1 とする。

## P-025 — CLOSED: B-131 の build/copy/seed/manifest 経路がつながった

- `stage-prod-26.2.ps1:272-292` の `StageNext` buildTasks に `:fugu-jukebox:jar` が追加され、`:fugu-raid:jar` も従来どおり存在する。
- `stage-prod-26.2.ps1:582-608` の `nextJars` へ `Module="fugu-jukebox"; Name="FuguJukebox.jar"; Pattern="FuguJukebox*.jar"` が追加され、`Resolve-ModuleJar` 必須解決と target plugin への copy が行われる。複数 jar は fail-closed で拒否される。
- `stage-prod-26.2.ps1:615-621` は FuguJukebox config を「存在しない時だけ」seed し、existing config を破壊しない。
- `stage-prod-26.2.ps1:660-667` の `StageNext` 無効時扱いにも FuguJukebox jar が加わり、他モジュールと選択が一致する。staged manifest は `stage-prod-26.2.ps1:895-913` の plugins/*.jar 走査で FuguJukebox の hash を汎用収集できる。

## P-026 — CLOSED: 相対 jar・別 JAR・別 target を止め、marker でも経路を照合する

- `live-test.ps1:212-222` は ExpectedTarget 必須、rooted jar 必須、`GetFullPath` 後の `paper.jar` 完全一致のみを承認する。相対 `paper.jar` は 219 行で即 `false` となり、旧指摘経路は閉じた。
- `live-test.ps1:361-400` の停止処理は、上記の target 一致に加え Process creation timestamp 必須かつ marker と完全一致を要求する。timestamp がない／違うプロセスは kill しない。
- `live-test.ps1:437-455` は marker の `paperWorkingDir` / `paperJarPath` を refusing production guard として照合し、相対パスや別 worktree を拒否する。旧 marker にフィールドが無い場合も実際のプロセスは rooted jar と作成時刻で止められる。

- `live-test.ps1:457-470` は停止直後のプロセスを再読し、未検証・別 JAR のまま残る場合は restore を禁止する。
- `live-test.ps1:324-359` に `paperWorkingDir`/`paperJarPath` が保存され、`live-test.ps1:1011-1018` は起動時に Current target の絶対 jar と WorkingDirectory を marker へ書き込んでいる。新規起動の rooted/作成時刻照合も一致する。

## Round 2A 追加リグレッション確認

- 3 ファイルとも PowerShell AST parse error=0。
- `StageNext` の Jukebox 追加により B-130 の既存解決ルートは変わっていない。
- `Assert-NotProduction`、ops.json 存在追跡、RCON port の復元、cleanup/EAP Stop の各経路には、今回の 3 件修正に付随する削除・fail-open は見つからなかった。
- 実 DB/実 Paper 起動は未実施のため、上記 CLOSED は静的な差分検証に基づく。実環境での確認は、Java 側の修正完了後に改めて検証 target のみで行うこと。

---

# Round 2B: Java 全 23 指摘再監査 & 総合判定

- 実施日: 2026-12-01
- 対象: Java 側の `P-001`〜`P-020`, `P-022`〜`P-024`（23 件）、各修正差分と新規・更新回帰テスト、ならびに `BUG-001`〜`BUG-156` の最終 GO/NO-GO
- PS1: `P-021`, `P-025`, `P-026` は Round 2A の CLOSED を再確認のうえ総合判定へ含める
- 方法: 実コードとテストの双方を読み、決済確定・不可逆処理・PDC/YAML 保存・再起動の順序を監査。コード編集、Gradle 実行、秘密閲覧、本番接触は行っていない
- 注意: 以下は独立した静的再監査であり、今回の Gradle 実行や実サーバー PASS を主張するものではない

## 1. Round 2B サマリー

| 区分 | 件数 |
|---|---:|
| Java 指摘 CLOSED | 20 |
| Java 指摘 REOPEN | 3（P-008, P-009, P-017） |
| 新規指摘 | 3（P-027〜P-029） |
| PS1 指摘 CLOSED（Round 2A から継続） | 3（P-021, P-025, P-026） |

新規指摘の内訳は **P0=0 / P1=3 / P2=0**。REOPEN 3 件もすべて P1 なので、現在未解消は **P1=6 件**。元の P0 経路である Raid の unknown outcome 二重付与と DeathKeep の CLOSED 保存失敗時交付は止血されたが、決済済み現物の crash 前後には別の喪失・複製経路が残った。

## 総合判定: **NO-GO（BUG-001〜156）**

現行の指摘を元 BUG へ映射すると **OK 150 / REOPEN 6 / MISSING 0**。`BUG-024`, `BUG-025`, `BUG-036` の修正は未完成で、`BUG-008`, `BUG-018`, `BUG-076` には今回新たな crash-after-commit 問題を検出した。P1 が 6 件残るため、156 件を一括で検証環境・本番へ進める判定はできない。

| BUG ID | 現時点の遮断指摘 | 判定 |
|---|---|---|
| BUG-008 | P-028（支払い・CLOSED 成功後、実交付前のクラッシュで選択品を喪失） | REOPEN / P1 |
| BUG-018 | P-027（看板店の商品交付後にのみ交付済みを保存するため再交付可能） | REOPEN / P1 |
| BUG-024 | P-008（slot payout の永続 enqueue 失敗を無視して spin 削除・送金へ進む） | REOPEN / P1 |
| BUG-025 | P-009（BJ の SETTLING write-ahead 保存失敗後も精算を続行） | REOPEN / P1 |
| BUG-036 | P-017（Hunt の outbox 保存失敗を未確定表示にしたが encounter は消す） | REOPEN / P1 |
| BUG-076 | P-029（ticket 購入記録と capture を残したまま交付前に落ちると replay が交付をスキップ） | REOPEN / P1 |

## 2. Java 全 23 指摘の CLOSED / REOPEN 一覧

### CLOSED（20 件）

| 指摘 | BUG | 実コードとテストで確認した内容 |
|---|---|---|
| P-001 | BUG-009 | **CLOSED**。`RaidRecoveryReconciler.java:179-200` は `outcomeUnknown=true` の間、`EXPLICIT_REJECTED` / `CORE_UNAVAILABLE` / `OUTCOME_UNKNOWN` / null をすべて同一 key/payload の安全保留へ戻す。`RaidRecoveryReconcilerTest.java:194-246` が非 OK 4 種で inventory を触らず、`DELIVERED` 確認時のみ除去することを検証する。元 P0 は閉じた。 |
| P-002 | BUG-008 | **CLOSED（元の保存失敗時二重買戻しの範囲）**。`DeathEscrowStore.java:160-176` が CLOSED 保存失敗時に状態を戻し、Bag unlock・unselected drop・選択品交付を止める。`DeathKeepService.java:87-105` は返金し、`PlayerUxSafetyRegressionTest.java:126-249` は保存失敗→非交付→restart 後の 1 回だけの回収を確認。ただし CLOSED 成功直後の別 crash は P-028。 |
| P-003 | BUG-014 | **CLOSED**。Trade は `TradePendingStore.java:175-267` で per-item token・部分交付数・`player.saveData()` を使い、確認後だけ YAML を縮小する。`TradeWave2SafetyTest.java:251-358` は saveData 前、saveData 後/YAML 保存前、部分交付、enqueue/encode 失敗まで検証している。 |
| P-004 | BUG-014 | **CLOSED**。Auction も同一方式で addItem と PDC を playerdata へ保存してから YAML を整理し、PDC 済み token は再 add せず cleanup だけを行う。`AuctionWave2SafetyTest.java:360-460` が crash 両側、部分交付、保存・encode 失敗をカバーする。 |
| P-005 | BUG-017 | **CLOSED**。`AuctionService.java:557-576` は同一最高入札者に追加 hold 方式を使い、旧 standing を保持したまま delta を commit する。失敗時に `standing=null` を保存する `rehold` 復元経路は不要になった。`AuctionWave2SafetyTest.java:464` 以降で旧 standing 維持を検証する。 |
| P-006 | BUG-018 | **CLOSED（full-price escrow・税 leg の範囲）**。`ShopPurchaseService.java:251-258` は price 全額を最初に hold し、`:483-544` で burn/treasury 完了後にのみ交付・finish する。`ShopPurchaseSafetyTest.java:332-459` が net しかない payer の拒否、burn/treasury 失敗時の交付延期、同一 idem key での restart 再開を確認。実交付自身の crash は P-027。 |
| P-007 | BUG-023 | **CLOSED**。`GachaPullService.java:914-949` は reroll hold を capture 前に永続化し、`:1371-1447` は commit 済み capture を release/refund へ収束させる。`GachaCompensationAndShopTest.java:28-188` は stale refund の Core 障害・restart・同一 key 再送と、capture 済み/session 未更新の crash を検証する。 |
| P-010 | BUG-026 | **CLOSED**。`GachaSessionStore.java:194-207` の `put()` は保存成否を返し、`:232-264` の `deliverAndTake()` は PDC token + saveData または持久 pending を確認してから session を取る。`GachaPendingStore.java:117-175` も同じ整合で、`GachaSessionAndPendingCrashTest.java` が crash/saveData/YAML 保存失敗を確認する。 |
| P-011 | BUG-046 | **CLOSED**。`JobsPendingLedger.java:83-109` が PAY→TAX 遷移と leg 進捗を atomic replace で保存し、`JobsTaxSettlement.java:56-97` は同一 key の leg と未削除の収束を再試行する。`JobsWave2SafetyTest.java:120-288` は gross 後・treasury 後・burn 後削除失敗の restart を検証する。 |
| P-012 | BUG-049 | **CLOSED**。`DeathEscrowStore.java:83-104` は `openByPlayer` だけでなく `byId` の PAYING も検査し、連続死亡の新 escrow を拒否して旧レコードを保持する。`PlayerUxSafetyRegressionTest.java:252-342` が支払い中の置換拒否、決済失敗後の旧 escrow 再開を実際に呼び出して検証する。 |
| P-013 | BUG-076 | **CLOSED（元の保存失敗後即交付・単純 replay 再交付の範囲）**。`GachaPullService.java:404-445` は replay を即時交付せず、購入 counter の atomic save 失敗時は ticket を渡さず補償を登録する。`GachaCompensationAndShopTest.java:192-307` は保存失敗時の非交付・返金再試行と replay の重複防止を検証。ただし counter 保存済みの未交付 crash は P-029。 |
| P-014 | BUG-016 | **CLOSED**。`SellReturnStore.java:75-109` の enqueue は encode/save 成否を返し、`:131-223` の deliver は token・部分交付・saveData 後に YAML を整理する。`SellReturnStoreTest.java` が saveData 前後、旧 YAML cleanup、enqueue-failed、legacy 互換を検証する。 |
| P-015 | BUG-090 / BUG-091 | **CLOSED**。`VillagerReturnStore.java:85-155` は返却・overflow enqueue の成否を返し、`:167-271` は PDC + playerdata 保存確認後にだけ pending を更新する。保存失敗時の地面 drop を行わず、テストも crash/partial/保存失敗を含む。 |
| P-016 | BUG-032 | **CLOSED**。`PendingSkillBox.java:151-180` の enqueueOnce は保存失敗を返し、`:187-270` は per-item token の playerdata 永続化後にのみ row を消す。saveData 失敗は add と mark を戻す。`MailboxRewards.java:117-133` は保存失敗時に地上へ捨てず `false` を返し、呼出側 `CombatParticipationService.java:175-189` は pity を確定しない。新規 skill は `MailboxRewards.java:54-55` で常に 1 個のため、live 交付では複数個の partial にはならない。 |
| P-018 | BUG-119 | **CLOSED**。`RaidCommand.java:170-186` は seed あり・なしにかかわらず生成・再生成が必要な `/raid test` を admin 限定にし、ready layout への参加だけを一般権限に残す。`RaidSafetyWave23RegressionTest.java:159` 以降が非 admin の再生成・supersede を拒否する。 |
| P-019 | BUG-116 | **CLOSED**。`SlotSitBridge` は fallback/GSit の seat entity・world・block binding を保存・照合し、`SlotMachineManager.java:531-542` は occupant・machine ID・実着席を spin 前に再検証する。`SlotSitSecurityTest.java` は別椅子・汎用 `Pose.SITTING`・Boat/Minecart・乗り物差替えを拒否する。 |
| P-020 | BUG-065 | **CLOSED**。`PreflightVerifier.java:133-153` は `PlatformManifestHasher.deploymentId(manifest, resolved)` を呼び、渡された resolved hash を canonical 計算へ使う。`PreflightWave4SafetyTest.java:25-97` は pin/compute 混在の受理、pinned hash の上書き拒否、unresolved 拒否、local artifact 経路を検証する。 |
| P-022 | BUG-139 | **CLOSED**。`MigrationRunner.java:251-293` の `TriggerTracker` は trigger 本体の `BEGIN`/`CASE` を深度として数え、外側 `END` だけで本体を閉じる。`CoreWave12SafetyTest.java:230-277` は nested CASE、comment/string 内の BEGIN/CASE/END とその後の statement を確認する。 |
| P-023 | BUG-003 | **CLOSED**。`MirrorService.java:117-166` は FuguRaid の active participant API を soft-depend 反射で照会し、外部 world の参加者も拒否する。Raid enabled 中に照会できない場合は fail-closed。`RtpService` も同じ判定を使い、`MirrorRaidGuardTest.java` は外部 world の active participant・照会不能・非参加者を検証する。 |
| P-024 | BUG-002, 003, 004, 068, 107, 117, 118, 120 | **CLOSED**。annotation 確認に加え、`BlackjackSafetyRegressionTest.java:63-174` は実際の同時 deal lock と精算失敗 chain、`BagListenerProtectionTest.java:71-108` は cancelled pickup の非除去・非 auto-deposit、`BackpackDeathIgnoreCancelledTest.java:50-86` は cancelled death の JB 保持、`RaidEscapeGuardRegressionTest.java:55-207` は外部 TP の実 cancel、`GachaSafetyRegressionTest.java:97-278` は piston/burn/vacate、`RaidSafetyWave23RegressionTest.java:79-155` は PLACING の爆発・piston 副作用を検証する。 |

### REOPEN（3 件）

#### P-008 — Slot payout の「永続 retry」が保存失敗に耐えない

- **重要度**: P1 / BUG-024
- **ファイル**:
  - `fugu-gacha/src/main/java/dev/fugu/gacha/SlotService.java:398-437`, `:703-715`
  - `fugu-gacha/src/main/java/dev/fugu/gacha/SlotPendingPayoutStore.java:117-145`
  - `fugu-gacha/src/test/java/dev/fugu/gacha/CasinoHoldRecoveryTest.java:27-81`
- **残存欠陥**: `store.enqueuePayout(payoutRecord)` の boolean を確認せず、直後に `store.removeSpin()` と transfer へ進む。`enqueuePayout()` は保存失敗を返してもメモリ map へ入れているため、その場の retry は動いて見えるが、再起動すれば disk 上の payout は無い。save 失敗後、spin 削除成功〜transfer 前に crash すると勝者への配当は元 spin からも新 payout からも再開できない。`retryWinTransfer()` も保存失敗をログに出すだけで `attemptPayout()` へ進む。
- **テスト不足**: 新テストは Core transfer の 5 回失敗と restart を確認するが、`slot-pending.yml` の enqueue 保存失敗を注入していない。したがって「5 回超の Core 障害」は PASS しても「保存媒体障害＋crash」は証明していない。
- **必須修正方針**: payout enqueue の永続成功を spin 削除・送金の前提にし、失敗時は元 spin の資金・結果を再開可能に保つ。enqueue-false で transfer 前 crash するテストを追加する。成功済み送金の replay は既存の同一 idem key を維持する。

#### P-009 — Blackjack の SETTLING write-ahead 失敗を無視して資金を動かす

- **重要度**: P1 / BUG-025
- **ファイル**:
  - `fugu-gacha/src/main/java/dev/fugu/gacha/BlackjackService.java:632-658`
  - `fugu-gacha/src/main/java/dev/fugu/gacha/BlackjackSessionStore.java:62-75`
  - `fugu-gacha/src/test/java/dev/fugu/gacha/CasinoHoldRecoveryTest.java:167-257`
- **残存欠陥**: `finish()` は `store.put(stored)` が false でも severe log を出すだけで `settleStored(stored, ...)` を呼ぶ。`put()` の失敗時には disk には旧 session（または無記録）しかなく、それでも hold release/capture・勝者送金を始める。ここで crash すると、再起動側は actual outcome と進捗を復元できず、hold の orphan release によって送金済み勝者へ stake まで戻る、または決済結果を再開できない状態になりうる。永続化対象と全 reason scanner が増えただけで、必須の write-ahead 成功条件は満たしていない。
- **テスト不足**: crash 回復テストは最初から正常保存された `StoredSession` を seed しているため、`finish()` の write-ahead 失敗を通らない。`BlackjackSafetyRegressionTest` の release/transfer 失敗でも、最初の SETTLING 保存は成功する。
- **必須修正方針**: SETTLING/outcome の保存成功以前に資金 leg を開始しない。失敗時は現在の hold・手札・結果を保持して retry 可能にし、保存失敗→release/capture/transfer 前 crash→restart の検証を付ける。各 leg 後の `store.put(next)` についても保存失敗を次 leg の前提として明示する。

#### P-017 — Hunt は outbox 保存失敗でも encounter を終了・消去する

- **重要度**: P1 / BUG-036
- **ファイル**:
  - `fugu-rpg/src/main/java/dev/fugu/rpg/hunt/HuntRewards.java:238-269`
  - `fugu-rpg/src/main/java/dev/fugu/rpg/hunt/HuntService.java:832-887`
  - `fugu-rpg/src/test/java/dev/fugu/rpg/RpgWave3SafetyTest.java:59-93`
- **残存欠陥**: `persistPending()` が false の場合の文言は「報酬は未確定」へ改善された。しかし `settleAndFinish()` は各 grant の保存成否を受け取らず、全員分の処理後に `active=null`, `stats.clear()`, `encounterGate.clear()` を無条件実行する。dirty outbox のメモリ retry 時間内に crash すれば、Core 未 ACTIVE 報酬も encounter の元状態も失われる。元指摘の「保存成功以外で encounter settlement を完了しない」は未達。
- **テストの問題**: `bug036OutboxSaveFailureKeepsRewardInMemoryAndRetries` のコメントには「before the encounter state is discarded」とあるが、実コードは dirty のまま encounter を破棄する。テストは outbox と文言だけで、`HuntService.settleAndFinish()` を通した終了抑止を検証していない。
- **必須修正方針**: 報酬 grant/outbox の全保存成功を終了条件とし、失敗時は encounter と再評価可能な報酬状態を保持する。少なくとも save=false の後に crash/restart しても報酬が再開できる service レベルの回帰テストが必要。

## 3. 新規指摘（3 件）

### P-027 — 看板店は実交付後にしか `itemDelivered=true` を保存せず、商品を再交付しうる

- **重要度**: P1（決済・交付 crash atomic）
- **ファイル**:
  - `fugu-sign-shop/src/main/java/dev/fugu/signshop/ShopPurchaseService.java:515-547`
  - 実交付は同ファイル `:898-928`（`addItem` / chest 追加 / `dropItemNaturally`）
  - `ShopPendingSettlementStore.java:229-255`
  - `ShopPurchaseSafetyTest.java:386-459`
- **欠陥内容**: 税 leg 完了後、`exchange.deliver()` でプレイヤー inventory / 店 chest / 地面へ動かしてから、`s.setItemDelivered(true)` と保存を行う。交付〜保存の crash や保存失敗で disk 上は `itemDelivered=false` のまま pending が残り、再起動時に同じ商品を再度 add/drop する。保存 boolean は確認されない。逆に `decodeReserved()` が null でも交付済みにするため、decode 問題を安全保留にしていない。
- **テスト不足**: 税失敗 recovery は検証済みだが、`FakeExchange.deliver()` は件数を足して必ず true を返すだけで、実交付後の crash や pending 保存失敗を再現していない。
- **必須修正方針**: Trade/Auction と同じく交付 token + PDC/playerdata または確実な受取箱で商品の交付証跡を先に確定し、YAML cleanup はその後にする。offline の地面 drop を交付成功の代替にしない。交付後保存失敗、交付済み PDC＋旧 YAML、decode 失敗をテストする。

### P-028 — DeathKeep は CLOSED 永続化成功〜選択品交付の crash で支払済み選択品を失う

- **重要度**: P1
- **ファイル**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepService.java:87-120`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrowStore.java:160-176`, `:268-283`
  - `fugu-player-ux/src/test/java/dev/fugu/playerux/PlayerUxSafetyRegressionTest.java:126-249`
- **欠陥内容**: P-002 の修正で CLOSED を先に保存するようになったが、YAML へ書く対象は OPEN escrow のみなので、保存成功時点で選択品を含む回収対象は disk から消える。呼出側はその後に `giveItems()` または `dropItems()` を行うため、この間に crash すると、請求だけが確定し、選択品はインベントリにも回復可能な escrow にも存在しない。選択品だけの PAID/delivery pending はない。
- **テスト不足**: 新テストは CLOSED 保存失敗を扱い、保存失敗時に交付しないことと restart 後再開を確認している。今回の保存成功直後・交付直前の crash は再現していない。
- **必須修正方針**: CLOSED への一撃遷移ではなく、PAID/SETTLING と選択品 payload を残したまま交付 token または playerdata への交付を確定させ、確認後に escrow を削除・CLOSED へ進める。close-after-save / crash-before-give を service レベルで再現する。

### P-029 — ticket shop は購入記録保存済み・チケット未交付の replay を「処理済み」として補償せず終了する

- **重要度**: P1
- **ファイル**:
  - `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPullService.java:235-257`（`deliverOrPending`）
  - 同ファイル `:404-465`（replay skip・counter save・実交付）
  - `fugu-gacha/src/test/java/dev/fugu/gacha/GachaCompensationAndShopTest.java:256-307`
- **欠陥内容**: 正常経路は counter の保存成功後にチケットを交付するため、counter 保存〜addItem/pending enqueue の crash は、購入済み・未交付の状態を作る。再起動後の同じ deterministic idem purchase は Core capture `replay=true` となり、`:404-423` は既存 refund が無い限り交付も補償もせず「既に処理済み」で終了する。さらに `deliverOrPending()` は購入用 token を付けず、addItem 後に `saveData()` の成否を見ず return するため、そこから直接の crash 回復にもなっていない。
- **テスト不足**: replay テストは同一実行中に強制的に `replay=true` を返して「新たに交付しない」ことだけを確認する。disk 上に購入 counter と capture だけがあり、ticket/playerdata 交付証跡が無い状態から restart するケースを検証していない。
- **必須修正方針**: purchase id ごとに PAID と交付 token/outbox を永続化し、replay は「交付済みの証跡がある」ときだけスキップする。未交付なら同じ token で交付を再開するか、永続 refund を開始する。counter/capture 済み＋未交付 restart、直接 addItem 後の saveData 失敗を追加する。

## 4. 未解消一覧と次ゲート

| ID | 元指摘 | 重要度 | 今回判定 | 主な未達点 |
|---|---|---:|---|---|
| P-008 | BUG-024 | P1 | REOPEN | slot payout 永続 enqueue 失敗後も spin 削除・送金を続行 |
| P-009 | BUG-025 | P1 | REOPEN | BJ SETTLING write-ahead 失敗後も精算を続行 |
| P-017 | BUG-036 | P1 | REOPEN | outbox 保存未達でも encounter を消去 |
| P-027 | BUG-018 | P1 | NEW | 看板店の実交付後保存による商品複製 |
| P-028 | BUG-008 | P1 | NEW | DeathKeep の CLOSED 後・交付前 crash による支払済み品喪失 |
| P-029 | BUG-076 | P1 | NEW | ticket 購入済み・未交付 replay の無補償スキップ |

次の GO には最低限、次を必要とする。

1. 上記 6 件を crash-after-commit / crash-before-delivery / save-failure の各点で直し、既存の 20 CLOSED と PS1 3 CLOSED を壊さず再監査する。
2. 単なる非 OK・非交付の assert ではなく、**disk に残った実状態＋playerdata の token＋Core replay を restart して**資金・商品がちょうど 1 回となることをテストする。
3. 保存失敗時はメモリ retry のみをもって持久化済みと扱わず、不可逆な次 leg や encounter/escrow/pending の削除を開始しない。
4. コード修正後、担当制約上今回実行できなかった全影響モジュールの Gradle テストを実行し、検証環境でも必要な crash シナリオを確認する。現時点では NO-GO を変更しない。

---

# Round 3: 残 P1 6 件最終再監査 & 全 156 件総合判定

- 実施日: 2026-12-01
- 対象: Round 2B の未解消 `P-008`, `P-009`, `P-029`, `P-028`, `P-027`, `P-017`、各実コードと追加・更新テスト
- 方法: 不可逆動作と保存・交付の順序、メモリだけの補助 map と disk の差異、PDC の永続確認、restart 後の Core replay を静的重点合
- 制約: コード編集・Gradle 実行・秘密閲覧・本番接触なし。ユーザー報告の個別テスト通過は入力として受領したが、以下の CLOSED 判定は本監査で実コードまで確認できたものに限定し、テスト名だけを根拠にはしていない
- 結果: **CLOSED 3 / REOPEN 3**。独立した新規指摘 ID の追加は 0 件。ただし REOPEN した 3 件には、新たに確認した同一領域の crash 経路を含める

## 1. 総合判定: **NO-GO（BUG-001〜156）**

Round 2B の 6 件中 3 件は解消されたが、Hunt・看板店・DeathKeep に各 1 件の P1 が残る。元 BUG へ映射した現時点の集計は **OK 153 / REOPEN 3 / MISSING 0** で、未解消重要度は **P0=0 / P1=3 / P2=0**。したがって全 156 件の一括 GO は出せない。

| 指摘 | BUG | 判定 | 要約 |
|---|---|---|---|
| P-008 | BUG-024 | **CLOSED** | spin→payout の atomic 遷移と保存失敗時の再送抑止を確認 |
| P-009 | BUG-025 | **CLOSED** | SETTLING 保存以前の資金移動を止め、全進捗保存にも失敗伝播を追加 |
| P-029 | BUG-076 | **CLOSED** | 購入 op・pending・PDC token を使い、未交付 replay の救済と既交付 replay の抑止を確認 |
| P-028 | BUG-008 | **REOPEN** | 選択品の 3 段階交付は改善したが、未選択品 drop 前後と PAID 保存失敗後返金の crash が未解消 |
| P-027 | BUG-018 | **REOPEN** | プレイヤー交付は PDC 化されたが、BUY 店の chest TileState は disk flush 保証なしで pending を閉じる |
| P-017 | BUG-036 | **REOPEN** | dirty 中は encounter を保持するが、PendingSettlement がメモリのみで save-failure 後 crash に耐えない |

## 2. CLOSED 判定の根拠（3 件）

### P-008 — CLOSED: spin と payout の状態遷移が一つの原子保存になった

- `SlotPendingPayoutStore.java:145-174` の `transitionSpinToPayout()` は、spin 削除と payout 追加を同じ YAML save で行う。保存失敗時は以前の spin と payout 内容を YAML・メモリ map の両方へ戻す。旧 `enqueuePayout()` も `:124-139` で失敗時に未 commit row を消すため、再起動時に存在しない架空の payout を作らない。
- `SlotService.java:424-452` は atomic 遷移成功後にのみ `transferAsync()` を開始し、失敗時は例外で後続へ進まない。`:772-788` の `retryWinTransfer()` も保存失敗なら送金せずに返る。`:605-650` は保存の再試行後だけ payout retry へ進み、`:729-744` も同じ atomic 遷移を使う。
- `CasinoHoldRecoveryTest.java:261-328` は save=false で転送 0 回・spin 保持・payout 無しを確認し、save 回復と新サービス生成による restart 後に同じ payout key でちょうど 1 回送金されることを検証する。`:28-83` の 5 回連続 transfer 失敗＋restart＋6 回目成功は、既存の Core replay 無期限 retry も維持している。
- Round 2B の「保存失敗後に spin を消し、disk に payout が無いまま送金を試行する」経路は閉じた。

### P-009 — CLOSED: finish の write-ahead と全資金 leg 後の進捗保存を確認

- `BlackjackService.java:647-684` は `store.put(stored)` が false なら `pendingSettlingSave` に残して即 return し、`settleStored()` を呼ばない。メモリ保留中の hold は `:91-105` の `isTrackedHold()` にも含まれるため、orphan scanner が独立に release しない。
- `:686-703` の保存 retry と `recordLegProgress()` は、進捗の atomic save 失敗を例外として chain へ伝播する。実際に `recordLegProgress()` が全資金 leg に接続されていることを確認した: winner 側の stake release・double release・利益 transfer（`:777-849`）、loser 側の stake capture・double capture（`:850-893`）、insurance の release・利益 transfer・loss capture（`:895-978`）。
- 各 leg は最初から Core の同一 idempotency key を使うため、「Core leg 成功後、進捗 save 前の crash」では旧進捗から同じ操作だけを replay し、次の leg には進まない。`:980-1036` は成功 chain 完了時だけ session removal と結果通知に進む。
- `CasinoHoldRecoveryTest.java:330-394` は、finish 保存失敗時に release/capture/transfer がすべて 0 回であること、保留 hold の tracking、保存回復後の release＋利益送金 1 回を確認する。`:167-259` は従来の保存済み SETTLING からの restart 回復も維持している。
- **テスト上の補足**: `recordLegProgress()` 自体の save=false を 8 leg それぞれで注入する専用ケースは、今回の追加テストにはない。実コードと同一 idem key による中断・replay から CLOSED としたが、バラす価値のある追加検証として残す。これをテスト全網羅済みとは宣言しない。

### P-029 — CLOSED: replay を PDC・購入 op・pending の実状態で区別する

- 通常購入は `GachaPullService.java:505-554` で購入 op を counter と一緒に保存し、決定的 token `ticket-shop:<opId>` の pending も永続化できた後に交付する。pending 保存失敗なら交付せず、購入 counter の rollback を試みながらも永続 refund を登録するため、無補償の決済確定にはならない。
- `GachaTicketShopStore.java:63-98` は counter と `recorded-ops` を同じ atomic save に入れ、失敗時は両方を戻す。`:100-128` の rollback も保存成否を返す。`GachaPendingStore.java:73-100,107-121` は deterministic token の重複 enqueue を防ぎつつ存在照会できる。
- replay 時の `GachaPullService.java:421-503` は、(a) PDC 交付 token があれば再 add せず cleanup、(b) 購入 op はあるが PDC が無ければ同じ token で pending を作って救済、(c) 購入 op が無ければ重複 delivery せず refund へ進む。`:241-270` の直接交付も `GachaDeliveryMarker` を使うため、saveData 失敗時は inventory/PDC を戻して持久 pending に退避する。
- `GachaCompensationAndShopTest.java:310-495` は、counter＋pending＋saveData 失敗からの新ストア/new player 再読込後 1 回交付、購入 op 有り・PDC 無し replay からの救済、直接交付の saveData rollback を確認する。
- **テスト上の補足**: `:410-412` の「Second replay」は、その直前で counter が 2 になっているため idem `gacha-shop-...-3` を生成する。`:395-408` の op2 replay とは別の新規購入であり、この 2 行を op2 の PDC 重複防止の証拠には採用しない。実コードの PDC 分岐は確認できるため P-029 の判定は変えないが、厳密な replay 試験は同一 hold op を seed し、capture 対象 op と最終保有量を assert し直す必要がある。

## 3. REOPEN 判定の根拠（3 件）

### P-028 — REOPEN: 選択品以外の実不可逆処理と保存失敗後の支払いがまだ crash に弱い

- **重要度**: P1
- **ファイル**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepService.java:162-248`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrowStore.java:175-215`, `:291-324`, `:345-375`
  - `fugu-player-ux/src/test/java/dev/fugu/playerux/PlayerUxSafetyRegressionTest.java:130-255`, `:349-481`

改善を確認した部分として、`:175-215` の OPEN→PAID→CLOSED、選択品の per-index PDC token・`player.saveData()`・saveData 失敗時の inventory/PDC rollback は有効である。PAID の paid/delivered/unselected flags も YAML に保存され、CLOSED 保存失敗時は PAID へ戻る。

しかし、少なくとも次の 2 経路が残っている。

1. **未選択品の地面 drop 完了前に、持久化した交付証跡がない。** `DeathKeepService.java:227-244` は `store.dropItems()` の true を受けてすぐ `markUnselectedDropped()` にし、その後に初めて `store.saveSync()` を行う。dropItemNaturally の実行〜フラグ保存前に crash すれば、disk 上は `unselected-dropped=false` なので再起動後に同じ未選択品を再 drop する。`dropItems()` (`DeathEscrowStore.java:295-324`) は ground drop を実行するだけで PDC/受取箱の交付証跡を持たず、オフメインでは task へ渡しながら true を先に返す。選択品の PDC は、この未選択品 leg には使われていない。
2. **OPEN→PAID の保存失敗後も、元の請求だけが Core へ確定している。** `markPaid()` は save=false のとき disk は OPEN のまま戻し、`DeathKeepService.java:101-114` は best-effort の `refundAsync()` を呼ぶだけである。この呼出しの完了前 crash、Core offline、または返金失敗後 crash では、再起動した OPEN に対して別のランダム idem で再請求できる。今回導入された PAID には進めなかったため、決済済み証跡の永続 retry もない。

追加テストは、PAID 保存前の選択品 crash、saveData 前後、CLOSED 削除 save 失敗をカバーするが、**未選択品 drop 後・フラグ保存前の crash**と、**PAID 保存失敗＋返金未確定の crash**を再現していない。最初のテストの refund 成功 async stub は、後者を発生させない。

- **必須修正方針**: 未選択品も PDC/確実な受取箱などで restart 可能な交付証跡を先に確定し、確認後にだけ `unselectedDropped=true` を保存する。ground drop をその証跡の代替にしない。請求試行 ID・金額・選択 index を決済前に保存するか、少なくとも PAID 保存失敗時の refund を durable pending で再試行可能にし、元 OPEN へ新規課金する前に同じ決済結果を照合する。

### P-027 — REOPEN: TileState PDC は交付 dedupe になるが、chunk の disk 永続確認ではない

- **重要度**: P1
- **ファイル**:
  - `fugu-sign-shop/src/main/java/dev/fugu/signshop/ShopPurchaseService.java:579-703`, `:1178-1207`
  - `fugu-sign-shop/src/main/java/dev/fugu/signshop/ShopPendingSettlementStore.java:245-272`
  - `fugu-sign-shop/src/test/java/dev/fugu/signshop/ShopPurchaseSafetyTest.java:628-828`

SELL（店が商品を売る）については、Player PDC token・部分交付数・saveData 成功・saveData 失敗時の inventory/PDC rollback・offline 保留と join 再開が実装され、元の再 add 問題は閉じた。`itemDelivered` 保存失敗時のフラグ rollback、最終 remove 成否確認、corrupt decode 保留も確認できた。

一方、BUY（プレイヤーが店へ売る）の通常 chest 交付は、`:1196-1206` で chest inventory へ追加→TileState PDC token 記録→`tileState.update(true,false)` を行うだけである。この update は live block state の適用可否を返すが、実装には **`player.saveData()` に相当する chunk/world の同期 disk flush がない**。それにもかかわらず、`:601-616` で `itemDelivered=true` を pending-settlements.yml に保存してすぐ pending を削除できる。

したがって、(a) live chest/TileState だけ更新され disk は古い状態で、pending YAML だけ削除が永続すれば商品喪失、(b) chest/PDC は永続したが pending は旧状態なら「保存失敗＋crash」を境に再交付余地となる。chest の商品・PDC と settlement YAML という独立した保存領域の atomic 性が保証されていない。

`ShopPurchaseSafetyTest.java:762-828` の `FakeExchange` は、成功した chest add と token map をそのまま残し、実 chest chunk の保存前後を再現しない。したがって FakeExchange で chest PDC dedupe を確認できても、**disk 上の chest 状態まで restart したことにはならない**。

- **必須修正方針**: TileState への live update だけを crash durability の根拠にせず、chest 側の商品・PDC と pending の遅い側が必ず再開できる保存プロトコルを確立する。真の chunk 再読込で token＋商品が残る／残らない両ケースと、pending 保存成否・削除成否を組み合わせて、商品が厳密に 1 個になることを実証する。Player 側の既存 saveData 系修正は保持する。

### P-017 — REOPEN: 保持する PendingSettlement 自体が restart 対象の永続レコードではない

- **重要度**: P1
- **ファイル**:
  - `fugu-rpg/src/main/java/dev/fugu/rpg/hunt/HuntService.java:887-1075`, `:1183-1212`, `:1236-1250`
  - `fugu-rpg/src/main/java/dev/fugu/rpg/hunt/HuntRewards.java:254-274`
  - `fugu-rpg/src/main/java/dev/fugu/rpg/hunt/HuntRewardOutbox.java:89-116`
  - `fugu-rpg/src/test/java/dev/fugu/rpg/RpgWave3SafetyTest.java:109-170`

`settleAndFinish()` が全報酬の Core 成功または durable outbox を待って `active`/`stats`/`encounterGate` を保持し、`tick()` が retry するようにはなった。roll も一度だけ pending intents に固定されるため、同一プロセス内の再抽選は止まっている。

しかし `PendingSettlement` は `volatile PendingSettlement settlementPending` と、その中の intents/settled/notified がメモリ内だけである。Hunt 側にこの encounter・roll・個別進捗を YAML/DB に書く処理も、restart 時に再構築する処理も存在しない。outbox の save=false になった reward は `HuntRewardOutbox` のメモリ map に残るが、**ここで crash すれば outbox entry も PendingSettlement も disk にはない**。`shutdown()` も unsaved 警告後に `settlementPending=null` として encounter を消すため、通常停止でさえディスク障害継続時の再開を保証しない。

`RpgWave3SafetyTest.java:109-170` は、同一サービス・同一 pending オブジェクトのまま broken disk を回復させて `tick()` を呼ぶテストである。これは再試行を確認できるが、**save=false の状態でプロセスを落として再起動する試験ではない**。Round 2B の「保存できていない報酬を永久喪失する」経路は残っている。

- **必須修正方針**: 少なくとも encounter ID・報酬 intents（roll・MVP）・個別 leg の決済/outbox 状態を別途 atomic に永続化し、起動時に reload できるようにする。outbox save=false の crash では、durable だった他報酬と未保存だった残りだけを同じ idem key で再開し、active/stats の完了抑止が restart 後も成立することを検証する。

## 4. 次の GO に必要な残件

| 優先 | 指摘 | 必要な実装・証明 |
|---:|---|---|
| P1 | P-017 | PendingSettlement の永続保存と reload。save=false の実 crash/restart で、未保存報酬と encounter の再開を確認 |
| P1 | P-027 | chest block/chunk PDC＋商品の disk 永続と、pending YAML との独立保存ずれを安全に再開。FakeExchange でなく実 chunk 状態を検証 |
| P1 | P-028 | 未選択品 leg の crash-atomic 交付証跡、および PAID 保存失敗後の請求/返金の持久回復。drop 後・返金前 crash を検証 |

上記 3 件が未解消のため、Round 3 の全 156 件総合判定も **NO-GO** とする。

---

# Round 4: 残 P1 3 件最終再監査 & 全 156 件総合判定

- 実施日: 2026-12-01
- 対象: `P-017`, `P-027`, `P-028` の修正実装と追加 JUnit テスト
- 方法: 実コードの不可逆処理・永続化・起動復元を時系列で読み、テストが live/disk 分離と全インスタンス破棄のどこまで再現するかを再検証
- 制約: コード編集・Gradle 実行・秘密閲覧・本番接触なし。個別テスト通過の申告は監査結果の代替にはしていない
- 結果: **CLOSED 2 / REOPEN 1 / 新規指摘 1（P-030）**

## 1. 総合判定: **NO-GO（BUG-001〜156）**

`P-017` の durable settlement と、Round 4 の `P-027` WorldSave barrier は有効である。しかし `P-028` は事前フラグ化による商品喪失と決済結果不明時の pendingAttempt 消去が残り、さらに `P-030` として看板店の shutdown 時の world=null fail-open を検出した。

全 156 件を元 BUG 単位へ映射した現時点の集計は **OK 154 / REOPEN 2 / MISSING 0**。未解消は P1 が 2 件（`BUG-008`, `BUG-018`）で、全件 GO にはならない。

| 指摘 | BUG | 判定 | 根拠要約 |
|---|---|---|---|
| P-017 | BUG-036 | **CLOSED** | pending intents を付与前に永続化し、leg 単位で復元・同一 idem 精算できる |
| P-027 | BUG-018 | **CLOSED（対象の WorldSave barrier 経路）** | chest/PDC が world save されるまでは `itemDelivered` 化・pending 削除しない。ただし shutdown 経路は P-030 |
| P-028 | BUG-008 | **REOPEN** | `unselected-dropped=true` を drop 前に保存するため事故点で品が無くなり、false を常に未課金扱いする別経路もある |
| P-030 | BUG-018 | **NEW / P1** | shutdown の `world.save()` で world が取得できなくても epoch を進め、保存していない chest を確定扱いにする |

## 2. CLOSED 判定の根拠

### P-017 — CLOSED: 付与前の決定値と各 leg が restart 境界を越える

- **実装**:
  - `HuntSettlementStore.java:82-115,122-184` は `hunt-pending-settlement.yml` から encounter・intents・settled legs・通知状態を復元し、原子 temp+move で保存する。
  - `HuntService.java:901-977` は任意の付与を行う前に `ensureSettlementDurable()` を通る。決済決定ファイルが保存できないなら報酬を動かさない。コンストラクタ（`:99-108`）と `restoreSettlement()`（`:1006-1040`）は起動時に同じ決定値を再読込する。
  - `:1123-1193` は base / damage MVP / support MVP を別々の idempotency key で処理し、既 settled key を再実行しない。Core 成功済み・outbox 永続済みのどちらでも同じ key が再評価され、Core の replay でも重複しない。
  - `:1205-1228` は `settlementStore.clear()` が成功した場合だけ encounter と pending を消す。`start()` も `stop()` も pending 中は拒否される。`shutdown()`（`:1348-1385`）は未完了ファイルを削除せず、最後の進捗を保存して次回起動に委ねる。
- **テスト**: `RpgWave3SafetyTest.java:197-264` は outbox のみ書込不可→全サービス・gate 参照を破棄→新規サービスで pending 復元→新規 start 拒否→disk 回復後に同一 enc/base/MVP key を厳密各 1 件保存することを確認している。`:267-332` は、Core 済み player を再 grant せず、保存失敗だった別 player の base/MVP だけを再開する。`:335-379` は store の round trip・save=false・clear の検証である。
- Round 3 の「dirty outbox と PendingSettlement が両方メモリだけでハードクラッシュ後に消える」という原因は解消された。

### P-027 — CLOSED: WorldSaveEvent 以前は pending を閉じない chest 2 段階化（通常経路）

- **実装**:
  - `ShopPurchaseService.java:732-779` は chest delivery 後に `itemDelivered=true` にせず、world/epoch を `StagedChest` と pending record の双方へ保存して `DEFERRED` を返す。staged 中は epoch が進まない限り同じ処理を続行しない。
  - `ShopPendingSettlementStore.java:47-48,169-197,273-274,368-369` で chest world/epoch がスナップショット・YAML・起動復元まで保持される。restart で Java map が失われても pending から再試行できる。
  - `ShopListener.java:39-42` の `WorldSaveEvent` を受けて `ShopPurchaseService.java:200-245` は epoch を進め、対象 world の staged settlement だけ完了処理を行う。save 後でなければ `itemDelivered=true` は保存されず、その save または最終 remove の失敗も止められる。ディスク chest の PDC は retry 時に ALREADY_DELIVERED として addOne を抑止する。
- **テスト**: `ShopPurchaseSafetyTest.java:479-563` の `DiskBackedChestHarness` は live と disk を分離し、`commitWorldSave()` のみ disk コピー、`simulateCrashRestart()` のみ disk→live 復元を行う。
  - `:921-977` は save 前 crash で空の disk chest＋PDC 無しから納品を再試行し、world save までは pending 保持、save 後に商品 1 個で完了する。
  - `:980-1088` は world save 後の `itemDelivered` 保存失敗・最終 remove 失敗をそれぞれ crash で挟み、disk PDC により追加 0 回の cleanup を確認する。
  - `:1091-1130` は world save 前の反復 retry や無関係 world save で二重納品・途中完了が起こらないことを確認する。
- **限定**: この CLOSED は live world に対する正常 WorldSave barrier の判定である。下記 P-030 の `world.save()` の返却後無条件 epoch 前進は別の回帰として REOPEN 対象に含める。

## 3. REOPEN / 新規指摘の詳細

### P-028 — REOPEN: 「save-before-drop」は再 drop を防ぐが、保存直後・実 drop 直前の商品喪失を作る

- **重要度**: P1
- **ファイル**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepService.java:309-368`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/EconomyClient.java:93-118`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrowStore.java:211-227`
  - `fugu-player-ux/src/test/java/dev/fugu/playerux/PlayerUxSafetyRegressionTest.java:483-706`

`recordPayAttempt()` の決定的 idem、pending refunds の再起動 retry、選択品 PDC は改善された。しかし次の 2 系統が残る。

1. **`unselected-dropped=true` が永続されてから、実 drop 前に crash すると未選択品が喪失する。** `dropUnselectedOnMainThread()` は `:359-365` で先にフラグ保存し、`:366-367` で初めて Bag unlock と `dropItemsSync()` を実行する。フラグ保存直後にプロセスが落ちれば、再起動時には `isUnselectedDropped()==true` のため drop がスキップされる。選択品が交付済みであれば、そのまま escrow close まで進み、未選択品は world にも player にも復元できない。つまり `:329-331` の「dropping 前 save で duplicate 0%」は duplicate 抑止だけの評価であり、元 BUG-008 の商品喪失防止は成立していない。テストは save 失敗時非 drop と **drop 後** crash の 2 点だけで、この save 成功直後・drop 直前 crash を挟んでいない。
2. **Core の曖昧な失敗も「未課金」として attempt を消す。** `EconomyClient.chargeAsync()` は capture 例外・非 OK・null をすべて callback `false` にし、実際に capture commit 済みでも `whenComplete()` では区別できない。`DeathKeepService.java:113-121` はその `false` で `clearPayAttempt()` を実行する。`DeathEscrowStore.java:211-227` は pendingAttempt を保存から消すため、再起動後に別 idem で同じ escrow を購入できる。今回の返金 retry テストは capture 成功→`markPaid` 保存失敗だけを使い、capture commit 後の timeout/exception を再現していない。

- **必須修正方針**:
  - 未選択品については「事前に true」か「実 drop 後に true」のどちらかに単純化せず、world entity 側の交付 token か、少なくとも永続 `DROPPING=true` と環境保存を回復照合する状態機械が必要である。WorldSave barrier または確実な放棄用受取場所を使い、save-before-drop の crash で商品が無くならないこと・drop-after-save の crash で複製されないことの両側を実験する。テストは `:359-365` の保存完了直後・`:366-367` の drop 前に crash を注入すること。
  - `false` を「確実な未課金」に使わない。明示的な `VALIDATION_FAILED`・`NOT_FOUND` など未 commit 保証が得られた場合だけ attempt を消去し、timeout/exception/非 OK の結果不明は同じ operation/idem の replay または release の永続回復を続ける。

### P-030 — 看板店 shutdown は world=null でも WorldSaved 後と同じ epoch に進め、商品を未保存のまま確定する

- **重要度**: P1（新規）
- **ファイル**:
  - `fugu-sign-shop/src/main/java/dev/fugu/signshop/ShopPurchaseService.java:248-273`
  - `fugu-sign-shop/src/main/java/dev/fugu/signshop/SignShopPlugin.java:93-101`

`flushStagedChestWorld(worldName)` は `Bukkit.getWorld(worldName)` が null の場合も `onWorldSaved(worldName)` を無条件に呼ぶ。`flushPendingChestWorldsOnShutdown()` は staged map および pending の保存情報から対象 world を集め、各 null world についてもこの処理を行う。`SignShopPlugin#onDisable` は必ずこれを実行する。

したがって world がない shutdown 経路で、`onWorldSaved()` → epoch 加算 → `finalizeAfterTaxesPaid()` → `itemDelivered=true` → pending 削除 → `finish()` が走りうる。chest の世界が無いため world save も PDC の永続確認もしていないのに、購入者から受け取った商品の requested delivery だけ完了扱いとなる。これは Round 4 で導入した手動 epoch 前進により新たに生まれた fail-open である。

- **必須修正方針**: `world != null` 時だけ `world.save()` と epoch 前進を許可し、world=null なら staged/pending を必ず保持する。通常 WorldSaveEvent を呼んだ扱いにして完了させない。world 不在／pending 任意 epoch の shutdown→restart テストで、chest の disk 保存確認なく `itemDelivered` 化・削除・finish が発生しないことを検証する。

## 4. 次ゲート

1. `P-028` の save-before-drop 直後の crash と capture commit 済みの false/timeout を追加修正・検証すること。duplicate 0 の assert だけでなく、商品喪失 0・二重課金 0 が restart 後に成立することを確認する。
2. `P-030` の world=null shutdown で epoch が進まないこと、pending が残ることを検証すること。
3. 既に確認した `P-017` の durable restart、`P-027` の通常 WorldSave barrier、および Round 3 の `fugu-gacha` 3 件の CLOSED は維持する。
4. 上記 2 件が消えない限り、全 156 件を通じた判定は **NO-GO** のままとする。

---

# Round 5: 残 P1 2 件最終再監査 & 全 156 件総合判定

- 実施日: 2026-12-01
- 対象: `P-030`（看板店の shutdown fail-closed）、`P-028`（3 値決済結果・未選択品の world-save barrier交付）
- 方法: 実コードの返り値・失敗時状態遷移・world save 前後・start/restart・Core replay を重点合し、追加テストの crash 注入点と突合
- 制約: コード編集・Gradle 実行・秘密閲覧・本番接触なし。個別テスト一発 PASS の申告は今回の独立判定の代替にはしていない
- 結果: **CLOSED 1 / REOPEN 1 / 独立した新規指摘 ID なし**

## 1. 総合判定: **NO-GO（BUG-001〜156）**

`P-030` の world 不在・world.save 例外経路は CLOSED。`P-028` の課金 replay 3 値分類は有効だが未選択品 leg に、entity 作成または PDC書込未成立を「交付成功」として扱う別の喪失経路が残った。全 156 件を元 BUG 単位へ映射した集計は **OK 155 / REOPEN 1 / MISSING 0**。未解消は `BUG-008` の P1 が 1 件である。

| 指摘 | BUG | 判定 | 要約 |
|---|---|---|---|
| P-030 | BUG-018 | **CLOSED** | world=null / server=null / world.save 例外では epoch・確定処理を進めず、正常 save のみ完了 |
| P-028 | BUG-008 | **REOPEN** | `dropWithToken()` が entity/PDC の未成立でも true を返し、world save 後の全 token 照合なしで未選択品を CLOSED できる |

## 2. CLOSED 判定の根拠

### P-030 — CLOSED: 実 world save 成功以前には shutdown の確定処理を行わない

- `ShopPurchaseService.java:248-276` は `worldName` の空白、`worldLookup == null`、world 未解決を早期 return とし、`world.save()` の RuntimeException を捕捉して return する。`onWorldSaved(worldName)` は保存完了後だけ実行される。
- `:278-293` の `flushPendingChestWorldsOnShutdown()` は staged map と pending record の両方から対象 world を集めるが、各 world を上記 fail-closed 経路に通すため、world 不在の shutdown は staged/pending を維持する。
- `ShopPurchaseSafetyTest.java:1133-1220` は server null、明示 world null、save 例外の 3 ケースで epoch 0・`itemDelivered=false`・pending 保持・finish メッセージ無しを確認する。crash で未保存 chest を零に戻した後の新サービスでは pending から再試行し、正常 world save で初めて epoch 1・disk stock 1・pending 0・1 回の finish になることを確認している。
- Round 4 の world=null でも `onWorldSaved()` を呼んでいた回帰は閉じた。通常 WorldSaveEvent 経路の既存 CLOSED も維持される。

## 3. REOPEN 判定の根拠

### P-028 — REOPEN: entity/PDC の成立を確認せず `anyDropped=true` にでき、未保存商品を完了扱いにする

- **重要度**: P1
- **ファイル**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepService.java:514-593`, `:640-654`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrowStore.java:528-541`
  - `fugu-player-ux/src/test/java/dev/fugu/playerux/PlayerUxSafetyRegressionTest.java:488-727`

正常系の 3 値分類と barrier は大幅に改善されている。`EconomyClient.java:91-188` では、`DEFINITELY_REJECTED` 以外の結果不明を保持し、`DeathKeepService.java:148-245` の capture 非 OK では pendingAttempt 消去を止める。`:366-408` の sweep は同一決定的 idem でのみ再照合する。`PlayerUxSafetyRegressionTest.java:875-1020` も capture exception・非 OK・replay・明示拒否をカバーする。

しかし、未選択品の leg には次の不成立がある。

1. `BukkitUnselectedDropPort.dropWithToken()` は `:646-652` で `dropped != null && dropped.getPersistentDataContainer() != null && ESCROW_DROP_TOKEN_KEY != null` の場合だけ token を書く。それなのに `:653` は **無条件で `return true`** である。`dropSingleItemSync()` が null を返した、PDC が取得できなかった、key を解決できなかったとき、採用側は token のない交付を drop 成功とみなして `anyDropped=true` にできる。
2. `dropUnselectedOnMainThread()` は `anyDropped` が true なら escrow を現在 epoch に登録する（`:577-591`）。その後の save barrier では `:538-551` が epoch の前進だけを見て `unselected-dropped=true` に保存する。ここで `findDroppedTokens()` を再実行し、期待した全 entity PDC が disk にあるかを照合していない。したがって、実 item/PDC が無くても save 後に永久喪失となる。複数品に 1 件でも失敗・PDC 未設定が混在すれば、残りも全員完了扱いになる。

追加テストの `DiskBackedDropWorld.dropWithToken()` は `:550-559` で常に entity を生成し、必ず所定 token を書き込む。WorldSave 前 crash、save 後 flag 保存失敗、world=null の正常系は検証できるが、null entity・PDC 無し・複数品の一部失敗を注入していないため、この反例を検出しない。

- **必須修正方針**:
  - `dropWithToken()` は実 entity・PDC・token key があり、token を書けた場合だけ true を返す。失敗時は既に生成済みの無 token entity を考慮した安全保留とし、部分成功リストを扱う。
  - save barrier の完了前に expectedTokens の全件を再度照合する。`existingTokens.containsAll(expectedTokens)` のときだけ `unselected-dropped=true` と close を許可する。部分成功なら未交付品だけを再試行する。
  - null entity、PDC 取得不能、複数件の 2 件目 drop 失敗、PDC token 不在で world save した後 crash という restart ケースを加え、全品数 0 喪失・0 重複を検証する。

決済 3 値分類については修正を確認できたが、上記商品喪失経路が残るため `P-028` 全体は REOPEN とする。最終総合判定も、この 1 件が解消されるまでは **NO-GO** とする。

---

# Round 6: P-028 最終再監査 & 全 156 件最終判定

- 実施日: 2026-12-01
- 対象: `fugu-player-ux` の `DeathKeepService.java` と `PlayerUxSafetyRegressionTest.java` の Round 6 変更
- 方法: Round 5 の反証 2 点について実コード・部分成功・PDC 欠損・save 前後・restart の各時系列を再検証
- 制約: コード編集・Gradle 実行・秘密閲覧・本番接触なし。以下は現在ソースの独立した静的監査であり、別途実行中の全 43 モジュール結果はここでは推定しない

## 1. `P-028` 判定: **CLOSED**

Round 5 の残存 2 点はいずれも修正された。

### `dropWithToken()` は不成立を成功として扱わない

`DeathKeepService.java:657-687` は次をすべて満たす場合に限り `true` を返す。

- `ESCROW_DROP_TOKEN_KEY` と空でない token がある
- 指定の drop world が利用できる
- `store.dropSingleItemSync()` が実在する `Item` entity を返した
- `PersistentDataContainer` が存在する
- PDC への token 書込後、同じ key で読み返した値が入力 token と一致する

`dropped == null` は即 `false`。PDC が null、書込内容の読み返しが不一致、書込/読込が例外の場合は `safeRemoveEntity(dropped)` で無 token entity を掃除してから `false` を返す（`:667-694`）。すなわち Round 5 の「実 entity / PDC / token が無くても `true` を返す」経路は閉じた。

### 部分成功と token 欠落のまま保存・完了しない

`dropUnselectedOnMainThread()` は各品を順に drop し、1 件でも `dropWithToken()==false` があれば `allSucceeded=false` として staged 登録をしない（`:592-608`）。既に交付済みの品は PDC token で次回の再 drop を避け、失敗分だけを再試行する。

save barrier に達したとき `:550-570` は `findDroppedTokens()` を再実行し、`verifiedTokens.containsAll(expectedTokens)` が成立する場合だけ `markUnselectedDropped()` と `saveSync()` に進む。不足時には `unselected-dropped=true` にせず staged を解除するため、起動・定期再試行は欠落品だけを生成可能である。

`:579-590` の既存 token 回復、`closePaidIfComplete()` 前の `isReadyToClose()`、world 未解決の早期保留はこのまま有効である。Round 5 の反証「WorldSaveEvent の epoch 進行だけで、実 disk token が無くても完了する」は成立しない。

### 新規テストが反証ケースを直接実行している

- `PlayerUxSafetyRegressionTest.java:1042-1144` は null entity が false・非 staged・PAID になることと、null PDC の entity が `remove()` 掃除されることを確認する。
- `:1147-1253` の 3 件目ドロップ失敗ケースは 1 件目の entity/PDC を残したまま pending にし、回復時に 1 件目を再生成せず 2 件目だけを作成する。加えて `WorldSaveEvent` 時に一部 token を disk から失くすケースを `commitPartialWorldSave()` で注入し、即時完了を拒否、restart 後に欠落品だけを再 drop して最終的に GOLD/IRON 各 1 件へ収束することを確認する。
- 同ファイルの従来ケース（`:489-746`）も、WorldSave 前 crash、save 後のフラグ保存失敗 crash、world=null shutdown を維持しており、追加ケースとの組合せで指摘した喪失・複製の主要時系列をカバーしている。

決済側の `ChargeOutcome` による result unknown 保持と同一決定的 idem replay も維持されている。Round 6 時点で独立した新規指摘は **なし**。

## 2. 全 156 件の最終判定: **GO**

元の `BUG-001`〜`BUG-156` と後続の `P-001`〜`P-030` まで、これまでに検出された未解消 P0/P1 指摘はなくなった。

| 判定区分 | 件数 |
|---|---:|
| OK | **156** |
| REOPEN | **0** |
| MISSING | **0** |
| 新規指摘（Round 6） | **0** |

以上から、全 156 件に対する最終判定は **GO** とする。これは現在のソースと新規/更新テストを静的に突合した監査結果であり、指揮官側で実行中の全 43 モジュール一括テストの成否を代行して保証する意味ではない。
