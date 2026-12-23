package jp.updateit.editroom.mcchappy.core;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class ApprovalSummaryTestMain {
    private ApprovalSummaryTestMain() { }

    public static void main(String[] args) {
        Path root = Path.of(System.getProperty("java.io.tmpdir"), "ws").toAbsolutePath().normalize();
        ApprovalSummary plain = ApprovalSummary.command(Map.of(
                "command", "/bin/bash -lc 'mvn -q test'",
                "cwd", root.resolve("proj/core").toString(),
                "commandActions", List.of(Map.of("type", "unknown", "command", "mvn -q test"))), root);
        require(plain.program().equals("mvn -q test"), "shell wrapper must be removed: " + plain.program());
        require(plain.location().equals(Path.of("proj", "core").toString()), "cwd relative to workspace");
        require(!plain.elevated() && plain.reason().isEmpty(), "no extra permissions");

        ApprovalSummary windows = ApprovalSummary.command(Map.of(
                "command", "\"C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe\" -Command \"Get-Content src\\A.java\"",
                "cwd", "C:\\elsewhere",
                "reason", "Sandbox\nfailed;\tretry without sandbox?",
                "commandActions", List.of(
                        Map.of("type", "read", "name", "A.java", "path", root.resolve("src/A.java").toString()),
                        Map.of("type", "search", "query", "TODO", "path", root.resolve("src").toString()),
                        Map.of("type", "listFiles"))),
                root);
        require(windows.program().equals("Get-Content src\\A.java"), "PowerShell wrapper: " + windows.program());
        require(windows.location().equals("C:\\elsewhere"), "outside paths are shown unchanged");
        require(windows.reason().equals("Sandbox failed; retry without sandbox?"), "reason must be one line");
        require(windows.actions().size() == 3
                && windows.actions().get(0).target().equals(Path.of("src", "A.java").toString())
                && windows.actions().get(1).target().equals("TODO @ src")
                && windows.actions().get(2).target().isEmpty(), "actions: " + windows.actions());

        ApprovalSummary elevated = ApprovalSummary.command(Map.of(
                "command", "npm install",
                "cwd", root.toString(),
                "additionalPermissions", Map.of(
                        "fileSystem", Map.of("write", List.of("/home/u/.npm"), "read", List.of(root.resolve("a").toString())),
                        "network", Map.of("enabled", true))), root);
        require(elevated.elevated() && elevated.network() && elevated.location().equals("."), "elevation must be flagged");
        require(elevated.extraWrites().equals(List.of("/home/u/.npm")) && elevated.extraReads().equals(List.of("a")),
                "extra permissions listed");
        require(ApprovalSummary.command(Map.of("networkApprovalContext", Map.of("host", "example.com")), root).network(),
                "network approval context counts as network");

        String hostile = "x".repeat(10_000) + "\n\u0007";
        ApprovalSummary bounded = ApprovalSummary.command(Map.of("command", hostile, "reason", hostile), null);
        require(bounded.program().length() <= ApprovalSummary.MAX_VALUE_CHARS + 1
                && bounded.reason().length() <= ApprovalSummary.MAX_VALUE_CHARS + 1, "values are bounded");
        java.util.ArrayList<Object> many = new java.util.ArrayList<>();
        for (int i = 0; i < 50; i++) many.add("/p" + i);
        ApprovalSummary crowded = ApprovalSummary.command(Map.of("additionalPermissions",
                Map.of("fileSystem", Map.of("write", many))), root);
        require(crowded.extraWrites().size() == ApprovalSummary.MAX_ENTRIES + 1
                && crowded.extraWrites().get(ApprovalSummary.MAX_ENTRIES).contains("+42"), "list is bounded");
        require(!ApprovalSummary.command(null, root).elevated(), "missing params");
        System.out.println("APPROVAL SUMMARY TESTS PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
