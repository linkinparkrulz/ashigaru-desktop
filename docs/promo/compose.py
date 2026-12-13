#!/usr/bin/env python3
"""Turns the raw footage that record.sh made into a finished 1080p video: a title card, the app on a dark stage with its captions
burned in underneath, and an end card.

    python3 docs/promo/compose.py swaps|overview|mix [folder, default build/promo]

Reads <video>-raw.mkv and <video>-cues.tsv from the folder and writes <video>.mp4 there. The cues are written by PromoDriver:
  caption <from ms> <to ms> <text>   a caption under the app
  cut     <from ms> <to ms> <why>    a stretch left out (a wait)
  speed   <from ms> <to ms> <factor> a stretch played faster (typing)
"""
import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
FONTS = ROOT / "src/main/resources/font"
LOGO = ROOT / "src/main/resources/image/Ashigaru_Terminal_Logo_Circle.png"

W, H = 1920, 1080
APP_W, APP_H = 1440, 900          # the 1920x1200 recording, scaled
APP_X, APP_Y = (W - APP_W) // 2, 28
BAND_Y = APP_Y + APP_H            # the caption band below the app
BG = "0x0b0c0e"
FPS = 30

VIDEOS = {
    "swaps": {
        "title": "SWAP BTC TO XMR",
        "subtitle": "Atomic swaps, inside Ashigaru Desktop 2.0",
        "end": ["Swaps are off until you turn them on.", "Tor only. Mainnet only. Nothing is locked until you approve."],
        "note": "Sample wallet and simulated offers",
    },
    "overview": {
        "title": "ASHIGARU DESKTOP 2.0",
        "subtitle": "The privacy toolkit, on your desktop",
        "end": ["Free and open source.", "Verify before you run: signed releases, attested builds."],
        "note": "Sample wallet and simulated connection",
    },
    "mix": {
        "title": "DOJO BAY TO WHIRLPOOL",
        "subtitle": "Choose a verified Dojo, restore a wallet, mix",
        "end": ["Your Dojo, checked against its operator's BIP47 signature.", "Mixing over Tor, from your own desktop."],
        "note": "Sample wallet, simulated Dojo Bay list and simulated mix",
    },
}
URL = "github.com/linkinparkrulz/ashigaru-desktop"


def run(cmd):
    print("+", " ".join(str(c) for c in cmd[:6]), "...", flush=True)
    subprocess.run([str(c) for c in cmd], check=True)


def read_cues(path):
    cues = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        kind, a, b, text = line.split("\t", 3)
        cues.append((kind, int(a), int(b), text))
    return cues


def segments(cues, duration_ms):
    """The kept stretches of the recording, each with its speed, in order"""
    edits = sorted([(a, b, 0.0 if k == "cut" else float(t)) for k, a, b, t in cues if k in ("cut", "speed")])
    segs, at = [], 0
    for a, b, factor in edits:
        a, b = max(a, at), min(b, duration_ms)
        if b <= a:
            continue
        if a > at:
            segs.append((at, a, 1.0))
        if factor > 0:
            segs.append((a, b, factor))
        at = b
    if at < duration_ms:
        segs.append((at, duration_ms, 1.0))
    return segs


def remap(ms, segs):
    """Where a moment of the recording lands in the edited body, or None if it was cut"""
    t = 0.0
    for a, b, f in segs:
        if a <= ms <= b:
            return t + (ms - a) / f
        t += (b - a) / f
    return None


def ass_time(ms):
    cs = int(round(ms / 10))
    h, cs = divmod(cs, 360000)
    m, cs = divmod(cs, 6000)
    s, cs = divmod(cs, 100)
    return f"{h}:{m:02d}:{s:02d}.{cs:02d}"


def write_ass(path, captions, note, body_ms):
    band_mid = BAND_Y + (H - BAND_Y) // 2
    head = f"""[Script Info]
ScriptType: v4.00+
PlayResX: {W}
PlayResY: {H}
WrapStyle: 0
ScaledBorderAndShadow: yes

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Caption,Roboto Medium,46,&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,0,0,5,0,0,0,1
Style: Note,Roboto,24,&H00808080,&H00808080,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,0,0,6,0,0,0,1
Style: Brand,Nikkyou Sans,30,&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,1,0,1,0,0,4,0,0,0,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""
    lines = [head]
    end = ass_time(body_ms)
    lines.append(f"Dialogue: 0,0:00:00.00,{end},Note,,0,0,0,,{{\\an6\\pos({APP_X + APP_W},{H - 26})}}{note}\n")
    lines.append(f"Dialogue: 0,0:00:00.00,{end},Brand,,0,0,0,,{{\\an4\\pos({APP_X},{H - 26})\\c&H1F1FCC&}}ASHIGARU {{\\c&HFFFFFF&}}DESKTOP 2.0\n")
    for start, stop, text in captions:
        lines.append(f"Dialogue: 1,{ass_time(start)},{ass_time(stop)},Caption,,0,0,0,,{{\\an5\\pos({W // 2},{band_mid - 14})\\fad(180,180)}}{text}\n")
    path.write_text("".join(lines), encoding="utf-8")


def esc(text):
    """Text for ffmpeg's drawtext"""
    return text.replace("\\", "\\\\").replace(":", "\\:").replace("'", "’").replace("%", "\\%")


def card(out, seconds, title, lines, small):
    """A still card: the logo, a title in the brand face and a line or two"""
    font_title = FONTS / "NikkyouSans.ttf"
    font_text = FONTS / "Roboto-Regular.ttf"
    logo = 300 if not small else 200
    y_logo = 230 if not small else 200
    draws = [f"drawtext=fontfile='{font_title}':text='{esc(title)}':fontsize={96 if not small else 64}:fontcolor=white:x=(w-text_w)/2:y={y_logo + logo + 60}"]
    y = y_logo + logo + 60 + (130 if not small else 100)
    for i, line in enumerate(lines):
        color = "0xd8d8d8" if i == 0 else "0x9a9a9a"
        draws.append(f"drawtext=fontfile='{font_text}':text='{esc(line)}':fontsize={44 if i == 0 else 34}:fontcolor={color}:x=(w-text_w)/2:y={y}")
        y += 64
    draws.append(f"drawbox=x={W // 2 - 60}:y={y_logo + logo + 30}:w=120:h=4:color=0xcc1f1f:t=fill")
    graph = (f"[1:v]scale={logo}:{logo}[logo];[0:v][logo]overlay=(W-w)/2:{y_logo},"
             + ",".join(draws)
             + f",fade=t=in:st=0:d=0.5,format=yuv420p[v]")
    run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"color=c={BG}:s={W}x{H}:r={FPS}:d={seconds}", "-loop", "1", "-t", str(seconds),
         "-i", LOGO, "-filter_complex", graph, "-map", "[v]", "-c:v", "libx264", "-crf", "16", "-preset", "medium", "-r", str(FPS), out])


def body(raw, cues, out, ass_path, note):
    duration_ms = int(float(subprocess.check_output(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(raw)])) * 1000)
    segs = segments(cues, duration_ms)
    captions = []
    for kind, a, b, text in cues:
        if kind != "caption":
            continue
        start, stop = remap(a, segs), remap(b, segs)
        if start is not None and stop is not None and stop > start:
            captions.append((start, stop, text))
    body_ms = sum((b - a) / f for a, b, f in segs)
    write_ass(ass_path, captions, note, body_ms)

    #Each kept stretch is read from its own seek into the footage: trimming one input several ways would hold every frame between the
    #stretches in memory, which raw 1920x1200 footage does not fit
    inputs, parts = [], []
    for i, (a, b, f) in enumerate(segs):
        inputs += ["-ss", f"{a / 1000:.3f}", "-to", f"{b / 1000:.3f}", "-i", str(raw)]
        parts.append(f"[{i}:v]setpts=(PTS-STARTPTS)/{f}[s{i}]")
    concat = "".join(f"[s{i}]" for i in range(len(segs))) + f"concat=n={len(segs)}:v=1:a=0[cat]"
    stage = (f"[cat]fps={FPS},scale={APP_W}:{APP_H}:flags=lanczos,pad={W}:{H}:{APP_X}:{APP_Y}:color={BG},"
             f"drawbox=x={APP_X - 1}:y={APP_Y - 1}:w={APP_W + 2}:h={APP_H + 2}:color=0x2a2c31:t=1,"
             f"subtitles='{ass_path}':fontsdir='{FONTS}',format=yuv420p[v]")
    graph = ";".join(parts + [concat, stage])
    run(["ffmpeg", "-v", "error", "-y"] + inputs + ["-filter_complex", graph, "-map", "[v]", "-c:v", "libx264", "-crf", "16", "-preset", "medium",
         "-threads", "4", "-r", str(FPS), out])
    return body_ms


def main():
    video = sys.argv[1]
    folder = Path(sys.argv[2] if len(sys.argv) > 2 else ROOT / "build/promo").resolve()
    spec = VIDEOS[video]
    raw, cues = folder / f"{video}-raw.mkv", read_cues(folder / f"{video}-cues.tsv")
    work = folder / f"{video}-work"
    work.mkdir(exist_ok=True)

    card(work / "title.mp4", 4, spec["title"], [spec["subtitle"]], small=False)
    card(work / "end.mp4", 6, "ASHIGARU DESKTOP 2.0", spec["end"] + [URL], small=True)
    body_ms = body(raw, cues, work / "body.mp4", work / "captions.ass", spec["note"])

    fade = 0.6
    t1 = 4 - fade
    t2 = t1 + body_ms / 1000 - fade
    graph = (f"[0:v][1:v]xfade=transition=fade:duration={fade}:offset={t1:.3f}[a];"
             f"[a][2:v]xfade=transition=fade:duration={fade}:offset={t2:.3f},fade=t=out:st={t2 + 6 - fade - 0.6:.3f}:d=0.6,format=yuv420p[v]")
    total = t2 + 6
    run(["ffmpeg", "-v", "error", "-y", "-i", work / "title.mp4", "-i", work / "body.mp4", "-i", work / "end.mp4",
         "-f", "lavfi", "-t", f"{total:.3f}", "-i", "anullsrc=r=48000:cl=stereo",
         "-filter_complex", graph, "-map", "[v]", "-map", "3:a", "-c:v", "libx264", "-crf", "18", "-preset", "slow", "-profile:v", "high",
         "-c:a", "aac", "-b:a", "96k", "-shortest", "-movflags", "+faststart", folder / f"{video}.mp4"])
    print(f"Wrote {folder / (video + '.mp4')} ({total:.1f}s)")


if __name__ == "__main__":
    main()
