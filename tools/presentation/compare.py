#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.12"
# dependencies = ["pillow"]
# ///
# How to run: install uv, then `uv run tools/presentation/compare.py`.
"""Pair every native PowerPoint slide with its approved v6 PDF raster."""
from __future__ import annotations

import json
from pathlib import Path
from typing import Final, TypedDict

from PIL import Image, ImageChops, ImageDraw, ImageStat

ROOT: Final = Path(__file__).resolve().parent


class Comparison(TypedDict):
    slide: int
    mean_difference: float
    pair: str


def main() -> None:
    """Generate all 28 same-size pairs and the requested presentation sheets."""
    out = ROOT / "qa" / "compare"
    out.mkdir(exist_ok=True)
    sheet = Image.new("RGB", (1920, 7 * 300), "white")
    selected = Image.new("RGB", (1920, 5 * 570), "white")
    metrics: list[Comparison] = []
    for number in range(1, 29):
        with Image.open(ROOT.parent / "v6" / "pages" / f"p-{number:02}.png") as original:
            reference = original.convert("RGB").resize((960, 540))
        with Image.open(ROOT / "render" / f"p{number:02}.png") as original:
            actual = original.convert("RGB").resize((960, 540))
        pair = Image.new("RGB", (1920, 570), "white")
        draw = ImageDraw.Draw(pair)
        draw.text((12, 8), f"v6 PDF / slide {number:02}", fill="black")
        draw.text((972, 8), f"PowerPoint / slide {number:02}", fill="black")
        pair.paste(reference, (0, 30))
        pair.paste(actual, (960, 30))
        path = out / f"p{number:02}.png"
        pair.save(path)
        thumb = actual.resize((480, 270))
        x, y = ((number - 1) % 4) * 480, ((number - 1) // 4) * 300
        sheet.paste(thumb, (x, y + 24))
        ImageDraw.Draw(sheet).text((x + 10, y + 6), f"{number:02}", fill="black")
        if number in (1, 4, 8, 25, 27):
            selected.paste(pair, (0, (1, 4, 8, 25, 27).index(number) * 570))
        difference = ImageStat.Stat(ImageChops.difference(reference, actual))
        metrics.append({
            "slide": number, "mean_difference": sum(difference.mean) / 3,
            "pair": str(path.relative_to(ROOT)),
        })
    sheet.save(ROOT / "sheet.png")
    selected.save(ROOT / "compare.png")
    _ = (out / "metrics.json").write_text(json.dumps(metrics, indent=2))
    print("PAIRS_READY 28; sheet.png; compare.png")


if __name__ == "__main__":
    main()
