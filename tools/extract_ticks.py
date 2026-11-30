"""
Нарезка ударов из записи настоящих часов для TickWatch.

Что делает:
  1. Находит все удары и определяет ритм (ударов в секунду).
  2. Убирает фон: ФВЧ (гул, низкий шум) + автоматические режекторные фильтры
     на тональный писк (ищет пики в спектре пауз между ударами).
  3. Делит удары на "тик" и "так" (чётные/нечётные) и для каждой группы выбирает
     N самых типичных (максимальная корреляция со средним ударом группы).
     Несколько вариантов нужны, чтобы ход звучал живо, а не как один и тот же семпл.
  4. Обрезает тишину до/после удара с плавными краями, выравнивает громкость.
  5. Опционально делает "глухую" версию (мягкий срез верхов).

Запуск:
  python3 extract_ticks.py <запись.wav|mp3> <имя> <res_raw_dir> [--variants 3] [--muffled имя2] [--preview dir]
Для mp3 нужен ffmpeg в PATH.
"""
import argparse
import os
import subprocess
import tempfile

import numpy as np
from scipy.io import wavfile
from scipy.signal import butter, find_peaks, iirnotch, sosfilt, filtfilt, sosfiltfilt

SR = 48000
TARGET_RMS = 0.12   # как у синтезированных звуков (gen_sounds.py)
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
    """Ищет тональные помехи в паузах между ударами."""
    n = 4096
    gaps = []
    for p in pk[2:-2]:
        a = p + int(0.45 * interval * SR)
        if a + n // 4 < len(x):
            gaps.append(x[a:a + n // 4])
    spec = np.mean([np.abs(np.fft.rfft(g * np.hanning(len(g)), n)) for g in gaps], axis=0)
    f = np.fft.rfftfreq(n, 1 / SR)
    db = 20 * np.log10(spec + 1e-12)
    # локальная медиана как "фон" спектра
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
    Спектральное шумоподавление (фильтр Винера). Профиль шума берётся из пауз между
    ударами, поэтому подавляется именно фон этой записи (шипение, писк), а щелчок,
    который намного громче фона, проходит почти без изменений.
    """
    from scipy.signal import stft, istft
    nper, hop = 512, 128
    f, t, Z = stft(y, SR, nperseg=nper, noverlap=nper - hop)
    P = np.abs(Z) ** 2
    frame_times = t
    beat_times = pk / SR
    # кадры, далёкие от ударов = чистый шум
    d = np.min(np.abs(frame_times[:, None] - beat_times[None, :]), axis=1)
    noise_frames = d > 0.35 * interval
    Pn = np.median(P[:, noise_frames], axis=1, keepdims=True) * 1.4
    G = np.maximum(1.0 - 2.0 * Pn / (P + 1e-20), 0.03)
    # сглаживание усиления по частоте, чтобы не было "музыкального шума"
    k = np.ones(5) / 5
    G = np.apply_along_axis(lambda g: np.convolve(g, k, "same"), 0, G)
    _, out = istft(Z * G, SR, nperseg=nper, noverlap=nper - hop)
    return out[:len(y)]


def cut(y, p, interval):
    """Вырезает удар: от начала (с учётом предщелчка) до затухания."""
    pre = int(min(0.015, interval * 0.3) * SR)
    post = int(min(0.045, interval * 0.6) * SR)
    seg = y[max(0, p - pre):p + post].copy()
    env = np.convolve(np.abs(seg), np.ones(24) / 24, "same")
    noise = np.median(env[-int(0.006 * SR):]) if len(env) > 300 else 0
    thr = max(env.max() * 0.06, noise * 3)
    above = np.where(env > thr)[0]
    start = max(0, above[0] - int(0.0008 * SR))
    # конец: последнее место, где огибающая выше -40 дБ от пика (дальше только остаток фона)
    tail = np.where(env > env.max() * 0.01)[0]
    end = tail[-1] + int(0.003 * SR)
    seg = seg[start:min(end, len(seg))]
    fi = int(0.0004 * SR)
    fo = min(int(0.005 * SR), len(seg) // 3)
    seg[:fi] *= np.sin(np.linspace(0, np.pi / 2, fi)) ** 2
    seg[-fo:] *= np.cos(np.linspace(0, np.pi / 2, fo)) ** 2
    return seg


def pick_typical(segs, count):
    """Выбирает count ударов, наиболее похожих на "средний" удар группы."""
    L = max(len(s) for s in segs)
    M = np.array([np.pad(s / (np.abs(s).max() + 1e-12), (0, L - len(s))) for s in segs])
    # выравнивание по пику огибающей
    ref = np.median(M, axis=0)
    scores = []
    for m in M:
        c = np.correlate(np.abs(m), np.abs(ref), "full")
        scores.append(c.max() / (np.linalg.norm(m) * np.linalg.norm(ref) + 1e-12))
    order = np.argsort(scores)[::-1]
    return [segs[i] for i in order[:count]], [scores[i] for i in order[:count]]


def normalize_group(segs):
    win = int(SR * 0.015)
    rms = np.sqrt(np.mean(np.concatenate([s[:win] for s in segs]) ** 2))
    g = TARGET_RMS / rms
    peak = max(np.abs(s).max() for s in segs) * g
    if peak > PEAK_LIMIT:
        g *= PEAK_LIMIT / peak
    return [s * g for s in segs]


def muffle(seg):
    # мягкий срез верхов + небольшой подъём середины: "глуше", но удар остаётся различимым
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
    ap.add_argument("--muffled", default=None, help="имя для глухой версии")
    ap.add_argument("--preview", default=None)
    a = ap.parse_args()

    x = load(a.input)
    pk, interval = detect_beats(x)
    print(f"beats: {len(pk)}, interval {interval * 1000:.1f} ms = {1 / interval:.2f} beats/s")
    notches = tonal_notches(x, pk, interval)
    print("notches (Hz):", [round(f) for f in notches])
    y = denoise(clean(x, notches), pk, interval)

    # номер удара от первого: даёт чётность (тик/так) даже если какой-то удар не распознан
    idx = np.round((pk - pk[0]) / (interval * SR)).astype(int)
    noise_rms = np.sqrt(np.mean(np.concatenate(
        [y[p + int(0.45 * interval * SR):p + int(0.55 * interval * SR)] for p in pk[2:-2]]) ** 2))
    groups = {0: [], 1: []}
    for p, k in zip(pk[2:-2], idx[2:-2]):
        seg = cut(y, p, interval)
        if np.abs(seg).max() / (noise_rms + 1e-12) > 20:  # только чистые удары
            groups[k % 2].append(seg)
    print("clean beats: tick", len(groups[0]), "tock", len(groups[1]))

    ticks, st = pick_typical(groups[0], a.variants)
    tocks, so = pick_typical(groups[1], a.variants)
    print("similarity tick", np.round(st, 3), "tock", np.round(so, 3))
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
