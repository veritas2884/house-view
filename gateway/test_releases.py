import datetime as dt
import time
import unittest
from unittest.mock import patch

from answers import wall_answer
from home import Home
from jukebox import projection
import test_music
from public_info import game_info


def sample():
    q=dict(items=5, current_index=0, index_in_buffer=1, last_locked_index=1)
    items=[dict(queue_item_id="id"+str(i),name="Example",added_by_autoplay=i==4) for i in range(5)]
    return q,items


class Panels(unittest.IsolatedAsyncioTestCase):
    def test_queue_boundaries(self):
        q,items=sample()
        value,refs=projection(q,items,0)
        self.assertNotIn("id0",str(value))
        self.assertEqual([x["movable"] for x in value["rows"]],[False,False,True,True,False])
        self.assertTrue(value["rows"][4]["auto"])
        for pos in [None,True,-1]:
            view,_=projection(dict(q,current_index=pos),items,0)
            self.assertFalse(any(row["movable"] for row in view["rows"]))
        items[2:4]=items[3:1:-1]
        self.assertNotEqual(value["revision"],projection(q,items,0)[0]["revision"])
        with self.assertRaises(ValueError):
            projection(q,[items[0]]*2,0)

    async def test_cards_never_issue_commands(self):
        h=Home(dict(home="https://example.invalid",card={},timezone="UTC"))
        h.ready=True
        s=dict(wall=True,world=True,controls=True,music_requests=True)
        for q,kind in [("What is the temperature upstairs?","climate"),("Server CPU","server"),
                       ("Is the car charging?","car"),("Play soft music","music"),
                       ("What's the weather?","weather")]:
            panel=(await h.ask(q,s))["panel"]
            self.assertEqual(panel["kind"],kind)
            self.assertFalse({"action","url","service"}.intersection(panel))
        self.assertNotIn("panel",await h.ask("What happened last night?",s))
        self.assertNotIn("panel",await h.ask("Server CPU",{}))

    def test_game_binds_competitors_and_time(self):
        sides=[{"homeAway":loc,"team":{"displayName":name,"abbreviation":name[:3]}}
               for name,loc in (("West","away"),("East","home"))]
        event=dict(date="2030-01-04T17:00:00Z",timeValid=True,
                   competitions=[dict(status={"type":{"state":"pre"}},competitors=sides)])
        card={}
        game_info({"team":dict(abbreviation="Wes",nextEvent=[event])},"wes",
                  dt.datetime(2030,1,1,tzinfo=dt.timezone.utc),card)
        self.assertEqual(card["home"],"East")
        self.assertGreater(card["start"],0)


class Moves(unittest.IsolatedAsyncioTestCase):
    asyncSetUp=test_music.Music.asyncSetUp
    asyncTearDown=test_music.Music.asyncTearDown
    register=test_music.Music.register
    post=test_music.Music.post

    async def test_order(self):
        q,items=sample()
        issued=[]
        class Fake:
            def __init__(self,home):pass
            async def page(self,offset):return projection(q,items,0)
            async def call(self,command,queue_item_id,pos_shift):
                issued.append(command)
                index=next(i for i,it in enumerate(items) if it["queue_item_id"]==queue_item_id)
                items.insert(index+pos_shift,items.pop(index))
        from aiohttp.test_utils import TestClient,TestServer
        from service import app_for
        await self.http.close()
        self.db=test_music.Access(":memory:")
        self.cfg["music_queue"]=True
        with patch("jukebox.Queue",Fake):
            self.http=TestClient(TestServer(app_for(self.home,self.db,self.cfg)))
            await self.http.start_server()
        self.headers,_=await self.register()
        async def request(a,b,edit=False):
            page=await (await self.post("queue",dict(start=-1))).json()
            body={"revision":page["revision"],"from":a,"to":b}
            if edit:items[2]["queue_item_id"]="changed"
            return (await self.post("move",body)).status
        with patch("jukebox.notice_time",return_value=True):
            self.assertEqual(await request(1,2),409)
            self.assertEqual(await request(2,4),409)
            self.assertEqual(await request(2,3,True),409)
            self.assertEqual(await request(2,3),200)
        with patch("jukebox.notice_time",return_value=False):
            self.assertEqual(await request(3,2),403)
        self.assertEqual(issued,["player_queues/move_item"])


class Leave(unittest.IsolatedAsyncioTestCase):
    asyncSetUp = test_music.Music.asyncSetUp
    asyncTearDown = test_music.Music.asyncTearDown
    register = test_music.Music.register

    def test_expiry_and_interruption(self):
        from family import door_report, eligible
        now = time.time()
        for offset, expected in ((0,True),(300,False),(-100,False)):
            stamp = dt.datetime.fromtimestamp(now-offset,dt.timezone.utc).isoformat()
            self.assertEqual(door_report(dict(state="locked", last_updated=stamp))["fresh"],expected)
        self.assertFalse(door_report({})["fresh"])
        version = ("door","v1")
        pending = ("nonce",time.monotonic()-2,version,0)
        self.assertTrue(eligible(pending,version,dict(interrupt=0)))
        self.assertFalse(eligible(pending,version,dict(interrupt=1)))
        self.assertFalse(eligible(pending,("door","v2"),dict(interrupt=0)))
        self.assertFalse(eligible(("n",time.monotonic()-11,version,0),version,dict(interrupt=0)))

    async def test_lock_only(self):
        from unittest.mock import AsyncMock
        import asyncio
        url = "/v1/family/"
        self.assertEqual((await self.http.get(url+"departure")).status,401)
        key = "lock.test"
        self.home.cfg["departure"] = dict(door=key)
        self.home.devices[key] = dict(departure=True,services={"lock"})
        self.home.matches_door = AsyncMock(return_value=True)
        def state(name="unlocked"):
            return dict(state=name,last_updated=dt.datetime.now(dt.timezone.utc).isoformat())
        async def submit(route,body):
            return await self.http.post(url+route,headers=self.headers,json=body)
        with patch("family.read",return_value=state()) as read:
            self.assertEqual((await submit("prepare",{"entity_id":key})).status,409)
            ticket = await (await submit("prepare",{})).json()
            self.assertIn("ticket",ticket)
            self.assertEqual((await submit("lock",ticket)).status,409)
            self.assertEqual((await submit("lock",ticket)).status,409)
            ticket = await (await submit("prepare",{})).json()
            await asyncio.sleep(1.04)
            read.return_value = state()
            self.assertEqual((await submit("lock",ticket)).status,409)
            self.assertFalse(self.events)
            ticket = await (await submit("prepare",{})).json()
            await asyncio.sleep(1.04)
            read.side_effect = [read.return_value,state("locked")]
            result = await submit("lock",ticket)
            self.assertEqual(await result.json(),dict(verified=True))
            self.assertEqual(self.events,[("lock",dict(entity_id=key))])
            self.cfg["native_clients"][self.device]["wall"] = False
            self.assertEqual((await submit("prepare",{})).status,403)


class Scene(unittest.IsolatedAsyncioTestCase):
    asyncSetUp = test_music.Music.asyncSetUp
    asyncTearDown = test_music.Music.asyncTearDown
    register = test_music.Music.register

    async def test_private_model(self):
        url = "/v1/family/model"
        self.assertEqual((await self.http.get(url)).status,401)
        self.assertEqual((await self.http.get(url,headers=self.headers)).status,403)
        live = "/v1/family/readings"
        self.assertEqual((await self.http.get(live,headers=self.headers)).status,403)
        self.cfg["native_clients"][self.device]["model"] = True
        await self.http.post("/v1/unlock",headers=self.headers,json=dict(wall=True))
        with patch("service.geometry",return_value={"levels":[]}):
            self.assertEqual((await self.http.get(live,headers=self.headers)).status,200)
            response = await self.http.get(url,headers=self.headers)
            self.assertEqual(response.status,200)
            self.assertEqual(response.headers["Cache-Control"],"no-store")
            self.cfg["native_clients"][self.device]["model"] = False
            self.assertEqual((await self.http.get(url,headers=self.headers)).status,403)

    def test_tracker_projection(self):
        from scene import signals
        key = "device_tracker.test"
        self.home.cfg["departure"] = dict(car_home=key)
        def value(state, age=0):
            self.home.ingest({key:dict(s=state, a=dict(latitude=39,longitude=40), lc=time.time()-age)})
            projection = signals(self.home,{})
            self.assertNotIn("latitude",str(projection))
            self.assertNotIn("longitude",str(projection))
            self.assertNotIn(key,str(projection))
            return projection["car"]
        self.assertEqual(value("home"),"home")
        self.assertEqual(value("not_home"),"away")
        self.assertEqual(value("home",1900),"unknown")
        self.assertEqual(value("somewhere"),"unknown")
