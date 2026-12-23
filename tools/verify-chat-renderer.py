#!/usr/bin/env python3
"""Cross-platform renderer regression with real formatter/View projection methods."""
from pathlib import Path
import importlib.util
import json
import os
import shutil
import subprocess

ROOT=Path(__file__).resolve().parents[1]
BUILD=ROOT/'.chat-renderer-build'
UI=ROOT/'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui'
CORE=ROOT/'.standalone-build/classes'
shutil.rmtree(BUILD,ignore_errors=True)
CLASSES=BUILD/'classes'; CLASSES.mkdir(parents=True)
for name,content in json.loads((ROOT/'standalone/renderer-stubs.json').read_text()).items():
    p=BUILD/'stubs'/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(content,encoding='utf-8')
spec=importlib.util.spec_from_file_location('send_harness',ROOT/'tools/verify-new-thread-send.py')
module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
view=(UI/'CodexView.java').read_text(encoding='utf-8')
completion_methods='\n\n'.join(module.extract(view,sig) for sig in (
    '    public void onRunEvent(', '    public void onRunNotification(',
    '    private void presentRunNotification(', '    private void updateRunFileResults(',
    '    private void invalidateChangedFilesHistory(', '    private void uiForRun(',
    '    public void onNotification(', '    private void handleAgentMessageDelta(',
    '    private void handleTurnCompleted(', '    private void applyRunState(',
    '    private void scheduleStatusUpdate(', '    private void flushScheduledStatusUpdate(',
    '    private void cancelScheduledStatusFlush(', '    private void clearPendingStatusUpdate(',
    '    private void streamAsync(',
    '    private void scheduleTranscriptFlush(', '    private void flushScheduledTranscriptUpdates(',
    '    private void flushPendingTranscriptUpdatesNow(', '    private List<PendingStreamChunk> drainPendingStreamChunks(',
    '    private void applyPendingTranscriptUpdates(', '    private void cancelScheduledTranscriptFlush(',
    '    private static final class PendingStreamChunk ', '    private Role responseRole(',
    '    private String extractDelta(', '    private static String itemId(',
    '    private static String teamEventText('))
completion_constants='\n'.join(next(line for line in view.splitlines() if line.startswith(prefix)) for prefix in (
    '    private static final int TRANSCRIPT_UPDATE_INTERVAL_MILLIS = ',
    '    private static final int STATUS_UPDATE_INTERVAL_MILLIS = ',
    '    private static final int MAX_PENDING_STREAM_CHUNKS = '))
completion_template=(ROOT/'standalone/changes/CompletionTranscriptHarness.java.in').read_text(encoding='utf-8')
(BUILD/'CompletionTranscriptHarness.java').write_text(completion_template.replace(
    '    // __VIEW_METHODS__', completion_constants+'\n'+completion_methods), encoding='utf-8')
methods='\n'.join(module.extract(view,sig) for sig in (
    '    private static List<TurnTranscript> compactTurnsForUi(',
    '    private static List<Message> compactMessagesForUi('))
(BUILD/'CompactConversationHarness.java').write_text('''package jp.updateit.editroom.mcchappy.ui;
import java.util.*; import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.*;
import org.eclipse.swt.custom.StyledText;
public final class CompactConversationHarness {
'''+methods+'''
public static void main(String[]args){
var user=new Message(Role.USER,"initial");var question=new Message(Role.ASSISTANT,"question");
var reply=new Message(Role.USER,"selected option");var answer=new Message(Role.ASSISTANT,"working");
var turn=new TurnTranscript("live",List.of(user,reply),List.of(),List.of(question,answer),List.of(user,question,reply,answer));
var compact=compactTurnsForUi(List.of(turn));
if(!compact.get(0).conversationMessages().equals(turn.conversationMessages()))
 throw new AssertionError("View projection must preserve interleaved user/assistant chronology");
var record=new jp.updateit.editroom.mcchappy.core.FileChangeRecord("edit",List.of(new jp.updateit.editroom.mcchappy.core.FileChangeRecord.File("src/a","update")));
var edit=new Message(Role.FILES,"X".repeat(30000),record);
var compactEdit=compactMessagesForUi(List.of(edit),100);
if(compactEdit.get(0).fileChange()!=record)throw new AssertionError("Compaction must preserve operation identity and file metadata");
var operations=Collections.nCopies(10,new Message(Role.COMMAND,"activity"));
compact=compactTurnsForUi(List.of(new TurnTranscript("commands",List.of(user),operations,List.of(answer))));
if(compact.size()!=1||compact.getLast().activityMessages().size()!=10)
 throw new AssertionError("Recent activity must not be silently cut to eight rows");
var overflow=Collections.nCopies(257,new Message(Role.COMMAND,"x"));
compact=compactTurnsForUi(List.of(new TurnTranscript("commands",List.of(user),overflow,List.of(answer))));
if(!compact.getFirst().id().equals("history-omitted")||compact.getLast().activityMessages().size()!=256)
 throw new AssertionError("History omission is not another operation");
var huge=new Message(Role.ASSISTANT,"X".repeat(30000));
compact=compactTurnsForUi(List.of(new TurnTranscript("huge",List.of(user),List.of(),List.of(huge))));
if(!compact.get(0).id().equals("history-omitted"))throw new AssertionError("Truncated single turns need a details action too");
var text=new StyledText();try(var renderer=new ChatTranscriptRenderer(text,null,null)){
 renderer.renderTurns(compact,id->0L);
 if(!text.getText().contains("[view.history.details]"))throw new AssertionError("View's omission marker must be actionable");
}
System.out.println("REAL VIEW HISTORY COMPACTION AND DETAILS ACTION TESTS PASSED");
}}
''',encoding='utf-8')
file_open_methods = '\n'.join(module.extract(view, signature) for signature in
    ('    private void openTranscriptFile(', '    private void openResolvedTranscriptFile('))
file_open_template = (ROOT/'standalone/changes/TranscriptFileOpenHarness.java.in').read_text(encoding='utf-8')
(BUILD/'TranscriptFileOpenHarness.java').write_text(file_open_template.replace(
    '    // __TRANSCRIPT_OPEN_METHODS__', file_open_methods), encoding='utf-8')
sources=[str(p) for p in (BUILD/'stubs').rglob('*.java')]+[
 str(UI/'ChangedFilesList.java'), str(UI/'PreferenceConstants.java'),
 str(BUILD/'CompactConversationHarness.java'), str(BUILD/'CompletionTranscriptHarness.java'),
 str(BUILD/'TranscriptFileOpenHarness.java')]
sources.extend(str(UI/f'{name}.java') for name in ('ConversationMarkdown','TranscriptWebProjection','CodexPalette','CodexUiTheme',
 'SwtUiScheduler','BoundedTextAccumulator','TurnLatencyTracker','TurnActivityTracker','TurnActivityStore','RequestUserInputSupport','TextQuestionSupport','TextQuestionReplyQueue','TranscriptDisplay','WebTranscriptPaging','ChatTranscriptRenderer'))
sources.extend(str(ROOT/'standalone/smoke'/f'{name}.java') for name in
 ('TurnActivityStoreTestMain','ConversationMarkdownTestMain','TranscriptWebProjectionTestMain','WebTranscriptPagingTestMain','CodexPaletteTestMain','ChatTranscriptRendererTestMain','TextQuestionReplyQueueTestMain'))
subprocess.run(['javac','--release','21','-encoding','UTF-8','-Xlint:all','-Werror','-cp',str(CORE),'-d',str(CLASSES)]+sources,check=True)
for name in ('TurnActivityStoreTestMain','ConversationMarkdownTestMain','TranscriptWebProjectionTestMain','WebTranscriptPagingTestMain','CodexPaletteTestMain','ChatTranscriptRendererTestMain','TextQuestionReplyQueueTestMain','CompactConversationHarness','CompletionTranscriptHarness'):
 subprocess.run(['java','-cp',str(CLASSES)+os.pathsep+str(CORE)+os.pathsep+str(ROOT/'plugins/jp.updateit.editroom.mcchappy.ui'),'jp.updateit.editroom.mcchappy.ui.'+name],check=True)
for case in ([], ['thread'], ['scope']):
    subprocess.run(['java','-cp',str(CLASSES)+os.pathsep+str(CORE),
                    'jp.updateit.editroom.mcchappy.ui.TranscriptFileOpenHarness',*case],check=True)
print('CHAT RENDERER AND COLLAPSED TURN TIMING TESTS PASSED')
