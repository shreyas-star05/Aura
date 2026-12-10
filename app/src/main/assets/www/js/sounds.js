// Soothing sounds (in Dhyan): rain, thunderstorm, ocean, stream, forest, night and wind; white, pink and brown
// noise; breathing waves and tanpura. Up to three at once, each with its own volume, and a sleep timer.
// A phone service plays them, so they keep going with the screen locked; an Aura alarm stops them.
import { N, on } from './native.js';
import * as st from './store.js';
import { $, esc, I, toast } from './ui.js';

const S = st.S;
const MAX = 3;
let app = { render() {} };
let ss = { state: 'stopped', layers: [] }; // what the phone is playing, as it last said
let note = ''; // the sound whose note is shown
let tick = null;
let sendSoon = null;

export const SOUNDS = [
  { id: 'rain', name: 'Rain', group: 'Nature', icon: 'rain',
    why: 'Steady rain covers sudden noises and gives the mind nothing sharp to follow — one of the easiest sounds to sleep to.' },
  { id: 'thunder', name: 'Thunderstorm', group: 'Nature', icon: 'storm',
    why: 'Rain with distant thunder. The loudest claps are softened, so it rumbles without startling you.' },
  { id: 'ocean', name: 'Ocean', group: 'Nature', icon: 'wave',
    why: 'Waves on a beach. Their slow rise and fall is easy to breathe along with.' },
  { id: 'stream', name: 'Stream', group: 'Nature', icon: 'drop',
    why: 'Running water — steady, with gentle movement. Good for sleep and for focus.' },
  { id: 'forest', name: 'Forest', group: 'Nature', icon: 'tree',
    why: 'Birds in a forest. In studies, natural sounds like these help people recover from stress faster than traffic noise does.' },
  { id: 'night', name: 'Night', group: 'Nature', icon: 'moon',
    why: 'Crickets and frogs on a warm night.' },
  { id: 'wind', name: 'Wind', group: 'Nature', icon: 'wind',
    why: 'Soft gusts that rise and fall. Made live on the phone, so it never repeats.' },
  { id: 'white', name: 'White noise', group: 'Noise', icon: 'noise',
    why: 'Even at every pitch, like a fan. The best at covering sudden sounds — traffic, voices, snoring.' },
  { id: 'pink', name: 'Pink noise', group: 'Noise', icon: 'noise',
    why: 'Softer and deeper than white noise, like steady rain. Studies link steady pink noise with more stable sleep.' },
  { id: 'brown', name: 'Brown noise', group: 'Noise', icon: 'noise',
    why: 'Deeper still — a low rumble like a far-off waterfall. Less studied than the others, but many people find it the easiest to fall asleep to.' },
  { id: 'waves', name: 'Breathing waves', group: 'Calm', icon: 'sine',
    why: 'A soft swell: breathe in as it rises (4 seconds), out as it falls (6). Six slow breaths a minute is the best-studied way to calm the heart and the nervous system.' },
  { id: 'tanpura', name: 'Tanpura', group: 'Calm', icon: 'music',
    why: 'The steady drone of Indian classical music, for stillness and focus.' },
];
const MIXES = [
  { name: 'Sleep', mix: [['brown', 0.7], ['rain', 0.6]], timer: 60 },
  { name: 'Calm', mix: [['waves', 0.85], ['stream', 0.4]], timer: 15 },
  { name: 'Focus', mix: [['pink', 0.55], ['forest', 0.45]], timer: 45 },
  { name: 'Monsoon night', mix: [['thunder', 0.75], ['night', 0.35]], timer: 60 },
];
const TIMERS = [[15, '15 min'], [30, '30 min'], [45, '45 min'], [60, '1 hour'], [90, '1½ hours'], [0, 'Until I stop']];

const byId = (id) => SOUNDS.find((x) => x.id === id);
const M = () => S.dhyan.sounds;
const playing = () => ss.state === 'playing';
const paused = () => ss.state === 'paused';
const live = () => playing() || paused();

export function init(a) {
  app = a;
  try { ss = JSON.parse(N.soundsState() || '{}'); } catch (e) { ss = { state: 'stopped', layers: [] }; }
  if (!ss.layers) ss.layers = [];
}

function cfg(resetTimer = false) {
  return JSON.stringify({ layers: M().mix.map((x) => ({ id: x.id, vol: x.vol })), timer: M().timer, resetTimer });
}

/** Tell the phone what to play (volume changes are sent a moment later, so a slider doesn't flood it). */
function send(resetTimer = false, soon = false) {
  clearTimeout(sendSoon);
  if (!M().mix.length) { N.soundsStop(); return; }
  if (soon) { sendSoon = setTimeout(() => N.soundsSet(cfg(false)), 120); return; }
  N.soundsSet(cfg(resetTimer));
}

function leftText() {
  if (paused()) return ss.left ? `Paused · ${Math.ceil(ss.left / 60000)} min left` : 'Paused';
  if (!playing()) return M().timer ? `Stops by itself after ${timerName(M().timer).toLowerCase()}` : 'Plays until you stop it';
  if (ss.fading) return 'Fading out…';
  if (!ss.endsAt) return 'Playing · until you stop it';
  const left = Math.max(0, ss.endsAt - Date.now());
  const at = new Date(ss.endsAt).toLocaleTimeString('en-IN', { hour: 'numeric', minute: '2-digit' });
  return `Playing · stops at ${at} (${Math.ceil(left / 60000)} min)`;
}
const timerName = (m) => (TIMERS.find((t) => t[0] === m) || [0, `${m} min`])[1];

/** The tile on the Dhyan home. */
function tileSub() {
  const names = (live() ? ss.layers.map((l) => l.id) : M().mix.map((x) => x.id)).map((id) => byId(id)?.name).filter(Boolean);
  return live() ? `${paused() ? 'Paused' : 'Playing'} · ${names.join(' · ')}${ss.endsAt && playing() ? ` · ${Math.ceil(Math.max(0, ss.endsAt - Date.now()) / 60000)} min left` : ''}`
    : 'Rain, ocean, forest, white noise · for calm and sleep';
}

export function tile() {
  const sub = tileSub();
  // The round button plays or pauses right here; the rest of the tile opens the Sounds screen.
  const can = live() || M().mix.length;
  const label = playing() ? 'Pause the sounds' : paused() ? 'Resume the sounds' : 'Play the sounds';
  return `<div class="tile glass wide row-tile ${live() ? 'snd-live' : ''}" role="button" tabindex="0" data-act="dh-view" data-v="sounds"><span class="tile-pic">${I.sound}</span>
    <span class="grow"><b>Sounds</b><span class="faint small" id="sn-tile-sub">${esc(sub)}</span></span>
    ${can ? `<button class="go" data-act="sn-quick" aria-label="${label}">${playing() ? I.pause : I.play}</button>` : `<span class="go">${I.arrow}</span>`}</div>`;
}

export function html() {
  const mix = M().mix;
  let h = `<div class="top"><button class="icon-btn" data-act="dh-home" aria-label="Back">${I.back}</button>
    <div class="grow"><h1>Sounds</h1></div></div>
    <p class="faint small" style="margin:-6px 4px 12px">Mix up to three. They keep playing with the screen off.</p>
    <div class="chips" style="margin-bottom:14px">${MIXES.map((m, i) => `<button class="chip" data-act="sn-mix" data-v="${i}">${esc(m.name)}</button>`).join('')}</div>`;
  if (mix.length) {
    h += `<section class="card glass snd-now">
      ${mix.map((x) => { const s = byId(x.id); return `<div class="snd-row"><span class="snd-ic">${I[s.icon]}</span><span class="snd-nm">${esc(s.name)}</span>
        <input type="range" min="5" max="100" step="1" value="${Math.round(x.vol * 100)}" data-snd-vol="${x.id}" aria-label="${esc(s.name)} volume">
        <button class="f-ib sm" data-act="sn-tog" data-v="${x.id}" aria-label="Remove ${esc(s.name)}">${I.close}</button></div>`; }).join('')}
      <div class="label" style="margin:14px 2px 8px">Sleep timer</div>
      <div class="chips">${TIMERS.map(([m, l]) => `<button class="chip ${M().timer === m ? 'on' : ''}" data-act="sn-timer" data-v="${m}">${l}</button>`).join('')}</div>
      <div class="snd-ctl"><button class="play-big" id="sn-play" data-act="sn-play" aria-label="${playing() ? 'Pause' : 'Play'}">${playing() ? I.pause : I.play}</button>
        <div class="grow"><div id="sn-status" class="small">${esc(leftText())}</div></div>
        ${live() ? `<button class="btn ghost sm" data-act="sn-stop">${I.stop} Stop</button>` : ''}</div>
    </section>`;
  } else {
    h += `<section class="card glass center"><p class="muted" style="margin:0">Tap a sound to play it.</p></section>`;
  }
  for (const g of ['Nature', 'Noise', 'Calm']) {
    h += `<div class="label" style="margin:16px 4px 8px">${g}</div><div class="snd-grid">${SOUNDS.filter((s) => s.group === g).map((s) => {
      const onIt = mix.some((x) => x.id === s.id);
      const loading = (ss.loading || []).includes(s.id);
      return `<button class="snd glass ${onIt ? 'on' : ''} ${loading ? 'loading' : ''}" data-act="sn-tog" data-v="${s.id}" aria-pressed="${onIt}">${I[s.icon]}<span>${esc(s.name)}</span></button>`;
    }).join('')}</div>`;
  }
  const n = byId(note) || byId(mix[mix.length - 1]?.id);
  if (n) h += `<section class="card glass snd-note"><b>${esc(n.name)}</b><p class="faint small" style="margin:6px 0 0">${esc(n.why)}</p></section>`;
  h += `<p class="faint xs" style="margin:14px 6px 0">Recordings: Netherlands Institute for Sound and Vision (CC BY-SA 3.0), valvalion (CC BY 3.0) and a public-domain thunderstorm, via Wikimedia Commons. Wind, noise and breathing waves are made on the phone.</p>`;
  return h;
}

/** Light updates (status, play button) without redrawing the page, so a slider being dragged isn't interrupted. */
function paint() {
  const st_ = $('#sn-status');
  if (st_) st_.textContent = leftText();
  const sub = $('#sn-tile-sub');
  if (sub) sub.textContent = tileSub();
  const b = $('#sn-play');
  if (b) b.innerHTML = playing() ? I.pause : I.play;
}

function startTick() {
  clearInterval(tick);
  tick = setInterval(() => { if (playing()) paint(); }, 15000);
}

export function act(name, el) {
  const v = el.dataset.v;
  const m = M();
  switch (name) {
    case 'sn-tog': {
      const i = m.mix.findIndex((x) => x.id === v);
      note = v;
      if (i >= 0) m.mix.splice(i, 1);
      else {
        if (m.mix.length >= MAX) { toast('Up to three at once — tap one to take it out'); return true; }
        m.mix.push({ id: v, vol: m.vols[v] ?? 0.7 });
      }
      st.persist();
      if (!m.mix.length) N.soundsStop();
      else send(!live());
      N.haptic('tick');
      app.render(true);
      return true;
    }
    case 'sn-mix': {
      const x = MIXES[Number(v)];
      m.mix = x.mix.map(([id, vol]) => ({ id, vol }));
      m.timer = x.timer;
      note = x.mix[0][0];
      st.persist();
      send(true);
      app.render(true);
      return true;
    }
    case 'sn-timer':
      m.timer = Number(v);
      st.persist();
      if (live()) send(true);
      app.render(true);
      return true;
    case 'sn-play':
      if (playing()) N.soundsPause();
      else if (paused()) N.soundsResume();
      else if (m.mix.length) send(true);
      return true;
    case 'sn-stop': N.soundsStop(); return true;
    case 'sn-quick':
      if (playing()) N.soundsPause();
      else if (paused()) N.soundsResume();
      else if (m.mix.length) send(true);
      N.haptic('tick');
      return true;
    default: return false;
  }
}

document.addEventListener('input', (e) => {
  const el = e.target;
  if (!el.matches('[data-snd-vol]')) return;
  const x = M().mix.find((y) => y.id === el.dataset.sndVol);
  if (!x) return;
  x.vol = Number(el.value) / 100;
  M().vols[x.id] = x.vol; // remembered for next time
  st.persist();
  if (live()) send(false, true);
});

on('sounds', (d) => {
  const was = `${ss.state}|${(ss.layers || []).map((l) => l.id).join()}|${(ss.loading || []).join()}`;
  ss = { layers: [], ...d };
  const now = `${ss.state}|${(ss.layers || []).map((l) => l.id).join()}|${(ss.loading || []).join()}`;
  if (d.why === 'missing') toast('That sound couldn’t be played');
  if (d.why === 'unplayable') toast('Couldn’t play sounds on this phone right now');
  if (d.why === 'alarm') toast('Sounds stopped for your alarm');
  if (playing()) startTick(); else clearInterval(tick);
  if (!document.body.classList.contains('dhyan')) return; // another tab is open: nothing to redraw
  if (was !== now) app.render(true); else paint();
});

export const state = () => ss;
