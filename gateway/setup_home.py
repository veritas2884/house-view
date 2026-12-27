"""First run on the household's own computer, in a private copy of the gateway."""

import asyncio
import getpass
import ipaddress
import json
import os
from pathlib import Path
import re
import sys
from urllib.parse import urlsplit
from zoneinfo import ZoneInfo

import yaml
from home import Home
from pairing import BASE


def local(addr):
    ip = ipaddress.IPv4Address(addr)
    if not any(
        ip in ipaddress.ip_network(net)
        for net in ("192.168.0.0/16", "172.16.0.0/12", "10.0.0.0/8", "127.0.0.0/8")
    ):
        raise ValueError()
    return str(ip)


def make_settings(addr, origin, timezone, card, dashboard):
    url = urlsplit(origin)
    if (
        url.scheme not in ("http", "https")
        or url.path not in ("", "/")
        or url.username
        or url.password
        or url.fragment
        or url.query
        or not url.hostname
    ):
        raise ValueError()
    local(url.hostname)
    if url.port is not None and url.port < 1:
        raise ValueError()
    ZoneInfo(timezone)
    if dashboard and not re.fullmatch(r"/[a-zA-Z0-9_/-]+", dashboard):
        raise ValueError()
    if card.get("type") != "custom:house-view" or not card.get(
        "weather", ""
    ).startswith("weather."):
        raise ValueError()
    if len(card.get("floors", [])) > 6 or len(card.get("surfaces", [])) > 32:
        raise ValueError()
    selected = {
        k: v
        for k, v in card.items()
        if k
        in """
        title photo day_photo facing surfaces weather first second first_humidity second_humidity
        first_label second_label vehicle vehicle_label vehicle_photo cable charge_limit charge_power charging health
        server_label future_host controls assistant floors motion""".split()
    }
    return dict(
        bind=local(addr),
        port=18473,
        home=origin.rstrip("/"),
        timezone=timezone,
        card=selected,
        dashboard=dashboard,
        incoming=False,
    )


async def check(settings, token):
    home = Home(settings)
    home.local_credential = token
    task = asyncio.create_task(home.listen())
    try:
        for _ in range(80):
            if task.done():
                await task
            if home.ready:
                break
            await asyncio.sleep(0.25)
        if not home.ready or settings["card"]["weather"] not in home.states:
            raise ValueError()
        model = home.model("household")
        print("Weather source found. Configured tiles:", len(model["tiles"]))
        if model["art"]:
            await home.picture("exterior")
        for index in range(len(model["floors"])):
            await home.picture("floor" + str(index))
        if settings["card"].get("assistant"):
            async with home.client.ws_connect(home.root + "/api/websocket") as sock:
                await home.pipeline(sock)
    finally:
        task.cancel()
        await asyncio.gather(task, return_exceptions=True)


def run():
    if not sys.stdin.isatty():
        raise ValueError()
    os.umask(0o077)
    settings_path = BASE / "settings.json"
    keyfile = BASE / "house.token"
    if settings_path.exists() or keyfile.exists() or (BASE / "access.sqlite").exists():
        print("This directory is already in use. Choose a new, private location.")
        return
    print(
        "Use a private folder outside any sync service. Export just the House View card from your HA editor."
    )
    file = Path(input("Card YAML file on this computer ").strip()).expanduser()
    if file.stat().st_size > 131072:
        raise ValueError()
    card = yaml.safe_load(file.read_bytes())
    settings = make_settings(
        input("Private IPv4 address of this computer ").strip(),
        input("Local HA origin using a private IP, including scheme and port ").strip(),
        input("IANA time zone for this house ").strip(),
        card,
        input("HA dashboard path starting with / or blank ").strip(),
    )
    if settings["home"].startswith("http:"):
        print(
            "The HA connection will use unencrypted HTTP on your LAN. Use HTTPS where available."
        )
    if (
        "assistant" in card
        and input(
            "Verified a local read-only voice pipeline? Type yes to include it "
        ).strip()
        != "yes"
    ):
        settings["card"].pop("assistant", None)
    token = getpass.getpass(
        "Dedicated non-admin Home Assistant token, stored only on this computer "
    )
    asyncio.run(check(settings, token))
    with keyfile.open("x") as out:
        out.write(token)
    with settings_path.open("x") as out:
        json.dump(settings, out)
    print(
        "Configuration saved. Run service.py here, then pairing.py in a second Terminal."
    )


if __name__ == "__main__":
    try:
        run()
    except Exception:
        sys.exit(
            "Setup stopped. Check the local address, card, token, media permissions and time zone."
        )
