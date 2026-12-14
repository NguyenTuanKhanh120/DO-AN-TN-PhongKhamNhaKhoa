"""Pace native Gemini requests and preserve raw judge output without credentials."""
from __future__ import annotations

import hashlib
import json
import threading
import time
from datetime import datetime, timezone
from pathlib import Path


def install_pacing(client, audit_path: Path, minimum_interval: float = 4.5) -> None:
    original = client.models.generate_content
    lock = threading.Lock()
    next_request = [0.0]

    def paced(*args, **kwargs):
        for attempt in range(1, 6):
            with lock:
                time.sleep(max(0.0, next_request[0] - time.monotonic()))
                next_request[0] = time.monotonic() + minimum_interval
            started = time.monotonic()
            row = {
                "recorded_at": datetime.now(timezone.utc).isoformat(),
                "requested_model": kwargs.get("model"),
                "request_content_sha256": hashlib.sha256(str(kwargs.get("contents")).encode()).hexdigest(),
                "attempt": attempt,
            }
            try:
                response = original(*args, **kwargs)
                row.update(status="OK", response=response.model_dump(mode="json", exclude_none=True))
                return response
            except Exception as error:
                code = getattr(error, "code", None)
                row.update(status="ERROR", error_type=type(error).__name__, provider_code=code)
                retry_after = minimum_interval * 2
                payload = getattr(error, "response_json", {}) or {}
                for detail in payload.get("error", payload).get("details", []):
                    if detail.get("@type", "").endswith("RetryInfo"):
                        try:
                            retry_after = max(retry_after, float(detail["retryDelay"].rstrip("s")) + 2)
                        except (ValueError, KeyError):
                            pass
                    if detail.get("@type", "").endswith("QuotaFailure"):
                        row["quota_violations"] = detail.get("violations", [])
                if code not in (429, 500, 502, 503, 504) or attempt == 5:
                    raise
                with lock:
                    next_request[0] = max(next_request[0], time.monotonic() + min(retry_after, 65))
                print(f"JUDGE_RETRY code={code} waitSeconds={min(retry_after,65):.1f}", flush=True)
            finally:
                row["seconds"] = round(time.monotonic() - started, 3)
                with audit_path.open("a", encoding="utf-8") as handle:
                    handle.write(json.dumps(row, ensure_ascii=False, default=str) + "\n")
        raise RuntimeError("Judge request retries exhausted")

    client.models.generate_content = paced
