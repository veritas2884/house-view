"""Only measured data or fixed interaction types may become a wall answer card."""
import datetime as dt
import json
import re
import time
from zoneinfo import ZoneInfo

from cameras import configured, epoch, markers, read_bytes, stamp, LABELS
from projection import local_answer, num, text


async def forecast(home, period):
    key = home.cfg.get("weather")
    if not key:
        return []
    async with home.client.post(home.root+"/api/services/weather/get_forecasts?return_response",
            json=dict(entity_id=key, type=period), timeout=6, allow_redirects=False) as resp:
        rows = json.loads(await read_bytes(resp, 500000))["service_response"][key]["forecast"]
    unit = home.states.get(key, {}).get("attributes", {}).get("temperature_unit",home.unit)
    return [dict(at=epoch(row.get("datetime")), temp=text(num(row.get("temperature")),unit),
                 low=text(num(row.get("templow")),unit),
                 condition=str(row.get("condition") or "").replace("-"," ").capitalize()[:40])
            for row in rows[:28] if epoch(row.get("datetime")) > time.time()-(86400 if period=="daily" else 3600)]


async def history(home, sensors, start):
    ids = ",".join(sensors)
    if not ids:
        return []
    async with home.client.get(home.root+"/api/history/period/"+stamp(start),
            params={"filter_entity_id":ids},timeout=6,allow_redirects=False) as r:
        return json.loads(await read_bytes(r, 7000000))


async def trends(home, server):
    now = int(time.time())
    keys = ("health",) if server else ("first","second")
    sensors = {home.cfg[k]:k for k in keys if home.cfg.get(k)}
    result = {}
    for group in await history(home, sensors, now-6*3600):
        if not group or not (zone := sensors.get(group[0]["entity_id"])):
            continue
        for row in group:
            if row.get("state") in ("unknown","unavailable"):
                continue
            if server:
                try:
                    obj = json.loads(row["state"])
                except (ValueError, TypeError):
                    continue
                if not isinstance(obj,dict) or obj.get("online") is not True:
                    continue
                fields = {"cpu":num(obj.get("processor"),0,100), "memory":num(obj.get("memory"),0,100)}
            else:
                fields = {zone:num(row.get("attributes",{}).get("current_temperature"))}
            slot = max(0, min(35,35-(now-epoch(row.get("last_updated")))//600))
            for k,v in fields.items():
                result.setdefault(k,[None]*36)[slot]=v
    return result


async def wall_answer(home, session, question):
    """Called after local name substitution, before any public search."""
    q = question.casefold().strip(" .?!")
    if re.search(r"\b(notes?|shopping list|remind me|remind everyone|family board)\b", q):
        return dict(local=True, answer="Use the family board for a shared note.",panel={"kind":"notes"})
    if re.search(r"\b(what happened|what did i miss|recordings?|camera events?|camera clips?|caught on|show.*camera|last night.*outside)\b",q):
        if not session.get("cameras"):
            return {"local":True,"answer":"Camera history isn't available here."}
        cameras = configured(home.settings)
        scope = [k for k in cameras if k in q or LABELS[k].casefold() in q]
        cams = {k:cameras[k] for k in (scope or cameras)}
        sensors = [s["key"] for cfg in cams.values() for s in cfg["sensors"]]
        now = int(time.time())
        night = "last night" in q or "overnight" in q
        zone = ZoneInfo(home.settings["timezone"])
        start = dt.datetime.fromtimestamp(now,zone).replace(hour=0,minute=0,second=0,microsecond=0)
        if night and now >= (start+dt.timedelta(hours=18)).timestamp():
            start += dt.timedelta(days=1)
        try:
            groups = await history(home, sensors, now-86400)
            rows = [dict(item, slot=k) for k,c in cams.items() for item in markers(groups,c["sensors"],now)
                    if not night or (start-dt.timedelta(hours=6)).timestamp() <= item["at"] < (start+dt.timedelta(hours=7)).timestamp()]
        except Exception:
            return {"local":True,"answer":"Camera history is unavailable. Try the camera tiles."}
        rows.sort(key=lambda r:-r["at"])
        period="overnight within the last 24 hours" if night else "in the last 24 hours"
        return dict(local=True,answer=f"I found {len(rows)} camera events {period}.",
                    panel=dict(kind="events",events=rows[:12]))
    if session.get("music_requests") and (re.match(r"^(?:please |can you )?play (?!back\b)",q) or
        re.search(r"\b(spotify|music|playlists?|songs?|jukebox|now playing)\b",q)):
        query = re.sub(r"^(?:please |can you )?play +","",q)
        if query == q:
            query = ""
        elif query in ("music","something","a song"):
            query = ""
        elif query in ("something relaxing","relaxing music","something calm"):
            query = "peaceful piano playlist"
        return dict(local=True,answer="Choose a result to play." if query else "Here are your music controls.",
                    panel=dict(kind="music",query=query[:140]))
    if re.search(r"\b(server|plex|backups?|memory|cpu|storage)\b",q):
        kind, noun = "server","server"
    elif re.search(r"\b(upstairs|downstairs|bedroom|thermostats?|humid\w*|heating|cooling|too (cold|hot)|climate)\b",q):
        kind, noun = "climate","temperature"
    elif re.search(r"\b(car|vehicle|tesla|charging|battery|plugged)\b",q):
        kind, noun = "car","car"
    elif re.search(r"\b(forecast|weather|rain|snow|outside temperature)\b",q) and not re.search(r"\b(?:in|for|at) [a-z]{3,}",q):
        kind, noun = "weather","weather"
    else:
        return None
    model = home.model("household")
    panel = dict(kind=kind)
    if kind=="climate":
        panel["zone"]="second" if re.search("upstairs|bedroom",q) else "first" if re.search("downstairs|hall",q) else "both"
    try:
        if kind in ("climate","server"):
            panel["history"]=await trends(home, kind=="server")
        if kind=="weather":
            panel["forecast"]=await forecast(home,"hourly")
    except Exception:
        pass  # Always return the live readings if history is unavailable.
    return dict(local=True, answer=local_answer(model,question+" "+noun) or "Here are the latest readings.",panel=panel)
