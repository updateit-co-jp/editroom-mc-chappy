#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
BUILD="$ROOT/.workspace-refresh-build"
CORE="$ROOT/.standalone-build/classes"
rm -rf "$BUILD"
mkdir -p "$BUILD/stubs" "$BUILD/classes"
if [ ! -d "$CORE" ]; then "$ROOT/tools/verify-core.sh"; fi
python3 - "$BUILD/stubs" <<'PY'
from pathlib import Path
import sys
root=Path(sys.argv[1])
sources={
'org/eclipse/core/runtime/IProgressMonitor.java': '''package org.eclipse.core.runtime; public interface IProgressMonitor { boolean isCanceled(); }''',
'org/eclipse/core/runtime/IStatus.java': '''package org.eclipse.core.runtime; public interface IStatus { int WARNING=2; }''',
'org/eclipse/core/runtime/Status.java': '''package org.eclipse.core.runtime; public class Status implements IStatus { public static final Status OK_STATUS=new Status(); public static final Status CANCEL_STATUS=new Status(); public Status() {} public Status(int severity,String plugin,String text,Throwable error) {} }''',
'org/eclipse/core/runtime/IPath.java': '''package org.eclipse.core.runtime; public interface IPath { String toOSString(); }''',
'org/eclipse/core/runtime/Path.java': '''package org.eclipse.core.runtime; public final class Path implements IPath { private final String text; private Path(String text){this.text=text;} public static Path fromOSString(String value){return new Path(value);} public String toOSString(){return text;} }''',
'org/eclipse/core/runtime/CoreException.java': '''package org.eclipse.core.runtime; public class CoreException extends Exception { private static final long serialVersionUID=1L; public CoreException(String message){super(message);} }''',
'org/eclipse/core/runtime/jobs/Job.java': '''package org.eclipse.core.runtime.jobs;
import java.util.ArrayList; import java.util.List;
public abstract class Job {
  public static final int NONE=0, WAITING=1, RUNNING=2, DECORATE=10;
  private static final List<Job> queued=new ArrayList<>(); private int state=NONE;
  protected Job(String title){} public void setSystem(boolean system){} public void setPriority(int priority){}
  public int getState(){return state;}
  public synchronized void schedule(long delay){queued.remove(this);queued.add(this);state=WAITING;}
  public synchronized boolean cancel(){if(state==RUNNING)return false;queued.remove(this);state=NONE;return true;}
  protected abstract org.eclipse.core.runtime.IStatus run(org.eclipse.core.runtime.IProgressMonitor monitor);
  public static void fireOnce(){List<Job> snapshot=new ArrayList<>(queued);queued.clear();for(Job j:snapshot){j.state=RUNNING;try{j.run(()->false);}finally{if(j.state==RUNNING)j.state=NONE;}}}
  public static boolean anyScheduled(){return !queued.isEmpty();}
}''',
'org/eclipse/core/resources/IResource.java': '''package org.eclipse.core.resources; public interface IResource {
  int DEPTH_INFINITE=-1, DEPTH_ONE=1; boolean exists();
  org.eclipse.core.runtime.IPath getFullPath(); org.eclipse.core.runtime.IPath getProjectRelativePath();
  void refreshLocal(int depth,org.eclipse.core.runtime.IProgressMonitor monitor) throws org.eclipse.core.runtime.CoreException;
}''',
'org/eclipse/core/resources/IContainer.java': '''package org.eclipse.core.resources; public interface IContainer extends IResource {}''',
'org/eclipse/core/resources/IProject.java': '''package org.eclipse.core.resources; public interface IProject extends IContainer {
  boolean isOpen(); java.net.URI getLocationURI(); IResource findMember(org.eclipse.core.runtime.IPath relative);
}''',
'org/eclipse/core/resources/IWorkspaceRoot.java': '''package org.eclipse.core.resources; public interface IWorkspaceRoot { IProject getProject(String name); }''',
'org/eclipse/core/resources/IWorkspace.java': '''package org.eclipse.core.resources; public interface IWorkspace { IWorkspaceRoot getRoot(); }''',
'org/eclipse/core/resources/ResourcesPlugin.java': '''package org.eclipse.core.resources; public final class ResourcesPlugin {
  private static IWorkspace workspace; public static IWorkspace getWorkspace(){return workspace;}
  public static void use(IWorkspace value){workspace=value;}
}''',
'jp/updateit/editroom/mcchappy/ui/CodexPlugin.java': '''package jp.updateit.editroom.mcchappy.ui; final class CodexPlugin {
  static final String PLUGIN_ID="test";
  static CodexPlugin getDefault(){return null;}
  Logger getLog(){return null;}
  static final class Logger { void log(org.eclipse.core.runtime.IStatus status) {} }
}''',
'jp/updateit/editroom/mcchappy/ui/CodexTurnCoordinator.java': '''package jp.updateit.editroom.mcchappy.ui;
import java.nio.file.Path; import java.util.Map; import java.util.concurrent.CompletableFuture;
import jp.updateit.editroom.mcchappy.core.ProjectScope; import jp.updateit.editroom.mcchappy.core.ServerRequest;import jp.updateit.editroom.mcchappy.core.ThreadSession;
final class CodexTurnCoordinator {
  interface Observer {
    void onRunReady(Run run,ThreadSession session);void onRunNotification(Run run,String method,Map<String,Object> params);
    void onRunFinished(Run run,Throwable failure);void onRunStatus(Run run,String value);
    CompletableFuture<Object> onRunServerRequest(Run run,ServerRequest request);
  }
  record Submission(Path cwd,ProjectScope scope,String mode){}
  record Run(String localId,Submission submission){boolean busy(){return true;}}
}'''
}
for name, content in sources.items():
  dest=root/name;dest.parent.mkdir(parents=True,exist_ok=True);dest.write_text(content+'\n')
PY
find "$BUILD/stubs" -name '*.java' -print > "$BUILD/sources.txt"
printf '%s\n' \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceRefreshPlanner.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexWorkspaceRefresh.java" \
  "$ROOT/standalone/smoke/CodexWorkspaceRefreshTestMain.java" >> "$BUILD/sources.txt"
javac --release 21 -encoding UTF-8 -Xlint:all -Werror -cp "$CORE" -d "$BUILD/classes" @"$BUILD/sources.txt"
java -cp "$BUILD/classes:$CORE" jp.updateit.editroom.mcchappy.ui.CodexWorkspaceRefreshTestMain
