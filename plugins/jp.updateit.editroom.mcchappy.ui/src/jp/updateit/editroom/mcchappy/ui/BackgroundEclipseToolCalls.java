package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import jp.updateit.editroom.mcchappy.core.EclipseDynamicTools;
import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;

/**
 * Keeps opt-in Eclipse tools available when the view is hidden or closed.
 * Uses the execution's immutable scope, not the View's current working projects.
 */
final class BackgroundEclipseToolCalls {
    private BackgroundEclipseToolCalls() { }

    static CompletableFuture<Object> handle(ProjectScope scope, ServerRequest request) {
        if (request == null || !"item/tool/call".equals(request.method())) {
            return null;
        }
        String namespace = JsonValues.string(request.params().get("namespace"));
        String tool = JsonValues.string(request.params().get("tool"));
        if (!EclipseToolRegistry.NAMESPACE.equals(namespace)
                || !EclipseToolRegistry.isEnabled(
                        CodexPlugin.requireDefault().getPreferenceStore(), tool)) {
            return refused("This Eclipse tool is not enabled in Preferences");
        }
        EclipseToolSupport provider = CodexPlugin.requireDefault().eclipseToolSupport();
        if (!provider.availableTools().contains(tool)) {
            return refused("Eclipse tool provider is not available: " + tool);
        }
        Map<String, Object> args = JsonValues.object(request.params().get("arguments"));
        Path path = scopedPath(JsonValues.string(args.get("path")), scope);
        String scopeFailure = scopeFailure(tool, path, scope);
        if (scopeFailure != null) {
            return refused(scopeFailure);
        }
        LinkedHashMap<String, Object> scopedArgs = new LinkedHashMap<>(args);
        scopedArgs.put("__codexWorkspaceRoot", scope.workspaceRoot().toString());
        scopedArgs.put("__codexAllowOutsideWorkspaceReads", scope.allowOutsideWorkspaceReads());
        scopedArgs.put("__codexPathWritable", scope.allowsWrite(path));
        // Pass a canonical absolute path; the Eclipse provider will resolve and
        // validate it once more before touching any resource.
        scopedArgs.put("path", path.toString());
        return provider.execute(namespace, tool, Map.copyOf(scopedArgs), scope.workspaceRoot());
    }

    static String scopeFailure(String tool, Path path, ProjectScope scope) {
        if (scope == null || scope.workspaceRoot() == null) {
            return "The execution has no Eclipse workspace scope";
        }
        if (path == null) {
            return "Missing or invalid Eclipse tool path";
        }
        boolean read = EclipseDynamicTools.INSPECT_DEPENDENCIES.equals(tool)
                || EclipseDynamicTools.GET_PROBLEMS.equals(tool);
        if (read ? !scope.allowsRead(path) : !scope.allowsWrite(path)) {
            return "Eclipse tool path is outside the execution's immutable filesystem scope";
        }
        if (EclipseDynamicTools.CLEAN_PROJECT_BUILD.equals(tool)
                && scope.projects().stream().noneMatch(project -> project.path().equals(path))) {
            return "Clean rebuild requires an exact selected Eclipse project root";
        }
        return null;
    }

    static Path scopedPath(String raw, ProjectScope scope) {
        Path path = scopedPathBeforeNormalization(raw, scope);
        return path == null ? null : path.normalize();
    }

    /** Retain all path components for callers that must reject link traversal before normalizing. */
    static Path scopedPathBeforeNormalization(String raw, ProjectScope scope) {
        if (raw == null || raw.isBlank() || raw.length() > 4_096
                || scope == null || scope.workspaceRoot() == null) {
            return null;
        }
        try {
            Path given = Path.of(raw);
            // Eclipse tools may use /Project/src/F.java instead of a native path.
            String slashPath = raw.replace('\\', '/');
            if (slashPath.startsWith("/")) {
                slashPath = slashPath.substring(1);
            }
            for (ProjectScope.ProjectRoot project : scope.projects()) {
                if (slashPath.equals(project.name())) {
                    return project.path();
                }
                if (slashPath.startsWith(project.name() + "/")) {
                    return project.path().resolve(slashPath.substring(project.name().length() + 1))
                            .toAbsolutePath();
                }
            }
            return (given.isAbsolute() ? given : scope.workspaceRoot().resolve(given))
                    .toAbsolutePath();
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static CompletableFuture<Object> refused(String message) {
        return CompletableFuture.completedFuture(Map.of("success", false,
                "contentItems", List.of(Map.of("type", "inputText", "text", message))));
    }
}
