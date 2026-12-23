package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.preference.IPreferenceStore;

import jp.updateit.editroom.mcchappy.core.EclipseDynamicTools;

final class EclipseToolRegistry {
    static final String NAMESPACE = EclipseDynamicTools.NAMESPACE;
    static final String INSPECT_DEPENDENCIES = EclipseDynamicTools.INSPECT_DEPENDENCIES;
    static final String FORMAT_JAVA_FILE = EclipseDynamicTools.FORMAT_JAVA_FILE;
    static final String ORGANIZE_IMPORTS = EclipseDynamicTools.ORGANIZE_IMPORTS;
    static final String GET_PROBLEMS = EclipseDynamicTools.GET_PROBLEMS;
    static final String CLEAN_PROJECT_BUILD = EclipseDynamicTools.CLEAN_PROJECT_BUILD;

    private EclipseToolRegistry() {
    }

    static List<Map<String, Object>> definitions(IPreferenceStore store, Set<String> availableTools) {
        List<String> configured = configuredTools(store);
        if (configured.isEmpty() || availableTools == null || availableTools.isEmpty()) {
            return List.of();
        }
        ArrayList<Map<String, Object>> tools = new ArrayList<>();
        if (configured.contains(INSPECT_DEPENDENCIES) && availableTools.contains(INSPECT_DEPENDENCIES)) {
            tools.add(function(
                    INSPECT_DEPENDENCIES,
                    "Inspect Java file dependencies or a method call chain using the Eclipse JDT model. "
                            + "Use this when the user asks who calls a method, what it calls, or which Java types/files it depends on.",
                    objectSchema(
                            properties(
                                    "path", stringProperty("Workspace-relative or absolute path to a Java source file."),
                                    "member", stringProperty("Optional method name, for example render or render(String)."),
                                    "direction", enumProperty("Call-tree direction.", "outgoing", "incoming", "both"),
                                    "maxDepth", integerProperty("Maximum call-chain depth from 1 to 3.", 1, 3),
                                    "maxNodes", integerProperty("Maximum reported methods from 1 to 100.", 1, 100)),
                            List.of("path"))));
        }
        if (configured.contains(FORMAT_JAVA_FILE) && availableTools.contains(FORMAT_JAVA_FILE)) {
            tools.add(function(
                    FORMAT_JAVA_FILE,
                    "Format one Java source file using the active Eclipse project formatter settings. "
                            + "The tool refuses to overwrite a dirty editor.",
                    objectSchema(
                            properties("path", stringProperty("Workspace-relative or absolute path to a Java source file.")),
                            List.of("path"))));
        }
        if (configured.contains(ORGANIZE_IMPORTS) && availableTools.contains(ORGANIZE_IMPORTS)) {
            tools.add(function(
                    ORGANIZE_IMPORTS,
                    "Organize imports in one Java source file using Eclipse JDT import settings. "
                            + "The tool refuses to overwrite a dirty editor.",
                    objectSchema(
                            properties("path", stringProperty("Workspace-relative or absolute path to a Java source file.")),
                            List.of("path"))));
        }
        if (configured.contains(GET_PROBLEMS) && availableTools.contains(GET_PROBLEMS)) {
            tools.add(function(
                    GET_PROBLEMS,
                    "Read Eclipse Problems markers for an open Eclipse project, directory, or file. "
                            + "Read access follows the filesystem read preference; this tool never modifies files.",
                    objectSchema(
                            properties(
                                    "path", stringProperty("Workspace-relative or absolute selected project, directory, or file path."),
                                    "severity", enumProperty("Minimum severity to return.", "info", "warning", "error"),
                                    "limit", integerProperty("Maximum number of markers from 1 to 200.", 1, 200)),
                            List.of("path"))));
        }
        if (configured.contains(CLEAN_PROJECT_BUILD) && availableTools.contains(CLEAN_PROJECT_BUILD)) {
            tools.add(function(
                    CLEAN_PROJECT_BUILD,
                    "Refresh, clean, and fully rebuild one selected Eclipse project. "
                            + "Use this after external file changes when Build Automatically did not run.",
                    objectSchema(
                            properties("path", stringProperty(
                                    "Workspace-relative or absolute path to an open Eclipse project root.")),
                            List.of("path"))));
        }
        if (tools.isEmpty()) {
            return List.of();
        }
        return List.of(Map.of(
                "type", "namespace",
                "name", NAMESPACE,
                "description", "Preference-authorized Eclipse IDE tools. Read-only tools follow the filesystem read policy; modifying tools are restricted to selected working projects.",
                "tools", List.copyOf(tools)));
    }

    /**
     * Returns the tools selected by the user. Enabling the master switch without
     * selecting a child tool enables the two read-only tools; older versions
     * otherwise created a thread with an empty dynamicTools list and appeared to
     * do nothing.
     */
    static List<String> configuredTools(IPreferenceStore store) {
        if (store == null || !store.getBoolean(PreferenceConstants.ECLIPSE_TOOLS_ENABLED)) {
            return List.of();
        }
        ArrayList<String> configured = new ArrayList<>();
        if (store.getBoolean(PreferenceConstants.TOOL_DEPENDENCIES)) {
            configured.add(INSPECT_DEPENDENCIES);
        }
        if (store.getBoolean(PreferenceConstants.TOOL_FORMAT)) {
            configured.add(FORMAT_JAVA_FILE);
        }
        if (store.getBoolean(PreferenceConstants.TOOL_ORGANIZE_IMPORTS)) {
            configured.add(ORGANIZE_IMPORTS);
        }
        if (store.getBoolean(PreferenceConstants.TOOL_PROBLEMS)) {
            configured.add(GET_PROBLEMS);
        }
        if (store.getBoolean(PreferenceConstants.TOOL_CLEAN_PROJECT_BUILD)) {
            configured.add(CLEAN_PROJECT_BUILD);
        }
        if (configured.isEmpty()) {
            configured.add(INSPECT_DEPENDENCIES);
            configured.add(GET_PROBLEMS);
        }
        return List.copyOf(configured);
    }

    static List<String> unavailableConfiguredTools(IPreferenceStore store, Set<String> availableTools) {
        Set<String> safeAvailable = availableTools == null ? Set.of() : availableTools;
        return configuredTools(store).stream().filter(tool -> !safeAvailable.contains(tool)).toList();
    }

    static String configurationSignature(IPreferenceStore store) {
        List<String> configured = configuredTools(store);
        return configured.isEmpty() ? "disabled" : "enabled:" + String.join(",", configured);
    }

    static String registrationSignature(IPreferenceStore store, Set<String> availableTools) {
        List<String> configured = configuredTools(store);
        Set<String> safeAvailable = availableTools == null ? Set.of() : availableTools;
        List<String> registered = configured.stream().filter(safeAvailable::contains).toList();
        return configurationSignature(store) + ";registered:" + String.join(",", registered);
    }

    static boolean isToolPreference(String property) {
        return PreferenceConstants.ECLIPSE_TOOLS_ENABLED.equals(property)
                || PreferenceConstants.TOOL_DEPENDENCIES.equals(property)
                || PreferenceConstants.TOOL_FORMAT.equals(property)
                || PreferenceConstants.TOOL_ORGANIZE_IMPORTS.equals(property)
                || PreferenceConstants.TOOL_PROBLEMS.equals(property)
                || PreferenceConstants.TOOL_CLEAN_PROJECT_BUILD.equals(property);
    }

    static boolean isEnabled(IPreferenceStore store, String tool) {
        return configuredTools(store).contains(tool);
    }

    static String displayName(String tool) {
        return switch (tool) {
        case INSPECT_DEPENDENCIES -> "Java dependency inspection";
        case FORMAT_JAVA_FILE -> "Java formatter";
        case ORGANIZE_IMPORTS -> "Organize imports";
        case GET_PROBLEMS -> "Problems markers";
        case CLEAN_PROJECT_BUILD -> "Eclipse project clean build";
        default -> tool == null ? "unknown" : tool;
        };
    }

    private static Map<String, Object> function(String name, String description, Map<String, Object> schema) {
        return Map.of(
                "type", "function",
                "name", name,
                "description", description,
                "deferLoading", false,
                "inputSchema", schema);
    }

    private static Map<String, Object> objectSchema(Map<String, Object> properties, List<String> required) {
        LinkedHashMap<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return Map.copyOf(schema);
    }

    private static Map<String, Object> properties(Object... pairs) {
        LinkedHashMap<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            values.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return Map.copyOf(values);
    }

    private static Map<String, Object> stringProperty(String description) {
        return Map.of("type", "string", "description", description);
    }

    private static Map<String, Object> enumProperty(String description, String... values) {
        return Map.of("type", "string", "description", description, "enum", List.of(values));
    }

    private static Map<String, Object> integerProperty(String description, int minimum, int maximum) {
        return Map.of(
                "type", "integer",
                "description", description,
                "minimum", minimum,
                "maximum", maximum);
    }
}
