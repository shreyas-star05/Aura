// Small helpers shared by the app and the ringing screen.
export const $ = (s, r = document) => r.querySelector(s);
export const $$ = (s, r = document) => Array.from(r.querySelectorAll(s));

export function esc(s) {
  return String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

const svg = (p, extra = '') => `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" ${extra}>${p}</svg>`;

export const I = {
  sun: svg('<circle cx="12" cy="12" r="4.2"/><path d="M12 2.5v2.2M12 19.3v2.2M4.6 4.6l1.6 1.6M17.8 17.8l1.6 1.6M2.5 12h2.2M19.3 12h2.2M4.6 19.4l1.6-1.6M17.8 6.2l1.6-1.6"/>'),
  alarm: svg('<circle cx="12" cy="13" r="7.5"/><path d="M12 9v4.2l2.6 1.6M4.5 4.5 2.8 6.2M19.5 4.5l1.7 1.7"/>'),
  lines: svg('<path d="M12 3.5l1.6 3.9 4.2.4-3.2 2.8 1 4.1L12 12.5l-3.6 2.2 1-4.1-3.2-2.8 4.2-.4z"/><path d="M5 19h14M8 22h8"/>'),
  mic: svg('<rect x="9" y="2.8" width="6" height="11.5" rx="3"/><path d="M5.5 11a6.5 6.5 0 0 0 13 0M12 17.5v3.5"/>'),
  sliders: svg('<path d="M4 7h10M18 7h2M4 17h4M12 17h8"/><circle cx="16" cy="7" r="2.2"/><circle cx="10" cy="17" r="2.2"/>'),
  plus: svg('<path d="M12 5v14M5 12h14"/>'),
  play: svg('<path d="M8 5.5v13l10.5-6.5z" fill="currentColor"/>'),
  stop: svg('<rect x="7" y="7" width="10" height="10" rx="2" fill="currentColor"/>'),
  pause: svg('<rect x="6.6" y="5.5" width="3.6" height="13" rx="1.2" fill="currentColor"/><rect x="13.8" y="5.5" width="3.6" height="13" rx="1.2" fill="currentColor"/>'),
  check: svg('<path d="M5 12.5l4.5 4.5L19 7.5"/>', 'stroke-width="2.6"'),
  trash: svg('<path d="M4.5 7h15M9.5 7V4.8h5V7M6.5 7l1 12.5h9l1-12.5"/>'),
  edit: svg('<path d="M4 20l1-4.5L15.5 5a2 2 0 0 1 2.8 0l.7.7a2 2 0 0 1 0 2.8L8.5 19z"/>'),
  camera: svg('<path d="M3.5 8.5h3.3l1.7-2.5h7l1.7 2.5h3.3v10.5h-17z"/><circle cx="12" cy="13.5" r="3.6"/>'),
  image: svg('<rect x="3.5" y="4.5" width="17" height="15" rx="3"/><circle cx="9" cy="10" r="1.8"/><path d="M4 17l5-4.5 4 3.5 3-2.5 4.5 3.5"/>'),
  type: svg('<path d="M5 7V5h14v2M12 5v14M9 19h6"/>'),
  lock: svg('<rect x="5" y="10.5" width="14" height="10" rx="2.5"/><path d="M8.5 10.5V7.5a3.5 3.5 0 0 1 7 0v3"/>'),
  bell: svg('<path d="M6 16.5V11a6 6 0 0 1 12 0v5.5l1.5 1.5h-15z"/><path d="M10 20.5a2 2 0 0 0 4 0"/>'),
  close: svg('<path d="M6 6l12 12M18 6L6 18"/>'),
  sound: svg('<path d="M4 9.5v5h3.5L12 18.5v-13L7.5 9.5z"/><path d="M15.5 9a4 4 0 0 1 0 6M18 6.5a7.5 7.5 0 0 1 0 11"/>'),
  rain: svg('<path d="M7 14.5a3.6 3.6 0 0 1 .3-7.2 5 5 0 0 1 9.5 1.3 3 3 0 0 1 .2 5.9z"/><path d="M8.5 17.5l-1 2.6M12.5 17.5l-1 2.6M16.5 17.5l-1 2.6"/>'),
  storm: svg('<path d="M7 14.5a3.6 3.6 0 0 1 .3-7.2 5 5 0 0 1 9.5 1.3 3 3 0 0 1 .2 5.9z"/><path d="M12.6 14.8l-2 3.4h3l-2 3.4"/>'),
  wave: svg('<path d="M2.5 9.5c2 0 2-1.6 4-1.6s2 1.6 4 1.6 2-1.6 4-1.6 2 1.6 4 1.6 2-1.6 3-1.6M2.5 14.5c2 0 2-1.6 4-1.6s2 1.6 4 1.6 2-1.6 4-1.6 2 1.6 4 1.6 2-1.6 3-1.6M2.5 19.5c2 0 2-1.6 4-1.6s2 1.6 4 1.6 2-1.6 4-1.6 2 1.6 4 1.6 2-1.6 3-1.6"/>'),
  drop: svg('<path d="M12 3.5c-2.8 3.6-5 6.6-5 9.4a5 5 0 0 0 10 0c0-2.8-2.2-5.8-5-9.4z"/><path d="M9.6 13.6a2.5 2.5 0 0 0 2.4 2.4"/>'),
  tree: svg('<path d="M12 21v-4.5M12 3l-5.2 7h2.9L5.5 15.5h13L14.3 10h2.9z"/>'),
  moon: svg('<path d="M19.5 14.5A7.5 7.5 0 0 1 9.5 4.5a7.5 7.5 0 1 0 10 10z"/><path d="M17 3.5v3M15.5 5h3"/>'),
  wind: svg('<path d="M3 8.5h11a2.6 2.6 0 1 0-2.6-2.6M3 12.5h15a2.8 2.8 0 1 1-2.8 2.8M3 16.5h7"/>'),
  noise: svg('<path d="M3 12h1.5M6 8.5v7M9 5.5v13M12 9v6M15 6.5v11M18 9.5v5M20.5 12H21"/>'),
  sine: svg('<path d="M2.5 12c2.4-6.5 4.8-6.5 7.2 0s4.8 6.5 7.2 0c1.2-3.2 2.4-4.4 4.6-4.1"/>'),
  wave: svg('<path d="M3 12h2M7 8v8M11 5v14M15 8v8M19 10.5v3M21 12h0"/>'),
  sparkle: svg('<path d="M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8z"/>'),
  lotus: svg('<path d="M12 4.6c-2 1.7-2.6 3.8-2.6 5.7 0 2.2 1.1 4.1 2.6 5.3 1.5-1.2 2.6-3.1 2.6-5.3 0-1.9-.6-4-2.6-5.7z"/><path d="M11.4 15.6c-2.5.2-5.3-1-7.2-4 2.4-.6 5-.1 6.9 1.6M12.6 15.6c2.5.2 5.3-1 7.2-4-2.4-.6-5-.1-6.9 1.6"/><path d="M4 19c3.5-1.4 12.5-1.4 16 0"/>'),
  back: svg('<path d="M15 5l-7 7 7 7"/>'),
  arrow: svg('<path d="M5 12h13M13 6l6 6-6 6"/>'),
  heart: svg('<path d="M12 19.5s-7.5-4.6-7.5-10.1A4.3 4.3 0 0 1 12 6.9a4.3 4.3 0 0 1 7.5 2.5c0 5.5-7.5 10.1-7.5 10.1z"/>'),
  heartFill: svg('<path d="M12 19.5s-7.5-4.6-7.5-10.1A4.3 4.3 0 0 1 12 6.9a4.3 4.3 0 0 1 7.5 2.5c0 5.5-7.5 10.1-7.5 10.1z" fill="currentColor"/>'),
  share: svg('<circle cx="6" cy="12" r="2.3"/><circle cx="17.5" cy="6" r="2.3"/><circle cx="17.5" cy="18" r="2.3"/><path d="M8.1 10.9l7.3-3.8M8.1 13.1l7.3 3.8"/>'),
  more: svg('<circle cx="5.5" cy="12" r="1.3" fill="currentColor"/><circle cx="12" cy="12" r="1.3" fill="currentColor"/><circle cx="18.5" cy="12" r="1.3" fill="currentColor"/>'),
  reset: svg('<path d="M4.6 12a7.4 7.4 0 1 0 2.2-5.3M4.6 4.6v3.9h3.9"/>'),
  book: svg('<path d="M3.8 5.6c2.9-1 5.8-1 8.2.8 2.4-1.8 5.3-1.8 8.2-.8v12.9c-2.9-1-5.8-1-8.2.8-2.4-1.8-5.3-1.8-8.2-.8z"/><path d="M12 6.4v13"/>'),
  breathe: svg('<path d="M3 9h10.5a3 3 0 1 0-3-3M3 15h14.5a3 3 0 1 1-3 3M3 12h7.5"/>'),
  music: svg('<path d="M9 17.5V6l10-2v11.5"/><circle cx="6.5" cy="17.5" r="2.5"/><circle cx="16.5" cy="15.5" r="2.5"/>'),
  yt: svg('<rect x="2.8" y="5.5" width="18.4" height="13" rx="4"/><path d="M10.2 9.1v5.8l5-2.9z" fill="currentColor"/>'),
  mala: svg('<circle cx="12" cy="10.5" r="6.8" stroke-width="2.5" stroke-dasharray=".01 3.56"/><path d="M12 17.6v3.6"/>'),
  smile: svg('<circle cx="12" cy="12" r="8.6"/><path d="M8.6 14c1.9 2.1 4.9 2.1 6.8 0"/><circle cx="9" cy="10" r=".7" fill="currentColor"/><circle cx="15" cy="10" r=".7" fill="currentColor"/>'),
};

const MOUTH = { 1: 'M8.6 16.4c1.9-2.1 4.9-2.1 6.8 0', 2: 'M9 15.7c1.8-.9 4.2-.9 6 0', 3: 'M9 15.2h6', 4: 'M8.7 14.3c1.8 2 4.8 2 6.6 0', 5: 'M8.2 13.9c2 2.9 5.6 2.9 7.6 0' };
/** A small line-drawn face for a mood from 1 (low) to 5 (peaceful). */
export function face(v, size = 30) {
  const eyes = v === 5
    ? '<path d="M8 10.3c.6-.6 1.4-.6 2 0M14 10.3c.6-.6 1.4-.6 2 0"/>'
    : '<circle cx="9" cy="10" r=".95" fill="currentColor" stroke="none"/><circle cx="15" cy="10" r=".95" fill="currentColor" stroke="none"/>';
  return `<svg viewBox="0 0 24 24" width="${size}" height="${size}" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"><circle cx="12" cy="12" r="9"/>${eyes}<path d="${MOUTH[v] || MOUTH[3]}"/></svg>`;
}

let toastTimer = null;
export function toast(msg, ms = 2600) {
  let t = $('#toast');
  if (!t) {
    t = document.createElement('div');
    t.id = 'toast';
    t.className = 'toast glass';
    document.body.appendChild(t);
  }
  t.textContent = msg;
  t.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => t.classList.remove('show'), ms);
}

/** Opens a bottom sheet. Returns { el, close }. Only one sheet at a time. */
let openOne = null;
export function sheet(html, { onClose } = {}) {
  if (openOne) openOne.close(true);
  const scrim = document.createElement('div');
  scrim.className = 'scrim';
  const el = document.createElement('div');
  el.className = 'sheet glass';
  el.innerHTML = `<div class="grab"></div>${html}`;
  document.body.append(scrim, el);
  requestAnimationFrame(() => { scrim.classList.add('show'); el.classList.add('show'); });
  let closed = false;
  const s = {
    el,
    set(h) { el.innerHTML = `<div class="grab"></div>${h}`; },
    close(quick) {
      if (closed) return;
      closed = true;
      if (openOne === s) openOne = null;
      scrim.classList.remove('show');
      el.classList.remove('show');
      setTimeout(() => { scrim.remove(); el.remove(); }, quick ? 0 : 260);
      if (onClose) onClose();
    },
  };
  scrim.addEventListener('click', () => s.close());
  openOne = s;
  return s;
}
export const currentSheet = () => openOne;

export function fmt12(h, m) {
  const ap = h < 12 ? 'am' : 'pm';
  const hh = h % 12 === 0 ? 12 : h % 12;
  return { t: `${hh}:${String(m).padStart(2, '0')}`, ap };
}

const SHORT = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
export const LETTER = ['S', 'M', 'T', 'W', 'T', 'F', 'S'];
export function daysLabel(days) {
  const d = [...(days || [])].sort();
  if (!d.length) return 'Once';
  if (d.length === 7) return 'Every day';
  if (d.join() === '1,2,3,4,5') return 'Weekdays';
  if (d.join() === '0,6') return 'Weekends';
  return d.map((x) => SHORT[x]).join(', ');
}

export function dayKey(d = new Date()) {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

export function inWords(ms) {
  const min = Math.max(0, Math.round(ms / 60000));
  const h = Math.floor(min / 60);
  const m = min % 60;
  if (h >= 24) return `in ${Math.round(h / 24)} day${Math.round(h / 24) > 1 ? 's' : ''}`;
  if (h === 0) return `in ${m} min`;
  return `in ${h} h ${m} min`;
}

export function pad3(n) {
  return String(n).padStart(3, '0');
}
