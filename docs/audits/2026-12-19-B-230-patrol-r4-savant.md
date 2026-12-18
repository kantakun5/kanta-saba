# 2026-12-19 B-230 独立パトロール Round 4（4/4: Savant 1.4-max 最終）

- 対象: コミット `442789f1`（最新 main 統合済み・R3 修正 `da324a93` を祖先に含む）
- 担当: 独立異種モデル `opencode-go/subq-savant-1.4-free#max`（Read-Only・新規）
- 判定: **PASS (P0=0 / P1=0 / P2=5)**
- 参照: `docs/audits/2026-12-19-B-230-patrol-r3-savant.md`、`2026-12-19-B-230-unit-test-summary.md`（62 suites / 571 tests PASS）

## 確認結果

- **スコープ**: `git diff --name-only main..HEAD`（77 ファイル）は `fugu-raid` 本体/テスト・`b149-raid-reborn.mjs`・docs のみ。本番パス・`pins.json`・他モジュール・`STATUS.md`/`NEXT-CONTEXT.md`・秘密への接触なし。
- **R3 P1 全件解消**:
  1. L2 degraded 返金: `enqueueRefundLocked` の cancelRequested 先行設定＋回復時 sweep 再駆動。回帰テスト `refundRunWhileAlreadyDegradedIsSweptOnRecoveryWithoutManualRetry`。
  2. L3 保留返却: 新規換金ブロック（`RETURN_PENDING/RETURN_HELD`）、マーカー品の移動/ドロップガード、armor/cursor/クラフト枠走査、DONE 後マーカー除去＋ログイン sweep。テスト 4 本。
  3. L6 shutdown 同期再試行: `syncRetryTimeoutSettlement` の初回失敗・既 FINISHING 分岐、未精算時は `clearWave3`/`finishToIdle` をスキップ。テスト 2 本。
  4. L6 再試行中 quit/死亡: `isUnsettledTimeoutParticipant` で捕捉・SETTLING 維持、`quitLootKey` 安定。テスト 2 本（一度だけ配達・死亡戦績 0）。
- **§3.1〜§3.4 の対応**: G7-M40-01〜12 すべてにコード対応・テスト参照あり。`@Test` 実数 571・ファイル数 62 がログと整合。main 統合後も `fugu-raid` 本体差分なし。
- **b149**: `raid_start` は LODESTONE「レイド開始」、`HOME_SLOTS[6]=32`。全スロット探索のシナリオと整合。

## 残存 P2（非阻害・記録）

1. `readReturnMarker` が meta 例外を null 握り潰し（`RaidArtifactExchangeService.java:1531-1545`）。
2. `clearStaleReturnMarkers` の走査が storage/offhand/armor のみ、`clearReturnMarker` は開いているクラフト枠上を対象外（`:1884-1935`、`:1768-1878`）。
3. 再試行中の死亡が帰還地点を consume（`:2065`）→再試行で既定スポーンへ帰還。
4. `pendingBossTomesByPlayer.remove(uuid)` が `markApplied` より前、MVP 記録が `alreadyApplied` でも実行（`:3287`、`:3300`、`:3310`）。
5. `captureQuitPopulation` が既存 QuitCapture を上書き（`:3001`）。

`VERDICT: PASS (P0=0/P1=0/P2=5)`
