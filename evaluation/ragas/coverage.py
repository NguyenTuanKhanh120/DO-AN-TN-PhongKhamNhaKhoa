"""Minimum observed retrieval coverage required before quality scoring."""


def require_context_coverage(samples, minimum=30):
    eligible = [s for s in samples if s.get("status") == "COMPLETED"
                and s.get("response") and s.get("retrieved_contexts")
                and all(isinstance(c, str) and c.strip() for c in s["retrieved_contexts"])]
    if len(eligible) < minimum:
        raise ValueError(
            f"Retrieval coverage gate failed: {len(eligible)}/{len(samples)} samples have real contexts; "
            f"at least {minimum} required. Preserve captures and diagnose routing/retrieval before scoring."
        )
    return len(eligible)


if __name__ == "__main__":
    import argparse
    import hashlib
    import json
    from collections import Counter
    from pathlib import Path

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-dir", type=Path, required=True)
    args = parser.parse_args()
    path = args.run_dir / "samples.jsonl"
    raw = path.read_bytes()
    samples = [json.loads(line) for line in raw.decode("utf-8").splitlines() if line.strip()]
    failure = None
    try:
        count = require_context_coverage(samples)
    except ValueError as error:
        failure = str(error)
        count = sum(s.get("status") == "COMPLETED" and bool(s.get("response"))
                    and bool(s.get("retrieved_contexts"))
                    and all(isinstance(c, str) and c.strip() for c in s["retrieved_contexts"])
                    for s in samples)
    result = {
        "minimum_context_samples": 30, "collected_samples": len(samples),
        "completed_samples_with_context": count,
        "retrieved_context_samples": sum(bool(s.get("retrieved_contexts")) for s in samples),
        "eligible_rate": count / len(samples),
        "passed": failure is None, "failure": failure,
        "samples_sha256": hashlib.sha256(raw).hexdigest(),
        "route_counts": dict(Counter(s.get("route") for s in samples)),
        "generation_mode_counts": dict(Counter(s.get("generation_mode") for s in samples)),
        "without_context_ids": [s["sample_id"] for s in samples if not s.get("retrieved_contexts")],
        "note": "Coverage gate only; does not establish relevance, correctness, or clinical validity.",
    }
    (args.run_dir / "coverage-check.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(json.dumps(result, ensure_ascii=False))
    if failure:
        raise SystemExit(1)
