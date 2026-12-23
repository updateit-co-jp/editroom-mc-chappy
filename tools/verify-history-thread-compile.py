#!/usr/bin/env python3
"""Compile CodexView.openHistoryThread against narrowly scoped Java stubs.

A syntax-only javac check misses unresolved local variables when the Eclipse
classpath is absent. This compiles the actual asynchronous history method and
also prohibits side-effecting thread/resume calls when browsing history.
This does NOT replace the full Maven/Tycho compilation in CI.
"""
from __future__ import annotations

import argparse
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_VIEW = ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java"
START = "    private void openHistoryThread(String requestedThreadId) {"
END = "\n    void openRun("

HEADER = """import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

class HistoryThreadCompileHarness {
    private final CompletableFuture<LoadedThread> loaded = new CompletableFuture<>();
    private final Object runDisplayLock = new Object();
    private long displayEpoch;
    private long selectedTeamSequence;
    private Object selectedRun;
    private String threadId;
    private String archivedReadOnlyThreadId;
    private final java.util.Set<String> archivedThreadIds = java.util.Set.of();
    private String turnId;
    private String threadToolSignature;
    private final CodexTurnCoordinator turns = new CodexTurnCoordinator();
    private final ThreadSettingsStore threadSettingsStore = new ThreadSettingsStore();
    private final Button sendButton = new Button();
    private final Button stopButton = new Button();
    private final ChatRenderer chatRenderer = new ChatRenderer();
    private final CodexUiService service = new CodexUiService();
    private MultipleChildThreadHousekeeping childThreads;
    private final ActivityHistory activityHistory = new ActivityHistory();
    private static class ActivityHistory {
        private final Thread ui = Thread.currentThread();
        Map<String, Object> restore(ThreadSnapshot snapshot) {
            if (Thread.currentThread() == ui) throw new AssertionError("activity read on UI thread");
            return Map.of();
        }
    }
    private final FileChanges fileChanges = new FileChanges();
    private static Path pathOrNull(String value) { return value == null ? null : Path.of(value); }

    private ProjectScope currentProjectScope() { return new ProjectScope(); }
    private void openRun(CodexTurnCoordinator.Run run) { }
    private void newThread() { }
    private void cancelInlineUserInputSilently() { }
    private void stopTurnPresentation() { }
    private void clearPendingTranscriptUpdates() { }
    private void clearPendingStatusUpdate() { }
    private void setStatus(String message) { }
    private void showError(String title, Throwable error) { loaded.completeExceptionally(error); }
    private void loadThread(LoadedThread thread) { loaded.complete(thread); }
    private void ui(Runnable runnable) { runnable.run(); }
    private static Throwable unwrap(Throwable error) { return error; }
    private static String firstNonBlank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return null;
    }
    private static List<TurnTranscript> compactTurnsForUi(List<TurnTranscript> turns) { return turns; }
    private boolean conversationOnly() { return false; }
    private static Object latestPlanFromTurns(List<TurnTranscript> turns) { return null; }

"""

FOOTER = """
    private static final class ProjectScope { }
    private static final class Button { void setEnabled(boolean enabled) { } }
    private static final class ChatRenderer { void clear() { } void setConversationOnly(boolean enabled) { } }
    private static final class CodexTurnCoordinator {
        private static final class Run { }
        Run runningForThread(String id) { return null; }
        Run latestForThread(String id) { return null; }
    }
    private static final class ThreadSettingsStore {
        private record Settings(String model, String reasoningEffort) { }
        private final Thread uiThread = Thread.currentThread();
        Optional<Settings> get(String id) {
            if (Thread.currentThread() == uiThread) {
                throw new AssertionError("saved settings read on the UI thread");
            }
            return Optional.of(new Settings("saved-model", "saved-effort"));
        }
    }
    private static final class FileChanges {
        void setThreadCwd(String thread, Path cwd) { }
        void restoreTurnHistory(String thread, Path cwd) { }
        void acceptHistoryTurns(String thread, Path cwd, List<Map<String,Object>> turns) { }
    }
    private record ThreadSnapshot(String id, String cwd, Map<String, Object> raw, List<Map<String,Object>> turns) { }
    private record ThreadSession(ThreadSnapshot thread) { }
    private static final class MultipleChildThreadHousekeeping { }
    private static final class MultipleTeamReplies {
        static List<TurnTranscript> merge(List<TurnTranscript> turns, Map<String, ?> replies) { return turns; }
    }
    private static Map<String, ?> teamRepliesByLeadTurn(MultipleChildThreadHousekeeping housekeeping,
                                                       CodexUiService current, String leadThreadId) {
        return Map.of();
    }
    private static final class CodexUiService {
        CompletableFuture<ThreadSnapshot> readThreadWindow(String id) {
            return CompletableFuture.completedFuture(new ThreadSnapshot(id, null,
                    id.equals("with-server") ? Map.of("model", "server-model") : Map.of(), List.of()));
        }
        /** Full read-only thread/read, used by the conversation-only view. */
        CompletableFuture<ThreadSnapshot> readThread(String id) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }
        CompletableFuture<ThreadSession> resumeThreadSession(String id, ProjectScope scope) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }
    }
    private static final class TurnTranscript { }
    private static final class ThreadTranscriptFormatter {
        static List<TurnTranscript> turns(ThreadSnapshot snapshot) { return List.of(); }
    }
    private static final class JsonValues {
        static String string(Object value) { return value == null ? null : value.toString(); }
    }
    public static void main(String[] args) throws Exception {
        for (String id : List.of("no-server-model", "with-server")) {
            var view = new HistoryThreadCompileHarness();
            view.openHistoryThread(id);
            LoadedThread result = view.loaded.get(5, TimeUnit.SECONDS);
            String expected = id.equals("with-server") ? "server-model" : "saved-model";
            if (!id.equals(result.id()) || !expected.equals(result.model())
                    || !"saved-effort".equals(result.effort())) {
                throw new AssertionError("history model/effort fallback changed: " + result);
            }
        }
        System.out.println("HISTORY THREAD SETTINGS READ OFF UI PASSED");
    }
    private record LoadedThread(String id, String cwd, String model, String effort,
                                List<TurnTranscript> turns, Object plan, Map<String, Object> activity) { }
}
"""


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path, default=DEFAULT_VIEW)
    args = parser.parse_args()
    source = args.source.read_text(encoding="utf-8")
    start = source.index(START)
    end = source.index(END, start)
    method = source[start:end]
    if method.count(START) != 1:
        raise AssertionError("openHistoryThread extraction is ambiguous")
    if "service.readThreadWindow(requestedThreadId)" not in method:
        raise AssertionError("history must use a read-only operation")
    if "resumeThreadSession(" in method:
        raise AssertionError("browsing history must never resume an executing thread")
    with tempfile.TemporaryDirectory(prefix="codex-history-thread-compile-") as tmp:
        root = Path(tmp)
        java = root / "HistoryThreadCompileHarness.java"
        java.write_text(HEADER + method + "\n" + FOOTER, encoding="utf-8")
        result = subprocess.run(
            ["javac", "--release", "21", "-proc:none", "-encoding", "UTF-8",
             "-d", str(root), str(java)],
            text=True,
            capture_output=True,
            check=False,
        )
        if result.returncode:
            print(result.stdout)
            print(result.stderr)
            raise AssertionError("openHistoryThread fails semantic compilation")
        subprocess.run(["java", "-cp", str(root), "HistoryThreadCompileHarness"], check=True)
    print("HISTORY THREAD READ-ONLY ASYNC COMPILE PASSED")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
