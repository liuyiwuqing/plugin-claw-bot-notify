package com.xhhao.clawbotnotify.cs;

import com.xhhao.clawbotnotify.credential.CredentialStore;
import com.xhhao.clawbotnotify.model.ChatSession;
import com.xhhao.clawbotnotify.model.InboundCommand;
import com.xhhao.clawbotnotify.model.InboundCommand.WriteState;
import com.xhhao.clawbotnotify.model.WechatBinding;
import java.time.Instant;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ReactiveExtensionClient;

/**
 * Writes an agent reply back into the visitor's conversation.
 *
 * <p>Idempotency comes from the message name being derived from the command name, so a replayed or retried command
 * resolves to the message it already produced instead of posting twice.
 */
@Component
public class CsReplyExecutor {
    private static final long COMMAND_TTL_SECONDS = 86_400;

    private final ReactiveExtensionClient resources;
    private final CredentialStore credentials;
    private final CsMessageService messages;
    private final CustomerServiceSettings settings;
    private final CsEmailNotifier emails;

    public CsReplyExecutor(
            ReactiveExtensionClient resources,
            CredentialStore credentials,
            CsMessageService messages,
            CustomerServiceSettings settings,
            CsEmailNotifier emails) {
        this.resources = resources;
        this.credentials = credentials;
        this.messages = messages;
        this.settings = settings;
        this.emails = emails;
    }

    public Mono<InboundCommand> process(WechatBinding binding, InboundCommand command) {
        var spec = command.getSpec();
        if (spec.getWriteState() != WriteState.READY) return Mono.just(command);
        if (!binding.getSpec().isEnabled() || binding.getSpec().getGeneration() != spec.getGeneration())
            return finish(command, WriteState.REJECTED, "BINDING_CHANGED");
        if (spec.getReceivedAt() == null
                || spec.getReceivedAt().isBefore(Instant.now().minusSeconds(COMMAND_TTL_SECONDS))
                || spec.getReceivedAt().isAfter(Instant.now().plusSeconds(300)))
            return finish(command, WriteState.REJECTED, "COMMAND_EXPIRED");
        if (spec.getSessionName() == null) return finish(command, WriteState.REJECTED, "CS_SESSION_MISSING");
        return settings.get()
                .flatMap(config -> credentials
                        .read(spec.getBodyRef())
                        .map(values -> values.getOrDefault("body", ""))
                        .flatMap(body -> {
                            String text = body.strip();
                            int chars = text.codePointCount(0, text.length());
                            if (chars == 0 || chars > config.getMaxMessageChars())
                                return finish(command, WriteState.REJECTED, "CS_REPLY_INVALID");
                            return resources
                                    .fetch(ChatSession.class, spec.getSessionName())
                                    .switchIfEmpty(Mono.error(new IllegalStateException("CS_SESSION_MISSING")))
                                    .flatMap(session -> dispatch(command, session, text));
                        }))
                .onErrorResume(error -> spec.getWriteState() == WriteState.READY
                        ? finish(command, WriteState.UNKNOWN, safeCode(error))
                        : Mono.error(error));
    }

    private Mono<InboundCommand> dispatch(InboundCommand command, ChatSession session, String body) {
        command.getSpec().setWriteState(WriteState.EXECUTING);
        command.getSpec().setErrorCode(null);
        return resources
                .update(command)
                .flatMap(claimed -> messages.appendAgent(
                                session, body, claimed.getMetadata().getName())
                        .flatMap(appended -> finish(claimed, WriteState.SUCCEEDED, null))
                        .flatMap(saved -> emails.notifyVisitor(session, body).thenReturn(saved)));
    }

    private Mono<InboundCommand> finish(InboundCommand command, WriteState state, String code) {
        command.getSpec().setWriteState(state);
        command.getSpec().setErrorCode(code);
        return resources.update(command);
    }

    private static String safeCode(Throwable error) {
        String code = error.getMessage();
        return code != null && code.matches("[A-Z_]{1,80}") ? code : "CS_WRITE_FAILED";
    }
}
