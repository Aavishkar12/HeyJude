"""PC copy of voice/PersonalWake.kt, for tuning the personal wake word on recordings pulled from the phone.

  adb exec-out run-as com.personal.assistant tar c files/wake > wake.tar   (word_N.wav, other.wav)
  python wake_tune.py <dir with word_*.wav and other.wav> [extra test wavs...]
Keep the maths identical to the Kotlin file.
"""
import sys, glob, os, wave
import numpy as np

SR, WIN, HOP, NFFT, MELS, COEFFS = 16000, 400, 160, 512, 26, 12

def _mel_bank():
    mel = lambda f: 2595 * np.log10(1 + f / 700)
    hz = lambda m: 700 * (10 ** (m / 2595) - 1)
    lo, hi = mel(60.0), mel(7000.0)
    pts = hz(lo + (hi - lo) * np.arange(MELS + 2) / (MELS + 1)) * NFFT / SR
    k = np.arange(NFFT // 2 + 1)
    bank = np.zeros((MELS, len(k)), np.float32)
    for m in range(MELS):
        l, c, r = pts[m], pts[m + 1], pts[m + 2]
        up = (k > l) & (k <= c); dn = (k > c) & (k < r)
        bank[m, up] = (k[up] - l) / (c - l); bank[m, dn] = (r - k[dn]) / (r - c)
    return bank
BANK = _mel_bank()
WINDOW = 0.54 - 0.46 * np.cos(2 * np.pi * np.arange(WIN) / (WIN - 1))
DCT = np.cos(np.pi * (np.arange(COEFFS)[:, None] + 1) * (np.arange(MELS)[None, :] + 0.5) / MELS)

def mfcc(audio):
    e = np.empty_like(audio); e[0] = audio[0]; e[1:] = audio[1:] - 0.97 * audio[:-1]
    n = 1 + (len(e) - WIN) // HOP if len(e) >= WIN else 0
    if n == 0: return np.zeros((0, COEFFS)), np.zeros(0)
    fr = np.stack([e[i * HOP:i * HOP + WIN] for i in range(n)])
    energy = 10 * np.log10((fr ** 2).mean(1) + 1e-10)
    spec = np.abs(np.fft.rfft(fr * WINDOW, NFFT)) ** 2
    return np.log(spec @ BANK.T + 1e-8) @ DCT.T, energy

def trim_to_word(clip):
    c, en = mfcc(clip)
    if len(en) < 10: return None
    s = np.sort(en); floor, peak = s[len(s) // 10], s[-1]
    if peak - floor < 12: return None
    gate = max(floor + 10, peak - 30)
    idx = np.where(en > gate)[0]; first, last = idx[0], idx[-1]
    if not (12 <= last - first + 1 <= 110): return None
    return clip[max(0, (first - 4) * HOP):min(len(clip), (last + 4) * HOP + WIN)]

def dtw_best(t, x, first_end):
    tn = t / np.maximum(np.linalg.norm(t, axis=1, keepdims=True), 1e-9)
    xn = x / np.maximum(np.linalg.norm(x, axis=1, keepdims=True), 1e-9)
    d = 1 - tn @ xn.T
    m, n = d.shape; inf = 1e30
    acc = np.full((m, n), inf); acc[0] = d[0]
    for i in range(1, m):
        for j in range(1, n):
            b = acc[i - 1, j - 1]
            if j >= 2: b = min(b, acc[i - 1, j - 2])
            if i >= 2: b = min(b, acc[i - 2, j - 1] + d[i - 1, j])
            acc[i, j] = d[i, j] + b
    return acc[m - 1, first_end:].min() / m

def scan(temps, audio, step=5):
    """Score over time, like Detector.accept (every 5 frames, energy gate). Returns list of (sec, score)."""
    c, en = mfcc(audio)
    max_frames = max(len(t) for t in temps) * 2 + 10
    noise, out = -60.0, []
    for f in range(len(en)):
        noise = 0.9 * noise + 0.1 * en[f] if en[f] < noise else noise + 0.01
        if (f + 1) % step or f + 1 < 12: continue
        lo = max(0, f + 1 - max_frames); x = c[lo:f + 1]; n = len(x)
        if en[max(lo, f + 1 - 60):f + 1].max() < noise + 10: continue
        s = sorted(dtw_best(t, x, max(0, n - step)) for t in temps)
        out.append(((f + 1) * HOP / SR, (s[0] + s[1]) / 2 if len(s) > 1 else s[0]))
    return out

def read(p):
    w = wave.open(p); return np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(np.float32) / 32768

if __name__ == "__main__":
    d = sys.argv[1]
    words = [trim_to_word(read(p)) for p in sorted(glob.glob(os.path.join(d, "word_*.wav")))]
    words = [w for w in words if w is not None]
    temps = [mfcc(w)[0] for w in words]
    pad = np.zeros(SR // 4, np.float32)
    pos = sorted(min(s for _, s in scan(temps[:k] + temps[k + 1:], np.concatenate([pad, words[k], pad]))) for k in range(len(words)))
    print("pos (leave-one-out):", " ".join(f"{p:.3f}" for p in pos))
    other = os.path.join(d, "other.wav")
    if os.path.exists(other):
        neg = min(s for _, s in scan(temps, read(other)))
        hi = pos[len(pos) * 3 // 4]
        thr = hi + 0.55 * (neg - hi) if neg > hi else (pos[len(pos) // 2] + neg) / 2
        print(f"neg min: {neg:.3f}   threshold: {thr:.3f}")
    for p in sys.argv[2:]:
        sc = scan(temps, read(p))
        print(os.path.basename(p), " ".join(f"{t:.1f}s:{s:.2f}" for t, s in sc if s < 0.5))
