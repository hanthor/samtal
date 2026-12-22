"""Unit tests for frame.py (needs Pillow; no Gradle, no network).

    python3 -m unittest discover -s dev/readme -p 'test_*.py'
"""
import pathlib
import re
import tempfile
import unittest

from PIL import Image, ImageDraw

import frame

ROOT = pathlib.Path(__file__).resolve().parents[2]


class FrameTest(unittest.TestCase):
    def test_a_picture_is_only_replaced_when_it_looks_different(self):
        with tempfile.TemporaryDirectory() as folder:
            path = pathlib.Path(folder, "screen.webp")
            picture = Image.new("RGB", (400, 800), "white")
            self.assertTrue(frame.save(picture, path))
            date = picture.copy()
            ImageDraw.Draw(date).rectangle((10, 10, 30, 20), fill="black")
            self.assertFalse(frame.save(date, path), "a date")
            button = picture.copy()
            ImageDraw.Draw(button).rectangle((10, 10, 110, 60), fill="black")
            self.assertTrue(frame.save(button, path), "a button")

    def test_the_status_bar_can_be_read_on_light_and_dark(self):
        self.assertEqual((255, 255, 255), frame.ink((20, 20, 24)))
        self.assertEqual((28, 28, 32), frame.ink((245, 246, 250)))

    def test_every_picture_in_the_docs_exists(self):
        for page in ("README.md", "docs/SCREENSHOT_WALKTHROUGH.md"):
            text = (ROOT / page).read_text()
            for link in re.findall(r'(?:src|srcset|href)="([^"#]+)"|\]\(([^)#]+)\)', text):
                target = link[0] or link[1]
                if not target.startswith(("http", "mailto:")):
                    self.assertTrue(((ROOT / page).parent / target.split("#")[0]).exists(), f"{page}: {target}")


if __name__ == "__main__":
    unittest.main()
