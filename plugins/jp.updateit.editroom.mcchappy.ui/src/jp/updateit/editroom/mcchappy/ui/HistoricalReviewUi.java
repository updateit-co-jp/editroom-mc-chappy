package jp.updateit.editroom.mcchappy.ui;

import java.util.HashSet;
import java.nio.file.Path;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.eclipse.swt.widgets.Shell;

import jp.updateit.editroom.mcchappy.core.ThreadDetailsPage;

/** Lazy historical comparison. All server/disk reads run off SWT; no turn/resume or workspace reads. */
final class HistoricalReviewUi {
    private HistoricalReviewUi() { }

    static void open(FileChangeSupport changes, CodexUiService service,
            HistoricalChangeReference ref, Shell shell) {
        if (shell == null || shell.isDisposed()) return;
        String displayPath = ChangedFileNavigation.displayPath(ref.resolvedPath(), ref.cwd());
        SwtUiScheduler scheduler = new SwtUiScheduler(shell.getDisplay(), () -> !shell.isDisposed());
        CompletableFuture.supplyAsync(() -> read(changes, service, ref, shell::isDisposed))
                .whenComplete((review, error) -> scheduler.async(() -> {
                    HistoricalFileReview result = error == null ? review : HistoricalFileReview.unavailable(
                            "Unable to load the saved operation: " + rootMessage(error));
                    FileChangeSupport.openHistoricalCompare(result, displayPath,
                            ref.turnId() + " / " + ref.itemId(), shell);
                }, null));
    }

    /** Cumulative pane comparisons use the same saved history as conversation links. */
    static void openThread(FileChangeSupport changes, CodexUiService service, String threadId,
            Path path, Path cwd, Shell shell) {
        openThread(changes, service, threadId, path, cwd, null, shell);
    }

    /**
     * @param sessionCapture the Changed files row captured in this Eclipse session;
     *        shown when the saved thread history cannot be combined for this file
     */
    static void openThread(FileChangeSupport changes, CodexUiService service, String threadId,
            Path path, Path cwd, FileChangeSupport.Review sessionCapture, Shell shell) {
        if (shell == null || shell.isDisposed()) return;
        String displayPath = ChangedFileNavigation.displayPath(path, cwd);
        SwtUiScheduler scheduler = new SwtUiScheduler(shell.getDisplay(), () -> !shell.isDisposed());
        CompletableFuture.supplyAsync(() -> readThread(changes, service, threadId, path, cwd,
                        sessionCapture, shell::isDisposed))
                .whenComplete((review, error) -> scheduler.async(() -> {
                    HistoricalFileReview result = error == null ? review
                            : withSessionCapture(HistoricalFileReview.unavailable(UiMessages.text(
                                    "history.compare.loadFailed", rootMessage(error))), sessionCapture);
                    FileChangeSupport.openHistoricalCompare(result, displayPath, threadId, shell);
                }, null));
    }

    static HistoricalFileReview read(FileChangeSupport changes, CodexUiService service,
            HistoricalChangeReference ref, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return HistoricalFileReview.unavailable("Comparison cancelled.");
        changes.restoreTurnHistory(ref.threadId(), ref.cwd());
        boolean turnSummary = TurnFileChanges.SUMMARY_ID.equals(ref.itemId());
        HistoricalFileReview cached = turnSummary ? changes.turnReview(ref) : changes.savedReview(ref);
        if (cached != null && cached.available()) {
            // A saved comparison can outlive its optional filename index. The
            // link supplies a known identity; restore only that metadata.
            changes.rememberHistoricalReference(ref);
            return cached;
        }
        if (service == null || !service.isConnected()) return cached == null
                ? HistoricalFileReview.unavailable("Connect to Codex to load this operation's saved diff.") : cached;
        if (ref.threadId() == null || ref.turnId() == null || ref.itemId() == null) {
            return HistoricalFileReview.unavailable("This history entry has no stable operation identifier.");
        }
        if (!loadHistory(changes, service, ref.threadId(), ref.cwd(), cancelled)) {
            return HistoricalFileReview.unavailable("Comparison cancelled.");
        }
        HistoricalFileReview loaded = turnSummary ? changes.turnReview(ref) : changes.savedReview(ref);
        return loaded == null ? HistoricalFileReview.unavailable(
                "This change was not found in the saved thread history.") : loaded;
    }

    static HistoricalFileReview readThread(FileChangeSupport changes, CodexUiService service,
            String threadId, Path path, Path cwd, BooleanSupplier cancelled) {
        return readThread(changes, service, threadId, path, cwd, null, cancelled);
    }

    static HistoricalFileReview readThread(FileChangeSupport changes, CodexUiService service,
            String threadId, Path path, Path cwd, FileChangeSupport.Review sessionCapture,
            BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return HistoricalFileReview.unavailable("Comparison cancelled.");
        changes.restoreTurnHistory(threadId, cwd);
        // threadReview only returns a cumulative result after a complete history
        // load. A live latest-turn suffix must trigger a full read first.
        HistoricalFileReview cached = changes.threadReview(threadId, path);
        if (cached != null && cached.available()) return cached;
        if (service != null && service.isConnected()
                && !loadHistory(changes, service, threadId, cwd, cancelled)) {
            return HistoricalFileReview.unavailable("Comparison cancelled.");
        }
        HistoricalFileReview review = changes.threadReview(threadId, path);
        if (review == null) {
            review = HistoricalFileReview.unavailable(UiMessages.text(service != null && service.isConnected()
                    ? "history.compare.sequenceUnavailable" : "history.compare.connectToLoad"));
        }
        return withSessionCapture(review, sessionCapture);
    }

    /**
     * The saved thread history can be incomplete (for example while a turn is still
     * running or after a partial history read). The Changed files row already holds
     * the before/after captured in this Eclipse session, so show that instead of an
     * error. Rows known only from a turn summary carry no contents and stay unavailable.
     */
    static HistoricalFileReview withSessionCapture(HistoricalFileReview review,
            FileChangeSupport.Review sessionCapture) {
        if (review != null && review.available()) return review;
        if (sessionCapture == null || sessionCapture.binary()
                || sessionCapture.before() == null || sessionCapture.after() == null
                || (sessionCapture.before().isEmpty() && sessionCapture.after().isEmpty())
                || sessionCapture.before().equals(sessionCapture.after())) {
            return review;
        }
        return new HistoricalFileReview(sessionCapture.before(), sessionCapture.after(), true, true,
                UiMessages.text("history.compare.sessionCapture"));
    }

    /**
     * Backfill filenames and immutable comparisons together. An operation may
     * appear on several pages with more files or a richer patch on the later
     * page, so let the collector merge it before composing the result.
     */
    static boolean loadHistory(FileChangeSupport changes, CodexUiService service,
            String threadId, Path cwd, BooleanSupplier cancelled) {
        return loadHistory(changes, service, threadId, cwd, cancelled, page -> { });
    }

    /** The same single history read, also handing each page to a viewer (called off SWT). */
    static boolean loadHistory(FileChangeSupport changes, CodexUiService service,
            String threadId, Path cwd, BooleanSupplier cancelled, Consumer<ThreadDetailsPage> pages) {
        HashSet<String> cursors = new HashSet<>();
        FileChangeSupport.HistoryBuilder order = new FileChangeSupport.HistoryBuilder(cwd, false);
        String cursor = null;
        boolean itemPages = false;
        do {
            if (cancelled.getAsBoolean()) return false;
            ThreadDetailsPage page = service.readThreadDetailsPage(threadId, cursor, itemPages).join();
            if (cancelled.getAsBoolean()) return false;
            order.appendPage(page.turns());
            changes.acceptHistoryTurns(threadId, cwd, page.turns());
            pages.accept(page);
            cursor = page.nextCursor();
            itemPages = page.itemPages();
            if (cursor != null && !cursors.add(cursor)) throw new IllegalStateException("Repeated history cursor");
        } while (cursor != null);
        if (cancelled.getAsBoolean()) return false;
        changes.completeHistoryLoad(threadId, order);
        return true;
    }

    private static String rootMessage(Throwable error) {
        while (error.getCause() != null && error.getCause() != error) error = error.getCause();
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }
}
