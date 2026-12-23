#!/usr/bin/env python3
"""Test the actual View's model refresh with controlled async responses."""
from pathlib import Path
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
view = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java'
extract = runpy.run_path(str(ROOT / 'tools/verify-new-thread-send.py'))['extract']

HARNESS = r"""
import java.util.*;
import java.util.concurrent.*;

final class CodexView {
    String desiredModelId = "existing", desiredReasoningEffort = "high";
    boolean reasoningEffortSelectionInitialized = true;
    final Combo modelCombo = new Combo();
    List<ModelInfo> models = List.of(new ModelInfo("existing", false));
    final CodexUiService service = new CodexUiService();
    String appliedEffort;
    boolean appliedDefault;
    int applied;
    record ModelInfo(String id, boolean hidden) { }
    record ModelResult(List<ModelInfo> data) { }

    static final class Combo {
        final List<String> values = new ArrayList<>(List.of("existing"));
        int index;
        void removeAll() { values.clear(); index = -1; }
        void add(String model) { values.add(model); }
        void select(int value) { index = value; }
        boolean isDisposed() { return false; }
    }
    static final class CodexUiService {
        long generation;
        CompletableFuture<ModelResult> next;
        CompletableFuture<ModelResult> modelList() { return next = new CompletableFuture<>(); }
        long connectionGeneration() { return generation; }
        boolean isConnected() { return true; }
    }
    String selectedModel() { return modelCombo.index < 0 ? null : modelCombo.values.get(modelCombo.index); }
    String selectedEffort() { return "provisional"; }
    void ui(Runnable method) { method.run(); }
    void showError(String message, Throwable error) { throw new AssertionError(message, error); }
    void rememberLastUsedModel(String value) { }
    void updateEffortCombo(String effort, boolean explicitDefault, boolean startupDefault) {
        applied++;
        appliedEffort = effort;
        appliedDefault = explicitDefault;
    }
    int findModelIndex(String id) { return modelCombo.values.indexOf(id); }
    static String firstNonBlank(String first, String fallback) {
        return first == null || first.isBlank() ? fallback : first;
    }
    static List<ModelInfo> includeHistoricalModel(List<ModelInfo> list, String id) {
        if (id == null || list.stream().anyMatch(model -> model.id().equals(id))) return list;
        var result = new ArrayList<>(list);
        result.add(new ModelInfo(id, false));
        return result;
    }
    static final class ProtocolAdapters {
        static String modelLabel(ModelInfo model) { return model.id(); }
    }
    interface IPreferenceStore { String getString(String constant); }
    static final class CodexPlugin {
        static CodexPlugin requireDefault() { return new CodexPlugin(); }
        IPreferenceStore getPreferenceStore() { return key -> ""; }
    }
    static final class PreferenceConstants {
        static final String MODEL_SELECTION_MODE = "", LAST_USED_MODEL = "", DEFAULT_MODEL = "";
        static String preferredStartupModel(String mode, String last, String fallback) { return ""; }
    }
    public static void main(String[] args) {
        var view = new CodexView();
        var result = new ModelResult(List.of(new ModelInfo("new-catalog", false)));
        view.refreshModels();
        view.desiredReasoningEffort = "low";
        view.desiredModelId = "new-selection";
        view.service.next.complete(result);
        require("low".equals(view.appliedEffort), "late catalog restored older effort: " + view.appliedEffort);
        require("new-selection".equals(view.desiredModelId), "late catalog lost changed model choice");

        view.refreshModels();
        view.desiredReasoningEffort = null;
        view.service.next.complete(result);
        require(view.appliedDefault && view.appliedEffort == null, "explicit Default selection lost");

        view.refreshModels();
        view.service.generation++;
        view.service.next.complete(result);
        require(view.applied == 2, "response from previous connection changed the composer");
        System.out.println("MODEL REFRESH PRESERVES LATEST SELECTION PASSED");
    }

    static void require(boolean condition, String why) { if (!condition) throw new AssertionError(why); }
    // METHODS
}
"""
method = extract(view.read_text(encoding='utf-8'), '    private void refreshModels() {')
with tempfile.TemporaryDirectory(prefix='codex-model-refresh-') as tmp:
    java = Path(tmp) / 'CodexView.java'
    java.write_text(HARNESS.replace('// METHODS', method), encoding='utf-8')
    subprocess.run(['javac', '--release', '21', '-Xlint:all', '-Werror', '-d', tmp, str(java)], check=True)
    subprocess.run(['java', '-cp', tmp, 'CodexView'], check=True)
