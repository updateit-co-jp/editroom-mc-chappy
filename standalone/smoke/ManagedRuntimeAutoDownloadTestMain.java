package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jp.updateit.editroom.mcchappy.core.CodexReleaseInstaller;
import jp.updateit.editroom.mcchappy.core.CodexReleaseInstaller.InstalledRuntime;
import jp.updateit.editroom.mcchappy.core.ServerRequest;

public final class ManagedRuntimeAutoDownloadTestMain {
    private ManagedRuntimeAutoDownloadTestMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected mock executable path");
        }
        Path mockExecutable = Path.of(args[0]).toAbsolutePath().normalize();
        verifyLatestStartupUpdate(mockExecutable);
        verifyOverrideSkipsStartupUpdate(mockExecutable);
        verifyPinnedAutoDownload(mockExecutable);
        System.out.println("MANAGED RUNTIME AUTO-DOWNLOAD TEST PASSED");
    }

    private static void verifyLatestStartupUpdate(Path mockExecutable) throws Exception {
        AtomicInteger installCount = new AtomicInteger();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        FakeResolver resolver = new FakeResolver(mockExecutable, installCount, "latest", true);
        CodexUiService service = new CodexUiService(resolver, executor);
        try {
            service.addListener(listener());
            CompletableFuture<Void> startupCheck = service.refreshManagedRuntimeAtStartup();
            CompletableFuture<Void> first = service.connect();
            CompletableFuture<Void> second = service.connect();
            require(first == second, "Concurrent Connect calls must share one connection future");
            startupCheck.get(10, TimeUnit.SECONDS);
            first.get(10, TimeUnit.SECONDS);
            require(installCount.get() == 1,
                    "latest must be checked exactly once and shared with automatic connection");
            require(service.accountRead().get(5, TimeUnit.SECONDS) != null,
                    "App Server must be usable after the startup update check");
            require(resolver.rememberedVersion == null,
                    "latest must remain the configured preference after resolving a numeric release");
            service.refreshManagedRuntimeAtStartup().get(5, TimeUnit.SECONDS);
            require(installCount.get() == 1,
                    "Repeated startup-check requests in one Eclipse session must reuse the completed check");
        } finally {
            service.close();
            executor.shutdownNow();
        }
    }

    private static void verifyOverrideSkipsStartupUpdate(Path mockExecutable) throws Exception {
        AtomicInteger installCount = new AtomicInteger();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        FakeResolver resolver = new FakeResolver(mockExecutable, installCount, "latest", true, true);
        CodexUiService service = new CodexUiService(resolver, executor);
        try {
            service.refreshManagedRuntimeAtStartup().get(5, TimeUnit.SECONDS);
            require(installCount.get() == 0,
                    "Executable overrides must take precedence over the managed latest startup check");
        } finally {
            service.close();
            executor.shutdownNow();
        }
    }

    private static void verifyPinnedAutoDownload(Path mockExecutable) throws Exception {
        AtomicInteger installCount = new AtomicInteger();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        FakeResolver resolver = new FakeResolver(mockExecutable, installCount, "9.9.9", false);
        CodexUiService service = new CodexUiService(resolver, executor);
        try {
            service.addListener(listener());
            service.connect().get(10, TimeUnit.SECONDS);
            require(installCount.get() == 1, "Missing pinned runtime must be installed exactly once");
            require("9.9.9".equals(resolver.rememberedVersion),
                    "Pinned managed version must be remembered after installation");
        } finally {
            service.close();
            executor.shutdownNow();
        }
    }

    private static CodexUiService.Listener listener() {
        return new CodexUiService.Listener() {
            @Override
            public void onNotification(String method, Map<String, Object> params) {
                // No-op.
            }

            @Override
            public CompletableFuture<Object> onServerRequest(ServerRequest request) {
                return CompletableFuture.completedFuture(Map.of("decision", "accept"));
            }

            @Override
            public void onStatus(String status) {
                // No-op.
            }

            @Override
            public void onError(String message, Throwable error) {
                throw new AssertionError(message, error);
            }
        };
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeResolver extends CodexExecutableResolver {
        private final Path executable;
        private final AtomicInteger installCount;
        private final String requestedVersion;
        private final boolean existingRuntimeAvailable;
        private final boolean executableOverride;
        private volatile boolean installed;
        private volatile String rememberedVersion;

        private FakeResolver(Path executable, AtomicInteger installCount, String requestedVersion,
                boolean existingRuntimeAvailable) {
            this(executable, installCount, requestedVersion, existingRuntimeAvailable, false);
        }

        private FakeResolver(Path executable, AtomicInteger installCount, String requestedVersion,
                boolean existingRuntimeAvailable, boolean executableOverride) {
            this.executable = executable;
            this.installCount = installCount;
            this.requestedVersion = requestedVersion;
            this.existingRuntimeAvailable = existingRuntimeAvailable;
            this.executableOverride = executableOverride;
        }

        @Override
        Resolution resolve() throws CodexExecutableNotFoundException {
            if (!existingRuntimeAvailable && !installed) {
                throw new CodexExecutableNotFoundException("Managed runtime is not installed");
            }
            return new Resolution(executable, false, "test installed managed runtime");
        }

        @Override
        boolean hasExecutableOverride() {
            return executableOverride;
        }

        @Override
        boolean isManagedMode() {
            return true;
        }

        @Override
        String managedVersion() {
            return requestedVersion;
        }

        @Override
        InstalledRuntime installManaged(String version, CodexReleaseInstaller.Progress progress)
                throws InterruptedException {
            installCount.incrementAndGet();
            progress.update("Checking test runtime", 0, 1);
            Thread.sleep(50);
            installed = true;
            String resolvedVersion = CodexExecutableResolver.isLatestVersion(version) ? "9.9.10" : version;
            progress.update("Test runtime ready", 1, 1);
            return new InstalledRuntime(resolvedVersion, executable, "mock", "test-sha256", Instant.now());
        }

        @Override
        void rememberManagedVersion(String version) {
            rememberedVersion = version;
        }

        @Override
        Resolution resolutionFor(InstalledRuntime runtime) {
            return new Resolution(runtime.executable(), false, "test managed runtime " + runtime.version());
        }
    }
}
