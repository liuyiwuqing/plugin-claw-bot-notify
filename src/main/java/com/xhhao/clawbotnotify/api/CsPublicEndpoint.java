package com.xhhao.clawbotnotify.api;

import static org.springframework.http.MediaType.APPLICATION_JSON;

import com.xhhao.clawbotnotify.binding.BindingRepository;
import com.xhhao.clawbotnotify.cs.CsAiAutoReplier;
import com.xhhao.clawbotnotify.cs.CsForwardNotifier;
import com.xhhao.clawbotnotify.cs.CsMessageService;
import com.xhhao.clawbotnotify.cs.CsSessionService;
import com.xhhao.clawbotnotify.cs.CsVisitorToken;
import com.xhhao.clawbotnotify.cs.CustomerServiceSettings;
import com.xhhao.clawbotnotify.model.ChatSession;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;

/**
 * Visitor-facing customer-service API.
 *
 * <p>No route carries a session identifier: the conversation is resolved from the cookie or the authenticated
 * principal. That removes the "change one parameter, read someone else's chat" class of bug entirely instead of
 * guarding against it.
 */
@Component
public class CsPublicEndpoint implements CustomEndpoint {
    private static final Pattern CLIENT_ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final java.util.Set<String> ASSETS = java.util.Set.of("clawbot-cs.js", "clawbot-cs.css");

    private final CsSessionService sessions;
    private final CsMessageService messages;
    private final CsForwardNotifier forward;
    private final CustomerServiceSettings settings;
    private final BindingRepository bindings;
    private final CsAiAutoReplier ai;

    public CsPublicEndpoint(
            CsSessionService sessions,
            CsMessageService messages,
            CsForwardNotifier forward,
            CustomerServiceSettings settings,
            BindingRepository bindings,
            CsAiAutoReplier ai) {
        this.sessions = sessions;
        this.messages = messages;
        this.forward = forward;
        this.settings = settings;
        this.bindings = bindings;
        this.ai = ai;
    }

    @Override
    public GroupVersion groupVersion() {
        return new GroupVersion("cs.clawbot.xhhao.com", "v1alpha1");
    }

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return RouterFunctions.route()
                .POST("csSessions", this::open)
                .GET("csSessions", this::current)
                .GET("csMessages", this::list)
                .POST("csMessages", this::send)
                .POST("csContact", this::contact)
                .GET("csAssets/{file}", this::asset)
                .build();
    }

    public record OpenRequest(String entryUrl) {}

    public record SendRequest(String text, String clientMessageId) {}

    public record ContactRequest(String email) {}

    public record SessionView(
            String state,
            boolean hasEmail,
            boolean emailAllowed,
            String agentName,
            String welcome,
            String offlineNotice,
            boolean withinHours,
            boolean reachable,
            long lastSeq) {}

    public record MessageView(long seq, String role, String text, String state, String createdAt) {}

    public record ConversationView(SessionView session, List<MessageView> messages) {}

    public record SendResult(
            long seq,
            String role,
            String text,
            String state,
            String createdAt,
            boolean duplicated,
            boolean reachable) {}

    /** Widget assets, served by the plugin so the path works in development and packaged builds alike. */
    private Mono<ServerResponse> asset(ServerRequest request) {
        String file = request.pathVariable("file");
        if (!ASSETS.contains(file)) return ServerResponse.notFound().build();
        return Mono.fromCallable(() -> {
                    try (var in = CsPublicEndpoint.class.getResourceAsStream("/static/" + file)) {
                        return in == null ? null : in.readAllBytes();
                    }
                })
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())
                .flatMap(bytes -> bytes == null
                        ? ServerResponse.notFound().build()
                        : ServerResponse.ok()
                                .contentType(MediaType.valueOf(
                                        file.endsWith(".css")
                                                ? "text/css;charset=UTF-8"
                                                : "application/javascript;charset=UTF-8"))
                                .header("Cache-Control", "public, max-age=300")
                                .bodyValue(bytes));
    }

    private Mono<ServerResponse> open(ServerRequest request) {
        return request.bodyToMono(OpenRequest.class)
                .onErrorResume(error -> Mono.just(new OpenRequest(null)))
                .defaultIfEmpty(new OpenRequest(null))
                .flatMap(body -> signedIn(request)
                        .flatMap(user -> sessions.open(cookieToken(request), user.orElse(null), body.entryUrl())))
                .flatMap(opened -> settings.get()
                        .flatMap(config -> reachable(opened.session()).flatMap(reachable -> {
                            var builder = ServerResponse.ok()
                                    .contentType(APPLICATION_JSON)
                                    .header("Cache-Control", "no-store");
                            if (opened.issuedToken() != null)
                                builder.cookie(cookie(request, opened.issuedToken(), config.getIdleCloseDays()));
                            return builder.bodyValue(view(opened.session(), config, reachable));
                        })));
    }

    private Mono<ServerResponse> current(ServerRequest request) {
        return signedIn(request)
                .flatMap(user -> sessions.current(cookieToken(request), user.orElse(null)))
                .flatMap(session -> settings.get()
                        .flatMap(config -> reachable(session)
                                .flatMap(reachable -> ServerResponse.ok()
                                        .contentType(APPLICATION_JSON)
                                        .header("Cache-Control", "no-store")
                                        .bodyValue(view(session, config, reachable)))))
                .switchIfEmpty(ServerResponse.noContent().build());
    }

    private Mono<ServerResponse> list(ServerRequest request) {
        long after = number(request, "afterSeq", 0, Long.MAX_VALUE);
        int limit = (int) number(request, "limit", 50, 100);
        return signedIn(request)
                .flatMap(user -> sessions.current(cookieToken(request), user.orElse(null)))
                .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "CS_SESSION_REQUIRED")))
                .flatMap(session -> settings.get()
                        .flatMap(config -> messages.after(session.getMetadata().getName(), after, limit)
                                .flatMap(rows -> Flux.fromIterable(rows)
                                        .concatMap(message -> messages.bodyOf(message)
                                                .map(text -> new MessageView(
                                                        message.getSpec().getSeq(),
                                                        message.getSpec()
                                                                .getRole()
                                                                .name(),
                                                        text,
                                                        message.getSpec()
                                                                .getState()
                                                                .name(),
                                                        stamp(message.getMetadata()
                                                                .getCreationTimestamp()))))
                                        .collectList()
                                        .flatMap(items -> reachable(session)
                                                .flatMap(reachable -> ServerResponse.ok()
                                                        .contentType(APPLICATION_JSON)
                                                        .header("Cache-Control", "no-store")
                                                        .bodyValue(new ConversationView(
                                                                view(session, config, reachable), items)))))));
    }

    private Mono<ServerResponse> send(ServerRequest request) {
        return request.bodyToMono(SendRequest.class)
                .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "CS_BODY_REQUIRED")))
                .flatMap(body -> {
                    if (body.clientMessageId() == null
                            || !CLIENT_ID.matcher(body.clientMessageId()).matches())
                        return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "CS_CLIENT_ID_INVALID"));
                    return signedIn(request)
                            .flatMap(user -> sessions.current(cookieToken(request), user.orElse(null)))
                            .switchIfEmpty(Mono.error(
                                    new ResponseStatusException(HttpStatus.NOT_FOUND, "CS_SESSION_REQUIRED")))
                            .flatMap(session -> messages.appendVisitor(session, body.text(), body.clientMessageId())
                                    .flatMap(appended -> forward.notifyAgent(session, appended.message())
                                            .defaultIfEmpty(false)
                                            .flatMap(reachable -> messages.bodyOf(appended.message())
                                                    .map(text -> new SendResult(
                                                            appended.message()
                                                                    .getSpec()
                                                                    .getSeq(),
                                                            appended.message()
                                                                    .getSpec()
                                                                    .getRole()
                                                                    .name(),
                                                            text,
                                                            appended.message()
                                                                    .getSpec()
                                                                    .getState()
                                                                    .name(),
                                                            stamp(appended.message()
                                                                    .getMetadata()
                                                                    .getCreationTimestamp()),
                                                            appended.duplicated(),
                                                            reachable))
                                                    // Detached on purpose: the AI answer reaches the visitor through
                                                    // polling, so it must neither delay this response nor let a
                                                    // model failure fail the visitor's own send.
                                                    .doOnNext(result -> ai.replyTo(session, appended)
                                                            .subscribe()))));
                })
                .flatMap(result -> ServerResponse.ok()
                        .contentType(APPLICATION_JSON)
                        .header("Cache-Control", "no-store")
                        .bodyValue(result));
    }

    /** Stores or clears the visitor's contact address; the address is never returned. */
    private Mono<ServerResponse> contact(ServerRequest request) {
        return request.bodyToMono(ContactRequest.class)
                .defaultIfEmpty(new ContactRequest(null))
                .flatMap(body -> signedIn(request)
                        .flatMap(user -> sessions.current(cookieToken(request), user.orElse(null)))
                        .switchIfEmpty(
                                Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "CS_SESSION_REQUIRED")))
                        .flatMap(session -> sessions.setEmail(session, body.email())))
                .flatMap(saved -> settings.get()
                        .flatMap(config -> reachable(saved)
                                .flatMap(reachable -> ServerResponse.ok()
                                        .contentType(APPLICATION_JSON)
                                        .header("Cache-Control", "no-store")
                                        .bodyValue(view(saved, config, reachable)))));
    }

    private SessionView view(ChatSession session, CustomerServiceSettings.Config config, boolean reachable) {
        var spec = session.getSpec();
        boolean withinHours = config.withinServiceHours(Instant.now(), ZoneId.systemDefault());
        return new SessionView(
                spec.getState().name(),
                spec.isHasEmail(),
                config.isAllowGuestEmail(),
                config.agentName(null),
                config.isEnabled() ? config.getWelcomeMessage() : "",
                withinHours ? "" : config.getOfflineMessage(),
                withinHours,
                reachable,
                spec.getLastMessageSeq());
    }

    private Mono<Boolean> reachable(ChatSession session) {
        return bindings.current()
                .map(binding -> binding.getSpec().isEnabled()
                        && binding.getSpec().getGeneration()
                                == session.getSpec().getGeneration())
                .defaultIfEmpty(false);
    }

    private static Mono<Optional<String>> signedIn(ServerRequest request) {
        return request.principal()
                .map(java.security.Principal::getName)
                .map(name -> name == null || name.isBlank() || "anonymousUser".equals(name)
                        ? Optional.<String>empty()
                        : Optional.of(name))
                .defaultIfEmpty(Optional.empty());
    }

    private static String cookieToken(ServerRequest request) {
        return request.cookies().getFirst(CsVisitorToken.COOKIE_NAME) == null
                ? null
                : request.cookies().getFirst(CsVisitorToken.COOKIE_NAME).getValue();
    }

    private static ResponseCookie cookie(ServerRequest request, String token, int days) {
        boolean secure = "https".equalsIgnoreCase(request.uri().getScheme());
        return ResponseCookie.from(CsVisitorToken.COOKIE_NAME, token)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path("/")
                .maxAge(Duration.ofDays(days))
                .build();
    }

    private static long number(ServerRequest request, String name, long fallback, long max) {
        var raw = request.queryParam(name).orElse(null);
        if (raw == null || raw.isBlank()) return fallback;
        try {
            long value = Long.parseLong(raw);
            if (value < 0 || value > max) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION");
        }
    }

    private static String stamp(Instant instant) {
        return instant == null ? "" : java.time.format.DateTimeFormatter.ISO_INSTANT.format(instant);
    }
}
