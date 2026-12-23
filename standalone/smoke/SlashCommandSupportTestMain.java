package jp.updateit.editroom.mcchappy.ui;

import java.util.List;

public final class SlashCommandSupportTestMain {
    private SlashCommandSupportTestMain() {
    }

    public static void main(String[] args) {
        List<SlashCommandSupport.Command> all = SlashCommandSupport.suggestions("/");
        require(all.size() >= 16, "typing / must show the command catalog");
        require("help".equals(all.get(0).name()), "command presentation order must be stable");

        List<SlashCommandSupport.Command> plan = SlashCommandSupport.suggestions("/pl");
        require(!plan.isEmpty() && "plan".equals(plan.get(0).name()),
                "prefix results must rank ahead of substring matches");
        require(SlashCommandSupport.suggestions("/plan ").isEmpty(),
                "suggestions must close after the command token is completed");
        require(SlashCommandSupport.suggestions("not a command").isEmpty(),
                "normal prompts must not open the command menu");

        SlashCommandSupport.ParsedCommand parsed = SlashCommandSupport.parse(" /PLAN inspect this ");
        require(parsed != null, "case-insensitive command parsing failed");
        require("plan".equals(parsed.command().name()), "wrong command parsed");
        require("inspect this".equals(parsed.arguments()), "inline command arguments were lost");
        require("/plan ".equals(parsed.command().completion()), "argument command completion is wrong");

        SlashCommandSupport.ParsedCommand newThread = SlashCommandSupport.parse("/new");
        require(newThread != null && "/new".equals(newThread.command().completion()),
                "non-argument command completion is wrong");
        require(SlashCommandSupport.parse("/does-not-exist") == null, "unknown command must not parse");
        require(SlashCommandSupport.parse("/status\nextra") == null, "multiline slash input must not parse");
        require(SlashCommandSupport.looksLikeCommand("  /unknown"), "unknown slash input must be detectable");

        SlashCommandSupport.ParsedCommand tools = SlashCommandSupport.parse("/tools test");
        require(tools != null && "tools".equals(tools.command().name()), "/tools command must parse");
        require("test".equals(tools.arguments()), "/tools test argument was lost");
        require(SlashCommandSupport.suggestions("/too").stream().anyMatch(command -> "tools".equals(command.name())),
                "/tools must appear in slash suggestions");

        SlashCommandSupport.ParsedCommand fast = SlashCommandSupport.parse("/fast on");
        require(fast != null && "fast".equals(fast.command().name()), "/fast command must parse");
        require("on".equals(fast.arguments()), "/fast on argument was lost");
        require(SlashCommandSupport.suggestions("/fa").stream().anyMatch(command -> "fast".equals(command.name())),
                "/fast must appear in slash suggestions");

        var compact = SlashCommandSupport.parse("/compact");
        require(compact != null && "compact".equals(compact.command().name())
                        && !compact.command().acceptsArguments(),
                "Manual compaction must be a standalone slash command");
        require(SlashCommandSupport.suggestions("/comp").stream().anyMatch(
                        option -> "compact".equals(option.name())),
                "Compaction must appear in slash suggestions");

        var update = SlashCommandSupport.parse("/apply-settings");
        require(update != null && "apply-settings".equals(update.command().name()),
                "explicit experimental live settings command must be available");
        require(SlashCommandSupport.suggestions("/apply").stream().anyMatch(
                        option -> "apply-settings".equals(option.name())),
                "live turn settings command must appear in suggestions");

        for (String command : List.of("fork", "archive", "unarchive", "rename", "save-settings", "approvals")) {
            require(SlashCommandSupport.parse("/" + command) != null,
                    "Missing saved-thread slash command: /" + command);
        }
        var forkAt = SlashCommandSupport.parse("/fork-at turn_123");
        require(forkAt != null && "turn_123".equals(forkAt.arguments())
                        && forkAt.command().acceptsArguments(),
                "explicit turn branching command must accept a target turn ID");
        var approvals = SlashCommandSupport.parse("/approvals no-escalation");
        require(approvals != null && "no-escalation".equals(approvals.arguments()),
                "approval policy slash command must preserve requested mode");
        require(SlashCommandSupport.suggestions("/app").stream().anyMatch(
                        option -> "approvals".equals(option.name())),
                "approval command must be discoverable");
        var rename = SlashCommandSupport.parse("/rename Example branch");
        require(rename != null && "Example branch".equals(rename.arguments()),
                "thread title must be passed intact to the handler");
        require(SlashCommandSupport.suggestions("/arc").stream().anyMatch(
                        option -> "archive".equals(option.name())),
                "archive action must be discoverable");

        System.out.println("SLASH COMMAND SUPPORT PASSED");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
