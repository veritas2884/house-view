"""Temporary fictional household. Nothing persists, including test enrollment."""

import asyncio
import os
from pathlib import Path
import secrets
import ssl
import sys
import tempfile
import time

from aiohttp import web

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "gateway"))
from pairing import Access, certificate
from service import app_for
from test_gateway import Fixture


async def run(folder):
    address = "127.0.0.1"
    fp = certificate(folder, address)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(folder / "server.pem", folder / "server.key")
    cfg = dict(
        home="https://example.invalid",
        timezone="UTC",
        incoming=False,
        card=dict(
            title="Birch Cottage",
            weather="weather.garden",
            first="climate.kitchen",
            photo="front.png",
            surfaces=[
                dict(kind="roof", points=[[0, 20], [100, 20], [100, 40], [0, 40]])
            ],
        ),
    )
    home = Fixture(cfg)
    db = Access(":memory:")
    home.ingest(
        {
            "weather.garden": dict(
                s="snowy", lc=time.time(), a=dict(temperature=-2, temperature_unit="°C")
            ),
            "climate.kitchen": dict(
                s="heat", a=dict(current_temperature=19, temperature=20)
            ),
        }
    )
    runner = web.AppRunner(app_for(home, db, cfg), access_log=None)
    await runner.setup()
    try:
        await web.TCPSite(runner, address, 18473, ssl_context=ctx).start()
        pin = str(secrets.randbelow(900000) + 100000)
        _, code = db.invite("display", pin)
        ticket = "|".join(["https://" + address + ":18473", fp, code])
        proc = await asyncio.create_subprocess_exec(
            sys.argv[1],
            stdin=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.DEVNULL,
        )
        await asyncio.wait_for(
            proc.communicate((ticket + "\n" + pin + "\n").encode()), 200
        )
        return proc.returncode
    finally:
        await runner.cleanup()


if __name__ == "__main__":
    os.umask(0o077)
    with tempfile.TemporaryDirectory() as temp:
        sys.exit(asyncio.run(run(Path(temp))))
