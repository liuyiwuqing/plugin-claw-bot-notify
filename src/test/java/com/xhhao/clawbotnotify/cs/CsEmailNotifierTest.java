package com.xhhao.clawbotnotify.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xhhao.clawbotnotify.model.ChatSession;
import com.xhhao.clawbotnotify.support.ExtensionFixture;
import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.notification.Subscription;
import run.halo.app.extension.Metadata;
import run.halo.app.infra.ExternalUrlSupplier;
import run.halo.app.notification.NotificationCenter;
import run.halo.app.notification.NotificationReasonEmitter;
import run.halo.app.notification.ReasonPayload;

class CsEmailNotifierTest {
    private final ExtensionFixture resources = new ExtensionFixture();
    private final SecretStore secrets = new SecretStore();
    private final NotificationCenter center = mock(NotificationCenter.class);
    private final NotificationReasonEmitter emitter = mock(NotificationReasonEmitter.class);
    private final AtomicReference<ReasonPayload> payload = new AtomicReference<>();

    private static CustomerServiceSettings settings(boolean allowEmail, boolean notify, int cooldown) {
        var config = new CustomerServiceSettings.Config();
        config.setAllowGuestEmail(allowEmail);
        config.setNotifyVisitorByEmail(notify);
        config.setEmailCooldownMinutes(cooldown);
        var settings = mock(CustomerServiceSettings.class);
        when(settings.get()).thenReturn(Mono.just(config));
        return settings;
    }

    private ChatSession session(boolean hasEmail, Instant notifiedAt) {
        var session = new ChatSession();
        var metadata = new Metadata();
        metadata.setName("cs-mail");
        session.setMetadata(metadata);
        var spec = new ChatSession.Spec();
        spec.setSessionCode("K-MAIL01");
        spec.setHasEmail(hasEmail);
        spec.setEmailRef(hasEmail ? "contact-ref" : null);
        spec.setGeneration(3);
        spec.setEmailNotifiedAt(notifiedAt);
        session.setSpec(spec);
        return resources.put(session, true);
    }

    private CsEmailNotifier notifier(CustomerServiceSettings settings) {
        var url = mock(ExternalUrlSupplier.class);
        when(url.get()).thenReturn(URI.create("/"));
        try {
            when(url.getRaw()).thenReturn(URI.create("https://blog.example.com").toURL());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        var links = mock(run.halo.app.infra.ExternalLinkProcessor.class);
        when(links.processLink("/")).thenReturn("https://blog.example.com/");
        return new CsEmailNotifier(center, emitter, secrets, settings, resources.client, url, links);
    }

    private void stubDelivery() {
        when(center.subscribe(any(Subscription.Subscriber.class), any(Subscription.InterestReason.class)))
                .thenReturn(Mono.just(new Subscription()));
        when(emitter.emit(any(), any())).thenAnswer(call -> {
            java.util.function.Consumer<ReasonPayload.ReasonPayloadBuilder> fill = call.getArgument(1);
            var builder = ReasonPayload.builder();
            fill.accept(builder);
            payload.set(builder.build());
            return Mono.empty();
        });
    }

    @Test
    void aVisitorWithoutEmailIsNeverMailed() {
        var session = session(false, null);
        assertThat(notifier(settings(true, true, 5))
                        .notifyVisitor(session, "你好")
                        .block())
                .isFalse();
        verifyNoInteractions(center, emitter);
    }

    @Test
    void theCooldownSuppressesRepeatedMail() {
        var session = session(true, Instant.now());
        assertThat(notifier(settings(true, true, 5))
                        .notifyVisitor(session, "你好")
                        .block())
                .isFalse();
        verifyNoInteractions(center, emitter);
    }

    @Test
    void aZeroCooldownMailsEveryReply() {
        stubDelivery();
        secrets.email = "visitor@example.com";
        var session = session(true, Instant.now());
        assertThat(notifier(settings(true, true, 0))
                        .notifyVisitor(session, "你好")
                        .block())
                .isTrue();
    }

    @Test
    void theMailCarriesTheCodeAndExcerptAndRecordsTheTime() {
        stubDelivery();
        var session = session(true, null);
        secrets.email = "visitor@example.com";

        assertThat(notifier(settings(true, true, 5))
                        .notifyVisitor(session, "请问有什么可以帮你？")
                        .block())
                .isTrue();

        var sent = payload.get();
        assertThat(sent.getAttributes())
                .containsEntry("sessionCode", "K-MAIL01")
                .containsEntry("excerpt", "请问有什么可以帮你？")
                .containsEntry("jumpUrl", "https://blog.example.com/");
        assertThat(sent.getSubject().getTitle()).contains("K-MAIL01");
        assertThat(resources.get(ChatSession.class, "cs-mail").getSpec().getEmailNotifiedAt())
                .isNotNull();
    }

    @Test
    void disablingVisitorMailSkipsDelivery() {
        var session = session(true, null);
        assertThat(notifier(settings(true, false, 5))
                        .notifyVisitor(session, "你好")
                        .block())
                .isFalse();
        verifyNoInteractions(center, emitter);
    }

    @Test
    void aRelativeSiteUrlIsNeverMailed() {
        stubDelivery();
        var session = session(true, null);
        secrets.email = "visitor@example.com";
        var settings = settings(true, true, 5);
        var url = mock(ExternalUrlSupplier.class);
        var links = mock(run.halo.app.infra.ExternalLinkProcessor.class);
        // Absolute permalinks off and no external URL configured: the link cannot be resolved.
        when(url.get()).thenReturn(URI.create("/"));
        when(links.processLink("/")).thenReturn("/");
        var notifier = new CsEmailNotifier(center, emitter, secrets, settings, resources.client, url, links);

        assertThat(notifier.notifyVisitor(session, "你好").block()).isTrue();

        var sent = payload.get();
        assertThat(sent.getAttributes()).containsEntry("jumpUrl", "");
    }

    /** Minimal in-memory store; the real one encrypts, which the notifier does not care about. */
    private final class SecretStore implements com.xhhao.clawbotnotify.credential.CredentialStore {
        String email = "";

        @Override
        public Mono<Void> create(String reference, Map<String, String> values) {
            email = values.getOrDefault("email", "");
            return Mono.empty();
        }

        @Override
        public Mono<Map<String, String>> read(String reference) {
            return Mono.just(Map.of("email", email));
        }

        @Override
        public Mono<Void> update(String reference, java.util.function.Consumer<Map<String, String>> change) {
            return Mono.empty();
        }

        @Override
        public Mono<Void> delete(String reference) {
            email = "";
            return Mono.empty();
        }
    }
}
