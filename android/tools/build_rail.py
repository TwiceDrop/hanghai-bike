"""Build station-pair adult fares and an operating rail graph for the two cities."""
import argparse
import base64
import json
import math
import re
import urllib.request
from pathlib import Path
import osmium

SNAPSHOT = "https://raw.githubusercontent.com/BroBean1025/hangzhou-meetup/5032082671fab3f42d1d252f26945f9befb6b872/core/config/"
INTERCITY = ["临平南高铁站", "许村", "海宁高铁西站", "长安(东方学院)", "长安东", "周王庙", "盐官", "桐九公路", "斜桥", "皮革城", "海昌路", "浙大国际校区"]


def read(name):
    with urllib.request.urlopen(SNAPSHOT + name, timeout=30) as response:
        return json.load(response)


def build(pbf):
    hz = read("rail-snapshot.json")
    hh = next(g for g in read("regional-fares.json")["groups"] if g["id"] == "hh")
    for station in hz["stations"]:
        station["name"] = hz["fare_aliases"].get(station["id"], station["name"]).replace("(东广场)", "（东广场）")
    hz_index = {s["name"]: hz["fares"]["station_ids"].index(s["id"]) for s in hz["stations"] if s["status"] == "operating"}
    hz_id = {s["id"]: s["name"] for s in hz["stations"]}
    times = {(l["line_id"].split("-")[-1] + "号线", frozenset((hz_id[l["from_station_id"]], hz_id[l["to_station_id"]]))): l["travel_time_seconds"] for l in hz["segments"]}
    routes = []
    for r in osmium.FileProcessor(pbf, osmium.osm.RELATION):
        t = dict(r.tags)
        if t.get("route") not in ("subway", "light_rail", "train") or not ("杭州" in str(t) or "杭海" in str(t)):
            continue
        line = t.get("name", "").split("：")[0]
        if not (re.fullmatch(r"(?:[1-9]|10|16|19)号线", line) or line == "杭海城际铁路"):
            continue
        routes.append((line, [m.ref for m in r.members if m.type == "n" and m.role.startswith("stop")]))
    ids = {s for _, stops in routes for s in stops}
    nodes = {}
    for n in osmium.FileProcessor(pbf, osmium.osm.NODE).with_filter(osmium.filter.IdFilter(ids)):
        nodes[n.id] = n.tags.get("name"), [round(n.location.lon, 6), round(n.location.lat, 6)]
    # The operator timetable includes three stops omitted from OSM route membership.
    supplements = {("御道", "红普南路"): ["五堡", "六堡"], ("平安桥", "吴家角港"): ["独城生态公园"]}
    extra_names = {name for row in supplements.values() for name in row}
    timetable_url = "https://raw.githubusercontent.com/Naptie/openmetro/a25b71f8a1e815b3c37aaed82e5ad561a6544006/data/cn-hangzhou/timetables.json"
    with urllib.request.urlopen(timetable_url, timeout=30) as response:
        timetables = json.load(response)["records"]
    served = {hz_id[t["station_id"]] for t in timetables if t["first_train"] and t["last_train"] and t["station_id"] in hz_id}
    assert extra_names <= served
    stations = {}
    for n in osmium.FileProcessor(pbf, osmium.osm.NODE).with_filter(osmium.filter.KeyFilter("railway")):
        if n.tags.get("railway") == "station" and n.tags.get("name") in extra_names:
            stations[n.tags["name"]] = [round(n.location.lon, 6), round(n.location.lat, 6)]
    unique = {}
    for line, stops in routes:
        names = []
        for node in stops:
            name, point = nodes[node]
            if name == "火车东站" and line in ("6号线", "19号线"):
                name = "火车东站（东广场）"
            if name not in hz_index and name not in INTERCITY:
                raise ValueError((line, name))
            stations.setdefault(name, point)
            if names:
                pair = (names[-1], name)
                names.extend(supplements.get(pair, list(reversed(supplements.get(pair[::-1], [])))))
            names.append(name)
        key = (line, min(tuple(names), tuple(reversed(names))))
        unique[key] = names
    assert (set(hz_index) | set(INTERCITY)) == set(stations)
    assert set(stations) == {name for row in unique.values() for name in row}
    names = sorted(stations)
    def fare(a, b):
        if a in INTERCITY and b in INTERCITY:
            return hh["fares"][INTERCITY.index(a)][INTERCITY.index(b)]
        if a not in hz_index:
            return fare(a, INTERCITY[0]) + fare(INTERCITY[0], b)
        if b not in hz_index:
            return fare(b, a)
        return hz["fares"]["fares"][hz_index[a]][hz_index[b]]
    fares = bytes(fare(a, b) for a in names for b in names)
    paths = []
    for (line, _), row in sorted(unique.items()):
        duration = []
        for a, b in zip(row, row[1:]):
            p, q = stations[a], stations[b]
            distance = math.hypot((p[0]-q[0])*96200, (p[1]-q[1])*110850)
            duration.append(times.get((line, frozenset((a, b))), round(40 + distance / (22 if line == "杭海城际铁路" else 15))))
        paths.append([line, [names.index(n) for n in row], duration])
    assert len({p[0] for p in paths}) == 13
    assert all((fare(a, b) == fare(b, a) and fare(a, b) >= (0 if a == b else 2)) for a in names for b in names)
    return dict(stations=[[n, *stations[n]] for n in names], services=paths, fares=base64.b64encode(fares).decode())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pbf")
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    data = build(args.pbf)
    args.output.write_text(json.dumps(data, ensure_ascii=False, separators=(",", ":")) + "\n")
    print(len(data["stations"]), "operating stations,", len(data["services"]), "services")
