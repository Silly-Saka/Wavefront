"""
Measures a recording of the game's sound, made by the "Listening test" workflow.

The game is recorded while it rains: standing still, walking and sprinting, first with the
rain left to vanilla Minecraft and then with Wavefront working on it. Each part of the test
is marked in a file of markers. For each part this prints:

  level     how loud it is on average (dB below full scale)
  wobble    how much the loudness jumps from one 50 ms moment to the next (dB, typical)
  dips      how many times the sound fell more than 10 dB below the part's usual level,
            for at least 100 ms: the "gaps of low or no sound"
  clicks    sudden jumps in the waveform itself, per second: the "static"
  flutter   how strongly the loudness goes up and down 3 to 7 times a second (the mod
            looks at each playing sound 5 times a second), compared with the rest

It also draws a picture of each part: the loudness over time, and a spectrogram.

Usage: python3 analyse.py recording.wav markers.txt out-folder
"""
import struct
import sys
from pathlib import Path

import numpy as np


def read_wav(path):
    data = Path(path).read_bytes()
    if data[:4] != b"RIFF" or data[8:12] != b"WAVE":
        raise ValueError("not a WAV file")
    at = 12
    fmt = None
    while at + 8 <= len(data):
        kind = data[at:at + 4]
        size = struct.unpack("<I", data[at + 4:at + 8])[0]
        body = at + 8
        if kind == b"fmt ":
            tag, channels, rate, _, _, bits = struct.unpack("<HHIIHH", data[body:body + 16])
            if tag == 0xFFFE:  # "extensible": the real kind is in the sub-format
                tag = struct.unpack("<H", data[body + 24:body + 26])[0]
            fmt = (tag, channels, rate, bits)
        elif kind == b"data":
            # The writer only fills the size in when the game closes cleanly; read to the end if not.
            end = len(data) if size in (0, 0xFFFFFFFF) or body + size > len(data) else body + size
            raw = data[body:end]
            break
        at = body + size + (size & 1)
    else:
        raise ValueError("no sound in the file")
    tag, channels, rate, bits = fmt
    if tag == 3 and bits == 32:
        samples = np.frombuffer(raw[:len(raw) // 4 * 4], dtype="<f4").astype(np.float64)
    elif tag == 1 and bits == 16:
        samples = np.frombuffer(raw[:len(raw) // 2 * 2], dtype="<i2").astype(np.float64) / 32768.0
    elif tag == 1 and bits == 8:
        samples = (np.frombuffer(raw, dtype=np.uint8).astype(np.float64) - 128.0) / 128.0
    else:
        raise ValueError(f"unknown kind of WAV: format {tag}, {bits} bits")
    frames = len(samples) // channels
    print(f"sample format: {'float' if tag == 3 else 'whole numbers'}, {bits} bits")
    return samples[:frames * channels].reshape(frames, channels), rate


def read_markers(path):
    """Each line: seconds-into-the-recording, then the name of the part that starts there.
    A part ends where the next begins. A name starting with '-' only ends the one before."""
    marks = []
    for line in Path(path).read_text().splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        at, name = line.split(None, 1)
        marks.append((float(at), name))
    parts = []
    for i, (at, name) in enumerate(marks):
        if name.startswith("-"):
            continue
        end = marks[i + 1][0] if i + 1 < len(marks) else None
        parts.append((name, at, end))
    return parts


def db(x):
    return 20.0 * np.log10(np.maximum(x, 1e-9))


def measure(mono, rate):
    hop = int(rate * 0.010)  # 10 ms
    n = len(mono) // hop
    if n < 20:
        return None
    blocks = mono[:n * hop].reshape(n, hop)
    rms10 = np.sqrt(np.mean(blocks ** 2, axis=1))
    # 50 ms loudness, in steps of 10 ms
    k = 5
    rms50 = np.sqrt(np.convolve(rms10 ** 2, np.ones(k) / k, mode="valid"))
    level = db(rms50)
    usual = np.median(level)
    # wobble: typical size of the change from one 50 ms moment to the next
    step = np.abs(level[k:] - level[:-k])
    wobble = float(np.median(step))
    # dips: stretches of at least 100 ms more than 10 dB below the usual level
    low = level < usual - 10.0
    dips, run = 0, 0
    for is_low in low:
        run = run + 1 if is_low else 0
        if run == 10:
            dips += 1
    # clicks: a sample-to-sample jump far bigger than the jumps around it
    diff = np.abs(np.diff(mono))
    win = int(rate * 0.005)
    m = len(diff) // win
    peak = diff[:m * win].reshape(m, win).max(axis=1)
    typical = np.median(diff[:m * win].reshape(m, win), axis=1) + 1e-9
    local = np.convolve(typical, np.ones(21) / 21, mode="same")
    is_click = (peak > 9 * local) & (peak > 0.01)
    clicks = int(np.sum(is_click))
    click_times = (np.nonzero(is_click)[0] * win + np.argmax(diff[:m * win].reshape(m, win), axis=1)[is_click]) / rate
    seconds = len(mono) / rate
    # flutter: how much of the loudness's movement is at 3 to 7 times a second
    env = rms10 - np.mean(rms10)
    spec = np.abs(np.fft.rfft(env * np.hanning(len(env)))) ** 2
    freqs = np.fft.rfftfreq(len(env), d=0.010)
    band = (freqs >= 3) & (freqs <= 7)
    rest = (freqs >= 0.5) & (freqs <= 20) & ~band
    flutter = float(np.mean(spec[band]) / max(np.mean(spec[rest]), 1e-12)) if band.any() and rest.any() else 0.0
    return {
        "seconds": seconds,
        "level": float(usual),
        "wobble": wobble,
        "dips": dips,
        "clicks_per_s": clicks / seconds,
        "click_times": click_times,
        "flutter": flutter,
        "rms10": rms10,
    }


def main():
    wav, markers, out = sys.argv[1], sys.argv[2], Path(sys.argv[3])
    out.mkdir(parents=True, exist_ok=True)
    audio, rate = read_wav(wav)
    print(f"recording: {audio.shape[0] / rate:.1f} s, {audio.shape[1]} channel(s), {rate} samples a second")
    parts = read_markers(markers)
    try:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
    except Exception:
        plt = None
    rows = []
    print(f"{'part':34s} {'secs':>5s} {'level':>7s} {'wobble':>7s} {'dips':>5s} {'clicks/s':>9s} {'flutter':>8s} {'peak':>6s} {'clip/s':>7s} {'L-R':>5s} {'L-R95':>6s}")
    for name, start, end in parts:
        a = int(start * rate)
        b = audio.shape[0] if end is None else int(end * rate)
        # leave the first half second of each part out: the change of part itself is not measured
        a = min(b, a + rate // 2)
        chunk = audio[a:b]
        if len(chunk) < rate:
            print(f"{name:34s} too short")
            continue
        mono = chunk.mean(axis=1)
        m = measure(mono, rate)
        if m is None:
            continue
        rows.append((name, m))
        # peak: the loudest sample (dB of full scale; above 0 is clipped on a real sound card);
        # clip/s: stretches at or over full scale per second; L-R: typical and 95th-percentile
        # loudness difference between left and right over 100 ms (dB).
        peak = float(np.max(np.abs(chunk)))
        over = np.abs(chunk).max(axis=1) >= 0.999
        clips = int(np.sum(over[1:] & ~over[:-1])) if len(over) > 1 else 0
        hop = rate // 10
        nwin = len(chunk) // hop
        lr = []
        for w in range(nwin):
            seg = chunk[w * hop:(w + 1) * hop]
            l, r = np.sqrt(np.mean(seg[:, 0] ** 2)), np.sqrt(np.mean(seg[:, -1] ** 2))
            if max(l, r) > 10 ** (-70 / 20):
                lr.append(abs(db(l) - db(r)))
        lr_typ = float(np.median(lr)) if lr else 0.0
        lr_95 = float(np.percentile(lr, 95)) if lr else 0.0
        m.update(peak=db(peak), clips=clips / m["seconds"], lr=lr_typ, lr95=lr_95)
        print(f"{name:34s} {m['seconds']:5.1f} {m['level']:7.1f} {m['wobble']:7.2f} {m['dips']:5d} {m['clicks_per_s']:9.2f} {m['flutter']:8.2f} {m['peak']:6.1f} {m['clips']:7.2f} {lr_typ:5.1f} {lr_95:6.1f}")
        if plt is not None:
            fig, axes = plt.subplots(2, 1, figsize=(12, 6), sharex=True)
            t = np.arange(len(m["rms10"])) * 0.010
            axes[0].plot(t, db(m["rms10"]), linewidth=0.7)
            axes[0].set_ylabel("loudness (dB)")
            axes[0].set_title(name)
            axes[0].set_ylim(-90, 0)
            axes[1].specgram(mono, NFFT=1024, Fs=rate, noverlap=768, cmap="magma", vmin=-140, vmax=-40)
            axes[1].set_ylabel("Hz")
            axes[1].set_xlabel("seconds")
            fig.tight_layout()
            safe = "".join(ch if ch.isalnum() or ch in "-_" else "-" for ch in name)
            fig.savefig(out / f"{safe}.png", dpi=80)
            plt.close(fig)
    # The loudness of the first six seconds of each part as a line of text, 50 ms a letter,
    # relative to that part's usual level: '@' is 15 dB or more above it, ' ' 15 dB or more below.
    print()
    print("loudness, 50 ms a letter ('-' is the part's usual level; ' ' far below, '@' far above)")
    shades = " .,:-=+*#@"
    for name, m in rows:
        level = db(m["rms10"])
        usual = np.median(level)
        five = level[: (len(level) // 5) * 5].reshape(-1, 5).mean(axis=1)[:120]
        line = "".join(shades[int(np.clip((v - usual + 15) / 30 * (len(shades) - 1) + 0.5, 0, len(shades) - 1))] for v in five)
        print(f"{name:28s} |{line}|")
    # Rhythm: in the parts with a note block, the notes are played every 0.4 s exactly. How evenly
    # do they come out? (Onsets: a jump of 8 dB or more over the quietest of the 100 ms before.)
    note_rows = [(n, m) for n, m in rows if "notes" in n and "settle" not in n]
    if note_rows:
        print()
        print("note block rhythm (played every 400 ms): spacing of the notes as heard")
        print(f"{'part':34s} {'notes':>5s} {'median':>7s} {'spread':>7s} {'off>50ms':>9s} {'worst':>6s}")
        for name, m in note_rows:
            lv = db(m["rms10"])
            onsets = []
            for i in range(10, len(lv)):
                if lv[i] - lv[i - 10:i].min() > 8 and lv[i] >= lv[max(0, i - 2):i + 3].max() - 0.01:
                    if not onsets or i - onsets[-1] >= 20:
                        onsets.append(i)
            gaps = np.diff(onsets) * 10.0
            if len(gaps) < 3:
                print(f"{name:34s} {len(onsets):5d}   too few")
                continue
            off = np.abs(gaps - 400.0)
            print(f"{name:34s} {len(onsets):5d} {np.median(gaps):7.0f} {np.std(gaps):7.0f} {np.mean(off > 50) * 100:8.0f}% {off.max():6.0f}")

    # Are the clicks tied to the game's ticks? Playing sounds are changed once a tick, and the
    # audio library takes the changes in at its next update, so clicks caused by those changes
    # come soon after a tick. Without that, they fall anywhere in the 50 ms between ticks.
    ticks_file = Path(markers).with_name("ticks.txt")
    if ticks_file.exists():
        tick_times = np.array([float(x) for x in ticks_file.read_text().split()])
        if len(tick_times) > 10:
            print()
            print("when clicks come, counted from the game tick before them (5 ms a column, 0 to 50 ms)")
            totals = {}
            for name, m in rows:
                start = next(st for nm, st, en in parts if nm == name) + 0.5
                when = m["click_times"] + start
                idx = np.searchsorted(tick_times, when) - 1
                ok = idx >= 0
                since = (when[ok] - tick_times[idx[ok]]) * 1000.0
                since = since[since < 50]
                hist = np.histogram(since, bins=10, range=(0, 50))[0]
                who = "vanilla" if name.startswith("vanilla") else "wavefront"
                totals[who] = totals.get(who, np.zeros(10)) + hist
                print(f"{name:34s} " + " ".join(f"{h:3d}" for h in hist))
            for who, hist in totals.items():
                share = hist[:4].sum() / max(1, hist.sum())
                print(f"{'all ' + who:34s} " + " ".join(f"{int(h):3d}" for h in hist) + f"   first 20 ms: {share * 100:.0f}% (40% if not tied to ticks)")
    # The same numbers in a file, for comparing runs.
    with open(out / "measured.tsv", "w") as f:
        f.write("part\tseconds\tlevel_db\twobble_db\tdips\tclicks_per_s\tflutter\n")
        for name, m in rows:
            f.write(f"{name}\t{m['seconds']:.1f}\t{m['level']:.1f}\t{m['wobble']:.2f}\t{m['dips']}\t{m['clicks_per_s']:.2f}\t{m['flutter']:.2f}\n")


if __name__ == "__main__":
    main()
