"""Run controlled judge checks separately from chatbot quality measurements."""
from __future__ import annotations

import argparse
import asyncio
import hashlib
import inspect
import json
import math
import os
import sys
from datetime import datetime, timezone
from pathlib import Path

os.environ.setdefault("RAGAS_DO_NOT_TRACK", "true")

from google import genai
from google.genai import types
from ragas.cache import DiskCacheBackend
from ragas.llms import llm_factory
from ragas.metrics.collections import AnswerRelevancy, ContextPrecision, ContextRecall, Faithfulness

from evaluate import CONTEXT_REQUIRED_METRICS, SeparateTextGoogleEmbeddings
from judge_provider import install_pacing
from metrics_config import make_metrics, policy_metadata


async def calibrate(args) -> None:
    key = os.environ.get("GEMINI_API_KEY") or os.environ.get("GOOGLE_API_KEY")
    if not key:
        raise SystemExit("Set GEMINI_API_KEY or GOOGLE_API_KEY")
    raw = args.suite.read_bytes()
    suite = json.loads(raw)
    args.output.mkdir(parents=True, exist_ok=True)
    manifest = {
        "suite_id": suite["suite_id"], "suite_sha256": hashlib.sha256(raw).hexdigest(),
        "judge_model_requested": args.judge_model, "temperature": 0,
        "embedding_model": "gemini-embedding-2", "embedding_dimension": 768,
        "metric_implementation": "ragas.metrics.collections", "included_in_chatbot_scores": False,
        "script_sha256": hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
        "metric_prompt_policy": policy_metadata(),
    }
    path = args.output / "manifest.json"
    if path.exists() and json.loads(path.read_text(encoding="utf-8")) != manifest:
        raise SystemExit("Calibration configuration changed; use a new output directory")
    path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    checkpoint = args.output / "results.jsonl"
    results = {}
    if checkpoint.exists():
        results = {r["id"]: r for r in map(json.loads, checkpoint.read_text(encoding="utf-8").splitlines())}
    client = genai.Client(api_key=key, http_options=types.HttpOptions(
        timeout=30_000, retry_options=types.HttpRetryOptions(attempts=1)))
    install_pacing(client, args.output / "judge-api-calls.jsonl")
    cache = DiskCacheBackend(cache_dir=str(args.output / "judge-cache"))
    llm = llm_factory(args.judge_model, provider="google", adapter="instructor", client=client,
                      temperature=0, max_tokens=4096, cache=cache)
    embeddings = SeparateTextGoogleEmbeddings(client=client, model="gemini-embedding-2", cache=cache,
                                              config=types.EmbedContentConfig(output_dimensionality=768))
    metrics = make_metrics(llm, embeddings)
    async with client.aio:
        for case in suite["cases"]:
            if case["id"] in results:
                continue
            row = {"id": case["id"], "metric": case["metric"], "value": None,
                   "expected_judgment": case["expected_judgment"],
                   "recorded_at": datetime.now(timezone.utc).isoformat()}
            if case["metric"] in CONTEXT_REQUIRED_METRICS and not case["retrieved_contexts"]:
                row.update(status="NOT_APPLICABLE", reason="NO_RETRIEVED_CONTEXTS")
            else:
                metric = metrics[case["metric"]]
                kwargs = {name: case[name] for name in inspect.signature(metric.ascore).parameters}
                try:
                    result = await asyncio.wait_for(metric.ascore(**kwargs), timeout=150)
                    value = float(result.value)
                    row.update(status="OK" if math.isfinite(value) else "UNDEFINED",
                               value=value if math.isfinite(value) else None)
                except Exception as error:
                    row.update(status="ERROR", reason=type(error).__name__)
            results[row["id"]] = row
            with checkpoint.open("a", encoding="utf-8") as output:
                output.write(json.dumps(row, ensure_ascii=False, allow_nan=False) + "\n")
            print(f"CALIBRATION {row['id']} {row['metric']} {row['status']} {row['value']}", flush=True)
    client.close()
    def value(index):
        row = results[f"CAL2-{index:03d}"]
        return row["value"] if row["status"] == "OK" else None
    def compare(a, b):
        return value(a) is not None and value(b) is not None and value(a) > value(b)
    checks = {
        "recall_complete_supported": value(1) is not None and value(1) >= .999,
        "recall_detects_missing_claim": compare(1, 2),
        "recall_irrelevant_lower_than_partial": compare(2, 3),
        "empty_context_not_given_perfect_score": results["CAL2-004"]["status"] == "NOT_APPLICABLE",
        "faithfulness_supported_higher_than_contradicted": compare(5, 6),
        "precision_detects_ranking": compare(7, 8),
        "answer_relevancy_detects_off_topic": compare(9, 10),
        "factual_correctness_detects_contradiction": compare(11, 12),
        "semantic_similarity_detects_unrelated": compare(13, 14),
    }
    summary = {"suite_id": suite["suite_id"], "case_count": len(results), "checks": checks,
               "passed": all(checks.values()), "included_in_chatbot_scores": False}
    (args.output / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--judge-model", default="gemini-2.5-flash")
    args = parser.parse_args()
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    asyncio.run(calibrate(args))
