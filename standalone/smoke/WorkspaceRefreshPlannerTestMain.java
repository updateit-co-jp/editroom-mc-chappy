package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ProjectScope.ProjectRoot;

public final class WorkspaceRefreshPlannerTestMain {
    private WorkspaceRefreshPlannerTestMain() { }

    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory("codex-workspace-refresh-");
        try {
            Path a = Files.createDirectories(work.resolve("project-A"));
            Path b = Files.createDirectories(work.resolve("project-B"));
            ProjectScope scopeA = new ProjectScope(work, List.of(new ProjectRoot("A", a)), true);
            ProjectScope scopeB = new ProjectScope(work, List.of(new ProjectRoot("B", b)), true);
            WorkspaceRefreshPlanner planner = new WorkspaceRefreshPlanner();
            planner.register("run-A", a, scopeA);
            planner.register("run-B", b, scopeB);

            Path sourceA = a.resolve("src/Main.java");
            planner.event("run-A", "item/started", fileChange("edit-A", "src/Main.java"), 1000);
            var started = planner.drain(1200);
            require(started.fullProjects().isEmpty(), "file changes must not scan the whole project");
            require(started.paths().size() == 1 && sourceA.equals(started.paths().get(0).path()),
                    "refresh target must match the file's owning project");
            require(planner.drain(1800).isEmpty(), "avoid refreshing for every streamed delta");
            require(planner.drain(1900).paths().size() == 1,
                    "active file updates require periodic refresh before completion");
            require(planner.nextPollDelay(1900) == WorkspaceRefreshPlanner.FILE_POLL_MILLIS,
                    "active file change poll cadence");

            // A simultaneous command in B must not borrow the currently visible
            // thread's workspace or overwrite A's pending refresh.
            planner.event("run-B", "item/started", command("shell-B"), 2000);
            var bStarted = planner.drain(2250);
            require(bStarted.fullProjects().size() == 1
                    && bStarted.fullProjects().get(0).name().equals("B"),
                    "background commands refresh only their immutable Working Projects");
            require(planner.drain(4500).fullProjects().isEmpty(), "command polling is throttled");
            require(planner.drain(5000).fullProjects().get(0).name().equals("B"),
                    "running shell command triggers project polling");

            planner.event("run-A", "item/completed", fileChange("edit-A", "src/Main.java"), 5200);
            var aFinished = planner.drain(5400);
            require(aFinished.paths().size() == 1 && aFinished.paths().get(0).path().equals(sourceA),
                    "file change completion forces a prompt final refresh");
            planner.event("run-B", "item/completed", command("shell-B"), 5500);
            require(planner.drain(5700).fullProjects().stream().anyMatch(p -> "B".equals(p.name())),
                    "shell completion detects newly created files with no fileChange event");
            // A slow recursive refresh must not immediately re-trigger another
            // expensive recursive refresh while Eclipse is still busy.
            planner.afterRefresh(5900);
            require(planner.nextPollDelay(5900) >= WorkspaceRefreshPlanner.FILE_POLL_MILLIS,
                    "slow refresh must enforce a post-refresh quiet period");
            planner.finish("run-A", true);
            planner.finish("run-B", true);
            require(planner.drain(6000).fullProjects().size() == 2,
                    "final completion refreshes both concurrently modified projects");
            require(planner.nextPollDelay(6000) == Long.MAX_VALUE,
                    "finished turns do not leave periodic refresh jobs running");

            planner.register("run-A-multi", a, scopeA);
            planner.event("run-A-multi", "item/started", fileChange("multi", "src/First.java"), 6100);
            planner.drain(6300);
            planner.event("run-A-multi", "item/updated", fileChange("multi", "src/Second.java"), 6400);
            var multiple = planner.drain(6600);
            require(multiple.paths().size() == 2,
                    "partial fileChange updates must retain prior paths within the same item");
            planner.finish("run-A-multi", false);
            planner.drain(6800);

            // An attempted out-of-scope path must never make the workspace job
            // refresh that path. A missing path list uses a scoped project sweep.
            planner.register("run-A2", a, scopeA);
            planner.event("run-A2", "item/started", fileChange("outside", b + "/Secret.java"), 7000);
            var invalid = planner.drain(7500);
            require(invalid.paths().isEmpty() && invalid.fullProjects().size() == 1
                    && "A".equals(invalid.fullProjects().get(0).name()),
                    "untrusted file paths must not escape the run's project scope");
            planner.finish("run-A2", false);
            planner.drain(8000);
            planner.register("run-plan", a, scopeA);
            planner.finish("run-plan", false);
            require(planner.drain(8500).isEmpty(),
                    "read-only plan completion must not force a costly full scan");
            planner.register("run-fallback", a, scopeA);
            planner.finish("run-fallback", true);
            require(planner.drain(9000).fullProjects().size() == 1,
                    "unknown native edits receive final synchronization");
            checkRenameOverflow(a, scopeA, b, scopeB);
            planner.clear();
            require(planner.drain(10_000).isEmpty(), "shutdown clears outstanding work");
            System.out.println("WorkspaceRefreshPlannerTestMain PASS");
        } finally {
            // Test root is left temporary only if the test fails before cleanup.
            try (var children = Files.list(work)) {
                for (Path project : children.toList()) Files.deleteIfExists(project);
            }
            Files.deleteIfExists(work);
        }
    }

    private static void checkRenameOverflow(Path a, ProjectScope scopeA, Path b, ProjectScope scopeB) {
        var planner = new WorkspaceRefreshPlanner();
        planner.register("A", a, scopeA);
        planner.register("B", b, scopeB);
        var changes = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < 128; i++) {
            changes.add(Map.of("path", "old/File" + i, "kind",
                    Map.of("type", "update", "move_path", "new/File" + i)));
        }
        changes.add(Map.of("path", "./old/File0"));
        changes.add(Map.of("path", b.resolve("outside").toString()));
        Map<String, Object> event = Map.of("item", Map.of("type", "fileChange", "id", "bulk",
                "changes", changes));
        planner.event("A", "item/started", event, 0);
        var exact = planner.drain(0);
        require(exact.paths().size() == 256 && exact.fullProjects().isEmpty(),
                "duplicates and unrelated projects must not cause overflow at exactly 256 paths");

        planner.event("A", "item/completed", fileChange("bulk", "extra/file"), 10);
        var combined = planner.drain(10);
        require(combined.paths().isEmpty() && combined.fullProjects().equals(scopeA.projects()),
                "merging events must not silently discard a new path or refresh another run");

        changes.add(Map.of("path", "extra/file"));
        planner.event("A", "item/started", event, 20);
        require(planner.drain(20).fullProjects().equals(scopeA.projects()),
                "single oversized event must fall back to the run's projects");
        planner.event("A", "item/updated", fileChange("bulk", "one/file"), 30);
        require(planner.drain(30).fullProjects().equals(scopeA.projects()),
                "partial updates must not lose a prior overflow");
        require(planner.drain(20 + WorkspaceRefreshPlanner.COMMAND_POLL_MILLIS)
                .fullProjects().equals(scopeA.projects()), "overflow polling remains scoped");
        planner.event("A", "item/completed", fileChange("bulk", "one/file"), 4000);
        require(planner.drain(4000).fullProjects().equals(scopeA.projects())
                && planner.nextPollDelay(4000) == Long.MAX_VALUE,
                "completion reconciles all paths and releases the watch");
    }

    private static Map<String, Object> fileChange(String id, String path) {
        return Map.of("item", Map.of("type", "fileChange", "id", id,
                "changes", List.of(Map.of("path", path, "kind", "update"))));
    }

    private static Map<String, Object> command(String id) {
        return Map.of("item", Map.of("type", "commandExecution", "id", id));
    }

    private static void require(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }
}
