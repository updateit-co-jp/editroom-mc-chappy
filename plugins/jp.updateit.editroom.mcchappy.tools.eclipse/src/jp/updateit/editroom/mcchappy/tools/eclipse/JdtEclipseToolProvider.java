package jp.updateit.editroom.mcchappy.tools.eclipse;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IBuffer;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.ISourceRange;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.ToolFactory;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.ClassInstanceCreation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ConstructorInvocation;
import org.eclipse.jdt.core.dom.CreationReference;
import org.eclipse.jdt.core.dom.ExpressionMethodReference;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.NameQualifiedType;
import org.eclipse.jdt.core.dom.NodeFinder;
import org.eclipse.jdt.core.dom.QualifiedType;
import org.eclipse.jdt.core.dom.SimpleType;
import org.eclipse.jdt.core.dom.SuperConstructorInvocation;
import org.eclipse.jdt.core.dom.SuperMethodInvocation;
import org.eclipse.jdt.core.dom.SuperMethodReference;
import org.eclipse.jdt.core.dom.TypeMethodReference;
import org.eclipse.jdt.core.formatter.CodeFormatter;
import org.eclipse.jdt.core.manipulation.OrganizeImportsOperation;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchMatch;
import org.eclipse.jdt.core.search.SearchParticipant;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.SearchRequestor;
import org.eclipse.jdt.core.search.TypeNameMatch;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.swt.widgets.Display;
import org.eclipse.text.edits.MalformedTreeException;
import org.eclipse.text.edits.TextEdit;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

import jp.updateit.editroom.mcchappy.core.DynamicToolProvider;
import jp.updateit.editroom.mcchappy.core.EclipseDynamicTools;
import jp.updateit.editroom.mcchappy.core.JsonValues;

public final class JdtEclipseToolProvider implements DynamicToolProvider, AutoCloseable {
    private static final int DEFAULT_MAX_DEPTH = 2;
    private static final int DEFAULT_MAX_NODES = 60;

    private static final int MAX_ARGUMENT_PATH_CHARS = 4_096;
    private static final int MAX_ARGUMENT_TEXT_CHARS = 1_024;
    private static final int MAX_MARKER_MESSAGE_CHARS = 1_000;
    private static final int MAX_TOOL_OUTPUT_CHARS = 64_000;

    private final BoundedToolExecutor executor = new BoundedToolExecutor("Codex Eclipse JDT tool");
    private final CleanBuildGuard cleanBuildGuard = new CleanBuildGuard();

    public JdtEclipseToolProvider() {
    }

    @Override
    public String namespace() {
        return EclipseDynamicTools.NAMESPACE;
    }

    @Override
    public String availabilityMessage() {
        return "Eclipse Java tooling is available";
    }

    @Override
    public Set<String> availableTools() {
        return Set.of(
                EclipseDynamicTools.INSPECT_DEPENDENCIES,
                EclipseDynamicTools.FORMAT_JAVA_FILE,
                EclipseDynamicTools.ORGANIZE_IMPORTS,
                EclipseDynamicTools.GET_PROBLEMS,
                EclipseDynamicTools.CLEAN_PROJECT_BUILD);
    }

    @Override
    public CompletableFuture<Object> execute(String tool, Map<String, Object> arguments, Path cwd) {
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
                String text = switch (tool) {
                case EclipseDynamicTools.INSPECT_DEPENDENCIES -> inspectDependencies(safeArguments, cwd);
                case EclipseDynamicTools.FORMAT_JAVA_FILE -> formatJavaFile(safeArguments, cwd);
                case EclipseDynamicTools.ORGANIZE_IMPORTS -> organizeImports(safeArguments, cwd);
                case EclipseDynamicTools.GET_PROBLEMS -> getProblems(safeArguments, cwd);
                case EclipseDynamicTools.CLEAN_PROJECT_BUILD -> cleanProjectBuild(safeArguments, cwd);
                default -> throw new IllegalArgumentException("Unknown Eclipse tool: " + tool);
                };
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

    private String inspectDependencies(Map<String, Object> arguments, Path cwd) throws CoreException {
        ICompilationUnit unit = compilationUnit(requiredString(arguments, "path"), cwd, arguments, true);
        String member = optionalString(arguments, "member");
        String direction = optionalString(arguments, "direction");
        if (direction == null || direction.isBlank()) {
            direction = "both";
        }
        int maxDepth = boundedInt(arguments.get("maxDepth"), DEFAULT_MAX_DEPTH, 1, 3);
        int maxNodes = boundedInt(arguments.get("maxNodes"), DEFAULT_MAX_NODES, 1, 100);
        CompilationUnit ast = parse(unit);
        MethodDeclaration selected = findMethod(ast, member);

        StringBuilder output = new StringBuilder();
        output.append("# Eclipse JDT dependency inspection\n\n");
        output.append("File: `").append(unit.getPath().toPortableString()).append("`\n\n");
        appendFileDependencies(ast, output, maxNodes);

        if (member != null && !member.isBlank()) {
            if (selected == null) {
                throw new IllegalArgumentException("Method not found in file: " + member);
            }
            IMethod rootMethod = javaMethod(selected);
            output.append("\n## Selected method\n\n");
            output.append("`").append(methodDisplay(rootMethod, selected.resolveBinding())).append("`\n");
            if (rootMethod == null) {
                output.append("\nBinding could not be mapped to the Eclipse Java model; call-tree recursion is unavailable.\n");
                appendDirectCalls(selected, output, maxNodes);
                return output.toString();
            }
            if ("outgoing".equalsIgnoreCase(direction) || "both".equalsIgnoreCase(direction)) {
                output.append("\n## Outgoing call chain\n\n");
                appendCallTree(rootMethod, true, maxDepth, maxNodes, output);
            }
            if ("incoming".equalsIgnoreCase(direction) || "both".equalsIgnoreCase(direction)) {
                output.append("\n## Incoming call chain\n\n");
                appendCallTree(rootMethod, false, maxDepth, maxNodes, output);
            }
        } else {
            output.append("\n## Direct method and constructor calls in file\n\n");
            appendDirectCalls(ast, output, maxNodes);
        }
        return output.toString();
    }

    private String formatJavaFile(Map<String, Object> arguments, Path cwd)
            throws CoreException, BadLocationException {
        ICompilationUnit unit = compilationUnit(requiredString(arguments, "path"), cwd, arguments, false);
        ensureEditorNotDirty((IFile) unit.getResource());
        String source = unit.getSource();
        CodeFormatter formatter = ToolFactory.createCodeFormatter(unit.getJavaProject().getOptions(true));
        String delimiter = unit.findRecommendedLineSeparator();
        TextEdit edit = formatter.format(
                CodeFormatter.K_COMPILATION_UNIT,
                source,
                0,
                source.length(),
                0,
                delimiter == null ? System.lineSeparator() : delimiter);
        if (edit == null) {
            throw new IllegalStateException("Eclipse formatter could not format the compilation unit; check syntax errors");
        }
        Document document = new Document(source);
        try {
            edit.apply(document);
        } catch (MalformedTreeException error) {
            throw new IllegalStateException("Eclipse formatter produced an invalid text edit", error);
        }
        String formatted = document.get();
        if (formatted.equals(source)) {
            return "No formatting changes were required for `" + unit.getPath().toPortableString() + "`.";
        }
        saveCompilationUnit(unit, formatted);
        return "Formatted `" + unit.getPath().toPortableString() + "` using Eclipse project formatter settings."
                + "\nCharacters before: " + source.length() + "\nCharacters after: " + formatted.length();
    }

    private String organizeImports(Map<String, Object> arguments, Path cwd) throws CoreException {
        ICompilationUnit unit = compilationUnit(requiredString(arguments, "path"), cwd, arguments, false);
        ensureEditorNotDirty((IFile) unit.getResource());
        CompilationUnit ast = parse(unit);
        ArrayList<String> ambiguousSelections = new ArrayList<>();
        OrganizeImportsOperation.IChooseImportQuery chooser = (openChoices, ranges) -> {
            TypeNameMatch[] chosen = new TypeNameMatch[openChoices.length];
            for (int i = 0; i < openChoices.length; i++) {
                if (openChoices[i] == null || openChoices[i].length == 0) {
                    return null;
                }
                chosen[i] = openChoices[i][0];
                if (openChoices[i].length > 1) {
                    ambiguousSelections.add(chosen[i].getFullyQualifiedName());
                }
            }
            return chosen;
        };
        OrganizeImportsOperation operation = new OrganizeImportsOperation(
                unit, ast, true, true, true, chooser, true);
        operation.run(new NullProgressMonitor());
        StringBuilder result = new StringBuilder();
        result.append("Organized imports in `").append(unit.getPath().toPortableString()).append("`.\n")
                .append("Added: ").append(operation.getNumberOfImportsAdded()).append("\n")
                .append("Removed: ").append(operation.getNumberOfImportsRemoved());
        if (!ambiguousSelections.isEmpty()) {
            result.append("\nAmbiguous imports selected by Eclipse's first ranked match: ")
                    .append(String.join(", ", ambiguousSelections));
        }
        return result.toString();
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
                    marker.getAttribute(IMarker.MESSAGE, ""),
                    marker.getType()));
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

    private void appendFileDependencies(CompilationUnit ast, StringBuilder output, int maxNodes) {
        LinkedHashSet<String> imports = new LinkedHashSet<>();
        LinkedHashSet<String> types = new LinkedHashSet<>();
        ast.accept(new ASTVisitor() {
            @Override
            public boolean visit(ImportDeclaration node) {
                imports.add(node.getName().getFullyQualifiedName() + (node.isOnDemand() ? ".*" : ""));
                return false;
            }

            @Override
            public boolean visit(SimpleType node) {
                addType(types, node.resolveBinding());
                return true;
            }

            @Override
            public boolean visit(QualifiedType node) {
                addType(types, node.resolveBinding());
                return true;
            }

            @Override
            public boolean visit(NameQualifiedType node) {
                addType(types, node.resolveBinding());
                return true;
            }
        });
        output.append("## Imports\n\n");
        appendBulletList(output, imports, maxNodes);
        output.append("\n## Resolved referenced types\n\n");
        appendBulletList(output, types, maxNodes);
    }

    private static void addType(Set<String> target, ITypeBinding binding) {
        if (binding != null) {
            ITypeBinding declaration = binding.getTypeDeclaration();
            String name = declaration.getQualifiedName();
            if (name != null && !name.isBlank() && !name.startsWith("java.lang.")) {
                target.add(name);
            }
        }
    }

    private void appendDirectCalls(ASTNode scope, StringBuilder output, int maxNodes) {
        LinkedHashSet<String> calls = new LinkedHashSet<>();
        scope.accept(new CallVisitor(binding -> {
            if (calls.size() < maxNodes) {
                calls.add(methodDisplay(javaMethod(binding), binding));
            }
        }));
        appendBulletList(output, calls, maxNodes);
    }

    private void appendCallTree(IMethod root, boolean outgoing, int maxDepth, int maxNodes, StringBuilder output)
            throws CoreException {
        Deque<CallFrame> queue = new ArrayDeque<>();
        queue.add(new CallFrame(root, 0, ""));
        LinkedHashSet<String> visited = new LinkedHashSet<>();
        int emitted = 0;
        while (!queue.isEmpty() && emitted < maxNodes) {
            CallFrame frame = queue.removeFirst();
            String key = frame.method().getHandleIdentifier();
            if (!visited.add(key)) {
                continue;
            }
            output.append("  ".repeat(frame.depth())).append(frame.prefix()).append("- `")
                    .append(methodDisplay(frame.method(), null)).append("`\n");
            emitted++;
            if (frame.depth() >= maxDepth) {
                continue;
            }
            List<IMethod> next = outgoing ? outgoingMethods(frame.method()) : incomingMethods(frame.method());
            for (IMethod method : next) {
                if (emitted + queue.size() >= maxNodes) {
                    break;
                }
                queue.addLast(new CallFrame(method, frame.depth() + 1, outgoing ? "calls " : "called by "));
            }
        }
        if (emitted >= maxNodes) {
            output.append("\nCall tree truncated at ").append(maxNodes).append(" method(s).\n");
        }
    }

    private List<IMethod> outgoingMethods(IMethod method) throws JavaModelException {
        ICompilationUnit unit = method.getCompilationUnit();
        if (unit == null || !unit.exists()) {
            return List.of();
        }
        CompilationUnit ast = parse(unit);
        ISourceRange range = method.getSourceRange();
        ASTNode node = NodeFinder.perform(ast, range.getOffset(), range.getLength());
        while (node != null && !(node instanceof MethodDeclaration)) {
            node = node.getParent();
        }
        if (node == null) {
            return List.of();
        }
        LinkedHashMap<String, IMethod> found = new LinkedHashMap<>();
        node.accept(new CallVisitor(binding -> {
            IMethod called = javaMethod(binding);
            if (called != null && !called.equals(method)) {
                found.putIfAbsent(called.getHandleIdentifier(), called);
            }
        }));
        return List.copyOf(found.values());
    }

    private List<IMethod> incomingMethods(IMethod method) throws CoreException {
        SearchPattern pattern = SearchPattern.createPattern(
                method, IJavaSearchConstants.REFERENCES, SearchPattern.R_EXACT_MATCH);
        if (pattern == null) {
            return List.of();
        }
        IJavaSearchScope scope = SearchEngine.createJavaSearchScope(
                new IJavaElement[] { method.getJavaProject() });
        LinkedHashMap<String, IMethod> callers = new LinkedHashMap<>();
        SearchRequestor requestor = new SearchRequestor() {
            @Override
            public void acceptSearchMatch(SearchMatch match) {
                if (match.getAccuracy() != SearchMatch.A_ACCURATE) {
                    return;
                }
                Object element = match.getElement();
                if (!(element instanceof IJavaElement javaElement)) {
                    return;
                }
                IJavaElement ancestor = javaElement.getAncestor(IJavaElement.METHOD);
                if (ancestor instanceof IMethod caller && !caller.equals(method)) {
                    callers.putIfAbsent(caller.getHandleIdentifier(), caller);
                }
            }
        };
        new SearchEngine().search(
                pattern,
                new SearchParticipant[] { SearchEngine.getDefaultSearchParticipant() },
                scope,
                requestor,
                new NullProgressMonitor());
        return List.copyOf(callers.values());
    }

    private static MethodDeclaration findMethod(CompilationUnit ast, String member) {
        if (member == null || member.isBlank()) {
            return null;
        }
        String trimmed = member.trim();
        int parenthesis = trimmed.indexOf('(');
        String name = parenthesis < 0 ? trimmed : trimmed.substring(0, parenthesis).trim();
        int parameterCount = -1;
        if (parenthesis >= 0 && trimmed.endsWith(")")) {
            String parameters = trimmed.substring(parenthesis + 1, trimmed.length() - 1).trim();
            parameterCount = parameters.isEmpty() ? 0 : parameters.split(",").length;
        }
        ArrayList<MethodDeclaration> matches = new ArrayList<>();
        int expectedParameters = parameterCount;
        ast.accept(new ASTVisitor() {
            @Override
            public boolean visit(MethodDeclaration node) {
                if (name.equals(node.getName().getIdentifier())
                        && (expectedParameters < 0 || node.parameters().size() == expectedParameters)) {
                    matches.add(node);
                }
                return true;
            }
        });
        return matches.isEmpty() ? null : matches.get(0);
    }

    private ICompilationUnit compilationUnit(
            String path, Path cwd, Map<String, Object> arguments, boolean readOnly) {
        IFile file = resolveFile(path, cwd);
        if (file == null || !file.exists()) {
            throw new IllegalArgumentException("Java source file is not in the Eclipse workspace: " + path);
        }
        if (readOnly) {
            WorkspaceResourceSecurity.requireReadableOpenProject(
                    file, path, workspaceRoot(arguments, cwd), allowOutsideWorkspaceReads(arguments));
        } else {
            requireSelectedProjectWrite(arguments);
            WorkspaceResourceSecurity.requireWritableInsideOpenProject(file, path);
        }
        ICompilationUnit unit = JavaCore.createCompilationUnitFrom(file);
        if (unit == null || !unit.exists()) {
            throw new IllegalArgumentException("File is not an Eclipse Java compilation unit: " + path);
        }
        return unit;
    }

    private static CompilationUnit parse(ICompilationUnit unit) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setSource(unit);
        parser.setProject(unit.getJavaProject());
        parser.setResolveBindings(true);
        parser.setBindingsRecovery(true);
        parser.setStatementsRecovery(true);
        return (CompilationUnit) parser.createAST(new NullProgressMonitor());
    }

    private IFile resolveFile(String value, Path cwd) {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            Path candidate = Path.of(value);
            if (!candidate.isAbsolute() && cwd != null) {
                candidate = cwd.resolve(candidate);
            }
            if (candidate.isAbsolute()) {
                IFile file = root.getFileForLocation(org.eclipse.core.runtime.Path.fromOSString(
                        candidate.toAbsolutePath().normalize().toString()));
                if (file != null) {
                    return file;
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to a workspace path below.
        }
        org.eclipse.core.runtime.IPath workspacePath = new org.eclipse.core.runtime.Path(value);
        return root.getFile(workspacePath.isAbsolute() ? workspacePath : workspacePath.makeAbsolute());
    }

    private IResource resolveResource(String value, Path cwd) {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        if (value == null || value.isBlank()) {
            if (cwd == null) {
                return root;
            }
            IContainer container = root.getContainerForLocation(org.eclipse.core.runtime.Path.fromOSString(
                    cwd.toAbsolutePath().normalize().toString()));
            return container == null ? root : container;
        }
        IFile file = resolveFile(value, cwd);
        if (file != null && file.exists()) {
            return file;
        }
        try {
            Path candidate = Path.of(value);
            if (!candidate.isAbsolute() && cwd != null) {
                candidate = cwd.resolve(candidate);
            }
            if (candidate.isAbsolute()) {
                IContainer container = root.getContainerForLocation(org.eclipse.core.runtime.Path.fromOSString(
                        candidate.toAbsolutePath().normalize().toString()));
                if (container != null && container.exists()) {
                    return container;
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to workspace path.
        }
        org.eclipse.core.runtime.IPath workspacePath = new org.eclipse.core.runtime.Path(value);
        IResource resource = workspacePath.segmentCount() == 1
                ? root.getProject(workspacePath.lastSegment())
                : root.findMember(workspacePath);
        return resource != null && resource.exists() ? resource : null;
    }

    private void saveCompilationUnit(ICompilationUnit unit, String contents) throws CoreException {
        IResource resource = unit.getResource();
        ResourcesPlugin.getWorkspace().run((IProgressMonitor monitor) -> {
            IBuffer buffer = unit.getBuffer();
            if (buffer == null) {
                throw new IllegalStateException("Eclipse Java model did not provide a source buffer for "
                        + unit.getPath().toPortableString());
            }
            buffer.setContents(contents);
            unit.save(monitor, true);
        }, resource, IWorkspace.AVOID_UPDATE, new NullProgressMonitor());
    }

    private static void ensureEditorNotDirty(IFile file) {
        if (file == null) {
            return;
        }
        Display display = PlatformUI.getWorkbench().getDisplay();
        AtomicBoolean dirty = new AtomicBoolean(false);
        Runnable inspect = () -> {
            for (IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows()) {
                for (IWorkbenchPage page : window.getPages()) {
                    for (IEditorReference reference : page.getEditorReferences()) {
                        IEditorPart editor = reference.getEditor(false);
                        if (editor == null || !editor.isDirty()) {
                            continue;
                        }
                        IEditorInput input = editor.getEditorInput();
                        IFile editorFile = input.getAdapter(IFile.class);
                        if (file.equals(editorFile)) {
                            dirty.set(true);
                            return;
                        }
                    }
                }
            }
        };
        if (Display.getCurrent() == display) {
            inspect.run();
        } else {
            display.syncExec(inspect);
        }
        if (dirty.get()) {
            throw new IllegalStateException(
                    "Refusing to modify a file with unsaved editor changes: " + file.getFullPath());
        }
    }

    private static IMethod javaMethod(MethodDeclaration declaration) {
        return declaration == null ? null : javaMethod(declaration.resolveBinding());
    }

    private static IMethod javaMethod(IMethodBinding binding) {
        if (binding == null) {
            return null;
        }
        IJavaElement element = binding.getMethodDeclaration().getJavaElement();
        return element instanceof IMethod method ? method : null;
    }

    private static String methodDisplay(IMethod method, IMethodBinding binding) {
        if (method != null) {
            String type = method.getDeclaringType() == null
                    ? ""
                    : method.getDeclaringType().getFullyQualifiedName('.') + "#";
            try {
                return type + method.getElementName() + method.getSignature();
            } catch (JavaModelException ignored) {
                return type + method.getElementName();
            }
        }
        if (binding != null) {
            IMethodBinding declaration = binding.getMethodDeclaration();
            ITypeBinding type = declaration.getDeclaringClass();
            return (type == null ? "" : type.getQualifiedName() + "#") + declaration.getName();
        }
        return "unresolved call";
    }

    private static void appendBulletList(StringBuilder output, Iterable<String> values, int limit) {
        int count = 0;
        for (String value : values) {
            if (count >= limit) {
                output.append("- … truncated\n");
                return;
            }
            output.append("- `").append(value).append("`\n");
            count++;
        }
        if (count == 0) {
            output.append("- None\n");
        }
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
        int limit = "path".equals(key) ? MAX_ARGUMENT_PATH_CHARS : MAX_ARGUMENT_TEXT_CHARS;
        if (value.length() > limit) {
            throw new IllegalArgumentException("Argument " + key + " exceeds " + limit + " characters");
        }
        return value;
    }

    private static String optionalString(Map<String, Object> arguments, String key) {
        String value = JsonValues.string(arguments.get(key));
        if (value == null) {
            return null;
        }
        int limit = "path".equals(key) ? MAX_ARGUMENT_PATH_CHARS : MAX_ARGUMENT_TEXT_CHARS;
        if (value.length() > limit) {
            throw new IllegalArgumentException("Argument " + key + " exceeds " + limit + " characters");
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
            if (Character.isISOControl(current)) {
                output.append(' ');
            } else {
                output.append(current);
            }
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

    private record Problem(int severity, String path, int line, String message, String type) {
    }

    private record CallFrame(IMethod method, int depth, String prefix) {
    }

    @FunctionalInterface
    private interface BindingConsumer {
        void accept(IMethodBinding binding);
    }

    private static final class CallVisitor extends ASTVisitor {
        private final BindingConsumer consumer;

        private CallVisitor(BindingConsumer consumer) {
            this.consumer = consumer;
        }

        @Override
        public boolean visit(MethodInvocation node) {
            consumer.accept(node.resolveMethodBinding());
            return true;
        }

        @Override
        public boolean visit(SuperMethodInvocation node) {
            consumer.accept(node.resolveMethodBinding());
            return true;
        }

        @Override
        public boolean visit(ClassInstanceCreation node) {
            consumer.accept(node.resolveConstructorBinding());
            return true;
        }

        @Override
        public boolean visit(ConstructorInvocation node) {
            consumer.accept(node.resolveConstructorBinding());
            return true;
        }

        @Override
        public boolean visit(SuperConstructorInvocation node) {
            consumer.accept(node.resolveConstructorBinding());
            return true;
        }

        @Override
        public boolean visit(ExpressionMethodReference node) {
            consumer.accept(node.resolveMethodBinding());
            return true;
        }

        @Override
        public boolean visit(TypeMethodReference node) {
            consumer.accept(node.resolveMethodBinding());
            return true;
        }

        @Override
        public boolean visit(SuperMethodReference node) {
            consumer.accept(node.resolveMethodBinding());
            return true;
        }

        @Override
        public boolean visit(CreationReference node) {
            consumer.accept(node.resolveMethodBinding());
            return true;
        }
    }

}
