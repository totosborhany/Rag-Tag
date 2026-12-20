"""
Converts blackbox_tests/TEST_SPECIFICATION.md into a print-ready PDF
(blackbox_tests/TEST_SPECIFICATION.pdf) using Python Markdown, PyCairo
(for crisp PNG state diagrams), and LibreOffice headless export.
"""

from __future__ import annotations

import base64
import math
import re
import subprocess
import tempfile
from pathlib import Path

import cairo
import markdown

BASE_DIR = Path(__file__).resolve().parent
SPEC_MD = BASE_DIR / "TEST_SPECIFICATION.md"
OUT_PDF = BASE_DIR / "TEST_SPECIFICATION.pdf"


def _draw_rounded_box(
    ctx: cairo.Context,
    x: float,
    y: float,
    w: float,
    h: float,
    label: str,
    fill_rgb: tuple[float, float, float],
    stroke_rgb: tuple[float, float, float] = (0.145, 0.388, 0.922),
) -> None:
    r = 8.0
    ctx.new_sub_path()
    ctx.arc(x + w - r, y + r, r, -math.pi / 2, 0)
    ctx.arc(x + w - r, y + h - r, r, 0, math.pi / 2)
    ctx.arc(x + r, y + h - r, r, math.pi / 2, math.pi)
    ctx.arc(x + r, y + r, r, math.pi, 3 * math.pi / 2)
    ctx.close_path()

    ctx.set_source_rgb(*fill_rgb)
    ctx.fill_preserve()
    ctx.set_source_rgb(*stroke_rgb)
    ctx.set_line_width(1.6)
    ctx.stroke()

    ctx.select_font_face("DejaVu Sans", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD)
    ctx.set_font_size(11.5)
    ext = ctx.text_extents(label)
    tx = x + (w - ext.width) / 2 - ext.x_bearing
    ty = y + (h - ext.height) / 2 - ext.y_bearing
    ctx.set_source_rgb(0.118, 0.161, 0.231)
    ctx.move_to(tx, ty)
    ctx.show_text(label)


def _draw_arrow(
    ctx: cairo.Context,
    x1: float,
    y1: float,
    x2: float,
    y2: float,
    label: str = "",
    label_dy: float = -7.0,
) -> None:
    ctx.set_source_rgb(0.278, 0.333, 0.412)
    ctx.set_line_width(1.5)
    ctx.move_to(x1, y1)
    ctx.line_to(x2, y2)
    ctx.stroke()

    angle = math.atan2(y2 - y1, x2 - x1)
    head_len = 8.0
    head_angle = math.pi / 7
    ctx.move_to(x2, y2)
    ctx.line_to(x2 - head_len * math.cos(angle - head_angle), y2 - head_len * math.sin(angle - head_angle))
    ctx.line_to(x2 - head_len * math.cos(angle + head_angle), y2 - head_len * math.sin(angle + head_angle))
    ctx.close_path()
    ctx.fill()

    if label:
        ctx.select_font_face("DejaVu Sans", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_NORMAL)
        ctx.set_font_size(9.5)
        ext = ctx.text_extents(label)
        mx = (x1 + x2) / 2 - ext.width / 2 - ext.x_bearing
        my = (y1 + y2) / 2 + label_dy
        # Subtle white halo behind label for readability over lines
        ctx.set_source_rgb(1.0, 1.0, 1.0)
        ctx.rectangle(mx - 2, my - ext.height - 2, ext.width + 4, ext.height + 4)
        ctx.fill()
        ctx.set_source_rgb(0.278, 0.333, 0.412)
        ctx.move_to(mx, my)
        ctx.show_text(label)


def _render_diagram_png(mermaid_src: str, out_path: Path) -> tuple[int, int]:
    scale = 2
    if "TokenRotated" in mermaid_src:
        w, h = 820, 210
        surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, w * scale, h * scale)
        ctx = cairo.Context(surf)
        ctx.scale(scale, scale)
        ctx.set_source_rgb(1, 1, 1)
        ctx.paint()

        _draw_rounded_box(ctx, 20, 28, 150, 40, "Unauthenticated", (0.97, 0.98, 0.99))
        _draw_arrow(ctx, 170, 48, 285, 48, "register / login")
        _draw_rounded_box(ctx, 285, 28, 150, 40, "Authenticated", (0.86, 0.99, 0.91), (0.09, 0.64, 0.29))
        _draw_arrow(ctx, 435, 48, 565, 48, "POST /refresh")
        _draw_rounded_box(ctx, 565, 28, 155, 40, "TokenRotated", (0.93, 0.96, 1.0))

        _draw_arrow(ctx, 642, 68, 642, 138, "logout / replay (401)", label_dy=0)
        _draw_rounded_box(ctx, 540, 138, 225, 40, "Unauthenticated (Revoked)", (0.99, 0.89, 0.89), (0.86, 0.15, 0.15))

        _draw_arrow(ctx, 360, 68, 360, 138, "PUT /password (200)", label_dy=0)
        _draw_rounded_box(ctx, 285, 138, 155, 40, "PasswordUpdated", (0.93, 0.96, 1.0))

        _draw_arrow(ctx, 285, 58, 170, 148, "DELETE /users/me", label_dy=-6)
        _draw_rounded_box(ctx, 20, 138, 150, 40, "Deleted (204)", (0.99, 0.89, 0.89), (0.86, 0.15, 0.15))

    elif "EmptyLibrary" in mermaid_src:
        w, h = 760, 185
        surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, w * scale, h * scale)
        ctx = cairo.Context(surf)
        ctx.scale(scale, scale)
        ctx.set_source_rgb(1, 1, 1)
        ctx.paint()

        _draw_rounded_box(ctx, 20, 28, 140, 40, "EmptyLibrary", (0.97, 0.98, 0.99))
        _draw_arrow(ctx, 160, 48, 280, 48, "POST /documents (201)")
        _draw_rounded_box(ctx, 280, 28, 140, 40, "Ingested", (0.86, 0.99, 0.91), (0.09, 0.64, 0.29))
        _draw_arrow(ctx, 420, 48, 550, 48, "DELETE /{id} (204)")
        _draw_rounded_box(ctx, 550, 28, 185, 40, "Deleted (GET -> 404)", (0.99, 0.89, 0.89), (0.86, 0.15, 0.15))

        _draw_arrow(ctx, 350, 68, 350, 125, "User B GET/DELETE", label_dy=0)
        _draw_rounded_box(ctx, 240, 125, 220, 38, "Isolation Blocked (404)", (0.99, 0.95, 0.78), (0.85, 0.47, 0.02))

    else:
        w, h = 820, 195
        surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, w * scale, h * scale)
        ctx = cairo.Context(surf)
        ctx.scale(scale, scale)
        ctx.set_source_rgb(1, 1, 1)
        ctx.paint()

        _draw_rounded_box(ctx, 15, 28, 115, 38, "Created", (0.97, 0.98, 0.99))
        _draw_arrow(ctx, 130, 47, 245, 47, "Docs + /messages")
        _draw_rounded_box(ctx, 245, 28, 135, 38, "StreamedSSE", (0.86, 0.99, 0.91), (0.09, 0.64, 0.29))
        _draw_arrow(ctx, 380, 47, 485, 47, "Repeat query")
        _draw_rounded_box(ctx, 485, 28, 125, 38, "CachedHit", (0.93, 0.96, 1.0))
        _draw_arrow(ctx, 610, 47, 680, 47, "DEL /cache")
        _draw_rounded_box(ctx, 680, 28, 125, 38, "Deleted (204)", (0.99, 0.89, 0.89), (0.86, 0.15, 0.15))

        _draw_arrow(ctx, 72, 66, 72, 132, "0 docs (404)", label_dy=0)
        _draw_rounded_box(ctx, 15, 132, 125, 38, "ErrorNoDocs", (0.99, 0.89, 0.89), (0.86, 0.15, 0.15))

        _draw_arrow(ctx, 515, 66, 360, 132, "DEL ASSISTANT (403)", label_dy=-4)
        _draw_rounded_box(ctx, 245, 132, 145, 38, "Forbidden (403)", (0.99, 0.95, 0.78), (0.85, 0.47, 0.02))

        _draw_arrow(ctx, 548, 66, 548, 132, "DEL USER msg (204)", label_dy=0)
        _draw_rounded_box(ctx, 475, 132, 150, 38, "PairDeleted (204)", (0.93, 0.96, 1.0))

    surf.write_to_png(str(out_path))
    return w, h


def build_html(md_text: str, tmp_dir: Path) -> str:
    idx = 0

    def _replace_mermaid(match: re.Match[str]) -> str:
        nonlocal idx
        idx += 1
        img_path = tmp_dir / f"diagram_{idx}.png"
        w, h = _render_diagram_png(match.group(1), img_path)
        b64 = base64.b64encode(img_path.read_bytes()).decode("ascii")
        return (
            f'<p style="text-align: center;">'
            f'<img src="data:image/png;base64,{b64}" width="{int(w * 0.85)}" height="{int(h * 0.85)}" alt="State Diagram {idx}"/>'
            f"</p>"
        )

    processed_md = re.sub(r"```mermaid\s*\n(.*?)```", _replace_mermaid, md_text, flags=re.DOTALL)
    body_html = markdown.markdown(processed_md, extensions=["tables", "fenced_code"])

    return f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<title>RAG Hub — Black-Box Test Specification</title>
<style>
  @page {{ size: A4 landscape; margin: 14mm; }}
  body {{
    font-family: "DejaVu Sans", Arial, sans-serif;
    font-size: 10pt;
    line-height: 1.45;
    color: #1e293b;
  }}
  h1 {{ color: #0f172a; border-bottom: 2px solid #2563eb; padding-bottom: 6px; font-size: 17pt; }}
  h2 {{ color: #1d4ed8; margin-top: 18px; font-size: 13pt; page-break-after: avoid; }}
  h3 {{ color: #334155; margin-top: 12px; font-size: 11pt; page-break-after: avoid; }}
  table {{
    width: 100%;
    border-collapse: collapse;
    margin: 8px 0 14px 0;
    font-size: 8.8pt;
    border: 1px solid #94a3b8;
  }}
  tr {{ page-break-inside: avoid; }}
  th, td {{
    border: 1px solid #cbd5e1;
    padding: 5px 7px;
    text-align: left;
    vertical-align: top;
  }}
  th {{ background-color: #1e3a8a; color: #ffffff; font-weight: 600; }}
  tr:nth-child(even) td {{ background-color: #f8fafc; }}
  code {{
    font-family: "DejaVu Sans Mono", monospace;
    background: #f1f5f9;
    padding: 1px 4px;
    border-radius: 3px;
    font-size: 8.3pt;
  }}
  .diagram-box {{ margin: 8px 0 14px 0; text-align: center; page-break-inside: avoid; }}
</style>
</head>
<body>
{body_html}
</body>
</html>
"""


def main() -> None:
    md_text = SPEC_MD.read_text(encoding="utf-8")

    with tempfile.TemporaryDirectory() as tmpdir:
        tmp_path = Path(tmpdir)
        html_text = build_html(md_text, tmp_path)
        html_file = tmp_path / "TEST_SPECIFICATION.html"
        html_file.write_text(html_text, encoding="utf-8")

        lo_profile = tmp_path / "lo_profile"
        subprocess.run(
            [
                "libreoffice",
                f"-env:UserInstallation={lo_profile.as_uri()}",
                "--headless",
                "--convert-to",
                "pdf",
                "--outdir",
                str(BASE_DIR),
                str(html_file),
            ],
            check=True,
        )

    print(f"Generated PDF: {OUT_PDF}")


if __name__ == "__main__":
    main()
