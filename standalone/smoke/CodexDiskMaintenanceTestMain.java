package jp.updateit.editroom.mcchappy.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

public final class CodexDiskMaintenanceTestMain {
    private CodexDiskMaintenanceTestMain() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("codex-disk-maintenance-test");
        try {
            Path log = root.resolve("logs_2.sqlite");
            Path wal = Path.of(log + "-wal");
            Path shm = Path.of(log + "-shm");
            Path state = root.resolve("state_5.sqlite");

            Files.writeString(log, "diagnostic-log", StandardCharsets.UTF_8);
            Files.writeString(wal, "wal", StandardCharsets.UTF_8);
            Files.writeString(shm, "shm", StandardCharsets.UTF_8);
            Files.writeString(state, "conversation-state", StandardCharsets.UTF_8);
            CodexDiskMaintenance.Result legacy = CodexDiskMaintenance.maintainBeforeLaunch(
                    "0.159.0", List.of(log), false);
            require(legacy.performed(), "pre-0.160 diagnostic DB must be recreated");
            require(!Files.exists(log) && !Files.exists(wal) && !Files.exists(shm),
                    "diagnostic SQLite family was not removed");
            require(Files.readString(state, StandardCharsets.UTF_8).equals("conversation-state"),
                    "state/history database must never be touched");

            Files.writeString(log, "small-modern-log", StandardCharsets.UTF_8);
            CodexDiskMaintenance.Result modern = CodexDiskMaintenance.maintainBeforeLaunch(
                    "0.160.0", List.of(log), false);
            require(!modern.performed() && Files.exists(log),
                    "0.160+ small log DB must be left to upstream background reclamation");

            CodexDiskMaintenance.Result busy = CodexDiskMaintenance.maintainBeforeLaunch(
                    "0.159.0", List.of(log), true);
            require(!busy.performed() && Files.exists(log),
                    "maintenance must not remove an open DB while another Codex process is running");

            System.out.println("CODEX DISK MAINTENANCE TEST PASSED");
        } finally {
            if (Files.exists(root)) {
                try (var walk = Files.walk(root)) {
                    for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
