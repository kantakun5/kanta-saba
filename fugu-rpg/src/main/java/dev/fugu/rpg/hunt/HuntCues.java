package dev.fugu.rpg.hunt;

import org.bukkit.Bukkit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.plugin.Plugin;

/**
 * nikillum 4 arts plus summon/enrage/blink. BetterModel plays {@link #clip()} when present.
 * Optional {@code hunt.cue-command} remains for MEG.
 */
public enum HuntCues {
    SLASH("slash"),
    SPIN("spinning"),
    BEAM("beam"),
    COMBO("combo"),
    RUPTURE("rupture"),
    SPIKES("spikes"),
    SCREAM("scream"),
    FEAST("feast"),
    DEFEAT("defeat"),
    SUMMON("summon"),
    ENRAGE("enrage"),
    BLINK("blink");

    private final String id;

    HuntCues(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public String tag() {
        return "fugu_cue_" + id;
    }

    /** BetterModel clip on the nikillum bbmodel. Null = no mesh animation. */
    public String clip() {
        return switch (this) {
            case SLASH -> "のこぶんぶん";
            case SPIN -> "回転はさきり";
            case BEAM -> "すごいビーム";
            case COMBO -> "すごいビームしたあとのこぶん";
            case RUPTURE -> "rupture";
            case SPIKES -> "vorpalSpikes";
            case SCREAM -> "feralScream";
            case FEAST -> "feast";
            case DEFEAT -> "death";
            case SUMMON, ENRAGE, BLINK -> null;
        };
    }

    public boolean holdLast() {
        return false;
    }

    public void play(Plugin plugin, LivingEntity boss) {
        play(plugin, boss, 15L);
    }

    public void play(Plugin plugin, LivingEntity boss, long holdTicks) {
        if (boss == null || plugin == null) {
            return;
        }
        String tag = tag();
        boss.addScoreboardTag(tag);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(plugin, () -> boss.removeScoreboardTag(tag), Math.max(10L, holdTicks));
        HuntBetterModel.play(plugin, boss, this);
        String tmpl = plugin.getConfig().getString("hunt.cue-command", "");
        if (tmpl == null || tmpl.isBlank()) {
            return;
        }
        String cmd =
                tmpl.replace("{uuid}", boss.getUniqueId().toString())
                        .replace("{cue}", id)
                        .replace("{tag}", tag);
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
    }
}
