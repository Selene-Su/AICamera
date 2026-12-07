"""Exercise the single-file interface directory and its cross-role publishing journey."""

import argparse
import shutil
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.parse import unquote, urlsplit

from playwright.sync_api import expect, sync_playwright


PROTOTYPE = Path(__file__).resolve().parents[1] / "prototypes" / "ai-camera-ui-rebuild.html"


def check_directory(page):
    directory = page.locator("#designWorkspace")
    expect(directory).to_be_visible()
    links = page.locator("#directoryGroups a[data-design-id]")
    states = links.evaluate_all("(links) => links.map(a => [a.dataset.designId, a.textContent])")
    ids = [key for key, _ in states]
    registered = page.evaluate("['finderDesignStates','mobileDesignStates','adminDesignStates'].flatMap(k => window[k].map(s => s.id))")
    assert len(ids) == len(set(ids)) == len(registered) and set(ids) == set(registered)
    expected_details = {
        "finder-corners", "finder-grade-editor", "finder-referencePreview", "finder-record-paused",
        "finder-tap-focus", "finder-ae-af-lock", "mobile-video", "mobile-unsaved",
        "mobile-submit-login", "mobile-withdraw", "mobile-edit-crop", "mobile-plaza-offline",
        "admin-review-photo", "admin-reject", "admin-remove", "admin-audit-detail",
    }
    assert expected_details <= set(ids), expected_details - set(ids)
    for link in page.locator(".directory-journey a").all():
        assert link.get_attribute("href").removeprefix("#view/") in ids
    page.locator("#directoryCollapse").click()
    expect(page.locator("#directoryGroups details[open]")).to_have_count(0)
    page.locator("#directoryExpand").click()
    expect(page.locator("#directoryGroups details:not([open])")).to_have_count(0)
    search = page.locator("#directoryQuery")
    search.fill("no matching view")
    expect(page.locator("#directoryEmpty")).to_be_visible()
    page.locator("#directoryClear").click()
    page.locator("#directoryLanes [data-lane=admin]").click()
    search.fill("审计")
    hits = links.count()
    assert 0 < hits < len(states)
    links.first.click()
    expect(page.locator("#adminWorkspace")).to_be_visible()
    page.go_back()
    expect(directory).to_be_visible()
    expect(search).to_have_value("审计")
    expect(links).to_have_count(hits)
    page.locator("#directoryLanes [data-lane=all]").click()
    links.first.click()
    page.locator("#nextDesign").click()
    expect(page.locator("#reviewLocation")).to_contain_text(states[1][1])
    page.reload()
    expect(page.locator("#reviewLocation")).to_contain_text(states[1][1])
    page.locator("#previousDesign").click()
    expect(page.locator("#reviewLocation")).to_contain_text(states[0][1])
    page.locator("#returnToDirectory").click()
    expect(directory).to_be_visible()
    for key, label in states:
        # Use the actual in-document link. Native dialogs intentionally get keyboard focus.
        page.locator(f'#directoryGroups a[data-design-id="{key}"]').evaluate("a => a.click()")
        expect(page.locator("#reviewLocation")).to_contain_text(label)
        active = "#adminWorkspace .admin-page:not(.hidden)" if key.startswith("admin-") else "#appWorkspace .page.active"
        expect(page.locator(active)).to_be_visible()
        broken = page.evaluate("""async () => {
            const visible = Array.from(document.images).filter(img => img.getClientRects().length && img.getAttribute('src'));
            const results = await Promise.all(visible.map(async img => {
                try { await img.decode(); return null }
                catch { return img.id || img.alt || 'image' }
            }));
            return results.filter(Boolean);
        }""")
        assert not broken, (key, broken)
        page.evaluate("history.back()")
        expect(directory).to_be_visible()
        expect(page.locator("dialog[open], #modalBackdrop.open")).to_have_count(0)
    print(f"{len(states)} unique directory destinations opened and returned", flush=True)


def check_publishing(page):
    page.locator(".mode-switch [data-workspace=app]").click()
    page.locator("#finderLive").evaluate("img => img.decode()")
    page.locator("#shutter").click()
    page.locator("#openReview").click()
    page.locator("#reviewPreviewMobile").evaluate("img => img.decode()")
    page.locator("[data-version=warm]").click()
    page.locator("#goSubmit").click()
    if page.locator("#page-login").is_visible():
        page.locator("#mobileUsername").fill("xu_a")
        page.locator("#mobilePassword").fill("demo")
        page.locator("#mobileLoginForm [type=submit]").click()
    page.locator("#mobileTopicPicker").click()
    page.locator("[data-choose-topic=campus]").click()
    title = "离线联测样片"
    page.locator("#submitTitle").fill(title)
    shared_image = page.locator("#submitPreview").get_attribute("src")
    page.locator("#submitWorkBtn").click()
    pending = page.locator("#submissionRows [data-mobile-work]").filter(has_text=title)
    expect(pending).to_contain_text("待审核")
    key = pending.get_attribute("data-mobile-work")
    page.locator(".mode-switch [data-workspace=admin]").click()
    page.locator("#adminNav [data-admin-page=reviews]").click()
    page.locator(f'[data-staff=work][data-id="{key}"]').click()
    photo = page.locator("#admin-reviews [data-staff=photo] img")
    expect(photo).to_have_attribute("src", shared_image)
    page.locator(f'[data-staff=approve][data-id="{key}"]').click()
    page.locator("#staffDialog [type=submit]").click()
    page.locator(".mode-switch [data-workspace=app]").click()
    page.locator("[data-tab=plaza]").click()
    page.locator("#page-plaza [data-open-theme=campus]").first.click()
    card = page.locator(f'#themePhotos [data-mobile-work="{key}"]')
    expect(card).to_contain_text(title)
    card.click()
    expect(page.locator("#workFullImage")).to_have_attribute("src", shared_image)
    page.locator("#page-work-detail [data-back]").click()
    expect(page.locator("#page-theme-detail")).to_be_visible()
    page.locator("#page-theme-detail [data-back]").click()
    page.locator("[data-tab=me]").click()
    page.locator("#allSubmissions").click()
    expect(pending).to_contain_text("已发布")
    pending.click()
    page.locator("#withdrawWork").click()
    page.locator("#modalContent").get_by_role("button", name="确认撤回").click()
    expect(pending).to_contain_text("已撤回")
    page.locator("#page-submissions [data-back]").click()
    expect(page.locator("#page-me")).to_be_visible()
    page.locator("[data-tab=plaza]").click()
    page.locator("#page-plaza [data-open-theme=campus]").first.click()
    expect(card).to_have_count(0)
    print("Capture, version selection, submission, approval, publication and withdrawal passed", flush=True)


def check_sizes(page, url, evidence):
    for width, height, scheme in [(1360, 820, "light"), (360, 800, "dark"), (640, 360, "light")]:
        page.set_viewport_size({"width": width, "height": height})
        page.emulate_media(color_scheme=scheme)
        for key, selector in [
            ("design", "#directoryTitle"),
            ("view/finder-grade-editor", "#gradeEditor"),
            ("view/mobile-edit-adjust", "#modalContent"),
            ("view/admin-reject", "#staffDialog"),
        ]:
            page.goto(url + "#" + key)
            expect(page.locator(selector)).to_be_visible()
            if key == "design":
                expect(page.locator("#toast")).not_to_have_class("toast show")
            assert page.evaluate("document.documentElement.scrollWidth <= innerWidth + 1"), (width, key)
            if evidence:
                page.mouse.move(0, 0)
                stem = key.rsplit("/", 1)[-1]
                page.screenshot(path=evidence / f"{stem}-{width}x{height}.jpg", quality=85, animations="disabled")
    print("Directory, finder, photo editor and review dialog at three viewport sizes passed", flush=True)


def check_video_review(page, url):
    page.goto(url + "#view/finder-mode-video")
    page.locator("#shutter").click()
    page.locator("#shutter").click()
    page.locator("#openReview").click()
    video = page.locator("#reviewVideo")
    expect(video).to_be_visible()
    expect(page.locator("#goSubmit")).to_be_hidden()
    duration, position = video.evaluate("""async video => {
        if (!video.readyState) await new Promise(done => video.addEventListener('loadedmetadata', done, {once:true}));
        await video.play();
        video.pause();
        const seeked = new Promise(done => video.addEventListener('seeked', done, {once:true}));
        video.currentTime = video.duration / 2;
        await seeked;
        return [video.duration,video.currentTime];
    }""")
    assert duration > 0 and abs(position - duration / 2) < .1
    print("Recorded sample opens in the offline seekable video player", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--evidence", type=Path)
    args = parser.parse_args()
    if args.evidence:
        args.evidence.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory() as folder, sync_playwright() as pw:
        target = Path(shutil.copy(PROTOTYPE, folder))
        url = target.as_uri()
        browser = pw.chromium.launch(channel="chrome")
        try:
            context = browser.new_context(offline=True, viewport={"width": 1360, "height": 820}, reduced_motion="reduce")
            page = context.new_page()
            errors, external = [], []
            page.on("pageerror", lambda error: errors.append(str(error)))
            def check_resource(request):
                parsed = urlsplit(request.url)
                if parsed.scheme in {"http", "https"} or (parsed.scheme == "file" and unquote(parsed.path) != unquote(urlsplit(url).path)):
                    external.append(request.url)
            context.on("request", check_resource)
            page.goto(url)
            check_directory(page)
            # Reload restores the initial demo data before the transaction.
            page.goto(url)
            page.reload()
            check_publishing(page)
            check_video_review(page, url)
            check_sizes(page, url, args.evidence)
            assert not errors, errors
            assert not external, external
            print("Standalone HTML, no external resource requests or JavaScript errors", flush=True)
        finally:
            browser.close()


if __name__ == "__main__":
    main()
