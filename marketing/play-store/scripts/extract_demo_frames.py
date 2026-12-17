#!/usr/bin/env python3
"""Cuts the demo footage the Play screenshots show out of turnip-ios's App Store screenshots.

The phone screenshots render the app's real screens with seeded demo state, and the demo videos are the same
footage the App Store listing shows: frames cropped out of turnip-ios's marketing/app-store/iphone-6.1/ set, clear of
the iOS app's own chrome (duration badges, delete buttons, scrub bars, the crop rectangle) so the Android screens
draw their own over them. The detect frame keeps the pose overlay the iOS app drew on it; the Android screen draws
none of its own over it.

The output is committed (app/src/playStoreGraphics/resources/demo/), so regenerating the screenshots does not need a
turnip-ios checkout; this script is how those files were made, and how to remake them if the iOS set changes.

Usage: extract_demo_frames.py <turnip-ios checkout> [output directory]
"""
import pathlib
import sys

from PIL import Image

SOURCE = "marketing/app-store/iphone-6.1"

# Home's gallery, left to right and top to bottom: each tile's left/top corner in 1-home.png (tiles are 294 px
# on a 300 px pitch) and the duration its iOS badge shows, which the Android tile draws again.
HOME_COLUMNS = (156, 456, 755)
HOME_ROWS = (817, 1117, 1417, 1717, 2017)
HOME_TILE = 294
# The bottom fifth of a tile carries the iOS duration badge; the Android tile crops the rest to a square.
HOME_KEEP = 228

# Clip List's four clip tiles in 3-clips.png (not the original video's), cropped clear of their rounded corners, the delete button (top right) and
# scrub bar (bottom).
CLIP_BOXES = (
    (621, 860, 943, 1220),
    (198, 1348, 523, 1675),
    (621, 1348, 943, 1675),
    (198, 1803, 523, 2158),
)

# The video under Processing's progress in 2-detect.png, below its close button and above its progress bar.
DETECT_BOX = (156, 805, 1050, 2215)

# The video in the clip editor of 4-crop.png, below its bar and above its playback pill.
EDITOR_BOX = (156, 805, 1050, 2000)
# The iOS crop rectangle drawn over it, in 4-crop.png's coordinates: two vertical bands and one horizontal.
EDITOR_LINES_X = ((242, 249), (956, 963))
EDITOR_LINE_Y = (839, 848)
# The iOS editor dims everything outside the crop rectangle to half its brightness: measured as the median ratio of
# the pixels just outside the rectangle's left edge to the pixels just inside it. Undone so the Android editor can
# draw its own.
EDITOR_DIM = 0.5
EDITOR_INSIDE = (245, 843, 960, 2115)


def erase_vertical(image, x0, x1):
    """Fills columns [x0, x1) by blending the columns either side of them, row by row."""
    px = image.load()
    for y in range(image.height):
        left, right = px[x0 - 1, y], px[x1, y]
        for x in range(x0, x1):
            t = (x - x0 + 1) / (x1 - x0 + 1)
            px[x, y] = tuple(round(l + (r - l) * t) for l, r in zip(left, right))


def erase_horizontal(image, y0, y1):
    """Fills rows [y0, y1) by blending the rows above and below them, column by column."""
    px = image.load()
    for x in range(image.width):
        top, bottom = px[x, y0 - 1], px[x, y1]
        for y in range(y0, y1):
            t = (y - y0 + 1) / (y1 - y0 + 1)
            px[x, y] = tuple(round(a + (b - a) * t) for a, b in zip(top, bottom))


def undim_outside(image, box, factor):
    """Brightens every pixel outside [box] by 1 / factor, undoing a translucent black scrim."""
    px = image.load()
    left, top, right, bottom = box
    for y in range(image.height):
        for x in range(image.width):
            if left <= x < right and top <= y < bottom:
                continue
            px[x, y] = tuple(min(255, round(c / factor)) for c in px[x, y])


def main():
    if len(sys.argv) not in (2, 3):
        sys.exit(__doc__)
    source = pathlib.Path(sys.argv[1]) / SOURCE
    root = pathlib.Path(__file__).resolve().parents[3]
    out = pathlib.Path(sys.argv[2]) if len(sys.argv) == 3 else root / "app/src/playStoreGraphics/resources/demo"
    out.mkdir(parents=True, exist_ok=True)

    def save(image, name):
        image.convert("RGB").save(out / name, quality=92, optimize=True)
        print(out / name, image.size)

    home = Image.open(source / "1-home.png").convert("RGB")
    index = 1
    for top in HOME_ROWS:
        for left in HOME_COLUMNS:
            save(home.crop((left, top, left + HOME_TILE, top + HOME_KEEP)), f"home-{index:02d}.jpg")
            index += 1

    clips = Image.open(source / "3-clips.png").convert("RGB")
    for index, box in enumerate(CLIP_BOXES, start=1):
        save(clips.crop(box), f"clip-{index}.jpg")

    save(Image.open(source / "2-detect.png").convert("RGB").crop(DETECT_BOX), "detect.jpg")

    editor = Image.open(source / "4-crop.png").convert("RGB").crop((0, 0, 1206, EDITOR_BOX[3]))
    undim_outside(editor, EDITOR_INSIDE, EDITOR_DIM)
    for x0, x1 in EDITOR_LINES_X:
        erase_vertical(editor, x0, x1)
    erase_horizontal(editor, *EDITOR_LINE_Y)
    save(editor.crop(EDITOR_BOX), "editor.jpg")


if __name__ == "__main__":
    main()
