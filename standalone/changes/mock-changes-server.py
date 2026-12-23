#!/usr/bin/env python3
"""JSON-RPC fixture for patchUpdated, compact completion and full saved history.

Only the isolated Java test's temporary files are edited, by the test itself.
thread/read is a deterministic barrier after it has processed the patch update.
"""
import json
import sys

THREAD = "changes-thread"
TURN = "turn-live"
changes = [
    {"path": "src/日本語.txt", "kind": {"type": "update"},
     "diff": "--- a/src/日本語.txt\n+++ b/src/日本語.txt\n@@ -1 +1 @@\n-old\n+new\n"},
    {"path": "added.txt", "kind": {"type": "add"}, "diff": "added content\n"},
]
full_item = {"id": "edit", "type": "fileChange", "status": "completed", "changes": changes}
full_turn = {"id": TURN, "itemsView": "full", "status": "completed", "items": [full_item]}
completed = False


def result(request, value):
    print(json.dumps({"id": request["id"], "result": value}, ensure_ascii=False), flush=True)


def notify(method, value):
    print(json.dumps({"method": method, "params": {"threadId": THREAD, **value}}, ensure_ascii=False), flush=True)


for line in sys.stdin:
    request = json.loads(line)
    method = request.get("method")
    if "id" not in request:
        continue
    params = request.get("params", {})
    if method == "initialize":
        assert "item/fileChange/patchUpdated" not in params.get("capabilities", {}).get("optOutNotificationMethods", []), \
            "Comparison patches must remain subscribed at initialize"
        result(request, {"userAgent": "file-change-regression"})
    elif method == "thread/start":
        result(request, {"thread": {"id": THREAD, "cwd": params.get("cwd"), "turns": []}, "model": "fixture"})
    elif method == "turn/start":
        notify("turn/started", {"turn": {"id": TURN, "status": "inProgress", "items": []}})
        notify("item/started", {"turnId": TURN, "item": {
            "id": "edit", "type": "fileChange", "status": "inProgress", "changes": []}})
        # Exact top-level shape emitted by FileChangePatchUpdatedNotification.
        notify("item/fileChange/patchUpdated", {"turnId": TURN, "itemId": "edit", "changes": changes})
        result(request, {"turn": {"id": TURN, "status": "inProgress", "items": []}})
    elif method == "thread/read":
        if not completed:
            completed = True
            notify("item/completed", {"turnId": TURN, "item": {
                "id": "edit", "type": "fileChange", "status": "completed", "changes": []}})
            notify("turn/completed", {"turn": {"id": TURN, "status": "completed", "items": []}})
        result(request, {"thread": {"id": THREAD, "turns": [full_turn]}})
    elif method == "thread/turns/list":
        assert params.get("sortDirection") == "asc" and params.get("itemsView") == "full"
        result(request, {"data": [full_turn] if completed else [], "nextCursor": None})
    else:
        raise AssertionError("Unexpected fixture request: " + str(method))
