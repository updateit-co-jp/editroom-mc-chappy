package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;

import jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive.ConversationPage;
import jp.updateit.editroom.mcchappy.core.ThreadHistoryArchive.Part;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Role;

/** One disk page, with a lossless source view for exact search positions. */
final class HistoryConversation extends Composite {
    private static final int STYLE = SWT.MULTI | SWT.READ_ONLY | SWT.WRAP | SWT.V_SCROLL | SWT.BORDER;
    private final StackLayout layout = new StackLayout();
    private final Button original;
    private final SwtUiScheduler scheduler;
    private final StyledText source;
    private List<Anchor> renderedItems = List.of();
    private Composite host;
    private StyledText transcript;
    private ChatTranscriptRenderer renderer;
    private WebTranscriptControl web;
    private Page current;
    private Page preparing;
    private boolean preferSource;
    private boolean rendered;
    private int jump;
    private int originalTop;

    private record Anchor(long id, int line, int offset) { }

    record Item(Part part, Role role, ConversationMarkdown.Rendered rendered,
            HistoryReplay.Recorded activity) { }
    /** items is null until the conversation actually needs its Markdown projection. */
    record Page(ConversationPage source, List<Item> items) { }

    /** Worker only: ordinary history reads prepare together; source-only reads do not. */
    static Page prepare(ConversationPage page, boolean formatted) {
        return new Page(page, !formatted ? null : page.parts().stream().map(part -> {
            Role role = switch (part.kind()) {
                case "agentMessage" -> Role.ASSISTANT;
                case "userMessage" -> Role.USER;
                case "plan" -> Role.PLAN;
                default -> Role.COMMAND;
            };
            return new Item(part, part.markdown() ? role : Role.COMMAND, part.markdown()
                    ? ConversationMarkdown.render(part.text(), role == Role.ASSISTANT || role == Role.PLAN) : null,
                    part.activity() == null ? null : HistoryReplay.decode(part.activity()));
        }).toList());
    }

    HistoryConversation(Composite parent, Button original) {
        super(parent, SWT.NONE);
        setLayout(layout);
        this.original = original;
        scheduler = new SwtUiScheduler(getDisplay(), () -> !isDisposed());
        source = new StyledText(this, STYLE);
        source.setFont(JFaceResources.getTextFont());
        layout.topControl = source;
        original.setEnabled(false);
        original.addListener(SWT.Selection, event -> {
            preferSource = original.getSelection();
            if (!preferSource && current != null && layout.topControl == source) {
                int top = source.getTopIndex();
                if (top != originalTop) {
                    // A user who scrolled the raw page wants the corresponding
                    // item, not the last Markdown viewport or search offset.
                    jump = source.getOffsetAtLine(top);
                    rendered = false;
                }
            }
            showCurrent();
            if (preferSource) originalTop = source.getTopIndex();
        });
        // Opening the Changes tab alone must not start another browser.
        parent.addListener(SWT.Show, event -> scheduler.async(this::showCurrent, null));
    }

    /** A delayed projection may not paint once a new archive page is requested. */
    void pageRequested() {
        current = null;
        preparing = null;
    }

    void setText(String status) {
        pageRequested();
        if (renderer != null) renderer.clear();
        source.setText(status);
        original.setEnabled(false);
        layout.topControl = source;
        layout(true);
    }

    boolean prefersOriginal() { return preferSource; }

    void showPage(Page page, int offset, int length) {
        current = page;
        rendered = false;
        jump = offset;
        String raw = page.source().original();
        source.setText(raw);
        // Search offsets address source, not the rendered characters. This
        // temporary switch must not change the default for the next selection.
        boolean hasParts = !page.source().parts().isEmpty();
        original.setSelection(preferSource || length > 0 || !hasParts);
        original.setEnabled(hasParts);
        showCurrent();
        if (offset >= 0 && offset < raw.length()) {
            source.setSelectionRange(offset, Math.min(length, raw.length() - offset));
            source.setTopIndex(source.getLineAtOffset(offset));
            source.showSelection();
        } else source.setTopIndex(0);
        originalTop = source.getTopIndex();
    }

    private void showCurrent() {
        if (current == null || !getParent().getVisible()) return;
        // An explicit switch from a rendered page keeps the item being read.
        // showPage() resets rendered before setting an exact search hit.
        Page page = current;
        int offset = original.getSelection() && rendered && layout.topControl == host ? renderedOffset() : -1;
        // Browser evaluation can dispatch native events before it returns.
        if (isDisposed() || current != page) return;
        if (original.getSelection()) {
            layout.topControl = source;
        } else if (current.items() == null) {
            // Show the original until a user-requested render finishes.
            layout.topControl = source;
            prepareCurrent();
        } else {
            if (host == null) {
                host = new Composite(this, SWT.NONE);
                host.setLayout(new StackLayout());
                transcript = new StyledText(host, STYLE);
                renderer = new ChatTranscriptRenderer(transcript,
                        WebTranscriptPreference.conversationFont(CodexPlugin.requireDefault().getPreferenceStore()), null);
                renderer.setAutoScrollEnabled(false);
                web = WebTranscriptControl.install(host, transcript, renderer);
                host.addListener(SWT.Dispose, event -> renderer.close());
            }
            layout.topControl = host;
            if (!rendered) {
                layout(true);
                render();
                rendered = true;
            }
        }
        layout(true);
        if (offset >= 0 && layout.topControl == source) positionOriginal(offset);
    }

    private void prepareCurrent() {
        Page target = current;
        if (preparing == target) return;
        preparing = target;
        CompletableFuture.supplyAsync(() -> prepare(target.source(), true))
                .whenComplete((page, error) -> scheduler.async(() -> {
                    if (current != target || preparing != target) return;
                    preparing = null;
                    if (error != null) {
                        original.setSelection(true);
                        CodexPlugin.logInfo("Unable to render Markdown in history; showing the original");
                        return;
                    }
                    current = page;
                    showCurrent();
                }, null));
    }

    private void render() {
        int index = -1;
        long id = -1;
        int line = 0;
        transcript.setRedraw(false);
        try {
            renderer.clear();
            var anchors = new ArrayList<Anchor>(current.items().size());
            for (int i = 0; i < current.items().size(); i++) {
                Item item = current.items().get(i);
                Part part = item.part();
                int before = transcript.getLineCount() - 1;
                long row = item.activity() != null
                        ? renderer.appendHistoryActivity(item.activity().elapsed(), item.activity().activity())
                        : renderer.appendHistoryItem(item.role(), ThreadHistoryDialog.kindText(part.kind()),
                                part.text(), item.rendered());
                anchors.add(new Anchor(row, before, part.offset()));
                if (part.offset() <= jump) {
                    index = i;
                    id = row;
                    line = before;
                }
            }
            renderedItems = anchors;
            transcript.setTopIndex(line);
            web.historyPage(index, id);
        } finally {
            transcript.setRedraw(true);
        }
    }

    private void positionOriginal(int offset) {
        int previous = source.getOffsetAtLine(source.getTopIndex());
        if (previous >= offset) {
            int end = source.getCharCount();
            for (Anchor item : renderedItems) {
                if (item.offset() > offset) {
                    end = item.offset();
                    break;
                }
            }
            // Switching back without leaving this item can retain the more
            // precise raw position rather than rewinding to its heading.
            if (previous < end) return;
        }
        source.setTopIndex(source.getLineAtOffset(offset));
    }

    private int renderedOffset() {
        if (((StackLayout) host.getLayout()).topControl != transcript) {
            long visible = web.firstVisibleRow();
            for (Anchor item : renderedItems) {
                if (item.id() == visible) return item.offset();
            }
            return -1;
        }
        int top = transcript.getTopIndex();
        // StyledText can report the first fully visible line even when the
        // previous line remains partly readable above it.
        if (top > 0 && transcript.getLinePixel(top) > transcript.getTopMargin()) top--;
        int offset = -1;
        for (Anchor item : renderedItems) {
            if (item.line() > top) break;
            offset = item.offset();
        }
        return offset;
    }
}
