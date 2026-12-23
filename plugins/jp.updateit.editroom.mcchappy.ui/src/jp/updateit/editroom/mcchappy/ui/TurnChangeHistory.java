package jp.updateit.editroom.mcchappy.ui;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;

/** Lightweight per-turn index. Large comparisons live in the bounded snapshot store. */
final class TurnChangeHistory {
    private static final int LEGACY_MAGIC = 0x43545431;
    private static final int PREVIOUS_MAGIC = 0x43545432;
    private static final int AGGREGATE_MAGIC = 0x43545433;
    private static final int MAGIC = 0x43545434;
    static final String WORKSPACE_SNAPSHOT_ID = "codex-eclipse:workspace-snapshot";
    private static final int ORDER_MAGIC = 0x43544f31;
    private static final int MAX_THREADS = 64;
    private final HistoricalReviewStore reviews;
    private final LinkedHashMap<String, LinkedHashMap<String, State>> threads = new LinkedHashMap<>(16, .75f, true);
    private final Map<String, OrderWrite> queuedOrders = new java.util.HashMap<>();
    private final java.util.Set<String> completeThreads = new java.util.HashSet<>();
    private Path directory;
    private final java.util.concurrent.CopyOnWriteArrayList<java.util.function.Consumer<String>> listeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private CompletableFuture<Void> writes = CompletableFuture.completedFuture(null);

    private static final class State {
        final LinkedHashMap<String, FileChangeRecord> operations = new LinkedHashMap<>();
        final LinkedHashMap<String, FileChangeRecord.File> touched = new LinkedHashMap<>();
        final LinkedHashMap<String, HistoricalFileReview> aggregate = new LinkedHashMap<>();
        final LinkedHashMap<String, AggregateGap> aggregateGaps = new LinkedHashMap<>();
        boolean unknownAggregatePaths;
        FileChangeRecord restored;
        boolean complete;
        boolean completeSequence;
        // A running worker owns this pin. Server history and disk restoration
        // never recreate it; only an original live start/event may do so.
        boolean live;
        // null means no local filesystem comparison was performed for this turn.
        // Empty means complete; other values explain incomplete/ambiguous coverage.
        String collectionDiagnostic;
        long revision;
        long queuedRevision = -1;
        boolean scheduled;
        String snapshotId;
        java.util.function.Predicate<Path> excluded = ignored -> false;
        boolean policyConfigured;
        Path cwd;
        void changed() { revision++; snapshotId = null; }
        Snapshot snapshot() {
            return new Snapshot(cwd, summary(), List.copyOf(operations.values()), Map.copyOf(aggregate),
                    Map.copyOf(aggregateGaps), unknownAggregatePaths,
                    complete, completeSequence, snapshotId, revision, collectionDiagnostic);
        }
        FileChangeRecord summary() {
            ArrayList<FileChangeRecord> records = new ArrayList<>();
            if (restored != null) records.add(restored);
            records.addAll(operations.values());
            // The final aggregate defines net A/D/M; it is not another edit operation.
            LinkedHashMap<String, FileChangeRecord.File> result = new LinkedHashMap<>();
            for (FileChangeRecord.File file : TurnFileChanges.summarize(records).files()) result.put(file.path(), file);
            touched.forEach(result::putIfAbsent);
            return new FileChangeRecord(TurnFileChanges.SUMMARY_ID, List.copyOf(result.values()));
        }
    }

    private record Snapshot(Path cwd, FileChangeRecord files, List<FileChangeRecord> operations,
            Map<String, HistoricalFileReview> aggregate, Map<String, AggregateGap> aggregateGaps,
            boolean unknownAggregatePaths, boolean complete, boolean completeSequence,
            String snapshotId, long revision, String collectionDiagnostic) { }
    private record AggregateGap(List<String> operationsAtGap, boolean historyBackfilled) { }
    private record SavedTurn(String turn, Snapshot snapshot, long modified) { }
    private static final class OrderWrite {
        final Map<String, State> turns;
        boolean authoritative;
        OrderWrite(Map<String, State> turns) { this.turns = turns; }
    }

    TurnChangeHistory(HistoricalReviewStore reviews) { this.reviews = reviews; }
    synchronized void setDirectory(Path directory) { this.directory = directory; }

    /** Receives the thread id after its saved changes may have changed. Must not block. */
    void addListener(java.util.function.Consumer<String> listener) { listeners.add(listener); }
    void removeListener(java.util.function.Consumer<String> listener) { listeners.remove(listener); }

    private void notifyChanged(String thread) {
        for (java.util.function.Consumer<String> listener : listeners) {
            try { listener.accept(thread); }
            catch (RuntimeException error) {
                // A closing viewer must not interrupt recording or persistence.
            }
        }
    }
    synchronized CompletableFuture<Void> pendingWrites() { return writes; }

    private synchronized State state(String thread, String turn, Path cwd) {
        if (thread == null || thread.isBlank() || turn == null || turn.isBlank()) return null;
        Map<String, State> turns = thread(thread);
        if (turns == null) return null;
        State state = turns.computeIfAbsent(turn, ignored -> new State());
        if (!state.policyConfigured) {
            Path file = policyFile(thread, turn);
            if (file != null && Files.isRegularFile(file)) try {
                if (Files.size(file) <= 256 * 1024) {
                    state.excluded = policy(Files.readAllLines(file, StandardCharsets.UTF_8));
                    state.policyConfigured = true;
                }
            } catch (IOException | RuntimeException ignored) { /* Existing history remains available. */ }
        }
        // A server's thread-level cwd may describe an older request. Once a
        // turn has its own base, history replay must not replace that base.
        if (state.cwd == null && cwd != null) state.cwd = cwd;
        return state;
    }

    private LinkedHashMap<String, State> thread(String thread) {
        if (!threads.containsKey(thread) && threads.size() >= MAX_THREADS) {
            String evicted = threads.entrySet().stream()
                    .filter(entry -> entry.getValue().values().stream().noneMatch(state -> state.live))
                    .map(Map.Entry::getKey).findFirst().orElse(null);
            // The coordinator permits at most three workers. Keep the hard
            // metadata bound even if a caller violates that contract, without
            // discarding a pinned worker's already-recorded operation prefix.
            if (evicted == null) return null;
            threads.remove(evicted);
            completeThreads.remove(evicted);
        }
        return threads.computeIfAbsent(thread, ignored -> new LinkedHashMap<>());
    }

    synchronized boolean hasCompleteHistory(String thread) { return completeThreads.contains(thread); }

    synchronized String collectionStatus(String thread) {
        Map<String, State> turns = threads.get(thread);
        if (turns == null) return null;
        java.util.LinkedHashSet<String> notes = new java.util.LinkedHashSet<>();
        for (State state : turns.values()) {
            if (state.collectionDiagnostic != null && !state.collectionDiagnostic.isBlank()) {
                notes.add(state.collectionDiagnostic);
                if (notes.size() == 4) break;
            }
        }
        return notes.isEmpty() ? null : String.join("\n", notes);
    }

    synchronized void collectionFinished(String thread, String turn, String diagnostic, Path cwd) {
        State state = state(thread, turn, cwd);
        if (state == null) return;
        state.collectionDiagnostic = diagnostic == null ? "" : diagnostic;
        // Coverage metadata does not invalidate already saved content snapshots.
        state.revision++;
        if (state.complete && persist(thread, turn, state)) persistOrder(thread);
        notifyChanged(thread);
    }

    /** A turn keeps its original resolution base even when the separate thread cache is evicted. */
    synchronized Path cwd(String thread, String turn) {
        Map<String, State> turns = threads.get(thread);
        State state = turns == null ? null : turns.get(turn);
        return state == null ? null : state.cwd;
    }

    private Path policyFile(String thread, String turn) {
        return directory == null ? null : directory.resolve(prefix(thread) + HistoricalReviewStore.key(thread, turn, "", "") + ".exclusions");
    }
    private static java.util.function.Predicate<Path> policy(List<String> expressions) {
        List<java.util.regex.Pattern> patterns = expressions.stream().map(java.util.regex.Pattern::compile).toList();
        return path -> patterns.stream().anyMatch(pattern -> pattern.matcher(path.toAbsolutePath().normalize().toString().replace('\\', '/')).matches());
    }
    synchronized boolean excluded(String thread, String turn, Path path) {
        State state = state(thread, turn, null);
        return state != null && state.excluded.test(path);
    }
    synchronized void configureExclusions(String thread, String turn, List<String> expressions) {
        State state = state(thread, turn, null);
        if (state == null || state.policyConfigured) return;
        state.excluded = policy(expressions);
        state.policyConfigured = true;
        Path file = policyFile(thread, turn);
        if (file != null) try {
            Files.createDirectories(directory);
            Files.write(file, expressions, StandardCharsets.UTF_8);
        } catch (IOException ignored) { state.collectionDiagnostic = "Could not save the change history exclusion policy."; }
    }

    synchronized void started(String thread, String turn, Path cwd) {
        State state = state(thread, turn, cwd);
        // Only the original live submission can establish/refresh its own cwd.
        if (state != null && cwd != null) state.cwd = cwd;
        if (state != null && !state.complete) state.live = true;
        if (state != null && !state.completeSequence) {
            state.completeSequence = true;
            state.changed();
        }
        notifyChanged(thread);
    }

    synchronized void historyLoaded(String thread) {
        if (thread == null || thread.isBlank()) return;
        Map<String, State> turns = thread(thread);
        if (turns == null) return;
        turns.forEach((turn, state) -> {
            if (!state.completeSequence) { state.completeSequence = true; state.changed(); }
            persist(thread, turn, state);
        });
        if (turns.values().stream().noneMatch(state -> state.unknownAggregatePaths)) completeThreads.add(thread);
        persistOrder(thread);
        notifyChanged(thread);
    }

    /** A full ascending history read repairs ordering when live events arrived first. */
    synchronized void historyLoaded(String thread, Map<String, ? extends java.util.Collection<String>> order) {
        if (thread == null || thread.isBlank()) return;
        LinkedHashMap<String, State> turns = thread(thread);
        if (turns == null) return;
        LinkedHashMap<String, State> chronological = new LinkedHashMap<>();
        order.forEach((turn, itemIds) -> {
            State state = turns.get(turn);
            if (state == null) return;
            LinkedHashMap<String, FileChangeRecord> operations = new LinkedHashMap<>();
            for (String id : itemIds) {
                FileChangeRecord files = state.operations.get(id);
                if (files != null) operations.put(id, files);
            }
            state.operations.forEach(operations::putIfAbsent);
            boolean reordered = !List.copyOf(state.operations.keySet()).equals(List.copyOf(operations.keySet()));
            state.operations.clear();
            state.operations.putAll(operations);
            if (reordered || !state.completeSequence) state.changed();
            state.completeSequence = true;
            if (state.complete && !state.aggregateGaps.isEmpty()) {
                boolean repaired = false;
                for (Map.Entry<String, AggregateGap> entry : state.aggregateGaps.entrySet()) {
                    AggregateGap gap = entry.getValue();
                    // Merely re-reading the same known prefix cannot explain
                    // a later aggregate whose contents were not retained.
                    boolean hasMissingOperation = itemIds.stream().anyMatch(id -> !gap.operationsAtGap().contains(id)
                            && touches(state.operations.get(id), entry.getKey()));
                    if (!gap.historyBackfilled() && hasMissingOperation) {
                        entry.setValue(new AggregateGap(gap.operationsAtGap(), true));
                        repaired = true;
                    }
                }
                if (repaired) state.changed();
            }
            chronological.put(turn, state);
        });
        // Live turns begun after the paged read remain after the authoritative history.
        turns.forEach(chronological::putIfAbsent);
        turns.clear();
        turns.putAll(chronological);
        if (turns.values().stream().noneMatch(state -> state.unknownAggregatePaths)) completeThreads.add(thread);
        else completeThreads.remove(thread);
        turns.forEach((turn, state) -> persist(thread, turn, state));
        persistOrder(thread);
        notifyChanged(thread);
    }

    synchronized void record(String thread, String turn, FileChangeRecord files, Path cwd) {
        if (files == null) return;
        State state = state(thread, turn, cwd);
        if (state == null) return;
        ArrayList<FileChangeRecord.File> normalized = new ArrayList<>();
        for (FileChangeRecord.File file : files.files()) {
            try { Path path = resolve(file.path(), state.cwd); if (!state.excluded.test(path)) normalized.add(new FileChangeRecord.File(path.toString(), file.kind())); }
            catch (java.nio.file.InvalidPathException ignored) { /* Keep other valid files visible. */ }
        }
        String id = files.itemId() == null ? "anonymous:" + normalized.toString() : files.itemId();
        // Replay may add richer paths, but must not apply the same edit twice.
        FileChangeRecord previous = state.operations.get(id);
        if (previous != null) normalized = new ArrayList<>(TurnFileChanges.summarize(
                List.of(previous, new FileChangeRecord(id, normalized))).files());
        FileChangeRecord current = new FileChangeRecord(id, normalized);
        if (!current.equals(previous)) {
            state.operations.put(id, current);
            if (state.unknownAggregatePaths) for (FileChangeRecord.File file : normalized) {
                state.aggregateGaps.putIfAbsent(file.path(), new AggregateGap(List.of(), false));
            }
            state.changed();
            if (state.complete && persist(thread, turn, state)) persistOrder(thread);
        }
        notifyChanged(thread);
    }

    /** Repair an index from a link whose immutable comparison was already found. */
    synchronized void rememberReference(HistoricalChangeReference reference) {
        if (reference == null || reference.resolvedPath() == null) return;
        Map<String, State> turns = threads.get(reference.threadId());
        boolean unknown = turns == null || !turns.containsKey(reference.turnId());
        State state = state(reference.threadId(), reference.turnId(), reference.cwd());
        if (state == null) return;
        String path = reference.resolvedPath().toString();
        if (state.summary().files().stream().anyMatch(file -> file.path().equals(path))) return;
        state.touched.put(path, new FileChangeRecord.File(path, reference.kind()));
        state.revision++;
        if (unknown && TurnFileChanges.SUMMARY_ID.equals(reference.itemId())) {
            // The hit was an old summary with a missing index. Keep its known
            // pointer without inventing operation IDs or a complete sequence.
            state.snapshotId = TurnFileChanges.SUMMARY_ID;
        }
        if (persist(reference.threadId(), reference.turnId(), state)) persistOrder(reference.threadId());
    }

    synchronized void diff(String thread, String turn, String diff, Path cwd) {
        diff(thread, turn, diff, cwd, false);
    }

    /** Only the live tracker may finish an event already accepted before a process failure. */
    synchronized void diff(String thread, String turn, String diff, Path cwd, boolean acceptedBeforeTermination) {
        if (diff == null) return;
        State state = state(thread, turn, cwd);
        if (state == null || (state.complete && !acceptedBeforeTermination)) return;
        state.changed();
        state.aggregate.clear();
        state.aggregateGaps.clear();
        state.unknownAggregatePaths = false;
        long retained = 0;
        for (TurnFileChanges.Patch patch : TurnFileChanges.splitDiff(diff)) {
            try {
                String path = resolve(patch.path(), state.cwd).toString();
                if (state.excluded.test(Path.of(path))) continue;
                state.touched.put(path, new FileChangeRecord.File(path, patch.kind()));
                retained += patch.diff().length();
                HistoricalFileReview review = retained <= 4L * 1024 * 1024 && patch.diff().length() <= HistoricalFileReview.MAX_TEXT_CHARS
                        ? HistoricalFileReview.recorded(patch.diff())
                        : HistoricalFileReview.unavailable("The aggregate diff exceeds the comparison size limit.");
                state.aggregate.put(path, review);
            } catch (java.nio.file.InvalidPathException ignored) { }
        }
        // A previously changed path absent from the newest cumulative diff was reverted.
        // Retain it in history; never show its stale earlier diff as the final result.
        for (String path : state.touched.keySet()) state.aggregate.putIfAbsent(path,
                new HistoricalFileReview("", "", false, true,
                        "The final aggregate diff contains no net change for this file (the edit was reverted)."));
        if (state.complete && persist(thread, turn, state)) persistOrder(thread);
        notifyChanged(thread);
    }

    /** A bounded transport retained names, but not the complete aggregate bytes. */
    synchronized void unavailableDiff(String thread, String turn, FileChangeRecord files, Path cwd,
            boolean allPathsKnown, boolean acceptedBeforeTermination) {
        State state = state(thread, turn, cwd);
        if (state == null || (state.complete && !acceptedBeforeTermination)) return;
        if (files != null) for (FileChangeRecord.File file : files.files()) {
            try {
                String path = resolve(file.path(), state.cwd).toString();
                if (state.excluded.test(Path.of(path))) continue;
                state.touched.put(path, new FileChangeRecord.File(path, file.kind()));
            } catch (java.nio.file.InvalidPathException ignored) { }
        }
        state.changed();
        state.aggregate.clear();
        for (FileChangeRecord.File file : state.summary().files()) {
            List<String> known = state.operations.values().stream().filter(operation -> touches(operation, file.path()))
                    .map(FileChangeRecord::itemId).toList();
            state.aggregateGaps.put(file.path(), new AggregateGap(known, false));
        }
        state.unknownAggregatePaths |= !allPathsKnown;
        completeThreads.remove(thread);
        if (state.complete && persist(thread, turn, state)) persistOrder(thread);
        notifyChanged(thread);
    }

    private static boolean captured(Snapshot snapshot, Path path) {
        return snapshot.operations().stream().anyMatch(operation ->
                WORKSPACE_SNAPSHOT_ID.equals(operation.itemId()) && touches(operation, path.toString()));
    }

    private static boolean touches(FileChangeRecord operation, String path) {
        return operation != null && operation.files().stream().anyMatch(file -> file.path().equals(path));
    }

    synchronized FileChangeRecord summary(String thread, String turn) {
        Map<String, State> turns = threads.get(thread);
        State state = turns == null ? null : turns.get(turn);
        return state == null ? new FileChangeRecord(TurnFileChanges.SUMMARY_ID, List.of()) : state.summary();
    }

    synchronized Map<String, FileChangeRecord> summaries(String thread) {
        LinkedHashMap<String, FileChangeRecord> result = new LinkedHashMap<>();
        Map<String, State> turns = threads.get(thread);
        if (turns != null) turns.forEach((turn, state) -> result.put(turn, state.summary()));
        return result;
    }

    /** Called off SWT by the comparison loader or persistence worker. */
    HistoricalFileReview read(String thread, String turn, Path path) {
        Snapshot snapshot;
        synchronized (this) {
            Map<String, State> turns = threads.get(thread);
            State state = turns == null ? null : turns.get(turn);
            snapshot = state == null ? null : state.snapshot();
        }
        if (snapshot == null) {
            restore(thread, null);
            synchronized (this) {
                Map<String, State> turns = threads.get(thread);
                State state = turns == null ? null : turns.get(turn);
                snapshot = state == null ? null : state.snapshot();
            }
        }
        // A snapshot may exist without its optional local index.
        if (snapshot == null) return reviews.get(HistoricalReviewStore.key(
                thread, turn, TurnFileChanges.SUMMARY_ID, path.toString()));
        return read(thread, turn, path, snapshot);
    }

    private HistoricalFileReview read(String thread, String turn, Path path, Snapshot snapshot) {
        // A local capture covers the entire request interval. It wins over the
        // server's apply_patch-only aggregate, even after a full history reload.
        // An unavailable capture must also stay unavailable; today's disk or a
        // partial server patch cannot substitute for its missing original bytes.
        if (captured(snapshot, path)) {
            HistoricalFileReview captured = reviews.get(HistoricalReviewStore.key(
                    thread, turn, WORKSPACE_SNAPSHOT_ID, path.toString()));
            return captured != null ? captured : HistoricalFileReview.unavailable(
                    "The saved filesystem comparison is no longer available in the local history cache.");
        }
        AggregateGap gap = snapshot.aggregateGaps().get(path.toString());
        if ((gap != null && !gap.historyBackfilled()) || (gap == null && snapshot.unknownAggregatePaths())) {
            return HistoricalFileReview.unavailable("The complete aggregate diff was not retained. "
                    + "Earlier operations alone cannot prove this request's final contents; the missing recorded changes are required.");
        }
        if (snapshot.snapshotId() != null) {
            HistoricalFileReview saved = reviews.get(HistoricalReviewStore.key(
                    thread, turn, snapshot.snapshotId(), path.toString()));
            if (saved != null && saved.available()) return saved;
        }
        HistoricalFileReview aggregate = snapshot.aggregate().get(path.toString());
        if (aggregate != null && aggregate.available()) return aggregate;
        if (!snapshot.completeSequence()) return null; // A replay may be only a suffix.
        ArrayList<HistoricalFileReview> sequence = new ArrayList<>();
        for (FileChangeRecord operation : snapshot.operations()) {
            if (operation.files().stream().noneMatch(file -> file.path().equals(path.toString()))) continue;
            HistoricalFileReview review = reviews.get(HistoricalReviewStore.key(thread, turn, operation.itemId(), path.toString()));
            if (review == null) return null; // Ask the server for the complete sequence, not a prefix.
            sequence.add(review);
        }
        return sequence.isEmpty() ? null : TurnReviewComposer.compose(sequence);
    }

    /** Old cache versions displayed sparse text without reusable hunk coordinates. */
    List<HistoricalFileReview> compositionSequence(String thread, String turn, Path path) {
        HistoricalFileReview saved = read(thread, turn, path);
        if (saved == null) return null;
        if (!saved.available()) return List.of(saved);
        if (TurnReviewComposer.composable(saved)) return List.of(saved);
        List<FileChangeRecord> operations;
        synchronized (this) {
            Map<String, State> turns = threads.get(thread);
            State state = turns == null ? null : turns.get(turn);
            if (state == null || !state.completeSequence) return null;
            operations = List.copyOf(state.operations.values());
        }
        ArrayList<HistoricalFileReview> sequence = new ArrayList<>();
        for (FileChangeRecord operation : operations) {
            if (operation.files().stream().noneMatch(file -> file.path().equals(path.toString()))) continue;
            HistoricalFileReview review = reviews.get(HistoricalReviewStore.key(thread, turn, operation.itemId(), path.toString()));
            if (review == null) return null;
            sequence.add(review);
        }
        return sequence.isEmpty() ? List.of(saved) : List.copyOf(sequence);
    }

    synchronized void complete(String thread, String turn) {
        State state = state(thread, turn, null);
        if (state == null) return;
        state.live = false;
        if (!state.complete) { state.complete = true; state.revision++; }
        if (persist(thread, turn, state)) persistOrder(thread);
        notifyChanged(thread);
    }

    /** Save metadata even when late history is the first source of file paths. */
    private boolean persist(String thread, String turn, State state) {
        if (state.scheduled || state.queuedRevision == state.revision
                || (state.summary().files().isEmpty() && !state.unknownAggregatePaths
                        && state.collectionDiagnostic == null)) return false;
        state.scheduled = true;
        Path base = directory;
        writes = writes.handle((value, error) -> null).thenRunAsync(() -> {
            Snapshot snapshot;
            synchronized (this) {
                // A paged backfill can enrich/reorder a turn several times while
                // a write is queued. Retain one pending state, not all large diffs.
                snapshot = state.snapshot();
                state.queuedRevision = snapshot.revision();
                state.scheduled = false;
            }
            String snapshotId = snapshot.snapshotId();
            if (snapshot.complete() && snapshotId == null) {
                String candidateId = TurnFileChanges.SUMMARY_ID + ":" + java.util.UUID.randomUUID();
                for (FileChangeRecord.File file : snapshot.files().files()) {
                    Path path = Path.of(file.path());
                    HistoricalFileReview review = read(thread, turn, path, snapshot);
                    if (review != null && review.available()) {
                        // read() always uses the capture's own entry. Copying it again on every index
                        // write can fill the disk limit and evict the only entry that is ever read.
                        if (!captured(snapshot, path)) reviews.put(
                                HistoricalReviewStore.key(thread, turn, candidateId, path.toString()), review);
                        snapshotId = candidateId;
                    }
                }
            }
            reviews.pendingWrites().join();
            boolean indexed = base == null || writeIndex(base, thread, turn, snapshot, snapshotId);
            synchronized (this) {
                if (state.revision == snapshot.revision()) {
                    state.snapshotId = snapshotId;
                    if (!indexed) state.queuedRevision = -1; // A later replay may retry a failed cache write.
                    // Do not clear a newer aggregate received while this worker ran.
                    if (snapshotId != null) state.aggregate.clear();
                }
            }
        });
        return true;
    }

    private void persistOrder(String thread) {
        Path base = directory;
        if (base == null) return;
        Map<String, State> turns = thread(thread);
        if (turns == null) return;
        OrderWrite queued = queuedOrders.get(thread);
        if (queued != null && queued.turns == turns) {
            queued.authoritative |= completeThreads.contains(thread);
            return;
        }
        OrderWrite request = new OrderWrite(turns);
        request.authoritative = completeThreads.contains(thread);
        queuedOrders.put(thread, request);
        writes = writes.handle((value, error) -> null).thenRunAsync(() -> {
            List<String> order;
            boolean authoritative;
            synchronized (this) {
                queuedOrders.remove(thread, request);
                order = List.copyOf(request.turns.keySet());
                authoritative = request.authoritative;
            }
            writeOrder(base, thread, order, authoritative);
        });
    }

    /** Local index reads occur only on a worker while a thread is being loaded. */
    void restore(String thread, Path cwd) {
        Path base;
        synchronized (this) { base = directory; }
        if (base == null || !Files.isDirectory(base) || thread == null) return;
        List<SavedTurn> saved = savedTurns(base, thread, cwd);
        List<String> order = readOrder(base, thread);
        Map<String, Integer> rank = new java.util.HashMap<>();
        for (int index = 0; index < order.size(); index++) rank.put(order.get(index), index);
        saved.sort(java.util.Comparator.comparingInt((SavedTurn turn) -> rank.getOrDefault(turn.turn(), Integer.MAX_VALUE))
                .thenComparingLong(SavedTurn::modified).thenComparing(SavedTurn::turn));
        synchronized (this) {
            LinkedHashMap<String, State> turns = thread(thread);
            if (turns == null) return;
            LinkedHashMap<String, State> chronological = new LinkedHashMap<>();
            for (SavedTurn value : saved) {
                Snapshot snapshot = value.snapshot();
                State state = turns.get(value.turn());
                if (state == null) {
                    state = state(thread, value.turn(), snapshot.cwd());
                    if (state == null) continue;
                    for (FileChangeRecord operation : snapshot.operations()) state.operations.put(operation.itemId(), operation);
                    state.complete = snapshot.complete();
                    // A prefix of a still-running turn must be refreshed after restart.
                    state.completeSequence = snapshot.complete() && snapshot.completeSequence();
                    state.snapshotId = snapshot.snapshotId();
                    state.aggregateGaps.putAll(snapshot.aggregateGaps());
                    state.unknownAggregatePaths = snapshot.unknownAggregatePaths();
                    state.collectionDiagnostic = snapshot.collectionDiagnostic();
                } else {
                    LinkedHashMap<String, FileChangeRecord> operations = new LinkedHashMap<>();
                    for (FileChangeRecord operation : snapshot.operations()) operations.put(operation.itemId(), operation);
                    boolean covered = state.operations.entrySet().stream()
                            .allMatch(entry -> entry.getValue().equals(operations.get(entry.getKey())));
                    operations.putAll(state.operations);
                    if (!List.copyOf(state.operations.values()).equals(List.copyOf(operations.values()))) state.changed();
                    state.operations.clear();
                    state.operations.putAll(operations);
                    if (state.aggregate.isEmpty() && !completeThreads.contains(thread)) {
                        snapshot.aggregateGaps().forEach(state.aggregateGaps::putIfAbsent);
                        state.unknownAggregatePaths |= snapshot.unknownAggregatePaths();
                    }
                    if (covered && snapshot.complete()) {
                        state.complete = true;
                        state.completeSequence |= snapshot.completeSequence();
                        if (state.snapshotId == null && state.aggregate.isEmpty()) state.snapshotId = snapshot.snapshotId();
                    }
                    if (state.collectionDiagnostic == null) {
                        state.collectionDiagnostic = snapshot.collectionDiagnostic();
                    }
                }
                state.restored = snapshot.files();
                chronological.put(value.turn(), state);
            }
            if (completeThreads.contains(thread)) {
                // A concurrent full server read has more recent ordering than this disk read.
                chronological.forEach(turns::putIfAbsent);
            } else {
                turns.forEach(chronological::putIfAbsent);
                turns.clear();
                turns.putAll(chronological);
            }
        }
        notifyChanged(thread);
    }

    private static List<SavedTurn> savedTurns(Path base, String thread, Path cwd) {
        ArrayList<SavedTurn> result = new ArrayList<>();
        String prefix = prefix(thread);
        try (var paths = Files.list(base)) {
            for (Path file : paths.filter(p -> p.getFileName().toString().startsWith(prefix)
                    && p.getFileName().toString().endsWith(".turn-index"))
                    .sorted(java.util.Comparator.comparingLong(TurnChangeHistory::modified).thenComparing(Path::toString)).toList()) {
                try {
                    if (Files.size(file) > 16L * 1024 * 1024) continue;
                    try (DataInputStream in = new DataInputStream(Files.newInputStream(file))) {
                        int magic = in.readInt();
                        if ((magic != MAGIC && magic != AGGREGATE_MAGIC && magic != PREVIOUS_MAGIC
                                && magic != LEGACY_MAGIC) || !thread.equals(readString(in))) continue;
                        String turn = readString(in), savedCwd = readString(in);
                        FileChangeRecord files = new FileChangeRecord(TurnFileChanges.SUMMARY_ID, readFiles(in));
                        boolean complete = true, sequence = false;
                        String snapshotId = TurnFileChanges.SUMMARY_ID;
                        ArrayList<FileChangeRecord> operations = new ArrayList<>();
                        Map<String, AggregateGap> gaps = new LinkedHashMap<>();
                        boolean unknownPaths = false;
                        if (magic != LEGACY_MAGIC) {
                            complete = in.readBoolean(); sequence = in.readBoolean(); snapshotId = readString(in);
                            if (snapshotId.isBlank()) snapshotId = null;
                            int count = readCount(in);
                            for (int index = 0; index < count; index++) operations.add(new FileChangeRecord(readString(in), readFiles(in)));
                        }
                        if (magic == MAGIC || magic == AGGREGATE_MAGIC) {
                            unknownPaths = in.readBoolean();
                            int count = readCount(in);
                            for (int index = 0; index < count; index++) {
                                String path = readString(in);
                                boolean backfilled = in.readBoolean();
                                int knownCount = readCount(in);
                                ArrayList<String> known = new ArrayList<>();
                                for (int knownIndex = 0; knownIndex < knownCount; knownIndex++) known.add(readString(in));
                                gaps.put(path, new AggregateGap(List.copyOf(known), backfilled));
                            }
                        }
                        String collectionDiagnostic = magic == MAGIC && in.readBoolean() ? readString(in) : null;
                        if (in.read() != -1) continue;
                        result.add(new SavedTurn(turn, new Snapshot(savedCwd.isBlank() ? cwd : Path.of(savedCwd),
                                files, List.copyOf(operations), Map.of(), Map.copyOf(gaps), unknownPaths,
                                complete, sequence, snapshotId, 0, collectionDiagnostic), modified(file)));
                    }
                } catch (IOException | RuntimeException ignored) { /* A corrupt index cannot hide server history. */ }
            }
        } catch (IOException ignored) { /* Server history is still available. */ }
        return result;
    }

    private static long modified(Path path) {
        try { return Files.getLastModifiedTime(path).toMillis(); }
        catch (IOException ignored) { return 0L; }
    }
    private static String prefix(String thread) { return HistoricalReviewStore.key(thread, "", "", "") + "-"; }
    private static boolean writeIndex(Path base, String thread, String turn, Snapshot snapshot, String snapshotId) {
        Path temporary = null;
        try {
            Files.createDirectories(base);
            Path target = base.resolve(prefix(thread) + HistoricalReviewStore.key(thread, turn, "", "") + ".turn-index");
            temporary = Files.createTempFile(base, ".turn-index-", ".tmp");
            try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(temporary))) {
                out.writeInt(MAGIC); writeString(out, thread); writeString(out, turn);
                writeString(out, snapshot.cwd() == null ? "" : snapshot.cwd().toString());
                writeFiles(out, snapshot.files().files());
                out.writeBoolean(snapshot.complete()); out.writeBoolean(snapshot.completeSequence()); writeString(out, snapshotId);
                if (snapshot.operations().size() > 100_000) throw new IOException("Too many operations");
                out.writeInt(snapshot.operations().size());
                for (FileChangeRecord operation : snapshot.operations()) {
                    writeString(out, operation.itemId()); writeFiles(out, operation.files());
                }
                out.writeBoolean(snapshot.unknownAggregatePaths());
                if (snapshot.aggregateGaps().size() > 100_000) throw new IOException("Too many aggregate gaps");
                out.writeInt(snapshot.aggregateGaps().size());
                for (Map.Entry<String, AggregateGap> entry : snapshot.aggregateGaps().entrySet()) {
                    writeString(out, entry.getKey());
                    out.writeBoolean(entry.getValue().historyBackfilled());
                    if (entry.getValue().operationsAtGap().size() > 100_000) throw new IOException("Too many gap operations");
                    out.writeInt(entry.getValue().operationsAtGap().size());
                    for (String item : entry.getValue().operationsAtGap()) writeString(out, item);
                }
                out.writeBoolean(snapshot.collectionDiagnostic() != null);
                if (snapshot.collectionDiagnostic() != null) writeString(out, snapshot.collectionDiagnostic());
            }
            if (Files.size(temporary) > 16L * 1024 * 1024) throw new IOException("Index too large");
            try { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.AtomicMoveNotSupportedException error) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
            return true;
        } catch (IOException | RuntimeException ignored) { /* Best-effort local cache. */ }
        finally { if (temporary != null) try { Files.deleteIfExists(temporary); } catch (IOException ignored) { } }
        return false;
    }

    private static List<String> readOrder(Path base, String thread) {
        Path file = base.resolve(prefix(thread) + "order.turn-order");
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > 16L * 1024 * 1024) return List.of();
            try (DataInputStream in = new DataInputStream(Files.newInputStream(file))) {
                if (in.readInt() != ORDER_MAGIC || !thread.equals(readString(in))) return List.of();
                int count = readCount(in);
                ArrayList<String> result = new ArrayList<>();
                for (int index = 0; index < count; index++) result.add(readString(in));
                return in.read() == -1 ? List.copyOf(result) : List.of();
            }
        } catch (IOException | RuntimeException ignored) { return List.of(); }
    }

    private static void writeOrder(Path base, String thread, List<String> order, boolean authoritative) {
        Path temporary = null;
        try {
            Files.createDirectories(base);
            java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>();
            if (!authoritative) {
                merged.addAll(readOrder(base, thread));
                if (merged.isEmpty()) for (SavedTurn turn : savedTurns(base, thread, null)) merged.add(turn.turn());
            }
            merged.addAll(order);
            if (merged.size() > 100_000) return;
            Path target = base.resolve(prefix(thread) + "order.turn-order");
            temporary = Files.createTempFile(base, ".turn-order-", ".tmp");
            try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(temporary))) {
                out.writeInt(ORDER_MAGIC); writeString(out, thread); out.writeInt(merged.size());
                for (String turn : merged) writeString(out, turn);
            }
            if (Files.size(temporary) > 16L * 1024 * 1024) throw new IOException("Order index too large");
            try { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.AtomicMoveNotSupportedException error) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException | RuntimeException ignored) { /* Best-effort order cache; server order remains authoritative. */ }
        finally { if (temporary != null) try { Files.deleteIfExists(temporary); } catch (IOException ignored) { } }
    }

    private static int readCount(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > 100_000) throw new IOException("Invalid index count");
        return count;
    }
    private static List<FileChangeRecord.File> readFiles(DataInputStream in) throws IOException {
        int count = readCount(in);
        ArrayList<FileChangeRecord.File> files = new ArrayList<>();
        for (int index = 0; index < count; index++) files.add(new FileChangeRecord.File(readString(in), readString(in)));
        return List.copyOf(files);
    }
    private static void writeFiles(DataOutputStream out, List<FileChangeRecord.File> files) throws IOException {
        if (files.size() > 100_000) throw new IOException("Too many files");
        out.writeInt(files.size());
        for (FileChangeRecord.File file : files) { writeString(out, file.path()); writeString(out, file.kind()); }
    }
    private static void writeString(DataOutputStream out, String text) throws IOException {
        byte[] bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 1_048_576) throw new IOException("Index string too large");
        out.writeInt(bytes.length); out.write(bytes);
    }
    private static String readString(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > 1_048_576) throw new IOException("Invalid index string length");
        byte[] bytes = in.readNBytes(length);
        if (bytes.length != length) throw new IOException("Truncated index");
        return new String(bytes, StandardCharsets.UTF_8);
    }
    private static Path resolve(String path, Path cwd) {
        Path value = Path.of(path);
        return (value.isAbsolute() ? value : cwd == null ? value.toAbsolutePath() : cwd.resolve(value)).toAbsolutePath().normalize();
    }
}
