import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from migrate_legacy_chats import add_chats


class LegacyChatExportTest(unittest.TestCase):
    def test_migrate_only_indexed_recordings_and_keep_existing_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            source, output = folder / "input.zip", folder / "migration.zip"
            with zipfile.ZipFile(source, "w") as archive:
                archive.writestr("index.csv", "\ufeffrecording_id,title\n12,Weekly\n98,Notes\n")
                archive.writestr("12_Weekly/transcript.txt", "Test transcript")
                archive.writestr("12_Weekly/summary.md", "# Summary")
                archive.writestr("private/settings.json", "out of scope")
            history = json.dumps({"recordingId": 12, "messages": [{"role": "USER", "text": "When?"}]}).encode()
            visited = []

            def read(key):
                visited.append(key)
                return history if key == "12" else None

            original = source.read_bytes()
            self.assertEqual(add_chats(source, output, read), 1)
            self.assertEqual(visited, ["12", "98"])
            with zipfile.ZipFile(output) as archive:
                self.assertEqual(set(archive.namelist()), {"index.csv", "12_Weekly/transcript.txt", "12_Weekly/summary.md", "12_Weekly/chat.json"})
                self.assertEqual(archive.read("12_Weekly/chat.json"), history)
            self.assertEqual(source.read_bytes(), original)
            with self.assertRaises(FileExistsError):
                add_chats(source, output, read)
            bad = folder / "wrong.zip"
            with self.assertRaises(ValueError):
                add_chats(source, bad, lambda key: b'{"recordingId":77,"messages":[]}')
            self.assertFalse(bad.exists())


if __name__ == "__main__":
    unittest.main()
