package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.ModelItemHint;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strict loader/parser for the optional server-limited item catalog (B-268).
 * Every failure is a fixed-wording {@link IllegalArgumentException} that never
 * echoes catalog contents or a file path.
 */
public final class WorkerItemCatalog {
    static final int MAX_FILE_BYTES = 65_536;
    private static final String INVALID = "item catalog is invalid";
    private static final Set<String> ENTRY_KEYS = Set.of("id", "name", "colorRgb");

    private WorkerItemCatalog() {}

    /** Parses a strict JSON array of catalog entries. */
    public static List<ModelItemHint> parseJson(String json) {
        if (json == null) {
            throw new IllegalArgumentException(INVALID);
        }
        Object parsed;
        try {
            parsed = StrictJson.parse(json);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(INVALID);
        }
        List<Object> array;
        try {
            array = StrictJson.asArray(parsed, "itemCatalog");
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(INVALID);
        }
        return parseList(array);
    }

    /** Validates an already-parsed JSON array value. */
    public static List<ModelItemHint> parseList(List<Object> raw) {
        if (raw == null || raw.size() > CustomBlockContract.MAX_MODEL_CATALOG_ITEMS) {
            throw new IllegalArgumentException(INVALID);
        }
        List<ModelItemHint> result = new ArrayList<>(raw.size());
        Set<String> ids = new HashSet<>();
        for (Object element : raw) {
            Map<String, Object> entry;
            String id;
            String name;
            int colorRgb;
            try {
                entry = StrictJson.asObject(element, "itemCatalog entry");
                StrictJson.rejectUnknownKeys(entry, ENTRY_KEYS);
                id = StrictJson.asString(StrictJson.required(entry, "id"), "id");
                name = StrictJson.asString(StrictJson.required(entry, "name"), "name");
                colorRgb = StrictJson.asInt(StrictJson.required(entry, "colorRgb"), "colorRgb");
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(INVALID);
            }
            ModelItemHint hint;
            try {
                hint = new ModelItemHint(id, name, colorRgb);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(INVALID);
            }
            if (!ids.add(hint.id())) {
                throw new IllegalArgumentException(INVALID);
            }
            result.add(hint);
        }
        return List.copyOf(result);
    }

    /** Loads a UTF-8 strict catalog file (at most {@link #MAX_FILE_BYTES} bytes). */
    public static List<ModelItemHint> loadFile(Path path) {
        if (path == null) {
            throw new IllegalArgumentException(INVALID);
        }
        byte[] bytes;
        try {
            if (Files.size(path) > MAX_FILE_BYTES) {
                throw new IllegalArgumentException(INVALID);
            }
            bytes = Files.readAllBytes(path);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException(INVALID);
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new IllegalArgumentException(INVALID);
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException(INVALID);
        }
        return parseJson(text);
    }
}
