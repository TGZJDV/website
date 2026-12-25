# -*- coding: utf-8 -*-
"""
生成 Windows 桌面端应用图标（Assets/AppIcon.ico + AppIcon.png）。

设计：**直接照搬 Android 端启动图标**（android/app/src/main/res/drawable/ic_launcher.xml）
—— 纯品牌蓝 #0EA5E9 底 + 白色 Material 音符（viewport 24×24 的 path）：
    M12,3v10.55A4,4 0 1 0 14,17V7h4V3h-6z
即：音符头 = 圆 (10,17) r4；符干 = 矩形 (12,3)-(14,17)；符尾 = 矩形 (14,3)-(18,7)。

桌面端再加一层圆角（Windows 图标惯例，Android 由启动器裁圆角），其它形状/颜色完全一致。

用法：
    python tools/gen_icon.py
"""
from pathlib import Path
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
OUT_DIR = ROOT / "Assets"
OUT_DIR.mkdir(exist_ok=True)

S = 1024                 # 超采样画布
K = S / 24.0             # Android viewport(24) → 画布
BG = (14, 165, 233, 255)  # #0EA5E9
FG = (255, 255, 255, 255)


def main():
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    # 圆角方块底（颜色与 Android 图标完全一致）
    radius = int(S * 0.215)
    d.rounded_rectangle([0, 0, S - 1, S - 1], radius=radius, fill=BG)

    # 白色音符（严格按 Android vector 的 path 几何）
    # 音符头：圆 (10,17) r=4
    cx, cy, r = 10 * K, 17 * K, 4 * K
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=FG)
    # 符干：(12,3)-(14,17)
    d.rectangle([12 * K, 3 * K, 14 * K, 17 * K], fill=FG)
    # 符尾：(14,3)-(18,7)
    d.rectangle([14 * K, 3 * K, 18 * K, 7 * K], fill=FG)

    # 输出 256 PNG 与多尺寸 ICO
    png256 = img.resize((256, 256), Image.LANCZOS)
    png256.save(OUT_DIR / "AppIcon.png")
    img.save(
        OUT_DIR / "AppIcon.ico",
        format="ICO",
        sizes=[(256, 256), (128, 128), (64, 64), (48, 48), (32, 32), (24, 24), (16, 16)],
    )
    print("wrote", OUT_DIR / "AppIcon.ico", (OUT_DIR / "AppIcon.ico").stat().st_size, "bytes")
    print("wrote", OUT_DIR / "AppIcon.png")


if __name__ == "__main__":
    main()
