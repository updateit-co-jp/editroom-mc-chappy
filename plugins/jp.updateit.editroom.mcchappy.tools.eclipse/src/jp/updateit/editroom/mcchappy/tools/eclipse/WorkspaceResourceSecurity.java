package jp.updateit.editroom.mcchappy.tools.eclipse;

import java.net.URI;
import java.nio.file.Path;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;

import jp.updateit.editroom.mcchappy.core.PathSecurity;

final class WorkspaceResourceSecurity {
    private WorkspaceResourceSecurity() {
    }

    static IProject requireWritableInsideOpenProject(IResource resource, String requestedPath) {
        IProject project = requireLogicalOpenProject(resource, requestedPath);
        requirePhysicalContainment(project, resource, requestedPath);
        return project;
    }

    /** Backward-compatible strict write check. */
    static IProject requireInsideOpenProject(IResource resource, String requestedPath) {
        return requireWritableInsideOpenProject(resource, requestedPath);
    }

    static IProject requireReadableOpenProject(
            IResource resource,
            String requestedPath,
            Path workspaceRoot,
            boolean allowOutsideWorkspaceReads) {
        IProject project = requireLogicalOpenProject(resource, requestedPath);
        if (!allowOutsideWorkspaceReads) {
            Path resourcePath = location(resource.getLocationURI(), "resource", requestedPath);
            if (workspaceRoot == null || !PathSecurity.isWithin(workspaceRoot, resourcePath)) {
                throw new IllegalArgumentException(
                        "Read access outside the Eclipse workspace is disabled: " + safe(requestedPath));
            }
        }
        return project;
    }

    static boolean isWritableInsideProject(IResource resource, IProject project) {
        if (!sameOpenProject(resource, project)) {
            return false;
        }
        try {
            requirePhysicalContainment(project, resource, resource.getFullPath().toPortableString());
            return true;
        } catch (RuntimeException rejected) {
            return false;
        }
    }

    /** Backward-compatible strict write check. */
    static boolean isInsideProject(IResource resource, IProject project) {
        return isWritableInsideProject(resource, project);
    }

    static boolean isReadableInProject(
            IResource resource,
            IProject project,
            Path workspaceRoot,
            boolean allowOutsideWorkspaceReads) {
        if (!sameOpenProject(resource, project)) {
            return false;
        }
        try {
            requireReadableOpenProject(
                    resource,
                    resource.getFullPath().toPortableString(),
                    workspaceRoot,
                    allowOutsideWorkspaceReads);
            return true;
        } catch (RuntimeException rejected) {
            return false;
        }
    }

    private static IProject requireLogicalOpenProject(IResource resource, String requestedPath) {
        if (resource == null || !resource.exists() || resource instanceof IWorkspaceRoot) {
            throw new IllegalArgumentException(
                    "Path must resolve to an Eclipse project, directory, or file: " + safe(requestedPath));
        }
        IProject project = resource instanceof IProject selected ? selected : resource.getProject();
        if (project == null || !project.exists() || !project.isOpen()) {
            throw new IllegalArgumentException(
                    "Path is not inside an open Eclipse project: " + safe(requestedPath));
        }
        return project;
    }

    private static boolean sameOpenProject(IResource resource, IProject project) {
        return resource != null && project != null && resource.exists()
                && project.exists() && project.isOpen()
                && project.equals(resource instanceof IProject ? resource : resource.getProject());
    }

    private static void requirePhysicalContainment(
            IProject project, IResource resource, String requestedPath) {
        Path projectPath = location(project.getLocationURI(), "project", requestedPath);
        Path resourcePath = location(resource.getLocationURI(), "resource", requestedPath);
        if (!PathSecurity.isWithin(projectPath, resourcePath)) {
            throw new IllegalArgumentException(
                    "Refusing linked or symbolic resource outside the selected Eclipse project: "
                            + safe(requestedPath));
        }
    }

    private static Path location(URI uri, String kind, String requestedPath) {
        if (uri == null || !"file".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException(
                    "Cannot verify physical " + kind + " path for: " + safe(requestedPath));
        }
        try {
            return Path.of(uri);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(
                    "Invalid physical " + kind + " path for: " + safe(requestedPath), invalid);
        }
    }

    private static String safe(String value) {
        if (value == null) {
            return "";
        }
        String oneLine = value.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').strip();
        return oneLine.length() <= 512 ? oneLine : oneLine.substring(0, 511) + "…";
    }
}
