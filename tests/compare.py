"""Blind review of synthetic translations. No screen capture or network client."""
import argparse
import csv
import math
import random
import re
import statistics
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REFERENCE = ROOT / "app/src/androidTest/assets/reference.tsv"


def cases():
    with REFERENCE.open(encoding="utf8") as f:
        for row in csv.DictReader(f, delimiter="\t"):
            for source, target in (("zh", "vi"), ("en", "vi"), ("zh", "en")):
                yield source, target, row[source], row[target]


def report(values):
    if values:
        print("n", len(values), "median_ms", statistics.median(values),
              "p95_ms", sorted(values)[math.ceil(.95 * len(values)) - 1])


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--run", type=Path, help="Test APK translation.tsv")
    p.add_argument("--candidate", type=Path, help="One translation per line, in reference order")
    p.add_argument("--runner", type=Path, help="Local offline executable taking source, target, text as arguments")
    p.add_argument("--metrics", type=Path, help="ScreenRelay debug log")
    p.add_argument("--out", type=Path, default=Path("app/build/review"))
    args = p.parse_args()
    data = list(cases())
    assert len(data) >= 100 and all(all(r) for r in data)
    print(len(data), "reference cases")
    if args.metrics:
        lines = args.metrics.read_text()
        report(list(map(int, re.findall(r"refresh_ms=(\d+)", lines))))
        print("Full OCR passes", sum(map(int, re.findall(r" full=(\d+)", lines))))
    args.out.mkdir(parents=True, exist_ok=True)
    if args.runner:
        if args.candidate:
            p.error("Choose either an executable or candidate file")
        args.candidate = args.out / "candidate.txt"
        with args.candidate.open("w", encoding="utf8") as out:
            for src, dst, text, _ in data:
                result = subprocess.run([str(args.runner.resolve()), src, dst, text],
                                        capture_output=True, text=True, check=True, timeout=120)
                print(" ".join(result.stdout.split()), file=out, flush=True)
    if not args.run:
        return
    with args.run.open(encoding="utf8") as f:
        rows = list(csv.DictReader(f, delimiter="\t"))
    if [(r["source"], r["target"], r["text"], r["reference"]) for r in rows] != data:
        p.error("Incomplete or mismatched benchmark")
    print("OCR exact matches", sum(r["text"] == r["ocr"] for r in rows))
    print("Pipeline (after direct translation, possibly cached)")
    report([int(row["pipeline_ms"]) for row in rows])
    print("Peak sampled PSS KiB", max(int(r["pss_kb"]) for r in rows))
    if not args.candidate:
        return
    candidates = args.candidate.read_text(encoding="utf8").splitlines()
    if len(candidates) != len(rows) or not all(s.strip() for s in candidates):
        p.error("Missing translations")
    with (args.out / "blind.tsv").open("w", encoding="utf8") as f, (args.out / "key.tsv").open("w") as key:
        writer = csv.writer(f, delimiter="\t")
        writer.writerow(["id","text","reference","A","B","meaning","terms","names_numbers","naturalness"])
        for r, alt in zip(rows, candidates):
            flip = random.SystemRandom().randrange(2)
            pair = [r["direct"], alt]
            writer.writerow([r["id"],r["text"],r["reference"],pair[flip],pair[1-flip],"","","",""])
            print(r["id"], "AB"[flip], sep="\t", file=key)


if __name__ == "__main__":
    main()
