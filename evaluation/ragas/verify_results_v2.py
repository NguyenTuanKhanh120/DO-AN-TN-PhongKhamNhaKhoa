"""Verify the published V2 tables against immutable captures and raw score files."""
import csv
import hashlib
import json
import math
import statistics
from pathlib import Path

ROOT = Path(__file__).resolve().parent
RUN = ROOT / "results/v2-2026-12-04-six-metrics"
REPORT = ROOT / "results/report-v2-six-2026-12-04"
CALIBRATION = ROOT / "results/v2-2026-12-04-judge-calibration-six"


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def lines(path):
    return [json.loads(line) for line in path.read_text(encoding="utf-8-sig").splitlines() if line.strip()]


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    samples = lines(RUN / "samples.jsonl")
    scores = {(s["sample_id"], s["metric"]): s for s in lines(RUN / "scores.jsonl")}
    manifest = read(RUN / "run-manifest.json")
    evaluation = read(RUN / "evaluation-manifest.json")["configuration"]
    metrics = evaluation["metrics"]
    checks = {}
    checks["all_samples_have_all_metric_decisions"] = (
        len(samples) == len({s["sample_id"] for s in samples}) == 50
        and len(scores) == len(samples) * len(metrics)
    )
    checks["benchmark_frozen"] = sha(ROOT / "benchmark-v2.json") == manifest["benchmark_sha256"] == evaluation["benchmark_sha256"]
    checks["scoring_code_frozen"] = (sha(ROOT / "metrics_config.py") == evaluation["metric_configuration_sha256"]
                                      and sha(ROOT / "evaluate.py") == evaluation["evaluation_script_sha256"]
                                      and sha(ROOT / "judge_provider.py") == evaluation["provider_adapter_sha256"])
    calibration = read(CALIBRATION / "manifest.json")
    checks["same_calibrated_policy"] = calibration["metric_prompt_policy"] == evaluation["metric_prompt_policy"]
    checks["sample_fingerprints_unchanged"] = all(
        scores[s["sample_id"], metric]["sample_fingerprint"] == hashlib.sha256(json.dumps(s, ensure_ascii=False, sort_keys=True).encode()).hexdigest()
        for s in samples for metric in evaluation["metrics"])
    checks["no_unresolved_judge_errors"] = all(s["status"] in ("OK", "NOT_APPLICABLE") for s in scores.values())
    checks["scores_finite_0_to_1"] = all(math.isfinite(s["value"]) and 0 <= s["value"] <= 1 for s in scores.values() if s["status"] == "OK")
    table = list(csv.DictReader((REPORT / "metrics-summary.csv").open(encoding="utf-8-sig")))
    matches = []
    for row in table:
        values = [s["value"] for s in scores.values() if s["metric"] == row["metric"] and s["status"] == "OK"]
        mean = statistics.mean(values)
        matches.append(int(row["valid_n"]) == len(values) and math.isclose(float(row["mean"]), mean)
                       and math.isclose(float(row["mean_percent"]), mean * 100))
    checks["csv_means_percentages_denominators_match_raw_scores"] = len(table) == len(metrics) and all(matches)
    integrity = read(RUN / "main-database-integrity.json")
    checks["main_rag_unchanged"] = (integrity["vector_chunks"] == 655 and integrity["knowledge_sources"] == 2
                                     and integrity["vector_signature"] == "c19406c312c6d91937dd6308f0ab6cb6"
                                     and integrity["source_signature"] == "9239e00b4d7e4be3cc9773341051440a")
    behavior = read(ROOT / "results/v2-2026-12-03-behavior/behavior-review.json")
    checks["behavior_separate_no_booking_writes"] = (behavior["case_count"] == 10 and not behavior["included_in_core_ragas_average"]
                                                       and behavior["appointment_count_before"] == behavior["appointment_count_after"] == 4)
    required_artifacts = [
        "ragas_test_dataset.json", "ragas_detailed_results.csv", "ragas_summary.csv",
        "ragas_evaluation.png", "ragas_evaluation_report.md",
    ]
    checks["requested_report_artifacts_exist"] = all((REPORT / name).stat().st_size > 100 for name in required_artifacts)
    checks["report_figures_exist"] = all((REPORT / name).stat().st_size > 1000 for name in ["ragas-metrics.png", "ragas-coverage.png"])
    result = {"checks": checks, "passed": all(checks.values()),
              "scope": "Technical evidence integrity only; does not validate clinical correctness or independence of labels"}
    (REPORT / "verification.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(result, ensure_ascii=False))
    if not result["passed"]:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
