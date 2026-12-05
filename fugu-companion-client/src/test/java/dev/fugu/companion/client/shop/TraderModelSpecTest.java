package dev.fugu.companion.client.shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TraderModelSpecTest {
    @Test
    void parsesBonesCubesAndUvFormats() {
        String json =
                """
                {
                  "id": "general",
                  "textureWidth": 128,
                  "textureHeight": 128,
                  "bones": [
                    {
                      "name": "body",
                      "parent": "",
                      "pivot": [0, 12, 0],
                      "rotation": [0, 0, 0],
                      "cubes": [
                        {
                          "origin": [-4, 12, -2],
                          "size": [8, 12, 4],
                          "uv": [16, 20],
                          "inflate": 0.25,
                          "rotation": [5, 0, 0],
                          "pivot": [0, 18, 0]
                        }
                      ]
                    },
                    {
                      "name": "backpack",
                      "parent": "body",
                      "pivot": [0, 18, 3],
                      "rotation": [-4, 0, 0],
                      "cubes": [
                        {
                          "origin": [-4.5, 11, 2],
                          "size": [9, 10, 5],
                          "uv": {
                            "north": {"uv": [64, 0], "uv_size": [9, 10]}
                          }
                        }
                      ]
                    }
                  ]
                }
                """;
        TraderModelSpec spec = TraderModelSpec.parse(json);
        assertEquals("general", spec.id());
        assertEquals(128, spec.textureWidth());
        assertEquals(128, spec.textureHeight());
        assertEquals(2, spec.bones().size());
        assertEquals(2, spec.totalCubes());
        assertEquals(1, spec.rootBones().size());
        assertEquals(1, spec.childrenOf("body").size());

        TraderModelSpec.BoneSpec body = spec.bone("body").orElseThrow();
        TraderModelSpec.CubeSpec torso = body.cubes().get(0);
        assertFalse(torso.hasPerFaceUv());
        assertEquals(16f, torso.u());
        assertEquals(20f, torso.v());
        assertEquals(0.25f, torso.inflate());
        assertEquals(5f, torso.rotation().x());

        TraderModelSpec.BoneSpec backpack = spec.bone("backpack").orElseThrow();
        TraderModelSpec.CubeSpec packCube = backpack.cubes().get(0);
        assertTrue(packCube.hasPerFaceUv());
        assertEquals(64f, packCube.faceUvs().get("north").u());
        assertEquals(9f, packCube.faceUvs().get("north").uSize());
    }

    @Test
    void failsClosedOnInvalidModelJson() {
        assertThrows(IllegalArgumentException.class, () -> TraderModelSpec.parse(""));
        assertThrows(IllegalArgumentException.class, () -> TraderModelSpec.parse("{}"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TraderModelSpec.parse("{\"textureWidth\":0,\"bones\":[]}"));
        assertThrows(
                IllegalArgumentException.class,
                () -> TraderModelSpec.parse("{\"bones\":[{\"name\":\"head\",\"pivot\":[0,1]}]}"));
    }
}
