// Dhyan sounds, made right in the page: a tanpura drone (a looped recording made for Aura), soft
// plucked notes in raag Bhupali for each count, and a temple bell when a mala is complete.
let ctx = null;
let master = null;
let verb = null;
let droneBuf = null;
let droneSrc = null;
let droneGain = null;
let wantDrone = false;
let volume = 0.8;

const SA = 277.18; // C#4, one octave above the tanpura's Sa
const RATIO = { S: 1, R: 9 / 8, G: 5 / 4, P: 3 / 2, D: 5 / 3, S2: 2, D1: 5 / 6, P1: 3 / 4 };
// A gentle Bhupali phrase; each count plays the next note.
const PHRASE = ['S', 'R', 'G', 'P', 'G', 'R', 'S', 'D1', 'S', 'R', 'G', 'P', 'D', 'P', 'G', 'R'];

function ac() {
  if (!ctx) {
    const C = window.AudioContext || window.webkitAudioContext;
    if (!C) return null;
    try {
      ctx = new C();
    } catch (e) {
      return null;
    }
    master = ctx.createGain();
    master.gain.value = volume;
    master.connect(ctx.destination);
    verb = ctx.createConvolver();
    verb.buffer = impulse(2.6);
    const wet = ctx.createGain();
    wet.gain.value = 0.3;
    verb.connect(wet);
    wet.connect(master);
  }
  if (ctx.state === 'suspended') ctx.resume().catch(() => {});
  return ctx;
}

function impulse(sec) {
  const n = Math.floor(ctx.sampleRate * sec);
  const b = ctx.createBuffer(2, n, ctx.sampleRate);
  for (let c = 0; c < 2; c++) {
    const d = b.getChannelData(c);
    for (let i = 0; i < n; i++) d[i] = (Math.random() * 2 - 1) * (1 - i / n) ** 3.4;
  }
  return b;
}

function voice(c, f, parts, level, at) {
  const out = c.createGain();
  out.gain.value = level;
  out.connect(master);
  out.connect(verb);
  for (const [mult, amp, decay, detune = 0] of parts) {
    const o = c.createOscillator();
    o.type = 'sine';
    o.frequency.value = f * mult + detune;
    const g = c.createGain();
    g.gain.setValueAtTime(0.0001, at);
    g.gain.exponentialRampToValueAtTime(amp, at + 0.005);
    g.gain.exponentialRampToValueAtTime(0.0001, at + decay);
    o.connect(g);
    g.connect(out);
    o.start(at);
    o.stop(at + decay + 0.05);
  }
}

/** One soft plucked note (santoor-like); i = which count, so the melody moves on. */
export function note(i) {
  const c = ac();
  if (!c) return;
  const f = SA * RATIO[PHRASE[((i % PHRASE.length) + PHRASE.length) % PHRASE.length]];
  voice(c, f, [[1, 1, 1.9], [2, 0.38, 1.1], [3, 0.16, 0.6], [4.06, 0.08, 0.35], [1, 0.25, 1.4, 1.3]], 0.2, c.currentTime + 0.004);
}

/** A temple bell: big at the end of a mala, small as a count sound. */
export function bell(big = true) {
  const c = ac();
  if (!c) return;
  const f = big ? 554.37 : 1108.73;
  const parts = [[0.5, 0.45, 6], [1, 1, 5], [1.19, 0.35, 3.4], [1.56, 0.28, 2.8], [2, 0.42, 3], [2.74, 0.26, 2.1], [3.76, 0.12, 1.3], [5.4, 0.06, 0.8]];
  const shaped = big ? [...parts, ...parts.map(([m, a, d]) => [m, a * 0.6, d, 0.9 * m])] : parts.map(([m, a, d]) => [m, a, d * 0.32]);
  voice(c, f, shaped, big ? 0.16 : 0.07, c.currentTime + 0.01);
}

/** A tiny wooden tick, for those who want a sound but not a melody. */
export function tick() {
  const c = ac();
  if (!c) return;
  const n = Math.floor(c.sampleRate * 0.05);
  const b = c.createBuffer(1, n, c.sampleRate);
  const d = b.getChannelData(0);
  for (let i = 0; i < n; i++) d[i] = (Math.random() * 2 - 1) * (1 - i / n) ** 6;
  const src = c.createBufferSource();
  src.buffer = b;
  const bp = c.createBiquadFilter();
  bp.type = 'bandpass';
  bp.frequency.value = 1800;
  bp.Q.value = 3;
  const g = c.createGain();
  g.gain.value = 0.5;
  src.connect(bp);
  bp.connect(g);
  g.connect(master);
  src.start();
}

/** The count sound the person chose: 'melody' | 'bell' | 'tick' | 'off'. */
export function bead(kind, i) {
  if (kind === 'melody') note(i);
  else if (kind === 'bell') bell(false);
  else if (kind === 'tick') tick();
}

export async function drone(on) {
  wantDrone = on;
  const c = ac();
  if (!c) return;
  if (on) {
    if (droneSrc) return;
    if (!droneBuf) {
      try {
        const r = await fetch('audio/tanpura.ogg');
        droneBuf = await c.decodeAudioData(await r.arrayBuffer());
      } catch (e) {
        console.warn('tanpura', e);
        return;
      }
    }
    if (!wantDrone || droneSrc) return;
    droneGain = c.createGain();
    droneGain.gain.setValueAtTime(0.0001, c.currentTime);
    droneGain.gain.exponentialRampToValueAtTime(0.75, c.currentTime + 2.5);
    droneGain.connect(master);
    droneSrc = c.createBufferSource();
    droneSrc.buffer = droneBuf;
    droneSrc.loop = true;
    droneSrc.connect(droneGain);
    droneSrc.start();
  } else if (droneSrc) {
    const s = droneSrc;
    const g = droneGain;
    droneSrc = null;
    droneGain = null;
    const t = c.currentTime;
    g.gain.cancelScheduledValues(t);
    g.gain.setValueAtTime(Math.max(0.0001, g.gain.value), t);
    g.gain.exponentialRampToValueAtTime(0.0001, t + 1.2);
    s.stop(t + 1.3);
  }
}

export const droneOn = () => !!droneSrc || wantDrone;

export function setVolume(v) {
  volume = Math.max(0, Math.min(1, v));
  if (master) master.gain.value = volume;
}

/** App went to the background: go quiet; come back: carry on. */
export function pause() {
  if (ctx && ctx.state === 'running') ctx.suspend().catch(() => {});
}

export function resume() {
  if (ctx && ctx.state === 'suspended') ctx.resume().catch(() => {});
}
