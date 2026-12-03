"""Build the offline motorcar graph from the same OSM extract as the bike network."""

import argparse
from collections import defaultdict
import gzip
from itertools import groupby
from pathlib import Path
import re
import struct

import osmium

BOUNDS = (118.30, 29.08, 121.05, 30.72)
# Conservative effective speeds for roads without an explicit limit (km/h).
SPEEDS = (15, 25, 35, 45, 60, 80, 100)
HIGHWAYS = {
    "motorway": 100, "trunk": 80, "primary": 60, "secondary": 45, "tertiary": 35,
    "unclassified": 35, "road": 25, "residential": 25, "living_street": 15,
    "service": 15, "motorway_link": 45, "trunk_link": 45, "primary_link": 35,
    "secondary_link": 25, "tertiary_link": 25,
}
BLOCKED = {"no", "private", "customers", "delivery", "destination", "agricultural",
           "forestry", "permit", "use_sidepath"}
BLOCKING_BARRIERS = {"bollard", "block", "cycle_barrier", "bus_trap", "stile", "kissing_gate",
                     "turnstile", "jersey_barrier", "gate", "lift_gate", "swing_gate",
                     "chain", "wicket_gate", "sump_buster", "wall", "fence"}


def access(tags):
    return tags.get("motorcar", tags.get("motor_vehicle", tags.get("vehicle", tags.get("access", ""))))


def region(lon, lat):
    w, s, e, n = BOUNDS
    return w <= lon <= e and s <= lat <= n


class Rules(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        self.barriers = set()
        self.turns = []
        self.watched = set()

    def node(self, node):
        tags = node.tags
        barrier = tags.get("barrier")
        if barrier and region(node.lon, node.lat) and (
            access(tags) in BLOCKED or barrier in BLOCKING_BARRIERS and
            access(tags) not in {"yes", "designated", "permissive"}
        ):
            self.barriers.add(node.id)

    def relation(self, relation):
        t = relation.tags
        if t.get("type") != "restriction":
            return
        if set(re.split(r"[;, ]+", t.get("except", ""))) & {"motorcar", "motor_vehicle", "vehicle"}:
            return
        rule = t.get("restriction:motorcar", t.get("restriction:motor_vehicle", t.get("restriction", "")))
        if not rule.startswith(("no_", "only_")):
            return
        via = [m.ref for m in relation.members if m.role == "via" and m.type == "n"]
        if len(via) != 1:
            return
        origins = [m.ref for m in relation.members if m.role == "from" and m.type == "w"]
        destinations = [m.ref for m in relation.members if m.role == "to" and m.type == "w"]
        for a in origins:
            for b in destinations:
                self.turns.append((a, via[0], b, rule))
                self.watched.add((a, via[0]))
                self.watched.add((b, via[0]))


class Roads(osmium.SimpleHandler):
    def __init__(self, rules):
        super().__init__()
        self.rules = rules
        self.nodes = {}
        self.links = defaultdict(list)
        self.incoming = defaultdict(set)
        self.outgoing = defaultdict(set)

    def link(self, a, b, way, speed):
        self.links[a[0]].append((b[0], speed))
        self.nodes[a[0]] = a[1:]
        self.nodes[b[0]] = b[1:]
        if (way, a[0]) in self.rules.watched:
            self.outgoing[way, a[0]].add(b[0])
        if (way, b[0]) in self.rules.watched:
            self.incoming[way, b[0]].add(a[0])

    def way(self, way):
        tags = way.tags
        kind = tags.get("highway")
        if kind not in HIGHWAYS or tags.get("area") == "yes" or access(tags) in BLOCKED:
            return
        if tags.get("service") in {"driveway", "parking_aisle", "emergency_access"}:
            return
        if tags.get("surface") in {"sand", "mud", "grass", "ground"}:
            return
        cap = tags.get("maxspeed", "")
        speed = HIGHWAYS[kind]
        if cap.isdigit() and int(cap) > 0:
            speed = min(speed, int(cap))
        if tags.get("surface") in {"gravel", "unpaved", "dirt"}:
            speed = min(25, speed)
        speed_class = max((i for i, kph in enumerate(SPEEDS) if kph <= speed), default=0)
        implied = "yes" if kind == "motorway" or tags.get("junction") in {"roundabout", "circular"} else "no"
        direction = tags.get("oneway:motorcar", tags.get("oneway:motor_vehicle", tags.get("oneway", implied)))
        if direction in {"alternating", "reversible"}:
            return
        previous = None
        for node in way.nodes:
            if (not node.location.valid() or not region(node.lon, node.lat) or
                    node.ref in self.rules.barriers):
                previous = None
                continue
            point = node.ref, round(node.lon * 1e6), round(node.lat * 1e6)
            if previous is not None and previous[0] != node.ref:
                if direction != "-1":
                    self.link(previous, point, way.id, speed_class)
                if direction not in {"yes", "1", "true"}:
                    self.link(point, previous, way.id, speed_class)
            previous = point

    def forbidden(self, ids):
        forbidden = set()
        for a, via, b, rule in self.rules.turns:
            starts = self.incoming[a, via]
            finishes = self.outgoing[b, via]
            if not starts or not finishes:
                continue
            for start in starts:
                if rule == "no_u_turn" and a == b:
                    blocked = finishes & {start}
                elif rule.startswith("only_"):
                    blocked = {end for end, _ in self.links[via]} - finishes
                else:
                    blocked = finishes
                forbidden.update((ids[via], ids[start], ids[end]) for end in blocked)
        return sorted(forbidden)


def write(path, roads):
    def tile(node):
        x, y = roads.nodes[node]
        return ((x // 5000) << 16) | (y // 5000)

    order = sorted(roads.nodes, key=tile)
    ids = {node: i for i, node in enumerate(order)}
    tiles = [(key, sum(1 for _ in group)) for key, group in groupby(order, tile)]
    links = sum(len(group) for group in roads.links.values())
    turns = roads.forbidden(ids)
    with path.open("wb") as stream, gzip.GzipFile(fileobj=stream, mode="wb", mtime=0, filename="") as out:
        out.write(struct.pack(">4sIII", b"HDC1", len(tiles), len(order), links))
        offset = 0
        for key, count in tiles:
            out.write(struct.pack(">III", key, offset, count))
            offset += count
        offset = 0
        for node in order:
            out.write(struct.pack(">iiI", *roads.nodes[node], offset))
            offset += len(roads.links.get(node, ()))
        out.write(struct.pack(">iiI", 0, 0, offset))
        for node in order:
            group = roads.links.get(node, ())
            if group:
                out.write(struct.pack(">" + "I" * len(group), *((ids[n] << 3) | speed for n, speed in group)))
        for turn in turns:
            out.write(struct.pack(">III", *turn))
    print(f"{len(order):,} vertices, {links:,} directed edges, {len(turns):,} forbidden turns")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pbf", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    rules = Rules()
    rules.apply_file(str(args.pbf))
    roads = Roads(rules)
    roads.apply_file(str(args.pbf), locations=True, idx="flex_mem")
    if not roads.links:
        raise SystemExit("no motorcar roads in the input")
    write(args.output, roads)


if __name__ == "__main__":
    main()
