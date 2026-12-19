package dev.fugu.chatai.consent;

import dev.fugu.chatai.ChatAiConfig;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * One send policy (additional-design section 1.1): normalized provider, scope, destination,
 * model, approved categories, send-item set, retention terms, policy version and consent-text
 * version. Its {@code policy_hash} is the consent unit; any change requires fresh consent and
 * invalidates in-flight requests at the pre-send and pre-display rechecks.
 */
public final class ConsentPolicy {

    public enum Scope {
        LOCAL_VERIFIED("local_verified"),
        EXTERNAL("external");

        private final String configValue;

        Scope(String configValue) {
            this.configValue = configValue;
        }

        public String configValue() {
            return configValue;
        }

        public static Scope fromConfigValue(String value) {
            for (Scope scope : values()) {
                if (scope.configValue.equals(value)) {
                    return scope;
                }
            }
            return null;
        }
    }

    /** Typed personal-data categories a player may approve individually for external sends. */
    public enum Category {
        BALANCE,
        LIFE_JOBS,
        LIFE_QUESTS,
        COMBAT,
        JOBS,
        RPG,
        ADVANCEMENTS,
        FISHING,
        COOKING,
        RAID,
        HUNT,
        INVENTORY
    }

    /** Consent text version folded into every policy hash (addition: see L1b report). */
    public static final String CONSENT_TEXT_VERSION = "v1";

    public record Policy(
            String provider,
            Scope scope,
            String destination,
            String model,
            Set<Category> approvedCategories,
            Set<String> sendItems,
            String retentionTerms,
            String policyVersion,
            String consentTextVersion,
            String policyHash) {
        public Policy {
            Objects.requireNonNull(scope, "scope");
            provider = provider == null ? "" : provider;
            destination = destination == null ? "" : destination;
            model = model == null ? "" : model;
            approvedCategories = approvedCategories == null ? Set.of() : Set.copyOf(approvedCategories);
            sendItems = sendItems == null ? Set.of() : Set.copyOf(sendItems);
            retentionTerms = retentionTerms == null ? "" : retentionTerms;
            policyVersion = policyVersion == null ? "" : policyVersion;
            consentTextVersion = consentTextVersion == null ? "" : consentTextVersion;
            policyHash = policyHash == null ? "" : policyHash;
        }
    }

    private final ChatAiConfig config;

    public ConsentPolicy(ChatAiConfig config) {
        this.config = config == null ? ChatAiConfig.defaults() : config;
    }

    /** The policy currently in force for the configured route. */
    public Policy currentPolicy() {
        Scope scope =
                config.provider() == ChatAiConfig.Provider.SARASHINA
                        ? Scope.EXTERNAL
                        : Scope.LOCAL_VERIFIED;
        return policyFor(scope, Set.of());
    }

    /** Policy for an explicit scope/category selection (external final-confirmation step). */
    public Policy policyFor(Scope scope, Set<Category> approvedCategories) {
        Scope effective = scope == null ? currentScope() : scope;
        String provider;
        String destination;
        String model;
        Set<Category> approved;
        Set<String> sendItems;
        if (effective == Scope.LOCAL_VERIFIED) {
            provider = ChatAiConfig.Provider.LOCAL.configValue();
            ChatAiConfig.Local local = config.local();
            destination = local == null ? "" : local.baseUrl();
            model = local == null ? "" : local.model();
            // The local route never uses per-category external consent: its send-item set is
            // fixed in full (typed allow-list only), so approval categories stay empty here.
            approved = Set.of();
            sendItems = localVerifiedSendItems();
        } else {
            provider = ChatAiConfig.Provider.SARASHINA.configValue();
            ChatAiConfig.Sarashina sarashina = config.sarashina();
            destination = sarashina == null ? "" : sarashina.baseUrl();
            model = sarashina == null ? "" : sarashina.model();
            boolean personalEnabled = sarashina != null && sarashina.personalData();
            if (personalEnabled && approvedCategories != null && !approvedCategories.isEmpty()) {
                approved = EnumSet.copyOf(approvedCategories);
                sendItems = externalPersonalSendItems(approved);
            } else {
                // Question-only external policy: personal categories are forced OFF, so the
                // hash differs from every personal-data policy.
                approved = Set.of();
                sendItems = Set.of("knowledge", "question");
            }
        }
        String retention = retentionTerms(config);
        String policyVersion = policyVersion(config);
        String hash =
                computePolicyHash(
                        provider,
                        effective,
                        destination,
                        model,
                        approved,
                        sendItems,
                        retention,
                        policyVersion,
                        CONSENT_TEXT_VERSION);
        return new Policy(
                normalizeProvider(provider),
                effective,
                normalizeDestination(destination),
                normalizeText(model),
                approved,
                sendItems,
                retention,
                policyVersion,
                CONSENT_TEXT_VERSION,
                hash);
    }

    /** SHA-256 over the normalized structured fields in a canonical, sorted form. */
    public static String computePolicyHash(
            String provider,
            Scope scope,
            String destination,
            String model,
            Set<Category> approvedCategories,
            Set<String> sendItems,
            String retentionTerms,
            String policyVersion,
            String consentTextVersion) {
        Objects.requireNonNull(scope, "scope");
        TreeSet<String> categories = new TreeSet<>();
        if (approvedCategories != null) {
            for (Category category : approvedCategories) {
                if (category != null) {
                    categories.add(category.name());
                }
            }
        }
        TreeSet<String> items = new TreeSet<>();
        if (sendItems != null) {
            for (String item : sendItems) {
                if (item != null && !item.isBlank()) {
                    items.add(normalizeText(item));
                }
            }
        }
        String canonical =
                String.join(
                        "\u001f",
                        normalizeProvider(provider),
                        scope.configValue(),
                        normalizeDestination(destination),
                        normalizeText(model),
                        String.join(",", categories),
                        String.join(",", items),
                        normalizeText(retentionTerms),
                        normalizeText(policyVersion),
                        normalizeText(consentTextVersion));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of()
                    .formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            // SHA-256 is guaranteed on every Java platform.
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /**
     * Consent prompt lines: destination, model, items, retention and revocation method. The
     * caller renders these for the asking player only and appends the click buttons; the lines
     * themselves carry no click/hover events and no secrets.
     */
    public List<String> consentTextLines(Policy policy) {
        Objects.requireNonNull(policy, "policy");
        List<String> lines = new ArrayList<>();
        String scopeLabel =
                policy.scope() == Scope.LOCAL_VERIFIED ? "確認済みローカル" : "外部";
        lines.add("質問を送信するには、AIへの送信内容への同意が必要です。");
        lines.add("送信先: " + policy.destination() + "（" + scopeLabel + "）");
        lines.add("モデル: " + policy.model());
        lines.add("送信する内容:");
        for (String item : orderedSendItems(policy)) {
            lines.add("・" + describeSendItem(item));
        }
        if (policy.scope() == Scope.EXTERNAL) {
            lines.add(
                    "外部送信では、質問文そのものが送信先に渡ります。質問文に書いた個人情報は"
                            + "完全には検出できません。秘密や個人情報は書かないでください。");
        }
        lines.add("保持: " + policy.retentionTerms());
        lines.add("撤回: /ai consent revoke または下の［撤回］ボタン");
        lines.add("同意しても質問は自動で再送されません。もう一度 /ai <質問> と入力してください。");
        return List.copyOf(lines);
    }

    public ChatAiConfig config() {
        return config;
    }

    private Scope currentScope() {
        return config.provider() == ChatAiConfig.Provider.SARASHINA
                ? Scope.EXTERNAL
                : Scope.LOCAL_VERIFIED;
    }

    private static Set<String> localVerifiedSendItems() {
        return Set.of("history_recent", "history_related", "persona", "player_data", "question");
    }

    private static Set<String> externalPersonalSendItems(Set<Category> approved) {
        TreeSet<String> items = new TreeSet<>();
        items.add("knowledge");
        items.add("question");
        for (Category category : approved) {
            items.add("player_data:" + category.name());
        }
        return Set.copyOf(items);
    }

    /** Deterministic human-readable order for the send items actually in force. */
    private static List<String> orderedSendItems(Policy policy) {
        List<String> known =
                List.of(
                        "question",
                        "knowledge",
                        "player_data",
                        "history_recent",
                        "history_related",
                        "persona");
        List<String> ordered = new ArrayList<>();
        for (String item : known) {
            if (policy.sendItems().contains(item)) {
                ordered.add(item);
            }
        }
        TreeSet<String> personal = new TreeSet<>();
        for (String item : policy.sendItems()) {
            if (item.startsWith("player_data:")) {
                personal.add(item);
            }
        }
        for (String item : personal) {
            String category = item.substring("player_data:".length());
            ordered.add(item);
            // The category name is itself shown in the description below.
            if (category.isEmpty()) {
                ordered.remove(item);
            }
        }
        // Anything unexpected still appears (fail visible, never silently hidden).
        for (String item : policy.sendItems()) {
            if (!ordered.contains(item)) {
                ordered.add(item);
            }
        }
        return ordered;
    }

    private static String describeSendItem(String item) {
        return switch (item) {
            case "question" -> "あなたの質問文";
            case "knowledge" -> "公開ガイド（docs/player）の抜粋";
            case "player_data" -> "型付き許可リストで選んだ、あなたのゲームデータ（必要な項目のみ）";
            case "history_recent" -> "直近の会話履歴（最大20行）";
            case "history_related" -> "関連する過去の会話（最大5件）";
            case "persona" -> "あなたが設定した人格設定";
            default -> {
                if (item.startsWith("player_data:")) {
                    yield "あなたのゲームデータの一部（カテゴリ: "
                            + item.substring("player_data:".length())
                            + "）";
                }
                yield item;
            }
        };
    }

    /** Retention terms derived only from config numbers; identical configs hash identically. */
    static String retentionTerms(ChatAiConfig config) {
        int retentionDays = 365;
        if (config != null && config.history() != null) {
            retentionDays = config.history().retentionDays();
        }
        return "サーバー内chat-ai.dbに会話履歴最大100ターン・保持期間"
                + retentionDays
                + "日（バックアップ・WALに残る場合があります）。送信先の保持は送信先の方針に従い、"
                + "このサーバーでは制御できません（未確認の経路は有効化されません）。";
    }

    static String policyVersion(ChatAiConfig config) {
        if (config == null || config.consent() == null) {
            return "v1";
        }
        String version = config.consent().policyVersion();
        return version == null || version.isBlank() ? "v1" : version.trim();
    }

    static String normalizeProvider(String provider) {
        return provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
    }

    static String normalizeDestination(String destination) {
        if (destination == null) {
            return "";
        }
        String value = destination.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    static String normalizeText(String value) {
        return value == null ? "" : value.trim();
    }
}
