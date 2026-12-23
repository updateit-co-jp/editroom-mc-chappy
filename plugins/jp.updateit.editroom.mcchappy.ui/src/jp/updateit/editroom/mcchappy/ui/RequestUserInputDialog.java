package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.events.ModifyListener;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import jp.updateit.editroom.mcchappy.ui.RequestUserInputSupport.Option;
import jp.updateit.editroom.mcchappy.ui.RequestUserInputSupport.Question;
import jp.updateit.editroom.mcchappy.ui.RequestUserInputSupport.Request;

/** Structured question UI for Codex request_user_input tool calls. */
final class RequestUserInputDialog extends TitleAreaDialog {
    private final Request request;
    private final boolean conversationReply;
    private final Consumer<Map<String, Object>> replyConsumer;
    private final List<QuestionEditor> editors = new ArrayList<>();
    private Button submitButton;
    private Map<String, Object> response = RequestUserInputSupport.emptyResponse();

    RequestUserInputDialog(Shell parentShell, Request request) {
        this(parentShell, request, null);
    }

    RequestUserInputDialog(Shell parentShell, Request request, Consumer<Map<String, Object>> replyConsumer) {
        super(parentShell);
        this.request = request;
        this.replyConsumer = replyConsumer;
        this.conversationReply = replyConsumer != null;
        if (conversationReply) setBlockOnOpen(false);
        setShellStyle(conversationReply ? SWT.SHELL_TRIM | SWT.RESIZE : getShellStyle() | SWT.RESIZE);
    }

    @Override
    public void create() {
        super.create();
        setTitle(UiMessages.text("requestInput.title"));
        if (conversationReply) {
            setMessage(UiMessages.text("view.question.message"));
        } else if (!request.blocking()) {
            setMessage(UiMessages.text("requestInput.messageNonBlocking"));
        } else if (request.autoResolutionMillis() > 0L) {
            long seconds = Math.max(1L, (request.autoResolutionMillis() + 999L) / 1_000L);
            setMessage(UiMessages.text("requestInput.messageTimed", seconds));
        } else {
            setMessage(UiMessages.text("requestInput.message"));
        }
        updateValidation();
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        ScrolledComposite scroll = new ScrolledComposite(area,
                SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData scrollData = new GridData(SWT.FILL, SWT.FILL, true, true);
        scrollData.widthHint = 760;
        scrollData.heightHint = Math.min(520, 190 + request.questions().size() * 150);
        scroll.setLayoutData(scrollData);
        scroll.setExpandHorizontal(true);
        scroll.setExpandVertical(true);

        Composite body = new Composite(scroll, SWT.NONE);
        body.setLayout(new GridLayout(1, false));
        for (Question question : request.questions()) {
            editors.add(new QuestionEditor(body, question));
        }
        scroll.setContent(body);
        scroll.setMinSize(body.computeSize(SWT.DEFAULT, SWT.DEFAULT));
        return area;
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        submitButton = createButton(parent, IDialogConstants.OK_ID,
                UiMessages.text("requestInput.submit"), true);
        createButton(parent, IDialogConstants.CANCEL_ID,
                UiMessages.text("requestInput.cancel"), false);
    }

    @Override
    protected void okPressed() {
        if (!allAnswered()) {
            setErrorMessage(UiMessages.text("requestInput.required"));
            return;
        }
        LinkedHashMap<String, List<String>> answers = new LinkedHashMap<>();
        for (QuestionEditor editor : editors) {
            answers.put(editor.question.id(), editor.answerValues());
        }
        response = RequestUserInputSupport.response(answers);
        super.okPressed();
        if (replyConsumer != null) replyConsumer.accept(response);
    }

    @Override
    protected void cancelPressed() {
        response = RequestUserInputSupport.emptyResponse();
        super.cancelPressed();
    }

    Map<String, Object> response() {
        return response;
    }

    private boolean allAnswered() {
        return !editors.isEmpty() && editors.stream().allMatch(QuestionEditor::answered);
    }

    private void updateValidation() {
        if (submitButton == null || submitButton.isDisposed()) {
            return;
        }
        boolean valid = allAnswered();
        submitButton.setEnabled(valid);
        if (valid) {
            setErrorMessage(null);
        }
    }

    private final class QuestionEditor {
        private final Question question;
        private final List<Button> optionButtons = new ArrayList<>();
        private Button otherButton;
        private Text answerText;

        QuestionEditor(Composite parent, Question question) {
            this.question = question;
            createControls(parent);
        }

        private void createControls(Composite parent) {
            Group group = new Group(parent, SWT.NONE);
            group.setText(question.header());
            group.setLayout(new GridLayout(1, false));
            group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

            Label questionLabel = new Label(group, SWT.WRAP);
            questionLabel.setText(question.question());
            GridData questionData = new GridData(SWT.FILL, SWT.TOP, true, false);
            questionData.widthHint = 700;
            questionLabel.setLayoutData(questionData);

            if (!question.options().isEmpty()) {
                for (Option option : question.options()) {
                    Button choice = new Button(group, SWT.RADIO | SWT.WRAP);
                    choice.setText(option.label());
                    choice.setData(option.label());
                    choice.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
                    choice.addListener(SWT.Selection, event -> selectionChanged());
                    optionButtons.add(choice);
                    if (!option.description().isBlank()) {
                        Label description = new Label(group, SWT.WRAP);
                        description.setText(option.description());
                        GridData descriptionData = new GridData(SWT.FILL, SWT.TOP, true, false);
                        descriptionData.horizontalIndent = 24;
                        descriptionData.widthHint = 670;
                        description.setLayoutData(descriptionData);
                    }
                }
                if (question.otherAllowed()) {
                    otherButton = new Button(group, SWT.RADIO);
                    otherButton.setText(UiMessages.text("requestInput.other"));
                    otherButton.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
                    otherButton.addListener(SWT.Selection, event -> selectionChanged());
                    answerText = createAnswerText(group, question.secret(), true);
                    answerText.setEnabled(false);
                }
            } else {
                answerText = createAnswerText(group, question.secret(), false);
            }
        }

        private Text createAnswerText(Composite parent, boolean secret, boolean indented) {
            int style = SWT.BORDER;
            if (secret) {
                style |= SWT.SINGLE | SWT.PASSWORD;
            } else {
                style |= SWT.MULTI | SWT.WRAP | SWT.V_SCROLL;
            }
            Text text = new Text(parent, style);
            GridData data = new GridData(SWT.FILL, SWT.TOP, true, false);
            data.heightHint = secret ? SWT.DEFAULT : 72;
            data.widthHint = indented ? 660 : 700;
            data.horizontalIndent = indented ? 24 : 0;
            text.setLayoutData(data);
            ModifyListener listener = event -> updateValidation();
            text.addModifyListener(listener);
            return text;
        }

        private void selectionChanged() {
            if (otherButton != null && answerText != null) {
                answerText.setEnabled(otherButton.getSelection());
                if (otherButton.getSelection()) {
                    answerText.setFocus();
                }
            }
            updateValidation();
        }

        boolean answered() {
            for (Button option : optionButtons) {
                if (option.getSelection()) {
                    return true;
                }
            }
            if (otherButton != null && otherButton.getSelection()) {
                return answerText != null && !answerText.getText().isBlank();
            }
            return question.options().isEmpty()
                    && answerText != null
                    && !answerText.getText().isBlank();
        }

        List<String> answerValues() {
            for (Button option : optionButtons) {
                if (option.getSelection()) {
                    return List.of(String.valueOf(option.getData()));
                }
            }
            if (answerText != null && !answerText.getText().isBlank()) {
                return List.of(RequestUserInputSupport.freeFormAnswer(answerText.getText()));
            }
            return List.of();
        }
    }
}
