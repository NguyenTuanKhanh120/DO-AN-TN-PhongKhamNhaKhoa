"""Record unattempted metric decisions after a quota stop, preserving actual scores."""
import argparse
import json
from datetime import datetime, timezone
from pathlib import Path
from evaluate import fingerprint, read_jsonl

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-dir", type=Path, required=True)
    args = parser.parse_args()
    run = args.run_dir
    samples = read_jsonl(run / "samples.jsonl")
    config = json.loads((run / "evaluation-manifest.json").read_text(encoding="utf-8"))["configuration"]
    scores = read_jsonl(run / "scores.jsonl")
    done = {(r["sample_id"], r["metric"]) for r in scores}
    missing = []
    for sample in samples:
        for metric in config["metrics"]:
            if (sample["sample_id"], metric) not in done:
                missing.append({"sample_id": sample["sample_id"], "metric": metric,
                                "sample_fingerprint": fingerprint(sample), "value": None,
                                "status": "NOT_EVALUATED", "reason": "JUDGE_QUOTA_STOP",
                                "recorded_at": datetime.now(timezone.utc).isoformat()})
    with (run / "scores.jsonl").open("a", encoding="utf-8") as handle:
        for row in missing:
            handle.write(json.dumps(row, ensure_ascii=False) + "\n")
    result = {"complete_evaluation": False, "reason": "Repeated judge HTTP 429 after bounded retries",
              "unscored_metric_decisions": len(missing),
              "note": "NOT_EVALUATED is excluded from means, not converted to a score or presented as an API attempt."}
    (run / "quota-stop.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(json.dumps(result))
