# Đánh giá RAG bằng Ragas

Công cụ offline để thu thập các lượt chạy thật của chatbot và tạo số liệu cho báo cáo.
Không cần thay đổi Controller, API công khai, migration hoặc Frontend.

## Bộ đánh giá

- `benchmark.json`: 50 câu hỏi độc lập, 17 nhóm chủ đề; câu hỏi và reference được biên soạn trước khi chạy.
- 48 câu dựa trên 16 bản ghi NIDCR tiếng Việt; 2 câu dựa trên bộ QA đau răng. RAG-039 dùng cả hai bản ghi để so sánh.
- Reference do Codex soạn dựa trên corpus, **chưa được chuyên gia nha khoa kiểm duyệt**. Đây là đánh giá theo corpus và có thiên lệch nguồn, không phải kiểm định tính đúng y khoa.
- Reference không được đưa cho chatbot. Chỉ Ragas nhận reference khi chấm.
- Không thêm bộ benchmark vào `knowledge-base` hoặc tạo embedding cho bộ benchmark trong kho RAG.

### Bộ V2: câu hỏi đa dạng và kiểm tra bộ chấm

- [TEST_CASES_RAGAS_V2.txt](TEST_CASES_RAGAS_V2.txt): bản đọc/copy đầy đủ 70 ca và quy trình chấm.
- [benchmark-v2.json](benchmark-v2.json): 50 ca RAG có đáp án trong corpus, gồm 15 câu diễn đạt đời thường,
  20 câu nhiều nguồn, 10 câu phủ định/tiền đề sai và 5 câu nhiều vế. Mỗi ca có `required_claims` và snapshot nguồn neo.
- [behavior-cases-v2.json](behavior-cases-v2.json): 10 ca thiếu thông tin, yêu cầu không thể đáp ứng, DB_ONLY và HYBRID;
  kiểm tra hành vi hoặc dữ liệu thực tế riêng, không trộn vào Context Recall nha khoa.
- [judge-calibration-v2.json](judge-calibration-v2.json): 14 fixture kiểm tra judge với context đủ/thiếu/lạc đề,
  câu trả lời trái nguồn, thứ hạng context, Factual Correctness và Semantic Similarity. Đây là đầu vào kiểm tra có kiểm soát,
  không phải retrieval thực tế.

V2 do Codex biên soạn từ corpus, chưa phải benchmark chuyên gia độc lập. Đã chạy thực nghiệm ngày 03/12/2026:
50 câu chính, 10 ca hành vi riêng và 14 fixture kiểm tra bộ chấm. Các trường `DRAFT_NOT_EXECUTED`
trong file bộ câu hỏi là trạng thái khi chốt đầu vào; giữ nguyên các file đó để bảo toàn SHA-256 đã ghi trong manifest.
Kết quả thực thi nằm ở `results/report-v2-2026-12-03` và các thư mục `results/v2-2026-12-03-*`.
Không bắt buộc kết quả dưới 80% hoặc dưới 100%; ca thật sự đủ bằng chứng có thể đạt điểm tối đa.
Nếu calibration thiếu bằng chứng vẫn được judge cho điểm tối đa, cần đối chiếu thủ công hoặc xem lại judge.
Không nạp fixture có thông tin sai vào vector store và không tính điểm calibration là điểm của chatbot.

### Chốt cấu hình bộ chấm V2

```powershell
evaluation/ragas/.venv/Scripts/python.exe evaluation/ragas/calibrate.py `
  --suite evaluation/ragas/judge-calibration-v2.json `
  --output evaluation/ragas/results/v2-judge-check
```

Kiểm tra `summary.json` có `passed=true` trước khi chấm bộ chính.
`metrics_config.py` bổ sung chỉ dẫn giữ nguyên nghĩa, phủ định và số lượng ở bước tách claim của Faithfulness.
Lý do: kiểm tra prompt mặc định phát hiện judge tự sửa một câu sai thành câu đúng trước bước NLI.
Công thức metric không thay đổi; policy và hash được ghi trong manifest. Không so trực tiếp Faithfulness V1
với V2 như thể chỉ có chatbot thay đổi. Các file kết quả V1 vẫn được giữ để đối chiếu lịch sử.

Lúc đo V2, dùng `EVAL_CASE_DELAY_MS=8000` để giãn cách các lượt và chạy thu thập/chấm điểm tuần tự,
tránh tự tạo tải quota giữa các tiến trình đánh giá. Thời gian giãn cách không nằm trong latency từng câu.

Để thu thập 50 ca RAG V2 trong một thư mục mới, thêm tham số:

```powershell
./evaluation/ragas/run.ps1 `
  -DatabaseName ragas_eval_v2_01 `
  -BenchmarkPath evaluation/ragas/benchmark-v2.json `
  -OutputDirectory evaluation/ragas/results/v2-01 `
  -PythonExecutable evaluation/ragas/.venv/Scripts/python.exe
```

Đánh giá 10 ca hành vi và 14 ca chuẩn theo hướng dẫn trong TXT; chúng không phải file benchmark cho collector.
`build_testcases_v2.py` tạo lại các file V2 từ danh mục claim/câu hỏi cố định, không gọi model hoặc sửa corpus.

## Thu thập dữ liệu đúng lượt

`CollectRagasSamples.java` khởi tạo ứng dụng Spring thực tế và gọi `ChatStreamingService.streamMessage()`.
BeanPostProcessor chỉ nằm trong launcher offline, quan sát `ChatOrchestrator.prepareTurn()` và gateway streaming thật.
Mỗi câu xuất nguyên văn context và thứ tự từ `PreparedChatTurn`, prompt, response, route, mode và thời gian.
Khi gateway thực sự được gọi, kiểm tra prompt gateway giống prompt đã chuẩn bị.
Đối với fallback do circuit breaker, prompt có thể được chuẩn bị nhưng không được gửi đến Gemini.

Chương trình chỉ chấp nhận database local có tên `ragas_eval_*` và kiểm tra lại `current_database()`.
Lịch sử riêng của user PATIENT trong bản sao được xóa giữa các câu. Không chạy collector trên database thật.
Scheduler đồng bộ bị vô hiệu hóa bằng cron `-`; không tạo lại 655 embedding đã có.

## Cài đặt

Yêu cầu Java 21, Maven, Python 3.10 trở lên và PostgreSQL/pgvector native. Không dùng Docker hoặc H2.
Nếu Maven chưa có trong PATH, truyền `-MavenExecutable` bằng đường dẫn đầy đủ tới `mvn.cmd`.

```powershell
python -m venv evaluation/ragas/.venv
evaluation/ragas/.venv/Scripts/python.exe -m pip install -r evaluation/ragas/requirements-lock.txt
```

Đặt `GEMINI_API_KEY`, `DB_PASSWORD` và `JAVA_HOME` trong environment; không đưa secret vào source hoặc báo cáo.
`run.ps1` có thể lấy Gemini key từ User environment. Username DB mặc định là `postgres`.

## Chạy

Từ repository root, với một tên database và thư mục output mới:

```powershell
./evaluation/ragas/run.ps1 `
  -DatabaseName ragas_eval_demo_01 `
  -OutputDirectory evaluation/ragas/results/demo-01 `
  -PythonExecutable evaluation/ragas/.venv/Scripts/python.exe
```

Nếu chưa tồn tại, script tạo database đích bằng snapshot từ `dental_clinic`.
Script không drop database hoặc ghi đè database đích đã tồn tại.
Snapshot có thể chứa dữ liệu nghiệp vụ; giữ local và không đưa snapshot vào gói báo cáo công khai.

Chạy thử 5 câu bằng `-Limit 5`, sau đó chạy lại cùng thư mục với `-Limit 50` để tiếp tục.
Sample đã thu thập, kể cả các lượt lỗi/hỏi lại, được giữ nguyên và không tự chạy lại để chọn kết quả đẹp.
Để thử model khác, dùng một thư mục mới và `-ChatModelOverride gemini-2.5-flash`.
Đây chỉ là ghi đè process của launcher, không thay đổi cấu hình hệ thống đang vận hành.

Chấm lại phần lỗi judge và giữ nguyên điểm đã thành công:

```powershell
evaluation/ragas/.venv/Scripts/python.exe evaluation/ragas/evaluate.py `
  --run-dir evaluation/ragas/results/demo-01 --retry-errors
```

Nếu thay benchmark, corpus hoặc cấu hình chấm, dùng thư mục run mới.
Không cộng điểm pilot hoặc các lần retry như các câu hỏi mới.

## Metric và quota

Điều kiện trước khi chấm và xuất báo cáo: ít nhất 30 mẫu hoàn tất có response và context truy xuất không rỗng.
`coverage.py` kiểm tra điều kiện này trong cả `evaluate.py` và `report.py`; dưới ngưỡng sẽ dừng với thông báo
coverage thực tế. Đây là điều kiện tối thiểu của thực nghiệm này, không chứng minh độ đại diện thống kê.
Giữ đủ 50 câu và công bố cả tỷ lệ không truy xuất được; không chỉ chọn 30 câu điểm tốt.
Các báo cáo cũ 13/50 là quan sát lịch sử, không đạt điều kiện mới. Thu thập lại vào thư mục run mới
sau khi thay đổi định tuyến, không ghép capture trước và sau sửa thành cùng một run.

Sử dụng đúng `ragas.metrics.collections` của Ragas 0.4.4:

- `Faithfulness`: câu trả lời và context.
- `AnswerRelevancy`: câu hỏi và câu trả lời, strictness=3, cần LLM và embeddings.
- `ContextPrecision`: câu hỏi, reference và context có thứ tự.
- `ContextRecall`: câu hỏi, reference và context.
- `FactualCorrectness(mode="f1")`: tách claim bằng LLM, đối chiếu hai chiều response/reference và tính F1; không phải F1 trùng từ.
- `SemanticSimilarity`: cosine similarity giữa embedding của response và reference.

Model judge yêu cầu mặc định `gemini-2.5-flash`, temperature=0; embedding judge là `gemini-embedding-2`, 768 chiều.
Tên model trả về có thể khác tên yêu cầu; kiểm tra `model_version` trong `judge-api-calls.jsonl` trước khi mô tả trong báo cáo.
Không gọi một điểm Faithfulness là phần trăm đúng y khoa hoặc độ chính xác toàn hệ thống.

Adapter embedding gửi riêng từng câu để nhận đúng một vector 768 chiều mỗi văn bản.
Trong tổ hợp SDK/model dùng ở lần chạy này, truyền danh sách string có thể trả một vector kết hợp,
làm Ragas reshape sai thành vector 256 chiều; adapter chỉ sửa cách gọi SDK, không sửa công thức metric.

`judge_provider.py` giới hạn các yêu cầu LLM cách nhau tối thiểu 4,5 giây, tuân thủ RetryInfo của lỗi 429/5xx.
Có cache và checkpoint để tiếp tục sau timeout/quota. Mỗi lỗi judge được ghi ERROR, không đổi thành điểm 0.
Không có context thì ba metric cần context là NOT_APPLICABLE. Phản hồi hoàn tất vẫn được chấm Answer Relevancy,
Factual Correctness và Semantic Similarity vì ba metric này không cần retrieved context.

## Xuất báo cáo

```powershell
evaluation/ragas/.venv/Scripts/python.exe evaluation/ragas/report.py `
  --run-dirs evaluation/ragas/results/demo-01 `
  --output evaluation/ragas/results/report
```

`--run-dirs` nhận nhiều thư mục nếu cần so sánh. Mỗi lượt cuối phải đủ 50 câu.
Khi xuất báo cáo V2, bắt buộc thêm `--calibration-dir` trỏ tới thư mục kiểm tra bộ chấm đã đạt.

Output gồm:

- `BAO_CAO_RAGAS.txt`, `BAO_CAO_RAGAS.md`: phương pháp, số liệu, đoạn diễn giải và giới hạn.
- `metrics-summary.csv`: điểm gốc, điểm quy đổi %, độ lệch chuẩn và n hợp lệ.
- `<run>/per-question.csv`: điểm gốc, cột điểm quy đổi %, response, route và thời gian từng câu.
- `<run>/summary.json`, `comparison-summary.json`: thống kê có thể kiểm chứng.
- `ragas-metrics.png`: biểu đồ % xuất ở 250 dpi, ghi số mẫu hợp lệ trên từng cột.
- `ragas-coverage.png`: tỷ lệ có context, hỏi lại và bị nhận diện ngoài phạm vi trên đủ 50 câu.
- Hai biểu đồ cũng có bản SVG; `verification.json` đối chiếu điểm gốc, bảng %, hash và tính toàn vẹn RAG.
- Khi chỉ xuất một run, script đồng thời tạo các tên file ổn định theo yêu cầu báo cáo:
  `ragas_test_dataset.json`, `ragas_detailed_results.csv`, `ragas_summary.csv`,
  `ragas_evaluation.png` và `ragas_evaluation_report.md`.

Lần chạy V2 ngày 03/12/2026: Faithfulness 88,37% (n=13), Answer Relevancy 20,99% (n=50),
Context Precision 67,31% (n=13), Context Recall 87,82% (n=13). Chỉ 13/50 câu có context;
cả 13 dùng fallback trích xuất do lỗi API/circuit breaker. Không mô tả đây là 50 câu Gemini sinh thành công.
`behavior_report_v2.py` đối chiếu riêng 10 ca hành vi với snapshot DB và ghi rõ các nhận xét thủ công.
`verify_results_v2.py` kiểm tra số liệu xuất báo cáo; không chứng minh độ đúng lâm sàng của judge.

Lần chấm đủ sáu độ đo ngày 04/12/2026 tái sử dụng đúng 50 capture bất biến: Context Precision 67,31% (n=13),
Context Recall 87,82% (n=13), Faithfulness 88,37% (n=13), Answer Relevancy 20,99% (n=50),
Factual Correctness F1 5,92% (n=50) và Semantic Similarity 63,96% (n=50). Kết quả cùng artifact theo tên ổn định
nằm trong `results/report-v2-six-2026-12-04`; raw scores nằm trong `results/v2-2026-12-04-six-metrics`.

Điểm quy đổi % = điểm Ragas × 100, không cắt trần ở 85% hoặc điều chỉnh để đạt một khoảng mong muốn.
Đây là quy đổi thang điểm, không phải phần trăm chẩn đoán đúng hoặc độ chính xác toàn hệ thống.

Raw evidence nằm trong thư mục run: `samples.jsonl`, `scores.jsonl`, hai manifest và `judge-api-calls.jsonl`.
Results và cache được gitignore; muốn lưu trữ thì sao lưu riêng artifacts đã kiểm tra không có secret.

Tài liệu chính thức: [Ragas metrics](https://docs.ragas.io/en/stable/concepts/metrics/available_metrics/),
[Gemini](https://docs.ragas.io/en/stable/howtos/integrations/gemini/).
