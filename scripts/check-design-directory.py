"""Exercise the single-file interface directory and its cross-role publishing journey."""

import argparse
import hashlib
import re
import shutil
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.parse import unquote, urlsplit

from playwright.sync_api import expect, sync_playwright
from PIL import Image, ImageStat


PROTOTYPE = Path(__file__).resolve().parents[1] / "prototypes" / "ai-camera-ui-rebuild.html"


def check_directory(page):
    directory = page.locator("#designWorkspace")
    expect(directory).to_be_visible()
    links = page.locator("#directoryGroups a[data-design-id]")
    states = links.evaluate_all("(links) => links.map(a => [a.dataset.designId, a.getAttribute('aria-label'), a.querySelector('.entry-source').textContent])")
    ids = [key for key, _, _ in states]
    registered = page.evaluate("['finderDesignStates','mobileDesignStates','adminDesignStates'].flatMap(k => window[k].map(s => s.id))")
    assert len(ids) == len(set(ids)) == len(registered) and set(ids) == set(registered)
    expected_details = {
        "finder-tools", "finder-grade-editor", "finder-session", "finder-mode-video",
        "finder-tap-focus", "finder-ae-af-lock", "mobile-abandon", "mobile-review-catalog",
        "mobile-submit-login", "mobile-withdraw", "mobile-plaza-offline",
        "admin-reviews", "admin-work", "admin-request-meta", "admin-audit",
    }
    assert expected_details <= set(ids), expected_details - set(ids)
    assert set(ids).isdisjoint({"finder-corners","finder-record-paused","finder-referencePreview",
                                "mobile-unsaved","mobile-video","mobile-edit-crop","admin-audit-detail","admin-reject"})
    root = PROTOTYPE.parents[1]
    owners = {path.name: path for path in (root / "app/src/main").rglob("*.kt")}
    checked_sources = {}
    for key, _, source in states:
        if key.startswith("admin-"):
            assert (root / source).is_file(), (key, source)
            continue
        owner = ""
        for part in source.split(" / "):
            if " · " in part:
                owner, part = part.split(" · ", 1)
            assert owner in owners, (key, source)
            if owner not in checked_sources:
                checked_sources[owner] = owners[owner].read_text(encoding="utf-8")
            for member in re.findall(r"[A-Za-z_]\w*", part):
                assert member in checked_sources[owner], (key, owner, member)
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
    for key, label, source in states:
        # Use the actual in-document link. Native dialogs intentionally get keyboard focus.
        page.locator(f'#directoryGroups a[data-design-id="{key}"]').evaluate("a => a.click()")
        expect(page.locator("#reviewLocation")).to_contain_text(label)
        expect(page.locator("#reviewSource")).to_have_text(source)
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
    if not page.locator("#page-review").is_visible():
        page.locator("#openReview").click()
    page.locator("#reviewPreviewMobile").evaluate("img => img.decode()")
    page.locator("[data-version=warm]").click()
    expect(page.locator("#goSubmit")).to_have_text("保存并投稿")
    page.locator("#goSubmit").click()
    expect(page.locator("#page-login.active, #page-submit.active")).to_be_visible()
    if page.locator("#page-login").is_visible():
        page.locator("#mobileUsername").fill("xu_a")
        page.locator("#mobilePassword").fill("demo")
        page.locator("#mobileLoginForm [type=submit]").click()
    expect(page.locator("#page-submit")).to_be_visible()
    expect(page.locator("#submitAudience")).to_contain_text("游客也可以在广场查看")
    page.locator("#mobileTopicPicker").click()
    page.locator("[data-choose-topic=campus]").click()
    title = "离线联测样片"
    page.locator("#submitTitle").fill(title)
    page.locator("#submitPreview").evaluate("img => img.decode()")
    shared_image = page.locator("#submitPreview").get_attribute("src")
    assert shared_image.startswith("data:image/jpeg;base64,")
    assert page.locator("#submitPreview").evaluate("i => Math.max(i.naturalWidth, i.naturalHeight)") <= 1600
    page.locator("#submitWorkBtn").click()
    pending = page.locator("#submissionRows [data-mobile-work]").filter(has_text=title)
    expect(pending).to_contain_text("待审核")
    key = pending.get_attribute("data-mobile-work")

    page.locator(".mode-switch [data-workspace=admin]").click()
    if page.locator("#admin-login").is_visible():
        form = page.locator("#admin-login form")
        form.locator("[name=username]").fill("staff_lin")
        form.locator("[name=password]").fill("camera-demo")
        form.locator("button[type=submit], button:not([type])").click()
    page.locator("#adminNav [data-admin-page=reviews]").click()
    queue = page.locator("#admin-reviews")
    queue.locator("a.list-row").filter(has_text=title).click()
    expect(queue.locator("img.admin-preview")).to_have_attribute("src", shared_image)
    queue.locator("button[value=approve]").click()

    page.locator(".mode-switch [data-workspace=app]").click()
    page.locator("[data-tab=plaza]").click()
    page.locator("[data-open-theme=campus]").click()
    card = page.locator(f'#themePhotos [data-mobile-work="{key}"]')
    expect(card).to_contain_text(title)
    card.click()
    expect(page.locator("#workFullImage")).to_have_attribute("src", shared_image)
    page.locator("#page-work-detail [data-back]").click()
    expect(page.locator("#page-theme-detail")).to_be_visible()
    page.locator("[data-tab=me]").click()
    page.locator("#allSubmissions").click()
    expect(pending).to_contain_text("已发布")
    pending.click()
    page.locator("#withdrawWork").click()
    page.locator("#modalContent").get_by_role("button", name="确认撤回").click()
    expect(pending).to_contain_text("已撤回")
    pending.click()
    expect(page.locator("#workFullImage")).to_be_hidden()
    expect(page.locator("#withdrawWork")).to_be_hidden()
    page.locator("#page-work-detail [data-back]").click()
    page.locator("#page-submissions [data-back]").click()
    expect(page.locator("#page-me")).to_be_visible()
    page.locator("[data-tab=plaza]").click()
    page.locator("[data-open-theme=campus]").click()
    expect(card).to_have_count(0)
    print("Native photo version, login, public submission, staff approval, shared image and withdrawal passed", flush=True)


def check_account_access(page, url):
    page.goto(url + "#view/admin-new-user")
    form = page.locator("#admin-users .form-panel")
    form.locator("[name=username]").fill("ｎew_student")
    form.locator("[name=password]").fill("student-fixture")
    form.get_by_role("button", name="开通用户").click()
    expect(page.locator("#admin-users .notice")).to_have_text("相机账号已开通。")

    page.goto(url + "#view/mobile-login")
    page.locator("#loginConnection").click()
    page.locator("#guestEndpoint").fill("http://team.example")
    page.locator("#saveEndpoint").click()
    expect(page.locator("#addressError")).to_be_visible()
    page.locator("#guestEndpoint").fill("http://127.0.0.1:8787")
    page.locator("#saveEndpoint").click()
    expect(page.locator("#modalBackdrop")).to_be_hidden()
    page.locator("#mobileUsername").fill("ｎew_student")
    page.locator("#mobilePassword").fill("demo")
    page.locator("#mobileLoginForm button").click()
    expect(page.locator("#loginProblem")).to_contain_text("密码有误")
    page.locator("#mobilePassword").fill("student-fixture")
    page.locator("#mobileLoginForm button").click()
    expect(page.locator("#page-me")).to_be_visible()
    expect(page.locator("#profileName")).to_have_text("new_student")

    page.locator(".mode-switch [data-workspace=admin]").click()
    page.locator("#adminNav [data-admin-page=users]").click()
    page.locator("#admin-users tr").filter(has_text="new_student").get_by_text("查看账号").click()
    reset = page.locator("#admin-users form[action$='/password/']")
    reset.locator("[name=new_password]").fill("second-fixture")
    reset.locator("[name=confirmation]").fill("mismatch")
    reset.get_by_role("button").click()
    expect(page.locator("#admin-users [role=alert]")).to_contain_text("两次输入的新密码不同")
    expect(reset.locator("[name=new_password]")).to_have_value("")
    reset.locator("[name=new_password]").fill("second-fixture")
    reset.locator("[name=confirmation]").fill("second-fixture")
    reset.get_by_role("button").click()
    expect(page.locator("#admin-users .notice")).to_have_text("密码已重置，用户需要在手机上重新登录。")
    expect(page.locator("#admin-users")).to_contain_text("重置相机账号密码")

    page.locator(".mode-switch [data-workspace=app]").click()
    page.locator("[data-tab=me]").click()
    expect(page.locator("#loginProblem")).to_contain_text("登录已过期")
    page.locator("#mobileUsername").fill("new_student")
    page.locator("#mobilePassword").fill("student-fixture")
    page.locator("#mobileLoginForm button").click()
    expect(page.locator("#loginProblem")).to_contain_text("密码有误")
    page.locator("#mobilePassword").fill("second-fixture")
    page.locator("#mobileLoginForm button").click()
    expect(page.locator("#profileName")).to_have_text("new_student")
    page.locator("#logout").click()
    page.locator("#modalContent").get_by_role("button", name="退出登录").click()
    expect(page.locator("#loginProblem")).to_have_text("已退出登录。")
    print("Account creation, connection settings, password reset, session expiry, login and logout passed", flush=True)


def check_sizes(page, url, evidence):
    for width, height, scheme in [(1360, 820, "light"), (360, 800, "dark"), (640, 360, "light")]:
        page.set_viewport_size({"width": width, "height": height})
        page.emulate_media(color_scheme=scheme)
        for key, selector in [
            ("design", "#directoryTitle"),
            ("view/finder-tools", "#finderPanel"),
            ("view/finder-ratio-shortcut", "#finderPanel"),
            ("view/mobile-review-palette", "#reviewColorPad"),
            ("view/mobile-abandon", "#modalContent"),
            ("view/admin-reviews", "#admin-reviews"),
        ]:
            page.goto(url + "#" + key)
            expect(page.locator(selector)).to_be_visible()
            if key == "design":
                expect(page.locator("#toast")).not_to_have_class("toast show")
                page.evaluate("window.scrollTo(0, 0)")
                page.locator("#runtimePhotos").evaluate("rail => rail.scrollTo({left:0,behavior:'instant'})")
            assert page.evaluate("document.documentElement.scrollWidth <= innerWidth + 1"), (width, key)
            if evidence:
                page.mouse.move(0, 0)
                page.evaluate("""() => Promise.all(Array.from(document.images)
                    .filter(img => img.getClientRects().length && img.getAttribute('src'))
                    .map(img => img.decode()))""")
                stem = key.rsplit("/", 1)[-1]
                page.screenshot(path=evidence / f"{stem}-{width}x{height}.jpg", quality=85, animations="disabled")
    print("Directory, quick sheet, abandon dialog and staff review at three viewport sizes passed", flush=True)


def check_back(page, url):
    # A gallery detail and the camera share #app. Use the native bottom tab
    # to return to the finder before testing the quick sheet's Back stack.
    page.locator("#bottomNav [data-tab=camera]").click()
    expect(page.locator("#page-camera")).to_be_visible()
    page.wait_for_function("!history.state?.phoneStep")
    page.locator("#finderTools").click()
    page.locator("[data-quick=ratio]").click()
    page.evaluate("history.back()")
    expect(page.locator("#finderPanel")).to_have_attribute("data-section", "tools")
    page.evaluate("history.back()")
    expect(page.locator("#finderPanel")).to_be_hidden()
    page.goto(url + "#view/mobile-abandon")
    expect(page.locator("#modalBackdrop")).to_be_visible()
    page.keyboard.press("Escape")
    expect(page.locator("#modalBackdrop")).to_be_hidden()
    expect(page.locator("#page-submit")).to_be_visible()
    print("Browser Back and Escape dismiss one active layer", flush=True)


def check_review_edit(page, url, folder):
    page.goto(url + "#app")
    page.reload()
    page.locator("#shutter").click()
    page.locator("#openReview").click()
    photo = page.locator("#reviewPreviewMobile")
    page.locator("#editReviewColor").click()
    page.locator("#reviewColorPad").press("ArrowUp")
    page.keyboard.press("Escape")
    expect(page.locator("#reviewColorEditor")).to_be_hidden()
    expect(page.locator("#page-review")).to_be_visible()
    fixture = Path(folder) / "album.png"
    Image.new("RGB", (240, 180), (75, 100, 120)).save(fixture)
    original = hashlib.sha256(fixture.read_bytes()).digest()
    page.locator("#reviewPhotoFile").set_input_files(fixture)
    expect(photo).to_have_attribute("src", re.compile("^blob:"))
    page.locator("#editReviewColor").click()
    pad = page.locator("#reviewColorPad")
    strength = page.locator("#reviewStrength")
    strength.press("ArrowLeft")
    page.locator("#finishReviewColor").click()
    page.locator("#editReviewColor").click()
    expect(strength).to_have_value("99")
    strength.press("End")
    page.locator("#finishReviewColor").click()
    page.locator("#editReviewColor").click()
    for _ in range(10):
        pad.press("ArrowUp")
    page.locator("#resetReviewColor").click()
    expect(page.locator("#reviewColorReadout")).to_contain_text("明暗 0")
    for _ in range(12):
        pad.press("ArrowUp")
    page.locator("#finishReviewColor").click()
    expect(page.locator("#saveReviewCopy")).to_be_visible()
    with page.expect_download() as event:
        page.locator("#saveReviewCopy").click()
    exported = Path(folder) / "graded.jpg"
    event.value.save_as(exported)
    with Image.open(exported) as adjusted:
        assert adjusted.size == (240, 180)
        expected_green = 100 * 2 ** (.24 * 1.8)
        assert abs(ImageStat.Stat(adjusted).mean[1] - expected_green) <= 2
    assert hashlib.sha256(fixture.read_bytes()).digest() == original
    expect(page.locator("#saveReviewCopy")).to_be_hidden()
    page.locator("#versionPicker [data-version=original]").click()
    saved = page.locator("#versionPicker").get_by_role("button", name="原图 · 手动调色")
    saved.click()
    expect(saved).to_have_attribute("aria-pressed", "true")
    edited_image = photo.get_attribute("src")
    page.locator("#editReviewColor").click()
    expect(page.locator("#reviewColorReadout")).to_contain_text("明暗 0")
    pad.press("ArrowDown")
    page.keyboard.press("Escape")
    expect(photo).to_have_attribute("src", edited_image)
    page.locator("#resumeCamera").click()
    expect(page.locator(".finder-thumb")).to_have_attribute("src", edited_image)
    page.locator("#openReview").click()
    expect(photo).to_have_attribute("src", edited_image)

    picker = page.locator("#reviewPhotoFile")
    picker.set_input_files(fixture)
    expect(photo).to_have_attribute("src", re.compile("^blob:"))
    saved.click()
    expect(photo).to_have_attribute("src", edited_image)
    page.locator("#versionPicker [data-version=original]").click()
    source_image = photo.get_attribute("src")
    page.locator("#editReviewColor").click()
    for _ in range(12):
        pad.press("ArrowUp")
    expect(page.locator("#saveReviewCopy")).to_be_hidden()
    expect(page.locator("#goSubmit")).to_have_text("投稿到主题")
    original_grade = photo.evaluate("image=>image.style.filter")
    page.locator("#finishReviewColor").click()
    expect(page.locator("#versionPicker [data-version=original]")).to_have_attribute("aria-pressed", "true")
    page.locator("#editReviewColor").click()
    expect(photo).to_have_attribute("src", source_image)
    assert photo.evaluate("image=>image.style.filter") == original_grade
    expect(page.locator("#reviewColorReadout")).to_contain_text("明暗 48")
    page.keyboard.press("Escape")

    delay_decode = """() => {
        const decode=HTMLImageElement.prototype.decode;
        HTMLImageElement.prototype.decode=function() {
            HTMLImageElement.prototype.decode=decode;
            const result=decode.call(this).then(()=>true,()=>false);
            return new Promise((resolve,reject)=>{
                window.finishDelayedAlbumRead=async()=>{
                    if(await result)resolve();else reject(new Error('invalid photo'));
                };
            });
        };
    }"""
    release_decode = "async()=>{await window.finishDelayedAlbumRead();delete window.finishDelayedAlbumRead}"
    # Delay a broken selection so its eventual rejection follows a successful newer choice.
    page.evaluate(delay_decode)
    invalid = {"name": "bad.jpg", "mimeType": "image/jpeg", "buffer": b"invalid jpeg"}
    picker.set_input_files(invalid)
    expect(page.locator("#reviewLocalStatus")).to_have_text("正在打开所选照片")
    other = Path(folder) / "other.png"
    Image.new("RGB", (240, 180), (133, 55, 38)).save(other)
    picker.set_input_files({"name": fixture.name, "mimeType": "image/png", "buffer": other.read_bytes()})
    expect(saved).to_have_count(0)
    page.evaluate(release_decode)
    expect(page.locator("#reviewLocalStatus")).to_be_hidden()
    different_source = photo.get_attribute("src")
    picker.set_input_files(invalid)
    expect(page.locator("#reviewLocalStatus")).to_have_text("所选照片无法读取，请从相册重新选择")
    expect(photo).to_have_attribute("src", different_source)

    # Merely viewing the second album image must not replace the first image's saved camera thumbnail.
    page.locator("#resumeCamera").click()
    page.locator("#openReview").click()
    expect(photo).to_have_attribute("src", edited_image)
    picker.set_input_files(fixture)
    saved.click()
    expect(photo).to_have_attribute("src", edited_image)
    page.locator("#resumeCamera").click()
    page.locator("#openReview").click()
    page.evaluate(delay_decode)
    picker.set_input_files(other)
    expect(page.locator("#reviewLocalStatus")).to_have_text("正在打开所选照片")
    page.locator("#bottomNav [data-tab=plaza]").click()
    page.locator("#bottomNav [data-tab=camera]").click()
    page.locator("#openReview").click()
    page.evaluate(release_decode)
    expect(photo).to_have_attribute("src", edited_image)
    expect(page.locator("#pickAlbum")).to_be_enabled()
    print("Album re-selection, source isolation, out-of-order decode, manual edit, copied pixels and thumbnail reopening passed", flush=True)


def check_captures(page, url):
    page.goto(url + "#design")
    captures = page.locator("#runtimePhotos button")
    inventory = page.evaluate("runtimeEvidence.map(({label, states}) => [label, states])")
    state_ids = set(page.locator("#directoryGroups [data-design-id]").evaluate_all(
        "links => links.map(a => a.dataset.designId)"))
    assert captures.count() == len(inventory) == len({label for label, _ in inventory})
    captured_states = {state for _, states in inventory for state in states}
    assert {"finder-tools", "finder-ratio", "mobile-login", "mobile-submit", "admin-reviews", "admin-request-meta"} <= captured_states <= state_ids
    for button in captures.all():
        button.click()
        image = page.locator("#modalContent .runtime-full")
        expect(image).to_be_visible()
        assert image.evaluate("async img => {await img.decode(); return img.naturalWidth >= 320}")
        page.locator(".runtime-scale").click()
        expect(page.locator(".runtime-scale")).to_have_attribute("aria-pressed", "true")
        expect(page.locator("#modalContent .runtime-origin")).to_be_visible()
        page.keyboard.press("Escape")
        expect(page.locator("#modalBackdrop")).to_be_hidden()
        page.wait_for_function("!history.state?.sourceCapture")
        expect(button).to_be_focused()
    page.locator('[data-design-id="finder-tools"]').click()
    for scheme in ["dark", "light"]:
        page.emulate_media(color_scheme=scheme)
        expect(page.locator("html")).to_have_attribute("data-theme", scheme)
        page.locator("#openSourceCapture").click()
        expect(page.locator("#modalContent h3")).to_contain_text("深色" if scheme == "dark" else "浅色")
        page.evaluate("history.back()")
        expect(page.locator("#modalBackdrop")).to_be_hidden()
        expect(page.locator("#finderPanel")).to_be_visible()
    print(f"{captures.count()} embedded running-screen captures decoded and opened offline", flush=True)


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
            check_back(page, url)
            check_account_access(page, url)
            check_review_edit(page, url, folder)
            check_captures(page, url)
            check_sizes(page, url, args.evidence)
            assert not errors, errors
            assert not external, external
            print("Standalone HTML, no external resource requests or JavaScript errors", flush=True)
        finally:
            browser.close()


if __name__ == "__main__":
    main()
