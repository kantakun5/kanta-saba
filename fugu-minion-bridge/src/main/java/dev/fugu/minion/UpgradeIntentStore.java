package dev.fugu.minion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Per-intent durable files under {@code upgrades/<intentId>.json} with hash-chain headers. */
final class UpgradeIntentStore {

    private final Path dir;
    private final String restoreGenerationId;

    UpgradeIntentStore(Path dir, String restoreGenerationId) {
        this.dir = dir;
        this.restoreGenerationId = restoreGenerationId;
    }

    Path fileOf(String intentId) {
        return dir.resolve(intentId + ".json");
    }

    synchronized void save(UpgradeIntent intent) throws IOException {
        Files.createDirectories(dir);
        intent.updatedAt = System.currentTimeMillis();
        intent.header =
                ChainedRecordFile.write(
                        fileOf(intent.intentId), restoreGenerationId, intent.header, intent.payloadJson());
    }

    UpgradeIntent load(String intentId) throws IOException {
        ChainedRecordFile.Parsed parsed = ChainedRecordFile.read(fileOf(intentId), restoreGenerationId);
        return UpgradeIntent.fromPayload(parsed.payloadJson(), parsed.header());
    }

    record LoadAll(List<UpgradeIntent> intents, List<String> corruptFiles) {}

    synchronized LoadAll loadAll() {
        ArrayList<UpgradeIntent> intents = new ArrayList<>();
        ArrayList<String> corrupt = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return new LoadAll(intents, corrupt);
        }
        List<Path> files;
        try (Stream<Path> stream = Files.list(dir)) {
            files =
                    stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                            .sorted()
                            .toList();
        } catch (IOException ex) {
            corrupt.add(dir + ": " + ex.getMessage());
            return new LoadAll(intents, corrupt);
        }
        for (Path file : files) {
            String name = file.getFileName().toString();
            String intentId = name.substring(0, name.length() - ".json".length());
            try {
                intents.add(load(intentId));
            } catch (IOException | RuntimeException ex) {
                corrupt.add(name);
            }
        }
        return new LoadAll(intents, corrupt);
    }
}
