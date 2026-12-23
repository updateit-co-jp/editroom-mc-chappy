#!/usr/bin/env python3
"""Test the actual View steering callback against delayed acknowledgements."""
from pathlib import Path
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
view = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java'
extract = runpy.run_path(str(ROOT / 'tools/verify-new-thread-send.py'))['extract']
HARNESS = r"""
import java.util.*;
import java.util.concurrent.*;

final class CodexView {
    final Prompt prompt = new Prompt();
    final Renderer chatRenderer = new Renderer();
    final CodexTurnCoordinator turns = new CodexTurnCoordinator();
    final Queue<Runnable> uiQueue = new ArrayDeque<>();
    CodexTurnCoordinator.Run selectedRun, steeringPending;
    long displayEpoch;
    boolean viewDisposed;
    String status;
    static final String INSTRUCTION = "/steer add a test";
    static final class Prompt {
        String text = INSTRUCTION;
        String getText() { return text; }
        void setText(String value) { text = value; }
        boolean isDisposed() { return false; }
    }
    static final class Renderer { void appendUser(String value) { } }
    static final class CodexTurnCoordinator {
        enum State { RUNNING }
        record Submission(String mode) { }
        static final class Run {
            String rejection;
            boolean busy() { return true; }
            State state() { return State.RUNNING; }
            String turnId() { return "turn"; }
            Submission submission() { return new Submission("default"); }
            void recordLocalSteer(String value) { }
            void recordLocalSteerRejection(String value) { rejection = value; }
        }
        CompletableFuture<Object> pending;
        int sends;
        CompletableFuture<Object> steer(Run run, String value) {
            sends++;
            return pending = new CompletableFuture<>();
        }
    }
    void ui(Runnable callback) { uiQueue.add(callback); }
    void drain() { while (!uiQueue.isEmpty()) uiQueue.remove().run(); }
    void flushPendingTranscriptUpdatesNow() { }
    void setStatus(String value) { status = value; }
    void slashCommandError(String value) { status = value; }
    static String safeMessage(Throwable error) { return error.getMessage(); }
    void send() { steerActiveTurn(INSTRUCTION, "add a test"); }
    static void require(boolean test, String message) { if (!test) throw new AssertionError(message); }

    public static void main(String[] args) {
        var v = new CodexView();
        var first = new CodexTurnCoordinator.Run();
        var second = new CodexTurnCoordinator.Run();
        v.selectedRun = first;
        v.send();
        v.send();
        require(v.turns.sends == 1, "same run must not resend while awaiting acknowledgement");
        v.displayEpoch++;
        v.selectedRun = second;
        v.setStatus("second conversation");
        v.turns.pending.complete(Map.of());
        v.drain();
        require(INSTRUCTION.equals(v.prompt.text), "older acknowledgement erased another conversation's draft");
        require("second conversation".equals(v.status) && v.steeringPending == null, "stale acknowledgement not isolated");

        v.send();
        v.displayEpoch += 2; // Selected away, then back to the same Run.
        v.turns.pending.complete(Map.of());
        v.drain();
        require(INSTRUCTION.equals(v.prompt.text), "reopened view must keep its own draft");

        v.send();
        v.turns.pending.completeExceptionally(new IllegalStateException("request rejected"));
        v.drain();
        require(INSTRUCTION.equals(v.prompt.text) && second.rejection.contains("request rejected"),
                "failed acknowledgement must preserve the draft and original run error");

        v.send();
        v.turns.pending.complete(Map.of());
        v.drain();
        require(v.prompt.text.isEmpty() && v.status.contains("Instruction added"), "current acknowledgement did not clear");
        System.out.println("STEERING ACKNOWLEDGEMENT RESPECTS DRAFT SCOPE");
    }
    // METHODS
}
"""
method = extract(view.read_text(encoding='utf-8'), '    private boolean steerActiveTurn(')
with tempfile.TemporaryDirectory(prefix='codex-steer-draft-') as tmp:
    java = Path(tmp) / 'CodexView.java'
    java.write_text(HARNESS.replace('// METHODS', method), encoding='utf-8')
    subprocess.run(['javac', '--release', '21', '-Xlint:all', '-Werror', '-d', tmp, str(java)], check=True)
    subprocess.run(['java', '-cp', tmp, 'CodexView'], check=True)
