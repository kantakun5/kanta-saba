# 2026-12-19 B-230 独立パトロール Round 4（1/4: 保護・換金WAL・入場課金・復旧・通貨）

- 対象: コミット `442789f1`（最新 main 統合済み、R3 修正 `da324a93` を含む）
- 担当: `ember-patrol`（Read-Only・新規）
- 判定: **PASS (P0=0 / P1=0 / P2=9)**
- 参照: `docs/audits/2026-12-19-B-230-patrol-r3-protection.md`、`2026-12-19-B-230-unit-test-summary.md`（62 suites / 571 tests PASS）

## R3 指摘の解消確認（全件解消）

- **Savant P1（degraded 中の cancelRequested）**: 解消。`RaidEntryBillingService.java:1782` で `cancelRequested=true` を probe 永続化より前に設定し、回復時は `sweepDeferredRefunds`（`:879-894`）・起動時 sweep（`:2101`）で自動再駆動。テスト `RaidEntryBillingTest.java:1514`（degraded 中 refundRun→回復で正確に 1 回）・`:1656`（起動 sweep）。
- **Patrol1 P1（保留返却中の新規換金）**: 解消。`RaidArtifactExchangeService.java:261-278` で `INTENT / RETURN_PENDING / RETURN_HELD / OUTCOME_UNKNOWN(未除去確認)` を全面ブロック。テスト `RaidArtifactExchangeWalTest.java:1236`。
- **マーカー移動ガード**: 解消。チェスト等への shift/配置/swap/ホットバー差替（`RaidExtractedItemGuardListener.java:539-559`）、ドラッグ（`:621-636`）、Q/外クリック＋ドロップ（`:525-533`、`:371-376`）、hopper（`:657-670`）を遮断。
- **armor/cursor 走査**: 解消。`scanInventoryTotals`（`RaidArtifactExchangeService.java:1569-1607`）が armor・cursor・クラフト top・ender を走査。テスト `RaidArtifactExchangeWalTest.java:1281`。
- **legacy フォールバック**: 解消（安全側）。マーカー無し＋同種スタック存在時は配置も DONE もせず HELD＋通知（`:1161-1173`、テスト `:1327`）。
- **マーカー除去タイミング**: 全量配置 3 経路とも DONE 永続化後に除去（`:1197`、`:1254`、`:1680`）。

## 残存 P2（非阻害・記録）

1. 部分配置（溢れ）品のマーカー未除去（`RaidArtifactExchangeService.java:1683-1710`、`:1258-1268`）。次回ログイン sweep で除去。
2. `clearStaleReturnMarkers` の発見走査が storage/offhand/armor のみ（`:1908-1934`）。即時除去は cursor/ender 対応済み。
3. `readReturnMarker` の例外握り潰し（`:1542-1544`）、ガード側例外時 fail-open（`RaidExtractedItemGuardListener.java:102-104`）。
4. 走査外への移動窓（HELD ウィンドウ限定・バンドル内包/死亡ドロップ）。
5. legacy 曖昧 HELD と `resolveUnknownRemoval` の解決導線なし（資産保全優先）。
6. 換金リプレイ時 `STALE_CONTROL_EPOCH` 分類の課金照合との不整合。
7. `FileMailWal` の全件書換・破損時全停止・無制限蓄積（`RaidMailboxFallback.java:431`、`:600`）。
8. 入場料無効時の通貨ゲート迂回（`RaidRunService.java:667-670` が `charge-enabled=false` で `true`）。本番既定は true。
9. degraded 継続中の終了で cancel 意図が揮発（書込み不能時の回復不能と同根、文書化済み）。

`VERDICT: PASS (P0=0/P1=0/P2=9)`
