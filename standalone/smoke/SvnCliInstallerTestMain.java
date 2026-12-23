package jp.updateit.editroom.mcchappy.core.svn;

import java.nio.file.*;
import java.util.Comparator;
import java.util.concurrent.CancellationException;

/** Offline installer regression, optionally using the original pinned vendor ZIPs. */
public final class SvnCliInstallerTestMain {
    private SvnCliInstallerTestMain() { }
    private static final SvnManagedBackend.Progress PROGRESS = new SvnManagedBackend.Progress() {
        @Override public void update(String message, long completed, long total) { }
        @Override public boolean cancelled() { return false; }
    };
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("codex-svn-install-test-").toRealPath();
        try {
            for (String platform : new String[] {"macosx", "linux"}) {
                var unsupported = new SvnCliInstaller(root, platform, "x86_64");
                require(!unsupported.supported(), "unsupported OS advertised as downloadable");
                try { unsupported.downloadUri(); throw new AssertionError("unsupported OS accepted"); }
                catch (IllegalStateException expected) { }
            }
            require(!new SvnCliInstaller(root, "win32", "x86").supported(), "unsupported architecture");
            var installer = new SvnCliInstaller(root, "win32", "x86_64");
            require(installer.executable() == null, "missing runtime");
            Path corrupt = Files.writeString(root.resolve("bad.zip"), "not a vendor archive");
            try { installer.installArchive(corrupt, PROGRESS); throw new AssertionError("unverified archive accepted"); }
            catch (java.io.IOException expected) { }
            require(installer.executable() == null, "failed install became active");
            for (int i = 0; i < args.length; i++) {
                String arch = i == 0 ? "x86_64" : "aarch64";
                var vendor = new SvnCliInstaller(root.resolve(arch), "win32", arch);
                Path archive = Path.of(args[i]);
                vendor.installArchive(archive, PROGRESS);
                Path executable = vendor.executable();
                require(executable != null && Files.size(executable) > 0, "missing client");
                require(Files.isRegularFile(executable.resolveSibling("libsvn_client-1.dll")), "required DLL missing");
                require(!Files.exists(executable.resolveSibling("svnadmin.exe")), "administrative executable included");
                try {
                    vendor.installArchive(archive, new SvnManagedBackend.Progress() {
                        @Override public void update(String message, long completed, long total) { }
                        @Override public boolean cancelled() { return true; }
                    });
                    throw new AssertionError("cancelled install accepted");
                } catch (CancellationException expected) { }
                require(executable.equals(vendor.executable()), "cancelled install changed selection");
                var polls = new java.util.concurrent.atomic.AtomicInteger();
                try {
                    vendor.installArchive(archive, new SvnManagedBackend.Progress() {
                        @Override public void update(String message, long completed, long total) { }
                        @Override public boolean cancelled() { return polls.incrementAndGet() > 5; }
                    });
                    throw new AssertionError("mid-extraction cancellation ignored");
                } catch (CancellationException expected) { }
                require(executable.equals(vendor.executable()), "partial extraction replaced installed runtime");
                Files.writeString(executable.resolveSibling("libsvn_client-1.dll"), "tampered");
                try { vendor.executable(); throw new AssertionError("corrupted DLL accepted"); }
                catch (java.io.IOException expected) { }
                vendor.installArchive(archive, PROGRESS);
                require(vendor.executable() != null && !vendor.executable().equals(executable), "repair did not replace corrupted installation");
            }
            System.out.println("SVN INSTALLER TESTS PASSED (vendor archives: " + args.length + ")");
        } finally {
            try (var paths = Files.walk(root)) { for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path); }
        }
    }
    private static void require(boolean value, String label) { if (!value) throw new AssertionError(label); }
}
