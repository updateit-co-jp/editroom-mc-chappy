#!/usr/bin/env python3
"""Strict read-only paged history fixture; unrelated mutation APIs are rejected."""
import json
import sys


def emit(request, value=None, code=None):
    payload = {"id": request["id"]}
    payload["error" if code else "result"] = {"code": code, "message": "fixture rejection"} if code else value
    print(json.dumps(payload), flush=True)


def turn(index):
    return {"id": "turn-" + str(index), "itemsView": "full", "items": [
        {"type": "userMessage", "content": [{"type": "text", "text": "Q" + str(index)}]},
        {"type": "agentMessage", "text": "START" + str(index) + "x" * 25000 + "END" + str(index)},
        {"type": "fileChange", "changes": [{"path": "src/X.java", "diff": "UNABRIDGED_DIFF"}]},
    ]}


for line in sys.stdin:
    request = json.loads(line)
    method = request.get("method")
    if "id" not in request:
        continue
    params = request.get("params", {})
    thread = params.get("threadId")
    cursor = params.get("cursor")
    if method == "initialize":
        emit(request, {"userAgent": "history-regression"})
    elif method == "thread/turns/list":
        assert params["sortDirection"] == "asc" and params["itemsView"] == "full" and params["limit"] == 4
        if thread in ("items-only", "legacy"):
            emit(request, code=-32601)
        elif thread == "empty-turns":
            emit(request, {"data": [], "nextCursor": None})
        elif thread == "summaries":
            item = turn(0)
            item["itemsView"] = "summary"
            emit(request, {"data": [item], "nextCursor": None})
        elif thread == "missing-data":
            emit(request, {"nextCursor": None})
        elif thread == "partial" and cursor:
            emit(request, code=-32601)
        elif cursor is None:
            emit(request, {"data": [turn(0), turn(1)], "nextCursor": "opaque:/?next=2"})
        else:
            assert cursor == "opaque:/?next=2", "cursor must be passed verbatim"
            emit(request, {"data": [turn(2)], "nextCursor": None})
    elif method == "thread/items/list":
        assert params["sortDirection"] == "asc" and params["limit"] == 50
        assert thread in ("items-only", "empty-turns", "legacy"), "No fallback after partial or malformed results"
        if thread == "legacy":
            emit(request, code=-32601)
        else:
            assert cursor in (None, "items:page/two")
            index = 0 if cursor is None else 1
            emit(request, {"data": [{"turnId": "items-turn", "item": {"type": "agentMessage", "text": "item-part-" + str(index)}}],
                           "nextCursor": "items:page/two" if cursor is None else None})
    elif method == "thread/read":
        assert thread == "legacy" and params["includeTurns"] is True
        emit(request, {"thread": {"id": thread, "turns": [turn(0)]}})
    else:
        raise AssertionError("History viewer must not call " + str(method))
