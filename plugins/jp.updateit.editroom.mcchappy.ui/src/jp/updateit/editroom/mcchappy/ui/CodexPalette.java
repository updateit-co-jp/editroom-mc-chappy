package jp.updateit.editroom.mcchappy.ui;

import org.eclipse.swt.graphics.RGB;

/**
 * High-contrast palette used by the Codex view.
 *
 * <p>The previous implementation derived every role color by blending the
 * current widget background with the selection color. On dark themes that
 * produced several nearly identical middle-gray surfaces. This palette uses
 * fixed semantic colors with deliberate luminance separation instead.</p>
 */
record CodexPalette(
        boolean dark,
        RGB windowBackground,
        RGB surfaceBackground,
        RGB inputBackground,
        RGB promptBackground,
        RGB promptOutline,
        RGB transcriptBackground,
        RGB foreground,
        RGB mutedForeground,
        RGB border,
        RGB selectionBackground,
        RGB userBackground,
        RGB planBackground,
        RGB auxiliaryBackground,
        RGB codeBackground,
        RGB codeForeground,
        RGB assistantHeader,
        RGB userHeader,
        RGB planHeader,
        RGB auxiliaryHeader) {

    static CodexPalette forBackground(RGB background) {
        return relativeLuminance(background) < 0.50 ? darkPalette() : lightPalette();
    }

    private static CodexPalette darkPalette() {
        return new CodexPalette(
                true,
                rgb(15, 18, 24),       // window
                rgb(22, 27, 36),       // surface
                rgb(17, 21, 29),       // regular input
                rgb(56, 73, 91),       // prompt: clearly distinct on Windows dark theme
                rgb(100, 150, 200),    // prompt outline
                rgb(12, 15, 21),       // transcript
                rgb(232, 237, 244),    // primary text
                rgb(171, 182, 196),    // secondary text
                rgb(58, 68, 82),       // borders
                rgb(37, 70, 108),      // selection
                rgb(24, 43, 61),       // user message
                rgb(42, 34, 58),       // plan message
                rgb(27, 33, 43),       // system/reasoning/tool message
                rgb(7, 10, 15),        // code
                rgb(241, 245, 249),    // code text
                rgb(130, 177, 255),    // Codex header
                rgb(117, 218, 180),    // user header
                rgb(205, 169, 255),    // plan header
                rgb(244, 202, 122));   // system/tool header
    }

    private static CodexPalette lightPalette() {
        return new CodexPalette(
                false,
                rgb(245, 247, 250),
                rgb(255, 255, 255),
                rgb(255, 255, 255),
                rgb(232, 243, 255),
                rgb(64, 117, 169),
                rgb(250, 251, 253),
                rgb(30, 38, 48),
                rgb(87, 99, 113),
                rgb(194, 203, 214),
                rgb(214, 231, 252),
                rgb(229, 242, 255),
                rgb(241, 234, 255),
                rgb(238, 241, 245),
                rgb(22, 27, 34),
                rgb(244, 247, 250),
                rgb(31, 93, 174),
                rgb(17, 111, 79),
                rgb(103, 59, 168),
                rgb(137, 82, 0));
    }

    static double contrastRatio(RGB first, RGB second) {
        double lighter = Math.max(relativeLuminance(first), relativeLuminance(second));
        double darker = Math.min(relativeLuminance(first), relativeLuminance(second));
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static double relativeLuminance(RGB rgb) {
        return 0.2126 * linear(rgb.red) + 0.7152 * linear(rgb.green) + 0.0722 * linear(rgb.blue);
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static RGB rgb(int red, int green, int blue) {
        return new RGB(red, green, blue);
    }
}
