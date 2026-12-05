package dev.fugu.trade;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.OperationId;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Attempt-scoped, step-persisted trade settlement state machine (ECO-C18). Holds both net+tax
 * upfront, refunds collected tax and releases all holds if either tax fails before capture, and
 * preserves {@link TradeSession.Phase#PARTIAL_CAPTURED} for retry if one capture succeeds and the
 * other fails.
 */
final class TradeSettlementEngine {
    interface Port {
        void save(TradeSession session);

        void onCaptured(TradeSession session, TradeLogic.SettlePlan plan);

        void onAbortedToOffering(TradeSession session, String reason);

        void onBootCancelled(TradeSession session, String reason);

        void onPartialCaptured(TradeSession session, String reason);

        void onRetryNeeded(TradeSession session, String reason);
    }

    private final TradeEconomy economy;
    private final Executor mainExecutor;
    private final Executor asyncExecutor;
    private final Logger logger;
    private final Port port;

    TradeSettlementEngine(
            TradeEconomy economy,
            Executor mainExecutor,
            Executor asyncExecutor,
            Logger logger,
            Port port) {
        this.economy = economy;
        this.mainExecutor = mainExecutor;
        this.asyncExecutor = asyncExecutor;
        this.logger = logger != null ? logger : Logger.getLogger(TradeSettlementEngine.class.getName());
        this.port = port;
    }

    /**
     * Runs settlement or recovery. Returns {@code true} if the trade settled or was terminally
     * cancelled during boot recovery; returns {@code false} if rolled back to {@code OFFERING},
     * deferred for retry, or ignored because parameters were invalid / another runner is active.
     */
    CompletableFuture<Boolean> run(TradeSession session, ControlContext ctx, boolean bootRecover) {
        if (session == null || ctx == null) {
            return CompletableFuture.completedFuture(false);
        }
        if (!session.tryEnterSettlementRunner()) {
            return CompletableFuture.completedFuture(false);
        }
        CompletableFuture<Boolean> result = executeInternal(session, ctx, bootRecover);
        return result.whenComplete(
                        (ok, err) -> {
                            if (err != null) {
                                logger.warning(
                                        "trade settlement error session="
                                                + session.id()
                                                + " err="
                                                + err.getMessage());
                            }
                        })
                .thenCompose(
                        ok ->
                                onMain(
                                        () -> {
                                            session.exitSettlementRunner();
                                            return Boolean.TRUE.equals(ok);
                                        }))
                .exceptionally(
                        ex -> {
                            mainExecutor.execute(session::exitSettlementRunner);
                            return false;
                        });
    }

    private CompletableFuture<Boolean> executeInternal(
            TradeSession session, ControlContext ctx, boolean bootRecover) {
        if (session.rollbackPending()
                && !session.capturePhaseStarted()
                && !session.leftCaptured()
                && !session.rightCaptured()) {
            return executeRollback(
                    session,
                    ctx,
                    bootRecover || session.cancelAfterRollback(),
                    "中断された精算のロールバック");
        }
        if (bootRecover) {
            TradeLogic.RecoveryAction recovery =
                    TradeLogic.decideRecovery(
                            session.phase(),
                            session.leftCaptured(),
                            session.rightCaptured(),
                            session.leftTaxDone(),
                            session.rightTaxDone(),
                            session.capturePhaseStarted());
            if (recovery == TradeLogic.RecoveryAction.ROLLBACK_AND_CANCEL) {
                return executeRollback(session, ctx, true, "再起動のため取引をキャンセルしました");
            }
        }

        UUID sid = session.id();
        long attempt = session.settleAttempt();
        TradeLogic.SettlePlan plan =
                TradeLogic.SettlePlan.of(
                        session.settleLeftOffered(),
                        session.settleRightOffered(),
                        session.settleTaxPercent());

        // Step 1: Hold BOTH net and tax for BOTH sides before any sink/treasury/capture.
        CompletableFuture<StepOutcome> holds =
                CompletableFuture.completedFuture(StepOutcome.success());
        if (plan.leftNet() > 0L && !session.leftCaptured() && isBlank(session.leftHoldOp())) {
            holds =
                    holds.thenCompose(
                            st -> {
                                if (!st.ok) {
                                    return CompletableFuture.completedFuture(st);
                                }
                                return holdStep(
                                        session,
                                        attempt,
                                        "hold-left-net",
                                        session.leftId(),
                                        session.rightId(),
                                        plan.leftNet(),
                                        false,
                                        true,
                                        ctx);
                            });
        }
        if (plan.leftTax() > 0L
                && !session.leftTaxReleased()
                && !session.leftTaxDone()
                && isBlank(session.leftTaxHoldOp())) {
            holds =
                    holds.thenCompose(
                            st -> {
                                if (!st.ok) {
                                    return CompletableFuture.completedFuture(st);
                                }
                                return holdStep(
                                        session,
                                        attempt,
                                        "hold-left-tax",
                                        session.leftId(),
                                        session.rightId(),
                                        plan.leftTax(),
                                        true,
                                        true,
                                        ctx);
                            });
        }
        if (plan.rightNet() > 0L && !session.rightCaptured() && isBlank(session.rightHoldOp())) {
            holds =
                    holds.thenCompose(
                            st -> {
                                if (!st.ok) {
                                    return CompletableFuture.completedFuture(st);
                                }
                                return holdStep(
                                        session,
                                        attempt,
                                        "hold-right-net",
                                        session.rightId(),
                                        session.leftId(),
                                        plan.rightNet(),
                                        false,
                                        false,
                                        ctx);
                            });
        }
        if (plan.rightTax() > 0L
                && !session.rightTaxReleased()
                && !session.rightTaxDone()
                && isBlank(session.rightTaxHoldOp())) {
            holds =
                    holds.thenCompose(
                            st -> {
                                if (!st.ok) {
                                    return CompletableFuture.completedFuture(st);
                                }
                                return holdStep(
                                        session,
                                        attempt,
                                        "hold-right-tax",
                                        session.rightId(),
                                        session.leftId(),
                                        plan.rightTax(),
                                        true,
                                        false,
                                        ctx);
                            });
        }

        return holds.thenCompose(
                holdSt -> {
                    if (!holdSt.ok) {
                        if (!session.leftCaptured()
                                && !session.rightCaptured()
                                && !session.capturePhaseStarted()
                                && !session.leftTaxDone()
                                && !session.rightTaxDone()) {
                            return executeRollback(session, ctx, bootRecover, holdSt.message);
                        }
                        return onMain(
                                () -> {
                                    port.onRetryNeeded(session, holdSt.message);
                                    return false;
                                });
                    }
                    // Step 2: Collect taxes (release tax hold then routeTax). If either tax fails
                    // before capture starts, refund any collected tax and roll back all holds.
                    return collectBothTaxes(session, attempt, plan, ctx)
                            .thenCompose(
                                    taxSt -> {
                                        if (!taxSt.ok) {
                                            if (!session.leftCaptured()
                                                    && !session.rightCaptured()
                                                    && !session.capturePhaseStarted()) {
                                                return executeRollback(
                                                        session, ctx, bootRecover, taxSt.message);
                                            }
                                            return onMain(
                                                    () -> {
                                                        port.onPartialCaptured(
                                                                session, taxSt.message);
                                                        return false;
                                                    });
                                        }
                                        // Step 3: Persist capturePhaseStarted (with 0-tax sides marked
                                        // done) BEFORE any capture call so crashes/retries NEVER roll back.
                                        return onMain(
                                                        () -> {
                                                            session.setLeftTaxDone(true);
                                                            session.setRightTaxDone(true);
                                                            session.setCapturePhaseStarted(true);
                                                            port.save(session);
                                                            return StepOutcome.success();
                                                        })
                                                .thenCompose(
                                                        ignored ->
                                                                captureBothNets(
                                                                        session,
                                                                        sid,
                                                                        attempt,
                                                                        plan,
                                                                        ctx))
                                                .thenCompose(
                                                        capSt -> {
                                                            if (!capSt.ok) {
                                                                return onMain(
                                                                        () -> {
                                                                            if (session.leftCaptured()
                                                                                    || session
                                                                                            .rightCaptured()) {
                                                                                session.setPhase(
                                                                                        TradeSession
                                                                                                .Phase
                                                                                                .PARTIAL_CAPTURED);
                                                                                port.save(session);
                                                                                port.onPartialCaptured(
                                                                                        session,
                                                                                        capSt.message);
                                                                            } else {
                                                                                port.save(session);
                                                                                port.onRetryNeeded(
                                                                                        session,
                                                                                        capSt.message);
                                                                            }
                                                                            return false;
                                                                        });
                                                            }
                                                            return onMain(
                                                                    () -> {
                                                                        port.onCaptured(
                                                                                session, plan);
                                                                        return true;
                                                                    });
                                                        });
                                    });
                });
    }

    private CompletableFuture<StepOutcome> holdStep(
            TradeSession session,
            long attempt,
            String step,
            UUID buyer,
            UUID partner,
            long minor,
            boolean isTax,
            boolean isLeft,
            ControlContext ctx) {
        CompletableFuture<CurrencyService.PostingResult> fut =
                isTax
                        ? economy.holdTax(session.id(), attempt, step, buyer, partner, minor, ctx)
                        : economy.hold(session.id(), attempt, step, buyer, partner, minor, ctx);
        return fut.handle((res, err) -> new HoldOutcome(res, err))
                .thenCompose(
                        ho -> {
                            if (ho.err != null || !TradeEconomy.okHold(ho.res)) {
                                FuguErrorCode code =
                                        ho.res == null ? FuguErrorCode.INTERNAL : ho.res.errorCode();
                                String msg =
                                        code == FuguErrorCode.VALIDATION_FAILED
                                                ? (isLeft ? session.leftName() : session.rightName())
                                                        + " の残高不足"
                                                : step + " 失敗 " + code;
                                return CompletableFuture.completedFuture(StepOutcome.fail(msg));
                            }
                            String opId = ho.res.operationId().orElseThrow().value();
                            return onMain(
                                    () -> {
                                        if (isTax) {
                                            if (isLeft) {
                                                session.setLeftTaxHoldOp(opId);
                                            } else {
                                                session.setRightTaxHoldOp(opId);
                                            }
                                        } else {
                                            if (isLeft) {
                                                session.setLeftHoldOp(opId);
                                            } else {
                                                session.setRightHoldOp(opId);
                                            }
                                        }
                                        port.save(session);
                                        return StepOutcome.success();
                                    });
                        });
    }

    private CompletableFuture<StepOutcome> collectBothTaxes(
            TradeSession session, long attempt, TradeLogic.SettlePlan plan, ControlContext ctx) {
        CompletableFuture<StepOutcome> chain = CompletableFuture.completedFuture(StepOutcome.success());
        if (plan.leftTax() > 0L && !session.leftTaxDone()) {
            chain =
                    chain.thenCompose(
                            st -> {
                                if (!st.ok) {
                                    return CompletableFuture.completedFuture(st);
                                }
                                return collectSideTax(
                                        session, attempt, "left", session.leftId(), plan.leftTax(), ctx);
                            });
        } else if (plan.leftTax() <= 0L && !session.leftTaxDone()) {
            chain =
                    chain.thenCompose(
                            st -> {
                                if (!st.ok) {
                                    return CompletableFuture.completedFuture(st);
                                }
                                return onMain(
                                        () -> {
                                            session.setLeftTaxDone(true);
                                            port.save(session);
                                            return StepOutcome.success();
                                        });
                            });
        }
        if (plan.rightTax() > 0L && !session.rightTaxDone()) {
            chain =
                    chain.thenCompose(
                            st -> {
                                if (!st.ok) {
                                    return CompletableFuture.completedFuture(st);
                                }
                                return collectSideTax(
                                        session, attempt, "right", session.rightId(), plan.rightTax(), ctx);
                            });
        } else if (plan.rightTax() <= 0L && !session.rightTaxDone()) {
            chain =
                    chain.thenCompose(
                            st -> {
                                if (!st.ok) {
                                    return CompletableFuture.completedFuture(st);
                                }
                                return onMain(
                                        () -> {
                                            session.setRightTaxDone(true);
                                            port.save(session);
                                            return StepOutcome.success();
                                        });
                            });
        }
        return chain;
    }

    private CompletableFuture<StepOutcome> collectSideTax(
            TradeSession session,
            long attempt,
            String side,
            UUID payer,
            long taxMinor,
            ControlContext ctx) {
        boolean left = "left".equals(side);
        String taxHoldOp = left ? session.leftTaxHoldOp() : session.rightTaxHoldOp();
        boolean releasedAlready = left ? session.leftTaxReleased() : session.rightTaxReleased();
        CompletableFuture<Boolean> relFut;
        if (releasedAlready || isBlank(taxHoldOp)) {
            relFut = CompletableFuture.completedFuture(true);
        } else {
            relFut =
                    economy.releaseAwait(
                                    session.id(), attempt, "rel-" + side + "-tax", taxHoldOp, ctx)
                            .thenCompose(
                                    ok -> {
                                        if (Boolean.TRUE.equals(ok)) {
                                            return CompletableFuture.completedFuture(true);
                                        }
                                        return checkHoldGoneOffWriter(taxHoldOp);
                                    })
                            .thenCompose(
                                    ok -> {
                                        if (!Boolean.TRUE.equals(ok)) {
                                            return CompletableFuture.completedFuture(false);
                                        }
                                        return onMain(
                                                () -> {
                                                    if (left) {
                                                        session.setLeftTaxReleased(true);
                                                        session.setLeftTaxHoldOp(null);
                                                    } else {
                                                        session.setRightTaxReleased(true);
                                                        session.setRightTaxHoldOp(null);
                                                    }
                                                    port.save(session);
                                                    return true;
                                                });
                                    });
        }
        return relFut.thenCompose(
                relOk -> {
                    if (!Boolean.TRUE.equals(relOk)) {
                        return CompletableFuture.completedFuture(
                                StepOutcome.fail("税仮押さえの解除に失敗しました (" + side + ")"));
                    }
                    TaxSplit.FallbackMark mark = fallbackMark(session, side);
                    AtomicReference<String> stuckTreasuryOp = new AtomicReference<>();
                    return economy.collectTax(
                                    session.id(),
                                    attempt,
                                    side,
                                    payer,
                                    taxMinor,
                                    ctx,
                                    mark,
                                    stuckTreasuryOp)
                            .handle((res, err) -> new TaxOutcome(res, err))
                            .thenCompose(
                                    to ->
                                            onMain(
                                                    () -> {
                                                        String stuckOp = stuckTreasuryOp.get();
                                                        if (stuckOp != null) {
                                                            session.recordTreasuryHeldOp(
                                                                    side, stuckOp);
                                                        }
                                                        TaxSplit.RouteResult res = to.res;
                                                        if (res != null) {
                                                            session.recordTaxPaid(
                                                                    side,
                                                                    res.treasuryPaid(),
                                                                    res.burned());
                                                        }
                                                        if (to.err != null
                                                                || res == null
                                                                || !res.ok()) {
                                                            port.save(session);
                                                            return StepOutcome.fail(
                                                                    "税の処理に失敗しました (" + side + ")");
                                                        }
                                                        if (left) {
                                                            session.setLeftTaxDone(true);
                                                        } else {
                                                            session.setRightTaxDone(true);
                                                        }
                                                        port.save(session);
                                                        return StepOutcome.success();
                                                    }));
                });
    }

    private CompletableFuture<StepOutcome> captureBothNets(
            TradeSession session,
            UUID sid,
            long attempt,
            TradeLogic.SettlePlan plan,
            ControlContext ctx) {
        CompletableFuture<StepOutcome> chain = CompletableFuture.completedFuture(StepOutcome.success());
        if (plan.leftNet() > 0L && !session.leftCaptured()) {
            chain =
                    chain.thenCompose(
                            st -> {
                                if (!st.ok) {
                                    return CompletableFuture.completedFuture(st);
                                }
                                String op = session.leftHoldOp();
                                if (isBlank(op)) {
                                    return CompletableFuture.completedFuture(
                                            StepOutcome.fail("左側の仮押さえIDがありません"));
                                }
                                return economy.capture(
                                                sid, attempt, "cap-left", new OperationId(op), ctx)
                                        .handle((res, err) -> new HoldOutcome(res, err))
                                        .thenCompose(
                                                co ->
                                                        onMain(
                                                                () -> {
                                                                    if (co.err != null
                                                                            || !TradeEconomy.ok(
                                                                                    co.res)) {
                                                                        return StepOutcome.fail(
                                                                                "cap-left 失敗 "
                                                                                        + errorLabel(
                                                                                                co.res,
                                                                                                co.err));
                                                                    }
                                                                    session.setLeftCaptured(true);
                                                                    session.setLeftHoldOp(null);
                                                                    port.save(session);
                                                                    return StepOutcome.success();
                                                                }));
                            });
        }
        if (plan.rightNet() > 0L && !session.rightCaptured()) {
            chain =
                    chain.thenCompose(
                            st -> {
                                if (!st.ok) {
                                    return CompletableFuture.completedFuture(st);
                                }
                                String op = session.rightHoldOp();
                                if (isBlank(op)) {
                                    return CompletableFuture.completedFuture(
                                            StepOutcome.fail("右側の仮押さえIDがありません"));
                                }
                                return economy.capture(
                                                sid, attempt, "cap-right", new OperationId(op), ctx)
                                        .handle((res, err) -> new HoldOutcome(res, err))
                                        .thenCompose(
                                                co ->
                                                        onMain(
                                                                () -> {
                                                                    if (co.err != null
                                                                            || !TradeEconomy.ok(
                                                                                    co.res)) {
                                                                        return StepOutcome.fail(
                                                                                "cap-right 失敗 "
                                                                                        + errorLabel(
                                                                                                co.res,
                                                                                                co.err));
                                                                    }
                                                                    session.setRightCaptured(true);
                                                                    session.setRightHoldOp(null);
                                                                    port.save(session);
                                                                    return StepOutcome.success();
                                                                }));
                            });
        }
        return chain;
    }

    private CompletableFuture<Boolean> executeRollback(
            TradeSession session, ControlContext ctx, boolean bootCancel, String reason) {
        if (session.capturePhaseStarted() || session.leftCaptured() || session.rightCaptured()) {
            return onMain(
                    () -> {
                        port.onPartialCaptured(session, reason);
                        return false;
                    });
        }
        long attempt = session.settleAttempt();
        UUID sid = session.id();
        return onMain(
                        () -> {
                            if (session.capturePhaseStarted()
                                    || session.leftCaptured()
                                    || session.rightCaptured()) {
                                return false;
                            }
                            session.setRollbackPending(true);
                            if (bootCancel) {
                                session.setCancelAfterRollback(true);
                            }
                            port.save(session);
                            return true;
                        })
                .thenCompose(
                        canProceed -> {
                            if (!Boolean.TRUE.equals(canProceed)) {
                                return CompletableFuture.completedFuture(false);
                            }
                            return releaseOneIfHeld(
                                            session,
                                            attempt,
                                            "abort-rel-left-net",
                                            session.leftHoldOp(),
                                            () -> session.setLeftHoldOp(null),
                                            ctx)
                                    .thenCompose(
                                            leftNetOk ->
                                                    releaseOneIfHeld(
                                                                    session,
                                                                    attempt,
                                                                    "abort-rel-right-net",
                                                                    session.rightHoldOp(),
                                                                    () -> session.setRightHoldOp(null),
                                                                    ctx)
                                                            .thenApply(r -> leftNetOk && r))
                                    .thenCompose(
                                            netOk ->
                                                    releaseOneIfHeld(
                                                                    session,
                                                                    attempt,
                                                                    "abort-rel-left-tax",
                                                                    session.leftTaxHoldOp(),
                                                                    () -> session.setLeftTaxHoldOp(null),
                                                                    ctx)
                                                            .thenApply(r -> netOk && r))
                                    .thenCompose(
                                            prevOk ->
                                                    releaseOneIfHeld(
                                                                    session,
                                                                    attempt,
                                                                    "abort-rel-right-tax",
                                                                    session.rightTaxHoldOp(),
                                                                    () -> session.setRightTaxHoldOp(null),
                                                                    ctx)
                                                            .thenApply(r -> prevOk && r))
                                    .thenCompose(
                                            prevOk ->
                                                    releaseOneIfHeld(
                                                                    session,
                                                                    attempt,
                                                                    "abort-rel-left-treasury",
                                                                    session.leftTreasuryHoldOp(),
                                                                    () -> session.recordTreasuryHeldOp("left", null),
                                                                    ctx)
                                                            .thenApply(r -> prevOk && r))
                                    .thenCompose(
                                            prevOk ->
                                                    releaseOneIfHeld(
                                                                    session,
                                                                    attempt,
                                                                    "abort-rel-right-treasury",
                                                                    session.rightTreasuryHoldOp(),
                                                                    () -> session.recordTreasuryHeldOp("right", null),
                                                                    ctx)
                                                            .thenApply(r -> prevOk && r))
                                    .thenCompose(
                                            relOk ->
                                                    refundSideTaxIfNeeded(
                                                                    session, sid, attempt, "left", ctx)
                                                            .thenApply(r -> relOk && r))
                                    .thenCompose(
                                            prevOk ->
                                                    refundSideTaxIfNeeded(
                                                                    session, sid, attempt, "right", ctx)
                                                            .thenApply(r -> prevOk && r))
                                    .thenCompose(
                                            allOk ->
                                                    onMain(
                                                            () -> {
                                                                boolean clean =
                                                                        Boolean.TRUE.equals(allOk)
                                                                                && !session.hasAnyHold()
                                                                                && session.leftTaxTreasuryPaid() == 0L
                                                                                && session.leftTaxBurned() == 0L
                                                                                && session.rightTaxTreasuryPaid() == 0L
                                                                                && session.rightTaxBurned() == 0L;
                                                                if (!clean) {
                                                                    port.save(session);
                                                                    port.onRetryNeeded(session, reason);
                                                                    return false;
                                                                }
                                                                if (bootCancel || session.cancelAfterRollback()) {
                                                                    port.onBootCancelled(session, reason);
                                                                    return true;
                                                                }
                                                                session.resetToOfferingAfterRollback();
                                                                port.save(session);
                                                                port.onAbortedToOffering(session, reason);
                                                                return false;
                                                            }));
                        });
    }

    private CompletableFuture<Boolean> releaseOneIfHeld(
            TradeSession session,
            long attempt,
            String step,
            String opId,
            Runnable clearOp,
            ControlContext ctx) {
        if (isBlank(opId)) {
            return CompletableFuture.completedFuture(true);
        }
        return economy.releaseAwait(session.id(), attempt, step, opId, ctx)
                .thenCompose(
                        ok -> {
                            if (Boolean.TRUE.equals(ok)) {
                                return CompletableFuture.completedFuture(true);
                            }
                            return checkHoldGoneOffWriter(opId);
                        })
                .thenCompose(
                        ok -> {
                            if (!Boolean.TRUE.equals(ok)) {
                                return CompletableFuture.completedFuture(false);
                            }
                            return onMain(
                                    () -> {
                                        clearOp.run();
                                        port.save(session);
                                        return true;
                                    });
                        });
    }

    private CompletableFuture<Boolean> refundSideTaxIfNeeded(
            TradeSession session, UUID sid, long attempt, String side, ControlContext ctx) {
        boolean left = "left".equals(side);
        long treasuryPaid = left ? session.leftTaxTreasuryPaid() : session.rightTaxTreasuryPaid();
        long burned = left ? session.leftTaxBurned() : session.rightTaxBurned();
        UUID payer = left ? session.leftId() : session.rightId();
        if (treasuryPaid <= 0L && burned <= 0L) {
            return CompletableFuture.completedFuture(true);
        }
        return economy.refundTax(sid, attempt, side, payer, treasuryPaid, burned, ctx)
                .thenCompose(
                        ok -> {
                            if (!Boolean.TRUE.equals(ok)) {
                                return CompletableFuture.completedFuture(false);
                            }
                            return onMain(
                                    () -> {
                                        session.clearTaxPaid(side);
                                        port.save(session);
                                        return true;
                                    });
                        });
    }

    private CompletableFuture<Boolean> checkHoldGoneOffWriter(String opId) {
        CompletableFuture<Boolean> fut = new CompletableFuture<>();
        try {
            asyncExecutor.execute(
                    () -> {
                        try {
                            fut.complete(economy.isHoldConfirmedReleased(opId));
                        } catch (RuntimeException ex) {
                            fut.complete(false);
                        }
                    });
        } catch (RuntimeException ex) {
            fut.complete(false);
        }
        return fut;
    }

    private TaxSplit.FallbackMark fallbackMark(TradeSession session, String side) {
        return new TaxSplit.FallbackMark() {
            @Override
            public boolean pending() {
                return session.taxFallback(side);
            }

            @Override
            public void markPending() {
                session.setTaxFallback(side, true);
            }

            @Override
            public CompletableFuture<Void> markPendingAsync() {
                return onMain(
                                () -> {
                                    session.setTaxFallback(side, true);
                                    port.save(session);
                                    return true;
                                })
                        .thenApply(ignored -> null);
            }
        };
    }

    private <T> CompletableFuture<T> onMain(Supplier<T> supplier) {
        CompletableFuture<T> fut = new CompletableFuture<>();
        try {
            mainExecutor.execute(
                    () -> {
                        try {
                            fut.complete(supplier.get());
                        } catch (Throwable t) {
                            fut.completeExceptionally(t);
                        }
                    });
        } catch (RuntimeException ex) {
            fut.completeExceptionally(ex);
        }
        return fut;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String errorLabel(CurrencyService.PostingResult res, Throwable err) {
        if (err != null) {
            return String.valueOf(err.getMessage());
        }
        return res == null ? "?" : res.errorCode().name();
    }

    private record HoldOutcome(CurrencyService.PostingResult res, Throwable err) {}

    private record TaxOutcome(TaxSplit.RouteResult res, Throwable err) {}

    private record StepOutcome(boolean ok, String message) {
        static StepOutcome success() {
            return new StepOutcome(true, "ok");
        }

        static StepOutcome fail(String message) {
            return new StepOutcome(false, message);
        }
    }
}
