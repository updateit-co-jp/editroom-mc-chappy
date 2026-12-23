package jp.updateit.editroom.mcchappy.ui;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.preference.IPreferenceStore;

public final class EclipseToolRegistryTestMain {
    private EclipseToolRegistryTestMain() {
    }

    public static void main(String[] args) {
        FakeStore store = new FakeStore();
        require(EclipseToolRegistry.configuredTools(store).isEmpty(), "tools must remain off by default");

        store.setBoolean(PreferenceConstants.ECLIPSE_TOOLS_ENABLED, true);
        List<String> readOnlyDefaults = EclipseToolRegistry.configuredTools(store);
        require(readOnlyDefaults.equals(List.of(
                EclipseToolRegistry.INSPECT_DEPENDENCIES,
                EclipseToolRegistry.GET_PROBLEMS)),
                "master-only opt-in must enable the read-only defaults");

        Set<String> all = Set.of(
                EclipseToolRegistry.INSPECT_DEPENDENCIES,
                EclipseToolRegistry.FORMAT_JAVA_FILE,
                EclipseToolRegistry.ORGANIZE_IMPORTS,
                EclipseToolRegistry.GET_PROBLEMS,
                EclipseToolRegistry.CLEAN_PROJECT_BUILD);
        List<Map<String, Object>> definitions = EclipseToolRegistry.definitions(store, all);
        require(definitions.size() == 1, "expected one Eclipse namespace");
        Map<String, Object> namespace = definitions.get(0);
        require("namespace".equals(namespace.get("type")), "canonical namespace type is missing");
        require(EclipseToolRegistry.NAMESPACE.equals(namespace.get("name")), "namespace name mismatch");
        require(((List<?>) namespace.get("tools")).size() == 2, "read-only defaults were not registered");

        Set<String> fallback = Set.of(EclipseToolRegistry.GET_PROBLEMS);
        require(EclipseToolRegistry.definitions(store, fallback).size() == 1,
                "Problems-only fallback must still produce dynamic tool definitions");
        require(EclipseToolRegistry.unavailableConfiguredTools(store, fallback)
                .equals(List.of(EclipseToolRegistry.INSPECT_DEPENDENCIES)),
                "unavailable JDT tool must be reported");
        require(!EclipseToolRegistry.registrationSignature(store, all)
                .equals(EclipseToolRegistry.registrationSignature(store, fallback)),
                "thread signature must change when provider availability changes");

        store.setBoolean(PreferenceConstants.TOOL_FORMAT, true);
        require(EclipseToolRegistry.configuredTools(store).equals(List.of(EclipseToolRegistry.FORMAT_JAVA_FILE)),
                "explicit child selections must replace implicit read-only defaults");
        require(EclipseToolRegistry.isToolPreference(PreferenceConstants.TOOL_FORMAT),
                "tool preference detection failed");

        store.setBoolean(PreferenceConstants.TOOL_FORMAT, false);
        store.setBoolean(PreferenceConstants.TOOL_CLEAN_PROJECT_BUILD, true);
        require(EclipseToolRegistry.configuredTools(store).equals(List.of(EclipseToolRegistry.CLEAN_PROJECT_BUILD)),
                "clean build must be an explicit opt-in tool");
        List<Map<String, Object>> cleanDefinitions = EclipseToolRegistry.definitions(store, all);
        require(cleanDefinitions.size() == 1, "clean build must register under the Eclipse namespace");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cleanTools = (List<Map<String, Object>>) cleanDefinitions.get(0).get("tools");
        require(cleanTools.size() == 1
                && EclipseToolRegistry.CLEAN_PROJECT_BUILD.equals(cleanTools.get(0).get("name")),
                "clean build definition was not registered");
        @SuppressWarnings("unchecked")
        Map<String, Object> cleanSchema = (Map<String, Object>) cleanTools.get(0).get("inputSchema");
        require(List.of("path").equals(cleanSchema.get("required")),
                "clean build must require an explicit project root path");
        require(EclipseToolRegistry.isToolPreference(PreferenceConstants.TOOL_CLEAN_PROJECT_BUILD),
                "clean build preference detection failed");

        System.out.println("ECLIPSE TOOL REGISTRY TEST PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeStore implements IPreferenceStore {
        private final Map<String, Boolean> booleans = new HashMap<>();

        void setBoolean(String key, boolean value) {
            booleans.put(key, value);
        }

        @Override
        public String getString(String key) {
            return "";
        }

        @Override
        public int getInt(String key) {
            return 0;
        }

        @Override
        public boolean getBoolean(String key) {
            return booleans.getOrDefault(key, false);
        }

        @Override
        public void setValue(String key, String value) {
            // Not needed by this test.
        }
    }
}
