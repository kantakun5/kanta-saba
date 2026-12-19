# B-279 独立パトロール Patrol-B（台帳・Bridge・自動再開・Core 照会）レポート

- 判定: **FAIL**
- 件数: P0=0 / **P1=1** / P2=3 / P3=8
- 対象: `GachaLedgerDb`（スキーマ v2・移行・照会フェーズ・履歴/極上準備/未受取/破損セッション API）、`GachaCompanionBridge`（buildSnapshot・CLAIM）、`GachaCommand`（A-5）、`FuguGachaPlugin`（D-5 配線・設定検証）、`GachaRecoveryService` / `GachaLoginRecoveryListener`（新規）、`CurrencyService`（照会 API 契約）、`CurrencyCore`（読み取り専用照会）、テスト4ファイル。契約正本は設計メモ §2.2 / §3.3 / §3.4 / §3.5 / §3.6 / §6。
- 確認済みの良好点（要点のみ）: スキーマ移行は追加のみ（既存DDLの削除・変更なし。`migrateSchemaV1ToV2Locked` GachaLedgerDb.java:1218 は TX 内・冪等・失敗時 rollback で fail-closed。`txLocked`:1095 の rollback/reopen 含む）；PENDING_CHARGE 遷移は全て `state='PENDING_CHARGE'` ガード付き CAS（:5820-5857）；FOUND 非 COMMITTED→凍結、UNSUPPORTED/ERROR/タイムアウト→凍結（GachaRecoveryService.java:193-214）で設計どおり；Core 照会は SELECT のみ・payload hash 完全一致必須・残高/operations/postings 不変がテストで担保（CurrencyCore.java:226-299、CurrencyCoreChargeLookupTest）；default メソッドは fail-closed UNSUPPORTED で既存実装者を壊さない（CurrencyService.java:55-58）；再履行は台帳側の完了行フィルタ（`refulfillConfirmedAttempts` GachaRecoveryService.java:337-397）＋S1 履行 TX 内 CAS の二重防御、対象は `CHARGE_CONFIRMED_PENDING_FULFILL` / `CHARGE_CONFIRMED_UNFULFILLED_FROZEN` のみ（GachaLedgerDb.java:5573-5594。`CHARGE_UNKNOWN_FROZEN`・矛盾凍結・配送不明は不変）；A-5 は権限再確認・空 evidence 拒否・二重実行拒否・refresh 呼出・`OK ledger discard-corrupt-session <uuid>` 形式を確認；ログインリスナーは例外を握り潰しログインを止めない（GachaLoginRecoveryListener.java:48-61）。

## 指摘

### B-01 [P1] Core 照会タイムアウトが「行ごと3秒」で累積し、起動時間の上限3秒（設計§3.3/§3.6）を満たさない
- 場所: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaRecoveryService.java:47,163,265-277`（`future.get(lookupTimeout)` を行ごとに実行、上限 `MAX_PENDING_CHARGE_LOOKUPS=1000`）、`GachaLedgerDb.java:1675,1684-1697`（recovery 側でも未キャッシュ行に同じ3秒待ち）。呼出は `FuguGachaPlugin.java:130-146`。
- 内容: 設計は「照会は同期待機し、起動時間への影響は上限3秒」「タイムアウト…は起動を止めない」と規定するが、実装は行ごとに3秒待つ。Core の書込キューが停滞する異常時（まさに D-5 が扱うべきクラッシュ残留場面）、PENDING_CHARGE が多いと onEnable 本スレッドが最大で 1000行×3秒＝約50分（recovery 再列挙分を加えればさらに）ブロックされ、ウォッチドッグによるサーバー強制終了・再起動ループを招く。タイムアウトした照会タスクは Core writer キューに残存し、起動後に未処理 SELECT が実課金より前に滞留する副次作用もある。
- 根拠: 設計メモ §3.3 D-5 第1項「照会は同期待機し、起動時間への影響は上限 3 秒（通常は数 ms）」、§3.6 失敗時「3 秒タイムアウトは…にフォールバックし、起動を止めない」。現行コメント自体が "3s synchronous wait per row"（GachaRecoveryService.java:27）と明記する乖離。
- 修正案: サービス全体（Phase1＋recovery フック共用）で単調なデッドライン（例: 開始時刻＋3秒）を保持し、期限超過後は照会をエンキューせず即 UNKNOWN_FREEZE を返す。あわせて上限件数も引き下げるか、期限内処理数をログに残す。

### B-02 [P2] `discard-corrupt-session` が破損チェックなしに任意の（健全な）セッション行を削除できる
- 場所: `GachaLedgerDb.java:5750-5796`（存在のみ確認して DELETE）、`GachaCommand.java:1036-1087`（corrupt 判定なしに呼出）。
- 内容: 台帳もコマンド層も対象セッションが実際に再構成不能（破損）か検証しない。権限者（op / `fugu.gacha.admin`）の誤操作で、課金・券消費済みで未確定表示の健全なセッションを消すと景品が失われる。監査証跡は同一TXで残るため P2 とするが、設計 A-5 の趣旨（破損セッションの管理復旧手段）からは対象検証が欠けている。現行テスト `discardCorruptSessionCommandContract`（B279S2LedgerBridgeRecoveryTest.java:674-743）も健全な `sessionRow` を削除成功として固定化している。
- 根拠: 設計メモ §3.1 A-5「再構成不能セッションの上書き防止＋管理復旧コマンド」。`GachaSessionStore` には破損集合判定 `isCorruptSession`（GachaSessionStore.java:181）が既に存在し、照合可能なのに未使用。
- 修正案: 削除前に `pullService.sessions().isCorruptSession(uuid)` を確認し、非破損なら `ERR INVALID_STATE_OR_CAS` を返す（テスト seam には Predicate 注入）。または台帳側で再構成不能を判定してから削除する。

### B-03 [P2] pendingCount（5状態）と CLAIM 対象（2状態）の不整合で、凍結時の案内文が誤りになる
- 場所: `GachaLedgerDb.java:5716-5743`（`countPendingDeliveries` は PENDING_DELIVERY / DELIVERY_DISPATCHED_VERIFYING / DELIVERED_INVENTORY_VERIFYING / DELIVERY_UNKNOWN_FROZEN / PARTIAL_DELIVERED_PAUSED を数える）、`GachaLedgerDb.java:2725-2740`（`listPendingDeliveries` は PENDING_DELIVERY / PARTIAL_DELIVERED_PAUSED のみ）、`GachaCompanionBridge.java:582-593`（CLAIM）。
- 内容: 残件が DELIVERY_UNKNOWN_FROZEN 等の「CLAIMでは進まない」状態だけの場合、`claimed=0 && remaining>0` で「インベントリの空きが足りません」と誤案内する（実際は運営確認待ち）。また `claimed>0` の場合は残件（凍結分）への言及がない。一方カウント側は設計§3.2 B-3 の5状態リストどおりであり、ずれているのは表示・案内部。
- 根拠: 設計メモ §3.2 B-3（対象状態の定義）、§3.3 の状態語彙。
- 修正案: 件数を受取可能分と確認中/凍結分に分けて数え、案内文を分岐する（例: 空き不足は claimable 分だけ、凍結のみなら「運営確認待ちの未受取があります」）。

### B-04 [P2] 設定検証（§3.5）のテスト不足
- 場所: `fugu-gacha/src/test/java/dev/fugu/gacha/B279S2LedgerBridgeRecoveryTest.java:747-797`、`FuguGachaPlugin.java:723-777`。
- 内容: `enchant-max-level < 1`（§3.5 で明示。実装は `GachaLevelBands.fromConfig` 経由で間接検証）、reroll FULL のオーバーフロー巨大値、非整数重み、`gokujo.win-chance-percent` の NaN が S2 テストにない。検証本体は S1 の生値チェック（基本的に堅牢）と組み合わさって機能しているが、`enchant-max-level` の取り込み経路はこのテスト群では証明されていない。
- 根拠: 設計メモ §3.5 の fail-closed 一覧全項目、および各境界テスト要求。
- 修正案: 上記ケースを `validateStartupConfig` のテストへ追加（少なくとも enchant-max-level=0 と reroll 巨大値2ケース）。

### B-05 [P3] `validateStartupConfig` 自体は型強制気味で、堅牢性は S1 側の生値チェックに依存する
- 場所: `FuguGachaPlugin.java:725,730-732,741,756-760`（`getDouble`/`getInt`/`getLong`）。
- 内容: 文字列値などは既定値へ強制され、この検証単体では素通りしうる。現状は S1 が生値チェック（重み・極上・無料確率）し構築時の catch でも disable されるため実害なし。ただし `enchant-max-level` だけは S1 も `getInt` 強制のため非数値は既定2048で素通りする（§3.5 の拒否条件は `<1` のみなので契約違反ではないが一貫性に欠ける）。
- 修正案: 任意。`enchant-max-level` も raw 値チェックに揃える。

### B-06 [P3] Phase2 再履行の配置が設計（stage3a後・stage3b前）と異なり、RecoveryReport に件数が入らない
- 場所: `FuguGachaPlugin.java:139-170`（recovery 本体 3a→3b→3c→3d）、`FuguGachaPlugin.java:235-247`（再履行は recovery 完了後）。
- 内容: 設計§3.3 は「stage3a の後、stage3b の前」に自動再履行段階を置くと定めるが、実装は recovery 全体完了後。影響は、再履行で FULFILLED になった attempt の companion ack 確定が次回起動の stage3b まで遅れる程度で、二重履行等の安全性には影響しない（S1 側 TX CAS で担保）。また設計の「自動再開結果を RecoveryReport に件数追加」は未実施（件数は GachaRecoveryService のログのみ）。
- 修正案: 任意。設計側を実装に合わせて追認するか、再履行を stage3b 前へ移し RecoveryReport へ反映する。

### B-07 [P3] 図鑑 ownedCount の集計意味が設計（景品名×エンチャント名）と微差
- 場所: `GachaLedgerDb.java:5488-5508`（`material_name × enchant_key` で distinct）、`GachaCompanionBridge.java:1125-1179`。
- 内容: Q1確定の「景品名×エンチャント名」に対し、素材名×正規キーで集計している（実務上は同等〜上位互換だが、同素材・同エンチャントで景品名だけ異なるものは1種に潰れる）。また極上帯行は `gokujo_hit=0` の「ハズレ」行も含め素材（PAPER/NETHER_STAR）×空エンチャントで最大2種と数えられる。表示専用のため P3。
- 修正案: 任意。GOKUJO 帯行は `gokujo_hit=1` のみ集計するよう分離する。

### B-08 [P3] `pendingCountFor` が台帳読取例外時にも旧YAMLへフォールバックする（設計は「未オープンのみ」）
- 場所: `GachaCompanionBridge.java:1018-1027`（例外を捕捉して YAML 件数へ）、`:1033-1040`。
- 内容: 台帳オープン中の SQL 失敗時に誤った小さい件数を表示しうる。設計 B-3 は「台帳未オープン時のみ旧フォールバック」。表示のみの影響でログは出る。
- 修正案: 任意。例外時は 0 表示＋ログに統一するか、設計側で追認する。

### B-09 [P3] 再履行コールバックが S1 の成否（boolean）を捨て、「accepted」件数が実成功と一致しない
- 場所: `GachaRecoveryService.java:55-57,370-386`、`FuguGachaPlugin.java:239-240`、`GachaPullService.java:4753`（戻り値 boolean）。
- 内容: `AttemptRefulfiller` は void で、例外なし＝受理と数える。S1 が正常に false（完了行あり・対象外）を返した場合も accepted に数え、ログの「accepted」が履行成功数を表さない。状態は凍結維持され安全側のため P3。
- 修正案: コールバックを boolean 返却にし、成功/対象外/失敗を分けて数える。

### B-10 [P3] テストの残存抜け: 移行の冪等・上限超え、ログインリスナーの優先度、FOUND 非COMMITTED のCore側実DB
- 場所: `B279S2LedgerBridgeRecoveryTest.java:49-159,815-832,390-441`、`CurrencyCoreChargeLookupTest.java`（全体）。
- 内容: (1) v1→v2 移行テストは行保持を2テーブルで確認するのみで、v2 DB の再起動（冪等性）・`schema_version > 2` の fail-closed・他17テーブルの既存行保持は未検証。(2) ログインリスナーは seam の委譲・例外握り潰しのみで、`LoginEpochRegistry` との同一 MONITOR 優先度＋登録順依存（FuguGachaPlugin.java:221-226、GachaLoginRecoveryListener.java:39-45）は未テスト。(3) FOUND 非 COMMITTED は Gacha 側のマッピング単体で検証されるが、REJECTED 等の実 operation を返す Core 側テストがない。
- 修正案: 任意。(1)(2) は安価に追加可能。(3) は Core 側に HELD/REJECTED operation の登録ケースを追加。

### B-11 [P3] `gokujo_prepare_attempts` に保持上限・掃除がなく、長期運用で肥大する
- 場所: `GachaLedgerDb.java:5612-5699`（upsert/get/list、削除は単件のみ）。
- 内容: 極上準備のたびに（当選・ハズレ双方）1行追加され、設計に保持方針がない。1行は小さいが無制限に積み上がる。A-7 の「TX失敗時も追跡可能」という目的上、履行完了分は不要になるはずだが掃除経路がない。
- 修正案: 任意。履行完了後の削除、または上限件数での prune（履歴と同型）を検討する。

### B-12 [P3] Core 照会の通貨候補に sink アカウント文字列が混ざる（実害はなし）
- 場所: `fugu-core-paper/src/main/java/dev/fugu/core/currency/CurrencyCore.java:306-333`（特に :324）。
- 内容: `currencyId` が空の場合の候補に `request.sinkAccountId()`（"system:sink"）が通貨IDとして加わる。hash 完全一致が必須のため誤判定は起きないが、意味的には不自然（fixture 通貨フォールバックとあわせ、ledger 側 currency_id が空の旧行救済としては機能する）。
- 修正案: 任意。候補から sink アカウントを外し、postings 由来と fixture のみに限定する。

## 総括
スキーマ移行・状態遷移の CAS・Core 照会の読み取り専用性・凍結フォールバック・A-5 の基本契約は設計どおりで堅牢である。一方で、照会タイムアウトの累積（B-01）が設計の「起動を止めない」保証を破るため、このままでは完了条件（P0=0/P1=0）を満たさない。B-01 の全体デッドライン化を必須とし、B-02/B-03/B-04 は同波での修正を推奨する。
