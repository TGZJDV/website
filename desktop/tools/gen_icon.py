# -*- coding: utf-8 -*-
"""
生成 Windows 桌面端应用图标（Assets/AppIcon.ico + AppIcon.png）。

设计：与 Android 启动图标同语言 —— 品牌主色 #0EA5E9 圆角方块 + 白色音符。
用 Pillow 4x 超采样绘制后降采样，保证 16~256 各尺寸边缘干净。

用法：
    python tools/gen_icon.py
"""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
OUT_DIR = ROOT / "Assets"
OUT_DIR.mkdir(exist_ok=True)

S = 1024  # 超采样画布
R = int(S * 0.225)  # 圆角半径（squircle 感）


def lerp(a, b, t):
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(3))


def make_base():
    """圆角方块 + 自上而下渐变 + 顶部柔光"""
    base = Image.new("RGBA", (S, S), (0, 0, 0, 0))

    # 渐变
    grad = Image.new("RGBA", (S, S))
    gd = ImageDraw.Draw(grad)
    top = (56, 189, 248)     # #38BDF8
    mid = (14, 165, 233)     # #0EA5E9
    bot = (2, 132, 199)      # #0284C7
    for y in range(S):
        t = y / (S - 1)
        if t < 0.55:
            c = lerp(top, mid, t / 0.55)
        else:
            c = lerp(mid, bot, (t - 0.55) / 0.45)
        gd.line([(0, y), (S, y)], fill=c + (255,))

    # 左上柔光（径向）
    glow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    gd2 = ImageDraw.Draw(glow)
    cx, cy = int(S * 0.22), int(S * 0.12)
    for i in range(30, 0, -1):
        rad = int(S * 0.55 * i / 30)
        alpha = int(26 * (1 - i / 30) ** 1.6)
        gd2.ellipse([cx - rad, cy - rad, cx + rad, cy + rad], fill=(255, 255, 255, alpha))
    glow = glow.filter(ImageFilter.GaussianBlur(60))
    grad = Image.alpha_composite(grad, glow)

    # 圆角蒙版
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=R, fill=255)
    base.paste(grad, (0, 0), mask)

    # 外缘细描边（亮边，增加质感）
    edge = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(edge).rounded_rectangle(
        [2, 2, S - 3, S - 3], radius=R - 2, outline=(255, 255, 255, 56), width=8
    )
    return Image.alpha_composite(base, edge)


def bezier(p0, p1, p2, p3, n=40):
    pts = []
    for i in range(n + 1):
        t = i / n
        mt = 1 - t
        x = mt**3 * p0[0] + 3 * mt**2 * t * p1[0] + 3 * mt * t**2 * p2[0] + t**3 * p3[0]
        y = mt**3 * p0[1] + 3 * mt**2 * t * p1[1] + 3 * mt * t**2 * p2[1] + t**3 * p3[1]
        pts.append((x, y))
    return pts


def draw_note():
    """白色八分音符（带符尾），画在透明层上。"""
    layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)

    # ---- 符头：旋转椭圆 ----
    head = Image.new("RGBA", (int(S * 0.40), int(S * 0.32)), (0, 0, 0, 0))
    hd = ImageDraw.Draw(head)
    hw, hh = head.size
    hd.ellipse([0, 0, hw - 1, hh - 1], fill=(255, 255, 255, 255))
    head = head.rotate(20, resample=Image.BICUBIC, expand=True)
    hx = int(S * 0.295)
    hy = int(S * 0.545)
    layer.alpha_composite(head, (hx, hy))

    # ---- 符干 ----
    stem_x0 = S * 0.585
    stem_x1 = S * 0.665
    stem_top = S * 0.185
    stem_bot = S * 0.720
    d.rounded_rectangle([stem_x0, stem_top, stem_x1, stem_bot], radius=int((stem_x1 - stem_x0) / 2), fill=(255, 255, 255, 255))

    # 符干顶端与符头连接的小圆角（让连接处顺滑）
    d.rounded_rectangle([S * 0.555, S * 0.600, S * 0.675, S * 0.760], radius=int((stem_x1 - stem_x0) / 2), fill=(255, 255, 255, 255))

    # ---- 符尾：从符干顶端向右下甩出的曲线 ----
    p0 = (stem_x1 - 2, stem_top + 8)
    p1 = (S * 0.86, S * 0.255)
    p2 = (S * 0.93, S * 0.40)
    p3 = (S * 0.82, S * 0.50)
    top = bezier(p0, p1, p2, p3)
    # 内缘
    q0 = (stem_x1 - 2, stem_top + S * 0.145)
    q1 = (S * 0.80, S * 0.36)
    q2 = (S * 0.85, S * 0.44)
    q3 = (S * 0.82, S * 0.50)
    inner = bezier(q0, q1, q2, q3)
    poly = top + list(reversed(inner))
    # 把符尾整体向符干方向收一点，形成 "飘带" 厚度
    d.polygon(poly, fill=(255, 255, 255, 255))

    # 符尾根部圆角补丁
    d.ellipse([stem_x0 - 6, stem_top - 26, stem_x1 + 12, stem_top + 74], fill=(255, 255, 255, 255))
    return layer


def compose():
    base = make_base()
    note = draw_note()

    # 音符柔光阴影（提升立体感）
    shadow = note.filter(ImageFilter.GaussianBlur(26))
    shadow_rgba = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    shadow_rgba.putalpha(shadow.split()[3].point(lambda a: int(a * 0.35)))
    # 轻微下移
    shifted = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    shifted.alpha_composite(shadow_rgba, (0, 16))
    base = Image.alpha_composite(base, shifted)

    return Image.alpha_composite(base, note)


def main():
    art = compose()
    png256 = art.resize((256, 256), Image.LANCZOS)
    png256.save(OUT_DIR / "AppIcon.png")
    png256.save(OUT_DIR / "AppIcon-256.png")
    # 多尺寸 ico（Pillow 的 ICO writer 会为每个 size 单独缩放）
    art.save(
        OUT_DIR / "AppIcon.ico",
        format="ICO",
        sizes=[(256, 256), (128, 128), (64, 64), (48, 48), (32, 32), (24, 24), (16, 16)],
    )
    print("wrote", OUT_DIR / "AppIcon.ico", (OUT_DIR / "AppIcon.ico").stat().st_size, "bytes")
    print("wrote", OUT_DIR / "AppIcon.png", png256.size)


if __name__ == "__main__":
    main()
