package dev.fugu.discord.hub.summary;

import java.util.Set;

/** Source tags stored in the chat log and shown to the model. */
public final class SummarySources {
    public static final String MC = "mc";
    public static final String DC = "dc";
    public static final String VC = "vc";
    public static final String EVENT = "ev";

    private SummarySources() {}

    public static boolean chatSource(String source) {
        return MC.equals(source) || DC.equals(source) || VC.equals(source);
    }

    public static boolean voiceChannel(String channelId, Set<String> voiceIds) {
        return channelId != null && !channelId.isBlank() && voiceIds != null && voiceIds.contains(channelId);
    }

    public static String label(String source) {
        if (DC.equals(source)) {
            return "Discord";
        }
        if (VC.equals(source)) {
            return "VC";
        }
        if (EVENT.equals(source)) {
            return "出来事";
        }
        return "ゲーム";
    }
}
