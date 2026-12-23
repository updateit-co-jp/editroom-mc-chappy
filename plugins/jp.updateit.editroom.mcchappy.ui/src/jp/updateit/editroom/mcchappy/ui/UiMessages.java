package jp.updateit.editroom.mcchappy.ui;

import java.text.MessageFormat;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;

/** Loads and applies the English/Japanese UI message bundles. */
final class UiMessages {
    private static final String BUNDLE_NAME = "jp.updateit.editroom.mcchappy.ui.messages";
    private static final String TEXT_KEY = UiMessages.class.getName() + ".textKey";
    private static final String TOOLTIP_KEY = UiMessages.class.getName() + ".tooltipKey";
    private static final String MESSAGE_KEY = UiMessages.class.getName() + ".messageKey";

    private UiMessages() {
    }

    static UiLanguage currentLanguage() {
        CodexPlugin plugin = CodexPlugin.getDefault();
        if (plugin == null) {
            return UiLanguage.SYSTEM;
        }
        return language(plugin.getPreferenceStore());
    }

    static UiLanguage language(IPreferenceStore store) {
        if (store == null) {
            return UiLanguage.SYSTEM;
        }
        return UiLanguage.fromPreference(store.getString(PreferenceConstants.UI_LANGUAGE));
    }

    static String text(String key, Object... arguments) {
        return text(currentLanguage(), key, arguments);
    }

    static String text(UiLanguage language, String key, Object... arguments) {
        UiLanguage safeLanguage = language == null ? UiLanguage.SYSTEM : language;
        String pattern;
        try {
            pattern = ResourceBundle.getBundle(BUNDLE_NAME, safeLanguage.locale(), UiMessages.class.getClassLoader())
                    .getString(key);
        } catch (MissingResourceException error) {
            return '!' + key + '!';
        }
        if (arguments == null || arguments.length == 0) {
            return pattern;
        }
        return new MessageFormat(pattern, safeLanguage.locale()).format(arguments);
    }

    static void bindText(Control control, String key) {
        control.setData(TEXT_KEY, key);
        apply(control, currentLanguage());
    }

    static void bindToolTip(Control control, String key) {
        control.setData(TOOLTIP_KEY, key);
        apply(control, currentLanguage());
    }

    static void bindMessage(Text control, String key) {
        control.setData(MESSAGE_KEY, key);
        apply(control, currentLanguage());
    }

    static void refreshTree(Control root) {
        refreshTree(root, currentLanguage());
    }

    static void refreshTree(Control root, UiLanguage language) {
        if (root == null || root.isDisposed()) {
            return;
        }
        apply(root, language);
        if (root instanceof Composite composite) {
            for (Control child : composite.getChildren()) {
                refreshTree(child, language);
            }
        }
    }

    private static void apply(Control control, UiLanguage language) {
        Object textKey = control.getData(TEXT_KEY);
        if (textKey instanceof String key) {
            String value = text(language, key);
            if (control instanceof Button button) {
                button.setText(value);
            } else if (control instanceof Label label) {
                label.setText(value);
            } else if (control instanceof Group group) {
                group.setText(value);
            }
        }
        Object tooltipKey = control.getData(TOOLTIP_KEY);
        if (tooltipKey instanceof String key) {
            control.setToolTipText(text(language, key));
        }
        Object messageKey = control.getData(MESSAGE_KEY);
        if (messageKey instanceof String key && control instanceof Text text) {
            text.setMessage(text(language, key));
        }
    }
}
