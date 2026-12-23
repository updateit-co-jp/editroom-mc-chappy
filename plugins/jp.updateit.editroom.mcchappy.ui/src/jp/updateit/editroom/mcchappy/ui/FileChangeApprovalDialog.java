package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.util.List;

import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;

import jp.updateit.editroom.mcchappy.ui.FileChangeSupport.Change;
import jp.updateit.editroom.mcchappy.ui.FileChangeSupport.ChangeSet;

final class FileChangeApprovalDialog extends TitleAreaDialog {
    private static final int COMPARE_ID = IDialogConstants.CLIENT_ID + 1;
    private static final int ACCEPT_SESSION_ID = IDialogConstants.CLIENT_ID + 2;

    private final ChangeSet changeSet;
    private final Path cwd;
    private Table table;
    private String decision = "decline";

    FileChangeApprovalDialog(Shell parentShell, ChangeSet changeSet, Path cwd) {
        super(parentShell);
        this.changeSet = changeSet;
        this.cwd = cwd;
    }

    @Override
    public void create() {
        super.create();
        setTitle(UiMessages.text("fileApproval.title"));
        setMessage(UiMessages.text("fileApproval.message"));
        getButton(COMPARE_ID).setEnabled(!changeSet.changes().isEmpty());
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        Composite body = new Composite(area, SWT.NONE);
        body.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        body.setLayout(new GridLayout(1, false));

        Label summary = new Label(body, SWT.WRAP);
        summary.setText(changeSet.changes().isEmpty()
                ? UiMessages.text("fileApproval.noDetails")
                : UiMessages.text("fileApproval.count", changeSet.changes().size()));
        summary.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        Label scope = new Label(body, SWT.WRAP);
        GridData scopeData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        scopeData.widthHint = 780;
        scope.setLayoutData(scopeData);
        scope.setText(UiMessages.text("fileApproval.scope"));

        table = new Table(body, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE);
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        GridData data = new GridData(SWT.FILL, SWT.FILL, true, true);
        data.widthHint = 780;
        data.heightHint = 300;
        table.setLayoutData(data);
        TableColumn kind = new TableColumn(table, SWT.LEFT);
        kind.setText(UiMessages.text("fileApproval.kind"));
        kind.setWidth(100);
        TableColumn path = new TableColumn(table, SWT.LEFT);
        path.setText(UiMessages.text("fileApproval.path"));
        path.setWidth(640);
        for (Change change : changeSet.changes()) {
            TableItem item = new TableItem(table, SWT.NONE);
            item.setText(new String[] { nullToEmpty(change.kind()), nullToEmpty(change.path()) });
            item.setData(change);
        }
        if (table.getItemCount() > 0) {
            table.select(0);
        }
        return area;
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        createButton(parent, COMPARE_ID, UiMessages.text("fileApproval.compare"), false);
        createButton(parent, IDialogConstants.OK_ID, UiMessages.text("fileApproval.allowOnce"), true);
        createButton(parent, ACCEPT_SESSION_ID, UiMessages.text("fileApproval.allowSession"), false);
        createButton(parent, IDialogConstants.CANCEL_ID, UiMessages.text("fileApproval.decline"), false);
    }

    @Override
    protected void buttonPressed(int buttonId) {
        if (buttonId == COMPARE_ID) {
            openSelectedCompare();
            return;
        }
        if (buttonId == IDialogConstants.OK_ID || buttonId == ACCEPT_SESSION_ID) {
            List<Path> paths = changeSet.resolvedPaths(cwd);
            if (!FileChangeSupport.saveDirtyEditors(paths, getShell())) {
                setErrorMessage(UiMessages.text("fileApproval.unsaved"));
                return;
            }
            decision = buttonId == ACCEPT_SESSION_ID ? "acceptForSession" : "accept";
            setReturnCode(buttonId);
            close();
            return;
        }
        decision = "decline";
        super.cancelPressed();
    }

    String decision() {
        return decision;
    }

    private void openSelectedCompare() {
        int index = table.getSelectionIndex();
        if (index < 0) {
            return;
        }
        Object data = table.getItem(index).getData();
        if (data instanceof Change change) {
            FileChangeSupport.openCompare(change, cwd, getShell());
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
