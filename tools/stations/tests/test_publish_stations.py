import contextlib
import hashlib
import io
import json
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import uuid
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import publish_stations as tool
from station_contract import check_report, issue_report, read_catalog

DATE = "2026-01-01T00:00:00Z"
NEXT = "2026-01-02T02:00:00Z"
LATER = "2026-01-03T03:00:00Z"


def site(name, lon, number=None):
    return dict(lon_e7=lon, lat_e7=304000000, name=name, number=number, address="杭州")


STATION = site("原站", 1202000000, "0001")
RETIREE = site("路口", 1202100000)
NEW = site("街角", 1202000100, "0002")


def index_bytes():
    def text(s):
        raw = s.encode()
        return struct.pack(">I", len(raw)) + raw
    raw = bytearray(struct.pack(">4sI", b"HST1", 2))
    for sid, s in [("hz:101", STATION), ("hz:107", RETIREE)]:
        for value in (sid, s["name"], "杭州", s["number"] or "", "2026-01-01", s["address"]):
            raw.extend(text(value))
        raw.extend(struct.pack(">dd??", s["lon_e7"] / 1e7, s["lat_e7"] / 1e7, True, False))
    return raw + text("hz:101") + text("hz:107") + text("hz:101") + text("hz:107")


class PublisherTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.tmp = Path(temp.name)
        self.root = self.tmp / "data"
        self.root.mkdir()
        self.idx = self.tmp / "stations.idx"
        self.idx.write_bytes(index_bytes())
        self.base = hashlib.sha256(self.idx.read_bytes()).hexdigest()
        self.stationdir = self.root / "docs/stations" / self.base
        self.journals = self.root / tool.REVIEWS / self.base
        tool.initialize(self.root, self.base, self.idx, DATE)

    def report(self, kind="add", sid=None, orig=None, new=NEW, v=0):
        return dict(schema_version=1, report_id=str(uuid.uuid4()), type=kind, base_id=self.base,
                    base_version=v, station_id=sid, crs="WGS84", original=orig, proposed=new, note="现场核对")

    def body(self, issue, report):
        path = self.tmp / f"issue-{issue}.md"
        path.write_text("杭州公共自行车站点上报，请核对以下现场信息。\n\n```json\n" +
                        json.dumps(report, ensure_ascii=False) + "\n```", encoding="utf-8")
        return path

    def publish(self, *reports, when=NEXT):
        issues = [(n, self.body(n, r)) for n, r in reports]
        with contextlib.redirect_stdout(io.StringIO()):
            return tool.publish(self.root, self.base, self.idx, issues, "维护者", "现场依据与邻站已核对", when)

    def git(self, *args):
        return subprocess.check_output(["git", "-c", "user.name=Test", "-c", "user.email=test@example.org",
                                        *args], cwd=self.root).decode().strip()

    def checkpoint(self):
        self.git("init", "-q")
        self.git("add", "docs", str(tool.REVIEWS), str(tool.BASELINES))
        self.git("commit", "-qm", "trusted snapshot")
        return self.git("rev-parse", "HEAD")

    def manifest(self):
        return json.loads((self.stationdir / "manifest.json").read_bytes())

    def verified_package(self, descriptor):
        # Independent consumer: follow only manifest paths and verify the actual downloaded bytes.
        raw = (self.stationdir / descriptor["path"]).read_bytes()
        self.assertEqual((len(raw), hashlib.sha256(raw).hexdigest()), (descriptor["bytes"], descriptor["sha256"]))
        obj = json.loads(raw)
        self.assertEqual((obj["base_id"], obj["from_version"], obj["to_version"]),
                         (self.base, descriptor.get("from_version"), descriptor["to_version"]))
        return obj["changes"]

    def test_two_versions_replay_from_v0_with_add_move_retire(self):
        self.assertEqual(self.manifest()["latest_version"], 0)
        self.assertEqual(self.verified_package(self.manifest()["snapshot"]), [])
        self.assertEqual(self.manifest()["deltas"], [])
        added = self.report()
        moved = self.report("move", "hz:101", STATION, dict(STATION, lon_e7=1202011111))
        self.assertEqual(self.publish((12, added), (13, moved)), 1)
        first = self.manifest()
        changes = self.verified_package(first["deltas"][0])
        ugc = next(c for c in changes if c["station_id"] != "hz:101")
        self.assertEqual(uuid.UUID(ugc["station_id"].removeprefix("hz:ugc:")).version, 4)
        self.assertEqual(ugc["station"]["number"], "0002")
        self.assertEqual(self.verified_package(first["snapshot"]), changes)
        trusted = self.checkpoint()
        corrected = self.report("correct", ugc["station_id"], NEW, dict(NEW, name="街角东"), v=1)
        retire = self.report("retire", "hz:107", RETIREE, None)  # older report, original still current
        self.assertEqual(self.publish((14, retire), (15, corrected), when=LATER), 2)
        tool.guard_history(self.root, trusted)
        second = self.manifest()
        self.assertEqual(second["deltas"][0], first["deltas"][0])
        self.assertEqual([d["from_version"] for d in second["deltas"]], [0, 1])
        state = {}
        for d in second["deltas"]:
            for c in self.verified_package(d):
                state[c["station_id"]] = c
        self.assertEqual(list(sorted(state.values(), key=lambda c: c["station_id"])),
                         self.verified_package(second["snapshot"]))
        self.assertEqual(state["hz:107"], {"op": "retire", "station_id": "hz:107"})
        self.assertEqual(state["hz:101"]["station"]["lon_e7"], 1202011111)
        self.assertEqual(state[ugc["station_id"]]["station"]["name"], "街角东")
        self.assertEqual(tool.validate(self.root)[self.base].overlay, state)

    def test_markdown_contract_and_malformed_inputs(self):
        report = self.report()
        raw = self.body(1, report).read_bytes().replace(b"\n", b"\r\n")
        self.assertEqual(issue_report(raw), report)
        for bad in [raw + b"\n" + raw, b"no json", raw.replace(b'"WGS84"', b'"GCJ02"'),
                    raw.replace(b'"schema_version": 1', b'"schema_version": 1,"schema_version": 1'),
                    raw.replace(b"1202000100", b"120.2"), raw.replace(b"1202000100", b"true"),
                    raw.replace(b"304000000", b"456000000"), raw.replace(b"null", b"NaN"),
                    raw.replace(b"0002", b"\xff")]:
            with self.subTest(raw=bad), self.assertRaises(ValueError):
                issue_report(bad)

    def test_report_type_rules(self):
        bad = [self.report("retire", "hz:101", STATION, STATION),
               self.report("move", "hz:101", STATION, STATION),
               self.report("correct", "hz:101", STATION, NEW),
               self.report("retire", "hn:1", STATION, None),
               dict(self.report("retire", "hz:101", STATION, None), note=" "),
               dict(self.report(), report_id="not-a-uuid")]
        for report in bad:
            with self.subTest(report=report), self.assertRaises(ValueError):
                check_report(report)

    def test_neighbors_use_effective_overlay_and_preserve_leading_zeros(self):
        self.publish((1, self.report("retire", "hz:107", RETIREE, None)), (2, self.report()))
        state = tool.validate(self.root)[self.base]
        active = tool.active_stations(state, self.idx)
        matches = tool.inspect_report(state, active, self.report())
        self.assertNotIn("hz:107", active)
        self.assertEqual(len(matches), 2)
        self.assertEqual(matches[0]["reasons"], ["100 米内", "同名", "同站号"])
        self.assertEqual(matches[1]["station_id"], "hz:101")
        self.assertEqual(matches[1]["reasons"], ["100 米内"])

    def test_conflicts_and_failed_batch_leave_head_unchanged(self):
        add = self.report()
        self.publish((1, add))
        before = self.manifest()
        for changes in [[(2, add)], [(1, self.report())], [(3, self.report(v=2))],
                        [(3, dict(self.report(), base_id="f" * 64))],
                        [(3, self.report("retire", "hz:102", RETIREE, None))],
                        [(3, self.report("retire", "hz:101", NEW, None))],
                        [(3, self.report()), (4, self.report("retire", "hz:5555", RETIREE, None))]]:
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                self.publish(*changes)
        self.assertEqual(self.manifest(), before)
        self.assertFalse((self.journals / "v2.json").exists())
        with self.assertRaises(ValueError):
            read_catalog(self.idx, "0" * 64)

    def test_rejects_corrupt_package_even_if_manifest_rehashed(self):
        self.publish((1, self.report()))
        manifest = self.manifest()
        for kind, descriptor in [("delta", manifest["deltas"][0]), ("snapshot", manifest["snapshot"])]:
            with self.subTest(kind=kind):
                path = self.stationdir / descriptor["path"]
                original = path.read_bytes()
                altered = original.replace(b"1202000100", b"1300000000")
                path.write_bytes(altered)
                wrong = self.manifest()
                ref = wrong["snapshot"] if kind == "snapshot" else wrong["deltas"][0]
                ref.update(bytes=len(altered), sha256=hashlib.sha256(altered).hexdigest())
                (self.stationdir / "manifest.json").write_bytes(tool.encode(wrong))
                with self.assertRaises(ValueError):
                    tool.validate(self.root)
                path.write_bytes(original)
                (self.stationdir / "manifest.json").write_bytes(tool.encode(manifest))
        for key, bad in [("sha256", "0" * 64), ("bytes", True), ("path", "../elsewhere")]:
            wrong = self.manifest()
            wrong["snapshot"][key] = bad
            (self.stationdir / "manifest.json").write_bytes(tool.encode(wrong))
            with self.assertRaises(ValueError):
                tool.validate(self.root)
            (self.stationdir / "manifest.json").write_bytes(tool.encode(manifest))

    def test_trusted_git_stops_even_coordinated_history_rewrite(self):
        self.publish((1, self.report()))
        trusted = self.checkpoint()
        # Rewrite the journal AND regenerate every payload and descriptor so replay alone passes.
        journal = self.journals / "v1.json"
        review = json.loads(journal.read_bytes())
        review["approvals"][0]["report"]["proposed"]["name"] = "改写"
        journal.write_bytes(tool.encode(review))
        state = tool.baseline_state(self.base, json.loads((self.root / tool.BASELINES / f"{self.base}.json").read_bytes()))
        for path, raw in tool.advance(state, review).items():
            (self.root / path).write_bytes(raw)
        tool.validate(self.root)
        with self.assertRaises(ValueError):
            tool.guard_history(self.root, trusted)

    def test_deleted_snapshot_or_baseline_and_same_version_manifest_rejected(self):
        self.publish((1, self.report()))
        trusted = self.checkpoint()
        path = self.stationdir / "manifest.json"
        original = path.read_bytes()
        path.write_bytes(original + b" ")
        with self.assertRaises(ValueError):
            tool.guard_history(self.root, trusted)
        path.write_bytes(original)
        (self.stationdir / "snapshots/v0.json").unlink()
        with self.assertRaises(ValueError):
            tool.guard_history(self.root, trusted)
        with self.assertRaises(ValueError):
            tool.validate(self.root)
        shutil.rmtree(self.stationdir)
        with self.assertRaises(ValueError):
            tool.guard_history(self.root, trusted)

    def test_old_snapshot_is_checked_after_newer_release(self):
        self.publish((1, self.report()))
        self.publish((2, self.report("retire", "hz:107", RETIREE, None)), when=LATER)
        snapshot = self.stationdir / "snapshots/v1.json"
        snapshot.write_bytes(snapshot.read_bytes() + b" ")
        with self.assertRaisesRegex(ValueError, "snapshots/v1"):
            tool.validate(self.root)

    def test_initialize_twice_or_delete_baseline(self):
        self.publish((1, self.report()))
        trusted = self.checkpoint()
        with self.assertRaises(ValueError):
            tool.initialize(self.root, self.base, self.idx, NEXT)
        (self.root / tool.BASELINES / f"{self.base}.json").unlink()
        with self.assertRaises(ValueError):
            tool.guard_history(self.root, trusted)
        with self.assertRaises(ValueError):
            tool.validate(self.root)

    def test_racing_publishers_allocate_successive_versions(self):
        reports = [(i, self.body(i, self.report())) for i in [1, 2]]
        with contextlib.redirect_stdout(io.StringIO()), ThreadPoolExecutor(max_workers=2) as pool:
            work = [pool.submit(tool.publish, self.root, self.base, self.idx, [item], "维护者", "核对", NEXT)
                    for item in reports]
            self.assertEqual(sorted(job.result() for job in work), [1, 2])
        self.assertEqual(len(tool.validate(self.root)[self.base].overlay), 2)


if __name__ == "__main__":
    unittest.main()
