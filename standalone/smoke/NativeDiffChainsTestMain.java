package jp.updateit.editroom.mcchappy.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import jp.updateit.editroom.mcchappy.core.UnifiedDiffApplier;

/** Independent native-diff fixtures, with exact forward/reverse and composed endpoints. */
public final class NativeDiffChainsTestMain {
    private NativeDiffChainsTestMain() { }

    public static void main(String[] args) throws Exception {
        int passed = 0, failed = 0, patches = 0;
        for (String row : Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8)) {
            String[] values = row.split("\t", -1);
            String id = values[0];
            for (int index = 1; index < values.length; index++) {
                values[index] = new String(Base64.getDecoder().decode(values[index]), StandardCharsets.UTF_8);
            }
            try {
                String original = values[1], current = original;
                List<HistoricalFileReview> operations = new ArrayList<>();
                for (int index = 2; index < values.length; index += 2) {
                    String expected = values[index], diff = values[index + 1];
                    if (!expected.equals(UnifiedDiffApplier.apply(current, diff))) throw new AssertionError("forward mismatch");
                    if (!current.equals(UnifiedDiffApplier.reverseApply(expected, diff))) throw new AssertionError("reverse mismatch");
                    HistoricalFileReview recorded = HistoricalFileReview.recorded(diff);
                    if (!recorded.available()) throw new AssertionError("native diff unavailable: " + recorded.note());
                    operations.add(recorded);
                    current = expected;
                    patches++;
                }
                // The final known endpoint anchors sparse edits without reading today's workspace.
                operations.add(new HistoricalFileReview(current, current, true, true, "exact final identity endpoint"));
                HistoricalFileReview combined = TurnReviewComposer.compose(operations);
                if (!combined.available()) throw new AssertionError("valid chain unavailable: " + combined.note());
                if (!combined.fullContent() || !original.equals(combined.before()) || !current.equals(combined.after())) {
                    throw new AssertionError("composed endpoint mismatch (full=" + combined.fullContent() + ")");
                }
                passed++;
            } catch (RuntimeException | AssertionError error) {
                failed++;
                System.out.println("FAIL case=" + id + " " + error);
            }
        }
        System.out.println("NATIVE DIFF CHAINS passed=" + passed + " failed=" + failed + " patches=" + patches);
        if (failed != 0) throw new AssertionError("Native diff chain failures: " + failed);
    }
}
