package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockGenEffort;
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

    private static AgLocalChatClient clientWithDefaultEffort(BlockGenEffort defaultEffort) {
        return new AgLocalChatClient(URI.create("http://127.0.0.1:28895/v1"), "test-model",
                AgLocalChatClient.defaultClient(), Duration.ofSeconds(10), System::nanoTime, defaultEffort, List.of());
    }

    private static BlockGenDtos.GenerateRequest generateRequestWithEffort(
            String prompt, BlockResolution res, BlockGenEffort effort) {
        return new BlockGenDtos.GenerateRequest(
                "req-prompt-effort-1", "draft-1", "playerkey123456", 0, prompt, res,
                AstTestFixtures.physics(), System.currentTimeMillis() + 600_000, effort, List.of());
    }

    private static BlockGenDtos.GenerateRequest generateRequestWithEffortAndCatalog(
            String prompt, BlockResolution res, BlockGenEffort effort, List<ModelItemHint> catalog) {
        return new BlockGenDtos.GenerateRequest(
                "req-prompt-effort-cat-1", "draft-1", "playerkey123456", 0, prompt, res,
                AstTestFixtures.physics(), System.currentTimeMillis() + 600_000, effort, catalog);
    }

    private static BlockGenDtos.EditRequest editRequestWithEffortAndCatalog(
            String baseJson, String revision, BlockGenEffort effort, List<ModelItemHint> catalog) {
        return new BlockGenDtos.EditRequest(
                "req-edit-effort-cat-1", "draft-1", "playerkey123456", 0,
                Sha256.hex(baseJson), baseJson, revision, BlockResolution.R16,
                System.currentTimeMillis() + 600_000, effort, catalog);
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

        // B-268e追加: MEDIUM lightened (lower-end steering + compressed wording); catalog-free generate
        // prompt measured 3241 chars for this R16 input ("christmas tree" input measures 3224), so the
        // tightened <=3300 cap holds (~3200 goal; 32-entry catalog version <=6000, see below).
        assertTrue(prompt.length() <= 3300,
                "generate prompt must be <= 3300 chars, was " + prompt.length());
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
                // B-268e MEDIUM speed profile (default/null): approved ranges kept, but lower-end steering
                // (B-268e追加: real-AI MEDIUM timed out at 90s, so guidance aims at ~150-200 polys / typical
                // low values while the 150-350 / 4-5x8-10 / 8-10 / 6-8 / 12-16 / 4-5 ranges stay intact)
                "complex 150-350 polys(leaf mass most)", "aim lower end ~150-200",
                "keep it simple,reuse vertices", "no extra details beyond listed", "prefer fewer parts",
                "Typical:4 tiers x8", "branch tips 8/tier", "ornaments 6,LED 12,gifts 4",
                "4-5 tiers+trunk",
                // dimensions / tiers / texture / light restraint (no minimum main-structure polygon demand);
                // speed profile keeps tiers, segments, branch tufts and leaf spots light for the 90s budget.
                "Dimensions strict", "3x3x6", "2x2x6", "96units", "cap128units", "x=16,z=16",
                "frustums/pyramids", "8-10 segments/tier",
                "leaves dark/mid/light #1E6B3A/#2F8F4E/#49A864", "#1E6B3A", "#2F8F4E", "#49A864",
                // leaf detail (speed allocation): branch tips/tufts + optional per-material leaf spots
                "branch tips/tufts 8-10/tier",
                "per leaf mat 6-10 small optional PIXEL/RECT spots",
                "1 spiral", "12-16 emissive quads", "5 colours alternating",
                "wire opt thin dark-green/gold", "never thick black cable",
                "touch leaf edge/surface", "≤2units", "no floating",
                "4-5 at base", "size8-11units",
                "saturated #C92A2A/#F2B705/#1C7ED6/#2F9E44/#7048E8/#0CA678",
                "#C92A2A", "#F2B705", "#1C7ED6", "#2F9E44", "#7048E8", "#0CA678",
                "ribbon cross gold/white/red", "+simple bow",
                "FILL/GRADIENT", "never NOISE/CHECKER large/foliage",
                "thick 3D five-point star", "front/back+sides", "gold #FFD43B-#FFE066", "#FFD43B", "#FFE066",
                "emissive 255", "main GLOW radius 14-22", "inner 8-10 only", "no extra GLOW",
                "emissive>200 star only", "LED+BLINK",
                "Ornaments:6-8,dia 3-5units", "dia 3-5units", "12-20 polys", "sphere/polyhedron", "outer silhouette",
                "catalog colour brightened ~20-30%", "keep hue/itemId", "emissive 110-160",
                "Snow none",
                // physical hints (all 7, fixture values)
                "renderLayer=SOLID", "lightLevel=0", "redstoneConductive=false",
                "toolKind=PICKAXE", "hardnessTier=NORMAL", "blastTier=NORMAL", "pistonPolicy=MOVABLE",
                // player prompt verbatim
                "Player prompt: " + playerPrompt);

        assertFalse(prompt.toLowerCase().contains("faces"), "legacy faces wording must be gone");
        assertFalse(prompt.contains("6\u9762"), "legacy 6-side wording must be gone");
        assertFalse(prompt.contains(">=150 polygons"),
                "legacy >=150 wording must stay gone; the MEDIUM speed target is the 150-350 range above");
        assertFalse(prompt.contains("150-400"), "B-268c poly range must be gone");
        assertFalse(prompt.contains("300-700"), "B-268d common hi-def range must be gone (effort-split profiles)");
        assertFalse(prompt.contains("500-900"), "HIGH quality range must not leak into the MEDIUM speed profile");
        assertFalse(prompt.contains("#F2F6FA"), "MEDIUM speed profile is snow-free");
        assertFalse(prompt.contains("hanging string"), "HIGH ornament detail must not leak into MEDIUM");
        assertFalse(prompt.contains("hanging ribbon tails"), "HIGH ribbon tails must not leak into MEDIUM");
        assertFalse(prompt.contains("snow caps"), "HIGH snow caps must not leak into MEDIUM");
        assertFalse(prompt.contains("radiating ridges"), "HIGH star ridges must not leak into MEDIUM");
        assertFalse(prompt.contains("bevel"), "HIGH star bevel must not leak into MEDIUM");
        assertFalse(prompt.contains("24-32"), "HIGH LED range must not leak into MEDIUM");
    }

    @Test
    void generatePromptEmbedsRequestedResolution() {
        String prompt = client().buildGeneratePrompt(
                generateRequest("desk", BlockResolution.R32));
        assertTrue(prompt.contains("Resolution edge: 32"), prompt);
        assertTrue(prompt.contains("\"R32\""), prompt);
        // B-268e追加: measured 3214 chars for this desk/R32 MEDIUM input (cap <=3300, see above).
        assertTrue(prompt.length() <= 3300,
                "generate prompt must be <= 3300 chars, was " + prompt.length());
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

        // B-268e追加: MEDIUM lightened; catalog-free edit prompt measured 3289 chars for this stub-base
        // input, so the tightened <=3300 cap matches generate (~3200 goal).
        assertTrue(prompt.length() <= 3300,
                "edit prompt (stub base, no catalog) must be <= 3300 chars, was " + prompt.length());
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
                "complex 150-350 polys(max2048,leaf mass most)",
                // B-268e追加 MEDIUM lower-end steering (concise edit version of the generate guide)
                "aim lower end ~150-200", "keep it simple,reuse vertices",
                "no extra details beyond listed", "prefer fewer parts",
                "Typical:4 tiers x8", "branch tips 8/tier", "ornaments 6,LED 12,gifts 4",
                // B-268e MEDIUM speed directives (concise edit version of the generate guide)
                "3x3x6", "2x2x6", "96units", "x=16,z=16", "never exceed 128units",
                "4-5 tiers+trunk", "8-10 segments/tier",
                "leaves dark/mid/light #1E6B3A/#2F8F4E/#49A864", "#1E6B3A", "#2F8F4E", "#49A864",
                "branch tips/tufts 8-10/tier",
                "per leaf mat 6-10 small optional PIXEL/RECT spots",
                "1 spiral strand", "12-16 emissive quads", "5 colours alternating",
                "wire opt thin dark-green/gold", "never thick black cable",
                "touch leaf edge/surface", "≤2units", "no floating",
                "Ornaments:6-8,dia 3-5units", "dia 3-5units", "12-20 polys", "sphere/polyhedron", "outer silhouette hanging",
                "catalog colour brightened ~20-30%", "keep hue/itemId", "emissive 110-160", "4-5 base",
                "size8-11units",
                "saturated #C92A2A/#F2B705/#1C7ED6/#2F9E44/#7048E8/#0CA678",
                "#C92A2A", "#F2B705", "#1C7ED6", "#2F9E44", "#7048E8", "#0CA678",
                "ribbon cross gold/white/red", "+simple bow",
                "thick 3D five-point star", "front/back+sides", "gold #FFD43B-#FFE066", "#FFD43B", "#FFE066",
                "FILL/GRADIENT", "no NOISE/CHECKER",
                "emissive 255", "radius 14-22", "inner 8-10 only", "no extra GLOW",
                "emissive>200 star only", "LED+BLINK", "Snow none",
                "unknown keys rejected", "Unknown keys forbidden everywhere",
                "return complete model",
                // concise furniture guide
                "parts not one block", "symmetric,base y=0", "desk top 1-2u@12-16u", "legs 2-3u/panels",
                "3-5 mats", "40-160 polys");

        assertFalse(prompt.toLowerCase().contains("faces"), "legacy faces wording must be gone");
        assertFalse(prompt.contains("6\u9762"), "legacy 6-side wording must be gone");
        assertFalse(prompt.contains(">=150 polygons"),
                "legacy >=150 wording must stay gone; the MEDIUM speed target is the 150-350 range above");
        assertFalse(prompt.contains("150-400"), "B-268c poly range must be gone");
        assertFalse(prompt.contains("300-700"), "B-268d common hi-def range must be gone (effort-split profiles)");
        assertFalse(prompt.contains("500-900"), "HIGH quality range must not leak into the MEDIUM speed profile");
        assertFalse(prompt.contains("#F2F6FA"), "MEDIUM speed profile is snow-free");
        assertFalse(prompt.contains("hanging string"), "HIGH ornament detail must not leak into MEDIUM");
        assertFalse(prompt.contains("hanging ribbon tails"), "HIGH ribbon tails must not leak into MEDIUM");
        assertFalse(prompt.contains("snow caps"), "HIGH snow caps must not leak into MEDIUM");
        assertFalse(prompt.contains("radiating ridges"), "HIGH star ridges must not leak into MEDIUM");
        assertFalse(prompt.contains("bevel"), "HIGH star bevel must not leak into MEDIUM");
        assertFalse(prompt.contains("24-32"), "HIGH LED range must not leak into MEDIUM");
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
        // B-268e追加 MEDIUM (default) lightened: 32-entry catalog versions measured gen 5399 / edit 5428 (<=6000).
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

    // ----- B-268e: effort-split prompt profiles (LOW fast/simple, HIGH/XHIGH quality) -----
    // Measured prompt lengths (B-268e追加, consistent inputs: generate "christmas tree"/R16,
    // edit base {"astVersion":1} + revision "rev"; 32-entry catalog adds 2175 chars):
    // LOW gen 3350 / edit 3357 (32cat 5525/5532), MEDIUM gen 3224 / edit 3243 (32cat 5399/5418),
    // HIGH=XHIGH gen 3648 / edit 3654 (32cat 5823/5829). MEDIUM is lightened to ~3200 chars
    // (cap <=3300/<=6000); HIGH unchanged within <=4300/<=6500 budgets; per-test inputs below
    // shift these only by the input length delta.

    @Test
    void lowEffortGenerateAndEditUseFastLightProfile() {
        String generate = client().buildGeneratePrompt(
                generateRequestWithEffort("christmas tree", BlockResolution.R16, BlockGenEffort.LOW));
        assertContainsAll(generate,
                "complex 80-250 polys(leaf mass most)", "3-4 tiers+trunk", "6-8 segments/tier",
                "per tier edge 6-8 hanging triangle branch tips/tufts",
                "per leaf mat 4-8 small PIXEL/RECT spots",
                "8-12 emissive quads", "Ornaments:4-6", "dia 3-4units", "8-16 polys", "simple polyhedron",
                "emissive 100-140", "Gifts:3-4 at base", "size8-10units", "Snow none",
                "leaves dark/mid/light #1E6B3A/#2F8F4E/#49A864",
                "saturated red/gold/blue/green/purple/teal #C92A2A/#F2B705/#1C7ED6/#2F9E44/#7048E8/#0CA678",
                "thick 3D five-point star", "gold #FFD43B-#FFE066", "main GLOW radius 14-22",
                "Unknown keys forbidden everywhere", "Item catalog: none");
        assertFalse(generate.contains("150-350"), "MEDIUM range must not leak into LOW");
        assertFalse(generate.contains("500-900"), "HIGH range must not leak into LOW");
        assertFalse(generate.contains("#F2F6FA"), "LOW profile is snow-free");
        assertTrue(generate.length() <= 3500,
                "LOW generate prompt must stay <= 3500 chars, was " + generate.length());

        String edit = client().buildEditPrompt(editRequestWithEffortAndCatalog(
                "{\"astVersion\":1}", "simplify", BlockGenEffort.LOW, List.of()));
        assertContainsAll(edit,
                "complex 80-250 polys(max2048,leaf mass most)", "3-4 tiers+trunk", "6-8 segments/tier",
                "each tier edge 6-8 hanging triangle branch tips/tufts",
                "per leaf mat 4-8 small PIXEL/RECT spots",
                "8-12 emissive quads", "Ornaments:4-6", "8-16 polys", "simple polyhedron",
                "Gifts:3-4 base", "size8-10units", "Snow none",
                "thick 3D five-point star", "radius 14-22", "Unknown keys forbidden everywhere");
        assertFalse(edit.contains("500-900"), "HIGH range must not leak into LOW edit");
        assertFalse(edit.contains("#F2F6FA"), "LOW edit profile is snow-free");
        assertTrue(edit.length() <= 3500,
                "LOW edit prompt must stay <= 3500 chars, was " + edit.length());
    }

    @Test
    void highEffortGenerateUsesQualityProfile() {
        String prompt = client().buildGeneratePrompt(
                generateRequestWithEffort("christmas tree", BlockResolution.R16, BlockGenEffort.HIGH));
        assertContainsAll(prompt,
                "complex 500-900 polys(leaf mass most)", "6-7 tiers+trunk", "14-20 segments/tier",
                "each tier edge 16-24 hanging triangle branch tips/tufts", "overlapping",
                "per leaf mat 16-24 small PIXEL/RECT spots", "same-green light/dark",
                "never NOISE/CHECKER large/foliage",
                "24-32 emissive quads", "5-6 colours alternating",
                "continuous thin gold/dark-green wire", "never thick black cable", "total ~80 polys max", "no tiny boxes",
                "Ornaments:12-16", "dia 4-7units", "16-32 polys", "sphere/teardrop/polyhedron/star",
                "hanging string", "~2 polys", "staggered heights", "size varied",
                "catalog colour brightened 25-35%", "keep hue/itemId", "emissive 120-180",
                "Gifts:5-7 at base", "size9-14units", "2 hanging ribbon tails",
                "ribbon cross gold/white/red", "gold/white bow(2-4 diagonal quads)",
                "Snow:few #F2F6FA snow caps on upper branch tips",
                "thick 3D five-point star", "inner bevel faces/radiating ridges",
                "gold #FFD43B-#FFE066", "emissive 255", "main GLOW radius 14-24", "inner radius 8-10", "no extra GLOW",
                "leaves dark/mid/light #1E6B3A/#2F8F4E/#49A864",
                "saturated red/gold/blue/green/purple/teal #C92A2A/#F2B705/#1C7ED6/#2F9E44/#7048E8/#0CA678",
                "Dimensions strict", "3x3x6", "2x2x6", "96units", "cap128units",
                "touch leaf edge/surface", "≤2units", "no floating",
                "Unknown keys forbidden everywhere", "Item catalog: none",
                "minecraft:flame", "minecraft:end_rod");
        assertFalse(prompt.contains("150-350"), "MEDIUM speed range must not leak into HIGH");
        assertFalse(prompt.contains("Snow none"), "HIGH profile has snow caps, not snow-free");
        assertFalse(prompt.contains("300-700"), "B-268d common range must be gone");
        // Measured 3648 chars for this input (B-268e HIGH budget <=4300, ample margin).
        assertTrue(prompt.length() <= 4300,
                "HIGH generate prompt must be <= 4300 chars, was " + prompt.length());
    }

    @Test
    void highAndXhighEditUseQualityProfile() {
        for (BlockGenEffort effort : new BlockGenEffort[] {BlockGenEffort.HIGH, BlockGenEffort.XHIGH}) {
            String prompt = client().buildEditPrompt(editRequestWithEffortAndCatalog(
                    "{\"astVersion\":1}", "add detail", effort, List.of()));
            assertContainsAll(prompt,
                    "complex 500-900 polys(max2048,leaf mass most)", "6-7 tiers+trunk", "14-20 segments/tier",
                    "each tier edge 16-24 hanging triangle branch tips/tufts",
                    "per leaf mat 16-24 small PIXEL/RECT spots",
                    "24-32 emissive quads", "5-6 colours alternating",
                    "continuous thin gold/dark-green wire", "total ~80 polys max",
                    "Ornaments:12-16", "dia 4-7units", "16-32 polys", "sphere/teardrop/polyhedron/star",
                    "hanging string", "brightened 25-35%", "emissive 120-180",
                    "Gifts:5-7 base", "size9-14units", "2 hanging ribbon tails",
                    "Snow:few #F2F6FA snow caps on upper branch tips",
                    "thick 3D five-point star", "inner bevel faces/radiating ridges",
                    "main GLOW radius 14-24", "inner radius 8-10",
                    "leaves dark/mid/light #1E6B3A/#2F8F4E/#49A864",
                    "Unknown keys forbidden everywhere", "return complete model");
            assertFalse(prompt.contains("150-350"), effort + ": MEDIUM speed range must not leak into HIGH edit");
            assertFalse(prompt.contains("Snow none"), effort + ": HIGH edit has snow caps");
            // Measured 3661 chars for this input (rev "add detail"; B-268e HIGH budget <=4300).
            assertTrue(prompt.length() <= 4300,
                    effort + " edit prompt must be <= 4300 chars, was " + prompt.length());
        }
        // XHIGH uses the same quality profile as HIGH (generate side too).
        String xhighGenerate = client().buildGeneratePrompt(
                generateRequestWithEffort("christmas tree", BlockResolution.R16, BlockGenEffort.XHIGH));
        assertContainsAll(xhighGenerate,
                "complex 500-900 polys(leaf mass most)", "24-32 emissive quads", "hanging string",
                "Snow:few #F2F6FA snow caps on upper branch tips", "inner bevel faces/radiating ridges");
        assertFalse(xhighGenerate.contains("150-350"), "XHIGH must use the HIGH quality profile");
    }

    @Test
    void cliDefaultHighEffortMakesNullRequestUseQualityProfile() {
        // Via WorkerConfig (CLI default effort): a null request effort resolves to HIGH.
        WorkerConfig config = new WorkerConfig("127.0.0.1", 0, "test-secret-123456789",
                URI.create("http://127.0.0.1:28895/v1"), "test-model",
                tempDir.resolve("w-prompt-high"), false, false, BlockGenEffort.HIGH, List.of());
        String viaConfig = new AgLocalChatClient(config).buildGeneratePrompt(
                generateRequest("christmas tree", BlockResolution.R16));
        assertContainsAll(viaConfig,
                "complex 500-900 polys(leaf mass most)", "24-32 emissive quads", "hanging string",
                "Snow:few #F2F6FA snow caps on upper branch tips");
        assertFalse(viaConfig.contains("150-350"), "CLI high default must not use the MEDIUM speed profile");

        // Via the test-hook constructor default effort (same resolution path).
        String viaHook = clientWithDefaultEffort(BlockGenEffort.HIGH).buildGeneratePrompt(
                generateRequest("christmas tree", BlockResolution.R16));
        assertContainsAll(viaHook, "complex 500-900 polys(leaf mass most)", "16-24 small PIXEL/RECT spots");
        assertFalse(viaHook.contains("150-350"));

        // An explicit request effort still wins over the CLI high default.
        String explicitLow = new AgLocalChatClient(config).buildGeneratePrompt(
                generateRequestWithEffort("christmas tree", BlockResolution.R16, BlockGenEffort.LOW));
        assertContainsAll(explicitLow, "complex 80-250 polys(leaf mass most)");
        assertFalse(explicitLow.contains("500-900"), "explicit LOW must win over CLI high default");
    }

    @Test
    void highPromptsWithMaxCatalogStayWithin6500Chars() {
        // B-268e: HIGH quality profile measured gen 5823 / edit 5836 chars with 32 entries (<=6500).
        String generate = client().buildGeneratePrompt(generateRequestWithEffortAndCatalog(
                "christmas tree", BlockResolution.R16, BlockGenEffort.HIGH, maxCatalog()));
        assertTrue(generate.length() <= 6500,
                "HIGH generate prompt with 32 catalog entries must be <= 6500 chars, was " + generate.length());
        assertTrue(generate.contains("- \"fugu_raid:item31\" | \"Item 31\""), generate);
        assertContainsAll(generate, "complex 500-900 polys(leaf mass most)", "hanging string");

        String edit = client().buildEditPrompt(editRequestWithEffortAndCatalog(
                "{\"astVersion\":1}", "add detail", BlockGenEffort.HIGH, maxCatalog()));
        assertTrue(edit.length() <= 6500,
                "HIGH edit prompt with 32 catalog entries must be <= 6500 chars, was " + edit.length());
        assertContainsAll(edit, "complex 500-900 polys(max2048,leaf mass most)", "hanging string");
    }
}
