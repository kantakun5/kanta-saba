package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.ModelItemHint;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

class AgLocalChatClientPromptTest {

    @TempDir Path tempDir;

    private static AgLocalChatClient client() {
        return new AgLocalChatClient(URI.create("http://127.0.0.1:28895/v1"), "test-model");
    }

    private static AgLocalChatClient clientWithCliCatalog(List<ModelItemHint> catalog) {
        return new AgLocalChatClient(URI.create("http://127.0.0.1:28895/v1"), "test-model",
                AgLocalChatClient.defaultClient(), Duration.ofSeconds(10), System::nanoTime, null, catalog);
    }

    private static List<ModelItemHint> maxCatalog() {
        List<ModelItemHint> catalog = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            catalog.add(new ModelItemHint("fugu_raid:item" + i, "Item " + i, 0x102030 + i));
        }
        return catalog;
    }

    private static BlockGenDtos.GenerateRequest generateRequest(String prompt, BlockResolution res) {
        return new BlockGenDtos.GenerateRequest(
                "req-prompt-1", "draft-1", "playerkey123456", 0, prompt, res,
                AstTestFixtures.physics(), System.currentTimeMillis() + 60_000);
    }

    private static BlockGenDtos.GenerateRequest generateRequestWithCatalog(
            String prompt, BlockResolution res, List<ModelItemHint> catalog) {
        return new BlockGenDtos.GenerateRequest(
                "req-prompt-cat-1", "draft-1", "playerkey123456", 0, prompt, res,
                AstTestFixtures.physics(), System.currentTimeMillis() + 60_000, null, catalog);
    }

    private static BlockGenDtos.EditRequest editRequestWithCatalog(
            String baseJson, String revision, List<ModelItemHint> catalog) {
        return new BlockGenDtos.EditRequest(
                "req-edit-prompt-cat-1", "draft-1", "playerkey123456", 0,
                Sha256.hex(baseJson), baseJson, revision, BlockResolution.R16,
                System.currentTimeMillis() + 60_000, null, catalog);
    }

    private static void assertContainsAll(String prompt, String... needles) {
        for (String needle : needles) {
            assertTrue(prompt.contains(needle), "prompt must contain: " + needle);
        }
    }

    @Test
    void defaultAiModelIsHeliumMediumAndCliOverrideStillWorks() throws Exception {
        assertEquals("gemini-helium-medium", WorkerConfig.DEFAULT_AI_MODEL);
        WorkerConfig def = WorkerConfig.parse(new String[] {
                "--secret", "test-secret-123456789",
                "--work-dir", tempDir.resolve("w-default").toString()});
        assertEquals("gemini-helium-medium", def.aiModel());
        WorkerConfig overridden = WorkerConfig.parse(new String[] {
                "--secret", "test-secret-123456789",
                "--ai-model", "custom-model-x",
                "--work-dir", tempDir.resolve("w-override").toString()});
        assertEquals("custom-model-x", overridden.aiModel());
        assertFalse(def.toString().contains("test-secret-123456789"),
                "toString must never print the secret");
        assertTrue(def.toString().contains("gemini-helium-medium"));
    }

    @Test
    void generatePromptKeepsAllRequiredElementsWithin3500Chars() {
        String playerPrompt = "make a 4x2 black stainless desk";
        String prompt = client().buildGeneratePrompt(
                generateRequest(playerPrompt, BlockResolution.R16));

        // B-268d hi-def: catalog-free generate prompt measured 3463 chars for this R16 input (B-268c was 3426;
        // hi-def numbers/clauses add only ~37); <=3500 stays well under the B-268d 3900 ceiling (the 32-entry
        // catalog version measures 5621 <= 6000, see promptsWithMaxCatalogStayWithin6000Chars).
        assertTrue(prompt.length() <= 3500,
                "generate prompt must be <= 3500 chars, was " + prompt.length());
        assertTrue(prompt.length() >= 1000,
                "generate prompt should retain the full schema, was " + prompt.length());

        assertContainsAll(prompt,
                "JSON only", "no prose", "markdown",
                "Resolution edge: 16",
                "astVersion=1", "\"R16\"",
                // top-level keys, complete list (incl. effects, B-268)
                "astVersion", "footprint{widthCells,depthCells}", "resolution", "materials", "vertices", "polygons", "effects",
                // footprint decision example
                "4x2->widthCells=4,depthCells=2", "1..16",
                // coordinate system
                "1cell=16units", "origin=min corner", "+X width", "+Z depth", "+Y up",
                "widthCells*16", "0..128", "depthCells*16",
                // limits (materials 32 / effects 64, B-268)
                "3..1024", "1..2048", "materials 1..32", "0..32", "metallic/roughness 0..255", "effects 0..64",
                // vertices / polygons
                "vertices=[[x,y,z]", "reuse indices",
                "[i,j,k]", "[i,j,k,l]", "\"material\"", "distinct in-range", "non-degenerate",
                // materials (incl. emissive / itemId, B-268)
                "id,colorRgb required", "metallic(default 0)", "roughness(default 128)", "texture(default [])",
                "emissive(default 0),0..255", "itemId opt,catalog-only",
                "[a-z][a-z0-9_]{0,15}", "unique", "colorRgb 0..16777215",
                // texture ops: complete per-kind key lists
                "FILL:kind,colorRgb",
                "RECT:kind,x0,y0,x1,y1,colorRgb",
                "LINE:kind,x0,y0,x1,y1,colorRgb,thickness(optional,default 1)",
                "CHECKER:kind,x0,y0,x1,y1,cellSize,colorRgb,color2Rgb",
                "NOISE:kind,x0,y0,x1,y1,seed,colorRgb",
                "BORDER:kind,x0,y0,x1,y1,thickness,colorRgb",
                "GRADIENT:kind,x0,y0,x1,y1,colorRgb,color2Rgb",
                "PIXEL:kind,x0,y0,colorRgb",
                "0..edge-1", "unknown keys rejected", "Unknown keys forbidden everywhere",
                // effects (B-268): complete per-kind key lists, ranges, particle allow-list
                "BLINK:kind,materials,periodTicks,dutyPercent,phaseTicks(optional,default 0)",
                "periodTicks 2..200", "dutyPercent 1..99", "phaseTicks 0..periodTicks-1",
                "GLOW:kind,x,y,z,colorRgb,radius", "radius 1..64",
                "PARTICLE:kind,x,y,z,particleId,count,spread,periodTicks",
                "count 1..32", "spread 0..32",
                "minecraft:flame", "minecraft:crit", "minecraft:happy_villager", "minecraft:heart",
                "minecraft:glow", "minecraft:dust", "minecraft:smoke", "minecraft:note", "minecraft:end_rod",
                // catalog-free instruction
                "Item catalog: none", "Omit material itemId everywhere",
                // furniture shape guide (B-268c compressed wording)
                "parts not one block", "symmetric,base y=0",
                "desk top 1-2u@12-16u", "legs 2-3u/panels",
                "3-5 mats", "40-160 polys",
                // quality guide (B-268d hi-def: 300-700 total, leaf mass priority, single LED spiral, sized gifts/ornaments)
                "complex 300-700(leaf mass most polys)", "5-6 tiers+trunk",
                // B-268b/c quality directives (lightened): dimensions, moderate tiers, texture, light restraint;
                // no minimum main-structure polygon demand (round-1 ">=150" caused generation timeouts).
                "Dimensions strict", "3x3x6", "2x2x6", "96units", "cap128units", "x=16,z=16",
                "frustums/pyramids", "12-16 segments", "avoid single long spike",
                "leaves dark/mid/light #1E6B3A/#2F8F4E/#49A864", "#1E6B3A", "#2F8F4E", "#49A864",
                // B-268d leaf detail: hanging branch tips/tufts + per-material leaf spots (large NOISE/CHECKER still banned below)
                "per tier edge 12-16 hanging triangle branch tips/tufts", "2-3 greens alternating", "lower wider",
                "per leaf mat 12-20 small PIXEL/RECT spots", "same-green light/dark",
                "1 spiral", "18-24 emissive quads evenly spaced", "5 colours alternating", "3-5/colour", "total ~60 max", "no tiny boxes",
                "wire opt thin dark-green/gold strip", "never thick black cable",
                "touch leaf edge/surface", "≤2units", "no floating",
                "4-6 at base", "size8-12units", "front/sides visible", "not behind tree",
                "saturated red/gold/blue/green/purple/teal #C92A2A/#F2B705/#1C7ED6/#2F9E44/#7048E8/#0CA678",
                "#C92A2A", "#F2B705", "#1C7ED6", "#2F9E44", "#7048E8", "#0CA678",
                "ribbon cross gold/white/red", "gold/white bow(2-4 diagonal quads)",
                "FILL/GRADIENT", "never NOISE/CHECKER large/foliage",
                "thick 3D five-point star", "front/back+sides", "gold #FFD43B-#FFE066", "#FFD43B", "#FFE066",
                "emissive 255", "main GLOW radius 14-22", "inner radius 8-10", "no extra GLOW",
                "emissive>200 star only", "LED+BLINK",
                "Ornaments:10-12,dia 4-6units", "dia 4-6units", "16-24 polys", "rounded sphere/polyhedron", "outer silhouette",
                "staggered heights", "catalog colour brightened ~20-30%", "saturated keep hue/itemId", "emissive 110-170",
                "Snow opt", "#F2F6FA snow tufts", "upper edges", "Particles modest near star",
                // physical hints (all 7, fixture values)
                "renderLayer=SOLID", "lightLevel=0", "redstoneConductive=false",
                "toolKind=PICKAXE", "hardnessTier=NORMAL", "blastTier=NORMAL", "pistonPolicy=MOVABLE",
                // player prompt verbatim
                "Player prompt: " + playerPrompt);

        assertFalse(prompt.toLowerCase().contains("faces"), "legacy faces wording must be gone");
        assertFalse(prompt.contains("6\u9762"), "legacy 6-side wording must be gone");
        assertFalse(prompt.contains(">=150 polygons"),
                "legacy >=150 wording must stay gone; the hi-def target is the 300-700 range above");
        assertFalse(prompt.contains("150-400"), "B-268c poly range must be gone (now 300-700)");
    }

    @Test
    void generatePromptEmbedsRequestedResolution() {
        String prompt = client().buildGeneratePrompt(
                generateRequest("desk", BlockResolution.R32));
        assertTrue(prompt.contains("Resolution edge: 32"), prompt);
        assertTrue(prompt.contains("\"R32\""), prompt);
        assertTrue(prompt.length() <= 3500,
                "generate prompt must be <= 3500 chars, was " + prompt.length());
    }

    @Test
    void editPromptKeepsSchemaBaseJsonAndRevisionWithin3500CharsCatalogFree() {
        String baseJson = "{\"astVersion\":1,\"marker\":\"BASEJSONMARKER\"}";
        String revision = "make the legs blue REV1";
        BlockGenDtos.EditRequest request = new BlockGenDtos.EditRequest(
                "req-edit-prompt-1", "draft-1", "playerkey123456", 0,
                Sha256.hex(baseJson), baseJson, revision, BlockResolution.R16,
                System.currentTimeMillis() + 60_000);
        String prompt = client().buildEditPrompt(request);

        // B-268d hi-def: catalog-free edit prompt (stub base below) measured 3458 chars (B-268c was 3428;
        // hi-def numbers/clauses add only ~30); <=3500 matches generate and stays under the B-268d 3900 ceiling.
        assertTrue(prompt.length() <= 3500,
                "edit prompt (stub base, no catalog) must be <= 3500 chars, was " + prompt.length());
        assertContainsAll(prompt,
                baseJson,
                "Base model JSON: ",
                "Revision instruction: " + revision,
                "Resolution edge: 16",
                "\"R16\"", "(fixed)",
                "COMPLETE revised", "astVersion=1",
                "astVersion", "footprint{widthCells,depthCells}", "resolution", "materials", "vertices", "polygons", "effects",
                "widthCells*16", "0..128", "depthCells*16",
                "3..1024", "1..2048", "materials 1..32", "effects 0..64", "0..32", "metallic/roughness 0..255",
                "metallic(default 0)", "roughness(default 128)", "texture(default [])", "emissive(default 0;0..255)",
                "[a-z][a-z0-9_]{0,15}", "colorRgb 0..16777215",
                "FILL:kind,colorRgb", "CHECKER:kind,x0,y0,x1,y1,cellSize,colorRgb,color2Rgb",
                "PIXEL:kind,x0,y0,colorRgb", "0..edge-1",
                "BLINK:kind,materials,periodTicks,dutyPercent,phaseTicks",
                "GLOW:kind,x,y,z,colorRgb,radius",
                "PARTICLE:kind,x,y,z,particleId,count,spread,periodTicks",
                "minecraft:flame", "minecraft:end_rod", "radius 1..64", "count 1..32", "spread 0..32",
                "Item catalog: none", "Omit material itemId everywhere",
                "complex 300-700(max2048,leaf mass most)",
                // B-268d hi-def quality directives (concise edit version of the generate guide)
                "3x3x6", "2x2x6", "96units", "x=16,z=16", "never exceed 128units",
                "5-6 layered tiers+trunk", "12-16 segments", "avoid single long spike",
                "leaves dark/mid/light #1E6B3A/#2F8F4E/#49A864", "#1E6B3A", "#2F8F4E", "#49A864",
                "each tier edge 12-16 hanging triangle branch tips/tufts", "2-3 greens alternating", "lower wider",
                "per leaf mat 12-20 small PIXEL/RECT spots", "same-green light/dark",
                "1 spiral strand", "18-24 emissive quads evenly spaced", "5 colours alternating", "3-5/colour", "total ~60", "no tiny boxes",
                "wire opt thin dark-green/gold strip", "never thick black cable",
                "touch leaf edge/surface", "≤2units", "no floating",
                "Ornaments:10-12,dia 4-6units", "dia 4-6units", "16-24 polys", "rounded sphere/polyhedron", "outer silhouette hanging",
                "staggered heights", "catalog colour brightened ~20-30%", "saturated keep hue/itemId", "emissive 110-170", "4-6 base",
                "size8-12units", "front/sides visible", "not behind tree",
                "saturated red/gold/blue/green/purple/teal #C92A2A/#F2B705/#1C7ED6/#2F9E44/#7048E8/#0CA678",
                "#C92A2A", "#F2B705", "#1C7ED6", "#2F9E44", "#7048E8", "#0CA678",
                "ribbon cross gold/white/red", "gold/white bow(2-4 diagonal quads)",
                "thick 3D five-point star", "front/back+sides", "gold #FFD43B-#FFE066", "#FFD43B", "#FFE066",
                "FILL/GRADIENT", "no NOISE/CHECKER",
                "emissive 255", "radius 14-22", "inner radius 8-10", "no extra GLOW",
                "emissive>200 star only", "LED+BLINK", "Snow opt", "#F2F6FA snow tufts", "upper edges", "Particles modest near star",
                "unknown keys rejected", "Unknown keys forbidden everywhere",
                "return complete model",
                // concise furniture guide
                "parts not one block", "symmetric,base y=0", "desk top 1-2u@12-16u", "legs 2-3u/panels",
                "3-5 mats", "40-160 polys");

        assertFalse(prompt.toLowerCase().contains("faces"), "legacy faces wording must be gone");
        assertFalse(prompt.contains("6\u9762"), "legacy 6-side wording must be gone");
        assertFalse(prompt.contains(">=150 polygons"),
                "legacy >=150 wording must stay gone; the hi-def target is the 300-700 range above");
        assertFalse(prompt.contains("150-400"), "B-268c poly range must be gone (now 300-700)");
    }

    // ----- B-268: item catalog in prompts -----

    private static final ModelItemHint RUBY = new ModelItemHint("fugu_raid:ruby_orb", "Ruby Orb", 0xFF0000);
    private static final ModelItemHint LENS = new ModelItemHint("fugu_raid:lens", "Abyssal Lens", 0xA1B2C3);

    @Test
    void generatePromptListsRequestCatalogRowsAndRules() {
        String prompt = client().buildGeneratePrompt(generateRequestWithCatalog(
                "christmas tree", BlockResolution.R16, List.of(RUBY, LENS)));
        assertContainsAll(prompt,
                "- \"fugu_raid:ruby_orb\" | \"Ruby Orb\" | #FF0000 (colorRgb=16711680)",
                "- \"fugu_raid:lens\" | \"Abyssal Lens\" | #A1B2C3 (colorRgb=10597059)",
                "only these ids may be used as material itemId",
                "itemId values outside this catalog are forbidden",
                "colorRgb close to its colour");
        assertFalse(prompt.contains("Item catalog: none"));
        assertFalse(prompt.toLowerCase().contains("faces"));
    }

    @Test
    void effectiveCatalogPrefersRequestThenCliDefaultThenEmpty() {
        AgLocalChatClient cliClient = clientWithCliCatalog(List.of(RUBY));
        assertEquals(List.of(RUBY), cliClient.defaultItemCatalog());
        assertEquals(List.of(LENS), cliClient.effectiveItemCatalog(List.of(LENS)), "request catalog wins");
        assertEquals(List.of(RUBY), cliClient.effectiveItemCatalog(List.of()), "empty request falls back to CLI");
        assertEquals(List.of(), client().effectiveItemCatalog(List.of()), "no catalog anywhere stays empty");
        assertEquals(List.of(), client().defaultItemCatalog(), "legacy test constructors default to empty catalog");

        // Prompt-level fallback: CLI rows appear when the request catalog is empty.
        String fallback = cliClient.buildGeneratePrompt(generateRequest("tree", BlockResolution.R16));
        assertTrue(fallback.contains("- \"fugu_raid:ruby_orb\" | \"Ruby Orb\" | #FF0000 (colorRgb=16711680)"), fallback);
        // Prompt-level priority: request rows replace CLI rows entirely.
        String requestLevel = cliClient.buildGeneratePrompt(generateRequestWithCatalog(
                "tree", BlockResolution.R16, List.of(LENS)));
        assertTrue(requestLevel.contains("\"fugu_raid:lens\""), requestLevel);
        assertFalse(requestLevel.contains("fugu_raid:ruby_orb"), "CLI rows must not appear when request catalog wins");
    }

    @Test
    void editPromptListsEffectiveCatalogRows() {
        String baseJson = "{\"astVersion\":1}";
        String prompt = client().buildEditPrompt(editRequestWithCatalog(baseJson, "add ornaments", List.of(RUBY)));
        assertContainsAll(prompt,
                "- \"fugu_raid:ruby_orb\" | \"Ruby Orb\" | #FF0000 (colorRgb=16711680)",
                "only these ids may be used as material itemId",
                "Base model JSON: " + baseJson,
                "Revision instruction: add ornaments");
        String cliFallback = clientWithCliCatalog(List.of(LENS))
                .buildEditPrompt(editRequestWithCatalog(baseJson, "rev", List.of()));
        assertTrue(cliFallback.contains("- \"fugu_raid:lens\""), cliFallback);
    }

    @Test
    void promptsWithMaxCatalogStayWithin6000Chars() {
        String generate = client().buildGeneratePrompt(generateRequestWithCatalog(
                "christmas tree", BlockResolution.R16, maxCatalog()));
        assertTrue(generate.length() <= 6000,
                "generate prompt with 32 catalog entries must be <= 6000 chars, was " + generate.length());
        assertTrue(generate.contains("- \"fugu_raid:item31\" | \"Item 31\""), generate);
        assertFalse(generate.toLowerCase().contains("faces"));

        String edit = client().buildEditPrompt(editRequestWithCatalog(
                "{\"astVersion\":1}", "add ornaments", maxCatalog()));
        assertTrue(edit.length() <= 6000,
                "edit prompt with 32 catalog entries must be <= 6000 chars, was " + edit.length());
    }

    @Test
    void configConstructorClientCarriesCatalogIntoPrompt() {
        WorkerConfig config = new WorkerConfig("127.0.0.1", 0, "test-secret-123456789",
                URI.create("http://127.0.0.1:28895/v1"), "test-model",
                tempDir.resolve("w-prompt-cat"), false, false, null, List.of(RUBY));
        String prompt = new AgLocalChatClient(config).buildGeneratePrompt(
                generateRequest("tree", BlockResolution.R16));
        assertTrue(prompt.contains("- \"fugu_raid:ruby_orb\""), prompt);
    }

    @Test
    void catalogNameBackslashAndQuoteAreEscapedInGenerateAndEditPrompts() {
        // Actual name characters: A " B \ C | D
        ModelItemHint tricky = new ModelItemHint("fugu_raid:tricky", "A\"B\\C|D", 0xFF0000);
        List<ModelItemHint> catalog = List.of(tricky, RUBY);
        // Expected rendered name inside the quotes: A \" B \\ C | D
        String expectedRow = "- \"fugu_raid:tricky\" | \"A\\\"B\\\\C|D\" | #FF0000 (colorRgb=16711680)";
        String ordinaryRow = "- \"fugu_raid:ruby_orb\" | \"Ruby Orb\" | #FF0000 (colorRgb=16711680)";

        String generate = client().buildGeneratePrompt(
                generateRequestWithCatalog("tree", BlockResolution.R16, catalog));
        assertTrue(generate.contains(expectedRow), generate);
        assertTrue(generate.contains(ordinaryRow), "ordinary names render unchanged: " + generate);
        assertFalse(generate.contains("\"A\"B"), "a raw quote must not close the name field: " + generate);
        assertFalse(generate.contains("A\"B\\C|D"), "the name must not appear unescaped: " + generate);
        assertEquals(expectedRow, generate.lines()
                .filter(line -> line.contains("fugu_raid:tricky")).findFirst().orElseThrow());

        String edit = client().buildEditPrompt(
                editRequestWithCatalog("{\"astVersion\":1}", "rev", catalog));
        assertTrue(edit.contains(expectedRow), edit);
        assertTrue(edit.contains(ordinaryRow), "ordinary names render unchanged: " + edit);
        assertFalse(edit.contains("\"A\"B"), "a raw quote must not close the name field: " + edit);
        assertEquals(expectedRow, edit.lines()
                .filter(line -> line.contains("fugu_raid:tricky")).findFirst().orElseThrow());
    }
}
