#!/usr/bin/env python3
"""Generate deterministic synthetic audio fixtures for Qiny demo and device tests.

The 16-bit source PCM is pure math (no external/commercial audio). Compressed fixtures are
encoded from that exact PCM with ffmpeg, so lossless decoders can be compared bit-for-bit.
"""
import math
import pathlib
import shutil
import struct
import subprocess
import sys
import wave

ROOT = pathlib.Path(__file__).resolve().parent.parent
SR = 48000
SECONDS = 3
FRAMES = SR * SECONDS


def synth_stereo_s16() -> bytes:
    out = bytearray()
    notes = [261.63, 329.63, 392.0, 523.25]  # C4 E4 G4 C5 arpeggio bed
    for i in range(FRAMES):
        t = i / SR
        left = 0.0
        right = 0.0
        for idx, freq in enumerate(notes):
            step = int((t * 4 + idx * 0.5)) % 4
            if step != idx:
                continue
            env = min(1.0, (t % 0.25) / 0.01) * math.exp(-2.0 * ((t * 4 + idx * 0.5) % 1.0))
            left += 0.18 * env * math.sin(2 * math.pi * freq * t)
            right += 0.18 * env * math.sin(2 * math.pi * (freq * 1.002) * t + 0.3)
        # Gentle low pad so position/seek tests have energy everywhere
        left += 0.08 * math.sin(2 * math.pi * 130.81 * t)
        right += 0.08 * math.sin(2 * math.pi * 130.81 * t)
        l = max(-32768, min(32767, int(round(left * 32767))))
        r = max(-32768, min(32767, int(round(right * 32767))))
        out += struct.pack("<hh", l, r)
    return bytes(out)


def find_ffmpeg() -> str:
    exe = shutil.which("ffmpeg")
    if exe:
        return exe
    import os
    local = pathlib.Path(os.environ.get("LOCALAPPDATA", "")) / "Microsoft/WinGet/Packages"
    found = list(local.glob("**/ffmpeg.exe"))
    if found:
        return str(found[0])
    raise SystemExit("ffmpeg not found; pass ffmpeg on PATH to regenerate fixtures")


def main():
    ff = find_ffmpeg()
    pcm = synth_stereo_s16()
    tmp = ROOT / "tools/.fixture-tmp"
    tmp.mkdir(parents=True, exist_ok=True)
    wav16 = tmp / "ref16.wav"
    with wave.open(str(wav16), "wb") as w:
        w.setnchannels(2)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm)
    (tmp / "ref16.pcm").write_bytes(pcm)

    def run(args):
        subprocess.run([ff, "-y", "-hide_banner", "-loglevel", "error", *args], check=True)

    # App demo assets
    demo = ROOT / "app/src/main/assets/audio"
    demo.mkdir(parents=True, exist_ok=True)
    run(["-i", str(wav16), "-c:a", "flac", "-compression_level", "5", str(demo / "chime_16.flac")])
    run(["-i", str(wav16), "-c:a", "alac", str(demo / "chime_alac16.m4a")])
    run(["-i", str(wav16), "-af", "volume=0.9", "-c:a", "pcm_s24le", str(demo / "chime_24.wav")])
    run(["-i", str(wav16), "-c:a", "libmp3lame", "-b:a", "192k", str(demo / "chime_mp3.mp3")])

    # Device test assets (same lossless sources, bit-exact expectation)
    at = ROOT / "qiny-player/src/androidTest/assets/audio"
    at.mkdir(parents=True, exist_ok=True)
    shutil.copy2(demo / "chime_16.flac", at / "chime_16.flac")
    shutil.copy2(demo / "chime_alac16.m4a", at / "chime_alac16.m4a")
    run(["-i", str(wav16), "-c:a", "pcm_s16le", str(at / "chime_16.wav")])
    shutil.copy2(demo / "chime_mp3.mp3", at / "chime_mp3.mp3")

    # Reference PCM for lossless equivalence checks on device
    shutil.copy2(wav16, at / "chime_ref16.wav")
    shutil.rmtree(tmp)
    print("Generated synthetic Qiny fixtures in", demo, "and", at)


if __name__ == "__main__":
    main()
