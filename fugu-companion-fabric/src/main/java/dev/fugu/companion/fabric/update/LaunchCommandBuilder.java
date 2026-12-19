package dev.fugu.companion.fabric.update;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 直接再起動コマンドの構築（純関数）。 */
public final class LaunchCommandBuilder {
    private LaunchCommandBuilder() {
    }

    public static List<String> build(RejoinProtocol.RejoinRequest request) {
        Objects.requireNonNull(request, "request");
        List<String> command = new ArrayList<>();
        command.add(request.javaExe());
        command.addAll(filterJvmArgs(request.jvmArgs()));
        command.add("-cp");
        command.add(request.classpath());
        command.add(request.mainClass());
        command.addAll(filterGameArgs(request.gameArgs()));
        command.add("--quickPlayMultiplayer");
        command.add(request.server());
        return List.copyOf(command);
    }

    static List<String> filterJvmArgs(List<String> jvmArgs) {
        List<String> filtered = new ArrayList<>();
        int i = 0;
        while (i < jvmArgs.size()) {
            String arg = jvmArgs.get(i);
            if (arg.equals("-cp") || arg.equals("-classpath") || arg.equals("-jar")) {
                i += 2;
                continue;
            }
            if (arg.startsWith("-cp=") || arg.startsWith("-classpath=") || arg.startsWith("-jar=")) {
                i += 1;
                continue;
            }
            filtered.add(arg);
            i += 1;
        }
        return filtered;
    }

    static List<String> filterGameArgs(List<String> gameArgs) {
        List<String> filtered = new ArrayList<>();
        int i = 0;
        while (i < gameArgs.size()) {
            String arg = gameArgs.get(i);
            if (arg.equals("--quickPlayMultiplayer")) {
                i += 2;
                continue;
            }
            if (arg.startsWith("--quickPlayMultiplayer=")) {
                i += 1;
                continue;
            }
            filtered.add(arg);
            i += 1;
        }
        return filtered;
    }
}
