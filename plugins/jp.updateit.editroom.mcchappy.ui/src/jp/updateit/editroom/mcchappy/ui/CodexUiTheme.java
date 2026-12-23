package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.Text;

/** Applies the Codex palette consistently to the complete view hierarchy. */
final class CodexUiTheme implements AutoCloseable {
    private final CodexPalette palette;
    private final List<Color> ownedColors = new ArrayList<>();
    private final Color windowBackground;
    private final Color surfaceBackground;
    private final Color inputBackground;
    private final Color promptBackground;
    private final Color promptOutline;
    private final Color transcriptBackground;
    private final Color foreground;
    private final Color mutedForeground;
    private final Color selectionBackground;

    CodexUiTheme(Composite anchor) {
        if (anchor == null) {
            throw new IllegalArgumentException("anchor must not be null");
        }
        palette = CodexPalette.forBackground(anchor.getBackground().getRGB());
        windowBackground = own(anchor, palette.windowBackground());
        surfaceBackground = own(anchor, palette.surfaceBackground());
        inputBackground = own(anchor, palette.inputBackground());
        promptBackground = own(anchor, palette.promptBackground());
        promptOutline = own(anchor, palette.promptOutline());
        transcriptBackground = own(anchor, palette.transcriptBackground());
        foreground = own(anchor, palette.foreground());
        mutedForeground = own(anchor, palette.mutedForeground());
        selectionBackground = own(anchor, palette.selectionBackground());
    }

    CodexPalette palette() {
        return palette;
    }

    Color promptOutline() {
        return promptOutline;
    }

    Color surfaceBackground() {
        return surfaceBackground;
    }

    Color foreground() {
        return foreground;
    }

    Color mutedForeground() {
        return mutedForeground;
    }

    Color selectionBackground() {
        return selectionBackground;
    }

    void emphasizePrompt(Text prompt) {
        if (prompt != null && !prompt.isDisposed()) {
            prompt.setBackground(promptBackground);
            prompt.setForeground(foreground);
        }
    }

    void applyTree(Control control) {
        if (control == null || control.isDisposed()) {
            return;
        }
        apply(control);
        if (control instanceof Composite composite) {
            for (Control child : composite.getChildren()) {
                applyTree(child);
            }
        }
    }

    private void apply(Control control) {
        control.setForeground(foreground);

        if (control instanceof StyledText styledText) {
            styledText.setBackground(transcriptBackground);
            styledText.setForeground(foreground);
            styledText.setSelectionBackground(selectionBackground);
            styledText.setSelectionForeground(foreground);
            return;
        }
        if (control instanceof Text text) {
            text.setBackground(inputBackground);
            text.setForeground(foreground);
            return;
        }
        if (control instanceof Table table) {
            table.setBackground(surfaceBackground);
            table.setForeground(foreground);
            table.setHeaderBackground(inputBackground);
            table.setHeaderForeground(foreground);
            return;
        }
        if (control instanceof Combo combo) {
            combo.setBackground(inputBackground);
            combo.setForeground(foreground);
            return;
        }
        if (control instanceof Button button) {
            button.setBackground(surfaceBackground);
            button.setForeground(foreground);
            return;
        }
        if (control instanceof Label label) {
            label.setBackground(windowBackground);
            label.setForeground(label.getEnabled() ? foreground : mutedForeground);
            return;
        }
        if (control instanceof Composite composite) {
            composite.setBackground(windowBackground);
            composite.setForeground(foreground);
            return;
        }
        control.setBackground(windowBackground);
    }


    private Color own(Composite anchor, org.eclipse.swt.graphics.RGB rgb) {
        Color color = new Color(anchor.getDisplay(), rgb);
        ownedColors.add(color);
        return color;
    }

    @Override
    public void close() {
        for (Color color : ownedColors) {
            if (color != null && !color.isDisposed()) {
                color.dispose();
            }
        }
        ownedColors.clear();
    }
}
