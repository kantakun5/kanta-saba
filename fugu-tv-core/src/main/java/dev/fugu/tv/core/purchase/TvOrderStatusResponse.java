package dev.fugu.tv.core.purchase;

/** Order-status response model (B-238 common contract candidate). */
public record TvOrderStatusResponse(
        String buyerUuid,
        String requestId,
        String stableOrderId,
        String providerId,
        String traderId,
        String skuId,
        int quantity,
        String currencyId,
        int currencyScale,
        long unitPriceMinor,
        String catalogGeneration,
        String termsFingerprint,
        String quoteId,
        TvOrderOutcome outcome,
        String rejectReasonOrEmpty,
        String ledgerReferenceOrEmpty) {

    public TvOrderStatusResponse {
        buyerUuid = buyerUuid == null ? "" : buyerUuid;
        requestId = requestId == null ? "" : requestId;
        stableOrderId = stableOrderId == null ? "" : stableOrderId;
        providerId = providerId == null ? "" : providerId;
        traderId = traderId == null ? "" : traderId;
        skuId = skuId == null ? "" : skuId;
        currencyId = currencyId == null ? "" : currencyId;
        catalogGeneration = catalogGeneration == null ? "" : catalogGeneration;
        termsFingerprint = termsFingerprint == null ? "" : termsFingerprint;
        quoteId = quoteId == null ? "" : quoteId;
        rejectReasonOrEmpty = rejectReasonOrEmpty == null ? "" : rejectReasonOrEmpty;
        ledgerReferenceOrEmpty = ledgerReferenceOrEmpty == null ? "" : ledgerReferenceOrEmpty;
    }
}
