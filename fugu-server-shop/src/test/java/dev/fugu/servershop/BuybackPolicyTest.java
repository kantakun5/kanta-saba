package dev.fugu.servershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/**
 * B-132 conformance tests. Both plugins ship the same {@code buyback-policy.yml} (copied from
 * {@code distribution/config/buyback-policy.yml}) and run this same table, so a drift in one
 * copy of {@link BuybackPolicy} fails that module's test.
 */
class BuybackPolicyTest {
    private static final String RESOURCE = BuybackPolicy.RESOURCE;

    @Test
    void bundledPolicyDeniesOnlyTheApprovedFour() {
        BuybackPolicy policy = loadBundled();

        assertFalse(policy.isFailClosed());
        assertTrue(policy.denies("SNOWBALL"));
        assertTrue(policy.denies("SNOW"));
        assertTrue(policy.denies("ICE"));
        assertTrue(policy.denies("ENCHANTED_BOOK"));
        assertEquals(4, policy.denyExact().size(), "shipped policy must deny exactly 4 materials");

        // Not approved in the 2026-11-14 decision: must stay sellable.
        for (String allowed :
                List.of(
                        "OAK_LEAVES",
                        "SHORT_GRASS",
                        "DANDELION",
                        "WATER_BUCKET",
                        "MILK_BUCKET",
                        "WHITE_BUNDLE",
                        "SHULKER_BOX",
                        "POTION",
                        "SPLASH_POTION",
                        "LINGERING_POTION",
                        "TIPPED_ARROW",
                        "DIRT_PATH",
                        "FARMLAND",
                        "MYCELIUM",
                        "PODZOL",
                        "ROOTED_DIRT",
                        "AMETHYST_SHARD",
                        "AMETHYST_CLUSTER",
                        "COOKED_COD",
                        "COOKED_SALMON",
                        "SUSPICIOUS_STEW",
                        "YELLOW_BED",
                        "ORANGE_BANNER",
                        "HONEY_BOTTLE",
                        "HONEYCOMB",
                        "POINTED_DRIPSTONE",
                        "RESIN_CLUMP",
                        "SHROOMLIGHT",
                        "VINE",
                        "GLOW_LICHEN",
                        "APPLE")) {
            assertTrue(policy.allows(allowed), allowed + " must stay sellable");
        }

        // Items that must keep working because they are the intended income / bag path.
        for (String allowed :
                List.of(
                        "SNOW_BLOCK",
                        "BUCKET",
                        "BUNDLE",
                        "SHULKER_SHELL",
                        "DIRT",
                        "COBBLESTONE",
                        "OAK_LOG",
                        "WHEAT",
                        "DIAMOND",
                        "IRON_INGOT",
                        "LEATHER",
                        "ELYTRA")) {
            assertTrue(policy.allows(allowed), allowed + " must stay sellable");
        }
    }

    @Test
    void conformanceTableInThePolicyFilePasses() {
        YamlConfiguration yaml = bundledYaml();
        List<String> deny = new ArrayList<>(yaml.getStringList("conformance.deny"));
        List<String> allow = new ArrayList<>(yaml.getStringList("conformance.allow"));
        assertFalse(deny.isEmpty(), "conformance.deny must not be empty");
        assertFalse(allow.isEmpty(), "conformance.allow must not be empty");

        BuybackPolicy policy = loadBundled();
        for (String name : deny) {
            assertTrue(policy.denies(name), "conformance.deny expects a refusal for " + name);
        }
        for (String name : allow) {
            assertTrue(policy.allows(name), "conformance.allow expects a sale for " + name);
        }
    }

    @Test
    void missingPolicyFailsClosed() {
        BuybackPolicy policy = BuybackPolicy.load(null, message -> {});
        assertTrue(policy.isFailClosed());
        assertTrue(policy.denies("DIRT"));
        assertTrue(policy.denies("SNOWBALL"));
    }

    @Test
    void brokenPolicyFailsClosed() {
        List<String> broken =
                List.of(
                        "",
                        "   ",
                        "version: 1",
                        "mode: nonsense\ndeny-exact:\n  - SNOWBALL\n",
                        "mode: denylist\n",
                        "mode: denylist\ndeny-exact: []\n",
                        "mode: allowlist\n",
                        "[[[ not yaml");
        for (String text : broken) {
            BuybackPolicy policy = BuybackPolicy.parse(text, message -> {});
            assertTrue(policy.isFailClosed(), "expected fail-closed for: " + text);
            assertTrue(policy.denies("COBBLESTONE"), "expected fail-closed for: " + text);
        }
    }

    @Test
    void exactNamesAreNormalized() {
        BuybackPolicy policy =
                BuybackPolicy.parse(
                        "mode: denylist\ndeny-exact:\n  - snowball\n  - '  Ice  '\n", message -> {});
        assertFalse(policy.isFailClosed());
        assertTrue(policy.denies("SNOWBALL"));
        assertTrue(policy.denies("snowball"));
        assertTrue(policy.denies("ICE"));
        assertTrue(policy.allows("SNOW_BLOCK"));
        assertFalse(policy.allows(null));
        assertFalse(policy.allows("  "));
    }

    @Test
    void denySuffixMatchesOnlyTheSuffix() {
        BuybackPolicy policy =
                BuybackPolicy.parse(
                        "mode: denylist\ndeny-suffix:\n  - _LEAVES\n  - _BUCKET\n", message -> {});
        assertFalse(policy.isFailClosed());
        assertTrue(policy.denies("OAK_LEAVES"));
        assertTrue(policy.denies("PALE_OAK_LEAVES"));
        assertTrue(policy.denies("WATER_BUCKET"));
        assertTrue(policy.allows("BUCKET"), "empty BUCKET must not match _BUCKET");
        assertTrue(policy.allows("BUNDLE"));
        assertTrue(policy.allows("DIRT"));
    }

    @Test
    void allowlistModeAllowsOnlyListedMaterials() {
        BuybackPolicy policy =
                BuybackPolicy.parse(
                        "mode: allowlist\nallow-exact:\n  - COBBLESTONE\n  - DIAMOND\n",
                        message -> {});
        assertFalse(policy.isFailClosed());
        assertTrue(policy.allows("COBBLESTONE"));
        assertTrue(policy.allows("DIAMOND"));
        assertTrue(policy.denies("DIRT"));
        assertTrue(policy.denies("SNOWBALL"));
    }

    @Test
    void describeIsNotEmpty() {
        assertTrue(loadBundled().describe().contains("denylist"));
        assertTrue(BuybackPolicy.failClosed().describe().contains("fail-closed"));
    }

    private static BuybackPolicy loadBundled() {
        try (InputStream in = resource()) {
            return BuybackPolicy.load(in, message -> {});
        } catch (java.io.IOException ex) {
            throw new AssertionError("cannot close policy resource", ex);
        }
    }

    private static YamlConfiguration bundledYaml() {
        try (InputStream in = resource()) {
            return YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(in, "UTF-8"));
        } catch (java.io.IOException ex) {
            throw new AssertionError("cannot close policy resource", ex);
        }
    }

    private static InputStream resource() {
        InputStream in = BuybackPolicyTest.class.getClassLoader().getResourceAsStream(RESOURCE);
        if (in == null) {
            throw new AssertionError("missing test resource " + RESOURCE);
        }
        return in;
    }
}
