"""Check portrait recordings of six horizontal swipes between the beach and train fixtures.

Usage: python app/tests/gallery_flash_test.py swipe.mp4
Requires numpy and imageio-ffmpeg. Do not use with white, black, or flat-colour
images. Only the middle band of the photo viewport is measured, never the UI.
"""
import argparse
from pathlib import Path

import imageio_ffmpeg
import numpy as np


def check_swipes(path):
    frames = imageio_ffmpeg.read_frames(str(path), output_params=['-fps_mode', 'passthrough'])
    width, height = next(frames)['size']
    if height <= width:
        raise ValueError('Expected portrait recording')
    blank = []
    white_peak = 0
    n = 0
    last = None
    changes = 0
    for n, frame in enumerate(frames, start=1):
        rgb = np.frombuffer(frame, dtype='uint8').reshape(height, width, 3)
        band = rgb[height*38//100:height*61//100, ::2, :]
        white = (band.min(axis=2) > 229).mean()
        white_peak = max(white_peak, white)
        if band.std() < 12 or white > .32:
            blank.append(n)
        # Hysteresis distinguishes the two sample photos from ordinary encoder noise.
        mean = band.mean()
        if white < .1 and (mean > 138 or mean < 110):
            bright = mean > 138
            if last is not None and last != bright:
                changes += 1
            last = bright
    print(f'{n} frames, {changes} transitions, {len(blank)} suspect frames, peak white area {white_peak:.1%}')
    if blank:
        raise SystemExit(f'Possible flash on frames {blank[:24]}')
    if changes < 4 or n < 100:
        raise SystemExit('Insufficient swipes between the two fixtures')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('video', type=Path)
    check_swipes(parser.parse_args().video)
