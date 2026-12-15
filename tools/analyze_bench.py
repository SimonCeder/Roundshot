#!/usr/bin/env python3
"""Summarise an AiBench CSV with side-balanced, seed-clustered statistics.

Usage: tools/analyze_bench.py results.csv [--json out.json]

Each (scenario, seed) pair contains two games, one with A on each side.
Resampling those pairs gives a confidence interval that respects both the
mirrored-game correlation and the scenario/side imbalance.
"""
import argparse
import csv
import json
import math
import random
from collections import defaultdict

WIN_SCORE = {1: 1.0, 0: 0.5, -1: 0.0}


def bootstrap_ci(cluster_values, reps=5000, seed=12345):
    if not cluster_values:
        return (float("nan"), float("nan"))
    rng = random.Random(seed)
    n = len(cluster_values)
    means = []
    for _ in range(reps):
        total = 0.0
        for _ in range(n):
            total += cluster_values[rng.randrange(n)]
        means.append(total / n)
    means.sort()
    return (means[int(0.025 * reps)], means[int(0.975 * reps) - 1])


def summarise(rows):
    clusters = defaultdict(list)
    by_scenario = defaultdict(list)
    by_side = defaultdict(list)
    for r in rows:
        score = WIN_SCORE[int(r["outcome"])]
        key = (r["scenario"], r["seed"])
        clusters[key].append(score)
        by_scenario[r["scenario"]].append(score)
        by_side[r["aSide"]].append(score)
    cluster_scores = [sum(v) / len(v) for v in clusters.values()]
    swing_scores = [x for x in cluster_scores if x != 0.5]
    n = len(rows)
    wins = sum(1 for r in rows if int(r["outcome"]) == 1)
    draws = sum(1 for r in rows if int(r["outcome"]) == 0)
    losses = sum(1 for r in rows if int(r["outcome"]) == -1)
    mean_score = sum(cluster_scores) / len(cluster_scores)
    lo, hi = bootstrap_ci(cluster_scores)
    vp = [float(r["vpMargin"]) for r in rows]
    return {
        "games": n,
        "clusters": len(clusters),
        "wins": wins, "draws": draws, "losses": losses,
        "winShare": (wins + 0.5 * draws) / n,
        "clusterScore": mean_score,
        "ciLow": lo, "ciHigh": hi,
        "swingClusters": len(swing_scores),
        "swingScore": (sum(swing_scores) / len(swing_scores)) if swing_scores else 0.5,
        "vpMargin": sum(vp) / len(vp),
        "aMeanMs": sum(float(r["aMeanMs"]) for r in rows) / n,
        "bMeanMs": sum(float(r["bMeanMs"]) for r in rows) / n,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("csv")
    ap.add_argument("--json")
    args = ap.parse_args()
    with open(args.csv, newline="") as f:
        rows = list(csv.DictReader(f))
    pooled = summarise(rows)
    print(f"games={pooled['games']} clusters={pooled['clusters']} "
          f"W/D/L={pooled['wins']}/{pooled['draws']}/{pooled['losses']} "
          f"rawScore={pooled['winShare']:.3f} "
          f"balancedScore={pooled['clusterScore']:.3f} "
          f"95%CI=[{pooled['ciLow']:.3f}, {pooled['ciHigh']:.3f}] "
          f"vpMargin={pooled['vpMargin']:+.2f} "
          f"swingClusters={pooled['swingClusters']}/{pooled['clusters']} "
          f"swingScore={pooled['swingScore']:.3f} "
          f"Ams={pooled['aMeanMs']:.0f} Bms={pooled['bMeanMs']:.0f}")
    by_scenario = defaultdict(list)
    for r in rows:
        by_scenario[r["scenario"]].append(r)
    out = {"pooled": pooled, "scenarios": {}}
    print("\nPer scenario (balanced over side swap):")
    for scenario in sorted(by_scenario):
        s = summarise(by_scenario[scenario])
        out["scenarios"][scenario] = s
        flag = ""
        if s["ciHigh"] < 0.5:
            flag = " BELOW"
        elif s["ciLow"] > 0.5:
            flag = " ABOVE"
        print(f"  {scenario:18s} games={s['games']:2d} "
              f"W/D/L={s['wins']}/{s['draws']}/{s['losses']} "
              f"score={s['clusterScore']:.3f} "
              f"CI=[{s['ciLow']:.3f},{s['ciHigh']:.3f}] "
              f"vp={s['vpMargin']:+.2f}{flag}")
    if args.json:
        with open(args.json, "w") as f:
            json.dump(out, f, indent=2)


if __name__ == "__main__":
    main()
