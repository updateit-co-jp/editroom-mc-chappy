package jp.updateit.editroom.mcchappy.ui;

/** Row policy for Changed files and Context attachments tables. */
final class AuxiliaryTableRows {
    static final int MIN_ROWS = 1;
    static final int MAX_ROWS = 5;

    private AuxiliaryTableRows() {
    }

    static int visibleRows(int itemCount) {
        return Math.max(MIN_ROWS, Math.min(MAX_ROWS, itemCount));
    }
}
