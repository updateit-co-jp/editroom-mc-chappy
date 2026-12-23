package jp.updateit.editroom.mcchappy.core;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Optional provider for IDE-hosted tools exposed to the Codex App Server.
 *
 * <p>The core and UI bundles do not depend on a concrete IDE implementation.
 * Providers are discovered as OSGi services and may remain absent without
 * preventing the base Codex client from resolving or starting.</p>
 */
public interface DynamicToolProvider {
    /** Namespace used in App Server dynamic tool calls. */
    String namespace();

    /** Human-readable availability detail for Preferences and diagnostics. */
    String availabilityMessage();

    /** Tool names that are operational in the current host installation. */
    Set<String> availableTools();

    /** Executes one tool call. */
    CompletableFuture<Object> execute(String tool, Map<String, Object> arguments, Path cwd);
}
