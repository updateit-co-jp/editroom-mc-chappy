#!/usr/bin/env python3
"""Execute real View send/history methods with real coordinator and Java collections.

Only SWT widget surfaces and unrelated IDE helpers are stubbed. Unlike the older
navigation harness this does NOT stub showRunInHistory or the send boundary.
Pass --source with an older CodexView and --expect-startup-bug to reproduce the
null-key exception and demonstrate that no Codex connection was attempted.
"""
from pathlib import Path
import argparse
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]

def extract(source: str, signature: str) -> str:
    start = source.index(signature)
    index = source.index('{', start) + 1
    depth, state = 1, 'code'
    while depth:
        char, pair = source[index], source[index:index + 2]
        if state == 'line':
            if char == '\n': state = 'code'
        elif state == 'block':
            if pair == '*/': state = 'code'; index += 1
        elif state in ('"', "'"):
            if char == '\\': index += 1
            elif char == state: state = 'code'
        elif pair == '//': state = 'line'; index += 1
        elif pair == '/*': state = 'block'; index += 1
        elif char in ('"', "'"): state = char
        elif char == '{': depth += 1
        elif char == '}': depth -= 1
        index += 1
    return source[start:index]

def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument('--source', type=Path, default=ROOT / 'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java')
    parser.add_argument('--expect-startup-bug', action='store_true')
    args = parser.parse_args()
    source = args.source.read_text(encoding='utf-8')
    methods = '\n\n'.join(extract(source, signature) for signature in (
        '    private void send() {',
        '    private boolean sendInstruction(String displayText, String instruction) {',
        '    private boolean sendInstruction(String displayText, String instruction, boolean compact) {',
        '    private void showRunInHistory(', '    private boolean historyArchived() {',
        '    private void applyRunState(', '    private void restoreFailedDraft(',
        '    private String buildMessage(', '    private void clearAttachments() {',
    ))
    template = (ROOT / 'standalone/navigation/NewThreadSendHarness.java.in').read_text(encoding='utf-8')
    classpath = os.pathsep.join(str(ROOT / p) for p in ('.ui-runtime-build/classes', '.standalone-build/classes'))
    with tempfile.TemporaryDirectory(prefix='codex-new-thread-send-') as tmp:
        java = Path(tmp) / 'NewThreadSendHarness.java'
        java.write_text(template.replace('    // __VIEW_METHODS__', methods), encoding='utf-8')
        subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
                        '-cp', classpath, '-d', tmp, str(java)], check=True)
        command = ['java', '-cp', tmp + os.pathsep + classpath, 'jp.updateit.editroom.mcchappy.ui.NewThreadSendHarness']
        if args.expect_startup_bug: command.append('--expect-startup-bug')
        subprocess.run(command, check=True)

if __name__ == '__main__':
    main()
