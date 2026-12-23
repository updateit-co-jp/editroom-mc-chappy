package jp.updateit.editroom.mcchappy.ui;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleException;
import org.osgi.framework.ServiceReference;

import jp.updateit.editroom.mcchappy.core.DynamicToolProvider;
import jp.updateit.editroom.mcchappy.core.EclipseDynamicTools;

/** Lazily binds the optional Eclipse/JDT tool provider without a static JDT dependency. */
final class EclipseToolSupport implements AutoCloseable {
    private static final String TOOLS_BUNDLE = "jp.updateit.editroom.mcchappy.tools.eclipse";
    private static final String TOOLS_ACTIVATOR = "jp.updateit.editroom.mcchappy.tools.eclipse.ToolsPlugin";

    private final BundleContext context;
    private ServiceReference<DynamicToolProvider> reference;
    private DynamicToolProvider provider;
    private boolean ownsProvider;
    private String lastFailure;

    EclipseToolSupport(BundleContext context) {
        this.context = context;
    }

    synchronized boolean isAvailable() {
        return provider() != null;
    }

    synchronized Set<String> availableTools() {
        DynamicToolProvider current = provider();
        return current == null ? Set.of() : Set.copyOf(current.availableTools());
    }

    synchronized String availabilityMessage() {
        DynamicToolProvider current = provider();
        if (current != null) {
            String value = current.availabilityMessage();
            String base = value == null || value.isBlank() ? "Eclipse IDE tools are available" : value;
            return ownsProvider ? base + " (provider recovered directly)" : base;
        }
        Bundle tools = Platform.getBundle(TOOLS_BUNDLE);
        if (tools == null) {
            return "The Codex IDE tools bundle is not installed. Reinstall the complete EDITROOM-mc-chappy feature, "
                    + "including " + TOOLS_BUNDLE + ".";
        }
        String detail = lastFailure == null || lastFailure.isBlank() ? "no provider service was registered" : lastFailure;
        return "The Codex IDE tool provider is unavailable. Bundle state: " + stateName(tools.getState())
                + ". " + detail + ". See the Eclipse Error Log for the full initialization error.";
    }

    CompletableFuture<Object> execute(String namespace, String tool, Map<String, Object> arguments, Path cwd) {
        if (!EclipseDynamicTools.NAMESPACE.equals(namespace)) {
            return CompletableFuture.completedFuture(failure("Unknown dynamic tool namespace: " + namespace));
        }
        DynamicToolProvider current;
        synchronized (this) {
            current = provider();
        }
        if (current == null) {
            return CompletableFuture.completedFuture(failure(availabilityMessage()));
        }
        return current.execute(tool, arguments == null ? Map.of() : arguments, cwd);
    }

    private DynamicToolProvider provider() {
        if (provider != null) {
            return provider;
        }
        if (context == null) {
            lastFailure = "the UI bundle has no BundleContext";
            return null;
        }
        Bundle tools = Platform.getBundle(TOOLS_BUNDLE);
        if (tools == null) {
            lastFailure = "the optional tools bundle is missing";
            return null;
        }
        forceStart(tools);
        bindService();
        if (provider == null) {
            recoverProviderDirectly(tools);
        }
        return provider;
    }

    private void forceStart(Bundle bundle) {
        try {
            // 0.6.9 declared this service-only bundle lazy. A lazily started bundle can
            // remain STARTING forever because no consumer loads one of its classes.
            // Loading the activator forces that legacy state to activate; current
            // bundles are eager and are started normally.
            if (bundle.getState() == Bundle.STARTING) {
                bundle.loadClass(TOOLS_ACTIVATOR);
            }
            if (bundle.getState() != Bundle.ACTIVE) {
                bundle.start(Bundle.START_TRANSIENT);
            }
            if (bundle.getState() == Bundle.STARTING) {
                bundle.loadClass(TOOLS_ACTIVATOR);
            }
        } catch (BundleException | ClassNotFoundException | LinkageError | RuntimeException error) {
            rememberFailure("Unable to activate " + TOOLS_BUNDLE, error);
            CodexPlugin.logError("Unable to start optional Eclipse tool bundle", error);
        }
    }

    private void bindService() {
        ServiceReference<DynamicToolProvider> found = context.getServiceReference(DynamicToolProvider.class);
        if (found == null) {
            return;
        }
        DynamicToolProvider service = context.getService(found);
        if (service == null) {
            context.ungetService(found);
            lastFailure = "the OSGi provider service could not be obtained";
            return;
        }
        reference = found;
        provider = service;
        ownsProvider = false;
        lastFailure = null;
    }

    private void recoverProviderDirectly(Bundle bundle) {
        try {
            Class<?> activator = bundle.loadClass(TOOLS_ACTIVATOR);
            Method factory = activator.getMethod("createProviderForRecovery");
            Object value = factory.invoke(null);
            if (!(value instanceof DynamicToolProvider recovered)) {
                lastFailure = "the recovery factory returned an incompatible provider";
                return;
            }
            provider = recovered;
            ownsProvider = true;
            lastFailure = null;
            CodexPlugin.logInfo("Recovered Eclipse IDE tool provider directly from " + TOOLS_BUNDLE);
        } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException | LinkageError
                | RuntimeException error) {
            rememberFailure("Direct provider recovery failed", error);
            CodexPlugin.logError("Unable to recover Eclipse IDE tool provider", error);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause() == null ? error : error.getCause();
            rememberFailure("Direct provider recovery failed", cause);
            CodexPlugin.logError("Unable to recover Eclipse IDE tool provider", cause);
        }
    }

    private void rememberFailure(String prefix, Throwable error) {
        String message = error == null ? null : error.getMessage();
        lastFailure = prefix + ": " + (error == null ? "unknown error" : error.getClass().getSimpleName())
                + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static String stateName(int state) {
        return switch (state) {
        case Bundle.UNINSTALLED -> "UNINSTALLED";
        case Bundle.INSTALLED -> "INSTALLED";
        case Bundle.RESOLVED -> "RESOLVED";
        case Bundle.STARTING -> "STARTING";
        case Bundle.STOPPING -> "STOPPING";
        case Bundle.ACTIVE -> "ACTIVE";
        default -> "UNKNOWN(" + state + ")";
        };
    }

    private static Map<String, Object> failure(String text) {
        return Map.of(
                "contentItems", java.util.List.of(Map.of(
                        "type", "inputText",
                        "text", text == null ? "Eclipse tool service is unavailable" : text)),
                "success", false);
    }

    @Override
    public synchronized void close() {
        if (reference != null && context != null) {
            context.ungetService(reference);
        }
        if (ownsProvider && provider instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception error) {
                CodexPlugin.logError("Unable to close recovered Eclipse IDE tool provider", error);
            }
        }
        reference = null;
        provider = null;
        ownsProvider = false;
        lastFailure = null;
    }
}
