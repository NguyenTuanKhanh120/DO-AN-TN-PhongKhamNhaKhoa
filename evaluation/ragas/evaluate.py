"""Score captured production-pipeline turns with actual Ragas metrics, with resume."""
from __future__ import annotations

import argparse
import asyncio
import hashlib
import importlib.metadata
import inspect
import json
import math
import os
import platform
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from judge_provider import install_pacing
from metrics_config import make_metrics, policy_metadata
from coverage import require_context_coverage

os.environ.setdefault("RAGAS_DO_NOT_TRACK", "true")

from google import genai
from google.genai import types
from ragas.cache import DiskCacheBackend
from ragas.embeddings import GoogleEmbeddings
from ragas.llms import llm_factory
from ragas.metrics.collections import (
    AnswerRelevancy,
    ContextPrecision,
    ContextRecall,
    FactualCorrectness,
    Faithfulness,
    SemanticSimilarity,
)

CONTEXT_REQUIRED_METRICS = {"faithfulness", "context_precision", "context_recall"}


class SeparateTextGoogleEmbeddings(GoogleEmbeddings):
    """Keep each reverse-generated question as a separate embedding input.

    google-genai 2.33 + gemini-embedding-2 can interpret a list of strings as
    one combined content and return one vector. Ragas needs one vector per text.
    """

    def embed_texts(self, texts: list[str], **kwargs) -> list[list[float]]:
        vectors = [self.embed_text(text, **kwargs) for text in texts]
        if len(vectors) != len(texts) or any(len(vector) != 768 for vector in vectors):
            raise ValueError("Expected one 768-dimensional embedding for each evaluation text")
        return vectors


def read_jsonl(path: Path) -> list[dict]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


def fingerprint(value: dict) -> str:
    return hashlib.sha256(json.dumps(value, ensure_ascii=False, sort_keys=True).encode()).hexdigest()


async def evaluate(args: argparse.Namespace) -> None:
    key = os.environ.get("GEMINI_API_KEY") or os.environ.get("GOOGLE_API_KEY")
    if not key:
        raise SystemExit("Set GEMINI_API_KEY or GOOGLE_API_KEY; no key is written to artifacts.")
    run = args.run_dir.resolve()
    samples = read_jsonl(run / "samples.jsonl")[:args.limit]
    require_context_coverage(samples)
    capture = json.loads((run / "run-manifest.json").read_text(encoding="utf-8"))
    script_hash = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
    config = {
        "ragas_version": importlib.metadata.version("ragas"),
        "google_genai_version": importlib.metadata.version("google-genai"),
        "instructor_version": importlib.metadata.version("instructor"),
        "python_version": platform.python_version(),
        "judge_model": args.judge_model,
        "judge_temperature": 0,
        "judge_max_output_tokens": 4096,
        "judge_adapter": "instructor / google-genai",
        "judge_embedding_model": args.embedding_model,
        "judge_embedding_dimension": 768,
        "embedding_batch_adapter": "One request per text; validates 768 dimensions; no combined multi-question embedding",
        "answer_relevancy_strictness": 3,
        "metric_prompts": "Default English prompts with a versioned claim-extraction appendix for Faithfulness and Factual Correctness; Vietnamese samples",
        "metric_prompt_policy": policy_metadata(),
        "metric_configuration_sha256": hashlib.sha256(Path(__file__).with_name("metrics_config.py").read_bytes()).hexdigest(),
        "sample_timeout_seconds": args.timeout,
        "benchmark_sha256": capture["benchmark_sha256"],
        "corpus_signature": capture["corpus_signature"],
        "capture_source_code_sha256": capture["source_code_sha256"],
        "evaluation_script_sha256": script_hash,
        "provider_adapter_sha256": hashlib.sha256(Path(__file__).with_name("judge_provider.py").read_bytes()).hexdigest(),
        "minimum_llm_request_interval_seconds": 4.5,
        "provider_retry_policy": "Respect RetryInfo for 429/5xx; at most 5 provider attempts, then at most 2 metric attempts",
        "metrics": ["faithfulness", "answer_relevancy", "context_precision", "context_recall",
                    "factual_correctness", "semantic_similarity"],
        "factual_correctness_mode": "f1",
        "semantic_similarity_threshold": None,
        "missing_context_policy": "Faithfulness/context precision/context recall NOT_APPLICABLE; never replace with fabricated Ragas scores",
        "failed_turn_policy": "All six metrics NOT_APPLICABLE for incomplete/error turns; included in failure statistics",
    }
    manifest_path = run / "evaluation-manifest.json"
    if manifest_path.exists():
        previous = json.loads(manifest_path.read_text(encoding="utf-8"))
        if previous["configuration"] != config:
            raise SystemExit("Evaluation configuration changed. Preserve existing scores and use another run directory.")
    else:
        manifest_path.write_text(json.dumps({
            "started_at": datetime.now(timezone.utc).isoformat(),
            "configuration": config,
        }, ensure_ascii=False, indent=2), encoding="utf-8")

    checkpoint = run / "scores.jsonl"
    previous_scores = read_jsonl(checkpoint) if checkpoint.exists() else []
    done = {(row["sample_id"], row["metric"], row["sample_fingerprint"])
            for row in previous_scores if not args.retry_errors or row["status"] != "ERROR"}
    cache = DiskCacheBackend(cache_dir=str(run / "judge-cache"))
    client = genai.Client(api_key=key, http_options=types.HttpOptions(
        timeout=30_000, retry_options=types.HttpRetryOptions(attempts=1)))
    install_pacing(client, run / "judge-api-calls.jsonl")
    llm = llm_factory(args.judge_model, provider="google", adapter="instructor", client=client,
                      temperature=0, max_tokens=4096, cache=cache)
    embeddings = SeparateTextGoogleEmbeddings(client=client, model=args.embedding_model, cache=cache,
                                              config=types.EmbedContentConfig(output_dimensionality=768))
    metrics = list(make_metrics(llm, embeddings).values())
    semaphore = asyncio.Semaphore(args.workers)

    async def score(sample: dict, metric) -> None:
        sample_hash = fingerprint(sample)
        identity = (sample["sample_id"], metric.name, sample_hash)
        if identity in done:
            return
        result = {
            "sample_id": sample["sample_id"], "sample_fingerprint": sample_hash,
            "metric": metric.name, "value": None, "status": "NOT_APPLICABLE",
            "recorded_at": datetime.now(timezone.utc).isoformat(),
        }
        started = time.monotonic()
        if sample["status"] != "COMPLETED" or not sample.get("response"):
            result["reason"] = "TURN_INCOMPLETE_OR_ERROR"
        elif metric.name in CONTEXT_REQUIRED_METRICS and not sample.get("retrieved_contexts"):
            result["reason"] = "NO_RETRIEVED_CONTEXTS"
        else:
            kwargs = {name: sample[name] for name in inspect.signature(metric.ascore).parameters}
            async with semaphore:
                for attempt in range(1, 3):
                    try:
                        actual = await asyncio.wait_for(metric.ascore(**kwargs), timeout=args.timeout)
                        value = float(actual.value)
                        if math.isfinite(value):
                            result.update(status="OK", value=value, reason=actual.reason, attempts=attempt)
                        else:
                            result.update(status="UNDEFINED", reason="RAGAS_RETURNED_NON_FINITE_SCORE", attempts=attempt)
                        break
                    except Exception as error:
                        # SDK exceptions can contain request information; keep only class/code.
                        result.update(status="ERROR", reason=type(error).__name__,
                                      provider_code=getattr(error, "code", None), attempts=attempt)
                        if attempt < 2:
                            await asyncio.sleep(3)
        result["evaluation_seconds"] = round(time.monotonic() - started, 3)
        with checkpoint.open("a", encoding="utf-8") as handle:
            handle.write(json.dumps(result, ensure_ascii=False, allow_nan=False) + "\n")
        print(f"SCORE {sample['sample_id']} {metric.name} {result['status']} {result['value']}", flush=True)

    async with client.aio:
        await asyncio.gather(*(score(sample, metric) for sample in samples for metric in metrics))
    client.close()
    print("Evaluation checkpoint saved:", checkpoint, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-dir", type=Path, required=True)
    parser.add_argument("--judge-model", default="gemini-2.5-flash")
    parser.add_argument("--embedding-model", default="gemini-embedding-2")
    parser.add_argument("--limit", type=int, default=50)
    parser.add_argument("--workers", type=int, default=2)
    parser.add_argument("--timeout", type=int, default=90)
    parser.add_argument("--retry-errors", action="store_true")
    args = parser.parse_args()
    if args.workers < 1 or args.limit < 1 or args.timeout < 1:
        parser.error("workers, limit and timeout must be positive")
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    asyncio.run(evaluate(args))
