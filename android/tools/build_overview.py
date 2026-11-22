"""Bake the regional OSM backdrop for the Android overview using Pillow."""
import argparse
import gzip
from pathlib import Path
import shutil
import sqlite3
import tempfile

from PIL import Image, ImageDraw

# Same WGS84 rectangle as the overview raster in RouteMap.kt.
WEST, SOUTH, EAST, NORTH = 118.20, 28.98, 121.15, 30.82
WIDTH, HEIGHT = 1920, 1382
DAY = ["#eaf0e6", "#d4e4cc", "#bbdce5", "#a4cbd5", "#e0d6ac", "#d0ba8c", "#adb9a8"]
NIGHT = ["#222e29", "#304735", "#2c4d59", "#375969", "#585944", "#71674d", "#46554c"]


def rings(blob):
    data = iter(blob)

    def uint(first):
        value, shift = first & 127, 7
        while first & 128:
            first = next(data)
            value |= (first & 127) << shift
            shift += 7
        return value

    for first in data:
        n = uint(first)
        lon = lat = 0
        points = []
        for _ in range(n):
            dx, dy = uint(next(data)), uint(next(data))
            lon += (dx >> 1) ^ -(dx & 1)
            lat += (dy >> 1) ^ -(dy & 1)
            points.append((round((lon / 1e6 - WEST) * WIDTH / (EAST - WEST)),
                           round((NORTH - lat / 1e6) * HEIGHT / (NORTH - SOUTH))))
        if len(points) > 1:
            yield points


def build(database, output):
    image = Image.new("P", (WIDTH, HEIGHT), 0)
    draw = ImageDraw.Draw(image)
    # Small polygons and minor streets are shown by the local vector layer at street scale.
    for kind, color, min_span in [(2,1,.012),(12,6,.13),(1,2,.003),(5,3,.012),(9,4,.007),(10,5,.001)]:
        for (blob,) in database.execute("""
            SELECT coalesce(coarse,geom) FROM features WHERE kind=?
                AND max(east-west,north-south)>=? ORDER BY rowid
        """, (kind, min_span)):
            for index, ring in enumerate(rings(blob)):
                if kind in (1, 2):
                    if len(ring) > 2:
                        draw.polygon(ring, fill=color if index == 0 else 0)
                else:
                    draw.line(ring, fill=color, width=1)
    for theme, colors in [("day", DAY), ("night", NIGHT)]:
        palette = bytes.fromhex("".join(c[1:] for c in colors))
        image.putpalette(palette)
        image.save(output / f"overview_{theme}.png", optimize=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cities_gz", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "cities.sqlite"
        with gzip.open(args.cities_gz) as src, path.open("wb") as dest:
            shutil.copyfileobj(src, dest)
        with sqlite3.connect(path) as database:
            build(database, args.output)
