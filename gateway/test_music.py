"""Fictional Music Assistant contract. The fixture cannot contact a player."""

import asyncio
import secrets
import time
import unittest
from unittest.mock import patch

from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer

from music import matches, request_terms
from pairing import Access
from service import app_for
from test_gateway import Fixture


PLAYER = "media_player.example"


class Music(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.cfg = dict(
            timezone="UTC", home="https://example.invalid", native_clients={},
            card=dict(weather="weather.sample", controls=True, stereo_player=PLAYER)
        )
        self.home = Fixture(self.cfg)
        self.home.ingest({
            "weather.sample": dict(s="cloudy", a={"temperature": 18}, lc=time.time()),
            PLAYER: dict(s="idle", a={"friendly_name": "Stereo pair"}, lc=time.time()),
        })
        self.home.devices[PLAYER] = dict(
            stereo=True, kind="media_player", platform="music_assistant", music_entry="demo"
        )
        self.db = Access(":memory:")
        self.http = TestClient(TestServer(app_for(self.home, self.db, self.cfg)))
        await self.http.start_server()
        self.headers, self.device = await self.register()
        self.events = []
        self.failure = False
        test = self

        class Fake:
            def post(self, url, *, json, **options):
                test.assertFalse(options["allow_redirects"])
                test.events.append((url.rsplit("/", 1)[-1], json))
                self.status = 200
                self.params = json
                return self

            async def __aenter__(self):
                if test.failure:
                    raise asyncio.TimeoutError()
                return self

            async def __aexit__(self, *args):
                pass

            async def json(self):
                kind = self.params["media_type"][0]
                item = dict(name="Example", media_type=kind, uri=f"spotify://{kind}/abc",
                            artists=[{"name": "Sample artist"}])
                return {"service_response": {kind+"s": [item]}}

        self.home.client = Fake()
        clock = patch("music.notice_time", return_value=True)
        self.daytime = clock.start()
        self.addCleanup(clock.stop)

    async def register(self, *, enabled=True):
        device, code = self.db.invite("household", str(secrets.randbelow(900000)+100000))
        ticket = await self.http.post("/v1/pair", json=dict(code=code))
        token = (await ticket.json())["token"]
        headers = {"Authorization": "Bearer "+token}
        self.cfg["native_clients"][device] = dict(
            address="127.0.0.1", controls=True, wall=True, music_requests=enabled
        )
        response = await self.http.post("/v1/unlock", headers=headers, json={"wall": True})
        self.assertEqual(response.status, 200)
        self.assertEqual((await response.json())["music"]["requests"], enabled)
        return headers, device

    async def asyncTearDown(self):
        await self.http.close()

    async def post(self, page, data, headers=None):
        return await self.http.post("/v1/music/"+page, json=data, headers=headers or self.headers)

    async def search(self, query="Play Example by Sample artist"):
        reply = await self.post("search", dict(query=query, kind="track"))
        self.assertEqual(reply.status, 200)
        result = await reply.json()
        self.assertNotIn("://", str(result))
        self.assertNotIn(PLAYER, str(result))
        return result["results"][0]["choice"]

    async def test_search_is_read_only_and_play_targets_only_group(self):
        ref = await self.search()
        self.assertEqual(self.events, [("search?return_response", dict(
            name="Example", artist="Sample artist", config_entry_id="demo",
            media_type=["track"], limit=12, library_only=False
        ))])
        op = dict(choice=ref, action="now")
        self.assertEqual((await self.post("select", dict(op, entity_id="other"))).status, 400)
        self.assertEqual((await self.post("select", dict(op, action="replace"))).status, 400)
        self.assertEqual((await self.post("select", dict(op, choice="spotify://track/abc"))).status, 409)
        self.assertEqual(len(self.events), 1)
        responses = await asyncio.gather(self.post("select", op), self.post("select", op))
        self.assertEqual(sorted(r.status for r in responses), [200, 409])
        self.assertEqual(self.events[1:], [("play_media", dict(
            entity_id=PLAYER, media_type="track", media_id="spotify://track/abc", enqueue="play"
        ))])

    async def test_by_in_title_falls_back_to_whole_title(self):
        full = [((), "library://track/36", {"title":"Stand by Me", "detail":"Library"})]
        with patch("music.search", side_effect=[[],full]) as lookup:
            await self.search("Stand by Me")
            self.assertEqual(lookup.call_args.args[-2:], ("Stand by Me", None))

    async def test_playlist_add_and_timeout_no_retry(self):
        ref = await self.search("Play my Example playlist.")
        self.assertEqual(self.events[0][1]["media_type"], ["playlist"])
        op = dict(choice=ref, action="queue")
        self.failure = True
        result = await self.post("select", op)
        self.assertEqual(await result.json(), {"status": "uncertain"})
        self.assertEqual((await self.post("select", op)).status, 409)
        self.assertEqual(self.events[1:], [("play_media", dict(
            entity_id=PLAYER, media_type="playlist", media_id="spotify://playlist/abc", enqueue="add"
        ))])

    async def test_owner_opt_in_session_isolation_revocation_and_quiet_hours(self):
        other, _ = await self.register(enabled=False)
        req = dict(kind="playlist", query="Example")
        self.assertEqual((await self.post("search", req, other)).status, 403)
        ref = await self.search()
        op = dict(choice=ref, action="now")
        another, _ = await self.register()
        self.assertEqual((await self.post("select", op, another)).status, 409)
        self.daytime.return_value = False
        self.assertEqual(await (await self.post("select", op)).json(), {"status":"quiet"})
        self.assertEqual(await (await self.post("select", dict(op,action="queue"))).json(),
                         {"status":"quiet"})
        self.cfg["native_clients"][self.device]["music_requests"] = False
        self.assertEqual((await self.post("select", op)).status, 403)
        self.assertEqual(len(self.events), 1)

    async def test_expiry_new_search_and_changed_group(self):
        old = await self.search()
        new = await self.search()
        self.assertEqual((await self.post("select", dict(choice=old, action="now"))).status, 409)
        self.home.devices[PLAYER]["music_entry"] = "different"
        self.assertEqual((await self.post("select", dict(choice=new, action="now"))).status, 409)
        with patch("music.TTL", -1):
            expired = await self.search()
        self.assertEqual((await self.post("select", dict(choice=expired, action="queue"))).status, 409)
        self.assertTrue(all(name.startswith("search") for name, _ in self.events))

    def test_media_filters_and_request_parsing(self):
        self.assertEqual(request_terms("Play my Example playlist.", "track"), ("playlist","Example",None))
        self.assertEqual(request_terms("play the song A by B", "playlist"), ("track","A","B"))
        for q in ["", "https://example.org", "play", "a"*161]:
            with self.assertRaises(web.HTTPBadRequest):
                request_terms(q, "track")
        items = [dict(name="Example",uri=uri,media_type="track") for uri in [
            "spotify://track/one", "spotify://track/one", "spotify://playlist/abc",
            "https://example.org", "other://track/123", "library://track/7"
        ]]
        items.append(dict(name="Example",uri="spotify://track/abc",media_type="radio"))
        found = matches(items, "track", "Example")
        self.assertEqual([x[1] for x in found], ["library://track/7","spotify://track/one"])
