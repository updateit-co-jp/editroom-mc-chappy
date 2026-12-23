package jp.updateit.editroom.mcchappy.ui;

import java.util.Locale;

/** Supported user-interface languages. */
enum UiLanguage {
    SYSTEM(PreferenceConstants.UI_LANGUAGE_SYSTEM),
    ENGLISH(PreferenceConstants.UI_LANGUAGE_ENGLISH),
    JAPANESE(PreferenceConstants.UI_LANGUAGE_JAPANESE);

    private final String preferenceValue;

    UiLanguage(String preferenceValue) {
        this.preferenceValue = preferenceValue;
    }

    String preferenceValue() {
        return preferenceValue;
    }

    Locale locale() {
        if (this == JAPANESE) {
            return Locale.JAPANESE;
        }
        if (this == ENGLISH) {
            return Locale.ENGLISH;
        }
        return Locale.getDefault().getLanguage().equals(Locale.JAPANESE.getLanguage())
                ? Locale.JAPANESE
                : Locale.ENGLISH;
    }

    int selectionIndex() {
        return switch (this) {
        case SYSTEM -> 0;
        case ENGLISH -> 1;
        case JAPANESE -> 2;
        };
    }

    static UiLanguage fromSelectionIndex(int index) {
        return switch (index) {
        case 1 -> ENGLISH;
        case 2 -> JAPANESE;
        default -> SYSTEM;
        };
    }

    static UiLanguage fromPreference(String value) {
        if (PreferenceConstants.UI_LANGUAGE_ENGLISH.equals(value)) {
            return ENGLISH;
        }
        if (PreferenceConstants.UI_LANGUAGE_JAPANESE.equals(value)) {
            return JAPANESE;
        }
        return SYSTEM;
    }
}
