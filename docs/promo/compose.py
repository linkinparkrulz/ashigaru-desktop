#!/usr/bin/env python3
"""Turns the raw footage that record.sh made into a finished video: a title card, the app on a dark stage with its captions burned in
underneath, and an end card, with music under it all.

    python3 docs/promo/compose.py swaps|overview|mix [folder, default build/promo] [--vertical] [--music FILE | --no-music]

Reads <video>-raw.mkv and <video>-cues.tsv from the folder and writes <video>.mp4 there (16:9, 1920x1080), or with --vertical
<video>-vertical.mp4 (9:16, 1080x1920, for phones), where a square window onto the app pans to follow the pointer. The music is
made for the video by music.py unless --music names a track of your own (looped or cut to length, faded in and out) or --no-music
leaves it silent. The cues are written by PromoDriver:
  caption <from ms> <to ms> <text>   a caption under the app
  cut     <from ms> <to ms> <why>    a stretch left out (a wait)
  speed   <from ms> <to ms> <factor> a stretch played faster (typing)
  pointer <from ms> <to ms> <x,y>    the pointer moving to x,y (display pixels)
  park    <from ms> <to ms> <x,y>    the pointer moved out of the way: not somewhere to look
  focus   <at ms>   <at ms> <x,y>    somewhere to look, the pointer staying where it is
"""
import argparse
import os
import subprocess
import sys
import textwrap
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
FONTS = ROOT / "src/main/resources/font"
LOGO = ROOT / "src/main/resources/image/Ashigaru_Terminal_Logo_Circle.png"

RAW_W, RAW_H = 1920, 1200          # the recording
SIDEBAR_W = 377                    # the app's sidebar, in the recording
BG = "0x0b0c0e"
FPS = 30

#16:9: the whole app, scaled, with the caption band below it
WIDE = {"name": "", "W": 1920, "H": 1080, "app": (240, 28, 1440, 900), "crop": None, "caption_px": 46, "caption_y": None}
#9:16: a square window onto the app, the full height of the recording, that pans across it after the pointer
TALL = {"name": "-vertical", "W": 1080, "H": 1920, "app": (0, 330, 1080, 1080), "crop": RAW_H, "caption_px": 58, "caption_y": 1500}
LAYOUT = WIDE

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
    W, H = LAYOUT["W"], LAYOUT["H"]
    x, y, w, h = LAYOUT["app"]
    head = f"""[Script Info]
ScriptType: v4.00+
PlayResX: {W}
PlayResY: {H}
WrapStyle: 0
ScaledBorderAndShadow: yes

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Caption,Roboto Medium,{LAYOUT["caption_px"]},&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,0,0,8,80,80,{LAYOUT["caption_y"] or 0},1
Style: Note,Roboto,24,&H00808080,&H00808080,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,0,0,6,0,0,0,1
Style: Brand,Nikkyou Sans,{30 if LAYOUT is WIDE else 52},&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,1,0,1,0,0,4,0,0,0,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""
    lines = [head]
    end = ass_time(body_ms)
    brand = "{\\c&H1F1FCC&}ASHIGARU {\\c&HFFFFFF&}DESKTOP 2.0"
    if LAYOUT is WIDE:
        band_mid = y + h + (H - y - h) // 2
        lines.append(f"Dialogue: 0,0:00:00.00,{end},Note,,0,0,0,,{{\\an6\\pos({x + w},{H - 26})}}{note}\n")
        lines.append(f"Dialogue: 0,0:00:00.00,{end},Brand,,0,0,0,,{{\\an4\\pos({x},{H - 26})}}{brand}\n")
        place = f"\\an5\\pos({W // 2},{band_mid - 14})"
    else:
        #Brand above the app, the note at the foot, captions wrapping in the band between
        lines.append(f"Dialogue: 0,0:00:00.00,{end},Brand,,0,0,0,,{{\\an5\\pos({W // 2},{y // 2})}}{brand}\n")
        lines.append(f"Dialogue: 0,0:00:00.00,{end},Note,,0,0,0,,{{\\an2\\pos({W // 2},{H - 60})\\fs28}}{note}\n")
        place = ""
    for start, stop, text in captions:
        lines.append(f"Dialogue: 1,{ass_time(start)},{ass_time(stop)},Caption,,0,0,0,,{{{place}\\fad(180,180)}}{text}\n")
    path.write_text("".join(lines), encoding="utf-8")


def pan_commands(cues, segs, body_ms, path):
    """
    Where the vertical cut's window sits, frame by frame, written as sendcmd commands for its crop. The window moves only when what
    to look at leaves the middle of it, and then eases across as the pointer does, so small moves stay still and the view never jumps.
    """
    size = LAYOUT["crop"]
    #The window sits at one of three places, lined up with the app rather than cutting through it: the sidebar and the start of the
    #page, the page from the sidebar's edge (where dialogs, centred on the window, fit), or the page's right-hand side
    lefts = [0, SIDEBAR_W, RAW_W - size]
    keep = 110
    targets = []
    for kind, a, b, text in cues:
        if kind not in ("pointer", "focus"):
            continue
        x = float(text.split(",")[0])
        start, stop = remap(a, segs), remap(b, segs)
        if start is None:
            continue
        stop = stop if stop is not None and stop > start else start
        targets.append((start, max(stop - start, 550 if kind == "pointer" else 700), x))
    targets.sort()

    def place(x):
        #The middle framing whenever it holds the target clear of its edges: it frames the page and every dialog whole. The sidebar
        #framing is for the sidebar, the right-hand one for the page's far edge.
        if SIDEBAR_W + keep <= x <= SIDEBAR_W + size - keep:
            return SIDEBAR_W
        return 0 if x < SIDEBAR_W + keep else RAW_W - size

    left = place(targets[0][2]) if targets else SIDEBAR_W
    moves = []
    for start, length, x in targets:
        new = place(x)
        if new != left:
            moves.append((start, max(length, 600), left + size / 2, new + size / 2))
            left = new
    first = (moves[0][2] if moves else left + size / 2)
    frames = int(body_ms / 1000 * FPS) + 1
    lines, last, at = [], None, first
    move = 0
    for f in range(frames):
        t = f * 1000 / FPS
        while move < len(moves) and moves[move][0] <= t:
            start, length, frm, to = moves[move]
            p = min(1.0, (t - start) / length)
            e = p * p * (3 - 2 * p)
            at = frm + (to - frm) * e
            if p < 1:
                break
            move += 1
        left = int(round(at - size / 2))
        if left != last:
            lines.append(f"{t / 1000:.4f} crop x {left};")
            last = left
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def esc(text):
    """Text for ffmpeg's drawtext"""
    return text.replace("\\", "\\\\").replace(":", "\\:").replace("'", "’").replace("%", "\\%")


def card(out, seconds, title, lines, small):
    """A still card: the logo, a title in the brand face and a line or two"""
    W, H = LAYOUT["W"], LAYOUT["H"]
    font_title = FONTS / "NikkyouSans.ttf"
    font_text = FONTS / "Roboto-Regular.ttf"
    tall = LAYOUT is TALL
    logo = (300 if not small else 200) if not tall else (360 if not small else 280)
    title_px = (96 if not small else 64) if not tall else (76 if not small else 64)
    y_logo = (230 if not small else 200) if not tall else (520 if not small else 440)
    if tall:
        #Long lines wrap: a phone's width holds about 34 characters at this size
        wrapped = []
        for i, line in enumerate(lines):
            wrapped += [(i, part) for part in textwrap.wrap(line, 34 if i == 0 else 44, break_on_hyphens=False)]
    else:
        wrapped = list(enumerate(lines))
    draws = [f"drawtext=fontfile='{font_title}':text='{esc(title)}':fontsize={title_px}:fontcolor=white:x=(w-text_w)/2:y={y_logo + logo + 60}"]
    y = y_logo + logo + 60 + title_px + 40
    for i, line in wrapped:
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
    W, H = LAYOUT["W"], LAYOUT["H"]
    x, y, w, h = LAYOUT["app"]
    if LAYOUT["crop"]:
        pan = ass_path.with_name("pan.cmd")
        pan_commands(cues, segs, body_ms, pan)
        size = LAYOUT["crop"]
        window = f"sendcmd=f='{pan}',crop=w={size}:h={size}:x={(RAW_W - size) // 2}:y=0,"
    else:
        window = ""
    stage = (f"[cat]fps={FPS},{window}scale={w}:{h}:flags=lanczos,pad={W}:{H}:{x}:{y}:color={BG},"
             f"drawbox=x={x - 1}:y={y - 1}:w={w + 2}:h={h + 2}:color=0x2a2c31:t=1,"
             f"subtitles='{ass_path}':fontsdir='{FONTS}',format=yuv420p[v]")
    graph = ";".join(parts + [concat, stage])
    run(["ffmpeg", "-v", "error", "-y"] + inputs + ["-filter_complex", graph, "-map", "[v]", "-c:v", "libx264", "-crf", "16", "-preset", "medium",
         "-threads", "4", "-r", str(FPS), out])
    return body_ms


def music_track(video, seconds, own, out):
    """The video's music as a WAV of exactly its length: made by music.py, or a track of your own looped or cut to fit and faded"""
    if own:
        fade_out = max(0.0, seconds - 3.5)
        run(["ffmpeg", "-v", "error", "-y", "-stream_loop", "-1", "-i", own, "-t", f"{seconds:.3f}",
             "-af", f"afade=t=in:d=1.5,afade=t=out:st={fade_out:.3f}:d=3.5,loudnorm=I=-16:TP=-1.5", "-ar", "48000", "-ac", "2", out])
    else:
        sys.path.insert(0, str(Path(__file__).parent))
        import music
        music.make(video, seconds, out)


def main():
    global LAYOUT
    parser = argparse.ArgumentParser(description="Compose a promotional video from record.sh's footage")
    parser.add_argument("video", choices=sorted(VIDEOS))
    parser.add_argument("folder", nargs="?", default=str(ROOT / "build/promo"))
    parser.add_argument("--vertical", action="store_true", help="9:16 for phones instead of 16:9")
    parser.add_argument("--music", metavar="FILE", help="a track of your own instead of the generated music")
    parser.add_argument("--no-music", action="store_true", help="silent")
    opts = parser.parse_args()
    video, folder, own = opts.video, Path(opts.folder).resolve(), opts.music
    if opts.vertical:
        LAYOUT = TALL
    spec = VIDEOS[video]
    raw, cues = folder / f"{video}-raw.mkv", read_cues(folder / f"{video}-cues.tsv")
    work = folder / f"{video}{LAYOUT['name']}-work"
    work.mkdir(exist_ok=True)

    card(work / "title.mp4", 4, spec["title"], [spec["subtitle"]], small=False)
    card(work / "end.mp4", 6, "ASHIGARU DESKTOP 2.0", spec["end"] + [URL], small=True)
    body_ms = body(raw, cues, work / "body.mp4", work / "captions.ass", spec["note"])

    fade = 0.6
    t1 = 4 - fade
    t2 = t1 + body_ms / 1000 - fade
    total = t2 + 6
    if opts.no_music:
        audio = ["-f", "lavfi", "-t", f"{total:.3f}", "-i", "anullsrc=r=48000:cl=stereo"]
        audio_filter = []
    else:
        music_track(video, total, own, work / "music.wav")
        audio = ["-i", work / "music.wav"]
        #A soundtrack under captions, not over a voice: about -16 LUFS, as the platforms play it back
        audio_filter = [] if own else ["-af", "volume=-1.5dB"]
    graph = (f"[0:v][1:v]xfade=transition=fade:duration={fade}:offset={t1:.3f}[a];"
             f"[a][2:v]xfade=transition=fade:duration={fade}:offset={t2:.3f},fade=t=out:st={t2 + 6 - fade - 0.6:.3f}:d=0.6,format=yuv420p[v]")
    out = folder / f"{video}{LAYOUT['name']}.mp4"
    run(["ffmpeg", "-v", "error", "-y", "-i", work / "title.mp4", "-i", work / "body.mp4", "-i", work / "end.mp4"] + audio
        + ["-filter_complex", graph, "-map", "[v]", "-map", "3:a"] + audio_filter
        + ["-c:v", "libx264", "-crf", "18", "-preset", "slow", "-profile:v", "high", "-threads", "4",
           "-c:a", "aac", "-b:a", "192k", "-shortest", "-movflags", "+faststart", out])
    print(f"Wrote {out} ({total:.1f}s)")


if __name__ == "__main__":
    main()
