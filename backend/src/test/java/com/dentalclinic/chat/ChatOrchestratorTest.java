package com.dentalclinic.chat;

import com.dentalclinic.ai.conversation.mapper.ChatSemanticContextMapper;
import com.dentalclinic.ai.conversation.model.ChatContextResolution;
import com.dentalclinic.ai.conversation.model.ChatEntities;
import com.dentalclinic.ai.conversation.model.ChatEntityReference;
import com.dentalclinic.ai.conversation.model.ChatFollowUpType;
import com.dentalclinic.ai.conversation.model.ChatIntent;
import com.dentalclinic.ai.conversation.model.ChatSemanticContext;
import com.dentalclinic.ai.conversation.model.ChatSessionPreference;
import com.dentalclinic.ai.conversation.model.ChatUnderstanding;
import com.dentalclinic.ai.conversation.model.ClarificationField;
import com.dentalclinic.ai.conversation.service.ChatContextResolver;
import com.dentalclinic.ai.conversation.service.ConversationUnderstandingService;
import com.dentalclinic.ai.gateway.AiChatGateway;
import com.dentalclinic.ai.gateway.AiCallExecutor;
import com.dentalclinic.ai.knowledge.model.KnowledgeRetrievalResult;
import com.dentalclinic.ai.knowledge.model.KnowledgeSourceTrace;
import com.dentalclinic.ai.orchestration.model.ChatGroundingResult;
import com.dentalclinic.ai.orchestration.model.ChatPrompt;
import com.dentalclinic.ai.orchestration.service.ChatGroundingService;
import com.dentalclinic.ai.orchestration.service.ChatPromptBuilder;
import com.dentalclinic.ai.orchestration.service.ChatQueryPlanner;
import com.dentalclinic.ai.orchestration.service.ChatResponseValidator;
import com.dentalclinic.ai.orchestration.service.DatabaseChatResponseService;
import com.dentalclinic.ai.slot.model.ChatSlotSuggestion;
import com.dentalclinic.chat.dto.ChatMessageResponse;
import com.dentalclinic.chat.dto.SendChatMessageRequest;
import com.dentalclinic.chat.entity.ChatSender;
import com.dentalclinic.chat.model.ChatTurnStart;
import com.dentalclinic.chat.service.ChatOrchestrator;
import com.dentalclinic.chat.service.ChatPersistenceService;
import com.dentalclinic.common.constant.ErrorCode;
import com.dentalclinic.common.exception.BusinessException;
import com.dentalclinic.service.dto.DentalServiceResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.google.genai.errors.ClientException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InterruptedIOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ChatOrchestratorTest {

    private static final Instant NOW = Instant.parse("2026-10-29T03:00:00Z");

    private final ChatPersistenceService persistenceService = mock(ChatPersistenceService.class);
    private final ConversationUnderstandingService understandingService =
            mock(ConversationUnderstandingService.class);
    private final ChatContextResolver contextResolver = mock(ChatContextResolver.class);
    private final ChatGroundingService groundingService = mock(ChatGroundingService.class);
    private final ChatPromptBuilder promptBuilder = mock(ChatPromptBuilder.class);
    private final AiChatGateway gateway = mock(AiChatGateway.class);
    private final ChatSemanticContextMapper contextMapper = new ChatSemanticContextMapper();
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @ParameterizedTest
    @ValueSource(strings = {"xin chào", "Xin chào!", "xin chao"})
    void shouldReplyToStandaloneGreetingAndKeepPreviousContext(String greeting) {
        UUID userId = UUID.randomUUID();
        var previous = new ChatSemanticContext(
                List.of(ChatIntent.SYMPTOM_CONSULTATION), List.of("đau răng"), null, null, null, null, null
        );
        JsonNode previousContext = contextMapper.toJson(previous);
        String reply = "Xin chào! Bạn muốn hỏi về triệu chứng răng miệng, dịch vụ hay lịch khám ạ?";
        when(persistenceService.startTurn(userId, greeting)).thenReturn(new ChatTurnStart(
                message(ChatSender.USER, greeting), previousContext
        ));
        when(persistenceService.completeTurn(eq(userId), eq(reply), any(), eq(previousContext)))
                .thenReturn(message(ChatSender.ASSISTANT, reply));

        var response = orchestrator(Optional.of(gateway)).sendMessage(userId, new SendChatMessageRequest(greeting));

        assertThat(response.answer()).isEqualTo(reply);
        assertThat(response.intents()).isEmpty();
        verify(persistenceService).completeTurn(eq(userId), eq(reply), any(), eq(previousContext));
        verifyNoInteractions(understandingService, groundingService, gateway);
    }

    @Test
    void shouldProcessQuestionThatStartsWithGreeting() {
        UUID userId = UUID.randomUUID();
        String question = "Xin chào, khám răng tổng quát giá bao nhiêu?";
        when(understandingService.analyze(question, ChatSemanticContext.empty()))
                .thenThrow(new IllegalStateException("Classification was reached"));

        assertThatThrownBy(() -> orchestrator(Optional.of(gateway)).prepareTurn(userId, new SendChatMessageRequest(question)))
                .hasMessage("Classification was reached");
        verify(persistenceService, never()).startTurn(any(), any());
    }

    @Test
    void shouldReturnVerifiedDoctorAvailabilityWithoutCallingAnswerModel() {
        UUID userId = UUID.randomUUID();
        UUID doctorId = UUID.randomUUID();
        LocalDate date = LocalDate.of(2026, 11, 19);
        String message = "Bác sĩ Demo ngày mai có trống ca không?";
        ChatSemanticContext previous = ChatSemanticContext.empty();
        ChatSemanticContext context = new ChatSemanticContext(
                List.of(ChatIntent.DOCTOR_AVAILABLE_SLOTS),
                List.of(),
                new ChatEntityReference(doctorId, "Bác sĩ Demo"),
                null,
                com.dentalclinic.ai.conversation.model.ChatDateRange.single(date),
                null,
                null
        );
        ChatUnderstanding understanding = new ChatUnderstanding(
                context.lastIntents(),
                ChatEntities.empty(),
                ChatFollowUpType.NONE
        );
        ChatContextResolution resolution = new ChatContextResolution(
                context,
                false,
                List.of(),
                null,
                ChatFollowUpType.NONE
        );
        ChatSlotSuggestion morning = slot(
                doctorId,
                date,
                ChatSessionPreference.MORNING,
                1,
                LocalTime.of(8, 0),
                LocalTime.of(8, 0)
        );
        ChatSlotSuggestion afternoon = slot(
                doctorId,
                date,
                ChatSessionPreference.AFTERNOON,
                2,
                LocalTime.of(14, 0),
                LocalTime.of(15, 30)
        );
        ChatGroundingResult grounding = new ChatGroundingResult(
                context,
                false,
                true,
                List.of(),
                List.of(),
                List.of(),
                List.of(afternoon, morning)
        );
        String answer = """
                Bác sĩ Demo còn các ca trống ngày 19/11/2026:
                - Buổi sáng, Ca 1 — dự kiến 08:00
                - Buổi chiều, Ca 2 — dự kiến 15:30""";

        when(persistenceService.startTurn(userId, message)).thenReturn(new ChatTurnStart(
                message(ChatSender.USER, message),
                contextMapper.toJson(previous)
        ));
        when(understandingService.analyze(message, previous)).thenReturn(understanding);
        when(contextResolver.resolve(previous, understanding)).thenReturn(resolution);
        when(groundingService.resolve(message, resolution)).thenReturn(grounding);
        when(persistenceService.completeTurn(
                eq(userId),
                eq(answer),
                any(JsonNode.class),
                any(JsonNode.class)
        )).thenReturn(message(ChatSender.ASSISTANT, answer));

        var response = orchestrator(Optional.of(gateway)).sendMessage(
                userId,
                new SendChatMessageRequest(message)
        );

        assertThat(response.answer()).isEqualTo(answer);
        assertThat(response.suggestedSlots()).containsExactly(afternoon, morning);
        verify(promptBuilder, never()).build(any(), any());
        verify(gateway, never()).generate(any(), any());
    }

    @Test
    void shouldOrchestrateUnderstandingGroundingGeminiValidationAndPersistence() {
        UUID userId = UUID.randomUUID();
        String message = "Tôi đau răng, chiều mai bác sĩ nào còn lịch?";
        ChatMessageResponse userMessage = message(ChatSender.USER, message);
        ChatMessageResponse assistantMessage = message(
                ChatSender.ASSISTANT,
                "Tôi đã tìm thấy các gợi ý phù hợp bên dưới."
        );
        ChatSemanticContext previous = ChatSemanticContext.empty();
        ChatSemanticContext resolved = new ChatSemanticContext(
                List.of(
                        ChatIntent.SYMPTOM_CONSULTATION,
                        ChatIntent.DOCTOR_RECOMMENDATION,
                        ChatIntent.AVAILABLE_SLOTS
                ),
                List.of("đau răng"),
                null,
                null,
                null,
                null,
                null
        );
        ChatUnderstanding understanding = new ChatUnderstanding(
                resolved.lastIntents(),
                ChatEntities.empty(),
                ChatFollowUpType.NONE
        );
        ChatContextResolution resolution = new ChatContextResolution(
                resolved,
                false,
                List.of(),
                null,
                ChatFollowUpType.NONE
        );
        ChatGroundingResult grounding = ChatGroundingResult.empty(resolved);

        when(persistenceService.startTurn(userId, message)).thenReturn(new ChatTurnStart(
                userMessage,
                contextMapper.toJson(previous)
        ));
        when(understandingService.analyze(message, previous)).thenReturn(understanding);
        when(contextResolver.resolve(previous, understanding)).thenReturn(resolution);
        when(groundingService.resolve(message, resolution)).thenReturn(grounding);
        when(promptBuilder.build(message, grounding)).thenReturn(new ChatPrompt(
                "System prompt an toàn",
                "Dữ liệu đã được xác minh"
        ));
        when(gateway.generate("System prompt an toàn", "Dữ liệu đã được xác minh"))
                .thenReturn("  " + assistantMessage.content() + "  ");
        when(persistenceService.completeTurn(
                eq(userId),
                eq(assistantMessage.content()),
                any(JsonNode.class),
                any(JsonNode.class)
        )).thenReturn(assistantMessage);

        var response = orchestrator(Optional.of(gateway)).sendMessage(
                userId,
                new SendChatMessageRequest(message)
        );

        assertThat(response.userMessageId()).isEqualTo(userMessage.id());
        assertThat(response.messageId()).isEqualTo(assistantMessage.id());
        assertThat(response.answer()).isEqualTo(assistantMessage.content());
        assertThat(response.intents()).containsExactlyElementsOf(resolved.lastIntents());
        assertThat(response.needsClarification()).isFalse();
        verify(persistenceService).completeTurn(
                eq(userId),
                eq(assistantMessage.content()),
                any(JsonNode.class),
                any(JsonNode.class)
        );
    }

    @Test
    void shouldPersistClarificationWithoutCallingGroundingOrAnswerModel() {
        UUID userId = UUID.randomUUID();
        String message = "Chiều thì còn không?";
        ChatMessageResponse userMessage = message(ChatSender.USER, message);
        String question = "Bạn vui lòng cho biết dịch vụ hoặc bác sĩ bạn muốn tìm lịch.";
        ChatMessageResponse assistantMessage = message(ChatSender.ASSISTANT, question);
        ChatSemanticContext previous = ChatSemanticContext.empty();
        ChatUnderstanding understanding = new ChatUnderstanding(
                List.of(ChatIntent.AVAILABLE_SLOTS),
                ChatEntities.empty(),
                ChatFollowUpType.TEMPORAL_REFINEMENT
        );
        ChatContextResolution resolution = new ChatContextResolution(
                new ChatSemanticContext(
                        List.of(ChatIntent.AVAILABLE_SLOTS),
                        List.of(),
                        null,
                        null,
                        null,
                        null,
                        null
                ),
                true,
                List.of(ClarificationField.SERVICE_OR_DOCTOR),
                question,
                ChatFollowUpType.TEMPORAL_REFINEMENT
        );

        when(persistenceService.startTurn(userId, message)).thenReturn(new ChatTurnStart(
                userMessage,
                JsonNodeFactory.instance.objectNode()
        ));
        when(understandingService.analyze(message, previous)).thenReturn(understanding);
        when(contextResolver.resolve(previous, understanding)).thenReturn(resolution);
        when(persistenceService.completeTurn(
                eq(userId),
                eq(question),
                any(JsonNode.class),
                any(JsonNode.class)
        )).thenReturn(assistantMessage);

        var response = orchestrator(Optional.of(gateway)).sendMessage(
                userId,
                new SendChatMessageRequest(message)
        );

        assertThat(response.needsClarification()).isTrue();
        assertThat(response.answer()).isEqualTo(question);
        verify(groundingService, never()).resolve(any(), any());
        verify(gateway, never()).generate(any(), any());
    }

    @Test
    void shouldUseInsufficientKnowledgeFallbackWithoutCallingModel() {
        UUID userId = UUID.randomUUID();
        String message = "Tình trạng nha khoa này có nguy hiểm không?";
        ChatMessageResponse userMessage = message(ChatSender.USER, message);
        String safeFallback = "Kho kiến thức hiện chưa có đủ dữ liệu đáng tin cậy để trả lời "
                + "nội dung này. Bạn nên đến phòng khám để được bác sĩ đánh giá trực tiếp.";
        ChatMessageResponse assistantMessage = message(ChatSender.ASSISTANT, safeFallback);
        ChatSemanticContext context = new ChatSemanticContext(
                List.of(ChatIntent.SYMPTOM_CONSULTATION),
                List.of("triệu chứng chưa xác định"),
                null,
                null,
                null,
                null,
                null
        );
        ChatUnderstanding understanding = new ChatUnderstanding(
                context.lastIntents(),
                ChatEntities.empty(),
                ChatFollowUpType.NONE
        );
        ChatContextResolution resolution = new ChatContextResolution(
                context,
                false,
                List.of(),
                null,
                ChatFollowUpType.NONE
        );
        ChatGroundingResult noKnowledge = new ChatGroundingResult(
                context,
                true,
                false,
                List.of(),
                List.of(),
                List.of(),
                List.of()
        );

        when(persistenceService.startTurn(userId, message)).thenReturn(new ChatTurnStart(
                userMessage,
                contextMapper.toJson(ChatSemanticContext.empty())
        ));
        when(understandingService.analyze(message, ChatSemanticContext.empty()))
                .thenReturn(understanding);
        when(contextResolver.resolve(ChatSemanticContext.empty(), understanding))
                .thenReturn(resolution);
        when(groundingService.resolve(message, resolution)).thenReturn(noKnowledge);
        when(persistenceService.completeTurn(
                eq(userId),
                eq(safeFallback),
                any(JsonNode.class),
                any(JsonNode.class)
        )).thenReturn(assistantMessage);

        var response = orchestrator(Optional.of(gateway)).sendMessage(
                userId,
                new SendChatMessageRequest(message)
        );

        assertThat(response.answer()).isEqualTo(safeFallback);
        assertThat(response.sources()).isEmpty();
        assertThat(response.suggestedServices()).isEmpty();
        assertThat(response.suggestedDoctors()).isEmpty();
        assertThat(response.suggestedSlots()).isEmpty();
        verify(promptBuilder, never()).build(any(), any());
        verify(gateway, never()).generate(any(), any());
    }

    @Test
    void shouldKeepVerifiedPriceWhenMixedQuestionCannotReachKnowledgeBase() {
        UUID userId = UUID.randomUUID();
        String message = "Tôi bị đau răng, khám răng tổng quát giá bao nhiêu?";
        DentalServiceResponse examination = dentalService("Khám răng tổng quát");
        ChatSemanticContext context = new ChatSemanticContext(
                List.of(ChatIntent.SERVICE_CATALOG, ChatIntent.SYMPTOM_CONSULTATION),
                List.of("đau răng"),
                null,
                new ChatEntityReference(examination.id(), examination.name()),
                null,
                null,
                null
        );
        ChatUnderstanding understanding = new ChatUnderstanding(
                context.lastIntents(),
                ChatEntities.empty(),
                ChatFollowUpType.NONE
        );
        ChatContextResolution resolution = new ChatContextResolution(
                context,
                false,
                List.of(),
                null,
                ChatFollowUpType.NONE
        );
        ChatGroundingResult noKnowledge = new ChatGroundingResult(
                context,
                true,
                false,
                List.of(),
                List.of(examination),
                List.of(),
                List.of()
        );
        String answer = "Dịch vụ Khám răng tổng quát hiện có giá 200.000 đ. "
                + "Kho kiến thức hiện chưa có đủ dữ liệu đáng tin cậy để trả lời nội dung này. "
                + "Bạn nên đến phòng khám để được bác sĩ đánh giá trực tiếp.";

        when(persistenceService.startTurn(userId, message)).thenReturn(new ChatTurnStart(
                message(ChatSender.USER, message),
                contextMapper.toJson(ChatSemanticContext.empty())
        ));
        when(understandingService.analyze(message, ChatSemanticContext.empty()))
                .thenReturn(understanding);
        when(contextResolver.resolve(ChatSemanticContext.empty(), understanding))
                .thenReturn(resolution);
        when(groundingService.resolve(message, resolution)).thenReturn(noKnowledge);
        when(persistenceService.completeTurn(
                eq(userId),
                eq(answer),
                any(JsonNode.class),
                any(JsonNode.class)
        )).thenReturn(message(ChatSender.ASSISTANT, answer));

        var response = orchestrator(Optional.of(gateway)).sendMessage(
                userId,
                new SendChatMessageRequest(message)
        );

        assertThat(response.answer()).isEqualTo(answer);
        assertThat(response.suggestedServices()).containsExactly(examination);
        verify(promptBuilder, never()).build(any(), any());
        verify(gateway, never()).generate(any(), any());
    }

    @Test
    void shouldReturnVerifiedServiceCatalogWithoutCallingAnswerModel() {
        UUID userId = UUID.randomUUID();
        String message = "Hiện tại nha khoa có những dịch vụ nào?";
        ChatSemanticContext previous = ChatSemanticContext.empty();
        ChatSemanticContext context = new ChatSemanticContext(
                List.of(ChatIntent.SERVICE_CATALOG),
                List.of(),
                null,
                null,
                null,
                null,
                null
        );
        ChatUnderstanding understanding = new ChatUnderstanding(
                context.lastIntents(),
                ChatEntities.empty(),
                ChatFollowUpType.NONE
        );
        ChatContextResolution resolution = new ChatContextResolution(
                context,
                false,
                List.of(),
                null,
                ChatFollowUpType.NONE
        );
        DentalServiceResponse cleaning = dentalService("Cạo vôi răng");
        DentalServiceResponse generalExamination = dentalService("Khám răng tổng quát");
        ChatGroundingResult grounding = new ChatGroundingResult(
                context,
                false,
                true,
                List.of(),
                List.of(cleaning, generalExamination),
                List.of(),
                List.of()
        );
        String answer = """
                Hiện tại Nha Khoa An Tâm có các dịch vụ đang hoạt động:
                - Cạo vôi răng
                - Khám răng tổng quát
                Bạn có thể xem thông tin và mức giá ở các thẻ dịch vụ bên dưới.""";
        ChatMessageResponse assistantMessage = message(ChatSender.ASSISTANT, answer);

        when(persistenceService.startTurn(userId, message)).thenReturn(new ChatTurnStart(
                message(ChatSender.USER, message),
                contextMapper.toJson(previous)
        ));
        when(understandingService.analyze(message, previous)).thenReturn(understanding);
        when(contextResolver.resolve(previous, understanding)).thenReturn(resolution);
        when(groundingService.resolve(message, resolution)).thenReturn(grounding);
        when(persistenceService.completeTurn(
                eq(userId),
                eq(answer),
                any(JsonNode.class),
                any(JsonNode.class)
        )).thenReturn(assistantMessage);

        var response = orchestrator(Optional.of(gateway)).sendMessage(
                userId,
                new SendChatMessageRequest(message)
        );

        assertThat(response.answer()).isEqualTo(answer);
        assertThat(response.suggestedServices()).containsExactly(cleaning, generalExamination);
        verify(promptBuilder, never()).build(any(), any());
        verify(gateway, never()).generate(any(), any());
    }

    @Test
    void shouldReturnVerifiedServicePriceWhenAiIsDisabled() {
        UUID userId = UUID.randomUUID();
        String message = "Dịch vụ khám răng tổng quát giá bao nhiêu?";
        DentalServiceResponse dentalService = dentalService("Khám răng tổng quát");
        ChatSemanticContext previous = ChatSemanticContext.empty();
        ChatSemanticContext context = new ChatSemanticContext(
                List.of(ChatIntent.SERVICE_CATALOG),
                List.of(),
                null,
                new ChatEntityReference(
                        dentalService.id(),
                        dentalService.name()
                ),
                null,
                null,
                null
        );
        ChatUnderstanding understanding = new ChatUnderstanding(
                context.lastIntents(),
                ChatEntities.empty(),
                ChatFollowUpType.NONE
        );
        ChatContextResolution resolution = new ChatContextResolution(
                context,
                false,
                List.of(),
                null,
                ChatFollowUpType.NONE
        );
        ChatGroundingResult grounding = new ChatGroundingResult(
                context,
                false,
                true,
                List.of(),
                List.of(dentalService),
                List.of(),
                List.of()
        );
        String answer = "Dịch vụ Khám răng tổng quát hiện có giá 200.000 đ.";
        ChatMessageResponse assistantMessage = message(ChatSender.ASSISTANT, answer);
        when(understandingService.analyze(message, previous)).thenReturn(understanding);
        when(contextResolver.resolve(previous, understanding)).thenReturn(resolution);
        when(groundingService.resolve(message, resolution)).thenReturn(grounding);
        when(persistenceService.startTurn(userId, message)).thenReturn(new ChatTurnStart(
                message(ChatSender.USER, message),
                contextMapper.toJson(previous)
        ));
        when(persistenceService.completeTurn(
                eq(userId),
                eq(answer),
                any(JsonNode.class),
                any(JsonNode.class)
        )).thenReturn(assistantMessage);

        var response = orchestrator(Optional.empty()).sendMessage(
                userId,
                new SendChatMessageRequest(message)
        );

        assertThat(response.answer()).isEqualTo(answer);
        assertThat(response.suggestedServices()).containsExactly(dentalService);
        verify(promptBuilder, never()).build(any(), any());
        verify(gateway, never()).generate(any(), any());
    }

    @Test
    void shouldKeepVerifiedPriceWhenMixedQuestionGenerationFails() {
        UUID userId = UUID.randomUUID();
        String message = "Tôi bị đau răng, khám răng tổng quát giá bao nhiêu?";
        DentalServiceResponse dentalService = dentalService("Khám răng tổng quát");
        ChatSemanticContext previous = ChatSemanticContext.empty();
        ChatSemanticContext context = new ChatSemanticContext(
                List.of(ChatIntent.SERVICE_CATALOG, ChatIntent.SYMPTOM_CONSULTATION),
                List.of("đau răng"),
                null,
                new ChatEntityReference(dentalService.id(), dentalService.name()),
                null,
                null,
                null
        );
        ChatUnderstanding understanding = new ChatUnderstanding(
                context.lastIntents(),
                new ChatEntities(
                        List.of("đau răng"),
                        null,
                        null,
                        dentalService.name(),
                        dentalService.id(),
                        null,
                        null,
                        null,
                        null,
                        null
                ),
                ChatFollowUpType.NONE
        );
        ChatContextResolution resolution = new ChatContextResolution(
                context,
                false,
                List.of(),
                null,
                ChatFollowUpType.NONE
        );
        KnowledgeRetrievalResult evidence = mock(KnowledgeRetrievalResult.class);
        when(evidence.content()).thenReturn(
                "Đau răng có thể liên quan đến nhiều nguyên nhân và cần được nha sĩ kiểm tra."
        );
        ChatGroundingResult grounding = new ChatGroundingResult(
                context,
                true,
                true,
                List.of(evidence),
                List.of(dentalService),
                List.of(),
                List.of()
        );
        String fallback = """
                Dịch vụ Khám răng tổng quát hiện có giá 200.000 đ.

                Thông tin tham khảo từ kho kiến thức nha khoa:
                Đau răng có thể liên quan đến nhiều nguyên nhân và cần được nha sĩ kiểm tra.
                Bạn nên đến phòng khám để được bác sĩ kiểm tra trực tiếp.""";
        ChatMessageResponse assistantMessage = message(ChatSender.ASSISTANT, fallback);
        when(understandingService.analyze(message, previous)).thenReturn(understanding);
        when(contextResolver.resolve(previous, understanding)).thenReturn(resolution);
        when(groundingService.resolve(message, resolution)).thenReturn(grounding);
        when(promptBuilder.build(message, grounding)).thenReturn(new ChatPrompt(
                "system",
                "grounded user prompt"
        ));
        when(gateway.generate("system", "grounded user prompt"))
                .thenThrow(new IllegalStateException("provider failed"));
        when(persistenceService.startTurn(userId, message)).thenReturn(new ChatTurnStart(
                message(ChatSender.USER, message),
                contextMapper.toJson(previous)
        ));
        when(persistenceService.completeTurn(
                eq(userId),
                eq(fallback),
                any(JsonNode.class),
                any(JsonNode.class)
        )).thenReturn(assistantMessage);

        var response = orchestrator(Optional.of(gateway)).sendMessage(
                userId,
                new SendChatMessageRequest(message)
        );

        assertThat(response.answer()).isEqualTo(fallback);
        assertThat(response.suggestedServices()).containsExactly(dentalService);
        verify(persistenceService).completeTurn(
                eq(userId),
                eq(fallback),
                any(JsonNode.class),
                any(JsonNode.class)
        );
        verify(persistenceService, never()).discardUserMessage(any(), any());
    }

    @Test
    void shouldReturnRetrievedKnowledgeAndSourcesWhenGeminiExceedsQuota() {
        UUID userId = UUID.randomUUID();
        String question = "Vì sao sâu răng xảy ra?";
        String excerpt = "Vi khuẩn trong mảng bám có thể tạo axit làm tổn thương men răng.";
        ChatSemanticContext previous = ChatSemanticContext.empty();
        ChatSemanticContext resolved = new ChatSemanticContext(
                List.of(ChatIntent.DENTAL_KNOWLEDGE), List.of(), null, null, null, null, null
        );
        ChatUnderstanding understanding = new ChatUnderstanding(
                resolved.lastIntents(), ChatEntities.empty(), ChatFollowUpType.NONE
        );
        ChatContextResolution resolution = new ChatContextResolution(
                resolved, false, List.of(), null, ChatFollowUpType.NONE
        );
        KnowledgeRetrievalResult evidence = mock(KnowledgeRetrievalResult.class);
        when(evidence.content()).thenReturn(excerpt);
        when(evidence.source()).thenReturn(new KnowledgeSourceTrace("test", "1", "decay", "Sâu răng", null));
        ChatGroundingResult grounding = new ChatGroundingResult(
                resolved, true, true, List.of(evidence), List.of(), List.of(), List.of()
        );
        when(understandingService.analyze(question, previous)).thenReturn(understanding);
        when(contextResolver.resolve(previous, understanding)).thenReturn(resolution);
        when(groundingService.resolve(question, resolution)).thenReturn(grounding);
        when(promptBuilder.build(question, grounding)).thenReturn(new ChatPrompt("system", "user"));
        when(gateway.generate("system", "user")).thenThrow(new ClientException(429, "RESOURCE_EXHAUSTED", "quota"));
        when(persistenceService.startTurn(userId, question)).thenReturn(new ChatTurnStart(
                message(ChatSender.USER, question), contextMapper.toJson(previous)
        ));
        when(persistenceService.completeTurn(eq(userId), any(), any(), any())).thenAnswer(invocation ->
                message(ChatSender.ASSISTANT, invocation.getArgument(1))
        );

        var response = orchestrator(Optional.of(gateway)).sendMessage(userId, new SendChatMessageRequest(question));

        assertThat(response.answer()).contains("Thông tin tham khảo", excerpt);
        assertThat(response.sources()).singleElement().satisfies(source -> assertThat(source.title()).isEqualTo("Sâu răng"));
        verify(persistenceService, never()).discardUserMessage(any(), any());
    }

    @Test
    void shouldDiscardUserMessageAndNotCompleteTurnWhenAnswerModelFails() {
        UUID userId = UUID.randomUUID();
        String message = "Dịch vụ nào phù hợp với nhu cầu của tôi?";
        ChatMessageResponse userMessage = message(ChatSender.USER, message);
        ChatSemanticContext previous = ChatSemanticContext.empty();
        ChatSemanticContext resolved = new ChatSemanticContext(
                List.of(ChatIntent.SERVICE_RECOMMENDATION),
                List.of(),
                null,
                null,
                null,
                null,
                null
        );
        ChatUnderstanding understanding = new ChatUnderstanding(
                resolved.lastIntents(),
                ChatEntities.empty(),
                ChatFollowUpType.NONE
        );
        ChatContextResolution resolution = new ChatContextResolution(
                resolved,
                false,
                List.of(),
                null,
                ChatFollowUpType.NONE
        );
        KnowledgeRetrievalResult evidence = mock(KnowledgeRetrievalResult.class);
        when(evidence.content()).thenReturn("Thông tin nha khoa đã được truy xuất.");
        ChatGroundingResult grounding = new ChatGroundingResult(
                resolved,
                true,
                true,
                List.of(evidence),
                List.of(),
                List.of(),
                List.of()
        );
        when(persistenceService.startTurn(userId, message)).thenReturn(new ChatTurnStart(
                userMessage,
                contextMapper.toJson(previous)
        ));
        when(understandingService.analyze(message, previous)).thenReturn(understanding);
        when(contextResolver.resolve(previous, understanding)).thenReturn(resolution);
        when(groundingService.resolve(message, resolution)).thenReturn(grounding);
        when(promptBuilder.build(message, grounding)).thenReturn(new ChatPrompt(
                "System prompt an toàn",
                "Dữ liệu đã được xác minh"
        ));
        when(gateway.generate(any(), any())).thenThrow(new IllegalStateException("provider failure"));

        assertThatThrownBy(() -> orchestrator(Optional.of(gateway)).sendMessage(
                userId,
                new SendChatMessageRequest(message)
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.AI_SERVICE_UNAVAILABLE)
        );

        verify(persistenceService, never()).completeTurn(any(), any(), any(), any());
        verify(persistenceService).discardUserMessage(
                eq(userId),
                eq(userMessage.id())
        );
    }

    @Test
    void shouldNotPersistUserMessageWhenUnderstandingFails() {
        UUID userId = UUID.randomUUID();
        String message = "Ngày mai còn lịch không?";
        when(understandingService.analyze(message, ChatSemanticContext.empty()))
                .thenThrow(new BusinessException(
                        ErrorCode.AI_SERVICE_UNAVAILABLE,
                        "hệ thống lỗi vui lòng thử lại sau"
                ));

        assertThatThrownBy(() -> orchestrator(Optional.of(gateway)).prepareTurn(
                userId,
                new SendChatMessageRequest(message)
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getMessage())
                        .isEqualTo("hệ thống lỗi vui lòng thử lại sau")
        );

        verify(persistenceService, never()).startTurn(any(), any());
    }

    @Test
    void shouldReturnFriendlyUnavailableErrorWhenAnswerModelTimesOut() {
        UUID userId = UUID.randomUUID();
        String message = "Tôi bị đau răng";
        ChatSemanticContext previous = ChatSemanticContext.empty();
        ChatSemanticContext resolved = new ChatSemanticContext(
                List.of(ChatIntent.SYMPTOM_CONSULTATION),
                List.of("đau răng"),
                null,
                null,
                null,
                null,
                null
        );
        ChatUnderstanding understanding = new ChatUnderstanding(
                resolved.lastIntents(),
                ChatEntities.empty(),
                ChatFollowUpType.NONE
        );
        ChatContextResolution resolution = new ChatContextResolution(
                resolved,
                false,
                List.of(),
                null,
                ChatFollowUpType.NONE
        );
        ChatGroundingResult grounding = ChatGroundingResult.empty(resolved);
        when(persistenceService.startTurn(userId, message)).thenReturn(new ChatTurnStart(
                message(ChatSender.USER, message),
                contextMapper.toJson(previous)
        ));
        when(understandingService.analyze(message, previous)).thenReturn(understanding);
        when(contextResolver.resolve(previous, understanding)).thenReturn(resolution);
        when(groundingService.resolve(message, resolution)).thenReturn(grounding);
        when(promptBuilder.build(message, grounding)).thenReturn(new ChatPrompt("system", "user"));
        when(gateway.generate("system", "user")).thenThrow(new IllegalStateException(
                "provider failure",
                new InterruptedIOException("timeout")
        ));

        assertThatThrownBy(() -> orchestrator(Optional.of(gateway)).sendMessage(
                userId,
                new SendChatMessageRequest(message)
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.AI_SERVICE_UNAVAILABLE);
            assertThat(exception.getMessage())
                    .isEqualTo("Trợ lý AI phản hồi quá lâu. Vui lòng thử lại.");
        });

        verify(persistenceService, never()).completeTurn(any(), any(), any(), any());
    }

    private ChatOrchestrator orchestrator(Optional<AiChatGateway> optionalGateway) {
        return new ChatOrchestrator(
                persistenceService,
                contextMapper,
                understandingService,
                contextResolver,
                groundingService,
                new DatabaseChatResponseService(new ChatQueryPlanner()),
                promptBuilder,
                new ChatResponseValidator(),
                optionalGateway,
                aiCallExecutor(),
                objectMapper
        );
    }

    private AiCallExecutor aiCallExecutor() {
        return new AiCallExecutor(
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                100,
                Duration.ofSeconds(1)
        );
    }

    private ChatMessageResponse message(ChatSender sender, String content) {
        return new ChatMessageResponse(
                UUID.randomUUID(),
                sender,
                content,
                JsonNodeFactory.instance.objectNode(),
                NOW
        );
    }

    private DentalServiceResponse dentalService(String name) {
        return new DentalServiceResponse(
                UUID.randomUUID(),
                name,
                "Dịch vụ nha khoa",
                new BigDecimal("200000"),
                null,
                true,
                NOW,
                NOW
        );
    }

    private ChatSlotSuggestion slot(
            UUID doctorId,
            LocalDate date,
            ChatSessionPreference session,
            int queueNumber,
            LocalTime sessionStart,
            LocalTime estimatedStart
    ) {
        LocalTime sessionEnd = session == ChatSessionPreference.MORNING
                ? LocalTime.of(11, 0)
                : LocalTime.of(17, 0);
        return new ChatSlotSuggestion(
                doctorId,
                null,
                date,
                session,
                queueNumber,
                sessionStart,
                sessionEnd,
                estimatedStart,
                OffsetDateTime.of(date, estimatedStart, ZoneOffset.ofHours(7))
        );
    }
}
