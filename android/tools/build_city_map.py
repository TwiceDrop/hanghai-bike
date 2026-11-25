"""Build the two-city offline map from an OSM PBF, or reindex its existing SQLite archive."""
import argparse
import gzip
import heapq
import json
import math
import shutil
import sqlite3
import struct
import tempfile
import unicodedata
from contextlib import closing
from functools import lru_cache
from pathlib import Path

CITIES = {3221112: "杭州", 4590545: "海宁"}


def geometry(hex_wkb):
    import shapely

    return shapely.from_wkb(bytes.fromhex(hex_wkb))


def boundaries(pbf):
    import osmium
    import shapely

    wkb = osmium.geom.WKBFactory()
    cities = {}
    for obj in osmium.FileProcessor(pbf).with_areas(osmium.filter.IdFilter(CITIES.keys())).with_filter(osmium.filter.EntityFilter(osmium.osm.AREA)):
        if not obj.from_way() and obj.orig_id() in CITIES:
            geom = geometry(wkb.create_multipolygon(obj))
            if not geom.is_valid:
                geom = shapely.make_valid(geom)
            shapely.prepare(geom)
            cities[CITIES[obj.orig_id()]] = geom
    if set(cities) != set(CITIES.values()):
        raise ValueError("PBF does not contain both complete municipal boundaries")
    return cities


def norm(s):
    return "".join(c for c in unicodedata.normalize("NFKC", s).lower() if c.isalnum())


@lru_cache(maxsize=65536)
def phonetic(s):
    from pypinyin import lazy_pinyin

    parts = lazy_pinyin(s)
    return norm("".join(parts)), norm("".join(p[0] for p in parts if p))


def names(tags):
    primary = next((tags.get(k) for k in ("name:zh-Hans", "name:zh", "name", "official_name", "short_name", "loc_name") if tags.get(k)), "")
    address = "".join(tags.get("addr:" + k, "") for k in ("city", "district", "street", "housenumber"))
    aliases = [v for k, v in (tags.items() if isinstance(tags,dict) else tags) if k.startswith("name:") or k in ("name", "alt_name", "short_name", "official_name", "old_name", "loc_name", "ref")]
    if not primary and tags.get("addr:housenumber") and tags.get("addr:street"):
        primary = address
    return primary, address, aliases


def category(t):
    if "place" in t or "boundary" in t: return "行政地名", 6
    if t.get("railway") in ("station", "halt", "subway_entrance") or "public_transport" in t or t.get("highway") == "bus_stop": return "交通", 5
    if "tourism" in t or "historic" in t or "leisure" in t: return "景点休闲", 4
    if "shop" in t: return "商铺", 3
    if "amenity" in t or "office" in t or "healthcare" in t: return "生活服务", 3
    if "highway" in t: return "道路", 2
    if "building" in t or t.get("landuse") == "residential": return "建筑小区", 2
    if "natural" in t or "waterway" in t: return "自然地名", 2
    return "地点", 1


# Display a feature's mapped use when the source supplies no proper name.
USES = {
    "toilets":"公共厕所", "parking":"停车场", "bicycle_parking":"自行车停车点", "bicycle_rental":"公共自行车",
    "bench":"长椅", "drinking_water":"饮水点", "shelter":"休息亭", "waste_basket":"垃圾桶",
    "restaurant":"餐厅", "fast_food":"快餐店", "cafe":"咖啡馆", "pharmacy":"药店", "clinic":"诊所",
    "hospital":"医院", "school":"学校", "university":"大学", "library":"图书馆", "atm":"取款机",
    "bank":"银行", "fuel":"加油站", "charging_station":"充电站", "post_box":"邮筒",
    "supermarket":"超市", "convenience":"便利店", "bakery":"面包店", "hotel":"酒店", "museum":"博物馆",
    "attraction":"景点", "viewpoint":"观景点", "park":"公园", "playground":"游乐场",
    "bus_stop":"公交站", "platform":"站台", "station":"车站", "subway_entrance":"地铁出入口",
}

def style(t, area):
    if t.get("natural") in ("water", "bay") or "water" in t: return (1 if area else 5), 0
    if "waterway" in t: return 5, 1 if t.get("waterway") in ("river", "canal") else 3
    if t.get("boundary"): return 12, 0 if t.get("admin_level") in ("5", "6") else 2
    if "building" in t or "building:part" in t: return 4, 4
    if "highway" in t:
        h = t.get("highway")
        if h in ("motorway", "trunk", "primary"): return 10, 0
        if h in ("secondary", "tertiary"): return 9, 1
        if h in ("footway", "path", "steps", "pedestrian"): return 7, 3
        if h == "cycleway": return 8, 2
        return 6, 3
    if "railway" in t: return 11, 1
    if area:
        if t.get("natural") in ("wood", "grassland", "scrub") or t.get("landuse") in ("forest", "grass", "meadow") or "leisure" in t: return 2, 1
        return 3, 2
    return 0, 4


def pieces(g):
    if g.is_empty: return
    if g.geom_type == "Polygon":
        yield [g.exterior.coords] + [ring.coords for ring in g.interiors]
    elif g.geom_type in ("LineString", "LinearRing"):
        yield [g.coords]
    elif hasattr(g, "geoms"):
        for child in g.geoms:
            yield from pieces(child)


def encode(parts):
    buff = bytearray()
    def varint(n):
        while n >= 128:
            buff.append(128 | (n & 127))
            n >>= 7
        buff.append(n)
    for ring in parts:
        varint(len(ring))
        last_x = last_y = 0
        for x, y in ring:
            x, y = round(x*1e6), round(y*1e6)
            for d in (x-last_x, y-last_y):
                varint((d << 1) ^ (d >> 31))
            last_x, last_y = x, y
    return buff


def setup(db):
    db.executescript("""
        PRAGMA journal_mode=OFF;
        PRAGMA synchronous=OFF;
        CREATE TABLE features(kind INTEGER, detail INTEGER, geom BLOB, coarse BLOB, west REAL, east REAL, south REAL, north REAL);
        CREATE TABLE tiles(x INTEGER, y INTEGER, detail INTEGER, id INTEGER, PRIMARY KEY(x,y,detail,id)) WITHOUT ROWID;
        CREATE TABLE places(id INTEGER PRIMARY KEY, source TEXT UNIQUE, name TEXT, city TEXT,
             category TEXT, address TEXT, lon REAL, lat REAL, priority INTEGER, aliases TEXT, roman TEXT);

        CREATE TABLE words(gram TEXT PRIMARY KEY, postings BLOB) WITHOUT ROWID;
        CREATE TABLE syllables(ch TEXT PRIMARY KEY, spelling TEXT) WITHOUT ROWID;
    """)


def grams(words):
    terms = set()
    for word in words:
        for width in (1, 2):
            terms.update(word[i:i+width] for i in range(len(word)-width+1))
    return terms


def build_short_prefixes(db):
    # Bound device work for very common first keystrokes, while keeping the full postings
    # for longer queries. Keep exact names ahead of prefixes in each city's shortlist.
    common = {gram for gram, ids in db.execute("SELECT gram,postings FROM words")
              if len(ids) > 3000 and sum(b < 128 for b in ids) > 3000}
    best = {}
    for row, city, name, aliases, roman, priority in db.execute(
            "SELECT id,city,name,aliases,roman,priority FROM places ORDER BY id"):
        scores = {}
        for terms, rank in (([norm(name)], 0), (aliases.split("|"), 1), (roman.split("|"), 2)):
            for word in terms:
                for width in (1, 2):
                    prefix = word[:width]
                    if prefix in common:
                        value = rank if prefix == word else 3 + rank
                        scores[prefix] = min(value, scores.get(prefix, 6))
        for prefix, rank in scores.items():
            heap = best.setdefault((prefix, city), [])
            item = (-rank, priority, -len(name), -row)
            if len(heap) < 240:
                heapq.heappush(heap, item)
            elif item > heap[0]:
                heapq.heapreplace(heap, item)
    db.execute("CREATE TABLE short_prefix(gram TEXT,city TEXT,id INTEGER,PRIMARY KEY(gram,city,id)) WITHOUT ROWID")
    db.executemany("INSERT INTO short_prefix VALUES(?,?,?)",
                   ((gram, city, -item[-1]) for (gram, city), rows in best.items() for item in rows))


def finish_index(db):
    # Delta-coded row ids keep both Chinese fragments and phonetic fragments small.
    previous = {}
    postings = {}
    characters = set()
    for row, aliases, roman in db.execute("SELECT id,aliases,roman FROM places ORDER BY id"):
        characters.update(c for c in aliases if "\u3400" <= c <= "\u9fff")
        for gram in grams(aliases.split("|") + roman.split("|")):
            delta = row - previous.get(gram, 0)
            previous[gram] = row
            buf = postings.setdefault(gram,bytearray())
            while delta >= 128:
                buf.append(128 | (delta & 127))
                delta >>= 7
            buf.append(delta)
    db.executemany("INSERT INTO words VALUES(?,?)", sorted(postings.items()))
    db.executemany("INSERT INTO syllables VALUES(?,?)", [(c,phonetic(c)[0]) for c in sorted(characters)])
    build_short_prefixes(db)
    optimize_indexes(db)


def optimize_indexes(db):
    # tiles.id refers to the implicit features.rowid, which VACUUM can renumber.
    bounds_sql = "SELECT min(rowid), max(rowid) FROM features"
    feature_ids = db.execute(bounds_sql).fetchone()
    db.executescript("""
        DROP INDEX IF EXISTS label_lon;
        CREATE INDEX IF NOT EXISTS label_lon_lat ON places(lon, lat, priority);
        ANALYZE;
        PRAGMA user_version=2;
        VACUUM;
    """)
    if db.execute(bounds_sql).fetchone() != feature_ids:
        raise ValueError("VACUUM renumbered feature IDs referenced by tiles")
    if db.execute("PRAGMA main.quick_check").fetchone() != ("ok",):
        raise ValueError("invalid city database")


def make_handler(db, cities):
    import osmium
    import shapely
    from shapely.geometry import LineString, Point, Polygon

    wkb = osmium.geom.WKBFactory()

    class CityMap(osmium.SimpleHandler):
        def __init__(self, db, cities):
            super().__init__()
            self.db, self.cities = db, cities
            self.region = shapely.union_all(list(cities.values()))
            shapely.prepare(self.region)
            self.way_points = {}
            self.node_points = {}
            self.relations = {}

        def city(self, p):
            return next((c for c, poly in self.cities.items() if poly.covers(p)), None)

        def place(self, key, tags, p):
            name, address, alias = names(tags)
            use = next((tags.get(k) for k in ("amenity","shop","tourism","leisure","public_transport","railway","highway") if tags.get(k)), "")
            kind = USES.get(use)
            if kind: alias.append(kind)
            if not name and (kind or any(k in tags for k in ("amenity","shop","tourism","office","leisure"))):
                kind = kind or category(tags)[0]
                name = f"{kind}（{address or format(p.y,'.5f') + ', ' + format(p.x,'.5f')}）"
            if name: self.record(key, name, address, alias, *category(tags), p)

        def record(self, key, name, address, aliases, category_name, priority, p, service_city=None):
            city = service_city or self.city(p)
            if not city: return
            terms = list(dict.fromkeys(filter(None, map(norm, [name, *aliases, address, category_name]))))
            roman = list(dict.fromkeys(item for a in [name, *aliases] for item in phonetic(a) if item))
            self.db.execute("INSERT OR IGNORE INTO places(source,name,city,category,address,lon,lat,priority,aliases,roman) VALUES(?,?,?,?,?,?,?,?,?,?)",
                                  (key, name, city, category_name, address, p.x, p.y, priority, "|".join(terms), "|".join(roman)))

        def node(self, n):
            if not n.tags or not n.location.valid(): return
            p = Point(n.location.lon, n.location.lat)
            if self.region.covers(p):
                self.node_points[n.id] = (p.x,p.y)
                self.place("n"+str(n.id), n.tags, p)

        def clipped(self, geom):
            if not self.region.intersects(geom): return None
            if self.region.covers(geom): return geom
            return self.region.intersection(geom if geom.is_valid else shapely.make_valid(geom))

        def draw(self, geom, tags, area):
            kind, detail = style(tags,area)
            for part in pieces(geom):
                shape = LineString(part[0])
                w,s,e,n = shape.bounds
                coarse = None
                if detail < 3 and sum(map(len,part)) > 8:
                    coarse = encode([LineString(ring).simplify(0.00045).coords for ring in part])
                i = self.db.execute("INSERT INTO features VALUES(?,?,?,?,?,?,?,?)",
                                    (kind,detail,encode(part),coarse,w,e,s,n)).lastrowid
                self.db.executemany("INSERT INTO tiles VALUES(?,?,?,?)",
                    ((x,y,detail,i) for x in range(math.floor(w*40),math.floor(e*40)+1)
                                    for y in range(math.floor(s*40),math.floor(n*40)+1)))

        def way(self, w):
            try: line = geometry(wkb.create_linestring(w))
            except (RuntimeError,ValueError): return
            g = self.clipped(line)
            area = w.is_closed() and (w.tags.get("area") == "yes" or not ("highway" in w.tags or "railway" in w.tags)
                      and any(tag in w.tags for tag in ("building","building:part","landuse","natural","leisure","amenity","water")))
            if area:
                polygon = Polygon(line.coords)
                g = self.clipped(polygon if polygon.is_valid else shapely.make_valid(polygon))
            if g is None or g.is_empty: return
            p = g.representative_point() if area or g.geom_type not in ("LineString","MultiLineString") else g.interpolate(.5, normalized=True)
            self.way_points[w.id] = (p.x,p.y)
            if w.tags:
                self.draw(g,w.tags,area)
                self.place("w"+str(w.id), w.tags, p)

        def area(self, a):
            if a.from_way(): return
            try: geom = geometry(wkb.create_multipolygon(a))
            except (RuntimeError,ValueError): return
            g = self.clipped(geom if geom.is_valid else shapely.make_valid(geom))
            if g is None or g.is_empty: return
            self.draw(g,a.tags,True)
            self.place("r"+str(a.orig_id()),a.tags,g.representative_point())

        def relation(self, rel):
            if not names(rel.tags)[0]: return
            members = sorted(rel.members, key=lambda m: m.role not in ("label","admin_centre","stop"))
            self.relations[rel.id] = dict(rel.tags), [(m.type,m.ref) for m in members]

        def finish_relations(self):
            positions = {"n":self.node_points, "w":self.way_points, "r":{}}
            pending = self.relations
            while pending:
                unresolved = {}
                for i,(tags,members) in pending.items():
                    pos = next((positions[t][ref] for t,ref in members if ref in positions[t]),None)
                    if pos:
                        positions["r"][i] = pos
                        self.place("r"+str(i),tags,Point(pos))
                    else: unresolved[i] = tags,members
                if len(unresolved) == len(pending): break
                pending = unresolved

    return CityMap(db, cities)


def add_stations(handler, rows):
    from shapely.geometry import Point

    # The operator's city can differ from the municipal boundary at a transfer.
    signs = {"hn:500000239":"海宁高铁西站 B", "hn:500000240":"海宁高铁西站 A", "hn:500000317":"南大街南（海宁侧）"}
    for row in rows:
        if not row["inactive"]:
            handler.record(row["id"],signs.get(row["id"],row["name"]),row["address"],
                [row["name"],row["number"] or ""],"公共自行车",5,Point(row["lon"],row["lat"]),row["city"])


def write_archive(dbfile, output):
    with dbfile.open("rb") as src, output.open("wb") as raw:
        with gzip.GzipFile(fileobj=raw, mode="wb", mtime=0, filename="") as out:
            shutil.copyfileobj(src, out)


def reindex(archive):
    # Stage beside the original so the final replacement is atomic even on another filesystem.
    with tempfile.TemporaryDirectory(dir=archive.parent) as tmp:
        dbfile = Path(tmp) / "cities.sqlite"
        with gzip.open(archive, "rb") as src, dbfile.open("wb") as dest:
            shutil.copyfileobj(src, dest)
        with closing(sqlite3.connect(dbfile)) as db:
            optimize_indexes(db)
        staged = Path(tmp) / "cities.sqlite.gz"
        write_archive(dbfile, staged)
        shutil.copymode(archive, staged)
        staged.replace(archive)


def build(pbf, stations, output):
    cities = boundaries(pbf)
    print("City bounds:", {k:v.bounds for k,v in cities.items()}, flush=True)
    with tempfile.TemporaryDirectory() as tmp:
        dbfile = Path(tmp) / "cities.sqlite"
        with closing(sqlite3.connect(dbfile)) as db:
            setup(db)
            handler = make_handler(db, cities)
            handler.apply_file(pbf, locations=True, idx="flex_mem")
            handler.finish_relations()
            add_stations(handler, json.loads(stations.read_bytes())["stations"])
            finish_index(db)
            print("Places per city:", db.execute("SELECT city,count(*) FROM places GROUP BY city").fetchall())
            print("Map geometries:", db.execute("SELECT count(*) FROM features").fetchone())
        write_archive(dbfile, output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reindex", type=Path, metavar="cities.sqlite.gz",
                        help="upgrade the indexes and statistics in an existing archive in place")
    parser.add_argument("pbf", nargs="?")
    parser.add_argument("stations", type=Path, nargs="?")
    parser.add_argument("output", type=Path, nargs="?")
    args = parser.parse_args()
    if args.reindex is not None:
        if any((args.pbf, args.stations, args.output)):
            parser.error("--reindex cannot be combined with pbf stations output")
        reindex(args.reindex)
    else:
        if not all((args.pbf, args.stations, args.output)):
            parser.error("provide pbf stations output, or --reindex cities.sqlite.gz")
        build(args.pbf, args.stations, args.output)
