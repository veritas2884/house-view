"""Dedicated wall-only, read-only stream. No monitoring data at rest."""
import asyncio
import base64
import json
import os
import re
import stat
from aiohttp import web


class Board:
    def __init__(self, path):
        self.path = path
        self.pipe = None
        self.lock = asyncio.Lock()

    async def lifetime(self, app):
        if self.path.exists() and not stat.S_ISSOCK(self.path.lstat().st_mode):
            raise RuntimeError("Board socket unavailable")
        server = await asyncio.start_unix_server(self.attach, path=str(self.path), limit=524288)
        os.chmod(self.path, 0o600)
        try:
            yield
        finally:
            server.close()
            await server.wait_closed()
            if self.pipe:
                self.pipe[1].close()
            self.path.unlink(missing_ok=True)

    def attach(self, reader, writer):
        if self.pipe:
            self.pipe[1].close()
        self.pipe = reader, writer

    async def read(self, command):
        async with self.lock:
            if not self.pipe or self.pipe[0].at_eof():
                raise web.HTTPServiceUnavailable()
            reader, writer = self.pipe
            try:
                writer.write((command + "\n").encode("ascii"))
                await writer.drain()
                line = await asyncio.wait_for(reader.readline(), timeout=10)
                if not line.endswith(b"\n"):
                    raise ValueError()
                reply = json.loads(line)
            except (Exception, asyncio.CancelledError):
                # Never allow a delayed reply to answer the next request.
                writer.close()
                if self.pipe and self.pipe[1] is writer:
                    self.pipe = None
                raise
            if not isinstance(reply, dict) or not reply:
                raise web.HTTPServiceUnavailable()
            return reply


def routes_for_board(routes, board, authorize, throttle):
    @routes.get("/v1/board")
    @routes.get("/v1/board/history")
    @routes.get("/v1/board/art/{name}")
    async def board_data(r):
        session = authorize(r)
        name = r.match_info.get("name")
        command = "history" if r.path.endswith("/history") else "snapshot"
        if name:
            if not re.fullmatch(r"[0-9a-f]{16}\.jpg", name):
                raise web.HTTPNotFound()
            command = "art " + name
        throttle(r, "board-" + command.split()[0], 150 if name else 45)
        try:
            data = await asyncio.wait_for(board.read(command), 14)
        except (TimeoutError, asyncio.TimeoutError, ConnectionError, ValueError):
            raise web.HTTPServiceUnavailable()
        if authorize(r) is not session:
            raise web.HTTPForbidden()
        if name:
            return web.Response(body=base64.b64decode(data["jpeg"], validate=True), content_type="image/jpeg")
        return web.json_response(data)
