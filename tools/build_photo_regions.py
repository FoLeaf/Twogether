"""Build the offline region index used by PhotoRegions.kt.

Extract ok_geo.csv from the AreaCity archive named in the asset notice.
Tools are build-only: Python 3, shapely 2.2 and eviltransform 0.1.1.
Run from couple-app: python tools/build_photo_regions.py PATH/ok_geo.csv
"""
import csv
import struct
import sys
from pathlib import Path

from eviltransform import gcj2wgs
from shapely.geometry import LineString


def delta(buf, d):
    v = (d << 1) ^ (d >> 31)
    while v >= 128:
        buf.append((v & 127) | 128)
        v >>= 7
    buf.append(v)


def encode(points, label):
    # Input is GCJ-02. Store GPS boundaries to avoid SDK calls at lookup time.
    vertices = [gcj2wgs(lat, lon) for lon, lat in points]
    coords = [(round(lon * 10000), round(lat * 10000)) for lat, lon in vertices]
    x, y = zip(*coords)
    left, right, bottom, top = min(x), max(x), min(y), max(y)
    if right == left or top == bottom:
        return b''
    name = label.encode('utf8')
    buf = bytearray(name)
    x, y = left, bottom
    for lon, lat in coords:
        delta(buf, lon-x)
        delta(buf, lat-y)
        x, y = lon, lat
    return struct.pack('>iiiiiH', left, right, bottom, top, len(buf), len(name)) + buf


def build(src, dest):
    csv.field_size_limit(16 << 20)
    with open(src, encoding='utf-8-sig', newline='') as source, open(dest,'wb') as out:
        out.write(b'RGN1')
        # Read the finest available divisions first, then city and province fallback.
        for row in sorted(csv.DictReader(source), key=lambda r: -int(r['deep'])):
            if row['polygon'] == 'EMPTY':
                continue
            name = ' · '.join(dict.fromkeys(row['ext_path'].split()[-2:]))
            for ring in row['polygon'].split(';'):
                if '~' in ring:
                    raise ValueError('Unsupported holes in ' + name)
                vertices = [tuple(map(float, pos.split())) for pos in ring.split(',') if pos]
                if len(vertices) < 3:
                    continue
                line = LineString(vertices)
                x0,y0,x1,y1 = line.bounds
                tolerance = 0.00045 if (x1-x0)*(y1-y0) < 0.09 else 0.0012
                simple = line.simplify(tolerance, preserve_topology=False)
                if len(simple.coords) >= 4:
                    out.write(encode(simple.coords, name))


if __name__ == '__main__':
    build(sys.argv[1], 'app/src/main/assets/photo-regions.bin')
