"""
Extracts beats from a recording of a real watch for TickWatch.

What it does:
  1. Finds all beats and detects the rhythm (beats per second).
  2. Removes the background: high-pass (hum, low rumble) + automatic notch filters
     for tonal whine (peaks in the spectrum of the gaps between beats) + Wiener denoising.
  3. Splits beats into "tick" and "tock" (even/odd) and for each group picks
     the N most typical ones (highest correlation with the group's average beat).
     Several variants make the movement sound alive instead of one repeated sample.
  4. Trims silence before/after the beat with smooth edges and matches loudness.
  5. Optionally makes a "soft" version (gentle high cut).

Usage:
  python3 extract_ticks.py <recording.wav|mp3> <name> <res_raw_dir> [--variants 3] [--muffled name2] [--preview dir] [--average]
mp3 input needs ffmpeg in PATH. Use --average for noisy recordings (100+ beats).
"""
import argparse
import os
import subprocess
import tempfile

import numpy as np
from scipy.io import wavfile
from scipy.signal import butter, find_peaks, iirnotch, sosfilt, filtfilt, sosfiltfilt

SR = 48000
TARGET_RMS = 0.12   # same as the synthesized sounds (gen_sounds.py)
PEAK_LIMIT = 0.89


def load(path):
    if not path.lower().endswith(".wav"):
        tmp = tempfile.NamedTemporaryFile(suffix=".wav", delete=False).name
        subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-i", path,
                        "-ac", "1", "-ar", str(SR), tmp], check=True)
        path = tmp
    sr, x = wavfile.read(path)
    x = x.astype(np.float64)
    if x.ndim > 1:
        x = x.mean(axis=1)
    if np.abs(x).max() > 2:
        x /= 32768.0
    assert sr == SR, "convert to 48 kHz first"
    return x


def detect_beats(x):
    hp = sosfilt(butter(2, 1000, "highpass", fs=SR, output="sos"), x)
    env = np.convolve(np.abs(hp), np.ones(48) / 48, "same")
    pk, _ = find_peaks(env, height=env.max() * 0.15, distance=int(SR * 0.06))
    interval = float(np.median(np.diff(pk))) / SR
    return pk, interval


def tonal_notches(x, pk, interval):
    """Finds tonal interference in the gaps between beats."""
    n = 4096
    gaps = []
    for p in pk[2:-2]:
        a = p + int(0.45 * interval * SR)
        if a + n // 4 < len(x):
            gaps.append(x[a:a + n // 4])
    spec = np.mean([np.abs(np.fft.rfft(g * np.hanning(len(g)), n)) for g in gaps], axis=0)
    f = np.fft.rfftfreq(n, 1 / SR)
    db = 20 * np.log10(spec + 1e-12)
    # local median as the spectrum "floor"
    k = 41
    pad = np.pad(db, k // 2, mode="edge")
    med = np.array([np.median(pad[i:i + k]) for i in range(len(db))])
    peaks, _ = find_peaks(db - med, height=9, distance=20)
    return [float(f[i]) for i in peaks if 1000 < f[i] < 20000]


def clean(x, notches):
    y = sosfiltfilt(butter(4, 900, "highpass", fs=SR, output="sos"), x)
    for f0 in notches:
        b, a = iirnotch(f0, Q=25, fs=SR)
        y = filtfilt(b, a, y)
    return y


def denoise(y, pk, interval):
    """
    Spectral noise reduction (Wiener filter). The noise profile is taken from the gaps
    between beats, so exactly this recording's background (hiss, whine) is removed, while
    the click, much louder than the background, passes almost unchanged.
    """
    from scipy.signal import stft, istft
    nper, hop = 512, 128
    f, t, Z = stft(y, SR, nperseg=nper, noverlap=nper - hop)
    P = np.abs(Z) ** 2
    frame_times = t
    beat_times = pk / SR
    # frames far from beats = pure noise
    d = np.min(np.abs(frame_times[:, None] - beat_times[None, :]), axis=1)
    noise_frames = d > 0.35 * interval
    Pn = np.median(P[:, noise_frames], axis=1, keepdims=True) * 1.4
    G = np.maximum(1.0 - 2.0 * Pn / (P + 1e-20), 0.03)
    # smooth the gain across frequency to avoid "musical noise"
    k = np.ones(5) / 5
    G = np.apply_along_axis(lambda g: np.convolve(g, k, "same"), 0, G)
    _, out = istft(Z * G, SR, nperseg=nper, noverlap=nper - hop)
    return out[:len(y)]


def cut(y, p, interval):
    """Cuts out a beat: from its start (including the pre-click) to its decay."""
    pre = int(min(0.015, interval * 0.3) * SR)
    post = int(min(0.045, interval * 0.6) * SR)
    seg = y[max(0, p - pre):p + post].copy()
    env = np.convolve(np.abs(seg), np.ones(24) / 24, "same")
    noise = np.median(env[-int(0.006 * SR):]) if len(env) > 300 else 0
    thr = max(env.max() * 0.06, noise * 3)
    above = np.where(env > thr)[0]
    start = max(0, above[0] - int(0.0008 * SR))
    # end: the last point where the envelope is above -40 dB from the peak (only residual noise after it)
    tail = np.where(env > env.max() * 0.01)[0]
    end = tail[-1] + int(0.003 * SR)
    seg = seg[start:min(end, len(seg))]
    fi = int(0.0004 * SR)
    fo = min(int(0.005 * SR), len(seg) // 3)
    seg[:fi] *= np.sin(np.linspace(0, np.pi / 2, fi)) ** 2
    seg[-fo:] *= np.cos(np.linspace(0, np.pi / 2, fo)) ** 2
    return seg


def pick_typical(segs, count):
    """Picks the count beats most similar to the group's "average" beat."""
    L = max(len(s) for s in segs)
    M = np.array([np.pad(s / (np.abs(s).max() + 1e-12), (0, L - len(s))) for s in segs])
    # align by envelope peak
    ref = np.median(M, axis=0)
    scores = []
    for m in M:
        c = np.correlate(np.abs(m), np.abs(ref), "full")
        scores.append(c.max() / (np.linalg.norm(m) * np.linalg.norm(ref) + 1e-12))
    order = np.argsort(scores)[::-1]
    return [segs[i] for i in order[:count]], [scores[i] for i in order[:count]]


def _shift(sig, frac):
    """Shifts a signal by a fractional number of samples (via spectral phase)."""
    n = len(sig)
    f = np.fft.rfftfreq(n)
    return np.fft.irfft(np.fft.rfft(sig) * np.exp(-2j * np.pi * f * frac), n)


def coherent_average(y, beats, interval, count, iterations=3):
    """
    Coherent averaging (like a timegrapher): the movement's beats are almost identical,
    while noise and hum are random relative to them. Beats are aligned to a fraction of
    a sample on their high-frequency part and averaged: the beat stays, noise drops ~sqrt(N) times.
    Returns count variants, each the average of its own non-overlapping group of beats,
    so the movement does not sound like one repeated sample.
    """
    pre = int(min(0.02, interval * 0.3) * SR)
    post = int(min(0.06, interval * 0.6) * SR)
    L = pre + post
    hp = sosfiltfilt(butter(4, 3000, "highpass", fs=SR, output="sos"), y)
    segs, hsegs = [], []
    for p in beats:
        if p - pre - 200 >= 0 and p + post + 200 < len(y):
            segs.append(y[p - pre - 200:p + post + 200])
            hsegs.append(hp[p - pre - 200:p + post + 200])
    segs, hsegs = np.array(segs), np.array(hsegs)
    max_lag = int(0.002 * SR)
    shifts = np.zeros(len(segs))
    template = np.median(hsegs[:, 200:200 + L], axis=0)
    for _ in range(iterations):
        corr = np.zeros(len(segs))
        for i, h in enumerate(hsegs):
            c = np.correlate(h[200 - max_lag:200 + L + max_lag], template, "valid")
            k = int(np.argmax(c))
            # parabolic peak interpolation -> fractional samples
            if 0 < k < len(c) - 1:
                a, b, d = c[k - 1], c[k], c[k + 1]
                frac = 0.5 * (a - d) / (a - 2 * b + d) if (a - 2 * b + d) != 0 else 0.0
            else:
                frac = 0.0
            shifts[i] = k - max_lag + frac
            corr[i] = c[k] / (np.linalg.norm(h[200:200 + L]) * np.linalg.norm(template) + 1e-12)
        aligned_h = np.array([_shift(h, s)[200:200 + L] for h, s in zip(hsegs, shifts)])
        keep = corr >= np.percentile(corr, 40)  # drop the worst 40% (beats with interference)
        template = aligned_h[keep].mean(axis=0)
    aligned = np.array([_shift(s, sh)[200:200 + L] for s, sh in zip(segs, shifts)])
    good = np.where(keep)[0]
    groups = np.array_split(good, count)
    return [aligned[g].mean(axis=0) for g in groups], [len(g) for g in groups]


def post_clean(seg):
    """
    Final cleanup of an averaged beat: the residual noise is stationary, its profile is taken
    from the window tail (no beat there), suppressed with a Wiener filter, then a soft
    expander mutes everything that is not at least ~8 dB above the residual floor.
    """
    from scipy.signal import stft, istft
    nper, hop = 256, 64
    f, t, Z = stft(seg, SR, nperseg=nper, noverlap=nper - hop)
    P = np.abs(Z) ** 2
    tail_frames = t > (len(seg) / SR - 0.035)
    Pn = P[:, tail_frames].mean(axis=1, keepdims=True) * 1.5
    G = np.maximum(1.0 - 2.5 * Pn / (P + 1e-20), 0.02)
    k = np.ones(3) / 3
    G = np.apply_along_axis(lambda g: np.convolve(g, k, "same"), 0, G)
    _, out = istft(Z * G, SR, nperseg=nper, noverlap=nper - hop)
    out = out[:len(seg)]
    env = np.convolve(np.abs(out), np.ones(48) / 48, "same")
    floor = np.median(env[-int(0.03 * SR):]) + 1e-9
    ratio = env / floor
    gain = np.clip((ratio - 1.5) / (6.0 - 1.5), 0.0, 1.0) ** 2
    gain = np.convolve(gain, np.ones(96) / 96, "same")  # no gain "chatter"
    return out * gain


def gate(seg):
    """Trims silence before and after the beat with smooth edges."""
    env = np.convolve(np.abs(seg), np.ones(24) / 24, "same")
    above = np.where(env > env.max() * 0.03)[0]
    start = max(0, above[0] - int(0.0008 * SR))
    # end: the first "sustained silence" after the peak - 4 ms in a row below -40 dB from the peak.
    # Isolated residual noise blips after it are dropped.
    peak = int(np.argmax(env))
    quiet = env < env.max() * 0.01
    run = int(0.004 * SR)
    end = len(seg)
    count = 0
    for i in range(peak, len(seg)):
        count = count + 1 if quiet[i] else 0
        if count >= run:
            end = i - run + int(0.003 * SR)
            break
    seg = seg[start:min(end, len(seg))].copy()
    fi = int(0.0004 * SR)
    fo = min(int(0.005 * SR), len(seg) // 3)
    seg[:fi] *= np.sin(np.linspace(0, np.pi / 2, fi)) ** 2
    seg[-fo:] *= np.cos(np.linspace(0, np.pi / 2, fo)) ** 2
    return seg


def normalize_group(segs):
    win = int(SR * 0.015)
    rms = np.sqrt(np.mean(np.concatenate([s[:win] for s in segs]) ** 2))
    g = TARGET_RMS / rms
    peak = max(np.abs(s).max() for s in segs) * g
    if peak > PEAK_LIMIT:
        g *= PEAK_LIMIT / peak
    return [s * g for s in segs]


def muffle(seg):
    # gentle high cut + slight mid lift: "softer", but the beat stays distinct
    lp = sosfilt(butter(2, 3800, "lowpass", fs=SR, output="sos"), seg)
    mid = sosfilt(butter(2, [1800, 4200], "bandpass", fs=SR, output="sos"), seg)
    return lp + 0.6 * mid


def to_int16(x):
    return np.clip(np.round(x * 32767), -32768, 32767).astype(np.int16)


def render(ticks, tocks, bps, seconds):
    n = int(SR * seconds)
    out = np.zeros(n + SR)
    k = 0
    while k / bps < seconds:
        group = ticks if k % 2 == 0 else tocks
        s = group[(k * 2654435761 >> 8) % len(group)]
        i = int(k / bps * SR)
        out[i:i + len(s)] += s
        k += 1
    return out[:n]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("input")
    ap.add_argument("name")
    ap.add_argument("raw_dir")
    ap.add_argument("--variants", type=int, default=3)
    ap.add_argument("--muffled", default=None, help="name for the soft version")
    ap.add_argument("--preview", default=None)
    ap.add_argument("--average", action="store_true",
                    help="coherent averaging for noisy recordings (needs 100+ beats)")
    a = ap.parse_args()

    x = load(a.input)
    pk, interval = detect_beats(x)
    print(f"beats: {len(pk)}, interval {interval * 1000:.1f} ms = {1 / interval:.2f} beats/s")
    notches = tonal_notches(x, pk, interval)
    print("notches (Hz):", [round(f) for f in notches])
    y = denoise(clean(x, notches), pk, interval)

    # beat number from the first one: gives parity (tick/tock) even if a beat was missed
    idx = np.round((pk - pk[0]) / (interval * SR)).astype(int)

    if a.average:
        # average the signal without Wiener denoising (it may distort the beat), but with high-pass and notches
        yc = clean(x, notches)
        tk, ntk = coherent_average(yc, pk[2:-2][idx[2:-2] % 2 == 0], interval, a.variants)
        tc, ntc = coherent_average(yc, pk[2:-2][idx[2:-2] % 2 == 1], interval, a.variants)
        print("averaged beats per variant: tick", ntk, "tock", ntc)
        ticks = [gate(post_clean(s)) for s in tk]
        tocks = [gate(post_clean(s)) for s in tc]
        write_outputs(a, ticks, tocks, interval)
        return
    noise_rms = np.sqrt(np.mean(np.concatenate(
        [y[p + int(0.45 * interval * SR):p + int(0.55 * interval * SR)] for p in pk[2:-2]]) ** 2))
    groups = {0: [], 1: []}
    for p, k in zip(pk[2:-2], idx[2:-2]):
        seg = cut(y, p, interval)
        if np.abs(seg).max() / (noise_rms + 1e-12) > 20:  # clean beats only
            groups[k % 2].append(seg)
    print("clean beats: tick", len(groups[0]), "tock", len(groups[1]))

    ticks, st = pick_typical(groups[0], a.variants)
    tocks, so = pick_typical(groups[1], a.variants)
    print("similarity tick", np.round(st, 3), "tock", np.round(so, 3))
    write_outputs(a, ticks, tocks, interval)


def write_outputs(a, ticks, tocks, interval):
    allv = normalize_group(ticks + tocks)
    ticks, tocks = allv[:a.variants], allv[a.variants:]

    os.makedirs(a.raw_dir, exist_ok=True)
    outs = [(a.name, ticks, tocks)]
    if a.muffled:
        m = normalize_group([muffle(s) for s in ticks + tocks])
        outs.append((a.muffled, m[:a.variants], m[a.variants:]))
    for name, tk, tc in outs:
        for i, (s1, s2) in enumerate(zip(tk, tc), 1):
            wavfile.write(os.path.join(a.raw_dir, f"tick_{name}_a{i}.wav"), SR, to_int16(s1))
            wavfile.write(os.path.join(a.raw_dir, f"tick_{name}_b{i}.wav"), SR, to_int16(s2))
        print(name, "lengths ms:", [round(len(s) / SR * 1000) for s in tk + tc])
        if a.preview:
            os.makedirs(a.preview, exist_ok=True)
            bps = round(1 / interval)
            gap = np.zeros(int(SR * 0.6))
            pv = np.concatenate([render(tk, tc, bps, 5.0), gap, render(tk, tc, 8, 4.0), gap, render(tk, tc, 1, 4.0)])
            wavfile.write(os.path.join(a.preview, f"preview_{name}.wav"), SR, to_int16(pv))


if __name__ == "__main__":
    main()
