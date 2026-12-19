package dev.fugu.chatai.data;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementProgress;
import org.bukkit.entity.Player;

/**
 * Main-thread Minecraft advancement reader: done count plus catalog titles only.
 *
 * <p>Iterates {@code Bukkit.advancementIterator()} (the Paper 26.2 name; the design
 * memo's {@code getAdvancementIterator()} does not exist in this API) and keeps only
 * advancements whose
 * {@link AdvancementProgress#isDone()} is true. Recipe advancements are excluded (both by
 * their {@code recipes/} advancement key and by having no display), and only the plain-text
 * display title is kept — never the advancement key or criteria. At most
 * {@link #MAX_TITLES} titles of at most {@link #MAX_TITLE_CHARS} characters are retained
 * (the total done count is still exact). Must be called on the main thread, like the rest
 * of the Bukkit advancement API.
 *
 * <p><b>Null contract (patrol C-5):</b> a {@code null} player and any whole-read failure
 * (including no running server) return {@code null}, never an empty {@code (0, [])}
 * summary — an empty summary would be rendered as a definite "0 advancements" instead of
 * "（取得できませんでした）". {@code LivePlayerData} keeps a {@code null} section as
 * unavailable and {@code PlayerDataCollector} maps it to an unavailable snapshot section.
 * Only individual broken advancements are skipped while the rest of the read continues.
 *
 * <p>The counting/capping rules live in {@link #summarize} over {@link Candidate} records
 * so they can be unit-tested without a live server or MockBukkit.
 */
public final class AdvancementReader {

    static final int MAX_TITLES = 20;
    static final int MAX_TITLE_CHARS = 100;

    /** One advancement observation for {@link #summarize}; {@code title} may be null/blank. */
    record Candidate(boolean done, boolean recipe, String title) {}

    public AdvancementReader() {}

    /**
     * Reads the player's done advancements on the main thread, or {@code null} when the
     * player is {@code null} or the whole read fails (see class-level null contract).
     */
    public PlayerDataSnapshot.AdvancementSummary read(Player player) {
        if (player == null) {
            return null;
        }
        try {
            List<Candidate> candidates = new ArrayList<>();
            Iterator<Advancement> iterator = Bukkit.advancementIterator();
            while (iterator.hasNext()) {
                Advancement advancement = iterator.next();
                if (advancement == null) {
                    continue;
                }
                try {
                    String key = String.valueOf(advancement.getKey());
                    boolean recipe = isRecipeKey(key) || advancement.getDisplay() == null;
                    AdvancementProgress progress = player.getAdvancementProgress(advancement);
                    boolean done = progress != null && progress.isDone();
                    String title = null;
                    if (done && !recipe) {
                        Component displayName = advancement.displayName();
                        if (displayName != null) {
                            title = PlainTextComponentSerializer.plainText().serialize(displayName);
                        }
                    }
                    candidates.add(new Candidate(done, recipe, title));
                } catch (Throwable ignored) {
                    // One broken advancement must not discard the rest; it is simply not counted.
                }
            }
            return summarize(candidates);
        } catch (Throwable ex) {
            // Whole-read failure: report unavailable (null), never a definite zero count.
            return null;
        }
    }

    /** Recipe advancements live under a {@code recipes/} key path (or have no key at all). */
    static boolean isRecipeKey(String advancementKey) {
        if (advancementKey == null || advancementKey.isBlank()) {
            return true;
        }
        String key = advancementKey.trim();
        return key.startsWith("recipes/") || key.contains(":recipes/");
    }

    /**
     * Counts done non-recipe advancements and collects up to {@link #MAX_TITLES} non-blank
     * titles (each truncated to {@link #MAX_TITLE_CHARS}) in encounter order.
     */
    static PlayerDataSnapshot.AdvancementSummary summarize(List<Candidate> candidates) {
        int doneCount = 0;
        List<String> titles = new ArrayList<>();
        if (candidates != null) {
            for (Candidate candidate : candidates) {
                if (candidate == null || !candidate.done() || candidate.recipe()) {
                    continue;
                }
                doneCount++;
                String title = candidate.title();
                if (title != null && !title.isBlank() && titles.size() < MAX_TITLES) {
                    String trimmed = title.trim();
                    titles.add(trimmed.length() > MAX_TITLE_CHARS
                            ? trimmed.substring(0, MAX_TITLE_CHARS)
                            : trimmed);
                }
            }
        }
        return new PlayerDataSnapshot.AdvancementSummary(doneCount, List.copyOf(titles));
    }
}
