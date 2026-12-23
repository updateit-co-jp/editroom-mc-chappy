// Independent viewport fixture: it does not inherit the other fixture's query,
// focus, or rows. It only continues the bridge's monotonic packet sequence.
(() => {
  const log = document.getElementById('log');
  const check = (ok, message) => { if (!ok) throw new Error(message); };
  const packet = {
    v: 1, epoch: Math.max(0, ...events.map(e => e.epoch)) + 1,
    seq: Math.max(0, ...events.map(e => e.seq)) + 1,
    follow: false, theme: {fontPt: 24},
    rows: [
      {id: 'above', role: 'user', label: '依頼', text: '操作を確認する\n'.repeat(20)},
      {id: 'activity-at-edge', role: 'activity', label: '操作の詳細', text: '通常の処理ログ\n'.repeat(110),
        actions: [{id: 'close-details', label: '詳細を閉じる'}]},
      {id: 'below', role: 'assistant', label: '回答', text: '作業結果の本文\n'.repeat(300)}
    ]
  };
  function send() {
    const bytes = new TextEncoder().encode(JSON.stringify(packet));
    window.codexTranscript.receive(btoa(String.fromCharCode(...bytes)));
    check(events.at(-1).type === 'ack' && events.at(-1).seq === packet.seq, 'update the activity');
    packet.seq++;
  }
  try {
    send();
    const collapse = log.querySelector('.activity button');
    collapse.focus({preventScroll: true});
    collapse.scrollIntoView({block: 'center'});
    const before = collapse.closest('article').getBoundingClientRect();
    check(before.top < -600 && before.bottom > 0, 'read the bottom of the expanded card');
    collapse.click();
    check(events.at(-1).id === 'close-details', 'activate the disclosure button');
    packet.rows[1] = {id: 'activity-at-edge', role: 'activity', label: '操作の詳細', text: '操作3件',
      actions: [{id: 'open-details', label: '詳細を開く'}]};
    send();
    const after = log.querySelector('.activity').getBoundingClientRect();
    check(after.top >= -2 && after.top < innerHeight && after.bottom > 0,
      'collapsed card remains visible (' + Math.round(before.top) + '→' +
      Math.round(after.top) + 'px, bottom ' + Math.round(after.bottom) + 'px)');
    window.dump('TRANSCRIPT COLLAPSE FIXTURE PASS\n');
  } catch (e) {
    window.dump('TRANSCRIPT COLLAPSE FIXTURE FAIL: ' + e + '\n');
  }
})();
