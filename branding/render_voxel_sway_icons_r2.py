#!/usr/bin/env python3
"""Voxel Sway MOD Icon Candidates — Round 2 (32x32 Mastercrafted Pixel Art -> 512x512).

Direction locked to Round 1 F feedback:
  Vibrant teal ground + billowing crimson & gold cape with horizontal shoulder clasp
  and dramatic wind motion (sweeping S-wave billow, layered 2px->1px pixel wind gusts).

Craft discipline (LOGO_PLAYBOOK.md OBJECT / Subject-Max):
- Pure 32x32 discrete pixel art scaled 16x NEAREST -> 512x512 sharp square (no baked rounding).
- Zero PIL vector line-art, zero anti-aliasing, zero radial glows or ring badges.
- Faithful Round 1 F rich crimson/gold palette + crisp sel-out outline + 1px drop shadow.
- Generates 4 distinct wind variations (R2-A through R2-D) and presents ALL 4 without culling.
"""

from __future__ import annotations

import math
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
BRANDING = ROOT / "branding"
GRID = 32
SCALE = 16
SIZE = GRID * SCALE  # 512

RGB = tuple[int, int, int]

COL_RED_HI   = (244, 72, 72)    # sunlit fold crest & left rim
COL_RED_MID  = (202, 32, 48)    # signature R1-F royal crimson (dominant body)
COL_RED_LO   = (146, 18, 38)    # deep drape valley shadow
COL_RED_DK   = (96, 12, 30)     # underside curl / voxel edge thickness

COL_GOLD_HI  = (255, 238, 124)  # bright gold glint
COL_GOLD_MID = (254, 206, 62)   # rich gold clasp, emblem, and hem trim
COL_GOLD_LO  = (206, 138, 28)   # shaded gold fold
COL_GOLD_DK  = (146, 86, 20)    # underside gold thickness

COL_WIND_HI  = (252, 255, 255)  # crisp pure-white gust core
COL_WIND_MID = (204, 250, 248)  # bright ice-aqua wind edge
COL_WIND_LO  = (124, 224, 222)  # fading teal-mist tail

COL_OUT_HI   = (58, 20, 36)     # selective upper outline
COL_OUT_LO   = (26, 10, 22)     # crisp dark-plum lower/side outline


def make_bg_32(top_rgb: RGB, bot_rgb: RGB) -> Image.Image:
    img = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 255))
    px = img.load()
    for y in range(GRID):
        t = y / (GRID - 1)
        r = round(top_rgb[0] * (1 - t) + bot_rgb[0] * t)
        g = round(top_rgb[1] * (1 - t) + bot_rgb[1] * t)
        b = round(top_rgb[2] * (1 - t) + bot_rgb[2] * t)
        for x in range(GRID):
            px[x, y] = (r, g, b, 255)
    return img


def put_px(px, x: int, y: int, rgb: RGB) -> None:
    if 0 <= x < GRID and 0 <= y < GRID:
        px[x, y] = (rgb[0], rgb[1], rgb[2], 255)


def rasterize_cape_vertical_shoulder(
    *,
    shoulder_cx: float,
    shoulder_y: float,
    drop_y: float,
    wind_push_x: float,
    width_top: float,
    width_bot: float,
    wave_x_amp: float,
    wave_y_amp: float,
    wave_freq: float,
    wave_phase: float,
    hem_lift: float,
    hem_tilt: float,
    step_quant: int = 0,
    show_underside_curl: bool = False,
) -> Image.Image:
    """Rasterize a true hanging cape anchored horizontally at the shoulders and blown right by wind."""
    canvas = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    px = canvas.load()
    zbuf = [[-1e9] * GRID for _ in range(GRID)]

    steps_u = 180
    steps_v = 120

    def eval_pt(u: float, v: float) -> tuple[float, float, float]:
        if step_quant > 0:
            u_q = round(u * step_quant) / step_quant
            billow_x = (u_q ** 1.45) * wind_push_x + (u_q ** 1.2) * wave_x_amp * math.sin(u_q * wave_freq * math.pi + wave_phase)
        else:
            billow_x = (u ** 1.45) * wind_push_x + (u ** 1.2) * wave_x_amp * math.sin(u * wave_freq * math.pi + wave_phase)

        cy = shoulder_y + u * drop_y - (u ** 2.15) * hem_lift
        cx = shoulder_cx + billow_x
        half_w = 0.5 * (width_top * (1.0 - u) + width_bot * u)

        tilt_rad = hem_tilt * (u ** 1.35)
        tx = math.cos(tilt_rad)
        ty = -math.sin(tilt_rad)

        fold_wave = math.sin(u * wave_freq * math.pi + wave_phase - v * 0.55)
        sx = cx + v * half_w * tx
        sy = cy + v * half_w * ty + (u ** 1.1) * wave_y_amp * fold_wave

        if u < 0.12:
            neck = (1.0 - u / 0.12) * max(0.0, 1.0 - (v / 0.65) ** 2) * 0.7
            sy += neck

        sz = fold_wave * (0.35 + 0.65 * u) - 0.18 * v
        return sx, sy, sz

    # Pass 1: 1px underside thickness
    for iu in range(steps_u + 1):
        u = iu / steps_u
        for iv in range(steps_v + 1):
            v = -1.0 + 2.0 * (iv / steps_v)
            sx, sy, sz = eval_pt(u, v)
            ix = round(sx)
            iy = round(sy) + 1
            if 0 <= ix < GRID and 0 <= iy < GRID and sz - 2.0 > zbuf[iy][ix]:
                zbuf[iy][ix] = sz - 2.0
                is_gold = (u >= 0.87) or (u <= 0.15 and abs(v) >= 0.58)
                px[ix, iy] = (*(COL_GOLD_DK if is_gold else COL_RED_DK), 255)

    if show_underside_curl:
        for iu in range(int(steps_u * 0.72), steps_u + 1):
            u = iu / steps_u
            for iv in range(int(steps_v * 0.45), steps_v + 1):
                v = -1.0 + 2.0 * (iv / steps_v)
                sx, sy, sz = eval_pt(u, v)
                ix = round(sx) - 1
                iy = round(sy) + 2
                if 0 <= ix < GRID and 0 <= iy < GRID and sz - 1.5 > zbuf[iy][ix]:
                    zbuf[iy][ix] = sz - 1.5
                    px[ix, iy] = (*(COL_GOLD_DK if u > 0.90 else COL_RED_DK), 255)

    # Pass 2: main crimson & gold cape surface
    eps = 0.02
    for iu in range(steps_u + 1):
        u = iu / steps_u
        for iv in range(steps_v + 1):
            v = -1.0 + 2.0 * (iv / steps_v)
            sx, sy, sz = eval_pt(u, v)
            ix = round(sx)
            iy = round(sy)
            if not (0 <= ix < GRID and 0 <= iy < GRID):
                continue
            if sz < zbuf[iy][ix] - 0.01:
                continue
            zbuf[iy][ix] = sz

            _, _, sz_u = eval_pt(min(1.0, u + eps), v)
            slope = (sz_u - sz) / eps
            fold_val = 0.48 + 0.30 * sz - 0.16 * slope - 0.22 * v

            is_clasp = (u <= 0.14 and abs(v) >= 0.56)
            is_hem_gold = (u >= 0.87)
            is_right_gold = (v >= 0.86 and u >= 0.70)
            du = (u - 0.43) / 0.16
            dv = v / 0.44
            is_emblem = (abs(du) + abs(dv)) <= 0.96

            if is_clasp or is_hem_gold or is_right_gold or is_emblem:
                if fold_val >= 0.72 or (is_clasp and v < 0):
                    col = COL_GOLD_HI
                elif fold_val >= 0.36:
                    col = COL_GOLD_MID
                else:
                    col = COL_GOLD_LO
            else:
                if v <= -0.74 and u >= 0.08 and u <= 0.86:
                    col = COL_RED_HI
                elif fold_val >= 0.76:
                    col = COL_RED_HI
                elif fold_val >= 0.34:
                    col = COL_RED_MID
                elif fold_val >= 0.14:
                    col = COL_RED_LO
                else:
                    col = COL_RED_DK

            px[ix, iy] = (*col, 255)

    return canvas


def draw_gale_stream(
    px,
    pts: list[tuple[int, int]],
    *,
    bold_range: tuple[float, float] = (0.35, 0.78),
    bold_dir: tuple[int, int] = (0, 1),
    curl_tip: bool = True,
    fade_end: bool = False,
) -> None:
    """Draw a bold, clean pixel-art wind gust stream (tapers 1px -> 2px core -> 1px tip/curl)."""
    n = len(pts)
    b0, b1 = bold_range
    dx, dy = bold_dir
    for i, (x, y) in enumerate(pts):
        t = i / max(1, n - 1)
        if t < 0.16:
            col = COL_WIND_LO
        elif t < 0.36:
            col = COL_WIND_MID
        elif fade_end and t > 0.88:
            col = COL_WIND_MID
        elif curl_tip and t > 0.88:
            col = COL_WIND_MID
        else:
            col = COL_WIND_HI
        put_px(px, x, y, col)
        if b0 <= t <= b1:
            put_px(px, x + dx, y + dy, COL_WIND_MID if col == COL_WIND_HI else COL_WIND_LO)


def draw_wind_dash(px, x: int, y: int, length: int, *, bright: bool = True) -> None:
    for i in range(length):
        if i == 0 and length >= 3:
            col = COL_WIND_LO
        elif i == length - 1 and bright:
            col = COL_WIND_HI
        else:
            col = COL_WIND_HI if bright else COL_WIND_MID
        put_px(px, x + i, y, col)


def compose_icon(
    cape_fg: Image.Image,
    wind_back: Image.Image,
    wind_front: Image.Image,
    bg_top: RGB,
    bg_bot: RGB,
    shadow_rgb: RGB,
    *,
    wind_shadow_on_cape: RGB = (112, 16, 36),
) -> Image.Image:
    """Layer: teal bg -> back wind -> 1px drop shadow -> sel-out cape -> subtle wind cast -> front wind."""
    bg = make_bg_32(bg_top, bg_bot)
    bpx = bg.load()
    cpx = cape_fg.load()

    for y in range(GRID - 1, 0, -1):
        for x in range(GRID):
            if cpx[x, y][3] == 0 and cpx[x, y - 1][3] > 0 and y + 1 < GRID:
                bpx[x, y + 1] = (*shadow_rgb, 255)

    bg.alpha_composite(wind_back)

    outline = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    opx = outline.load()
    for y in range(GRID):
        for x in range(GRID):
            if cpx[x, y][3] == 0:
                nb = []
                for nx, ny in ((x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)):
                    if 0 <= nx < GRID and 0 <= ny < GRID and cpx[nx, ny][3] > 0:
                        nb.append((nx, ny, cpx[nx, ny]))
                if nb:
                    below_bright = any(ny == y + 1 and (c[0] + c[1] + c[2]) > 420 for _, ny, c in nb)
                    opx[x, y] = (*(COL_OUT_HI if below_bright else COL_OUT_LO), 255)

    bg.alpha_composite(outline)
    bg.alpha_composite(cape_fg)

    wpx = wind_front.load()
    wsh = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wspx = wsh.load()
    for y in range(GRID - 1):
        for x in range(GRID):
            if wpx[x, y][3] > 0 and wpx[x, y + 1][3] == 0 and cpx[x, y + 1][3] > 0:
                wspx[x, y + 1] = (*wind_shadow_on_cape, 165)
    bg.alpha_composite(wsh)

    bg.alpha_composite(wind_front)
    return bg.resize((SIZE, SIZE), Image.Resampling.NEAREST)


def measure_stats(cape_fg: Image.Image, wind_back: Image.Image, wind_front: Image.Image) -> str:
    merged = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    merged.alpha_composite(wind_back)
    merged.alpha_composite(cape_fg)
    merged.alpha_composite(wind_front)
    bb = merged.getbbox()
    if not bb:
        return "empty"
    x0, y0, x1, y1 = bb
    w, h = x1 - x0, y1 - y0
    return f"bbox=({x0},{y0})-({x1},{y1}) {w}x{h} ({w/GRID*100:.0f}%x{h/GRID*100:.0f}%) L={x0} R={GRID-x1} T={y0} B={GRID-y1}"


# ===========================================================================
# R2-A: Classic F Glow-Up — Sweeping Crimson Cape + Full-Width Gale Swirls
# Foreground wind now sweeps cleanly ALL the way across the cape & exits right;
# balanced 3px margins around upper/lower curls!
# ===========================================================================
def build_r2_a() -> tuple[Image.Image, str]:
    cape = rasterize_cape_vertical_shoulder(
        shoulder_cx=10.5, shoulder_y=4.8,
        drop_y=19.8, wind_push_x=10.8,
        width_top=10.2, width_bot=12.4,
        wave_x_amp=1.9, wave_y_amp=1.2, wave_freq=1.65, wave_phase=0.35,
        hem_lift=2.8, hem_tilt=0.40,
        step_quant=0, show_underside_curl=True,
    )

    wb = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wf = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wbpx, wfpx = wb.load(), wf.load()

    # Upper-right wind swirl (T=3 clean margin!)
    g_top = [
        (17, 7), (18, 7), (19, 6), (20, 6), (21, 6), (22, 6), (23, 6),
        (24, 6), (25, 6), (26, 5), (27, 4), (26, 3), (25, 3), (24, 4),
    ]
    draw_gale_stream(wbpx, g_top, bold_range=(0.25, 0.62), bold_dir=(0, 1))

    # Full-width foreground wind slicing cleanly across the lower belly & exiting right!
    g_front = [
        (3, 17), (4, 17), (5, 17), (6, 17), (7, 18), (8, 18), (9, 18),
        (10, 18), (11, 18), (12, 18), (13, 18), (14, 18), (15, 17),
        (16, 17), (17, 17), (18, 16), (19, 16), (20, 16), (21, 16),
        (22, 15), (23, 15), (24, 15), (25, 14), (26, 14), (27, 14),
    ]
    draw_gale_stream(wfpx, g_front, bold_range=(0.22, 0.68), bold_dir=(0, 1), curl_tip=False, fade_end=True)

    # Strong lower gale curl rushing under the billowing hem (B=3 clean margin!)
    g_bot = [
        (3, 24), (4, 24), (5, 24), (6, 25), (7, 25), (8, 25), (9, 25),
        (10, 26), (11, 26), (12, 26), (13, 26), (14, 26), (15, 27),
        (16, 27), (17, 27), (18, 27), (19, 27), (20, 27), (21, 27),
        (22, 26), (23, 26), (24, 26), (25, 27), (24, 28), (23, 28), (22, 28),
    ]
    draw_gale_stream(wbpx, g_bot, bold_range=(0.28, 0.72), bold_dir=(0, 1))

    draw_wind_dash(wbpx, 3, 11, 4, bright=False)
    draw_wind_dash(wbpx, 24, 11, 4, bright=False)

    img = compose_icon(
        cape, wb, wf,
        bg_top=(42, 168, 164),
        bg_bot=(60, 190, 184),
        shadow_rgb=(18, 98, 96),
    )
    return img, measure_stats(cape, wb, wf)


# ===========================================================================
# R2-B: Gale-Force Flying Cape + Big Double Vortex Gusts (Clean Breathing Margins!)
# Shifted left 2px so the blown-out golden hem floats cleanly with 3px right
# margin; wind stream slices cleanly past the hem and twin swirls soar below!
# ===========================================================================
def build_r2_b() -> tuple[Image.Image, str]:
    cape = rasterize_cape_vertical_shoulder(
        shoulder_cx=7.8, shoulder_y=5.4,
        drop_y=16.0, wind_push_x=13.8,
        width_top=9.2, width_bot=11.6,
        wave_x_amp=2.0, wave_y_amp=1.4, wave_freq=1.85, wave_phase=0.55,
        hem_lift=4.6, hem_tilt=0.56,
        step_quant=0, show_underside_curl=True,
    )

    wb = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wf = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wbpx, wfpx = wb.load(), wf.load()

    # Upper gust shooting above the flying shoulder and curling cleanly at (25, 3)
    g_top = [
        (15, 6), (16, 6), (17, 6), (18, 6), (19, 6), (20, 6), (21, 6),
        (22, 6), (23, 5), (24, 4), (24, 3), (23, 3), (22, 4),
    ]
    draw_gale_stream(wbpx, g_top, bold_range=(0.20, 0.65), bold_dir=(0, 1))

    # Fierce foreground wind slicing cleanly across the lower waist & jetting right!
    g_mid = [
        (3, 15), (4, 15), (5, 15), (6, 15), (7, 15), (8, 15), (9, 15),
        (10, 15), (11, 15), (12, 14), (13, 14), (14, 14), (15, 14),
        (16, 14), (17, 13), (18, 13), (19, 13), (20, 12), (21, 12),
        (22, 12), (23, 11), (24, 11), (25, 11), (26, 10), (27, 10),
    ]
    draw_gale_stream(wfpx, g_mid, bold_range=(0.20, 0.68), bold_dir=(0, 1), curl_tip=False, fade_end=True)

    # Clean lifting vortex underneath the blown-out hem (zero collision with gold trim!)
    g_under = [
        (3, 22), (4, 22), (5, 22), (6, 23), (7, 23), (8, 23), (9, 23),
        (10, 23), (11, 23), (12, 23), (13, 23), (14, 23), (15, 23),
        (16, 23), (17, 23), (18, 23), (19, 23), (20, 23), (21, 24),
        (22, 24), (23, 24), (24, 23), (25, 22), (26, 22), (27, 23),
        (27, 24), (26, 25), (25, 25), (24, 24),
    ]
    draw_gale_stream(wbpx, g_under, bold_range=(0.22, 0.68), bold_dir=(0, 1))

    # Secondary lower curl (clean 3px bottom margin)
    g_low = [
        (6, 27), (7, 27), (8, 27), (9, 27), (10, 27), (11, 27), (12, 27),
        (13, 27), (14, 27), (15, 27), (16, 27), (17, 28), (16, 29), (15, 29),
    ]
    draw_gale_stream(wbpx, g_low, bold_range=(0.25, 0.65), bold_dir=(0, 1))

    draw_wind_dash(wbpx, 2, 11, 4, bright=False)

    img = compose_icon(
        cape, wb, wf,
        bg_top=(38, 164, 162),
        bg_bot=(54, 188, 184),
        shadow_rgb=(16, 94, 94),
    )
    return img, measure_stats(cape, wb, wf)


# ===========================================================================
# R2-C: Crisp Voxel-Stepped Edge Cape + Clean Layered Full-Width Breeze
# Unmistakable 1/16 voxel stair-step edges along the crimson cape + crisp
# full-width stepped white breeze bars cutting cleanly across & exiting right!
# ===========================================================================
def build_r2_c() -> tuple[Image.Image, str]:
    cape = rasterize_cape_vertical_shoulder(
        shoulder_cx=10.2, shoulder_y=4.8,
        drop_y=19.6, wind_push_x=11.0,
        width_top=10.4, width_bot=12.2,
        wave_x_amp=2.1, wave_y_amp=0.9, wave_freq=1.6, wave_phase=0.2,
        hem_lift=2.8, hem_tilt=0.36,
        step_quant=6, show_underside_curl=False,
    )

    wb = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wf = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wbpx, wfpx = wb.load(), wf.load()

    # Upper-right stepped wind band
    draw_gale_stream(
        wbpx,
        [(18, 6), (19, 6), (20, 6), (21, 5), (22, 5), (23, 5), (24, 5), (25, 4), (26, 4), (27, 4), (28, 4)],
        bold_range=(0.28, 0.72), bold_dir=(0, 1), curl_tip=False, fade_end=True,
    )
    draw_wind_dash(wbpx, 22, 9, 6, bright=False)

    # Full-width stepped foreground breeze sweeping cleanly all the way across the cape!
    draw_gale_stream(
        wfpx,
        [(3, 17), (4, 17), (5, 17), (6, 17), (7, 17), (8, 17), (9, 17), (10, 17),
         (11, 17), (12, 17), (13, 16), (14, 16), (15, 16), (16, 16), (17, 16),
         (18, 16), (19, 16), (20, 16), (21, 15), (22, 15), (23, 15), (24, 15), (25, 15), (26, 15), (27, 15)],
        bold_range=(0.22, 0.68), bold_dir=(0, 1), curl_tip=False, fade_end=True,
    )

    # Lower stepped gust cleanly separated below the hem (1px+ teal gap!)
    draw_gale_stream(
        wbpx,
        [(4, 25), (5, 25), (6, 25), (7, 26), (8, 26), (9, 26), (10, 26), (11, 26),
         (12, 27), (13, 27), (14, 27), (15, 27), (16, 27), (17, 27), (18, 27),
         (19, 27), (20, 27), (21, 26), (22, 26), (23, 26), (24, 26), (25, 26)],
        bold_range=(0.28, 0.75), bold_dir=(0, 1), curl_tip=False, fade_end=True,
    )
    draw_wind_dash(wbpx, 16, 29, 7, bright=True)
    draw_wind_dash(wbpx, 3, 11, 4, bright=False)
    draw_wind_dash(wbpx, 26, 20, 3, bright=True)

    img = compose_icon(
        cape, wb, wf,
        bg_top=(42, 168, 164),
        bg_bot=(60, 190, 184),
        shadow_rgb=(18, 98, 96),
    )
    return img, measure_stats(cape, wb, wf)


# ===========================================================================
# R2-D: Deep Ocean-Teal Contrast + Graceful S-Arc Wrapping Gust Ribbon
# Sweeps horizontally across the lower belly (leaving the gold emblem 100%
# clear!), then curves gracefully upward into a dramatic sky spiral curl!
# ===========================================================================
def build_r2_d() -> tuple[Image.Image, str]:
    cape = rasterize_cape_vertical_shoulder(
        shoulder_cx=10.2, shoulder_y=4.8,
        drop_y=19.6, wind_push_x=11.4,
        width_top=10.2, width_bot=12.4,
        wave_x_amp=2.0, wave_y_amp=1.3, wave_freq=1.7, wave_phase=0.45,
        hem_lift=3.4, hem_tilt=0.44,
        step_quant=0, show_underside_curl=True,
    )

    wb = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wf = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wbpx, wfpx = wb.load(), wf.load()

    # Graceful S-arc wind ribbon: flat left entry -> dips under gold emblem -> sweeps up-right into spiral!
    hero_arc = [
        (3, 18), (4, 18), (5, 18), (6, 19), (7, 19), (8, 19), (9, 19),
        (10, 19), (11, 19), (12, 19), (13, 19), (14, 19), (15, 19),
        (16, 18), (17, 18), (18, 18), (19, 17), (20, 17), (21, 16),
        (22, 16), (23, 15), (24, 14), (25, 13), (26, 12), (27, 11),
        (28, 10), (28, 9), (27, 8), (26, 8), (25, 9), (25, 10),
    ]
    draw_gale_stream(wfpx, hero_arc, bold_range=(0.18, 0.72), bold_dir=(0, 1))

    # Secondary lower swirl supporting the fluttering gold hem
    low_gust = [
        (6, 26), (7, 26), (8, 26), (9, 26), (10, 26), (11, 26), (12, 26),
        (13, 27), (14, 27), (15, 27), (16, 27), (17, 27), (18, 27),
        (19, 26), (20, 26), (21, 26), (22, 27), (22, 28), (21, 29), (20, 29),
    ]
    draw_gale_stream(wbpx, low_gust, bold_range=(0.25, 0.68), bold_dir=(0, 1))

    draw_wind_dash(wbpx, 18, 5, 6, bright=False)
    draw_wind_dash(wbpx, 3, 12, 4, bright=False)

    img = compose_icon(
        cape, wb, wf,
        bg_top=(24, 136, 142),
        bg_bot=(38, 164, 166),
        shadow_rgb=(12, 76, 82),
    )
    return img, measure_stats(cape, wb, wf)


def make_contact_sheet_r2(candidates: list[tuple[str, str, str, str, Image.Image]], out_path: Path) -> None:
    cols, rows = 2, 2
    card_w, card_h = 520, 440
    pad = 24
    header_h = 84
    sheet_w = pad + cols * (card_w + pad)
    sheet_h = header_h + pad + rows * (card_h + pad)

    sheet = Image.new("RGBA", (sheet_w, sheet_h), (24, 26, 33, 255))
    draw = ImageDraw.Draw(sheet)

    try:
        font_title = ImageFont.truetype("/System/Library/Fonts/Helvetica.ttc", 27)
        font_sub = ImageFont.truetype("/System/Library/Fonts/Helvetica.ttc", 15)
        font_label = ImageFont.truetype("/System/Library/Fonts/Helvetica.ttc", 19)
        font_small = ImageFont.truetype("/System/Library/Fonts/Helvetica.ttc", 13)
    except Exception:
        font_title = font_sub = font_label = font_small = ImageFont.load_default()

    draw.text((pad, 16), "Voxel Sway MOD Icon Candidates — Round 2 (F Cape + Strong Wind)", fill=(240, 245, 252, 255), font=font_title)
    draw.text((pad, 52), "32x32 Pure Pixel Art (16x NEAREST -> 512px) | Crimson/Gold Billowing Cape + Sweeping Gale Streams", fill=(160, 174, 198, 255), font=font_sub)

    for idx, (code, slug, title, subtitle, img) in enumerate(candidates):
        c = idx % cols
        r = idx // cols
        x0 = pad + c * (card_w + pad)
        y0 = header_h + pad + r * (card_h + pad)

        draw.rectangle((x0, y0, x0 + card_w, y0 + card_h), fill=(32, 36, 46, 255), outline=(58, 66, 84, 255), width=1)

        preview = img.resize((320, 320), Image.Resampling.NEAREST)
        sheet.alpha_composite(preview, (x0 + 18, y0 + 18))

        ins96 = img.resize((96, 96), Image.Resampling.LANCZOS)
        sheet.alpha_composite(ins96, (x0 + 356, y0 + 18))
        draw.text((x0 + 356, y0 + 120), "96px", fill=(168, 178, 196, 255), font=font_small)

        ins48 = img.resize((48, 48), Image.Resampling.LANCZOS)
        draw.rectangle((x0 + 356, y0 + 150, x0 + 356 + 58, y0 + 150 + 58), fill=(18, 20, 26, 255), outline=(72, 80, 96, 255))
        sheet.alpha_composite(ins48, (x0 + 361, y0 + 155))

        draw.rectangle((x0 + 422, y0 + 150, x0 + 422 + 58, y0 + 150 + 58), fill=(242, 244, 248, 255), outline=(180, 186, 198, 255))
        sheet.alpha_composite(ins48, (x0 + 427, y0 + 155))
        draw.text((x0 + 356, y0 + 214), "48px (dark / light)", fill=(168, 178, 196, 255), font=font_small)

        draw.text((x0 + 18, y0 + 352), f"{code}: {title}", fill=(242, 246, 252, 255), font=font_label)
        draw.text((x0 + 18, y0 + 380), subtitle, fill=(148, 186, 214, 255), font=font_small)
        draw.text((x0 + 18, y0 + 402), f"file: voxel_sway_r2_{slug}_512.png (32x32 -> 512x512)", fill=(120, 132, 152, 255), font=font_small)

    sheet.save(out_path)


def main() -> None:
    BRANDING.mkdir(parents=True, exist_ok=True)
    builders = [
        ("R2-A", "a", "Classic F + Full-Width Gusts", "R1-F Cape Silhouette + Deep Folds + Sweeping Gale & Curls", build_r2_a),
        ("R2-B", "b", "Fierce Gale Blown-Out Cape", "High-Wind Horizontal Billow + Lifting Double Vortex Gusts", build_r2_b),
        ("R2-C", "c", "Voxel-Stepped Cape + Breeze", "1/16 Stepped Cloth Silhouette + Clean Full-Width Wind Bars", build_r2_c),
        ("R2-D", "d", "Wrapping S-Arc Gust Cape", "Deep Ocean-Teal Contrast + Graceful Spiral Wind Ribbon", build_r2_d),
    ]
    specs = []
    for code, slug, title, subtitle, fn in builders:
        img, stats = fn()
        out = BRANDING / f"voxel_sway_r2_{slug}_512.png"
        img.save(out)
        print(f"{code} -> {out.name} | {stats}")
        specs.append((code, slug, title, subtitle, img))

    sheet_path = BRANDING / "voxel_sway_contact_sheet_r2.png"
    make_contact_sheet_r2(specs, sheet_path)
    print(f"Wrote {sheet_path}")


if __name__ == "__main__":
    main()
