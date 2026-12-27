"""Local-only enrollment. Device and invitation secrets never go into a URL or log."""

import datetime as dt
import getpass
import hashlib
import hmac
import ipaddress
import json
import os
from pathlib import Path
import secrets
import sqlite3
import sys
import time

BASE = Path(os.environ.get("HOUSE_STATE") or Path(__file__).resolve().parent)
ROLES = {
    "weather": frozenset(),
    "display": frozenset({"first", "second", "exterior"}),
    "household": frozenset(
        {
            "first",
            "second",
            "exterior",
            "vehicle",
            "system",
            "floors",
            "ask",
            "controls",
        }
    ),
}


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def verifier(pin, salt):
    return hashlib.scrypt(pin.encode(), salt=salt, n=2**14, r=8, p=1, dklen=32)


class Access:
    def __init__(self, path):
        self.db = sqlite3.connect(path, timeout=5)
        self.db.row_factory = sqlite3.Row
        self.db.execute("""CREATE TABLE IF NOT EXISTS devices (
            id TEXT PRIMARY KEY, role TEXT NOT NULL, invitation TEXT UNIQUE,
            expires REAL, token TEXT UNIQUE, salt BLOB, pin BLOB,
            failures INTEGER DEFAULT 0, paused REAL DEFAULT 0)""")

    def invite(self, role, pin):
        if (
            role not in ROLES
            or not pin.isascii()
            or not pin.isdigit()
            or not 6 <= len(pin) <= 12
        ):
            raise ValueError("Use a profile and a PIN of 6 to 12 digits.")
        code, device_id, salt = (
            secrets.token_urlsafe(24),
            secrets.token_hex(4),
            secrets.token_bytes(16),
        )
        with self.db:
            self.db.execute(
                "DELETE FROM devices WHERE token IS NULL AND expires < ?",
                (time.time(),),
            )
            self.db.execute(
                "INSERT INTO devices(id,role,invitation,expires,salt,pin) VALUES(?,?,?,?,?,?)",
                (
                    device_id,
                    role,
                    digest(code),
                    time.time() + 600,
                    salt,
                    verifier(pin, salt),
                ),
            )
        return device_id, code

    def redeem(self, code):
        token = secrets.token_urlsafe(36)
        with self.db:
            cursor = self.db.execute(
                "UPDATE devices SET token=?, invitation=NULL WHERE invitation=? AND expires>?",
                (digest(token), digest(code), time.time()),
            )
            if cursor.rowcount != 1:
                return None
        return token

    def lookup(self, token):
        return self.db.execute(
            "SELECT * FROM devices WHERE token=?", (digest(token),)
        ).fetchone()

    def unlock(self, token, pin):
        row = self.lookup(token)
        if not row or row["paused"] > time.time():
            return False
        valid = hmac.compare_digest(verifier(pin, row["salt"]), row["pin"])
        failures = 0 if valid else row["failures"] + 1
        block = (
            time.time() + min(3600, 60 * 2 ** min(failures - 5, 6))
            if failures >= 5
            else 0
        )
        with self.db:
            self.db.execute(
                "UPDATE devices SET failures=?,paused=? WHERE id=? AND salt=?",
                (failures, block, row["id"], row["salt"]),
            )
        return valid

    def change_pin(self, device_id, pin):
        """Owner operation on an enrolled display. Never replace its device key."""
        if not isinstance(pin, str) or not (
            pin.isascii() and pin.isdigit() and 6 <= len(pin) <= 12
        ):
            raise ValueError()
        row = self.db.execute(
            "SELECT salt,pin FROM devices WHERE id=? AND token IS NOT NULL",
            (device_id,),
        ).fetchone()
        if not row or hmac.compare_digest(verifier(pin, row["salt"]), row["pin"]):
            return False
        salt = secrets.token_bytes(16)
        with self.db:
            return self.db.execute(
                "UPDATE devices SET salt=?,pin=?,failures=0,paused=0 "
                "WHERE id=? AND salt=? AND token IS NOT NULL",
                (salt, verifier(pin, salt), device_id, row["salt"]),
            ).rowcount == 1

    def revoke(self, device_id):
        with self.db:
            return (
                self.db.execute("DELETE FROM devices WHERE id=?", (device_id,)).rowcount
                == 1
            )


def certificate(folder, address):
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec

    ip = ipaddress.ip_address(address)
    if not ip.is_private or ip.is_unspecified or ip.is_multicast:
        raise ValueError("Choose a private interface.")
    cert, key = folder / "server.pem", folder / "server.key"
    if not cert.exists() and not key.exists():
        private = ec.generate_private_key(ec.SECP256R1())
        now = dt.datetime.now(dt.timezone.utc)
        name = x509.Name(
            [x509.NameAttribute(x509.oid.NameOID.COMMON_NAME, "House View")]
        )
        server = (
            x509.CertificateBuilder()
            .subject_name(name)
            .issuer_name(name)
            .public_key(private.public_key())
            .serial_number(x509.random_serial_number())
            .not_valid_before(now - dt.timedelta(minutes=5))
            .not_valid_after(now + dt.timedelta(days=360))
            .add_extension(
                x509.SubjectAlternativeName([x509.IPAddress(ip)]), critical=False
            )
            .add_extension(
                x509.ExtendedKeyUsage([x509.oid.ExtendedKeyUsageOID.SERVER_AUTH]),
                critical=False,
            )
            .sign(private, hashes.SHA256())
        )
        with key.open("xb") as f:
            f.write(
                private.private_bytes(
                    serialization.Encoding.PEM,
                    serialization.PrivateFormat.PKCS8,
                    serialization.NoEncryption(),
                )
            )
        with cert.open("xb") as f:
            f.write(server.public_bytes(serialization.Encoding.PEM))
    loaded = x509.load_pem_x509_certificate(cert.read_bytes())
    if ip not in loaded.extensions.get_extension_for_class(
        x509.SubjectAlternativeName
    ).value.get_values_for_type(x509.IPAddress):
        raise ValueError(
            "Private IP changed. Review the local certificate before re-pairing."
        )
    return loaded.fingerprint(hashes.SHA256()).hex()


async def diagnose(cfg, access):
    """Temporary weather-only client. Proves the installed gateway is connected to HA."""
    import aiohttp

    address = cfg["bind"]
    fp = certificate(BASE, address)
    url = "https://" + address + ":" + str(cfg["port"]) + "/v1/"
    tls = aiohttp.Fingerprint(bytes.fromhex(fp))
    device, code = access.invite("weather", str(100000 + secrets.randbelow(900000)))
    try:
        async with aiohttp.ClientSession(
            timeout=aiohttp.ClientTimeout(total=8)
        ) as client:
            async with client.post(
                url + "pair", json={"code": code}, ssl=tls, allow_redirects=False
            ) as pair:
                if pair.status != 200:
                    raise ConnectionError()
                token = (await pair.json())["token"]
            async with client.get(
                url + "weather",
                ssl=tls,
                headers={"Authorization": "Bearer " + token},
                allow_redirects=False,
            ) as result:
                if result.status != 200:
                    raise ConnectionError()
                snapshot = await result.json()
                if snapshot["tiles"] or snapshot["actions"] or snapshot["art"]:
                    raise ValueError()
            print("Gateway connected to Home Assistant. Locked profile verified.")
    finally:
        access.revoke(device)


def main():
    os.umask(0o077)
    cfg = json.loads((BASE / "settings.json").read_bytes())
    access = Access(BASE / "access.sqlite")
    cmd = sys.argv[1] if len(sys.argv) > 1 else "invite"
    if cmd in ("check", "invite"):
        import asyncio

        try:
            asyncio.run(diagnose(cfg, access))
        except Exception:
            sys.exit(
                "Gateway unavailable. Verify the local network permission, service and Home Assistant. No invitation issued."
            )
        if cmd == "check":
            return
    if cmd == "list":
        for row in access.db.execute("SELECT id,role,token IS NOT NULL FROM devices"):
            print(row[0], row[1], "paired" if row[2] else "invitation")
    elif cmd == "revoke":
        print("Revoked" if access.revoke(sys.argv[2]) else "No matching device")
    elif cmd == "invite":
        role = input("Profile (household / display / weather) ").strip()
        pin = getpass.getpass("Choose a private 6–12 digit unlock PIN for this screen ")
        if pin != getpass.getpass("Repeat it "):
            raise ValueError("PINs differ.")
        fp = certificate(BASE, cfg["bind"])
        device_id, code = access.invite(role, pin)
        link = "https://" + cfg["bind"] + ":" + str(cfg["port"])
        ticket = "|".join([link, fp, code])
        dest = Path.home() / "Downloads" / ("House View " + device_id + ".housepair")
        try:
            with dest.open("x") as f:
                f.write(ticket)
        except OSError:
            access.revoke(device_id)
            sys.exit("Could not save invitation to Downloads.")
        print("Private invitation saved to Downloads for device", device_id)
        print(
            "Use it in House View on one device within ten minutes. Keep the PIN separate."
        )
    else:
        raise ValueError("Choose check, invite, list or revoke.")


if __name__ == "__main__":
    main()
