// Dhyan: a thought for today, the Gita chapter by chapter with a streak, jaap on a ring of 108,
// "how I feel" notes, and guided breathing. Nothing here records the user's voice.
import { N, on } from './native.js';
import * as st from './store.js';
import { $, esc, I, toast, sheet, currentSheet, dayKey, face } from './ui.js';
import * as snd from './sound.js';
import * as sounds from './sounds.js';

const S = st.S;
let D = null; // data/dhyan.json: chants, Hanuman Chalisa, moods, breathing patterns
let app = { render() {} };
let view = 'home'; // home | gita | mann
const chStart = []; // index of the first verse of each chapter
let jp = null; // open jaap or paath
let br = null; // open breathing
let mann = null; // the note being written
let saveTimer = null;

const SPK = { k: ['श्री भगवानुवाच', 'Krishna'], a: ['अर्जुन उवाच', 'Arjuna'], s: ['सञ्जय उवाच', 'Sanjaya'], d: ['धृतराष्ट्र उवाच', 'Dhritarashtra'] };
const MOOD_COL = { 1: '#8ea6ff', 2: '#b49cff', 3: '#ffd27a', 4: '#ffae66', 5: '#86e3c3' };
const PHASE = { in: 'Breathe in', hold: 'Hold', out: 'Breathe out' };

export async function init(ctx) {
  app = ctx;
  sounds.init(ctx);
  try {
    D = await (await fetch('data/dhyan.json')).json();
  } catch (e) {
    D = { chants: [], chalisa: [], moods: [], words: [], breaths: [], countChoices: [108], paathChoices: [1] };
  }
  if (st.G) {
    let i = 0;
    for (const c of st.G.chapters) {
      chStart[c.n] = i;
      i += c.count;
    }
  }
  snd.setVolume(S.dhyan.jaap.vol);
  setTimeout(syncChant, 0); // a recording may still be playing from before
}

const G = () => st.G;
const total = () => (G() ? G().verses.length : 0);
const lines = (t) => esc(t).replace(/\n/g, '<br>');
const moodName = (v) => D.moods.find((m) => m.v === v)?.en || '';
const persistSoon = () => { clearTimeout(saveTimer); saveTimer = setTimeout(() => st.persist(), 700); };

function seg(act, opts, val) {
  return `<div class="seg">${opts.map(([v, l]) => `<button data-act="${act}" data-v="${v}" class="${String(v) === String(val) ? 'on' : ''}">${l}</button>`).join('')}</div>`;
}

function sw(act, on) {
  return `<label class="switch"><input type="checkbox" data-act="${act}" ${on ? 'checked' : ''}><span class="track"></span><span class="knob"></span></label>`;
}

function shortDate(d) {
  return d.toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });
}

// ======================= home =======================

export function html() {
  if (view === 'gita') return gitaHtml();
  if (view === 'mann') return mannHtml();
  if (view === 'sounds') return sounds.html();
  return homeHtml();
}

export function home() {
  view = 'home';
}

function homeHtml() {
  const now = new Date();
  const streak = gitaStreak();
  let h = `<div class="top"><div><div class="eyebrow">${now.toLocaleDateString('en-IN', { weekday: 'long', day: 'numeric', month: 'short' })}</div>
    <h1>Dhyan <span class="deva soft">ध्यान</span></h1></div>${streak ? streakChip(streak) : ''}</div>`;
  h += thoughtHtml();
  h += nudgeHtml();
  h += `<div class="tiles">${gitaTile()}${jaapTile()}${mannTile()}${breatheTile()}${sounds.tile()}</div>`;
  h += weekHtml();
  return h;
}

function streakChip(n = gitaStreak()) {
  return `<div class="streak glass" title="Days in a row with the Gita">✦ <b>${n}</b> day${n === 1 ? '' : 's'}</div>`;
}

function thoughtIndex() {
  if (!G()) return -1;
  const list = G().daily;
  const k = st.epochDay(new Date());
  return st.verseIndex(list[((k % list.length) + list.length) % list.length]);
}

function thoughtHtml() {
  const i = thoughtIndex();
  if (i < 0) return '';
  const x = G().verses[i];
  const ref = st.verseRef(x);
  const fav = S.dhyan.gita.fav.includes(ref);
  return `<section class="card glass thought">
    <div class="between"><div class="eyebrow">Thought for today</div><div class="faint small">Gita ${ref}</div></div>
    <div class="sa">${lines(x[3])}</div>
    <div class="en">${esc(x[5])}</div>
    <div class="row" style="margin-top:14px;gap:8px">
      <button class="mini ${fav ? 'on' : ''}" data-act="gita-fav" data-v="${ref}" aria-label="Keep">${fav ? I.heartFill : I.heart}</button>
      <button class="mini" data-act="gita-share" data-v="${ref}" aria-label="Share">${I.share}</button>
      <span class="grow"></span>
      <button class="btn ghost sm" data-act="dh-view" data-v="gita">${I.book} Read the Gita</button>
    </div></section>`;
}

function gitaTile() {
  const g = S.dhyan.gita;
  const today = g.log[dayKey()] || 0;
  let sub = 'Chapter by chapter, a few shlokas a day';
  if (g.started && G()) {
    if (g.pos >= total()) sub = 'Completed ✦ start again any time';
    else {
      const x = G().verses[g.pos];
      sub = `Chapter ${x[0]} · next is shlok ${x[1]}`;
    }
  }
  const p = g.started ? Math.min(1, today / g.goal) : 0;
  return `<button class="tile glass wide gita-tile" data-act="dh-view" data-v="gita">
    <span class="tile-img" style="background-image:url(img/dhyan/gita.jpg)"></span>
    <span class="tile-body"><span class="eyebrow">Bhagavad Gita</span><b class="deva">श्रीमद्भगवद्गीता</b>
      <span class="faint small">${esc(sub)}</span>
      ${g.started ? `<span class="bar"><i style="width:${Math.round(p * 100)}%"></i></span><span class="faint xs">Today ${today} of ${g.goal}${today >= g.goal ? ' ✦' : ''}</span>` : '<span class="pill-cta">Begin</span>'}
    </span></button>`;
}

function chantPic(c, cls = '') {
  return c && c.img ? `<img class="${cls}" src="img/dhyan/${c.img}.jpg" alt="">` : `<span class="om-mini ${cls}">ॐ</span>`;
}

function jaapTile() {
  const J = S.dhyan.jaap;
  const c = J.last && chantById(J.last);
  const todayAll = Object.values(J.log?.[dayKey()] || {}).reduce((a, b) => a + b, 0);
  let sub = 'Sita Ram, Radha Krishna, Hanuman Chalisa…';
  if (c) {
    const p = J.prog[c.id] || 0;
    const t = J.counts[c.id] || c.count;
    sub = c.kind === 'paath' ? `${c.name}` : `${c.name}${p ? ` · ${p} of ${t}` : ''}`;
  }
  return `<button class="tile glass" data-act="jp-pick"><span class="tile-pic">${chantPic(c)}</span>
    <b>Jaap</b><span class="faint small">${esc(sub)}</span>${todayAll ? `<span class="faint xs">Today ${todayAll}</span>` : ''}</button>`;
}

function mannTile() {
  const last = S.dhyan.mann[0];
  const sub = last ? `${moodName(last.mood)} · ${ago(last.t)}` : 'How do you feel?';
  return `<button class="tile glass" data-act="dh-view" data-v="mann"><span class="tile-pic face-pic" style="color:${last ? MOOD_COL[last.mood] : 'var(--gold)'}">${last ? face(last.mood, 34) : I.smile}</span>
    <b>Mann</b><span class="faint small">${esc(sub)}</span></button>`;
}

function breatheTile() {
  const B = S.dhyan.breathe;
  const p = D.breaths.find((b) => b.id === B.pattern) || D.breaths[0];
  return `<button class="tile glass wide row-tile" data-act="br-open"><span class="tile-pic">${I.breathe}</span>
    <span class="grow"><b>Breathe</b><span class="faint small">${esc(p ? p.name : '')} · ${B.min} min · ${esc(p ? p.note : '')}</span></span><span class="go">${I.play}</span></button>`;
}

function weekHtml() {
  const J = S.dhyan.jaap;
  const today = new Date();
  const cells = [];
  for (let i = 6; i >= 0; i--) {
    const d = new Date(today);
    d.setDate(d.getDate() - i);
    const k = dayKey(d);
    const done = (S.dhyan.gita.log[k] || 0) > 0 || Object.keys(J.log?.[k] || {}).length > 0 || S.dhyan.mann.some((e) => dayKey(new Date(e.t)) === k);
    cells.push(`<div class="d ${done ? 'done' : ''} ${i === 0 ? 'today' : ''}"><i></i>${'SMTWTFS'[d.getDay()]}</div>`);
  }
  return `<section class="glass week">${cells.join('')}</section>`;
}

function ago(t) {
  const m = Math.round((Date.now() - t) / 60000);
  if (m < 1) return 'just now';
  if (m < 60) return `${m} min ago`;
  const h = Math.round(m / 60);
  if (h < 24) return `${h} h ago`;
  const d = Math.round(h / 24);
  return d === 1 ? 'yesterday' : `${d} days ago`;
}

// ---- a gentle word after several low days ----
function lowDays() {
  const byDay = {};
  for (const e of S.dhyan.mann) (byDay[dayKey(new Date(e.t))] = byDay[dayKey(new Date(e.t))] || []).push(e.mood);
  const days = Object.keys(byDay).sort().reverse().slice(0, 3);
  if (days.length < 3) return false;
  const newest = new Date(`${days[0]}T12:00:00`);
  if (Date.now() - newest.getTime() > 3 * 864e5) return false;
  return days.every((k) => byDay[k].reduce((a, b) => a + b, 0) / byDay[k].length <= 2);
}

function nudgeHtml() {
  if (!lowDays()) return '';
  return `<section class="card glass nudge"><b>It’s been a heavy few days.</b>
    <p class="muted small" style="margin:6px 0 12px">You don’t have to carry it alone. A call or a walk with someone you trust often helps, and so can a few slow breaths.</p>
    <button class="btn ghost sm" data-act="br-open">${I.breathe} Take a few slow breaths</button>
    <p class="faint xs" style="margin:12px 0 0">If it ever feels like too much, Tele-MANAS is free and open 24×7: call 14416.</p></section>`;
}

// ======================= Gita =======================

function gitaStreak() {
  const log = S.dhyan.gita.log;
  const d = new Date();
  if (!log[dayKey(d)]) d.setDate(d.getDate() - 1);
  let n = 0;
  while (log[dayKey(d)]) {
    n += 1;
    d.setDate(d.getDate() - 1);
  }
  return n;
}

function bestStreak() {
  const days = Object.keys(S.dhyan.gita.log).filter((k) => S.dhyan.gita.log[k] > 0).sort();
  let best = 0;
  let run = 0;
  let prev = null;
  for (const k of days) {
    const t = new Date(`${k}T12:00:00`).getTime();
    run = prev && Math.round((t - prev) / 864e5) === 1 ? run + 1 : 1;
    best = Math.max(best, run);
    prev = t;
  }
  return best;
}

function finishText(pos, goal) {
  const left = total() - pos;
  if (left <= 0) return 'All 701 shlokas read.';
  const days = Math.ceil(left / goal);
  const d = new Date();
  d.setDate(d.getDate() + days - 1);
  return `At ${goal} a day you’ll finish around ${shortDate(d)} (${days} day${days === 1 ? '' : 's'}).`;
}

function gitaHtml() {
  const g = S.dhyan.gita;
  let h = `<div class="top"><button class="icon-btn" data-act="dh-home" aria-label="Back">${I.back}</button>
    <div class="grow"><div class="eyebrow deva-eyebrow">श्रीमद्भगवद्गीता</div><h1>Bhagavad Gita</h1></div>${g.started ? streakChip() : ''}</div>`;
  if (!G()) return `${h}<p class="muted">The Gita couldn’t be loaded.</p>`;
  if (!g.started) return h + gitaStartHtml();
  const today = g.log[dayKey()] || 0;
  if (g.pos >= total()) {
    h += `<section class="card glass center"><div class="done-mark gold">✦</div><h2>You have read the whole Gita</h2>
      <p class="muted">All 18 chapters${g.rounds > 1 ? `, ${g.rounds} times` : ''}. Read it again from the start, or open any chapter below.</p>
      <button class="btn" data-act="gita-again">Start again</button></section>`;
  } else {
    const x = G().verses[g.pos];
    const ch = G().chapters[x[0] - 1];
    h += `<div class="chap-head"><div class="between"><div class="eyebrow">Chapter ${x[0]} · <span class="deva">${esc(ch.sa)}</span></div><span class="faint xs">${x[1]} / ${ch.count}</span></div>
      <div class="muted small">${esc(ch.en)}</div><span class="bar"><i style="width:${Math.round(((x[1] - 1) / ch.count) * 100)}%"></i></span></div>`;
    if (g.from === 2 && g.pos === chStart[2]) {
      h += `<section class="card glass intro"><div class="eyebrow">Chapter 1 in brief</div><p class="muted small" style="margin:8px 0 0">${esc(G().ch1brief)}</p></section>`;
    }
    if (x[1] === 1) h += `<section class="card glass intro"><div class="eyebrow">Chapter ${x[0]} begins</div><p class="muted small" style="margin:8px 0 0">${esc(ch.sum)}</p></section>`;
    h += verseCard(g.pos, true, today);
  }
  h += goalCard(today);
  h += chapterGrid();
  h += favsHtml();
  h += gitaSettings();
  return h;
}

function gitaStartHtml() {
  const g = S.dhyan.gita;
  return `<section class="card glass hero"><span class="hero-img" style="background-image:url(img/dhyan/gita.jpg)"></span>
    <div class="hero-body"><h2>One shlok at a time</h2>
    <p class="muted small" style="margin:0">In order, chapter by chapter, with the Sanskrit and a simple meaning. Read a few each day to keep your streak, and more whenever you like.</p></div></section>
    <section class="card glass">
      <div class="field"><label>Where to begin</label>${seg('gita-from', [[1, 'Chapter 1'], [2, 'Chapter 2']], g.from)}
        <div class="faint small" style="margin:8px 4px 0">${g.from === 2 ? 'Chapter 1 sets the scene on the battlefield. You get it in brief, and Krishna’s teaching begins in Chapter 2.' : 'From the very first verse, as the story begins on the battlefield.'}</div></div>
      <div class="field"><label>Shlokas a day</label>${seg('gita-goal', [[1, '1'], [3, '3'], [5, '5'], [10, '10']], g.goal)}
        <div class="faint small" style="margin:8px 4px 0">${finishText(g.from === 2 ? chStart[2] : 0, g.goal)}</div></div>
      <button class="btn block" data-act="gita-begin">Begin</button></section>`;
}

function verseCard(i, current, today = 0) {
  const g = S.dhyan.gita;
  const x = G().verses[i];
  const ref = st.verseRef(x);
  const fav = g.fav.includes(ref);
  const spk = SPK[x[2]] || SPK.k;
  return `<section class="card glass verse">
    <div class="between"><div class="eyebrow">${x[0]}.${x[1]}</div><div class="faint small"><span class="deva">${spk[0]}</span> · ${spk[1]}</div></div>
    <div class="sa">${lines(x[3])}</div>
    ${g.roman ? `<div class="tr">${lines(x[4])}</div>` : ''}
    <div class="en">${esc(x[5])}</div>
    <div class="verse-actions">
      <button class="mini ${fav ? 'on' : ''}" data-act="gita-fav" data-v="${ref}" aria-label="Keep">${fav ? I.heartFill : I.heart}</button>
      <button class="mini" data-act="gita-share" data-v="${ref}" aria-label="Share">${I.share}</button>
      ${current ? `<button class="btn grow" data-act="gita-next">${today >= g.goal ? 'Read one more' : 'Done · next shlok'} ${I.arrow}</button>` : ''}
    </div>
    ${current && i > 0 ? `<button class="link-btn" data-act="gita-open" data-v="${i - 1}">Read the previous shlok again</button>` : ''}
  </section>`;
}

function goalCard(today) {
  const g = S.dhyan.gita;
  const p = Math.min(1, today / g.goal);
  const left = g.goal - today;
  return `<section class="card glass goal">
    <div class="ring-prog" style="--p:${p}"><span><b>${today}</b><small>of ${g.goal}</small></span></div>
    <div class="grow"><b>${left <= 0 ? 'Today’s shlokas done ✦' : `${left} more today`}</b>
      <div class="faint small">${gitaStreak()} day streak · best ${bestStreak()}</div>
      <div class="faint small">${finishText(g.pos, g.goal)}</div></div></section>`;
}

function chapterGrid() {
  const g = S.dhyan.gita;
  const read = Math.min(total(), g.pos);
  return `<section class="card glass"><div class="between" style="margin-bottom:12px"><h2 style="margin:0">Chapters</h2><span class="faint small">${Math.floor((read * 100) / total())}% read</span></div>
    <div class="chap-grid">${G().chapters.map((c) => {
      const s = chStart[c.n];
      const done = Math.max(0, Math.min(c.count, g.pos - s));
      const brief = g.from === 2 && c.n === 1 && g.rounds === 0;
      return `<button class="chap ${done >= c.count ? 'full' : ''} ${g.pos >= s && g.pos < s + c.count ? 'now' : ''} ${brief ? 'brief' : ''}" data-act="gita-ch" data-v="${c.n}" style="--p:${done / c.count}"><i></i><b>${c.n}</b></button>`;
    }).join('')}</div>
    <div class="faint xs" style="margin-top:10px">Tap a chapter to see what it’s about and to open any shlok.</div></section>`;
}

function favsHtml() {
  const f = S.dhyan.gita.fav;
  if (!f.length) return '';
  return `<section class="card glass"><h2>Kept close ${I.heartFill.replace('<svg', '<svg style="width:16px;height:16px;display:inline;vertical-align:-2px;color:#ff9f8a"')}</h2>
    <div class="list">${f.map((ref) => {
      const i = st.verseIndex(ref);
      if (i < 0) return '';
      const x = G().verses[i];
      return `<button class="vrow" data-act="gita-open" data-v="${i}"><b>${ref}</b><span>${esc(x[5])}</span></button>`;
    }).join('')}</div></section>`;
}

function gitaSettings() {
  const g = S.dhyan.gita;
  return `<section class="card glass">
    <div class="field"><label>Shlokas a day</label>${seg('gita-goal', [[1, '1'], [3, '3'], [5, '5'], [10, '10']], g.goal)}</div>
    <div class="between field"><div><b>Roman letters</b><div class="faint small">Show how to pronounce each shlok</div></div>${sw('gita-roman', g.roman)}</div>
    <div class="faint xs" style="margin:-6px 4px 14px">Meanings are short and simple, written for Aura. Hindi meanings are coming later.</div>
    <button class="btn danger block" data-act="gita-reset">Start over from the beginning</button></section>`;
}

function openChapter(n) {
  const g = S.dhyan.gita;
  const c = G().chapters[n - 1];
  const s = chStart[n];
  let rows = '';
  for (let k = 0; k < c.count; k++) {
    const i = s + k;
    const x = G().verses[i];
    rows += `<button class="vrow ${i < g.pos ? 'read' : ''} ${i === g.pos ? 'now' : ''}" data-act="gita-open" data-v="${i}"><b>${x[0]}.${x[1]}</b><span>${esc(x[5])}</span></button>`;
  }
  sheet(`<div class="eyebrow">Chapter ${n} · <span class="deva">${esc(c.sa)}</span></div><h2 style="margin-top:6px">${esc(c.en)}</h2>
    <p class="muted small">${esc(c.sum)}</p>
    ${n === 1 ? `<p class="faint small">${esc(G().ch1brief)}</p>` : ''}
    <div class="list">${rows}</div>`);
}

function openVerse(i) {
  const g = S.dhyan.gita;
  const x = G().verses[i];
  const s = sheet(`${verseCard(i, false)}
    ${g.started && i !== g.pos ? `<button class="btn ghost block" data-act="gita-jump" data-v="${i}">Continue reading from ${x[0]}.${x[1]}</button>` : ''}`);
  s.el.classList.add('verse-sheet');
}

function readNext() {
  const g = S.dhyan.gita;
  if (g.pos >= total()) return;
  const before = g.log[dayKey()] || 0;
  st.markVerseRead(st.verseRef(G().verses[g.pos]));
  st.save(); // the alarm's "today's shlok" moves on too
  const now = g.log[dayKey()] || 0;
  N.haptic('confirm');
  if (g.pos >= total()) toast('You have read the whole Gita ✦');
  else if (before < g.goal && now >= g.goal) toast(`Today’s ${g.goal} done ✦ ${gitaStreak()} day streak`);
  app.render(false);
}

// ---- share a shlok as a picture ----

function wrap(c, text, width) {
  const out = [];
  for (const para of String(text).split('\n')) {
    let line = '';
    for (const w of para.split(' ')) {
      const t = line ? `${line} ${w}` : w;
      if (c.measureText(t).width > width && line) {
        out.push(line);
        line = w;
      } else line = t;
    }
    if (line) out.push(line);
  }
  return out;
}

async function shareVerse(ref) {
  const i = st.verseIndex(ref);
  if (i < 0) return;
  const x = G().verses[i];
  try {
    await Promise.all([document.fonts.load('600 48px Deva'), document.fonts.load('400 36px Outfit'), document.fonts.load('500 26px Outfit')]);
  } catch (e) { /* draw with what we have */ }
  const W = 1080;
  const H = 1350;
  const cv = document.createElement('canvas');
  cv.width = W;
  cv.height = H;
  const c = cv.getContext('2d');
  const bg = c.createLinearGradient(0, 0, 0, H);
  bg.addColorStop(0, '#2a1a0b');
  bg.addColorStop(1, '#0b0704');
  c.fillStyle = bg;
  c.fillRect(0, 0, W, H);
  const glow = c.createRadialGradient(W / 2, H * 0.38, 20, W / 2, H * 0.38, W * 0.72);
  glow.addColorStop(0, 'rgba(255,180,80,0.2)');
  glow.addColorStop(1, 'rgba(255,180,80,0)');
  c.fillStyle = glow;
  c.fillRect(0, 0, W, H);
  c.strokeStyle = 'rgba(255,215,150,0.28)';
  c.lineWidth = 2;
  c.beginPath();
  if (c.roundRect) c.roundRect(46, 46, W - 92, H - 92, 34); else c.rect(46, 46, W - 92, H - 92);
  c.stroke();
  c.textAlign = 'center';
  c.textBaseline = 'alphabetic';

  // Fit the text: try smaller sizes until it all fits between the header and the footer.
  let plan = null;
  for (const [sa, en] of [[52, 38], [46, 35], [42, 32], [38, 30], [34, 27]]) {
    c.font = `600 ${sa}px Deva`;
    const saLines = x[3].split('\n').flatMap((l) => wrap(c, l, W - 210));
    c.font = `400 ${en}px Outfit`;
    const enLines = wrap(c, x[5], W - 230);
    const h = saLines.length * sa * 1.55 + 90 + enLines.length * en * 1.45;
    plan = { sa, en, saLines, enLines, h };
    if (h < H - 420) break;
  }
  c.fillStyle = 'rgba(255,225,170,0.78)';
  c.font = '600 32px Deva';
  c.fillText('॥ श्रीमद्भगवद्गीता ॥', W / 2, 150);
  c.fillStyle = 'rgba(255,225,170,0.5)';
  c.font = '500 26px Outfit';
  c.fillText(`Chapter ${x[0]} · Verse ${x[1]}`, W / 2, 196);
  let y = Math.max(300, (H - plan.h) / 2 + plan.sa * 0.4);
  const gold = c.createLinearGradient(0, y - plan.sa, 0, y + plan.saLines.length * plan.sa * 1.55);
  gold.addColorStop(0, '#fff1c9');
  gold.addColorStop(1, '#e8ad4c');
  c.fillStyle = gold;
  c.font = `600 ${plan.sa}px Deva`;
  for (const l of plan.saLines) {
    c.fillText(l, W / 2, y);
    y += plan.sa * 1.55;
  }
  y += 10;
  c.fillStyle = 'rgba(255,215,150,0.55)';
  c.font = '500 30px Deva';
  c.fillText('—  ॐ  —', W / 2, y);
  y += 80;
  c.fillStyle = 'rgba(255,246,232,0.93)';
  c.font = `400 ${plan.en}px Outfit`;
  for (const l of plan.enLines) {
    c.fillText(l, W / 2, y);
    y += plan.en * 1.45;
  }
  c.fillStyle = 'rgba(255,225,170,0.38)';
  c.font = '400 24px Outfit';
  c.fillText('Bhagavad Gita ' + st.verseRef(x) + '  ·  shared from Aura', W / 2, H - 92);
  const b64 = cv.toDataURL('image/jpeg', 0.92).split(',')[1];
  const ok = N.shareImage(b64, `${x[5]}\n— Bhagavad Gita ${st.verseRef(x)}`);
  if (ok === false) toast('Couldn’t open sharing');
}

// ======================= Jaap =======================

const allChants = () => [...D.chants, ...(S.dhyan.jaap.custom || [])];
const chantById = (id) => allChants().find((c) => c.id === id);

// ---- a singer's recording (the user's own file): the phone plays it and counts by itself ----
let cs = { state: 'idle' }; // the chant player, as it last reported
const recOf = (id) => (S.dhyan.jaap.audio || {})[id];
const mmss = (sec) => {
  const t = Math.max(0, Math.round(sec || 0));
  return `${Math.floor(t / 60)}:${String(t % 60).padStart(2, '0')}`;
};
const csHere = () => !!(jp && cs.id === jp.c.id && (cs.state === 'playing' || cs.state === 'paused'));

function guessPer(d) {
  const c = chantById(d.id);
  if (c && c.kind === 'paath') return 1;
  const m = String(d.name || '').match(/\b(108|1008|54|27|21|11)\b/);
  if (m) return Number(m[1]);
  return d.dur >= 240 ? 108 : 1;
}

function playLabel() {
  if (csHere() && cs.state === 'playing') return `${I.pause}<span>Pause</span>`;
  if (csHere() && cs.state === 'paused') return `${I.play}<span>Resume</span>`;
  return `${I.play}<span>${jp && jp.n > 0 && !jp.finished ? 'Play from ' + jp.n : 'Play'}</span>`;
}

function recPills() {
  const rec = jp.rec;
  return `${csHere() ? `<button class="pill" data-act="jp-stop">${I.stop} Stop</button>` : `<button class="pill" data-act="jp-reset">${I.reset} ${jp.paath ? 'Restart' : 'Reset'}</button>`}
    <button class="pill" data-act="jp-count">${jp.target}${jp.paath ? ' paath' : ''} ▾</button>
    <button class="pill ${rec ? 'on' : ''}" data-act="jp-rec">${I.music} ${rec ? 'Recording' : 'Add recording'}</button>`;
}

function startPlayer() {
  const r = jp.rec;
  if (!r) return;
  if (jp.finished) {
    jp.n = 0;
    jp.i = 0;
    jp.finished = false;
    paintJaap();
  }
  N.chantPlay(JSON.stringify({ id: jp.c.id, file: r.file, per: r.per || 1, start: r.start || 0, end: r.end || 0, dur: r.dur,
    target: jp.target, startCount: jp.n, title: jp.c.name }));
}

function openRecSheet(id) {
  const c = chantById(id);
  const r = recOf(id);
  if (!c || !r) return;
  const paath = c.kind === 'paath';
  const max = Math.max(1, Math.floor(r.dur));
  sheet(`<h2>${paath ? 'Your Chalisa recording' : 'Your recording'}</h2>
    <div class="rec-file glass">${I.music}<div class="grow"><b>${esc(r.name)}</b><div class="faint small">${mmss(r.dur)} · stays on this phone</div></div></div>
    <div class="field"><label>${paath ? 'How many full paath are in it?' : 'How many chants are in it?'}</label>
      <div class="chips">${(paath ? [1, 2, 3, 7, 11] : [1, 11, 21, 27, 54, 108]).map((n) => `<button class="chip ${r.per === n ? 'on' : ''}" data-act="rec-per" data-v="${n}">${n}</button>`).join('')}</div>
      <input class="input" style="margin-top:10px" type="number" min="1" max="100000" value="${r.per}" data-rec="per">
      <div class="faint small" style="margin:8px 4px 0">${paath ? 'Usually 1: the singer sings it once and Aura repeats it for more paath.' : 'Pick 1 if the singer chants it once: Aura repeats it. Pick 108 for a “108 times” track.'}</div></div>
    <div class="field"><label>Chanting starts at <b data-rec-label="start">${mmss(r.start)}</b></label>
      <input type="range" min="0" max="${max}" step="0.5" value="${r.start || 0}" data-rec="start">
      <button class="btn ghost sm" data-act="rec-listen" data-v="start">${I.play} Listen from here</button></div>
    <div class="field"><label>Chanting ends at <b data-rec-label="end">${mmss(r.end || r.dur)}</b></label>
      <input type="range" min="0" max="${max}" step="0.5" value="${r.end || max}" data-rec="end">
      <button class="btn ghost sm" data-act="rec-listen" data-v="end">${I.play} Listen to the end</button></div>
    <div class="faint small" style="margin:-4px 4px 14px">Move these if the track has music before or after the chanting, so the count stays right.</div>
    <button class="btn block" data-act="rec-done">Done</button>
    <div class="row" style="gap:10px;margin-top:10px"><button class="btn ghost grow" data-act="rec-change">Change file</button><button class="btn danger grow" data-act="rec-remove">Remove</button></div>`, { onClose: stopListen });
  const sh = currentSheet();
  if (sh) sh.el.dataset.rec = id;
}

let listenEl = null;
let listenTimer = null;
function stopListen() {
  clearTimeout(listenTimer);
  if (listenEl) { try { listenEl.pause(); } catch (e) { /* ignore */ } }
  listenEl = null;
}

function listen(id, which) {
  const r = recOf(id);
  if (!r) return;
  stopListen();
  const a = new Audio(`/chants/${encodeURIComponent(r.file)}`);
  listenEl = a;
  const from = which === 'end' ? Math.max(0, (r.end || r.dur) - 6) : r.start || 0;
  const go = () => { try { a.currentTime = from; } catch (e) { /* ignore */ } a.play().catch(() => toast('Couldn’t play the recording')); };
  if (a.readyState >= 1) go(); else a.addEventListener('loadedmetadata', go, { once: true });
  a.addEventListener('error', () => toast('Couldn’t play the recording'), { once: true });
  listenTimer = setTimeout(stopListen, which === 'end' ? 6500 : 8000);
}

/** Catches up with the chant player, e.g. after the app was closed while it played. */
function syncChant() {
  let d = {};
  try { d = JSON.parse(N.chantState() || '{}'); } catch (e) { d = {}; }
  cs = d && d.state ? d : { state: 'idle' };
  const active = cs.state === 'playing' || cs.state === 'paused';
  if (active && (!jp || jp.c.id !== cs.id) && recOf(cs.id) && chantById(cs.id)) openJaap(cs.id);
  else if (jp && jp.rec) applyChant(cs);
}

function applyChant(d) {
  if (!jp || !jp.rec || d.id !== jp.c.id) return;
  if (d.state === 'playing' || d.state === 'paused' || d.state === 'done' || d.state === 'stopped') {
    const n = typeof d.count === 'number' ? d.count : jp.n;
    const changed = n !== jp.n;
    jp.n = n;
    if (jp.paath) {
      const P = D.chalisa;
      const i = d.state === 'done' ? P.length - 1 : Math.min(P.length - 1, Math.floor((d.frac || 0) * P.length));
      if (changed || i !== jp.i) {
        jp.i = i;
        updatePaath();
      }
    } else if (changed) {
      S.dhyan.jaap.prog[jp.c.id] = d.state === 'done' ? 0 : jp.n;
      persistSoon();
      updateRing();
    }
  }
  // The buttons change only when playing/paused/stopped changes (re-drawing them on every tick would eat taps).
  const ui = csHere() ? cs.state : 'idle';
  if (jp.ui !== ui) {
    jp.ui = ui;
    const btn = $('#jpplay');
    if (btn) btn.innerHTML = playLabel();
    const pills = $('#jppills');
    if (pills) pills.innerHTML = `${jp.paath ? '' : `<span class="pill" id="jptoday"></span>`}${recPills()}`;
  }
  const today = $('#jptoday');
  if (today) today.textContent = `Today ${(S.dhyan.jaap.log?.[dayKey()]?.[jp.c.id] || 0) + (csHere() ? Math.max(0, (d.count || 0) - (d.saved || 0)) : 0)}`;
  if (d.state === 'done' && !jp.finished) finishJaap(true);
}

function logCount(id, n = 1) {
  const J = S.dhyan.jaap;
  const k = dayKey();
  J.log = J.log || {};
  J.log[k] = J.log[k] || {};
  J.log[k][id] = (J.log[k][id] || 0) + n;
  J.totals[id] = (J.totals[id] || 0) + n;
}

function openPicker() {
  const J = S.dhyan.jaap;
  const list = allChants();
  const last = J.last && list.find((c) => c.id === J.last);
  const ordered = last ? [last, ...list.filter((c) => c !== last)] : list;
  sheet(`<h2>Choose a chant</h2>
    <div class="list">${ordered.map((c) => {
      const n = J.counts[c.id] || c.count;
      const p = J.prog[c.id] || 0;
      const what = c.kind === 'paath' ? `${n} paath` : `${n} times`;
      const hasRec = !!recOf(c.id);
      return `<button class="chant-row" data-act="jp-open" data-v="${esc(c.id)}"><span class="chant-pic">${chantPic(c)}</span>
        <span class="grow"><b class="deva">${esc(c.title)}</b><span class="faint small">${esc(c.name)} · ${what}${p && c.kind !== 'paath' ? ` · at ${p}` : ''}${hasRec ? ' · ♪ recording' : ''}</span></span>
        ${c === last ? '<span class="badge">Last</span>' : ''}</button>`;
    }).join('')}</div>
    <button class="btn ghost block" style="margin-top:14px" data-act="jp-custom">${I.plus} Add your own chant</button>`);
}

function openCustom() {
  sheet(`<h2>Your own chant</h2>
    <div class="field"><label>Name (any language)</label><input class="input" type="text" maxlength="40" data-jp="cname" placeholder="जय श्री राम"></div>
    <div class="field"><label>How many times</label><input class="input" type="number" min="1" max="100000" value="108" data-jp="ccount"></div>
    <button class="btn block" data-act="jp-custom-save">Save and start</button>`);
}

function openFocus(cls) {
  closeFocus();
  const el = document.createElement('div');
  el.className = `focus ${cls}`;
  el.innerHTML = '<div class="focus-in"></div>';
  document.body.appendChild(el);
  document.body.classList.add('focus-open');
  el.addEventListener('click', onFocusTap);
  return el;
}

export function closeFocus() {
  if (csHere()) N.chantStop(); // leaving the jaap screen ends the session (locking the phone does not)
  stopListen();
  const el = $('.focus');
  if (el) el.remove();
  document.body.classList.remove('focus-open');
  if (br) stopBreath(true);
  if (jp || br) N.jaapMode(false, false);
  snd.drone(false);
  jp = null;
  br = null;
}

function openJaap(id) {
  const c = chantById(id);
  if (!c) return;
  currentSheet()?.close(true);
  openFocus('jaap'); // closes anything open first, so set up the new session after it
  const J = S.dhyan.jaap;
  const target = J.counts[id] || c.count;
  const paath = c.kind === 'paath';
  jp = { c, target, paath, n: paath ? 0 : J.prog[id] || 0, i: 0, before: 0, finished: false, rec: recOf(id) };
  if (!paath && jp.n >= target) jp.n = 0;
  J.last = id;
  st.persist();
  if (jp.rec) {
    // The singer chants; the screen may lock (the phone keeps playing and counting).
    N.jaapMode(false, false);
    if (cs.id === id && (cs.state === 'playing' || cs.state === 'paused')) jp.n = cs.count;
  } else {
    N.jaapMode(true, !!J.volKeys);
    if (J.drone) snd.drone(true);
  }
  paintJaap();
  if (jp.rec) applyChant(cs);
}

function topBar(label) {
  return `<div class="f-top"><button class="f-ib" data-act="f-close" aria-label="Back">${I.back}</button><div class="eyebrow">${label}</div>
    <button class="f-ib" data-act="jp-menu" aria-label="Options">${I.more}</button></div>`;
}

function moodRow(act, label, picked) {
  return `<div class="f-mood"><div class="faint small">${label}</div><div class="faces sm">${[1, 2, 3, 4, 5].map((v) => `<button class="face-btn ${picked === v ? 'on' : ''}" data-act="${act}" data-v="${v}" style="--c:${MOOD_COL[v]}" aria-label="${moodName(v)}">${face(v, 28)}</button>`).join('')}</div></div>`;
}

function paintJaap() {
  const box = $('.focus .focus-in');
  if (!box || !jp) return;
  box.innerHTML = jp.paath ? paathHtml() : jaapHtml();
  if (jp.paath) updatePaath(false);
  else buildRing();
}

function jaapHtml() {
  const c = jp.c;
  const todayN = S.dhyan.jaap.log?.[dayKey()]?.[c.id] || 0;
  const long = (c.text || '').includes('\n');
  return `${topBar('JAAP')}
    <div class="jp-head"><h1 class="jp-title deva ${c.title.length > 14 ? 'long' : ''}">${esc(c.title)}</h1>
      ${long ? `<div class="jp-mantra deva">${lines(c.text)}</div>` : `<div class="jp-sub" id="jpsub">${jaapSub()}</div>`}</div>
    <div class="ringbox"><svg id="ring" viewBox="0 0 352 352" aria-hidden="true"></svg><div class="disc">${c.img ? `<img src="img/dhyan/${c.img}.jpg" alt="">` : '<div class="om">ॐ</div>'}</div></div>
    <div class="jp-count glass"><b id="jpn">${jp.n}</b><span>/ ${jp.target}</span></div>
    ${long ? `<div class="jp-sub" id="jpsub">${jaapSub()}</div>` : ''}
    ${jp.rec ? `<div class="play-row"><button class="play-big" id="jpplay" data-act="jp-play">${playLabel()}</button></div>` : ''}
    <div class="pills" id="jppills"><span class="pill" id="jptoday">Today ${todayN}</span>${recPills()}</div>
    <div class="jp-hint">${jp.rec ? 'Plays your recording and counts by itself, even with the screen locked' : 'Tap anywhere to count · volume buttons too'}</div>
    <div id="jpmood">${jp.n === 0 ? moodRow('jp-before', 'How do you feel before you begin? (optional)', jp.before) : ''}</div>`;
}

function beads() {
  return Math.min(jp.target, 108);
}

function jaapSub() {
  const b = beads();
  const malas = Math.ceil(jp.target / b);
  if (malas <= 1) return `${jp.target} naam jaap`;
  const m = Math.min(malas, Math.floor(Math.max(0, jp.n - 1) / b) + 1);
  return `Mala ${m} of ${malas} · ${b} beads each`;
}

function buildRing() {
  const svg = $('#ring');
  if (!svg) return;
  const NS = 'http://www.w3.org/2000/svg';
  const n = beads();
  let word = (jp.c.word || jp.c.name || 'OM').toUpperCase();
  if (word.length <= 4) word = [word, word, word].join(' · '); // short names fill the band better repeated
  const cx = 176;
  const r0 = 99;
  const band = 72;
  const ls = word.length > 12 ? 0.5 : 1.1;
  const maxFs = n >= 60 ? 8.6 : n >= 27 ? 11 : 14;
  const fs = Math.max(5.6, Math.min(maxFs, (band / word.length - ls) / 0.64));
  const lite = document.body.classList.contains('lite');
  svg.innerHTML = `<defs><filter id="glow" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="2.1" result="b"/><feMerge><feMergeNode in="b"/><feMergeNode in="SourceGraphic"/></feMerge></filter></defs>
    <circle cx="${cx}" cy="${cx}" r="173" fill="none" stroke="rgba(255,210,140,.16)" stroke-width="1"/>
    <circle cx="${cx}" cy="${cx}" r="94" fill="none" stroke="rgba(255,210,140,.13)" stroke-width="1"/>`;
  const dim = document.createElementNS(NS, 'g');
  const lit = document.createElementNS(NS, 'g');
  if (!lite) lit.setAttribute('filter', 'url(#glow)');
  const nodes = [];
  for (let i = 0; i < n; i++) {
    const a = -90 + (i * 360) / n;
    const t = document.createElementNS(NS, 'text');
    t.setAttribute('transform', `translate(${cx} ${cx}) rotate(${a.toFixed(3)}) translate(${r0} ${(fs * 0.36).toFixed(2)})`);
    t.setAttribute('font-size', fs.toFixed(2));
    t.setAttribute('letter-spacing', String(ls));
    t.setAttribute('class', 'b');
    t.textContent = word;
    t._on = false;
    dim.appendChild(t);
    nodes.push(t);
  }
  svg.append(dim, lit);
  jp.nodes = nodes;
  jp.dimG = dim;
  jp.litG = lit;
  updateRing();
}

function litCount() {
  if (jp.n <= 0) return 0;
  const r = jp.n % beads();
  return r === 0 ? beads() : r;
}

function updateRing() {
  if (!jp.nodes) return;
  const lit = litCount();
  jp.nodes.forEach((t, i) => {
    const on = i < lit;
    if (on !== t._on) {
      t._on = on;
      (on ? jp.litG : jp.dimG).appendChild(t);
    }
    t.setAttribute('class', on ? (i === lit - 1 ? 'b on cur' : 'b on') : 'b');
  });
  const n = $('#jpn');
  if (n) n.textContent = String(jp.n);
  const sub = $('#jpsub');
  if (sub) sub.textContent = jaapSub();
  const today = $('#jptoday');
  if (today) today.textContent = `Today ${S.dhyan.jaap.log?.[dayKey()]?.[jp.c.id] || 0}`;
  const mood = $('#jpmood');
  if (mood && jp.n > 0 && mood.innerHTML) mood.innerHTML = '';
}

function countOne() {
  if (!jp || jp.finished || jp.rec) return; // with a recording, the phone counts
  if (jp.paath) {
    nextStanza();
    return;
  }
  const J = S.dhyan.jaap;
  jp.n += 1;
  logCount(jp.c.id);
  J.prog[jp.c.id] = jp.n;
  persistSoon();
  if (jp.n >= jp.target) {
    finishJaap();
  } else if (jp.n % beads() === 0) {
    snd.bell(true);
    N.buzz(70);
  } else {
    snd.bead(J.bead, jp.n - 1);
    N.buzz(14);
  }
  updateRing();
  const n = $('#jpn');
  if (n) {
    n.classList.remove('pop');
    void n.offsetWidth; // restart the little pop
    n.classList.add('pop');
  }
}

function finishJaap(fromPlayer = false) {
  jp.finished = true;
  S.dhyan.jaap.prog[jp.c.id] = 0;
  st.persist();
  if (!fromPlayer) { // the chant player rings its own bell
    snd.bell(true);
    N.buzz(160);
  }
  const box = $('.focus .focus-in');
  if (!box) return;
  const done = document.createElement('div');
  done.className = 'f-done glass';
  const what = jp.paath ? `${jp.target} paath complete` : `${jp.target} complete`;
  done.innerHTML = `<div class="done-mark gold">✦</div><h2>${what}</h2><div class="muted deva">${esc(jp.c.title)}</div>
    <div style="margin-top:16px">${moodRow('jp-after', 'How do you feel now?', 0)}</div>
    <div class="row" style="gap:10px;margin-top:18px"><button class="btn ghost grow" data-act="jp-again">${I.reset} Again</button><button class="btn grow" data-act="f-close">Done</button></div>`;
  box.appendChild(done);
}

// ---- Hanuman Chalisa: one line at a time ----

function paathHtml() {
  const c = jp.c;
  const P = D.chalisa;
  return `${topBar('PAATH')}
    <div class="pp-head"><span class="pp-pic">${chantPic(c)}</span><div><h1 class="jp-title deva sm">${esc(c.title)}</h1><div class="jp-sub" id="ppsub"></div></div></div>
    <div class="paath" id="paath">${P.map((p, k) => `<div class="st ${p.k}" data-k="${k}"><span class="num">${p.k === 'doha' ? 'दोहा' : k - 1}</span><div class="deva">${lines(p.t)}</div></div>`).join('')}</div>
    <div class="pp-foot"><span class="bar"><i id="ppbar"></i></span>
      ${jp.rec ? `<div class="play-row"><button class="play-big" id="jpplay" data-act="jp-play">${playLabel()}</button></div>
      <div class="pills" id="jppills">${recPills()}</div>
      <div class="jp-hint">Your recording plays and the lines follow the singer</div>`
    : `<div class="pills"><button class="pill" data-act="jp-prev">${I.back} Back</button><button class="pill" data-act="jp-reset">${I.reset} Restart</button><button class="pill" data-act="jp-count">${jp.target} paath ▾</button><button class="pill" data-act="jp-rec">${I.music} Add recording</button></div>
      <div class="jp-hint">Tap anywhere for the next line · volume buttons too</div>`}</div>`;
}

function updatePaath(scroll = true) {
  const P = D.chalisa;
  const box = $('#paath');
  if (!box) return;
  box.querySelectorAll('.st').forEach((el) => {
    const k = Number(el.dataset.k);
    el.classList.toggle('now', k === jp.i);
    el.classList.toggle('past', k < jp.i);
  });
  const sub = $('#ppsub');
  if (sub) sub.textContent = `Paath ${Math.min(jp.target, jp.n + 1)} of ${jp.target} · line ${jp.i + 1} of ${P.length}`;
  const bar = $('#ppbar');
  if (bar) bar.style.width = `${Math.round((jp.i / P.length) * 100)}%`;
  const cur = box.querySelector('.st.now');
  if (cur) {
    const top = cur.offsetTop - box.clientHeight / 2 + cur.clientHeight / 2;
    box.scrollTo({ top: Math.max(0, top), behavior: scroll ? 'smooth' : 'auto' });
  }
}

function nextStanza() {
  const P = D.chalisa;
  jp.i += 1;
  if (jp.i >= P.length) {
    jp.n += 1;
    logCount(jp.c.id);
    persistSoon();
    if (jp.n >= jp.target) {
      jp.i = P.length - 1;
      updatePaath();
      finishJaap();
      return;
    }
    jp.i = 0;
    snd.bell(true);
    N.buzz(80);
    toast(`Paath ${jp.n} done · ${jp.target - jp.n} to go`);
  } else {
    snd.bead(S.dhyan.jaap.bead === 'off' ? 'off' : 'tick', jp.i);
    N.buzz(10);
  }
  updatePaath();
}

function openCountPicker() {
  const c = jp.c;
  const choices = jp.paath ? D.paathChoices : D.countChoices;
  const unit = jp.paath ? ' paath' : '';
  sheet(`<h2>How many${jp.paath ? ' paath' : ''}?</h2>
    <div class="chips">${choices.map((n) => `<button class="chip ${n === jp.target ? 'on' : ''}" data-act="jp-setcount" data-v="${n}">${n}${unit}</button>`).join('')}</div>
    <div class="field" style="margin-top:16px"><label>Or your own number</label><div class="row"><input class="input" type="number" min="1" max="100000" value="${jp.target}" data-jp="count"><button class="btn sm" data-act="jp-setcount" data-v="custom">Set</button></div></div>
    <p class="faint small">Next time ${esc(c.name)} starts with this number.</p>`);
}

function setCount(n) {
  if (!jp || !(n >= 1)) return;
  if (csHere()) { toast('Stop the recording first to change the number'); return; }
  jp.target = Math.min(100000, Math.round(n));
  S.dhyan.jaap.counts[jp.c.id] = jp.target;
  if (!jp.paath && jp.n >= jp.target) jp.n = 0;
  jp.finished = false;
  st.persist();
  currentSheet()?.close();
  paintJaap();
}

function openMenu() {
  const J = S.dhyan.jaap;
  const custom = jp && (J.custom || []).some((c) => c.id === jp.c.id);
  const rec = jp && jp.rec;
  sheet(`<h2>Sound and options</h2>
    ${jp ? `<div class="rec-file glass">${I.music}<div class="grow"><b>${rec ? esc(rec.name) : 'A singer’s recording'}</b>
      <div class="faint small">${rec ? `${mmss(rec.dur)} · chants by itself, even with the screen locked` : 'Add a song file from your phone, and the jaap plays and counts by itself'}</div></div>
      <button class="btn sm ${rec ? 'ghost' : ''}" data-act="jp-rec">${rec ? 'Settings' : 'Add'}</button></div>` : ''}
    <div class="between field"><div><b>Tanpura</b><div class="faint small">A soft drone when you count by tapping</div></div>${sw('jp-drone', J.drone)}</div>
    <div class="field"><label>Sound on each count</label>${seg('jp-bead', [['melody', 'Melody'], ['bell', 'Bell'], ['tick', 'Tick'], ['off', 'Off']], J.bead)}</div>
    <div class="field"><label>Volume</label><input type="range" min="0" max="100" step="5" value="${Math.round(J.vol * 100)}" data-jp="vol"></div>
    <div class="between field"><div><b>Count with volume buttons</b><div class="faint small">Either button adds one</div></div>${sw('jp-volkeys', J.volKeys)}</div>
    ${jp ? `<button class="btn ghost block" data-act="jp-yt">${I.yt} Find this chant on YouTube</button>
    <div class="faint xs" style="margin:8px 4px 0">Opens YouTube to listen to a sung version. Aura itself stays offline.</div>` : ''}
    ${custom ? '<button class="btn danger block" style="margin-top:14px" data-act="jp-remove">Remove this chant</button>' : ''}
    <div class="faint xs" style="margin:14px 4px 0">${totalsLine()}</div>`);
}

function totalsLine() {
  if (!jp) return '';
  const n = S.dhyan.jaap.totals[jp.c.id] || 0;
  return n ? `All time: ${n.toLocaleString('en-IN')} ${jp.paath ? 'paath' : 'times'} of ${esc(jp.c.name)}.` : '';
}

// ======================= Breathe =======================

const pattern = () => D.breaths.find((b) => b.id === S.dhyan.breathe.pattern) || D.breaths[0];

function openBreathe() {
  currentSheet()?.close(true);
  openFocus('breathe');
  br = { running: false, step: -1, timer: null, tick: null, end: 0, phaseEnd: 0, mood: 0 };
  N.jaapMode(true, false);
  paintBreathe();
}

function paintBreathe() {
  const box = $('.focus .focus-in');
  if (!box || !br) return;
  const B = S.dhyan.breathe;
  const p = pattern();
  box.innerHTML = `<div class="f-top"><button class="f-ib" data-act="f-close" aria-label="Back">${I.back}</button><div class="eyebrow">BREATHE</div><span class="f-ib ghost"></span></div>
    <div class="br-stage"><div class="br-orb ${br.running ? '' : 'idle'}" id="brorb"></div><div class="br-core"><b id="brlabel">${br.running ? '' : esc(p.name)}</b><span id="brcount">${br.running ? '' : esc(p.note)}</span></div></div>
    <div class="br-ctrl">${br.running
    ? `<div class="faint center" id="brleft" style="margin-bottom:14px"></div><button class="btn ghost block" data-act="br-stop">${I.stop} Stop</button>`
    : br.done
      ? `<div class="center"><h2>Well done</h2><p class="muted">${B.min} minute${B.min === 1 ? '' : 's'} of calm.</p></div>${moodRow('br-mood', 'How do you feel now?', br.mood)}
         <div class="row" style="gap:10px;margin-top:16px"><button class="btn ghost grow" data-act="br-start">${I.reset} Again</button><button class="btn grow" data-act="f-close">Done</button></div>`
      : `<div class="field"><label>Pattern</label>${seg('br-pattern', D.breaths.map((b) => [b.id, b.name]), B.pattern)}</div>
         <div class="field"><label>Time</label>${seg('br-min', [[1, '1 min'], [3, '3 min'], [5, '5 min'], [10, '10 min']], B.min)}</div>
         <div class="between field"><div><b>Tanpura</b><div class="faint small">A soft drone while you breathe</div></div>${sw('br-drone', B.drone)}</div>
         <button class="btn block" data-act="br-start">${I.play} Begin</button>`}</div>`;
}

function startBreath() {
  const B = S.dhyan.breathe;
  br.running = true;
  br.done = false;
  br.step = -1;
  br.end = Date.now() + B.min * 60000;
  if (B.drone) snd.drone(true);
  paintBreathe();
  setTimeout(nextPhase, 400);
  br.tick = setInterval(tickBreath, 250);
}

function nextPhase() {
  if (!br || !br.running) return;
  const p = pattern();
  if (Date.now() >= br.end && (br.step + 1) % p.steps.length === 0) {
    finishBreath();
    return;
  }
  br.step += 1;
  const [kind, secs] = p.steps[br.step % p.steps.length];
  br.phase = kind;
  br.phaseEnd = Date.now() + secs * 1000;
  const orb = $('#brorb');
  if (orb) {
    orb.style.transitionDuration = `${secs}s`;
    if (kind === 'in') orb.classList.add('big');
    if (kind === 'out') orb.classList.remove('big');
    orb.dataset.phase = kind;
  }
  const label = $('#brlabel');
  if (label) label.textContent = PHASE[kind];
  N.buzz(kind === 'hold' ? 8 : 18);
  br.timer = setTimeout(nextPhase, secs * 1000);
}

function tickBreath() {
  if (!br || !br.running) return;
  const c = $('#brcount');
  if (c) c.textContent = String(Math.max(1, Math.ceil((br.phaseEnd - Date.now()) / 1000)));
  const left = $('#brleft');
  if (left) {
    const s = Math.max(0, Math.ceil((br.end - Date.now()) / 1000));
    left.textContent = s > 0 ? `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')} left` : 'Finishing this breath…';
  }
}

function stopBreath(quiet) {
  if (!br) return;
  br.running = false;
  clearTimeout(br.timer);
  clearInterval(br.tick);
  if (!quiet) snd.drone(false);
}

function finishBreath() {
  stopBreath(true);
  br.done = true;
  snd.drone(false);
  snd.bell(true);
  N.buzz(120);
  paintBreathe();
}

// ======================= Mann (how I feel) =======================

function newNote() {
  return { mood: 0, words: [], note: '', listening: false, base: '', lang: mann?.lang || 'en-IN' };
}

function saveMood(mood, extra = {}) {
  S.dhyan.mann.unshift({ t: Date.now(), mood, words: [], note: '', ...extra });
  if (S.dhyan.mann.length > 2000) S.dhyan.mann.length = 2000;
  st.persist();
}

function mannHtml() {
  if (!mann) mann = newNote();
  let h = `<div class="top"><button class="icon-btn" data-act="dh-home" aria-label="Back">${I.back}</button>
    <div class="grow"><div class="eyebrow"><span class="deva">मन</span> · Mann</div><h1>How are you feeling?</h1></div></div>`;
  h += nudgeHtml();
  h += `<section class="card glass mann-card">
    <div class="faces">${[1, 2, 3, 4, 5].map((v) => `<button class="face-btn ${mann.mood === v ? 'on' : ''}" data-act="mann-mood" data-v="${v}" style="--c:${MOOD_COL[v]}">${face(v, 36)}<span>${moodName(v)}</span></button>`).join('')}</div>
    <div class="label" style="margin-top:18px">What’s on your mind?</div>
    <div class="chips">${D.words.map((w) => `<button class="chip ${mann.words.includes(w) ? 'on' : ''}" data-act="mann-word" data-v="${esc(w)}">${esc(w)}</button>`).join('')}</div>
    <div class="label" style="margin-top:18px">A few words, if you like</div>
    <div class="note-box"><textarea class="input" data-mann="note" placeholder="Type, or tap the mic and speak">${esc(mann.note)}</textarea>
      <button class="mic-mini ${mann.listening ? 'live' : ''}" data-act="mann-mic" aria-label="Speak">${mann.listening ? I.stop : I.mic}</button></div>
    <div class="chips" style="margin-top:10px">${[['en-IN', 'English'], ['hi-IN', 'हिंदी'], ['mr-IN', 'मराठी']].map(([k, l]) => `<button class="chip ${mann.lang === k ? 'on' : ''}" data-act="mann-lang" data-v="${k}">${l}</button>`).join('')}</div>
    <div class="faint xs" style="margin:8px 4px 0">Your phone’s speech service turns speech into text. Aura keeps only the text, never a recording.</div>
    <button class="btn block" style="margin-top:16px" data-act="mann-save" ${mann.mood ? '' : 'disabled'}>Save</button></section>`;
  h += moodStrip();
  h += historyHtml();
  return h;
}

function moodStrip() {
  const M = S.dhyan.mann;
  if (!M.length) return '';
  const byDay = {};
  for (const e of M) (byDay[dayKey(new Date(e.t))] = byDay[dayKey(new Date(e.t))] || []).push(e.mood);
  const cells = [];
  for (let i = 13; i >= 0; i--) {
    const d = new Date();
    d.setDate(d.getDate() - i);
    const v = byDay[dayKey(d)];
    const avg = v ? Math.round(v.reduce((a, b) => a + b, 0) / v.length) : 0;
    cells.push(`<i class="${avg ? 'f' : ''}" style="${avg ? `background:${MOOD_COL[avg]};box-shadow:0 0 10px ${MOOD_COL[avg]}` : ''}" title="${dayKey(d)}"></i>`);
  }
  return `<section class="card glass"><div class="between"><b>Last 14 days</b><span class="faint xs">Each dot is a day</span></div><div class="mood-strip">${cells.join('')}</div></section>`;
}

function ctxLabel(e) {
  const c = e.chant && chantById(e.chant);
  if (e.ctx === 'before') return ` · before ${c ? c.name : 'jaap'}`;
  if (e.ctx === 'after') return ` · after ${c ? c.name : 'jaap'}`;
  if (e.ctx === 'breathe') return ' · after breathing';
  return '';
}

function dayLabel(k) {
  const today = dayKey();
  const y = new Date();
  y.setDate(y.getDate() - 1);
  if (k === today) return 'Today';
  if (k === dayKey(y)) return 'Yesterday';
  return new Date(`${k}T12:00:00`).toLocaleDateString('en-IN', { weekday: 'long', day: 'numeric', month: 'short' });
}

function historyHtml() {
  const M = S.dhyan.mann;
  if (!M.length) return '<p class="faint small center" style="margin-top:6px">Your notes will appear here, so you can look back on them.</p>';
  const groups = {};
  for (const e of M) (groups[dayKey(new Date(e.t))] = groups[dayKey(new Date(e.t))] || []).push(e);
  return `<h2 style="margin:20px 4px 10px">Looking back</h2>${Object.keys(groups).sort().reverse().slice(0, 90).map((k) => `<div class="day-label">${dayLabel(k)}</div>${groups[k].map((e) => `<div class="entry glass">
      <span class="entry-face" style="color:${MOOD_COL[e.mood]}">${face(e.mood, 30)}</span>
      <div class="grow"><div class="between"><b>${moodName(e.mood)}</b><span class="faint xs">${new Date(e.t).toLocaleTimeString('en-IN', { hour: 'numeric', minute: '2-digit' })}${esc(ctxLabel(e))}</span></div>
        ${e.words && e.words.length ? `<div class="faint small">${e.words.map(esc).join(' · ')}</div>` : ''}
        ${e.note ? `<div class="entry-note">${esc(e.note)}</div>` : ''}</div>
      <button class="mini" data-act="mann-del" data-v="${e.t}" aria-label="Delete">${I.trash}</button></div>`).join('')}`).join('')}`;
}

function stopMannMic() {
  if (mann && mann.listening) {
    N.stopListening();
    mann.listening = false;
  }
}

// ======================= actions =======================

/** Handles Dhyan's buttons. Returns true if it was one of ours. */
export function act(name, el) {
  if (name.startsWith('sn-')) return sounds.act(name, el);
  const v = el.dataset.v;
  const g = S.dhyan.gita;
  const J = S.dhyan.jaap;
  switch (name) {
    case 'dh-view': view = v; app.render(false); return true;
    case 'dh-home': stopMannMic(); view = 'home'; app.render(false); return true;
    // ---- Gita ----
    case 'gita-from': g.from = Number(v); st.persist(); app.render(); return true;
    case 'gita-goal': g.goal = Number(v); st.persist(); app.render(); return true;
    case 'gita-begin':
      g.started = true;
      g.pos = g.from === 2 ? chStart[2] : 0;
      st.save();
      app.render(false);
      return true;
    case 'gita-next': readNext(); return true;
    case 'gita-fav': {
      const i = g.fav.indexOf(v);
      if (i >= 0) g.fav.splice(i, 1); else { g.fav.unshift(v); toast('Kept in your favourites'); }
      st.persist();
      N.haptic('tick');
      if (currentSheet() && currentSheet().el.classList.contains('verse-sheet')) { const k = st.verseIndex(v); currentSheet().close(true); openVerse(k); }
      app.render();
      return true;
    }
    case 'gita-share': shareVerse(v); return true;
    case 'gita-ch': openChapter(Number(v)); return true;
    case 'gita-open': openVerse(Number(v)); return true;
    case 'gita-jump': {
      const i = Number(v);
      if (!g.started) g.started = true;
      g.pos = i;
      st.save();
      currentSheet()?.close();
      app.render(false);
      toast(`Reading from ${st.verseRef(G().verses[i])}`);
      return true;
    }
    case 'gita-roman': g.roman = el.checked; st.persist(); app.render(); return true;
    case 'gita-again': g.pos = 0; g.from = 1; st.save(); app.render(false); return true;
    case 'gita-reset':
      if (el.dataset.sure !== '1') { el.dataset.sure = '1'; el.textContent = 'Tap again to start over'; return true; }
      Object.assign(g, { started: false, pos: 0, from: 1 });
      st.save();
      app.render(false);
      return true;
    // ---- Jaap ----
    case 'jp-pick': openPicker(); return true;
    case 'jp-open': openJaap(v); return true;
    case 'jp-custom': openCustom(); return true;
    case 'jp-custom-save': {
      const name = ($('[data-jp="cname"]')?.value || '').trim();
      const count = Number($('[data-jp="ccount"]')?.value || 108);
      if (name.length < 1) { toast('Give it a name'); return true; }
      const c = { id: `my_${Date.now().toString(36)}`, title: name, name, word: name, count: count > 0 ? Math.round(count) : 108, img: '' };
      J.custom = [...(J.custom || []), c];
      st.persist();
      openJaap(c.id);
      return true;
    }
    case 'jp-remove':
      J.custom = (J.custom || []).filter((c) => c.id !== jp?.c.id);
      if (J.last === jp?.c.id) J.last = '';
      st.persist();
      currentSheet()?.close(true);
      closeFocus();
      app.render();
      return true;
    case 'jp-reset':
      if (!jp) return true;
      if ((jp.paath ? jp.i + jp.n : jp.n) > 0 && el.dataset.sure !== '1') {
        el.dataset.sure = '1';
        el.classList.add('warn');
        toast('Tap Reset again to start from zero');
        setTimeout(() => { delete el.dataset.sure; el.classList.remove('warn'); }, 3000);
        return true;
      }
      jp.n = 0;
      jp.i = 0;
      jp.finished = false;
      J.prog[jp.c.id] = 0;
      st.persist();
      paintJaap();
      return true;
    case 'jp-count': openCountPicker(); return true;
    case 'jp-play':
      if (!jp || !jp.rec) return true;
      if (csHere() && cs.state === 'playing') N.chantPause();
      else if (csHere() && cs.state === 'paused') N.chantResume();
      else startPlayer();
      return true;
    case 'jp-stop': N.chantStop(); return true;
    case 'jp-rec':
      if (!jp) return true;
      if (jp.rec) { currentSheet()?.close(true); openRecSheet(jp.c.id); } else N.pickAudio(jp.c.id);
      return true;
    case 'rec-per': {
      const id = currentSheet()?.el.dataset.rec;
      const r = recOf(id);
      if (!r) return true;
      r.per = Number(v);
      st.persist();
      currentSheet().el.querySelectorAll('[data-act="rec-per"]').forEach((b) => b.classList.toggle('on', b.dataset.v === v));
      const box = currentSheet().el.querySelector('[data-rec="per"]');
      if (box) box.value = v;
      return true;
    }
    case 'rec-listen': listen(currentSheet()?.el.dataset.rec, v); return true;
    case 'rec-done':
      stopListen();
      currentSheet()?.close();
      if (jp && jp.rec) paintJaap();
      return true;
    case 'rec-change': {
      const id = currentSheet()?.el.dataset.rec;
      stopListen();
      currentSheet()?.close(true);
      if (id) N.pickAudio(id);
      return true;
    }
    case 'rec-remove': {
      const id = currentSheet()?.el.dataset.rec;
      const r = recOf(id);
      if (!r) return true;
      if (el.dataset.sure !== '1') { el.dataset.sure = '1'; el.textContent = 'Tap again to remove'; return true; }
      if (cs.id === id && (cs.state === 'playing' || cs.state === 'paused')) N.chantStop();
      stopListen();
      N.removeAudio(r.file);
      delete S.dhyan.jaap.audio[id];
      st.persist();
      currentSheet()?.close(true);
      if (jp && jp.c.id === id) { jp.rec = null; N.jaapMode(true, !!J.volKeys); if (J.drone) snd.drone(true); paintJaap(); }
      toast('Recording removed');
      return true;
    }
    case 'jp-setcount': setCount(v === 'custom' ? Number($('[data-jp="count"]')?.value) : Number(v)); return true;
    case 'jp-menu': openMenu(); return true;
    case 'jp-drone': J.drone = el.checked; st.persist(); if (jp) snd.drone(J.drone); return true;
    case 'jp-bead': J.bead = v; st.persist(); snd.bead(v, 3); currentSheet()?.close(true); openMenu(); return true;
    case 'jp-volkeys': J.volKeys = el.checked; st.persist(); if (jp) N.jaapMode(true, J.volKeys); return true;
    case 'jp-yt': {
      const q = jp ? jp.c.yt || jp.c.name : '';
      const ok = N.openUrl(`https://www.youtube.com/results?search_query=${encodeURIComponent(q)}`);
      if (ok === false) toast('Couldn’t open YouTube');
      return true;
    }
    case 'jp-prev':
      if (jp && jp.paath && jp.i > 0) { jp.i -= 1; updatePaath(); }
      return true;
    case 'jp-before':
      if (!jp) return true;
      jp.before = Number(v);
      saveMood(jp.before, { ctx: 'before', chant: jp.c.id });
      { const m = $('#jpmood'); if (m) m.innerHTML = `<div class="f-mood"><div class="faint small">Noted: ${moodName(jp.before)}. Begin when you’re ready.</div></div>`; }
      return true;
    case 'jp-after': {
      if (!jp) return true;
      const after = Number(v);
      saveMood(after, { ctx: 'after', chant: jp.c.id, n: jp.target, before: jp.before || undefined });
      const row = el.closest('.f-mood');
      if (row) row.innerHTML = `<div class="muted small">${jp.before ? `${moodName(jp.before)} → ${moodName(after)}` : `Feeling ${moodName(after).toLowerCase()}`} · saved in Mann</div>`;
      return true;
    }
    case 'jp-again':
      if (!jp) return true;
      jp.n = 0;
      jp.i = 0;
      jp.finished = false;
      paintJaap();
      return true;
    case 'f-close': closeFocus(); app.render(); return true;
    // ---- Breathe ----
    case 'br-open': openBreathe(); return true;
    case 'br-pattern': S.dhyan.breathe.pattern = v; st.persist(); paintBreathe(); return true;
    case 'br-min': S.dhyan.breathe.min = Number(v); st.persist(); paintBreathe(); return true;
    case 'br-drone': S.dhyan.breathe.drone = el.checked; st.persist(); return true;
    case 'br-start': br.mood = 0; startBreath(); return true;
    case 'br-stop': stopBreath(); br.done = false; paintBreathe(); return true;
    case 'br-mood': {
      br.mood = Number(v);
      saveMood(br.mood, { ctx: 'breathe' });
      const row = el.closest('.f-mood');
      if (row) row.innerHTML = `<div class="muted small">Feeling ${moodName(br.mood).toLowerCase()} · saved in Mann</div>`;
      return true;
    }
    // ---- Mann ----
    case 'mann-mood': mann.mood = Number(v); app.render(); return true;
    case 'mann-word': mann.words = mann.words.includes(v) ? mann.words.filter((w) => w !== v) : [...mann.words, v]; app.render(); return true;
    case 'mann-lang':
      stopMannMic();
      mann.lang = v;
      app.render();
      return true;
    case 'mann-mic':
      if (mann.listening) stopMannMic();
      else {
        mann.base = mann.note ? `${mann.note.trim()} ` : '';
        mann.listening = true;
        N.startListening(mann.lang);
      }
      app.render();
      return true;
    case 'mann-save': {
      stopMannMic();
      if (!mann.mood) return true;
      saveMood(mann.mood, { words: mann.words, note: mann.note.trim(), ctx: 'check' });
      mann = newNote();
      app.render();
      toast('Saved');
      return true;
    }
    case 'mann-del': {
      if (el.dataset.sure !== '1') {
        el.dataset.sure = '1';
        el.style.background = 'rgba(255,90,120,.35)';
        toast('Tap again to delete');
        setTimeout(() => { delete el.dataset.sure; el.style.background = ''; }, 3000);
        return true;
      }
      S.dhyan.mann = S.dhyan.mann.filter((e) => String(e.t) !== v);
      st.persist();
      app.render();
      return true;
    }
    default:
      return false;
  }
}

function onFocusTap(e) {
  if (e.target.closest('[data-act], button, input, label, a, .f-done, .sheet')) return;
  if (jp) countOne();
}

// ======================= events =======================

on('openfail', (d) => toast(d.what === 'share' ? 'Couldn’t open sharing' : 'Couldn’t open YouTube'));

on('audioPicked', (d) => {
  if (!d || !d.ok) {
    if (d && !d.cancelled) toast('That file couldn’t be used. Pick a song file such as mp3 or m4a.');
    return;
  }
  const J = S.dhyan.jaap;
  J.audio = J.audio || {};
  const old = J.audio[d.id];
  J.audio[d.id] = { file: d.file, name: d.name || 'Recording', dur: d.dur || 0, per: guessPer(d), start: 0, end: 0 };
  if (old && old.file !== d.file) N.removeAudio(old.file);
  st.persist();
  if (jp && jp.c.id === d.id) {
    jp.rec = J.audio[d.id];
    snd.drone(false);
    N.jaapMode(false, false);
    paintJaap();
  }
  openRecSheet(d.id);
});

on('chant', (d) => {
  cs = d || { state: 'idle' };
  if (cs.state === 'done' || cs.state === 'stopped') {
    st.takeActions(); // the counted chants go into today's and all-time totals
    if (cs.why === 'missing') toast('The recording is missing. Please add it again.');
    if (cs.why === 'unplayable' || cs.why === 'error') toast('This recording couldn’t be played. Try another file.');
  }
  if (jp && jp.rec && cs.id === jp.c.id) applyChant(cs);
  else if (cs.state === 'done' || cs.state === 'stopped') app.render();
});

on('vol', () => {
  if (jp && S.dhyan.jaap.volKeys) countOne();
});

on('speech', (d) => {
  if (view !== 'mann' || !mann || !mann.listening) return;
  const box = $('[data-mann="note"]');
  if (d.kind === 'partial') { mann.note = mann.base + d.text; if (box) box.value = mann.note; }
  if (d.kind === 'piece') { mann.base = `${mann.base}${d.text} `; mann.note = mann.base.trim(); if (box) box.value = mann.note; }
  if (d.kind === 'error') {
    toast(d.code === 'permission' ? 'Microphone permission is off' : d.message || 'The mic stopped');
    if (d.code === 'permission') N.askMic();
  }
  if (d.kind === 'state' && d.state === 'stopped') { mann.listening = false; app.render(); }
});

document.addEventListener('input', (e) => {
  const el = e.target;
  if (el.matches('[data-rec]')) {
    const id = currentSheet()?.el.dataset.rec;
    const r = recOf(id);
    if (!r) return;
    const k = el.dataset.rec;
    const v = Number(el.value);
    if (k === 'per' && v >= 1) {
      r.per = Math.min(100000, Math.round(v));
      currentSheet().el.querySelectorAll('[data-act="rec-per"]').forEach((b) => b.classList.toggle('on', Number(b.dataset.v) === r.per));
    }
    if (k === 'start') r.start = Math.min(v, Math.max(0, (r.end || r.dur) - 1));
    if (k === 'end') r.end = v >= Math.floor(r.dur) ? 0 : Math.max(v, (r.start || 0) + 1);
    const label = currentSheet().el.querySelector(`[data-rec-label="${k}"]`);
    if (label) label.textContent = mmss(k === 'start' ? r.start : r.end || r.dur);
    persistSoon();
  }
  if (el.matches('[data-mann="note"]') && mann) mann.note = el.value;
  if (el.matches('[data-jp="vol"]')) {
    S.dhyan.jaap.vol = Number(el.value) / 100;
    snd.setVolume(S.dhyan.jaap.vol);
    persistSoon();
  }
});

/** Android back: close the jaap/breathe screen, or go back to the Dhyan home. */
export function back(onDhyan = true) {
  if ($('.focus')) {
    closeFocus();
    app.render();
    return true;
  }
  if (onDhyan && view !== 'home') {
    stopMannMic();
    view = 'home';
    app.render(false);
    return true;
  }
  return false;
}

export const isOpen = () => !!$('.focus');

export function onPause() {
  stopMannMic();
  snd.pause();
}

export function onResume() {
  if ((jp && !jp.rec) || (br && br.running)) snd.resume();
  if (jp && !jp.rec) N.jaapMode(true, !!S.dhyan.jaap.volKeys);
  syncChant();
}

/** For the test build's screenshots: open a screen by name. */
export function openNamed(name) {
  const [what, arg] = String(name).split(':');
  if (what === 'gita' || what === 'mann' || what === 'sounds') { view = what; app.render(false); }
  if (what === 'verse' && G()) openVerse(Number(arg || 0));
  if (what === 'jaap') openJaap(arg || 'sitaram');
  if (what === 'chants') openPicker();
  if (what === 'breathe') openBreathe();
  if (what === 'share' && G()) shareVerse(arg || '2.47');
}

/** Sample data for screenshots (test build only). */
export function demo() {
  const g = S.dhyan.gita;
  Object.assign(g, { started: true, from: 2, goal: 3, pos: (chStart[2] || 47) + 13, fav: ['2.47', '6.5'], log: {} });
  for (let i = 0; i <= 8; i++) {
    const d = new Date();
    d.setDate(d.getDate() - i);
    if (i !== 0) g.log[dayKey(d)] = 3;
  }
  g.log[dayKey()] = 1;
  const J = S.dhyan.jaap;
  J.last = 'sitaram';
  J.prog.sitaram = 27;
  J.log = { [dayKey()]: { sitaram: 135 } };
  J.totals = { sitaram: 1863, chalisa: 21 };
  const now = Date.now();
  S.dhyan.mann = [
    { t: now - 2 * 36e5, mood: 4, words: ['Calm', 'Grateful'], note: 'Morning walk with Dad, felt light after the jaap.', ctx: 'check' },
    { t: now - 26 * 36e5, mood: 5, words: [], note: '', ctx: 'after', chant: 'sitaram', n: 108, before: 3 },
    { t: now - 26.5 * 36e5, mood: 3, words: [], note: '', ctx: 'before', chant: 'sitaram' },
    { t: now - 50 * 36e5, mood: 2, words: ['Tired', 'Stressed'], note: 'Long client call, deadline on Friday.', ctx: 'check' },
  ];
  st.persist();
}
