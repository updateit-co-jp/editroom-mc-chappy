#!/usr/bin/env python3
"""Exercise the actual View title repair method with delayed history reads."""
from pathlib import Path
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
VIEW = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java'
CORE = ROOT / 'plugins/jp.updateit.editroom.mcchappy.core/src'
extract = runpy.run_path(str(ROOT / 'tools/verify-new-thread-send.py'))['extract']

HARNESS = r"""
import java.util.*;
import java.util.concurrent.*;

import jp.updateit.editroom.mcchappy.core.ContextModeInstructions;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Message;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Role;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

final class CodexView {
    long historyGeneration = 1;
    final CodexUiService service = new CodexUiService();
    final Map<String, String> renamedThreadTitles = new HashMap<>();
    final BlockingQueue<Runnable> uiQueue = new LinkedBlockingQueue<>();

    // FIELDS
    record Entry(String id) { }
    static final class TableItem {
        final Entry entry;
        String title;
        TableItem(Entry entry) { this.entry = entry; }
        boolean isDisposed() { return false; }
        Object getData() { return entry; }
        void setText(int column, String value) { title = value; }
    }
    static final class CodexUiService {
        long generation = 1;
        final List<CompletableFuture<ThreadSnapshot>> reads = new ArrayList<>();
        long connectionGeneration() { return generation; }
        CompletableFuture<ThreadSnapshot> readThread(String id) {
            var result = new CompletableFuture<ThreadSnapshot>();
            reads.add(result);
            return result;
        }
    }
    void ui(Runnable callback) { uiQueue.add(callback); }
    void flush(int expected) throws Exception {
        for (int i = 0; i < expected; i++) {
            Runnable callback = uiQueue.poll(5, TimeUnit.SECONDS);
            if (callback == null) throw new AssertionError("missing queued title result");
            callback.run();
        }
    }
    static Map<String, Object> user(Map<String, Object> content) {
        return Map.of("type", "userMessage", "content", List.of(content));
    }
    static Map<String, Object> text(String value) {
        return Map.of("type", "text", "text", value);
    }
    static ThreadSnapshot snapshot(List<Map<String, Object>> firstItems, List<Map<String, Object>> laterItems) {
        return ThreadSnapshot.fromMap(Map.of("id", "old", "turns", List.of(
                Map.of("id", "one", "items", firstItems), Map.of("id", "two", "items", laterItems))));
    }
    static ThreadSnapshot result(String prompt) {
        return snapshot(List.of(Map.of("type", "agentMessage", "text", "skip"), user(text(prompt))),
                List.of(user(text("later prompt"))));
    }
    static String oldFirstText(ThreadSnapshot thread) {
        return ThreadTranscriptFormatter.messages(thread).stream()
                .filter(message -> message.role() == Role.USER).map(Message::text)
                .filter(text -> text != null && !text.isBlank()).findFirst().orElse(null);
    }
    static void checkRealFormatter() {
        var attachment = user(Map.of("type", "image", "url", "sample"));
        var empty = user(text(" \t "));
        var generatedOnly = user(text(ContextModeInstructions.augment("")));
        var logs = Map.<String, Object>of("type", "commandExecution", "command", "mvn verify",
                "aggregatedOutput", "Build successful. ".repeat(300));
        var scope = new jp.updateit.editroom.mcchappy.core.ProjectScope(null, List.of(), false);
        String literal = "<codex-eclipse-project-scope>not title</codex-eclipse-project-scope>次の行";
        require(literal.equals(ThreadTranscriptFormatter.firstUserText(result(literal))),
                "a literal tag example is not a generated scope");
        require("次の行".equals(ThreadTranscriptFormatter.firstUserText(result(scope.augment("") + "\n\n次の行"))),
                "remove a complete legacy prefix before the title");
        var first = Map.<String, Object>of("type", "userMessage", "content", List.of(
                text("  日本語の依頼 🚀"), Map.of("type", "localImage", "path", "sample"),
                text(scope.augment("\n次の行  "))));
        var positive = snapshot(List.of(attachment, empty, generatedOnly, logs, first),
                List.of(user(text("later prompt"))));
        var nextTurn = snapshot(List.of(attachment, generatedOnly, logs), List.of(first));
        var noText = snapshot(List.of(attachment, logs), List.of(generatedOnly, empty));
        for (ThreadSnapshot thread : Arrays.asList(null, ThreadSnapshot.empty(), positive, nextTurn, noText)) {
            require(Objects.equals(ThreadTranscriptFormatter.firstUserText(thread), oldFirstText(thread)),
                    "shortcut must produce the same first prompt as a complete transcript");
        }
        require("日本語の依頼 🚀\n\n次の行".equals(ThreadTranscriptFormatter.firstUserText(positive)),
                "retain joined user text and Unicode, discard generated scope");
        require("日本語の依頼 🚀 次の行".equals(
                        boundedOneLine(ThreadTranscriptFormatter.firstUserText(positive), 160)),
                "visible title must stay a clean single line");
        require(ThreadTranscriptFormatter.firstUserText(noText) == null,
                "skip attachments, command output and prompt instructions alone");
    }
    static void require(boolean value, String reason) { if (!value) throw new AssertionError(reason); }

    public static void main(String[] args) throws Exception {
        checkRealFormatter();
        var view = new CodexView();
        var entry = new Entry("old");
        var old = new TableItem(entry);
        var current = new TableItem(entry);
        view.repairLegacyTitle(entry, old, view.historyGeneration);
        view.historyGeneration++;
        view.repairLegacyTitle(entry, current, view.historyGeneration);
        require(view.service.reads.size() == 1, "refresh started duplicate reads: " + view.service.reads.size());
        view.service.reads.get(0).complete(result("first user prompt"));
        view.flush(2);
        require(old.title == null && "first user prompt".equals(current.title), "old row overwritten");

        var staleConnection = new TableItem(entry);
        var named = new TableItem(entry);
        view.repairLegacyTitle(entry, staleConnection, view.historyGeneration);
        view.service.generation++;
        view.repairLegacyTitle(entry, named, view.historyGeneration);
        require(view.service.reads.size() == 3, "new connection should not reuse previous read");
        view.renamedThreadTitles.put(entry.id(), "explicit title");
        view.service.reads.get(2).complete(result("new connection"));
        view.flush(1);
        view.renamedThreadTitles.clear();
        view.service.reads.get(1).complete(result("previous connection"));
        view.flush(1);
        require(named.title == null && staleConnection.title == null, "stale/renamed row changed");

        // An exceptional read releases its entry rather than poisoning later requests.
        var retry = new TableItem(entry);
        view.repairLegacyTitle(entry, retry, view.historyGeneration);
        view.service.reads.get(3).completeExceptionally(new IllegalStateException("read failed"));
        view.repairLegacyTitle(entry, retry, view.historyGeneration);
        require(view.service.reads.size() == 5, "failed read must be retried");
        view.service.reads.get(4).complete(result("retried title"));
        view.flush(1);
        require("retried title".equals(retry.title), "retry result missing");
        System.out.println("LEGACY HISTORY TITLE COALESCING AND STALE GUARDS PASSED");
    }

    // VIEW_METHODS
}
"""
source = VIEW.read_text(encoding='utf-8')
sections = ['    private void repairLegacyTitle(', '    private static String boundedOneLine(']
fields = ''
if '    private record LegacyTitleRequest(' in source:
    sections.append('    private record LegacyTitleRequest(')
    fields = ('private final Map<LegacyTitleRequest, CompletableFuture<String>> pendingLegacyTitles'
              ' = new ConcurrentHashMap<>();')
methods = '\n\n'.join(extract(source, name) for name in sections)
with tempfile.TemporaryDirectory(prefix='codex-legacy-title-') as tmp:
    java = Path(tmp) / 'CodexView.java'
    java.write_text(HARNESS.replace('// FIELDS', fields).replace('// VIEW_METHODS', methods), encoding='utf-8')
    subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
                    '-sourcepath', str(CORE), '-d', tmp, str(java)], check=True)
    subprocess.run(['java', '-cp', tmp, 'CodexView'], check=True)
