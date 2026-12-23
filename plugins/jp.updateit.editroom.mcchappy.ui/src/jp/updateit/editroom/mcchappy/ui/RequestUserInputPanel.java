package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.ModifyListener;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;

import jp.updateit.editroom.mcchappy.ui.RequestUserInputSupport.Option;
import jp.updateit.editroom.mcchappy.ui.RequestUserInputSupport.Question;
import jp.updateit.editroom.mcchappy.ui.RequestUserInputSupport.Request;

/** Inline step-based structured question UI shown in place of the normal prompt section. */
final class RequestUserInputPanel extends Composite {
    private final Consumer<Map<String, Object>> completion;
    private final SwtUiScheduler uiScheduler;
    private final Label title;
    private final Label message;
    private final Label stepLabel;
    private final Composite body;
    private final Label validation;
    private final Button previousButton;
    private final Button nextButton;
    private final Button submitButton;
    private final LinkedHashMap<String, List<String>> answers = new LinkedHashMap<>();

    private Request request;
    private QuestionEditor editor;
    private int stepIndex;
    private int stepGeneration;
    private boolean validationRequested;

    RequestUserInputPanel(Composite parent, Consumer<Map<String, Object>> completion) {
        super(parent, SWT.BORDER);
        this.completion = completion == null ? ignored -> { } : completion;
        this.uiScheduler = new SwtUiScheduler(getDisplay(), () -> !isDisposed());
        GridLayout panelLayout = new GridLayout(1, false);
        panelLayout.marginWidth = 12;
        panelLayout.marginHeight = 10;
        panelLayout.verticalSpacing = 8;
        setLayout(panelLayout);

        Composite heading = new Composite(this, SWT.NONE);
        heading.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        GridLayout headingLayout = new GridLayout(2, false);
        headingLayout.marginWidth = 0;
        headingLayout.marginHeight = 0;
        heading.setLayout(headingLayout);

        title = new Label(heading, SWT.NONE);
        title.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        UiMessages.bindText(title, "requestInput.title");
        title.setFont(JFaceResources.getFontRegistry().getBold(JFaceResources.DEFAULT_FONT));

        stepLabel = new Label(heading, SWT.NONE);
        stepLabel.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));

        message = new Label(this, SWT.WRAP);
        message.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        Label separator = new Label(this, SWT.SEPARATOR | SWT.HORIZONTAL);
        separator.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        body = new Composite(this, SWT.NONE);
        body.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        GridLayout bodyLayout = new GridLayout(1, false);
        bodyLayout.marginWidth = 0;
        bodyLayout.marginHeight = 0;
        body.setLayout(bodyLayout);

        validation = new Label(this, SWT.WRAP);
        GridData validationData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        validationData.exclude = true;
        validation.setLayoutData(validationData);
        validation.setVisible(false);

        Composite actions = new Composite(this, SWT.NONE);
        actions.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        actions.setLayout(new GridLayout(6, false));

        previousButton = new Button(actions, SWT.PUSH);
        UiMessages.bindText(previousButton, "requestInput.previous");
        UiMessages.bindToolTip(previousButton, "requestInput.previous.tooltip");
        previousButton.addListener(SWT.Selection, event -> moveStep(-1));
        installKeyboardSupport(previousButton);

        nextButton = new Button(actions, SWT.PUSH);
        UiMessages.bindText(nextButton, "requestInput.next");
        UiMessages.bindToolTip(nextButton, "requestInput.next.tooltip");
        nextButton.addListener(SWT.Selection, event -> moveStep(1));
        installKeyboardSupport(nextButton);

        Label spacer = new Label(actions, SWT.NONE);
        spacer.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        Button cancel = new Button(actions, SWT.PUSH);
        UiMessages.bindText(cancel, "requestInput.cancel");
        cancel.addListener(SWT.Selection,
                event -> finish(RequestUserInputSupport.emptyResponse()));
        installKeyboardSupport(cancel);

        submitButton = new Button(actions, SWT.PUSH);
        UiMessages.bindText(submitButton, "requestInput.submit");
        submitButton.addListener(SWT.Selection, event -> submit());
        submitButton.setEnabled(false);
        installKeyboardSupport(submitButton);

        Label trailingSpacer = new Label(actions, SWT.NONE);
        trailingSpacer.setLayoutData(new GridData(0, 0));
    }

    void showRequest(Request request) {
        this.request = request;
        answers.clear();
        validationRequested = false;
        stepIndex = 0;
        stepGeneration++;
        if (!request.blocking()) {
            message.setText(UiMessages.text("requestInput.messageNonBlocking"));
        } else if (request.autoResolutionMillis() > 0L) {
            long seconds = Math.max(1L, (request.autoResolutionMillis() + 999L) / 1_000L);
            message.setText(UiMessages.text("requestInput.messageTimed", seconds));
        } else {
            message.setText(UiMessages.text("requestInput.message"));
        }
        showStep(0);
    }

    void clearRequest() {
        stepGeneration++;
        validationRequested = false;
        request = null;
        editor = null;
        answers.clear();
        disposeBodyChildren();
        message.setText("");
        stepLabel.setText("");
        validation.setText("");
        GridData validationData = (GridData) validation.getLayoutData();
        validationData.exclude = true;
        validation.setVisible(false);
        previousButton.setEnabled(false);
        nextButton.setEnabled(false);
        submitButton.setEnabled(false);
        body.layout(true, true);
        layout(true, true);
    }

    private void showStep(int requestedIndex) {
        if (request == null || request.questions().isEmpty() || isDisposed()) {
            return;
        }
        stepGeneration++;
        stepIndex = Math.max(0, Math.min(requestedIndex, request.questions().size() - 1));
        validationRequested = false;
        // Restoring a saved Text value fires Modify synchronously. Until the
        // new editor is ready, validation must not refer to the disposed one.
        editor = null;
        disposeBodyChildren();
        Question question = request.questions().get(stepIndex);
        editor = new QuestionEditor(body, question, answers.get(question.id()));
        stepLabel.setText(UiMessages.text("requestInput.step", stepIndex + 1, request.questions().size()));
        previousButton.setEnabled(stepIndex > 0);
        updateValidation();
        body.layout(true, true);
        layout(true, true);
        getParent().layout(true, true);
        editor.focus();
    }

    private void disposeBodyChildren() {
        for (Control child : body.getChildren()) {
            child.dispose();
        }
    }

    private void moveStep(int delta) {
        if (request == null || editor == null) {
            return;
        }
        if (delta > 0 && !editor.answered()) {
            validationRequested = true;
            updateValidation();
            return;
        }
        captureCurrentAnswer();
        int target = stepIndex + delta;
        if (target >= 0 && target < request.questions().size()) {
            showStep(target);
        }
    }

    private void autoAdvanceFrom(int generation, int sourceStep) {
        if (request == null || generation != stepGeneration || sourceStep != stepIndex
                || editor == null || !editor.answered()) {
            return;
        }
        captureCurrentAnswer();
        if (stepIndex < request.questions().size() - 1) {
            showStep(stepIndex + 1);
        } else {
            updateValidation();
        }
    }

    private void captureCurrentAnswer() {
        if (editor == null) {
            return;
        }
        List<String> values = editor.answerValues();
        if (values.isEmpty()) {
            answers.remove(editor.question.id());
        } else {
            answers.put(editor.question.id(), values);
        }
    }

    private void submit() {
        captureCurrentAnswer();
        if (!allAnswered()) {
            validationRequested = true;
            updateValidation();
            return;
        }
        LinkedHashMap<String, List<String>> ordered = new LinkedHashMap<>();
        for (Question question : request.questions()) {
            ordered.put(question.id(), answers.get(question.id()));
        }
        finish(RequestUserInputSupport.response(ordered));
    }

    private void finish(Map<String, Object> response) {
        completion.accept(response == null ? RequestUserInputSupport.emptyResponse() : response);
    }

    private boolean allAnswered() {
        if (request == null || request.questions().isEmpty()) {
            return false;
        }
        for (Question question : request.questions()) {
            List<String> values = answers.get(question.id());
            if (values == null || values.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private void updateValidation() {
        if (request == null || editor == null) {
            return;
        }
        captureCurrentAnswer();
        boolean currentAnswered = editor.answered();
        updateNavigationButtons();
        boolean showValidation = validationRequested && !currentAnswered;
        GridData data = (GridData) validation.getLayoutData();
        data.exclude = !showValidation;
        validation.setVisible(showValidation);
        validation.setText(showValidation ? UiMessages.text("requestInput.required") : "");
        validation.getParent().layout(true, true);
    }

    private void updateNavigationButtons() {
        if (request == null || editor == null) {
            nextButton.setEnabled(false);
            submitButton.setEnabled(false);
            return;
        }
        boolean last = stepIndex == request.questions().size() - 1;
        GridData nextData = (GridData) nextButton.getLayoutData();
        if (nextData == null) {
            nextData = new GridData(SWT.LEFT, SWT.CENTER, false, false);
            nextButton.setLayoutData(nextData);
        }
        nextData.exclude = last;
        nextButton.setVisible(!last);
        nextButton.setEnabled(!last && editor.answered());

        GridData submitData = (GridData) submitButton.getLayoutData();
        if (submitData == null) {
            submitData = new GridData(SWT.RIGHT, SWT.CENTER, false, false);
            submitButton.setLayoutData(submitData);
        }
        submitData.exclude = !last;
        submitButton.setVisible(last);
        submitButton.setEnabled(last && allAnsweredIncludingCurrent());
    }

    private boolean allAnsweredIncludingCurrent() {
        captureCurrentAnswer();
        return allAnswered();
    }

    private void installKeyboardSupport(Control control) {
        control.addListener(SWT.KeyDown, event -> {
            if (event.keyCode == SWT.ESC) {
                finish(RequestUserInputSupport.emptyResponse());
                event.doit = false;
                return;
            }
            if (event.keyCode == SWT.ARROW_LEFT && (event.stateMask & SWT.ALT) != 0) {
                moveStep(-1);
                event.doit = false;
                return;
            }
            if (event.keyCode == SWT.ARROW_RIGHT && (event.stateMask & SWT.ALT) != 0) {
                moveStep(1);
                event.doit = false;
                return;
            }
            if (event.keyCode == SWT.CR && (event.stateMask & SWT.MOD1) != 0) {
                submit();
                event.doit = false;
            }
        });
    }

    private final class QuestionEditor {
        private final Question question;
        private final List<Button> optionButtons = new ArrayList<>();
        private Button otherButton;
        private Text answerText;

        QuestionEditor(Composite parent, Question question, List<String> savedAnswer) {
            this.question = question;
            createControls(parent, savedAnswer == null ? List.of() : savedAnswer);
        }

        private void createControls(Composite parent, List<String> savedAnswer) {
            Group group = new Group(parent, SWT.NONE);
            group.setText(question.header());
            GridLayout groupLayout = new GridLayout(1, false);
            groupLayout.marginWidth = 10;
            groupLayout.marginHeight = 8;
            groupLayout.verticalSpacing = 6;
            group.setLayout(groupLayout);
            group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

            Label questionLabel = new Label(group, SWT.WRAP);
            questionLabel.setText(question.question());
            questionLabel.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

            String saved = savedAnswer.isEmpty() ? "" : savedAnswer.get(0);
            if (!question.options().isEmpty()) {
                for (Option option : question.options()) {
                    Button choice = new Button(group, SWT.RADIO | SWT.WRAP);
                    choice.setText(option.label());
                    choice.setData(option.label());
                    choice.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
                    choice.setSelection(option.label().equals(saved));
                    choice.addListener(SWT.Selection, event -> selectionChanged(choice));
                    installKeyboardSupport(choice);
                    optionButtons.add(choice);
                    if (!option.description().isBlank()) {
                        Label description = new Label(group, SWT.WRAP);
                        description.setText(option.description());
                        GridData descriptionData = new GridData(SWT.FILL, SWT.TOP, true, false);
                        descriptionData.horizontalIndent = 24;
                        description.setLayoutData(descriptionData);
                    }
                }
                if (question.otherAllowed()) {
                    otherButton = new Button(group, SWT.RADIO);
                    UiMessages.bindText(otherButton, "requestInput.other");
                    otherButton.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
                    boolean savedOther = RequestUserInputSupport.isFreeFormAnswer(saved);
                    otherButton.setSelection(savedOther);
                    otherButton.addListener(SWT.Selection, event -> selectionChanged(otherButton));
                    installKeyboardSupport(otherButton);
                    answerText = createAnswerText(group, question.secret(), true);
                    answerText.setEnabled(savedOther);
                    if (savedOther) {
                        answerText.setText(RequestUserInputSupport.freeFormValue(saved));
                    }
                }
            } else {
                answerText = createAnswerText(group, question.secret(), false);
                if (RequestUserInputSupport.isFreeFormAnswer(saved)) {
                    answerText.setText(RequestUserInputSupport.freeFormValue(saved));
                }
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
            data.heightHint = secret ? SWT.DEFAULT : 64;
            data.horizontalIndent = indented ? 24 : 0;
            text.setLayoutData(data);
            ModifyListener listener = event -> updateValidation();
            text.addModifyListener(listener);
            installKeyboardSupport(text);
            return text;
        }

        private void selectionChanged(Button source) {
            if (!source.getSelection()) {
                return;
            }
            if (otherButton != null && answerText != null) {
                answerText.setEnabled(otherButton.getSelection());
                if (otherButton.getSelection()) {
                    answerText.setFocus();
                }
            }
            validationRequested = false;
            updateValidation();
            if (source != otherButton && RequestUserInputSupport.shouldAutoAdvanceOption(String.valueOf(source.getData()))
                    && request != null && stepIndex < request.questions().size() - 1) {
                int generation = ++stepGeneration;
                int sourceStep = stepIndex;
                uiScheduler.async(() -> autoAdvanceFrom(generation, sourceStep), () -> { });
            }
        }

        private void focus() {
            for (Button option : optionButtons) {
                if (option.getSelection()) {
                    option.setFocus();
                    return;
                }
            }
            if (otherButton != null && otherButton.getSelection()) {
                if (answerText != null) {
                    answerText.setFocus();
                }
                return;
            }
            if (!optionButtons.isEmpty()) {
                optionButtons.get(0).setFocus();
            } else if (answerText != null) {
                answerText.setFocus();
            }
        }

        private boolean answered() {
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

        private List<String> answerValues() {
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
