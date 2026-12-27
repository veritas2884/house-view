"""Read-only wall cameras. Camera paths and event mappings stay on the gateway."""
import asyncio
import datetime as dt
import re
import time
import json

from aiohttp import web

LABELS = {"driveway": "Driveway", "door": "Front door", "garage": "Garage"}
KINDS = {"vehicle", "doorbell", "motion", "person", "animal", "package"}
DAY = 86400


def configured(settings):
    slots = {}
    for key, cfg in settings.get("wall_cameras", {}).items():
        if key not in LABELS or not re.fullmatch(r"camera\.[a-z0-9_]+",cfg.get("entity","")):
            continue
        if not re.fullmatch(r"[A-Za-z0-9_-]+",cfg.get("entry","")):
            continue
        if not all((s["kind"] in KINDS and re.fullmatch(r"(binary_sensor|event)\.[a-z0-9_]+",s["key"]))
                   or (key=="door" and s["kind"]=="doorbell" and re.fullmatch(r"input_button\.[a-z0-9_]+",s["key"]))
                   for s in cfg["sensors"]):
            continue
        slots[key]=cfg
    return slots


def stamp(second):
    return dt.datetime.fromtimestamp(second, dt.timezone.utc).replace(microsecond=0).isoformat()


def epoch(value):
    try:
        return int(dt.datetime.fromisoformat(value.replace("Z","+00:00")).timestamp())
    except (TypeError, ValueError, AttributeError, OverflowError):
        return 0


class Watch:
    """Baseline each new stream. No replay of existing values or restored sensors."""
    def __init__(self, cameras):
        self.sensors = [(slot, s["key"], s["kind"]) for slot,c in cameras.items()
                        for s in c["sensors"] if s["kind"] in ("vehicle","doorbell")]
        self.prior = {}
        self.button_times = {}
        self.sent = {}
        self.ring = 0

    def update(self, states, now):
        hits = []
        for slot,key,kind in self.sensors:
            entry = states.get(key,{})
            value = entry.get("state")
            prev = self.prior.get(key)
            self.prior[key]=value
            if key.startswith("input_button."):
                # A helper stores its last press, including across restarts.
                started = epoch(value)
                if started <= self.button_times.get(key,0) or started > now+2:
                    continue
                self.button_times[key] = started
            elif key.startswith("event."):
                started = epoch(value)
                if entry.get("attributes",{}).get("event_type") != ("ring" if kind=="doorbell" else "detected"):
                    continue
            elif key.startswith("binary_sensor."):
                if prev!="off" or value!="on":
                    continue
                started=epoch(entry.get("last_updated"))
            else:
                continue
            if prev in (None,"unavailable") or value in (None,"unknown","unavailable") or value==prev:
                continue
            if not -2 <= now-started <= 15 or now-self.sent.get((slot,kind),0) < 12:
                continue
            self.sent[slot,kind]=now
            hits.append((kind=="doorbell",started,slot,kind))
        if not hits:
            return None
        ring,_,slot,kind=max(hits)
        if ring:
            self.ring=now
        elif now-self.ring<30:
            return None
        return {"slot":slot,"kind":kind}


def markers(groups, sensors, now):
    index={s["key"]:s["kind"] for s in sensors}
    found={}
    for group in groups:
        if not group:
            continue
        key=group[0].get("entity_id","")
        if key not in index:
            continue
        for change in group:
            state=change.get("state")
            if key.startswith("binary_sensor.") and state!="on":
                continue
            t=epoch(state if key.startswith(("event.", "input_button.")) else change.get("last_changed"))
            if now-DAY<=t<=now:
                kind=index[key]
                found.setdefault((kind,t//8),dict(at=t,kind=kind))
    ordered = sorted(found.values(),key=lambda x:x["at"])
    if not any(k.startswith("input_button.") for k in index):
        return ordered[-1400:]
    result = []
    last_ring = 0
    for event in ordered:
        if event["kind"] == "doorbell":
            if event["at"] - last_ring < 12:
                continue
            last_ring = event["at"]
        result.append(event)
    return result[-1400:]


async def read_bytes(response, limit):
    if response.status!=200 or (response.content_length or 0)>limit:
        raise web.HTTPBadGateway()
    data=bytearray()
    async for block in response.content.iter_chunked(65536):
        if len(data)+len(block)>limit:
            raise web.HTTPBadGateway()
        data.extend(block)
    return data


async def frames(stream):
    buf=bytearray()
    async for part in stream.iter_chunked(65536):
        buf.extend(part)
        if len(buf)>9_000_000:
            raise ValueError()
        while True:
            start=buf.find(b"\xff\xd8")
            if start<0:
                break
            end=buf.find(b"\xff\xd9",start+2)
            if end<0:
                break
            yield bytes(buf[start:end+2])
            del buf[:end+2]


def routes_for_cameras(routes, home, cameras, check, active, throttle):
    cache={}
    movie_lock=asyncio.Lock()

    @routes.get("/v1/camera/{slot}/{mode}")
    async def camera(r):
        slot,mode=r.match_info["slot"],r.match_info["mode"]
        session=check(r)
        if slot not in cameras or mode not in ("preview","live","events","clip","still"):
            raise web.HTTPNotFound()
        cfg=cameras[slot]
        now=int(time.time())
        key=cfg["entity"]
        throttle(r, "camera_"+mode, {"preview":160,"live":24,"events":45,"clip":30,"still":50}[mode])
        if mode=="events":
            if slot in cache and now-cache[slot][0]<25:
                return web.json_response(cache[slot][1])
            ids=",".join(s["key"] for s in cfg["sensors"])
            if not ids:
                raise web.HTTPNotFound()
            url=home.root+"/api/history/period/"+stamp(now-DAY)
            params={"minimal_response":"1","no_attributes":"1","filter_entity_id":ids}
            async with home.client.get(url,params=params,timeout=14,allow_redirects=False) as resp:
                groups=json.loads(await read_bytes(resp,8_000_000))
            active(r,session)
            result={"now":now,"events":markers(groups,cfg["sensors"],now)}
            cache[slot]=now,result
            return web.json_response(result)
        if mode=="live":
            url=home.root+"/api/camera_proxy_stream/"+key
            async with home.client.get(url,timeout=70,allow_redirects=False) as resp:
                if resp.status!=200 or not resp.content_type.startswith("multipart/"):
                    raise web.HTTPBadGateway()
                out=web.StreamResponse(headers={"Content-Type":"application/octet-stream","Cache-Control":"no-store"})
                active(r,session)
                await out.prepare(r)
                until=time.monotonic()+55
                try:
                    async for jpeg in frames(resp.content):
                        if time.monotonic()>until:
                            break
                        active(r,session)
                        await out.write(len(jpeg).to_bytes(4,"big")+jpeg)
                except (ConnectionError,TimeoutError,web.HTTPException,ValueError):
                    pass
                return out
        if mode=="preview":
            url=home.root+"/api/camera_proxy/"+key+"?width=384&height=216"
        else:
            if not re.fullmatch("[0-9]{10}",r.query.get("at","")):
                raise web.HTTPBadRequest()
            start=int(r.query["at"])
            if not now-DAY<=start<=now-2:
                raise web.HTTPBadRequest()
            prefix=home.root+"/api/unifiprotect/"
            tail=cfg["entry"]+"/"+key+"/"+stamp(start)
            if mode=="clip":
                if movie_lock.locked():
                    raise web.HTTPTooManyRequests()
                url=prefix+"video/"+tail+"/"+stamp(min(start+8,now-1))
                async with movie_lock:
                    async with home.client.get(url,timeout=23,allow_redirects=False) as resp:
                        data=await read_bytes(resp,28_000_000)
                active(r,session)
                if len(data)<4096 or data[4:8]!=b"ftyp":
                    raise web.HTTPNotFound()
                return web.Response(body=data,content_type="video/mp4")
            url=prefix+"snapshot/"+tail
        async with home.client.get(url,timeout=10,allow_redirects=False) as resp:
            data=await read_bytes(resp,9_000_000)
        active(r,session)
        if data[:2]!=b"\xff\xd8":
            raise web.HTTPNotFound()
        return web.Response(body=data,content_type="image/jpeg")
