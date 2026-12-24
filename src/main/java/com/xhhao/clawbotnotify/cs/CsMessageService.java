package com.xhhao.clawbotnotify.cs;

import static run.halo.app.extension.index.query.Queries.greaterThan;
import static run.halo.app.extension.index.query.Queries.startsWith;

import com.xhhao.clawbotnotify.credential.CredentialStore;
import com.xhhao.clawbotnotify.model.ChatMessage;
import com.xhhao.clawbotnotify.model.ChatSession;
import com.xhhao.clawbotnotify.support.StableIds;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.PageRequestImpl;
import run.halo.app.extension.ReactiveExtensionClient;

/**
 * Appends and reads messages inside one session.
 *
 * <p>Bodies are encrypted into a Secret before the record exists, so a stored message always has a readable body. The
 * resource name derives from the session and the client id, which makes a repeated submission resolve to the record
 * that already exists instead of appending a second one.
 */
@Component
public class CsMessageService {
    static final String NAME_PREFIX = "cs-msg-";
    static final String BODY_PREFIX = "clawbot-cs-body-";
    private static final int SEQ_PADDING = 10;

    private final ReactiveExtensionClient resources;
    private final CredentialStore secrets;
    private final CustomerServiceSettings settings;

    public CsMessageService(
            ReactiveExtensionClient resources, CredentialStore secrets, CustomerServiceSettings settings) {
        this.resources = resources;
        this.secrets = secrets;
        this.settings = settings;
    }

    /** Stored message plus whether this call found an existing record instead of creating one. */
    public record Appended(ChatMessage message, boolean duplicated) {}

    /** A visitor message. {@code clientMessageId} is the caller's idempotency key. */
    public Mono<Appended> appendVisitor(ChatSession session, String text, String clientMessageId) {
        return settings.get().flatMap(config -> {
            int chars = text == null
                    ? 0
                    : text.strip().codePointCount(0, text.strip().length());
            if (chars == 0 || chars > config.getMaxMessageChars())
                return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "CS_TEXT_INVALID"));
            String sessionName = session.getMetadata().getName();
            String name =
                    NAME_PREFIX + StableIds.hash(sessionName, clientMessageId).substring(0, 32);
            return resources
                    .fetch(ChatMessage.class, name)
                    .map(existing -> new Appended(existing, true))
                    .switchIfEmpty(Mono.defer(
                            () -> write(sessionName, name, ChatMessage.Role.VISITOR, text.strip(), clientMessageId)));
        });
    }

    /** An agent message, keyed by the inbound command that produced it so a replay is harmless. */
    public Mono<Appended> appendAgent(ChatSession session, String text, String commandName) {
        return appendAgent(session, text, commandName, null);
    }

    /** Same, recording which console user wrote it; {@code actor} stays null for WeChat replies. */
    public Mono<Appended> appendAgent(ChatSession session, String text, String commandName, String actor) {
        String sessionName = session.getMetadata().getName();
        String name = NAME_PREFIX + StableIds.hash(sessionName, commandName).substring(0, 32);
        return resources
                .fetch(ChatMessage.class, name)
                .map(existing -> new Appended(existing, true))
                .switchIfEmpty(Mono.defer(() -> write(
                        sessionName, name, ChatMessage.Role.AGENT, text == null ? "" : text.strip(), null, actor)));
    }

    /** Messages after the cursor, oldest first; never returns another session's rows. */
    public Mono<List<ChatMessage>> after(String sessionName, long afterSeq, int limit) {
        String prefix = sessionName + ":";
        var query = startsWith("spec.sessionSeqKey", prefix)
                .and(greaterThan("spec.sessionSeqKey", prefix + padded(afterSeq)));
        return resources
                .listBy(
                        ChatMessage.class,
                        ListOptions.builder().fieldQuery(query).build(),
                        PageRequestImpl.of(1, limit, Sort.by("spec.sessionSeqKey")))
                .map(page -> page.getItems());
    }

    /** Decrypts one body; a cleaned or missing body reads as empty rather than failing the list. */
    public Mono<String> bodyOf(ChatMessage message) {
        var spec = message.getSpec();
        if (spec.getCleanedAt() != null || spec.getBodyRef() == null) return Mono.just("");
        return secrets.read(spec.getBodyRef())
                .map(values -> values.getOrDefault("body", ""))
                .onErrorReturn("");
    }

    private Mono<Appended> write(
            String sessionName, String name, ChatMessage.Role role, String text, String clientMessageId) {
        return write(sessionName, name, role, text, clientMessageId, null);
    }

    private Mono<Appended> write(
            String sessionName, String name, ChatMessage.Role role, String text, String clientMessageId, String actor) {
        String bodyRef = BODY_PREFIX + name.substring(NAME_PREFIX.length());
        return secrets.create(bodyRef, Map.of("body", text))
                .onErrorResume(error -> secrets.read(bodyRef).then())
                .then(allocateSeq(sessionName))
                .flatMap(seq -> {
                    var message = new ChatMessage();
                    var metadata = new Metadata();
                    metadata.setName(name);
                    message.setMetadata(metadata);
                    var spec = new ChatMessage.Spec();
                    spec.setSessionName(sessionName);
                    spec.setSeq(seq);
                    spec.setRole(role);
                    spec.setBodyRef(bodyRef);
                    spec.setClientMessageId(clientMessageId);
                    spec.setActorRef(actor);
                    spec.setState(ChatMessage.State.STORED);
                    message.setSpec(spec);
                    return resources
                            .create(message)
                            .flatMap(saved -> touch(sessionName, role, seq).thenReturn(new Appended(saved, false)))
                            .onErrorResume(error -> resources
                                    .fetch(ChatMessage.class, name)
                                    .map(existing -> new Appended(existing, true)));
                });
    }

    /**
     * Reserves the next sequence by advancing {@code nextSeq} under optimistic concurrency.
     *
     * <p>A retry re-reads the session, so two concurrent writers never receive the same value; the unique index on
     * {@code sessionSeqKey} is the backstop if they somehow do.
     */
    private Mono<Long> allocateSeq(String sessionName) {
        return Mono.defer(() -> resources.fetch(ChatSession.class, sessionName).flatMap(session -> {
                    long seq = session.getSpec().getNextSeq();
                    session.getSpec().setNextSeq(seq + 1);
                    return resources.update(session).thenReturn(seq);
                }))
                .retryWhen(Retry.backoff(3, Duration.ofMillis(40))
                        .filter(OptimisticLockingFailureException.class::isInstance));
    }

    private Mono<Void> touch(String sessionName, ChatMessage.Role role, long seq) {
        return Mono.defer(() -> resources.fetch(ChatSession.class, sessionName).flatMap(session -> {
                    var spec = session.getSpec();
                    var now = Instant.now();
                    spec.setLastMessageSeq(seq);
                    spec.setLastMessageAt(now);
                    if (role == ChatMessage.Role.VISITOR) {
                        spec.setLastVisitorAt(now);
                        spec.setState(ChatSession.State.AWAITING_AGENT);
                        session.getStatus()
                                .setUnreadForAgent(session.getStatus().getUnreadForAgent() + 1);
                    } else if (role == ChatMessage.Role.AGENT) {
                        spec.setLastAgentAt(now);
                        spec.setState(ChatSession.State.AWAITING_VISITOR);
                        session.getStatus()
                                .setUnreadForVisitor(session.getStatus().getUnreadForVisitor() + 1);
                    }
                    return resources.update(session);
                }))
                .retryWhen(Retry.backoff(3, Duration.ofMillis(40))
                        .filter(OptimisticLockingFailureException.class::isInstance))
                .then();
    }

    private static String padded(long seq) {
        return String.format("%0" + SEQ_PADDING + "d", seq);
    }
}
