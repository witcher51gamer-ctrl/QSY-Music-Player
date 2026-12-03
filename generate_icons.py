import math
import os
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

SIZES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}

RES_DIRS = [
    "app/src/main/res",
    "src/main/res",
]


def find_res_dir() -> str:
    for path in RES_DIRS:
        if os.path.isdir(path):
            return path
    return "app/src/main/res"


def create_brushed_gold_note(size: int) -> Image.Image:
    scale = 4
    w = h = size * scale

    bg = Image.new("RGBA", (w, h), (10, 11, 14, 255))
    draw = ImageDraw.Draw(bg)

    cx, cy = w * 0.5, h * 0.5
    max_r = math.hypot(cx, cy)
    for y in range(0, h, 4):
        dy = y - cy
        for x in range(0, w, 4):
            dx = x - cx
            ratio = min(1.0, math.hypot(dx, dy) / max_r)
            v = int(16 - ratio * 8)
            draw.rectangle([x, y, x + 3, y + 3], fill=(v, v + 1, v + 3, 255))

    mask = Image.new("L", (w, h), 0)

    left_cx, left_cy = w * 0.34, h * 0.71
    right_cx, right_cy = w * 0.67, h * 0.62
    rx, ry = w * 0.115, h * 0.088

    left_head = Image.new("L", (w, h), 0)
    ImageDraw.Draw(left_head).ellipse(
        [left_cx - rx, left_cy - ry, left_cx + rx, left_cy + ry], fill=255
    )
    left_head = left_head.rotate(-18, center=(left_cx, left_cy), resample=Image.BICUBIC)
    mask = Image.fromarray(np.maximum(np.array(mask), np.array(left_head)))

    right_head = Image.new("L", (w, h), 0)
    ImageDraw.Draw(right_head).ellipse(
        [right_cx - rx, right_cy - ry, right_cx + rx, right_cy + ry], fill=255
    )
    right_head = right_head.rotate(-18, center=(right_cx, right_cy), resample=Image.BICUBIC)
    mask = Image.fromarray(np.maximum(np.array(mask), np.array(right_head)))

    mdraw = ImageDraw.Draw(mask)

    stem_w = w * 0.052
    left_top_x, left_top_y = w * 0.415, h * 0.30
    right_top_x, right_top_y = w * 0.745, h * 0.215

    mdraw.polygon(
        [
            (left_top_x, left_top_y),
            (left_top_x + stem_w, left_top_y - stem_w * 0.25),
            (left_top_x + stem_w, left_cy),
            (left_top_x, left_cy),
        ],
        fill=255,
    )
    mdraw.polygon(
        [
            (right_top_x - stem_w, right_top_y + stem_w * 0.25),
            (right_top_x, right_top_y),
            (right_top_x, right_cy),
            (right_top_x - stem_w, right_cy),
        ],
        fill=255,
    )

    beam_h = h * 0.095
    mdraw.polygon(
        [
            (left_top_x - stem_w * 0.15, left_top_y),
            (right_top_x + stem_w * 0.15, right_top_y - beam_h * 0.65),
            (right_top_x + stem_w * 0.15, right_top_y + beam_h * 0.35),
            (left_top_x - stem_w * 0.15, left_top_y + beam_h),
        ],
        fill=255,
    )

    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    angle = math.radians(-28)
    proj = xx * math.cos(angle) + yy * math.sin(angle)
    streak = (
        np.sin(proj * 0.08) * 10.0
        + np.cos((xx - cx) * 0.015 + (yy - cy) * 0.015) * 18.0
    )
    grad_x = (xx / max(1, w)) * 26.0 - 13.0

    r = np.clip(202 + grad_x + streak, 0, 255).astype(np.uint8)
    g = np.clip(146 + grad_x * 0.8 + streak * 0.85, 0, 255).astype(np.uint8)
    b = np.clip(56 + grad_x * 0.35 + streak * 0.4, 0, 255).astype(np.uint8)
    a = np.array(mask, dtype=np.uint8)

    gold_layer = Image.fromarray(np.dstack([r, g, b, a]), mode="RGBA")
    shadow = mask.filter(ImageFilter.GaussianBlur(radius=w * 0.018))
    shadow_layer = Image.new("RGBA", (w, h), (0, 0, 0, 160))
    shadow_layer.putalpha(shadow)

    out = Image.alpha_composite(
        bg,
        shadow_layer.transform(
            bg.size, Image.AFFINE, (1, 0, -w * 0.01, 0, 1, -h * 0.01)
        ),
    )
    out = Image.alpha_composite(out, gold_layer)
    return out.resize((size, size), Image.Resampling.LANCZOS)


def main() -> None:
    res_root = find_res_dir()
    for folder, px in SIZES.items():
        target_dir = os.path.join(res_root, folder)
        os.makedirs(target_dir, exist_ok=True)
        icon = create_brushed_gold_note(px)
        icon.save(os.path.join(target_dir, "ic_launcher.png"), format="PNG")
        icon.save(os.path.join(target_dir, "ic_launcher_round.png"), format="PNG")


if __name__ == "__main__":
    main()
