(() => {
  'use strict';
  const log = document.getElementById('log');
  const menu = document.getElementById('menu');
  const threadTools = document.getElementById('thread-tools');
  const threadCopy = document.getElementById('copy-thread');
  const copyFeedback = document.getElementById('copy-feedback');
  const defaults = {
    copySelection: 'Copy', selectAll: 'Select all', openLink: 'Ctrl/Cmd+click or double-click to open',
    find: 'Find on this page', next: 'Next match', previous: 'Previous match', close: 'Close search',
    notFound: 'No matches', copyCode: 'Copy code', copyTable: 'Copy TSV', table: 'Table',
    copied: 'Copied to clipboard', copyFailed: 'Nothing was copied'
  };
  let labels = defaults;
  let labelLanguage = null, labelOverrides = null, appliedTheme = null;
  let rows = new Map();
  let epoch = -1, seq = 0;
  let menuFocus = null, menuTarget = null;
  const send = (type, fields) => window.codexTranscriptEvent(JSON.stringify({v: 1, type, epoch, seq, ...fields}));
  const fire = id => send('action', {id});
  const ready = () => {
    if (typeof window.codexTranscriptEvent === 'function') send('ready');
  };

  let copyRequest = 0, pendingCopy = null, copyTimer = 0;

  function copyIcon(copied) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    svg.setAttribute('focusable', 'false');
    const path = document.createElementNS(svg.namespaceURI, 'path');
    path.setAttribute('fill', 'none');
    path.setAttribute('stroke', 'currentColor');
    path.setAttribute('stroke-width', '1.8');
    path.setAttribute('stroke-linecap', 'round');
    path.setAttribute('stroke-linejoin', 'round');
    path.setAttribute('d', copied ? 'M5 12l4 4L19 6' :
      'M8 5H5v16h14V5h-3 M8 3h8v5H8z M8 12h8 M8 16h6');
    svg.appendChild(path);
    return svg;
  }

  function resetCopyFeedback() {
    clearTimeout(copyTimer);
    const previous = pendingCopy?.node;
    if (previous?.hasAttribute('data-copied')) {
      previous.removeAttribute('data-copied');
      if (previous.classList.contains('copy-message')) previous.replaceChildren(copyIcon(false));
    }
    pendingCopy = null;
    copyFeedback.textContent = '';
    copyFeedback.removeAttribute('data-failed');
  }

  function requestCopy(id, node) {
    resetCopyFeedback();
    pendingCopy = {id, node, request: ++copyRequest, epoch};
    send('copyAction', {id, request: copyRequest});
  }

  function copyResult(json) {
    if (!json || !pendingCopy) return;
    const result = JSON.parse(json);
    const request = pendingCopy;
    if (result.epoch !== epoch || result.epoch !== request.epoch || result.request !== request.request) return;
    copyFeedback.textContent = result.success ? labels.copied : labels.copyFailed;
    copyFeedback.toggleAttribute('data-failed', !result.success);
    if (result.success && request.node?.isConnected) {
      request.node.setAttribute('data-copied', '');
      if (request.node.classList.contains('copy-message')) request.node.replaceChildren(copyIcon(true));
    }
    copyTimer = setTimeout(resetCopyFeedback, result.success ? 1500 : 5000);
  }

  threadCopy.onclick = () => requestCopy('thread', threadCopy);

  function firstVisibleRow() {
    const top = search.hidden ? 0 : search.getBoundingClientRect().bottom;
    for (const [id, {row, node}] of rows) {
      if (row.role === 'history') continue;
      const bounds = node.getBoundingClientRect();
      if (bounds.bottom > top && bounds.top < innerHeight) return id;
    }
    return null;
  }

  function element(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text != null) node.textContent = text;
    return node;
  }

  function button(label, title, action) {
    const node = element('button', '', label);
    node.type = 'button';
    node.title = title || label;
    node.onclick = action;
    return node;
  }

  // Same clipboard icon as the message copy button; label stays for AT/tooltip.
  function iconButton(title, label, action) {
    const node = button('', title, action);
    node.classList.add('copy-message');
    node.setAttribute('aria-label', label);
    node.replaceChildren(copyIcon(false));
    return node;
  }

  const transcriptDecoder = new TextDecoder('utf-8', {fatal: true});

  function transcriptBytes(encoded) {
    if (typeof Uint8Array.fromBase64 === 'function') return Uint8Array.fromBase64(encoded);
    // Older SWT web engines can still decode with atob. Fill the bytes directly
    // without Uint8Array.from's per-character iterator, callback and staging array.
    const raw = atob(encoded);
    const bytes = new Uint8Array(raw.length);
    for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
    return bytes;
  }

  function inline(parent, parts) {
    for (const part of parts) {
      if (typeof part === 'string') {
        parent.appendChild(document.createTextNode(part));
        continue;
      }
      const node = element(part.inline ? 'code' : 'span', '', part.text);
      if (part.link) {
        node.setAttribute('role', 'link');
        node.tabIndex = 0;
        node.title = labels.openLink;
        node.onclick = event => {
          const modified = event.ctrlKey || event.metaKey;
          if (modified ? event.detail <= 1 : event.detail === 2) fire(part.link);
        };
        node.onkeydown = event => {
          if (event.key === 'Enter' && !event.repeat) fire(part.link);
        };
      }
      parent.appendChild(node);
    }
  }

  function tableNode(rows, label) {
    const viewport = element('div', 'clip');
    viewport.tabIndex = 0;
    viewport.setAttribute('role', 'region');
    viewport.setAttribute('aria-label', label);
    const table = element('table');
    const head = table.createTHead();
    const body = table.createTBody();
    rows.forEach((row, i) => {
      const tr = (i === 0 ? head : body).insertRow();
      for (const parts of row) {
        const cell = element(i ? 'td' : 'th');
        if (!i) cell.scope = 'col';
        inline(cell, parts);
        tr.appendChild(cell);
      }
    });
    viewport.appendChild(table);
    return viewport;
  }

  // A small lexical aid, not a language parser. Never guess languages or
  // interpret returned markup. Each span is cut from the original text node.
  const keywords = new Map([
    ['java', 'abstract assert boolean break byte case catch char class continue default do double else enum extends final finally float for if implements import instanceof int interface long native new package private protected public record return short static strictfp super switch synchronized this throw throws transient try var void volatile while yield'],
    ['js', 'as async await break case catch class const continue default delete do else export extends finally for from function if import in instanceof let new of return static super switch this throw try typeof var void while yield'],
    ['python', 'and as assert async await break case class continue def del elif else except finally for from global if import in is lambda match nonlocal not or pass raise return try while with yield'],
    ['json', '']
  ].map(([name, words]) => [name, new Set(words.split(' '))]));

  function highlight(code, block) {
    if (!block.closed) return;
    const name = block.info.split(/\s+/, 1)[0].toLowerCase();
    const lang = name === 'javascript' ? 'js' : name === 'py' ? 'python' : name;
    const words = keywords.get(lang);
    if (!words) return;
    const source = code.textContent;
    if (source.length > 8192) return;

    // Consume quoted strings and comments before identifiers. Scanning whole
    // lines first would lose the multiline state across clickable file links.
    const tokens = [];
    const python = lang === 'python';
    const literal = python ? /^(?:True|False|None)$/ : /^(?:true|false|null)$/;
    const scan = /[a-zA-Z_$][\w$]*|\d+(?:\.\d+)?(?:[eE][+-]?\d+)?|["'\x60]|\/\/|\/\*|#/g;
    let match;
    while ((match = scan.exec(source))) {
      let kind;
      const token = match[0];
      if (token === '"' || (token === "'" && lang !== 'json') || (token === '\x60' && lang === 'js')) {
        kind = 'literal';
        const triple = python && source.startsWith(token.repeat(3), match.index);
        const end = triple ? token.repeat(3) : token;
        if (triple) scan.lastIndex += 2;
        while (scan.lastIndex < source.length) {
          const ch = source[scan.lastIndex];
          if (source.startsWith(end, scan.lastIndex)) {
            scan.lastIndex += end.length;
            break;
          }
          if (ch === '\n' && !triple && token !== '\x60') break;
          scan.lastIndex += ch === '\\' ? 2 : 1;
        }
      } else if (token === (python ? '#' : '//') && lang !== 'json') {
        kind = 'comment';
        const at = source.indexOf('\n', scan.lastIndex);
        scan.lastIndex = at < 0 ? source.length : at;
      } else if (token === '/*' && (lang === 'java' || lang === 'js')) {
        kind = 'comment';
        const at = source.indexOf('*/', scan.lastIndex);
        scan.lastIndex = at < 0 ? source.length : at + 2;
      } else if (literal.test(token) || /^\d/.test(token)) kind = 'literal';
      else if (words.has(token)) kind = 'keyword';
      if (kind) tokens.push({start: match.index, end: scan.lastIndex, kind});
      if (tokens.length > 256) return;
    }

    let from = 0, next = 0;
    for (const child of Array.from(code.childNodes)) {
      const text = child.textContent;
      const end = from + text.length;
      // Links keep their original action, appearance and accessible name.
      if (child.nodeType === Node.TEXT_NODE) {
        let cursor = from;
        const fragment = document.createDocumentFragment();
        while (next < tokens.length && tokens[next].start < end) {
          const token = tokens[next];
          if (token.end > from) {
            const start = Math.max(token.start, from);
            if (cursor < start) fragment.appendChild(document.createTextNode(source.slice(cursor, start)));
            cursor = Math.min(end, token.end);
            fragment.appendChild(element('span', token.kind, source.slice(start, cursor)));
          }
          if (token.end > end) break;
          next++;
        }
        if (cursor > from) {
          if (cursor < end) fragment.appendChild(document.createTextNode(source.slice(cursor, end)));
          child.replaceWith(fragment);
        }
      }
      from = end;
    }
  }

  function fileBlock(block) {
    const container = element('div', 'block change-file-block');
    const toolbar = element('div', 'bar');
    const tools = element('span', 'change-file-tools');
    toolbar.appendChild(element('span', '', block.info));
    const compare = block.compare;
    tools.appendChild(button(compare.label, compare.title, () => fire(compare.id)));
    const copy = iconButton(labels.copyCode, labels.copyCode, () => requestCopy(block.copy, copy));
    copy.classList.add('copy-file-list');
    tools.appendChild(copy);
    toolbar.appendChild(tools);
    container.appendChild(toolbar);

    const pre = element('pre');
    const code = element('code');
    pre.setAttribute('role', 'region');
    pre.setAttribute('aria-label', labels.changedFiles);
    for (const file of block.rows) {
      const row = element('span', 'change-file-row');
      row.appendChild(element('span', 'change-file-status', file.status + ' '));
      const path = element('span', 'change-file-path', file.path);
      path.setAttribute('role', 'link');
      path.tabIndex = 0;
      path.title = file.tooltip;
      path.onclick = () => fire(file.open);
      path.onkeydown = event => {
        if (event.key === 'Enter' && !event.repeat) fire(file.open);
      };
      row.appendChild(path);
      if (file.detail) row.appendChild(document.createTextNode(file.detail));
      const actions = element('span', 'change-file-actions');
      for (const entry of [file.diff, file.reveal]) {
        const control = button(entry.label, entry.title, () => fire(entry.id));
        control.className = 'inline-file-action';
        control.setAttribute('aria-label', entry.label + ' ' + file.path);
        actions.appendChild(control);
      }
      row.appendChild(actions);
      code.appendChild(row);
    }
    pre.appendChild(code);
    container.appendChild(pre);
    return container;
  }

  function renderBlock(block, compact, position, total) {
    if (block.kind === 'files') return fileBlock(block);
    if (block.kind === 'text') {
      const prose = element('div', 'prose');
      inline(prose, block.parts);
      return prose;
    }
    const container = element('div', 'block');
    const toolbar = element('div', 'bar');
    const table = block.kind === 'table';
    const title = table ? labels.table : block.info;
    const language = table ? '' : block.info.trim().split(/\s+/, 1)[0].slice(0, 32);
    // Distinguish duplicate operations in one answer without replacing
    // their visible, localized names for voice and keyboard users.
    const context = total > 1 ? ' (' + position + '/' + total + (language ? ', ' + language : '') + ')' : '';
    const copyLabel = table ? labels.copyTable : labels.copyCode;
    const copy = iconButton(copyLabel, copyLabel + context, () => requestCopy(block.copy, copy));
    // Without a title the button sits on the code instead of on an empty line.
    if (table || title.trim()) toolbar.appendChild(element('span', '', title));
    else container.classList.add('untitled');
    toolbar.appendChild(copy);
    container.appendChild(toolbar);
    if (table && block.rows && !compact) {
      container.appendChild(tableNode(block.rows, labels.table + context));
    } else {
      const pre = element('pre');
      pre.tabIndex = 0;
      if (table) {
        pre.setAttribute('role', 'region');
        pre.setAttribute('aria-label', labels.table + context);
        if (block.parts) inline(pre, block.parts);
        else {
          const parts = [];
          for (const row of block.rows) {
            row.forEach((cell, i) => {
              if (i) parts.push('\t');
              parts.push(...cell);
            });
            parts.push('\n');
          }
          inline(pre, parts);
          pre.normalize();
        }
      } else {
        const code = element('code');
        inline(code, block.parts);
        if (!compact) highlight(code, block);
        pre.appendChild(code);
      }
      container.appendChild(pre);
    }
    return container;
  }

  function selectionOnCompletion(next) {
    const selection = window.getSelection();
    if (!selection || selection.isCollapsed || selection.rangeCount !== 1
        || typeof selection.setBaseAndExtent !== 'function') return null;
    const text = selection.anchorNode;
    if (text !== selection.focusNode || text?.nodeType !== Node.TEXT_NODE
        || !text.parentElement?.classList.contains('prose')) return null;
    const article = text.parentElement.parentElement;
    for (const [id, old] of rows) {
      if (old.node !== article) continue;
      const ready = next.get(id);
      if (old.row.blocks || ready?.row.blocks?.[0]?.kind !== 'text' || ready.row.role !== old.row.role) return null;
      const prose = ready.node.querySelector('.prose');
      const ending = Math.max(selection.anchorOffset, selection.focusOffset);
      // Don't find a similar phrase elsewhere. The visible prefix through the
      // actual selection must still be identical after the Markdown paint.
      if (!prose?.textContent.startsWith(text.data.slice(0, ending))) return null;
      function point(offset) {
        const walker = document.createTreeWalker(prose, NodeFilter.SHOW_TEXT);
        let leaf;
        while ((leaf = walker.nextNode())) {
          if (offset <= leaf.length) return [leaf, offset];
          offset -= leaf.length;
        }
        return null;
      }
      const anchor = point(selection.anchorOffset);
      const focus = point(selection.focusOffset);
      if (anchor && focus) return () => selection.setBaseAndExtent(...anchor, ...focus);
      break;
    }
    return null;
  }

  // Count each changed row only once. A full page cannot retain an unbounded DOM.
  const maxNodes = 5000;
  function renderRow(row, compact = false) {
    const node = element('article', row.role);
    node.dataset.rowId = row.id;
    const header = element('header');
    const tools = element('div', 'tools');
    if (row.label) header.appendChild(element('h2', '', row.label));
    for (const a of row.actions || []) {
      if (a.kind === 'copyConversation') continue;
      // The only code block already has a button for the same contents.
      if (a.kind === 'copyMessage' && row.copyInBlock) continue;
      const action = button(a.label, a.title, () => a.kind === 'copyFiles' ? requestCopy(a.id, action) : fire(a.id));
      if (a.kind === 'copyMessage') {
        action.className = 'copy-message';
        action.setAttribute('aria-label', a.label);
        action.replaceChildren(copyIcon(false));
        action.onclick = () => requestCopy(a.id, action);
        header.appendChild(action);
      } else tools.appendChild(action);
    }
    if (header.childElementCount) node.appendChild(header);
    if (row.blocks) {
      let codeCount = 0, tableCount = 0, codeIndex = 0, tableIndex = 0;
      for (const block of row.blocks) {
        if (block.kind === 'table') tableCount++;
        else if (block.kind === 'code') codeCount++;
      }
      for (const block of row.blocks) {
        const table = block.kind === 'table';
        const index = table ? ++tableIndex : block.kind === 'code' ? ++codeIndex : 0;
        node.appendChild(renderBlock(block, compact, index, table ? tableCount : codeCount));
      }
    } else {
      node.appendChild(element('div', 'prose', row.text));
    }
    if (row.role === 'activity') {
      // States come from Java, not localized labels or the disclosure glyph.
      // Copy actions, if present, are not rendered in this button group.
      let index = 0;
      for (const a of row.actions || []) {
        if (a.kind === 'copyMessage' || a.kind === 'copyConversation') continue;
        const control = tools.children[index++];
        if (typeof a.expanded === 'boolean') control.setAttribute('aria-expanded', String(a.expanded));
      }
    }
    if (tools.childElementCount) node.appendChild(tools);
    const walker = document.createTreeWalker(node, NodeFilter.SHOW_ALL);
    let size = 1;
    while (walker.nextNode()) size++;
    return {row, node, size};
  }

  // Use binary FontFace sources, not URLs. Fonts never enter the shell, scripts
  // or transcript packets. Paint with Eclipse's font before requesting any data.
  let fonts;
  const pause = ms => new Promise(resolve => setTimeout(resolve, ms));

  // Free the Java-side transfer when this view gives up, so late data is not held.
  async function readFont(state, weight) {
    let ok;
    try {
      ok = await fetchFont(state, weight);
    } finally {
      if (!ok && fonts === state) {
        try { window.codexTranscriptEvent(JSON.stringify({v: 1, type: 'font', weight, offset: 0, release: true})); }
        catch (_) { /* optional asset channel */ }
      }
    }
    return ok;
  }

  async function fetchFont(state, weight) {
    let bytes, offset = 0, retries = 0;
    do {
      // A BrowserFunction can be a synchronous WebKit round trip. Yield between
      // calls so a large CJK face cannot monopolise the native event loop.
      await pause(retries ? 25 : 0);
      if (fonts !== state) return;
      const result = window.codexTranscriptEvent(JSON.stringify({v: 1, type: 'font', weight, offset}));
      if (result === '' && ++retries <= 100) continue;
      if (!result || typeof result !== 'string' || result.length > 65536) return;
      const colon = result.indexOf(':');
      const length = Number(result.slice(0, colon));
      if (colon < 1 || !Number.isSafeInteger(length) || length < 1 || length > 8 * 1024 * 1024) return;
      if (!bytes) bytes = new Uint8Array(length);
      const chunk = atob(result.slice(colon + 1));
      if (bytes.length !== length || chunk.length !== Math.min(48000, length - offset)) return;
      for (let i = 0; i < chunk.length; i++) bytes[offset++] = chunk.charCodeAt(i);
      retries = 0;
    } while (!bytes || offset < bytes.length);
    const face = new FontFace('Codex Transcript Mono', bytes.buffer, {weight: String(weight)});
    await face.load();
    if (fonts !== state) return;
    reflowFont(() => {
      document.fonts.add(face);
      state.loaded.push(face);
      document.documentElement.classList.add('bundled-mono');
    });
    return true;
  }

  // Match exact displayed content when a snapshot rebuilds the same block.
  // A new page or changed content must not pick up an unrelated scroll position.
  function sameHorizontalBlock(before, after) {
    if (before === after) return true;
    if (before.tagName !== after.tagName) return false;
    if (before.tagName === 'PRE') return before.firstElementChild?.tagName === after.firstElementChild?.tagName
      && before.textContent === after.textContent;
    const first = before.querySelector('table').rows;
    const second = after.querySelector('table').rows;
    return first.length === second.length && Array.from(first).every((row, i) => {
      const cells = second[i].cells;
      return row.cells.length === cells.length
        && Array.from(row.cells).every((cell, j) => cell.textContent === cells[j].textContent);
    });
  }

  function captureHorizontal(before, after, anchors) {
    const from = before.querySelectorAll('.clip, pre');
    const to = before === after ? from : after.querySelectorAll('.clip, pre');
    if (from.length !== to.length) return;
    for (let i = 0; i < from.length; i++) {
      const box = from[i], next = to[i], left = box.scrollLeft;
      if (left <= 0 || !sameHorizontalBlock(box, next)) continue;
      const width = box.scrollWidth;
      const end = width - box.clientWidth - left <= 1;
      let column = -1, within = 0;
      const headings = !end && box.querySelector('thead tr')?.cells;
      if (headings) {
        const edge = box.getBoundingClientRect().left + box.clientLeft;
        for (let j = 0; j < headings.length; j++) {
          const rect = headings[j].getBoundingClientRect();
          if (rect.right > edge && rect.width > 0) {
            column = j;
            within = Math.max(0, edge - rect.left) / rect.width;
            break;
          }
        }
      }
      anchors.push({next, left, width, end, column, within});
    }
  }

  function restoreHorizontal(anchors) {
    for (const {next, left, width, end, column, within} of anchors) {
      if (!next.isConnected) continue;
      if (end) {
        next.scrollLeft = next.scrollWidth - next.clientWidth;
        continue;
      }
      const heading = column >= 0 && next.querySelector('thead tr')?.cells[column];
      if (heading) {
        const cell = heading.getBoundingClientRect();
        const edge = next.getBoundingClientRect().left + next.clientLeft;
        next.scrollLeft += cell.left + within * cell.width - edge;
      } else {
        // Text in a code frame uses the selected monospace font. Scale the
        // offset with its rendered extent rather than keeping stale pixels.
        next.scrollLeft = left * next.scrollWidth / width;
      }
    }
  }

  let horizontalTheme = null;
  function captureHorizontalUpdate(next, packet, same) {
    const anchors = [];
    if (!same) return anchors;
    const theme = packet.theme;
    const resize = theme && (!horizontalTheme || theme.codePt !== horizontalTheme.codePt
      || theme.codeFont !== horizontalTheme.codeFont || theme.fontUnit !== horizontalTheme.fontUnit
      || theme.fontPt !== horizontalTheme.fontPt || theme.font !== horizontalTheme.font);
    for (const [id, old] of rows) {
      const updated = next.get(id);
      if (id === packet.focusRow || !old.row.blocks || !updated?.row.blocks || old.row.role !== updated.row.role
          || (!resize && old === updated)) continue;
      captureHorizontal(old.node, updated.node, anchors);
    }
    return anchors;
  }

  // Preserve the nearest visible element, not just the message heading:
  // a table in the same answer can grow by hundreds of pixels above it.
  function readingPosition(root) {
    const edge = (search.hidden ? 0 : search.offsetHeight) + 1;
    const visible = node => node.getBoundingClientRect().bottom > edge;
    let node = root;
    for (let child; (child = Array.from(node.children).find(visible)); ) node = child;
    return {node, top: node.getBoundingClientRect().top};
  }

  // Loading a face and switching back to Eclipse can both resize old messages.
  function reflowFont(change) {
    // A page that fits the window is "at the end" only trivially; follow only a
    // reader who could already scroll and was really at the bottom.
    const follow = search.hidden && isAtEnd() && document.documentElement.scrollHeight > innerHeight + 1;
    const anchor = !follow && readingPosition(log);
    const horizontal = [];
    captureHorizontal(log, log, horizontal);
    change();
    restoreHorizontal(horizontal);
    if (follow) window.scrollTo(0, document.documentElement.scrollHeight);
    else if (anchor) window.scrollBy(0, anchor.node.getBoundingClientRect().top - anchor.top);
    atEnd = isAtEnd();
  }

  function updateFonts(enabled) {
    if (!enabled) {
      if (fonts) {
        const loaded = fonts.loaded;
        fonts = null;
        if (loaded.length) reflowFont(() => {
          document.documentElement.classList.remove('bundled-mono');
          for (const face of loaded) document.fonts.delete(face);
        });
      }
      return;
    }
    if (!window.FontFace || !document.fonts) return;
    if (!fonts) fonts = {loaded: []};
    const state = fonts;
    if (!state.regular && log.firstElementChild) {
      state.regular = readFont(state, 400).catch(() => false);
    }
    if (state.regular && !state.bold && log.querySelector('h2, th, strong, b, pre .keyword')) {
      state.bold = state.regular.then(ok => ok && readFont(state, 700)).catch(() => false);
    }
  }

  function sameFields(previous, next) {
    if (!previous) return false;
    const keys = Object.keys(next);
    return keys.length === Object.keys(previous).length && keys.every(key => previous[key] === next[key]);
  }

  function applyTheme(theme) {
    if (sameFields(appliedTheme, theme)) return;
    const style = document.documentElement.style;
    const props = {background: 'bg', foreground: 'fg', link: 'link', codeBackground: 'code-bg',
      codeForeground: 'code-fg', border: 'border', muted: 'muted', userBackground: 'user-bg',
      planBackground: 'plan-bg', auxiliaryBackground: 'aux-bg', userHeader: 'head-user',
      planHeader: 'head-plan', auxiliaryHeader: 'head-aux', selection: 'sel'};
    for (const key of Object.keys(props)) {
      if (/^#[a-f\d]{6}$/i.test(theme[key])) style.setProperty('--' + props[key], theme[key]);
    }
    if (theme.font) style.setProperty('--font', JSON.stringify(theme.font));
    for (const [key, property] of [['fontPt', 'size'], ['codePt', 'code-size']]) {
      if (Number.isFinite(theme[key]) && theme[key] > 0) {
        style.setProperty('--' + property, theme[key] + (theme.fontUnit === 'px' ? 'px' : 'pt'));
      }
    }
    style.colorScheme = theme.dark ? 'dark' : 'light';
    document.documentElement.classList.toggle('dark', !!theme.dark);
    appliedTheme = theme;
  }

  // Search only content present on this page. Ranges span code-colouring
  // tokens without injecting marks into, or rebuilding, the live transcript.
  const search = document.getElementById('find');
  const query = document.getElementById('query');
  const count = document.getElementById('count');
  const cssHighlights = window.CSS && CSS.highlights && window.Highlight;
  const searchGroups = '.prose, pre, th, td, h2';
  let returnFocus, activeRange, match = 0, matches = [];

  function updateLabels(lang, overrides) {
    const language = lang || navigator.language;
    const changed = overrides && !sameFields(labelOverrides, overrides);
    if (changed) {
      labels = {...defaults, ...overrides};
      labelOverrides = overrides;
    }
    if (language === labelLanguage && !changed) return;
    document.documentElement.lang = language;
    search.setAttribute('aria-label', labels.find);
    query.setAttribute('aria-label', labels.find);
    query.placeholder = labels.find;
    for (const id of ['previous', 'next', 'close']) {
      const control = document.getElementById(id);
      control.title = labels[id];
      control.setAttribute('aria-label', labels[id]);
    }
    labelLanguage = language;
  }

  function activityAtAnchor(top, next) {
    for (const [id, old] of rows) {
      const entry = next.get(id);
      if (old.row.role !== 'activity' || !entry || entry === old) continue;
      const box = old.node.getBoundingClientRect();
      if (box.top === top) return {entry, height: box.height};
    }
    return null;
  }

  function clearMatch() {
    if (cssHighlights) CSS.highlights.delete('transcript-match');
    else if (activeRange) {
      const selected = window.getSelection();
      if (selected.rangeCount && selected.getRangeAt(0) === activeRange) selected.removeAllRanges();
    }
    activeRange = null;
  }

  function reportSearchStatus(value, requested) {
    // The live region should not treat a repaint of the same count as new
    // information. An explicit search or match navigation still reports it.
    if (requested || count.textContent !== value) count.textContent = value;
  }

  function showMatch(delta, scroll) {
    clearMatch();
    if (!matches.length) {
      reportSearchStatus(query.value ? labels.notFound : '', scroll);
      return;
    }
    match = (match + delta + matches.length) % matches.length;
    reportSearchStatus((match + 1) + ' / ' + matches.length, scroll);
    const [group, start, length] = matches[match];
    const nodes = document.createTreeWalker(group, NodeFilter.SHOW_TEXT);
    const range = document.createRange();
    let offset = 0, node;
    while ((node = nodes.nextNode())) {
      const end = offset + node.length;
      if (start >= offset && start < end) range.setStart(node, start - offset);
      if (start + length <= end) {
        range.setEnd(node, start + length - offset);
        break;
      }
      offset = end;
    }
    activeRange = range;
    if (cssHighlights) CSS.highlights.set('transcript-match', new Highlight(range));
    else {
      const selected = window.getSelection();
      selected.removeAllRanges();
      selected.addRange(range);
    }
    if (scroll) {
      const viewport = group.closest('pre, .clip');
      const rect = range.getBoundingClientRect();
      if (viewport) viewport.scrollLeft += rect.left - viewport.getBoundingClientRect().left - viewport.clientWidth / 2;
      window.scrollBy(0, rect.top - (innerHeight + search.offsetHeight) / 2);
    }
  }

  function refreshSearch(reset) {
    if (search.hidden) return;
    const selected = reset ? null : matches[match];
    let keep = selected?.[0];
    if (keep && !keep.isConnected) {
      // If a row was repainted, restore only the same group with unchanged
      // text, not another match with the same ordinal in the new results.
      const old = keep.closest('article');
      const row = rows.get(old?.dataset.rowId)?.node;
      const index = old ? Array.from(old.querySelectorAll(searchGroups)).indexOf(keep) : -1;
      const replacement = row?.querySelectorAll(searchGroups)[index];
      if (replacement?.textContent === keep.textContent) keep = replacement;
    }
    let restore = -1;
    matches = [];
    if (query.value) {
      const literal = query.value.replace(/[.*+?^${}()|[\]\\]/g, ch => '\\' + ch);
      const pattern = new RegExp(literal, 'giu');
      for (const group of log.querySelectorAll(searchGroups)) {
        const sameGroup = group === keep;
        for (const found of group.textContent.matchAll(pattern)) {
          if (sameGroup && found.index === selected[1] && found[0].length === selected[2]) restore = matches.length;
          matches.push([group, found.index, found[0].length]);
        }
      }
    }
    match = restore >= 0 ? restore : reset ? 0 : Math.max(0, Math.min(match, matches.length - 1));
    showMatch(0, reset);
  }

  function find() {
    closeMenu();
    const opening = search.hidden;
    if (opening) {
      returnFocus = log.contains(document.activeElement) ? document.activeElement : log;
      search.hidden = false;
    }
    query.focus({preventScroll: true});
    query.select();
    // Refocusing an already open search only selects its query for editing.
    // Keep the current result and the reader's position until that query changes.
    if (opening) refreshSearch(true);
  }

  function closeSearch() {
    const result = activeRange;
    search.hidden = true;
    const visible = rect => rect.bottom > 0 && rect.top < innerHeight
        && rect.right > 0 && rect.left < innerWidth;
    let target = log;
    if (returnFocus && returnFocus.isConnected && visible(returnFocus.getBoundingClientRect())) {
      target = returnFocus;
    } else if (result?.startContainer.isConnected && Array.from(result.getClientRects()).some(visible)) {
      // Do not let Enter activate an old button now hidden above a search result.
      const article = result.startContainer.parentElement?.closest('article');
      if (article && log.contains(article)) {
        article.tabIndex = -1;
        target = article;
      }
    }
    clearMatch();
    matches = [];
    target.focus({preventScroll: true});
    returnFocus = null;
  }

  query.oninput = () => refreshSearch(true);
  document.getElementById('previous').onclick = () => showMatch(-1, true);
  document.getElementById('next').onclick = () => showMatch(1, true);
  document.getElementById('close').onclick = closeSearch;

  // Copy-message callbacks can get a fresh action ID on every paint. Track
  // keyboard focus by row and the action's meaning, not by the callback ID.
  function focusedInRow(node) {
    if (!node || !log.contains(node)) return null;
    const article = node.closest('article');
    if (!article) return null;
    for (const [id, entry] of rows) {
      if (entry.node === article) return {id, node};
    }
    return null;
  }

  function focusAfterPaint(saved) {
    if (saved.node.isConnected) return saved.node;
    const article = rows.get(saved.id)?.node;
    if (!article) return log;
    const copy = article.querySelector('header .copy-message');
    // Code and table copy buttons share the icon class but copy something else.
    if (saved.node.matches('header .copy-message') && copy) return copy;
    // Dynamic buttons and links might now do something different. Restore
    // the row, not an unrelated control at the same DOM position.
    article.tabIndex = -1;
    return article;
  }

  function receive(encoded) {
    let packet;
    try {
      packet = JSON.parse(transcriptDecoder.decode(transcriptBytes(encoded)));
      if (packet.v !== 1 || !Number.isSafeInteger(packet.epoch) || !Number.isSafeInteger(packet.seq)) throw Error();
      if (packet.seq <= seq) {
        if (packet.seq === seq && packet.epoch === epoch) send('ack');
        return;
      }
      // Only an independent snapshot can bridge a skipped/dropped update.
      if (packet.seq !== seq + 1 && packet.rows.some(row => row.reuse)) throw Error();
      updateLabels(packet.lang, packet.labels);
      const next = new Map();
      let size = 0;
      const same = packet.epoch === epoch;
      for (const row of packet.rows) {
        const entry = row.reuse ? same && rows.get(row.id) : renderRow(row);
        if (!entry || next.has(row.id)) throw Error();
        size += entry.size;
        next.set(row.id, entry);
      }
      const horizontal = size <= maxNodes ? captureHorizontalUpdate(next, packet, same) : [];
      if (size > maxNodes) {
        // Degrade tables and highlighting before requesting resync / SWT fallback.
        size = 0;
        for (const [id, entry] of next) {
          const compact = renderRow(entry.row, true);
          size += compact.size;
          if (size > maxNodes) return send('error', {epoch: packet.epoch, seq: packet.seq, reason: 'limit'});
          next.set(id, compact);
        }
      }
      const restoreSelection = same && !packet.focusRow && search.hidden && selectionOnCompletion(next);
      let anchor = null;
      if (same && !packet.follow) {
        for (const [id, old] of rows) {
          const box = old.node.getBoundingClientRect();
          if (box.bottom > 0 && next.has(id)) {
            // An in-place stream append below replaces the entry's candidate
            // node with the retained DOM node. Resolve it only after the patch.
            anchor = {entry: next.get(id), top: box.top};
            break;
          }
        }
      }
      const viewportTop = search.hidden ? 0 : search.offsetHeight;
      const activityAnchor = anchor && anchor.top < viewportTop ? activityAtAnchor(anchor.top, next) : null;
      if (!menu.hidden && (!same || !Array.from(next.values()).some(item => item.node === menuTarget))) {
        closeMenu();
      }
      const focused = same && focusedInRow(document.activeElement);
      const searchOrigin = same && focusedInRow(returnFocus);
      // Display-only updates reuse message DOM. Capture the row before
      // applying the system font or its size, just as for late WOFF2 loading.
      const resize = packet.theme && appliedTheme && (packet.theme.font !== appliedTheme.font
        || packet.theme.fontPt !== appliedTheme.fontPt || packet.theme.fontUnit !== appliedTheme.fontUnit);
      const reading = resize && anchor && !packet.focusRow && readingPosition(log);
      if (packet.theme) applyTheme(packet.theme);
      // Keep unchanged DOM (selection, keyboard focus and horizontally scrolled tables).
      for (const [id, old] of rows) {
        const updated = next.get(id);
        if (updated === old) continue;
        if (same && updated && !old.row.blocks && !updated.row.blocks &&
            old.row.role === updated.row.role && old.row.text && updated.row.text.startsWith(old.row.text)) {
          // Grow the streaming text node in place so an active selection survives.
          // Action IDs, unlike the selected text, belong to the latest snapshot.
          const prose = old.node.querySelector('.prose');
          prose.firstChild.appendData(updated.row.text.slice(old.row.text.length));
          const header = old.node.querySelector('header');
          const retainedCopy = header?.querySelector('.copy-message');
          const copy = (updated.row.actions || []).find(a => a.kind === 'copyMessage');
          const keepHeader = retainedCopy && copy && old.row.label === updated.row.label;
          if (keepHeader) {
            // Do not replace the element between pointer down and up, or
            // blur a native keyboard activation while a token streams in.
            retainedCopy.title = copy.title || copy.label;
            retainedCopy.setAttribute('aria-label', copy.label);
            retainedCopy.onclick = () => requestCopy(copy.id, retainedCopy);
          }
          for (const child of Array.from(old.node.children)) {
            if (child !== prose && !(keepHeader && child === header)) child.remove();
          }
          for (const child of Array.from(updated.node.children)) {
            if (child.tagName === 'HEADER' && !keepHeader) old.node.insertBefore(child, prose);
            else if (child.classList.contains('tools')) old.node.appendChild(child);
          }
          updated.node = old.node;
        } else old.node.remove();
      }
      let cursor = log.firstChild;
      for (const {node} of next.values()) {
        if (node !== cursor) log.insertBefore(node, cursor);
        cursor = node.nextSibling;
      }
      if (restoreSelection) restoreSelection();
      rows = next;
      if (!same) resetCopyFeedback();
      threadTools.hidden = typeof packet.copyThread !== 'string';
      const threadLabel = packet.copyThread || '';
      if (threadCopy.textContent !== threadLabel) threadCopy.textContent = threadLabel;
      epoch = packet.epoch;
      seq = packet.seq;
      if (!same) {
        // Dismissing the bar retains its query only within this conversation.
        if (!search.hidden) closeSearch();
        query.value = '';
        count.textContent = '';
      }
      const focus = next.get(packet.focusRow);
      if (activityAnchor && !focus) {
        const visibleTop = search.hidden ? 0 : search.offsetHeight;
        const height = activityAnchor.entry.node.getBoundingClientRect().height;
        // An expanded activity can shrink past its old reading position.
        // Keep the card visible instead of anchoring to text it no longer has.
        if (anchor.top + activityAnchor.height > visibleTop && anchor.top + height <= visibleTop) {
          anchor.top = visibleTop;
        }
      }
      if (focus) {
        focus.node.tabIndex = -1;
        focus.node.focus({preventScroll: true});
        if (search.hidden) focus.node.scrollIntoView({block: 'start'});
      } else if (packet.follow && search.hidden) window.scrollTo(0, document.documentElement.scrollHeight);
      else if (reading && reading.node.isConnected) window.scrollBy(0, reading.node.getBoundingClientRect().top - reading.top);
      else if (anchor) window.scrollBy(0, anchor.entry.node.getBoundingClientRect().top - anchor.top);
      else if (!same) window.scrollTo(0, 0);
      refreshSearch(false);
      if (focus && !search.hidden) {
        // Keep the beginning of the focused row below the sticky search bar. Its
        // final height is known only now: a new font or match count can wrap it.
        window.scrollBy(0, focus.node.getBoundingClientRect().top - search.getBoundingClientRect().height);
      }
      if (searchOrigin) returnFocus = focusAfterPaint(searchOrigin);
      if (focused && !focused.node.isConnected && !focus) {
        focusAfterPaint(focused).focus({preventScroll: true});
      }
      atEnd = isAtEnd();
      if (packet.theme) horizontalTheme = packet.theme;
      restoreHorizontal(horizontal);
      send('ack');
    } catch (_) {
      send('error', packet && {epoch: packet.epoch, seq: packet.seq});
      return;
    }
    // Optional typography must never reject an acknowledged conversation.
    if (packet.theme) updateFonts(packet.theme.bundledFont === true);
  }

  // Eclipse's Edit menu calls these functions directly, without a DOM keydown.
  // A text input's selection is separate from the document's selection.
  function selectedText(target) {
    return target === query ? query.value.slice(query.selectionStart, query.selectionEnd)
      : window.getSelection().toString();
  }
  function selectAll(target = document.activeElement) {
    if (target === query) {
      query.focus({preventScroll: true});
      query.select();
      return;
    }
    if (document.activeElement === query) log.focus({preventScroll: true});
    const selection = window.getSelection();
    const range = document.createRange();
    range.selectNodeContents(log);
    selection.removeAllRanges();
    selection.addRange(range);
  }
  function copySelection(text) {
    resetCopyFeedback();
    send('copy', {text});
  }

  function copy() {
    const text = selectedText(document.activeElement);
    if (text) copySelection(text);
  }
  function closeMenu() {
    if (menu.hidden) return;
    menu.hidden = true;
    menu.textContent = '';
    if (menuFocus && menuFocus.isConnected) menuFocus.focus({preventScroll: true});
    menuFocus = menuTarget = null;
  }
  document.addEventListener('contextmenu', e => {
    e.preventDefault();
    closeMenu();
    menuFocus = document.activeElement;
    const add = (label, fn) => {
      const item = button(label, '', () => { closeMenu(); fn(); });
      item.setAttribute('role', 'menuitem');
      menu.appendChild(item);
      return item;
    };
    const target = e.target === query ? query : log;
    const text = selectedText(target);
    add(labels.copySelection, () => copySelection(text)).disabled = !text;
    add(labels.selectAll, () => selectAll(target));
    menuTarget = e.target.closest('article');
    for (const {row, node} of rows.values()) {
      if (node !== menuTarget) continue;
      for (const a of row.actions || []) {
        if (a.kind === 'copyMessage' || a.kind === 'copyConversation') {
          add(a.label, () => requestCopy(a.id, a.kind === 'copyMessage' ? node.querySelector('.copy-message') : null));
        }
      }
    }
    menu.hidden = false;
    menu.style.left = Math.max(0, Math.min(e.clientX, innerWidth - menu.offsetWidth)) + 'px';
    menu.style.top = Math.max(0, Math.min(e.clientY, innerHeight - menu.offsetHeight)) + 'px';
    menu.querySelector('button:enabled').focus({preventScroll: true});
  });
  document.addEventListener('mousedown', e => { if (!menu.contains(e.target)) closeMenu(); });
  document.addEventListener('keydown', e => {
    if (e.isComposing) return;
    if ((e.ctrlKey || e.metaKey) && !e.shiftKey && !e.altKey && e.key.toLowerCase() === 'f') {
      e.preventDefault();
      return find();
    }
    if (!search.hidden && menu.hidden) {
      if (e.key === 'Escape') {
        e.preventDefault();
        return closeSearch();
      }
      if ((e.key === 'Enter' && e.target === query) || e.key === 'F3') {
        e.preventDefault();
        return showMatch(e.shiftKey ? -1 : 1, true);
      }
      if (e.target === query && e.key !== 'Tab') return;
    }
    if (!menu.hidden && ['Escape', 'Tab', 'ArrowDown', 'ArrowUp'].includes(e.key)) {
      e.preventDefault();
      if (e.key === 'Escape' || e.key === 'Tab') return closeMenu();
      const items = Array.from(menu.querySelectorAll('button:enabled'));
      const delta = e.key === 'ArrowDown' ? 1 : -1;
      items[(items.indexOf(document.activeElement) + delta + items.length) % items.length].focus();
    } else if ((e.metaKey || e.ctrlKey) && !e.shiftKey && !e.altKey && ['a', 'c'].includes(e.key.toLowerCase())) {
      e.preventDefault();
      if (e.key.toLowerCase() === 'a') selectAll();
      else copy();
    } else if (e.key === 'Tab') {
      const targets = log.querySelectorAll('button:enabled,[tabindex="0"]');
      const end = targets.length ? targets[targets.length - 1] : log;
      const active = document.activeElement;
      // Paging focuses an article outside the Tab order. With no following
      // controls, the normal forward traversal must still leave the WebView.
      const plainTab = !e.ctrlKey && !e.metaKey && !e.altKey;
      const last = active === end || (plainTab && log.contains(active) && active.tabIndex < 0 &&
        !(active.compareDocumentPosition(end) & Node.DOCUMENT_POSITION_FOLLOWING));
      if (e.shiftKey ? active === (search.hidden ? log : query) : last) {
        e.preventDefault();
        send('tab', {backward: e.shiftKey});
      }
    }
  });
  for (const name of ['dragover', 'drop', 'dragstart']) {
    document.addEventListener(name, e => e.preventDefault());
  }
  let atEnd = true;
  const isAtEnd = () => window.scrollY + innerHeight >= document.documentElement.scrollHeight - 1;
  window.addEventListener('scroll', () => {
    const previous = atEnd;
    atEnd = isAtEnd();
    if (seq && atEnd && !previous) send('latest');
  });
  window.codexTranscript = Object.freeze({ready, receive, copy, copyResult, selectAll, find, firstVisibleRow});
  ready();
})();
