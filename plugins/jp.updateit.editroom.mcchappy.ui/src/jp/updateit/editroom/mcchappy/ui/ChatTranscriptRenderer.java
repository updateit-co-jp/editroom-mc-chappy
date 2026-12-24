package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.regex.Pattern;

import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.ScrollBar;

import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.TurnFileChanges;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Message;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Role;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.TurnTranscript;
import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.Cell;
import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.CodeRange;
import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.FileLink;
import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.Rendered;
import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.Table;
import jp.updateit.editroom.mcchappy.ui.TurnActivityTracker.SectionSummary;
import jp.updateit.editroom.mcchappy.ui.TurnActivityTracker.Snapshot;

/** Renders conversation messages with high-contrast role and code styling. */
final class ChatTranscriptRenderer implements AutoCloseable {
    private static final int USER_INDENT = 56;
    private static final int ASSISTANT_INDENT = 16;
    private static final int MAX_TRANSCRIPT_CHARS = 16_000;
    private static final int TARGET_TRANSCRIPT_CHARS = 10_000;
    private static final int HISTORY_RENDER_BUDGET = 12_000;
    private static final int HISTORY_MESSAGE_LIMIT = 30;
    private static final int HISTORY_TURN_LIMIT = 16;
    private static final int MIN_TARGET_TRANSCRIPT_LINES = 80;
    private static final int MAX_TARGET_TRANSCRIPT_LINES = 240;
    private static final int MIN_MAX_TRANSCRIPT_LINES = 112;
    private static final int MAX_MAX_TRANSCRIPT_LINES = 320;
    private static final int TARGET_VIEWPORT_MULTIPLIER = 4;
    private static final int MAX_VIEWPORT_MULTIPLIER = 6;
    private static final int MESSAGE_HEAD_CHARS = 3_000;
    private static final int MESSAGE_TAIL_CHARS = 5_000;
    /** Messages longer than this are shown compacted in the normal (non conversation-only) view. */
    static final int MESSAGE_DISPLAY_CHARS = MESSAGE_HEAD_CHARS + MESSAGE_TAIL_CHARS;
    private static final int ACTIVITY_HEAD_CHARS = 1_000;
    private static final int ACTIVITY_TAIL_CHARS = 3_000;
    private static final int STREAM_HEAD_CHARS = 2_000;
    private static final int STREAM_TAIL_CHARS = 4_000;
    private static final int TRIM_CHECK_INTERVAL_CHARS = 2_048;
    private static final int MAX_RETAINED_ACTIVITY_DETAILS = 6;
    private static final int DEFAULT_ACTIVITY_ROWS = 16;
    /** Safety cap for the conversation-only full history view (user input and answers only). */
    private static final long CONVERSATION_RENDER_BUDGET = 4_000_000L;
    private static final Pattern LINE_DELIMITER = Pattern.compile("\\r\\n|[\\r\\n]");

    // The native adapter owns widget offsets. Expose only stable block identities,
    // original text and actions to other renderers, never StyledText offsets.
    private long displayEpoch;
    private boolean displayOnlyUpdate;

    boolean isDisplayOnlyUpdate() {
        return displayOnlyUpdate;
    }
    private static final java.util.concurrent.atomic.AtomicLong BLOCK_IDS =
            new java.util.concurrent.atomic.AtomicLong();

    Font codeFont() {
        return codeFont;
    }

    long displayEpoch() {
        return displayEpoch;
    }

    void openDisplayFile(FileLink link) {
        fileLinkHandler.accept(link);
    }

    void reachedLatest() {
        setOutputPending(false);
    }

    TranscriptDisplay displayPage(int endExclusive, int limit) {
        // Compact mode interleaves activities and file summaries in widget order.
        java.util.NavigableMap<Integer, Object> blocks = new java.util.TreeMap<>();
        int historyRows = leadingOmissionLength > 0 ? 1 : 0;
        if (!conversationOnly) {
            for (var block : activityBlocks) if (block.length > 0) blocks.put(block.start, block);
            for (var block : fileChangeBlocks.values()) {
                if (block.length > 0 && block.insertions.isEmpty()) blocks.put(block.start, block);
            }
        }
        int total = historyRows + blocks.size() + messageBlocks.size();
        int end = endExclusive <= 0 ? total : Math.min(total, endExclusive);
        int start = Math.max(0, end - Math.max(1, limit));
        List<TranscriptDisplay.Row> rows = new ArrayList<>();
        if (historyRows == 1 && start == 0) {
            List<TranscriptDisplay.Action> actions = new ArrayList<>();
            addDisplayActions(actions, 0, leadingOmissionLength);
            rows.add(new TranscriptDisplay.Row(0, "history", UiMessages.text("view.history.omitted"),
                    "", false, false, actions));
        }
        if (conversationOnly) {
            // The notice, when present, consumes one row but no message index.
            // Map only [start, end) into the potentially very large history.
            for (int index = Math.max(start, historyRows); index < end; index++) {
                int i = index - historyRows;
                Integer next = i + 1 < messageBlocks.size() ? messageBlocks.get(i + 1).start : null;
                rows.add(displayMessage(messageBlocks.get(i), next));
            }
            return new TranscriptDisplay(displayEpoch, start, total, rows);
        }
        for (var message : messageBlocks) blocks.put(message.start, message);
        int index = historyRows;
        for (var entry : blocks.entrySet()) {
            if (index >= end) break;
            if (index++ < start) continue;
            Object block = entry.getValue();
            int offset = entry.getKey();
            if (block instanceof MessageBlock message) {
                rows.add(displayMessage(message, blocks.higherKey(offset)));
                continue;
            }
            List<TranscriptDisplay.Action> actions = new ArrayList<>();
            if (block instanceof ActivityBlock activity) {
                String full = text.getText(offset, offset + activity.length - 1);
                int prefixEnd = Math.min(full.length(), activity.headerLength);
                for (var range : activity.headerActions) {
                    int first = range.start();
                    prefixEnd = Math.min(prefixEnd, first);
                    String label = full.substring(first, first + range.length()).strip();
                    Boolean expanded = switch (range.action()) {
                        case TOGGLE_DETAILS -> activity.expanded;
                        case TOGGLE_ALL_ROWS -> activity.showAllSections;
                        case TOGGLE_SECTION -> null; // section toggles are handled below
                    };
                    actions.add(new TranscriptDisplay.Action(label, label,
                            () -> toggleActivityHit(new ActivityHit(activity, range.action(), null)), expanded));
                }
                for (var section : activity.sectionLayouts) {
                    if (!section.expandable()) continue;
                    int newline = full.indexOf('\n', section.offset());
                    String label = full.substring(section.offset(), newline < 0 ? full.length() : newline);
                    actions.add(new TranscriptDisplay.Action(label, label,
                            () -> toggleActivityHit(new ActivityHit(activity, ActivityAction.TOGGLE_SECTION, section.id())),
                            activity.expandedSectionIds.contains(section.id())));
                }
                for (var ref : renderedFileLinks) {
                    if (ref.start < offset || ref.start >= offset + activity.length) continue;
                    actions.add(new TranscriptDisplay.Action(ref.link.target(), ref.link.target(),
                            () -> fileLinkHandler.accept(ref.link)));
                }
                rows.add(new TranscriptDisplay.Row(activity.id, "activity", full.substring(0, prefixEnd).strip(),
                        full.substring(Math.min(full.length(), activity.headerLength)).strip(), false, false, actions));
            } else if (block instanceof FileChangeBlock files) {
                addDisplayActions(actions, offset, offset + files.length);
                boolean compact = actions.stream().anyMatch(a -> a.invoke() instanceof ChangedFilesList.InlineButton);
                rows.add(new TranscriptDisplay.Row(files.id, "changes", compact
                        ? UiMessages.text("view.changes.compactTitle")
                        : UiMessages.text("view.changes.historyTitle", files.files.files().size()),
                        actions.size() <= 1 ? files.files.summary() : "", false, false, actions, files.box));
            }
        }
        return new TranscriptDisplay(displayEpoch, start, total, rows);
    }

    private TranscriptDisplay.Row displayMessage(MessageBlock message, Integer next) {
        List<TranscriptDisplay.Action> actions = new ArrayList<>();
        if (isCopyableMessage(message.role, message.label)) {
            actions.add(new TranscriptDisplay.Action(UiMessages.text("view.transcript.copyMessage"),
                    "copyMessage", new TranscriptDisplay.CopyAction(() -> copyToClipboard(messageText(message)))));
            actions.add(new TranscriptDisplay.Action(UiMessages.text("view.transcript.copyConversation"),
                    "copyConversation", new TranscriptDisplay.CopyAction(() -> copyToClipboard(conversationText()))));
        }
        addDisplayActions(actions, message.start, next);
        boolean complete = message != streamingMessageBlock;
        String body = complete ? messageText(message) : (streamingSource.truncated()
                ? streamingSource.progressText() : streamingSource.viewText());
        return new TranscriptDisplay.Row(message.id, message.role.name().toLowerCase(java.util.Locale.ROOT),
                message.label, body, complete && !message.literal, isCopyableMessage(message.role, message.label), actions, message.fileBox);
    }

    private void addDisplayActions(List<TranscriptDisplay.Action> result, int start, Integer end) {
        for (var action : textActions) {
            if (action.start >= start && (end == null || action.start < end)) {
                result.add(new TranscriptDisplay.Action(action.label, action.tooltip, action.run));
            }
        }
    }

    private final StyledText text;
    private final Display display;
    private final SwtUiScheduler uiScheduler;
    private final List<Color> ownedColors = new ArrayList<>();
    private final List<ActivityBlock> activityBlocks = new ArrayList<>();
    private final List<MessageBlock> messageBlocks = new ArrayList<>();
    private final List<RenderedFileLink> renderedFileLinks = new ArrayList<>();
    private final List<TextAction> textActions = new ArrayList<>();
    private Consumer<String> historyDetailsHandler = ignored -> { };
    /** Where each rendered request starts, so the omission notice can name the last request it hides. */
    private final ArrayList<TurnAnchor> turnAnchors = new ArrayList<>();
    private String omittedTurnId;
    private Consumer<RequestUserInputSupport.Request> questionReplyHandler = ignored -> { };
    private boolean awaitingInput;
    record ChangedFileAction(String marker, String label, String tooltip, Runnable compare, Runnable reveal,
            Path resolved, Path cwd, ChangedFilesList.ProjectPath projectPath, boolean absolutePathKnown) {
        ChangedFileAction(String marker, String label, String tooltip, Runnable compare, Runnable reveal,
                Path resolved, Path cwd, ChangedFilesList.ProjectPath projectPath) {
            this(marker, label, tooltip, compare, reveal, resolved, cwd, projectPath, cwd != null && cwd.isAbsolute());
        }

        ChangedFileAction(String marker, String label, String tooltip, Runnable compare, Runnable reveal,
                Path resolved, Path cwd) {
            this(marker, label, tooltip, compare, reveal, resolved, cwd, null);
        }

        ChangedFileAction(String marker, String label, String tooltip, Runnable compare, Runnable reveal) {
            this(marker, label, tooltip, compare, reveal, null, null, null);
        }
    }
    private PreferenceConstants.ChangedFilePath changedFilePath = PreferenceConstants.ChangedFilePath.DUPLICATES;
    private MessageBlock pendingAnswer;
    private BiFunction<String, FileChangeRecord, List<ChangedFileAction>> changedFileActions =
            (turn, files) -> List.of();
    private final Set<String> renderedChangeItems = new LinkedHashSet<>();
    private final Map<String, FileChangeBlock> fileChangeBlocks = new LinkedHashMap<>();
    private Runnable allChangesHandler = () -> { };

    private BiFunction<String, FileChangeRecord, FileChangeRecord> turnChangesProvider = (turn, files) -> files;
    private BiFunction<String, FileChangeRecord, Runnable> turnChangesHandler;

    void setTurnChangesProvider(BiFunction<String, FileChangeRecord, FileChangeRecord> provider,
            BiFunction<String, FileChangeRecord, Runnable> handler) {
        turnChangesProvider = provider == null ? (turn, files) -> files : provider;
        turnChangesHandler = handler;
    }

    void setChangedFileActions(BiFunction<String, FileChangeRecord, List<ChangedFileAction>> provider,
            Runnable allChanges) {
        changedFileActions = provider == null ? (turn, files) -> List.of() : provider;
        allChangesHandler = allChanges == null ? () -> { } : allChanges;
    }


    private final Consumer<FileLink> fileLinkHandler;
    private final boolean fileLinksEnabled;

    boolean fileLinksEnabled() { return fileLinksEnabled; }
    private final Function<String, String> activityDetailProvider;
    private final Listener transcriptClickListener = this::handleActivityClick;
    private final Listener fileLinkMouseMoveListener = this::handleFileLinkMouseMove;
    private final Listener fileLinkDoubleClickListener = this::handleFileLinkDoubleClick;
    private final Listener userNavigationListener = this::handleUserNavigation;
    private final Listener tableResizeListener = event -> layoutTables();
    private final List<RenderedTable> renderedTables = new ArrayList<>();
    private boolean layingOutTables;
    private final Listener scrollBarSelectionListener = this::handleScrollBarSelection;
    private final Listener scrollStateFilter = this::filterScrollEvent;
    private final Listener disposeScrollStateFilter = event -> removeScrollStateFilter();
    private Font chatFont;
    private Font codeFont;
    private boolean ownsChatFont;
    private boolean ownsCodeFont;
    private Color foreground;
    private Color codeForeground;
    private Color codeLink;
    private Color transcriptBackground;
    private Color selectionBackground;
    private Color userBackground;
    private Color planBackground;
    private Color auxiliaryBackground;
    private Color codeBackground;
    private Color borderColor;
    private Color assistantHeader;
    private Color userHeader;
    private Color planHeader;
    private Color auxiliaryHeader;

    private Role streamingRole;
    private int streamingBlockStart = -1;
    private int streamingBodyStart = -1;
    private int streamingBodyLength;
    private final BoundedTextBuffer streamingSource = new BoundedTextBuffer(
            STREAM_HEAD_CHARS, STREAM_TAIL_CHARS);
    private boolean streamingDisplaySuspended;
    private int leadingOmissionLength;
    private ActivityBlock activeActivity;
    private MessageBlock streamingMessageBlock;
    private boolean autoScrollEnabled = true;
    private boolean programmaticScroll;
    private boolean scrollStateRepairLogged;
    private String lastTextReplacement = "initial render";
    private boolean outputPending;
    private volatile boolean tailStateSyncScheduled;
    private volatile boolean closed;
    private int lastTrimCheckCharCount;
    private String hoverTooltip;
    private boolean hoverHandCursor;
    private Consumer<Boolean> outputPendingListener = ignored -> { };
    /** Shows only user input and Codex answers, without activity or history compaction. */
    private boolean conversationOnly;

    ChatTranscriptRenderer(StyledText text, String encodedFontData, CodexPalette palette) {
        this(text, encodedFontData, palette, null, null);
    }

    ChatTranscriptRenderer(StyledText text, String encodedFontData, CodexPalette palette,
            Consumer<FileLink> fileLinkHandler) {
        this(text, encodedFontData, palette, fileLinkHandler, null);
    }

    ChatTranscriptRenderer(StyledText text, String encodedFontData, CodexPalette palette,
            Consumer<FileLink> fileLinkHandler,
            Function<String, String> activityDetailProvider) {
        if (text == null) {
            throw new IllegalArgumentException("text must not be null");
        }
        this.text = text;
        this.display = text.getDisplay();
        this.uiScheduler = new SwtUiScheduler(display, () -> !closed);
        this.fileLinksEnabled = fileLinkHandler != null;
        this.fileLinkHandler = fileLinkHandler == null ? ignored -> { } : fileLinkHandler;
        this.activityDetailProvider = activityDetailProvider == null ? ignored -> "" : activityDetailProvider;
        text.setMargins(16, 14, 16, 14);
        createThemeColors(palette == null ? CodexPalette.forBackground(text.getBackground().getRGB()) : palette);
        applyFont(encodedFontData);
        text.addListener(SWT.MouseDown, transcriptClickListener);
        text.addListener(SWT.MouseDoubleClick, fileLinkDoubleClickListener);
        text.addListener(SWT.MouseMove, fileLinkMouseMoveListener);
        text.addListener(SWT.MouseWheel, userNavigationListener);
        text.addListener(SWT.KeyDown, userNavigationListener);
        text.addListener(SWT.Resize, tableResizeListener);
        ScrollBar verticalBar = text.getVerticalBar();
        if (verticalBar != null) {
            verticalBar.addListener(SWT.Selection, scrollBarSelectionListener);
        }
        display.addFilter(SWT.MouseMove, scrollStateFilter);
        display.addFilter(SWT.MouseWheel, scrollStateFilter);
        text.addListener(SWT.Dispose, disposeScrollStateFilter);
    }

    void setHistoryDetailsHandler(Runnable handler) {
        historyDetailsHandler = handler == null ? ignored -> { } : ignored -> handler.run();
    }

    /** The handler receives the newest request hidden by the notice, or null when it is unknown. */
    void setHistoryTurnHandler(Consumer<String> handler) {
        historyDetailsHandler = handler == null ? ignored -> { } : handler;
    }

    void setQuestionReplyHandler(Consumer<RequestUserInputSupport.Request> handler) {
        questionReplyHandler = handler == null ? ignored -> { } : handler;
    }

    void setAwaitingInput(boolean waiting) {
        if (awaitingInput == waiting) return;
        awaitingInput = waiting;
        if (activeActivity != null) renderActivityHeader(activeActivity, false);
    }

    void setAutoScrollEnabled(boolean enabled) {
        autoScrollEnabled = enabled;
        if (enabled) {
            jumpToLatest();
        }
    }

    boolean isAutoScrollEnabled() {
        return autoScrollEnabled;
    }

    /** Takes effect on the next render; callers re-render the transcript after switching. */
    void setConversationOnly(boolean enabled) {
        conversationOnly = enabled;
    }

    boolean isConversationOnly() {
        return conversationOnly;
    }

    static boolean isConversationRole(Role role) {
        return role == Role.USER || role == Role.ASSISTANT || role == Role.PLAN;
    }

    private boolean hidden(Role role) {
        return conversationOnly && !isConversationRole(role);
    }

    void setOutputPendingListener(Consumer<Boolean> listener) {
        outputPendingListener = listener == null ? ignored -> { } : listener;
        outputPendingListener.accept(outputPending);
    }

    void jumpToLatest() {
        resumeStreamingDisplayIfPossible();
        setOutputPending(false);
        scrollToEnd();
    }

    private void resumeStreamingDisplayIfPossible() {
        if (streamingRole == null || !streamingDisplaySuspended) {
            return;
        }
        if (streamingSource.truncated()) {
            String progress = streamingSource.progressText();
            replaceStreamRange(streamingBodyStart, streamingBodyLength, progress);
            streamingBodyLength = progress.length();
            stylePlainBody(streamingRole, streamingBodyStart, streamingBodyLength);
            return;
        }
        replaceStreamingBody(false, false);
        streamingDisplaySuspended = false;
    }

    private void createThemeColors(CodexPalette palette) {
        disposeColors();
        foreground = own(palette.foreground());
        codeForeground = own(palette.codeForeground());
        codeLink = own(new RGB(130, 177, 255));
        transcriptBackground = own(palette.transcriptBackground());
        selectionBackground = own(palette.selectionBackground());
        userBackground = own(palette.userBackground());
        planBackground = own(palette.planBackground());
        auxiliaryBackground = own(palette.auxiliaryBackground());
        codeBackground = own(palette.codeBackground());
        borderColor = own(palette.border());
        assistantHeader = own(palette.assistantHeader());
        userHeader = own(palette.userHeader());
        planHeader = own(palette.planHeader());
        auxiliaryHeader = own(palette.auxiliaryHeader());

        text.setBackground(transcriptBackground);
        text.setForeground(foreground);
        text.setSelectionBackground(selectionBackground);
        text.setSelectionForeground(foreground);
    }

    void applyFont(String encodedFontData) {
        Font previousChatFont = chatFont;
        Font previousCodeFont = codeFont;
        boolean disposePreviousChatFont = ownsChatFont;
        boolean disposePreviousCodeFont = ownsCodeFont;

        Display display = text.getDisplay();
        FontData selected = decodeFont(encodedFontData);
        if (selected == null) {
            chatFont = JFaceResources.getDefaultFont();
            ownsChatFont = false;
        } else {
            chatFont = new Font(display, selected);
            ownsChatFont = true;
        }
        FontData chatData = chatFont.getFontData()[0];
        FontData codeData = JFaceResources.getTextFont().getFontData()[0];
        codeData.setHeight(chatData.getHeight());
        codeFont = new Font(display, codeData);
        ownsCodeFont = true;
        text.setFont(chatFont);

        StyleRange[] existing = text.getStyleRanges();
        for (StyleRange range : existing) {
            range.font = previousCodeFont != null && range.font == previousCodeFont ? codeFont : chatFont;
        }
        text.setStyleRanges(existing);
        for (RenderedTable table : renderedTables) measureTable(table);

        disposeFont(previousChatFont, disposePreviousChatFont);
        disposeFont(previousCodeFont, disposePreviousCodeFont);
    }

    void clear() {
        displayEpoch++;
        streamingRole = null;
        streamingBlockStart = -1;
        streamingBodyStart = -1;
        streamingBodyLength = 0;
        streamingSource.clear();
        streamingDisplaySuspended = false;
        leadingOmissionLength = 0;
        turnAnchors.clear();
        omittedTurnId = null;
        activityBlocks.clear();
        messageBlocks.clear();
        pendingAnswer = null;
        renderedFileLinks.clear();
        renderedTables.clear();
        textActions.clear();
        renderedChangeItems.clear();
        fileChangeBlocks.clear();
        awaitingInput = false;
        activeActivity = null;
        streamingMessageBlock = null;
        tailStateSyncScheduled = false;
        lastTrimCheckCharCount = 0;
        setOutputPending(false);
        updateHoverState(null, false);
        lastTextReplacement = "clear transcript";
        text.setText("");
    }

    void render(List<Message> messages) {
        clear();
        if (messages == null || messages.isEmpty()) {
            return;
        }
        int start = conversationOnly ? conversationMessageStart(messages) : historyMessageStart(messages);
        text.setRedraw(false);
        try {
            if (start > 0) {
                appendHistoryNotice();
            }
            for (int index = start; index < messages.size(); index++) {
                Message message = messages.get(index);
                if (message != null && !message.text().isBlank()) {
                    if (message.fileChange() != null) appendFileChanges(null, message.fileChange());
                    else appendMessage(message.role(), label(message.role()), message.text());
                }
            }
            trimTranscriptIfNeeded(true);
        } finally {
            text.setRedraw(true);
            repairScrollStateIfNeeded(null);
            if (autoScrollEnabled) {
                jumpToLatest();
            }
        }
    }

    void renderTurns(List<TurnTranscript> turns, ToLongFunction<String> timingLookup) {
        renderTurns(turns, timingLookup, Map.of());
    }

    void renderTurns(List<TurnTranscript> turns, ToLongFunction<String> timingLookup,
            Map<String, TurnActivityTracker.Archive> restored) {
        renderTurnsInternal(turns, timingLookup, null, null, false, restored);
    }

    /**
     * Rebuilds a running turn, keeping the live Thinking panel after each
     * already-received response. If thread/read has not yet included this turn,
     * append its locally submitted prompt after the earlier completed turns.
     */
    void renderTurnsWithActiveTurn(List<TurnTranscript> turns, ToLongFunction<String> timingLookup,
            String activeTurnId, String submittedPrompt) {
        renderTurnsWithActiveTurn(turns, timingLookup, activeTurnId, submittedPrompt, Map.of());
    }

    void renderTurnsWithActiveTurn(List<TurnTranscript> turns, ToLongFunction<String> timingLookup,
            String activeTurnId, String submittedPrompt, Map<String, TurnActivityTracker.Archive> saved) {
        renderTurnsInternal(turns, timingLookup, activeTurnId, submittedPrompt, true, saved);
    }

    private void renderTurnsInternal(List<TurnTranscript> turns, ToLongFunction<String> timingLookup,
            String activeTurnId, String submittedPrompt, boolean showLiveActivity,
            Map<String, TurnActivityTracker.Archive> restored) {
        clear();
        if ((turns == null || turns.isEmpty()) && !showLiveActivity) {
            return;
        }
        List<TurnTranscript> safeTurns = turns == null ? List.of() : turns;
        int start = conversationOnly ? conversationTurnStart(safeTurns) : historyTurnStart(safeTurns);
        boolean foundActiveTurn = false;
        text.setRedraw(false);
        try {
            if (start > 0) {
                omittedTurnId = renderedTurnId(safeTurns.get(start - 1));
                appendHistoryNotice();
            }
            for (int index = start; index < safeTurns.size(); index++) {
                pendingAnswer = null;
                TurnTranscript turn = safeTurns.get(index);
                if ("history-omitted".equals(turn.id())) {
                    if (leadingOmissionLength == 0) appendHistoryNotice();
                    continue;
                }
                String anchorId = renderedTurnId(turn);
                if (anchorId != null) turnAnchors.add(new TurnAnchor(text.getCharCount(), anchorId));
                boolean liveTurn = showLiveActivity && activeTurnId != null
                        && !activeTurnId.isBlank() && activeTurnId.equals(turn.id());
                foundActiveTurn |= liveTurn;
                if (liveTurn && turn.userMessages().isEmpty()) appendUser(submittedPrompt);
                if (liveTurn) beginActivity(0L, Snapshot.empty());
                long elapsed = timingLookup == null ? -1L : timingLookup.applyAsLong(turn.id());
                var saved = turn.id() == null ? null : restored.get(turn.id());
                boolean historyActivity = !liveTurn && (saved != null
                        || !turn.activityMessages().isEmpty() || elapsed >= 0L);
                // Do not group all user items before all replies: steering adds
                // user messages INSIDE a turn, after the question they answer.
                ArrayList<FileChangeRecord> turnFiles = new ArrayList<>();
                for (Message message : turn.conversationMessages()) {
                    if (message.fileChange() != null) { turnFiles.add(message.fileChange()); continue; }
                    if (historyActivity && message.role() != Role.USER) {
                        appendActivity(elapsed, turn.activityMessages(), saved);
                        historyActivity = false;
                    }
                    appendMessage(message.role(), label(message.role()), message.text());
                }
                if (historyActivity) appendActivity(elapsed, turn.activityMessages(), saved);
                if (!liveTurn) appendFileChanges(turn.id(), turnChangesProvider.apply(
                        turn.id(), TurnFileChanges.summarize(turnFiles)));
            }
            if (showLiveActivity && !foundActiveTurn) {
                // A new active turn may not be included in thread/read yet.
                appendUser(submittedPrompt);
                beginActivity(0L, Snapshot.empty());
            }
            trimTranscriptIfNeeded(true);
        } finally {
            text.setRedraw(true);
            repairScrollStateIfNeeded(null);
            if (autoScrollEnabled) {
                jumpToLatest();
            }
        }
    }

    void beginActivity(long elapsedMillis, Snapshot snapshot) {
        if (conversationOnly) {
            return;
        }
        finishStreaming();
        boolean followTail = shouldFollowTail();
        appendSeparator();
        ActivityBlock block = new ActivityBlock(text.getCharCount(), elapsedMillis,
                snapshot == null ? Snapshot.empty() : snapshot);
        activityBlocks.add(block);
        activeActivity = block;
        renderActivity(block, followTail);
        if (!followTail) {
            setOutputPending(true);
        }
    }

    void updateActivity(long elapsedMillis, Snapshot snapshot) {
        if (conversationOnly) {
            return;
        }
        if (activeActivity == null) {
            beginActivity(elapsedMillis, snapshot);
            return;
        }
        String previousElapsed = formatElapsed(activeActivity.elapsedMillis);
        long previousRevision = activeActivity.snapshot.revision();
        int previousCount = activeActivity.snapshot.sections().size();
        boolean wasExpanded = activeActivity.expanded;
        activeActivity.elapsedMillis = elapsedMillis;
        activeActivity.updateSnapshot(snapshot == null ? Snapshot.empty() : snapshot);
        boolean followTail = shouldFollowTail();
        boolean elapsedChanged = !previousElapsed.equals(formatElapsed(elapsedMillis));
        boolean summaryChanged = previousRevision != activeActivity.snapshot.revision();
        boolean countChanged = previousCount != activeActivity.snapshot.sections().size();
        if (!elapsedChanged && !countChanged && (!activeActivity.expanded || !summaryChanged)) {
            if (!followTail) {
                setOutputPending(true);
            }
            return;
        }
        if (!countChanged && !isActivityVisible(activeActivity)) {
            if (!followTail) {
                setOutputPending(true);
            }
            return;
        }
        if (wasExpanded && (summaryChanged || countChanged)) {
            renderActivity(activeActivity, followTail);
        } else {
            renderActivityHeader(activeActivity, followTail);
        }
        if (!followTail) {
            setOutputPending(true);
        }
    }

    void updateActivityElapsed(long elapsedMillis) {
        if (activeActivity == null) {
            return;
        }
        String previousElapsed = formatElapsed(activeActivity.elapsedMillis);
        activeActivity.elapsedMillis = elapsedMillis;
        if (previousElapsed.equals(formatElapsed(elapsedMillis))) {
            return;
        }
        if (!isActivityVisible(activeActivity)) {
            return;
        }
        boolean followTail = shouldFollowTail();
        // The one-second clock updates only the first line. Re-rendering expanded
        // Markdown details here made idle Thinking panels consume CPU continuously.
        renderActivityHeader(activeActivity, followTail);
        if (!followTail) {
            setOutputPending(true);
        }
    }

    void completeActivity(long elapsedMillis, Snapshot snapshot) {
        completeActivity(elapsedMillis, snapshot, activityDetailProvider);
    }

    void completeActivity(long elapsedMillis, Snapshot snapshot,
            Function<String, String> retainedDetailProvider) {
        if (conversationOnly) {
            return;
        }
        if (activeActivity == null) {
            beginActivity(elapsedMillis, snapshot);
        } else {
            activeActivity.elapsedMillis = elapsedMillis;
            activeActivity.updateSnapshot(snapshot == null ? Snapshot.empty() : snapshot);
            activeActivity.markAllCompleted();
        }
        activeActivity.retainedDetailProvider = retainedDetailProvider;
        boolean followTail = shouldFollowTail();
        placeCompletedActivityBeforeResponse();
        renderActivity(activeActivity, followTail);
        if (!followTail) {
            setOutputPending(true);
        }
        activeActivity = null;
        pruneRetainedActivityDetails();
    }

    void appendActivity(long elapsedMillis, List<Message> messages) {
        appendActivity(elapsedMillis, messages, null);
    }

    long appendHistoryActivity(long elapsed, TurnActivityTracker.Archive activity) {
        return appendActivity(elapsed, List.of(), activity);
    }

    private long appendActivity(long elapsedMillis, List<Message> messages,
            TurnActivityTracker.Archive saved) {
        if (conversationOnly) return -1L;
        RestoredActivity restored = saved == null ? restoredActivity(messages)
                : new RestoredActivity(saved.snapshot(), saved.details());
        if (elapsedMillis < 0 && restored.snapshot().sections().isEmpty()) return -1L;
        finishStreaming();
        boolean followTail = shouldFollowTail();
        appendSeparator();
        ActivityBlock block = new ActivityBlock(text.getCharCount(), elapsedMillis,
                restored.snapshot(), restored.details());
        activityBlocks.add(block);
        renderActivity(block, followTail);
        if (!followTail) {
            setOutputPending(true);
        }
        pruneRetainedActivityDetails();
        return block.id;
    }

    void refreshActivityLabels() {
        for (ActivityBlock block : List.copyOf(activityBlocks)) {
            renderActivity(block, false);
        }
    }

    void appendUser(String value) {
        appendMessage(Role.USER, "You", value);
    }

    void appendAssistant(String value) {
        appendMessage(Role.ASSISTANT, "Codex", value);
    }

    void appendPlan(String value) {
        appendMessage(Role.PLAN, "Plan", value);
    }

    void appendSystem(String label, String value) {
        appendMessage(Role.SYSTEM, label == null || label.isBlank() ? "System" : label, value);
    }

    void beginStreaming(Role role, String label) {
        Role safeRole = role == null ? Role.ASSISTANT : role;
        if (hidden(safeRole)) {
            return;
        }
        if (streamingRole != null) {
            if (streamingRole == safeRole) {
                return;
            }
            finishStreaming();
        }
        boolean followTail = shouldFollowTail();
        ActivityBlock live = detachLiveActivity();
        appendSeparator();
        streamingRole = safeRole;
        streamingBlockStart = text.getCharCount();
        streamingMessageBlock = appendHeader(
                safeRole, label == null || label.isBlank() ? label(safeRole) : label);
        streamingBodyStart = text.getCharCount();
        streamingBodyLength = 0;
        streamingSource.clear();
        streamingDisplaySuspended = false;
        if (streamingMessageBlock != null) {
            streamingMessageBlock.bodyLength = streamingBodyLength;
        }
        attachLiveActivity(live);
        if (followTail) {
            scrollToEnd();
            trimTranscriptIfNeeded();
        } else {
            setOutputPending(true);
        }
    }

    void appendStreaming(Role role, String label, String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        Role safeRole = role == null ? Role.ASSISTANT : role;
        if (hidden(safeRole)) {
            return;
        }
        if (streamingRole != safeRole) {
            beginStreaming(safeRole, label);
        }
        streamingSource.append(delta);
        appendStreamingBody(delta);
    }

    void finishStreaming() {
        finishStreaming(null, null, null);
    }

    void finishStreaming(Role role, String label, String authoritativeText) {
        // Like begin/delta, a filtered completion cannot replace a visible stream.
        if (role != null && hidden(role)) return;
        if (streamingRole == null) {
            if (authoritativeText == null || authoritativeText.isBlank()) {
                return;
            }
            beginStreaming(role == null ? Role.ASSISTANT : role, label);
        }
        if (authoritativeText != null && !authoritativeText.isBlank()) {
            streamingSource.clear();
            streamingSource.append(authoritativeText);
            streamingDisplaySuspended = false;
        }
        boolean followTail = shouldFollowTail();
        replaceStreamingBody(followTail, true);
        int bodyEnd = streamingBodyStart + streamingBodyLength;
        if (bodyEnd == streamingBodyStart
                || !"\n".equals(text.getText(bodyEnd - 1, bodyEnd - 1))) {
            replaceStreamRange(bodyEnd, 0, "\n");
        }
        if (streamingMessageBlock != null) {
            streamingMessageBlock.bodyLength = streamingBodyLength;
            streamingMessageBlock.sourceText = authoritativeText != null && !authoritativeText.isBlank()
                    ? authoritativeText : streamingSource.viewText();
        }
        if (streamingRole == Role.ASSISTANT || streamingRole == Role.PLAN) {
            appendQuestionActions(streamingSource.viewText(),
                    streamingBodyStart + streamingBodyLength);
        }
        streamingMessageBlock = null;
        streamingRole = null;
        streamingBlockStart = -1;
        streamingBodyStart = -1;
        streamingBodyLength = 0;
        streamingSource.clear();
        streamingDisplaySuspended = false;
        if (followTail) {
            scrollToEnd();
            trimTranscriptIfNeeded(true);
        } else {
            setOutputPending(true);
        }
    }

    private void handleActivityClick(Event event) {
        if (event == null || event.button != 1 || text.isDisposed()) {
            return;
        }
        int offset = offsetAt(event);
        TextAction action = textActionAt(offset);
        if (action != null) {
            action.run.run();
            return;
        }
        MessageBlock messageBlock = offset < 0 ? null : messageActionAt(offset);
        if (messageBlock != null) {
            copyMessage(messageBlock);
            return;
        }
        if (offset >= 0 && hasOpenModifier(event.stateMask)) {
            RenderedFileLink link = fileLinkAt(offset);
            if (link != null) {
                fileLinkHandler.accept(link.link);
                return;
            }
        }
        ActivityHit hit = offset < 0 ? null : activityHitAtOffset(offset);
        if (hit != null) {
            toggleActivityHit(hit);
            return;
        }
        // Text selection remains available. Automatic scrolling is controlled only
        // by the explicit Follow output switch.
    }

    /** Regular double-click opens a rendered file reference without modifiers.
     * Single clicks continue to allow normal StyledText selection and copying.
     * The control's native double-click event fires only once for each gesture.
     */
    private void handleFileLinkDoubleClick(Event event) {
        if (event == null || event.button != 1 || text.isDisposed()) {
            return;
        }
        RenderedFileLink link = fileLinkAt(offsetAt(event));
        if (link != null) {
            fileLinkHandler.accept(link.link);
            event.doit = false;
        }
    }

    private void handleUserNavigation(Event event) {
        if (event != null && event.type == SWT.KeyDown
                && (event.keyCode == SWT.CR || event.character == ' ')) {
            TextAction action = textActionAt(text.getCaretOffset());
            if (action != null) {
                action.run.run();
                event.doit = false;
                return;
            }
            if (event.keyCode == SWT.CR) {
                RenderedFileLink link = fileLinkAt(text.getCaretOffset());
                if (link != null) {
                    fileLinkHandler.accept(link.link);
                    event.doit = false;
                    return;
                }
            }
            ActivityHit hit = activityHitAtCaret();
            if (hit != null) {
                toggleActivityHit(hit);
                event.doit = false;
                return;
            }
        }
        scheduleTailStateSynchronization();
    }

    private void scheduleTailStateSynchronization() {
        if (closed || text.isDisposed() || tailStateSyncScheduled) {
            return;
        }
        tailStateSyncScheduled = true;
        uiScheduler.async(() -> {
            tailStateSyncScheduled = false;
            if (!closed && !text.isDisposed()) {
                synchronizeUserTailState();
            }
        }, () -> tailStateSyncScheduled = false);
    }

    private void handleScrollBarSelection(Event event) {
        if (!programmaticScroll) {
            synchronizeUserTailState();
        }
    }

    private ActivityHit activityHitAtCaret() {
        if (text.isDisposed() || text.getCharCount() == 0) {
            return null;
        }
        int offset = Math.max(0, Math.min(text.getCaretOffset(), text.getCharCount() - 1));
        return activityHitAtOffset(offset);
    }

    private void synchronizeUserTailState() {
        if (!text.isDisposed() && isAtEnd()) {
            setOutputPending(false);
        }
    }

    private void handleFileLinkMouseMove(Event event) {
        if (event == null || text.isDisposed()) {
            return;
        }
        int offset = offsetAt(event);
        TextAction action = textActionAt(offset);
        if (action != null) {
            updateHoverState(action.tooltip, true);
            return;
        }
        MessageBlock messageBlock = offset < 0 ? null : messageActionAt(offset);
        if (messageBlock != null) {
            updateHoverState(UiMessages.text("view.message.copy.tooltip"), true);
            return;
        }
        RenderedFileLink link = offset < 0 ? null : fileLinkAt(offset);
        if (link != null) {
            updateHoverState(UiMessages.text("view.fileLink.tooltip"), true);
            return;
        }
        ActivityHit hit = offset < 0 ? null : activityHitAtOffset(offset);
        if (hit != null) {
            boolean expanded = hit.sectionId == null
                    ? hit.block.expanded
                    : hit.block.expandedSectionIds.contains(hit.sectionId);
            String tooltipKey;
            if (hit.action == ActivityAction.TOGGLE_ALL_ROWS) {
                tooltipKey = hit.block.showAllSections
                        ? "view.thinking.showRecent.tooltip"
                        : "view.thinking.showAll.tooltip";
            } else {
                tooltipKey = hit.sectionId == null
                        ? (expanded ? "view.thinking.collapse.tooltip" : "view.thinking.expand.tooltip")
                        : (expanded ? "view.thinking.step.collapse.tooltip" : "view.thinking.step.expand.tooltip");
            }
            updateHoverState(UiMessages.text(tooltipKey), true);
            return;
        }
        updateHoverState(null, false);
    }

    private void updateHoverState(String tooltip, boolean handCursor) {
        String safeTooltip = tooltip == null || tooltip.isBlank() ? null : tooltip;
        if (!java.util.Objects.equals(hoverTooltip, safeTooltip)) {
            hoverTooltip = safeTooltip;
            text.setToolTipText(safeTooltip);
        }
        if (hoverHandCursor != handCursor) {
            hoverHandCursor = handCursor;
            text.setCursor(handCursor
                    ? text.getDisplay().getSystemCursor(SWT.CURSOR_HAND)
                    : null);
        }
    }

    private ActivityHit activityHitAtOffset(int offset) {
        if (offset < 0 || text.getCharCount() == 0 || activityBlocks.isEmpty()) {
            return null;
        }
        int safeOffset = Math.min(offset, text.getCharCount() - 1);
        int low = 0;
        int high = activityBlocks.size() - 1;
        ActivityBlock block = null;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            ActivityBlock candidate = activityBlocks.get(middle);
            if (candidate.start <= safeOffset) {
                block = candidate;
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        if (block == null || safeOffset >= block.start + block.length) {
            return null;
        }
        int relativeOffset = safeOffset - block.start;
        if (relativeOffset < block.headerLength) {
            if (block.headerActions.isEmpty()) return null;
            for (HeaderActionRange action : block.headerActions) {
                if (relativeOffset >= action.start()
                        && relativeOffset < action.start() + action.length()) {
                    return new ActivityHit(block, action.action(), null);
                }
            }
            return new ActivityHit(block, ActivityAction.TOGGLE_DETAILS, null);
        }
        int line = text.getLineAtOffset(safeOffset);
        int lineOffset = text.getOffsetAtLine(line) - block.start;
        for (ActivitySectionLayout section : block.sectionLayouts) {
            if (section.expandable && section.offset == lineOffset) {
                return new ActivityHit(block, ActivityAction.TOGGLE_SECTION, section.id);
            }
        }
        return null;
    }

    private void toggleActivityHit(ActivityHit hit) {
        ActivityBlock block = hit.block;
        if (block.snapshot.sections().isEmpty()) return;
        if (hit.action == ActivityAction.TOGGLE_ALL_ROWS) {
            block.showAllSections = !block.showAllSections;
        } else if (hit.action == ActivityAction.TOGGLE_SECTION && hit.sectionId != null) {
            if (block.expandedSectionIds.contains(hit.sectionId)) {
                block.expandedSectionIds.remove(hit.sectionId);
            } else {
                block.expandedSectionIds.add(hit.sectionId);
            }
        } else {
            block.expanded = !block.expanded;
            if (!block.expanded) {
                // Detail Markdown and style ranges are removed by renderActivity. Forget
                // nested expansion and full-history mode so reopening stays lightweight.
                block.expandedSectionIds.clear();
                block.showAllSections = false;
                pruneRetainedActivityDetails();
            }
        }
        displayOnly(() -> renderActivity(block, false));
    }

    // The hidden StyledText also sends SWT.Modify to the WebView. A local
    // disclosure or historical metadata refresh is not new output.
    private void displayOnly(Runnable change) {
        boolean previous = displayOnlyUpdate;
        displayOnlyUpdate = true;
        try {
            change.run();
        } finally {
            displayOnlyUpdate = previous;
        }
    }

    private void pruneRetainedActivityDetails() {
        int retained = 0;
        for (int index = activityBlocks.size() - 1; index >= 0; index--) {
            ActivityBlock block = activityBlocks.get(index);
            if (block == activeActivity || block.expanded) {
                continue;
            }
            if (!block.hasRetainedDetails()) {
                continue;
            }
            retained++;
            if (retained > MAX_RETAINED_ACTIVITY_DETAILS) {
                block.releaseDetails();
            }
        }
    }

    private boolean isActivityVisible(ActivityBlock block) {
        if (block == null || text.isDisposed() || text.getCharCount() == 0) {
            return false;
        }
        int safeStart = Math.max(0, Math.min(block.start, text.getCharCount() - 1));
        int safeEnd = Math.max(safeStart,
                Math.min(block.start + Math.max(0, block.length - 1), text.getCharCount() - 1));
        int startLine = text.getLineAtOffset(safeStart);
        int endLine = text.getLineAtOffset(safeEnd);
        int topLine = text.getTopIndex();
        int visibleLines = Math.max(1, text.getClientArea().height / Math.max(1, text.getLineHeight()) + 1);
        int bottomLine = topLine + visibleLines;
        return endLine >= topLine && startLine <= bottomLine;
    }

    private int offsetAt(Event event) {
        try {
            return text.getOffsetAtLocation(new Point(event.x, event.y));
        } catch (IllegalArgumentException ignored) {
            return -1;
        }
    }

    private MessageBlock messageActionAt(int offset) {
        int low = 0;
        int high = messageBlocks.size() - 1;
        MessageBlock candidate = null;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            MessageBlock block = messageBlocks.get(middle);
            if (block.actionStart <= offset) {
                candidate = block;
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        return candidate != null && offset < candidate.actionStart + candidate.actionLength
                ? candidate
                : null;
    }

    /** The original (Markdown) text of a message, not its compacted on-screen rendering. */
    private String messageText(MessageBlock block) {
        if (block == null || text.isDisposed()) {
            return "";
        }
        if (block == streamingMessageBlock && streamingRole != null) {
            return streamingSource.viewText().strip();
        }
        if (block.sourceText != null && !block.sourceText.isBlank()) {
            return block.sourceText;
        }
        int start = Math.max(0, Math.min(block.bodyStart, text.getCharCount()));
        int end = Math.max(start, Math.min(start + block.bodyLength, text.getCharCount()));
        return start == end ? "" : text.getText(start, end - 1).strip();
    }

    /** The message whose header or body contains the offset, or "" when there is none. */
    String messageTextAt(int offset) {
        if (offset < 0) {
            return "";
        }
        MessageBlock candidate = null;
        for (MessageBlock block : messageBlocks) {
            if (block.start <= offset) candidate = block;
            else break;
        }
        if (candidate == null || !isCopyableMessage(candidate.role, candidate.label) || offset > candidate.bodyStart + candidate.bodyLength) {
            return "";
        }
        return messageText(candidate);
    }

    /** User input and Codex answers currently in the transcript, as plain text with role headings. */
    String conversationText() {
        StringBuilder out = new StringBuilder();
        for (MessageBlock block : messageBlocks) {
            if (!isConversationRole(block.role)) continue;
            String body = messageText(block);
            if (body.isBlank()) continue;
            if (out.length() > 0) out.append("\n\n");
            out.append(label(block.role)).append(":\n").append(body);
        }
        return out.toString();
    }

    List<String> copyableMessageTexts() {
        ArrayList<String> result = new ArrayList<>(messageBlocks.size());
        for (MessageBlock block : messageBlocks) if (isCopyableMessage(block.role, block.label)) result.add(messageText(block));
        return result;
    }

    boolean copyToClipboard(String value) {
        if (value == null || value.isEmpty() || text.isDisposed()) {
            return false;
        }
        Clipboard clipboard = new Clipboard(text.getDisplay());
        try {
            var transfer = TextTransfer.getInstance();
            clipboard.setContents(new Object[] { value }, new Transfer[] { transfer });
            // SWT 4.36 Cocoa ignores the return value of NSPasteboard.setString.
            // Confirm the actual text before acknowledging a macOS write.
            return !"cocoa".equals(SWT.getPlatform()) || value.equals(clipboard.getContents(transfer));
        } catch (org.eclipse.swt.SWTError error) {
            if (error.code != org.eclipse.swt.dnd.DND.ERROR_CANNOT_SET_CLIPBOARD) throw error;
            return false;
        } catch (RuntimeException error) {
            return false;
        } finally {
            clipboard.dispose();
        }
    }

    private void copyMessage(MessageBlock block) {
        if (block == null || text.isDisposed()) return;
        updateHoverState(UiMessages.text(copyToClipboard(messageText(block))
                ? "view.message.copied" : "view.message.copy.tooltip"), true);
    }

    private RenderedFileLink fileLinkAt(int offset) {
        int low = 0;
        int high = renderedFileLinks.size() - 1;
        RenderedFileLink candidate = null;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            RenderedFileLink link = renderedFileLinks.get(middle);
            if (link.start <= offset) {
                candidate = link;
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        return candidate != null && offset < candidate.start + candidate.length
                ? candidate
                : null;
    }

    private static boolean hasOpenModifier(int stateMask) {
        return (stateMask & (SWT.CTRL | SWT.MOD1)) != 0;
    }

    private void renderActivityHeader(ActivityBlock block, boolean followTail) {
        if (block == null || block.headerLength <= 0 || text.isDisposed()) {
            return;
        }
        int previousTopIndex = text.getTopIndex();
        ActivityHeader header = activityHeader(block);
        String replacement = header.text();
        int oldHeaderLength = block.headerLength;
        updateFileLinkOffsets(block.start, oldHeaderLength, replacement.length());
        text.setRedraw(false);
        try {
            replaceTranscriptRange(block.start, oldHeaderLength, replacement, "update activity header");
            int delta = replacement.length() - oldHeaderLength;
            block.headerLength = replacement.length();
            block.length += delta;
            if (delta != 0) {
                adjustOffsetsAfter(block, delta);
                for (int index = 0; index < block.sectionLayouts.size(); index++) {
                    ActivitySectionLayout layout = block.sectionLayouts.get(index);
                    block.sectionLayouts.set(index, new ActivitySectionLayout(
                            layout.id(), layout.offset() + delta, layout.expandable()));
                }
            }
            styleActivityHeader(block, header);
            styleLines(Role.REASONING, block.start, block.headerLength);
            if (!followTail) {
                restoreTopIndex(previousTopIndex);
            }
        } finally {
            text.setRedraw(true);
            repairScrollStateIfNeeded(null);
        }
        if (followTail) {
            scrollToEnd();
            trimTranscriptIfNeeded();
        }
    }

    private void styleActivityHeader(ActivityBlock block, ActivityHeader header) {
        StyleRange headerStyle = new StyleRange(
                block.start, block.headerLength, auxiliaryHeader, null, SWT.BOLD);
        headerStyle.font = chatFont;
        text.setStyleRange(headerStyle);
        block.headerActions.clear();
        block.headerActions.addAll(header.actions());
        for (HeaderActionRange action : header.actions()) {
            StyleRange actionStyle = new StyleRange(
                    block.start + action.start(),
                    action.length(),
                    assistantHeader,
                    auxiliaryBackground,
                    SWT.BOLD);
            actionStyle.font = chatFont;
            actionStyle.borderStyle = SWT.BORDER_SOLID;
            actionStyle.borderColor = borderColor;
            actionStyle.underline = true;
            actionStyle.underlineStyle = SWT.UNDERLINE_LINK;
            text.setStyleRange(actionStyle);
        }
    }

    private void renderActivity(ActivityBlock block, boolean followTail) {
        int previousTopIndex = text.getTopIndex();
        ActivityHeader activityHeader = activityHeader(block);
        String header = activityHeader.text();
        StringBuilder replacement = new StringBuilder(header).append('\n');
        ArrayList<ActivitySectionRender> sectionRenders = new ArrayList<>();

        if (block.expanded) {
            List<SectionSummary> visibleSections = visibleActivitySections(block);
            int hiddenRows = block.snapshot.sections().size() - visibleSections.size();
            if (hiddenRows > 0) {
                replacement.append(UiMessages.text("view.thinking.rowsHidden", hiddenRows)).append('\n');
            }
            for (SectionSummary section : visibleSections) {
                boolean detailExpanded = section.hasDetails()
                        && block.expandedSectionIds.contains(section.id());
                int rowStart = replacement.length();
                String row = activitySectionRow(section, detailExpanded);
                replacement.append(row).append('\n');
                int detailStart = replacement.length();
                Rendered renderedDetail = null;
                int detailLength = 0;
                if (detailExpanded) {
                    String detail = activityDetail(block, section.id());
                    renderedDetail = ConversationMarkdown.render(activityDetailsOrFallback(detail));
                    replacement.append(renderedDetail.text());
                    if (!renderedDetail.text().endsWith("\n")) {
                        replacement.append('\n');
                    }
                    detailLength = renderedDetail.text().length();
                }
                sectionRenders.add(new ActivitySectionRender(
                        section.id(), rowStart, row.length(), section.hasDetails(),
                        detailStart, detailLength, renderedDetail));
            }
        }

        String replacementText = replacement.toString();
        int oldLength = block.length;
        updateFileLinkOffsets(block.start, oldLength, replacementText.length());
        text.setRedraw(false);
        try {
            replaceTranscriptRange(block.start, oldLength, replacementText, "update activity");
            int delta = replacementText.length() - oldLength;
            block.length = replacementText.length();
            block.headerLength = header.length();
            adjustOffsetsAfter(block, delta);
            block.sectionLayouts.clear();

            styleActivityHeader(block, activityHeader);
            styleLines(Role.REASONING, block.start, block.length);

            for (ActivitySectionRender section : sectionRenders) {
                int absoluteRowStart = block.start + section.rowStart;
                StyleRange rowStyle = new StyleRange(
                        absoluteRowStart,
                        section.rowLength,
                        section.expandable ? assistantHeader : foreground,
                        null,
                        0);
                rowStyle.font = chatFont;
                if (section.expandable) {
                    rowStyle.underline = true;
                    rowStyle.underlineStyle = SWT.UNDERLINE_LINK;
                }
                text.setStyleRange(rowStyle);
                block.sectionLayouts.add(new ActivitySectionLayout(
                        section.id, section.rowStart, section.expandable));

                if (section.detailLength > 0 && section.renderedDetail != null) {
                    int absoluteDetailStart = block.start + section.detailStart;
                    styleBody(Role.REASONING, absoluteDetailStart,
                            section.detailLength, section.renderedDetail);
                    int startLine = text.getLineAtOffset(Math.min(absoluteDetailStart,
                            Math.max(0, text.getCharCount() - 1)));
                    int endOffset = Math.min(
                            absoluteDetailStart + Math.max(0, section.detailLength - 1),
                            Math.max(0, text.getCharCount() - 1));
                    int endLine = text.getLineAtOffset(endOffset);
                    int lineCount = Math.max(1, endLine - startLine + 1);
                    text.setLineIndent(startLine, lineCount, ASSISTANT_INDENT * 3);
                    text.setLineWrapIndent(startLine, lineCount, ASSISTANT_INDENT * 3);
                }
            }
            if (!followTail) {
                restoreTopIndex(previousTopIndex);
            }
        } finally {
            text.setRedraw(true);
            repairScrollStateIfNeeded(null);
        }
        if (followTail) {
            scrollToEnd();
            trimTranscriptIfNeeded();
        }
    }

    private static List<SectionSummary> visibleActivitySections(ActivityBlock block) {
        List<SectionSummary> sections = block.snapshot.sections();
        return sections.subList(activitySectionStart(sections.size(), block.showAllSections), sections.size());
    }

    static int activitySectionStart(int sectionCount, boolean showAll) {
        int safeCount = Math.max(0, sectionCount);
        return showAll ? 0 : Math.max(0, safeCount - DEFAULT_ACTIVITY_ROWS);
    }

    private String activityDetail(ActivityBlock block, String sectionId) {
        String staticDetail = block.staticDetails.get(sectionId);
        if (staticDetail != null) {
            return staticDetail;
        }
        try {
            Function<String, String> provider = block.retainedDetailProvider == null
                    ? activityDetailProvider
                    : block.retainedDetailProvider;
            String detail = provider.apply(sectionId);
            return detail == null ? "" : detail;
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    static String activitySectionRow(SectionSummary section, boolean expanded) {
        String disclosure = section.hasDetails() ? (expanded ? "\u25bc" : "\u25b6") : " ";
        String state = section.event() ? "\u2022" : (section.completed() ? "\u2713" : "\u2026");
        StringBuilder row = new StringBuilder()
                .append(disclosure).append(' ')
                .append(state).append(' ')
                .append(section.label());
        if (!section.summary().isBlank()) {
            row.append(" \u2014 ").append(section.summary());
        }
        return row.toString();
    }

    private void restoreTopIndex(int topIndex) {
        if (text.isDisposed()) {
            return;
        }
        boolean wasProgrammatic = programmaticScroll;
        programmaticScroll = true;
        try {
            text.setTopIndex(Math.clamp(topIndex, 0, text.getLineCount() - 1));
        } finally {
            programmaticScroll = wasProgrammatic;
        }
    }

    private void replaceTranscriptRange(int start, int length, String replacement, String operation) {
        repairScrollStateIfNeeded(null);
        lastTextReplacement = operation;
        int topIndex = text.getTopIndex();
        int anchor = -1;
        if (topIndex > 0 && length > 0 && wouldInvalidateTopIndex(topIndex, start, length, replacement)) {
            anchor = text.getOffsetAtLine(topIndex);
            // SWT can consult the old top line inside replaceTextRange after deleting it.
            boolean wasProgrammatic = programmaticScroll;
            programmaticScroll = true;
            try {
                text.setTopPixel(0);
            } finally {
                programmaticScroll = wasProgrammatic;
            }
        }
        int expectedCharCount = text.getCharCount() - length + replacement.length();
        int end = start + length;
        int delta = replacement.length() - length;
        renderedTables.removeIf(table -> table.start < end && table.end() > start);
        for (RenderedTable table : renderedTables) {
            if (table.start >= end) table.start += delta;
        }
        try {
            text.replaceTextRange(start, length, replacement);
        } catch (IllegalArgumentException failure) {
            if (text.getCharCount() != expectedCharCount || !repairScrollStateIfNeeded(failure)) throw failure;
        }
        repairScrollStateIfNeeded(null);
        if (anchor >= 0) {
            int offset = adjustReplacedOffset(anchor, start, length, replacement.length());
            restoreTopIndex(text.getLineAtOffset(offset));
        }
    }

    private boolean wouldInvalidateTopIndex(int topIndex, int start, int length, String replacement) {
        int end = start + length;
        int remaining = text.getLineCount() - (text.getLineAtOffset(end) - text.getLineAtOffset(start));
        if (topIndex < remaining - 1) return false;
        // Count CRLF as one delimiter, including pairs formed across either edit boundary.
        String before = start > 0 && text.getText(start - 1, start - 1).equals("\r") ? "\r" : "";
        String after = end < text.getCharCount() && text.getText(end, end).equals("\n") ? "\n" : "";
        long added = LINE_DELIMITER.matcher(before + replacement + after).results().count();
        return topIndex >= remaining + added - before.length() - after.length();
    }

    private void filterScrollEvent(Event event) {
        // Display filters run before StyledText's built-in link hit testing.
        if (event.widget == text) repairScrollStateIfNeeded(null);
    }

    private void removeScrollStateFilter() {
        if (!display.isDisposed()) {
            display.removeFilter(SWT.MouseMove, scrollStateFilter);
            display.removeFilter(SWT.MouseWheel, scrollStateFilter);
        }
    }

    private boolean repairScrollStateIfNeeded(IllegalArgumentException failure) {
        if (text.isDisposed()) return false;
        int lineCount = text.getLineCount();
        int topIndex = text.getTopIndex();
        if (topIndex >= 0 && topIndex < lineCount) return false;
        if (!scrollStateRepairLogged) {
            scrollStateRepairLogged = true;
            CodexPlugin.logError("Invalid transcript scroll state after " + lastTextReplacement
                    + " (topIndex=" + topIndex + ", lineCount=" + lineCount + ")", failure);
        }

        // setTopIndex itself uses the invalid layout. Reset SWT with the same
        // text so the renderer's offsets, links and streamed content stay valid.
        StyleRange[] styles = text.getStyleRanges();
        Point selection = text.getSelection();
        List<TranscriptLineStyle> lines = new ArrayList<>(lineCount);
        for (int line = 0; line < lineCount; line++) {
            lines.add(new TranscriptLineStyle(text.getLineAlignment(line), text.getLineIndent(line),
                    text.getLineWrapIndent(line), text.getLineBackground(line)));
        }
        text.setRedraw(false);
        try {
            text.setText(text.getText());
            text.setStyleRanges(styles);
            for (int line = 0; line < lineCount; line++) {
                TranscriptLineStyle style = lines.get(line);
                text.setLineAlignment(line, 1, style.alignment());
                text.setLineIndent(line, 1, style.indent());
                text.setLineWrapIndent(line, 1, style.wrapIndent());
                text.setLineBackground(line, 1, style.background());
            }
            layoutTables(renderedTables, true);
            int charCount = text.getCharCount();
            text.setSelection(Math.min(selection.x, charCount), Math.min(selection.y, charCount));
            restoreTopIndex(topIndex);
        } finally {
            text.setRedraw(true);
        }
        return true;
    }

    private record TranscriptLineStyle(int alignment, int indent, int wrapIndent, Color background) { }

    private void adjustOffsetsAfter(ActivityBlock changed, int delta) {
        if (delta == 0) {
            return;
        }
        for (ActivityBlock block : activityBlocks) {
            if (block != changed && block.start >= changed.start) {
                block.start += delta;
            }
        }
        // A request that begins with this activity keeps its start.
        for (TurnAnchor anchor : turnAnchors) {
            if (anchor.start > changed.start) anchor.start += delta;
        }
        for (MessageBlock block : messageBlocks) {
            if (block.start >= changed.start) {
                block.start += delta;
                block.actionStart += delta;
                block.bodyStart += delta;
            }
        }
        if (streamingBlockStart >= changed.start) {
            streamingBlockStart += delta;
        }
        if (streamingBodyStart >= changed.start) {
            streamingBodyStart += delta;
        }
    }

    /** Remove only the live block; keep the same snapshot, timer and disclosure state. */
    private ActivityBlock detachLiveActivity() {
        ActivityBlock block = activeActivity;
        if (block == null) return null;
        repairScrollStateIfNeeded(null);
        int topOffset = text.getOffsetAtLine(text.getTopIndex());
        int oldStart = block.start;
        int oldLength = block.length;
        updateFileLinkOffsets(oldStart, oldLength, 0);
        replaceTranscriptRange(oldStart, oldLength, "", "detach live activity");
        adjustOffsetsAfter(block, -oldLength);
        activityBlocks.remove(block);
        activeActivity = null;
        block.length = 0;
        block.headerLength = 0;
        if (!autoScrollEnabled) {
            int anchor = topOffset < oldStart ? topOffset
                    : Math.max(oldStart, topOffset - oldLength);
            restoreTopIndex(text.getLineAtOffset(Math.min(anchor, text.getCharCount())));
        }
        return block;
    }

    private void attachLiveActivity(ActivityBlock block) {
        if (block == null) return;
        appendSeparator();
        block.start = text.getCharCount();
        activeActivity = block;
        activityBlocks.add(block);
        renderActivity(block, false);
    }

    /**
     * Streams precede the live footer. Insert at the body offset, never blindly at
     * StyledText's end (which now contains Thinking). This also keeps link/copy
     * targets and all activity offsets correct when Markdown changes length.
     */
    private void replaceStreamRange(int start, int length, String replacement) {
        int end = start + length;
        int delta = replacement.length() - length;
        updateFileLinkOffsets(start, length, replacement.length());
        replaceTranscriptRange(start, length, replacement, "update streamed message");
        if (delta == 0) return;
        for (ActivityBlock block : activityBlocks) {
            if (block.start >= end) block.start += delta;
        }
        for (MessageBlock block : messageBlocks) {
            if (block != streamingMessageBlock && block.start >= end) {
                block.start += delta;
                block.actionStart += delta;
                block.bodyStart += delta;
            }
        }
    }

    /** Once work ends the final answer, rather than a live footer, is the last row. */
    private void placeCompletedActivityBeforeResponse() {
        if (activeActivity == null) return;
        MessageBlock response = null;
        for (int index = messageBlocks.size() - 1; index >= 0; index--) {
            MessageBlock candidate = messageBlocks.get(index);
            if (candidate.role == Role.USER) break;
            if (candidate.role == Role.ASSISTANT || candidate.role == Role.PLAN) {
                response = candidate;
                break;
            }
        }
        if (response == null || response.start >= activeActivity.start) return;
        ActivityBlock block = detachLiveActivity();
        block.start = response.start;
        activeActivity = block;
        activityBlocks.add(block);
        activityBlocks.sort(java.util.Comparator.comparingInt(value -> value.start));
    }

    // Preserve the protocol's section boundaries. Round-tripping via Markdown
    // loses a commentary such as "**Checking**" by treating it as another heading.
    private static RestoredActivity restoredActivity(List<Message> messages) {
        record Operation(String label, String text) { }
        var operations = new ArrayList<Operation>();
        var context = new BoundedTextBuffer(ACTIVITY_HEAD_CHARS, ACTIVITY_TAIL_CHARS);
        int calls = 0;
        String tool = "context-mode";
        for (Message message : messages) {
            if (message.text().isBlank()) continue;
            if (isContextModeActivity(message.text())) {
                tool = contextModeToolFromActivity(message.text());
                context.append("\n\n### " + (++calls) + ". " + tool + "\n");
                context.append(compactForView(message.text(), 800, 1_600));
            } else {
                operations.add(new Operation(activityLabel(message.role()), message.text().strip()));
            }
        }
        if (calls > 0) {
            String summary = UiMessages.text("activity.contextModeSummary", calls, tool,
                    UiMessages.text("activity.contextModeCompleted"));
            operations.add(new Operation(UiMessages.text("activity.contextMode"), summary + context.viewText()));
        }
        // Share the per-turn space between long outputs only after reserving
        // the actual lengths of short ones. Preserve original operation order.
        int remaining = ACTIVITY_HEAD_CHARS + ACTIVITY_TAIL_CHARS;
        int count = operations.size();
        int limit = remaining;
        for (int length : operations.stream().mapToInt(op -> op.text().length()).sorted().toArray()) {
            limit = remaining / count;
            if (length >= limit) break;
            remaining -= length;
            count--;
        }
        var summaries = new ArrayList<SectionSummary>();
        var details = new HashMap<String, String>();
        for (Operation op : operations) {
            appendRestoredSection(summaries, details, op.label(), compactToBudget(op.text(), limit));
        }
        return new RestoredActivity(new Snapshot(1L, summaries), details);
    }

    private static void appendRestoredSection(List<SectionSummary> summaries,
            Map<String, String> details, String label, String detail) {
        String id = "history:" + summaries.size();
        String summary = restoredSummary(detail);
        boolean hasDetails = detail.indexOf('\n') >= 0
                || detail.replaceAll("\\s+", " ").strip().length() > summary.length();
        summaries.add(new SectionSummary(id, label, summary, true, false, hasDetails));
        if (hasDetails) details.put(id, detail);
    }

    private static String restoredSummary(String detail) {
        String normalized = detail.replace('\r', ' ').replace('\n', ' ')
                .replaceAll("\\s+", " ").strip();
        if (normalized.length() <= 180) return normalized;
        int end = Character.isHighSurrogate(normalized.charAt(178)) ? 178 : 179;
        return normalized.substring(0, end).stripTrailing() + "…";
    }

    private static boolean isContextModeActivity(String value) {
        return value != null && value.stripLeading().regionMatches(true, 0,
                "MCP context-mode", 0, "MCP context-mode".length());
    }

    private static String contextModeToolFromActivity(String value) {
        String firstLine = value == null ? "" : value.strip().lines().findFirst().orElse("");
        int slash = firstLine.indexOf('/');
        return slash >= 0 && slash + 1 < firstLine.length()
                ? firstLine.substring(slash + 1).strip()
                : "context-mode";
    }

    private static String activityLabel(Role role) {
        return switch (role) {
        case REASONING -> UiMessages.text("activity.reasoning");
        case COMMAND -> UiMessages.text("activity.command");
        case FILES -> UiMessages.text("activity.files");
        default -> UiMessages.text("activity.system");
        };
    }

    private static String activityDetailsOrFallback(String details) {
        return details == null || details.isBlank()
                ? UiMessages.text("view.thinking.noDetails") + "\n"
                : details.strip() + "\n";
    }

    private ActivityHeader activityHeader(ActivityBlock block) {
        String elapsed = block.elapsedMillis < 0L
                ? UiMessages.text("view.thinking.timeUnknown")
                : formatElapsed(block.elapsedMillis);
        String title = (block == activeActivity && awaitingInput
                ? UiMessages.text("requestInput.awaiting") : UiMessages.text("view.thinking"))
                + "  ·  " + elapsed;
        // The timer can be restored independently of the operation log.
        if (block.snapshot.sections().isEmpty()) return new ActivityHeader(title, List.of());
        // Timing, notices and transient status stay expandable, but they
        // are not actions. In particular do not infer "0 operations".
        int operations = block.snapshot.operationCount();
        String prefix = (block.expanded ? "▼ " : "▶ ") + title
                + (operations == 0 ? "" : "  ·  " + UiMessages.text("view.thinking.steps", operations));

        ArrayList<ActionLabel> labels = new ArrayList<>();
        labels.add(new ActionLabel(ActivityAction.TOGGLE_DETAILS,
                UiMessages.text(block.expanded
                        ? "view.thinking.hideDetails"
                        : "view.thinking.showDetails")));
        if (block.expanded && block.snapshot.sections().size() > DEFAULT_ACTIVITY_ROWS) {
            labels.add(new ActionLabel(ActivityAction.TOGGLE_ALL_ROWS,
                    UiMessages.text(block.showAllSections
                            ? "view.thinking.showRecent"
                            : "view.thinking.showAll")));
        }

        String actionsText = labels.stream()
                .map(label -> "  " + label.text() + "  ")
                .reduce((left, right) -> left + "  " + right)
                .orElse("");
        int spaces = activityHeaderPadding(prefix, actionsText);
        StringBuilder header = new StringBuilder(prefix)
                .append(" ".repeat(Math.max(2, spaces)));
        ArrayList<HeaderActionRange> actions = new ArrayList<>();
        for (int index = 0; index < labels.size(); index++) {
            if (index > 0) {
                header.append("  ");
            }
            ActionLabel label = labels.get(index);
            int actionStart = header.length();
            String badge = "  " + label.text() + "  ";
            header.append(badge);
            actions.add(new HeaderActionRange(actionStart, badge.length(), label.action()));
        }
        return new ActivityHeader(header.toString(), List.copyOf(actions));
    }

    private int activityHeaderPadding(String prefix, String actions) {
        if (text.isDisposed() || text.getClientArea().width <= 0) {
            return 4;
        }
        GC gc = new GC(text);
        try {
            gc.setFont(chatFont);
            int available = Math.max(0, text.getClientArea().width - 36);
            int used = gc.stringExtent(prefix).x + gc.stringExtent(actions).x;
            int spaceWidth = Math.max(1, gc.stringExtent(" ").x);
            return Math.max(2, Math.min(80, (available - used) / spaceWidth));
        } finally {
            gc.dispose();
        }
    }

    static String formatElapsed(long elapsedMillis) {
        long totalSeconds = Math.max(0L, elapsedMillis) / 1_000L;
        long hours = totalSeconds / 3_600L;
        long minutes = (totalSeconds % 3_600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return hours + "h" + minutes + "m" + seconds + "s";
        }
        if (minutes > 0L) {
            return minutes + "m" + seconds + "s";
        }
        return seconds + "s";
    }

    // Only the final assistant reply may own this turn's summary. A reserved
    // empty slot captures the same identity now, never at a later backfill.
    private MessageBlock takeAnswer(String turnId, FileChangeRecord files) {
        MessageBlock answer = pendingAnswer;
        pendingAnswer = null;
        return turnId != null && !turnId.isBlank() && TurnFileChanges.SUMMARY_ID.equals(files.itemId())
                && answer != null && answer.actionLength > 0 && messageBlocks.contains(answer) ? answer : null;
    }

    /** Keep late history enrichment at the original request's result position. */
    void appendFileChanges(String turnId, FileChangeRecord files) {
        if (files == null || conversationOnly) return;
        String identity = String.valueOf(turnId) + "\u0000" + files.itemId();
        FileChangeBlock existing = fileChangeBlocks.get(identity);
        if (existing != null) {
            if (!files.files().isEmpty() && !existing.files.equals(files)) renderFileChanges(existing, turnId, files);
            return;
        }
        // A result already trimmed into the history notice must not reappear at
        // the end of a later request when an old history page is replayed.
        if (files.itemId() != null && renderedChangeItems.contains(identity)) return;
        if (files.files().isEmpty()) {
            // No visible header for an empty result, but retain the request's
            // end position. Later history pages must insert here, not after
            // the following request's response or its live Thinking footer.
            if (turnId != null && TurnFileChanges.SUMMARY_ID.equals(files.itemId())) {
                FileChangeBlock slot = new FileChangeBlock(text.getCharCount(), turnId, takeAnswer(turnId, files));
                slot.files = files;
                fileChangeBlocks.put(identity, slot);
                renderedChangeItems.add(identity);
            }
            return;
        }
        finishStreaming();
        boolean followTail = shouldFollowTail();
        ActivityBlock live = detachLiveActivity();
        appendSeparator();
        FileChangeBlock block = new FileChangeBlock(text.getCharCount(), turnId, takeAnswer(turnId, files));
        renderFileChanges(block, turnId, files);
        if (files.itemId() != null) {
            renderedChangeItems.add(identity);
            fileChangeBlocks.put(identity, block);
        }
        attachLiveActivity(live);
        if (followTail) {
            scrollToEnd();
            trimTranscriptIfNeeded();
        } else setOutputPending(true);
    }

    void setChangedFilePath(String preference) {
        var mode = PreferenceConstants.ChangedFilePath.fromPreference(preference);
        if (mode == changedFilePath) return;
        changedFilePath = mode;
        // Keep the exact turn's actions. Re-resolving them from the current
        // thread or workspace could redirect a link during a thread switch.
        displayOnly(() -> {
            for (var block : fileChangeBlocks.values()) {
                if (block.box != null) renderFileChanges(block, block.turnId, block.files, block.box);
            }
        });
    }

    /** Update only requests still present in this transcript's bounded window. */
    void refreshFileChangesForVisibleTurns() {
        for (FileChangeBlock block : new ArrayList<>(fileChangeBlocks.values())) {
            if (block.turnId == null || !TurnFileChanges.SUMMARY_ID.equals(block.files.itemId())) continue;
            // A preceding insertion may trim this slot from the visible window.
            String identity = block.turnId + "\u0000" + block.files.itemId();
            if (fileChangeBlocks.get(identity) != block) continue;
            FileChangeRecord updated = turnChangesProvider.apply(block.turnId, block.files);
            if (updated != null && !updated.files().isEmpty() && !updated.equals(block.files)) {
                displayOnly(() -> renderFileChanges(block, block.turnId, updated));
            }
        }
    }

    private void renderFileChanges(FileChangeBlock block, String turnId, FileChangeRecord files) {
        renderFileChanges(block, turnId, files, null);
    }

    private void renderFileChanges(FileChangeBlock block, String turnId, FileChangeRecord files,
            ChangedFilesList.Box relabel) {
        boolean followTail = !displayOnlyUpdate && shouldFollowTail();
        repairScrollStateIfNeeded(null);
        int topOffset = text.getOffsetAtLine(text.getTopIndex());
        Point selection = text.getSelection();
        boolean reservedSlot = block.length == 0 && block.files != null && block.insertions.isEmpty();
        if (reservedSlot) {
            // A previously empty request reserved its position before the next
            // separator was appended. Add only the missing leading line break.
            if (block.start > 0 && !"\n".equals(text.getText(block.start - 1, block.start - 1))) {
                block.prefix = "\n\n";
            } else if (block.start == 1 || block.start > 1
                    && !"\n\n".equals(text.getText(block.start - 2, block.start - 1))) {
                block.prefix = "\n";
            }
        }
        String header = UiMessages.text("view.changes.historyTitle", files.files().size());
        StringBuilder replacement = new StringBuilder(block.prefix);
        List<FileChangeAction> links = new ArrayList<>();
        FileChangeRecord visible = files.files().size() <= 20 ? files
                : new FileChangeRecord(files.itemId(), files.files().subList(0, 20));
        List<ChangedFileAction> actions = relabel == null ? changedFileActions.apply(turnId, visible)
                : relabel.rows().stream().map(ChangedFilesList.Row::action).toList();
        int shown = Math.min(actions.size(), 20);
        Rendered answer = fullChangeAnswer(block, files);
        ChangedFilesList.Match match = answer != null && shown == files.files().size()
                ? ChangedFilesList.match(answer, actions) : null;
        List<ChangedFilesList.Entry> matches = match == null ? List.of() : match.entries();
        StringBuilder insert = new StringBuilder();
        List<FileChangeAction> insertedLinks = new ArrayList<>();
        int anchor = match == null && shown > 0 && answer != null
                ? ChangedFilesList.summaryAnchor(answer, files.files().size()) : -1;
        int insertAt = match != null ? match.from() : anchor >= 0 ? anchor : answer == null ? -1 : answer.text().length();
        int replace = match == null ? 0 : match.to() - match.from();
        String compare = "[" + (shown < files.files().size()
                ? UiMessages.text("view.changes.all", files.files().size())
                : UiMessages.text("view.changes.turnDiff")) + "]";
        Runnable compareTurn = relabel != null ? relabel.compare()
                : turnChangesHandler == null ? allChangesHandler : turnChangesHandler.apply(turnId, files);
        block.box = null;
        if (block.answer != null) block.answer.fileBox = null;
        if (shown > 0) {
            var rows = match == null ? actions.subList(0, shown).stream()
                    .map(action -> new ChangedFilesList.Row(action, "")).toList()
                    : matches.stream().map(row -> new ChangedFilesList.Row(row.action(), row.detail())).toList();
            block.box = new ChangedFilesList.Box(
                    match == null ? anchor : match.from(), match == null ? anchor : match.to(),
                    answer != null && match == null && anchor < 0,
                    ChangedFilesList.captions(rows, changedFilePath), compare, compareTurn);
            if (answer != null) block.answer.fileBox = block.box;
        }
        if (block.box != null && answer != null) {
            String prefix = match != null ? "text  " : anchor >= 0 ? "\ntext  "
                    : "\n\n" + UiMessages.text("view.changes.compactTitle") + "\ntext  ";
            fileBoxHeader(insert, insertedLinks, block.box, prefix);
            compactFileRows(insert, insertedLinks, block.box.rows());
        } else {
            if (block.box != null) header = UiMessages.text("view.changes.compactTitle");
            replacement.append(header);
            if (block.box != null) {
                fileBoxHeader(replacement, links, block.box, "\ntext  ");
                compactFileRows(replacement, links, block.box.rows());
            } else {
                replacement.append('\n').append(compactForView(files.summary(), 750, 2_250)).append('\n');
                links.add(new FileChangeAction(replacement.length(), compare, compare, compareTurn));
                replacement.append(compare).append('\n');
            }
        }
        int oldLength = block.length;
        text.setRedraw(false);
        try {
            // The selected row may be enriched after we shortened it. Undo
            // our display-only span before matching the canonical Markdown again.
            for (var span : block.insertions.reversed()) {
                int at = block.answer.bodyStart + span.offset();
                selection = replaceFileSpan(at, span.length(), span.original(), selection);
                topOffset = adjustReplacedOffset(topOffset, at, span.length(), span.original().length());
                block.answer.bodyLength += span.original().length() - span.length();
                restoreFileSpan(block.answer.role, at, span);
            }
            block.insertions.clear();
            int added = 0;
            if (!insert.isEmpty()) {
                int at = block.answer.bodyStart + insertAt;
                String value = insert.toString();
                var saved = saveFileSpan(at, replace, insertAt, value.length(), match != null && match.fenced());
                selection = replaceFileSpan(at, replace, value, selection);
                topOffset = adjustReplacedOffset(topOffset, at, replace, value.length());
                added = value.length() - replace;
                block.answer.bodyLength += added;
                block.insertions.add(saved);
                styleCompactFileRows(at, value);
                for (FileChangeAction link : insertedLinks) {
                    registerTextAction(at + link.offset, link.label, link.tooltip, link.run);
                }
            }
            // On the first render this block is not in the offset map yet.
            if (block.files == null) block.start += added;
            int start = block.start;
            selection = replaceFileSpan(start, oldLength, replacement.toString(), selection);
            topOffset = adjustReplacedOffset(topOffset, start, oldLength, replacement.length());
            // A zero-length reserved slot shifts with an insertion at its start.
            block.start = start;
            block.length = replacement.length();
            block.files = files;
            if (insert.isEmpty()) {
                int headerStart = start + block.prefix.length();
                stylePlainBody(Role.FILES, headerStart + header.length() + 1,
                        block.length - block.prefix.length() - header.length() - 1);
                StyleRange style = new StyleRange(headerStart, header.length(), headerForeground(Role.FILES), null, SWT.BOLD);
                style.font = chatFont;
                text.setStyleRange(style);
                styleLines(Role.FILES, headerStart, header.length() + 1, true);
            }
            if (block.box != null && answer == null) styleCompactFileRows(start, replacement.toString());
            for (FileChangeAction link : links) {
                registerTextAction(start + link.offset, link.label, link.tooltip, link.run);
            }
            if (oldLength > 0 || reservedSlot || !block.insertions.isEmpty()) {
                text.setSelection(selection.x, selection.y);
                if (!followTail) restoreTopIndex(text.getLineAtOffset(topOffset));
            }
        } finally {
            text.setRedraw(true);
        }
        if (followTail) {
            scrollToEnd();
            if (oldLength > 0 || reservedSlot) trimTranscriptIfNeeded();
        } else if (!displayOnlyUpdate) setOutputPending(true);
    }

    private InsertedSpan saveFileSpan(int at, int length, int offset, int inserted, boolean fenced) {
        if (length == 0) return new InsertedSpan(offset, inserted, "", null, List.of(), false);
        StyleRange[] styles = text.getStyleRanges(at, length);
        for (var style : styles) style.start -= at;
        var links = renderedFileLinks.stream()
                .filter(link -> link.start < at + length && link.start + link.length > at)
                .map(link -> new RenderedFileLink(link.start - at, link.length, link.link)).toList();
        return new InsertedSpan(offset, inserted, text.getText(at, at + length - 1), styles, links, fenced);
    }

    private void restoreFileSpan(Role role, int at, InsertedSpan span) {
        int length = span.original().length();
        if (length == 0) return;
        styleLines(role, at, length);
        if (span.fenced()) styleCodeBlockLines(at, length);
        for (var style : span.styles()) {
            style.start += at;
            text.setStyleRange(style);
        }
        if (!span.links().isEmpty()) {
            for (var link : span.links()) {
                renderedFileLinks.add(new RenderedFileLink(at + link.start, link.length, link.link));
            }
            renderedFileLinks.sort(java.util.Comparator.comparingInt(link -> link.start));
        }
    }

    private void fileBoxHeader(StringBuilder out, List<FileChangeAction> links,
            ChangedFilesList.Box box, String prefix) {
        String copy = "[" + UiMessages.text("view.web.copyCode") + "]";
        var copyFiles = new TranscriptDisplay.CopyAction(() -> copyToClipboard(box.text()));
        compactFilePart(out, links, prefix, copy, copy, "", copyFiles, false);
        compactFilePart(out, links, "  ", box.compareLabel(), box.compareLabel(), "", box.compare(), false);
    }

    private void styleCompactFileRows(int start, String value) {
        // Leave the heading and its copy/compare line in the transcript style.
        int line = value.startsWith("text  ") ? 0 : value.indexOf("\ntext  ") + 1;
        int body = value.indexOf('\n', line) + 1;
        if (body <= 0 || body >= value.length()) return;
        StyleRange code = new StyleRange(start + body, value.length() - body, codeForeground, null);
        code.font = codeFont;
        text.setStyleRange(code);
        styleCodeBlockLines(start + body, value.length() - body);
    }

    private void compactFileRows(StringBuilder out, List<FileChangeAction> links, List<ChangedFilesList.Row> rows) {
        String diff = "[" + UiMessages.text("view.changes.diff") + "]";
        String reveal = "[" + UiMessages.text("view.changes.reveal") + "]";
        for (var row : rows) {
            ChangedFileAction action = row.action();
            String name = row.caption();
            if (name.isBlank()) continue;
            compactFilePart(out, links, "\n" + action.marker() + " ",
                    name, action.tooltip(), name, action.compare(), true);
            out.append(row.detail());
            compactFilePart(out, links, "  ", diff, action.tooltip(), name, action.compare(), false);
            compactFilePart(out, links, " ", reveal, name, name, action.reveal(), false);
        }
        // Separate the synthetic rows from the subsequent answer section or the compare footer.
        out.append('\n');
    }

    private void compactFilePart(StringBuilder out, List<FileChangeAction> links, String prefix,
            String label, String tooltip, String context, Runnable handler, boolean path) {
        out.append(prefix);
        links.add(new FileChangeAction(out.length(), label, tooltip,
                new ChangedFilesList.InlineButton(context, handler, path, !context.isBlank())));
        out.append(label);
    }

    private Rendered fullChangeAnswer(FileChangeBlock block, FileChangeRecord files) {
        if (block.answer == null || block.answer.literal || !TurnFileChanges.SUMMARY_ID.equals(files.itemId())) {
            return null;
        }
        String source = block.answer.sourceText;
        if (source == null || source.length() > MESSAGE_HEAD_CHARS + MESSAGE_TAIL_CHARS) return null;
        Rendered view = ConversationMarkdown.render(source, true);
        // Do not address text that was compacted or partially trimmed in SWT.
        if (view.text().isEmpty() || view.text().lines().limit(MIN_TARGET_TRANSCRIPT_LINES).count()
                >= MIN_TARGET_TRANSCRIPT_LINES) return null;
        if (block.insertions.isEmpty() && (view.text().length() != block.answer.bodyLength
                || !view.text().equals(text.getText(block.answer.bodyStart,
                        block.answer.bodyStart + block.answer.bodyLength - 1)))) return null;
        return view;
    }

    private Point replaceFileSpan(int start, int oldLength, String value, Point selection) {
        int oldEnd = start + oldLength;
        int delta = value.length() - oldLength;
        updateFileLinkOffsets(start, oldLength, value.length());
        replaceTranscriptRange(start, oldLength, value, "update file changes");
        for (ActivityBlock activity : activityBlocks) {
            if (activity.start >= oldEnd) activity.start += delta;
        }
        for (MessageBlock message : messageBlocks) {
            if (message.start >= oldEnd) {
                message.start += delta;
                message.actionStart += delta;
                message.bodyStart += delta;
            }
        }
        if (streamingBlockStart >= oldEnd) streamingBlockStart += delta;
        if (streamingBodyStart >= oldEnd) streamingBodyStart += delta;
        return new Point(adjustReplacedOffset(selection.x, start, oldLength, value.length()),
                adjustReplacedOffset(selection.y, start, oldLength, value.length()));
    }

    private static int adjustReplacedOffset(int offset, int start, int oldLength, int newLength) {
        if (oldLength == 0) return offset < start ? offset : offset + newLength;
        if (offset <= start) return offset;
        if (offset >= start + oldLength) return offset + newLength - oldLength;
        return start + Math.min(offset - start, newLength);
    }

    private void appendMessage(Role role, String label, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        if (hidden(role)) {
            return;
        }
        String compact = (conversationOnly ? value : compactForView(value, MESSAGE_HEAD_CHARS, MESSAGE_TAIL_CHARS)).strip();
        if (compact.isEmpty()) {
            return;
        }
        finishStreaming();
        boolean followTail = shouldFollowTail();
        ActivityBlock live = detachLiveActivity();
        appendSeparator();
        MessageBlock messageBlock = appendHeader(role, label);
        appendBody(messageBlock, value.strip(), ConversationMarkdown.render(compact, showsTables(role)));
        if (role == Role.ASSISTANT || role == Role.PLAN) {
            appendQuestionActions(value, text.getCharCount());
        }
        attachLiveActivity(live);
        if (followTail) {
            scrollToEnd();
            trimTranscriptIfNeeded();
        } else {
            setOutputPending(true);
        }
    }

    // A history page is already bounded. Do not compact it a second time,
    // present reply actions or interpret command output as conversation.
    long appendHistoryItem(Role role, String label, String source, Rendered rendered) {
        appendSeparator();
        MessageBlock block = appendHeader(role, label);
        appendBody(block, source, rendered);
        return block.id;
    }

    private void appendBody(MessageBlock block, String source, Rendered rendered) {
        block.literal = rendered == null;
        block.sourceText = source;
        String shown = rendered == null ? source : rendered.text();
        block.bodyLength = shown.length();
        text.append(shown);
        if (!shown.endsWith("\n")) text.append("\n");
        if (rendered == null) stylePlainBody(block.role, block.bodyStart, shown.length());
        else styleBody(block.role, block.bodyStart, shown.length(), rendered);
    }

    private void appendSeparator() {
        int count = text.getCharCount();
        if (count == 0) {
            return;
        }
        if (!"\n".equals(text.getText(count - 1, count - 1))) {
            text.append("\n");
        }
        int after = text.getCharCount();
        if (after < 2 || !"\n\n".equals(text.getText(after - 2, after - 1))) {
            text.append("\n");
        }
    }

    private MessageBlock appendHeader(Role role, String label) {
        pendingAnswer = null;
        String safeLabel = label == null || label.isBlank() ? label(role) : label;
        int start = text.getCharCount();
        boolean copyable = isCopyableMessage(role, safeLabel);
        String copyLabel = copyable ? "[" + UiMessages.text("view.message.copy") + "]" : "";
        String header = copyable ? safeLabel + "  " + copyLabel : safeLabel;
        text.append(header + "\n");
        StyleRange style = new StyleRange(start, header.length(), headerForeground(role), null, SWT.BOLD);
        style.font = chatFont;
        text.setStyleRange(style);
        styleLines(role, start, header.length() + 1, true);
        if (!copyable) {
            MessageBlock plain = new MessageBlock(role, safeLabel, start, start, 0, text.getCharCount());
            messageBlocks.add(plain);
            return plain;
        }
        int actionStart = start + header.length() - copyLabel.length();
        StyleRange actionStyle = new StyleRange(
                actionStart, copyLabel.length(), headerForeground(role), auxiliaryBackground, SWT.BOLD);
        actionStyle.font = chatFont;
        actionStyle.borderStyle = SWT.BORDER_SOLID;
        actionStyle.borderColor = borderColor;
        actionStyle.underline = true;
        actionStyle.underlineStyle = SWT.UNDERLINE_LINK;
        text.setStyleRange(actionStyle);
        MessageBlock block = new MessageBlock(
                role, safeLabel, start, actionStart, copyLabel.length(), text.getCharCount());
        messageBlocks.add(block);
        if (role == Role.ASSISTANT && !conversationOnly) pendingAnswer = block;
        return block;
    }

    private static boolean isCopyableMessage(Role role, String label) {
        return isCopyableRole(role) && !(role == Role.SYSTEM && "Thread".equals(label));
    }

    static boolean isCopyableRole(Role role) {
        return isConversationRole(role) || role == Role.SYSTEM;
    }

    private void appendStreamingBody(String delta) {
        boolean followTail = shouldFollowTail();
        if (streamingDisplaySuspended) {
            return;
        }
        if (!followTail) {
            setOutputPending(true);
            String paused = UiMessages.text("view.output.followPaused") + "\n";
            replaceStreamRange(streamingBodyStart, streamingBodyLength, paused);
            streamingBodyLength = paused.length();
            stylePlainBody(streamingRole, streamingBodyStart, streamingBodyLength);
            streamingDisplaySuspended = true;
            if (streamingMessageBlock != null) {
                streamingMessageBlock.bodyLength = streamingBodyLength;
            }
            return;
        }
        if (streamingSource.truncated()) {
            String progress = streamingSource.progressText();
            replaceStreamRange(streamingBodyStart, streamingBodyLength, progress);
            streamingBodyLength = progress.length();
            stylePlainBody(streamingRole, streamingBodyStart, streamingBodyLength);
            streamingDisplaySuspended = true;
        } else {
            int start = streamingBodyStart + streamingBodyLength;
            replaceStreamRange(start, 0, delta);
            streamingBodyLength += delta.length();
            stylePlainBody(streamingRole, start, delta.length());
        }
        if (streamingMessageBlock != null) {
            streamingMessageBlock.bodyLength = streamingBodyLength;
        }
        if (followTail) {
            scrollToEnd();
            trimTranscriptIfNeeded();
        }
    }

    private void replaceStreamingBody(boolean followTail, boolean finished) {
        int remainingBudget = Math.max(512, MAX_TRANSCRIPT_CHARS - streamingBodyStart - 2);
        String source = conversationOnly ? streamingSource.viewText()
                : compactToBudget(streamingSource.viewText(), remainingBudget);
        Rendered rendered = ConversationMarkdown.render(source, finished && showsTables(streamingRole));
        replaceStreamRange(streamingBodyStart, streamingBodyLength, rendered.text());
        streamingBodyLength = rendered.text().length();
        if (streamingMessageBlock != null) {
            streamingMessageBlock.bodyLength = streamingBodyLength;
        }
        styleBody(streamingRole, streamingBodyStart, streamingBodyLength, rendered);
        if (followTail) {
            scrollToEnd();
        }
    }

    private static boolean showsTables(Role role) {
        return role == Role.ASSISTANT || role == Role.PLAN;
    }

    static String compactToBudget(String value, int budget) {
        String source = value == null ? "" : value;
        int safeBudget = Math.max(128, budget);
        if (source.length() <= safeBudget) {
            return source;
        }
        // Reserve room for the localized count, including grouping separators.
        // Truncating the rendered result would silently discard its final digits.
        int markerLimit = UiMessages.text("view.output.omitted", source.length()).length() + 4;
        int usable = safeBudget - markerLimit;
        int head = usable / 3;
        int tail = usable - head;
        if (Character.isHighSurrogate(source.charAt(head - 1))) head--;
        if (Character.isLowSurrogate(source.charAt(source.length() - tail))) tail--;
        return compactForView(source, head, tail);
    }

    private void stylePlainBody(Role role, int start, int length) {
        if (length <= 0) {
            return;
        }
        StyleRange base = new StyleRange(start, length, foreground, null);
        base.font = chatFont;
        text.setStyleRange(base);
        styleLines(role, start, length);
    }

    private void styleBody(Role role, int start, int length, Rendered rendered) {
        if (length <= 0) {
            return;
        }
        StyleRange base = new StyleRange(start, length, foreground, null);
        base.font = chatFont;
        text.setStyleRange(base);
        styleLines(role, start, length);

        for (CodeRange range : rendered.codeRanges()) {
            if (range.length() <= 0 || range.start() < 0 || range.start() + range.length() > length) {
                continue;
            }
            int absoluteStart = start + range.start();
            StyleRange code = new StyleRange(
                    absoluteStart,
                    range.length(),
                    codeForeground,
                    range.block() ? null : codeBackground);
            code.font = codeFont;
            if (range.block()) {
                styleCodeBlockLines(absoluteStart, range.length());
            } else {
                code.borderStyle = SWT.BORDER_SOLID;
                code.borderColor = borderColor;
            }
            text.setStyleRange(code);
        }
        boolean linksOutOfOrder = false;
        for (FileLink fileLink : rendered.fileLinks()) {
            if (!fileLinksEnabled) break;
            if (fileLink.length() <= 0 || fileLink.start() < 0
                    || fileLink.start() + fileLink.length() > length) {
                continue;
            }
            int absoluteStart = start + fileLink.start();
            CodeRange containingCode = containingCodeRange(rendered.codeRanges(), fileLink);
            boolean inlineCode = containingCode != null && !containingCode.block();
            StyleRange linkStyle = new StyleRange(
                    absoluteStart,
                    fileLink.length(),
                    assistantHeader,
                    inlineCode ? codeBackground : null);
            linkStyle.font = containingCode == null ? chatFont : codeFont;
            if (inlineCode) {
                linkStyle.borderStyle = SWT.BORDER_SOLID;
                linkStyle.borderColor = borderColor;
            }
            linkStyle.underline = true;
            linkStyle.underlineStyle = SWT.UNDERLINE_LINK;
            text.setStyleRange(linkStyle);
            linksOutOfOrder |= !renderedFileLinks.isEmpty() && absoluteStart < renderedFileLinks.getLast().start;
            renderedFileLinks.add(new RenderedFileLink(absoluteStart, fileLink.length(), fileLink));
        }
        // Appending in position order is already sorted. Earlier details can
        // insert links before later replies; restore order once for binary lookup.
        if (linksOutOfOrder) {
            renderedFileLinks.sort(java.util.Comparator.comparingInt(value -> value.start));
        }
        for (Table table : rendered.tables()) {
            RenderedTable formatted = new RenderedTable(start + table.start(), table);
            renderedTables.add(formatted);
            measureTable(formatted);
        }
    }

    private void measureTable(RenderedTable formatted) {
        Table table = formatted.table;
        int columns = table.rows().getFirst().size();
        int[] widths = new int[columns];
        int shift = formatted.start - table.start();
        GC gc = new GC(text);
        try {
            for (List<Cell> row : table.rows()) {
                for (int column = 0; column < row.size(); column++) {
                    Cell cell = row.get(column);
                    int start = shift + cell.start();
                    if (cell.length() > 0) {
                        widths[column] = Math.max(widths[column], cellWidth(gc, start, cell.length()));
                    }
                }
            }
            gc.setFont(chatFont);
            int gap = gc.stringExtent("  ").x;
            int separator = gc.stringExtent(ConversationMarkdown.TABLE_SEPARATOR.substring(1)).x;
            // Tab positions are relative to the text area, before the line indent.
            int position = ASSISTANT_INDENT;
            for (int column = 0; column < columns - 1; column++) {
                position += widths[column] + gap;
                formatted.stops[column] = position;
                position += separator;
            }
            formatted.width = position + widths[columns - 1] + gap;
        } finally {
            gc.dispose();
        }
        layoutTables(List.of(formatted), true);
    }

    private int cellWidth(GC gc, int start, int length) {
        int width = 0;
        for (StyleRange style : text.getStyleRanges(start, length)) {
            gc.setFont(style.font == null ? chatFont : style.font);
            width += gc.stringExtent(text.getText(style.start, style.start + style.length - 1)).x;
        }
        return width;
    }

    private void layoutTables() {
        layoutTables(renderedTables, false);
    }

    /**
     * Changing tab stops hides and shows the scroll bar, and SWT then sends Resize before
     * setLineTabStops returns. Ignore that nested event: handling it here recurses without end.
     */
    private void layoutTables(List<RenderedTable> tables, boolean refresh) {
        if (layingOutTables) return;
        layingOutTables = true;
        try {
            int available = tableAreaWidth();
            for (RenderedTable table : tables) layoutTable(table, available, refresh);
            // The scroll bar may have taken some width. Only release alignment here, never
            // restore it, so a table that fits only without the bar cannot alternate.
            int settled = tableAreaWidth();
            if (settled < available) {
                for (RenderedTable table : renderedTables) {
                    if (table.width > settled) layoutTable(table, settled, false);
                }
            }
        } finally {
            layingOutTables = false;
        }
    }

    private int tableAreaWidth() {
        return text.getClientArea().width - text.getLeftMargin() - text.getRightMargin();
    }

    private void layoutTable(RenderedTable table, int available, boolean refresh) {
        boolean fits = table.width <= available;
        if (!refresh && fits == table.aligned) return;
        int line = text.getLineAtOffset(table.start);
        if (table.stops.length > 0) {
            text.setLineTabStops(line, table.table.rows().size(), fits ? table.stops : null);
        }
        text.setLineBackground(line, 1, codeBackground);
        table.aligned = fits;
    }

    private static final class RenderedTable {
        private int start;
        private final Table table;
        private final int[] stops;
        private int width;
        private boolean aligned;

        private RenderedTable(int start, Table table) {
            this.start = start;
            this.table = table;
            stops = new int[table.rows().getFirst().size() - 1];
        }

        private int end() {
            return start + table.end() - table.start();
        }
    }

    private static CodeRange containingCodeRange(List<CodeRange> ranges, FileLink link) {
        for (CodeRange range : ranges) {
            if (link.start() >= range.start()
                    && link.start() + link.length() <= range.start() + range.length()) {
                return range;
            }
        }
        return null;
    }

    private void updateFileLinkOffsets(int start, int oldLength, int newLength) {
        int oldEnd = start + Math.max(0, oldLength);
        int delta = newLength - oldLength;
        renderedFileLinks.removeIf(link -> link.start < oldEnd && link.start + link.length > start);
        textActions.removeIf(action -> action.start < oldEnd && action.start + action.length > start);
        for (TextAction action : textActions) {
            if (action.start >= oldEnd) action.start += delta;
        }
        for (FileChangeBlock block : fileChangeBlocks.values()) {
            if (block.start >= oldEnd) block.start += delta;
        }
        for (TurnAnchor anchor : turnAnchors) {
            if (anchor.start >= oldEnd) anchor.start += delta;
        }
        if (delta == 0) {
            return;
        }
        for (RenderedFileLink link : renderedFileLinks) {
            if (link.start >= oldEnd) {
                link.start += delta;
            }
        }
    }

    private void styleCodeBlockLines(int offset, int length) {
        if (length <= 0 || text.getCharCount() == 0) {
            return;
        }
        int safeOffset = Math.max(0, Math.min(offset, text.getCharCount() - 1));
        int endOffset = Math.max(safeOffset,
                Math.min(offset + length - 1, text.getCharCount() - 1));
        int startLine = text.getLineAtOffset(safeOffset);
        int endLine = text.getLineAtOffset(endOffset);
        int lineCount = endLine - startLine + 1;
        text.setLineBackground(startLine, lineCount, codeBackground);
    }

    private void styleLines(Role role, int offset, int length) {
        styleLines(role, offset, length, false);
    }

    private void styleLines(Role role, int offset, int length, boolean heading) {
        if (text.getCharCount() == 0) {
            return;
        }
        int safeOffset = Math.max(0, Math.min(offset, text.getCharCount() - 1));
        int endOffset = Math.max(safeOffset,
                Math.min(offset + Math.max(0, length - 1), text.getCharCount() - 1));
        int startLine = text.getLineAtOffset(safeOffset);
        int endLine = text.getLineAtOffset(endOffset);
        int lineCount = endLine - startLine + 1;
        boolean user = role == Role.USER;
        // Align only the user header to the right. Right-aligned bodies break
        // the readability of multiline instructions, tables and pasted code.
        text.setLineAlignment(startLine, lineCount, user && heading ? SWT.RIGHT : SWT.LEFT);
        text.setLineIndent(startLine, lineCount, user ? USER_INDENT : ASSISTANT_INDENT);
        text.setLineWrapIndent(startLine, lineCount, user ? USER_INDENT : ASSISTANT_INDENT);
        text.setLineBackground(startLine, lineCount, background(role));
    }

    private Color background(Role role) {
        return switch (role) {
        case USER -> userBackground;
        case PLAN -> planBackground;
        case COMMAND, FILES, SYSTEM, REASONING -> auxiliaryBackground;
        case ASSISTANT -> null;
        };
    }

    private Color headerForeground(Role role) {
        return switch (role) {
        case USER -> userHeader;
        case PLAN -> planHeader;
        case COMMAND, FILES, SYSTEM, REASONING -> auxiliaryHeader;
        case ASSISTANT -> assistantHeader;
        };
    }

    private Color own(RGB rgb) {
        Color color = new Color(text.getDisplay(), rgb);
        ownedColors.add(color);
        return color;
    }

    private boolean isAtEnd() {
        if (text.isDisposed()) {
            return false;
        }
        ScrollBar bar = text.getVerticalBar();
        return bar == null || isAtEnd(bar.getSelection(), bar.getMaximum(), bar.getThumb());
    }

    static boolean isAtEnd(int selection, int maximum, int thumb) {
        return selection + thumb >= maximum - 1;
    }

    private boolean shouldFollowTail() {
        return !text.isDisposed() && autoScrollEnabled;
    }

    static boolean shouldFollowTail(boolean enabled, boolean userDetached,
            int selection, int maximum, int thumb) {
        // Follow output is the single source of truth. When enabled, new output
        // follows regardless of the current scrollbar position. When disabled,
        // no implicit scroll is allowed even if the viewport already sits at the end.
        return enabled;
    }

    private void scrollToEnd() {
        if (!text.isDisposed()) {
            programmaticScroll = true;
            try {
                text.setTopIndex(Math.max(0, text.getLineCount() - 1));
                setOutputPending(false);
            } finally {
                programmaticScroll = false;
            }
        }
    }

    private void setOutputPending(boolean pending) {
        if (outputPending == pending) {
            return;
        }
        outputPending = pending;
        outputPendingListener.accept(pending);
    }

    private String historyNoticeText() {
        return UiMessages.text("view.history.omitted") + "  ["
                + UiMessages.text("view.history.details") + "]\n\n";
    }

    private void installHistoryAction(int start, String notice) {
        String label = "[" + UiMessages.text("view.history.details") + "]";
        int offset = start + notice.lastIndexOf(label);
        registerTextAction(offset, label, () -> historyDetailsHandler.accept(omittedTurnId));
    }

    private void appendQuestionActions(String source, int offset) {
        List<RequestUserInputSupport.Request> questions = TextQuestionSupport.parseAll(source);
        int index = 0;
        for (RequestUserInputSupport.Request request : questions) {
            // A single assistant item can contain multiple independent questions.
            // Each action captures ITS OWN immutable request, not the latest item.
            String label = "[" + UiMessages.text("view.question.reply")
                    + (questions.size() > 1 ? " " + (++index) + "/" + questions.size() : "") + "]";
            String value = "\n" + label + "\n";
            replaceStreamRange(offset, 0, value);
            stylePlainBody(Role.SYSTEM, offset, value.length());
            registerTextAction(offset + 1, label, () -> questionReplyHandler.accept(request));
            offset += value.length();
        }
    }

    private void registerTextAction(int start, String label, Runnable run) {
        registerTextAction(start, label, label, run);
    }

    private void registerTextAction(int start, String label, String tooltip, Runnable run) {
        TextAction action = new TextAction(start, label, tooltip, run);
        textActions.add(action);
        boolean file = run instanceof ChangedFilesList.InlineButton button && !button.context().isBlank();
        boolean inCode = run instanceof ChangedFilesList.InlineButton button && button.codeSurface();
        StyleRange style = new StyleRange(start, label.length(), inCode ? codeLink : assistantHeader,
                file ? null : auxiliaryBackground, file ? 0 : SWT.BOLD);
        style.font = inCode ? codeFont : chatFont;
        style.underline = true;
        style.underlineStyle = SWT.UNDERLINE_LINK;
        if (!file) {
            style.borderStyle = SWT.BORDER_SOLID;
            style.borderColor = borderColor;
        }
        text.setStyleRange(style);
    }

    private TextAction textActionAt(int offset) {
        for (TextAction action : textActions) {
            if (offset >= action.start && offset < action.start + action.length) return action;
        }
        return null;
    }

    private static final class TurnAnchor {
        private int start;
        private final String turnId;
        private TurnAnchor(int start, String turnId) {
            this.start = start;
            this.turnId = turnId;
        }
    }

    private static String renderedTurnId(TurnTranscript turn) {
        String id = turn == null ? null : turn.id();
        return id == null || id.isBlank() || "history-omitted".equals(id) ? null : id;
    }

    private static final class TextAction {
        private int start;
        private final int length;
        private final String label;
        private final String tooltip;
        private final Runnable run;
        private TextAction(int start, String label, String tooltip, Runnable run) {
            this.start = start;
            this.length = label.length();
            this.label = label;
            this.tooltip = tooltip;
            this.run = run;
        }
    }

    private void appendHistoryNotice() {
        String notice = historyNoticeText();
        int start = text.getCharCount();
        text.append(notice);
        leadingOmissionLength = notice.length();
        stylePlainBody(Role.SYSTEM, start, notice.length());
        installHistoryAction(start, notice);
    }

    private void trimTranscriptIfNeeded() {
        trimTranscriptIfNeeded(false);
    }

    private void trimTranscriptIfNeeded(boolean force) {
        if (conversationOnly) {
            return; // The conversation view is bounded when rendered, not trimmed while reading.
        }
        int count = text.getCharCount();
        if (!force && count <= MAX_TRANSCRIPT_CHARS
                && Math.abs(count - lastTrimCheckCharCount) < TRIM_CHECK_INTERVAL_CHARS) {
            return;
        }
        lastTrimCheckCharCount = count;
        int lineCount = text.getLineCount();
        int targetLineBudget = targetTranscriptLines(
                text.getClientArea().height, text.getLineHeight());
        int maxLineBudget = maxTranscriptLines(
                text.getClientArea().height, text.getLineHeight());
        if (count <= MAX_TRANSCRIPT_CHARS && lineCount <= maxLineBudget) {
            return;
        }
        int candidate = Math.max(leadingOmissionLength, count - TARGET_TRANSCRIPT_CHARS);
        if (lineCount > maxLineBudget) {
            int targetStartLine = Math.max(0, lineCount - targetLineBudget);
            candidate = Math.max(candidate, text.getOffsetAtLine(targetStartLine));
        }
        int scanEnd = Math.min(count - 1, candidate + 4_096);
        int cut = candidate;
        if (candidate <= scanEnd) {
            String scan = text.getText(candidate, scanEnd);
            int newline = scan.indexOf('\n');
            if (newline >= 0) {
                cut = candidate + newline + 1;
            }
        }
        for (RenderedTable table : renderedTables) {
            if (table.start < cut && cut < table.end()) {
                // Keep the header when the transcript window reaches partway into a table.
                cut = table.start;
                break;
            }
        }
        if (streamingBlockStart >= 0 && streamingBlockStart < cut) {
            cut = streamingBlockStart;
        }
        for (ActivityBlock block : activityBlocks) {
            if (block.start < cut && block.start + block.length > cut) {
                cut = block == activeActivity ? block.start : block.start + block.length;
                break;
            }
        }
        if (activeActivity != null && activeActivity.start < cut) {
            cut = activeActivity.start;
        }
        // Keep a merged list and the owning answer together. Never leave
        // orphaned comparison links or stale relative offsets after a trim.
        for (var files : fileChangeBlocks.values()) {
            if (files.answer != null && files.answer.start < cut) {
                if (!files.insertions.isEmpty() && cut < files.start + files.length) {
                    if (count - files.answer.start < MAX_TRANSCRIPT_CHARS
                            && lineCount - text.getLineAtOffset(files.answer.start) < maxLineBudget) {
                        cut = files.answer.start;
                        continue;
                    }
                    cut = files.start + files.length;
                }
                files.answer = null;
            }
        }
        if (cut <= leadingOmissionLength) {
            return;
        }
        String notice = historyNoticeText();
        for (TurnAnchor anchor : turnAnchors) {
            if (anchor.start < cut) omittedTurnId = anchor.turnId;
        }
        replaceTranscriptRange(0, cut, notice, "trim transcript");
        int delta = notice.length() - cut;
        leadingOmissionLength = notice.length();

        int trimOffset = cut;
        turnAnchors.removeIf(anchor -> anchor.start < trimOffset);
        for (TurnAnchor anchor : turnAnchors) anchor.start += delta;
        activityBlocks.removeIf(block -> block.start < trimOffset);
        for (ActivityBlock block : activityBlocks) {
            block.start += delta;
        }
        // A line-budget cut can remove a header while leaving the end of
        // the message on screen. Keep the same ID and original Markdown for
        // paging and copy, but never leave a clickable phantom header.
        messageBlocks.removeIf(block -> block.start < trimOffset && block.bodyStart + block.bodyLength <= trimOffset);
        for (MessageBlock block : messageBlocks) {
            if (block.start < trimOffset) {
                block.start = block.actionStart = trimOffset;
                block.actionLength = 0;
                int removed = Math.max(0, trimOffset - block.bodyStart);
                block.bodyStart += removed;
                block.bodyLength -= removed;
            }
            block.start += delta;
            block.actionStart += delta;
            block.bodyStart += delta;
        }
        textActions.removeIf(action -> action.start < trimOffset);
        for (TextAction action : textActions) action.start += delta;
        renderedFileLinks.removeIf(link -> link.start < trimOffset);
        for (RenderedFileLink link : renderedFileLinks) {
            link.start += delta;
        }
        fileChangeBlocks.values().removeIf(block -> block.start < trimOffset);
        for (FileChangeBlock block : fileChangeBlocks.values()) block.start += delta;
        if (streamingBlockStart >= cut) {
            streamingBlockStart += delta;
        }
        if (streamingBodyStart >= cut) {
            streamingBodyStart += delta;
        }
        stylePlainBody(Role.SYSTEM, 0, notice.length());
        installHistoryAction(0, notice);
        lastTrimCheckCharCount = text.getCharCount();
    }

    static int historyMessageStart(List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return 0;
        }
        int countLimitedStart = Math.max(0, messages.size() - HISTORY_MESSAGE_LIMIT);
        long total = 0L;
        for (int index = messages.size() - 1; index >= 0; index--) {
            Message message = messages.get(index);
            total += estimatedMessageChars(message);
            if (total > HISTORY_RENDER_BUDGET) {
                return Math.max(countLimitedStart, Math.min(messages.size() - 1, index + 1));
            }
        }
        return countLimitedStart;
    }

    static int conversationMessageStart(List<Message> messages) {
        if (messages == null) return 0;
        long total = 0L;
        for (int index = messages.size() - 1; index >= 0; index--) {
            Message message = messages.get(index);
            if (message == null || !isConversationRole(message.role())) continue;
            total += estimatedMessageChars(message);
            if (total > CONVERSATION_RENDER_BUDGET) return Math.min(messages.size() - 1, index + 1);
        }
        return 0;
    }

    static int conversationTurnStart(List<TurnTranscript> turns) {
        if (turns == null) return 0;
        long total = 0L;
        for (int index = turns.size() - 1; index >= 0; index--) {
            TurnTranscript turn = turns.get(index);
            if (turn == null) continue;
            for (Message message : turn.conversationMessages()) {
                if (message != null && isConversationRole(message.role())) total += estimatedMessageChars(message);
            }
            if (total > CONVERSATION_RENDER_BUDGET) return Math.min(turns.size() - 1, index + 1);
        }
        return 0;
    }

    static int historyTurnStart(List<TurnTranscript> turns) {
        if (turns == null || turns.isEmpty()) {
            return 0;
        }
        int countLimitedStart = Math.max(0, turns.size() - HISTORY_TURN_LIMIT);
        long total = 0L;
        for (int index = turns.size() - 1; index >= 0; index--) {
            total += estimatedTurnChars(turns.get(index));
            if (total > HISTORY_RENDER_BUDGET) {
                return Math.max(countLimitedStart, Math.min(turns.size() - 1, index + 1));
            }
        }
        return countLimitedStart;
    }

    static int targetTranscriptLines(int clientHeight, int lineHeight) {
        int visibleLines = Math.max(1, Math.max(0, clientHeight) / Math.max(1, lineHeight));
        return clamp(visibleLines * TARGET_VIEWPORT_MULTIPLIER,
                MIN_TARGET_TRANSCRIPT_LINES, MAX_TARGET_TRANSCRIPT_LINES);
    }

    static int maxTranscriptLines(int clientHeight, int lineHeight) {
        int visibleLines = Math.max(1, Math.max(0, clientHeight) / Math.max(1, lineHeight));
        return clamp(visibleLines * MAX_VIEWPORT_MULTIPLIER,
                MIN_MAX_TRANSCRIPT_LINES, MAX_MAX_TRANSCRIPT_LINES);
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static long estimatedTurnChars(TurnTranscript turn) {
        if (turn == null) {
            return 0;
        }
        long total = 0L;
        for (Message message : turn.userMessages()) {
            total += estimatedMessageChars(message);
        }
        for (Message message : turn.activityMessages()) {
            total += estimatedMessageChars(message);
        }
        for (Message message : turn.responseMessages()) {
            total += estimatedMessageChars(message);
        }
        return total + 64;
    }

    private static long estimatedMessageChars(Message message) {
        return message == null || message.text() == null ? 0L : (long) message.text().length() + 32L;
    }

    static String compactForView(String value, int headLimit, int tailLimit) {
        String source = value == null ? "" : value;
        int safeHead = Math.max(0, headLimit);
        int safeTail = Math.max(0, tailLimit);
        if (source.length() <= (long) safeHead + safeTail) {
            return source;
        }
        int tailStart = source.length() - safeTail;
        // When a retained end crosses an emoji or another supplementary
        // character, omit the whole pair rather than displaying half of it.
        if (splitsCodePoint(source, safeHead)) safeHead--;
        if (splitsCodePoint(source, tailStart)) tailStart++;
        return source.substring(0, safeHead)
                + "\n\n" + UiMessages.text("view.output.omitted", tailStart - safeHead) + "\n\n"
                + source.substring(tailStart);
    }

    private static boolean splitsCodePoint(String text, int boundary) {
        return boundary > 0 && boundary < text.length()
                && Character.isHighSurrogate(text.charAt(boundary - 1))
                && Character.isLowSurrogate(text.charAt(boundary));
    }

    private static String label(Role role) {
        return switch (role) {
        case USER -> "You";
        case ASSISTANT -> "Codex";
        case PLAN -> "Plan";
        case REASONING -> "Reasoning summary";
        case COMMAND -> "Command";
        case FILES -> "Files";
        case SYSTEM -> "System";
        };
    }

    static FontData decodeFont(String encodedFontData) {
        if (encodedFontData == null || encodedFontData.isBlank()) {
            return null;
        }
        try {
            return new FontData(encodedFontData);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static void disposeFont(Font font, boolean owned) {
        if (owned && font != null && !font.isDisposed()) {
            font.dispose();
        }
    }

    private void disposeColors() {
        for (Color color : ownedColors) {
            if (color != null && !color.isDisposed()) {
                color.dispose();
            }
        }
        ownedColors.clear();
    }

    private void disposeFonts() {
        disposeFont(chatFont, ownsChatFont);
        disposeFont(codeFont, ownsCodeFont);
        chatFont = null;
        codeFont = null;
        ownsChatFont = false;
        ownsCodeFont = false;
    }

    private static final class BoundedTextBuffer {
        private final BoundedTextAccumulator text;

        private BoundedTextBuffer(int headLimit, int tailLimit) {
            text = new BoundedTextAccumulator(headLimit, tailLimit);
        }

        private void append(String value) {
            text.append(value);
        }

        private boolean truncated() {
            return text.truncated();
        }

        private String progressText() {
            return text.headText() + "\n\n"
                    + UiMessages.text("view.output.streamingSuspended", text.totalLength()) + "\n";
        }

        private String viewText() {
            long omitted = text.omittedLength();
            String marker = omitted <= 0L
                    ? ""
                    : "\n\n" + UiMessages.text("view.output.omitted", omitted) + "\n\n";
            return text.value(marker);
        }

        private void clear() {
            text.clear();
        }
    }

    private static final class MessageBlock {
        private final long id = BLOCK_IDS.incrementAndGet();
        private final Role role;
        private final String label;
        private int start;
        private int actionStart;
        private int actionLength;
        private int bodyStart;
        private int bodyLength;
        private String sourceText;
        private ChangedFilesList.Box fileBox;
        private boolean literal;

        private MessageBlock(Role role, String label, int start, int actionStart, int actionLength, int bodyStart) {
            this.label = label;
            this.role = role;
            this.start = start;
            this.actionStart = actionStart;
            this.actionLength = actionLength;
            this.bodyStart = bodyStart;
        }
    }

    private static final class FileChangeBlock {
        private final long id = BLOCK_IDS.incrementAndGet();
        private final String turnId;
        private int start;
        private int length;
        private FileChangeRecord files;
        private ChangedFilesList.Box box;
        private String prefix = "";

        private MessageBlock answer;
        private final List<InsertedSpan> insertions = new ArrayList<>();

        private FileChangeBlock(int start, String turnId, MessageBlock answer) {
            this.start = start;
            this.turnId = turnId;
            this.answer = answer;
        }
    }

    private record InsertedSpan(int offset, int length, String original, StyleRange[] styles,
            List<RenderedFileLink> links, boolean fenced) { }

    private record FileChangeAction(int offset, String label, String tooltip, Runnable run) { }

    private static final class RenderedFileLink {
        private int start;
        private final int length;
        private final FileLink link;

        private RenderedFileLink(int start, int length, FileLink link) {
            this.start = start;
            this.length = length;
            this.link = link;
        }
    }

    private static final class ActivityBlock {
        private final long id = BLOCK_IDS.incrementAndGet();
        private int start;
        private int length;
        private int headerLength;
        private long elapsedMillis;
        private Snapshot snapshot;
        private final Map<String, String> staticDetails = new HashMap<>();
        private final Set<String> expandedSectionIds = new LinkedHashSet<>();
        private final List<ActivitySectionLayout> sectionLayouts = new ArrayList<>();
        private final List<HeaderActionRange> headerActions = new ArrayList<>();
        private Function<String, String> retainedDetailProvider;
        private boolean expanded;
        private boolean showAllSections;

        private ActivityBlock(int start, long elapsedMillis, Snapshot snapshot) {
            this(start, elapsedMillis, snapshot, Map.of());
        }

        private ActivityBlock(int start, long elapsedMillis, Snapshot snapshot,
                Map<String, String> staticDetails) {
            this.start = start;
            this.elapsedMillis = elapsedMillis;
            this.snapshot = snapshot == null ? Snapshot.empty() : snapshot;
            if (staticDetails != null) {
                this.staticDetails.putAll(staticDetails);
            }
        }

        private void updateSnapshot(Snapshot updated) {
            snapshot = updated == null ? Snapshot.empty() : updated;
            if (snapshot.sections().isEmpty()) {
                expanded = false;
                showAllSections = false;
            }
            Set<String> known = new LinkedHashSet<>();
            for (SectionSummary section : snapshot.sections()) {
                known.add(section.id());
            }
            expandedSectionIds.retainAll(known);
        }

        private void markAllCompleted() {
            ArrayList<SectionSummary> completed = new ArrayList<>(snapshot.sections().size());
            for (SectionSummary section : snapshot.sections()) {
                completed.add(new SectionSummary(
                        section.id(), section.label(), section.summary(),
                        true, section.event(), section.hasDetails()));
            }
            snapshot = new Snapshot(snapshot.revision() + 1L, completed);
        }

        private boolean hasRetainedDetails() {
            return retainedDetailProvider != null || !staticDetails.isEmpty();
        }

        private void releaseDetails() {
            retainedDetailProvider = null;
            staticDetails.clear();
            expandedSectionIds.clear();
            ArrayList<SectionSummary> summaries = new ArrayList<>(snapshot.sections().size());
            for (SectionSummary section : snapshot.sections()) {
                summaries.add(new SectionSummary(
                        section.id(), section.label(), section.summary(),
                        section.completed(), section.event(), false));
            }
            snapshot = new Snapshot(snapshot.revision() + 1L, summaries);
        }

    }

    private enum ActivityAction {
        TOGGLE_DETAILS,
        TOGGLE_ALL_ROWS,
        TOGGLE_SECTION
    }

    private record ActionLabel(ActivityAction action, String text) {
    }

    private record HeaderActionRange(int start, int length, ActivityAction action) {
    }

    private record ActivityHeader(String text, List<HeaderActionRange> actions) {
        private ActivityHeader {
            actions = actions == null ? List.of() : List.copyOf(actions);
        }
    }

    private record ActivityHit(ActivityBlock block, ActivityAction action, String sectionId) {
    }

    private record ActivitySectionLayout(String id, int offset, boolean expandable) {
    }

    private record ActivitySectionRender(String id, int rowStart, int rowLength,
            boolean expandable, int detailStart, int detailLength, Rendered renderedDetail) {
    }

    private record RestoredActivity(Snapshot snapshot, Map<String, String> details) {
        RestoredActivity {
            snapshot = snapshot == null ? Snapshot.empty() : snapshot;
            details = details == null ? Map.of() : Map.copyOf(details);
        }
    }

    @Override
    public void close() {
        closed = true;
        tailStateSyncScheduled = false;
        removeScrollStateFilter();
        if (!text.isDisposed()) {
            text.removeListener(SWT.Dispose, disposeScrollStateFilter);
            text.removeListener(SWT.MouseDown, transcriptClickListener);
            text.removeListener(SWT.MouseDoubleClick, fileLinkDoubleClickListener);
            text.removeListener(SWT.MouseMove, fileLinkMouseMoveListener);
            text.removeListener(SWT.MouseWheel, userNavigationListener);
            text.removeListener(SWT.KeyDown, userNavigationListener);
            text.removeListener(SWT.Resize, tableResizeListener);
            ScrollBar verticalBar = text.getVerticalBar();
            if (verticalBar != null && !verticalBar.isDisposed()) {
                verticalBar.removeListener(SWT.Selection, scrollBarSelectionListener);
            }
            text.setCursor(null);
            text.setToolTipText(null);
        }
        activityBlocks.clear();
        messageBlocks.clear();
        pendingAnswer = null;
        renderedFileLinks.clear();
        renderedTables.clear();
        fileChangeBlocks.clear();
        renderedChangeItems.clear();
        activeActivity = null;
        streamingMessageBlock = null;
        streamingSource.clear();
        outputPendingListener = ignored -> { };
        disposeFonts();
        disposeColors();
    }
}
