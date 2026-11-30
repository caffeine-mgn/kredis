#!/usr/bin/env python3
"""Собрать таблицу из JSON-отчётов kotlinx-benchmark.

Зачем свой скрипт: плагин кладёт по файлу на платформу в каталог с меткой
времени, и сравнивать «глазами по HTML» между тремя прогонами неудобно.
Скрипт берёт ПОСЛЕДНИЙ каталог и печатает единую таблицу с колонкой
«платформа», чтобы kredis-jvm, kredis-linuxX64 и Jedis стояли рядом.
"""

import json
import glob
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REPORTS = ROOT / "benchmark" / "build" / "reports" / "benchmarks" / "main"


def latest_report_dirs():
    """Все каталоги прогонов, свежие первыми."""
    dirs = sorted(REPORTS.glob("*"), key=lambda p: p.name, reverse=True)
    return [d for d in dirs if (d / "jvm.json").exists() or list(d.glob("*.json"))]


def rows_from_dir(directory):
    rows = []
    for path in sorted(directory.glob("*.json")):
        platform = path.stem  # jvm, linuxX64
        try:
            data = json.loads(path.read_text())
        except json.JSONDecodeError:
            continue
        for entry in data:
            benchmark = entry.get("benchmark", "")
            simple = benchmark.split(".")[-2] + "." + benchmark.split(".")[-1] if "." in benchmark else benchmark
            metric = entry.get("primaryMetric", {})
            score = metric.get("score")
            error = metric.get("scoreError", 0.0)
            unit = metric.get("scoreUnit", "")
            if score is None:
                continue
            rows.append(
                {
                    "platform": platform,
                    "class": benchmark.split(".")[-2] if "." in benchmark else "",
                    "benchmark": simple,
                    "score": score,
                    "error": error,
                    "unit": unit,
                }
            )
    return rows


def main():
    if not REPORTS.exists():
        print(f"Нет отчётов в {REPORTS}. Сначала: ./gradlew :benchmark:jvmBenchmark")
        return 1

    dirs = latest_report_dirs()
    if not dirs:
        print("Отчётов не найдено.")
        return 1

    # Последний прогон: в нём могут быть не все платформы, если запускали
    # только одну. Поэтому склеиваем все каталоги, но берём ПО ОДНОЙ записи
    # на пару (платформа, бенчмарк) — самую свежую.
    seen = {}
    for directory in dirs:
        for row in rows_from_dir(directory):
            key = (row["platform"], row["benchmark"])
            if key not in seen:
                seen[key] = row

    rows = sorted(seen.values(), key=lambda r: (r["benchmark"], r["platform"]))
    if not rows:
        print("Записей нет.")
        return 1

    width = max(len(r["benchmark"]) for r in rows) + 2
    print(f"{'benchmark':<{width}} {'platform':<12} {'score':>10} {'±':>8}  unit")
    print("-" * (width + 44))
    for r in rows:
        print(
            f"{r['benchmark']:<{width}} {r['platform']:<12} "
            f"{r['score']:>10.3f} {r['error']:>8.3f}  {r['unit']}"
        )
    return 0


if __name__ == "__main__":
    sys.exit(main())
