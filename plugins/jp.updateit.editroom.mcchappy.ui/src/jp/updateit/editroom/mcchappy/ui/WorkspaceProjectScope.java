package jp.updateit.editroom.mcchappy.ui;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.jface.preference.IPreferenceStore;

import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ProjectScope.ProjectRoot;

/** Resolves the persisted Project Explorer selection into native project roots. */
final class WorkspaceProjectScope {
    private WorkspaceProjectScope() {
    }

    static ProjectScope resolve(IPreferenceStore store) {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        Path workspaceRoot = path(root.getLocationURI());
        List<ProjectRoot> available = availableProjects(root);
        String configured = store == null ? "" : store.getString(PreferenceConstants.WORKING_PROJECTS);
        List<String> names = decode(configured);
        boolean restricted = !names.isEmpty();
        boolean allowOutsideWorkspaceReads = store == null
                || !store.contains(PreferenceConstants.ALLOW_OUTSIDE_WORKSPACE_READS)
                || store.getBoolean(PreferenceConstants.ALLOW_OUTSIDE_WORKSPACE_READS);
        if (!restricted) {
            return new ProjectScope(workspaceRoot, available, false, allowOutsideWorkspaceReads, available);
        }
        Set<String> selected = new HashSet<>(names);
        List<ProjectRoot> projects = available.stream().filter(project -> selected.contains(project.name())).toList();
        return new ProjectScope(workspaceRoot, projects, true, allowOutsideWorkspaceReads, available);
    }

    static List<ProjectRoot> availableProjects() {
        return availableProjects(ResourcesPlugin.getWorkspace().getRoot());
    }

    static List<String> configuredProjectNames(IPreferenceStore store) {
        return decode(store == null ? "" : store.getString(PreferenceConstants.WORKING_PROJECTS));
    }

    static void save(IPreferenceStore store, List<String> names) {
        if (store != null) {
            store.setValue(PreferenceConstants.WORKING_PROJECTS, encode(names));
        }
    }

    static String encode(List<String> names) {
        if (names == null || names.isEmpty()) {
            return "";
        }
        return String.join("\n", names.stream().filter(name -> name != null && !name.isBlank()).distinct().sorted().toList());
    }

    static List<String> decode(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return value.lines().map(String::trim).filter(name -> !name.isEmpty()).distinct().sorted().toList();
    }

    private static List<ProjectRoot> availableProjects(IWorkspaceRoot root) {
        ArrayList<ProjectRoot> projects = new ArrayList<>();
        for (IProject project : root.getProjects()) {
            if (!project.exists() || !project.isOpen() || project.getLocationURI() == null) {
                continue;
            }
            Path location = path(project.getLocationURI());
            if (location != null) {
                projects.add(new ProjectRoot(project.getName(), location));
            }
        }
        return projects.stream().sorted((left, right) -> String.CASE_INSENSITIVE_ORDER.compare(left.name(), right.name())).toList();
    }

    private static Path path(URI uri) {
        if (uri == null || !"file".equalsIgnoreCase(uri.getScheme())) {
            return null;
        }
        try {
            return Path.of(uri).toAbsolutePath().normalize();
        } catch (RuntimeException error) {
            CodexPlugin.logError("Unable to resolve Eclipse workspace path", error);
            return null;
        }
    }
}
