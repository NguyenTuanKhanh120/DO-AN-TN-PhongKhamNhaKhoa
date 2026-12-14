"""Create auditable tables and Vietnamese report text from completed evaluations."""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import shutil
import statistics
from coverage import require_context_coverage
from collections import Counter
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

METRICS = (
    "context_precision",
    "context_recall",
    "faithfulness",
    "answer_relevancy",
    "factual_correctness",
    "semantic_similarity",
)
LABELS = (
    "Context Precision",
    "Context Recall",
    "Faithfulness",
    "Answer Relevancy",
    "Factual Correctness (F1)",
    "Semantic Similarity",
)
CHART_LABELS = (
    "Context\nPrecision",
    "Context\nRecall",
    "Faithfulness",
    "Answer\nRelevancy",
    "Factual Correctness\n(F1-Score)",
    "Semantic\nSimilarity",
)


def jsonl(path: Path) -> list[dict]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


def percentile(values: list[float], p: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    rank = (len(ordered) - 1) * p
    lo = int(rank)
    hi = min(lo + 1, len(ordered) - 1)
    return ordered[lo] + (ordered[hi] - ordered[lo]) * (rank - lo)


def fmt(value: float | None, digits: int = 4) -> str:
    return "N/A" if value is None else f"{value:.{digits}f}"


def fmt_percent(value: float | None) -> str:
    return "N/A" if value is None else f"{value * 100:.2f}%".replace(".", ",")


def verify_prompt(sample: dict) -> None:
    if sample.get("user_prompt"):
        payload = sample["user_prompt"].split("untrusted_payload_begin", 1)[1].rsplit("untrusted_payload_end", 1)[0]
        payload = json.loads(payload.strip())
        if payload["user_message"] != sample["user_input"]:
            raise ValueError(f"Question mismatch: {sample['sample_id']}")
        if [entry["content"] for entry in payload["dental_knowledge"]] != sample["retrieved_contexts"]:
            raise ValueError(f"Prompt/context mismatch: {sample['sample_id']}")
        if not sample.get("captured_gateway_prompt_matches", False):
            raise ValueError(f"Gateway prompt mismatch: {sample['sample_id']}")


def summarize(run: Path, destination: Path) -> dict:
    samples = jsonl(run / "samples.jsonl")
    require_context_coverage(samples)
    if len(samples) != 50 or len({s["sample_id"] for s in samples}) != 50:
        raise ValueError("The final report requires exactly 50 distinct collected samples per run")
    manifest = json.loads((run / "run-manifest.json").read_text(encoding="utf-8"))
    eval_manifest = json.loads((run / "evaluation-manifest.json").read_text(encoding="utf-8"))
    scores = {}
    for score in jsonl(run / "scores.jsonl"):
        scores[score["sample_id"], score["metric"]] = score
    if len(scores) != len(samples) * len(METRICS):
        raise ValueError("Some samples/metrics are missing from the evaluation checkpoint")
    by_metric = {}
    for name in METRICS:
        entries = [scores[s["sample_id"], name] for s in samples]
        values = [entry["value"] for entry in entries if entry["status"] == "OK"]
        by_metric[name] = {
            "mean": statistics.mean(values) if values else None,
            "mean_percent": statistics.mean(values) * 100 if values else None,
            "sample_stddev": statistics.stdev(values) if len(values) > 1 else None,
            "sample_stddev_percentage_points": statistics.stdev(values) * 100 if len(values) > 1 else None,
            "valid_n": len(values), "total_n": len(samples),
            "status_counts": dict(Counter(entry["status"] for entry in entries)),
        }
    for sample in samples:
        verify_prompt(sample)
        if sample["benchmark_sha256"] != manifest["benchmark_sha256"]:
            raise ValueError("Benchmark changed during collection")
        if sample["corpus_signature"] != manifest["corpus_signature"]:
            raise ValueError("Corpus changed during collection")
        fingerprint = hashlib.sha256(json.dumps(sample, ensure_ascii=False, sort_keys=True).encode()).hexdigest()
        for metric in METRICS:
            if scores[sample["sample_id"], metric]["sample_fingerprint"] != fingerprint:
                raise ValueError("The scored sample differs from the captured sample")
    successful = [s for s in samples if s["status"] == "COMPLETED"]
    grounded = [s for s in successful if s.get("retrieved_contexts")]
    ungrounded = [s for s in successful if not s.get("retrieved_contexts")]
    response_metric_cohorts = {}
    for cohort_name, cohort in (("with_context", grounded), ("without_context", ungrounded)):
        response_metric_cohorts[cohort_name] = {}
        for metric_name in ("answer_relevancy", "factual_correctness", "semantic_similarity"):
            values = [scores[s["sample_id"], metric_name]["value"] for s in cohort
                      if scores[s["sample_id"], metric_name]["status"] == "OK"]
            response_metric_cohorts[cohort_name][metric_name] = {
                "mean": statistics.mean(values) if values else None,
                "valid_n": len(values),
            }
    first_tokens = [s["first_token_ms"] / 1000 for s in successful if s["first_token_ms"] >= 0]
    latency = [s["latency_ms"] / 1000 for s in successful]
    hit = []
    id_recall = []
    for sample in samples:
        gold = set(sample["reference_record_ids"])
        retrieved = {r["record_id"] for r in sample.get("retrieval_metadata", [])}
        hit.append(bool(gold & retrieved))
        id_recall.append(len(gold & retrieved) / len(gold))
    versions = Counter()
    provider_codes = Counter()
    audit_path = run / "judge-api-calls.jsonl"
    if audit_path.exists():
        for row in jsonl(audit_path):
            if row["status"] == "OK":
                versions[row.get("response", {}).get("model_version", "NOT_RETURNED")] += 1
            else:
                provider_codes[str(row.get("provider_code"))] += 1
    summary = {
        "run_name": run.name,
        "capture": manifest,
        "evaluation": eval_manifest,
        "sample_count": len(samples),
        "completed_sse_count": len(successful),
        "error_turn_count": len(samples) - len(successful),
        "grounded_rag_count": len(grounded),
        "grounded_rag_rate": len(grounded) / len(samples),
        "route_counts": dict(Counter(s["route"] for s in samples)),
        "clarification_count": sum(bool(s.get("needs_clarification")) for s in samples),
        "out_of_scope_count": sum("OUT_OF_SCOPE" in s.get("intents", []) for s in samples),
        "no_retrieved_contexts_count": sum(not s.get("retrieved_contexts") for s in samples),
        "generation_mode_counts": dict(Counter(s["generation_mode"] for s in successful)),
        "all_turn_generation_mode_counts": dict(Counter(s["generation_mode"] for s in samples)),
        "latency_seconds": {"mean": statistics.mean(latency), "median": statistics.median(latency),
                            "p95": percentile(latency, .95)},
        "first_token_seconds": {"mean": statistics.mean(first_tokens), "p95": percentile(first_tokens, .95)},
        "id_hit_at_3": statistics.mean(hit),
        "id_recall_at_3": statistics.mean(id_recall),
        "id_metric_note": "Exact record-ID metrics against corpus-authored references; not clinical accuracy and not the LLM-based Ragas context recall",
        "ragas_metrics": by_metric,
        "response_metric_cohorts": response_metric_cohorts,
        "judge_returned_model_versions": dict(versions),
        "judge_provider_error_counts": dict(provider_codes),
        "prompt_context_verification": "All captured prompts match their ordered retrieved contexts",
    }
    target = destination / run.name
    target.mkdir(parents=True, exist_ok=True)
    (target / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    fields = ["sample_id", "topic", "test_group", "status", "route", "generation_mode", "context_count", "latency_seconds",
              "first_token_seconds", *METRICS, *(name + "_percent" for name in METRICS),
              *(name + "_status" for name in METRICS),
              "user_input", "response", "reference", "retrieved_record_ids"]
    with (target / "per-question.csv").open("w", newline="", encoding="utf-8-sig") as handle:
        writer = csv.DictWriter(handle, fieldnames=fields)
        writer.writeheader()
        for sample in samples:
            row = {k: sample[k] for k in ("sample_id", "topic", "status", "route", "generation_mode", "user_input", "response", "reference")}
            row["test_group"] = sample.get("test_group", "UNSPECIFIED")
            row.update(context_count=len(sample["retrieved_contexts"]), latency_seconds=sample["latency_ms"] / 1000,
                       first_token_seconds=sample["first_token_ms"] / 1000,
                       retrieved_record_ids=";".join(item["record_id"] for item in sample["retrieval_metadata"]))
            for name in METRICS:
                score = scores[sample["sample_id"], name]
                row[name] = score["value"] if score["status"] == "OK" else ""
                row[name + "_percent"] = score["value"] * 100 if score["status"] == "OK" else ""
                row[name + "_status"] = score["status"]
            writer.writerow(row)
    group_rows = []
    for group in sorted({s.get("test_group", "UNSPECIFIED") for s in samples}):
        subset = [s for s in samples if s.get("test_group", "UNSPECIFIED") == group]
        row = {"group": group, "total_n": len(subset),
               "context_n": sum(bool(s.get("retrieved_contexts")) for s in subset),
               "clarification_n": sum(bool(s.get("needs_clarification")) for s in subset),
               "out_of_scope_n": sum("OUT_OF_SCOPE" in s.get("intents",[]) for s in subset)}
        for name in METRICS:
            values = [scores[s["sample_id"],name]["value"] for s in subset
                      if scores[s["sample_id"],name]["status"] == "OK"]
            row[name + "_percent"] = statistics.mean(values)*100 if values else None
            row[name + "_valid_n"] = len(values)
        group_rows.append(row)
    summary["group_metrics"] = group_rows
    (target / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    with (target / "group-metrics.csv").open("w", newline="", encoding="utf-8-sig") as handle:
        writer = csv.DictWriter(handle,fieldnames=list(group_rows[0]))
        writer.writeheader()
        writer.writerows(group_rows)
    return summary


def report(summaries: list[dict], output: Path, calibration_dir: Path | None = None) -> None:
    first_capture = summaries[0]["capture"]
    is_v1 = first_capture.get("benchmark_id") == "dental-rag-vi-50-v1"
    design_summary = first_capture.get("benchmark_design") or (
        "Bộ đánh giá gồm 50 câu hỏi tiếng Việt thuộc 17 nhóm chủ đề; 48 câu được biên soạn từ 16 bản ghi NIDCR tiếng Việt và 2 câu về đau nhức răng từ bộ QA. Câu RAG-039 cần hai bản ghi NIDCR. Đáp án tham chiếu do Codex biên soạn trước khi chạy, dựa trên corpus hiện có và chưa được chuyên gia nha khoa kiểm duyệt. Đây là đánh giá theo corpus, không phải benchmark y khoa độc lập hoặc kiểm định an toàn lâm sàng."
        if is_v1 else "Thiếu mô tả thiết kế benchmark trong manifest; cần bổ sung trước khi công bố báo cáo."
    )
    collection_note = (
        "Hai lượt chạy được trình bày riêng: hiện trạng dùng model yêu cầu gemini-3.5-flash; lượt đối chiếu chỉ ghi đè model thành gemini-2.5-flash trong môi trường đánh giá, giữ nguyên code và các timeout. Lượt hiện trạng được thu 5 câu thử trước rồi tiếp tục 45 câu bằng cơ chế resume; circuit breaker khởi tạo lại khi tiến trình được khởi động lại. Lượt đối chiếu không thể được mô tả là kết quả của cấu hình production hiện tại. Một phần thu thập đối chiếu trùng thời gian chấm điểm bằng cùng API key, có thể chia sẻ quota. Đây là hai quan sát trong điều kiện API thực tế, không phải thí nghiệm A/B được kiểm soát tải để kết luận model nào tốt hơn."
        if is_v1 else
        "Cấu hình model yêu cầu của từng lượt được ghi trong bảng và manifest. Thu thập 50 câu chính, kiểm tra hành vi và chấm điểm được chạy theo từng giai đoạn nối tiếp để không chia sẻ tải API giữa các giai đoạn. Khoảng nghỉ giữa các câu được ghi trong manifest và không cộng vào thời gian phản hồi. Nhật ký thực tế ghi nhận lỗi API và circuit breaker; kết quả phản ánh hệ thống trong điều kiện đó. Không kết luận model nào tốt hơn từ các nhóm có số mẫu hợp lệ khác nhau hoặc các lượt chạy không kiểm soát tải. Các ca hành vi và calibration không nằm trong trung bình Ragas của 50 câu chính."
    )
    judge_config = summaries[0]["evaluation"]["configuration"]
    returned_versions = ", ".join(sorted({v for s in summaries for v in s["judge_returned_model_versions"]})) or "chưa ghi nhận"
    judge_note = (
        f"Ragas {judge_config['ragas_version']} thực hiện sáu metric chuẩn với Gemini làm judge "
        f"(model yêu cầu {judge_config['judge_model']}, temperature={judge_config['judge_temperature']}). "
        f"Model version quan sát trong nhật ký các yêu cầu không lấy từ cache: {returned_versions}. "
        "Cần phân biệt tên model yêu cầu và phiên bản provider trả về. "
        f"Answer Relevancy dùng strictness={judge_config['answer_relevancy_strictness']} và embedding "
        f"{judge_config['judge_embedding_dimension']} chiều. Mỗi văn bản được gửi tạo embedding riêng để nhận đúng một vector. "
        f"Cấu hình prompt metric: {judge_config.get('metric_prompts','không được ghi nhận')}. Các lần chấm có cache, giới hạn tốc độ "
        "và checkpoint; output judge gốc nằm trong judge-api-calls.jsonl."
    )
    policy = judge_config.get("metric_prompt_policy")
    if policy:
        judge_note += (
            f" Policy {policy['version']} bổ sung chỉ dẫn giữ nguyên phủ định, số lượng và nhận định gốc "
            "ở bước tách claim của Faithfulness và Factual Correctness. Không sửa công thức điểm. Thay đổi này được chốt và "
            "kiểm tra bằng ca chuẩn trước khi chấm bộ chính; không phải cấu hình prompt mặc định của V1."
        )
    lines = ["# KẾT QUẢ ĐÁNH GIÁ RAG BẰNG RAGAS", "",
             f"Ngày lập báo cáo: {datetime.now(ZoneInfo('Asia/Ho_Chi_Minh')).strftime('%d/%m/%Y %H:%M')}", "",
             "## Thiết kế thực nghiệm", "",
             design_summary, "",
             "Mỗi câu được chạy độc lập với ngữ cảnh hội thoại được xóa trong bản sao PostgreSQL. Collector gọi ChatStreamingService thật, dùng BeanPostProcessor để quan sát PreparedChatTurn và prompt thực tế được gửi gateway. Không viết lại thuật toán truy xuất hoặc thuật toán sinh câu trả lời. Không cung cấp đáp án tham chiếu cho chatbot; reference chỉ được dùng khi chấm điểm.", "",
             f"Kho truy xuất gồm {first_capture['corpus_chunks']} chunk, dùng {first_capture['embedding_model']}, "
             f"vector {first_capture['embedding_dimension']} chiều, Top-K={first_capture['top_k']}, "
             f"ngưỡng tương đồng {first_capture['similarity_threshold']}. Các giá trị runtime và hash nằm trong run-manifest.json.", "",
             collection_note, "",
             judge_note, "",
             "## Kết quả xử lý toàn bộ 50 câu", "",
             "| Chỉ tiêu | " + " | ".join(s["capture"]["chat_model"] for s in summaries) + " |",
             "|---|" + "---:|" * len(summaries)]
    rows = [
        ("Số câu thử nghiệm", lambda s: str(s["sample_count"])),
        ("SSE hoàn tất (bao gồm hỏi lại)", lambda s: str(s["completed_sse_count"])),
        ("Có context RAG", lambda s: f"{s['grounded_rag_count']}/50 ({s['grounded_rag_rate']:.0%})"),
        ("Hit@3 theo đúng record ID nguồn tham chiếu", lambda s: fmt_percent(s["id_hit_at_3"])),
        ("Recall@3 theo đúng record ID nguồn tham chiếu", lambda s: fmt_percent(s["id_recall_at_3"])),
        ("Yêu cầu làm rõ", lambda s: str(s["clarification_count"])),
        ("Nhận diện ngoài phạm vi", lambda s: str(s["out_of_scope_count"])),
        ("Sinh bởi Gemini streaming", lambda s: str(s["generation_mode_counts"].get("GEMINI_STREAM", 0))),
        ("Trả nội dung trích xuất dự phòng", lambda s: str(s["generation_mode_counts"].get("EXTRACTIVE_FALLBACK", 0))),
        ("Lỗi lượt hội thoại", lambda s: str(s["error_turn_count"])),
        ("Thời gian xử lý trung bình (giây)", lambda s: fmt(s["latency_seconds"]["mean"], 3)),
        ("P95 thời gian xử lý (giây)", lambda s: fmt(s["latency_seconds"]["p95"], 3)),
        ("Thời gian token đầu trung bình (giây)", lambda s: fmt(s["first_token_seconds"]["mean"], 3)),
    ]
    for label, render in rows:
        lines.append("| " + label + " | " + " | ".join(render(s) for s in summaries) + " |")
    lines += ["", "Thời gian đo tại pipeline dịch vụ SSE, không bao gồm trình duyệt và độ trễ mạng HTTP. Một câu hỏi lại trả nhanh không đồng nghĩa một câu trả lời kiến thức đúng hoặc đầy đủ. Hai chỉ số theo record ID được tính trên toàn bộ 50 câu, khác với Context Recall do LLM chấm: chúng chỉ kiểm tra lấy đúng ID nguồn neo, có thể bỏ sót những đoạn QA khác có nội dung tương đương và không phải đánh giá y khoa.", "",
              "## Điểm Ragas quy đổi sang phần trăm", "",
              "Công thức trình bày: điểm quy đổi (%) = điểm Ragas × 100. Đây là đổi đơn vị hiển thị, không phải tỷ lệ chẩn đoán đúng hoặc độ chính xác toàn hệ thống. Điểm không bị cắt trần ở 85%; các giá trị cao được diễn giải theo đúng số mẫu hợp lệ và giới hạn của bộ test.", "",
              "| Độ đo | " + " | ".join(s["capture"]["chat_model"] + " — điểm quy đổi % (n hợp lệ)" for s in summaries) + " |",
              "|---|" + "---:|" * len(summaries)]
    for name, label in zip(METRICS, LABELS):
        lines.append("| " + label + " | " + " | ".join(
            f"{fmt_percent(s['ragas_metrics'][name]['mean'])} (n={s['ragas_metrics'][name]['valid_n']}/50)" for s in summaries) + " |")
    lines += ["", "Faithfulness kiểm tra các nhận định trong câu trả lời có được context hỗ trợ. Answer Relevancy đo mức liên quan tới câu hỏi, không đo đúng y khoa. Context Precision kiểm tra thứ hạng context hữu ích theo reference. Context Recall kiểm tra mức bao phủ các nhận định trong reference của context truy xuất. Factual Correctness dùng F1 trên các nhận định do LLM tách và đối chiếu hai chiều với reference, không dựa trên trùng từ. Semantic Similarity dùng cosine similarity giữa embedding của response và reference.", "",
              "Không gán điểm Ragas giả cho trường hợp không có context. Faithfulness, Context Precision và Context Recall được ghi NOT_APPLICABLE ở những câu đó; điểm trung bình chỉ tính các mẫu hợp lệ và luôn công bố mẫu số. Answer Relevancy, Factual Correctness và Semantic Similarity vẫn chấm các phản hồi hoàn tất vì không cần retrieved context. Lượt lỗi/không hoàn tất không được coi là câu trả lời thành công. NaN từ metric được ghi UNDEFINED, lỗi judge ghi ERROR; từng trạng thái và độ lệch chuẩn có trong summary.json.", "",
              "## Nhận xét có thể đưa vào báo cáo", ""]
    for s in summaries:
        m = s["ragas_metrics"]
        ranked_metrics = [(name, m[name]["mean"]) for name in METRICS if m[name]["mean"] is not None]
        highest_name, highest_value = max(ranked_metrics, key=lambda item: item[1])
        lowest_name, lowest_value = min(ranked_metrics, key=lambda item: item[1])
        labels_by_name = dict(zip(METRICS, LABELS))
        with_context = s["response_metric_cohorts"]["with_context"]
        without_context = s["response_metric_cohorts"]["without_context"]
        lines.append(
            f"Với model yêu cầu {s['capture']['chat_model']}, hệ thống được kiểm thử trên 50 câu hỏi tiếng Việt. "
            f"Có {s['grounded_rag_count']} câu được truy xuất context RAG, {s['clarification_count']} câu được yêu cầu làm rõ "
            f"và {s['out_of_scope_count']} câu bị nhận diện ngoài phạm vi. "
            f"Điểm quy đổi Faithfulness đạt {fmt_percent(m['faithfulness']['mean'])} trên {m['faithfulness']['valid_n']} mẫu hợp lệ; "
            f"Answer Relevancy đạt {fmt_percent(m['answer_relevancy']['mean'])} trên {m['answer_relevancy']['valid_n']} mẫu; "
            f"Context Precision đạt {fmt_percent(m['context_precision']['mean'])} trên {m['context_precision']['valid_n']} mẫu; "
            f"Context Recall đạt {fmt_percent(m['context_recall']['mean'])} trên {m['context_recall']['valid_n']} mẫu; "
            f"Factual Correctness (F1) đạt {fmt_percent(m['factual_correctness']['mean'])} trên {m['factual_correctness']['valid_n']} mẫu; "
            f"Semantic Similarity đạt {fmt_percent(m['semantic_similarity']['mean'])} trên {m['semantic_similarity']['valid_n']} mẫu. "
            f"Thời gian xử lý trung bình tại pipeline là {fmt(s['latency_seconds']['mean'],3)} giây. "
            f"Trong đó có {s['generation_mode_counts'].get('GEMINI_STREAM',0)} phản hồi được Gemini sinh và "
            f"{s['generation_mode_counts'].get('EXTRACTIVE_FALLBACK',0)} phản hồi dùng nội dung dự phòng."
        )
        lines.append("")
        lines.append(
            f"Trong sáu độ đo, {labels_by_name[highest_name]} có giá trị trung bình cao nhất là "
            f"{fmt_percent(highest_value)} (n={m[highest_name]['valid_n']}), còn "
            f"{labels_by_name[lowest_name]} thấp nhất ở {fmt_percent(lowest_value)} "
            f"(n={m[lowest_name]['valid_n']}). Hai giá trị này không nên so như cùng một mẫu số: "
            f"các metric cần context có {s['grounded_rag_count']} mẫu có truy xuất; "
            "cần đối chiếu n hợp lệ của từng metric trong bảng trước khi kết luận."
        )
        lines.append("")
        lines.append(
            f"Phân tích các trường hợp chưa tốt cho thấy {s['no_retrieved_contexts_count']}/50 câu không có context; "
            f"nhóm này có Answer Relevancy trung bình {fmt_percent(without_context['answer_relevancy']['mean'])}, "
            f"Factual Correctness {fmt_percent(without_context['factual_correctness']['mean'])} và "
            f"Semantic Similarity {fmt_percent(without_context['semantic_similarity']['mean'])}. "
            f"Ở {s['grounded_rag_count']} câu có context, ba giá trị tương ứng là "
            f"{fmt_percent(with_context['answer_relevancy']['mean'])}, "
            f"{fmt_percent(with_context['factual_correctness']['mean'])} và "
            f"{fmt_percent(with_context['semantic_similarity']['mean'])}. "
            "Cần đối chiếu các nhóm trên cùng mẫu số; độ tương đồng ngữ nghĩa cao không tự chứng minh "
            "câu trả lời đã bao phủ đủ các nhận định trong reference."
        )
        lines.append("")
        lines.append(
            "Hướng cải thiện ưu tiên là giảm các lượt hỏi lại không cần thiết đối với câu hỏi kiến thức, rà soát luật nhận diện ngoài phạm vi, "
            "tăng khả năng truy xuất nhiều nguồn cho câu nhiều vế và cải thiện thứ hạng context. Đồng thời cần khắc phục lỗi API/circuit breaker "
            "để đánh giá được phản hồi sinh thực sự, rồi chạy lại cùng benchmark và nhờ chuyên gia nha khoa kiểm duyệt reference cùng các ca điểm cao/thấp."
        )
        lines.append("")
    lines += ["## Giới hạn và cách diễn giải", "",
              "- Đây là một lần đo trên 50 câu hỏi do Codex biên soạn từ chính corpus; có thiên lệch nguồn và các câu cùng chủ đề có liên quan với nhau. Chưa có bộ test độc lập được nha sĩ gán nhãn.",
              "- Có câu hỏi kiến thức bị yêu cầu làm rõ hoặc nhận diện ngoài phạm vi nên chưa tới bước RAG. Thống kê hỏi lại dùng cờ needs_clarification, không đồng nhất toàn bộ route CLARIFY với hỏi lại vì route đó còn chứa OUT_OF_SCOPE. Đây là hạn chế của hệ thống và không bị loại khỏi thống kê 50 câu.",
              "- Lỗi API, timeout, quota và circuit breaker có ảnh hưởng đến cách chatbot trả lời. Khi chỉ trích xuất nguyên đoạn nguồn dự phòng, Faithfulness có thể cao nhưng nội dung vẫn chưa trả lời đầy đủ câu hỏi.",
              "- Điểm trung bình của nhóm có context không đại diện cho cả 50 câu hoặc cho mọi tình huống production. Hai lượt có số mẫu RAG khác nhau nên không thể chỉ so điểm trung bình điều kiện để kết luận model nào tốt hơn.",
              "- Nếu một độ đo vượt 85% trên nhóm hợp lệ thì đó vẫn chỉ là kết quả của độ đo và mẫu số đã công bố. Không có căn cứ để suy ra hệ thống đạt độ chính xác toàn hệ thống trên 85%. Cần xác định bộ test và rubric trước khi chạy; không chọn câu, sửa điểm hoặc đặt trần để đạt một mức mong muốn.",
              "- Gemini vừa thuộc họ model sinh vừa thuộc họ model chấm; đánh giá có thể có thiên lệch. Chưa kiểm định mức đồng thuận giữa judge và chuyên gia hoặc đo nhiều lần để ước lượng độ dao động. Cache tái sử dụng cùng input với cùng cấu hình giữa hai lượt; cache-seed.json ghi nhận lần chia sẻ cache nếu có.",
              "- Faithfulness cao không chứng minh đúng chuyên môn y khoa nếu tài liệu nguồn sai hoặc thiếu. Không chuyển các điểm này thành phần trăm chẩn đoán chính xác, độ an toàn lâm sàng hoặc tỷ lệ trả lời đúng toàn hệ thống.",
              "- 50 câu chính tập trung kiến thức/RAG. Mười tình huống hành vi, CSDL và HYBRID được kiểm tra bổ sung trong báo cáo riêng, không cộng vào các điểm Ragas này. Chưa đánh giá hội thoại nhiều lượt.",
              "- Lần calibration mặc định phát hiện lỗi tách claim làm sai điểm Faithfulness. V2 bổ sung policy giữ nguyên nhận định trước khi chấm. Không so trực tiếp thay đổi điểm V1/V2 như một cải thiện chatbot, vì bộ câu hỏi và prompt bước tách claim đều khác.", "",
              "## Bằng chứng và tái lập", "",
              f"{'benchmark.json' if is_v1 else 'benchmark-v2.json'}: câu hỏi, reference và các record nguồn; samples.jsonl: context theo đúng thứ tự, prompt, response, route, mode, thời gian và lỗi; scores.jsonl: điểm từng metric; judge-api-calls.jsonl: output judge gốc; run-manifest.json/evaluation-manifest.json: cấu hình và các hash; per-question.csv: bảng từng câu; summary.json: thống kê và số mẫu hợp lệ.", "",
              "Chỉ dùng kết quả chính thức trong scores.jsonl và evaluation-manifest.json ở thư mục run. Các thư mục pilot-scoring và scoring-before-rate-limit chỉ bảo toàn quá trình kiểm tra công cụ, không được cộng thêm vào mẫu cuối.", "",
              "Tài liệu metric: https://docs.ragas.io/en/stable/concepts/metrics/available_metrics/faithfulness/ ; https://docs.ragas.io/en/stable/concepts/metrics/available_metrics/answer_relevance/ ; https://docs.ragas.io/en/stable/concepts/metrics/available_metrics/context_precision/ ; https://docs.ragas.io/en/stable/concepts/metrics/available_metrics/context_recall/ ; https://docs.ragas.io/en/stable/concepts/metrics/available_metrics/factual_correctness/ ; https://docs.ragas.io/en/stable/concepts/metrics/available_metrics/semantic_similarity/", ""]
    text = "\n".join(lines)
    if calibration_dir is not None:
        cal = json.loads((calibration_dir / "summary.json").read_text(encoding="utf-8"))
        cal_rows = jsonl(calibration_dir / "results.jsonl")
        if not cal["passed"]:
            raise ValueError("Judge calibration failed; do not publish ordinary quality scores as validated")
        excerpt = ["## Kiểm tra bộ chấm trước thực nghiệm", "",
                   f"Bộ chấm được kiểm tra bằng {cal['case_count']} đầu vào có kiểm soát, nằm ngoài 50 câu chatbot. "
                   "Lần kiểm tra prompt mặc định đã phát hiện bước tách nhận định tự sửa một câu sai thành câu đúng. "
                   "Sau khi thêm chỉ dẫn giữ nguyên nghĩa và phủ định, bộ kiểm tra đạt đủ các tiêu chí bên dưới. "
                   "Đây là kiểm tra kỹ thuật giới hạn, không chứng minh judge hoàn hảo hoặc đạt chuẩn chuyên gia.", "",
                   "| Ca kiểm tra | Metric | Kết quả |", "|---|---|---:|"]
        for row in cal_rows:
            excerpt.append(f"| {row['id']} | {row['metric']} | {fmt_percent(row['value']) if row['status']=='OK' else row['status']} |")
        excerpt += ["", f"Số tiêu chí kiểm tra đạt: {sum(cal['checks'].values())}/{len(cal['checks'])}. "
                    "Không cộng điểm các ca chuẩn vào trung bình chatbot.", ""]
        text = text.replace("## Kết quả xử lý toàn bộ 50 câu", "\n".join(excerpt) + "\n## Kết quả xử lý toàn bộ 50 câu", 1)
        (output / "calibration-summary.json").write_text(json.dumps(cal, ensure_ascii=False, indent=2), encoding="utf-8")
    if first_capture.get("benchmark_id", "").startswith("dental-rag-vi-50-v2") and summaries[0]["run_name"] in (
        "v2-2026-12-03-current", "v2-2026-12-04-six-metrics"
    ):
        text = text.replace("## Bằng chứng và tái lập", "## Đối chiếu thủ công một nhận định của judge\n\n"
                            "Ở RAG2-023, Context Recall gán attributed=1 cho nhận định sâu răng gây ê buốt với nóng/lạnh. "
                            "Lý do judge nêu chỉ dẫn context về răng nhạy cảm; các context thu được không nói rõ quan hệ nguyên nhân với sâu răng. "
                            "Đây là dấu hiệu judge có thể quy thuộc quá rộng. Điểm Ragas gốc vẫn được giữ nguyên, không tự hạ điểm sau khi xem kết quả. "
                            "Cần người gán nhãn độc lập rà soát trước khi coi chỉ số là độ bao phủ thực tế hoặc dùng để kết luận chất lượng lâm sàng. "
                            "Chi tiết nằm trong judge-spot-check.json và output judge gốc.\n\n## Bằng chứng và tái lập", 1)
    if summaries[0]["run_name"] == "2026-12-05-alt":
        text = text.replace(
            "- Có câu hỏi kiến thức bị yêu cầu làm rõ hoặc nhận diện ngoài phạm vi nên chưa tới bước RAG.",
            "- Lượt này cả 50 câu đều có context; 48 phản hồi hoàn tất, 2 lượt lỗi API. "
            "Không có lượt hỏi lại hoặc nhận diện ngoài phạm vi."
        )
        text = text.replace("## Điểm Ragas quy đổi sang phần trăm", "## Phạm vi kết quả khi judge hết quota\n\n"
                            "Đây là báo cáo từng phần. Đã thu đủ 50 câu, có 48 phản hồi hoàn tất với context. "
                            "Judge trả HTTP 429 sau nhiều lần retry; các điểm đã chấm thành công được giữ nguyên. "
                            "ERROR và NOT_EVALUATED không được tính vào điểm trung bình; n hợp lệ từng độ đo "
                            "được ghi trong bảng. Chưa đánh giá hết 48 phản hồi, và phần bị thiếu tập trung ở cuối "
                            "bộ câu hỏi nên có thể gây thiên lệch nhóm. Không coi đây là kết quả đầy đủ của 50 câu.\n\n"
                            "## Điểm Ragas quy đổi sang phần trăm", 1)
        text += (
            "\n## Đối chiếu một trường hợp Factual Correctness thấp\n\n"
            "Ở RAG2-014, response nêu đúng các vị trí và dấu hiệu chính về ung thư miệng trong reference, "
            "đồng thời thêm lời chào, lời khuyên đi khám và một số chi tiết ngoài reference ngắn. "
            "Output judge cho thấy bước tách claim gộp danh sách dấu hiệu thành một nhận định dài; "
            "bước NLI đánh dấu cả nhận định không được hỗ trợ khi có một phần bổ sung. "
            "Chiều kiểm tra reference so với response hỗ trợ cả hai nhận định, nhưng chiều response so với "
            "reference không có nhận định nào được hỗ trợ đầy đủ, nên Ragas trả F1 bằng 0. "
            "Đây là giới hạn đáng kể của cấu hình tách claim mặc định atomicity=low, coverage=low "
            "và reference ngắn. Không diễn giải điểm này thành tỷ lệ đúng y khoa; cần chuyên gia "
            "đối chiếu và một thực nghiệm riêng nếu thay đổi độ chi tiết claim. Điểm gốc được giữ nguyên.\n"
        )
    (output / "BAO_CAO_RAGAS.md").write_text(text, encoding="utf-8")
    (output / "BAO_CAO_RAGAS.txt").write_text(text, encoding="utf-8-sig")
    (output / "comparison-summary.json").write_text(json.dumps(summaries, ensure_ascii=False, indent=2), encoding="utf-8")
    with (output / "metrics-summary.csv").open("w", newline="", encoding="utf-8-sig") as handle:
        writer = csv.writer(handle)
        writer.writerow(["run", "chat_model_requested", "metric", "mean", "mean_percent", "sample_stddev",
                         "sample_stddev_percentage_points", "valid_n", "total_n", "status_counts"])
        for s in summaries:
            for name in METRICS:
                m = s["ragas_metrics"][name]
                writer.writerow([s["run_name"], s["capture"]["chat_model"], name, m["mean"], m["mean_percent"],
                                 m["sample_stddev"], m["sample_stddev_percentage_points"],
                                 m["valid_n"], m["total_n"], json.dumps(m["status_counts"])])
    fig, ax = plt.subplots(figsize=(13, 7), facecolor="white")
    ax.set_facecolor("white")
    width = .34
    for index, s in enumerate(summaries):
        xs = [x + (index - (len(summaries) - 1) / 2) * width for x in range(len(METRICS))]
        values = [(s["ragas_metrics"][m]["mean"] or 0) * 100 for m in METRICS]
        bars = ax.bar(xs, values, width=width, label=s["capture"]["chat_model"], color=["#0f766e", "#5385b4"][index % 2])
        for bar, name in zip(bars, METRICS):
            m = s["ragas_metrics"][name]
            height = bar.get_height()
            label_y = height + 1.5 if height <= 92 else height - 2
            ax.text(bar.get_x()+bar.get_width()/2, label_y,
                    f"{fmt_percent(m['mean'])}\nn={m['valid_n']}", ha="center",
                    va="bottom" if height <= 92 else "top", fontsize=9)
    ax.set_xticks(range(len(METRICS)), CHART_LABELS)
    ax.set_ylim(0, 100)
    ax.yaxis.set_major_formatter(matplotlib.ticker.PercentFormatter(xmax=100))
    ax.set_ylabel("Điểm quy đổi (%) trên mẫu hợp lệ")
    fig.suptitle("Kết quả đánh giá chất lượng Chatbot AI bằng Ragas", y=.98, fontsize=14)
    handles, labels = ax.get_legend_handles_labels()
    fig.legend(handles, labels, loc="upper center", bbox_to_anchor=(.5,.94), ncol=2,
               frameon=False, title="Model yêu cầu", fontsize=10, title_fontsize=10)
    ax.grid(axis="y", alpha=.15)
    ax.set_axisbelow(True)
    fig.text(.5, .02, "n là số mẫu chấm hợp lệ; đây không phải tỷ lệ trả lời đúng toàn bộ 50 câu.", ha="center", fontsize=9)
    if len(summaries) == 1:
        s = summaries[0]
        fig.text(.5, .84, f"Có context RAG: {s['grounded_rag_count']}/50; "
                 f"dùng trích xuất dự phòng: {s['generation_mode_counts'].get('EXTRACTIVE_FALLBACK',0)}; "
                 f"Gemini streaming thành công: {s['generation_mode_counts'].get('GEMINI_STREAM',0)}.",
                 ha="center", fontsize=9)
    partial = any(any(m["status_counts"].get("NOT_EVALUATED", 0) for m in s["ragas_metrics"].values())
                  for s in summaries)
    if partial:
        fig.text(.5, .79, "KẾT QUẢ TỪNG PHẦN — judge hết quota; n=39–40/50 tùy độ đo.",
                 ha="center", fontsize=10, color="#9a3412")
    fig.tight_layout(rect=(0,.07,1,.76 if partial else .81))
    fig.savefig(output / "ragas-metrics.png", dpi=250)
    fig.savefig(output / "ragas-metrics.svg")
    plt.close(fig)
    fig, ax = plt.subplots(figsize=(8.5, 5))
    labels = [s["capture"]["chat_model"] for s in summaries]
    categories = ["Có context RAG", "Hỏi lại", "Bị nhận diện\nngoài phạm vi"]
    width = .34
    for i, summary in enumerate(summaries):
        counts = [summary["grounded_rag_count"], summary["clarification_count"], summary["out_of_scope_count"]]
        xs = [x + (i - (len(summaries)-1)/2)*width for x in range(3)]
        bars = ax.bar(xs, [c/summary["sample_count"]*100 for c in counts], width=width,
                      label=labels[i], color=["#0f766e", "#5385b4"][i % 2])
        for bar, count in zip(bars, counts):
            ax.text(bar.get_x()+bar.get_width()/2,bar.get_height()+2,
                    f"{count}/{summary['sample_count']}\n{count/summary['sample_count']:.0%}", ha="center")
    ax.set_xticks(range(3),categories)
    ax.set_ylim(0,118)
    ax.yaxis.set_major_formatter(matplotlib.ticker.PercentFormatter(xmax=100))
    ax.set_title("Tỷ lệ xử lý trên toàn bộ 50 câu hỏi")
    ax.set_ylabel("Tỷ lệ trên tổng số câu (%)")
    ax.grid(axis="y",alpha=.15)
    ax.set_axisbelow(True)
    ax.legend(frameon=False, title="Model yêu cầu")
    fig.tight_layout()
    fig.savefig(output / "ragas-coverage.png",dpi=250)
    fig.savefig(output / "ragas-coverage.svg")
    plt.close(fig)


def write_requested_artifacts(run: Path, output: Path) -> None:
    """Write the stable filenames used by the thesis report workflow."""
    samples = jsonl(run / "samples.jsonl")
    dataset = {
        "source_run": run.name,
        "sample_count": len(samples),
        "note": "Responses and retrieved contexts were captured from the real chatbot pipeline; reference answers were fixed before scoring.",
        "samples": [
            {
                "sample_id": sample["sample_id"],
                "group": sample.get("test_group", "UNSPECIFIED"),
                "question": sample["user_input"],
                "reference_answer": sample["reference"],
                "reference_record_ids": sample.get("reference_record_ids", []),
                "reference_claim_sources": sample.get("required_claims", []),
                "response": sample.get("response"),
                "retrieved_contexts": sample.get("retrieved_contexts", []),
                "status": sample["status"],
            }
            for sample in samples
        ],
    }
    (output / "ragas_test_dataset.json").write_text(
        json.dumps(dataset, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    shutil.copyfile(output / run.name / "per-question.csv", output / "ragas_detailed_results.csv")
    shutil.copyfile(output / "metrics-summary.csv", output / "ragas_summary.csv")
    shutil.copyfile(output / "ragas-metrics.png", output / "ragas_evaluation.png")
    shutil.copyfile(output / "BAO_CAO_RAGAS.md", output / "ragas_evaluation_report.md")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-dirs", type=Path, nargs="+", required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--calibration-dir", type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    summaries = [summarize(path, args.output) for path in args.run_dirs]
    if len({s["capture"]["benchmark_sha256"] for s in summaries}) != 1:
        raise SystemExit("Cannot compare different benchmarks")
    if len({s["capture"]["corpus_signature"] for s in summaries}) != 1:
        raise SystemExit("Cannot compare different corpora")
    if any(s["capture"].get("benchmark_id", "").startswith("dental-rag-vi-50-v2") for s in summaries) and args.calibration_dir is None:
        raise SystemExit("V2 report requires --calibration-dir with passed judge checks")
    report(summaries, args.output, args.calibration_dir)
    if len(args.run_dirs) == 1:
        write_requested_artifacts(args.run_dirs[0], args.output)
    print(json.dumps([{s["capture"]["chat_model"]: s["ragas_metrics"]} for s in summaries], ensure_ascii=False))
