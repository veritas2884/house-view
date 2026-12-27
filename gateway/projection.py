"""A fresh, role-specific view. Raw HA attributes and identifiers stay on the gateway."""

import datetime as dt
import json
import math
import re
import time
from zoneinfo import ZoneInfo

from pairing import ROLES
from sky import tracks, mesh


def num(value, lo=-200, hi=300):
    try:
        n = float(value)
        if not isinstance(value, bool) and math.isfinite(n) and lo <= n <= hi:
            return n
    except (ValueError, TypeError, OverflowError):
        pass
    return None


def text(n, unit=""):
    return "—" if n is None else f"{n:g}{unit}"


def fresh(stamp, window=360):
    return type(stamp) in (int, float) and -10 <= time.time() - stamp < window


def valid(v):
    return isinstance(v, dict) and v.get("state") not in (
        None,
        "unknown",
        "unavailable",
        "",
    )


def timestamp(state):
    try:
        return dt.datetime.fromisoformat(
            (state.get("last_reported") or state.get("last_updated") or "").replace(
                "Z", "+00:00"
            )
        ).timestamp()
    except (ValueError, TypeError, AttributeError):
        return 0


def notice_time(tz, at=None):
    local = dt.datetime.fromtimestamp(time.time() if at is None else at, ZoneInfo(tz))
    return (
        (525 if local.weekday() >= 5 else 420) <= local.hour * 60 + local.minute < 1230
    )


def project(c, states, role, unit="°F"):
    grants = ROLES[role]

    def state(k):
        v = states.get(c.get(k))
        return v if valid(v) else {}

    def val(k):
        return state(k).get("state")

    def attrs(k):
        return state(k).get("attributes") or {}

    def pct(k):
        return (
            num(val(k), 0, 100) if attrs(k).get("unit_of_measurement") == "%" else None
        )

    weather = state("weather")
    good = fresh(timestamp(weather), 7200)
    temp = num(attrs("weather").get("temperature")) if good else None
    condition = (
        (val("weather") or "").replace("-", " ").capitalize()
        if good
        else "Weather unavailable"
    )
    result = dict(
        title="House View" if not grants else c.get("title", "House View"),
        temperature=text(temp, attrs("weather").get("temperature_unit", unit)),
        condition=condition,
        tiles=[],
        insights=[],
        actions=[],
        floors=[],
        art=False,
        details={},
        alerts=[],
        updated=int(time.time()),
    )
    if not grants:
        return result
    result["art"] = bool(c.get("photo"))
    result["day"] = states.get("sun.sun", {}).get("state") == "above_horizon"
    result["snow"] = val("weather") in ("snowy", "snowy-rainy")
    result["particles"] = []
    if (
        good
        and result["art"]
        and (
            result["snow"] or val("weather") in ("rainy", "pouring", "lightning-rainy")
        )
    ):
        a = attrs("weather")
        k = {"km/h": 1, "mph": 1.609344, "m/s": 3.6, "kn": 1.852, "ft/s": 1.09728}.get(
            a.get("wind_speed_unit"), 0
        )
        bearing = num(a.get("wind_bearing"), 0, 360)
        speed = (
            k * (num(a.get("wind_speed"), 0, 500) or 0) if bearing is not None else 0
        )
        result["particles"] = tracks(
            mesh(c.get("surfaces", [])),
            result["snow"],
            val("weather") == "pouring",
            (bearing or 0) - c.get("facing", 180),
            speed,
        )
    ranks = []

    def add(k, label, value, note, details):
        result["tiles"].append(dict(id=k, label=label, value=value, detail=note))
        result["actions"].append(k)
        result["details"][k] = details

    def flag(priority, label, code=None):
        ranks.append((priority, label))
        if code:
            result["alerts"].append(code)

    for k in ("first", "second"):
        if k not in grants or not c.get(k):
            continue
        a = attrs(k)
        label = c.get(k + "_label") or ("First zone" if k == "first" else "Second zone")
        current = num(a.get("current_temperature"))
        h = pct(k + "_humidity")
        target, lo, hi = [
            num(a.get(name))
            for name in ("temperature", "target_temp_low", "target_temp_high")
        ]
        goal = (
            text(target, unit)
            if lo is None or hi is None
            else text(lo) + "–" + text(hi, unit)
        )
        activity = a.get("hvac_action") or (
            (val(k) + " mode") if val(k) else "unavailable"
        )
        details = [
            "Room · " + text(current, unit),
            "Target · " + goal,
            "Humidity · " + text(h, "%"),
            activity.capitalize(),
        ]
        add(
            k,
            label,
            text(current, unit),
            "Target " + goal + " · " + text(h, "% RH"),
            details,
        )
        if h is not None and (h >= 60 or h <= 30):
            flag(1, label + " · " + text(h, "% humidity"))
        if (
            current is not None
            and target is not None
            and val(k) != "off"
            and abs(current - target) >= (3 if unit == "°F" else 1.5)
        ):
            flag(
                1,
                label
                + " · "
                + text(round(abs(current - target), 1), "°")
                + (" above target" if current > target else " below target"),
            )
    if "vehicle" in grants and c.get("vehicle"):
        battery, limit = pct("vehicle"), pct("charge_limit")
        cable = {"on": "Connected", "off": "Disconnected"}.get(val("cable"), "Unknown")
        power = num(val("charge_power"), 0, 1000000)
        suffix = attrs("charge_power").get("unit_of_measurement")
        charge = (val("charging") or "unknown").replace("_", " ").capitalize()
        if not fresh(timestamp(state("charging")), 7200):
            charge = "Last report · " + charge
        details = [
            "Battery · " + text(battery, "%"),
            "Limit · " + text(limit, "%"),
            "Cable · " + cable,
            "Power · " + (text(power, " " + suffix) if suffix in ("kW", "W") else "—"),
            charge,
        ]
        add(
            "vehicle",
            c.get("vehicle_label", "Vehicle"),
            text(battery, "%"),
            charge,
            details,
        )
        if charge == "No power":
            flag(3, "Charger reported no power", "charger")
        elif (
            charge == "Stopped"
            and cable == "Connected"
            and None not in [battery, limit]
            and battery < limit
        ):
            flag(1, "Charging paused below the limit")
    if "system" in grants:
        motion = []
        for item in c.get("motion", []):
            sensor = states.get(item["entity"], {})
            status = {"on": "Motion", "off": "Clear"}.get(
                sensor.get("state"), "Unavailable"
            )
            motion.append((item["label"], status))
        result["motion"] = motion
    if "system" in grants and c.get("health"):
        try:
            raw = json.loads(val("health") or "{}")
        except (ValueError, TypeError):
            raw = {}
        online = (
            isinstance(raw, dict)
            and raw.get("v") == 1
            and raw.get("online") is True
            and fresh(raw.get("at"))
            and fresh(raw.get("sample"))
        )
        lines = []
        if online:

            def field(v, s):
                return text(num(raw.get(v), 0, 100), s)

            lines = [
                "CPU · " + field("processor", "%"),
                "Memory · " + field("memory", "%"),
                "Space available · " + field("free_pct", "%"),
                "Plex · "
                + ("Responding" if raw.get("plex") is True else "Check unavailable"),
            ]
            for key in ["critical", "full"]:
                ago = num(raw.get(key + "_time"), 1, time.time() + 5)
                success = raw.get(key + "_ok")
                elapsed = round((time.time() - ago) / 3600) if ago else None
                status = (
                    "Succeeded"
                    if success is True
                    else "Failed"
                    if success is False
                    else "Unknown"
                )
                lines.append(
                    key.title()
                    + " backup · "
                    + status
                    + " · "
                    + text(elapsed, " h ago")
                )
                if success is False:
                    flag(3, key.title() + " backup reported an error", "backup_" + key)
            lines.append(
                "Sample · "
                + dt.datetime.fromtimestamp(raw["sample"])
                .astimezone()
                .strftime("%H:%M %Z")
            )
        else:
            lines = [
                "No recent server reading. Check the collector and local health job."
            ]
            flag(2, "Server readings unavailable")
        add(
            "system",
            c.get("server_label", "Server"),
            "Online" if online else "Unknown",
            lines[0] if online else "Check health sync",
            lines,
        )
        # Only the visual system panel combines host and outdoor readings.
        result["serverSummary"] = ". ".join(lines)
        for label, status in motion:
            lines.append(label + " · " + status)
        if c.get("future_host"):
            lines.append(c["future_host"] + " · Awaiting installation")
    if "floors" in grants and c.get("floors"):
        result["actions"].append("floors")
        result["floors"] = [f["label"] for f in c["floors"]]
        result["pins"] = [
            dict(
                zone=f.get("zone", ""),
                x=f.get("cutaway", {}).get("x", 50),
                y=f.get("cutaway", {}).get("y", 50),
            )
            for f in c["floors"]
        ]
    if "ask" in grants and c.get("assistant"):
        result["actions"].append("ask")
    if "controls" in grants and c.get("controls"):
        result["actions"].append("controls")
    result["insights"] = [label for _, label in sorted(ranks, key=lambda v: -v[0])[:3]]
    return result


def local_answer(snapshot, question):
    q = " ".join(question.lower().replace("’", "").replace("'", "").split())
    if re.search(
        r"\b(change|start|stop|turn|set|lock|unlock|open|close|raise|lower)\b", q
    ):
        return "Open the device controls to review a change. I cannot apply commands by voice."
    if re.search(
        r"\b(?:occupied|occupancy|motion|movement|(?:anyone|anybody|somebody|someone|"
        r"whos|who is) (?:is )?(?:still )?(?:at (?:the )?(?:house|home)|"
        r"home(?! assistant)|in(?:side)?\b|outside))\b",
        q,
    ):
        motion = snapshot.get("motion", [])
        active = [label for label, status in motion if status == "Motion"]
        count = sum(status != "Unavailable" for _, status in motion)
        if active:
            report = "Motion detected at " + ", ".join(active) + ". "
        elif count:
            report = "No motion reported by available outdoor sensors. "
        else:
            report = "No outdoor motion readings are available. "
        if 0 < count < len(motion):
            report += "Some sensors are unavailable. "
        return report + "I cannot confirm whether anyone is inside."
    if re.search(
        r"\b(highlights|summary|briefing|house status|what needs attention)\b", q
    ):
        return ". ".join(snapshot["insights"]) or "No highlights from current readings."
    if re.search(r"\b(weather|outside)\b", q):
        return snapshot["condition"] + ", " + snapshot["temperature"]
    keys = []
    if re.search(r"\b(car|tesla|vehicle|battery|charging|plugged|cable)\b", q):
        keys = ["vehicle"]
    if re.search(r"\b(server|plex|backup|backups|memory|cpu|storage)\b", q):
        return snapshot.get("serverSummary") or "Server readings are unavailable."
    if re.search(r"\b(temperature|humid|humidity|thermostat|heating|cooling)\b", q):
        keys = (
            ["second"]
            if "upstairs" in q or "bedroom" in q
            else ["first"]
            if "downstairs" in q or "hall" in q
            else ["first", "second"]
        )
    if not keys:
        return None
    lines = [
        t["label"] + ". " + ". ".join(snapshot["details"][t["id"]])
        for t in snapshot["tiles"]
        if t["id"] in keys
    ]
    return ". ".join(lines) or "That reading is unavailable."
