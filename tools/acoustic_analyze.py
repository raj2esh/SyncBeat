#!/usr/bin/env python3
"""Measure relative acoustic timing of two devices from one microphone recording.
Device A (laptop) emits 1.6 kHz bursts, device B (phone) emits 2.6 kHz bursts, both every 500 ms, nominally simultaneous.
Burst envelopes are Hann^2 shaped, so the envelope PEAK is the burst centre for both tones; dt = peak(B) - peak(A) is unbiased.
Reports dt per beat (ms): positive = B (phone) is later than A (laptop).  Usage: acoustic_analyze.py rec.wav [skip_s] [out.csv]"""
import sys, wave, numpy as np
from scipy import signal
def load(p):
    w = wave.open(p); sr = w.getframerate(); n = w.getnframes(); ch = w.getnchannels()
    x = np.frombuffer(w.readframes(n), dtype=np.int16).astype(np.float64)
    if ch > 1: x = x.reshape(-1, ch).mean(axis=1)
    return x / 32768.0, sr
def env(x, sr, lo, hi, smooth_ms=2.0):
    sos = signal.butter(4, [lo, hi], btype='band', fs=sr, output='sos'); y = signal.sosfiltfilt(sos, x)
    e = np.abs(signal.hilbert(y)); k = max(1, int(sr * smooth_ms / 1000)); return np.convolve(e, np.hanning(2 * k + 1) / np.hanning(2 * k + 1).sum(), mode='same')
def refine(e, i, sr):  # parabolic peak interpolation, seconds
    a, b, c = e[i - 1], e[i], e[i + 1]; d = (a - 2 * b + c); off = 0.5 * (a - c) / d if d != 0 else 0.0
    return (i + off) / sr
def peaks(e, sr, min_gap=0.4, rel=0.4):
    thr = np.percentile(e, 99.5) * rel; out = []
    cand = signal.find_peaks(e, height=thr, distance=int(min_gap * sr))[0]
    return [(refine(e, int(i), sr), e[i]) for i in cand if 1 <= i < len(e) - 1]
SNR = float(__import__("os").environ.get("SNR", "3")); QMIN = float(__import__("os").environ.get("QMIN", "6"))
x, sr = load(sys.argv[1]); skip = float(sys.argv[2]) if len(sys.argv) > 2 else 0
eA = env(x, sr, 1450, 1750); eB = env(x, sr, 2450, 2750)
noiseA = np.median(eA); noiseB = np.median(eB)
b = [(t, p) for t, p in peaks(eB, sr) if t >= skip]; a_all = peaks(eA, sr, rel=0.25)
print(f"recording {len(x)/sr:.1f}s sr={sr} clipping={np.mean(np.abs(x) > 0.98)*100:.3f}%  B(2.6k)={len(b)} bursts median level {np.median([p for _, p in b]):.3f} (noise {noiseB:.4f})   A(1.6k) candidates={len(a_all)} noise floor {noiseA:.4f}")
pairs = []
# Per beat: cross-correlate the (weak) laptop envelope with the (clean) phone burst shape inside +-90 ms; lag of the best match = dt.
half = int(0.012 * sr)
for tb, pb in b:
    ib = int(tb * sr); tmpl = eB[ib - half: ib + half]
    if len(tmpl) < 2 * half: continue
    tmpl = tmpl / tmpl.max(); win = int(float(__import__("os").environ.get("WIN", "0.09")) * sr)
    seg = eA[ib - win - half: ib + win + half]
    if len(seg) < 2 * (win + half): continue
    seg0 = seg - np.median(seg)
    cc = signal.correlate(seg0, tmpl - tmpl.mean(), mode='valid')
    k = int(np.argmax(cc)); lag = k - win                       # A burst centre = tb + lag/sr
    pk = cc[k]; q = pk / (np.median(np.abs(cc - np.median(cc))) * 1.4826 + 1e-12)
    if q < QMIN or seg0.max() < SNR * noiseA * 0.3: continue
    pairs.append((tb, -lag / sr * 1000, seg.max(), q))   # dt = tB - tA = -(lag)
if len(pairs) < 8: print("NOT ENOUGH PAIRED BURSTS:", len(pairs), "- laptop tone too weak or absent; raise laptop volume / move devices closer to the mic"); sys.exit(2)
t = np.array([p[0] for p in pairs]); d = np.array([p[1] for p in pairs])
# robust: drop pairs further than 3.5 MAD from the median (occasional room reflections / mis-detections)
med = np.median(d); mad = max(np.median(abs(d - med)), 0.3); keep = abs(d - med) <= 3.5 * 1.4826 * mad
print(f"paired beats: {len(d)} (kept {keep.sum()})   dt(B-A) ms: median={np.median(d[keep]):+.2f} mean={d[keep].mean():+.2f} std={d[keep].std():.2f} min={d[keep].min():+.1f} max={d[keep].max():+.1f}")
print(f"|dt - median|: p50={np.percentile(abs(d[keep]-np.median(d[keep])),50):.2f}  p95={np.percentile(abs(d[keep]-np.median(d[keep])),95):.2f} ms   (jitter around the constant offset)")
n = keep.sum(); dk = d[keep]; tk = t[keep]; third = max(1, n // 3)
for i, nm in enumerate(["first third", "middle third", "last third"]): s = dk[i*third:(i+1)*third]; print(f"  {nm}: median {np.median(s):+.2f} ms  std {s.std():.2f}")
if n > 10: print(f"trend: {np.polyfit(tk - tk[0], dk, 1)[0]:+.3f} ms/s over {tk[-1]-tk[0]:.0f} s")
np.savetxt(sys.argv[3] if len(sys.argv) > 3 else "/tmp/sb/acoustic_pairs.csv", np.c_[t, d], delimiter=",", header="t_s,dt_ms")
