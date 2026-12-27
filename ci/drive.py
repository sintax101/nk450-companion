"""Feeds GPS positions to the emulator: parked, then along the same route the app asks for, with one wrong turn."""
import json, math, os, subprocess, time, urllib.request
START, GOAL, SPEED = (14.6781, 120.5404), (14.6905, 120.5452), 12.0

def route(a, b, heading=None):
    s = {'lat': a[0], 'lon': a[1]}
    if heading is not None: s.update(heading=int(heading) % 360, heading_tolerance=60)
    body = {'locations': [s, {'lat': b[0], 'lon': b[1]}], 'costing': 'motorcycle', 'units': 'kilometers',
            'costing_options': {'motorcycle': {'use_trails': 0, 'use_ferry': 0, 'use_highways': 1}}}
    r = urllib.request.Request('https://valhalla1.openstreetmap.de/route', json.dumps(body).encode(),
                               {'Content-Type': 'application/json', 'User-Agent': 'NK450Companion-test/0.3'})
    leg = json.load(urllib.request.urlopen(r, timeout=30))['trip']['legs'][0]
    out, i, la, lo, s = [], 0, 0, 0, leg['shape']
    while i < len(s):
        d = []
        for _ in 'xy':
            shift = val = 0
            while True:
                c = ord(s[i]) - 63; i += 1; val |= (c & 31) << shift; shift += 5
                if c < 32: break
            d.append(~(val >> 1) if val & 1 else val >> 1)
        la += d[0]; lo += d[1]; out.append((la / 1e6, lo / 1e6))
    return out

def meters(a, b): return math.hypot((b[0] - a[0]) * 111320, (b[1] - a[1]) * 111320 * math.cos(math.radians(a[0])))
def fix(p, speed):
    subprocess.run(['adb', 'emu', 'geo', 'fix', f'{p[1]:.6f}', f'{p[0]:.6f}', '20', '10', f'{speed * 1.944:.1f}'], stdout=subprocess.DEVNULL)
    time.sleep(1)
def along(pts, limit=1e9):
    done, pos = 0.0, pts[0]
    for q in pts[1:]:
        while meters(pos, q) > SPEED:
            f = SPEED / meters(pos, q); prev = pos
            pos = (pos[0] + (q[0] - pos[0]) * f, pos[1] + (q[1] - pos[1]) * f); done += SPEED
            fix(pos, SPEED)
            if done > limit: return pos, prev
    fix(pts[-1], SPEED)
    return pts[-1], pos

while not os.path.exists('/tmp/go'): fix(START, 0)
first = route(START, GOAL)
total = sum(meters(a, b) for a, b in zip(first, first[1:]))
print('route', round(total), 'm', flush=True)
pos, prev = along(first, total * 0.45)
# Leave the road at a right angle for 160 m.
dy, dx = pos[0] - prev[0], pos[1] - prev[1]; n = math.hypot(dx, dy)
for _ in range(14): pos = (pos[0] - dx / n * SPEED / 111320, pos[1] + dy / n * SPEED / 111320); fix(pos, SPEED)
print('left the route', flush=True)
end, _ = along(route(pos, GOAL, math.degrees(math.atan2(dy, -dx))))
print('arrived', flush=True)
while True: fix(end, 0)
