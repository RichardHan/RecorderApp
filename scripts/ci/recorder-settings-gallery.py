"""Drive the installed RecorderApp APK through its visible settings UI."""

import html
import json
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET


PACKAGE = "com.eva.recorderapp.debug"
GALLERY = Path("settings-gallery")
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
TAB_LABELS = ("Audio", "Files", "Transcription", "Cloud", "AI")
TAB_NAMES = {"Transcription": "Transcribe"}
TAB_ANCHORS = {
    "Audio": "App language",
    "Files": "Recordings",
    "Transcription": "Refresh",
    "Cloud": "Not signed in",
    "AI": "Defaults for new recordings",
}


def adb(*args):
    return subprocess.check_output(("adb", *args), timeout=30)


def bounds(node):
    return tuple(map(int, re.findall(r"\d+", node.get("bounds", ""))))


def ui():
    adb("shell", "uiautomator", "dump", "/data/local/tmp/settings-window.xml")
    return ET.fromstring(adb("exec-out", "cat", "/data/local/tmp/settings-window.xml"))


def matches(tree, label, package=PACKAGE):
    return [
        node for node in tree.iter("node")
        if node.get("package") == package
        and any(label in node.get(attribute, "").splitlines()
                for attribute in ("text", "content-desc"))
        and (box := bounds(node)) and box[2] > box[0] and box[3] > box[1]
    ]


def wait_for(*labels, package=PACKAGE):
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        tree = ui()
        if all(matches(tree, label, package) for label in labels):
            return tree
        time.sleep(0.4)
    raise RuntimeError(f"Expected visible labels {labels} in {package}")


def tap(node):
    left, top, right, bottom = bounds(node)
    adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))


def click(label):
    tap(matches(wait_for(label), label)[0])


def back():
    adb("shell", "input", "keyevent", "KEYCODE_BACK")


def swipe(direction):
    size = adb("shell", "wm", "size").decode().splitlines()[-1]
    width, height = map(int, re.search(r"(\d+)x(\d+)", size).groups())
    x = width // 2
    # Overlap adjacent pages and keep the gesture inside the content.
    y = [height * 82 // 100, height * 37 // 100]
    if direction == "up":
        y.reverse()
    adb("shell", "input", "swipe", str(x), str(y[0]), str(x), str(y[1]), "520")
    time.sleep(0.35)


def find(label, direction="down"):
    for _ in range(25):
        tree = ui()
        if nodes := matches(tree, label):
            return tree, nodes[0]
        swipe(direction)
    raise RuntimeError(f"Could not scroll to {label}")


def toggle(label, direction="down"):
    tree, node = find(label, direction)
    left, top, _, bottom = bounds(node)
    label_center = (top + bottom) // 2
    controls = []
    # A Compose layout Row has no accessibility node. Locate its trailing
    # switch by alignment with the visible label in the flattened tree.
    for candidate in tree.iter("node"):
        if (candidate.get("package") != PACKAGE or candidate.get("enabled") != "true"
                or candidate.get("checkable") != "true"):
            continue
        switch_left, switch_top, switch_right, switch_bottom = bounds(candidate)
        switch_center = (switch_top + switch_bottom) // 2
        distance = abs(switch_center - label_center)
        if (switch_left > left and switch_right > switch_left
                and switch_bottom > switch_top and distance <= switch_bottom - switch_top):
            controls.append((distance, candidate))
    if not controls:
        raise RuntimeError(f"No enabled switch aligned with {label}")
    tap(min(controls, key=lambda control: control[0])[1])


class Gallery:
    def __init__(self):
        GALLERY.mkdir()
        self.entries = []

    def capture(self, slug, title, *labels, package=PACKAGE):
        wait_for(*labels, package=package)
        return self.save(slug, title)

    def save(self, slug, title):
        png = adb("exec-out", "screencap", "-p")
        if not png.startswith(PNG_SIGNATURE) or not png.endswith(b"IEND\xaeB`\x82"):
            raise RuntimeError(f"Invalid PNG for {slug}")
        filename = f"{slug}.png"
        (GALLERY / filename).write_bytes(png)
        self.entries.append({"title": title, "file": filename})
        print(f"Captured {title}", flush=True)

    def pages(self, tab):
        name = TAB_NAMES.get(tab, tab)
        click(tab)
        # The pager's tab selection is not consistently exposed by UI Automator.
        # Require the destination's content before the first screenshot.
        wait_for("Settings", tab, TAB_ANCHORS[tab])
        previous = None
        for number in range(1, 31):
            tree = wait_for("Settings", tab)
            if any(matches(tree, anchor) for other, anchor in TAB_ANCHORS.items() if other != tab):
                raise RuntimeError(f"Another settings tab became visible while capturing {tab}")
            current = [
                (node.get("text"), node.get("content-desc"), node.get("bounds"))
                for node in tree.iter("node") if node.get("package") == PACKAGE
            ]
            if current == previous:
                return
            self.save(f"{name.lower()}-{number:02}", f"{name} · page {number}")
            previous = current
            swipe("down")
        raise RuntimeError(f"Could not reach the end of {tab}")

    def dialog(self, control, slug, title, *labels, switch=False, direction="down"):
        if switch:
            toggle(control, direction)
        else:
            tap(find(control, direction)[1])
        self.capture(slug, title, *labels)
        click("Cancel")
        wait_for("Settings", *TAB_LABELS)

    def finish(self):
        metadata = {
            "sha": os.environ["GITHUB_SHA"],
            "apk_sha256": os.environ["APK_SHA256"],
            "device": os.environ["SCREENSHOT_DEVICE"],
            "api": os.environ["SCREENSHOT_API"],
            "screenshots": self.entries,
        }
        (GALLERY / "manifest.json").write_text(json.dumps(metadata, indent=2) + "\n")
        cards = []
        for entry in self.entries:
            name = html.escape(entry["file"])
            title = html.escape(entry["title"])
            cards.append(
                f'<figure><a href="{name}"><img loading="lazy" src="{name}" alt="{title}"></a>'
                f'<figcaption>{title} · <a href="{name}" download>PNG</a></figcaption></figure>'
            )
        device, api, sha, digest = (
            html.escape(metadata[key]) for key in ("device", "api", "sha", "apk_sha256")
        )
        (GALLERY / "index.html").write_text(f"""<!doctype html>
<html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<title>RecorderApp settings</title>
<style>
body {{ font: 1rem system-ui; color-scheme: light dark; max-width: 85rem; margin: auto; padding: 1rem }}
code {{ overflow-wrap: anywhere }}
main {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 15rem), 1fr)); gap: 1rem }}
figure {{ margin: 0; border: 1px solid gray; border-radius: .75rem; overflow: hidden }}
img {{ width: 100%; display: block }}
figcaption {{ padding: .75rem }}
</style>
<h1>RecorderApp settings</h1>
<p>{device} · API {api} · commit <code>{sha}</code></p>
<p>APK SHA-256 <code>{digest}</code></p>
<main>{"".join(cards)}</main>
</html>
""")
        listed = {entry["file"] for entry in self.entries}
        if len(listed) != len(self.entries) or listed != {p.name for p in GALLERY.glob("*.png")}:
            raise RuntimeError("Gallery manifest and PNG filenames differ")
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            print(f"### RecorderApp settings ({device}, API {api})\n", file=summary)
            print(f"Commit `{sha}` · APK SHA-256 `{digest}`\n", file=summary)
            for entry in self.entries:
                print(f"- {entry['title']} — `{entry['file']}`", file=summary)


def main():
    # Resolve the actual launcher, then use the same onboarding and menu as a user.
    adb("shell", "am", "start", "-W", "-a", "android.intent.action.MAIN",
        "-c", "android.intent.category.LAUNCHER",
        "-n", f"{PACKAGE}/com.eva.feature_onboarding.OnBoardingActivity")
    click("Skip")
    click("More Options")
    click("Settings")
    wait_for("Settings", *TAB_LABELS)
    gallery = Gallery()
    gallery.pages("Audio")
    gallery.dialog("Pause Recorder", "audio-pause-call", "Audio · phone permission",
                   "Pause Recorder", "Request", direction="up")
    gallery.dialog("Add Location", "audio-location", "Audio · location permission",
                   "Add Location", "Request")
    tap(find("App language", "up")[1])
    gallery.capture("audio-app-language", "Audio · Android app language",
                    "App language", package="com.android.settings")
    back()

    gallery.pages("Files")
    gallery.dialog("Export Item Prefix", "files-export-prefix", "Files · export item prefix",
                   "Export Item Prefix", "Prefix", "Cancel", direction="up")
    gallery.dialog("Set Artist name", "files-artist", "Files · artist name",
                   "Include your name in audio metadata", "Cancel", direction="up")
    gallery.dialog("Naming Prefix", "files-naming-prefix", "Files · naming prefix",
                   "Recording prefix", "Cancel", direction="up")
    click("Extra information")
    gallery.capture("settings-menu", "Settings overflow menu", "About")
    click("About")
    gallery.capture("settings-about", "About RecorderApp", "Code", "Author")
    back()

    gallery.pages("Transcription")
    tap(find("Model downloadable", "up")[1])
    gallery.capture("transcribe-download", "Transcribe · model download confirmation",
                    "Download on Wi-Fi only", "Allow mobile data")
    back()
    gallery.pages("Cloud")
    gallery.pages("AI")

    # Start at the top again and capture each disclosure through the real screen.
    find("Defaults for new recordings", "up")
    gallery.dialog("Live cloud", "ai-default-live-consent", "AI · recording defaults live-cloud consent",
                   "Enable advanced live cloud mode?", switch=True)
    gallery.dialog("Summarize after transcription", "ai-auto-summary", "AI · automatic summaries",
                   "Enable automatic summaries?", switch=True)
    gallery.dialog("Automatically transcribe saved recordings in the cloud", "ai-auto-transcription",
                   "AI · automatic cloud transcription", "Enable automatic cloud transcription?", switch=True)
    gallery.dialog("Live cloud", "ai-default-live-consent", "AI · recording defaults live-cloud consent",
                   "Enable advanced live cloud mode?", switch=True)
    gallery.dialog("Enable live cloud mode", "ai-live-consent", "AI · live-cloud consent",
                   "Enable advanced live cloud mode?", switch=True)
    gallery.dialog("Reuse transcription API key for summaries", "ai-reuse-key", "AI · reuse transcription key",
                   "Reuse the transcription key for summaries?", switch=True)
    gallery.dialog("Test summary settings", "ai-test-summary", "AI · saved summary test confirmation",
                   "Test saved summary settings?")
    gallery.dialog("Enable Slack sync", "ai-slack-consent", "AI · Slack sync consent",
                   "Enable Slack sync?", switch=True)
    for header, label, slug in (
        ("Advanced post-recording transcription", "Skip nearly silent segments", "advanced"),
        ("Usage", "Unit price (per million tokens, optional)", "usage"),
    ):
        tap(find(header)[1])
        find(label)
        gallery.capture(f"ai-{slug}", f"AI · {header}", "Settings", label)
    gallery.finish()


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        print(error.output.decode(errors="replace").strip(), flush=True)
        raise
