package jp.updateit.editroom.mcchappy.ui;

public final class BoundedTextAccumulatorTestMain {
    private BoundedTextAccumulatorTestMain() {
    }

    public static void main(String[] args) {
        BoundedTextAccumulator text = new BoundedTextAccumulator(4_000, 8_000);
        for (int index = 0; index < 100_000; index++) {
            text.append("x");
        }
        require(text.totalLength() == 100_000L, "Total length must track the original stream");
        require(text.retainedLength() == 12_000, "Only the bounded head and tail may be retained");
        require(text.omittedLength() == 88_000L, "Omitted length is incorrect");
        require(text.tailChunkCountForTesting() <= 9,
                "One-character deltas must not create one heap object per token");

        String bounded = text.value("<omitted>");
        require(bounded.length() == 12_000 + "<omitted>".length(),
                "Bounded value has an unexpected size");
        require(text.preview(500).length() == 500, "Preview must honor its limit");

        text.clear();
        text.append("a".repeat(1_000_000));
        require(text.retainedLength() == 12_000, "Large appends must remain bounded");
        require(text.tailChunkCountForTesting() <= 8,
                "Large appends must allocate only bounded tail chunks");
        unicodeBoundaries();
        System.out.println("BOUNDED TEXT ACCUMULATOR TEST PASSED");
    }

    private static void unicodeBoundaries() {
        String rocket = "🚀";
        String suffix = "末".repeat(3_996) + "終" + rocket;
        String original = "日".repeat(1_999) + rocket + "記録".repeat(700) + rocket + suffix;
        String expected = "日".repeat(1_999) + "<omitted>" + suffix;
        for (int size : new int[] {1, 2, 7, 1_024, original.length()}) {
            var text = new BoundedTextAccumulator(2_000, 4_000);
            for (int index = 0; index < original.length(); index += size) {
                text.append(original.substring(index, Math.min(index + size, original.length())));
            }
            require(text.value("<omitted>").equals(expected), "truncated pair boundary, chunk size " + size);
            require(text.headText().equals("日".repeat(1_999)) && text.tailText().equals(suffix),
                    "saved head and tail must not expose unpaired surrogates");
            require(text.omittedLength() == original.length() - 1_999L - suffix.length(),
                    "both skipped UTF-16 halves must be included in the omitted length");
            require(text.retainedLength() <= 6_000 && text.preview(2_000).equals("日".repeat(1_999) + "末"),
                    "Unicode-safe preview must honor the limit");
        }
        var uncut = new BoundedTextAccumulator(4, 1_050);
        uncut.append("ABC" + rocket.charAt(0));
        uncut.append(rocket.charAt(1) + "x".repeat(1_022) + rocket);
        require(uncut.value("<omitted>").equals("ABC" + rocket + "x".repeat(1_022) + rocket),
                "do not discard either half across a delta, head/tail or tail chunk without omission");
        require(uncut.preview(4).equals("ABC") && uncut.preview(5).equals("ABC" + rocket),
                "an independent preview limit must not split a pair");
        var tailOnly = new BoundedTextAccumulator(0, 3);
        tailOnly.append("頭" + rocket + "終端");
        require(tailOnly.value("<omitted>").equals("<omitted>終端"), "tail-only boundary");
        var headOnly = new BoundedTextAccumulator(2, 0);
        headOnly.append("頭" + rocket + "終端");
        require(headOnly.value("<omitted>").equals("頭<omitted>"), "head-only boundary");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
