package com.dentalclinic.ai.gateway;

import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.time.Duration;

public class SpringAiChatGateway implements AiChatGateway {

    private final AiStreamingChatGateway streamingChatGateway;
    private final Duration requestTimeout;

    public SpringAiChatGateway(AiStreamingChatGateway streamingChatGateway, Duration requestTimeout) {
        Assert.notNull(streamingChatGateway, "Streaming chat gateway must not be null");
        Assert.isTrue(requestTimeout != null && requestTimeout.isPositive(), "Request timeout must be positive");
        this.streamingChatGateway = streamingChatGateway;
        this.requestTimeout = requestTimeout;
    }

    @Override
    public String generate(String systemPrompt, String userPrompt) {
        Assert.hasText(systemPrompt, "System prompt must not be blank");
        Assert.hasText(userPrompt, "User prompt must not be blank");

        // Keep the synchronous contract while using the same provider transport as the chatbot.
        String content = streamingChatGateway.stream(systemPrompt, userPrompt)
                .collect(StringBuilder::new, StringBuilder::append)
                .map(StringBuilder::toString)
                .block(requestTimeout);
        if (!StringUtils.hasText(content)) {
            throw new IllegalStateException("Chat model returned an empty response");
        }
        return content.trim();
    }
}
