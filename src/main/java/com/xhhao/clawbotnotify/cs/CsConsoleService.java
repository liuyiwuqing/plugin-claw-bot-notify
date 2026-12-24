package com.xhhao.clawbotnotify.cs;

import static run.halo.app.extension.index.query.Queries.equal;

import com.xhhao.clawbotnotify.model.ChatSession;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.PageRequestImpl;
import run.halo.app.extension.ReactiveExtensionClient;

/**
 * Admin-side view of customer-service conversations.
 *
 * <p>Read-only apart from closing. Replies stay in WeChat so that the reply identity is always the bound owner, which
 * is the only place where that permission is checked.
 */
@Component
public class CsConsoleService {
    private static final Pattern CLIENT_ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final int TRANSCRIPT_LIMIT = 50;
    private static final int SCAN_LIMIT = 100;

    private final ReactiveExtensionClient resources;
    private final CsMessageService messages;
    private final CustomerServiceSettings settings;
    private final CsEmailNotifier emails;

    public CsConsoleService(
            ReactiveExtensionClient resources,
            CsMessageService messages,
            CustomerServiceSettings settings,
            CsEmailNotifier emails) {
        this.resources = resources;
        this.messages = messages;
        this.settings = settings;
        this.emails = emails;
    }

    public record SessionRow(
            String name,
            String code,
            String state,
            String visitorType,
            String username,
            String displayName,
            boolean hasEmail,
            String entryUrl,
            Instant lastMessageAt,
            long lastMessageSeq,
            int unreadForAgent,
            Instant createdAt) {}

    public record MessageRow(long seq, String role, String text, Instant createdAt, String state, String actor) {}

    public record SessionDetail(SessionRow session, List<MessageRow> messages, String agentName) {}

    public record SessionPage(List<SessionRow> items, int total, int page, int size) {}

    public Mono<SessionPage> list(String state, int page, int size) {
        var options = ListOptions.builder();
        if (state != null && !state.isBlank()) {
            if (!List.of("OPEN", "AWAITING_AGENT", "AWAITING_VISITOR", "CLOSED").contains(state))
                return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "CS_STATE_INVALID"));
            options.fieldQuery(equal("spec.state", state));
        }
        return resources
                .listBy(
                        ChatSession.class,
                        options.build(),
                        PageRequestImpl.of(
                                page,
                                size,
                                Sort.by("metadata.creationTimestamp").descending()))
                .map(result -> new SessionPage(
                        result.getItems().stream().map(CsConsoleService::row).toList(),
                        (int) result.getTotal(),
                        page,
                        size));
    }

    public Mono<SessionDetail> detail(String name) {
        return resources
                .fetch(ChatSession.class, name)
                .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "CS_SESSION_MISSING")))
                .flatMap(session -> settings.get()
                        .flatMap(config -> messages.after(name, 0, SCAN_LIMIT).flatMap(rows -> {
                            var recent = rows.size() <= TRANSCRIPT_LIMIT
                                    ? rows
                                    : rows.subList(rows.size() - TRANSCRIPT_LIMIT, rows.size());
                            return Flux.fromIterable(recent)
                                    .concatMap(message -> messages.bodyOf(message)
                                            .map(text -> new MessageRow(
                                                    message.getSpec().getSeq(),
                                                    message.getSpec().getRole().name(),
                                                    text,
                                                    message.getMetadata().getCreationTimestamp(),
                                                    message.getSpec().getState().name(),
                                                    message.getSpec().getActorRef())))
                                    .collectList()
                                    .map(list -> new SessionDetail(row(session), list, config.agentName(null)));
                        })));
    }

    /**
     * Replies as the signed-in console user.
     *
     * <p>The caller is already an authenticated super-admin — the same identity class WeChat replies rely on — so this
     * does not widen who may speak. The message is keyed by the client id, so a double submit (or a retried request)
     * resolves to the message it already wrote.
     */
    public Mono<SessionDetail> reply(String name, String text, String clientMessageId, String actor) {
        return settings.get().flatMap(config -> {
            String body = text == null ? "" : text.strip();
            int chars = body.codePointCount(0, body.length());
            if (chars == 0 || chars > config.getMaxMessageChars())
                return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "CS_REPLY_INVALID"));
            if (clientMessageId == null || !CLIENT_ID.matcher(clientMessageId).matches())
                return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "CS_CLIENT_ID_INVALID"));
            return resources
                    .fetch(ChatSession.class, name)
                    .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "CS_SESSION_MISSING")))
                    .flatMap(session -> {
                        if (session.getSpec().getState() == ChatSession.State.CLOSED)
                            return Mono.error(new ResponseStatusException(HttpStatus.CONFLICT, "CS_SESSION_CLOSED"));
                        return messages.appendAgent(session, body, "console-" + clientMessageId, actor)
                                .flatMap(appended ->
                                        emails.notifyVisitor(session, body).thenReturn(appended));
                    })
                    .then(detail(name));
        });
    }

    public Mono<SessionRow> close(String name) {
        return Mono.defer(() -> resources.fetch(ChatSession.class, name).flatMap(session -> {
                    if (session.getSpec().getState() == ChatSession.State.CLOSED) return Mono.just(session);
                    session.getSpec().setState(ChatSession.State.CLOSED);
                    session.getSpec().setClosedAt(Instant.now());
                    session.getSpec().setCloseReason("CONSOLE");
                    return resources.update(session);
                }))
                .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "CS_SESSION_MISSING")))
                .retryWhen(Retry.backoff(3, Duration.ofMillis(40))
                        .filter(OptimisticLockingFailureException.class::isInstance))
                .map(CsConsoleService::row);
    }

    private static SessionRow row(ChatSession session) {
        var spec = session.getSpec();
        var metadata = session.getMetadata();
        return new SessionRow(
                metadata.getName(),
                spec.getSessionCode(),
                spec.getState().name(),
                spec.getVisitorType().name(),
                spec.getUsername(),
                spec.getDisplayName(),
                spec.isHasEmail(),
                spec.getEntryUrl(),
                spec.getLastMessageAt(),
                spec.getLastMessageSeq(),
                session.getStatus().getUnreadForAgent(),
                metadata.getCreationTimestamp());
    }
}
