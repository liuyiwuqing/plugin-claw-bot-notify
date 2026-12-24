package com.xhhao.clawbotnotify.cs;

import com.xhhao.clawbotnotify.assistant.AiFoundationGateway;
import com.xhhao.clawbotnotify.model.ChatMessage;
import com.xhhao.clawbotnotify.model.ChatSession;
import java.util.List;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.aifoundation.chat.GenerateTextRequest;
import run.halo.aifoundation.message.ModelMessage;

/**
 * Answers a fresh visitor message with the configured model when AI auto-reply is on.
 *
 * <p>The reply is keyed by the visitor message it responds to, so a retried trigger resolves to the reply that already
 * exists instead of posting twice. Every failure is swallowed here — an unavailable model, provider or credential must
 * never break the visitor's own send. The human agent always outranks the model: a console or WeChat reply lands as a
 * separate message and is never overwritten.
 */
@Component
public class CsAiAutoReplier {
    static final String ACTOR = "ai";
    static final String COMMAND_PREFIX = "ai-";
    private static final int HISTORY_MESSAGES = 12;

    private final CsMessageService messages;
    private final CustomerServiceSettings settings;
    private final AiFoundationGateway model;
    private final CsEmailNotifier emails;

    public CsAiAutoReplier(
            CsMessageService messages,
            CustomerServiceSettings settings,
            AiFoundationGateway model,
            CsEmailNotifier emails) {
        this.messages = messages;
        this.settings = settings;
        this.model = model;
        this.emails = emails;
    }

    public Mono<Void> replyTo(ChatSession session, CsMessageService.Appended appended) {
        if (appended == null || appended.duplicated()) return Mono.empty();
        return settings.get()
                .flatMap(config -> {
                    if (!config.aiAutoReply()) return Mono.empty();
                    if (session.getSpec().getState() == ChatSession.State.CLOSED) return Mono.empty();
                    String command =
                            COMMAND_PREFIX + appended.message().getMetadata().getName();
                    return history(session)
                            .flatMap(history -> generate(config, history))
                            .flatMap(text -> messages.appendAgent(session, text, command, ACTOR)
                                    .filter(replied -> !replied.duplicated())
                                    .flatMap(replied ->
                                            emails.notifyVisitor(session, text).then()));
                })
                .onErrorResume(error -> Mono.empty());
    }

    /** Recent messages decrypted into chat turns, oldest first; the triggering visitor message is the last turn. */
    private Mono<List<ModelMessage>> history(ChatSession session) {
        String sessionName = session.getMetadata().getName();
        long lastSeq = session.getSpec().getLastMessageSeq();
        long from = Math.max(0, lastSeq - HISTORY_MESSAGES);
        return messages.after(sessionName, from, HISTORY_MESSAGES + 1)
                .flatMap(rows -> Flux.fromIterable(rows)
                        .concatMap(message ->
                                messages.bodyOf(message).map(text -> text.isEmpty() ? null : turn(message, text)))
                        .collectList())
                .flatMap(turns -> {
                    List<ModelMessage> present =
                            turns.stream().filter(java.util.Objects::nonNull).toList();
                    return present.isEmpty() ? Mono.<List<ModelMessage>>empty() : Mono.just(present);
                });
    }

    private static ModelMessage turn(ChatMessage message, String text) {
        return message.getSpec().getRole() == ChatMessage.Role.VISITOR
                ? ModelMessage.user(text)
                : ModelMessage.assistant(text);
    }

    private Mono<String> generate(CustomerServiceSettings.Config config, List<ModelMessage> turns) {
        String prompt = config.getAiAutoReplyPrompt() == null
                        || config.getAiAutoReplyPrompt().isBlank()
                ? CustomerServiceSettings.DEFAULT_AI_PROMPT
                : config.getAiAutoReplyPrompt().strip();
        var request = GenerateTextRequest.builder()
                .system(prompt)
                .messages(turns)
                .maxRetries(0)
                .build();
        return model.generate(config.getAiAutoReplyModel().strip(), request)
                .map(result -> result.getText() == null ? "" : result.getText().strip())
                .map(text -> truncate(text, config.getMaxMessageChars()))
                .filter(text -> !text.isEmpty());
    }

    private static String truncate(String text, int maxChars) {
        int size = text.codePointCount(0, text.length());
        return size <= maxChars ? text : text.substring(0, text.offsetByCodePoints(0, maxChars));
    }
}
