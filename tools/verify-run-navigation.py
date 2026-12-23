#!/usr/bin/env python3
"""Compile and exercise the actual View navigation methods against a queued UI.

The worker, replay cache and scheduler are production classes. Native widgets,
paint operations and unrelated View features are stubbed; this is not a native
Eclipse integration test. Requires verify-core and verify-ui-runtime first.
"""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
VIEW = ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java'

def extract(source: str, signature: str) -> str:
    start = source.index(signature)
    begin = source.index('{', start)
    depth = 1
    index = begin + 1
    state = 'code'
    while depth:
        char, nxt = source[index], source[index:index + 2]
        if state == 'line':
            if char == '\n': state = 'code'
        elif state == 'block':
            if nxt == '*/': state = 'code'; index += 1
        elif state in ('"', "'"):
            if char == '\\': index += 1
            elif char == state: state = 'code'
        elif nxt == '//': state = 'line'; index += 1
        elif nxt == '/*': state = 'block'; index += 1
        elif char in ('"', "'"): state = char
        elif char == '{': depth += 1
        elif char == '}': depth -= 1
        index += 1
    return source[start:index]

source = VIEW.read_text(encoding='utf-8')
signatures = [
    '    void openRun(', '    private void applyRunState(',
    '    public void onRunReady(', '    public void onRunEvent(',
    '    public void onRunNotification(', '    private void presentRunNotification(',
    '    public void onRunFinished(',
    '    public CompletableFuture<Object> onRunServerRequest(',
    '    private void uiForRun(', '    private void ui(Runnable runnable) {',
    '    private void ui(Runnable runnable, Runnable unavailable)',
    '    private void runEpochCallback(', '    private void runUiCallback(',
    '    private static void runUnavailable(',
    '    private static String teamEventText(',
    '    private void cancelScheduledTranscriptFlush(',
    '    private void cancelScheduledActivityFlush(',
    '    private void cancelScheduledStatusFlush(',
]
methods = '\n\n'.join(extract(source, signature) for signature in signatures)
template = (ROOT / 'standalone/navigation/RunNavigationHarness.java.in').read_text(encoding='utf-8')
# The harness stubs onNotification, so run the real team-event case inside that stub.
team_start = source.index('        case "item/localTeamEvent" ->')
team_case = source[team_start:source.index('\n        case ', team_start + 1)]
java_source = template.replace('    // __VIEW_METHODS__', methods).replace('            // __TEAM_EVENT_CASE__', team_case)
classpath = os.pathsep.join(str(ROOT / path) for path in ('.ui-runtime-build/classes', '.standalone-build/classes'))
with tempfile.TemporaryDirectory(prefix='codex-navigation-') as tmp:
    root = Path(tmp)
    java = root / 'RunNavigationHarness.java'
    java.write_text(java_source, encoding='utf-8')
    rate_limit_java = root / 'RateLimitRefreshHarness.java'
    rate_limit_template = (ROOT / 'standalone/navigation/RateLimitRefreshHarness.java.in').read_text(encoding='utf-8')
    # Use the actual polling intervals and state declarations instead of mirroring them in the test.
    rate_limit_methods = [
        line for line in source.splitlines()
        if line.startswith('    private ') and line.endswith(';')
        and (' int RATE_LIMIT_' in line or ' rateLimits' in line)
    ]
    for name in ('clearRateLimits', 'pollRateLimits', 'refreshVisibleRateLimits', 'refreshRateLimits', 'requestRateLimits'):
        rate_limit_methods.append(extract(source, f'    private void {name}('))
    rate_limit_java.write_text(rate_limit_template.replace(
        '    // __RATE_LIMIT_REFRESH__', '\n'.join(rate_limit_methods)), encoding='utf-8')
    # Only the localization surface is stubbed; tests assert behavior, not labels.
    (root / 'UiMessages.java').write_text(
        'package jp.updateit.editroom.mcchappy.ui; final class UiMessages { '
        'static String text(String key, Object... args) { return key; } }', encoding='utf-8')
    subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
                    '-cp', classpath, '-d', tmp, str(java), str(rate_limit_java),
                    str(root / 'UiMessages.java')], check=True)
    subprocess.run(['java', '-cp', tmp + os.pathsep + classpath,
                    'jp.updateit.editroom.mcchappy.ui.RunNavigationHarness'], check=True)
    subprocess.run(['java', '-cp', tmp + os.pathsep + classpath,
                    'jp.updateit.editroom.mcchappy.ui.RateLimitRefreshHarness'], check=True)
