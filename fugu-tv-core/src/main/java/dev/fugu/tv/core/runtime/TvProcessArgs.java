package dev.fugu.tv.core.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Shell-free fixed argument lists for helper processes.
 *
 * <p>Trusted fixed flags are validated against a dangerous-flag denylist, while
 * user-supplied values are validated separately: no blanks, no control characters
 * (including newline/NUL), and no leading {@code '-'} (option injection). User
 * values are appended after a {@code --} terminator. {@code --proto} is never used.</p>
 */
public final class TvProcessArgs {
    private static final Set<String> DANGEROUS_FLAGS = Set.of(
            "--proto", "-proto", "--exec", "--execute", "--command", "--shell",
            "--config", "--cfg", "-config", "--output", "-o", "--outfile", "--output-file",
            "--batch-file", "--script", "--plugin", "--load-plugin", "--include",
            "--cookie-file", "--headers-file", "--input-file", "--protocol-whitelist",
            "-protocol_whitelist", "--allow-protocol", "--env", "--setenv", "--spawn",
            "--eval", "--python", "--caller");

    private final List<String> arguments;

    public TvProcessArgs(List<String> fixedArguments) {
        this.arguments = validateFixedArguments(fixedArguments);
    }

    private TvProcessArgs(List<String> validatedArguments, boolean alreadyValidated) {
        this.arguments = List.copyOf(validatedArguments);
    }

    public static TvProcessArgs of(List<String> fixedArguments) {
        return new TvProcessArgs(fixedArguments);
    }

    public static TvProcessArgs fixed(String... fixedArguments) {
        return new TvProcessArgs(fixedArguments == null ? List.of() : List.of(fixedArguments));
    }

    /** Builds fixed arguments followed by a {@code --} terminator and validated user values. */
    public static TvProcessArgs withUserValues(List<String> fixedArguments, List<String> userValues) {
        Builder builder = builder();
        if (fixedArguments != null) {
            for (String arg : fixedArguments) {
                builder.addFixed(arg);
            }
        }
        if (userValues != null) {
            builder.addUserValues(userValues);
        }
        return builder.build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public List<String> arguments() {
        return arguments;
    }

    public List<String> args() {
        return arguments;
    }

    public List<String> command() {
        return arguments;
    }

    public boolean isEmpty() {
        return arguments.isEmpty();
    }

    public int size() {
        return arguments.size();
    }

    /**
     * Validates a user-supplied value: non-blank, no controls (CR/LF/NUL included),
     * and no leading dash.
     */
    public static String validateUserValue(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("User argument must not be blank");
        }
        if (value.startsWith("-")) {
            throw new IllegalArgumentException("User argument must not start with '-'");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isISOControl(c) || c == '\0' || c == '\n' || c == '\r') {
                throw new IllegalArgumentException("User argument contains a control character");
            }
        }
        return value;
    }

    public static List<String> validateFixedArguments(List<String> fixedArguments) {
        if (fixedArguments == null) {
            throw new IllegalArgumentException("Arguments must not be null");
        }
        List<String> copy = new ArrayList<>(fixedArguments.size());
        boolean terminated = false;
        for (String arg : fixedArguments) {
            validateNoControls(arg);
            if (arg == null || arg.isBlank()) {
                throw new IllegalArgumentException("Argument must not be blank");
            }
            if (arg.equals("--")) {
                if (terminated) {
                    throw new IllegalArgumentException("Duplicate '--' terminator");
                }
                terminated = true;
                copy.add(arg);
                continue;
            }
            if (terminated) {
                validateUserValue(arg);
            } else if (arg.startsWith("-")) {
                validateFixedFlag(arg);
            } else {
                validateUserValue(arg);
            }
            copy.add(arg);
        }
        return List.copyOf(copy);
    }

    private static void validateFixedFlag(String arg) {
        String flagName = arg;
        int eq = flagName.indexOf('=');
        if (eq >= 0) {
            flagName = flagName.substring(0, eq);
        }
        String normalized = flagName.toLowerCase(Locale.ROOT);
        if (DANGEROUS_FLAGS.contains(normalized)) {
            throw new IllegalArgumentException("Dangerous process flag is forbidden: " + flagName);
        }
        // A fixed flag must look like -x or --long-name; this also rejects negative-number
        // lookalikes and bare/dangling dashes being smuggled in as fixed arguments.
        if (!arg.matches("-{1,2}[A-Za-z][A-Za-z0-9_-]*(=.*)?")) {
            throw new IllegalArgumentException("Malformed fixed flag: " + arg);
        }
        if (normalized.equals("--proto") || normalized.equals("-proto")) {
            throw new IllegalArgumentException("--proto must never be used");
        }
    }

    private static void validateNoControls(String arg) {
        if (arg == null) {
            throw new IllegalArgumentException("Argument must not be null");
        }
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (Character.isISOControl(c) || c == '\0' || c == '\n' || c == '\r') {
                throw new IllegalArgumentException("Argument contains a control character");
            }
        }
    }

    public static final class Builder {
        private final List<String> ordered = new ArrayList<>();
        private boolean terminated;

        public Builder addFixed(String arg) {
            validateNoControls(arg);
            if (arg == null || arg.isBlank()) {
                throw new IllegalArgumentException("Fixed argument must not be blank");
            }
            if (!terminated && arg.equals("--")) {
                terminated = true;
            } else if (!terminated && arg.startsWith("-")) {
                validateFixedFlag(arg);
            } else {
                validateUserValue(arg);
            }
            ordered.add(arg);
            return this;
        }

        public Builder addFixedFlag(String flag) {
            if (terminated) {
                throw new IllegalArgumentException("Fixed flags must not be added after the '--' terminator");
            }
            validateNoControls(flag);
            if (flag == null || !flag.startsWith("-") || flag.equals("--")) {
                throw new IllegalArgumentException("Fixed flag must start with '-' (and not be the '--' terminator)");
            }
            validateFixedFlag(flag);
            ordered.add(flag);
            return this;
        }

        public Builder addUserValue(String value) {
            validateUserValue(value);
            if (!terminated) {
                ordered.add("--");
                terminated = true;
            }
            ordered.add(value);
            return this;
        }

        public Builder addUserValues(Collection<String> values) {
            if (values == null) {
                throw new IllegalArgumentException("User values must not be null");
            }
            for (String value : values) {
                addUserValue(value);
            }
            return this;
        }

        public Builder terminator() {
            if (!terminated) {
                ordered.add("--");
                terminated = true;
            }
            return this;
        }

        public TvProcessArgs build() {
            return new TvProcessArgs(List.copyOf(ordered), true);
        }
    }
}
