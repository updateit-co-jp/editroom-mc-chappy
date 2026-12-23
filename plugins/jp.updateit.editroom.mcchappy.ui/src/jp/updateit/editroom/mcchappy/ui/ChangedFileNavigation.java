package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IPageLayout;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.part.ISetSelectionTarget;
import org.eclipse.ui.part.IShowInTarget;
import org.eclipse.ui.part.ShowInContext;

import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.TurnTranscript;

/** Workspace navigation without a mandatory JDT UI dependency. */
final class ChangedFileNavigation {
    private static final String PACKAGE_EXPLORER = "org.eclipse.jdt.ui.PackageExplorer";
    private ChangedFileNavigation() { }

    record PathLabels(String original, String project, String relative) { }

    /**
     * Legacy snapshots can lack a usable working directory. Both the comparison
     * index and the View normalize relative names against a fallback directory.
     * For those turns only, remember which paths were already absolute before
     * normalization. Never change the comparison index or the saved transcript.
     */
    static Map<String, Set<Path>> pathsWithoutBase(String cwd, List<TurnTranscript> turns) {
        if (absolute(cwd) != null) return Map.of();
        var originals = new HashMap<String, Set<Path>>();
        for (var turn : turns) {
            var paths = originals.computeIfAbsent(turn.id(), ignored -> new HashSet<>());
            for (var message : turn.conversationMessages()) {
                if (message.fileChange() == null) continue;
                for (var file : message.fileChange().files()) {
                    Path path = absolute(file.path());
                    if (path != null) paths.add(path);
                }
            }
        }
        return originals;
    }

    private static Path absolute(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            Path path = Path.of(raw);
            return path.isAbsolute() ? path.normalize() : null;
        } catch (InvalidPathException invalid) {
            return null;
        }
    }

    static String displayPath(Path path, Path cwd) {
        return labels(path, cwd).original();
    }

    static PathLabels labels(Path path, Path cwd) {
        if (path == null) return new PathLabels("", null, null);
        Path absolute = path.toAbsolutePath().normalize();
        IWorkspaceRoot root = root();
        if (root != null) {
            IFile[] candidates = root.findFilesForLocationURI(absolute.toUri());
            IFile file = workspaceFile(candidates);
            if (file != null) {
                String relative = file.getProjectRelativePath().toPortableString();
                boolean existing = file.exists();
                boolean unambiguous = java.util.Arrays.stream(candidates)
                        .filter(candidate -> !existing || candidate.exists())
                        .allMatch(candidate -> candidate.getFullPath().equals(file.getFullPath()));
                return new PathLabels(relative, unambiguous ? workspaceProjectName(file) : null, relative);
            }
            // Deleted/unrefreshed resources can still have an owning project.
            IProject owner = null;
            Path base = null;
            boolean ambiguous = false;
            for (IProject project : root.getProjects()) {
                if (project.getLocation() == null) continue;
                Path location = project.getLocation().toFile().toPath().toAbsolutePath().normalize();
                if (!absolute.startsWith(location)) continue;
                if (base == null || location.getNameCount() > base.getNameCount()) {
                    owner = project;
                    base = location;
                    ambiguous = false;
                } else if (location.equals(base)) ambiguous = true;
            }
            if (owner != null) {
                String relative = relativePath(absolute, base);
                return new PathLabels(relative, !ambiguous && !absolute.equals(base) ? workspaceProjectName(owner) : null, relative);
            }
        }
        return new PathLabels(relativePath(absolute, cwd), null, null);
    }

    private static String workspaceProjectName(IResource resource) {
        // This is the logical Eclipse resource path ("/Project/..."), not a
        // path from a model message, the OS, or a repository-relative label.
        String logical = resource.getFullPath().toPortableString();
        if (!logical.startsWith("/") || logical.length() == 1) return null;
        int end = logical.indexOf('/', 1);
        return end < 0 ? logical.substring(1) : logical.substring(1, end);
    }

    static String relativePath(Path path, Path root) {
        Path absolute = path.toAbsolutePath().normalize();
        if (root != null) {
            Path projectRoot = root.toAbsolutePath().normalize();
            if (absolute.startsWith(projectRoot)) {
                String relative = projectRoot.relativize(absolute).toString();
                if (!relative.isBlank()) return relative.replace('\\', '/');
            }
        }
        // A relative path beginning with "../" suggests the file belongs to
        // the project, and can get arbitrarily long. Keep external files clearly
        // labelled; the complete location remains available in the tooltip.
        return "[external] " + (absolute.getFileName() == null ? "path" : absolute.getFileName().toString());
    }

    static void reveal(Path path, Shell shell) {
        if (path == null || shell == null || shell.isDisposed()) return;
        IWorkspaceRoot root = root();
        IResource resource = root == null ? null : workspaceFile(root, path);
        if (resource != null) while (resource != null && !resource.exists()) resource = resource.getParent();
        if (resource == null && root != null) {
            // A deleted file cannot be selected; select its nearest existing workspace container.
            for (Path parent = path.getParent(); parent != null && resource == null; parent = parent.getParent()) {
                for (var candidate : root.findContainersForLocationURI(parent.toUri())) {
                    if (candidate.exists()) { resource = candidate; break; }
                }
            }
        }
        if (resource == null) {
            MessageDialog.openInformation(shell, UiMessages.text("view.changes.reveal"),
                    UiMessages.text("view.changes.outsideWorkspace", path));
            return;
        }
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        IWorkbenchPage page = window == null ? null : window.getActivePage();
        if (page == null) return;
        StructuredSelection selection = new StructuredSelection(resource);
        ShowInContext context = new ShowInContext(resource, selection);
        boolean shown = false;
        String preferred = CodexPlugin.requireDefault().getPreferenceStore().getString(PreferenceConstants.EXPLORER_TARGET);
        String[] targets = PreferenceConstants.EXPLORER_PACKAGE.equals(preferred)
                ? new String[] { PACKAGE_EXPLORER, IPageLayout.ID_PROJECT_EXPLORER }
                : new String[] { IPageLayout.ID_PROJECT_EXPLORER, PACKAGE_EXPLORER };
        for (String id : targets) {
            if (PlatformUI.getWorkbench().getViewRegistry().find(id) == null) continue;
            try {
                IViewPart view = page.showView(id);
                IShowInTarget target = view instanceof IShowInTarget direct ? direct : view.getAdapter(IShowInTarget.class);
                if (target != null && target.show(context)) { shown = true; break; }
                if (view instanceof ISetSelectionTarget targetSelection) {
                    targetSelection.selectReveal(selection);
                    shown = true;
                    break;
                }
            } catch (PartInitException ignored) { /* Try the other Explorer if available. */ }
        }
        if (!shown) {
            MessageDialog.openInformation(shell, UiMessages.text("view.changes.reveal"),
                    UiMessages.text("view.changes.noExplorer"));
        } else if (!(resource instanceof IFile)) {
            MessageDialog.openInformation(shell, UiMessages.text("view.changes.reveal"),
                    UiMessages.text("view.changes.parentSelected", path, resource.getFullPath()));
        }
    }

    private static IWorkspaceRoot root() {
        try { var workspace = ResourcesPlugin.getWorkspace(); return workspace == null ? null : workspace.getRoot(); }
        catch (IllegalStateException error) { return null; }
    }

    private static IFile workspaceFile(IWorkspaceRoot root, Path path) {
        return workspaceFile(root.findFilesForLocationURI(path.toAbsolutePath().normalize().toUri()));
    }

    private static IFile workspaceFile(IFile[] candidates) {
        IFile first = null;
        for (IFile file : candidates) {
            if (file.exists()) return file;
            if (first == null) first = file;
        }
        return first;
    }
}
