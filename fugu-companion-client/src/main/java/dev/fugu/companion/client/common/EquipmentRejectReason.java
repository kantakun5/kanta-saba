package dev.fugu.companion.client.common;

import java.util.Locale;

/**
 * Common equipment-purchase reject reasons shared by all five wire channels (B-238 design §6.1).
 *
 * <p>This is the Companion-client mirror of the server-side independent type in {@code
 * fugu-core-api} ({@code dev.fugu.api.trader.EquipmentRejectReason}). The two types are
 * deliberately separate files with identical names, order, and meanings; neither side may
 * reinterpret a code. Every value is a zero-charge rejection unless the surrounding contract
 * explicitly says otherwise (an existing-order conflict preserves the pre-existing order
 * untouched).
 */
public enum EquipmentRejectReason {
    /** Legacy/unknown contract framing (missing {@code contractVersion == 2}, old position numbers). */
    CONTRACT_VERSION_MISMATCH,

    /** Server snapshot is not strict {@code equipmentContractVersion == 2}, or has no usable quote. */
    SERVER_CONTRACT_UNSUPPORTED,

    /** Quote absent, already consumed, revoked, or past its 60-second expiry. */
    QUOTE_REQUIRED_OR_EXPIRED,

    /** Expected price, catalog generation, provider epoch, or view epoch no longer matches. */
    PRICE_OR_GENERATION_MISMATCH,

    /** Option argument invalid or different from the quoted one (e.g. unknown board instrument). */
    OPTION_ARG_MISMATCH,

    /** Player has not face-unlocked the owning trader. */
    TRADER_LOCKED,

    /** Core emergency stop ({@code equipment-shop.purchases-enabled=false}) or provider inactive. */
    PURCHASES_DISABLED,

    /** Ownership/placement eligibility failed (e.g. training-dummy origin union already at the cap). */
    INELIGIBLE_OWNERSHIP_LIMIT,

    /** Core fenced the charge for insufficient funds (canonical tombstone, zero legs). */
    INSUFFICIENT_FUNDS,

    /**
     * An existing non-terminal order for the same quote/request or player+SKU already exists with a
     * different contract. The existing order is preserved verbatim; nothing is charged or overwritten.
     */
    EXISTING_ORDER_CONFLICT;

    /** Strict equipment contract version required on both S2C root and C2S equipment actions. */
    public static final int EQUIPMENT_CONTRACT_VERSION = 2;

    /** Parses a server {@code lockedReason}/{@code reason} name; unknown or blank yields {@code null}. */
    public static EquipmentRejectReason parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** Strict root-version guard: only exactly {@code 2} enables equipment purchase paths. */
    public static boolean isStrictEquipmentContractVersion(long version) {
        return version == EQUIPMENT_CONTRACT_VERSION;
    }

    /** An equipment element is purchasable only with a non-blank durable quote id. */
    public static boolean hasUsableQuoteId(String quoteId) {
        return quoteId != null && !quoteId.isBlank();
    }

    /** Both halves of the strict equipment guard (root version == 2 and element quote id). */
    public static boolean isUsableEquipmentQuote(int contractVersion, String quoteId) {
        return isStrictEquipmentContractVersion(contractVersion) && hasUsableQuoteId(quoteId);
    }

    /** Short Japanese player-facing explanation for this reason (MC UI v2 plain text). */
    public String displayMessageJa() {
        return switch (this) {
            case CONTRACT_VERSION_MISMATCH -> "旧クライアント形式では購入できません";
            case SERVER_CONTRACT_UNSUPPORTED -> "サーバー側の契約情報が不足しています（閲覧のみ可能）";
            case QUOTE_REQUIRED_OR_EXPIRED -> "見積が期限切れです。再度開き直してください";
            case PRICE_OR_GENERATION_MISMATCH -> "価格・世代情報が一致しません。再度開き直してください";
            case OPTION_ARG_MISMATCH -> "選択中の銘柄・オプションが見積と一致しません";
            case TRADER_LOCKED -> "担当商人との対面で解放してください";
            case PURCHASES_DISABLED -> "設備購入は現在停止中です";
            case INELIGIBLE_OWNERSHIP_LIMIT -> "所有・設置上限に達しています";
            case INSUFFICIENT_FUNDS -> "コインが不足しています";
            case EXISTING_ORDER_CONFLICT -> "未完了の注文があるため新しい購入はできません";
        };
    }

    /** Common mail-receipt guidance shown after a successful equipment purchase. */
    public static final String CLAIM_HINT_JA = "購入が確定しました。`/fugu claim` で受け取れます";
}
