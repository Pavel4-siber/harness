package org.example.harness;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.memory.repository.jdbc.JdbcChatMemoryRepository;
import org.springframework.ai.chat.memory.repository.jdbc.JdbcChatMemoryRepositoryDialect;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;

@Service("chatService")
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("EEEE, yyyy-MM-dd HH:mm (VV, xxx)", Locale.ENGLISH);

    private final OllamaChatModel chatModel;
    private final ChatProperties props;
    private final ZoneId zone;
    private final Cache<String, Conversation> conversations;
    private final List<ToolCallbackProvider> toolProviders;
    private final ToolCallingManager toolCallingManager;
    private final ChatMemory chatMemory;

    public ChatService(OllamaChatModel chatModel, ChatProperties props) {
        this(chatModel, props, List.of(), null, null);
    }

    @Autowired
    public ChatService(OllamaChatModel chatModel,
                       ChatProperties props,
                       ObjectProvider<ToolCallbackProvider> toolProviders,
                       ObjectProvider<ToolCallingManager> toolCallingManager,
                       JdbcChatMemoryRepository jdbcChatMemoryRepository) {
        this(chatModel, props, toolProviders.orderedStream().toList(), toolCallingManager.getIfAvailable(), jdbcChatMemoryRepository);
    }

    ChatService(OllamaChatModel chatModel,
                ChatProperties props,
                List<ToolCallbackProvider> toolProviders,
                ToolCallingManager toolCallingManager,
                JdbcChatMemoryRepository jdbcChatMemoryRepository) {
        this.toolProviders = toolProviders;
        this.toolCallingManager = toolCallingManager;

        log.info("Model: {}", props.getDefaultModel());
        log.info("Temperature: {}", props.getDefaultTemperature());
        log.info("System prompt: '{}'", props.getDefaultSystemPrompt());
        log.info("Conversation TTL: {}", props.getConversationTtl());
        if (props.getConversationTtl().isNegative() || props.getConversationTtl().isZero()) {
            throw new IllegalArgumentException("app.chat.conversation-ttl must be positive");
        }

        this.chatModel = chatModel;
        this.props = props;
        this.zone = ZoneId.of(props.getTimezone());

        // История диалогов живёт в ChatMemory: окно из последних N сообщений (пары вопрос-ответ * 2)
        this.chatMemory = MessageWindowChatMemory.builder()
                .chatMemoryRepository(jdbcChatMemoryRepository)
                .maxMessages(props.getMaxHistoryTurns() * 2)
                .build();

        this.conversations = Caffeine.newBuilder()
                .maximumSize(props.getMaxConversations())
                .expireAfterAccess(props.getConversationTtl())
                .ticker(Ticker.systemTicker())
                // Диалог вытеснен по TTL/размеру — чистим и его историю в ChatMemory
                .removalListener((id, conversation, cause) -> {
                    if (id != null) {
                        this.chatMemory.clear((String) id);
                    }
                })
                .build();
    }

    public Flux<String> stream(String conversationId, String userMessage) {
        return Flux.defer(() -> {
            Conversation conversation = conversations.get(conversationId, ignored -> new Conversation());

            conversation.lock.acquireUninterruptibly(); // блокирование
            AtomicReference<Usage> usage = new AtomicReference<>();
            AtomicReference<ChatResponse> lastResponse = new AtomicReference<>();
            StringBuilder fullAnswer = new StringBuilder();

            Prompt prompt = buildPrompt(conversationId, userMessage);

            Flux<String> chunks;
            try {
                chunks = chatModel.stream(prompt)
                        .doOnNext(chunk -> {
                            Usage chunkUsage = usageOf(chunk);
                            if (chunkUsage != null) {
                                usage.set(chunkUsage);
                            }
                            lastResponse.set(chunk);
                        })
                        .map(ChatService::chunkText)
                        .filter(text -> !text.isBlank());

            } catch (RuntimeException exception) {
                conversation.lock.release();
                throw new ChatModelException(exception);
            }

            return chunks
                    .doOnNext(fullAnswer::append)

                    // Если модель вместо текста вернула вызов инструмента (toolCalls),
                    // chatModel.stream() сам по себе цепочку не продолжает: выполняем
                    // инструмент и делаем ещё один запрос к модели за финальным текстом.
                    .concatWith(Flux.defer(() ->
                                    finishToolCallIfNeeded(prompt, lastResponse.get(), usage, fullAnswer))
                            // Явно на boundedElastic: апстрим от chatModel.stream() часто завершается
                            // на reactor-netty io-потоке, а внутри — блокирующий вызов MCP-инструмента.
                            .subscribeOn(Schedulers.boundedElastic()))

                    // Если после всего этого текста так и не появилось — честный фолбэк
                    .switchIfEmpty(Flux.just(
                            "Я пока не смог сформировать ответ."))

                    // Историю сохраняем только после успешного завершения потока
                    .doOnComplete(() -> {
                        logUsage(
                                conversationId,
                                usage.get(),
                                chatMemory.get(conversationId).size()
                        );
                        remember(conversationId, userMessage, fullAnswer.toString());
                    })

                    .onErrorMap(error ->
                            error instanceof ChatModelException
                                    ? error
                                    : new ChatModelException("Error streaming chat response",
                                    error
                            )
                    )
                    .doFinally(signal -> conversation.lock.release()); //снятие блокировки

        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * Выполняет вызов(ы) инструмента из ответа модели и делает ещё один (нестриминговый) запрос
     * к модели с результатом, чтобы получить итоговый текстовый ответ. Если модель снова вызовет
     * инструмент вместо ответа текстом, мы это не разворачиваем дальше (одного "хода" достаточно
     * для простых случаев вроде calculate/get_current_time) — иначе сработает фолбэк в stream().
     */
    private Flux<String> finishToolCallIfNeeded(Prompt originalPrompt,
                                                ChatResponse response,
                                                AtomicReference<Usage> usage,
                                                StringBuilder fullAnswer) {
        if (toolCallingManager == null || response == null || response.getResult() == null) {
            return Flux.empty();
        }
        AssistantMessage output = response.getResult().getOutput();
        if (output == null || output.getToolCalls() == null || output.getToolCalls().isEmpty()) {
            return Flux.empty();
        }

        log.info("Model requested tool call(s): {} — executing and requesting final answer",
                output.getToolCalls().stream().map(AssistantMessage.ToolCall::name).toList());

        ToolExecutionResult toolResult = toolCallingManager.executeToolCalls(originalPrompt, response);
        Prompt followUpPrompt = new Prompt(toolResult.conversationHistory(), originalPrompt.getOptions());

        ChatResponse finalResponse = chatModel.call(followUpPrompt);
        Usage finalUsage = usageOf(finalResponse);
        if (finalUsage != null) {
            usage.set(finalUsage);
        }

        String text = chunkText(finalResponse);
        if (text.isBlank()) {
            return Flux.empty();
        }
        fullAnswer.append(text);
        return Flux.just(text);
    }

    private Prompt buildPrompt(String conversationId, String userMessage) {
        List<Message> promptMessages = new ArrayList<>();

        promptMessages.add(new SystemMessage(buildSystemPrompt()));
        promptMessages.addAll(chatMemory.get(conversationId));
        promptMessages.add(new SystemMessage(buildTimeContext()));
        promptMessages.add(new UserMessage(userMessage));

        OllamaChatOptions.Builder options = OllamaChatOptions.builder()
                .model(props.getDefaultModel())
                .numPredict(props.getDefaultNumPredict())
                .temperature(props.getDefaultTemperature());

        // Tools из MCP-серверов: модель сама решает, вызывать ли их
        List<ToolCallback> tools = toolProviders.stream()
                .flatMap(provider -> Arrays.stream(provider.getToolCallbacks()))
                .toList();
        if (!tools.isEmpty()) {
            options.toolCallbacks(tools);
        }
        return new Prompt(promptMessages, options.build());
    }

    private void logUsage(String conversationId, Usage usage, int historyMessages) {
        if (usage == null) {
            return;
        }
        Integer promptTokens = usage.getPromptTokens();
        Integer completionTokens = usage.getCompletionTokens();

        log.info("Chat usage: conversation={}, promptTokens={}, completionTokens={}, historyMessages={}, numPredict={}",
                conversationId, promptTokens, completionTokens, historyMessages, props.getDefaultNumPredict());

        if (completionTokens != null && completionTokens >= props.getDefaultNumPredict()) {
            log.warn("Reply for conversation={} reached num-predict={} and was probably cut off",
                    conversationId, props.getDefaultNumPredict());
        }
    }

    private void remember(String conversationId, String userMessage, String assistantMessage) {
        chatMemory.add(conversationId, List.of(
                new UserMessage(userMessage),
                new AssistantMessage(assistantMessage)));
    }

    private String buildSystemPrompt() {
        return props.getDefaultSystemPrompt();
    }

    private String buildTimeContext() {
        return "Current date and time: " + TIME_FORMAT.format(ZonedDateTime.now(zone))
                + ". Use it when the user asks about the date or time.";
    }

    private static Usage usageOf(ChatResponse response) {
        if (response == null || response.getMetadata() == null) {
            return null;
        }
        return response.getMetadata().getUsage();
    }

    private static String chunkText(ChatResponse chunk) {
        if (chunk == null || chunk.getResult() == null || chunk.getResult().getOutput() == null) {
            return "";
        }
        String text = chunk.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    /** Теперь только замок диалога: история хранится в ChatMemory. */
    private static final class Conversation {
        private final Semaphore lock = new Semaphore(1);
    }
}
