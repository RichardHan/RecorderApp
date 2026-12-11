"""Capture Studio's settings screens on a disposable, offline CI emulator.

Runs after studio-settings-emulator.sh has blocked network egress. Installs the APK named by $SCREENSHOT_APK
unchanged, then for English and Traditional Chinese (zh-Hant):
  fresh install -> launcher intent -> Settings tab -> every section and dialog -> overlapping scroll frames.
Expected labels are read from studio/src/main/res (the strings the app itself ships), so a renamed or missing
label fails the job instead of silently producing a wrong picture. Nothing is typed, no account, key, recording
or model is created, and nothing leaves the emulator.
"""
import hashlib
import html
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path
from xml.etree import ElementTree

PACKAGE = "io.github.richardhan.voicenote"
RES = Path("studio/src/main/res")
OUT = Path(os.environ.get("SCREENSHOT_OUT", "settings-gallery"))
APK = os.environ["SCREENSHOT_APK"]
MAX_FRAMES = 14

LOCALES = [("en", "values", "en-US", "English"), ("zh-Hant", "values-b+zh+Hant", "zh-Hant", "Traditional Chinese (zh-TW)")]


# --------------------------------------------------------------------------- adb helpers
def adb(*args, check=True, timeout=180):
    return subprocess.run(["adb", *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=check, timeout=timeout).stdout


def log(message):
    print(message, flush=True)


# --------------------------------------------------------------------------- strings shipped in the APK
def load_strings(directory, fallback=None):
    strings = dict(fallback or {})
    for path in sorted((RES / directory).glob("*.xml")):
        for element in ElementTree.parse(path).getroot().iter("string"):
            strings[element.get("name")] = "".join(element.itertext())
    return strings


def norm(text):
    return " ".join((text or "").split())


def unescape(raw):
    text = norm(raw)
    if len(text) > 1 and text[0] == '"' and text[-1] == '"':
        text = text[1:-1]
    for escaped, plain in (("\\n", "\n"), ("\\'", "'"), ('\\"', '"'), ("\\@", "@"), ("\\?", "?"), ("\\\\", "\\")):
        text = text.replace(escaped, plain)
    return text


class Strings:
    def __init__(self, directory):
        base = load_strings("values")
        self.table = load_strings(directory, base) if directory != "values" else base

    def __call__(self, name):
        """The longest literal piece of a resource, without format placeholders."""
        if name not in self.table:
            raise KeyError(f"String resource {name!r} not found")
        pieces = re.split(r"%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[sdfxXeEgGc]", unescape(self.table[name]))
        return norm(max((p.replace("%%", "%") for p in pieces), key=lambda p: len(norm(p))))


# --------------------------------------------------------------------------- screen reading
def nodes():
    last = None
    for _ in range(5):
        adb("shell", "uiautomator", "dump", "/sdcard/studio-screen.xml", check=False)
        data = adb("exec-out", "cat", "/sdcard/studio-screen.xml", check=False)
        try:
            return list(ElementTree.fromstring(data).iter("node"))
        except ElementTree.ParseError as error:
            last = error
            time.sleep(1)
    raise AssertionError(f"Could not read the screen: {last}")


def bounds(node):
    left, top, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds") or "0 0 0 0"))
    return left, top, right, bottom


def label_of(node):
    return norm(node.get("text")) or norm(node.get("content-desc"))


def has(label, tree):
    wanted = norm(label)
    return any(wanted in norm(n.get("text")) or wanted in norm(n.get("content-desc")) for n in tree)


def screen_size(tree):
    right, bottom = max((bounds(n)[2], bounds(n)[3]) for n in tree)
    return right, bottom


def signature(tree):
    return tuple((label_of(n), n.get("bounds")) for n in tree if label_of(n))


def screenshot():
    return adb("exec-out", "screencap", "-p")


def check_healthy(tree):
    for node in tree:
        text = label_of(node).lower()
        if "isn't responding" in text or "keeps stopping" in text or "has stopped" in text or "unfortunately" in text:
            raise AssertionError(f"Android reported an app problem: {label_of(node)!r}")
    if not any(n.get("package") == PACKAGE for n in tree):
        raise AssertionError("Studio is not on screen: " + ", ".join(sorted({n.get("package") or "?" for n in tree})))


def wait_for(labels, timeout=30):
    deadline = time.time() + timeout
    while True:
        tree = nodes()
        if all(has(label, tree) for label in labels):
            check_healthy(tree)
            return tree
        if time.time() > deadline:
            check_healthy(tree)
            missing = [label for label in labels if not has(label, tree)]
            raise AssertionError(f"Missing {missing!r}. Visible: {[label_of(n) for n in tree if label_of(n)]}")
        time.sleep(0.7)


def vanished(label, timeout=8):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if not has(label, nodes()):
            return
        time.sleep(0.5)
    raise AssertionError(f"{label!r} is still showing")


# --------------------------------------------------------------------------- gestures
def tap_node(node):
    left, top, right, bottom = bounds(node)
    adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))
    time.sleep(0.8)


def matching(label, tree, exact=True):
    """Nodes labelled exactly `label`; when `exact` is False and none match, nodes whose label contains it."""
    wanted = norm(label)
    result = [n for n in tree if label_of(n) == wanted]
    if not result and not exact:
        result = [n for n in tree if wanted in label_of(n)]
    return result


def count(label, tree):
    wanted = norm(label)
    return sum(1 for n in tree if wanted in label_of(n))


def wait_count(label, predicate, timeout=10):
    deadline = time.time() + timeout
    while True:
        tree = nodes()
        if predicate(count(label, tree)):
            return tree
        if time.time() > deadline:
            raise AssertionError(f"Unexpected number of {label!r} on screen: {count(label, tree)}")
        time.sleep(0.5)


def swipe(x, y_from, y_to):
    distance = abs(y_from - y_to)
    # A slow drag keeps the fling short, so consecutive frames overlap.
    adb("shell", "input", "swipe", str(x), str(y_from), str(x), str(y_to), str(int(distance * 1.8)))
    time.sleep(1.0)


def scroll_region(tree, kind):
    """x, top and bottom of the area to drag in: the whole page list, or the open dialog."""
    width, height = screen_size(tree)
    scrollable = [n for n in tree if n.get("scrollable") == "true" and bounds(n)[3] - bounds(n)[1] > height * 0.12]
    if kind == "dialog" and scrollable:
        node = min(scrollable, key=lambda n: (bounds(n)[2] - bounds(n)[0]) * (bounds(n)[3] - bounds(n)[1]))
    elif scrollable:
        node = max(scrollable, key=lambda n: (bounds(n)[2] - bounds(n)[0]) * (bounds(n)[3] - bounds(n)[1]))
    else:
        node = None
    if node is None:
        top, bottom = (int(height * 0.25), int(height * 0.70)) if kind == "dialog" else (int(height * 0.14), int(height * 0.86))
        return width // 2, top, bottom
    left, top, right, bottom = bounds(node)
    margin = int((bottom - top) * 0.08)
    return (left + right) // 2, top + margin, bottom - margin


def scroll_to_top(kind):
    previous = None
    for _ in range(14):
        tree = nodes()
        current = signature(tree)
        if current == previous:
            return
        previous = current
        x, top, bottom = scroll_region(tree, kind)
        swipe(x, top + int((bottom - top) * 0.15), bottom - int((bottom - top) * 0.05))


def bring_into_view(label, kind="page", exact=False, to_top=False):
    """Scroll until `label` is comfortably on screen (top of the area when `to_top`), return its node."""
    scroll_to_top(kind)
    for _ in range(20):
        tree = nodes()
        x, top, bottom = scroll_region(tree, kind)
        span = bottom - top
        found = [n for n in matching(label, tree, exact) if top <= (bounds(n)[1] + bounds(n)[3]) // 2 <= bottom]
        distance = int(span * 0.35)
        if found:
            node = found[0]
            middle = (bounds(node)[1] + bounds(node)[3]) // 2
            if not to_top or middle < top + span * 0.25:
                return node
            # Once the heading is visible, move it toward the top without dragging it offscreen.
            distance = min(distance, max(int(span * 0.08), middle - top - int(span * 0.16)))
        before = signature(tree)
        start = bottom - int(span * 0.1)
        swipe(x, start, start - distance)
        if signature(nodes()) == before:
            if found:
                return found[0]
            break
    raise AssertionError(f"Could not scroll to {label!r}. Visible: {[label_of(n) for n in nodes() if label_of(n)]}")


# --------------------------------------------------------------------------- capture bookkeeping
class Gallery:
    def __init__(self, code, title):
        self.code, self.title = code, title
        self.directory = OUT / code
        self.directory.mkdir(parents=True, exist_ok=True)
        self.entries = []
        self.number = 0

    def series(self, slug, description, anchors, kind="page", must_see=(), scroll=True):
        """Check the anchors, then take overlapping frames down the whole scrollable area."""
        tree = wait_for(anchors)
        self.number += 1
        frames, seen = [], set()
        previous_shot = previous_sig = None
        for frame in range(MAX_FRAMES):
            tree = nodes()
            check_healthy(tree)
            seen.update(label_of(n) for n in tree if label_of(n))
            name = f"{self.number:02d}-{slug}-{frame + 1:02d}.png"
            shot = screenshot()
            if previous_shot is not None and (shot == previous_shot or signature(tree) == previous_sig):
                break
            (self.directory / name).write_bytes(shot)
            frames.append(name)
            previous_shot, previous_sig = shot, signature(tree)
            if not scroll:
                break
            x, top, bottom = scroll_region(tree, kind)
            span = bottom - top
            swipe(x, top + int(span * 0.78), top + int(span * 0.28))
        else:
            raise AssertionError(f"{slug}: still scrolling after {MAX_FRAMES} frames")
        missing = [label for label in must_see if not any(norm(label) in text for text in seen)]
        if missing:
            raise AssertionError(f"{slug}: expected labels never appeared: {missing}")
        self.entries.append({"slug": slug, "description": description, "frames": frames,
                             "checked": list(anchors) + [m for m in must_see if m not in anchors]})
        log(f"[{self.code}] {slug}: {len(frames)} frame(s)")


def write_reports(galleries, apk_sha):
    manifest = {"apk_sha256": apk_sha, "package": PACKAGE, "locales": {}}
    summary = ["### Studio settings screenshots", "", f"APK SHA-256 `{apk_sha}`", ""]
    page = ["<!doctype html><meta charset=utf-8><title>Studio settings screenshots</title>",
            "<style>body{font:15px system-ui;margin:24px;max-width:1500px}img{width:220px;margin:4px;border:1px solid #ccc}"
            "code{background:#eee;padding:1px 4px}</style><h1>Studio settings screenshots</h1>",
            f"<p>APK SHA-256 <code>{apk_sha}</code>. Light mode, fresh profile, no network.</p>"]
    for gallery in galleries:
        manifest["locales"][gallery.code] = gallery.entries
        summary += [f"**{gallery.title}**", ""]
        page.append(f"<h2>{html.escape(gallery.title)}</h2>")
        for entry in gallery.entries:
            summary.append(f"- `{entry['slug']}` ({len(entry['frames'])} frames): {entry['description']}")
            page.append(f"<h3>{html.escape(entry['slug'])}</h3><p>{html.escape(entry['description'])}</p><div>")
            for frame in entry["frames"]:
                page.append(f'<a href="{gallery.code}/{frame}"><img src="{gallery.code}/{frame}" loading=lazy alt="{html.escape(frame)}"></a>')
            page.append("</div>")
        summary.append("")
    (OUT / "manifest.json").write_text(json.dumps(manifest, indent=2, ensure_ascii=False))
    (OUT / "summary.md").write_text("\n".join(summary) + "\n")
    (OUT / "index.html").write_text("\n".join(page))


# --------------------------------------------------------------------------- the walkthrough
def fresh_install(app_locale):
    adb("uninstall", PACKAGE, check=False)
    out = adb("install", APK).decode(errors="replace")
    if "Success" not in out:
        raise AssertionError("Install failed: " + out)
    adb("shell", "cmd", "locale", "set-app-locales", PACKAGE, "--user", "0", "--locales", app_locale)
    adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "clock", "-e", "hhmm", "0941")


def launch():
    # Launcher intent, exactly what tapping the app icon does.
    adb("shell", "monkey", "-p", PACKAGE, "-c", "android.intent.category.LAUNCHER", "1")


def open_settings(s):
    wait_for([s("nav_settings"), s("nav_record")], timeout=90)
    nav = max(matching(s("nav_settings"), nodes()), key=lambda n: bounds(n)[1])  # the bottom bar, not the page title
    tap_node(nav)
    wait_for([s("nav_connections"), s("drive_disconnected"), s("connect_drive")])


def close_dialog(gone, key="back"):
    if key == "back":
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
    vanished(gone)


def expand(s, section, anchors, gallery, slug, description, must_see):
    tap_node(bring_into_view(s(section), "page"))
    wait_for(anchors)
    node = bring_into_view(s(section), "page", to_top=True)
    gallery.series(slug, description, anchors, "page", must_see)
    tap_node(bring_into_view(s(section), "page"))  # collapse again
    return node


def run_locale(code, directory, app_locale, title):
    s = Strings(directory)
    gallery = Gallery(code, title)
    fresh_install(app_locale)
    launch()
    open_settings(s)

    gallery.series("connections", "Settings tab, collapsed: model and connection button, Google Drive (not connected) and Slack entries, "
                   "then the headings of the other sections",
                   [s("nav_connections"), s("drive_disconnected"), s("connect_drive"), "Slack"], "page",
                   [s("nav_offline_models"), s("nav_capture_settings"), s("studio_help")])

    expand(s, "nav_offline_models", [s("asr_taiwan_traditional"), s("ai_device_ram")], gallery, "offline-models",
           "Offline models: Taiwan Traditional conversion toggle, model choice and details, memory and storage, download buttons",
           [s("asr_taiwan_traditional"), s("ai_device_ram"), s("ai_storage"), s("download_model")])

    # Model picker (dropdown): the button between the Taiwan toggle and the memory line.
    tap_node(bring_into_view(s("nav_offline_models"), "page"))
    bring_into_view(s("nav_offline_models"), "page", to_top=True)
    wait_for([s("asr_taiwan_traditional"), s("ai_device_ram")])
    tree = nodes()
    toggle_bottom = max(bounds(n)[3] for n in tree if s("asr_taiwan_traditional") in label_of(n))
    memory_top = min(bounds(n)[1] for n in tree if s("ai_device_ram") in label_of(n))
    picker = [n for n in tree if n.get("clickable") == "true" and n.get("checkable") != "true"
              and toggle_bottom <= bounds(n)[1] and bounds(n)[3] <= memory_top]
    if not picker:
        raise AssertionError("Model picker button not found")
    shown = count(s("asr_not_installed"), tree)
    tap_node(picker[0])
    wait_count(s("asr_not_installed"), lambda n: n > shown)
    gallery.series("model-picker", "Offline speech model list (dropdown) with languages, sizes and memory needs",
                   [s("asr_not_installed")], "dialog")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    wait_count(s("asr_not_installed"), lambda n: n == shown)
    tap_node(bring_into_view(s("nav_offline_models"), "page"))

    expand(s, "nav_capture_settings", [s("ai_hide_locked")], gallery, "recording-preferences",
           "Recording preferences: lock-screen notification, encoder and quality, stereo, device status, Bluetooth microphone, "
           "Android library, pause on calls, location tag, file names, title display modes, battery and app language",
           [s("ai_hide_locked"), s("collect_context"), s("bt_capture"), s("android_library"), s("call_pause"), s("tag_location"),
            s("naming_settings"), s("title_display"), s("title_display_off"), s("title_display_replace"), s("title_display_append"), s("app_language")])

    # Encoder dropdown
    tap_node(bring_into_view(s("nav_capture_settings"), "page"))
    bring_into_view(s("nav_capture_settings"), "page", to_top=True)
    wait_for([s("ai_hide_locked")])
    encoder = next((n for n in nodes() if label_of(n) in ("AAC", "Opus", "AMR-NB", "AMR-WB")), None)
    if encoder is None:
        raise AssertionError("Encoder button not found")
    tap_node(encoder)
    gallery.series("encoder-menu", "Recording format menu (AAC, Opus, AMR-NB, AMR-WB)", ["AMR-WB", "AMR-NB"], "dialog", scroll=False)
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    vanished("AMR-NB")

    tap_node(bring_into_view(s("naming_settings"), "page"))
    gallery.series("file-names", "File names and artist dialog", [s("naming_record"), s("naming_clip"), s("naming_artist")], "dialog", scroll=False)
    tap_node(next(n for n in matching(s("cancel"), nodes())))
    vanished(s("naming_record"))
    tap_node(bring_into_view(s("nav_capture_settings"), "page"))  # collapse

    expand(s, "studio_help", [s("get_started")], gallery, "quick-start", "Quick start text and the recording guide button",
           [s("get_started"), s("capture_guide")])
    tap_node(bring_into_view(s("studio_help"), "page"))
    tap_node(bring_into_view(s("capture_guide"), "page"))
    gallery.series("recording-guide", "Recording guide dialog, first step", [s("guide_next")], "dialog", scroll=False)
    tap_node(next(n for n in matching(s("cancel"), nodes())))
    vanished(s("guide_next"))
    tap_node(bring_into_view(s("studio_help"), "page"))

    # Model and connection dialog, including the advanced AI block.
    scroll_to_top("page")
    tap_node(next(n for n in nodes() if s("configure") in label_of(n)))
    gallery.series("connection-dialog", "Model and connection dialog: provider, API key and model fields (empty), chat model, "
                   "save button, Recording AI preferences, automatic cloud transcription switch (off, disabled until a connection is saved)",
                   [s("key"), s("model_id")], "dialog",
                   [s("chat_model"), s("save_connection"), s("ai_advanced"), s("auto_transcribe_switch")])
    tap_node(bring_into_view(s("ai_advanced"), "dialog", exact=False))
    wait_for([s("ai_live_interval")])
    bring_into_view(s("ai_advanced"), "dialog", exact=False, to_top=True)
    gallery.series("recording-ai-preferences", "Recording AI preferences: live cloud interval, overlap, live highlights, provisional "
                   "on-device text for key points, MP3 compression, summary instructions",
                   [s("ai_live_interval"), s("ai_overlap")], "dialog",
                   [s("meeting_live_highlights"), s("ai_first"), s("ai_provisional_highlights"), s("ai_compress"), s("ai_custom_summary")])
    tap_node(next(n for n in matching(s("done"), nodes())))
    vanished(s("model_id"))

    # Slack dialog
    scroll_to_top("page")
    tap_node(matching("Slack", nodes())[0])
    gallery.series("slack-dialog", "Slack dialog: webhook URL field (empty, hidden), webhook help link, optional channel name",
                   ["Incoming webhook URL", s("ai_channel_label")], "dialog", [s("ai_webhook_help")])
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    vanished("Incoming webhook URL")
    return gallery


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    apk_sha = hashlib.sha256(Path(APK).read_bytes()).hexdigest()
    galleries = []
    try:
        for locale in LOCALES:
            galleries.append(run_locale(*locale))
    except BaseException:
        failure = OUT / "failure"
        failure.mkdir(exist_ok=True)
        try:
            (failure / "screen.png").write_bytes(screenshot())
            (failure / "screen.xml").write_bytes(adb("exec-out", "cat", "/sdcard/studio-screen.xml", check=False))
        except Exception as error:  # the emulator itself may be gone
            log(f"Could not save failure evidence: {error}")
        raise
    finally:
        if galleries:
            write_reports(galleries, apk_sha)
    log("Studio settings screenshots captured")


if __name__ == "__main__":
    sys.exit(main())
