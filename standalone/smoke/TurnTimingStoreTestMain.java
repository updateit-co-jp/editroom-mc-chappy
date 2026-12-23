package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;

public final class TurnTimingStoreTestMain {
    private TurnTimingStoreTestMain() {
    }

    public static void main(String[] args) throws Exception {
        Path file = Files.createTempDirectory("codex-turn-timing").resolve("timings.properties");
        TurnTimingStore first = new TurnTimingStore(file);
        first.put("thread-1", "turn-1", 72_345L);
        require(first.get("thread-1", "turn-1").orElseThrow() == 72_345L,
                "Stored duration must be readable immediately");
        TurnTimingStore reloaded = new TurnTimingStore(file);
        require(reloaded.get("thread-1", "turn-1").orElseThrow() == 72_345L,
                "Stored duration must survive reopening");
        System.out.println("TURN TIMING STORE TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
