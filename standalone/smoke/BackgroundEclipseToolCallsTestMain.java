package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;
import java.util.List;

import jp.updateit.editroom.mcchappy.core.EclipseDynamicTools;
import jp.updateit.editroom.mcchappy.core.ProjectScope;

public final class BackgroundEclipseToolCallsTestMain {
    private BackgroundEclipseToolCallsTestMain() { }

    public static void main(String[] args) {
        Path root = Path.of(".").toAbsolutePath().normalize();
        Path writeRoot = root.resolve("PRJ1");
        Path readonly = root.resolve("PRJ2");
        ProjectScope scope = new ProjectScope(root,
                List.of(new ProjectScope.ProjectRoot("PRJ1", writeRoot)), true, false);
        Path selected = BackgroundEclipseToolCalls.scopedPath("/PRJ1/src/Main.java", scope);
        require(writeRoot.resolve("src/Main.java").equals(selected),
                "Eclipse workspace paths must resolve to the selected project root");
        require(BackgroundEclipseToolCalls.scopeFailure(EclipseDynamicTools.FORMAT_JAVA_FILE,
                selected, scope) == null, "selected Java file must remain writable");
        require(BackgroundEclipseToolCalls.scopeFailure(EclipseDynamicTools.FORMAT_JAVA_FILE,
                readonly.resolve("A.java"), scope) != null,
                "modifying a nonselected project must be blocked");
        require(BackgroundEclipseToolCalls.scopeFailure(EclipseDynamicTools.GET_PROBLEMS,
                readonly, scope) == null,
                "read-only tools may inspect another project within the workspace");
        require(BackgroundEclipseToolCalls.scopeFailure(EclipseDynamicTools.FORMAT_JAVA_FILE,
                BackgroundEclipseToolCalls.scopedPath("PRJ1/../PRJ2/P.java", scope), scope) != null,
                "relative parent traversal must not escape the selected write root");
        require(BackgroundEclipseToolCalls.scopeFailure(EclipseDynamicTools.CLEAN_PROJECT_BUILD,
                selected, scope) != null, "clean build must reject non-root paths");
        require(BackgroundEclipseToolCalls.scopeFailure(EclipseDynamicTools.CLEAN_PROJECT_BUILD,
                writeRoot, scope) == null, "clean build must accept the exact selected project root");
        require(BackgroundEclipseToolCalls.scopedPath("\u0000bogus", scope) == null,
                "invalid operating-system paths must be rejected");
        System.out.println("BACKGROUND ECLIPSE TOOL SCOPE TEST PASSED");
    }

    private static void require(boolean success, String message) {
        if (!success) {
            throw new AssertionError(message);
        }
    }
}
