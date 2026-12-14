#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Render fastlane featureGraphic.png (1024×500) for F-Droid."""

from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "fastlane" / "metadata" / "android" / "en-US" / "images" / "featureGraphic.png"

WIDTH, HEIGHT = 1024, 500
BG = (26, 29, 26)  # #1A1D1A
TITLE = (242, 242, 240)
STRAP = (168, 168, 164)
ORANGE = (255, 143, 63)  # #FF8F3F
TITLE_TEXT = "MA-REQ"
STRAP_TEXT = "Measure room with Music Assistant, apply resulting EQ preset"


def font(path: str, size: int) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(path, size=size)


def draw_eq_bars(draw: ImageDraw.ImageDraw, left: int, bottom: int, bar_w: int, gap: int, heights: list[int]) -> None:
    x = left
    for h in heights:
        top = bottom - h
        draw.rectangle((x, top, x + bar_w, bottom), fill=ORANGE)
        x += bar_w + gap


def main() -> None:
    bold = font("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 96)
    regular = font("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 28)

    image = Image.new("RGB", (WIDTH, HEIGHT), BG)
    draw = ImageDraw.Draw(image)

    margin_x = 64
    title_y = 150
    draw.text((margin_x, title_y), TITLE_TEXT, fill=TITLE, font=bold)

    strap_y = title_y + 120
    # Wrap strapline to two lines for the 1024-wide frame.
    words = STRAP_TEXT.split()
    line1 = " ".join(words[:4])  # Measure room with Music
    line2 = " ".join(words[4:])  # Assistant, apply resulting EQ preset
    # Prefer a natural break after the comma clause.
    if "," in STRAP_TEXT:
        left, right = STRAP_TEXT.split(",", 1)
        line1 = left.strip() + ","
        line2 = right.strip()
    draw.text((margin_x, strap_y), line1, fill=STRAP, font=regular)
    draw.text((margin_x, strap_y + 40), line2, fill=STRAP, font=regular)

    # Five-bar EQ mark, aligned to the right third (matches launcher proportions).
    bar_w = 36
    gap = 22
    heights = [90, 160, 220, 160, 90]
    total_w = len(heights) * bar_w + (len(heights) - 1) * gap
    bars_left = WIDTH - 80 - total_w
    bars_bottom = HEIGHT // 2 + 110
    draw_eq_bars(draw, bars_left, bars_bottom, bar_w, gap, heights)

    OUT.parent.mkdir(parents=True, exist_ok=True)
    image.save(OUT, optimize=True)
    print(f"wrote {OUT} ({WIDTH}x{HEIGHT})")


if __name__ == "__main__":
    main()
