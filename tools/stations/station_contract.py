"""Wire formats shared with StationReport.kt, StationUpdates.kt and Catalog.load."""
import hashlib
import io
import json
import math
import re
import struct
import uuid
from datetime import datetime, timezone

MANIFEST_LIMIT = 256 * 1024
PACKAGE_LIMIT = 8 * 1024 * 1024
BASE = re.compile(r"[0-9a-f]{64}")
LEGACY = re.compile(r"hz:[1-9][0-9]*")
SITE = "name number address lon_e7 lat_e7"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def fields(obj, names):
    require(isinstance(obj, dict) and set(obj) == set(names.split()), f"字段不符，需要 {names}")


def integer(value, low=0, high=2**63 - 1):
    require(type(value) is int and low <= value <= high, f"整数越界或类型错误 {value!r}")
    return value


def string(value, nonblank=False):
    require(isinstance(value, str) and (not nonblank or value.strip()), "文本为空或类型错误")
    value.encode("utf-8")  # Reject unpaired surrogates even when escaped in input JSON.
    return value


def decode(raw):
    def pairs(items):
        result = {}
        for key, value in items:
            require(key not in result, f"重复 JSON 字段 {key}")
            result[key] = value
        return result

    def invalid(token):
        raise ValueError(f"不支持的 JSON 数值 {token}")

    return json.loads(raw.decode("utf-8"), object_pairs_hook=pairs, parse_float=invalid, parse_constant=invalid)


def encode(value):
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2, allow_nan=False) + "\n").encode()


def digest(data):
    return hashlib.sha256(data).hexdigest()


def base_id(value):
    require(BASE.fullmatch(string(value)), "base_id 应为小写 SHA-256")
    return value


def uuid4(value):
    parsed = uuid.UUID(string(value))
    require(parsed.version == 4 and str(parsed) == value, "需要规范的小写 UUIDv4")


def timestamp(value):
    require(re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z", string(value)),
            "发布时间应为 UTC 整秒")
    return datetime.strptime(value, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)


def site(obj):
    fields(obj, SITE)
    string(obj["name"], True)
    string(obj["address"])
    if obj["number"] is not None:
        string(obj["number"], True)
    integer(obj["lon_e7"], 1_180_000_000, 1_211_500_000)
    integer(obj["lat_e7"], 289_800_000, 310_000_000)


def check_report(r):
    fields(r, "schema_version report_id type base_id base_version station_id crs original proposed note")
    integer(r["schema_version"], 1, 1)
    uuid4(r["report_id"])
    base_id(r["base_id"])
    integer(r["base_version"])
    require(r["crs"] == "WGS84", "只接受 WGS84 E7")
    note = string(r["note"])
    kind, old, new = r["type"], r["original"], r["proposed"]
    require(kind in ("add", "correct", "move", "retire"), "未知上报类型")
    if kind == "add":
        require(old is None and r["station_id"] is None, "新增不得绑定原站")
    else:
        sid = string(r["station_id"])
        if sid.startswith("hz:ugc:"):
            uuid4(sid.removeprefix("hz:ugc:"))
        else:
            require(LEGACY.fullmatch(sid), "只接受杭州站 ID")
        site(old)
    if kind == "retire":
        require(new is None and note.strip(), "撤销需要现场依据且 proposed 为 null")
    else:
        site(new)
        if old is not None:
            moved = any(old[k] != new[k] for k in ("lon_e7", "lat_e7"))
            require(moved == (kind == "move"), "纠错和搬迁的坐标变化不符")
            require(new != old or note.strip(), "没有纠错字段或说明")
    return r


def issue_report(raw):
    # gh issue view --json body --jq .body and Android's copy action both supply Markdown.
    if raw.lstrip().startswith(b"{"):
        return check_report(decode(raw))
    blocks = re.findall(rb"^```json[ \t]*\r?\n(.*?)^```[ \t]*\r?$", raw, re.M | re.S)
    require(len(blocks) == 1, "Issue 应包含唯一的 json 代码块")
    return check_report(decode(blocks[0]))


def read_catalog(path, expected):
    raw = path.read_bytes()
    require(digest(raw) == expected, "stations.idx SHA-256 与基线不符")
    stream = io.BytesIO(raw)

    def unpack(fmt):
        return struct.unpack(fmt, stream.read(struct.calcsize(fmt)))

    def text():
        size, = unpack(">I")
        data = stream.read(size)
        require(len(data) == size, "stations.idx 字段截断")
        return data.decode("utf-8")

    magic, count = unpack(">4sI")
    require(magic == b"HST1", "不支持的 stations.idx 头")
    stations = {}
    for _ in range(count):
        sid, name, city, number, _, address = (text() for _ in range(6))
        lon, lat, checked, inactive = unpack(">dd??")
        if city == "杭州" and not inactive:
            require(LEGACY.fullmatch(sid) and sid not in stations, "底表杭州站 ID 无效")
            stations[sid] = dict(name=name, number=number or None, address=address,
                                 lon_e7=math.floor(lon * 10**7 + 0.5), lat_e7=math.floor(lat * 10**7 + 0.5),
                                 checked=checked)
    for _ in range(4):
        text()
    require(not stream.read(1) and stations, "底表尾部或杭州站点集无效")
    return stations


def id_ranges(stations):
    ids = sorted(int(sid[3:]) for sid in stations)
    ranges = []
    for number in ids:
        if ranges and number == ranges[-1][1] + 1:
            ranges[-1][1] = number
        else:
            ranges.append([number, number])
    return ranges


def nearby(catalog, report):
    target = report["proposed"] or report["original"]
    matches = []
    for sid, s in catalog.items():
        if sid == report["station_id"]:
            continue
        dx = (s["lon_e7"] - target["lon_e7"]) * 0.00962
        dy = (s["lat_e7"] - target["lat_e7"]) * 0.011085
        metres = math.hypot(dx, dy)
        reasons = []
        if metres <= 100:
            reasons.append("100 米内")
        if s["name"].strip() == target["name"].strip():
            reasons.append("同名")
        if target["number"] and s["number"] == target["number"]:
            reasons.append("同站号")
        if reasons:
            matches.append(dict(station_id=sid, distance_m=round(metres), reasons=reasons,
                                **{key: s[key] for key in SITE.split()}))
    return sorted(matches, key=lambda match: (match["distance_m"], match["station_id"]))
