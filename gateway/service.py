"""Authenticated local-only household display gateway."""

import asyncio
import ipaddress
import json
import os
import re
import ssl
import time

from aiohttp import WSMsgType, web
from devices import routes_for_controls, describe
from pairing import BASE, ROLES, Access, certificate, digest
from projection import notice_time, timestamp, valid
from server_board import Board, routes_for_board
from sky import mesh, tracks

from home import Home
from music import routes_for_music
from jukebox import routes_for_jukebox
from family import routes_for_family
from scene import geometry, readings, signals
from cameras import configured, routes_for_cameras, Watch, LABELS


def vehicle_power(home, now):
    result = {}
    stamps = {}
    for key in ("cable", "charging"):
        entry = home.states.get(home.cfg.get(key), {})
        age = now - timestamp(entry)
        if not valid(entry) or not -10 <= age < 7200:
            continue
        value = str(entry["state"]).lower().replace("_", " ")
        stamps[key] = age
        if key == "cable" and value in ("on", "off"):
            result["cable"] = value == "on"
        if key == "charging" and value in ("charging", "stopped", "complete", "disconnected", "no power", "starting"):
            result["status"] = value
    # After plug/unplug the two signals can disagree. Retire the older report.
    if "cable" in result and "status" in result:
        if result["cable"] == (result["status"] == "disconnected"):
            if stamps["charging"] == stamps["cable"]:
                return {}
            if stamps["charging"] > stamps["cable"]:
                del result["status"]
            else:
                del result["cable"]
    # A binary switch can be unchanged overnight. Only corroborate it with
    # a current charge-controller report consistent with that switch.
    cable = home.states.get(home.cfg.get("cable"), {})
    if ("cable" not in result and result.get("status") in ("stopped", "complete", "no power", "starting")
            and cable.get("state") == "on" and 0 < timestamp(cable) <= now):
        result["cable"] = True
    return result


def app_for(home, access, settings):
    cameras = configured(settings)
    sessions = {}
    recent = {}

    @web.middleware
    async def guard(request, handler):
        try:
            if (
                request.headers.get("Origin")
                or request.headers.get("Forwarded")
                or request.headers.get("X-Forwarded-For")
            ):
                raise web.HTTPForbidden()
            if request.path != "/v1/live":
                out = await handler(request)
                out.headers.update(
                    {"Cache-Control": "no-store", "X-Content-Type-Options": "nosniff"}
                )
                return out
            return await handler(request)
        except web.HTTPException:
            raise
        except (ConnectionError, TimeoutError):
            raise web.HTTPServiceUnavailable()
        except Exception:
            raise web.HTTPBadRequest()

    app = web.Application(middlewares=[guard], client_max_size=800001)
    routes = web.RouteTableDef()

    def policy(r, row):
        saved = settings.get("native_clients", {}).get(row["id"], {})
        if row["role"] == "household" and r.remote and saved.get("address") == r.remote:
            return saved
        return {}

    def auth(r, unlocked=False):
        token = r.headers.get("Authorization", "")
        if not re.fullmatch(r"Bearer [A-Za-z0-9_-]{48}", token):
            raise web.HTTPUnauthorized()
        token = token[7:]
        row = access.lookup(token)
        if not row:
            raise web.HTTPUnauthorized()
        key = digest(token)
        s = sessions.get(key)
        if s and s["address"] != r.remote:
            raise web.HTTPForbidden()
        if s and (
            time.monotonic() >= s["until"]
            or not home.ready
            or s["epoch"] != home.epoch
            or s["pin_version"] != row["salt"]
        ):
            sessions.pop(key, None)
            s = None
        if unlocked and not s:
            raise web.HTTPForbidden()
        return token, row["role"], s

    def active(r, s):
        if auth(r, True)[2] is not s:
            raise web.HTTPForbidden()

    def current_turn(r, s, generation):
        active(r, s)
        if generation != s["generation"]:
            raise web.HTTPConflict()

    def advance(s):
        # A failed turn must never leave the preceding answer available to speak.
        s["generation"] += 1
        s.pop("last", None)
        return s["generation"]

    async def body(r):
        if r.content_type != "application/json":
            raise web.HTTPBadRequest()
        if len(await r.read()) > 8192:
            raise web.HTTPBadRequest()
        data = await r.json()
        if not isinstance(data, dict):
            raise web.HTTPBadRequest()
        return data

    def throttle(r, kind, limit):
        now = time.monotonic()
        for peer in list(recent):
            if not recent[peer] or recent[peer][-1] < now - 60:
                recent.pop(peer, None)
        k = (r.remote, kind)
        window = recent[k] = [t for t in recent.get(k, []) if t > now - 60]
        if len(window) >= limit:
            raise web.HTTPTooManyRequests()
        window.append(now)

    def controls(r):
        token, _, s = auth(r, True)
        if (
            policy(r, access.lookup(token)).get("controls") is not True
            or home.cfg.get("controls") is not True
        ):
            raise web.HTTPForbidden()
        return s

    routes_for_controls(routes, home, controls, body, throttle, active)

    def family_session(r):
        s = controls(r)
        token, role, _ = auth(r, True)
        if (role != "household" or not s["wall"] or not s["controls"]
                or policy(r, access.lookup(token)).get("wall") is not True):
            raise web.HTTPForbidden()
        return s

    routes_for_family(routes, home, family_session, body, throttle)

    def require_model(r):
        s = family_session(r)
        token, _, _ = auth(r, True)
        if not s.get("model") or policy(r, access.lookup(token)).get("model") is not True:
            raise web.HTTPForbidden()
        return s

    def require_board(r):
        s = require_model(r)
        token, _, _ = auth(r, True)
        if (not s.get("board") or policy(r, access.lookup(token)).get("server_board") is not True
                or not home.cfg.get("health")):
            raise web.HTTPForbidden()
        return s

    board = Board(BASE / "board.sock")
    if any(p.get("server_board") is True for p in settings.get("native_clients", {}).values()):
        app.cleanup_ctx.append(board.lifetime)
    routes_for_board(routes, board, require_board, throttle)

    @routes.get("/v1/family/model")
    async def model(r):
        require_model(r)
        throttle(r, "geometry", 12)
        return web.json_response(geometry())

    @routes.get("/v1/family/readings")
    async def model_readings(r):
        s = require_model(r)
        throttle(r, "scene_data", 16)
        data = await readings(home)
        if require_model(r) is not s:
            raise web.HTTPForbidden()
        return web.json_response(data)

    def music_session(r):
        s = controls(r)
        token, role, _ = auth(r, True)
        allowed = policy(r, access.lookup(token))
        if (role != "household" or not s["wall"] or not s["controls"]
                or not s["music_requests"] or allowed.get("wall") is not True
                or allowed.get("music_requests") is not True):
            raise web.HTTPForbidden()
        return s

    routes_for_music(routes, home, music_session, body, throttle)

    routes_for_jukebox(routes, home, music_session, body, throttle)

    def camera_session(r):
        token,role,s=auth(r,True)
        if role!="household" or not s["wall"] or not s["cameras"] or policy(r,access.lookup(token)).get("cameras") is not True:
            raise web.HTTPForbidden()
        return s

    routes_for_cameras(routes,home,cameras,camera_session,active,throttle)

    def display_model(role, s):
        result = home.model(role)
        result["wall"] = s["wall"]
        result["world"] = s.get("world",False)
        if s.get("cameras"):
            result["cameras"] = [{"slot":k,"label":LABELS[k]} for k in LABELS if k in cameras]
        if s["controls"]:
            result.pop("controlURL", None)
            result["actions"].append("devices")
            if s["wall"]:
                if s.get("model"):
                    result["scene"] = signals(home, cameras if s.get("cameras") else {})
                dials = {}
                for group in ("first", "second"):
                    key = home.cfg.get(group)
                    meta = home.devices.get(key)
                    if not meta or key not in home.states:
                        continue
                    row, _ = describe(meta, home.states[key], "", home.unit)
                    for action in row["actions"]:
                        if action.get("quick") == "target" and action["value"]:
                            dials[group] = {k: action[k] for k in ("value", "min", "max", "step")}
                result["dials"] = dials
                # Only elapsed time for already projected tiles. Never send sensor keys.
                ages = {}
                now = time.time()
                for tile in result["tiles"]:
                    group = tile["id"]
                    if group not in ("first","second","vehicle"):
                        continue
                    entry = home.states.get(home.cfg.get(group), {})
                    stamp = timestamp(entry)
                    ages[group] = int(now-stamp) if valid(entry) and 0 < stamp <= now else -1
                result["reportAges"] = ages
                if "vehicle" in result["actions"]:
                    result["vehiclePower"] = vehicle_power(home, now)
                if s.get("board") and s.get("model") and "system" in result["actions"]:
                    result["serverBoard"] = True
                player = home.cfg.get("stereo_player")
                if home.devices.get(player, {}).get("stereo"):
                    current = home.states.get(player, {})
                    a = current.get("attributes", {})
                    # Only the pinned Music Assistant group. No URLs, account IDs or queue IDs.
                    def short(field):
                        value = a.get(field)
                        return value[:120] if isinstance(value, str) and "://" not in value else ""
                    result["music"] = {
                        "queue": bool(settings.get("music_queue")) and s["music_requests"],
                        "requests": s["music_requests"] and bool(home.devices[player].get("music_entry")),
                        "name": short("friendly_name") or "Stereo group",
                        "title": short("media_title"),
                        "artist": short("media_artist"),
                        "album": short("media_album_name"),
                        "state": current.get("state", "unavailable"),
                        "muted": a.get("is_volume_muted"),
                        "shuffle": a.get("shuffle"),
                        "repeat": short("repeat"),
                        "volume": a.get("volume_level"),
                    }
        return result

    @routes.get("/v1/preview/{effect:rain|snow}")
    async def preview(r):
        _, role, _ = auth(r, True)
        if "exterior" not in ROLES[role]:
            raise web.HTTPForbidden()
        throttle(r, "preview", 24)
        snow = r.match_info["effect"] == "snow"
        paths = tracks(mesh(home.cfg.get("surfaces", [])), snow, True, 65, 19)
        return web.json_response(dict(particles=paths, snow=snow))

    @routes.get("/v1/bell")
    async def recent_bell(r):
        # A paired auto-unlock wall may request a transient ring signal while
        # the media session is closed. No video, names, history or unlock.
        token, role, _ = auth(r)
        allowed = policy(r, access.lookup(token))
        if (role != "household" or allowed.get("wall") is not True
                or allowed.get("cameras") is not True or "door" not in cameras):
            raise web.HTTPForbidden()
        throttle(r, "bell", 38)
        if not home.ready:
            raise web.HTTPServiceUnavailable()
        age = time.time() * 1000 - home.last_bell
        if 0 <= age < 12000:
            return web.json_response({"at": home.last_bell, "age": int(age)})
        return web.json_response({"at": 0})

    @routes.post("/v1/pair")
    async def pair(r):
        throttle(r, "pair", 12)
        data = await body(r)
        code = data.get("code", "")
        if not re.fullmatch(r"[A-Za-z0-9_-]{32}", code):
            raise web.HTTPBadRequest()
        token = access.redeem(code)
        if not token:
            raise web.HTTPForbidden()
        return web.json_response({"token": token})

    @routes.post("/v1/unlock")
    async def unlock(r):
        token, role, _ = auth(r)
        throttle(r, "unlock", 12)
        data = await body(r)
        auth(r)
        if not home.ready:
            raise web.HTTPServiceUnavailable()
        pin = data.get("pin", "")
        row = access.lookup(token)
        if row is None:
            raise web.HTTPForbidden()
        allowed = policy(r, row)
        wall = allowed.get("wall") is True
        auto = wall and set(data) == {"wall"} and data["wall"] is True
        if not auto and (
            not isinstance(pin, str)
            or not re.fullmatch("[0-9]{6,12}", pin)
            or not access.unlock(token, pin)
        ):
            raise web.HTTPForbidden()
        # A concurrent owner reset must not authenticate the new session.
        current = access.lookup(token)
        if not current or current["salt"] != row["salt"]:
            raise web.HTTPForbidden()
        sessions[digest(token)] = {
            "pin_version": row["salt"],
            "address": r.remote,
            "wall": wall,
            "model": wall and role=="household" and allowed.get("model") is True,
            "board": wall and role=="household" and allowed.get("server_board") is True,
            "world": wall and allowed.get("world") is True,
            "music_requests": wall and allowed.get("music_requests") is True,
            "cameras": wall and role=="household" and allowed.get("cameras") is True,
            "controls": allowed.get("controls") is True
            and home.cfg.get("controls") is True,
            "until": time.monotonic() + 180,
            "notices": set(),
            "generation": 0,
            "epoch": home.epoch,
        }
        return web.json_response(display_model(role, sessions[digest(token)]))

    @routes.post("/v1/lock")
    async def lock(r):
        token, _, _ = auth(r)
        sessions.pop(digest(token), None)
        home.changed()
        return web.json_response({"locked": True})

    @routes.get("/v1/weather")
    async def weather(r):
        token, _, _ = auth(r)
        data = home.model("weather")
        data["wall"] = policy(r, access.lookup(token)).get("wall") is True
        return web.json_response(data)

    @routes.get("/v1/view")
    async def view(r):
        _, role, s = auth(r, True)
        return web.json_response(display_model(role, s))

    @routes.get("/v1/media/{slot}")
    async def media(r):
        _, role, s = auth(r, True)
        slot = r.match_info["slot"]
        if ("floors" if slot.startswith("floor") else slot) not in ROLES[role]:
            raise web.HTTPForbidden()
        data, mime = await home.picture(slot)
        active(r, s)
        return web.Response(body=data, content_type=mime)

    @routes.post("/v1/ask")
    async def ask(r):
        _, role, s = auth(r, True)
        if "ask" not in ROLES[role] or "ask" not in home.model(role)["actions"]:
            raise web.HTTPForbidden()
        generation = s["generation"]
        data = await body(r)
        text = data.get("text", "")
        if not isinstance(text, str) or not (1 <= len(text.strip()) <= 800):
            raise web.HTTPBadRequest()
        throttle(r, "ask", 18)
        if s.get("asking"):
            raise web.HTTPConflict()
        current_turn(r, s, generation)
        generation = advance(s)
        s["asking"] = generation
        try:
            reply = await home.ask(text, s)
            current_turn(r, s, generation)
            s["last"] = reply["answer"]
            return web.json_response(reply)
        finally:
            if s.get("asking") == generation:
                s.pop("asking", None)

    @routes.post("/v1/transcribe")
    async def transcribe(r):
        _, role, s = auth(r, True)
        if "ask" not in ROLES[role] or "ask" not in home.model(role)["actions"]:
            raise web.HTTPForbidden()
        throttle(r, "voice", 12)
        if r.content_type != "application/octet-stream":
            raise web.HTTPBadRequest()
        generation = s["generation"]
        audio = await r.read()
        if not 3200 <= len(audio) <= 800000 or len(audio) % 2:
            raise web.HTTPBadRequest()
        current_turn(r, s, generation)
        if s.get("asking"):
            raise web.HTTPConflict()
        generation = advance(s)
        async with asyncio.timeout(35):
            words = await home.speech("stt", audio)
        current_turn(r, s, generation)
        return web.json_response({"text": words})

    @routes.post("/v1/speak")
    async def speak(r):
        _, role, s = auth(r, True)
        if "ask" not in ROLES[role] or not s.get("last"):
            raise web.HTTPForbidden()
        throttle(r, "speech", 12)
        generation = s["generation"]
        async with asyncio.timeout(35):
            audio, mime = await home.speech("tts", s["last"][:1200])
        current_turn(r, s, generation)
        return web.Response(body=audio, content_type=mime)

    @routes.post("/v1/end")
    async def end(r):
        _, _, s = auth(r, True)
        advance(s)
        s.pop("asking", None)
        s.pop("thread", None)
        s.pop("public_context", None)
        return web.json_response({"ended": True})

    @routes.get("/v1/live")
    async def live(r):
        _, role, s = auth(r, True)
        sock = web.WebSocketResponse(heartbeat=20, max_msg_size=256)
        await sock.prepare(r)
        changed = asyncio.Event()
        home.subscribers.add(changed)

        watch = Watch(cameras) if s.get("cameras") else None
        async def pump():
            try:
                while not sock.closed:
                    changed.clear()
                    active(r, s)
                    snapshot = display_model(role, s)
                    if watch:
                        focus = watch.update(home.states,time.time())
                        if focus:
                            s.pop("order", None)
                            s["interrupt"] = s.get("interrupt",0)+1
                            s.pop("music_search", None)
                            s.pop("music_choices", None)
                            snapshot["cameraFocus"]=focus
                    # Explicit owner opt-in and local quiet hours. No external dispatch.
                    incoming = (
                        role == "household"
                        and settings.get("incoming") is True
                        and notice_time(settings["timezone"])
                        and s.get("opt_in") is True
                    )
                    reasons = set(snapshot.pop("alerts", []))
                    snapshot["incoming"] = (
                        sorted(reasons - s["notices"]) if incoming else []
                    )
                    if incoming:
                        s["notices"] = reasons
                    await sock.send_json(snapshot)
                    try:
                        await asyncio.wait_for(
                            changed.wait(),
                            min(15, max(0.05, s["until"] - time.monotonic())),
                        )
                    except TimeoutError:
                        pass
            except (web.HTTPException, ConnectionError, TimeoutError):
                pass
            finally:
                await sock.close(code=4001)

        job = asyncio.create_task(pump())
        try:
            async for msg in sock:
                if msg.type != WSMsgType.TEXT:
                    break
                active(r, s)
                if msg.data == "activity" or (msg.data == "wall" and s["wall"]):
                    s["until"] = time.monotonic() + 180
                elif msg.data == "allow-local-calls":
                    if settings.get("incoming") is True and role == "household":
                        s["opt_in"] = True
                        changed.set()
                elif msg.data == "mute":
                    s["opt_in"] = False
                else:
                    break
        except (web.HTTPException, ConnectionError):
            pass
        finally:
            home.subscribers.discard(changed)
            job.cancel()
            await asyncio.gather(job, return_exceptions=True)
        return sock

    async def reap():
        while True:
            await asyncio.sleep(10)
            for key, s in list(sessions.items()):
                if (
                    s["until"] <= time.monotonic()
                    or not home.ready
                    or home.epoch != s["epoch"]
                    or not access.db.execute(
                        "SELECT 1 FROM devices WHERE token=?", (key,)
                    ).fetchone()
                ):
                    sessions.pop(key, None)
                    home.changed()

    async def lifetime(_):
        job = asyncio.create_task(reap())
        task = asyncio.create_task(home.connect())
        try:
            yield
        finally:
            task.cancel()
            job.cancel()
            await asyncio.gather(task, job, return_exceptions=True)
            access.db.close()

    app.cleanup_ctx.append(lifetime)
    app.add_routes(routes)
    return app


if __name__ == "__main__":
    os.umask(0o077)
    from pathlib import Path

    settings = json.loads(
        (
            Path(os.environ.get("CREDENTIALS_DIRECTORY", BASE)) / "settings.json"
        ).read_bytes()
    )
    ip = settings["bind"]
    if not ipaddress.ip_address(ip).is_private:
        raise ValueError()
    certificate(BASE, ip)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(BASE / "server.pem", BASE / "server.key")
    web.run_app(
        app_for(Home(settings), Access(BASE / "access.sqlite"), settings),
        host=ip,
        port=settings["port"],
        ssl_context=context,
        access_log=None,
        print=None,
    )
