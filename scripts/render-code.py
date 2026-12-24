"""Render local previews of the checked-in Java sources."""

import os
import re
import textwrap
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "resilient-core/src/main/java/com/example/resilient"
DESTINATION = ROOT / "test-reports/code-previews"

TOKENS = re.compile(
    r'//.*|"(?:[^"\\]|\\.)*"|\b(?:if|else|return|new|null|true|false|void|int|long)\b'
    r'|\b[A-Z][A-Z_a-z0-9]*\b|[0-9]+|\s+|[A-Za-z_$][\w$]*|.'
)
COLORS = {
    "plain": "#e0ebfc",
    "comment": "#9ab0a3",
    "string": "#a9dc9f",
    "control": "#d4b8f2",
    "type": "#9ed5ff",
    "number": "#ffca91",
}


def font(size):
    windows = Path(os.environ.get("WINDIR", "C:/Windows")) / "Fonts/consola.ttf"
    return ImageFont.truetype(str(windows) if windows.exists() else "DejaVuSansMono.ttf", size)


def color(token):
    if token.startswith("//"):
        return COLORS["comment"]
    if token.startswith('"'):
        return COLORS["string"]
    if token in {"if", "else", "return", "new", "null", "true", "false", "void", "int", "long"}:
        return COLORS["control"]
    if token[:1].isupper():
        return COLORS["type"]
    if token.isdigit():
        return COLORS["number"]
    return COLORS["plain"]


def excerpt(source, first, last):
    lines = source.read_text(encoding="utf-8").splitlines()
    start = next(index for index, line in enumerate(lines) if first in line)
    stop = next(index for index, line in enumerate(lines[start:], start) if last in line)
    return start + 1, textwrap.dedent("\n".join(lines[start:stop + 1])).expandtabs(4).splitlines()


def render(source_name, filename, first, last):
    line_number, lines = excerpt(SOURCE / source_name, first, last)
    code_font = font(22)
    header_font = font(19)
    width = max(820, int(max(code_font.getlength(line) for line in lines)) + 146)
    height = 122 + 30 * len(lines)
    image = Image.new("RGB", (width, height), "#101728")
    draw = ImageDraw.Draw(image)
    draw.rounded_rectangle((12, 12, width - 12, height - 12), radius=16, fill="#172135", outline="#354762")
    draw.text((33, 34), source_name, fill="#d8e6ff", font=header_font)
    draw.line((33, 67, width - 33, 67), fill="#384b69")
    for offset, line in enumerate(lines):
        y = 83 + 30 * offset
        draw.text((38, y + 2), str(line_number + offset), fill="#92a9ce", font=header_font)
        x = 108
        for match in TOKENS.finditer(line):
            token = match.group()
            draw.text((x, y), token, fill=color(token), font=code_font)
            x += code_font.getlength(token)
    image.save(DESTINATION / filename, optimize=True)


if __name__ == "__main__":
    DESTINATION.mkdir(parents=True, exist_ok=True)
    render("CircuitBreaker.java", "breaker-generation.png", "if (generation !=", "transitionTo(thresholdReached()")
    render("Bulkhead.java", "bulkhead-completion.png", "CallFuture<T> source =", "return result;")
