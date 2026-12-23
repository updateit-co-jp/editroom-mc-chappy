#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
BUILD="$ROOT/.file-review-build"
STUBS="$BUILD/stubs"
CLASSES="$BUILD/classes"

rm -rf "$BUILD"
mkdir -p \
  "$STUBS/org/eclipse/compare/structuremergeviewer" "$STUBS/org/eclipse/compare" \
  "$STUBS/org/eclipse/core/resources" "$STUBS/org/eclipse/core/runtime/jobs" "$STUBS/org/eclipse/core/runtime" \
  "$STUBS/org/eclipse/jface/dialogs" "$STUBS/org/eclipse/swt/widgets" "$STUBS/org/eclipse/swt/graphics" \
  "$STUBS/org/eclipse/ui" "$STUBS/jp/updateit/editroom/mcchappy/ui" "$CLASSES"

cat > "$STUBS/org/eclipse/compare/CompareUI.java" <<'JAVA'
package org.eclipse.compare; public final class CompareUI { public static void openCompareEditor(CompareEditorInput input) { } }
JAVA
cat > "$STUBS/org/eclipse/compare/CompareConfiguration.java" <<'JAVA'
package org.eclipse.compare; public class CompareConfiguration { public void setLeftLabel(String value) { } public void setRightLabel(String value) { } public void setLeftEditable(boolean value) { } public void setRightEditable(boolean value) { } }
JAVA
cat > "$STUBS/org/eclipse/compare/CompareEditorInput.java" <<'JAVA'
package org.eclipse.compare; public abstract class CompareEditorInput { protected CompareEditorInput(CompareConfiguration config) { } protected abstract Object prepareInput(org.eclipse.core.runtime.IProgressMonitor monitor) throws java.lang.reflect.InvocationTargetException, InterruptedException; protected void setTitle(String value) { } }
JAVA
cat > "$STUBS/org/eclipse/compare/IEncodedStreamContentAccessor.java" <<'JAVA'
package org.eclipse.compare; public interface IEncodedStreamContentAccessor { String getCharset(); }
JAVA
cat > "$STUBS/org/eclipse/compare/IStreamContentAccessor.java" <<'JAVA'
package org.eclipse.compare; public interface IStreamContentAccessor { java.io.InputStream getContents(); }
JAVA
cat > "$STUBS/org/eclipse/compare/ITypedElement.java" <<'JAVA'
package org.eclipse.compare; public interface ITypedElement { String TEXT_TYPE = "txt"; String getName(); org.eclipse.swt.graphics.Image getImage(); String getType(); }
JAVA
cat > "$STUBS/org/eclipse/compare/structuremergeviewer/DiffNode.java" <<'JAVA'
package org.eclipse.compare.structuremergeviewer; public class DiffNode { public DiffNode(int kind, Object ancestor, Object left, Object right) { } }
JAVA
cat > "$STUBS/org/eclipse/compare/structuremergeviewer/Differencer.java" <<'JAVA'
package org.eclipse.compare.structuremergeviewer; public final class Differencer { public static final int CHANGE = 1; }
JAVA
cat > "$STUBS/org/eclipse/core/runtime/IProgressMonitor.java" <<'JAVA'
package org.eclipse.core.runtime; public interface IProgressMonitor { }
JAVA
cat > "$STUBS/org/eclipse/core/runtime/IStatus.java" <<'JAVA'
package org.eclipse.core.runtime; public interface IStatus { int WARNING = 2; }
JAVA
cat > "$STUBS/org/eclipse/core/runtime/Status.java" <<'JAVA'
package org.eclipse.core.runtime; public class Status implements IStatus { public static final Status OK_STATUS = new Status(); public Status() { } public Status(int severity, String plugin, String message, Throwable error) { } }
JAVA
cat > "$STUBS/org/eclipse/core/runtime/IPath.java" <<'JAVA'
package org.eclipse.core.runtime; public interface IPath { java.io.File toFile(); }
JAVA
cat > "$STUBS/org/eclipse/core/runtime/Path.java" <<'JAVA'
package org.eclipse.core.runtime; public final class Path { public static IPath fromOSString(String value) { return null; } }
JAVA
cat > "$STUBS/org/eclipse/core/runtime/jobs/Job.java" <<'JAVA'
package org.eclipse.core.runtime.jobs; public abstract class Job { protected Job(String name) { } protected abstract org.eclipse.core.runtime.IStatus run(org.eclipse.core.runtime.IProgressMonitor monitor); public void setSystem(boolean value) { } public void schedule() { } }
JAVA
cat > "$STUBS/org/eclipse/core/resources/IResource.java" <<'JAVA'
package org.eclipse.core.resources; public interface IResource { default boolean exists() { return true; } default IContainer getParent() { return null; } int DEPTH_INFINITE = 2; int DEPTH_ZERO = 0; default void refreshLocal(int depth, org.eclipse.core.runtime.IProgressMonitor monitor) throws Exception { } default org.eclipse.core.runtime.IPath getFullPath() { return null; } }
JAVA
cat > "$STUBS/org/eclipse/core/resources/IContainer.java" <<'JAVA'
package org.eclipse.core.resources; public interface IContainer extends IResource { default String getDefaultCharset(boolean implicit) throws Exception { return null; } }
JAVA
cat > "$STUBS/org/eclipse/core/resources/IFile.java" <<'JAVA'
package org.eclipse.core.resources; public interface IFile extends IResource { boolean exists(); String getCharset(boolean checkImplicit) throws Exception; org.eclipse.core.runtime.IPath getLocation(); }
JAVA
cat > "$STUBS/org/eclipse/core/resources/IProject.java" <<'JAVA'
package org.eclipse.core.resources; public interface IProject extends IContainer { org.eclipse.core.runtime.IPath getLocation(); default String getDefaultCharset(boolean checkImplicit) throws Exception { return "UTF-8"; } }
JAVA
cat > "$STUBS/org/eclipse/core/resources/IWorkspaceRoot.java" <<'JAVA'
package org.eclipse.core.resources; public interface IWorkspaceRoot extends IContainer { IFile[] findFilesForLocationURI(java.net.URI location); IFile getFileForLocation(org.eclipse.core.runtime.IPath location); IProject[] getProjects(); }
JAVA
cat > "$STUBS/org/eclipse/core/resources/IWorkspace.java" <<'JAVA'
package org.eclipse.core.resources; public interface IWorkspace { IWorkspaceRoot getRoot(); }
JAVA
cat > "$STUBS/org/eclipse/core/resources/ResourcesPlugin.java" <<'JAVA'
package org.eclipse.core.resources; public final class ResourcesPlugin { public static IWorkspace getWorkspace() { return null; } }
JAVA
cat > "$STUBS/org/eclipse/jface/dialogs/MessageDialog.java" <<'JAVA'
package org.eclipse.jface.dialogs; public final class MessageDialog { public static boolean openQuestion(org.eclipse.swt.widgets.Shell shell, String title, String message) { return true; } public static void openError(org.eclipse.swt.widgets.Shell shell, String title, String message) { } public static void openInformation(org.eclipse.swt.widgets.Shell shell, String title, String message) { } public static void openWarning(org.eclipse.swt.widgets.Shell shell, String title, String message) { } }
JAVA
cat > "$STUBS/org/eclipse/swt/SWTException.java" <<'JAVA'
package org.eclipse.swt; public class SWTException extends RuntimeException { private static final long serialVersionUID = 1L; }
JAVA
cat > "$STUBS/org/eclipse/swt/widgets/Display.java" <<'JAVA'
package org.eclipse.swt.widgets; public class Display {
    public static Display getCurrent() { return null; }
    public boolean isDisposed() { return false; }
    public void asyncExec(Runnable runnable) { runnable.run(); }
    public void timerExec(int delay, Runnable runnable) { runnable.run(); }
}
JAVA
cat > "$STUBS/org/eclipse/swt/widgets/Shell.java" <<'JAVA'
package org.eclipse.swt.widgets; public class Shell {
    public boolean isDisposed() { return false; }
    public Display getDisplay() { return new Display(); }
}
JAVA
cat > "$STUBS/org/eclipse/swt/graphics/Image.java" <<'JAVA'
package org.eclipse.swt.graphics; public class Image { }
JAVA
cat > "$STUBS/org/eclipse/ui/IEditorPart.java" <<'JAVA'
package org.eclipse.ui; public interface IEditorPart { Object getEditorInput(); boolean isDirty(); }
JAVA
cat > "$STUBS/org/eclipse/ui/IFileEditorInput.java" <<'JAVA'
package org.eclipse.ui; public interface IFileEditorInput { org.eclipse.core.resources.IFile getFile(); }
JAVA
cat > "$STUBS/org/eclipse/ui/IWorkbenchPage.java" <<'JAVA'
package org.eclipse.ui; public interface IWorkbenchPage { IEditorPart[] getDirtyEditors(); boolean saveEditor(IEditorPart editor, boolean confirm); }
JAVA
cat > "$STUBS/org/eclipse/ui/IWorkbenchWindow.java" <<'JAVA'
package org.eclipse.ui; public interface IWorkbenchWindow { IWorkbenchPage getActivePage(); }
JAVA
cat > "$STUBS/org/eclipse/ui/IWorkbench.java" <<'JAVA'
package org.eclipse.ui; public interface IWorkbench { IWorkbenchWindow getActiveWorkbenchWindow(); }
JAVA
cat > "$STUBS/org/eclipse/ui/PlatformUI.java" <<'JAVA'
package org.eclipse.ui; public final class PlatformUI { public static IWorkbench getWorkbench() { return null; } }
JAVA
cat > "$STUBS/jp/updateit/editroom/mcchappy/ui/CodexPlugin.java" <<'JAVA'
package jp.updateit.editroom.mcchappy.ui; final class CodexPlugin { static final String PLUGIN_ID = "test"; static CodexPlugin getDefault() { return new CodexPlugin(); } Log getLog() { return new Log(); } static final class Log { void log(org.eclipse.core.runtime.IStatus status) { } } }
JAVA

cat > "$STUBS/jp/updateit/editroom/mcchappy/ui/UiMessages.java" <<'JAVA'
package jp.updateit.editroom.mcchappy.ui; final class UiMessages { static String text(String key, Object... args) { return key; } }
JAVA
find "$STUBS" -name '*.java' -print > "$BUILD/stub-sources.txt"
javac --release 21 -encoding UTF-8 -Xlint:all -Werror -d "$CLASSES" \
  @"$BUILD/stub-sources.txt" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/JsonValues.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/FileChangeRecord.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/TurnFileChanges.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/UnifiedDiffApplier.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexCompareEditorInput.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/HistoricalFileReview.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/HistoricalReviewStore.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/HistoricalChangeReference.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnReviewComposer.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnChangeHistory.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceChangeCapture.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/SwtUiScheduler.java" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/FileChangeSupport.java"

echo "FILE CHANGE REVIEW STATIC COMPILE PASSED"

javac --release 21 -encoding UTF-8 -Xlint:all -Werror -cp "$CLASSES" -sourcepath "$ROOT/plugins/jp.updateit.editroom.mcchappy.core/src" -d "$CLASSES" \
  "$ROOT/standalone/smoke/FileChangeSupportTestMain.java" \
  "$ROOT/standalone/smoke/FileChangeHistoryTestMain.java" \
  "$ROOT/standalone/smoke/TurnChangeHistoryTestMain.java"
java -cp "$CLASSES" jp.updateit.editroom.mcchappy.ui.FileChangeSupportTestMain
java -cp "$CLASSES" jp.updateit.editroom.mcchappy.ui.FileChangeHistoryTestMain

java -cp "$CLASSES" jp.updateit.editroom.mcchappy.ui.TurnChangeHistoryTestMain
