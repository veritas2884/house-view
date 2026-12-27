"""Private wall model and bounded visual signals. Never emit tracker attributes."""
import asyncio
import gzip
import zlib
import json
import os
import time
from pathlib import Path

from aiohttp import web

from cameras import epoch
from devices import read
from projection import num, timestamp


def geometry():
    root = os.environ.get("CREDENTIALS_DIRECTORY")
    if not root:
        raise web.HTTPNotFound()
    try:
        with gzip.open(Path(root) / "model.gz", "rb") as stream:
            data = stream.read(500001)
        if len(data) > 500000:
            raise ValueError()
        obj = json.loads(data)
        if set(obj) != {"levels", "vehicle", "anchors", "bearing"} or len(obj["levels"]) != 3:
            raise ValueError()
        return obj
    except (OSError, ValueError, TypeError, EOFError, zlib.error):
        raise web.HTTPNotFound()


async def readings(home):
    # Subscription snapshots can lag unchanged reports. Read only while viewing.
    keys = [home.cfg.get("departure", {}).get("car_home"), home.cfg.get("first"), home.cfg.get("second")]
    keys = [key for key in keys if key and key.startswith(("device_tracker.", "climate."))]
    reports = await asyncio.gather(*(read(home, key) for key in keys), return_exceptions=True)
    rows = {k:v for k,v in zip(keys,reports) if isinstance(v,dict)}
    data = signals(home, {}, rows)
    return {"heat": data["heat"], "car": data["car"]}


def signals(home, cameras, reports=None):
    reports = home.states if reports is None else reports
    now = time.time()
    def recent(entry, seconds):
        return 0 <= now - timestamp(entry) < seconds

    light = home.states.get("sun.sun", {})
    attrs = light.get("attributes", {})
    result = {"activity": [], "car": "unknown", "heat": {}}
    if recent(light, 1800) and light.get("state") in ("above_horizon", "below_horizon"):
        result.update(azimuth=num(attrs.get("azimuth"),0,360), elevation=num(attrs.get("elevation"),-90,90))
    key = home.cfg.get("departure", {}).get("car_home")
    tracker = reports.get(key, {})
    if key and key.startswith("device_tracker.") and recent(tracker, 1800):
        result["car"] = {"home":"home", "not_home":"away"}.get(tracker.get("state"),"unknown")
    for name in ("first","second"):
        row = reports.get(home.cfg.get(name), {})
        if recent(row, 3600) and row.get("state") not in ("unknown","unavailable",None):
            a = row.get("attributes", {})
            current = num(a.get("current_temperature"))
            target = num(a.get("temperature"))
            if None not in (current, target):
                delta = (current - target) / (4 if home.unit == "°F" else 2)
                result["heat"][name] = max(-1,min(1,delta))
    for slot, config in cameras.items():
        for source in config.get("sensors", []):
            row = home.states.get(source["key"], {})
            state = row.get("state")
            if ((state=="on" and recent(row,90)) or
                    (source["key"].startswith("event.") and 0 <= now-epoch(state) < 90)):
                result["activity"].append(slot)
                break
    return result
