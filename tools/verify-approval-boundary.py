#!/usr/bin/env python3
"""Check that the UI cannot send approval/sandbox overrides without a scoped policy."""
from pathlib import Path
root = Path(__file__).resolve().parent.parent
view = (root / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java').read_text()
client = (root / 'plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexAppServerClient.java').read_text()
policy = (root / 'plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ThreadApprovalSettings.java').read_text()
service = (root / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java').read_text()
for source, marker in ((view, 'ownerRun.submission().scope();\n            String scopeError'),
                       (view, '"save-settings".equals(operation) || "approvals".equals(operation)'),
                       (view, '"approvals" -> service.updateThreadApprovalMode('),
                       (view, 'if (ownerRun == null) {\n            if ("item/tool/call".equals(request.method()))'),
                       (view, 'No active Codex turn owns this workspace read request'),
                       (view, 'ownerRun == null\n                    ? approvalProjectScope() : ownerRun.submission().scope()'),
                       (service, 'withProjectScope(projectScope, client -> client.updateThreadApprovalMode('),
                       (client, 'ThreadApprovalSettings.request(threadId, mode, projectScope)'),
                       (policy, 'ProjectScope.PERMISSION_PROFILE.equals(scope.permissionProfile())'),
                       (policy, '"on-request"'), (policy, '"never"')):
    assert marker.replace('\\n', '\n') in source, marker
assert '"sandboxPolicy"' not in policy
assert '"danger-full-access"' not in policy
print('APPROVAL BOUNDARY GUARDS PASSED')
