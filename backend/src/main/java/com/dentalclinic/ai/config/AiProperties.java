package com.dentalclinic.ai.config;

import org.springframework.ai.google.genai.common.GoogleGenAiThinkingLevel;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.ai")
public record AiProperties(
        boolean enabled,
        String apiKey,
        String baseUrl,
        String chatModel,
        String embeddingModel,
        int embeddingDimension,
        double temperature,
        int maxOutputTokens,
        int thinkingBudget,
        GoogleGenAiThinkingLevel thinkingLevel,
        Duration requestTimeout,
        RetryProperties retry
) {

    public record RetryProperties(
            int maxAttempts,
            Duration initialDelay,
            Duration maxDelay
    ) {
    }
}
