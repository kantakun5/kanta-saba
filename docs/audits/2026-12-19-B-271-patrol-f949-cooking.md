# B-271 独立パトロール（受付f9492460対応・料理ジャーナル/料理AI）

- 日時: 2026-12-20
- 対象: `CookingOperationJournal.java` / `CookingOperationJournalTest.java`、`CookingAiClient.java` / `AiRecipeService.java` / `CookingAiAndServiceTest.java`
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-f949-final-1.txt`（2,496 tests、cooking 434）

## 判定: P0=0 / P1=0

## 確認済み

### 料理ジャーナル（既設採用と作成の分離）
- `createMarkerLocked()`（CREATE_NEW）は真正初回の`initializeDurably()`がjournalを作成した経路のみ。既設header/INIT-only採用は`verifyMarkerLocked()`検証専用でCREATE_NEWを持たない。
- 既設採用中のmarker欠落は`marker-missing-current`/`marker-missing-legacy`、UNKNOWN/検証失敗は`marker-init-failed`でdegradeし、内容不採用・原本不変・同一ハンドル保全コピー・marker未作成をテストで固定。
- 初回P2（UNKNOWN/検証失敗時の保全コピーなし）を`preserve=true`へ修正し、回帰テスト追加。再確認 **P0=0 / P1=0 / P2=0**。

### 料理AI（結果不明の保持）
- `GenerationResult`（GENERATED/NOT_GENERATED/UNKNOWN）と`generateRecipeTypedAsync`を追加。送信前条件・非2xx明示応答のみNOT_GENERATED、送信後例外・中断・timeout・transport例外/null・2xx解析不能・future例外/null/欠落/キャンセルはUNKNOWN。
- `AiRecipeService`は有料チェーンでfuture例外/null/cancel/UNKNOWNを`persistPendingAiCharge`＋GENERATE/charge UNKNOWN保持とし、pendingRefund・返金投稿なし、fallback返却のみ。明示的未生成のみAI_FAILEDとして返金。
- 既存の正常生成・無料フォールバック・CONFIRM_FAILED・USAGE_FAILED・AI_FAILED返金・reconcileガードの回帰を確認。P2なし。
