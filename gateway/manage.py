"""Run through the local service manager. JSON on a private pipe, never on a terminal."""

import json
import os
import sys
from pathlib import Path

from pairing import BASE, Access, certificate


def run():
    if sys.stdin.isatty() or sys.stdout.isatty() or os.geteuid() == 0:
        return 1
    os.umask(0o077)
    cfg = json.loads(
        (Path(os.environ["CREDENTIALS_DIRECTORY"]) / "settings.json").read_bytes()
    )
    request = json.loads(sys.stdin.buffer.read(2048))
    cmd = request["cmd"]
    db = Access(BASE / "access.sqlite")
    if cmd == "check":
        result = {
            "address": cfg["bind"],
            "fingerprint": certificate(BASE, cfg["bind"]),
            "incoming": cfg.get("incoming") is True,
            "agent": cfg.get("agent_enabled") is True,
            "stage": (BASE / "state.txt").read_text().split()[0],
        }
    elif cmd == "list":
        result = {
            "screens": [
                list(row)
                for row in db.db.execute(
                    "SELECT id,role,token IS NOT NULL FROM devices"
                )
            ]
        }
    elif cmd == "change-pin":
        result = {"changed": db.change_pin(request["id"], request["pin"])}
    elif cmd == "revoke":
        result = {"revoked": db.revoke(request["id"])}
    elif cmd == "invite":
        device, code = db.invite(request["role"], request["pin"])
        result = {"device": device, "code": code}
    else:
        return 2
    sys.stdout.write(json.dumps(result))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(run())
    except Exception:
        sys.exit(3)
