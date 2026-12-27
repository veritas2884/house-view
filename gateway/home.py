"""Home Assistant connection for the filtered display and server-defined actions."""

import asyncio
import os
import re
import time
from pathlib import Path

import aiohttp
from devices import discover
from cameras import configured, Watch
from answers import wall_answer
from public_info import public_answer, public_intent
from pairing import BASE
from projection import local_answer, project, valid


class Home:
    def __init__(self, settings):
        self.settings = settings
        self.root = settings["home"].rstrip("/")
        self.cfg = settings["card"]
        self.client = None
        self.states = {}
        self.unit = "°F"
        self.ready = False
        self.subscribers = set()
        self.files = {}
        self.devices = {}
        self.version = 0
        self.epoch = 0
        self.stage = "start"
        self.last_bell = 0
        self.bell_watch = None

    def mark(self, stage):
        self.stage = stage
        if self.settings.get("diagnostics") is True:
            try:
                (BASE / "state.txt").write_text(
                    stage + " " + str(int(time.time())) + "\n"
                )
            except OSError:
                pass

    def changed(self):
        self.version += 1
        for event in self.subscribers:
            event.set()

    def model(self, role):
        if not self.ready:
            raise ConnectionError()
        model = project(self.cfg, self.states, role, self.unit)
        if "controls" in model["actions"] and self.settings.get("dashboard"):
            model["controlURL"] = self.root + self.settings["dashboard"]
        model["canReceive"] = (
            role == "household" and self.settings.get("incoming") is True
        )
        return model

    async def connect(self):
        while True:
            try:
                await self.listen()
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                self.mark(self.stage + "-" + type(exc).__name__)
            finally:
                self.epoch += 1
                self.ready = False
                self.states.clear()
                self.files.clear()
                self.devices.clear()
                self.changed()
            await asyncio.sleep(8)

    async def matches_door(self, key):
        # Check the physical device binding again before a departure command.
        async with self.client.ws_connect(self.root + "/api/websocket", max_msg_size=8_000_000) as sock:
            if (await sock.receive_json(timeout=2))["type"] != "auth_required":
                return False
            await sock.send_json({"type": "auth", "access_token": self.client.headers["Authorization"][7:]})
            if (await sock.receive_json(timeout=2))["type"] != "auth_ok":
                return False
            current = (await discover(sock, self.cfg)).get(key, {})
            return current.get("departure") and "lock" in current["services"]

    async def listen(self):
        self.mark("credential")
        if hasattr(self, "local_credential"):
            key = self.local_credential
        elif "CREDENTIALS_DIRECTORY" in os.environ:
            key = (Path(os.environ["CREDENTIALS_DIRECTORY"]) / "ha").read_text().strip()
        else:
            file = Path(__file__).resolve().parent / "house.token"
            if file.stat().st_mode & 0o077:
                raise ValueError()
            key = file.read_text().strip()
        c = self.cfg
        wanted = {
            c.get(k)
            for k in (
                "weather",
                "first",
                "second",
                "first_humidity",
                "second_humidity",
                "vehicle",
                "cable",
                "charge_power",
                "charge_limit",
                "charging",
                "health",
            )
        }
        wanted.update(item["entity"] for item in c.get("motion", []))
        wanted.add(c.get("departure", {}).get("car_home"))
        wanted.discard(None)
        if c.get("assistant"):
            wanted.add(c["assistant"]["agent"])
        wanted.add("sun.sun")
        for camera in configured(self.settings).values():
            wanted.update(s["key"] for s in camera["sensors"])
        async with aiohttp.ClientSession(
            headers={"Authorization": "Bearer " + key},
            trust_env=False,
            timeout=aiohttp.ClientTimeout(total=40),
        ) as http:
            self.client = http
            self.mark("configuration")
            async with http.get(self.root + "/api/config", allow_redirects=False) as r:
                r.raise_for_status()
                self.unit = (await r.json())["unit_system"]["temperature"]
            self.mark("subscription")
            async with http.ws_connect(
                self.root + "/api/websocket", heartbeat=25, max_msg_size=8_000_000
            ) as sock:
                if (await sock.receive_json(timeout=8))["type"] != "auth_required":
                    raise ConnectionError()
                await sock.send_json({"type": "auth", "access_token": key})
                if (await sock.receive_json(timeout=8))["type"] != "auth_ok":
                    raise ConnectionError()
                if any(
                    v.get("controls") is True
                    for v in self.settings.get("native_clients", {}).values()
                ):
                    self.devices = await discover(sock, c)
                    wanted.update(self.devices)
                await sock.send_json(
                    {
                        "id": 10,
                        "type": "subscribe_entities",
                        "entity_ids": sorted(wanted),
                    }
                )
                compact = {}
                while True:
                    msg = await sock.receive_json(timeout=None if self.ready else 10)
                    if msg.get("type") == "result" and not msg.get("success"):
                        raise ConnectionError()
                    if msg.get("type") != "event":
                        continue
                    data = msg["event"]
                    for entity in data.get("r", []):
                        compact.pop(entity, None)
                    for entity, value in data.get("a", {}).items():
                        if entity in wanted:
                            compact[entity] = value
                    for entity, delta in data.get("c", {}).items():
                        if entity not in compact:
                            continue
                        obj = compact[entity]
                        for k, v in delta.get("+", {}).items():
                            if k == "a":
                                obj.setdefault("a", {}).update(v)
                            else:
                                obj[k] = v
                        for k, v in delta.get("-", {}).items():
                            if k == "a":
                                for attr in v:
                                    obj.get("a", {}).pop(attr, None)
                            else:
                                obj.pop(k, None)
                    self.ingest(compact)
                    if not self.ready:
                        self.mark("connected")
                    self.ready = True
                    self.changed()

    def ingest(self, compact):
        import datetime as dt

        states = {}
        for entity, obj in compact.items():
            t = obj.get("lu") or obj.get("lc")
            iso = (
                dt.datetime.fromtimestamp(t, dt.timezone.utc).isoformat()
                if isinstance(t, (float, int))
                else ""
            )
            states[entity] = {
                "state": obj.get("s"),
                "attributes": obj.get("a", {}),
                "last_updated": iso,
            }
        self.states = states
        if self.bell_watch is None or not self.ready:
            # Seed on each reconnect. Never replay restored events.
            door = configured(self.settings).get("door", {})
            self.bell_watch = Watch({"door": {"sensors": [
                s for s in door.get("sensors", []) if s["kind"] == "doorbell"
            ]}})
            self.last_bell = 0
        now = time.time()
        if self.bell_watch.update(states, now):
            self.last_bell = int(now * 1000)

    async def picture(self, slot):
        c = self.cfg
        if slot == "exterior":
            file = (
                c.get("day_photo")
                if self.states.get("sun.sun", {}).get("state") == "above_horizon"
                else None
            )
            file = file or c.get("photo")
        elif slot == "vehicle":
            file = c.get("vehicle_photo")
        elif re.fullmatch(r"floor[0-5]", slot):
            item = c["floors"][int(slot[-1])]
            file = item.get("cutaway", {}).get("photo") or item.get("photo")
        else:
            raise ValueError()
        if not re.fullmatch(
            r"[A-Za-z0-9_-]{1,80}\.(?:png|jpe?g|webp)", file or "", re.I
        ):
            raise ValueError()
        if file in self.files and time.time() - self.files[file][0] < 600:
            return self.files[file][1:]
        async with self.client.get(
            self.root + "/media/local/" + file, allow_redirects=False
        ) as r:
            if r.status != 200 or r.content_type not in [
                "image/png",
                "image/jpeg",
                "image/webp",
            ]:
                raise ValueError()
            body = bytearray()
            async for block in r.content.iter_chunked(32768):
                body.extend(block)
                if len(body) > 12582912:
                    raise ValueError()
            self.files[file] = (time.time(), bytes(body), r.content_type)
            return self.files[file][1:]

    async def ask(self, text, session):
        if session.get("world") is True and session.get("wall") is True:
            # Replace owner-configured names before routing. A named device never goes to search.
            local_name = False
            for key, noun in (("server_label", "server"), ("vehicle_label", "vehicle"),
                              ("first_label", "thermostat"), ("second_label", "upstairs thermostat"),
                              ("title", "home")):
                label = self.cfg.get(key)
                if isinstance(label, str) and len(label.strip()) >= 3:
                    pattern = r"\b" + re.escape(label.strip()) + r"\b"
                    text, found = re.subn(pattern, noun, text, flags=re.I)
                    local_name = local_name or bool(found)
            panel = await wall_answer(self, session, text)
            if panel:
                session.pop("public_context", None)
                return panel
            intent = None if local_name else public_intent(text, session.get("public_context"))
            if intent:
                return await public_answer(self.settings, intent, session)
            session.pop("public_context", None)
        answer = local_answer(self.model("household"), text)
        if answer:
            return {"answer": answer, "local": True}
        if session.get("world"):
            return {"answer":"I kept that local. Ask about the house or try a public question without personal details.", "local":True}
        if self.settings.get("agent_enabled") is not True:
            return {
                "answer": "I can check weather, thermostats, the car and server here. For other questions use the signed-in dashboard.",
                "local": True,
            }
        current = session.get("generation")
        agent = self.cfg["assistant"]["agent"]
        state = self.states.get(agent)
        if (
            not valid(state)
            or state["attributes"].get("supported_features") != 0
            or agent == "conversation.home_assistant"
        ):
            raise ValueError()
        payload = {"text": text, "agent_id": agent}
        if session.get("thread"):
            payload["conversation_id"] = session["thread"]
        async with self.client.post(
            self.root + "/api/conversation/process", json=payload, allow_redirects=False
        ) as r:
            if r.status != 200:
                raise ValueError()
            result = await r.json()
        if result["response"]["response_type"] == "error":
            raise ValueError()
        if current == session.get("generation"):
            session["thread"] = result.get("conversation_id")
        return {
            "answer": result["response"]["speech"]["plain"]["speech"][:2500],
            "local": False,
        }

    async def pipeline(self, sock):
        if (await sock.receive_json(timeout=8))["type"] != "auth_required":
            raise ConnectionError()
        await sock.send_json(
            {"type": "auth", "access_token": self.client.headers["Authorization"][7:]}
        )
        if (await sock.receive_json(timeout=8))["type"] != "auth_ok":
            raise ConnectionError()
        await sock.send_json({"id": 1, "type": "assist_pipeline/pipeline/list"})
        msg = await sock.receive_json(timeout=8)
        cfg = self.cfg["assistant"]
        for p in msg["result"]["pipelines"]:
            if (
                p["id"] == cfg["pipeline"]
                and p["conversation_engine"] == cfg["agent"]
                and p["stt_engine"] == cfg["stt"]
                and p["tts_engine"] == cfg["tts"]
            ):
                return p["id"]
        raise ValueError()

    async def speech(self, stage, data):
        async with self.client.ws_connect(
            self.root + "/api/websocket", heartbeat=20
        ) as sock:
            pipeline = await self.pipeline(sock)
            await sock.send_json(
                dict(
                    id=2,
                    type="assist_pipeline/run",
                    pipeline=pipeline,
                    start_stage=stage,
                    end_stage=stage,
                    input={"sample_rate": 16000} if stage == "stt" else {"text": data},
                )
            )
            while True:
                msg = await sock.receive_json(timeout=25)
                if msg.get("success") is False:
                    raise ValueError()
                if msg.get("type") != "event":
                    continue
                event = msg["event"]
                if event["type"] in ("error", "run-end"):
                    raise ValueError()
                if event["type"] == "run-start" and stage == "stt":
                    tag = bytes([event["data"]["runner_data"]["stt_binary_handler_id"]])
                    for pos in range(0, len(data), 3200):
                        await sock.send_bytes(tag + data[pos : pos + 3200])
                    await sock.send_bytes(tag)
                if event["type"] == stage + "-end":
                    result = event["data"][stage + "_output"]
                    break
        if stage == "stt":
            words = result["text"].strip()
            if not words or len(words) > 800:
                raise ValueError()
            return words
        path = result["url"]
        if not re.fullmatch(r"/api/tts_proxy/[a-zA-Z0-9_-]+\.[a-zA-Z0-9]+", path):
            raise ValueError()
        async with self.client.get(self.root + path, allow_redirects=False) as r:
            if r.status != 200 or not r.content_type.startswith("audio/"):
                raise ValueError()
            audio = bytearray()
            async for block in r.content.iter_chunked(32768):
                audio.extend(block)
                if len(audio) > 8_000_000:
                    raise ValueError()
            return bytes(audio), r.content_type
