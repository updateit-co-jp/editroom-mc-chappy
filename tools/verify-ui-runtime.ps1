$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$Build = Join-Path $Root ".ui-runtime-build"
$CoreClasses = Join-Path $Root ".standalone-build/classes"
$Stubs = Join-Path $Build "stubs"
$Classes = Join-Path $Build "classes"

if (-not (Test-Path $CoreClasses)) {
    & (Join-Path $Root "tools/verify-core.ps1")
    if ($LASTEXITCODE -ne 0) { throw "core verification failed" }
}

Remove-Item -Recurse -Force $Build -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force (Join-Path $Stubs "org/eclipse/core/runtime") | Out-Null
New-Item -ItemType Directory -Force (Join-Path $Stubs "org/eclipse/jface/preference") | Out-Null
New-Item -ItemType Directory -Force (Join-Path $Stubs "org/eclipse/swt/widgets") | Out-Null
New-Item -ItemType Directory -Force (Join-Path $Stubs "org/eclipse/swt") | Out-Null
New-Item -ItemType Directory -Force (Join-Path $Stubs "jp/updateit/editroom/mcchappy/ui") | Out-Null
New-Item -ItemType Directory -Force $Classes | Out-Null

@'
package org.eclipse.core.runtime;
public interface IPath {
    IPath append(String value);
    java.io.File toFile();
}
'@ | Set-Content -Encoding UTF8 (Join-Path $Stubs "org/eclipse/core/runtime/IPath.java")

@'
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
'@ | Set-Content -Encoding UTF8 (Join-Path $Stubs "org/eclipse/jface/preference/IPreferenceStore.java")

@'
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
        @Override public boolean getBoolean(String key) { return false; }
        @Override public void setValue(String key, String value) { values.put(key, value); }
    };
    static CodexPlugin requireDefault() { return INSTANCE; }
    static String pluginVersion() { return "1.0.0-test"; }
    static void logError(String message, Throwable error) { }
    IPreferenceStore getPreferenceStore() { return store; }
    EclipseToolSupport eclipseToolSupport() { return new EclipseToolSupport(); }
    IPath getStateLocation() { throw new UnsupportedOperationException(); }
}
'@ | Set-Content -Encoding UTF8 (Join-Path $Stubs "jp/updateit/editroom/mcchappy/ui/CodexPlugin.java")

@'
package org.eclipse.swt;
public class SWTException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public SWTException() { }
    public SWTException(String message) { super(message); }
}
'@ | Set-Content -Encoding UTF8 (Join-Path $Stubs "org/eclipse/swt/SWTException.java")

@'
package org.eclipse.swt.widgets;
public class Display {
    private static final ThreadLocal<Display> CURRENT = new ThreadLocal<>();
    private boolean disposed;
    public static Display getCurrent() { return CURRENT.get(); }
    public boolean isDisposed() { return disposed; }
    public void asyncExec(Runnable runnable) { if (runnable != null) runnable.run(); }
    public void timerExec(int delayMillis, Runnable runnable) { if (runnable != null) runnable.run(); }
}
'@ | Set-Content -Encoding UTF8 (Join-Path $Stubs "org/eclipse/swt/widgets/Display.java")

@'
package jp.updateit.editroom.mcchappy.ui;
final class EclipseToolSupport {
    java.util.Set<String> availableTools() { return java.util.Set.of(); }
    java.util.concurrent.CompletableFuture<Object> execute(String namespace, String tool,
            java.util.Map<String, Object> args, java.nio.file.Path cwd) {
        return java.util.concurrent.CompletableFuture.completedFuture(java.util.Map.of());
    }
}
'@ | Set-Content -Encoding UTF8 (Join-Path $Stubs "jp/updateit/editroom/mcchappy/ui/EclipseToolSupport.java")

$StubSources = Get-ChildItem -Recurse -Filter *.java $Stubs | ForEach-Object { $_.FullName }
& javac --release 21 -encoding UTF-8 -Xlint:all -Werror -d $Classes @StubSources
if ($LASTEXITCODE -ne 0) { throw "UI verification stubs failed to compile" }

$Sources = @(
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceFileOpenPolicy.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ExecutionSettingsPolicy.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceMigrations.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexExecutableNotFoundException.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexExecutableResolver.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ContextModeRuntime.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexStderrSummary.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/AuxiliaryTableRows.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/SwtUiScheduler.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/BoundedTextAccumulator.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/NotificationDispatcher.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/BoundedTaskDispatcher.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/RunEventJournal.java",
    "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexTurnCoordinator.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/MultipleAgentCoordinator.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/MultipleAgentSettings.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TeamTools.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TeamPrompts.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/AgentMode.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceRefreshPlanner.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/BackgroundEclipseToolCalls.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseToolRegistry.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnLatencyTracker.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnActivityTracker.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnTimingStore.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ThreadPropertyFile.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkingProjectNames.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ThreadProjectStore.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ThreadSettingsStore.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/MultipleChildThreadStore.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/MultipleChildThreadHousekeeping.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PlanHandoff.java"),
    (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/RequestUserInputSupport.java"),
    (Join-Path $Root "standalone/smoke/WorkspaceFileOpenPolicyTestMain.java"),
    (Join-Path $Root "standalone/smoke/PlanHandoffTestMain.java"),
    (Join-Path $Root "standalone/smoke/CodexStderrSummaryTestMain.java"),
    (Join-Path $Root "standalone/smoke/AuxiliaryTableRowsTestMain.java"),
    (Join-Path $Root "standalone/smoke/ExecutionSettingsPolicyTestMain.java"),
    (Join-Path $Root "standalone/smoke/SwtUiSchedulerTestMain.java"),
    (Join-Path $Root "standalone/smoke/BoundedTextAccumulatorTestMain.java"),
    (Join-Path $Root "standalone/smoke/NotificationDispatcherTestMain.java"),
    (Join-Path $Root "standalone/smoke/BoundedTaskDispatcherTestMain.java"),
    (Join-Path $Root "standalone/smoke/UiLatencyIsolationTestMain.java"),
    (Join-Path $Root "standalone/smoke/RunEventJournalTestMain.java",
    "standalone/smoke/CodexTurnCoordinatorTestMain.java"),
    (Join-Path $Root "standalone/smoke/WorkspaceRefreshPlannerTestMain.java"),
    (Join-Path $Root "standalone/smoke/BackgroundEclipseToolCallsTestMain.java"),
    (Join-Path $Root "standalone/smoke/RequestUserInputSupportTestMain.java"),
    (Join-Path $Root "standalone/smoke/TurnLatencyTrackerTestMain.java"),
    (Join-Path $Root "standalone/smoke/TurnActivityTrackerTestMain.java"),
    (Join-Path $Root "standalone/smoke/TurnTimingStoreTestMain.java"),
    (Join-Path $Root "standalone/smoke/ThreadSettingsStoreTestMain.java"),
    (Join-Path $Root "standalone/smoke/ProjectScopeReconnectTestMain.java"),
    (Join-Path $Root "standalone/smoke/AgentsMdRuntimeTestMain.java"),
    (Join-Path $Root "standalone/smoke/MultipleAgentCoordinatorTestMain.java"),
    (Join-Path $Root "standalone/smoke/ManagedRuntimeAutoDownloadTestMain.java"),
    (Join-Path $Root "standalone/smoke/EclipseToolRegistryTestMain.java"),
    (Join-Path $Root "standalone/smoke/ContextModeRuntimeTestMain.java")
)
$Classpath = "$Classes;$CoreClasses"
& javac --release 21 -encoding UTF-8 -Xlint:all -Werror -cp $Classpath -d $Classes @Sources
if ($LASTEXITCODE -ne 0) { throw "UI runtime/static compilation failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.WorkspaceFileOpenPolicyTestMain
if ($LASTEXITCODE -ne 0) { throw "workspace file open policy test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.ManagedRuntimeAutoDownloadTestMain `
    (Join-Path $Root "standalone/mock-codex.cmd")
if ($LASTEXITCODE -ne 0) { throw "managed runtime auto-download test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.EclipseToolRegistryTestMain
if ($LASTEXITCODE -ne 0) { throw "Eclipse tool registry test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.ContextModeRuntimeTestMain
if ($LASTEXITCODE -ne 0) { throw "context-mode runtime regression test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.TurnLatencyTrackerTestMain
if ($LASTEXITCODE -ne 0) { throw "turn latency tracker test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.TurnActivityTrackerTestMain
if ($LASTEXITCODE -ne 0) { throw "turn activity tracker test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.TurnTimingStoreTestMain
if ($LASTEXITCODE -ne 0) { throw "turn timing store test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.ThreadSettingsStoreTestMain
if ($LASTEXITCODE -ne 0) { throw "thread settings store test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.ProjectScopeReconnectTestMain `
    (Join-Path $Root "standalone/mock-codex.cmd")
if ($LASTEXITCODE -ne 0) { throw "project-scope reconnect test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.AgentsMdRuntimeTestMain `
    (Join-Path $Root "standalone/mock-codex.cmd")
if ($LASTEXITCODE -ne 0) { throw "AGENTS.md runtime integration test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.PlanHandoffTestMain
if ($LASTEXITCODE -ne 0) { throw "plan handoff test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.CodexStderrSummaryTestMain
if ($LASTEXITCODE -ne 0) { throw "Codex stderr summary test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.AuxiliaryTableRowsTestMain
if ($LASTEXITCODE -ne 0) { throw "auxiliary table rows test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.ExecutionSettingsPolicyTestMain
if ($LASTEXITCODE -ne 0) { throw "execution settings policy test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.RequestUserInputSupportTestMain
if ($LASTEXITCODE -ne 0) { throw "request_user_input support test failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.SwtUiSchedulerTestMain
if ($LASTEXITCODE -ne 0) { throw "SwtUiSchedulerTestMain failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.BoundedTextAccumulatorTestMain
if ($LASTEXITCODE -ne 0) { throw "BoundedTextAccumulatorTestMain failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.NotificationDispatcherTestMain
if ($LASTEXITCODE -ne 0) { throw "NotificationDispatcherTestMain failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.BoundedTaskDispatcherTestMain
if ($LASTEXITCODE -ne 0) { throw "BoundedTaskDispatcherTestMain failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.RunEventJournalTestMain
& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.CodexTurnCoordinatorTestMain
if ($LASTEXITCODE -ne 0) { throw "CodexTurnCoordinatorTestMain failed" }
& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.MultipleAgentCoordinatorTestMain
if ($LASTEXITCODE -ne 0) { throw "MultipleAgentCoordinatorTestMain failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.WorkspaceRefreshPlannerTestMain
if ($LASTEXITCODE -ne 0) { throw "WorkspaceRefreshPlannerTestMain failed" }

& java -cp $Classpath jp.updateit.editroom.mcchappy.ui.BackgroundEclipseToolCallsTestMain
if ($LASTEXITCODE -ne 0) { throw "BackgroundEclipseToolCallsTestMain failed" }

& java -Xmx32m -cp $Classpath jp.updateit.editroom.mcchappy.ui.UiLatencyIsolationTestMain
if ($LASTEXITCODE -ne 0) { throw "UI latency isolation failed" }

Write-Host "UI RUNTIME, EXECUTION SETTINGS, PROJECT-SCOPE RECONNECT, ACTIVITY, REQUEST INPUT, PLAN HANDOFF, TURN TIMING, AND THREAD SETTINGS TESTS PASSED"
