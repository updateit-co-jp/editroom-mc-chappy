$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
python (Join-Path $Root "tools/verify-workspace-import.py")
if ($LASTEXITCODE -ne 0) { throw "workspace import validation failed" }
python (Join-Path $Root "tools/verify-build-layout.py")
if ($LASTEXITCODE -ne 0) { throw "build layout validation failed" }
python (Join-Path $Root "tools/release-plan.py") --test
if ($LASTEXITCODE -ne 0) { throw "release plan test failed" }
python (Join-Path $Root "tools/test_validate_p2_archive.py")
if ($LASTEXITCODE -ne 0) { throw "offline p2 validator test failed" }
python (Join-Path $Root "tools/verify-java-syntax.py")
if ($LASTEXITCODE -ne 0) { throw "Java syntax validation failed" }
python (Join-Path $Root "tools/verify-history-thread-compile.py")
if ($LASTEXITCODE -ne 0) { throw "History thread compile regression failed" }
python (Join-Path $Root "tools/verify-legacy-history-title.py")
if ($LASTEXITCODE -ne 0) { throw "Legacy history title regression failed" }
python (Join-Path $Root "tools/verify-swt-threading.py")
if ($LASTEXITCODE -ne 0) { throw "SWT threading regression failed" }
python (Join-Path $Root "tools/verify-adversarial-hardening.py")
if ($LASTEXITCODE -ne 0) { throw "adversarial hardening regression failed" }
python (Join-Path $Root "tools/verify-filesystem-access-policy.py")
if ($LASTEXITCODE -ne 0) { throw "filesystem access policy validation failed" }
python (Join-Path $Root "tools/verify-workspace-read-wiring.py")
if ($LASTEXITCODE -ne 0) { throw "workspace read wiring validation failed" }
python (Join-Path $Root "tools/verify-approval-boundary.py")
if ($LASTEXITCODE -ne 0) { throw "approval boundary validation failed" }
python (Join-Path $Root "tools/smoke-real-app-server.py") --mock
if ($LASTEXITCODE -ne 0) { throw "App Server smoke protocol failed" }
& (Join-Path $Root "tools/verify-core.ps1")
if ($LASTEXITCODE -ne 0) { throw "core verification failed" }
python (Join-Path $Root "tools/verify-svn-installation.py")
if ($LASTEXITCODE -ne 0) { throw "SVN backend and installer verification failed" }
& (Join-Path $Root "tools/verify-ui-runtime.ps1")
if ($LASTEXITCODE -ne 0) { throw "UI runtime verification failed" }
python (Join-Path $Root "tools/verify-attachment-path-identity.py")
if ($LASTEXITCODE -ne 0) { throw "Attachment path identity regression failed" }
python (Join-Path $Root "tools/verify-agents-preferences.py")
if ($LASTEXITCODE -ne 0) { throw "AGENTS preference behavior verification failed" }
python (Join-Path $Root "tools/verify-new-thread-send.py")
if ($LASTEXITCODE -ne 0) { throw "New thread send/history regression failed" }
python (Join-Path $Root "tools/verify-model-refresh-selection.py")
if ($LASTEXITCODE -ne 0) { throw "Model refresh selection regression failed" }
python (Join-Path $Root "tools/verify-run-navigation.py")
if ($LASTEXITCODE -ne 0) { throw "View navigation regression failed" }
python (Join-Path $Root "tools/verify-team-reply-reads.py")
if ($LASTEXITCODE -ne 0) { throw "Team reply read regression failed" }
python (Join-Path $Root "tools/verify-history-list-rows.py")
if ($LASTEXITCODE -ne 0) { throw "History list rows regression failed" }
python (Join-Path $Root "tools/verify-thread-lifecycle-ui.py")
if ($LASTEXITCODE -ne 0) { throw "Thread lifecycle UI verification failed" }
python (Join-Path $Root "tools/verify-steering-draft-scope.py")
if ($LASTEXITCODE -ne 0) { throw "Steering draft scope regression failed" }
python (Join-Path $Root "tools/verify-change-history-ui.py")
if ($LASTEXITCODE -ne 0) { throw "Change history UI verification failed" }
python (Join-Path $Root "tools/verify-captured-review-persistence.py")
if ($LASTEXITCODE -ne 0) { throw "Captured review persistence regression failed" }
python (Join-Path $Root "tools/verify-captured-workspace-lifecycle.py")
if ($LASTEXITCODE -ne 0) { throw "Captured workspace lifecycle regression failed" }
python (Join-Path $Root "tools/verify-workspace-change-capture.py")
if ($LASTEXITCODE -ne 0) { throw "Filesystem change capture regression failed" }
python (Join-Path $Root "tools/verify-large-workspace-hashing.py")
if ($LASTEXITCODE -ne 0) { throw "Large-workspace hash regression failed" }
python (Join-Path $Root "tools/verify-shell-change-tracking.py")
if ($LASTEXITCODE -ne 0) { throw "Shell change tracking regression failed" }
python (Join-Path $Root "tools/verify-diff-content-audit.py")
if ($LASTEXITCODE -ne 0) { throw "Diff content audit failed" }
python (Join-Path $Root "tools/verify-rename-change-audit.py")
if ($LASTEXITCODE -ne 0) { throw "Rename change audit failed" }
python (Join-Path $Root "tools/verify-change-history-persistence.py")
if ($LASTEXITCODE -ne 0) { throw "Change history persistence audit failed" }
python (Join-Path $Root "tools/verify-change-tracking-lifecycle.py")
if ($LASTEXITCODE -ne 0) { throw "Plugin-lifetime change tracking regression failed" }
python (Join-Path $Root "tools/verify-transport-notification-integrity.py")
if ($LASTEXITCODE -ne 0) { throw "Transport notification integrity regression failed" }
python (Join-Path $Root "tools/verify-change-cache-lifetime.py")
if ($LASTEXITCODE -ne 0) { throw "Change cache lifetime regression failed" }
python (Join-Path $Root "tools/verify-changed-files-integration.py")
if ($LASTEXITCODE -ne 0) { throw "Changed files client/View integration regression failed" }
& (Join-Path $Root "tools/verify-slash-commands.ps1")
if ($LASTEXITCODE -ne 0) { throw "slash command verification failed" }

& python (Join-Path $Root "tools/verify-chat-renderer.py")
if ($LASTEXITCODE -ne 0) { throw "Chat renderer regression failed" }
& python (Join-Path $Root "tools/verify-conversation-ui.py")
if ($LASTEXITCODE -ne 0) { throw "Conversation UI regression failed" }
python (Join-Path $Root "tools/verify-inline-question-step-restore.py")
if ($LASTEXITCODE -ne 0) { throw "Inline question step restoration regression failed" }
