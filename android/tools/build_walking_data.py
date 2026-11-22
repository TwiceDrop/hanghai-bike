"""Build a spatially indexed OSM pedestrian graph for door-to-station routing."""
import argparse
import gzip
import struct
from collections import defaultdict
from itertools import groupby

import osmium

from build_offline_data import ALLOWED, valid

STREETS = {
    "residential", "living_street", "unclassified", "service", "tertiary",
    "secondary", "primary", "track", "road", "footway", "pedestrian", "path", "steps",
}
DENIED = {"no", "private", "customers", "use_sidepath"}


class Walks(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        self.points = {}
        self.links = defaultdict(list)
        self.blocked = set()

    def node(self, node):
        if node.tags.get("foot", node.tags.get("access")) in DENIED:
            self.blocked.add(node.id)

    def way(self, way):
        t = way.tags
        highway, foot = t.get("highway"), t.get("foot")
        if not highway or t.get("area") == "yes" or t.get("motorroad") == "yes":
            return
        if highway in {"motorway", "motorway_link", "construction", "proposed"}:
            return
        if foot in DENIED or (t.get("access") in DENIED and foot not in ALLOWED):
            return
        if highway not in STREETS and foot not in ALLOWED:
            return
        direction = t.get("oneway:foot", "no")
        prev = None
        for node in way.nodes:
            loc = node.location
            if node.ref in self.blocked or not loc.valid() or not valid(loc.lon, loc.lat):
                prev = None
                continue
            self.points[node.ref] = (round(loc.lon * 1e6), round(loc.lat * 1e6))
            if prev is not None and prev != node.ref:
                if direction != "-1":
                    self.links[prev].append(node.ref)
                if direction not in {"1", "yes", "true"}:
                    self.links[node.ref].append(prev)
            prev = node.ref

    def write(self, target):
        def tile(node):
            x, y = self.points[node]
            return ((x // 5000) << 16) | (y // 5000)

        ordered = sorted(self.points, key=tile)
        indices = {node: i for i, node in enumerate(ordered)}
        tiles = [(key, sum(1 for _ in members)) for key, members in groupby(ordered, tile)]
        edge_count = sum(map(len, self.links.values()))
        if not edge_count:
            raise ValueError("No walkable roads found")
        with open(target, "wb") as raw, gzip.GzipFile(fileobj=raw, mode="wb", mtime=0, filename="") as out:
            out.write(struct.pack(">4sIII", b"HWK1", len(tiles), len(ordered), edge_count))
            first = 0
            for key, count in tiles:
                out.write(struct.pack(">III", key, first, count))
                first += count
            edge = 0
            for node in ordered:
                out.write(struct.pack(">iiI", *self.points[node], edge))
                edge += len(self.links.get(node, ()))
            out.write(struct.pack(">iiI", 0, 0, edge_count))
            for node in ordered:
                neighbours = self.links.get(node, ())
                if neighbours:
                    out.write(struct.pack(">" + "I" * len(neighbours), *(indices[n] for n in neighbours)))
        print(f"Pedestrian graph: {len(ordered)} nodes, {edge_count} directed edges")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pbf")
    parser.add_argument("output")
    args = parser.parse_args()
    walks = Walks()
    walks.apply_file(args.pbf, locations=True, idx="flex_mem")
    walks.write(args.output)
