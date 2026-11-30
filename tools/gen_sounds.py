"""
Synthesizes ticking sounds for TickWatch.

Model of a mechanical watch beat (Swiss lever escapement):
every "tick" is three micro-clicks within ~6-8 ms:
  1) unlocking (impulse jewel hits the pallet fork) - quiet
  2) impulse (escape wheel tooth slides over the pallet) - loudest
  3) drop/lock (the tooth drops onto the locking face) - medium
Each micro-click = a short noise burst + decaying case resonances.
"Tick" and "tock" differ (different pallets), so the "tock" is slightly lower with other intervals.

A watch speaker barely reproduces < 600 Hz, so "muffled" is made by cutting the highs
(low-pass) and moving resonances to 1-3 kHz, not with bass.

Usage: python3 gen_sounds.py <res_raw_dir> <preview_dir>
"""
import sys
import os
import numpy as np
from scipy.signal import butter, sosfilt
from scipy.io import wavfile

SR = 48000


def damped_modes(freqs, decays_ms, amps, length, rng, detune=0.0):
    t = np.arange(length) / SR
    out = np.zeros(length)
    for f, d, a in zip(freqs, decays_ms, amps):
        f = f * (1.0 + detune * rng.uniform(-1, 1))
        phase = rng.uniform(0, 2 * np.pi)
        out += a * np.exp(-t / (d / 1000.0)) * np.sin(2 * np.pi * f * t + phase)
    return out


def noise_burst(length, decay_ms, rng):
    t = np.arange(length) / SR
    return rng.standard_normal(length) * np.exp(-t / (decay_ms / 1000.0))


def sub_click(p, length, rng, pitch=1.0):
    freqs = [f * pitch for f in p["freqs"]]
    s = damped_modes(freqs, p["decays"], p["amps"], length, rng, detune=0.012)
    s += p["noise"] * noise_burst(length, p["noise_decay"], rng)
    return s


def make_beat(p, seed, tock=False):
    rng = np.random.default_rng(seed)
    length = int(SR * p["length_ms"] / 1000)
    out = np.zeros(length)
    pitch = p["tock_pitch"] if tock else 1.0
    offsets = p["tock_offsets"] if tock else p["offsets"]
    gains = p["tock_gains"] if tock else p["gains"]
    for off_ms, g in zip(offsets, gains):
        start = int(SR * off_ms / 1000)
        n = length - start
        out[start:] += g * sub_click(p, n, rng, pitch)

    # case: low "thud" (adds body on a phone/headphones, barely audible on a watch)
    if p.get("body_amp", 0) > 0:
        out += p["body_amp"] * damped_modes([p["body_freq"] * pitch], [p["body_decay"]], [1.0], length, rng)

    # band shaping: high-pass removes rumble, low-pass gives the "muffled" character
    hp = butter(2, p["hp"], btype="highpass", fs=SR, output="sos")
    lp = butter(4, p["lp"], btype="lowpass", fs=SR, output="sos")
    out = sosfilt(lp, sosfilt(hp, out))

    # soft 0.15 ms attack (no DC click) and a fade at the end
    a = int(SR * 0.00015)
    out[:a] *= np.linspace(0, 1, a)
    r = int(SR * 0.008)
    out[-r:] *= np.linspace(1, 0, r) ** 2
    return out


SOUNDS = {
    # Soft: muffled, gentle, "clacky" - the main synthetic variant
    "heuer": dict(
        freqs=[1650, 2750, 4100, 5600], decays=[6.0, 4.0, 2.5, 1.4], amps=[1.0, 0.8, 0.45, 0.2],
        noise=0.55, noise_decay=0.35,
        offsets=[0.0, 2.2, 5.8], gains=[0.35, 1.0, 0.6],
        tock_offsets=[0.0, 2.6, 6.5], tock_gains=[0.3, 1.0, 0.5], tock_pitch=0.955,
        body_amp=0.35, body_freq=780, body_decay=7.0,
        hp=450, lp=4800, length_ms=40,
    ),
    # Classic: brighter and crisper click
    "classic": dict(
        freqs=[2300, 3700, 5400, 7600], decays=[4.0, 3.0, 2.0, 1.2], amps=[1.0, 0.75, 0.5, 0.3],
        noise=0.6, noise_decay=0.25,
        offsets=[0.0, 1.8, 4.6], gains=[0.3, 1.0, 0.55],
        tock_offsets=[0.0, 2.1, 5.2], tock_gains=[0.28, 1.0, 0.5], tock_pitch=0.96,
        body_amp=0.2, body_freq=900, body_decay=5.0,
        hp=600, lp=9000, length_ms=32,
    ),
    # Muffled: the darkest, like a watch under a shirt cuff
    "muffled": dict(
        freqs=[1150, 1850, 2700, 3600], decays=[8.0, 5.0, 3.0, 2.0], amps=[1.0, 0.85, 0.4, 0.15],
        noise=0.45, noise_decay=0.5,
        offsets=[0.0, 2.6, 7.0], gains=[0.35, 1.0, 0.65],
        tock_offsets=[0.0, 3.0, 7.8], tock_gains=[0.3, 1.0, 0.55], tock_pitch=0.95,
        body_amp=0.5, body_freq=650, body_decay=10.0,
        hp=380, lp=3200, length_ms=48,
    ),
    # Quartz: a single stepper-motor hit + a slight rotor "rattle"
    "quartz": dict(
        freqs=[1900, 3100, 4600], decays=[5.0, 3.0, 1.8], amps=[1.0, 0.6, 0.3],
        noise=0.5, noise_decay=0.3,
        offsets=[0.0, 9.0], gains=[1.0, 0.22],
        tock_offsets=[0.0, 9.5], tock_gains=[1.0, 0.2], tock_pitch=0.975,
        body_amp=0.3, body_freq=820, body_decay=6.0,
        hp=500, lp=6000, length_ms=36,
    ),
}

TARGET_RMS = 0.12   # same loudness for every variant
PEAK_LIMIT = 0.89   # -1 dBFS


def normalize_pair(tick, tock):
    win = int(SR * 0.015)
    rms = np.sqrt(np.mean(np.concatenate([tick[:win], tock[:win]]) ** 2))
    g = TARGET_RMS / rms
    peak = max(np.max(np.abs(tick)), np.max(np.abs(tock))) * g
    if peak > PEAK_LIMIT:
        g *= PEAK_LIMIT / peak
    return tick * g, tock * g


def to_int16(x):
    return np.clip(np.round(x * 32767), -32768, 32767).astype(np.int16)


def render_preview(tick, tock, bps, seconds):
    n = int(SR * seconds)
    out = np.zeros(n + SR)
    k = 0
    while True:
        t = k / bps
        if t >= seconds:
            break
        s = tick if k % 2 == 0 else tock
        # slight beat-to-beat loudness variation for mechanical rhythms (like a real movement)
        g = 1.0 if bps == 1 else 0.85 + 0.15 * ((k * 2654435761) % 1000) / 1000.0
        i = int(t * SR)
        out[i:i + len(s)] += g * s
        k += 1
    return out[:n]


def main():
    raw_dir, preview_dir = sys.argv[1], sys.argv[2]
    os.makedirs(raw_dir, exist_ok=True)
    os.makedirs(preview_dir, exist_ok=True)
    titles = {"heuer": "Heuer", "classic": "Klassika", "muffled": "Gluhoy", "quartz": "Kvarc"}
    for i, (name, p) in enumerate(SOUNDS.items()):
        tick = make_beat(p, seed=100 + i, tock=False)
        tock = make_beat(p, seed=200 + i, tock=True)
        tick, tock = normalize_pair(tick, tock)
        wavfile.write(os.path.join(raw_dir, f"tick_{name}_a.wav"), SR, to_int16(tick))
        wavfile.write(os.path.join(raw_dir, f"tick_{name}_b.wav"), SR, to_int16(tock))

        # preview: 5 s at 1 beat/s, a pause, 4 s at 8 beats/s
        gap = np.zeros(int(SR * 0.6))
        pv = np.concatenate([render_preview(tick, tock, 1, 5.0), gap, render_preview(tick, tock, 8, 4.0)])
        wavfile.write(os.path.join(preview_dir, f"preview_{i + 1}_{titles[name]}.wav"), SR, to_int16(pv))
        print(f"{name}: peak={np.max(np.abs(tick)):.3f} len={len(tick) / SR * 1000:.0f}ms")


if __name__ == "__main__":
    main()
