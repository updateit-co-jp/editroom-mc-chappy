package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.MiniJson;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

/** Actual coordinator, tracker, file collector, snapshots and durable reviews. */
public final class ShellChangeTrackingTestMain {
    private static final Charset MS932 = Charset.forName("MS932");
    private static final Function<Path, Charset> CHARSET = path ->
            path.toString().endsWith(".java") ? MS932 : StandardCharsets.UTF_8;
    private static int passed;
    private static int failed;

    private ShellChangeTrackingTestMain() { }

    public static void main(String[] args) throws Exception {
        Path evidence = args.length == 0 ? null : Path.of(args[0]);
        Path root = Files.createTempDirectory("codex-shell-tracking-");
        try {
            run("six shell-only files, external project, encodings, immutable restart", () -> sixFiles(root.resolve("six")));
            run("mixed patch and shell final contents", () -> mixed(root.resolve("mixed"), false));
            run("shell reverts a reported patch", () -> mixed(root.resolve("revert"), true));
            run("interrupted shell-only request", () -> stopped(root.resolve("interrupted"), false));
            run("EOF after shell-only writes", () -> stopped(root.resolve("eof"), true));
            run("preparation blocks immediate worker start", () -> prepareGate(root.resolve("prepare"), false));
            run("stop during preparation never starts commands", () -> prepareGate(root.resolve("cancel-prepare"), true));
            run("final collection retains parallel slot", () -> finishGate(root.resolve("finish")));
            run("disjoint concurrent project scopes", () -> disjoint(root.resolve("disjoint")));
            run("overlapping scopes carry attribution note", () -> overlap(root.resolve("overlap")));
            if (evidence != null) {
                run("replay actual Codex shell-only notifications", () -> replay(root.resolve("replay"), evidence));
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("SHELL CHANGE TRACKING: " + passed + " PASS / " + failed + " FAIL");
        if (failed != 0) throw new AssertionError(failed + " shell change tracking regressions failed");
    }

    private static void sixFiles(Path base) throws Exception {
        Path workspace = Files.createDirectories(base.resolve("workspace"));
        Path local = Files.createDirectories(workspace.resolve("local-project/src"));
        Path external = Files.createDirectories(base.resolve("external-project/src"));
        require(!external.startsWith(workspace), "fixture must include a physically external project");
        List<Path> paths = List.of(local.resolve("Host.java"), local.resolve("Facade.java"),
                external.resolve("Dialog.java"), external.resolve("Messages.java"),
                external.resolve("messages.properties"), external.resolve("messages_ja.properties"));
        Map<Path, String> before = new LinkedHashMap<>(), after = new LinkedHashMap<>();
        Map<Path, FileTime> stamps = new LinkedHashMap<>();
        for (Path path : paths) {
            String newline = path.toString().endsWith(".java") ? "\r\n" : "\n";
            before.put(path, "// 既存の未コミット変更" + newline + "value=変更前" + newline);
            after.put(path, "// 既存の未コミット変更" + newline + "value=変更後" + newline);
            write(path, before.get(path));
            stamps.put(path, Files.getLastModifiedTime(path));
        }
        Path dirtyOnly = local.resolve("DirtyOnly.java");
        write(dirtyOnly, "already dirty, never modified by this request\r\n");
        byte[] untouched = Files.readAllBytes(dirtyOnly);
        Worker first = new Worker("six-files", "turn-A");
        Worker second = new Worker("six-files", "turn-B");
        first.action = worker -> {
            worker.commandStarted();
            for (Path path : paths) {
                long size = Files.size(path);
                write(path, after.get(path));
                require(Files.size(path) == size, "same-length mutation required");
                Files.setLastModifiedTime(path, stamps.get(path));
            }
            worker.commandCompleted();
            worker.finish("completed");
        };
        List<Path> roots = List.of(local.getParent(), external.getParent());
        try (Subject subject = new Subject(base, null, first, second)) {
            CodexTurnCoordinator.Run a = subject.start(first, workspace, roots, null, 3);
            subject.finished(a);
            List<FileChangeRecord.File> files = subject.changes.filesForTurn(first.id, first.turn).files();
            System.out.println("  actual: files=" + files.size() + ", cumulative="
                    + subject.changes.reviewsForThread(first.id).size() + ", fileChange events="
                    + first.fileChangeEvents + ", turnDiff events=" + first.diffEvents);
            require(files.size() == 6, "six actual shell writes must be indexed: " + files);
            require(subject.changes.reviewsForThread(first.id).size() == 6, "cumulative table must show six paths");
            require(files.stream().allMatch(file -> "update".equals(file.kind())), "all six changes are modifications");
            require(files.stream().noneMatch(file -> file.path().equals(dirtyOnly.toString())), "pre-existing unchanged dirt must not be added");
            require(java.util.Arrays.equals(untouched, Files.readAllBytes(dirtyOnly)), "dirty-only file bytes changed unexpectedly");
            for (Path path : paths) exact(subject.changes, first.id, first.turn, workspace, path, before.get(path), after.get(path));
            require(first.fileChangeEvents == 0 && first.diffEvents == 0, "fixture must be shell-only");
            Path chosen = paths.get(0);
            String third = after.get(chosen).replace("変更後", "再変更");
            second.action = worker -> {
                worker.commandStarted(); write(chosen, third); worker.commandCompleted(); worker.finish("completed");
            };
            CodexTurnCoordinator.Run b = subject.start(second, workspace, roots, first.id, 3);
            subject.finished(b);
            exact(subject.changes, first.id, first.turn, workspace, chosen, before.get(chosen), after.get(chosen));
            exact(subject.changes, second.id, second.turn, workspace, chosen, after.get(chosen), third);
            require(subject.changes.filesForTurn(second.id, second.turn).files().size() == 1, "second request changed one file");
            require(subject.changes.reviewsForThread(first.id).size() == 6, "repeated path must not create a duplicate row");
            FileChangeSupport restored = subject.restore(first.id, workspace);
            for (Path path : paths) exact(restored, first.id, first.turn, workspace, path, before.get(path), after.get(path));
            exact(restored, second.id, second.turn, workspace, chosen, after.get(chosen), third);
            System.out.println("  exact comparisons: MS932/CRLF=4, UTF8/LF=2, second turn=1, restored first turn="
                    + restored.filesForTurn(first.id, first.turn).files().size());
        }
    }

    private static void mixed(Path base, boolean revert) throws Exception {
        Path project = Files.createDirectories(base.resolve("project"));
        Path path = project.resolve("sample.txt");
        String before = "context\nbefore\n", middle = "context\npatch\n";
        String after = revert ? before : "context\nshell final\n";
        Files.writeString(path, before);
        String diff = "--- a/sample.txt\n+++ b/sample.txt\n@@ -1,2 +1,2 @@\n context\n-before\n+patch\n";
        Map<String, Object> item = Map.of("id", "patch-only", "type", "fileChange", "status", "completed",
                "changes", List.of(Map.of("path", "sample.txt", "kind", Map.of("type", "update"), "diff", diff)));
        Worker worker = new Worker("mixed-" + revert, "turn-mixed");
        worker.action = current -> {
            Files.writeString(path, middle);
            current.emit("item/completed", Map.of("item", item));
            current.emit("turn/diff/updated", Map.of("diff", diff));
            current.commandStarted(); Files.writeString(path, after); current.commandCompleted(); current.finish("completed");
        };
        try (Subject subject = new Subject(base, null, worker)) {
            subject.finished(subject.start(worker, project, List.of(project), null, 3));
            HistoricalFileReview review = read(subject.changes, worker.id, worker.turn, project, path);
            System.out.println("  actual mixed: rows=" + subject.changes.filesForTurn(worker.id, worker.turn).files().size()
                    + ", available=" + (review != null && review.available()) + ", full="
                    + (review != null && review.fullContent()) + ", after=" + (review == null ? null : escaped(review.after())));
            exact(subject.changes, worker.id, worker.turn, project, path, before, after);
            List<Map<String, Object>> history = List.of(Map.of("id", worker.turn, "status", "completed", "items", List.of(item)));
            subject.changes.acceptHistoryTurns(worker.id, project, history);
            FileChangeSupport.HistoryBuilder builder = new FileChangeSupport.HistoryBuilder(project);
            builder.appendPage(history);
            subject.changes.mergeHistory(worker.id, builder.finish());
            subject.changes.completeHistoryLoad(worker.id, builder);
            subject.changes.acceptFinalTurnDiff(Map.of("threadId", worker.id, "turnId", worker.turn, "diff", diff));
            exact(subject.changes, worker.id, worker.turn, project, path, before, after);
            FileChangeSupport restored = subject.restore(worker.id, project);
            restored.acceptHistoryTurns(worker.id, project, history);
            exact(restored, worker.id, worker.turn, project, path, before, after);
        }
    }

    private static void stopped(Path base, boolean eof) throws Exception {
        Path project = Files.createDirectories(base.resolve("project"));
        Path path = project.resolve("sample.txt");
        Files.writeString(path, "before\n");
        Worker worker = new Worker("stopped-" + eof, "stopped-turn");
        try (Subject subject = new Subject(base, null, worker)) {
            CodexTurnCoordinator.Run run = subject.start(worker, project, List.of(project), null, 3);
            await(() -> worker.startCalls.get() == 1, "worker started");
            worker.commandStarted(); Files.writeString(path, "saved before stop\n"); worker.commandCompleted();
            if (eof) worker.listener.onError("fixture EOF", new IOException("fixture EOF"));
            else subject.coordinator.stop(run);
            subject.finished(run);
            int rows = subject.changes.filesForTurn(worker.id, worker.turn).files().size();
            System.out.println("  actual terminal: state=" + run.state() + ", rows=" + rows + ", closed=" + worker.closed);
            require(rows == 1 && worker.closed, "writes before terminal process exit must remain recorded");
            exact(subject.changes, worker.id, worker.turn, project, path, "before\n", "saved before stop\n");
            exact(subject.restore(worker.id, project), worker.id, worker.turn, project, path, "before\n", "saved before stop\n");
        }
    }

    private static void prepareGate(Path base, boolean stop) throws Exception {
        Path project = Files.createDirectories(base.resolve("project"));
        Path path = project.resolve("sample.txt");
        Files.writeString(path, "before\n");
        CompletableFuture<Void> release = new CompletableFuture<>();
        CountDownLatch entered = new CountDownLatch(1);
        EmptyObserver barrier = new EmptyObserver() {
            // Deliberately no @Override so the same harness compiles against a baseline.
            public CompletableFuture<Void> prepareTurn(CodexTurnCoordinator.Run run) {
                entered.countDown(); return release;
            }
        };
        Worker worker = new Worker("prepare-" + stop, "prepare-turn");
        worker.action = current -> {
            Files.writeString(path, "after\n"); current.finish("completed");
        };
        try (Subject subject = new Subject(base, barrier, worker)) {
            CodexTurnCoordinator.Run run = subject.start(worker, project, List.of(project), null, 3);
            boolean gateReached = entered.await(1, TimeUnit.SECONDS);
            System.out.println("  actual preparation: reached=" + gateReached + ", start calls=" + worker.startCalls.get());
            require(gateReached && worker.startCalls.get() == 0, "preparation must be awaited before worker.startTurn");
            require("before\n".equals(Files.readString(path)), "worker wrote before the baseline gate opened");
            if (stop) {
                subject.coordinator.stop(run);
                subject.finished(run);
                require(!collectionPending(subject.changes, worker.id) && captureCount(subject.tracker) == 0,
                        "cancellation before tracker preparation must settle without creating a capture");
            }
            release.complete(null);
            subject.finished(run);
            require(worker.startCalls.get() == (stop ? 0 : 1), "stop must prevent a delayed start from resurrecting work");
            require(Files.readString(path).equals(stop ? "before\n" : "after\n"), "unexpected disk contents after preparation");
            boolean collecting = collectionPending(subject.changes, worker.id);
            int captures = captureCount(subject.tracker);
            System.out.println("  actual preparation settled: stopped=" + stop + ", start calls="
                    + worker.startCalls.get() + ", collection pending=" + collecting + ", retained captures=" + captures);
            require(!collecting && captures == 0,
                    "releasing an earlier preparation observer must not leave a capture after the request finished");
            if (!stop) exact(subject.changes, worker.id, worker.turn, project, path, "before\n", "after\n");
        } finally { release.complete(null); }
    }

    private static void finishGate(Path base) throws Exception {
        Path project = Files.createDirectories(base.resolve("project"));
        Path path = project.resolve("sample.txt");
        Files.writeString(path, "before\n");
        CompletableFuture<Void> release = new CompletableFuture<>();
        CountDownLatch entered = new CountDownLatch(1);
        EmptyObserver barrier = new EmptyObserver() {
            public CompletableFuture<Void> prepareRunFinished(CodexTurnCoordinator.Run run, Throwable failure) {
                entered.countDown(); return release;
            }
        };
        Worker worker = new Worker("finish-gate", "finish-turn");
        worker.action = current -> {
            current.commandStarted(); Files.writeString(path, "after\n"); current.commandCompleted(); current.finish("completed");
        };
        try (Subject subject = new Subject(base, barrier, worker)) {
            CodexTurnCoordinator.Run run = subject.start(worker, project, List.of(project), null, 1);
            boolean gateReached = entered.await(2, TimeUnit.SECONDS);
            int retainedSlots = subject.coordinator.runningCount();
            boolean rejected = false;
            try { subject.coordinator.submit(submission(project, List.of(project), null), 1); }
            catch (IllegalStateException expected) { rejected = true; }
            System.out.println("  actual finish: gate=" + gateReached + ", busy=" + run.busy() + ", slot="
                    + retainedSlots + ", published=" + subject.finishedCalls.get() + ", next rejected=" + rejected);
            require(gateReached && run.busy() && worker.closed, "the worker must close while final collection keeps the run busy");
            require(subject.finishedCalls.get() == 0 && rejected, "completion and slot release must wait for collection");
            require(run.state() == CodexTurnCoordinator.State.COMPLETED && !run.stopped(),
                    "completed protocol turn must keep its terminal state during collection");
            String terminalDiagnostic = run.diagnostic();
            require("COMPLETED".equals(terminalDiagnostic), "completed turn must have a terminal diagnostic");
            worker.listener.onStatus("Codex is working");
            System.out.println("  actual late worker status during final collection: state=" + run.state()
                    + ", diagnostic=" + run.diagnostic());
            require(terminalDiagnostic.equals(run.diagnostic()) && run.state() == CodexTurnCoordinator.State.COMPLETED,
                    "a queued working status must not replace the terminal diagnostic during final collection");
            subject.coordinator.stop(run);
            System.out.println("  actual stop during final collection: state=" + run.state()
                    + ", stop requested=" + run.stopped() + ", interrupt calls=" + worker.interruptCalls.get());
            require(run.state() == CodexTurnCoordinator.State.COMPLETED && !run.stopped()
                            && worker.interruptCalls.get() == 0,
                    "Stop during final collection must preserve terminal state and must not interrupt a closed worker");
            release.complete(null);
            subject.finished(run);
            require(subject.coordinator.runningCount() == 0 && subject.finishedCalls.get() == 1, "final collection did not release exactly once");
            require(run.state() == CodexTurnCoordinator.State.COMPLETED,
                    "completed result was overwritten while collecting its final files");
            require(terminalDiagnostic.equals(run.diagnostic()), "final publication must retain the terminal diagnostic");
            exact(subject.changes, worker.id, worker.turn, project, path, "before\n", "after\n");
        } finally { release.complete(null); }
    }

    private static void disjoint(Path base) throws Exception {
        Path workspace = Files.createDirectories(base.resolve("workspace"));
        Path a = Files.createDirectories(base.resolve("project-A"));
        Path b = Files.createDirectories(base.resolve("project-B"));
        Path pa = a.resolve("sample.txt"), pb = b.resolve("sample.txt");
        Files.writeString(pa, "A before\n"); Files.writeString(pb, "B before\n");
        Worker wa = new Worker("thread-A", "turn-A"), wb = new Worker("thread-B", "turn-B");
        try (Subject subject = new Subject(base, null, wa, wb)) {
            CodexTurnCoordinator.Run ra = subject.start(wa, workspace, List.of(a), null, 3);
            CodexTurnCoordinator.Run rb = subject.start(wb, workspace, List.of(b), null, 3);
            await(() -> wa.startCalls.get() == 1 && wb.startCalls.get() == 1, "both workers started");
            wa.commandStarted(); wb.commandStarted();
            Files.writeString(pa, "A after\n"); Files.writeString(pb, "B after\n");
            wa.commandCompleted(); wa.finish("completed"); wb.commandCompleted(); wb.finish("completed");
            subject.finished(ra); subject.finished(rb);
            require(subject.changes.filesForTurn(wa.id, wa.turn).files().size() == 1, "thread A lost its file");
            require(subject.changes.filesForTurn(wb.id, wb.turn).files().size() == 1, "thread B lost its file");
            exact(subject.changes, wa.id, wa.turn, workspace, pa, "A before\n", "A after\n");
            exact(subject.changes, wb.id, wb.turn, workspace, pb, "B before\n", "B after\n");
            require(subject.changes.filesForTurn(wa.id, wa.turn).files().stream().noneMatch(f -> f.path().equals(pb.toString())), "thread A acquired thread B's path");
            require(!note(subject.changes, wa.id).toLowerCase().contains("overlap"), "disjoint scope was marked overlapping");
            System.out.println("  actual parallel: A=" + subject.changes.filesForTurn(wa.id, wa.turn).files()
                    + ", B=" + subject.changes.filesForTurn(wb.id, wb.turn).files());
        }
    }

    private static void overlap(Path base) throws Exception {
        Path project = Files.createDirectories(base.resolve("project"));
        Path path = project.resolve("sample.txt");
        Files.writeString(path, "before\n");
        Worker wa = new Worker("overlap-A", "turn-A"), wb = new Worker("overlap-B", "turn-B");
        try (Subject subject = new Subject(base, null, wa, wb)) {
            CodexTurnCoordinator.Run ra = subject.start(wa, project, List.of(project), null, 3);
            CodexTurnCoordinator.Run rb = subject.start(wb, project, List.of(project), null, 3);
            await(() -> wa.startCalls.get() == 1 && wb.startCalls.get() == 1, "both overlapping workers started");
            wa.commandStarted(); wb.commandStarted(); Files.writeString(path, "observed shared write\n");
            wa.commandCompleted(); wa.finish("completed"); wb.commandCompleted(); wb.finish("completed");
            subject.finished(ra); subject.finished(rb);
            exact(subject.changes, wa.id, wa.turn, project, path, "before\n", "observed shared write\n");
            exact(subject.changes, wb.id, wb.turn, project, path, "before\n", "observed shared write\n");
            String aNote = note(subject.changes, wa.id), bNote = note(subject.changes, wb.id);
            System.out.println("  actual overlap notes: A=" + aNote + "; B=" + bNote);
            require(aNote.toLowerCase().contains("overlap") && bNote.toLowerCase().contains("overlap"), "both overlapping requests need an attribution note");
        }
    }

    private static void replay(Path base, Path evidence) throws Exception {
        Map<String, Object> result = MiniJson.parseObject(Files.readString(evidence.resolve("producer-results.json")));
        Map<String, Object> shell = JsonValues.object(JsonValues.array(result.get("results")).get(0));
        String originalCwd = JsonValues.string(shell.get("cwd"));
        Path project = Files.createDirectories(base.resolve("project"));
        Path path = Files.createDirectories(project.resolve("src")).resolve("sample.txt");
        byte[] before = Files.readAllBytes(evidence.resolve("shell/before.bin"));
        byte[] after = Files.readAllBytes(evidence.resolve("shell/after.bin"));
        Files.write(path, before);
        List<Map<String, Object>> frames = new ArrayList<>();
        String thread = null, turn = null;
        for (String line : Files.readAllLines(evidence.resolve("app-server-notifications.jsonl"))) {
            Map<String, Object> frame = MiniJson.parseObject(line);
            if (thread == null && "turn/started".equals(frame.get("method"))) {
                Map<String, Object> params = JsonValues.object(frame.get("params"));
                thread = JsonValues.string(params.get("threadId"));
                turn = JsonValues.nestedString(params, "turn", "id");
            }
            frames.add(frame);
        }
        require(thread != null && turn != null, "actual producer trace must contain a shell turn");
        Worker worker = new Worker(thread, turn);
        worker.emitStart = false;
        try (Subject subject = new Subject(base, null, worker)) {
            CodexTurnCoordinator.Run run = subject.start(worker, project, List.of(project), null, 3);
            await(() -> worker.startCalls.get() == 1, "replay worker started after capture");
            int actualCommands = 0, replayed = 0;
            for (Map<String, Object> frame : frames) {
                if (!(frame.get("method") instanceof String method)) continue;
                Map<String, Object> params = JsonValues.object(frame.get("params"));
                if (!worker.id.equals(JsonValues.string(params.get("threadId")))) continue;
                String rewritten = MiniJson.stringify(params).replace(originalCwd, project.toString());
                Map<String, Object> owned = MiniJson.parseObject(rewritten);
                if ("item/completed".equals(method) && "commandExecution".equals(JsonValues.nestedString(owned, "item", "type"))) {
                    Files.write(path, after); actualCommands++;
                }
                worker.listener.onNotification(method, owned); replayed++;
            }
            subject.finished(run);
            int rows = subject.changes.filesForTurn(worker.id, worker.turn).files().size();
            System.out.println("  actual trace replay: notifications=" + replayed + ", command completions=" + actualCommands + ", rows=" + rows);
            require(actualCommands == 1 && rows == 1, "genuine producer notifications plus actual disk writes must populate the index");
            exact(subject.changes, worker.id, worker.turn, project, path,
                    new String(before, StandardCharsets.UTF_8), new String(after, StandardCharsets.UTF_8));
        }
    }

    private static CodexTurnCoordinator.Submission submission(Path workspace, List<Path> roots, String previous) {
        List<ProjectScope.ProjectRoot> projects = new ArrayList<>();
        for (int index = 0; index < roots.size(); index++) projects.add(new ProjectScope.ProjectRoot("project-" + index, roots.get(index)));
        ProjectScope scope = new ProjectScope(workspace, projects, true);
        return new CodexTurnCoordinator.Submission(previous, "Fixture", "Fixture", "Fixture", workspace,
                scope, "fixture", "high", "agent", null, "fixture", List.of(), List.of());
    }

    private static HistoricalFileReview read(FileChangeSupport changes, String thread, String turn, Path cwd, Path path) {
        return changes.turnReview(new HistoricalChangeReference(thread, turn, TurnFileChanges.SUMMARY_ID,
                path.toString(), "update", path, cwd));
    }

    private static void exact(FileChangeSupport changes, String thread, String turn, Path cwd, Path path,
            String before, String after) {
        HistoricalFileReview review = read(changes, thread, turn, cwd, path);
        require(review != null && review.available() && review.fullContent(), "full saved comparison unavailable: " + path + " / " + review);
        require(before.equals(review.before()) && after.equals(review.after()), "wrong immutable endpoints: " + path
                + " expected=" + escaped(before) + " -> " + escaped(after) + " actual=" + escaped(review.before()) + " -> " + escaped(review.after()));
    }

    private static String note(FileChangeSupport changes, String thread) throws Exception {
        try {
            var method = FileChangeSupport.class.getDeclaredMethod("collectionStatus", String.class);
            method.setAccessible(true);
            Object result = method.invoke(changes, thread);
            return result == null ? "" : result.toString();
        } catch (NoSuchMethodException legacy) { return ""; }
    }

    private static boolean collectionPending(FileChangeSupport changes, String thread) throws Exception {
        try {
            var method = FileChangeSupport.class.getDeclaredMethod("collectionPending", String.class);
            method.setAccessible(true);
            return Boolean.TRUE.equals(method.invoke(changes, thread));
        } catch (NoSuchMethodException legacy) { return false; }
    }

    private static int captureCount(CodexTurnCoordinator.Observer tracker) throws Exception {
        try {
            var field = tracker.getClass().getDeclaredField("captures");
            field.setAccessible(true);
            return ((Map<?, ?>) field.get(tracker)).size();
        } catch (NoSuchFieldException legacy) { return 0; }
    }

    private static void awaitFinalCollection(CodexTurnCoordinator coordinator) throws Exception {
        try {
            var method = CodexTurnCoordinator.class.getDeclaredMethod("pendingCompletions");
            method.setAccessible(true);
            ((CompletableFuture<?>) method.invoke(coordinator)).get(8, TimeUnit.SECONDS);
        } catch (NoSuchMethodException legacy) { }
    }

    private static void write(Path path, String text) throws IOException { Files.write(path, text.getBytes(CHARSET.apply(path))); }
    private static String escaped(String text) { return text.replace("\r", "\\r").replace("\n", "\\n"); }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    private static void await(BooleanSupplier condition, String description) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        require(condition.getAsBoolean(), "Timed out: " + description);
    }
    private static void run(String name, Test test) {
        try { test.run(); passed++; System.out.println("PASS " + name); }
        catch (Exception | AssertionError failure) {
            failed++; System.out.println("FAIL " + name + ": " + failure); failure.printStackTrace(System.out);
        }
    }
    @FunctionalInterface private interface Test { void run() throws Exception; }
    @FunctionalInterface private interface Work { void run(Worker worker) throws Exception; }

    private static class EmptyObserver implements CodexTurnCoordinator.Observer {
        @Override public void onRunReady(CodexTurnCoordinator.Run run, ThreadSession session) { }
        @Override public void onRunNotification(CodexTurnCoordinator.Run run, String method, Map<String, Object> params) { }
        @Override public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) { }
        @Override public void onRunStatus(CodexTurnCoordinator.Run run, String status) { }
        @Override public CompletableFuture<Object> onRunServerRequest(CodexTurnCoordinator.Run run, ServerRequest request) { return null; }
    }

    private static final class Subject implements AutoCloseable {
        final FileChangeSupport changes = new FileChangeSupport();
        final CodexTurnCoordinator coordinator;
        final CodexTurnCoordinator.Observer tracker;
        final AtomicInteger finishedCalls = new AtomicInteger();
        final Path history;
        final List<CodexTurnCoordinator.Run> runs = new ArrayList<>();
        Subject(Path base, EmptyObserver first, Worker... workers) throws Exception {
            history = base.resolve("review-history");
            changes.setHistoryDirectory(history);
            AtomicInteger index = new AtomicInteger();
            coordinator = new CodexTurnCoordinator(scope -> {
                int selected = index.getAndIncrement();
                return selected < workers.length ? workers[selected] : new Worker("extra-" + selected, "extra-turn");
            });
            if (first != null) coordinator.addObserver(first);
            Class<?> type = Class.forName("jp.updateit.editroom.mcchappy.ui.CodexFileChangeTracker");
            CodexTurnCoordinator.Observer createdTracker;
            try {
                Constructor<?> constructor = type.getDeclaredConstructor(FileChangeSupport.class, Function.class);
                createdTracker = (CodexTurnCoordinator.Observer) constructor.newInstance(changes, CHARSET);
            } catch (NoSuchMethodException legacy) {
                createdTracker = (CodexTurnCoordinator.Observer) type.getDeclaredConstructor(FileChangeSupport.class).newInstance(changes);
            }
            tracker = createdTracker;
            coordinator.addObserver(tracker);
            coordinator.addObserver(new EmptyObserver() {
                @Override public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) { finishedCalls.incrementAndGet(); }
            });
        }
        CodexTurnCoordinator.Run start(Worker worker, Path cwd, List<Path> roots, String previous, int limit) {
            CodexTurnCoordinator.Run run = coordinator.submit(submission(cwd, roots, previous), limit);
            runs.add(run); coordinator.start(run); return run;
        }
        void finished(CodexTurnCoordinator.Run run) throws Exception {
            await(() -> !run.busy(), "request completion including local collection");
            awaitFinalCollection(coordinator);
            changes.pendingHistoryWrites().get(8, TimeUnit.SECONDS);
        }
        FileChangeSupport restore(String thread, Path cwd) throws Exception {
            changes.pendingHistoryWrites().get(8, TimeUnit.SECONDS);
            FileChangeSupport restored = new FileChangeSupport();
            restored.setHistoryDirectory(history); restored.restoreTurnHistory(thread, cwd); return restored;
        }
        @Override public void close() { coordinator.close(); }
    }

    private static final class Worker implements CodexTurnCoordinator.Worker {
        final String id;
        final String turn;
        final AtomicInteger startCalls = new AtomicInteger();
        final AtomicInteger interruptCalls = new AtomicInteger();
        CodexUiService.Listener listener;
        volatile boolean closed;
        boolean emitStart = true;
        volatile Work action;
        int fileChangeEvents;
        int diffEvents;
        Worker(String id, String turn) { this.id = id; this.turn = turn; }
        @Override public void addListener(CodexUiService.Listener value) { listener = value; }
        @Override public CompletableFuture<Void> connect() { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<ThreadSession> startThreadSession(Path cwd, String model,
                List<Map<String, Object>> tools, ProjectScope scope, String tier) {
            return CompletableFuture.completedFuture(new ThreadSession(ThreadSnapshot.fromMap(Map.of("id", id, "cwd", cwd.toString(), "turns", List.of())),
                    "fixture", "fixture", "high"));
        }
        @Override public CompletableFuture<ThreadSession> resumeThreadSession(String thread, String model, ProjectScope scope) {
            return startThreadSession(scope.workspaceRoot(), model, List.of(), scope, null);
        }
        @Override public CompletableFuture<Map<String, Object>> startTurn(String thread, String text, Path cwd,
                String model, String effort, String mode, ProjectScope scope, String tier) {
            startCalls.incrementAndGet();
            if (emitStart) emit("turn/started", Map.of("turn", Map.of("id", turn, "status", "inProgress", "items", List.of())));
            try {
                if (action != null) action.run(this);
                return CompletableFuture.completedFuture(Map.of("turn", Map.of("id", turn)));
            } catch (Exception error) { return CompletableFuture.failedFuture(error); }
        }
        @Override public CompletableFuture<Map<String, Object>> interrupt(String thread, String turnId) {
            interruptCalls.incrementAndGet();
            finish("interrupted"); return CompletableFuture.completedFuture(Map.of());
        }
        @Override public CompletableFuture<ThreadSnapshot> readThread(String thread) {
            return CompletableFuture.completedFuture(ThreadSnapshot.fromMap(Map.of("id", id, "turns", List.of())));
        }
        void emit(String method, Map<String, Object> params) {
            if ("fileChange".equals(JsonValues.nestedString(params, "item", "type"))) fileChangeEvents++;
            if ("turn/diff/updated".equals(method)) diffEvents++;
            Map<String, Object> owned = new LinkedHashMap<>(params);
            owned.put("threadId", id); owned.put("turnId", turn); listener.onNotification(method, owned);
        }
        void commandStarted() { emit("item/started", Map.of("item", Map.of("id", "shell", "type", "commandExecution", "status", "inProgress", "command", "fixture shell writer"))); }
        void commandCompleted() { emit("item/completed", Map.of("item", Map.of("id", "shell", "type", "commandExecution", "status", "completed", "exitCode", 0))); }
        void finish(String status) { emit("turn/completed", Map.of("turn", Map.of("id", turn, "status", status, "items", List.of()))); }
        @Override public void close() { closed = true; }
    }
}
