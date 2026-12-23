package jp.updateit.editroom.mcchappy.ui;

import java.lang.reflect.Array;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.ToLongFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.filesystem.IFileStore;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.window.Window;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.jface.util.LocalSelectionTransfer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.DND;
import org.eclipse.swt.dnd.DropTarget;
import org.eclipse.swt.dnd.DropTargetAdapter;
import org.eclipse.swt.dnd.DropTargetEvent;
import org.eclipse.swt.dnd.FileTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.layout.RowData;
import org.eclipse.swt.layout.RowLayout;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Layout;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swt.widgets.ToolTip;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.actions.ActionFactory;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.dialogs.PreferencesUtil;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.ITextEditor;

import jp.updateit.editroom.mcchappy.core.ApprovalSummary;
import jp.updateit.editroom.mcchappy.core.ContextModeInstructions;
import jp.updateit.editroom.mcchappy.core.DesktopAutomationPolicy;
import jp.updateit.editroom.mcchappy.core.EclipseDynamicTools;
import jp.updateit.editroom.mcchappy.core.FileChangeRecord;
import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ProtocolAdapters;
import jp.updateit.editroom.mcchappy.core.RateLimitSupport;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadDetailsPage;
import jp.updateit.editroom.mcchappy.core.ThreadForkPoints;
import jp.updateit.editroom.mcchappy.core.ThreadHistoryPage;
import jp.updateit.editroom.mcchappy.core.ThreadHistoryPage.Entry;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Message;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Role;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.TurnTranscript;
import jp.updateit.editroom.mcchappy.core.TrustedToolApprovals;
import jp.updateit.editroom.mcchappy.core.WorkspaceEditTools;
import jp.updateit.editroom.mcchappy.core.WorkspaceReadTools;
import jp.updateit.editroom.mcchappy.core.WorkspaceReadCommandApprovals;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.AccountReadResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ModelInfo;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.RateLimitWindow;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.RateLimitsReadResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;
import jp.updateit.editroom.mcchappy.ui.ConversationMarkdown.FileLink;
import jp.updateit.editroom.mcchappy.ui.EclipseContextResolver.Attachment;
import jp.updateit.editroom.mcchappy.ui.FileChangeSupport.ChangeSet;
import jp.updateit.editroom.mcchappy.ui.FileChangeSupport.Review;

public final class CodexView extends ViewPart
        implements CodexUiService.Listener, CodexTurnCoordinator.Observer {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter RATE_LIMIT_RESET = DateTimeFormatter.ofPattern("M/d HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter RATE_LIMIT_RESET_FULL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z")
            .withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter RATE_LIMIT_UPDATED = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault());
    private static final int RATE_LIMIT_POLL_MILLIS = 60_000;
    private static final int RATE_LIMIT_REFRESH_SECONDS = 5 * 60;
    private static final String USAGE_SETTINGS_URL = "https://chatgpt.com/settings/usage?tab=overview";
    private static final int FIVE_HOUR_GAUGE_WIDTH = 72;
    private static final int FIVE_HOUR_GAUGE_BAR_HEIGHT = 10;
    private static final int WEEKLY_WARNING_REMAINING_PERCENT = 25;
    private static final int HISTORY_PAGE_SIZE = 20;
    private static final int HISTORY_FILTER_RECENT = 0;
    private static final int HISTORY_FILTER_ALL = 1;
    private static final int HISTORY_FILTER_ARCHIVED = 2;
    /** Prompt height in text lines; replaces a fixed pixel height that ignored the UI font. */
    private static final int PROMPT_LINES = 4;
    private static final String UI_FONT_REGISTRY_PREFIX = "jp.updateit.editroom.mcchappy.ui.viewFont.";
    private static final int TRANSCRIPT_UPDATE_INTERVAL_MILLIS = 150;
    private static final int ACTIVITY_UPDATE_INTERVAL_MILLIS = 1_000;
    private static final int STATUS_UPDATE_INTERVAL_MILLIS = 250;
    private static final int MAX_PENDING_STREAM_CHUNKS = 4;
    private static final int ACTIVITY_TEXT_HEAD_CHARS = 1_000;
    private static final int ACTIVITY_TEXT_TAIL_CHARS = 3_000;
    private static final int ACTIVITY_VALUE_CHARS = 1_536;
    private static final int ACTIVITY_COLLECTION_ENTRIES = 12;
    private static final int MAX_PROMPT_CHARS = 200_000;
    private static final int MAX_ATTACHMENTS = 8;
    private static final int MAX_ATTACHMENT_TOTAL_CHARS = 800_000;
    private static final int MAX_MESSAGE_CHARS = 1_000_000;
    private static final int MAX_TRACKED_AGENT_MESSAGES = 128;
    private static final int MAX_CONTEXT_MODE_ITEMS = 128;
    private static final int MAX_ADDITIONAL_PERMISSION_PATHS = 64;
    private static final Pattern FILE_LINE_FRAGMENT = Pattern.compile(
            "^(.*)#L(\\d+)(?:C(\\d+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_LINE_SUFFIX = Pattern.compile(
            "^(.*):(\\d+)(?::(\\d+))?$");

    private StyledText transcript;
    private WebTranscriptControl webTranscript;
    private Button connectButton;
    private Text prompt;
    private Composite promptFrame;
    private Canvas slashCommandList;
    private List<SlashCommandSupport.Command> slashSuggestions = List.of();
    private int slashSelection = -1;
    private int slashTopIndex;
    private Label status;
    private Button accountButton;
    private Label weeklyLimitLabel;
    private Canvas fiveHourGauge;
    private Integer fiveHourRemainingPercent;
    private Button sendButton;
    private Button stopButton;
    private Button fastModeButton;
    private Combo modelCombo;
    private Combo effortCombo;
    private Combo modeCombo;
    private ChatTranscriptRenderer chatRenderer;
    private IPropertyChangeListener preferenceListener;
    private Table historyTable;
    private Button historyLoadMoreButton;
    private Combo historyFilterCombo;
    private Button historyRefreshButton;
    private Label historyStatus;
    private Composite changedFilesSection;
    private Action showChangedFilesAction;
    private Label changedFilesLabel;
    private Table changedFilesTable;
    private String changedFilesDisplayedThread;
    private List<Review> displayedFileReviews = List.of();
    private static final String ATTACHMENT_DROP_KEY = "codex.attachmentDrop";
    private Table attachmentsTable;
    private EclipseToolSupport eclipseTools;
    private SashForm mainSash;
    private Composite historyPane;
    private Composite chatPane;
    private Composite inputSectionHost;
    private Composite normalInputSection;
    private RequestUserInputPanel requestUserInputPanel;
    private RequestUserInputSupport.Request pendingStructuredInput;
    private Button historyToggleButton;
    private Composite composerSettings;
    private Button autoScrollButton;
    private Button conversationOnlyButton;
    private Button latestOutputButton;
    /** Conversation only hides file-change rows; this keeps the thread's changes one click away. */
    private Button changedFilesOpenButton;
    private int changedFilesCount;
    private Label projectScopeLabel;
    private CodexUiTheme uiTheme;
    private Composite rootControl;
    private Display uiDisplay;
    private SwtUiScheduler uiScheduler;
    private volatile boolean viewDisposed;
    private ToolTip modeToolTip;
    private Listener modeToolTipMouseFilter;
    private boolean modeToolTipPointerInside;
    private volatile String completedPlanText;
    private volatile String resumedPlanText;
    private CompletableFuture<Object> pendingUserInputRequest;
    private String pendingUserInputRequestId;
    private CodexTurnCoordinator.Run pendingUserInputRun;
    private ServerRequest pendingUserInputServerRequest;
    private String renderedStatusText;
    private String renderedStatusTooltip;

    private final EclipseContextResolver contextResolver = new EclipseContextResolver();
    private FileChangeSupport fileChanges;
    // Backfill the whole persisted thread, not just the bounded chat transcript.
    private final Set<String> changedFilesHistoryLoading = ConcurrentHashMap.newKeySet();
    private final Set<String> changedFilesHistoryLoaded = ConcurrentHashMap.newKeySet();
    private final Set<String> changedFilesHistoryFailed = ConcurrentHashMap.newKeySet();
    // A read begun before a turn completes must not mark its older snapshot final.
    private final Map<String, Long> changedFilesHistoryGeneration = new ConcurrentHashMap<>();
    private final ArrayList<Attachment> attachments = new ArrayList<>();
    // Account-wide state is owned by the SWT thread, independently of the selected conversation.
    private CompletableFuture<RateLimitsReadResult> rateLimitsRead;
    private boolean rateLimitsRefreshPending;
    private long accountRevision;
    private long rateLimitsGeneration = -1;
    private Instant rateLimitsAttempt;
    private Instant rateLimitsUpdated;
    private boolean rateLimitsFailed;
    private final TurnLatencyTracker turnLatency = new TurnLatencyTracker();
    private final TurnActivityTracker turnActivity = new TurnActivityTracker();
    private final Object pendingTranscriptLock = new Object();
    private final ArrayList<PendingStreamChunk> pendingStreamChunks = new ArrayList<>();
    private boolean transcriptFlushScheduled;
    private int transcriptFlushGeneration;
    private final Object pendingActivityLock = new Object();
    private boolean activityFlushScheduled;
    private int activityFlushGeneration;
    private final Object pendingStatusLock = new Object();
    private String pendingStatusValue;
    private boolean statusFlushScheduled;
    private int statusFlushGeneration;
    private final ConcurrentHashMap<String, String> agentMessagePhases = new ConcurrentHashMap<>();
    private final ActivityItems activityItems = new ActivityItems(turnActivity);
    private final Set<String> contextModeMcpItems = activityItems.contextModeMcpItems;
    private CodexActivityHistory activityHistory;
    private List<ModelInfo> models = List.of();
    private AccountReadResult account = AccountReadResult.empty();
    private RateLimitsReadResult rateLimits = RateLimitsReadResult.empty();
    private CodexUiService service;
    private CodexTurnCoordinator turns;
    private volatile CodexTurnCoordinator.Run selectedRun;
    private volatile long displayEpoch;
    private String visibleSavedThreadId;
    private Map<String, Set<Path>> savedPathsWithoutBase = Map.of();
    private long visibleSavedThreadEpoch = -1L;
    private long selectedRunSequence;
    private long selectedTeamSequence;
    private boolean replayingRun;
    private boolean runSnapshotAwaitingReady;
    private final Object runDisplayLock = new Object();
    private final ThreadLocal<Long> notificationEpoch = new ThreadLocal<>();
    private volatile String threadId;
    private volatile String turnId;
    private volatile Path currentCwd;
    private volatile String activeTurnMode = "default";
    private volatile String threadToolSignature;
    private volatile List<String> threadTools = List.of();
    private volatile long threadConnectionGeneration = -1L;
    private String historyNextCursor;
    private boolean historyLoading;
    // Maintenance operations must not contend with a new turn in this View.
    private final AtomicBoolean threadMaintenanceBusy = new AtomicBoolean();
    private ForkPointsRequest pendingForkPoints;
    private final Set<String> archivedThreadIds = ConcurrentHashMap.newKeySet();
    private final Map<String, String> renamedThreadTitles = new ConcurrentHashMap<>();
    private volatile String archivedReadOnlyThreadId;
    private final Set<String> historyRequestedCursors = new HashSet<>();
    private long historyGeneration;
    private final Map<LegacyTitleRequest, CompletableFuture<String>> pendingLegacyTitles = new ConcurrentHashMap<>();
    private volatile String lastTurnTiming;
    private volatile boolean turnPresentationActive;
    private int activityClockGeneration;
    private TurnTimingStore turnTimingStore;
    private ThreadSettingsStore threadSettingsStore;
    private ThreadProjectStore threadProjectStore;
    private MultipleChildThreadHousekeeping childThreads;
    private final java.util.function.Consumer<String> childThreadArchived = this::onChildThreadArchived;
    /** True while the view itself syncs Working projects to the selected thread. */
    private boolean restoringThreadProjects;
    private volatile String desiredModelId;
    private volatile String desiredReasoningEffort;
    private volatile boolean reasoningEffortSelectionInitialized;
    private volatile String serviceTierOverride;

    @Override
    public void createPartControl(Composite parent) {
        CodexPlugin plugin = CodexPlugin.requireDefault();
        fileChanges = plugin.fileChanges();
        viewDisposed = false;
        uiDisplay = parent.getDisplay();
        uiScheduler = new SwtUiScheduler(uiDisplay, () -> !viewDisposed);
        rootControl = parent;
        uiTheme = new CodexUiTheme(parent);
        GridLayout rootLayout = new GridLayout(1, false);
        rootLayout.marginHeight = 3;
        rootLayout.verticalSpacing = 3;
        parent.setLayout(rootLayout);
        createToolbar(parent);

        mainSash = new SashForm(parent, SWT.HORIZONTAL);
        mainSash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        createHistoryPane(mainSash);
        createChatPane(mainSash);
        mainSash.setWeights(25, 75);
        // History is an occasional navigation surface, not part of the default chat layout.
        // Keep the chat pane maximized until the user explicitly opens History.
        mainSash.setMaximizedControl(chatPane);

        turnTimingStore = new TurnTimingStore(plugin.getStateLocation()
                .append("turn-timings.properties").toFile().toPath());
        threadSettingsStore = new ThreadSettingsStore(plugin.getStateLocation()
                .append("thread-settings.properties").toFile().toPath());
        threadProjectStore = new ThreadProjectStore(plugin.getStateLocation()
                .append("thread-projects.properties").toFile().toPath());
        service = plugin.service();
        service.addListener(this);
        turns = plugin.turns();
        activityHistory = plugin.activityHistory();
        turns.addObserver(this);
        childThreads = plugin.childThreads();
        childThreads.addArchivedListener(childThreadArchived);
        archivedThreadIds.addAll(childThreads.archivedThreadIds());
        CodexTurnCoordinator sweepTurns = turns;
        childThreads.sweepOnce(id -> sweepTurns.runningForThread(id) != null);
        eclipseTools = plugin.eclipseToolSupport();
        preferenceListener = event -> {
            if (PreferenceConstants.CHAT_FONT.equals(event.getProperty())
                    || PreferenceConstants.CHAT_FONT_SIZE.equals(event.getProperty())) {
                ui(() -> {
                    chatRenderer.applyFont(WebTranscriptPreference.conversationFont(plugin.getPreferenceStore()));
                    if (webTranscript != null) webTranscript.displayChanged();
                });
            } else if (PreferenceConstants.CHANGED_FILE_PATH.equals(event.getProperty())) {
                ui(() -> chatRenderer.setChangedFilePath(
                        plugin.getPreferenceStore().getString(PreferenceConstants.CHANGED_FILE_PATH)));
            } else if (PreferenceConstants.CHAT_WEB_BUNDLED_FONT.equals(event.getProperty())) {
                ui(() -> { if (webTranscript != null) webTranscript.displayChanged(); });
            } else if (PreferenceConstants.UI_FONT_SIZE.equals(event.getProperty())) {
                ui(this::applyUiFont);
            } else if (EclipseToolRegistry.isToolPreference(event.getProperty())) {
                ui(() -> setStatus(UiMessages.text("view.thread.scopeChanged")));
            } else if (PreferenceConstants.WORKING_PROJECTS.equals(event.getProperty())
                    || PreferenceConstants.ALLOW_OUTSIDE_WORKSPACE_READS.equals(event.getProperty())) {
                boolean restoring = restoringThreadProjects;
                ui(() -> {
                    updateProjectScopeLabel();
                    if (!restoring) {
                        setStatus(UiMessages.text("view.thread.scopeChanged"));
                    }
                });
            } else if (PreferenceConstants.UI_LANGUAGE.equals(event.getProperty())) {
                ui(() -> {
                    applyLanguage();
                    if (chatRenderer != null) {
                        chatRenderer.refreshActivityLabels();
                    }
                });
            } else if (event.getProperty() != null && event.getProperty().startsWith("codex.multiple.")) {
                ui(this::updateMultipleLocks);
            } else if (PreferenceConstants.FAST_MODE_ENABLED.equals(event.getProperty())) {
                boolean enabled = Boolean.parseBoolean(String.valueOf(event.getNewValue()));
                ui(() -> setFastModeEnabled(enabled, false, false));
            }
        };
        plugin.getPreferenceStore().addPropertyChangeListener(preferenceListener);
        uiTheme.applyTree(parent);
        uiTheme.emphasizePrompt(prompt);
        applyUiFont();
        applyLanguage();
        newThread();
        refreshThreads();
        connect();
    }

    /**
     * Left group and right group on one row while they fit; otherwise the right group moves
     * below instead of squeezing the left group to nothing. Each group wraps by itself.
     */
    private static final class ToolbarBarLayout extends Layout {
        private static final int GAP = 16;
        private final Control left;
        private final Control right;

        ToolbarBarLayout(Control left, Control right) {
            this.left = left;
            this.right = right;
        }

        @Override
        protected Point computeSize(Composite composite, int wHint, int hHint, boolean flush) {
            Point l = left.computeSize(SWT.DEFAULT, SWT.DEFAULT, flush);
            Point r = right.computeSize(SWT.DEFAULT, SWT.DEFAULT, flush);
            if (wHint == SWT.DEFAULT || l.x + GAP + r.x <= wHint) {
                return new Point(l.x + GAP + r.x, Math.max(l.y, r.y));
            }
            Point l2 = left.computeSize(wHint, SWT.DEFAULT, flush);
            Point r2 = right.computeSize(wHint, SWT.DEFAULT, flush);
            return new Point(wHint, l2.y + r2.y);
        }

        @Override
        protected void layout(Composite composite, boolean flush) {
            Rectangle area = composite.getClientArea();
            Point l = left.computeSize(SWT.DEFAULT, SWT.DEFAULT, flush);
            Point r = right.computeSize(SWT.DEFAULT, SWT.DEFAULT, flush);
            if (l.x + GAP + r.x <= area.width) {
                int height = Math.max(l.y, r.y);
                left.setBounds(area.x, area.y + (height - l.y) / 2, area.width - GAP - r.x, l.y);
                right.setBounds(area.x + area.width - r.x, area.y + (height - r.y) / 2, r.x, r.y);
                return;
            }
            Point l2 = left.computeSize(area.width, SWT.DEFAULT, flush);
            Point r2 = right.computeSize(area.width, SWT.DEFAULT, flush);
            left.setBounds(area.x, area.y, area.width, l2.y);
            int rightWidth = Math.min(r2.x, area.width);
            right.setBounds(area.x + area.width - rightWidth, area.y + l2.y, rightWidth, r2.y);
        }
    }

    private static RowLayout toolbarGroupLayout(boolean wrap) {
        RowLayout layout = new RowLayout(SWT.HORIZONTAL);
        layout.center = true;
        layout.spacing = 6;
        layout.wrap = wrap;
        // RowLayout caps a long child's width to the whole client width.
        // Horizontal margins would therefore push that child outside the group.
        layout.marginLeft = layout.marginRight = 0;
        layout.marginTop = layout.marginBottom = 0;
        return layout;
    }

    /**
     * Header, grouped by meaning: on the left the work itself (new thread, history, working
     * project); on the right how the conversation is shown (conversation only, follow output,
     * latest) and finally the account/connection. The usage gauge lives in the
     * composer footer next to Stop/Send.
     */
    private void createToolbar(Composite parent) {
        Composite bar = new Composite(parent, SWT.NONE);
        bar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        // Left: what you work on (threads, history, project). Wraps first when the view is narrow.
        Composite toolbar = new Composite(bar, SWT.NONE);
        toolbar.setLayout(toolbarGroupLayout(true));
        // Right: how it is shown (filter, scrolling), then the account at the far edge.
        Composite options = new Composite(bar, SWT.NONE);
        options.setLayout(toolbarGroupLayout(true));
        bar.setLayout(new ToolbarBarLayout(toolbar, options));

        // Per-send settings (model, effort, mode, Fast) live under the prompt with Send/Stop.
        Button newThreadButton = new Button(toolbar, SWT.PUSH);
        UiMessages.bindText(newThreadButton, "view.newThread");
        UiMessages.bindToolTip(newThreadButton, "view.new.tooltip");
        newThreadButton.addListener(SWT.Selection, event -> newThread());

        historyToggleButton = new Button(toolbar, SWT.TOGGLE);
        UiMessages.bindText(historyToggleButton, "view.history.show");
        historyToggleButton.setSelection(false);
        UiMessages.bindToolTip(historyToggleButton, "view.history.tooltip");
        historyToggleButton.addListener(SWT.Selection, event -> toggleHistory());

        // History filter lives in the toolbar (shown only while History is open) so the history
        // list and the transcript both start at the same top edge below the toolbar.
        historyFilterCombo = new Combo(toolbar, SWT.DROP_DOWN | SWT.READ_ONLY);
        historyFilterCombo.setLayoutData(hiddenRowData());
        historyFilterCombo.setVisible(false);
        UiMessages.bindToolTip(historyFilterCombo, "view.history.filter.tooltip");
        setHistoryFilterItems();
        historyFilterCombo.select(HISTORY_FILTER_RECENT);
        historyFilterCombo.addListener(SWT.Selection, event -> refreshThreads());
        historyRefreshButton = new Button(toolbar, SWT.PUSH);
        historyRefreshButton.setLayoutData(hiddenRowData());
        historyRefreshButton.setVisible(false);
        UiMessages.bindText(historyRefreshButton, "view.refresh");
        historyRefreshButton.addListener(SWT.Selection, event -> refreshThreads());

        createProjectScope(toolbar);
        createViewOptions(options);
        connectButton = new Button(options, SWT.PUSH);
        UiMessages.bindText(connectButton, "view.connect");
        UiMessages.bindToolTip(connectButton, "view.connect.tooltip");
        connectButton.setLayoutData(new RowData());
        connectButton.addListener(SWT.Selection, event -> connect());

        accountButton = new Button(options, SWT.PUSH);
        UiMessages.bindText(accountButton, "view.account");
        UiMessages.bindToolTip(accountButton, "view.account.tooltip");
        accountButton.addListener(SWT.Selection, event -> showAccountMenu());

    }

    private static RowData hiddenRowData() {
        RowData data = new RowData();
        data.exclude = true;
        return data;
    }

    private static GridData hiddenGridData() {
        GridData data = new GridData(SWT.CENTER, SWT.CENTER, false, false);
        data.exclude = true;
        return data;
    }

    private static void showInToolbar(Control control, boolean show) {
        Object data = control.getLayoutData();
        if (data instanceof GridData gridData) {
            gridData.exclude = !show;
        } else {
            ((RowData) data).exclude = !show;
        }
        control.setVisible(show);
    }

    /**
     * Model, effort, mode and Fast wrap onto extra lines in a narrow view. The pickers take the native
     * width of their longest choice, which includes the platform's arrow and padding; do not fix it in
     * characters.
     */
    private void createComposerSettings(Composite parent) {
        composerSettings = new Composite(parent, SWT.NONE);
        composerSettings.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        RowLayout settingsLayout = new RowLayout(SWT.HORIZONTAL);
        settingsLayout.wrap = true;
        settingsLayout.center = true;
        settingsLayout.marginLeft = 0;
        settingsLayout.marginRight = 0;
        settingsLayout.marginTop = 0;
        settingsLayout.marginBottom = 0;
        settingsLayout.spacing = 6;
        composerSettings.setLayout(settingsLayout);

        Button attach = new Button(composerSettings, SWT.PUSH);
        UiMessages.bindText(attach, "view.attach");
        UiMessages.bindToolTip(attach, "view.attach.tooltip");
        attach.addListener(SWT.Selection, event -> showAttachMenu(attach));

        modeCombo = new Combo(composerSettings, SWT.DROP_DOWN | SWT.READ_ONLY);
        modeCombo.setItems(modeItems());
        modeCombo.select(AgentMode.AGENT.index());
        installModeToolTip();
        modeCombo.addListener(SWT.Selection, event -> updateMultipleLocks());

        modelCombo = new Combo(composerSettings, SWT.DROP_DOWN | SWT.READ_ONLY);
        UiMessages.bindToolTip(modelCombo, "view.model.tooltip");
        modelCombo.addListener(SWT.Selection, event -> handleModelSelectionChanged());

        effortCombo = new Combo(composerSettings, SWT.DROP_DOWN | SWT.READ_ONLY);
        UiMessages.bindToolTip(effortCombo, "view.effort.tooltip");
        effortCombo.setItems("Default");
        effortCombo.select(0);
        for (Combo picker : List.of(modeCombo, modelCombo, effortCombo)) {
            picker.addListener(SWT.Resize, event -> keepInsideParent(picker));
        }
        effortCombo.addListener(SWT.Selection, event -> {
            reasoningEffortSelectionInitialized = true;
            desiredReasoningEffort = selectedEffort();
            rememberLastUsedEffort(desiredReasoningEffort);
        });

        fastModeButton = new Button(composerSettings, SWT.CHECK);
        UiMessages.bindText(fastModeButton, "view.fastMode");
        UiMessages.bindToolTip(fastModeButton, "view.fastMode.tooltip");
        boolean fastMode = CodexPlugin.requireDefault().getPreferenceStore()
                .getBoolean(PreferenceConstants.FAST_MODE_ENABLED);
        fastModeButton.setSelection(fastMode);
        serviceTierOverride = fastMode ? "priority" : null;
        fastModeButton.addListener(SWT.Selection, event ->
                setFastModeEnabled(fastModeButton.getSelection(), true, true));
        updateMultipleLocks();
    }

    /**
     * RowLayout passes the available width as a hint, but a Combo on Windows and GTK adds its arrow and
     * padding to that hint and would lose its right edge in a narrow view.
     */
    private static void keepInsideParent(Control control) {
        Rectangle area = control.getParent().getClientArea();
        Rectangle bounds = control.getBounds();
        int available = Math.max(0, area.x + area.width - bounds.x);
        if (bounds.width > available) {
            control.setSize(available, bounds.height);
        }
    }

    /**
     * MULTIPLE takes model, effort and Fast for each role from Preferences. A picker is locked only when
     * Preferences fix that setting for both roles; otherwise some role still inherits it from the lead.
     */
    private void updateMultipleLocks() {
        if (modelCombo == null || modelCombo.isDisposed() || effortCombo == null || effortCombo.isDisposed()
                || fastModeButton == null || fastModeButton.isDisposed()) {
            return;
        }
        boolean modelLocked = lockedByMultiple(MultipleAgentSettings::modelsFixed);
        boolean effortLocked = lockedByMultiple(MultipleAgentSettings::effortsFixed);
        boolean fastLocked = lockedByMultiple(MultipleAgentSettings::fastFixed);
        String locked = UiMessages.text("view.multiple.locked");
        modelCombo.setEnabled(!modelLocked);
        modelCombo.setToolTipText(modelLocked ? locked : UiMessages.text("view.model.tooltip"));
        effortCombo.setEnabled(!effortLocked);
        effortCombo.setToolTipText(effortLocked ? locked : UiMessages.text("view.effort.tooltip"));
        fastModeButton.setEnabled(!fastLocked);
        fastModeButton.setToolTipText(fastLocked ? locked : UiMessages.text("view.fastMode.tooltip"));
    }

    private boolean lockedByMultiple(java.util.function.Predicate<MultipleAgentSettings> fixed) {
        return selectedAgentMode() == AgentMode.MULTIPLE
                && fixed.test(MultipleAgentSettings.from(CodexPlugin.requireDefault().getPreferenceStore()));
    }

    private void createHistoryPane(Composite parent) {
        historyPane = new Composite(parent, SWT.NONE);
        Composite pane = historyPane;
        pane.setLayout(new GridLayout(1, false));

        historyTable = new Table(pane, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE | SWT.V_SCROLL);
        historyTable.setHeaderVisible(true);
        historyTable.setLinesVisible(true);
        historyTable.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        TableColumn preview = new TableColumn(historyTable, SWT.LEFT);
        preview.setText(UiMessages.text("view.history.thread"));
        TableColumn model = new TableColumn(historyTable, SWT.LEFT);
        model.setText(UiMessages.text("view.history.model"));
        TableColumn date = new TableColumn(historyTable, SWT.LEFT);
        date.setText(UiMessages.text("view.history.updated"));
        historyTable.addListener(SWT.Resize, event -> fitHistoryColumns());
        historyTable.addListener(SWT.Selection, event -> openSelectedThread());
        historyTable.addListener(SWT.DefaultSelection, event -> openSelectedThread());
        createHistoryMenu();

        historyStatus = new Label(pane, SWT.NONE);
        UiMessages.bindText(historyStatus, "view.history.notLoaded");
        historyStatus.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        historyLoadMoreButton = new Button(pane, SWT.PUSH);
        UiMessages.bindText(historyLoadMoreButton, "view.history.loadMore");
        historyLoadMoreButton.setEnabled(false);
        historyLoadMoreButton.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        historyLoadMoreButton.addListener(SWT.Selection, event -> loadMoreThreads());
    }

    /** Thread operations live in the context menu so the narrow pane never clips buttons. */
    private void createHistoryMenu() {
        Menu menu = new Menu(historyTable);
        historyTable.setMenu(menu);
        MenuItem open = new MenuItem(menu, SWT.PUSH);
        open.addListener(SWT.Selection, event -> openSelectedThread());
        new MenuItem(menu, SWT.SEPARATOR);
        MenuItem fork = new MenuItem(menu, SWT.PUSH);
        fork.addListener(SWT.Selection, event -> executeThreadOperation("fork", selectedHistoryId(), null));
        MenuItem forkAt = new MenuItem(menu, SWT.PUSH);
        forkAt.addListener(SWT.Selection, event -> forkAtSelectedHistory());
        MenuItem rename = new MenuItem(menu, SWT.PUSH);
        rename.addListener(SWT.Selection, event -> renameSelectedHistory());
        MenuItem archive = new MenuItem(menu, SWT.PUSH);
        archive.addListener(SWT.Selection, event ->
                executeThreadOperation(historyArchived() ? "unarchive" : "archive", selectedHistoryId(), null));
        new MenuItem(menu, SWT.SEPARATOR);
        MenuItem details = new MenuItem(menu, SWT.PUSH);
        details.addListener(SWT.Selection, event -> {
            String id = selectedHistoryId();
            if (id != null && !id.isBlank()) new ThreadHistoryDialog(getSite().getShell(), service, fileChanges, id,
                    fileChanges.cwd(id, currentCwd)).open();
        });
        menu.addListener(SWT.Show, event -> {
            // Resolve texts on show so a UI-language change applies immediately.
            open.setText(UiMessages.text("view.history.open"));
            fork.setText(UiMessages.text("view.history.fork"));
            forkAt.setText(UiMessages.text("view.history.forkAt"));
            rename.setText(UiMessages.text("view.history.rename"));
            archive.setText(UiMessages.text(historyArchived()
                    ? "view.history.unarchiveItem" : "view.history.archiveItem"));
            details.setText(UiMessages.text("view.history.details"));
            String id = selectedHistoryId();
            boolean selected = id != null && !id.isBlank();
            for (MenuItem item : menu.getItems()) {
                if ((item.getStyle() & SWT.SEPARATOR) == 0) item.setEnabled(selected);
            }
        });
    }

    private void setHistoryFilterItems() {
        if (historyFilterCombo == null || historyFilterCombo.isDisposed()) {
            return;
        }
        int selected = Math.max(0, historyFilterCombo.getSelectionIndex());
        historyFilterCombo.setItems(UiMessages.text("view.recent"), UiMessages.text("view.history.all"),
                UiMessages.text("view.history.archivedOnly"));
        historyFilterCombo.select(selected);
    }

    private boolean historyRecentOnly() {
        return historyFilterCombo != null && !historyFilterCombo.isDisposed()
                && historyFilterCombo.getSelectionIndex() == HISTORY_FILTER_RECENT;
    }

    /**
     * The thread title takes the width the pane can spare. Model and date are
     * shown only when the pane is wide enough for the title to stay readable.
     */
    private void fitHistoryColumns() {
        if (historyTable == null || historyTable.isDisposed() || historyTable.getColumnCount() < 3) {
            return;
        }
        int available = historyTable.getClientArea().width;
        int chars = averageCharWidth(historyTable);
        int modelWidth = chars * 16;
        int dateWidth = chars * 13;
        boolean details = available >= chars * 20 + modelWidth + dateWidth;
        historyTable.getColumn(1).setWidth(details ? modelWidth : 0);
        historyTable.getColumn(2).setWidth(details ? dateWidth : 0);
        historyTable.getColumn(0).setWidth(Math.max(chars * 8,
                available - (details ? modelWidth + dateWidth : 0)));
    }

    private void createChatPane(Composite parent) {
        chatPane = new Composite(parent, SWT.NONE);
        Composite pane = chatPane;
        pane.setLayout(new GridLayout(1, false));

        Composite transcriptHost = new Composite(pane, SWT.NONE);
        transcriptHost.setLayout(new org.eclipse.swt.custom.StackLayout());
        transcriptHost.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        transcript = new StyledText(transcriptHost, SWT.BORDER | SWT.MULTI | SWT.V_SCROLL | SWT.WRAP | SWT.READ_ONLY);
        transcript.setAlwaysShowScrollBars(false);
        chatRenderer = new ChatTranscriptRenderer(
                transcript,
                WebTranscriptPreference.conversationFont(CodexPlugin.requireDefault().getPreferenceStore()),
                uiTheme.palette(),
                this::openTranscriptFile,
                turnActivity::detail);
        chatRenderer.setHistoryTurnHandler(this::openFullHistory);
        chatRenderer.setChangedFilePath(CodexPlugin.requireDefault().getPreferenceStore()
                .getString(PreferenceConstants.CHANGED_FILE_PATH));
        chatRenderer.setChangedFileActions(this::changedFileActions, this::openChangedFilesHistory);
        chatRenderer.setTurnChangesProvider((ownerTurn, files) -> fileChanges.filesForTurn(threadId, ownerTurn, files),
                (ownerTurn, files) -> {
                    String ownerThread = threadId;
                    Path ownerCwd = fileChanges.cwd(ownerThread, currentCwd);
                    return () -> new ThreadHistoryDialog(getSite().getShell(), service, fileChanges,
                            ownerThread, ownerCwd, ownerTurn, true, false).open();
                });
        chatRenderer.setQuestionReplyHandler(this::answerTextQuestion);
        chatRenderer.setAutoScrollEnabled(autoScrollButton.getSelection());
        chatRenderer.setConversationOnly(conversationOnly());
        chatRenderer.setOutputPendingListener(this::updateLatestOutputButton);
        webTranscript = WebTranscriptControl.install(transcriptHost, transcript, chatRenderer);
        webTranscript.bindThreadCopy(() -> displayEpoch, this::readThreadForCopy,
                () -> threadId != null);
        webTranscript.bind(this::configureAttachmentDrop);
        createTranscriptMenu();
        installGlobalCopyHandlers();

        createChangedFilesPane(pane);

        // Attachments are added from the composer's Attach menu; the list only
        // takes space while something is attached.
        attachmentsTable = new Table(pane, SWT.BORDER | SWT.MULTI | SWT.V_SCROLL);
        GridData attachmentData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        attachmentsTable.setLayoutData(attachmentData);
        UiMessages.bindToolTip(attachmentsTable, "view.attachments.tooltip");
        Menu attachmentMenu = new Menu(attachmentsTable);
        attachmentsTable.setMenu(attachmentMenu);
        MenuItem removeAttachment = new MenuItem(attachmentMenu, SWT.PUSH);
        removeAttachment.addListener(SWT.Selection, event -> removeAttachments());
        attachmentMenu.addListener(SWT.Show, event -> {
            removeAttachment.setText(UiMessages.text("view.attachment.remove"));
            removeAttachment.setEnabled(attachmentsTable.getSelectionCount() > 0);
        });
        resizeAuxiliaryTable(attachmentsTable);
        attachmentsTable.addListener(SWT.KeyDown, event -> {
            if (event.keyCode == SWT.DEL || event.keyCode == SWT.BS) {
                removeAttachments();
                event.doit = false;
            }
        });
        attachmentsTable.addListener(SWT.DefaultSelection, event -> openSelectedAttachment());
        attachmentsTable.addListener(SWT.Settings, event -> resizeAuxiliaryTable(attachmentsTable));
        // The table is hidden while empty, so drops must also land on always-visible controls.
        configureAttachmentDrop(attachmentsTable);
        configureAttachmentDrop(transcript);

        inputSectionHost = new Composite(pane, SWT.NONE);
        inputSectionHost.setLayoutData(new GridData(SWT.FILL, SWT.BOTTOM, true, false));
        inputSectionHost.setLayout(new GridLayout(1, false));

        normalInputSection = new Composite(inputSectionHost, SWT.NONE);
        normalInputSection.setLayoutData(new GridData(SWT.FILL, SWT.BOTTOM, true, false));
        normalInputSection.setLayout(new GridLayout(1, false));

        createSlashCommandPane(normalInputSection);

        // A painted accent around the prompt remains visible even when Eclipse's
        // Windows dark-theme CSS replaces native Text/Table background colors.
        promptFrame = new Composite(normalInputSection, SWT.NONE);
        promptFrame.setLayoutData(new GridData(SWT.FILL, SWT.BOTTOM, true, false));
        GridLayout promptFrameLayout = new GridLayout(1, false);
        promptFrameLayout.marginWidth = 3;
        promptFrameLayout.marginHeight = 3;
        promptFrameLayout.horizontalSpacing = 0;
        promptFrameLayout.verticalSpacing = 0;
        promptFrame.setLayout(promptFrameLayout);
        promptFrame.addListener(SWT.Paint, event -> {
            event.gc.setBackground(uiTheme.promptOutline());
            event.gc.fillRectangle(event.x, event.y, event.width, event.height);
        });

        prompt = new Text(promptFrame, SWT.BORDER | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
        GridData promptData = new GridData(SWT.FILL, SWT.BOTTOM, true, false);
        promptData.heightHint = 95;
        prompt.setLayoutData(promptData);
        UiMessages.bindMessage(prompt, "view.prompt.message");
        prompt.addListener(SWT.FocusIn, event -> uiTheme.emphasizePrompt(prompt));
        prompt.addListener(SWT.Modify, event -> updateSlashCommandSuggestions());
        prompt.addListener(SWT.KeyDown, event -> {
            if (event.keyCode == SWT.TAB && (event.stateMask & SWT.SHIFT) != 0) {
                // Shift+Tab is the mode-cycle gesture: cancel the key so no tab character
                // reaches the prompt, and toggle once here (Traverse only suppresses focus traversal).
                event.doit = false;
                toggleMode();
                prompt.setFocus();
                return;
            }
            if (slashCommandSuggestionsVisible()) {
                if (event.keyCode == SWT.ARROW_UP) {
                    moveSlashCommandSelection(-1);
                    event.doit = false;
                    return;
                }
                if (event.keyCode == SWT.ARROW_DOWN) {
                    moveSlashCommandSelection(1);
                    event.doit = false;
                    return;
                }
                if (event.keyCode == SWT.CR && (event.stateMask & SWT.MOD1) == 0) {
                    applySelectedSlashCommand();
                    event.doit = false;
                    return;
                }
                if (event.keyCode == SWT.ESC) {
                    hideSlashCommandSuggestions();
                    event.doit = false;
                    return;
                }
            }
            if ((event.stateMask & SWT.MOD1) != 0 && event.keyCode == SWT.CR) {
                send();
                event.doit = false;
                return;
            }
            if (event.keyCode == SWT.CR && event.stateMask == 0
                    && SlashCommandSupport.parse(prompt.getText()) != null) {
                send();
                event.doit = false;
            }
        });
        prompt.addListener(SWT.Traverse, event -> {
            if (event.detail == SWT.TRAVERSE_TAB_NEXT && slashCommandSuggestionsVisible()) {
                event.detail = SWT.TRAVERSE_NONE;
                event.doit = false;
                applySelectedSlashCommand();
                return;
            }
            if (event.detail == SWT.TRAVERSE_TAB_PREVIOUS) {
                // Shift+Tab is handled (and the mode toggled) in KeyDown; here only block traversal.
                event.detail = SWT.TRAVERSE_NONE;
                event.doit = false;
            }
        });
        configureAttachmentDrop(prompt);

        // Composer footer: per-send settings on the left (wrapping when narrow),
        // Stop and Send together on the right, status on its own line below.
        Composite sendRow = new Composite(normalInputSection, SWT.NONE);
        sendRow.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        GridLayout sendRowLayout = new GridLayout(5, false);
        sendRowLayout.marginWidth = 0;
        sendRowLayout.marginHeight = 0;
        sendRow.setLayout(sendRowLayout);
        createComposerSettings(sendRow);
        // Refresh in place. The browser is an explicit context-menu action only.
        fiveHourGauge = new Canvas(sendRow, SWT.NONE);
        fiveHourGauge.setLayoutData(new GridData(FIVE_HOUR_GAUGE_WIDTH, SWT.DEFAULT));
        fiveHourGauge.setCursor(sendRow.getDisplay().getSystemCursor(SWT.CURSOR_HAND));
        UiMessages.bindToolTip(fiveHourGauge, "view.fiveHour.pending.tooltip");
        fiveHourGauge.addPaintListener(event -> paintFiveHourGauge(event.gc, event.display));
        fiveHourGauge.addListener(SWT.MouseUp, event -> {
            if (event.button == 1) requestRateLimits(false);
        });
        fiveHourGauge.addListener(SWT.KeyDown, event -> {
            if (event.keyCode == SWT.CR || event.keyCode == SWT.KEYPAD_CR || event.keyCode == ' ') {
                requestRateLimits(false);
            }
        });
        Menu usageMenu = new Menu(fiveHourGauge);
        MenuItem settings = new MenuItem(usageMenu, SWT.PUSH);
        usageMenu.addListener(SWT.Show, event -> settings.setText(UiMessages.text("view.usageSettings.tooltip")));
        settings.addListener(SWT.Selection, event -> openUsageSettings());
        fiveHourGauge.setMenu(usageMenu);
        uiScheduler.timer(RATE_LIMIT_POLL_MILLIS, this::pollRateLimits, null);

        // 1W is only shown when it drops below the warning threshold (see updateWeeklyLimitLabel).
        weeklyLimitLabel = new Label(sendRow, SWT.NONE);
        weeklyLimitLabel.setLayoutData(hiddenGridData());
        weeklyLimitLabel.setVisible(false);

        stopButton = new Button(sendRow, SWT.PUSH);
        UiMessages.bindText(stopButton, "view.stop");
        stopButton.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));
        stopButton.setEnabled(false);
        stopButton.addListener(SWT.Selection, event -> stopTurn());
        sendButton = new Button(sendRow, SWT.PUSH);
        UiMessages.bindText(sendButton, "view.send");
        sendButton.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));
        sendButton.addListener(SWT.Selection, event -> send());
        // Match the bar's row height to the buttons beside it so everything centres on one line.
        ((GridData) fiveHourGauge.getLayoutData()).heightHint = sendButton.computeSize(SWT.DEFAULT, SWT.DEFAULT).y;
        status = new Label(normalInputSection, SWT.NONE);
        UiMessages.bindText(status, "view.disconnected");
        status.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        UiMessages.bindToolTip(status, "view.status.tooltip");

        requestUserInputPanel = new RequestUserInputPanel(inputSectionHost, this::completeInlineUserInput);
        GridData requestData = new GridData(SWT.FILL, SWT.BOTTOM, true, false);
        requestData.exclude = true;
        requestUserInputPanel.setLayoutData(requestData);
        requestUserInputPanel.setVisible(false);
        inputSectionHost.layout(true, true);
    }

    private void createViewOptions(Composite parent) {
        conversationOnlyButton = new Button(parent, SWT.CHECK);
        UiMessages.bindText(conversationOnlyButton, "view.conversationOnly");
        UiMessages.bindToolTip(conversationOnlyButton, "view.conversationOnly.tooltip");
        conversationOnlyButton.setSelection(CodexPlugin.requireDefault().getPreferenceStore()
                .getBoolean(PreferenceConstants.CHAT_CONVERSATION_ONLY));
        conversationOnlyButton.addListener(SWT.Selection, event -> {
            boolean enabled = conversationOnlyButton.getSelection();
            CodexPlugin.requireDefault().getPreferenceStore()
                    .setValue(PreferenceConstants.CHAT_CONVERSATION_ONLY, enabled);
            refreshTranscriptForMode();
        });

        autoScrollButton = new Button(parent, SWT.CHECK);
        UiMessages.bindText(autoScrollButton, "view.autoScroll");
        UiMessages.bindToolTip(autoScrollButton, "view.autoScroll.tooltip");
        boolean autoScroll = CodexPlugin.requireDefault().getPreferenceStore()
                .getBoolean(PreferenceConstants.CHAT_AUTO_SCROLL);
        autoScrollButton.setSelection(autoScroll);
        autoScrollButton.addListener(SWT.Selection, event -> {
            boolean enabled = autoScrollButton.getSelection();
            CodexPlugin.requireDefault().getPreferenceStore()
                    .setValue(PreferenceConstants.CHAT_AUTO_SCROLL, enabled);
            if (chatRenderer != null) {
                chatRenderer.setAutoScrollEnabled(enabled);
                if (webTranscript != null && enabled) webTranscript.latest();
                else if (webTranscript != null) webTranscript.changed();
            }
        });

        latestOutputButton = new Button(parent, SWT.PUSH);
        UiMessages.bindText(latestOutputButton, "view.latestOutput");
        UiMessages.bindToolTip(latestOutputButton, "view.latestOutput.tooltip");
        latestOutputButton.setEnabled(false);
        latestOutputButton.addListener(SWT.Selection, event -> {
            if (chatRenderer != null) {
                chatRenderer.jumpToLatest();
                if (webTranscript != null) webTranscript.latest();
            }
        });

        changedFilesOpenButton = new Button(parent, SWT.PUSH);
        UiMessages.bindToolTip(changedFilesOpenButton, "view.changedFiles.open.tooltip");
        changedFilesOpenButton.addListener(SWT.Selection, event -> openChangedFilesHistory());
        updateChangedFilesButton();
    }

    /** Shown only in Conversation only, where the transcript omits file-change rows. */
    private void updateChangedFilesButton() {
        if (changedFilesOpenButton == null || changedFilesOpenButton.isDisposed()) return;
        boolean visible = conversationOnly();
        changedFilesOpenButton.setText(UiMessages.text("view.changedFiles.open", changedFilesCount));
        changedFilesOpenButton.setEnabled(changedFilesCount > 0);
        RowData data = new RowData();
        data.exclude = !visible;
        changedFilesOpenButton.setLayoutData(data);
        changedFilesOpenButton.setVisible(visible);
        // The toolbar groups themselves must be resized, not only their children.
        changedFilesOpenButton.requestLayout();
    }

    private void createProjectScope(Composite parent) {
        Label workingProjectsLabel = new Label(parent, SWT.NONE);
        UiMessages.bindText(workingProjectsLabel, "view.workingProjects");
        projectScopeLabel = new Label(parent, SWT.NONE);
        Button select = new Button(parent, SWT.PUSH);
        UiMessages.bindText(select, "view.workingProjects.select");
        UiMessages.bindToolTip(select, "view.workingProjects.select.tooltip");
        select.addListener(SWT.Selection, event -> selectWorkingProjects());
        updateProjectScopeLabel();
    }

    private boolean conversationOnly() {
        return conversationOnlyButton != null && !conversationOnlyButton.isDisposed()
                && conversationOnlyButton.getSelection();
    }

    /** Re-render the visible thread or run for the current Conversation only setting. */
    private void refreshTranscriptForMode() {
        updateChangedFilesButton();
        if (chatRenderer == null) {
            return;
        }
        if (pendingUserInputRequest != null && !pendingUserInputRequest.isDone()) {
            // Re-opening the run would cancel the inline question; apply on the next navigation.
            setStatus(UiMessages.text("view.conversationOnly.deferred"));
            return;
        }
        chatRenderer.setConversationOnly(conversationOnly());
        if (selectedRun != null) {
            openRun(selectedRun);
            return;
        }
        String visibleThread = threadId != null && !threadId.isBlank() ? threadId : archivedReadOnlyThreadId;
        if (visibleThread != null && !visibleThread.isBlank()) {
            openHistoryThread(visibleThread, visibleThread.equals(archivedReadOnlyThreadId));
            return;
        }
        chatRenderer.clear();
    }

    private void createTranscriptMenu() {
        Menu menu = new Menu(transcript);
        transcript.setMenu(menu);
        int[] menuOffset = { -1 };
        transcript.addListener(SWT.MenuDetect, event -> {
            if (event.detail == SWT.MENU_KEYBOARD) {
                menuOffset[0] = transcript.getCaretOffset();
                return;
            }
            Point point = transcript.toControl(event.x, event.y);
            try {
                menuOffset[0] = transcript.getOffsetAtLocation(point);
            } catch (IllegalArgumentException outsideText) {
                menuOffset[0] = -1;
            }
        });
        MenuItem copy = new MenuItem(menu, SWT.PUSH);
        copy.addListener(SWT.Selection, event -> transcript.copy());
        MenuItem selectAll = new MenuItem(menu, SWT.PUSH);
        selectAll.addListener(SWT.Selection, event -> transcript.selectAll());
        new MenuItem(menu, SWT.SEPARATOR);
        MenuItem copyMessage = new MenuItem(menu, SWT.PUSH);
        copyMessage.addListener(SWT.Selection, event ->
                copyTranscriptText(chatRenderer.messageTextAt(menuOffset[0])));
        MenuItem copyWholeThread = new MenuItem(menu, SWT.PUSH);
        copyWholeThread.addListener(SWT.Selection, event -> {
            long requested = displayEpoch;
            readThreadForCopy().whenComplete((source, error) -> ui(() -> {
                if (requested != displayEpoch) return;
                if (error != null || !chatRenderer.copyToClipboard(source)) {
                    setStatus(UiMessages.text("view.transcript.copyFailed"));
                } else setStatus(UiMessages.text("view.transcript.copied"));
            }));
        });
        MenuItem copyConversation = new MenuItem(menu, SWT.PUSH);
        copyConversation.addListener(SWT.Selection, event ->
                copyTranscriptText(chatRenderer.conversationText()));
        menu.addListener(SWT.Show, event -> {
            copy.setText(UiMessages.text("view.transcript.copy") + "\tCtrl+C");
            selectAll.setText(UiMessages.text("view.transcript.selectAll") + "\tCtrl+A");
            copyMessage.setText(UiMessages.text("view.transcript.copyMessage"));
            copyWholeThread.setText(UiMessages.text("view.transcript.copyThread"));
            copyWholeThread.setEnabled(threadId != null);
            copyConversation.setText(UiMessages.text("view.transcript.copyConversation"));
            copy.setEnabled(transcript.getSelectionCount() > 0);
            copyMessage.setEnabled(!chatRenderer.messageTextAt(menuOffset[0]).isEmpty());
            copyConversation.setEnabled(!chatRenderer.conversationText().isEmpty());
        });
    }

    /** Read-only snapshot; never resumes an App Server worker or reads another thread. */
    private CompletableFuture<String> readThreadForCopy() {
        String id = threadId;
        long opened = displayEpoch;
        CodexUiService current = service;
        if (id == null || current == null || (turns != null && turns.runningForThread(id) != null)) {
            return CompletableFuture.failedFuture(new IllegalStateException("No idle thread available"));
        }
        return current.readThread(id).thenApplyAsync(snapshot -> {
            if (snapshot == null || !id.equals(snapshot.id()) || opened != displayEpoch) return "";
            StringBuilder result = new StringBuilder();
            for (var turn : ThreadTranscriptFormatter.turns(snapshot)) {
                for (var message : turn.conversationMessages()) {
                    if (!ChatTranscriptRenderer.isConversationRole(message.role()) || message.text().isBlank()) continue;
                    if (!result.isEmpty()) result.append("\n\n");
                    result.append(switch (message.role()) {
                        case USER -> "You";
                        case PLAN -> "Plan";
                        default -> "Codex";
                    }).append(":\n").append(message.text());
                }
            }
            return result.toString();
        });
    }

    private void copyTranscriptText(String value) {
        if (chatRenderer != null && chatRenderer.copyToClipboard(value)) {
            setStatus(UiMessages.text("view.transcript.copied"));
        }
    }

    /**
     * Eclipse binds Ctrl+C / Ctrl+A to workbench commands. Without a handler for
     * this view, those keys may never reach the read-only transcript, so delegate
     * them explicitly to whichever text control has focus.
     */
    private void installGlobalCopyHandlers() {
        var bars = getViewSite().getActionBars();
        bars.setGlobalActionHandler(ActionFactory.COPY.getId(), new Action() {
            @Override
            public void run() {
                Control focus = transcript.getDisplay().getFocusControl();
                if (webTranscript != null && webTranscript.handles(focus)) webTranscript.copy(false);
                else if (focus instanceof StyledText styled) styled.copy();
                else if (focus instanceof Text plain) plain.copy();
                else if (focus instanceof Combo combo) combo.copy();
            }
        });
        bars.setGlobalActionHandler(ActionFactory.SELECT_ALL.getId(), new Action() {
            @Override
            public void run() {
                Control focus = transcript.getDisplay().getFocusControl();
                if (webTranscript != null && webTranscript.handles(focus)) webTranscript.copy(true);
                else if (focus instanceof StyledText styled) styled.selectAll();
                else if (focus instanceof Text plain) plain.selectAll();
            }
        });
        bars.setGlobalActionHandler(ActionFactory.FIND.getId(), new Action() {
            @Override public boolean isEnabled() {
                return webTranscript != null && !transcript.isDisposed()
                        && webTranscript.handles(transcript.getDisplay().getFocusControl());
            }
            @Override public void run() {
                if (isEnabled()) webTranscript.find();
            }
        });
        bars.updateActionBars();
    }

    private void updateLatestOutputButton(boolean visible) {
        if (latestOutputButton == null || latestOutputButton.isDisposed()) {
            return;
        }
        latestOutputButton.setEnabled(visible);
    }

    private void showInlineUserInput(RequestUserInputSupport.Request request,
            CompletableFuture<Object> result, String requestId,
            CodexTurnCoordinator.Run ownerRun, ServerRequest ownerRequest) {
        if (pendingUserInputRequest != null && !pendingUserInputRequest.isDone()) {
            cancelInlineUserInputSilently();
        }
        pendingUserInputRequest = result;
        pendingUserInputRequestId = requestId;
        pendingUserInputRun = ownerRun;
        pendingUserInputServerRequest = ownerRequest;
        result.whenComplete((ignored, error) -> ui(() -> {
            if (pendingUserInputRequest == result && result.isDone()) {
                cancelInlineUserInputSilently();
            }
        }));
        pendingStructuredInput = request;
        chatRenderer.setAwaitingInput(request.blocking());
        requestUserInputPanel.showRequest(request);
        uiTheme.applyTree(requestUserInputPanel);
        applyFontTree(requestUserInputPanel, uiFont(CodexPlugin.requireDefault().getPreferenceStore()
                .getInt(PreferenceConstants.UI_FONT_SIZE)));
        GridData normalData = (GridData) normalInputSection.getLayoutData();
        GridData requestData = (GridData) requestUserInputPanel.getLayoutData();
        normalData.exclude = true;
        normalInputSection.setVisible(false);
        requestData.exclude = false;
        requestUserInputPanel.setVisible(true);
        inputSectionHost.layout(true, true);
        chatPane.layout(true, true);
        setStatus(request.blocking() ? UiMessages.text("requestInput.awaiting")
                : UiMessages.text("requestInput.messageNonBlocking"));
    }

    private void completeInlineUserInput(Map<String, Object> response) {
        CompletableFuture<Object> pending = pendingUserInputRequest;
        CodexTurnCoordinator.Run answeredRun = pendingUserInputRun;
        RequestUserInputSupport.Request answeredRequest = pendingStructuredInput;
        pendingStructuredInput = null;
        chatRenderer.setAwaitingInput(false);
        pendingUserInputRequest = null;
        pendingUserInputRequestId = null;
        pendingUserInputRun = null;
        pendingUserInputServerRequest = null;
        GridData normalData = (GridData) normalInputSection.getLayoutData();
        GridData requestData = (GridData) requestUserInputPanel.getLayoutData();
        requestData.exclude = true;
        requestUserInputPanel.setVisible(false);
        requestUserInputPanel.clearRequest();
        normalData.exclude = false;
        normalInputSection.setVisible(true);
        inputSectionHost.layout(true, true);
        chatPane.layout(true, true);
        prompt.setFocus();

        Map<String, Object> safeResponse = response == null
                ? RequestUserInputSupport.emptyResponse()
                : response;
        Map<String, Object> answers = JsonValues.object(safeResponse.get("answers"));
        systemAsync(UiMessages.text("activity.userInput"),
                answers.isEmpty()
                        ? UiMessages.text("requestInput.activitySkipped")
                        : UiMessages.text("requestInput.activityAnswered", answers.size()));
        if (pending != null && !pending.isDone()) {
            String answerText = RequestUserInputSupport.displayAnswers(answeredRequest, safeResponse);
            if (!answerText.isBlank()) {
                if (answeredRun != null) answeredRun.recordLocalUserInput(answerText);
                flushPendingTranscriptUpdatesNow();
                chatRenderer.appendUser(answerText);
            }
            pending.complete(safeResponse);
        }
    }

    private void cancelInlineUserInputSilently() {
        pendingStructuredInput = null;
        if (chatRenderer != null) chatRenderer.setAwaitingInput(false);
        CompletableFuture<Object> pending = pendingUserInputRequest;
        CodexTurnCoordinator.Run run = pendingUserInputRun;
        ServerRequest request = pendingUserInputServerRequest;
        pendingUserInputRequest = null;
        pendingUserInputRequestId = null;
        pendingUserInputRun = null;
        pendingUserInputServerRequest = null;
        if (pending != null && !pending.isDone()) {
            if (run != null && run.busy() && request != null && turns != null) {
                // Hide the panel without declining the background thread's request.
                // The coordinator presents it when this run becomes selected again.
                turns.deferPendingRequest(run, request);
            } else {
                pending.complete(RequestUserInputSupport.emptyResponse());
            }
        }
        if (inputSectionHost == null || inputSectionHost.isDisposed()
                || normalInputSection == null || normalInputSection.isDisposed()
                || requestUserInputPanel == null || requestUserInputPanel.isDisposed()) {
            return;
        }
        GridData normalData = (GridData) normalInputSection.getLayoutData();
        GridData requestData = (GridData) requestUserInputPanel.getLayoutData();
        requestData.exclude = true;
        requestUserInputPanel.setVisible(false);
        requestUserInputPanel.clearRequest();
        normalData.exclude = false;
        normalInputSection.setVisible(true);
        inputSectionHost.layout(true, true);
    }

    private void selectWorkingProjects() {
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        ProjectScopeDialog dialog = new ProjectScopeDialog(
                getSite().getShell(),
                WorkspaceProjectScope.availableProjects(),
                WorkspaceProjectScope.configuredProjectNames(store));
        if (dialog.open() != Window.OK) {
            return;
        }
        WorkspaceProjectScope.save(store, dialog.selectedProjectNames());
        ProjectScope scope = currentProjectScope();
        currentCwd = scope.workspaceRoot();
        // The signature belongs to the existing CLI thread, not to the dialog.
        // Compare the effective scope at Send, including after a change and revert.
        updateProjectScopeLabel();
    }

    private ProjectScope currentProjectScope() {
        return WorkspaceProjectScope.resolve(CodexPlugin.requireDefault().getPreferenceStore());
    }

    private static List<String> workingProjectNames(ProjectScope scope) {
        return scope == null || !scope.restricted()
                ? List.of()
                : scope.projects().stream().map(ProjectScope.ProjectRoot::name).toList();
    }

    /**
     * Working projects to show for a run. MULTIPLE advisors and read-only workers
     * run with no writable project; selecting them must not clear the user's
     * Working Projects, so team members report their lead's selection.
     */
    private static ProjectScope workingScopeOf(CodexTurnCoordinator.Run run) {
        CodexTurnCoordinator.Run lead = run.parentRun();
        return (lead != null ? lead : run).submission().scope();
    }

    private void rememberThreadProjects(String savedThreadId, ProjectScope scope) {
        if (threadProjectStore != null && scope != null) {
            threadProjectStore.put(savedThreadId, workingProjectNames(scope));
        }
    }

    /** Selecting a running thread shows, and keeps, the projects that run was started with. */
    private void restoreThreadProjects(ProjectScope scope) {
        if (scope != null) {
            applyThreadProjects(workingProjectNames(scope));
        }
    }

    /** Selecting a saved thread restores its remembered projects; unknown threads keep the current selection. */
    private void restoreThreadProjects(String savedThreadId) {
        if (threadProjectStore != null) {
            threadProjectStore.get(savedThreadId).ifPresent(this::applyThreadProjects);
        }
    }

    /**
     * Working projects are part of a thread's configuration signature. Keep the
     * shared selection aligned with the thread on screen to allow a continuation.
     */
    private void applyThreadProjects(List<String> names) {
        IPreferenceStore store = CodexPlugin.requireDefault().getPreferenceStore();
        List<String> available = WorkspaceProjectScope.availableProjects().stream()
                .map(ProjectScope.ProjectRoot::name).toList();
        List<String> restorable = names.stream().filter(available::contains).toList();
        if (!names.isEmpty() && restorable.isEmpty()) {
            return; // Every project of that thread was closed or deleted; keep the current choice.
        }
        if (new HashSet<>(restorable).equals(new HashSet<>(WorkspaceProjectScope.configuredProjectNames(store)))) {
            return;
        }
        restoringThreadProjects = true;
        try {
            WorkspaceProjectScope.save(store, restorable);
        } finally {
            restoringThreadProjects = false;
        }
        updateProjectScopeLabel();
    }

    private void updateProjectScopeLabel() {
        if (projectScopeLabel == null || projectScopeLabel.isDisposed()) {
            return;
        }
        ProjectScope scope = currentProjectScope();
        projectScopeLabel.setText(scope.displayName());
        String roots = scope.projects().isEmpty()
                ? "No writable project roots"
                : String.join("\n", scope.projects().stream()
                        .map(project -> project.name() + ": " + project.path())
                        .toList());
        String readPolicy = scope.allowOutsideWorkspaceReads()
                ? "Read access: workspace and external files (Preferences: enabled)"
                : "Read access: Eclipse workspace only (Preferences: disabled)";
        projectScopeLabel.setToolTipText(readPolicy + "\nWrite access:\n" + roots);
        projectScopeLabel.requestLayout();
    }

    private void showAttachMenu(Button anchor) {
        Menu menu = new Menu(anchor);
        MenuItem editor = new MenuItem(menu, SWT.PUSH);
        editor.setText(UiMessages.text("view.attachment.editor"));
        editor.addListener(SWT.Selection, event -> attachEditorSelection());
        MenuItem problems = new MenuItem(menu, SWT.PUSH);
        problems.setText(UiMessages.text("view.attachment.problems"));
        problems.addListener(SWT.Selection, event -> attachProblems());
        MenuItem console = new MenuItem(menu, SWT.PUSH);
        console.setText(UiMessages.text("view.attachment.console"));
        console.addListener(SWT.Selection, event -> attachConsole());
        if (!attachments.isEmpty()) {
            new MenuItem(menu, SWT.SEPARATOR);
            MenuItem clear = new MenuItem(menu, SWT.PUSH);
            clear.setText(UiMessages.text("view.attachment.clear"));
            clear.addListener(SWT.Selection, event -> clearAttachments());
        }
        Point location = anchor.toDisplay(0, anchor.getSize().y);
        menu.setLocation(location);
        menu.setVisible(true);
    }

    private static final int SLASH_SUGGESTION_MAX_ROWS = 6;
    private static final int SLASH_ROW_PADDING = 3;
    private static final int SLASH_SIDE_PADDING = 8;

    /**
     * Slash-command suggestions are painted on a Canvas instead of a native
     * Table. On Windows with the Eclipse dark theme a native Table rendered as
     * an unpainted white block (light text on a CSS-reset background) and could
     * overlap the prompt, leaving the composer apparently unusable.
     */
    private void createSlashCommandPane(Composite parent) {
        slashCommandList = new Canvas(parent, SWT.DOUBLE_BUFFERED | SWT.NO_FOCUS);
        GridData data = new GridData(SWT.FILL, SWT.TOP, true, false);
        data.exclude = true;
        data.heightHint = 0;
        data.widthHint = 0; // never let the list widen the composer
        slashCommandList.setLayoutData(data);
        slashCommandList.setVisible(false);
        slashCommandList.addListener(SWT.Paint, this::paintSlashCommandList);
        slashCommandList.addListener(SWT.MouseDown, event -> {
            int index = slashRowAt(event.y);
            if (index >= 0) {
                slashSelection = index;
                slashCommandList.redraw();
            }
        });
        slashCommandList.addListener(SWT.MouseUp, event -> {
            if (event.button == 1 && slashRowAt(event.y) == slashSelection && slashSelection >= 0) {
                applySelectedSlashCommand();
            }
        });
        slashCommandList.addListener(SWT.MouseVerticalWheel, event -> {
            scrollSlashCommandList(event.count > 0 ? -1 : 1);
            event.doit = false;
        });
    }

    private int slashRowHeight() {
        GC gc = new GC(slashCommandList);
        try {
            gc.setFont(slashCommandList.getFont());
            return gc.getFontMetrics().getHeight() + SLASH_ROW_PADDING * 2;
        } finally {
            gc.dispose();
        }
    }

    private int slashVisibleRows() {
        return Math.max(1, Math.min(SLASH_SUGGESTION_MAX_ROWS, slashSuggestions.size()));
    }

    private int slashRowAt(int y) {
        if (slashCommandList == null || slashCommandList.isDisposed() || slashSuggestions.isEmpty()) {
            return -1;
        }
        int row = (y - 1) / Math.max(1, slashRowHeight());
        int index = slashTopIndex + row;
        return row >= 0 && row < slashVisibleRows() && index < slashSuggestions.size() ? index : -1;
    }

    private void scrollSlashCommandList(int delta) {
        int maxTop = Math.max(0, slashSuggestions.size() - slashVisibleRows());
        int next = Math.max(0, Math.min(maxTop, slashTopIndex + delta));
        if (next != slashTopIndex) {
            slashTopIndex = next;
            slashCommandList.redraw();
        }
    }

    private void paintSlashCommandList(org.eclipse.swt.widgets.Event event) {
        GC gc = event.gc;
        Rectangle area = slashCommandList.getClientArea();
        gc.setBackground(uiTheme.surfaceBackground());
        gc.fillRectangle(area);
        gc.setForeground(uiTheme.promptOutline());
        gc.drawRectangle(0, 0, Math.max(0, area.width - 1), Math.max(0, area.height - 1));
        if (slashSuggestions.isEmpty()) {
            return;
        }
        gc.setFont(slashCommandList.getFont());
        int rowHeight = slashRowHeight();
        int usageWidth = 0;
        for (SlashCommandSupport.Command command : slashSuggestions) {
            usageWidth = Math.max(usageWidth, gc.textExtent(command.usage()).x);
        }
        int descriptionX = SLASH_SIDE_PADDING + usageWidth + SLASH_SIDE_PADDING * 2;
        int rows = slashVisibleRows();
        for (int row = 0; row < rows; row++) {
            int index = slashTopIndex + row;
            if (index >= slashSuggestions.size()) {
                break;
            }
            SlashCommandSupport.Command command = slashSuggestions.get(index);
            int y = 1 + row * rowHeight;
            if (index == slashSelection) {
                gc.setBackground(uiTheme.selectionBackground());
                gc.fillRectangle(1, y, Math.max(0, area.width - 2), rowHeight);
            } else {
                gc.setBackground(uiTheme.surfaceBackground());
            }
            gc.setForeground(uiTheme.foreground());
            gc.drawString(command.usage(), SLASH_SIDE_PADDING, y + SLASH_ROW_PADDING, true);
            gc.setForeground(uiTheme.mutedForeground());
            gc.drawString(command.description(), descriptionX, y + SLASH_ROW_PADDING, true);
        }
        if (slashSuggestions.size() > rows) {
            String more = (slashTopIndex + 1) + "-" + Math.min(slashSuggestions.size(), slashTopIndex + rows)
                    + " / " + slashSuggestions.size();
            Point extent = gc.textExtent(more);
            gc.setBackground(uiTheme.surfaceBackground());
            gc.setForeground(uiTheme.mutedForeground());
            gc.drawString(more, Math.max(0, area.width - extent.x - SLASH_SIDE_PADDING), 1 + SLASH_ROW_PADDING, false);
        }
    }

    private void relayoutInputSection() {
        if (normalInputSection != null && !normalInputSection.isDisposed()) {
            normalInputSection.layout(true, true);
        }
        if (chatPane != null && !chatPane.isDisposed()) {
            chatPane.layout(true, true);
        }
    }

    private void updateSlashCommandSuggestions() {
        if (slashCommandList == null || slashCommandList.isDisposed() || prompt == null || prompt.isDisposed()) {
            return;
        }
        List<SlashCommandSupport.Command> suggestions = SlashCommandSupport.suggestions(prompt.getText());
        boolean sameRows = slashSuggestions.size() == suggestions.size();
        slashSuggestions = suggestions;
        slashSelection = suggestions.isEmpty() ? -1 : 0;
        slashTopIndex = 0;
        if (suggestions.isEmpty()) {
            setSlashCommandSuggestionsVisible(false);
            return;
        }
        GridData data = (GridData) slashCommandList.getLayoutData();
        int height = slashVisibleRows() * slashRowHeight() + 2;
        boolean resized = data.heightHint != height;
        data.heightHint = height;
        if (!setSlashCommandSuggestionsVisible(true) && (resized || !sameRows)) {
            relayoutInputSection();
        }
        slashCommandList.redraw();
    }

    /** @return true when visibility changed (and the composer was re-laid out). */
    private boolean setSlashCommandSuggestionsVisible(boolean visible) {
        if (slashCommandList == null || slashCommandList.isDisposed()) {
            return false;
        }
        GridData data = (GridData) slashCommandList.getLayoutData();
        if (slashCommandList.getVisible() == visible && data.exclude == !visible) {
            return false;
        }
        data.exclude = !visible;
        slashCommandList.setVisible(visible);
        relayoutInputSection();
        return true;
    }

    private boolean slashCommandSuggestionsVisible() {
        return slashCommandList != null && !slashCommandList.isDisposed()
                && slashCommandList.getVisible() && !slashSuggestions.isEmpty();
    }

    private void hideSlashCommandSuggestions() {
        setSlashCommandSuggestionsVisible(false);
    }

    private void moveSlashCommandSelection(int delta) {
        if (!slashCommandSuggestionsVisible()) {
            return;
        }
        int count = slashSuggestions.size();
        slashSelection = slashSelection < 0 ? 0 : Math.floorMod(slashSelection + delta, count);
        int rows = slashVisibleRows();
        if (slashSelection < slashTopIndex) {
            slashTopIndex = slashSelection;
        } else if (slashSelection >= slashTopIndex + rows) {
            slashTopIndex = slashSelection - rows + 1;
        }
        slashCommandList.redraw();
    }

    private void applySelectedSlashCommand() {
        if (!slashCommandSuggestionsVisible()) {
            return;
        }
        int index = slashSelection < 0 || slashSelection >= slashSuggestions.size() ? 0 : slashSelection;
        SlashCommandSupport.Command command = slashSuggestions.get(index);
        prompt.setText(command.completion());
        prompt.setSelection(prompt.getCharCount());
        hideSlashCommandSuggestions();
        prompt.setFocus();
    }

    private void createChangedFilesPane(Composite parent) {
        Composite section = new Composite(parent, SWT.NONE);
        changedFilesSection = section;
        GridData sectionData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        sectionData.exclude = true;
        section.setLayoutData(sectionData);
        section.setVisible(false);
        section.setLayout(new GridLayout(1, false));
        showChangedFilesAction = new Action(UiMessages.text("view.changedFiles.show"), Action.AS_CHECK_BOX) {
            @Override
            public void run() {
                setChangedFilesVisible(isChecked());
            }
        };
        var bars = getViewSite().getActionBars();
        bars.getMenuManager().add(showChangedFilesAction);
        bars.updateActionBars();

        Composite header = new Composite(section, SWT.NONE);
        header.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        GridLayout headerLayout = new GridLayout(2, false);
        headerLayout.marginWidth = 0;
        headerLayout.marginHeight = 0;
        header.setLayout(headerLayout);
        changedFilesLabel = new Label(header, SWT.NONE);
        changedFilesLabel.setText("Changed files (0) — no thread selected");
        changedFilesLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        Button allChanges = new Button(header, SWT.PUSH);
        UiMessages.bindText(allChanges, "view.changes.historyButton");
        allChanges.addListener(SWT.Selection, event -> openChangedFilesHistory());

        changedFilesTable = new Table(section, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE | SWT.V_SCROLL);
        changedFilesTable.setHeaderVisible(true);
        changedFilesTable.setLinesVisible(true);
        GridData tableData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        changedFilesTable.setLayoutData(tableData);
        TableColumn state = new TableColumn(changedFilesTable, SWT.CENTER);
        state.setText("State");
        TableColumn path = new TableColumn(changedFilesTable, SWT.LEFT);
        path.setText("Path — double-click to compare");
        changedFilesTable.setToolTipText("A: Added / D: Deleted / M: Modified. Cumulative across this thread.");
        changedFilesTable.addListener(SWT.Resize, event -> fitChangedFilesColumns());
        changedFilesTable.addListener(SWT.DefaultSelection, event -> openSelectedChangedFile());
        Menu changeMenu = new Menu(changedFilesTable);
        changedFilesTable.setMenu(changeMenu);
        MenuItem compare = new MenuItem(changeMenu, SWT.PUSH);
        compare.setText(UiMessages.text("view.changes.compareThread"));
        compare.addListener(SWT.Selection, event -> openSelectedChangedFile());
        MenuItem reveal = new MenuItem(changeMenu, SWT.PUSH);
        reveal.setText(UiMessages.text("view.changes.reveal"));
        reveal.addListener(SWT.Selection, event -> revealSelectedChangedFile());
        changeMenu.addListener(SWT.Show, event -> {
            boolean selected = changedFilesTable.getSelectionIndex() >= 0;
            compare.setEnabled(selected);
            reveal.setEnabled(selected);
        });
        changedFilesTable.addListener(SWT.Settings, event -> resizeAuxiliaryTable(changedFilesTable));
        resizeAuxiliaryTable(changedFilesTable);
    }

    private void setChangedFilesVisible(boolean visible) {
        GridData data = (GridData) changedFilesSection.getLayoutData();
        showChangedFilesAction.setChecked(visible);
        if (data.exclude == !visible) return;
        data.exclude = !visible;
        changedFilesSection.setVisible(visible);
        changedFilesSection.getParent().layout(true, true);
    }

    private void fitChangedFilesColumns() {
        if (changedFilesTable == null || changedFilesTable.isDisposed() || changedFilesTable.getColumnCount() < 2) {
            return;
        }
        int chars = averageCharWidth(changedFilesTable);
        int stateWidth = chars * 6;
        changedFilesTable.getColumn(0).setWidth(stateWidth);
        changedFilesTable.getColumn(1).setWidth(Math.max(chars * 20,
                changedFilesTable.getClientArea().width - stateWidth));
    }

    /**
     * Show 1..5 native SWT rows; above five, keep the scrollbar instead of growing.
     * An empty table is removed from the layout so the transcript keeps the space.
     */
    private void resizeAuxiliaryTable(Table table) {
        if (table == null || table.isDisposed()) {
            return;
        }
        GridData data = (GridData) table.getLayoutData();
        boolean empty = table.getItemCount() == 0;
        if (data.exclude != empty) {
            data.exclude = empty;
            table.setVisible(!empty);
            if (chatPane != null && !chatPane.isDisposed() && table.getParent().isVisible()) {
                chatPane.layout(true, true);
            }
        }
        if (empty) {
            return;
        }
        int rows = AuxiliaryTableRows.visibleRows(table.getItemCount());
        int clientHeight = rows * Math.max(1, table.getItemHeight());
        if (table.getHeaderVisible()) {
            clientHeight += table.getHeaderHeight();
        }
        // SWT computes the platform-specific trim (borders and scrollbars).
        // Fixed pixel heights are wrong on Windows with HiDPI/font scaling.
        int actualHeight = table.computeTrim(0, 0, 0, clientHeight).height;
        if (data.heightHint != actualHeight) {
            data.heightHint = actualHeight;
            if (chatPane != null && !chatPane.isDisposed() && table.getParent().isVisible()) {
                chatPane.layout(true, true);
            }
        }
    }

    /** Display unique file paths changed in any turn of the selected thread. */
    private void showChangedFiles(String reviewThreadId) {
        if (changedFilesTable == null || changedFilesTable.isDisposed()
                || !java.util.Objects.equals(reviewThreadId, threadId)) {
            return;
        }
        List<Review> reviews = fileChanges.reviewsForThread(reviewThreadId);
        boolean sameThread = java.util.Objects.equals(changedFilesDisplayedThread, reviewThreadId);
        if (!sameThread || !displayedFileReviews.equals(reviews)) {
            int selectedIndex = changedFilesTable.getSelectionIndex();
            int oldTop = changedFilesTable.getTopIndex();
            Path selectedPath = sameThread && selectedIndex >= 0 && selectedIndex < displayedFileReviews.size()
                    ? displayedFileReviews.get(selectedIndex).resolvedPath() : null;
            Path topPath = sameThread && oldTop >= 0 && oldTop < displayedFileReviews.size()
                    ? displayedFileReviews.get(oldTop).resolvedPath() : null;
            changedFilesTable.setRedraw(false);
            try {
                changedFilesTable.removeAll();
                int nextSelection = -1, nextTop = -1;
                for (int index = 0; index < reviews.size(); index++) {
                    Review review = reviews.get(index);
                    TableItem item = new TableItem(changedFilesTable, SWT.NONE);
                    item.setText(new String[] { review.marker(), ChangedFileNavigation.displayPath(
                            review.resolvedPath(), fileChanges.cwd(reviewThreadId, currentCwd)) });
                    item.setData(review);
                    if (review.resolvedPath().equals(selectedPath)) nextSelection = index;
                    if (review.resolvedPath().equals(topPath)) nextTop = index;
                }
                if (nextSelection >= 0) changedFilesTable.setSelection(nextSelection);
                else changedFilesTable.deselectAll();
                if (!reviews.isEmpty()) changedFilesTable.setTopIndex(nextTop >= 0 ? nextTop
                        : sameThread ? Math.min(oldTop, reviews.size() - 1) : 0);
                changedFilesDisplayedThread = reviewThreadId;
                displayedFileReviews = List.copyOf(reviews);
            } finally {
                changedFilesTable.setRedraw(true);
            }
        }
        resizeAuxiliaryTable(changedFilesTable);
        String collectionDiagnostic = fileChanges.collectionStatus(reviewThreadId);
        String suffix = fileChanges.collectionPending(reviewThreadId)
                ? " — " + UiMessages.text("view.changes.collecting")
                : collectionDiagnostic != null && !collectionDiagnostic.isBlank()
                        ? " — " + UiMessages.text("view.changes.collectionIncomplete")
                        : reviewThreadId != null && changedFilesHistoryLoading.contains(reviewThreadId)
                                ? " — " + UiMessages.text("view.changes.loadingTurns")
                                : reviewThreadId != null && changedFilesHistoryFailed.contains(reviewThreadId)
                                        ? " — " + UiMessages.text("view.changes.historyIncomplete")
                                        : reviews.isEmpty() ? " — " + UiMessages.text("view.changes.noneRecorded")
                                                : " — A: Add / D: Delete / M: Mod";
        if (changedFilesCount != reviews.size()) {
            changedFilesCount = reviews.size();
            updateChangedFilesButton();
        }
        String label = "Changed files (" + reviews.size() + ")" + suffix;
        if (!label.equals(changedFilesLabel.getText())) {
            changedFilesLabel.setText(label);
            changedFilesLabel.getParent().layout(true, true);
        }
        changedFilesLabel.setToolTipText(collectionDiagnostic == null || collectionDiagnostic.isBlank()
                ? reviews.isEmpty() ? UiMessages.text("view.changes.noneRecordedDetail") : null
                : collectionDiagnostic);
    }

    /**
     * Paged, read-only backfill, done away from the SWT thread. A failed or
     * interrupted history fetch never publishes an incomplete snapshot as
     * though it represented the entire conversation.
     */
    private void loadAllThreadChangedFiles(String id, Path historyCwd) {
        if (id == null || id.isBlank()) {
            return;
        }
        if (changedFilesHistoryLoaded.contains(id)) {
            if (fileChanges.hasThreadIndex(id)) {
                return;
            }
            // A previously indexed thread can be evicted from the bounded
            // in-memory review cache. Reload it when reopened instead of
            // silently presenting an empty Changed Files table.
            changedFilesHistoryLoaded.remove(id);
        }
        if (!changedFilesHistoryLoading.add(id)) {
            return;
        }
        changedFilesHistoryFailed.remove(id);
        long generation = changedFilesHistoryGeneration.getOrDefault(id, 0L);
        CodexUiService historyService = service;
        boolean hadConnection = historyService != null && historyService.isConnected();
        long connection = hadConnection ? historyService.connectionGeneration() : -1L;
        java.util.function.BooleanSupplier sameConnection = () -> hadConnection
                && historyService == service && historyService.isConnected()
                && historyService.connectionGeneration() == connection;
        if (id.equals(threadId)) {
            showChangedFiles(id);
        }
        CompletableFuture.supplyAsync(() -> {
            fileChanges.restoreTurnHistory(id, historyCwd);
            // Local comparisons and the local path index also work while the
            // separate history/control connection is disconnected.
            if (!sameConnection.getAsBoolean()) return null;
            FileChangeSupport.HistoryBuilder builder = new FileChangeSupport.HistoryBuilder(historyCwd);
            Set<String> cursors = new HashSet<>();
            String cursor = null;
            boolean itemPages = false;
            do {
                if (!sameConnection.getAsBoolean()) return null;
                ThreadDetailsPage page = historyService.readThreadDetailsPage(id, cursor, itemPages).join();
                if (!sameConnection.getAsBoolean()) return null;
                builder.appendPage(page.turns());
                fileChanges.acceptHistoryTurns(id, historyCwd, page.turns());
                cursor = page.nextCursor();
                itemPages = page.itemPages();
                if (cursor != null && !cursors.add(cursor)) {
                    throw new IllegalStateException("Repeated thread history cursor");
                }
            } while (cursor != null && !viewDisposed);
            if (viewDisposed || !sameConnection.getAsBoolean()) {
                return null;
            }
            fileChanges.completeHistoryLoad(id, builder);
            return builder.finish();
        }).whenComplete((snapshot, error) -> {
            boolean connectionChanged = hadConnection && !sameConnection.getAsBoolean();
            if (connectionChanged) {
                // An old result is neither an authoritative snapshot nor
                // a failure of the new connection.
                changedFilesHistoryFailed.remove(id);
            } else if (error == null && snapshot != null) {
                fileChanges.mergeHistory(id, snapshot);
                if (changedFilesHistoryGeneration.getOrDefault(id, 0L) == generation) {
                    changedFilesHistoryLoaded.add(id);
                }
            } else if (error != null && !viewDisposed) {
                changedFilesHistoryFailed.add(id);
                CodexPlugin.logError("Unable to load complete Changed files for thread " + id, error);
            } else if (!viewDisposed) {
                changedFilesHistoryFailed.add(id);
            }
            changedFilesHistoryLoading.remove(id);
            ui(() -> {
                if (id.equals(threadId)) {
                    showChangedFiles(id);
                    CodexTurnCoordinator.Run run = selectedRun;
                    // Backfill can enrich an earlier displayed request, including
                    // one that had no file metadata in the initial snapshot.
                    // Refresh its reserved result position without replaying the
                    // active turn or replacing a live stream/question panel.
                    if (run == null) {
                        refreshSavedThreadFileResults();
                    } else {
                        chatRenderer.refreshFileChangesForVisibleTurns();
                        if (!run.busy() && id.equals(run.threadId())) {
                            chatRenderer.appendFileChanges(run.turnId(), fileChanges.filesForTurn(id, run.turnId()));
                        }
                    }
                    // The previous fetch may have returned the thread just
                    // before its last edit was persisted. Fetch its final
                    // read-only snapshot once instead of caching that gap.
                    if ((connectionChanged || !hadConnection) && service != null && service.isConnected()) {
                        loadAllThreadChangedFiles(id, historyCwd);
                    } else if (error == null && snapshot != null
                            && changedFilesHistoryGeneration.getOrDefault(id, 0L) != generation
                            && (run == null || !run.busy())) {
                        loadAllThreadChangedFiles(id, historyCwd);
                    }
                }
            });
        });
    }

    /** Enrich reserved result slots without closing open activity details or resetting WebView paging. */
    private void refreshSavedThreadFileResults() {
        if (visibleSavedThreadId == null || selectedRun != null || visibleSavedThreadEpoch != displayEpoch
                || !visibleSavedThreadId.equals(threadId)
                || transcript == null || transcript.isDisposed()) return;
        chatRenderer.refreshFileChangesForVisibleTurns();
    }

    private void resetChangedFiles(String message) {
        changedFilesDisplayedThread = null;
        displayedFileReviews = List.of();
        changedFilesCount = 0;
        updateChangedFilesButton();
        if (changedFilesTable != null && !changedFilesTable.isDisposed()) {
            changedFilesTable.removeAll();
            resizeAuxiliaryTable(changedFilesTable);
        }
        if (changedFilesLabel != null && !changedFilesLabel.isDisposed()) {
            changedFilesLabel.setText(message);
        }
    }

    private List<ChatTranscriptRenderer.ChangedFileAction> changedFileActions(
            String ownerTurn, FileChangeRecord files) {
        String ownerThread = threadId;
        Path ownerCwd = fileChanges.cwd(ownerThread, currentCwd);
        var shell = getSite().getShell();
        ArrayList<ChatTranscriptRenderer.ChangedFileAction> actions = new ArrayList<>();
        for (FileChangeRecord.File file : files.files()) {
            try {
                HistoricalChangeReference ref = fileChanges.reference(ownerThread, ownerTurn, files.itemId(), file, ownerCwd);
                var labels = ChangedFileNavigation.labels(ref.resolvedPath(), ownerCwd);
                // FileChangeSupport may have used the IDE process directory for an old
                // relative reference. Do not present that guess as an actual OS path.
                Set<Path> originals = ownerThread != null && ownerThread.equals(visibleSavedThreadId)
                        && !savedPathsWithoutBase.isEmpty() ? savedPathsWithoutBase.get(ownerTurn) : null;
                boolean absolutePathKnown = originals != null ? originals.contains(ref.resolvedPath())
                        : file.path() != null && !file.path().isBlank()
                                && (ref.cwd() != null && ref.cwd().isAbsolute() || Path.of(file.path()).isAbsolute());
                actions.add(new ChatTranscriptRenderer.ChangedFileAction(file.marker(), labels.original(),
                        UiMessages.text("view.changes.compare") + "\n" + ref.resolvedPath(),
                        () -> HistoricalReviewUi.open(fileChanges, service, ref, shell),
                        () -> ChangedFileNavigation.reveal(ref.resolvedPath(), shell),
                        ref.resolvedPath(), ref.cwd(), labels.project() == null ? null
                                : new ChangedFilesList.ProjectPath(labels.project(), labels.relative()),
                        absolutePathKnown));
            } catch (InvalidPathException error) {
                actions.add(new ChatTranscriptRenderer.ChangedFileAction(file.marker(), file.path(), file.path(),
                        () -> MessageDialog.openWarning(shell, UiMessages.text("view.changes.unavailable"),
                                "Invalid file path in saved history: " + file.path()), () -> { }));
            }
        }
        return List.copyOf(actions);
    }

    private void openChangedFilesHistory() {
        String id = threadId;
        if (id == null || id.isBlank()) {
            setStatus(UiMessages.text("historyDetails.noThread"));
            return;
        }
        new ThreadHistoryDialog(getSite().getShell(), service, fileChanges, id,
                fileChanges.cwd(id, currentCwd), null, true, true).open();
    }

    private void revealSelectedChangedFile() {
        if (changedFilesTable == null || changedFilesTable.isDisposed()) return;
        int index = changedFilesTable.getSelectionIndex();
        if (index >= 0 && changedFilesTable.getItem(index).getData() instanceof Review review) {
            ChangedFileNavigation.reveal(review.resolvedPath(), getSite().getShell());
        }
    }

    private void openSelectedChangedFile() {
        if (changedFilesTable == null || changedFilesTable.isDisposed()) {
            return;
        }
        int index = changedFilesTable.getSelectionIndex();
        if (index < 0) {
            return;
        }
        Object value = changedFilesTable.getItem(index).getData();
        if (value instanceof Review review) {
            String ownerThread = threadId;
            HistoricalReviewUi.openThread(fileChanges, service, ownerThread, review.resolvedPath(),
                    fileChanges.cwd(ownerThread, currentCwd), review, getSite().getShell());
        }
    }

    private void connect() {
        setStatus("Preparing Codex runtime");
        if (connectButton != null && !connectButton.isDisposed()) {
            connectButton.setEnabled(false);
        }
        CodexUiService current = service;
        if (current == null) {
            showError("Connection failed", new IllegalStateException("Codex UI service is not initialized"));
            return;
        }
        try {
            CompletableFuture<Void> connection = current.connect();
            if (connection == null) {
                showError("Connection failed", new IllegalStateException("Connect returned no result"));
                return;
            }
            connection.whenComplete((ignored, error) -> ui(() -> {
                if (connectButton != null && !connectButton.isDisposed()) {
                    connectButton.setEnabled(true);
                }
                updateConnectButtonVisibility();
                if (error == null) {
                    setStatus("Connected");
                    refreshAccount();
                    refreshRateLimits();
                    refreshModels();
                    if (threadId != null) {
                        loadAllThreadChangedFiles(threadId, fileChanges.cwd(threadId, currentCwd));
                    }
                    if (isThreadHistoryVisible()) {
                        refreshThreads();
                    }
                } else {
                    showError("Connection failed", error);
                }
            }));
        } catch (RuntimeException error) {
            if (connectButton != null && !connectButton.isDisposed()) {
                connectButton.setEnabled(true);
            }
            showError("Connection failed", error);
        }
    }

    private void refreshAccount() {
        CodexUiService current = service;
        long generation = current.connectionGeneration();
        long revision = ++accountRevision;
        account = AccountReadResult.empty();
        clearRateLimits(null);
        current.accountRead().whenComplete((result, error) -> ui(() -> {
            if (service != current || revision != accountRevision || !current.isConnected()
                    || generation != current.connectionGeneration()) return;
            if (error != null) {
                showError("Unable to read Codex account", error);
                return;
            }
            account = result == null ? AccountReadResult.empty() : result;
            updateAccountButton();
            if (account.account() == null || account.account().type() == null) {
                clearRateLimits(UiMessages.text("view.rateLimit.signIn"));
            }
        }));
    }

    private void clearRateLimits(String reason) {
        rateLimitsRead = null;
        rateLimitsRefreshPending = false;
        rateLimitsGeneration = -1;
        rateLimitsAttempt = null;
        rateLimitsUpdated = null;
        rateLimitsFailed = false;
        rateLimits = RateLimitsReadResult.empty();
        updateRateLimitLabels(reason);
    }

    private void pollRateLimits() {
        if (fiveHourGauge == null || fiveHourGauge.isDisposed()) return;
        uiScheduler.timer(RATE_LIMIT_POLL_MILLIS, this::pollRateLimits, null);
        refreshVisibleRateLimits(Instant.now());
    }

    private void refreshVisibleRateLimits(Instant now) {
        if (fiveHourGauge == null || fiveHourGauge.isDisposed() || !fiveHourGauge.isVisible()
                || fiveHourGauge.getShell().getMinimized()) return;
        if (service == null || !service.isConnected()) {
            if (rateLimitsGeneration != -1) clearRateLimits(UiMessages.text("view.rateLimit.disconnected"));
            return;
        }
        if (account.account() == null || !"chatgpt".equalsIgnoreCase(account.account().type())) return;
        if (rateLimitsGeneration != service.connectionGeneration() || rateLimitsAttempt == null
                || now.isBefore(rateLimitsAttempt) || !now.isBefore(rateLimitsAttempt.plusSeconds(RATE_LIMIT_REFRESH_SECONDS))) {
            requestRateLimits(false);
        }
    }

    private void refreshRateLimits() {
        // A notification may arrive on a worker thread. Switching conversations must not drop
        // its completion or leave the account-wide gauge permanently marked as refreshing.
        SwtUiScheduler scheduler = uiScheduler;
        if (scheduler != null) scheduler.async(() -> requestRateLimits(true), null);
    }

    private void requestRateLimits(boolean queueAfterCurrent) {
        CodexUiService current = service;
        if (current == null || !current.isConnected()) {
            clearRateLimits(UiMessages.text("view.rateLimit.disconnected"));
            return;
        }
        long generation = current.connectionGeneration();
        if (rateLimitsGeneration != generation) clearRateLimits(null);
        if (rateLimitsRead != null) {
            // Preserve one trailing server event, not a backlog of clicks or timer ticks.
            rateLimitsRefreshPending |= queueAfterCurrent;
            return;
        }
        rateLimitsGeneration = generation;
        rateLimitsAttempt = Instant.now();
        SwtUiScheduler scheduler = uiScheduler;
        var request = current.accountRateLimitsRead(generation);
        rateLimitsRead = request;
        updateRateLimitLabels(null);
        request.whenComplete((result, error) -> scheduler.async(() -> {
            if (rateLimitsRead != request) return; // Account changed or signed out.
            boolean pending = rateLimitsRefreshPending;
            rateLimitsRefreshPending = false;
            rateLimitsRead = null;
            if (service != current || !current.isConnected() || current.connectionGeneration() != generation) {
                clearRateLimits(UiMessages.text("view.rateLimit.disconnected"));
            } else {
                rateLimitsFailed = error != null || result == null;
                if (!rateLimitsFailed) {
                    rateLimits = result;
                    rateLimitsUpdated = Instant.now();
                }
                updateRateLimitLabels(null);
            }
            if (pending) requestRateLimits(false);
        }, null));
    }

    private void refreshModels() {
        CodexUiService current = service;
        long connection = current.connectionGeneration();
        current.modelList().whenComplete((result, error) -> ui(() -> {
            if (service != current || connection != current.connectionGeneration()
                    || !current.isConnected() || modelCombo == null || modelCombo.isDisposed()) {
                return;
            }
            if (error != null) {
                showError("Unable to list Codex models", error);
                return;
            }
            // Keep choices made while the request was in flight, including
            // an explicit Default effort, before rebuilding the combos.
            String pendingModel = firstNonBlank(desiredModelId, selectedModel());
            boolean preserveRuntimeEffort = reasoningEffortSelectionInitialized;
            String pendingEffort = preserveRuntimeEffort ? desiredReasoningEffort : selectedEffort();
            List<ModelInfo> available = result == null || result.data() == null
                    ? List.of()
                    : result.data().stream().filter(model -> model != null && !model.hidden()).toList();
            models = includeHistoricalModel(available, pendingModel);
            modelCombo.removeAll();
            for (ModelInfo model : models) {
                modelCombo.add(ProtocolAdapters.modelLabel(model));
            }
            String preferred = firstNonBlank(desiredModelId, pendingModel);
            if (preferred == null) {
                IPreferenceStore store = CodexPlugin.requireDefault().getPreferenceStore();
                preferred = PreferenceConstants.preferredStartupModel(
                        store.getString(PreferenceConstants.MODEL_SELECTION_MODE),
                        store.getString(PreferenceConstants.LAST_USED_MODEL),
                        store.getString(PreferenceConstants.DEFAULT_MODEL));
            }
            int selected = findModelIndex(preferred);
            if (!models.isEmpty()) {
                modelCombo.select(selected < 0 ? 0 : selected);
                desiredModelId = selectedModel();
                rememberLastUsedModel(desiredModelId);
            }
            desiredReasoningEffort = pendingEffort;
            updateEffortCombo(
                    pendingEffort,
                    preserveRuntimeEffort && pendingEffort == null,
                    !preserveRuntimeEffort);
            reasoningEffortSelectionInitialized = !models.isEmpty() || preserveRuntimeEffort;
        }));
    }

    private void refreshThreads() {
        historyGeneration++;
        historyLoading = false;
        historyNextCursor = null;
        if (historyRecentOnly()) {
            historyTable.setRedraw(false);
            try {
                historyTable.removeAll();
                if (turns != null) {
                    for (Entry entry : turns.sessionHistory()) {
                        if (!archivedThreadIds.contains(entry.id())) addHistoryEntry(entry);
                    }
                    showRecentRunsInHistory();
                }
            } finally {
                historyTable.setRedraw(true);
            }
            historyLoadMoreButton.setEnabled(false);
            long generation = historyGeneration;
            historyStatus.setText("Loading recent threads...");
            service.threadHistory(null, null, HISTORY_PAGE_SIZE, false).whenComplete((page, error) -> ui(() -> {
                if (generation != historyGeneration || historyTable == null || historyTable.isDisposed()) return;
                if (error != null) {
                    CodexPlugin.logError("Unable to list recent Codex threads", unwrap(error));
                    historyStatus.setText("History load failed: " + safeMessage(unwrap(error)));
                    return;
                }
                long cutoff = Instant.now().getEpochSecond() - 3 * 24 * 60 * 60;
                if (page != null && !page.entries().isEmpty()) {
                    Set<String> seen = visibleHistoryIds();
                    for (Entry entry : page.entries()) {
                        if (entry.timestamp() < cutoff || archivedThreadIds.contains(entry.id())
                                || isPendingChildThread(entry.id())) continue;
                        if (seen.add(entry.id())) addHistoryEntry(entry);
                    }
                }
                historyStatus.setText(UiMessages.text("view.history.sessionCount", historyTable.getItemCount()));
            }));
            return;
        }
        loadThreadPage(true);
    }

    /** MULTIPLE worker/advisor thread that is not archived yet; shown only as its live run row. */
    private boolean isPendingChildThread(String id) {
        return childThreads != null && childThreads.isPendingChildThread(id);
    }

    /** A MULTIPLE team ended and one of its sub-agent threads moved to the archived history. */
    private void onChildThreadArchived(String id) {
        ui(() -> {
            archivedThreadIds.add(id);
            if (historyTable == null || historyTable.isDisposed() || historyArchived()) return;
            for (TableItem item : historyTable.getItems()) {
                Object value = item.getData();
                if ((value instanceof Entry entry && id.equals(entry.id()))
                        || (value instanceof CodexTurnCoordinator.Run run && id.equals(run.threadId()))) {
                    item.dispose();
                }
            }
        });
    }

    /** Snapshot visible IDs once for this page, including its existing live rows. */
    private Set<String> visibleHistoryIds() {
        Set<String> ids = new HashSet<>();
        for (TableItem item : historyTable.getItems()) {
            Object value = item.getData();
            if (value instanceof Entry entry) {
                ids.add(entry.id());
            } else if (value instanceof CodexTurnCoordinator.Run run) {
                ids.add(run.threadId());
            }
        }
        return ids;
    }

    private void addHistoryEntry(Entry entry) {
        TableItem item = new TableItem(historyTable, SWT.NONE);
        item.setText(new String[] { renamedThreadTitles.getOrDefault(entry.id(), entry.title()),
                formatThreadSettings(entry.model(), entry.reasoningEffort()), formatDate(entry.timestamp()) });
        item.setData(entry);
    }

    private void loadMoreThreads() {
        loadThreadPage(false);
    }

    private record HistoryPagePresentation(ThreadHistoryPage page, Map<String, String> savedModels) {
    }

    private void loadThreadPage(boolean reset) {
        if (historyLoading || historyTable == null || historyTable.isDisposed()) {
            return;
        }
        if (!reset && (historyNextCursor == null || historyNextCursor.isBlank())) {
            return;
        }

        if (reset) {
            historyGeneration++;
            historyNextCursor = null;
            historyRequestedCursors.clear();
        }
        long generation = historyGeneration;
        String cursor = reset ? null : historyNextCursor;
        if (cursor != null) historyRequestedCursors.add(cursor);
        // All-history mode is deliberately independent of the active project.
        Path filterCwd = null;
        historyLoading = true;
        historyLoadMoreButton.setEnabled(false);
        historyStatus.setText(reset ? "Loading recent threads..." : "Loading more threads...");

        boolean archived = historyArchived();
        ThreadSettingsStore settings = threadSettingsStore;
        service.threadHistory(filterCwd, cursor, HISTORY_PAGE_SIZE, archived)
                .thenApplyAsync(page -> {
                    ThreadHistoryPage safePage = page == null ? new ThreadHistoryPage(List.of(), null) : page;
                    Map<String, String> savedModels = new HashMap<>();
                    if (settings != null) {
                        for (Entry entry : safePage.entries()) {
                            settings.get(entry.id()).ifPresent(value ->
                                    savedModels.put(entry.id(), formatThreadSettings(value)));
                        }
                    }
                    return new HistoryPagePresentation(safePage, Map.copyOf(savedModels));
                }).whenComplete((presentation, error) -> ui(() -> {
            if (generation != historyGeneration || historyTable == null || historyTable.isDisposed()) {
                return;
            }
            historyLoading = false;
            if (error != null) {
                Throwable cause = unwrap(error);
                CodexPlugin.logError("Unable to list Codex threads", cause);
                showRecentRunsInHistory();
                historyStatus.setText("History load failed: " + safeMessage(cause));
                historyLoadMoreButton.setEnabled(historyNextCursor != null && !historyNextCursor.isBlank());
                return;
            }
            ThreadHistoryPage safePage = presentation.page();
            if (reset) {
                historyTable.setRedraw(false);
                try {
                    historyTable.removeAll();
                } finally {
                    historyTable.setRedraw(true);
                }
            }
            historyTable.setRedraw(false);
            try {
                Set<String> seen = safePage.entries().isEmpty() ? Set.of() : visibleHistoryIds();
                for (Entry entry : safePage.entries()) {
                    if (!archived && isPendingChildThread(entry.id())) continue;
                    if (!seen.add(entry.id())) continue;
                    TableItem item = new TableItem(historyTable, SWT.NONE);
                    String savedModel = presentation.savedModels().get(entry.id());
                    if (savedModel == null) {
                        savedModel = formatThreadSettings(entry.model(), entry.reasoningEffort());
                    }
                    item.setText(new String[] {
                            renamedThreadTitles.getOrDefault(entry.id(), entry.title()),
                            savedModel, formatDate(entry.timestamp()) });
                    item.setData(entry);
                    if (entry.id().equals(entry.title())) {
                        // Old Codex previews may have been truncated inside the
                        // scope preamble. The actual user prompt only exists in
                        // thread/read; restore it without exposing the preamble.
                        repairLegacyTitle(entry, item, generation);
                    }
                }
            } finally {
                historyTable.setRedraw(true);
            }
            String next = safePage.nextCursor();
            boolean repeatedCursor = next != null && historyRequestedCursors.contains(next);
            historyNextCursor = repeatedCursor ? null : next;
            historyLoadMoreButton.setEnabled(historyNextCursor != null && !historyNextCursor.isBlank());
            if (!archived) showRecentRunsInHistory();
            historyStatus.setText(historyTable.getItemCount() + " thread(s) loaded"
                    + (repeatedCursor ? "; repeated page cursor, refresh history to retry"
                            : historyLoadMoreButton.getEnabled() ? "; more available" : ""));
        }));
    }

    private record LegacyTitleRequest(CodexUiService service, long connection, String threadId) {
    }

    private void repairLegacyTitle(Entry entry, TableItem item, long generation) {
        CodexUiService current = service;
        LegacyTitleRequest request = new LegacyTitleRequest(current, current.connectionGeneration(), entry.id());
        CompletableFuture<String> titleRead = pendingLegacyTitles.computeIfAbsent(request, key ->
                current.readThread(key.threadId()).thenApplyAsync(snapshot -> {
                    String text = ThreadTranscriptFormatter.firstUserText(snapshot);
                    return text == null ? null : boundedOneLine(text, 160);
                }));
        titleRead.whenComplete((title, error) -> {
            pendingLegacyTitles.remove(request, titleRead);
            if (error != null || title == null) return;
            ui(() -> {
                if (generation == historyGeneration && service == current
                        && current.connectionGeneration() == request.connection()
                        && !item.isDisposed() && item.getData() == entry
                        && !renamedThreadTitles.containsKey(entry.id())) {
                    item.setText(0, title);
                }
            });
        });
    }

    private void openSelectedThread() {
        int index = historyTable.getSelectionIndex();
        if (index < 0) {
            return;
        }
        Object value = historyTable.getItem(index).getData();
        if (value instanceof CodexTurnCoordinator.Run run) {
            openRun(run);
        } else if (value instanceof Entry entry) {
            openHistoryThread(entry.id(), historyArchived());
        }
    }

    private void openHistoryThread(String requestedThreadId) {
        openHistoryThread(requestedThreadId, false);
    }

    private void openHistoryThread(String requestedThreadId, boolean archived) {
        // Reading a conversation is not an execution. Never call thread/resume
        // merely to open its transcript: a separate App Server may still be
        // processing this exact thread, and resume would contend with it.
        CodexTurnCoordinator.Run live = turns == null ? null : turns.latestForThread(requestedThreadId);
        if (live != null) {
            openRun(live);
            return;
        }
        long epoch;
        synchronized (runDisplayLock) {
            epoch = ++displayEpoch;
            cancelInlineUserInputSilently();
            stopTurnPresentation();
            clearPendingTranscriptUpdates();
            clearPendingStatusUpdate();
            selectedRun = null;
            selectedTeamSequence = 0L;
            archivedReadOnlyThreadId = archived ? requestedThreadId : null;
            threadId = null; // Never accidentally send to the previous selection.
            turnId = null;
            threadToolSignature = null;
        }
        ThreadSettingsStore settings = threadSettingsStore;
        setStatus("Loading saved thread");
        sendButton.setEnabled(false);
        stopButton.setEnabled(false);
        chatRenderer.clear();
        // The conversation-only view needs the whole thread; the normal view only a recent window.
        boolean fullConversation = conversationOnly();
        chatRenderer.setConversationOnly(fullConversation);
        MultipleChildThreadHousekeeping housekeeping = childThreads;
        CodexUiService current = service;
        // thread/read is read-only. A *new dedicated worker* resumes on Send.
        (fullConversation ? service.readThread(requestedThreadId) : service.readThreadWindow(requestedThreadId))
                .thenApplyAsync(snapshot -> {
                    if (snapshot == null || snapshot.id() == null || snapshot.id().isBlank()) {
                        throw new IllegalStateException("Codex thread/read returned no thread");
                    }
                    ThreadSettingsStore.Settings remembered = settings == null
                            ? null : settings.get(requestedThreadId).orElse(null);
                    Path savedCwd = pathOrNull(snapshot.cwd());
                    fileChanges.setThreadCwd(snapshot.id(), savedCwd);
                    fileChanges.restoreTurnHistory(snapshot.id(), savedCwd);
                    fileChanges.acceptHistoryTurns(snapshot.id(), savedCwd, snapshot.turns());
                    List<TurnTranscript> transcript = ThreadTranscriptFormatter.turns(snapshot);
                    if (fullConversation) {
                        transcript = MultipleTeamReplies.merge(transcript,
                                teamRepliesByLeadTurn(housekeeping, current, snapshot.id()));
                    }
                    String model = firstNonBlank(
                            JsonValues.string(snapshot.raw().get("model")),
                            remembered == null ? null : remembered.model());
                    String effort = firstNonBlank(
                            JsonValues.string(snapshot.raw().get("reasoningEffort")),
                            remembered == null ? null : remembered.reasoningEffort());
                    return new LoadedThread(snapshot.id(), snapshot.cwd(), model, effort,
                            fullConversation ? transcript : compactTurnsForUi(transcript),
                            latestPlanFromTurns(transcript), fullConversation || activityHistory == null
                                    ? Map.of() : activityHistory.restore(snapshot));
                })
                .whenComplete((loaded, error) -> ui(() -> {
                    if (epoch != displayEpoch) {
                        return;
                    }
                    if (error != null) {
                        newThread();
                        showError("Unable to read thread history", error);
                        return;
                    }
                    if (archivedThreadIds.contains(requestedThreadId)) {
                        archivedReadOnlyThreadId = requestedThreadId;
                    }
                    loadThread(loaded);
                    setStatus("Thread history loaded");
                }));
    }

    void openRun(CodexTurnCoordinator.Run run) {
        if (run == null || viewDisposed) return;
        synchronized (runDisplayLock) {
            ++displayEpoch;
            cancelInlineUserInputSilently();
            stopTurnPresentation();
            clearPendingTranscriptUpdates();
            clearPendingStatusUpdate();
            turnActivity.clear();
            agentMessagePhases.clear();
            contextModeMcpItems.clear();
            clearContextModeActivity();
            if (selectedRun != run) selectedTeamSequence = 0L;
            selectedRun = run;
            archivedReadOnlyThreadId = null;
            threadId = run.threadId();
            turnId = run.turnId();
            threadToolSignature = run.submission().configurationSignature();
            currentCwd = run.submission().cwd();
            restoreThreadProjects(workingScopeOf(run));
            activeTurnMode = run.submission().mode();
            fileChanges.setThreadCwd(threadId, currentCwd);
            showChangedFiles(threadId);
            ThreadSnapshot initial = run.initialThread();
            runSnapshotAwaitingReady = initial == null;
            chatRenderer.setConversationOnly(conversationOnly());
            PreparedConversation prepared = null;
            if (conversationOnly() && run.threadId() != null && !run.threadId().isBlank()) {
                // A resumed session only carries a recent window. The whole conversation
                // is loaded first, then this method runs again with the prepared result.
                prepared = preparedConversations.remove(run);
                if (prepared == null) {
                    chatRenderer.clear();
                    setStatus("Loading the whole conversation");
                    requestFullConversation(run);
                    return;
                }
            }
            var initialActivity = conversationOnly() || activityHistory == null ? null
                    : activityHistory.previous(run, () -> uiForRun(run, () -> openRun(run)));
            if (initialActivity == null && activityHistory != null && !conversationOnly()) {
                chatRenderer.clear();
                setStatus(UiMessages.text("history.activity.loading"));
                return;
            }
            List<TurnTranscript> initialTurns = ThreadTranscriptFormatter.turns(initial);
            List<TurnTranscript> previous = prepared != null ? prepared.previous()
                    : conversationOnly() ? initialTurns : compactTurnsForUi(initialTurns);
            chatRenderer.renderTurns(previous, id -> turnTimingStore == null ? -1L
                    : turnTimingStore.get(run.threadId(), id).orElse(-1L),
                    initialActivity == null ? Map.of() : initialActivity);
            completedPlanText = latestPlanFromTurns(previous);
            resumedPlanText = completedPlanText;
            applyThreadSettings(run.submission().model(), run.submission().effort());
            chatRenderer.appendUser(run.submission().displayText());
            turnLatency.begin(run.submission().previousThreadId() == null);
            startTurnPresentation(activeTurnMode);

            // Snapshot + watermark is the handoff between replay and live events.
            // No thread/read/resume RPC, no stopped worker, and no stale disk
            // snapshot can overwrite an event that arrived during navigation.
            RunEventJournal.Snapshot snapshot = run.replay();
            selectedRunSequence = selectedTeamSequence = snapshot.sequence();
            replayingRun = true;
            try {
                for (RunEventJournal.Event event : snapshot.events()) {
                    onNotification(event.method(), event.params());
                }
                flushPendingTranscriptUpdatesNow();
                flushPendingActivityUpdateNow();
                if (snapshot.abbreviated()) {
                    activityEvent("History", "Older live output abbreviated; saved history retains the full transcript.");
                }
                applyRunState(run);
            } finally {
                replayingRun = false;
            }
            // The run's own turn comes from the journal above, so its team replies are
            // appended after it. Replies of a still-running turn are added once it ends.
            if (prepared != null && !run.busy()) {
                for (Message reply : prepared.ownTurnReplies()) {
                    chatRenderer.appendAssistant(reply.text());
                }
            }
            showChangedFiles(threadId);
            loadAllThreadChangedFiles(threadId, currentCwd);
        }
        if (turns != null) turns.deliverPendingRequests(run);
    }

    /** Whole-conversation data for one live run, computed off the UI thread. */
    private record PreparedConversation(List<TurnTranscript> previous, List<Message> ownTurnReplies) {
    }

    private final Map<CodexTurnCoordinator.Run, PreparedConversation> preparedConversations =
            new IdentityHashMap<>();

    /**
     * Reads the whole thread and its MULTIPLE replies, then reopens the run. Runs on the
     * UI thread only to start and to hand the result back; the reads happen off it.
     */
    private void requestFullConversation(CodexTurnCoordinator.Run run) {
        MultipleChildThreadHousekeeping housekeeping = childThreads;
        CodexUiService current = service;
        String leadThreadId = run.threadId();
        String ownTurnId = run.turnId();
        ThreadSnapshot initial = run.initialThread();
        long epoch = displayEpoch;
        CompletableFuture<PreparedConversation> loading = current == null
                ? CompletableFuture.failedFuture(new IllegalStateException("Codex is not connected"))
                : current.readThread(leadThreadId).thenApplyAsync(snapshot -> {
                    List<TurnTranscript> all = ThreadTranscriptFormatter.turns(snapshot);
                    Map<String, List<Message>> replies = new LinkedHashMap<>(
                            teamRepliesByLeadTurn(housekeeping, current, leadThreadId));
                    // The run's own turn is replayed from the journal, so only its replies are kept.
                    List<Message> own = ownTurnId == null ? null : replies.remove(ownTurnId);
                    List<TurnTranscript> previous = MultipleTeamReplies.merge(withoutTurn(all, ownTurnId), replies);
                    return new PreparedConversation(previous,
                            own == null ? List.of() : List.copyOf(own));
                });
        loading.whenComplete((conversation, error) -> ui(() -> {
            if (viewDisposed || selectedRun != run || displayEpoch != epoch) {
                return;
            }
            PreparedConversation result = conversation;
            if (error != null) {
                // Showing the recent window beats showing nothing.
                List<TurnTranscript> window = ThreadTranscriptFormatter.turns(initial);
                result = new PreparedConversation(withoutTurn(window, ownTurnId), List.of());
            }
            preparedConversations.put(run, result);
            openRun(run);
        }));
    }

    /** Team replies of every finished worker and advisor turn of a lead thread, by lead turn ID. */
    private static Map<String, List<Message>> teamRepliesByLeadTurn(
            MultipleChildThreadHousekeeping housekeeping, CodexUiService current, String leadThreadId) {
        LinkedHashMap<String, List<Message>> byTurn = new LinkedHashMap<>();
        if (housekeeping == null || current == null || leadThreadId == null) {
            return byTurn;
        }
        HashMap<String, List<TurnTranscript>> childTurns = new HashMap<>();
        HashMap<String, String> childReadFailures = new HashMap<>();
        for (TeamTurnLink link : housekeeping.teamTurnLinks(leadThreadId)) {
            String childId = link.childThreadId();
            String readFailure = childReadFailures.get(childId);
            List<Message> replies;
            if (readFailure != null) {
                replies = MultipleTeamReplies.unavailable(link, readFailure);
            } else {
                List<TurnTranscript> turns = childTurns.get(childId);
                try {
                    if (turns == null) {
                        turns = ThreadTranscriptFormatter.turns(current.readThread(childId).join());
                        childTurns.put(childId, turns);
                    }
                    replies = MultipleTeamReplies.repliesFor(link, turns);
                } catch (RuntimeException error) {
                    String reason = safeMessage(error);
                    if (turns == null) {
                        childReadFailures.put(childId, reason);
                    }
                    replies = MultipleTeamReplies.unavailable(link, reason);
                }
            }
            byTurn.computeIfAbsent(link.leadTurnId(), key -> new ArrayList<>()).addAll(replies);
        }
        return byTurn;
    }

    private static List<TurnTranscript> withoutTurn(List<TurnTranscript> turns, String turnId) {
        if (turnId == null) {
            return turns;
        }
        ArrayList<TurnTranscript> kept = new ArrayList<>(turns.size());
        for (TurnTranscript turn : turns) {
            if (turn != null && !turnId.equals(turn.id())) {
                kept.add(turn);
            }
        }
        return List.copyOf(kept);
    }

    private void applyRunState(CodexTurnCoordinator.Run run) {
        if (run.finishing()) {
            sendButton.setEnabled(false);
            stopButton.setEnabled(false);
            setStatus(UiMessages.text("view.status.finishing"));
            return;
        }
        // Keep Send available during a running turn for turn/steer, while
        // preventing a second turn/start through sendInstruction's busy guard.
        sendButton.setEnabled(!run.busy() || run.state() == CodexTurnCoordinator.State.RUNNING);
        stopButton.setEnabled(run.busy());
        if (run.busy()) {
            setStatus(run.needsUserInput() ? UiMessages.text("requestInput.awaiting") : run.diagnostic());
        } else {
            // A buffered running diagnostic must not repaint over completion.
            clearPendingStatusUpdate();
            flushPendingTranscriptUpdatesNow();
            chatRenderer.finishStreaming();
            flushPendingActivityUpdateNow();
            completeTurnPresentation(run.elapsedMillis());
            // A run may complete while another conversation is selected. When
            // reopened, the bounded event journal might not retain its final
            // turn/completed notification, so the normal completion callback
            // cannot be relied on to draw the request's result. The renderer
            // deduplicates this with a result already appended during replay.
            if (run.turnId() != null) {
                chatRenderer.appendFileChanges(run.turnId(),
                        fileChanges.filesForTurn(run.threadId(), run.turnId()));
            }
            showChangedFiles(run.threadId());
            turnId = null;
            setStatus(run.diagnostic());
            if (run.failure() != null) {
                chatRenderer.appendSystem(!run.hasStartedTurn() ? "Send failed"
                        : run.state() == CodexTurnCoordinator.State.PAUSED ? "Capacity paused" : "Turn failed",
                        safeMessage(run.failure()));
                restoreFailedDraft(run);
            }
        }
    }

    private void restoreFailedDraft(CodexTurnCoordinator.Run run) {
        // Never overwrite an unsent message from another selected thread.
        String draft = prompt.getText();
        if (run.hasStartedTurn()) {
            if (draft.isBlank() && run.state() == CodexTurnCoordinator.State.PAUSED) {
                prompt.setText(CodexTurnCoordinator.safeCapacityContinuation());
            }
            return;
        }
        if (!draft.isBlank() && !draft.trim().equals(run.submission().rawInstruction())) {
            return;
        }
        if (draft.isBlank()) {
            prompt.setText(run.submission().rawInstruction());
        }
        // A presentation failure can happen after clearAttachments but before
        // send() clears the draft. Restore both, not just an empty text box.
        if (attachments.isEmpty()) {
            for (CodexTurnCoordinator.DraftAttachment attachment : run.submission().attachments()) {
                addAttachment(new Attachment(attachment.label(), attachment.content(), attachment.sourcePath()));
            }
        }
    }

    private void showRecentRunsInHistory() {
        if (turns == null || historyTable == null || historyTable.isDisposed()) {
            return;
        }
        for (CodexTurnCoordinator.Run run : turns.recentRuns()) {
            showRunInHistory(run);
        }
    }

    private void showRunInHistory(CodexTurnCoordinator.Run run) {
        if (historyTable == null || historyTable.isDisposed() || run == null || historyArchived()) {
            return;
        }
        // A newly admitted run has no server thread ID until thread/start replies.
        // ConcurrentHashMap rejects null keys, including getOrDefault(null, ...).
        // Capture the ID once: the worker may assign it while this row is rendered.
        String historyThreadId = run.threadId();
        if (historyThreadId != null && archivedThreadIds.contains(historyThreadId)) {
            return;
        }
        if (historyRecentOnly()
                && run.submission().previousThreadId() != null
                && (turns == null || !turns.isSessionThread(historyThreadId))) return;
        // There must be one row per THREAD, not one row per turn.
        if (historyThreadId != null && turns != null) {
            CodexTurnCoordinator.Run latest = turns.latestForThread(historyThreadId);
            if (latest != null && latest != run) return;
        }
        TableItem item = null;
        for (TableItem candidate : historyTable.getItems()) {
            Object existing = candidate.getData();
            if (existing == run
                    || (existing instanceof CodexTurnCoordinator.Run other && historyThreadId != null
                            && historyThreadId.equals(other.threadId()))
                    || (existing instanceof Entry entry && historyThreadId != null
                            && historyThreadId.equals(entry.id()))) {
                item = candidate;
                break;
            }
        }
        if (item == null) {
            item = new TableItem(historyTable, SWT.NONE, 0);
        }
        String stateLabel = run.needsUserInput() ? "[needs input] " : switch (run.state()) {
            case STARTING -> "[starting] ";
            case RUNNING -> "[running] ";
            case RETRYING -> "[retrying] ";
            case STOPPING -> "[stopping] ";
            case PAUSED -> "[capacity paused] ";
            case FAILED -> !run.hasStartedTurn() ? "[send failed] " : "[turn failed] ";
            case STOPPED -> "[stopped] ";
            case COMPLETED -> "";
        };
        // Keep even a partially rendered row associated with its run, so an
        // error callback updates the row rather than leaving an orphan entry.
        item.setData(run);
        item.setText(new String[] {
                stateLabel + (historyThreadId == null ? run.title()
                        : renamedThreadTitles.getOrDefault(historyThreadId, run.title())),
                formatThreadSettings(run.submission().model(), run.submission().effort()),
                formatDate(run.createdAt()) });
        if (historyRecentOnly()) {
            historyStatus.setText(UiMessages.text("view.history.sessionCount", historyTable.getItemCount()));
        }
    }

    private void loadThread(LoadedThread loaded) {
        loadThread(loaded, null);
    }

    private void loadThread(LoadedThread loaded, CodexTurnCoordinator.Run liveRun) {
        synchronized (runDisplayLock) {
        displayEpoch++;
        visibleSavedThreadId = loaded.threadId();
        savedPathsWithoutBase = ChangedFileNavigation.pathsWithoutBase(loaded.cwd(), loaded.turns());
        visibleSavedThreadEpoch = displayEpoch;
        turnLatency.cancel();
        stopTurnPresentation();
        turnActivity.clear();
        agentMessagePhases.clear();
        clearPendingTranscriptUpdates();
        threadId = loaded.threadId();
        turnId = null;
        activeTurnMode = "default";
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        if (liveRun != null && liveRun.busy()) {
            restoreThreadProjects(workingScopeOf(liveRun));
        } else {
            restoreThreadProjects(loaded.threadId());
        }
        ProjectScope projectScope = currentProjectScope();
        threadToolSignature = currentThreadConfigurationSignature(store, projectScope);
        threadTools = List.of();
        threadConnectionGeneration = service.connectionGeneration();
        currentCwd = projectScope.workspaceRoot();
        if (currentCwd == null) {
            currentCwd = pathOrNull(loaded.cwd());
        }
        Path savedCwd = pathOrNull(loaded.cwd());
        fileChanges.setThreadCwd(threadId, savedCwd == null ? currentCwd : savedCwd);
        showChangedFiles(threadId);
        loadAllThreadChangedFiles(threadId, savedCwd == null ? currentCwd : savedCwd);
        String loadedThreadId = loaded.threadId();
        ToLongFunction<String> elapsedForTurn = turn -> turnTimingStore == null
                ? -1L
                : turnTimingStore.get(loadedThreadId, turn).orElse(-1L);
        if (liveRun != null && liveRun.busy()) {
            // The read-only snapshot may already contain partial answer items.
            // Restore the same live footer ordering as the foreground run,
            // including replies and steering messages inside this turn.
            chatRenderer.renderTurnsWithActiveTurn(loaded.turns(), elapsedForTurn,
                    liveRun.turnId(), liveRun.submission().displayText(), loaded.activity());
        } else {
            chatRenderer.renderTurns(loaded.turns(), elapsedForTurn, loaded.activity());
        }
        completedPlanText = loaded.latestPlan();
        resumedPlanText = completedPlanText;
        applyThreadSettings(loaded.model(), loaded.reasoningEffort());
        rememberThreadSettings(threadId, loaded.model(), loaded.reasoningEffort());
        // Loading history does not resume or restart a Codex process. The
        // actual thread/resume happens in the dedicated worker on the next Send.
        sendButton.setEnabled(true);
        stopButton.setEnabled(false);
        }
    }

    private void newThread() {
        synchronized (runDisplayLock) {
        // Detach the view only. The plugin-lifetime coordinator continues all
        // outstanding turns in their own processes.
        displayEpoch++;
        selectedRun = null;
        selectedRunSequence = selectedTeamSequence = 0L;
        runSnapshotAwaitingReady = false;
        cancelInlineUserInputSilently();
        clearPendingStatusUpdate();
        // Recover the composer if a slash-command draft left suggestions open.
        // Ordinary drafts are kept; only an unsent single-line command is cleared.
        if (prompt != null && !prompt.isDisposed()
                && SlashCommandSupport.looksLikeCommand(prompt.getText())
                && prompt.getText().indexOf('\n') < 0) {
            prompt.setText("");
        }
        hideSlashCommandSuggestions();
        threadId = null;
        archivedReadOnlyThreadId = null;
        turnId = null;
        activeTurnMode = "default";
        threadToolSignature = null;
        threadTools = List.of();
        threadConnectionGeneration = -1L;
        currentCwd = currentProjectScope().workspaceRoot();
        turnLatency.cancel();
        stopTurnPresentation();
        turnActivity.clear();
        agentMessagePhases.clear();
        clearPendingTranscriptUpdates();
        lastTurnTiming = null;
        completedPlanText = null;
        resumedPlanText = null;
        resetChangedFiles("Changed files (0) — no thread selected");
        if (chatRenderer != null) {
            chatRenderer.clear();
            chatRenderer.appendSystem("Thread", "New thread");
        }
        if (sendButton != null) {
            sendButton.setEnabled(true);
            stopButton.setEnabled(false);
        }
        }
    }

    private final TextQuestionReplyQueue<CodexTurnCoordinator.Run> textQuestionReplyQueue =
            new TextQuestionReplyQueue<>();
    private volatile CodexTurnCoordinator.Run steeringPending;
    private CodexTurnCoordinator.Run settingsUpdatePending;

    private void send() {
        // The keyboard shortcut also enters here. While a saved thread is
        // loading, the composer keeps its draft but does not yet own a target.
        if (sendButton == null || sendButton.isDisposed() || !sendButton.isEnabled()) {
            return;
        }
        // The terminal notification may still be queued on SWT. Do not
        // reinterpret an ordinary follow-up as steering, or queue it for replay.
        if (selectedRun != null && selectedRun.finishing()) {
            applyRunState(selectedRun);
            return;
        }
        String userText = prompt.getText().trim();
        if (userText.isEmpty()) {
            return;
        }
        if (userText.length() > MAX_PROMPT_CHARS) {
            showError("Prompt too large", new IllegalArgumentException(
                    "Prompt exceeds " + MAX_PROMPT_CHARS + " characters."));
            return;
        }
        SlashCommandSupport.ParsedCommand slash = SlashCommandSupport.parse(userText);
        if (slash != null) {
            hideSlashCommandSuggestions();
            if (executeSlashCommand(slash)) {
                prompt.setText("");
            }
            return;
        }
        if (SlashCommandSupport.looksLikeCommand(userText)) {
            setStatus("Unknown slash command");
            chatRenderer.appendSystem("Slash command",
                    "Unknown command: " + userText + "\nType / to see the commands supported by EDITROOM-mc-chappy.");
            updateSlashCommandSuggestions();
            return;
        }
        hideSlashCommandSuggestions();
        // App Server supports adding instructions to an active turn. Do not
        // force users to create another thread just to refine a running task.
        // During startup/retry the coordinator safely rejects this and keeps
        // the draft (there is no active turn ID to steer yet).
        if (selectedRun != null && selectedRun.busy()) {
            if ("compact".equals(selectedRun.submission().mode())) {
                setStatus("Context compaction is running; finish or stop it before sending instructions.");
                return; // Keep the draft for the next normal turn.
            }
            steerActiveTurn(userText, userText);
            return;
        }
        if (sendInstruction(userText, userText)) {
            prompt.setText("");
        }
    }

    private boolean sendInstruction(String displayText, String instruction) {
        return sendInstruction(displayText, instruction, false);
    }

    private boolean sendInstruction(String displayText, String instruction, boolean compact) {
        if (threadMaintenanceBusy.get()) {
            setStatus("Thread maintenance is in progress; send after it completes.");
            return false;
        }
        if (threadId != null && (archivedThreadIds.contains(threadId)
                || threadId.equals(archivedReadOnlyThreadId))) {
            slashCommandError("Archived threads are read-only. Restore with /unarchive before sending.");
            return false;
        }
        if (selectedRun != null && selectedRun.busy()) {
            setStatus("This thread is already running. Use New to start another parallel turn.");
            return false;
        }
        if (instruction == null || instruction.isBlank()) {
            return false;
        }
        ProjectScope projectScope = currentProjectScope();
        if (projectScope.projects().isEmpty()) {
            showError("No working projects", new IllegalStateException(
                    "Select at least one open Eclipse project before sending a prompt."));
            return false;
        }
        if (projectScope.workspaceRoot() == null) {
            showError("Workspace unavailable", new IllegalStateException(
                    "The Eclipse workspace directory could not be resolved."));
            return false;
        }
        Attachment outsideScope = attachments.stream()
                .filter(attachment -> attachment.sourcePath() != null
                        && !projectScope.allowsRead(attachment.sourcePath()))
                .findFirst()
                .orElse(null);
        if (outsideScope != null) {
            showError("Attachment read not permitted", new IllegalStateException(
                    outsideScope.label() + " is outside the permitted read scope. "
                            + "Review the external-file read setting in Preferences."));
            return false;
        }
        currentCwd = projectScope.workspaceRoot();
        AgentMode agentMode = compact ? AgentMode.AGENT : selectedAgentMode();
        boolean multiple = agentMode == AgentMode.MULTIPLE;
        String mode = compact ? "compact" : agentMode.appServerMode();
        String effectiveInstruction = !compact && "default".equals(mode) && resumedPlanText != null
                ? PlanHandoff.resumedPlanInstruction(resumedPlanText, instruction)
                : instruction;
        ExecutionSettingsPolicy.Selection executionSelection =
                ExecutionSettingsPolicy.requested(selectedModel(), selectedEffort());
        MultipleAgentSettings teamSettings = null;
        if (multiple) {
            // Settings are fixed for this team; Preference changes apply to the next run.
            teamSettings = MultipleAgentSettings.from(CodexPlugin.requireDefault().getPreferenceStore());
            String invalid = teamSettings.validate(availableModelIds(), availableModelEfforts());
            if (invalid != null) {
                showError(UiMessages.text("view.multiple.invalidModel"), new IllegalStateException(invalid));
                return false;
            }
        }
        // Compaction is an App Server control operation, not a model prompt.
        // Do not append attachments or context-mode instructions to its payload.
        String builtMessage = compact ? instruction : buildMessage(effectiveInstruction);
        if (multiple) {
            builtMessage = TeamPrompts.leadInstruction(builtMessage, teamSettings,
                    teamSettings.worker(executionSelection.model(), executionSelection.reasoningEffort()),
                    teamSettings.advisor(executionSelection.model(), executionSelection.reasoningEffort()),
                    multipleHandoffContext());
        }
        if (builtMessage.length() > MAX_MESSAGE_CHARS) {
            showError("Message too large", new IllegalArgumentException(
                    "Prompt and attachments exceed " + MAX_MESSAGE_CHARS + " characters."));
            return false;
        }
        IPreferenceStore preferences = CodexPlugin.requireDefault().getPreferenceStore();
        String baseMessage = DesktopAutomationPolicy.augment(projectScope.augment(builtMessage),
                preferences.getBoolean(PreferenceConstants.COMPUTER_USE_ENABLED),
                preferences.getBoolean(PreferenceConstants.BROWSER_AUTOMATION_ENABLED));
        final String message = compact ? instruction :
                preferences.getBoolean(PreferenceConstants.CONTEXT_MODE_ENABLED)
                                ? ContextModeInstructions.augment(baseMessage)
                                : baseMessage;
        // Admit the run before clearing the prompt or changing any visible turn.
        // Capacity rejection and startup validation MUST NOT discard user input.
        Path cwd = projectScope.workspaceRoot();
        String configuration = currentThreadConfigurationSignature(preferences, projectScope);
        String signature = multiple ? configuration + "|multiple-team-v1" : configuration;
        boolean sameConfiguration = signature.equals(threadToolSignature);
        if (compact && (threadId == null || !sameConfiguration)) {
            slashCommandError("/compact requires an existing idle thread with unchanged Working-project settings.");
            return false;
        }
        // Never interpret an ordinary follow-up as permission to start over. A
        // changed scope or tool set needs a new thread; keep the draft intact.
        // Explicit MULTIPLE handoff remains allowed from a matching normal thread.
        if (threadId != null && !sameConfiguration && !(multiple && configuration.equals(threadToolSignature))) {
            MessageDialog.openWarning(getSite().getShell(), UiMessages.text("view.thread.incompatible.title"),
                    UiMessages.text("view.thread.incompatible.message"));
            return false;
        }
        // Delegation tools belong to a dedicated MULTIPLE thread only.
        String previous = multiple ? null : threadId;
        IPreferenceStore settings = CodexPlugin.requireDefault().getPreferenceStore();
        EclipseToolSupport support = eclipseTools;
        Set<String> availableTools = support == null ? Set.of() : support.availableTools();
        List<Map<String, Object>> dynamicTools = workspaceAndEclipseTools(settings, availableTools);
        if (multiple) {
            ArrayList<Map<String, Object>> withTeam = new ArrayList<>(dynamicTools);
            withTeam.addAll(TeamTools.definitions());
            dynamicTools = List.copyOf(withTeam);
        }
        CodexTurnCoordinator.Run run;
        try {
            run = turns.submit(new CodexTurnCoordinator.Submission(
                    previous,
                    displayText == null || displayText.isBlank() ? instruction : displayText,
                    instruction, message, cwd, projectScope,
                    executionSelection.model(), executionSelection.reasoningEffort(),
                    mode, serviceTierOverride, signature, dynamicTools,
                    attachments.stream().map(attachment -> new CodexTurnCoordinator.DraftAttachment(
                            attachment.label(), attachment.content(), attachment.sourcePath())).toList(),
                    settings.getBoolean(PreferenceConstants.SVN_ALLOW_COMMIT)),
                    settings.getInt(PreferenceConstants.MAX_PARALLEL_TURNS), teamSettings);
        } catch (RuntimeException rejected) {
            setStatus(safeMessage(rejected));
            chatRenderer.appendSystem("Send not started", safeMessage(rejected));
            return false;
        }
        try {
            synchronized (runDisplayLock) {
                displayEpoch++;
                selectedRun = run;
                selectedRunSequence = selectedTeamSequence = 0L;
                runSnapshotAwaitingReady = false;
                threadId = previous;
                turnId = null;
                threadToolSignature = signature;
                currentCwd = cwd;
                desiredModelId = executionSelection.model();
                desiredReasoningEffort = executionSelection.reasoningEffort();
                reasoningEffortSelectionInitialized = true;
                rememberLastUsedModel(desiredModelId);
                rememberLastUsedEffort(desiredReasoningEffort);
                activeTurnMode = compact ? selectedMode() : mode;
                turnLatency.begin(previous == null);
                // Keep prior turns' files visible while the next turn runs.
                showChangedFiles(previous);
                // Transcript chronology is append-only: the submitted prompt MUST
                // precede the live Thinking panel and all subsequent Codex output.
                chatRenderer.appendUser(run.submission().displayText());
                startTurnPresentation(compact ? selectedMode() : mode);
                sendButton.setEnabled(false);
                stopButton.setEnabled(true);
                showRunInHistory(run);
                if (!compact) clearAttachments(); // Compaction does not consume the draft's attachments.
            }
        } catch (RuntimeException presentationFailure) {
            // Admission reserved a parallel slot, but no Codex request has been
            // sent yet. A widget/history failure must not leave a phantom run
            // with a ticking Thinking panel and disabled Send button.
            CodexPlugin.logError("Unable to prepare Codex turn presentation", presentationFailure);
            turns.abortBeforeStart(run, presentationFailure);
            return false; // Keep the original prompt; completion restores attachments.
        }
        turns.start(run);
        return true;
    }

    private boolean historyArchived() {
        return historyFilterCombo != null && !historyFilterCombo.isDisposed()
                && historyFilterCombo.getSelectionIndex() == HISTORY_FILTER_ARCHIVED;
    }

    private String selectedHistoryId() {
        if (historyTable == null || historyTable.isDisposed() || historyTable.getSelectionIndex() < 0) {
            return null;
        }
        Object value = historyTable.getItem(historyTable.getSelectionIndex()).getData();
        return value instanceof Entry entry ? entry.id()
                : value instanceof CodexTurnCoordinator.Run run ? run.threadId() : null;
    }

    private String currentOrSelectedHistoryId() {
        return threadId != null && !threadId.isBlank() ? threadId : selectedHistoryId();
    }

    private void renameSelectedHistory() {
        String id = selectedHistoryId();
        if (id == null) {
            slashCommandError("Select a saved thread before renaming it.");
            return;
        }
        TableItem item = historyTable.getItem(historyTable.getSelectionIndex());
        InputDialog dialog = new InputDialog(historyTable.getShell(),
                UiMessages.text("view.history.rename"),
                UiMessages.text("view.history.renamePrompt"), item.getText(0),
                value -> value == null || value.isBlank() || value.codePointCount(0, value.length()) > 160
                        ? "Title must contain 1 to 160 characters" : null);
        if (dialog.open() == Window.OK) executeThreadOperation("rename", id, dialog.getValue());
    }

    private record ForkPointsRequest(CodexUiService service, long generation, long epoch, String threadId) {
    }

    /** Choose a completed turn without guessing an opaque turn ID. */
    private void forkAtSelectedHistory() {
        String target = selectedHistoryId();
        if (target == null || target.isBlank()) {
            slashCommandError("Select a saved thread to fork.");
            return;
        }
        if (turns != null && turns.runningForThread(target) != null) {
            slashCommandError("Wait for this thread to finish before branching its history.");
            return;
        }
        if (historyArchived() || archivedThreadIds.contains(target)) {
            slashCommandError("Restore the archived thread before forking.");
            return;
        }
        if (threadMaintenanceBusy.get()) {
            slashCommandError("Another thread maintenance operation is in progress.");
            return;
        }
        CodexUiService current = service;
        if (current == null) {
            slashCommandError("Codex is not connected.");
            return;
        }
        // Fetching choices is read-only; reserve the maintenance gate only
        // when the chooser actually submits a fork.
        ForkPointsRequest request = new ForkPointsRequest(current,
                current.isConnected() ? current.connectionGeneration() : -1L, displayEpoch, target);
        if (request.equals(pendingForkPoints)) return;
        pendingForkPoints = request;
        setStatus("Loading completed turns for branching...");
        current.forkPoints(target).whenComplete((points, error) -> ui(() -> {
            if (pendingForkPoints != request) return;
            pendingForkPoints = null;
            if (current != service || request.epoch() != displayEpoch || !target.equals(selectedHistoryId())
                    || (request.generation() >= 0L && current.connectionGeneration() != request.generation())) {
                // A new conversation owns the status line; otherwise drop the stale "Loading" text.
                if (request.epoch() == displayEpoch) {
                    setStatus("Fork cancelled: the selection or connection changed.");
                }
                return;
            }
            if (error != null) {
                setStatus("Unable to list fork points: " + safeMessage(unwrap(error)));
                return;
            }
            if (threadMaintenanceBusy.get() || historyArchived() || archivedThreadIds.contains(target)
                    || (turns != null && turns.runningForThread(target) != null)) {
                setStatus("Fork cancelled: the thread is busy or archived.");
                return;
            }
            if (points == null || points.isEmpty()) {
                slashCommandError("No completed turns available for branching.");
                return;
            }
            ElementListSelectionDialog dialog = new ElementListSelectionDialog(
                    historyTable.getShell(), new LabelProvider());
            dialog.setTitle("Fork from a completed turn");
            dialog.setMessage("Select the last completed turn to keep in the new thread.");
            dialog.setElements(points.toArray());
            dialog.setMultipleSelection(false);
            if (dialog.open() == Window.OK
                    && dialog.getFirstResult() instanceof ThreadForkPoints.Point point) {
                executeThreadOperation("fork-at", target, point.turnId());
            }
        }));
    }

    /** All mutations are explicit, one-at-a-time and forbidden for locally running threads. */
    private boolean executeThreadOperation(String operation, String requestedId, String argument) {
        String id = requestedId == null ? null : requestedId.strip();
        if (id == null || id.isBlank()) {
            slashCommandError("Select an existing Codex thread first.");
            return false;
        }
        if (turns != null && turns.runningForThread(id) != null) {
            slashCommandError("This thread is running. Wait for completion before changing its history.");
            return false;
        }
        if (("fork".equals(operation) || "fork-at".equals(operation)
                || "save-settings".equals(operation) || "approvals".equals(operation))
                && (historyArchived() || archivedThreadIds.contains(id)
                        || id.equals(archivedReadOnlyThreadId))) {
            slashCommandError("Restore the archived thread before forking or changing defaults.");
            return false;
        }
        if ("fork-at".equals(operation) && (argument == null || argument.isBlank())) {
            slashCommandError("Usage: /fork-at <last-turn-id>");
            return false;
        }
        if ("approvals".equals(operation)
                && !"prompt".equals(argument) && !"no-escalation".equals(argument)) {
            slashCommandError("Usage: /approvals <prompt|no-escalation>");
            return false;
        }
        if ("rename".equals(operation) && (argument == null || argument.isBlank())) {
            slashCommandError("Usage: /rename <title>");
            return false;
        }
        if (!threadMaintenanceBusy.compareAndSet(false, true)) {
            slashCommandError("Another thread maintenance operation is still in progress.");
            return false;
        }
        final long requestEpoch = displayEpoch;
        final String requestedModel = selectedModel();
        final String requestedEffort = selectedEffort();
        final String requestedTier = serviceTierOverride;
        CompletableFuture<?> operationFuture;
        try {
            operationFuture = switch (operation) {
                case "fork" -> service.forkThread(id);
                case "fork-at" -> service.forkThread(id, argument);
                case "archive" -> service.archiveThread(id);
                case "unarchive" -> service.unarchiveThread(id);
                case "rename" -> service.renameThread(id, argument);
                case "approvals" -> service.updateThreadApprovalMode(
                        id, argument, currentProjectScope());
                case "save-settings" -> {
                    ExecutionSettingsPolicy.Selection setting =
                            ExecutionSettingsPolicy.requested(requestedModel, requestedEffort);
                    yield service.updateThreadDefaults(id, setting.model(),
                            setting.reasoningEffort(), requestedTier);
                }
                default -> throw new IllegalArgumentException("Unsupported thread operation: " + operation);
            };
        } catch (RuntimeException failure) {
            threadMaintenanceBusy.set(false);
            slashCommandError(safeMessage(failure));
            return false;
        }
        setStatus("Codex thread " + operation + " in progress...");
        operationFuture.whenComplete((result, error) -> ui(() -> {
            threadMaintenanceBusy.set(false);
            if (error != null) {
                Throwable failure = unwrap(error);
                CodexPlugin.logError("Codex thread " + operation + " failed", failure);
                if (requestEpoch == displayEpoch) {
                    setStatus("Thread " + operation + " failed: " + safeMessage(failure));
                }
                return;
            }
            if ("archive".equals(operation)) {
                archivedThreadIds.add(id);
                if (id.equals(threadId)) newThread();
            } else if ("unarchive".equals(operation)) {
                archivedThreadIds.remove(id);
                if (childThreads != null) childThreads.forgetArchived(id);
                if (id.equals(archivedReadOnlyThreadId)) archivedReadOnlyThreadId = null;
            } else if ("rename".equals(operation)) {
                renamedThreadTitles.put(id, argument.strip());
            } else if ("fork".equals(operation) || "fork-at".equals(operation)) {
                if (result instanceof ThreadSnapshot snapshot && snapshot.id() != null) {
                    historyFilterCombo.select(HISTORY_FILTER_ALL);
                    if (requestEpoch == displayEpoch) openHistoryThread(snapshot.id());
                }
            } else if ("approvals".equals(operation)) {
                // Store no optimistic local state: the App Server remains
                // authoritative and may reject a managed-config constraint.
                if (requestEpoch == displayEpoch) chatRenderer.appendSystem(
                        "Approval policy", "Future turns: " + argument
                                + "; Working Projects write scope unchanged.");
            } else if ("save-settings".equals(operation)) {
                // Persisted upstream thread settings, not an active turn override.
                rememberThreadSettings(id, requestedModel, requestedEffort);
            }
            refreshThreads();
            if (requestEpoch == displayEpoch) setStatus("Thread " + operation + " completed");
        }, () -> threadMaintenanceBusy.set(false)));
        return true;
    }

    private boolean executeSlashCommand(SlashCommandSupport.ParsedCommand parsed) {
        String name = parsed.command().name();
        String arguments = parsed.arguments();
        boolean accepted = true;
        switch (name) {
        case "help" -> showSlashCommandHelp();
        case "new", "clear" -> {
            newThread();
            setStatus("New thread (other turns continue in the background)");
        }
        case "resume" -> showThreadHistory(true);
        case "history" -> executeHistoryCommand(arguments);
        case "plan" -> {
            selectMode(AgentMode.PLAN);
            if (!arguments.isBlank()) {
                accepted = sendInstruction(parsed.originalText(), arguments);
            }
        }
        case "agent" -> {
            selectMode(AgentMode.AGENT);
            if (!arguments.isBlank()) {
                accepted = sendInstruction(parsed.originalText(), arguments);
            }
        }
        case "multiple" -> {
            selectMode(AgentMode.MULTIPLE);
            if (!arguments.isBlank()) {
                accepted = sendInstruction(parsed.originalText(), arguments);
            }
        }
        case "model" -> executeModelCommand(arguments);
        case "effort" -> executeEffortCommand(arguments);
        case "fast" -> executeFastCommand(arguments);
        case "review" -> {
            String instruction = "Review the current workspace changes. Focus on correctness, regressions, "
                    + "security, tests, and maintainability. Report findings in priority order.";
            if (!arguments.isBlank()) {
                instruction += " Additional instructions: " + arguments;
            }
            accepted = sendInstruction(parsed.originalText(), instruction);
        }
        case "init" -> accepted = sendInstruction(parsed.originalText(),
                "Inspect this repository and create or improve AGENTS.md with concise, accurate instructions "
                        + "for coding agents. Preserve useful existing guidance and avoid generic filler.");
        case "diff" -> focusChangedFiles();
        case "fork", "archive", "unarchive" -> {
            accepted = executeThreadOperation(name,
                    arguments.isBlank() ? currentOrSelectedHistoryId() : arguments, null);
        }
        case "fork-at" -> accepted = executeThreadOperation("fork-at", currentOrSelectedHistoryId(), arguments);
        case "rename" -> accepted = executeThreadOperation("rename", currentOrSelectedHistoryId(), arguments);
        case "save-settings" -> accepted = executeThreadOperation("save-settings", currentOrSelectedHistoryId(), null);
        case "approvals" -> accepted = executeThreadOperation("approvals",
                currentOrSelectedHistoryId(), arguments.strip());
        case "compact" -> {
            if (!arguments.isBlank()) {
                slashCommandError("Usage: /compact");
                accepted = false;
            } else {
                accepted = sendInstruction(parsed.originalText(), parsed.originalText(), true);
            }
        }
        case "status" -> showSlashStatus();
        case "tools" -> executeToolsCommand(arguments);
        case "connect" -> connect();
        case "account" -> showAccountMenu();
        case "logout" -> logout();
        case "steer" -> accepted = steerActiveTurn(parsed.originalText(), arguments);
        case "apply-settings" -> accepted = applySettingsToActiveTurn(parsed.originalText());
        case "stop" -> {
            if (selectedRun == null || !selectedRun.busy()) {
                slashCommandError("No Codex turn is currently running in this thread.");
            } else {
                stopTurn();
                setStatus("Stopping Codex");
            }
        }
        default -> slashCommandError("Unsupported slash command: /" + name);
        }
        return accepted;
    }

    /** omittedTurn: the newest request hidden from the compact transcript, selected first when known. */
    private void openFullHistory(String omittedTurn) {
        String selectedId = selectedRun == null ? threadId : selectedRun.threadId();
        if (selectedId == null || selectedId.isBlank()) {
            setStatus(UiMessages.text("historyDetails.noThread"));
            return;
        }
        new ThreadHistoryDialog(getSite().getShell(), service, fileChanges, selectedId,
                fileChanges.cwd(selectedId, currentCwd), omittedTurn, false, false).open();
    }

    private void answerTextQuestion(RequestUserInputSupport.Request question) {
        if (pendingUserInputRequest != null && !pendingUserInputRequest.isDone()) {
            requestUserInputPanel.setFocus();
            return; // A real server request always takes precedence.
        }
        long epoch = displayEpoch;
        String sourceThread = threadId;
        CodexTurnCoordinator.Run sourceRun = selectedRun;
        RequestUserInputDialog dialog = new RequestUserInputDialog(getSite().getShell(), question, response -> {
            String answer = RequestUserInputSupport.displayAnswers(question, response);
            if (answer.isBlank()) return;
            if (viewDisposed || epoch != displayEpoch || !java.util.Objects.equals(sourceThread, threadId)
                    || sourceRun != selectedRun) {
                if (!viewDisposed) setStatus(UiMessages.text("view.question.changed"));
                return;
            }
            // A plain-text question is not a native request_user_input. Include
            // its question when steering so two identical option labels remain unambiguous.
            String contextualAnswer = TextQuestionSupport.contextualAnswer(question, answer);
            String draft = prompt.getText();
            if (!draft.isBlank() || sourceRun == null || turns == null
                    || sourceRun.state() != CodexTurnCoordinator.State.RUNNING
                    || sourceRun.turnId() == null || sourceRun.needsUserInput()
                    || steeringPending == sourceRun) {
                prompt.setText(draft.isBlank() ? contextualAnswer : draft + "\n\n" + contextualAnswer);
                setStatus(UiMessages.text("view.question.draft"));
                if (pendingUserInputRequest == null) prompt.setFocus();
                return;
            }
            // Do not temporarily put an in-flight reply into the prompt. That
            // used to make the second consecutive reply look like an unsent draft.
            // Both are independently journaled and serialized to the same run.
            sourceRun.recordLocalSteer(contextualAnswer);
            flushPendingTranscriptUpdatesNow();
            chatRenderer.appendUser(contextualAnswer);
            setStatus(UiMessages.text("view.question.queued"));
            textQuestionReplyQueue.enqueue(sourceRun, () -> {
                if (!sourceRun.busy() || sourceRun.state() != CodexTurnCoordinator.State.RUNNING
                        || sourceRun.turnId() == null || sourceRun.needsUserInput()
                        || steeringPending == sourceRun) {
                    return CompletableFuture.failedFuture(new IllegalStateException(
                            "Original turn is no longer accepting answers"));
                }
                return turns.steer(sourceRun, contextualAnswer);
            }).whenComplete((ignored, error) -> {
                String failure = error == null ? null : "Question reply was not sent: " + safeMessage(error);
                if (failure != null) sourceRun.recordLocalSteerRejection(failure);
                ui(() -> {
                    if (viewDisposed || displayEpoch != epoch || selectedRun != sourceRun) return;
                    if (failure != null) {
                        // Preserve every failed reply for explicit manual retry.
                        String currentDraft = prompt.getText();
                        prompt.setText(currentDraft.isBlank() ? contextualAnswer
                                : currentDraft + "\n\n" + contextualAnswer);
                        setStatus(failure);
                    } else {
                        setStatus(UiMessages.text("view.question.sent"));
                    }
                });
            });
        });
        dialog.open();
    }

    private boolean steerActiveTurn(String originalCommand, String instruction) {
        CodexTurnCoordinator.Run run = selectedRun;
        if (run == null || !run.busy()) {
            slashCommandError("/steer requires a running Codex turn; use a normal prompt otherwise.");
            return false;
        }
        if (instruction == null || instruction.isBlank()) {
            slashCommandError("Usage: /steer <instruction>");
            return false;
        }
        if ("compact".equals(run.submission().mode())) {
            slashCommandError("Cannot steer during context compaction; send after it completes.");
            return false;
        }
        if (run.state() != CodexTurnCoordinator.State.RUNNING || run.turnId() == null) {
            slashCommandError("Codex is not ready for steering until the current turn has started.");
            return false;
        }
        if (steeringPending == run) {
            setStatus("An instruction is already being submitted to this turn");
            return false;
        }
        // Retain the draft until the App Server acknowledges it. Prevent
        // accidental duplicate steering from repeated clicks / Enter presses.
        long requestEpoch = displayEpoch;
        steeringPending = run;
        // Record the user's message before dispatch, not after the RPC reply:
        // reply and model output may race, and background navigation must keep
        // the user-message -> answer chronology intact.
        run.recordLocalSteer(originalCommand);
        flushPendingTranscriptUpdatesNow();
        chatRenderer.appendUser(originalCommand);
        // Keep failed steering visible in Run history even when no SWT View
        // survives the asynchronous completion callback.
        turns.steer(run, instruction).whenComplete((response, error) -> {
            String failure = error == null ? null : "Could not steer active turn: " + safeMessage(error);
            if (failure != null) run.recordLocalSteerRejection(failure);
            ui(() -> {
                if (steeringPending == run) steeringPending = null;
                if (viewDisposed || displayEpoch != requestEpoch || selectedRun != run) return;
                if (failure != null) {
                    slashCommandError(failure);
                    return;
                }
                setStatus("Instruction added to running Codex turn");
                if (prompt != null && !prompt.isDisposed()
                        && originalCommand.equals(prompt.getText().trim())) {
                    prompt.setText("");
                }
            });
        });
        return false;
    }

    private boolean applySettingsToActiveTurn(String command) {
        CodexTurnCoordinator.Run run = selectedRun;
        if (run == null || !run.busy() || run.state() != CodexTurnCoordinator.State.RUNNING
                || run.turnId() == null) {
            slashCommandError("/apply-settings requires a running Codex turn.");
            return false;
        }
        if (settingsUpdatePending == run) {
            setStatus("A settings update is already in progress for this turn");
            return false;
        }
        String model = selectedModel();
        String effort = selectedEffort();
        String tier = serviceTierOverride;
        String description = "Model: " + (model == null ? "unchanged" : model)
                + ", effort: " + (effort == null ? "unchanged (model default)" : effort)
                + ", tier: " + ("priority".equals(tier) ? "priority" : "default")
                + ". Applies to future steps only; existing inference is unchanged.";
        settingsUpdatePending = run;
        long requestEpoch = displayEpoch;
        turns.updateRunningTurnSettings(run, model, effort, tier).whenComplete((result, error) -> {
            String failure = error == null ? null : "Could not apply live settings: " + safeMessage(error)
                    + ". This Codex version may not support the experimental turn/settings/update API.";
            // Journal the result on the worker callback, not on an SWT callback:
            // SWT may have been disposed or the user may have switched threads.
            if (failure == null) run.recordLocalSettingsUpdate(description);
            else run.recordLocalSettingsRejection(failure);
            ui(() -> {
                if (settingsUpdatePending == run) settingsUpdatePending = null;
                if (failure != null) {
                    if (!viewDisposed && selectedRun == run && displayEpoch == requestEpoch)
                        slashCommandError(failure);
                    return;
                }
                if (viewDisposed) return;
                // A different display epoch has already replayed the journal;
                // appending directly now would duplicate the status message.
                if (selectedRun == run && displayEpoch == requestEpoch) {
                    chatRenderer.appendSystem("Turn settings updated", description);
                    setStatus("Live turn settings accepted by Codex (future steps only)");
                }
                if (displayEpoch == requestEpoch && prompt != null && !prompt.isDisposed()
                        && command.equals(prompt.getText().trim())) {
                    prompt.setText("");
                }
            });
        });
        return false; // Clear the command only after App Server acknowledgement.
    }

    private void showSlashCommandHelp() {
        StringBuilder help = new StringBuilder();
        for (SlashCommandSupport.Command command : SlashCommandSupport.commands()) {
            if (!help.isEmpty()) {
                help.append('\n');
            }
            help.append(command.usage()).append(" — ").append(command.description());
        }
        chatRenderer.appendSystem("Slash commands", help.toString());
        setStatus("Slash command help");
    }

    private void executeHistoryCommand(String arguments) {
        String option = arguments == null ? "" : arguments.trim().toLowerCase(java.util.Locale.ROOT);
        if (option.isEmpty()) {
            boolean currentlyVisible = mainSash != null && mainSash.getMaximizedControl() == null;
            showThreadHistory(!currentlyVisible);
        } else if ("show".equals(option) || "on".equals(option)) {
            showThreadHistory(true);
        } else if ("hide".equals(option) || "off".equals(option)) {
            showThreadHistory(false);
        } else {
            slashCommandError("Usage: /history [show|hide]");
        }
    }

    private void showThreadHistory(boolean show) {
        if (historyToggleButton == null || historyToggleButton.isDisposed()) {
            return;
        }
        historyToggleButton.setSelection(show);
        toggleHistory();
        if (show) {
            refreshThreads();
            historyTable.setFocus();
        }
        setStatus(show ? "Thread history shown" : "Thread history hidden");
    }

    private void selectMode(AgentMode mode) {
        if (modeCombo == null || modeCombo.isDisposed()) {
            return;
        }
        modeCombo.select(mode.index());
        updateMultipleLocks();
        setStatus(mode.label() + " mode");
    }

    private static String[] modeItems() {
        AgentMode[] modes = AgentMode.values();
        String[] items = new String[modes.length];
        for (int index = 0; index < modes.length; index++) {
            items[index] = UiMessages.text(modes[index].messageKey());
        }
        return items;
    }

    private void executeModelCommand(String arguments) {
        if (arguments == null || arguments.isBlank()) {
            modelCombo.setFocus();
            setStatus("Select a model");
            return;
        }
        if (lockedByMultiple(MultipleAgentSettings::modelsFixed)) {
            setStatus(UiMessages.text("view.multiple.locked"));
            return;
        }
        String requested = arguments.trim();
        for (int i = 0; i < models.size(); i++) {
            ModelInfo model = models.get(i);
            String label = modelCombo.getItem(i);
            if (requested.equalsIgnoreCase(model.id()) || requested.equalsIgnoreCase(label)) {
                modelCombo.select(i);
                handleModelSelectionChanged();
                setStatus("Model: " + model.id());
                return;
            }
        }
        slashCommandError("Unknown model: " + requested);
    }

    private void executeEffortCommand(String arguments) {
        if (arguments == null || arguments.isBlank()) {
            effortCombo.setFocus();
            setStatus("Select reasoning effort");
            return;
        }
        if (lockedByMultiple(MultipleAgentSettings::effortsFixed)) {
            setStatus(UiMessages.text("view.multiple.locked"));
            return;
        }
        String requested = arguments.trim();
        for (int i = 0; i < effortCombo.getItemCount(); i++) {
            if (requested.equalsIgnoreCase(effortCombo.getItem(i))) {
                effortCombo.select(i);
                desiredReasoningEffort = selectedEffort();
                rememberLastUsedEffort(desiredReasoningEffort);
                setStatus("Reasoning effort: " + effortCombo.getItem(i));
                return;
            }
        }
        slashCommandError("Unsupported reasoning effort for the selected model: " + requested);
    }

    private void executeFastCommand(String arguments) {
        String option = arguments == null ? "" : arguments.trim().toLowerCase(java.util.Locale.ROOT);
        if (option.isEmpty() || "status".equals(option)) {
            chatRenderer.appendSystem("Fast mode", "Service tier: " + serviceTierLabel()
                    + "\nFast maps to Codex App Server serviceTier=priority. "
                    + "A server that does not support the requested Fast tier reports an error; "
                    + "Fast is never silently disabled.");
            setStatus("Fast mode: " + serviceTierLabel());
            return;
        }
        if (lockedByMultiple(MultipleAgentSettings::fastFixed)) {
            setStatus(UiMessages.text("view.multiple.locked"));
            return;
        }
        if ("on".equals(option) || "fast".equals(option)) {
            setFastModeEnabled(true, true, true);
            return;
        }
        if ("off".equals(option) || "standard".equals(option)) {
            setFastModeEnabled(false, true, true);
            return;
        }
        slashCommandError("Usage: /fast [on|off|status]");
    }

    private String serviceTierLabel() {
        return "priority".equals(serviceTierOverride)
                ? "Fast (priority)"
                : "Off (Codex default)";
    }

    private void setFastModeEnabled(boolean enabled, boolean persist, boolean showStatus) {
        serviceTierOverride = enabled ? "priority" : null;
        if (fastModeButton != null && !fastModeButton.isDisposed()) {
            fastModeButton.setSelection(enabled);
        }
        if (persist) {
            CodexPlugin.requireDefault().getPreferenceStore()
                    .setValue(PreferenceConstants.FAST_MODE_ENABLED, enabled);
        }
        if (showStatus) {
            setStatus("Fast mode: " + serviceTierLabel());
        }
    }

    private void focusChangedFiles() {
        if (changedFilesTable == null || changedFilesTable.isDisposed() || changedFilesTable.getItemCount() == 0) {
            slashCommandError("The last completed turn did not report changed files.");
            return;
        }
        setChangedFilesVisible(true);
        if (changedFilesTable.getSelectionIndex() < 0) {
            changedFilesTable.select(0);
        }
        changedFilesTable.setFocus();
        changedFilesTable.showSelection();
        setStatus("Changed files: double-click to compare");
    }

    private void showSlashStatus() {
        AccountReadResult currentAccount = account == null ? AccountReadResult.empty() : account;
        String accountText = currentAccount.account() == null
                ? "not signed in"
                : currentAccount.account().email() == null
                        ? String.valueOf(currentAccount.account().type())
                        : currentAccount.account().email();
        StringBuilder text = new StringBuilder()
                .append("Connection: ").append(service != null && service.isConnected() ? "connected" : "disconnected")
                .append("\nAccount: ").append(accountText)
                .append("\nModel: ").append(selectedModel() == null ? "default" : selectedModel())
                .append("\nReasoning effort: ").append(selectedEffort() == null ? "default" : selectedEffort())
                .append("\nService tier: ").append(serviceTierLabel())
                .append("\nMode: ").append(selectedAgentMode().label())
                .append("\nThread: ").append(threadId == null ? "new" : threadId)
                .append("\nWorking directory: ").append(currentCwd == null ? "unknown" : currentCwd)
                .append("\nEclipse tools: ").append(threadTools.isEmpty() ? "not registered" : String.join(", ", threadTools))
                .append("\n").append(rateLimitStatusText());
        if (lastTurnTiming != null && !lastTurnTiming.isBlank()) {
            text.append("\n").append(lastTurnTiming);
        }
        chatRenderer.appendSystem("Status", text.toString());
        setStatus("Status displayed");
    }

    private void executeToolsCommand(String arguments) {
        String option = arguments == null ? "" : arguments.trim().toLowerCase(java.util.Locale.ROOT);
        if (option.isEmpty() || "status".equals(option)) {
            showEclipseToolStatus();
            return;
        }
        if ("test".equals(option)) {
            testEclipseTools();
            return;
        }
        slashCommandError("Usage: /tools [test]");
    }

    private void showEclipseToolStatus() {
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        EclipseToolSupport support = eclipseTools;
        Set<String> available = support == null ? Set.of() : support.availableTools();
        List<String> configured = EclipseToolRegistry.configuredTools(store);
        List<String> missing = EclipseToolRegistry.unavailableConfiguredTools(store, available);
        boolean current = threadId != null
                && currentThreadConfigurationSignature(store, currentProjectScope()).equals(threadToolSignature);
        StringBuilder text = new StringBuilder()
                .append("Provider: ").append(support == null ? "not initialized" : support.availabilityMessage())
                .append("\nConfigured: ").append(configured.isEmpty() ? "disabled"
                        : String.join(", ", configured.stream().map(EclipseToolRegistry::displayName).toList()))
                .append("\nAvailable: ").append(available.isEmpty() ? "none"
                        : String.join(", ", available.stream().map(EclipseToolRegistry::displayName).sorted().toList()))
                .append("\nCurrent thread: ").append(threadId == null ? "none"
                        : current ? "matching configuration" : "different configuration; restore settings or use New Thread");
        if (!missing.isEmpty()) {
            text.append("\nUnavailable configured tools: ")
                    .append(String.join(", ", missing.stream().map(EclipseToolRegistry::displayName).toList()));
        }
        text.append("\nUse /tools test to call the read-only Problems tool directly without involving the model.");
        chatRenderer.appendSystem("Eclipse tools", text.toString());
        setStatus("Eclipse tool status displayed");
    }

    private void testEclipseTools() {
        EclipseToolSupport support = eclipseTools;
        if (support == null || !support.availableTools().contains(EclipseToolRegistry.GET_PROBLEMS)) {
            slashCommandError(support == null ? "Eclipse tool provider is not initialized" : support.availabilityMessage());
            return;
        }
        ProjectScope scope = currentProjectScope();
        if (scope.projects().isEmpty()) {
            slashCommandError("Select at least one Working project before testing Eclipse Problems.");
            return;
        }
        Path projectPath = scope.projects().get(0).path();
        setStatus("Testing Eclipse Problems tool");
        support.execute(EclipseToolRegistry.NAMESPACE, EclipseToolRegistry.GET_PROBLEMS,
                Map.of("path", projectPath.toString(), "severity", "info", "limit", 1),
                scope.workspaceRoot()).whenComplete((response, error) -> ui(() -> {
                    if (error != null) {
                        showError("Eclipse tool self-test failed", error);
                        return;
                    }
                    chatRenderer.appendSystem("Eclipse tool self-test", dynamicToolResponseText(response));
                    setStatus("Eclipse tool self-test completed");
                }));
    }

    private static Map<String, Object> dynamicToolFailure(String message) {
        return Map.of(
                "contentItems", List.of(Map.of(
                        "type", "inputText",
                        "text", message == null ? "Eclipse tool request failed" : message)),
                "success", false);
    }

    private static String dynamicToolResponseText(Object response) {
        if (!(response instanceof Map<?, ?> map)) {
            return compactActivityValue(response);
        }
        Object itemsValue = map.get("contentItems");
        if (!(itemsValue instanceof List<?> items) || items.isEmpty()) {
            return compactActivityValue(response);
        }
        ActivityTextBuilder text = new ActivityTextBuilder();
        int appended = 0;
        for (Object itemValue : items) {
            if (appended >= ACTIVITY_COLLECTION_ENTRIES) {
                text.line("… additional content omitted");
                break;
            }
            if (itemValue instanceof Map<?, ?> item && item.get("text") != null) {
                text.line(compactActivityValue(item.get("text")));
                appended++;
            }
        }
        return text.isEmpty() ? compactActivityValue(response) : text.value();
    }

    private void slashCommandError(String message) {
        chatRenderer.appendSystem("Slash command", message);
        setStatus(message);
    }

    private CompletableFuture<ThreadReady> ensureThread(
            Path cwd, ExecutionSettingsPolicy.Selection executionSelection, ProjectScope projectScope) {
        if (executionSelection == null) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Execution selection must not be null"));
        }
        String model = executionSelection.model();
        String effort = executionSelection.reasoningEffort();
        IPreferenceStore store = CodexPlugin.requireDefault().getPreferenceStore();
        EclipseToolSupport support = eclipseTools;
        Set<String> available = support == null ? Set.of() : support.availableTools();
        List<String> configured = EclipseToolRegistry.configuredTools(store);
        List<String> registered = configured.stream().filter(available::contains).toList();
        List<String> unavailable = EclipseToolRegistry.unavailableConfiguredTools(store, available);
        List<Map<String, Object>> dynamicTools = workspaceAndEclipseTools(store, available);
        String desiredSignature = currentThreadConfigurationSignature(store, projectScope);

        String existingThread = threadId;
        boolean sameConfiguration = existingThread != null && desiredSignature.equals(threadToolSignature);
        boolean sameConnection = service.isConnected()
                && threadConnectionGeneration == service.connectionGeneration();
        if (sameConfiguration && sameConnection) {
            return CompletableFuture.completedFuture(new ThreadReady(existingThread, model, effort));
        }

        if (sameConfiguration) {
            ThreadSettingsStore.Settings remembered = threadSettingsStore == null
                    ? null
                    : threadSettingsStore.get(existingThread).orElse(null);
            return service.resumeThreadSession(existingThread, model, projectScope).thenApply(session -> {
                ThreadSession restored = mergeRememberedSettings(session, remembered);
                adoptThread(restored.thread(), cwd);
                threadToolSignature = desiredSignature;
                ExecutionSettingsPolicy.Selection retained = ExecutionSettingsPolicy.afterThreadHandshake(
                        executionSelection, restored.model(), restored.reasoningEffort());
                rememberThreadSettings(threadId, retained.model(), retained.reasoningEffort());
                activityEvent("Thread", "Resumed the existing thread after reconnecting to the App Server. "
                        + "The current UI model and reasoning effort remain authoritative for this turn.");
                return new ThreadReady(threadId, retained.model(), retained.reasoningEffort());
            });
        }

        if (!configured.isEmpty() && registered.isEmpty()) {
            String detail = support == null ? "Eclipse tool support is not initialized" : support.availabilityMessage();
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Eclipse IDE tools are enabled, but none of the configured tools can be registered. " + detail));
        }

        if (existingThread != null) {
            threadId = null;
            turnId = null;
            activityEvent("Thread",
                    "The working project scope or Eclipse tool configuration changed. "
                            + "Starting a new thread so the new execution boundary can be applied; "
                            + "earlier visible messages are not included in the new model context.");
        }

        if (!unavailable.isEmpty()) {
            activityEvent("Eclipse tools",
                    "Unavailable in this Eclipse installation: "
                            + String.join(", ", unavailable.stream().map(EclipseToolRegistry::displayName).toList())
                            + ". Available tools will still be registered.");
        }

        return service.startThreadSession(cwd, model, dynamicTools, projectScope, serviceTierOverride).thenApply(session -> {
            adoptThread(session.thread(), cwd);
            threadToolSignature = desiredSignature;
            threadTools = List.copyOf(registered);
            ExecutionSettingsPolicy.Selection retained = ExecutionSettingsPolicy.afterThreadHandshake(
                    executionSelection, session.model(), session.reasoningEffort());
            rememberThreadSettings(threadId, retained.model(), retained.reasoningEffort());
            if (!registered.isEmpty()) {
                activityEvent("Eclipse tools",
                        "Registered for this thread: "
                                + String.join(", ", registered.stream().map(EclipseToolRegistry::displayName).toList()));
            }
            return new ThreadReady(threadId, retained.model(), retained.reasoningEffort());
        });
    }

    private void adoptThread(ThreadSnapshot snapshot, Path fallbackCwd) {
        if (snapshot == null || snapshot.id() == null || snapshot.id().isBlank()) {
            throw new IllegalStateException("thread response did not contain thread.id");
        }
        threadId = snapshot.id();
        currentCwd = pathOrNull(snapshot.cwd());
        if (currentCwd == null) {
            currentCwd = fallbackCwd;
        }
        fileChanges.setThreadCwd(threadId, currentCwd);
        threadConnectionGeneration = service.connectionGeneration();
    }

    private void stopTurn() {
        CodexTurnCoordinator.Run run = selectedRun;
        if (run == null || !run.busy()) {
            return;
        }
        // Stop is effective even during thread/start and turn/start handshakes.
        // The coordinator records intent and interrupts as soon as the turn ID appears.
        turns.stop(run);
        setStatus("Stopping Codex");
        stopButton.setEnabled(false);
    }

    private void showAccountMenu() {
        Menu menu = new Menu(accountButton);
        MenuItem chatGpt = new MenuItem(menu, SWT.PUSH);
        chatGpt.setText(UiMessages.text("view.account.chatgpt"));
        chatGpt.addListener(SWT.Selection, event -> loginChatGpt());
        MenuItem apiKey = new MenuItem(menu, SWT.PUSH);
        apiKey.setText(UiMessages.text("view.account.apiKey"));
        apiKey.addListener(SWT.Selection, event -> loginApiKey());
        new MenuItem(menu, SWT.SEPARATOR);
        MenuItem logout = new MenuItem(menu, SWT.PUSH);
        logout.setText(UiMessages.text("view.account.signOut"));
        AccountReadResult currentAccount = account == null ? AccountReadResult.empty() : account;
        logout.setEnabled(currentAccount.account() != null && currentAccount.account().type() != null);
        logout.addListener(SWT.Selection, event -> logout());
        org.eclipse.swt.graphics.Point location = accountButton.toDisplay(0, accountButton.getSize().y);
        menu.setLocation(location);
        menu.setVisible(true);
    }

    private void loginChatGpt() {
        setStatus("Starting ChatGPT login");
        service.loginChatGpt().whenComplete((result, error) -> ui(() -> {
            if (error != null) {
                showError("ChatGPT login failed to start", error);
                return;
            }
            if (!openChatGptLogin(result)) {
                return;
            }
            setStatus("Waiting for ChatGPT login");
        }));
    }


    private boolean openChatGptLogin(jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.LoginStartResult result) {
        String authUrl = result == null ? null : result.authUrl();
        if (authUrl != null && !authUrl.isBlank()) {
            if (!Program.launch(authUrl)) {
                MessageDialog.openWarning(getSite().getShell(), "Open browser",
                        "Open this URL in a browser:\n\n" + authUrl);
            }
            return true;
        }

        String verificationUrl = result == null ? null : result.verificationUrl();
        String userCode = result == null ? null : result.userCode();
        if (verificationUrl != null && !verificationUrl.isBlank()
                && userCode != null && !userCode.isBlank()) {
            boolean launched = Program.launch(verificationUrl);
            String message = "Enter this device code in the ChatGPT sign-in page:\n\n"
                    + userCode + "\n\nURL:\n" + verificationUrl;
            if (launched) {
                MessageDialog.openInformation(getSite().getShell(), "ChatGPT device login", message);
            } else {
                MessageDialog.openWarning(getSite().getShell(), "Open browser", message);
            }
            return true;
        }

        showError("ChatGPT login failed to start",
                new IllegalStateException(
                        "Codex did not return a browser login URL or a device-code login URL"));
        return false;
    }

    private void loginApiKey() {
        ApiKeyLoginDialog dialog = new ApiKeyLoginDialog(getSite().getShell());
        if (!ApiKeyLoginDialog.accepted(dialog.open())) {
            return;
        }
        String key = dialog.apiKey();
        service.loginApiKey(key).whenComplete((result, error) -> ui(() -> {
            if (error != null) {
                showError("API key login failed", error);
            } else {
                refreshAccount();
                refreshRateLimits();
                setStatus("Connected");
            }
        }));
    }

    private void logout() {
        service.logout().whenComplete((ignored, error) -> ui(() -> {
            if (error != null) {
                showError("Logout failed", error);
            } else {
                accountRevision++;
                account = AccountReadResult.empty();
                clearRateLimits(UiMessages.text("view.rateLimit.signIn"));
                updateAccountButton();
            }
        }));
    }

    private void attachEditorSelection() {
        ProjectScope projectScope = currentProjectScope();
        Path activeProject = contextResolver.activeProjectPath();
        if (activeProject == null || !projectScope.allowsRead(activeProject)) {
            MessageDialog.openWarning(getSite().getShell(), "Editor read not permitted",
                    "The active editor is outside the permitted read scope. Review the external-file read setting in Preferences.");
            return;
        }
        Attachment attachment = contextResolver.editorSelection();
        if (attachment == null) {
            MessageDialog.openInformation(getSite().getShell(), "No editor selection",
                    "Select text in an Eclipse editor first.");
        } else {
            addAttachment(attachment);
        }
    }

    private void attachProblems() {
        List<Attachment> selected = contextResolver.selectedProblems(currentProjectScope());
        if (selected.isEmpty()) {
            MessageDialog.openInformation(getSite().getShell(), "No Problems selection",
                    "Select one or more Problems entries, or a parent node such as Errors or Warnings, first.");
            return;
        }
        selected.forEach(this::addAttachment);
    }

    private void attachConsole() {
        Attachment attachment = contextResolver.consoleSelection();
        if (attachment == null) {
            MessageDialog.openInformation(getSite().getShell(), "No Console selection",
                    "Select text in the Console view first.");
        } else {
            addAttachment(attachment);
        }
    }

    private void addAttachment(Attachment attachment) {
        tryAddAttachment(attachment, (title, reason) ->
                MessageDialog.openWarning(getSite().getShell(), title, reason));
    }

    private void addDroppedAttachments(List<Attachment> dropped) {
        if (dropped.isEmpty()) return;
        Map<String, String> warnings = new LinkedHashMap<>();
        int added = 0;
        for (Attachment attachment : dropped) {
            if (tryAddAttachment(attachment, warnings::putIfAbsent)) added++;
        }
        int skipped = dropped.size() - added;
        String status = "Attached " + added + " file(s)" + (skipped > 0 ? "; skipped " + skipped : "");
        setStatus(status);
        if (!warnings.isEmpty()) {
            MessageDialog.openWarning(getSite().getShell(), "Some attachments were skipped",
                    status + "\n" + String.join("\n", warnings.values()));
        }
    }

    private boolean tryAddAttachment(Attachment attachment, BiConsumer<String, String> warn) {
        if (attachment == null || attachments.stream().anyMatch(existing ->
                existing.label().equals(attachment.label()) && existing.content().equals(attachment.content()))) {
            return false;
        }
        if (attachment.sourcePath() != null && !currentProjectScope().allowsRead(attachment.sourcePath())) {
            warn.accept("Attachment read not permitted",
                    attachment.label() + " is outside the permitted read scope and was not attached.");
            return false;
        }
        if (attachments.size() >= MAX_ATTACHMENTS) {
            warn.accept("Too many attachments",
                    "At most " + MAX_ATTACHMENTS + " context attachments can be added.");
            return false;
        }
        int totalChars = attachment.content().length();
        for (Attachment existing : attachments) {
            totalChars += existing.content().length();
            if (totalChars > MAX_ATTACHMENT_TOTAL_CHARS) {
                warn.accept("Attachments too large",
                        "Combined attachment content exceeds " + MAX_ATTACHMENT_TOTAL_CHARS + " characters.");
                return false;
            }
        }
        String label = attachment.label();
        // Only disambiguate colliding labels in the UI, not in the submitted content.
        for (int i = 0; i < attachments.size(); i++) {
            Attachment existing = attachments.get(i);
            if (existing.label().equals(attachment.label()) && existing.sourcePath() != null
                    && attachment.sourcePath() != null && !existing.sourcePath().equals(attachment.sourcePath())) {
                attachmentsTable.getItem(i).setText(existing.sourcePath().toString());
                label = attachment.sourcePath().toString();
            }
        }
        attachments.add(attachment);
        TableItem item = new TableItem(attachmentsTable, SWT.NONE);
        item.setText(label);
        item.setData(attachment);
        resizeAuxiliaryTable(attachmentsTable);
        return true;
    }

    private void removeAttachments() {
        int[] indices = attachmentsTable.getSelectionIndices();
        for (int i = indices.length - 1; i >= 0; i--) {
            attachments.remove(indices[i]);
        }
        if (indices.length > 0) {
            attachmentsTable.remove(indices);
            resizeAuxiliaryTable(attachmentsTable);
        }
    }

    private void openSelectedAttachment() {
        if (attachmentsTable == null || attachmentsTable.isDisposed()) {
            return;
        }
        int index = attachmentsTable.getSelectionIndex();
        if (index < 0) {
            return;
        }
        Object value = attachmentsTable.getItem(index).getData();
        if (!(value instanceof Attachment attachment) || attachment.sourcePath() == null) {
            setStatus("Selected context item is not a file");
            return;
        }
        Path sourcePath = attachment.sourcePath();
        if (!currentProjectScope().allowsRead(sourcePath)) {
            MessageDialog.openWarning(getSite().getShell(), "Context file read not permitted",
                    "The attached file is outside the permitted read scope:\n" + sourcePath);
            return;
        }
        if (!Files.isRegularFile(sourcePath)) {
            MessageDialog.openWarning(getSite().getShell(), "Context file not found",
                    "The attached file no longer exists or is not a regular file:\n" + sourcePath);
            return;
        }
        try {
            openFileInEditor(sourcePath, -1, -1);
            setStatus("Opened " + sourcePath.getFileName());
        } catch (CoreException | RuntimeException error) {
            showError("Unable to open context file", error);
        }
    }

    private void openTranscriptFile(FileLink link) {
        if (link == null) {
            return;
        }
        ProjectScope scope = currentProjectScope();
        long epoch = displayEpoch;
        CompletableFuture.supplyAsync(() -> resolveTranscriptFile(link, scope))
                .whenComplete((resolved, error) -> ui(() -> {
                    if (epoch != displayEpoch || !scope.signature().equals(currentProjectScope().signature())) {
                        return;
                    }
                    if (error != null) {
                        showError(UiMessages.text("view.fileLink.openFailed"), error);
                    } else {
                        openResolvedTranscriptFile(link, resolved);
                    }
                }));
    }

    private void openResolvedTranscriptFile(FileLink link, ResolvedTranscriptFile resolved) {
        if (resolved == null) {
            MessageDialog.openWarning(getSite().getShell(),
                    UiMessages.text("view.fileLink.notFound.title"),
                    UiMessages.text("view.fileLink.notFound.message", link.target()));
            return;
        }
        if (!currentProjectScope().allowsRead(resolved.path())) {
            MessageDialog.openWarning(getSite().getShell(),
                    UiMessages.text("view.fileLink.outsideScope.title"),
                    UiMessages.text("view.fileLink.outsideScope.message", resolved.path()));
            return;
        }
        try {
            openFileInEditor(resolved.path(), resolved.line(), resolved.column());
            String location = resolved.line() > 0
                    ? resolved.path().getFileName() + ":" + resolved.line()
                    : resolved.path().getFileName().toString();
            setStatus(UiMessages.text("view.fileLink.opened", location));
        } catch (CoreException | RuntimeException error) {
            showError(UiMessages.text("view.fileLink.openFailed"), error);
        }
    }

    private static ResolvedTranscriptFile resolveTranscriptFile(FileLink link, ProjectScope scope) {
        LinkedHashSet<String> references = new LinkedHashSet<>();
        if (link.target() != null && !link.target().isBlank()) {
            references.add(link.target());
        }
        if (link.label() != null && !link.label().isBlank()) {
            references.add(link.label());
        }
        ResolvedTranscriptFile outsideScope = null;
        for (String reference : references) {
            TranscriptLocation location = parseTranscriptLocation(reference);
            if (location == null) {
                continue;
            }
            for (Path candidate : transcriptFileCandidates(location.path(), scope)) {
                if (!Files.isRegularFile(candidate)) {
                    continue;
                }
                ResolvedTranscriptFile resolved = new ResolvedTranscriptFile(
                        candidate.toAbsolutePath().normalize(), location.line(), location.column());
                if (scope.allowsRead(resolved.path())) {
                    return resolved;
                }
                if (outsideScope == null) {
                    outsideScope = resolved;
                }
            }
        }
        return outsideScope;
    }

    private static TranscriptLocation parseTranscriptLocation(String reference) {
        if (reference == null) {
            return null;
        }
        String value = reference.strip();
        if (value.length() >= 2 && value.startsWith("<") && value.endsWith(">")) {
            value = value.substring(1, value.length() - 1).strip();
        }
        if (value.length() >= 2
                && ((value.startsWith("\"") && value.endsWith("\""))
                        || (value.startsWith("'") && value.endsWith("'")))) {
            value = value.substring(1, value.length() - 1).strip();
        }
        int line = -1;
        int column = -1;
        Matcher fragment = FILE_LINE_FRAGMENT.matcher(value);
        if (fragment.matches()) {
            value = fragment.group(1);
            line = positiveInt(fragment.group(2));
            column = positiveInt(fragment.group(3));
        } else {
            Matcher suffix = FILE_LINE_SUFFIX.matcher(value);
            if (suffix.matches()) {
                value = suffix.group(1);
                line = positiveInt(suffix.group(2));
                column = positiveInt(suffix.group(3));
            }
        }
        if (value.isBlank()) {
            return null;
        }
        if (value.regionMatches(true, 0, "file:", 0, 5)) {
            try {
                value = Path.of(URI.create(value)).toString();
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        return new TranscriptLocation(value, line, column);
    }

    private static int positiveInt(String value) {
        if (value == null || value.isBlank()) {
            return -1;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static List<Path> transcriptFileCandidates(String reference, ProjectScope scope) {
        LinkedHashSet<Path> candidates = new LinkedHashSet<>();
        String portable = reference.replace('\\', '/');
        try {
            Path direct = Path.of(portable);
            if (direct.isAbsolute()) {
                candidates.add(direct.toAbsolutePath().normalize());
            } else {
                if (scope.workspaceRoot() != null) {
                    candidates.add(scope.workspaceRoot().resolve(direct).normalize());
                }
                for (ProjectScope.ProjectRoot project : scope.projects()) {
                    candidates.add(project.path().resolve(direct).normalize());
                }
            }
        } catch (InvalidPathException ignored) {
            // A stale path from a different OS can still be mapped by project suffix below.
        }

        String lower = portable.toLowerCase(java.util.Locale.ROOT);
        for (ProjectScope.ProjectRoot project : scope.projects()) {
            String projectMarker = "/" + project.name().toLowerCase(java.util.Locale.ROOT) + "/";
            int markerIndex = lower.lastIndexOf(projectMarker);
            int remainderStart = -1;
            if (markerIndex >= 0) {
                remainderStart = markerIndex + projectMarker.length();
            } else {
                String projectPrefix = project.name().toLowerCase(java.util.Locale.ROOT) + "/";
                if (lower.startsWith(projectPrefix)) {
                    remainderStart = projectPrefix.length();
                }
            }
            if (remainderStart >= 0 && remainderStart < portable.length()) {
                try {
                    candidates.add(project.path().resolve(portable.substring(remainderStart)).normalize());
                } catch (InvalidPathException ignored) {
                    // Continue with the remaining project roots.
                }
            }
        }
        return List.copyOf(candidates);
    }

    private void openFileInEditor(Path sourcePath, int line, int column) throws CoreException {
        IWorkbenchPage page = getSite().getPage();
        IEditorPart editor = null;
        IFile[] workspaceFiles = ResourcesPlugin.getWorkspace().getRoot()
                .findFilesForLocationURI(sourcePath.toUri());
        for (IFile workspaceFile : workspaceFiles) {
            if (!WorkspaceFileOpenPolicy.canOpenAsWorkspaceFile(
                    workspaceFile.isAccessible(), workspaceFile.getLocationURI(), sourcePath)) {
                continue;
            }
            try {
                editor = IDE.openEditor(page, workspaceFile, true);
                if (editor != null) {
                    break;
                }
            } catch (CoreException error) {
                CodexPlugin.logError("Unable to open linked workspace file; retrying as a file store", error);
            }
        }
        if (editor == null) {
            if (!Files.isRegularFile(sourcePath)) {
                throw new CoreException(new Status(IStatus.ERROR, CodexPlugin.PLUGIN_ID,
                        "Linked file is no longer available: " + sourcePath));
            }
            IFileStore store = EFS.getStore(sourcePath.toUri());
            editor = IDE.openEditorOnFileStore(page, store);
        }
        revealEditorLocation(editor, line, column);
    }

    private static void revealEditorLocation(IEditorPart editor, int line, int column) {
        if (editor == null || line <= 0) {
            return;
        }
        ITextEditor textEditor = editor instanceof ITextEditor direct
                ? direct
                : editor.getAdapter(ITextEditor.class);
        if (textEditor == null) {
            return;
        }
        IDocumentProvider provider = textEditor.getDocumentProvider();
        IDocument document = provider == null ? null : provider.getDocument(textEditor.getEditorInput());
        if (document == null || document.getNumberOfLines() <= 0) {
            return;
        }
        int lineIndex = Math.min(line - 1, document.getNumberOfLines() - 1);
        try {
            IRegion region = document.getLineInformation(lineIndex);
            int columnOffset = column <= 0 ? 0 : Math.min(column - 1, region.getLength());
            textEditor.selectAndReveal(region.getOffset() + columnOffset, 0);
        } catch (BadLocationException error) {
            CodexPlugin.logError("Unable to reveal linked file location", error);
        }
    }

    private record TranscriptLocation(String path, int line, int column) {
    }

    private record ResolvedTranscriptFile(Path path, int line, int column) {
    }

    private void configureAttachmentDrop(Control dropControl) {
        if (dropControl == null || dropControl.isDisposed() || dropControl.getData(ATTACHMENT_DROP_KEY) != null) {
            return;
        }
        dropControl.setData(ATTACHMENT_DROP_KEY, Boolean.TRUE);
        DropTarget target = new DropTarget(dropControl, DND.DROP_COPY | DND.DROP_DEFAULT);
        target.setTransfer(new Transfer[] { LocalSelectionTransfer.getTransfer(), FileTransfer.getInstance() });
        target.addDropListener(new DropTargetAdapter() {
            @Override
            public void dragEnter(DropTargetEvent event) {
                if (event.detail == DND.DROP_DEFAULT) {
                    event.detail = DND.DROP_COPY;
                }
            }

            @Override
            public void drop(DropTargetEvent event) {
                List<Attachment> dropped;
                if (LocalSelectionTransfer.getTransfer().isSupportedType(event.currentDataType)) {
                    Object selection = LocalSelectionTransfer.getTransfer().getSelection();
                    dropped = contextResolver.attachmentsFromWorkbenchSelection(
                            selection, currentProjectScope());
                } else if (FileTransfer.getInstance().isSupportedType(event.currentDataType)
                        && event.data instanceof String[] paths) {
                    dropped = contextResolver.attachmentsFromPaths(paths, currentProjectScope());
                } else {
                    dropped = List.of();
                }
                addDroppedAttachments(dropped);
            }
        });
    }

    private void toggleMode() {
        if (modeCombo == null || modeCombo.isDisposed()) {
            return;
        }
        selectMode(selectedAgentMode().next());
    }

    private boolean isThreadHistoryVisible() {
        return mainSash != null && !mainSash.isDisposed() && mainSash.getMaximizedControl() == null;
    }

    private void toggleHistory() {
        if (mainSash == null || mainSash.isDisposed() || chatPane == null || chatPane.isDisposed()) {
            return;
        }
        boolean show = historyToggleButton == null || historyToggleButton.getSelection();
        mainSash.setMaximizedControl(show ? null : chatPane);
        showInToolbar(historyFilterCombo, show);
        showInToolbar(historyRefreshButton, show);
        if (historyToggleButton != null && !historyToggleButton.isDisposed()) {
            historyToggleButton.setText(show
                    ? UiMessages.text("view.history.hide")
                    : UiMessages.text("view.history.show"));
            historyToggleButton.getParent().requestLayout();
        }
    }

    private String buildMessage(String userText) {
        StringBuilder message = new StringBuilder(userText);
        for (Attachment attachment : attachments) {
            message.append("\n\n").append(attachment.content());
        }
        return message.toString();
    }

    private void clearAttachments() {
        attachments.clear();
        attachmentsTable.removeAll();
        resizeAuxiliaryTable(attachmentsTable);
    }

    @Override
    public void onRunReady(CodexTurnCoordinator.Run run, ThreadSession session) {
        ui(() -> {
            rememberThreadSettings(run.threadId(), run.submission().model(), run.submission().effort());
            rememberThreadProjects(run.threadId(), workingScopeOf(run));
            showRunInHistory(run);
        });
        uiForRun(run, () -> {
            if (runSnapshotAwaitingReady) {
                openRun(run);
                return;
            }
            threadId = run.threadId();
            currentCwd = run.submission().cwd();
            threadToolSignature = run.submission().configurationSignature();
            threadConnectionGeneration = -1L; // Workers do not share the browser service.
            fileChanges.setThreadCwd(threadId, currentCwd);
            showChangedFiles(threadId);
            loadAllThreadChangedFiles(threadId, currentCwd);
            turnLatency.markThreadReady();
        });
    }

    @Override
    public void onRunEvent(CodexTurnCoordinator.Run run, RunEventJournal.Event event) {
        updateRunFileResults(run, event.method(), event.params());
        if ("turn/started".equals(event.method())) refreshRunHistoryRow(run);
        synchronized (runDisplayLock) {
            if (viewDisposed || selectedRun != run) return;
            if ("item/localTeamEvent".equals(event.method())) {
                if (event.sequence() <= selectedTeamSequence) return;
                // Team workers may deliver journal entries in a different order from
                // their sequence numbers. Read only their uncoalesced progress rows;
                // never replay accumulated transport deltas or advance their watermark.
                for (RunEventJournal.Event pending : run.teamEvents(selectedTeamSequence, event.sequence())) {
                    selectedTeamSequence = pending.sequence();
                    presentRunNotification(run, pending.method(), pending.sequence() == event.sequence()
                            ? event.params() : pending.params());
                }
                // If a later publisher has already evicted this entry from the bounded
                // replay journal, the observer still owns its original payload.
                if (event.sequence() > selectedTeamSequence) {
                    selectedTeamSequence = event.sequence();
                    presentRunNotification(run, event.method(), event.params());
                }
                return;
            }
            if (event.sequence() <= selectedRunSequence) return;
            selectedRunSequence = event.sequence();
            presentRunNotification(run, event.method(), event.params());
        }
    }

    @Override
    public void onRunNotification(CodexTurnCoordinator.Run run, String method, Map<String, Object> params) {
        updateRunFileResults(run, method, params);
        if ("turn/started".equals(method)) refreshRunHistoryRow(run);
        presentRunNotification(run, method, params);
    }

    /** Display an already collected worker notification exactly once. */
    private void presentRunNotification(CodexTurnCoordinator.Run run, String method,
            Map<String, Object> params) {
        synchronized (runDisplayLock) {
            if (viewDisposed || selectedRun != run) return;
            notificationEpoch.set(displayEpoch);
            try {
                onNotification(method, params);
            } finally {
                notificationEpoch.remove();
            }
        }
    }

    /** Refresh presentation after the plug-in-lifetime tracker collected the event. */
    private void updateRunFileResults(CodexTurnCoordinator.Run run, String method,
            Map<String, Object> params) {
        boolean item = ("item/started".equals(method) || "item/completed".equals(method))
                && "fileChange".equals(JsonValues.nestedString(params, "item", "type"));
        boolean patch = "item/fileChange/patchUpdated".equals(method);
        boolean diff = "turn/diff/updated".equals(method);
        boolean completed = "turn/completed".equals(method);
        boolean started = "turn/started".equals(method);
        if (!item && !patch && !diff && !completed && !started) return;
        String ownerThread = JsonValues.string(params.get("threadId"));
        if (ownerThread == null) ownerThread = run.threadId();
        if (started || completed) invalidateChangedFilesHistory(ownerThread);
        if (patch || diff || completed || "item/completed".equals(method)) {
            if (!run.busy()) invalidateChangedFilesHistory(ownerThread);
            uiForRun(run, () -> {
                showChangedFiles(run.threadId());
                // A process error may paint completion before an accepted
                // final item reaches this View. Enrich its original result
                // block as well as the cumulative table when that item lands.
                if (!run.busy()) {
                    // This callback can precede the completion presentation
                    // while the last answer delta is still in the timer buffer.
                    flushPendingTranscriptUpdatesNow();
                    String resultTurn = JsonValues.string(params.get("turnId"));
                    if (resultTurn == null) resultTurn = JsonValues.nestedString(params, "turn", "id");
                    if (resultTurn == null) resultTurn = run.turnId();
                    chatRenderer.appendFileChanges(resultTurn, fileChanges.filesForTurn(run.threadId(), resultTurn));
                    loadAllThreadChangedFiles(run.threadId(), run.submission().cwd());
                }
            });
        }
    }

    private void invalidateChangedFilesHistory(String id) {
        if (id == null || id.isBlank()) return;
        changedFilesHistoryLoaded.remove(id);
        changedFilesHistoryGeneration.merge(id, 1L, Long::sum);
    }

    @Override
    public void onRunFinished(CodexTurnCoordinator.Run run, Throwable failure) {
        refreshRunHistoryRow(run);
        // The foreground card stops at turn/completed. Cleanup of the worker
        // and files can cross a second boundary; don't replace its exact time.
        if (turnTimingStore != null && run.threadId() != null && run.turnId() != null
                && turnTimingStore.get(run.threadId(), run.turnId()).isEmpty()) {
            turnTimingStore.put(run.threadId(), run.turnId(), run.elapsedMillis());
        }
        invalidateChangedFilesHistory(run.threadId());
        uiForRun(run, () -> {
            applyRunState(run);
            chatRenderer.appendFileChanges(run.turnId(), fileChanges.filesForTurn(run.threadId(), run.turnId()));
            showChangedFiles(run.threadId());
            loadAllThreadChangedFiles(run.threadId(), run.submission().cwd());
        });
    }

    private void refreshRunHistoryRow(CodexTurnCoordinator.Run run) {
        SwtUiScheduler scheduler = uiScheduler;
        if (scheduler != null) {
            // Not epoch-limited: all background threads must remain visible.
            scheduler.async(() -> {
                if (!viewDisposed && historyTable != null && !historyTable.isDisposed()) {
                    showRunInHistory(run);
                }
            }, null);
        }
    }

    @Override
    public void onRunStatus(CodexTurnCoordinator.Run run, String value) {
        refreshRunHistoryRow(run);
        uiForRun(run, () -> showChangedFiles(run.threadId()));
        synchronized (runDisplayLock) {
            if (selectedRun != run || viewDisposed) {
                return;
            }
            long epoch = displayEpoch;
            notificationEpoch.set(epoch);
            try {
                onStatus(value);
            } finally {
                notificationEpoch.remove();
            }
        }
    }

    @Override
    public CompletableFuture<Object> onRunServerRequest(
            CodexTurnCoordinator.Run run, ServerRequest request) {
        synchronized (runDisplayLock) {
            if (viewDisposed || selectedRun != run) return null;
            long requestEpoch = displayEpoch;
            notificationEpoch.set(requestEpoch);
            try {
                return processServerRequest(request, run, () -> {
                    CodexTurnCoordinator coordinator = turns;
                    if (coordinator == null) return;
                    coordinator.deferPendingRequest(run, request);
                    // A -> B -> A may happen before A's queued dialog ever ran.
                    // Reattach only for navigation, not for persistent UI errors.
                    if (!viewDisposed && selectedRun == run && displayEpoch != requestEpoch) {
                        uiForRun(run, () -> coordinator.deliverPendingRequests(run));
                    }
                });
            } finally {
                notificationEpoch.remove();
            }
        }
    }

    private void uiForRun(CodexTurnCoordinator.Run run, Runnable runnable) {
        long epoch = displayEpoch;
        ui(() -> {
            if (selectedRun == run && epoch == displayEpoch) {
                runnable.run();
            }
        });
    }

    @Override
    public void onNotification(String method, Map<String, Object> params) {
        if ("account/updated".equals(method) || "account/login/completed".equals(method)) {
            SwtUiScheduler scheduler = uiScheduler;
            if (scheduler != null) scheduler.async(() -> {
                refreshAccount();
                requestRateLimits(false);
            }, null);
            return;
        }
        if ("account/rateLimits/updated".equals(method)) {
            // This notification may be sparse. Refetch the full snapshot rather than
            // clearing fields that were omitted from the rolling update.
            refreshRateLimits();
            return;
        }
        String eventThreadId = JsonValues.string(params.get("threadId"));
        if (threadId != null && eventThreadId != null && !threadId.equals(eventThreadId)) {
            return;
        }
        switch (method) {
        case "item/localSteer", "item/localUserInput" -> {
            flushPendingTranscriptUpdatesNow();
            chatRenderer.appendUser(JsonValues.string(params.get("text")));
        }
        case "item/localSteerRejected" -> chatRenderer.appendSystem("Steering rejected",
                JsonValues.string(params.get("message")));
        case "item/localSettingsUpdate" -> chatRenderer.appendSystem("Turn settings updated",
                JsonValues.string(params.get("message")));
        case "item/localSettingsRejected" -> chatRenderer.appendSystem("Turn settings rejected",
                JsonValues.string(params.get("message")));
        // MultipleAgentCoordinator.TEAM_EVENT. Unlike the journal-only item/local* events
        // above, it is also published live from worker threads.
        case "item/localTeamEvent" -> ui(() -> {
            flushPendingTranscriptUpdatesNow();
            chatRenderer.appendSystem(UiMessages.text("team.title"), teamEventText(params));
        });
        case "item/agentMessage/delta" -> handleAgentMessageDelta(params);
        case "item/commandExecution/outputDelta" -> {
            turnLatency.markFirstOutput();
            activityAppend(itemId(params), UiMessages.text("activity.command"), extractDelta(params));
        }
        case "item/reasoning/summaryTextDelta", "item/reasoning/textDelta", "item/reasoning/delta" -> {
            turnLatency.markFirstOutput();
            activityAppend(reasoningSectionId(params), UiMessages.text("activity.reasoning"), extractDelta(params));
        }
        case "item/reasoning/summaryPartAdded" -> {
            turnLatency.markFirstOutput();
            activityEvent(UiMessages.text("activity.reasoning"), "Reasoning summary section added");
        }
        case "item/mcpToolCall/progress" -> {
            turnLatency.markFirstOutput();
            if (!contextModeMcpItems.contains(itemId(params))) {
                String message = JsonValues.string(params.get("message"));
                activityAppend(itemId(params), UiMessages.text("activity.mcp"),
                        message == null ? "" : message + "\n");
            }
        }
        case "item/started" -> handleItemStarted(params);
        case "item/completed" -> handleItemCompleted(params);
        case "item/fileChange/patchUpdated" -> {
            if (!replayingRun && notificationEpoch.get() == null) {
                fileChanges.acceptEvent(method, params);
            }
            String ownerThread = JsonValues.string(params.get("threadId"));
            ui(() -> showChangedFiles(ownerThread == null ? threadId : ownerThread));
        }
        case "serverRequest/resolved" -> handleServerRequestResolved(params);
        case "turn/started" -> {
            completedPlanText = null;
            contextModeMcpItems.clear();
            clearContextModeActivity();
            turnLatency.markTurnStarted();
            String id = JsonValues.nestedString(params, "turn", "id");
            if (id != null) {
                turnId = id;
                if (!replayingRun && notificationEpoch.get() == null) fileChanges.startTurn(threadId, id, currentCwd);
            }
            ui(() -> {
                // The compact/start operation also emits turn/started, but
                // it cannot accept turn/steer or turn/settings/update.
                boolean compacting = selectedRun != null
                        && "compact".equals(selectedRun.submission().mode());
                sendButton.setEnabled(!compacting);
                stopButton.setEnabled(true);
                setStatus(compacting ? "Codex is compacting context"
                        : "Codex is working (Send adds instructions to this turn)");
            });
        }
        case "turn/completed" -> handleTurnCompleted(params);
        case "turn/diff/updated" -> {
            if (!replayingRun && notificationEpoch.get() == null) fileChanges.acceptTurnDiff(params);
            activityEvent(UiMessages.text("activity.diff"), "Codex updated this turn's diff");
            String ownerThread = JsonValues.string(params.get("threadId"));
            ui(() -> showChangedFiles(ownerThread == null ? threadId : ownerThread));
        }
        case "error" -> activityOrSystem("Codex error", errorMessage(params));
        case "warning", "configWarning" -> activityOrSystem("Codex warning", compactActivityValue(params));
        default -> {
            // Other App Server notifications remain available through protocol tracing.
        }
        }
    }

    private void handleAgentMessageDelta(Map<String, Object> params) {
        turnLatency.markFirstOutput();
        String id = itemId(params);
        String phase = id == null ? null : agentMessagePhases.get(id);
        if ("commentary".equals(phase)) {
            activityAppend(id, UiMessages.text("activity.reasoning"), extractDelta(params));
            return;
        }
        Role role = responseRole();
        streamAsync(role, role == Role.PLAN ? "Plan" : "Codex", extractDelta(params));
    }

    private void handleTurnCompleted(Map<String, Object> params) {
        // The previous underlying turn ended, but the user task is still active.
        // Do not turn on Send, turn off Stop, or clear the progress presentation
        // during a scheduled capacity retry, including journal replay on navigation.
        String completedAttemptId = JsonValues.nestedString(params, "turn", "id");
        String completedAttemptStatus = JsonValues.nestedString(params, "turn", "status");
        if (selectedRun != null && selectedRun.busy()
                && (selectedRun.state() == CodexTurnCoordinator.State.RETRYING
                    || (("failed".equalsIgnoreCase(completedAttemptStatus)
                            || "error".equalsIgnoreCase(completedAttemptStatus))
                        && completedAttemptId != null && selectedRun.turnId() != null
                        && !completedAttemptId.equals(selectedRun.turnId())))) {
            flushPendingTranscriptUpdatesNow();
            chatRenderer.finishStreaming();
            flushPendingActivityUpdateNow();
            setStatus(selectedRun.diagnostic());
            return;
        }
        TurnLatencyTracker.Snapshot timing = turnLatency.complete();
        long completedMillis = selectedRun != null ? selectedRun.elapsedMillis()
                : timing == null ? -1L : timing.completedMillis();
        boolean replay = replayingRun;
        if (timing != null) {
            lastTurnTiming = timing.summary();
            CodexPlugin.logInfo(lastTurnTiming);
            turnActivity.event(UiMessages.text("activity.timing"), lastTurnTiming);
        }
        String completedTurnId = JsonValues.nestedString(params, "turn", "id");
        if (completedTurnId == null || completedTurnId.isBlank()) {
            completedTurnId = turnId;
        }
        String completedThreadId = threadId;
        if (!replayingRun && notificationEpoch.get() == null) {
            fileChanges.acceptHistoryTurns(completedThreadId, currentCwd, List.of(JsonValues.object(params.get("turn"))));
            fileChanges.completeTurn(completedThreadId, completedTurnId);
        }
        String changedTurnId = completedTurnId;
        FileChangeRecord turnFiles = fileChanges.filesForTurn(completedThreadId, changedTurnId);
        if (!replay && completedMillis >= 0L && turnTimingStore != null) {
            turnTimingStore.put(completedThreadId, completedTurnId, completedMillis);
        }
        turnActivity.settle();
        if (!replay && activityHistory != null && selectedRun != null) {
            activityHistory.completed(selectedRun, completedTurnId, turnActivity.archive());
        }
        String completedMode = activeTurnMode;
        String finalizedPlan = completedPlanText;
        String completedStatus = JsonValues.nestedString(params, "turn", "status");
        boolean successfulCompletion = completedStatus == null || completedStatus.isBlank()
                || "completed".equalsIgnoreCase(completedStatus);
        ui(() -> {
            clearPendingStatusUpdate();
            flushPendingTranscriptUpdatesNow();
            chatRenderer.finishStreaming();
            flushPendingActivityUpdateNow();
            completeTurnPresentation(completedMillis);
            chatRenderer.appendFileChanges(changedTurnId, turnFiles);
            // onRunFinished reopens the composer once final file collection
            // releases this run. The terminal answer is already visible.
            boolean finishing = selectedRun != null && selectedRun.busy();
            sendButton.setEnabled(!finishing);
            stopButton.setEnabled(false);
            showChangedFiles(completedThreadId);
            turnId = null;
            activeTurnMode = "default";
            agentMessagePhases.clear();
            contextModeMcpItems.clear();
            clearContextModeActivity();
            setStatus(finishing ? UiMessages.text("view.status.finishing") : "Connected");
            if (!replay) refreshRateLimits();
            if (historyStatus != null && !historyStatus.isDisposed()) {
                historyStatus.setText("History changed; press Refresh to update");
            }
            if (!replay && successfulCompletion && "plan".equals(completedMode)
                    && finalizedPlan != null && !finalizedPlan.isBlank()) {
                IPreferenceStore store = CodexPlugin.requireDefault().getPreferenceStore();
                if (PreferenceConstants.usesCodexCliPlanCompletion(
                        store.getString(PreferenceConstants.PLAN_COMPLETION_BEHAVIOR))) {
                    showPlanImplementationChoices(finalizedPlan);
                } else {
                    setStatus(UiMessages.text("plan.status.none"));
                }
            }
        });
    }


    private void handleServerRequestResolved(Map<String, Object> params) {
        String resolvedId = requestIdKey(params == null ? null : params.get("requestId"));
        if (resolvedId == null) {
            return;
        }
        ui(() -> {
            if (resolvedId.equals(pendingUserInputRequestId)) {
                cancelInlineUserInputSilently();
                if (turnPresentationActive) {
                    setStatus("Codex is working");
                }
            }
        });
    }

    private static String requestIdKey(Object requestId) {
        if (requestId == null) {
            return null;
        }
        String value = String.valueOf(requestId).trim();
        return value.isEmpty() ? null : value;
    }

    private void handleItemStarted(Map<String, Object> params) {
        Map<String, Object> item = JsonValues.object(params.get("item"));
        String type = JsonValues.string(item.get("type"));
        String id = JsonValues.string(item.get("id"));
        if (type == null) {
            return;
        }
        if (!"userMessage".equals(type)) {
            turnLatency.markFirstOutput();
        }
        switch (type) {
        case "agentMessage" -> {
            String phase = JsonValues.string(item.get("phase"));
            if (id != null) {
                putBounded(agentMessagePhases, id, phase == null ? "" : phase,
                        MAX_TRACKED_AGENT_MESSAGES);
            }
            if ("commentary".equals(phase)) {
                activityBegin(id, UiMessages.text("activity.reasoning"), JsonValues.string(item.get("text")));
            } else {
                Role role = responseRole();
                ui(() -> chatRenderer.beginStreaming(role, role == Role.PLAN ? "Plan" : "Codex"));
            }
        }
        case "plan", "userMessage" -> { }
        default -> {
            if ("fileChange".equals(type) && !replayingRun && notificationEpoch.get() == null) {
                fileChanges.acceptItem(params);
            }
            activityItems.item(item, false);
            refreshTurnActivity();
        }
        }
    }

    private void handleItemCompleted(Map<String, Object> params) {
        Map<String, Object> item = JsonValues.object(params.get("item"));
        String type = JsonValues.string(item.get("type"));
        String id = JsonValues.string(item.get("id"));
        if (type == null) {
            return;
        }
        switch (type) {
        case "agentMessage" -> {
            String text = JsonValues.string(item.get("text"));
            String displayText = ChatTranscriptRenderer.compactForView(text, 2_000, 4_000);
            String phase = JsonValues.string(item.get("phase"));
            if (phase == null && id != null) {
                phase = agentMessagePhases.get(id);
            }
            if ("commentary".equals(phase)) {
                activityComplete(id, UiMessages.text("activity.reasoning"), text);
            } else {
                if ("plan".equals(activeTurnMode)) {
                    String plan = extractProposedPlan(text);
                    if (plan != null) {
                        completedPlanText = plan;
                        resumedPlanText = plan;
                    }
                }
                Role completedRole = responseRole();
                String completedLabel = completedRole == Role.PLAN ? "Plan" : "Codex";
                ui(() -> {
                    flushPendingTranscriptUpdatesNow();
                    // item/completed is authoritative. Replacing the bounded live preview
                    // here allows the transport dispatcher to coalesce or shed deltas
                    // under extreme backpressure without corrupting the final response.
                    chatRenderer.finishStreaming(completedRole, completedLabel, displayText);
                });
            }
            if (id != null) {
                agentMessagePhases.remove(id);
            }
        }
        case "plan" -> {
            String text = JsonValues.string(item.get("text"));
            String displayText = ChatTranscriptRenderer.compactForView(text, 3_000, 5_000);
            String plan = PlanHandoff.normalizePlan(text);
            if (plan != null) {
                completedPlanText = plan;
                resumedPlanText = plan;
            }
            if (displayText != null && !displayText.isBlank()) {
                ui(() -> chatRenderer.appendPlan(displayText));
            }
        }
        case "userMessage" -> { }
        default -> {
            if ("fileChange".equals(type)) {
                if (!replayingRun && notificationEpoch.get() == null) {
                    fileChanges.acceptEvent("item/completed", params);
                }
                String ownerThread = JsonValues.string(params.get("threadId"));
                ui(() -> showChangedFiles(ownerThread == null ? threadId : ownerThread));
            }
            activityItems.item(item, true);
            refreshTurnActivity();
        }
        }
    }

    private void showPlanImplementationChoices(String plan) {
        PlanImplementationDialog dialog = new PlanImplementationDialog(getSite().getShell());
        dialog.open();
        switch (dialog.decision()) {
        case SAME_CONTEXT -> {
            selectMode(AgentMode.AGENT);
            setStatus(UiMessages.text("plan.status.same"));
            sendInstruction(UiMessages.text("plan.handoff.same.display"),
                    PlanHandoff.sameContextInstruction());
        }
        case NEW_CONTEXT -> {
            selectMode(AgentMode.AGENT);
            newThread();
            setStatus(UiMessages.text("plan.status.new"));
            sendInstruction(UiMessages.text("plan.handoff.new.display"),
                    PlanHandoff.newContextInstruction(plan));
        }
        case MULTIPLE -> {
            // MULTIPLE always runs on a dedicated new thread; carry the plan over.
            selectMode(AgentMode.MULTIPLE);
            newThread();
            setStatus(UiMessages.text("plan.status.multiple"));
            sendInstruction(UiMessages.text("plan.handoff.multiple.display"),
                    PlanHandoff.newContextInstruction(plan));
        }
        case DO_NOTHING -> setStatus(UiMessages.text("plan.status.none"));
        }
    }

    private static String extractProposedPlan(String text) {
        if (text == null || !text.contains("<proposed_plan>")) {
            return null;
        }
        return PlanHandoff.normalizePlan(text);
    }

    private void startTurnPresentation(String mode) {
        turnActivity.clear();
        agentMessagePhases.clear();
        turnPresentationActive = true;
        int generation = ++activityClockGeneration;
        if ("plan".equals(mode)) {
            turnActivity.event(UiMessages.text("activity.system"), "Plan mode");
        }
        turnActivity.ensureWorkingPlaceholder(
                UiMessages.text("activity.reasoning"), UiMessages.text("activity.working"));
        // When a running thread is reopened, renderTurnsWithActiveTurn has
        // already placed a Thinking block between its prompt and partial reply.
        // Updating that block avoids creating a second one at the transcript tail.
        chatRenderer.updateActivity(displayedElapsedMillis(), turnActivity.snapshot());
        scheduleActivityClock(generation);
    }

    private long displayedElapsedMillis() {
        CodexTurnCoordinator.Run run = selectedRun;
        return run == null ? turnLatency.currentElapsedMillis() : run.elapsedMillis();
    }

    private void scheduleActivityClock(int generation) {
        uiTimer(1_000, () -> {
            if (!turnPresentationActive || generation != activityClockGeneration
                    || transcript == null || transcript.isDisposed()) {
                return;
            }
            // Elapsed-time repaint is header-only. It does not rebuild operation details.
            chatRenderer.updateActivityElapsed(displayedElapsedMillis());
            scheduleActivityClock(generation);
        }, null);
    }

    private void completeTurnPresentation(long elapsedMillis) {
        if (!turnPresentationActive || chatRenderer == null) {
            return;
        }
        turnPresentationActive = false;
        activityClockGeneration++;
        long elapsed = elapsedMillis >= 0L ? elapsedMillis : displayedElapsedMillis();
        turnActivity.settle();
        chatRenderer.completeActivity(
                Math.max(0L, elapsed),
                turnActivity.snapshot(),
                turnActivity.detailProviderSnapshot());
    }

    private void stopTurnPresentation() {
        turnPresentationActive = false;
        activityClockGeneration++;
        clearPendingActivityUpdate();
    }

    private void activityBegin(String id, String label, String value) {
        turnActivity.begin(activitySectionId(id, label), label, value);
        refreshTurnActivity();
    }

    private void activityAppend(String id, String label, String delta) {
        turnActivity.append(activitySectionId(id, label), label, delta);
        refreshTurnActivity();
    }

    private void activityReplace(String id, String label, String value) {
        turnActivity.replace(activitySectionId(id, label), label, value);
        refreshTurnActivity();
    }

    private void activityComplete(String id, String label, String value) {
        turnActivity.complete(activitySectionId(id, label), label, value);
        refreshTurnActivity();
    }

    private void activityEvent(String label, String value) {
        turnActivity.event(label, value);
        refreshTurnActivity();
    }

    private void activityOrSystem(String label, String value) {
        if (turnPresentationActive) {
            activityEvent(label, value);
        } else {
            systemAsync(label, value);
        }
    }

    private void refreshTurnActivity() {
        if (!turnPresentationActive) {
            return;
        }
        scheduleActivityRefresh();
    }

    private void scheduleActivityRefresh() {
        int generation;
        synchronized (pendingActivityLock) {
            if (activityFlushScheduled) {
                return;
            }
            activityFlushScheduled = true;
            generation = activityFlushGeneration;
        }
        uiTimer(ACTIVITY_UPDATE_INTERVAL_MILLIS,
                () -> flushScheduledActivityUpdate(generation),
                () -> cancelScheduledActivityFlush(generation));
    }

    private void flushScheduledActivityUpdate(int generation) {
        synchronized (pendingActivityLock) {
            if (generation != activityFlushGeneration) {
                return;
            }
            activityFlushScheduled = false;
        }
        if (turnPresentationActive && chatRenderer != null
                && transcript != null && !transcript.isDisposed()) {
            chatRenderer.updateActivity(displayedElapsedMillis(), turnActivity.snapshot());
        }
    }

    private void flushPendingActivityUpdateNow() {
        synchronized (pendingActivityLock) {
            activityFlushGeneration++;
            activityFlushScheduled = false;
        }
        if (turnPresentationActive && chatRenderer != null
                && transcript != null && !transcript.isDisposed()) {
            chatRenderer.updateActivity(displayedElapsedMillis(), turnActivity.snapshot());
        }
    }

    private void cancelScheduledActivityFlush(int generation) {
        synchronized (pendingActivityLock) {
            if (generation != activityFlushGeneration) return;
            activityFlushGeneration++;
            activityFlushScheduled = false;
        }
    }

    private void clearPendingActivityUpdate() {
        synchronized (pendingActivityLock) {
            activityFlushGeneration++;
            activityFlushScheduled = false;
        }
    }

    private static String activitySectionId(String id, String label) {
        if (id != null && !id.isBlank()) {
            return id;
        }
        return "activity:" + (label == null ? "unknown" : label);
    }

    private static String itemId(Map<String, Object> params) {
        String id = JsonValues.string(params.get("itemId"));
        if (id == null || id.isBlank()) {
            id = JsonValues.nestedString(params, "item", "id");
        }
        return id;
    }

    private static String reasoningSectionId(Map<String, Object> params) {
        String id = itemId(params);
        long index = JsonValues.longValueOrDefault(params.get("summaryIndex"), -1L);
        return index < 0L ? id : activitySectionId(id, "reasoning") + ":summary:" + index;
    }

    private static String reasoningText(Map<String, Object> item) {
        ActivityTextBuilder text = new ActivityTextBuilder();
        appendReasoningValue(text, item.get("summary"), 0);
        if (text.isEmpty()) {
            appendReasoningValue(text, item.get("text"), 0);
            appendReasoningValue(text, item.get("content"), 0);
        }
        return text.value();
    }

    private static void appendReasoningValue(ActivityTextBuilder text, Object value, int depth) {
        if (value == null || depth > 3 || !text.canAcceptMore()) {
            return;
        }
        if (value instanceof CharSequence sequence) {
            String candidate = sequence.toString().strip();
            if (!isEmptyStructuralValue(candidate)) {
                text.line(candidate);
            }
            return;
        }
        if (value instanceof Map<?, ?> map) {
            for (String key : List.of("text", "content", "summary")) {
                if (map.containsKey(key)) {
                    appendReasoningValue(text, map.get(key), depth + 1);
                }
            }
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            int count = 0;
            for (Object entry : iterable) {
                if (count++ >= ACTIVITY_COLLECTION_ENTRIES || !text.canAcceptMore()) {
                    break;
                }
                appendReasoningValue(text, entry, depth + 1);
            }
            return;
        }
        if (value.getClass().isArray()) {
            int length = Math.min(Array.getLength(value), ACTIVITY_COLLECTION_ENTRIES);
            for (int index = 0; index < length && text.canAcceptMore(); index++) {
                appendReasoningValue(text, Array.get(value, index), depth + 1);
            }
        }
    }

    private static boolean isEmptyStructuralValue(String value) {
        if (value == null || value.isBlank()) {
            return true;
        }
        String normalized = value.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
        return normalized.isEmpty()
                || "[]".equals(normalized)
                || "{}".equals(normalized)
                || "()".equals(normalized)
                || "null".equals(normalized)
                || "\"null\"".equals(normalized)
                || "\"\"".equals(normalized);
    }

    private static String commandText(Map<String, Object> item) {
        ActivityTextBuilder text = new ActivityTextBuilder();
        String command = JsonValues.string(item.get("command"));
        if (command != null && !command.isBlank()) {
            text.line("$ " + compactActivityValue(command));
        }
        text.detail("Status", item.get("status"));
        Object output = JsonValues.first(item, "aggregatedOutput", "output");
        if (output != null) {
            text.line(compactActivityValue(output));
        }
        return text.value();
    }

    private static String fileChangeText(Map<String, Object> item) {
        ActivityTextBuilder text = new ActivityTextBuilder();
        for (Object raw : JsonValues.array(item.get("changes"))) {
            Map<String, Object> change = JsonValues.object(raw);
            String kind = JsonValues.string(change.get("kind"));
            String path = JsonValues.string(change.get("path"));
            StringBuilder line = new StringBuilder(kind == null || kind.isBlank() ? "change" : kind);
            if (path != null && !path.isBlank()) {
                line.append(' ').append(path);
            }
            text.line(line.toString());
        }
        text.detail("Status", item.get("status"));
        return text.value();
    }

    private static String mcpToolText(Map<String, Object> item) {
        StringBuilder title = new StringBuilder("MCP");
        String server = JsonValues.string(item.get("server"));
        String tool = JsonValues.string(item.get("tool"));
        if (server != null && !server.isBlank()) {
            title.append(' ').append(server);
        }
        if (tool != null && !tool.isBlank()) {
            title.append('/').append(tool);
        }
        ActivityTextBuilder text = new ActivityTextBuilder();
        text.line(title.toString());
        text.detail("Arguments", JsonValues.first(item, "arguments", "params", "input"));
        text.detail("Status", item.get("status"));
        text.detail("Result", item.get("result"));
        text.detail("Error", item.get("error"));
        text.detail("Duration", JsonValues.first(item, "durationMs", "duration"));
        return text.value();
    }

    private static boolean isContextModeMcp(Map<String, Object> item) {
        String server = JsonValues.string(JsonValues.first(item, "server", "serverName"));
        return server != null && "context-mode".equalsIgnoreCase(server.strip());
    }

    private static String mcpToolName(Map<String, Object> item) {
        String tool = JsonValues.string(item.get("tool"));
        return tool == null || tool.isBlank() ? "context-mode" : tool.strip();
    }

    private void clearContextModeActivity() {
        activityItems.clearContextModeActivity();
    }

    /** Identical activity labels, grouping and detail budgets for live and CLI items. */
    static final class ActivityItems {
        private final TurnActivityTracker tracker;
        private final Set<String> contextModeMcpItems = ConcurrentHashMap.newKeySet();
        private final Object contextModeActivityLock = new Object();
        private final LinkedHashMap<String, ContextModeCall> contextModeCalls = new LinkedHashMap<>();

        ActivityItems(TurnActivityTracker tracker) {
            this.tracker = tracker;
        }

        void item(Map<String, Object> item, boolean complete) {
            String type = JsonValues.string(item.get("type"));
            String id = JsonValues.string(item.get("id"));
            if (type == null) return;
            switch (type) {
            case "plan", "userMessage" -> { }
            case "agentMessage" -> {
                if ("commentary".equals(item.get("phase"))) {
                    row(id, "activity.reasoning", JsonValues.string(item.get("text")), complete);
                }
            }
            case "reasoning" -> row(id, "activity.reasoning", reasoningText(item), complete);
            case "contextCompaction" -> {
                String key = activitySectionId(id, "Context compaction");
                if (complete) tracker.complete(key, "Context compaction", "Conversation context compressed");
                else tracker.begin(key, "Context compaction", "Compressing conversation context");
            }
            case "fileChange" -> row(id, "activity.fileChange", fileChangeText(item), complete);
            case "commandExecution" -> row(id, "activity.command", commandText(item), complete);
            case "dynamicToolCall" -> row(id, "activity.eclipseTool", dynamicToolText(item), complete);
            case "mcpToolCall" -> {
                boolean context = isContextModeMcp(item) || (id != null && contextModeMcpItems.contains(id));
                if (complete && id != null) contextModeMcpItems.remove(id);
                if (context) {
                    if (!complete && id != null) addBounded(contextModeMcpItems, id, MAX_CONTEXT_MODE_ITEMS);
                    String status = JsonValues.string(item.get("status"));
                    updateContextModeActivity(id, item, !complete ? UiMessages.text("activity.contextModeRunning")
                            : status == null || status.isBlank() ? UiMessages.text("activity.contextModeCompleted") : status);
                } else {
                    row(id, "activity.mcp", mcpToolText(item), complete);
                }
            }
            default -> row(id, "activity.system", genericActivityText(type, item), complete);
            }
        }

        private void row(String id, String key, String value, boolean complete) {
            String label = UiMessages.text(key);
            if (complete) tracker.complete(activitySectionId(id, label), label, value);
            else tracker.begin(activitySectionId(id, label), label, value);
        }

        private void updateContextModeActivity(String id, Map<String, Object> item, String status) {
            String safeId = id == null || id.isBlank()
                    ? "context-mode:" + mcpToolName(item)
                    : id;
            String summary;
            String detail;
            synchronized (contextModeActivityLock) {
                contextModeCalls.put(safeId, new ContextModeCall(
                        mcpToolName(item),
                        status == null || status.isBlank() ? "unknown" : status,
                        mcpToolText(item)));
                while (contextModeCalls.size() > 32) {
                    String oldest = contextModeCalls.keySet().iterator().next();
                    contextModeCalls.remove(oldest);
                }
                ContextModeCall latest = contextModeCalls.get(safeId);
                summary = UiMessages.text("activity.contextModeSummary",
                        contextModeCalls.size(), latest.tool(), latest.status());
                detail = contextModeDetails(contextModeCalls);
            }
            tracker.replaceWithSummary("context-mode:summary",
                    UiMessages.text("activity.contextMode"), summary, detail);
        }

        private void clearContextModeActivity() {
            synchronized (contextModeActivityLock) {
                contextModeCalls.clear();
            }
        }

    }

    private static String contextModeDetails(Map<String, ContextModeCall> calls) {
        ActivityTextBuilder text = new ActivityTextBuilder();
        int index = 0;
        for (ContextModeCall call : calls.values()) {
            text.line("### " + (++index) + ". " + call.tool() + " — " + call.status());
            text.line(call.detail());
        }
        return text.value();
    }

    private static String dynamicToolText(Map<String, Object> item) {
        StringBuilder title = new StringBuilder("Tool");
        String namespace = JsonValues.string(item.get("namespace"));
        String tool = JsonValues.string(item.get("tool"));
        if (namespace != null && !namespace.isBlank()) {
            title.append(' ').append(namespace);
        }
        if (tool != null && !tool.isBlank()) {
            title.append('/').append(tool);
        }
        ActivityTextBuilder text = new ActivityTextBuilder();
        text.line(title.toString());
        text.detail("Status", item.get("status"));
        text.detail("Output", JsonValues.first(item, "contentItems", "content"));
        text.detail("Error", item.get("error"));
        text.detail("Duration", JsonValues.first(item, "durationMs", "duration"));
        return text.value();
    }

    private static String genericActivityText(String type, Map<String, Object> item) {
        String label = type == null || type.isBlank() ? "Activity" : type;
        ActivityTextBuilder text = new ActivityTextBuilder();
        text.line(label);
        int appended = 0;
        for (Map.Entry<String, Object> entry : item.entrySet()) {
            if ("id".equals(entry.getKey()) || "type".equals(entry.getKey())) {
                continue;
            }
            if (appended++ >= ACTIVITY_COLLECTION_ENTRIES) {
                text.line("… additional fields omitted");
                break;
            }
            text.detail(entry.getKey(), entry.getValue());
        }
        return text.value();
    }

    private static String compactActivityValue(Object value) {
        StringBuilder output = new StringBuilder(ACTIVITY_VALUE_CHARS);
        appendActivityValue(output, value, 0);
        if (output.length() > ACTIVITY_VALUE_CHARS) {
            return output.substring(0, ACTIVITY_VALUE_CHARS - 1) + "…";
        }
        return output.toString();
    }

    private static void appendActivityValue(StringBuilder output, Object value, int depth) {
        if (value == null || output.length() >= ACTIVITY_VALUE_CHARS) {
            return;
        }
        if (value instanceof CharSequence sequence) {
            int remaining = ACTIVITY_VALUE_CHARS - output.length();
            int length = Math.min(sequence.length(), remaining);
            output.append(sequence, 0, length);
            if (length < sequence.length() && output.length() < ACTIVITY_VALUE_CHARS) {
                output.append('…');
            }
            return;
        }
        if (value instanceof Number || value instanceof Boolean || value instanceof Enum<?>) {
            output.append(value);
            return;
        }
        if (depth >= 2) {
            output.append(value.getClass().getSimpleName());
            return;
        }
        if (value instanceof Map<?, ?> map) {
            output.append('{');
            int index = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (index >= ACTIVITY_COLLECTION_ENTRIES || output.length() >= ACTIVITY_VALUE_CHARS) {
                    output.append('…');
                    break;
                }
                if (index++ > 0) {
                    output.append(", ");
                }
                appendActivityValue(output, entry.getKey(), depth + 1);
                output.append('=');
                appendActivityValue(output, entry.getValue(), depth + 1);
            }
            output.append('}');
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            output.append('[');
            int index = 0;
            for (Object entry : iterable) {
                if (index >= ACTIVITY_COLLECTION_ENTRIES || output.length() >= ACTIVITY_VALUE_CHARS) {
                    output.append('…');
                    break;
                }
                if (index++ > 0) {
                    output.append(", ");
                }
                appendActivityValue(output, entry, depth + 1);
            }
            output.append(']');
            return;
        }
        if (value.getClass().isArray()) {
            output.append('[');
            int sourceLength = Array.getLength(value);
            int length = Math.min(sourceLength, ACTIVITY_COLLECTION_ENTRIES);
            for (int index = 0; index < length; index++) {
                if (index > 0) {
                    output.append(", ");
                }
                appendActivityValue(output, Array.get(value, index), depth + 1);
            }
            if (sourceLength > length) {
                output.append('…');
            }
            output.append(']');
            return;
        }
        output.append(value.getClass().getSimpleName());
    }

    private record ContextModeCall(String tool, String status, String detail) {
        private ContextModeCall {
            tool = tool == null || tool.isBlank() ? "context-mode" : tool.strip();
            status = status == null || status.isBlank() ? "unknown" : status.strip();
            detail = detail == null ? "" : detail.strip();
        }
    }

    private static final class ActivityTextBuilder {
        private final BoundedTextAccumulator text = new BoundedTextAccumulator(
                ACTIVITY_TEXT_HEAD_CHARS, ACTIVITY_TEXT_TAIL_CHARS);
        private boolean empty = true;

        private void line(String value) {
            if (value == null || value.isBlank()) {
                return;
            }
            if (!empty) {
                text.append("\n");
            }
            text.append(value);
            empty = false;
        }

        private void detail(String label, Object value) {
            String compact = compactActivityValue(value);
            if (compact.isBlank()) {
                return;
            }
            line((label == null || label.isBlank() ? "Detail" : label) + ": " + compact);
        }

        private boolean isEmpty() {
            return empty;
        }

        private boolean canAcceptMore() {
            return text.totalLength() < ACTIVITY_TEXT_HEAD_CHARS + ACTIVITY_TEXT_TAIL_CHARS;
        }

        private String value() {
            long omitted = text.omittedLength();
            String marker = omitted <= 0L
                    ? ""
                    : "\n\n... " + omitted + " characters omitted ...\n\n";
            return text.value(marker);
        }
    }

    private void installModeToolTip() {
        if (modeCombo == null || modeCombo.isDisposed()) {
            return;
        }
        modeToolTip = new ToolTip(modeCombo.getShell(), SWT.BALLOON | SWT.ICON_INFORMATION);
        modeToolTip.setAutoHide(false);
        modeToolTipMouseFilter = event -> {
            if (modeCombo == null || modeCombo.isDisposed() || event.display == null) {
                hideModeToolTip();
                return;
            }
            Point cursor = event.display.getCursorLocation();
            Rectangle bounds = modeCombo.getBounds();
            Point origin = modeCombo.getParent().toDisplay(bounds.x, bounds.y);
            Rectangle displayBounds = new Rectangle(origin.x, origin.y, bounds.width, bounds.height);
            boolean inside = displayBounds.contains(cursor);
            if (inside && !modeToolTipPointerInside) {
                modeToolTipPointerInside = true;
                showModeToolTip(displayBounds);
            } else if (!inside && modeToolTipPointerInside) {
                modeToolTipPointerInside = false;
                hideModeToolTip();
            }
        };
        modeCombo.getDisplay().addFilter(SWT.MouseMove, modeToolTipMouseFilter);
        modeCombo.addListener(SWT.Dispose, event -> uninstallModeToolTip());
    }

    private void showModeToolTip(Rectangle displayBounds) {
        if (modeToolTip == null || modeToolTip.isDisposed()) {
            return;
        }
        modeToolTip.setText(UiMessages.text("view.mode.tooltip.title"));
        modeToolTip.setMessage(UiMessages.text("view.mode.tooltip"));
        modeToolTip.setLocation(displayBounds.x, displayBounds.y + displayBounds.height + 2);
        modeToolTip.setVisible(true);
    }

    private void hideModeToolTip() {
        if (modeToolTip != null && !modeToolTip.isDisposed()) {
            modeToolTip.setVisible(false);
        }
    }

    private void uninstallModeToolTip() {
        if (modeToolTipMouseFilter != null) {
            Display display = uiDisplay;
            if (display != null && !display.isDisposed()) {
                display.removeFilter(SWT.MouseMove, modeToolTipMouseFilter);
            }
            modeToolTipMouseFilter = null;
        }
        if (modeToolTip != null && !modeToolTip.isDisposed()) {
            modeToolTip.dispose();
        }
        modeToolTip = null;
        modeToolTipPointerInside = false;
    }

    private void applyLanguage() {
        if (rootControl == null || rootControl.isDisposed()) {
            return;
        }
        UiMessages.refreshTree(rootControl);
        if (webTranscript != null) webTranscript.languageChanged();
        updateChangedFilesButton();
        if (showChangedFilesAction != null) {
            showChangedFilesAction.setText(UiMessages.text("view.changedFiles.show"));
        }
        int modeIndex = modeCombo == null ? 0 : Math.max(0, modeCombo.getSelectionIndex());
        if (modeCombo != null && !modeCombo.isDisposed()) {
            modeCombo.setItems(modeItems());
            modeCombo.select(AgentMode.fromIndex(modeIndex).index());
            modeCombo.setToolTipText(UiMessages.text("view.mode.tooltip"));
        }
        if (effortCombo != null && !effortCombo.isDisposed() && effortCombo.getItemCount() > 0
                && effortCombo.getSelectionIndex() == 0) {
            effortCombo.setItem(0, UiMessages.text("view.effort.default"));
        }
        setHistoryFilterItems();
        if (historyTable != null && !historyTable.isDisposed() && historyTable.getColumnCount() >= 3) {
            historyTable.getColumn(0).setText(UiMessages.text("view.history.thread"));
            historyTable.getColumn(1).setText(UiMessages.text("view.history.model"));
            historyTable.getColumn(2).setText(UiMessages.text("view.history.updated"));
        }
        if (changedFilesTable != null && !changedFilesTable.isDisposed()
                && changedFilesTable.getColumnCount() >= 2) {
            changedFilesTable.getColumn(0).setText(UiMessages.text("view.changedFiles.state"));
            changedFilesTable.getColumn(1).setText(UiMessages.text("view.changedFiles.path"));
        }
        if (historyToggleButton != null && !historyToggleButton.isDisposed()) {
            historyToggleButton.setText(isThreadHistoryVisible()
                    ? UiMessages.text("view.history.hide")
                    : UiMessages.text("view.history.show"));
        }
        updateAccountButton();
        AccountReadResult currentAccount = account == null ? AccountReadResult.empty() : account;
        updateRateLimitLabels(currentAccount.account() == null
                ? UiMessages.text("view.rateLimit.signIn")
                : null);
        hideModeToolTip();
        rootControl.layout(true, true);
    }

    /**
     * Applies the Codex UI font size (Preferences > MC-Chappy) to every control except
     * the transcript, which keeps the conversation font, and then re-derives each
     * size that depends on text metrics.
     */
    private void applyUiFont() {
        if (rootControl == null || rootControl.isDisposed()) {
            return;
        }
        Font font = uiFont(CodexPlugin.requireDefault().getPreferenceStore()
                .getInt(PreferenceConstants.UI_FONT_SIZE));
        if (rootControl instanceof Composite root) {
            for (Control child : root.getChildren()) {
                applyFontTree(child, font);
            }
        }
        GridData promptData = (GridData) prompt.getLayoutData();
        promptData.heightHint = prompt.computeTrim(0, 0, 0, prompt.getLineHeight() * PROMPT_LINES).height;
        GridData slashData = (GridData) slashCommandList.getLayoutData();
        slashData.heightHint = slashSuggestions.isEmpty() ? 0 : slashVisibleRows() * slashRowHeight() + 2;
        slashCommandList.redraw();
        resizeAuxiliaryTable(attachmentsTable);
        resizeAuxiliaryTable(changedFilesTable);
        fitHistoryColumns();
        fitChangedFilesColumns();
        rootControl.layout(true, true);
    }

    /** Returns null for the Eclipse default, letting each control use its native font. */
    private static Font uiFont(int height) {
        if (height <= 0) {
            return null;
        }
        String key = UI_FONT_REGISTRY_PREFIX + height;
        var registry = JFaceResources.getFontRegistry();
        if (!registry.hasValueFor(key)) {
            FontData[] data = JFaceResources.getDefaultFont().getFontData();
            for (FontData item : data) {
                item.setHeight(height);
            }
            registry.put(key, data);
        }
        return registry.get(key);
    }

    private void applyFontTree(Control control, Font font) {
        if (control == null || control.isDisposed()) {
            return;
        }
        if (control == transcript) {
            return; // The conversation font is managed by ChatTranscriptRenderer.
        }
        control.setFont(font);
        if (control instanceof Composite composite) {
            for (Control child : composite.getChildren()) {
                applyFontTree(child, font);
            }
        }
    }

    private static int averageCharWidth(Control control) {
        GC gc = new GC(control);
        try {
            return Math.max(1, gc.textExtent("0123456789").x / 10);
        } finally {
            gc.dispose();
        }
    }

    private String extractDelta(Map<String, Object> params) {
        Object delta = params.get("delta");
        if (delta instanceof String text) {
            return text;
        }
        if (delta instanceof Map<?, ?> map) {
            Object text = map.get("text");
            return text == null ? "" : String.valueOf(text);
        }
        return delta == null ? "" : String.valueOf(delta);
    }

    private String validateEclipseToolScope(
            String tool, Map<String, Object> arguments, ProjectScope projectScope) {
        if (projectScope == null || projectScope.workspaceRoot() == null) {
            return "The Eclipse workspace directory is unavailable.";
        }
        boolean readOnlyTool = EclipseDynamicTools.INSPECT_DEPENDENCIES.equals(tool)
                || EclipseDynamicTools.GET_PROBLEMS.equals(tool);
        if (!readOnlyTool && projectScope.projects().isEmpty()) {
            return "No working projects are selected for this modifying Eclipse tool.";
        }
        String rawPath = JsonValues.string(arguments == null ? null : arguments.get("path"));
        if (rawPath == null || rawPath.isBlank()) {
            if (EclipseDynamicTools.GET_PROBLEMS.equals(tool)) {
                return "The Problems tool requires an Eclipse project, directory, or file path.";
            }
            return "The Eclipse tool request did not include a path.";
        }
        Path path = resolveScopedToolPath(rawPath, projectScope.workspaceRoot());
        if (path == null) {
            return "Unable to resolve Eclipse tool path: " + rawPath;
        }
        if (readOnlyTool) {
            if (!projectScope.allowsRead(path)) {
                return "Eclipse tool read access is outside the permitted read scope: " + rawPath;
            }
        } else if (!projectScope.allowsWrite(path)) {
            return "Eclipse tool write access is outside the selected working projects: " + rawPath;
        }
        if (EclipseDynamicTools.CLEAN_PROJECT_BUILD.equals(tool)
                && projectScope.projects().stream().noneMatch(project -> project.path().equals(path))) {
            return "The clean build tool requires the root path of one selected Eclipse project: " + rawPath;
        }
        return null;
    }

    private static Path resolveScopedToolPath(String value, Path workspaceRoot) {
        try {
            var member = ResourcesPlugin.getWorkspace().getRoot()
                    .findMember(new org.eclipse.core.runtime.Path(value));
            if (member != null && member.getLocationURI() != null
                    && "file".equalsIgnoreCase(member.getLocationURI().getScheme())) {
                return Path.of(member.getLocationURI()).toAbsolutePath().normalize();
            }
        } catch (RuntimeException ignored) {
            // Fall back to native path resolution.
        }
        try {
            Path path = Path.of(value);
            if (!path.isAbsolute() && workspaceRoot != null) {
                path = workspaceRoot.resolve(path);
            }
            return path.toAbsolutePath().normalize();
        } catch (RuntimeException ignored) {
            return null;
        }
    }


    private static boolean commandCwdWithinScope(
            Map<String, Object> params, ProjectScope projectScope) {
        if (projectScope == null || projectScope.workspaceRoot() == null) {
            return false;
        }
        String rawCwd = JsonValues.string(params == null ? null : params.get("cwd"));
        if (rawCwd == null || rawCwd.isBlank() || rawCwd.length() > 4_096) {
            return false;
        }
        Path cwd = resolveScopedToolPath(rawCwd, projectScope.workspaceRoot());
        return cwd != null && projectScope.allowsRead(cwd);
    }

    private static <V> void putBounded(ConcurrentHashMap<String, V> values, String key, V value, int limit) {
        if (values == null || key == null || limit < 1) {
            return;
        }
        synchronized (values) {
            if (!values.containsKey(key) && values.size() >= limit) {
                var iterator = values.keySet().iterator();
                if (iterator.hasNext()) {
                    values.remove(iterator.next());
                }
            }
            values.put(key, value);
        }
    }

    private static void addBounded(Set<String> values, String value, int limit) {
        if (values == null || value == null || limit < 1) {
            return;
        }
        synchronized (values) {
            if (!values.contains(value) && values.size() >= limit) {
                var iterator = values.iterator();
                if (iterator.hasNext()) {
                    values.remove(iterator.next());
                }
            }
            values.add(value);
        }
    }

    private static String boundedOneLine(String value, int limit) {
        String source = value == null ? "" : value;
        StringBuilder output = new StringBuilder(Math.min(source.length(), limit));
        for (int index = 0; index < source.length() && output.length() < limit; index++) {
            char current = source.charAt(index);
            output.append(Character.isISOControl(current) ? ' ' : current);
        }
        String result = output.toString().replaceAll("\\s+", " ").strip();
        if (source.length() <= limit || result.isEmpty()) return result;
        int end = result.length() - 1;
        // An ellipsis may replace both UTF-16 units of the last character, not just its low surrogate.
        if (end > 0 && Character.isHighSurrogate(result.charAt(end - 1))) end--;
        return result.substring(0, end) + "…";
    }

    private static boolean requestsOutOfScopePermissions(
            Map<String, Object> params, ProjectScope projectScope) {
        if (projectScope == null || projectScope.workspaceRoot() == null) {
            return true;
        }
        Map<String, Object> additional = JsonValues.object(
                params == null ? null : params.get("additionalPermissions"));
        Map<String, Object> fileSystem = JsonValues.object(additional.get("fileSystem"));
        int pathCount = 0;
        for (String access : List.of("read", "write")) {
            for (Object value : JsonValues.array(fileSystem.get(access))) {
                if (++pathCount > MAX_ADDITIONAL_PERMISSION_PATHS) {
                    return true;
                }
                String rawPath = JsonValues.string(value);
                if (rawPath == null || rawPath.isBlank() || rawPath.length() > 4_096) {
                    return true;
                }
                Path path = resolveScopedToolPath(rawPath, projectScope.workspaceRoot());
                boolean allowed = "read".equals(access)
                        ? projectScope.allowsRead(path)
                        : projectScope.allowsWrite(path);
                if (path == null || !allowed) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Records which approval requests reach the user, to find prompts that the
     * sandbox should have made unnecessary (for example on Windows). Logs only
     * the executable name and counts, never the complete command or file paths
     * of additional permissions.
     */
    private static void logApprovalRequest(ServerRequest request, ProjectScope scope, String outcome) {
        if (request == null) return;
        ApprovalSummary summary = ApprovalSummary.command(request.params(),
                scope == null ? null : scope.workspaceRoot());
        String program = summary.program();
        int space = program.indexOf(' ');
        CodexPlugin.logInfo("Codex approval request: method=" + boundedOneLine(request.method(), 128)
                + ", outcome=" + outcome
                + ", executable=" + (space < 0 ? program : program.substring(0, space))
                + ", cwd=" + summary.location()
                + ", extraRead=" + summary.extraReads().size()
                + ", extraWrite=" + summary.extraWrites().size()
                + ", network=" + summary.network()
                + ", reason=" + summary.reason());
    }

    private ProjectScope approvalProjectScope() {
        CodexTurnCoordinator.Run run = selectedRun;
        return run != null && run.busy() ? run.submission().scope() : currentProjectScope();
    }

    @Override
    public CompletableFuture<Object> onServerRequest(ServerRequest request) {
        return processServerRequest(request, null, null);
    }

    private CompletableFuture<Object> processServerRequest(ServerRequest request,
            CodexTurnCoordinator.Run ownerRun, Runnable onUnavailable) {
        if (request == null) {
            return CompletableFuture.completedFuture(Map.of("decision", "decline"));
        }
        // Standalone App Server metadata connections have no owning turn.
        // Never assign their tool/file/command requests the current View's
        // mutable Working Projects selection, especially during parallel runs.
        if (ownerRun == null) {
            if ("item/tool/call".equals(request.method())) {
                return CompletableFuture.completedFuture(dynamicToolFailure(
                        "No active Codex turn owns this Eclipse tool request"));
            }
            if (WorkspaceReadTools.handles(request)) {
                return CompletableFuture.completedFuture(Map.of(
                        "error", "No active Codex turn owns this workspace read request"));
            }
            if ("item/fileChange/requestApproval".equals(request.method())
                    || "item/commandExecution/requestApproval".equals(request.method())) {
                return CompletableFuture.completedFuture(Map.of("decision", "decline"));
            }
        }
        Map<String, Object> automaticResponse = TrustedToolApprovals.automaticResponse(request);
        if (automaticResponse != null) {
            return CompletableFuture.completedFuture(automaticResponse);
        }
        if ("item/commandExecution/requestApproval".equals(request.method())) {
            ProjectScope commandScope = ownerRun != null ? ownerRun.submission().scope() : approvalProjectScope();
            Map<String, Object> safeReadApproval = WorkspaceReadCommandApprovals.automaticResponse(
                    request, commandScope);
            if (safeReadApproval != null) {
                logApprovalRequest(request, commandScope, "auto:read-only-search");
                systemAsync("Command", "Allowed one strictly read-only workspace filename search without a dialog");
                return CompletableFuture.completedFuture(safeReadApproval);
            }
        }
        if (WorkspaceReadTools.handles(request)) {
            ProjectScope scope = ownerRun != null ? ownerRun.submission().scope() : approvalProjectScope();
            String tool = JsonValues.string(request.params().get("tool"));
            Map<String, Object> arguments = JsonValues.object(request.params().get("arguments"));
            return CompletableFuture.supplyAsync(() -> WorkspaceReadTools.execute(
                    scope, tool, arguments, FileChangeSupport::workspaceCharset, FileChangeSupport::explicitWorkspaceCharset));
        }
        if (WorkspaceEditTools.handles(request)) {
            ProjectScope scope = ownerRun != null ? ownerRun.submission().scope() : approvalProjectScope();
            String tool = JsonValues.string(request.params().get("tool"));
            Map<String, Object> arguments = JsonValues.object(request.params().get("arguments"));
            return CompletableFuture.supplyAsync(() -> WorkspaceEditTools.execute(
                    scope, tool, arguments, FileChangeSupport::workspaceCharset, FileChangeSupport::explicitWorkspaceCharset));
        }
        if (SvnToolCalls.handles(request) && ownerRun != null) {
            return SvnToolCalls.handle(ownerRun.submission().scope(), ownerRun.submission().svnCommitAllowed(),
                    ownerRun.svnCalls, request);
        }
        if ("item/permissions/requestApproval".equals(request.method())) {
            logApprovalRequest(request, ownerRun != null ? ownerRun.submission().scope() : approvalProjectScope(),
                    "declined:additional-permissions");
            systemAsync("Permissions",
                    "Declined additional permissions outside the fixed Working projects scope");
            return CompletableFuture.completedFuture(Map.of("permissions", Map.of()));
        }
        if ("item/tool/call".equals(request.method())) {
            String namespace = boundedOneLine(
                    JsonValues.string(request.params().get("namespace")), 256);
            String tool = boundedOneLine(
                    JsonValues.string(request.params().get("tool")), 256);
            Map<String, Object> arguments = JsonValues.object(request.params().get("arguments"));
            systemAsync("Eclipse tool", (tool == null ? "unknown" : tool) + " started");
            EclipseToolSupport executor = eclipseTools;
            if (executor == null) {
                return CompletableFuture.completedFuture(dynamicToolFailure("Eclipse tool provider is not initialized"));
            }
            if (!EclipseToolRegistry.NAMESPACE.equals(namespace)) {
                return CompletableFuture.completedFuture(dynamicToolFailure(
                        "Unknown Eclipse tool namespace: " + namespace));
            }
            if (!EclipseToolRegistry.isEnabled(CodexPlugin.requireDefault().getPreferenceStore(), tool)) {
                return CompletableFuture.completedFuture(dynamicToolFailure(
                        "Eclipse tool is not enabled in Preferences: " + EclipseToolRegistry.displayName(tool)));
            }
            if (!executor.availableTools().contains(tool)) {
                return CompletableFuture.completedFuture(dynamicToolFailure(
                        "Eclipse tool is unavailable in this installation: " + EclipseToolRegistry.displayName(tool)
                                + ". " + executor.availabilityMessage()));
            }
            // The submitting thread owns the scope, NOT whichever thread the
            // user happened to select while this request was in flight.
            ProjectScope projectScope = ownerRun == null
                    ? approvalProjectScope() : ownerRun.submission().scope();
            String scopeError = validateEclipseToolScope(tool, arguments, projectScope);
            if (scopeError != null) {
                return CompletableFuture.completedFuture(dynamicToolFailure(scopeError));
            }
            Map<String, Object> scopedArguments = new java.util.LinkedHashMap<>(arguments);
            scopedArguments.put("__codexWorkspaceRoot", projectScope.workspaceRoot().toString());
            scopedArguments.put("__codexAllowOutsideWorkspaceReads",
                    projectScope.allowOutsideWorkspaceReads());
            String toolPathValue = JsonValues.string(arguments.get("path"));
            Path resolvedToolPath = resolveScopedToolPath(toolPathValue, projectScope.workspaceRoot());
            scopedArguments.put("__codexPathWritable", projectScope.allowsWrite(resolvedToolPath));
            return executor.execute(namespace, tool, java.util.Collections.unmodifiableMap(scopedArguments), projectScope.workspaceRoot())
                    .whenComplete((response, error) -> {
                        if (error == null) {
                            systemAsync("Eclipse tool",
                                    (tool == null ? "unknown" : tool) + " completed");
                        } else {
                            systemAsync("Eclipse tool",
                                    (tool == null ? "unknown" : tool) + " failed: " + safeMessage(error));
                        }
                    });
        }
        CompletableFuture<Object> result = new CompletableFuture<>();
        Map<String, Object> unavailableResponse = RequestUserInputSupport.handles(request.method())
                ? RequestUserInputSupport.emptyResponse()
                : Map.of("decision", "decline");
        ui(() -> {
            if (ownerRun != null && !ownerRun.busy()) {
                result.complete(unavailableResponse);
                return;
            }
            if (RequestUserInputSupport.handles(request.method())) {
                try {
                    RequestUserInputSupport.Request inputRequest = RequestUserInputSupport.parse(request.params());
                    showInlineUserInput(inputRequest, result, requestIdKey(request.id()),
                            ownerRun, request);
                } catch (RuntimeException error) {
                    CodexPlugin.logError("Unable to render Codex input request", error);
                    setStatus(UiMessages.text("requestInput.errorMessage", safeMessage(error)));
                    result.complete(RequestUserInputSupport.emptyResponse());
                }
            } else if ("item/fileChange/requestApproval".equals(request.method())) {
                if (ownerRun != null) {
                    Map<String, Object> authoritative = ownerRun.approvalFileItem(itemId(request.params()));
                    if (authoritative != null) fileChanges.acceptItem(authoritative);
                }
                ChangeSet set = fileChanges.forApproval(request.params());
                Path cwd = fileChanges.cwd(set.threadId(), ownerRun == null ? currentCwd : ownerRun.submission().cwd());
                ProjectScope projectScope = ownerRun == null ? approvalProjectScope() : ownerRun.submission().scope();
                String grantRoot = JsonValues.string(request.params().get("grantRoot"));
                Path grantPath = grantRoot == null ? null
                        : resolveScopedToolPath(grantRoot, projectScope.workspaceRoot());
                List<Path> changedPaths = set.resolvedPaths(cwd);
                if (changedPaths.isEmpty()
                        || !projectScope.allowsAllWrites(changedPaths)
                        || (grantRoot != null
                                && (grantPath == null || !projectScope.allowsWrite(grantPath)))) {
                    logApprovalRequest(request, projectScope, "declined:out-of-scope");
                    systemAsync("Files", "Declined a file change outside the selected working projects");
                    result.complete(Map.of("decision", "decline"));
                    return;
                }
                if (!CodexPlugin.requireDefault().getPreferenceStore()
                        .getBoolean(PreferenceConstants.CONFIRM_IN_SCOPE_FILE_CHANGES)) {
                    // Every path (and any grant root) is inside the selected Working
                    // projects, which the permission profile already makes writable.
                    // Codex still asks on Windows; answering once never widens scope.
                    logApprovalRequest(request, projectScope, "auto:in-scope-file-change");
                    systemAsync("Files", "Allowed a file change inside the selected working projects without a dialog");
                    result.complete(Map.of("decision", "accept"));
                    return;
                }
                FileChangeApprovalDialog dialog = new FileChangeApprovalDialog(getSite().getShell(), set, cwd);
                dialog.open();
                logApprovalRequest(request, projectScope, "user:" + dialog.decision());
                result.complete(Map.of("decision", dialog.decision()));
            } else if ("item/commandExecution/requestApproval".equals(request.method())) {
                ProjectScope projectScope = ownerRun == null ? approvalProjectScope() : ownerRun.submission().scope();
                if (!commandCwdWithinScope(request.params(), projectScope)
                        || requestsOutOfScopePermissions(request.params(), projectScope)) {
                    logApprovalRequest(request, projectScope, "declined:out-of-scope");
                    systemAsync("Command",
                            "Declined command permissions outside the selected working projects");
                    result.complete(Map.of("decision", "decline"));
                    return;
                }
                CommandApprovalDialog dialog = new CommandApprovalDialog(getSite().getShell(), request.params(),
                        projectScope.workspaceRoot());
                dialog.open();
                logApprovalRequest(request, projectScope, "user:" + dialog.decision());
                result.complete(Map.of("decision", dialog.decision()));
            } else {
                systemAsync("Approval", "Declined unsupported server request: "
                        + boundedOneLine(request.method(), 256));
                result.complete(Map.of("decision", "decline"));
            }
        }, onUnavailable == null ? () -> result.complete(unavailableResponse) : onUnavailable);
        return result;
    }

    @Override
    public void onStatus(String value) {
        // Browser/account transport diagnostics are not this worker's state.
        if (notificationEpoch.get() == null && selectedRun != null && selectedRun.busy()) return;
        if (turnPresentationActive && value != null && !value.isBlank()) {
            activityReplace("transport:status", UiMessages.text("activity.system"), value);
        }
        scheduleStatusUpdate(value);
    }

    private void scheduleStatusUpdate(String value) {
        int generation;
        synchronized (pendingStatusLock) {
            pendingStatusValue = value;
            if (statusFlushScheduled) {
                return;
            }
            statusFlushScheduled = true;
            generation = statusFlushGeneration;
        }
        uiTimer(STATUS_UPDATE_INTERVAL_MILLIS,
                () -> flushScheduledStatusUpdate(generation),
                () -> cancelScheduledStatusFlush(generation));
    }

    private void flushScheduledStatusUpdate(int generation) {
        String value;
        synchronized (pendingStatusLock) {
            if (generation != statusFlushGeneration) {
                return;
            }
            value = pendingStatusValue;
            pendingStatusValue = null;
            statusFlushScheduled = false;
        }
        if (transcript != null && !transcript.isDisposed()) {
            setStatus(value);
        }
    }

    private void cancelScheduledStatusFlush(int generation) {
        synchronized (pendingStatusLock) {
            if (generation != statusFlushGeneration) return;
            pendingStatusValue = null;
            statusFlushScheduled = false;
            statusFlushGeneration++;
        }
    }

    private void clearPendingStatusUpdate() {
        synchronized (pendingStatusLock) {
            pendingStatusValue = null;
            statusFlushScheduled = false;
            statusFlushGeneration++;
        }
    }

    @Override
    public void onError(String message, Throwable error) {
        if (turnPresentationActive) {
            activityEvent(UiMessages.text("activity.error"),
                    (message == null ? "Codex error" : message) + ": " + safeMessage(error));
        }
        ui(() -> showError(message, error));
    }

    private void updateAccountButton() {
        if (accountButton == null || accountButton.isDisposed()) {
            return;
        }
        AccountReadResult current = account == null ? AccountReadResult.empty() : account;
        accountButton.setText(UiMessages.text("view.account"));
        String tooltip;
        if (current.account() == null || current.account().type() == null) {
            tooltip = current.requiresOpenaiAuth()
                    ? UiMessages.text("view.account.notSignedIn")
                    : UiMessages.text("view.account.notRequired");
        } else if (current.account().email() != null) {
            tooltip = current.account().email() + " (" + current.account().type() + ")";
        } else {
            tooltip = UiMessages.text("view.account.signedInWith", current.account().type());
        }
        accountButton.setToolTipText(tooltip);
        updateConnectButtonVisibility();
    }

    /**
     * The toolbar Connect button is only a recovery action. While connected with
     * a signed-in account it is hidden (the preference page keeps Connect/Refresh).
     */
    private void updateConnectButtonVisibility() {
        if (connectButton == null || connectButton.isDisposed()) {
            return;
        }
        CodexUiService current = service;
        boolean signedIn = account != null && account.account() != null && account.account().type() != null;
        boolean hide = signedIn && current != null && current.isConnected();
        if (connectButton.getVisible() == !hide) {
            return;
        }
        connectButton.setVisible(!hide);
        if (connectButton.getLayoutData() instanceof RowData data) {
            data.exclude = hide;
        }
        connectButton.getParent().requestLayout();
    }

    private void updateRateLimitLabels(String unavailableReason) {
        if (fiveHourGauge == null || fiveHourGauge.isDisposed()) {
            return;
        }
        var snapshot = rateLimits.rateLimits();
        RateLimitWindow fiveHour = RateLimitSupport.fiveHourWindow(snapshot);
        RateLimitWindow weekly = RateLimitSupport.weeklyWindow(snapshot);

        fiveHourRemainingPercent = fiveHour == null ? null : RateLimitSupport.remainingPercent(fiveHour);
        fiveHourGauge.setToolTipText(fiveHourTooltip(fiveHour, unavailableReason));
        fiveHourGauge.redraw();

        updateWeeklyLimitLabel(weekly);
        weeklyLimitLabel.requestLayout();
    }

    private void updateWeeklyLimitLabel(RateLimitWindow weekly) {
        if (weeklyLimitLabel == null || weeklyLimitLabel.isDisposed()) {
            return;
        }
        if (weekly == null || RateLimitSupport.remainingPercent(weekly) >= WEEKLY_WARNING_REMAINING_PERCENT) {
            showInToolbar(weeklyLimitLabel, false);
            return;
        }
        int remaining = RateLimitSupport.remainingPercent(weekly);
        weeklyLimitLabel.setText(UiMessages.text("view.weekly.value", remaining, resetShortText(weekly)));
        weeklyLimitLabel.setToolTipText(usageStatus(rateLimitDetails("view.weekly.tooltip.title", weekly)));
        showInToolbar(weeklyLimitLabel, true);
    }

    private String fiveHourTooltip(RateLimitWindow window, String unavailableReason) {
        StringBuilder tooltip = new StringBuilder();
        if (window == null) {
            tooltip.append(UiMessages.text("view.fiveHour.tooltip.title"))
                    .append('\n').append(unavailableReason == null || unavailableReason.isBlank()
                            ? UiMessages.text("view.fiveHour.unavailable")
                            : unavailableReason);
        } else {
            tooltip.append(rateLimitDetails("view.fiveHour.tooltip.title", window));
        }
        return usageStatus(tooltip.toString()) + "\n" + UiMessages.text("view.rateLimit.refreshHint");
    }

    private String usageStatus(String details) {
        if (rateLimitsUpdated != null) {
            details += "\n" + UiMessages.text("view.rateLimit.updated", RATE_LIMIT_UPDATED.format(rateLimitsUpdated));
        }
        if (rateLimitsRead != null) return details + "\n" + UiMessages.text("view.rateLimit.refreshing");
        if (rateLimitsFailed) return details + "\n" + UiMessages.text("view.rateLimit.failed");
        return details;
    }

    private String rateLimitDetails(String titleKey, RateLimitWindow window) {
        int used = RateLimitSupport.usedPercent(window);
        int remaining = RateLimitSupport.remainingPercent(window);
        Instant reset = window.resetsAt() > 0 ? Instant.ofEpochSecond(window.resetsAt()) : null;
        StringBuilder tooltip = new StringBuilder(UiMessages.text(titleKey))
                .append('\n').append(UiMessages.text("view.rateLimit.tooltip.used", used))
                .append('\n').append(UiMessages.text("view.rateLimit.tooltip.remaining", remaining));
        if (reset != null) {
            tooltip.append('\n').append(UiMessages.text("view.rateLimit.tooltip.resets",
                    RATE_LIMIT_RESET_FULL.format(reset)));
        }
        return tooltip.toString();
    }

    private String resetShortText(RateLimitWindow window) {
        return window.resetsAt() > 0
                ? " · " + RATE_LIMIT_RESET.format(Instant.ofEpochSecond(window.resetsAt()))
                : "";
    }

    private String rateLimitStatusText() {
        var snapshot = rateLimits == null ? null : rateLimits.rateLimits();
        RateLimitWindow fiveHour = RateLimitSupport.fiveHourWindow(snapshot);
        RateLimitWindow weekly = RateLimitSupport.weeklyWindow(snapshot);
        String fiveHourText = fiveHour == null
                ? UiMessages.text("view.fiveHour.na")
                : UiMessages.text("view.fiveHour.value", RateLimitSupport.remainingPercent(fiveHour));
        String weeklyText = weekly == null
                ? UiMessages.text("view.weekly.na")
                : UiMessages.text("view.weekly.value", RateLimitSupport.remainingPercent(weekly),
                        resetShortText(weekly));
        return fiveHourText + "\n" + weeklyText;
    }

    /** Horizontal bar: remaining share fills from the left; the number sits right-aligned beside it. */
    private void paintFiveHourGauge(GC gc, Display display) {
        Rectangle area = fiveHourGauge.getClientArea();
        gc.setAntialias(SWT.ON);
        String label = "--";
        Integer remaining = null;
        if (fiveHourRemainingPercent != null) {
            remaining = Math.max(0, Math.min(100, fiveHourRemainingPercent));
            label = String.valueOf(remaining);
        }
        if (rateLimitsRead != null) label = "...";
        else if (rateLimitsFailed) label = "!";
        // Reserve room for three digits so the bar width does not change with the value.
        Point extent = gc.textExtent(label);
        int textWidth = Math.max(extent.x, gc.textExtent("100").x);
        int gap = 4;
        int barWidth = Math.max(8, area.width - textWidth - gap);
        int barHeight = Math.min(FIVE_HOUR_GAUGE_BAR_HEIGHT, area.height);
        int barY = (area.height - barHeight) / 2;
        int arc = barHeight;
        gc.setBackground(display.getSystemColor(SWT.COLOR_WIDGET_LIGHT_SHADOW));
        gc.fillRoundRectangle(0, barY, barWidth, barHeight, arc, arc);
        if (remaining != null && remaining > 0) {
            int fill = Math.max(barHeight, barWidth * remaining / 100);
            gc.setBackground(gaugeColor(display, remaining));
            gc.fillRoundRectangle(0, barY, fill, barHeight, arc, arc);
        }
        gc.setForeground(display.getSystemColor(SWT.COLOR_WIDGET_NORMAL_SHADOW));
        gc.drawRoundRectangle(0, barY, barWidth - 1, barHeight - 1, arc, arc);
        gc.setForeground(display.getSystemColor(gaugeTextColor(fiveHourGauge.getBackground())));
        gc.drawText(label, area.width - extent.x, (area.height - extent.y) / 2, true);
    }

    private static int gaugeTextColor(Color background) {
        double luminance = 0.2126 * linearSrgb(background.getRed())
                + 0.7152 * linearSrgb(background.getGreen()) + 0.0722 * linearSrgb(background.getBlue());
        // Compare contrast ratios against black and white, rather than gamma-encoded brightness.
        return luminance < Math.sqrt(0.05 * 1.05) - 0.05 ? SWT.COLOR_WHITE : SWT.COLOR_BLACK;
    }

    private static double linearSrgb(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static Color gaugeColor(Display display, int remainingPercent) {
        if (remainingPercent >= 50) {
            return display.getSystemColor(SWT.COLOR_DARK_GREEN);
        }
        if (remainingPercent >= WEEKLY_WARNING_REMAINING_PERCENT) {
            return display.getSystemColor(SWT.COLOR_DARK_YELLOW);
        }
        return display.getSystemColor(SWT.COLOR_RED);
    }

    private void openUsageSettings() {
        if (!Program.launch(USAGE_SETTINGS_URL)) {
            MessageDialog.openWarning(getSite().getShell(),
                    UiMessages.text("view.usageSettings.openFailed.title"),
                    UiMessages.text("view.usageSettings.openFailed.message", USAGE_SETTINGS_URL));
        }
    }

    private void handleModelSelectionChanged() {
        String previousEffort = selectedEffort();
        boolean explicitModelDefault = reasoningEffortSelectionInitialized && previousEffort == null;
        desiredModelId = selectedModel();
        rememberLastUsedModel(desiredModelId);
        updateEffortCombo(previousEffort, explicitModelDefault, false);
        reasoningEffortSelectionInitialized = true;
    }

    private void updateEffortCombo(
            String requestedEffort, boolean explicitModelDefault, boolean useStartupPreference) {
        effortCombo.removeAll();
        effortCombo.add(UiMessages.text("view.effort.default"));
        ModelInfo model = selectedModelInfo();
        List<String> supported = model == null ? List.of() : ProtocolAdapters.reasoningEfforts(model);
        for (String effort : supported) {
            addComboValue(effortCombo, effort);
        }
        String modelDefault = model == null ? null : model.defaultReasoningEffort();
        addComboValue(effortCombo, modelDefault);

        String preferred = requestedEffort;
        boolean preferDefault = explicitModelDefault;
        if (useStartupPreference) {
            IPreferenceStore store = CodexPlugin.requireDefault().getPreferenceStore();
            preferred = PreferenceConstants.preferredStartupEffort(
                    store.getString(PreferenceConstants.EFFORT_SELECTION_MODE),
                    store.getString(PreferenceConstants.LAST_USED_EFFORT),
                    store.getString(PreferenceConstants.DEFAULT_EFFORT));
            preferDefault = PreferenceConstants.isRememberedModelDefaultEffort(preferred);
            if (preferDefault) {
                preferred = null;
            }
        }

        boolean historical = model != null && Boolean.TRUE.equals(model.raw().get("restoredFromThread"));
        String chosen = ExecutionSettingsPolicy.chooseEffort(
                preferred, preferDefault, modelDefault, supported, historical);
        if (historical) {
            addComboValue(effortCombo, chosen);
        }
        effortCombo.select(chosen == null ? 0 : findComboIndex(effortCombo, chosen));
        // The model and effort choices were replaced, so the row may need other widths or another line.
        effortCombo.requestLayout();
        desiredReasoningEffort = selectedEffort();
        rememberLastUsedEffort(desiredReasoningEffort);
    }

    private static void addComboValue(Combo combo, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        for (String existing : combo.getItems()) {
            if (value.equalsIgnoreCase(existing)) {
                return;
            }
        }
        combo.add(value);
    }

    private static List<ModelInfo> includeHistoricalModel(List<ModelInfo> available, String modelId) {
        List<ModelInfo> safe = available == null ? List.of() : available;
        if (modelId == null || modelId.isBlank()
                || safe.stream().anyMatch(model -> modelId.equals(model.id()))) {
            return List.copyOf(safe);
        }
        ArrayList<ModelInfo> combined = new ArrayList<>(safe.size() + 1);
        combined.add(new ModelInfo(modelId, modelId, "Model restored from the selected thread", false,
                null, List.of(), Map.of("id", modelId, "restoredFromThread", true)));
        combined.addAll(safe);
        return List.copyOf(combined);
    }

    private static List<Map<String, Object>> workspaceAndEclipseTools(
            IPreferenceStore store, Set<String> available) {
        java.util.ArrayList<Map<String, Object>> tools = new java.util.ArrayList<>(WorkspaceReadTools.definitions());
        tools.addAll(WorkspaceEditTools.definitions());
        tools.addAll(jp.updateit.editroom.mcchappy.core.svn.SvnToolDefinitions.definitions());
        tools.addAll(EclipseToolRegistry.definitions(store, available));
        return List.copyOf(tools);
    }

    private String currentThreadConfigurationSignature(IPreferenceStore store, ProjectScope projectScope) {
        EclipseToolSupport support = eclipseTools;
        Set<String> available = support == null ? Set.of() : support.availableTools();
        return "workspace-read-v1|svn-tools-v2|" + EclipseToolRegistry.registrationSignature(store, available)
                + '|' + projectScope.signature();
    }

    private static ThreadSession mergeRememberedSettings(
            ThreadSession session, ThreadSettingsStore.Settings remembered) {
        if (session == null) {
            throw new IllegalArgumentException("thread session must not be null");
        }
        if (remembered == null) {
            return session;
        }
        return new ThreadSession(
                session.thread(),
                firstNonBlank(session.model(), remembered.model()),
                session.modelProvider(),
                firstNonBlank(session.reasoningEffort(), remembered.reasoningEffort()));
    }

    private void applyThreadSettings(String model, String reasoningEffort) {
        String restoredModel = firstNonBlank(model);
        String restoredEffort = firstNonBlank(reasoningEffort);
        desiredModelId = restoredModel;
        desiredReasoningEffort = restoredEffort;
        reasoningEffortSelectionInitialized = true;
        if (modelCombo == null || modelCombo.isDisposed()
                || effortCombo == null || effortCombo.isDisposed()) {
            return;
        }
        if (restoredModel != null) {
            models = includeHistoricalModel(models, restoredModel);
            modelCombo.removeAll();
            for (ModelInfo available : models) {
                modelCombo.add(ProtocolAdapters.modelLabel(available));
            }
            int selected = findModelIndex(restoredModel);
            if (selected >= 0) {
                modelCombo.select(selected);
            }
        }
        updateEffortCombo(restoredEffort, restoredEffort == null, false);
        desiredModelId = firstNonBlank(restoredModel, selectedModel());
        desiredReasoningEffort = selectedEffort();
        rememberLastUsedModel(desiredModelId);
        rememberLastUsedEffort(desiredReasoningEffort);
    }

    private void rememberLastUsedModel(String model) {
        if (model == null || model.isBlank()) {
            return;
        }
        CodexPlugin.requireDefault().getPreferenceStore()
                .setValue(PreferenceConstants.LAST_USED_MODEL, model);
    }

    private void rememberLastUsedEffort(String effort) {
        CodexPlugin.requireDefault().getPreferenceStore().setValue(
                PreferenceConstants.LAST_USED_EFFORT,
                PreferenceConstants.storedLastUsedEffort(effort));
    }

    private void rememberThreadSettings(String savedThreadId, String model, String reasoningEffort) {
        if (threadSettingsStore != null) {
            threadSettingsStore.put(savedThreadId, model, reasoningEffort);
        }
    }

    private static String formatThreadSettings(ThreadSettingsStore.Settings settings) {
        return settings == null
                ? ""
                : formatThreadSettings(settings.model(), settings.reasoningEffort());
    }

    private static String formatThreadSettings(String savedModel, String savedEffort) {
        String model = firstNonBlank(savedModel);
        String effort = firstNonBlank(savedEffort);
        if (model == null) {
            return "";
        }
        return effort == null ? model : model + " · " + effort;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private int findModelIndex(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return -1;
        }
        for (int i = 0; i < models.size(); i++) {
            if (modelId.equals(models.get(i).id())) {
                return i;
            }
        }
        return -1;
    }

    private static int findComboIndex(Combo combo, String value) {
        if (value != null && !value.isBlank()) {
            for (int i = 1; i < combo.getItemCount(); i++) {
                if (value.equalsIgnoreCase(combo.getItem(i))) {
                    return i;
                }
            }
        }
        return 0;
    }

    private ModelInfo selectedModelInfo() {
        int index = modelCombo.getSelectionIndex();
        return index >= 0 && index < models.size() ? models.get(index) : null;
    }

    private String selectedModel() {
        ModelInfo model = selectedModelInfo();
        return model == null ? null : model.id();
    }

    private String selectedEffort() {
        int index = effortCombo.getSelectionIndex();
        return index <= 0 ? null : effortCombo.getItem(index);
    }

    private Role responseRole() {
        return "plan".equals(activeTurnMode) ? Role.PLAN : Role.ASSISTANT;
    }

    /** App Server collaboration mode of the composer selection ("default" or "plan"). */
    private String selectedMode() {
        return selectedAgentMode().appServerMode();
    }

    private AgentMode selectedAgentMode() {
        if (modeCombo == null || modeCombo.isDisposed()) {
            return AgentMode.AGENT;
        }
        return AgentMode.fromIndex(modeCombo.getSelectionIndex());
    }

    private List<String> availableModelIds() {
        ArrayList<String> ids = new ArrayList<>();
        for (ModelInfo model : models) {
            if (model != null && model.id() != null && !Boolean.TRUE.equals(model.raw().get("restoredFromThread"))) {
                ids.add(model.id());
            }
        }
        return ids;
    }

    private Map<String, List<String>> availableModelEfforts() {
        LinkedHashMap<String, List<String>> efforts = new LinkedHashMap<>();
        for (ModelInfo model : models) {
            if (model != null && model.id() != null) {
                efforts.put(model.id(), List.copyOf(ProtocolAdapters.reasoningEfforts(model)));
            }
        }
        return efforts;
    }

    /** Localized MULTIPLE team event; falls back to the recorded English text. */
    private static String teamEventText(Map<String, Object> params) {
        String code = JsonValues.string(params.get("code"));
        String fallback = JsonValues.string(params.get("message"));
        if (code == null || code.isBlank()) return fallback == null ? "" : fallback;
        Object[] args = JsonValues.array(params.get("args")).stream().map(String::valueOf).toArray();
        String localized = UiMessages.text("team.event." + code, args);
        return localized.startsWith("!") && fallback != null ? fallback : localized;
    }

    /** Summary carried from the current conversation into a new MULTIPLE thread. */
    private String multipleHandoffContext() {
        if (threadId == null) return null;
        CodexTurnCoordinator.Run previousRun = selectedRun;
        String answer = previousRun != null && threadId.equals(previousRun.threadId())
                ? previousRun.lastAgentMessage() : null;
        return "This request continues Eclipse Codex thread " + threadId + "."
                + (answer == null || answer.isBlank() ? ""
                        : "\nThe most recent answer in that thread was:\n" + answer);
    }

    private static String formatDate(long value) {
        return value == 0 ? "" : DATE.format(Instant.ofEpochSecond(value));
    }

    private static String safeMessage(Throwable error) {
        if (error == null) {
            return "Unknown error";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private static Path pathOrNull(String value) {
        try {
            return value == null || value.isBlank() ? null : Path.of(value).toAbsolutePath().normalize();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static List<TurnTranscript> compactTurnsForUi(List<TurnTranscript> turns) {
        if (turns == null || turns.isEmpty()) {
            return List.of();
        }
        int start = ChatTranscriptRenderer.historyTurnStart(turns);
        ArrayList<TurnTranscript> compact = new ArrayList<>(turns.size() - start + 1);
        boolean omitted = start > 0;
        for (int index = start; index < turns.size(); index++) {
            TurnTranscript turn = turns.get(index);
            List<Message> users = compactMessagesForUi(turn.userMessages(), 4);
            // History already has an omission notice. Do not count a synthetic
            // "earlier items omitted" message as another operation.
            var operations = turn.activityMessages();
            int limit = TurnActivityTracker.MAX_SUMMARY_SECTIONS;
            List<Message> activity = compactMessagesForUi(
                    operations.subList(Math.max(0, operations.size() - limit), operations.size()), limit);
            List<Message> responses = compactMessagesForUi(turn.responseMessages(), 4);
            List<Message> conversation = compactMessagesForUi(turn.conversationMessages(), 8);
            omitted |= !activity.equals(turn.activityMessages())
                    || !conversation.equals(turn.conversationMessages())
                    || conversation.stream().anyMatch(message -> message.text() != null
                            && message.text().length() > ChatTranscriptRenderer.MESSAGE_DISPLAY_CHARS);
            compact.add(new TurnTranscript(turn.id(), users, activity, responses, conversation));
        }
        if (omitted) {
            compact.add(0, new TurnTranscript("history-omitted", List.of(), List.of(),
                    List.of(new Message(Role.SYSTEM, UiMessages.text("view.history.omitted")))));
        }
        return List.copyOf(compact);
    }

    private static String latestPlanFromTurns(List<TurnTranscript> turns) {
        String latest = null;
        if (turns == null) {
            return null;
        }
        for (TurnTranscript turn : turns) {
            for (Message message : turn.responseMessages()) {
                if (message.role() == Role.PLAN) {
                    String normalized = PlanHandoff.normalizePlan(message.text());
                    if (normalized != null) {
                        latest = normalized;
                    }
                }
            }
        }
        return latest;
    }

    private static List<Message> compactMessagesForUi(List<Message> messages, int limit) {
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }
        int safeLimit = Math.max(1, limit);
        int start = Math.max(0, messages.size() - safeLimit);
        ArrayList<Message> compact = new ArrayList<>(messages.size() - start + 1);
        if (start > 0) {
            compact.add(new Message(Role.SYSTEM, start + " earlier item(s) omitted"));
        }
        for (int index = start; index < messages.size(); index++) {
            Message message = messages.get(index);
            Role role = message.role();
            boolean activity = role == Role.REASONING || role == Role.COMMAND
                    || role == Role.FILES || role == Role.SYSTEM;
            // Input and answers keep their full text so [Copy] copies the original;
            // the renderer compacts what it displays.
            String displayText = !activity ? message.text() : ChatTranscriptRenderer.compactForView(
                    message.text(), 750, 2_250);
            compact.add(new Message(role, displayText, message.fileChange()));
        }
        return List.copyOf(compact);
    }

    private static String errorMessage(Map<String, Object> params) {
        String nested = JsonValues.nestedString(params, "error", "message");
        return nested == null ? compactActivityValue(params) : nested;
    }

    private void streamAsync(Role role, String label, String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        synchronized (pendingTranscriptLock) {
            PendingStreamChunk last = pendingStreamChunks.isEmpty()
                    ? null
                    : pendingStreamChunks.get(pendingStreamChunks.size() - 1);
            if (last != null && last.matches(role, label)) {
                last.append(delta);
            } else {
                while (pendingStreamChunks.size() >= MAX_PENDING_STREAM_CHUNKS) {
                    pendingStreamChunks.remove(0);
                }
                pendingStreamChunks.add(new PendingStreamChunk(role, label, delta));
            }
        }
        scheduleTranscriptFlush();
    }

    private void scheduleTranscriptFlush() {
        int generation;
        synchronized (pendingTranscriptLock) {
            if (transcriptFlushScheduled) {
                return;
            }
            transcriptFlushScheduled = true;
            generation = transcriptFlushGeneration;
        }
        // The timer itself must be registered on the SWT thread. Background App Server
        // callbacks only enqueue this request through SwtUiScheduler.
        uiTimer(TRANSCRIPT_UPDATE_INTERVAL_MILLIS,
                () -> flushScheduledTranscriptUpdates(generation),
                () -> cancelScheduledTranscriptFlush(generation));
    }

    private void flushScheduledTranscriptUpdates(int generation) {
        List<PendingStreamChunk> chunks;
        synchronized (pendingTranscriptLock) {
            if (generation != transcriptFlushGeneration) {
                return;
            }
            chunks = drainPendingStreamChunks();
            transcriptFlushScheduled = false;
        }
        applyPendingTranscriptUpdates(chunks);
    }

    private void flushPendingTranscriptUpdatesNow() {
        List<PendingStreamChunk> chunks;
        synchronized (pendingTranscriptLock) {
            transcriptFlushGeneration++;
            transcriptFlushScheduled = false;
            chunks = drainPendingStreamChunks();
        }
        applyPendingTranscriptUpdates(chunks);
    }

    private List<PendingStreamChunk> drainPendingStreamChunks() {
        if (pendingStreamChunks.isEmpty()) {
            return List.of();
        }
        List<PendingStreamChunk> chunks = List.copyOf(pendingStreamChunks);
        pendingStreamChunks.clear();
        return chunks;
    }

    private void applyPendingTranscriptUpdates(List<PendingStreamChunk> chunks) {
        if (chunks == null || chunks.isEmpty()
                || transcript == null || transcript.isDisposed() || chatRenderer == null) {
            return;
        }
        long started = System.nanoTime();
        transcript.setRedraw(false);
        try {
            for (PendingStreamChunk chunk : chunks) {
                chatRenderer.appendStreaming(chunk.role, chunk.label, chunk.text());
            }
        } finally {
            if (!transcript.isDisposed()) {
                transcript.setRedraw(true);
            }
        }
        long elapsedNanos = System.nanoTime() - started;
        if (elapsedNanos >= 100_000_000L) {
            CodexPlugin.logInfo("Slow transcript paint: "
                    + (elapsedNanos / 1_000_000L) + " ms, chunks=" + chunks.size()
                    + ", visibleChars=" + transcript.getCharCount());
        }
    }

    private void cancelScheduledTranscriptFlush(int generation) {
        synchronized (pendingTranscriptLock) {
            if (generation != transcriptFlushGeneration) return;
            pendingStreamChunks.clear();
            transcriptFlushScheduled = false;
            transcriptFlushGeneration++;
        }
    }

    private void clearPendingTranscriptUpdates() {
        synchronized (pendingTranscriptLock) {
            pendingStreamChunks.clear();
            transcriptFlushScheduled = false;
            transcriptFlushGeneration++;
        }
        clearPendingActivityUpdate();
    }

    private void systemAsync(String label, String value) {
        if (turnPresentationActive) {
            activityEvent(label, value);
            return;
        }
        String displayValue = ChatTranscriptRenderer.compactForView(value, 1_000, 3_000);
        ui(() -> chatRenderer.appendSystem(label, displayValue));
    }

    private void setStatus(String value) {
        if (status != null && !status.isDisposed()) {
            String safeValue = compactStatus(value, 180);
            String detail = compactStatus(value, 1_024);
            String tooltip = lastTurnTiming == null || lastTurnTiming.isBlank()
                    ? detail
                    : detail + "\n" + lastTurnTiming;
            boolean textChanged = !java.util.Objects.equals(renderedStatusText, safeValue);
            if (textChanged) {
                renderedStatusText = safeValue;
                status.setText(safeValue);
            }
            if (!java.util.Objects.equals(renderedStatusTooltip, tooltip)) {
                renderedStatusTooltip = tooltip;
                status.setToolTipText(tooltip);
            }
            if (textChanged) {
                status.getParent().layout(true, true);
            }
        }
    }

    private static String compactStatus(String value, int limit) {
        String source = value == null ? "" : value;
        int safeLimit = Math.max(1, limit);
        StringBuilder compact = new StringBuilder(Math.min(source.length(), safeLimit));
        boolean pendingSpace = false;
        for (int index = 0; index < source.length() && compact.length() < safeLimit; index++) {
            char current = source.charAt(index);
            if (Character.isWhitespace(current)) {
                pendingSpace = compact.length() > 0;
                continue;
            }
            if (pendingSpace && compact.length() < safeLimit) {
                compact.append(' ');
                pendingSpace = false;
            }
            if (compact.length() < safeLimit) {
                compact.append(current);
            }
        }
        if (source.length() > compact.length() && compact.length() == safeLimit) {
            compact.setCharAt(compact.length() - 1, '…');
        }
        return compact.toString();
    }

    private void showError(String message, Throwable error) {
        if (sendButton != null && !sendButton.isDisposed()) {
            sendButton.setEnabled(true);
            stopButton.setEnabled(false);
        }
        setStatus("Error");
        Throwable cause = unwrap(error);
        if (cause == null) {
            cause = new IllegalStateException("Unknown Codex error");
        }
        CodexPlugin.logError(message == null ? "Codex error" : message, cause);
        String detail = cause.getMessage();
        String text = detail == null || detail.isBlank() ? cause.toString() : detail;
        if (cause instanceof CodexExecutableNotFoundException) {
            boolean open = MessageDialog.openQuestion(getSite().getShell(),
                    "Codex runtime is not available",
                    text + "\n\nOpen Codex preferences now?");
            if (open) {
                var dialog = PreferencesUtil.createPreferenceDialogOn(
                        getSite().getShell(),
                        "jp.updateit.editroom.mcchappy.ui.preferences",
                        null,
                        null);
                if (dialog != null) {
                    dialog.open();
                } else {
                    MessageDialog.openWarning(getSite().getShell(),
                            "Codex preferences",
                            "The Codex preference page could not be opened.");
                }
            }
            return;
        }
        MessageDialog.openError(getSite().getShell(), message, text);
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while (current != null
                && (current instanceof java.util.concurrent.CompletionException
                        || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private void ui(Runnable runnable) {
        ui(runnable, null);
    }

    private void ui(Runnable runnable, Runnable unavailable) {
        SwtUiScheduler scheduler = uiScheduler;
        if (runnable == null || scheduler == null) {
            runUnavailable(unavailable);
            return;
        }
        Long eventEpoch = notificationEpoch.get();
        if (replayingRun && Display.getCurrent() == uiDisplay) {
            runUiCallback(runnable, unavailable);
        } else if (eventEpoch == null) {
            scheduler.async(() -> runUiCallback(runnable, unavailable), unavailable);
        } else {
            scheduler.async(() -> runEpochCallback(eventEpoch, runnable, unavailable), unavailable);
        }
    }

    private void uiTimer(int delayMillis, Runnable runnable, Runnable unavailable) {
        SwtUiScheduler scheduler = uiScheduler;
        if (runnable == null || scheduler == null) {
            runUnavailable(unavailable);
            return;
        }
        Long eventEpoch = notificationEpoch.get();
        long epoch = eventEpoch == null ? displayEpoch : eventEpoch;
        scheduler.timer(delayMillis, () -> runEpochCallback(epoch, runnable, unavailable), unavailable);
    }

    private void runEpochCallback(long epoch, Runnable runnable, Runnable unavailable) {
        if (epoch != displayEpoch) {
            runUnavailable(unavailable);
            return;
        }
        runUiCallback(runnable, unavailable);
    }

    private void runUiCallback(Runnable runnable, Runnable unavailable) {
        if (viewDisposed || rootControl == null || rootControl.isDisposed()) {
            runUnavailable(unavailable);
            return;
        }
        try {
            runnable.run();
        } catch (RuntimeException error) {
            CodexPlugin.logError("Codex UI callback failed", error);
            runUnavailable(unavailable);
        }
    }

    private static void runUnavailable(Runnable unavailable) {
        if (unavailable == null) {
            return;
        }
        try {
            unavailable.run();
        } catch (RuntimeException ignored) {
            // A fallback must not turn view disposal into another protocol failure.
        }
    }

    private static final class PendingStreamChunk {
        private static final int HEAD_LIMIT = 2_000;
        private static final int TAIL_LIMIT = 4_000;

        private final Role role;
        private final String label;
        private final BoundedTextAccumulator text = new BoundedTextAccumulator(HEAD_LIMIT, TAIL_LIMIT);

        private PendingStreamChunk(Role role, String label, String initialText) {
            this.role = role == null ? Role.ASSISTANT : role;
            this.label = label == null ? "" : label;
            append(initialText);
        }

        private boolean matches(Role otherRole, String otherLabel) {
            Role safeRole = otherRole == null ? Role.ASSISTANT : otherRole;
            String safeLabel = otherLabel == null ? "" : otherLabel;
            return role == safeRole && label.equals(safeLabel);
        }

        private void append(String delta) {
            text.append(delta);
        }

        private String text() {
            long omitted = text.omittedLength();
            String marker = omitted <= 0L
                    ? ""
                    : "\n\n" + UiMessages.text("view.output.omitted", omitted) + "\n\n";
            return text.value(marker);
        }
    }

    private record ThreadReady(String threadId, String model, String reasoningEffort) {
        ThreadReady {
            if (threadId == null || threadId.isBlank()) {
                throw new IllegalArgumentException("threadId must not be blank");
            }
            model = firstNonBlank(model);
            reasoningEffort = firstNonBlank(reasoningEffort);
        }
    }

    private record StartedTurn(ThreadReady ready, Map<String, Object> result) {
        StartedTurn {
            if (ready == null) {
                throw new IllegalArgumentException("ready must not be null");
            }
            result = result == null ? Map.of() : result;
        }
    }

    private record LoadedThread(String threadId, String cwd, String model,
            String reasoningEffort, List<TurnTranscript> turns, String latestPlan,
            Map<String, TurnActivityTracker.Archive> activity) {
        LoadedThread {
            if (threadId == null || threadId.isBlank()) {
                throw new IllegalArgumentException("threadId must not be blank");
            }
            turns = turns == null ? List.of() : List.copyOf(turns);
        }
    }

    @Override
    public void setFocus() {
        refreshVisibleRateLimits(Instant.now());
        if (requestUserInputPanel != null && !requestUserInputPanel.isDisposed()
                && requestUserInputPanel.getVisible()) {
            requestUserInputPanel.setFocus();
        } else if (prompt != null && !prompt.isDisposed()) {
            prompt.setFocus();
        }
    }

    @Override
    public void dispose() {
        viewDisposed = true;
        // Keep unanswered background requests alive when the View is closed.
        cancelInlineUserInputSilently();
        turnLatency.cancel();
        stopTurnPresentation();
        turnActivity.clear();
        agentMessagePhases.clear();
        clearPendingTranscriptUpdates();
        clearPendingStatusUpdate();
        uninstallModeToolTip();
        if (service != null) {
            service.removeListener(this);
        }
        if (turns != null) {
            turns.removeObserver(this);
            turns = null;
        }
        if (childThreads != null) {
            childThreads.removeArchivedListener(childThreadArchived);
            childThreads = null;
        }
        // The tool provider is plugin-owned. Closing a View must not dispose
        // tools required by workers still running elsewhere in Eclipse.
        eclipseTools = null;
        CodexPlugin plugin = CodexPlugin.getDefault();
        if (plugin != null && preferenceListener != null) {
            plugin.getPreferenceStore().removePropertyChangeListener(preferenceListener);
        }
        if (webTranscript != null) webTranscript.close();
        if (chatRenderer != null) {
            chatRenderer.close();
        }
        if (uiTheme != null) {
            uiTheme.close();
            uiTheme = null;
        }
        uiScheduler = null;
        uiDisplay = null;
        rootControl = null;
        super.dispose();
    }
}
