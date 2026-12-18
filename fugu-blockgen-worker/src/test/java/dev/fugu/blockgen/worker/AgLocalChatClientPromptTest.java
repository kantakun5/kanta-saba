package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockResolution;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

class AgLocalChatClientPromptTest {

    @TempDir Path tempDir;

    private static AgLocalChatClient client() {
        return new AgLocalChatClient(URI.create("http://127.0.0.1:28895/v1"), "test-model");
    }

    private static BlockGenDtos.GenerateRequest generateRequest(String prompt, BlockResolution res) {
        return new BlockGenDtos.GenerateRequest(
                "req-prompt-1", "draft-1", "playerkey123456", 0, prompt, res,
                AstTestFixtures.physics(), System.currentTimeMillis() + 60_000);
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
    void generatePromptKeepsAllRequiredElementsWithin1800Chars() {
        String playerPrompt = "make a 4x2 black stainless desk";
        String prompt = client().buildGeneratePrompt(
                generateRequest(playerPrompt, BlockResolution.R16));

        assertTrue(prompt.length() <= 1800,
                "generate prompt must be <= 1800 chars, was " + prompt.length());
        assertTrue(prompt.length() >= 1000,
                "generate prompt should retain the full schema, was " + prompt.length());

        assertContainsAll(prompt,
                "JSON only", "no prose", "markdown",
                "Resolution edge: 16",
                "astVersion=1", "\"R16\"",
                // top-level keys, complete list
                "astVersion", "footprint{widthCells,depthCells}", "resolution", "materials", "vertices", "polygons",
                // footprint decision example
                "4x2->widthCells=4,depthCells=2", "1..16",
                // coordinate system
                "1cell=16units", "origin=min corner", "+X width", "+Z depth", "+Y up",
                "widthCells*16", "0..128", "depthCells*16",
                // limits
                "3..1024", "1..2048", "materials 1..16", "0..32", "metallic/roughness 0..255",
                // vertices / polygons
                "vertices=[[x,y,z]", "reuse indices",
                "[i,j,k]", "[i,j,k,l]", "\"material\"", "distinct in-range", "non-degenerate",
                // materials
                "id,colorRgb required", "metallic(default 0)", "roughness(default 128)", "texture(default [])",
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
                // furniture shape guide
                "parts,not one block", "symmetric/stable", "base y=0",
                "Desk top 1-2 units thick at 12-16 units high", "legs 2-3 units square or side panels",
                "drawers/crossbeam/trim", "3-5 materials(top/leg/panel/accent)",
                "40-160 polygons", "reuse vertices",
                // physical hints (all 7, fixture values)
                "renderLayer=SOLID", "lightLevel=0", "redstoneConductive=false",
                "toolKind=PICKAXE", "hardnessTier=NORMAL", "blastTier=NORMAL", "pistonPolicy=MOVABLE",
                // player prompt verbatim
                "Player prompt: " + playerPrompt);

        assertFalse(prompt.toLowerCase().contains("faces"), "legacy faces wording must be gone");
        assertFalse(prompt.contains("6\u9762"), "legacy 6-side wording must be gone");
    }

    @Test
    void generatePromptEmbedsRequestedResolution() {
        String prompt = client().buildGeneratePrompt(
                generateRequest("desk", BlockResolution.R32));
        assertTrue(prompt.contains("Resolution edge: 32"), prompt);
        assertTrue(prompt.contains("\"R32\""), prompt);
        assertTrue(prompt.length() <= 1800,
                "generate prompt must be <= 1800 chars, was " + prompt.length());
    }

    @Test
    void editPromptKeepsSchemaBaseJsonAndRevisionWithin1800Chars() {
        String baseJson = "{\"astVersion\":1,\"marker\":\"BASEJSONMARKER\"}";
        String revision = "make the legs blue REV1";
        BlockGenDtos.EditRequest request = new BlockGenDtos.EditRequest(
                "req-edit-prompt-1", "draft-1", "playerkey123456", 0,
                Sha256.hex(baseJson), baseJson, revision, BlockResolution.R16,
                System.currentTimeMillis() + 60_000);
        String prompt = client().buildEditPrompt(request);

        assertTrue(prompt.length() <= 1800,
                "edit prompt (stub base) must be <= 1800 chars, was " + prompt.length());
        assertContainsAll(prompt,
                baseJson,
                "Base model JSON: ",
                "Revision instruction: " + revision,
                "Resolution edge: 16",
                "\"R16\"", "(fixed)",
                "COMPLETE revised", "astVersion=1",
                "astVersion", "footprint{widthCells,depthCells}", "resolution", "materials", "vertices", "polygons",
                "widthCells*16", "0..128", "depthCells*16",
                "3..1024", "1..2048", "0..32", "metallic/roughness 0..255",
                "metallic(default 0)", "roughness(default 128)", "texture(default [])",
                "[a-z][a-z0-9_]{0,15}", "colorRgb 0..16777215",
                "FILL:kind,colorRgb", "CHECKER:kind,x0,y0,x1,y1,cellSize,colorRgb,color2Rgb",
                "PIXEL:kind,x0,y0,colorRgb", "0..edge-1",
                "unknown keys rejected", "Unknown keys forbidden everywhere",
                "return complete model",
                // concise furniture guide
                "parts not one block", "base y=0", "1-2 units", "12-16 units", "legs 2-3 units",
                "3-5 materials", "40-160 polygons");

        assertFalse(prompt.toLowerCase().contains("faces"), "legacy faces wording must be gone");
        assertFalse(prompt.contains("6\u9762"), "legacy 6-side wording must be gone");
    }
}
