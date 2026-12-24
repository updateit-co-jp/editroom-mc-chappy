#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
BUILD="$ROOT/.ui-runtime-build"
CORE_CLASSES="$ROOT/.standalone-build/classes"
STUBS="$BUILD/stubs"
CLASSES="$BUILD/classes"

if [ ! -d "$CORE_CLASSES" ]; then
  echo "Core verification output is missing; running verify-core.sh first."
  "$ROOT/tools/verify-core.sh"
fi

rm -rf "$BUILD"
mkdir -p "$STUBS/org/eclipse/core/runtime" "$STUBS/org/eclipse/jface/preference" \
  "$STUBS/org/eclipse/swt/widgets" "$STUBS/org/eclipse/swt" "$CLASSES"

cat > "$STUBS/org/eclipse/core/runtime/IPath.java" <<'JAVA'
package org.eclipse.core.runtime;
public interface IPath {
    IPath append(String value);
    java.io.File toFile();
}
JAVA

cat > "$STUBS/org/eclipse/jface/preference/IPreferenceStore.java" <<'JAVA'
package org.eclipse.jface.preference;
public interface IPreferenceStore {
    String getString(String key);
    int getInt(String key);
    boolean getBoolean(String key);
    void setValue(String key, String value);
    default void setValue(String key, boolean value) {
        setValue(key, Boolean.toString(value));
    }
}
JAVA

cat > "$STUBS/org/eclipse/swt/SWTException.java" <<'JAVA'
package org.eclipse.swt;
public class SWTException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public SWTException() { }
    public SWTException(String message) { super(message); }
}
JAVA

cat > "$STUBS/org/eclipse/swt/widgets/Display.java" <<'JAVA'
package org.eclipse.swt.widgets;
public class Display {
    private static final ThreadLocal<Display> CURRENT = new ThreadLocal<>();
    private boolean disposed;
    public static Display getCurrent() { return CURRENT.get(); }
    public boolean isDisposed() { return disposed; }
    public void asyncExec(Runnable runnable) { if (runnable != null) runnable.run(); }
    public void timerExec(int delayMillis, Runnable runnable) { if (runnable != null) runnable.run(); }
}
JAVA

mkdir -p "$STUBS/jp/updateit/editroom/mcchappy/ui"
cat > "$STUBS/jp/updateit/editroom/mcchappy/ui/CodexPlugin.java" <<'JAVA'
package jp.updateit.editroom.mcchappy.ui;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.preference.IPreferenceStore;
final class CodexPlugin {
    private static final CodexPlugin INSTANCE = new CodexPlugin();
    private final java.util.Map<String, String> values = new java.util.concurrent.ConcurrentHashMap<>();
    private final IPreferenceStore store = new IPreferenceStore() {
        @Override public String getString(String key) { return values.getOrDefault(key, ""); }
        @Override public int getInt(String key) {
            String value = values.get(key);
            if (value != null) {
                try { return Integer.parseInt(value); }
                catch (NumberFormatException ignored) { }
            }
            return "codex.historyTimeoutSeconds".equals(key) ? 180 : 60;
        }
        @Override public boolean getBoolean(String key) { return "codex.svn.allowCommit".equals(key) && Boolean.parseBoolean(values.get(key)); }
        @Override public void setValue(String key, String value) { values.put(key, value); }
    };
    static CodexPlugin requireDefault() { return INSTANCE; }
    static String pluginVersion() { return "1.0.0-test"; }
    static void logError(String message, Throwable error) { }
    IPreferenceStore getPreferenceStore() { return store; }
    EclipseToolSupport eclipseToolSupport() { return new EclipseToolSupport(); }
    IPath getStateLocation() { throw new UnsupportedOperationException(); }
}
JAVA

cat > "$STUBS/jp/updateit/editroom/mcchappy/ui/EclipseToolSupport.java" <<'JAVA'
package jp.updateit.editroom.mcchappy.ui;
final class EclipseToolSupport {
    java.util.Set<String> availableTools() { return java.util.Set.of(); }
    java.util.concurrent.CompletableFuture<Object> execute(String namespace, String tool,
            java.util.Map<String, Object> args, java.nio.file.Path cwd) {
        return java.util.concurrent.CompletableFuture.completedFuture(java.util.Map.of());
    }
}
JAVA

# Keep the SVN authority and cancellation code real; only the OSGi service and
# Eclipse charset lookup require host doubles in this standalone harness.
cat > "$STUBS/jp/updateit/editroom/mcchappy/ui/SvnBackendSupport.java" <<'JAVA'
package jp.updateit.editroom.mcchappy.ui;
final class SvnBackendSupport {
    static jp.updateit.editroom.mcchappy.core.svn.SvnBackend.Execution executeWithLabel(String id,
            jp.updateit.editroom.mcchappy.core.svn.SvnResolvedRequest request,
            jp.updateit.editroom.mcchappy.core.svn.SvnExecutionContext context) throws jp.updateit.editroom.mcchappy.core.svn.SvnToolException {
        throw new jp.updateit.editroom.mcchappy.core.svn.SvnToolException("No host SVN backend in the standalone runtime harness");
    }
    static jp.updateit.editroom.mcchappy.core.svn.SvnResult execute(String id,
            jp.updateit.editroom.mcchappy.core.svn.SvnResolvedRequest request,
            jp.updateit.editroom.mcchappy.core.svn.SvnExecutionContext context) throws jp.updateit.editroom.mcchappy.core.svn.SvnToolException {
        throw new jp.updateit.editroom.mcchappy.core.svn.SvnToolException("No host SVN backend in the standalone runtime harness");
    }
}
JAVA
cat > "$STUBS/jp/updateit/editroom/mcchappy/ui/FileChangeSupport.java" <<'JAVA'
package jp.updateit.editroom.mcchappy.ui;
final class FileChangeSupport {
    static java.nio.charset.Charset explicitWorkspaceCharset(java.nio.file.Path path, byte[] bytes) { return null; }
    static java.nio.charset.Charset workspaceCharset(java.nio.file.Path path) {
        return java.nio.charset.StandardCharsets.UTF_8;
    }
}
JAVA

find "$STUBS" -name '*.java' -print > "$BUILD/stub-sources.txt"
javac --release 21 -encoding UTF-8 -Xlint:all -Werror -cp "$CORE_CLASSES" -d "$CLASSES" @"$BUILD/stub-sources.txt"

javac --release 21 -encoding UTF-8 -Xlint:all -Werror \
  -cp "$CLASSES:$CORE_CLASSES" \
  -d "$CLASSES" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceFileOpenPolicy.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ExecutionSettingsPolicy.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceMigrations.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexExecutableNotFoundException.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexExecutableResolver.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ContextModeRuntime.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/SwtUiScheduler.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/BoundedTextAccumulator.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/AuxiliaryTableRows.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexStderrSummary.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/NotificationDispatcher.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/BoundedTaskDispatcher.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/RunEventJournal.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexTurnCoordinator.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/MultipleAgentCoordinator.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/MultipleAgentSettings.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TeamTools.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TeamPrompts.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/AgentMode.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/SvnToolCalls.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/SvnCallRegistry.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceRefreshPlanner.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/BackgroundEclipseToolCalls.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseToolRegistry.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnLatencyTracker.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnActivityTracker.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnTimingStore.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ThreadPropertyFile.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkingProjectNames.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ThreadProjectStore.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ThreadSettingsStore.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/MultipleChildThreadStore.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TeamTurnLink.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/MultipleTeamTranscriptStore.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/MultipleTeamReplies.java" \
  "$ROOT/standalone/smoke/MultipleTeamRepliesTestMain.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/MultipleChildThreadHousekeeping.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PlanHandoff.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/RequestUserInputSupport.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/BoundedToolExecutor.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/CleanBuildGuard.java" \
  "$ROOT/standalone/smoke/WorkspaceFileOpenPolicyTestMain.java" \
  "$ROOT/standalone/smoke/SvnToolCallsTestMain.java" \
  "$ROOT/standalone/smoke/SwtUiSchedulerTestMain.java" \
  "$ROOT/standalone/smoke/NotificationDispatcherTestMain.java" \
  "$ROOT/standalone/smoke/BoundedTaskDispatcherTestMain.java" \
  "$ROOT/standalone/smoke/UiLatencyIsolationTestMain.java" \
  "$ROOT/standalone/smoke/BoundedTextAccumulatorTestMain.java" \
  "$ROOT/standalone/smoke/AuxiliaryTableRowsTestMain.java" \
  "$ROOT/standalone/smoke/CodexStderrSummaryTestMain.java" \
  "$ROOT/standalone/smoke/RequestUserInputSupportTestMain.java" \
  "$ROOT/standalone/smoke/PlanHandoffTestMain.java" \
  "$ROOT/standalone/smoke/ExecutionSettingsPolicyTestMain.java" \
  "$ROOT/standalone/smoke/RunEventJournalTestMain.java" \
  "$ROOT/standalone/smoke/CodexTurnCoordinatorTestMain.java" \
  "$ROOT/standalone/smoke/WorkspaceRefreshPlannerTestMain.java" \
  "$ROOT/standalone/smoke/BackgroundEclipseToolCallsTestMain.java" \
  "$ROOT/standalone/smoke/TurnLatencyTrackerTestMain.java" \
  "$ROOT/standalone/smoke/TurnActivityTrackerTestMain.java" \
  "$ROOT/standalone/smoke/TurnTimingStoreTestMain.java" \
  "$ROOT/standalone/smoke/ThreadSettingsStoreTestMain.java" \
  "$ROOT/standalone/smoke/ProjectScopeReconnectTestMain.java" \
  "$ROOT/standalone/smoke/AgentsMdRuntimeTestMain.java" \
  "$ROOT/standalone/smoke/MultipleAgentCoordinatorTestMain.java" \
  "$ROOT/standalone/smoke/ManagedRuntimeAutoDownloadTestMain.java" \
  "$ROOT/standalone/smoke/EclipseToolRegistryTestMain.java" \
  "$ROOT/standalone/smoke/ContextModeRuntimeTestMain.java" \
  "$ROOT/standalone/smoke/BoundedToolExecutorTestMain.java"

java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.WorkspaceFileOpenPolicyTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.SwtUiSchedulerTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.BoundedTextAccumulatorTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.AuxiliaryTableRowsTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.CodexStderrSummaryTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.NotificationDispatcherTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.BoundedTaskDispatcherTestMain
java -Xmx32m -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.UiLatencyIsolationTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.ManagedRuntimeAutoDownloadTestMain \
  "$ROOT/standalone/mock-codex.sh"
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.EclipseToolRegistryTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.ContextModeRuntimeTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.tools.eclipse.BoundedToolExecutorTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.TurnLatencyTrackerTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.TurnActivityTrackerTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.TurnTimingStoreTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.ThreadSettingsStoreTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.SvnToolCallsTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.ProjectScopeReconnectTestMain \
  "$ROOT/standalone/mock-codex.sh"
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.AgentsMdRuntimeTestMain \
  "$ROOT/standalone/mock-codex.sh"
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.PlanHandoffTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.BackgroundEclipseToolCallsTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.RunEventJournalTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.CodexTurnCoordinatorTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.MultipleAgentCoordinatorTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.MultipleTeamRepliesTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.WorkspaceRefreshPlannerTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.ExecutionSettingsPolicyTestMain
java -cp "$CLASSES:$CORE_CLASSES" jp.updateit.editroom.mcchappy.ui.RequestUserInputSupportTestMain

echo "UI RUNTIME, EXECUTION SETTINGS, PROJECT-SCOPE RECONNECT, ACTIVITY, REQUEST INPUT, PLAN HANDOFF, TURN TIMING, AND THREAD SETTINGS TESTS PASSED"
