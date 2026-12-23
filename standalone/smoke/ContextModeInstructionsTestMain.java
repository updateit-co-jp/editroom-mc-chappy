package jp.updateit.editroom.mcchappy.core;

public final class ContextModeInstructionsTestMain {
    private ContextModeInstructionsTestMain() {
    }

    public static void main(String[] args) {
        String original = "Inspect the build log.";
        String augmented = ContextModeInstructions.augment(original);
        require(augmented.contains("<codex-eclipse-context-mode>"), "routing marker missing");
        require(augmented.contains("ctx_execute"), "context-mode routing tools missing");
        require(ContextModeInstructions.augment(augmented).equals(augmented), "augment must be idempotent");
        require(ContextModeInstructions.strip(augmented).equals(original), "strip must restore the user message");
        System.out.println("CONTEXT MODE INSTRUCTION TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
