package jp.updateit.editroom.mcchappy.ui;

import java.net.URI;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;

import jp.updateit.editroom.mcchappy.core.ProjectScope.ProjectRoot;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadSession;

/**
 * Plug-in-lifetime workspace synchronization for both visible and background
 * Codex turns. File-change items get fast directory-level refreshes; commands
 * that may create unknown files get slower project-wide refreshes while running.
 * Refreshes run on one background Job, never on the SWT/UI thread.
 */
final class CodexWorkspaceRefresh implements CodexTurnCoordinator.Observer, AutoCloseable {
    private static final long COALESCE_MILLIS = 300L;
    private final Object lock = new Object();
    private final WorkspaceRefreshPlanner planner = new WorkspaceRefreshPlanner();
    private final Job job = new Job("Synchronize Codex changes with Eclipse workspace") {
        @Override
        protected IStatus run(IProgressMonitor monitor) {
            WorkspaceRefreshPlanner.Batch batch;
            synchronized (lock) {
                if (closed) return Status.CANCEL_STATUS;
                batch = planner.drain(System.currentTimeMillis());
            }
            try {
                if (!batch.isEmpty()) refresh(batch, monitor);
            } finally {
                synchronized (lock) {
                    if (!closed) {
                        planner.afterRefresh(System.currentTimeMillis());
                        long delay = planner.hasPending() ? COALESCE_MILLIS
                                : planner.nextPollDelay(System.currentTimeMillis());
                        if (delay != Long.MAX_VALUE) {
                            // Jobs can reschedule themselves from run(); do not
                            // queue a new Job for every streamed notification.
                            schedule(Math.max(1L, delay));
                        }
                    }
                }
            }
            return Status.OK_STATUS;
        }
    };
    private boolean closed;

    CodexWorkspaceRefresh() {
        job.setSystem(true);
        job.setPriority(Job.DECORATE);
    }

    @Override
    public void onRunReady(CodexTurnCoordinator.Run run, ThreadSession session) {
        synchronized (lock) {
            if (!closed) planner.register(run.localId(), run.submission().cwd(), run.submission().scope());
        }
    }

    @Override
    public void onRunNotification(CodexTurnCoordinator.Run run, String method, Map<String, Object> params) {
        synchronized (lock) {
            if (closed || !run.busy()) return;
            planner.register(run.localId(), run.submission().cwd(), run.submission().scope());
            planner.event(run.localId(), method, params, System.currentTimeMillis());
            if (planner.hasPending()) scheduleSoon();
        }
    }

    @Override
    public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) {
        synchronized (lock) {
            if (closed) return;
            planner.register(run.localId(), run.submission().cwd(), run.submission().scope());
            // Final verification also catches native writes made by commands
            // which do not report fileChange items. Read-only plans do not
            // force an expensive full workspace traversal unless a tool wrote.
            planner.finish(run.localId(), !"plan".equals(run.submission().mode()));
            if (planner.hasPending()) scheduleSoon();
        }
    }

    @Override public void onRunStatus(CodexTurnCoordinator.Run run, String status) { }
    @Override public CompletableFuture<Object> onRunServerRequest(
            CodexTurnCoordinator.Run run, ServerRequest request) { return null; }

    private void scheduleSoon() {
        // Always called with lock held. A scheduled periodic sweep must never
        // postpone a newly completed change by its several-second interval.
        int state = job.getState();
        if (state == Job.WAITING) {
            if (job.cancel()) {
                job.schedule(COALESCE_MILLIS);
            }
            // If cancellation raced with Job.run(), the in-flight worker
            // checks the pending queue again before scheduling its next pass.
        } else if (state == Job.NONE) {
            job.schedule(COALESCE_MILLIS);
        }
        // RUNNING: the worker will recheck the pending queue before rescheduling.
    }

    private void refresh(WorkspaceRefreshPlanner.Batch batch, IProgressMonitor monitor) {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        LinkedHashMap<String, IProject> verifiedProjects = new LinkedHashMap<>();
        for (ProjectRoot project : batch.fullProjects()) {
            IProject resource = checkedProject(root, project);
            if (resource != null && !monitor.isCanceled()) {
                try {
                    resource.refreshLocal(IResource.DEPTH_INFINITE, monitor);
                    verifiedProjects.put(project.name(), resource);
                } catch (org.eclipse.core.runtime.CoreException error) {
                    logRefreshFailure(resource, error);
                }
            }
        }
        // File-change notifications usually include exact paths. Refresh their
        // parent containers (DEPTH_ONE), not just IFile/DEPTH_ZERO: new and
        // deleted files otherwise remain invisible to Package/Project Explorer.
        // An as-yet unknown parent requires discovery from its nearest existing
        // ancestor (DEPTH_INFINITE only for that branch).
        LinkedHashMap<IContainer, Integer> containers = new LinkedHashMap<>();
        for (WorkspaceRefreshPlanner.Target target : batch.paths()) {
            if (monitor.isCanceled()) break;
            if (verifiedProjects.containsKey(target.project().name())) continue;
            IProject project = checkedProject(root, target.project());
            if (project == null) continue;
            Path relative = target.project().path().relativize(target.path());
            Path directParent = relative.getParent();
            if (directParent == null) {
                containers.put(project, IResource.DEPTH_INFINITE);
                continue;
            }
            IContainer found = null;
            for (Path cursor = directParent; cursor != null; cursor = cursor.getParent()) {
                IResource member = project.findMember(org.eclipse.core.runtime.Path.fromOSString(cursor.toString()));
                if (member instanceof IContainer folder && folder.exists()) {
                    found = folder;
                    break;
                }
            }
            if (found == null) found = project;
            int depth = found == project || !found.getProjectRelativePath().toOSString().equals(directParent.toString())
                    ? IResource.DEPTH_INFINITE : IResource.DEPTH_ONE;
            containers.merge(found, depth, (oldDepth, newDepth) ->
                    oldDepth == IResource.DEPTH_INFINITE || newDepth == IResource.DEPTH_INFINITE
                            ? IResource.DEPTH_INFINITE : IResource.DEPTH_ONE);
        }
        for (Map.Entry<IContainer, Integer> entry : containers.entrySet()) {
            if (monitor.isCanceled()) break;
            IContainer container = entry.getKey();
            try {
                container.refreshLocal(entry.getValue(), monitor);
            } catch (org.eclipse.core.runtime.CoreException error) {
                logRefreshFailure(container, error);
            }
        }
    }

    private static IProject checkedProject(IWorkspaceRoot root, ProjectRoot scopeProject) {
        IProject project = root.getProject(scopeProject.name());
        if (!project.exists() || !project.isOpen()) return null;
        URI uri = project.getLocationURI();
        if (uri == null || !"file".equalsIgnoreCase(uri.getScheme())) return null;
        try {
            // Never refresh a different project that was reopened/rebound while
            // this turn was running. The immutable submission scope wins.
            return Path.of(uri).toRealPath().equals(scopeProject.path()) ? project : null;
        } catch (java.io.IOException | RuntimeException error) {
            return null;
        }
    }

    private static void logRefreshFailure(IResource resource, Throwable error) {
        CodexPlugin plugin = CodexPlugin.getDefault();
        if (plugin != null) {
            plugin.getLog().log(new Status(IStatus.WARNING, CodexPlugin.PLUGIN_ID,
                    "Unable to synchronize Codex change: " + resource.getFullPath(), error));
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            closed = true;
            planner.clear();
            job.cancel();
        }
    }
}
