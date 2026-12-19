package com.dentalclinic.ai.gateway;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SpringAiChatGatewayTest {

    private final GoogleGenAiChatModel chatModel = mock(GoogleGenAiChatModel.class);
    private final AiStreamingChatGateway streamingGateway = new SpringAiStreamingChatGateway(chatModel);
    private final SpringAiChatGateway gateway = new SpringAiChatGateway(streamingGateway, Duration.ofSeconds(1));

    @Test
    void shouldSendSeparateSystemAndUserMessagesToChatModel() {
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(
                response("  Chào "), response("bạn  ")
        ));

        String response = gateway.generate("Chỉ dẫn an toàn", "Xin chào");

        assertThat(response).isEqualTo("Chào bạn");
        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).stream(promptCaptor.capture());
        verify(chatModel, never()).call(any(Prompt.class));
        assertThat(promptCaptor.getValue().getInstructions())
                .extracting(message -> message.getMessageType())
                .containsExactly(MessageType.SYSTEM, MessageType.USER);
        assertThat(promptCaptor.getValue().getSystemMessage().getText())
                .isEqualTo("Chỉ dẫn an toàn");
        assertThat(promptCaptor.getValue().getUserMessage().getText())
                .isEqualTo("Xin chào");
    }

    @Test
    void shouldRejectBlankUserPrompt() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> gateway.generate("Chỉ dẫn", "  "))
                .withMessage("User prompt must not be blank");
    }

    @Test
    void shouldRejectBlankSystemPrompt() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> gateway.generate("  ", "Xin chào"))
                .withMessage("System prompt must not be blank");
    }

    @Test
    void shouldRejectResponseTruncatedByOutputTokenLimit() {
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(
                response("Nội dung đầu"),
                new ChatResponse(List.of(new Generation(
                        new AssistantMessage("Nội dung chưa hoàn tất"),
                        ChatGenerationMetadata.builder().finishReason("MAX_TOKENS").build()
                )))
        ));

        assertThatThrownBy(() -> gateway.generate("Chỉ dẫn", "Câu hỏi"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Chat model response exceeded the output token limit");
    }

    @Test
    void shouldRejectEmptyResponse() {
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.empty());

        assertThatThrownBy(() -> gateway.generate("Chỉ dẫn", "Câu hỏi"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Chat model returned an empty response");
    }

    @Test
    void shouldPropagateProviderFailureWithoutReturningPartialContent() {
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.concat(
                Flux.just(response("Chưa hoàn tất")),
                Flux.error(new IllegalStateException("Provider connection failed"))
        ));

        assertThatThrownBy(() -> gateway.generate("Chỉ dẫn", "Câu hỏi"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Provider connection failed");
    }

    @Test
    void shouldCancelProviderStreamWhenRequestTimesOut() {
        AtomicBoolean cancelled = new AtomicBoolean();
        when(chatModel.stream(any(Prompt.class))).thenReturn(
                Flux.<ChatResponse>never().doOnCancel(() -> cancelled.set(true))
        );
        SpringAiChatGateway shortTimeoutGateway = new SpringAiChatGateway(streamingGateway, Duration.ofMillis(50));

        assertThatThrownBy(() -> shortTimeoutGateway.generate("Chỉ dẫn", "Câu hỏi"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Timeout on blocking read");
        assertThat(cancelled).isTrue();
    }

    @Test
    void shouldCancelProviderStreamWhenCallerIsInterrupted() throws Exception {
        CountDownLatch subscribed = new CountDownLatch(1);
        CountDownLatch cancelled = new CountDownLatch(1);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.<ChatResponse>never()
                .doOnSubscribe(subscription -> subscribed.countDown())
                .doOnCancel(cancelled::countDown));
        SpringAiChatGateway interruptibleGateway = new SpringAiChatGateway(streamingGateway, Duration.ofSeconds(10));

        try (var executor = Executors.newSingleThreadExecutor()) {
            var future = executor.submit(() -> interruptibleGateway.generate("Chỉ dẫn", "Câu hỏi"));
            assertThat(subscribed.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(future.cancel(true)).isTrue();
            assertThat(cancelled.await(1, TimeUnit.SECONDS)).isTrue();
        }
    }

    private ChatResponse response(String content) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
    }
}
