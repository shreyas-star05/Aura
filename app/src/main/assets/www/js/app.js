// Aura app screens: Today, Alarms, Lines (with My voice), Dhyan, Settings.
import { N, on } from './native.js';
import * as st from './store.js';
import * as dh from './dhyan.js';
import { $, $$, esc, I, toast, sheet, currentSheet, fmt12, daysLabel, LETTER, dayKey, inWords } from './ui.js';

const S = st.S;
const app = document.getElementById('app');
let C = null;
let tab = 'today';
let linesFilter = 'all';
let linesView = 'lines'; // lines | voice
let boot = {};
let previewing = null; // { where }
let ed = null; // open alarm editor: { d, orig, s }
let add = null; // open "add a line" sheet
let rec = null; // open "record" sheet
let pin = null; // open PIN sheet
let quiet = false; // test build: don't make AI-voice audio while taking screenshots

const TABS = [
  ['today', 'Today', I.sun],
  ['alarms', 'Alarms', I.alarm],
  ['lines', 'Lines', I.lines],
  ['dhyan', 'Dhyan', I.lotus],
  ['settings', 'Settings', I.sliders],
];
const CAT = () => Object.fromEntries([...C.categories.map((c) => [c.id, c.name]), ['mine', 'Mine']]);
const STOP_HINT = {
  speak: 'After the lines, say each one back. The mic listens until you do.',
  type: 'After the lines, type each one back to stop the alarm.',
  button: 'After the lines, tap “I’m awake”.',
};
// For alarms that play your own recordings of anything (there is no line to repeat).
const STOP_HINT_FREE = {
  speak: 'After your recording, say a few words of your own. The mic listens until you do.',
  type: 'After your recording, type anything to stop the alarm.',
  button: 'After your recording, tap “I’m awake”.',
};
/** True when an alarm only plays recordings of anything, so it stops on any words of your own. */
const freeAlarm = (a) => { const p = a.source === 'mine' ? st.poolFor(a) : []; return p.length > 0 && p.every((id) => st.recById(id)?.free); };

// ---------------- start ----------------

async function start() {
  await st.load();
  C = st.C;
  await dh.init({ render: (keep) => render(keep) });
  try { boot = JSON.parse(N.ready() || '{}'); } catch (e) { boot = {}; }
  if (boot.demo) { st.loadDemo(); dh.demo(); }
  if ('lite' in boot) { S.settings.lite = !!boot.lite; st.persist(); }
  st.takeActions();
  document.body.classList.toggle('lite', !!S.settings.lite);
  if (boot.screen === 'voice') { tab = 'lines'; linesView = 'voice'; } else if (boot.screen) tab = boot.screen;
  render();
  st.syncNow();
  if (boot.quiet) quiet = true;
  if (!quiet) st.ensureAudio();
  if (boot.sheet) openNamed(boot.sheet);
}

const DHYAN_NAMES = ['gita', 'mann', 'verse', 'jaap', 'chants', 'breathe', 'share', 'sounds'];

function openNamed(name) {
  if (DHYAN_NAMES.includes(String(name).split(':')[0])) {
    if (tab !== 'dhyan') { tab = 'dhyan'; render(false); }
    dh.openNamed(name);
    return;
  }
  if (name === 'alarm') openAlarm(S.alarms[0]?.id);
  if (name === 'add') openAdd('type');
  if (name === 'record') openRec();
  if (name === 'pin') openPin();
}

function go(t) {
  if (t === 'dhyan' && tab === 'dhyan') dh.home(); // tapping Dhyan again goes back to its first page
  if (t === 'voice') { t = 'lines'; linesView = 'voice'; }
  tab = t;
  stopPreview();
  render(false);
}

function render(keepScroll = true) {
  const old = $('#screen');
  const y = keepScroll && old ? old.scrollTop : 0;
  const screens = { today: todayHtml, alarms: alarmsHtml, lines: linesHtml, dhyan: dh.html, settings: settingsHtml };
  document.body.classList.toggle('dhyan', tab === 'dhyan');
  app.innerHTML = `<main class="screen" id="screen">${(screens[tab] || todayHtml)()}</main>${navHtml()}`;
  $('#screen').scrollTop = y;
}

function navHtml() {
  return `<nav class="nav glass">${TABS.map(([k, label, icon]) => `<button class="${tab === k ? 'on' : ''}" data-act="tab" data-v="${k}">${icon}<span>${label}</span></button>`).join('')}</nav>`;
}

// ---------------- pieces ----------------

const voiceName = (k) => C.voices.find((v) => v.key === k)?.name || 'Heart';
const musicName = (k) => C.music.find((m) => m.key === k)?.name || 'Dawn';

function summaryChips(a) {
  if (!a.affirm) return `<span class="chip">${I.bell} Normal alarm sound</span>`;
  const mine = a.source === 'mine';
  const v = mine ? 'My voice' : `${voiceName(a.voice)} voice`;
  const stop = (freeAlarm(a) ? { speak: 'Say a few words', type: 'Type anything', button: 'Tap to stop' }
    : { speak: 'Say them back', type: 'Type them back', button: 'Tap to stop' })[a.stop] || '';
  const pool = st.poolFor(a).length;
  const n = mine ? Math.min(a.count, pool) : a.count;
  const what = !pool ? (mine ? 'No recordings' : 'No lines chosen') : mine ? `${n} recording${n === 1 ? '' : 's'}` : `${a.count} lines`;
  return [v, musicName(a.music), what, pool ? stop : 'Tap to stop'].map((x) => `<span class="chip">${esc(x)}</span>`).join('');
}

function sw(act, key, on) {
  return `<label class="switch"><input type="checkbox" data-act="${act}" data-k="${key}" ${on ? 'checked' : ''}><span class="track"></span><span class="knob"></span></label>`;
}

function seg(act, key, opts, val) {
  return `<div class="seg">${opts.map(([v, l]) => `<button data-act="${act}" data-k="${key}" data-v="${v}" class="${String(v) === String(val) ? 'on' : ''}">${l}</button>`).join('')}</div>`;
}

function voicesPicker(act, val) {
  return `<div class="list">${C.voices.map((v) => `<div class="voice-card ${v.key === val ? 'on' : ''}" data-act="${act}" data-v="${v.key}">
    <div class="grow"><b>${esc(v.name)}</b><div class="faint small">${esc(v.note)}</div></div>
    <button class="mini" data-act="sample-voice" data-v="${v.key}" aria-label="Listen">${I.play}</button></div>`).join('')}</div>`;
}

function musicPicker(act, val) {
  return `<div class="chips">${C.music.map((m) => `<button class="chip ${m.key === val ? 'on' : ''}" data-act="${act}" data-v="${m.key}">${esc(m.name)}</button>`).join('')}</div>
    ${val !== 'none' ? `<button class="btn ghost sm" style="margin-top:10px" data-act="sample-music" data-v="${val}">${I.play} Listen to ${esc(musicName(val))}</button>` : ''}`;
}

function status() {
  try { return JSON.parse(N.alarmStatus() || '{}'); } catch (e) { return {}; }
}

function reliabilityRows(full) {
  const s = status();
  const needMic = S.alarms.some((a) => a.on && a.affirm && a.stop === 'speak');
  const rows = [
    ['notifications', 'Notifications', 'Shows the alarm screen', s.notifications !== false, 'notif'],
    ['exact', 'Alarms on time', 'Lets Aura ring at the exact minute', s.exact !== false, 'exact'],
    ['fullScreen', 'Full-screen alarm', 'Opens over the lock screen', s.fullScreen !== false, 'fullscreen'],
    ['battery', 'Run in background', s.brand && /samsung/i.test(s.brand)
      ? 'Also: Settings › Battery › Background usage limits › Never sleeping apps › add Aura'
      : 'So the phone never puts Aura to sleep', s.battery !== false, 'battery'],
    ['mic', 'Microphone', 'To say lines back and record your voice', s.mic !== false || !needMic, 'mic'],
  ];
  const bad = rows.filter((r) => !r[3]);
  if (!full && !bad.length) return '';
  const list = (full ? rows : bad).map(([, name, note, ok, fix]) => `<div class="status-row"><span class="${ok ? 'ok' : 'bad'}">${ok ? I.check : I.bell}</span>
    <div class="grow"><b>${name}</b><div class="faint small">${note}</div></div>${ok ? '' : `<button class="btn ghost sm" data-act="fix" data-v="${fix}">Fix</button>`}</div>`).join('');
  return full ? list : `<section class="card glass warn"><div class="eyebrow" style="margin-bottom:6px">So your alarm always rings</div>${list}</section>`;
}

function weekHtml() {
  const today = new Date();
  const cells = [];
  for (let i = 6; i >= 0; i--) {
    const d = new Date(today);
    d.setDate(d.getDate() - i);
    const done = S.done[dayKey(d)] === 'done';
    cells.push(`<div class="d ${done ? 'done' : ''} ${i === 0 ? 'today' : ''}"><i></i>${LETTER[d.getDay()]}</div>`);
  }
  return `<section class="glass week">${cells.join('')}</section>`;
}

// ---------------- Today ----------------

function sameDay(a, b) { return a.toDateString() === b.toDateString(); }

function todayHtml() {
  const now = new Date();
  const hr = now.getHours();
  const greet = hr < 12 ? 'Good morning' : hr < 17 ? 'Good afternoon' : 'Good evening';
  const m = st.mornings();
  let h = `<div class="top"><div><div class="eyebrow">${now.toLocaleDateString('en-IN', { weekday: 'long', day: 'numeric', month: 'short' })}</div><h1>${greet}</h1></div>
    ${m ? `<div class="streak glass">✦ <b>${m}</b> ${m === 1 ? 'morning' : 'mornings'}</div>` : ''}</div>`;
  if (!S.welcomed) {
    h += `<section class="card glass"><h2>Welcome to Aura</h2><div class="muted stack small">
      <div>1 · Choose the lines you want to hear in <b>Lines</b>.</div>
      <div>2 · Set an alarm. Aura reads 5 of them each morning, a new set every day.</div>
      <div>3 · Listen, then say them back to stop the alarm.</div></div>
      <button class="btn sm" style="margin-top:14px" data-act="welcome-ok">Got it</button></section>`;
  }
  const n = st.nextAlarm();
  if (n) {
    const t = fmt12(n.a.h, n.a.m);
    const tomorrow = new Date(now);
    tomorrow.setDate(now.getDate() + 1);
    const when = sameDay(n.at, now) ? 'Today' : sameDay(n.at, tomorrow) ? 'Tomorrow' : n.at.toLocaleDateString('en-IN', { weekday: 'long' });
    h += `<section class="card glass" data-act="alarm-edit" data-id="${n.a.id}"><div class="eyebrow">Next alarm</div>
      <div class="time-big">${t.t}<small>${t.ap}</small></div>
      <div class="muted">${when} · ${inWords(n.at - now)} · ${daysLabel(n.a.days)}</div>
      <div class="chips" style="margin-top:12px">${summaryChips(n.a)}</div></section>`;
    const ids = n.a.affirm ? st.setFor(n.a, n.at) : [];
    if (ids.length) {
      h += `<section class="card glass"><div class="between"><div class="eyebrow">${when === 'Today' ? 'Today’s' : `${when}’s`} ${ids.length} lines</div>
        <button class="btn ghost sm" data-act="preview-next">${previewing ? `${I.stop} Stop` : `${I.play} Hear it`}</button></div>
        <ol class="lines-preview ${previewing ? 'playing' : ''}" id="pv">${ids.map((id, i) => `<li data-i="${i}"><span class="dot c${i % 10}"></span><span>${esc(st.textOf(id))}</span></li>`).join('')}</ol></section>`;
    } else if (n.a.affirm) {
      h += `<section class="card glass"><div class="muted">${n.a.source === 'mine' ? 'No recordings yet — record a line in Lines › My voice.' : 'No lines chosen — pick some in Lines.'}</div></section>`;
    }
  } else {
    h += `<section class="card glass center"><div class="eyebrow">No alarm yet</div>
      <p class="muted">Set a wake-up alarm and Aura will read your lines to you each morning.</p>
      <button class="btn" data-act="alarm-new">${I.plus} Set an alarm</button></section>`;
  }
  h += `<div class="quick"><button class="glass" data-act="line-add">${I.plus}<b>Add a line</b><span class="faint small">Type, speak or a photo</span></button>
    <button class="glass" data-act="rec-new">${I.mic}<b>Record my voice</b><span class="faint small">Wake up to yourself</span></button></div>`;
  h += weekHtml();
  return h;
}

// ---------------- Alarms ----------------

function alarmsHtml() {
  let h = `<div class="top"><h1>Alarms</h1><button class="btn sm" data-act="alarm-new">${I.plus} New</button></div>`;
  h += reliabilityRows(false);
  if (!S.alarms.length) h += `<section class="card glass center"><p class="muted">No alarms yet. Tap New to set one.</p></section>`;
  const list = [...S.alarms].sort((a, b) => a.h * 60 + a.m - (b.h * 60 + b.m));
  for (const a of list) {
    const t = fmt12(a.h, a.m);
    h += `<section class="card glass alarm-card ${a.on ? '' : 'off'}" data-act="alarm-edit" data-id="${a.id}">
      <div class="between"><div><div class="time-mid">${t.t}<small>${t.ap}</small></div>
      <div class="muted small" style="margin-top:6px">${esc(a.label || 'Alarm')} · ${daysLabel(a.days)}</div></div>
      ${sw('alarm-toggle', a.id, a.on)}</div><div class="chips meta">${summaryChips(a)}</div></section>`;
  }
  return h;
}

function alarmEditorHtml() {
  const d = ed.d;
  const time = `${String(d.h).padStart(2, '0')}:${String(d.m).padStart(2, '0')}`;
  const pool = st.poolFor(d).length;
  const poolNote = d.source === 'mine'
    ? `${pool} recording${pool === 1 ? '' : 's'} to choose from`
    : `${pool} chosen line${pool === 1 ? '' : 's'} to choose from`;
  return `<h2>${ed.orig ? 'Edit alarm' : 'New alarm'}</h2>
    <div class="field"><input class="input" type="time" value="${time}" data-ed="time" style="font-size:30px;text-align:center;font-weight:300"></div>
    <div class="field"><label>Repeat</label><div class="chips">${[1, 2, 3, 4, 5, 6, 0].map((x) => `<button class="chip ${d.days.includes(x) ? 'on' : ''}" style="width:40px;justify-content:center" data-act="ed-day" data-v="${x}">${LETTER[x]}</button>`).join('')}</div>
      <div class="faint small" style="margin:8px 4px 0">${daysLabel(d.days)}</div></div>
    <div class="field"><label>Name (optional)</label><input class="input" type="text" maxlength="40" placeholder="Wake-up" value="${esc(d.label)}" data-ed="label"></div>
    <div class="between field"><div><b>Wake with affirmations</b><div class="faint small">Off = the phone’s normal alarm sound</div></div>${sw('ed-switch', 'affirm', d.affirm)}</div>
    <div class="${d.affirm ? '' : 'hide'}">
      <div class="field"><label>Voice</label>${seg('ed-seg', 'source', [['ai', 'AI voice'], ['mine', 'My voice']], d.source)}</div>
      <div class="field">${d.source === 'mine' ? edRecsHtml(d) : voicesPicker('ed-voice', d.voice)}</div>
      <div class="field"><label>Music</label>${musicPicker('ed-music', d.music)}</div>
      <div class="field between"><div><b>${d.source === 'mine' ? 'Recordings each time' : 'Lines each morning'}</b><div class="faint small">${poolNote}</div></div>
        <div class="stepper"><button class="icon-btn" data-act="ed-count" data-v="-1">−</button><b>${d.count}</b><button class="icon-btn" data-act="ed-count" data-v="1">+</button></div></div>
      <div class="field"><label>Order</label>${seg('ed-seg', 'order', [['rotate', 'New set each day'], ['same', 'Same lines']], d.order)}</div>
      <div class="field"><label>How to stop it</label>${seg('ed-seg', 'stop', freeAlarm(d)
    ? [['speak', 'Say something'], ['type', 'Type something'], ['button', 'Tap a button']]
    : [['speak', 'Say them'], ['type', 'Type them'], ['button', 'Tap a button']], d.stop)}
        <div class="faint small" style="margin:8px 4px 0">${(freeAlarm(d) ? STOP_HINT_FREE : STOP_HINT)[d.stop] || ''}</div></div>
    </div>
    <div class="field"><label>Snooze</label>${seg('ed-seg', 'snooze', [[0, 'Off'], [5, '5 min'], [10, '10 min']], d.snooze)}</div>
    <div class="between field"><div><b>Gentle start</b><div class="faint small">Starts soft, louder over a minute</div></div>${sw('ed-switch', 'gentle', d.gentle)}</div>
    <div class="between field"><div><b>Vibrate</b><div class="faint small">If you don’t respond</div></div>${sw('ed-switch', 'vibrate', d.vibrate)}</div>
    <div class="between field"><div><b>End with a Gita shlok</b><div class="faint small">Once you’re up, the next shlok from your Gita reading. Mark it read right there.</div></div>${sw('ed-switch', 'shlok', d.shlok)}</div>
    <div class="stack">
      <button class="btn block" data-act="ed-save">Save alarm</button>
      ${d.affirm ? `<button class="btn ghost block" data-act="ed-preview">${previewing ? `${I.stop} Stop` : `${I.play} Hear this alarm`}</button>` : ''}
      ${ed.orig ? `<button class="btn danger block" data-act="ed-delete">Delete alarm</button>` : ''}
    </div>`;
}

function edRecsHtml(d) {
  if (!S.recs.length) return '<div class="faint small" style="margin:0 4px">No recordings yet. Record one in Lines › My voice.</div>';
  const ids = d.recIds && d.recIds.length ? d.recIds : S.recs.map((r) => r.id);
  return `<label>Recordings it plays</label><div class="chips">${S.recs.map((r) => `<button class="chip ${ids.includes(r.id) ? 'on' : ''}" data-act="ed-rec" data-v="${r.id}">${esc(st.recName(r))} · ${mmss(r.ms)}</button>`).join('')}</div>`;
}

function openAlarm(id, preset = null) {
  const orig = S.alarms.find((a) => a.id === id) || null;
  const d = orig ? JSON.parse(JSON.stringify(orig)) : { ...st.newAlarm(), ...(preset || {}) };
  ed = { d, orig, s: sheet('', { onClose: () => { stopPreview(); ed = null; } }) };
  paintEd();
}

function paintEd() {
  if (!ed) return;
  const y = ed.s.el.scrollTop;
  ed.s.set(alarmEditorHtml());
  ed.s.el.scrollTop = y;
}

function saveAlarm() {
  const d = ed.d;
  const i = S.alarms.findIndex((a) => a.id === d.id);
  const first = S.alarms.length === 0;
  d.on = true;
  if (i >= 0) S.alarms[i] = d; else S.alarms.push(d);
  st.save();
  st.syncNow();
  st.ensureAudio();
  const s = status();
  if (first || s.notifications === false || s.exact === false) N.requestAlarmPermissions();
  else if (d.affirm && d.stop === 'speak' && s.mic === false) N.askMic();
  const at = st.nextAt(d);
  ed.s.close();
  render();
  toast(at ? `Alarm set · rings ${inWords(at - new Date())}` : 'Alarm saved');
}

// ---------------- Lines ----------------

function linesSeg() {
  return `<div class="seg lines-seg">${[['lines', 'Lines'], ['voice', 'My voice']].map(([k, l]) => `<button data-act="lines-view" data-v="${k}" class="${linesView === k ? 'on' : ''}">${l}</button>`).join('')}</div>`;
}

function linesHtml() {
  if (linesView === 'voice') return voiceHtml();
  const chosen = st.chosenLines().length;
  const filters = [['all', 'All'], ['on', 'Chosen'], ['mine', 'Mine'], ...C.categories.map((c) => [c.id, c.name])];
  const cat = CAT();
  const list = S.lines.filter((l) => linesFilter === 'all' || (linesFilter === 'on' ? l.on : l.cat === linesFilter));
  let h = `<div class="top"><div><h1>Your lines</h1><div class="muted small" style="margin-top:6px">${chosen} chosen · alarms read a few each morning, a new set every day</div></div>
    <button class="btn sm" data-act="line-add">${I.plus} Add</button></div>
    ${linesSeg()}
    <div class="scroll-chips">${filters.map(([k, n]) => `<button class="chip ${linesFilter === k ? 'on' : ''}" data-act="lines-filter" data-v="${k}">${n}</button>`).join('')}</div>`;
  if (!list.length) h += `<p class="muted center">Nothing here yet.</p>`;
  h += `<div class="list">${list.map((l) => `<div class="line-row ${l.on ? 'on' : ''}" data-act="line-toggle" data-id="${l.id}">
      <span class="tick">${I.check}</span>
      <div class="txt">${esc(l.text)}<div class="sub">${esc(cat[l.cat] || '')}${!l.builtin && !st.audioReady(l) ? ' · preparing voice…' : ''}</div></div>
      ${l.builtin ? `<button class="mini" data-act="sample-line" data-id="${l.id}" aria-label="Listen">${I.play}</button>`
        : `<button class="mini" data-act="line-edit" data-id="${l.id}" aria-label="Edit">${I.edit}</button>`}
    </div>`).join('')}</div>`;
  return h;
}

function addHtml() {
  const a = add;
  const tabs = seg('add-mode', 'mode', [['type', `${I.type} Type`], ['speak', `${I.mic} Speak`], ['photo', `${I.image} Photo`]], a.mode);
  let body = '';
  if (a.mode === 'type') {
    body = `<textarea class="input" data-add="text" placeholder="I am…">${esc(a.text)}</textarea>
      <div class="faint small" style="margin:8px 4px 16px">Tip: start with “I am”, “I can”, “I choose”…</div>
      <button class="btn block" data-act="add-save">Save line</button>`;
  } else if (a.mode === 'speak') {
    body = `<button class="orb-btn ${a.listening ? 'live' : ''}" data-act="add-mic"><span class="halo"></span>${a.listening ? I.stop : I.mic}</button>
      <div class="center muted" style="margin-bottom:12px">${a.listening ? 'Listening… say your line' : 'Tap and say your line'}</div>
      <textarea class="input" data-add="text" placeholder="Your words appear here">${esc(a.text)}</textarea>
      <button class="btn block" style="margin-top:14px" data-act="add-save">Save line</button>`;
  } else {
    body = `<div class="quick" style="margin-bottom:12px"><button class="glass" data-act="add-ocr" data-v="gallery">${I.image}<b>Choose a photo</b><span class="faint small">Screenshot or picture</span></button>
      <button class="glass" data-act="add-ocr" data-v="camera">${I.camera}<b>Take a photo</b><span class="faint small">A book, a note, a poster</span></button></div>`;
    if (a.reading) body += `<p class="center muted">Reading the words…</p>`;
    if (a.cands && a.cands.length) {
      const n = a.cands.filter((c) => c.on).length;
      body += `<div class="label">Found these — keep the ones you like</div>${a.cands.map((c, i) => `<div class="cand ${c.on ? 'on' : ''}" data-act="add-cand" data-v="${i}"><span class="tick" style="${c.on ? 'background:var(--grad);border-color:transparent' : ''}">${c.on ? I.check.replace('<svg', '<svg style="opacity:1;color:#1a1030"') : ''}</span><div class="grow">${esc(c.text)}</div></div>`).join('')}
        <button class="btn block" style="margin-top:8px" data-act="add-cands" ${n ? '' : 'disabled'}>Add ${n} line${n === 1 ? '' : 's'}</button>`;
    } else if (a.cands) {
      body += `<p class="center muted">No words found in that picture.</p>`;
    }
  }
  return `<h2>Add a line</h2><div class="field">${tabs}</div>${body}`;
}

function openAdd(mode = 'type') {
  add = { mode, text: '', listening: false, base: '', cands: null, reading: false };
  add.s = sheet('', { onClose: () => { if (add?.listening) N.stopListening(); add = null; } });
  paintAdd();
}

function paintAdd() {
  if (!add) return;
  add.s.set(addHtml());
}

function splitSentences(text) {
  const seen = new Set();
  return String(text || '')
    .split(/\n+|(?<=[.!?])\s+/)
    .map((s) => s.replace(/\s+/g, ' ').trim())
    .filter((s) => s.length >= 6 && s.length <= 160 && /[a-z]/i.test(s))
    .filter((s) => { const k = s.toLowerCase(); if (seen.has(k)) return false; seen.add(k); return true; })
    .slice(0, 12);
}

function saveNewLine(text) {
  const t = String(text || '').trim();
  if (t.length < 3) { toast('Write a line first'); return false; }
  st.addLine(t.charAt(0).toUpperCase() + t.slice(1));
  return true;
}

function lineEditHtml(l) {
  return `<h2>Your line</h2><textarea class="input" data-le="text">${esc(l.text)}</textarea>
    <div class="faint small" style="margin:8px 4px 14px">${st.audioReady(l) ? 'Voice ready.' : 'Preparing its voice on your phone…'}</div>
    <div class="stack"><button class="btn block" data-act="le-save" data-id="${l.id}">Save</button>
    <button class="btn ghost block" data-act="sample-line" data-id="${l.id}">${I.play} Listen</button>
    <button class="btn danger block" data-act="le-delete" data-id="${l.id}">Delete line</button></div>`;
}

// ---------------- My voice ----------------
// Record anything (up to 5 minutes), smooth it, put music under it, name it and use it in an alarm.

const REC_MAX = 300_000;
const mmss = (ms) => { const t = Math.max(0, Math.round((ms || 0) / 1000)); return `${Math.floor(t / 60)}:${String(t % 60).padStart(2, '0')}`; };
const recMusicOf = (r) => (r && r.music) || S.settings.recMusic || S.settings.music;

function alarmTag(a) {
  const t = fmt12(a.h, a.m);
  return `${t.t} ${t.ap}${a.label ? ` · ${a.label}` : ''}`;
}

function nextRecName() {
  const names = new Set(S.recs.map((r) => st.recName(r)));
  let n = S.recs.length + 1;
  while (names.has(`Recording ${n}`)) n += 1;
  return `Recording ${n}`;
}

function playRec(where, id, music) {
  startPreview(where, [id], { affirm: true, source: 'mine', music: music || 'none', noBell: true });
}

function voiceHtml() {
  let h = `<div class="top"><h1>My voice</h1><button class="btn sm" data-act="rec-new">${I.mic} Record</button></div>
    ${linesSeg()}
    <section class="card glass"><p class="muted" style="margin:0">Record anything in your own voice, up to 5 minutes. Aura smooths it and puts soft music under it, and you can use it as an alarm.</p></section>`;
  if (!S.recs.length) {
    h += `<section class="card glass center"><p class="muted">No recordings yet.</p><button class="btn" data-act="rec-new">${I.mic} Record</button></section>`;
    return h;
  }
  h += `<div class="list">${S.recs.map((r) => {
    const used = st.alarmsWith(r.id);
    const playing = previewing && previewing.where === `rec:${r.id}`;
    const where = used.length ? ` · ${used.length === 1 ? esc(alarmTag(used[0])) : `${used.length} alarms`}` : '';
    return `<div class="line-row rec-row" data-act="rec-open" data-id="${r.id}">
      <div class="txt">${esc(st.recName(r))}<div class="sub">${mmss(r.ms)} · ${esc(musicName(recMusicOf(r)))}${where}</div></div>
      <button class="mini" data-act="rec-play" data-id="${r.id}" aria-label="${playing ? 'Stop' : 'Play'}">${playing ? I.stop : I.play}</button></div>`;
  }).join('')}</div>`;
  return h;
}

function musicChips(act, val) {
  return `<div class="chips">${C.music.map((m) => `<button class="chip ${m.key === val ? 'on' : ''}" data-act="${act}" data-v="${m.key}">${esc(m.name)}</button>`).join('')}</div>`;
}

function recUseHtml(r) {
  const using = st.alarmsWith(r.id);
  const rows = [...S.alarms].sort((x, y) => x.h * 60 + x.m - (y.h * 60 + y.m)).map((a) => {
    const on = using.includes(a);
    const note = on ? 'Plays this recording'
      : a.source === 'mine' && a.affirm ? 'Plays your voice'
        : a.affirm ? 'Uses the AI voice now' : 'Uses the normal alarm sound now';
    return `<div class="between field"><div><b>${esc(alarmTag(a))}</b><div class="faint small">${note}</div></div>${sw('rec-use', a.id, on)}</div>`;
  }).join('');
  const music = r.music === 'none' ? 'with no music' : `with ${esc(musicName(r.music))} under it`;
  return `<div class="label" style="margin-top:8px">Use it in an alarm</div>
    ${rows || '<p class="faint small" style="margin:0 4px 12px">No alarms yet.</p>'}
    <button class="btn block" data-act="rec-newalarm">${I.plus} New alarm with it</button>
    <p class="faint small" style="margin:10px 4px 0">Alarms that play it use your voice, ${music}.</p>`;
}

function recHtml() {
  const r = rec;
  if (r.step === 'smoothing') {
    return `<h2>${r.smooth ? 'Smoothing your voice…' : 'Getting it ready…'}</h2>
      <div class="busy" aria-label="Working"><span></span><span></span><span></span></div>
      <p class="faint small center">${r.smooth ? 'Evening out the volume and softening background noise.' : 'Putting back the recording as you made it.'}</p>`;
  }
  if (r.step === 'review') {
    const playing = previewing && previewing.where === 'rec-sheet';
    return `<h2>${r.saved ? 'Your recording' : 'Sounds good?'}</h2>
      <div class="field"><label>Name</label><input class="input" type="text" maxlength="40" data-vrec="name" value="${esc(r.name)}" placeholder="Name it"></div>
      <button class="btn block ${playing ? 'ghost' : ''}" data-act="rec-hear">${playing ? `${I.stop} Stop` : `${I.play} Hear it`}</button>
      <div class="faint small center" style="margin:8px 0 2px">${mmss(r.ms)}${r.music !== 'none' ? ` · with ${esc(musicName(r.music))}` : ''}</div>
      <div class="between field" style="margin-top:14px"><div><b>Smooth my voice</b><div class="faint small">Even volume, softer background noise, a little warmth</div></div>${sw('rec-smooth', 'smooth', r.smooth)}</div>
      <div class="field"><label>Music under it</label>${musicChips('rec-pickmusic', r.music)}</div>
      ${r.music !== 'none' ? `<div class="field"><label>Music level</label><input type="range" min="10" max="100" step="5" value="${Math.round(S.settings.musicVol * 100)}" data-set="musicVol">
        <div class="faint small" style="margin:6px 4px 0">One level for all alarms (also in Settings).</div></div>` : ''}
      ${r.saved ? `${recUseHtml(r)}<button class="btn danger block" style="margin-top:18px" data-act="rec-del" data-id="${r.id}">Delete recording</button>`
    : `<div class="stack" style="margin-top:6px"><button class="btn block" data-act="rec-save">Save</button>
        <button class="btn ghost block" data-act="rec-redo">Record again</button></div>`}`;
  }
  if (r.step === 'use') {
    return `<h2>Saved ✓</h2><p class="muted" style="margin:-4px 4px 12px">“${esc(r.name)}” is in My voice.</p>
      ${recUseHtml(st.recById(r.id) || r)}
      <button class="btn ghost block" style="margin-top:12px" data-act="rec-finish">Done</button>`;
  }
  const live = r.step === 'recording';
  return `<h2>${live ? 'Recording…' : 'Record'}</h2>
    <p class="faint center" style="margin:-4px 0 26px">${live ? 'Tap to stop when you’re done' : 'Tap and say anything · up to 5 minutes'}</p>
    <button class="orb-btn ${live ? 'rec live' : ''}" data-act="rec-toggle" id="recorb" aria-label="${live ? 'Stop' : 'Start recording'}"><span class="halo"></span>${live ? I.stop : I.mic}</button>
    <div class="timer" id="rectime">${mmss(r.liveMs || 0)} / 5:00</div>`;
}

function openRec() {
  rec = { step: 'ready', id: '', ms: 0, liveMs: 0, name: '', music: S.settings.recMusic || S.settings.music, smooth: true, saved: false };
  rec.s = sheet('', { onClose: closeRec });
  paintRec();
}

function openRecFor(id) {
  const r = st.recById(id);
  if (!r) return;
  rec = { step: 'review', id: r.id, ms: r.ms, name: st.recName(r), music: recMusicOf(r), smooth: !!r.smooth, saved: true };
  rec.s = sheet('', { onClose: closeRec });
  paintRec();
}

function closeRec() {
  if (!rec) return;
  if (rec.step === 'recording') N.recCancel();
  if (rec.id && !rec.saved) N.recDelete(rec.id);
  if (rec.saved) st.save(); // a new name reaches the alarm screen
  stopPreview();
  rec = null;
  render();
}

function paintRec() {
  if (!rec) return;
  const y = rec.s.el.scrollTop;
  rec.s.set(recHtml());
  rec.s.el.scrollTop = y;
}

// ---------------- Settings ----------------

function settingsHtml() {
  const hasPin = !!N.hasPin();
  let engine = {};
  try { engine = JSON.parse(N.engine() || '{}'); } catch (e) { engine = {}; }
  const engNote = engine.status === 'failed'
    ? 'The AI voice couldn’t start on this phone, so your own lines use the phone’s voice instead.'
    : engine.pending ? `Preparing ${engine.pending} line${engine.pending === 1 ? '' : 's'} in the AI voice…` : 'Made on your phone. No internet needed.';
  return `<div class="top"><h1>Settings</h1></div>
    <section class="card glass"><h2>AI voice</h2><p class="faint small" style="margin:-4px 0 12px">For new alarms. ${engNote}</p>${voicesPicker('set-voice', S.settings.voice)}</section>
    <section class="card glass"><h2>Music</h2>${musicPicker('set-music', S.settings.music)}
      <div class="field" style="margin:16px 0 0"><label>Music volume under the voice</label><input type="range" min="10" max="100" step="5" value="${Math.round(S.settings.musicVol * 100)}" data-set="musicVol"></div></section>
    <section class="card glass"><h2>If you can’t speak or type</h2>
      <div class="between field"><div><b>Hold to stop</b><div class="faint small">Hold a button for 5 seconds on the alarm screen</div></div>${sw('set-switch', 'holdStop', S.settings.holdStop)}</div>
      <div class="between field"><div><b>Master PIN</b><div class="faint small">${hasPin ? 'Set. It stops any alarm.' : 'A code that stops any alarm'}</div></div><button class="btn ghost sm" data-act="pin-open">${I.lock} ${hasPin ? 'Change' : 'Set PIN'}</button></div>
      <div class="field"><label>Stops by itself after</label>${seg('set-seg', 'autoStopMin', [[5, '5 min'], [10, '10 min'], [15, '15 min'], [30, '30 min']], S.settings.autoStopMin)}</div>
      <p class="faint small" style="margin:0">Restarting or switching off the phone also stops a ringing alarm.</p></section>
    <section class="card glass"><h2>Make sure alarms ring</h2>${reliabilityRows(true)}</section>
    <section class="card glass"><div class="between"><div><b>Lighter glass</b><div class="faint small">Less blur, smoother on older phones</div></div>${sw('set-switch', 'lite', S.settings.lite)}</div></section>
    <p class="faint small center" style="margin:0 10px 10px">Dhyan: the Gita’s Sanskrit text is public domain and its meanings are written for Aura. The paintings are 19th-century prints from the Wellcome Collection, in the public domain.</p>
    <p class="faint small center" style="margin:0 10px 10px">Sounds: recordings by the Netherlands Institute for Sound and Vision (CC BY-SA 3.0) and valvalion (CC BY 3.0), and a public-domain thunderstorm, via Wikimedia Commons; adapted into loops.</p>
    <div class="center faint small">Aura ${esc(boot.version || '')}</div>
    <div class="credit">made by Shreyas</div>`;
}

function pinHtml() {
  const p = pin;
  const title = p.step === 1 ? 'Choose a PIN (4–6 digits)' : 'Enter it again';
  const typed = p.step === 1 ? p.a : p.b;
  return `<h2>Master PIN</h2><div class="center muted">${title}</div>
    <div class="pindots">${[0, 1, 2, 3, 4, 5].map((i) => `<i class="${i < typed.length ? 'f' : ''}"></i>`).join('')}</div>
    <div class="pinpad">${[1, 2, 3, 4, 5, 6, 7, 8, 9].map((n) => `<button data-act="pin-key" data-v="${n}">${n}</button>`).join('')}
      <button data-act="pin-key" data-v="del">⌫</button><button data-act="pin-key" data-v="0">0</button><button data-act="pin-key" data-v="ok">✓</button></div>
    ${N.hasPin() ? `<button class="btn danger block" style="margin-top:18px" data-act="pin-clear">Remove PIN</button>` : ''}
    <p class="faint small center" style="margin-top:14px">Keep it somewhere safe. It stops any ringing alarm.</p>`;
}

function openPin() {
  pin = { step: 1, a: '', b: '' };
  pin.s = sheet('', { onClose: () => { pin = null; } });
  pin.s.set(pinHtml());
}

// ---------------- previews ----------------

function startPreview(where, ids, alarm) {
  stopPreview();
  if (!ids.length) { toast('Nothing to play yet'); return; }
  previewing = { where };
  N.preview(JSON.stringify({ lines: ids.map((id) => [id, st.textOf(id)]), alarm, musicVol: S.settings.musicVol }));
}

function stopPreview() {
  if (!previewing) return;
  previewing = null;
  N.stopPreview();
  $('#pv')?.classList.remove('playing');
}

on('preview', (d) => {
  if (!previewing) return;
  if (d.type === 'phase' && d.phase === 'reading') {
    const pv = $('#pv');
    if (pv) {
      pv.classList.add('playing');
      $$('li', pv).forEach((li) => li.classList.toggle('now', Number(li.dataset.i) === d.line));
    }
  }
  if ((d.type === 'phase' && d.phase === 'end') || d.type === 'stopped') {
    previewing = null;
    if (ed) paintEd(); else if (rec) paintRec(); else render();
  }
});

// ---------------- actions ----------------

function act(name, el, e) {
  const v = el.dataset.v;
  const id = el.dataset.id;
  switch (name) {
    case 'tab': go(v); break;
    case 'welcome-ok': S.welcomed = true; st.save(); render(); break;
    case 'alarm-new': openAlarm(null); break;
    case 'alarm-edit': openAlarm(id); break;
    case 'alarm-toggle': {
      const a = S.alarms.find((x) => x.id === el.dataset.k);
      if (a) { a.on = el.checked; st.save(); render(); if (a.on) { const at = st.nextAt(a); if (at) toast(`Rings ${inWords(at - new Date())}`); } }
      break;
    }
    case 'preview-next': {
      if (previewing) { stopPreview(); render(); break; }
      const n = st.nextAlarm();
      if (n) { startPreview('today', st.setFor(n.a, n.at), { ...n.a }); render(); }
      break;
    }
    // ----- alarm editor -----
    case 'ed-day': {
      const x = Number(v);
      ed.d.days = ed.d.days.includes(x) ? ed.d.days.filter((y) => y !== x) : [...ed.d.days, x];
      paintEd();
      break;
    }
    case 'ed-switch':
      ed.d[el.dataset.k] = el.checked;
      if (el.dataset.k === 'affirm') paintEd();
      if (el.dataset.k === 'shlok' && el.checked && !S.dhyan.gita.started) toast('It starts from Chapter 1. Choose where to begin in Dhyan › Gita.');
      break;
    case 'ed-seg': {
      const k = el.dataset.k;
      ed.d[k] = k === 'snooze' ? Number(v) : v;
      if (k === 'source' && v === 'mine' && !S.recs.length) toast('Record something in Lines › My voice first');
      if (k === 'source' && v === 'mine' && !(ed.d.recIds && ed.d.recIds.length)) ed.d.recIds = S.recs.map((r) => r.id);
      if (k === 'stop' && v === 'speak' && status().mic === false) N.askMic();
      paintEd();
      break;
    }
    case 'ed-voice': ed.d.voice = v; N.sample('voice', v); paintEd(); break;
    case 'ed-music': ed.d.music = v; paintEd(); break;
    case 'ed-count': ed.d.count = Math.min(10, Math.max(1, ed.d.count + Number(v))); paintEd(); break;
    case 'ed-save': saveAlarm(); break;
    case 'ed-rec': {
      const d = ed.d;
      let ids = d.recIds && d.recIds.length ? [...d.recIds] : S.recs.map((r) => r.id);
      ids = ids.includes(v) ? ids.filter((x) => x !== v) : [...ids, v];
      if (!ids.length) { toast('Keep at least one recording'); break; }
      d.recIds = ids;
      paintEd();
      break;
    }
    case 'ed-preview': {
      if (previewing) { stopPreview(); paintEd(); break; }
      const at = st.nextAt(ed.d) || new Date();
      startPreview('editor', st.setFor(ed.d, at), { ...ed.d });
      paintEd();
      break;
    }
    case 'ed-delete':
      S.alarms = S.alarms.filter((a) => a.id !== ed.d.id);
      st.save();
      st.syncNow();
      ed.s.close();
      render();
      toast('Alarm deleted');
      break;
    // ----- samples -----
    case 'sample-voice': N.sample('voice', v); break;
    case 'sample-music': N.sample('music', v); break;
    case 'sample-line': {
      const l = st.lineById(id);
      if (l && st.audioReady(l)) N.sample('line', `${S.settings.voice}|${id}`); else toast('Its voice is still being prepared');
      break;
    }
    // ----- lines -----
    case 'lines-filter': linesFilter = v; render(false); break;
    case 'lines-view': linesView = v; stopPreview(); render(false); break;
    case 'line-toggle': {
      const l = st.lineById(id);
      if (l) { l.on = !l.on; st.save(); render(); N.haptic('tick'); }
      break;
    }
    case 'line-add': openAdd('type'); break;
    case 'line-edit': {
      const l = st.lineById(id);
      if (l) sheet(lineEditHtml(l));
      break;
    }
    case 'le-save': {
      const l = st.lineById(id);
      const t = $('[data-le="text"]')?.value || '';
      if (l && t.trim().length >= 3) { if (t.trim() !== l.text) st.editLine(l, t); currentSheet()?.close(); render(); toast('Saved'); }
      break;
    }
    case 'le-delete': {
      const l = st.lineById(id);
      if (l) { st.removeLine(l); currentSheet()?.close(); render(); toast('Line deleted'); }
      break;
    }
    case 'add-mode':
      if (add.listening) { N.stopListening(); add.listening = false; }
      add.mode = v;
      paintAdd();
      break;
    case 'add-save':
      if (add.listening) N.stopListening();
      if (saveNewLine(add.text)) { add.s.close(); render(); toast('Added · preparing its voice'); }
      break;
    case 'add-mic':
      if (add.listening) { N.stopListening(); add.listening = false; } else { add.base = add.text ? `${add.text.trim()} ` : ''; add.listening = true; N.startListening('en-IN'); }
      paintAdd();
      break;
    case 'add-ocr': add.reading = true; add.cands = null; paintAdd(); N.ocr(v); break;
    case 'add-cand': add.cands[Number(v)].on = !add.cands[Number(v)].on; paintAdd(); break;
    case 'add-cands': {
      const keep = add.cands.filter((c) => c.on);
      keep.reverse().forEach((c) => saveNewLine(c.text));
      add.s.close();
      render();
      toast(`Added ${keep.length} line${keep.length === 1 ? '' : 's'}`);
      break;
    }
    // ----- my voice -----
    case 'rec-new': openRec(); break;
    case 'rec-open': openRecFor(id); break;
    case 'rec-toggle':
      if (rec.step === 'recording') { N.recStop(); break; }
      if (rec.id && !rec.saved) N.recDelete(rec.id);
      rec.id = 'r' + Date.now().toString(36);
      rec.liveMs = 0;
      N.recStart(rec.id);
      break;
    case 'rec-hear':
      if (previewing && previewing.where === 'rec-sheet') { stopPreview(); paintRec(); break; }
      playRec('rec-sheet', rec.id, rec.music);
      paintRec();
      break;
    case 'rec-smooth':
      stopPreview();
      rec.smooth = el.checked;
      rec.step = 'smoothing';
      paintRec();
      N.recPolish(rec.id, rec.smooth);
      break;
    case 'rec-pickmusic': {
      rec.music = v;
      S.settings.recMusic = v; // the next recording starts with it
      const r = rec.saved && st.recById(rec.id);
      if (r) { r.music = v; for (const a of st.alarmsWith(r.id)) a.music = v; st.save(); } else st.persist();
      if (previewing && previewing.where === 'rec-sheet') playRec('rec-sheet', rec.id, rec.music);
      paintRec();
      break;
    }
    case 'rec-redo': stopPreview(); N.recDelete(rec.id); rec.id = ''; rec.ms = 0; rec.liveMs = 0; rec.step = 'ready'; paintRec(); break;
    case 'rec-save':
      stopPreview();
      rec.name = (rec.name || '').trim() || nextRecName();
      S.recs.unshift({ id: rec.id, name: rec.name, ms: rec.ms, created: Date.now(), free: true, smooth: rec.smooth, music: rec.music });
      rec.saved = true;
      st.save();
      rec.step = 'use';
      paintRec();
      break;
    case 'rec-use': {
      const a = S.alarms.find((x) => x.id === el.dataset.k);
      const r = st.recById(rec.id);
      if (!a || !r) break;
      st.setRecInAlarm(a, r.id, el.checked);
      if (el.checked) a.music = r.music || rec.music;
      st.save();
      st.syncNow();
      st.ensureAudio();
      toast(el.checked ? `Added to ${alarmTag(a)}` : a.source === 'mine' ? `Taken out of ${alarmTag(a)}` : `${alarmTag(a)} now uses the AI voice`);
      paintRec();
      break;
    }
    case 'rec-newalarm': {
      const r = st.recById(rec.id);
      if (!r) break;
      rec.s.close();
      openAlarm(null, { source: 'mine', recIds: [r.id], music: recMusicOf(r), affirm: true, label: st.recName(r).slice(0, 40) });
      break;
    }
    case 'rec-finish': rec.s.close(); break;
    case 'rec-play': {
      const r = st.recById(id);
      if (!r) break;
      if (previewing && previewing.where === `rec:${id}`) { stopPreview(); render(); break; }
      playRec(`rec:${id}`, id, recMusicOf(r));
      render();
      break;
    }
    case 'rec-del': {
      const r = st.recById(id);
      if (!r) break;
      if (el.dataset.sure !== '1') { el.dataset.sure = '1'; el.style.background = 'rgba(255,90,120,.35)'; toast('Tap again to delete'); setTimeout(() => { delete el.dataset.sure; el.style.background = ''; }, 3000); break; }
      const flipped = [];
      for (const a of st.alarmsWith(id)) { st.setRecInAlarm(a, id, false); if (a.source !== 'mine') flipped.push(a); }
      S.recs = S.recs.filter((x) => x.id !== id);
      for (const a of S.alarms) if (a.recIds) a.recIds = a.recIds.filter((x) => x !== id);
      N.recDelete(id);
      st.save();
      if (rec && rec.id === id) rec.s.close();
      render();
      toast(flipped.length ? `Deleted · ${flipped.map(alarmTag).join(', ')} now ${flipped.length === 1 ? 'uses' : 'use'} the AI voice` : 'Recording deleted');
      break;
    }
    // ----- settings -----
    case 'set-voice': S.settings.voice = v; st.save(); st.ensureAudio(); N.sample('voice', v); render(); break;
    case 'set-music': S.settings.music = v; st.save(); render(); break;
    case 'set-switch':
      S.settings[el.dataset.k] = el.checked;
      if (el.dataset.k === 'lite') document.body.classList.toggle('lite', el.checked);
      st.save();
      break;
    case 'set-seg': S.settings[el.dataset.k] = Number(v); st.save(); render(); break;
    case 'fix':
      if (v === 'mic') N.askMic();
      else if (v === 'notif') N.requestAlarmPermissions();
      else N.openSettings(v);
      break;
    case 'pin-open': openPin(); break;
    case 'pin-clear': N.clearPin(); pin.s.close(); render(); toast('PIN removed'); break;
    case 'pin-key': {
      const key = v;
      const cur = pin.step === 1 ? 'a' : 'b';
      if (key === 'del') pin[cur] = pin[cur].slice(0, -1);
      else if (key === 'ok') {
        if (pin[cur].length < 4) { toast('Use 4 to 6 digits'); break; }
        if (pin.step === 1) { pin.step = 2; } else if (pin.a === pin.b) {
          N.setPin(pin.a);
          pin.s.close();
          render();
          toast('Master PIN saved');
          break;
        } else { pin.step = 1; pin.a = ''; pin.b = ''; toast('They didn’t match. Try again.'); }
      } else if (pin[cur].length < 6) pin[cur] += key;
      pin.s.set(pinHtml());
      break;
    }
    default:
      dh.act(name, el, e);
      break;
  }
}

document.addEventListener('click', (e) => {
  const el = e.target.closest('[data-act]');
  if (!el) return;
  if (el.tagName === 'INPUT') return; // switches are handled on "change"
  act(el.dataset.act, el, e);
});

document.addEventListener('change', (e) => {
  const el = e.target;
  if (el.matches('input[type="checkbox"][data-act]')) act(el.dataset.act, el, e);
  if (el.matches('[data-ed="time"]') && ed) {
    const [h, m] = el.value.split(':').map(Number);
    if (!Number.isNaN(h)) { ed.d.h = h; ed.d.m = m || 0; }
  }
  if (el.matches('[data-set="musicVol"]')) { S.settings.musicVol = Number(el.value) / 100; st.save(); }
});

document.addEventListener('input', (e) => {
  const el = e.target;
  if (el.matches('[data-ed="label"]') && ed) ed.d.label = el.value;
  if (el.matches('[data-ed="time"]') && ed) {
    const [h, m] = el.value.split(':').map(Number);
    if (!Number.isNaN(h)) { ed.d.h = h; ed.d.m = m || 0; }
  }
  if (el.matches('[data-add="text"]') && add) add.text = el.value;
  if (el.matches('[data-vrec="name"]') && rec) {
    rec.name = el.value;
    const r = rec.saved && st.recById(rec.id);
    if (r) { r.name = el.value.trim() || r.name; st.persist(); }
  }
});

// ---------------- events from Android ----------------

on('speech', (d) => {
  if (!add || add.mode !== 'speak') return;
  if (d.kind === 'partial') { add.text = add.base + d.text; const t = $('[data-add="text"]'); if (t) t.value = add.text; }
  if (d.kind === 'piece') { add.base = `${add.base}${d.text} `; add.text = add.base.trim(); const t = $('[data-add="text"]'); if (t) t.value = add.text; }
  if (d.kind === 'error') toast(d.message || 'The mic stopped');
  if (d.kind === 'state' && d.state === 'stopped' && add.listening) { add.listening = false; paintAdd(); }
});

on('ocr', (d) => {
  if (!add) return;
  add.reading = false;
  if (d.cancelled) { paintAdd(); return; }
  if (!d.ok) { toast(d.text || 'Couldn’t read that picture'); add.cands = []; paintAdd(); return; }
  add.cands = splitSentences(d.text).map((text) => ({ text, on: true }));
  paintAdd();
});

on('rec', (d) => {
  if (d.state === 'polished') {
    // A saved recording keeps its result even if its sheet was closed meanwhile.
    const r = st.recById(d.id);
    if (r) { r.smooth = !!d.smooth; if (d.ms) r.ms = d.ms; st.persist(); }
    if (rec && rec.id === d.id) {
      if (d.ms) rec.ms = d.ms;
      rec.smooth = !!d.smooth;
      if (d.message) toast(d.message);
      if (rec.step === 'smoothing') { rec.step = 'review'; paintRec(); }
    } else if (!rec && tab === 'lines' && !currentSheet()) render();
    return;
  }
  if (!rec || (d.id && rec.id && d.id !== rec.id)) return;
  if (d.state === 'recording') { rec.step = 'recording'; paintRec(); }
  if (d.state === 'level' && rec.step === 'recording') {
    rec.liveMs = d.ms;
    const orb = $('#recorb');
    if (orb) orb.style.setProperty('--lvl', String(1 + Math.min(1, d.level * 2.2) * 0.35));
    const t = $('#rectime');
    if (t) { t.textContent = `${mmss(d.ms)} / 5:00`; t.classList.toggle('soon', d.ms > REC_MAX - 30_000); }
  }
  if (d.state === 'saved') {
    rec.ms = d.ms;
    if (d.limit) toast('That’s the 5-minute limit, so it stopped there');
    rec.step = 'smoothing';
    paintRec();
    N.recPolish(rec.id, rec.smooth);
  }
  if (d.state === 'failed') { toast(d.message || 'Recording failed'); rec.step = 'ready'; rec.id = ''; paintRec(); }
});

let renderSoon = null;
on('rendered', (d) => {
  st.onRendered(d);
  if (!d.ok) console.warn('voice not made', d);
  if (tab === 'lines' || tab === 'settings') { clearTimeout(renderSoon); renderSoon = setTimeout(() => { if (!currentSheet()) render(); }, 400); }
});

on('permissions', () => { if (!currentSheet() && (tab === 'alarms' || tab === 'settings')) render(); });

on('resume', () => {
  const r = st.takeActions();
  if (r.count) st.syncNow();
  if (!quiet) st.ensureAudio();
  dh.onResume();
  if (!currentSheet()) render();
});

on('pause', () => dh.onPause());

on('open', (o) => {
  if (o.screen) go(o.screen);
  if (o.sheet) openNamed(o.sheet);
});

window.Aura.back = () => {
  const s = currentSheet();
  if (s) { s.close(); return true; }
  if (dh.back(tab === 'dhyan')) return true;
  if (tab === 'lines' && linesView === 'voice') { linesView = 'lines'; render(false); return true; }
  if (tab !== 'today') { go('today'); return true; }
  return false;
};

setInterval(() => { if (tab === 'today' && !currentSheet() && !previewing && !dh.isOpen()) render(); }, 60_000);

start();
