package jp.updateit.editroom.mcchappy.ui;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.jobs.Job;

import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ProjectScope.ProjectRoot;

public final class CodexWorkspaceRefreshTestMain {
    private CodexWorkspaceRefreshTestMain() { }

    public static void main(String[] args) throws Exception {
        Path projectRoot = Files.createTempDirectory("codex-refresh-job-");
        try {
            Files.createDirectories(projectRoot.resolve("src"));
            Files.createDirectories(projectRoot.resolve("dest"));
            List<String> refreshed = new ArrayList<>();
            IContainer folder = resource(IContainer.class, "/A/src", "src", refreshed);
            IContainer dest = resource(IContainer.class, "/A/dest", "dest", refreshed);
            IProject project = (IProject) Proxy.newProxyInstance(
                    IProject.class.getClassLoader(), new Class<?>[]{IProject.class}, (proxy, method, arguments) -> {
                        return switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == arguments[0];
                        case "toString" -> "Project A";
                        case "exists", "isOpen" -> true;
                        case "getLocationURI" -> projectRoot.toUri();
                        case "findMember" -> switch (((org.eclipse.core.runtime.IPath) arguments[0]).toOSString()) {
                            case "src" -> folder;
                            case "dest" -> dest;
                            default -> null;
                        };
                        case "getFullPath" -> org.eclipse.core.runtime.Path.fromOSString("/A");
                        case "getProjectRelativePath" -> org.eclipse.core.runtime.Path.fromOSString("");
                        case "refreshLocal" -> { refreshed.add("/A:" + arguments[0]); yield null; }
                        default -> throw new UnsupportedOperationException(method.getName());
                        };
                    });
            IWorkspaceRoot root = name -> "A".equals(name) ? project : null;
            ResourcesPlugin.use(() -> root);
            ProjectScope scope = new ProjectScope(projectRoot, List.of(new ProjectRoot("A", projectRoot)), true);
            var run = new CodexTurnCoordinator.Run("run-1",
                    new CodexTurnCoordinator.Submission(projectRoot, scope, "default"));
            try (CodexWorkspaceRefresh bridge = new CodexWorkspaceRefresh()) {
                bridge.onRunReady(run, null);
                bridge.onRunNotification(run, "item/started", change("edit", "src/Main.java"));
                bridge.onRunNotification(run, "item/started", change("edit2", "src/Other.java"));
                require(Job.anyScheduled(), "changed files schedule background refresh");
                Job.fireOnce();
                require(refreshed.equals(List.of("/A/src:1")),
                        "two same-directory changes must coalesce into a single DEPTH_ONE refresh");

                refreshed.clear();
                bridge.onRunNotification(run, "item/completed", move("rename", "src/Main.java", "dest/Main.java"));
                Job.fireOnce();
                require(refreshed.equals(List.of("/A/src:1", "/A/dest:1")),
                        "moving between existing folders must refresh both parents before the turn ends: " + refreshed);

                refreshed.clear();
                bridge.onRunNotification(run, "item/completed", change("new", "new-folder/New.java"));
                Job.fireOnce();
                require(refreshed.contains("/A:-1"),
                        "unknown parent directories need recursive discovery from nearest ancestor");

                refreshed.clear();
                bridge.onRunNotification(run, "item/completed", change("bad", "../outside/Secret.java"));
                Job.fireOnce();
                require(refreshed.equals(List.of("/A:-1")),
                        "untrusted outside paths cannot select resources in another workspace project");
                bridge.onRunFinished(run, null);
                refreshed.clear();
                Job.fireOnce();
                require(refreshed.equals(List.of("/A:-1")),
                        "turn completion forces final reconciliation of unknown native edits");
            }
            require(!Job.anyScheduled(), "plugin shutdown cancels outstanding refresh jobs");
            System.out.println("CodexWorkspaceRefreshTestMain PASS");
        } finally {
            Files.deleteIfExists(projectRoot.resolve("src"));
            Files.deleteIfExists(projectRoot.resolve("dest"));
            Files.deleteIfExists(projectRoot);
        }
    }

    private static IContainer resource(Class<IContainer> type, String full, String relative,
            List<String> refreshed) {
        return (IContainer) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "Folder " + full;
                    case "exists" -> true;
                    case "getFullPath" -> org.eclipse.core.runtime.Path.fromOSString(full);
                    case "getProjectRelativePath" -> org.eclipse.core.runtime.Path.fromOSString(relative);
                    case "refreshLocal" -> { refreshed.add(full + ':' + args[0]); yield null; }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Map<String, Object> change(String id, String path) {
        return Map.of("item", Map.of("type", "fileChange", "id", id,
                "changes", List.of(Map.of("path", path, "kind", "update"))));
    }

    private static Map<String, Object> move(String id, String source, String destination) {
        return Map.of("item", Map.of("type", "fileChange", "id", id, "changes", List.of(Map.of(
                "path", source, "kind", Map.of("type", "update", "move_path", destination)))));
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
