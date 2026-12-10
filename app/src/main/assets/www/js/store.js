// App data (kept in this phone's WebView storage) and the "ring plan" handed to Android,
// which is all the alarm needs to ring with the right lines, voice and music.
import { N } from './native.js';
import { dayKey } from './ui.js';

const KEY = 'aura.v1';
const DEF_SETTINGS = { voice: 'heart', music: 'dawn', musicVol: 0.5, autoStopMin: 15, holdStop: true, lite: false };

export let C = null; // content.json: built-in lines, prompts, voices, music
export let G = null; // gita.json: the 701 verses with meanings
export const S = { lines: [], recs: [], alarms: [], settings: { ...DEF_SETTINGS }, done: {}, audio: {}, welcomed: false, dhyan: null };

/** Dhyan tab: Gita reading, jaap counts, how-I-feel entries, breathing. */
export function defDhyan() {
  return {
    gita: { started: false, from: 1, pos: 0, goal: 3, roman: true, fav: [], log: {}, rounds: 0 },
    jaap: { last: '', counts: {}, prog: {}, totals: {}, days: {}, drone: true, bead: 'melody', vol: 0.8, volKeys: true, custom: [], audio: {} },
    mann: [],
    breathe: { pattern: 'calm', min: 3, drone: false },
    sounds: { mix: [], timer: 30, vols: {} },
  };
}

function mergeDhyan(saved) {
  const d = defDhyan();
  if (!saved) return d;
  for (const k of Object.keys(d)) {
    if (Array.isArray(d[k])) d[k] = Array.isArray(saved[k]) ? saved[k] : d[k];
    else d[k] = { ...d[k], ...(saved[k] || {}) };
  }
  return d;
}

export async function load() {
  const [c, g] = await Promise.all([
    fetch('data/content.json').then((r) => r.json()),
    fetch('data/gita.json').then((r) => r.json()).catch(() => null),
  ]);
  C = c;
  G = g;
  let saved = null;
  try { saved = JSON.parse(localStorage.getItem(KEY) || 'null'); } catch (e) { saved = null; }
  const chosen = new Set(saved ? saved.lines.filter((l) => l.on).map((l) => l.id) : C.defaultSelected);
  const builtins = C.lines.map((l) => ({ id: l.id, text: l.text, cat: l.cat, builtin: true, on: chosen.has(l.id) }));
  const mine = saved ? saved.lines.filter((l) => !l.builtin) : [];
  S.lines = [...mine, ...builtins];
  S.recs = saved?.recs || [];
  S.alarms = saved?.alarms || [];
  S.settings = { ...DEF_SETTINGS, ...(saved?.settings || {}) };
  S.done = saved?.done || {};
  S.audio = saved?.audio || {};
  S.welcomed = !!saved?.welcomed;
  S.dhyan = mergeDhyan(saved?.dhyan);
  listRecs();
}

/**
 * "My voice" alarms keep an explicit list of recordings. Older ones with no list played every recording;
 * they get today's recordings written in, so a new recording joins an alarm only when you add it.
 */
function listRecs() {
  for (const a of S.alarms) if (a.source === 'mine' && !(a.recIds && a.recIds.length)) a.recIds = S.recs.map((r) => r.id);
}

export function persist() {
  const lines = S.lines.map((l) => (l.builtin ? { id: l.id, builtin: true, on: l.on } : l));
  localStorage.setItem(KEY, JSON.stringify({ v: 1, lines, recs: S.recs, alarms: S.alarms, settings: S.settings, done: S.done, audio: S.audio, welcomed: S.welcomed, dhyan: S.dhyan }));
}

/** Save and hand the latest plan to Android (which re-arms the alarms). */
export function save() {
  persist();
  syncSoon();
}

let syncTimer = null;
export let lastSync = null;
export function syncSoon() {
  clearTimeout(syncTimer);
  syncTimer = setTimeout(syncNow, 120);
}
export function syncNow() {
  clearTimeout(syncTimer);
  try { lastSync = JSON.parse(N.sync(JSON.stringify(plan())) || '{}'); } catch (e) { lastSync = null; }
  return lastSync;
}

export const lineById = (id) => S.lines.find((l) => l.id === id);
export const recById = (id) => S.recs.find((r) => r.id === id);
/** A recording's name. Older recordings were of a line, so the line is their name. */
export const recName = (r) => (r && (r.name || r.text)) || 'My recording';
/** What the alarm screen shows for a recording: its name, or for an older line recording, the line to say back. */
export const recShown = (r) => (r.free ? recName(r) : r.text || recName(r));
export const textOf = (id) => lineById(id)?.text || (recById(id) ? recShown(recById(id)) : '');
export const chosenLines = () => S.lines.filter((l) => l.on);

export function epochDay(d) {
  return Math.floor(Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / 864e5);
}

export function poolFor(a) {
  if (a.source === 'mine') {
    const ids = a.recIds && a.recIds.length ? a.recIds : S.recs.map((r) => r.id);
    return ids.filter((id) => recById(id));
  }
  return chosenLines().map((l) => l.id);
}

/** Alarms that play this recording (a "My voice" alarm with no list plays every recording). */
export function alarmsWith(id) {
  return S.alarms.filter((a) => a.source === 'mine' && (a.recIds && a.recIds.length ? a.recIds.includes(id) : true));
}

/** Adds a recording to an alarm (switching it to "My voice") or takes it out. */
export function setRecInAlarm(a, id, on) {
  const all = S.recs.map((r) => r.id);
  let ids = a.source === 'mine' ? (a.recIds && a.recIds.length ? [...a.recIds] : all) : [];
  if (on) {
    if (!ids.includes(id)) ids.push(id);
    a.source = 'mine';
    a.affirm = true;
  } else ids = ids.filter((x) => x !== id);
  a.recIds = ids.filter((x) => recById(x));
  if (!a.recIds.length && a.source === 'mine') a.source = 'ai'; // nothing left of yours to play
}

/** Which lines an alarm reads on a given day. Same rule as Store.linesFor on the Android side. */
export function setFor(a, date) {
  const ids = poolFor(a);
  const count = Math.min(10, Math.max(1, a.count || 5));
  if (ids.length <= count) return ids;
  if (a.order === 'same') return ids.slice(0, count);
  const k = epochDay(date);
  const start = (((k * count) % ids.length) + ids.length) % ids.length;
  return Array.from({ length: count }, (_, i) => ids[(start + i) % ids.length]);
}

export function nextAt(a, from = new Date()) {
  const d = new Date(from);
  d.setHours(a.h, a.m, 0, 0);
  if (d <= from) d.setDate(d.getDate() + 1);
  if (!a.days || !a.days.length) return d;
  for (let i = 0; i < 8; i++) {
    if (a.days.includes(d.getDay())) return d;
    d.setDate(d.getDate() + 1);
    d.setHours(a.h, a.m, 0, 0);
  }
  return null;
}

export function nextAlarm() {
  let best = null;
  for (const a of S.alarms) {
    if (!a.on) continue;
    const at = nextAt(a);
    if (at && (!best || at < best.at)) best = { a, at };
  }
  return best;
}

export const mornings = () => Object.values(S.done).filter((v) => v === 'done').length;

export function newAlarm() {
  return {
    id: 'a' + Date.now().toString(36), h: 6, m: 30, days: [1, 2, 3, 4, 5], on: true, label: '',
    affirm: true, source: 'ai', voice: S.settings.voice, music: S.settings.music, count: 5, order: 'rotate',
    stop: 'speak', snooze: 0, vibrate: true, gentle: true, recIds: [], shlok: false,
  };
}

export function plan() {
  const texts = {};
  for (const l of S.lines) texts[l.id] = l.text;
  for (const r of S.recs) texts[r.id] = recShown(r);
  return {
    v: 1,
    alarms: S.alarms.map((a) => ({ ...a, pool: poolFor(a) })),
    texts,
    // Recordings of anything you like: the alarm stops when you say a few words of your own (or type anything).
    free: Object.fromEntries(S.recs.filter((r) => r.free).map((r) => [r.id, true])),
    settings: { autoStopMin: S.settings.autoStopMin, holdStop: S.settings.holdStop, musicVol: S.settings.musicVol },
    mornings: mornings(),
    gita: gitaPlan(),
  };
}

// ---- Gita: "today's shlok" for alarms that end with one ----
export const verseRef = (x) => `${x[0]}.${x[1]}`;
export function verseIndex(ref) {
  if (!G) return -1;
  const [c, v] = String(ref).split('.').map(Number);
  return G.verses.findIndex((x) => x[0] === c && x[1] === v);
}

/** The next few unread verses, so an alarm can show one even if the app isn't opened for a few days. */
function gitaPlan() {
  if (!G || !S.dhyan || !S.alarms.some((a) => a.shlok)) return null;
  const g = S.dhyan.gita;
  const start = g.started ? g.pos : 0;
  const list = G.verses.slice(start, start + 7).map((x) => ({ ref: verseRef(x), sa: x[3], en: x[5] }));
  return list.length ? { list } : null;
}

/** One verse marked as read (here or on the alarm screen) moves the reading on and counts for the streak. */
export function markVerseRead(ref, date) {
  const g = S.dhyan.gita;
  const i = verseIndex(ref);
  if (i < 0 || i !== (g.started ? g.pos : 0)) return false;
  if (!g.started) { g.started = true; g.from = 1; }
  g.pos = i + 1;
  const k = date || dayKey();
  g.log[k] = (g.log[k] || 0) + 1;
  if (g.pos >= G.verses.length) g.rounds = (g.rounds || 0) + 1;
  return true;
}

// ---- your own lines in the AI voices (made on the phone, once) ----
const asked = new Set();
export function voicesInUse() {
  const v = new Set([S.settings.voice]);
  for (const a of S.alarms) if (a.affirm && a.source !== 'mine') v.add(a.voice || S.settings.voice);
  return [...v];
}
export function ensureAudio() {
  for (const l of S.lines) {
    if (l.builtin) continue;
    for (const v of voicesInUse()) {
      const key = `${l.id}|${v}`;
      if (S.audio[l.id]?.[v] || asked.has(key)) continue;
      asked.add(key);
      N.render(l.id, l.text, v);
    }
  }
}
export function onRendered(d) {
  asked.delete(`${d.id}|${d.voice}`);
  if (!lineById(d.id)) return;
  S.audio[d.id] = S.audio[d.id] || {};
  S.audio[d.id][d.voice] = !!d.ok;
  persist();
}
export function audioReady(l, voice = S.settings.voice) {
  return l.builtin || !!S.audio[l.id]?.[voice];
}

export function addLine(text) {
  const l = { id: 'u' + Date.now().toString(36) + Math.floor(Math.random() * 99), text: text.trim(), cat: 'mine', builtin: false, on: true, created: Date.now() };
  S.lines.unshift(l);
  save();
  ensureAudio();
  return l;
}

export function editLine(l, text) {
  l.text = text.trim();
  delete S.audio[l.id];
  N.dropAudio(l.id);
  save();
  ensureAudio();
}

export function removeLine(l) {
  S.lines = S.lines.filter((x) => x !== l);
  delete S.audio[l.id];
  N.dropAudio(l.id);
  save();
}

/** Things that happened while the app was closed: alarms done, one-time alarms used up, snoozes. */
/** Chants counted by the phone's chant player (a singer's recording) while the app wasn't looking. */
function addJaap(x) {
  const J = S.dhyan.jaap;
  const n = Math.max(0, Math.round(Number(x.n) || 0));
  const k = x.date || dayKey();
  J.log = J.log || {};
  J.log[k] = J.log[k] || {};
  J.log[k][x.id] = (J.log[k][x.id] || 0) + n;
  J.totals[x.id] = (J.totals[x.id] || 0) + n;
  const at = Number(x.at) || 0;
  J.prog[x.id] = at >= Number(x.target) ? 0 : at;
}

export function takeActions() {
  let list = [];
  try { list = JSON.parse(N.takeActions() || '[]'); } catch (e) { list = []; }
  const notes = [];
  for (const x of list) {
    if (x.type === 'done' && x.date) S.done[x.date] = 'done';
    if (x.type === 'once') { const a = S.alarms.find((y) => y.id === x.id); if (a) a.on = false; }
    if (x.type === 'snooze') notes.push('Snoozed');
    if (x.type === 'gita' && x.ref) markVerseRead(x.ref, x.date);
    if (x.type === 'jaap' && x.id) addJaap(x);
  }
  if (list.length) persist();
  return { count: list.length, notes };
}

export function loadDemo() {
  const now = new Date();
  S.alarms = [
    { ...newAlarm(), id: 'a_demo1', h: 6, m: 30, days: [1, 2, 3, 4, 5], label: 'Weekday wake-up' },
    { ...newAlarm(), id: 'a_demo2', h: 8, m: 0, days: [0, 6], label: 'Slow weekend', source: 'mine', music: 'keys', stop: 'button', voice: 'nicole' },
  ];
  S.lines = S.lines.filter((l) => l.builtin);
  S.lines.unshift({ id: 'u_demo1', text: 'I show up for my family with patience and love.', cat: 'mine', builtin: false, on: true, created: Date.now() });
  S.lines.unshift({ id: 'u_demo2', text: 'Every plan I make today moves me closer to my goals.', cat: 'mine', builtin: false, on: true, created: Date.now() });
  S.recs = [
    { id: 'r_demo1', name: 'Note to myself', ms: 48000, created: Date.now(), free: true, smooth: true, music: 'keys' },
    { id: 'r_demo2', name: 'Before the big day', ms: 95000, created: Date.now(), free: true, smooth: true, music: 'rain' },
  ];
  S.done = {};
  for (let i = 1; i <= 13; i++) {
    if (i === 4) continue;
    const d = new Date(now);
    d.setDate(d.getDate() - i);
    S.done[dayKey(d)] = 'done';
  }
  S.welcomed = true;
  listRecs();
  save();
}
