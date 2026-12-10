// Bridge to the Android side (window.AuraNative). In a desktop browser a small stand-in is used,
// so the screens can be opened and tested without a phone.
const listeners = {};

export function on(type, fn) {
  (listeners[type] = listeners[type] || []).push(fn);
}

export function fire(type, data) {
  for (const fn of listeners[type] || []) {
    try { fn(data); } catch (e) { console.error(type, e); }
  }
}

window.Aura = window.Aura || {};
window.Aura.onNative = (type, json) => {
  let d = {};
  try { d = JSON.parse(json); } catch (e) { /* keep empty */ }
  fire(type, d);
};

const real = window.AuraNative;
export const inApp = !!real;
export const N = real ? wrap(real) : mock();

function wrap(r) {
  return new Proxy({}, {
    get: (_, k) => (...a) => {
      try {
        return typeof r[k] === 'function' ? r[k](...a) : undefined;
      } catch (e) {
        console.error('native', k, e);
        return undefined;
      }
    },
  });
}

function mock() {
  const later = (t, d, ms = 0) => setTimeout(() => fire(t, d), ms);
  const q = new URLSearchParams(location.search);
  let recTimer = null;
  let recId = '';
  const pending = []; // actions the "phone" leaves for the app, like the real Store
  // Stand-in for the chant player (ChantService): time runs faster so tests don't wait (window.__chantSpeed).
  const chant = { c: null, st: 'idle', t: 0, loops: 0, count: 0, saved: 0, timer: null };
  const span = () => Math.max(0.5, (chant.c.end > 0 ? chant.c.end : chant.c.dur || 60) - (chant.c.start || 0));
  const chantState = (why) => ({ id: chant.c ? chant.c.id : '', state: chant.st, count: chant.count, target: chant.c ? chant.c.target : 0,
    per: chant.c ? chant.c.per : 1, loops: chant.loops, frac: chant.c ? Math.min(1, chant.t / span()) : 0, saved: chant.saved, why });
  const chantSave = () => {
    const n = chant.count - chant.saved;
    if (n > 0) pending.push({ type: 'jaap', id: chant.c.id, n, at: chant.count, target: chant.c.target, date: new Date().toISOString().slice(0, 10) });
    chant.saved = chant.count;
  };
  const chantStep = () => {
    const c = chant.c;
    chant.t += 0.2 * (window.__chantSpeed || 20);
    while (chant.t >= span()) { chant.t -= span(); chant.loops += 1; }
    const total = c.base - c.skip + Math.floor((chant.loops + chant.t / span()) * c.per);
    if (total > chant.count) chant.count = Math.min(total, c.target);
    if (chant.count >= c.target) { chant.st = 'done'; clearInterval(chant.timer); chantSave(); }
    fire('chant', chantState());
  };
  return {
    ready: () => JSON.stringify({ inApp: false, version: 'web', debug: true, demo: q.has('demo'), screen: q.get('screen') || undefined, sheet: q.get('sheet') || undefined }),
    sync: (j) => { window.__plan = JSON.parse(j); return JSON.stringify({ count: 1, exact: true, next: Date.now() + 3.6e6 }); },
    takeActions: () => JSON.stringify(pending.splice(0)),
    alarmStatus: () => JSON.stringify({ notifications: true, exact: true, fullScreen: true, battery: q.has('battery'), mic: true, brand: 'samsung' }),
    requestAlarmPermissions() {},
    openSettings() {},
    askMic() { later('permissions', {}); },
    preview(j) {
      const o = JSON.parse(j);
      window.__lastPreview = o;
      let t = 400;
      o.lines.forEach((l, i) => { later('preview', { type: 'phase', phase: 'reading', line: i }, t); t += 1600; });
      later('preview', { type: 'phase', phase: 'end', line: -1 }, t + 400);
    },
    stopPreview() {},
    sample(kind, key) { later('sample', { state: 'playing', kind, key }); later('sample', { state: 'end', kind, key }, 1500); },
    stopSample() {},
    render(id, text, voice) { later('rendered', { id, voice, ok: true, info: 'mock' }, 700); },
    hasAudio: () => false,
    dropAudio() {},
    engine: () => JSON.stringify({ status: 'idle', pending: 0 }),
    speechAvailable: () => true,
    startListening() {
      later('speech', { kind: 'state', state: 'listening' });
      const t = window.__say || 'I am grateful for every new day';
      later('speech', { kind: 'partial', text: t.split(' ').slice(0, 3).join(' ') }, 500);
      later('speech', { kind: 'piece', text: t }, 1100);
    },
    stopListening() { later('speech', { kind: 'state', state: 'stopped' }, 100); },
    ocr() { later('ocr', { ok: true, text: 'Morning notes\nI am calm and focused.\nI choose joy today. Every day I grow stronger' }, 500); },
    recStart(id) {
      recId = id;
      later('rec', { state: 'recording', id });
      let ms = 0;
      recTimer = setInterval(() => { ms += 90; fire('rec', { state: 'level', level: Math.random() * 0.7, ms }); }, 90);
    },
    recStop() { clearInterval(recTimer); later('rec', { state: 'saved', id: recId, ms: 3200 }); },
    recCancel() { clearInterval(recTimer); later('rec', { state: 'cancelled', id: recId }); },
    recDelete(id) { (window.__recDeleted = window.__recDeleted || []).push(id); },
    recPolish(id, on) {
      (window.__polish = window.__polish || []).push([id, on]);
      const fail = window.__polishFail;
      later('rec', fail ? { state: 'polished', id, ok: false, smooth: false, ms: 3200, message: 'Couldn’t smooth it, so it’s kept as recorded.' }
        : { state: 'polished', id, ok: true, smooth: !!on, ms: on ? 2700 : 3200 }, 700);
    },
    setPin(p) { localStorage.setItem('mockpin', p); },
    clearPin() { localStorage.removeItem('mockpin'); },
    hasPin: () => !!localStorage.getItem('mockpin'),
    haptic() {},
    buzz() {},
    jaapMode(on, volKeys) { window.__jaap = on && volKeys !== false; },
    pickAudio(id) { later('audioPicked', window.__pick || { id, ok: true, file: `${id}.mp3`, name: 'Sita Ram 108 times.mp3', dur: 540 }, 300); },
    removeAudio(f) { window.__removed = f; },
    chantPlay(j) {
      const c = JSON.parse(j);
      clearInterval(chant.timer);
      c.per = Math.max(1, c.per || 1); c.base = Math.min(c.startCount || 0, c.target - 1); c.skip = c.base % c.per;
      Object.assign(chant, { c, st: 'playing', loops: 0, count: c.base, saved: c.base });
      chant.t = span() * (c.skip / c.per);
      chant.timer = setInterval(chantStep, 200);
      fire('chant', chantState());
    },
    chantPause() { if (chant.st !== 'playing') return; clearInterval(chant.timer); chant.st = 'paused'; fire('chant', chantState()); },
    chantResume() { if (chant.st !== 'paused') return; chant.st = 'playing'; chant.timer = setInterval(chantStep, 200); fire('chant', chantState()); },
    chantStop() { if (!chant.c || chant.st === 'idle') return; clearInterval(chant.timer); if (chant.st !== 'done') { chantSave(); chant.st = 'stopped'; fire('chant', chantState('user')); } chant.st = 'idle'; },
    chantState: () => JSON.stringify(chant.c ? chantState() : { state: 'idle' }),
    // Soothing sounds: a stand-in that keeps the state the phone would report.
    soundsSet(j) {
      const c = JSON.parse(j);
      window.__soundsCfg = c;
      const snd = window.__snd || (window.__snd = { state: 'stopped', layers: [], timer: 0 });
      if (snd.state === 'stopped' || c.resetTimer || c.timer !== snd.timer) snd.endsAt = c.timer ? Date.now() + c.timer * 60000 : 0;
      Object.assign(snd, { state: 'playing', layers: c.layers.slice(0, 3), timer: c.timer, loading: [] });
      if (!snd.endsAt) delete snd.endsAt;
      later('sounds', { ...snd, left: snd.endsAt ? snd.endsAt - Date.now() : undefined }, 60);
    },
    soundsPause() { const snd = window.__snd; if (snd && snd.state === 'playing') { snd.state = 'paused'; snd.left = snd.endsAt ? snd.endsAt - Date.now() : undefined; later('sounds', { ...snd }, 60); } },
    soundsResume() { const snd = window.__snd; if (snd && snd.state === 'paused') { snd.state = 'playing'; if (snd.left) snd.endsAt = Date.now() + snd.left; later('sounds', { ...snd }, 60); } },
    soundsStop() { const snd = window.__snd; if (snd && snd.state !== 'stopped') { snd.state = 'stopped'; snd.layers = []; delete snd.endsAt; later('sounds', { ...snd, why: 'user' }, 60); } },
    soundsState() { return JSON.stringify(window.__snd || { state: 'stopped', layers: [] }); },
    shareImage(b64, text) { window.__shared = { b64, text }; return true; },
    openUrl(u) { console.log('open', u); return true; },
    exitApp() {},
  };
}

// Desktop stand-in for the phone's volume buttons during jaap.
if (!real) {
  window.addEventListener('keydown', (e) => {
    if (window.__jaap && (e.key === 'ArrowUp' || e.key === 'ArrowDown')) { e.preventDefault(); fire('vol', {}); }
  });
}
