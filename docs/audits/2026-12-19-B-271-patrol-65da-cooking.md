# B-271 独立パトロール（受付65da006d対応・Cooking）

- 日時: 2026-12-20
- 対象: `CookingOperationJournal.java` / `FeastDisplayManager.java` / `AiRecipeService.java` / `CookingEconomy.java` / `CookingCompanionBridge.java` とテスト
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-65da-final-2.log` / `bundle-65da-final-2.txt`（2,468 tests、Cooking 424）

## 判定: P0=0 / P1=0

## 確認済み

- marker確実ABSENT時はOP_INITあり/旧pre-markerとも内容不採用・marker再作成/backfillなしでdegrade（`marker-missing-current`/`marker-missing-legacy`）。真正初回の`initializeDurably`のみjournal+INIT+marker作成。adoptPristineも同様。
- Feastスナップショットは新規`CREATE_NEW`＋NOFOLLOW保持チャネルを内容書込み前にstrict owner-only権限検証（POSIX/ACL併存時は両方実測）後書き込み・force・読戻し。再利用は読取り前にstrict再締め直し＋identity検証。権限不能はfalseでDB/handoff変更なし。
- AIは`.exceptionally`でpending_refundを書かずpendingAiCharge＋UNKNOWN保持。`CONFIRM_FAILED`はGENERATE/charge双方UNKNOWN化。返金はGENERATE `DENIED/AI_FAILED`証明時のみ、未知系pending_refundは再送しない。正常AI_FAILED返金・REFUND_FAILEDリトライ回帰維持。
- Companion同期例外UNKNOWN化、配送キューDB失敗はDurabilityJournalフォールバック＋operationIdログ、正常pending_deliveries回帰維持。

## 追加修正・再確認

- P2追加修正: POSIX/ACL併存時の両方検証、NOFOLLOW/保持チャネル書込み、再利用時先締め直し、GENERATE CONFIRM_FAILED UNKNOWN化、Bridge故障注入回帰テスト。
- 追加修正後の同レーン再確認: **P0=0 / P1=0**。
- 残置: Feast書込み途中例外時の部分ファイル残留、headless実ItemStack制約等はP3残置。
