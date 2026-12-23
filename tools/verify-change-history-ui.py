#!/usr/bin/env python3
"""Semantic compile of added UI classes/View callbacks with Eclipse API test doubles.
This is not an Eclipse Workbench/Tycho integration test.
"""
from pathlib import Path
import importlib.util
import json
import os
import re
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]
UI = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui'
BUILD = ROOT / '.change-history-ui-build'
CORE = ROOT / '.standalone-build/classes'
if not CORE.exists():
    command = ['powershell', '-NoProfile', '-File', str(ROOT/'tools/verify-core.ps1')] if os.name == 'nt' else [str(ROOT/'tools/verify-core.sh')]
    subprocess.run(command, check=True)
shutil.rmtree(BUILD, ignore_errors=True)
STUBS = BUILD/'stubs'; CLASSES = BUILD/'classes'; CLASSES.mkdir(parents=True)
# Reuse the checked-in heredoc test doubles without depending on a Unix shell.
base = (ROOT/'tools/verify-file-review.sh').read_text()
stubs = dict(re.findall(r"cat > \"\$STUBS/([^\"]+)\" <<'JAVA'\n(.*?)\nJAVA", base, re.S))
if not stubs: raise RuntimeError('File review test doubles were not found')
stubs.update(json.loads((ROOT/'standalone/renderer-stubs.json').read_text()))
swt = stubs['org/eclipse/swt/SWT.java']
constants = ['NONE','VIRTUAL','FULL_SELECTION','SINGLE','H_SCROLL','SetData','DefaultSelection','SHELL_TRIM','RESIZE','FILL','CENTER','MULTI','READ_ONLY','WRAP','V_SCROLL','BORDER']
for i, name in enumerate(constants, 1000):
    if not re.search(r'\b'+name+r'\s*=', swt): swt = swt[:-1] + f' public static final int {name}={i};' + '}'
stubs['org/eclipse/swt/SWT.java'] = swt
stubs['org/eclipse/swt/widgets/Event.java'] = stubs['org/eclipse/swt/widgets/Event.java'].replace('public int button', 'public Object item; public int button')
stubs['org/eclipse/swt/widgets/Control.java'] = stubs['org/eclipse/swt/widgets/Control.java'].replace('public boolean isDisposed()', 'public void setLayoutData(Object data){} public void addListener(int type,Listener listener){} public void setFont(org.eclipse.swt.graphics.Font font){} public boolean isDisposed()')
extra = {
'org/eclipse/swt/widgets/Display.java': '''package org.eclipse.swt.widgets;
import java.util.*; import org.eclipse.swt.graphics.Color; import org.eclipse.swt.graphics.Cursor;
public class Display {
 private static final List<Runnable> timers=new ArrayList<>();
 public static Display getCurrent(){return null;} public boolean isDisposed(){return false;}
 public void addFilter(int type,Listener listener){} public void removeFilter(int type,Listener listener){}
 public void filterEvent(Event event){}
 public Color getSystemColor(int id){return new Color();} public Cursor getSystemCursor(int id){return new Cursor();}
 public void asyncExec(Runnable runnable){if(runnable!=null)runnable.run();}
 public void timerExec(int delayMillis,Runnable runnable){synchronized(timers){if(runnable!=null)timers.add(runnable);}}
 public static void runTimers(){List<Runnable> pending;synchronized(timers){pending=List.copyOf(timers);timers.clear();}for(Runnable task:pending)task.run();}
 public static int pendingTimers(){synchronized(timers){return timers.size();}}
}''',
'org/eclipse/swt/widgets/Control.java': '''package org.eclipse.swt.widgets;
import java.util.*; import org.eclipse.swt.graphics.*;
public class Control {
 protected Composite parent; private Object layoutData; private volatile boolean disposed;
 private final Map<Integer,List<Listener>> listeners=new HashMap<>();
 public Control(){} protected Control(Composite parent){this.parent=parent;}
 public boolean isDisposed(){return disposed;} public void dispose(){disposed=true;}
 public Display getDisplay(){return parent==null?new Display():parent.getDisplay();}
 public Composite getParent(){return parent;} public void setLayoutData(Object value){layoutData=value;}
 public Object getLayoutData(){return layoutData;} public void setFont(Font value){}
 public void addListener(int type,Listener listener){listeners.computeIfAbsent(type,k->new ArrayList<>()).add(listener);}
 public void notifyListeners(int type,Event event){for(Listener listener:List.copyOf(listeners.getOrDefault(type,List.of())))listener.handleEvent(event);}
 public Color getBackground(){return new Color();} public void setBackground(Color value){}
 public void setForeground(Color value){} public void setCursor(Cursor value){}
 public void setToolTipText(String value){} public Rectangle getClientArea(){return new Rectangle(0,0,800,600);}
}''',
'org/eclipse/swt/widgets/Composite.java': '''package org.eclipse.swt.widgets;
public class Composite extends Control { public Composite(){} public Composite(Composite parent,int style){super(parent);}
 public Control[] getChildren(){return new Control[0];} public void layout(boolean changed,boolean all){} public void setLayout(Object value){} }''',
'org/eclipse/swt/widgets/Shell.java': 'package org.eclipse.swt.widgets; public class Shell extends Composite {}',
'org/eclipse/swt/widgets/Button.java': 'package org.eclipse.swt.widgets; public class Button extends Control { public void setEnabled(boolean value){} }',
'org/eclipse/swt/widgets/Label.java': 'package org.eclipse.swt.widgets; public class Label extends Control { private volatile String text=""; public Label(Composite parent,int style){super(parent);} public boolean getEnabled(){return true;} public void setText(String value){text=value;} public String getText(){return text;} }',
'org/eclipse/swt/widgets/Text.java': '''package org.eclipse.swt.widgets; public class Text extends Control { private String text=""; public Text(Composite parent,int style){} public void setText(String value){text=value;} public int getCharCount(){return text.length();} }''',
'org/eclipse/swt/widgets/Table.java': '''package org.eclipse.swt.widgets; import java.util.*; import org.eclipse.swt.SWT; import org.eclipse.swt.graphics.*;
public class Table extends Control {
 private final List<TableItem> items=new ArrayList<>(); final List<TableColumn> columns=new ArrayList<>();
 private int selected=-1,top; private boolean header;
 public Table(Composite parent,int style){super(parent);} public void setHeaderVisible(boolean b){header=b;} public boolean getHeaderVisible(){return header;}
 public void setLinesVisible(boolean b){} public void setHeaderBackground(Color c){} public void setHeaderForeground(Color c){}
 synchronized void add(TableItem item){items.add(item);} public synchronized int getItemCount(){return items.size();}
 public synchronized void setItemCount(int count){while(items.size()>count)items.remove(items.size()-1);while(items.size()<count){TableItem item=new TableItem();item.table=this;items.add(item);}if(selected>=count)selected=-1;}
 public synchronized void clearAll(){for(TableItem item:items){item.cached=false;item.text=new String[0];item.data=null;}}
 public synchronized int indexOf(TableItem item){return items.indexOf(item);} public synchronized int getSelectionIndex(){return selected;}
 public synchronized void setSelection(int index){selected=index>=0&&index<items.size()?index:-1;}
 public synchronized void deselectAll(){selected=-1;}
 public synchronized int getTopIndex(){return top;} public synchronized void setTopIndex(int index){top=index;}
 public synchronized TableItem getItem(int index){TableItem item=items.get(index);populate(item);return item;}
 public synchronized TableItem[] getItems(){for(TableItem item:items)populate(item);return items.toArray(TableItem[]::new);}
 private void populate(TableItem item){if(!item.cached){item.cached=true;Event event=new Event();event.item=item;notifyListeners(SWT.SetData,event);}}
 public synchronized void removeAll(){items.clear();selected=-1;} public void setRedraw(boolean value){}
 public int getItemHeight(){return 20;} public int getHeaderHeight(){return header?24:0;} public Rectangle computeTrim(int x,int y,int w,int h){return new Rectangle(x,y,w+2,h+2);}
 public int getColumnCount(){return columns.size();} public TableColumn getColumn(int index){return columns.get(index);}
}
''',
'org/eclipse/swt/widgets/TableColumn.java': 'package org.eclipse.swt.widgets; public final class TableColumn { private String text; public TableColumn(Table table,int style){table.columns.add(this);} public void setText(String value){text=value;} public String getText(){return text;} public void setWidth(int width){} }',
'org/eclipse/swt/widgets/TableItem.java': '''package org.eclipse.swt.widgets; public final class TableItem {
 Table table; boolean cached; String[] text=new String[0]; Object data;
 public TableItem(){} public TableItem(Table table,int style){this.table=table;cached=true;table.add(this);}
 public void setText(String[] value){text=value.clone();} public String getText(int index){return index<text.length?text[index]:"";}
 public Object getData(){return data;} public void setData(Object value){data=value;}
}''',
'org/eclipse/swt/layout/GridData.java': 'package org.eclipse.swt.layout; public class GridData { public int widthHint,heightHint; public GridData(int a,int b,boolean c,boolean d){} }',
'org/eclipse/jface/dialogs/TitleAreaDialog.java': '''package org.eclipse.jface.dialogs; import org.eclipse.swt.widgets.*; public class TitleAreaDialog {
 private final Shell shell; public volatile String message; private boolean created;
 public TitleAreaDialog(Shell parent){shell=parent;} protected void setShellStyle(int style){} protected void setBlockOnOpen(boolean block){}
 public void create(){if(!created){created=true;createDialogArea(shell);createButtonsForButtonBar(shell);}} public int open(){create();return 0;}
 protected Control createDialogArea(Composite parent){return parent;} protected void createButtonsForButtonBar(Composite parent){} protected void buttonPressed(int id){}
 protected Button createButton(Composite parent,int id,String text,boolean def){return new Button();} protected void setTitle(String title){}
 protected void setMessage(String text){message=text;} public Shell getShell(){return shell;} public boolean close(){return true;}
}''',
'org/eclipse/compare/CompareUI.java': '''package org.eclipse.compare; public final class CompareUI {
 public static volatile CompareEditorInput lastInput; public static volatile int opened;
 public static void openCompareEditor(CompareEditorInput input){lastInput=input;opened++;}
}''',
'org/eclipse/compare/CompareConfiguration.java': '''package org.eclipse.compare; public class CompareConfiguration {
 public String leftLabel,rightLabel; public boolean leftEditable,rightEditable;
 public void setLeftLabel(String value){leftLabel=value;} public void setRightLabel(String value){rightLabel=value;}
 public void setLeftEditable(boolean value){leftEditable=value;} public void setRightEditable(boolean value){rightEditable=value;}
}''',
'org/eclipse/compare/CompareEditorInput.java': '''package org.eclipse.compare; public abstract class CompareEditorInput {
 private final CompareConfiguration configuration; protected CompareEditorInput(CompareConfiguration config){configuration=config;}
 public CompareConfiguration getCompareConfiguration(){return configuration;} protected void setTitle(String title){}
 protected abstract Object prepareInput(org.eclipse.core.runtime.IProgressMonitor monitor) throws java.lang.reflect.InvocationTargetException,InterruptedException;
}''',
'org/eclipse/compare/structuremergeviewer/DiffNode.java': '''package org.eclipse.compare.structuremergeviewer; public class DiffNode {
 private final Object left,right; public DiffNode(int kind,Object ancestor,Object left,Object right){this.left=left;this.right=right;}
 public Object getLeft(){return left;} public Object getRight(){return right;}
}''',
'org/eclipse/jface/dialogs/IDialogConstants.java': 'package org.eclipse.jface.dialogs; public interface IDialogConstants { int CLOSE_ID=1; }',
'org/eclipse/jface/dialogs/MessageDialog.java': '''package org.eclipse.jface.dialogs; public final class MessageDialog { public static String last; public static boolean openQuestion(org.eclipse.swt.widgets.Shell shell,String t,String m){last=m;return true;} public static void openError(org.eclipse.swt.widgets.Shell s,String t,String m){last=m;} public static void openInformation(org.eclipse.swt.widgets.Shell s,String t,String m){last=m;} public static void openWarning(org.eclipse.swt.widgets.Shell s,String t,String m){last=m;} }''',
'org/eclipse/core/runtime/IPath.java': 'package org.eclipse.core.runtime; public interface IPath { java.io.File toFile(); default String toPortableString(){return toFile().toString().replace((char)92,(char)47);} }',
'org/eclipse/core/resources/IResource.java': '''package org.eclipse.core.resources; public interface IResource { int DEPTH_INFINITE=2,DEPTH_ZERO=0; default void refreshLocal(int d,org.eclipse.core.runtime.IProgressMonitor m){} org.eclipse.core.runtime.IPath getFullPath(); default boolean exists(){return true;} default IContainer getParent(){return null;} }''',
'org/eclipse/core/resources/IContainer.java': 'package org.eclipse.core.resources; public interface IContainer extends IResource { default String getDefaultCharset(boolean checkImplicit){return "UTF-8";} }',
'org/eclipse/core/resources/IFile.java': '''package org.eclipse.core.resources; public interface IFile extends IResource { default String getCharset(boolean implicit){return "UTF-8";} org.eclipse.core.runtime.IPath getLocation(); default org.eclipse.core.runtime.IPath getProjectRelativePath(){return getFullPath();} }''',
'org/eclipse/core/resources/IProject.java': 'package org.eclipse.core.resources; public interface IProject extends IContainer { org.eclipse.core.runtime.IPath getLocation(); }',
'org/eclipse/core/resources/IWorkspaceRoot.java': '''package org.eclipse.core.resources; public interface IWorkspaceRoot { IFile[] findFilesForLocationURI(java.net.URI uri); default IFile getFileForLocation(org.eclipse.core.runtime.IPath location){return null;} IProject[] getProjects(); default IContainer[] findContainersForLocationURI(java.net.URI uri){return new IContainer[0];} }''',
'org/eclipse/core/resources/ResourcesPlugin.java': 'package org.eclipse.core.resources; public final class ResourcesPlugin { public static IWorkspace workspace; public static IWorkspace getWorkspace(){return workspace;} }',
'org/eclipse/jface/viewers/IStructuredSelection.java': 'package org.eclipse.jface.viewers; public interface IStructuredSelection { Object getFirstElement(); }',
'org/eclipse/jface/viewers/StructuredSelection.java': 'package org.eclipse.jface.viewers; public record StructuredSelection(Object element) implements IStructuredSelection { public Object getFirstElement(){return element;} }',
'org/eclipse/ui/IViewPart.java': 'package org.eclipse.ui; public interface IViewPart { default <T>T getAdapter(Class<T> type){return null;} }',
'org/eclipse/ui/IPageLayout.java': 'package org.eclipse.ui; public interface IPageLayout { String ID_PROJECT_EXPLORER="org.eclipse.ui.navigator.ProjectExplorer"; }',
'org/eclipse/ui/PartInitException.java': 'package org.eclipse.ui; public class PartInitException extends Exception { private static final long serialVersionUID=1L; }',
'org/eclipse/ui/IWorkbenchPage.java': '''package org.eclipse.ui; public interface IWorkbenchPage { default IEditorPart[] getDirtyEditors(){return new IEditorPart[0];} default boolean saveEditor(IEditorPart e,boolean confirm){return true;} IViewPart showView(String id) throws PartInitException; }''',
'org/eclipse/ui/IWorkbench.java': '''package org.eclipse.ui; public interface IWorkbench { IWorkbenchWindow getActiveWorkbenchWindow(); org.eclipse.ui.views.IViewRegistry getViewRegistry(); }''',
'org/eclipse/ui/PlatformUI.java': 'package org.eclipse.ui; public final class PlatformUI { public static IWorkbench workbench; public static IWorkbench getWorkbench(){return workbench;} }',
'org/eclipse/ui/views/IViewRegistry.java': 'package org.eclipse.ui.views; public interface IViewRegistry { Object find(String id); }',
'org/eclipse/ui/part/IShowInTarget.java': 'package org.eclipse.ui.part; public interface IShowInTarget { boolean show(ShowInContext context); }',
'org/eclipse/ui/part/ISetSelectionTarget.java': 'package org.eclipse.ui.part; public interface ISetSelectionTarget { void selectReveal(org.eclipse.jface.viewers.IStructuredSelection selection); }',
'org/eclipse/ui/part/ShowInContext.java': 'package org.eclipse.ui.part; public record ShowInContext(Object input,org.eclipse.jface.viewers.IStructuredSelection selection){ public Object getInput(){return input;} public org.eclipse.jface.viewers.IStructuredSelection getSelection(){return selection;} }',
'org/eclipse/jface/preference/IPreferenceStore.java': '''package org.eclipse.jface.preference;
public interface IPreferenceStore {
 default int getInt(String key){return 0;}
 default String getString(String key){return "";}
}''',
'jp/updateit/editroom/mcchappy/ui/CodexPlugin.java': '''package jp.updateit.editroom.mcchappy.ui;
final class CodexPlugin {
 static final String PLUGIN_ID="test";
 static CodexPlugin requireDefault(){return new CodexPlugin();}
 static String explorerTarget="";
 org.eclipse.jface.preference.IPreferenceStore getPreferenceStore(){
     return new org.eclipse.jface.preference.IPreferenceStore(){
         public String getString(String key){return PreferenceConstants.EXPLORER_TARGET.equals(key)?explorerTarget:"";}
     };
 }
 static void logError(String m,Throwable e){}
}''',
'jp/updateit/editroom/mcchappy/ui/CodexUiService.java': '''package jp.updateit.editroom.mcchappy.ui; import java.util.*; import java.util.concurrent.*; import jp.updateit.editroom.mcchappy.core.ThreadDetailsPage;
class CodexUiService { volatile boolean connected=true; volatile int calls;
 volatile long generation; long connectionGeneration(){return generation;} String requestedThread; List<ThreadDetailsPage> pages=List.of();
 CompletableFuture<ThreadDetailsPage> pending; boolean isConnected(){return connected;}
 CompletableFuture<ThreadDetailsPage> readThreadDetailsPage(String thread,String cursor,boolean items){requestedThread=thread;int i=calls++;if(pending!=null)return pending;return CompletableFuture.completedFuture(pages.get(Math.min(i,pages.size()-1)));} }''',
# The unified history dialog (SashForm/CTabFolder) is compiled by the Tycho build;
# the View callback only needs its constructor here.
'jp/updateit/editroom/mcchappy/ui/ThreadHistoryDialog.java': '''package jp.updateit.editroom.mcchappy.ui; final class ThreadHistoryDialog { static String openedThread; static boolean openedChanges, openedThreadMode;
 ThreadHistoryDialog(org.eclipse.swt.widgets.Shell parent,CodexUiService service,FileChangeSupport changes,String thread,java.nio.file.Path cwd,String turn,boolean changesTab,boolean threadMode){openedThread=thread;openedChanges=changesTab;openedThreadMode=threadMode;}
 int open(){return 0;} }''',
'jp/updateit/editroom/mcchappy/ui/ChangedFilesList.java': 'package jp.updateit.editroom.mcchappy.ui; final class ChangedFilesList { record ProjectPath(String name,String relative) {} }',
'jp/updateit/editroom/mcchappy/ui/ChatTranscriptRenderer.java': '''package jp.updateit.editroom.mcchappy.ui; final class ChatTranscriptRenderer { int refreshCount; void refreshFileChangesForVisibleTurns(){refreshCount++;} record ChangedFileAction(String marker,String label,String tooltip,Runnable compare,Runnable reveal,java.nio.file.Path resolved,java.nio.file.Path cwd,ChangedFilesList.ProjectPath projectPath,boolean absolutePathKnown){ ChangedFileAction(String m,String l,String t,Runnable c,Runnable r){this(m,l,t,c,r,null,null,null,false);} } }''',
}
stubs.update(extra)
for name, text in stubs.items():
    path=STUBS/name; path.parent.mkdir(parents=True,exist_ok=True); path.write_text(text)
# Compile the real new View callback methods, not a handwritten approximation.
spec=importlib.util.spec_from_file_location('send_harness',ROOT/'tools/verify-new-thread-send.py')
module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
view=(UI/'CodexView.java').read_text()
methods='\n'.join(module.extract(view,sig) for sig in (
 '    private List<ChatTranscriptRenderer.ChangedFileAction> changedFileActions(',
 '    private void openChangedFilesHistory(', '    private void revealSelectedChangedFile(',
 '    private void refreshSavedThreadFileResults('))
(BUILD/'ChangedViewHarness.java').write_text('''package jp.updateit.editroom.mcchappy.ui;
import java.nio.file.*; import java.util.*; import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.*; import jp.updateit.editroom.mcchappy.core.FileChangeRecord; import jp.updateit.editroom.mcchappy.ui.FileChangeSupport.Review;
final class ChangedViewHarness {
 private String threadId; private Path currentCwd; private final FileChangeSupport fileChanges=new FileChangeSupport();
 private final CodexUiService service=new CodexUiService(); private Table changedFilesTable;
 private String visibleSavedThreadId; private long visibleSavedThreadEpoch, displayEpoch;
 private Map<String,Set<Path>> savedPathsWithoutBase=Map.of();
 private Object selectedRun; private Transcript transcript=new Transcript();
 private final ChatTranscriptRenderer chatRenderer=new ChatTranscriptRenderer();
 private static class Transcript { boolean disposed; boolean isDisposed(){return disposed;} }
 static void verifySavedBackfill() {
     ChangedViewHarness h=new ChangedViewHarness(); h.threadId="A"; h.displayEpoch=4; h.visibleSavedThreadEpoch=4;
     h.visibleSavedThreadId="A";
     var saved=new FileChangeRecord("legacy",List.of(
             new FileChangeRecord.File("src/Unknown.txt","update"),
             new FileChangeRecord.File(Path.of("/fixture/Source.txt").toAbsolutePath().toString(),"update")));
     var actions=h.changedFileActions("old",saved);
     if(!actions.getFirst().resolved().isAbsolute() || actions.getFirst().absolutePathKnown()
             || !actions.getLast().absolutePathKnown())
         throw new AssertionError("legacy relative files without a CWD must not advertise the IDE process directory");
     h.currentCwd=Path.of("/fixture").toAbsolutePath();
     if(!h.changedFileActions("old",saved).getFirst().absolutePathKnown())
         throw new AssertionError("known working directory resolves a relative file");
     var message=new jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Message(
             jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Role.FILES,"files",saved);
     var turns=List.of(new jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.TurnTranscript(
             "old",List.of(),List.of(),List.of(message)));
     h.fileChanges.setThreadCwd("A",h.currentCwd);
     var normalized=h.fileChanges.filesForTurn("A","old",saved);
     for (String cwd:Arrays.asList(null,"","relative")) {
         h.savedPathsWithoutBase=ChangedFileNavigation.pathsWithoutBase(cwd,turns);
         var missing=h.changedFileActions("old",normalized);
         if (missing.size()!=2 || missing.stream().anyMatch(a ->
                 a.absolutePathKnown()!=a.resolved().endsWith("Source.txt")))
             throw new AssertionError("workspace fallback must not turn an unknown relative path into an OS caption");
     }
     h.savedPathsWithoutBase=ChangedFileNavigation.pathsWithoutBase(h.currentCwd.toString(),turns);
     if(h.changedFileActions("old",normalized).stream().anyMatch(a->!a.absolutePathKnown()))
         throw new AssertionError("a snapshot with a known working directory supports all paths");
     h.refreshSavedThreadFileResults();
     if(h.chatRenderer.refreshCount!=1) throw new AssertionError("saved history must update only the changed file slots");
     h.selectedRun=new Object(); h.refreshSavedThreadFileResults();
     h.selectedRun=null; h.displayEpoch=5; h.refreshSavedThreadFileResults();
     h.displayEpoch=4; h.threadId="B"; h.refreshSavedThreadFileResults();
     h.threadId="A"; h.transcript.disposed=true; h.refreshSavedThreadFileResults();
     if(h.chatRenderer.refreshCount!=1) throw new AssertionError("backfill must not replace live, navigated or disposed transcript");
 }

 private Site getSite(){return new Site();} private void setStatus(String text){} private static class Site { Shell getShell(){return new Shell();} }
''' + methods + '\n}\n')
# Execute the actual synchronous reload entry point; leave its background
# stream to the core history integration tests.
dialog = (UI/'ThreadHistoryDialog.java').read_text(encoding='utf-8')
reload_start = module.extract(dialog, '    private void load(')
reload_start = reload_start.split('        CompletableFuture.runAsync(() -> {\n', 1)[0]
reload_methods = reload_start + '    }\n' + '\n'.join(
    module.extract(dialog, signature) for signature in
    ('    private synchronized ThreadHistoryArchive detachArchive(',
     '    private void clearSearch(', '    private void clearSearchResults('))
reload_template = (ROOT/'standalone/changes/HistoryReloadHarness.java.in').read_text(encoding='utf-8')
(BUILD/'HistoryReloadHarness.java').write_text(reload_template.replace(
    '    // __RELOAD_METHODS__', reload_methods), encoding='utf-8')
approval_support = (UI/'FileChangeSupport.java').read_text(encoding='utf-8')
approval_methods = '\n'.join(module.extract(approval_support, signal) for signal in (
    '    static void openCompare(', '    private record ApprovalComparison(',
    '    private static ApprovalComparison prepareApprovalCompare('))
approval_template = (ROOT/'standalone/changes/ApprovalCompareHarness.java.in').read_text(encoding='utf-8')
(BUILD/'ApprovalCompareHarness.java').write_text(approval_template.replace(
    '    // __APPROVAL_COMPARE_METHODS__', approval_methods), encoding='utf-8')
sources=[str(p) for p in STUBS.rglob('*.java')] + [str(BUILD/'ChangedViewHarness.java')]
sources.append(str(BUILD/'ApprovalCompareHarness.java'))
sources.append(str(BUILD/'HistoryReloadHarness.java'))
sources += [str(UI/(name+'.java')) for name in ('SwtUiScheduler','CodexCompareEditorInput','HistoricalFileReview','HistoricalReviewStore','HistoricalChangeReference','WorkspaceChangeCapture','FileChangeSupport','TurnChangeHistory','TurnReviewComposer','PreferenceConstants','ChangedFileNavigation','HistoricalReviewUi','ThreadChangesDialog','ThreadDetailsDialog')]
sources += [str(ROOT/'standalone/smoke/ChangeHistoryUiTestMain.java')]
subprocess.run(['javac','--release','21','-encoding','UTF-8','-Xlint:all','-Werror','-cp',str(CORE),'-d',str(CLASSES),*sources],check=True)
subprocess.run(['java','-cp',str(CLASSES)+os.pathsep+str(CORE),'jp.updateit.editroom.mcchappy.ui.ChangeHistoryUiTestMain'],check=True)
subprocess.run(['java','-cp',str(CLASSES)+os.pathsep+str(CORE),'jp.updateit.editroom.mcchappy.ui.HistoryReloadHarness'],check=True)
for arguments in ([], ['closed']):
    subprocess.run(['java','-cp',str(CLASSES)+os.pathsep+str(CORE),
                    'jp.updateit.editroom.mcchappy.ui.ApprovalCompareHarness',*arguments],check=True)
print('NEW HISTORY UI CLASSES AND ACTUAL VIEW CALLBACKS SEMANTIC COMPILE PASSED (ECLIPSE STUBS)')
