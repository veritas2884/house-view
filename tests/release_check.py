"""Check the packaged installer and public download path from a clean checkout."""
import hashlib
import re
import stat
import subprocess
import unittest
import zipfile
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import unquote

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "build"
ZIP = OUT / "House-View-Setup.zip"
LATEST = "https://github.com/veritas2884/house-view/releases/latest"
PAGES = {"Try House View.html", "Set up House View.html"}
OLD_ACCESS = re.compile(
    r"\binvite[- ]only\b|\bprivate (?:release|download|setup kit)|"
    r"\b(?:github|repository) invitation|accepting an invitation|sign in to github", re.I
)


class ReleaseTest(unittest.TestCase):
    def test_zip_matches_sources(self):
        tracked = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT).decode().split("\0")
        names = {"house-view.js", "README.md", "Start here.md", "AI_SETUP.md", "site/sycamore.png"} | PAGES
        names.update(p for p in tracked if p.startswith(("clients/", "gateway/"))
                     and not p.endswith(".gitignore"))
        self.assertTrue({"clients/README.md", "gateway/README.md"} <= names)
        with zipfile.ZipFile(ZIP) as archive:
            self.assertEqual(sorted(i.orig_filename for i in archive.infolist()), sorted(names))
            for info in archive.infolist():
                with self.subTest(file=info.filename):
                    self.assertFalse(stat.S_ISLNK(info.external_attr >> 16))
                    self.assertFalse(info.extra or info.comment)
                    self.assertEqual(info.date_time, (1980, 1, 1, 0, 0, 0))
                    self.assertEqual(bool(info.external_attr >> 16 & 0o111), info.filename.endswith(".sh"))
                    source = (OUT if info.filename in PAGES else ROOT) / info.filename
                    self.assertTrue(archive.read(info) == source.read_bytes(), "stale ZIP member")

    def test_checksum(self):
        digest = hashlib.sha256(ZIP.read_bytes()).hexdigest()
        self.assertEqual((OUT / "SHA256SUMS.txt").read_text(), f"{digest}  {ZIP.name}\n")

    def test_public_links(self):
        links = []
        parser = HTMLParser()
        parser.handle_starttag = lambda tag, attrs: links.append(dict(attrs).get("href")) if tag == "a" else None
        parser.feed((OUT / "public/index.html").read_text())
        for url in [LATEST, f"{LATEST}/download/{ZIP.name}"]:
            self.assertIn(url, links)
            self.assertIn(f"]({url})", (ROOT / "README.md").read_text())
        self.assertIn(f"{LATEST}/download/SHA256SUMS.txt", (ROOT / "README.md").read_text())
        self.assertIn('name="robots" content="noindex', (OUT / "public/index.html").read_text())
        self.assertIn("X-Robots-Tag: noindex", (OUT / "public/_headers").read_text())
        with zipfile.ZipFile(ZIP) as archive:
            for name in archive.namelist():
                if not name.endswith(".png"):
                    self.assertIsNone(OLD_ACCESS.search(archive.read(name).decode()), name)
        for f in ["index.html", "demo.js"]:
            self.assertIsNone(OLD_ACCESS.search((OUT / "public" / f).read_text()), f)
        for path in [*ROOT.glob("*.md"), ROOT / "clients/README.md", ROOT / "gateway/README.md"]:
            for link in re.findall(r"\]\(([^)]+)\)", path.read_text()):
                if not link.startswith(("https://", "#")):
                    target = (path.parent / unquote(link.split("#")[0].strip("<>"))).resolve()
                    self.assertTrue(target.is_relative_to(ROOT) and target.is_file(), link)


if __name__ == "__main__":
    unittest.main()
