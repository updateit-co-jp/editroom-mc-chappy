package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.ThreadSession;
import jp.updateit.editroom.mcchappy.core.WorkspaceEditTools;
import jp.updateit.editroom.mcchappy.core.WorkspaceReadTools;
import jp.updateit.editroom.mcchappy.core.dto.generated.ProtocolDtos.ThreadSnapshot;

/** Deterministic MULTIPLE-mode tests with fake App Server workers (no Codex process). */
public final class MultipleAgentCoordinatorTestMain {
    private static Path cwd;
    private static ProjectScope scope;

    private MultipleAgentCoordinatorTestMain() { }

    public static void main(String[] args) throws Exception {
        cwd = Files.createTempDirectory("codex-multiple").toRealPath();
        Files.createDirectories(cwd.resolve("proj/src/a"));
        Files.createDirectories(cwd.resolve("proj/src/b"));
        scope = new ProjectScope(cwd, List.of(new ProjectScope.ProjectRoot("proj", cwd.resolve("proj"))), true);
        settingsResolveAndValidate();
        agentModeMapping();
        workerLimitIsSeparateAndEnforced();
        rolesUseConfiguredModelsAndToolsets();
        overlappingPathsAreSerialized();
        failedDependencyHoldsAndRetryRequeues();
        outOfScopeChangeStopsWorker();
        editGuardRejectsOutsidePaths();
        linkedProjectPathsResolveLikeEditTool();
        workersCannotDelegate();
        messageAndCancel();
        awaitDeliversResultsAndAdvice();
        advisorFailureHoldsDelegation();
        leadStopStopsTeam();
        poolIsSharedAcrossTeams();
        childThreadsAreNamedAndArchivedAfterTeamEnds();
        childThreadHousekeepingArchivesAndSweeps();
        System.out.println("MULTIPLE AGENT COORDINATOR TEST PASSED");
    }

    // ------------------------------------------------------------------ tests

    private static void settingsResolveAndValidate() {
        MultipleAgentSettings inherit = MultipleAgentSettings.defaults();
        require(inherit.maxWorkers() == 3, "default worker limit must be 3");
        require(inherit.worker("lead-model", "high").equals(new MultipleAgentSettings.Resolved("lead-model", "high")),
                "inherited worker must use the lead model and effort");
        MultipleAgentSettings explicit = new MultipleAgentSettings(40, "small", "@parent", "big", "low");
        require(explicit.maxWorkers() == 16, "worker limit must be clamped to 16");
        require(explicit.worker("lead", "high").equals(new MultipleAgentSettings.Resolved("small", null)),
                "an explicit different model must not inherit an unsupported lead effort");
        require(explicit.advisor("lead", "high").equals(new MultipleAgentSettings.Resolved("big", "low")),
                "advisor model and effort must be independent");
        require(new MultipleAgentSettings(0, "", "", "", "").maxWorkers() == 3, "invalid limit uses default");
        require(explicit.validate(List.of("small", "big"), Map.of("big", List.of("low", "high"))) == null,
                "available models must validate");
        require(explicit.validate(List.of("big"), Map.of()) != null, "an unavailable explicit model is an error");
        require(new MultipleAgentSettings(3, "", "@parent", "big", "xhigh")
                .validate(List.of("big"), Map.of("big", List.of("low"))) != null,
                "an unsupported explicit effort is an error");
        require(explicit.validate(List.of(), Map.of()) == null, "an unloaded list defers to the App Server");
        String lead = scope.augment(TeamPrompts.leadInstruction("USER REQUEST", inherit,
                inherit.worker("m", null), inherit.advisor("m", null), "previous answer"));
        require("USER REQUEST".equals(ProjectScope.stripInstructions(lead)),
                "reopened MULTIPLE threads must show only the user's request");
    }

    private static void agentModeMapping() {
        require("default".equals(AgentMode.MULTIPLE.appServerMode()), "MULTIPLE must send default mode");
        require("plan".equals(AgentMode.PLAN.appServerMode()), "PLAN must send plan mode");
        require(AgentMode.AGENT.next() == AgentMode.MULTIPLE && AgentMode.PLAN.next() == AgentMode.AGENT,
                "Shift+Tab must cycle all modes");
        require("item/localTeamEvent".equals(MultipleAgentCoordinator.TEAM_EVENT),
                "CodexView renders the team event by this literal name");
        require(AgentMode.fromIndex(1) == AgentMode.MULTIPLE && AgentMode.fromIndex(9) == AgentMode.AGENT,
                "combo index mapping");
    }

    private static void workerLimitIsSeparateAndEnforced() {
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(2, "", "@parent", "", "@parent"));
        // The lead uses the ordinary slot; normal limit 3 still admits two ordinary turns.
        require(h.manager.runningCount() == 1, "the lead must use one ordinary parallel slot");
        Object result = h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(
                task("a", "proj/src/a"), task("b", "proj/src/b"), task("c", "proj/src/c"),
                task("d", "proj/src/d"))));
        require(text(result).contains("T1") && text(result).contains("T4"), "submit returns IDs immediately");
        require(h.workers(Role.WORKER).size() == 2, "only maxWorkers workers may run");
        require(h.manager.teams().runningWorkers() == 2, "pool must count running workers");
        require(h.manager.runningCount() == 1, "workers must not consume ordinary parallel slots");
        h.workers(Role.WORKER).get(0).complete("done a");
        require(h.workers(Role.WORKER).size() == 3, "a freed slot must start the next queued task");
        require(h.manager.teams().runningWorkers() == 2, "slot accounting after completion");
        h.close();
    }

    private static void rolesUseConfiguredModelsAndToolsets() {
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(3, "worker-m", "low", "advisor-m", "high"));
        h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("a", "proj/src/a"),
                Map.of("title", "investigate", "instructions", "read only", "readOnly", true))));
        FakeWorker lw = h.workerFor(lead);
        require("lead-m".equals(lw.lastModel) && "medium".equals(lw.lastEffort), "lead keeps the View model");
        FakeWorker editor = h.workers(Role.WORKER).get(0);
        require("worker-m".equals(editor.lastModel) && "low".equals(editor.lastEffort), "worker model/effort");
        require(!hasNamespace(editor.tools, TeamTools.NAMESPACE), "workers never receive codex_team tools");
        require(hasNamespace(editor.tools, WorkspaceEditTools.NAMESPACE), "editing workers keep edit tools");
        require(editor.scope.projects().equals(scope.projects()), "editing workers keep writable projects");
        FakeWorker reader = h.workers(Role.WORKER).get(1);
        require(reader.scope.projects().isEmpty() && !hasNamespace(reader.tools, WorkspaceEditTools.NAMESPACE),
                "read-only tasks must be read-only by construction");
        FakeWorker advisor = h.workers(Role.ADVISOR).get(0);
        require("advisor-m".equals(advisor.lastModel) && "high".equals(advisor.lastEffort), "advisor model/effort");
        require(advisor.scope.projects().isEmpty(), "advisor process must have no writable project");
        require(advisor.tools.size() == WorkspaceReadTools.definitions().size()
                && hasNamespace(advisor.tools, WorkspaceReadTools.NAMESPACE), "advisor gets read tools only");
        require(editor.lastText.contains("proj/src/a") && editor.lastText.contains("WORKER"),
                "worker prompt must contain its scope");
        h.close();
    }

    private static void overlappingPathsAreSerialized() {
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(3, "", "@parent", "", "@parent"));
        h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(
                task("outer", "proj/src"), task("inner", "proj/src/a"),
                Map.of("title", "unscoped", "instructions", "x"),
                Map.of("title", "reader", "instructions", "x", "readOnly", true))));
        List<FakeWorker> running = h.workers(Role.WORKER);
        require(running.size() == 2, "overlapping and unscoped editing tasks must wait; read-only runs");
        require(running.get(0).lastText.contains("Your task: outer") && running.get(1).lastText.contains("Your task: reader"),
                "the outer and reader tasks run first");
        running.get(0).complete("outer done");
        require(h.workers(Role.WORKER).size() == 3 && h.workers(Role.WORKER).get(2).lastText.contains("Your task: inner"),
                "the overlapping task starts after the first finishes");
        h.workers(Role.WORKER).get(2).complete("inner done");
        require(h.workers(Role.WORKER).size() == 4 && h.workers(Role.WORKER).get(3).lastText.contains("Your task: unscoped"),
                "an unscoped editing task runs alone");
        h.close();
    }

    private static void failedDependencyHoldsAndRetryRequeues() {
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(3, "", "@parent", "", "@parent"));
        h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(
                Map.of("key", "base", "title", "base", "instructions", "x", "paths", List.of("proj/src/a")),
                Map.of("title", "next", "instructions", "y", "paths", List.of("proj/src/b"), "dependsOn", List.of("base")),
                task("independent", "proj/src/c"))));
        require(h.workers(Role.WORKER).size() == 2, "a dependent waits; the independent task runs");
        h.workers(Role.WORKER).get(0).fail("compile error");
        String status = text(h.tool(lead, TeamTools.GET_TASKS, Map.of()));
        require(status.contains("T1 [FAILED]") && status.contains("T2 [HELD]") && status.contains("T3 [RUNNING]"),
                "a failed dependency holds its dependents without affecting independent tasks: " + status);
        require(text(h.tool(lead, TeamTools.RETRY_TASK, Map.of("taskId", "T1"))).contains("queued again"),
                "explicit retry");
        require(h.workers(Role.WORKER).size() == 3, "retry starts a fresh worker");
        h.workers(Role.WORKER).get(2).complete("base ok");
        require(h.workers(Role.WORKER).size() == 4 && h.workers(Role.WORKER).get(3).lastText.contains("Your task: next"),
                "held dependents are requeued after the retried dependency completes");
        h.close();
    }

    private static void outOfScopeChangeStopsWorker() {
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(3, "", "@parent", "", "@parent"));
        h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("a", "proj/src/a"))));
        FakeWorker worker = h.workers(Role.WORKER).get(0);
        worker.emit("item/started", Map.of("threadId", worker.id, "turnId", "turn-1", "item", Map.of(
                "id", "f1", "type", "fileChange", "changes",
                List.of(Map.of("path", cwd.resolve("proj/src/b/X.java").toString())))));
        require(worker.interruptCalls == 1, "an out-of-scope change must stop the worker");
        Object early = h.tool(lead, TeamTools.RETRY_TASK, Map.of("taskId", "T1"));
        require(!JsonValues.booleanValue(JsonValues.object(early).get("success"))
                && h.manager.teams().runningWorkers() == 1,
                "a conflicted task cannot be retried until its stopped worker has ended");
        worker.emit("turn/completed", Map.of("threadId", worker.id,
                "turn", Map.of("id", "turn-1", "status", "interrupted")));
        String status = text(h.tool(lead, TeamTools.GET_TASKS, Map.of()));
        require(status.contains("T1 [CONFLICT]") && status.contains("outside"), "conflict is reported: " + status);
        require(h.manager.teams().runningWorkers() == 0, "the slot is released exactly once");
        h.tool(lead, TeamTools.RETRY_TASK, Map.of("taskId", "T1"));
        require(h.manager.teams().runningWorkers() == 1, "retry reacquires exactly one slot");
        h.workers(Role.WORKER).get(1).complete("fixed");
        require(h.manager.teams().runningWorkers() == 0, "no slot leaks after conflict + retry");
        h.close();
    }

    private static void editGuardRejectsOutsidePaths() {
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(3, "", "@parent", "", "@parent"));
        h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("a", "proj/src/a"))));
        FakeWorker worker = h.workers(Role.WORKER).get(0);
        Object allowed = h.manager.teams().editGuard(h.runOf(worker), new ServerRequest(6, "item/tool/call", Map.of(
                "namespace", WorkspaceEditTools.NAMESPACE, "tool", "edit_file",
                "arguments", Map.of("path", "proj/src/a/Z.java"))));
        require(allowed == null, "a project-relative path inside the scope is allowed");
        Object rejected = worker.request(new ServerRequest(7, "item/tool/call", Map.of(
                "namespace", WorkspaceEditTools.NAMESPACE, "tool", "edit_file",
                "arguments", Map.of("path", "proj/src/b/Y.java", "edits", List.of())))).join();
        require(!JsonValues.booleanValue(JsonValues.object(rejected).get("success"))
                && text(rejected).contains("outside"), "eclipse_edit outside the task scope must be rejected");
        h.close();
    }

    private static void linkedProjectPathsResolveLikeEditTool() throws Exception {
        Path outside = Files.createTempDirectory("codex-linked").toRealPath();
        Files.createDirectories(outside.resolve("src"));
        ProjectScope linked = new ProjectScope(cwd, List.of(new ProjectScope.ProjectRoot("linked", outside)), true);
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(3, "", "@parent", "", "@parent"), linked);
        Object result = h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("l", "linked/src"))));
        require(JsonValues.booleanValue(JsonValues.object(result).get("success")),
                "a linked project outside the workspace is addressed by its project name: " + text(result));
        CodexTurnCoordinator.Run worker = h.runOf(h.workers(Role.WORKER).get(0));
        require(h.manager.teams().editGuard(worker, new ServerRequest(1, "item/tool/call", Map.of(
                "namespace", WorkspaceEditTools.NAMESPACE, "tool", "edit_file",
                "arguments", Map.of("path", "linked/src/A.java")))) == null, "linked in-scope edits are allowed");
        h.close();
    }

        private static void workersCannotDelegate() {
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(3, "", "@parent", "", "@parent"));
        h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("a", "proj/src/a"))));
        FakeWorker worker = h.workers(Role.WORKER).get(0);
        Object result = worker.request(teamCall(TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("x", "proj"))))).join();
        require(!JsonValues.booleanValue(JsonValues.object(result).get("success")), "workers cannot re-delegate");
        CodexTurnCoordinator primary = h.manager;
        CodexTurnCoordinator.Run normal = primary.submit(new CodexTurnCoordinator.Submission(null, "n", "n", "n",
                cwd, scope, "m", null, "default", null, "sig", List.of(), List.of()), 3);
        primary.start(normal);
        Object normalResult = h.workerFor(normal).request(teamCall(TeamTools.GET_TASKS, Map.of())).join();
        require(!JsonValues.booleanValue(JsonValues.object(normalResult).get("success")),
                "ordinary Agent turns never own a team");
        h.close();
    }

    private static void messageAndCancel() {
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(3, "", "@parent", "", "@parent"));
        h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(
                Map.of("key", "a", "title", "a", "instructions", "x", "paths", List.of("proj/src/a")),
                Map.of("title", "b", "instructions", "y", "paths", List.of("proj/src/b"), "dependsOn", List.of("a")))));
        FakeWorker worker = h.workers(Role.WORKER).get(0);
        require(text(h.tool(lead, TeamTools.SEND_TASK_MESSAGE, Map.of("taskId", "T1", "message", "also log")))
                .contains("Delivered") && worker.steerCalls == 1, "a running worker is steered");
        require(text(h.tool(lead, TeamTools.SEND_TASK_MESSAGE, Map.of("taskId", "T2", "message", "use JUnit 5")))
                .contains("Appended"), "a queued task gets the message appended");
        h.tool(lead, TeamTools.CANCEL_TASK, Map.of("taskId", "T1"));
        require(worker.interruptCalls == 1, "cancel stops the running worker");
        worker.emit("turn/completed", Map.of("threadId", worker.id, "turn", Map.of("id", "turn-1", "status", "interrupted")));
        String status = text(h.tool(lead, TeamTools.GET_TASKS, Map.of()));
        require(status.contains("T1 [CANCELLED]") && status.contains("T2 [HELD]"), "cancel holds dependents: " + status);
        h.tool(lead, TeamTools.RETRY_TASK, Map.of("taskId", "T1"));
        h.workers(Role.WORKER).get(1).complete("a ok");
        require(h.workers(Role.WORKER).get(2).lastText.contains("use JUnit 5"),
                "the appended instruction reaches the worker when it starts");
        h.close();
    }

    private static void awaitDeliversResultsAndAdvice() throws Exception {
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(3, "", "@parent", "", "@parent"));
        CompletableFuture<Object> advice = h.toolAsync(lead, TeamTools.REQUEST_ADVICE,
                Map.of("kind", "plan", "note", "split into a and b"));
        FakeWorker advisor = h.workers(Role.ADVISOR).get(0);
        require(advisor.lastText.contains("split into a and b"), "plan note reaches the advisor");
        require(!advice.isDone(), "request_advice waits for the advisor");
        advisor.complete("Looks fine; add tests to b.");
        require(text(advice.get(1, TimeUnit.SECONDS)).contains("add tests to b"), "advice is returned");
        h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("a", "proj/src/a"))));
        require(h.workers(Role.ADVISOR).size() == 1, "no automatic plan review after an explicit one");
        CompletableFuture<Object> waiting = h.toolAsync(lead, TeamTools.AWAIT_TASKS, Map.of("timeoutSeconds", 30));
        require(!waiting.isDone(), "await blocks while the task runs");
        h.workers(Role.WORKER).get(0).complete("Changes: A.java\nVerification: ok\nConcerns: none");
        String report = text(waiting.get(1, TimeUnit.SECONDS));
        require(report.contains("T1 COMPLETED") && report.contains("Verification: ok")
                && report.contains("All tasks are finished"), "await returns the finished result: " + report);
        // The task completion triggered an advisor review on the same advisor thread.
        require(h.workers(Role.ADVISOR).size() == 2 && advisor.id.equals(h.workers(Role.ADVISOR).get(1).resumedThread),
                "follow-up reviews reuse the advisor thread");
        h.workers(Role.ADVISOR).get(1).complete("Check T1 null handling.");
        // No waiter: the advice is steered into the running lead.
        require(h.workerFor(lead).steerCalls == 1, "undelivered advice is steered into the running lead");
        h.close();
    }

    private static void advisorFailureHoldsDelegation() throws Exception {
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(3, "", "@parent", "", "@parent"));
        CompletableFuture<Object> advice = h.toolAsync(lead, TeamTools.REQUEST_ADVICE, Map.of("kind", "plan"));
        h.workers(Role.ADVISOR).get(0).fail("network");
        require(text(advice.get(1, TimeUnit.SECONDS)).contains("ADVISOR FAILED"), "advisor failure is reported");
        Object held = h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("a", "proj/src/a"))));
        require(!JsonValues.booleanValue(JsonValues.object(held).get("success")), "delegation is held");
        CompletableFuture<Object> reconnect = h.toolAsync(lead, TeamTools.REQUEST_ADVICE, Map.of("kind", "plan"));
        FakeWorker second = h.workers(Role.ADVISOR).get(1);
        require(second.resumedThread == null, "reconnect uses a fresh advisor thread");
        second.complete("ok");
        require(text(reconnect.get(1, TimeUnit.SECONDS)).contains("ok"), "reconnected advisor answers");
        require(JsonValues.booleanValue(JsonValues.object(h.tool(lead, TeamTools.SUBMIT_TASKS,
                Map.of("tasks", List.of(task("a", "proj/src/a"))))).get("success")), "delegation resumes");
        h.close();
    }

    private static void leadStopStopsTeam() {
        Harness h = new Harness();
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(1, "", "@parent", "", "@parent"));
        h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("a", "proj/src/a"), task("b", "proj/src/b"))));
        FakeWorker worker = h.workers(Role.WORKER).get(0);
        FakeWorker advisor = h.workers(Role.ADVISOR).get(0);
        h.manager.stop(lead);
        require(worker.interruptCalls == 1 && advisor.interruptCalls == 1, "lead stop stops workers and advisor");
        h.workerFor(lead).emit("turn/completed", Map.of("threadId", h.workerFor(lead).id,
                "turn", Map.of("id", "turn-1", "status", "interrupted")));
        worker.emit("turn/completed", Map.of("threadId", worker.id, "turn", Map.of("id", "turn-1", "status", "interrupted")));
        require(h.workers(Role.WORKER).size() == 1, "queued tasks never start after the lead stopped");
        require(lead.team().tasks().stream().noneMatch(MultipleAgentCoordinator.Task::active),
                "no task remains active");
        require(lead.replay().events().stream().anyMatch(event -> MultipleAgentCoordinator.TEAM_EVENT.equals(event.method())
                && "incomplete".equals(event.params().get("code"))), "an incomplete team is reported");
        require(h.manager.teams().runningWorkers() == 0 && h.manager.runningCount() == 0, "no leaked slots");
        h.close();
    }

    private static void poolIsSharedAcrossTeams() {
        Harness h = new Harness();
        CodexTurnCoordinator.Run first = h.lead(new MultipleAgentSettings(2, "", "@parent", "", "@parent"));
        CodexTurnCoordinator.Run second = h.lead(new MultipleAgentSettings(2, "", "@parent", "", "@parent"));
        h.tool(first, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("a", "proj/src/a"), task("b", "proj/src/b"))));
        h.tool(second, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("c", "proj/src/c"))));
        require(h.workers(Role.WORKER).size() == 2, "workers of all conversations share one plug-in-wide pool");
        h.workers(Role.WORKER).get(0).complete("a");
        require(h.workers(Role.WORKER).size() == 3 && h.workers(Role.WORKER).get(2).lastText.contains("Your task: c"),
                "the waiting team gets the freed slot");
        h.close();
    }

    private static final class RecordingChildThreads implements MultipleAgentCoordinator.ChildThreads {
        final ArrayList<String> started = new ArrayList<>();
        final ArrayList<List<String>> ended = new ArrayList<>();
        final ArrayList<TeamTurnLink> turnLinks = new ArrayList<>();
        @Override public void childThreadStarted(CodexTurnCoordinator.Run child, String threadId, String title) {
            started.add(threadId + "=" + title);
        }
        @Override public void childTurnFinished(TeamTurnLink link) {
            turnLinks.add(link);
        }
        @Override public CompletableFuture<Void> teamEnded(CodexTurnCoordinator.Run lead, List<String> ids) {
            ended.add(ids);
            return CompletableFuture.completedFuture(null);
        }
    }

    private static void childThreadsAreNamedAndArchivedAfterTeamEnds() {
        Harness h = new Harness();
        RecordingChildThreads children = new RecordingChildThreads();
        h.manager.teams().setChildThreads(children);
        CodexTurnCoordinator.Run lead = h.lead(new MultipleAgentSettings(1, "", "@parent", "", "@parent"));
        h.tool(lead, TeamTools.SUBMIT_TASKS, Map.of("tasks", List.of(task("a", "proj/src/a"), task("b", "proj/src/b"))));
        FakeWorker first = h.workers(Role.WORKER).get(0);
        FakeWorker advisor = h.workers(Role.ADVISOR).get(0);
        require(children.started.contains(first.id + "=[T1] a"), "worker thread is registered with its task title: "
                + children.started);
        require(children.started.contains(advisor.id + "=[Advisor] goal"), "advisor thread is registered: "
                + children.started);
        advisor.complete("ok");
        first.complete("done a"); // T2 starts; T1 is a finished child that must be archived too.
        require(children.turnLinks.stream().anyMatch(link -> link.advisor() && link.childThreadId().equals(advisor.id)
                && "Advisor".equals(link.label())),
                "a finished advisor turn is linked for the conversation view: " + children.turnLinks);
        require(children.turnLinks.stream().anyMatch(link -> !link.advisor() && link.childThreadId().equals(first.id)
                && link.label().startsWith("Worker: ")),
                "a finished worker turn is linked for the conversation view: " + children.turnLinks);
        FakeWorker second = h.workers(Role.WORKER).get(1);
        require(children.started.contains(second.id + "=[T2] b"), "every worker attempt is registered");
        h.manager.stop(lead);
        h.workerFor(lead).emit("turn/completed", Map.of("threadId", h.workerFor(lead).id,
                "turn", Map.of("id", "turn-1", "status", "interrupted")));
        require(children.ended.isEmpty(), "no archive while a stopped child is still running");
        for (FakeWorker running : h.workers(Role.WORKER)) {
            if (running != first) running.emit("turn/completed", Map.of("threadId", running.id,
                    "turn", Map.of("id", "turn-1", "status", "interrupted")));
        }
        for (FakeWorker review : h.workers(Role.ADVISOR)) {
            if (review != advisor) review.emit("turn/completed", Map.of("threadId", review.id,
                    "turn", Map.of("id", "turn-1", "status", "interrupted")));
        }
        require(children.ended.size() == 1, "children are archived once, after all of them finished: "
                + children.ended);
        List<String> archived = children.ended.get(0);
        require(archived.contains(first.id) && archived.contains(second.id) && archived.contains(advisor.id)
                && !archived.contains(h.workerFor(lead).id),
                "finished, stopped and advisor threads are archived, the lead is kept: " + archived);
        h.close();
    }

    private static final class FakeServer implements MultipleChildThreadHousekeeping.Server {
        final ArrayList<String> renamed = new ArrayList<>();
        final ArrayList<String> archived = new ArrayList<>();
        final java.util.HashMap<String, String> failures = new java.util.HashMap<>();
        @Override public CompletableFuture<Map<String, Object>> renameThread(String threadId, String name) {
            renamed.add(threadId + "=" + name);
            return CompletableFuture.completedFuture(Map.of());
        }
        @Override public CompletableFuture<Map<String, Object>> archiveThread(String threadId) {
            String failure = failures.get(threadId);
            if (failure != null) return CompletableFuture.failedFuture(new IllegalStateException(failure));
            archived.add(threadId);
            return CompletableFuture.completedFuture(Map.of());
        }
    }

    private static void childThreadHousekeepingArchivesAndSweeps() throws Exception {
        Path ledger = Files.createTempDirectory("codex-children").resolve("children.properties");
        FakeServer server = new FakeServer();
        boolean[] enabled = { true };
        ArrayList<String> notified = new ArrayList<>();
        MultipleChildThreadHousekeeping housekeeping = new MultipleChildThreadHousekeeping(
                new MultipleChildThreadStore(ledger), server, () -> enabled[0]);
        housekeeping.addArchivedListener(notified::add);
        housekeeping.childThreadStarted(null, "t1", "[T1] task\n one");
        housekeeping.childThreadStarted(null, "t2", "[T2] other");
        housekeeping.childThreadStarted(null, "adv", "[Advisor] goal");
        require(server.renamed.contains("t1=[T1] task one"), "child threads are named: " + server.renamed);
        require(housekeeping.isPendingChildThread("t1") && !housekeeping.isPendingChildThread("lead"),
                "pending child threads are hidden from history, the lead is not");
        server.failures.put("t2", "transport closed");
        housekeeping.teamEnded(null, List.of("t1", "t2", "adv")).get(1, TimeUnit.SECONDS);
        require(server.archived.equals(List.of("t1", "adv")), "children are archived: " + server.archived);
        require(notified.equals(List.of("t1", "adv")), "the View is told which threads were archived");
        require(housekeeping.archivedThreadIds().equals(java.util.Set.of("t1", "adv")),
                "a reopened View can hide the threads archived in this session");
        housekeeping.forgetArchived("t1");
        require(!housekeeping.archivedThreadIds().contains("t1"), "a restored thread is no longer hidden");
        require(!housekeeping.isPendingChildThread("t1") && housekeeping.isPendingChildThread("t2"),
                "a failed archive stays in the ledger");

        // Next Eclipse session: the leftover is swept once; a still-running thread is skipped.
        FakeServer nextServer = new FakeServer();
        MultipleChildThreadHousekeeping next = new MultipleChildThreadHousekeeping(
                new MultipleChildThreadStore(ledger), nextServer, () -> true);
        next.childThreadStarted(null, "live", "[T9] running");
        next.sweepOnce("live"::equals).get(1, TimeUnit.SECONDS);
        require(nextServer.archived.equals(List.of("t2")), "leftovers are swept: " + nextServer.archived);
        require(next.isPendingChildThread("live"), "a running child is not swept");
        next.sweepOnce(id -> false).get(1, TimeUnit.SECONDS);
        require(nextServer.archived.equals(List.of("t2")), "the sweep runs once per session");

        // A thread that no longer exists is not retried forever.
        nextServer.failures.put("live", "thread not found: live");
        next.teamEnded(null, List.of("live")).get(1, TimeUnit.SECONDS);
        require(!next.isPendingChildThread("live"), "a vanished thread leaves the ledger");

        // Archiving disabled: the threads become ordinary history again.
        enabled[0] = false;
        housekeeping.childThreadStarted(null, "keep", "[T3] keep");
        housekeeping.teamEnded(null, List.of("keep")).get(1, TimeUnit.SECONDS);
        require(!server.archived.contains("keep") && !housekeeping.isPendingChildThread("keep"),
                "with archiving off, child threads are neither archived nor hidden");
        require(MultipleChildThreadHousekeeping.boundedTitle("x".repeat(400)).length() == 160,
                "titles respect the thread/name/set limit");
    }

    // --------------------------------------------------------------- harness

    private enum Role { LEAD, WORKER, ADVISOR, PRIMARY }

    private static final class Harness {
        final ArrayList<FakeWorker> all = new ArrayList<>();
        final ArrayList<Runnable> scheduled = new ArrayList<>();
        final CodexTurnCoordinator manager;
        int requestId;

        Harness() {
            CodexTurnCoordinator.RetryScheduler scheduler = (millis, task) -> scheduled.add(task);
            manager = new CodexTurnCoordinator(this::create, this::create, scheduler, scheduler);
        }

        private FakeWorker create(ProjectScope workerScope) {
            FakeWorker worker = new FakeWorker("w-" + all.size(), workerScope);
            all.add(worker);
            return worker;
        }

        CodexTurnCoordinator.Run lead(MultipleAgentSettings settings) {
            return lead(settings, scope);
        }

        CodexTurnCoordinator.Run lead(MultipleAgentSettings settings, ProjectScope leadScope) {
            ArrayList<Map<String, Object>> tools = new ArrayList<>(WorkspaceReadTools.definitions());
            tools.addAll(WorkspaceEditTools.definitions());
            tools.addAll(TeamTools.definitions());
            CodexTurnCoordinator.Run run = manager.submit(new CodexTurnCoordinator.Submission(null, "goal",
                    "overall goal", "overall goal", cwd, leadScope, "lead-m", "medium", "default", null, "sig",
                    tools, List.of()), 3, settings);
            manager.start(run);
            return run;
        }

        // This bounded fixture creates one worker per run in admission order.
        // A resumed advisor shares a thread ID, not a worker, with its previous run.
        CodexTurnCoordinator.Run runOf(FakeWorker worker) {
            return manager.recentRuns().get(all.indexOf(worker));
        }

        FakeWorker workerFor(CodexTurnCoordinator.Run run) {
            return all.get(manager.recentRuns().indexOf(run));
        }

        List<FakeWorker> workers(Role role) {
            ArrayList<FakeWorker> result = new ArrayList<>();
            for (CodexTurnCoordinator.Run run : manager.recentRuns()) {
                if (run.role().name().equals(role.name())) result.add(workerFor(run));
            }
            return result;
        }

        Object tool(CodexTurnCoordinator.Run lead, String tool, Map<String, Object> arguments) {
            return toolAsync(lead, tool, arguments).join();
        }

        CompletableFuture<Object> toolAsync(CodexTurnCoordinator.Run lead, String tool, Map<String, Object> arguments) {
            return workerFor(lead).request(teamCall(tool, arguments));
        }

        void close() { manager.close(); }
    }

    private static ServerRequest teamCall(String tool, Map<String, Object> arguments) {
        return new ServerRequest("r-" + tool + System.nanoTime(), "item/tool/call", Map.of(
                "namespace", TeamTools.NAMESPACE, "tool", tool, "arguments", arguments));
    }

    private static Map<String, Object> task(String title, String path) {
        return Map.of("title", title, "instructions", "do " + title, "paths", List.of(path));
    }

    private static String text(Object toolResult) {
        StringBuilder text = new StringBuilder();
        for (Object item : JsonValues.array(JsonValues.object(toolResult).get("contentItems"))) {
            text.append(JsonValues.string(JsonValues.object(item).get("text")));
        }
        return text.toString();
    }

    private static boolean hasNamespace(List<Map<String, Object>> tools, String namespace) {
        return tools.stream().anyMatch(tool -> namespace.equals(tool.get("name")));
    }

    private static final class FakeWorker implements CodexTurnCoordinator.Worker {
        String id;
        final ProjectScope scope;
        CodexUiService.Listener listener;
        List<Map<String, Object>> tools = List.of();
        String resumedThread;
        String lastText;
        String lastModel;
        String lastEffort;
        int interruptCalls;
        int steerCalls;
        boolean closed;

        FakeWorker(String id, ProjectScope scope) {
            this.id = id;
            this.scope = scope;
        }

        ThreadSession session() {
            return new ThreadSession(ThreadSnapshot.fromMap(Map.of("id", id, "turns", List.of())), "m", "openai", null);
        }
        @Override public void addListener(CodexUiService.Listener value) { listener = value; }
        @Override public CompletableFuture<Void> connect() { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<ThreadSession> startThreadSession(Path ignored, String model,
                List<Map<String, Object>> definitions, ProjectScope ignoredScope, String tier) {
            tools = definitions;
            return CompletableFuture.completedFuture(session());
        }
        @Override public CompletableFuture<ThreadSession> resumeThreadSession(String threadId, String model,
                ProjectScope ignoredScope) {
            id = threadId;
            resumedThread = threadId;
            return CompletableFuture.completedFuture(session());
        }
        @Override public CompletableFuture<Map<String, Object>> startTurn(String threadId, String text, Path ignored,
                String model, String effort, String mode, ProjectScope ignoredScope, String tier) {
            lastText = text;
            lastModel = model;
            lastEffort = effort;
            return CompletableFuture.completedFuture(Map.of("turn", Map.of("id", "turn-1")));
        }
        @Override public CompletableFuture<Map<String, Object>> steerTurn(String threadId, String turnId, String text) {
            steerCalls++;
            return CompletableFuture.completedFuture(Map.of("turnId", turnId));
        }
        @Override public CompletableFuture<Map<String, Object>> interrupt(String threadId, String turnId) {
            interruptCalls++;
            return CompletableFuture.completedFuture(Map.of());
        }
        @Override public CompletableFuture<ThreadSnapshot> readThread(String threadId) {
            return CompletableFuture.completedFuture(session().thread());
        }
        void emit(String method, Map<String, Object> params) { listener.onNotification(method, params); }
        CompletableFuture<Object> request(ServerRequest request) { return listener.onServerRequest(request); }
        void complete(String answer) {
            emit("item/completed", Map.of("threadId", id, "turnId", "turn-1", "item", Map.of(
                    "id", "msg", "type", "agentMessage", "phase", "final_answer", "text", answer)));
            emit("turn/completed", Map.of("threadId", id, "turn", Map.of("id", "turn-1", "status", "completed")));
        }
        void fail(String reason) {
            emit("turn/completed", Map.of("threadId", id, "turn", Map.of("id", "turn-1", "status", "failed",
                    "error", Map.of("message", reason))));
        }
        @Override public void close() { closed = true; }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
