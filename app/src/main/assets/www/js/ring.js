// The ringing screen: lines light up while the voice reads them, then you say / type / tap them back.
import { esc, I, $, pad3 } from './ui.js';
import { score, SAY_OK, TYPE_OK } from './match.js';

const R = window.AuraRing || mockRing();
let s = {}; // state from the alarm service
let step = 0; // which line you are saying/typing back
let mode = 'speak';
let listening = false;
let heard = ''; // finished speech pieces for the current line
let emergency = null; // null | 'menu' | 'pin'
let pinCode = '';
let closing = null;
let autoListen = null;
let hold = null;
let shlokRead = false; // today's Gita shlok marked as read on this screen

function parse(j) { try { return JSON.parse(j || '{}'); } catch (e) { return {}; } }

// A recording of anything you like has no line to repeat: a few words of your own (or anything typed) will do.
const isFree = (i) => !!(s.free && s.free[i]);
const allFree = () => (s.lines || []).length > 0 && (s.lines || []).every((_, i) => isFree(i));
const wordsIn = (t) => String(t || '').trim().split(/\s+/).filter((w) => /[\p{L}\p{N}]/u.test(w)).length;
/** With a mix, your own recordings need nothing back: move past them. */
function skipFree() {
  if (allFree()) return;
  const n = (s.lines || []).length;
  while (step < n && isFree(step)) step += 1;
}

window.Ring = {
  onNative(type, json) {
    const d = parse(json);
    if (type === 'phase') { const was = s.phase; s = { ...s, ...d }; onPhase(was); }
    if (type === 'speech') onSpeech(d);
    if (type === 'closing') { closing = d.why === 'snooze' ? `Snoozed for ${d.minutes} min` : 'Stopped'; stopMic(); paint(); }
    if (type === 'close') { if (!closing && s.phase !== 'done') closing = 'Alarm stopped'; stopMic(); paint(); }
  },
};

function init() {
  try { if (JSON.parse(localStorage.getItem('aura.v1') || '{}').settings?.lite) document.body.classList.add('lite'); } catch (e) { /* default look */ }
  s = parse(R.ready());
  // No lines to say back (none chosen): a button, so the alarm can always be stopped.
  mode = s.affirm === false || !(s.lines || []).length ? 'button' : (s.stop || 'speak');
  if (mode === 'speak' && R.speechAvailable && R.speechAvailable() === false) mode = 'type';
  paint();
  onPhase(null);
  setInterval(() => { const c = $('#clock'); if (c) c.textContent = clock(); }, 10_000);
}

function clock() {
  const d = new Date();
  const h = d.getHours() % 12 || 12;
  return `${h}:${String(d.getMinutes()).padStart(2, '0')}`;
}

function onPhase(was) {
  clearTimeout(autoListen);
  if (s.phase === 'respond') {
    skipFree();
    if (step >= (s.lines || []).length && (s.lines || []).length) { finish(mode); return; }
  }
  if (s.phase === 'respond' && mode === 'speak' && !listening && s.affirm !== false && step < (s.lines || []).length) {
    // Give the "say them back" prompt time to finish, then open the mic.
    autoListen = setTimeout(() => { if (s.phase === 'respond' && !listening && !emergency) startMic(); }, was === 'respond' ? 300 : 4200);
  }
  if (s.phase !== 'respond' && listening) stopMic();
  paint();
}

function startMic() {
  listening = true;
  heard = '';
  R.listen(true);
  paint();
}

function stopMic() {
  if (!listening) return;
  listening = false;
  R.listen(false);
}

function accept() {
  R.lineOk(step);
  R.haptic('confirm');
  step = allFree() ? (s.lines || []).length : step + 1;
  heard = '';
  skipFree();
  if (step >= (s.lines || []).length) finish(mode);
  else paint();
}

function finish(how) {
  stopMic();
  s.phase = 'done';
  R.complete(how);
  paint();
}

function onSpeech(d) {
  if (!listening && d.kind !== 'state') return;
  const target = (s.lines || [])[step];
  if (d.kind === 'partial' || d.kind === 'piece') {
    R.active();
    const text = d.kind === 'piece' ? (heard = `${heard} ${d.text}`) : `${heard} ${d.text}`;
    const h = $('#heard');
    if (h) h.textContent = d.text ? `“${d.text}”` : '';
    if (allFree() ? wordsIn(text) >= 3 : target && score(text, target) >= SAY_OK) accept();
    else if (d.kind === 'piece' && heard.split(' ').length > 40) heard = d.text; // keep it to the latest words
  }
  if (d.kind === 'error') {
    const h = $('#heard');
    if (d.code === 'permission' || d.code === 'none') { stopMic(); mode = 'type'; paint(); const x = $('#hint'); if (x) x.textContent = 'The mic isn’t available — type the lines instead.'; }
    else if (h) h.textContent = d.message || '';
  }
  if (d.kind === 'state' && d.state === 'stopped' && listening) { listening = false; R.listen(false); paint(); }
}

function checkTyped() {
  const box = $('#typed');
  if (!box) return;
  R.active();
  const target = (s.lines || [])[step];
  const ok = allFree() ? box.value.replace(/\s/g, '').length >= 2 : score(box.value, target) >= TYPE_OK;
  if (ok) { accept(); const b = $('#typed'); if (b) b.focus(); }
  else {
    box.animate([{ transform: 'translateX(-6px)' }, { transform: 'translateX(6px)' }, { transform: 'none' }], { duration: 240 });
    const x = $('#hint');
    if (x) x.textContent = allFree() ? 'Type a few letters to stop it' : 'Not quite — type the glowing line';
  }
}

// ---------------- drawing ----------------

function paint() {
  const lines = s.lines || [];
  const phase = s.phase || 'start';
  const respond = phase === 'respond';
  const now = respond ? step : s.line;
  const label = s.label ? esc(s.label) : 'Good morning';
  document.getElementById('app').innerHTML = `
    <div class="ring">
      <div class="head"><div class="morning">MORNING ${pad3((s.mornings || 0) + 1)}</div>
        <div class="clock" id="clock">${clock()}</div><div class="faint">${label}</div></div>
      ${phase === 'done' && s.shlok ? `<div class="stage"><div class="board glass shlok"><div class="eyebrow">Today’s shlok · Gita ${esc(s.shlok.ref)}</div>
        <div class="sa">${esc(s.shlok.sa).replace(/\n/g, '<br>')}</div><div class="en">${esc(s.shlok.en)}</div></div></div>`
    : s.affirm === false ? '<div class="stage"></div>' : `<div class="stage">
        <div class="rail">${lines.map((_, i) => `<i class="c${i % 10} ${(respond || phase === 'done') && (i < step || phase === 'done') ? 'ok' : ''} ${i === now && phase !== 'done' ? 'now' : ''}"></i>`).join('')}</div>
        <div class="board glass" id="board">${lines.map((t, i) => `<div class="ln c${i % 10} ${isFree(i) ? 'free' : ''} ${i === now && phase !== 'done' ? 'now' : ''} ${(respond && i < step) || phase === 'done' ? 'ok' : ''}"><span>${isFree(i) ? I.mic : ''}${esc(t)}</span></div>`).join('')}</div>
      </div>`}
      <div class="dock">${emergency ? emergencyHtml() : dockHtml(phase)}</div>
    </div>`;
  const cur = document.querySelector('.ln.now');
  if (cur) cur.scrollIntoView({ block: 'center', behavior: 'smooth' });
  const typed = $('#typed');
  if (typed) typed.focus();
}

function links(extra = '') {
  const parts = [extra];
  if (s.snooze > 0 && s.phase !== 'done') parts.push(`<button data-a="snooze">Snooze ${s.snooze} min</button>`);
  if (s.phase !== 'done' && !(s.affirm === false)) parts.push(`<button data-a="help">Can’t speak or type?</button>`);
  return `<div class="links">${parts.join('')}</div>`;
}

function dockHtml(phase) {
  const n = (s.lines || []).length;
  if (closing) return `<div class="hint" style="margin-top:30px">${esc(closing)}</div>`;
  if (phase === 'done' && s.shlok) {
    if (R.keepOpen) R.keepOpen(); // stay up after the alarm ends, so there is time to read
    return `<div class="hint">${s.affirm === false ? 'Good morning' : allFree() ? 'Done' : `All ${n} done`} · Morning ${pad3((s.mornings || 0) + 1)}</div>
      ${shlokRead ? '<div class="hint" style="color:var(--mint)">Marked as read ✓</div>' : '<button class="btn block" data-a="gita-read">Mark as read</button>'}
      <div class="links"><button data-a="dismiss">Close</button></div>`;
  }
  if (phase === 'done') {
    return `<div class="done-mark">✓</div><div class="hint">${allFree() ? 'Done' : `All ${n} done`} · Morning ${pad3((s.mornings || 0) + 1)}</div><div class="faint">Have a wonderful day.</div>`;
  }
  if (s.affirm === false) {
    return `<button class="btn block" style="min-height:64px;font-size:20px" data-a="awake">I’m awake</button>${links()}`;
  }
  if (phase !== 'respond') {
    const next = (allFree()
      ? { speak: 'Your voice is playing… then say a few words', type: 'Your voice is playing… then type anything', button: 'Your voice is playing' }
      : { speak: 'Listen… then say them back', type: 'Listen… then type them back', button: 'Listen to your lines' })[mode];
    return `<div class="hint" id="hint">${next}</div>${links()}`;
  }
  if (mode === 'button') {
    return `<div class="hint" id="hint">Take a moment with them.</div>
      <button class="btn block" style="min-height:64px;font-size:20px" data-a="awake">I’m awake</button>${links()}`;
  }
  if (mode === 'type') {
    return `<div class="hint" id="hint">${allFree() ? 'Type anything to stop' : `Type line ${step + 1} of ${n}`}</div>
      <input class="input" id="typed" type="text" autocomplete="off" autocapitalize="sentences" placeholder="${allFree() ? 'Type anything…' : 'Type the glowing line…'}" enterkeyhint="done">
      <button class="btn block" style="margin-top:10px" data-a="check">Check</button>
      ${links(R.speechAvailable && R.speechAvailable() ? '<button data-a="say">Say instead</button>' : '')}`;
  }
  const say = allFree() ? (listening ? 'Listening… say a few words' : 'Tap the mic and say a few words')
    : listening ? `Say line ${step + 1} of ${n}` : `Tap the mic and say line ${step + 1}`;
  return `<div class="hint" id="hint">${say}</div>
    <button class="orb-btn ${listening ? 'live' : ''}" data-a="mic" style="width:96px;height:96px"><span class="halo"></span>${I.mic}</button>
    <div class="heard" id="heard"></div>${links('<button data-a="type">Type instead</button>')}`;
}

function emergencyHtml() {
  if (emergency === 'pin') {
    return `<div class="hint">Master PIN</div><div class="pindots">${[0, 1, 2, 3, 4, 5].map((i) => `<i class="${i < pinCode.length ? 'f' : ''}"></i>`).join('')}</div>
      <div class="pinpad" style="margin-top:6px">${[1, 2, 3, 4, 5, 6, 7, 8, 9].map((k) => `<button data-a="pk" data-v="${k}">${k}</button>`).join('')}
      <button data-a="pk" data-v="del">⌫</button><button data-a="pk" data-v="0">0</button><button data-a="pk" data-v="ok">✓</button></div>
      <div class="links"><button data-a="back">Back</button></div>`;
  }
  const holdOk = s.hold !== false;
  return `<div class="hint">Stop the alarm another way</div>
    ${holdOk ? `<div class="hold-ring" id="hold"><svg class="prog" viewBox="0 0 120 120"><circle cx="60" cy="60" r="54" stroke="rgba(255,255,255,.15)" stroke-width="5" fill="none"/>
      <circle id="holdarc" cx="60" cy="60" r="54" stroke="url(#g)" stroke-width="5" fill="none" stroke-linecap="round" stroke-dasharray="339.3" stroke-dashoffset="339.3"/>
      <defs><linearGradient id="g"><stop offset="0" stop-color="#a594ff"/><stop offset="1" stop-color="#ff86bd"/></linearGradient></defs></svg>
      <div class="inner">Hold 5 s</div></div>` : ''}
    ${s.pin ? `<button class="btn ghost block" style="margin-top:6px" data-a="pin">${I.lock} Use master PIN</button>` : ''}
    <div class="faint small" style="margin-top:10px">It also stops by itself after ${s.autoStopMin || 15} min. Restarting the phone stops it too.</div>
    <div class="links"><button data-a="back">Back</button></div>`;
}

// ---------------- input ----------------

document.addEventListener('click', (e) => {
  const b = e.target.closest('[data-a]');
  if (!b) return;
  R.active();
  const a = b.dataset.a;
  if (a === 'mic') { if (listening) { stopMic(); paint(); } else startMic(); }
  if (a === 'type') { stopMic(); mode = 'type'; paint(); }
  if (a === 'say') { mode = 'speak'; paint(); startMic(); }
  if (a === 'check') checkTyped();
  if (a === 'awake') finish('button');
  if (a === 'snooze') { stopMic(); R.snooze(); }
  if (a === 'gita-read' && s.shlok && !shlokRead) {
    if (R.gitaRead) R.gitaRead(s.shlok.ref);
    shlokRead = true;
    paint();
    setTimeout(() => { if (R.dismiss) R.dismiss(); }, 1600);
  }
  if (a === 'dismiss') { if (R.dismiss) R.dismiss(); }
  if (a === 'help') { stopMic(); emergency = 'menu'; paint(); bindHold(); }
  if (a === 'back') { emergency = null; pinCode = ''; paint(); }
  if (a === 'pin') { emergency = 'pin'; pinCode = ''; paint(); }
  if (a === 'pk') {
    const v = b.dataset.v;
    if (v === 'del') pinCode = pinCode.slice(0, -1);
    else if (v === 'ok') {
      if (R.pin(pinCode)) { closing = 'Stopped with your PIN'; emergency = null; }
      else { pinCode = ''; const h = document.querySelector('.hint'); paint(); const x = document.querySelector('.hint'); if (x) x.textContent = 'Wrong PIN, try again'; if (h) h.remove; return; }
    } else if (pinCode.length < 6) pinCode += v;
    paint();
  }
});

document.addEventListener('keydown', (e) => {
  R.active();
  if (e.key === 'Enter' && e.target.id === 'typed') checkTyped();
});

function bindHold() {
  const el = $('#hold');
  if (!el) return;
  const arc = $('#holdarc');
  const start = (ev) => {
    ev.preventDefault();
    const t0 = performance.now();
    const step = (t) => {
      const p = Math.min(1, (t - t0) / 5000);
      arc.setAttribute('stroke-dashoffset', String(339.3 * (1 - p)));
      if (p >= 1) { hold = null; closing = 'Stopped'; R.hold(); paint(); return; }
      hold = requestAnimationFrame(step);
    };
    hold = requestAnimationFrame(step);
  };
  const end = () => { if (hold) cancelAnimationFrame(hold); hold = null; if (arc) arc.setAttribute('stroke-dashoffset', '339.3'); };
  el.addEventListener('pointerdown', start);
  el.addEventListener('pointerup', end);
  el.addEventListener('pointerleave', end);
  el.addEventListener('pointercancel', end);
}

// ---------------- desktop stand-in ----------------

function mockRing() {
  const q = new URLSearchParams(location.search);
  // ?free=1: an alarm that plays one of your own recordings of anything.
  const lines = q.get('lines') === '0' ? [] : q.get('free') === '1' ? ['Note to myself']
    : ['I wake up calm and ready.', 'I am enough, just as I am.', 'I can handle whatever today brings.', 'I am grateful for this new day.', 'Today, I choose to grow.'];
  const st = { id: 'test', label: 'Weekday wake-up', affirm: q.get('affirm') !== '0', stop: q.get('stop') || 'speak', snooze: 5, phase: 'intro', line: -1, lines, mornings: 14, hold: true, pin: true, autoStopMin: 15 };
  if (q.get('free') === '1') st.free = [true];
  if (q.has('shlok')) st.shlok = { ref: '2.47', sa: 'कर्मण्येवाधिकारस्ते मा फलेषु कदाचन ।\nमा कर्मफलहेतुर्भूर्मा ते सङ्गोऽस्त्वकर्मणि ॥', en: 'You have a right to your actions, but never to their results. Do not let the results be your motive, and do not cling to inaction.' };
  const emit = (t, d, ms) => setTimeout(() => window.Ring.onNative(t, JSON.stringify(d)), ms);
  const at = q.get('at');
  if (at === 'reading') { st.phase = 'reading'; st.line = 2; } else if (at === 'respond' || at === 'help' || at === 'pin') { st.phase = 'respond'; } else if (at === 'done') { st.phase = 'done'; } else {
    lines.forEach((_, i) => emit('phase', { phase: 'reading', line: i }, 800 + i * 1500));
    emit('phase', { phase: 'respond', line: -1 }, 800 + lines.length * 1500);
  }
  if (at === 'help') setTimeout(() => document.querySelector('[data-a="help"]')?.click(), 300);
  if (at === 'pin') setTimeout(() => { document.querySelector('[data-a="help"]')?.click(); setTimeout(() => document.querySelector('[data-a="pin"]')?.click(), 100); }, 300);
  return {
    ready: () => JSON.stringify(st), state: () => JSON.stringify(st), active() {}, haptic() {},
    speechAvailable: () => true,
    listen(on) {
      if (!on) return;
      const say = window.__say || lines[step] || '';
      emit('speech', { kind: 'state', state: 'listening' }, 0);
      emit('speech', { kind: 'partial', text: say.split(' ').slice(0, 2).join(' ') }, 600);
      emit('speech', { kind: 'piece', text: say }, 1300);
    },
    lineOk() { window.__ok = (window.__ok || 0) + 1; }, complete(how) { window.__done = how; },
    snooze() { emit('closing', { why: 'snooze', minutes: 5 }, 0); }, hold() {}, pin: (p) => p === '1234',
    keepOpen() {}, gitaRead(ref) { window.__read = ref; }, dismiss() { window.__dismissed = true; },
  };
}

init();
