# B-279 独立パトロール Patrol-D（Savant 横断）レポート

- **判定: PASS**
- **件数: P0=0 / P1=0 / P2=2 / P3=7**
- 対象: `feat/b279-gacha-overhaul` の未コミット差分（基準 main `1d8c1192`）全レーン横断
  （S1 サーバー本体、S2 台帳・Bridge・自動再開、CORE Core 照会、C1 Companion 画面、D1 検証手順、修正レーン Fix-1 以降）
- 方法: **Read-Only 静的巡回**（差分・現行ファイル・設計書の読解のみ。ビルド・テスト実行は規約により未実施。
  単体結果は既存記録 `docs/audits/2026-12-19-B-279-unit-tests-summary.txt`＝375 suites / 2,457 tests / failures 0 / skip 1 を参照）
- 契約正本: `docs/audits/2026-12-19-B-279-gacha-design.md`（§3 全体・§3.6・§6）、
  `docs/batches/B-279-GACHA-OVERHAUL.md`、UI 正本、`2026-12-19-B-279-verification-plan.md`
- 前回パトロール: `-patrol-A-server.md`（PASS）/ `-patrol-B-ledger.md`（FAIL: B-01）/ `-patrol-C-companion.md`（FAIL: C-01）

## 総括

横断観点（二重課金・二重履行・二重交付、`PENDING_CHARGE` の Core 照会自動判定、再履行の状態遷移、
矛盾凍結・不明の維持、S1 公開 API と S2 配線、A-5 破損セッション、D-1 履歴・図鑑）を静的に確認した結果、
**P0/P1 は検出されなかった**。前回 P1 の 2 件（B-01 照会タイムアウト累積、C-01 図鑑収集数の二重定義）は
現行コードで修正済みであることを確認した（下記「前回指摘の再確認」）。P2 は運営時の解消経路と
経済系復旧ロジックのテスト不足の 2 件で、データ損失・経済破綻に直結するものではない。

---

## 指摘一覧

### D-01（P2）`LEDGER_CONTRADICTION_FROZEN` に管理コマンド上の解消経路がない（自動照会で新たに到達可能）

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaCommand.java:657-680`（resolve-fulfilled）、
  `:681-698`（mark-rejected）、`:700-745`（reissue-refund）、
  `fugu-gacha/src/main/java/dev/fugu/gacha/GachaLedgerDb.java:5873-5883`（矛盾凍結への遷移）、
  `fugu-gacha/src/main/java/dev/fugu/gacha/GachaRecoveryService.java:294`（PAYLOAD_MISMATCH→矛盾凍結）
- 内容: B-279 の Core 照会で `PAYLOAD_MISMATCH` は `LEDGER_CONTRADICTION_FROZEN` に遷移するが、既存の
  管理サブコマンドはこの状態をすべて拒否する（`resolve-fulfilled` は `CHARGE_CONFIRMED_PENDING_FULFILL` のみ、
  `reissue-refund` は `CHARGE_CONFIRMED_*` のみ、`mark-rejected` は `UNKNOWN/FROZEN_AWAITING/PENDING` のみ）。
  プレイヤーは `PAYMENT_NON_TERMINAL_STATES` により新規課金を恒久ブロックされ、運営もコマンドからは
  払い出し・返金のどちらも選べない（手作業で DB を触るしかない）。設計は「矛盾凍結＝手動 reconcile」と
  するが、その手段がコマンド面に存在しない。
- 根拠: 設計メモ §3.6「PAYLOAD_MISMATCH→LEDGER_CONTRADICTION_FROZEN」、§3.3 D-5「矛盾凍結は凍結維持」、
  `GachaLedgerDb.PAYMENT_NON_TERMINAL_STATES`（:80-89）。従来も stage3a の「完了行あり」で矛盾凍結は
  生じ得たが、照会自動判定により到達理由が増えた。
- 修正案: 矛盾凍結専用の解消コマンド（evidence＋admin_reconcile_audit 必須。例
  `admin payments resolve-contradiction <attemptId> fulfilled|refund <evidence>`）を追加し、
  refund は既存 `reserveRefundTx` のガードを緩めずに矛盾行用の状態遷移を設計する。少なくとも
  運用手順書に DB 直接操作の手順を明記する。

### D-02（P2）ログイン時チケット消費復旧の判定分岐に直接の単体テストがない

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPullService.java:5032-5125`
  （`recoverOneConsumptionOnJoin`: NOT_CONSUMED / 消費確定 / 凍結維持の判定）、
  `:5147-5302`（`fulfillRecoveredSingle/Batch/GokujoConsumption`）、
  `fugu-gacha/src/main/java/dev/fugu/gacha/GachaLoginRecoveryListener.java`
- 内容: 現行テストはリスナーの委譲と例外握り潰しのみ（`B279S2LedgerBridgeRecoveryTest.java:1079`
  `loginRecoveryListenerDelegatesAndSwallows`）。経済に直結する判定
  （マーカー一致、スロット差分 verifiedConsumed、nonTargetDecreased、`verifiedConsumed > requestedCount`
  の凍結、曖昧時の凍結維持）は回帰検知手段がない。`PlayerdataNbtVerifier` 自体のテストもない。
- 根拠: 設計メモ §3.3 D-5「未消費なら NOT_CONSUMED（券は残る）、消費済みなら履行 TX を再実行、
  曖昧なら凍結維持」。誤判定は景品の誤交付または欠落に直結する。
- 修正案: 実 `.dat` fixture（`PlayerdataNbtVerifier` はファイル入力）と in-memory 台帳を使い、
  (1) マーカーなし・差分なし→NOT_CONSUMED、(2) マーカー一致・対象減→履行、(3) マーカー不一致・対象減あり→凍結、
  (4) `verifiedConsumed>requestedCount`→凍結、(5) 非対象減少→凍結 の 5 分岐を固定する（`Bukkit.getPlayer`
  とパス解決のみ seam 化）。最低でも (1)(3)(4) は追加すべき。

### D-03（P3）再履行の完了行チェックが別名語彙（`BUY_TICKET`/`PULL_COIN`）を知らない

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaLedgerDb.java:4154-4206`
  （`hasBusinessCompletionLocked` は `TICKET_BUY`/`COIN_*`/`REROLL_*` のみ） vs
  `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPullService.java:4850-4885`
  （再履行は `BUY_TICKET`/`PULL_COIN` 別名も受理）
- 内容: 再履行 switch は別名を受け付けるのに完了行チェックは別名を canonical 語彙へ解釈しない。現行コードは
  別名を台帳へ書かないため実際には到達しないが、別名行が存在した場合 `PULL_COIN` は完了済みでも検出できず、
  セッションガード（`refulfillCoinSessionFromRecovery`）だけが二次防御になる。`BUY_TICKET` は
  `ticket_shop_daily` を見落とす（delivery_entitlements 側で通常は検出できる）。
- 根拠: 設計メモ §3.3 D-5「二重履行防止の同一 TX 完了行チェックを必ず通す」。
- 修正案: `hasBusinessCompletionLocked` の先頭で `action_kind` を canonical 語彙へ正規化してから分岐する
  （`BUY_TICKET→TICKET_BUY`, `PULL_COIN→COIN_CLASSIC`）。1 行の追加で防御が対称になる。

### D-04（P3）図鑑の収集数は保持 300 件ウィンドウ集計のため、抽選が進むと減り得る

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaLedgerDb.java:5490-5511`
  （`countDistinctOwnedByRarity`）、`fugu-gacha/src/main/java/dev/fugu/gacha/GachaCompanionBridge.java:930-945`、
  `fugu-companion-fabric/.../FuguGachaScreen.java:201-220`（`codexCollectedTotal`）
- 内容: Q1 の「当選済みユニーク景品」は恒久の意味を含むが、実装は履歴保持 300 件が母集団のため、
  301 件目以降で古いユニークが履歴から落ちると収集数・景品一覧から消える（減少し得る）。C-01 の修正で
  画面に「保持最大300件のサーバー集計」と明記され矛盾表示は解消したが、意味論は「当選したことがある」と
  完全には一致しない。
- 根拠: 設計メモ §1.1 Q1、§3.3 D-1（codex `ownedCount`）。
- 修正案: 恒久化するなら `(player_uuid, prize 種別)` の upsert テーブルを履歴記録 TX に併設する。
  今回の範囲で許容するなら設計メモ §3.3 に「図鑑は保持 300 件ウィンドウ」の限定を追記する。

### D-05（P3）旧セッションの保存時に `prize_pool_version` が現行版へ書き換わる

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaSessionStore.java:271-281`（`toRow` は常に
  `GachaPrizePool.POOL_VERSION`）、`fugu-gacha/src/main/java/dev/fugu/gacha/GachaLedgerDb.java:2974-2986`
  （upsert で `prize_pool_version=excluded...`）
- 内容: 旧プールで生成された `prize_bytes` 付きセッションも、`markRevealed` 等の通常保存で version=2 が
  記録される。後日 `prize_bytes` が失効・破損した場合に「現行版だから列から再構築してよい」と誤判定し、
  元と異なる景品で復元され得る（EC393 の「記録版一致時のみ再構築」の意図とずれる）。
- 根拠: 設計メモ §3.3 D-4（EC393）。
- 修正案: 保存時に既存行の `prize_pool_version` を保持する（0 は 0 のまま）か、`fromRow` の再構築対象を
  「作成時から prize_bytes が無い行」に限定する。

### D-06（P3）Companion の 0 円再抽選の進行 notice に「（無料）」が付かない

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaCompanionBridge.java:714-717`
  （`st.notice = "再抽選中…"`） vs `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPullService.java:4125-4126`
  （クラシックは「再抽選中…（無料）」）
- 内容: EC92 の 0 円再抽選の表示統一がクラシック経路のみで、Companion 経路は有料時と同じ文言のまま。
  ボタン側は「無料」表示済み（`FuguGachaScreen.java:769-772`）だが、進行 notice は経路で不揃い。
- 根拠: 設計メモ §3.3 D-3（EC92「「無料」表示へ統一」）。
- 修正案: `handleReroll` で対象 mode の `reroll*CostMinor == 0` のとき「再抽選中…（無料）」にする。

### D-07（P3）破損セッション所持者へのログイン時案内がない

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPullService.java:3820-3827`（`remindIfNeeded`）
- 内容: 通常セッションは「未完了のガチャがあります — /gacha resume」を出すが、破損セッションは何も出ない。
  プレイヤーは抽選を試みて初めて「要復旧」を知る。A-5 は運営確認を要する状態のため、ログイン時に
  「未完了のガチャがあります（要復旧） — 運営に確認してください」を出すのが親切。
- 修正案: `remindIfNeeded` に `sessions.isCorruptSession(playerId)` 分岐を追加（1 行）。

### D-08（P3）図鑑の GOKUJO レアリティ行に意味のないレベル帯が表示される

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaCompanionBridge.java:1210-1223`
  （`toBandHint(bands, GOKUJO)` → 1/1/2/2）、`GachaLevelBands.java:105`（GOKUJO は「unused」）、
  `fugu-companion-fabric/.../FuguGachaScreen.java:1642-1648`（`mainMax<=0 && upsideMax<=0` のときのみ
  「（実物景品抽選）」表示）
- 内容: 極上は実物景品抽選でレベル帯を持たないのに、codex 行は「主帯 Lv.1 / 上振れ Lv.2」と表示する。
  `D-2` で oddsLines から極上を除外した方針と表示が食い違う。
- 根拠: 設計メモ §3.3 D-2（極上はレベル帯不要）、§3.2 B-8（帯は実設定生成）。
- 修正案: `buildCodexEntries` で GOKUJO 行の帯を 0,0,0,0 にする（クライアントは既存条件で
  「（実物景品抽選）」を表示する）。

### D-09（P3）Core DB 復元後の `NOT_FOUND` 自動確定は「未課金」を誤断定し得る（運用前提の明記推奨）

- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaRecoveryService.java:293`、
  `fugu-gacha/src/main/java/dev/fugu/gacha/GachaLedgerDb.java:5862-5871`
  （`NOT_FOUND`→`CHARGE_REJECTED_DEFINITIVE`）
- 内容: 照会は「operations が権威で、失われていない」前提で NOT_FOUND を確定拒否とする。Core DB を
  バックアップ復元した場合など、実際には課金済みでも operations に残っていなければ未課金と断定され、
  終端状態のため管理コマンドから返金・救済できない（プレイヤーは再課金可能）。Q3 でユーザー承認済みの
  仕様であり、コードの欠陥ではない。
- 修正案: 運用注記（Core 復元時は照会自動判定を無効化する手順、または復元前後の操作 ID 突合）を
  検証記録・運用手順へ追記する。

---

## 横断確認（問題なしと確認した事項）

### 経済・データ保全

- **二重課金**: Core の `operations.idempotency_key UNIQUE` ＋ chargeIdemKey は attempt ごとの UUID 系で、再履行は Core へ課金再送しない（照会は読み取りのみ。`CurrencyCore.java:251-299` は SELECT のみで `replayIfPresent`/`applySinkChargeLegs` を呼ばない）。`postSinkChargeTx` の hash 式 `sink|key|player|currency|amount|reason`（:813-824）と照会側再計算（:276-287）は一致。
- **二重履行**: 再履行候補は `CHARGE_CONFIRMED_PENDING_FULFILL` / `CHARGE_CONFIRMED_UNFULFILLED_FROZEN` のみ（`GachaLedgerDb.java:5576-5597`）。完了行チェック（TX 内）＋履行 TX の状態 CAS（`fulfillPaymentAttemptTx` :4382-4423）の二重防御。業務行と payment 状態は同一 TX で書かれ、部分適用状態は存在しない。
- **二重交付**: 非終端 payment 状態は新規課金をブロック（`PAYMENT_NON_TERMINAL_STATES` :80-89）。再履行でセッション/破損ガード必須（:4943, :5161, :5215, :5267）。
- **`PENDING_CHARGE` 自動判定**: FOUND は payload hash 完全一致＋player 一致＋status COMMITTED のみ確認（`GachaRecoveryService.java:276-297`）。FOUND 非 COMMITTED・UNSUPPORTED・ERROR・タイムアウト・行なし以外は凍結維持。MISMATCH は矛盾凍結。`remainingNanos` の**全体デッドライン**で行ごと累積は解消（:158-174, :226-246。B-01 の修正確認済み）。
- **状態遷移**: 確認/拒否/矛盾の各遷移は `state='PENDING_CHARGE'` ガード付き CAS（:5846-5883）。`demoteConfirmedPendingFulfillToFrozen` は完了行存在時に demote しない（:5943-5988。A-01 の修正確認済み）。
- **矛盾凍結・不明の維持**: `CHARGE_UNKNOWN_FROZEN`・矛盾・REFUND_*・配送不明は再履行対象外で、stage3a でも不変。例外は D-01 の解消経路欠如のみ。
- **未課金の誤確定防止**: hash 不一致は FOUND にしない。明示 currencyId 指定時はその 1 候補のみで検証（`CurrencyCore.java:306-327`）。Gacha は台帳の currency_id を渡すため候補フォールバックは実質使われない。

### レーン間契約整合

- S1 公開 API（`isBusyFor` :1440、`refulfillPaymentAttemptFromRecovery` :4766、`recoverTicketConsumptionOnJoin` :4969、
  `sessions().isCorruptSession/refreshCorruptSessions`）と S2 の呼出（`FuguGachaPlugin.java:238-247`、
  `GachaLoginRecoveryListener`、`GachaCommand.java:1003-1020`）は一致。反射配線（:835-990）は
  `setSlotBusyProbe`/`setGachaBusyProbe` を名前スキャンで捕捉し Proxy 経由で述語を注入（未配線時は警告のみ＝既知 A-10）。
- A-5 破棄コマンドは非破損セッションを拒否し削除しない（`GachaCommand.java:1071-1088`、B-02 の修正確認済み）。台帳側は削除＋監査を同一 TX（`GachaLedgerDb.java:5776-5822`）。
- D-1: 全抽選経路（単発・一括・コイン・無料・再抽選・極上・復旧履行・YAML 外）で記録配線を確認。無料子と確定 TX 内記録は `insertPullHistoryLocked`、他は確定 TX 成功後の独立 INSERT（設計注記どおり）。保持 300 件の削除は記録 TX 内（:5354-5401）。履歴は本人 UUID のみ（プライバシー要件充足）。
- 図鑑: サーバー `ownedCount`（GOKUJO は gokujo_hit=1 のみ、:5490-5511）＋極上 won 行、クライアントは GOKUJO レアリティ行を除外して合算（`FuguGachaScreen.java:201-220`）で二重計上なし。D-04/D-08 の意味論のみ。

### Fail-Closed

- 設定検証は onEnable で `validateStartupConfig`→構築時 catch→disable（`FuguGachaPlugin.java:188-213`）。§3.5 の全キー（極上 prizes/win-chance、レベル帯重み、enchant-max、無料確率、リロール負値・int 上限・FULL オーバーフロー）をカバー。
- スキーマ移行は単一 TX・冪等・失敗時ロールバック、`schema_version > 2` は拒否（`GachaLedgerDb.java:1445-1460`）。起動失敗は disable に乗る。
- 照会失敗（UNSUPPORTED/ERROR/タイムアウト/例外/null future）はすべて `UNKNOWN_FREEZE` へ倒し起動を止めない（`GachaRecoveryService.java:239-268`）。ログイン復旧は例外を握り潰してログインを止めない（`GachaLoginRecoveryListener.java:48-60`）。

### 後方互換

- `FGC1`/`FGK1` version 1・必須キー不変、S2C 末尾 6 キー追加のみ。旧サーバー時の既定値（historyPresent=false, balanceOk=true, enchantMaxLevel=0, 固定文言）を両側テストで固定（`B279WireCodecTailTest`、`GachaProtocolCompat4WayTest` 拡張、`b279OldServerWireDecodesToTailDefaults`）。C2S（`GachaAction`）は差分なし。
- 既存 19 テーブルの DDL・意味は不変（追加のみ）。`SessionRow`/`GachaSnapshot`/`CurrencyService` は旧コンストラクタ・default メソッドを維持し既存呼出を壊さない。
- 数値・確率・価格・上限・天井は不変（`config.yml` 未変更、定数 90/10・50・3.0%・0.0001%・10,000 minor・日次 5・リロール 150,000/100,000/100,000 を確認。差分で数値変更なし）。

### 秘密・本番・人 OP 名

- 差分に `secrets/`・API キー・webhook・`pins.json`・本番パス・人 OP 名 5 名の接触/出力なし（grep 確認）。

---

## 前回指摘の再確認（本パトロールで修正/残存を確認）

- **修正済み**: A-01（demote）、A-02（ログイン復旧のセッション/破損ガード）、A-03（corrupt マーカー自動解除の撤去）、A-04（label フォールバック限定）、A-08（重み合計オーバーフロー）、A-09（素材名解決）、B-01（全体デッドライン）、B-02（破棄コマンドの破損ゲート）、B-03（CLAIM 案内の分割）、B-04（設定検証テスト）、B-09（再履行 boolean 化）、C-01（図鑑収集数の定義統一）、C-02（サーバー側 tail テスト）、C-05（historyPresent の読み取り失敗時 false）、C-06（pending-aware 枚数）、C-07（片側潰れ帯）、C-08（歩幅定数共有）。
- **一部残存**: A-05（リスナーのイベントレベルテスト）、A-06（D-5 S1 入口の直接テスト）、C-03（B-5 pendingGachaOpen は未テスト）。
- **未修正（P3 中心・既知）**: A-07（天井ラベルの経路間不一致）、A-10（probe 既定 fail-open）、A-11（reloadFromLedger のクリア後例外）、B-05〜B-08、B-10〜B-12、C-04（bot 180 秒）、C-09（毎フレーム再計算）。

## 対象外・留意

- 本レポートは静的巡回の結果であり、ビルド・単体・ライブ・実クライアントの実行結果を根拠としない（規約により実行禁止）。ゲーム内挙動の最終確認は Wave 3 の証跡（`2026-12-19-B-279-evidence/`）とユーザーの実クライアント目視による。
- このファイル以外への書き込みは行っていない。
