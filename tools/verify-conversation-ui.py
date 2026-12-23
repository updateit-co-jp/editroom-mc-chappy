#!/usr/bin/env python3
"""Compile/execute real detail/reply dialogs and the View reply routing with widget doubles.

This is not a native SWT Workbench test. The production method bodies are used;
SWT/JFace surfaces, user clicks and the read-only service are deterministic doubles.
"""
from pathlib import Path
import importlib.util
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
UI = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui'
CORE = ROOT / '.standalone-build/classes'
spec = importlib.util.spec_from_file_location('send_harness', ROOT / 'tools/verify-new-thread-send.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

STUBS = {
'org/eclipse/swt/SWT.java': '''package org.eclipse.swt;
public final class SWT { public static final int SHELL_TRIM=1,RESIZE=2,MULTI=4,READ_ONLY=8,WRAP=16,V_SCROLL=32,
BORDER=64,FILL=128,CENTER=256,NONE=0,H_SCROLL=512,DEFAULT=-1,TOP=1024,RADIO=2048,Selection=4096,SINGLE=8192,PASSWORD=16384,APPLICATION_MODAL=33554432; }''',
'org/eclipse/swt/SWTException.java': '''package org.eclipse.swt;
public class SWTException extends RuntimeException { private static final long serialVersionUID=1L; }''',
'org/eclipse/swt/graphics/Point.java': '''package org.eclipse.swt.graphics; public record Point(int x,int y) {}''',
'org/eclipse/swt/graphics/Font.java': '''package org.eclipse.swt.graphics; public class Font {}''',
'org/eclipse/swt/widgets/Display.java': '''package org.eclipse.swt.widgets;
public class Display { private static final Display INSTANCE=new Display();
private final java.util.concurrent.ConcurrentLinkedQueue<Runnable> tasks=new java.util.concurrent.ConcurrentLinkedQueue<>();
public static Display getCurrent(){return INSTANCE;} public boolean isDisposed(){return false;}
public void asyncExec(Runnable r){tasks.add(r);} public void timerExec(int delay,Runnable r){tasks.add(r);}
public static void drain(){Runnable r; while((r=INSTANCE.tasks.poll())!=null)r.run();} }''',
'org/eclipse/swt/widgets/Event.java': '''package org.eclipse.swt.widgets; public class Event {}''',
'org/eclipse/swt/widgets/Listener.java': '''package org.eclipse.swt.widgets; public interface Listener {void handleEvent(Event e);}''',
'org/eclipse/swt/widgets/Control.java': '''package org.eclipse.swt.widgets;
public class Control { public boolean disposed,enabled=true,focused; public Object layoutData,data;
public void setLayoutData(Object d){layoutData=d;} public Object getLayoutData(){return layoutData;}
public void setFont(org.eclipse.swt.graphics.Font f){} public void setEnabled(boolean e){enabled=e;}
public boolean setFocus(){focused=true;return true;} public boolean isDisposed(){return disposed;}
public Display getDisplay(){return Display.getCurrent();} public void setToolTipText(String s){}
public void setData(Object d){data=d;} public Object getData(){return data;} public void addListener(int t,Listener l){} }''',
'org/eclipse/swt/widgets/Composite.java': '''package org.eclipse.swt.widgets;
public class Composite extends Control {public Composite(Composite p,int s){} public void setLayout(Object o){}
public org.eclipse.swt.graphics.Point computeSize(int w,int h){return new org.eclipse.swt.graphics.Point(w,h);} }''',
'org/eclipse/swt/widgets/Shell.java': '''package org.eclipse.swt.widgets; public class Shell extends Composite { public Shell(){super(null,0);} }''',
'org/eclipse/swt/widgets/Label.java': '''package org.eclipse.swt.widgets; public class Label extends Control {
public String text=""; public Label(Composite p,int s){} public void setText(String s){text=s;} }''',
'org/eclipse/swt/widgets/Text.java': '''package org.eclipse.swt.widgets; public class Text extends Control {
private String text=""; public Text(Composite p,int s){} public void setText(String s){text=s;}
public String getText(){return text;} public int getCharCount(){return text.length();}
public void addModifyListener(org.eclipse.swt.events.ModifyListener l){} }''',
'org/eclipse/swt/widgets/Button.java': '''package org.eclipse.swt.widgets; public class Button extends Control {
private boolean selected; public Button(Composite p,int s){} public void setText(String s){}
public boolean getSelection(){return selected;} public void setSelection(boolean s){selected=s;} }''',
'org/eclipse/swt/widgets/Group.java': '''package org.eclipse.swt.widgets; public class Group extends Composite {
public Group(Composite p,int s){super(p,s);} public void setText(String s){} }''',
'org/eclipse/swt/events/ModifyListener.java': '''package org.eclipse.swt.events; public interface ModifyListener {void modifyText(Object e);}''',
'org/eclipse/swt/custom/ScrolledComposite.java': '''package org.eclipse.swt.custom;
public class ScrolledComposite extends org.eclipse.swt.widgets.Composite {
public ScrolledComposite(org.eclipse.swt.widgets.Composite p,int s){super(p,s);}
public void setExpandHorizontal(boolean v){} public void setExpandVertical(boolean v){}
public void setContent(org.eclipse.swt.widgets.Control c){} public void setMinSize(org.eclipse.swt.graphics.Point p){} }''',
'org/eclipse/swt/layout/GridData.java': '''package org.eclipse.swt.layout; public class GridData {
public int widthHint,heightHint,horizontalIndent; public GridData(int h,int v,boolean a,boolean b){} }''',
'org/eclipse/swt/layout/GridLayout.java': '''package org.eclipse.swt.layout; public class GridLayout {public GridLayout(int n,boolean e){} }''',
'org/eclipse/jface/resource/JFaceResources.java': '''package org.eclipse.jface.resource; public final class JFaceResources {
public static org.eclipse.swt.graphics.Font getTextFont(){return new org.eclipse.swt.graphics.Font();} }''',
'org/eclipse/jface/dialogs/IDialogConstants.java': '''package org.eclipse.jface.dialogs; public final class IDialogConstants {
public static final int CLOSE_ID=12,OK_ID=0,CANCEL_ID=1; }''',
'org/eclipse/jface/dialogs/TitleAreaDialog.java': '''package org.eclipse.jface.dialogs;
import org.eclipse.swt.widgets.*;
public class TitleAreaDialog { public static TitleAreaDialog last; public boolean blocks=true;
public volatile String message=""; private final Shell shell; private boolean created; private int style=33554432;
public TitleAreaDialog(Shell p){shell=p;last=this;} public void setShellStyle(int s){style=s;} public int getShellStyle(){return style;}
public void setBlockOnOpen(boolean b){blocks=b;} public Shell getShell(){return shell;}
public void create(){Composite c=new Composite(shell,0);createDialogArea(c);createButtonsForButtonBar(c);created=true;}
protected Control createDialogArea(Composite p){return p;} protected void createButtonsForButtonBar(Composite p){}
protected Button createButton(Composite p,int id,String s,boolean d){return new Button(p,0);}
protected void buttonPressed(int id){} protected void okPressed(){close();} protected void cancelPressed(){close();}
public int open(){if(!created)create();return 0;} public boolean close(){return true;}
public void setTitle(String s){} public void setMessage(String s){message=s;} public void setErrorMessage(String s){} }''',
'jp/updateit/editroom/mcchappy/ui/UiMessages.java': '''package jp.updateit.editroom.mcchappy.ui; final class UiMessages {
static String text(String s,Object... a){return s+java.util.Arrays.toString(a);} }''',
'jp/updateit/editroom/mcchappy/ui/CodexPlugin.java': '''package jp.updateit.editroom.mcchappy.ui; final class CodexPlugin {
static void logError(String s,Throwable t){throw new AssertionError(s,t);} }''',
'jp/updateit/editroom/mcchappy/ui/CodexUiService.java': '''package jp.updateit.editroom.mcchappy.ui;
import java.util.*; import java.util.concurrent.*; import jp.updateit.editroom.mcchappy.core.ThreadDetailsPage;
class CodexUiService { volatile int calls; volatile boolean allReadOnly=true;
final CompletableFuture<ThreadDetailsPage> waiting=new CompletableFuture<>();
CompletableFuture<ThreadDetailsPage> readThreadDetailsPage(String thread,String cursor,boolean items){
calls++; if(thread.equals("wait"))return waiting;
var turn=Map.<String,Object>of("id","a","items",List.of(Map.of("type","agentMessage","text","X".repeat(30000)+"TAIL")));
return CompletableFuture.completedFuture(new ThreadDetailsPage(List.of(turn),
 thread.equals("cycle")?"repeat":cursor==null?"next":null));} }''',
}

HARNESS = r'''package jp.updateit.editroom.mcchappy.ui;
import java.util.*; import java.util.concurrent.*;
import org.eclipse.swt.widgets.*; import org.eclipse.jface.dialogs.TitleAreaDialog;
public final class ConversationUiHarness {
  static class Run { String id="turn"; boolean needs,active=true;
    final List<String> journal=new ArrayList<>(), failures=new ArrayList<>();
    CodexTurnCoordinator.State state(){return CodexTurnCoordinator.State.RUNNING;}
    String turnId(){return id;} boolean needsUserInput(){return needs;} boolean busy(){return active;}
    void recordLocalSteer(String s){journal.add(s);} void recordLocalSteerRejection(String s){failures.add(s);} }
  static class CodexTurnCoordinator {enum State{RUNNING} static class Run extends ConversationUiHarness.Run {}}
  static class Turns {
    final List<String> calls=new ArrayList<>(); final List<CompletableFuture<Object>> acks=new ArrayList<>();
    CompletableFuture<Object> steer(CodexTurnCoordinator.Run run,String value){
      calls.add(value); var ack=new CompletableFuture<Object>();acks.add(ack);return ack;
    }
  }
  static class Chat {final List<String> shown=new ArrayList<>();void appendUser(String s){shown.add(s);} }
  CompletableFuture<Object> pendingUserInputRequest;
  Control requestUserInputPanel=new Control(); long displayEpoch=1; boolean viewDisposed;
  String threadId="thread"; CodexTurnCoordinator.Run selectedRun=new CodexTurnCoordinator.Run();
  Text prompt=new Text(null,0); String status=""; int sent;
  Turns turns=new Turns(); Chat chatRenderer=new Chat();
  TextQuestionReplyQueue<CodexTurnCoordinator.Run> textQuestionReplyQueue=new TextQuestionReplyQueue<>();
  CodexTurnCoordinator.Run steeringPending;
  static class Site {Shell getShell(){return new Shell();}}
  Site getSite(){return new Site();} void setStatus(String s){status=s;}
  boolean steerActiveTurn(String a,String b){sent++;return false;}
  void flushPendingTranscriptUpdatesNow(){}
  void ui(Runnable run){run.run();}
  static String safeMessage(Throwable t){return String.valueOf(t.getMessage());}
// __VIEW_METHOD__
  static void require(boolean pass,String message){if(!pass)throw new AssertionError(message);}
  static Object field(Object o,String name)throws Exception{var f=o.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(o);}
  static void choose()throws Exception{
    var d=(RequestUserInputDialog)TitleAreaDialog.last;
    require(!d.blocks&&(d.getShellStyle()&org.eclipse.swt.SWT.APPLICATION_MODAL)==0,"Prose question selection must be modeless");
    Object editor=((List<?>)field(d,"editors")).get(0);
    ((Button)((List<?>)field(editor,"optionButtons")).get(1)).setSelection(true);
    d.okPressed();
  }
  static void await(java.util.function.BooleanSupplier done)throws Exception {
    long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
    while(!done.getAsBoolean()&&System.nanoTime()<limit){Display.drain();Thread.sleep(5);}
    Display.drain();require(done.getAsBoolean(),"Async UI test timed out");
  }
  public static void main(String[]args)throws Exception{
    var question=TextQuestionSupport.parse("Which scope?\n- Server\n- Client");
    var view=new ConversationUiHarness(); view.answerTextQuestion(question);
    require(view.sent==0,"Opening choices must not auto-submit"); choose();
    require(view.turns.calls.size()==1 && view.prompt.getText().isEmpty()
      && view.turns.calls.get(0).contains("Which scope?")
      && view.turns.calls.get(0).contains("Client"),
      "Explicit choice must send contextual reply directly without leaving an in-flight draft");
    view=new ConversationUiHarness();view.prompt.setText("unsent draft");view.answerTextQuestion(question);choose();
    require(view.turns.calls.isEmpty() && view.prompt.getText().startsWith("unsent draft\n\n")
      && view.prompt.getText().contains("Which scope?") && view.prompt.getText().contains("Client"),
      "Preserve drafts with question context without auto-send");
    view=new ConversationUiHarness();view.answerTextQuestion(question);view.displayEpoch++;view.threadId="other";choose();
    require(view.turns.calls.isEmpty()&&view.prompt.getText().isEmpty(),
      "Never send a stale modeless answer into another thread");
    view=new ConversationUiHarness();
    var first=TextQuestionSupport.parse("hive の運用構成を教えてください。\n- 単一 JVM\n- 複数 JVM");
    var second=TextQuestionSupport.parse("最大容量がありますか。\n- 未定\n- 設定あり");
    view.answerTextQuestion(first);choose();
    require(view.turns.calls.size()==1,"First question must begin steering");
    view.answerTextQuestion(second);choose();
    require(view.turns.calls.size()==1&&view.prompt.getText().isEmpty()
      &&view.selectedRun.journal.size()==2,
      "Second question must be queued independently, not turned into a draft or lost");
    view.turns.acks.get(0).complete(null);
    require(view.turns.calls.size()==2 && view.turns.calls.get(0).contains("運用構成")
      && view.turns.calls.get(1).contains("最大容量"),
      "Ack must drain the second answer in order, with each originating question");
    view.turns.acks.get(1).complete(null);
    require(view.prompt.getText().isEmpty(),"Acknowledged answers must not remain as duplicate drafts");
    view=new ConversationUiHarness();
    view.answerTextQuestion(first);choose();view.answerTextQuestion(second);choose();
    view.turns.acks.get(0).completeExceptionally(new IllegalStateException("failed"));
    require(view.turns.calls.size()==1 && view.prompt.getText().contains("運用構成")
      && view.prompt.getText().contains("最大容量") && view.selectedRun.failures.size()==2,
      "Failed steering must not silently send later answers; both must be recoverable as drafts");
    view=new ConversationUiHarness();view.pendingUserInputRequest=new CompletableFuture<>();
    TitleAreaDialog before=TitleAreaDialog.last;view.answerTextQuestion(question);
    require(TitleAreaDialog.last==before&&view.requestUserInputPanel.focused,"Native input panel must take precedence");
    var service=new CodexUiService();var details=new ThreadDetailsDialog(new Shell(),service,"snapshot");details.open();
    require(!details.blocks,"History details must be modeless");
    await(()->details.message.startsWith("historyDetails.complete"));
    require(service.calls==2,"Full history must load every API page");
    Text body=(Text)field(details,"body");require(body.getCharCount()<=24000,"SWT page must stay bounded");
    details.buttonPressed(102);await(()->body.getText().contains("TAIL"));details.close();
    var cycle=new ThreadDetailsDialog(new Shell(),new CodexUiService(),"cycle");cycle.open();
    await(()->cycle.message.startsWith("historyDetails.failed"));cycle.close();
    var blockedService=new CodexUiService();var waiting=new ThreadDetailsDialog(new Shell(),blockedService,"wait");waiting.open();
    await(()->blockedService.calls==1);waiting.close();
    blockedService.waiting.complete(new jp.updateit.editroom.mcchappy.core.ThreadDetailsPage(List.of(),null));
    Display.drain();
    var cwd=java.nio.file.Path.of("project");
    var scoped=new ThreadDetailsDialog(new Shell(),new CodexUiService(),"captured-thread",new FileChangeSupport(),cwd);
    scoped.buttonPressed(105);
    require("captured-thread".equals(ThreadChangesDialog.openedThread) && cwd.equals(ThreadChangesDialog.openedCwd),
      "Details change-history action must preserve the parent dialog owner");
    System.out.println("MODELESS REPLY ROUTING, NATIVE INPUT PRIORITY AND FULL HISTORY VIEWER TESTS PASSED");
  }
}
'''

# The full operation dialog and FileChangeSupport are compiled/tested by
# verify-change-history-ui.py. This existing suite isolates the parent dialog.
STUBS['jp/updateit/editroom/mcchappy/ui/FileChangeSupport.java'] = 'package jp.updateit.editroom.mcchappy.ui; final class FileChangeSupport {}'
STUBS['jp/updateit/editroom/mcchappy/ui/ThreadChangesDialog.java'] = '''package jp.updateit.editroom.mcchappy.ui;
final class ThreadChangesDialog { static String openedThread; static java.nio.file.Path openedCwd;
 ThreadChangesDialog(org.eclipse.swt.widgets.Shell parent,CodexUiService service,FileChangeSupport changes,String thread,java.nio.file.Path cwd) { openedThread=thread; openedCwd=cwd; }
 int open(){return 0;} }
'''

with tempfile.TemporaryDirectory(prefix='conversation-ui-') as tmp:
    directory=Path(tmp)
    for name,content in STUBS.items():
        path=directory/name; path.parent.mkdir(parents=True,exist_ok=True); path.write_text(content,encoding='utf-8')
    view=(UI/'CodexView.java').read_text(encoding='utf-8')
    method=module.extract(view,'    private void answerTextQuestion(')
    (directory/'ConversationUiHarness.java').write_text(HARNESS.replace('// __VIEW_METHOD__',method),encoding='utf-8')
    sources=[str(p) for p in directory.rglob('*.java')]
    sources.extend(str(UI/n) for n in ('RequestUserInputSupport.java','TextQuestionSupport.java','TextQuestionReplyQueue.java',
        'RequestUserInputDialog.java','ThreadDetailsDialog.java','SwtUiScheduler.java'))
    subprocess.run(['javac','--release','21','-encoding','UTF-8','-Xlint:all','-Werror','-cp',str(CORE),'-d',tmp]+sources,check=True)
    subprocess.run(['java','-cp',tmp+os.pathsep+str(CORE),'jp.updateit.editroom.mcchappy.ui.ConversationUiHarness'],check=True,timeout=30)
