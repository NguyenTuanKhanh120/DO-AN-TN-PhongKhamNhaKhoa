"""Package only report/evaluation evidence; exclude caches, DB dumps and secrets."""
import hashlib
import json
import os
import re
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DESTINATION = Path("D:/Do-An-TN-backups/ragas-eval-20261203/RAGAS_V2_2026-12-03.zip")
REPORT = ROOT / "results/report-v2-2026-12-03"


def main():
    verification = json.loads((REPORT / "verification.json").read_text(encoding="utf-8"))
    if not verification["passed"]:
        raise SystemExit("Report evidence verification has not passed")
    selected = []
    for path in ROOT.iterdir():
        if path.is_file() and (path.suffix in (".py", ".java", ".ps1", ".md")
                               or path.name in ("requirements-lock.txt", "benchmark-v2.json", "behavior-cases-v2.json",
                                                "judge-calibration-v2.json", "TEST_CASES_RAGAS_V2.txt", "testcases-v2-validation.json")):
            selected.append(path)
    folders = [REPORT, ROOT / "results/v2-2026-12-03-current", ROOT / "results/v2-2026-12-03-behavior",
               ROOT / "results/v2-2026-12-03-judge-calibration", ROOT / "results/v2-2026-12-03-judge-calibration-strict"]
    for folder in folders:
        for path in folder.rglob("*"):
            if (path.is_file() and path.suffix in (".json", ".jsonl", ".txt", ".md", ".csv", ".png", ".svg")
                    and not any(part in ("judge-cache", ".judge-cache", "__pycache__") for part in path.parts)):
                selected.append(path)
    selected.append(ROOT / "results/v2-behavior-collection-input.json")
    selected = sorted(set(selected))
    credentials = [value.encode() for name in ("GEMINI_API_KEY", "DB_PASSWORD", "JWT_SECRET")
                   if (value := os.environ.get(name))]
    entries = {}
    for path in selected:
        data = path.read_bytes()
        if any(secret in data for secret in credentials):
            raise SystemExit(f"Credential detected; exclude or redact before packaging: {path.name}")
        if re.search(rb"eyJ[A-Za-z0-9_-]+\.eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", data):
            raise SystemExit(f"JWT-like credential detected in {path.name}")
        entries[path.relative_to(ROOT).as_posix()] = data
    hashes = {name: hashlib.sha256(data).hexdigest() for name, data in entries.items()}
    evidence_index = {"date": "2026-12-03", "core_cases": 50, "behavior_cases_separate": 10,
                      "calibration_cases_separate": 10, "credential_scan": "PASS",
                      "excluded": ["PostgreSQL dump", "judge caches", ".env", "runtime credentials"],
                      "sha256": hashes}
    entries["EVIDENCE_INDEX.json"] = json.dumps(evidence_index, ensure_ascii=False, indent=2).encode()
    with zipfile.ZipFile(DESTINATION, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, data in entries.items():
            archive.writestr("RAGAS_V2_2026-12-03/" + name, data)
    with zipfile.ZipFile(DESTINATION) as archive:
        assert archive.testzip() is None
        assert len(archive.namelist()) == len(entries)
    print(json.dumps({"file": str(DESTINATION), "entries": len(entries), "bytes": DESTINATION.stat().st_size,
                      "sha256": hashlib.sha256(DESTINATION.read_bytes()).hexdigest(), "zip_integrity": "PASS",
                      "credential_scan": "PASS"}, ensure_ascii=False))


if __name__ == "__main__":
    main()
