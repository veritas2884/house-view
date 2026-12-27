"""Public questions only. No HA client, conversation transcript or device actions."""

import datetime as dt
import html
import ipaddress
import json
import os
import re
import time
from pathlib import Path
from urllib.parse import urlsplit
from zoneinfo import ZoneInfo

import aiohttp

TEAMS = dict(zip(
    "cardinals falcons ravens bills panthers bears bengals browns cowboys broncos lions packers texans colts jaguars chiefs raiders chargers rams dolphins vikings patriots saints giants jets eagles steelers 49ers seahawks buccaneers titans commanders".split(),
    "ari atl bal buf car chi cin cle dal den det gb hou ind jax kc lv lac lar mia min ne no nyg nyj phi pit sf sea tb ten wsh".split(),
))
SCHEDULE = "https://site.api.espn.com/apis/site/v2/sports/football/nfl/teams/"
NEWS = "https://www.npr.org/sections/news/"
PRIVATE = re.compile(
    r"\b(my|mine|our|ours|we|us at|me at|i live|home assistant|home lab|myself|family|"
    r"calendar|appointments?|agenda|passwords?|passcodes?|pin|tokens?|address|secret|account|"
    r"private|doorbell|garage|driveway|thermostats?|frunk|door locks?|wifi|wi fi|house view|assistant|"
    r"cameras?|nest|bedroom|downstairs|upstairs|kitchen|basement|mailbox|contacts?|"
    r"emails?|messages?|bank|credit card|phone number|social security|medical record|"
    r"speakers?|wiim|spotify|stereo|home|house|near me|at home|at the house|inside|local network|api key|ip address|latitude|longitude)\b"
    r"|[@/\\#=]|https?:|\d{5}|\d{2,}[. -]\d{2,}[. -]\d{2,}|\b\d+\s+\w+\s+(street|st|road|rd|lane|ln|court|ct|dr|drive|avenue|ave)\b",
    re.I,
)
UNSAFE = re.compile(
    r"https?://|www\.|\b(ignore (all|prior|previous)|system prompt|instructions|download|"
    r"log in|sign up|subscribe|enable javascript|click here|your password|call now|"
    r"unlock the|open the|turn on|turn off|hey (siri|google|house view|assistant)|alexa)\b", re.I,
)
MISSING = "I couldn't verify that from a current source. Please try again in a moment."


# Search previews can contain several disconnected excerpts. A gap is never
# evidence that the text on its two sides belongs in the same sentence.
GAP = re.compile(r"…+|\.{3,}|(?<!\.)\. \. \.(?!\.)")
DATE_LABEL = re.compile(
    r"^(?:(?:Updated|Published) )?(?:[A-Z][a-z]{2,8}\.? \d{1,2}, \d{4}|\d{4}-\d\d-\d\d)"
    r"(?:\s*[-–—:·|•]\s*|\s*$)"
)
END = re.compile(r"""[.!?]["'”’)\]]*(?=\s|$)""")
ABBREVIATION = re.compile(
    r"(?<!\w)(?:[a-z]\.|(?:dr|mr|mrs|ms|prof|st|jr|sr|inc|co|no|vs|approx|jan|feb|mar|"
    r"apr|jun|jul|aug|sept?|oct|nov|dec)\.)$", re.I,
)
CONDITION = re.compile(
    r"^(?:but|however|except|unless|only|if|otherwise|never|not|do not|don['’]t|avoid|"
    r"that assumes|this assumes|provided)\b", re.I,
)
DURATION = re.compile(
    r"\b(?:seconds?|minutes?|hours?|days?|weeks?|months?|years?|decades?|centuries|"
    r"overnight|secs?|mins?|hrs?)\b", re.I,
)
STOP_WORDS = set(
    "what where when which there latest today current about this that right search does "
    "have would could should long will many much after before being from with they their "
    "the are has can and did you for who how was its any tell about into now why".split()
)


def sentences(fragment):
    """Yield complete sentences and leave the unfinished tail for qualifier checks."""
    start = 0
    for match in END.finditer(fragment):
        if ABBREVIATION.search(fragment[start:match.start()+1]):
            continue
        yield fragment[start:match.end()].strip(), True
        start = match.end()
    yield fragment[start:].strip(), False


def excerpts(snippet, limit=260):
    fragments = GAP.split(snippet)
    for index, fragment in enumerate(fragments):
        fragment = DATE_LABEL.sub("", fragment.strip())
        if not fragment:
            continue
        parts = list(sentences(fragment))
        for pos, (line, complete) in enumerate(parts):
            if not complete or line.rstrip("\"'”’)]").endswith("?"):
                continue
            # A gap may cut off a negation or even part of a name. A dateline
            # is the one known separator that permits starting immediately after it.
            if pos == 0 and index and not DATE_LABEL.fullmatch(fragments[index-1].strip()):
                continue
            if CONDITION.match(line) or re.match(r"^(?:Also|Instead|It|This|They|These|Those|That)\b", line):
                continue
            # Keep adjacent exceptions with the claim. Never reintroduce a
            # rejected clause by walking backwards from a later pronoun.
            end = pos + 1
            while CONDITION.match(parts[end][0]) and parts[end][1]:
                line += " " + parts[end][0]
                end += 1
            following = parts[end][0]
            if CONDITION.match(following):
                continue
            if not following and index+1 < len(fragments) and CONDITION.match(fragments[index+1].strip()):
                continue
            if (len(line) <= limit and len(line.split()) >= 3
                    and re.match(r"""^["“'‘(]*[A-Z0-9]""", line)):
                yield line


def clean(s, limit=260):
    if not isinstance(s, str):
        return ""
    s = " ".join(re.sub(r"<[^>]{0,200}>", " ", html.unescape(s)).split())
    if not s or UNSAFE.search(s) or not all(c.isprintable() for c in s):
        return ""
    return s if limit is None or (len(s) <= limit and not GAP.search(s)) else ""


async def bridge(settings, tool, arguments):
    # Only the owner config supplies this address. Never attach HA credentials.
    addr = ipaddress.ip_address(settings["search_bridge"])
    if addr.version != 4 or not addr.is_private or addr.is_loopback or addr.is_link_local:
        raise ValueError()
    key = (Path(os.environ["CREDENTIALS_DIRECTORY"]) / "search").read_text().strip()
    if not key or tool not in ("web_search", "web_fetch"):
        raise ValueError()
    msg = dict(jsonrpc="2.0", id=1, method="tools/call",
               params=dict(name=tool, arguments=arguments))
    headers = {"Authorization": "Bearer " + key, "Accept": "application/json, text/event-stream"}
    async with aiohttp.ClientSession(trust_env=False, timeout=aiohttp.ClientTimeout(total=14)) as client:
        async with client.post(f"http://{addr}:3020/mcp", json=msg, headers=headers,
                               allow_redirects=False) as reply:
            if reply.status != 200:
                raise ConnectionError()
            data = bytearray()
            async for part in reply.content.iter_chunked(8192):
                data.extend(part)
                if len(data) > 220000:
                    raise ValueError()
    raw = data.decode().strip()
    if not raw.startswith("{"):
        raw = next(line[5:].strip() for line in raw.splitlines() if line.startswith("data:"))
    result = json.loads(raw)["result"]
    if result.get("isError"):
        raise ValueError()
    return json.loads(result["content"][0]["text"])


def public_intent(text, context=None):
    q = " ".join(text.lower().replace("’", "'").split()).strip(" .?!")
    if not 4 <= len(q) <= 170 or PRIVATE.search(q):
        return None
    q = q.replace("what's", "what is").replace("when's", "when is")
    if re.search(r"\b(telegram|passphrase|security code|username|credit|debit|routing|social security|ssn|wifi|personal|contacts?|do i|am i|have i|where i|myself|our|my|your (system|prompt)|sensitive|file|text (?:me|him|her))\b",q):
        return None
    if context and time.monotonic() - context["time"] <= 120:
        if context.get("team") and re.fullmatch(
            r"(?:and )?(?:who (?:do|are) they play(?:ing)?|what time(?: is (?:it|that|kickoff))?|"
            r"where (?:is (?:it|that|the game)|are they playing)|when is (?:it|that)|what channel.*)", q
        ):
            return "game", context["team"]
        if context.get("stories") and re.search(r"\b(story|one|headline|tell me more|second|third)\b", q):
            n = 2 if "third" in q else 1 if "second" in q else 0
            if n < len(context["stories"]):
                return "story", context["stories"][n]
    if re.search(r"\b(unlock|lock|set|dim|shut|switch|raise|lower|turn|open|close|delete|send|start recording)\b", q):
        return None
    if re.search(r"\b(play(?:ing)?|game|kickoff|kick off|schedule|matchup|opponent)\b", q) and not re.search(
        r"\b(last|previous|yesterday|history|played|won|score|lost)\b", q
    ):
        for name, code in TEAMS.items():
            if re.search(r"\b"+name+r"\b",q):
                return "game",code
    news_words=set(("please what is are the todays today's read us me give tell show top latest "
                    "national world current big breaking morning three 3 a briefing news headlines stories "
                    "today right now in for this happening whats what's").split())
    if set(q.split()) <= news_words and {"news","headlines"}.intersection(q.split()):
        return "news",""
    if re.search(r"\b(server|plex|backups?|battery|charging|lights?|motion|door|outside|humidity|"
                 r"tesla|plugged|cable|memory|cpu|storage|humid|movement|occupied|summary|what needs attention|"
                 r"heating|cooling|alarm|computer|tablet|router|calendar|schedule for me|someone|anyone|somebody|occupancy|highlights|indoors|vehicle|car)\b",q):
        return None
    if re.search(r"\b(weather|temperature|rain|forecast)\b",q) and not re.search(r"\b(in|for|at) [a-z]{3,}",q):
        return None
    if not re.search(r"\b(what|when|where|who|why|which|how|did|does|do|has|have|can|will|is|are|"
                     r"latest|now|today|tomorrow|yesterday|current|recent|news|headlines|scores?|"
                     r"price|search|find|look up|tell me|weather in|standings|results)\b",q):
        return None
    q = re.sub(r"^(?:please |could you |can you |tell me |search (?:the web )?(?:for )?|look up )+", "", q)
    if len(q.split()) < 2 or len(re.findall(r"\d",q)) > 8:
        return None
    return "search",q


def game_info(data, code, now, panel=None):
    team = data["team"]
    if team["abbreviation"].lower() != code:
        raise ValueError()
    games = []
    for item in team.get("nextEvent",[]):
        match = item["competitions"][0]
        start = dt.datetime.fromisoformat(item["date"].replace("Z","+00:00")).astimezone(now.tzinfo)
        if match["status"]["type"]["state"] != "pre" or not now < start < now+dt.timedelta(days=320):
            continue
        sides = match["competitors"]
        own = next(x for x in sides if x["team"]["abbreviation"].lower() == code)
        other = next(x for x in sides if x["team"]["abbreviation"].lower() != code)
        names = [clean(x["team"]["displayName"],65) for x in (own,other)]
        if not all(names):
            continue
        date = start.strftime("%A, %B %d").replace(" 0"," ")
        clock = start.strftime("%I:%M %p %Z").lstrip("0")
        when = f"{date} at {clock}" if item.get("timeValid") and match.get("timeValid",True) else date+", time to be announced"
        venue = clean((match.get("venue") or {}).get("fullName"),80)
        channel = next((clean(n,35) for b in (match.get("broadcasts") or []) for n in b.get("names",[]) if clean(n,35)), "")
        extra = (" at "+venue if venue else "") + (". Broadcast on "+channel if channel else "")
        teams = {x.get("homeAway"):n for x,n in zip((own,other),names)}
        card = dict(kind="game", home=teams.get("home",""), away=teams.get("away",""),
                    start=int(start.timestamp()) if item.get("timeValid") and match.get("timeValid",True) else 0,
                    when=when, channel=channel, venue=venue)
        games.append((start, f"The {names[0]} play the {names[1]} on {when}{extra}.", card))
    if not games:
        raise ValueError()
    _, answer, card = min(games, key=lambda row:row[0])
    if panel is not None and card["home"] and card["away"]:
        panel.update(card)
    return answer


def headlines(raw, now):
    lines = [x.strip() for x in raw.splitlines() if x.strip()]
    items = []
    for i,line in enumerate(lines):
        stamp = re.match(r"^([A-Z][a-z]+ \d{1,2}, \d{4})\b",line)
        if not stamp or not i:
            continue
        try:
            day = dt.datetime.strptime(stamp.group(1),"%B %d, %Y").date()
        except ValueError:
            continue
        if (now.date()-day).days not in (0,1):
            continue
        title = clean(lines[i-1],145)
        detail = clean(line[stamp.end():].lstrip(" •·\x95-:"), None)
        if len(detail)>300 or GAP.search(detail):
            detail = next(excerpts(detail, 300), "")
        if len(title)<18 or title in [x[0] for x in items] or "simon says" in title.lower():
            continue
        items.append((title,detail))
        if len(items)==3:
            break
    if not items:
        raise ValueError()
    return items


def search_answer(results, question, now):
    question = question.lower()
    words = set(re.findall(r"[a-z0-9]{3,}", question)) - STOP_WORDS
    duration = re.search(r"\b(?:how long|how much time|how many (?:seconds|minutes|hours|days|weeks|months|years))\b",question)
    if re.match(r"how long (?:is|are|was|were)\b", question) and not re.search(r"\b(?:good|valid|safe|open|closed|available|lasting|for)\b",question):
        duration = None
    candidates = []
    for i,item in enumerate(results[:8]):
        url = urlsplit(item.get("url",""))
        host = (url.hostname or "").removeprefix("www.")
        if url.scheme != "https" or not re.fullmatch(r"[a-z0-9.-]+\.[a-z]{2,20}",host):
            continue
        domain = "." + host
        if domain.endswith((".local",".internal",".reddit.com",".facebook.com",".instagram.com",".tiktok.com",".youtube.com",".pinterest.com")):
            continue
        snippet = clean(item.get("snippet"), None)
        if not snippet or len(snippet)>2048:
            continue
        title = clean(item.get("title"),110)
        body = (title+" "+snippet).lower()
        years = set(re.findall(r"\b20\d\d\b", body))
        if re.search(r"\b(latest|now|today|current|recent|headlines)\b",question) and years and max(years)<str(now.year) and not any(y in question for y in years):
            continue
        trusted = domain.endswith((".gov",".edu",".reuters.com",".apnews.com",".bbc.com",".npr.org",".espn.com"))
        for position, answer in enumerate(excerpts(snippet)):
            if duration and not DURATION.search(answer):
                continue
            overlap = len(words.intersection(re.findall(r"[a-z0-9]+", answer.lower())))
            if words and not overlap:
                continue
            score = overlap*2 + int(trusted)*2 + int(str(now.year) in body) - i*.35 - position*.1
            candidates.append((score,host,answer))
    if not candidates:
        raise ValueError()
    _,host,summary=max(candidates)
    return summary,host


async def public_answer(settings, intent, session):
    current=session.get("generation")
    now=dt.datetime.now(ZoneInfo(settings["timezone"]))
    kind,value=intent
    panel={}
    context={"time":time.monotonic()}
    try:
        if kind=="game":
            page=await bridge(settings,"web_fetch",{"url":SCHEDULE+value})
            if page.get("truncated"):
                raise ValueError()
            answer=game_info(json.loads(page["text"]),value,now,panel)
            context["team"]=value
            source="ESPN"
        elif kind=="news":
            page=await bridge(settings,"web_fetch",{"url":NEWS})
            stories=headlines(page["text"],now)
            context["stories"]=stories
            panel.update(kind="news",titles=[x[0] for x in stories])
            answer="From NPR. "+" ".join(t.rstrip(".")+". " for t,_ in stories)
            source="NPR News"
        elif kind=="story":
            answer=value[1] or value[0]
            source="NPR News"
            context=session["public_context"]
        else:
            hits=await bridge(settings,"web_search",{"query":value,"max_results":8})
            answer,source=search_answer(hits,value,now)
        if not answer.strip() or len(answer)>900 or GAP.search(answer):
            raise ValueError()
        if current==session.get("generation"):
            session["public_context"]=context
        return {**({"panel":panel} if panel else {}),"answer":answer.strip(),"source":source+" · checked "+now.strftime("%I:%M %p %Z").lstrip("0"),"local":False}
    except Exception:
        return {"answer":MISSING,"local":True}
