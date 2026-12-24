package com.xhhao.clawbotnotify.cs;

import com.xhhao.clawbotnotify.binding.BindingRepository;
import com.xhhao.clawbotnotify.credential.CredentialStore;
import com.xhhao.clawbotnotify.model.ChatSession;
import com.xhhao.clawbotnotify.support.StableIds;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.PageRequestImpl;
import run.halo.app.extension.ReactiveExtensionClient;

/**
 * Opens and resumes customer-service sessions.
 *
 * <p>Identity comes only from the request: the browser cookie for visitors, the authenticated principal for accounts.
 * No endpoint parameter can name someone else's session.
 *
 * <p>The resource name is derived from {@code generation + visitor key}, so a double-clicked first open converges on
 * one record and a rebind starts a separate thread instead of inheriting the previous owner's conversation.
 */
@Component
public class CsSessionService {
    private static final char[] ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();
    static final int MAX_ENTRY_URL = 200;
    static final String ANONYMOUS_NAME = "访客";
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]{1,64}@[^@\\s]{1,185}\\.[^@\\s]{2,24}");
    private static final int MAX_EMAIL = 254;

    private final ReactiveExtensionClient resources;
    private final BindingRepository bindings;
    private final CustomerServiceSettings settings;
    private final CredentialStore secrets;

    public CsSessionService(
            ReactiveExtensionClient resources,
            BindingRepository bindings,
            CustomerServiceSettings settings,
            CredentialStore secrets) {
        this.resources = resources;
        this.bindings = bindings;
        this.settings = settings;
        this.secrets = secrets;
    }

    /** Resolved session plus a token to set as a cookie; the token is null when reusing one. */
    public record Opened(ChatSession session, String issuedToken) {}

    /**
     * Open or resume the conversation for this request.
     *
     * <p>An anonymous visitor with a malformed or unknown cookie gets a fresh token, so a stale browser never inherits
     * someone else's thread.
     */
    public Mono<Opened> open(String cookieToken, String username, String entryUrl) {
        return settings.get().flatMap(config -> {
            if (!config.isEnabled())
                return Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "CS_DISABLED"));
            if (username != null) {
                var key = CsVisitorToken.userKeyOf(username);
                if (key.isEmpty())
                    return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "CS_USER_INVALID"));
                return open(key.get(), ChatSession.VisitorType.USER, username, username, entryUrl, config);
            }
            if (!config.isAllowGuest())
                return Mono.error(new ResponseStatusException(HttpStatus.FORBIDDEN, "CS_GUEST_DISABLED"));
            var known = CsVisitorToken.anonymousKeyOf(cookieToken);
            if (known.isPresent()) {
                return open(known.get(), ChatSession.VisitorType.ANONYMOUS, null, ANONYMOUS_NAME, entryUrl, config)
                        .flatMap(opened -> Mono.just(new Opened(opened.session(), null)));
            }
            String token = CsVisitorToken.issue();
            String key = CsVisitorToken.anonymousKeyOf(token).orElseThrow();
            return open(key, ChatSession.VisitorType.ANONYMOUS, null, ANONYMOUS_NAME, entryUrl, config)
                    .map(opened -> new Opened(opened.session(), token));
        });
    }

    /** Current session for this request, or empty when the visitor has none. */
    public Mono<ChatSession> current(String cookieToken, String username) {
        var key = username != null ? CsVisitorToken.userKeyOf(username) : CsVisitorToken.anonymousKeyOf(cookieToken);
        return key.map(value -> generation().flatMap(generation -> find(value, generation)))
                .orElseGet(Mono::empty);
    }

    private Mono<Opened> open(
            String key,
            ChatSession.VisitorType type,
            String username,
            String displayName,
            String entryUrl,
            CustomerServiceSettings.Config config) {
        return generation()
                .flatMap(generation -> find(key, generation)
                        .flatMap(session -> reopenIfClosed(session, config))
                        .map(session -> new Opened(session, null))
                        .switchIfEmpty(
                                Mono.defer(() -> create(key, type, username, displayName, entryUrl, generation, config)
                                        .map(session -> new Opened(session, null)))));
    }

    /**
     * Stores or clears the visitor's contact address. The address itself never enters the session resource; only an
     * encrypted Secret reference does.
     */
    public Mono<ChatSession> setEmail(ChatSession session, String rawEmail) {
        return settings.get().flatMap(config -> {
            if (!config.isAllowGuestEmail())
                return Mono.error(new ResponseStatusException(HttpStatus.FORBIDDEN, "CS_EMAIL_DISABLED"));
            String name = session.getMetadata().getName();
            String ref = CsEmailNotifier.contactRef(name);
            String email = rawEmail == null ? "" : rawEmail.strip();
            if (email.isEmpty()) return writeEmail(name, false, null, ref);
            if (email.length() > MAX_EMAIL || !EMAIL.matcher(email).matches())
                return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "CS_EMAIL_INVALID"));
            return secrets.create(ref, Map.of("email", email))
                    .onErrorResume(error -> secrets.read(ref).then())
                    .then(writeEmail(name, true, ref, ref));
        });
    }

    private Mono<ChatSession> writeEmail(String name, boolean hasEmail, String ref, String staleRef) {
        return Mono.defer(() -> (hasEmail
                                ? Mono.<Void>empty()
                                : secrets.delete(staleRef).onErrorResume(e -> Mono.empty()))
                        .then(Mono.defer(
                                () -> resources.fetch(ChatSession.class, name).flatMap(current -> {
                                    current.getSpec().setHasEmail(hasEmail);
                                    current.getSpec().setEmailRef(ref);
                                    current.getSpec().setEmailNotifiedAt(null);
                                    return resources.update(current);
                                }))))
                .retryWhen(reactor.util.retry.Retry.backoff(3, Duration.ofMillis(40))
                        .filter(org.springframework.dao.OptimisticLockingFailureException.class::isInstance));
    }

    /** Look up by the short code an agent quoted; used by "查看 K-XXXXXX". */
    public Mono<ChatSession> byCode(String sessionCode) {
        if (sessionCode == null || !sessionCode.matches("K-[A-Z0-9]{4,12}")) return Mono.empty();
        return resources
                .listBy(
                        ChatSession.class,
                        ListOptions.builder()
                                .fieldQuery(run.halo.app.extension.index.query.Queries.equal(
                                        "spec.sessionCode", sessionCode))
                                .build(),
                        PageRequestImpl.ofSize(1))
                .flatMap(page -> Mono.justOrEmpty(page.getItems().stream().findFirst()));
    }

    private Mono<ChatSession> find(String key, long generation) {
        return resources.fetch(ChatSession.class, nameOf(key, generation));
    }

    /** A closed or expired thread is reopened rather than replaced, so history stays together. */
    private Mono<ChatSession> reopenIfClosed(ChatSession session, CustomerServiceSettings.Config config) {
        var spec = session.getSpec();
        boolean expired = spec.getExpiresAt() != null && !spec.getExpiresAt().isAfter(Instant.now());
        if (spec.getState() != ChatSession.State.CLOSED && !expired) return Mono.just(session);
        spec.setState(ChatSession.State.OPEN);
        spec.setClosedAt(null);
        spec.setCloseReason(null);
        spec.setExpiresAt(Instant.now().plus(Duration.ofDays(config.getIdleCloseDays())));
        return resources
                .update(session)
                .onErrorResume(error ->
                        resources.fetch(ChatSession.class, session.getMetadata().getName()));
    }

    private Mono<ChatSession> create(
            String key,
            ChatSession.VisitorType type,
            String username,
            String displayName,
            String entryUrl,
            long generation,
            CustomerServiceSettings.Config config) {
        var session = new ChatSession();
        var metadata = new Metadata();
        metadata.setName(nameOf(key, generation));
        session.setMetadata(metadata);
        var spec = new ChatSession.Spec();
        spec.setVisitorKey(key);
        spec.setVisitorType(type);
        spec.setUsername(username);
        spec.setDisplayName(displayName);
        spec.setGeneration(generation);
        spec.setEntryUrl(sanitizePath(entryUrl));
        spec.setExpiresAt(Instant.now().plus(Duration.ofDays(config.getIdleCloseDays())));
        session.setSpec(spec);
        return freeCode().flatMap(code -> {
            spec.setSessionCode(code);
            return resources
                    .create(session)
                    .onErrorResume(error -> resources
                            .fetch(ChatSession.class, metadata.getName())
                            .switchIfEmpty(Mono.error(error)));
        });
    }

    private static String nameOf(String visitorKey, long generation) {
        return "cs-" + StableIds.hash(generation + ":" + visitorKey).substring(0, 32);
    }

    /** Binding generation, or 0 when no binding is configured yet. */
    Mono<Long> generation() {
        return bindings.current()
                .map(binding -> binding.getSpec().getGeneration())
                .defaultIfEmpty(0L);
    }

    private Mono<String> freeCode() {
        var candidates = new ArrayList<String>();
        for (int i = 0; i < 5; i++) candidates.add(randomCode());
        return Flux.fromIterable(candidates)
                .concatMap(code -> resources
                        .listBy(
                                ChatSession.class,
                                ListOptions.builder()
                                        .fieldQuery(run.halo.app.extension.index.query.Queries.equal(
                                                "spec.sessionCode", code))
                                        .build(),
                                PageRequestImpl.ofSize(1))
                        .filter(page -> page.getTotal() == 0)
                        .map(page -> code))
                .next()
                .switchIfEmpty(Mono.error(new IllegalStateException("CS_CODE_UNAVAILABLE")));
    }

    private static String randomCode() {
        var code = new StringBuilder("K-");
        for (int i = 0; i < 6; i++) code.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
        return code.toString();
    }

    /** Keeps the page path only: query strings and fragments can carry visitor secrets. */
    static String sanitizePath(String url) {
        if (url == null) return null;
        String path = url;
        int query = path.indexOf('?');
        if (query >= 0) path = path.substring(0, query);
        int fragment = path.indexOf('#');
        if (fragment >= 0) path = path.substring(0, fragment);
        path = path.strip();
        if (path.isEmpty() || path.codePoints().anyMatch(Character::isISOControl)) return null;
        return path.length() <= MAX_ENTRY_URL ? path : path.substring(0, MAX_ENTRY_URL);
    }
}
