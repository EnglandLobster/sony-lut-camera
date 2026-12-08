#!/usr/bin/env python3
"""Compare timing and every RGB, UYVY, RGBA and JPEG output from two runs."""
import argparse
from collections import defaultdict
import filecmp
import hashlib
from pathlib import Path
from statistics import median


def digest(path):
    sha = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            sha.update(chunk)
    return sha.hexdigest()


def timings(path):
    stages = defaultdict(list)
    for line in path.read_text().splitlines():
        stage, trial, ms = line.split('\t')
        stages[stage].append((int(trial), float(ms)))
    return stages


def compare(baseline, candidate, report):
    report.mkdir(parents=True, exist_ok=True)
    extensions = {'.rgb', '.uyvy', '.rgba', '.jpg', '.LUT'}
    cases = sorted(p for p in baseline.glob('*.LUT') if (baseline / (p.stem + '.tsv')).is_file())
    if not cases:
        raise SystemExit('no benchmark cases found')
    mismatches = []
    with (report / 'timings.tsv').open('w') as results, (report / 'pixels.tsv').open('w') as pixels:
        print('case\tstage\tbaseline_ms\tcandidate_ms\tspeedup', file=results)
        print('case\tfile\tbytes\tmax_abs_diff\tmean_abs_diff\tPSNR_dB\tSSIM\tsha256', file=pixels)
        for cache in cases:
            case = cache.stem
            before = timings(baseline / (case + '.tsv'))
            after = timings(candidate / (case + '.tsv'))
            for stage, samples in before.items():
                a = median(v for _, v in samples)
                b = median(v for _, v in after[stage])
                print(case, stage, f'{a:.3f}', f'{b:.3f}', f'{a / b:.3f}' if b else '-',
                      sep='\t', file=results)
                if stage == 'uyvy_total' and len(samples) > 1:
                    for name, selector in [('cold', lambda n: n == 0), ('warm', lambda n: n > 0)]:
                        x = median(v for n, v in samples if selector(n))
                        y = median(v for n, v in after[stage] if selector(n))
                        print(case, stage + '_' + name, f'{x:.3f}', f'{y:.3f}', f'{x / y:.3f}',
                              sep='\t', file=results)
            outputs = sorted(p for p in baseline.glob(case + '.*') if p.suffix in extensions)
            for before_file in outputs:
                after_file = candidate / before_file.name
                if not after_file.is_file() or not filecmp.cmp(before_file, after_file, shallow=False):
                    mismatches.append(before_file.name)
                    print(case, before_file.name, before_file.stat().st_size, 'DIFF', sep='\t', file=pixels)
                    continue
                metrics = ('-', '-', '-', '-') if before_file.suffix == '.LUT' else (0, 0, 'inf', '1.0000')
                print(case, before_file.name, before_file.stat().st_size, *metrics, digest(after_file),
                      sep='\t', file=pixels)
    if mismatches:
        raise SystemExit('pixel or compiled cache mismatch: ' + ', '.join(mismatches))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('baseline', type=Path)
    parser.add_argument('candidate', type=Path)
    parser.add_argument('report', type=Path)
    args = parser.parse_args()
    compare(args.baseline, args.candidate, args.report)
