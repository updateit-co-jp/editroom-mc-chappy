#!/usr/bin/env python3
"""Exercise the production reply loader with controlled read futures."""
from pathlib import Path
import os
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
UI = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui'
extract = runpy.run_path(str(ROOT / 'tools/verify-new-thread-send.py'))['extract']

HARNESS = r"""
package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Message;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.TurnTranscript;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

final class TeamReadHarness {
    record MultipleChildThreadHousekeeping(List<TeamTurnLink> links) {
        List<TeamTurnLink> teamTurnLinks(String id) { return links; }
    }

    static final class CodexUiService {
        final Map<String, Integer> reads = new HashMap<>();
        boolean unavailable = true;

        CompletableFuture<ThreadSnapshot> readThread(String id) {
            reads.merge(id, 1, Integer::sum);
            if (unavailable && "failing".equals(id)) {
                return CompletableFuture.failedFuture(new IllegalStateException("offline test"));
            }
            return CompletableFuture.completedFuture(
                    new ThreadSnapshot(id, "", "", "", "", List.of(), Map.of()));
        }
    }

    static TeamTurnLink link(String leadTurn, String child, String label) {
        return new TeamTurnLink("lead", leadTurn, child, label, false, label);
    }

    public static void main(String[] args) {
        var service = new CodexUiService();
        var housekeeping = new MultipleChildThreadHousekeeping(List.of(
                link("first", "failing", "Worker one"),
                link("first", "other", "Worker two"),
                link("second", "failing", "Worker three"),
                link("second", "other", "Worker four")));
        var result = teamRepliesByLeadTurn(housekeeping, service, "lead");
        require(Map.of("failing", 1, "other", 1).equals(service.reads),
                "one request per thread, even on failure: " + service.reads);
        require(List.copyOf(result.keySet()).equals(List.of("first", "second")), "lead turn order");
        check(result.get("first"), "Worker one", "Worker two");
        check(result.get("second"), "Worker three", "Worker four");
        service.unavailable = false;
        var next = teamRepliesByLeadTurn(housekeeping, service, "lead");
        require(Map.of("failing", 2, "other", 2).equals(service.reads), "fresh read on reopening");
        require(next.values().stream().flatMap(List::stream)
                .allMatch(message -> message.text().contains("reply not found")), "failure does not persist");
        System.out.println("Team reply read coalescing passed");
    }

    static void check(List<Message> messages, String failed, String other) {
        require(messages.size() == 2, "both child replies rendered");
        require(messages.get(0).text().contains(failed) && messages.get(0).text().contains("offline test"),
                "failure retains the correct reply label and reason");
        require(messages.get(1).text().contains(other) && messages.get(1).text().contains("reply not found"),
                "other child still rendered after the failure");
    }

    static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    // VIEW_METHODS
}
"""

view = (UI / 'CodexView.java').read_text(encoding='utf-8')
methods = '\n\n'.join(extract(view, signature) for signature in (
    '    private static Map<String, List<Message>> teamRepliesByLeadTurn(',
    '    private static String safeMessage(',
))
classpath = str(ROOT / '.standalone-build/classes')
with tempfile.TemporaryDirectory(prefix='codex-team-reads-') as tmp:
    java = Path(tmp) / 'TeamReadHarness.java'
    java.write_text(HARNESS.replace('    // VIEW_METHODS', methods), encoding='utf-8')
    subprocess.run(['javac', '--release', '21', '-Xlint:all', '-Werror', '-cp', classpath,
                    '-d', tmp, str(java), str(UI / 'MultipleTeamReplies.java'),
                    str(UI / 'TeamTurnLink.java')], check=True)
    subprocess.run(['java', '-cp', tmp + os.pathsep + classpath,
                    'jp.updateit.editroom.mcchappy.ui.TeamReadHarness'], check=True)
