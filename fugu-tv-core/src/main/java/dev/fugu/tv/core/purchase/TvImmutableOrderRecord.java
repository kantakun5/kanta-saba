package dev.fugu.tv.core.purchase;

/** Immutable order record fixed before submission; every later status is checked against it. */
public record TvImmutableOrderRecord(
        String buyerUuid,
        String stableOrderId,
        String submitRequestId,
        String providerId,
        String traderId,
        String skuId,
        int quantity,
        String currencyId,
        int currencyScale,
        long quotedUnitPriceMinor,
        String catalogGeneration,
        String termsFingerprint,
        String quoteId,
        long quoteExpiresAtEpochMs) {

    public TvImmutableOrderRecord {
        buyerUuid = buyerUuid == null ? "" : buyerUuid;
        stableOrderId = stableOrderId == null ? "" : stableOrderId;
        submitRequestId = submitRequestId == null ? "" : submitRequestId;
        providerId = providerId == null ? "" : providerId;
        traderId = traderId == null ? "" : traderId;
        skuId = skuId == null ? "" : skuId;
        currencyId = currencyId == null ? "" : currencyId;
        catalogGeneration = catalogGeneration == null ? "" : catalogGeneration;
        termsFingerprint = termsFingerprint == null ? "" : termsFingerprint;
        quoteId = quoteId == null ? "" : quoteId;
    }
}
