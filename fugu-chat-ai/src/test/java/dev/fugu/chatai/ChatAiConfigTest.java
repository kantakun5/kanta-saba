package dev.fugu.chatai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class ChatAiConfigTest {

    private static YamlConfiguration enabledLocal() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("enabled", true);
        cfg.set("provider", "local");
        return cfg;
    }

    @Test
    void defaultsMatchConfigYml() {
        ChatAiConfig d = ChatAiConfig.defaults();
        assertFalse(d.enabled());
        assertEquals(ChatAiConfig.Provider.LOCAL, d.provider());
        assertEquals("http://127.0.0.1:28895/v1", d.local().baseUrl());
        assertEquals("gemini-4-hydrogen-high", d.local().model());
        assertEquals("", d.local().apiKeyEnv());
        assertFalse(d.local().allowVerifiedLocal());
        assertEquals("https://api.sarashina.ai/v1", d.sarashina().baseUrl());
        assertEquals("sarashina3-nano", d.sarashina().model());
        assertEquals("", d.sarashina().apiKeyEnv());
        assertFalse(d.sarashina().externalEnabled());
        assertFalse(d.sarashina().personalData());
        assertEquals(30, d.request().timeoutSeconds());
        assertEquals(2, d.request().maxConcurrent());
        assertEquals(2048, d.request().maxCompletionTokens());
        assertEquals(65536, d.request().responseMaxBytes());
        assertEquals(0.6, d.request().temperature());
        assertEquals("", d.request().reasoningEffort());
        assertEquals(10, d.limits().cooldownSeconds());
        assertEquals(50, d.limits().dailyLimit());
        assertEquals(200, d.limits().maxQuestionChars());
        assertEquals(1200, d.answer().maxChars());
        assertEquals(25, d.answer().maxLines());
        assertEquals(200, d.history().maxMessagesPerPlayer());
        assertEquals(20, d.history().recentContextMessages());
        assertEquals(5, d.history().relatedContextMessages());
        assertEquals(365, d.history().retentionDays());
        assertEquals(200, d.persona().maxChars());
        assertEquals("フグAI", d.persona().defaultName());
        assertEquals(
                "丁寧で親しみやすいサーバー案内役。要点を先に、やさしい日本語で答える。",
                d.persona().defaultText());
        assertEquals("", d.knowledge().dir());
        assertFalse(d.knowledge().allowExternalDir());
        assertEquals(90, d.consent().validityDays());
        assertEquals(300, d.consent().nonceTtlSeconds());
        assertEquals("v1", d.consent().policyVersion());
        assertFalse(d.budget().enabled());
        assertEquals(500L, d.budget().maxRequestsPerDay());
        assertEquals(5_000_000L, d.budget().maxInputTokensPerDay());
        assertEquals(500_000L, d.budget().maxOutputTokensPerDay());
        assertEquals(0L, d.budget().maxCostMicrosPerDay());
        assertEquals(0L, d.budget().inputCostMicrosPerMtok());
        assertEquals(0L, d.budget().outputCostMicrosPerMtok());
    }

    @Test
    void nullAndEmptyConfigYieldDefaults() {
        assertEquals(ChatAiConfig.defaults().request().timeoutSeconds(),
                ChatAiConfig.from(null).request().timeoutSeconds());
        ChatAiConfig fromEmpty = ChatAiConfig.from(new YamlConfiguration());
        assertFalse(fromEmpty.enabled());
        assertEquals(ChatAiConfig.Provider.LOCAL, fromEmpty.provider());
        assertEquals(10, fromEmpty.limits().cooldownSeconds());
        assertEquals("v1", fromEmpty.consent().policyVersion());
    }

    @Test
    void validEnabledConfigRoundTrips() {
        YamlConfiguration cfg = enabledLocal();
        cfg.set("local.api-key-env", "FUGU_CHATAI_LOCAL_KEY");
        cfg.set("local.allow-verified-local", true);
        cfg.set("request.temperature", 1.25);
        cfg.set("request.reasoning-effort", "high");
        cfg.set("budget.enabled", true);
        cfg.set("budget.max-cost-micros-per-day", 12345L);
        ChatAiConfig parsed = ChatAiConfig.from(cfg);
        assertTrue(parsed.enabled());
        assertEquals("FUGU_CHATAI_LOCAL_KEY", parsed.activeApiKeyEnv());
        assertTrue(parsed.local().allowVerifiedLocal());
        assertEquals(1.25, parsed.request().temperature());
        assertEquals("high", parsed.request().reasoningEffort());
        assertTrue(parsed.budget().enabled());
        assertEquals(12345L, parsed.budget().maxCostMicrosPerDay());
    }

    @Test
    void sarashinaProviderSelectsItsEnvNameCaseInsensitively() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("enabled", true);
        cfg.set("provider", "SARASHINA");
        cfg.set("sarashina.api-key-env", "FUGU_CHATAI_SARASHINA_KEY");
        cfg.set("sarashina.external-enabled", true);
        ChatAiConfig parsed = ChatAiConfig.from(cfg);
        assertTrue(parsed.enabled());
        assertEquals(ChatAiConfig.Provider.SARASHINA, parsed.provider());
        assertEquals("FUGU_CHATAI_SARASHINA_KEY", parsed.activeApiKeyEnv());
        assertTrue(parsed.sarashina().externalEnabled());
    }

    @Test
    void unknownProviderFailsClosedWithoutFallback() {
        YamlConfiguration cfg = enabledLocal();
        cfg.set("provider", "openai");
        ChatAiConfig parsed = ChatAiConfig.from(cfg);
        assertFalse(parsed.enabled(), "unknown provider must disable sending");
        // Inert placeholder only; enabled=false guarantees nothing is sent on this route.
        assertEquals(ChatAiConfig.Provider.LOCAL, parsed.provider());
    }

    @Test
    void nonStringProviderFailsClosed() {
        YamlConfiguration cfg = enabledLocal();
        cfg.set("provider", 42);
        assertFalse(ChatAiConfig.from(cfg).enabled());
    }

    @Test
    void numericClamps() {
        YamlConfiguration cfg = enabledLocal();
        cfg.set("request.timeout-seconds", 9999);
        cfg.set("request.max-concurrent", 0);
        cfg.set("request.max-completion-tokens", 1);
        cfg.set("request.response-max-bytes", 10);
        cfg.set("limits.cooldown-seconds", -5);
        cfg.set("limits.daily-limit", 100000);
        cfg.set("limits.max-question-chars", 0);
        cfg.set("answer.max-chars", 1);
        cfg.set("answer.max-lines", 1000);
        cfg.set("history.max-messages-per-player", 1);
        cfg.set("history.related-context-messages", 99);
        cfg.set("history.retention-days", 0);
        cfg.set("persona.max-chars", 2);
        cfg.set("consent.validity-days", 9999);
        cfg.set("consent.nonce-ttl-seconds", 1);
        cfg.set("budget.max-requests-per-day", -10L);
        ChatAiConfig parsed = ChatAiConfig.from(cfg);
        assertTrue(parsed.enabled(), "clamped in-range values must stay enabled");
        assertEquals(120, parsed.request().timeoutSeconds());
        assertEquals(1, parsed.request().maxConcurrent());
        assertEquals(256, parsed.request().maxCompletionTokens());
        assertEquals(4096, parsed.request().responseMaxBytes());
        assertEquals(0, parsed.limits().cooldownSeconds());
        assertEquals(1000, parsed.limits().dailyLimit());
        assertEquals(1, parsed.limits().maxQuestionChars());
        assertEquals(200, parsed.answer().maxChars());
        assertEquals(100, parsed.answer().maxLines());
        assertEquals(20, parsed.history().maxMessagesPerPlayer());
        assertEquals(20, parsed.history().relatedContextMessages());
        assertEquals(1, parsed.history().retentionDays());
        assertEquals(10, parsed.persona().maxChars());
        assertEquals(365, parsed.consent().validityDays());
        assertEquals(10, parsed.consent().nonceTtlSeconds());
        assertEquals(0L, parsed.budget().maxRequestsPerDay());
    }

    @Test
    void temperatureNonFiniteFallsBackAndFiniteClamps() {
        YamlConfiguration nan = enabledLocal();
        nan.set("request.temperature", Double.NaN);
        assertEquals(0.6, ChatAiConfig.from(nan).request().temperature());
        assertTrue(ChatAiConfig.from(nan).enabled());

        YamlConfiguration inf = enabledLocal();
        inf.set("request.temperature", Double.POSITIVE_INFINITY);
        assertEquals(0.6, ChatAiConfig.from(inf).request().temperature());

        YamlConfiguration high = enabledLocal();
        high.set("request.temperature", 2.5);
        assertEquals(2.0, ChatAiConfig.from(high).request().temperature());

        YamlConfiguration low = enabledLocal();
        low.set("request.temperature", -1.0);
        assertEquals(0.0, ChatAiConfig.from(low).request().temperature());
    }

    @Test
    void typeErrorsFailClosed() {
        YamlConfiguration badInt = enabledLocal();
        badInt.set("request.timeout-seconds", "thirty");
        assertFalse(ChatAiConfig.from(badInt).enabled());

        YamlConfiguration badBool = enabledLocal();
        badBool.set("enabled", "yes");
        assertFalse(ChatAiConfig.from(badBool).enabled());

        YamlConfiguration badString = enabledLocal();
        badString.set("local.model", 123);
        assertFalse(ChatAiConfig.from(badString).enabled());

        YamlConfiguration fractional = enabledLocal();
        fractional.set("limits.daily-limit", 50.5);
        assertFalse(ChatAiConfig.from(fractional).enabled());
    }

    @Test
    void invalidActiveRouteFailsClosedButInactiveGarbageDoesNot() {
        YamlConfiguration badScheme = enabledLocal();
        badScheme.set("local.base-url", "ftp://127.0.0.1:28895/v1");
        assertFalse(ChatAiConfig.from(badScheme).enabled());

        YamlConfiguration withQuery = enabledLocal();
        withQuery.set("local.base-url", "http://127.0.0.1:28895/v1?key=secret");
        assertFalse(ChatAiConfig.from(withQuery).enabled());

        YamlConfiguration blankModel = enabledLocal();
        blankModel.set("local.model", "   ");
        assertFalse(ChatAiConfig.from(blankModel).enabled());

        YamlConfiguration inactiveGarbage = enabledLocal();
        inactiveGarbage.set("sarashina.base-url", "not a uri");
        inactiveGarbage.set("sarashina.model", "");
        assertTrue(
                ChatAiConfig.from(inactiveGarbage).enabled(),
                "inactive provider values are revalidated only when activated");
    }

    @Test
    void invalidEnvNameIsClearedAndDisables() {
        YamlConfiguration cfg = enabledLocal();
        // Looks like a secret value, not an environment-variable name: must never be stored.
        cfg.set("local.api-key-env", "sk-live-1234567890abcdef");
        ChatAiConfig parsed = ChatAiConfig.from(cfg);
        assertFalse(parsed.enabled());
        assertEquals("", parsed.activeApiKeyEnv());

        YamlConfiguration good = enabledLocal();
        good.set("local.api-key-env", "_FUGU_KEY2");
        assertTrue(ChatAiConfig.from(good).enabled());
        assertEquals("_FUGU_KEY2", ChatAiConfig.from(good).activeApiKeyEnv());
    }

    @Test
    void blankPersonaAndPolicyFallbackToDefaults() {
        YamlConfiguration cfg = enabledLocal();
        cfg.set("persona.default-name", "  ");
        cfg.set("persona.default-text", "");
        cfg.set("consent.policy-version", " ");
        ChatAiConfig parsed = ChatAiConfig.from(cfg);
        assertEquals(ChatAiConfig.DEFAULT_PERSONA_NAME, parsed.persona().defaultName());
        assertEquals(ChatAiConfig.DEFAULT_PERSONA_TEXT, parsed.persona().defaultText());
        assertEquals("v1", parsed.consent().policyVersion());
        assertTrue(parsed.enabled());
    }
}
