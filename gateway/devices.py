"""Typed, review-before-apply controls for explicitly designated displays only."""

import asyncio
import re
import secrets
import time
from decimal import Decimal

from aiohttp import web
from projection import num, text

# No services, entity identifiers, templates or URLs are accepted from a screen.
DOMAINS = {
    "light",
    "switch",
    "lock",
    "cover",
    "climate",
    "number",
    "select",
    "button",
    "vacuum",
    "media_player",
    "remote",
    "fan",
    "camera",
}
BUTTONS = {
    "tesla_fleet": {
        "flash_lights",
        "honk",
        "wake",
        "boombox",
        "homelink",
        "enable_keyless_driving",
    },
    "ecovacs": {"station_action_empty_dustbin"},
    "music_assistant": {"favorite_now_playing"},
}
SAFE_CONFIG = {
    ("music_assistant", "queue_crossfade"),
    ("music_assistant", "queue_autoplay"),
    ("ecovacs", "auto_empty"),
    ("litterrobot", "panel_lockout"),
    ("wiim", "audio_output"),
}


def inventory(card, entities, devices, areas, services):
    rooms = {a["area_id"]: a["name"] for a in areas}
    hardware = {d["id"]: d for d in devices if not d.get("disabled_by")}
    reg = {e["entity_id"]: e for e in entities}
    groups = {
        reg[card[k]]["device_id"]: k
        for k in ("first", "second", "vehicle")
        if card.get(k) in reg and reg[card[k]].get("device_id")
    }
    result = {}
    for key, e in reg.items():
        domain = key.split(".")[0]
        if (
            domain not in DOMAINS
            or e.get("disabled_by")
            or not re.fullmatch(r"[a-z_]+\.[a-z0-9_]+", key)
        ):
            continue
        platform = e.get("platform")
        tag = e.get("translation_key")
        if (
            e.get("entity_category")
            and (platform, tag) not in SAFE_CONFIG
            and not (domain == "light" and platform == "esphome")
        ):
            continue
        if domain == "button" and tag not in BUTTONS.get(platform, set()):
            continue
        if domain == "remote" and platform != "apple_tv":
            continue
        if platform in {
            "template",
            "command_line",
            "shell_command",
            "rest",
            "wake_on_lan",
        }:
            continue
        owner = hardware.get(e.get("device_id"))
        if not owner:
            continue
        group = groups.get(owner["id"], "")
        name = card.get(group + "_label") if key == card.get(group) else None
        result[key] = dict(
            group=group,
            primary=key == card.get(group),
            kind=domain,
            tag=tag,
            name=name or e.get("name") or e.get("original_name") or "",
            area=rooms.get(e.get("area_id") or owner.get("area_id"), ""),
            platform=platform,
            music_entry=e.get("config_entry_id") if key == card.get("stereo_player") else None,
            departure=(domain == "lock" and platform == "matter" and group != "vehicle"
                       and key == card.get("departure", {}).get("door")
                       and owner["id"] == card.get("departure", {}).get("device")),
            stereo=(
                domain == "media_player"
                and platform == "music_assistant"
                and key == card.get("stereo_player")
            ),
            services=set(services.get(domain, {})),
        )
    return result


async def discover(sock, card):
    results = []
    for idx, cmd in enumerate(
        (
            "config/entity_registry/list",
            "config/device_registry/list",
            "config/area_registry/list",
            "get_services",
        ),
        1,
    ):
        await sock.send_json(dict(id=idx, type=cmd))
        reply = await sock.receive_json(timeout=10)
        if reply.get("id") != idx or not reply.get("success"):
            return {}
        results.append(reply["result"])
    return inventory(card, *results)


def describe(meta, record, ident, unit):
    a = record.get("attributes", {})
    state = str(record.get("state", "unavailable"))
    kind = meta["kind"]
    available = state != "unavailable" and (state != "unknown" or kind == "button")
    features = int(a.get("supported_features") or 0)
    name = (
        (
            meta["name"]
            if kind == "climate" and meta["group"] in ("first", "second")
            else a.get("friendly_name")
        )
        or meta["name"]
        or kind.replace("_", " ").title()
    )
    shown = state.replace("_", " ").capitalize()
    if kind == "button":
        shown = "Ready" if available else "Unavailable"
    elif kind == "climate" and available:
        shown += " · " + text(num(a.get("current_temperature")), unit)
    elif kind == "number" and available:
        shown += " " + (a.get("unit_of_measurement") or "")
    row = dict(
        id=ident,
        name=name[:110],
        kind=kind,
        group=meta["group"],
        area=meta["area"][:80],
        online=available,
        state=shown[:96],
        actions=[],
    )
    commands = {}

    def add(
        service, label, field="", options=None, value="", limits=None, constant=None
    ):
        if not available or service not in meta["services"]:
            return
        code = str(len(commands))
        action = dict(
            id=code,
            label=label,
            value=str(value) if value is not None else "",
            options=[],
        )
        if options is not None:
            action["options"] = [
                v for v in options if isinstance(v, str) and 0 < len(v) <= 120
            ][:100]
            if not action["options"]:
                return
        if limits is not None:
            lo, hi, step = limits
            if None in limits or lo >= hi or step <= 0:
                return
            action.update(min=lo, max=hi, step=step)
        commands[code] = (service, field, constant or {})
        row["actions"].append(action)

    def choices(service, label, key, values):
        add(service, label, key, a.get(values) or [], a.get(key, state))

    if kind in {"switch", "light", "remote", "fan"}:
        add("turn_on", "Turn on")
        add("turn_off", "Turn off")
        if kind == "light" and "brightness" in a:
            add(
                "turn_on",
                "Brightness %",
                "brightness_pct",
                value=round((a.get("brightness") or 0) / 2.55),
                limits=(1, 100, 1),
            )
        if kind == "fan" and features & 1:
            add(
                "set_percentage",
                "Speed %",
                "percentage",
                value=a.get("percentage"),
                limits=(0, 100, 1),
            )
        if kind == "remote":
            add(
                "send_command",
                "Apple TV",
                "command",
                [
                    "up",
                    "down",
                    "left",
                    "right",
                    "select",
                    "menu",
                    "home",
                    "play_pause",
                    "skip_forward",
                    "skip_backward",
                ],
            )
    elif kind == "button":
        add("press", meta["tag"].replace("_", " ").capitalize())
    elif kind == "lock":
        add("lock", "Lock")
        # A charge cable latch may only support release.
        if meta["tag"] == "charge_state_charge_port_latch":
            row["actions"].clear()
            commands.clear()
        add("unlock", "Unlock")
        if features & 1:
            add("open", "Unlatch")
    elif kind == "camera":
        if features & 1:
            add("turn_on", "Turn on")
            add("turn_off", "Turn off")
    elif kind == "cover":
        for bit, command, title in (
            (1, "open_cover", "Open"),
            (2, "close_cover", "Close"),
            (8, "stop_cover", "Stop"),
        ):
            if features & bit:
                add(command, title)
        if features & 4:
            add(
                "set_cover_position",
                "Position %",
                "position",
                value=a.get("current_position"),
                limits=(0, 100, 1),
            )
    elif kind == "number":
        limits = (
            num(a.get("min"), -1e6, 1e6),
            num(a.get("max"), -1e6, 1e6),
            num(a.get("step", 1), 0, 1e6),
        )
        add(
            "set_value",
            ("Set " + (a.get("unit_of_measurement") or "")).strip(),
            "value",
            value=state,
            limits=limits,
        )
    elif kind == "select":
        choices("select_option", "Select", "option", "options")
    elif kind == "climate":
        choices("set_hvac_mode", "Mode", "hvac_mode", "hvac_modes")
        lo, hi = num(a.get("min_temp")), num(a.get("max_temp"))
        step = num(a.get("target_temp_step")) or (
            0.5 if unit == "°C" or meta["platform"] == "tesla_fleet" else 1
        )
        if state == "heat_cool" and features & 2:
            low, high = num(a.get("target_temp_low")), num(a.get("target_temp_high"))
            if low is not None and high is not None:
                add(
                    "set_temperature",
                    "Heat to " + unit,
                    "target_temp_low",
                    value=low,
                    limits=(lo, hi, step),
                    constant={"target_temp_high": high},
                )
                add(
                    "set_temperature",
                    "Cool to " + unit,
                    "target_temp_high",
                    value=high,
                    limits=(lo, hi, step),
                    constant={"target_temp_low": low},
                )
        elif features & 1 and state != "off":
            add(
                "set_temperature",
                "Set temperature " + unit,
                "temperature",
                value=a.get("temperature"),
                limits=(lo, hi, step),
            )
        for bit, field, label in (
            (4, "humidity", "Humidity %"),
            (8, "fan_mode", "Fan"),
            (16, "preset_mode", "Preset"),
            (32, "swing_mode", "Swing"),
            (512, "swing_horizontal_mode", "Horizontal swing"),
        ):
            if not features & bit:
                continue
            if field == "humidity":
                add(
                    "set_humidity",
                    label,
                    field,
                    value=a.get(field),
                    limits=(
                        num(a.get("min_humidity", 30)),
                        num(a.get("max_humidity", 99)),
                        1,
                    ),
                )
            else:
                choices("set_" + field, label, field, field + "s")
        if features & 256:
            add("turn_on", "Turn on")
        if features & 128:
            add("turn_off", "Turn off")
    elif kind == "vacuum":
        for bit, cmd, label in (
            (8192, "start", "Start"),
            (4, "pause", "Pause"),
            (8, "stop", "Stop"),
            (16, "return_to_base", "Return to dock"),
            (512, "locate", "Locate"),
            (1024, "clean_spot", "Spot clean"),
        ):
            if features & bit:
                add(cmd, label)
        if features & 32:
            choices("set_fan_speed", "Speed", "fan_speed", "fan_speed_list")
    elif kind == "media_player":
        for bit, cmd, label in (
            (16384, "media_play", "Play"),
            (1, "media_pause", "Pause"),
            (4096, "media_stop", "Stop"),
            (16, "media_previous_track", "Previous"),
            (32, "media_next_track", "Next"),
            (1024, "volume_down", "Quieter"),
            (1024, "volume_up", "Louder"),
            (128, "turn_on", "Power on"),
            (256, "turn_off", "Power off"),
        ):
            if features & bit:
                add(cmd, label)
        if features & 8:
            add("volume_mute", "Mute", constant={"is_volume_muted": True})
            add("volume_mute", "Unmute", constant={"is_volume_muted": False})
        if features & 4:
            add(
                "volume_set",
                "Volume %",
                "volume_level",
                value=round(100 * (num(a.get("volume_level")) or 0)),
                limits=(0, 100, 1),
            )
        if features & 2048:
            choices("select_source", "Source", "source", "source_list")
        if features & 65536:
            choices("select_sound_mode", "Sound", "sound_mode", "sound_mode_list")
        if features & 262144:
            add(
                "repeat_set", "Repeat", "repeat", ["off", "all", "one"], a.get("repeat")
            )
        if features & 32768:
            add("shuffle_set", "Shuffle on", constant={"shuffle": True})
            add("shuffle_set", "Shuffle off", constant={"shuffle": False})
    # Shortcuts are hints for existing actions only. Never infer a lid from
    # display names, entity suffixes, or position in the device list.
    if meta["group"] in ("first", "second") and meta.get("primary") and kind == "climate":
        row["slot"] = "zone"
    elif meta["group"] == "vehicle" and meta["platform"] == "tesla_fleet":
        slot = {
            ("cover", "vehicle_state_ft"): "frunk",
            ("cover", "vehicle_state_rt"): "trunk",
            ("climate", "driver_temp"): "cabin",
        }.get((kind, meta.get("tag")))
        if slot:
            row["slot"] = slot
    if kind == "media_player" and meta.get("stereo") and meta["platform"] == "music_assistant":
        row["slot"] = "stereo"
    if "slot" in row:
        # A changed mode, state or action invalidates the existing review via
        # the exact row comparison in prepare(). Keep special presets manual.
        slot = row["slot"]
        for action in row["actions"]:
            service, field, _ = commands[action["id"]]
            quick = None
            if slot == "zone" and service == "set_temperature" and state in (
                "heat", "cool", "heat_cool", "auto"
            ):
                quick = {
                    "temperature": "target",
                    "target_temp_low": "heat",
                    "target_temp_high": "cool",
                }.get(field)
            elif slot == "stereo":
                quick = {
                    "media_play": "play", "media_pause": "pause",
                    "media_previous_track": "previous", "media_next_track": "next",
                    "volume_set": "volume", "repeat_set": "repeat",
                }.get(service)
                if service == "volume_mute":
                    quick = "mute" if commands[action["id"]][2]["is_volume_muted"] else "unmute"
                if service == "shuffle_set":
                    quick = "shuffle" if commands[action["id"]][2]["shuffle"] else "ordered"
            elif slot in ("frunk", "trunk"):
                if state == "closed" and service == "open_cover":
                    quick = "open"
                elif slot == "trunk" and state == "open" and service == "close_cover":
                    quick = "close"
            elif slot == "cabin" and a.get("preset_mode") == "off":
                if state == "off" and service == "turn_on":
                    quick = "on"
                elif state == "heat_cool" and service == "turn_off":
                    quick = "off"
            if quick:
                action["quick"] = quick
    return row, commands


def prepare(meta, record, old, action, value, unit):
    row, commands = describe(meta, record, old["id"], unit)
    if row != old or action not in commands:
        raise web.HTTPConflict()
    service, field, data = commands[action]
    choice = next(a for a in row["actions"] if a["id"] == action)
    if "min" in choice:
        if not re.fullmatch(r"-?[0-9]{1,7}(?:\.[0-9]{1,6})?", value):
            raise web.HTTPBadRequest()
        n = Decimal(value)
        minimum, maximum, step = (
            Decimal(str(choice[k])) for k in ("min", "max", "step")
        )
        if not minimum <= n <= maximum or (n - minimum) % step:
            raise web.HTTPBadRequest()
        data[field] = float(n / 100 if field == "volume_level" else n)
        if (
            "target_temp_low" in data
            and data["target_temp_low"] >= data["target_temp_high"]
        ):
            raise web.HTTPBadRequest()
    elif choice["options"]:
        if value not in choice["options"]:
            raise web.HTTPBadRequest()
        data[field] = value
    elif value:
        raise web.HTTPBadRequest()
    message = " · ".join(
        s for s in (row["area"], row["name"], choice["label"], value) if s
    )
    return service, data, message


async def read(home, key):
    async with home.client.get(
        home.root + "/api/states/" + key, timeout=6, allow_redirects=False
    ) as r:
        if r.status != 200:
            raise web.HTTPConflict()
        record = await r.json()
        if record.get("entity_id") != key:
            raise web.HTTPConflict()
        return record


def routes_for_controls(routes, home, check, body, throttle, active):
    @routes.get("/v1/devices")
    async def devices(r):
        s = check(r)
        throttle(r, "devices", 50)
        listing = {}
        for key, meta in home.devices.items():
            if key not in home.states:
                continue
            ident = secrets.token_urlsafe(9)
            row, _ = describe(meta, home.states[key], ident, home.unit)
            listing[ident] = (key, row)
        s["listing"] = (listing, time.monotonic() + 180)
        rows = sorted(
            (v[1] for v in listing.values()),
            key=lambda row: (not row["online"], row["area"], row["name"]),
        )
        return web.json_response({"devices": rows})

    @routes.post("/v1/review")
    async def review(r):
        s = check(r)
        throttle(r, "review", 30)
        req = await body(r)
        if set(req) != {"id", "action", "value"} or not all(
            isinstance(x, str) for x in req.values()
        ):
            raise web.HTTPBadRequest()
        listing, until = s.get("listing", ({}, 0))
        if req["id"] not in listing or time.monotonic() > until:
            raise web.HTTPConflict()
        key, old = listing[req["id"]]
        state = await read(home, key)
        _, _, message = prepare(
            home.devices[key], state, old, req["action"], req["value"], home.unit
        )
        active(r, s)
        ticket = secrets.token_urlsafe(18)
        s["review"] = (
            ticket,
            time.monotonic() + 30,
            key,
            old,
            req["action"],
            req["value"],
            state.get("last_updated"),
        )
        return web.json_response({"review": ticket, "summary": message})

    @routes.post("/v1/confirm")
    async def confirm(r):
        s = check(r)
        throttle(r, "confirm", 15)
        req = await body(r)
        active(r, s)
        pending = s.get("review")
        if not pending or req != {"review": pending[0]}:
            raise web.HTTPConflict()
        _, until, key, old, action, value, stamp = s.pop("review")
        if time.monotonic() >= until:
            raise web.HTTPConflict()
        state = await read(home, key)
        meta = home.devices[key]
        service, data, _ = prepare(meta, state, old, action, value, home.unit)
        if time.monotonic() >= until or state.get("last_updated") != stamp:
            raise web.HTTPConflict()
        active(r, s)
        # Never resend on timeout. Only server-constructed service paths and data.
        path = home.root + "/api/services/" + meta["kind"] + "/" + service
        async with home.client.post(
            path, json={"entity_id": key, **data}, timeout=12, allow_redirects=False
        ) as response:
            if response.status != 200:
                raise web.HTTPForbidden()
        await asyncio.sleep(0.6)
        fresh = await read(home, key)
        active(r, s)
        observed = describe(meta, fresh, old["id"], home.unit)[0]
        changed = fresh.get("last_updated") != stamp
        return web.json_response(
            dict(
                message="Request accepted. "
                + ("New report · " if changed else "Waiting for a new report · ")
                + observed["state"]
            )
        )
