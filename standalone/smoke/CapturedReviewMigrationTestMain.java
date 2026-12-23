package jp.updateit.editroom.mcchappy.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import jp.updateit.editroom.mcchappy.core.TurnFileChanges;

/** Same harness writes a record with baseline sources and reads it with current sources. */
public final class CapturedReviewMigrationTestMain {
    private static final String THREAD = "existing-thread";
    private static final String OLD_TURN = "old-unavailable-turn";
    private static final String NEW_TURN = "new-complete-turn";
    private static final String OLD_REASON = "The total retained-text limit was reached.";

    private CapturedReviewMigrationTestMain() { }

    public static void main(String[] args) throws Exception {
        Path base = Path.of(args[1]);
        Path project = Files.createDirectories(base.resolve("project"));
        Path path = project.resolve("sample.txt");
        if ("seed".equals(args[0])) seed(base, project, path);
        else verify(base, project, path);
    }

    private static void seed(Path base, Path project, Path path) throws Exception {
        Files.writeString(path, "before old turn\n");
        // The baseline's fourth limit is retained-text bytes. A zero limit produces
        // the same unavailable reason as the large-project default-limit bug.
        WorkspaceChangeCapture.Snapshot baseline = WorkspaceChangeCapture.capture(List.of(project),
                ignored -> StandardCharsets.UTF_8,
                new WorkspaceChangeCapture.Limits(100, 1024 * 1024, 5_000, 0, 2 * 1024 * 1024));
        Files.writeString(path, "after old turn\n");
        FileChangeSupport old = collector(base, THREAD, project);
        save(old, THREAD, OLD_TURN, project, baseline.finish());
        HistoricalFileReview review = turn(old, THREAD, OLD_TURN, project, path);
        unavailable(review, "baseline seed");
        System.out.println("PASS baseline wrote the real unavailable review: " + review.note());
    }

    private static void verify(Path base, Path project, Path path) throws Exception {
        FileChangeSupport current = collector(base, THREAD, project);
        unavailable(turn(current, THREAD, OLD_TURN, project, path), "old review after migration load");
        require("after old turn\n".equals(Files.readString(path)), "legacy producer's final file was not retained");
        WorkspaceChangeCapture.Snapshot baseline = WorkspaceChangeCapture.capture(
                List.of(project), ignored -> StandardCharsets.UTF_8);
        Files.writeString(path, "after new turn\n");
        save(current, THREAD, NEW_TURN, project, baseline.finish());
        exact(turn(current, THREAD, NEW_TURN, project, path), "after old turn\n", "after new turn\n", "new request");
        unavailable(current.threadReview(THREAD, path), "existing thread cumulative comparison");

        FileChangeSupport restarted = collector(base, THREAD, project);
        exact(turn(restarted, THREAD, NEW_TURN, project, path), "after old turn\n", "after new turn\n", "new request after restart");
        unavailable(turn(restarted, THREAD, OLD_TURN, project, path), "old request after restart");
        require(restarted.threadReview(THREAD, path) == null, "disk-only restore must wait for a complete thread history read");
        restarted.completeHistoryLoad(THREAD);
        unavailable(restarted.threadReview(THREAD, path), "existing thread cumulative after restart and history load");
        System.out.println("PASS existing thread: new request comparison available and exact before/after; "
                + "old request and cumulative comparison unavailable with the original reason, including restart");

        String newThread = "new-thread-after-upgrade";
        WorkspaceChangeCapture.Snapshot newBaseline = WorkspaceChangeCapture.capture(
                List.of(project), ignored -> StandardCharsets.UTF_8);
        Files.writeString(path, "after separate new thread\n");
        save(restarted, newThread, "first-turn", project, newBaseline.finish());
        exact(restarted.threadReview(newThread, path), "after new turn\n", "after separate new thread\n", "new thread cumulative");
        exact(turn(restarted, THREAD, NEW_TURN, project, path), "after old turn\n", "after new turn\n", "previous saved request remains immutable");
        FileChangeSupport newThreadRestart = collector(base, newThread, project);
        require(newThreadRestart.threadReview(newThread, path) == null, "new thread disk-only restore must wait for complete history");
        newThreadRestart.completeHistoryLoad(newThread);
        exact(newThreadRestart.threadReview(newThread, path), "after new turn\n", "after separate new thread\n", "new thread cumulative after restart");
        newThreadRestart.pendingHistoryWrites().get(10, TimeUnit.SECONDS);
        System.out.println("PASS restart: request comparison available before a complete history read; cumulative comparison waits for that read");
        System.out.println("PASS new thread: cumulative comparison available and exact, including restart after complete history load");
        System.out.println("CAPTURED REVIEW MIGRATION: 1 PASS / 0 FAIL");
    }

    private static FileChangeSupport collector(Path base, String thread, Path project) {
        FileChangeSupport changes = new FileChangeSupport();
        changes.setHistoryDirectory(base.resolve("history"));
        changes.restoreTurnHistory(thread, project);
        return changes;
    }

    private static void save(FileChangeSupport changes, String thread, String turn, Path project,
            WorkspaceChangeCapture.Result result) throws Exception {
        changes.startTurn(thread, turn, project);
        changes.recordWorkspaceChanges(thread, turn, project, result, null);
        changes.completeTurn(thread, turn);
        // These are the fixture's entire known histories. This is the same
        // production call made after a complete thread history has loaded.
        changes.completeHistoryLoad(thread);
        changes.pendingHistoryWrites().get(10, TimeUnit.SECONDS);
    }

    private static HistoricalFileReview turn(FileChangeSupport changes, String thread, String turn, Path project, Path path) {
        return changes.turnReview(new HistoricalChangeReference(thread, turn, TurnFileChanges.SUMMARY_ID,
                path.toString(), "update", path, project));
    }

    private static void unavailable(HistoricalFileReview review, String description) {
        require(review != null && !review.available() && OLD_REASON.equals(review.note()),
                description + " unexpectedly replaced or lost the original unavailable review: " + review);
    }

    private static void exact(HistoricalFileReview review, String before, String after, String description) {
        require(review != null && review.available() && review.fullContent()
                && before.equals(review.before()) && after.equals(review.after()), description + " is not an exact full comparison: " + review);
    }

    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
