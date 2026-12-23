package jp.updateit.editroom.mcchappy.core.svn;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Fixed-location detection of a user-installed SVN client on macOS/Linux; PATH is never consulted. */
public final class SvnSystemExecutableTestMain {
    private SvnSystemExecutableTestMain() { }
    public static void main(String[] args) throws Exception {
        require(SvnSystemExecutable.applies("macosx") && SvnSystemExecutable.applies("linux"), "macOS/Linux use system svn");
        require(!SvnSystemExecutable.applies("win32"), "Windows keeps the managed download");
        require(SvnSystemExecutable.candidates("win32").isEmpty(), "no Windows probing");
        require(SvnSystemExecutable.candidates("macosx").getFirst().equals(Path.of("/opt/homebrew/bin/svn")), "Homebrew ARM first");
        for (String os : new String[] {"macosx", "linux"})
            for (Path p : SvnSystemExecutable.candidates(os)) require(p.isAbsolute() && p.getFileName().toString().equals("svn"), "fixed absolute: " + p);

        Path dir = Files.createTempDirectory("codex-svn-detect-test-").toRealPath();
        try {
            Path missing = dir.resolve("missing/svn");
            Path stub = executable(dir.resolve("stub/svn"));          // e.g. an Xcode shim that fails --version
            Path notExec = Files.createDirectories(dir.resolve("plain")).resolve("svn");
            Files.writeString(notExec, "");
            Path good = executable(dir.resolve("good/svn"));
            Path later = executable(dir.resolve("later/svn"));
            List<Path> probed = new ArrayList<>();
            var detected = SvnSystemExecutable.detect(List.of(missing, Path.of("relative/svn"), notExec, stub, good, later), p -> {
                probed.add(p);
                if (p.equals(stub)) throw new Exception("xcrun: error: unable to find utility \"svn\"");
                return "1.14.5\n";
            });
            require(detected != null && detected.executable().equals(good) && detected.version().equals("1.14.5"), "first working candidate");
            require(probed.equals(List.of(stub, good)), "only existing executables probed in order: " + probed);
            require(SvnSystemExecutable.detect(List.of(good), p -> "not a version") == null, "version output required");
            require(SvnSystemExecutable.detect(List.of(missing), p -> "1.14.5") == null, "nothing installed");
            String message = SvnSystemExecutable.notFoundMessage("macosx", SvnSystemExecutable.candidates("macosx"));
            require(message.contains("brew install subversion") && message.contains("/opt/homebrew/bin/svn") && message.contains("PATH is not searched"), message);
            require(SvnSystemExecutable.notFoundMessage("linux", SvnSystemExecutable.candidates("linux")).contains("apt install subversion"), "linux hint");

            // Real client on this host, if one is installed at a fixed location (informational).
            String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
            String platform = os.contains("mac") ? "macosx" : os.contains("linux") ? "linux" : "win32";
            var host = SvnSystemExecutable.detect(SvnSystemExecutable.candidates(platform), p -> {
                Process process = new ProcessBuilder(p.toString(), "--version", "--quiet").redirectErrorStream(true).start();
                String out = new String(process.getInputStream().readAllBytes());
                return process.waitFor() == 0 ? out : null;
            });
            System.out.println("SVN SYSTEM EXECUTABLE DETECTION TESTS PASSED (host: "
                    + (host == null ? "none" : host.executable() + " " + host.version()) + ")");
        } finally {
            try (var files = Files.walk(dir)) {
                for (Path p : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }
    private static Path executable(Path path) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, "#!/bin/sh\n");
        try { Files.setPosixFilePermissions(path, Set.of(java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                java.nio.file.attribute.PosixFilePermission.OWNER_WRITE, java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE)); }
        catch (UnsupportedOperationException windows) { /* Windows files are executable by default. */ }
        return path;
    }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
