package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.osgi.framework.BundleContext;

public final class CodexPlugin extends AbstractUIPlugin {
    public static final String PLUGIN_ID = "jp.updateit.editroom.mcchappy.ui";
    private static volatile CodexPlugin instance;
    private CodexUiService service;
    private CodexTurnCoordinator turns;
    private CodexActivityHistory activityHistory;
    private FileChangeSupport fileChanges;
    private CodexRunNotifications runNotifications;
    private CodexWorkspaceRefresh workspaceRefresh;
    private MultipleChildThreadHousekeeping childThreads;
    private EclipseToolSupport eclipseToolSupport;
    private BundleContext bundleContext;

    public static CodexPlugin getDefault() {
        return instance;
    }

    static CodexPlugin requireDefault() {
        CodexPlugin plugin = instance;
        if (plugin == null) {
            throw new IllegalStateException("EDITROOM-mc-chappy plug-in is not active");
        }
        return plugin;
    }

    static String pluginVersion() {
        CodexPlugin plugin = getDefault();
        return plugin == null ? "1.0.0" : plugin.getBundle().getVersion().toString();
    }

    /**
     * Eclipse derived folders (Java output, generated sources) inside the
     * selected projects. A rebuild rewrites them without any Codex edit, so a
     * request comparison must not list their contents.
     */
    static Set<Path> derivedDirectories(List<Path> roots) {
        LinkedHashSet<Path> derived = new LinkedHashSet<>();
        IWorkspaceRoot workspace;
        try { workspace = ResourcesPlugin.getWorkspace().getRoot(); }
        catch (RuntimeException unavailable) { return derived; }
        for (IProject project : workspace.getProjects()) {
            if (!project.isAccessible() || project.getLocation() == null) continue;
            Path location = project.getLocation().toFile().toPath().toAbsolutePath().normalize();
            if (roots.stream().noneMatch(root -> root != null
                    && (location.startsWith(root) || root.startsWith(location)))) continue;
            try {
                project.accept(proxy -> {
                    if (proxy.getType() != IResource.FOLDER) return true;
                    if (!proxy.isDerived()) return true;
                    IPath folder = proxy.requestResource().getLocation();
                    if (folder != null) derived.add(folder.toFile().toPath().toAbsolutePath().normalize());
                    return false;
                }, IResource.NONE);
            } catch (CoreException ignored) { }
        }
        return derived;
    }

    static void logError(String message, Throwable error) {
        CodexPlugin plugin = getDefault();
        if (plugin != null) {
            plugin.getLog().log(new Status(IStatus.ERROR, PLUGIN_ID, message, error));
        }
    }

    static void logInfo(String message) {
        CodexPlugin plugin = getDefault();
        if (plugin != null && message != null && !message.isBlank()) {
            plugin.getLog().log(new Status(IStatus.INFO, PLUGIN_ID, message));
        }
    }

    @Override
    public void start(BundleContext context) throws Exception {
        super.start(context);
        instance = this;
        bundleContext = context;
        PreferenceMigrations.apply(getPreferenceStore());
        // Preferences can be opened before the first View. Apply/OK must also
        // purge a former session's records in that case.
        getPreferenceStore().addPropertyChangeListener(event -> {
            if (PreferenceConstants.SAVE_ACTIVITY.equals(event.getProperty())) {
                activityHistory().setEnabled(getPreferenceStore().getBoolean(PreferenceConstants.SAVE_ACTIVITY));
            }
        });
    }

    @Override
    public void stop(BundleContext context) throws Exception {
        SvnToolCalls.shutdown();
        try {
            java.util.concurrent.CompletableFuture<Void> completedTurns =
                    java.util.concurrent.CompletableFuture.completedFuture(null);
            if (eclipseToolSupport != null) {
                eclipseToolSupport.close();
                eclipseToolSupport = null;
            }
            if (runNotifications != null) {
                runNotifications.close();
                runNotifications = null;
            }
            if (turns != null) {
                turns.close();
                completedTurns = turns.pendingCompletions();
                turns = null;
            }
            if (activityHistory != null) {
                completedTurns = java.util.concurrent.CompletableFuture.allOf(
                        completedTurns, activityHistory.pendingClear());
            }
            if (fileChanges != null || activityHistory != null) {
                FileChangeSupport closingFileChanges = fileChanges;
                try {
                    // turns.close() saves interrupted work too. Let its queued
                    // snapshots reach disk before the OSGi/JVM shutdown ends.
                    // A scan may take 30 seconds. Retain the support instance
                    // even if this bounded shutdown wait times out.
                    if (closingFileChanges != null) {
                        completedTurns = completedTurns.thenCompose(ignored -> closingFileChanges.pendingHistoryWrites());
                    }
                    completedTurns.get(45, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    logError("Interrupted while saving Codex change history", error);
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
                    logError("Could not finish saving Codex change history before shutdown", error);
                }
                fileChanges = null;
            }
            if (workspaceRefresh != null) {
                workspaceRefresh.close();
                workspaceRefresh = null;
            }
            if (service != null) {
                service.close();
                service = null;
            }
        } finally {
            bundleContext = null;
            instance = null;
            super.stop(context);
        }
    }

    synchronized EclipseToolSupport eclipseToolSupport() {
        if (eclipseToolSupport == null) {
            eclipseToolSupport = new EclipseToolSupport(bundleContext);
        }
        return eclipseToolSupport;
    }

    synchronized CodexActivityHistory activityHistory() {
        if (activityHistory == null) {
            var preferences = getPreferenceStore();
            activityHistory = new CodexActivityHistory(getStateLocation().append("activity-v1").toFile().toPath(),
                    service(), preferences.getBoolean(PreferenceConstants.SAVE_ACTIVITY));
        }
        return activityHistory;
    }

    synchronized CodexTurnCoordinator turns() {
        if (turns == null) {
            turns = new CodexTurnCoordinator();
            // Collect the untruncated payload before any View presents it.
            // This observer remains attached when the last View is closed.
            turns.addObserver(new CodexFileChangeTracker(fileChanges(),
                    FileChangeSupport::workspaceCharset, CodexPlugin::derivedDirectories));
            turns.addObserver(activityHistory());
            runNotifications = new CodexRunNotifications();
            turns.addObserver(runNotifications);
            workspaceRefresh = new CodexWorkspaceRefresh();
            turns.addObserver(workspaceRefresh);
            turns.teams().setChildThreads(childThreads());
        }
        return turns;
    }

    /** Names, hides and archives MULTIPLE worker/advisor threads. */
    synchronized MultipleChildThreadHousekeeping childThreads() {
        if (childThreads == null) {
            childThreads = new MultipleChildThreadHousekeeping(
                    new MultipleChildThreadStore(getStateLocation()
                            .append("multiple-child-threads.properties").toFile().toPath()),
                    new MultipleTeamTranscriptStore(getStateLocation()
                            .append("multiple-team-transcript-links.properties").toFile().toPath()),
                    MultipleChildThreadHousekeeping.server(service()),
                    () -> getPreferenceStore().getBoolean(PreferenceConstants.MULTIPLE_ARCHIVE_CHILD_THREADS));
        }
        return childThreads;
    }

    synchronized FileChangeSupport fileChanges() {
        if (fileChanges == null) {
            fileChanges = new FileChangeSupport();
            fileChanges.setHistoryDirectory(getStateLocation().append("change-history-v1").toFile().toPath());
        }
        return fileChanges;
    }

    synchronized CodexUiService service() {
        if (service == null) {
            service = new CodexUiService(
                    () -> WorkspaceProjectScope.resolve(getPreferenceStore()));
        }
        return service;
    }
}
