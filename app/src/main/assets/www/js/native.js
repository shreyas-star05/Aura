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
  return {
    ready: () => JSON.stringify({ inApp: false, version: 'web', debug: true, demo: q.has('demo'), screen: q.get('screen') || undefined, sheet: q.get('sheet') || undefined }),
    sync: (j) => { window.__plan = JSON.parse(j); return JSON.stringify({ count: 1, exact: true, next: Date.now() + 3.6e6 }); },
    takeActions: () => '[]',
    alarmStatus: () => JSON.stringify({ notifications: true, exact: true, fullScreen: true, battery: q.has('battery'), mic: true, brand: 'samsung' }),
    requestAlarmPermissions() {},
    openSettings() {},
    askMic() { later('permissions', {}); },
    preview(j) {
      const o = JSON.parse(j);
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
    recDelete() {},
    setPin(p) { localStorage.setItem('mockpin', p); },
    clearPin() { localStorage.removeItem('mockpin'); },
    hasPin: () => !!localStorage.getItem('mockpin'),
    haptic() {},
    buzz() {},
    jaapMode(on) { window.__jaap = on; },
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
