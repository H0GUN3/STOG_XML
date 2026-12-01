#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.12"
# dependencies = ["python-pptx", "pydantic", "fonttools[woff]", "pillow"]
# ///
# How to run: install uv, then `uv run tools/presentation/build.py`.
"""Place editable v6 text over text-free artwork."""

from __future__ import annotations

import re
from pathlib import Path
from typing import ClassVar, Final
from xml.etree import ElementTree as ET
from zipfile import ZIP_DEFLATED, ZipFile

from fontTools.ttLib import TTFont
from pydantic import BaseModel, ConfigDict, TypeAdapter
from pptx import Presentation
from pptx.dml.color import RGBColor
from pptx.enum.shapes import MSO_SHAPE
from pptx.enum.text import MSO_AUTO_SIZE
from pptx.util import Inches, Pt


class Box(BaseModel):
    model_config: ClassVar[ConfigDict] = ConfigDict(frozen=True)
    x: float
    y: float
    width: float
    height: float


class Text(Box):
    text: str
    size: float
    weight: int
    color: str
    spacing: float
    word_spacing: float
    href: str | None
    source: str


class Screen(Box):
    path: str


class Link(Box):
    href: str


class Slide(BaseModel):
    model_config: ClassVar[ConfigDict] = ConfigDict(frozen=True)
    number: int
    group: str | None
    texts: tuple[Text, ...]
    screen: Screen | None
    links: tuple[Link, ...]


ROOT: Final = Path(__file__).resolve().parent
SCALE: Final = 0.75
FACES: Final = ("Regular", "Medium", "SemiBold", "Bold", "ExtraBold")
NS: Final = {
    "a": "http://schemas.openxmlformats.org/drawingml/2006/main",
    "p": "http://schemas.openxmlformats.org/presentationml/2006/main",
}


def main() -> None:
    """Build the editable package and the matching static TrueType fonts."""
    fonts = ROOT / "fonts"
    fonts.mkdir(exist_ok=True)
    with TTFont("/usr/share/fonts/opentype/noto/NotoSansCJK-Medium.ttc", fontNumber=1) as font:
        font.save(fonts / "NotoSansCJKkr-Medium.otf")
    families: list[str] = []
    for face in FACES:
        with TTFont(ROOT.parent / "v6" / "assets" / f"Pretendard-{face}.woff2") as font:
            font.flavor = None
            font.save(fonts / f"Pretendard-{face}.ttf")
            family = font["name"].getDebugName(1)
            assert family is not None, face
            families.append(family)
    slides = TypeAdapter(tuple[Slide, ...]).validate_json((ROOT / "dom-text.json").read_text())
    prs = Presentation()
    prs.slide_width = Inches(20)
    prs.slide_height = Inches(11.25)
    for data in slides:
        slide = prs.slides.add_slide(prs.slide_layouts[6])
        slide.shapes.add_picture(
            str(ROOT / "backgrounds" / f"p{data.number:02}.png"), Pt(0), Pt(0),
            width=Inches(20), height=Inches(11.25),
        ).name = "Text-free v6 artwork"
        if data.screen:
            screen = data.screen
            slide.shapes.add_picture(
                screen.path, Pt(screen.x * SCALE), Pt(screen.y * SCALE),
                width=Pt(screen.width * SCALE), height=Pt(screen.height * SCALE),
            ).name = f"Animated feature GIF {data.number - 7}"
        for index, item in enumerate(data.texts):
            width = item.width + 14
            if data.group and item.x >= 736:
                width = 1820 - item.x
            shape = slide.shapes.add_textbox(
                Pt(item.x * SCALE), Pt(item.y * SCALE),
                Pt(width * SCALE), Pt((item.height + 6) * SCALE),
            )
            shape.name = f"Editable {index}: {item.text[:40]}"
            tf = shape.text_frame
            tf.margin_left = tf.margin_right = tf.margin_top = tf.margin_bottom = Pt(0)
            tf.word_wrap = False
            tf.auto_size = MSO_AUTO_SIZE.NONE
            paragraph = tf.paragraphs[0]
            paragraph.space_before = paragraph.space_after = Pt(0)
            paragraph.line_spacing = 1.0
            weight_index = sum(item.weight >= threshold for threshold in (450, 550, 650, 750))
            family = families[weight_index]
            rgb = tuple(int(value.strip()) for value in item.color.removeprefix("rgb(").removesuffix(")").split(","))
            chunks = re.split(r"(◐| )", item.text) if item.word_spacing or "◐" in item.text else [item.text]
            for chunk in filter(None, chunks):
                run = paragraph.add_run()
                run.text = chunk
                run.font.name = "Noto Sans CJK KR Medium" if chunk == "◐" else family
                run.font.size = Pt(item.size * SCALE)
                run.font.bold = weight_index == 3
                run.font.color.rgb = RGBColor(*rgb)
            href = item.href
            if re.fullmatch(r"(?:[a-z0-9-]+\.)+[a-z]{2,}", item.text.strip()):
                href = f"https://{item.text.strip()}"
            if href:
                link = slide.shapes.add_shape(
                    MSO_SHAPE.RECTANGLE, shape.left, shape.top,
                    Pt(item.width * SCALE), Pt(item.height * SCALE),
                )
                link.name = "Clickable address with original text styling"
                link.fill.background()
                link.line.fill.background()
                link.click_action.hyperlink.address = href
        for item in data.links:
            shape = slide.shapes.add_shape(
                MSO_SHAPE.RECTANGLE, Pt(item.x * SCALE), Pt(item.y * SCALE),
                Pt(item.width * SCALE), Pt(item.height * SCALE),
            )
            shape.name = "Clickable QR or source link"
            shape.fill.background()
            shape.line.fill.background()
            shape.click_action.hyperlink.address = item.href
    destination = ROOT / "STOG_최종발표.pptx"
    prs.save(str(destination))
    with ZipFile(destination) as package:
        parts = {name: package.read(name) for name in package.namelist()}
    for data in slides:
        name = f"ppt/slides/slide{data.number}.xml"
        tree = ET.fromstring(parts[name])
        text_shapes: list[ET.Element] = []
        for shape in tree.findall(".//p:sp", NS):
            identifier = shape.find("p:nvSpPr/p:cNvPr", NS)
            assert identifier is not None
            if identifier.attrib["name"].startswith("Editable "):
                text_shapes.append(shape)
        for item, shape in zip(data.texts, text_shapes, strict=True):
            for run in shape.findall(".//a:r", NS):
                properties = run.find("a:rPr", NS)
                content = run.find("a:t", NS)
                assert properties is not None and content is not None
                spacing = item.spacing + (item.word_spacing if content.text == " " else 0)
                properties.set("spc", str(round(spacing * SCALE * 100)))
                properties.set("kern", "0")
                properties.set("lang", "ko-KR")
                latin = properties.find("a:latin", NS)
                assert latin is not None
                for tag in ("ea", "cs"):
                    _ = ET.SubElement(properties, f"{{{NS['a']}}}{tag}", dict(latin.attrib))
        if data.screen:
            for picture in tree.findall(".//p:pic", NS):
                identifier = picture.find("p:nvPicPr/p:cNvPr", NS)
                assert identifier is not None
                if identifier.attrib["name"].startswith("Animated feature GIF"):
                    geometry = picture.find("p:spPr/a:prstGeom", NS)
                    assert geometry is not None
                    geometry.set("prst", "roundRect")
                    adjustments = geometry.find("a:avLst", NS)
                    assert adjustments is not None
                    radius = round(28 / min(data.screen.width, data.screen.height) * 100000)
                    _ = ET.SubElement(adjustments, f"{{{NS['a']}}}gd", {
                        "name": "adj", "fmla": f"val {radius}",
                    })
        parts[name] = ET.tostring(tree, encoding="utf-8", xml_declaration=True)
    with ZipFile(destination, "w", ZIP_DEFLATED) as package:
        for name, content in parts.items():
            package.writestr(name, content)
    print(f"BUILT {destination} slides={len(slides)} bytes={destination.stat().st_size}")
    print("FONTS", families)


if __name__ == "__main__":
    main()
