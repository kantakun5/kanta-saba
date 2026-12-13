package dev.fugu.tv.core.purchase;

/** Quote response model (B-238 common contract candidate; no TV-specific S2C magic is added for it). */
public record TvQuoteResponse(
        String buyerUuid,
        String requestId,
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
        long expiresAtEpochMs,
        boolean unlocked) {

    public TvQuoteResponse {
        buyerUuid = buyerUuid == null ? "" : buyerUuid;
        requestId = requestId == null ? "" : requestId;
        providerId = providerId == null ? "" : providerId;
        traderId = traderId == null ? "" : traderId;
        skuId = skuId == null ? "" : skuId;
        currencyId = currencyId == null ? "" : currencyId;
        catalogGeneration = catalogGeneration == null ? "" : catalogGeneration;
        termsFingerprint = termsFingerprint == null ? "" : termsFingerprint;
        quoteId = quoteId == null ? "" : quoteId;
    }
}
