#!/usr/bin/env python3
"""Records the chaos-lab page to docs/demo.gif (README) and docs/demo.mp4 + poster (portfolio).

    pip install playwright && python3 scripts/record_demo.py [--chrome /usr/bin/google-chrome]

Script of the recording: load runs over a lossy network, a worker crashes, FX goes down, and
every invariant stays green; then the idempotency keys are broken and the invariants go red.
"""
import argparse
import asyncio
import pathlib
import shutil
import subprocess
import tempfile

from playwright.async_api import async_playwright

ROOT = pathlib.Path(__file__).resolve().parent.parent


async def record(chrome, out_dir):
    async with async_playwright() as p:
        browser = await p.chromium.launch(executable_path=chrome, args=["--no-sandbox"]) if chrome else await p.chromium.launch()
        ctx = await browser.new_context(viewport={"width": 1280, "height": 1000}, device_scale_factor=1,
                                        record_video_dir=str(out_dir), record_video_size={"width": 1280, "height": 1000})
        page = await ctx.new_page()
        await page.goto((ROOT / "web" / "index.html").as_uri() + "?autoplay")
        timeline = [(3000, "#crash"), (2500, "#fx"), (3500, "#ledgerDown"), (3500, "#crash"), (4000, "#bug"), (7000, None)]
        for wait, click in timeline:
            await page.wait_for_timeout(wait)
            if click:
                await page.click(click)
        await page.screenshot(path=str(out_dir / "poster.png"))
        await ctx.close()
        await browser.close()
    webm = next(out_dir.glob("*.webm"), None)
    if webm is None:
        raise SystemExit(f"playwright wrote no .webm video to {out_dir}")
    return webm


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--chrome", default=shutil.which("google-chrome"))
    args = ap.parse_args()
    if shutil.which("ffmpeg") is None:
        raise SystemExit("ffmpeg not found on PATH: install it before recording (it encodes the mp4, gif and poster)")
    docs = ROOT / "docs"
    docs.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        tmp = pathlib.Path(tmp)
        webm = asyncio.run(record(args.chrome, tmp))
        crop = "crop=1144:790:68:186"  # toolbar, rail, audit and wallets
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(webm), "-vf", f"{crop},fps=30",
                        "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-movflags", "+faststart", "-an",
                        str(docs / "demo.mp4")], check=True)
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(webm), "-vf",
                        f"{crop},fps=8,scale=760:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=48:stats_mode=diff[p];[b][p]paletteuse=dither=none:diff_mode=rectangle",
                        str(docs / "demo.gif")], check=True)
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(tmp / "poster.png"), "-vf", crop, "-q:v", "3",
                        str(docs / "demo-poster.jpg")], check=True)
    for f in ("demo.mp4", "demo.gif", "demo-poster.jpg"):
        print(f, (docs / f).stat().st_size // 1024, "KB")


if __name__ == "__main__":
    main()
