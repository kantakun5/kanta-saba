package dev.fugu.minion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Per-claim durable cache files under {@code milestones/<claimId>.json} with hash-chain headers. */
final class MilestoneStore {

    private final Path dir;
    private final String restoreGenerationId;

    MilestoneStore(Path dir, String restoreGenerationId) {
        this.dir = dir;
        this.restoreGenerationId = restoreGenerationId;
    }

    Path fileOf(String claimId) {
        return dir.resolve(claimId + ".json");
    }

    synchronized void save(MilestoneClaim claim) throws IOException {
        Files.createDirectories(dir);
        claim.updatedAt = System.currentTimeMillis();
        claim.header =
                ChainedRecordFile.write(
                        fileOf(claim.claimId), restoreGenerationId, claim.header, claim.payloadJson());
    }

    MilestoneClaim load(String claimId) throws IOException {
        ChainedRecordFile.Parsed parsed = ChainedRecordFile.read(fileOf(claimId), restoreGenerationId);
        return MilestoneClaim.fromPayload(parsed.payloadJson(), parsed.header());
    }

    record LoadAll(List<MilestoneClaim> claims, List<String> corruptFiles) {}

    synchronized LoadAll loadAll() {
        ArrayList<MilestoneClaim> claims = new ArrayList<>();
        ArrayList<String> corrupt = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return new LoadAll(claims, corrupt);
        }
        List<Path> files;
        try (Stream<Path> stream = Files.list(dir)) {
            files = stream.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList();
        } catch (IOException ex) {
            corrupt.add(dir + ": " + ex.getMessage());
            return new LoadAll(claims, corrupt);
        }
        for (Path file : files) {
            String name = file.getFileName().toString();
            String claimId = name.substring(0, name.length() - ".json".length());
            try {
                claims.add(load(claimId));
            } catch (IOException | RuntimeException ex) {
                corrupt.add(name);
            }
        }
        return new LoadAll(claims, corrupt);
    }
}
