// Firefox fixture only: the SWT BrowserFunction is replaced with an event recorder.
(() => {
  const log = document.getElementById('log');
  const check = (ok, label) => { if (!ok) throw new Error(label); };
  const packet = {
    v: 1, epoch: 5, seq: 1, follow: true, lang: 'ja-JP',
    labels: {find: 'このページ内を検索', notFound: '一致なし', previous: '前の一致', next: '次の一致', close: '閉じる'},
    theme: {foreground: '#eeeef2', background: '#1a1c22', link: '#99ddee', dark: true, fontPt: 11},
    rows: [
      {id: 'one', role: 'assistant', label: 'Codex', blocks: [
        {kind: 'text', parts: ['日本語 🚀', {text: 'テスト', inline: true, link: 'file'}]},
        {kind: 'table', rows: [[['項目'], ['内容'], ['メモ']], [['長文日本語'.repeat(40)], ['a | b'], []]], copy: 'tsv'},
        {kind: 'code', info: 'java', closed: true, parts: ['class Example {}\n'], copy: 'code'}
      ]},
      {id: 'two', label: '進行中', role: 'assistant', text: '未完了\n~~~java\nabc'}
    ]
  };
  function checkSelectionOnCompletion() {
    const follow = packet.follow;
    // A visible selection in plain streaming text must still copy after
    // completion formats a later part of the same response.
    delete packet.focusRow;
    const phrase = '東京🚀とe\u0301';
    const initial = '先頭: ' + phrase + '\n';
    packet.follow = false;
    packet.rows = [{id: 'select-stream', role: 'assistant', text: initial}];
    send();
    const plain = log.querySelector('.prose').firstChild;
    const selected = window.getSelection();
    const start = initial.indexOf(phrase);
    selected.setBaseAndExtent(plain, start + phrase.length, plain, start);
    check(selected.toString() === phrase, 'backward Japanese, emoji and combining selection');
    packet.rows[0].text += '追記です';
    send();
    check(selected.toString() === phrase && selected.anchorNode === plain, 'stream append keeps selection');
    packet.rows[0] = {id: 'select-stream', role: 'assistant', blocks: [
      {kind: 'text', parts: ['先頭: 東京', {text: '🚀', inline: true}, 'とe\u0301\n']},
      {kind: 'code', info: '', parts: ['complete'], closed: true, copy: 'code-complete'}
    ]};
    send();
    check(selected.toString() === phrase, 'plain-to-Markdown completion keeps the same visible selection');
    check(selected.anchorNode !== plain && selected.anchorOffset === 3, 'selection remains backward after formatting');
    window.codexTranscript.copy();
    check(events.at(-1).type === 'copy' && events.at(-1).text === phrase, 'copy only the selected text after completion');
    selected.removeAllRanges();
    for (const switchThread of [false, true]) {
      packet.rows = [{id: 'select-stream', role: 'assistant', text: initial}];
      send();
      const before = log.querySelector('.prose').firstChild;
      selected.setBaseAndExtent(before, start, before, start + phrase.length);
      if (switchThread) packet.epoch++;
      // A changed prefix with the same phrase, or the same text in a
      // different thread, must not get an automatic selection.
      packet.rows[0] = {id: 'select-stream', role: 'assistant', blocks: [
        {kind: 'text', parts: [(switchThread ? '' : '変更: ') + initial]}
      ]};
      send();
      check(selected.isCollapsed, 'never restore from edited text or a different conversation');
    }
    packet.follow = follow;
  }
  function send(expected = 'ack') {
    const bytes = new TextEncoder().encode(JSON.stringify(packet));
    window.codexTranscript.receive(btoa(String.fromCharCode(...bytes)));
    check(events.at(-1).type === expected && events.at(-1).seq === packet.seq, expected);
    packet.seq++;
  }
  function checkTranscriptBytes() {
    // The history page can arrive as a large packet with multiple UTF-8 rows.
    // Neither decoder should need the per-byte callback on Uint8Array.from.
    const originalRows = packet.rows;
    const from = Uint8Array.from;
    const nativeBase64 = Object.getOwnPropertyDescriptor(Uint8Array, 'fromBase64');
    let perByteMaps = 0;
    Object.defineProperty(Uint8Array, 'from', {configurable: true, value(...args) {
      perByteMaps++;
      return from.apply(this, args);
    }});
    const unicode = '日本語 🚀 C:\\src\\Example.java#L42 目次\n'.repeat(280);
    try {
      packet.rows = Array.from({length: 4}, (_, index) => ({id: 'utf8-' + index, role: 'assistant', text: unicode}));
      send();
      check(log.textContent === unicode.repeat(4), 'UTF-8 snapshot round trip');
      // Exercise older SWT engines even in a browser that has a native decoder.
      if (nativeBase64) delete Uint8Array.fromBase64;
      packet.rows.at(-1).text += '終端 🌙';
      send();
      check(log.textContent === unicode.repeat(4) + '終端 🌙', 'fallback and incremental update preserve UTF-8');
      check(perByteMaps === 0, 'must not map each byte via Uint8Array.from');
    } finally {
      delete Uint8Array.from;
      if (nativeBase64) Object.defineProperty(Uint8Array, 'fromBase64', nativeBase64);
    }
    packet.rows = originalRows;
    send();
  }
  function code(info, parts, closed = true) {
    packet.rows = [{id: 'one', role: 'assistant', label: 'Codex',
      blocks: [{kind: 'code', parts, closed, info, copy: 'idcode'}]}];
    send();
    const node = log.querySelector('pre code');
    check(node.textContent === parts.map(p => p.text || p).join(''), 'exact code in ' + info);
    return node;
  }
  try {
    check(events[0].type === 'ready', 'ready');
    send();
    checkTranscriptBytes();
    check(document.documentElement.lang === 'ja-JP', 'page follows IDE locale');
    check(document.getElementById('next').getAttribute('aria-label') === '次の一致', 'search button name');
    check(log.querySelectorAll('td').length === 3 && log.querySelectorAll('th').length === 3, 'table');
    check(log.querySelector('pre code').textContent === 'class Example {}\n', 'no language label in code');
    check(log.querySelectorAll('pre').length === 1, 'no parsing of stream');
    const forced = matchMedia('(forced-colors: active)').matches;
    const styles = getComputedStyle(document.body);
    if (forced) check(styles.backgroundColor !== styles.color, 'system foreground and background');
    else check(styles.backgroundColor === 'rgb(26, 28, 34)', 'theme');
    const root = document.documentElement;
    const originalRows = packet.rows;
    const observer = new MutationObserver(() => {});
    observer.observe(root, {attributes: true, subtree: true,
      attributeFilter: ['style', 'lang', 'aria-label', 'placeholder', 'title']});
    packet.rows = originalRows.map(row => ({id: row.id, reuse: true}));
    let appearanceWrites = 0;
    for (let i = 0; i < 200; i++) {
      send();
      appearanceWrites += observer.takeRecords().length;
    }
    observer.disconnect();
    check(appearanceWrites === 0, 'unchanged appearance must not rewrite DOM attributes');
    const originalTheme = packet.theme;
    const originalLabels = packet.labels;
    packet.theme = {...packet.theme, background: '#ffffff', dark: false, fontPt: 13};
    packet.labels = {...packet.labels, next: 'Next result'};
    packet.lang = 'en';
    send();
    check(root.lang === 'en' && !root.classList.contains('dark')
      && root.style.getPropertyValue('--size') === '13pt'
      && root.style.getPropertyValue('--bg') === '#ffffff'
      && document.getElementById('next').getAttribute('aria-label') === 'Next result',
      'changed colors, locale, font size and labels take effect immediately');
    packet.rows = originalRows;
    packet.theme = originalTheme;
    packet.labels = originalLabels;
    packet.lang = 'ja-JP';
    send();
    check(document.documentElement.scrollWidth <= window.innerWidth, 'overflow');
    const key = (key, init = {}) =>
      document.activeElement.dispatchEvent(new KeyboardEvent('keydown', {key, bubbles: true, ...init}));
    const query = document.getElementById('query');
    const bar = document.getElementById('find');
    const count = document.getElementById('count');
    function search(term) {
      query.value = term;
      query.dispatchEvent(new Event('input'));
      return count.textContent;
    }
    log.focus();
    key('f', {ctrlKey: true});
    check(document.activeElement === query && !bar.hidden, 'Ctrl+F focus');
    if (forced) {
      const control = getComputedStyle(query);
      check(control.color !== control.backgroundColor && control.borderTopStyle === 'solid', 'forced colors input');
      check(getComputedStyle(log.querySelector('.keyword')).textDecorationLine === 'underline', 'contrast emphasis');
    }
    // Eclipse's global Copy/Select All commands use these public bridge functions,
    // not necessarily a DOM keydown. They must target the input, not the transcript.
    search('検索🚀の一部');
    query.setSelectionRange(2, 4);
    window.codexTranscript.selectAll();
    check(query.selectionStart === 0 && query.selectionEnd === query.value.length, 'workbench selects query only');
    query.setSelectionRange(2, 4);
    window.codexTranscript.copy();
    check(events.at(-1).type === 'copy' && events.at(-1).text === '🚀', 'workbench copies query selection');
    const beforeCopy = events.length;
    query.setSelectionRange(4, 4);
    window.codexTranscript.copy();
    check(events.length === beforeCopy, 'empty query selection leaves clipboard untouched');
    const menu = document.getElementById('menu');
    function openMenu(target) {
      target.dispatchEvent(new MouseEvent('contextmenu', {bubbles: true, cancelable: true}));
      check(!menu.hidden, 'custom context menu');
    }
    query.setSelectionRange(0, 2);
    openMenu(query);
    menu.firstChild.click();
    check(events.at(-1).text === '検索', 'context menu copies query selection');
    query.setSelectionRange(4, 4);
    openMenu(query);
    check(menu.firstChild.disabled, 'no copy with no selected input text');
    menu.children[1].click();
    check(document.activeElement === query && query.selectionStart === 0 &&
      query.selectionEnd === query.value.length, 'context menu selects query');
    openMenu(log);
    menu.children[1].click();
    check(window.getSelection().toString().includes('日本語'), 'log menu still selects transcript');
    window.codexTranscript.copy();
    check(events.at(-1).text.includes('日本語'), 'log command still copies transcript');
    window.getSelection().removeAllRanges();
    query.focus();
    check(search('長文日本語') === '1 / 40', 'Japanese search');
    key('Enter');
    check(count.textContent === '2 / 40', 'next');
    key('Enter', {shiftKey: true});
    check(count.textContent === '1 / 40', 'previous');
    document.getElementById('previous').click();
    check(count.textContent === '40 / 40', 'wrap');
    for (const modifier of [{ctrlKey: true}, {metaKey: true}]) {
      const position = scrollY;
      key('f', modifier);
      check(document.activeElement === query && query.selectionStart === 0 &&
        query.selectionEnd === query.value.length, 'find shortcut reselects the search text');
      check(count.textContent === '40 / 40' && scrollY === position,
        'refocusing search keeps the active match and scroll position');
    }
    key('Enter');
    check(count.textContent === '1 / 40', 'navigation still wraps after refocus');
    check(search('Class Example') === '1 / 1', 'search across lexical tokens');
    check(search('[.*]') === '一致なし', 'literal search');
    key('Escape');
    check(document.activeElement === log && bar.hidden, 'escape restores focus');
    key('f', {metaKey: true});
    check(document.activeElement === query && !bar.hidden, 'Cmd+F focus');
    document.getElementById('close').click();
    log.querySelector('.bar button').click();
    check(events.at(-1).id === 'tsv', 'copy tsv');
    const link = log.querySelector('[role=link]');
    link.click();
    check(events.at(-1).id === 'tsv', 'single click selection');
    link.dispatchEvent(new MouseEvent('click', {bubbles: true, ctrlKey: true}));
    check(events.at(-1).id === 'file', 'modified link');
    // Headless screenshots don't deliver trusted Tab events. Apply the
    // stylesheet's focus-visible rules to test-marked controls in this fixture,
    // retaining their place in the cascade and all media queries.
    const sheet = document.querySelector('style').sheet;
    const inserted = [];
    Array.from(sheet.cssRules).forEach((rule, i) => {
      if (!rule.cssText.includes(':focus-visible')) return;
      const index = i + inserted.length + 1;
      sheet.insertRule(rule.cssText.replaceAll(':focus-visible', '[data-keyboard-fixture]'), index);
      inserted.push(index);
    });
    const theme = packet.theme;
    const codeParts = packet.rows[0].blocks.at(-1).parts;
    codeParts.push({text: './Example.java', link: 'code-file'});
    const lume = color => color.match(/\d+/g).slice(0, 3).map(c => Number(c) / 255)
      .map(c => c <= .04045 ? c / 12.92 : ((c + .055) / 1.055) ** 2.4)
      .reduce((sum, c, i) => sum + c * [.2126, .7152, .0722][i], 0);
    for (const [dark, linkColor] of [[false, '#1f5dae'], [true, '#99ddee']]) {
      packet.theme = {...theme, dark, link: linkColor, codeBackground: '#161b22'};
      send();
      const pre = log.querySelector('pre');
      const codeLink = pre.querySelector('[role=link]');
      for (const target of [pre, codeLink]) {
        target.focus();
        target.dataset.keyboardFixture = '';
        const style = getComputedStyle(target);
        const foreground = lume(style.outlineColor), background = lume(getComputedStyle(pre).backgroundColor);
        const ratio = (Math.max(foreground, background) + .05) / (Math.min(foreground, background) + .05);
        check(document.activeElement === target && style.outlineStyle === 'solid' && (forced || ratio >= 3),
          'keyboard outline contrast on code in ' + (dark ? 'dark' : 'light') + ' theme: ' + ratio);
        if (forced) {
          const probe = document.createElement('span');
          probe.style.color = 'Highlight';
          document.body.appendChild(probe);
          check(style.outlineColor === getComputedStyle(probe).color, 'OS highlight color on code');
          probe.remove();
        }
        delete target.dataset.keyboardFixture;
      }
      key('Enter');
      check(events.at(-1).id === 'code-file', 'keyboard opens the focused code link');
    }
    inserted.reverse().forEach(index => sheet.deleteRule(index));
    codeParts.pop();
    packet.theme = theme;
    send();
    const first = log.firstChild;
    const stream = log.lastChild.querySelector('.prose').firstChild;
    packet.rows[0] = {id: 'one', reuse: true};
    packet.rows[1].text += '進行中の行';
    send();
    check(log.firstChild === first && log.lastChild.textContent.includes('進行中の行'), 'reuse');
    check(log.lastChild.querySelector('.prose').firstChild === stream, 'append in place');
    const stale = {...packet, seq: 1, epoch: 4, rows: []};
    window.codexTranscript.receive(btoa(String.fromCharCode(...new TextEncoder().encode(JSON.stringify(stale)))));
    check(log.firstChild === first, 'late packet from previous conversation ignored');
    packet.seq++;
    send('error');
    packet.rows[0] = {id: 'missing', reuse: true};
    send('error');

    // One Copy message button remains the same action across both a streaming
    // patch and the final Markdown paint, but its callback ID is renewed.
    packet.follow = false;
    packet.rows = [{id: 'focusing', role: 'assistant', text: '作成中',
      actions: [{kind: 'copyMessage', label: '発言をコピー', id: 'copy-before'}]}];
    send();
    log.querySelector('header button').focus();
    packet.rows[0].text += '追記';
    packet.rows[0].actions[0].id = 'copy-append';
    send();
    check(document.activeElement === log.querySelector('header button'), 'stream copy button keeps keyboard focus');
    document.activeElement.click();
    check(events.at(-1).id === 'copy-append', 'focused copy button calls the latest action');
    window.codexTranscript.find();
    check(document.activeElement === query, 'find from the copy button');
    packet.rows[0] = {id: 'focusing', role: 'assistant', blocks: [{kind: 'text', parts: ['完了した回答']}],
      actions: [{kind: 'copyMessage', label: '発言をコピー', id: 'copy-final'}]};
    send();
    check(document.activeElement === query, 'updating a row never steals active find focus');
    key('Escape');
    check(document.activeElement === log.querySelector('header button'), 'closing find restores final copy button');
    document.activeElement.click();
    check(events.at(-1).id === 'copy-final', 'restored button calls its new action');

    // Unlike Copy message, a generic action can mean something different
    // after an update. Move to the containing row instead of to that action.
    packet.rows[0].actions = [{kind: 'reply', label: '返答する', id: 'reply'}];
    send();
    log.querySelector('.tools button').focus();
    packet.rows[0].actions = [{kind: 'open', label: 'ファイルを開く', id: 'open'}];
    send();
    check(document.activeElement === log.firstChild && log.firstChild.tabIndex === -1,
      'a removed generic action restores the containing row, never the other action');
    // Code copy shares the message copy icon, but not its meaning.
    packet.rows = [{id: 'code-focus', role: 'assistant', actions: [{kind: 'copyMessage', label: '発言をコピー', id: 'copy-row'}],
      blocks: [{kind: 'code', info: 'java', closed: true, parts: ['int a;'], copy: 'code-focus-1'}]}];
    send();
    log.querySelector('.bar button').focus();
    packet.rows[0].blocks[0].copy = 'code-focus-2';
    send();
    check(document.activeElement === log.firstChild,
      'a replaced code copy button restores the row, never the message copy button');
    // Untitled code has no empty line above it: the button is inside the code.
    packet.rows = [{id: 'untitled', role: 'user', label: 'You', copyInBlock: true,
      actions: [{kind: 'copyMessage', label: '発言をコピー', id: 'copy-row'}],
      blocks: [{kind: 'code', info: '', closed: true, parts: ['長い行'.repeat(100)], copy: 'untitled-copy'}]}];
    send();
    const only = log.querySelectorAll('.copy-message');
    check(only.length === 1 && only[0].closest('.block'), 'a sole code block has one copy button');
    const surface = log.querySelector('.block pre');
    const inside = () => {
      const b = only[0].getBoundingClientRect(), p = surface.getBoundingClientRect();
      return b.top >= p.top && b.bottom <= p.bottom && b.left > p.left && b.right <= p.right;
    };
    check(surface.offsetTop <= 1 && inside(), 'copy button is inside the untitled code');
    surface.scrollLeft = surface.scrollWidth;
    check(surface.scrollLeft > 0 && inside(), 'copy button stays in the corner of scrolled code');
    const codeText = document.createRange();
    codeText.selectNodeContents(surface);
    check(codeText.getBoundingClientRect().right <= only[0].getBoundingClientRect().left + 1,
      'the end of a long line can scroll clear of the button');
    only[0].click();
    const copyEvent = events.at(-1);
    check(copyEvent.type === 'copyAction' && copyEvent.id === 'untitled-copy', 'code copy asks for a result');
    window.codexTranscript.copyResult(JSON.stringify({epoch: packet.epoch, request: copyEvent.request, success: true}));
    check(only[0].hasAttribute('data-copied'), 'code copy shows success');
    delete packet.rows[0].copyInBlock;
    send();
    check(log.querySelectorAll('header .copy-message').length === 1, 'other messages keep their own copy button');
    packet.rows = [{id: 'focusing', role: 'assistant', text: '', actions: [{kind: 'open', label: 'ファイルを開く', id: 'open'}]}];
    send();
    log.querySelector('.tools button').focus();
    packet.rows = [{id: 'new-page', role: 'assistant', text: '別のページ'}];
    send();
    check(document.activeElement === log, 'a removed row restores the log');

    const java = code('Java title', ['class X { /* ', {text: './File.java', link: 'file'}, ' */ final int year = 2026; }']);
    check(java.querySelectorAll('.keyword').length === 3, 'Java keywords');
    check(java.querySelectorAll('.comment').length === 2, 'comment around link');
    check(java.querySelector('.literal').textContent === '2026', 'Java number');
    check(java.querySelector('[role=link]').textContent === './File.java', 'code link');
    const beforeCopyLabels = packet.labels;
    packet.labels = {...packet.labels, copyCode: 'コードをコピー', copyTable: 'TSVをコピー', table: '表'};
    packet.rows = [{id: 'copy-labels', role: 'assistant', blocks: [
      {kind: 'code', info: 'java first', closed: true, parts: ['System.out.println(1);'], copy: 'code-1'},
      {kind: 'table', rows: [[['第一']]], copy: 'table-1'},
      {kind: 'code', info: 'java second', closed: true, parts: ['System.out.println(2);'], copy: 'code-2'},
      {kind: 'table', rows: [[['第二']]], copy: 'table-2'}
    ]}];
    send();
    const copies = Array.from(log.querySelectorAll('.bar button'));
    const copyNames = copies.map(b => b.getAttribute('aria-label') || b.textContent);
    check(new Set(copyNames).size === 4, 'the four named copy actions in one answer are distinguishable: ' + copyNames);
    check(copies.every((b, i) => copyNames[i].startsWith(b.title) && b.querySelector('svg')), 'icon button name starts with its tooltip');
    const tables = Array.from(log.querySelectorAll('.clip'));
    check(new Set(tables.map(t => t.getAttribute('aria-label'))).size === 2, 'the two table regions have different names');
    copies[2].focus();
    copies[2].click();
    check(document.activeElement === copies[2] && events.at(-1).id === 'code-2',
      'the second code copy action stays focusable and addresses its own code');
    packet.labels = beforeCopyLabels;
    check(code('javascript', ['const foo = "abc"; // コメント\n']).querySelector('.comment').textContent === '// コメント', 'JS');
    check(code('py', ["def foo(name):\n  return 'abc' # ok"]).querySelectorAll('.keyword').length === 2, 'Python');
    check(code('json', ['{"ok":true}']).querySelectorAll('.literal').length === 2, 'JSON');
    packet.rows = [{id: 'operation-disclosure', role: 'activity', label: '操作が1件', text: '',
      actions: [{id: 'open-operations', kind: 'action', label: '詳細を表示', expanded: false}]}];
    send();
    let details = log.querySelector('.tools button');
    check(details.getAttribute('aria-expanded') === 'false', 'collapsed operations expose a disclosure state');
    details.click();
    check(events.at(-1).id === 'open-operations', 'details is still an ordinary interactive button');
    packet.rows[0].text = '実行したコマンド';
    packet.rows[0].actions = [
      {id: 'close-operations', kind: 'action', label: '詳細を隠す', expanded: true},
      {id: 'open-command', kind: 'action', label: '実行したコマンド', expanded: false},
      {id: 'open-file', kind: 'action', label: 'ファイルを開く'}
    ];
    send();
    details = log.querySelector('.tools button');
    check(details.getAttribute('aria-expanded') === 'true', 'open operations expose an expanded state');
    check(details.nextSibling.getAttribute('aria-expanded') === 'false', 'nested operation starts collapsed');
    check(!details.nextSibling.nextSibling.hasAttribute('aria-expanded'), 'a file action is not a disclosure');

    check(!code('unknown', ['const foo = 5;']).children.length, 'unknown language');
    check(!code('java', ['final int year = 2;'], false).children.length, 'unclosed');
    checkSelectionOnCompletion();
    check(!code('java', ['final ' + 'a'.repeat(8192)]).children.length, 'length cap');
    packet.rows = [{id: 'files', role: 'assistant', label: 'Codex', blocks: [
      {kind: 'files', info: 'text', copy: 'copy-files',
        compare: {label: '差分を開く', title: 'Compare all', id: 'compare-all'},
        rows: [{status: 'M', path: 'src/File.java', tooltip: '/work/src/File.java', open: 'open-file',
          diff: {label: '差分', title: 'Compare src/File.java', id: 'compare'},
          reveal: {label: '表示', title: 'Reveal src/File.java', id: 'reveal'}}]}
    ]}];
    send();
    const files = log.querySelector('.change-file-block');
    const [diff, reveal] = files.querySelectorAll('.inline-file-action');
    check(diff.textContent === '差分' && diff.title === 'Compare src/File.java'
      && diff.getAttribute('aria-label') === '差分 src/File.java', 'file comparison');
    for (const [node, id] of [[diff, 'compare'], [reveal, 'reveal'],
      [files.querySelector('.change-file-path'), 'open-file'],
      [files.querySelector('.change-file-tools button'), 'compare-all']]) {
      node.click();
      check(events.at(-1).id === id, 'file list action ' + id);
    }
    const copyFiles = files.querySelector('.copy-file-list');
    check(copyFiles.querySelector('svg') && copyFiles.getAttribute('aria-label'), 'file list copy is a named icon');
    copyFiles.click();
    check(events.at(-1).type === 'copyAction' && events.at(-1).id === 'copy-files', 'file list copy');

    check(!code('java', ['static '.repeat(257)]).children.length, 'token cap');

    // With following off, an append must leave a reader inside the streamed row
    // at the same line, not anchor on the detached replacement node.
    packet.follow = false;
    packet.rows = [{id: 'stream', label: 'Codex', role: 'assistant', text: '行の途中で確認\n'.repeat(120)}];
    send();
    window.scrollTo(0, 175);
    const streaming = log.querySelector('.prose').firstChild;
    const range = document.createRange();
    range.setStart(streaming, 100);
    range.setEnd(streaming, 103);
    window.getSelection().removeAllRanges();
    window.getSelection().addRange(range);
    const position = window.scrollY;
    check(position > 0 && streaming.parentElement.getBoundingClientRect().top < 0, 'stream visible above fold');
    for (let i = 0; i < 3; i++) {
      packet.rows[0].text += '追加\n';
      send();
      check(log.querySelector('.prose').firstChild === streaming, 'retain stream node');
      check(window.getSelection().toString() === streaming.data.slice(100, 103), 'retain selected text');
      check(Math.abs(window.scrollY - position) < 2, 'stream changed reading position: ' + position + ' -> ' + window.scrollY);
    }
    packet.follow = true;
    send();
    check(Math.abs(document.documentElement.scrollHeight - innerHeight - scrollY) < 2, 'auto-follow still reaches end');

    const rows = Array.from({length: 100}, () => [['A'], ['B'], ['C'], ['D']]);
    packet.rows = Array.from({length: 7}, (_, i) => ({id: 'M' + i, role: 'assistant', label: 'Codex',
      blocks: [{kind: 'table', rows, copy: 'id'}]}));
    send();
    check(!log.querySelector('table') && log.querySelectorAll('pre').length === 7, 'bounded DOM');

    // A continuation keeps the same page search open but focuses the new slice.
    const oldPage = {rows: packet.rows, follow: packet.follow, theme: packet.theme,
      labels: packet.labels, lang: packet.lang};
    packet.rows = [{id: 'before-continuation', role: 'assistant', label: '最初', text: '最初の部分'}];
    delete packet.focusRow;
    packet.follow = false;
    send();
    window.codexTranscript.find();
    check(search('最初の部分') === '1 / 1', 'seed the continuation query');
    packet.focusRow = 'continuation';
    for (const [lang, notFound] of [['ja-JP', '一致なし'], ['en-US', 'No matches']]) {
      packet.lang = lang;
      packet.labels = {...oldPage.labels, notFound};
      for (const [dark, fontPt] of [[false, 11], [false, 24], [true, 11], [true, 24]]) {
        packet.theme = {...packet.theme, dark, fontPt,
          background: dark ? '#1a1c22' : '#fffafa', foreground: dark ? '#eeeef2' : '#252833'};
        packet.rows = [{id: 'continuation', role: 'assistant', label: '続き',
          text: ('見出しに続く長い回答\n').repeat(80)}];
        send();
        const heading = log.querySelector('h2');
        const header = heading.getBoundingClientRect();
        const searchBottom = bar.getBoundingClientRect().bottom;
        check(count.textContent === notFound, 'localized status is still visible');
        check(!bar.hidden && document.activeElement === heading.closest('article'),
          'continuation keeps search open and focuses the displayed row');
        check(header.top >= searchBottom - 1 && header.bottom <= innerHeight &&
          heading.contains(document.elementFromPoint(header.left + 1, header.top + 1)),
          'focused heading is not covered by search at ' + fontPt + (dark ? 'pt dark (' : 'pt light (') +
          Math.round(header.top) + ' < ' + Math.round(searchBottom) + 'px)');
      }
    }
    key('Escape');
    delete packet.focusRow;
    Object.assign(packet, oldPage);
    send();

    const latest = () => events.filter(e => e.type === 'latest').length;
    const scroll = top => {
      window.scrollTo(0, top);
      for (let i = 0; i < 40; i++) window.dispatchEvent(new Event('scroll'));
    };
    const before = latest();
    scroll(0);
    scroll(document.documentElement.scrollHeight);
    check(latest() === before + 1, 'notify once per transition to bottom');
    // Closing Find after its result moved down a long transcript must not leave
    // a now off-screen action hot. Keep the original action for nearby results.
    const previousRows = packet.rows;
    const wasFollowing = packet.follow;
    packet.rows = [
      {id: 'old-answer', role: 'assistant', text: '先頭の回答',
        actions: [{id: 'old-copy', kind: 'copyMessage', label: 'コピー'}]},
      {id: 'search-gap', role: 'assistant', text: '長い説明\n'.repeat(120)},
      {id: 'found-answer', role: 'assistant', text: '探している日本語',
        actions: [{id: 'found-copy', kind: 'copyMessage', label: 'コピー'}]},
      {id: 'search-later', role: 'assistant', text: '続きの説明\n'.repeat(100)}
    ];
    delete packet.focusRow;
    packet.follow = false;
    const fontPt = packet.theme.fontPt;
    packet.theme.fontPt = 24;
    send();
    scroll(0);
    const original = log.firstElementChild.querySelector('header button');
    const result = log.children[2];
    original.focus();
    window.codexTranscript.find();
    check(search('先頭の回答') === '1 / 1', 'nearby Japanese search exit fixture');
    document.getElementById('close').click();
    check(document.activeElement === original, 'visible origin retains focus');
    window.codexTranscript.find();
    check(search('探している日本語') === '1 / 1', 'distant Japanese search exit fixture');
    check(original.getBoundingClientRect().bottom < 0, 'old copy control is offscreen');
    const readingTop = window.scrollY;
    key('Escape');
    check(document.activeElement === result && result.tabIndex === -1
      && result.getBoundingClientRect().bottom > 0, 'Escape focuses the visible response instead of the old action');
    check(Math.abs(window.scrollY - readingTop) < 2, 'closing Find does not jump to the old action');
    original.focus();
    window.codexTranscript.find();
    check(search('探している日本語') === '1 / 1', 'find before manually scrolling away');
    scroll(document.documentElement.scrollHeight);
    document.getElementById('close').click();
    check(document.activeElement === log, 'if both origin and result are hidden, focus the transcript');
    packet.theme.fontPt = fontPt;
    packet.rows = previousRows;
    packet.follow = wasFollowing;

    packet.focusRow = 'M1';
    send();
    check(document.activeElement === log.children[1] && document.activeElement.tabIndex === -1, 'page action focus');
    window.codexTranscript.find();
    check(search('長文日本語') === '一致なし', 'only visible page searched');
    key('Escape');
    // Reopening search in this conversation retains the query. A different
    // conversation must not inherit even a previously dismissed query.
    window.codexTranscript.find();
    check(query.value === '長文日本語', 'same conversation search retained');
    key('Escape');
    packet.epoch++;
    packet.rows = [{id: 'reset', role: 'assistant', text: '次の会話'}];
    send();
    check(bar.hidden && !query.value && !count.textContent, 'hidden query cleared on reset');
    window.codexTranscript.find();
    check(search('次の会話') === '1 / 1', 'new conversation search');
    send();
    check(!bar.hidden && query.value === '次の会話' && count.textContent === '1 / 1',
        'same conversation search survives a paint');
    packet.epoch++;
    send();
    check(bar.hidden && !query.value && !count.textContent, 'open query cleared on reset');
    packet.rows = [{id: 'too-many-controls', role: 'history', actions: Array.from({length: 2500},
      () => ({id: '1', label: 'A'}))}];
    send('error');
    check(events.at(-1).reason === 'limit', 'DOM limit feedback');
    packet.follow = false;
    const matchRow = (id, context) => ({id, role: 'assistant', text: '一致 ' + context});
    packet.rows = [matchRow('older', '古い行'), matchRow('reading', '読んでいる行'), matchRow('newest', '新しい行')];
    send();
    window.codexTranscript.find();
    check(search('一致') === '1 / 3', 'three visible search results');
    key('Enter');
    check(count.textContent === '2 / 3', 'select the middle result');
    packet.rows = [{id: 'reading', reuse: true}, {id: 'newest', reuse: true}];
    send();
    check(count.textContent === '1 / 2', 'rolling window keeps the selected result after an older row is dropped');
    packet.rows = [matchRow('backfill', '補足'), matchRow('reading', '読んでいる行'), {id: 'newest', reuse: true}];
    send();
    check(count.textContent === '2 / 3', 'keeps the result when a preceding row appears and the selected row is repainted');
    packet.rows = [{id: 'backfill', reuse: true}, {id: 'newest', reuse: true}];
    send();
    check(count.textContent === '2 / 2', 'missing result advances to the next available result');
    packet.rows = [{id: 'backfill', reuse: true}];
    send();
    check(count.textContent === '1 / 1', 'when the last result leaves the nearest remaining result is selected');
    packet.rows = [{id: 'no-match', role: 'assistant', text: 'なし'}];
    send();
    check(count.textContent === '一致なし', 'no stale result remains after leaving the page');
    key('Escape');
    // Resizing a long, single answer should keep the table row being read.
    delete packet.focusRow;
    packet.follow = false;
    packet.theme = {...packet.theme, font: 'sans-serif', fontPt: 10, codePt: 10};
    packet.rows = [{id: 'font-test', role: 'assistant', blocks: [
      {kind: 'text', parts: ['本文 ', {text: 'inline', inline: true}]},
      {kind: 'table', rows: Array.from({length: 70}, (_, i) => [[String(i)], ['text']]), copy: 'tsv'}
    ]}];
    send();
    const reading = log.querySelectorAll('tbody tr')[15];
    window.scrollBy(0, reading.getBoundingClientRect().top);
    const fontRowTop = reading.getBoundingClientRect().top;
    packet.rows = [{id: 'font-test', reuse: true}];
    packet.theme = {...packet.theme, font: 'serif', fontPt: 16, codePt: 16};
    send();
    check(['.prose', '.prose code', 'th', 'td'].every(sel =>
      getComputedStyle(log.querySelector(sel)).fontFamily === getComputedStyle(document.body).fontFamily),
      'system font shared by prose, inline code and table');
    check(Math.abs(reading.getBoundingClientRect().top - fontRowTop) < 3,
      'system font resize moved the visible row by ' + (reading.getBoundingClientRect().top - fontRowTop));
    window.dump('TRANSCRIPT FIXTURE PASS ' + (forced ? 'forced' : 'normal') + '\n');
  } catch (e) {
    window.dump('TRANSCRIPT FIXTURE FAIL: ' + e + ' ' + e.stack + '\n');
  }
})();
