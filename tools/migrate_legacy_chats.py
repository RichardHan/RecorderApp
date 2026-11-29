"""Add RecorderApp debug's private Q&A to its public text export for Studio import."""
import argparse
import csv
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile


def add_chats(source, destination, read_chat):
    with zipfile.ZipFile(source) as old, tempfile.TemporaryDirectory(dir=destination.parent) as tmp:
        index = old.getinfo("index.csv")
        if index.file_size > 8 * 1024 * 1024:
            raise ValueError("The legacy recording index is too large.")
        rows = csv.DictReader(io.StringIO(old.read(index).decode("utf-8-sig")))
        if "recording_id" not in (rows.fieldnames or []):
            raise ValueError("Choose the ZIP exported by legacy RecorderApp.")
        ids = set()
        for row in rows:
            key = row["recording_id"]
            if not re.fullmatch(r"[0-9]+", key) or key in ids:
                raise ValueError("Unexpected recording ID in the legacy index.")
            ids.add(key)
        folders = {}
        seen = set()
        total = 0
        count = 0
        result = Path(tmp) / "migration.zip"
        with zipfile.ZipFile(result, "w", compression=zipfile.ZIP_DEFLATED) as new:
            new.writestr("index.csv", old.read(index))
            for item in old.infolist():
                match = re.fullmatch(r"(([0-9]+)(?:_[^/\\]{1,60})?)/(transcript\.txt|summary\.md)", item.filename)
                if not match:
                    continue
                folder, key = match.group(1, 2)
                total += item.file_size
                if (key not in ids or folders.setdefault(key, folder) != folder or item.filename in seen
                        or item.file_size > 8 * 1024 * 1024 or total > 256 * 1024 * 1024):
                    raise ValueError("Inconsistent or oversized legacy export.")
                seen.add(item.filename)
                with old.open(item) as src, new.open(item.filename, "w") as dst:
                    shutil.copyfileobj(src, dst)
            for key in sorted(ids, key=int):
                raw = read_chat(key)
                if raw is None:
                    continue
                if len(raw) > 8 * 1024 * 1024:
                    raise ValueError(f"Chat for {key} exceeds the Studio document limit.")
                history = json.loads(raw)
                if str(history["recordingId"]) != key or not isinstance(history["messages"], list):
                    raise ValueError(f"Recording ID mismatch in chat for {key}.")
                if history["messages"]:
                    new.writestr(f"{folders.get(key, key)}/chat.json", raw)
                    count += 1
        result.chmod(0o600)
        os.link(result, destination)  # Atomic publication that never replaces an existing file.
        return count


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    parser.add_argument("--serial", help="ADB serial when more than one device is connected")
    args = parser.parse_args()
    if args.destination.exists():
        parser.error("Choose a new destination filename.")
    adb = ["adb"] + (["-s", args.serial] if args.serial else [])
    sandbox = ["run-as", "com.eva.recorderapp.debug"]
    subprocess.run(adb + ["shell", *sandbox, "id"], check=True, stdout=subprocess.DEVNULL)

    def read_chat(key):
        path = f"files/ai_transcripts/v1/{key}/chat.json"
        probe = subprocess.run(adb + ["shell", *sandbox, "test", "-f", path], capture_output=True)
        if probe.returncode == 1 and not (probe.stdout.strip() or probe.stderr.strip()):
            return None
        probe.check_returncode()
        return subprocess.check_output(adb + ["exec-out", *sandbox, "cat", path])

    count = add_chats(args.source, args.destination, read_chat)
    print(f"Saved {count} recording chat histories in {args.destination}")


if __name__ == "__main__":
    main()
