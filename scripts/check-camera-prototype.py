"""Check the integrated camera prototype in Chrome (Python Playwright and Pillow)."""

import argparse
import base64
import io
from pathlib import Path

from PIL import Image, ImageStat
from playwright.sync_api import expect, sync_playwright


PROTOTYPE = Path(__file__).resolve().parents[1] / "prototypes" / "ai-camera-ui-rebuild.html"
SIZES = [(360, 640, "light"), (360, 800, "dark"), (640, 360, "dark"),
         (320, 568, "light"), (1100, 860, "dark")]


def rect(page, selector):
    bounds = page.locator(selector).bounding_box()
    assert bounds, selector
    return bounds


def check_frame(page, ratio):
    area = rect(page, ".native-finder")
    frame = rect(page, ".finder-frame")
    short, long = map(int, ratio.split(":"))
    landscape = area["width"] >= area["height"]
    aspect = long / short if landscape else short / long
    width = min(area["width"], area["height"] * aspect)
    height = width / aspect
    expected = {"width": width, "height": height,
                "x": area["x"] + (0 if landscape else (area["width"] - width) / 2),
                "y": area["y"] + ((area["height"] - height) / 2 if landscape else 0)}
    assert all(abs(frame[key] - val) < 1 for key, val in expected.items()), (frame, expected)
    return frame, aspect


def compare_capture(page, frame, aspect):
    # Only compare unobscured scene patches (also at the edges). Real controls and
    # navigation stay visible. Compare local averages to allow for JPEG/resampling.
    samples = page.locator("#finderLive").evaluate("""image => {
      const box = image.parentElement.getBoundingClientRect();
      const hint = document.querySelector('.finder-status').getBoundingClientRect();
      const points = [];
      for (const u of [.05,.2,.35,.5,.65,.8,.95]) {
        for (const v of [.05,.2,.35,.5,.65,.8,.95]) {
          const x = Math.round(box.left + box.width * u), y = Math.round(box.top + box.height * v);
          // The hint paints over the photo while deliberately passing pointer events through.
          if (x >= hint.left-3 && x <= hint.right+3 && y >= hint.top-3 && y <= hint.bottom+3) continue;
          if ([-2,0,2].every(dx => [-2,0,2].every(dy =>
            document.elementFromPoint(x + dx,y + dy) === image))) points.push([x,y]);
        }
      }
      return points;
    }""")
    assert len(samples) >= 12, len(samples)
    screenshot = Image.open(io.BytesIO(page.screenshot())).convert("RGB")
    page.locator("#shutter").click()
    encoded = page.locator("#reviewPreviewMobile").get_attribute("src").split(",", 1)[1]
    jpeg = Image.open(io.BytesIO(base64.b64decode(encoded))).convert("RGB")
    assert abs(jpeg.width - jpeg.height * aspect) <= 2, jpeg.size
    width, height = round(frame["width"]), round(frame["height"])
    scaled = jpeg.resize((width, height), Image.Resampling.LANCZOS)
    errors = []
    for x, y in samples:
        sx, sy = round(x - frame["x"]), round(y - frame["y"])
        seen = ImageStat.Stat(screenshot.crop((x-2, y-2, x+3, y+3))).mean
        saved = ImageStat.Stat(scaled.crop((sx-2, sy-2, sx+3, sy+3))).mean
        errors.append(max(abs(a-b) for a, b in zip(seen, saved)))
    # Shadows from nearby floating controls can affect individual scene pixels.
    assert sum(errors) / len(errors) < 4 and sorted(errors)[len(errors)*9//10] < 10, errors


def check_hit_targets(page):
    for selector in ("#finderTools", "#finderGrade", "#finderAi", "#finderFilters", "#shutter",
                     "#openReview", "#finderZoom", ".nav-item"):
        for button in page.locator(selector).all():
            button.click(trial=True)


def screenshot(page, directory, name):
    if directory:
        page.locator(".native-finder").screenshot(path=directory/name, quality=85, animations="disabled")


def check_size(browser, width, height, scheme, directory):
    page = browser.new_page(viewport={"width": width, "height": height}, color_scheme=scheme,
                            reduced_motion="reduce")
    errors = []
    page.on("pageerror", lambda err: errors.append(str(err)))
    page.on("console", lambda msg: errors.append(msg.text) if msg.type in ("error", "warning") else None)
    camera_entry = PROTOTYPE.as_uri() + "#app"
    page.goto(camera_entry)
    assert page.url == camera_entry and page.title() == "AI Camera · UI Prototype"
    expect(page.locator("html")).to_have_attribute("data-theme", scheme)
    expect(page.locator("#page-camera")).to_be_visible()
    page.locator("#finderLive").evaluate("img => img.decode()")
    expect(page.locator(".native-finder")).to_have_attribute("data-ratio", "3:4")
    expect(page.locator("#shutter span")).to_have_css("background-color", "rgb(255, 255, 255)")
    expect(page.locator("#shutter")).to_have_css("border-top-color", "rgb(28, 29, 31)")
    expect(page.locator("#shutter span")).to_have_css("border-top-color", "rgb(28, 29, 31)")
    for ratio in ("3:4", "1:1", "9:16"):
        page.locator("#finderTools").click()
        page.get_by_role("button", name=ratio, exact=True).click()
        frame, aspect = check_frame(page, ratio)
        check_hit_targets(page)
        expect(page.locator("#toast")).not_to_have_class("toast show")
        if (width, height, ratio) == (360, 640, "9:16"):
            screenshot(page, directory, "prototype-9x16-light.jpg")
        if (width, height, ratio) == (360, 800, "9:16"):
            screenshot(page, directory, "prototype-20x9-dark.jpg")
        if (width, height, ratio) == (640, 360, "1:1"):
            screenshot(page, directory, "prototype-landscape-square.jpg")
        if (width, height, ratio) == (640, 360, "9:16"):
            page.locator("#finderZoom").click()
            page.get_by_role("button", name="2×", exact=True).click()
        compare_capture(page, frame, aspect)
    page.reload()
    expect(page.locator(".native-finder")).to_have_attribute("data-ratio", "9:16")
    page.locator("#finderAi").click()
    page.locator("#demoRecommended").click()
    expect(page.locator("#gradeTitle")).to_have_text("样片推荐滤镜")
    page.locator("[data-grade-look=warm]").click()
    expect(page.locator("#gradePad")).to_be_visible()
    assert "conic-gradient" in page.locator("#shutter").evaluate("b => getComputedStyle(b).backgroundImage")
    expect(page.locator("#shutter span")).to_have_css("background-color", "rgb(255, 255, 255)")
    page.locator("#gradePad").press("ArrowUp")
    expect(page.locator("#gradeReadout")).not_to_have_text("明暗 0　彩度 0")
    check_frame(page, "9:16")
    for selector in ("#shutter", "#gradeStrength", "#gradeClose", ".nav-item"):
        for button in page.locator(selector).all():
            button.click(trial=True)
    if (width, height) == (360, 800):
        screenshot(page, directory, "prototype-palette-dark.jpg")
    previous_photo = page.locator(".finder-thumb").get_attribute("src")
    page.locator("#shutter").click()
    assert page.locator(".finder-thumb").get_attribute("src") != previous_photo
    expect(page.locator("#gradeEditor")).to_be_visible()
    page.locator("#gradeClose").click()
    page.locator("#finderGrade").click()
    expect(page.locator("#gradeEditor")).to_be_visible()
    page.locator("#gradeClose").click()
    page.locator("#openReview").click()
    expect(page.locator("#page-review")).to_be_visible()
    expect(page.locator("#reviewPreviewMobile")).to_have_css("object-fit", "contain")
    page.locator("[data-back=camera]").click()
    page.locator("[data-tab=plaza]").click()
    expect(page.locator("#page-plaza")).to_be_visible()
    page.locator("[data-tab=camera]").click()
    check_frame(page, "9:16")
    assert not errors, errors
    page.close()
    print(f"{width}×{height} {scheme} passed", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--evidence", type=Path, help="Write representative JPEG screenshots here.")
    args = parser.parse_args()
    if args.evidence:
        args.evidence.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as playwright:
        chrome = playwright.chromium.launch(channel="chrome")
        try:
            for size in SIZES:
                check_size(chrome, *size, args.evidence)
        finally:
            chrome.close()
