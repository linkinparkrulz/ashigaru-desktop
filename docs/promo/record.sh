#!/usr/bin/env bash
# Records the raw footage of one promotional video from the real app, on a 1920x1200 virtual display (the app drawn at 1.5x).
#   docs/promo/record.sh swaps|overview|mix [output folder, default build/promo]
# Needs Xvfb, xdotool and ffmpeg. Writes <video>-raw.mkv and <video>-cues.tsv; then
#   python3 docs/promo/compose.py <video> <same folder> [--vertical] [--music FILE | --no-music]
# makes the finished <video>.mp4 (16:9) or <video>-vertical.mp4 (9:16) with captions, cards and music (numpy, for music.py).
# Needs the dmz-cursor-theme package too.
set -euo pipefail
video=${1:?which video: swaps, overview or mix}
outdir=$(realpath -m "${2:-build/promo}")
cd "$(dirname "$0")/../.."
mkdir -p "$outdir"

display=:$((90 + RANDOM % 9))
Xvfb "$display" -screen 0 1920x1200x24 -nolisten tcp >/dev/null 2>&1 &
xvfb=$!
trap 'kill $xvfb 2>/dev/null || true' EXIT
sleep 1

# No window manager: the app's windows go where it puts them. A large pointer, so it reads at 1080p; it starts in the middle.
export XCURSOR_THEME=DMZ-White XCURSOR_SIZE=${XCURSOR_SIZE:-48}
DISPLAY=$display xsetroot -cursor_name left_ptr
DISPLAY=$display xdotool mousemove 960 600
DISPLAY=$display PROMO_VIDEOS="$outdir" PROMO_VIDEO="$video" \
    ./gradlew :test --tests '*PromoVideosTest*' --rerun -q
echo "Recorded $outdir/$video-raw.mkv"
