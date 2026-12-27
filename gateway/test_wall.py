import asyncio
import datetime as dt
import unittest
from unittest.mock import patch
from zoneinfo import ZoneInfo

from cameras import Watch, configured, frames, markers, stamp
from public_info import public_intent, headlines, game_info, public_answer
from home import Home

NOW=1800000000


class WallChecks(unittest.IsolatedAsyncioTestCase):
    def test_shared_door_focus(self):
        key = "input_button.second"
        sensors = [dict(kind="doorbell", key=key), dict(kind="doorbell", key="event.first")]
        cfg = dict(entity="camera.test", entry="entry", sensors=sensors)
        slots = configured({"wall_cameras":{"door":cfg, "garage":cfg}})
        self.assertEqual(set(slots), {"door"})
        watch = Watch(slots)
        def tick(t, button, native="unknown"):
            return watch.update({key:dict(state=button),
                                 "event.first":dict(state=native, attributes={"event_type":"ring"})},NOW+t)
        focus = {"slot":"door","kind":"doorbell"}
        self.assertIsNone(tick(0,stamp(NOW)))
        self.assertIsNone(tick(1,"unavailable"))
        self.assertIsNone(tick(2,stamp(NOW+2)))
        self.assertIsNone(tick(3,"unknown"))
        self.assertIsNone(tick(4,stamp(NOW+2)))
        self.assertIsNone(tick(5,stamp(NOW+99)))
        self.assertEqual(tick(6,stamp(NOW+6)),focus)
        self.assertIsNone(tick(8,stamp(NOW+6),stamp(NOW+8)))
        self.assertEqual(tick(18,stamp(NOW+6),stamp(NOW+18)),focus)
        self.assertIsNone(tick(19,stamp(NOW+19),stamp(NOW+18)))
        self.assertIsNone(tick(30,stamp(NOW+18)))
        self.assertIsNone(tick(60,stamp(NOW+20)))
        self.assertEqual(tick(61,stamp(NOW+61)),focus)
        history = [[dict(entity_id=key,state=stamp(NOW),last_changed=stamp(NOW+60))]]
        history.append([dict(entity_id="event.first",state=stamp(NOW+9))])
        self.assertEqual(markers(history,sensors,NOW+61),[dict(kind="doorbell",at=NOW)])
        self.assertEqual(tick(80,stamp(NOW+80),stamp(NOW+80)),focus)
        self.assertIsNone(tick(81,stamp(NOW+80),stamp(NOW+80)))

    def test_no_false_alerts(self):
        watch=Watch({"door":{"sensors":[{"kind":"doorbell","key":"event.bell"}]},
                     "garage":{"sensors":[{"kind":"vehicle","key":"binary_sensor.car"}]}})
        def tick(t, car, ring):
            return watch.update({
                "event.bell":{"state":stamp(ring),"attributes":{"event_type":"ring"}},
                "binary_sensor.car":{"state":car,"last_updated":stamp(t)},
            }, t)
        self.assertIsNone(tick(NOW,"on",NOW))
        self.assertIsNone(tick(NOW+1,"on",NOW))
        self.assertIsNone(tick(NOW+2,"off",NOW))
        self.assertEqual(tick(NOW+3,"on",NOW),{"slot":"garage","kind":"vehicle"})
        self.assertIsNone(tick(NOW+4,"off",NOW))
        self.assertIsNone(tick(NOW+5,"on",NOW))
        self.assertEqual(tick(NOW+20,"off",NOW+20),{"slot":"door","kind":"doorbell"})
        self.assertIsNone(tick(NOW+21,"on",NOW+20))
        self.assertIsNone(tick(NOW+60,"unavailable",NOW+20))
        self.assertIsNone(tick(NOW+61,"on",NOW+20))
        self.assertIsNone(tick(NOW+62,"on",NOW-200))

    def test_history_without_identities(self):
        entries=[[{"entity_id":"event.a","state":stamp(NOW-8),"attributes":{"label":"private"}},
                  {"state":stamp(NOW-95000)}],
                 [{"entity_id":"binary_sensor.b","state":"on","last_changed":stamp(NOW-10)},
                  {"state":"off","last_changed":stamp(NOW-2)}]]
        result=markers(entries,[dict(key="event.a",kind="doorbell"),dict(key="binary_sensor.b",kind="motion")],NOW)
        self.assertEqual(result,[{"at":NOW-10,"kind":"motion"},{"at":NOW-8,"kind":"doorbell"}])

    async def test_frame_boundaries(self):
        class Stream:
            async def iter_chunked(self, _):
                for p in (b"boundary\xff",b"\xd8abc\xff",b"\xd9--next\xff\xd8xy\xff\xd9"):
                    yield p
        self.assertEqual([d async for d in frames(Stream())],
                         [b"\xff\xd8abc\xff\xd9",b"\xff\xd8xy\xff\xd9"])

    def test_public_routing(self):
        for q in ("When's the next Lions game?", "What time does the Detroit Lions game start?"):
            self.assertEqual(public_intent(q),("game","det"))
        self.assertEqual(public_intent("What are the top news headlines?"),("news",""))
        self.assertEqual(public_intent("Who won the election yesterday?")[0],"search")
        for q in ("Ask the assistant what time it is", "How does House View work?", "What's on my calendar?", "What is the weather?", "What is the thermostat set to?",
                  "Search the web for my address", "Can you unlock the garage?", "How is the server?",
                  "What is the camera showing?", "Send the latest email","Who is home?","Is someone at the house?","Look up abc@example.org"):
            self.assertIsNone(public_intent(q),q)

    def test_news_freshness(self):
        now=dt.datetime(2026,4,1,tzinfo=dt.timezone.utc)
        body="Old item no longer relevant\nMarch 20, 2026 • Old\nA new satellite has launched\nApril 1, 2026 • Science today"
        self.assertEqual(headlines(body,now),[("A new satellite has launched","Science today")])
        with self.assertRaises(ValueError):
            headlines(body,now+dt.timedelta(days=4))

    def test_football_clock_and_stale(self):
        match={"status":{"type":{"state":"pre"}},"competitors":[
            {"team":{"abbreviation":code,"displayName":name}} for code,name in
            [("DET","Detroit Lions"),("GB","Green Bay Packers")]]}
        data={"team":{"abbreviation":"DET","nextEvent":[dict(date="2026-11-15T18:00Z",
            timeValid=True,competitions=[match])]}}
        now=dt.datetime(2026,11,14,tzinfo=ZoneInfo("America/New_York"))
        self.assertIn("1:00 PM EST",game_info(data,"det",now))
        with self.assertRaises(ValueError):
            game_info(data,"det",now+dt.timedelta(days=2))

    async def test_no_lookups_outside_wall(self):
        h=Home(dict(home="https://example.invalid",card={},timezone="UTC"))
        h.ready=True
        with patch("public_info.bridge",side_effect=ConnectionError) as calls:
            for session in ({},{"world":True},{"wall":True}):
                self.assertTrue((await h.ask("What are the headlines?",session))["local"])
            calls.assert_not_called()
            session=dict(world=True,wall=True)
            self.assertTrue((await h.ask("What is the weather outside?",session))["local"])
            h.cfg["server_label"]="Fictional Server Name"
            for prompt in ("How is Fictional Server Name?", "Is the CPU overloaded?",
                           "Is the car plugged in?", "What needs attention?", "What is storage usage?"):
                self.assertTrue((await h.ask(prompt, session))["local"])
            calls.assert_not_called()
            result=await h.ask("When is the next Lions game?",session)
            self.assertIn("couldn't verify",result["answer"])
            self.assertEqual(calls.call_count,1)
