package jp.updateit.editroom.mcchappy.ui;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.jface.action.Action;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;

/**
 * Finds the per-file [Diff] buttons that the SWT transcript shows for one request.
 * The list is normally inserted into the final answer; without an answer it is a block of its own.
 * Call on the UI thread.
 */
final class NativeInlineDiffLinks {
    record Link(Path file, int offset, String label) { }

    private NativeInlineDiffLinks() { }

    /** Links in display order, each with the file its row really compares. */
    static List<Link> forTurn(CodexView view, String turn) throws Exception {
        Object renderer = field(view, "chatRenderer");
        Object block = block(renderer, turn);
        var links = new ArrayList<Link>();
        if (block == null || field(block, "box") == null) return links;
        var rows = ((ChangedFilesList.Box) field(block, "box")).rows();
        String diff = "[" + UiMessages.text("view.changes.diff") + "]";
        for (int[] range : ranges(block)) {
            for (Object action : (List<?>) field(renderer, "textActions")) {
                int offset = (Integer) field(action, "start");
                if (offset < range[0] || offset >= range[1] || !diff.equals(field(action, "label"))) continue;
                var button = (ChangedFilesList.InlineButton) field(action, "run");
                var matching = rows.stream().filter(row -> row.caption().equals(button.context())).toList();
                if (matching.size() != 1) throw new AssertionError(matching.size() + " rows for " + button.context());
                links.add(new Link(matching.get(0).action().resolved(), offset, diff));
            }
        }
        return links;
    }

    /** All files recorded for the request, including those beyond the inline limit. */
    static int recordedFiles(CodexView view, String turn) throws Exception {
        Object block = block(field(view, "chatRenderer"), turn);
        return block == null ? 0 : ((FileChangeRecord) field(block, "files")).files().size();
    }

    /** Whether the transcript starts with the working [Load full history] notice for older requests. */
    static boolean historyNotice(CodexView view) throws Exception {
        Object renderer = field(view, "chatRenderer");
        int notice = (Integer) field(renderer, "leadingOmissionLength");
        String details = "[" + UiMessages.text("view.history.details") + "]";
        for (Object action : (List<?>) field(renderer, "textActions"))
            if ((Integer) field(action, "start") < notice && details.equals(field(action, "label"))) return true;
        return false;
    }

    /** The cumulative table is hidden until the user chooses it in the view menu. */
    static void showChangedFilesTable(CodexView view) throws Exception {
        var action = (Action) field(view, "showChangedFilesAction");
        if (action.isChecked()) return;
        action.setChecked(true);
        action.run();
    }

    private static Object block(Object renderer, String turn) throws Exception {
        for (Object block : ((Map<?, ?>) field(renderer, "fileChangeBlocks")).values())
            if (turn.equals(field(block, "turnId"))) return block;
        return null;
    }

    private static List<int[]> ranges(Object block) throws Exception {
        var ranges = new ArrayList<int[]>();
        int start = (Integer) field(block, "start");
        ranges.add(new int[] { start, start + (Integer) field(block, "length") });
        for (Object span : (List<?>) field(block, "insertions")) {
            int from = (Integer) field(field(block, "answer"), "bodyStart") + (Integer) field(span, "offset");
            ranges.add(new int[] { from, from + (Integer) field(span, "length") });
        }
        return ranges;
    }

    private static Object field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }
}
