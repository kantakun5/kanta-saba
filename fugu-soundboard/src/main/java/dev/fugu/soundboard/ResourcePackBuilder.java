package dev.fugu.soundboard;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds the server resource pack that registers custom sound events. */
final class ResourcePackBuilder {
    static final int PACK_FORMAT = 88;

    private ResourcePackBuilder() {}

    static byte[] build(CustomSoundCatalog catalog) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
            add(zip, "pack.mcmeta", mcmeta().getBytes(StandardCharsets.UTF_8));
            add(zip, "assets/" + CustomSoundCatalog.NAMESPACE + "/sounds.json",
                    soundsJson(catalog).getBytes(StandardCharsets.UTF_8));
            for (CustomSoundCatalog.Entry entry : catalog.entries()) {
                add(
                        zip,
                        "assets/"
                                + CustomSoundCatalog.NAMESPACE
                                + "/sounds/"
                                + entry.file().getFileName(),
                        Files.readAllBytes(entry.file()));
            }
        }
        return buffer.toByteArray();
    }

    static String mcmeta() {
        return "{\"pack\":{\"description\":\"Fugu Soundboard\",\"min_format\":"
                + PACK_FORMAT
                + ",\"max_format\":"
                + PACK_FORMAT
                + "}}";
    }

    static String soundsJson(CustomSoundCatalog catalog) {
        JsonObject root = new JsonObject();
        for (CustomSoundCatalog.Entry entry : catalog.entries()) {
            JsonObject event = new JsonObject();
            JsonArray sounds = new JsonArray();
            JsonObject sound = new JsonObject();
            sound.addProperty("name", CustomSoundCatalog.NAMESPACE + ":" + entry.id());
            sound.addProperty("stream", false);
            sounds.add(sound);
            event.add("sounds", sounds);
            root.add(entry.id(), event);
        }
        return root.toString();
    }

    private static void add(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(0L);
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }
}
