#!/usr/bin/env python3
"""Voxel Sway Official MOD Icon Generator (Final — Confirmed Candidate R2-A).

Pure 32x32 pixel art scaled by exact integer NEAREST factors:
  - branding/voxel_sway_icon_512.png  (16x)
  - branding/voxel_sway_icon_256.png  (8x)
  - branding/voxel_sway_icon_128.png  (4x)
  - branding/voxel_sway_icon_64.png   (2x)
  - common/src/main/resources/voxel_sway.png           (256x256 in-jar icon, MC 1.21.1)
  - mc-1.20.1/common/src/main/resources/voxel_sway.png (256x256 in-jar icon, MC 1.20.1)
  - mc-26.3/common/src/main/resources/voxel_sway.png   (256x256 in-jar icon, MC 26.3)

Sharp square output (no baked rounded corners, no vector strokes, no radial glow).
"""

from __future__ import annotations

import hashlib
import math
from pathlib import Path
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
BRANDING = ROOT / "branding"
GRID = 32

RGB = tuple[int, int, int]

COL_RED_HI   = (244, 72, 72)
COL_RED_MID  = (202, 32, 48)
COL_RED_LO   = (146, 18, 38)
COL_RED_DK   = (96, 12, 30)

COL_GOLD_HI  = (255, 238, 124)
COL_GOLD_MID = (254, 206, 62)
COL_GOLD_LO  = (206, 138, 28)
COL_GOLD_DK  = (146, 86, 20)

COL_WIND_HI  = (252, 255, 255)
COL_WIND_MID = (204, 250, 248)
COL_WIND_LO  = (124, 224, 222)

COL_OUT_HI   = (58, 20, 36)
COL_OUT_LO   = (26, 10, 22)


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


def draw_gale_stream(
    px,
    pts: list[tuple[int, int]],
    *,
    bold_range: tuple[float, float] = (0.35, 0.78),
    bold_dir: tuple[int, int] = (0, 1),
    curl_tip: bool = True,
    fade_end: bool = False,
) -> None:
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


def render_master_32() -> Image.Image:
    shoulder_cx, shoulder_y = 10.5, 4.8
    drop_y, wind_push_x = 19.8, 10.8
    width_top, width_bot = 10.2, 12.4
    wave_x_amp, wave_y_amp, wave_freq, wave_phase = 1.9, 1.2, 1.65, 0.35
    hem_lift, hem_tilt = 2.8, 0.40

    cape = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    px = cape.load()
    zbuf = [[-1e9] * GRID for _ in range(GRID)]
    steps_u, steps_v = 180, 120

    def eval_pt(u: float, v: float) -> tuple[float, float, float]:
        billow_x = (u ** 1.45) * wind_push_x + (u ** 1.2) * wave_x_amp * math.sin(u * wave_freq * math.pi + wave_phase)
        cy = shoulder_y + u * drop_y - (u ** 2.15) * hem_lift
        cx = shoulder_cx + billow_x
        half_w = 0.5 * (width_top * (1.0 - u) + width_bot * u)
        tilt_rad = hem_tilt * (u ** 1.35)
        tx, ty = math.cos(tilt_rad), -math.sin(tilt_rad)
        fold_wave = math.sin(u * wave_freq * math.pi + wave_phase - v * 0.55)
        sx = cx + v * half_w * tx
        sy = cy + v * half_w * ty + (u ** 1.1) * wave_y_amp * fold_wave
        if u < 0.12:
            sy += (1.0 - u / 0.12) * max(0.0, 1.0 - (v / 0.65) ** 2) * 0.7
        sz = fold_wave * (0.35 + 0.65 * u) - 0.18 * v
        return sx, sy, sz

    for iu in range(steps_u + 1):
        u = iu / steps_u
        for iv in range(steps_v + 1):
            v = -1.0 + 2.0 * (iv / steps_v)
            sx, sy, sz = eval_pt(u, v)
            ix, iy = round(sx), round(sy) + 1
            if 0 <= ix < GRID and 0 <= iy < GRID and sz - 2.0 > zbuf[iy][ix]:
                zbuf[iy][ix] = sz - 2.0
                is_gold = (u >= 0.87) or (u <= 0.15 and abs(v) >= 0.58)
                px[ix, iy] = (*(COL_GOLD_DK if is_gold else COL_RED_DK), 255)

    for iu in range(int(steps_u * 0.72), steps_u + 1):
        u = iu / steps_u
        for iv in range(int(steps_v * 0.45), steps_v + 1):
            v = -1.0 + 2.0 * (iv / steps_v)
            sx, sy, sz = eval_pt(u, v)
            ix, iy = round(sx) - 1, round(sy) + 2
            if 0 <= ix < GRID and 0 <= iy < GRID and sz - 1.5 > zbuf[iy][ix]:
                zbuf[iy][ix] = sz - 1.5
                px[ix, iy] = (*(COL_GOLD_DK if u > 0.90 else COL_RED_DK), 255)

    eps = 0.02
    for iu in range(steps_u + 1):
        u = iu / steps_u
        for iv in range(steps_v + 1):
            v = -1.0 + 2.0 * (iv / steps_v)
            sx, sy, sz = eval_pt(u, v)
            ix, iy = round(sx), round(sy)
            if not (0 <= ix < GRID and 0 <= iy < GRID) or sz < zbuf[iy][ix] - 0.01:
                continue
            zbuf[iy][ix] = sz
            _, _, sz_u = eval_pt(min(1.0, u + eps), v)
            slope = (sz_u - sz) / eps
            fold_val = 0.48 + 0.30 * sz - 0.16 * slope - 0.22 * v

            is_clasp = (u <= 0.14 and abs(v) >= 0.56)
            is_hem_gold = (u >= 0.87)
            is_right_gold = (v >= 0.86 and u >= 0.70)
            is_emblem = (abs((u - 0.43) / 0.16) + abs(v / 0.44)) <= 0.96

            if is_clasp or is_hem_gold or is_right_gold or is_emblem:
                if fold_val >= 0.72 or (is_clasp and v < 0):
                    col = COL_GOLD_HI
                elif fold_val >= 0.36:
                    col = COL_GOLD_MID
                else:
                    col = COL_GOLD_LO
            else:
                if v <= -0.74 and 0.08 <= u <= 0.86:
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

    wb = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wf = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wbpx, wfpx = wb.load(), wf.load()

    g_top = [
        (17, 7), (18, 7), (19, 6), (20, 6), (21, 6), (22, 6), (23, 6),
        (24, 6), (25, 6), (26, 5), (27, 4), (26, 3), (25, 3), (24, 4),
    ]
    draw_gale_stream(wbpx, g_top, bold_range=(0.25, 0.62), bold_dir=(0, 1))

    g_front = [
        (3, 17), (4, 17), (5, 17), (6, 17), (7, 18), (8, 18), (9, 18),
        (10, 18), (11, 18), (12, 18), (13, 18), (14, 18), (15, 17),
        (16, 17), (17, 17), (18, 16), (19, 16), (20, 16), (21, 16),
        (22, 15), (23, 15), (24, 15), (25, 14), (26, 14), (27, 14),
    ]
    draw_gale_stream(wfpx, g_front, bold_range=(0.22, 0.68), bold_dir=(0, 1), curl_tip=False, fade_end=True)

    g_bot = [
        (3, 24), (4, 24), (5, 24), (6, 25), (7, 25), (8, 25), (9, 25),
        (10, 26), (11, 26), (12, 26), (13, 26), (14, 26), (15, 27),
        (16, 27), (17, 27), (18, 27), (19, 27), (20, 27), (21, 27),
        (22, 26), (23, 26), (24, 26), (25, 27), (24, 28), (23, 28), (22, 28),
    ]
    draw_gale_stream(wbpx, g_bot, bold_range=(0.28, 0.72), bold_dir=(0, 1))
    draw_wind_dash(wbpx, 3, 11, 4, bright=False)
    draw_wind_dash(wbpx, 24, 11, 4, bright=False)

    bg = make_bg_32((42, 168, 164), (60, 190, 184))
    bpx = bg.load()
    cpx = cape.load()
    shadow_rgb = (18, 98, 96)

    for y in range(GRID - 1, 0, -1):
        for x in range(GRID):
            if cpx[x, y][3] == 0 and cpx[x, y - 1][3] > 0 and y + 1 < GRID:
                bpx[x, y + 1] = (*shadow_rgb, 255)

    bg.alpha_composite(wb)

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
    bg.alpha_composite(cape)

    wpx = wf.load()
    wsh = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    wspx = wsh.load()
    for y in range(GRID - 1):
        for x in range(GRID):
            if wpx[x, y][3] > 0 and wpx[x, y + 1][3] == 0 and cpx[x, y + 1][3] > 0:
                wspx[x, y + 1] = (112, 16, 36, 165)
    bg.alpha_composite(wsh)
    bg.alpha_composite(wf)
    return bg


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> None:
    BRANDING.mkdir(parents=True, exist_ok=True)
    master = render_master_32()

    img_512 = master.resize((512, 512), Image.Resampling.NEAREST)
    ref_r2a = BRANDING / "voxel_sway_r2_a_512.png"
    if ref_r2a.exists():
        ref_img = Image.open(ref_r2a).convert("RGBA")
        if img_512.tobytes() != ref_img.tobytes():
            raise RuntimeError("Pixel mismatch against approved R2-A candidate!")

    for size in (512, 256, 128, 64):
        out = BRANDING / f"voxel_sway_icon_{size}.png"
        master.resize((size, size), Image.Resampling.NEAREST).save(out)
        print(f"Wrote {out.relative_to(ROOT)} ({size}x{size}) sha256={sha256(out)[:16]}")

    in_jar_targets = [
        ROOT / "common/src/main/resources/voxel_sway.png",
        ROOT / "mc-1.20.1/common/src/main/resources/voxel_sway.png",
        ROOT / "mc-26.3/common/src/main/resources/voxel_sway.png",
    ]
    icon_256 = master.resize((256, 256), Image.Resampling.NEAREST)
    for target in in_jar_targets:
        target.parent.mkdir(parents=True, exist_ok=True)
        icon_256.save(target)
        print(f"Synced in-jar {target.relative_to(ROOT)} (256x256) sha256={sha256(target)[:16]}")


if __name__ == "__main__":
    main()
