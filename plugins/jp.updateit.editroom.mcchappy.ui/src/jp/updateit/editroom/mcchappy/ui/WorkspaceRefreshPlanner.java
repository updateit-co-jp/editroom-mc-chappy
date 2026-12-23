package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ProjectScope.ProjectRoot;

/**
 * SWT-free, per-run workspace synchronization plan. Only writable project roots
 * from the immutable submission scope can be refreshed. Coalesces notifications
 * from simultaneous Codex processes, including runs whose View is not visible.
 */
final class WorkspaceRefreshPlanner {
    static final long FILE_POLL_MILLIS = 900L;
    static final long COMMAND_POLL_MILLIS = 3_000L;
    private static final int MAX_PATHS_PER_BATCH = 256;
    private static final int MAX_WATCHES_PER_RUN = 64;

    record Target(ProjectRoot project, Path path) { }
    record Batch(List<ProjectRoot> fullProjects, List<Target> paths) {
        boolean isEmpty() { return fullProjects.isEmpty() && paths.isEmpty(); }
    }

    // An empty event may later supply paths. Overflow, on the other hand, must
    // retain the project fallback for every subsequent event of the same item.
    private record Targets(List<Target> files, boolean overflow) {
        static final Targets EMPTY = new Targets(List.of(), false);
        static final Targets OVERFLOW = new Targets(List.of(), true);
        boolean fullProject() { return overflow || files.isEmpty(); }
    }

    private static final class Watch {
        final Targets targets;
        long nextPollAt;
        Watch(Targets targets, long nextPollAt) {
            this.targets = targets;
            this.nextPollAt = nextPollAt;
        }
    }

    private static final class RunState {
        final Path cwd;
        final List<ProjectRoot> projects;
        final LinkedHashMap<String, Watch> active = new LinkedHashMap<>();
        boolean sawWriter;
        RunState(Path cwd, List<ProjectRoot> projects) {
            this.cwd = cwd;
            this.projects = projects;
        }
    }

    private final LinkedHashMap<String, RunState> runs = new LinkedHashMap<>();
    private final LinkedHashMap<String, ProjectRoot> fullProjects = new LinkedHashMap<>();
    private final LinkedHashMap<Path, Target> paths = new LinkedHashMap<>();

    synchronized void register(String runId, Path cwd, ProjectScope scope) {
        if (runId == null || scope == null) return;
        runs.putIfAbsent(runId, new RunState(cwd, List.copyOf(scope.projects())));
    }

    synchronized void event(String runId, String method, Map<String, Object> params, long now) {
        RunState run = runs.get(runId);
        if (run == null || params == null || run.projects.isEmpty()) return;
        if (!"item/started".equals(method) && !"item/updated".equals(method)
                && !"item/completed".equals(method)) return;
        Map<String, Object> item = JsonValues.object(params.get("item"));
        String type = JsonValues.string(item.get("type"));
        if (!"fileChange".equals(type) && !"commandExecution".equals(type)
                && !"dynamicToolCall".equals(type)) return;
        run.sawWriter = true;
        String itemId = JsonValues.string(item.get("id"));
        if (itemId == null || itemId.isBlank()) {
            // Cannot track an active item without identity; still refresh its output.
            enqueue(run, "fileChange".equals(type) ? extractTargets(run, item, null) : Targets.EMPTY);
            return;
        }
        String key = type + ':' + itemId;
        Watch prior = run.active.get(key);
        Targets targets = "fileChange".equals(type) ? extractTargets(run, item, prior) : Targets.EMPTY;
        if ("item/completed".equals(method)) {
            run.active.remove(key);
            enqueue(run, targets);
            return;
        }
        if (prior == null && run.active.size() >= MAX_WATCHES_PER_RUN) {
            // A malformed or extremely noisy producer cannot accumulate an
            // unlimited number of watched item IDs over a long-running turn.
            addFull(run.projects);
            return;
        }
        long cadence = targets.fullProject() ? COMMAND_POLL_MILLIS : FILE_POLL_MILLIS;
        long nextPoll = prior == null || prior.targets.fullProject() != targets.fullProject()
                ? now + cadence : prior.nextPollAt;
        run.active.put(key, new Watch(targets, nextPoll));
        enqueue(run, targets);
    }

    private void enqueue(RunState run, Targets targets) {
        if (targets.fullProject()) addFull(run.projects);
        else addPaths(targets.files());
    }

    synchronized void finish(String runId, boolean finalSweep) {
        RunState run = runs.remove(runId);
        if (run != null && (run.sawWriter || finalSweep)) addFull(run.projects);
    }

    synchronized Batch drain(long now) {
        for (RunState run : runs.values()) {
            for (Watch watch : run.active.values()) {
                if (now < watch.nextPollAt) continue;
                enqueue(run, watch.targets);
                watch.nextPollAt = now + (watch.targets.fullProject() ? COMMAND_POLL_MILLIS : FILE_POLL_MILLIS);
            }
        }
        // A full refresh includes the corresponding targeted refreshes.
        ArrayList<Target> targeted = new ArrayList<>();
        for (Target target : paths.values()) {
            if (!fullProjects.containsKey(projectKey(target.project()))) targeted.add(target);
        }
        Batch batch = new Batch(List.copyOf(fullProjects.values()), List.copyOf(targeted));
        fullProjects.clear();
        paths.clear();
        return batch;
    }

    synchronized void afterRefresh(long now) {
        // Do not hammer a huge Eclipse project continuously when one recursive
        // refresh itself takes longer than the configured poll interval.
        for (RunState run : runs.values()) {
            for (Watch watch : run.active.values()) {
                if (watch.nextPollAt <= now) {
                    watch.nextPollAt = now + (watch.targets.fullProject()
                            ? COMMAND_POLL_MILLIS : FILE_POLL_MILLIS);
                }
            }
        }
    }

    synchronized boolean hasPending() {
        return !fullProjects.isEmpty() || !paths.isEmpty();
    }

    synchronized long nextPollDelay(long now) {
        long next = Long.MAX_VALUE;
        for (RunState run : runs.values()) {
            for (Watch watch : run.active.values()) {
                next = Math.min(next, Math.max(1L, watch.nextPollAt - now));
            }
        }
        return next;
    }

    synchronized void clear() {
        runs.clear();
        fullProjects.clear();
        paths.clear();
    }

    private Targets extractTargets(RunState run, Map<String, Object> item, Watch prior) {
        if (prior != null && prior.targets.overflow()) return Targets.OVERFLOW;
        LinkedHashMap<Path, Target> result = new LinkedHashMap<>();
        if (prior != null) {
            for (Target target : prior.targets.files()) result.put(target.path(), target);
        }
        for (Object raw : JsonValues.array(item.get("changes"))) {
            for (FileChangeRecord.File file : FileChangeRecord.filesFromChange(JsonValues.object(raw))) {
                addTarget(run, file.path(), result);
                if (result.size() > MAX_PATHS_PER_BATCH) return Targets.OVERFLOW;
            }
        }
        return new Targets(List.copyOf(result.values()), false);
    }

    private static void addTarget(RunState run, String value, Map<Path, Target> result) {
        try {
            Path path = Path.of(value);
            if (!path.isAbsolute()) {
                if (run.cwd == null) return;
                path = run.cwd.resolve(path);
            }
            path = path.toAbsolutePath().normalize();
            // Do not select a project from the displayed tab or the global
            // preferences: a background run retains its own immutable scope.
            for (ProjectRoot project : run.projects) {
                if (path.startsWith(project.path())) {
                    result.putIfAbsent(path, new Target(project, path));
                    break;
                }
            }
        } catch (RuntimeException ignored) {
            // Malformed or untrusted protocol path. No unscoped refresh.
        }
    }

    private void addFull(Collection<ProjectRoot> projects) {
        for (ProjectRoot project : projects) {
            fullProjects.put(projectKey(project), project);
        }
    }

    private void addPaths(Collection<Target> targets) {
        for (Target target : targets) {
            if (paths.size() >= MAX_PATHS_PER_BATCH && !paths.containsKey(target.path())) {
                addFull(List.of(target.project()));
            } else {
                paths.put(target.path(), target);
            }
        }
    }

    private static String projectKey(ProjectRoot project) {
        return project.name() + '\u0000' + project.path();
    }
}
