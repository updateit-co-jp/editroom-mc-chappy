package jp.updateit.editroom.mcchappy.ui;

import java.util.List;

/**
 * A page of the Java transcript. No widget offsets, HTML, paths supplied by
 * the client, or serialized callbacks cross this boundary. The retained
 * actions address the original request, not whichever turn happens to be last.
 */
record TranscriptDisplay(long epoch, int start, int total, List<Row> rows) {
    /** An expansion state is supplied only by a control that opens or closes details. */
    record Action(String label, String title, Runnable invoke, Boolean expanded) {
        Action(String label, String title, Runnable invoke) {
            this(label, title, invoke, null);
        }
    }

    /** Clipboard writes are independent of the generic action repaint queue. */
    record CopyAction(java.util.function.BooleanSupplier write) implements Runnable {
        boolean copy() { return write.getAsBoolean(); }
        @Override public void run() { copy(); }
    }

    record Row(long id, String role, String label, String source,
            boolean markdown, boolean copyable, List<Action> actions, ChangedFilesList.Box fileBox) {
        Row(long id, String role, String label, String source,
                boolean markdown, boolean copyable, List<Action> actions) {
            this(id, role, label, source, markdown, copyable, actions, null);
        }

        Row {
            actions = List.copyOf(actions);
        }
    }

    TranscriptDisplay {
        rows = List.copyOf(rows);
    }
}
