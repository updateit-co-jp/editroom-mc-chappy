package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/** Collects intermediate turn activity without forcing detail text into SWT widgets. */
final class TurnActivityTracker {
    private static final String WORKING_PLACEHOLDER_KEY = "__working_placeholder__";
    static final int MAX_SUMMARY_SECTIONS = 256;
    private static final int MAX_DETAIL_SECTIONS = 24;
    private static final int SECTION_HEAD_CHARS = 1_000;
    private static final int SECTION_TAIL_CHARS = 3_000;
    private static final int DETAILS_HEAD_CHARS = 4_000;
    private static final int DETAILS_TAIL_CHARS = 8_000;
    private static final int SUMMARY_CHARS = 180;

    private final LinkedHashMap<String, Section> sections = new LinkedHashMap<>();
    private int eventSequence;
    private long revision;

    synchronized void clear() {
        sections.clear();
        eventSequence = 0;
        revision++;
    }

    synchronized void ensureWorkingPlaceholder(String label, String summary) {
        if (!sections.isEmpty()) {
            return;
        }
        Section placeholder = new Section(safeLabel(label));
        placeholder.reset(false, false, summary, "");
        sections.put(WORKING_PLACEHOLDER_KEY, placeholder);
        revision++;
    }

    synchronized void begin(String id, String label, String initialText) {
        if (!isMeaningful(initialText)) {
            return;
        }
        Section section = section(sectionKey(id), label);
        section.reset(false, false, null, initialText);
        revision++;
    }

    synchronized void append(String id, String label, String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        // Creating a new section removes the working row and may evict history.
        // Check the initial fragment first, but preserve spacing in an active stream.
        String key = sectionKey(id);
        Section existing = sections.get(key);
        if ((existing == null || !existing.hasText()) && !isMeaningful(delta)) {
            return;
        }
        Section section = section(key, label);
        section.completed = false;
        section.ensureText().append(delta);
        revision++;
        pruneDetails();
    }

    synchronized void replace(String id, String label, String value) {
        String key = sectionKey(id);
        Section section = sections.get(key);
        if (section == null && !isMeaningful(value)) {
            return;
        }
        if (section == null) {
            section = section(key, label);
        }
        section.reset(false, false, null, value);
        revision++;
    }

    synchronized void complete(String id, String label, String value) {
        String key = sectionKey(id);
        Section section = sections.get(key);
        if (section == null && !isMeaningful(value)) {
            return;
        }
        if (section == null) {
            section = section(key, label);
        }
        if (isMeaningful(value)) {
            section.reset(true, false, null, value);
        } else {
            section.completed = true;
            section.event = false;
        }
        revision++;
        pruneDetails();
    }

    synchronized void replaceWithSummary(String id, String label, String summary, String detail) {
        if (!isMeaningful(summary) && !isMeaningful(detail)) {
            return;
        }
        Section section = section(sectionKey(id), label);
        section.reset(false, false, summary, detail);
        revision++;
    }

    synchronized void completeWithSummary(String id, String label, String summary, String detail) {
        if (!isMeaningful(summary) && !isMeaningful(detail)) {
            return;
        }
        Section section = section(sectionKey(id), label);
        section.reset(true, false, summary, detail);
        revision++;
        pruneDetails();
    }

    synchronized void event(String label, String value) {
        if (!isMeaningful(value)) {
            return;
        }
        Section section = section("event:" + eventSequence++, label);
        section.reset(true, true, null, value);
        revision++;
        pruneDetails();
    }

    /** A transient progress indicator is not an operation in the settled card. */
    synchronized void settle() {
        if (sections.remove(WORKING_PLACEHOLDER_KEY) != null) revision++;
        Section status = sections.get("transport:status");
        if (status != null && "Codex is working".equals(status.detail())) {
            sections.remove("transport:status");
            revision++;
        }
    }

    synchronized boolean isEmpty() {
        return sections.values().stream().allMatch(Section::isBlank);
    }

    /**
     * Returns compact operation rows only. The snapshot may contain the full summary
     * history, while detail bodies remain bounded separately and are fetched only when
     * a user expands a row.
     */
    synchronized Snapshot snapshot() {
        ArrayList<SectionSummary> summaries = new ArrayList<>(sections.size());
        for (Map.Entry<String, Section> entry : sections.entrySet()) {
            Section section = entry.getValue();
            String summary = section.summary();
            if (summary.isBlank()) {
                continue;
            }
            summaries.add(new SectionSummary(
                    entry.getKey(),
                    section.label,
                    summary,
                    section.completed,
                    section.event || "transport:status".equals(entry.getKey()),
                    section.hasDetails(summary)));
        }
        return new Snapshot(revision, List.copyOf(summaries));
    }

    /** Returns one bounded detail body only when its operation row is expanded. */
    synchronized String detail(String id) {
        Section section = sections.get(sectionKey(id));
        return section == null ? "" : section.detail();
    }

    /**
     * Captures section references at turn completion. Detail strings stay lazy and are
     * materialized later only when an old operation row is expanded.
     */
    synchronized Function<String, String> detailProviderSnapshot() {
        Map<String, Section> captured = Map.copyOf(sections);
        return id -> {
            Section section = captured.get(sectionKey(id));
            return section == null ? "" : section.detail();
        };
    }

    /** Exactly the bounded, visible rows of a settled ActivityBlock. Never retain
     * the working placeholder, raw protocol objects or the transcript body. */
    Archive archive() { return archive(true); }

    synchronized Archive archive(boolean settled) {
        List<SectionSummary> rows = new ArrayList<>();
        Map<String, String> details = new LinkedHashMap<>();
        for (SectionSummary row : snapshot().sections()) {
            if (WORKING_PLACEHOLDER_KEY.equals(row.id())) continue;
            String body = row.hasDetails() ? detail(row.id()) : "";
            if (!body.isBlank()) details.put(row.id(), body);
            rows.add(new SectionSummary(row.id(), row.label(), row.summary(),
                    settled || row.completed(), row.event(), !body.isBlank()));
        }
        return new Archive(new Snapshot(revision, rows), details);
    }

    record Archive(Snapshot snapshot, Map<String, String> details) {
        Archive {
            details = Map.copyOf(details);
        }
    }

    /** Legacy aggregate used by smoke tests and old history conversion paths. */
    synchronized String details() {
        BoundedText out = new BoundedText(DETAILS_HEAD_CHARS, DETAILS_TAIL_CHARS);
        boolean appended = false;
        for (Section section : sections.values()) {
            String value = section.detail();
            if (value.isBlank()) {
                continue;
            }
            if (appended) {
                out.append("\n\n");
            }
            out.append("**" + section.label + "**\n");
            out.append(value);
            appended = true;
        }
        return out.value();
    }

    private Section section(String key, String label) {
        if (!WORKING_PLACEHOLDER_KEY.equals(key)) {
            sections.remove(WORKING_PLACEHOLDER_KEY);
        }
        Section existing = sections.get(key);
        if (existing != null) {
            existing.label = safeLabel(label);
            return existing;
        }
        while (sections.size() >= MAX_SUMMARY_SECTIONS) {
            String oldest = sections.keySet().iterator().next();
            sections.remove(oldest);
        }
        Section created = new Section(safeLabel(label));
        sections.put(key, created);
        pruneDetails();
        return created;
    }

    private void pruneDetails() {
        int retained = 0;
        List<Section> values = new ArrayList<>(sections.values());
        for (int index = values.size() - 1; index >= 0; index--) {
            Section section = values.get(index);
            if (!section.completed || !section.hasText()) {
                continue;
            }
            retained++;
            if (retained > MAX_DETAIL_SECTIONS) {
                section.releaseDetails();
            }
        }
    }

    private static String summarize(String detail) {
        if (!isMeaningful(detail)) {
            return "";
        }
        String normalizedLineBreaks = detail.replace('\r', '\n');
        for (String line : normalizedLineBreaks.split("\\n", -1)) {
            String candidate = cleanSummaryCandidate(line);
            if (!isMeaningful(candidate)) {
                continue;
            }
            return truncateSummary(candidate);
        }
        String normalized = cleanSummaryCandidate(normalizeWhitespace(detail));
        return isMeaningful(normalized) ? truncateSummary(normalized) : "";
    }

    private static String cleanSummaryCandidate(String value) {
        String candidate = normalizeWhitespace(value);
        while (candidate.startsWith("**") && candidate.endsWith("**") && candidate.length() > 4) {
            candidate = candidate.substring(2, candidate.length() - 2).strip();
        }
        while (candidate.startsWith("- ") || candidate.startsWith("* ")
                || candidate.startsWith("• ") || candidate.startsWith("✓ ")
                || candidate.startsWith("… ")) {
            candidate = candidate.substring(2).stripLeading();
        }
        while (candidate.startsWith("[]") || candidate.startsWith("{}")) {
            candidate = candidate.substring(2).stripLeading();
        }
        return candidate;
    }

    private static String truncateSummary(String value) {
        if (value.length() <= SUMMARY_CHARS) {
            return value;
        }
        return value.substring(0, SUMMARY_CHARS - 1).stripTrailing() + "…";
    }

    private static boolean isMeaningful(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String normalized = normalizeWhitespace(value).toLowerCase(Locale.ROOT);
        return !normalized.isEmpty()
                && !"[]".equals(normalized)
                && !"[ ]".equals(normalized)
                && !"{}".equals(normalized)
                && !"{ }".equals(normalized)
                && !"()".equals(normalized)
                && !"null".equals(normalized)
                && !"\"null\"".equals(normalized)
                && !"\"\"".equals(normalized)
                && !"''".equals(normalized);
    }

    private static String normalizeWhitespace(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        StringBuilder normalized = new StringBuilder(Math.min(value.length(), SUMMARY_CHARS * 2));
        boolean pendingSpace = false;
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (Character.isWhitespace(current)) {
                pendingSpace = normalized.length() > 0;
                continue;
            }
            if (pendingSpace) {
                normalized.append(' ');
                pendingSpace = false;
            }
            normalized.append(current);
            if (normalized.length() >= SUMMARY_CHARS * 2) {
                break;
            }
        }
        return normalized.toString().strip();
    }

    private static String sectionKey(String id) {
        return id == null || id.isBlank() ? "anonymous" : id;
    }

    private static String safeLabel(String label) {
        return label == null || label.isBlank() ? "Activity" : label.strip();
    }

    record Snapshot(long revision, List<SectionSummary> sections) {
        Snapshot {
            sections = sections == null ? List.of() : List.copyOf(sections);
        }

        int operationCount() {
            int count = 0;
            for (SectionSummary row : sections) if (row.operation()) count++;
            return count;
        }

        static Snapshot empty() {
            return new Snapshot(0L, List.of());
        }
    }

    record SectionSummary(String id, String label, String summary,
            boolean completed, boolean event, boolean hasDetails) {
        boolean operation() { return !event && !WORKING_PLACEHOLDER_KEY.equals(id); }

        SectionSummary {
            id = sectionKey(id);
            label = safeLabel(label);
            summary = summary == null ? "" : summary.strip();
        }
    }

    private static final class Section {
        private String label;
        private boolean completed;
        private boolean event;
        private String summaryOverride = "";
        private String frozenSummary = "";
        private BoundedText text = new BoundedText(SECTION_HEAD_CHARS, SECTION_TAIL_CHARS);

        private Section(String label) {
            this.label = label;
        }

        private void reset(boolean completed, boolean event, String summary, String detail) {
            this.completed = completed;
            this.event = event;
            this.summaryOverride = isMeaningful(summary) ? truncateSummary(cleanSummaryCandidate(summary)) : "";
            this.frozenSummary = "";
            this.text = new BoundedText(SECTION_HEAD_CHARS, SECTION_TAIL_CHARS);
            if (isMeaningful(detail)) {
                text.append(detail);
            }
        }

        private BoundedText ensureText() {
            if (text == null) {
                text = new BoundedText(SECTION_HEAD_CHARS, SECTION_TAIL_CHARS);
            }
            return text;
        }

        private String summary() {
            if (!summaryOverride.isBlank()) {
                return summaryOverride;
            }
            if (!frozenSummary.isBlank()) {
                return frozenSummary;
            }
            return text == null ? "" : summarize(text.preview(SUMMARY_CHARS * 3));
        }

        private String detail() {
            return text == null ? "" : text.value().strip();
        }

        private boolean hasDetails(String summary) {
            return text != null && text.hasAdditionalDetails(summary);
        }

        private boolean hasText() {
            return text != null && !text.isBlank();
        }

        private boolean isBlank() {
            return summary().isBlank();
        }

        private void releaseDetails() {
            if (text == null) {
                return;
            }
            if (frozenSummary.isBlank()) {
                frozenSummary = summary();
            }
            text = null;
        }
    }

    private static final class BoundedText {
        private final BoundedTextAccumulator text;
        private boolean containsLineBreak;
        private boolean hasNonWhitespace;

        private BoundedText(int headLimit, int tailLimit) {
            text = new BoundedTextAccumulator(headLimit, tailLimit);
        }

        private void append(String value) {
            if (value == null || value.isEmpty()) {
                return;
            }
            containsLineBreak |= value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0;
            if (!hasNonWhitespace) {
                for (int index = 0; index < value.length(); index++) {
                    if (!Character.isWhitespace(value.charAt(index))) {
                        hasNonWhitespace = true;
                        break;
                    }
                }
            }
            text.append(value);
        }

        private String value() {
            long omitted = text.omittedLength();
            String marker = omitted <= 0L
                    ? ""
                    : "\n\n... " + omitted + " characters omitted ...\n\n";
            return text.value(marker);
        }

        private String preview(int limit) {
            return text.preview(limit);
        }

        private boolean hasAdditionalDetails(String summary) {
            if (!hasNonWhitespace) {
                return false;
            }
            String compactSummary = normalizeWhitespace(summary);
            String compactDetail = normalizeWhitespace(preview(SUMMARY_CHARS * 3));
            return containsLineBreak
                    || text.omittedLength() > 0L
                    || !compactDetail.equals(compactSummary);
        }

        private boolean isBlank() {
            return !hasNonWhitespace;
        }
    }
}
