#!/usr/bin/env python3
"""Exercise actual inline-question step and editor logic with SWT lifecycle doubles."""
from pathlib import Path
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/RequestUserInputPanel.java'
METHODS = (
    '    private void showStep(',
    '    private void disposeBodyChildren(',
    '    private void moveStep(',
    '    private void captureCurrentAnswer(',
    '    private void updateValidation(',
    '    private void updateNavigationButtons(',
    '    private boolean allAnsweredIncludingCurrent(',
    '    private boolean allAnswered(',
    '    private final class QuestionEditor',
)
HARNESS = r'''
import java.util.*;

class QuestionStepRestoreHarness {
    static class SWT {
        static final int NONE=0,WRAP=1,FILL=2,TOP=4,RADIO=8,BORDER=16,SINGLE=32,PASSWORD=64,
            MULTI=128,V_SCROLL=256,DEFAULT=-1,Selection=1,LEFT=2,RIGHT=3,CENTER=4;
    }
    static class GridData {
        boolean exclude; int heightHint,horizontalIndent;
        GridData(int a,int b,boolean c,boolean d){}
    }
    static class Control {
        final Composite parent; boolean disposed,enabled=true; Object data; Object layout=new GridData(0,0,false,false);
        Control(Composite parent,int style){ this.parent=parent; if(parent!=null)parent.children.add(this); }
        void check(){ if(disposed)throw new IllegalStateException("Widget is disposed"); }
        void dispose(){ disposed=true; if(parent!=null)parent.children.remove(this); }
        void setLayoutData(Object value){ check(); layout=value; }
        Object getLayoutData(){ check(); return layout; }
        boolean visible;
        void setVisible(boolean value){ check(); visible=value; }
        void setEnabled(boolean value){ check(); enabled=value; }
        void setFocus(){ check(); }
        Composite getParent(){ check(); return parent; }
    }
    static class Composite extends Control {
        final List<Control> children=new ArrayList<>();
        Composite(Composite parent,int style){ super(parent,style); }
        void setLayout(GridLayout layout){ check(); }
        void layout(boolean a,boolean b){ check(); }
        Control[] getChildren(){ return children.toArray(Control[]::new); }
        @Override void dispose(){ for(Control child:getChildren())child.dispose(); super.dispose(); }
    }
    static class Group extends Composite { Group(Composite parent,int style){ super(parent,style); } void setText(String s){ check(); } }
    static class Text extends Control {
        String text=""; final List<ModifyListener> change=new ArrayList<>();
        Text(Composite parent,int style){ super(parent,style); }
        void addModifyListener(ModifyListener listener){ change.add(listener); }
        String getText(){ check(); return text; }
        void setText(String value){ check(); text=value; for(var listener:change)listener.modified(null); }
    }
    interface ModifyListener { void modified(Object e); }
    static class Button extends Control {
        boolean selection;
        Button(Composite parent,int style){ super(parent,style); }
        void setText(String s){ check(); }
        void setData(Object value){ check(); data=value; }
        Object getData(){ check(); return data; }
        void setSelection(boolean value){ check(); selection=value; }
        boolean getSelection(){ check(); return selection; }
        void addListener(int type,java.util.function.Consumer<Object> listener){ check(); }
    }
    static class Label extends Control { Label(Composite parent,int style){ super(parent,style); } void setText(String s){ check(); } }
    static class GridLayout { int marginWidth,marginHeight,verticalSpacing; GridLayout(int cols,boolean equal){} }
    static class UiMessages { static String text(String key,Object... args){ return key; } static void bindText(Button b,String key){} }
    static class UiScheduler { void async(Runnable runnable,Runnable unavailable){ runnable.run(); } }
    final UiScheduler uiScheduler=new UiScheduler();
    static class RequestUserInputSupport {
        static boolean isFreeFormAnswer(String value){ return value.startsWith("user_note: "); }
        static String freeFormValue(String value){ return value.substring("user_note: ".length()); }
        static String freeFormAnswer(String value){ return "user_note: "+value; }
        static boolean shouldAutoAdvanceOption(String value){ return true; }
    }
    record Option(String label,String description){}
    record Question(String id,String header,String question,boolean otherAllowed,boolean secret,List<Option> options){}
    record Request(List<Question> questions){}
    final Map<String,List<String>> answers=new LinkedHashMap<>();
    final Composite parent=new Composite(null,0), root=new Composite(parent,0), body=new Composite(root,0);
    final Label validation=new Label(root,0), stepLabel=new Label(root,0);
    final Button previousButton=new Button(root,0), nextButton=new Button(root,0), submitButton=new Button(root,0);
    Request request;
    QuestionEditor editor;
    int stepGeneration,stepIndex;
    boolean validationRequested;
    Composite getParent(){ return parent; }
    boolean isDisposed(){ return root.disposed; }
    void layout(boolean a,boolean b){ root.layout(a,b); }
    void autoAdvanceFrom(int generation,int step){}
    void installKeyboardSupport(Control control){}
    // __METHODS__

    static void run(boolean allowOther,boolean masked) {
        var h=new QuestionStepRestoreHarness();
        var options=allowOther?List.of(new Option("Preset","A sample option")):List.<Option>of();
        h.request=new Request(List.of(new Question("first","One","Question one",allowOther,masked,options),
                new Question("second","Two","Question two",false,false,List.of())));
        h.showStep(0);
        if(allowOther) h.editor.otherButton.setSelection(true);
        Text first=h.editor.answerText;
        first.setText("回答");
        h.moveStep(1);
        if(!first.disposed)throw new AssertionError("prior controls were not disposed");
        h.moveStep(1); // Alt+Right on an unanswered question.
        if(!h.validation.visible)throw new AssertionError("expected required warning");
        h.moveStep(-1);
        if(h.validation.visible || !((GridData)h.validation.getLayoutData()).exclude || !h.nextButton.enabled)
            throw new AssertionError("answered step retained a warning or lost its navigation");
        h.moveStep(1);
        if(h.submitButton.enabled)throw new AssertionError("empty second answer enabled submit");
        h.editor.answerText.setText("Answer two");
        h.moveStep(-1);
        if(!h.editor.answerText.getText().equals("回答"))throw new AssertionError("prior answer was not retained");
        h.moveStep(1);
        if(!h.editor.answerText.getText().equals("Answer two"))throw new AssertionError("second answer was not retained");
        if(!h.submitButton.enabled)throw new AssertionError("restored answers must allow submission");
        System.out.println("PASS "+(allowOther?"Other":masked?"masked":"free form")+" back/forward/restore");
    }
    public static void main(String[] args){ run(false,false); run(true,false); run(false,true); }
}
'''


def main():
    extract = runpy.run_path(str(ROOT / 'tools/verify-new-thread-send.py'))['extract']
    source = SOURCE.read_text(encoding='utf-8')
    extracted = '\n'.join(extract(source, signature) for signature in METHODS)
    with tempfile.TemporaryDirectory(prefix='codex-inline-question-') as tmp:
        fixture = Path(tmp) / 'QuestionStepRestoreHarness.java'
        fixture.write_text(HARNESS.replace('    // __METHODS__', extracted), encoding='utf-8')
        subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror', '-d', tmp,
                        str(fixture)], check=True)
        subprocess.run(['java', '-cp', tmp, 'QuestionStepRestoreHarness'], check=True)


if __name__ == '__main__':
    main()
