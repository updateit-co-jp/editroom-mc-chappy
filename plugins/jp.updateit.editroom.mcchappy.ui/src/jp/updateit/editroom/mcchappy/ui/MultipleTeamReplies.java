package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Message;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.Role;
import jp.updateit.editroom.mcchappy.core.ThreadTranscriptFormatter.TurnTranscript;

/**
 * Pure helpers that place MULTIPLE worker and advisor replies into a lead thread's
 * "conversation only" transcript. Kept free of SWT and server calls so they can be tested.
 */
final class MultipleTeamReplies {
    private MultipleTeamReplies() {
    }

    /**
     * The final answers of one child turn, in order. Only answers are kept: child
     * instructions, commands, file changes and activity stay hidden in this view.
     */
    static List<Message> repliesFor(TeamTurnLink link, List<TurnTranscript> childTurns) {
        Objects.requireNonNull(link, "link");
        String header = header(link);
        TurnTranscript turn = null;
        for (TurnTranscript candidate : childTurns == null ? List.<TurnTranscript>of() : childTurns) {
            if (candidate != null && link.childTurnId().equals(candidate.id())) {
                turn = candidate;
                break;
            }
        }
        if (turn == null) {
            return List.of(new Message(Role.ASSISTANT, header + "\n\n_(reply not found in the child thread)_"));
        }
        ArrayList<String> answers = new ArrayList<>();
        for (Message message : turn.conversationMessages()) {
            if (message == null || message.text() == null || message.text().isBlank()) continue;
            if (message.role() == Role.ASSISTANT || message.role() == Role.PLAN) {
                answers.add(message.text());
            }
        }
        if (answers.isEmpty()) {
            return List.of(new Message(Role.ASSISTANT, header + "\n\n_(no reply)_"));
        }
        ArrayList<Message> replies = new ArrayList<>(answers.size());
        replies.add(new Message(Role.ASSISTANT, header + "\n\n" + answers.get(0)));
        for (int index = 1; index < answers.size(); index++) {
            replies.add(new Message(Role.ASSISTANT, answers.get(index)));
        }
        return List.copyOf(replies);
    }

    /** Placeholder when the child thread could not be read, so the rest still loads. */
    static List<Message> unavailable(TeamTurnLink link, String reason) {
        Objects.requireNonNull(link, "link");
        String detail = reason == null || reason.isBlank() ? "unknown error" : reason.strip();
        return List.of(new Message(Role.ASSISTANT,
                header(link) + "\n\n_(could not read this reply: " + detail + ")_"));
    }

    /**
     * Appends each lead turn's replies after that turn's own conversation. A reply whose
     * lead turn is not among {@code turns} is appended to the last turn so it is not lost.
     */
    static List<TurnTranscript> merge(List<TurnTranscript> turns, Map<String, List<Message>> repliesByLeadTurn) {
        List<TurnTranscript> source = turns == null ? List.of() : turns;
        if (repliesByLeadTurn == null || repliesByLeadTurn.isEmpty()) {
            return List.copyOf(source);
        }
        LinkedHashMap<String, List<Message>> remaining = new LinkedHashMap<>(repliesByLeadTurn);
        ArrayList<TurnTranscript> merged = new ArrayList<>(source.size());
        for (TurnTranscript turn : source) {
            if (turn == null) continue;
            List<Message> replies = remaining.remove(turn.id());
            if (replies == null || replies.isEmpty()) {
                merged.add(turn);
                continue;
            }
            ArrayList<Message> conversation = new ArrayList<>(turn.conversationMessages());
            conversation.addAll(replies);
            merged.add(new TurnTranscript(turn.id(), turn.userMessages(), turn.activityMessages(),
                    turn.responseMessages(), conversation));
        }
        if (!merged.isEmpty()) {
            int last = merged.size() - 1;
            TurnTranscript tail = merged.get(last);
            if (tail != null) {
                ArrayList<Message> conversation = new ArrayList<>(tail.conversationMessages());
                for (List<Message> orphan : remaining.values()) {
                    conversation.addAll(orphan);
                }
                if (conversation.size() > tail.conversationMessages().size()) {
                    merged.set(last, new TurnTranscript(tail.id(), tail.userMessages(), tail.activityMessages(),
                            tail.responseMessages(), conversation));
                }
            }
        }
        return List.copyOf(merged);
    }

    private static String header(TeamTurnLink link) {
        String label = link.label().isBlank() ? (link.advisor() ? "Advisor" : "Worker") : link.label();
        return "**" + label.replace("*", "") + "**";
    }
}
