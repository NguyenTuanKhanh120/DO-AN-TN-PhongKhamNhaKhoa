"""Verify a report against its captured samples and unmodified Ragas scores."""
import argparse
import csv
import hashlib
import json
import math
import statistics
from pathlib import Path

from coverage import require_context_coverage


def jsonl(path):
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-dir", type=Path, required=True)
    parser.add_argument("--report-dir", type=Path, required=True)
    args = parser.parse_args()
    samples = jsonl(args.run_dir / "samples.jsonl")
    scores = {(r["sample_id"], r["metric"]): r for r in jsonl(args.run_dir / "scores.jsonl")}
    config = json.loads((args.run_dir / "evaluation-manifest.json").read_text(encoding="utf-8"))["configuration"]
    metrics = config["metrics"]
    root = Path(__file__).parent
    checks = {
        "coverage_at_least_30": require_context_coverage(samples) >= 30,
        "50_distinct_samples": len(samples) == len({s["sample_id"] for s in samples}) == 50,
        "300_metric_decisions": len(metrics) == 6 and len(scores) == 300,
        "finite_scores": all(math.isfinite(r["value"]) and 0 <= r["value"] <= 1
                             for r in scores.values() if r["status"] == "OK"),
        "all_decisions_explicit": all(r["status"] in ("OK", "NOT_APPLICABLE", "UNDEFINED", "ERROR", "NOT_EVALUATED") for r in scores.values()),
        "sample_fingerprints": all(
            scores[s["sample_id"], m]["sample_fingerprint"] == hashlib.sha256(
                json.dumps(s, ensure_ascii=False, sort_keys=True).encode()).hexdigest()
            for s in samples for m in metrics),
        "scorer_unchanged": hashlib.sha256((root / "evaluate.py").read_bytes()).hexdigest() == config["evaluation_script_sha256"],
        "metric_config_unchanged": hashlib.sha256((root / "metrics_config.py").read_bytes()).hexdigest() == config["metric_configuration_sha256"],
    }
    with (args.report_dir / "ragas_summary.csv").open(encoding="utf-8-sig") as handle:
        rows = list(csv.DictReader(handle))
    matches = []
    for row in rows:
        values = [r["value"] for r in scores.values() if r["metric"] == row["metric"] and r["status"] == "OK"]
        matches.append(len(values) == int(row["valid_n"]) and bool(values)
                       and math.isclose(statistics.mean(values), float(row["mean"]))
                       and math.isclose(statistics.mean(values) * 100, float(row["mean_percent"])))
    checks["table_matches_raw_scores"] = len(rows) == 6 and all(matches)
    checks["artifacts_present"] = all((args.report_dir / name).stat().st_size > 100 for name in (
        "ragas_test_dataset.json", "ragas_summary.csv", "ragas_detailed_results.csv",
        "ragas_evaluation.png", "ragas_evaluation_report.md"))
    result = {"checks": checks, "passed": all(checks.values()),
              "scope": "Evidence consistency only; does not validate clinical correctness."}
    (args.report_dir / "verification.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(json.dumps(result))
    if not result["passed"]:
        raise SystemExit(1)
