#!/usr/bin/env python3
"""Generate synthetic LUTs, pack a reference photo as UYVY and run one build."""
import argparse
from pathlib import Path
import subprocess

import numpy as np
from PIL import Image


def inputs(folder, jpeg):
    folder.mkdir(parents=True, exist_ok=True)
    with Image.open(jpeg) as source:
        for width, height in [(4912, 3264), (6000, 4000), (7952, 5304)]:
            path = folder / f'{width}x{height}.uyvy'
            if path.exists():
                continue
            pixels = np.asarray(source.resize((width, height), Image.Resampling.BILINEAR).convert('YCbCr'))
            with path.open('wb') as output:
                for y in range(height):
                    row = pixels[y]
                    packed = np.empty((width // 2, 4), dtype=np.uint8)
                    packed[:, ::2] = (row[::2, 1:].astype(np.uint16) + row[1::2, 1:] + 1) >> 1
                    packed[:, 1::2] = row[:, 0].reshape(-1, 2)
                    output.write(packed.tobytes())
    gamut = folder / 'yuv-gamut.uyvy'
    if not gamut.exists():
        chroma = np.arange(65536, dtype=np.uint16)
        y = np.arange(0, 256, 2, dtype=np.uint8)
        with gamut.open('wb') as output:
            for group in np.array_split(chroma, 256):
                packed = np.empty((len(group), len(y), 4), dtype=np.uint8)
                packed[:, :, 0] = group[:, None] >> 8
                packed[:, :, 1] = y
                packed[:, :, 2] = group[:, None] & 255
                packed[:, :, 3] = y + 1
                output.write(packed.tobytes())
    for n in (17, 33, 65):
        for extended in (False, True):
            path = folder / f'{n}-{int(extended)}.CUB'
            if path.exists():
                continue
            with path.open('w') as output:
                print(f'LUT_3D_SIZE {n}', file=output)
                if extended:
                    print('DOMAIN_MIN -0.15 0.123 -0.234\nDOMAIN_MAX 1.25 0.85 0.777', file=output)
                for bz in range(n):
                    b = bz / (n-1)
                    for gy in range(n):
                        g = gy / (n-1)
                        for rx in range(n):
                            r = rx / (n-1)
                            a = r*r + g*b*0.25 - 0.05
                            d = g*0.78 + b*r*0.16 + 0.06
                            c = b*0.95 + r*g*0.18
                            if extended and (rx + gy*3 + bz*7) % 29 == 0:
                                a, d, c = 16.0, -16.0, -7.99987792968750
                            print(f'{a:.14f} {d:.14f} {c:.14f}', file=output)


def run(exe, folder, fixture, samples, trials):
    folder.mkdir(parents=True, exist_ok=True)
    def case(name, lut, *args):
        print(name, flush=True)
        with (folder / f'{name}.tsv').open('w') as log:
            subprocess.run([exe, fixture / f'{lut}.CUB', folder / name, str(trials),
                            *map(str, args)], stdout=log, check=True)
    for n in (17, 33, 65):
        for extended in (0, 1):
            lut = f'{n}-{extended}'
            case(f'rgb-{lut}', lut, 'rgb')
            case(f'preview-{lut}', lut, 'preview', 'android-assets/PREVIEW.JPG')
    for width, height in [(4912, 3264), (6000, 4000), (7952, 5304)]:
        for budget, workers in [(0, 1), (16, 1), (16, 4)]:
            case(f'uyvy-{width}-{budget}-{workers}', '33-0', 'uyvy',
                 fixture / f'{width}x{height}.uyvy', width, height, workers, budget)
    for lut in ('17-0', '65-1'):
        case(f'uyvy-6000-{lut}', lut, 'uyvy', fixture / '6000x4000.uyvy', 6000, 4000, 4, 16)
    case('yuv-gamut', '65-1', 'uyvy', fixture / 'yuv-gamut.uyvy', 4096, 4096, 4, 16)
    for i, jpeg in enumerate(samples):
        for lut in ('17-0', '33-0', '65-1'):
            case(f'jpeg-{i}-{lut}', lut, 'jpeg', jpeg)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('exe', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('fixtures', type=Path)
    parser.add_argument('jpeg', nargs='+', type=Path)
    parser.add_argument('--trials', type=int, default=3)
    options = parser.parse_args()
    inputs(options.fixtures, options.jpeg[0])
    run(options.exe.absolute(), options.output, options.fixtures, options.jpeg, options.trials)
