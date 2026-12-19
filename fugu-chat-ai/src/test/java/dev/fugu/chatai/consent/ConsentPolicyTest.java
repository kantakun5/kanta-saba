package dev.fugu.chatai.consent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.chatai.ChatAiConfig;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ConsentPolicyTest {

    private static ChatAiConfig configWith(
            ChatAiConfig.Provider provider,
            String localModel,
            String localBaseUrl,
            boolean personalData,
            int retentionDays,
            String policyVersion) {
        ChatAiConfig base = ChatAiConfig.defaults();
        return new ChatAiConfig(
                true,
                provider,
                new ChatAiConfig.Local(localBaseUrl, localModel, "", true),
                new ChatAiConfig.Sarashina(
                        base.sarashina().baseUrl(),
                        base.sarashina().model(),
                        "",
                        true,
                        personalData),
                base.request(),
                base.limits(),
                base.answer(),
                new ChatAiConfig.History(
                        base.history().maxMessagesPerPlayer(),
                        base.history().recentContextMessages(),
                        base.history().relatedContextMessages(),
                        retentionDays),
                base.persona(),
                base.knowledge(),
                new ChatAiConfig.Consent(
                        base.consent().validityDays(),
                        base.consent().nonceTtlSeconds(),
                        policyVersion),
                base.budget());
    }

    @Test
    void localCurrentPolicyHasFixedSendItemsAndStableHash() {
        ConsentPolicy factory =
                new ConsentPolicy(configWith(ChatAiConfig.Provider.LOCAL, "m1", "http://127.0.0.1:1/v1", false, 365, "v1"));
        ConsentPolicy.Policy policy = factory.currentPolicy();
        assertEquals(ConsentPolicy.Scope.LOCAL_VERIFIED, policy.scope());
        assertEquals("local", policy.provider());
        assertTrue(policy.approvedCategories().isEmpty());
        assertTrue(policy.sendItems().contains("question"));
        assertTrue(policy.sendItems().contains("player_data"));
        assertTrue(policy.sendItems().contains("history_recent"));
        assertTrue(policy.sendItems().contains("history_related"));
        assertTrue(policy.sendItems().contains("persona"));
        assertEquals(64, policy.policyHash().length());
        // Rebuilding the identical policy reproduces the identical hash.
        assertEquals(policy.policyHash(), factory.currentPolicy().policyHash());
    }

    @Test
    void hashIsIndependentOfSetOrderAndTrailingSlashAndProviderCase() {
        String baseline =
                ConsentPolicy.computePolicyHash(
                        "sarashina",
                        ConsentPolicy.Scope.EXTERNAL,
                        "https://api.example.test/v1",
                        "model-a",
                        Set.of(ConsentPolicy.Category.BALANCE, ConsentPolicy.Category.RPG),
                        Set.of("question", "knowledge", "player_data:BALANCE"),
                        "retention",
                        "v1",
                        "v1");
        String reordered =
                ConsentPolicy.computePolicyHash(
                        "SARASHINA",
                        ConsentPolicy.Scope.EXTERNAL,
                        "https://api.example.test/v1/",
                        " model-a ",
                        new HashSet<>(List.of(ConsentPolicy.Category.RPG, ConsentPolicy.Category.BALANCE)),
                        new HashSet<>(List.of("player_data:BALANCE", "question", "knowledge")),
                        " retention ",
                        " v1 ",
                        "v1");
        assertEquals(baseline, reordered);
    }

    @Test
    void hashChangesWhenAnyPolicyFieldChanges() {
        Set<ConsentPolicy.Category> categories = Set.of(ConsentPolicy.Category.BALANCE);
        Set<String> items = Set.of("question", "knowledge");
        String baseline =
                ConsentPolicy.computePolicyHash(
                        "sarashina",
                        ConsentPolicy.Scope.EXTERNAL,
                        "https://api.example.test/v1",
                        "model-a",
                        categories,
                        items,
                        "retention",
                        "v1",
                        "v1");
        List<String> variants =
                List.of(
                        ConsentPolicy.computePolicyHash(
                                "local", ConsentPolicy.Scope.EXTERNAL, "https://api.example.test/v1", "model-a", categories, items, "retention", "v1", "v1"),
                        ConsentPolicy.computePolicyHash(
                                "sarashina", ConsentPolicy.Scope.LOCAL_VERIFIED, "https://api.example.test/v1", "model-a", categories, items, "retention", "v1", "v1"),
                        ConsentPolicy.computePolicyHash(
                                "sarashina", ConsentPolicy.Scope.EXTERNAL, "https://api.example.test/v2", "model-a", categories, items, "retention", "v1", "v1"),
                        ConsentPolicy.computePolicyHash(
                                "sarashina", ConsentPolicy.Scope.EXTERNAL, "https://api.example.test/v1", "model-b", categories, items, "retention", "v1", "v1"),
                        ConsentPolicy.computePolicyHash(
                                "sarashina", ConsentPolicy.Scope.EXTERNAL, "https://api.example.test/v1", "model-a", Set.of(ConsentPolicy.Category.RPG), items, "retention", "v1", "v1"),
                        ConsentPolicy.computePolicyHash(
                                "sarashina", ConsentPolicy.Scope.EXTERNAL, "https://api.example.test/v1", "model-a", categories, Set.of("question"), "retention", "v1", "v1"),
                        ConsentPolicy.computePolicyHash(
                                "sarashina", ConsentPolicy.Scope.EXTERNAL, "https://api.example.test/v1", "model-a", categories, items, "retention-2", "v1", "v1"),
                        ConsentPolicy.computePolicyHash(
                                "sarashina", ConsentPolicy.Scope.EXTERNAL, "https://api.example.test/v1", "model-a", categories, items, "retention", "v2", "v1"),
                        ConsentPolicy.computePolicyHash(
                                "sarashina", ConsentPolicy.Scope.EXTERNAL, "https://api.example.test/v1", "model-a", categories, items, "retention", "v1", "v2"));
        for (String variant : variants) {
            assertNotEquals(baseline, variant);
        }
    }

    @Test
    void externalQuestionOnlyForcedOffWhenPersonalDataDisabled() {
        ConsentPolicy factory =
                new ConsentPolicy(
                        configWith(ChatAiConfig.Provider.SARASHINA, "m1", "http://127.0.0.1:1/v1", false, 365, "v1"));
        ConsentPolicy.Policy policy =
                factory.policyFor(ConsentPolicy.Scope.EXTERNAL, Set.of(ConsentPolicy.Category.BALANCE));
        assertTrue(policy.approvedCategories().isEmpty());
        assertEquals(Set.of("knowledge", "question"), policy.sendItems());
    }

    @Test
    void externalPersonalPolicyCarriesOnlySelectedCategories() {
        ConsentPolicy factory =
                new ConsentPolicy(
                        configWith(ChatAiConfig.Provider.SARASHINA, "m1", "http://127.0.0.1:1/v1", true, 365, "v1"));
        ConsentPolicy.Policy personal =
                factory.policyFor(
                        ConsentPolicy.Scope.EXTERNAL,
                        Set.of(ConsentPolicy.Category.BALANCE, ConsentPolicy.Category.RPG));
        assertEquals(
                Set.of(ConsentPolicy.Category.BALANCE, ConsentPolicy.Category.RPG),
                personal.approvedCategories());
        assertTrue(personal.sendItems().contains("player_data:BALANCE"));
        assertTrue(personal.sendItems().contains("player_data:RPG"));
        assertFalse(personal.sendItems().contains("persona"));
        assertFalse(personal.sendItems().contains("history_recent"));
        ConsentPolicy.Policy questionOnly = factory.policyFor(ConsentPolicy.Scope.EXTERNAL, Set.of());
        assertNotEquals(personal.policyHash(), questionOnly.policyHash());
    }

    @Test
    void consentTextLinesShowDestinationModelItemsRetentionAndRevocation() {
        ConsentPolicy factory =
                new ConsentPolicy(configWith(ChatAiConfig.Provider.LOCAL, "m-local", "http://127.0.0.1:9/v1/", false, 90, "v1"));
        List<String> lines = factory.consentTextLines(factory.currentPolicy());
        String joined = String.join("\n", lines);
        assertTrue(joined.contains("http://127.0.0.1:9/v1"), joined);
        assertTrue(joined.contains("m-local"), joined);
        assertTrue(joined.contains("90日"), joined);
        assertTrue(joined.contains("/ai consent revoke"), joined);
        assertTrue(joined.contains("人格"), joined);
        assertFalse(joined.contains("外部送信では"), joined);
    }

    @Test
    void externalConsentTextWarnsThatQuestionItselfIsSent() {
        ConsentPolicy factory =
                new ConsentPolicy(
                        configWith(ChatAiConfig.Provider.SARASHINA, "m-ext", "http://127.0.0.1:9/v1", false, 365, "v1"));
        String joined = String.join("\n", factory.consentTextLines(factory.currentPolicy()));
        assertTrue(joined.contains("外部送信では、質問文そのもの"), joined);
        assertTrue(joined.contains("秘密や個人情報は書かない"), joined);
    }

    @Test
    void retentionChangeChangesPolicyHash() {
        ConsentPolicy.Policy a =
                new ConsentPolicy(configWith(ChatAiConfig.Provider.LOCAL, "m1", "http://h/v1", false, 365, "v1"))
                        .currentPolicy();
        ConsentPolicy.Policy b =
                new ConsentPolicy(configWith(ChatAiConfig.Provider.LOCAL, "m1", "http://h/v1", false, 30, "v1"))
                        .currentPolicy();
        assertNotEquals(a.policyHash(), b.policyHash());
    }

    @Test
    void policyVersionChangeChangesHash() {
        ConsentPolicy.Policy a =
                new ConsentPolicy(configWith(ChatAiConfig.Provider.LOCAL, "m1", "http://h/v1", false, 365, "v1"))
                        .currentPolicy();
        ConsentPolicy.Policy b =
                new ConsentPolicy(configWith(ChatAiConfig.Provider.LOCAL, "m1", "http://h/v1", false, 365, "v2"))
                        .currentPolicy();
        assertNotEquals(a.policyHash(), b.policyHash());
        assertEquals("v2", b.policyVersion());
    }
}
