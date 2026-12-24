package com.xhhao.clawbotnotify.cs;

import com.xhhao.clawbotnotify.credential.CredentialStore;
import com.xhhao.clawbotnotify.model.ChatSession;
import com.xhhao.clawbotnotify.support.StableIds;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;
import run.halo.app.core.extension.User;
import run.halo.app.core.extension.notification.Reason;
import run.halo.app.core.extension.notification.Subscription;
import run.halo.app.extension.GroupVersion;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.infra.ExternalLinkProcessor;
import run.halo.app.infra.ExternalUrlSupplier;
import run.halo.app.notification.NotificationCenter;
import run.halo.app.notification.NotificationReasonEmitter;
import run.halo.app.notification.UserIdentity;

/**
 * Emails the visitor when an agent answers.
 *
 * <p>Only the visitor's own address is used, and the message never carries a link that could resume the conversation —
 * a forwarded email must not become a way to read someone else's chat. The site name in the body comes from
 * {@code site.title} inside the notification template, not from attributes here. Delivery failures never block the
 * reply itself.
 */
@Component
public class CsEmailNotifier {
    static final String REASON_TYPE = "clawbot-cs-reply";
    static final String CONTACT_PREFIX = "clawbot-cs-contact-";
    static final String BOT_IDENTITY = "clawbot";
    private static final int EXCERPT_CHARS = 200;

    private final NotificationCenter center;
    private final NotificationReasonEmitter emitter;
    private final CredentialStore secrets;
    private final CustomerServiceSettings settings;
    private final ReactiveExtensionClient resources;
    private final ExternalUrlSupplier externalUrl;
    private final ExternalLinkProcessor links;

    public CsEmailNotifier(
            NotificationCenter center,
            NotificationReasonEmitter emitter,
            CredentialStore secrets,
            CustomerServiceSettings settings,
            ReactiveExtensionClient resources,
            ExternalUrlSupplier externalUrl,
            ExternalLinkProcessor links) {
        this.center = center;
        this.emitter = emitter;
        this.secrets = secrets;
        this.settings = settings;
        this.resources = resources;
        this.externalUrl = externalUrl;
        this.links = links;
    }

    /** Contact secret reference for a session; deterministic so a second save overwrites. */
    public static String contactRef(String sessionName) {
        return CONTACT_PREFIX + StableIds.hash(sessionName).substring(0, 32);
    }

    /** Sends at most one email per cooldown window. Returns whether an email was actually emitted. */
    public Mono<Boolean> notifyVisitor(ChatSession session, String replyText) {
        return settings.get()
                .flatMap(config -> {
                    var spec = session.getSpec();
                    if (!config.emailEnabled() || !spec.isHasEmail() || spec.getEmailRef() == null)
                        return Mono.just(false);
                    if (coolingDown(spec, config)) return Mono.just(false);
                    return secrets.read(spec.getEmailRef())
                            .map(values -> values.getOrDefault("email", "").strip())
                            .filter(email -> !email.isEmpty())
                            .flatMap(email -> emit(email, session, replyText)
                                    .then(markNotified(session))
                                    .thenReturn(true))
                            .defaultIfEmpty(false);
                })
                .onErrorResume(error -> Mono.just(false));
    }

    private static boolean coolingDown(ChatSession.Spec spec, CustomerServiceSettings.Config config) {
        if (config.getEmailCooldownMinutes() <= 0) return false;
        return spec.getEmailNotifiedAt() != null
                && spec.getEmailNotifiedAt()
                        .isAfter(Instant.now().minus(Duration.ofMinutes(config.getEmailCooldownMinutes())));
    }

    private Mono<Void> emit(String email, ChatSession session, String replyText) {
        var spec = session.getSpec();
        var identity = UserIdentity.anonymousWithEmail(email);
        var subject = Subscription.ReasonSubject.builder()
                .apiVersion(new GroupVersion(User.GROUP, User.KIND).toString())
                .kind(User.KIND)
                .name(identity.name())
                .build();
        var subscriber = new Subscription.Subscriber();
        subscriber.setName(identity.name());
        var interest = new Subscription.InterestReason();
        interest.setReasonType(REASON_TYPE);
        interest.setSubject(subject);
        String title = "客服已回复你的咨询（" + spec.getSessionCode() + "）";
        var reasonSubject = Reason.Subject.builder()
                .apiVersion(subject.getApiVersion())
                .kind(subject.getKind())
                .name(subject.getName())
                .title(title)
                .url(siteUrl())
                .build();
        return center.subscribe(subscriber, interest)
                .then(emitter.emit(
                        REASON_TYPE,
                        payload -> payload.author(UserIdentity.of(BOT_IDENTITY))
                                .subject(reasonSubject)
                                .attributes(Map.of(
                                        "title", title,
                                        "sessionCode", spec.getSessionCode(),
                                        "excerpt", excerpt(replyText),
                                        "jumpUrl", siteUrl()))))
                .then();
    }

    private Mono<Void> markNotified(ChatSession session) {
        String name = session.getMetadata().getName();
        return Mono.defer(() -> resources.fetch(ChatSession.class, name).flatMap(current -> {
                    current.getSpec().setEmailNotifiedAt(Instant.now());
                    return resources.update(current);
                }))
                .retryWhen(Retry.backoff(2, Duration.ofMillis(50))
                        .filter(org.springframework.dao.OptimisticLockingFailureException.class::isInstance))
                .onErrorResume(error -> Mono.empty())
                .then();
    }

    private static String excerpt(String text) {
        String value = text == null ? "" : text.strip();
        int size = value.codePointCount(0, value.length());
        return size <= EXCERPT_CHARS ? value : value.substring(0, value.offsetByCodePoints(0, EXCERPT_CHARS)) + "…";
    }

    /**
     * Absolute site address for the mail.
     *
     * <p>{@code ExternalUrlSupplier#get()} deliberately returns {@code "/"} when absolute permalinks are off, so a raw
     * in-site link would reach the visitor as a bare slash. Asking {@link ExternalLinkProcessor} resolves it against
     * the configured external URL.
     *
     * <p>Empty when it still cannot be made absolute; the template then omits the link instead of printing something
     * unusable.
     */
    String siteUrl() {
        try {
            String processed = links.processLink("/");
            if (isAbsolute(processed)) return processed;
        } catch (RuntimeException ignored) {
            // Fall through to the configured external URL.
        }
        try {
            var raw = externalUrl.getRaw();
            if (raw != null && raw.getHost() != null) return raw.toString();
        } catch (RuntimeException ignored) {
            // Nothing usable; the template omits the link.
        }
        return "";
    }

    private static boolean isAbsolute(String link) {
        if (link == null || link.isBlank()) return false;
        try {
            return java.net.URI.create(link).getHost() != null;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
