# B-279 監査対応記録（受付 `47fd3588…` 静的監査）

- 実施日: 2026-12-19
- 対象計画書: [B-279-GACHA-OVERHAUL.md](../batches/B-279-GACHA-OVERHAUL.md)
- 対象設計メモ: [2026-12-19-B-279-gacha-design.md](./2026-12-19-B-279-gacha-design.md)
- 監査受付 ID: `47fd358857763e7402e88d839b0c8b4040da6050d7b1be8830637975aee221ed`
- 提出 HEAD: `a3577666`（比較用 worktree `wt-b279-audit`。監査原本・下書きは Desktop 審査フォルダへ保全、OpenCode 側は未変更）
- 監査結果（Dot 静的保留記録）: **保留（P1 4 件＋照合保留）**

## 監査指摘（原文の要旨）

1. **P1**: 極上準備の書込失敗時続行が必須永続化と矛盾（計画77/96、設計107）。候補実装で停止する証拠か、対象経路無効化の証拠が必要。
2. **P1**: 未課金確定と再履行の証拠条件が不足（設計33/143/145/147/185–188）。完了行や課金行の不在だけでは確定しない。
3. **P1**: 破損セッション削除前の原本・権利保全が不足（計画78、設計105）。
4. **P1**: 古い応答・タイムアウト・画面保留の防護が不足（設計112/116）。
5. **照合保留**: 実装担当の CLOSED、実機回帰・統合申告は統合後の実機未確認（計画3/209–219、設計232）。
6. **必須受入ゲート**: 既存ゲーム数値・権利・C2S 契約不変、天井「50連」の閾値と確定回の区別、履歴・図鑑は参照表示で権利判断は権威台帳、既設移行・復旧・4 組互換（旧接続応答・順序逆転・取消・非既定価格）・永続化失敗・課金不在と未提供証拠、検証記録の単独版／統合版分離、Core 照会の currencyId 必須。

## Fix-5 対応方針（2026-12-19 着手）

- `GachaPullService` / `GachaLedgerDb`: 極上準備の保存＋読戻し必須化、履行 TX 内検証、復旧時の準備行再利用（欠落は凍結）。破損セッション削除経路の撤去（原本・関連台帳の非破壊維持）。消費の既存業務行ガード。
- `GachaRecoveryService`: `NOT_FOUND` を未課金確定にせず `CHARGE_UNKNOWN_FROZEN` へフォールバック。`CHARGE_CONFIRMED_UNFULFILLED_FROZEN` のみを対象に、chargeOpId/COMMITTED/許可 action_kind/業務完了なしを条件に単一 TX 原子履行経路だけ再履行。
- `GachaWireCodec` / `GachaCompanionBridge` / `GachaSnapshot` / `GachaProtocolCodec`: S2C 末尾任意キー `selectionEchoRequestId` を追加（C2S 契約不変）。
- `FuguGachaScreen` / `GachaNetworking`: 選択エコーの因果一致（requestId・rarity・epoch・screenGen）とタイムアウト時の直前確定選択への復帰、pending open のスナップショット識別・破棄、サーバー有効価格の表示と不明時保留。
- `CurrencyService` / `CurrencyCore`: `ChargeLookupRequest.currencyId` 必須化・明示通貨単一照合。
- 単体テスト追加（P1 各項目・天井境界・4 組互換・非既定価格）後、独立パトロール 4 体・実機/実クライアント再検証を実施し、計画書・設計メモ・検証記録を更新して監査へ再提出する。

## 進捗（2026-12-19 19:45 JST 時点）

- [x] 監査結果の保全・内容確認
- [x] Fix-5 対応計画を計画書 §9・設計メモ §7 へ追記
- [x] 実装（ember-max 5 並列＋パトロール P2/P3 小修正）
- [x] 単体テスト再実行: **394 suites / 2,637 tests / failures 0 / errors 0 / skipped 1（既知）**（[fix5-unit-tests-summary.txt](./2026-12-19-B-279-fix5-unit-tests-summary.txt)）
- [x] 独立パトロール 4 体（Ember×3＋Savant×1）: **全員 PASS（P0=0 / P1=0）**
- [x] 実機・実クライアント再検証（Fix-5 版 FuguCore.jar `2e5805fe…` / deploymentId `9c4a0b98…`、slot-2）
  - `stage-prod` 成功（[fix5-stage-prod-slot2-log.txt](./2026-12-19-B-279-evidence/fix5-stage-prod-slot2-log.txt)）
  - `b248-gacha-ticket-pity` **2 回連続 PASS**（15/15、`fuguVia=0`）／`b175-gacha-reborn-core` **2 回連続 PASS**（7/7、`fuguVia=0`）
  - `auction-gacha-ui -RequireCompanion` **2 回連続 PASS**（各 15 枚、`fuguErrors=0`、Companion ゲート検証、SHA 一致復元）
  - 独立 Visual QA（9 枚、`gemini-4-neon-high`）: **PASS（P0=0 / P1=0 / P2=0 / P3=0）**
  - 証跡: [fix5/](./2026-12-19-B-279-evidence/fix5/)
- [x] main 取り込み後の統合検証（main `a6d7721d` マージ後）
  - 単体: **405 suites / 2,773 tests / failures 0 / errors 0 / skipped 1（既知）**（[fix5-unit-tests-merged-summary.txt](./2026-12-19-B-279-fix5-unit-tests-merged-summary.txt)）
  - 統合版 FuguCore.jar `b0d4b293…` / deploymentId `dc7dd225…` を slot-2 へ `stage-prod` 成功（[fix5-merged-stage-prod-slot2-log.txt](./2026-12-19-B-279-evidence/fix5-merged-stage-prod-slot2-log.txt)）
  - `b248` **2 回連続 PASS**（15/15）／`b175` **2 回連続 PASS**（7/7）／`fuguVia=0`（[fix5-merged/live](./2026-12-19-B-279-evidence/fix5-merged/live/)）
  - 統合版実クライアントは他レーンの `gui-client` 占有（20:51 JST まで）により未再実行。Fix-5 ブランチ版の 2 回連続を証跡とし、統合版は未実施と明記。
- [x] 検証記録更新・監査再提出用ドキュメント整備
- [x] main 取り込み後の統合検証 — main `a6d7721d` マージ後 **405 suites / 2,773 tests PASS**、統合版 FuguCore.jar `b0d4b293…` / deploymentId `dc7dd225…` で `b248`/`b175` 各 2 回連続 PASS。統合版実クライアントは他レーンの `gui-client` 占有のため未再実行（Fix-5 ブランチ版 2 回連続を証跡、未実施と明記）。
- [x] main 統合（merge `fe6ff328`、main 側 docs コミットで STATUS/NEXT-CONTEXT 更新）
- [ ] 監査再提出（最終版をキューへ提出し、結果を検証記録 §11 に追記）

## 補足（環境要因）
- Fix-5 初回の b248（19:00 頃）は新 deploymentId に対する旧 claim-proof 台帳の deployment id mismatch で FAIL。旧 anchor/db/外部 ledger を `b279-fix5-claim-proof-backup-slot-2` へ退避して再初期化した後、上記 2 回連続 PASS を取得した（コード変更とは無関係、失敗証跡 [fix5/live/b248-run1-initial-deploy-mismatch.json](./2026-12-19-B-279-evidence/fix5/live/b248-run1-initial-deploy-mismatch.json)）。
- 未検証事項（D-5 実機再起動自動再開、A-7 実機 TX 失敗、B-1/B-2/B-4/B-5/B-6 の実操作カット等）は [検証記録 §7](./2026-12-19-B-279-verification.md) のとおり「未検証」を維持。
