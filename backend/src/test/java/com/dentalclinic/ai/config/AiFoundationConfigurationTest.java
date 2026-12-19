package com.dentalclinic.ai.config;

import com.dentalclinic.ai.embedding.EmbeddingGateway;
import com.dentalclinic.ai.gateway.AiChatGateway;
import com.dentalclinic.ai.gateway.AiStreamingChatGateway;
import com.google.genai.Client;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class AiFoundationConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(AiConfiguration.class);

    @Test
    void shouldKeepAiBeansDisabledByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ChatModel.class);
            assertThat(context).doesNotHaveBean(AiChatGateway.class);
            assertThat(context).doesNotHaveBean(AiStreamingChatGateway.class);
            assertThat(context).doesNotHaveBean(EmbeddingGateway.class);
            assertThat(context).doesNotHaveBean(Client.class);
        });
    }

    @Test
    void shouldCreateGeminiFoundationWhenEnabled() {
        contextRunner
                .withPropertyValues(validProperties())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ChatModel.class);
                    assertThat(context).hasSingleBean(AiChatGateway.class);
                    assertThat(context).hasSingleBean(AiStreamingChatGateway.class);
                    assertThat(context).hasSingleBean(EmbeddingGateway.class);
                    assertThat(context).hasSingleBean(Client.class);
                });
    }

    @Test
    void shouldSendRequestsToConfiguredBaseUrlWithConfiguredKey() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> requestPath = new AtomicReference<>();
        AtomicReference<String> apiKey = new AtomicReference<>();
        server.createContext("/", exchange -> {
            requestPath.set(exchange.getRequestURI().getPath());
            apiKey.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            exchange.getRequestBody().readAllBytes();
            byte[] response = "{\"embeddings\":[{\"values\":[1.0]}]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (var output = exchange.getResponseBody()) {
                output.write(response);
            }
        });
        server.start();
        try {
            contextRunner
                    .withPropertyValues(validProperties())
                    .withPropertyValues("app.ai.base-url=http://127.0.0.1:" + server.getAddress().getPort())
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        context.getBean(Client.class).models.embedContent(
                                "gemini-embedding-2", List.of("test"), null);
                        assertThat(requestPath.get()).isEqualTo("/v1beta/models/gemini-embedding-2:batchEmbedContents");
                        assertThat(apiKey.get()).isEqualTo("test-only-key");
                    });
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "invalid-url", "https://[", "ftp://example.com", "https://user:password@example.com",
            "https://example.com?key=secret", "https://example.com#fragment"
    })
    void shouldRejectInvalidBaseUrl(String baseUrl) {
        contextRunner
                .withPropertyValues(validProperties())
                .withPropertyValues("app.ai.base-url=" + baseUrl)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseMessage("GEMINI_BASE_URL must be an absolute HTTP or HTTPS URL");
                });
    }

    @Test
    void shouldFailFastWithoutApiKeyWhenEnabled() {
        contextRunner
                .withPropertyValues(validProperties())
                .withPropertyValues("app.ai.api-key=")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasRootCauseMessage("GEMINI_API_KEY is required when AI_ENABLED=true");
                });
    }

    @Test
    void shouldRejectEmbeddingDimensionThatDoesNotMatchVectorStore() {
        contextRunner
                .withPropertyValues(validProperties())
                .withPropertyValues("app.ai.embedding-dimension=3072")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasRootCauseMessage("GEMINI_EMBEDDING_DIMENSION must be 768");
                });
    }

    @Test
    void shouldUseThinkingLevelInsteadOfNumericBudgetWhenConfigured() {
        contextRunner
                .withPropertyValues(validProperties())
                .withPropertyValues("app.ai.chat-model=gemini-3.5-flash-lite", "app.ai.thinking-level=MINIMAL")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var options = (org.springframework.ai.google.genai.GoogleGenAiChatOptions)
                            context.getBean(ChatModel.class).getDefaultOptions();
                    assertThat(options.getThinkingLevel().name()).isEqualTo("MINIMAL");
                    assertThat(options.getThinkingBudget()).isNull();
                });
    }

    @Test
    void shouldRejectThinkingBudgetThatConsumesEntireOutputBudget() {
        contextRunner
                .withPropertyValues(validProperties())
                .withPropertyValues("app.ai.thinking-budget=1024")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasRootCauseMessage(
                                    "GEMINI_THINKING_BUDGET must be non-negative and less than "
                                            + "GEMINI_MAX_OUTPUT_TOKENS"
                            );
                });
    }

    private static String[] validProperties() {
        return new String[]{
                "app.ai.enabled=true",
                "app.ai.api-key=test-only-key",
                "app.ai.chat-model=gemini-3.5-flash",
                "app.ai.embedding-model=gemini-embedding-2",
                "app.ai.embedding-dimension=768",
                "app.ai.temperature=0.2",
                "app.ai.max-output-tokens=1024",
                "app.ai.thinking-budget=256",
                "app.ai.request-timeout=60s",
                "app.ai.retry.max-attempts=2",
                "app.ai.retry.initial-delay=500ms",
                "app.ai.retry.max-delay=4s"
        };
    }
}
