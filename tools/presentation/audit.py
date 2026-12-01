#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.12"
# dependencies = ["python-pptx", "pydantic", "pillow"]
# ///
# How to run: install uv, then `uv run tools/presentation/audit.py`.
"""Audit the actual PPTX against independently captured v6 content."""
from __future__ import annotations

import hashlib
import json
from io import BytesIO
from pathlib import Path
from typing import Final
from xml.etree import ElementTree as ET
from zipfile import ZipFile

from PIL import GifImagePlugin
from pydantic import TypeAdapter
from pptx import Presentation
from pptx.shapes.autoshape import Shape
from pptx.shapes.picture import Picture
from typing_extensions import TypedDict


class SourceText(TypedDict):
    text: str
    x: float


class SourceScreen(TypedDict):
    path: str


class SourceLink(TypedDict):
    href: str


class SourceSlide(TypedDict):
    number: int
    group: str | None
    texts: tuple[SourceText, ...]
    screen: SourceScreen | None
    links: tuple[SourceLink, ...]


class MediaEvidence(TypedDict):
    type: str
    frames: int


class PageEvidence(TypedDict):
    slide: int
    textboxes: int
    texts: list[str]
    links: list[str]
    gifs: list[MediaEvidence]
    text_match: bool
    timing_absent: bool


ROOT: Final = Path(__file__).resolve().parent


def main() -> None:
    """Read native objects, GIF bytes, links, timing and group geometry."""
    path = ROOT / "STOG_최종발표.pptx"
    data = TypeAdapter(tuple[SourceSlide, ...]).validate_json((ROOT / "dom-text.json").read_text())
    prs = Presentation(str(path))
    assert len(prs.slides) == len(data) == 28
    evidence: list[PageEvidence] = []
    gif_count = 0
    all_links: set[str] = set()
    used_fonts: set[str] = set()
    right_panels: dict[str, list[tuple[str, int, int, int, int]]] = {}
    with ZipFile(path) as package:
        assert package.testzip() is None
        presentation = ET.fromstring(package.read("ppt/presentation.xml"))
        size = presentation.find(
            "{http://schemas.openxmlformats.org/presentationml/2006/main}sldSz"
        )
        assert size is not None
        assert int(size.attrib["cx"]) * 9 == int(size.attrib["cy"]) * 16
        embedded_fonts = [name for name in package.namelist() if name.startswith("ppt/fonts/")]
        embedded_faces = {
            font.attrib["typeface"] for font in presentation.findall(
                "{http://schemas.openxmlformats.org/presentationml/2006/main}embeddedFontLst/"
                + "{http://schemas.openxmlformats.org/presentationml/2006/main}embeddedFont/"
                + "{http://schemas.openxmlformats.org/presentationml/2006/main}font"
            )
        }
        for expected, slide in zip(data, prs.slides, strict=True):
            texts = [
                shape for shape in slide.shapes
                if isinstance(shape, Shape) and shape.has_text_frame and shape.text
            ]
            assert [s.text for s in texts] == [item["text"] for item in expected["texts"]], expected["number"]
            native_links = [
                r.target_ref for r in slide.part.rels.values()
                if r.reltype.endswith("/hyperlink")
            ]
            all_links.update(native_links)
            required = {link["href"] for link in expected["links"]}
            required.update(
                t["text"].strip() for t in expected["texts"]
                if t["text"].strip().startswith("https://")
            )
            assert required <= set(native_links), (expected["number"], required, native_links)
            media: list[MediaEvidence] = []
            for shape in slide.shapes:
                if isinstance(shape, Picture) and shape.name.startswith("Animated feature GIF"):
                    image = shape.image
                    screen = expected["screen"]
                    assert screen is not None and image.content_type == "image/gif"
                    assert image.blob == Path(screen["path"]).read_bytes()
                    with GifImagePlugin.GifImageFile(BytesIO(image.blob)) as gif:
                        assert gif.n_frames > 1
                        media.append({"type": image.content_type, "frames": gif.n_frames})
                    gif_count += 1
            assert bool(media) == bool(expected["screen"]), expected["number"]
            xml = package.read(f"ppt/slides/slide{expected['number']}.xml")
            assert b":transition" not in xml and b":timing" not in xml
            used_fonts.update(font.attrib["typeface"] for font in ET.fromstring(xml).findall(
                ".//{http://schemas.openxmlformats.org/drawingml/2006/main}rPr/"
                + "{http://schemas.openxmlformats.org/drawingml/2006/main}latin"
            ))
            group = expected["group"]
            if group:
                panel: list[tuple[str, int, int, int, int]] = [
                    (s.text, s.left, s.top, s.width, s.height)
                    for item, s in zip(expected["texts"], texts, strict=True) if item["x"] >= 736
                ]
                assert panel == right_panels.setdefault(group, panel), expected["number"]
            evidence.append({
                "slide": expected["number"], "textboxes": len(texts),
                "texts": [s.text for s in texts], "links": native_links,
                "gifs": media, "text_match": True, "timing_absent": True,
            })
    assert gif_count == 17
    assert used_fonts <= embedded_faces, (used_fonts, embedded_faces)
    assert "Noto Sans CJK KR Medium" in used_fonts
    assert {
        "https://github.com/H0GUN3/STOG_XML",
        "https://github.com/H0GUN3/STOG_XML/releases/download/v0.1.0/STOG.apk",
        "https://api.genn.club",
    } <= all_links
    result = {
        "pass": True, "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
        "slides": len(data), "textboxes": sum(item["textboxes"] for item in evidence),
        "gif_count": gif_count, "stable_groups": list(right_panels),
        "embedded_font_parts": embedded_fonts, "embedded_faces": sorted(embedded_faces),
        "used_fonts": sorted(used_fonts), "pages": evidence,
    }
    _ = (ROOT / "qa" / "structure.json").write_text(json.dumps(result, ensure_ascii=False, indent=2))
    print(f"PASS 28 slides; {result['textboxes']} editable boxes; 17 animated GIFs; links; fixed panels")
    print(f"EMBEDDED_FONT_PARTS {len(embedded_fonts)}")


if __name__ == "__main__":
    main()
