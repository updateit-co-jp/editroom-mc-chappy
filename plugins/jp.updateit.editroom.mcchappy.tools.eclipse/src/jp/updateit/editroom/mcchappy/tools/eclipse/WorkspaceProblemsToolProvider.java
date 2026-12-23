package jp.updateit.editroom.mcchappy.tools.eclipse;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;

import jp.updateit.editroom.mcchappy.core.DynamicToolProvider;
import jp.updateit.editroom.mcchappy.core.EclipseDynamicTools;
import jp.updateit.editroom.mcchappy.core.JsonValues;

/** Workspace-only fallback that remains usable when JDT is not installed. */
final class WorkspaceProblemsToolProvider implements DynamicToolProvider, AutoCloseable {
    private static final int MAX_ARGUMENT_PATH_CHARS = 4_096;
    private static final int MAX_MARKER_MESSAGE_CHARS = 1_000;
    private static final int MAX_TOOL_OUTPUT_CHARS = 64_000;

    private final BoundedToolExecutor executor = new BoundedToolExecutor("Codex Eclipse Problems tool");
    private final CleanBuildGuard cleanBuildGuard = new CleanBuildGuard();
    private final String availabilityMessage;

    WorkspaceProblemsToolProvider(String availabilityMessage) {
        this.availabilityMessage = availabilityMessage == null || availabilityMessage.isBlank()
                ? "Eclipse Problems access is available; Java-specific JDT tools are unavailable"
                : availabilityMessage;
    }

    @Override
    public String namespace() {
        return EclipseDynamicTools.NAMESPACE;
    }

    @Override
    public String availabilityMessage() {
        return availabilityMessage;
    }

    @Override
    public Set<String> availableTools() {
        return Set.of(EclipseDynamicTools.GET_PROBLEMS, EclipseDynamicTools.CLEAN_PROJECT_BUILD);
    }

    @Override
    public CompletableFuture<Object> execute(String tool, Map<String, Object> arguments, Path cwd) {
        if (!EclipseDynamicTools.GET_PROBLEMS.equals(tool)
                && !EclipseDynamicTools.CLEAN_PROJECT_BUILD.equals(tool)) {
            return CompletableFuture.completedFuture(failure(
                    "The Eclipse JDT tool provider is unavailable; only get_problems and clean_project_build can run in this installation"));
        }
        Map<String, Object> safeArguments;
        try {
            safeArguments = ToolArguments.copy(arguments);
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.completedFuture(failure(invalid.getMessage()));
        }
        boolean cleanBuild = EclipseDynamicTools.CLEAN_PROJECT_BUILD.equals(tool);
        if (cleanBuild && !cleanBuildGuard.tryReserve()) {
            return CompletableFuture.completedFuture(failure(
                    "A clean build is already queued/running, or the five-second safety interval has not elapsed."));
        }
        return executor.<Object>submit(() -> {
            try {
                String text = cleanBuild
                        ? cleanProjectBuild(safeArguments, cwd)
                        : getProblems(safeArguments, cwd);
                return success(boundedOutput(text));
            } catch (Exception error) {
                return failure(safeError(error));
            }
        }).whenComplete((ignored, error) -> {
            if (cleanBuild) {
                cleanBuildGuard.release();
            }
        }).exceptionally(error -> failure(safeError(error)));
    }

    private String getProblems(Map<String, Object> arguments, Path cwd) throws CoreException {
        String requestedPath = requiredString(arguments, "path");
        IResource scope = resolveResource(requestedPath, cwd);
        if (scope == null || !scope.exists() || scope instanceof IWorkspaceRoot) {
            throw new IllegalArgumentException(
                    "Problems scope must resolve to an open Eclipse project, directory, or file: " + requestedPath);
        }
        IProject project = WorkspaceResourceSecurity.requireReadableOpenProject(
                scope, requestedPath, workspaceRoot(arguments, cwd), allowOutsideWorkspaceReads(arguments));
        String severityValue = optionalString(arguments, "severity");
        int minimumSeverity = switch (severityValue == null ? "info" : severityValue.toLowerCase(Locale.ROOT)) {
        case "error" -> IMarker.SEVERITY_ERROR;
        case "warning" -> IMarker.SEVERITY_WARNING;
        default -> IMarker.SEVERITY_INFO;
        };
        int limit = boundedInt(arguments.get("limit"), 100, 1, 200);
        IMarker[] markers = scope.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_INFINITE);
        ArrayList<Problem> problems = new ArrayList<>();
        for (IMarker marker : markers) {
            if (!marker.exists() || marker.getResource() == null
                    || !WorkspaceResourceSecurity.isReadableInProject(
                            marker.getResource(), project, workspaceRoot(arguments, cwd),
                            allowOutsideWorkspaceReads(arguments))) {
                continue;
            }
            int severity = marker.getAttribute(IMarker.SEVERITY, IMarker.SEVERITY_INFO);
            if (severity < minimumSeverity) {
                continue;
            }
            String path = marker.getResource() == null ? "" : marker.getResource().getFullPath().toPortableString();
            problems.add(new Problem(
                    severity,
                    path,
                    marker.getAttribute(IMarker.LINE_NUMBER, -1),
                    marker.getAttribute(IMarker.MESSAGE, "")));
        }
        problems.sort(Comparator.comparingInt(Problem::severity).reversed()
                .thenComparing(Problem::path)
                .thenComparingInt(Problem::line));
        StringBuilder output = new StringBuilder();
        output.append("# Eclipse Problems\n\nScope: `").append(scope.getFullPath().toPortableString()).append("`\n")
                .append("Matching markers: ").append(problems.size()).append("\n\n");
        int count = Math.min(limit, problems.size());
        if (count == 0) {
            output.append("No matching Problems markers.\n");
        }
        for (int i = 0; i < count; i++) {
            Problem problem = problems.get(i);
            output.append(i + 1).append(". **").append(severityName(problem.severity())).append("** `")
                    .append(problem.path()).append(':').append(problem.line()).append("` — ")
                    .append(oneLine(problem.message(), MAX_MARKER_MESSAGE_CHARS)).append("\n");
        }
        if (problems.size() > count) {
            output.append("\nTruncated: ").append(problems.size() - count).append(" additional marker(s).\n");
        }
        return output.toString();
    }

    private String cleanProjectBuild(Map<String, Object> arguments, Path cwd) throws CoreException {
        requireSelectedProjectWrite(arguments);
        String requestedPath = requiredString(arguments, "path");
        IResource resource = resolveResource(requestedPath, cwd);
        if (!(resource instanceof IProject project) || !project.exists() || !project.isOpen()) {
            throw new IllegalArgumentException(
                    "Clean build path must identify an open Eclipse project root: " + requestedPath);
        }
        WorkspaceResourceSecurity.requireWritableInsideOpenProject(project, requestedPath);
        NullProgressMonitor monitor = new NullProgressMonitor();
        project.refreshLocal(IResource.DEPTH_INFINITE, monitor);
        project.build(IncrementalProjectBuilder.CLEAN_BUILD, monitor);
        project.build(IncrementalProjectBuilder.FULL_BUILD, monitor);
        return "Refreshed, cleaned, and fully rebuilt Eclipse project `"
                + project.getName() + "` (" + project.getFullPath().toPortableString() + ").";
    }

    private static IResource resolveResource(String value, Path cwd) {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        if (value == null || value.isBlank()) {
            if (cwd == null) {
                return root;
            }
            IContainer container = root.getContainerForLocation(org.eclipse.core.runtime.Path.fromOSString(
                    cwd.toAbsolutePath().normalize().toString()));
            return container == null ? root : container;
        }
        try {
            Path candidate = Path.of(value);
            if (!candidate.isAbsolute() && cwd != null) {
                candidate = cwd.resolve(candidate);
            }
            if (candidate.isAbsolute()) {
                org.eclipse.core.runtime.IPath location = org.eclipse.core.runtime.Path.fromOSString(
                        candidate.toAbsolutePath().normalize().toString());
                IResource[] resources = root.findContainersForLocationURI(location.toFile().toURI());
                if (resources.length > 0 && resources[0].exists()) {
                    return resources[0];
                }
                var files = root.findFilesForLocationURI(location.toFile().toURI());
                if (files.length > 0 && files[0].exists()) {
                    return files[0];
                }
            }
        } catch (RuntimeException ignored) {
            // Fall through to workspace-path lookup.
        }
        org.eclipse.core.runtime.IPath workspacePath = new org.eclipse.core.runtime.Path(value);
        IResource resource = workspacePath.segmentCount() == 1
                ? root.getProject(workspacePath.lastSegment())
                : root.findMember(workspacePath);
        return resource != null && resource.exists() ? resource : null;
    }

    private static void requireSelectedProjectWrite(Map<String, Object> arguments) {
        if (!Boolean.TRUE.equals(arguments.get("__codexPathWritable"))) {
            throw new IllegalArgumentException(
                    "Write operation is outside the selected working projects");
        }
    }

    private static Path workspaceRoot(Map<String, Object> arguments, Path fallback) {
        String configured = JsonValues.string(arguments.get("__codexWorkspaceRoot"));
        if (configured != null && !configured.isBlank()) {
            try {
                return Path.of(configured).toAbsolutePath().normalize();
            } catch (RuntimeException ignored) {
                // Fall through to the caller-provided workspace root.
            }
        }
        return fallback == null ? null : fallback.toAbsolutePath().normalize();
    }

    private static boolean allowOutsideWorkspaceReads(Map<String, Object> arguments) {
        return Boolean.TRUE.equals(arguments.get("__codexAllowOutsideWorkspaceReads"))
                || Boolean.TRUE.equals(arguments.get("__codexPathWritable"));
    }

    private static String requiredString(Map<String, Object> arguments, String key) {
        String value = optionalString(arguments, key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing required argument: " + key);
        }
        return value;
    }

    private static String optionalString(Map<String, Object> arguments, String key) {
        String value = JsonValues.string(arguments.get(key));
        if (value != null && value.length() > MAX_ARGUMENT_PATH_CHARS) {
            throw new IllegalArgumentException("Argument " + key + " exceeds "
                    + MAX_ARGUMENT_PATH_CHARS + " characters");
        }
        return value;
    }

    private static int boundedInt(Object value, int fallback, int minimum, int maximum) {
        int number = value instanceof Number numeric ? numeric.intValue() : fallback;
        return Math.max(minimum, Math.min(maximum, number));
    }

    private static Map<String, Object> success(String text) {
        return Map.of(
                "contentItems", List.of(Map.of("type", "inputText", "text", text == null ? "" : text)),
                "success", true);
    }

    private static Map<String, Object> failure(String text) {
        return Map.of(
                "contentItems", List.of(Map.of("type", "inputText", "text", text == null ? "Unknown error" : text)),
                "success", false);
    }

    private static String severityName(int severity) {
        return switch (severity) {
        case IMarker.SEVERITY_ERROR -> "ERROR";
        case IMarker.SEVERITY_WARNING -> "WARNING";
        default -> "INFO";
        };
    }

    private static String oneLine(String value, int limit) {
        String source = value == null ? "" : value;
        StringBuilder output = new StringBuilder(Math.min(source.length(), limit));
        for (int index = 0; index < source.length() && output.length() < limit; index++) {
            char current = source.charAt(index);
            output.append(Character.isISOControl(current) ? ' ' : current);
        }
        String result = output.toString().replaceAll("\\s+", " ").strip();
        return source.length() > limit && !result.isEmpty()
                ? result.substring(0, Math.max(0, result.length() - 1)) + "…"
                : result;
    }

    private static String boundedOutput(String value) {
        String source = value == null ? "" : value;
        return source.length() <= MAX_TOOL_OUTPUT_CHARS
                ? source
                : source.substring(0, MAX_TOOL_OUTPUT_CHARS - 1) + "…";
    }

    private static String safeError(Throwable error) {
        Throwable current = error;
        while (current != null && current.getCause() != null
                && (current instanceof java.util.concurrent.CompletionException
                        || current instanceof java.util.concurrent.ExecutionException)) {
            current = current.getCause();
        }
        String message = current == null ? "Unknown error" : current.getMessage();
        if (message == null || message.isBlank()) {
            message = current == null ? "Unknown error" : current.getClass().getSimpleName();
        }
        return oneLine(message, 2_048);
    }

    @Override
    public void close() {
        executor.close();
    }

    private record Problem(int severity, String path, int line, String message) {
    }

}
