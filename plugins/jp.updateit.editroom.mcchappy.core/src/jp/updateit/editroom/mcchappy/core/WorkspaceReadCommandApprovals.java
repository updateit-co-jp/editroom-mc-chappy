package jp.updateit.editroom.mcchappy.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scoped compatibility approval for literal workspace discovery. This is NOT a general shell
 * allow-list: no pipelines, scripts, arbitrary arguments, or session-wide grants.
 */
public final class WorkspaceReadCommandApprovals {
    // Deliberately require the system PowerShell 5.1 binary (no arbitrary pwsh on PATH).
    private static final Pattern WINDOWS_POWERSHELL = Pattern.compile(
            "^\"[A-Z]:\\\\Windows\\\\System32\\\\WindowsPowerShell\\\\v1\\.0\\\\powershell\\.exe\""
                    + " -Command \"([^\"\\r\\n]+)\"$", Pattern.CASE_INSENSITIVE);
    // Exactly `rg --files [-g GLOB]... DIRECTORY`; no PowerShell metacharacters.
    private static final Pattern SAFE_FILE_LIST = Pattern.compile(
            "^rg --files(?: -g (?:'[A-Za-z0-9_./*?+-]+'|[A-Za-z0-9_./*?+-]+))*"
                    + " ([A-Za-z0-9_./-]+)$", Pattern.CASE_INSENSITIVE);

    private WorkspaceReadCommandApprovals() { }

    private static boolean safeDiscovery(String command) {
        return command.matches("(?i)Get-Command (?:python|python3|sqlite3|rg|git)(?:, ?(?:python|python3|sqlite3|rg|git))* -ErrorAction SilentlyContinue(?: \\| Select-Object (?:Name|Source|Path|CommandType|Version)(?:, ?(?:Name|Source|Path|CommandType|Version))*)?");
    }

    /** For an exact safe match, answer once. Everything else uses normal approval. */
    public static Map<String, Object> automaticResponse(ServerRequest request, ProjectScope scope) {
        if (request == null || !"item/commandExecution/requestApproval".equals(request.method())
                || scope == null || scope.workspaceRoot() == null) {
            return null;
        }
        Map<String, Object> params = JsonValues.object(request.params());
        if (!JsonValues.object(params.get("additionalPermissions")).isEmpty()
                || params.containsKey("additionalPermissions") && params.get("additionalPermissions") != null) {
            return null;
        }
        String command = JsonValues.string(params.get("command"));
        String cwdValue = JsonValues.string(params.get("cwd"));
        if (command == null || command.length() > 4_096 || cwdValue == null || cwdValue.length() > 4_096) {
            return null;
        }
        Matcher shell = WINDOWS_POWERSHELL.matcher(command);
        String inner = shell.matches() ? shell.group(1) : command;
        Matcher fileList = SAFE_FILE_LIST.matcher(inner);
        boolean discovery = safeDiscovery(inner);
        if (!(shell.matches() && fileList.matches()) && !discovery) return null;
        if (params.containsKey("commandActions") && !(params.get("commandActions") instanceof List<?>)) {
            return null;
        }
        for (Object action : JsonValues.array(params.get("commandActions"))) {
            Map<String, Object> actionMap = JsonValues.object(action);
            String type = JsonValues.string(actionMap.get("type"));
            if (!"unknown".equalsIgnoreCase(type) && !"read".equalsIgnoreCase(type)) {
                return null;
            }
            String actionCommand = JsonValues.string(actionMap.get("command"));
            if (actionCommand != null && !actionCommand.equals(inner)) {
                return null;
            }
        }
        try {
            Path cwd = Path.of(cwdValue).toAbsolutePath().normalize();
            if (!scope.allowsWorkspaceRead(cwd) || !Files.isDirectory(cwd)) return null;
            List<String> targets = fileList.matches() ? List.of(fileList.group(1)) : List.of();
            for (String target : targets) {
                Path requested = cwd.resolve(target.replace('\\', '/')).normalize();
                if (!scope.allowsWorkspaceRead(requested) || fileList.matches() && !Files.isDirectory(requested)) return null;
            }
        } catch (RuntimeException error) {
            return null;
        }
        // Never use acceptForSession: permissions for subsequent arbitrary shell
        // commands are NOT implied by this single read-only discovery request.
        return Map.of("decision", "accept");
    }
}
