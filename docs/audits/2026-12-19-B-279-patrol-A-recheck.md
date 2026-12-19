# B-279 再パトロール Patrol-A（S1 サーバー本体 Fix-1 修正確認）レポート

- 対象: `feat/b279-gacha-overhaul` 未コミット差分のうち Fix-1（前回 Patrol-A 指摘 A-01〜A-04・A-08・A-09 への修正＋ `B279S1FixTest`）と、Fix-2 側 `GachaLedgerDb.demoteConfirmedPendingFulfillToFrozen` との呼出契約
- 前回レポート: `docs/audits/2026-12-19-B-279-patrol-A-server.md`（PASS、P2=6 / P3=6）
- 契約正本: `docs/audits/2026-12-19-B-279-gacha-design.md`（§3.1 A-5、§3.3 D-4/D-5、§3.5）
- 実施方法: Read-Only 静的巡回（修正差分＋関連テストの読解のみ）。ビルド・テスト実行は規約により未実施

## 判定

**PASS**（P0=0 / P1=0）

| 深刻度 | 件数 |
|---|---|
| P0（データ損失・経済破綻・クラッシュ等） | 0 |
| P1（契約違反・明確なバグ・セキュリティ穴） | 0 |
| P2（軽微な不整合・多層防御不足・テスト不足） | 1 |
| P3（改善提案・残存軽微事項） | 5 |

前回 P2 の A-01〜A-04、および A-08・A-09 はコード上で解消を確認した。Fix-1 による新たな P0/P1 級の退行・契約違反は確認されなかった。残存はテスト不足 1 件（P2）と軽微な残存・改善 5 件（P3）。

---

## 前回指摘の解消確認

### A-01（再履行失敗時の凍結未復元）→ 解消

- `GachaPullService.java:4843-4848`: switch の各分岐が直接 `return` せず `result` へ集約され、`:4912-4916` の catch も `result=false` として合流する。
- `GachaPullService.java:4917-4937`: `!result && unfulfilledFrozen` のときだけ `ledgerDb.demoteConfirmedPendingFulfillToFrozen(attemptId)` を呼び、戻り値 `false` と例外の双方を警告ログで処理する。成功時は demote しない。
- Fix-2 側契約（`GachaLedgerDb.java:5943-5988`）: `dbLock` 内 1TX で「状態が `CHARGE_CONFIRMED_PENDING_FULFILL` かつ完了行なし」のときだけ CAS で凍結へ戻すため、履行が実際に着地した行を巻き戻さない。`SQLException` は `IllegalStateException`（`RuntimeException`）として投げられ、呼出側 catch（`:4930-4936`）と整合する。S2 テスト `B279S2LedgerBridgeRecoveryTest.java:811-847` が状態ガード・完了行ガード・冪等な再呼出なし・blank 引数を検証している。
- 元から `PENDING_FULFILL` の行（昇格していない行）は demote 対象外で状態を維持する設計であり、次回起動時 stage3a の再凍結に委ねられる点もコメント（`:4918-4921`）どおりで、設計 §3.3 D-5「失敗時は従来の凍結状態を維持」と齟齬なし。

### A-02（ログイン復旧のセッション/破損ガードなし）→ 解消

- 単発 `:5161-5169`、一括 `:5215-5223`、極上 `:5267-5275` の 3 経路とも冒頭で `sessions.get(playerId) != null || sessions.isCorruptSession(playerId)` を確認し、昇格（`:5173` / `:5227` / `:5276` の `promoteConsumptionForRecovery`）より前に `false` で返すため、凍結行が既存セッションを上書きしない。
- 履行 TX 失敗時の再凍結は従来どおり維持（`:5191-5194` / `:5245-5248` / `:5293-5296` → `refreezeConsumptionAfterRecoveryFailure` `:5136-5145`、元状態が凍結のときのみ）。`fulfillConsumption`（`:760-767`）は TX 例外を捕捉して `false` を返すため、通常の TX 失敗では再凍結が通る。
- 券未消費確定（`NOT_CONSUMED`）の分岐（`:5075-5084`）はガード対象外で正しい（履行・セッション書込みを伴わないため）。
- 残存する例外経路は AR-02。

### A-03（`put`/`take` が破損マーカーを自動消去）→ 解消

- `GachaSessionStore.java:210-241`（`put`）: upsert 後にマーカーを消去せず、理由コメント付き（`:233-235`）。
- `GachaSessionStore.java:333-352`（`take`）: マーカーを消去せず、呼出側が `refreshCorruptSessions()` / `clearCorruptSession()` で明示解除すべき旨を Javadoc に明記。現行の管理コマンド経路は台帳削除後に `refreshCorruptSessions()` を呼ぶ形と整合する（S2 側 `GachaCommand.java:1014`）。
- マーカー解除は `refreshCorruptSessions()`（`:143-149`）→ `reloadFromLedger()`（`:151-170`）の再読、または `clearCorruptSession()`（`:194-198`）のみ。設計 §3.1 A-5「削除は証跡付き管理コマンドのみ」と一致。
- テスト `B279S1FixTest.java:192-223` が実 SQLite 台帳で「破損行 → `put` 後もマーカー残存 → `take` 後も残存 → refresh で解除」を検証しており、仕様どおり。
- 残存する多層防御上の弱点は AR-03。

### A-04（label フォールバックで他 namespace 解決が残存）→ 解消

- 共通規則 `GachaSessionStore.java:574-584`（`resolveEnchantByKeyOrLabel`）: 正規キーを先に解決し、非 blank キーが未解決なら `null` を返して label を参照しない。label を参照するのはキー blank/null/空白のときのみ。
- 3 呼出箇所すべて同規則へ統一: `defaultRebuildPrize`（`GachaSessionStore.java:538-540`）、`resolveSessionEnchant`（`GachaPullService.java:4474-4477`）、`enchantComponent`（`GachaPullService.java:5394-5405`、表示は従来どおりフォールバック文言へ落とす）。
- 解決子自体も完全一致のみ（`GachaSessionStore.java:590-597`、`GachaPullService.java:4515-4522`、`GachaPrizePool.normalizeEnchantKey` `:213-235`。bare は `minecraft:` のみ互換）。末尾一致ループの残存なし。
- `resolveSessionEnchant` の ItemMeta 優先（`:4467-4473`）は実在するスタック上のエンチャントを読む経路であり、label の再解釈ではないため契約違反には当たらないと判断した。
- テスト `B279S1FixTest.java:52-86` が「非 blank 未解決キーは label（bare/`minecraft:` どちらの表記でも）で解決しない」「blank キーは label へフォールバック」「解決可能なキーが label に勝つ」を検証している。

### A-08（重み合計オーバーフロー）→ 解消

- `GachaLevelBands.java:24-38`: 両重み正に加え、`(long) mainWeight + upsideWeight > Integer.MAX_VALUE` を起動時（コンストラクタ）に拒否。`rollUpsideBucket()`（`:177-181`）の `nextInt(total)` が負数・例外になる経路を遮断。合計ちょうど `Integer.MAX_VALUE` は受理され `nextInt` の bound として有効。
- `weightFromConfig`（`:56-71`）で非数値・非有限・非整数・int 範囲外を設定読込み時に拒否し、コンストラクタへ渡す前に切り捨てを防ぐ。
- テスト `B279S1FixTest.java:33-48` が両側溢れと境界（`MAX-1 + 1`）を検証。設計 §3.5 の fail-closed 一覧への追加として齟齬なし。

### A-09（`defaultRebuildPrize` の null/小文字素材名で例外漏れ）→ 解消

- 共通部品 `GachaSessionStore.java:555-565`（`resolveMaterialName`）: null は早期 `null` 返却、trim＋`Locale.ROOT` 大文字化後に `Material.valueOf`、未知名は `IllegalArgumentException` を捕捉、air 系は `GachaFishingOdds.isAir` で `null`。例外は外へ漏れない。
- `defaultRebuildPrize`（`:530-547`）は session null / material null / enchant null をすべて `null`（再構築不能→A-5 凍結側）へ落とし、`reloadFromLedger` 全体の停止要因を除去。`GachaPullService.resolveSessionMaterial`（`:4390-4395`）は同部品へ委譲し、再抽選と再構築で解決規則が一致する。
- 大文字化の許容性: セッションの `materialName` は `Material.name()`（大文字正規形、`GachaPrizePool.java:156`）で生成されるため、大文字化は正規形では恒等であり、影響は小文字表記の旧行を同一 enum 定数へ解決する方向のみ。別素材への誤解決は起こらない（enum 定数名は大小無視で一意）。設計の「完全一致」契約（D-3/D-4 は引き直し禁止と namespace 混同の禁止が趣旨）とは齟齬なしと判断する。
- テスト `B279S1FixTest.java:90-112` が null/blank/未知/air 3 種/小文字/前後空白と委譲の一致を検証。

### A-05/A-06（テスト不足）→ 部分解消（残存は AR-01/AR-06）

- 追加された純関数テストは仕様を正しく検証している: EC397 境界（`B279S1FixTest.java:116-145`、0/100/NaN/±Infinity/範囲外/文字列）、B-11 ラベル規則（`:149-156`、純関数 `pityLabelSuffix` `GachaPullService.java:3371-3373`）、probe の既定値・setter・null リセット（`:165-188`、getter は `GachaTicketListener.java:48-50` / `SlotMachineListener.java:50-52`）。
- 一方で A-01/A-02 の S1 実装、A-1 イベント挙動、`rerollSession` の例外化は依然として直接テストがない（AR-01/AR-06）。

---

## 指摘一覧

### AR-01（P2）A-01/A-02 の S1 側統合テストがない

- 場所: `GachaPullService.java:4917-4937`（demote 呼出）、`:5161` / `:5215` / `:5267`（ログインガード3経路）、テスト側は `B279S1FixTest.java` 全体に対象テストなし
- 内容: Fix-1 の中核である「昇格後の失敗で凍結へ戻す」呼出しと「ログイン履行3経路のセッション/破損ガード」について、S1 実装を駆動するテストがない。台帳プリミティブ（Fix-2 の `demoteConfirmedPendingFulfillToFrozen`）は `B279S2LedgerBridgeRecoveryTest.java:811-847` で検証済みだが、呼出側が失敗時に実際に demote すること、ガードが昇格前に止まることは静的読解のみに依拠する。
- 根拠: `fugu-gacha/src/test` 内に `refulfillPaymentAttemptFromRecovery` / `recoverTicketConsumptionOnJoin` / `fulfillRecovered*` を呼ぶテストが存在しないことを確認した。前回 A-06 が「D-5 S1 入口は対象外」と指摘した範囲がそのまま残っている。
- 修正案: 実 SQLite 台帳＋実 `GachaSessionStore` を使う統合テストで、(1) 凍結行の再履行失敗時に状態が凍結へ戻ること、(2) セッション持ち/破損プレイヤーでは3経路とも履行 TX 前に止まり行が凍結のままであることを検証する。ログイン復旧は `.dat` フィクスチャが必要なため重ければ、ガード判定を package-private な純関数へ切り出して単体検証し、残りをライブ検証で代替する旨を検証記録に明記する。

### AR-02（P3）ログイン復旧で昇格後に例外が出た場合、即時再凍結されない

- 場所: `GachaPullService.java:5176-5194`（単発）、`:5230-5248`（一括）、`:5279-5296`（極上）
- 内容: `promoteConsumptionForRecovery`（凍結→RESERVED 昇格）後に `prepareSession` / `rollBatchPrizes` / `prepareGokujo` が例外を投げると、再凍結は `fulfillConsumption` が `false` を返したときしか通らないため、行は RESERVED のまま残る。呼出側の行単位 catch（`:5021-5027`）で握り潰され、次回ログインでの再試行か次回起動時 recovery の凍結に委ねられる。
- 根拠・影響範囲: 履行 TX 自体の失敗は `fulfillConsumption`（`:760-767`）が `false` へ変換するため通常経路は再凍結される。RESERVED のままでも未解決消費として新規抽選はブロックされ、次回ログインの対象クエリ（`:4981-4983`、RESERVED を含む）で再試行できるため、データ損失・二重履行にはつながらない。よって P3 とした。
- 修正案: 昇格後の処理を try/catch で囲み、例外時も `refreezeConsumptionAfterRecoveryFailure(row)` を通してから `false` を返す（または再throw）。

### AR-03（P3）`put()` 自体は破損プレイヤーの行上書きを拒否しない

- 場所: `GachaSessionStore.java:210-241`（`put`）、呼出しは `GachaPullService.java:4579`（`beginSession`、起点は無料スピン付与スケジューラ `:4563`、その lambda のガードは `:4547` の `playerGate.isBusy` のみ）
- 内容: A-03 修正によりマーカーは消去されなくなったが、`put()` は破損マーカーが付いたプレイヤーに対しても台帳行を upsert で上書きする。将来 `put()` の呼出しが無ガードで増えると、破損行の証跡が台帳上書きで失われ、次回の `refreshCorruptSessions()` で「正常行」としてマーカーまで解除され得る（証跡なしの回復）。
- 根拠・影響範囲: 現行の唯一の本番呼出し（`beginSession`）は確定済みセッション後の無料スピン付与であり、破損プレイヤー（ライブセッションなし）からは通常到達しない。マーカー残存中は `sessionBlockNotice`（`:1453-1457`、破損優先）で新規抽選が止まり、`resume` もライブセッション優先（`:3804-3812`）で破綻しない。到達可能性が低いため P3（多層防御の改善）とし、A-03 のコード指摘自体は解消と判定する。
- 修正案: `put()` 冒頭で `isCorruptSession` を確認して例外/警告で拒否するか、`beginSession` 側で `sessionBlockNotice` 相当を確認する。

### AR-04（P3）A-07 の `[天井]` 表示の経路間不一致が残存

- 場所: `GachaPullService.java:3371-3373`（notice 用 `pityLabelSuffix`、無料子を除外）に対し、まとめ表示 `:3432` / `:3465` は無料子の `pity` にも `[天井]` を付ける
- 内容: 無料スピン子が天井強制で当たった場合、notice にはラベルが付かずまとめ表示には付く（前回 A-07 と同一の残存）。Fix-1 は notice 側の規則を純関数化してテストしたが、表示経路間の統一はされていない。
- 修正案: 「無料子の実発動にも付ける／開封分のみ付ける」のどちらかへ設計メモで統一し、両経路を揃える。実害は表示のみのため P3。

### AR-05（P3）極上重み合計溢れの起動時拒否は例外種別・文言のみ粗い

- 場所: `GokujoPrizePool.java:46`（`Math.addExact`）
- 内容: レベル帯（A-08）は分かりやすい `IllegalArgumentException` で拒否されるのに対し、極上側は `ArithmeticException: integer overflow` がそのまま起動時失敗となる。fail-closed としては既に成立しており（前回レポートでも実害小と評価）、文言・統一性のみの改善事項。
- 修正案: 合計検証を `IllegalArgumentException` へ寄せる（任意）。

### AR-06（P3）A-1 イベント挙動・`rerollSession` 例外化・bare キーケースの直接テストが残る

- 場所: `B279S1FixTest.java:165-188`（probe の既定値/setter のみ）、`GachaPullService.java:4422-4449`（`rerollSession` の `IllegalStateException`）、`B279S1FixTest.java:52-86`（bare キー `sharpness` が `minecraft:sharpness` として解決される互換ケース未検証。stub resolver は完全文字列一致のみのため label 経由の bare 表記も未検証）
- 内容: 「着席中の券右クリックで券不変」「ガチャ中のスロット操作で課金なし」等のイベントレベル検証（設計 §3.1 A-1 が単体テストを明記）と、保持リール解決不能時の再抽選失敗の直接テストが依然ない。テストファイル冒頭（`:24-25`）もイベントレベルはライブ検証要と開示している。
- 根拠・影響範囲: リスナー実装自体は前回パトロールで設計どおりと静的に確認済みで、Fix-1 は probe 注入の観測可能性を追加するに留まる。本番コードへの退行は確認されなかったため P3 とする。
- 修正案: MockBukkit 等の導入が重ければ、probe 注入済みリスナーのイベント処理部を薄い純関数へ分離して検証するか、未検証範囲を検証記録に明記してライブテスト側で「スロット利用中の券クリック」「開封中のスロット操作」を代替確認する。bare キー互換は stub resolver 側に bare→`minecraft:` 変換を模したケースを追加するのが低コスト。

---

## 新規退行・契約違反の確認（問題なしと判断した事項）

- **再履行の状態遷移（A-01）**: demote は `!result && unfulfilledFrozen` のときだけ、かつ台帳側 CAS＋完了行確認付きのため、成功行の巻き戻し・完了行のある行の凍結化は起きない。例外経路も `result=false` へ合流して demote が通る。
- **破損マーカーの解除タイミング（A-03）**: `put`/`take` では解除されず、解除は台帳再読（`refreshCorruptSessions`）または明示の `clearCorruptSession` のみ。管理コマンドの削除→refresh 経路とも整合し、通常プレイの経路でマーカーが静かに消えることはない。
- **enchant 解決の互換（A-04）**: 非 blank キー（bare 含む）は従来どおり `minecraft:` 完全一致で互換解決され、blank キーの旧行のみ label へフォールバックする。`custom:` 等の非 blank 未登録キーが `minecraft:` へ化ける経路は `defaultRebuildPrize` / 再抽選 / 表示の全経路で遮断された。
- **素材解決の大文字化（A-09）**: 上記のとおり恒等変換の範囲であり、旧行（大文字正規形）の解決結果は不変。未知名・air は `null` のまま失敗側へ倒れるため、引き直しへの退行はない。
- **設計メモとの齟齬**: §3.1 A-5（破損行は証跡付き管理コマンドのみ削除）、§3.3 D-4（正規キーの完全一致のみ・解決不能は失敗）、D-5（失敗時は凍結維持）、§3.5（設定検証で起動時 fail-closed）の各契約と Fix-1 後のコードは整合する。A-08 の溢れ拒否は §3.5 一覧への追加相当であり、既定値・確率・価格等の数値不変（D-6）にも影響しない。
- **リスナー（A-1）**: Fix-1 の変更は probe getter の追加のみで、イベント処理の挙動変更はない。前回確認済みの配線（S2 の probe 注入、既定 fail-open は前回 A-10 として記録済み）は不変。

## 対象外・留意

- `GachaLedgerDb` の内部実装、`GachaRecoveryService` / Bridge / コマンド / 配線（S2）、Core 照会 API（CORE）、Companion 画面（C1）は本再パトロールの範囲外。Fix-2 側は `demoteConfirmedPendingFulfillToFrozen` のシグネチャと呼出契約（状態ガード・完了行ガード・例外変換）のみを確認した。
- 前回 P3 のうち A-10（probe 未配線時の fail-open）、A-11（`reloadFromLedger` のクリア後例外）、A-12（PDC キーの namespace 省略）は Fix-1 の対象外であり、本再パトロールでは再評価していない（A-11 については A-09 修正で `defaultRebuildPrize` 起源の例外要因が除去された点のみ確認）。
- 本レポートは静的巡回の結果であり、ビルド・単体テスト・ライブテストの実行結果を根拠としていない（規約により実行禁止）。テスト実行証跡は別途検証記録で確認すること。
