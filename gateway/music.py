"""Search and explicit one-tap queue choices for an authorized wall player."""

import asyncio
import re
import secrets
import time

import aiohttp
from aiohttp import web

from projection import notice_time

TTL = 120
KINDS = ("track", "playlist")
OPERATIONS = {"now": "play", "queue": "add"}
MEDIA = re.compile(
    r"(library|spotify(?:--[A-Za-z0-9_-]+)?)://(track|playlist)/[A-Za-z0-9_-]{1,96}"
)


def request_terms(query, kind):
    if kind not in KINDS or not isinstance(query, str) or not 1 <= len(query) <= 160:
        raise web.HTTPBadRequest()
    text = " ".join(query.split()).strip(" .?!")
    if not text.isprintable() or any(s in text for s in ("://", "@", "\\")):
        raise web.HTTPBadRequest()
    # Dictation is just a search. No word in this string can cause playback.
    text = re.sub(r"^(?:(?:can|could) you )?(?:please )?(?:play|find|search for) ", "", text, flags=re.I)
    text = re.sub(r" (?:on (?:the )?(?:kitchen speakers|stereo group)|please)$", "", text, flags=re.I)
    if re.match(r"^(?:(?:the|my|a) )?playlist ", text, re.I):
        kind = "playlist"
        text = re.sub(r"^(?:(?:the|my|a) )?playlist ", "", text, flags=re.I)
    elif text.lower().endswith(" playlist"):
        kind = "playlist"
        text = re.sub(r"^(?:my|the) ", "", text[:-9], flags=re.I)
    elif re.match(r"^(?:the )?(?:song|track) ", text, re.I):
        kind = "track"
        text = re.sub(r"^(?:the )?(?:song|track) ", "", text, flags=re.I)
    artist = None
    if kind == "track":
        parts = re.split(r" by ", text, flags=re.I)
        if len(parts) > 1:
            text, artist = " by ".join(parts[:-1]), parts[-1].strip()
    text = text.strip(' "“”')
    if not text or text.lower() in ("play", "playlist", "song", "track"):
        raise web.HTTPBadRequest()
    return kind, text, artist


def label(value):
    if not isinstance(value, str) or "://" in value or "@" in value:
        return ""
    return " ".join(value.split())[:110]


def matches(items, kind, name):
    result = []
    seen = set()
    for item in items[:20]:
        if not isinstance(item, dict) or item.get("media_type") != kind:
            continue
        uri = item.get("uri")
        parsed = MEDIA.fullmatch(uri) if isinstance(uri, str) else None
        title = label(item.get("name"))
        if not parsed or parsed[2] != kind or not title or uri in seen:
            continue
        seen.add(uri)
        artists = item.get("artists") or []
        artist = ", ".join(
            label(a.get("name")) for a in artists[:3] if isinstance(a, dict)
        ) if isinstance(artists, list) else ""
        version = label(item.get("version"))
        source = "Library" if parsed[1] == "library" else "Spotify"
        detail = " · ".join(x for x in (artist, version, source) if x)
        order = (title.casefold() != name.casefold(), source != "Library")
        result.append((order, uri, {"title": title, "detail": detail[:170]}))
    return sorted(result, key=lambda r: r[0])[:6]


def destination(home):
    key = home.cfg.get("stereo_player")
    meta = home.devices.get(key, {})
    entry = meta.get("music_entry")
    if (not meta.get("stereo") or meta.get("platform") != "music_assistant"
            or meta.get("kind") != "media_player" or not entry):
        raise web.HTTPForbidden()
    state = home.states.get(key, {}).get("state")
    if state in (None, "unavailable", "unknown"):
        raise web.HTTPServiceUnavailable()
    return key, entry


async def search(home, entry, kind, name, artist):
    params = dict(config_entry_id=entry, media_type=[kind], name=name,
                  limit=12, library_only=False)
    if artist:
        params["artist"] = artist
    url = home.root + "/api/services/music_assistant/search?return_response"
    async with home.client.post(url, json=params, timeout=18, allow_redirects=False) as response:
        if response.status != 200:
            raise web.HTTPBadGateway()
        items = (await response.json())["service_response"][kind + "s"]
        if not isinstance(items, list):
            raise web.HTTPBadGateway()
        return matches(items, kind, name)


def routes_for_music(routes, home, check, body, throttle):
    @routes.post("/v1/music/search")
    async def find(r):
        session = check(r)
        throttle(r, "music_search", 18)
        data = await body(r)
        if set(data) != {"query", "kind"}:
            raise web.HTTPBadRequest()
        kind, name, artist = request_terms(data["query"], data["kind"])
        target = destination(home)
        if session.get("music_sending"):
            raise web.HTTPConflict()
        session.pop("music_choices", None)
        current = session["music_search"] = object()
        if check(r) is not session:
            raise web.HTTPForbidden()
        results = await search(home, target[1], kind, name, artist)
        # The word “by” can be part of a complete song title.
        if not results and artist and check(r) is session and session.get("music_search") is current:
            results = await search(home, target[1], kind, name + " by " + artist, None)
        if (check(r) is not session or session.get("music_search") is not current
                or destination(home) != target):
            raise web.HTTPConflict()
        options, rows = {}, []
        for _, uri, fields in results:
            ref = secrets.token_urlsafe(16)
            options[ref] = uri
            rows.append(dict(fields, choice=ref))
        session["music_choices"] = (time.monotonic() + TTL, target, kind, options)
        return web.json_response(dict(
            kind=kind, results=rows, seconds=TTL,
            quiet=not notice_time(home.settings["timezone"])
        ))

    @routes.post("/v1/music/select")
    async def select(r):
        session = check(r)
        throttle(r, "music_select", 12)
        data = await body(r)
        if (set(data) != {"choice", "action"} or not isinstance(data["choice"], str)
                or not isinstance(data["action"], str) or data["action"] not in OPERATIONS):
            raise web.HTTPBadRequest()
        if check(r) is not session or session.get("music_sending"):
            raise web.HTTPConflict()
        deadline, target, kind, options = session.get("music_choices", (0, None, None, {}))
        if time.monotonic() >= deadline or target != destination(home):
            raise web.HTTPConflict()
        if not notice_time(home.settings["timezone"]):
            return web.json_response({"status": "quiet"})
        # Claim the opaque choice before the first network await. Never replay
        # a request, even if HA received it but we lost its response.
        uri = options.pop(data["choice"], None)
        if not uri:
            raise web.HTTPConflict()
        session["music_sending"] = True
        try:
            payload = dict(entity_id=target[0], media_type=kind, media_id=uri,
                           enqueue=OPERATIONS[data["action"]])
            async with home.client.post(
                home.root + "/api/services/music_assistant/play_media",
                json=payload, timeout=24, allow_redirects=False
            ) as response:
                status = "accepted" if response.status == 200 else "uncertain"
        except (aiohttp.ClientError, asyncio.TimeoutError):
            status = "uncertain"
        finally:
            session.pop("music_sending", None)
        if check(r) is not session:
            raise web.HTTPForbidden()
        return web.json_response({"status": status})
