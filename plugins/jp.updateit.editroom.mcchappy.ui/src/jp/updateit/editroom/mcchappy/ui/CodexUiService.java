package jp.updateit.editroom.mcchappy.ui;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import jp.updateit.editroom.mcchappy.core.AgentsMdSupport;
import jp.updateit.editroom.mcchappy.core.BunReleaseInstaller;
import jp.updateit.editroom.mcchappy.core.CodexAppServerClient;
import jp.updateit.editroom.mcchappy.core.CodexCommand;
import jp.updateit.editroom.mcchappy.core.CodexDiskMaintenance;
import jp.updateit.editroom.mcchappy.core.DesktopAutomationPolicy;
import jp.updateit.editroom.mcchappy.core.CodexReleaseInstaller;
import jp.updateit.editroom.mcchappy.core.CodexReleaseInstaller.InstalledRuntime;
import jp.updateit.editroom.mcchappy.core.CodexWorkingDirectory;
import jp.updateit.editroom.mcchappy.core.JsonRpcListener;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadHistoryPage;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.AccountReadResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.LoginStartResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ModelListResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.RateLimitsReadResult;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

final class CodexUiService implements Closeable {
    /**
     * Listener callbacks run on Codex transport/dispatcher threads. Implementations must
     * marshal every SWT operation to the workbench Display before touching a Widget.
     */
    interface Listener {
        void onNotification(String method, Map<String, Object> params);

        CompletableFuture<Object> onServerRequest(ServerRequest request);

        void onStatus(String status);

        void onError(String message, Throwable error);
    }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final CodexExecutableResolver executableResolver;
    private final ExecutorService runtimeExecutor;
    private final Supplier<ProjectScope> projectScopeSupplier;
    /** Additional --config overrides for this process only (for example MULTIPLE team processes). */
    private final List<String> extraConfigOverrides;
    private final NotificationDispatcher notificationDispatcher;
    private final BoundedTaskDispatcher serverRequestDispatcher;
    private static final int MAX_PENDING_SERVER_REQUESTS = 8;
    private static final int MAX_RUNTIME_TASK_QUEUE = 2;

    private final Set<CompletableFuture<Object>> pendingServerRequests = ConcurrentHashMap.newKeySet();
    private final Semaphore pendingServerRequestSlots = new Semaphore(MAX_PENDING_SERVER_REQUESTS);
    private final AtomicReference<TransportStatus> pendingTransportStatus = new AtomicReference<>();
    private final AtomicBoolean transportStatusScheduled = new AtomicBoolean();
    private final AtomicBoolean diskMaintenancePrepared = new AtomicBoolean();
    // A closed transport may still own notifications already in the dispatcher.
    // Keep their token valid until the ordered terminal callback has drained them.
    private Object drainingConnectionToken;
    private CodexAppServerClient client;
    private CompletableFuture<Void> connecting;
    private CompletableFuture<CodexExecutableResolver.Resolution> runtimePreparing;
    private CompletableFuture<CodexExecutableResolver.Resolution> latestRuntimeCheck;
    private CodexExecutableResolver.Resolution activeRuntime;
    /** Immutable instructions belonging to the currently connected process. */
    private AgentsMdSupport.Snapshot activeAgentsMd;
    private long connectionGeneration;
    private boolean loginInProgress;
    private String activeProjectScopeSignature;
    private String connectingProjectScopeSignature;
    private Object activeConnectionToken;
    private long lifecycleGeneration;

    CodexUiService() {
        this(CodexUiService::fallbackProjectScope);
    }

    CodexUiService(Supplier<ProjectScope> projectScopeSupplier) {
        this(projectScopeSupplier, List.of());
    }

    CodexUiService(Supplier<ProjectScope> projectScopeSupplier, List<String> extraConfigOverrides) {
        this(new CodexExecutableResolver(),
                newRuntimeExecutor(),
                projectScopeSupplier, extraConfigOverrides);
    }

    CodexUiService(CodexExecutableResolver executableResolver, ExecutorService runtimeExecutor) {
        this(executableResolver, runtimeExecutor, CodexUiService::fallbackProjectScope);
    }

    CodexUiService(CodexExecutableResolver executableResolver, ExecutorService runtimeExecutor,
            Supplier<ProjectScope> projectScopeSupplier) {
        this(executableResolver, runtimeExecutor, projectScopeSupplier, List.of());
    }

    CodexUiService(CodexExecutableResolver executableResolver, ExecutorService runtimeExecutor,
            Supplier<ProjectScope> projectScopeSupplier, List<String> extraConfigOverrides) {
        if (executableResolver == null) {
            throw new IllegalArgumentException("Executable resolver must not be null");
        }
        if (runtimeExecutor == null) {
            throw new IllegalArgumentException("Runtime executor must not be null");
        }
        if (projectScopeSupplier == null) {
            throw new IllegalArgumentException("Project-scope supplier must not be null");
        }
        this.executableResolver = executableResolver;
        this.runtimeExecutor = runtimeExecutor;
        this.projectScopeSupplier = projectScopeSupplier;
        this.extraConfigOverrides = extraConfigOverrides == null ? List.of() : List.copyOf(extraConfigOverrides);
        this.notificationDispatcher = new NotificationDispatcher(
                this::dispatchNotification,
                error -> CodexPlugin.logError("Codex notification dispatch failed", error));
        this.serverRequestDispatcher = new BoundedTaskDispatcher(
                "Codex protocol request dispatcher");
    }

    synchronized CompletableFuture<Void> connect() {
        ProjectScope launchScope;
        try {
            launchScope = projectScopeSupplier.get();
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
        if (launchScope == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Eclipse working-project scope is unavailable"));
        }
        if (client != null) {
            return CompletableFuture.completedFuture(null);
        }
        if (connecting != null) {
            return connecting;
        }

        // Capture the preference before any asynchronous runtime preparation. A
        // later Apply must not change a process that is already being started.
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        String agentsSource = store.getString(PreferenceConstants.AGENTS_MD_SOURCE);
        String agentsPath = store.getString(PreferenceConstants.AGENTS_MD_CUSTOM_PATH);
        long attemptGeneration = lifecycleGeneration;
        CompletableFuture<Void> attempt = prepareAgentsMd(agentsSource, agentsPath, launchScope)
                .thenCompose(agentsMd -> prepareRuntime()
                        .thenCompose(this::prepareDiskMaintenance)
                        .thenCompose(resolution -> prepareContextMode()
                                .thenCompose(contextMode -> launchAndInitialize(
                                        resolution, contextMode, launchScope, agentsMd,
                                        attemptGeneration))));
        connecting = attempt;
        connectingProjectScopeSignature = launchScope.signature();
        attempt.whenComplete((ignored, error) -> finishConnectionAttempt(attempt, error));
        return attempt;
    }

    private CompletableFuture<AgentsMdSupport.Snapshot> prepareAgentsMd(
            String source, String customPath, ProjectScope launchScope) {
        // Opening/decoding an instruction file must never block the SWT thread.
        // Read once per connection and retain the snapshot across transport and
        // capacity retries, even if the user edits the file during that run.
        return submitRuntimeTask(() -> {
            try {
                return AgentsMdSupport.load(source, customPath, launchScope.workspaceRoot());
            } catch (IOException | RuntimeException error) {
                throw new CompletionException(error);
            }
        });
    }

    private CompletableFuture<CodexExecutableResolver.Resolution> prepareRuntime() {
        if (executableResolver.isManagedMode()
                && executableResolver.usesLatestManagedVersion()
                && !executableResolver.hasExecutableOverride()) {
            return prepareLatestManagedRuntime();
        }
        try {
            return CompletableFuture.completedFuture(executableResolver.resolve());
        } catch (CodexExecutableNotFoundException error) {
            if (!executableResolver.isManagedMode()) {
                return CompletableFuture.failedFuture(error);
            }
            return prepareManagedRuntime(executableResolver.managedVersion());
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    CompletableFuture<Void> refreshManagedRuntimeAtStartup() {
        if (!executableResolver.isManagedMode()
                || !executableResolver.usesLatestManagedVersion()
                || executableResolver.hasExecutableOverride()) {
            return CompletableFuture.completedFuture(null);
        }
        return prepareLatestManagedRuntime().thenAccept(resolution ->
                notifyStatus("Codex CLI startup update check completed: " + resolution.source()));
    }

    private synchronized CompletableFuture<CodexExecutableResolver.Resolution> prepareLatestManagedRuntime() {
        if (latestRuntimeCheck != null) {
            return latestRuntimeCheck;
        }
        CompletableFuture<CodexExecutableResolver.Resolution> future = prepareManagedRuntime("latest")
                .exceptionallyCompose(error -> {
                    Throwable failure = unwrap(error);
                    try {
                        CodexExecutableResolver.Resolution fallback =
                                executableResolver.resolveManagedForPreference("latest");
                        notifyStatus("Unable to check the latest Codex CLI release; continuing with "
                                + fallback.source());
                        CodexPlugin.logError("Codex CLI latest-version check failed; using installed runtime",
                                failure);
                        return CompletableFuture.completedFuture(fallback);
                    } catch (CodexExecutableNotFoundException missing) {
                        return CompletableFuture.failedFuture(failure);
                    }
                });
        latestRuntimeCheck = future;
        future.whenComplete((resolution, error) -> {
            if (error == null) {
                return;
            }
            synchronized (CodexUiService.this) {
                if (latestRuntimeCheck == future) {
                    latestRuntimeCheck = null;
                }
            }
        });
        return future;
    }

    private synchronized CompletableFuture<CodexExecutableResolver.Resolution> prepareManagedRuntime(
            String requestedVersion) {
        if (runtimePreparing != null) {
            return runtimePreparing;
        }

        String version = requestedVersion == null || requestedVersion.isBlank()
                ? CodexReleaseInstaller.DEFAULT_VERSION
                : requestedVersion.trim();
        if (CodexExecutableResolver.isLatestVersion(version)) {
            notifyStatus("Checking for the latest Codex CLI release");
        } else {
            notifyStatus("Codex CLI " + version + " is not installed; downloading it now");
        }
        CompletableFuture<CodexExecutableResolver.Resolution> future = submitRuntimeTask(() -> {
            try {
                InstalledRuntime installed = executableResolver.installManaged(version, new CodexReleaseInstaller.Progress() {
                    @Override
                    public void update(String message, long completed, long total) {
                        if (message != null && !message.isBlank()) {
                            notifyStatus(message);
                        }
                    }

                    @Override
                    public boolean isCancelled() {
                        return Thread.currentThread().isInterrupted();
                    }
                });
                if (!CodexExecutableResolver.isLatestVersion(version)) {
                    executableResolver.rememberManagedVersion(installed.version());
                }
                return executableResolver.resolutionFor(installed);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new CompletionException(new IOException("Codex CLI download was interrupted", error));
            } catch (IOException | RuntimeException error) {
                throw new CompletionException(error);
            }
        });
        runtimePreparing = future;
        future.whenComplete((resolution, error) -> {
            synchronized (CodexUiService.this) {
                if (runtimePreparing == future) {
                    runtimePreparing = null;
                }
            }
            if (error == null && resolution != null) {
                notifyStatus("Managed Codex CLI ready: " + resolution.source());
            }
        });
        return future;
    }

    void managedRuntimeConfigurationChanged() {
        synchronized (this) {
            latestRuntimeCheck = null;
        }
        diskMaintenancePrepared.set(false);
        disconnect();
    }

    private CompletableFuture<CodexExecutableResolver.Resolution> prepareDiskMaintenance(
            CodexExecutableResolver.Resolution resolution) {
        if (!diskMaintenancePrepared.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(resolution);
        }
        return submitRuntimeTask(() -> {
            CodexDiskMaintenance.Result result = CodexDiskMaintenance.maintainBeforeLaunch(resolution.version());
            if (result.performed()) {
                notifyStatus(result.message());
            } else if (result.message().contains("another Codex process")) {
                // Try again on the next connection rather than considering a busy skip complete.
                diskMaintenancePrepared.set(false);
                notifyStatus(result.message());
            }
            return resolution;
        });
    }

    private CompletableFuture<ContextModeRuntime.Configuration> prepareContextMode() {
        try {
            return CompletableFuture.completedFuture(ContextModeRuntime.resolve(
                    CodexPlugin.requireDefault().getPreferenceStore()));
        } catch (ContextModeRuntime.MissingRuntimeException error) {
            notifyStatus("No context-mode runtime was found; downloading a private Bun runtime now");
            return submitRuntimeTask(() -> {
                try {
                    var installed = ContextModeRuntime.installManagedBun(new BunReleaseInstaller.Progress() {
                        @Override
                        public void update(String message, long completed, long total) {
                            if (message != null && !message.isBlank()) {
                                notifyStatus(message);
                            }
                        }

                        @Override
                        public boolean isCancelled() {
                            return Thread.currentThread().isInterrupted();
                        }
                    });
                    notifyStatus("Installed plugin-managed Bun " + installed.version());
                    return ContextModeRuntime.resolve(CodexPlugin.requireDefault().getPreferenceStore());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new CompletionException(new IOException("Bun runtime download was interrupted", interrupted));
                } catch (IOException | RuntimeException failure) {
                    throw new CompletionException(failure);
                }
            });
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    private CompletableFuture<Void> launchAndInitialize(
            CodexExecutableResolver.Resolution resolution,
            ContextModeRuntime.Configuration contextMode,
            ProjectScope launchScope,
            AgentsMdSupport.Snapshot agentsMd,
            long attemptGeneration) {
        if (resolution == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Codex runtime resolution returned no executable"));
        }
        if (launchScope == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Eclipse working-project scope is unavailable"));
        }
        List<List<String>> commands;
        try {
            if (resolution.standaloneAppServer()) {
                return CompletableFuture.failedFuture(new IllegalStateException(
                        "The standalone App Server executable cannot receive the filesystem permission profile. "
                                + "Use the Codex CLI app-server launcher so reads and selected-project writes can be enforced."));
            }
            ArrayList<String> overrides = new ArrayList<>(launchScope.permissionConfigOverrides());
            overrides.addAll(desktopAutomationOverrides());
            overrides.addAll(extraConfigOverrides);
            overrides.addAll(contextMode.codexConfigOverrides());
            commands = CodexCommand.appServerCommands(
                    resolution.executable().toString(), overrides);
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
        return launchCandidate(resolution, contextMode, launchScope, agentsMd, commands, 0, new ArrayList<>(),
                attemptGeneration);
    }

    /** Desktop/browser automation plugins are off unless enabled in Preferences. */
    private static List<String> desktopAutomationOverrides() {
        var store = CodexPlugin.requireDefault().getPreferenceStore();
        return DesktopAutomationPolicy.configOverrides(
                store.getBoolean(PreferenceConstants.COMPUTER_USE_ENABLED),
                store.getBoolean(PreferenceConstants.BROWSER_AUTOMATION_ENABLED));
    }

    private CompletableFuture<Void> launchCandidate(
            CodexExecutableResolver.Resolution resolution,
            ContextModeRuntime.Configuration contextMode,
            ProjectScope launchScope,
            AgentsMdSupport.Snapshot agentsMd,
            List<List<String>> commands,
            int index,
            List<Throwable> failures,
            long attemptGeneration) {
        synchronized (this) {
            if (attemptGeneration != lifecycleGeneration) {
                return CompletableFuture.failedFuture(
                        new IOException("App Server connection attempt was superseded"));
            }
        }
        if (index >= commands.size()) {
            if (!contextMode.codexConfigOverrides().isEmpty()) {
                notifyStatus("App Server rejected optional context-mode startup configuration; "
                        + "retrying without context-mode so login and core chat remain available");
                ContextModeRuntime.Configuration fallback = disabledContextMode("startup recovery");
                ArrayList<String> overrides = new ArrayList<>(launchScope.permissionConfigOverrides());
                overrides.addAll(desktopAutomationOverrides());
                overrides.addAll(extraConfigOverrides);
                List<List<String>> fallbackCommands = CodexCommand.appServerCommands(
                        resolution.executable().toString(), overrides);
                return launchCandidate(resolution, fallback, launchScope, agentsMd, fallbackCommands, 0, failures,
                        attemptGeneration);
            }
            IOException combined = new IOException(
                    "Failed to start Codex App Server at " + resolution.executable()
                            + " using all supported stdio launch forms."
                            + launchFailureSummary(failures));
            failures.forEach(combined::addSuppressed);
            return CompletableFuture.failedFuture(combined);
        }

        List<String> command = commands.get(index);
        String contextSuffix = contextMode.codexConfigOverrides().isEmpty()
                ? ""
                : " with " + contextMode.description();
        String scopeSuffix = " with read/write filesystem sandbox";
        String transport = appServerTransportLabel(command);
        notifyStatus("Starting App Server: " + resolution.source() + contextSuffix + scopeSuffix
                + " [" + transport + "]");
        // Keep inherited relative CODEX_HOME anchored to the exact same startup
        // directory used when resolving its displayed/read AGENTS.md path.
        Path workingDirectory = agentsMd.processWorkingDirectory();
        int controlSeconds = preferenceSeconds(
                PreferenceConstants.REQUEST_TIMEOUT_SECONDS, 60, 5, 600);
        int historySeconds = preferenceSeconds(
                PreferenceConstants.HISTORY_TIMEOUT_SECONDS, 180, 30, 1800);

        Object connectionToken = new Object();
        final CodexAppServerClient launched;
        try {
            launched = CodexAppServerClient.launch(
                    command,
                    workingDirectory,
                    createRpcListener(connectionToken),
                    Duration.ofSeconds(controlSeconds),
                    Duration.ofSeconds(historySeconds),
                    runtimeEnvironment(resolution));
        } catch (IOException | RuntimeException error) {
            failures.add(error);
            notifyStatus("App Server launch form failed (" + transport
                    + "); trying the next supported stdio launch form");
            return launchCandidate(resolution, contextMode, launchScope, agentsMd, commands, index + 1, failures,
                    attemptGeneration);
        }

        synchronized (this) {
            if (attemptGeneration != lifecycleGeneration) {
                launched.close();
                return CompletableFuture.failedFuture(
                        new IOException("App Server connection attempt was superseded"));
            }
            client = launched;
            activeConnectionToken = connectionToken;
            drainingConnectionToken = null;
            activeRuntime = resolution;
            activeAgentsMd = agentsMd;
        }
        return launched.initialize(
                "updateit_codex_eclipse",
                "EDITROOM-mc-chappy",
                CodexPlugin.pluginVersion())
                .handle((initialized, error) -> {
                    if (error == null) {
                        synchronized (CodexUiService.this) {
                            if (client != launched
                                    || activeConnectionToken != connectionToken
                                    || attemptGeneration != lifecycleGeneration) {
                                return CompletableFuture.<Void>failedFuture(
                                        new IOException("App Server connection attempt was superseded"));
                            }
                            connectionGeneration++;
                            activeProjectScopeSignature = launchScope.signature();
                        }
                        notifyStatus("Connected: " + resolution.source()
                                + " (read policy and selected-project write sandbox active); "
                                + describeAgentsMd(agentsMd));
                        return CompletableFuture.<Void>completedFuture(null);
                    }
                    Throwable cause = unwrap(error);
                    failures.add(cause);
                    synchronized (CodexUiService.this) {
                        if (client == launched && activeConnectionToken == connectionToken) {
                            client = null;
                            activeConnectionToken = null;
                            drainingConnectionToken = null;
                            activeRuntime = null;
                            activeAgentsMd = null;
                            activeProjectScopeSignature = null;
                        }
                    }
                    launched.close();
                    notifyStatus("App Server initialization failed (" + transport
                            + "); trying the next supported stdio launch form");
                    return launchCandidate(resolution, contextMode, launchScope, agentsMd, commands, index + 1, failures,
                            attemptGeneration);
                })
                .thenCompose(next -> next);
    }

    private static Map<String, String> runtimeEnvironment(CodexExecutableResolver.Resolution resolution) {
        Path executable = resolution.executable();
        Path bin = executable.getParent();
        if (bin == null) {
            return Map.of();
        }
        boolean windowsExecutable = executable.getFileName().toString().toLowerCase().endsWith(".exe");
        Path host = bin.resolve(windowsExecutable ? "codex-code-mode-host.exe" : "codex-code-mode-host");
        if (!Files.isRegularFile(host)) {
            return Map.of();
        }

        LinkedHashMap<String, String> environment = new LinkedHashMap<>();
        // Newer Codex packages resolve the code-mode host as a companion binary.
        // Pin the exact sibling path so Windows launcher/path changes cannot lose it.
        environment.put("CODEX_CODE_MODE_HOST_PATH", host.toAbsolutePath().normalize().toString());

        Path packageRoot = bin.getParent();
        if (packageRoot != null && Files.isRegularFile(packageRoot.resolve("codex-package.json"))) {
            ArrayList<String> pathEntries = new ArrayList<>();
            pathEntries.add(bin.toAbsolutePath().normalize().toString());
            Path codexPath = packageRoot.resolve("codex-path");
            if (Files.isDirectory(codexPath)) {
                pathEntries.add(codexPath.toAbsolutePath().normalize().toString());
            }
            Path resources = packageRoot.resolve("codex-resources");
            if (Files.isDirectory(resources)) {
                pathEntries.add(resources.toAbsolutePath().normalize().toString());
            }
            String existingPath = System.getenv("PATH");
            if (existingPath != null && !existingPath.isBlank()) {
                pathEntries.add(existingPath);
            }
            environment.put("PATH", String.join(System.getProperty("path.separator"), pathEntries));
        }
        return Map.copyOf(environment);
    }

    private static ContextModeRuntime.Configuration disabledContextMode(String reason) {
        return new ContextModeRuntime.Configuration(
                List.of(), "context-mode disabled for " + reason);
    }

    private static String appServerTransportLabel(List<String> command) {
        if (command.stream().anyMatch(value -> value.contains("--listen"))) {
            return "--listen stdio://";
        }
        if (command.stream().anyMatch(value -> value.contains("--stdio"))) {
            return "--stdio";
        }
        return "default stdio";
    }

    private static String launchFailureSummary(List<Throwable> failures) {
        if (failures == null || failures.isEmpty()) {
            return "";
        }
        StringBuilder message = new StringBuilder(System.lineSeparator()).append("Attempts:");
        for (int i = 0; i < failures.size(); i++) {
            message.append(System.lineSeparator())
                    .append("  ").append(i + 1).append(") ")
                    .append(safeMessage(failures.get(i)));
        }
        return message.toString();
    }

    private static String safeMessage(Throwable error) {
        Throwable cause = unwrap(error);
        String message = cause == null ? null : cause.getMessage();
        return message == null || message.isBlank()
                ? (cause == null ? "Unknown error" : cause.getClass().getSimpleName())
                : message;
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException
                || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static ProjectScope fallbackProjectScope() {
        Path root = safeWorkingDirectory();
        return new ProjectScope(root,
                List.of(new ProjectScope.ProjectRoot("workspace", root)), false);
    }

    private static Path safeWorkingDirectory() {
        return CodexWorkingDirectory.resolve();
    }

    private void finishConnectionAttempt(CompletableFuture<Void> attempt, Throwable error) {
        CodexAppServerClient toClose = null;
        synchronized (this) {
            if (connecting != attempt) {
                return;
            }
            connecting = null;
            connectingProjectScopeSignature = null;
            if (error != null) {
                toClose = client;
                client = null;
                activeConnectionToken = null;
                drainingConnectionToken = null;
                activeRuntime = null;
                activeAgentsMd = null;
                    activeProjectScopeSignature = null;
            }
        }
        if (toClose != null) {
            toClose.close();
        }
    }

    CodexExecutableResolver.Resolution resolveExistingRuntimeForTest(String configuredValue)
            throws CodexExecutableNotFoundException {
        return executableResolver.resolveExistingForPreference(configuredValue);
    }

    CodexExecutableResolver.Resolution resolveManagedRuntimeForTest(String version)
            throws CodexExecutableNotFoundException {
        return executableResolver.resolveManagedForPreference(version);
    }

    CodexReleaseInstaller managedInstaller() {
        return executableResolver.managedInstaller();
    }

    String activeRuntimeDescription() {
        CodexExecutableResolver.Resolution resolution = activeRuntime;
        return resolution == null ? "Not connected"
                : resolution.source() + " (" + resolution.executable() + ")";
    }

    synchronized String agentsMdStatus() {
        return describeAgentsMd(activeAgentsMd);
    }

    private static String describeAgentsMd(AgentsMdSupport.Snapshot snapshot) {
        if (snapshot == null) {
            return "AGENTS.md: not loaded (Codex is not connected)";
        }
        String state = switch (snapshot.status()) {
        case LOADED -> "loaded, " + snapshot.bytesRead() + " bytes";
        case MISSING -> "not found; no additional instructions";
        case EMPTY -> "empty; no additional instructions";
        };
        String path = snapshot.path().toString()
                .replace("\r", "\\r").replace("\n", "\\n");
        return "AGENTS.md: " + path + " (" + state + ")";
    }

    private synchronized String withAgentsMdInstructions(CodexAppServerClient expectedClient, String text) {
        if (client != expectedClient || activeAgentsMd == null) {
            throw new IllegalStateException("Codex connection changed before AGENTS.md could be applied");
        }
        // AGENTS.md is user guidance. Do not replace model/base instructions or
        // the developer instructions used by Codex's own Plan/Agent modes.
        return activeAgentsMd.augment(text);
    }

    synchronized boolean isConnected() {
        return client != null;
    }

    synchronized long connectionGeneration() {
        return connectionGeneration;
    }

    CompletableFuture<AccountReadResult> accountRead() {
        return withClient(CodexAppServerClient::accountRead);
    }

    /** A usage refresh must never launch or reconnect an App Server. */
    CompletableFuture<RateLimitsReadResult> accountRateLimitsRead(long generation) {
        CodexAppServerClient current;
        synchronized (this) {
            current = connectionGeneration == generation ? client : null;
        }
        if (current == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Codex connection changed"));
        }
        try {
            // The RPC uses the asynchronous writer and the configured control timeout.
            return current.accountRateLimitsRead();
        } catch (IllegalStateException closed) {
            return CompletableFuture.failedFuture(closed);
        }
    }

    CompletableFuture<LoginStartResult> loginChatGpt() {
        synchronized (this) {
            loginInProgress = true;
        }
        CompletableFuture<LoginStartResult> browserLogin =
                withClient(CodexAppServerClient::loginChatGpt);
        CompletableFuture<LoginStartResult> login = browserLogin.handle((result, error) -> {
            if (error == null) {
                return CompletableFuture.completedFuture(result);
            }
            Throwable browserFailure = unwrap(error);
            notifyStatus("Browser login could not be started; retrying with ChatGPT device code");
            disconnect();
            return withClient(CodexAppServerClient::loginChatGptDeviceCode)
                    .handle((deviceResult, deviceError) -> {
                        if (deviceError == null) {
                            return deviceResult;
                        }
                        Throwable deviceFailure = unwrap(deviceError);
                        IOException combined = new IOException(
                                "Both ChatGPT browser login and device-code login failed. "
                                        + "Browser login: " + safeMessage(browserFailure)
                                        + "; device-code login: " + safeMessage(deviceFailure),
                                deviceFailure);
                        if (browserFailure != null && browserFailure != deviceFailure) {
                            combined.addSuppressed(browserFailure);
                        }
                        throw new CompletionException(combined);
                    });
        }).thenCompose(next -> next);
        return login.whenComplete((ignored, error) -> {
            synchronized (CodexUiService.this) {
                loginInProgress = false;
            }
        });
    }

    CompletableFuture<LoginStartResult> loginApiKey(String key) {
        return withClient(client -> client.loginApiKey(key));
    }

    CompletableFuture<Map<String, Object>> logout() {
        return withClient(CodexAppServerClient::logout);
    }

    CompletableFuture<ModelListResult> modelList() {
        return withClient(CodexAppServerClient::modelList);
    }

    CompletableFuture<ThreadHistoryPage> threadHistory(Path cwd, String cursor, int limit) {
        return threadHistory(cwd, cursor, limit, false);
    }

    CompletableFuture<ThreadHistoryPage> threadHistory(Path cwd, String cursor, int limit, boolean archived) {
        return withClient(client -> client.threadHistory(cwd, cursor, limit, archived));
    }

    CompletableFuture<ThreadSnapshot> forkThread(String threadId) {
        return withClient(client -> client.forkThread(threadId));
    }

    CompletableFuture<ThreadSnapshot> forkThread(String threadId, String lastTurnId) {
        return withClient(client -> client.forkThread(threadId, lastTurnId));
    }

    CompletableFuture<List<jp.updateit.editroom.mcchappy.core.ThreadForkPoints.Point>> forkPoints(String threadId) {
        return withClient(client -> client.forkPoints(threadId));
    }

    CompletableFuture<Map<String, Object>> archiveThread(String threadId) {
        return withClient(client -> client.archiveThread(threadId));
    }

    CompletableFuture<Map<String, Object>> unarchiveThread(String threadId) {
        return withClient(client -> client.unarchiveThread(threadId));
    }

    CompletableFuture<Map<String, Object>> renameThread(String threadId, String name) {
        return withClient(client -> client.renameThread(threadId, name));
    }

    CompletableFuture<Map<String, Object>> updateThreadDefaults(
            String threadId, String model, String effort, String tier) {
        return withClient(client -> client.updateThreadDefaults(threadId, model, effort, tier));
    }

    private synchronized ProjectScope effectiveProjectScope(ProjectScope projectScope) {
        return projectScope == null
                ? null
                : projectScope.withPermissionProfile(ProjectScope.PERMISSION_PROFILE);
    }

    private CompletableFuture<Void> ensureProjectScope(ProjectScope projectScope) {
        if (projectScope == null) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Working-project scope must not be null"));
        }
        String desiredSignature = projectScope.signature();
        CompletableFuture<Void> pending;
        boolean reconnect;
        synchronized (this) {
            if (client != null) {
                if (desiredSignature.equals(activeProjectScopeSignature)) {
                    return CompletableFuture.completedFuture(null);
                }
                pending = null;
                reconnect = true;
            } else if (connecting != null) {
                if (desiredSignature.equals(connectingProjectScopeSignature)) {
                    return connecting;
                }
                pending = connecting;
                reconnect = false;
            } else {
                pending = null;
                reconnect = false;
            }
        }
        if (reconnect) {
            disconnect();
            return connectForProjectScope(projectScope);
        }
        if (pending != null) {
            return pending.handle((ignored, error) -> null).thenCompose(ignored -> {
                disconnect();
                return connectForProjectScope(projectScope);
            });
        }
        return connectForProjectScope(projectScope);
    }

    private CompletableFuture<Void> connectForProjectScope(ProjectScope projectScope) {
        String desiredSignature = projectScope.signature();
        return connect().thenCompose(ignored -> {
            synchronized (this) {
                if (desiredSignature.equals(activeProjectScopeSignature)) {
                    return CompletableFuture.completedFuture(null);
                }
            }
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Working projects changed while Codex was connecting. Send the prompt again."));
        });
    }

    private <T> CompletableFuture<T> withProjectScope(ProjectScope projectScope, ClientCall<T> call) {
        return ensureProjectScope(projectScope).thenCompose(ignored -> withClient(call));
    }

    CompletableFuture<ThreadSnapshot> startThread(Path cwd, String model, List<Map<String, Object>> dynamicTools,
            ProjectScope projectScope) {
        return startThreadSession(cwd, model, dynamicTools, projectScope).thenApply(ThreadSession::thread);
    }

    CompletableFuture<ThreadSession> startThreadSession(Path cwd, String model,
            List<Map<String, Object>> dynamicTools, ProjectScope projectScope) {
        return startThreadSession(cwd, model, dynamicTools, projectScope, null);
    }

    CompletableFuture<ThreadSession> startThreadSession(Path cwd, String model,
            List<Map<String, Object>> dynamicTools, ProjectScope projectScope, String serviceTier) {
        return withProjectScope(projectScope, client -> client.startThreadSession(
                cwd, model, dynamicTools, effectiveProjectScope(projectScope), serviceTier));
    }

    CompletableFuture<ThreadSnapshot> resumeThread(String threadId, String model, ProjectScope projectScope) {
        return withProjectScope(projectScope, client -> client.resumeThread(
                threadId, model, effectiveProjectScope(projectScope)));
    }

    CompletableFuture<ThreadSession> resumeThreadSession(String threadId, ProjectScope projectScope) {
        return resumeThreadSession(threadId, null, projectScope);
    }

    CompletableFuture<ThreadSession> resumeThreadSession(
            String threadId, String modelOverride, ProjectScope projectScope) {
        return withProjectScope(projectScope, client -> client.resumeThreadSession(
                threadId, modelOverride, effectiveProjectScope(projectScope)));
    }

    CompletableFuture<ThreadSnapshot> readThreadMetadata(String threadId) {
        return withClient(client -> client.threadRead(threadId, false)).thenApply(snapshot -> {
            if (snapshot == null || !threadId.equals(snapshot.id())) {
                throw new IllegalStateException("History returned a different thread");
            }
            return snapshot;
        });
    }

    CompletableFuture<ThreadSnapshot> readThread(String threadId) {
        return withClient(client -> client.threadRead(threadId, true));
    }

    CompletableFuture<jp.updateit.editroom.mcchappy.core.ThreadDetailsPage> readThreadDetailsPage(
            String threadId, String cursor, boolean itemPages) {
        return withClient(client -> client.readThreadDetailsPage(threadId, cursor, itemPages));
    }

    synchronized CompletableFuture<Map<String, Object>> latestActivityTurn(String threadId) {
        return client == null ? CompletableFuture.completedFuture(Map.of()) : client.latestActivityTurn(threadId);
    }

    CompletableFuture<ThreadSnapshot> readThreadWindow(String threadId) {
        return withClient(client -> client.readThreadWindow(threadId));
    }

    CompletableFuture<Map<String, Object>> startTurn(String threadId, String text, Path cwd,
            String model, String effort, String collaborationMode, ProjectScope projectScope) {
        return startTurn(threadId, text, cwd, model, effort, collaborationMode, projectScope, null);
    }

    CompletableFuture<Map<String, Object>> startTurn(String threadId, String text, Path cwd,
            String model, String effort, String collaborationMode, ProjectScope projectScope, String serviceTier) {
        return withProjectScope(projectScope, client -> client.startTurn(
                threadId, withAgentsMdInstructions(client, text), cwd, model, effort, collaborationMode,
                effectiveProjectScope(projectScope), serviceTier));
    }

    CompletableFuture<Map<String, Object>> steerTurn(
            String threadId, String expectedTurnId, String instruction) {
        return withClient(client -> client.steerTurn(threadId, expectedTurnId, instruction));
    }

    CompletableFuture<Map<String, Object>> updateRunningTurnSettings(
            String threadId, String turnId, String model, String effort, String serviceTier) {
        return withClient(client -> client.updateRunningTurnSettings(
                threadId, turnId, model, effort, serviceTier));
    }

    /** A scoped, idle-thread policy update; never changes the filesystem sandbox. */
    CompletableFuture<Map<String, Object>> updateThreadApprovalMode(
            String threadId, String mode, ProjectScope projectScope) {
        return withProjectScope(projectScope, client -> client.updateThreadApprovalMode(
                threadId, mode, effectiveProjectScope(projectScope)));
    }

    CompletableFuture<Map<String, Object>> compactThread(String threadId) {
        return withClient(client -> client.compactThread(threadId));
    }

    CompletableFuture<Map<String, Object>> interrupt(String threadId, String turnId) {
        return withClient(client -> client.interrupt(threadId, turnId));
    }

    void addListener(Listener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private <T> CompletableFuture<T> withClient(ClientCall<T> call) {
        if (call == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Client call must not be null"));
        }
        return connect().thenCompose(ignored -> {
            CodexAppServerClient current;
            synchronized (this) {
                current = client;
            }
            if (current == null) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException("Codex App Server is not connected"));
            }
            return call.call(current);
        });
    }

    private static int preferenceSeconds(String key, int fallback, int minimum, int maximum) {
        int value = CodexPlugin.requireDefault().getPreferenceStore().getInt(key);
        if (value <= 0) {
            value = fallback;
        }
        return Math.max(minimum, Math.min(value, maximum));
    }

    private JsonRpcListener createRpcListener(Object connectionToken) {
        return new JsonRpcListener() {
            @Override
            public void onNotification(String method, Map<String, Object> params) {
                synchronized (CodexUiService.this) {
                    if (activeConnectionToken != connectionToken || drainingConnectionToken == connectionToken) return;
                    // Admission and EOF must agree on which events precede
                    // closure, even if the process watcher races the reader.
                    // Seal a saturated connection here as well, before another
                    // reader callback can admit state after a rejected event.
                    if (!notificationDispatcher.submit(connectionToken, method, params)) {
                        failOnNotificationOverflow(connectionToken);
                    }
                }
                // Only bounded payload copying/header inspection belongs on
                // this reader. File-system reads, parsing and rendering run on
                // the ordered dispatcher; process shutdown runs asynchronously.
            }

            @Override
            public CompletableFuture<Object> onServerRequest(ServerRequest request) {
                if (request == null) {
                    return CompletableFuture.completedFuture(Map.of("decision", "decline"));
                }
                if (!pendingServerRequestSlots.tryAcquire()) {
                    return CompletableFuture.completedFuture(Map.of("decision", "decline"));
                }
                CompletableFuture<Object> result = new CompletableFuture<>();
                pendingServerRequests.add(result);
                result.whenComplete((ignored, error) -> {
                    pendingServerRequests.remove(result);
                    pendingServerRequestSlots.release();
                });
                boolean accepted = serverRequestDispatcher.submit(
                        () -> dispatchServerRequest(connectionToken, request, result),
                        () -> result.complete(Map.of("decision", "decline")));
                if (!accepted) {
                    result.complete(Map.of("decision", "decline"));
                }
                return result;
            }

            @Override
            public void onStderr(String line) {
                // Normal tracing output belongs to the transport diagnostic tail,
                // not the one-line UI status. Display only actionable diagnostics
                // without ANSI codes, timestamps or internal logger prefixes.
                String summary = CodexStderrSummary.summarize(line);
                if (summary != null) {
                    queueTransportStatus(connectionToken, summary);
                }
            }

            @Override
            public void onProtocolError(String line, Throwable error) {
                Throwable safeError = error == null
                        ? new IllegalStateException("Unknown protocol error: " + line)
                        : error;
                notificationDispatcher.submitControl(() -> {
                    if (isActiveConnection(connectionToken)) {
                        notifyError("Protocol error", safeError);
                    }
                });
            }

            @Override
            public void onClosed(int exitCode, Throwable cause) {
                boolean duringConnectionAttempt;
                boolean duringLogin;
                synchronized (CodexUiService.this) {
                    if (activeConnectionToken != connectionToken || drainingConnectionToken == connectionToken) {
                        return;
                    }
                    duringConnectionAttempt = connecting != null;
                    duringLogin = loginInProgress;
                    client = null;
                    drainingConnectionToken = connectionToken;
                    activeRuntime = null;
                    activeProjectScopeSignature = null;
                    connectingProjectScopeSignature = null;
                }
                declinePendingServerRequests();
                submitTerminalTransportStatus(connectionToken, () -> {
                    if (duringConnectionAttempt) notifyStatus(
                            "App Server launch attempt exited (code " + exitCode + ")");
                    else if (duringLogin) notifyStatus(
                            "ChatGPT login transport exited (code " + exitCode
                                    + "); trying the fallback login flow");
                    else if (cause == null) notifyStatus("Disconnected (exit " + exitCode + ")");
                    else notifyError("App Server connection closed", cause);
                });
            }
        };
    }

    private void failOnNotificationOverflow(Object connectionToken) {
        CodexAppServerClient toClose;
        List<CompletableFuture<Object>> toDecline;
        synchronized (this) {
            if (activeConnectionToken != connectionToken || drainingConnectionToken == connectionToken) return;
            drainingConnectionToken = connectionToken;
            toClose = client;
            toDecline = List.copyOf(pendingServerRequests);
            client = null;
            activeRuntime = null;
            activeProjectScopeSignature = null;
            connectingProjectScopeSignature = null;
            submitTerminalTransportStatus(connectionToken, () -> notifyError("Codex notification queue overflow", new IOException(
                    "Codex notification queue is saturated; this worker was stopped "
                    + "after delivering the notifications already accepted")));
        }
        CompletableFuture.runAsync(() -> {
            // Capture this connection's requests before reconnect can add its
            // own requests. Closing the process must not block the reader.
            toDecline.forEach(request -> request.complete(Map.of("decision", "decline")));
            if (toClose != null) toClose.close();
        });
    }

    private void submitTerminalTransportStatus(Object connectionToken, Runnable callback) {
        Runnable terminal = () -> {
            synchronized (CodexUiService.this) {
                // Explicit disconnect/reconnect supersedes the old transport;
                // its late terminal must not stop or relabel a new connection.
                if (activeConnectionToken != connectionToken || drainingConnectionToken != connectionToken) return;
                activeConnectionToken = null;
                drainingConnectionToken = null;
            }
            callback.run();
        };
        boolean scheduled;
        synchronized (this) {
            if (activeConnectionToken != connectionToken || drainingConnectionToken != connectionToken) return;
            scheduled = notificationDispatcher.submitAfterQueuedNotifications(terminal);
        }
        if (!scheduled) terminal.run();
    }

    private void queueTransportStatus(Object connectionToken, String value) {
        pendingTransportStatus.set(new TransportStatus(connectionToken, value));
        scheduleTransportStatusDrain();
    }

    private void scheduleTransportStatusDrain() {
        if (!transportStatusScheduled.compareAndSet(false, true)) {
            return;
        }
        if (!notificationDispatcher.submitControl(this::drainTransportStatus)) {
            transportStatusScheduled.set(false);
            pendingTransportStatus.set(null);
        }
    }

    private void drainTransportStatus() {
        try {
            TransportStatus pending = pendingTransportStatus.getAndSet(null);
            if (pending != null && isActiveConnection(pending.connectionToken())) {
                notifyStatus(pending.value());
            }
        } finally {
            transportStatusScheduled.set(false);
            if (pendingTransportStatus.get() != null) {
                scheduleTransportStatusDrain();
            }
        }
    }

    private boolean isActiveConnection(Object connectionToken) {
        synchronized (this) {
            return activeConnectionToken == connectionToken;
        }
    }



    private void dispatchServerRequest(Object connectionToken, ServerRequest request,
            CompletableFuture<Object> result) {
        synchronized (this) {
            if (activeConnectionToken != connectionToken || drainingConnectionToken == connectionToken) {
                result.complete(Map.of("decision", "decline"));
                return;
            }
        }
        Listener listener = listeners.stream().findFirst().orElse(null);
        if (listener == null) {
            result.complete(Map.of("decision", "decline"));
            return;
        }
        try {
            CompletableFuture<Object> response = listener.onServerRequest(request);
            if (response == null) {
                result.complete(Map.of("decision", "decline"));
                return;
            }
            response.whenComplete((value, error) -> {
                if (error == null) {
                    result.complete(value == null ? Map.of() : value);
                } else {
                    result.completeExceptionally(error);
                }
            });
        } catch (RuntimeException error) {
            CodexPlugin.logError("Codex approval listener failed", error);
            result.complete(Map.of("decision", "decline"));
        }
    }

    private void dispatchNotification(Object connectionToken, String method, Map<String, Object> params) {
        synchronized (this) {
            if (activeConnectionToken != connectionToken) {
                return;
            }
        }
        Map<String, Object> safeParams = params == null ? Map.of() : params;
        for (Listener listener : listeners) {
            try {
                listener.onNotification(method == null ? "" : method, safeParams);
            } catch (RuntimeException error) {
                CodexPlugin.logError("Codex notification listener failed", error);
            }
        }
    }

    private void notifyStatus(String status) {
        String value = status == null ? "" : status;
        for (Listener listener : listeners) {
            try {
                listener.onStatus(value);
            } catch (RuntimeException error) {
                CodexPlugin.logError("Codex status listener failed", error);
            }
        }
    }

    private void notifyError(String message, Throwable error) {
        Throwable safeError = error == null
                ? new IllegalStateException(message == null ? "Unknown Codex error" : message)
                : error;
        CodexPlugin.logError(message == null ? "Codex error" : message, safeError);
        for (Listener listener : listeners) {
            try {
                listener.onError(message == null ? "Codex error" : message, safeError);
            } catch (RuntimeException listenerError) {
                CodexPlugin.logError("Codex error listener failed", listenerError);
            }
        }
    }

    void disconnect() {
        disconnectIfActive(null);
    }

    /** Token-aware disconnect: a late failure must not close a newer process. */
    private void disconnectIfActive(Object expectedConnectionToken) {
        CodexAppServerClient toClose;
        synchronized (this) {
            if (expectedConnectionToken != null
                    && activeConnectionToken != expectedConnectionToken) return;
            lifecycleGeneration++;
            toClose = client;
            client = null;
            activeConnectionToken = null;
            drainingConnectionToken = null;
            activeRuntime = null;
            activeAgentsMd = null;
            activeProjectScopeSignature = null;
            connectingProjectScopeSignature = null;
            connecting = null;
        }
        declinePendingServerRequests();
        if (toClose != null) {
            toClose.close();
        }
    }

    private void declinePendingServerRequests() {
        for (CompletableFuture<Object> pending : List.copyOf(pendingServerRequests)) {
            pending.complete(Map.of("decision", "decline"));
        }
        pendingServerRequests.clear();
    }

    @Override
    public void close() {
        cancelRuntimeOperations();
        disconnect();
        pendingTransportStatus.set(null);
        serverRequestDispatcher.close();
        notificationDispatcher.close();
        runtimeExecutor.shutdownNow();
    }

    private void cancelRuntimeOperations() {
        java.util.LinkedHashSet<CompletableFuture<?>> pending = new java.util.LinkedHashSet<>();
        synchronized (this) {
            if (connecting != null) {
                pending.add(connecting);
            }
            if (runtimePreparing != null) {
                pending.add(runtimePreparing);
            }
            if (latestRuntimeCheck != null) {
                pending.add(latestRuntimeCheck);
            }
            connecting = null;
            runtimePreparing = null;
            latestRuntimeCheck = null;
        }
        pending.forEach(future -> future.cancel(true));
    }

    private <T> CompletableFuture<T> submitRuntimeTask(java.util.function.Supplier<T> task) {
        try {
            return CompletableFuture.supplyAsync(task, runtimeExecutor);
        } catch (RejectedExecutionException rejected) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Codex runtime task queue is full or closed", rejected));
        }
    }

    private static ExecutorService newRuntimeExecutor() {
        return new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAX_RUNTIME_TASK_QUEUE),
                new RuntimeThreadFactory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    @FunctionalInterface
    private interface ClientCall<T> {
        CompletableFuture<T> call(CodexAppServerClient client);
    }

    private record TransportStatus(Object connectionToken, String value) {
    }

    private static final class RuntimeThreadFactory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "Codex managed runtime installer");
            thread.setDaemon(true);
            return thread;
        }
    }
}
