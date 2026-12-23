package jp.updateit.editroom.mcchappy.ui;

import org.eclipse.jface.preference.IPreferenceStore;

final class PreferenceMigrations {
    private PreferenceMigrations() {
    }

    static void apply(IPreferenceStore store) {
        if (store == null) return;
        if (!store.getBoolean(PreferenceConstants.CONTEXT_MODE_DISABLED_BY_DEFAULT_MIGRATED)) {
            store.setValue(PreferenceConstants.CONTEXT_MODE_ENABLED, false);
            store.setValue(PreferenceConstants.CONTEXT_MODE_DISABLED_BY_DEFAULT_MIGRATED, true);
        }
        // Previously the bundled option only affected code and tables. Do not
        // silently replace an explicit conversation typeface on upgrade.
        if (!store.getBoolean(PreferenceConstants.CHAT_FONT_SOURCE_MIGRATED)) {
            if (!store.getString(PreferenceConstants.CHAT_FONT).isBlank()) {
                store.setValue(PreferenceConstants.CHAT_WEB_BUNDLED_FONT, false);
            }
            store.setValue(PreferenceConstants.CHAT_FONT_SOURCE_MIGRATED, true);
        }
    }
}
