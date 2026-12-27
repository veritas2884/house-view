"""Read-only projection. Run under the collector account via SSH, never as root."""
import base64
import json
import math
import os
from pathlib import Path
import re
import stat
import sys

ROOT = Path("/run/house-view-collector")
ART = re.compile(r"[0-9a-f]{16}\.jpg")
REQUEST = re.compile(r"(snapshot|history|art [0-9a-f]{16}\.jpg)\n")
LIMIT = 512 * 1024


def fields(names, **children):
    return {**dict.fromkeys(names.split(), True), **children}


def table(names, **children):
    return fields("ts", list=[fields(names, **children)])


# Include viewer IDs only in the three playback lists. No requesters, endpoints,
# alert bodies, service URLs, process arguments, raw paths or hardware IDs.
SNAPSHOT = fields("ts",
    cpu=fields("total mhz psi_cpu psi_io psi_memory temp_c watts", cores=[0], load=[0], cores_c=[0]),
    mem=fields("total avail used cached swap_total swap_used pct"),
    net=fields("rx_bps tx_bps rx_total tx_total"),
    host=fields("ts os os_version kernel cpu_model threads boot_ts rebuild_ts freeze"),
    plex=fields("ts ok count transcodes direct kbps wan_kbps",
                streams=[fields("user title sub type state progress duration_ms offset_ms decision "
                                "video_transcode hw throttled resolution vcodec acodec container kbps "
                                "where platform relayed art")]),
    plex_server=fields("ts version signin remote"),
    containers=fields("ts total running trouble",
                      list=[fields("name state health started restarts cpu mem expect flag")]),
    vms=table("name state vcpus cpu mem mem_max rx_bps tx_bps"),
    disks=table("label mounted total used free pct"),
    nvme=table("model system temp_c wear_pct spare_pct critical_warning media_errors media_delta "
               "rising suspect power_on_hours power_cycles unsafe_shutdowns read_bytes written_bytes", roles=[True]),
    stream_mount=fields("ts up"),
    books=fields("ts guard_enabled hold drive_mounted unions_mounted unions_total whole audiobookshelf chaptarr"),
    backups=fields("ts full_files full_added", runs=[fields("mode ts ok failures before_rebuild")]),
    alerts=table("ts level source"),
    libraries=fields("ts users", list=[fields("name type count parents children")]),
    arrs=table("name label kind ok queue active warnings state health_warnings missing version",
               items=[fields("title sub pct size eta_s status state warn protocol quality")]),
    seerr=fields("ts ok", counts=fields("total movie tv pending approved declined processing available"),
                 recent=[fields("title year kind is4k ts status media")], issues=fields("open total")),
    tautulli=fields("ts ok plays_today",
                    by_day=fields("", days=[True], series=[fields("", data=[0])]),
                    by_hour=[0], top_users=[fields("user plays seconds")],
                    popular_movies=[fields("title year plays users art")],
                    popular_shows=[fields("title year plays users art")],
                    platforms=[fields("name plays")], most_concurrent=fields("count ts"),
                    recent=[fields("ts user title sub type pct decision platform art")],
                    recently_added=[fields("ts title sub type library art")]))
HISTORY = dict.fromkeys(("fast", "slow"), dict.fromkeys("t cpu mem rx tx temp watts streams".split(), [0]))


def project(value, spec):
    if isinstance(spec, dict):
        obj = value if isinstance(value, dict) else {}
        return {k: project(obj[k], v) for k, v in spec.items()
                if k in obj and (k != "art" or ART.fullmatch(str(obj[k])))}
    if isinstance(spec, list):
        return [project(v, spec[0]) for v in value[:1500]] if isinstance(value, list) else []
    if type(value) in (int, float) and math.isfinite(value):
        return value
    if spec is True:
        if isinstance(value, str):
            return " ".join(value.split())[:160]
        if isinstance(value, bool):
            return value
    return None


def snapshot(root):
    raw = json.loads((root / "snapshot.json").read_bytes())
    by_name = raw.get("arr_health", {}).get("by_name", {})
    for item in raw.get("arrs", {}).get("list", []):
        extra = by_name.get(item.get("name"), {})
        for key in ("health_warnings", "missing", "version"):
            if key in extra:
                item[key] = extra[key]
    return project(raw, SNAPSHOT)


def answer(line, root=ROOT):
    if not REQUEST.fullmatch(line):
        raise ValueError()
    if line == "history\n":
        return project(json.loads((root / "history.json").read_bytes()), HISTORY)
    data = snapshot(root)
    if line == "snapshot\n":
        return data
    art = line[4:-1]
    stats = data.get("tautulli", {})
    groups = [data.get("plex", {}).get("streams", [])]
    groups.extend(stats.get(key, []) for key in ("popular_movies", "popular_shows", "recent", "recently_added"))
    if not any(item.get("art") == art for rows in groups for item in rows):
        raise ValueError()
    folder = os.open(root / "art", os.O_DIRECTORY | os.O_RDONLY | os.O_NOFOLLOW)
    try:
        fd = os.open(art, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=folder)
        with os.fdopen(fd, "rb") as f:
            if not stat.S_ISREG(os.fstat(fd).st_mode):
                raise ValueError()
            photo = f.read(196609)
    finally:
        os.close(folder)
    if not photo.startswith(b"\xff\xd8") or len(photo) > 196608:
        raise ValueError()
    return {"jpeg": base64.b64encode(photo).decode("ascii")}


if __name__ == "__main__":
    import select
    while select.select([sys.stdin.buffer], [], [], 90)[0]:
        line = sys.stdin.buffer.readline(40)
        if not line:
            break
        try:
            reply = json.dumps(answer(line.decode("ascii")), separators=(",", ":"), allow_nan=False)
            if len(reply) >= LIMIT:
                raise ValueError()
        except Exception:
            reply = "{}"
        print(reply, flush=True)
