"""Owner's pairing wizard for an isolated systemd deployment. No dependencies on the phone."""

import getpass
import hashlib
import http.client
import ipaddress
import json
import os
from pathlib import Path
import re
import ssl
import subprocess
import sys
import warnings


def manage(host, cmd, **fields):
    if not re.fullmatch("[A-Za-z0-9][a-zA-Z0-9._-]*", host):
        raise ValueError()
    result = subprocess.run(
        [
            "ssh",
            "-T",
            "-o",
            "BatchMode=yes",
            "-o",
            "StrictHostKeyChecking=yes",
            "-o",
            "ConnectTimeout=6",
            host,
            "sudo -n systemd-run --quiet --pipe --wait --collect -p DynamicUser=yes -p User=house-view "
            "-p StateDirectory=house-view -p StateDirectoryMode=0700 -p PrivateNetwork=yes "
            "-p LoadCredential=settings.json:/etc/house-view/settings.json "
            "-E HOUSE_STATE=/var/lib/house-view -E PYTHONPATH=/opt/house-view/runtime "
            "/usr/bin/python3 -B -s /opt/house-view/manage.py",
        ],
        input=json.dumps(dict(cmd=cmd, **fields)),
        text=True,
        capture_output=True,
        timeout=18,
    )
    if result.returncode:
        raise ConnectionError()
    return json.loads(result.stdout)


def check(host):
    info = manage(host, "check")
    ip = ipaddress.IPv4Address(info["address"])
    if not ip.is_private or info["stage"] != "connected":
        raise ConnectionError()
    # Directly compare the leaf from the private TLS socket against the authenticated SSH response.
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    conn = http.client.HTTPSConnection(str(ip), 18473, context=context, timeout=8)
    try:
        conn.connect()
        cert = conn.sock.getpeercert(binary_form=True)
        if hashlib.sha256(cert).hexdigest() != info["fingerprint"]:
            raise ConnectionError()
        conn.request("GET", "/v1/weather")
        if conn.getresponse().status != 401:
            raise ConnectionError()
    finally:
        conn.close()
    return info


def change_pin(host, device):
    if not sys.stdin.isatty() or not re.fullmatch("[0-9a-f]{8}", device):
        raise ValueError()
    with warnings.catch_warnings():
        warnings.simplefilter("error", getpass.GetPassWarning)
        pin = getpass.getpass("New screen PIN (6 to 12 digits): ")
        if not re.fullmatch("[0-9]{6,12}", pin) or pin != getpass.getpass(
            "Repeat new PIN: "
        ):
            raise ValueError()
    changed = manage(host, "change-pin", id=device, pin=pin)["changed"]
    if not changed:
        print("Unchanged. Check the enrolled screen and choose a different PIN.")
        return False
    print("PIN changed. The pairing is intact. Unlock with the new PIN.")
    return True


def wizard(host, cmd):
    os.umask(0o077)
    if cmd == "list":
        for device, role, paired in manage(host, "list")["screens"]:
            print(device, role, "paired" if paired else "invitation")
        return
    if cmd == "change-pin":
        change_pin(host, input("Screen ID to update ").strip())
        return
    if cmd == "revoke":
        device = input("Screen ID to revoke ").strip()
        print(
            "Revoked"
            if manage(host, "revoke", id=device)["revoked"]
            else "No matching device"
        )
        return
    info = check(host)
    print("Private service, certificate and Home Assistant connection verified.")
    if cmd == "check":
        return
    if cmd != "invite" or not sys.stdin.isatty():
        raise ValueError()
    role = input("Profile (household / display / weather) ").strip()
    if role not in ("household", "display", "weather"):
        raise ValueError()
    pin = getpass.getpass("Choose a 6–12 digit screen PIN ")
    if not re.fullmatch("[0-9]{6,12}", pin) or pin != getpass.getpass(
        "Repeat the PIN "
    ):
        raise ValueError()
    invite = manage(host, "invite", role=role, pin=pin)
    device = invite["device"]
    if not re.fullmatch("[0-9a-f]{8}", device):
        raise ValueError()
    dest = Path.home() / "Downloads" / ("House View " + device + ".housepair")
    try:
        with dest.open("x") as out:
            out.write(
                "|".join(
                    [
                        "https://" + info["address"] + ":18473",
                        info["fingerprint"],
                        invite["code"],
                    ]
                )
            )
    except OSError:
        manage(host, "revoke", id=device)
        raise
    print("The private invitation is in Downloads for device", device)
    print(
        "Open it from House View within 10 minutes. Keep your PIN separate. Delete the file after pairing."
    )


if __name__ == "__main__":
    try:
        wizard(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else "invite")
    except Exception:
        sys.exit(
            "Setup did not finish. Check the gateway, Wi-Fi, chosen profile and PIN."
        )
