# B-271 独立パトロール（受付e1916442対応・料理AI非2xx）

- 日時: 2026-12-20
- 対象: `CookingAiClient.java`、`AiRecipeService.java`、`CookingAiAndServiceTest.java`
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-e191-final-1.txt`（2,511 tests、cooking 435）

## 判定: P0=0 / P1=0 / P2=0

## 確認済み

- `CookingAiClient.generateRecipeTypedAsync`: 非2xx全域（4xx/5xx）がUNKNOWN（4xx=`HTTP_REJECTED_UNKNOWN`、その他=`HTTP_ERROR_UNKNOWN`）。NOT_GENERATEDはローカル送信前条件（null要求・AI無効・材料なし・並行上限・APIキー未構成）のみに限定。
- `AiRecipeService`: UNKNOWNはGENERATE/charge UNKNOWN＋pendingAiCharge保持、pendingRefund・返金API呼出なし、fallbackのみ、reconcile自動返金なし。返金はNOT_GENERATED→GENERATE DENIED/AI_FAILED＋権威再検証時のみ。
- 正常生成・例外/timeout/null/解析不能UNKNOWN・CONFIRM_FAILED・USAGE_FAILED・pending charge・返金回帰を維持。
- テストは400/401/429/500の実経路で残高据置・返金0・pendingAiCharge保持・UNKNOWN・pendingRefund0・reconcile0を固定し、NOT_GENERATEDの返金経路も別途維持。
