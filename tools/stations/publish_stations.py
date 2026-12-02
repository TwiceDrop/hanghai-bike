#!/usr/bin/env python3
"""Review station Issues offline, release immutable Pages data, or verify a checkout."""
import argparse
import os
import re
import struct
import subprocess
import sys
import tempfile
import uuid
from contextlib import contextmanager
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path

from station_contract import (
    MANIFEST_LIMIT, PACKAGE_LIMIT, SITE, base_id, check_report, decode, digest, encode, fields,
    id_ranges, integer, issue_report, nearby, read_catalog, require, string, timestamp, uuid4,
)

CURRENT_BASE = "e7af3ffb964ffaf1c3d08714230a27f272755e657019435b0de99ba98f4d3934"
PUBLIC = Path("docs/stations")
REGISTRY = Path("station-data")
BASELINES = REGISTRY / "baselines"
REVIEWS = REGISTRY / "reviews"
REVIEW_KEEP = REVIEWS / ".gitkeep"


@dataclass
class Release:
    base: str
    ranges: list
    published_at: str
    version: int = 0
    deltas: list = field(default_factory=list)
    overlay: dict = field(default_factory=dict)  # Latest change per ID, including all tombstones.
    reports: set = field(default_factory=set)
    issues: set = field(default_factory=set)

    def has_base_station(self, sid):
        if not sid.startswith("hz:ugc:"):
            number = int(sid[3:])
            return any(lo <= number <= hi for lo, hi in self.ranges)
        return False


def public_files(state, changes=None):
    """Reconstruct the exact bytes the Android client will receive."""
    files = {}
    version = state.version

    def package(kind, ops, predecessor):
        path = f"{kind}s/v{version}.json"
        payload = encode(dict(schema_version=1, kind=kind, base_id=state.base, from_version=predecessor,
                              to_version=version, changes=ops))
        require(len(payload) <= PACKAGE_LIMIT, "包超过 Android 的 8 MiB 上限")
        files[path] = payload
        ref = dict(path=path, bytes=len(payload), sha256=digest(payload), to_version=version)
        if predecessor is not None:
            ref["from_version"] = predecessor
        return ref

    if changes is not None:
        state.deltas.append(package("delta", changes, version - 1))
    snapshot = package("snapshot", [state.overlay[sid] for sid in sorted(state.overlay)], None)
    manifest = dict(schema_version=1, base_id=state.base, latest_version=version, published_at=state.published_at,
                    deltas=state.deltas, snapshot=snapshot)
    files["manifest.json"] = encode(manifest)
    require(len(files["manifest.json"]) <= MANIFEST_LIMIT, "清单超过 Android 的 256 KiB 上限")
    return {PUBLIC / state.base / name: raw for name, raw in files.items()}


def baseline_state(base, registration):
    fields(registration, "schema_version base_id initialized_at active_hz_id_ranges")
    integer(registration["schema_version"], 1, 1)
    require(registration["base_id"] == base, "基线路径与记录不符")
    timestamp(registration["initialized_at"])
    ranges = registration["active_hz_id_ranges"]
    require(isinstance(ranges, list) and ranges, "需要杭州底表 ID 范围")
    last = -1
    for pair in ranges:
        require(isinstance(pair, list) and len(pair) == 2, "无效 ID 范围")
        low = integer(pair[0], max(1, last + 2))
        last = integer(pair[1], low)
    return Release(base, ranges, registration["initialized_at"])


def change_for(state, item):
    fields(item, "issue report station_id checked")
    issue = integer(item["issue"], 1)
    report = check_report(item["report"])
    require(report["report_id"] not in state.reports and issue not in state.issues, "重复上报或 Issue")
    require(report["base_id"] == state.base and report["base_version"] <= state.version,
            "错误基线或上报来自未来版本")
    sid = string(item["station_id"])
    checked = item["checked"]
    require(type(checked) is bool, "checked 必须是布尔值")
    old = state.overlay.get(sid)
    if report["type"] == "add":
        require(sid.startswith("hz:ugc:") and old is None and not checked, "新增站 ID 或核对标记无效")
        uuid4(sid.removeprefix("hz:ugc:"))
    else:
        require(sid == report["station_id"], "审核与上报的站 ID 不符")
        active = state.has_base_station(sid) if old is None else old["op"] == "upsert"
        require(active, "原站未收录或已撤销")
        if old:
            previous = old["station"]
            require(all(previous[k] == report["original"][k] for k in SITE.split()), "原站信息已变化，请重新核对")
            require(previous["checked"] == checked, "原站样本核对标记有误")
    state.reports.add(report["report_id"])
    state.issues.add(issue)
    if report["type"] == "retire":
        return dict(op="retire", station_id=sid)
    station = dict(**report["proposed"], operator="hz", aliases=[], source="field_review", checked=checked,
                   dock_count=None, source_date=None)
    return dict(op="upsert", station_id=sid, station=station)


def advance(state, release):
    fields(release, "schema_version base_id version published_at reviewer reason approvals")
    integer(release["schema_version"], 1, 1)
    require(release["base_id"] == state.base and integer(release["version"]) == state.version + 1,
            "审核记录的基线或版本有误")
    require(timestamp(release["published_at"]) >= timestamp(state.published_at), "发布时间倒退")
    string(release["reviewer"], True)
    string(release["reason"], True)
    approvals = release["approvals"]
    require(isinstance(approvals, list) and approvals, "每次发布至少需要一项审核")
    changes = {}
    for item in approvals:
        change = change_for(state, item)
        sid = change["station_id"]
        require(sid not in changes, "同一版本重复变更同一站")
        changes[sid] = change
    state.overlay.update(changes)
    state.version += 1
    state.published_at = release["published_at"]
    return public_files(state, [changes[sid] for sid in sorted(changes)])


def inventory(root, relative):
    folder = root / relative
    require(not folder.is_symlink(), f"禁止符号链接 {relative}")
    require(not folder.exists() or folder.is_dir(), f"需要目录 {relative}")
    result = set()
    for p in folder.rglob("*"):
        require(not p.is_symlink(), f"禁止符号链接 {p}")
        if not p.is_dir():
            require(p.is_file(), f"需要普通文件 {p}")
            result.add(p.relative_to(root))
    return result


def validate(root):
    require(not (root / "docs").is_symlink(), "docs 不得是符号链接")
    require(not (root / REGISTRY).is_symlink(), "station-data 不得是符号链接")
    bases = inventory(root, BASELINES)
    reviews = inventory(root, REVIEWS)
    reviews.discard(REVIEW_KEEP)
    actual = inventory(root, PUBLIC)
    require(bases, "缺少注册基线")
    expected_paths = set()
    states = {}

    def verify(files, latest):
        for path, expected in files.items():
            if path.name == "manifest.json" and not latest:
                continue
            require(path in actual and (root / path).stat().st_size == len(expected)
                    and (root / path).read_bytes() == expected, f"与审核重放结果不符（内容、大小或摘要） {path}")
            expected_paths.add(path)

    for entry in sorted(bases):
        base = base_id(entry.stem)
        require(entry == BASELINES / f"{base}.json", "无效基线位置")
        state = baseline_state(base, decode((root / entry).read_bytes()))
        states[base] = state
        directory = REVIEWS / base
        count = sum(p.parent == directory for p in reviews)
        verify(public_files(state), latest=count == 0)
        for version in range(1, count + 1):
            path = directory / f"v{version}.json"
            require(path in reviews, f"审核记录缺档 {path}")
            reviews.remove(path)
            files = advance(state, decode((root / path).read_bytes()))
            verify(files, latest=version == count)
    require(not reviews, f"多余审核记录 {reviews}")
    require(expected_paths == actual, f"多余分发文件 {actual - expected_paths}")
    return states


def guard_history(root, revision):
    require(re.fullmatch(r"[0-9a-f]{40}|[0-9a-f]{64}", revision), "需要可信基线 commit SHA")

    def git(*args):
        return subprocess.check_output(["git", *args], cwd=root)

    paths = git("diff", "--no-ext-diff", "--no-renames", "--diff-filter=DMRTUXB", "--name-only", "-z",
                revision, "--", str(BASELINES), str(REVIEWS), str(PUBLIC), "docs/.nojekyll")
    for name in paths.split(b'\0'):
        if not name:
            continue
        path = name.decode("utf-8")
        match = re.fullmatch(r"docs/stations/([0-9a-f]{64})/manifest\.json", path)
        require(match and (root / path).is_file() and not (root / path).is_symlink(), f"已发布历史被改写或删除 {path}")
        old = decode(git("show", f"{revision}:{path}"))
        new = decode((root / path).read_bytes())
        require(new["base_id"] == old["base_id"] == match[1]
                and integer(new["latest_version"]) > old["latest_version"]
                and new["deltas"][:len(old["deltas"])] == old["deltas"], f"清单回退或改写已发布版本 {path}")


@contextmanager
def writer(root):
    # Serialize local maintainers operating on the same checkout; OS releases this lock even on exit.
    registry = root / REGISTRY
    require(not registry.is_symlink(), "station-data 不得是符号链接")
    registry.mkdir(exist_ok=True)
    with (registry / ".station-publish.lock").open("a") as lock:
        if os.name == "nt":
            import msvcrt
            lock.seek(0)
            msvcrt.locking(lock.fileno(), msvcrt.LK_LOCK, 1)
        else:
            import fcntl
            fcntl.flock(lock, fcntl.LOCK_EX)
        yield


def install(root, files, head):
    """Stage on the same filesystem. Expose the new head only after all immutable files exist."""
    created = []
    with tempfile.TemporaryDirectory(dir=root) as tmp:
        stage = Path(tmp)
        for path, payload in files.items():
            target = stage / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(payload)
        try:
            for path in files:
                dest = root / path
                dest.parent.mkdir(parents=True, exist_ok=True)
                if path != head:
                    os.link(stage / path, dest)  # atomic create, never overwrite an immutable file
                    created.append(dest)
            os.replace(stage / head, root / head)
        except BaseException:
            for dest in reversed(created):
                dest.unlink()
            raise


def initialize(root, base, idx, when):
    catalog = read_catalog(idx, base_id(base))
    registration = dict(schema_version=1, base_id=base, initialized_at=when, active_hz_id_ranges=id_ranges(catalog))
    state = baseline_state(base, registration)
    with writer(root):
        if (root / BASELINES).exists():
            require(base not in validate(root), "基线已初始化")
        for path in (PUBLIC / base, REVIEWS / base):
            require(not (root / path).exists(), f"基线目录已存在 {path}")
        files = public_files(state)
        files[BASELINES / f"{base}.json"] = encode(registration)
        install(root, files, PUBLIC / base / "manifest.json")


def active_stations(state, idx):
    catalog = read_catalog(idx, state.base)
    require(id_ranges(catalog) == state.ranges, "注册表与本地底表 ID 不符")
    for sid, change in state.overlay.items():
        if change["op"] == "retire":
            catalog.pop(sid, None)
        else:
            catalog[sid] = change["station"]
    return catalog


def inspect_report(state, catalog, report):
    require(report["base_id"] == state.base and report["base_version"] <= state.version, "上报基线或版本不符")
    require(report["report_id"] not in state.reports, "上报已处理")
    if report["station_id"] is not None:
        previous = catalog.get(report["station_id"])
        require(previous and all(previous[k] == report["original"][k] for k in SITE.split()), "原站已变化或撤销")
    return nearby(catalog, report)


def publish(root, base, idx, issues, reviewer, reason, when):
    with writer(root):
        states = validate(root)
        require(base in states, "未注册的基线")
        state = states[base]
        catalog = active_stations(state, idx)
        approvals = []
        for issue, path in issues:
            report = issue_report(path.read_bytes())
            matches = inspect_report(state, catalog, report)
            print(f"Issue #{issue} 邻近或重名候选 {encode(matches).decode().strip()}")
            sid = report["station_id"] or f"hz:ugc:{uuid.uuid4()}"
            checked = catalog[sid]["checked"] if report["station_id"] else False
            approvals.append(dict(issue=issue, report=report, station_id=sid, checked=checked))
            # Include earlier items in the same batch when checking for nearby duplicates.
            if report["proposed"] is not None:
                catalog[sid] = dict(**report["proposed"], checked=checked)
            else:
                catalog.pop(sid)
        release = dict(schema_version=1, base_id=base, version=state.version + 1, published_at=when,
                       reviewer=reviewer, reason=reason, approvals=approvals)
        files = advance(state, release)
        files[REVIEWS / base / f"v{state.version}.json"] = encode(release)
        install(root, files, PUBLIC / base / "manifest.json")
        return state.version


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--root", type=Path, default=Path.cwd(), help="repository root")
    cli.add_argument("--base", type=base_id, default=CURRENT_BASE)
    commands = cli.add_subparsers(dest="command", required=True)
    init = commands.add_parser("init", help="initialize a verified baseline at v0")
    inspect = commands.add_parser("inspect", help="check an Issue and show candidate duplicates")
    inspect.add_argument("body", type=Path)
    release = commands.add_parser("publish", help="approve one or more Issues in a single new version")
    for sub in (init, inspect, release):
        sub.add_argument("--stations-idx", type=Path, required=True)
    release.add_argument("--report", nargs=2, metavar=("ISSUE_NUMBER", "BODY_FILE"), action="append", required=True)
    release.add_argument("--reviewer", required=True)
    release.add_argument("--reason", required=True)
    verify = commands.add_parser("validate", help="replay all releases and optionally protect Git history")
    verify.add_argument("--against", metavar="COMMIT")
    history = commands.add_parser("history", help="check append-only history with the trusted base tool")
    history.add_argument("--against", required=True, metavar="COMMIT")
    args = cli.parse_args()
    root = args.root.resolve()
    now = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    if args.command == "init":
        initialize(root, args.base, args.stations_idx, now)
    elif args.command == "inspect":
        state = validate(root).get(args.base)
        require(state, "未注册的基线")
        report = issue_report(args.body.read_bytes())
        matches = inspect_report(state, active_stations(state, args.stations_idx), report)
        print(encode(dict(report=report, current_version=state.version, candidates=matches)).decode(), end="")
    elif args.command == "publish":
        version = publish(root, args.base, args.stations_idx, [(int(n), Path(p)) for n, p in args.report],
                          args.reviewer, args.reason, now)
        print(f"已生成 v{version}；提交数据 PR 后由维护者合并发布。")
    else:
        if args.against:
            guard_history(root, args.against)
        if args.command == "validate":
            for state in validate(root).values():
                print(f"{state.base} v{state.version} OK；{len(state.deltas)} 个增量，{len(state.overlay)} 条累计覆盖")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, struct.error, subprocess.CalledProcessError) as error:
        sys.exit(f"校验失败：{error}")
