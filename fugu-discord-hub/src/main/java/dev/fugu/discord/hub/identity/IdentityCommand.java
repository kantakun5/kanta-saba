package dev.fugu.discord.hub.identity;

import dev.fugu.discord.hub.link.LinkMessages;
import dev.fugu.identity.IdentityRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * B-134: operator-only {@code /fugudiscord identity} subcommands.
 *
 * <p>Pure logic over {@link IdentityRegistry} so it can be unit tested against a real temporary
 * SQLite database. The plugin only renders {@link Outcome#lines()}.
 */
public final class IdentityCommand {
    /** Resolves a Minecraft player name to a UUID (Bukkit adapter supplied by the plugin). */
    public interface NameResolver {
        Optional<UUID> uuidFor(String playerName);
    }

    public record Outcome(boolean ok, List<String> lines) {
        public Outcome {
            lines = List.copyOf(lines);
        }

        static Outcome error(String line) {
            return new Outcome(false, List.of(line));
        }
    }

    public static final String ADMIN_ONLY = LinkMessages.ADMIN_ONLY;
    public static final String USAGE =
            "使い方: /fugudiscord identity <inspect|unbind|rebind|resolve> ..."
                    + "（inspect <principal> / unbind <principal> / rebind <principal> <personId> /"
                    + " resolve <mcUuidOrName>）";

    private final IdentityRegistry registry;
    private final NameResolver nameResolver;

    public IdentityCommand(IdentityRegistry registry) {
        this(registry, name -> Optional.empty());
    }

    public IdentityCommand(IdentityRegistry registry, NameResolver nameResolver) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.nameResolver = nameResolver == null ? name -> Optional.empty() : nameResolver;
    }

    /**
     * @param args tokens after {@code identity}
     * @param admin whether the sender holds {@code fugu.discord.admin}
     */
    public Outcome execute(String[] args, boolean admin) {
        if (!admin) {
            return Outcome.error(ADMIN_ONLY);
        }
        if (args == null || args.length == 0) {
            return Outcome.error(USAGE);
        }
        String action = args[0].toLowerCase(java.util.Locale.ROOT);
        return switch (action) {
            case "inspect" -> inspect(args);
            case "unbind" -> unbind(args);
            case "rebind" -> rebind(args);
            case "resolve" -> resolve(args);
            default -> Outcome.error(USAGE);
        };
    }

    private Outcome inspect(String[] args) {
        if (args.length < 2) {
            return Outcome.error("使い方: /fugudiscord identity inspect <principal>");
        }
        Optional<String> principal = toPrincipal(args[1]);
        if (principal.isEmpty()) {
            return invalidPrincipalOutcome(args[1], "対象が見つかりません: ");
        }
        String key = principal.get();
        List<String> lines = new ArrayList<>();
        lines.add("対象: " + key);
        Optional<String> person = registry.findByPrincipal(key);
        if (person.isEmpty()) {
            lines.add("personId: 未登録（紐づけはありません）");
            return new Outcome(true, lines);
        }
        lines.add("personId: " + person.get());
        List<String> siblings = registry.listPrincipals(person.get());
        lines.add("同じ person の紐づけ: " + (siblings.isEmpty() ? "-" : String.join(", ", siblings)));
        return new Outcome(true, lines);
    }

    private Outcome unbind(String[] args) {
        if (args.length < 2) {
            return Outcome.error("使い方: /fugudiscord identity unbind <principal>");
        }
        Optional<String> principal = toPrincipal(args[1]);
        if (principal.isEmpty()) {
            return invalidPrincipalOutcome(args[1], "対象が見つかりません: ");
        }
        String key = principal.get();
        int removed = registry.unbind(key);
        if (removed == 0) {
            return new Outcome(true, List.of("紐づけがありません: " + key));
        }
        return new Outcome(
                true,
                List.of(
                        "紐づけを解除しました: " + key + "（" + removed + " 件）",
                        "次回ログイン時に再連携できます。"));
    }

    private Outcome rebind(String[] args) {
        if (args.length < 3) {
            return Outcome.error(
                    "使い方: /fugudiscord identity rebind <principal> <personId>");
        }
        Optional<String> principal = toPrincipal(args[1]);
        if (principal.isEmpty()) {
            return invalidPrincipalOutcome(args[1], "対象が見つかりません: ");
        }
        String key = principal.get();
        String target = args[2];
        if (!IdentityRegistry.isValidPersonId(target)) {
            return Outcome.error(
                    "不正な personId です（英数字・._:- のみ 1〜64 文字、空白・制御文字不可）: "
                            + args[2]);
        }
        IdentityRegistry.RebindResult result = registry.rebind(key, target);
        return switch (result.status()) {
            case INVALID -> Outcome.error("principal または personId の形式が不正です");
            case UNCHANGED -> new Outcome(true, List.of("すでに " + target + " に紐づいています"));
            case CREATED ->
                    new Outcome(
                            true,
                            List.of(
                                    "紐づけを作成しました: " + key + " → " + target,
                                    "revision=" + result.revision()));
            case REBOUND ->
                    new Outcome(
                            true,
                            List.of(
                                    "紐づけを付け替えました: " + key,
                                    "personId: "
                                            + (result.previousPersonId() == null
                                                    ? "-"
                                                    : result.previousPersonId())
                                            + " → "
                                            + result.personId(),
                                    "revision=" + result.revision()));
        };
    }

    private Outcome resolve(String[] args) {
        if (args.length < 2) {
            return Outcome.error("使い方: /fugudiscord identity resolve <mcUuidOrName>");
        }
        Optional<String> principal = toPrincipal(args[1]);
        if (principal.isEmpty()) {
            return invalidPrincipalOutcome(args[1], "プレイヤーが見つかりません: ");
        }
        String key = principal.get();
        if (!key.startsWith("mc:")) {
            return Outcome.error(
                    "resolve は Minecraft 側の指定だけ受け付けます（例: mc:<uuid> かプレイヤー名）");
        }
        Optional<String> before = registry.findByPrincipal(key);
        int removed = registry.unbind(key);
        List<String> lines = new ArrayList<>();
        lines.add("対象: " + key);
        before.ifPresentOrElse(
                p -> lines.add("解除前の personId: " + p),
                () -> lines.add("解除前の personId: なし"));
        lines.add(
                removed > 0
                        ? "MC 側の紐づけを解除しました（" + removed + " 件）。次回ログインで再連携できます。"
                        : "解除する MC 側の紐づけはありませんでした。");
        lines.add("Discord 側の紐づけはそのまま残しています。");
        return new Outcome(true, lines);
    }

    private Optional<String> toPrincipal(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        if (raw.startsWith("mc:") || raw.startsWith("discord:")) {
            return IdentityRegistry.normalizeAndValidatePrincipal(raw);
        }
        String value = raw.strip();
        if (value.startsWith("mc:") || value.startsWith("discord:")) {
            return Optional.empty();
        }
        Optional<String> asUuid = IdentityRegistry.normalizeAndValidatePrincipal("mc:" + value);
        if (asUuid.isPresent()) {
            return asUuid;
        }
        return nameResolver
                .uuidFor(value)
                .map(uuid -> "mc:" + uuid.toString().toLowerCase(java.util.Locale.ROOT));
    }

    private static Outcome invalidPrincipalOutcome(String raw, String fallbackPrefix) {
        String trimmed = raw == null ? "" : raw.strip();
        if (trimmed.startsWith("mc:")) {
            return Outcome.error(
                    "不正な Minecraft UUID です（mc:<36文字UUID> 形式で指定してください）: " + raw);
        }
        if (trimmed.startsWith("discord:")) {
            return Outcome.error(
                    "不正な Discord ID です（discord:<17〜20桁の数字> 形式で指定してください）: " + raw);
        }
        return Outcome.error(fallbackPrefix + raw);
    }
}
