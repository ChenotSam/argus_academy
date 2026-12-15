"""Measure announcement-region change on 60 fps pilot recordings."""
import argparse
import json
from pathlib import Path
import subprocess

FRAME = 48 * 12
FILTER = ("select='isnan(prev_selected_t)+gte(t-prev_selected_t,0.16)',"
          "scale=640:-2,crop=192:48:224:76,scale=48:12,format=gray")


def sample(video, output):
    # Every tenth source frame on these 60 fps recordings. Both trials
    # share the decode, so their processing times are not comparable.
    subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-threads", "6",
                    "-i", video, "-an", "-vf", FILTER, "-fps_mode", "passthrough",
                    "-f", "rawvideo", "-n", output], check=True)


def benchmark(data, fps, threshold):
    stride = 6 // fps
    windows = []
    previous = None
    positives = 0
    for i in range(0, len(data), FRAME * stride):
        frame = data[i:i + FRAME]
        if previous is not None:
            change = sum(abs(a - b) for a, b in zip(frame, previous)) / FRAME
            if change >= threshold:
                positives += 1
                ms = round(i / FRAME * 1000 / 6)
                if windows and windows[-1][1] >= ms - 500:
                    windows[-1][1] = ms + 500
                else:
                    windows.append([ms - 500, ms + 500])
        previous = frame
    return dict(fps=fps, threshold=threshold, positives=positives,
                candidates=len(windows), windows_ms=windows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("video", type=Path)
    parser.add_argument("cache", type=Path, help="New .gray file or matching existing 6 fps samples")
    parser.add_argument("--threshold", type=float, default=60)
    args = parser.parse_args()
    if not args.cache.exists():
        sample(args.video, args.cache)
    samples = args.cache.read_bytes()
    if not samples or len(samples) % FRAME:
        parser.error("Empty or incomplete sample cache")
    print(json.dumps([benchmark(samples, fps, args.threshold) for fps in (2, 3)]))
