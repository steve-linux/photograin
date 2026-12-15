#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""
Builds app/src/main/assets/basemap/world.pgmap, the offline world map of the Map tab, from
Natural Earth (public domain, https://www.naturalearthdata.com): land, lakes and country borders
at 1:110m (whole-world views) and 1:50m (closer views), plus populated places for labels.

Usage: build_basemap.py <folder with the Natural Earth GeoJSON files> <output file>

The files it reads come from https://github.com/nvkelso/natural-earth-vector/tree/master/geojson:
  ne_110m_land, ne_110m_lakes, ne_110m_admin_0_boundary_lines_land,
  ne_50m_land, ne_50m_lakes, ne_50m_admin_0_boundary_lines_land,
  ne_10m_populated_places_simple  (each as <name>.geojson)

The output is plain text, so it reads like any other source file (no binary in the repository):
  PGMAP 1                     header and format version
  G <kind> <detail>           a new group: kind L land, W lake, B border; detail 0 = 110m, 1 = 50m
  P <rings>                   a polygon of that many rings (the first is the outline, the rest holes)
  S                           a line (borders)
  <n> x y dx dy dx dy ...     one ring or line: n points, the first absolute, the others as deltas
  C <minzoom*10> x y <name>   a place: shown from that map zoom, at x y
x and y are Web Mercator coordinates scaled to 0..2^20 (2^20 is the whole world).
"""
import json
import math
import os
import sys

SCALE = 1 << 20
MAX_LAT = 85.05112878


def project(lon, lat):
    lat = max(-MAX_LAT, min(MAX_LAT, lat))
    x = (lon + 180.0) / 360.0
    s = math.sin(math.radians(lat))
    y = 0.5 - math.log((1 + s) / (1 - s)) / (4 * math.pi)
    return (min(SCALE - 1, max(0, int(round(x * SCALE)))), min(SCALE - 1, max(0, int(round(y * SCALE)))))


def ring(coords, closed):
    pts = []
    for lon, lat, *_ in coords:
        p = project(lon, lat)
        if not pts or pts[-1] != p:
            pts.append(p)
    if closed and len(pts) > 1 and pts[0] == pts[-1]:
        pts.pop()
    if len(pts) < (3 if closed else 2):
        return None
    out = [str(len(pts)), str(pts[0][0]), str(pts[0][1])]
    for (ax, ay), (bx, by) in zip(pts, pts[1:]):
        out.append(str(bx - ax))
        out.append(str(by - ay))
    return " ".join(out)


def features(folder, name):
    with open(os.path.join(folder, name + ".geojson"), encoding="utf-8") as f:
        return [ft for ft in json.load(f)["features"] if ft.get("geometry")]


def polygons(geometry):
    if geometry["type"] == "Polygon":
        return [geometry["coordinates"]]
    if geometry["type"] == "MultiPolygon":
        return geometry["coordinates"]
    return []


def lines(geometry):
    if geometry["type"] == "LineString":
        return [geometry["coordinates"]]
    if geometry["type"] == "MultiLineString":
        return geometry["coordinates"]
    return []


def main(folder, target):
    out = ["PGMAP 1", "# Made with Natural Earth (public domain). Built by tools/basemap/build_basemap.py."]
    for detail, scale in ((0, "110m"), (1, "50m")):
        for kind, layer in (("L", "land"), ("W", "lakes")):
            out.append(f"G {kind} {detail}")
            for ft in features(folder, f"ne_{scale}_{layer}"):
                for poly in polygons(ft["geometry"]):
                    rings = [r for r in (ring(c, True) for c in poly) if r]
                    # A polygon whose outline vanishes at this precision is dropped with its holes.
                    if rings and ring(poly[0], True):
                        out.append(f"P {len(rings)}")
                        out.extend(rings)
        out.append(f"G B {detail}")
        for ft in features(folder, f"ne_{scale}_admin_0_boundary_lines_land"):
            for line in lines(ft["geometry"]):
                r = ring(line, False)
                if r:
                    out.append("S")
                    out.append(r)
    places = features(folder, "ne_10m_populated_places_simple")
    # Bigger places first, so a reader that keeps the first label of a crowded spot keeps the right one.
    places.sort(key=lambda ft: (ft["properties"].get("min_zoom") or 10, -(ft["properties"].get("pop_max") or 0)))
    for ft in places:
        p = ft["properties"]
        name = (p.get("name") or "").replace("\n", " ").strip()
        if not name:
            continue
        lon, lat = ft["geometry"]["coordinates"][:2]
        x, y = project(lon, lat)
        out.append(f"C {int(round((p.get('min_zoom') or 10) * 10))} {x} {y} {name}")
    os.makedirs(os.path.dirname(target) or ".", exist_ok=True)
    with open(target, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(out) + "\n")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
