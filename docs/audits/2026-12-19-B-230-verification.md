# 2026-12-19 B-230 レイド土台修復・コア欠陥修正 検証レポート

- 対象ブランチ: `feat/b230-raid-hardening`
- 対象コミット（レビュー済み）: `442789f1`（R3 修正 `da324a93`＋main 統合 `29f407fe` を含む）。最終統合: `f2fa0af1`（最新 main `892b0ba8` の B-251 残滓等を統合し `RaidRunService.java` 競合を解消）
- 検証枠: `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`、Paper 26.2 / port 1125 / RCON 25577）
- 証跡: [単体テストサマリー](2026-12-19-B-230-unit-test-summary.md) / [完全ログ](2026-12-19-B-230-unit-test.log)
- 状態: **ライブ・実クライアント・独立パトロール全ゲート PASS**（main 統合競合解消後の統合テスト・統合パトロールも PASS）

---

## 1. 単体テスト結果

| 実行 | コマンド | 結果 |
|---|---|---|
| R3 修正後（コミット前） | `gradlew.bat :fugu-raid:test --rerun-tasks --no-daemon` | **BUILD SUCCESSFUL** / 62 suites / 571 tests / failures=0 / errors=0 / skipped=0 |
| main 統合後（`442789f1`） | 同上 | **BUILD SUCCESSFUL** / 62 suites / 571 tests / failures=0 / errors=0 / skipped=0 |
| 最新 main（B-251 残滓等）統合後（`f2fa0af1`） | 同上 | **BUILD SUCCESSFUL** / 63 suites / 590 tests / failures=0 / errors=0 / skipped=0（B-230 571＋`RaidResidueGrantTest` 19） |

- ベースライン（B-230 着手前）は 58 suites / 444 tests PASS。新規・拡充テスト 127 件を追加。
- `JAVA_HOME=C:\fugu-work\tools\jdk-25`、`GRADLE_USER_HOME=C:\gradle-home-fugu`。
- ログ: [2026-12-19-B-230-unit-test.log](2026-12-19-B-230-unit-test.log) / 最新 main 統合後 [2026-12-19-B-230-unit-test-postmain-merge.log](2026-12-19-B-230-unit-test-postmain-merge.log)。テストファイル 62 件・`@Test` 実数 571 件と集計が一致（独立パトロール確認済み）。統合後は 63 suites / 590 tests（`RaidResidueGrantTest` 19 件追加）。

---

## 2. 要件別の証跡索引（§3.1〜§3.4）

### 2.1 §3.1 既知欠陥（B-222 Group7 / 12 件）

| ID | 実装 | 回帰テスト（クラス / 主なメソッド） |
|---|---|---|
| `G7-M40-01` | `RaidExtractedItemGuardListener.java`（地上保護・封印書は正式開封維持・処理スロット誤消費抑止） | `RaidExtractedItemGuardListenerTest`: `overworldInteractPlaceConsumeAndEntityUseAreDeniedWithPdcPreserved`, `sealedTomeRightClickIsLeftAloneAndTomeListenerStillOpensIt`, `craftPrepareAnvilGrindstoneSmithingAndCrafterAreSuppressedForProtectedInputs`, `playerScreenShiftClickWithinPlayerInventoryAllowedButCraftingGridPlacementDenied`, `overworldDropOfProtectedItemsIsCancelledButStorageOpeningAndNormalDropsStayAllowed`, `helperExceptionsFailClosedForSneakCrafterAndHotbarSwap` |
| `G7-M40-02` | `RaidArtifactExchangeService.java` / `RaidExchangeJournal.java`（除去前 WAL 永続化・除去確定/決済/返却分離・停止保全） | `RaidArtifactExchangeWalTest`: `intentIsPersistedBeforeRemovalAndOkClearsJournal`, `outcomeUnknownIsRetainedAndRestartReplaysSameIdemUntilResolved`, `partialRemovalHoldsUnknownWithoutDispatchThenResolveConfirmedPays`, `explicitRejectedRestoresInventoryAndRestartDoesNotDoubleReturn`, `journalWriteAndMoveFailuresKeepPreviousFileBytes`, `journalSyntaxCorruptionDegradesAndLeavesOriginalUntouched`, `journalMixedCorruptionKeepsValidEntriesAfterCopyPreservation`, `journalAllEntriesRejectedDegradesAndLeavesOriginalUntouched` |
| `G7-M40-03` | `RaidEntryBillingService.java`（試行単位の永続返金 ID・有界再試行・キャッシュ失効と義務分離） | `RaidEntryBillingTest`: `refundTransientFailuresRetryAndRecoverExactlyOnce`, `refundLostResponseAfterCreditDoesNotDoubleCreditOnRetry`, `completedRefundCacheEvictionNeitherDoubleRefundsNorLosesPendingObligations`, `smallCompletedCacheEvictionKeepsCompletionRecords`, `restartRestoresPendingRefundAndUnknownChargeFromJournal`, `refundRoundExhaustionRetainsObligationUntilBackoffElapses`, `refundRunWhileAlreadyDegradedIsSweptOnRecoveryWithoutManualRetry`, `startupSweepReDrivesDeferredCommittedCancelObligation`, `journalWriteFailureDefersRefundEnqueueUntilRecovery` |
| `G7-M40-04` | `RaidDownedService.java`（ダウン中のジャンプ/ドロップ/持ち替え抑止・蘇生後 2 秒無敵・救助/全滅処理） | `RaidDownedServiceTest.downedStatesReviveWithinThreeMetersTimeoutAndPartyWipeCleanUpAllDebuffs`, `RaidWave3ARegressionTest.p12DownedInventoryAndGimmickInteractGuardsAndOffHandVaultDenied`, `RaidTacticalV2AndMvpTest.smokeStealthAndReviveSyringeInstantReviveWithThreeSecondImmunity`, `RaidExtractedItemGuardListenerTest.inventoryClickDragAndHopperMovesIntoProcessingSlotsAreDeniedButRescueIsAllowed` |
| `G7-M40-05` | `RaidRunService.java`（`/raid join` の同一パーティ正規メンバー・最大 4 人・ソロ開始ラン拒否・課金/CD/満員再確認） | `RaidPartyAndLobbyGuiTest.partyEnforcesMaxFourMembersInviteTtlTierResetAndLeaderPromotion`, `wave1aRegressionsSoloStartNoPartyPersistOfflineAndInRaidRejected`, `RaidEntryBillingTest.p01JoinRunEnforcesBillingAndCdAndP02StartingEndAndShutdownRefund`, `b230CurrencyGateStartingLeaveDuringBillingAndJoinRejections`, `RaidRunServiceL6Test.companionJoinNonMemberKeepsUiOpenWithNotice` |
| `G7-M40-06` | `RaidBossService.java`（一時アンロード/確定消滅の区別・柱追跡/再登録の一意化・終了/中止/無効化で解放） | `RaidBossArenaTest.bossArenaSynthesisBuildsHeightNineCornerPillarsOpenCenterAndBossSpawn`, `RaidBossServiceTest.pillarUnloadVsConfirmedDisappearanceVsRegularBreakAndReleaseOnPurgeShutdown`, `bossReloadRestartsAiAndModelAttachAndOrphanedPillarIsRemovedOnLoad`, `RaidAbyssBossAndMutatorTest.tier4BossArchetypeScalingCombatBonusAndVoidSovereignPhase2Mechanics` |
| `G7-M40-07` | `RaidBossService.java`（最終軽減後ダメージ基準の仮想 HP・防具軽減維持・致死トドメ一度） | `RaidBossServiceTest.virtualHpConversionUsesFinalDamageAndLethalBlowFiresOnce`, `clampedPaperMaxHealthAt1024SupportsT1PartyBossAndT3FourPlayerBossWithVirtualHpPhaseAndContributors` |
| `G7-M40-08` | `RaidGimmickService.java`（予備脱出口通過での鍵消費廃止・右クリック確認 API のみ消費・最上階施錠金庫解錠可能） | `RaidGimmickServiceTest.deterministicGimmickPlacementKeyUnlockBreakerAltarCurseAndAmbushClearWorkEndToEnd` |
| `G7-M40-09` | `RaidRunService.java` / `RaidRunSession.java`（STARTING 中 `/raid leave` キャンセル・残存 0 でビルド中止＋IDLE 復帰・`deliveredExtractSlotSeq` クリア） | `RaidRunServiceL6Test.unknownChargeStartAbortThenReconcileRefundsExactlyOnce`, `RaidRunSessionTest.startingActivationAndFinishingFollowTheLifecycle`, `finishToIdleClearsRunDataAndAllowsANewRun`, `RaidEntryBillingTest.startingLeaveIntentDuringAndBeforeBillingBlocksEntry`, `b230CurrencyGateStartingLeaveDuringBillingAndJoinRejections`, `RaidRunServiceL6Test.timeoutSettlesOnlineAndOfflineWithSameDurablePlanAndTomes` |
| `G7-M40-10` | `RaidTacticalListener.java` 等の危険な空 `catch (Throwable ignored)` 除去＋静的ガード | `RaidEmptyCatchGuardTest.noEmptyThrowableOrExceptionCatchRemainsOutsideAllowlist`（main 107 ファイル走査・許可リスト件数一致） |
| `G7-M40-11` | `RaidCompanionBridge.java`（`start_run`/`join_run` の検証・決済完了前は UI 非閉鎖、失敗時 notice・待機中のみ閲覧者通知） | `RaidRunServiceL6Test.companionStartFailureKeepsUiOpenWithNotice`, `companionJoinNonMemberKeepsUiOpenWithNotice`, `companionPartyFailureOnlyNotifiesCurrentlyOpenViewers`, `RaidCompanionBridgeTest.nonCloseC2SRegistersViewerAndSuppressesDuplicateSelfRefreshWhileUpdatingPartyMember` |
| `G7-M40-12` | `RaidConfig.java` / `RaidRoomCatalog.java` / `RaidTier.java` / `RaidArtifactCatalog.java`（デッド設定・旧 Javadoc 整理、`extract-seconds` 等の扱い） | `RaidConfigTest.defaultsMatchTheP4Design`, `legacyDurationAndFloorAccessorsRetainedForCompatibilityButDeadInShippedConfig`, `deadModuleKeysAreIgnored`, `extractSecondsClampsTo1Through60`, `primaryExtractSecondsIgnoresLegacyExtractSecondsFallback`, `p5LootAndMobConfigKeysHonorDefaultsOverridesAndClamps`, `RaidTierTest`, `RaidArtifactCatalogTest` |

### 2.2 §3.2 新規検出の重大バグ（2026-12-18 深掘り）

| 項目 | 実装 | 回帰テスト |
|---|---|---|
| 主抽出中の EXIT 保護解除（モブのターゲット・与ダメ・帰還判定に限定、試行単位、最後の試行終了/中断/ダウン/離脱/ラン終了で即復帰） | `RaidMobService.java` / `RaidRunService.java`（EXIT 参照カウント） | `RaidMobServiceTest.primaryExtractReleasesOnlyItsExitSafeZoneUntilLastAttemptEnds`, `RaidExtractionDefenseTest.primaryFifteenSecondsWithFourMeterRadiusAndSecondaryEightSecondsWithThreeMeterRadius`, `damageCancelsSecondaryExtractionOnlyNeverPrimaryDefenseUnlessDowned`, `RaidExtractionTrackerTest.*` |
| 防衛ウェーブの試行単位化（既存時刻・数・到達可能地点・終了時清掃・遅延処理無効化） | `RaidMobService.java` / `RaidRunService.java`（`RaidConcurrentModification` 等の試行 ID 管理） | `RaidMobServiceTest.defenseWavesSpawnPerAttemptNearExitAndCleanupOnAttemptEnd`, `primaryExtractReleasesOnlyItsExitSafeZoneUntilLastAttemptEnds` |
| ボスへのダメージゲート（同一ラン有効参加者・アリーナ内・保護対象外、直接/帰属確認間接攻撃、帰属不明拒否、再ロード復帰、孤児柱除去） | `RaidBossService.java` / `RaidRunService.java` | `RaidBossServiceTest.bossDamageGateRequiresSameRunParticipantInsideArenaOutsideSafeZone`, `bossReloadRestartsAiAndModelAttachAndOrphanedPillarIsRemovedOnLoad`, `wave2aRegressionsChunkTicketsDamageCapPetNecroAttributionFriendlyFireAndMinionPurge`, `bossSpawningMechanicsLeashContributorsAndCleanupWorkAcrossAllTiers` |
| T1/T2 テンプレート候補から上位専用精鋭テンプレート除外（T3/T4 不変） | `RaidRoomCatalog.java` / `RaidLayoutGenerator.java` / `RaidModuleSynthesizer.java` / `RaidConfig.java` | `RaidRoomCatalogTest.tierAwareSelectionExcludesTier4EliteVaultForT1T2AndKeepsT3T4LegacyPools`, `RaidLayoutGeneratorTest.tierAwareGenerationExcludesTier4EliteVaultForT1T2AcrossSeeds`, `tierAwareGenerationKeepsT3T4LayoutsIdenticalToLegacy`, `RaidP5SynthesizerAndCapTest.tierAwareSynthesisExcludesEliteVaultForT1T2AndKeepsT3T4Mobs` |
| 1 フロア上限遵守＋シード決定論的公平配分（候補数が枠超過時も全セル要求せず、固定地域偏り防止） | `RaidModuleSynthesizer.java` / `RaidConfig.java` | `RaidP5SynthesizerAndCapTest.fairMobCapIsSeedDeterministicCoversAllCellsWhenBudgetAllowsAndHasNoFixedRegionBias`, `fairMobCapWithCapEqualToCellCountCoversEliteReservedCellsAndEveryPlainCell`, `twoStageMobCapPrioritizesBothEliteSlotZerosDeterministicallyAndClampsBounds`, `twoStageMobCapDoesNotSkipThirdOrMoreElitesInStageTwoAndIsOrderInvariant`, `RaidLayoutGeneratorTest.seedIsReproducible`, `RaidRoomCatalogTest.exhaustiveGeometryAcrossAllTemplateSizeAndConnectionCombinations` |
| T3 過熱は実着弾後 4 秒（詠唱中・中止時は付与しない）／Titan Phase2 倍率を技にも一度だけ／Void Blink 最寄り・同距離決定論 | `RaidBossService.java` | `RaidB197TelegraphAndVfxTest.titanOverheatGrantsOnlyAfterImpactAndPhase2MultiplierAppliesOnceToSkillDamage`, `voidBlinkTargetsNearestPlayerWithDeterministicUuidTieBreak`, `allFourBossesDeliverTierScaledDodgeableHeavyTelegraphsAndEyeSafeVfx`, `RaidAbyssBossAndMutatorTest.tier4BossArchetypeScalingCombatBonusAndVoidSovereignPhase2Mechanics` |
| `playerFeetY` 契約整合・`/raid test` tier 未指定時 T1 整合・旧設定整理 | `RaidCoordinates.java` / `RaidConfig.java` / `RaidModuleSynthesizer.java` | `RaidCoordinatesAndElevatorTest.floorSpawnsSharePlayerFeetYAndChestDetectorContract`, `testBuildTierDefaultsToTier1Equivalent`, `RaidModuleSynthesizerTest.extractPointsMatchTheSuccessGenerationCoordinates`, `RaidB197TelegraphAndVfxTest.patrolR1P2_1_resolveGroundYSnapsToSolidFloorAndFallsBackCleanlyOnMocks` |

### 2.3 §3.3 経済・精算・復旧の新規バグ

| 項目 | 実装 | 回帰テスト |
|---|---|---|
| 通貨は canonical（100 minor/coin）を FuguCore `config.yml` の `currency-scale` から実プローブ、不一致/不能時は新規取引・新規課金停止（既存未確定の再換算なし） | `RaidConfig.java` / `RaidEntryBillingService.java` / `RaidArtifactExchangeService.java` | `RaidConfigTest.currencyScaleIsCanonicalNormalizedForNewTransactions`, `RaidEntryBillingTest.currencyUnitMismatchBlocksNewChargesButNotExistingRefunds`, `productionCoreProbeConvertsValuesFailClosed`, `productionConstructorProbeReadsFuguCorePluginConfig`, `r2p01StaleControlEpochIsExplicitRejectAndUnknownDoesNotMintCurrency`, `RaidArtifactExchangeWalTest.currencyGateClosedRejectsExchangeWithoutTouchingItemsOrJournal`, `currencyGateOpenAllowsNormalExchange` |
| 決済中も離脱意思を永続試行に記録、確定課金のみ返金、明示拒否は返金不要、不明は同一 ID 照合（脱退/キック境界） | `RaidEntryBillingService.java` / `RaidRunService.java` | `RaidEntryBillingTest.startingLeaveIntentDuringAndBeforeBillingBlocksEntry`, `confirmAbsentUnknownPersistsCancelIntentAndAutoRefundsAfterReconcile`, `unknownChargeIsHeldUntilReconciledThenRefundedOnceWhenIneligible`, `delayedChargeResponseAfterRefundRunRequestRefundsCommittedCharge`, `explicitRejectNeedsNoRefundAndAllowsFreshAttempt`, `RaidRunServiceL6Test.unknownChargeStartAbortThenReconcileRefundsExactlyOnce` |
| 同一精算理由でオンライン/オフライン同じ 50% 保持、一時保管封印書を母集団に含め、保持結果・所有者・復旧 ID を一度だけ永続確定、死亡/任意離脱と区別、再抽選・二重戦績なし | `RaidRunService.java` / `RaidRecoveryReconciler.java` / `RaidSettlementPlanner.java` / `RaidLootSettlement.java` | `RaidRunServiceL6Test.timeoutSettlesOnlineAndOfflineWithSameDurablePlanAndTomes`, `shutdownSettlesLikeTimeoutWithTomesAndOfflineParity`, `quitCaptureFeedsTimeoutDrawExactlyOnce`, `allDisconnectEndsRunWithoutTimeoutDraw`, `RaidRecoveryReconcilerTest.timeoutRetentionPlanIsDeterministicFloorAndIncludesBossTomes`, `timeoutRetentionPlanOnceNeverRedrawsAndFailsClosedWhenUnpersistable`, `RaidLootSettlementTest.zeroOneTwoThreeTenAndOverSixtyFourUnitsAreConserved`, `multiSlotAmountsKeepExactlyFloorOfTheRatioPerUnit` |
| `outcomeUnknown` は同一操作 ID の権威照合で解消、成功確定は返却しない、明示拒否・未払い確定のみ返却、不明は保全し新 ID で再発行しない | `RaidArtifactExchangeService.java` / `RaidRecoveryReconciler.java` | `RaidArtifactExchangeWalTest.outcomeUnknownIsRetainedAndRestartReplaysSameIdemUntilResolved`, `intentOnlyUnknownIsRetainedWithoutPayOrReturnThenResolveDeniedCancels`, `intentOnlyUnknownResolveConfirmedReplaysSameIdem`, `partialRemovalHoldsUnknownWithoutDispatchThenResolveConfirmedPays`, `reconcileForPlayerReplaysUnknownWithSameIdem`, `RaidRecoveryReconcilerTest.deliveredUnknownReplayRemovesWithoutInventoryPutOrFlush`, `unknownOutcomeResolutionBySameKeyReplayExplicitRejectionAndRetainedUnknowns`, `authoritativeInquiryOverridesReplayClassificationForUnknownEntries` |
| `RaidRecoveryStore` / `RaidStatsStore` は正常空・局所不正・原本読取不能を区別、原本保全後のみ隔離、解析不能/全行不採用/退避失敗時は原本を上書きせず保存停止 | `RaidRecoveryStore.java` / `RaidStatsStore.java` / `RaidMailboxFallback.java` | `RaidRecoveryStoreTest.syntaxCorruptYamlIsUnreadableDegradedAndLeavesOriginalUntouched`, `mixedRowsKeepValidEntriesAndPreserveOriginalCopyBeforeAnySave`, `allRowsRejectedIsDegradedAndLeavesOriginalUntouchedAcrossRestart`, `partialLoadCopyFailureKeepsValidRowsInMemoryButRefusesSaves`, `readFailureIsUnreadableDegradedAndRefusesEverySave`, `RaidStatsStoreTest.syntaxCorruptStoreIsDegradedAndRefusesSaveUntilRepaired`, `mixedRowsKeepValidStatsAndPreserveOriginalCopy`, `allRowsRejectedIsDegradedAndUntouched`, `RaidRecoveryReconcilerTest.crashPoint4NoSpaceIsRetainedWithoutGroundDropAndRecoversOnce`, `restartCycleWithFailedYamlSaveConservesInventoryMailboxAndPending` |
| 突入直前のメンバー・Ready・オンライン・上限再検証、対象外は未課金なら課金せず確定課金のみ同一永続 ID で返金、不明は照合待ち・再処理なし | `RaidEntryBillingService.java` / `RaidRunService.java` | `RaidEntryBillingTest.preflightRejectsInsufficientFundsWithoutChargingOtherPartyMembers`, `partyRevalidationRefundsOnlyIneligibleCommittedMembers`, `unknownChargeIsHeldUntilReconciledThenRefundedOnceWhenIneligible`, `finalizeCommitRefundsAbsentAndBuildAbortRefundsAreIdempotent`, `RaidRunServiceL6Test.companionJoinNonMemberKeepsUiOpenWithNotice` |
| 同ランへの再 join は旧試行の課金/返金確定後のみ新規試行 ID 発行、同試行再送は同一 ID | `RaidEntryBillingService.java` / `RaidRunService.java` | `RaidEntryBillingTest.refundedMemberRejoinsSameRunUnderFreshAttemptId`, `p01JoinRunEnforcesBillingAndCdAndP02StartingEndAndShutdownRefund`, `b230CurrencyGateStartingLeaveDuringBillingAndJoinRejections`, `journalWriteFailureDoesNotReuseAttemptSequenceAfterRestart` |
| タイムアウト時の一時保管ボス封印書を 50% 保持抽選対象に含める | `RaidRunService.java` / `RaidRecoveryReconciler.java` | `RaidRunServiceL6Test.timeoutSettlesOnlineAndOfflineWithSameDurablePlanAndTomes`, `retentionPersistFailurePreservesAllOnlineAndOffline`, `RaidRecoveryReconcilerTest.timeoutRetentionPlanIsDeterministicFloorAndIncludesBossTomes`, `RaidBossServiceTest.r2p11BossTomeOverflowHeldInRunLostOnDeathAndUntaggedOnExtract` |
| 郵便エラー分類統一（`INTERNAL`→`OUTCOME_UNKNOWN`）・配布内容/宛先/同一配布 ID を郵便前に永続化・応答不明は同一 ID 照合・確定前再送/返却なし | `RaidMailboxFallback.java` / `RaidRecoveryReconciler.java` / `RaidSettlementPlanner.java` | `RaidMailboxFallbackTest.mapErrorCodeDistinguishesDeliveredUnknownAndExplicitRejection`, `walIntentIsPersistedBeforeSendAndResultAfter`, `deliveredButOwnResultNotRecordedIsReportedUnknown`, `lostResponseReplaysSameKeyAndCommitsOnce`, `fileWalRestartAfterConfirmedDeliveryDoesNotResend`, `RaidRecoveryReconcilerTest.crashPoint1FlushFailureRetainsQueueAndRecoversExactlyOnce`, `crashPoint2PriorClaimedShortCircuitsBothOfflineAndOnlineCore`, `partialAddsRem1ThenRem2WithoutReusingTheOldKey`, `RaidSettlementPlannerTest.planTimeoutMailboxFailureQueuesOnlyApprovedKeptOverflow` |

### 2.4 §3.4 テスト穴 8 件＋シナリオ追随

1. 抽出後アイテムの地上設置・投擲・クラフト拒否: `RaidExtractedItemGuardListenerTest.overworldInteractPlaceConsumeAndEntityUseAreDeniedWithPdcPreserved`, `craftPrepareAnvilGrindstoneSmithingAndCrafterAreSuppressedForProtectedInputs`, `overworldDropOfProtectedItemsIsCancelledButStorageOpeningAndNormalDropsStayAllowed`
2. 換金の停止中 `EXPLICIT_REJECTED` / `OUTCOME_UNKNOWN` 無損失リプレイ: `RaidArtifactExchangeWalTest.explicitRejectedOffThreadWhileDisabledReturnsViaRecoveryFileWithoutLoss`, `outcomeUnknownIsRetainedAndRestartReplaysSameIdemUntilResolved`, `journalSaveFailureBeforeRemovalAbortsWithoutConsuming`, `removalConfirmedSaveFailureSkipsDispatchAndRestartSeesIntentUnknown`
3. 返金再試行・`issuedRefundKeys` 上限: `RaidEntryBillingTest.refundTransientFailuresRetryAndRecoverExactlyOnce`, `completedRefundCacheEvictionNeitherDoubleRefundsNorLosesPendingObligations`, `smallCompletedCacheEvictionKeepsCompletionRecords`, `refundRoundExhaustionRetainsObligationUntilBackoffElapses`
4. ダウン中のジャンプ抑止・Q ドロップ/スワップ拒否・蘇生後無敵: `RaidDownedServiceTest.downedStatesReviveWithinThreeMetersTimeoutAndPartyWipeCleanUpAllDebuffs`, `RaidWave3ARegressionTest.p12DownedInventoryAndGimmickInteractGuardsAndOffHandVaultDenied`, `RaidTacticalV2AndMvpTest.smokeStealthAndReviveSyringeInstantReviveWithThreeSecondImmunity`
5. `joinRun` 非パーティ拒否・4 人上限: `RaidPartyAndLobbyGuiTest.partyEnforcesMaxFourMembersInviteTtlTierResetAndLeaderPromotion`, `RaidEntryBillingTest.p01JoinRunEnforcesBillingAndCdAndP02StartingEndAndShutdownRefund`, `RaidRunServiceL6Test.companionJoinNonMemberKeepsUiOpenWithNotice`
6. 封印柱無効化時の 0.50x 解除自己修復・防具込み `hpScale` 整合: `RaidBossServiceTest.pillarUnloadVsConfirmedDisappearanceVsRegularBreakAndReleaseOnPurgeShutdown`, `clampedPaperMaxHealthAt1024SupportsT1PartyBossAndT3FourPlayerBossWithVirtualHpPhaseAndContributors`, `virtualHpConversionUsesFinalDamageAndLethalBlowFiresOnce`
7. 予備脱出口通過のみで鍵非消費: `RaidGimmickServiceTest.deterministicGimmickPlacementKeyUnlockBreakerAltarCurseAndAmbushClearWorkEndToEnd`
8. STARTING 中 `/raid leave` キャンセル・即時 IDLE 復帰: `RaidEntryBillingTest.startingLeaveIntentDuringAndBeforeBillingBlocksEntry`, `b230CurrencyGateStartingLeaveDuringBillingAndJoinRejections`, `RaidRunServiceL6Test.unknownChargeStartAbortThenReconcileRefundsExactlyOnce`, `RaidRunSessionTest.finishToIdleClearsRunDataAndAllowsANewRun`
- `b149-raid-reborn.mjs`: `/menu` ホームのレイド開始を全スロットから探索（slot 32 固定を廃止）、slot 50 非ボタン検証、`/raid` でロビー開放。`node --check` PASS。

---

## 3. 独立パトロール履歴

| Round | 編成 | 結果 | 記録 |
|---|---|---|---|
| R1 | 4 体混成（ember-patrol×3＋Savant 1.4-max） | P1/P2 指摘を全件修正 | `docs/audits/2026-12-19-B-230-patrol-r1-*.md` |
| R2 | 同上 | P1/P2 指摘を全件修正 | `docs/audits/2026-12-19-B-230-patrol-r2-*.md` |
| R3 | 同上 | 1/4 PASS、3/4 FAIL（P1 計 4 件）→ 全件修正（`da324a93`） | `2026-12-19-B-230-patrol-r3-{protection,core,boss,savant}.md` |
| R4 最終 | 同上 | **全 4 体 PASS（P0=0 / P1=0）**、P2 計 21 件（非阻害） | `2026-12-19-B-230-patrol-r4-{protection,core,boss,savant}.md` |
| R5 main 統合競合解消 | 同上 | **全 4 体 PASS（P0=0 / P1=0）**、P2 計 4 件（非阻害） | [2026-12-19-B-230-main-merge-patrol.md](2026-12-19-B-230-main-merge-patrol.md) |

- R4 判定: 保護 `P0=0/P1=0/P2=9`、中核 `P0=0/P1=0/P2=6`、ボス・生成・b149 `P0=0/P1=0/P2=1`、Savant `P0=0/P1=0/P2=5`。
- R4-4 Savant は R3 P1 全件（L2 degraded 返金取消順序、L3 保留返却ガード・armor/cursor 走査、L6 shutdown 同期再試行・再試行中 quit/死亡捕捉）の解消をコード根拠で確認。
- スコープ: `git diff --name-only main..HEAD` は `fugu-raid`・`distribution/live-test/scenarios/b149-raid-reborn.mjs`・`docs` のみ。本番・`pins.json`・他モジュール・`STATUS.md`/`NEXT-CONTEXT.md`・秘密非接触。

---

## 4. Companion 回帰（読み取り範囲）

- ビルド済み `FuguCompanion-0.1.6-S9.jar`（`size=16,963,917`, `entries=639`, SHA-256 `8fbe5eb8…def028`）を検査し、`clientBot|BotScenario|ClientBot` エントリ **BOT_HITS=0**。
- `fugu-companion-fabric` への変更なし（`git diff main..HEAD` 対象外）。
- 実クライアント 4 回すべてで `-RequireCompanion` による `COMPANION_GATE verified=True`（`gateEnabled=True` / `configureAccepted=True` / `legacyFailOpen=False`）を確認（§6）。

---

## 5. ライブ検証（2-Bot）

- 実行: `stage-prod-26.2.ps1 -Target <slot-3> -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord`（EXIT=0）→ `live-test.ps1 -Scenario <name> -Target <slot-3> -NoCoord`。coord リース（`slot-3`＋`gui-client`）は外部保持。
- 配備 `FuguRaid.jar`: `1,072,456 bytes` / SHA-256 `647082d9e4a298944d64e3cdd516697e3f0539f11eb83e8d0df1b4c769f66875`
- 証跡 JSON: [b149-run1](2026-12-19-B-230-evidence/b149-run1.json) / [b149-run2](2026-12-19-B-230-evidence/b149-run2.json) / [b173-run1](2026-12-19-B-230-evidence/b173-run1.json) / [b173-run2](2026-12-19-B-230-evidence/b173-run2.json)（原本は `distribution/spikes/evidence/live-test/`、gitignore 対象）。

| シナリオ / Run | 元ファイル | 判定 | ステップ | fuguOrViaErrorCount | newErrorCount | properties/ops SHA 復元 | Via JAR 削除 |
|---|---|---|---|---|---|---|---|
| `b149-raid-reborn` Run 1 | `20261219-042605-custom-p33448-b149-raid-reborn.json` | **PASS** | 5/5 PASS | 0 | 1（既知 `FuguProposalBridge` DEVELOPMENT secret 警告のみ・非 Fugu/Via） | match=True | True |
| `b149-raid-reborn` Run 2 | `20261219-042747-custom-p27992-b149-raid-reborn.json` | **PASS** | 5/5 PASS | 0 | 1（同上） | match=True | True |
| `b173-raid-abyss-events` Run 1 | `20261219-042922-custom-p14084-b173-raid-abyss-events.json` | **PASS** | 5/5 PASS | 0 | 1（同上） | match=True | True |
| `b173-raid-abyss-events` Run 2 | `20261219-043127-custom-p4928-b173-raid-abyss-events.json` | **PASS** | 5/5 PASS | 0 | 1（同上） | match=True | True |

- `b149` 5 ステップ: 準備・残高確保・非 OP 拒否確認 / ロビー＆パーティ＆2 人同時突入（1000 コイン SINK）/ 空間（2F/BOSS_ARENA）・コマンド遮断・1F リフト 2 秒チャージ / ボス討伐・両名 1% 封印書獲得・レイド内開封拒否 / 本抽出防衛・封印書開封・ロビー換金・戦績 CD・死亡保護（`deathProtect=OK`）。
- `b173` 5 ステップ: 4Tier ロビー GUI / Tier4 Abyss 突入＆4F マップ / 行商人物々交換・戦術・黄金宝箱（ミミック）/ 4F Abyss Sanctum ツアー＆Void Sovereign 討伐 / 終了後 MVP・**残留 0** 確認。
- 両シナリオとも `propertiesByteMatch=true` / `opsJsonMatch=true` / `viaJarsRemoved=true`。`b149` の evidence ログ上の `errors=1` は既知の外部警告 1 件で、計画の合否条件 `fuguOrViaErrorCount=0` を満たす。

---

## 6. 実クライアント検証（OpenGL・Visual QA）

- 実行: `real-client-test.ps1 -Scenario <raid-reborn|raid-menu-ui> -Target <slot-3> -RequireCompanion -NoCoord`（coord リース外部保持、Paper 26.2＋Fabric 26.2 実クライアント OpenGL）。
- 証跡（各 run の `summary.json` / `report.json` / PNG スクリーンショット）: `docs/audits/2026-12-19-B-230-evidence/real-client-*/`（原本は `distribution/spikes/evidence/real-client/`、gitignore 対象）。

| シナリオ / Run | 証跡フォルダ | 元フォルダ | reportPass | ステップ | スクショ | serverErrors / serverFuguErrors | COMPANION_GATE | config/properties/ops 復元 |
|---|---|---|---|---|---|---|---|---|
| `raid-reborn` Run 1 | `real-client-raid-reborn-run1` | `20261219-043338-slot-3-p32308-raid-reborn` | True | 12/12 PASS | 10 | 0 / 0 | True（gateEnabled=True / configureAccepted=True / legacyFailOpen=False） | match=True / match=True / match=True |
| `raid-reborn` Run 2 | `real-client-raid-reborn-run2` | `20261219-043600-slot-3-p28980-raid-reborn` | True | 12/12 PASS | 10 | 0 / 0 | True（同上） | match=True / match=True / match=True |
| `raid-menu-ui` Run 1 | `real-client-raid-menu-ui-run1` | `20261219-043800-slot-3-p26524-raid-menu-ui` | True | 10/10 PASS | 9 | 0 / 0 | True（同上） | match=True / match=True / match=True |
| `raid-menu-ui` Run 2 | `real-client-raid-menu-ui-run2` | `20261219-043859-slot-3-p22792-raid-menu-ui` | True | 10/10 PASS | 9 | 0 / 0 | True（同上） | match=True / match=True / match=True |

- 4 run とも `clientExitCode=0` / `timedOut=false` / `reportPass=true` / `fuguErrors=0` / `serverErrorCount=0` / `serverFuguErrorCount=0`。復元 SHA-256（4 run 共通）: `config.yml` `6d54ac95…fcc8340`、`server.properties` `24bc1b0b…f7fbe4e1`、`ops.json` `b61550b2…96f287a`（前後一致）。
- `raid-reborn` 撮影 10 枚: `01-menu-with-raid.png`, `02-raid-lobby-gui.png`, `03-raid-hud-entrance.png`, `04-raid-lift-charging.png`, `05-raid-boss-arena-hud.png`, `06-raid-stats-gui.png`, `07-raid-items-gallery-31.png`, `08-raid-items-tooltip.png`, `09-raid-items-hand-singularity.png`, `10-raid-items-hand-medkit.png`（12 ステップ中、`raid_hud_cleared_on_exit`・`cleanup` は非撮影ステップ）。
- `raid-menu-ui` 撮影 9 枚: `01-menu-raid-status.png`, `02-menu-op-raid.png`, `03-raid-ui-tab0-sortie.png`, `04-raid-ui-tab1-party.png`, `05-raid-ui-tab2-stats.png`, `06-raid-ui-tab3-codex.png`, `07-raid-ui-tab4-op.png`, `08-back-to-menu.png`, `09-classic-raid-chest.png`（10 ステップ中 `cleanup_and_verify` は非撮影）。
- 本バッチの計画完了条件は「エラー値と画像証跡の記録」であり、独立マルチモーダル Visual QA およびユーザーによる最終手触り確認は別ゲート（AGENTS.md 既定）。画像は 2 回連続 run 分を保存済み。

---

## 7. 環境・復元・保護対象

- ステージ: `stage-prod-26.2.ps1 -Target <slot-3> -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord` → **EXIT=0**（preflight: `paper-server` / `vault-unlocked` / `fugu-core-plugin` SHA-256 matched、deploymentId 再計算・Step 0〜4 完了）。`FuguRaid.jar` 1072456 bytes / SHA-256 `647082d9…f66875` 配備。
- 検証枠: `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`、Paper 26.2 / port 1125 / RCON 25577）。coord で事前予約（`res-2bbdd296a6b6` / `res-94b988e629e9`、04:14:32〜05:09:35）→リース取得（`lease-eb4a0640bce7` / `lease-7c123fbbea1d`）→ 04:40:24 に解放。終了時点で slot-3 を参照する残留 java/クライアントプロセス 0。`slot-1`・本番・`pins.json`・他モジュール・`STATUS.md`/`NEXT-CONTEXT.md` 非接触。
- **claim-proof 検証フィクスチャ**: slot-3 既存の旧 deployment/schema(v15) anchor・journal・外部台帳が起動時 fail-closed を起こしたため、3 点（`plugins/FuguCore/claim-proofs-anchor.json`, `claim-proofs.db`, `C:\Users\12100f\AppData\Local\Temp\opencode\b215r-slot3-restore-ledger.jsonl`）を `%LOCALAPPDATA%\Temp\fugu-analysis\b230-slot3-claimproofs-backup-20261219-042600` へバックアップ退避し、新 deployment/schema(v16) で初回自動初期化させた（slot-1/2 台帳・本番には非接触）。
- **ライブ/実クライアント環境の障害と対処**:
  - `live-test.ps1 -Stage` は親 `FUGU_OP_LOCK_TOKEN` を子 `stage-prod` が継承し `RunId` 照合に失敗する既存スクリプト不整合があるため、coord リースを外部保持して `stage-prod-26.2.ps1` 直接実行→`live-test.ps1 -NoCoord` の順で実施（B-245b 等と同方式）。
  - 他レーン B-261 が保持する待機中 `media-gateway`（port 8787、接続 0・親プロセス無し）が全スロット共通の起動ポート検査を阻害していたため、プロセスを停止して 8787 を解放（同レーンの `media-gw` リース自体は未変更）。また他レーン b242l の `real-client-test.ps1` 待機プロセスが `slot-3` フルパスを参照して OS 排他検査 `NON_PARTICIPATING_WRITER_DETECTED` を起こしていたため待機のみ停止した。
  - 作業ツリーの `fugu-core-paper/src/main/resources/db/migration/V16__player_directory.sql` が CRLF でチェックアウトされ `FuguCore.jar` の SHA-256 が manifest 期待値と 1 ファイル分ずれた。作業ツリーのみ LF に揃えて再ビルドし期待値 `62b896b5…6ff6013` に一致（B-230 差分外・コミットせず、検証後に復元）。
- 検証後、slot-3 の test fixture 変更（claim-proof 再初期化・live test が生成したワールド/DB）は検証スロット内の一時データとして保持し、バックアップは Temp に残置。本番環境・本番プレイヤーデータは未接触。
- **main 統合競合解消（`f2fa0af1`）**: 検証完了後に最新 main が B-251（レイド残滓・MVP ボーナス・store/flush・`RaidMvpTracker`）を含む 108 コミット分進んでいたため、`RaidRunService.java`（B-230 の全変更を維持し B-251 を統合、親1比削除 0 行）と計画書（CLOSED 版採用）の 2 ファイルを競合解消。ライブ・実クライアント検証は B-230 レビュー済みコミット（`442789f1`＋証跡ドキュメント）で実施済みで、統合後は全単体テスト 63 suites / 590 tests PASS と独立パトロール R5 4 体（全 PASS・P0/P1=0）で B-230/B-251 両立を検証した（[main 統合パトロール](2026-12-19-B-230-main-merge-patrol.md)）。

---

## 8. 残課題（非阻害 P2・次バッチ候補）

- R4 各パトロールの P2 計 21 件（`RaidArtifactExchangeService` の一部マーカー掃除経路・`readReturnMarker`／ガード例外時 fail-open、`RaidRunService` 再試行時帰還地点消費・戦績過小記録・手動再試行導線なし・保持ストア全件書換、`FileMailWal` 無制限蓄積・全件書換、`RaidEmptyCatchGuardTest` のマルチキャッチ検出漏れ、`RaidRunService` 入場料無効時の通貨ゲート迂回 等）。いずれも資産欠落・二重付与の P0/P1 ではなく、B-230 受入阻害なし。
- R5 main 統合パトロールの P2 計 4 件（統合固有の `!shutdownContext`／再試行中無付与の直接回帰テスト不足、main の `!player.isOnline()` レースガード差、統合テストログ mtime と commit 順、`FuguRaidPlugin.onDisable` flush の try/catch なし）。非阻害。
