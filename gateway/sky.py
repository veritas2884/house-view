"""Intersect wind-driven trajectories with the same orthographic patches as the HA card."""

import math
import random
from functools import lru_cache

WIDTH, HEIGHT = 1672, 941
DEFAULTS = {
    "roof": (250, 470),
    "ledge": (500, 600),
    "ground": (700, 1500),
    "paving": (700, 1500),
}


def mesh(surfaces):
    faces = []
    for s in surfaces:
        depth = s.get("depth") or DEFAULTS[s["kind"]]
        faces.append(
            tuple(
                (x * WIDTH / 100, y * HEIGHT / 100, depth[i // 2])
                for i, (x, y) in enumerate(s["points"])
            )
        )
    return tuple(faces)


def first(faces, x, z, dx, dz):
    hit = None
    for a, b, c, d in faces:
        for p, q, r in ((a, b, c), (a, c, d)):
            px = p[0] - p[1] * dx
            pz = p[2] - p[1] * dz
            ax, az = q[0] - q[1] * dx - px, q[2] - q[1] * dz - pz
            bx, bz = r[0] - r[1] * dx - px, r[2] - r[1] * dz - pz
            det = ax * bz - bx * az
            if abs(det) < 1e-7:
                continue
            u = ((x - px) * bz - (z - pz) * bx) / det
            v = (ax * (z - pz) - az * (x - px)) / det
            if min(u, v) < -1e-6 or u + v > 1.000001:
                continue
            y = p[1] + u * (q[1] - p[1]) + v * (r[1] - p[1])
            if y > 0 and (hit is None or y < hit):
                hit = y
    return hit


@lru_cache(maxsize=8)
def tracks(faces, snow, heavy, bearing, speed):
    rng = random.Random(58)
    strength = min(1, max(0, speed / 60))
    dz = -math.cos(math.radians(bearing)) * 0.42 * strength
    factor = (1.45 if snow else 1) / max(0.65, 1 + 0.28 * dz * (1.45 if snow else 1))
    dx = math.sin(math.radians(bearing)) * 0.45 * strength * factor
    dz *= factor
    paths = []
    for face in faces:
        span = max(p[0] for p in face) - min(p[0] for p in face)
        for _ in range(max(1, round(span * (0.044 if heavy else 0.025)))):
            p, q, r = (
                (face[0], face[1], face[2])
                if rng.random() < 0.5
                else (face[0], face[2], face[3])
            )
            u, v = rng.random(), rng.random()
            if u + v > 1:
                u, v = 1 - u, 1 - v
            x, y, z = [a + (b - a) * u + (c - a) * v for a, b, c in zip(p, q, r)]
            x -= dx * y
            z -= dz * y
            y = first(faces, x, z, dx, dz)
            if y is None:
                continue
            size = min(1.5, max(0.4, 0.52 + (z + y * dz) / 1450))
            period = y / ((85 if snow else 1110) * rng.uniform(0.8, 1.2) * size) + (
                1.7 if snow else 0.19
            )
            paths.append(
                {
                    k: round(value, 5)
                    for k, value in dict(
                        x=x / WIDTH,
                        y=0,
                        dx=y * dx / WIDTH,
                        dy=y / HEIGHT,
                        phase=rng.random(),
                        size=size,
                        period=period,
                    ).items()
                }
            )
    return paths
