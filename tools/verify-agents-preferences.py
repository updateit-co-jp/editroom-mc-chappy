#!/usr/bin/env python3
"""Exercise actual AGENTS.md preference methods with stateful Eclipse doubles.

The production resolver, defaults initializer, load/save/defaults methods and
asynchronous validation callbacks are compiled unchanged. Widgets and the
unrelated account/runtime UI are doubled. This does not replace Tycho or a
native Eclipse Workbench check.
"""
from pathlib import Path
import importlib.util
import os
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
UI = ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui"
CORE = ROOT / ".standalone-build/classes"

STUBS = {
    "org/eclipse/core/runtime/preferences/AbstractPreferenceInitializer.java": """
package org.eclipse.core.runtime.preferences;
public abstract class AbstractPreferenceInitializer {
    public abstract void initializeDefaultPreferences();
}
""",
    "org/eclipse/core/runtime/preferences/IEclipsePreferences.java": """
package org.eclipse.core.runtime.preferences;
public final class IEclipsePreferences {
    public final java.util.Map<String,Object> values = new java.util.HashMap<>();
    public void put(String key,String value) { values.put(key,value); }
    public void putInt(String key,int value) { values.put(key,value); }
    public void putBoolean(String key,boolean value) { values.put(key,value); }
}
""",
    "org/eclipse/core/runtime/preferences/DefaultScope.java": """
package org.eclipse.core.runtime.preferences;
public final class DefaultScope {
    public static final DefaultScope INSTANCE = new DefaultScope();
    private final IEclipsePreferences node = new IEclipsePreferences();
    public IEclipsePreferences getNode(String id) { return node; }
}
""",
    "jp/updateit/editroom/mcchappy/ui/IPreferenceStore.java": """
package jp.updateit.editroom.mcchappy.ui;
final class IPreferenceStore {
    final java.util.Map<String,Object> values = new java.util.HashMap<>();
    int writes;
    private Object defaults(String key) {
        return org.eclipse.core.runtime.preferences.DefaultScope.INSTANCE.getNode("test").values.get(key);
    }
    private Object get(String key) { return values.getOrDefault(key,defaults(key)); }
    String getString(String key) { Object v=get(key);return v==null?"":v.toString(); }
    int getInt(String key) { Object v=get(key);return v instanceof Number n?n.intValue():0; }
    boolean getBoolean(String key) { return Boolean.TRUE.equals(get(key)); }
    String getDefaultString(String key) { Object v=defaults(key);return v==null?"":v.toString(); }
    int getDefaultInt(String key) { Object v=defaults(key);return v instanceof Number n?n.intValue():0; }
    boolean getDefaultBoolean(String key) { return Boolean.TRUE.equals(defaults(key)); }
    void setValue(String key,String value) { writes++;values.put(key,value); }
    void setValue(String key,int value) { writes++;values.put(key,value); }
    void setValue(String key,boolean value) { writes++;values.put(key,value); }
}
""",
    "jp/updateit/editroom/mcchappy/ui/CodexPlugin.java": """
package jp.updateit.editroom.mcchappy.ui;
final class CodexPlugin {
    static final String PLUGIN_ID="test";
    private static CodexPlugin instance=new CodexPlugin();
    final IPreferenceStore store=new IPreferenceStore();
    final CodexUiService service=new CodexUiService();
    static CodexPlugin getDefault() { return instance; }
    static CodexPlugin requireDefault() { return instance; }
    static void reset() { instance=new CodexPlugin(); }
    IPreferenceStore getPreferenceStore() { return store; }
    CodexUiService service() { return service; }
}
""",
    "jp/updateit/editroom/mcchappy/ui/CodexUiService.java": """
package jp.updateit.editroom.mcchappy.ui;
final class CodexUiService {
    int disconnects,runtimeChanges;
    void disconnect() { disconnects++; }
    void managedRuntimeConfigurationChanged() { runtimeChanges++; }
}
""",
    "jp/updateit/editroom/mcchappy/ui/PreferencePageStub.java": """
package jp.updateit.editroom.mcchappy.ui;
class PreferencePageStub {
    boolean valid=true;
    String errorMessage;
    IPreferenceStore getPreferenceStore() { return CodexPlugin.requireDefault().store; }
    boolean isValid() { return valid; }
    void setValid(boolean value) { valid=value; }
    void setErrorMessage(String value) { errorMessage=value; }
    AgentsPreferencesHarness.Shell getShell() { return new AgentsPreferencesHarness.Shell(); }
    public boolean performOk() { return true; }
    protected void performDefaults() { }
    public void dispose() { }
}
""",
}

HARNESS = r"""package jp.updateit.editroom.mcchappy.ui;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import jp.updateit.editroom.mcchappy.core.AgentsMdSupport;
import jp.updateit.editroom.mcchappy.core.CodexReleaseInstaller;
import jp.updateit.editroom.mcchappy.core.CodexWorkingDirectory;

public final class AgentsPreferencesHarness extends PreferencePageStub {
    private Button workspaceAgentsMode,codexHomeAgentsMode,customAgentsMode,browseAgentsFile;
    private Text workspaceAgentsPath,codexHomeAgentsPath,customAgentsPath;
    private Label agentsFileStatus;
    private Path agentsWorkspaceRoot;
    private Path agentsProcessWorkingDirectory;
    private boolean agentsPathsReady;
    private long agentsValidationGeneration;
    private String agentsStatusKey="preference.agents.checking";
    private Object[] agentsStatusArguments=new Object[0];
    private boolean agentsStatusError;
    private SwtUiScheduler uiScheduler=new SwtUiScheduler();
    private volatile boolean pageDisposed;
    private Composite rootControl=new Composite(null,SWT.NONE);
    private final Button existingMode=new Button(),managedMode=new Button(),
            allowOutsideWorkspaceReads=new Button(),fastModeEnabled=new Button(),
            contextModeEnabled=new Button(),eclipseToolsEnabled=new Button(),saveActivity=new Button(),
            dependenciesTool=new Button(),formatTool=new Button(),organizeImportsTool=new Button(),
            problemsTool=new Button(),cleanProjectBuildTool=new Button(),
            confirmInScopeFileChanges=new Button(), computerUseEnabled=new Button(),
            browserAutomationEnabled=new Button(), multipleArchiveChildThreads=new Button(),
            svnAllowCommit=new Button();
    private final Text executable=new Text(),managedVersion=new Text(),defaultModel=new Text(),
            contextModeCommand=new Text(),contextModeVersion=new Text(),
            changeHistoryExclusions=new Text(), textFileExtensions=new Text();
    private final Spinner timeout=new Spinner(),historyTimeout=new Spinner(),maxParallelTurns=new Spinner(),
            snapshotLimitMiB=new Spinner();
    private final Combo uiLanguage=new Combo(), explorerTarget=new Combo(), changedFilePath=new Combo(),
            snapshotStorage=new Combo(), svnBackend=new Combo();
    private boolean svnValidationError;
    private long svnCheckGeneration;
    private Thread svnCheckTask;
    private jp.updateit.editroom.mcchappy.core.svn.SvnAvailability svnAvailability;
    private int fontSize, chatSize;
    private String chatFontData,effort="";
    private final WebTranscriptPreference webPreference=new WebTranscriptPreference();
    static final class WebTranscriptPreference {
        boolean touched, busy;
        boolean pending() { return busy; }
        boolean save() { return touched; }
        void defaults() { }
        void close() { }
        static final class ConnectionChanges implements AutoCloseable {
            final Map<String,Object> before;
            final IPreferenceStore store;
            ConnectionChanges(IPreferenceStore store) { this.store=store; before=new HashMap<>(store.values); }
            boolean changed() {
                var keys=new HashSet<>(before.keySet());
                keys.addAll(store.values.keySet());
                return keys.stream().anyMatch(key -> !isDisplayPreference(key)
                    && !Objects.equals(before.get(key),store.values.get(key)));
            }
            // __DISPLAY_PREFERENCE_KEYS__
            public void close() { }
        }
    }

    private AgentsPreferencesHarness(Path workspace) {
        ResourcesPlugin.workspace=workspace;
        createAgentsGroup(rootControl);
        loadValues();
    }

    // __ACTUAL_PREFERENCE_METHODS__

    private void refreshBehaviorPreferenceItems(UiLanguage language,String model,String effortMode,String plan) { }
    private void selectEffort(String value) { effort=value; }
    private void loadMultipleAgentSettings(int max, String workerModel, String workerEffort, String workerFast, String advisorModel, String advisorEffort, String advisorFast) { }
    private void storeMultipleAgentSettings(IPreferenceStore store) { }
    private String selectedEffortPreference() { return effort; }
    private String selectedModelSelectionMode() { return getPreferenceStore().getString(PreferenceConstants.MODEL_SELECTION_MODE); }
    private String selectedEffortSelectionMode() { return getPreferenceStore().getString(PreferenceConstants.EFFORT_SELECTION_MODE); }
    private String selectedPlanCompletionBehavior() { return getPreferenceStore().getString(PreferenceConstants.PLAN_COMPLETION_BEHAVIOR); }
    private void previewLanguage(UiLanguage language) { uiLanguage.select(language.selectionIndex()); }
    private void updateModelPreferenceEnablement() { }
    private void updateEffortPreferenceEnablement() { }
    private void updateContextModeEnablement() { }
    private void updateEclipseToolEnablement() { }
    private void updateFontLabel() { }
    private void selectChatFontSize(int value) { chatSize=value; }
    private int selectedChatFontSize() { return chatSize; }
    private void selectUiFontSize(int value) { fontSize=value; }
    private int selectedUiFontSize() { return fontSize; }
    private void refreshSvnAvailability() { }
    private void updateManagedStatus() { }
    private void updateModeEnablement() { }

    static final class SWT {
        static final int NONE=0,RADIO=1,BORDER=2,READ_ONLY=4,PUSH=8,WRAP=16,
                FILL=32,TOP=64,CENTER=128,Selection=256,OPEN=512;
    }
    static class Control {
        boolean enabled=true,disposed;
        String text="",tooltip="";
        final Composite parent;
        final Map<Integer,List<Consumer<Object>>> listeners=new HashMap<>();
        Control(Composite p) { parent=p; }
        void setLayoutData(Object data) { }
        void setEnabled(boolean value) { enabled=value; }
        boolean isDisposed() { return disposed; }
        void setText(String value) { text=value; }
        String getText() { return text; }
        void setToolTipText(String value) { tooltip=value; }
        Composite getParent() { return parent; }
        void addListener(int type,Consumer<Object> listener) { listeners.computeIfAbsent(type,k->new ArrayList<>()).add(listener); }
        void fire(int type) { for(Consumer<Object> listener:listeners.getOrDefault(type,List.of())) listener.accept(null); }
    }
    static class Composite extends Control {
        Composite(Composite parent,int style) { super(parent); }
        void setLayout(Object layout) { }
        void layout(boolean changed,boolean all) { }
    }
    static final class Group extends Composite { Group(Composite p,int style) { super(p,style); } }
    static final class Shell extends Composite { Shell() { super(null,0); } }
    static final class Button extends Control {
        boolean selected;
        Button() { this(null,0); }
        Button(Composite parent,int style) { super(parent); }
        boolean getSelection() { return selected; }
        void setSelection(boolean value) { selected=value; }
        void click() { selected=true;fire(SWT.Selection); }
    }
    static class Text extends Control {
        final List<Consumer<Object>> modifiers=new ArrayList<>();
        Text() { this(null,0); }
        Text(Composite parent,int style) { super(parent); }
        void addModifyListener(Consumer<Object> listener) { modifiers.add(listener); }
        @Override void setText(String value) { super.setText(value);for(var listener:modifiers)listener.accept(null); }
    }
    static final class Label extends Control { Label(Composite p,int style) { super(p); } }
    static final class Spinner { int value;void setSelection(int v) { value=v; }int getSelection() { return value; } }
    static final class Combo extends Text {
        String[] items;
        int selection;
        void setItems(String... values) { items=values; selection=-1; }
        void select(int value) { selection=value; }
        int getSelectionIndex() { return selection; }
    }
    static final class GridLayout { GridLayout(int columns,boolean equal) { } }
    static final class GridData {
        int horizontalIndent,widthHint;
        GridData(int a,int b,boolean c,boolean d) { }
        GridData(int a,int b,boolean c,boolean d,int e,int f) { }
    }
    static final class FileDialog {
        static String next;
        static String[] filters;
        FileDialog(Shell shell,int style) { }
        void setText(String text) { }
        void setFilterExtensions(String[] extensions) { filters=extensions; }
        void setFilterNames(String[] names) { }
        void setFilterPath(String path) { }
        void setFileName(String file) { }
        String open() { return next; }
    }
    static final class ResourcesPlugin {
        static Path workspace;
        static ResourcesPlugin getWorkspace() { return new ResourcesPlugin(); }
        ResourcesPlugin getRoot() { return this; }
        java.net.URI getLocationURI() { return workspace.toUri(); }
    }
    static final class UiMessages {
        static UiLanguage language(IPreferenceStore store) { return UiLanguage.fromPreference(store.getString(PreferenceConstants.UI_LANGUAGE)); }
        static String text(UiLanguage language,String key,Object... args) {
            String value=ResourceBundle.getBundle("jp.updateit.editroom.mcchappy.ui.messages",language.locale()).getString(key);
            return args.length==0?value:new java.text.MessageFormat(value,language.locale()).format(args);
        }
        static String text(String key,Object... args) {
            return text(UiLanguage.ENGLISH,key,args);
        }
        static void bindText(Control control,String key) { control.setText(text(UiLanguage.ENGLISH,key)); }
        static void bindMessage(Text control,String key) { text(UiLanguage.ENGLISH,key); }
        static void bindToolTip(Control control,String key) { control.setToolTipText(text(UiLanguage.ENGLISH,key)); }
    }
    static final class SwtUiScheduler {
        final Queue<Runnable> timers=new ConcurrentLinkedQueue<>(),callbacks=new ConcurrentLinkedQueue<>();
        void timer(int delay,Runnable callback,Runnable unavailable) { timers.add(callback); }
        void async(Runnable callback,Runnable unavailable) { callbacks.add(callback); }
        void runTimers() { for(Runnable r;(r=timers.poll())!=null;)r.run(); }
        void runCallbacks() { for(Runnable r;(r=callbacks.poll())!=null;)r.run(); }
    }

    private static void check(boolean condition,String message) { if(!condition)throw new AssertionError(message); }
    private static void selected(AgentsPreferencesHarness page,String source) {
        int count=(page.workspaceAgentsMode.selected?1:0)+(page.codexHomeAgentsMode.selected?1:0)+(page.customAgentsMode.selected?1:0);
        check(count==1,"exactly one AGENTS source must be selected");
        check(source.equals(page.selectedAgentsSource()),"selected source: "+source);
        boolean custom=PreferenceConstants.AGENTS_MD_SOURCE_CUSTOM.equals(source);
        check(page.customAgentsPath.enabled==custom && page.browseAgentsFile.enabled==custom,"custom controls follow selection");
    }
    private static void awaitCallback(SwtUiScheduler scheduler) throws Exception {
        long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(scheduler.callbacks.isEmpty() && System.nanoTime()<limit)Thread.sleep(2);
        check(!scheduler.callbacks.isEmpty(),"background file validation did not finish");
    }
    private static void validate(AgentsPreferencesHarness page,String key,boolean valid) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        do {
            page.uiScheduler.runTimers();
            page.uiScheduler.runCallbacks();
            if(!"preference.agents.checking".equals(page.agentsStatusKey)
                    && !"preference.agents.resolvingPaths".equals(page.agentsStatusKey))break;
            Thread.sleep(2);
        } while(System.nanoTime()<deadline);
        check(key.equals(page.agentsStatusKey),"expected "+key+", got "+page.agentsStatusKey);
        check(page.isValid()==valid,"unexpected Apply/OK validity for "+key);
        check((page.errorMessage!=null)==!valid,"visible validation error follows result");
    }

    public static void main(String[] args) throws Exception {
        Path workspace=Path.of(args[0]);Files.createDirectories(workspace);
        Path file=workspace.resolve("日本語 instruction.txt");Files.writeString(file,"Use focused tests.\n");
        Path missing=workspace.resolve("missing.md");
        new CodexPreferenceInitializer().initializeDefaultPreferences();
        CodexPlugin.reset();
        IPreferenceStore store=CodexPlugin.requireDefault().store;
        check("workspace".equals(store.getString(PreferenceConstants.AGENTS_MD_SOURCE)),"workspace startup default");
        check(store.getString(PreferenceConstants.AGENTS_MD_CUSTOM_PATH).isEmpty(),"custom path default empty");
        store.setValue(PreferenceConstants.DEFAULT_MODEL,"preserved-model");
        AgentsPreferencesHarness page=new AgentsPreferencesHarness(workspace);
        selected(page,"workspace");
        check(!page.isValid(),"initial path resolution must finish before saving");
        validate(page,"preference.agents.optionalMissing",true);
        check(page.workspaceAgentsPath.getText().equals(workspace.resolve("AGENTS.md").toString()),"workspace path preview");
        Path expectedHome=Path.of(System.getenv("CODEX_HOME"));
        if(!expectedHome.isAbsolute())expectedHome=Path.of(System.getProperty("user.home")).resolve(expectedHome);
        check(page.codexHomeAgentsPath.getText().equals(expectedHome.resolve("AGENTS.md").toString()),"Codex home path preview matches actual process cwd");
        page.codexHomeAgentsMode.click();selected(page,"codexHome");
        validate(page,"preference.agents.optionalMissing",true);
        page.customAgentsMode.click();selected(page,"custom");
        check(!page.isValid(),"blank custom must not be persisted");
        page.workspaceAgentsMode.click();selected(page,"workspace");
        validate(page,"preference.agents.optionalMissing",true);
        System.out.println("PASS defaults, visible workspace/CODEX_HOME paths, exclusive choices and control enablement");

        page.customAgentsMode.click();FileDialog.next=file.toString();page.browseAgentsFile.click();
        check(page.customAgentsPath.getText().equals(file.toString()),"Browse must use selected arbitrary file");
        check(Arrays.asList(FileDialog.filters).contains("*"),"Browse permits non-Markdown filenames");
        validate(page,"preference.agents.ready",true);
        page.customAgentsPath.setText(file.getFileName().toString());
        validate(page,"preference.agents.ready",true);
        check(page.agentsStatusArguments[0].equals(file.toString()),"relative file preview resolved against workspace");
        check(page.performOk(),"valid custom save");
        check("custom".equals(store.getString(PreferenceConstants.AGENTS_MD_SOURCE)),"saved custom source");
        check(file.getFileName().toString().equals(store.getString(PreferenceConstants.AGENTS_MD_CUSTOM_PATH)),"saved custom path");
        check("preserved-model".equals(store.getString(PreferenceConstants.DEFAULT_MODEL)),"unrelated preference retained");
        page.dispose();page=new AgentsPreferencesHarness(workspace);
        selected(page,"custom");validate(page,"preference.agents.ready",true);
        check(page.customAgentsPath.getText().equals(file.getFileName().toString()),"reopened Pref restores custom path");
        page.performDefaults();selected(page,"workspace");
        check(page.customAgentsPath.getText().isEmpty(),"Restore defaults clears custom input");
        check("custom".equals(store.getString(PreferenceConstants.AGENTS_MD_SOURCE)),"Restore defaults must wait for Apply");
        validate(page,"preference.agents.optionalMissing",true);
        check(page.performOk(),"save restored defaults");
        check("workspace".equals(store.getString(PreferenceConstants.AGENTS_MD_SOURCE)),"restored source saved");
        int beforeDisplay=CodexPlugin.requireDefault().service.disconnects;
        String pathKey=PreferenceConstants.CHANGED_FILE_PATH;
        check(page.changedFilePath.getSelectionIndex()==0 && "DUPLICATES".equals(store.getDefaultString(pathKey)),
                "the default expands only duplicate names");
        for (int mode=1;mode<=2;mode++) {
            page.changedFilePath.select(mode);
            check(page.performOk() && CodexPlugin.requireDefault().service.disconnects==beforeDisplay,
                    "path display changes must not disconnect");
            check((mode==1?"PROJECT_RELATIVE":"ABSOLUTE").equals(store.getString(pathKey)), "stable path setting");
            page.dispose();page=new AgentsPreferencesHarness(workspace);
            validate(page,"preference.agents.optionalMissing",true);
            check(page.changedFilePath.getSelectionIndex()==mode,"reopening preserves the selected path mode");
            page.refreshLanguageItems(UiLanguage.JAPANESE,UiLanguage.JAPANESE.selectionIndex());
            check(page.changedFilePath.getSelectionIndex()==mode && page.changedFilePath.items.length==3
                    && page.changedFilePath.items[mode].contains(mode==1?"相対パス":"絶対パス"),
                    "relabeling the combo in Japanese preserves the selection");
            page.refreshLanguageItems(UiLanguage.ENGLISH,UiLanguage.ENGLISH.selectionIndex());
            check(page.changedFilePath.getSelectionIndex()==mode && page.changedFilePath.items.length==3
                    && page.changedFilePath.items[mode].contains(mode==1?"relative":"absolute"),
                    "relabeling the combo in English preserves the selection");
        }
        page.performDefaults();
        check(page.changedFilePath.getSelectionIndex()==0 && "ABSOLUTE".equals(store.getString(pathKey)),
                "restoring path defaults must wait for Apply");
        validate(page,"preference.agents.optionalMissing",true);
        check(page.performOk() && "DUPLICATES".equals(store.getString(pathKey)), "apply restored path mode");
        store.setValue(pathKey,"unknown");
        page.dispose();page=new AgentsPreferencesHarness(workspace);
        validate(page,"preference.agents.optionalMissing",true);
        check(page.changedFilePath.getSelectionIndex()==0 && page.performOk()
                && "DUPLICATES".equals(store.getString(pathKey)), "unknown path preferences are not opt-ins");
        check(page.explorerTarget.getSelectionIndex()==0 &&
                PreferenceConstants.EXPLORER_PROJECT.equals(store.getDefaultString(PreferenceConstants.EXPLORER_TARGET)),
                "Project Explorer is the registered default");
        page.explorerTarget.select(1);
        check(page.performOk() && CodexPlugin.requireDefault().service.disconnects==beforeDisplay,
                "changing only the Explorer must not disconnect");
        page.dispose();page=new AgentsPreferencesHarness(workspace);
        check(page.explorerTarget.getSelectionIndex()==1, "reopened preferences retain Package Explorer");
        page.performDefaults();
        check(page.explorerTarget.getSelectionIndex()==0 &&
                PreferenceConstants.EXPLORER_PACKAGE.equals(store.getString(PreferenceConstants.EXPLORER_TARGET)),
                "restoring Project Explorer must wait for Apply");
        validate(page,"preference.agents.optionalMissing",true);
        check(page.performOk() && PreferenceConstants.EXPLORER_PROJECT.equals(
                store.getString(PreferenceConstants.EXPLORER_TARGET)), "apply restored Project Explorer");
        page.webPreference.touched=true;
        page.webPreference.busy=true;
        int writesBefore=store.writes;
        check(!page.performOk() && store.writes==writesBefore,"no partial save during browser validation");
        page.webPreference.busy=false;
        check(page.performOk() && CodexPlugin.requireDefault().service.disconnects==beforeDisplay,
            "display-only apply must not disconnect an active turn");
        page.timeout.setSelection(page.timeout.getSelection()+1);
        check(page.performOk() && CodexPlugin.requireDefault().service.disconnects==beforeDisplay+1,
            "a simultaneous RPC setting change still reconnects");
        page.webPreference.touched=false;
        page.chatFontData="a different display font";
        page.selectUiFontSize(16);
        page.uiLanguage.select(UiLanguage.JAPANESE.selectionIndex());
        check(page.performOk() && CodexPlugin.requireDefault().service.disconnects==beforeDisplay+1,
            "appearance-only apply must not disconnect without changing the WebView preference");
        check(page.performOk() && CodexPlugin.requireDefault().service.disconnects==beforeDisplay+1,
            "unchanged OK must not disconnect");
        int previousRuntimeChanges=CodexPlugin.requireDefault().service.runtimeChanges;
        page.managedVersion.setText("0.0.1");
        check(page.performOk() && CodexPlugin.requireDefault().service.runtimeChanges==previousRuntimeChanges+1
            && CodexPlugin.requireDefault().service.disconnects==beforeDisplay+1,
            "actual runtime changes still use the runtime-specific reconnect path");
        System.out.println("PASS pending WebView guard, appearance-only apply, no-op and simultaneous RPC/runtime changes");
        System.out.println("PASS arbitrary Browse, relative paths, Apply, reopen, defaults and unrelated-setting preservation");

        page.customAgentsMode.click();page.customAgentsPath.setText(missing.toString());
        validate(page,"preference.agents.customMissing",false);
        var saved=Map.copyOf(store.values);int writes=store.writes;
        var service=CodexPlugin.requireDefault().service;int disconnects=service.disconnects;
        check(!page.performOk(),"invalid custom Apply must fail");
        check(!page.persistRuntimeFields(),"invalid custom Connect save must fail");
        check(store.writes==writes && saved.equals(store.values),"failed custom validation must not write any settings");
        check(service.disconnects==disconnects,"failed custom validation must not reconnect");
        page.customAgentsPath.setText("bad\0path");check(!page.isValid(),"invalid native path blocks Apply immediately");
        page.customAgentsPath.setText(workspace.toString());validate(page,"preference.agents.notFile",false);
        Path empty=workspace.resolve("empty.md");Files.writeString(empty,"");
        page.customAgentsPath.setText(empty.toString());validate(page,"preference.agents.empty",true);
        Path oversized=workspace.resolve("large.md");Files.write(oversized,new byte[AgentsMdSupport.MAX_BYTES+1]);
        page.customAgentsPath.setText(oversized.toString());validate(page,"preference.agents.tooLarge",false);
        System.out.println("PASS missing/invalid/directory/empty/oversized files and failed-save side effects");

        page.customAgentsPath.setText(missing.toString());
        page.uiScheduler.runTimers();awaitCallback(page.uiScheduler);
        page.customAgentsPath.setText(file.toString());
        page.uiScheduler.runCallbacks();
        check("preference.agents.checking".equals(page.agentsStatusKey),"stale failure must not replace current pending status");
        check(!page.isValid(),"current custom remains invalid until its own check completes");
        validate(page,"preference.agents.ready",true);
        page.customAgentsPath.setText(file.toString());
        page.uiScheduler.runTimers();awaitCallback(page.uiScheduler);
        page.customAgentsPath.setText(missing.toString());
        page.uiScheduler.runCallbacks();
        check(!page.isValid(),"stale success must not allow saving a missing current file");
        validate(page,"preference.agents.customMissing",false);
        page.customAgentsPath.setText(file.toString());
        page.uiScheduler.runTimers();awaitCallback(page.uiScheduler);
        SwtUiScheduler previousScheduler=page.uiScheduler;String previousStatus=page.agentsFileStatus.getText();
        page.dispose();previousScheduler.runCallbacks();
        check(previousStatus.equals(page.agentsFileStatus.getText()),"disposed page must ignore pending completion");
        System.out.println("PASS out-of-order success/failure callbacks and disposed preference-page guards");

        page=new AgentsPreferencesHarness(workspace);validate(page,"preference.agents.optionalMissing",true);
        page.customAgentsMode.click();page.customAgentsPath.setText(file.toString());
        validate(page,"preference.agents.ready",true);disconnects=service.disconnects;
        check(page.persistRuntimeFields(),"valid Pref Connect save");
        check("custom".equals(store.getString(PreferenceConstants.AGENTS_MD_SOURCE)),"Connect saves selected source");
        check(file.toString().equals(store.getString(PreferenceConstants.AGENTS_MD_CUSTOM_PATH)),"Connect saves path");
        check(service.disconnects==disconnects+1,"changed AGENTS refreshes the shared control connection");
        check(page.persistRuntimeFields(),"unchanged Pref Connect save");
        check(service.disconnects==disconnects+1,"unchanged AGENTS must not force another reconnect");
        page.dispose();
        System.out.println("PASS Pref Connect persistence and reconnect only when AGENTS selection changes");
        System.out.println("AGENTS PREFERENCE BEHAVIOR TESTS PASSED (ACTUAL METHODS; ECLIPSE DOUBLES)");
    }
}
"""


def main() -> None:
    if not CORE.is_dir():
        command = ["powershell", "-NoProfile", "-File", str(ROOT / "tools/verify-core.ps1")] if os.name == "nt" else [str(ROOT / "tools/verify-core.sh")]
        subprocess.run(command, check=True)
    spec = importlib.util.spec_from_file_location("send_methods", ROOT / "tools/verify-new-thread-send.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    source = (UI / "CodexPreferencePage.java").read_text(encoding="utf-8")
    methods = "\n\n".join(module.extract(source, signature) for signature in (
        "    private void createAgentsGroup(", "    private Text agentsPathDisplay(",
        "    private void resolveAgentsPaths(",
        "    private void showAgentsPath(", "    private String selectedAgentsSource(",
        "    private void selectAgentsSource(", "    private void loadAgentsSelection(",
        "    private void updateAgentsSelection(", "    private static AgentsFileCheck inspectAgentsFile(",
        "    private void setAgentsStatus(", "    private void refreshAgentsStatus(",
        "    private void browseAgentsFile(", "    private record AgentsFileCheck(",
        "    private void loadValues(", "    private boolean persistRuntimeFields(",
        "    public boolean performOk(", "    private boolean saveConfiguration(", "    protected void performDefaults(",
        "    private void preferenceUi(", "    public void dispose(",
        "    private static String safeMessage(", "    private static String normalizedManagedVersion(",
        "    private UiLanguage selectedUiLanguage(", "    private void refreshLanguageItems(",
    ))
    with tempfile.TemporaryDirectory(prefix="codex-agents-prefs-") as temporary:
        build = Path(temporary)
        stubs = build / "stubs"
        classes = build / "classes"
        classes.mkdir()
        sources = []
        for name, contents in STUBS.items():
            path = stubs / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(contents, encoding="utf-8")
            sources.append(str(path))
        harness = build / "AgentsPreferencesHarness.java"
        web_source = (UI / "WebTranscriptPreference.java").read_text(encoding="utf-8")
        display_keys = module.extract(web_source, "        private static boolean isDisplayPreference(")
        harness.write_text(HARNESS.replace("    // __ACTUAL_PREFERENCE_METHODS__", methods)
                           .replace("            // __DISPLAY_PREFERENCE_KEYS__", display_keys), encoding="utf-8")
        sources.extend([str(harness), str(UI / "PreferenceConstants.java"), str(UI / "CodexPreferenceInitializer.java"), str(UI / "UiLanguage.java"),
                        str(UI / "WorkspaceChangeCapture.java"),
                        str(ROOT / "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/AgentsMdSupport.java"),
                        str(ROOT / "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexWorkingDirectory.java")])
        subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8", "-Xlint:all", "-Werror", "-cp", str(CORE), "-d", str(classes), *sources], check=True)
        resource_dir = classes / "jp/updateit/editroom/mcchappy/ui"
        for filename in ("messages.properties", "messages_ja.properties"):
            shutil.copyfile(UI / filename, resource_dir / filename)
        environment = os.environ.copy()
        environment["CODEX_HOME"] = "relative-codex-home"
        (build / "user-home").mkdir()
        subprocess.run(["java", "-Duser.home=" + str(build / "user-home"), "-cp", str(classes) + os.pathsep + str(CORE),
                        "jp.updateit.editroom.mcchappy.ui.AgentsPreferencesHarness", str(build / "workspace")], env=environment, check=True)


if __name__ == "__main__":
    main()
