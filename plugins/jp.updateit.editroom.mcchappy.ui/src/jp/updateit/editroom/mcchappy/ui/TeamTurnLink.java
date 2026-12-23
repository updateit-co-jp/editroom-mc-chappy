package jp.updateit.editroom.mcchappy.ui;

import java.util.Objects;

/**
 * One finished MULTIPLE worker or advisor turn, linked to the lead turn that asked for it.
 *
 * <p>The child thread is archived when the team ends, so the conversation view needs this
 * permanent link to find the child's reply again later.
 */
record TeamTurnLink(String leadThreadId, String leadTurnId, String childThreadId,
        String childTurnId, boolean advisor, String label) {
    TeamTurnLink {
        Objects.requireNonNull(leadThreadId, "leadThreadId");
        Objects.requireNonNull(childThreadId, "childThreadId");
        Objects.requireNonNull(childTurnId, "childTurnId");
        leadTurnId = leadTurnId == null ? "" : leadTurnId;
        label = label == null ? "" : label.replace('\n', ' ').replace('|', '/');
    }
}
