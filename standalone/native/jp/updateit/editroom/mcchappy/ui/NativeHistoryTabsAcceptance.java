package jp.updateit.editroom.mcchappy.ui;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/** Tab selection of the real history dialog, and repeated opening to catch a rare GTK crash. */
final class NativeHistoryTabsAcceptance {
    static void checkTabs(Display display) throws Exception {
        Shell parent = new Shell(display);
        parent.open();
        try {
            var dialog = open(parent, false);
            var tabs = field(dialog, "tabs", CTabFolder.class);
            drain(display);
            checkShown(tabs, 0, field(dialog, "itemJump", Combo.class), "the dialog opens on Conversation");
            check(tabs.traverse(SWT.TRAVERSE_PAGE_NEXT), "next-page key is handled by the tabs");
            drain(display);
            checkShown(tabs, 1, field(dialog, "mode", Combo.class), "next-page key shows Changes");
            tabs.traverse(SWT.TRAVERSE_PAGE_NEXT);
            drain(display);
            var activity = field(dialog, "activityText", StyledText.class);
            checkShown(tabs, 2, activity, "next-page key shows Activity");
            check(!activity.getText().isEmpty(), "a tab change by keyboard refreshes Activity");
            tabs.traverse(SWT.TRAVERSE_PAGE_PREVIOUS);
            drain(display);
            checkShown(tabs, 1, field(dialog, "mode", Combo.class), "previous-page key returns to Changes");
            dialog.close();

            dialog = open(parent, true);
            drain(display);
            checkShown(field(dialog, "tabs", CTabFolder.class), 1, field(dialog, "mode", Combo.class),
                    "the dialog can open on Changes");
            check(!field(dialog, "itemJump", Combo.class).isVisible(), "only the selected tab is visible");
            dialog.close();
            System.out.println("PASS native history tabs: initial selection and keyboard");
        } finally {
            parent.dispose();
        }
    }

    /** One pass proves little: the crash hit well under one percent of openings. */
    static void checkRepeatedOpen(Display display, int count) throws Exception {
        CodexPlugin.requireDefault().getPreferenceStore().setValue(PreferenceConstants.CHAT_WEB_VIEW_ENABLED, false);
        for (int index = 1; index <= count; index++) {
            Shell parent = new Shell(display);
            parent.open();
            var dialog = open(parent, false);
            field(dialog, "search", Text.class).setFocus();
            drain(display);
            field(dialog, "itemJump", Combo.class).setFocus();
            drain(display);
            dialog.close();
            parent.dispose();
            if (index % 50 == 0) System.out.println("history dialog opened " + index + " times");
        }
        System.out.println("PASS native history repeated open: " + count);
    }

    private static ThreadHistoryDialog open(Shell parent, boolean changes) {
        var dialog = new ThreadHistoryDialog(parent, null, new FileChangeSupport(), "history-tabs", null,
                null, changes, false);
        dialog.open();
        return dialog;
    }

    private static void drain(Display display) {
        for (int events = 0; events < 200 && display.readAndDispatch(); events++) { }
    }

    private static void checkShown(CTabFolder tabs, int index, Control content, String message) {
        check(tabs.getSelectionIndex() == index && content.isVisible(), message);
    }

    private static <T> T field(Object owner, String name, Class<T> type) throws Exception {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(owner));
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
