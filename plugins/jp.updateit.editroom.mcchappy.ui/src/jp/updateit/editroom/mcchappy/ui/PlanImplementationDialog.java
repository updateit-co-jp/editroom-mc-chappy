package jp.updateit.editroom.mcchappy.ui;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Shell;

/** Handoff choices shown after a finalized Plan-mode response. */
final class PlanImplementationDialog extends MessageDialog {
    enum Decision {
        SAME_CONTEXT,
        NEW_CONTEXT,
        MULTIPLE,
        DO_NOTHING
    }

    PlanImplementationDialog(Shell parentShell) {
        super(parentShell,
                UiMessages.text("plan.confirm.title"),
                null,
                UiMessages.text("plan.confirm.message"),
                INFORMATION,
                new String[] {
                        UiMessages.text("plan.confirm.same"),
                        UiMessages.text("plan.confirm.new"),
                        UiMessages.text("plan.confirm.multiple"),
                        UiMessages.text("plan.confirm.none")
                },
                0);
        setShellStyle(getShellStyle() | SWT.RESIZE);
    }

    Decision decision() {
        return switch (getReturnCode()) {
        case 0 -> Decision.SAME_CONTEXT;
        case 1 -> Decision.NEW_CONTEXT;
        case 2 -> Decision.MULTIPLE;
        default -> Decision.DO_NOTHING;
        };
    }
}
