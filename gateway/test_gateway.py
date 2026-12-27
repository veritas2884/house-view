import asyncio
import datetime as dt
import json
import pathlib
import secrets
import tempfile
import time
import unittest

from aiohttp.test_utils import TestClient, TestServer
from home import Home
from pairing import Access, certificate
from projection import notice_time
from service import app_for


class Fixture(Home):
    async def connect(self):
        self.ready = True
        await asyncio.Event().wait()

    async def picture(self, slot):
        return b"fixture", "image/png"

    async def ask(self, text, session):
        self.prompts += 1
        return {"answer": "ok", "local": True}


class Gateway(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.role = "household"
        self.db = Access(":memory:")
        self.cfg = {
            "home": "https://example.invalid",
            "card": dict(
                weather="weather.test",
                first="climate.main",
                first_humidity="sensor.humidity",
                vehicle="sensor.battery",
                charging="sensor.charge",
                health="input_text.health",
                controls=True,
                photo="exterior.png",
                floors=[{"label": "Main"}],
                assistant={"agent": "conversation.test"},
            ),
            "timezone": "America/New_York",
            "wall_cameras": {
                "door": {"entity":"camera.test","entry":"fixture",
                         "sensors":[{"key":"event.test","kind":"doorbell"},
                                    {"key":"input_button.second","kind":"doorbell"}]},
            },
            "incoming": False,
        }
        self.home = Fixture(self.cfg)
        self.home.prompts = 0
        now = time.time()
        self.home.ingest(
            {
                "weather.test": dict(
                    s="rainy", a=dict(temperature=44, temperature_unit="°F"), lc=now
                ),
                "climate.main": dict(
                    s="cool", a=dict(temperature=70, current_temperature=73)
                ),
                "sensor.humidity": dict(s="45", a={"unit_of_measurement": "%"}),
                "sensor.battery": dict(s="55", a={"unit_of_measurement": "%"}),
                "sensor.charge": dict(s="no_power", lc=now),
                "input_text.health": dict(
                    s=json.dumps(
                        dict(v=1, online=True, at=now, sample=now, full_ok=False)
                    )
                ),
            }
        )
        self.http = TestClient(TestServer(app_for(self.home, self.db, self.cfg)))
        await self.http.start_server()
        self.pin = str(secrets.randbelow(900000) + 100000)

    async def asyncTearDown(self):
        await self.http.close()

    async def pair(self, role="household"):
        device, code = self.db.invite(role, self.pin)
        r = await self.http.post("/v1/pair", json=dict(code=code))
        self.assertEqual(r.status, 200)
        headers = {"Authorization": "Bearer " + (await r.json())["token"]}
        self.assertEqual(
            (await self.http.post("/v1/pair", json=dict(code=code))).status, 403
        )
        return device, headers

    async def unlock(self, headers):
        r = await self.http.post("/v1/unlock", headers=headers, json=dict(pin=self.pin))
        self.assertEqual(r.status, 200)
        return await r.json()

    async def test_wall_is_scoped_and_revocable(self):
        d, h = await self.pair()
        self.cfg["native_clients"] = {
            d: {"address": "127.0.0.2", "wall": True, "controls": True}
        }

        async def wall(headers):
            return await self.http.post(
                "/v1/unlock", headers=headers, json={"wall": True}
            )

        self.assertEqual((await wall(h)).status, 403)
        normal = await self.unlock(h)
        self.assertNotIn("devices", normal["actions"])
        self.assertEqual((await self.http.get("/v1/devices", headers=h)).status, 403)
        self.cfg["native_clients"][d]["address"] = "127.0.0.1"
        self.assertTrue(
            (await (await self.http.get("/v1/weather", headers=h)).json())["wall"]
        )
        model = await (await wall(h)).json()
        self.assertTrue(model["wall"])
        self.assertIn("devices", model["actions"])
        self.assertNotIn("controlURL", model)
        for kind in ("rain", "snow"):
            req = await self.http.get("/v1/preview/" + kind, headers=h)
            self.assertEqual(req.status, 200)
            self.assertEqual((await req.json())["snow"], kind == "snow")
        other, headers = await self.pair("display")
        self.cfg["native_clients"][other] = self.cfg["native_clients"][d]
        self.assertEqual((await wall(headers)).status, 403)
        self.assertNotIn("devices", (await self.unlock(headers))["actions"])
        self.assertEqual(
            (await self.http.get("/v1/devices", headers=headers)).status, 403
        )
        self.db.revoke(d)
        self.assertEqual((await wall(h)).status, 401)
        self.assertEqual((await self.http.get("/v1/devices", headers=h)).status, 401)

    async def test_bell_is_transient_wall_only_and_does_not_unlock(self):
        from cameras import stamp
        d, h = await self.pair()
        async def get():
            return await self.http.get("/v1/bell", headers=h)
        self.assertEqual((await get()).status, 403)
        policy = dict(address="127.0.0.1", wall=True, cameras=True)
        self.cfg["native_clients"] = {d:policy}
        self.home.ready = False
        self.home.ingest({"input_button.second":dict(s=stamp(time.time()-1))})
        self.home.ready = True
        self.assertEqual(await (await get()).json(), {"at":0})
        self.home.ingest({"input_button.second":dict(s=stamp(time.time()))})
        ring = await (await get()).json()
        self.assertEqual(set(ring), {"at","age"})
        self.assertGreater(ring["at"], 0)
        self.assertEqual((await self.http.get("/v1/camera/door/events", headers=h)).status, 403)
        self.home.last_bell -= 13000
        self.assertEqual(await (await get()).json(), {"at":0})
        for key in ("wall","cameras","address"):
            orig = policy[key]
            policy[key] = False
            self.assertEqual((await get()).status, 403)
            policy[key] = orig

    async def test_server_scope_and_revocation(self):
        from unittest.mock import patch
        d, h = await self.pair()
        path = "/v1/board"
        self.assertEqual((await self.http.get(path)).status, 401)
        policy = dict(address="127.0.0.1", wall=True, controls=True, model=True)
        self.cfg["native_clients"] = {d:policy}
        self.assertNotIn("serverBoard", await self.unlock(h))
        self.assertEqual((await self.http.get(path, headers=h)).status, 403)
        policy["server_board"] = True
        self.assertTrue((await self.unlock(h))["serverBoard"])
        self.assertEqual((await self.http.get(path+"/art/bad", headers=h)).status, 404)
        self.assertEqual((await self.http.get(path, headers=h)).status, 503)
        async def revoked(command):
            policy["server_board"] = False
            return {"ts":100}
        with patch("server_board.Board.read", return_value={"ts":100}):
            r = await self.http.get(path, headers=h)
            self.assertEqual(await r.json(), {"ts":100})
            self.assertEqual(r.headers["Cache-Control"], "no-store")
        with patch("server_board.Board.read", side_effect=revoked):
            self.assertEqual((await self.http.get(path+"/history", headers=h)).status, 403)

    async def test_cable_and_source_age(self):
        from service import vehicle_power
        from cameras import stamp
        now = time.time()
        self.home.cfg["cable"] = "binary_sensor.test"
        cable = {"state":"on","last_reported":stamp(now-1000)}
        charge = {"state":"stopped","last_reported":stamp(now-1)}
        self.home.states.update({"binary_sensor.test":cable, "sensor.charge":charge})
        self.assertEqual(vehicle_power(self.home, now), dict(cable=True,status="stopped"))
        cable["last_reported"] = stamp(now-20000)
        self.assertEqual(vehicle_power(self.home, now), dict(cable=True,status="stopped"))
        cable["last_reported"] = stamp(now-1000)
        charge["state"] = "charging"
        self.assertEqual(vehicle_power(self.home, now), dict(cable=True,status="charging"))
        cable.update(state="off",last_reported=stamp(now))
        self.assertEqual(vehicle_power(self.home, now), dict(cable=False))
        self.assertEqual(vehicle_power(self.home, now+7300), {})
        self.assertEqual(vehicle_power(self.home, now-100), {})
        charge["last_reported"] = cable["last_reported"]
        self.assertEqual(vehicle_power(self.home, now), {})

    async def test_ages_only_for_authorized_wall_tiles(self):
        d,h = await self.pair()
        self.assertNotIn("reportAges",await self.unlock(h))
        self.cfg["native_clients"] = {d:dict(address="127.0.0.1",wall=True,controls=True)}
        ages = (await self.unlock(h))["reportAges"]
        self.assertTrue(ages and set(ages)<= {"first","second","vehicle"})
        self.assertTrue(all(type(x)==int and x>=-1 for x in ages.values()))

    async def test_live_camera_policy_and_ring(self):
        from cameras import stamp

        d, headers = await self.pair()
        self.cfg["native_clients"] = {
            d: dict(address="127.0.0.1", wall=True, cameras=True, world=True)
        }
        def get(slot="door"):
            return self.http.get(f"/v1/camera/{slot}/events", headers=headers)

        self.assertEqual((await get()).status, 403)
        self.home.states["event.test"] = {"state":"unknown"}
        self.home.states["input_button.second"] = {"state":"unknown"}
        model = await self.unlock(headers)
        self.assertTrue(model["world"])
        self.assertEqual(model["cameras"], [{"slot":"door","label":"Front door"}])
        self.assertEqual((await get("package")).status, 404)
        async with self.http.ws_connect("/v1/live", headers=headers) as ws:
            self.assertNotIn("cameraFocus", await ws.receive_json(timeout=2))
            self.home.states["event.test"] = dict(
                state=stamp(time.time()), attributes=dict(event_type="ring")
            )
            self.home.changed()
            self.assertEqual((await ws.receive_json(timeout=2))["cameraFocus"],
                             dict(slot="door", kind="doorbell"))
            self.home.changed()
            self.assertNotIn("cameraFocus", await ws.receive_json(timeout=2))
        async with self.http.ws_connect("/v1/live", headers=headers) as ws:
            self.assertNotIn("cameraFocus", await ws.receive_json(timeout=2))
            self.home.states["input_button.second"] = dict(state=stamp(time.time()))
            self.home.changed()
            self.assertEqual((await ws.receive_json(timeout=2))["cameraFocus"],
                             dict(slot="door", kind="doorbell"))
        self.cfg["native_clients"][d]["cameras"] = False
        self.assertEqual((await get()).status, 403)
        self.cfg["native_clients"][d]["address"] = "127.0.0.2"
        other = await self.unlock(headers)
        self.assertFalse(other["world"])
        self.assertNotIn("cameras", other)
        self.assertEqual((await get()).status, 403)

    def test_stereo_group_matches_entity_and_platform(self):
        import devices
        from aiohttp import web

        group = "media_player.stereo"
        entities = [
            dict(entity_id=k, device_id="test", platform="music_assistant")
            for k in [group, "media_player.other"]
        ]
        services = dict(media_player={"media_play", "media_pause", "media_next_track", "volume_set"})
        card = dict(stereo_player=group)
        def discover():
            return devices.inventory(card, entities, [dict(id="test")], [], services)
        record = dict(state="paused", attributes=dict(
            friendly_name="Stereo", supported_features=16421, volume_level=0.2
        ))
        meta = discover()
        self.assertFalse(meta["media_player.other"]["stereo"])
        row, _ = devices.describe(meta[group], record, "sample", "")
        self.assertEqual(row["slot"], "stereo")
        codes = {a["quick"]: a["id"] for a in row["actions"]}
        self.assertEqual(set(codes), {"play", "pause", "next", "volume"})
        service, body, _ = devices.prepare(meta[group], record, row, codes["volume"], "23", "")
        self.assertEqual((service, body), ("volume_set", {"volume_level":0.23}))
        with self.assertRaises(web.HTTPConflict):
            devices.prepare(meta[group], dict(record,state="playing"), row, codes["play"], "", "")
        entities[0]["platform"] = "cast"
        self.assertFalse(discover()[group]["stereo"])

    def test_typed_control_policy(self):
        import devices
        from aiohttp import web

        registry = [
            dict(
                entity_id=k,
                device_id="fixture",
                platform="tesla_fleet",
                translation_key=k.split(".")[1],
            )
            for k in (
                "lock.front",
                "button.format_usb",
                "button.wake",
                "script.untrusted",
                "switch.extra",
            )
        ]
        registry[-1]["entity_category"] = "config"
        rows = devices.inventory({}, registry, [dict(id="fixture")], [], {})
        self.assertEqual(set(rows), {"lock.front", "button.wake"})
        meta = {
            "services": {"set_temperature", "set_hvac_mode"},
            "name": "Office",
            "area": "Main",
            "group": "first",
            "kind": "climate",
            "platform": "matter",
        }
        record = {
            "state": "heat_cool",
            "attributes": dict(
                hvac_modes=["off", "heat_cool"],
                min_temp=50,
                max_temp=90,
                supported_features=3,
                target_temp_low=66,
                target_temp_high=74,
            ),
        }
        row, _ = devices.describe(meta, record, "random", "°F")
        self.assertEqual(len(row["actions"]), 3)
        _, fields, _ = devices.prepare(meta, record, row, "1", "68", "°F")
        self.assertEqual(fields, {"target_temp_low": 68, "target_temp_high": 74})
        for k, v in (
            ("1", "NaN"),
            ("1", "66.5"),
            ("1", "74"),
            ("2", "80e1"),
            ("0", "shell"),
            ("1", "-20"),
            ("2", "200"),
        ):
            with self.assertRaises(web.HTTPBadRequest):
                devices.prepare(meta, record, row, k, v, "°F")
        record.update(state="unavailable")
        self.assertFalse(devices.describe(meta, record, "random", "°F")[0]["actions"])

    def test_shortcuts_match_exact_registered_functions(self):
        import devices
        from aiohttp import web

        def vehicle(domain, tag):
            return dict(platform="tesla_fleet", group="vehicle", tag=tag, kind=domain,
                        name="Rear trunk", area="", services={
                            "open_cover","close_cover","turn_on","turn_off","set_temperature"
                        })

        def show(meta, state, preset="off"):
            attrs=dict(supported_features=3 if meta["kind"]=="cover" else 384, preset_mode=preset)
            return devices.describe(meta, dict(state=state, attributes=attrs), "ref", "°F")[0]

        def quick(row):
            return [a["quick"] for a in row["actions"] if "quick" in a]

        for tag in ("windows", "charge_state_charge_port_door_open", None, "frunk"):
            self.assertNotIn("slot", show(vehicle("cover",tag), "closed"))
        for tag, slot in (("vehicle_state_ft","frunk"),("vehicle_state_rt","trunk")):
            meta=vehicle("cover",tag)
            closed=show(meta,"closed")
            self.assertEqual(closed["slot"],slot)
            self.assertEqual(quick(closed),["open"])
            self.assertEqual(quick(show(meta,"open")),["close"] if slot=="trunk" else [])
            for state in ("unavailable","opening","closing","unknown"):
                self.assertEqual(quick(show(meta,state)),[])
            with self.assertRaises(web.HTTPConflict):
                devices.prepare(meta,dict(state="open",attributes=dict(supported_features=3)),
                                closed,"0","","°F")
        cabin=vehicle("climate","driver_temp")
        self.assertEqual(quick(show(cabin,"off")),["on"])
        self.assertEqual(quick(show(cabin,"heat_cool")),["off"])
        for mode in ("dog","camp","keep","unknown",None):
            self.assertEqual(quick(show(cabin,"heat_cool",mode)),[])
        meta=dict(cabin,group="first",primary=True)
        record=dict(state="heat_cool",attributes=dict(supported_features=2, min_temp=50,
                    max_temp=90,target_temp_low=68,target_temp_high=76))
        self.assertEqual(quick(devices.describe(meta,record,"ref","°F")[0]),["heat","cool"])
        meta["primary"]=False
        self.assertNotIn("slot",devices.describe(meta,record,"ref","°F")[0])

    async def test_confirm_only_once_and_on_current_state(self):
        from unittest.mock import patch, AsyncMock, MagicMock

        device, h = await self.pair()
        self.cfg["native_clients"] = {device: dict(address="127.0.0.1", controls=True)}
        await self.unlock(h)
        meta = dict(
            name="Entry",
            kind="lock",
            tag="lock",
            group="",
            area="Hall",
            platform="matter",
            services={"lock", "unlock"},
        )
        key = "lock.test"
        record = dict(entity_id=key, state="locked", last_updated="one", attributes={})
        self.home.devices = {key: meta}
        self.home.states[key] = record
        self.home.client = MagicMock()
        sent = self.home.client.post
        sent.return_value.__aenter__.return_value.status = 200

        async def post(path, data):
            return await self.http.post("/v1/" + path, headers=h, json=data)

        rows = await (await self.http.get("/v1/devices", headers=h)).json()
        self.assertNotIn(key, json.dumps(rows))
        item = rows["devices"][0]
        req = dict(id=item["id"], action=item["actions"][1]["id"], value="")
        with patch("devices.read", new=AsyncMock(return_value=record)):
            for data in (
                dict(req, entity_id=key),
                dict(req, action="unlock"),
                dict(req, id=key),
                dict(req, value="x"),
            ):
                self.assertIn((await post("review", data)).status, (400, 409))

            async def review():
                out = await (await post("review", req)).json()
                self.assertIn("Unlock", out["summary"])
                return {"review": out["review"]}

            pending = await review()
            record.update(last_updated="two")
            self.assertEqual((await post("confirm", pending)).status, 409)
            pending = await review()
            self.assertEqual(
                (await post("confirm", dict(pending, action="anything"))).status, 409
            )
            sent.assert_not_called()
            responses = await asyncio.gather(
                post("confirm", pending), post("confirm", pending)
            )
            self.assertEqual(sorted(r.status for r in responses), [200, 409])
            sent.assert_called_once_with(
                "https://example.invalid/api/services/lock/unlock",
                json={"entity_id": key},
                timeout=12,
                allow_redirects=False,
            )
            pending = await review()
            await post("lock", {})
            self.assertEqual((await post("confirm", pending)).status, 403)
            self.assertEqual(sent.call_count, 1)

    async def test_scope_and_revocation(self):
        device, h = await self.pair("display")
        self.assertEqual((await self.http.get("/v1/weather")).status, 401)
        self.assertEqual((await self.http.get("/v1/view", headers=h)).status, 403)
        self.assertEqual(
            (await self.http.get("/v1/media/exterior", headers=h)).status, 403
        )
        self.assertEqual(
            (await self.http.get("/v1/weather", headers=h)).headers["Cache-Control"],
            "no-store",
        )
        model = await self.unlock(h)
        self.assertEqual([t["id"] for t in model["tiles"]], ["first"])
        self.assertIn("45% RH", model["tiles"][0]["detail"])
        self.assertFalse(model["alerts"] or model["floors"])
        self.assertEqual(
            (await self.http.get("/v1/media/exterior", headers=h)).status, 200
        )
        for slot in ["floor0", "vehicle", "config"]:
            self.assertEqual(
                (await self.http.get("/v1/media/" + slot, headers=h)).status, 403
            )
        self.assertEqual(
            (
                await self.http.post("/v1/ask", headers=h, json=dict(text="Hello"))
            ).status,
            403,
        )
        self.assertEqual(self.home.prompts, 0)
        self.assertEqual(
            (
                await self.http.get(
                    "/v1/view", headers={**h, "Origin": "https://example.invalid"}
                )
            ).status,
            403,
        )
        self.db.revoke(device)
        self.assertEqual((await self.http.get("/v1/view", headers=h)).status, 401)

    async def test_profile_stream_lock(self):
        _, h = await self.pair()
        snapshot = await self.unlock(h)
        self.assertIn("ask", snapshot["actions"])
        self.assertEqual(snapshot["floors"], ["Main"])
        self.assertNotIn("entity_id", json.dumps(snapshot))
        self.assertEqual(
            (
                await self.http.post("/v1/ask", headers=h, json=dict(text="Hello"))
            ).status,
            200,
        )
        self.assertEqual(self.home.prompts, 1)
        ws = await self.http.ws_connect("/v1/live", headers=h)
        update = await ws.receive_json(timeout=2)
        self.assertFalse(update["incoming"])
        await ws.send_str("allow-local-calls")
        self.home.changed()
        self.assertFalse((await ws.receive_json(timeout=2))["incoming"])
        self.assertEqual((await self.http.post("/v1/lock", headers=h)).status, 200)
        self.assertEqual((await self.http.get("/v1/view", headers=h)).status, 403)
        self.assertEqual((await ws.receive(timeout=2)).data, 4001)
        await ws.close()
        self.assertEqual(
            (await self.http.post("/v1/services", headers=h, json={})).status, 404
        )

    async def test_notice_opt_in(self):
        from unittest.mock import patch

        _, h = await self.pair()
        self.cfg["incoming"] = True
        await self.unlock(h)
        with patch("service.notice_time", return_value=True):
            ws = await self.http.ws_connect("/v1/live", headers=h)
            self.assertEqual((await ws.receive_json(timeout=2))["incoming"], [])
            await ws.send_str("allow-local-calls")
            messages = (await ws.receive_json(timeout=2))["incoming"]
            self.assertEqual(set(messages), {"charger", "backup_full"})
            self.home.changed()
            self.assertEqual((await ws.receive_json(timeout=2))["incoming"], [])
            await ws.close()

    async def test_missing_source_locks(self):
        _, h = await self.pair()
        await self.unlock(h)
        self.home.ready = False
        self.assertEqual((await self.http.get("/v1/view", headers=h)).status, 403)
        self.home.ready = True
        self.assertEqual((await self.http.get("/v1/view", headers=h)).status, 403)

    async def test_owner_pin_change_keeps_only_the_original_enrollment(self):
        mac, headers = await self.pair()
        _, second = await self.pair("display")
        await self.unlock(headers)
        await self.unlock(second)
        ws = await self.http.ws_connect("/v1/live", headers=headers)
        await ws.receive_json(timeout=2)
        new_pin = str(int(self.pin) + 1)
        self.assertFalse(self.db.change_pin(mac, self.pin))
        pending, _ = self.db.invite("household", self.pin)
        self.assertFalse(self.db.change_pin(pending, new_pin))
        with self.assertRaises(ValueError):
            self.db.change_pin(mac, "bad")
        self.assertEqual(
            (await self.http.post("/v1/change-pin", headers=headers)).status, 404
        )
        self.assertTrue(self.db.change_pin(mac, new_pin))
        self.home.changed()
        self.assertEqual((await ws.receive(timeout=2)).data, 4001)
        await ws.close()
        self.assertEqual((await self.http.get("/v1/view", headers=headers)).status, 403)
        self.assertEqual((await self.http.get("/v1/view", headers=second)).status, 200)
        for pin, expected in ((self.pin, 403), (new_pin, 200)):
            result = await self.http.post(
                "/v1/unlock", headers=headers, json={"pin": pin}
            )
            self.assertEqual(result.status, expected)
        self.assertEqual((await self.http.get("/v1/view", headers=headers)).status, 200)

    async def test_reconnect(self):
        _, h = await self.pair()
        await self.unlock(h)
        self.home.epoch += 1
        self.assertEqual((await self.http.get("/v1/view", headers=h)).status, 403)

    async def test_exterior_questions_stay_local(self):
        self.cfg["agent_enabled"] = True
        self.home.cfg["motion"] = [
            {"entity": "binary_sensor.entry", "label": "Front path"},
            {"entity": "binary_sensor.drive", "label": "Driveway"},
        ]
        self.home.states["binary_sensor.entry"] = {"state": "on"}
        for role in ("weather", "display"):
            restricted = self.home.model(role)
            self.assertNotIn("motion", restricted)
            self.assertNotIn("serverSummary", restricted)
            self.assertNotIn("Front path", json.dumps(restricted))
        for words in (
            "Is there anyone at the house?",
            "Who's home?",
            "Any motion outside?",
            "Is anybody inside?",
        ):
            response = await Home.ask(self.home, words, {})
            self.assertTrue(response["local"])
            self.assertIn("Front path", response["answer"])
            self.assertIn("Some sensors are unavailable", response["answer"])
            self.assertIn("cannot confirm whether anyone is inside", response["answer"])
        answer = await Home.ask(self.home, "How is the server?", {})
        self.assertIn("CPU", answer["answer"])
        self.assertNotIn("Front path", answer["answer"])
        self.home.states["binary_sensor.entry"]["state"] = "off"
        response = await Home.ask(self.home, "Is anyone home?", {})
        self.assertIn("No motion reported", response["answer"])
        self.assertIn("cannot confirm", response["answer"])
        self.home.states["binary_sensor.entry"]["state"] = "unknown"
        response = await Home.ask(self.home, "Is anyone home?", {})
        self.assertIn("No outdoor motion readings", response["answer"])
        self.assertIn("cannot confirm", response["answer"])
        response = await Home.ask(self.home, "Open the garage if there is motion", {})
        self.assertIn("device controls", response["answer"])

    async def test_wall_uses_same_complete_sentence_for_screen_and_audio(self):
        from unittest.mock import AsyncMock, patch

        self.home.ask = Home.ask.__get__(self.home)
        self.home.speech = AsyncMock(return_value=(b"Audio","audio/wav"))
        device,h = await self.pair()
        self.cfg["native_clients"] = {device:dict(address="127.0.0.1",wall=True,world=True)}
        await self.unlock(h)
        fact = "When fully charged, a lantern can stay bright for up to four hours."
        result = {"url":"https://example.org/tips","snippet":f"May 27, 2026 ... {fact} For best results, ..."}
        with patch("public_info.bridge",return_value=[result]) as bridge:
            prompt={"text":"How long does a lantern stay bright?"}
            reply=await (await self.http.post("/v1/ask",headers=h,json=prompt)).json()
            self.assertEqual(reply["answer"],fact)
            self.assertTrue(reply["source"].startswith("example.org · checked "))
            bridge.assert_awaited_once()
            self.home.speech.assert_not_awaited()
            self.assertEqual((await self.http.post("/v1/speak",headers=h)).status,200)
            self.home.speech.assert_awaited_once_with("tts",fact)

    async def test_inference_timeout_drops_old_audio_and_keeps_local_readings(self):
        from unittest.mock import AsyncMock, Mock

        self.home.ask = Home.ask.__get__(self.home)
        self.home.speech = AsyncMock(return_value=(b"old", "audio/wav"))
        self.home.client = Mock()
        self.home.client.post.side_effect = TimeoutError()
        self.home.states["conversation.test"] = {
            "state": "ready",
            "attributes": {"supported_features": 0},
        }
        _, h = await self.pair()
        await self.unlock(h)

        async def ask(text):
            return await self.http.post("/v1/ask", headers=h, json={"text": text})

        self.assertTrue((await (await ask("How is the server?")).json())["local"])
        self.home.client.post.assert_not_called()
        self.cfg["agent_enabled"] = True  # Only the mocked fixture enables this.
        self.assertEqual((await ask("Explain a fictional movie")).status, 503)
        self.assertEqual((await self.http.post("/v1/speak", headers=h)).status, 403)
        self.home.speech.assert_not_awaited()
        self.home.states.pop("weather.test")
        self.assertIn("unavailable", (await (await ask("Weather")).json())["answer"])
        self.assertIn("73", (await (await ask("Temperature")).json())["answer"])
        self.home.client.post.assert_called_once()
        self.assertEqual((await self.http.get("/v1/view", headers=h)).status, 200)

    async def test_end_discards_late_voice_results(self):
        _, h = await self.pair()
        await self.unlock(h)
        for op in ("transcribe", "speak", "ask"):
            with self.subTest(op=op):
                started, resume = asyncio.Event(), asyncio.Event()

                async def delayed(*args):
                    started.set()
                    await resume.wait()
                    if op == "transcribe":
                        return "old transcript"
                    if op == "speak":
                        return b"old audio", "audio/wav"
                    return {"answer": "old reply", "local": True}

                self.home.speech = delayed
                params = {}
                if op == "speak":
                    await self.http.post("/v1/ask", headers=h, json={"text": "old"})
                if op == "transcribe":
                    params = {"data": bytes(6400)}
                if op == "ask":
                    self.home.ask = delayed
                    params = {"json": {"text": "old"}}
                pending = asyncio.create_task(
                    self.http.post("/v1/" + op, headers=h, **params)
                )
                try:
                    await asyncio.wait_for(started.wait(), 2)
                    self.assertEqual(
                        (await self.http.post("/v1/end", headers=h)).status, 200
                    )
                finally:
                    resume.set()
                    reply = await asyncio.wait_for(pending, 2)
                self.assertEqual(reply.status, 409)
                self.assertNotIn(b"old", await reply.read())
                self.assertEqual(
                    (await self.http.post("/v1/speak", headers=h)).status, 403
                )

    async def test_speech(self):
        from unittest.mock import AsyncMock

        self.home.speech = AsyncMock(side_effect=["hello", (b"Audio", "audio/wav")])
        _, d = await self.pair("display")
        await self.unlock(d)
        audio = bytes(6400)
        self.assertEqual(
            (await self.http.post("/v1/transcribe", headers=d, data=audio)).status, 403
        )
        _, h = await self.pair()
        await self.unlock(h)
        self.assertEqual((await self.http.post("/v1/speak", headers=h)).status, 403)
        self.assertEqual(
            (await self.http.post("/v1/transcribe", headers=h, data=bytes(1))).status,
            400,
        )
        res = await self.http.post("/v1/transcribe", headers=h, data=audio)
        self.assertEqual((await res.json())["text"], "hello")
        await self.http.post("/v1/ask", headers=h, json=dict(text="Hello"))
        self.assertEqual(
            await (await self.http.post("/v1/speak", headers=h)).read(), b"Audio"
        )
        await self.http.post("/v1/end", headers=h)
        self.assertEqual((await self.http.post("/v1/speak", headers=h)).status, 403)
        self.assertEqual(self.home.speech.await_count, 2)

    def test_weather_hits(self):
        from sky import first, mesh, tracks, HEIGHT

        roof = dict(
            kind="roof",
            points=[[0, 10], [100, 10], [100, 30], [0, 30]],
            depth=[300, 500],
        )
        floor = dict(
            roof, kind="ground", points=[[0, 40], [100, 40], [100, 60], [0, 60]]
        )
        faces = mesh([floor, roof])
        self.assertAlmostEqual(first(faces, 200, 400, 0, 0), 0.2 * HEIGHT)
        self.assertIsNone(first(faces, 200, 200, 0, 0))
        rain = tracks(faces, False, False, 0, 0)
        self.assertTrue(rain and all(0.1 <= p["dy"] <= 0.3 for p in rain))
        self.assertTrue(all(p["dx"] > 0 for p in tracks(faces, True, False, 90, 20)))

    def test_second_home(self):
        from setup_home import make_settings

        card = dict(
            type="custom:house-view",
            title="Birch Cottage",
            weather="weather.cottage",
            calendar="omit",
            first="climate.kitchen",
        )
        cfg = make_settings(
            "127.0.0.1", "http://127.0.0.1:8123", "Europe/London", card, "/rooms/main"
        )
        home = Home(cfg)
        home.ready = True
        home.ingest(
            {
                "weather.cottage": dict(
                    s="cloudy",
                    lc=time.time(),
                    a=dict(temperature=10, temperature_unit="°C"),
                )
            }
        )
        m = home.model("display")
        self.assertEqual(m["temperature"], "10°C")
        self.assertEqual(m["title"], "Birch Cottage")
        self.assertEqual(m["actions"], ["first"])
        self.assertNotIn("calendar", cfg["card"])
        self.assertFalse(m["canReceive"])
        self.assertRaises(
            ValueError,
            make_settings,
            "0.0.0.0",
            "https://example.org",
            "UTC",
            card,
            "/",
        )

    async def test_private_profile(self):
        _, h = await self.pair("weather")
        data = await self.unlock(h)
        self.assertTrue(
            data["temperature"] == "44°F"
            and not data["actions"]
            and not data["details"]
            and not data["art"]
        )
        self.assertEqual(
            (await self.http.get("/v1/media/exterior", headers=h)).status, 403
        )

    async def test_rate_limit_and_expiry(self):
        _, ticket = self.db.invite("household", self.pin)
        self.db.db.execute("UPDATE devices SET expires=0")
        self.assertIsNone(self.db.redeem(ticket))
        _, h = await self.pair()
        for _ in range(5):
            r = await self.http.post("/v1/unlock", headers=h, json={"pin": "0" * 6})
            self.assertEqual(r.status, 403)
        self.assertEqual(
            (
                await self.http.post("/v1/unlock", headers=h, json={"pin": self.pin})
            ).status,
            403,
        )

    def test_quiet_hours_and_local_cert(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = pathlib.Path(temp)
            fp = certificate(folder, "127.0.0.1")
            self.assertEqual(fp, certificate(folder, "127.0.0.1"))
            self.assertRaises(ValueError, certificate, folder, "0.0.0.0")
        for when, yes in [
            ("2026-12-25T20:30:00-05:00", False),
            ("2026-12-26T08:44:00-05:00", False),
            ("2026-12-26T08:45:00-05:00", True),
            ("2026-12-28T07:00:00-05:00", True),
        ]:
            self.assertEqual(
                notice_time(
                    "America/New_York", dt.datetime.fromisoformat(when).timestamp()
                ),
                yes,
            )


if __name__ == "__main__":
    unittest.main()
