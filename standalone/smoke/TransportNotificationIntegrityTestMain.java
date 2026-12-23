package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.JsonRpcListener;
import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;

/**
 * Calls the actual CodexUiService RPC listener, NotificationDispatcher and saved
 * review implementations. Reflection supplies the transport identity and pauses
 * the real dispatcher; no fake worker or copied service methods are involved.
 * SWT/Workbench rendering and process launch are covered by separate suites.
 */
public final class TransportNotificationIntegrityTestMain {
    private TransportNotificationIntegrityTestMain() { }

    @FunctionalInterface
    private interface Check { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        Map<String, Check> checks = new LinkedHashMap<>();
        checks.put("eof", () -> transportClose(false));
        checks.put("error-eof", () -> transportClose(true));
        checks.put("full-eof", () -> saturated(false));
        checks.put("overflow", () -> saturated(true));
        checks.put("reconnect", TransportNotificationIntegrityTestMain::reconnectIsolation);
        checks.put("closed-dispatcher", TransportNotificationIntegrityTestMain::closedDispatcher);
        checks.put("exact-content", TransportNotificationIntegrityTestMain::exactContent);
        checks.put("large-content", TransportNotificationIntegrityTestMain::largeContent);
        checks.put("identity-budget", TransportNotificationIntegrityTestMain::identityBudget);
        checks.put("aggregate-metadata", TransportNotificationIntegrityTestMain::aggregateMetadata);
        checks.put("aggregate-history", TransportNotificationIntegrityTestMain::aggregateHistory);
        List<String> requested = args.length == 0 ? List.copyOf(checks.keySet()) : List.of(args);
        int failures = 0;
        for (String name : requested) {
            Check check = checks.get(name);
            if (check == null) throw new IllegalArgumentException("Unknown check: " + name);
            try {
                check.run();
                System.out.println("PASS " + name);
            } catch (Exception | AssertionError failure) {
                failures++;
                System.out.println("FAIL " + name + ": " + failure);
                failure.printStackTrace(System.out);
            }
        }
        System.out.println("TRANSPORT NOTIFICATION INTEGRITY: " + (requested.size() - failures)
                + "/" + requested.size() + " checks passed");
        if (failures != 0) throw new AssertionError(failures + " notification integrity checks failed");
    }

    private static void transportClose(boolean failure) throws Exception {
        try (Service service = new Service(); Barrier barrier = service.pause()) {
            service.rpc.onNotification("turn/started", turn("inProgress"));
            service.rpc.onNotification("turn/diff/updated", aggregate(diff("sample.txt", "old", "new")));
            service.rpc.onNotification("turn/completed", turn("completed"));
            require(service.dispatcher.queuedNotifications() == 4, "Three notifications were not admitted");
            service.rpc.onClosed(failure ? 7 : 0, failure ? new IOException("fixture transport failure") : null);
            service.rpc.onClosed(7, new IOException("duplicate exit must not be delivered"));
            service.rpc.onNotification("item/started", Map.of("itemId", "after-eof"));
            barrier.release();
            service.idle();
            List<String> expected = new ArrayList<>(List.of("N:turn/started", "N:turn/diff/updated", "N:turn/completed"));
            expected.add(failure ? "E:App Server connection closed" : "S:Disconnected (exit 0)");
            System.out.println("  admitted=3; delivered=" + service.events);
            require(service.events.equals(expected), "EOF must deliver every accepted notification before its one terminal: " + service.events);
        }
    }

    private static void saturated(boolean overflow) throws Exception {
        try (Service service = new Service(); Barrier barrier = service.pause()) {
            for (int i = 0; i < 64; i++) service.rpc.onNotification("item/completed", Map.of("itemId", "accepted-" + i));
            require(service.dispatcher.queuedNotifications() == 65, "The complete 64-event queue must be admitted");
            if (overflow) {
                service.rpc.onNotification("turn/completed", Map.of("itemId", "rejected"));
                service.rpc.onNotification("turn/started", Map.of("itemId", "after-overflow"));
            } else service.rpc.onClosed(0, null);
            require(service.dispatcher.queuedNotifications() <= 66, "Terminal reservation must remain bounded");
            barrier.release();
            service.idle();
            require(service.notifications.size() == 64, "Accepted structural notifications lost at saturation: " + service.notifications.size());
            for (int i = 0; i < 64; i++) require(("accepted-" + i).equals(service.notifications.get(i).get("itemId")), "Saturated queue order changed");
            String terminal = overflow ? "E:Codex notification queue overflow" : "S:Disconnected (exit 0)";
            require(service.events.size() == 65 && terminal.equals(service.events.getLast()),
                    "Saturation must drain 64 admitted events before one terminal: " + service.events);
            System.out.println("  accepted structural events=64; delivered=64; terminal=" + terminal);
        }
    }

    private static void reconnectIsolation() throws Exception {
        for (boolean closeNew : List.of(false, true)) {
            try (Service service = new Service(); Barrier barrier = service.pause()) {
                JsonRpcListener old = service.rpc;
                old.onNotification("item/started", Map.of("itemId", "old"));
                old.onClosed(1, null);
                service.value.disconnect();
                service.activate();
                service.rpc.onNotification("item/completed", Map.of("itemId", "new"));
                if (closeNew) service.rpc.onClosed(0, null);
                old.onNotification("turn/completed", Map.of("itemId", "late-old"));
                old.onClosed(9, new IOException("late old process"));
                barrier.release();
                service.idle();
                if (!closeNew) {
                    service.rpc.onNotification("item/completed", Map.of("itemId", "new-after-drain"));
                    service.idle();
                }
                List<String> ids = service.notifications.stream().map(p -> JsonValues.string(p.get("itemId"))).toList();
                require(ids.equals(closeNew ? List.of("new") : List.of("new", "new-after-drain")), "A superseded transport leaked or stopped the new one: " + ids);
                long statuses = service.events.stream().filter(e -> !e.startsWith("N:")).count();
                require(statuses == (closeNew ? 1 : 0), "An old terminal status relabelled the new connection: " + service.events);
            }
        }
        try (Service service = new Service(); Barrier barrier = service.pause()) {
            service.rpc.onNotification("item/completed", Map.of("itemId", "cancelled"));
            service.value.disconnect();
            service.rpc.onClosed(0, null);
            barrier.release();
            service.idle();
            require(service.events.isEmpty(), "Explicit disconnect must discard superseded queued callbacks");
        }
    }

    private static void closedDispatcher() throws Exception {
        try (Service service = new Service()) {
            service.dispatcher.close();
            service.rpc.onClosed(0, null);
            require(service.events.equals(List.of("S:Disconnected (exit 0)")), "A closed dispatcher must still report closure once");
        }
    }

    private static void exactContent() throws Exception {
        for (String kind : List.of("add", "delete")) {
            for (String original : List.of("", "text\r\nliteral ellipsis …\n", "x".repeat(256_000))) {
                Map<String, Object> received = throughService("item/completed", fileItem(kind, original));
                String saved = JsonValues.string(change(received, 0).get("diff"));
                require(original.equals(saved), "Within-limit contents were changed");
                HistoricalFileReview review = HistoricalFileReview.recordedContent(kind, saved);
                require(review.available() && review.fullContent(), "Exact contents must remain comparable");
                require(original.equals("add".equals(kind) ? review.after() : review.before()), "Saved contents were not exact");
            }
        }
        String patch = diff("sample.txt", "old", "new").replace("\n", "\r\n");
        require(patch.equals(throughService("turn/diff/updated", aggregate(patch)).get("diff")), "Patch line endings changed in the dispatcher");
    }

    private static void largeContent() throws Exception {
        String original = "x".repeat(300_000) + "END\n";
        for (String kind : List.of("add", "delete")) {
            Map<String, Object> received = throughService("item/completed", fileItem(kind, original));
            String saved = JsonValues.string(change(received, 0).get("diff"));
            HistoricalFileReview review = HistoricalFileReview.recordedContent(kind, saved);
            System.out.println("  " + kind + " original=" + original.length() + "; retained="
                    + (saved == null ? "missing" : saved.length()) + "; available=" + review.available() + "; full=" + review.fullContent());
            require(saved == null || original.equals(saved), "The dispatcher converted source contents to a truncated preview");
            require(!review.available() || original.equals("add".equals(kind) ? review.after() : review.before()), "A damaged preview was marked complete");
            require("large.txt".equals(change(received, 0).get("path")), "Missing large contents must retain the filename");
        }
    }

    private static void identityBudget() throws Exception {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("display1", "x".repeat(256_000));
        params.put("display2", "y".repeat(256_000));
        params.putAll(fileItem("add", "must remain exact or missing\n"));
        Map<String, Object> received = throughService("item/completed", params);
        Map<String, Object> item = JsonValues.object(received.get("item"));
        require("thread".equals(received.get("threadId")) && "turn".equals(received.get("turnId")), "Display budget consumed transport ownership");
        require("edit".equals(item.get("id")) && "fileChange".equals(item.get("type")), "Display budget consumed fileChange identity");
        require(JsonValues.array(item.get("changes")).size() == 1, "Display budget consumed the changes collection key");
        Map<String, Object> changed = change(received, 0);
        require("large.txt".equals(changed.get("path")), "Display budget changed the filename");
        require(changed.get("diff") == null, "An evidence value without budget must be absent, never a preview marker");

        List<Object> changes = new ArrayList<>();
        for (int i = 0; i < 4; i++) changes.add(Map.of("path", "file-" + i + ".txt", "kind", Map.of("type", "add"), "diff", "z".repeat(200_000)));
        params = new LinkedHashMap<>();
        params.put("threadId", "thread"); params.put("turnId", "turn");
        params.put("item", Map.of("id", "many", "type", "fileChange", "status", "completed", "changes", changes));
        received = throughService("item/completed", params);
        for (int i = 0; i < 4; i++) {
            Map<String, Object> file = change(received, i);
            require(("file-" + i + ".txt").equals(file.get("path")), "A later filename disappeared when contents used the shared budget");
            Object text = file.get("diff");
            require(text == null || "z".repeat(200_000).equals(text), "Part of a diff was retained as if it were complete");
        }
    }

    private static void aggregateMetadata() throws Exception {
        String huge = "--- a/large.txt\n+++ b/large.txt\n@@ -1 +1 @@\n-old\n+" + "x".repeat(300_000) + "\n";
        Map<String, Object> original = new LinkedHashMap<>(aggregate(huge));
        original.put("_codexFileChanges", List.of(Map.of("path", "spoof.txt", "kind", "add")));
        original.put("_codexFileChangesComplete", false);
        Map<String, Object> received = throughService("turn/diff/updated", original);
        require(received.get("diff") == null, "An oversized aggregate must be absent, never partially retained");
        require(metadata(received).equals(Map.of("large.txt", "update")), "Aggregate-only filename missing or untrusted metadata leaked: " + metadata(received));
        require(Boolean.TRUE.equals(received.get("_codexFileChangesComplete")), "Complete filename scan was not recorded");

        String tricky = "--- a/real.txt\n+++ b/real.txt\n@@ -1 +1 @@\n--- a/fake.txt\n+++ b/fake.txt\n"
                + "diff --git \"a/\\346\\227\\245\\346\\234\\254.txt\" \"b/\\346\\227\\245\\346\\234\\254.txt\"\nnew file mode 100644\n"
                + "diff --git a/old.txt b/new.txt\nrename from old.txt\nrename to new.txt\n"
                + "diff --git a/large.txt b/large.txt\n" + huge;
        received = throughService("turn/diff/updated", aggregate(tricky));
        require(metadata(received).equals(Map.of("real.txt", "update", "日本.txt", "add", "old.txt", "delete", "new.txt", "add", "large.txt", "update")),
                "Header-only scan changed Git quoting, rename or hunk boundaries: " + metadata(received));

        Map<String, Object> small = new LinkedHashMap<>(aggregate(diff("small.txt", "a", "b")));
        small.put("_codexFileChanges", List.of(Map.of("path", "spoof.txt")));
        small.put("_codexFileChangesComplete", true);
        received = throughService("turn/diff/updated", small);
        require(!received.containsKey("_codexFileChanges") && !received.containsKey("_codexFileChangesComplete"), "Incoming reserved metadata must always be discarded");

        StringBuilder many = new StringBuilder(huge);
        for (int i = 0; i < 4200; i++) many.append("diff --git a/p").append(i).append(" b/p").append(i).append("\nnew file mode 100644\n");
        received = throughService("turn/diff/updated", aggregate(many.toString()));
        require(metadata(received).size() == 4096, "Filename metadata must retain its documented bounded prefix");
        require(Boolean.FALSE.equals(received.get("_codexFileChangesComplete")), "Metadata bounds must not claim a complete list");
    }

    private static void aggregateHistory() throws Exception {
        Path directory = Files.createTempDirectory("codex-transport-history-");
        Path cwd = directory.resolve("workspace");
        Files.createDirectories(cwd);
        FileChangeSupport reviews = new FileChangeSupport();
        reviews.setHistoryDirectory(directory.resolve("history"));
        reviews.setThreadCwd("thread", cwd);
        reviews.startTurn("thread", "turn", cwd);
        BiConsumer<String, Map<String, Object>> receiver = (method, params) -> {
            if ("turn/completed".equals(method)) reviews.completeTurn("thread", "turn");
            else reviews.acceptEvent(method, params);
        };
        try (Service service = new Service(receiver); Barrier barrier = service.pause()) {
            String patch = "diff --git a/large.txt b/large.txt\n--- a/large.txt\n+++ b/large.txt\n@@ -1 +1 @@\n-old\n+" + "x".repeat(300_000) + "\n";
            service.rpc.onNotification("turn/diff/updated", aggregate(patch));
            service.rpc.onNotification("turn/completed", turn("completed"));
            service.rpc.onClosed(0, null);
            barrier.release(); service.idle();
            FileChangeRecord files = reviews.filesForTurn("thread", "turn");
            require(files.files().size() == 1 && cwd.resolve("large.txt").toString().equals(files.files().getFirst().path()), "Actual service-to-history path lost aggregate-only filename: " + files);
            HistoricalChangeReference ref = reviews.reference("thread", "turn", TurnFileChanges.SUMMARY_ID, files.files().getFirst(), cwd);
            HistoricalFileReview review = reviews.turnReview(ref);
            require(review != null && !review.available() && !review.fullContent(), "Oversized aggregate became a false comparison: " + review);
            reviews.pendingHistoryWrites().get(5, TimeUnit.SECONDS);
            FileChangeSupport restored = new FileChangeSupport();
            restored.setHistoryDirectory(directory.resolve("history"));
            restored.setThreadCwd("thread", cwd);
            restored.restoreTurnHistory("thread", cwd);
            require(restored.filesForTurn("thread", "turn").files().size() == 1, "Unavailable filename did not survive restart");
            review = restored.turnReview(ref);
            require(review != null && !review.available(), "Restart discarded the explicit data gap");
            System.out.println("  actual service -> dispatcher -> FileChangeSupport -> history: filename retained, comparison unavailable, restart retained");
        }
    }

    private static Map<String, String> metadata(Map<String, Object> params) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Object raw : JsonValues.array(params.get("_codexFileChanges"))) {
            Map<String, Object> file = JsonValues.object(raw);
            result.put(JsonValues.string(file.get("path")), JsonValues.string(file.get("kind")));
        }
        return result;
    }

    private static Map<String, Object> throughService(String method, Map<String, Object> params) throws Exception {
        try (Service service = new Service()) {
            service.rpc.onNotification(method, params);
            service.idle();
            require(service.notifications.size() == 1, "Expected one notification through the real service");
            return service.notifications.getFirst();
        }
    }

    private static Map<String, Object> change(Map<String, Object> params, int index) {
        return JsonValues.object(JsonValues.array(JsonValues.object(params.get("item")).get("changes")).get(index));
    }

    private static Map<String, Object> fileItem(String kind, String contents) {
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("path", "large.txt"); file.put("kind", Map.of("type", kind)); file.put("diff", contents);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", "edit"); item.put("type", "fileChange"); item.put("status", "completed"); item.put("changes", List.of(file));
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("threadId", "thread"); params.put("turnId", "turn"); params.put("item", item);
        return params;
    }

    private static Map<String, Object> turn(String status) {
        return Map.of("threadId", "thread", "turn", Map.of("id", "turn", "status", status, "items", List.of()));
    }

    private static Map<String, Object> aggregate(String patch) {
        return Map.of("threadId", "thread", "turnId", "turn", "diff", patch);
    }

    private static String diff(String path, String before, String after) {
        return "--- a/" + path + "\n+++ b/" + path + "\n@@ -1 +1 @@\n-" + before + "\n+" + after + "\n";
    }

    private static final class Service implements AutoCloseable {
        final CodexUiService value = new CodexUiService();
        final NotificationDispatcher dispatcher;
        final List<String> events = new CopyOnWriteArrayList<>();
        final List<Map<String, Object>> notifications = new CopyOnWriteArrayList<>();
        JsonRpcListener rpc;

        Service() throws Exception { this((method, params) -> { }); }

        Service(BiConsumer<String, Map<String, Object>> receiver) throws Exception {
            Field field = CodexUiService.class.getDeclaredField("notificationDispatcher");
            field.setAccessible(true);
            dispatcher = (NotificationDispatcher) field.get(value);
            value.addListener(new CodexUiService.Listener() {
                @Override public void onNotification(String method, Map<String, Object> params) {
                    events.add("N:" + method); notifications.add(params); receiver.accept(method, params);
                }
                @Override public void onStatus(String status) { events.add("S:" + status); }
                @Override public void onError(String message, Throwable error) { events.add("E:" + message); }
                @Override public CompletableFuture<Object> onServerRequest(ServerRequest request) { return CompletableFuture.completedFuture(Map.of("decision", "decline")); }
            });
            activate();
        }

        void activate() throws Exception {
            Object token = new Object();
            Field field = CodexUiService.class.getDeclaredField("activeConnectionToken");
            field.setAccessible(true);
            synchronized (value) { field.set(value, token); }
            Method method = CodexUiService.class.getDeclaredMethod("createRpcListener", Object.class);
            method.setAccessible(true);
            rpc = (JsonRpcListener) method.invoke(value, token);
        }

        Barrier pause() throws Exception { return new Barrier(dispatcher); }
        void idle() throws Exception { require(dispatcher.awaitIdle(Duration.ofSeconds(5)), "Actual service dispatcher failed to drain"); }
        @Override public void close() { value.close(); }
    }

    private static final class Barrier implements AutoCloseable {
        final CountDownLatch released = new CountDownLatch(1);
        Barrier(NotificationDispatcher dispatcher) throws Exception {
            CountDownLatch entered = new CountDownLatch(1);
            require(dispatcher.submitControl(() -> {
                entered.countDown();
                try { require(released.await(10, TimeUnit.SECONDS), "Dispatcher barrier timed out"); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
            }), "Dispatcher barrier was rejected");
            require(entered.await(5, TimeUnit.SECONDS), "Dispatcher barrier did not begin");
        }
        void release() { released.countDown(); }
        @Override public void close() { release(); }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
