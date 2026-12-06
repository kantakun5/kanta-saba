package dev.fugu.paper.claim;

import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.rewards.MailboxClaimOrchestrator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Executes /fugu claim orchestration cleanly with pre-claim validation and inventory-full protection
 * so full inventories never create QUARANTINED attempts.
 */
public final class MailboxClaimRunner<T> {
    public enum ClaimStep {
        EMPTY,
        OK,
        STOP
    }

    public record BatchOutcome(
            int claimed,
            boolean empty,
            boolean inventoryFull,
            String stopReason) {
        public BatchOutcome {
            stopReason = stopReason == null ? "" : stopReason;
        }
    }

    private record StepDetail(ClaimStep step, boolean inventoryFull, String stopReason) {
        static StepDetail empty() {
            return new StepDetail(ClaimStep.EMPTY, false, "");
        }

        static StepDetail ok() {
            return new StepDetail(ClaimStep.OK, false, "");
        }

        static StepDetail stop(boolean inventoryFull, String stopReason) {
            return new StepDetail(ClaimStep.STOP, inventoryFull, stopReason == null ? "" : stopReason);
        }
    }

    private static final Pattern ITEM_B64_FIELD_PATTERN =
            Pattern.compile("\"item_b64\"\\s*:\\s*\"[^\"]*\"");

    public interface ItemAdapter<T> {
        Optional<T> resolveGift(String payloadJson, Consumer<String> errorSink);

        boolean canFit(T gift);

        default Optional<List<T>> resolveGifts(String payloadJson, Consumer<String> errorSink) {
            return resolveGift(payloadJson, errorSink).map(List::of);
        }

        default boolean canFitAll(List<T> gifts) {
            if (gifts == null || gifts.isEmpty()) {
                return false;
            }
            if (gifts.size() == 1) {
                return canFit(gifts.get(0));
            }
            for (T gift : gifts) {
                if (!canFit(gift)) {
                    return false;
                }
            }
            return true;
        }

        T[] snapshotStorage();

        boolean addItem(T gift);

        default boolean addItems(List<T> gifts) {
            if (gifts == null || gifts.isEmpty()) {
                return false;
            }
            for (T gift : gifts) {
                if (!addItem(gift)) {
                    return false;
                }
            }
            return true;
        }

        boolean observeSave();

        void restoreAndSave(T[] beforeStorage);
    }

    @FunctionalInterface
    public interface EvidenceSink {
        void write(
                DeliveryService.ClaimResult result,
                boolean saveObserved,
                boolean physicalDelivered,
                boolean forceNosave);
    }

    private final MailboxClaimOrchestrator mailbox;
    private final DeliveryService delivery;
    private final ControlContext controlContext;
    private final EvidenceSink evidenceSink;
    private final Logger logger;

    public MailboxClaimRunner(
            MailboxClaimOrchestrator mailbox,
            DeliveryService delivery,
            ControlContext controlContext,
            EvidenceSink evidenceSink,
            Logger logger) {
        this.mailbox = Objects.requireNonNull(mailbox, "mailbox");
        this.delivery = Objects.requireNonNull(delivery, "delivery");
        this.controlContext = controlContext;
        this.evidenceSink = evidenceSink;
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public int claimBatch(
            PlayerId playerId,
            boolean forceNosave,
            Consumer<String> messageSink,
            ItemAdapter<T> adapter) {
        Set<String> skipped = new HashSet<>();
        if (forceNosave) {
            if (claimOne(playerId, true, skipped, messageSink, adapter) == ClaimStep.EMPTY) {
                messageSink.accept(
                        skipped.isEmpty()
                                ? "mailbox empty"
                                : "受け取れる郵便はありません（破損・隔離済み " + skipped.size() + " 件をスキップ）");
            }
            return 0;
        }
        int claimed = 0;
        ClaimStep last = ClaimStep.EMPTY;
        for (int i = 0; i < 64; i++) {
            last = claimOne(playerId, false, skipped, messageSink, adapter);
            if (last != ClaimStep.OK) {
                break;
            }
            claimed++;
        }
        if (claimed == 0 && last == ClaimStep.EMPTY) {
            messageSink.accept(
                    skipped.isEmpty()
                            ? "mailbox empty"
                            : "受け取れる郵便はありません（破損・隔離済み " + skipped.size() + " 件をスキップ）");
            return 0;
        }
        if (claimed > 0) {
            int left = mailbox.listAvailable(playerId, controlContext).size();
            messageSink.accept(
                    "郵便を "
                            + claimed
                            + " 件受け取りました claimStatus=CLAIMED saveObserved=true"
                            + (left > 0 ? " remaining=" + left : ""));
        }
        return claimed;
    }

    public BatchOutcome claimBatchDetailed(
            PlayerId playerId,
            Consumer<String> messageSink,
            ItemAdapter<T> adapter) {
        Consumer<String> safeSink = messageSink == null ? msg -> {} : messageSink;
        Set<String> skipped = new HashSet<>();
        int claimed = 0;
        StepDetail last = StepDetail.empty();
        for (int i = 0; i < 64; i++) {
            last = claimOneDetailed(playerId, false, skipped, safeSink, adapter);
            if (last.step() != ClaimStep.OK) {
                break;
            }
            claimed++;
        }
        if (claimed == 0 && last.step() == ClaimStep.EMPTY && !skipped.isEmpty()) {
            return new BatchOutcome(
                    0,
                    true,
                    false,
                    "受け取れる郵便はありません（破損・隔離済み " + skipped.size() + " 件をスキップ）");
        }
        return new BatchOutcome(
                claimed,
                last.step() == ClaimStep.EMPTY,
                last.inventoryFull(),
                last.stopReason());
    }

    public ClaimStep claimOne(
            PlayerId playerId,
            boolean forceNosave,
            Set<String> skipped,
            Consumer<String> messageSink,
            ItemAdapter<T> adapter) {
        return claimOneDetailed(playerId, forceNosave, skipped, messageSink, adapter).step();
    }

    private StepDetail claimOneDetailed(
            PlayerId playerId,
            boolean forceNosave,
            Set<String> skipped,
            Consumer<String> messageSink,
            ItemAdapter<T> adapter) {
        List<EntitlementService.MailboxEntry> entries =
                mailbox.listAvailable(playerId, controlContext);
        if (entries.isEmpty()) {
            return StepDetail.empty();
        }

        for (EntitlementService.MailboxEntry entry : entries) {
            EntitlementId entitlementId = entry.entitlementId();
            if (skipped.contains(entitlementId.value())) {
                continue;
            }

            if (forceNosave) {
                DeliveryService.ClaimResult started =
                        delivery.startClaim(
                                new DeliveryService.StartClaimRequest(
                                        playerId, entitlementId, controlContext));
                if (!started.errorCode().isOk()) {
                    if (started.errorCode() == FuguErrorCode.VALIDATION_FAILED) {
                        skipped.add(entitlementId.value());
                        continue;
                    }
                    messageSink.accept("claim start failed: " + started.errorCode());
                    return StepDetail.stop(false, "郵便の受け取りを開始できませんでした (" + started.errorCode() + ")");
                }
                ClaimAttemptId attemptId = started.claimAttemptId().orElseThrow();
                DeliveryService.ClaimResult quarantined =
                        quarantineClaim(playerId, entitlementId, attemptId);
                writeEvidence(quarantined, false, false, true);
                messageSink.accept(
                        "claim claimStatus="
                                + quarantined.claimStatus().orElse(null)
                                + " entitlementStatus="
                                + quarantined.entitlementStatus().orElse(null)
                                + " saveObserved=false physicalDelivered=false attempt="
                                + quarantined.claimAttemptId().map(ClaimAttemptId::value).orElse("?"));
                return StepDetail.stop(false, "");
            }

            StringBuilder payloadError = new StringBuilder();
            Optional<List<T>> giftsOpt =
                    adapter.resolveGifts(entry.payloadJson(), payloadError::append);
            if (giftsOpt.isEmpty() || giftsOpt.get().isEmpty()) {
                // Corrupted payload: quarantine and skip so subsequent entries are not blocked.
                DeliveryService.ClaimResult started =
                        delivery.startClaim(
                                new DeliveryService.StartClaimRequest(
                                        playerId, entitlementId, controlContext));
                if (!started.errorCode().isOk()) {
                    if (started.errorCode() == FuguErrorCode.VALIDATION_FAILED) {
                        skipped.add(entitlementId.value());
                        continue;
                    }
                    messageSink.accept("claim start failed: " + started.errorCode());
                    return StepDetail.stop(false, "郵便の受け取りを開始できませんでした (" + started.errorCode() + ")");
                }
                quarantineClaim(playerId, entitlementId, started.claimAttemptId().orElseThrow());
                skipped.add(entitlementId.value());
                messageSink.accept("claim skipped: " + payloadError);
                continue;
            }

            List<T> gifts = giftsOpt.get();
            // Pre-check capacity BEFORE startClaim so full inventory never creates a QUARANTINED attempt.
            if (!adapter.canFitAll(gifts)) {
                messageSink.accept("claim aborted: inventory full");
                return StepDetail.stop(true, "カバンがいっぱいです");
            }

            DeliveryService.ClaimResult started =
                    delivery.startClaim(
                            new DeliveryService.StartClaimRequest(
                                    playerId, entitlementId, controlContext));
            if (!started.errorCode().isOk()) {
                if (started.errorCode() == FuguErrorCode.VALIDATION_FAILED) {
                    // Quarantined or no longer AVAILABLE: skip so later entries are not head-of-line blocked.
                    skipped.add(entitlementId.value());
                    continue;
                }
                messageSink.accept("claim start failed: " + started.errorCode());
                return StepDetail.stop(false, "郵便の受け取りを開始できませんでした (" + started.errorCode() + ")");
            }
            ClaimAttemptId attemptId = started.claimAttemptId().orElseThrow();

            T[] beforeStorage = null;
            try {
                messageSink.accept(
                        "claim delivering type="
                                + entry.entitlementType()
                                + " payload="
                                + summarizePayloadForChat(entry.payloadJson()));
                beforeStorage = adapter.snapshotStorage();
                if (!adapter.addItems(gifts)) {
                    adapter.restoreAndSave(beforeStorage);
                    messageSink.accept("claim aborted: inventory full");
                    quarantineClaim(playerId, entitlementId, attemptId);
                    return StepDetail.stop(true, "カバンがいっぱいです");
                }

                boolean saveObserved = adapter.observeSave();
                if (!saveObserved) {
                    adapter.restoreAndSave(beforeStorage);
                    DeliveryService.ClaimResult quarantined =
                            quarantineClaim(playerId, entitlementId, attemptId);
                    writeEvidence(quarantined, false, false, false);
                    messageSink.accept(
                            "claim claimStatus="
                                    + quarantined.claimStatus().orElse(null)
                                    + " entitlementStatus="
                                    + quarantined.entitlementStatus().orElse(null)
                                    + " saveObserved=false physicalDelivered=false attempt="
                                    + quarantined.claimAttemptId().map(ClaimAttemptId::value).orElse("?"));
                    return StepDetail.stop(false, "プレイヤーデータの保存確認に失敗しました");
                }

                DeliveryService.ClaimResult result =
                        delivery.completeClaim(
                                new DeliveryService.CompleteClaimRequest(
                                        playerId,
                                        entitlementId,
                                        attemptId,
                                        controlContext,
                                        true,
                                        true));
                boolean delivered =
                        result.errorCode().isOk()
                                && result.claimStatus().orElse(null) == ClaimStatus.CLAIMED
                                && result.entitlementStatus().orElse(null) == EntitlementStatus.FULFILLED;
                if (!delivered) {
                    adapter.restoreAndSave(beforeStorage);
                }
                writeEvidence(result, true, delivered, false);
                if (!delivered) {
                    messageSink.accept(
                            "claim claimStatus="
                                    + result.claimStatus().orElse(null)
                                    + " entitlementStatus="
                                    + result.entitlementStatus().orElse(null)
                                    + " saveObserved=true physicalDelivered=false attempt="
                                    + result.claimAttemptId().map(ClaimAttemptId::value).orElse("?"));
                }
                return delivered
                        ? StepDetail.ok()
                        : StepDetail.stop(false, "受け取りの完了確定に失敗しました");
            } catch (RuntimeException ex) {
                logger.log(Level.SEVERE, "claim delivery failed entitlement=" + entitlementId.value(), ex);
                if (beforeStorage != null) {
                    adapter.restoreAndSave(beforeStorage);
                }
                try {
                    quarantineClaim(playerId, entitlementId, attemptId);
                } catch (RuntimeException nested) {
                    logger.log(Level.SEVERE, "claim quarantine after failure also failed", nested);
                }
                messageSink.accept("claim aborted: " + ex.getClass().getSimpleName() + " — retry /fugu claim");
                return StepDetail.stop(
                        false, "受け取り処理でエラーが発生しました (" + ex.getClass().getSimpleName() + ")");
            }
        }
        return StepDetail.empty();
    }

    private DeliveryService.ClaimResult quarantineClaim(
            PlayerId playerId, EntitlementId entitlementId, ClaimAttemptId attemptId) {
        return delivery.completeClaim(
                new DeliveryService.CompleteClaimRequest(
                        playerId, entitlementId, attemptId, controlContext, false, false));
    }

    public static String summarizePayloadForChat(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return "";
        }
        String trimmed = payloadJson.trim();
        Optional<EntitlementItemPayload.Parsed> parsed = EntitlementItemPayload.parse(trimmed);
        if (parsed.isPresent() && parsed.get().itemB64() != null) {
            EntitlementItemPayload.Parsed p = parsed.get();
            return "id=" + p.materialKey() + " count=" + p.count() + " [item_b64 omitted]";
        }
        String sanitized =
                ITEM_B64_FIELD_PATTERN.matcher(trimmed).replaceAll("\"item_b64\":\"[omitted]\"");
        if (sanitized.length() > 240) {
            return sanitized.substring(0, 239) + "…";
        }
        return sanitized;
    }

    private void writeEvidence(
            DeliveryService.ClaimResult result,
            boolean saveObserved,
            boolean physicalDelivered,
            boolean forceNosave) {
        if (evidenceSink != null) {
            evidenceSink.write(result, saveObserved, physicalDelivered, forceNosave);
        }
    }
}
