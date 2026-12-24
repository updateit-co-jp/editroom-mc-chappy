package jp.updateit.editroom.mcchappy.svn.cli;

import java.io.File;
import java.io.InputStream;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;
import jp.updateit.editroom.mcchappy.core.PathSecurity;
import jp.updateit.editroom.mcchappy.core.svn.*;
import jp.updateit.editroom.mcchappy.core.svn.SvnResult.*;

/**
 * Optional bridge to the installed editroom-subclipse or Subclipse. Both publish the same client API;
 * only the core bundle and its package differ. No bundled Java SVN implementation.
 */
public final class SubclipseBackend implements SvnBackend {
    /** The core bundle ID is also the package of its SVNProviderPlugin. */
    private record Product(String name, String core) { }
    /** The first installed product is used. A failure is reported, never hidden by using the other one. */
    private static final List<Product> PRODUCTS = List.of(
            new Product("editroom-subclipse", "jp.updateit.subclipse.core"),
            new Product("Subclipse", "org.tigris.subversion.subclipse.core"));
    private static final String API = "org.tigris.subversion.svnclientadapter.";
    @Override public String id() { return "subclipse"; }

    @Override public SvnAvailability availability() {
        try (Client client = connect()) {
            return new SvnAvailability(true, client.version, client.product + " / " + client.adapter.getClass().getSimpleName());
        } catch (Exception | LinkageError e) {
            return new SvnAvailability(false, "", diagnostic(e));
        }
    }

    private static Client connect() throws SvnToolException {
        for (Product product : PRODUCTS) {
            Bundle bundle = Platform.getBundle(product.core());
            if (bundle == null) continue;
            try {
                return connect(product, bundle);
            } catch (SvnToolException e) {
                throw e;
            } catch (Exception | LinkageError e) {
                throw new SvnToolException(product.name() + " could not initialize JavaHL. Install its JavaHL connector and check Preferences > Team > SVN and Eclipse Error Log.", e);
            }
        }
        throw new SvnToolException("Neither editroom-subclipse nor Subclipse is installed. Install one of them with its JavaHL connector, then restart Eclipse.");
    }

    private static Client connect(Product product, Bundle bundle) throws Exception {
        bundle.start(Bundle.START_TRANSIENT);
        Class<?> provider = bundle.loadClass(product.core() + ".SVNProviderPlugin");
        Object plugin = provider.getMethod("getPlugin").invoke(null);
        if (plugin == null) throw new SvnToolException(product.name() + " could not start; see Eclipse Error Log.");
        Object manager = call(plugin, "getSVNClientManager");
        Object adapter = call(plugin, "getSVNClient");
        if (adapter == null) throw new SvnToolException(product.name() + " has no working SVN connector. Configure JavaHL in Preferences > Team > SVN.");
        Client client = new Client(product.name(), bundle.getVersion().toString(), manager, adapter);
        // Explicitly exclude SVNKit and command-line adapters, including inherited implementations.
        boolean javaHL = false;
        for (Class<?> type = adapter.getClass(); type != null; type = type.getSuperclass()) {
            String name = type.getName().toLowerCase(Locale.ROOT);
            javaHL |= name.contains("javahl") || name.contains("jhlclientadapter");
        }
        if (!javaHL) {
            client.close();
            throw new SvnToolException(product.name() + ": Select the JavaHL connector in Preferences > Team > SVN. SVNKit and command-line connectors are not supported.");
        }
        return client;
    }

    @Override public SvnResult execute(SvnResolvedRequest resolved, SvnExecutionContext context) throws SvnToolException {
        return executeWithLabel(resolved, context).result();
    }

    @Override public Execution executeWithLabel(SvnResolvedRequest resolved, SvnExecutionContext context) throws SvnToolException {
        context.checkActive();
        Client client = connect();
        try (client) {
            AtomicBoolean finished = new AtomicBoolean();
            Thread watcher = Thread.ofVirtual().start(() -> {
                while (!finished.get()) {
                    try { context.checkActive(); Thread.sleep(100); }
                    catch (SvnToolException cancelled) {
                        synchronized (finished) {
                            if (!finished.get()) try { call(client.adapter, "cancelOperation"); } catch (Exception ignored) { }
                        }
                        return;
                    } catch (InterruptedException stopped) { return; }
                }
            });
            try {
                SvnResult result = execute(client, resolved, context);
                context.checkActive();
                return new Execution(result, client.product);
            } finally {
                synchronized (finished) { finished.set(true); }
                watcher.interrupt();
                watcher.join();
            }
        } catch (SvnToolException e) { throw e; }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new SvnToolException("SVN operation cancelled", e); }
        catch (Exception | LinkageError e) {
            // Native exception messages may contain URLs/credentials. Do not send them to the model.
            throw new SvnToolException(client.product + " SVN operation failed. Check Preferences > Team > SVN and Eclipse Error Log.", e);
        }
    }

    private SvnResult execute(Client c, SvnResolvedRequest resolved, SvnExecutionContext context) throws Exception {
        SvnRequest r = resolved.request();
        File file = (r.operation() == SvnOperation.COMMIT ? resolved.paths().getFirst() : resolved.path()).toFile();
        Object remote = null, peg = null;
        String repositoryRoot = null;
        if (r.url() != null) {
            if (!r.operation().readOnly() || r.operation() == SvnOperation.STATUS) throw new SvnToolException("This SVN operation requires local paths");
            repositoryRoot = string(localInfo(c, file), "getRepository");
            remote = c.url(SvnRepositoryTarget.resolve(r.url(), repositoryRoot));
            peg = c.rev(r.repositoryPeg(), "HEAD");
        }
        switch (r.operation()) {
        case LOG: {
            List<LogEntry> out = new ArrayList<>();
            Object[] rows = remote == null ? array(call(c.adapter, "getLogMessages", file, c.rev(r.revisionStart(), "HEAD"),
                    c.rev(r.revisionEnd(), "1"), r.stopOnCopy(), r.verbose(), r.limit().longValue()))
                    : array(call(c.adapter, "getLogMessages", remote, peg, c.rev(r.revisionStart(), "HEAD"),
                    c.rev(r.revisionEnd(), "1"), r.stopOnCopy(), r.verbose(), r.limit().longValue()));
            for (Object row : rows) {
                context.checkActive(); List<ChangedPath> paths = new ArrayList<>();
                if (r.verbose()) for (Object path : array(call(row, "getChangedPaths")))
                    paths.add(new ChangedPath((Character) call(path, "getAction"), string(path, "getPath"),
                            string(path, "getCopySrcPath"), revision(call(path, "getCopySrcRevision"))));
                out.add(new LogEntry(number(call(row, "getRevision")), string(row, "getAuthor"),
                        date(call(row, "getDate")), string(row, "getMessage"), List.copyOf(paths)));
            }
            return new LogResult(List.copyOf(out));
        }
        case CAT: {
            try (InputStream in = (InputStream) (remote == null ? call(c.adapter, "getContent", file, c.rev(r.revision(), "BASE"))
                    : call(c.adapter, "getContent", remote, c.rev(r.revision(), "HEAD"), peg))) {
                byte[] bytes = in.readNBytes(SvnOutputLimiter.MAX_RAW_BYTES + 1);
                if (bytes.length > SvnOutputLimiter.MAX_RAW_BYTES) throw new SvnToolException("SVN content exceeds the input limit");
                return SvnCatText.read(bytes, context.textCharset(file.toPath()), r.startLine(), r.maxLines());
            }
        }
        case STATUS: {
            String depth = r.depth() == null ? "infinity" : r.depth();
            List<StatusEntry> out = new ArrayList<>();
            for (Object row : array(call(c.adapter, "getStatus", file, depth.equals("infinity"), r.verbose(), r.showUpdates(), true, r.noIgnore(), null))) {
                context.checkActive(); File target = (File) call(row, "getFile");
                if (!atDepth(file.toPath(), target.toPath(), depth, nodeKind(row).equals("dir"))) continue;
                out.add(new StatusEntry(target.toPath().toString(), status(string(row, "getTextStatus")), status(string(row, "getPropStatus")),
                        (Boolean) call(row, "isWcLocked"), (Boolean) call(row, "isSwitched"),
                        (Boolean) call(row, "isFileExternal") || string(row, "getTextStatus").equals("external"),
                        (Boolean) call(row, "hasTreeConflict"), remoteStatus(row, r.showUpdates()), revision(call(row, "getRevision"))));
            }
            return new StatusResult(List.copyOf(out));
        }
        case INFO: {
            if (remote != null) return repositoryInfo(c, remote, peg, r, context);
            String depth = r.depth() == null ? "empty" : r.depth();
            if (r.revision() != null && !r.revision().equals("WORKING")) {
                if (!depth.equals("empty")) throw new SvnToolException(c.product + " supports historical info at depth empty; use SVN CLI for recursive historical info.");
                Object local = localInfo(c, file);
                Object row = call(c.adapter, "getInfo", call(local, "getUrl"), c.remoteRev(r.revision(), "BASE", local), c.remoteRev(null, "BASE", local));
                return new InfoResult(List.of(info(row, file)));
            }
            List<InfoEntry> out = new ArrayList<>();
            Object[] rows = array(call(c.adapter, "getInfo", file, !depth.equals("empty")));
            if (rows.length == 0) throw noWorkingInfo();
            for (Object row : rows) {
                context.checkActive();
                // An unmanaged target has no kind. A tree conflict victim is reported as "none", as svn info does.
                if (nodeKind(row) == null) throw noWorkingInfo();
                File target = (File) call(row, "getFile");
                if (target == null) throw noWorkingInfo();
                if (atDepth(file.toPath(), target.toPath(), depth, "dir".equals(nodeKind(row)))) out.add(info(row, target));
            }
            return new InfoResult(List.copyOf(out));
        }
        case LIST: {
            String depth = r.depth() == null ? "immediates" : r.depth(); List<ListEntry> out = new ArrayList<>();
            if (depth.equals("empty")) return new ListResult(List.of());
            for (Object row : array(call(c.adapter, "getList", remote == null ? file : remote, c.rev(r.revision(), "HEAD"), remote == null ? c.rev(null, "BASE") : peg, depth.equals("infinity")))) {
                context.checkActive(); String kind = nodeKind(row);
                if (depth.equals("files") && kind.equals("dir")) continue;
                out.add(new ListEntry(string(row, "getPath"), kind, ((Number) call(row, "getSize")).longValue(),
                        revision(call(row, "getLastChangedRevision")), string(row, "getLastCommitAuthor"), date(call(row, "getLastChangedDate"))));
            }
            return new ListResult(List.copyOf(out));
        }
        case PROPGET, PROPLIST: {
            if (remote != null) return repositoryProperties(c, remote, peg, r, context);
            String depth = r.depth() == null ? "empty" : r.depth(); Object[] properties;
            if (r.revision() != null) {
                if (!depth.equals("empty")) throw new SvnToolException(c.product + " supports historical properties at depth empty; use SVN CLI for recursive historical properties.");
                Object local = localInfo(c, file);
                Object url = call(local, "getUrl");
                properties = array(call(c.adapter, "getProperties", url, c.remoteRev(r.revision(), "BASE", local), c.remoteRev(null, "BASE", local), false));
            } else properties = array(call(c.adapter, "getProperties", file, !depth.equals("empty")));
            List<PropEntry> out = new ArrayList<>();
            for (Object row : properties) {
                context.checkActive(); File target = (File) call(row, "getFile"); if (target == null) target = file;
                if (!atDepth(file.toPath(), target.toPath(), depth, Files.isDirectory(target.toPath()))) continue;
                String name = string(row, "getName");
                if (r.operation() == SvnOperation.PROPGET && !name.equals(r.propertyName())) continue;
                out.add(new PropEntry(target.toString(), name, r.withValues() || r.operation() == SvnOperation.PROPGET ? string(row, "getValue") : null));
            }
            return new PropListResult(List.copyOf(out));
        }
        case BLAME: {
            Object annotations = remote == null ? workingAnnotations(c, file, r, context)
                    : call(c.adapter, "annotate", remote, c.rev(r.revisionStart(), "1"), c.rev(r.revisionEnd(), "HEAD"), peg, false, false);
            List<BlameLine> out = new ArrayList<>(); int count = ((Number) call(annotations, "numberOfLines")).intValue();
            for (int i = r.startLine() - 1; i < count && out.size() < r.maxLines(); i++) {
                context.checkActive(); out.add(new BlameLine(i + 1, ((Number) call(annotations, "getRevision", i)).longValue(),
                        (String) call(annotations, "getAuthor", i), (String) call(annotations, "getLine", i)));
            }
            return new BlameResult(List.copyOf(out));
        }
        case DIFF:
            // Produce the patch in Java, so a user's Subversion external diff helper is never executed.
            return remote == null ? internalDiff(c, file, r, context) : repositoryDiff(c, remote, peg, r, file, context);
        case COMMIT: {
            for (Path path : resolved.paths()) SvnCommitGuard.requireNonLinkedPath(path);
            File[] files = resolved.paths().stream().map(Path::toFile).toArray(File[]::new);
            long revision = ((Number) call(c.adapter, "commit", files, r.message(), false)).longValue();
            if (revision < 0) throw new SvnToolException("SVN commit outcome is unknown; inspect history before retrying");
            return new CommitResult(revision, resolved.paths().stream().map(Path::toString).toList());
        }
        }
        throw new SvnToolException("Unsupported SVN operation");
    }

    /** Use the byte-aware editroom API when available, with the actual working-copy identity. */
    private static Object workingAnnotations(Client c, File file, SvnRequest r, SvnExecutionContext context) throws Exception {
        Object start = c.rev(r.revisionStart(), "1"), end = c.rev(r.revisionEnd(), "BASE");
        boolean byteAware = Arrays.stream(c.adapter.getClass().getMethods())
                .anyMatch(method -> method.getName().equals("annotateWithCharset") && method.getParameterCount() == 7);
        if (!byteAware) return call(c.adapter, "annotate", file, start, end);
        Object local = localInfo(c, file);
        Base origin = base(c, file, local);
        if (origin == null) throw new SvnToolException("The SVN target has not been committed yet, so it has no annotations");
        // For a scheduled copy the source revision, not HEAD at the destination, is its committed identity.
        Object anchor = origin.revision();
        if (r.revisionEnd() == null || r.revisionEnd().equals("BASE")) end = anchor;
        if ("BASE".equals(r.revisionStart())) start = anchor;
        if (origin.copied()) {
            // annotateWithCharset substitutes the repository URL for a copy root; WC-only
            // revision keywords have to be resolved before that substitution.
            if ("COMMITTED".equals(r.revisionStart()) || "PREV".equals(r.revisionStart()))
                start = c.remoteRev(r.revisionStart(), "1", local);
            if ("COMMITTED".equals(r.revisionEnd()) || "PREV".equals(r.revisionEnd()))
                end = c.remoteRev(r.revisionEnd(), "BASE", local);
        }
        if (origin.copied() && call(local, "getCopyUrl") == null) {
            // Children in an uncommitted directory copy do not name their original URL in WC info.
            // URL annotation can honor the historical MIME charset, but exposes no workspace-charset argument.
            Object annotations = call(c.adapter, "annotate", origin.url(), start, end, anchor, false, false);
            int count = ((Number) call(annotations, "numberOfLines")).intValue();
            for (int i = 0; i < count; i++) {
                context.checkActive();
                String line = (String) call(annotations, "getLine", i);
                if (line.indexOf('\ufffd') >= 0)
                    throw new SvnToolException("Copied-path annotation contains a replacement character; the JavaHL URL API cannot use the workspace charset. Use SVN CLI to inspect it.");
            }
            return annotations;
        }
        return call(c.adapter, "annotateWithCharset", file, start, end, anchor, false, false,
                context.textCharset(file.toPath()).name());
    }

    private static InfoEntry repositoryInfoEntry(Object row, String target) throws Exception {
        return new InfoEntry(target, string(row, "getUrlString"), string(row, "getRepository"), string(row, "getUuid"),
                revision(call(row, "getRevision")), nodeKind(row), revision(call(row, "getLastChangedRevision")),
                string(row, "getLastCommitAuthor"), date(call(row, "getLastChangedDate")), null);
    }
    private static InfoResult repositoryInfo(Client c, Object target, Object peg, SvnRequest r, SvnExecutionContext context) throws Exception {
        String depth = r.depth() == null ? "empty" : r.depth();
        Object rev = c.rev(r.revision(), "HEAD"), root = call(c.adapter, "getInfo", target, rev, peg);
        String base = string(root, "getUrlString");
        List<InfoEntry> out = new ArrayList<>(); out.add(repositoryInfoEntry(root, base));
        if (!depth.equals("empty") && nodeKind(root).equals("dir")) {
            Object[] entries = array(call(c.adapter, "getList", target, rev, peg, depth.equals("infinity")));
            if (entries.length > 2000) throw new SvnToolException("SVN info exceeds the entry limit");
            for (Object entry : entries) {
                context.checkActive(); String relative = string(entry, "getPath");
                if (relative.isEmpty() || relative.equals(".") || depth.equals("files") && nodeKind(entry).equals("dir")) continue;
                String url = SvnRepositoryTarget.child(base, relative);
                out.add(repositoryInfoEntry(call(c.adapter, "getInfo", c.url(url), rev, rev), url));
            }
        }
        return new InfoResult(List.copyOf(out));
    }
    private static PropListResult repositoryProperties(Client c, Object target, Object peg, SvnRequest r, SvnExecutionContext context) throws Exception {
        String depth = r.depth() == null ? "empty" : r.depth();
        Object rev = c.rev(r.revision(), "HEAD");
        String base = string(call(c.adapter, "getInfo", target, rev, peg), "getUrlString");
        Object[] properties = array(call(c.adapter, "getProperties", target, rev, peg, !depth.equals("empty")));
        if (properties.length > 2000) throw new SvnToolException("SVN properties exceed the entry limit");
        List<PropEntry> out = new ArrayList<>();
        for (Object property : properties) {
            context.checkActive(); String name = string(property, "getName");
            if (r.operation() == SvnOperation.PROPGET && !name.equals(r.propertyName())) continue;
            String url = string(property, "getUrl"); if (url == null) url = base;
            url = SvnRepositoryTarget.resolve(url, base);
            String basePath = java.net.URI.create(base).getPath(), path = java.net.URI.create(url).getPath();
            if (!path.equals(basePath)) {
                String rest = path.substring((basePath.endsWith("/") ? basePath.length() - 1 : basePath.length()) + 1);
                if (depth.equals("empty") || !depth.equals("infinity") && rest.contains("/")) continue;
                if (depth.equals("files") && nodeKind(call(c.adapter, "getInfo", c.url(url), rev, rev)).equals("dir")) continue;
            }
            out.add(new PropEntry(url, name, r.withValues() || r.operation() == SvnOperation.PROPGET ? string(property, "getValue") : null));
        }
        return new PropListResult(List.copyOf(out));
    }
    /** A repository patch uses only read APIs; configured external diff programs are never invoked. */
    private static SvnResult repositoryDiff(Client c, Object target, Object peg, SvnRequest r, File anchor, SvnExecutionContext context) throws Exception {
        Object from = c.rev(r.change() == null ? r.revisionFrom() : Long.toString(r.change() - 1), "HEAD");
        Object to = c.rev(r.change() == null ? r.revisionTo() : r.change().toString(), "HEAD");
        Object[] changes = array(call(c.adapter, "diffSummarize", target, peg, from, to, c.infinityDepth(), false));
        if (changes.length > 2000) throw new SvnToolException("SVN diff exceeds the entry limit");
        List<SummaryItem> summary = new ArrayList<>(); StringBuilder patch = new StringBuilder();
        boolean fileTarget = nodeKind(call(c.adapter, "getInfo", target, peg, peg)).equals("file");
        // Child paths in a summary are relative to the target at each operative revision.
        // Resolving them against the spelling at the peg can silently read an unrelated tree.
        Map<Object,String> directoryUrls = new HashMap<>();
        for (Object change : changes) {
            context.checkActive(); String kind = string(change, "getDiffKind");
            // For additions/deletions SVN's summary reports props=none (the node itself changed).
            // Keep that compact summary convention; the full patch still needs the existing side's properties.
            boolean oneSided = "added".equals(kind) || "deleted".equals(kind);
            boolean props = !r.ignoreProperties() && !oneSided && (Boolean) call(change, "propsChanged");
            if (kind.equals("normal") && !props) continue;
            String relative = fileTarget ? "" : string(change, "getPath");
            String url = fileTarget ? target.toString() : SvnRepositoryTarget.child(target.toString(), relative);
            summary.add(new SummaryItem(kind.equals("normal") ? ' ' : Character.toUpperCase(kind.charAt(0)), props, url));
            if (r.summarize()) continue;
            Object oldNode = kind.equals("added") ? null : historicalNode(c, target, from, peg, relative, fileTarget, directoryUrls);
            Object newNode = kind.equals("deleted") ? null : historicalNode(c, target, to, peg, relative, fileTarget, directoryUrls);
            boolean deleted = newNode == null;
            Object side = deleted ? from : to;
            Object info = call(c.adapter, "getInfo", deleted ? oldNode : newNode, side, fileTarget ? peg : side);
            if (nodeKind(info).equals("file") && !kind.equals("normal")) {
                byte[] oldBytes = kind.equals("added") ? new byte[0] : repositoryContent(c, oldNode, from, fileTarget ? peg : from);
                byte[] newBytes = kind.equals("deleted") ? new byte[0] : repositoryContent(c, newNode, to, fileTarget ? peg : to);
                patch.append(contentPatch(url, oldBytes, newBytes, () -> context.textCharset(anchor.toPath())));
            }
            if (props || oneSided && !r.ignoreProperties()) {
                Map<String,String> oldProps = kind.equals("added") ? Map.of() : propertyMap(array(call(c.adapter, "getProperties", oldNode, from, fileTarget ? peg : from, false)));
                Map<String,String> newProps = kind.equals("deleted") ? Map.of() : propertyMap(array(call(c.adapter, "getProperties", newNode, to, fileTarget ? peg : to, false)));
                Set<String> names = new TreeSet<>(oldProps.keySet()); names.addAll(newProps.keySet());
                for (String name : names) {
                    String oldValue = oldProps.getOrDefault(name, ""), newValue = newProps.getOrDefault(name, "");
                    if (!oldValue.equals(newValue) || oldProps.containsKey(name) != newProps.containsKey(name))
                        patch.append("\nProperty changes on: ").append(url).append('\n')
                                .append(!oldProps.containsKey(name) ? "Added: " : !newProps.containsKey(name) ? "Deleted: " : "Modified: ").append(name).append('\n')
                                .append(SvnInternalDiff.unified(name, oldValue, newValue));
                }
            }
            if ("added".equals(kind) || "deleted".equals(kind)) patch.append(nodeChange(kind, url));
            if (patch.length() > SvnOutputLimiter.MAX_RAW_BYTES) throw new SvnToolException("SVN diff exceeds the input limit");
        }
        return r.summarize() ? new SummaryResult(List.copyOf(summary)) : new DiffResult(patch.toString());
    }
    private static Object historicalNode(Client c, Object target, Object revision, Object peg, String relative,
            boolean fileTarget, Map<Object,String> directoryUrls) throws Exception {
        if (fileTarget) return target;
        String root = directoryUrls.get(revision);
        if (root == null) {
            root = string(call(c.adapter, "getInfo", target, revision, peg), "getUrlString");
            if (root == null) throw new SvnToolException("Could not resolve the directory at the requested SVN revision");
            directoryUrls.put(revision, root);
        }
        return relative.isEmpty() || relative.equals(".") ? c.url(root) : c.url(SvnRepositoryTarget.child(root, relative));
    }
    private static byte[] repositoryContent(Client c, Object url, Object revision, Object peg) throws Exception {
        try (InputStream in = (InputStream) call(c.adapter, "getContent", url, revision, peg)) {
            byte[] bytes = in.readNBytes(SvnOutputLimiter.MAX_RAW_BYTES + 1);
            if (bytes.length > SvnOutputLimiter.MAX_RAW_BYTES) throw new SvnToolException("SVN content exceeds the input limit");
            return bytes;
        }
    }

    private static SvnResult internalDiff(Client c, File file, SvnRequest r, SvnExecutionContext context) throws Exception {
        String from = r.change() == null ? r.revisionFrom() : Long.toString(r.change() > 0 ? r.change() - 1 : -r.change());
        String to = r.change() == null ? r.revisionTo() : Long.toString(r.change() > 0 ? r.change() : -r.change() - 1);
        Object local = localInfo(c, file);
        // A filesystem deletion without SVN scheduling is "missing", not a
        // pending repository deletion. svn diff ignores it, including for a direct target.
        if (!r.summarize() && to == null && !Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            for (Object row : array(call(c.adapter, "getStatus", file, false, true, false, true, false, null))) {
                context.checkActive();
                if (file.equals(call(row, "getFile")) && "missing".equals(status(string(row, "getTextStatus"))))
                    return new DiffResult("");
            }
        }
        if (r.summarize()) {
            List<SummaryItem> out = new ArrayList<>();
            for (Object row : array(call(c.adapter, "diffSummarize", call(local, "getUrl"), c.remoteRev(null, "BASE", local),
                    c.remoteRev(from, "BASE", local), c.remoteRev(to, "HEAD", local), c.infinityDepth(), false))) {
                context.checkActive();
                String kind = string(row, "getDiffKind");
                boolean properties = !r.ignoreProperties() && (Boolean) call(row, "propsChanged");
                if (!kind.equals("normal") || properties) out.add(new SummaryItem(kind.equals("normal") ? ' ' : Character.toUpperCase(kind.charAt(0)),
                        properties, string(row, "getPath")));
            }
            return new SummaryResult(List.copyOf(out));
        }
        if (nodeKind(local).equals("dir")) {
            if (from != null) throw new SvnToolException("Use SVN CLI for historical directory patches; " + c.product + " supports historical directory summaries.");
            StringBuilder patch = new StringBuilder(); int count = 0;
            for (Object row : changedRows(c, file, context)) {
                context.checkActive();
                if ((Boolean) call(row, "isFileExternal") || status(string(row, "getTextStatus")).equals("external")) continue;
                String state = status(string(row, "getTextStatus"));
                if (!Set.of("modified", "added", "deleted", "replaced", "normal").contains(state)) continue;
                File child = (File) call(row, "getFile");
                if (!child.toPath().toAbsolutePath().normalize().startsWith(file.toPath().toAbsolutePath().normalize()))
                    throw new SvnToolException(c.product + " returned a path outside the diff target");
                if (!PathSecurity.isWithin(file.toPath(), child.toPath()))
                    throw new SvnToolException(c.product + " diff target resolves outside the selected directory");
                if (++count > 2000) throw new SvnToolException(c.product + " diff exceeds the file limit; use SVN CLI");
                patch.append(filePatch(c, child, r, context, localInfo(c, child), from, to));
                if (patch.length() > SvnOutputLimiter.MAX_RAW_BYTES) throw new SvnToolException("SVN diff exceeds the input limit");
            }
            return new DiffResult(patch.toString());
        }
        return new DiffResult(filePatch(c, file, r, context, local, from, to));
    }

    /** SVN status names a deleted directory without its content, so ask for the content too. */
    private static Collection<Object> changedRows(Client c, File directory, SvnExecutionContext context) throws Exception {
        Map<File, Object> rows = new LinkedHashMap<>();
        for (Object row : array(call(c.adapter, "getStatus", directory, true, false, false, true, false, null))) {
            context.checkActive(); File child = (File) call(row, "getFile");
            rows.putIfAbsent(child, row);
            if (!nodeKind(row).equals("dir") || !string(row, "getTextStatus").equals("deleted")) continue;
            for (Object deleted : array(call(c.adapter, "getStatus", child, true, true, false, true, false, null)))
                rows.putIfAbsent((File) call(deleted, "getFile"), deleted);
        }
        return rows.values();
    }

    /** What the working copy was scheduled from; url and revision are arguments for repository reads. */
    private record Base(Object url, Object revision, boolean copied) { }

    /** Null when nothing committed exists to compare with. */
    private static Base base(Client c, File file, Object local) throws Exception {
        String schedule = string(local, "getSchedule");
        Object source = call(local, "getCopyUrl");
        if (source != null) return new Base(source, call(local, "getCopyRev"), true);
        if (schedule.equals("add") || schedule.equals("replace")) return null;
        boolean copied = false;
        for (Object row : array(call(c.adapter, "getStatus", file, false, true, false, true, false, null)))
            if (file.equals(call(row, "getFile"))) copied = (Boolean) call(row, "isCopied");
        if (!copied) return new Base(call(local, "getUrl"), call(local, "getRevision"), false);
        // Only the root of a copied directory names its source, and the item's own URL does not exist yet.
        for (File parent = file.getParentFile(); parent != null; parent = parent.getParentFile()) {
            Object info = localInfo(c, parent);
            if ((source = call(info, "getCopyUrl")) == null) continue;
            String relative = parent.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/');
            return new Base(c.url(SvnRepositoryTarget.child(source.toString(), relative)), call(info, "getCopyRev"), true);
        }
        throw new SvnToolException("Cannot find the copy source of " + file);
    }

    private static String filePatch(Client c, File file, SvnRequest r, SvnExecutionContext context, Object local, String from, String to) throws Exception {
        // Unlike native SVN, Java file streams follow symlinks. Do not read a link target as working content.
        for (Path check = file.toPath().toAbsolutePath(); check != null; check = check.getParent())
            if (Files.isSymbolicLink(check)) throw new SvnToolException("Use SVN CLI to diff symbolic links");
        boolean directory = nodeKind(local).equals("dir");
        byte[] before = new byte[0], after = new byte[0];
        boolean againstBase = from == null || from.equals("BASE");
        String schedule = to == null && againstBase ? string(local, "getSchedule") : null;
        boolean scheduledDelete = "delete".equals(schedule);
        Base base = againstBase ? base(c, file, local) : null;
        if (!directory) {
            // The adapter returns no content for the BASE of a copied file and fails for a replaced one.
            if (againstBase && base != null && base.copied()) before = repositoryContent(c, base.url(), base.revision(), base.revision());
            else if (!againstBase || base != null) try (InputStream in = (InputStream) call(c.adapter, "getContent", file, c.rev(from, "BASE"))) {
                before = in.readNBytes(SvnOutputLimiter.MAX_RAW_BYTES + 1);
            }
            if (to == null) {
                if (!scheduledDelete && Files.exists(file.toPath())) try (InputStream in = Files.newInputStream(file.toPath())) { after = in.readNBytes(SvnOutputLimiter.MAX_RAW_BYTES + 1); }
            } else try (InputStream in = (InputStream) call(c.adapter, "getContent", file, c.rev(to, "WORKING"))) {
                after = in.readNBytes(SvnOutputLimiter.MAX_RAW_BYTES + 1);
            }
        }
        context.checkActive();
        if (before.length > SvnOutputLimiter.MAX_RAW_BYTES || after.length > SvnOutputLimiter.MAX_RAW_BYTES) throw new SvnToolException("SVN diff exceeds the input limit");
        StringBuilder patch = new StringBuilder();
        if ("add".equals(schedule)) patch.append(nodeChange("added", file.toString()));
        if (scheduledDelete) patch.append(nodeChange("deleted", file.toString()));
        patch.append(contentPatch(file.toString(), before, after, () -> context.textCharset(file.toPath())));
        if (againstBase && base == null && string(local, "getSchedule").equals("replace"))
            patch.insert(0, "Replaced; the previously committed content is not shown: " + file + "\n");
        if (!r.ignoreProperties()) {
            Object url = call(local, "getUrl");
            Map<String, String> oldProperties = Map.of();
            if (!againstBase) oldProperties = propertyMap(array(call(c.adapter, "getProperties", url, c.remoteRev(from, "BASE", local), c.remoteRev(null, "BASE", local), false)));
            else if (base != null && number(base.revision()) > 0) oldProperties = propertyMap(array(call(c.adapter, "getProperties", base.url(), base.revision(), base.revision(), false)));
            Map<String, String> newProperties = to == null && (scheduledDelete || !Files.exists(file.toPath())) ? Map.of() : propertyMap(to == null ? array(call(c.adapter, "getProperties", file, false))
                    : array(call(c.adapter, "getProperties", url, c.remoteRev(to, "BASE", local), c.remoteRev(null, "BASE", local), false)));
            Set<String> names = new TreeSet<>(oldProperties.keySet()); names.addAll(newProperties.keySet());
            for (String name : names) {
                String oldValue = oldProperties.getOrDefault(name, ""), newValue = newProperties.getOrDefault(name, "");
                if (!oldValue.equals(newValue) || oldProperties.containsKey(name) != newProperties.containsKey(name)) patch.append("\nProperty changes on: ").append(file).append('\n')
                        .append(!oldProperties.containsKey(name) ? "Added: " : !newProperties.containsKey(name) ? "Deleted: " : "Modified: ").append(name).append('\n')
                        .append(SvnInternalDiff.unified(name, oldValue, newValue));
            }
        }
        return patch.toString();
    }

    /** Byte changes must not disappear through loss-prone or many-to-one decoding. */
    private static String contentPatch(String path, byte[] before, byte[] after, java.util.function.Supplier<Charset> charsetSupplier) throws SvnToolException {
        if (Arrays.equals(before, after)) return "";
        if (containsNul(before) || containsNul(after)) return "Binary content differs: " + path + "\n";
        Charset charset = charsetSupplier.get();
        String oldText, newText;
        try {
            oldText = charset.newDecoder().decode(ByteBuffer.wrap(before)).toString();
            newText = charset.newDecoder().decode(ByteBuffer.wrap(after)).toString();
        } catch (CharacterCodingException e) {
            return "Byte content differs; cannot decode both sides as " + charset.name()
                    + ": " + path + "\n";
        }
        if (oldText.equals(newText))
            return "Byte content differs; decoded text is identical: " + path + "\n";
        return SvnInternalDiff.unified(path, oldText, newText);
    }

    private static String nodeChange(String kind, String path) {
        return ("added".equals(kind) ? "Added: " : "Deleted: ") + path + "\n";
    }
    private static boolean containsNul(byte[] bytes) {
        for (byte value : bytes) if (value == 0) return true;
        return false;
    }
    private static Map<String, String> propertyMap(Object[] properties) throws Exception {
        Map<String, String> result = new TreeMap<>();
        long size = 0;
        for (Object property : properties) {
            String value = Objects.toString(call(property, "getValue"), "");
            size += value.length();
            if (size > SvnOutputLimiter.MAX_RAW_BYTES) throw new SvnToolException("SVN properties exceed the input limit");
            result.put(string(property, "getName"), value);
        }
        return result;
    }

    /** Reads the working copy only. getInfo(File) also asks the repository, which fails for an item that is not committed yet. */
    private static Object localInfo(Client c, File file) throws Exception {
        Object[] rows = array(call(c.adapter, "getInfo", file, false));
        if (rows.length == 0) throw noWorkingInfo();
        requireWorkingNode(rows[0]);
        return rows[0];
    }
    private static SvnToolException noWorkingInfo() {
        return new SvnToolException("No versioned working-copy node was found for the target. Check that the path is under SVN version control.");
    }
    private static void requireWorkingNode(Object row) throws Exception {
        String kind = row == null ? null : nodeKind(row);
        if (!"file".equals(kind) && !"dir".equals(kind)) throw noWorkingInfo();
    }
    private static InfoEntry info(Object row, File file) throws Exception {
        Path root = file.toPath().toAbsolutePath();
        if (!Files.isDirectory(root)) root = root.getParent();
        while (root != null && !Files.isDirectory(root.resolve(".svn"))) root = root.getParent();
        return new InfoEntry(file.toString(), string(row, "getUrlString"), string(row, "getRepository"), string(row, "getUuid"),
                revision(call(row, "getRevision")), nodeKind(row), revision(call(row, "getLastChangedRevision")),
                string(row, "getLastCommitAuthor"), date(call(row, "getLastChangedDate")), root == null ? null : root.toString());
    }
    private static boolean atDepth(Path base, Path target, String depth, boolean directory) {
        base = base.toAbsolutePath().normalize(); target = target.toAbsolutePath().normalize();
        if (!target.startsWith(base)) return false;
        if (target.equals(base)) return true;
        int distance = base.relativize(target).getNameCount();
        return depth.equals("infinity") || distance == 1 && (depth.equals("immediates") || depth.equals("files") && !directory);
    }
    /** SVNNodeKind prints "directory"; svn --xml and the rest of this product use "dir". */
    private static String nodeKind(Object row) throws Exception {
        String kind = string(row, "getNodeKind");
        return "directory".equals(kind) ? "dir" : kind;
    }
    private static String status(String value) { return value == null || "non-svn".equals(value) ? "none" : value; }
    private static String remoteStatus(Object row, boolean checked) throws Exception {
        if (!checked) return null;
        String text = status(string(row, "getRepositoryTextStatus"));
        if (!"none".equals(text)) return text;
        // svn status --xml omits repos-status when the server has no changes.
        return "none".equals(status(string(row, "getRepositoryPropStatus"))) ? null : text;
    }
    private static Long revision(Object revision) throws Exception { return revision == null ? null : number(revision); }
    private static long number(Object revision) throws Exception { return ((Number) call(revision, "getNumber")).longValue(); }
    private static Instant date(Object value) { return value == null ? null : ((Date) value).toInstant(); }
    private static String string(Object row, String getter) throws Exception { Object value = call(row, getter); return value == null ? null : value.toString(); }
    private static Object[] array(Object value) { return value == null ? new Object[0] : (Object[]) value; }
    private static String diagnostic(Throwable error) {
        while (error instanceof InvocationTargetException && error.getCause() != null) error = error.getCause();
        return error instanceof SvnToolException ? error.getMessage()
                : "editroom-subclipse / Subclipse could not initialize JavaHL. Check Preferences > Team > SVN and Eclipse Error Log.";
    }
    /** Resolve public API methods instead of opening implementation classes or private fields. */
    static Object call(Object target, String name, Object... arguments) throws Exception {
        Set<Class<?>> types = new LinkedHashSet<>(); publicTypes(target.getClass(), types);
        for (Class<?> type : types) for (Method method : type.getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != arguments.length) continue;
            Class<?>[] parameters = method.getParameterTypes(); boolean matches = true;
            for (int i = 0; i < arguments.length; i++) {
                Class<?> parameter = parameters[i];
                if (parameter == boolean.class) parameter = Boolean.class;
                if (parameter == int.class) parameter = Integer.class;
                if (parameter == long.class) parameter = Long.class;
                if (arguments[i] == null ? parameters[i].isPrimitive() : !parameter.isInstance(arguments[i])) { matches = false; break; }
            }
            if (matches) return method.invoke(target, arguments);
        }
        throw new NoSuchMethodException(name);
    }
    private static void publicTypes(Class<?> type, Set<Class<?>> types) {
        if (type == null) return;
        for (Class<?> api : type.getInterfaces()) { if (Modifier.isPublic(api.getModifiers())) types.add(api); publicTypes(api, types); }
        if (Modifier.isPublic(type.getModifiers())) types.add(type);
        publicTypes(type.getSuperclass(), types);
    }
    private static final class Client implements AutoCloseable {
        final String product, version;
        final Object manager, adapter;
        Client(String product, String version, Object manager, Object adapter) {
            this.product = product; this.version = version; this.manager = manager; this.adapter = adapter;
        }
        Object url(String value) throws Exception { return adapter.getClass().getClassLoader().loadClass(API + "SVNUrl").getConstructor(String.class).newInstance(value); }
        int infinityDepth() throws Exception { return adapter.getClass().getClassLoader().loadClass(API + "utils.Depth").getField("infinity").getInt(null); }
        Object rev(String value, String fallback) throws Exception {
            value = value == null ? fallback : value;
            ClassLoader loader = adapter.getClass().getClassLoader();
            Class<?> revision = loader.loadClass(API + "SVNRevision");
            if (value.matches("[0-9]+")) return loader.loadClass(API + "SVNRevision$Number").getConstructor(long.class).newInstance(Long.parseLong(value));
            if (value.startsWith("{")) return loader.loadClass(API + "SVNRevision$DateSpec").getConstructor(Date.class)
                    .newInstance(Date.from(java.time.LocalDate.parse(value.substring(1, value.length() - 1)).atStartOfDay(java.time.ZoneOffset.UTC).toInstant()));
            return revision.getField(value.equals("PREV") ? "PREVIOUS" : value).get(null);
        }
        Object remoteRev(String value, String fallback, Object info) throws Exception {
            value = value == null ? fallback : value;
            return switch (value) {
                case "BASE", "WORKING" -> committed(call(info, "getRevision"));
                case "COMMITTED" -> committed(call(info, "getLastChangedRevision"));
                case "PREV" -> rev(Long.toString(number(committed(call(info, "getLastChangedRevision"))) - 1), "BASE");
                default -> rev(value, fallback);
            };
        }
        private static Object committed(Object revision) throws SvnToolException {
            if (revision == null) throw new SvnToolException("The SVN target has not been committed yet, so it has no revision to compare or read");
            return revision;
        }
        @Override public void close() throws Exception { call(manager, "returnSVNClient", adapter); }
    }
}
