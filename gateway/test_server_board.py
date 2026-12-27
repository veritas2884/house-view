import asyncio
import json
from pathlib import Path
import tempfile
import unittest

from dash_source import answer
from server_board import Board


class Projection(unittest.TestCase):
    def test_only_approved_fields_and_referenced_art(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            photos = root/"art"
            photos.mkdir()
            ref = "0123456789abcdef.jpg"
            path = photos/ref
            entry = dict(art=ref, user="viewer", device="private", title="Film", ip="private")
            source = root/"snapshot.json"
            source.write_text(json.dumps(dict(plex=dict(streams=[entry]), secret="private",
                seerr=dict(recent=[dict(by="private", title={"bad":"private"})]),
                alerts=dict(list=[dict(text="private", subject="private")]),
                tautulli=dict(top_users=[entry], recent=[entry], by_hour=[{"private":42}]))))
            data = answer("snapshot\n", root)
            self.assertNotIn("private", json.dumps(data))
            self.assertEqual(data["plex"]["streams"][0]["user"], "viewer")
            self.assertEqual(data["tautulli"]["recent"][0]["user"], "viewer")
            for cmd in ["", "snapshot;id", "snapshot\nhistory", "art ../../secret", "art "+ref.upper(), "art "+ref+"x"]:
                with self.assertRaises(ValueError):
                    answer(cmd+"\n", root)
            path.symlink_to(source)
            with self.assertRaises(OSError):
                answer("art "+ref+"\n", root)
            path.unlink()
            path.write_bytes(b"\xff\xd8fixture")
            self.assertIn("jpeg", answer("art "+ref+"\n", root))
            path.write_bytes(b"\xff\xd8" + bytes(196609))
            with self.assertRaises(ValueError):
                answer("art "+ref+"\n", root)
            photos.rename(root/"folder")
            photos.symlink_to(root/"folder")
            with self.assertRaises(OSError):
                answer("art "+ref+"\n", root)
            source.write_text("{}")
            with self.assertRaises(ValueError):
                answer("art "+ref+"\n", root)


class Pipe(unittest.IsolatedAsyncioTestCase):
    async def test_serial_requests_and_timeout_cleanup(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)/"board.sock"
            board = Board(path)
            context = board.lifetime(None)
            await context.__anext__()
            self.assertEqual(path.stat().st_mode & 0o777, 0o600)
            r, w = await asyncio.open_unix_connection(str(path))
            for _ in range(10):
                if board.pipe:
                    break
                await asyncio.sleep(.01)
            self.assertIsNotNone(board.pipe)
            try:
                first = asyncio.create_task(board.read("snapshot"))
                second = asyncio.create_task(board.read("history"))
                self.assertEqual(await asyncio.wait_for(r.readline(), 1), b"snapshot\n")
                w.write(b'{"ts":1}\n')
                self.assertEqual(await first, {"ts":1})
                self.assertEqual(await asyncio.wait_for(r.readline(), 1), b"history\n")
                second.cancel()
                with self.assertRaises(asyncio.CancelledError):
                    await second
                self.assertFalse(await asyncio.wait_for(r.read(), 1))
                self.assertIsNone(board.pipe)
            finally:
                w.close()
                await w.wait_closed()
                await context.aclose()
