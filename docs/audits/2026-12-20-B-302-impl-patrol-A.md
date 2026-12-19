# B-302 実装パトロール A（L0 Core）— 結果

- 実施: 2026-12-20 / Muse Ember 1.1 (max) 独立パトロール（Read-Only）
- 対象: コミット `2b1c9b18`（L0 Core API/guard/session/guarded reward）
- 判定: **GO 不可** — P0=0 / P1=1 / P2=4 / P3=4

## P1
- **P1-1 Companion 互換判定が固定 true（契約違反）**: `HubChannelHandler.recordCompanionHello` が `compatible=true` 固定。clientVersion 欠落・不一致でも `verifyCurrent` が true になり guard の Companion 要件が「HELLO 送信」まで後退。`HubChannelHandlerSessionTest` もそれを固定化。修正: 期待 clientVersion 集合（定数）と照合し、欠落/不一致は `compatible=false` 記録、互換不一致 HELLO テスト追加。

## P2
- **P2-1 guarded replay が entitlement 件数未検証**: `OperationCoordinator` の replay が LEFT JOIN 先頭 1 行のみ確認。0 件/2 件以上でも OK+replay を返す。`lookupRewardByKey` と非対称。修正: replay 時も listByOperationId でちょうど 1 件＋player 一致を確認、違反は IDEMPOTENCY_CONFLICT。
- **P2-2 guarded 新規発行が冪等キー形式未検証**: `embeddedRewardOwner(key)==playerId`・stage 1..10 を TX 内で検証。違反は新規発行拒否。
- **P2-3 lookup の破損 status 例外伝播**: `EntitlementCore` で parseExact 等の RuntimeException がそのまま伝播。`LOOKUP_UNAVAILABLE(INTERNAL)` へ倒す。破損テスト。
- **P2-4 PRE_GRANT 拒否でバッチ全体が停止**: PRE_RESERVE は skip 相当、PRE_GRANT は StepDetail.stop で後続一般郵便まで止まる。cancel 成功時は skip 相当に揃える。

## P3
- owner 不一致時に entitlementStatus を返す（情報漏洩）→ null に。
- payload hash 検証の全通貨列挙（operations に通貨列なし）制約の javadoc 注記。
- 登録前 HELLO の fallback 実体と quit 時解決先の懸念。
- テスト不足: PRE_GRANT guard 例外/null 応答、guarded replay 重複/0 件、破損 status、後続一般郵便、Error 捕捉。

## 確認済み
lookupRewardByKey 4者一致/type/1件/status区分、lookupDelivery axis-1/axis-2 共通化と既存 inspect 不変、Guard 挿入位置と拒否時権利保持、一般郵便不変、CompanionSession 世代/失効/スレッド安全、executeRewardGuarded の TX 内復元台帳照合、既定 OFF。
