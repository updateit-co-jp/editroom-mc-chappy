package jp.updateit.editroom.mcchappy.tools.eclipse;

import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceRegistration;

import jp.updateit.editroom.mcchappy.core.DynamicToolProvider;

/** Registers the best Eclipse-backed provider available in the running IDE. */
public final class ToolsPlugin implements BundleActivator {
    private ServiceRegistration<DynamicToolProvider> registration;
    private DynamicToolProvider provider;

    @Override
    public void start(BundleContext context) {
        provider = createProvider(context.getBundle());
        registration = context.registerService(DynamicToolProvider.class, provider, null);
    }

    /**
     * Recovery entry point used by the UI when an older lazy-start state left this
     * bundle in STARTING without invoking its activator. The returned provider is
     * owned by the caller and must be closed when the UI bundle stops.
     */
    public static DynamicToolProvider createProviderForRecovery() {
        return createProvider(FrameworkUtil.getBundle(ToolsPlugin.class));
    }

    private static DynamicToolProvider createProvider(Bundle bundle) {
        boolean jdtInstalled = Platform.getBundle("org.eclipse.jdt.core") != null
                && Platform.getBundle("org.eclipse.jdt.core.manipulation") != null;
        if (jdtInstalled) {
            try {
                return new JdtEclipseToolProvider();
            } catch (LinkageError | RuntimeException error) {
                log(bundle, Status.warning(
                        "Eclipse JDT Codex tools could not start; falling back to workspace Problems and project-build access",
                        error));
                return new WorkspaceProblemsToolProvider(
                        "Eclipse Problems and project clean-build access are available, but Java-specific JDT tools failed to initialize: "
                                + concise(error) + ". See the Eclipse Error Log for the full stack trace.");
            }
        }
        return new WorkspaceProblemsToolProvider(
                "Eclipse Problems and project clean-build access are available. Install Eclipse JDT Core and JDT Core Manipulation "
                        + "to enable dependency inspection, formatting, and organize-imports tools.");
    }

    private static void log(Bundle bundle, Status status) {
        if (bundle != null) {
            Platform.getLog(bundle).log(status);
        }
    }

    private static String concise(Throwable error) {
        if (error == null) {
            return "unknown initialization error";
        }
        String message = error.getMessage();
        return error.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
    }

    @Override
    public void stop(BundleContext context) {
        if (registration != null) {
            registration.unregister();
            registration = null;
        }
        closeProvider(provider, context.getBundle());
        provider = null;
    }

    private static void closeProvider(DynamicToolProvider value, Bundle bundle) {
        if (value instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception error) {
                log(bundle, Status.warning("Unable to close Eclipse Codex tool provider cleanly", error));
            }
        }
    }
}
