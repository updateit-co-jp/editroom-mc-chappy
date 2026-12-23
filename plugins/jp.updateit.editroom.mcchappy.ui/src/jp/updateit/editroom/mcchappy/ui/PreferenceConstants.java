package jp.updateit.editroom.mcchappy.ui;

final class PreferenceConstants {
    public static final String CHANGE_HISTORY_EXCLUSIONS = "changeHistoryExclusions";
    /** "memory" (default) or "disk": where the request's original bytes are spooled. */
    static final String SNAPSHOT_STORAGE_MODE = "codex.snapshotStorageMode";
    /** Per request boundary spool budget in MiB (16 to 4096). */
    static final String SNAPSHOT_LIMIT_MIB = "codex.snapshotLimitMiB";
    /** Extensions whose files are always kept as text (whitespace, comma or semicolon separated). */
    static final String TEXT_FILE_EXTENSIONS = "codex.textFileExtensions";
    static final String RUNTIME_MODE = "codex.runtimeMode";
    static final String RUNTIME_MODE_EXISTING = "existing";
    static final String RUNTIME_MODE_MANAGED = "managed";
    static final String EXECUTABLE = "codex.executable";
    static final String MANAGED_VERSION = "codex.managedVersion";
    static final String EXECUTABLE_SYSTEM_PROPERTY = "jp.updateit.editroom.mcchappy.executable";
    static final String EXECUTABLE_ENVIRONMENT_VARIABLE = "CODEX_EXECUTABLE";
    static final String REQUEST_TIMEOUT_SECONDS = "codex.requestTimeoutSeconds";
    static final String SAVE_ACTIVITY = "codex.saveActivity";
    static final String HISTORY_TIMEOUT_SECONDS = "codex.historyTimeoutSeconds";
    static final String MAX_PARALLEL_TURNS = "codex.maxParallelTurns";
    static final int DEFAULT_MAX_PARALLEL_TURNS = 3;
    static final int HARD_MAX_PARALLEL_TURNS = 3;

    static int effectiveMaxParallelTurns(int configured) {
        return configured < 1 ? DEFAULT_MAX_PARALLEL_TURNS
                : Math.min(configured, HARD_MAX_PARALLEL_TURNS);
    }
    static final String MODEL_SELECTION_MODE = "codex.modelSelectionMode";
    static final String MODEL_SELECTION_MODE_LAST_USED = "lastUsed";
    static final String MODEL_SELECTION_MODE_FIXED = "fixed";
    static final String DEFAULT_MODEL = "codex.defaultModel";
    static final String LAST_USED_MODEL = "codex.lastUsedModel";
    static final String EFFORT_SELECTION_MODE = "codex.effortSelectionMode";
    static final String EFFORT_SELECTION_MODE_LAST_USED = "lastUsed";
    static final String EFFORT_SELECTION_MODE_FIXED = "fixed";
    static final String DEFAULT_EFFORT = "codex.defaultEffort";
    static final String LAST_USED_EFFORT = "codex.lastUsedEffort";
    static final String LAST_USED_EFFORT_MODEL_DEFAULT = "@modelDefault";
    static final String FAST_MODE_ENABLED = "codex.fastMode.enabled";
    static final String PLAN_COMPLETION_BEHAVIOR = "codex.planCompletionBehavior";
    static final String PLAN_COMPLETION_BEHAVIOR_CODEX_CLI = "codexCli";
    static final String PLAN_COMPLETION_BEHAVIOR_DO_NOTHING = "doNothing";
    static final String CHAT_FONT = "codex.chatFont";
    static final String CHANGED_FILE_PATH = "codex.changedFilePath";

    /** Store stable names, never localized labels or combo indexes. */
    enum ChangedFilePath {
        DUPLICATES, PROJECT_RELATIVE, ABSOLUTE;

        static ChangedFilePath fromPreference(String value) {
            for (ChangedFilePath mode : values()) if (mode.name().equals(value)) return mode;
            return DUPLICATES;
        }

        static ChangedFilePath fromSelection(int index) {
            ChangedFilePath[] modes = values();
            return index >= 0 && index < modes.length ? modes[index] : DUPLICATES;
        }
    }

    static final String EXPLORER_TARGET = "codex.explorerTarget";
    static final String EXPLORER_PROJECT = "project";
    static final String EXPLORER_PACKAGE = "package";
    /** -1 inherits a legacy FontData height; 0 tracks the Workbench; positive values are explicit. */
    static final String CHAT_FONT_SIZE = "codex.chatFontSize";
    static final String CHAT_FONT_SOURCE_MIGRATED = "codex.chatFontSourceMigrated";
    /** Point size for the Codex view's buttons, lists and prompt; 0 keeps the Eclipse default. */
    static final String UI_FONT_SIZE = "codex.uiFontSize";
    /** Show the approval dialog even for file changes inside the selected Working projects; off by default. */
    static final String CONFIRM_IN_SCOPE_FILE_CHANGES = "codex.approval.confirmInScopeFileChanges";
    /** Codex computer-use plugins (operate other desktop applications); off by default. */
    static final String COMPUTER_USE_ENABLED = "codex.plugins.computerUse.enabled";
    /** Codex browser / chrome plugins (drive a web browser); off by default. */
    static final String BROWSER_AUTOMATION_ENABLED = "codex.plugins.browser.enabled";
    static final String CHAT_WEB_VIEW_ENABLED = "codex.chatWebViewEnabled";
    static final String CHAT_WEB_BUNDLED_FONT = "codex.chatWebBundledFont";
    static final String CHAT_AUTO_SCROLL = "codex.chatAutoScroll";
    /** Main transcript shows only user input and Codex answers, for the whole thread; off by default. */
    static final String CHAT_CONVERSATION_ONLY = "codex.chatConversationOnly";
    static final String WORKING_PROJECTS = "codex.workingProjects";
    static final String ALLOW_OUTSIDE_WORKSPACE_READS = "codex.filesystem.allowOutsideWorkspaceReads";
    static final String AGENTS_MD_SOURCE = "codex.agentsMd.source";
    static final String AGENTS_MD_SOURCE_WORKSPACE = "workspace";
    static final String AGENTS_MD_SOURCE_CODEX_HOME = "codexHome";
    static final String AGENTS_MD_SOURCE_CUSTOM = "custom";
    static final String AGENTS_MD_CUSTOM_PATH = "codex.agentsMd.customPath";
    static final String UI_LANGUAGE = "codex.uiLanguage";
    static final String UI_LANGUAGE_SYSTEM = "system";
    static final String UI_LANGUAGE_ENGLISH = "en";
    static final String UI_LANGUAGE_JAPANESE = "ja";
    static final String CONTEXT_MODE_ENABLED = "codex.contextMode.enabled";
    static final String CONTEXT_MODE_COMMAND = "codex.contextMode.command";
    static final String CONTEXT_MODE_VERSION = "codex.contextMode.version";
    static final String CONTEXT_MODE_DISABLED_BY_DEFAULT_MIGRATED =
            "codex.migration.contextModeDisabledByDefault.0.7.7";

    static final String ECLIPSE_TOOLS_ENABLED = "codex.eclipseTools.enabled";
    static final String TOOL_DEPENDENCIES = "codex.eclipseTools.dependencies";
    static final String TOOL_FORMAT = "codex.eclipseTools.format";
    static final String TOOL_ORGANIZE_IMPORTS = "codex.eclipseTools.organizeImports";
    static final String TOOL_PROBLEMS = "codex.eclipseTools.problems";
    static final String TOOL_CLEAN_PROJECT_BUILD = "codex.eclipseTools.cleanProjectBuild";

    /** MULTIPLE mode: plug-in-wide limit of concurrently running worker sub-agents (1-16). */
    static final String MULTIPLE_MAX_WORKERS = "codex.multiple.maxWorkers";
    static final int DEFAULT_MULTIPLE_MAX_WORKERS = 3;
    static final int MIN_MULTIPLE_MAX_WORKERS = 1;
    static final int HARD_MAX_MULTIPLE_WORKERS = 16;
    /** Blank = inherit the lead agent's model. */
    static final String MULTIPLE_WORKER_MODEL = "codex.multiple.workerModel";
    /** {@link #MULTIPLE_EFFORT_INHERIT}, blank (= model default) or an explicit effort. */
    static final String MULTIPLE_WORKER_EFFORT = "codex.multiple.workerEffort";
    static final String MULTIPLE_ADVISOR_MODEL = "codex.multiple.advisorModel";
    static final String MULTIPLE_ADVISOR_EFFORT = "codex.multiple.advisorEffort";
    static final String MULTIPLE_EFFORT_INHERIT = "@parent";
    /** Per-role Fast mode: {@link #MULTIPLE_FAST_INHERIT} (follow the lead), {@link #MULTIPLE_FAST_ON} or {@link #MULTIPLE_FAST_OFF}. */
    static final String MULTIPLE_WORKER_FAST = "codex.multiple.workerFast";
    static final String MULTIPLE_ADVISOR_FAST = "codex.multiple.advisorFast";
    static final String MULTIPLE_FAST_INHERIT = "@parent";
    static final String MULTIPLE_FAST_ON = "on";
    static final String MULTIPLE_FAST_OFF = "off";
    /** Archive worker/advisor threads when their MULTIPLE team ends, so they leave the normal history. */
    static final String MULTIPLE_ARCHIVE_CHILD_THREADS = "codex.multiple.archiveChildThreads";

    static int effectiveMultipleMaxWorkers(int configured) {
        return configured < MIN_MULTIPLE_MAX_WORKERS ? DEFAULT_MULTIPLE_MAX_WORKERS
                : Math.min(configured, HARD_MAX_MULTIPLE_WORKERS);
    }

    static final String SVN_BACKEND = "codex.svn.backend";
    static final String SVN_ALLOW_COMMIT = "codex.svn.allowCommit";

    private PreferenceConstants() {
    }

    static String preferredStartupModel(String selectionMode, String lastUsedModel, String configuredModel) {
        if (MODEL_SELECTION_MODE_FIXED.equals(selectionMode)) {
            return nonBlank(configuredModel);
        }
        String remembered = nonBlank(lastUsedModel);
        return remembered == null ? nonBlank(configuredModel) : remembered;
    }

    static boolean usesFixedModel(String selectionMode) {
        return MODEL_SELECTION_MODE_FIXED.equals(selectionMode);
    }

    static String preferredStartupEffort(
            String selectionMode, String lastUsedEffort, String configuredEffort) {
        if (EFFORT_SELECTION_MODE_FIXED.equals(selectionMode)) {
            return nonBlank(configuredEffort);
        }
        String remembered = nonBlank(lastUsedEffort);
        return remembered == null ? nonBlank(configuredEffort) : remembered;
    }

    static boolean usesFixedEffort(String selectionMode) {
        return EFFORT_SELECTION_MODE_FIXED.equals(selectionMode);
    }

    static boolean isRememberedModelDefaultEffort(String effort) {
        return LAST_USED_EFFORT_MODEL_DEFAULT.equals(effort);
    }

    static String storedLastUsedEffort(String effort) {
        String value = nonBlank(effort);
        return value == null ? LAST_USED_EFFORT_MODEL_DEFAULT : value;
    }

    static boolean usesCodexCliPlanCompletion(String behavior) {
        return PLAN_COMPLETION_BEHAVIOR_CODEX_CLI.equals(behavior);
    }

    private static String nonBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
