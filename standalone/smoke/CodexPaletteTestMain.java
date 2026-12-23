package jp.updateit.editroom.mcchappy.ui;

import org.eclipse.swt.graphics.RGB;

public final class CodexPaletteTestMain {
    private CodexPaletteTestMain() {
    }

    public static void main(String[] args) {
        CodexPalette dark = CodexPalette.forBackground(new RGB(20, 20, 20));
        require(dark.dark(), "dark background must select the dark palette");
        requireContrast(dark.foreground(), dark.windowBackground(), 7.0, "window text");
        requireContrast(dark.foreground(), dark.transcriptBackground(), 7.0, "transcript text");
        requireContrast(dark.foreground(), dark.promptBackground(), 7.0, "prompt text");
        require(CodexPalette.contrastRatio(dark.promptBackground(), dark.windowBackground()) >= 2.0,
                "prompt must be visibly distinct from its surrounding dark surface");
        requireContrast(dark.foreground(), dark.userBackground(), 7.0, "user text");
        requireContrast(dark.foreground(), dark.planBackground(), 7.0, "plan text");
        requireContrast(dark.foreground(), dark.auxiliaryBackground(), 7.0, "auxiliary text");
        requireContrast(dark.codeForeground(), dark.codeBackground(), 7.0, "code text");
        requireContrast(dark.assistantHeader(), dark.transcriptBackground(), 4.5, "assistant header");
        requireContrast(dark.userHeader(), dark.userBackground(), 4.5, "user header");
        requireContrast(dark.planHeader(), dark.planBackground(), 4.5, "plan header");
        requireContrast(dark.auxiliaryHeader(), dark.auxiliaryBackground(), 4.5, "auxiliary header");

        CodexPalette light = CodexPalette.forBackground(new RGB(245, 245, 245));
        require(!light.dark(), "light background must select the light palette");
        requireContrast(light.foreground(), light.windowBackground(), 7.0, "light window text");
        requireContrast(light.foreground(), light.promptBackground(), 7.0, "light prompt text");
        requireContrast(light.codeForeground(), light.codeBackground(), 7.0, "light code text");

        System.out.println("CODEX PALETTE CONTRAST TEST PASSED");
    }

    private static void requireContrast(RGB foreground, RGB background, double minimum, String name) {
        double actual = CodexPalette.contrastRatio(foreground, background);
        require(actual >= minimum, name + " contrast was " + actual + ", expected at least " + minimum);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
