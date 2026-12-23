package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.compare.CompareUI;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;
import jp.updateit.editroom.mcchappy.core.UnifiedDiffApplier;

final class FileChangeSupport {
    private static final long MAX_COMPARE_BYTES = 2L * 1024L * 1024L;
    // Cap diff payloads, never the number of changed file paths in an item.
    private static final int MAX_CHANGES_PER_ITEM = 64;
    private static final int MAX_ACTIVE_ITEMS = 64;
    private static final int MAX_TRACKED_THREADS = 64;
    private static final int MAX_PATH_CHARS = 4_096;
    private static final int MAX_DIFF_CHARS = 256_000;
    private static final int MAX_ORIGINALS_PER_ITEM = 16;
    // A file remains in the summary even when its diff trail is too long to
    // reconstruct safely. Do not retain unbounded 256 KiB patches per file.
    private static final int MAX_HISTORY_DIFFS_FOR_COMPARE = 128;

    record Change(String path, String kind, String diff, boolean contentOnly, String moveSource, String moveTarget) {
        Change(String path, String kind, String diff) { this(path, kind, diff, false, null, null); }
        Change(String path, String kind, String diff, boolean contentOnly) { this(path, kind, diff, contentOnly, null, null); }
        boolean moved() { return moveSource != null && moveTarget != null; }
        HistoricalFileReview historicalReview() {
            if (moved()) return unavailableMove();
            return contentOnly ? HistoricalFileReview.recordedContent(kind, diff) : HistoricalFileReview.recorded(diff);
        }
    }

    private static HistoricalFileReview unavailableMove() {
        return HistoricalFileReview.unavailable("This rename did not retain verified complete contents for both paths. "
                + "Its partial content hunks cannot represent a full path deletion or addition.");
    }

    record ChangeSet(String itemId, String threadId, String turnId, String status, List<Change> changes) {
        List<Path> resolvedPaths(Path cwd) {
            ArrayList<Path> paths = new ArrayList<>();
            for (Change change : changes) {
                if (change.path() == null || change.path().isBlank()) {
                    continue;
                }
                paths.add(resolve(change.path(), cwd));
            }
            return List.copyOf(paths);
        }
    }

    record Review(String path, String kind, Path resolvedPath,
            String before, String after, boolean beforeExists, boolean afterExists,
            boolean binary, String note) {
        String marker() {
            if (!beforeExists && afterExists) {
                return "A";
            }
            if (beforeExists && !afterExists) {
                return "D";
            }
            return "M";
        }
    }

    private record FileSnapshot(boolean exists, String text, boolean binary, String note) {
        static FileSnapshot missing() {
            return new FileSnapshot(false, "", false, null);
        }
    }

    private final Map<String, ChangeSet> byItem = new ConcurrentHashMap<>();
    private final Set<String> activeItems = ConcurrentHashMap.newKeySet();
    private final Object itemCacheLock = new Object();
    private final Map<String, Path> cwdByThread = new ConcurrentHashMap<>();
    private final Map<String, Map<Path, FileSnapshot>> originalsByItem = new ConcurrentHashMap<>();
    // A review belongs to the entire Codex thread, not to its latest turn. Thread
    // navigation must not discard these summaries (and background runs update them).
    private final Map<String, LinkedHashMap<Path, Review>> reviewsByThread = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> completedItemsByThread = new ConcurrentHashMap<>();
    private final Object threadCacheLock = new Object();
    private final HistoricalReviewStore historicalReviews = new HistoricalReviewStore();

    private final Map<String, List<String>> pendingExclusions = new ConcurrentHashMap<>();
    void configureExclusions(String thread, String turn, List<String> patterns) {
        pendingExclusions.put(thread, List.copyOf(patterns));
        if (turn != null) turnHistory.configureExclusions(thread, turn, patterns);
    }
    private boolean excluded(String thread, String turn, Path path) {
        return turnHistory.excluded(thread, turn, path);
    }
    private final TurnChangeHistory turnHistory = new TurnChangeHistory(historicalReviews);
    private final Set<String> collectingThreads = ConcurrentHashMap.newKeySet();

    boolean collectionPending(String thread) {
        return thread != null && collectingThreads.contains(thread);
    }

    String collectionStatus(String thread) { return turnHistory.collectionStatus(thread); }

    void collectionStarted(String thread) {
        if (thread != null) collectingThreads.add(thread);
    }

    void collectionSettled(String thread) {
        if (thread != null) collectingThreads.remove(thread);
    }

    /** Actual pre-request/post-request bytes, independent of the server's edit tool. */
    void recordWorkspaceChanges(String thread, String turn, Path cwd,
            WorkspaceChangeCapture.Result result, String attributionNote) {
        if (!hasCaptureIdentity(thread, turn)) return;
        CapturedChanges captured = new CapturedChanges(thread, turn, cwd, attributionNote);
        result.changes().forEach(captured::accept);
        captured.publish(result.complete(), result.diagnostic());
    }

    /**
     * Decode, persist and release one captured pair at a time. A large project
     * must not retain all baseline text or all changed-file text in Java heap.
     * This worker-only path publishes the lightweight index after durable writes.
     */
    void recordWorkspaceChanges(String thread, String turn, Path cwd,
            WorkspaceChangeCapture.Snapshot snapshot, Set<Path> reportedPaths, String attributionNote) {
        if (!hasCaptureIdentity(thread, turn)) {
            snapshot.close();
            return;
        }
        CapturedChanges captured = new CapturedChanges(thread, turn, cwd, attributionNote);
        WorkspaceChangeCapture.Completion completion;
        try {
            completion = snapshot.finish(reportedPaths, captured::accept);
        } catch (RuntimeException failure) {
            // Preserve verified pairs already emitted by the scanner even if
            // a later entry fails. The caller reports the specific failure.
            captured.publish(false, "The project file comparison did not finish.");
            throw failure;
        }
        captured.publish(completion.complete(), completion.diagnostic());
    }

    private boolean hasCaptureIdentity(String thread, String turn) {
        if (thread != null && turn != null) return true;
        if (thread != null) collectingThreads.remove(thread);
        return false;
    }

    private final class CapturedChanges {
        private final String thread;
        private final String turn;
        private final Path cwd;
        private final String attributionNote;
        private final ArrayList<FileChangeRecord.File> files = new ArrayList<>();
        private int unsaved;

        CapturedChanges(String thread, String turn, Path cwd, String attributionNote) {
            this.thread = thread;
            this.turn = turn;
            this.cwd = cwd;
            this.attributionNote = attributionNote;
        }

        void accept(WorkspaceChangeCapture.Change change) {
            String path = change.path().toAbsolutePath().normalize().toString();
            files.add(new FileChangeRecord.File(path, change.kind()));
            String note = mergeNotes(change.note(), attributionNote);
            HistoricalFileReview review = change.available()
                    ? new HistoricalFileReview(change.before(), change.after(), true, true, note)
                    : HistoricalFileReview.unavailable(note);
            if (!historicalReviews.putCaptured(HistoricalReviewStore.key(thread, turn,
                    TurnChangeHistory.WORKSPACE_SNAPSHOT_ID, path), review)) unsaved++;
        }

        void publish(boolean complete, String captureDiagnostic) {
            // Server history must never replace an observed final snapshot
            // with a patch that covers only apply_patch mutations.
            if (!files.isEmpty()) turnHistory.record(thread, turn, new FileChangeRecord(
                    TurnChangeHistory.WORKSPACE_SNAPSHOT_ID, List.copyOf(files)), cwd);
            String diagnostic = complete ? "" : captureDiagnostic;
            if (!complete && (diagnostic == null || diagnostic.isBlank())) {
                diagnostic = "Some project files could not be checked for changes.";
            }
            if (unsaved != 0) diagnostic = mergeNotes(diagnostic,
                    "Could not save " + unsaved + " captured file comparison(s) to local change history. "
                            + "These comparisons may be unavailable after restart.");
            turnHistory.collectionFinished(thread, turn, mergeNotes(diagnostic, attributionNote), cwd);
            collectingThreads.remove(thread);
        }
    }

    void collectionFailed(String thread, String turn, Path cwd, String diagnostic) {
        turnHistory.collectionFinished(thread, turn, diagnostic, cwd);
        if (thread != null) collectingThreads.remove(thread);
    }

    static Charset workspaceCharset(Path path) { return charset(path); }

    /** Workspace/global and content-type defaults are hints, even if the global default was customized. */
    static Charset explicitWorkspaceCharset(Path path, byte[] bytes) {
        var ws = ResourcesPlugin.getWorkspace();
        if (ws == null) return declaredTextCharset(bytes);
        var root = ws.getRoot();
        IFile[] files = root.findFilesForLocationURI(path.toUri());
        if (files.length == 0) {
            IFile handle = root.getFileForLocation(org.eclipse.core.runtime.Path.fromOSString(path.toString()));
            if (handle != null) files = new IFile[] { handle };
        }
        Charset selected = null;
        for (IFile file : files) {
            Charset value = explicitResourceCharset(file, bytes);
            if (value == null) continue;
            if (selected != null && !selected.equals(value))
                throw new IllegalStateException("Linked Eclipse resources specify conflicting encodings for " + path);
            selected = value;
        }
        return selected != null ? selected : declaredTextCharset(bytes);
    }

    static Charset explicitResourceCharset(IFile file, byte[] bytes) {
        try {
            String name = file.exists() ? file.getCharset(false) : null;
            Charset declared = declaredTextCharset(bytes);
            if (name != null) {
                Charset specific = Charset.forName(name);
                if (declared != null && !windowsShiftJis(specific).equals(windowsShiftJis(declared)))
                    throw new IllegalStateException("The file setting conflicts with its declared encoding: " + name);
                return specific;
            }
            if (declared != null) return declared;
            for (var parent = file.getParent(); name == null && parent != null
                    && !(parent instanceof IWorkspaceRoot); parent = parent.getParent()) {
                if (parent.exists()) name = parent.getDefaultCharset(false);
            }
            return name == null ? null : Charset.forName(name);
        } catch (RuntimeException invalid) {
            throw invalid;
        } catch (Exception error) {
            throw new IllegalStateException("Cannot resolve the explicit Eclipse resource encoding", error);
        }
    }

    // Eclipse's effective content description can include a type default (e.g. ISO-8859-1
    // for .properties); that is not an explicit declaration in these bytes.
    private static final java.util.regex.Pattern XML_ENCODING = java.util.regex.Pattern.compile(
            "<\\?xml\\s+version\\s*=\\s*(['\\x22])1\\.[0-9]+\\1\\s+encoding\\s*=\\s*"
            + "(['\\x22])([A-Za-z][A-Za-z0-9._-]*)\\2(?:\\s+standalone\\s*=\\s*(['\\x22])(?:yes|no)\\4)?\\s*\\?>");

    /** Text labelled Shift_JIS on Windows is normally its superset Windows-31J. */
    private static Charset windowsShiftJis(Charset charset) {
        return "Shift_JIS".equals(charset.name()) ? Charset.forName("windows-31j") : charset;
    }

    private static Charset declaredTextCharset(byte[] bytes) {
        boolean bom = bytes.length >= 3 && bytes[0] == (byte) 0xef && bytes[1] == (byte) 0xbb
                && bytes[2] == (byte) 0xbf;
        int off = bom ? 3 : 0;
        // XML declarations are anchored at the start. Do not parse document content or load entities.
        if (bytes.length >= off + 6 && bytes[off] == '<' && bytes[off + 1] == '?'
                && bytes[off + 2] == 'x' && bytes[off + 3] == 'm' && bytes[off + 4] == 'l') {
            for (int i = off + 5; i + 1 < bytes.length; i++) {
                if (bytes[i] != '?' || bytes[i + 1] != '>') continue;
                var declaration = new String(bytes, off, i + 2 - off, StandardCharsets.US_ASCII);
                var match = XML_ENCODING.matcher(declaration);
                if (match.matches()) {
                    Charset cs = Charset.forName(match.group(3));
                    if ("Shift_JIS".equals(cs.name())) {
                        // 0x8160 is U+301C in Shift_JIS, U+FF5E in Windows-31J. Prefer
                        // the declaration unless these bytes require Windows extensions.
                        try {
                            cs.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes));
                        } catch (java.nio.charset.CharacterCodingException requiresExtension) {
                            cs = windowsShiftJis(cs);
                        }
                    }
                    // A declaration readable as ASCII proves that the bytes are not UTF-16/32.
                    if (cs.name().startsWith("UTF-16") || cs.name().startsWith("UTF-32")) break;
                    if (bom && !StandardCharsets.UTF_8.equals(cs))
                        throw new IllegalStateException("The XML declaration conflicts with the UTF-8 BOM");
                    return cs;
                }
                break;
            }
        }
        return bom ? StandardCharsets.UTF_8 : null;
    }

    void setHistoryDirectory(Path directory) {
        historicalReviews.setDirectory(directory);
        turnHistory.setDirectory(directory);
    }
    java.util.concurrent.CompletableFuture<Void> pendingHistoryWrites() {
        return turnHistory.pendingWrites().thenCompose(ignored -> historicalReviews.pendingWrites());
    }
    FileChangeRecord filesForTurn(String thread, String turn) { return turnHistory.summary(thread, turn); }
    FileChangeRecord filesForTurn(String thread, String turn, FileChangeRecord recorded) {
        ArrayList<FileChangeRecord.File> normalized = new ArrayList<>();
        if (recorded != null) for (FileChangeRecord.File file : recorded.files()) {
            try { Path path = resolve(file.path(), cwd(thread, null)); if (!excluded(thread, turn, path)) normalized.add(new FileChangeRecord.File(path.toString(), file.kind())); }
            catch (java.nio.file.InvalidPathException ignored) { normalized.add(file); }
        }
        return TurnFileChanges.summarize(List.of(new FileChangeRecord(TurnFileChanges.SUMMARY_ID, normalized),
                turnHistory.summary(thread, turn)));
    }
    Map<String, FileChangeRecord> turnSummaries(String thread) { return turnHistory.summaries(thread); }
    /** Notified (off SWT, possibly under the history lock) when a thread's saved changes may have changed. */
    void addHistoryListener(java.util.function.Consumer<String> listener) { turnHistory.addListener(listener); }
    void removeHistoryListener(java.util.function.Consumer<String> listener) { turnHistory.removeListener(listener); }
    void restoreTurnHistory(String thread, Path cwd) { turnHistory.restore(thread, cwd); }
    void rememberHistoricalReference(HistoricalChangeReference ref) { turnHistory.rememberReference(ref); }
    void startTurn(String thread, String turn, Path cwd) {
        List<String> patterns = pendingExclusions.get(thread);
        if (patterns != null) turnHistory.configureExclusions(thread, turn, patterns);
        turnHistory.started(thread, turn, cwd);
    }
    void completeHistoryLoad(String thread) { turnHistory.historyLoaded(thread); }
    void completeHistoryLoad(String thread, HistoryBuilder builder) {
        turnHistory.historyLoaded(thread, builder.order);
    }
    void completeTurn(String thread, String turn) {
        turnHistory.complete(thread, turn);
        // Retire proposals from a stopped worker without discarding data needed
        // by an original completion notification already accepted before exit.
        // Retired entries share the existing bounded cache with completed items.
        if (thread != null && turn != null) synchronized (itemCacheLock) {
            byItem.forEach((identity, pending) -> {
                if (thread.equals(pending.threadId()) && turn.equals(pending.turnId())) activeItems.remove(identity);
            });
        }
    }
    HistoricalFileReview turnReview(HistoricalChangeReference ref) {
        return turnHistory.read(ref.threadId(), ref.turnId(), ref.resolvedPath());
    }
    /** Entire conversation comparison, using only the saved results of its turns. Runs off SWT. */
    HistoricalFileReview threadReview(String thread, Path path) {
        if (!turnHistory.hasCompleteHistory(thread)) return null;
        Path normalized = path.toAbsolutePath().normalize();
        ArrayList<HistoricalFileReview> sequence = new ArrayList<>();
        boolean found = false;
        for (Map.Entry<String, FileChangeRecord> turn : turnHistory.summaries(thread).entrySet()) {
            if (turn.getValue().files().stream().noneMatch(file -> file.path().equals(normalized.toString()))) continue;
            found = true;
            List<HistoricalFileReview> parts = turnHistory.compositionSequence(thread, turn.getKey(), normalized);
            if (parts == null) return null;
            for (HistoricalFileReview review : parts) {
                if (review == null || !review.available()) return review;
                // A reverted turn is an identity operation; its empty aggregate is not a hunk.
                if (!review.before().equals(review.after())) sequence.add(review);
            }
            if (sequence.size() > MAX_HISTORY_DIFFS_FOR_COMPARE) return HistoricalFileReview.unavailable(
                    "Too many saved turns to combine safely; open the comparison for an individual request.");
        }
        if (!found) return null;
        return sequence.isEmpty() ? new HistoricalFileReview("", "", false, true,
                "The saved changes contain no net difference for this file.") : TurnReviewComposer.compose(sequence);
    }
    void acceptTurnDiff(Map<String, Object> params) {
        if (acceptUnavailableAggregate(params, false)) return;
        String thread = JsonValues.string(params.get("threadId"));
        String turn = JsonValues.string(params.get("turnId"));
        turnHistory.diff(thread, turn, JsonValues.string(params.get("diff")), turnCwd(thread, turn, null));
    }
    void acceptFinalTurnDiff(Map<String, Object> params) {
        if (acceptUnavailableAggregate(params, true)) return;
        String thread = JsonValues.string(params.get("threadId"));
        String turn = JsonValues.string(params.get("turnId"));
        turnHistory.diff(thread, turn, JsonValues.string(params.get("diff")), turnCwd(thread, turn, null), true);
    }

    private boolean acceptUnavailableAggregate(Map<String, Object> params, boolean acceptedBeforeTermination) {
        if (params.get("diff") != null || !params.containsKey("_codexFileChanges")) return false;
        String thread = JsonValues.string(params.get("threadId"));
        String turn = JsonValues.string(params.get("turnId"));
        ArrayList<FileChangeRecord.File> files = new ArrayList<>();
        for (Object raw : JsonValues.array(params.get("_codexFileChanges"))) {
            Map<String, Object> file = JsonValues.object(raw);
            String path = JsonValues.string(file.get("path"));
            if (path != null && !path.isBlank()) files.add(new FileChangeRecord.File(path, FileChangeRecord.kind(file.get("kind"))));
        }
        turnHistory.unavailableDiff(thread, turn,
                new FileChangeRecord(TurnFileChanges.SUMMARY_ID, files), turnCwd(thread, turn, null),
                Boolean.TRUE.equals(params.get("_codexFileChangesComplete")), acceptedBeforeTermination);
        return true;
    }

    void acceptHistoryTurns(String thread, Path cwd, List<Map<String, Object>> turns) {
        setThreadCwd(thread, cwd);
        for (Map<String, Object> turn : turns) {
            String turnId = JsonValues.string(turn.get("id"));
            for (Object raw : JsonValues.array(turn.get("items"))) {
                Map<String, Object> item = JsonValues.object(raw);
                FileChangeRecord files = FileChangeRecord.fromItem(item);
                if (files == null) continue;
                turnHistory.record(thread, turnId, files, cwd);
                Path base = turnCwd(thread, turnId, cwd);
                Map<Path, RecordedChange> recorded = recordedChanges(item, base);
                for (FileChangeRecord.File file : files.files()) {
                    try {
                        Path resolved = resolve(file.path(), base);
                        historicalReviews.put(HistoricalReviewStore.key(thread, turnId, files.itemId(),
                                resolved.toString()), reviewOf(recorded.get(resolved)));
                    } catch (java.nio.file.InvalidPathException ignored) { }
                }
            }
            String status = JsonValues.string(turn.get("status"));
            if ("completed".equals(status) || "interrupted".equals(status) || "failed".equals(status)) {
                turnHistory.complete(thread, turnId);
            }
        }
    }

    /** Terminal notification ownership is authoritative even when status is omitted. */
    void acceptEvent(String method, Map<String, Object> params) {
        if ("turn/diff/updated".equals(method)) { acceptTurnDiff(params); return; }
        if ("item/fileChange/patchUpdated".equals(method)) {
            String itemId = JsonValues.string(params.get("itemId"));
            if (itemId == null || itemId.isBlank()) return;
            Map<String, Object> update = new LinkedHashMap<>();
            update.put("type", "fileChange");
            update.put("id", itemId);
            update.put("status", "inProgress");
            update.put("changes", JsonValues.array(params.get("changes")));
            Map<String, Object> event = new LinkedHashMap<>(params);
            event.put("item", update);
            acceptItem(event);
            return;
        }
        Map<String, Object> item = JsonValues.object(params.get("item"));
        if ("item/completed".equals(method) && !item.containsKey("status")) {
            Map<String, Object> completed = new LinkedHashMap<>(item);
            completed.put("status", "completed");
            Map<String, Object> event = new LinkedHashMap<>(params);
            event.put("item", completed);
            acceptItem(event);
        } else acceptItem(params);
    }

    HistoricalChangeReference reference(String threadId, String turnId, String itemId,
            FileChangeRecord.File file, Path fallback) {
        Path base = turnCwd(threadId, turnId, fallback);
        return new HistoricalChangeReference(threadId, turnId, itemId, file.path(), file.kind(),
                resolve(file.path(), base), base);
    }

    HistoricalFileReview savedReview(HistoricalChangeReference ref) {
        return historicalReviews.get(HistoricalReviewStore.key(ref.threadId(), ref.turnId(),
                ref.itemId(), ref.resolvedPath().toString()));
    }

    static HistoricalFileReview recordedReview(HistoricalChangeReference ref, Map<String, Object> item) {
        return reviewOf(recordedChanges(item, ref.cwd()).get(ref.resolvedPath()));
    }

    private record RecordedChange(Map<String, Object> value, boolean move) { }

    /** Index one operation without parsing or retaining its formatted comparisons. */
    private static Map<Path, RecordedChange> recordedChanges(Map<String, Object> item, Path cwd) {
        var index = new HashMap<Path, RecordedChange>();
        for (Object raw : JsonValues.array(item.get("changes"))) {
            Map<String, Object> change = JsonValues.object(raw);
            String path = JsonValues.string(change.get("path"));
            if (path == null) continue;
            try {
                Path source = resolve(path, cwd);
                String moved = FileChangeRecord.movePath(change.get("kind"));
                if (moved != null) {
                    Path target = resolve(moved, cwd);
                    if (!source.equals(target)) {
                        var entry = new RecordedChange(change, true);
                        index.putIfAbsent(source, entry);
                        index.putIfAbsent(target, entry);
                        continue;
                    }
                }
                // Preserve the first matching change, including overlapping move paths.
                index.putIfAbsent(source, new RecordedChange(change, false));
            } catch (java.nio.file.InvalidPathException ignored) { }
        }
        return index;
    }

    private static HistoricalFileReview reviewOf(RecordedChange recorded) {
        if (recorded == null) return HistoricalFileReview.unavailable("The file was not present in the saved operation.");
        if (recorded.move()) return unavailableMove();
        Map<String, Object> change = recorded.value();
        Object kind = change.get("kind");
        String diff = JsonValues.string(change.get("diff"));
        return contentOnly(kind) ? HistoricalFileReview.recordedContent(FileChangeRecord.kind(kind), diff)
                : HistoricalFileReview.recorded(diff);
    }

    private void rememberHistoricalReview(ChangeSet set, Change change, Path path,
            FileSnapshot capturedBefore, FileSnapshot after, Map<Path, FileSnapshot> originals, Path cwd) {
        HistoricalFileReview review = change.historicalReview();
        if (change.moved()) {
            review = movedReview(change, originals, cwd);
        } else if (!review.fullContent() && review.available() && capturedBefore != null && !capturedBefore.binary() && !after.binary()
                && capturedBefore.text().length() <= HistoricalFileReview.MAX_TEXT_CHARS
                && after.text().length() <= HistoricalFileReview.MAX_TEXT_CHARS) {
            try {
                if (UnifiedDiffApplier.apply(capturedBefore.text(), change.diff()).equals(after.text())) {
                    review = new HistoricalFileReview(capturedBefore.text(), after.text(), true, true,
                            "Immutable contents captured for this operation and verified against its recorded diff.");
                }
            } catch (RuntimeException ignored) { /* Exact saved hunks remain available. */ }
        }
        historicalReviews.put(HistoricalReviewStore.key(set.threadId(), set.turnId(), set.itemId(),
                path.toString()), review);
    }

    private static HistoricalFileReview movedReview(Change change, Map<Path, FileSnapshot> originals, Path cwd) {
        if (originals == null || change.diff() == null) return unavailableMove();
        Path source = resolve(change.moveSource(), cwd), target = resolve(change.moveTarget(), cwd);
        FileSnapshot before = originals.get(source), targetBefore = originals.get(target);
        FileSnapshot after = readSnapshot(target), sourceAfter = readSnapshot(source);
        if (before == null || targetBefore == null || !before.exists() || targetBefore.exists()
                || !after.exists() || sourceAfter.exists() || before.binary() || after.binary()) return unavailableMove();
        try {
            String expected = change.diff().isEmpty() ? before.text() : UnifiedDiffApplier.apply(before.text(), change.diff());
            if (!expected.equals(after.text())) return unavailableMove();
            boolean deleted = "delete".equals(change.kind());
            return new HistoricalFileReview(deleted ? before.text() : "", deleted ? "" : after.text(), true, true,
                    "Saved rename contents: the original source snapshot and destination were verified against the operation.");
        } catch (RuntimeException invalid) { return unavailableMove(); }
    }


    void setThreadCwd(String threadId, Path cwd) {
        if (threadId != null && cwd != null) {
            trimMap(cwdByThread, MAX_TRACKED_THREADS, threadId);
            cwdByThread.put(threadId, cwd.toAbsolutePath().normalize());
        }
    }

    void acceptItem(Map<String, Object> params) {
        Map<String, Object> item = JsonValues.object(params.get("item"));
        if (!"fileChange".equals(JsonValues.string(item.get("type")))) {
            return;
        }
        String itemId = JsonValues.string(item.get("id"));
        if (itemId == null) {
            return;
        }
        String threadId = JsonValues.string(params.get("threadId"));
        String turnId = JsonValues.string(params.get("turnId"));
        String status = JsonValues.string(item.get("status"));
        Path cwd = turnCwd(threadId, turnId, null);
        String identity = HistoricalReviewStore.key(threadId, turnId, itemId, "item");
        ChangeSet previous = byItem.get(identity);
        LinkedHashMap<Path, Change> merged = new LinkedHashMap<>();
        if (previous != null) for (Change change : previous.changes()) {
            merged.put(resolve(change.path(), cwd), change);
        }
        ArrayList<Change> changes = new ArrayList<>();
        for (Object raw : JsonValues.array(item.get("changes"))) {
            // A single Codex action may touch more than 64 files. Keep every
            // path in the thread index; bound only retained large diff strings.
            boolean keepDiff = changes.size() < MAX_CHANGES_PER_ITEM;
            Map<String, Object> value = JsonValues.object(raw);
            String path = bounded(JsonValues.string(value.get("path")), MAX_PATH_CHARS);
            if (path == null || path.isBlank()) {
                continue;
            }
            try { resolve(path, cwd); }
            catch (java.nio.file.InvalidPathException ignored) { continue; }
            Change old = merged.get(resolve(path, cwd));
            String diff = !value.containsKey("diff") && old != null ? old.diff()
                    : keepDiff ? diffWithinLimit(JsonValues.string(value.get("diff"))) : null;
            Map<String, Object> rawKind = JsonValues.object(value.get("kind"));
            boolean moveSpecified = rawKind.containsKey("move_path") || rawKind.containsKey("movePath");
            String moved = bounded(FileChangeRecord.movePath(value.get("kind")), MAX_PATH_CHARS);
            String source = path;
            if (old != null && old.moved() && !moveSpecified
                    && (!value.containsKey("kind") || "update".equals(FileChangeRecord.kind(value.get("kind"))))) {
                source = old.moveSource(); moved = old.moveTarget();
            }
            if (old != null && old.moved() && moveSpecified) {
                merged.remove(resolve(old.moveSource(), cwd));
                merged.remove(resolve(old.moveTarget(), cwd));
            }
            if (moved != null) {
                try {
                    Path sourcePath = resolve(source, cwd), targetPath = resolve(moved, cwd);
                    if (!sourcePath.equals(targetPath)) {
                        Change removed = new Change(source, "delete", diff, false, source, moved);
                        Change added = new Change(moved, "add", diff, false, source, moved);
                        changes.add(removed); changes.add(added);
                        merged.put(sourcePath, removed); merged.put(targetPath, added);
                        continue;
                    }
                } catch (java.nio.file.InvalidPathException ignored) { continue; }
            }
            Change change = new Change(
                    path,
                    !value.containsKey("kind") && old != null ? old.kind()
                            : bounded(FileChangeRecord.kind(value.get("kind")), 64),
                    diff,
                    !value.containsKey("kind") && old != null ? old.contentOnly() : contentOnly(value.get("kind")));
            changes.add(change);
            merged.put(resolve(path, cwd), change);
        }
        merged.entrySet().removeIf(entry -> excluded(threadId, turnId, entry.getKey()));
        ChangeSet set = new ChangeSet(itemId, threadId, turnId, status, List.copyOf(merged.values()));
        boolean terminal = "completed".equals(status) || "failed".equals(status) || "declined".equals(status);
        boolean alreadyCompleted = threadId != null && completedItemsByThread.getOrDefault(threadId, Set.of())
                .contains(itemKey(turnId, itemId));
        rememberItem(identity, set, !terminal && !alreadyCompleted);
        if ("completed".equals(status)) {
            turnHistory.record(threadId, turnId, new FileChangeRecord(itemId, set.changes().stream()
                    .map(change -> new FileChangeRecord.File(change.path(), change.kind())).toList()), cwd);
        }
        if (alreadyCompleted) {
            // A compact completion may be enriched by the authoritative history later.
            // Preserve newly available saved hunks, without reading a later workspace state.
            if ("completed".equals(status)) for (Change change : set.changes()) {
                historicalReviews.put(HistoricalReviewStore.key(threadId, turnId, itemId,
                        resolve(change.path(), cwd).toString()), change.historicalReview());
            }
            return;
        }

        if ("failed".equals(status) || "declined".equals(status)) {
            originalsByItem.remove(identity);
            return;
        }

        if (!"completed".equals(status)) {
            captureOriginals(set, cwd);
            return;
        }

        mergeCompletedReviews(set, cwd);
        // Workspace refresh is handled by the plug-in-lifetime observer for
        // ALL runs, including background threads and closed Views.
    }

    private void captureOriginals(ChangeSet set, Path cwd) {
        String identity = changeSetKey(set);
        Map<Path, FileSnapshot> snapshots;
        synchronized (itemCacheLock) {
            if (!byItem.containsKey(identity)) return;
            snapshots = originalsByItem.computeIfAbsent(identity, ignored -> new ConcurrentHashMap<>());
        }
        for (Change change : set.changes()) {
            if (snapshots.size() >= MAX_ORIGINALS_PER_ITEM) {
                break;
            }
            if (change.path() == null || change.path().isBlank()) {
                continue;
            }
            Path path = resolve(change.path(), cwd);
            snapshots.computeIfAbsent(path, FileChangeSupport::readSnapshot);
        }
    }

    private void rememberItem(String identity, ChangeSet set, boolean active) {
        synchronized (itemCacheLock) {
            if (!byItem.containsKey(identity) && byItem.size() >= MAX_ACTIVE_ITEMS) {
                String retired = byItem.keySet().stream().filter(key -> !activeItems.contains(key))
                        .findFirst().orElse(null);
                // Preserve admitted active proposals even if a caller exceeds
                // the coordinator's three-worker limit. The terminal event's
                // own contents can still be collected without caching a proposal.
                if (retired == null) return;
                byItem.remove(retired);
                originalsByItem.remove(retired);
            }
            byItem.put(identity, set);
            if (active) activeItems.add(identity); else activeItems.remove(identity);
        }
    }

    private void mergeCompletedReviews(ChangeSet set, Path cwd) {
        String thread = set.threadId();
        if (thread == null || thread.isBlank()) {
            originalsByItem.remove(changeSetKey(set));
            return;
        }
        LinkedHashMap<Path, Review> reviews = threadReviews(thread);
        Set<String> completed = completedItemsByThread.computeIfAbsent(thread,
                ignored -> ConcurrentHashMap.newKeySet());
        // Replayed events (including navigation replay) must not shift the
        // original before snapshot or count the same item twice.
        if (!completed.add(itemKey(set.turnId(), set.itemId()))) {
            originalsByItem.remove(changeSetKey(set));
            return;
        }
        Map<Path, FileSnapshot> originals = originalsByItem.remove(changeSetKey(set));
        synchronized (reviews) {
            for (Change change : set.changes()) {
                if (change.path() == null || change.path().isBlank()) {
                    continue;
                }
                Path path = resolve(change.path(), cwd);
                FileSnapshot after = readSnapshot(path);
                FileSnapshot before = originals == null ? null : originals.get(path);
                rememberHistoricalReview(set, change, path, before, after, originals, cwd);
                if (before == null) {
                    before = reconstructBefore(change, after);
                }
                Review latest = new Review(change.path(), change.kind(), path,
                        before.text(), after.text(), before.exists(), after.exists(),
                        before.binary() || after.binary(), mergeNotes(before.note(), after.note()));
                Review existing = reviews.get(path);
                // A later turn can undo an earlier change. It still belongs
                // to the thread's *changed file history* and must remain listed.
                reviews.put(path, existing == null ? latest : merge(existing, latest));
            }
        }
    }

    private static Review merge(Review first, Review latest) {
        return new Review(latest.path(), latest.kind(), latest.resolvedPath(),
                first.before(), latest.after(), first.beforeExists(), latest.afterExists(),
                first.binary() || latest.binary(), mergeNotes(first.note(), latest.note()));
    }

    private static FileSnapshot reconstructBefore(Change change, FileSnapshot after) {
        String kind = change.kind() == null ? "" : change.kind().toLowerCase();
        if (kind.contains("add")) {
            return FileSnapshot.missing();
        }
        if (after.binary()) {
            return new FileSnapshot(true, "", true,
                    "The pre-change content was not captured and the file is binary.");
        }
        if (change.diff() != null && !change.diff().isBlank()) {
            try {
                return new FileSnapshot(true, UnifiedDiffApplier.reverseApply(after.text(), change.diff()), false,
                        "The pre-change content was reconstructed from the Codex diff.");
            } catch (RuntimeException error) {
                return new FileSnapshot(true, after.text(), false,
                        "Unable to reconstruct the pre-change content: " + safeMessage(error));
            }
        }
        return new FileSnapshot(true, after.text(), false,
                "The pre-change content was not available.");
    }

    /** False after an old thread's bounded in-memory cache entry was evicted. */
    boolean hasThreadIndex(String threadId) {
        return threadId != null && (reviewsByThread.containsKey(threadId)
                || turnHistory.summaries(threadId).values().stream().anyMatch(files -> !files.files().isEmpty()));
    }

    List<Review> reviewsForThread(String threadId) {
        if (threadId == null || threadId.isBlank()) return List.of();
        LinkedHashMap<Path, Review> combined = new LinkedHashMap<>();
        LinkedHashMap<Path, Review> reviews = reviewsByThread.get(threadId);
        if (reviews != null) synchronized (reviews) { combined.putAll(reviews); }
        // Turn-level diffs also count, including when no fileChange item was received.
        FileChangeRecord summary = TurnFileChanges.summarize(turnHistory.summaries(threadId).values());
        for (FileChangeRecord.File file : summary.files()) {
            Path path = resolve(file.path(), cwd(threadId, null));
            Review existing = combined.get(path);
            if (existing == null) combined.put(path, new Review(file.path(), file.kind(), path,
                    "", "", !"A".equals(file.marker()), !"D".equals(file.marker()), false,
                    "Use the conversation link to compare the saved result for this turn."));
        }
        return combined.values().stream().sorted(Comparator.comparing(review -> review.path().toLowerCase())).toList();
    }

    /**
     * Extract only file-change items from the complete read-only history pages.
     * Accumulate on a worker thread, then publish atomically to avoid showing
     * a page-limited or partially failed history as a complete result.
     */
    static final class HistoryBuilder {
        private final Path cwd;
        private final boolean collectReviews;
        private final LinkedHashMap<Path, HistoryPath> paths = new LinkedHashMap<>();
        private final Set<String> itemIds = new HashSet<>();
        private final LinkedHashMap<String, LinkedHashSet<String>> order = new LinkedHashMap<>();

        HistoryBuilder(Path cwd) {
            this(cwd, true);
        }

        HistoryBuilder(Path cwd, boolean collectReviews) {
            this.cwd = cwd;
            this.collectReviews = collectReviews;
        }

        void appendPage(List<Map<String, Object>> turns) {
            for (Map<String, Object> turn : turns) {
                String turnId = JsonValues.string(turn.get("id"));
                LinkedHashSet<String> orderedItems = turnId == null ? null
                        : order.computeIfAbsent(turnId, ignored -> new LinkedHashSet<>());
                for (Object raw : JsonValues.array(turn.get("items"))) {
                    Map<String, Object> item = JsonValues.object(raw);
                    String itemId = JsonValues.string(item.get("id"));
                    if (itemId != null && orderedItems != null) orderedItems.add(itemId);
                    if (!collectReviews) continue;
                    if (!"fileChange".equals(JsonValues.string(item.get("type")))) {
                        continue;
                    }
                    String status = JsonValues.string(item.get("status"));
                    if (status != null && !"completed".equals(status)) {
                        continue;
                    }
                    if (itemId != null && !itemIds.add(itemKey(turnId, itemId))) {
                        continue;
                    }
                    for (Object part : JsonValues.array(item.get("changes"))) {
                        Map<String, Object> rawChange = JsonValues.object(part);
                        for (FileChangeRecord.File file : FileChangeRecord.filesFromChange(rawChange)) {
                            String name = bounded(file.path(), MAX_PATH_CHARS);
                            if (name == null || name.isBlank()) continue;
                            try {
                                Path path = resolve(name, cwd);
                                paths.computeIfAbsent(path, ignored -> new HistoryPath(name, path))
                                        .add(new Change(name,
                                                bounded(file.kind(), 64),
                                                FileChangeRecord.movePath(rawChange.get("kind")) == null
                                                        ? bounded(JsonValues.string(rawChange.get("diff")), MAX_DIFF_CHARS) : null));
                            } catch (java.nio.file.InvalidPathException ignored) {
                                // A bad entry cannot hide the remainder of a valid thread.
                            }
                        }
                    }
                }
            }
        }

        HistorySnapshot finish() {
            LinkedHashMap<Path, Review> history = new LinkedHashMap<>();
            for (HistoryPath path : paths.values()) {
                history.put(path.resolvedPath, path.review());
            }
            return new HistorySnapshot(history, Set.copyOf(itemIds));
        }
    }

    private static final class HistoryPath {
        private final String displayPath;
        private final Path resolvedPath;
        private final List<Change> chronology = new ArrayList<>();
        private Change first;
        private Change last;
        private boolean compareTruncated;

        HistoryPath(String displayPath, Path resolvedPath) {
            this.displayPath = displayPath;
            this.resolvedPath = resolvedPath;
        }

        void add(Change change) {
            if (first == null) {
                first = change;
            }
            last = change;
            if (!compareTruncated) {
                if (chronology.size() < MAX_HISTORY_DIFFS_FOR_COMPARE) {
                    chronology.add(change);
                } else {
                    compareTruncated = true;
                    chronology.clear();
                }
            }
        }

        Review review() {
            FileSnapshot after = readSnapshot(resolvedPath);
            String current = after.text();
            boolean unavailable = after.binary() || compareTruncated;
            String note = mergeNotes(after.note(), compareTruncated
                    ? "Too many changes to reconstruct a safe compare; the file is still listed."
                    : null);
            for (int i = chronology.size() - 1; i >= 0 && !unavailable; --i) {
                Change change = chronology.get(i);
                if (change.diff() == null || change.diff().isBlank()) {
                    unavailable = true;
                    note = mergeNotes(note, "The saved history lacks a diff for a file change.");
                    break;
                }
                try {
                    current = UnifiedDiffApplier.reverseApply(current, change.diff());
                } catch (RuntimeException error) {
                    unavailable = true;
                    note = mergeNotes(note, "Cannot reconstruct the thread's original content: "
                            + safeMessage(error));
                }
            }
            // The first/last operations define the *net* A/D/M status, even
            // when old saved files no longer exist in the current workspace.
            String firstKind = first.kind() == null ? "" : first.kind().toLowerCase();
            String lastKind = last.kind() == null ? "" : last.kind().toLowerCase();
            boolean beforeExists = !firstKind.contains("add");
            boolean afterExists = lastKind.contains("delete") ? false
                    : lastKind.contains("add") ? true : after.exists();
            if (unavailable && note == null) {
                note = "Historical compare is unavailable.";
            }
            return new Review(displayPath, last.kind(), resolvedPath,
                    unavailable ? after.text() : current, after.text(),
                    beforeExists, afterExists, after.binary(), note);
        }
    }

    static final class HistorySnapshot {
        private final Map<Path, Review> reviews;
        private final Set<String> completedItemIds;

        private HistorySnapshot(Map<Path, Review> reviews, Set<String> completedItemIds) {
            this.reviews = reviews;
            this.completedItemIds = completedItemIds;
        }
    }

    void mergeHistory(String threadId, HistorySnapshot history) {
        if (threadId == null || threadId.isBlank() || history == null) {
            return;
        }
        LinkedHashMap<Path, Review> reviews = threadReviews(threadId);
        synchronized (reviews) {
            for (Map.Entry<Path, Review> entry : history.reviews.entrySet()) {
                Review live = reviews.get(entry.getKey());
                // Saved pages may overlap with ongoing live notifications. The
                // saved oldest 'before' + live newest 'after' preserves both.
                reviews.put(entry.getKey(), live == null ? entry.getValue()
                        : merge(entry.getValue(), live));
            }
        }
        completedItemsByThread.computeIfAbsent(threadId,
                ignored -> ConcurrentHashMap.newKeySet()).addAll(history.completedItemIds);
    }

    /** Thread review and dedup caches are evicted together (unlike file rows). */
    private LinkedHashMap<Path, Review> threadReviews(String id) {
        synchronized (threadCacheLock) {
            LinkedHashMap<Path, Review> existing = reviewsByThread.get(id);
            if (existing != null) {
                return existing;
            }
            if (reviewsByThread.size() >= MAX_TRACKED_THREADS) {
                String oldest = reviewsByThread.keySet().iterator().next();
                reviewsByThread.remove(oldest);
                completedItemsByThread.remove(oldest);
            }
            LinkedHashMap<Path, Review> created = new LinkedHashMap<>();
            reviewsByThread.put(id, created);
            return created;
        }
    }

    void clearReviews() {
        synchronized (itemCacheLock) {
            byItem.clear();
            activeItems.clear();
            originalsByItem.clear();
        }
        reviewsByThread.clear();
        completedItemsByThread.clear();
    }

    ChangeSet forApproval(Map<String, Object> params) {
        String itemId = JsonValues.string(params.get("itemId"));
        String ownerThread = JsonValues.string(params.get("threadId"));
        String ownerTurn = JsonValues.string(params.get("turnId"));
        ChangeSet existing = itemId == null ? null : byItem.get(
                HistoricalReviewStore.key(ownerThread, ownerTurn, itemId, "item"));
        if (existing != null) {
            return existing;
        }
        String threadId = JsonValues.string(params.get("threadId"));
        String turnId = JsonValues.string(params.get("turnId"));
        return new ChangeSet(itemId, threadId, turnId, "inProgress", List.of());
    }

    Path cwd(String threadId, Path fallback) {
        return threadId == null ? fallback : cwdByThread.getOrDefault(threadId, fallback);
    }

    private Path turnCwd(String threadId, String turnId, Path fallback) {
        // History reads on another thread may evict cwdByThread between the
        // live observer restoring it and this notification being processed.
        Path recorded = turnHistory.cwd(threadId, turnId);
        return recorded == null ? cwd(threadId, fallback) : recorded;
    }

    static boolean saveDirtyEditors(Collection<Path> paths, Shell shell) {
        if (paths.isEmpty() || PlatformUI.getWorkbench().getActiveWorkbenchWindow() == null) {
            return true;
        }
        IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
        if (page == null) {
            return true;
        }
        Set<Path> normalized = new LinkedHashSet<>();
        paths.forEach(path -> normalized.add(path.toAbsolutePath().normalize()));
        ArrayList<IEditorPart> affected = new ArrayList<>();
        for (IEditorPart editor : page.getDirtyEditors()) {
            if (editor.getEditorInput() instanceof IFileEditorInput input && input.getFile().getLocation() != null) {
                Path file = input.getFile().getLocation().toFile().toPath().toAbsolutePath().normalize();
                if (normalized.contains(file)) {
                    affected.add(editor);
                }
            }
        }
        if (affected.isEmpty()) {
            return true;
        }
        boolean save = MessageDialog.openQuestion(shell, "Unsaved editors",
                "Codex is about to modify " + affected.size()
                        + " file(s) that have unsaved editor changes. Save those editors before approving?");
        if (!save) {
            return false;
        }
        for (IEditorPart editor : affected) {
            if (!page.saveEditor(editor, false) || editor.isDirty()) {
                return false;
            }
        }
        return true;
    }

    static void openCompare(Change change, Path cwd, Shell shell) {
        if (shell == null || shell.isDisposed()) return;
        SwtUiScheduler scheduler = new SwtUiScheduler(shell.getDisplay(), () -> !shell.isDisposed());
        CompletableFuture.supplyAsync(() -> {
            try { return prepareApprovalCompare(change, cwd); }
            catch (IOException error) { throw new CompletionException(error); }
        }).whenComplete((prepared, error) -> scheduler.async(() -> {
            if (error != null) {
                Throwable reason = error instanceof CompletionException && error.getCause() != null
                        ? error.getCause() : error;
                MessageDialog.openError(shell, "Unable to open Codex compare", safeMessage(reason));
                return;
            }
            try {
                CompareUI.openCompareEditor(new CodexCompareEditorInput(
                        change.path(), prepared.original(), prepared.proposed()));
            } catch (RuntimeException failure) {
                MessageDialog.openError(shell, "Unable to open Codex compare", safeMessage(failure));
            }
        }, null));
    }

    private record ApprovalComparison(String original, String proposed) { }

    private static ApprovalComparison prepareApprovalCompare(Change change, Path cwd) throws IOException {
        Path file = resolve(change.path(), cwd);
        String original = readText(file);
        String kind = change.kind() == null ? "update" : change.kind().toLowerCase();
        String proposed;
        if (kind.contains("delete")) {
            proposed = "";
        } else if (change.moved()) {
            String source = readText(resolve(change.moveSource(), cwd));
            proposed = change.diff() != null && change.diff().isEmpty() ? source
                    : UnifiedDiffApplier.apply(source, change.diff());
        } else if (kind.contains("add") && (change.diff() == null || change.diff().isBlank())) {
            proposed = "";
        } else {
            proposed = UnifiedDiffApplier.apply(original, change.diff());
        }
        return new ApprovalComparison(original, proposed);
    }

    static void openReviewCompare(Review review, Shell shell) {
        if (review.binary()) {
            MessageDialog.openInformation(shell, "Binary file changed",
                    review.path() + " cannot be displayed as a text diff."
                            + noteSuffix(review.note()));
            return;
        }
        if (review.note() != null && review.before().equals(review.after())) {
            MessageDialog.openWarning(shell, "Diff unavailable",
                    review.path() + " does not have a usable before/after comparison."
                            + noteSuffix(review.note()));
            return;
        }
        // Eclipse compare convention: the newer version is on the left, the older on the right.
        CompareUI.openCompareEditor(new CodexCompareEditorInput(
                review.path(), review.after(), review.before(),
                "After Codex", "Before Codex", "Codex diff: " + review.path()));
    }

    static void openHistoricalCompare(HistoricalFileReview review, String displayPath,
            String operation, Shell shell) {
        if (review == null || !review.available()) {
            MessageDialog.openWarning(shell, UiMessages.text("view.changes.unavailable"),
                    displayPath + noteSuffix(review == null ? "No saved diff is available." : review.note()));
            return;
        }
        String mode = UiMessages.text(review.fullContent() ? "view.changes.snapshot" : "view.changes.hunks");
        // Eclipse compare convention: the newer version is on the left, the older on the right.
        CompareUI.openCompareEditor(new CodexCompareEditorInput(displayPath, review.after(), review.before(),
                UiMessages.text("view.changes.after") + " (" + mode + ")",
                UiMessages.text("view.changes.before") + " (" + mode + ")",
                UiMessages.text("view.changes.compareTitle", displayPath, operation)));
    }

    private static String noteSuffix(String note) {
        return note == null || note.isBlank() ? "" : "\n\n" + note;
    }

    private static Path resolve(String raw, Path cwd) {
        Path path = Path.of(raw == null ? "" : raw);
        if (!path.isAbsolute() && cwd != null) {
            path = cwd.resolve(path);
        }
        return path.toAbsolutePath().normalize();
    }

    private static String readText(Path path) throws IOException {
        if (!Files.exists(path)) {
            return "";
        }
        long size = Files.size(path);
        if (size > MAX_COMPARE_BYTES) {
            throw new IOException("File exceeds the " + (MAX_COMPARE_BYTES / 1024 / 1024)
                    + " MiB compare limit: " + path);
        }
        return Files.readString(path, charset(path));
    }

    private static FileSnapshot readSnapshot(Path path) {
        try {
            if (!Files.exists(path) || !Files.isRegularFile(path)) {
                return FileSnapshot.missing();
            }
            long size = Files.size(path);
            if (size > MAX_COMPARE_BYTES) {
                return new FileSnapshot(true, "", true,
                        "The file exceeds the " + (MAX_COMPARE_BYTES / 1024 / 1024) + " MiB compare limit.");
            }
            byte[] bytes = Files.readAllBytes(path);
            if (looksBinary(bytes)) {
                return new FileSnapshot(true, "", true, "The file contains binary data.");
            }
            Charset charset = charset(path);
            return new FileSnapshot(true, new String(bytes, charset), false, null);
        } catch (IOException | RuntimeException error) {
            return new FileSnapshot(Files.exists(path), "", true,
                    "Unable to read the file for comparison: " + safeMessage(error));
        }
    }

    private static boolean looksBinary(byte[] bytes) {
        int sample = Math.min(bytes.length, 8192);
        for (int index = 0; index < sample; index++) {
            if (bytes[index] == 0) {
                return true;
            }
        }
        return false;
    }

    private static Charset charset(Path path) {
        if (ResourcesPlugin.getWorkspace() == null) {
            return StandardCharsets.UTF_8;
        }
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        IFile[] resources = root.findFilesForLocationURI(path.toUri());
        for (IFile resource : resources) {
            try {
                // A newly created file may not yet exist in Eclipse's cached
                // resource tree. Its handle can still inherit the folder charset.
                return Charset.forName(resource.getCharset(true));
            } catch (Exception ignored) { }
        }
        IFile handle = root.getFileForLocation(org.eclipse.core.runtime.Path.fromOSString(path.toString()));
        if (handle != null) try { return Charset.forName(handle.getCharset(true)); }
        catch (Exception ignored) { }
        org.eclipse.core.resources.IProject closest = null;
        int depth = -1;
        for (org.eclipse.core.resources.IProject project : root.getProjects()) {
            if (project.getLocation() == null) continue;
            Path location = project.getLocation().toFile().toPath().toAbsolutePath().normalize();
            if (path.startsWith(location) && location.getNameCount() > depth) {
                closest = project;
                depth = location.getNameCount();
            }
        }
        if (closest != null) try { return Charset.forName(closest.getDefaultCharset(true)); }
        catch (Exception ignored) { }
        return StandardCharsets.UTF_8;
    }

    private static String changeSetKey(ChangeSet set) {
        return HistoricalReviewStore.key(set.threadId(), set.turnId(), set.itemId(), "item");
    }

    private static String itemKey(String turnId, String itemId) {
        return (turnId == null ? "" : turnId) + "\u0000" + itemId;
    }

    private static String mergeNotes(String first, String second) {
        if (first == null || first.isBlank()) {
            return second;
        }
        if (second == null || second.isBlank() || first.equals(second)) {
            return first;
        }
        return first + " " + second;
    }


    private static boolean contentOnly(Object rawKind) {
        String kind = FileChangeRecord.kind(rawKind);
        return rawKind instanceof Map<?, ?> && ("add".equals(kind) || "delete".equals(kind));
    }

    private static String diffWithinLimit(String diff) {
        return diff != null && diff.length() > MAX_DIFF_CHARS ? null : diff;
    }

    private static String bounded(String value, int limit) {
        if (value == null || value.length() <= limit) {
            return value;
        }
        return value.substring(0, Math.max(0, limit - 1)) + "…";
    }

    private static <K, V> void trimMap(Map<K, V> map, int limit, K preservedKey) {
        if (map.size() < limit || map.containsKey(preservedKey)) {
            return;
        }
        K candidate = map.keySet().stream().findFirst().orElse(null);
        if (candidate != null) {
            map.remove(candidate);
        }
    }

    private static String safeMessage(Throwable error) {
        if (error == null) {
            return "Unknown error";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

}
