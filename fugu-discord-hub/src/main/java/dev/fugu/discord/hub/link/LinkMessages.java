package dev.fugu.discord.hub.link;

/** Player-facing Japanese text for the Discord link gate (B-134). */
public final class LinkMessages {
    /** Shown when an operator-only subcommand is used without permission. */
    public static final String ADMIN_ONLY = "この操作は管理者専用です";

    /** DiscordSRV is not attached and no allowlist entries exist. */
    public static final String SERVICE_UNAVAILABLE =
            "現在 Discord 連携サービスに接続できていません。少し待ってから再接続するか、ホストへ連絡してください。";

    /** Successful link / adopt. */
    public static final String COMPLETED =
            "連携できました！次は /loginreward で最初の特典を受け取りましょう。迷ったら /menu から始められます。";

    /** Grace expired while still unlinked. */
    public static final String KICK_REQUIRED =
            "Discord アカウントの連携が必要です。再接続後に /discord link を実行してください。";

    /** Minecraft and Discord principals map to different person ids. */
    public static final String CONFLICT =
            "アカウント連携に競合が見つかりました。管理者に /fugudiscord identity resolve を依頼してください。";

    private LinkMessages() {}

    /** Onboarding card shown for a normal unlinked join. */
    public static String onboarding(int graceSeconds) {
        return "Discord と連携してください：/discord link を実行し、Discord 側で承認します（猶予 "
                + graceSeconds
                + " 秒）。";
    }
}
