#!/usr/bin/env python3
"""Voxel Sway MOD Icon Candidates — Round 1 (OBJECT / Subject-Max Pure Pixel Art).

Follows kuronami-mods/knowledge/LOGO_PLAYBOOK.md strictly:
- Classification: OBJECT (Subject-Max) -> single iconic vanilla swaying subject filling 75-88% of frame
- Pure pixel art ONLY: explicit discrete 18x18-24x24 pixel grids scaled by integer NEAREST into 512x512
- NO PIL vector line-art, smooth ellipses/polygons, baked rounded corners, rings, or radial glows
- 1px drop shadow only where needed; crisp 48px legibility across dark and light surfaces
"""

from __future__ import annotations

from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
BRANDING = ROOT / "branding"
SIZE = 512


def make_flat_bg(top_rgb: tuple[int, int, int], bot_rgb: tuple[int, int, int] | None = None) -> Image.Image:
    """Create full-bleed 512x512 square background (flat or subtle top-to-bottom value slope)."""
    if bot_rgb is None:
        return Image.new("RGBA", (SIZE, SIZE), (*top_rgb, 255))
    bg = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 255))
    px = bg.load()
    for y in range(SIZE):
        t = y / (SIZE - 1)
        r = round(top_rgb[0] * (1 - t) + bot_rgb[0] * t)
        g = round(top_rgb[1] * (1 - t) + bot_rgb[1] * t)
        b = round(top_rgb[2] * (1 - t) + bot_rgb[2] * t)
        for x in range(SIZE):
            px[x, y] = (r, g, b, 255)
    return bg


def make_transparent_bg() -> Image.Image:
    """Create full-bleed transparent 512x512 canvas."""
    return Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))


def draw_pixel_grid(rows: list[str], palette: dict[str, tuple[int, int, int, int]]) -> Image.Image:
    """Rasterize a discrete ASCII pixel grid into an exact RGBA sprite."""
    h = len(rows)
    w = len(rows[0])
    img = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    px = img.load()
    for y, row in enumerate(rows):
        if len(row) != w:
            raise ValueError(f"Row {y} length {len(row)} != {w}")
        for x, ch in enumerate(row):
            if ch not in palette:
                raise KeyError(f"Unknown palette symbol {ch!r} at ({x}, {y})")
            px[x, y] = palette[ch]
    return img


def compose_subject(
    sprite: Image.Image,
    bg: Image.Image,
    scale: int,
    shadow_rgba: tuple[int, int, int, int] | None = (10, 14, 24, 150),
    shadow_offset_cells: tuple[int, int] = (0, 1),
    crop_to_bbox: bool = True,
) -> tuple[Image.Image, tuple[float, float]]:
    """Scale pixel-art sprite by integer NEAREST and center cleanly on bg.

    Returns (final_512_image, (bbox_width_pct, bbox_height_pct)).
    """
    work = sprite.crop(sprite.getbbox()) if crop_to_bbox and sprite.getbbox() else sprite
    sw, sh = work.size
    big = work.resize((sw * scale, sh * scale), Image.NEAREST)
    x0 = (SIZE - big.width) // 2
    y0 = (SIZE - big.height) // 2

    canvas = bg.copy()
    if shadow_rgba is not None:
        alpha = big.split()[3]
        sh_img = Image.new("RGBA", big.size, shadow_rgba)
        sh_img.putalpha(alpha.point(lambda a: round(a * shadow_rgba[3] / 255)))
        canvas.alpha_composite(
            sh_img,
            (x0 + shadow_offset_cells[0] * scale, y0 + shadow_offset_cells[1] * scale),
        )

    canvas.alpha_composite(big, (x0, y0))
    bbox_w_pct = big.width / SIZE * 100.0
    bbox_h_pct = big.height / SIZE * 100.0
    return canvas, (bbox_w_pct, bbox_h_pct)


def build_cand_a_crimson_banner() -> tuple[Image.Image, tuple[float, float]]:
    """A: Wind-Billowing Crimson & Gold Vanilla Banner (22x22 -> scale 23) on Sky Blue."""
    pal = {
        ".": (0, 0, 0, 0),
        "O": (36, 16, 20, 255),     # crisp dark outline
        "W": (126, 80, 44, 255),    # oak pole mid
        "w": (176, 120, 68, 255),   # oak pole highlight
        "d": (78, 44, 22, 255),     # oak pole shadow
        "G": (254, 212, 70, 255),   # bright gold trim / finial
        "g": (214, 154, 34, 255),   # shaded gold trim
        "H": (240, 66, 66, 255),    # sunlit scarlet cloth
        "R": (198, 34, 44, 255),    # mid crimson cloth
        "S": (138, 18, 32, 255),    # deep fold shadow
        "B": (236, 250, 255, 255),  # crisp sky wind dash
    }
    # 19x19 active subject -> 19*23 = 437px (85.4%)
    grid = [
        ".OGGO..............",
        "OGGGGO.............",
        ".OwWO..............",
        ".OwWOOOOOOOOOO.....",
        ".OwWOGGGGGGGGGGO...",
        ".OwWOHHHHHHHHRRRGO.",
        ".OwWOHHRRGGRRRRRSGO",
        ".OwWOHRRGGGGSRSSSGO",
        ".OwWOHHRRGGRRSSSSGO",
        ".OwWORRRSSRSSSSSSGO",
        ".OwWOGGGGGGGSSRRGO.",
        ".OwWOOOOOOOOOGGGO..",
        ".OwWO........OOOO..",
        ".OwWO.....BBBB.....",
        ".OwWO..............",
        ".OwWO...BBB........",
        ".OwWO..............",
        ".OdWO..............",
        ".OOOO..............",
    ]
    spr = draw_pixel_grid(grid, pal)
    bg = make_flat_bg((92, 172, 238), (114, 190, 246))
    return compose_subject(spr, bg, scale=23, shadow_rgba=(22, 56, 98, 130), shadow_offset_cells=(0, 1))


def build_cand_b_golden_lantern() -> tuple[Image.Image, tuple[float, float]]:
    """B: Swinging Chain & Warm Golden Lantern (18x18 -> scale 25) on Midnight Navy."""
    pal = {
        ".": (0, 0, 0, 0),
        "O": (10, 14, 26, 255),     # deep forge outline
        "I": (108, 126, 154, 255),  # iron mid (high contrast vs midnight navy)
        "i": (168, 188, 214, 255),  # iron top/left rim highlight
        "D": (58, 70, 92, 255),     # iron shadow
        "Y": (255, 248, 192, 255),  # incandescent flame core
        "A": (255, 196, 62, 255),   # warm amber glow
        "F": (236, 124, 28, 255),   # warm orange edge
        "S": (255, 224, 118, 255),  # wind spark glint
    }
    # 16x17 active subject * scale 25 -> 400x425 (78.1% x 83.0%)
    grid = [
        "OOOO............",
        "OiIO............",
        ".OIDOO..........",
        "..OOiIO.........",
        "...OIDOO........",
        "...OOOOOOO......",
        "..OiiIIIIIO.....",
        ".OiiIIIIIIDO....",
        "..OOIIIIIOO.....",
        "..OIAFFFAAO.....",
        "..OIAYYYAADO....",
        "..OIAYYYAADO....",
        "..OIFAAAAFDO....",
        "...OIFAAFFDO..SS",
        "...OIIIDDDDO....",
        "....OIIIII0O.S..".replace("0", "O"),
        ".....OOOOOO.....",
    ]
    spr = draw_pixel_grid(grid, pal)
    bg = make_flat_bg((18, 25, 48), (26, 36, 68))
    return compose_subject(spr, bg, scale=25, shadow_rgba=(6, 9, 20, 175), shadow_offset_cells=(0, 1))


def build_cand_c_white_blue_banner() -> tuple[Image.Image, tuple[float, float]]:
    """C: Fluttering White & Royal-Blue Heraldic Banner (22x22 -> scale 23) on Transparent Ground."""
    pal = {
        ".": (0, 0, 0, 0),
        "O": (20, 30, 52, 255),     # crisp navy-slate outline (reads on dark & light!)
        "P": (188, 202, 222, 255),  # silver-iron pole
        "p": (118, 134, 160, 255),  # shaded pole
        "W": (248, 252, 255, 255),  # bright white banner wool
        "L": (200, 222, 248, 255),  # cool shadow fold white
        "B": (42, 114, 228, 255),   # royal cobalt emblem
        "b": (26, 76, 172, 255),    # deep cobalt fold
        "C": (96, 214, 255, 255),   # sky breeze streak
    }
    # 19x19 active subject * scale 23 -> 437x437 (85.4% x 85.4%)
    grid = [
        ".OOO...............",
        ".OPpO..............",
        ".OPpOOOOOOOOOO.....",
        ".OPpOWWWWWWWBBOOO..",
        ".OPpOWWWBBBBWWWWWO.",
        ".OPpOWWBBBBBBWWWBO.",
        ".OPpOWWWBBBBLLLLBO.",
        ".OPpOWWWWWLLLLbbbO.",
        ".OPpOLLLbbbLLLLbO..",
        ".OPpOOLLLLbbOOOO...",
        ".OPpO.OOOOOO..CCCC.",
        ".OPpO..............",
        ".OPpO....CCC.......",
        ".OPpO..............",
        ".OPpO..............",
        ".OPpO..............",
        ".OPpO..............",
        ".OppO..............",
        ".OOO...............",
    ]
    spr = draw_pixel_grid(grid, pal)
    bg = make_transparent_bg()
    return compose_subject(spr, bg, scale=23, shadow_rgba=(12, 18, 32, 115), shadow_offset_cells=(0, 1))


def build_cand_d_soul_lantern() -> tuple[Image.Image, tuple[float, float]]:
    """D: Swinging Soul Lantern with Cyan Flame Core (18x18 -> scale 26) on Deep Slate."""
    pal = {
        ".": (0, 0, 0, 0),
        "O": (12, 16, 22, 255),     # dark iron outline
        "I": (98, 116, 140, 255),   # iron mid (clear separation vs slate)
        "i": (156, 176, 202, 255),  # iron highlight
        "D": (52, 62, 78, 255),     # iron shadow
        "W": (236, 255, 255, 255),  # pure soul-white core
        "C": (68, 238, 234, 255),   # bright soul-cyan
        "T": (22, 162, 182, 255),   # deep soul-teal glass
    }
    # 16x16 active subject * scale 26 -> 416x416 (81.2% x 81.2%)
    grid = [
        "......OOOO......",
        "......OiIO......",
        ".....OIDOO......",
        "....OOiIO.......",
        "...OOOOOOO......",
        "..OiiIIIIIO.....",
        ".OiIIIIIIDOO....",
        "..OOIIIIIOO.....",
        "..OITCCCCTDO....",
        "..OICWWWWCDO....",
        "..OICWWWWCDO....",
        "..OITCCCCTDO....",
        "...OITTTTDO...CC",
        "...OIIIIIDDO....",
        "....OIIIIOO..C..",
        ".....OOOOO......",
    ]
    spr = draw_pixel_grid(grid, pal)
    bg = make_flat_bg((24, 33, 40), (32, 43, 52))
    return compose_subject(spr, bg, scale=26, shadow_rgba=(6, 10, 14, 180), shadow_offset_cells=(0, 1))


def build_cand_e_banner_and_lantern() -> tuple[Image.Image, tuple[float, float]]:
    """E: Unified Wind — Fluttering Pennant + Swinging Lantern on Post (24x24 -> scale 21) on Dusk Slate."""
    pal = {
        ".": (0, 0, 0, 0),
        "O": (20, 16, 26, 255),     # crisp dark outline
        "P": (126, 84, 50, 255),    # timber post
        "p": (176, 124, 74, 255),   # timber highlight
        "I": (110, 124, 148, 255),  # iron bracket/cap
        "i": (162, 178, 202, 255),  # iron highlight
        "R": (228, 56, 58, 255),    # scarlet pennant
        "r": (162, 28, 40, 255),    # shaded pennant
        "G": (254, 208, 72, 255),   # gold trim / flame
        "Y": (255, 248, 198, 255),  # lantern core
        "A": (236, 134, 38, 255),   # warm amber
    }
    # 20x20 active subject * scale 21 -> 420x420 (82.0% x 82.0%)
    grid = [
        ".OOO................",
        "OGGGO...............",
        ".OpPOOOOOOOOO.......",
        ".OpPORRRRRRGGGOO....",
        ".OpPORRRRRRrrrrGOO..",
        ".OpPOGGGGGGrrrrrrGO.",
        ".OpPOOOOOOOrrrrrGOO.",
        ".OpPO......OOOOOO...",
        ".OpPOiiiiIIIIO......",
        ".OpPOOOOOOiOO.......",
        ".OpPO.....OIiO......",
        ".OpPO......OIIIO....",
        ".OpPO.....OiiIIIO...",
        ".OpPO.....OIGYYAGO..",
        ".OpPO.....OIAYYAGO..",
        ".OpPO......OIAAAGO..",
        ".OpPO......OIIIIIO..",
        ".OpPO.......OOOOO...",
        ".OpPO...............",
        ".OOOO...............",
    ]
    spr = draw_pixel_grid(grid, pal)
    bg = make_flat_bg((44, 34, 58), (68, 46, 68))
    return compose_subject(spr, bg, scale=21, shadow_rgba=(12, 8, 18, 165), shadow_offset_cells=(0, 1))


def build_cand_f_billowing_cape() -> tuple[Image.Image, tuple[float, float]]:
    """F: Wind-Billowing Player Cape with Voxel Stepped Hem (20x20 -> scale 24) on Crisp Teal."""
    pal = {
        ".": (0, 0, 0, 0),
        "O": (28, 14, 24, 255),     # crisp deep-plum outline
        "G": (254, 214, 74, 255),   # gold clasp & heraldic crest
        "g": (210, 150, 34, 255),   # shaded gold
        "H": (244, 72, 72, 255),    # sunlit crimson cape highlight
        "R": (198, 32, 48, 255),    # main crimson cape
        "S": (134, 18, 36, 255),    # deep fold shadow
        "W": (236, 252, 250, 255),  # crisp breeze highlight
    }
    # 17x17 active subject * scale 24 -> 408x408 (79.7% x 79.7%)
    grid = [
        ".OOOOOOOOO.......",
        "OGGHHHHHGGO......",
        "OGGHRRRRGGRO.....",
        ".OOHHRRRRRO......",
        "..OHHRRRRRO......",
        "..OHHRGGRRRO.....",
        "...OHRGGGGRRO....",
        "...OHRRGGRRRRO...",
        "....OHRRSRRRRRO..",
        "....OHRRSSRRRRRO.",
        ".....OHRSSSRRRRRO",
        ".....OHRRSSSRRRGO",
        "......OHRRSSSSGGO",
        "......OHRRGGGGGO.",
        ".......OGGGOOOO..",
        ".......OOOO...WWW",
        "...........WW....",
    ]
    spr = draw_pixel_grid(grid, pal)
    bg = make_flat_bg((42, 168, 164), (60, 190, 184))
    return compose_subject(spr, bg, scale=24, shadow_rgba=(14, 62, 62, 145), shadow_offset_cells=(0, 1))


def build_candidates() -> list[tuple[str, str, str, Image.Image, tuple[float, float]]]:
    specs = [
        ("voxel_sway_cand_1_512.png", "A: Crimson & Gold Banner", "Sky Blue + Stepped Billowing Flag (22x22->512)", build_cand_a_crimson_banner()),
        ("voxel_sway_cand_2_512.png", "B: Swinging Golden Lantern", "Midnight Navy + Chain & Warm Flame (18x18->512)", build_cand_b_golden_lantern()),
        ("voxel_sway_cand_3_512.png", "C: White & Blue Heraldic Banner", "Transparent + Breeze-Swept Banner (22x22->512)", build_cand_c_white_blue_banner()),
        ("voxel_sway_cand_4_512.png", "D: Swinging Soul Lantern", "Deep Slate + Cyan Soul Flame (18x18->512)", build_cand_d_soul_lantern()),
        ("voxel_sway_cand_5_512.png", "E: Pennant & Lantern in Wind", "Dusk Plum + Unified Swaying Pair (24x24->512)", build_cand_e_banner_and_lantern()),
        ("voxel_sway_cand_6_512.png", "F: Billowing Player Cape", "Crisp Teal + Stepped Voxel Cape (20x20->512)", build_cand_f_billowing_cape()),
    ]
    return [(f, t, s, img, bbox) for f, t, s, (img, bbox) in specs]


def make_contact_sheet(cands: list[tuple[str, str, str, Image.Image, tuple[float, float]]]) -> Path:
    cols = 3
    rows = 2
    cell_w, cell_h = 468, 430
    header = 74
    sheet = Image.new("RGBA", (cols * cell_w + 32, rows * cell_h + header + 24), (20, 22, 28, 255))
    draw = ImageDraw.Draw(sheet)

    try:
        font_title = ImageFont.truetype("/System/Library/Fonts/Helvetica.ttc", 22)
        font_sub = ImageFont.truetype("/System/Library/Fonts/Helvetica.ttc", 14)
        font_sm = ImageFont.truetype("/System/Library/Fonts/Helvetica.ttc", 12)
    except Exception:
        font_title = font_sub = font_sm = ImageFont.load_default()

    draw.text((24, 16), "Voxel Sway MOD Icon Candidates — Round 1 (OBJECT / Subject-Max Pixel Art)", fill=(244, 246, 252, 255), font=font_title)
    draw.text(
        (24, 44),
        "Pure Integer NEAREST Pixel Grids | Subject 75-88% | Sharp Square 512x512 | 96px & 48px (Dark/Light) Insets",
        fill=(164, 174, 192, 255),
        font=font_sub,
    )

    for idx, (fname, title, subtitle, img, (bw, bh)) in enumerate(cands):
        out_file = BRANDING / fname
        img.save(out_file)

        r, c = divmod(idx, cols)
        x0 = 16 + c * cell_w
        y0 = header + r * cell_h

        draw.rectangle(
            [x0 + 6, y0 + 6, x0 + cell_w - 6, y0 + cell_h - 6],
            fill=(30, 33, 42, 255),
            outline=(58, 64, 78, 255),
        )

        # Draw neutral backing behind transparent previews so transparent edges remain crisp
        mx, my, msz = x0 + 22, y0 + 22, 280
        draw.rectangle([mx, my, mx + msz - 1, my + msz - 1], fill=(42, 46, 56, 255))
        sheet.alpha_composite(img.resize((msz, msz), Image.LANCZOS), (mx, my))

        # 96px inset
        ix = mx + msz + 22
        iy96 = my + 10
        draw.rectangle([ix, iy96, ix + 95, iy96 + 95], fill=(42, 46, 56, 255))
        sheet.alpha_composite(img.resize((96, 96), Image.LANCZOS), (ix, iy96))
        draw.text((ix, iy96 + 102), "96px", fill=(176, 184, 198, 255), font=font_sm)

        # 48px insets on dark and light swatches
        iy48 = iy96 + 134
        draw.rectangle([ix - 6, iy48 - 6, ix + 54, iy48 + 54], fill=(18, 20, 26, 255))
        sheet.alpha_composite(img.resize((48, 48), Image.LANCZOS), (ix, iy48))
        draw.rectangle([ix + 60, iy48 - 6, ix + 120, iy48 + 54], fill=(238, 240, 244, 255))
        sheet.alpha_composite(img.resize((48, 48), Image.LANCZOS), (ix + 66, iy48))
        draw.text((ix, iy48 + 60), "48px (dark / light)", fill=(176, 184, 198, 255), font=font_sm)
        draw.text((ix, iy48 + 80), f"bbox: {bw:.1f}% x {bh:.1f}%", fill=(140, 210, 175, 255), font=font_sm)

        draw.text((mx, my + msz + 18), title, fill=(246, 248, 254, 255), font=font_sub)
        draw.text((mx, my + msz + 40), subtitle, fill=(154, 186, 218, 255), font=font_sm)
        draw.text((mx, my + msz + 58), f"file: {fname}", fill=(130, 140, 158, 255), font=font_sm)

    sheet_path = BRANDING / "voxel_sway_contact_sheet.png"
    sheet.save(sheet_path)
    return sheet_path


def deploy_provisional_injar(cand1_img: Image.Image) -> Path:
    icon_256 = cand1_img.resize((256, 256), Image.NEAREST)
    dest = ROOT / "common/src/main/resources/voxel_sway.png"
    dest.parent.mkdir(parents=True, exist_ok=True)
    icon_256.save(dest)
    return dest


if __name__ == "__main__":
    BRANDING.mkdir(parents=True, exist_ok=True)
    cands = build_candidates()
    for fname, title, _, _, (bw, bh) in cands:
        assert 75.0 <= bw <= 88.0 and 75.0 <= bh <= 88.0, f"{fname} bbox out of 75-88% range: {bw:.1f}% x {bh:.1f}%"
        print(f"{fname}: bbox {bw:.1f}% x {bh:.1f}%")
    sheet_path = make_contact_sheet(cands)
    injar_path = deploy_provisional_injar(cands[0][3])
    print(f"Generated {len(cands)} candidates + {sheet_path} + provisional {injar_path}")
