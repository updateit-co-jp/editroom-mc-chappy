package jp.updateit.editroom.mcchappy.ui;

/**
 * Composer mode. MULTIPLE is a plug-in-side execution strategy: the App Server
 * only ever receives its own collaboration modes ("default" / "plan").
 */
enum AgentMode {
    AGENT("default", "view.mode.agent", "Agent"),
    MULTIPLE("default", "view.mode.multiple", "Multiple"),
    PLAN("plan", "view.mode.plan", "Plan");

    private final String appServerMode;
    private final String messageKey;
    private final String label;

    AgentMode(String appServerMode, String messageKey, String label) {
        this.appServerMode = appServerMode;
        this.messageKey = messageKey;
        this.label = label;
    }

    /** Collaboration mode sent to turn/start. Never "multiple". */
    String appServerMode() { return appServerMode; }

    String messageKey() { return messageKey; }

    /** Stable English label for status lines and logs. */
    String label() { return label; }

    /** Combo index; the combo items are created from {@link #values()} in order. */
    int index() { return ordinal(); }

    static AgentMode fromIndex(int index) {
        AgentMode[] values = values();
        return index < 0 || index >= values.length ? AGENT : values[index];
    }

    /** Shift+Tab cycles Agent -> Multiple -> Plan -> Agent. */
    AgentMode next() {
        AgentMode[] values = values();
        return values[(ordinal() + 1) % values.length];
    }
}
