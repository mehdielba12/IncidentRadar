"""Average and peak CPU / memory per container, from the docker-stats.csv written by run.sh."""

import csv
import re
import sys

UNITS = {"KiB": 1 / 1024, "MiB": 1, "GiB": 1024, "kB": 1 / 1000, "MB": 1, "GB": 1000}


def mib(usage: str) -> float:
    value, unit = re.match(r"([\d.]+)\s*([KMG]i?B)", usage).groups()
    return float(value) * UNITS.get(unit, 1)


rows = list(csv.DictReader(open(sys.argv[1], encoding="utf-8")))
for name in sorted({r["container"] for r in rows}):
    samples = [r for r in rows if r["container"] == name]
    cpu = [float(r["cpu"].rstrip("%")) for r in samples]
    mem = [mib(r["memory"].split("/")[0]) for r in samples]
    print(f"{name:32} CPU avg {sum(cpu) / len(cpu):6.1f} %  max {max(cpu):6.1f} %   RAM max {max(mem):7.0f} MiB")
