package jp.updateit.editroom.mcchappy.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Slash commands implemented by the Eclipse client.
 *
 * <p>Codex CLI slash commands are handled by the CLI/TUI client rather than by
 * turn/start. The Eclipse integration therefore advertises only commands that
 * it can execute itself.</p>
 */
final class SlashCommandSupport {
    private static final List<Command> COMMANDS = List.of(
            new Command("help", "/help", "show available slash commands", false),
            new Command("new", "/new", "start a new Codex thread", false),
            new Command("clear", "/clear", "clear the conversation and start a new thread", false),
            new Command("resume", "/resume", "show thread history and select a saved thread", false),
            new Command("history", "/history [show|hide]", "show, hide, or toggle thread history", true),
            new Command("plan", "/plan [instruction]", "switch to Plan mode; optionally send an instruction", true),
            new Command("agent", "/agent [instruction]", "switch to Agent mode; optionally send an instruction", true),
            new Command("multiple", "/multiple [instruction]",
                    "switch to Multiple mode (lead + parallel workers + advisor); optionally send an instruction", true),
            new Command("model", "/model [model-id]", "focus or select the active model", true),
            new Command("effort", "/effort [level]", "focus or select reasoning effort", true),
            new Command("fast", "/fast [on|off|status]", "use Fast (priority) or Standard service tier", true),
            new Command("review", "/review [instructions]", "ask Codex to review the current workspace changes", true),
            new Command("compact", "/compact", "compact this thread's conversation context (existing threads only)", false),
            new Command("fork", "/fork [thread-id]", "fork an idle saved thread without running a new turn", true),
            new Command("fork-at", "/fork-at <last-turn-id>", "fork the current or selected thread after a completed turn", true),
            new Command("archive", "/archive [thread-id]", "archive an idle thread (reversible)", true),
            new Command("unarchive", "/unarchive [thread-id]", "restore an archived thread", true),
            new Command("rename", "/rename <title>", "rename this thread", true),
            new Command("save-settings", "/save-settings", "persist selected model, effort and Fast tier for subsequent turns (experimental)", false),
            new Command("approvals", "/approvals <prompt|no-escalation>", "change subsequent-turn approval prompting without changing the Working Projects sandbox (experimental)", true),
            new Command("init", "/init", "ask Codex to create or improve AGENTS.md", false),
            new Command("diff", "/diff", "focus the files changed by the last completed turn", false),
            new Command("status", "/status", "show connection, model, mode, account, and weekly quota", false),
            new Command("tools", "/tools [test]", "show or directly test the Eclipse IDE tool integration", true),
            new Command("connect", "/connect", "connect or refresh the Codex App Server", false),
            new Command("account", "/account", "open account actions", false),
            new Command("logout", "/logout", "sign out of Codex", false),
            new Command("steer", "/steer <instruction>", "add an instruction to the running turn", true),
            new Command("apply-settings", "/apply-settings", "apply selected model, effort and Fast mode to the running turn (experimental)", false),
            new Command("stop", "/stop", "interrupt the active turn", false));

    private SlashCommandSupport() {
    }

    static List<Command> commands() {
        return COMMANDS;
    }

    static List<Command> suggestions(String text) {
        String query = commandQuery(text);
        if (query == null) {
            return List.of();
        }
        ArrayList<Command> prefix = new ArrayList<>();
        ArrayList<Command> contains = new ArrayList<>();
        for (Command command : COMMANDS) {
            String name = command.name();
            if (name.startsWith(query)) {
                prefix.add(command);
            } else if (!query.isEmpty() && name.contains(query)) {
                contains.add(command);
            }
        }
        prefix.addAll(contains);
        return List.copyOf(prefix);
    }

    static ParsedCommand parse(String text) {
        if (text == null) {
            return null;
        }
        String value = text.trim();
        if (!value.startsWith("/") || value.length() < 2 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            return null;
        }
        int separator = firstWhitespace(value, 1);
        String name = value.substring(1, separator < 0 ? value.length() : separator)
                .toLowerCase(Locale.ROOT);
        String arguments = separator < 0 ? "" : value.substring(separator).trim();
        for (Command command : COMMANDS) {
            if (command.name().equals(name)) {
                return new ParsedCommand(command, arguments, value);
            }
        }
        return null;
    }

    static boolean looksLikeCommand(String text) {
        return text != null && text.stripLeading().startsWith("/");
    }

    private static String commandQuery(String text) {
        if (text == null || !text.startsWith("/") || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
            return null;
        }
        String tail = text.substring(1);
        if (tail.chars().anyMatch(Character::isWhitespace)) {
            return null;
        }
        return tail.toLowerCase(Locale.ROOT);
    }

    private static int firstWhitespace(String value, int start) {
        for (int i = start; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    record Command(String name, String usage, String description, boolean acceptsArguments) {
        Command {
            if (name == null || name.isBlank() || usage == null || usage.isBlank()) {
                throw new IllegalArgumentException("Slash command name and usage must not be blank");
            }
            description = description == null ? "" : description;
        }

        String completion() {
            return "/" + name + (acceptsArguments ? " " : "");
        }
    }

    record ParsedCommand(Command command, String arguments, String originalText) {
        ParsedCommand {
            if (command == null) {
                throw new IllegalArgumentException("command must not be null");
            }
            arguments = arguments == null ? "" : arguments;
            originalText = originalText == null ? "" : originalText;
        }
    }
}
