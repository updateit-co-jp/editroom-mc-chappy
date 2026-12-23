#!/usr/bin/env python3
import copy
import json
import os
import sys
import time

account = None
thread_counter = 1
turn_counter = 1
pending = {}
threads = {
    "thr_history_1": {
        "id": "thr_history_1",
        "preview": "Existing mock conversation",
        "name": None,
        "modelProvider": "openai",
        "model": "history-model",
        "reasoningEffort": "high",
        "gitInfo": None,
        "cwd": "/tmp/mock-project",
        "createdAt": 1730831111,
        "updatedAt": 1999999999,
        "recencyAt": 1999999999,
        "status": {"type": "notLoaded"},
        "turns": [
            {
                "id": "turn_history_1",
                "status": "completed",
                "items": [
                    {"type": "userMessage", "id": "u1", "content": [{"type": "text", "text": "Previous question"}]},
                    {"type": "agentMessage", "id": "c1", "phase": "commentary", "text": "Inspecting context"},
                    {"type": "reasoning", "id": "r1", "summary": ["Checking constraints"]},
                    {"type": "mcpToolCall", "id": "m1", "server": "context-mode", "tool": "search", "status": "completed"},
                    {"type": "agentMessage", "id": "a1", "phase": "final_answer", "text": "Previous answer"},
                ],
                "error": None,
            },
            {
                "id": "turn_history_plan",
                "status": "completed",
                "items": [
                    {"type": "userMessage", "id": "u_plan", "content": [{"type": "text", "text": "Create the implementation plan"}]},
                    {"type": "agentMessage", "id": "a_plan", "phase": "final_answer", "text": "<proposed_plan>\n1. Preserve this plan when the thread is resumed.\n</proposed_plan>"},
                ],
                "error": None,
            }
        ],
    }
}

threads["thr_paginated_plan"] = {
    "id": "thr_paginated_plan",
    "preview": "Paginated Plan history",
    "name": None,
    "modelProvider": "openai",
    "model": "history-model",
    "reasoningEffort": "medium",
    "historyMode": "paginated",
    "cwd": "/tmp/mock-project",
    "createdAt": 1730831000,
    "updatedAt": 1730831001,
    "recencyAt": 1730831001,
    "status": {"type": "notLoaded"},
    "turns": [
        {
            "id": "turn_paginated_plan",
            "status": "completed",
            "itemsView": "full",
            "items": [
                {"type": "userMessage", "id": "u_paginated", "content": [{"type": "text", "text": "Plan this legacy change"}]},
                {"type": "agentMessage", "id": "a_paginated", "phase": "final_answer", "text": "<proposed_plan>\n1. Recover paginated history.\n2. Implement it.\n</proposed_plan>"},
            ],
            "error": None,
        }
    ],
}

# Compatibility fixture: modern paged turns not supported, so the client
# reconstructs a chronological transcript from descending item pages.
threads["thr_items_only"] = {
    "id": "thr_items_only", "preview": "Item-only history", "name": None,
    "modelProvider": "openai", "model": "mock-codex", "reasoningEffort": "medium",
    "cwd": "/tmp/mock-project", "createdAt": 1730831050,
    "updatedAt": 1730831051, "recencyAt": 1730831051,
    "status": {"type": "notLoaded"}, "turns": [
        {"id": "turn_items_old", "status": "completed", "items": [
            {"type": "userMessage", "id": "items_u1", "content": [{"type": "text", "text": "Question first"}]},
            {"type": "agentMessage", "id": "items_a1", "phase": "final_answer", "text": "Answer second"},
        ], "error": None},
        {"id": "turn_items_new", "status": "completed", "items": [
            {"type": "userMessage", "id": "items_u2", "content": [{"type": "text", "text": "Next question"}]},
            {"type": "agentMessage", "id": "items_a2", "phase": "final_answer", "text": "Next answer"},
        ], "error": None},
    ],
}

# Regression: some stored rollouts produce an empty successful turn page
# despite having readable item-level history. A blank page is not authoritative.
threads["thr_empty_turn_page"] = copy.deepcopy(threads["thr_items_only"])
threads["thr_empty_turn_page"]["id"] = "thr_empty_turn_page"
threads["thr_empty_turn_page"]["preview"] = "Empty turn-page fallback"
threads["thr_empty_turn_page"]["createdAt"] = 1730831040
threads["thr_empty_turn_page"]["recencyAt"] = 1730831041

# Add enough history to exercise cursor pagination. One preview is deliberately
# very large to verify that the Eclipse client only retains a short title.
for history_index in range(2, 43):
    preview = ("Large historical prompt " + ("x" * 20000)) if history_index == 42 else f"Mock history {history_index}"
    threads[f"thr_history_{history_index}"] = {
        "id": f"thr_history_{history_index}",
        "preview": preview,
        "name": None,
        "modelProvider": "openai",
        "gitInfo": None,
        "cwd": "/tmp/mock-project",
        "createdAt": 1730831111 + history_index,
        "updatedAt": 1730831211 + history_index,
        "recencyAt": 1730831211 + history_index,
        "status": {"type": "notLoaded"},
        "turns": [],
    }


# Real servers omit tool rows on summary pages; full windows need a cursor.
threads["thr_history_41"]["turns"] = [
    {"id": f"paged_{n}", "status": "completed", "itemsView": "full", "items": [
        {"type": "commandExecution", "id": f"cmd_{n}", "command": f"echo {n}", "status": "completed"},
        {"type": "dynamicToolCall", "id": f"dynamic_{n}", "tool": "sample", "status": "completed"},
        {"type": "agentMessage", "id": f"answer_{n}", "text": f"Answer {n}"},
    ]} for n in range(23)
]


# Other mock consumers keep their existing pagination fixtures.
archive_smoke_fixture = os.environ.get("MC_CHAPPY_ARCHIVE_SMOKE_FIXTURE")
if archive_smoke_fixture:
    thread = copy.deepcopy(threads["thr_items_only"])
    thread.update(id=archive_smoke_fixture, cwd=os.getcwd(), turns=[{
        "id": "smoke-turn", "status": "completed", "error": None, "items": [
            {"type": "userMessage", "id": "q", "content": [{"type": "text", "text": "Smoke question"}]},
            {"type": "agentMessage", "id": "a", "text": "Smoke answer"},
        ],
    }])
    threads[archive_smoke_fixture] = thread


def send(message):
    sys.stdout.write(json.dumps(message, ensure_ascii=False, separators=(",", ":")) + "\n")
    sys.stdout.flush()


def result(request_id, value):
    send({"id": request_id, "result": value})


def notify(method, params):
    send({"method": method, "params": params})


def user_item(turn_id, text):
    return {
        "id": "item_user_" + turn_id,
        "type": "userMessage",
        "content": [{"type": "text", "text": text}],
    }


def complete_agent(thread_id, turn_id, text, prior_items=None, user_text=None):
    notify("item/started", {
        "threadId": thread_id,
        "turnId": turn_id,
        "item": {"id": "item_agent_" + turn_id, "type": "agentMessage", "phase": "final_answer", "text": ""}
    })
    chunks = ["Mock ", "Codex response: ", text, " 日本語OK"]
    for chunk in chunks:
        notify("item/agentMessage/delta", {
            "threadId": thread_id,
            "turnId": turn_id,
            "itemId": "item_agent_" + turn_id,
            "delta": chunk
        })
        time.sleep(0.01)
    final_text = "".join(chunks)
    agent = {"id": "item_agent_" + turn_id, "type": "agentMessage", "phase": "final_answer", "text": final_text}
    notify("item/completed", {"threadId": thread_id, "turnId": turn_id, "item": agent})
    # A synthetic assistant plan is not part of the persisted user request.
    original_user_text = text if user_text is None else user_text
    items = [user_item(turn_id, original_user_text)] + list(prior_items or []) + [agent]
    thread = threads[thread_id]
    thread.setdefault("turns", []).append({
        "id": turn_id,
        "status": "completed",
        "items": items,
        "error": None,
    })
    thread["preview"] = original_user_text[:80]
    thread["updatedAt"] = int(time.time())
    thread["recencyAt"] = thread["updatedAt"]
    notify("turn/completed", {
        "threadId": thread_id,
        "turn": {"id": turn_id, "status": "completed", "items": items, "error": None}
    })


def complete_command(request_id, state, decision):
    thread_id = state["thread_id"]
    turn_id = state["turn_id"]
    command_item = {
        "id": "item_command_" + turn_id,
        "type": "commandExecution",
        "command": "echo approved",
        "cwd": threads.get(thread_id, {}).get("cwd"),
        "status": "inProgress",
        "aggregatedOutput": "",
    }
    notify("serverRequest/resolved", {"threadId": thread_id, "requestId": request_id})
    notify("item/started", {"threadId": thread_id, "turnId": turn_id, "item": command_item})
    if decision.startswith("accept"):
        notify("item/commandExecution/outputDelta", {
            "threadId": thread_id,
            "turnId": turn_id,
            "itemId": command_item["id"],
            "delta": "approved\n",
        })
        command_item["status"] = "completed"
        command_item["aggregatedOutput"] = "approved\n"
    else:
        command_item["status"] = "declined"
    notify("item/completed", {"threadId": thread_id, "turnId": turn_id, "item": command_item})
    complete_agent(thread_id, turn_id, state["text"] + " approval=" + decision, [command_item])


def complete_file_change(request_id, state, decision):
    thread_id = state["thread_id"]
    turn_id = state["turn_id"]
    item = state["item"]
    accepted = decision.startswith("accept")
    if accepted:
        cwd = threads.get(thread_id, {}).get("cwd")
        if cwd:
            # The mock is deliberately restricted to one known test file under
            # the thread cwd; it never writes an arbitrary path from the client.
            target = os.path.abspath(os.path.join(cwd, "sample.txt"))
            root = os.path.abspath(cwd)
            if os.path.commonpath([target, root]) == root:
                os.makedirs(root, exist_ok=True)
                with open(target, "w", encoding="utf-8", newline="\n") as output:
                    output.write("one\nchanged\n")
    item["status"] = "completed" if accepted else "declined"
    notify("serverRequest/resolved", {"threadId": thread_id, "requestId": request_id})
    notify("item/completed", {"threadId": thread_id, "turnId": turn_id, "item": item})
    items = [user_item(turn_id, state.get("text", "file change")), item]
    thread = threads[thread_id]
    thread.setdefault("turns", []).append({
        "id": turn_id,
        "status": "completed",
        "items": items,
        "error": None,
    })
    notify("turn/completed", {
        "threadId": thread_id,
        "turn": {"id": turn_id, "status": "completed", "items": items, "error": None}
    })


def complete_user_input(request_id, state, response):
    thread_id = state["thread_id"]
    turn_id = state["turn_id"]
    answers = response.get("answers", {}) if isinstance(response, dict) else {}
    answer = answers.get("db_strategy", {}) if isinstance(answers, dict) else {}
    values = answer.get("answers", []) if isinstance(answer, dict) else []
    selected = values[0] if isinstance(values, list) and values else "<unanswered>"
    notify("serverRequest/resolved", {"threadId": thread_id, "requestId": request_id})
    complete_agent(thread_id, turn_id, state["text"] + " user_input=" + str(selected))


overload_rate_limits_once = True
reject_paginated_initial_page_once = True

for raw in sys.stdin:
    raw = raw.strip()
    if not raw:
        continue
    message = json.loads(raw)
    method = message.get("method")
    request_id = message.get("id")
    params = message.get("params", {})

    if method == "initialize":
        capabilities = params.get("capabilities", {})
        if capabilities.get("experimentalApi") is not True:
            send({"id": request_id, "error": {"code": -32602, "message": "Plan mode requires experimentalApi=true"}})
            continue
        expected_opt_out = {
            "item/commandExecution/outputDelta",
            "item/reasoning/textDelta",
            "item/reasoning/summaryTextDelta",
            "item/fileChange/outputDelta",
            "item/mcpToolCall/progress",
            "item/plan/delta",
            "thread/tokenUsage/updated",
            "thread/status/changed",
        }
        if not expected_opt_out.issubset(set(capabilities.get("optOutNotificationMethods", []))):
            send({"id": request_id, "error": {"code": -32602, "message": "Missing low-latency notification opt-outs"}})
            continue
        if "item/fileChange/patchUpdated" in capabilities.get("optOutNotificationMethods", []):
            send({"id": request_id, "error": {"code": -32602, "message": "File comparison patch updates must remain enabled"}})
            continue
        result(request_id, {
            "userAgent": "mock-codex-app-server/0.2",
            "codexHome": "/tmp/mock-codex",
            "platformFamily": "unix",
            "platformOs": "linux"
        })
    elif method == "initialized":
        pass
    elif method == "account/read":
        result(request_id, {"account": account, "requiresOpenaiAuth": True})
    elif method == "account/rateLimits/read":
        if overload_rate_limits_once:
            overload_rate_limits_once = False
            send({"id": request_id, "error": {"code": -32001, "message": "Server overloaded; retry later."}})
            continue
        result(request_id, {"rateLimits": {
            "primary": {"usedPercent": 40, "windowDurationMins": 300, "resetsAt": 1784145600},
            "secondary": {"usedPercent": 73, "windowDurationMins": 10080, "resetsAt": 1784584800},
            "planType": "team",
            "rateLimitReachedType": None
        }})
    elif method == "account/login/start":
        login_type = params.get("type")
        if login_type == "chatgpt":
            account = {"type": "chatgpt", "email": "mock@example.invalid", "planType": "team"}
            result(request_id, {"type": "chatgpt", "loginId": "login_mock", "authUrl": "https://example.invalid/mock-login"})
        elif login_type == "chatgptDeviceCode":
            account = {"type": "chatgpt", "email": "mock@example.invalid", "planType": "team"}
            result(request_id, {
                "type": "chatgptDeviceCode",
                "loginId": "device_login_mock",
                "verificationUrl": "https://example.invalid/device",
                "userCode": "MOCK-CODE"
            })
        else:
            account = {"type": "apiKey"}
            result(request_id, {"type": "apiKey"})
        notify("account/login/completed", {"loginId": "login_mock", "success": True, "error": None})
        notify("account/updated", {"authMode": account["type"], "planType": account.get("planType")})
    elif method == "account/logout":
        account = None
        result(request_id, {})
        notify("account/updated", {"authMode": None, "planType": None})
    elif method == "model/list":
        result(request_id, {"data": [
            {
                "model": "mock-codex",
                "displayName": "Mock Codex",
                "description": "Mock model",
                "hidden": False,
                "defaultReasoningEffort": "medium",
                "supportedReasoningEfforts": ["low", None, "medium", "high"],
                "upgrade": None
            },
            {
                "model": "history-model",
                "displayName": "Historical Model",
                "description": "Model restored from a historical thread",
                "hidden": False,
                "defaultReasoningEffort": "high",
                "supportedReasoningEfforts": ["medium", "high"]
            },
            {"id": "hidden-model", "displayName": "Hidden", "hidden": True}
        ], "nextCursor": None})
    elif method == "thread/list":
        if params.get("useStateDbOnly") is not False:
            send({"id": request_id, "error": {"code": -32602, "message": "thread/list must allow rollout scan-and-repair"}})
            continue
        data = []
        cwd_filter = params.get("cwd")
        for thread in threads.values():
            if cwd_filter and thread.get("cwd") not in cwd_filter:
                continue
            if bool(thread.get("archived", False)) != bool(params.get("archived", False)):
                continue
            if archive_smoke_fixture and not params.get("archived") and not thread.get("turns"):
                continue
            summary = {k: v for k, v in thread.items() if k != "turns"}
            data.append(summary)
        data.sort(key=lambda value: value.get("recencyAt", 0), reverse=True)
        limit = max(1, min(int(params.get("limit", 20)), 25))
        offset = int(params.get("cursor") or 0)
        page = data[offset:offset + limit]
        next_cursor = str(offset + limit) if offset + limit < len(data) else None
        backwards_cursor = str(max(0, offset - limit)) if offset > 0 else None
        result(request_id, {"data": page, "nextCursor": next_cursor, "backwardsCursor": backwards_cursor})
    elif method == "thread/fork":
        parent_id = params.get("threadId")
        if parent_id not in threads or params.get("excludeTurns") is not True:
            send({"id": request_id, "error": {"code": -32602,
                  "message": "thread/fork requires an existing threadId and excludeTurns=true"}})
            continue
        fork = copy.deepcopy(threads[parent_id])
        last_turn_id = params.get("lastTurnId")
        if last_turn_id is not None:
            turns_to_keep = []
            for existing_turn in fork.get("turns", []):
                turns_to_keep.append(existing_turn)
                if existing_turn.get("id") == last_turn_id:
                    if existing_turn.get("status") != "completed":
                        send({"id": request_id, "error": {"code": -32602,
                              "message": "Cannot fork through a running or incomplete turn"}})
                        break
                    fork["turns"] = turns_to_keep
                    break
            else:
                send({"id": request_id, "error": {"code": -32602, "message": "Unknown lastTurnId"}})
                continue
            if turns_to_keep[-1].get("status") != "completed" or turns_to_keep[-1].get("id") != last_turn_id:
                continue
        new_id = "thr_fork_" + str(thread_counter)
        thread_counter += 1
        fork["id"] = new_id
        fork["archived"] = False
        fork["name"] = None
        fork["createdAt"] = fork["updatedAt"] = fork["recencyAt"] = int(time.time())
        threads[new_id] = fork
        projected = copy.deepcopy(fork)
        projected["turns"] = []
        result(request_id, {"thread": projected, "model": fork.get("model", "mock-codex"),
                            "modelProvider": fork.get("modelProvider", "openai"),
                            "reasoningEffort": fork.get("reasoningEffort", "medium")})
    elif method == "thread/archive":
        thread_id = params.get("threadId")
        if thread_id not in threads:
            send({"id": request_id, "error": {"code": -32602, "message": "Unknown thread"}})
            continue
        threads[thread_id]["archived"] = True
        result(request_id, {})
    elif method == "thread/unarchive":
        thread_id = params.get("threadId")
        if thread_id not in threads:
            send({"id": request_id, "error": {"code": -32602, "message": "Unknown thread"}})
            continue
        threads[thread_id]["archived"] = False
        result(request_id, {})
    elif method == "thread/name/set":
        thread_id, name = params.get("threadId"), params.get("name")
        if thread_id not in threads or not isinstance(name, str) or not name.strip():
            send({"id": request_id, "error": {"code": -32602, "message": "Invalid thread/name/set"}})
            continue
        threads[thread_id]["name"] = name
        result(request_id, {})
    elif method == "thread/settings/update":
        thread_id = params.get("threadId")
        if thread_id not in threads:
            send({"id": request_id, "error": {"code": -32602, "message": "Unknown thread"}})
            continue
        if "approvalPolicy" in params:
            if (params.get("approvalPolicy") not in ("on-request", "never") \
                    or params.get("permissions") != "codex-eclipse-projects" \
                    or any(field in params for field in ("sandboxPolicy", "cwd", "config"))):
                send({"id": request_id, "error": {"code": -32602,
                      "message": "Unsafe approval policy update"}})
                continue
            threads[thread_id]["approvalPolicy"] = params["approvalPolicy"]
            threads[thread_id]["permissions"] = params["permissions"]
            result(request_id, {})
            continue
        if "serviceTier" not in params or params.get("serviceTier") not in (None, "priority"):
            send({"id": request_id, "error": {"code": -32602,
                  "message": "Invalid or missing serviceTier"}})
            continue
        target = threads[thread_id]
        if params.get("model"):
            target["model"] = params["model"]
        if params.get("effort"):
            target["reasoningEffort"] = params["effort"]
        target["serviceTier"] = params["serviceTier"]
        result(request_id, {})
    elif method == "thread/read":
        thread = threads[params["threadId"]]
        if params["threadId"] == "thr_history_1" and params.get("includeTurns") is True:
            send({"id": request_id, "error": {"code": -32600, "message": "initialTurnsPage must avoid legacy full-history read"}})
        elif thread.get("historyMode") == "paginated" and params.get("includeTurns") is True:
            send({"id": request_id, "error": {"code": -32600, "message": "paginated threads do not support thread/read(includeTurns=true)"}})
        else:
            projected = dict(thread)
            if params.get("includeTurns") is not True:
                projected["turns"] = []
            result(request_id, {"thread": projected})
    elif method == "thread/items/list":
        if params["threadId"] == "thr_history_1":
            send({"id": request_id, "error": {"code": -32600, "message": "initialTurnsPage must avoid a second items request"}})
            continue
        thread = threads[params["threadId"]]
        entries = []
        for turn in thread.get("turns", []):
            for item in turn.get("items", []):
                entries.append({"turnId": turn.get("id"), "item": item})
        if params.get("sortDirection") == "desc":
            entries.reverse()
        entries = entries[:max(1, int(params.get("limit", 100)))]
        result(request_id, {"data": entries, "nextCursor": None, "backwardsCursor": None})
    elif method == "thread/turns/list":
        if params["threadId"] == "thr_history_1":
            send({"id": request_id, "error": {"code": -32600, "message": "initialTurnsPage must avoid a second turns request"}})
            continue
        if params["threadId"] == "thr_items_only":
            send({"id": request_id, "error": {"code": -32601, "message": "unknown method thread/turns/list"}})
            continue
        thread = threads[params["threadId"]]
        data = []
        for turn in thread.get("turns", []):
            projected = dict(turn)
            projected["itemsView"] = params.get("itemsView", "summary")
            if projected["itemsView"] == "summary":
                projected["items"] = [item for item in turn["items"] if item["type"] in ("userMessage", "agentMessage")]
            data.append(projected)
        if params.get("sortDirection") == "desc":
            data.reverse()
        begin = int(params.get("cursor") or 0)
        end = begin + max(1, int(params.get("limit", 20)))
        cursor = str(end) if end < len(data) else None
        data = data[begin:end]
        if params["threadId"] == "thr_empty_turn_page":
            data = []
        result(request_id, {"data": data, "nextCursor": cursor, "backwardsCursor": None})
    elif method == "thread/resume":
        thread = threads[params["threadId"]]
        if params.get("excludeTurns") is not True:
            send({"id": request_id, "error": {"code": -32600, "message": "low-latency resume requires excludeTurns=true"}})
            continue
        thread["status"] = {"type": "idle"}
        if isinstance(params.get("model"), str) and params.get("model"):
            thread["model"] = params["model"]
        model = thread.get("model", "mock-codex")
        effort = thread.get("reasoningEffort", "medium")
        initial_page_params = params.get("initialTurnsPage")
        if params["threadId"] == "thr_paginated_plan" and isinstance(initial_page_params, dict) and reject_paginated_initial_page_once:
            reject_paginated_initial_page_once = False
            send({"id": request_id, "error": {"code": -32602, "message": "unknown field initialTurnsPage"}})
            continue
        if initial_page_params is not None and not isinstance(initial_page_params, dict):
            send({"id": request_id, "error": {"code": -32602, "message": "initialTurnsPage must be an object"}})
            continue
        if isinstance(initial_page_params, dict):
            if initial_page_params.get("itemsView") != "full" or initial_page_params.get("sortDirection") != "desc":
                send({"id": request_id, "error": {"code": -32602, "message": "initialTurnsPage must request descending full items"}})
                continue
            initial_turns = list(thread.get("turns", []))
            initial_turns.reverse()
            size = max(1, int(initial_page_params.get("limit", 20)))
            next_cursor = str(size) if len(initial_turns) > size else None
            initial_turns = initial_turns[:size]
            if params["threadId"] == "thr_empty_turn_page":
                initial_turns = []
            initial_page = {
                "data": initial_turns,
                "nextCursor": next_cursor,
                "backwardsCursor": None,
            }
        else:
            initial_page = None
        projected = dict(thread)
        if params.get("excludeTurns") is True:
            projected["turns"] = []
        result(request_id, {
            "thread": projected,
            "model": model,
            "modelProvider": thread.get("modelProvider", "openai"),
            "reasoningEffort": effort,
            **({"initialTurnsPage": initial_page} if initial_page is not None else {}),
            "turnsBackwardsCursor": None,
            "itemsBackwardsCursor": None,
        })
        notify("thread/started", {"thread": projected})
    elif method == "thread/start":
        if params.get("dynamicTools") and params.get("serviceTier") != "priority":
            send({"id": request_id, "error": {"code": -32602, "message": "Fast smoke thread requires serviceTier=priority"}})
            continue
        thread_id = "thr_mock_" + str(thread_counter)
        thread_counter += 1
        now = int(time.time())
        thread = {
            "id": thread_id,
            "preview": "",
            "modelProvider": "openai",
            "model": params.get("model") or "mock-codex",
            "reasoningEffort": "medium",
            "cwd": params.get("cwd"),
            "createdAt": now,
            "updatedAt": now,
            "recencyAt": now,
            "status": {"type": "idle"},
            "turns": [],
            "dynamicTools": params.get("dynamicTools", []),
            "runtimeWorkspaceRoots": params.get("runtimeWorkspaceRoots", [])
        }
        threads[thread_id] = thread
        result(request_id, {
            "thread": thread,
            "model": thread["model"],
            "modelProvider": thread["modelProvider"],
            "reasoningEffort": thread["reasoningEffort"],
        })
        notify("thread/started", {"thread": thread})
    elif method == "thread/compact/start":
        # Compaction is NOT a turn/start alias: it acknowledges with {} and
        # produces its own asynchronous turn and contextCompaction item.
        thread_id = params.get("threadId")
        if thread_id not in threads or set(params) != {"threadId"}:
            send({"id": request_id, "error": {"code": -32602,
                  "message": "Compaction requires an existing threadId only"}})
            continue
        turn_id = "turn_compact_" + str(turn_counter)
        turn_counter += 1
        item = {"id": "context_compaction_" + turn_id,
                "type": "contextCompaction", "status": "completed"}
        result(request_id, {})
        notify("turn/started", {"threadId": thread_id,
               "turn": {"id": turn_id, "status": "inProgress", "items": [], "error": None}})
        notify("item/started", {"threadId": thread_id, "turnId": turn_id,
               "item": {"id": item["id"], "type": "contextCompaction", "status": "inProgress"}})
        notify("item/completed", {"threadId": thread_id, "turnId": turn_id, "item": item})
        turn = {"id": turn_id, "status": "completed", "items": [item], "error": None}
        threads[thread_id]["turns"].append(turn)
        notify("turn/completed", {"threadId": thread_id, "turn": turn})
    elif method == "turn/start":
        # If the client unsafely replays this non-idempotent RPC, the second
        # attempt succeeds instead of surfacing the original overload error.
        inputs_for_overload = params.get("input", [])
        if any("mutation overload must not retry" in value.get("text", "").lower()
               for value in inputs_for_overload if isinstance(value, dict)):
            count = pending.get("turn_start_overloaded", 0)
            pending["turn_start_overloaded"] = count + 1
            if count == 0:
                send({"id": request_id, "error": {"code": -32001,
                      "message": "Server overloaded while handling turn/start"}})
                continue
        thread_id = params["threadId"]
        turn_id = "turn_mock_" + str(turn_counter)
        turn_counter += 1
        inputs = params.get("input", [])
        text = "".join(item.get("text", "") for item in inputs if item.get("type") == "text")
        # The v0.163.0 API uses non-sticky serviceTierForTurn for the toggle.
        # Simulate older servers that only accept serviceTier, and servers
        # that support neither field, to exercise safe compatibility.
        if any(label in text.lower() for label in (
                "legacy service tier fallback", "legacy priority tier fallback",
                "fast tier unsupported")) and "serviceTierForTurn" in params:
            send({"id": request_id, "error": {"code": -32602, "message": "Unknown field serviceTierForTurn"}})
            continue
        if ("legacy service tier fallback" in text.lower()
                or "fast tier unsupported" in text.lower()) and "serviceTier" in params:
            send({"id": request_id, "error": {"code": -32602, "message": "Unknown field serviceTier"}})
            continue
        if "legacy priority tier fallback" in text.lower() and params.get("serviceTier") != "priority":
            send({"id": request_id, "error": {"code": -32602, "message": "Legacy priority tier required"}})
            continue
        if "fast tier smoke" in text.lower() and params.get("serviceTierForTurn") != "priority":
            send({"id": request_id, "error": {"code": -32602, "message": "Fast smoke turn requires serviceTierForTurn=priority"}})
            continue
        if "fast off smoke" in text.lower() and params.get("serviceTierForTurn") != "default":
            send({"id": request_id, "error": {"code": -32602, "message": "Fast OFF must explicitly set default"}})
            continue
        collaboration = params.get("collaborationMode")
        if not isinstance(collaboration, dict):
            send({"id": request_id, "error": {"code": -32602, "message": "Missing collaborationMode"}})
            continue
        settings = collaboration.get("settings", {})
        mode = collaboration.get("mode")
        if mode not in ("plan", "default") or not isinstance(settings, dict):
            send({"id": request_id, "error": {"code": -32602, "message": "Invalid collaborationMode"}})
            continue
        selected_model = settings.get("model")
        if selected_model not in ("mock-codex", "history-model"):
            send({"id": request_id, "error": {"code": -32602, "message": "Invalid collaboration model"}})
            continue
        current_thread = threads.get(thread_id, {})
        current_thread["model"] = selected_model
        selected_effort = settings.get("reasoning_effort") or settings.get("reasoningEffort")
        if isinstance(selected_effort, str) and selected_effort:
            current_thread["reasoningEffort"] = selected_effort
        developer_instructions = settings.get("developer_instructions")
        if "developer_instructions" not in settings or developer_instructions is not None:
            send({"id": request_id, "error": {"code": -32602,
                 "message": "Codex built-in collaboration instructions must be selected with null"}})
            continue
        turn = {"id": turn_id, "status": "inProgress", "items": [], "error": None}
        result(request_id, {"turn": turn})
        notify("turn/started", {"threadId": thread_id, "turn": turn})
        if "eclipse tool smoke" in text.lower():
            current_thread = threads.get(thread_id, {})
            tools = current_thread.get("dynamicTools", [])
            namespace = next((item for item in tools if item.get("type") == "namespace" and item.get("name") == "eclipse_ide"), None)
            functions = namespace.get("tools", []) if isinstance(namespace, dict) else []
            tool_spec = next((item for item in functions if item.get("name") == "get_problems"), None)
            if not isinstance(tool_spec, dict) or "inputSchema" not in tool_spec:
                send({"id": request_id, "error": {"code": -32602, "message": "Missing Eclipse dynamic tool definition"}})
                continue
            roots = current_thread.get("runtimeWorkspaceRoots", [])
            tool_path = roots[0] if roots else current_thread.get("cwd", "")
            item = {
                "id": "dynamic_" + turn_id,
                "type": "dynamicToolCall",
                "status": "inProgress",
                "namespace": "eclipse_ide",
                "tool": "get_problems",
                "arguments": {"path": tool_path, "severity": "error", "limit": 20}
            }
            notify("item/started", {"threadId": thread_id, "turnId": turn_id, "item": item})
            tool_request_id = 7000 + turn_counter
            pending[tool_request_id] = {
                "kind": "dynamic", "thread_id": thread_id, "turn_id": turn_id,
                "item": item, "text": text
            }
            send({
                "id": tool_request_id,
                "method": "item/tool/call",
                "params": {
                    "threadId": thread_id,
                    "turnId": turn_id,
                    "callId": item["id"],
                    "namespace": "eclipse_ide",
                    "tool": "get_problems",
                    "arguments": item["arguments"]
                }
            })
        elif "user input smoke" in text.lower():
            input_request_id = 7500 + turn_counter
            pending[input_request_id] = {
                "kind": "user_input", "thread_id": thread_id, "turn_id": turn_id, "text": text
            }
            send({
                "id": input_request_id,
                "method": "item/tool/requestUserInput",
                "params": {
                    "threadId": thread_id,
                    "turnId": turn_id,
                    "itemId": "input_" + turn_id,
                    "questions": [{
                        "id": "db_strategy",
                        "header": "DB strategy",
                        "question": "Which database strategy should be used?",
                        "isOther": True,
                        "isSecret": False,
                        "options": [
                            {"label": "PostgreSQL first", "description": "Optimize for PostgreSQL"},
                            {"label": "PostgreSQL/Oracle compatible", "description": "Keep shared JPA SQL"}
                        ]
                    }],
                    "autoResolutionMs": None
                }
            })
        elif "steer transport smoke" in text.lower():
            pending["active_steer"] = {"thread_id": thread_id, "turn_id": turn_id,
                                       "text": text}
        elif "file change" in text.lower():
            diff = "--- a/sample.txt\n+++ b/sample.txt\n@@ -1,2 +1,2 @@\n one\n-two\n+changed\n"
            item = {
                "id": "file_" + turn_id,
                "type": "fileChange",
                "status": "inProgress",
                "changes": [{"path": "sample.txt", "kind": "update", "diff": diff}]
            }
            notify("item/started", {"threadId": thread_id, "turnId": turn_id, "item": item})
            notify("turn/diff/updated", {"threadId": thread_id, "turnId": turn_id, "diff": diff})
            approval_id = 9000 + turn_counter
            pending[approval_id] = {"kind": "file", "thread_id": thread_id, "turn_id": turn_id, "item": item, "text": text}
            send({
                "id": approval_id,
                "method": "item/fileChange/requestApproval",
                "params": {"threadId": thread_id, "turnId": turn_id, "itemId": item["id"], "reason": "Mock file update"}
            })
        elif "approval" in text.lower():
            approval_id = 8000 + turn_counter
            pending[approval_id] = {"kind": "command", "thread_id": thread_id, "turn_id": turn_id, "text": text}
            send({
                "id": approval_id,
                "method": "item/commandExecution/requestApproval",
                "params": {
                    "threadId": thread_id,
                    "turnId": turn_id,
                    "itemId": "cmd_1",
                    "command": "echo approved",
                    "cwd": "/tmp",
                    "reason": "Smoke test approval"
                }
            })
        else:
            if isinstance(collaboration, dict) and collaboration.get("mode") == "plan":
                complete_agent(thread_id, turn_id,
                    text + "\n\n<proposed_plan>\n1. Inspect the project.\n2. Apply the change.\n\n```json\n{\"mode\":\"plan\"}\n```\n</proposed_plan>",
                    user_text=text)
            else:
                complete_agent(thread_id, turn_id, text)
    elif method == "turn/settings/update":
        state = pending.get("active_steer")
        if (not state or state["thread_id"] != params.get("threadId")
                or state["turn_id"] != params.get("turnId")):
            result(request_id, {"status": "targetUnavailable"})
            continue
        expected = {"threadId", "turnId", "model", "effort", "serviceTier"}
        if any(key not in expected for key in params):
            send({"id": request_id, "error": {"code": -32602,
                  "message": "Unknown turn/settings/update field"}})
            continue
        if params.get("serviceTier") not in ("default", "priority"):
            send({"id": request_id, "error": {"code": -32602,
                  "message": "serviceTier must be explicit for the smoke test"}})
            continue
        if params.get("model") != "history-model" or params.get("effort") != "high":
            send({"id": request_id, "error": {"code": -32602,
                  "message": "Expected model+effort override"}})
            continue
        result(request_id, {"status": "applied"})
    elif method == "turn/steer":
        state = pending.get("active_steer")
        if not state or state["thread_id"] != params.get("threadId") or state["turn_id"] != params.get("expectedTurnId"):
            send({"id": request_id, "error": {"code": -32602,
                  "message": "expectedTurnId does not match the currently active turn"}})
            continue
        inputs = params.get("input", [])
        steering_text = "".join(value.get("text", "") for value in inputs if value.get("type") == "text")
        if not steering_text:
            send({"id": request_id, "error": {"code": -32602, "message": "empty steer"}})
            continue
        result(request_id, {"turnId": state["turn_id"]})
        pending.pop("active_steer")
        complete_agent(state["thread_id"], state["turn_id"],
                       state["text"] + " steering=" + steering_text)
    elif method == "turn/interrupt":
        result(request_id, {})
        notify("turn/completed", {
            "threadId": params["threadId"],
            "turn": {"id": params["turnId"], "status": "interrupted", "items": [], "error": None}
        })
    elif request_id in pending and method is None:
        state = pending.pop(request_id)
        decision = message.get("result", {}).get("decision", "decline")
        if state["kind"] == "file":
            complete_file_change(request_id, state, decision)
        elif state["kind"] == "user_input":
            complete_user_input(request_id, state, message.get("result", {}))
        elif state["kind"] == "dynamic":
            response = message.get("result", {})
            item = state["item"]
            item["status"] = "completed" if response.get("success") else "failed"
            item["contentItems"] = response.get("contentItems", [])
            item["success"] = bool(response.get("success"))
            notify("serverRequest/resolved", {"threadId": state["thread_id"], "requestId": request_id})
            notify("item/completed", {"threadId": state["thread_id"], "turnId": state["turn_id"], "item": item})
            text_result = " ".join(
                value.get("text", "") for value in item["contentItems"]
                if isinstance(value, dict) and value.get("type") == "inputText")
            complete_agent(state["thread_id"], state["turn_id"], text_result, [item])
        else:
            complete_command(request_id, state, decision)
    elif request_id is not None:
        send({"id": request_id, "error": {"code": -32601, "message": "Unknown method: " + str(method)}})
