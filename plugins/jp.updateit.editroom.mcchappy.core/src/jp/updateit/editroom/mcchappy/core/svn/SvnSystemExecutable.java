package jp.updateit.editroom.mcchappy.core.svn;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds a user-installed Subversion client on macOS/Linux.
 *
 * <p>Only a fixed list of absolute package-manager locations is inspected. The host PATH is never
 * searched, so an unexpected {@code svn} earlier in PATH cannot be picked up. Windows uses the
 * managed download instead and is never probed here.</p>
 */
public final class SvnSystemExecutable {
    private static final List<String> MAC = List.of(
            "/opt/homebrew/bin/svn",   // Homebrew (Apple Silicon)
            "/usr/local/bin/svn",      // Homebrew (Intel) / manual install
            "/opt/local/bin/svn",      // MacPorts
            "/sw/bin/svn",             // Fink
            "/usr/bin/svn");           // Older Xcode command line tools
    private static final List<String> LINUX = List.of(
            "/usr/bin/svn",            // apt / dnf / yum / zypper / pacman
            "/usr/local/bin/svn",      // manual install
            "/bin/svn",
            "/home/linuxbrew/.linuxbrew/bin/svn", // Homebrew on Linux
            "/snap/bin/svn");

    /** Checks whether a candidate starts and reports a version; returns the version or null. */
    @FunctionalInterface
    public interface Probe {
        String version(Path executable) throws Exception;
    }

    public record Detected(Path executable, String version) { }

    private SvnSystemExecutable() { }

    /** True for platforms where a user-installed client is used instead of the managed download. */
    public static boolean applies(String os) {
        return "macosx".equals(os) || "linux".equals(os);
    }

    public static List<Path> candidates(String os) {
        List<String> names = "macosx".equals(os) ? MAC : "linux".equals(os) ? LINUX : List.of();
        List<Path> paths = new ArrayList<>();
        for (String name : names) paths.add(Path.of(name));
        return List.copyOf(paths);
    }

    /**
     * Returns the first candidate that is an executable regular file and answers
     * {@code --version --quiet}. Stubs such as a missing-Xcode {@code /usr/bin/svn} fail the probe
     * and the search continues. Returns null when nothing usable is installed.
     */
    public static Detected detect(List<Path> candidates, Probe probe) {
        for (Path candidate : candidates) {
            if (!candidate.isAbsolute() || !Files.isRegularFile(candidate) || !Files.isExecutable(candidate)) continue;
            try {
                String version = probe.version(candidate);
                if (version != null && version.strip().matches("[0-9]+\\.[0-9]+\\.[0-9]+.*"))
                    return new Detected(candidate, version.strip());
            } catch (Exception unusable) {
                // Try the next fixed location.
            }
        }
        return null;
    }

    public static String installHint(String os) {
        return "macosx".equals(os)
                ? "Install Subversion with Homebrew (brew install subversion) or MacPorts (sudo port install subversion)"
                : "Install Subversion with the distribution package manager (e.g. sudo apt install subversion or sudo dnf install subversion)";
    }

    public static String notFoundMessage(String os, List<Path> candidates) {
        return "SVN CLI was not found. " + installHint(os) + ", then click Check availability. Searched: "
                + String.join(", ", candidates.stream().map(Path::toString).toList()) + " (PATH is not searched).";
    }
}
