"""A bounded view onto just one queue. The display never passes player or provider IDs."""
import asyncio
import hashlib
import ipaddress
import json
import os
import time
from pathlib import Path

import aiohttp
from aiohttp import web

from cameras import read_bytes
from music import destination, label
from projection import notice_time


def limits(queue):
    def index(key):
        value = queue.get(key)
        return value if type(value) is int and value >= 0 else -1
    current = index("current_index")
    return current, max(current, index("last_locked_index"), index("index_in_buffer"))


def projection(queue, items, base):
    current, locked = limits(queue)
    ids = [item["queue_item_id"] for item in items]
    if any(not isinstance(k, str) or not k for k in ids) or len(set(ids)) != len(items):
        raise ValueError()
    rows = []
    for offset, item in enumerate(items):
        media = item.get("media_item") or {}
        title = label(media.get("name")) or label(item.get("name")) or "Untitled"
        artists = ", ".join(label(a.get("name")) for a in (media.get("artists") or [])[:3])
        pos = base + offset
        automatic = item.get("added_by_autoplay") is True
        rows.append(dict(title=title, artist=artists, auto=automatic, at=pos,
                         movable=current >= 0 and pos > locked and not automatic, current=pos == current))
    stamp = hashlib.sha256(json.dumps([base, current, locked, queue["items"], ids,
                                      [row["auto"] for row in rows]]).encode()).hexdigest()
    return dict(rows=rows, total=queue["items"], start=base, revision=stamp), ids


class Queue:
    def __init__(self, home):
        self.home = home
        cfg = home.settings["music_queue"]
        self.target = cfg["entity"]
        host = ipaddress.IPv4Address(cfg["host"])
        if not host.is_private or host.is_link_local or host.is_multicast:
            raise ValueError()
        self.url = f"http://{host}:{int(cfg.get('port',8095))}/api"
        private = json.loads((Path(os.environ["CREDENTIALS_DIRECTORY"]) / "queue").read_bytes())
        self.gid = private["group"]
        self.headers = {"Authorization": "Bearer " + private["token"]}

    async def call(self, command, **args):
        # Never send the HA credential to the music service or follow redirects.
        if destination(self.home)[0] != self.target:
            raise web.HTTPForbidden()
        if command not in ("player_queues/get", "player_queues/items", "player_queues/move_item"):
            raise ValueError()
        data = dict(message_id="wall", command=command, args=dict(args, queue_id=self.gid))
        async with aiohttp.ClientSession(headers=self.headers, trust_env=False) as client:
            async with client.post(self.url, json=data, timeout=8, allow_redirects=False) as r:
                r.raise_for_status()
                if r.status == 204:
                    return None
                raw = await read_bytes(r, 5000000)
                return json.loads(raw) if raw else None

    async def page(self, requested):
        q = await self.call("player_queues/get")
        if q["queue_id"] != self.gid or not q.get("available"):
            raise web.HTTPConflict()
        current, _ = limits(q)
        start = max(0, current) if requested == -1 else requested
        items = await self.call("player_queues/items", offset=start, limit=24)
        # Some integrations return zero for every item index. Use the requested offset.
        if any(x["queue_id"] != self.gid for x in items):
            raise web.HTTPConflict()
        if len(items) != min(24, max(0, q["items"]-start)):
            raise web.HTTPConflict()
        if current >= 0 and start <= current < start+len(items):
            if (q.get("current_item") or {}).get("queue_item_id") != items[current-start]["queue_item_id"]:
                raise web.HTTPConflict()
        return projection(q, items, start)


def routes_for_jukebox(routes, home, check, body, throttle):
    moving = asyncio.Lock()
    queue = Queue(home) if home.settings.get("music_queue") else None

    @routes.get("/v1/music/art")
    async def art(r):
        session = check(r)
        throttle(r, "art", 24)
        player = destination(home)[0]
        async with home.client.get(home.root+"/api/media_player_proxy/"+player,
                                   timeout=8, allow_redirects=False) as resp:
            if resp.status != 200 or resp.content_type not in ("image/jpeg", "image/png", "image/webp"):
                raise web.HTTPNotFound()
            data = await read_bytes(resp, 3000000)
            if check(r) is not session:
                raise web.HTTPConflict()
            return web.Response(body=data, content_type=resp.content_type)

    @routes.post("/v1/music/queue")
    async def page(r):
        s = check(r)
        throttle(r, "queue", 36)
        data = await body(r)
        if not queue:
            raise web.HTTPNotFound()
        if set(data) != {"start"} or type(data["start"]) is not int or not -1 <= data["start"] <= 100000:
            raise web.HTTPBadRequest()
        result, _ = await queue.page(data["start"])
        if check(r) is not s:
            raise web.HTTPConflict()
        s["order"] = (result["revision"], result["start"], time.monotonic()+45)
        return web.json_response(result)

    @routes.post("/v1/music/move")
    async def move(r):
        s = check(r)
        throttle(r, "move", 15)
        data = await body(r)
        if set(data) != {"revision", "from", "to"} or any(type(data[k]) is not int for k in ("from","to")):
            raise web.HTTPBadRequest()
        if not queue or moving.locked() or s.get("music_sending"):
            raise web.HTTPConflict()
        async with moving:
            interrupt = s.get("interrupt")
            rev, start, expiry = s.pop("order", (None, 0, 0))
            if not rev or data["revision"] != rev or time.monotonic() >= expiry:
                raise web.HTTPConflict()
            current, ids = await queue.page(start)
            src, dst = data["from"]-start, data["to"]-start
            if (current["revision"] != rev or src == dst or not 0 <= min(src,dst) <= max(src,dst) < len(ids)
                or not all(x["movable"] for x in current["rows"][min(src,dst):max(src,dst)+1])
                or interrupt != s.get("interrupt") or time.monotonic() >= expiry or check(r) is not s or s.get("music_sending")):
                raise web.HTTPConflict()
            if not notice_time(home.settings["timezone"]):
                raise web.HTTPForbidden()
            key = ids.pop(src)
            ids.insert(dst, key)
            s["music_sending"] = True
            try:
                await queue.call("player_queues/move_item", queue_item_id=key, pos_shift=dst-src)
                _, after = await queue.page(start)
                if check(r) is not s or after != ids:
                    raise web.HTTPConflict()
                return web.json_response({"moved": True})
            finally:
                s.pop("music_sending", None)
