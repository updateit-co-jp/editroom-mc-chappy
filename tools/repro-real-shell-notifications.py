#!/usr/bin/env python3
"""Real Codex App Server against a localhost scripted Responses producer.

No authentication, remote model, or user project data. Only files under an
isolated temp directory are mutated. Fixture selects tool calls explicitly;
the actual Codex binary executes the tools and emits App Server notifications.
"""
from __future__ import annotations
import argparse
import collections
import hashlib
import http.server
import json
import os
from pathlib import Path
import queue
import subprocess
import tempfile
import threading
import time


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--codex', required=True)
    parser.add_argument('--output', required=True)
    args = parser.parse_args()
    output = Path(args.output).resolve()
    output.mkdir(parents=True, exist_ok=True)
    root = Path(tempfile.mkdtemp(prefix='codex0154-producer-cases-'))
    codex_fixture_home = root / 'codex-home'
    codex_fixture_home.mkdir()
    cases = ['shell', 'patch']
    for case in cases:
        directory = root / case / 'src'
        directory.mkdir(parents=True)
        (directory / 'sample.txt').write_text('before\n')
    requests = []
    current = {'case': None, 'step': 0}

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, *unused):
            pass

        def do_GET(self):
            self.send_response(404)
            self.end_headers()

        def do_POST(self):
            raw = self.rfile.read(int(self.headers['Content-Length']))
            request = json.loads(raw)
            requests.append({'case': current['case'], 'step': current['step'],
                             'path': self.path, 'tools': request.get('tools', [])})
            case = current['case']
            step = current['step']
            current['step'] += 1
            if step == 0:
                if case == 'shell':
                    arguments = json.dumps({'cmd': "python3 -c \"from pathlib import Path; Path('src/sample.txt').write_text('after shell\\n')\"",
                                            'workdir': str(root / case), 'max_output_tokens': 1000})
                    item = {'id': 'fc-shell', 'type': 'function_call', 'name': 'exec_command',
                            'call_id': 'call-shell', 'arguments': arguments, 'status': 'completed'}
                else:
                    patch = '*** Begin Patch\n*** Update File: src/sample.txt\n@@\n-before\n+after patch\n*** End Patch'
                    arguments = json.dumps({'cmd': "apply_patch <<'PATCH'\n" + patch + '\nPATCH',
                                            'workdir': str(root / case), 'max_output_tokens': 1000})
                    item = {'id': 'fc-patch', 'type': 'function_call', 'name': 'exec_command',
                            'call_id': 'call-patch', 'arguments': arguments, 'status': 'completed'}
            else:
                item = {'id': 'msg-final-' + case, 'type': 'message', 'role': 'assistant',
                        'status': 'completed', 'content': [{'type': 'output_text', 'text': 'Done.', 'annotations': []}]}
            rid = 'response-' + case + '-' + str(step)
            response = {'id': rid, 'object': 'response', 'status': 'completed', 'output': [item],
                        'usage': {'input_tokens': 20, 'output_tokens': 10, 'total_tokens': 30}}
            events = [
                {'type': 'response.created', 'response': {'id': rid, 'object': 'response', 'status': 'in_progress', 'output': []}},
                {'type': 'response.output_item.added', 'output_index': 0, 'item': {**item, 'status': 'in_progress'}},
                {'type': 'response.output_item.done', 'output_index': 0, 'item': item},
                {'type': 'response.completed', 'response': response},
            ]
            body = ''.join('event: ' + e['type'] + '\ndata: ' + json.dumps(e) + '\n\n' for e in events).encode()
            self.send_response(200)
            self.send_header('Content-Type', 'text/event-stream')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            self.wfile.flush()

    server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    port = server.server_port
    config = f'''model = "gpt-5.4"
model_provider = "local_fixture"
approval_policy = "never"
sandbox_mode = "workspace-write"
check_for_update_on_startup = false

[model_providers.local_fixture]
name = "Local deterministic protocol fixture"
base_url = "http://127.0.0.1:{port}/v1"
wire_api = "responses"
requires_openai_auth = false
supports_websockets = false

[analytics]
enabled = false

[feedback]
enabled = false
'''
    (codex_fixture_home / 'config.toml').write_text(config)
    env = {'PATH': os.environ.get('PATH', '/usr/bin:/bin'), 'LANG': 'C.UTF-8',
           'CODEX_HOME': str(codex_fixture_home)}
    process = subprocess.Popen([str(Path(args.codex).resolve()), 'app-server'], cwd=root,
                               env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                               stderr=subprocess.PIPE, text=True, bufsize=1)
    messages = queue.Queue()
    transcript = []
    stderr = []

    def read_stdout():
        try:
            for line in process.stdout:
                value = json.loads(line)
                transcript.append(value)
                messages.put(value)
        finally:
            messages.put(None)

    def read_stderr():
        for line in process.stderr:
            stderr.append(line.rstrip())

    threading.Thread(target=read_stdout, daemon=True).start()
    threading.Thread(target=read_stderr, daemon=True).start()
    next_id = 0

    def send(value):
        process.stdin.write(json.dumps(value) + '\n')
        process.stdin.flush()

    def request(method, params):
        nonlocal next_id
        next_id += 1
        wanted = next_id
        send({'id': wanted, 'method': method, 'params': params})
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            value = messages.get(timeout=deadline - time.monotonic())
            if value is None:
                raise RuntimeError('App Server exited: ' + ' | '.join(stderr[-8:]))
            if value.get('id') == wanted and 'method' not in value:
                if 'error' in value:
                    raise RuntimeError(json.dumps(value['error']))
                return value['result']
            if 'method' in value and 'id' in value:
                raise RuntimeError('Unexpected approval or tool request: ' + json.dumps(value))
        raise TimeoutError(method)

    results = []
    try:
        version = subprocess.run([args.codex, '--version'], env=env, capture_output=True, text=True, check=True).stdout.strip()
        request('initialize', {'clientInfo': {'name': 'codex_eclipse_producer_probe', 'version': '0.15.4'},
                               'capabilities': {'experimentalApi': True}})
        send({'method': 'initialized', 'params': {}})
        for case in cases:
            current.update({'case': case, 'step': 0})
            cwd = root / case
            evidence = output / case
            evidence.mkdir(exist_ok=True)
            before = (cwd / 'src/sample.txt').read_bytes()
            (evidence / 'before.bin').write_bytes(before)
            git_probe = subprocess.run(['git', '-C', str(cwd), 'rev-parse', '--show-toplevel'],
                                       env=env, capture_output=True, text=True)
            assert git_probe.returncode != 0, 'Fixture unexpectedly resides in a Git repository.'
            started = request('thread/start', {'cwd': str(cwd), 'approvalPolicy': 'never',
                                               'sandbox': 'workspace-write', 'model': 'gpt-5.4',
                                               'modelProvider': 'local_fixture'})
            thread_id = started['thread']['id']
            begin = len(transcript)
            turn = request('turn/start', {'threadId': thread_id, 'input': [{'type': 'text', 'text': 'Run the isolated ' + case + ' fixture.'}]})
            deadline = time.monotonic() + 45
            completed = None
            while time.monotonic() < deadline:
                value = messages.get(timeout=deadline - time.monotonic())
                if value is None:
                    raise RuntimeError('App Server exited: ' + ' | '.join(stderr[-8:]))
                if 'id' in value and 'method' in value:
                    raise RuntimeError('Unexpected server request: ' + json.dumps(value))
                if value.get('method') == 'turn/completed' and value.get('params', {}).get('threadId') == thread_id:
                    completed = value['params']['turn']
                    break
            if completed is None:
                raise TimeoutError('turn/completed ' + case)
            events = transcript[begin:]
            items = [v['params']['item'] for v in events if v.get('method') == 'item/completed']
            diffs = [v['params'] for v in events if v.get('method') == 'turn/diff/updated']
            after = (cwd / 'src/sample.txt').read_bytes()
            (evidence / 'after.bin').write_bytes(after)
            changed = after.decode('utf-8')
            results.append({'case': case, 'cwd': str(cwd), 'status': completed.get('status'),
                            'file_text': changed, 'items': items, 'turn_diffs': diffs,
                            'before_sha256': hashlib.sha256(before).hexdigest(),
                            'after_sha256': hashlib.sha256(after).hexdigest(),
                            'git_repository': False,
                            'notification_counts': dict(collections.Counter(v.get('method') for v in events if 'method' in v)),
                            'model_fixture_requests': current['step']})
        summary = {'version': version, 'root': str(root), 'local_model_fixture': True, 'results': results}
        (output / 'producer-results.json').write_text(json.dumps(summary, ensure_ascii=False, indent=2))
        print(json.dumps(summary, ensure_ascii=False, indent=2))
        assert results[0]['file_text'] == 'after shell\n'
        assert not any(i['type'] == 'fileChange' for i in results[0]['items'])
        assert results[0]['turn_diffs'] == []
        assert results[1]['file_text'] == 'after patch\n'
        assert any(i['type'] == 'fileChange' for i in results[1]['items'])
        assert len(results[1]['turn_diffs']) > 0
        print('PASS real shell write without fileChange or turnDiff; positive apply_patch control emits both.')
    finally:
        (output / 'app-server-notifications.jsonl').write_text(''.join(json.dumps(v, ensure_ascii=False) + '\n' for v in transcript))
        (output / 'local-provider-requests.json').write_text(json.dumps(requests, ensure_ascii=False, indent=2))
        (output / 'app-server-stderr.txt').write_text('\n'.join(stderr))
        if process.stdin:
            process.stdin.close()
        try:
            process.wait(timeout=4)
        except subprocess.TimeoutExpired:
            process.terminate()
            try:
                process.wait(timeout=3)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=3)
        server.shutdown()


if __name__ == '__main__':
    main()
