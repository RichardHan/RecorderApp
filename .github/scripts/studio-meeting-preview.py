"""Exercise the installed APK on the disposable GitHub Actions emulator."""
import os
import re
import subprocess
import time
from pathlib import Path
from xml.etree import ElementTree

PACKAGE = "io.github.richardhan.voicenote"
PREVIEW = Path(os.environ["RUNNER_TEMP"]) / "studio-preview"


def adb(*args, data=None):
    return subprocess.run(["adb", *args], input=data, stdout=subprocess.PIPE, check=True).stdout


def launch():
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/.StudioActivity")


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/studio-screen.xml")
    return list(ElementTree.fromstring(adb("exec-out", "cat", "/sdcard/studio-screen.xml")).iter("node"))


def find(label, scroll=False):
    labels = []
    for attempt in range(6):
        tree = nodes()
        labels = [n.get("text") for n in tree if n.get("text")]
        for node in tree:
            if node.get("text") == label or node.get("content-desc") == label:
                return node
        if scroll and attempt > 0:
            adb("shell", "input", "swipe", "490", "1530", "490", "580", "450")
        time.sleep(0.4)
    raise AssertionError(f"Missing {label!r}. Visible labels: {labels}")


def tap_node(node):
    left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
    adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))


def tap(label, scroll=False):
    tap_node(find(label, scroll))


def bounds_of(node):
    return tuple(map(int, re.findall(r"\d+", node.get("bounds") or "0 0 0 0")))


def labelled(node, label):
    return label in (node.get("text") or "") or label in (node.get("content-desc") or "")


def find_switch(label, checked, scroll=False):
    """Find the switch row labelled `label` in the given state.

    Compose may expose the label on the switch node itself, on a child, or as a sibling text node that sits
    inside the switch bounds, so accept any of those.
    """
    seen = []
    for attempt in range(6):
        tree = nodes()
        switches = [n for n in tree if n.get("class") == "android.widget.Switch" or n.get("checkable") == "true"]
        seen = [(n.get("class"), n.get("checked"), n.get("text"), n.get("content-desc"), n.get("bounds")) for n in switches]
        texts = [n for n in tree if labelled(n, label)]
        for node in switches:
            if node.get("checked") != str(checked).lower():
                continue
            left, top, right, bottom = bounds_of(node)
            if any(labelled(child, label) for child in node.iter("node")) or any(
                    left <= bounds_of(t)[0] and top <= bounds_of(t)[1] and bounds_of(t)[2] <= right and bounds_of(t)[3] <= bottom
                    for t in texts):
                return node
        if scroll and attempt > 0:
            adb("shell", "input", "swipe", "490", "1530", "490", "580", "450")
        time.sleep(0.4)
    raise AssertionError(f"Missing switch {label!r} in state {checked}. Switches: {seen}. "
                         f"Texts: {[n.get('text') for n in nodes() if n.get('text')]}")


def enter_text(label, value):
    tap(label, scroll=True)
    for _ in range(3):
        for _ in range(6):
            field = next((node for node in nodes() if node.get("class") == "android.widget.EditText"
                          and node.get("focused") == "true"), None)
            if field is not None:
                break
            time.sleep(0.25)
        else:
            raise AssertionError(f"Input for {label!r} did not receive focus")

        # Replace the full draft if a delayed Android IME consumed part of a prior attempt.
        adb("shell", "input", "keycombination", "KEYCODE_CTRL_LEFT", "KEYCODE_A")
        adb("shell", "input", "keyevent", "KEYCODE_DEL")
        adb("shell", "input", "text", value.replace(" ", "%s"))
        if any(node.get("text") == value and node.get("focused") == "true" for node in nodes()):
            return
    raise AssertionError(f"The focused input did not contain {value!r}")


def open_ai_tools(title="產品週會"):
    """AI meeting tools open from a recording: Recordings, the recording, then its AI page."""
    tap("Recordings")
    tap(title, scroll=True)
    tap("AI")


def screenshot(name):
    (PREVIEW / name).write_bytes(adb("exec-out", "screencap", "-p"))


launch()
find("Start recording")
# The record screen is for starting a recording; AI meeting tools open from a recording in the library.
assert not any(n.get("text") == "AI meeting tools" for n in nodes())
screenshot("studio.png")
assert not any(n.get("text") == "Meeting agenda and notes" for n in nodes())
tap("Recording options")
find("Meeting agenda and notes")
find("Not filled in")
# With no offline model and no cloud API on the emulator, both caption switches are shown off, with a setup hint.
find_switch("On-device captions", False)
find("Download an offline model in Settings first.")
find_switch("Cloud transcription", False)
find("Add a cloud API in Settings first.")
screenshot("recording-options.png")
adb("shell", "input", "keyevent", "KEYCODE_BACK")
assert not any(n.get("text") == "Slack" for n in nodes())
tap("Recordings")
find("Search recordings and transcripts")
find("Your recordings will appear here.")
tap("Settings")
find("Connections")
find("Google Drive · Not connected")
find("Slack")
screenshot("settings.png")
tap("Recording preferences", scroll=True)
tap("File names and artist", scroll=True)
find("Recording filename prefix")
find("Edited clip filename prefix")
find("Default artist")
screenshot("file-names.png")
tap("Cancel")
battery_labels = ("Battery optimization for background recording", "Battery settings · currently unrestricted")
for _ in range(6):
    visible = {node.get("text") for node in nodes()}
    battery_label = next((label for label in battery_labels if label in visible), None)
    if battery_label:
        break
    adb("shell", "input", "swipe", "490", "1530", "490", "580", "450")
assert battery_label, "Battery settings entry missing"
tap(battery_label)
assert any(node.get("package") == "com.android.settings" for node in nodes()), "Android settings did not open"
screenshot("battery-settings.png")
adb("shell", "input", "keyevent", "KEYCODE_BACK")
adb("shell", "am", "force-stop", PACKAGE)
launch()
tap("Settings")
tap("Slack", scroll=True)
find("Channel display name (optional)")
screenshot("slack-optional.png")
tap("Done")
adb("shell", "am", "force-stop", PACKAGE)
adb("install", "-r", "studio/build/outputs/apk/androidTest/debug/studio-debug-androidTest.apk")
out = adb("shell", "am", "instrument", "-w", "-e", "class",
          PACKAGE + ".LocalServiceTest#driveConnectionIsSavedOnlyAfterDriveConfirmsTheAccount",
          "-e", "previewConnections", "true", PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner")
if b"OK (1 test)" not in out:
    raise AssertionError(out.decode(errors="replace"))
launch()
tap("Settings")
find("Google Drive · Connected")
find("studio-preview@example.invalid")
find("Verify connection")
screenshot("drive-connected.png")
drive_network = "Back up on unmetered networks only"
tap_node(find_switch(drive_network, False, scroll=True))
find_switch(drive_network, True)
screenshot("drive-backup-switches.png")
tap_node(find_switch(drive_network, True))
find_switch(drive_network, False)
tap("Disconnect Drive", scroll=True)
find("Google Drive · Not connected")
tap("Record")
adb("shell", "pm", "grant", PACKAGE, "android.permission.RECORD_AUDIO")
adb("shell", "pm", "grant", PACKAGE, "android.permission.POST_NOTIFICATIONS")
tap("Start recording")
find("Finish recording")
screenshot("studio-recording.png")
tap("Finish recording")
tap("Recordings")
find("More")
assert not any(n.get("text") == "Import transcript" for n in nodes())
screenshot("recordings.png")
tap("More")
find("Recording details")
adb("shell", "input", "keyevent", "KEYCODE_BACK")
find("More")
title = next(node.get("text") for node in nodes() if (node.get("text") or "").startswith("Recording-"))
tap(title)
find("Play")
tap("Transcript")
find("Import transcript")
screenshot("meeting-transcribe.png")
tap("Back")
find("Filters and tools")

# Generate a bilingual result through the app's real client and a loopback-only mock.
adb("shell", "am", "force-stop", PACKAGE)
adb("install", "-r", "studio/build/outputs/apk/androidTest/debug/studio-debug-androidTest.apk")
out = adb("shell", "am", "instrument", "-w", "-e", "class",
          PACKAGE + ".LocalServiceTest#meetingToolsSendOnlyTextAndKeepValidatedResultsPerRecording",
          "-e", "previewFixture", "true", PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner")
if b"OK (1 test)" not in out:
    raise AssertionError(out.decode(errors="replace"))

launch()
open_ai_tools()
tap("Summary")
tap("Bilingual transcript")
tap("繁體中文")
tap("Original only", scroll=True)
find("Plan agreed.", scroll=True)
assert not any(node.get("text") == "已同意計畫。" for node in nodes())
tap("Translation only")
find("已同意計畫。", scroll=True)
assert not any(node.get("text") == "Plan agreed." for node in nodes())
screenshot("translation-only.png")
tap("Both languages")
find("Plan agreed.", scroll=True)
find("已同意計畫。", scroll=True)
find("寄出草稿。", scroll=True)
screenshot("bilingual.png")
adb("shell", "am", "force-stop", PACKAGE)
launch()
open_ai_tools()
tap("Summary")
tap("Action items")
enter_text("New task", "Review the design")
# Hide the Android input method before tapping the checklist action.
adb("shell", "input", "keyevent", "KEYCODE_BACK")
tap("Add to checklist", scroll=True)
find("Review the design", scroll=True)
screenshot("tasks.png")
adb("shell", "am", "force-stop", PACKAGE)
launch()
open_ai_tools()
tap("Summary")
tap("Action items")
find("Review the design", scroll=True)

adb("shell", "am", "force-stop", PACKAGE)
launch()
open_ai_tools()
tap("Summary")
tap("Decisions")
enter_text("Add a decision manually", "Approve the pilot")
adb("shell", "input", "keyevent", "KEYCODE_BACK")
tap("Done", scroll=True)
find("Approve the pilot", scroll=True)
adb("shell", "am", "force-stop", PACKAGE)
launch()
open_ai_tools()
tap("Summary")
tap("Decisions")
find("Approve the pilot", scroll=True)
screenshot("decisions.png")

# Review first-launch proportions on a narrow, Traditional Chinese phone in dark mode.
adb("shell", "am", "force-stop", PACKAGE)
adb("shell", "wm", "size", "900x1950")
adb("shell", "wm", "density", "395")
adb("shell", "cmd", "uimode", "night", "yes")
adb("shell", "cmd", "locale", "set-app-locales", PACKAGE, "--user", "0", "--locales", "zh-Hant")
launch()
find("開始錄音")
find("錄音選項")
assert not any(n.get("text") == "AI 會議工具" for n in nodes())
screenshot("studio-zh-dark.png")
tap("錄音檔")
find("產品週會")
screenshot("library-zh-dark.png")
tap("產品週會")
find("錄音")
find("0:00 / 0:09")
screenshot("player-zh-dark.png")
tap("逐字稿")
find("Plan agreed.\nSend the draft.")
screenshot("transcript-zh-dark.png")
tap("AI")
find("摘要")
screenshot("summary-zh-dark.png")
tap("摘要")
find("雙語逐字稿")
screenshot("tools-zh-dark.png")
