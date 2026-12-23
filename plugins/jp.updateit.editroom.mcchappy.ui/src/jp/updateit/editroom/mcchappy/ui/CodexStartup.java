package jp.updateit.editroom.mcchappy.ui;

import org.eclipse.ui.IStartup;

/** Performs non-blocking managed-runtime maintenance when Eclipse starts. */
public final class CodexStartup implements IStartup {
    @Override
    public void earlyStartup() {
        CodexPlugin.requireDefault().service().refreshManagedRuntimeAtStartup()
                .exceptionally(error -> {
                    CodexPlugin.logError("Codex CLI startup update check failed", error);
                    return null;
                });
    }
}
