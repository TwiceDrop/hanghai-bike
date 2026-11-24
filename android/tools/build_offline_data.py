"""Build the app's public-bike catalog and clipped OpenStreetMap road graph."""

from collections import defaultdict
from itertools import groupby
import argparse
import gzip
import json
import math
from pathlib import Path
import re
import struct

import osmium
import shapely
from shapely.geometry import LineString, box


# Longitude/latitude bounds in WGS84. The extract includes western Hangzhou
# and the Hangzhou–Haining corridor, with a buffer around city edges.
BOUNDS = (118.30, 29.08, 121.05, 30.72)
RIDEABLE = {
    "primary", "secondary", "tertiary", "residential", "living_street",
    "unclassified", "service", "cycleway", "track", "road",
    "primary_link", "secondary_link", "tertiary_link",
}
MAJOR = {"trunk", "primary", "secondary", "motorway", "tertiary"}
BLOCKED = {"no", "private", "customers", "dismount", "use_sidepath"}
ALLOWED = {"yes", "designated", "permissive", "official"}


def valid(lon, lat):
    west, south, east, north = BOUNDS
    return west <= lon <= east and south <= lat <= north


def gcj_offset(lon, lat):
    x, y = lon - 105, lat - 35
    lat_delta = -100 + 2*x + 3*y + .2*y*y + .1*x*y + .2*math.sqrt(abs(x))
    lon_delta = 300 + x + 2*y + .1*x*x + .1*x*y + .1*math.sqrt(abs(x))
    common = 2/3 * (20*math.sin(6*x*math.pi) + 20*math.sin(2*x*math.pi))
    lat_delta += common + 2/3 * (20*math.sin(y*math.pi) + 40*math.sin(y*math.pi/3)
                               + 160*math.sin(y*math.pi/12) + 320*math.sin(y*math.pi/30))
    lon_delta += common + 2/3 * (20*math.sin(x*math.pi) + 40*math.sin(x*math.pi/3)
                               + 150*math.sin(x*math.pi/12) + 300*math.sin(x*math.pi/30))
    rad = math.radians(lat)
    eccentricity = .00669342162296594323
    magic = 1 - eccentricity * math.sin(rad)**2
    radius = 6378245
    return (lon_delta * math.sqrt(magic) / (radius * math.cos(rad)) * 180/math.pi,
            lat_delta * magic**1.5 / (radius * (1-eccentricity)) * 180/math.pi)


def approximate_alignment(lon, lat, code):
    if code == "1":
        # At 南大街南 the offset between the two catalogs matches BD-09→GCJ-02.
        x, y = lon - .0065, lat - .006
        factor = math.pi * 3000 / 180
        radius = math.hypot(x, y) - .00002 * math.sin(y * factor)
        angle = math.atan2(y, x) - .000003 * math.cos(x * factor)
        lon, lat = radius * math.cos(angle), radius * math.sin(angle)
    if code not in ("1", "2"):
        return lon, lat
    target_lon, target_lat = lon, lat
    for _ in range(3):
        dx, dy = gcj_offset(lon, lat)
        lon, lat = target_lon - dx, target_lat - dy
    return lon, lat


def load_stations(directory):
    def read(name):
        return json.loads((directory / name).read_bytes())

    corridor = read("叮达普通单车沿线核对.json")["记录"]
    transfers = read("叮达单车换乘点核对_20261122.json")["换乘点"]
    latest = read("地图复测/公开底表比对.json")["记录"]
    checked = {}
    for observation in corridor + latest:
        for match in observation["底表候选"] if observation["比对结果"] == "同名匹配" else []:
            checked[(match["城市"], match["底表站名"])] = observation.get("APP站点编号")
    for transfer in transfers:
        checked[("杭州", transfer["换乘点"])] = transfer["杭州侧"]["APP站点编号"]
    checked[("杭州", "保健路木桥浜路口")] = "7395"

    stations = []
    def append(id_, name, city, lon, lat, code, identifier, date, address):
        if not valid(lon, lat):
            return
        aligned_lon, aligned_lat = approximate_alignment(lon, lat, code)
        stations.append({
            "id": id_, "name": name, "city": city,
            "lon": round(aligned_lon, 7), "lat": round(aligned_lat, 7),
            "rawLon": lon, "rawLat": lat, "coordCode": code,
            "number": checked.get((city, name)) or identifier,
            "checked": (city, name) in checked,
            "date": date[:10], "address": address or "",
            "inactive": bool(re.search("停用|撤点|已撤", name)),
        })

    hangzhou = read("杭州公交自行车站点_官方原始.json")
    for i, row in enumerate(hangzhou[1:], start=1):
        try:
            lon, lat = (float(part) for part in row["coordinate"].split(","))
        except (AttributeError, TypeError, ValueError):
            continue
        append(f"hz:{i}", row["deviceName"], "杭州", lon, lat, str(row["coordType"]),
               None, row["updatetime"] or "", row["address"])

    haining = read("海宁公共自行车网点_官方原始_20230714.json")
    for row in haining:
        try:
            lon, lat = float(row["网点经度"]), float(row["网点纬度"])
        except (ValueError, TypeError):
            continue
        number = str(row["网点编号"])
        append(f"hn:{number}", row["网点名称"], "海宁", lon, lat, str(row["经纬度类型"]),
               number, row["更新时间"] or "", row["网点地址"])

    west = next(s for s in stations if s["city"] == "杭州" and s["name"] == "南大街南")
    east = next(s for s in stations if s["id"] == "hn:500000317")
    origin = next(s for s in stations if s["city"] == "杭州" and s["name"] == "保健路木桥浜路口")
    destination = next(s for s in stations if s["id"] == "hn:500000240")
    return {"stations": stations, "transfer": [west["id"], east["id"]],
            "example": [origin["id"], destination["id"]]}


EDUCATION = {"school", "university", "college", "kindergarten"}


class Campuses:
    def __init__(self, pbf):
        factory = osmium.geom.WKBFactory()
        areas = []
        extent = box(*BOUNDS)
        for area in (osmium.FileProcessor(pbf).with_areas()
                     .with_filter(osmium.filter.EntityFilter(osmium.osm.AREA))):
            tags = area.tags
            if not (tags.get("amenity") in EDUCATION or tags.get("building") in EDUCATION
                    or tags.get("landuse") == "education"):
                continue
            geom = shapely.from_wkb(bytes.fromhex(factory.create_multipolygon(area)))
            if not extent.intersects(geom):
                continue
            # Snap boundaries to the same microdegrees used by the road graph and the app.
            geom = shapely.set_precision(shapely.make_valid(geom), 0.000001)
            areas.extend(g for g in shapely.get_parts(geom) if g.geom_type == "Polygon")
        if not areas:
            raise ValueError("No mapped school grounds in the source extract")
        self.polygons = list(shapely.get_parts(shapely.union_all(areas)))
        self.index = shapely.STRtree(self.polygons)

    def candidates(self, coordinates):
        line = LineString(coordinates)
        return [self.polygons[i] for i in self.index.query(line, predicate="intersects")]

    def write(self, path):
        with path.open("wb") as out:
            out.write(struct.pack(">4sI", b"HCA1", len(self.polygons)))
            for polygon in self.polygons:
                rings = [polygon.exterior, *polygon.interiors]
                out.write(struct.pack(">I", len(rings)))
                for ring in rings:
                    coords = list(ring.coords)[:-1]
                    out.write(struct.pack(">I", len(coords)))
                    for x, y in coords:
                        out.write(struct.pack(">ii", round(x * 1e6), round(y * 1e6)))


class Roads(osmium.SimpleHandler):
    def __init__(self, campuses):
        super().__init__()
        self.campuses = campuses
        self.indices = {}
        self.nodes = []
        self.edges = []

    def index(self, node, coordinate):
        index = self.indices.get(node)
        if index is None:
            index = len(self.nodes)
            self.indices[node] = index
            self.nodes.append(coordinate)
        return index

    def way(self, way):
        tags = way.tags
        highway = tags.get("highway")
        bicycle = tags.get("bicycle", "")
        access = tags.get("vehicle", tags.get("access", ""))
        rideable = ((highway in RIDEABLE or (bicycle in ALLOWED and highway in ("footway", "path", "pedestrian")))
                    and bicycle not in BLOCKED and (access not in BLOCKED or bicycle in ALLOWED)
                    and tags.get("area") != "yes" and tags.get("motorroad") != "yes")
        if highway in ("construction", "proposed", "steps"):
            return
        weight = 1 if highway == "cycleway" else 3 if highway in ("primary", "primary_link") else 2
        if highway == "track" or tags.get("surface") in ("gravel", "unpaved", "dirt", "ground"):
            weight = 4
        oneway = tags.get("oneway:bicycle")
        if oneway is None:
            oneway = tags.get("oneway", "yes" if tags.get("junction") == "roundabout" else "no")
            if tags.get("cycleway", "").startswith("opposite"):
                oneway = "no"
        if not rideable:
            return
        coordinates = [(round(n.lon, 6), round(n.lat, 6)) for n in way.nodes if n.location.valid()]
        if len(coordinates) < 2:
            return
        campuses = self.campuses.candidates(coordinates)
        previous = None
        for node in way.nodes:
            location = node.location
            if not location.valid() or not valid(location.lon, location.lat):
                previous = None
                continue
            point = (round(location.lon * 1e6), round(location.lat * 1e6))
            if previous is not None and node.ref != previous[0]:
                ref, prev = previous
                blocked = False
                if campuses:
                    segment = LineString([(prev[0] / 1e6, prev[1] / 1e6),
                                          (point[0] / 1e6, point[1] / 1e6)])
                    # A street along the perimeter is valid. An edge through the interior is not.
                    blocked = any(segment.relate_pattern(area, "T********") for area in campuses)
                if not blocked:
                    a = self.index(ref, prev)
                    b = self.index(node.ref, point)
                    if oneway != "-1":
                        self.edges.append((a, b, weight))
                    if oneway not in ("yes", "1", "true"):
                        self.edges.append((b, a, weight))
            previous = node.ref, point


def write_roads(file, roads):
    def tile(node):
        x, y = roads.nodes[node]
        return ((x//5000) << 16) | (y//5000)
    order = sorted(range(len(roads.nodes)), key=tile)
    ids = {node: i for i,node in enumerate(order)}
    tiles = [(key,sum(1 for _ in nodes)) for key,nodes in groupby(order,tile)]
    adj = defaultdict(list)
    for src, dst, weight in roads.edges:
        adj[src].append((ids[dst] << 3) | weight)
    with file.open("wb") as stream, gzip.GzipFile(fileobj=stream, mode="wb", mtime=0, filename="") as out:
        out.write(struct.pack(">4sIII",b"HBC2",len(tiles),len(order),len(roads.edges)))
        first = 0
        for key, count in tiles:
            out.write(struct.pack(">III",key,first,count))
            first += count
        offset = 0
        for node in order:
            out.write(struct.pack(">iiI",*roads.nodes[node],offset))
            offset += len(adj.get(node,()))
        out.write(struct.pack(">iiI",0,0,offset))
        for node in order:
            links = adj.get(node,())
            if links:
                out.write(struct.pack(">"+"I"*len(links),*reversed(links)))


def write_station_index(path, catalog):
    with path.open("wb") as out:
        def text(value):
            raw = (value or "").encode("utf-8")
            out.write(struct.pack(">I",len(raw)))
            out.write(raw)
        out.write(struct.pack(">4sI",b"HST1", len(catalog["stations"])))
        for row in catalog["stations"]:
            for k in ("id","name","city","number","date","address"): text(row[k])
            out.write(struct.pack(">dd??",row["lon"],row["lat"],row["checked"],row["inactive"]))
        for key in ("transfer","example"):
            for id_ in catalog[key]: text(id_)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--catalog", type=Path, required=True)
    parser.add_argument("--osm", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    opts = parser.parse_args()
    opts.out.mkdir(parents=True, exist_ok=True)
    catalog = load_stations(opts.catalog)
    (opts.out / "stations.json").write_text(json.dumps(catalog, ensure_ascii=False, separators=(",", ":")),
                                            encoding="utf-8")
    write_station_index(opts.out / "stations.idx", catalog)
    campuses = Campuses(str(opts.osm))
    campuses.write(opts.out / "campuses.bin")
    roads = Roads(campuses)
    roads.apply_file(str(opts.osm), locations=True, idx="flex_mem")
    if not roads.nodes or not roads.edges:
        raise ValueError("No routable data in the selected OSM extract")
    write_roads(opts.out / "network.bin.gz", roads)
    print(f"{len(catalog['stations'])} stations, {len(roads.nodes)} nodes, {len(roads.edges)} edges")


if __name__ == "__main__":
    main()
