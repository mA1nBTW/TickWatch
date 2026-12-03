/*
 * Synthesizes the stopwatch signals for TickWatch.
 *
 * Inspired by a minute repeater: a small steel hammer striking a gong.
 *   mark_quarter.wav - every 15 s: a light "ding-dong" (high strike, then a lower one).
 *   mark_minute.wav  - every minute: one deeper, longer gong strike (plus a vibration).
 *   mark_ring.wav    - countdown timer at zero, repeated until stopped: a bright "ding-ding".
 *
 * A gong/bell has inharmonic partials, which is what makes it sound like metal rather
 * than an electronic beep. Each partial is two slightly detuned sines (the slow "beating"
 * of real metal). A watch speaker barely reproduces < 600 Hz, so every fundamental is
 * above ~1 kHz; the "depth" of the minute gong comes from its longer decay and denser
 * partials, not from bass.
 *
 * Fully deterministic (own PRNG, plain Math), so the output is byte-identical on every
 * run and platform.
 *
 * Usage: node gen_marks.js <res_raw_dir>
 */
'use strict';

const SR = 48000;

function makeRng(seed) {
  let x = seed >>> 0;
  return () => {
    // xorshift32
    x ^= x << 13; x >>>= 0;
    x ^= x >>> 17;
    x ^= x << 5; x >>>= 0;
    return x / 4294967296;
  };
}

function strike(f0, partials, lengthS, rnd, hammer) {
  const n = Math.round(SR * lengthS);
  const out = new Float64Array(n);
  for (const [ratio, amp, tau] of partials) {
    const f = f0 * ratio * (1 + (rnd() * 2 - 1) * 0.002);
    for (const d of [-0.6, 0.6]) {
      const ph = rnd() * 2 * Math.PI;
      const w = 2 * Math.PI * (f + d);
      for (let i = 0; i < n; i++) {
        const t = i / SR;
        out[i] += 0.5 * amp * Math.exp(-t / tau) * Math.sin(w * t + ph);
      }
    }
  }
  // Hammer contact: a very short burst of high partials
  const click = [[4100, 1.0], [6300, 0.7], [8700, 0.5]];
  for (const [f, a] of click) {
    const ph = rnd() * 2 * Math.PI;
    for (let i = 0; i < n; i++) {
      const t = i / SR;
      out[i] += hammer * a * Math.exp(-t / 0.0015) * Math.sin(2 * Math.PI * f * t + ph);
    }
  }
  // Soft 1.5 ms attack: no digital click at the very start
  const att = Math.round(SR * 0.0015);
  for (let i = 0; i < att; i++) out[i] *= i / att;
  return out;
}

function finish(x, peak) {
  const f = Math.round(SR * 0.08);
  for (let i = 0; i < f; i++) {
    const g = 1 - i / f;
    x[x.length - f + i] *= g * g;
  }
  let m = 0;
  for (const v of x) m = Math.max(m, Math.abs(v));
  for (let i = 0; i < x.length; i++) x[i] = x[i] / m * peak;
  return x;
}

function quarter() {
  const rnd = makeRng(15);
  const bell = [[1.0, 1.0, 0.11], [2.32, 0.35, 0.06], [3.17, 0.18, 0.04], [4.6, 0.08, 0.025]];
  const ding = strike(2350, bell, 0.40, rnd, 0.25);
  const dong = strike(1760, bell, 0.40, rnd, 0.25);
  const gap = Math.round(SR * 0.13);
  const out = new Float64Array(gap + dong.length);
  for (let i = 0; i < ding.length; i++) out[i] += ding[i];
  for (let i = 0; i < dong.length; i++) out[gap + i] += 0.9 * dong[i];
  return finish(out, 0.62);
}

function minute() {
  const rnd = makeRng(60);
  const gong = [
    [1.0, 1.0, 0.55], [1.5, 0.45, 0.40], [2.0, 0.55, 0.32],
    [2.43, 0.35, 0.25], [3.01, 0.22, 0.16], [4.12, 0.10, 0.09],
  ];
  return finish(strike(1046, gong, 1.6, rnd, 0.35), 0.9);
}

function ring() {
  const rnd = makeRng(99);
  const bell = [[1.0, 1.0, 0.30], [2.0, 0.45, 0.18], [2.76, 0.30, 0.12], [5.4, 0.12, 0.05]];
  const a = strike(1568, bell, 0.85, rnd, 0.35);
  const b = strike(1568, bell, 0.85, rnd, 0.35);
  const gap = Math.round(SR * 0.16);
  const out = new Float64Array(gap + b.length);
  for (let i = 0; i < a.length; i++) out[i] += a[i];
  for (let i = 0; i < b.length; i++) out[gap + i] += b[i];
  return finish(out, 0.9);
}

/** 16-bit mono PCM WAV. */
function wav(x) {
  const buf = new Uint8Array(44 + x.length * 2);
  const v = new DataView(buf.buffer);
  const str = (o, s) => { for (let i = 0; i < s.length; i++) buf[o + i] = s.charCodeAt(i); };
  str(0, 'RIFF'); v.setUint32(4, 36 + x.length * 2, true); str(8, 'WAVE');
  str(12, 'fmt '); v.setUint32(16, 16, true); v.setUint16(20, 1, true); v.setUint16(22, 1, true);
  v.setUint32(24, SR, true); v.setUint32(28, SR * 2, true); v.setUint16(32, 2, true); v.setUint16(34, 16, true);
  str(36, 'data'); v.setUint32(40, x.length * 2, true);
  for (let i = 0; i < x.length; i++) {
    const s = Math.max(-1, Math.min(1, x[i]));
    v.setInt16(44 + i * 2, Math.round(s * 32767), true);
  }
  return buf;
}

const MARKS = { mark_quarter: quarter, mark_minute: minute, mark_ring: ring };

if (typeof module !== 'undefined' && require.main === module) {
  const fs = require('fs');
  const path = require('path');
  const dir = process.argv[2];
  for (const [name, fn] of Object.entries(MARKS)) fs.writeFileSync(path.join(dir, name + '.wav'), wav(fn()));
  console.log('ok');
}

if (typeof module !== 'undefined') module.exports = { MARKS, wav };
