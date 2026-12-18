package dev.fugu.life.command;

/** Declared read-only life commands (plugin.yml): /life, /life1, /life2. */
public enum LifeCommand {
    LIFE("life", 0),
    LIFE1("life1", 1),
    LIFE2("life2", 2);

    private final String commandName;
    private final int slot;

    LifeCommand(String commandName, int slot) {
        this.commandName = commandName;
        this.slot = slot;
    }

    public String commandName() {
        return commandName;
    }

    /** Skill slot for slot commands; 0 for the plain status command. */
    public int slot() {
        return slot;
    }

    public boolean isSkillCommand() {
        return slot > 0;
    }

    public static LifeCommand fromName(String name) {
        for (LifeCommand command : values()) {
            if (command.commandName.equals(name)) {
                return command;
            }
        }
        throw new IllegalArgumentException("unknown life command: " + name);
    }
}
