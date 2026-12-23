package jp.updateit.editroom.mcchappy.ui;

import java.lang.reflect.Array;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.IMessageProvider;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import jp.updateit.editroom.mcchappy.core.ApprovalSummary;
import jp.updateit.editroom.mcchappy.core.JsonValues;

final class CommandApprovalDialog extends TitleAreaDialog {
    private static final int ACCEPT_SESSION_ID = IDialogConstants.CLIENT_ID + 1;
    private static final int MAX_FIELD_CHARS = 16_000;
    private static final int MAX_DETAILS_CHARS = 32_000;
    private static final int MAX_VALUE_DEPTH = 4;
    private static final int MAX_VALUE_ENTRIES = 32;
    private final String command;
    private final String cwd;
    private final String reason;
    private final String actions;
    private final String fallback;
    private final ApprovalSummary summary;
    private String decision = "decline";

    CommandApprovalDialog(Shell parentShell, Map<String, Object> params) {
        this(parentShell, params, null);
    }

    /** workspaceRoot only shortens displayed paths; it grants nothing. */
    CommandApprovalDialog(Shell parentShell, Map<String, Object> params, Path workspaceRoot) {
        super(parentShell);
        Map<String, Object> safeParams = params == null ? Map.of() : params;
        summary = ApprovalSummary.command(safeParams, workspaceRoot);
        command = bounded(JsonValues.string(safeParams.get("command")), MAX_FIELD_CHARS);
        cwd = bounded(JsonValues.string(safeParams.get("cwd")), MAX_FIELD_CHARS);
        reason = bounded(JsonValues.string(safeParams.get("reason")), MAX_FIELD_CHARS);
        actions = boundedValue(safeParams.get("commandActions"), MAX_FIELD_CHARS);
        fallback = boundedValue(safeParams, MAX_DETAILS_CHARS);
    }

    @Override
    public void create() {
        super.create();
        setTitle(UiMessages.text("commandApproval.title"));
        if (summary.elevated()) setMessage(UiMessages.text("approval.elevated"), IMessageProvider.WARNING);
        else setMessage(UiMessages.text("commandApproval.message"));
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        Composite body = new Composite(area, SWT.NONE);
        body.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        body.setLayout(new GridLayout(2, false));
        summaryRow(body, "approval.summary.what", purpose());
        summaryRow(body, "approval.summary.where", summary.location().isEmpty()
                ? UiMessages.text("approval.summary.notGiven") : summary.location());
        summaryRow(body, "approval.summary.extra", extraPermissions());
        if (!summary.reason().isEmpty()) summaryRow(body, "approval.summary.why", summary.reason());
        Label scope = new Label(body, SWT.WRAP);
        GridData scopeData = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
        scopeData.widthHint = 720;
        scope.setLayoutData(scopeData);
        scope.setText(UiMessages.text("commandApproval.scope"));

        // The complete request remains one click away instead of being the first thing read.
        Button toggle = new Button(body, SWT.PUSH);
        toggle.setText(UiMessages.text("approval.details.show"));
        toggle.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false, 2, 1));
        Text details = new Text(body, SWT.BORDER | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL | SWT.READ_ONLY);
        GridData data = new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1);
        data.widthHint = 720;
        data.heightHint = 260;
        data.exclude = true;
        details.setLayoutData(data);
        details.setVisible(false);
        details.setText(details());
        toggle.addListener(SWT.Selection, event -> {
            boolean show = !details.getVisible();
            data.exclude = !show;
            details.setVisible(show);
            toggle.setText(UiMessages.text(show ? "approval.details.hide" : "approval.details.show"));
            getShell().setSize(getShell().computeSize(getShell().getSize().x, SWT.DEFAULT, true));
            body.layout(true, true);
        });
        return area;
    }

    private static void summaryRow(Composite parent, String key, String value) {
        Label label = new Label(parent, SWT.NONE);
        label.setText(UiMessages.text(key) + ":");
        label.setLayoutData(new GridData(SWT.BEGINNING, SWT.TOP, false, false));
        Label text = new Label(parent, SWT.WRAP);
        GridData data = new GridData(SWT.FILL, SWT.TOP, true, false);
        data.widthHint = 600;
        text.setLayoutData(data);
        text.setText(value);
    }

    private String purpose() {
        ArrayList<String> lines = new ArrayList<>();
        for (ApprovalSummary.Action action : summary.actions()) {
            String kind = switch (action.kind()) {
            case "read", "listFiles", "search" -> UiMessages.text("approval.action." + action.kind());
            default -> UiMessages.text("approval.action.unknown");
            };
            // Unknown actions carry no target; the program line below says what runs.
            if (!action.target().isEmpty()) lines.add(kind + ": " + action.target());
        }
        if (!summary.program().isEmpty()) lines.add(UiMessages.text("approval.action.unknown") + ": " + summary.program());
        return lines.isEmpty() ? UiMessages.text("approval.summary.notGiven") : String.join("\n", lines);
    }

    private String extraPermissions() {
        List<String> lines = new ArrayList<>();
        for (String path : summary.extraWrites()) lines.add(UiMessages.text("approval.summary.write", path));
        for (String path : summary.extraReads()) lines.add(UiMessages.text("approval.summary.read", path));
        if (summary.network()) lines.add(UiMessages.text("approval.summary.network"));
        return lines.isEmpty() ? UiMessages.text("approval.summary.none") : String.join("\n", lines);
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        // Extra permissions make Decline the Enter-key default.
        boolean elevated = summary.elevated();
        createButton(parent, IDialogConstants.OK_ID, UiMessages.text("commandApproval.allowOnce"), !elevated);
        createButton(parent, ACCEPT_SESSION_ID, UiMessages.text("commandApproval.allowSession"), false);
        createButton(parent, IDialogConstants.CANCEL_ID, UiMessages.text("commandApproval.decline"), elevated);
    }

    @Override
    protected void buttonPressed(int buttonId) {
        if (buttonId == IDialogConstants.OK_ID) {
            decision = "accept";
            super.okPressed();
        } else if (buttonId == ACCEPT_SESSION_ID) {
            decision = "acceptForSession";
            setReturnCode(ACCEPT_SESSION_ID);
            close();
        } else {
            decision = "decline";
            super.cancelPressed();
        }
    }

    String decision() {
        return decision;
    }

    private String details() {
        StringBuilder text = new StringBuilder(Math.min(MAX_DETAILS_CHARS, 4_096));
        append(text, "Command", command);
        append(text, "Working directory", cwd);
        append(text, "Reason", reason);
        append(text, "Command actions", actions);
        if (text.isEmpty()) {
            text.append(fallback);
        }
        return bounded(text.toString(), MAX_DETAILS_CHARS);
    }

    private static void append(StringBuilder out, String label, String value) {
        if (value == null || value.isBlank() || out.length() >= MAX_DETAILS_CHARS) {
            return;
        }
        if (!out.isEmpty()) {
            out.append("\n\n");
        }
        int remaining = Math.max(0, MAX_DETAILS_CHARS - out.length() - label.length() - 2);
        out.append(label).append(":\n").append(bounded(value, remaining));
    }

    private static String boundedValue(Object value, int limit) {
        StringBuilder out = new StringBuilder(Math.min(Math.max(16, limit), 4_096));
        appendBoundedValue(out, value, 0, Math.max(16, limit), new IdentityHashMap<>());
        return bounded(out.toString(), limit);
    }

    private static void appendBoundedValue(StringBuilder out, Object value, int depth, int limit,
            IdentityHashMap<Object, Boolean> seen) {
        if (out.length() >= limit) {
            return;
        }
        if (value == null) {
            appendRaw(out, "null", limit);
            return;
        }
        if (value instanceof CharSequence sequence) {
            appendRaw(out, sequence.toString(), limit);
            return;
        }
        if (value instanceof Number || value instanceof Boolean || value instanceof Character) {
            appendRaw(out, String.valueOf(value), limit);
            return;
        }
        if (depth >= MAX_VALUE_DEPTH || seen.put(value, Boolean.TRUE) != null) {
            appendRaw(out, "…", limit);
            return;
        }
        try {
            if (value instanceof Map<?, ?> map) {
                appendRaw(out, "{", limit);
                int count = 0;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (count++ >= MAX_VALUE_ENTRIES || out.length() >= limit) {
                        appendRaw(out, "…", limit);
                        break;
                    }
                    if (count > 1) {
                        appendRaw(out, ", ", limit);
                    }
                    appendRaw(out, bounded(String.valueOf(entry.getKey()), 128), limit);
                    appendRaw(out, "=", limit);
                    appendBoundedValue(out, entry.getValue(), depth + 1, limit, seen);
                }
                appendRaw(out, "}", limit);
                return;
            }
            if (value instanceof Iterable<?> iterable) {
                appendRaw(out, "[", limit);
                int count = 0;
                for (Object entry : iterable) {
                    if (count++ >= MAX_VALUE_ENTRIES || out.length() >= limit) {
                        appendRaw(out, "…", limit);
                        break;
                    }
                    if (count > 1) {
                        appendRaw(out, ", ", limit);
                    }
                    appendBoundedValue(out, entry, depth + 1, limit, seen);
                }
                appendRaw(out, "]", limit);
                return;
            }
            if (value.getClass().isArray()) {
                appendRaw(out, "[", limit);
                int length = Math.min(Array.getLength(value), MAX_VALUE_ENTRIES);
                for (int index = 0; index < length && out.length() < limit; index++) {
                    if (index > 0) {
                        appendRaw(out, ", ", limit);
                    }
                    appendBoundedValue(out, Array.get(value, index), depth + 1, limit, seen);
                }
                if (Array.getLength(value) > length) {
                    appendRaw(out, ", …", limit);
                }
                appendRaw(out, "]", limit);
                return;
            }
            appendRaw(out, value.getClass().getSimpleName(), limit);
        } finally {
            seen.remove(value);
        }
    }

    private static void appendRaw(StringBuilder out, String value, int limit) {
        if (value == null || out.length() >= limit) {
            return;
        }
        int remaining = limit - out.length();
        out.append(value, 0, Math.min(value.length(), remaining));
    }

    private static String bounded(String value, int limit) {
        String safe = value == null ? "" : value;
        int safeLimit = Math.max(1, limit);
        if (safe.length() <= safeLimit) {
            return safe;
        }
        return safe.substring(0, safeLimit - 1).stripTrailing() + "…";
    }
}
