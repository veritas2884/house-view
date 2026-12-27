"""Paired wall only. Schedule, drafts and rooms stay on the client."""
import asyncio
import secrets
import time

from aiohttp import web

from answers import forecast
from devices import read
from projection import timestamp, num


def age(record):
    stamp = timestamp(record)
    delta = time.time() - stamp
    return int(delta) if stamp > 0 and delta >= 0 else -1


def door_report(record):
    seconds = age(record)
    state = record.get("state")
    if state not in ("locked", "unlocked", "locking", "unlocking", "jammed"):
        state = "unknown"
    return dict(state=state, seconds=seconds,
                fresh=0 <= seconds < 300 and state != "unknown")


async def departure(home):
    key = home.cfg.get("departure", {}).get("door")
    meta = home.devices.get(key, {})
    if not (home.ready and meta.get("departure") and "lock" in meta.get("services", ())):
        return door_report({}), None
    record = await read(home, key)
    info = door_report(record)
    stamp = record.get("last_updated")
    if not (info["fresh"] and info["state"] == "unlocked" and stamp):
        return info, None
    return info, (key, stamp)


async def outlook(home):
    result = {}
    async def value(field):
        key = home.cfg.get(field)
        if key:
            row = await read(home, key)
            if 0 <= age(row) < 1800:
                return row.get("state"), age(row)
        return None, -1

    days, battery, charging = await asyncio.gather(
        forecast(home, "daily"), value("vehicle"), value("charging"), return_exceptions=True)
    if isinstance(days, list):
        result["days"] = days
    battery, seconds = battery if isinstance(battery, tuple) else (None, -1)
    charging, _ = charging if isinstance(charging, tuple) else (None, -1)
    if isinstance(battery, str) and num(battery, 0, 100) is not None:
        result.update(battery=battery, seconds=seconds)
    if isinstance(charging, str) and charging not in ("unknown", "unavailable"):
        result["charging"] = charging.replace("_", " ").capitalize()[:40]
    return result


def eligible(pending, current, session):
    _, issued, identity, interrupt = pending
    return (1 <= time.monotonic() - issued < 10 and current is not None
            and identity == current and session.get("interrupt") == interrupt)


def routes_for_family(routes, home, check, body, throttle):
    gate = asyncio.Lock()

    @routes.get("/v1/family/{section:forecast|departure}")
    async def inspect(r):
        session = check(r)
        throttle(r, "family", 20)
        data = (await outlook(home) if r.match_info["section"] == "forecast"
                else (await departure(home))[0])
        if check(r) is not session:
            raise web.HTTPForbidden()
        return web.json_response(data)

    @routes.post("/v1/family/prepare")
    async def prepare(r):
        session = check(r)
        throttle(r, "prepare_door", 10)
        interrupt = session.get("interrupt")
        session.pop("door", None)
        if await body(r) != {} or gate.locked():
            raise web.HTTPConflict()
        _, current = await departure(home)
        if (not current or check(r) is not session or session.get("interrupt") != interrupt
                or gate.locked()):
            raise web.HTTPConflict()
        ticket = secrets.token_urlsafe(24)
        session["door"] = ticket, time.monotonic(), current, interrupt
        return web.json_response(dict(ticket=ticket))

    @routes.post("/v1/family/lock")
    async def lock(r):
        session = check(r)
        throttle(r, "lock_door", 4)
        data = await body(r)
        pending = session.pop("door", None)
        if not pending or data != {"ticket": pending[0]} or gate.locked():
            raise web.HTTPConflict()
        async with gate:
            key, stamp = pending[2]
            if not eligible(pending, pending[2], session) or not await home.matches_door(key):
                raise web.HTTPConflict()
            _, current = await departure(home)
            if check(r) is not session or not eligible(pending, current, session):
                raise web.HTTPConflict()
            async with home.client.post(home.root + "/api/services/lock/lock",
                    json={"entity_id": key}, timeout=10, allow_redirects=False) as response:
                if response.status != 200:
                    raise web.HTTPConflict()
            for _ in range(10):
                await asyncio.sleep(1)
                record = await read(home, key)
                if check(r) is not session:
                    raise web.HTTPForbidden()
                report = door_report(record)
                if (report["fresh"] and report["state"] == "locked"
                        and record.get("last_updated") and record["last_updated"] != stamp):
                    return web.json_response(dict(verified=True))
            return web.json_response(dict(verified=False))
