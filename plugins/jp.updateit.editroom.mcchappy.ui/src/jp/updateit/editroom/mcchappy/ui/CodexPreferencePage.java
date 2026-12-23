package jp.updateit.editroom.mcchappy.ui;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.jface.dialogs.ProgressMonitorDialog;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.FontDialog;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.dialogs.ListSelectionDialog;
import org.eclipse.jface.window.Window;

import jp.updateit.editroom.mcchappy.core.CodexCommand;
import jp.updateit.editroom.mcchappy.core.AgentsMdSupport;
import jp.updateit.editroom.mcchappy.core.CodexWorkingDirectory;
import jp.updateit.editroom.mcchappy.core.EclipseDynamicTools;
import jp.updateit.editroom.mcchappy.core.CodexReleaseInstaller;
import jp.updateit.editroom.mcchappy.core.CodexReleaseInstaller.InstalledRuntime;
import jp.updateit.editroom.mcchappy.core.ProtocolAdapters;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.AccountReadResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.LoginStartResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ModelInfo;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ModelListResult;

public final class CodexPreferencePage extends PreferencePage implements IWorkbenchPreferencePage {
    private Button existingMode;
    private Button managedMode;
    private org.eclipse.swt.widgets.Combo svnBackend;
    private Button svnAllowCommit;
    private Label svnStatus;
    private Label svnProvider;
    private Button svnCheck;
    private Button svnDownload;
    private long svnCheckGeneration;
    private Thread svnCheckTask;
    private jp.updateit.editroom.mcchappy.core.svn.SvnAvailability svnAvailability;
    private boolean svnValidationError;
    private Group existingGroup;
    private Group managedGroup;
    private Text executable;
    private Text changeHistoryExclusions;
    private org.eclipse.swt.widgets.Combo snapshotStorage;
    private org.eclipse.swt.widgets.Spinner snapshotLimitMiB;
    private Text textFileExtensions;
    private Text managedVersion;
    private Label existingStatus;
    private Label managedStatus;
    private Spinner timeout;
    private Spinner historyTimeout;
    private Button saveActivity;
    private Spinner maxParallelTurns;
    private Spinner multipleMaxWorkers;
    private Button multipleArchiveChildThreads;
    private Combo multipleWorkerModel;
    private Combo multipleWorkerEffort;
    private Combo multipleAdvisorModel;
    private Combo multipleAdvisorEffort;
    private Combo multipleWorkerFast;
    private Combo multipleAdvisorFast;
    private Combo modelSelectionMode;
    private Label defaultModelLabel;
    private Combo defaultModel;
    private Combo effortSelectionMode;
    private Label defaultEffortLabel;
    private Combo defaultEffort;
    private Button fastModeEnabled;
    private Combo planCompletionBehavior;
    private Combo uiLanguage;
    private Combo explorerTarget;
    private Combo changedFilePath;
    private Button allowOutsideWorkspaceReads;
    private Composite rootControl;
    private SwtUiScheduler uiScheduler;
    private volatile boolean pageDisposed;
    private Label chatFontTitle;
    private Composite fontControls;
    private Label chatFontLabel;
    private Combo chatFontSize;
    private List<Control> contextModeControls;
    private List<Button> accountButtons;
    private String chatFontData;
    private WebTranscriptPreference webPreference;
    private Combo uiFontSize;
    private Button confirmInScopeFileChanges;
    private Button computerUseEnabled;
    private Button browserAutomationEnabled;
    private Label connectionStatus;
    private List<ModelInfo> availableModels = List.of();
    private Button eclipseToolsEnabled;
    private Button dependenciesTool;
    private Button formatTool;
    private Button organizeImportsTool;
    private Button problemsTool;
    private Button cleanProjectBuildTool;
    private Label eclipseToolsStatus;
    private Button contextModeEnabled;
    private Text contextModeCommand;
    private Text contextModeVersion;
    private Label contextModeStatus;
    private Button workspaceAgentsMode;
    private Button codexHomeAgentsMode;
    private Button customAgentsMode;
    private Text workspaceAgentsPath;
    private Text codexHomeAgentsPath;
    private Text customAgentsPath;
    private Button browseAgentsFile;
    private Label agentsFileStatus;
    private Path agentsWorkspaceRoot;
    private Path agentsProcessWorkingDirectory;
    private boolean agentsPathsReady;
    private long agentsValidationGeneration;
    private String agentsStatusKey = "preference.agents.checking";
    private Object[] agentsStatusArguments = new Object[0];
    private boolean agentsStatusError;

    public CodexPreferencePage() {
        setPreferenceStore(CodexPlugin.requireDefault().getPreferenceStore());
        setDescription(UiMessages.text("preference.description",
                PreferenceConstants.EXECUTABLE_SYSTEM_PROPERTY,
                PreferenceConstants.EXECUTABLE_ENVIRONMENT_VARIABLE));
    }

    @Override
    protected Control createContents(Composite parent) {
        pageDisposed = false;
        uiScheduler = new SwtUiScheduler(parent.getDisplay(), () -> !pageDisposed);
        Composite root = new Composite(parent, SWT.NONE);
        rootControl = root;
        root.setLayout(new GridLayout(1, false));
        root.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        Group modeGroup = new Group(root, SWT.NONE);
        UiMessages.bindText(modeGroup, "preference.cliSource");
        modeGroup.setLayout(new GridLayout(1, false));
        modeGroup.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        existingMode = new Button(modeGroup, SWT.RADIO);
        UiMessages.bindText(existingMode, "preference.existingMode");
        managedMode = new Button(modeGroup, SWT.RADIO);
        UiMessages.bindText(managedMode, "preference.managedMode");
        existingMode.addListener(SWT.Selection, event -> updateModeEnablement());
        managedMode.addListener(SWT.Selection, event -> updateModeEnablement());

        createExistingGroup(root);
        createManagedGroup(root);
        createConnectionGroup(root);
        createDisplayGroup(root);
        createModelGroup(root);
        createMultipleAgentsGroup(root);
        createPermissionsGroup(root);
        createAgentsGroup(root);
        createChangeHistoryExclusionsGroup(root);
        createSnapshotGroup(root);
        createContextModeGroup(root);
        createEclipseToolsGroup(root);
        createSvnGroup(root);
        createTimeoutGroup(root);
        createFooter(root);
        loadValues();
        return root;
    }

    private static final String COMPANY_URL = "https://www.updateit.co.jp/";
    private static final String CROSSNOTE_URL = "https://www.updateit.co.jp/crossnote/";

    /** Page footer: company logo and vendor credit with links; brand text is the same in every language. */
    private void createFooter(Composite root) {
        Composite footer = new Composite(root, SWT.NONE);
        footer.setLayoutData(new GridData(SWT.RIGHT, SWT.TOP, true, false));
        GridLayout footerLayout = new GridLayout(2, false);
        footerLayout.marginWidth = 0;
        footer.setLayout(footerLayout);

        Label logo = new Label(footer, SWT.NONE);
        logo.setLayoutData(new GridData(SWT.CENTER, SWT.CENTER, false, false));
        var bundle = org.osgi.framework.FrameworkUtil.getBundle(CodexPreferencePage.class);
        var url = bundle == null ? null
                : org.eclipse.core.runtime.FileLocator.find(bundle, new org.eclipse.core.runtime.Path("icons/updateit-logo.png"), null);
        if (url != null) {
            // The @2x sibling is picked up automatically on HiDPI displays.
            org.eclipse.swt.graphics.Image image = org.eclipse.jface.resource.ImageDescriptor.createFromURL(url).createImage();
            logo.setImage(image);
            logo.addDisposeListener(event -> image.dispose());
            logo.setCursor(logo.getDisplay().getSystemCursor(SWT.CURSOR_HAND));
            logo.addListener(SWT.MouseUp, event -> Program.launch(COMPANY_URL));
        }

        org.eclipse.swt.widgets.Link links = new org.eclipse.swt.widgets.Link(footer, SWT.NONE);
        links.setText("Developed by update it, Inc.\n<a href=\"" + COMPANY_URL + "\">" + COMPANY_URL
                + "</a>\ncrossnote: <a href=\"" + CROSSNOTE_URL + "\">" + CROSSNOTE_URL + "</a>");
        links.addListener(SWT.Selection, event -> Program.launch(event.text));
    }

    private void createChangeHistoryExclusionsGroup(Composite root) {
        Group exclusions = new Group(root, SWT.NONE);
        exclusions.setLayout(new GridLayout(1, false));
        exclusions.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        UiMessages.bindText(exclusions, "preference.changeHistoryExclusions");
        Label hint = new Label(exclusions, SWT.WRAP);
        UiMessages.bindText(hint, "preference.changeHistoryExclusions.hint");
        changeHistoryExclusions = new Text(exclusions, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL);
        GridData exclusionData = new GridData(SWT.FILL, SWT.TOP, true, false);
        exclusionData.heightHint = 110;
        changeHistoryExclusions.setLayoutData(exclusionData);
    }

    private void createSnapshotGroup(Composite root) {
        Group group = new Group(root, SWT.NONE);
        UiMessages.bindText(group, "preference.snapshot.group");
        group.setLayout(new GridLayout(2, false));
        group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        Label storageLabel = new Label(group, SWT.NONE);
        UiMessages.bindText(storageLabel, "preference.snapshot.storage");
        snapshotStorage = new org.eclipse.swt.widgets.Combo(group, SWT.DROP_DOWN | SWT.READ_ONLY);
        snapshotStorage.setItems(new String[] {"Memory", "Disk"});
        Label limitLabel = new Label(group, SWT.NONE);
        UiMessages.bindText(limitLabel, "preference.snapshot.limit");
        snapshotLimitMiB = new org.eclipse.swt.widgets.Spinner(group, SWT.BORDER);
        snapshotLimitMiB.setValues(WorkspaceChangeCapture.DEFAULT_SPOOL_MIB, WorkspaceChangeCapture.MIN_SPOOL_MIB,
                WorkspaceChangeCapture.MAX_SPOOL_MIB, 0, 16, 128);
        Label extensionsLabel = new Label(group, SWT.WRAP);
        GridData extensionsLabelData = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
        extensionsLabel.setLayoutData(extensionsLabelData);
        UiMessages.bindText(extensionsLabel, "preference.snapshot.extensions");
        textFileExtensions = new Text(group, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL);
        GridData extensionsData = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
        extensionsData.heightHint = 80;
        textFileExtensions.setLayoutData(extensionsData);
        Label hint = new Label(group, SWT.WRAP);
        GridData hintData = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
        hintData.widthHint = 640;
        hint.setLayoutData(hintData);
        UiMessages.bindText(hint, "preference.snapshot.hint");
    }

    private void createSvnGroup(Composite root) {
        Group group = new Group(root, SWT.NONE);
        UiMessages.bindText(group, "preference.svn.group");
        group.setLayout(new GridLayout(1, false));
        group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        svnBackend = new org.eclipse.swt.widgets.Combo(group, SWT.DROP_DOWN | SWT.READ_ONLY);
        svnBackend.setItems(new String[] {"editroom-subclipse / Subclipse (JavaHL)", "Managed SVN CLI"});
        String id = getPreferenceStore().getString(PreferenceConstants.SVN_BACKEND);
        svnBackend.select("cli".equals(id) ? 1 : 0);
        svnBackend.addListener(SWT.Selection, event -> refreshSvnAvailability());
        svnStatus = new Label(group, SWT.WRAP);
        GridData svnStatusData = new GridData(SWT.FILL, SWT.TOP, true, false);
        svnStatusData.widthHint = 640;
        svnStatus.setLayoutData(svnStatusData);
        svnProvider = new Label(group, SWT.WRAP);
        GridData svnProviderData = new GridData(SWT.FILL, SWT.TOP, true, false);
        svnProviderData.widthHint = 640;
        svnProvider.setLayoutData(svnProviderData);
        Composite actions = new Composite(group, SWT.NONE);
        actions.setLayout(new GridLayout(3, false));
        svnCheck = new Button(actions, SWT.PUSH);
        UiMessages.bindText(svnCheck, "preference.svn.check");
        svnCheck.addListener(SWT.Selection, event -> refreshSvnAvailability());
        svnDownload = new Button(actions, SWT.PUSH);
        UiMessages.bindText(svnDownload, "preference.svn.download");
        svnDownload.addListener(SWT.Selection, event -> downloadSvn());
        if (jp.updateit.editroom.mcchappy.core.svn.SvnSystemExecutable.applies(org.eclipse.core.runtime.Platform.getOS())) {
            // macOS/Linux use a user-installed client; there is nothing to download.
            GridData hidden = new GridData();
            hidden.exclude = true;
            svnDownload.setLayoutData(hidden);
            svnDownload.setVisible(false);
        }
        Button website = new Button(actions, SWT.PUSH);
        UiMessages.bindText(website, "preference.svn.website");
        website.addListener(SWT.Selection, event -> Program.launch(svnBackend.getSelectionIndex() == 0
                ? "https://updateit-co-jp.github.io/editroom-subclipse/" : "https://subversion.apache.org/packages.html"));
        svnAllowCommit = new Button(group, SWT.CHECK);
        UiMessages.bindText(svnAllowCommit, "preference.svn.allowCommit");
        svnAllowCommit.setSelection(getPreferenceStore().getBoolean(PreferenceConstants.SVN_ALLOW_COMMIT));
        Label hint = new Label(group, SWT.WRAP);
        UiMessages.bindText(hint, "preference.svn.hint");
        GridData hintData = new GridData(SWT.FILL, SWT.TOP, true, false);
        hintData.widthHint = 640;
        hint.setLayoutData(hintData);
        refreshSvnAvailability();
    }

    private void refreshSvnAvailability() {
        long generation = ++svnCheckGeneration;
        svnAvailability = null;
        if (svnValidationError) { setErrorMessage(null); svnValidationError = false; }
        if (svnCheckTask != null) svnCheckTask.interrupt();
        String backend = svnBackend.getSelectionIndex() == 0 ? "subclipse" : "cli";
        svnStatus.setText(UiMessages.text("preference.svn.checking"));
        svnDownload.setEnabled(false);
        svnProvider.setText(UiMessages.text(!backend.equals("cli") ? "preference.svn.subclipse"
                : jp.updateit.editroom.mcchappy.core.svn.SvnSystemExecutable.applies(org.eclipse.core.runtime.Platform.getOS())
                        ? "preference.svn.providerSystem" : "preference.svn.provider"));
        relayoutSvnGroup();
        svnCheckTask = Thread.ofVirtual().start(() -> {
            var availability = SvnBackendSupport.availability(backend);
            boolean downloadable = backend.equals("cli") && SvnBackendSupport.downloadSupported();
            preferenceUi(() -> {
                if (svnStatus.isDisposed() || generation != svnCheckGeneration) return;
                svnAvailability = availability;
                svnStatus.setText(UiMessages.text(availability.available() ? "preference.svn.available" : "preference.svn.unavailable")
                        + (availability.version().isBlank() ? "" : " " + availability.version())
                        + "\n" + availability.reason());
                svnDownload.setEnabled(downloadable);
                relayoutSvnGroup();
            });
        });
    }

    /** Re-measures the whole page, not just the SVN group, so the hint below the checkbox is not clipped. */
    private void relayoutSvnGroup() {
        Composite group = svnStatus.getParent();
        group.layout(true, true);
        if (rootControl != null && !rootControl.isDisposed()) {
            rootControl.layout(true, true);
        }
    }

    private void downloadSvn() {
        svnDownload.setEnabled(false);
        try {
            new ProgressMonitorDialog(getShell()).run(true, true, monitor -> {
                monitor.beginTask(UiMessages.text("preference.svn.downloading"), 100);
                int[] previous = {0};
                try {
                    SvnBackendSupport.install(new jp.updateit.editroom.mcchappy.core.svn.SvnManagedBackend.Progress() {
                        @Override public boolean cancelled() { return monitor.isCanceled(); }
                        @Override public void update(String message, long completed, long total) {
                            monitor.subTask(message);
                            if (total > 0) {
                                int percentage = (int) Math.min(100, completed * 100 / total);
                                if (percentage > previous[0]) { monitor.worked(percentage - previous[0]); previous[0] = percentage; }
                            }
                        }
                    });
                } catch (CancellationException cancelled) { throw new InterruptedException(cancelled.getMessage()); }
                catch (Exception error) { throw new InvocationTargetException(error); }
                finally { monitor.done(); }
            });
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            MessageDialog.openError(getShell(), UiMessages.text("preference.svn.downloadFailed"),
                    cause == null ? error.getMessage() : cause.getMessage());
        } catch (InterruptedException cancelled) {
            // ProgressMonitorDialog cancellation does not interrupt the UI thread.
        } finally { if (!svnStatus.isDisposed()) refreshSvnAvailability(); }
    }

    private void createAgentsGroup(Composite root) {
        Group agents = new Group(root, SWT.NONE);
        UiMessages.bindText(agents, "preference.agents.group");
        agents.setLayout(new GridLayout(3, false));
        agents.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        workspaceAgentsMode = new Button(agents, SWT.RADIO);
        UiMessages.bindText(workspaceAgentsMode, "preference.agents.workspace");
        workspaceAgentsMode.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        workspaceAgentsPath = agentsPathDisplay(agents);

        codexHomeAgentsMode = new Button(agents, SWT.RADIO);
        UiMessages.bindText(codexHomeAgentsMode, "preference.agents.codexHome");
        codexHomeAgentsMode.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        codexHomeAgentsPath = agentsPathDisplay(agents);

        customAgentsMode = new Button(agents, SWT.RADIO);
        UiMessages.bindText(customAgentsMode, "preference.agents.custom");
        customAgentsMode.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        customAgentsPath = new Text(agents, SWT.BORDER);
        GridData customPathData = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
        customPathData.horizontalIndent = 18;
        customPathData.widthHint = 480;
        customAgentsPath.setLayoutData(customPathData);
        UiMessages.bindMessage(customAgentsPath, "preference.agents.customPlaceholder");
        UiMessages.bindToolTip(customAgentsPath, "preference.agents.customHint");
        browseAgentsFile = new Button(agents, SWT.PUSH);
        UiMessages.bindText(browseAgentsFile, "preference.browse");
        browseAgentsFile.addListener(SWT.Selection, event -> browseAgentsFile());

        agentsFileStatus = new Label(agents, SWT.WRAP);
        GridData statusData = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
        statusData.widthHint = 640;
        agentsFileStatus.setLayoutData(statusData);

        Label hint = new Label(agents, SWT.WRAP);
        UiMessages.bindText(hint, "preference.agents.hint");
        GridData hintData = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
        hintData.widthHint = 640;
        hint.setLayoutData(hintData);

        try {
            var location = ResourcesPlugin.getWorkspace().getRoot().getLocationURI();
            agentsWorkspaceRoot = location == null ? null : Path.of(location).toAbsolutePath().normalize();
        } catch (RuntimeException error) {
            agentsWorkspaceRoot = null;
        }
        showAgentsPath(workspaceAgentsPath, PreferenceConstants.AGENTS_MD_SOURCE_WORKSPACE);
        showAgentsPath(codexHomeAgentsPath, PreferenceConstants.AGENTS_MD_SOURCE_CODEX_HOME);
        workspaceAgentsMode.addListener(SWT.Selection, event -> {
            if (workspaceAgentsMode.getSelection()) {
                selectAgentsSource(PreferenceConstants.AGENTS_MD_SOURCE_WORKSPACE);
            }
        });
        codexHomeAgentsMode.addListener(SWT.Selection, event -> {
            if (codexHomeAgentsMode.getSelection()) {
                selectAgentsSource(PreferenceConstants.AGENTS_MD_SOURCE_CODEX_HOME);
            }
        });
        customAgentsMode.addListener(SWT.Selection, event -> {
            if (customAgentsMode.getSelection()) {
                selectAgentsSource(PreferenceConstants.AGENTS_MD_SOURCE_CUSTOM);
            }
        });
        customAgentsPath.addModifyListener(event -> updateAgentsSelection());
        resolveAgentsPaths();
    }

    private void resolveAgentsPaths() {
        // Resolving the actual CLI process directory checks whether user.home
        // exists. Keep this metadata I/O off SWT, including for remote homes.
        CompletableFuture.supplyAsync(CodexWorkingDirectory::resolve)
                .whenComplete((workingDirectory, error) -> preferenceUi(() -> {
                    if (error != null) {
                        setAgentsStatus("preference.agents.invalidPath", true, safeMessage(error));
                        setValid(false);
                        return;
                    }
                    agentsProcessWorkingDirectory = workingDirectory;
                    agentsPathsReady = true;
                    showAgentsPath(workspaceAgentsPath, PreferenceConstants.AGENTS_MD_SOURCE_WORKSPACE);
                    showAgentsPath(codexHomeAgentsPath, PreferenceConstants.AGENTS_MD_SOURCE_CODEX_HOME);
                    updateAgentsSelection();
                    agentsFileStatus.getParent().layout(true, true);
                }));
    }

    private Text agentsPathDisplay(Composite parent) {
        Text path = new Text(parent, SWT.BORDER | SWT.READ_ONLY);
        GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1);
        data.horizontalIndent = 18;
        data.widthHint = 600;
        path.setLayoutData(data);
        return path;
    }

    private void showAgentsPath(Text control, String source) {
        if (!agentsPathsReady) {
            control.setText(UiMessages.text(selectedUiLanguage(), "preference.agents.resolvingPaths"));
            return;
        }
        try {
            String value = AgentsMdSupport.resolvePath(source, "", agentsWorkspaceRoot,
                    agentsProcessWorkingDirectory).toString();
            control.setText(value);
            control.setToolTipText(value);
        } catch (RuntimeException error) {
            control.setText(UiMessages.text(selectedUiLanguage(), "preference.agents.pathUnavailable"));
        }
    }

    private String selectedAgentsSource() {
        if (customAgentsMode != null && customAgentsMode.getSelection()) {
            return PreferenceConstants.AGENTS_MD_SOURCE_CUSTOM;
        }
        return codexHomeAgentsMode != null && codexHomeAgentsMode.getSelection()
                ? PreferenceConstants.AGENTS_MD_SOURCE_CODEX_HOME
                : PreferenceConstants.AGENTS_MD_SOURCE_WORKSPACE;
    }

    private void selectAgentsSource(String source) {
        boolean custom = PreferenceConstants.AGENTS_MD_SOURCE_CUSTOM.equals(source);
        boolean codexHome = PreferenceConstants.AGENTS_MD_SOURCE_CODEX_HOME.equals(source);
        // The path widgets separate the radio buttons; explicitly keep one
        // choice selected on every SWT platform.
        workspaceAgentsMode.setSelection(!custom && !codexHome);
        codexHomeAgentsMode.setSelection(codexHome);
        customAgentsMode.setSelection(custom);
        updateAgentsSelection();
    }

    private void loadAgentsSelection(String source, String customPath) {
        selectAgentsSource(source);
        customAgentsPath.setText(customPath == null ? "" : customPath);
        updateAgentsSelection();
    }

    private void updateAgentsSelection() {
        if (agentsFileStatus == null || agentsFileStatus.isDisposed()) {
            return;
        }
        boolean custom = customAgentsMode.getSelection();
        customAgentsPath.setEnabled(custom);
        browseAgentsFile.setEnabled(custom);
        long generation = ++agentsValidationGeneration;
        if (!agentsPathsReady) {
            setAgentsStatus("preference.agents.resolvingPaths", false);
            setValid(false);
            return;
        }
        Path path;
        try {
            path = AgentsMdSupport.resolvePath(
                    selectedAgentsSource(), customAgentsPath.getText().trim(), agentsWorkspaceRoot,
                    agentsProcessWorkingDirectory);
        } catch (RuntimeException error) {
            setAgentsStatus("preference.agents.invalidPath", true, safeMessage(error));
            setValid(false);
            return;
        }
        setAgentsStatus("preference.agents.checking", false);
        // An implicit absent file is allowed; an explicit choice must be checked
        // before Apply/OK or a preference-page Connect can persist it.
        setValid(!custom);
        SwtUiScheduler scheduler = uiScheduler;
        if (scheduler == null) {
            return;
        }
        scheduler.timer(180, () -> {
            if (generation != agentsValidationGeneration) {
                return;
            }
            CompletableFuture.supplyAsync(() -> inspectAgentsFile(path, custom))
                    .whenComplete((check, error) -> preferenceUi(() -> {
                        if (generation != agentsValidationGeneration) {
                            return;
                        }
                        if (error != null) {
                            setAgentsStatus("preference.agents.unreadable", true, path.toString());
                            setValid(false);
                        } else {
                            setAgentsStatus(check.messageKey(), !check.valid(), path.toString());
                            setValid(check.valid());
                        }
                        agentsFileStatus.getParent().layout(true, true);
                    }));
        }, null);
    }

    private static AgentsFileCheck inspectAgentsFile(Path path, boolean custom) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            if (!attributes.isRegularFile()) {
                return new AgentsFileCheck(false, "preference.agents.notFile");
            }
            if (!Files.isReadable(path)) {
                return new AgentsFileCheck(false, "preference.agents.unreadable");
            }
            if (attributes.size() > AgentsMdSupport.MAX_BYTES) {
                return new AgentsFileCheck(false, "preference.agents.tooLarge");
            }
            return new AgentsFileCheck(true, attributes.size() == 0
                    ? "preference.agents.empty" : "preference.agents.ready");
        } catch (java.nio.file.NoSuchFileException error) {
            return new AgentsFileCheck(!custom, custom
                    ? "preference.agents.customMissing" : "preference.agents.optionalMissing");
        } catch (IOException | SecurityException error) {
            return new AgentsFileCheck(false, "preference.agents.unreadable");
        }
    }

    private void setAgentsStatus(String key, boolean error, Object... arguments) {
        agentsStatusKey = key;
        agentsStatusArguments = arguments;
        agentsStatusError = error;
        refreshAgentsStatus();
    }

    private void refreshAgentsStatus() {
        if (agentsFileStatus == null || agentsFileStatus.isDisposed()) {
            return;
        }
        String message = UiMessages.text(selectedUiLanguage(), agentsStatusKey, agentsStatusArguments);
        agentsFileStatus.setText(message);
        setErrorMessage(agentsStatusError ? message : null);
    }

    private void browseAgentsFile() {
        FileDialog dialog = new FileDialog(getShell(), SWT.OPEN);
        dialog.setText(UiMessages.text(selectedUiLanguage(), "preference.agents.browseTitle"));
        dialog.setFilterExtensions(new String[] { "*", "*.md" });
        dialog.setFilterNames(new String[] {
                UiMessages.text(selectedUiLanguage(), "preference.agents.allFiles"),
                UiMessages.text(selectedUiLanguage(), "preference.agents.markdownFiles") });
        if (!customAgentsPath.getText().isBlank()) {
            try {
                Path path = AgentsMdSupport.resolvePath(PreferenceConstants.AGENTS_MD_SOURCE_CUSTOM,
                        customAgentsPath.getText().trim(), agentsWorkspaceRoot, agentsProcessWorkingDirectory);
                if (path.getParent() != null) {
                    dialog.setFilterPath(path.getParent().toString());
                }
                if (path.getFileName() != null) {
                    dialog.setFileName(path.getFileName().toString());
                }
            } catch (RuntimeException ignored) {
                // The picker remains available to correct an invalid typed path.
            }
        }
        String selected = dialog.open();
        if (selected != null) {
            customAgentsPath.setText(selected);
        }
    }

    private record AgentsFileCheck(boolean valid, String messageKey) {
    }

    private void createExistingGroup(Composite root) {
        existingGroup = new Group(root, SWT.NONE);
        UiMessages.bindText(existingGroup, "preference.existingGroup");
        existingGroup.setLayout(new GridLayout(3, false));
        existingGroup.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        Label pathLabel = new Label(existingGroup, SWT.NONE);
        UiMessages.bindText(pathLabel, "preference.executablePath");
        executable = new Text(existingGroup, SWT.BORDER);
        executable.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        Button browse = new Button(existingGroup, SWT.PUSH);
        UiMessages.bindText(browse, "preference.browse");
        browse.addListener(SWT.Selection, event -> browseExecutable());

        Label hint = new Label(existingGroup, SWT.WRAP);
        UiMessages.bindText(hint, "preference.existingHint");
        GridData hintData = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
        hintData.widthHint = 640;
        hint.setLayoutData(hintData);

        Composite actions = new Composite(existingGroup, SWT.NONE);
        actions.setLayout(new GridLayout(2, false));
        actions.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 3, 1));
        Button detect = new Button(actions, SWT.PUSH);
        UiMessages.bindText(detect, "preference.detectAndUse");
        detect.addListener(SWT.Selection, event -> detectExisting());
        Button test = new Button(actions, SWT.PUSH);
        UiMessages.bindText(test, "preference.testExisting");
        test.addListener(SWT.Selection, event -> testResolution(resolveExisting()));

        existingStatus = new Label(existingGroup, SWT.WRAP);
        UiMessages.bindText(existingStatus, "preference.notTested");
        existingStatus.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
    }

    private void createManagedGroup(Composite root) {
        managedGroup = new Group(root, SWT.NONE);
        UiMessages.bindText(managedGroup, "preference.managedGroup");
        managedGroup.setLayout(new GridLayout(3, false));
        managedGroup.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        Label versionLabel = new Label(managedGroup, SWT.NONE);
        UiMessages.bindText(versionLabel, "preference.version");
        managedVersion = new Text(managedGroup, SWT.BORDER);
        managedVersion.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        Label versionHint = new Label(managedGroup, SWT.NONE);
        UiMessages.bindText(versionHint, "preference.versionExample");

        Label security = new Label(managedGroup, SWT.WRAP);
        UiMessages.bindText(security, "preference.managedSecurity");
        GridData securityData = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
        securityData.widthHint = 640;
        security.setLayoutData(securityData);

        Composite actions = new Composite(managedGroup, SWT.NONE);
        actions.setLayout(new GridLayout(3, false));
        actions.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 3, 1));
        Button download = new Button(actions, SWT.PUSH);
        UiMessages.bindText(download, "preference.downloadUpdate");
        download.addListener(SWT.Selection, event -> downloadManaged());
        Button remove = new Button(actions, SWT.PUSH);
        UiMessages.bindText(remove, "preference.removeVersion");
        remove.addListener(SWT.Selection, event -> removeManaged());
        Button test = new Button(actions, SWT.PUSH);
        UiMessages.bindText(test, "preference.testManaged");
        test.addListener(SWT.Selection, event -> testResolution(resolveManaged()));

        managedStatus = new Label(managedGroup, SWT.WRAP);
        managedStatus.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
    }

    private void createConnectionGroup(Composite root) {
        Group connection = new Group(root, SWT.NONE);
        UiMessages.bindText(connection, "preference.connectionGroup");
        connection.setLayout(new GridLayout(6, false));
        connection.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        Button connectPreferenceButton = new Button(connection, SWT.PUSH);
        UiMessages.bindText(connectPreferenceButton, "preference.connectRefresh");
        connectPreferenceButton.addListener(SWT.Selection, event -> connectFromPreferences());

        Button chatGpt = new Button(connection, SWT.PUSH);
        UiMessages.bindText(chatGpt, "preference.signInChatGpt");
        chatGpt.addListener(SWT.Selection, event -> loginChatGptFromPreferences());

        Button apiKey = new Button(connection, SWT.PUSH);
        UiMessages.bindText(apiKey, "preference.signInApiKey");
        apiKey.addListener(SWT.Selection, event -> loginApiKeyFromPreferences());

        Button signOut = new Button(connection, SWT.PUSH);
        UiMessages.bindText(signOut, "preference.signOut");
        signOut.addListener(SWT.Selection, event -> logoutFromPreferences());

        accountButtons = List.of(connectPreferenceButton, chatGpt, apiKey, signOut);
        Button openView = new Button(connection, SWT.PUSH);
        UiMessages.bindText(openView, "preference.openView");
        openView.addListener(SWT.Selection, event -> {
            try {
                var window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
                if (window == null || window.getActivePage() == null) {
                    throw new IllegalStateException("No active Eclipse workbench page");
                }
                window.getActivePage().showView("jp.updateit.editroom.mcchappy.ui.views.mcchappy");
            } catch (Exception error) {
                MessageDialog.openError(getShell(), "Open Codex View failed", safeMessage(error));
            }
        });

        connectionStatus = new Label(connection, SWT.WRAP);
        UiMessages.bindText(connectionStatus, "preference.notConnected");
        connectionStatus.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
    }

    /** Display: language, conversation font, WebView rendering and view font size. */
    private void createDisplayGroup(Composite root) {
        Group general = new Group(root, SWT.NONE);
        UiMessages.bindText(general, "preference.displayGroup");
        general.setLayout(new GridLayout(2, false));
        general.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        Label languageLabel = new Label(general, SWT.NONE);
        UiMessages.bindText(languageLabel, "preference.language");
        uiLanguage = new Combo(general, SWT.DROP_DOWN | SWT.READ_ONLY);
        uiLanguage.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        uiLanguage.addListener(SWT.Selection, event -> previewLanguage(selectedUiLanguage()));

        Label languageHint = new Label(general, SWT.WRAP);
        UiMessages.bindText(languageHint, "preference.language.hint");
        GridData languageHintData = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
        languageHintData.widthHint = 640;
        languageHint.setLayoutData(languageHintData);

        Label pathLabel = new Label(general, SWT.NONE);
        UiMessages.bindText(pathLabel, "preference.changedFilePath");
        changedFilePath = new Combo(general, SWT.DROP_DOWN | SWT.READ_ONLY);
        changedFilePath.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        UiMessages.bindToolTip(changedFilePath, "preference.changedFilePath.hint");

        Label explorerLabel = new Label(general, SWT.NONE);
        UiMessages.bindText(explorerLabel, "preference.explorerTarget");
        explorerTarget = new Combo(general, SWT.DROP_DOWN | SWT.READ_ONLY);
        explorerTarget.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        explorerTarget.setItems("Project Explorer", "Package Explorer");
        UiMessages.bindToolTip(explorerTarget, "preference.explorerTarget.hint");

        webPreference = new WebTranscriptPreference(general, getPreferenceStore(), () -> {
            updateFontEnablement();
            if (getContainer() != null) getContainer().updateButtons();
        });
        chatFontTitle = new Label(general, SWT.NONE);
        UiMessages.bindText(chatFontTitle, "preference.conversationFont");
        fontControls = new Composite(general, SWT.NONE);
        fontControls.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        fontControls.setLayout(new GridLayout(3, false));
        chatFontLabel = new Label(fontControls, SWT.BORDER);
        chatFontLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        Button chooseFont = new Button(fontControls, SWT.PUSH);
        UiMessages.bindText(chooseFont, "preference.choose");
        chooseFont.addListener(SWT.Selection, event -> chooseChatFont());
        Button resetFont = new Button(fontControls, SWT.PUSH);
        UiMessages.bindText(resetFont, "preference.workbenchDefault");
        resetFont.addListener(SWT.Selection, event -> {
            chatFontData = "";
            updateFontLabel();
        });

        updateFontEnablement();

        Label chatSizeTitle = new Label(general, SWT.NONE);
        UiMessages.bindText(chatSizeTitle, "preference.conversationSize");
        chatFontSize = new Combo(general, SWT.DROP_DOWN | SWT.READ_ONLY);
        chatFontSize.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
        chatFontSize.add(UiMessages.text("preference.workbenchDefault"));
        for (int size = 6; size <= 72; size++) chatFontSize.add(size + " pt");
        Label uiFontSizeTitle = new Label(general, SWT.NONE);
        UiMessages.bindText(uiFontSizeTitle, "preference.uiFontSize");
        uiFontSize = new Combo(general, SWT.DROP_DOWN | SWT.READ_ONLY);
        uiFontSize.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
        UiMessages.bindToolTip(uiFontSize, "preference.uiFontSize.tooltip");
        setUiFontSizeItems();

    }

    /** Defaults for new conversations: model, reasoning effort, Fast, Plan completion, parallelism. */
    private void createModelGroup(Composite root) {
        Group general = new Group(root, SWT.NONE);
        UiMessages.bindText(general, "preference.modelGroup");
        general.setLayout(new GridLayout(2, false));
        general.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        Label modelSelectionModeLabel = new Label(general, SWT.NONE);
        UiMessages.bindText(modelSelectionModeLabel, "preference.modelSelectionMode");
        modelSelectionMode = new Combo(general, SWT.DROP_DOWN | SWT.READ_ONLY);
        modelSelectionMode.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        modelSelectionMode.addListener(SWT.Selection, event -> updateModelPreferenceEnablement());

        defaultModelLabel = new Label(general, SWT.NONE);
        UiMessages.bindText(defaultModelLabel, "preference.defaultModel");
        defaultModel = new Combo(general, SWT.DROP_DOWN);
        defaultModel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        UiMessages.bindToolTip(defaultModel, "preference.defaultModel.tooltip");
        defaultModel.addListener(SWT.Selection, event -> updateDefaultEffortChoices());

        Label effortSelectionModeLabel = new Label(general, SWT.NONE);
        UiMessages.bindText(effortSelectionModeLabel, "preference.effortSelectionMode");
        effortSelectionMode = new Combo(general, SWT.DROP_DOWN | SWT.READ_ONLY);
        effortSelectionMode.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        effortSelectionMode.addListener(SWT.Selection, event -> updateEffortPreferenceEnablement());

        defaultEffortLabel = new Label(general, SWT.NONE);
        UiMessages.bindText(defaultEffortLabel, "preference.defaultEffort");
        defaultEffort = new Combo(general, SWT.DROP_DOWN | SWT.READ_ONLY);
        UiMessages.bindToolTip(defaultEffort, "preference.defaultEffort.tooltip");
        defaultEffort.setItems(UiMessages.text("preference.modelDefault"), "minimal", "low", "medium", "high", "xhigh", "max", "ultra", "persistent");
        defaultEffort.select(0);

        Label parallelLabel = new Label(general, SWT.NONE);
        UiMessages.bindText(parallelLabel, "preference.maxParallelTurns");
        maxParallelTurns = new Spinner(general, SWT.BORDER);
        maxParallelTurns.setMinimum(1);
        maxParallelTurns.setMaximum(PreferenceConstants.HARD_MAX_PARALLEL_TURNS);
        UiMessages.bindToolTip(maxParallelTurns, "preference.maxParallelTurns.tooltip");

        fastModeEnabled = new Button(general, SWT.CHECK);
        UiMessages.bindText(fastModeEnabled, "preference.fastMode");
        UiMessages.bindToolTip(fastModeEnabled, "preference.fastMode.tooltip");
        fastModeEnabled.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));

        Label planCompletionBehaviorLabel = new Label(general, SWT.NONE);
        UiMessages.bindText(planCompletionBehaviorLabel, "preference.planCompletionBehavior");
        planCompletionBehavior = new Combo(general, SWT.DROP_DOWN | SWT.READ_ONLY);
        planCompletionBehavior.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        Label startupHint = new Label(general, SWT.WRAP);
        UiMessages.bindText(startupHint, "preference.startupHint");
        GridData startupHintData = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
        startupHintData.widthHint = 640;
        startupHint.setLayoutData(startupHintData);
    }

    /** What Codex may touch outside the plain request/response flow. */
    private void createPermissionsGroup(Composite root) {
        Group general = new Group(root, SWT.NONE);
        UiMessages.bindText(general, "preference.permissionsGroup");
        general.setLayout(new GridLayout(2, false));
        general.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        allowOutsideWorkspaceReads = new Button(general, SWT.CHECK);
        UiMessages.bindText(allowOutsideWorkspaceReads, "preference.allowOutsideWorkspaceReads");
        allowOutsideWorkspaceReads.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        UiMessages.bindToolTip(allowOutsideWorkspaceReads, "preference.allowOutsideWorkspaceReads.tooltip");

        Label fileAccessHint = new Label(general, SWT.WRAP);
        UiMessages.bindText(fileAccessHint, "preference.allowOutsideWorkspaceReads.hint");
        GridData fileAccessHintData = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
        fileAccessHintData.widthHint = 640;
        fileAccessHint.setLayoutData(fileAccessHintData);

        confirmInScopeFileChanges = new Button(general, SWT.CHECK);
        UiMessages.bindText(confirmInScopeFileChanges, "preference.confirmInScopeFileChanges");
        confirmInScopeFileChanges.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        UiMessages.bindToolTip(confirmInScopeFileChanges, "preference.confirmInScopeFileChanges.tooltip");
        computerUseEnabled = new Button(general, SWT.CHECK);
        UiMessages.bindText(computerUseEnabled, "preference.computerUse");
        computerUseEnabled.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        UiMessages.bindToolTip(computerUseEnabled, "preference.computerUse.tooltip");
        browserAutomationEnabled = new Button(general, SWT.CHECK);
        UiMessages.bindText(browserAutomationEnabled, "preference.browserAutomation");
        browserAutomationEnabled.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        UiMessages.bindToolTip(browserAutomationEnabled, "preference.browserAutomation.tooltip");

    }

    /** Advanced: App Server request timeouts. */
    private void createTimeoutGroup(Composite root) {
        Group general = new Group(root, SWT.NONE);
        UiMessages.bindText(general, "preference.timeoutGroup");
        general.setLayout(new GridLayout(2, false));
        general.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        Label timeoutLabel = new Label(general, SWT.NONE);
        UiMessages.bindText(timeoutLabel, "preference.rpcTimeout");
        timeout = new Spinner(general, SWT.BORDER);
        timeout.setMinimum(5);
        timeout.setMaximum(600);

        Label historyTimeoutLabel = new Label(general, SWT.NONE);
        UiMessages.bindText(historyTimeoutLabel, "preference.historyTimeout");
        historyTimeout = new Spinner(general, SWT.BORDER);
        historyTimeout.setMinimum(30);
        historyTimeout.setMaximum(1800);

        saveActivity = new Button(general, SWT.CHECK | SWT.WRAP);
        UiMessages.bindText(saveActivity, "preference.saveActivity");
        saveActivity.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1));

        Label timeoutHint = new Label(general, SWT.WRAP);
        UiMessages.bindText(timeoutHint, "preference.timeoutHint");
        GridData timeoutHintData = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
        timeoutHintData.widthHint = 640;
        timeoutHint.setLayoutData(timeoutHintData);
    }

    private void createMultipleAgentsGroup(Composite root) {
        Group group = new Group(root, SWT.NONE);
        UiMessages.bindText(group, "preference.multipleGroup");
        group.setLayout(new GridLayout(2, false));
        group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        Label maxLabel = new Label(group, SWT.NONE);
        UiMessages.bindText(maxLabel, "preference.multiple.maxWorkers");
        multipleMaxWorkers = new Spinner(group, SWT.BORDER);
        multipleMaxWorkers.setMinimum(PreferenceConstants.MIN_MULTIPLE_MAX_WORKERS);
        multipleMaxWorkers.setMaximum(PreferenceConstants.HARD_MAX_MULTIPLE_WORKERS);
        UiMessages.bindToolTip(multipleMaxWorkers, "preference.multiple.maxWorkers.tooltip");

        Label workerModelLabel = new Label(group, SWT.NONE);
        UiMessages.bindText(workerModelLabel, "preference.multiple.workerModel");
        multipleWorkerModel = new Combo(group, SWT.DROP_DOWN);
        multipleWorkerModel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        UiMessages.bindToolTip(multipleWorkerModel, "preference.multiple.modelTooltip");
        Label workerEffortLabel = new Label(group, SWT.NONE);
        UiMessages.bindText(workerEffortLabel, "preference.multiple.workerEffort");
        multipleWorkerEffort = new Combo(group, SWT.DROP_DOWN | SWT.READ_ONLY);
        Label workerFastLabel = new Label(group, SWT.NONE);
        UiMessages.bindText(workerFastLabel, "preference.multiple.workerFast");
        multipleWorkerFast = new Combo(group, SWT.DROP_DOWN | SWT.READ_ONLY);

        Label advisorModelLabel = new Label(group, SWT.NONE);
        UiMessages.bindText(advisorModelLabel, "preference.multiple.advisorModel");
        multipleAdvisorModel = new Combo(group, SWT.DROP_DOWN);
        multipleAdvisorModel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        UiMessages.bindToolTip(multipleAdvisorModel, "preference.multiple.modelTooltip");
        Label advisorEffortLabel = new Label(group, SWT.NONE);
        UiMessages.bindText(advisorEffortLabel, "preference.multiple.advisorEffort");
        multipleAdvisorEffort = new Combo(group, SWT.DROP_DOWN | SWT.READ_ONLY);
        Label advisorFastLabel = new Label(group, SWT.NONE);
        UiMessages.bindText(advisorFastLabel, "preference.multiple.advisorFast");
        multipleAdvisorFast = new Combo(group, SWT.DROP_DOWN | SWT.READ_ONLY);

        multipleWorkerModel.addListener(SWT.Selection, event ->
                refreshMultipleEfforts(multipleWorkerModel, multipleWorkerEffort, selectedMultipleEffort(multipleWorkerEffort)));
        multipleWorkerModel.addListener(SWT.FocusOut, event ->
                refreshMultipleEfforts(multipleWorkerModel, multipleWorkerEffort, selectedMultipleEffort(multipleWorkerEffort)));
        multipleAdvisorModel.addListener(SWT.Selection, event ->
                refreshMultipleEfforts(multipleAdvisorModel, multipleAdvisorEffort, selectedMultipleEffort(multipleAdvisorEffort)));
        multipleAdvisorModel.addListener(SWT.FocusOut, event ->
                refreshMultipleEfforts(multipleAdvisorModel, multipleAdvisorEffort, selectedMultipleEffort(multipleAdvisorEffort)));

        multipleArchiveChildThreads = new Button(group, SWT.CHECK);
        UiMessages.bindText(multipleArchiveChildThreads, "preference.multiple.archiveChildThreads");
        UiMessages.bindToolTip(multipleArchiveChildThreads, "preference.multiple.archiveChildThreads.tooltip");
        multipleArchiveChildThreads.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));

        Label hint = new Label(group, SWT.WRAP);
        UiMessages.bindText(hint, "preference.multiple.hint");
        GridData hintData = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
        hintData.widthHint = 640;
        hint.setLayoutData(hintData);
    }

    private void loadMultipleAgentSettings(int maxWorkers, String workerModel, String workerEffort, String workerFast,
            String advisorModel, String advisorEffort, String advisorFast) {
        multipleMaxWorkers.setSelection(PreferenceConstants.effectiveMultipleMaxWorkers(maxWorkers));
        fillMultipleModels(multipleWorkerModel, workerModel);
        fillMultipleModels(multipleAdvisorModel, advisorModel);
        refreshMultipleEfforts(multipleWorkerModel, multipleWorkerEffort, workerEffort);
        refreshMultipleEfforts(multipleAdvisorModel, multipleAdvisorEffort, advisorEffort);
        fillMultipleFast(multipleWorkerFast, workerFast);
        fillMultipleFast(multipleAdvisorFast, advisorFast);
    }

    /** Fast mode per role: "@parent" = same as the lead agent, "on" = priority, "off" = standard. */
    private void fillMultipleFast(Combo combo, String value) {
        if (combo == null || combo.isDisposed()) return;
        List<String> values = List.of(PreferenceConstants.MULTIPLE_FAST_INHERIT,
                PreferenceConstants.MULTIPLE_FAST_ON, PreferenceConstants.MULTIPLE_FAST_OFF);
        combo.setItems(new String[] {
                UiMessages.text("preference.multiple.fastInherit"),
                UiMessages.text("preference.multiple.fastOn"),
                UiMessages.text("preference.multiple.fastOff")});
        combo.setData(values);
        int index = values.indexOf(value == null ? "" : value.trim());
        combo.select(index < 0 ? 0 : index);
    }

    private String selectedMultipleFast(Combo combo) {
        if (combo == null || combo.isDisposed()) return PreferenceConstants.MULTIPLE_FAST_INHERIT;
        Object data = combo.getData();
        int index = combo.getSelectionIndex();
        if (data instanceof List<?> values && index >= 0 && index < values.size()) {
            return String.valueOf(values.get(index));
        }
        return PreferenceConstants.MULTIPLE_FAST_INHERIT;
    }

    private void fillMultipleModels(Combo combo, String selectedModel) {
        if (combo == null || combo.isDisposed()) return;
        combo.removeAll();
        combo.add(UiMessages.text("preference.multiple.inheritModel"));
        for (ModelInfo model : availableModels) combo.add(model.id());
        String value = selectedModel == null ? "" : selectedModel.trim();
        if (value.isEmpty()) combo.select(0);
        else combo.setText(value);
    }

    /** "" = inherit the lead's model. */
    private String selectedMultipleModel(Combo combo) {
        String text = combo.getText().trim();
        return combo.getSelectionIndex() == 0 || text.isEmpty()
                || text.equals(UiMessages.text("preference.multiple.inheritModel")) ? "" : text;
    }

    private void refreshMultipleEfforts(Combo modelCombo, Combo effortCombo, String preferred) {
        if (effortCombo == null || effortCombo.isDisposed()) return;
        ArrayList<String> values = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        values.add(PreferenceConstants.MULTIPLE_EFFORT_INHERIT);
        labels.add(UiMessages.text("preference.multiple.inheritEffort"));
        values.add("");
        labels.add(UiMessages.text("preference.modelDefault"));
        String model = selectedMultipleModel(modelCombo);
        ModelInfo selected = availableModels.stream().filter(info -> info.id().equals(model)).findFirst().orElse(null);
        List<String> efforts = selected == null
                ? List.of("minimal", "low", "medium", "high", "xhigh", "max")
                : ProtocolAdapters.reasoningEfforts(selected);
        for (String effort : efforts) {
            if (effort != null && !effort.isBlank() && !values.contains(effort)) {
                values.add(effort);
                labels.add(effort);
            }
        }
        String wanted = preferred == null ? PreferenceConstants.MULTIPLE_EFFORT_INHERIT : preferred;
        if (!values.contains(wanted)) {
            values.add(wanted); // Keep a stored value visible rather than silently replacing it.
            labels.add(wanted);
        }
        effortCombo.setItems(labels.toArray(String[]::new));
        effortCombo.setData(values);
        effortCombo.select(values.indexOf(wanted));
    }

    private String selectedMultipleEffort(Combo effortCombo) {
        if (effortCombo == null || effortCombo.isDisposed()) return PreferenceConstants.MULTIPLE_EFFORT_INHERIT;
        Object data = effortCombo.getData();
        int index = effortCombo.getSelectionIndex();
        if (data instanceof List<?> values && index >= 0 && index < values.size()) {
            return String.valueOf(values.get(index));
        }
        return PreferenceConstants.MULTIPLE_EFFORT_INHERIT;
    }

    private void storeMultipleAgentSettings(IPreferenceStore store) {
        store.setValue(PreferenceConstants.MULTIPLE_MAX_WORKERS, multipleMaxWorkers.getSelection());
        store.setValue(PreferenceConstants.MULTIPLE_WORKER_MODEL, selectedMultipleModel(multipleWorkerModel));
        store.setValue(PreferenceConstants.MULTIPLE_WORKER_EFFORT, selectedMultipleEffort(multipleWorkerEffort));
        store.setValue(PreferenceConstants.MULTIPLE_ADVISOR_MODEL, selectedMultipleModel(multipleAdvisorModel));
        store.setValue(PreferenceConstants.MULTIPLE_ADVISOR_EFFORT, selectedMultipleEffort(multipleAdvisorEffort));
        store.setValue(PreferenceConstants.MULTIPLE_WORKER_FAST, selectedMultipleFast(multipleWorkerFast));
        store.setValue(PreferenceConstants.MULTIPLE_ADVISOR_FAST, selectedMultipleFast(multipleAdvisorFast));
        store.setValue(PreferenceConstants.MULTIPLE_ARCHIVE_CHILD_THREADS, multipleArchiveChildThreads.getSelection());
    }

    private void createContextModeGroup(Composite root) {
        Group group = new Group(root, SWT.NONE);
        UiMessages.bindText(group, "preference.contextGroup");
        group.setLayout(new GridLayout(3, false));
        group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        contextModeEnabled = new Button(group, SWT.CHECK);
        UiMessages.bindText(contextModeEnabled, "preference.contextEnabled");
        contextModeEnabled.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        contextModeEnabled.addListener(SWT.Selection, event -> updateContextModeEnablement());

        Label runtimeCommandLabel = new Label(group, SWT.NONE);
        UiMessages.bindText(runtimeCommandLabel, "preference.runtimeCommand");
        contextModeCommand = new Text(group, SWT.BORDER);
        contextModeCommand.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        Button browse = new Button(group, SWT.PUSH);
        UiMessages.bindText(browse, "preference.browse");
        browse.addListener(SWT.Selection, event -> browseContextModeRuntime());

        Label packageVersionLabel = new Label(group, SWT.NONE);
        UiMessages.bindText(packageVersionLabel, "preference.packageVersion");
        contextModeVersion = new Text(group, SWT.BORDER);
        contextModeVersion.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        UiMessages.bindToolTip(contextModeVersion, "preference.packageVersion.tooltip");
        Button detect = new Button(group, SWT.PUSH);
        UiMessages.bindText(detect, "preference.detect");
        detect.addListener(SWT.Selection, event -> detectContextModeRuntime());

        contextModeControls = List.of(runtimeCommandLabel, contextModeCommand, browse,
                packageVersionLabel, contextModeVersion, detect);
        contextModeStatus = new Label(group, SWT.WRAP);
        contextModeStatus.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
        UiMessages.bindText(contextModeStatus, "preference.contextStatus");
    }

    private void browseContextModeRuntime() {
        FileDialog dialog = new FileDialog(getShell(), SWT.OPEN);
        dialog.setText("Select context-mode, npx, bunx, or bun executable");
        String selected = dialog.open();
        if (selected != null) {
            contextModeCommand.setText(selected);
            updateContextModeStatus("Selected: " + selected);
        }
    }

    private void detectContextModeRuntime() {
        String detected = ContextModeRuntime.detectCommand();
        if (detected.isBlank()) {
            updateContextModeStatus("No system context-mode, npx, bunx, or bun runtime was detected. A private Bun runtime will be downloaded automatically when connecting.");
            MessageDialog.openWarning(getShell(), "Context-mode runtime not found",
                    "No system context-mode, npx, bunx, or bun executable was found. Bun will be downloaded automatically when connecting.");
            return;
        }
        contextModeCommand.setText(detected);
        updateContextModeStatus("Detected: " + detected);
    }

    private void updateContextModeEnablement() {
        boolean enabled = contextModeEnabled.getSelection();
        for (Control control : contextModeControls) control.setEnabled(enabled);
    }

    private void updateContextModeStatus(String value) {
        if (contextModeStatus != null && !contextModeStatus.isDisposed()) {
            contextModeStatus.setText(value == null ? "" : value);
            contextModeStatus.getParent().layout(true, true);
        }
    }

    private void createEclipseToolsGroup(Composite root) {
        Group tools = new Group(root, SWT.NONE);
        UiMessages.bindText(tools, "preference.eclipseToolsGroup");
        tools.setLayout(new GridLayout(1, false));
        tools.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        eclipseToolsStatus = new Label(tools, SWT.WRAP);
        eclipseToolsStatus.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        eclipseToolsEnabled = new Button(tools, SWT.CHECK);
        UiMessages.bindText(eclipseToolsEnabled, "preference.eclipseToolsEnabled");
        eclipseToolsEnabled.addListener(SWT.Selection, event -> {
            if (eclipseToolsEnabled.getSelection()
                    && !dependenciesTool.getSelection()
                    && !formatTool.getSelection()
                    && !organizeImportsTool.getSelection()
                    && !problemsTool.getSelection()
                    && !cleanProjectBuildTool.getSelection()) {
                dependenciesTool.setSelection(true);
                problemsTool.setSelection(true);
            }
            updateEclipseToolEnablement();
        });

        dependenciesTool = new Button(tools, SWT.CHECK);
        UiMessages.bindText(dependenciesTool, "preference.toolDependencies");
        formatTool = new Button(tools, SWT.CHECK);
        UiMessages.bindText(formatTool, "preference.toolFormat");
        organizeImportsTool = new Button(tools, SWT.CHECK);
        UiMessages.bindText(organizeImportsTool, "preference.toolImports");
        problemsTool = new Button(tools, SWT.CHECK);
        UiMessages.bindText(problemsTool, "preference.toolProblems");
        cleanProjectBuildTool = new Button(tools, SWT.CHECK);
        UiMessages.bindText(cleanProjectBuildTool, "preference.toolCleanProjectBuild");

        Label warning = new Label(tools, SWT.WRAP);
        UiMessages.bindText(warning, "preference.eclipseToolsWarning");
        GridData warningData = new GridData(SWT.FILL, SWT.TOP, true, false);
        warningData.widthHint = 640;
        warning.setLayoutData(warningData);
    }

    private void updateEclipseToolEnablement() {
        EclipseToolSupport support = CodexPlugin.requireDefault().eclipseToolSupport();
        Set<String> available = support.availableTools();
        boolean providerAvailable = !available.isEmpty();
        if (eclipseToolsStatus != null && !eclipseToolsStatus.isDisposed()) {
            eclipseToolsStatus.setText(support.availabilityMessage());
        }
        eclipseToolsEnabled.setEnabled(providerAvailable);
        boolean enabled = providerAvailable && eclipseToolsEnabled.getSelection();
        dependenciesTool.setEnabled(enabled && available.contains(EclipseDynamicTools.INSPECT_DEPENDENCIES));
        formatTool.setEnabled(enabled && available.contains(EclipseDynamicTools.FORMAT_JAVA_FILE));
        organizeImportsTool.setEnabled(enabled && available.contains(EclipseDynamicTools.ORGANIZE_IMPORTS));
        problemsTool.setEnabled(enabled && available.contains(EclipseDynamicTools.GET_PROBLEMS));
        cleanProjectBuildTool.setEnabled(
                enabled && available.contains(EclipseDynamicTools.CLEAN_PROJECT_BUILD));
    }

    private void loadValues() {
        changeHistoryExclusions.setText(getPreferenceStore().getString(PreferenceConstants.CHANGE_HISTORY_EXCLUSIONS));
        snapshotStorage.select(WorkspaceChangeCapture.StorageMode.parse(
                getPreferenceStore().getString(PreferenceConstants.SNAPSHOT_STORAGE_MODE)) == WorkspaceChangeCapture.StorageMode.DISK ? 1 : 0);
        snapshotLimitMiB.setSelection(getPreferenceStore().getInt(PreferenceConstants.SNAPSHOT_LIMIT_MIB));
        textFileExtensions.setText(getPreferenceStore().getString(PreferenceConstants.TEXT_FILE_EXTENSIONS));
        IPreferenceStore store = getPreferenceStore();
        String mode = store.getString(PreferenceConstants.RUNTIME_MODE);
        boolean useManaged = mode == null || mode.isBlank()
                || PreferenceConstants.RUNTIME_MODE_MANAGED.equals(mode);
        managedMode.setSelection(useManaged);
        existingMode.setSelection(!useManaged);
        executable.setText(store.getString(PreferenceConstants.EXECUTABLE));
        String version = store.getString(PreferenceConstants.MANAGED_VERSION);
        managedVersion.setText(version.isBlank() ? CodexReleaseInstaller.DEFAULT_VERSION : version);
        timeout.setSelection(store.getInt(PreferenceConstants.REQUEST_TIMEOUT_SECONDS));
        saveActivity.setSelection(store.getBoolean(PreferenceConstants.SAVE_ACTIVITY));
        historyTimeout.setSelection(store.getInt(PreferenceConstants.HISTORY_TIMEOUT_SECONDS));
        maxParallelTurns.setSelection(PreferenceConstants.effectiveMaxParallelTurns(
                store.getInt(PreferenceConstants.MAX_PARALLEL_TURNS)));
        allowOutsideWorkspaceReads.setSelection(
                store.getBoolean(PreferenceConstants.ALLOW_OUTSIDE_WORKSPACE_READS));
        confirmInScopeFileChanges.setSelection(
                store.getBoolean(PreferenceConstants.CONFIRM_IN_SCOPE_FILE_CHANGES));
        computerUseEnabled.setSelection(store.getBoolean(PreferenceConstants.COMPUTER_USE_ENABLED));
        browserAutomationEnabled.setSelection(store.getBoolean(PreferenceConstants.BROWSER_AUTOMATION_ENABLED));
        UiLanguage language = UiMessages.language(store);
        refreshLanguageItems(language, language.selectionIndex());
        loadAgentsSelection(store.getString(PreferenceConstants.AGENTS_MD_SOURCE),
                store.getString(PreferenceConstants.AGENTS_MD_CUSTOM_PATH));
        refreshBehaviorPreferenceItems(language,
                store.getString(PreferenceConstants.MODEL_SELECTION_MODE),
                store.getString(PreferenceConstants.EFFORT_SELECTION_MODE),
                store.getString(PreferenceConstants.PLAN_COMPLETION_BEHAVIOR));
        defaultModel.setText(store.getString(PreferenceConstants.DEFAULT_MODEL));
        selectEffort(store.getString(PreferenceConstants.DEFAULT_EFFORT));
        multipleArchiveChildThreads.setSelection(store.getBoolean(PreferenceConstants.MULTIPLE_ARCHIVE_CHILD_THREADS));
        loadMultipleAgentSettings(store.getInt(PreferenceConstants.MULTIPLE_MAX_WORKERS),
                store.getString(PreferenceConstants.MULTIPLE_WORKER_MODEL),
                store.getString(PreferenceConstants.MULTIPLE_WORKER_EFFORT),
                store.getString(PreferenceConstants.MULTIPLE_WORKER_FAST),
                store.getString(PreferenceConstants.MULTIPLE_ADVISOR_MODEL),
                store.getString(PreferenceConstants.MULTIPLE_ADVISOR_EFFORT),
                store.getString(PreferenceConstants.MULTIPLE_ADVISOR_FAST));
        fastModeEnabled.setSelection(store.getBoolean(PreferenceConstants.FAST_MODE_ENABLED));
        updateModelPreferenceEnablement();
        updateEffortPreferenceEnablement();
        contextModeEnabled.setSelection(store.getBoolean(PreferenceConstants.CONTEXT_MODE_ENABLED));
        contextModeCommand.setText(store.getString(PreferenceConstants.CONTEXT_MODE_COMMAND));
        String contextVersion = store.getString(PreferenceConstants.CONTEXT_MODE_VERSION);
        contextModeVersion.setText(contextVersion == null || contextVersion.isBlank() ? "latest" : contextVersion);
        updateContextModeEnablement();
        eclipseToolsEnabled.setSelection(store.getBoolean(PreferenceConstants.ECLIPSE_TOOLS_ENABLED));
        dependenciesTool.setSelection(store.getBoolean(PreferenceConstants.TOOL_DEPENDENCIES));
        formatTool.setSelection(store.getBoolean(PreferenceConstants.TOOL_FORMAT));
        organizeImportsTool.setSelection(store.getBoolean(PreferenceConstants.TOOL_ORGANIZE_IMPORTS));
        problemsTool.setSelection(store.getBoolean(PreferenceConstants.TOOL_PROBLEMS));
        cleanProjectBuildTool.setSelection(
                store.getBoolean(PreferenceConstants.TOOL_CLEAN_PROJECT_BUILD));
        if (eclipseToolsEnabled.getSelection()
                && !dependenciesTool.getSelection()
                && !formatTool.getSelection()
                && !organizeImportsTool.getSelection()
                && !problemsTool.getSelection()
                && !cleanProjectBuildTool.getSelection()) {
            dependenciesTool.setSelection(true);
            problemsTool.setSelection(true);
        }
        updateEclipseToolEnablement();
        changedFilePath.select(PreferenceConstants.ChangedFilePath.fromPreference(
                store.getString(PreferenceConstants.CHANGED_FILE_PATH)).ordinal());
        explorerTarget.select(PreferenceConstants.EXPLORER_PACKAGE.equals(
                store.getString(PreferenceConstants.EXPLORER_TARGET)) ? 1 : 0);
        chatFontData = store.getString(PreferenceConstants.CHAT_FONT);
        selectChatFontSize(store.getInt(PreferenceConstants.CHAT_FONT_SIZE));
        updateFontLabel();
        selectUiFontSize(store.getInt(PreferenceConstants.UI_FONT_SIZE));
        updateManagedStatus();
        updateModeEnablement();
    }

    private void updateModeEnablement() {
        setEnabledRecursively(existingGroup, existingMode.getSelection());
        setEnabledRecursively(managedGroup, managedMode.getSelection());
    }

    private static void setEnabledRecursively(Composite parent, boolean enabled) {
        parent.setEnabled(enabled);
        for (Control child : parent.getChildren()) {
            child.setEnabled(enabled);
            if (child instanceof Composite composite) {
                setEnabledRecursively(composite, enabled);
            }
        }
    }

    private void browseExecutable() {
        FileDialog dialog = new FileDialog(getShell(), SWT.OPEN);
        dialog.setText("Select Codex CLI or Codex App Server executable");
        String selected = dialog.open();
        if (selected != null) {
            executable.setText(selected);
            existingStatus.setText("Selected: " + selected);
            existingStatus.getParent().layout(true, true);
        }
    }

    private void detectExisting() {
        try {
            CodexExecutableResolver.Resolution resolution = CodexPlugin.getDefault().service()
                    .resolveExistingRuntimeForTest(executable.getText().trim());
            executable.setText(resolution.executable().toString());
            existingStatus.setText(resolution.source() + ": " + resolution.executable());
            existingStatus.getParent().layout(true, true);
            testResolution(Optional.of(resolution));
        } catch (Exception error) {
            existingStatus.setText("Not found: " + error.getMessage());
            existingStatus.getParent().layout(true, true);
            MessageDialog.openError(getShell(), "Codex CLI not found", error.getMessage());
        }
    }

    private Optional<CodexExecutableResolver.Resolution> resolveExisting() {
        try {
            return Optional.of(CodexPlugin.getDefault().service()
                    .resolveExistingRuntimeForTest(executable.getText().trim()));
        } catch (Exception error) {
            MessageDialog.openError(getShell(), "Codex CLI not available", error.getMessage());
            return Optional.empty();
        }
    }

    private Optional<CodexExecutableResolver.Resolution> resolveManaged() {
        try {
            return Optional.of(CodexPlugin.getDefault().service()
                    .resolveManagedRuntimeForTest(managedVersion.getText().trim()));
        } catch (Exception error) {
            MessageDialog.openError(getShell(), "Managed Codex CLI not available", error.getMessage());
            return Optional.empty();
        }
    }

    private void testResolution(Optional<CodexExecutableResolver.Resolution> optional) {
        if (optional.isEmpty()) {
            return;
        }
        CodexExecutableResolver.Resolution resolution = optional.get();
        try {
            List<String> command = CodexCommand.version(resolution.executable().toString());
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            boolean completed = process.waitFor(15, TimeUnit.SECONDS);
            if (!completed) {
                process.destroyForcibly();
                throw new IllegalStateException("Version check timed out");
            }
            String firstLine;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                firstLine = reader.readLine();
            }
            if (process.exitValue() != 0) {
                throw new IllegalStateException("Version check exited with " + process.exitValue()
                        + (firstLine == null ? "" : ": " + firstLine));
            }
            String message = resolution.source() + "\n" + resolution.executable()
                    + (firstLine == null ? "" : "\n" + firstLine);
            MessageDialog.openInformation(getShell(), "Codex runtime test succeeded", message);
        } catch (Exception error) {
            MessageDialog.openError(getShell(), "Codex runtime test failed", error.getMessage());
        }
    }

    private void downloadManaged() {
        String requestedVersion = normalizedManagedVersion(managedVersion.getText());
        CodexUiService service = CodexPlugin.getDefault().service();
        service.managedRuntimeConfigurationChanged();
        CodexReleaseInstaller installer = service.managedInstaller();
        ProgressMonitorDialog progressDialog = new ProgressMonitorDialog(getShell());
        final InstalledRuntime[] installed = new InstalledRuntime[1];
        try {
            progressDialog.run(true, true, monitor -> {
                monitor.beginTask("Downloading Codex CLI " + requestedVersion, 100);
                int[] previous = {0};
                try {
                    installed[0] = installer.install(requestedVersion, new CodexReleaseInstaller.Progress() {
                        @Override
                        public void update(String message, long completed, long total) {
                            monitor.subTask(message);
                            if (total > 0) {
                                int percentage = (int) Math.min(100, (completed * 100) / total);
                                int delta = percentage - previous[0];
                                if (delta > 0) {
                                    monitor.worked(delta);
                                    previous[0] = percentage;
                                }
                            }
                        }

                        @Override
                        public boolean isCancelled() {
                            return monitor.isCanceled();
                        }
                    });
                } catch (CancellationException error) {
                    throw new InterruptedException(error.getMessage());
                } catch (IOException | RuntimeException error) {
                    throw new InvocationTargetException(error);
                } finally {
                    monitor.done();
                }
            });
            if (installed[0] != null) {
                String configuredVersion = CodexExecutableResolver.isLatestVersion(requestedVersion)
                        ? "latest"
                        : installed[0].version();
                managedVersion.setText(configuredVersion);
                managedMode.setSelection(true);
                existingMode.setSelection(false);
                getPreferenceStore().setValue(PreferenceConstants.RUNTIME_MODE, PreferenceConstants.RUNTIME_MODE_MANAGED);
                getPreferenceStore().setValue(PreferenceConstants.MANAGED_VERSION, configuredVersion);
                updateModeEnablement();
                updateManagedStatus();
                testResolution(resolveManaged());
            }
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            MessageDialog.openError(getShell(), "Codex download failed",
                    cause == null ? error.getMessage() : cause.getMessage());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            MessageDialog.openInformation(getShell(), "Codex download", "Download was interrupted.");
        }
    }

    private void removeManaged() {
        CodexUiService service = CodexPlugin.getDefault().service();
        CodexReleaseInstaller installer = service.managedInstaller();
        List<String> installedVersions = installer.installedVersions();
        if (installedVersions.isEmpty()) {
            MessageDialog.openInformation(getShell(), "Remove managed Codex CLI",
                    "No plugin-managed Codex CLI versions are installed in " + installer.installRoot());
            return;
        }

        String activeVersion = installer.findActiveInstalled()
                .map(InstalledRuntime::version)
                .orElse("");
        ListSelectionDialog dialog = new ListSelectionDialog(
                getShell(),
                installedVersions,
                ArrayContentProvider.getInstance(),
                new LabelProvider() {
                    @Override
                    public String getText(Object element) {
                        String version = String.valueOf(element);
                        return version.equals(activeVersion) ? version + " (active)" : version;
                    }
                },
                "Select one or more plugin-managed Codex CLI versions to remove.");
        dialog.setTitle("Remove managed Codex CLI versions");
        if (dialog.open() != Window.OK) {
            return;
        }
        Object[] selected = dialog.getResult();
        if (selected == null || selected.length == 0) {
            return;
        }

        ArrayList<String> versions = new ArrayList<>(selected.length);
        for (Object value : selected) {
            if (value != null) {
                versions.add(value.toString());
            }
        }
        if (versions.isEmpty()) {
            return;
        }
        if (!MessageDialog.openConfirm(getShell(), "Remove managed Codex CLI versions",
                "Remove the selected plugin-managed Codex CLI version(s)?\n\n"
                        + String.join("\n", versions))) {
            return;
        }

        service.managedRuntimeConfigurationChanged();
        try {
            for (String version : versions) {
                installer.remove(version);
            }
            updateManagedStatus();
        } catch (Exception error) {
            MessageDialog.openError(getShell(), "Remove failed", error.getMessage());
        }
    }

    private void updateManagedStatus() {
        String version = managedVersion == null ? "" : managedVersion.getText().trim();
        CodexReleaseInstaller installer = CodexPlugin.getDefault().service().managedInstaller();
        Optional<InstalledRuntime> installed = installer.findInstalled(version);
        String text = installed
                .map(runtime -> "Installed: " + runtime.version() + " at " + runtime.executable())
                .orElse("Not installed. It will be downloaded automatically when Connect, Send, or Account login is used. Managed directory: " + installer.installRoot());
        managedStatus.setText(text);
        managedStatus.getParent().layout(true, true);
    }


    private void connectFromPreferences() {
        if (!persistRuntimeFields()) {
            return;
        }
        setConnectionBusy(true, "Connecting to Codex...");
        CodexUiService service = CodexPlugin.requireDefault().service();
        service.connect()
                .thenCompose(ignored -> service.accountRead()
                        .thenCombine(service.modelList(), ConnectionSnapshot::new))
                .whenComplete((snapshot, error) -> preferenceUi(() -> {
                    setConnectionBusy(false, "");
                    if (error != null) {
                        connectionStatus.setText("Connection failed: " + safeMessage(error));
                        MessageDialog.openError(getShell(), "Codex connection failed", safeMessage(error));
                        return;
                    }
                    applyConnectionSnapshot(snapshot);
                }));
    }

    private void loginChatGptFromPreferences() {
        if (!persistRuntimeFields()) {
            return;
        }
        setConnectionBusy(true, "Starting ChatGPT login...");
        CodexUiService service = CodexPlugin.requireDefault().service();
        service.connect().thenCompose(ignored -> service.loginChatGpt())
                .whenComplete((result, error) -> preferenceUi(() -> {
            setConnectionBusy(false, "");
            if (error != null) {
                connectionStatus.setText("Login failed: " + safeMessage(error));
                MessageDialog.openError(getShell(), "ChatGPT login failed", safeMessage(error));
                return;
            }
            LoginStartResult safe = result == null ? LoginStartResult.empty() : result;
            if (!openChatGptLogin(safe)) {
                return;
            }
            connectionStatus.setText("Complete ChatGPT sign-in, then press Connect / Refresh.");
        }));
    }


    private boolean openChatGptLogin(LoginStartResult result) {
        String authUrl = result == null ? null : result.authUrl();
        if (authUrl != null && !authUrl.isBlank()) {
            if (!Program.launch(authUrl)) {
                MessageDialog.openWarning(getShell(), "Open browser",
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
                MessageDialog.openInformation(getShell(), "ChatGPT device login", message);
            } else {
                MessageDialog.openWarning(getShell(), "Open browser", message);
            }
            return true;
        }

        MessageDialog.openError(getShell(), "ChatGPT login failed",
                "Codex did not return a browser login URL or a device-code login URL.");
        return false;
    }

    private void loginApiKeyFromPreferences() {
        ApiKeyLoginDialog dialog = new ApiKeyLoginDialog(getShell());
        if (dialog.open() != org.eclipse.jface.window.Window.OK) {
            return;
        }
        String key = dialog.apiKey();
        if (key == null || key.isBlank()) {
            return;
        }
        if (!persistRuntimeFields()) {
            return;
        }
        setConnectionBusy(true, "Signing in with API key...");
        CodexUiService service = CodexPlugin.requireDefault().service();
        service.connect().thenCompose(ignored -> service.loginApiKey(key))
                .whenComplete((result, error) -> preferenceUi(() -> {
            setConnectionBusy(false, "");
            if (error != null) {
                connectionStatus.setText("Login failed: " + safeMessage(error));
                MessageDialog.openError(getShell(), "API key login failed", safeMessage(error));
                return;
            }
            connectionStatus.setText("API key accepted. Press Connect / Refresh to reload models.");
        }));
    }

    private void logoutFromPreferences() {
        setConnectionBusy(true, "Signing out...");
        CodexUiService service = CodexPlugin.requireDefault().service();
        service.connect().thenCompose(ignored -> service.logout())
                .whenComplete((result, error) -> preferenceUi(() -> {
            setConnectionBusy(false, "");
            if (error != null) {
                MessageDialog.openError(getShell(), "Sign out failed", safeMessage(error));
                return;
            }
            availableModels = List.of();
            connectionStatus.setText("Signed out.");
        }));
    }

    private void applyConnectionSnapshot(ConnectionSnapshot snapshot) {
        if (snapshot == null) {
            connectionStatus.setText("Connected, but no account or model data was returned.");
            return;
        }
        AccountReadResult account = snapshot.account() == null ? AccountReadResult.empty() : snapshot.account();
        availableModels = snapshot.models() == null || snapshot.models().data() == null
                ? List.of()
                : snapshot.models().data().stream().filter(model -> model != null && !model.hidden()).toList();
        String previousModel = defaultModel.getText().trim();
        defaultModel.removeAll();
        for (ModelInfo model : availableModels) {
            defaultModel.add(model.id());
        }
        // Refresh candidates, not the user's draft. Blank means no fixed model.
        defaultModel.setText(previousModel);
        updateDefaultEffortChoices();
        String workerModel = selectedMultipleModel(multipleWorkerModel);
        String advisorModel = selectedMultipleModel(multipleAdvisorModel);
        String workerEffort = selectedMultipleEffort(multipleWorkerEffort);
        String advisorEffort = selectedMultipleEffort(multipleAdvisorEffort);
        fillMultipleModels(multipleWorkerModel, workerModel);
        fillMultipleModels(multipleAdvisorModel, advisorModel);
        refreshMultipleEfforts(multipleWorkerModel, multipleWorkerEffort, workerEffort);
        refreshMultipleEfforts(multipleAdvisorModel, multipleAdvisorEffort, advisorEffort);
        String accountLabel;
        if (account.account() == null || account.account().type() == null) {
            accountLabel = account.requiresOpenaiAuth() ? "not signed in" : "authentication not required";
        } else if (account.account().email() != null) {
            accountLabel = account.account().email();
        } else {
            accountLabel = account.account().type();
        }
        connectionStatus.setText("Connected as " + accountLabel + "; " + availableModels.size() + " model(s) loaded.");
        connectionStatus.getParent().layout(true, true);
    }

    private void updateDefaultEffortChoices() {
        String previous = selectedEffortPreference();
        defaultEffort.removeAll();
        defaultEffort.add(UiMessages.text("preference.modelDefault"));
        ModelInfo selected = availableModels.stream()
                .filter(model -> model.id().equals(defaultModel.getText().trim()))
                .findFirst().orElse(null);
        if (selected != null) {
            for (String effort : ProtocolAdapters.reasoningEfforts(selected)) {
                if (effort != null && !effort.isBlank()) {
                    defaultEffort.add(effort);
                }
            }
        } else {
            defaultEffort.add("minimal");
            defaultEffort.add("low");
            defaultEffort.add("medium");
            defaultEffort.add("high");
            defaultEffort.add("xhigh");
            defaultEffort.add("max");
        }
        selectEffort(previous);
    }

    private boolean persistRuntimeFields() {
        if (!isValid()) {
            return false;
        }
        IPreferenceStore store = getPreferenceStore();
        try { new jp.updateit.editroom.mcchappy.core.ChangeHistoryExclusions(changeHistoryExclusions.getText()); }
        catch (IllegalArgumentException error) { setErrorMessage(error.getMessage()); return false; }
        setErrorMessage(null);
        store.setValue(PreferenceConstants.CHANGE_HISTORY_EXCLUSIONS, changeHistoryExclusions.getText());
        store.setValue(PreferenceConstants.SNAPSHOT_STORAGE_MODE, snapshotStorage.getSelectionIndex() == 1 ? "disk" : "memory");
        store.setValue(PreferenceConstants.SNAPSHOT_LIMIT_MIB, snapshotLimitMiB.getSelection());
        store.setValue(PreferenceConstants.TEXT_FILE_EXTENSIONS, textFileExtensions.getText());
        String runtimeMode = managedMode.getSelection()
                ? PreferenceConstants.RUNTIME_MODE_MANAGED
                : PreferenceConstants.RUNTIME_MODE_EXISTING;
        String managed = normalizedManagedVersion(managedVersion.getText());
        boolean agentsChanged = !selectedAgentsSource().equals(store.getString(PreferenceConstants.AGENTS_MD_SOURCE))
                || !customAgentsPath.getText().trim().equals(
                        store.getString(PreferenceConstants.AGENTS_MD_CUSTOM_PATH));
        boolean runtimeChanged = !runtimeMode.equals(store.getString(PreferenceConstants.RUNTIME_MODE))
                || !managed.equals(normalizedManagedVersion(
                        store.getString(PreferenceConstants.MANAGED_VERSION)));
        store.setValue(PreferenceConstants.RUNTIME_MODE, runtimeMode);
        store.setValue(PreferenceConstants.EXECUTABLE, executable.getText().trim());
        store.setValue(PreferenceConstants.MANAGED_VERSION, managed);
        managedVersion.setText(managed);
        store.setValue(PreferenceConstants.REQUEST_TIMEOUT_SECONDS, timeout.getSelection());
        store.setValue(PreferenceConstants.HISTORY_TIMEOUT_SECONDS, historyTimeout.getSelection());
        store.setValue(PreferenceConstants.MAX_PARALLEL_TURNS, maxParallelTurns.getSelection());
        store.setValue(PreferenceConstants.AGENTS_MD_SOURCE, selectedAgentsSource());
        store.setValue(PreferenceConstants.AGENTS_MD_CUSTOM_PATH, customAgentsPath.getText().trim());
        store.setValue(PreferenceConstants.CONTEXT_MODE_ENABLED, contextModeEnabled.getSelection());
        store.setValue(PreferenceConstants.CONTEXT_MODE_COMMAND, contextModeCommand.getText().trim());
        store.setValue(PreferenceConstants.CONTEXT_MODE_VERSION, contextModeVersion.getText().trim());
        if (runtimeChanged) {
            CodexPlugin.requireDefault().service().managedRuntimeConfigurationChanged();
        } else if (agentsChanged) {
            // This is the shared preference/account connection. Accepted runs
            // own separate services and keep their current startup snapshot.
            CodexPlugin.requireDefault().service().disconnect();
        }
        return true;
    }

    private void setConnectionBusy(boolean busy, String message) {
        for (Button button : accountButtons) {
            if (!button.isDisposed()) button.setEnabled(!busy);
        }
        if (connectionStatus != null && !connectionStatus.isDisposed() && message != null && !message.isBlank()) {
            connectionStatus.setText(message);
            connectionStatus.getParent().layout(true, true);
        }
    }

    private void preferenceUi(Runnable runnable) {
        SwtUiScheduler scheduler = uiScheduler;
        if (runnable == null || scheduler == null) {
            return;
        }
        scheduler.async(() -> {
            if (!pageDisposed && rootControl != null && !rootControl.isDisposed()) {
                runnable.run();
            }
        }, null);
    }

    @Override
    public void dispose() {
        if (webPreference != null) webPreference.close();
        ++svnCheckGeneration;
        if (svnCheckTask != null) svnCheckTask.interrupt();
        pageDisposed = true;
        uiScheduler = null;
        rootControl = null;
        super.dispose();
    }

    private static String safeMessage(Throwable error) {
        Throwable current = error;
        while (current != null && current.getCause() != null
                && (current instanceof java.util.concurrent.CompletionException
                        || current instanceof java.util.concurrent.ExecutionException)) {
            current = current.getCause();
        }
        if (current == null) {
            return "Unknown error";
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private void updateFontEnablement() {
        boolean enabled = webPreference.usesSystemFont();
        chatFontTitle.setEnabled(enabled);
        setEnabledRecursively(fontControls, enabled);
    }

    private void selectChatFontSize(int stored) {
        int size = WebTranscriptPreference.fontSize(chatFontData, stored);
        int index = size <= 0 ? 0 : chatFontSize.indexOf(size + " pt");
        if (index < 0) {
            // Older settings and the native font picker can specify other sizes.
            index = chatFontSize.getItemCount();
            chatFontSize.add(size + " pt");
        }
        chatFontSize.select(index);
    }

    private int selectedChatFontSize() {
        return chatFontSize.getSelectionIndex() <= 0 ? 0 : Integer.parseInt(chatFontSize.getText().split(" ")[0]);
    }

    private void chooseChatFont() {
        FontDialog dialog = new FontDialog(getShell());
        FontData current = ChatTranscriptRenderer.decodeFont(chatFontData);
        FontData workbench = org.eclipse.jface.resource.JFaceResources.getDefaultFont().getFontData()[0];
        if (current == null) current = workbench;
        int size = selectedChatFontSize();
        int initialSize = size == 0 ? workbench.getHeight() : size;
        current.setHeight(initialSize);
        dialog.setFontList(new FontData[] { current });
        FontData selected = dialog.open();
        if (selected != null) {
            chatFontData = selected.toString();
            if (selected.getHeight() != initialSize) selectChatFontSize(selected.getHeight());
            updateFontLabel();
        }
    }

    private static final int MIN_UI_FONT_SIZE = 8;
    private static final int MAX_UI_FONT_SIZE = 24;

    /** Item 0 is the Eclipse default; item i is MIN_UI_FONT_SIZE + i - 1 points. */
    private void setUiFontSizeItems() {
        int selected = selectedUiFontSize();
        java.util.List<String> items = new java.util.ArrayList<>();
        items.add(UiMessages.text("preference.workbenchDefault"));
        for (int size = MIN_UI_FONT_SIZE; size <= MAX_UI_FONT_SIZE; size++) {
            items.add(size + " pt");
        }
        uiFontSize.setItems(items.toArray(String[]::new));
        selectUiFontSize(selected);
    }

    private void selectUiFontSize(int size) {
        if (uiFontSize == null || uiFontSize.isDisposed()) {
            return;
        }
        boolean inRange = size >= MIN_UI_FONT_SIZE && size <= MAX_UI_FONT_SIZE;
        uiFontSize.select(inRange ? size - MIN_UI_FONT_SIZE + 1 : 0);
    }

    private int selectedUiFontSize() {
        if (uiFontSize == null || uiFontSize.isDisposed()) {
            return 0;
        }
        int index = uiFontSize.getSelectionIndex();
        return index <= 0 ? 0 : MIN_UI_FONT_SIZE + index - 1;
    }

    private void updateFontLabel() {
        if (chatFontLabel == null || chatFontLabel.isDisposed()) {
            return;
        }
        FontData data = ChatTranscriptRenderer.decodeFont(chatFontData);
        chatFontLabel.setText(data == null
                ? UiMessages.text(selectedUiLanguage(), "preference.workbenchDefault")
                : data.getName());
        chatFontLabel.getParent().layout(true, true);
    }

    private UiLanguage selectedUiLanguage() {
        if (uiLanguage == null || uiLanguage.isDisposed()) {
            return UiLanguage.SYSTEM;
        }
        return UiLanguage.fromSelectionIndex(uiLanguage.getSelectionIndex());
    }

    private String selectedModelSelectionMode() {
        return modelSelectionMode != null && !modelSelectionMode.isDisposed()
                && modelSelectionMode.getSelectionIndex() == 1
                        ? PreferenceConstants.MODEL_SELECTION_MODE_FIXED
                        : PreferenceConstants.MODEL_SELECTION_MODE_LAST_USED;
    }

    private String selectedEffortSelectionMode() {
        return effortSelectionMode != null && !effortSelectionMode.isDisposed()
                && effortSelectionMode.getSelectionIndex() == 1
                        ? PreferenceConstants.EFFORT_SELECTION_MODE_FIXED
                        : PreferenceConstants.EFFORT_SELECTION_MODE_LAST_USED;
    }

    private String selectedPlanCompletionBehavior() {
        return planCompletionBehavior != null && !planCompletionBehavior.isDisposed()
                && planCompletionBehavior.getSelectionIndex() == 1
                        ? PreferenceConstants.PLAN_COMPLETION_BEHAVIOR_CODEX_CLI
                        : PreferenceConstants.PLAN_COMPLETION_BEHAVIOR_DO_NOTHING;
    }

    private void refreshBehaviorPreferenceItems(
            UiLanguage displayLanguage, String modelMode, String effortMode, String planBehavior) {
        UiLanguage language = displayLanguage == null ? UiLanguage.SYSTEM : displayLanguage;
        if (modelSelectionMode != null && !modelSelectionMode.isDisposed()) {
            modelSelectionMode.setItems(
                    UiMessages.text(language, "preference.modelSelectionMode.lastUsed"),
                    UiMessages.text(language, "preference.modelSelectionMode.fixed"));
            modelSelectionMode.select(PreferenceConstants.usesFixedModel(modelMode) ? 1 : 0);
        }
        if (effortSelectionMode != null && !effortSelectionMode.isDisposed()) {
            effortSelectionMode.setItems(
                    UiMessages.text(language, "preference.effortSelectionMode.lastUsed"),
                    UiMessages.text(language, "preference.effortSelectionMode.fixed"));
            effortSelectionMode.select(PreferenceConstants.usesFixedEffort(effortMode) ? 1 : 0);
        }
        if (planCompletionBehavior != null && !planCompletionBehavior.isDisposed()) {
            planCompletionBehavior.setItems(
                    UiMessages.text(language, "preference.planCompletionBehavior.doNothing"),
                    UiMessages.text(language, "preference.planCompletionBehavior.codexCli"));
            planCompletionBehavior.select(
                    PreferenceConstants.usesCodexCliPlanCompletion(planBehavior) ? 1 : 0);
        }
    }

    private void updateModelPreferenceEnablement() {
        boolean fixed = PreferenceConstants.usesFixedModel(selectedModelSelectionMode());
        if (defaultModelLabel != null && !defaultModelLabel.isDisposed()) {
            defaultModelLabel.setEnabled(fixed);
        }
        if (defaultModel != null && !defaultModel.isDisposed()) {
            defaultModel.setEnabled(fixed);
        }
    }

    private void updateEffortPreferenceEnablement() {
        boolean fixed = PreferenceConstants.usesFixedEffort(selectedEffortSelectionMode());
        if (defaultEffortLabel != null && !defaultEffortLabel.isDisposed()) {
            defaultEffortLabel.setEnabled(fixed);
        }
        if (defaultEffort != null && !defaultEffort.isDisposed()) {
            defaultEffort.setEnabled(fixed);
        }
    }

    private void refreshLanguageItems(UiLanguage displayLanguage, int selectionIndex) {
        if (uiLanguage == null || uiLanguage.isDisposed()) {
            return;
        }
        UiLanguage language = displayLanguage == null ? UiLanguage.SYSTEM : displayLanguage;
        uiLanguage.setItems(
                UiMessages.text(language, "preference.language.system"),
                UiMessages.text(language, "preference.language.english"),
                UiMessages.text(language, "preference.language.japanese"));
        uiLanguage.select(Math.max(0, Math.min(selectionIndex, 2)));
        int pathIndex = changedFilePath.getSelectionIndex();
        changedFilePath.setItems(
                UiMessages.text(language, "preference.changedFilePath.duplicates"),
                UiMessages.text(language, "preference.changedFilePath.relative"),
                UiMessages.text(language, "preference.changedFilePath.absolute"));
        changedFilePath.select(Math.max(0, pathIndex));
    }

    private void previewLanguage(UiLanguage language) {
        UiLanguage selected = language == null ? UiLanguage.SYSTEM : language;
        int index = selected.selectionIndex();
        if (rootControl != null && !rootControl.isDisposed()) {
            String modelMode = selectedModelSelectionMode();
            String effortMode = selectedEffortSelectionMode();
            String planBehavior = selectedPlanCompletionBehavior();
            UiMessages.refreshTree(rootControl, selected);
            refreshLanguageItems(selected, index);
            refreshBehaviorPreferenceItems(selected, modelMode, effortMode, planBehavior);
            if (defaultEffort != null && !defaultEffort.isDisposed() && defaultEffort.getItemCount() > 0) {
                defaultEffort.setItem(0, UiMessages.text(selected, "preference.modelDefault"));
            }
            for (Combo combo : List.of(chatFontSize, uiFontSize)) {
                int sizeIndex = combo.getSelectionIndex();
                combo.setItem(0, UiMessages.text(selected, "preference.workbenchDefault"));
                if (sizeIndex >= 0) combo.select(sizeIndex);
            }
            if (chatFontLabel != null && !chatFontLabel.isDisposed() && (chatFontData == null || chatFontData.isBlank())) {
                chatFontLabel.setText(UiMessages.text(selected, "preference.workbenchDefault"));
            }
            updateModelPreferenceEnablement();
            updateEffortPreferenceEnablement();
            showAgentsPath(workspaceAgentsPath, PreferenceConstants.AGENTS_MD_SOURCE_WORKSPACE);
            showAgentsPath(codexHomeAgentsPath, PreferenceConstants.AGENTS_MD_SOURCE_CODEX_HOME);
            refreshAgentsStatus();
            rootControl.layout(true, true);
        }
        setDescription(UiMessages.text(selected, "preference.description",
                PreferenceConstants.EXECUTABLE_SYSTEM_PROPERTY,
                PreferenceConstants.EXECUTABLE_ENVIRONMENT_VARIABLE));
    }

    private static String normalizedManagedVersion(String value) {
        String version = value == null ? "" : value.trim();
        return version.isEmpty() ? CodexReleaseInstaller.DEFAULT_VERSION : version;
    }

    private void selectEffort(String effort) {
        String value = effort == null ? "" : effort.trim();
        if (value.isEmpty()) {
            defaultEffort.select(0);
            return;
        }
        for (int i = 1; i < defaultEffort.getItemCount(); i++) {
            if (value.equals(defaultEffort.getItem(i))) {
                defaultEffort.select(i);
                return;
            }
        }
        // Keep future/CLI-specific values stable across Apply even when the current
        // model list has not exposed the value yet. This avoids destructive fallback
        // to "model default" (notably for the supported "max" value).
        defaultEffort.add(value);
        defaultEffort.select(defaultEffort.getItemCount() - 1);
    }

    private String selectedEffortPreference() {
        int index = defaultEffort.getSelectionIndex();
        return index <= 0 ? "" : defaultEffort.getItem(index);
    }

    @Override
    public boolean isValid() {
        return super.isValid() && (webPreference == null || !webPreference.pending());
    }

    @Override
    public boolean performOk() {
        if (!isValid() || webPreference.pending()) {
            return false;
        }
        IPreferenceStore store = getPreferenceStore();
        try { new jp.updateit.editroom.mcchappy.core.ChangeHistoryExclusions(changeHistoryExclusions.getText()); }
        catch (IllegalArgumentException error) { setErrorMessage(error.getMessage()); return false; }
        String selectedSvn = new String[] {"subclipse", "cli"}[svnBackend.getSelectionIndex()];
        if ((!selectedSvn.equals(store.getString(PreferenceConstants.SVN_BACKEND))
                || svnAllowCommit.getSelection() && !store.getBoolean(PreferenceConstants.SVN_ALLOW_COMMIT))
                && (svnAvailability == null || !svnAvailability.available())) {
            svnValidationError = true;
            setErrorMessage(UiMessages.text("preference.svn.selectAvailable"));
            return false;
        }
        setErrorMessage(null);
        svnValidationError = false;
        boolean runtimeChanged;
        boolean connectionChanged;
        try (var writes = new WebTranscriptPreference.ConnectionChanges(store)) {
            runtimeChanged = saveConfiguration(store, selectedSvn);
            webPreference.save();
            connectionChanged = writes.changed();
        }
        if (runtimeChanged) {
            CodexPlugin.requireDefault().service().managedRuntimeConfigurationChanged();
        } else if (connectionChanged) {
            CodexPlugin.requireDefault().service().disconnect();
        }
        return super.performOk();
    }

    private boolean saveConfiguration(IPreferenceStore store, String selectedSvn) {
        store.setValue(PreferenceConstants.SVN_BACKEND, selectedSvn);
        store.setValue(PreferenceConstants.SVN_ALLOW_COMMIT, svnAllowCommit.getSelection());
        store.setValue(PreferenceConstants.CHANGE_HISTORY_EXCLUSIONS, changeHistoryExclusions.getText());
        store.setValue(PreferenceConstants.SNAPSHOT_STORAGE_MODE, snapshotStorage.getSelectionIndex() == 1 ? "disk" : "memory");
        store.setValue(PreferenceConstants.SNAPSHOT_LIMIT_MIB, snapshotLimitMiB.getSelection());
        store.setValue(PreferenceConstants.TEXT_FILE_EXTENSIONS, textFileExtensions.getText());
        String runtimeMode = managedMode.getSelection()
                ? PreferenceConstants.RUNTIME_MODE_MANAGED
                : PreferenceConstants.RUNTIME_MODE_EXISTING;
        String managed = normalizedManagedVersion(managedVersion.getText());
        boolean runtimeChanged = !runtimeMode.equals(store.getString(PreferenceConstants.RUNTIME_MODE))
                || !managed.equals(normalizedManagedVersion(
                        store.getString(PreferenceConstants.MANAGED_VERSION)));
        store.setValue(PreferenceConstants.RUNTIME_MODE, runtimeMode);
        store.setValue(PreferenceConstants.EXECUTABLE, executable.getText().trim());
        store.setValue(PreferenceConstants.MANAGED_VERSION, managed);
        managedVersion.setText(managed);
        store.setValue(PreferenceConstants.REQUEST_TIMEOUT_SECONDS, timeout.getSelection());
        store.setValue(PreferenceConstants.HISTORY_TIMEOUT_SECONDS, historyTimeout.getSelection());
        store.setValue(PreferenceConstants.SAVE_ACTIVITY, saveActivity.getSelection());
        store.setValue(PreferenceConstants.MAX_PARALLEL_TURNS, maxParallelTurns.getSelection());
        store.setValue(PreferenceConstants.ALLOW_OUTSIDE_WORKSPACE_READS,
                allowOutsideWorkspaceReads.getSelection());
        // Plugin enablement is fixed at App Server launch; the disconnect below applies it.
        store.setValue(PreferenceConstants.CONFIRM_IN_SCOPE_FILE_CHANGES,
                confirmInScopeFileChanges.getSelection());
        store.setValue(PreferenceConstants.COMPUTER_USE_ENABLED, computerUseEnabled.getSelection());
        store.setValue(PreferenceConstants.BROWSER_AUTOMATION_ENABLED, browserAutomationEnabled.getSelection());
        store.setValue(PreferenceConstants.AGENTS_MD_SOURCE, selectedAgentsSource());
        store.setValue(PreferenceConstants.AGENTS_MD_CUSTOM_PATH, customAgentsPath.getText().trim());
        store.setValue(PreferenceConstants.MODEL_SELECTION_MODE, selectedModelSelectionMode());
        store.setValue(PreferenceConstants.DEFAULT_MODEL, defaultModel.getText().trim());
        store.setValue(PreferenceConstants.EFFORT_SELECTION_MODE, selectedEffortSelectionMode());
        store.setValue(PreferenceConstants.DEFAULT_EFFORT, selectedEffortPreference());
        store.setValue(PreferenceConstants.FAST_MODE_ENABLED, fastModeEnabled.getSelection());
        store.setValue(PreferenceConstants.PLAN_COMPLETION_BEHAVIOR, selectedPlanCompletionBehavior());
        store.setValue(PreferenceConstants.UI_LANGUAGE, selectedUiLanguage().preferenceValue());
        storeMultipleAgentSettings(store);
        store.setValue(PreferenceConstants.CHAT_FONT, chatFontData == null ? "" : chatFontData);
        store.setValue(PreferenceConstants.CHAT_FONT_SIZE, selectedChatFontSize());
        store.setValue(PreferenceConstants.CHANGED_FILE_PATH,
                PreferenceConstants.ChangedFilePath.fromSelection(changedFilePath.getSelectionIndex()).name());
        store.setValue(PreferenceConstants.EXPLORER_TARGET, explorerTarget.getSelectionIndex() == 1
                ? PreferenceConstants.EXPLORER_PACKAGE : PreferenceConstants.EXPLORER_PROJECT);
        store.setValue(PreferenceConstants.UI_FONT_SIZE, selectedUiFontSize());
        store.setValue(PreferenceConstants.CONTEXT_MODE_ENABLED, contextModeEnabled.getSelection());
        store.setValue(PreferenceConstants.CONTEXT_MODE_COMMAND, contextModeCommand.getText().trim());
        store.setValue(PreferenceConstants.CONTEXT_MODE_VERSION, contextModeVersion.getText().trim());
        store.setValue(PreferenceConstants.ECLIPSE_TOOLS_ENABLED, eclipseToolsEnabled.getSelection());
        store.setValue(PreferenceConstants.TOOL_DEPENDENCIES, dependenciesTool.getSelection());
        store.setValue(PreferenceConstants.TOOL_FORMAT, formatTool.getSelection());
        store.setValue(PreferenceConstants.TOOL_ORGANIZE_IMPORTS, organizeImportsTool.getSelection());
        store.setValue(PreferenceConstants.TOOL_PROBLEMS, problemsTool.getSelection());
        store.setValue(PreferenceConstants.TOOL_CLEAN_PROJECT_BUILD,
                cleanProjectBuildTool.getSelection());
        return runtimeChanged;
    }

    @Override
    protected void performDefaults() {
        webPreference.defaults();
        svnBackend.select(0);
        svnAllowCommit.setSelection(false);
        refreshSvnAvailability();
        changeHistoryExclusions.setText(getPreferenceStore().getDefaultString(PreferenceConstants.CHANGE_HISTORY_EXCLUSIONS));
        snapshotStorage.select(0);
        snapshotLimitMiB.setSelection(WorkspaceChangeCapture.DEFAULT_SPOOL_MIB);
        textFileExtensions.setText(WorkspaceChangeCapture.DEFAULT_TEXT_EXTENSIONS);
        IPreferenceStore store = getPreferenceStore();
        existingMode.setSelection(false);
        managedMode.setSelection(true);
        executable.setText(store.getDefaultString(PreferenceConstants.EXECUTABLE));
        managedVersion.setText(store.getDefaultString(PreferenceConstants.MANAGED_VERSION));
        timeout.setSelection(store.getDefaultInt(PreferenceConstants.REQUEST_TIMEOUT_SECONDS));
        saveActivity.setSelection(store.getDefaultBoolean(PreferenceConstants.SAVE_ACTIVITY));
        historyTimeout.setSelection(store.getDefaultInt(PreferenceConstants.HISTORY_TIMEOUT_SECONDS));
        maxParallelTurns.setSelection(PreferenceConstants.effectiveMaxParallelTurns(
                store.getDefaultInt(PreferenceConstants.MAX_PARALLEL_TURNS)));
        allowOutsideWorkspaceReads.setSelection(
                store.getDefaultBoolean(PreferenceConstants.ALLOW_OUTSIDE_WORKSPACE_READS));
        confirmInScopeFileChanges.setSelection(
                store.getDefaultBoolean(PreferenceConstants.CONFIRM_IN_SCOPE_FILE_CHANGES));
        computerUseEnabled.setSelection(store.getDefaultBoolean(PreferenceConstants.COMPUTER_USE_ENABLED));
        browserAutomationEnabled.setSelection(
                store.getDefaultBoolean(PreferenceConstants.BROWSER_AUTOMATION_ENABLED));
        UiLanguage defaultLanguage = UiLanguage.fromPreference(
                store.getDefaultString(PreferenceConstants.UI_LANGUAGE));
        loadAgentsSelection(store.getDefaultString(PreferenceConstants.AGENTS_MD_SOURCE),
                store.getDefaultString(PreferenceConstants.AGENTS_MD_CUSTOM_PATH));
        refreshBehaviorPreferenceItems(defaultLanguage,
                store.getDefaultString(PreferenceConstants.MODEL_SELECTION_MODE),
                store.getDefaultString(PreferenceConstants.EFFORT_SELECTION_MODE),
                store.getDefaultString(PreferenceConstants.PLAN_COMPLETION_BEHAVIOR));
        defaultModel.setText(store.getDefaultString(PreferenceConstants.DEFAULT_MODEL));
        selectEffort(store.getDefaultString(PreferenceConstants.DEFAULT_EFFORT));
        fastModeEnabled.setSelection(store.getDefaultBoolean(PreferenceConstants.FAST_MODE_ENABLED));
        refreshLanguageItems(defaultLanguage, defaultLanguage.selectionIndex());
        previewLanguage(defaultLanguage);
        updateModelPreferenceEnablement();
        updateEffortPreferenceEnablement();
        contextModeEnabled.setSelection(store.getDefaultBoolean(PreferenceConstants.CONTEXT_MODE_ENABLED));
        contextModeCommand.setText(store.getDefaultString(PreferenceConstants.CONTEXT_MODE_COMMAND));
        contextModeVersion.setText(store.getDefaultString(PreferenceConstants.CONTEXT_MODE_VERSION));
        updateContextModeEnablement();
        eclipseToolsEnabled.setSelection(store.getDefaultBoolean(PreferenceConstants.ECLIPSE_TOOLS_ENABLED));
        dependenciesTool.setSelection(store.getDefaultBoolean(PreferenceConstants.TOOL_DEPENDENCIES));
        formatTool.setSelection(store.getDefaultBoolean(PreferenceConstants.TOOL_FORMAT));
        organizeImportsTool.setSelection(store.getDefaultBoolean(PreferenceConstants.TOOL_ORGANIZE_IMPORTS));
        problemsTool.setSelection(store.getDefaultBoolean(PreferenceConstants.TOOL_PROBLEMS));
        cleanProjectBuildTool.setSelection(
                store.getDefaultBoolean(PreferenceConstants.TOOL_CLEAN_PROJECT_BUILD));
        updateEclipseToolEnablement();
        changedFilePath.select(PreferenceConstants.ChangedFilePath.fromPreference(
                store.getDefaultString(PreferenceConstants.CHANGED_FILE_PATH)).ordinal());
        explorerTarget.select(PreferenceConstants.EXPLORER_PACKAGE.equals(
                store.getDefaultString(PreferenceConstants.EXPLORER_TARGET)) ? 1 : 0);
        chatFontData = store.getDefaultString(PreferenceConstants.CHAT_FONT);
        selectChatFontSize(store.getDefaultInt(PreferenceConstants.CHAT_FONT_SIZE));
        updateFontLabel();
        selectUiFontSize(store.getDefaultInt(PreferenceConstants.UI_FONT_SIZE));
        multipleArchiveChildThreads.setSelection(
                store.getDefaultBoolean(PreferenceConstants.MULTIPLE_ARCHIVE_CHILD_THREADS));
        loadMultipleAgentSettings(store.getDefaultInt(PreferenceConstants.MULTIPLE_MAX_WORKERS),
                store.getDefaultString(PreferenceConstants.MULTIPLE_WORKER_MODEL),
                store.getDefaultString(PreferenceConstants.MULTIPLE_WORKER_EFFORT),
                store.getDefaultString(PreferenceConstants.MULTIPLE_WORKER_FAST),
                store.getDefaultString(PreferenceConstants.MULTIPLE_ADVISOR_MODEL),
                store.getDefaultString(PreferenceConstants.MULTIPLE_ADVISOR_EFFORT),
                store.getDefaultString(PreferenceConstants.MULTIPLE_ADVISOR_FAST));
        updateManagedStatus();
        updateModeEnablement();
        super.performDefaults();
    }

    private record ConnectionSnapshot(AccountReadResult account, ModelListResult models) {
    }

    @Override
    public void init(IWorkbench workbench) {
        // No workbench-specific initialization required.
    }
}
