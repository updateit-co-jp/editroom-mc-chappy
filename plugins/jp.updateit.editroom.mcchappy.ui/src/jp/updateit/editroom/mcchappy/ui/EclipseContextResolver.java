package jp.updateit.editroom.mcchappy.ui;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IAdaptable;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.ITreeContentProvider;
import org.eclipse.jface.viewers.StructuredViewer;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;

import jp.updateit.editroom.mcchappy.core.ProjectScope;

final class EclipseContextResolver {
    static final String PROBLEMS_VIEW_ID = "org.eclipse.ui.views.ProblemView";
    static final String CONSOLE_VIEW_ID = "org.eclipse.ui.console.ConsoleView";
    private static final int MAX_FILE_BYTES = 200_000;
    private static final int MAX_ATTACHMENT_CONTENT_CHARS = 200_000;
    private static final int MAX_ATTACHMENT_LABEL_CHARS = 512;
    private static final int MAX_PROBLEM_MESSAGE_CHARS = 1_000;
    private static final int MAX_PROBLEM_CONTENT_CHARS = 200_000;
    private static final int MAX_PROBLEMS = 5_000;
    private static final int MAX_PROBLEM_TREE_ELEMENTS = 20_000;

    record Context(Path cwd, Path activeProject, IEditorPart editor) {
    }

    record Attachment(String label, String content, Path sourcePath) {
        Attachment(String label, String content) {
            this(label, content, null);
        }

        Attachment {
            label = boundedText(label == null ? "Context" : label, MAX_ATTACHMENT_LABEL_CHARS);
            content = boundedText(content == null ? "" : content, MAX_ATTACHMENT_CONTENT_CHARS);
            sourcePath = sourcePath == null ? null : sourcePath.toAbsolutePath().normalize();
        }

        private static String boundedText(String value, int limit) {
            if (value.length() <= limit) {
                return value;
            }
            return value.substring(0, Math.max(0, limit - 1)) + "…";
        }

        @Override
        public String toString() {
            return label;
        }
    }

    Context resolve() {
        IWorkbenchPage page = activePage();
        if (page == null) {
            return new Context(resolveWorkspacePath(), null, null);
        }
        IEditorPart editor = page.getActiveEditor();
        return new Context(resolveWorkspacePath(), resolveProjectPath(editor), editor);
    }


    Path activeProjectPath() {
        IWorkbenchPage page = activePage();
        return page == null ? null : resolveProjectPath(page.getActiveEditor());
    }

    Attachment editorSelection() {
        IWorkbenchPage page = activePage();
        IEditorPart editor = page == null ? null : page.getActiveEditor();
        if (editor == null || editor.getSite().getSelectionProvider() == null) {
            return null;
        }
        ISelection selection = editor.getSite().getSelectionProvider().getSelection();
        if (!(selection instanceof ITextSelection textSelection) || textSelection.isEmpty()) {
            return null;
        }
        IEditorInput input = editor.getEditorInput();
        String file = input.getName();
        Path sourcePath = null;
        if (input instanceof IFileEditorInput fileInput) {
            IFile resource = fileInput.getFile();
            file = resource.getProjectRelativePath().toPortableString();
            if (resource.getLocation() != null) {
                sourcePath = resource.getLocation().toFile().toPath();
            }
        }
        int startLine = textSelection.getStartLine() + 1;
        int endLine = textSelection.getEndLine() + 1;
        String content = "Eclipse editor selection:\nFile: " + file
                + "\nLines: " + startLine + "-" + endLine
                + "\n```\n" + textSelection.getText() + "\n```";
        return new Attachment("Selection: " + file + " L" + startLine + "-" + endLine, content, sourcePath);
    }

    List<Attachment> attachmentsFromWorkbenchSelection(Object data, ProjectScope projectScope) {
        if (!(data instanceof IStructuredSelection structured)) {
            return List.of();
        }
        LinkedHashMap<Path, Attachment> result = new LinkedHashMap<>();
        for (Object element : structured.toList()) {
            IFile file = file(element);
            Path location = file == null || file.getLocation() == null
                    ? null
                    : file.getLocation().toFile().toPath();
            if (file == null || !file.exists() || !allows(projectScope, location)) {
                continue;
            }
            Path identity = location.toAbsolutePath().normalize();
            if (result.containsKey(identity)) {
                continue;
            }
            Attachment attachment = fileAttachment(file);
            if (attachment != null) {
                result.put(identity, attachment);
            }
        }
        return List.copyOf(result.values());
    }

    List<Attachment> attachmentsFromPaths(String[] paths, ProjectScope projectScope) {
        if (paths == null || paths.length == 0) {
            return List.of();
        }
        LinkedHashMap<Path, Attachment> result = new LinkedHashMap<>();
        for (String value : paths) {
            if (value == null || value.isBlank()) {
                continue;
            }
            try {
                Path path = Path.of(value).toAbsolutePath().normalize();
                if (result.containsKey(path) || !Files.isRegularFile(path) || !allows(projectScope, path)) {
                    continue;
                }
                Attachment attachment = pathAttachment(path);
                if (attachment != null) {
                    result.put(path, attachment);
                }
            } catch (RuntimeException ignored) {
                // Ignore invalid native drop paths.
            }
        }
        return List.copyOf(result.values());
    }

    List<Attachment> selectedProblems(ProjectScope projectScope) {
        IWorkbenchPage page = activePage();
        if (page == null) {
            return List.of();
        }
        IViewPart view = page.findView(PROBLEMS_VIEW_ID);
        ISelection selection = view != null && view.getSite().getSelectionProvider() != null
                ? view.getSite().getSelectionProvider().getSelection()
                : page.getSelection(PROBLEMS_VIEW_ID);
        if (!(selection instanceof IStructuredSelection structured) || structured.isEmpty()) {
            return List.of();
        }

        ITreeContentProvider tree = null;
        if (view != null && view.getSite().getSelectionProvider() instanceof StructuredViewer viewer
                && viewer.getContentProvider() instanceof ITreeContentProvider provider) {
            tree = provider;
        }
        LinkedHashMap<String, IMarker> markers = new LinkedHashMap<>();
        Set<Object> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Object element : structured.toList()) {
            collectMarkers(element, tree, visited, markers);
            if (markers.size() >= MAX_PROBLEMS) {
                break;
            }
        }
        if (markers.isEmpty()) {
            return List.of();
        }
        List<IMarker> ordered = new ArrayList<>(markers.values());
        ordered.removeIf(marker -> !allows(projectScope, markerLocation(marker)));
        if (ordered.isEmpty()) {
            return List.of();
        }
        ordered.sort(Comparator
                .comparingInt(EclipseContextResolver::severitySort)
                .thenComparing(EclipseContextResolver::markerPath)
                .thenComparingInt(EclipseContextResolver::markerLine));

        if (ordered.size() == 1) {
            Attachment one = problemAttachment(ordered.get(0));
            return one == null ? List.of() : List.of(one);
        }
        StringBuilder content = new StringBuilder("Eclipse Problems selection (all descendants):\n");
        int added = 0;
        for (IMarker marker : ordered) {
            Attachment item = problemAttachment(marker);
            if (item == null) {
                continue;
            }
            content.append("\n---\n").append(item.content());
            added++;
        }
        if (added == 0) {
            return List.of();
        }
        if (markers.size() >= MAX_PROBLEMS) {
            content.append("\n\n[truncated after ").append(MAX_PROBLEMS).append(" Problems entries]");
        }
        return List.of(new Attachment("Problems: " + added + " entries", content.toString()));
    }

    Attachment consoleSelection() {
        IWorkbenchPage page = activePage();
        if (page == null) {
            return null;
        }
        ISelection selection = page.getSelection(CONSOLE_VIEW_ID);
        if (!(selection instanceof ITextSelection textSelection) || textSelection.isEmpty()) {
            return null;
        }
        String text = stripAnsi(textSelection.getText());
        if (text.length() > 50_000) {
            text = text.substring(0, 50_000) + "\n[truncated by EDITROOM-mc-chappy]";
        }
        return new Attachment("Console selection: " + text.lines().count() + " lines",
                "Eclipse console selection:\n```text\n" + text + "\n```");
    }

    private static void collectMarkers(Object root, ITreeContentProvider tree, Set<Object> visited,
            Map<String, IMarker> markers) {
        if (root == null || markers.size() >= MAX_PROBLEMS) {
            return;
        }
        Deque<Object> pending = new ArrayDeque<>();
        pending.add(root);
        int traversed = 0;
        while (!pending.isEmpty() && markers.size() < MAX_PROBLEMS
                && traversed++ < MAX_PROBLEM_TREE_ELEMENTS) {
            Object element = pending.removeFirst();
            if (element == null || !visited.add(element)) {
                continue;
            }
            IMarker marker = marker(element);
            if (marker != null && marker.exists()) {
                markers.putIfAbsent(markerKey(marker), marker);
                continue;
            }
            if (tree != null) {
                Object[] children;
                try {
                    children = tree.getChildren(element);
                } catch (RuntimeException error) {
                    children = null;
                }
                if (children != null) {
                    for (Object child : children) {
                        if (child != null && pending.size() < MAX_PROBLEM_TREE_ELEMENTS) {
                            pending.addLast(child);
                        }
                    }
                }
            }
        }
    }

    private Attachment fileAttachment(IFile file) {
        Path location = file.getLocation() == null ? null : file.getLocation().toFile().toPath();
        String workspacePath = file.getFullPath().toPortableString();
        try (InputStream input = file.getContents(true)) {
            Charset charset = charset(file);
            return attachmentFromBytes(workspacePath, location, readLimited(input), charset);
        } catch (CoreException | IOException error) {
            if (location != null) {
                return pathAttachment(location);
            }
            return new Attachment("File: " + workspacePath,
                    "Eclipse workspace file:\nPath: " + workspacePath + "\n[content could not be read: "
                            + safeMessage(error) + "]", location);
        }
    }

    private Attachment pathAttachment(Path path) {
        try (InputStream input = Files.newInputStream(path)) {
            return attachmentFromBytes(path.toString(), path, readLimited(input), StandardCharsets.UTF_8);
        } catch (IOException error) {
            return new Attachment("File: " + path.getFileName(),
                    "File context:\nPath: " + path + "\n[content could not be read: " + safeMessage(error) + "]", path);
        }
    }

    private static Attachment attachmentFromBytes(String displayPath, Path localPath, LimitedBytes data,
            Charset charset) {
        String path = localPath == null ? displayPath : localPath.toAbsolutePath().normalize().toString();
        if (isBinary(data.bytes())) {
            return new Attachment("File: " + shortPath(displayPath),
                    "File context:\nPath: " + path + "\n[Binary file; use the path with an appropriate tool if needed.]",
                    localPath);
        }
        String text = new String(data.bytes(), charset == null ? StandardCharsets.UTF_8 : charset);
        StringBuilder content = new StringBuilder();
        content.append("File context:\nPath: ").append(path).append("\n```")
                .append(language(displayPath)).append('\n').append(text);
        if (data.truncated()) {
            content.append("\n[truncated by EDITROOM-mc-chappy after ").append(MAX_FILE_BYTES).append(" bytes]");
        }
        if (!text.endsWith("\n")) {
            content.append('\n');
        }
        content.append("```");
        return new Attachment("File: " + shortPath(displayPath), content.toString(), localPath);
    }

    private static LimitedBytes readLimited(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(MAX_FILE_BYTES, 32_768));
        byte[] buffer = new byte[8192];
        int total = 0;
        boolean truncated = false;
        while (true) {
            int read = input.read(buffer);
            if (read < 0) {
                break;
            }
            int remaining = MAX_FILE_BYTES - total;
            if (remaining <= 0) {
                truncated = true;
                break;
            }
            int copy = Math.min(read, remaining);
            output.write(buffer, 0, copy);
            total += copy;
            if (copy < read) {
                truncated = true;
                break;
            }
        }
        return new LimitedBytes(output.toByteArray(), truncated);
    }

    private static Charset charset(IFile file) {
        try {
            return Charset.forName(file.getCharset(true));
        } catch (Exception ignored) {
            return StandardCharsets.UTF_8;
        }
    }

    private static boolean isBinary(byte[] bytes) {
        int sample = Math.min(bytes.length, 4096);
        for (int i = 0; i < sample; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private static Attachment problemAttachment(IMarker marker) {
        if (marker == null || !marker.exists()) {
            return null;
        }
        try {
            String message = boundedProblemText(marker.getAttribute(IMarker.MESSAGE, ""));
            int line = marker.getAttribute(IMarker.LINE_NUMBER, -1);
            int severity = marker.getAttribute(IMarker.SEVERITY, IMarker.SEVERITY_INFO);
            String path = markerPath(marker);
            String severityName = severityName(severity);
            String content = "Eclipse problem:\nSeverity: " + severityName
                    + "\nFile: " + path
                    + "\nLine: " + line
                    + "\nMessage: " + message;
            return new Attachment("Problem: " + shortText(message, 60), content);
        } catch (RuntimeException ignored) {
            return null;
        }
    }


    private static String boundedProblemText(String value) {
        String source = value == null ? "" : value;
        StringBuilder output = new StringBuilder(Math.min(source.length(), MAX_PROBLEM_MESSAGE_CHARS));
        for (int index = 0; index < source.length() && output.length() < MAX_PROBLEM_MESSAGE_CHARS; index++) {
            char current = source.charAt(index);
            output.append(Character.isISOControl(current) ? ' ' : current);
        }
        String result = output.toString().replaceAll("\\s+", " ").strip();
        return source.length() > MAX_PROBLEM_MESSAGE_CHARS && !result.isEmpty()
                ? result.substring(0, Math.max(0, result.length() - 1)) + "…"
                : result;
    }

    private static boolean allows(ProjectScope projectScope, Path path) {
        return projectScope != null && path != null && projectScope.allowsRead(path);
    }

    private static Path markerLocation(IMarker marker) {
        IResource resource = marker == null ? null : marker.getResource();
        if (resource == null || resource.getLocationURI() == null
                || !"file".equalsIgnoreCase(resource.getLocationURI().getScheme())) {
            return null;
        }
        try {
            return Path.of(resource.getLocationURI()).toAbsolutePath().normalize();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Path resolveWorkspacePath() {
        var root = ResourcesPlugin.getWorkspace().getRoot();
        if (root.getLocationURI() == null || !"file".equalsIgnoreCase(root.getLocationURI().getScheme())) {
            return null;
        }
        try {
            return Path.of(root.getLocationURI()).toAbsolutePath().normalize();
        } catch (RuntimeException error) {
            return null;
        }
    }

    private Path resolveProjectPath(IEditorPart editor) {
        if (editor == null) {
            return null;
        }
        IEditorInput input = editor.getEditorInput();
        if (!(input instanceof IFileEditorInput fileInput)) {
            return null;
        }
        IProject project = fileInput.getFile().getProject();
        if (project.getLocation() == null) {
            return null;
        }
        return project.getLocation().toFile().toPath();
    }

    private static IFile file(Object element) {
        if (element instanceof IFile file) {
            return file;
        }
        if (element instanceof IAdaptable adaptable) {
            IFile file = adaptable.getAdapter(IFile.class);
            if (file != null) {
                return file;
            }
            IResource resource = adaptable.getAdapter(IResource.class);
            return resource instanceof IFile result ? result : null;
        }
        return null;
    }

    private static IMarker marker(Object element) {
        if (element instanceof IMarker marker) {
            return marker;
        }
        if (element instanceof IAdaptable adaptable) {
            return adaptable.getAdapter(IMarker.class);
        }
        return null;
    }

    private static IWorkbenchPage activePage() {
        try {
            var workbench = PlatformUI.getWorkbench();
            if (workbench == null || workbench.getActiveWorkbenchWindow() == null) {
                return null;
            }
            return workbench.getActiveWorkbenchWindow().getActivePage();
        } catch (IllegalStateException error) {
            return null;
        }
    }

    private static String markerKey(IMarker marker) {
        return markerPath(marker) + ':' + marker.getId();
    }

    private static String markerPath(IMarker marker) {
        return marker == null || marker.getResource() == null
                ? ""
                : marker.getResource().getFullPath().toPortableString();
    }

    private static int markerLine(IMarker marker) {
        return marker == null ? -1 : marker.getAttribute(IMarker.LINE_NUMBER, -1);
    }

    private static int severitySort(IMarker marker) {
        int severity = marker == null ? IMarker.SEVERITY_INFO
                : marker.getAttribute(IMarker.SEVERITY, IMarker.SEVERITY_INFO);
        return -severity;
    }

    private static String severityName(int severity) {
        return switch (severity) {
        case IMarker.SEVERITY_ERROR -> "ERROR";
        case IMarker.SEVERITY_WARNING -> "WARNING";
        default -> "INFO";
        };
    }

    private static String shortText(String value, int maximum) {
        if (value == null) {
            return "";
        }
        String oneLine = value.replace('\n', ' ').replace('\r', ' ').strip();
        return oneLine.length() <= maximum ? oneLine : oneLine.substring(0, maximum - 1) + "…";
    }

    private static String shortPath(String value) {
        if (value == null || value.isBlank()) {
            return "file";
        }
        String normalized = value.replace('\\', '/');
        String[] parts = normalized.split("/");
        if (parts.length <= 3) {
            return normalized;
        }
        return "…/" + parts[parts.length - 2] + "/" + parts[parts.length - 1];
    }

    private static String language(String path) {
        if (path == null) {
            return "text";
        }
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot == path.length() - 1) {
            return "text";
        }
        String extension = path.substring(dot + 1).toLowerCase(Locale.ROOT);
        return switch (extension) {
        case "java" -> "java";
        case "json" -> "json";
        case "xml", "xsd", "xsl" -> "xml";
        case "yaml", "yml" -> "yaml";
        case "md" -> "markdown";
        case "sh", "bash", "zsh" -> "shell";
        case "js", "mjs", "cjs" -> "javascript";
        case "ts", "tsx" -> "typescript";
        case "py" -> "python";
        case "sql" -> "sql";
        case "properties", "ini", "conf", "txt", "log" -> "text";
        default -> extension;
        };
    }

    private static String safeMessage(Throwable error) {
        if (error == null) {
            return "unknown error";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private static String stripAnsi(String value) {
        return value == null ? "" : value.replaceAll("\\x1B\\[[;\\d]*[ -/]*[@-~]", "");
    }

    private record LimitedBytes(byte[] bytes, boolean truncated) {
    }
}
