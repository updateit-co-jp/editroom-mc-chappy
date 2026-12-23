package jp.updateit.editroom.mcchappy.ui;

import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

final class ApiKeyLoginDialog extends TitleAreaDialog {
    private Text keyText;
    private String apiKey;

    ApiKeyLoginDialog(Shell parentShell) {
        super(parentShell);
    }

    @Override
    public void create() {
        super.create();
        setTitle(UiMessages.text("apiKey.title"));
        setMessage(UiMessages.text("apiKey.message"));
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        Composite body = new Composite(area, SWT.NONE);
        body.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        body.setLayout(new GridLayout(2, false));
        new Label(body, SWT.NONE).setText(UiMessages.text("apiKey.label"));
        keyText = new Text(body, SWT.BORDER | SWT.PASSWORD);
        keyText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        return area;
    }

    @Override
    protected void okPressed() {
        String value = keyText.getText().trim();
        if (value.isEmpty()) {
            setErrorMessage(UiMessages.text("apiKey.required"));
            return;
        }
        apiKey = value;
        keyText.setText("");
        super.okPressed();
    }

    String apiKey() {
        return apiKey;
    }

    static boolean accepted(int result) {
        return result == IDialogConstants.OK_ID;
    }
}
