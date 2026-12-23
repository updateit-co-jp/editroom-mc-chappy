package jp.updateit.editroom.mcchappy.ui;

import org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer;
import org.eclipse.core.runtime.preferences.DefaultScope;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;

import jp.updateit.editroom.mcchappy.core.CodexReleaseInstaller;

public final class CodexPreferenceInitializer extends AbstractPreferenceInitializer {
    @Override
    public void initializeDefaultPreferences() {
        IEclipsePreferences defaults = DefaultScope.INSTANCE.getNode(CodexPlugin.PLUGIN_ID);
        defaults.put(PreferenceConstants.RUNTIME_MODE, PreferenceConstants.RUNTIME_MODE_MANAGED);
        defaults.put(PreferenceConstants.EXECUTABLE, "");
        defaults.put(PreferenceConstants.CHANGE_HISTORY_EXCLUSIONS, jp.updateit.editroom.mcchappy.core.ChangeHistoryExclusions.DEFAULTS);
        defaults.put(PreferenceConstants.SNAPSHOT_STORAGE_MODE, "memory");
        defaults.putInt(PreferenceConstants.SNAPSHOT_LIMIT_MIB, WorkspaceChangeCapture.DEFAULT_SPOOL_MIB);
        defaults.put(PreferenceConstants.TEXT_FILE_EXTENSIONS, WorkspaceChangeCapture.DEFAULT_TEXT_EXTENSIONS);
        defaults.put(PreferenceConstants.MANAGED_VERSION, CodexReleaseInstaller.DEFAULT_VERSION);
        defaults.putInt(PreferenceConstants.REQUEST_TIMEOUT_SECONDS, 60);
        defaults.putInt(PreferenceConstants.HISTORY_TIMEOUT_SECONDS, 180);
        defaults.putInt(PreferenceConstants.MAX_PARALLEL_TURNS,
                PreferenceConstants.DEFAULT_MAX_PARALLEL_TURNS);
        defaults.put(PreferenceConstants.MODEL_SELECTION_MODE,
                PreferenceConstants.MODEL_SELECTION_MODE_LAST_USED);
        defaults.put(PreferenceConstants.DEFAULT_MODEL, "");
        defaults.put(PreferenceConstants.LAST_USED_MODEL, "");
        defaults.put(PreferenceConstants.EFFORT_SELECTION_MODE,
                PreferenceConstants.EFFORT_SELECTION_MODE_LAST_USED);
        defaults.put(PreferenceConstants.DEFAULT_EFFORT, "");
        defaults.put(PreferenceConstants.LAST_USED_EFFORT, "");
        defaults.putBoolean(PreferenceConstants.FAST_MODE_ENABLED, false);
        defaults.put(PreferenceConstants.PLAN_COMPLETION_BEHAVIOR,
                PreferenceConstants.PLAN_COMPLETION_BEHAVIOR_DO_NOTHING);
        defaults.put(PreferenceConstants.CHAT_FONT, "");
        defaults.put(PreferenceConstants.CHANGED_FILE_PATH, PreferenceConstants.ChangedFilePath.DUPLICATES.name());
        defaults.put(PreferenceConstants.EXPLORER_TARGET, PreferenceConstants.EXPLORER_PROJECT);
        defaults.putInt(PreferenceConstants.CHAT_FONT_SIZE, -1);
        defaults.putInt(PreferenceConstants.UI_FONT_SIZE, 0);
        defaults.putBoolean(PreferenceConstants.CONFIRM_IN_SCOPE_FILE_CHANGES, false);
        defaults.putBoolean(PreferenceConstants.COMPUTER_USE_ENABLED, false);
        defaults.putBoolean(PreferenceConstants.BROWSER_AUTOMATION_ENABLED, false);
        defaults.putBoolean(PreferenceConstants.CHAT_WEB_VIEW_ENABLED, true);
        defaults.putBoolean(PreferenceConstants.CHAT_WEB_BUNDLED_FONT, true);
        defaults.putBoolean(PreferenceConstants.SAVE_ACTIVITY, true);
        defaults.putBoolean(PreferenceConstants.CHAT_AUTO_SCROLL, true);
        defaults.putBoolean(PreferenceConstants.CHAT_CONVERSATION_ONLY, false);
        defaults.put(PreferenceConstants.WORKING_PROJECTS, "");
        defaults.putBoolean(PreferenceConstants.ALLOW_OUTSIDE_WORKSPACE_READS, true);
        defaults.put(PreferenceConstants.AGENTS_MD_SOURCE, PreferenceConstants.AGENTS_MD_SOURCE_WORKSPACE);
        defaults.put(PreferenceConstants.AGENTS_MD_CUSTOM_PATH, "");
        defaults.put(PreferenceConstants.UI_LANGUAGE, PreferenceConstants.UI_LANGUAGE_SYSTEM);
        defaults.putBoolean(PreferenceConstants.CONTEXT_MODE_ENABLED, false);
        defaults.put(PreferenceConstants.CONTEXT_MODE_COMMAND, "");
        defaults.put(PreferenceConstants.CONTEXT_MODE_VERSION, "latest");
        defaults.putBoolean(PreferenceConstants.CONTEXT_MODE_DISABLED_BY_DEFAULT_MIGRATED, false);

        defaults.put(PreferenceConstants.SVN_BACKEND, "subclipse");
        defaults.putInt(PreferenceConstants.MULTIPLE_MAX_WORKERS,
                PreferenceConstants.DEFAULT_MULTIPLE_MAX_WORKERS);
        defaults.put(PreferenceConstants.MULTIPLE_WORKER_MODEL, "");
        defaults.put(PreferenceConstants.MULTIPLE_WORKER_EFFORT, PreferenceConstants.MULTIPLE_EFFORT_INHERIT);
        defaults.put(PreferenceConstants.MULTIPLE_ADVISOR_MODEL, "");
        defaults.put(PreferenceConstants.MULTIPLE_ADVISOR_EFFORT, PreferenceConstants.MULTIPLE_EFFORT_INHERIT);
        defaults.put(PreferenceConstants.MULTIPLE_WORKER_FAST, PreferenceConstants.MULTIPLE_FAST_INHERIT);
        defaults.put(PreferenceConstants.MULTIPLE_ADVISOR_FAST, PreferenceConstants.MULTIPLE_FAST_INHERIT);
        defaults.putBoolean(PreferenceConstants.MULTIPLE_ARCHIVE_CHILD_THREADS, true);
        defaults.putBoolean(PreferenceConstants.SVN_ALLOW_COMMIT, false);

        // Eclipse-hosted tools can modify source files or expose workspace metadata.
        // They are deliberately opt-in and disabled on fresh installations.
        defaults.putBoolean(PreferenceConstants.ECLIPSE_TOOLS_ENABLED, false);
        defaults.putBoolean(PreferenceConstants.TOOL_DEPENDENCIES, false);
        defaults.putBoolean(PreferenceConstants.TOOL_FORMAT, false);
        defaults.putBoolean(PreferenceConstants.TOOL_ORGANIZE_IMPORTS, false);
        defaults.putBoolean(PreferenceConstants.TOOL_PROBLEMS, false);
        defaults.putBoolean(PreferenceConstants.TOOL_CLEAN_PROJECT_BUILD, false);
    }
}
