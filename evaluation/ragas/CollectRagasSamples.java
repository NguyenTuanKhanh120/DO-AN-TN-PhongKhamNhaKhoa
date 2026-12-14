import com.dentalclinic.DentalClinicApplication;
import com.dentalclinic.ai.config.AiProperties;
import com.dentalclinic.ai.gateway.AiProviderFailureClassifier;
import com.dentalclinic.ai.gateway.AiStreamingChatGateway;
import com.dentalclinic.ai.knowledge.config.KnowledgeRetrievalProperties;
import com.dentalclinic.ai.orchestration.service.ChatQueryPlanner;
import com.dentalclinic.chat.dto.ChatStreamTokenEvent;
import com.dentalclinic.chat.dto.SendChatMessageRequest;
import com.dentalclinic.chat.dto.SendChatMessageResponse;
import com.dentalclinic.chat.model.PreparedChatTurn;
import com.dentalclinic.chat.service.ChatOrchestrator;
import com.dentalclinic.chat.service.ChatPersistenceService;
import com.dentalclinic.chat.service.ChatStreamingService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Offline evaluation launcher; deliberately outside the production component scan. */
public class CollectRagasSamples {
    private static final AtomicReference<Trace> ACTIVE = new AtomicReference<>();

    private static final class Trace {
        volatile PreparedChatTurn prepared;
        volatile SendChatMessageResponse response;
        volatile String systemPrompt;
        volatile String userPrompt;
        volatile String providerFailure;
        final AtomicInteger providerTokens = new AtomicInteger();
    }

    @Configuration(proxyBeanMethods = false)
    static class CaptureConfiguration {
        @Bean
        static BeanPostProcessor captureRagasTrace() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (bean instanceof ChatOrchestrator) {
                        ProxyFactory proxy = new ProxyFactory(bean);
                        proxy.setProxyTargetClass(true);
                        proxy.addAdvice((MethodInterceptor) invocation -> {
                            Object result = invocation.proceed();
                            Trace trace = ACTIVE.get();
                            if (trace != null && result instanceof PreparedChatTurn prepared) {
                                trace.prepared = prepared;
                            }
                            if (trace != null && result instanceof SendChatMessageResponse response) {
                                trace.response = response;
                            }
                            return result;
                        });
                        return proxy.getProxy();
                    }
                    if (bean instanceof AiStreamingChatGateway) {
                        ProxyFactory proxy = new ProxyFactory(bean);
                        proxy.setInterfaces(AiStreamingChatGateway.class);
                        proxy.addAdvice((MethodInterceptor) invocation -> {
                            Trace trace = ACTIVE.get();
                            if (trace == null || !invocation.getMethod().getName().equals("stream")) {
                                return invocation.proceed();
                            }
                            trace.systemPrompt = (String) invocation.getArguments()[0];
                            trace.userPrompt = (String) invocation.getArguments()[1];
                            @SuppressWarnings("unchecked")
                            Flux<String> tokens = (Flux<String>) invocation.proceed();
                            return tokens.doOnNext(token -> trace.providerTokens.incrementAndGet())
                                    .doOnError(error -> trace.providerFailure =
                                            AiProviderFailureClassifier.classify(error).name());
                        });
                        return proxy.getProxy();
                    }
                    return bean;
                }
            };
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException("Usage: CollectRagasSamples benchmark.json output-directory [limit]");
        }
        String databaseUrl = System.getenv("DB_URL");
        if (databaseUrl == null || !databaseUrl.matches(
                "jdbc:postgresql://(?:localhost|127\\.0\\.0\\.1)(?::[0-9]+)?/ragas_eval_[a-z0-9_]+")) {
            throw new IllegalArgumentException("Refusing to write: DB_URL must name a local ragas_eval_* copy");
        }
        Path benchmarkPath = Path.of(args[0]).toAbsolutePath().normalize();
        Path output = Path.of(args[1]).toAbsolutePath().normalize();
        int limit = args.length > 2 ? Integer.parseInt(args[2]) : Integer.MAX_VALUE;
        long caseDelayMs = Long.parseLong(System.getenv().getOrDefault("EVAL_CASE_DELAY_MS", "1000"));
        if (caseDelayMs < 0 || caseDelayMs > 60_000) {
            throw new IllegalArgumentException("EVAL_CASE_DELAY_MS must be between 0 and 60000");
        }
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        JsonNode benchmark = json.readTree(Files.readString(benchmarkPath));
        Set<String> ids = new HashSet<>();
        for (JsonNode sample : benchmark.path("samples")) {
            if (!ids.add(sample.path("id").asText()) || sample.path("reference").asText().isBlank()
                    || sample.path("user_input").asText().isBlank()) {
                throw new IllegalArgumentException("Invalid or duplicate benchmark sample");
            }
        }
        Files.createDirectories(output);
        String benchmarkHash = sha256(Files.readAllBytes(benchmarkPath));
        try (var context = new SpringApplicationBuilder(
                DentalClinicApplication.class, CaptureConfiguration.class)
                .run("--spring.datasource.url=" + databaseUrl,
                        "--server.port=0", "--server.address=127.0.0.1",
                        "--spring.main.banner-mode=off", "--app.ai.enabled=true",
                        "--app.ai.knowledge-base.sync-cron=-")) {
            JdbcClient jdbc = context.getBean(JdbcClient.class);
            String actualDatabase = jdbc.sql("select current_database()").query(String.class).single();
            if (!actualDatabase.matches("ragas_eval_[a-z0-9_]+")) {
                throw new IllegalStateException("Not an isolated evaluation database");
            }
            String corpusSignature = jdbc.sql("""
                    select md5(coalesce(string_agg(md5(row(v.id,v.content,v.metadata,v.embedding)::text),
                    '' order by v.id),'')) from vector_store v
                    """).query(String.class).single();
            Path manifestPath = output.resolve("run-manifest.json");
            if (Files.exists(manifestPath)) {
                JsonNode existing = json.readTree(Files.readString(manifestPath));
                if (!benchmarkHash.equals(existing.path("benchmark_sha256").asText())
                        || !corpusSignature.equals(existing.path("corpus_signature").asText())) {
                    throw new IllegalStateException("Benchmark/corpus changed; choose a new run directory");
                }
            } else {
                AiProperties ai = context.getBean(AiProperties.class);
                KnowledgeRetrievalProperties retrieval = context.getBean(KnowledgeRetrievalProperties.class);
                ObjectNode manifest = json.createObjectNode();
                manifest.put("started_at", Instant.now().toString());
                manifest.put("benchmark_id", benchmark.path("benchmark_id").asText());
                manifest.put("benchmark_design", benchmark.path("design").asText());
                if (benchmark.has("group_counts")) {
                    manifest.set("benchmark_group_counts", benchmark.path("group_counts"));
                }
                manifest.put("benchmark_sha256", benchmarkHash);
                manifest.put("corpus_signature", corpusSignature);
                manifest.put("corpus_chunks", jdbc.sql("select count(*) from vector_store").query(Long.class).single());
                manifest.put("reference_author", benchmark.path("reference_author").asText());
                manifest.put("git_head", System.getenv("EVAL_GIT_HEAD"));
                manifest.put("source_code_sha256", sourceHash(Path.of("src/main")));
                manifest.put("database", actualDatabase);
                manifest.put("chat_model", ai.chatModel());
                manifest.put("embedding_model", ai.embeddingModel());
                manifest.put("embedding_dimension", ai.embeddingDimension());
                manifest.put("temperature", ai.temperature());
                manifest.put("top_k", retrieval.defaultTopK());
                manifest.put("similarity_threshold", retrieval.similarityThreshold());
                manifest.put("java_version", System.getProperty("java.version"));
                manifest.put("between_cases_delay_ms", caseDelayMs);
                manifest.put("transport", "Actual ChatStreamingService SSE event pipeline; no browser/network latency");
                manifest.put("timeouts", "Unchanged application configuration (preparation 6s, RAG 3s, streaming idle 5s by default)");
                manifest.set("knowledge_sources", json.valueToTree(jdbc.sql("""
                        select source_key, content_hash, chunk_count, embedding_model, embedding_dimension
                        from knowledge_sources order by source_key
                        """).query().listOfRows()));
                Files.writeString(manifestPath, json.writerWithDefaultPrettyPrinter().writeValueAsString(manifest),
                        StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            }
            Set<String> finished = new HashSet<>();
            Path samplesPath = output.resolve("samples.jsonl");
            if (Files.exists(samplesPath)) {
                for (String line : Files.readAllLines(samplesPath)) {
                    if (!line.isBlank()) finished.add(json.readTree(line).path("sample_id").asText());
                }
            }
            UUID userId = jdbc.sql("select id from users where role='PATIENT' order by id limit 1")
                    .query(UUID.class).single();
            ChatPersistenceService persistence = context.getBean(ChatPersistenceService.class);
            ChatStreamingService streaming = context.getBean(ChatStreamingService.class);
            ChatQueryPlanner planner = context.getBean(ChatQueryPlanner.class);
            int index = 0;
            for (JsonNode sample : benchmark.path("samples")) {
                if (++index > limit) break;
                String id = sample.path("id").asText();
                if (finished.contains(id)) continue;
                persistence.clearHistory(userId);
                Trace trace = new Trace();
                ACTIVE.set(trace);
                long started = System.nanoTime();
                long[] firstToken = {-1L};
                StringBuilder text = new StringBuilder();
                var errors = json.createArrayNode();
                ObjectNode record = json.createObjectNode();
                record.put("sample_id", id);
                record.put("topic", sample.path("topic").asText());
                record.put("user_input", sample.path("user_input").asText());
                record.put("reference", sample.path("reference").asText());
                if (sample.has("group")) record.put("test_group", sample.path("group").asText());
                if (sample.has("required_claims")) record.set("required_claims", sample.path("required_claims"));
                record.set("reference_record_ids", sample.path("reference_record_ids"));
                var referenceContexts = record.putArray("reference_contexts");
                for (JsonNode referenceId : sample.path("reference_record_ids")) {
                    String content = jdbc.sql("select content from vector_store where metadata->>'recordId'=:id")
                            .param("id", referenceId.asText()).query(String.class).single();
                    referenceContexts.add(content);
                }
                try {
                    var events = streaming.streamMessage(userId,
                                    new SendChatMessageRequest(sample.path("user_input").asText()))
                            .doOnNext(event -> {
                                if (event.data() instanceof ChatStreamTokenEvent token) {
                                    if (firstToken[0] < 0) firstToken[0] = elapsed(started);
                                    text.append(token.content());
                                }
                            }).collectList().block(Duration.ofSeconds(60));
                    boolean completed = false;
                    for (var event : events == null ? List.<org.springframework.http.codec.ServerSentEvent<Object>>of() : events) {
                        if ("error".equals(event.event())) errors.add(json.valueToTree(event.data()));
                        if ("completed".equals(event.event())) completed = true;
                    }
                    record.put("status", completed && errors.isEmpty() ? "COMPLETED" : "ERROR");
                } catch (Exception failure) {
                    record.put("status", "ERROR");
                    errors.addObject().put("type", failure.getClass().getSimpleName());
                }
                record.put("latency_ms", elapsed(started));
                record.put("first_token_ms", firstToken[0]);
                record.put("recorded_at", Instant.now().toString());
                record.set("errors", errors);
                record.put("response", trace.response == null ? text.toString() : trace.response.answer());
                record.put("provider_tokens", trace.providerTokens.get());
                record.put("provider_failure", trace.providerFailure);
                var contexts = record.putArray("retrieved_contexts");
                var evidence = record.putArray("retrieval_metadata");
                if (trace.prepared != null) {
                    var prepared = trace.prepared;
                    record.put("request_id", prepared.requestId());
                    record.put("route", planner.plan(prepared.resolution()).route().name());
                    record.set("intents", json.valueToTree(prepared.grounding().context().lastIntents()));
                    record.put("needs_clarification", prepared.resolution().needsClarification());
                    record.put("knowledge_available", prepared.grounding().knowledgeAvailable());
                    record.set("verified_services", json.valueToTree(prepared.grounding().services()));
                    record.set("verified_doctors", json.valueToTree(prepared.grounding().doctors()));
                    record.set("verified_appointment_cases", json.valueToTree(prepared.grounding().slots()));
                    record.put("generation_mode", !prepared.requiresGeneration() ? "IMMEDIATE"
                            : trace.providerTokens.get() > 0 ? "GEMINI_STREAM" : "EXTRACTIVE_FALLBACK");
                    for (var knowledge : prepared.grounding().knowledge()) {
                        contexts.add(knowledge.content());
                        ObjectNode item = evidence.addObject();
                        item.put("record_id", knowledge.source().recordId());
                        item.put("source_key", knowledge.source().sourceKey());
                        item.put("title", knowledge.source().title());
                        item.put("score", knowledge.score());
                    }
                    if (prepared.prompt() != null) {
                        record.put("gateway_invoked", trace.userPrompt != null);
                        record.put("system_prompt_sha256", sha256(prepared.prompt().systemPrompt().getBytes(StandardCharsets.UTF_8)));
                        record.put("user_prompt", prepared.prompt().userPrompt());
                        boolean promptMatches = trace.userPrompt == null || (
                                prepared.prompt().userPrompt().equals(trace.userPrompt)
                                        && prepared.prompt().systemPrompt().equals(trace.systemPrompt));
                        record.put("captured_gateway_prompt_matches", promptMatches);
                        if (!promptMatches) throw new IllegalStateException("Captured gateway prompt differs from prepared prompt");
                    }
                } else {
                    record.put("route", "PREPARATION_FAILED");
                    record.put("generation_mode", "NONE");
                }
                record.put("benchmark_sha256", benchmarkHash);
                record.put("corpus_signature", corpusSignature);
                Files.writeString(samplesPath, json.writeValueAsString(record) + "\n", StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                ACTIVE.set(null);
                System.out.printf("EVAL %s %s route=%s contexts=%d mode=%s latencyMs=%d%n", id,
                        record.path("status").asText(), record.path("route").asText(), contexts.size(),
                        record.path("generation_mode").asText(), record.path("latency_ms").asLong());
                Thread.sleep(caseDelayMs);
            }
        }
    }

    private static long elapsed(long started) {
        return Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String sourceHash(Path root) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                digest.update(root.relativize(path).toString().getBytes(StandardCharsets.UTF_8));
                digest.update(Files.readAllBytes(path));
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
