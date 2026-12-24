package com.xhhao.clawbotnotify.cs;

import com.xhhao.clawbotnotify.binding.BindingRepository;
import com.xhhao.clawbotnotify.delivery.OutboundQueue;
import com.xhhao.clawbotnotify.model.ChatMessage;
import com.xhhao.clawbotnotify.model.ChatSession;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Turns a visitor message into one durable WeChat notice.
 *
 * <p>Each message gets its own task, so quoting any notice identifies exactly one conversation — that uniqueness is
 * what keeps concurrent visitors from being answered in the wrong thread.
 */
@Component
public class CsForwardNotifier {
    public static final String KIND = "CS_MESSAGE";

    private final OutboundQueue queue;
    private final BindingRepository bindings;

    public CsForwardNotifier(OutboundQueue queue, BindingRepository bindings) {
        this.queue = queue;
        this.bindings = bindings;
    }

    /** Enqueues the notice and reports whether a usable binding accepted it. */
    public Mono<Boolean> notifyAgent(ChatSession session, ChatMessage message) {
        long generation = session.getSpec().getGeneration();
        String source =
                session.getMetadata().getName() + ":" + message.getMetadata().getName();
        return bindings.current()
                .filter(binding ->
                        binding.getSpec().isEnabled() && binding.getSpec().getGeneration() == generation)
                .flatMap(binding -> queue.enqueue(binding, KIND, source, spec -> {
                            spec.setSessionName(session.getMetadata().getName());
                            spec.setSessionCode(session.getSpec().getSessionCode());
                            spec.setCsMessageName(message.getMetadata().getName());
                            spec.setShortCode(session.getSpec().getSessionCode());
                        })
                        .thenReturn(true))
                .defaultIfEmpty(false);
    }
}
