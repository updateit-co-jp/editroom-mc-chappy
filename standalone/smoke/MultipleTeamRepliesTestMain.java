package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Message;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Role;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.TurnTranscript;

public final class MultipleTeamRepliesTestMain {
    private MultipleTeamRepliesTestMain() {
    }

    public static void main(String[] args) throws Exception {
        TeamTurnLink worker = new TeamTurnLink("lead-thread", "lead-turn-1", "child-a", "child-turn-a", false,
                "Worker: Parse config");
        TeamTurnLink advisor = new TeamTurnLink("lead-thread", "lead-turn-2", "child-b", "child-turn-b", true,
                "Advisor");

        // A child turn with instruction, command, plan and final answer: only answers are kept.
        TurnTranscript childTurn = new TurnTranscript("child-turn-a",
                List.of(new Message(Role.USER, "Instruction from the lead")),
                List.of(new Message(Role.COMMAND, "ls")),
                List.of(new Message(Role.ASSISTANT, "First answer"), new Message(Role.PLAN, "Second answer")),
                List.of(new Message(Role.USER, "Instruction from the lead"),
                        new Message(Role.COMMAND, "ls"),
                        new Message(Role.ASSISTANT, "First answer"),
                        new Message(Role.FILES, "changes"),
                        new Message(Role.PLAN, "Second answer")));
        List<Message> replies = MultipleTeamReplies.repliesFor(worker, List.of(childTurn));
        require(replies.size() == 2, "Worker turn must yield its two answers, got " + replies.size());
        require(replies.stream().allMatch(message -> message.role() == Role.ASSISTANT),
                "Replies must be shown as assistant answers, never as You or activity");
        require(replies.get(0).text().startsWith("**Worker: Parse config**\n\nFirst answer"),
                "The first reply must carry the labelled header");
        require(!replies.get(1).text().contains("**"), "Only the first reply carries the header");
        require(replies.stream().noneMatch(message -> message.text().contains("Instruction from the lead")),
                "The lead's instruction must not appear in the conversation");

        List<Message> missing = MultipleTeamReplies.repliesFor(worker, List.of());
        require(missing.size() == 1 && missing.get(0).text().contains("reply not found"),
                "A missing child turn must produce a visible placeholder");

        List<Message> empty = MultipleTeamReplies.repliesFor(advisor, List.of(new TurnTranscript("child-turn-b",
                List.of(), List.of(), List.of(), List.of())));
        require(empty.size() == 1 && empty.get(0).text().contains("(no reply)"),
                "A turn without a final answer must say so");

        List<Message> failed = MultipleTeamReplies.unavailable(advisor, "thread not found");
        require(failed.size() == 1 && failed.get(0).text().contains("thread not found")
                && failed.get(0).text().contains("**Advisor**"),
                "A failed child read must show a placeholder with the reason");

        // Merge: replies follow their own lead turn; orphans go to the last turn.
        TurnTranscript first = new TurnTranscript("lead-turn-1", List.of(new Message(Role.USER, "q1")),
                List.of(), List.of(new Message(Role.ASSISTANT, "a1")));
        TurnTranscript second = new TurnTranscript("lead-turn-2", List.of(new Message(Role.USER, "q2")),
                List.of(), List.of(new Message(Role.ASSISTANT, "a2")));
        Map<String, List<Message>> byTurn = new LinkedHashMap<>();
        byTurn.put("lead-turn-1", List.of(new Message(Role.ASSISTANT, "reply-1")));
        byTurn.put("gone-turn", List.of(new Message(Role.ASSISTANT, "reply-orphan")));
        List<TurnTranscript> merged = MultipleTeamReplies.merge(List.of(first, second), byTurn);
        require(texts(merged.get(0)).equals(List.of("q1", "a1", "reply-1")),
                "A lead turn's replies must follow its own messages, got " + texts(merged.get(0)));
        require(texts(merged.get(1)).equals(List.of("q2", "a2", "reply-orphan")),
                "A reply whose lead turn is missing must go to the last turn, got " + texts(merged.get(1)));
        require(first.conversationMessages().size() == 2, "Merge must not mutate the input turns");

        List<TurnTranscript> untouched = MultipleTeamReplies.merge(List.of(first), Map.of());
        require(untouched.get(0) == first, "Without replies the turns must pass through unchanged");

        // Ledger: links survive a restart and are returned per lead thread, oldest first.
        Path dir = Files.createTempDirectory("team-links");
        Path file = dir.resolve("links.properties");
        MultipleTeamTranscriptStore store = new MultipleTeamTranscriptStore(file);
        store.put(worker);
        store.put(advisor);
        store.put(new TeamTurnLink("other-lead", "x", "child-c", "child-turn-c", false, "Worker: other"));
        store.put(new TeamTurnLink("lead-thread", "lead-turn-3", "child-d", "child-turn-d", false,
                "Worker: a|b\nc"));
        List<TeamTurnLink> links = new MultipleTeamTranscriptStore(file).linksFor("lead-thread");
        require(links.size() == 3, "Only this lead's links must be returned, got " + links.size());
        require(links.get(0).equals(worker) && links.get(1).equals(advisor),
                "Links must be returned oldest first and survive a restart");
        // Far more links than milliseconds, half of them added after a restart.
        Path busyFile = dir.resolve("busy.properties");
        List<String> added = new java.util.ArrayList<>();
        for (int part = 0; part < 2; part++) {
            MultipleTeamTranscriptStore busy = new MultipleTeamTranscriptStore(busyFile);
            for (int i = 0; i < 100; i++) {
                String turn = "turn-" + part + "-" + i;
                busy.put(new TeamTurnLink("busy-lead", "lead-turn", "child", turn, false, "Worker"));
                added.add(turn);
            }
        }
        require(new MultipleTeamTranscriptStore(busyFile).linksFor("busy-lead").stream()
                .map(TeamTurnLink::childTurnId).toList().equals(added), "Links added together must keep their order");
        require("Worker: a/b c".equals(links.get(2).label()),
                "Separators and newlines in labels must not corrupt the ledger");
        require(new MultipleTeamTranscriptStore(file).linksFor("nobody").isEmpty(),
                "An unknown lead thread must have no links");

        System.out.println("MULTIPLE TEAM REPLY MERGE AND LEDGER TESTS PASSED");
    }

    private static List<String> texts(TurnTranscript turn) {
        ArrayList<String> out = new ArrayList<>();
        for (Message message : turn.conversationMessages()) {
            out.add(message.text());
        }
        return out;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
